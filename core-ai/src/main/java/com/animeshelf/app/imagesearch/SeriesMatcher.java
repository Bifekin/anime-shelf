package com.animeshelf.app.imagesearch;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/**
 * One refresh, one group per indexed media ID. Old stacks are separate immutable anchors.
 * New items may join them, but a match never authorizes merging two existing stacks.
 * The caller owns and removes the temporary spool after close.
 */
public final class SeriesMatcher implements Closeable {
    static final int EDGES = 8;
    static final int STRONG = 895;
    private final SeriesFeatures data;
    private boolean finished;
    private long verified, visited;

    public enum Review { OFF, OBSERVE, HUB, REGION, SPLIT, FULL }

    private final Review review;
    private final int minGroup, budgetPercent;
    private long extra, replayed, discarded;
    private int reviewed, adjusted, uncertain;
    private boolean rebuilt;

    /** Disjoint costs: initial/retained matching, rebuilding cached neighbours, cross-checks and discarded append work. */
    public long extraComparisons() { return extra; }
    public long replayComparisons() { return replayed; }
    public long discardedComparisons() { return discarded; }
    public int unresolvedHubs() { return uncertain; }
    public int reviewedGroups() { return reviewed; }
    public int adjustedGroups() { return adjusted; }
    public boolean rebuiltForReview() { return rebuilt; }

    public SeriesMatcher(File spool, int expectedRows) throws IOException {
        this(spool, expectedRows, Review.FULL);
    }

    public SeriesMatcher(File spool, int expectedRows, Review review) throws IOException {
        this(spool, expectedRows, review, 24, 5);
    }

    // For paired offline measurements only. There is no user setting or per-library tuning.
    SeriesMatcher(File spool, int expectedRows, Review review, int minGroup, int budgetPercent) throws IOException {
        this.review = java.util.Objects.requireNonNull(review);
        if (minGroup < 8 || budgetPercent < 0 || budgetPercent > 100) throw new IllegalArgumentException();
        this.minGroup = minGroup;
        this.budgetPercent = budgetPercent;
        data = new SeriesFeatures(spool, expectedRows);
    }

    public void add(long id, String digest, byte[] header, byte[] dino, byte[] sscd, long stackId)
            throws IOException {
        add(id, digest, header, dino, sscd, stackId, 0);
    }

    public void add(long id, String digest, byte[] header, byte[] dino, byte[] sscd,
                    long stackId, int hint) throws IOException {
        if (finished) throw new IllegalStateException("Refresh already finished");
        data.add(id, digest, header, dino, sscd, stackId, hint);
    }

    public long[] finish(BooleanSupplier stopped) throws IOException {
        return finish(stopped, count -> {});
    }

    public long[] finish(BooleanSupplier stopped, IntConsumer progress) throws IOException {
        return finish(stopped, progress, null);
    }

    /** previousLeaders is optional and aligned with input. Zero marks a new row. The caller
     * validates that all old items and stacking relationships are unchanged before reuse. */
    public long[] finish(BooleanSupplier stopped, IntConsumer progress, long[] previousLeaders)
            throws IOException {
        if (finished) throw new IllegalStateException("Refresh already finished");
        finished = true;
        check(stopped);
        int n = data.size;
        if (n == 0) return new long[0];
        int[] order = orderedRows();
        long[] result = group(stopped, progress, previousLeaders, order);
        if (result != null) return result;
        // An oversized touched group or ambiguous cached copies need the original
        // alias/anchor pass. Reuse the feature spool; never publish the partial pass.
        rebuilt = true;
        check(stopped);
        return group(stopped, ignored -> {}, null, order);
    }

    private long[] group(BooleanSupplier stopped, IntConsumer progress, long[] previousLeaders,
                         int[] order) throws IOException {
        int n = data.size;
        Groups groups = new Groups(data, order, previousLeaders, review == Review.FULL);
        check(stopped);
        int[] aliases = groups.aliases(order);
        SeriesCandidates candidates = new SeriesCandidates(data);
        SeriesSimilarity similarity = new SeriesSimilarity(data);
        for (int pass = 0; pass < 2; pass++) {
            for (int i : order) {
                if ((i & 255) == 0) check(stopped);
                if (aliases[i] == i && groups.locked[i] == (pass == 0)) candidates.add(i);
            }
        }
        if (previousLeaders != null)
            groups.revisitSingles(order, aliases, previousLeaders, candidates, similarity, stopped);
        for (int k = 0; k < n; k++) {
            if ((k & 63) == 0) check(stopped);
            int i = order[k];
            if (aliases[i] == i && !groups.locked[i]) {
                int count = candidates.find(i);
                groups.compare(i, candidates.selected, count, similarity);
                groups.place(i, false);
            }
            if (((k + 1) & 255) == 0 || k + 1 == n) progress.accept(k + 1);
        }
        check(stopped);
        groups.rescue(order, aliases, stopped);
        check(stopped);
        if (review != Review.OFF && n >= minGroup) {
            SeriesGroupReview guard = new SeriesGroupReview(groups, review, minGroup, budgetPercent, stopped);
            if (!guard.apply(order, aliases, previousLeaders, candidates, similarity)) {
                discarded = similarity.verified;
                visited = candidates.visited;
                return null;
            }
            extra = guard.extra;
            replayed = guard.replayed;
            uncertain = guard.uncertain;
            reviewed = guard.reviewed;
            adjusted = guard.adjusted;
        }
        verified = similarity.verified - extra - replayed;
        visited += candidates.visited;
        check(stopped);
        return groups.leaders(aliases);
    }

    public long verifiedCandidates() { return verified; }
    public long visitedCandidates() { return visited; }
    public long spoolBytesRead() { return data.spoolBytesRead; }

    @Override public void close() throws IOException { data.close(); }

    static void check(BooleanSupplier stopped) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted() || stopped.getAsBoolean())
            throw new InterruptedIOException("套系匹配已停止");
    }

    // Sort primitive positions by raster fingerprint, then rank exact ties by ID.
    private int[] orderedRows() {
        int n = data.size;
        int[] out = new int[n], tmp = new int[n];
        for (int i = 0; i < n; i++) out[i] = i;
        for (int step = 1; step < n; step *= 2) {
            for (int from = 0; from < n; from += 2 * step) {
                int left = from, right = Math.min(from + step, n);
                int mid = right, end = Math.min(from + 2 * step, n);
                for (int j = from; j < end; j++) {
                    if (left < mid && (right >= end || before(out[left], out[right]))) tmp[j] = out[left++];
                    else tmp[j] = out[right++];
                }
            }
            int[] swap = out;
            out = tmp;
            tmp = swap;
        }
        return out;
    }

    private boolean before(int i, int j) {
        if (data.rasterA[i] != data.rasterA[j]) return data.rasterA[i] < data.rasterA[j];
        if (data.rasterB[i] != data.rasterB[j]) return data.rasterB[i] < data.rasterB[j];
        return data.ids[i] < data.ids[j];
    }

    /** Map a key pair to the first position, without boxing IDs or allocating per lookup. */
    private static final class Positions {
        final int[] cells;
        final long[] high, low;
        Positions(int n, long[] high, long[] low) {
            this.high = high;
            this.low = low;
            cells = new int[Integer.highestOneBit(n) * 4];
        }
        int first(int i) {
            long a = high[i], b = low == null ? 0 : low[i];
            if ((a | b) == 0) return i;
            long key = (a ^ Long.rotateLeft(b, 17)) * 0x9e3779b97f4a7c15L;
            int j = (int) (key ^ (key >>> 32)) & (cells.length - 1);
            while (cells[j] != 0) {
                int slot = cells[j] - 1;
                if (high[slot] == a && (low == null || low[slot] == b)) return slot;
                j = (j + 1) & (cells.length - 1);
            }
            cells[j] = i + 1;
            return i;
        }
    }

    static final class Groups {
        final SeriesFeatures data;
        final int[] root, sizes, neighbour, score;
        final byte[] regional;
        // Weak matches cannot vote. Retain only the largest margins against
        // two distinct stacks, without using any of the eight voting slots.
        final int[] marginalStack;
        final short[] firstMargin, otherMargin;
        final boolean[] locked, disputed, trusted;
        final boolean[] cachedDuplicates;
        // Vote scratch belongs to this single-threaded pass, not to each pair.
        final int[] group = new int[EDGES], best = new int[EDGES], votes = new int[EDGES];

        Groups(SeriesFeatures data, int[] order, long[] previous, boolean refineSupplements) throws IOException {
            this.data = data;
            int n = data.size;
            root = new int[n];
            Arrays.fill(root, -1);
            sizes = new int[n];
            locked = new boolean[n];
            trusted = new boolean[n];
            disputed = new boolean[n];
            cachedDuplicates = previous == null ? null : new boolean[n];
            neighbour = new int[n * EDGES];
            score = new int[n * EDGES];
            regional = new byte[n * EDGES];
            Positions stacks = new Positions(n, data.stacks, null);
            if (previous != null && previous.length < n) throw new IOException("旧分组记录不完整");
            Positions prior = previous == null ? null : new Positions(n, previous, null);
            if (prior != null) {
                for (int i : order) if (previous[i] > 0 && data.stacks[i] > 0) {
                    int stack = stacks.first(i);
                    int anchor = prior.first(i);
                    if (previous[stack] != previous[i] || data.stacks[anchor] != data.stacks[i])
                        throw new IOException("已有堆叠关系已变化，请刷新分组");
                }
            }
            boolean hasStacks = false;
            for (int i : order) {
                if (data.stacks[i] > 0) {
                    hasStacks = true;
                    root[i] = stacks.first(i);
                } else if (prior != null && previous[i] > 0) {
                    root[i] = prior.first(i);
                }
                if (root[i] >= 0) {
                    locked[i] = true;
                    sizes[root[i]]++;
                }
            }
            boolean margins = refineSupplements && hasStacks;
            marginalStack = margins ? new int[n] : null;
            firstMargin = margins ? new short[n] : null;
            otherMargin = margins ? new short[n] : null;
        }

        int[] aliases(int[] order) {
            int n = data.size;
            Positions digest = new Positions(n, data.digestA, data.digestB);
            Positions raster = new Positions(n, data.rasterA, data.rasterB);
            int[] alias = new int[n];
            for (int i : order) if (locked[i]) {
                alias[i] = i;
                int d = digest.first(i), r = raster.first(i);
                if (root[d] != root[i]) disputed[d] = true;
                if (root[r] != root[i]) disputed[r] = true;
                if (cachedDuplicates != null && (d != i || r != i)) cachedDuplicates[root[i]] = true;
            }
            for (int i : order) if (!locked[i]) {
                int d = digest.first(i), r = raster.first(i);
                int peer = d != i ? d : r;
                if (disputed[peer]) {
                    // Exact copies in two distinct user groups do not choose a winner by chance.
                    disputed[i] = true;
                    root[i] = i;
                    alias[i] = i;
                    sizes[i] = 1;
                } else {
                    alias[i] = peer == i ? i : alias[peer];
                }
            }
            return alias;
        }

        private boolean frozenSingle(int j) {
            return locked[j] && data.stacks[j] == 0 && sizes[root[j]] == 1;
        }

        // A cached singleton is not a user decision. Discover only the previous
        // singletons reached by new rows, then place them in fingerprint order
        // alongside the new rows. Do not unlock unrelated groups or user stacks.
        void revisitSingles(int[] order, int[] aliases, long[] previous, SeriesCandidates candidates,
                            SeriesSimilarity similarity, BooleanSupplier stopped) throws IOException {
            for (int i : order) {
                if ((i & 255) == 0) check(stopped);
                if (previous[i] != 0 || locked[i] || aliases[i] != i) continue;
                int n = candidates.find(i);
                for (int p = 0; p < n; p++) {
                    int j = candidates.selected[p];
                    if (!frozenSingle(j) || disputed[j]) continue;
                    int match = similarity.score(i, j);
                    if (match <= 0) continue;
                    locked[j] = false;
                    sizes[j] = 0;
                    root[j] = -1;
                    record(i, j, match, similarity.regional);
                }
            }
        }

        void record(int i, int j, int match, byte corners) {
            if (match <= 0 || disputed[i] || disputed[j]) return;
            int from = i * EDGES, pos = from + EDGES - 1;
            if (score[pos] >= match) return;
            for (int k = from; k <= pos && score[k] >= match; k++) if (neighbour[k] == j) return;
            while (pos > from && score[pos - 1] < match) {
                score[pos] = score[pos - 1];
                regional[pos] = regional[pos - 1];
                neighbour[pos] = neighbour[pos - 1];
                pos--;
            }
            score[pos] = match;
            regional[pos] = corners;
            neighbour[pos] = j;
        }

        private int reverseEdge(int i, int j) {
            for (int p = j * EDGES; p < (j + 1) * EDGES && score[p] != 0; p++) {
                if (neighbour[p] == i) return p;
            }
            return -1;
        }

        int measure(int i, int j, SeriesSimilarity similarity) throws IOException {
            int known = reverseEdge(i, j);
            if (known < 0) known = reverseEdge(j, i);
            int match = known >= 0 ? score[known] : similarity.score(i, j);
            byte evidence = known >= 0 ? regional[known] : similarity.regional;
            if (marginalStack != null && match > 0 && known < 0 && similarity.weakSupplement) {
                short rank = (short) (match + 12);
                int anchor = root[j];
                if (rank > firstMargin[i]) {
                    if (marginalStack[i] != anchor) otherMargin[i] = firstMargin[i];
                    firstMargin[i] = rank;
                    marginalStack[i] = anchor;
                } else if (marginalStack[i] != anchor && rank > otherMargin[i]) {
                    otherMargin[i] = rank;
                }
                return 0;
            }
            record(i, j, match, evidence);
            // A strong reverse edge is not an independent observation.
            if (match >= STRONG && root[j] < 0) record(j, i, match, evidence);
            return match;
        }

        void compare(int i, int[] candidates, int n, SeriesSimilarity similarity) throws IOException {
            // A very strong match can skip redundant comparisons within one anchor.
            // Always check the competing anchors before deciding a disputed assignment.
            int strong = -1;
            for (int pass = 0; pass < 3; pass++) {
                if (pass != 0 && strong >= 0) return;
                for (int p = 0; p < n; p++) {
                    int j = candidates[p], anchor = root[j];
                    int stage = locked[j] ? 0 : anchor == j ? 1 : 2;
                    if (stage != pass || disputed[j] || (strong >= 0 && anchor == strong) || frozenSingle(j)) continue;
                    int match = measure(i, j, similarity);
                    if (match >= STRONG && stage < 2) strong = anchor;
                }
            }
        }

        void place(int i, boolean second) {
            if (disputed[i]) return;
            int n = 0;
            for (int p = i * EDGES; p < i * EDGES + EDGES && score[p] > 0; p++) {
                int j = neighbour[p], anchor = root[j];
                if (anchor < 0 || anchor == i || disputed[j]) continue;
                if (!locked[j] && j != anchor && !(second && trusted[j])) continue;
                if (second && !locked[anchor] && sizes[anchor] < 2) continue;
                int k = 0;
                while (k < n && group[k] != anchor) k++;
                if (k == n) {
                    group[n] = anchor;
                    best[n] = 0;
                    votes[n++] = 0;
                }
                // Previously suggested images are not confirmed stack members.
                if (marginalStack != null && data.stacks[anchor] > 0 && data.stacks[j] == 0
                        && score[p] < STRONG) continue;
                if (votes[k]++ == 0) best[k] = score[p];
            }

            int winner = -1, top = 0, otherLocked = 0;
            for (int k = 0; k < n; k++) {
                if (votes[k] == 0) continue;
                int rank = best[k] + Math.min(votes[k] - 1, 2) * 18 + (locked[group[k]] ? 12 : 0);
                if (rank > top) {
                    if (winner >= 0 && locked[winner]) otherLocked = Math.max(otherLocked, top);
                    winner = group[k];
                    top = rank;
                } else if (locked[group[k]]) otherLocked = Math.max(otherLocked, rank);
            }
            if (winner >= 0 && marginalStack != null && data.stacks[winner] > 0) {
                int competing = marginalStack[i] == winner ? otherMargin[i] : firstMargin[i];
                otherLocked = Math.max(otherLocked, competing);
            }
            if (winner >= 0 && otherLocked > 0 && top - otherLocked <= 15 && locked[winner]) {
                // Do not auto-attach a tie to one of two independently curated anchors.
                disputed[i] = true;
                winner = -1;
            }
            if (second && winner < 0) return;
            if (!second && winner < 0 && !disputed[i]) {
                // An already confirmed direct member can rescue a near-copy before it
                // becomes a competing centre. The rescued row is always a leaf: no chain.
                int parent = -1;
                for (int p = i * EDGES; p < (i + 1) * EDGES && score[p] >= STRONG; p++) {
                    int j = neighbour[p];
                    if (!trusted[j] || disputed[j]) continue;
                    if (parent >= 0 && root[j] != parent) {
                        parent = -1;
                        break;
                    }
                    parent = root[j];
                }
                winner = parent;
            }
            root[i] = winner < 0 ? i : winner;
            sizes[root[i]]++;
            trusted[i] = !second && winner >= 0 && top >= SeriesSimilarity.REPRESENTATIVE;
        }

        private void selectRepresentatives(int[] order) {
            // The original leader stays. Reserve the remaining slots for visually
            // different members, not repeated exports or a chain of weak matches.
            int[] next = new int[data.size];
            Arrays.fill(next, -1);
            for (int i : order) if (trusted[i]) {
                int anchor = root[i], count = 0;
                int limit = sizes[anchor] <= 3 ? 2 : sizes[anchor] <= 10 ? 3 : sizes[anchor] <= 50 ? 4 : 6;
                boolean distinct = true;
                for (int j = anchor; j >= 0 && count < limit; j = next[j]) {
                    count++;
                    if (j != anchor && data.signs[0][i] == data.signs[0][j]
                            && data.signs[1][i] == data.signs[1][j]) distinct = false;
                }
                if (count == limit || !distinct) trusted[i] = false;
                else {
                    next[i] = next[anchor];
                    next[anchor] = i;
                }
            }
        }

        void rescue(int[] order, int[] aliases, BooleanSupplier stopped) throws IOException {
            selectRepresentatives(order);
            // One hop via a strong ordinary member. A newly rescued member never propagates.
            for (int i : order) {
                if ((i & 255) == 0) check(stopped);
                if (aliases[i] == i && !locked[i] && root[i] == i && sizes[i] == 1) place(i, true);
            }
        }

        long[] leaders(int[] aliases) {
            long[] min = new long[data.size], out = new long[data.size];
            for (int i = 0; i < data.size; i++) {
                int anchor = root[aliases[i]];
                if (locked[anchor] && !locked[i]) continue;
                if (min[anchor] == 0 || data.ids[i] < min[anchor]) min[anchor] = data.ids[i];
            }
            for (int i = 0; i < data.size; i++) out[i] = min[root[aliases[i]]];
            return out;
        }
    }
}
