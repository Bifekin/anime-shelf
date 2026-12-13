package com.animeshelf.app;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.hidden.HiddenSql;
import java.lang.ref.WeakReference;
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
    // Only non-hidden counts and URIs are persisted. Discard pre-filter cache rows
    // even when upgrading the app leaves library_rev unchanged.
    static final String STICKY_COVER_SORT_KEY = "sticky_visible_v2";
    private static final String CACHE_JOIN = " LEFT JOIN tag_stats_cache c ON c.tag_id=t.id"
            + " AND c.sort_key='" + STICKY_COVER_SORT_KEY + "'";

    private static String visible(String alias, boolean showHidden) {
        return alias + ".deleted=0 AND " + alias + ".excluded=0 AND " + alias + ".offline=0"
                + (showHidden ? "" : " AND " + alias + ".hidden=0") + HiddenSql.notPending(alias);
    }

    // Both ends of this ordered index have the same all-zero prefix iff every media
    // row has that prefix. NULLs and non-standard flag values must also force validation.
    // Keep these uncorrelated checks in the same statement as the count: a hide can
    // begin between two queries even before media.hidden changes.
    static final String ALL_VISIBLE =
            "NOT EXISTS(SELECT 1 FROM hidden_records)"
            // onConfigure enables enforcement, but pre-migration tables may not declare
            // this constraint. Recognize only our known DDL and fail closed otherwise.
            + " AND EXISTS(SELECT 1 FROM sqlite_master WHERE type='table' AND name='media_tags'"
            + " AND instr(sql,'FOREIGN KEY(media_id) REFERENCES media(id) ON DELETE CASCADE')>0)"
            + " AND EXISTS(SELECT 1 FROM sqlite_master WHERE type='index' AND name='idx_media_hidden_state')"
            + " AND (SELECT deleted=0 AND excluded=0 AND hidden=0 AND offline=0"
            + " FROM media ORDER BY deleted,excluded,hidden,offline LIMIT 1)"
            + " AND (SELECT deleted=0 AND excluded=0 AND hidden=0 AND offline=0"
            + " FROM media ORDER BY deleted DESC,excluded DESC,hidden DESC,offline DESC LIMIT 1)";

    static String groupStatsSql(boolean showHidden) {
        // Older databases can lack the media foreign key or an index. Only count
        // links directly with enforced membership and an all-visible library. Avoid
        // INDEXED BY here: a missing index must not make the statement fail to parse.
        return "SELECT gi.tag_id,COUNT(mt.media_id) AS cnt,MAX(mt.media_id) AS latest_id"
                + " FROM tag_group_items gi"
                + " LEFT JOIN media_tags mt ON mt.tag_id=gi.tag_id"
                + " AND ((" + ALL_VISIBLE + ") OR EXISTS(SELECT 1 FROM media m"
                + " WHERE m.id=mt.media_id AND " + visible("m", showHidden) + "))"
                + " WHERE gi.group_id=? GROUP BY gi.tag_id";
    }

    private static boolean canShowStale(SQLiteDatabase sql) {
        // A previous URI can point to a now-hidden file, including one in transit.
        try (Cursor c = sql.rawQuery("SELECT 1 FROM media WHERE deleted=0 AND excluded=0"
                + " AND hidden=1 AND offline=0 UNION ALL SELECT 1 FROM hidden_records WHERE state<>1 LIMIT 1", null)) {
            return !c.moveToFirst();
        }
    }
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
    private static volatile UntaggedStats untaggedStats;

    private record UntaggedStats(WeakReference<SQLiteDatabase> database, long revision, String scope,
                                 int count, String coverUri) {}

    private static final class PendingEntry {
        final long tagId;
        final int count;
        final long coverMediaId;
        final String coverUri;
        final long libraryRev;
        final String sortKey;

        PendingEntry(long tagId, int count, long coverMediaId, String coverUri, long libraryRev, String sortKey) {
            this.tagId = tagId;
            this.count = count;
            this.coverMediaId = coverMediaId;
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
        untaggedStats = null;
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
        String sortKey = STICKY_COVER_SORT_KEY;
        if (HiddenPrefs.showHiddenInApp()) {
            return computeCountsAndCache(db, group, untagged, snap, sortKey, currentRev);
        }

        List<Models.Tag> cachedRows = new ArrayList<>();
        int totalTags = 0;
        int cachedCount = 0;
        int freshCount = 0;

        String cacheSql;
        String[] cacheArgs;
        if (group > 0) {
            cacheSql = "SELECT t.id,t.name,t.color,t.created_at,c.media_count,c.cover_uri,c.library_rev"
                    + " FROM tag_group_items gi JOIN tags t ON t.id=gi.tag_id"
                    + CACHE_JOIN + " WHERE gi.group_id=?";
            cacheArgs = new String[]{Long.toString(group)};
        } else if (group == TagGroups.UNGROUPED) {
            cacheSql = "SELECT t.id,t.name,t.color,t.created_at,c.media_count,c.cover_uri,c.library_rev"
                    + " FROM tags t" + CACHE_JOIN
                    + " WHERE NOT EXISTS(SELECT 1 FROM tag_group_items gi WHERE gi.tag_id=t.id)";
            cacheArgs = null;
        } else {
            cacheSql = "SELECT t.id,t.name,t.color,t.created_at,c.media_count,c.cover_uri,c.library_rev"
                    + " FROM tags t" + CACHE_JOIN;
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
                // An exact read recomputes the whole scope on its first miss.
                if (!allowStale && rowRev != currentRev && (pending == null || pending.count < 0
                        || pending.libraryRev != currentRev)) break;
                int count;
                String coverUri;
                if (pending != null && pending.count >= 0 && (!hasRow || pending.libraryRev >= rowRev)) {
                    rowRev = pending.libraryRev;
                    count = pending.count;
                    coverUri = pending.coverUri;
                } else if (hasRow) {
                    count = cursor.getInt(4);
                    coverUri = cursor.getString(5);
                    if (pending != null && pending.count < 0 && pending.libraryRev == rowRev) {
                        coverUri = pending.coverUri;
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
                tag.coverUri = (coverUri != null && !coverUri.isEmpty()) ? coverUri : null;
                tag.groupNames = groupNamesMap.get(tag.id);
                cachedRows.add(tag);
            }
        }

        if (totalTags == freshCount && (totalTags == 0 || currentRev >= 0)) {
            appendUntaggedIfNeeded(db, group, "", untagged, true, cachedRows, currentRev);
            return new CatalogResult(cachedRows, false, currentRev, sortKey);
        }

        if (allowStale && cachedCount > 0 && canShowStale(sql)) {
            appendUntaggedIfNeeded(db, group, "", untagged, true, cachedRows, currentRev);
            return new CatalogResult(cachedRows, true, currentRev, sortKey);
        }

        return computeCountsAndCache(db, group, untagged, snap, sortKey, currentRev);
    }

    /**
     * Recomputes exact tag counts and resolves covers in a single query with 3-tier sticky priority:
     * manual (tags.cover_media_id) > surviving sticky (tag_stats_cache.cover_media_id) > latest (MAX(mt.media_id)).
     */
    static CatalogResult computeCountsAndCache(AppDatabase db, long group, boolean untagged,
                                               TagCatalogCache.Snapshot snap, String sortKey) {
        return computeCountsAndCache(db, group, untagged, snap, sortKey,
                LibrarySchema.readLibraryRevision(db.getReadableDatabase()));
    }

    private static CatalogResult computeCountsAndCache(AppDatabase db, long group, boolean untagged,
                                                       TagCatalogCache.Snapshot snap, String sortKey, long revBefore) {
        SQLiteDatabase sql = db.getReadableDatabase();
        String effectiveSortKey = STICKY_COVER_SORT_KEY;
        boolean showHidden = HiddenPrefs.showHiddenInApp();
        String visible = visible("m", showHidden);

        // Resolve each candidate once for both the media id and URI. Skip the sticky lookup
        // when the manual candidate still belongs to the tag.
        String resolvedCoverCols = "COALESCE(mm.id,ms.id,ml.id,0),COALESCE(mm.uri,ms.uri,ml.uri)";
        String coverJoins =
                " LEFT JOIN tag_stats_cache c ON c.tag_id=t.id"
                + " LEFT JOIN media mm ON mm.id=t.cover_media_id AND t.cover_media_id>0"
                + " AND " + visible("mm", showHidden)
                + " AND EXISTS(SELECT 1 FROM media_tags mtm WHERE mtm.tag_id=t.id AND mtm.media_id=mm.id)"
                + " LEFT JOIN media ms ON ms.id=c.cover_media_id AND c.cover_media_id>0 AND mm.id IS NULL"
                + " AND " + visible("ms", showHidden)
                + " AND EXISTS(SELECT 1 FROM media_tags mts WHERE mts.tag_id=t.id AND mts.media_id=ms.id)"
                + " LEFT JOIN media ml ON ml.id=s.latest_id AND mm.id IS NULL AND ms.id IS NULL";

        String cteSql;
        String[] cteArgs;
        if (group > 0) {
            // Group by the ordered (group_id,tag_id) key. The left joins retain empty tags
            // for the stats cache without a second walk of the group or a temporary sort.
            cteSql = "WITH stats AS (" + groupStatsSql(showHidden) + ")"
                    + " SELECT t.id,t.name,t.color,t.created_at,s.cnt," + resolvedCoverCols
                    + " FROM stats s CROSS JOIN tags t ON t.id=s.tag_id" + coverJoins;
            cteArgs = new String[]{Long.toString(group)};
        } else if (group == TagGroups.UNGROUPED) {
            cteSql = "WITH scope AS (SELECT t.id AS tag_id FROM tags t"
                    + "  WHERE NOT EXISTS(SELECT 1 FROM tag_group_items gi WHERE gi.tag_id=t.id)),"
                    + " stats AS (SELECT mt.tag_id,COUNT(*) AS cnt,MAX(mt.media_id) AS latest_id"
                    + "  FROM scope sc CROSS JOIN media_tags mt ON mt.tag_id=sc.tag_id"
                    + "  CROSS JOIN media m ON m.id=mt.media_id WHERE " + visible + " GROUP BY mt.tag_id)"
                    + " SELECT t.id,t.name,t.color,t.created_at,COALESCE(s.cnt,0)," + resolvedCoverCols
                    + " FROM scope sc CROSS JOIN tags t ON t.id=sc.tag_id"
                    + " LEFT JOIN stats s ON s.tag_id=t.id" + coverJoins;
            cteArgs = null;
        } else {
            cteSql = "WITH stats AS (SELECT mt.tag_id,COUNT(*) AS cnt,MAX(mt.media_id) AS latest_id"
                    + "  FROM media_tags mt CROSS JOIN media m ON m.id=mt.media_id WHERE " + visible + " GROUP BY mt.tag_id)"
                    + " SELECT t.id,t.name,t.color,t.created_at,COALESCE(s.cnt,0)," + resolvedCoverCols
                    + " FROM tags t LEFT JOIN stats s ON s.tag_id=t.id" + coverJoins;
            cteArgs = null;
        }

        Map<Long, String> groupNamesMap = snap != null ? snap.groupNamesByTagId : Collections.emptyMap();
        List<Models.Tag> visibleRows = new ArrayList<>();
        List<PendingEntry> toWrite = new ArrayList<>();

        try (Cursor cursor = sql.rawQuery(cteSql, cteArgs)) {
            while (cursor.moveToNext()) {
                long id = cursor.getLong(0);
                int count = cursor.getInt(4);
                long coverId = count > 0 ? cursor.getLong(5) : 0L;
                String coverUri = count > 0 ? cursor.getString(6) : null;
                if (coverUri != null && coverUri.isEmpty()) coverUri = null;
                if (coverUri == null) coverId = 0L;
                toWrite.add(new PendingEntry(id, count, coverId, coverUri, revBefore, effectiveSortKey));
                if (count <= 0) continue;
                Models.Tag tag = new Models.Tag();
                tag.id = id;
                tag.name = cursor.getString(1);
                tag.color = TagColors.parse(cursor.getString(2));
                tag.createdAt = cursor.getLong(3);
                tag.count = count;
                tag.coverUri = coverUri;
                tag.groupNames = groupNamesMap.get(id);
                visibleRows.add(tag);
            }
        }

        if (!showHidden && revBefore >= 0 && !toWrite.isEmpty()) {
            final int dbId = System.identityHashCode(db);
            synchronized (PENDING_LOCK) {
                if (pendingDbId != dbId) {
                    PENDING_CACHE.clear();
                    pendingDbId = dbId;
                }
                for (int i = 0, n = toWrite.size(); i < n; i++) {
                    PendingEntry e = toWrite.get(i);
                    PENDING_CACHE.put(e.tagId, e);
                }
            }
            final List<PendingEntry> batch = toWrite;
            final long rev = revBefore;
            CACHE_WRITER.execute(() -> {
                writeStatsCache(db, batch, rev);
                synchronized (PENDING_LOCK) {
                    if (pendingDbId == dbId) {
                        for (int i = 0, n = batch.size(); i < n; i++) {
                            PendingEntry e = batch.get(i);
                            if (PENDING_CACHE.get(e.tagId) == e) PENDING_CACHE.remove(e.tagId);
                        }
                    }
                }
            });
        }

        appendUntaggedIfNeeded(db, group, "", untagged, true, visibleRows, revBefore);
        return new CatalogResult(visibleRows, false, revBefore, effectiveSortKey);
    }

    private static void writeStatsCache(AppDatabase db, List<PendingEntry> entries, long expectedRev) {
        synchronized (CACHE_WRITE_LOCK) {
            try {
                SQLiteDatabase wdb = db.getWritableDatabase();
                if (LibrarySchema.readLibraryRevision(wdb) != expectedRev) return;
                wdb.beginTransactionNonExclusive();
                try {
                    if (LibrarySchema.readLibraryRevision(wdb) != expectedRev) return;
                    // Multi-row INSERT OR REPLACE (100 rows * 6 params = 600 <= 999 SQLite limit)
                    final int chunkSize = 100;
                    for (int start = 0, total = entries.size(); start < total; start += chunkSize) {
                        int end = Math.min(start + chunkSize, total);
                        int count = end - start;
                        StringBuilder sb = new StringBuilder(112 + count * 14);
                        sb.append("INSERT OR REPLACE INTO tag_stats_cache(tag_id,media_count,cover_media_id,cover_uri,library_rev,sort_key) VALUES");
                        Object[] bindArgs = new Object[count * 6];
                        for (int i = 0; i < count; i++) {
                            if (i > 0) sb.append(',');
                            sb.append("(?,?,?,?,?,?)");
                            PendingEntry e = entries.get(start + i);
                            int base = i * 6;
                            bindArgs[base] = e.tagId;
                            bindArgs[base + 1] = e.count;
                            bindArgs[base + 2] = e.coverMediaId;
                            bindArgs[base + 3] = e.coverUri;
                            bindArgs[base + 4] = expectedRev;
                            bindArgs[base + 5] = e.sortKey;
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
        boolean showHidden = HiddenPrefs.showHiddenInApp();
        String visible = visible("m", showHidden);
        List<String> args = new ArrayList<>();
        StringBuilder cte = new StringBuilder();
        String from;
        if (group > 0) {
            cte.append("WITH scope AS (SELECT tag_id FROM tag_group_items WHERE group_id=?),");
            args.add(Long.toString(group));
            cte.append(" counts AS (SELECT mt.tag_id,COUNT(*) AS cnt FROM scope s"
                    + " CROSS JOIN media_tags mt ON mt.tag_id=s.tag_id"
                    + " CROSS JOIN media m ON m.id=mt.media_id WHERE " + visible + " GROUP BY mt.tag_id)");
            from = " FROM scope s CROSS JOIN tags t ON t.id=s.tag_id JOIN counts ON counts.tag_id=t.id";
        } else if (group == TagGroups.UNGROUPED) {
            cte.append("WITH scope AS (SELECT t.id AS tag_id FROM tags t"
                    + " WHERE NOT EXISTS(SELECT 1 FROM tag_group_items gi WHERE gi.tag_id=t.id)),"
                    + " counts AS (SELECT mt.tag_id,COUNT(*) AS cnt FROM scope s"
                    + " CROSS JOIN media_tags mt ON mt.tag_id=s.tag_id"
                    + " CROSS JOIN media m ON m.id=mt.media_id WHERE " + visible + " GROUP BY mt.tag_id)");
            from = " FROM scope s CROSS JOIN tags t ON t.id=s.tag_id JOIN counts ON counts.tag_id=t.id";
        } else {
            cte.append("WITH counts AS (SELECT mt.tag_id,COUNT(*) AS cnt FROM media_tags mt"
                    + " CROSS JOIN media m ON m.id=mt.media_id WHERE " + visible + " GROUP BY mt.tag_id)");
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
        String cover = includeCovers ? coverProjection(visible) : "NULL";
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
        appendUntaggedIfNeeded(db, group, search, untagged, includeCovers, rows, -1L);
        return rows;
    }

    private static void appendUntaggedIfNeeded(AppDatabase db, long group, String search,
                                               boolean untagged, boolean includeCover, List<Models.Tag> rows,
                                               long revision) {
        if (untagged && group == TagGroups.ALL
                && (search == null || search.isEmpty() || "无标签".contains(search) || "未标注".contains(search))) {
            SQLiteDatabase sql = db.getReadableDatabase();
            SmartRule.Sql filter = untaggedFilter(db);
            // Keep this synthetic tag out of the FK-backed tag cache. The filter includes
            // the current hidden-media preference, which can change without a database write.
            boolean cacheable = revision >= 0 && !sql.inTransaction();
            UntaggedStats stats = untaggedStats;
            if (!cacheable || stats == null || stats.database.get() != sql || stats.revision != revision
                    || !stats.scope.equals(filter.where)) {
                String query = "SELECT s.cnt,cover.uri FROM (SELECT COUNT(*) AS cnt,MAX(m.id) AS latest"
                        + " FROM media m WHERE " + filter.where + ") s LEFT JOIN media cover ON cover.id=s.latest";
                try (Cursor c = sql.rawQuery(query, filter.args.toArray(new String[0]))) {
                    c.moveToFirst();
                    stats = new UntaggedStats(new WeakReference<>(sql), revision, filter.where, c.getInt(0), c.getString(1));
                }
                if (cacheable) untaggedStats = stats;
            }
            if (stats.count > 0) {
                Models.Tag tag = new Models.Tag();
                tag.name = "无标签";
                tag.count = stats.count;
                if (includeCover) tag.coverUri = stats.coverUri;
                rows.add(tag);
            }
        }
    }

    private static SmartRule.Sql untaggedFilter(AppDatabase db) {
        LibraryQuery query = new LibraryQuery();
        query.filter = "untagged";
        return query.where(db);
    }

    static String untaggedLatestCover(AppDatabase db) {
        SmartRule.Sql filter = untaggedFilter(db);
        try (Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT m.uri FROM media m WHERE " + filter.where + " ORDER BY m.id DESC LIMIT 1",
                filter.args.toArray(new String[0]))) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    static String coverSortKey(AppDatabase db) {
        return STICKY_COVER_SORT_KEY;
    }

    static String coverProjection(AppDatabase db) {
        return coverProjection(visible("m", HiddenPrefs.showHiddenInApp()));
    }

    private static String coverProjection(String visible) {
        return "COALESCE("
                + "(SELECT m.uri FROM media m WHERE m.id=t.cover_media_id AND " + visible
                + " AND EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id=t.id)),"
                + "(SELECT m.uri FROM tag_stats_cache c JOIN media m ON m.id=c.cover_media_id"
                + " WHERE c.tag_id=t.id AND c.cover_media_id>0 AND " + visible
                + " AND EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id=t.id)),"
                + "(SELECT m.uri FROM media_tags mt CROSS JOIN media m WHERE mt.tag_id=t.id"
                + " AND m.id=mt.media_id AND " + visible + " ORDER BY mt.media_id DESC LIMIT 1))";
    }

    static String coverUri(AppDatabase db, long tag, String coverProjection) {
        if (tag == 0) {
            return untaggedLatestCover(db);
        }
        try (Cursor row = db.getReadableDatabase().rawQuery("SELECT " + coverProjection + " FROM tags t WHERE t.id=?",
                new String[]{Long.toString(tag)})) {
            return row.moveToFirst() ? row.getString(0) : null;
        }
    }

    /**
     * Fallback batch cover resolver using 3-tier sticky priority:
     * 1) Manual cover overrides (tags.cover_media_id);
     * 2) Surviving sticky defaults (tag_stats_cache.cover_media_id);
     * 3) Latest media by covering-index MAX(mt.media_id) (no ROW_NUMBER() window sort);
     * 4) Persists resolved (cover_media_id, cover_uri) to tag_stats_cache when library_rev is unchanged.
     */
    static Map<Long, String> resolveCoversBatch(AppDatabase db, List<Long> tagIds) {
        return resolveCoversBatch(db, tagIds, null, null);
    }

    static Map<Long, String> resolveCoversBatch(AppDatabase db, List<Long> tagIds, String sortKey,
                                                Map<Long, Integer> counts) {
        if (tagIds == null || tagIds.isEmpty()) return Collections.emptyMap();

        Map<Long, String> resolved = new HashMap<>(tagIds.size() * 2);
        Map<Long, Long> resolvedMediaIds = new HashMap<>(tagIds.size() * 2);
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
            String untaggedCover = untaggedLatestCover(db);
            if (untaggedCover != null) resolved.put(0L, untaggedCover);
        }
        if (positive.isEmpty()) return resolved;

        SQLiteDatabase sql = db.getReadableDatabase();
        long revBefore = LibrarySchema.readLibraryRevision(sql);
        String effectiveSortKey = STICKY_COVER_SORT_KEY;
        boolean showHidden = HiddenPrefs.showHiddenInApp();
        String visible = visible("m", showHidden);

        // 1. Batch manual covers (tags.cover_media_id > 0)
        for (int start = 0; start < positive.size(); start += 400) {
            List<Long> chunk = positive.subList(start, Math.min(start + 400, positive.size()));
            String[] args = toStringArgs(chunk);
            String manualSql = "SELECT t.id,m.id,m.uri FROM tags t JOIN media m ON m.id=t.cover_media_id"
                    + " WHERE t.id IN (" + BulkMetadataEdit.marks(chunk.size()) + ")"
                    + " AND t.cover_media_id>0 AND " + visible
                    + " AND EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id=t.id)";
            try (Cursor c = sql.rawQuery(manualSql, args)) {
                while (c.moveToNext()) {
                    long tagId = c.getLong(0);
                    long mediaId = c.getLong(1);
                    String uri = c.getString(2);
                    if (uri != null) {
                        resolved.put(tagId, uri);
                        resolvedMediaIds.put(tagId, mediaId);
                    }
                }
            }
        }

        // 2. Batch surviving sticky covers (tag_stats_cache.cover_media_id > 0)
        List<Long> remaining = new ArrayList<>(positive.size());
        for (int i = 0; i < positive.size(); i++) {
            long id = positive.get(i);
            if (!resolved.containsKey(id)) remaining.add(id);
        }
        if (!remaining.isEmpty()) {
            for (int start = 0; start < remaining.size(); start += 400) {
                List<Long> chunk = remaining.subList(start, Math.min(start + 400, remaining.size()));
                String[] args = toStringArgs(chunk);
                String stickySql = "SELECT c.tag_id,m.id,m.uri FROM tag_stats_cache c JOIN media m ON m.id=c.cover_media_id"
                        + " WHERE c.tag_id IN (" + BulkMetadataEdit.marks(chunk.size()) + ")"
                        + " AND c.cover_media_id>0 AND " + visible
                        + " AND EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id=c.tag_id)";
                try (Cursor c = sql.rawQuery(stickySql, args)) {
                    while (c.moveToNext()) {
                        long tagId = c.getLong(0);
                        long mediaId = c.getLong(1);
                        String uri = c.getString(2);
                        if (uri != null) {
                            resolved.put(tagId, uri);
                            resolvedMediaIds.put(tagId, mediaId);
                        }
                    }
                }
            }
        }

        // 3. Fallback: MAX(mt.media_id) per unresolved tag
        List<Long> unresolved = new ArrayList<>(remaining.size());
        for (int i = 0; i < remaining.size(); i++) {
            long id = remaining.get(i);
            if (!resolved.containsKey(id)) unresolved.add(id);
        }
        if (!unresolved.isEmpty()) {
            for (int start = 0; start < unresolved.size(); start += 400) {
                List<Long> chunk = unresolved.subList(start, Math.min(start + 400, unresolved.size()));
                String[] args = toStringArgs(chunk);
                String maxIdSql = "SELECT agg.tag_id,agg.latest_id,m.uri FROM ("
                        + "SELECT mt.tag_id,MAX(mt.media_id) AS latest_id"
                        + " FROM media_tags mt CROSS JOIN media m ON m.id=mt.media_id"
                        + " WHERE mt.tag_id IN (" + BulkMetadataEdit.marks(chunk.size()) + ") AND " + visible
                        + " GROUP BY mt.tag_id"
                        + ") agg JOIN media m ON m.id=agg.latest_id";
                try (Cursor c = sql.rawQuery(maxIdSql, args)) {
                    while (c.moveToNext()) {
                        long tagId = c.getLong(0);
                        long mediaId = c.getLong(1);
                        String uri = c.getString(2);
                        if (uri != null) {
                            resolved.put(tagId, uri);
                            resolvedMediaIds.put(tagId, mediaId);
                        }
                    }
                }
            }
        }

        // 4. Writeback resolved covers to tag_stats_cache asynchronously when library_rev is still current
        if (!showHidden && revBefore >= 0 && !resolvedMediaIds.isEmpty()) {
            Map<Long, Integer> countLookup = counts;
            final int dbId = System.identityHashCode(db);
            final Map<Long, String> toPersist = new HashMap<>(resolved);
            final Map<Long, Long> toPersistIds = new HashMap<>(resolvedMediaIds);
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
                    long coverId = toPersistIds.getOrDefault(tagId, 0L);
                    PendingEntry prev = PENDING_CACHE.get(tagId);
                    Integer knownCount = countLookup != null ? countLookup.get(tagId) : null;
                    if (prev != null && prev.libraryRev == rev && prev.count >= 0) {
                        PENDING_CACHE.put(tagId, new PendingEntry(tagId, prev.count, coverId, uri, rev, key));
                    } else if (knownCount != null) {
                        PENDING_CACHE.put(tagId, new PendingEntry(tagId, knownCount, coverId, uri, rev, key));
                    } else {
                        PENDING_CACHE.put(tagId, new PendingEntry(tagId, -1, coverId, uri, rev, key));
                    }
                }
            }
            CACHE_WRITER.execute(() -> {
                persistCoversToCache(db, toPersist, toPersistIds, rev, key);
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
        String visible = visible("m", HiddenPrefs.showHiddenInApp());
        return "SELECT m.uri FROM media m WHERE " + visible
                + " AND EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id=?)"
                + " ORDER BY " + order.order() + " LIMIT 1";
    }

    private static void persistCoversToCache(AppDatabase db, Map<Long, String> resolved,
                                             Map<Long, Long> resolvedIds, long expectedRev, String sortKey) {
        synchronized (CACHE_WRITE_LOCK) {
            try {
                SQLiteDatabase wdb = db.getWritableDatabase();
                if (LibrarySchema.readLibraryRevision(wdb) != expectedRev) return;
                wdb.beginTransactionNonExclusive();
                try {
                    if (LibrarySchema.readLibraryRevision(wdb) != expectedRev) return;
                    try (SQLiteStatement st = wdb.compileStatement(
                            "UPDATE tag_stats_cache SET cover_media_id=?,cover_uri=?,sort_key=? WHERE tag_id=? AND library_rev=?")) {
                        for (Map.Entry<Long, String> entry : resolved.entrySet()) {
                            long tagId = entry.getKey();
                            String uri = entry.getValue();
                            if (tagId <= 0L || uri == null) continue;
                            st.bindLong(1, resolvedIds.getOrDefault(tagId, 0L));
                            st.bindString(2, uri);
                            st.bindString(3, sortKey);
                            st.bindLong(4, tagId);
                            st.bindLong(5, expectedRev);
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
                sql.execSQL("UPDATE tag_stats_cache SET cover_media_id=0,cover_uri=NULL,sort_key='' WHERE tag_id IN (" + marks + ")", args);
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
            throw new IllegalArgumentException("封面媒体不可用，请重新选择");
        }
        String manualUri = null;
        if (media != 0) {
            try (Cursor q = db.getReadableDatabase().rawQuery(
                    "SELECT m.uri FROM media_tags mt JOIN media m ON m.id=mt.media_id WHERE mt.tag_id=? AND mt.media_id=?",
                    new String[]{Long.toString(tag), Long.toString(media)})) {
                if (!q.moveToFirst()) throw new IllegalArgumentException("封面需选择带有该标签的媒体");
                manualUri = q.getString(0);
            }
        }
        clearPendingFor(db);
        SQLiteDatabase sql = db.getWritableDatabase();
        sql.beginTransaction();
        try {
            ContentValues values = new ContentValues();
            values.put("cover_media_id", media);
            sql.update("tags", values, "id=?", new String[]{Long.toString(tag)});
            if (media == 0) {
                sql.execSQL("UPDATE tag_stats_cache SET cover_media_id=0,cover_uri=NULL,sort_key='' WHERE tag_id=?",
                        new Object[]{tag});
            } else {
                sql.execSQL("UPDATE tag_stats_cache SET cover_media_id=?,cover_uri=?,sort_key=? WHERE tag_id=?",
                        new Object[]{media, manualUri, STICKY_COVER_SORT_KEY, tag});
            }
            LibrarySchema.bumpLibraryRevision(sql);
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
    }
}
