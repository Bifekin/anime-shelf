package com.animeshelf.app;

import android.database.Cursor;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/** Read-only, per-selection model evidence. All methods except counts, keys and current() run on a worker. */
final class MappingHits {
    private static final int PAGE = 128, INDEX_BYTES = 8 * 1024 * 1024;
    private static final String STALE = "本批图片或识别结果已变化，请重新统计";
    record Sample(Models.MediaItem item, int score) {}

    private final AssistStore store;
    private final MappingReadAccess access;
    private final AssistRecommendationCache.ReviewRevision revision;
    private final long mediaRevision;
    private final AssistRank.Feature[] vocabulary;
    private final long[] ids, stacks;
    private final BitSet visibleSlots = new BitSet();
    // At most 22 entries per ID. Row values are (feature ordinal << 8) | original score.
    // Only the acceptance mask changes when a feature gets a different target.
    private final int[][] rows;
    private final int[] accepted;
    private final Map<String, Hit> hits = new HashMap<>();
    final int total, recognized, damaged;
    private volatile Order lastOrder;

    private static final class Hit {
        final Long target;
        final boolean ignored;
        int count, last = -1;

        Hit(MappingStore.Snapshot snapshot, String key) {
            var tag = snapshot.link(key).effective();
            target = tag == null ? null : tag.id();
            ignored = snapshot.ignoredFeatures.contains(key) || target != null && snapshot.ignoredTags.contains(target);
        }
    }

    static MappingHits load(AssistStore store, List<Long> ids, MappingStore.Snapshot snapshot,
                            BooleanSupplier cancelled, IntConsumer progress) throws IOException {
        var manager=store.library.appContext().getSystemService(android.app.ActivityManager.class);
        int budget=manager!=null&&manager.isLowRamDevice()?INDEX_BYTES/4:INDEX_BYTES;
        return load(store, ids, snapshot, cancelled, progress, budget);
    }

    static MappingHits load(AssistStore store, List<Long> ids, MappingStore.Snapshot snapshot,
                            BooleanSupplier cancelled, IntConsumer progress, int budget) throws IOException {
        check(cancelled);
        return new MappingHits(store, unique(ids), snapshot, null, cancelled, progress, budget);
    }

    private static long[] unique(List<Long> selection) {
        long[] sorted = new long[selection.size()];
        int count = 0;
        for (Long id : selection) if (id != null && id > 0) sorted[count++] = id;
        Arrays.sort(sorted, 0, count);
        int used = 0;
        for (int i = 0; i < count; i++) {
            if (used == 0 || sorted[i] != sorted[used - 1]) sorted[used++] = sorted[i];
        }
        return used == sorted.length ? sorted : Arrays.copyOf(sorted, used);
    }

    boolean sameSelection(List<Long> selected) { return Arrays.equals(ids, unique(selected)); }

    MappingHits remap(MappingStore.Snapshot latest, BooleanSupplier cancelled) throws IOException {
        check(cancelled);
        if (!current()) throw new IllegalStateException(STALE);
        return new MappingHits(store, ids, latest, this, cancelled, n -> {}, INDEX_BYTES);
    }

    private MappingHits(AssistStore store, long[] ids, MappingStore.Snapshot snapshot, MappingHits prior,
                        BooleanSupplier cancelled, IntConsumer progress, int budget) throws IOException {
        this.store = store;
        this.ids = ids;
        access = new MappingReadAccess(store.library.appContext());
        revision = AssistRecommendationCache.reviewRevision(store);
        mediaRevision = AssistRecommendationCache.mediaStampRevision(store.db());
        if (!snapshot.currentDefinitions(store)) throw new IllegalStateException("标签映射或忽略设置已变化，请重新读取");
        if (prior != null && (prior.mediaRevision != mediaRevision || !prior.current())) throw new IllegalStateException(STALE);
        vocabulary = prior == null ? AssistRank.load(store.library.appContext(), store.engine)
                .toArray(new AssistRank.Feature[0]) : prior.vocabulary;
        // Estimate a worst-case dense row including array overhead, IDs, stack IDs, mask and sample order.
        boolean keep = (long) ids.length * (64 + 4 * AssistRank.LINKABLE_LIMIT) <= budget;
        rows = prior != null ? prior.rows : keep ? new int[ids.length][] : null;
        boolean reuse = prior != null && rows != null;
        accepted = rows == null ? null : new int[ids.length];
        stacks = new long[ids.length];
        int visible = 0, known = 0, broken = 0;
        for (int from = 0; from < ids.length; from += PAGE) {
            check(cancelled);
            int end = Math.min(ids.length, from + PAGE);
            Page page = page(from, end, reuse, stacks, cancelled);
            visible += page.visible;
            known += page.candidates.size();
            broken += page.damaged;
            for (var entry : page.candidates.entrySet()) {
                int slot = entry.getKey();
                int[] raw = entry.getValue();
                if (rows != null && !reuse) rows[slot] = raw;
                for (int i = 0; i < raw.length; i++) {
                    String key = vocabulary[raw[i] >>> 8].key();
                    Hit hit = hits.computeIfAbsent(key, k -> new Hit(snapshot, k));
                    if (hit.last == slot || !page.allows(ids[slot], key, hit)) continue;
                    hit.last = slot;
                    hit.count++;
                    if (accepted != null) accepted[slot] |= 1 << i;
                }
            }
            progress.accept(end);
        }
        check(cancelled);
        if (!valid() || prior != null && !prior.visibleSlots.equals(visibleSlots)) throw new IllegalStateException(STALE);
        hits.values().removeIf(hit -> hit.count == 0);
        total = visible;
        recognized = known;
        damaged = broken;
    }

    private static void check(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    boolean sameVisibility() { return revision.sameVisibility(store); }
    boolean current() { return sameVisibility() && access.current(); }
    boolean valid() { return current() && revision.equals(AssistRecommendationCache.reviewRevision(store)); }
    int count(String key) { Hit h = hits.get(key); return h == null ? 0 : h.count; }
    Set<String> keys() { return Collections.unmodifiableSet(hits.keySet()); }

    private record Page(int visible, int damaged, Map<Integer, int[]> candidates,
                        Map<Long, Set<String>> rejected, Map<Long, Set<Long>> excluded) {
        boolean allows(long id, String key, Hit hit) {
            return !hit.ignored && !rejected.getOrDefault(id, Set.of()).contains(key)
                    && (hit.target == null || !excluded.getOrDefault(id, Set.of()).contains(hit.target));
        }
    }

    private static String visible() { return AutoTagStore.visible() + " AND m.hidden=0"; }

    private Page page(int from, int end, boolean reuse, long[] stackIds, BooleanSupplier cancelled) throws IOException {
        String[] args = new String[end - from];
        for (int i = from; i < end; i++) args[i - from] = Long.toString(ids[i]);
        String marks = BulkMetadataEdit.marks(args.length);
        var uris = new HashMap<Long, String>();
        var found = new HashMap<Integer, int[]>();
        var fallback = new ArrayList<Long>();
        // Guard against oversized damaged blobs before filling a CursorWindow.
        String payload = reuse ? "" : ",CASE WHEN typeof(c.payload)='blob' AND length(c.payload)<="
                + (15 + vocabulary.length * 4) + " THEN c.payload END";
        String sql = "SELECT m.id,m.uri,m.stack_id,w.media_id" + payload + " FROM media m" + store.join()
                + (reuse ? "" : store.candidateJoin()) + " WHERE " + visible() + " AND m.id IN(" + marks + ")";
        try (Cursor c = store.db().rawQuery(sql, args)) {
            while (c.moveToNext()) {
                long id = c.getLong(0);
                uris.put(id, c.getString(1));
                if (c.isNull(3)) continue;
                int slot = Arrays.binarySearch(ids, from, end, id);
                if (stackIds != null) stackIds[slot] = c.getLong(2);
                int[] decoded = reuse ? rows[slot] : AssistRank.mappingCandidates(store.engine, vocabulary, c.getBlob(4));
                if (decoded != null) found.put(slot, decoded);
                else fallback.add(id);
            }
        }
        Set<Long> allowed = access.readable(uris);
        for (int slot = from; slot < end; slot++) {
            boolean visible = allowed.contains(ids[slot]);
            if (stackIds != null) visibleSlots.set(slot, visible);
            else if (visible != visibleSlots.get(slot)) throw new IllegalStateException(STALE);
        }
        found.keySet().removeIf(slot -> !allowed.contains(ids[slot]));
        fallback.removeIf(id -> !allowed.contains(id));
        int broken = fallback.size();
        if (!reuse && !fallback.isEmpty()) {
            String[] missing = fallback.stream().map(String::valueOf).toArray(String[]::new);
            String query = "SELECT m.id,w.scores FROM media m" + store.join() + " WHERE " + visible()
                    + " AND typeof(w.scores)='blob' AND length(w.scores)<=" + (vocabulary.length + 1)
                    + " AND m.id IN(" + BulkMetadataEdit.marks(missing.length) + ")";
            try (Cursor c = store.db().rawQuery(query, missing)) {
                while (c.moveToNext()) {
                    check(cancelled);
                    byte[] encoded = AssistRank.encodeCandidates(store.library.appContext(), store.engine, c.getBlob(1));
                    int[] decoded = AssistRank.mappingCandidates(store.engine, vocabulary, encoded);
                    if (decoded == null) continue;
                    found.put(Arrays.binarySearch(ids, from, end, c.getLong(0)), decoded);
                    broken--;
                }
            }
        }
        if (found.isEmpty()) return new Page(allowed.size(), broken, found, Map.of(), Map.of());
        String where = " WHERE media_id IN(" + marks + ")";
        return new Page(allowed.size(), broken, found,
                store.relations("assist_rejected", "feature", where, args, c -> c.getString(1)),
                store.relations("autotag_excluded", "tag_id", where, args, c -> c.getLong(1)));
    }

    /** Only the requested feature retains an order. Paged reads never enumerate other media. */
    private record Order(String key, long[] ranked) {}

    List<Sample> samples(String key, int offset, int limit, BooleanSupplier cancelled) throws IOException {
        check(cancelled);
        if (!valid()) throw new IllegalStateException(STALE);
        Hit hit = hits.get(key);
        if (hit == null || offset < 0 || offset >= hit.count || limit <= 0) return List.of();
        Order order = lastOrder;
        if (order == null || !order.key.equals(key)) {
            order = new Order(key, order(key, hit, cancelled));
            check(cancelled);
            lastOrder = order;
        }
        int end = Math.min(hit.count, offset + Math.min(limit, PAGE));
        String[] args = new String[end - offset];
        for (int i = offset; i < end; i++) args[i - offset] = Long.toString(ids[(int) order.ranked[i]]);
        String query = "SELECT m.* FROM media m" + store.join() + " WHERE " + visible()
                + " AND w.media_id IS NOT NULL AND m.id IN(" + BulkMetadataEdit.marks(args.length) + ")";
        var items = new HashMap<Long, Models.MediaItem>();
        var uris = new HashMap<Long, String>();
        for (var item : store.library.rawMedia(query, args, false)) {
            items.put(item.id, item);
            uris.put(item.id, item.uri);
        }
        check(cancelled);
        if (items.size() != args.length || !access.readable(uris).containsAll(items.keySet()) || !valid())
            throw new IllegalStateException(STALE);
        List<Sample> result = new ArrayList<>(args.length);
        for (int i = offset; i < end; i++) {
            long packed = order.ranked[i];
            result.add(new Sample(items.get(ids[(int) packed]), 255 - (int) (packed >>> 32)));
        }
        return result;
    }

    private long[] order(String key, Hit hit, BooleanSupplier cancelled) throws IOException {
        long[] ranked = new long[hit.count];
        int count = 0;
        for (int from = 0; from < ids.length; from += PAGE) {
            check(cancelled);
            int end = Math.min(ids.length, from + PAGE);
            Page page = rows == null ? page(from, end, false, null, cancelled) : null;
            for (int slot = from; slot < end; slot++) {
                int[] raw = page == null ? rows[slot] : page.candidates.get(slot);
                if (raw == null) continue;
                for (int i = 0; i < raw.length; i++) {
                    if (!vocabulary[raw[i] >>> 8].key().equals(key)) continue;
                    if (page == null ? (accepted[slot] & (1 << i)) != 0 : page.allows(ids[slot], key, hit)) {
                        if (count == ranked.length) throw new IllegalStateException(STALE);
                        ranked[count++] = ((long) (255 - (raw[i] & 255)) << 32) | slot;
                    }
                    break;
                }
            }
        }
        if (count != ranked.length) throw new IllegalStateException(STALE);
        Arrays.sort(ranked);
        if (count > 24) diversify(ranked);
        return ranked;
    }

    // Promote high-confidence examples from different stacks, then a few from lower ranks.
    // Move, never duplicate, so paging the remaining hits still covers the exact counted set.
    private void diversify(long[] ranked) {
        var seen = new HashSet<Long>();
        var chosen = new BitSet(ranked.length);
        long[] first = new long[24];
        int n = 0;
        for (int i = 0; i < ranked.length && n < 20; i++) {
            long stack = stacks[(int) ranked[i]];
            if (stack > 0 && !seen.add(stack)) continue;
            chosen.set(i);
            first[n++] = ranked[i];
        }
        for (int part = 1; part <= 4; part++) {
            int i = (int) ((long) (ranked.length - 1) * part / 4);
            if (!chosen.get(i)) {
                chosen.set(i);
                first[n++] = ranked[i];
            }
        }
        int end = ranked.length;
        for (int i = end - 1; i >= 0; i--) if (!chosen.get(i)) ranked[--end] = ranked[i];
        System.arraycopy(first, 0, ranked, 0, n);
    }
}
