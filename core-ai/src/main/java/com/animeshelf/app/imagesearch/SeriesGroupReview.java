package com.animeshelf.app.imagesearch;

import java.io.IOException;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

import static com.animeshelf.app.imagesearch.SeriesMatcher.EDGES;
import static com.animeshelf.app.imagesearch.SeriesMatcher.Review;
import static com.animeshelf.app.imagesearch.SeriesMatcher.check;

/**
 * A conservative second look at already formed recommendations. No new cross-group links.
 * Missing edges are unknown (candidate quotas and early exits), not evidence for a split.
 */
final class SeriesGroupReview {
    private static final int BOND = 865, BRIDGE = 805;
    private static final int MIN_CORE = 4, MAX_CORES = 6, MAX_REPLAY = 2048;
    private final SeriesMatcher.Groups groups;
    private final SeriesFeatures data;
    private final Review mode;
    private final int minimum, percent;
    private final BooleanSupplier stopped;
    private final int[] cores = new int[MAX_CORES];
    private final int[] samples = new int[MAX_CORES * MIN_CORE];
    private int[] next, parent, votes, links;
    private final long[] repeated = new long[SeriesFeatures.LANES];
    private int count;
    private long budget;
    long extra, replayed;
    int reviewed, adjusted, uncertain;

    SeriesGroupReview(SeriesMatcher.Groups groups, Review mode, int minimum, int percent, BooleanSupplier stopped) {
        this.groups = groups;
        this.data = groups.data;
        this.mode = mode;
        this.minimum = minimum;
        this.percent = percent;
        this.stopped = stopped;
    }

    boolean apply(int[] order, int[] aliases, long[] previous, SeriesCandidates index,
                  SeriesSimilarity similarity) throws IOException {
        int n = order.length;
        int[] first = null;
        // Only independent images vote. Exact aliases follow their original owner in leaders().
        for (int k = n - 1; k >= 0; k--) {
            if ((k & 255) == 0) check(stopped);
            int i = order[k], anchor = groups.root[i];
            if (aliases[i] != i || groups.sizes[anchor] < minimum) continue;
            if (data.stacks[anchor] != 0) {
                // A previous recommendation is not a user-confirmed reference. If this
                // append relied solely on a weak cached suggestion, replay it once with
                // only real stacks locked, retaining the ordinary one-hop rescue rules.
                if (previous != null && mode == Review.FULL && !groups.locked[i]
                        && weakCachedOnly(i, anchor)) return false;
                continue;
            }
            if (first == null) {
                first = new int[n];
                Arrays.fill(first, -1);
                next = new int[n];
                parent = new int[n];
                votes = new int[n];
                links = new int[n];
            }
            next[i] = first[anchor];
            first[anchor] = i;
        }
        if (first == null) return true;

        // Previously recommended rows have no edges in an append-only run. Reconstruct
        // evidence only for groups which gained a member. Never thaw a user stack.
        if (previous != null) {
            int remaining = MAX_REPLAY;
            for (int anchor : order) {
                int head = first[anchor];
                if (head < 0 || !groups.locked[anchor]) continue;
                boolean touched = false;
                for (int i = head; i >= 0; i = next[i]) {
                    if (data.stacks[i] != 0) { touched = false; break; }
                    if (previous[i] == 0) touched = true;
                }
                if (!touched) { first[anchor] = -1; continue; }
                remaining -= groups.sizes[anchor];
                if (remaining < 0 || groups.cachedDuplicates[anchor]) return mode == Review.OBSERVE;
            }
            // Check the complete replay budget first. No partial rescoring before a full fallback.
            long initial = similarity.verified;
            for (int anchor : order) {
                int head = first[anchor];
                if (head < 0 || !groups.locked[anchor]) continue;
                for (int i = head; i >= 0; i = next[i]) {
                    if (!groups.locked[i]) continue;
                    check(stopped);
                    int nPeers = index.find(i);
                    for (int p = 0; p < nPeers; p++) {
                        int j = index.selected[p];
                        if (groups.root[j] != anchor || groups.disputed[j]) continue;
                        groups.measure(i, j, similarity);
                    }
                }
            }
            replayed = similarity.verified - initial;
        }

        // Pair probes are additional to matching and bounded replay; account for all three separately.
        budget = similarity.verified * percent / 100;
        for (int anchor : order) {
            int head = first[anchor];
            if (head < 0) continue;
            check(stopped);
            if (inspect(head, anchor, similarity)) adjusted++;
        }
        return true;
    }

    private boolean weakCachedOnly(int i, int anchor) {
        boolean cached = false;
        for (int p = i*EDGES; p < (i+1)*EDGES && groups.score[p] > 0; p++) {
            int j = groups.neighbour[p];
            if (groups.root[j] != anchor) continue;
            if (data.stacks[j] != 0 || groups.score[p] >= SeriesMatcher.STRONG) return false;
            if (groups.locked[j]) cached = true;
        }
        return cached;
    }

    private int find(int i) {
        while (parent[i] >= 0) {
            int p = parent[i];
            if (parent[p] >= 0) parent[i] = parent[p];
            i = p;
        }
        return i;
    }

    private void join(int i, int j) {
        int a = find(i), b = find(j);
        if (a == b) return;
        if (parent[a] > parent[b]) { int swap = a; a = b; b = swap; }
        parent[a] += parent[b];
        parent[b] = a;
    }

    private boolean inspect(int head, int anchor, SeriesSimilarity similarity) throws IOException {
        int size = groups.sizes[anchor];
        for (int i = head; i >= 0; i = next[i]) {
            if (data.stacks[i] != 0 || groups.disputed[i]) return false;
            parent[i] = -1;
        }
        int peak = 0, traversed = 0;
        for (int i = head; i >= 0; i = next[i]) {
            if ((traversed++ & 127) == 0) check(stopped);
            int close = 0;
            for (int p = i * EDGES; p < (i+1)*EDGES && groups.score[p] > 0; p++) {
                int j = groups.neighbour[p];
                if (groups.root[j] != anchor) continue;
                if (groups.score[p] >= BOND) {
                    join(i, j);
                    close++;
                } else peak = Math.max(peak, ++links[j]);
            }
            // A synthetic reverse edge cannot supply a second vote for the same peer.
            votes[i] = close >= 2 ? 1 : 0;
        }
        // Two dense islands are mandatory. A star of otherwise unrelated singletons
        // or one real family with no safe second destination is deliberately kept.
        for (int i = head; i >= 0; i = next[i]) {
            if (parent[i] >= 0) votes[find(i)] += votes[i];
        }
        count = 0;
        for (int i = head; i >= 0; i = next[i]) {
            if (parent[i] > -MIN_CORE || votes[i]*2 < -parent[i]) continue;
            if (count == MAX_CORES) return false;
            cores[count++] = i;
        }
        boolean hub = peak >= Math.max(4, (size+4)/5);
        if (count < 2) {
            if (hub) uncertain++;
            return false;
        }
        int common = mode == Review.HUB || mode == Review.SPLIT ? 0 : commonCorners(head, size);
        if (mode == Review.HUB && !hub || mode == Review.REGION && common == 0) return false;
        // Never break a credible link just because an image is a popular neighbour.
        // Repeated corners may only explain weaker regional links, never strong bonds.
        int weak = 0;
        for (int i = head; i >= 0; i = next[i]) {
            int own = find(i);
            for (int p = i * EDGES; p < (i+1)*EDGES && groups.score[p] > 0; p++) {
                int j = groups.neighbour[p];
                if (groups.root[j] != anchor || find(j) == own) continue;
                if (groups.score[p] >= BRIDGE) {
                    int corners = groups.regional[p] & 0xff;
                    if (corners == 0 || (corners & common) != corners
                            || (shared(i, j) & corners) != corners) return false;
                }
                weak++;
            }
        }
        if (!hub && common == 0 && weak < MIN_CORE) return false;
        reviewed++;
        if (mode == Review.OBSERVE || budget - extra < count*(count-1)) return false;

        // Two disjoint witnesses per pair of islands. At most 6 islands and four
        // comparisons per sampled member. All evidence is checked before any relabel.
        int keep = -1;
        for (int c = 0; c < count; c++) {
            if (cores[c] == find(anchor)) keep = c;
            int offset = c * MIN_CORE, num = 0;
            for (int i = head; i >= 0 && num < MIN_CORE; i = next[i]) {
                if (find(i) == cores[c]) samples[offset + num++] = i;
            }
        }
        if (keep < 0) {
            keep = 0;
            for (int c = 1; c < count; c++) if (parent[cores[c]] < parent[cores[keep]]) keep = c;
        }
        for (int a = 0; a < count; a++) {
            for (int b = a+1; b < count; b++) {
                check(stopped);
                for (int k = 0; k < 2; k++) {
                    int i = samples[a*MIN_CORE + (b+k)%MIN_CORE];
                    int j = samples[b*MIN_CORE + (a+k)%MIN_CORE];
                    extra++;
                    int mask = common == 0 ? 0 : shared(i, j);
                    if (similarity.score(i, j, mask) != 0) return false;
                }
            }
        }
        // Retain the anchor, the main family and every unresolved leaf together.
        // Each other destination has >= MIN_CORE members, so no row becomes a singleton.
        for (int i = head; i >= 0; i = next[i]) {
            int component = find(i);
            for (int c = 0; c < count; c++) {
                if (c != keep && component == cores[c]) groups.root[i] = component;
            }
        }
        return true;
    }

    // A repeated same-position corner is a hypothesis, not proof. Suppress it only
    // for the independent cross-check and only if it repeats in >= 3/4 of this group.
    private int commonCorners(int head, int size) {
        Arrays.fill(repeated, 0);
        int mask = 0;
        for (int lane = SeriesFeatures.CORNER; lane < SeriesFeatures.LANES; lane++) {
            long[] signs = data.signs[lane];
            long candidate = 0;
            int balance = 0;
            for (int i = head; i >= 0; i = next[i]) {
                if (balance == 0) candidate = signs[i];
                balance += signs[i] == candidate ? 1 : -1;
            }
            if (candidate == 0 || balance == 0) continue;
            int hits = 0;
            for (int i = head; i >= 0; i = next[i]) if (signs[i] == candidate) hits++;
            if (hits*4 >= size*3) {
                mask |= 1 << lane;
                repeated[lane] = candidate;
            }
        }
        return mask;
    }

    private int shared(int i, int j) {
        int mask = 0;
        for (int lane = SeriesFeatures.CORNER; lane < SeriesFeatures.LANES; lane++) {
            if (repeated[lane] != 0 && data.signs[lane][i] == repeated[lane]
                    && data.signs[lane][j] == repeated[lane]) mask |= 1 << lane;
        }
        return mask;
    }
}
