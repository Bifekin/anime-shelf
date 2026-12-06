package com.animeshelf.app;

import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Album catalog repository backed by persistent smart-album stats cache (album_stats_cache)
 * and monotonic library_rev invalidation for sub-50ms album screen startup.
 */
final class AlbumRepository {

    static final class RefreshResult {
        final int count;
        final long modified;
        final String coverUri;
        final boolean coverComputed;

        RefreshResult(int count, long modified, String coverUri, boolean coverComputed) {
            this.count = count;
            this.modified = modified;
            this.coverUri = coverUri;
            this.coverComputed = coverComputed;
        }
    }

    private static final Object CACHE_WRITE_LOCK = new Object();

    private AlbumRepository() {}

    static List<Models.Album> getAlbumDefinitions(AppDatabase db, boolean includeSmart) {
        SQLiteDatabase sql = db.getReadableDatabase();
        long currentRev = LibrarySchema.readLibraryRevision(sql);
        long today = LocalDate.now().toEpochDay();
        String coverOrder = coverOrderKey(db);
        boolean allowCachedCover = !coverOrder.startsWith("custom:");
        String query = "WITH members AS ("
                + "SELECT ai.album_id,COUNT(*) AS count,MAX(m.date_modified) AS modified "
                + "FROM album_items ai JOIN media m ON m.id=ai.media_id "
                + "WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 GROUP BY ai.album_id),"
                + "children AS (SELECT parent_id,COUNT(*) AS count FROM albums WHERE parent_id IS NOT NULL GROUP BY parent_id) "
                + "SELECT a.*,COALESCE(members.count,0) AS cnt,COALESCE(members.modified,0) AS modified,"
                + "COALESCE(children.count,0) AS child_cnt,"
                + "c.media_count AS cache_cnt,c.latest_modified AS cache_mod,c.cover_uri AS cache_cover,"
                + "c.cover_order AS cache_cover_order,c.library_rev AS cache_rev,c.rule_hash AS cache_rule_hash,"
                + "c.computed_day AS cache_day,c.time_sensitive AS cache_time_sensitive,c.album_id AS cache_hit,"
                + "(SELECT m.uri FROM media m WHERE m.id=a.cover_media_id AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.is_video=0) AS pinned_cover "
                + "FROM albums a "
                + "LEFT JOIN members ON members.album_id=a.id "
                + "LEFT JOIN children ON children.parent_id=a.id "
                + "LEFT JOIN album_stats_cache c ON c.album_id=a.id"
                + (includeSmart ? "" : " WHERE a.is_smart=0")
                + " ORDER BY a.sort_order ASC,a.name COLLATE NOCASE ASC";
        List<Models.Album> out = new ArrayList<>();
        try (Cursor c = sql.rawQuery(query, null)) {
            int idxCacheCnt = c.getColumnIndex("cache_cnt");
            int idxCacheMod = c.getColumnIndex("cache_mod");
            int idxCacheCover = c.getColumnIndex("cache_cover");
            int idxCacheOrder = c.getColumnIndex("cache_cover_order");
            int idxCacheRev = c.getColumnIndex("cache_rev");
            int idxCacheHash = c.getColumnIndex("cache_rule_hash");
            int idxCacheDay = c.getColumnIndex("cache_day");
            int idxCacheTime = c.getColumnIndex("cache_time_sensitive");
            int idxCacheHit = c.getColumnIndex("cache_hit");
            int idxPinnedCover = c.getColumnIndex("pinned_cover");
            while (c.moveToNext()) {
                Models.Album a = db.readAlbum(c);
                applyCacheColumns(a, c, currentRev, today, coverOrder, allowCachedCover,
                        idxCacheCnt, idxCacheMod, idxCacheCover, idxCacheOrder,
                        idxCacheRev, idxCacheHash, idxCacheDay, idxCacheTime, idxCacheHit, idxPinnedCover);
                out.add(a);
            }
        }
        return out;
    }

    static List<Models.Album> getChildAlbumDefinitions(AppDatabase db, long parentId) {
        SQLiteDatabase sql = db.getReadableDatabase();
        long currentRev = LibrarySchema.readLibraryRevision(sql);
        long today = LocalDate.now().toEpochDay();
        String coverOrder = coverOrderKey(db);
        boolean allowCachedCover = !coverOrder.startsWith("custom:");
        String query = "SELECT a.*,"
                + "(SELECT COUNT(*) FROM album_items ai JOIN media m ON m.id=ai.media_id WHERE ai.album_id=a.id AND m.deleted=0 AND m.excluded=0 AND m.offline=0) AS cnt,"
                + "(SELECT COALESCE(MAX(m.date_modified),0) FROM album_items ai JOIN media m ON m.id=ai.media_id WHERE ai.album_id=a.id AND m.deleted=0 AND m.excluded=0 AND m.offline=0) AS modified,"
                + "(SELECT COUNT(*) FROM albums b WHERE b.parent_id=a.id) AS child_cnt,"
                + "c.media_count AS cache_cnt,c.latest_modified AS cache_mod,c.cover_uri AS cache_cover,"
                + "c.cover_order AS cache_cover_order,c.library_rev AS cache_rev,c.rule_hash AS cache_rule_hash,"
                + "c.computed_day AS cache_day,c.time_sensitive AS cache_time_sensitive,c.album_id AS cache_hit,"
                + "(SELECT m.uri FROM media m WHERE m.id=a.cover_media_id AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.is_video=0) AS pinned_cover "
                + "FROM albums a "
                + "LEFT JOIN album_stats_cache c ON c.album_id=a.id "
                + "WHERE a.parent_id=? "
                + "ORDER BY a.sort_order,a.name COLLATE NOCASE";
        List<Models.Album> out = new ArrayList<>();
        try (Cursor c = sql.rawQuery(query, new String[]{Long.toString(parentId)})) {
            int idxCacheCnt = c.getColumnIndex("cache_cnt");
            int idxCacheMod = c.getColumnIndex("cache_mod");
            int idxCacheCover = c.getColumnIndex("cache_cover");
            int idxCacheOrder = c.getColumnIndex("cache_cover_order");
            int idxCacheRev = c.getColumnIndex("cache_rev");
            int idxCacheHash = c.getColumnIndex("cache_rule_hash");
            int idxCacheDay = c.getColumnIndex("cache_day");
            int idxCacheTime = c.getColumnIndex("cache_time_sensitive");
            int idxCacheHit = c.getColumnIndex("cache_hit");
            int idxPinnedCover = c.getColumnIndex("pinned_cover");
            while (c.moveToNext()) {
                Models.Album a = db.readAlbum(c);
                applyCacheColumns(a, c, currentRev, today, coverOrder, allowCachedCover,
                        idxCacheCnt, idxCacheMod, idxCacheCover, idxCacheOrder,
                        idxCacheRev, idxCacheHash, idxCacheDay, idxCacheTime, idxCacheHit, idxPinnedCover);
                out.add(a);
            }
        }
        return out;
    }

    static List<Models.Album> getAlbums(AppDatabase db) {
        List<Models.Album> rows = getAlbumDefinitions(db, true);
        Map<Long, Models.Album> sharedDefs = null;
        for (int i = 0; i < rows.size(); i++) {
            Models.Album a = rows.get(i);
            if (!a.smart || !a.statsStale) continue;
            if (sharedDefs == null) {
                sharedDefs = new HashMap<>(rows.size() * 2);
                for (int j = 0; j < rows.size(); j++) {
                    Models.Album item = rows.get(j);
                    sharedDefs.put(item.id, item);
                }
            }
            RefreshResult res = refreshSmartAlbum(db, a, sharedDefs);
            a.count = res.count;
            a.modified = res.modified;
            if (res.coverComputed) a.coverUri = res.coverUri;
            a.statsStale = false;
        }
        return rows;
    }

    static Models.Album getAlbum(AppDatabase db, long id) {
        SQLiteDatabase sql = db.getReadableDatabase();
        long currentRev = LibrarySchema.readLibraryRevision(sql);
        long today = LocalDate.now().toEpochDay();
        String coverOrder = coverOrderKey(db);
        boolean allowCachedCover = !coverOrder.startsWith("custom:");
        String query = "SELECT a.*,"
                + "(SELECT COUNT(*) FROM album_items ai JOIN media m ON m.id=ai.media_id WHERE ai.album_id=a.id AND m.deleted=0 AND m.excluded=0 AND m.offline=0) AS cnt,"
                + "(SELECT COALESCE(MAX(m.date_modified),0) FROM album_items ai JOIN media m ON m.id=ai.media_id WHERE ai.album_id=a.id AND m.deleted=0 AND m.excluded=0 AND m.offline=0) AS modified,"
                + "(SELECT COUNT(*) FROM albums b WHERE b.parent_id=a.id) AS child_cnt,"
                + "c.media_count AS cache_cnt,c.latest_modified AS cache_mod,c.cover_uri AS cache_cover,"
                + "c.cover_order AS cache_cover_order,c.library_rev AS cache_rev,c.rule_hash AS cache_rule_hash,"
                + "c.computed_day AS cache_day,c.time_sensitive AS cache_time_sensitive,c.album_id AS cache_hit,"
                + "(SELECT m.uri FROM media m WHERE m.id=a.cover_media_id AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.is_video=0) AS pinned_cover "
                + "FROM albums a LEFT JOIN album_stats_cache c ON c.album_id=a.id WHERE a.id=?";
        Models.Album a = null;
        try (Cursor c = sql.rawQuery(query, new String[]{Long.toString(id)})) {
            if (c.moveToFirst()) {
                a = db.readAlbum(c);
                applyCacheColumns(a, c, currentRev, today, coverOrder, allowCachedCover,
                        c.getColumnIndex("cache_cnt"), c.getColumnIndex("cache_mod"),
                        c.getColumnIndex("cache_cover"), c.getColumnIndex("cache_cover_order"),
                        c.getColumnIndex("cache_rev"), c.getColumnIndex("cache_rule_hash"),
                        c.getColumnIndex("cache_day"), c.getColumnIndex("cache_time_sensitive"),
                        c.getColumnIndex("cache_hit"), c.getColumnIndex("pinned_cover"));
            }
        }
        if (a != null && a.smart && a.statsStale) {
            RefreshResult res = refreshSmartAlbum(db, a, null);
            a.count = res.count;
            a.modified = res.modified;
            if (res.coverComputed) a.coverUri = res.coverUri;
            a.statsStale = false;
        }
        return a;
    }

    static List<Models.Album> getChildAlbums(AppDatabase db, long parentId) {
        List<Models.Album> children = getChildAlbumDefinitions(db, parentId);
        int staleCount = 0;
        for (int i = 0; i < children.size(); i++) {
            if (children.get(i).smart && children.get(i).statsStale) staleCount++;
        }
        if (staleCount == 0) return children;
        Map<Long, Models.Album> sharedDefs = staleCount > 1 ? buildDefinitionMap(db) : null;
        for (int i = 0; i < children.size(); i++) {
            Models.Album child = children.get(i);
            if (!child.smart || !child.statsStale) continue;
            RefreshResult res = refreshSmartAlbum(db, child, sharedDefs);
            child.count = res.count;
            child.modified = res.modified;
            if (res.coverComputed) child.coverUri = res.coverUri;
            child.statsStale = false;
        }
        return children;
    }

    static Map<Long, Models.Album> buildDefinitionMap(AppDatabase db) {
        List<Models.Album> defs = AlbumRules.definitions(db);
        Map<Long, Models.Album> map = new HashMap<>(defs.size() * 2);
        for (int i = 0; i < defs.size(); i++) {
            Models.Album item = defs.get(i);
            map.put(item.id, item);
        }
        return map;
    }

    static RefreshResult refreshSmartAlbum(AppDatabase db, Models.Album album, Map<Long, Models.Album> sharedDefs) {
        SQLiteDatabase sql = db.getReadableDatabase();
        long revBefore = LibrarySchema.readLibraryRevision(sql);
        long today = LocalDate.now().toEpochDay();
        String coverOrder = coverOrderKey(db);
        boolean allowCacheCover = !coverOrder.startsWith("custom:");
        AlbumRules.CompiledRule compiled = AlbumRules.compile(db, album.id, sharedDefs);

        String pinnedCover = album.coverMediaId > 0 ? queryPinnedCover(sql, album.coverMediaId) : null;
        int count = 0;
        long modified = 0L;
        String coverUri = pinnedCover;
        boolean coverComputed = pinnedCover != null;

        if (compiled.valid) {
            boolean combined = pinnedCover == null && isDefaultModifiedDescCoverOrder(db);
            String[] args = compiled.sql.args.toArray(new String[0]);
            if (combined) {
                String q = "SELECT COUNT(*),COALESCE(MAX(m.date_modified),0),"
                        + "MAX(substr('00000000000000000000'||(CASE WHEN m.date_modified>0 THEN m.date_modified ELSE 0 END),-20)"
                        + "||':'||substr('00000000000000000000'||m.id,-20)||':'||COALESCE(m.uri,'')) "
                        + "FROM media m WHERE " + compiled.sql.where;
                try (Cursor rows = sql.rawQuery(q, args)) {
                    if (rows.moveToFirst()) {
                        count = rows.getInt(0);
                        modified = rows.getLong(1);
                        if (count > 0 && !rows.isNull(2)) {
                            String packed = rows.getString(2);
                            if (packed != null && packed.length() > 42) {
                                String extracted = packed.substring(42);
                                coverUri = extracted.isEmpty() ? null : extracted;
                            }
                        }
                    }
                }
                coverComputed = true;
            } else {
                try (Cursor rows = sql.rawQuery(
                        "SELECT COUNT(*),COALESCE(MAX(m.date_modified),0) FROM media m WHERE " + compiled.sql.where,
                        args)) {
                    if (rows.moveToFirst()) {
                        count = rows.getInt(0);
                        modified = rows.getLong(1);
                    }
                }
                if (pinnedCover == null) {
                    if (count > 0) {
                        LibraryQuery coverQuery = new LibraryQuery();
                        coverQuery.mode = "smart";
                        coverQuery.id = album.id;
                        coverUri = CategoryCovers.first(db.appContext(), db, coverQuery);
                    }
                    coverComputed = true;
                }
            }
        } else {
            coverComputed = true;
        }

        if (revBefore >= 0) {
            persistStats(db, album.id, count, modified,
                    allowCacheCover ? coverUri : null,
                    allowCacheCover ? coverOrder : "",
                    revBefore, ruleHash(album), today, compiled.timeSensitive);
        }
        return new RefreshResult(count, modified, coverUri, coverComputed);
    }

    static void cacheOrdinaryCover(AppDatabase db, Models.Album album, String coverUri) {
        if (db == null || album == null || album.smart || coverUri == null) return;
        String coverOrder = coverOrderKey(db);
        if (coverOrder.startsWith("custom:")) return;
        long rev = LibrarySchema.readLibraryRevision(db.getReadableDatabase());
        if (rev < 0) return;
        persistStats(db, album.id, album.count, album.modified, coverUri, coverOrder,
                rev, ruleHash(album), LocalDate.now().toEpochDay(), false);
    }

    private static void persistStats(AppDatabase db, long albumId, int count, long modified,
                                     String coverUri, String coverOrder, long libraryRev,
                                     String ruleHash, long computedDay, boolean timeSensitive) {
        synchronized (CACHE_WRITE_LOCK) {
            try {
                SQLiteDatabase writable = db.getWritableDatabase();
                if (writable.isReadOnly()) return;
                writable.execSQL(
                        "INSERT OR REPLACE INTO album_stats_cache("
                                + "album_id,media_count,latest_modified,cover_uri,cover_order,"
                                + "library_rev,rule_hash,computed_day,time_sensitive,updated_at) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,?)",
                        new Object[]{
                                albumId,
                                count,
                                modified,
                                coverUri,
                                coverOrder == null ? "" : coverOrder,
                                libraryRev,
                                ruleHash == null ? "" : ruleHash,
                                computedDay,
                                timeSensitive ? 1 : 0,
                                System.currentTimeMillis()
                        });
            } catch (Exception ignored) {
                // Ignore transient read-only states or concurrent album deletion (FK cascade).
            }
        }
    }

    private static void applyCacheColumns(Models.Album a, Cursor c, long currentRev, long today,
                                          String coverOrder, boolean allowCachedCover,
                                          int idxCacheCnt, int idxCacheMod, int idxCacheCover, int idxCacheOrder,
                                          int idxCacheRev, int idxCacheHash, int idxCacheDay, int idxCacheTime,
                                          int idxCacheHit, int idxPinnedCover) {
        String pinned = idxPinnedCover >= 0 && !c.isNull(idxPinnedCover) ? c.getString(idxPinnedCover) : null;
        if (pinned != null && !pinned.isEmpty()) a.coverUri = pinned;
        boolean cacheHit = idxCacheHit >= 0 && !c.isNull(idxCacheHit);
        if (!a.smart) {
            a.statsStale = false;
            if (a.coverUri == null && cacheHit && allowCachedCover && a.count > 0) {
                long cacheRev = c.getLong(idxCacheRev);
                String cachedOrder = c.getString(idxCacheOrder);
                String cachedCover = c.getString(idxCacheCover);
                if (cacheRev == currentRev && coverOrder.equals(cachedOrder) && cachedCover != null && !cachedCover.isEmpty()) {
                    a.coverUri = cachedCover;
                }
            }
            return;
        }
        String expectedHash = ruleHash(a);
        boolean fresh = false;
        if (cacheHit) {
            a.count = c.getInt(idxCacheCnt);
            a.modified = c.getLong(idxCacheMod);
            long cacheRev = c.getLong(idxCacheRev);
            String cachedHash = c.getString(idxCacheHash);
            long cacheDay = c.getLong(idxCacheDay);
            boolean timeSensitive = c.getInt(idxCacheTime) != 0;
            fresh = currentRev >= 0
                    && cacheRev == currentRev
                    && expectedHash.equals(cachedHash)
                    && (!timeSensitive || cacheDay == today);
            if (a.coverUri == null && allowCachedCover) {
                String cachedOrder = c.getString(idxCacheOrder);
                String cachedCover = c.getString(idxCacheCover);
                if (coverOrder.equals(cachedOrder) && cachedCover != null && !cachedCover.isEmpty()) {
                    a.coverUri = cachedCover;
                }
            }
        }
        a.statsStale = !fresh;
    }

    private static String queryPinnedCover(SQLiteDatabase sql, long coverMediaId) {
        try (Cursor c = sql.rawQuery(
                "SELECT uri FROM media WHERE id=? AND deleted=0 AND excluded=0 AND offline=0 AND is_video=0",
                new String[]{Long.toString(coverMediaId)})) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    static String coverOrderKey(AppDatabase db) {
        SharedPreferences prefs = db.displayPreferences();
        LibraryQuery q = new LibraryQuery();
        DisplayOptions.readOrder(prefs, q);
        return q.sort + ":" + q.isAscending() + ":" + q.grouping + ":" + q.namePrefixChars;
    }

    static boolean isDefaultModifiedDescCoverOrder(AppDatabase db) {
        LibraryQuery q = new LibraryQuery();
        DisplayOptions.readOrder(db.displayPreferences(), q);
        return "modified".equals(q.sort) && !q.isAscending();
    }

    static String ruleHash(Models.Album a) {
        String rule = a.ruleJson == null ? "" : a.ruleJson;
        String parent = a.parentId == null ? "" : Long.toString(a.parentId);
        return parent + "|" + a.coverMediaId + "|" + Integer.toHexString(rule.hashCode()) + ":" + rule.length();
    }
}
