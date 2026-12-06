package com.animeshelf.app;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import java.text.CollationKey;
import java.text.Collator;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Shared tag counts, persistent stats cache, ordering, and batched cover resolution. */
public final class TagCatalog {
    static final int MEGA_TAG_THRESHOLD = 2000;
    static final int COVER_BATCH_SIZE = 16;

    private static final String VISIBLE = LibraryQuery.visibleMedia("all");
    private static final String TAG_MEDIA = " FROM media_tags mt CROSS JOIN media m"
            + " WHERE mt.tag_id=t.id AND m.id=mt.media_id AND " + VISIBLE;
    private static final Object CACHE_WRITE_LOCK = new Object();
    private static final Object PENDING_LOCK = new Object();
    private static final Map<Long, PendingEntry> PENDING_CACHE = new HashMap<>();
    private static int pendingDbId;
    private static final ExecutorService CACHE_WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "TagStatsCacheWriter");
        t.setDaemon(true);
        return t;
    });
    private static volatile Boolean windowFunctionsSupported;

    private static final class PendingEntry {
        final int count;
        final String coverUri;
        final long libraryRev;
        final String sortKey;

        PendingEntry(int count, String coverUri, long libraryRev, String sortKey) {
            this.count = count;
            this.coverUri = coverUri;
            this.libraryRev = libraryRev;
            this.sortKey = sortKey;
        }
    }

    static void flushPendingCacheWrites() {
        try {
            Future<?> barrier = CACHE_WRITER.submit(() -> {});
            barrier.get();
        } catch (Exception ignored) {
        }
        synchronized (PENDING_LOCK) {
            PENDING_CACHE.clear();
            pendingDbId = 0;
        }
    }

    private static void clearPendingFor(AppDatabase db) {
        int dbId = System.identityHashCode(db);
        synchronized (PENDING_LOCK) {
            if (pendingDbId == dbId) {
                PENDING_CACHE.clear();
            }
        }
    }

    static final class CatalogResult {
        final List<Models.Tag> rows;
        final boolean stale;
        final long libraryRev;
        final String sortKey;

        CatalogResult(List<Models.Tag> rows, boolean stale, long libraryRev, String sortKey) {
            this.rows = rows;
            this.stale = stale;
            this.libraryRev = libraryRev;
            this.sortKey = sortKey;
        }
    }

    public static List<Models.Tag> load(AppDatabase db, long group, String search, String sort, boolean ascending, boolean untagged) {
        TagCatalogCache.Snapshot snap = TagCatalogCache.snapshot(db);
        List<Models.Tag> rows = read(db, group, search, untagged, true, snap);
        new SortOrder(db, group, rows, snap).apply(rows, sort, ascending);
        return rows;
    }

    static List<Models.Tag> read(AppDatabase db, long group, String search, boolean untagged) {
        return read(db, group, search, untagged, true, TagCatalogCache.snapshot(db));
    }

    static List<Models.Tag> readCatalog(AppDatabase db, long group, boolean untagged) {
        return readCatalogFast(db, group, untagged, TagCatalogCache.snapshot(db), false).rows;
    }

    /**
     * Reads tag catalog using persistent tag_stats_cache.
     * - When cache matches current library_rev: 0 media_tags scan, returns cached counts and covers.
     * - When cache is stale and allowStale is true: returns cached rows immediately (stale=true) for SWR.
     * - When cache is empty or allowStale is false: runs CTE-pushdown aggregation and backfills cache.
     */
    static CatalogResult readCatalogFast(AppDatabase db, long group, boolean untagged,
                                         TagCatalogCache.Snapshot snap, boolean allowStale) {
        SQLiteDatabase sql = db.getReadableDatabase();
        long currentRev = LibrarySchema.readLibraryRevision(sql);
        String sortKey = coverSortKey(db);

        List<Models.Tag> cachedRows = new ArrayList<>();
        int totalTags = 0;
        int cachedCount = 0;
        int freshCount = 0;

        String cacheSql;
        String[] cacheArgs;
        if (group > 0) {
            cacheSql = "SELECT t.id,t.name,t.color,t.created_at,c.media_count,c.cover_uri,c.library_rev,c.sort_key"
                    + " FROM tag_group_items gi JOIN tags t ON t.id=gi.tag_id"
                    + " LEFT JOIN tag_stats_cache c ON c.tag_id=t.id WHERE gi.group_id=?";
            cacheArgs = new String[]{Long.toString(group)};
        } else if (group == TagGroups.UNGROUPED) {
            cacheSql = "SELECT t.id,t.name,t.color,t.created_at,c.media_count,c.cover_uri,c.library_rev,c.sort_key"
                    + " FROM tags t LEFT JOIN tag_stats_cache c ON c.tag_id=t.id"
                    + " WHERE NOT EXISTS(SELECT 1 FROM tag_group_items gi WHERE gi.tag_id=t.id)";
            cacheArgs = null;
        } else {
            cacheSql = "SELECT t.id,t.name,t.color,t.created_at,c.media_count,c.cover_uri,c.library_rev,c.sort_key"
                    + " FROM tags t LEFT JOIN tag_stats_cache c ON c.tag_id=t.id";
            cacheArgs = null;
        }

        int dbId = System.identityHashCode(db);
        Map<Long, PendingEntry> pendingSnapshot = null;
        synchronized (PENDING_LOCK) {
            if (pendingDbId == dbId && !PENDING_CACHE.isEmpty()) {
                pendingSnapshot = new HashMap<>(PENDING_CACHE);
            }
        }

        Map<Long, String> groupNamesMap = snap != null ? snap.groupNamesByTagId : Collections.emptyMap();
        try (Cursor cursor = sql.rawQuery(cacheSql, cacheArgs)) {
            while (cursor.moveToNext()) {
                totalTags++;
                long id = cursor.getLong(0);
                PendingEntry pending = pendingSnapshot != null ? pendingSnapshot.get(id) : null;
                boolean hasRow = !cursor.isNull(4);
                long rowRev = hasRow ? cursor.getLong(6) : -1L;
                int count;
                String coverUri;
                String cachedSortKey;
                if (pending != null && pending.count >= 0 && (!hasRow || pending.libraryRev >= rowRev)) {
                    rowRev = pending.libraryRev;
                    count = pending.count;
                    coverUri = pending.coverUri;
                    cachedSortKey = pending.sortKey;
                } else if (hasRow) {
                    count = cursor.getInt(4);
                    coverUri = cursor.getString(5);
                    cachedSortKey = cursor.getString(7);
                    if (pending != null && pending.count < 0 && pending.libraryRev == rowRev) {
                        coverUri = pending.coverUri;
                        cachedSortKey = pending.sortKey;
                    }
                } else {
                    continue;
                }
                cachedCount++;
                if (currentRev >= 0 && rowRev == currentRev) freshCount++;
                if (count <= 0) continue;
                Models.Tag tag = new Models.Tag();
                tag.id = id;
                tag.name = cursor.getString(1);
                tag.color = TagColors.parse(cursor.getString(2));
                tag.createdAt = cursor.getLong(3);
                tag.count = count;
                tag.coverUri = sortKey.equals(cachedSortKey) ? coverUri : null;
                tag.groupNames = groupNamesMap.get(tag.id);
                cachedRows.add(tag);
            }
        }

        if (totalTags == freshCount && (totalTags == 0 || currentRev >= 0)) {
            appendUntaggedIfNeeded(db, group, "", untagged, false, cachedRows);
            return new CatalogResult(cachedRows, false, currentRev, sortKey);
        }

        if (allowStale && cachedCount > 0) {
            appendUntaggedIfNeeded(db, group, "", untagged, false, cachedRows);
            return new CatalogResult(cachedRows, true, currentRev, sortKey);
        }

        return computeCountsAndCache(db, group, untagged, snap, sortKey);
    }

    /**
     * Recomputes exact tag counts for the given group using CTE filter pushdown and writes results
     * back to tag_stats_cache. Existing cached covers are preserved only when library_rev and sort_key match.
     */
    static CatalogResult computeCountsAndCache(AppDatabase db, long group, boolean untagged,
                                               TagCatalogCache.Snapshot snap, String sortKey) {
        SQLiteDatabase sql = db.getReadableDatabase();
        long revBefore = LibrarySchema.readLibraryRevision(sql);
        String effectiveSortKey = sortKey != null ? sortKey : coverSortKey(db);

        String cteSql;
        String[] cteArgs;
        String countSubquery = "(SELECT COUNT(*) FROM media_tags mt CROSS JOIN media m"
                + " WHERE mt.tag_id=t.id AND m.id=mt.media_id AND " + VISIBLE + ")";
        if (group > 0) {
            cteSql = "WITH scope AS (SELECT tag_id FROM tag_group_items WHERE group_id=?)"
                    + " SELECT t.id,t.name,t.color,t.created_at," + countSubquery + ","
                    + " c.cover_uri,c.library_rev,c.sort_key"
                    + " FROM scope s CROSS JOIN tags t ON t.id=s.tag_id"
                    + " LEFT JOIN tag_stats_cache c ON c.tag_id=t.id";
            cteArgs = new String[]{Long.toString(group)};
        } else if (group == TagGroups.UNGROUPED) {
            cteSql = "WITH scope AS (SELECT t.id AS tag_id FROM tags t"
                    + " WHERE NOT EXISTS(SELECT 1 FROM tag_group_items gi WHERE gi.tag_id=t.id))"
                    + " SELECT t.id,t.name,t.color,t.created_at," + countSubquery + ","
                    + " c.cover_uri,c.library_rev,c.sort_key"
                    + " FROM scope s CROSS JOIN tags t ON t.id=s.tag_id"
                    + " LEFT JOIN tag_stats_cache c ON c.tag_id=t.id";
            cteArgs = null;
        } else {
            cteSql = "WITH counts AS (SELECT mt.tag_id,COUNT(*) AS cnt FROM media_tags mt"
                    + " CROSS JOIN media m ON m.id=mt.media_id WHERE " + VISIBLE + " GROUP BY mt.tag_id)"
                    + " SELECT t.id,t.name,t.color,t.created_at,COALESCE(counts.cnt,0),"
                    + " c.cover_uri,c.library_rev,c.sort_key"
                    + " FROM tags t LEFT JOIN counts ON counts.tag_id=t.id"
                    + " LEFT JOIN tag_stats_cache c ON c.tag_id=t.id";
            cteArgs = null;
        }

        Map<Long, String> groupNamesMap = snap != null ? snap.groupNamesByTagId : Collections.emptyMap();
        List<Models.Tag> visibleRows = new ArrayList<>();
        List<CacheEntry> toWrite = new ArrayList<>();

        try (Cursor cursor = sql.rawQuery(cteSql, cteArgs)) {
            while (cursor.moveToNext()) {
                long id = cursor.getLong(0);
                int count = cursor.getInt(4);
                String existingCover = cursor.getString(5);
                long existingRev = cursor.isNull(6) ? -1L : cursor.getLong(6);
                String existingSort = cursor.getString(7);
                boolean coverValid = revBefore >= 0
                        && existingRev == revBefore
                        && effectiveSortKey.equals(existingSort)
                        && count > 0;
                String keptCover = coverValid ? existingCover : null;
                String keptSort = coverValid && keptCover != null ? effectiveSortKey : "";
                toWrite.add(new CacheEntry(id, count, keptCover, keptSort));
                if (count <= 0) continue;
                Models.Tag tag = new Models.Tag();
                tag.id = id;
                tag.name = cursor.getString(1);
                tag.color = TagColors.parse(cursor.getString(2));
                tag.createdAt = cursor.getLong(3);
                tag.count = count;
                tag.coverUri = keptCover;
                tag.groupNames = groupNamesMap.get(id);
                visibleRows.add(tag);
            }
        }

        if (revBefore >= 0 && !toWrite.isEmpty()) {
            final int dbId = System.identityHashCode(db);
            synchronized (PENDING_LOCK) {
                if (pendingDbId != dbId) {
                    PENDING_CACHE.clear();
                    pendingDbId = dbId;
                }
                for (int i = 0, n = toWrite.size(); i < n; i++) {
                    CacheEntry e = toWrite.get(i);
                    PENDING_CACHE.put(e.tagId, new PendingEntry(e.count, e.coverUri, revBefore, e.sortKey));
                }
            }
            final List<CacheEntry> batch = toWrite;
            final long rev = revBefore;
            CACHE_WRITER.execute(() -> {
                writeStatsCache(db, batch, rev);
                synchronized (PENDING_LOCK) {
                    if (pendingDbId == dbId) {
                        for (int i = 0, n = batch.size(); i < n; i++) {
                            CacheEntry e = batch.get(i);
                            PendingEntry cur = PENDING_CACHE.get(e.tagId);
                            if (cur != null && cur.libraryRev == rev && cur.count == e.count
                                    && Objects.equals(cur.coverUri, e.coverUri)
                                    && Objects.equals(cur.sortKey, e.sortKey)) {
                                PENDING_CACHE.remove(e.tagId);
                            }
                        }
                    }
                }
            });
        }

        appendUntaggedIfNeeded(db, group, "", untagged, false, visibleRows);
        return new CatalogResult(visibleRows, false, revBefore, effectiveSortKey);
    }

    private static final class CacheEntry {
        final long tagId;
        final int count;
        final String coverUri;
        final String sortKey;

        CacheEntry(long tagId, int count, String coverUri, String sortKey) {
            this.tagId = tagId;
            this.count = count;
            this.coverUri = coverUri;
            this.sortKey = sortKey;
        }
    }

    private static void writeStatsCache(AppDatabase db, List<CacheEntry> entries, long expectedRev) {
        synchronized (CACHE_WRITE_LOCK) {
            try {
                SQLiteDatabase wdb = db.getWritableDatabase();
                if (LibrarySchema.readLibraryRevision(wdb) != expectedRev) return;
                wdb.beginTransactionNonExclusive();
                try {
                    if (LibrarySchema.readLibraryRevision(wdb) != expectedRev) return;
                    // Multi-row INSERT OR REPLACE (100 rows * 5 params = 500 <= 999 SQLite limit)
                    // cuts 3,000 JNI roundtrips down to 30 statements (and 50-tag group to 1 statement).
                    final int chunkSize = 100;
                    for (int start = 0, total = entries.size(); start < total; start += chunkSize) {
                        int end = Math.min(start + chunkSize, total);
                        int count = end - start;
                        StringBuilder sb = new StringBuilder(96 + count * 12);
                        sb.append("INSERT OR REPLACE INTO tag_stats_cache(tag_id,media_count,cover_uri,library_rev,sort_key) VALUES");
                        Object[] bindArgs = new Object[count * 5];
                        for (int i = 0; i < count; i++) {
                            if (i > 0) sb.append(',');
                            sb.append("(?,?,?,?,?)");
                            CacheEntry e = entries.get(start + i);
                            int base = i * 5;
                            bindArgs[base] = e.tagId;
                            bindArgs[base + 1] = e.count;
                            bindArgs[base + 2] = e.coverUri;
                            bindArgs[base + 3] = expectedRev;
                            bindArgs[base + 4] = e.sortKey;
                        }
                        wdb.execSQL(sb.toString(), bindArgs);
                    }
                    wdb.setTransactionSuccessful();
                } finally {
                    wdb.endTransaction();
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static List<Models.Tag> read(AppDatabase db, long group, String search, boolean untagged,
                                         boolean includeCovers, TagCatalogCache.Snapshot snap) {
        List<String> args = new ArrayList<>();
        StringBuilder cte = new StringBuilder();
        String from;
        if (group > 0) {
            cte.append("WITH scope AS (SELECT tag_id FROM tag_group_items WHERE group_id=?),");
            args.add(Long.toString(group));
            cte.append(" counts AS (SELECT mt.tag_id,COUNT(*) AS cnt FROM scope s"
                    + " CROSS JOIN media_tags mt ON mt.tag_id=s.tag_id"
                    + " CROSS JOIN media m ON m.id=mt.media_id WHERE " + VISIBLE + " GROUP BY mt.tag_id)");
            from = " FROM scope s CROSS JOIN tags t ON t.id=s.tag_id JOIN counts ON counts.tag_id=t.id";
        } else if (group == TagGroups.UNGROUPED) {
            cte.append("WITH scope AS (SELECT t.id AS tag_id FROM tags t"
                    + " WHERE NOT EXISTS(SELECT 1 FROM tag_group_items gi WHERE gi.tag_id=t.id)),"
                    + " counts AS (SELECT mt.tag_id,COUNT(*) AS cnt FROM scope s"
                    + " CROSS JOIN media_tags mt ON mt.tag_id=s.tag_id"
                    + " CROSS JOIN media m ON m.id=mt.media_id WHERE " + VISIBLE + " GROUP BY mt.tag_id)");
            from = " FROM scope s CROSS JOIN tags t ON t.id=s.tag_id JOIN counts ON counts.tag_id=t.id";
        } else {
            cte.append("WITH counts AS (SELECT mt.tag_id,COUNT(*) AS cnt FROM media_tags mt"
                    + " CROSS JOIN media m ON m.id=mt.media_id WHERE " + VISIBLE + " GROUP BY mt.tag_id)");
            from = " FROM tags t JOIN counts ON counts.tag_id=t.id";
        }

        String where = "1=1";
        if (search != null && !search.trim().isEmpty()) {
            where = "(t.name LIKE ? ESCAPE '\\' OR EXISTS"
                    + "(SELECT 1 FROM tag_aliases a WHERE a.tag_id=t.id AND a.alias LIKE ? ESCAPE '\\'))";
            String term = "%" + LibraryQuery.escape(search.trim()) + "%";
            args.add(term);
            args.add(term);
        }
        String cover = includeCovers ? coverProjection(db) : "NULL";
        String sql = cte + " SELECT t.id,t.name,t.color,t.created_at,counts.cnt," + cover + from + " WHERE " + where;

        Map<Long, String> groupNamesMap = snap != null ? snap.groupNamesByTagId : Collections.emptyMap();
        List<Models.Tag> rows = new ArrayList<>();
        try (Cursor cursor = db.getReadableDatabase().rawQuery(sql, args.toArray(new String[0]))) {
            while (cursor.moveToNext()) {
                int count = cursor.getInt(4);
                if (count == 0) continue;
                Models.Tag tag = new Models.Tag();
                tag.id = cursor.getLong(0);
                tag.name = cursor.getString(1);
                tag.color = TagColors.parse(cursor.getString(2));
                tag.createdAt = cursor.getLong(3);
                tag.count = count;
                tag.coverUri = cursor.getString(5);
                tag.groupNames = groupNamesMap.get(tag.id);
                rows.add(tag);
            }
        }
        appendUntaggedIfNeeded(db, group, search, untagged, includeCovers, rows);
        return rows;
    }

    private static void appendUntaggedIfNeeded(AppDatabase db, long group, String search,
                                               boolean untagged, boolean includeCover, List<Models.Tag> rows) {
        if (untagged && group == TagGroups.ALL
                && (search == null || search.isEmpty() || "无标签".contains(search) || "未标注".contains(search))) {
            LibraryQuery query = new LibraryQuery();
            query.filter = "untagged";
            int count = query.count(db);
            if (count > 0) {
                Models.Tag tag = new Models.Tag();
                tag.name = "无标签";
                tag.count = count;
                if (includeCover) tag.coverUri = db.firstCover(query);
                rows.add(tag);
            }
        }
    }

    static String coverSortKey(AppDatabase db) {
        LibraryQuery order = new LibraryQuery();
        DisplayOptions.readOrder(db.displayPreferences(), order);
        return coverSortKey(order);
    }

    private static String coverSortKey(LibraryQuery order) {
        return order.sort + ":" + (order.isAscending() ? "1" : "0")
                + ("name".equals(order.sort) ? ":" + order.grouping + ":" + order.namePrefixChars : "");
    }

    static String coverProjection(AppDatabase db) {
        LibraryQuery order = new LibraryQuery();
        DisplayOptions.readOrder(db.displayPreferences(), order);
        return "COALESCE((SELECT m.uri FROM media m WHERE m.id=t.cover_media_id AND " + VISIBLE
                + " AND EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id=t.id)),"
                + "(SELECT m.uri" + TAG_MEDIA + " ORDER BY " + defaultCoverOrder(order) + " LIMIT 1))";
    }

    static String coverUri(AppDatabase db, long tag, String coverProjection) {
        if (tag == 0) {
            LibraryQuery query = new LibraryQuery();
            query.filter = "untagged";
            return db.firstCover(query);
        }
        try (Cursor row = db.getReadableDatabase().rawQuery("SELECT " + coverProjection + " FROM tags t WHERE t.id=?",
                new String[]{Long.toString(tag)})) {
            return row.moveToFirst() ? row.getString(0) : null;
        }
    }

    /**
     * Resolves covers for a batch of visible tag IDs (typically 12-16):
     * 1) Manual cover overrides in a single batch query;
     * 2) Mega-tags (>= 2000 media) via covering-index EXISTS + LIMIT 1 fast path (0 TEMP B-TREE);
     * 3) Normal tags via ROW_NUMBER() window batch query (with SQLite < 3.25 safe fallback);
     * 4) Persists resolved covers to tag_stats_cache if library_rev is unchanged.
     */
    static Map<Long, String> resolveCoversBatch(AppDatabase db, List<Long> tagIds) {
        return resolveCoversBatch(db, tagIds, null, null);
    }

    static Map<Long, String> resolveCoversBatch(AppDatabase db, List<Long> tagIds, String sortKey,
                                                Map<Long, Integer> counts) {
        if (tagIds == null || tagIds.isEmpty()) return Collections.emptyMap();

        Map<Long, String> resolved = new HashMap<>(tagIds.size() * 2);
        List<Long> positive = new ArrayList<>(tagIds.size());
        Set<Long> seen = new HashSet<>(tagIds.size() * 2);
        boolean includeUntagged = false;
        for (int i = 0; i < tagIds.size(); i++) {
            long id = tagIds.get(i);
            if (!seen.add(id)) continue;
            if (id == 0L) includeUntagged = true;
            else if (id > 0L) positive.add(id);
        }

        if (includeUntagged) {
            LibraryQuery q = new LibraryQuery();
            q.filter = "untagged";
            String untaggedCover = db.firstCover(q);
            if (untaggedCover != null) resolved.put(0L, untaggedCover);
        }
        if (positive.isEmpty()) return resolved;

        SQLiteDatabase sql = db.getReadableDatabase();
        long revBefore = LibrarySchema.readLibraryRevision(sql);
        LibraryQuery order = new LibraryQuery();
        DisplayOptions.readOrder(db.displayPreferences(), order);
        String effectiveSortKey = (sortKey != null && !sortKey.isEmpty()) ? sortKey : coverSortKey(order);

        // 1. Batch manual covers (cover_media_id > 0)
        for (int start = 0; start < positive.size(); start += 400) {
            List<Long> chunk = positive.subList(start, Math.min(start + 400, positive.size()));
            String[] args = toStringArgs(chunk);
            String manualSql = "SELECT t.id,m.uri FROM tags t JOIN media m ON m.id=t.cover_media_id"
                    + " WHERE t.id IN (" + BulkMetadataEdit.marks(chunk.size()) + ")"
                    + " AND t.cover_media_id>0 AND " + VISIBLE
                    + " AND EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id=t.id)";
            try (Cursor c = sql.rawQuery(manualSql, args)) {
                while (c.moveToNext()) {
                    String uri = c.getString(1);
                    if (uri != null) resolved.put(c.getLong(0), uri);
                }
            }
        }

        // Partition remaining unresolved tags into mega-tags and normal tags
        List<Long> remaining = new ArrayList<>(positive.size());
        for (int i = 0; i < positive.size(); i++) {
            long id = positive.get(i);
            if (!resolved.containsKey(id)) remaining.add(id);
        }

        Map<Long, Integer> countLookup = counts;
        if (!remaining.isEmpty()) {
            if (countLookup == null) {
                countLookup = readCachedCounts(db, sql, remaining, revBefore);
            }
            boolean fastPathEligible = canUseIndexCoverFastPath(order);
            List<Long> megaTags = new ArrayList<>();
            List<Long> normalTags = new ArrayList<>();
            for (int i = 0; i < remaining.size(); i++) {
                long id = remaining.get(i);
                int cnt = countLookup.getOrDefault(id, 0);
                if (fastPathEligible && cnt >= MEGA_TAG_THRESHOLD) {
                    megaTags.add(id);
                } else {
                    normalTags.add(id);
                }
            }

            // 2. Mega-tag fast path: scan covering media index in order + EXISTS probe via PK
            if (!megaTags.isEmpty()) {
                String megaSql = megaTagCoverSql(order);
                for (int i = 0; i < megaTags.size(); i++) {
                    long id = megaTags.get(i);
                    try (Cursor c = sql.rawQuery(megaSql, new String[]{Long.toString(id)})) {
                        if (c.moveToFirst()) {
                            String uri = c.getString(0);
                            if (uri != null) resolved.put(id, uri);
                        }
                    }
                }
            }

            // 3. Normal tags: batched window query (SQLite >= 3.25 and non-custom sort) or safe fallback
            if (!normalTags.isEmpty()) {
                boolean useWindow = !"custom".equals(order.sort) && supportsWindowFunctions(sql);
                String orderExpr = defaultCoverOrder(order);
                if (useWindow) {
                    for (int start = 0; start < normalTags.size(); start += COVER_BATCH_SIZE) {
                        List<Long> chunk = normalTags.subList(start, Math.min(start + COVER_BATCH_SIZE, normalTags.size()));
                        String[] args = toStringArgs(chunk);
                        String windowSql = "SELECT tag_id,uri FROM ("
                                + "SELECT mt.tag_id,m.uri,"
                                + "ROW_NUMBER() OVER (PARTITION BY mt.tag_id ORDER BY " + orderExpr + ") AS rn"
                                + " FROM media_tags mt JOIN media m ON m.id=mt.media_id"
                                + " WHERE mt.tag_id IN (" + BulkMetadataEdit.marks(chunk.size()) + ") AND " + VISIBLE
                                + ") WHERE rn=1";
                        try (Cursor c = sql.rawQuery(windowSql, args)) {
                            while (c.moveToNext()) {
                                String uri = c.getString(1);
                                if (uri != null) resolved.put(c.getLong(0), uri);
                            }
                        }
                    }
                } else {
                    String fallbackSql = "SELECT m.uri FROM media_tags mt CROSS JOIN media m"
                            + " WHERE mt.tag_id=? AND m.id=mt.media_id AND " + VISIBLE
                            + " ORDER BY " + orderExpr + " LIMIT 1";
                    for (int i = 0; i < normalTags.size(); i++) {
                        long id = normalTags.get(i);
                        try (Cursor c = sql.rawQuery(fallbackSql, new String[]{Long.toString(id)})) {
                            if (c.moveToFirst()) {
                                String uri = c.getString(0);
                                if (uri != null) resolved.put(id, uri);
                            }
                        }
                    }
                }
            }
        }

        // 4. Writeback resolved covers to tag_stats_cache asynchronously when library_rev is still current
        if (revBefore >= 0 && !resolved.isEmpty()) {
            final int dbId = System.identityHashCode(db);
            final Map<Long, String> toPersist = new HashMap<>(resolved);
            final long rev = revBefore;
            final String key = effectiveSortKey;
            synchronized (PENDING_LOCK) {
                if (pendingDbId != dbId) {
                    PENDING_CACHE.clear();
                    pendingDbId = dbId;
                }
                for (Map.Entry<Long, String> entry : toPersist.entrySet()) {
                    long tagId = entry.getKey();
                    String uri = entry.getValue();
                    if (tagId <= 0L || uri == null) continue;
                    PendingEntry prev = PENDING_CACHE.get(tagId);
                    Integer knownCount = countLookup != null ? countLookup.get(tagId) : null;
                    if (prev != null && prev.libraryRev == rev && prev.count >= 0) {
                        PENDING_CACHE.put(tagId, new PendingEntry(prev.count, uri, rev, key));
                    } else if (knownCount != null) {
                        PENDING_CACHE.put(tagId, new PendingEntry(knownCount, uri, rev, key));
                    } else {
                        PENDING_CACHE.put(tagId, new PendingEntry(-1, uri, rev, key));
                    }
                }
            }
            CACHE_WRITER.execute(() -> {
                persistCoversToCache(db, toPersist, rev, key);
                synchronized (PENDING_LOCK) {
                    if (pendingDbId == dbId) {
                        for (Map.Entry<Long, String> entry : toPersist.entrySet()) {
                            long tagId = entry.getKey();
                            String uri = entry.getValue();
                            PendingEntry cur = PENDING_CACHE.get(tagId);
                            if (cur != null && cur.libraryRev == rev
                                    && Objects.equals(cur.coverUri, uri)
                                    && Objects.equals(cur.sortKey, key)) {
                                PENDING_CACHE.remove(tagId);
                            }
                        }
                    }
                }
            });
        }
        return resolved;
    }

    static boolean canUseIndexCoverFastPath(LibraryQuery order) {
        if (order == null) return false;
        switch (order.sort) {
            case "modified":
            case "date":
            case "manual":
            case "taken":
            case "takenModified":
            case "size":
            case "rating":
            case "path":
                return true;
            case "name":
                return "none".equals(order.grouping);
            default:
                return false;
        }
    }

    static String megaTagCoverSql(LibraryQuery order) {
        return "SELECT m.uri FROM media m WHERE " + VISIBLE
                + " AND EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id=?)"
                + " ORDER BY " + order.order() + " LIMIT 1";
    }

    private static Map<Long, Integer> readCachedCounts(AppDatabase db, SQLiteDatabase sql,
                                                       List<Long> ids, long currentRev) {
        Map<Long, Integer> map = new HashMap<>(ids.size() * 2);
        for (int start = 0; start < ids.size(); start += 400) {
            List<Long> chunk = ids.subList(start, Math.min(start + 400, ids.size()));
            try (Cursor c = sql.rawQuery(
                    "SELECT tag_id,media_count FROM tag_stats_cache WHERE tag_id IN ("
                            + BulkMetadataEdit.marks(chunk.size()) + ")",
                    toStringArgs(chunk))) {
                while (c.moveToNext()) map.put(c.getLong(0), c.getInt(1));
            }
        }
        int dbId = System.identityHashCode(db);
        synchronized (PENDING_LOCK) {
            if (pendingDbId == dbId && !PENDING_CACHE.isEmpty()) {
                for (int i = 0; i < ids.size(); i++) {
                    long id = ids.get(i);
                    PendingEntry e = PENDING_CACHE.get(id);
                    if (e != null && e.count >= 0 && (currentRev < 0 || e.libraryRev == currentRev)) {
                        map.put(id, e.count);
                    }
                }
            }
        }
        return map;
    }

    private static void persistCoversToCache(AppDatabase db, Map<Long, String> resolved,
                                             long expectedRev, String sortKey) {
        synchronized (CACHE_WRITE_LOCK) {
            try {
                SQLiteDatabase wdb = db.getWritableDatabase();
                if (LibrarySchema.readLibraryRevision(wdb) != expectedRev) return;
                wdb.beginTransactionNonExclusive();
                try {
                    if (LibrarySchema.readLibraryRevision(wdb) != expectedRev) return;
                    try (SQLiteStatement st = wdb.compileStatement(
                            "UPDATE tag_stats_cache SET cover_uri=?,sort_key=? WHERE tag_id=? AND library_rev=?")) {
                        for (Map.Entry<Long, String> entry : resolved.entrySet()) {
                            long tagId = entry.getKey();
                            String uri = entry.getValue();
                            if (tagId <= 0L || uri == null) continue;
                            st.bindString(1, uri);
                            st.bindString(2, sortKey);
                            st.bindLong(3, tagId);
                            st.bindLong(4, expectedRev);
                            st.executeUpdateDelete();
                        }
                    }
                    wdb.setTransactionSuccessful();
                } finally {
                    wdb.endTransaction();
                }
            } catch (Exception ignored) {
            }
        }
    }

    static boolean supportsWindowFunctions(SQLiteDatabase sql) {
        Boolean cached = windowFunctionsSupported;
        if (cached != null) return cached;
        boolean supported = false;
        try (Cursor c = sql.rawQuery("SELECT sqlite_version()", null)) {
            if (c.moveToFirst()) {
                String ver = c.getString(0);
                if (ver != null) {
                    String[] parts = ver.split("\\.");
                    int major = parts.length > 0 ? Integer.parseInt(parts[0]) : 0;
                    int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
                    supported = major > 3 || (major == 3 && minor >= 25);
                }
            }
        } catch (Exception ignored) {
        }
        windowFunctionsSupported = supported;
        return supported;
    }

    private static String[] toStringArgs(List<Long> ids) {
        String[] args = new String[ids.size()];
        for (int i = 0; i < ids.size(); i++) args[i] = Long.toString(ids.get(i));
        return args;
    }

    static void resetCovers(AppDatabase db, List<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        clearPendingFor(db);
        SQLiteDatabase sql = db.getWritableDatabase();
        sql.beginTransaction();
        try {
            for (int start = 0; start < ids.size(); start += 400) {
                List<Long> batch = ids.subList(start, Math.min(start + 400, ids.size()));
                String marks = BulkMetadataEdit.marks(batch.size());
                Object[] args = batch.toArray();
                sql.execSQL("UPDATE tags SET cover_media_id=0 WHERE id IN (" + marks + ")", args);
                sql.execSQL("DELETE FROM tag_stats_cache WHERE tag_id IN (" + marks + ")", args);
            }
            LibrarySchema.bumpLibraryRevision(sql);
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
    }

    private static String defaultCoverOrder(LibraryQuery order) {
        if (!"custom".equals(order.sort)) return order.order();
        LibraryQuery copy = LibraryQuery.parse(order.json());
        copy.sort = "modified";
        String scope = CustomOrder.scopeForTagColumn("mt.tag_id");
        String saved = "SELECT position FROM custom_media_order co WHERE co.scope=" + scope;
        String hasOrder = "EXISTS(" + saved + ")";
        return "COALESCE((" + saved + " AND co.media_id=m.id),2147483647) ASC,"
                + "CASE WHEN " + hasOrder + " THEN m.date_modified END DESC,"
                + "CASE WHEN " + hasOrder + " THEN m.id END DESC," + copy.order();
    }

    static final class SortOrder {
        private final Set<Long> pins;
        private final Map<Long, Integer> custom;
        private final TagCatalogCache.Snapshot snapshot;
        private Map<Long, CollationKey> localKeys;

        SortOrder(AppDatabase db, long group, List<Models.Tag> rows) {
            this(db, group, rows, TagCatalogCache.peekIfValid(db));
        }

        SortOrder(AppDatabase db, long group, List<Models.Tag> rows, TagCatalogCache.Snapshot snapshot) {
            this.pins = CategoryOrderEditor.tagPins(db);
            this.custom = CategoryOrderEditor.tagRanks(db, group);
            this.snapshot = snapshot;
        }

        private CollationKey collationKey(Models.Tag tag, Map<Long, CollationKey> snapKeys, Collator[] lazyCollator) {
            if (snapKeys != null) {
                CollationKey key = snapKeys.get(tag.id);
                if (key != null) return key;
            }
            if (localKeys != null) {
                CollationKey key = localKeys.get(tag.id);
                if (key != null) return key;
            } else {
                localKeys = new HashMap<>();
            }
            if (lazyCollator[0] == null) lazyCollator[0] = Collator.getInstance(Locale.CHINA);
            CollationKey computed = lazyCollator[0].getCollationKey(tag.name == null ? "" : tag.name);
            localKeys.put(tag.id, computed);
            return computed;
        }

        void apply(List<Models.Tag> rows, String sort, boolean ascending) {
            if (rows == null || rows.size() <= 1) return;
            Comparator<Models.Tag> order;
            if ("count".equals(sort)) {
                Comparator<Models.Tag> tie = Comparator.comparing(
                                (Models.Tag tag) -> tag.name == null ? "" : tag.name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparingLong(tag -> tag.id);
                order = Comparator.comparingInt((Models.Tag tag) -> tag.count).thenComparing(tie);
                if (!ascending) order = order.reversed();
            } else if ("created".equals(sort)) {
                Comparator<Models.Tag> tie = Comparator.comparing(
                                (Models.Tag tag) -> tag.name == null ? "" : tag.name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparingLong(tag -> tag.id);
                order = Comparator.comparingLong((Models.Tag tag) -> tag.createdAt).thenComparing(tie);
                if (!ascending) order = order.reversed();
            } else if ("custom".equals(sort)) {
                Comparator<Models.Tag> tie = Comparator.comparing(
                                (Models.Tag tag) -> tag.name == null ? "" : tag.name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparingLong(tag -> tag.id);
                if (!ascending) tie = tie.reversed();
                order = Comparator.comparingInt((Models.Tag tag) -> {
                    Integer rank = custom.get(tag.id);
                    return rank == null ? Integer.MAX_VALUE : (ascending ? rank : -rank);
                }).thenComparing(Comparator.comparingLong((Models.Tag tag) -> tag.createdAt).reversed())
                        .thenComparing(tie);
            } else {
                // Lazy & snapshot-cached Locale.CHINA CollationKey only for "name" sorting
                Map<Long, CollationKey> snapKeys = snapshot != null ? snapshot.collationKeys() : null;
                Collator[] lazyCollator = new Collator[1];
                for (int i = 0; i < rows.size(); i++) {
                    collationKey(rows.get(i), snapKeys, lazyCollator);
                }
                Comparator<Models.Tag> byName = (a, b) -> {
                    CollationKey ka = collationKey(a, snapKeys, lazyCollator);
                    CollationKey kb = collationKey(b, snapKeys, lazyCollator);
                    int cmp = ka.compareTo(kb);
                    return cmp != 0 ? cmp : Long.compare(a.id, b.id);
                };
                order = ascending ? byName : byName.reversed();
            }
            rows.sort(Comparator.comparing((Models.Tag tag) -> tag.id == 0)
                    .thenComparing(tag -> !pins.contains(tag.id))
                    .thenComparing(order));
        }
    }

    public static void cover(AppDatabase db, long tag, long media) {
        if (db.getTag(tag) == null) throw new IllegalArgumentException("标签已不存在");
        if (media != 0 && !CategoryCovers.available(db, media)) {
            throw new IllegalArgumentException("封面图片不可用，请重新选择");
        }
        if (media != 0) {
            try (Cursor q = db.getReadableDatabase().rawQuery(
                    "SELECT 1 FROM media_tags WHERE tag_id=? AND media_id=?",
                    new String[]{Long.toString(tag), Long.toString(media)})) {
                if (!q.moveToFirst()) throw new IllegalArgumentException("封面需选择带有该标签的图片");
            }
        }
        clearPendingFor(db);
        SQLiteDatabase sql = db.getWritableDatabase();
        sql.beginTransaction();
        try {
            ContentValues values = new ContentValues();
            values.put("cover_media_id", media);
            sql.update("tags", values, "id=?", new String[]{Long.toString(tag)});
            sql.delete("tag_stats_cache", "tag_id=?", new String[]{Long.toString(tag)});
            LibrarySchema.bumpLibraryRevision(sql);
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
    }
}
