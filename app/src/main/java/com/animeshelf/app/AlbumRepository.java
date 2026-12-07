package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Album catalog repository backed by persistent stats cache (album_stats_cache),
 * 3-tier sticky default covers (manual > surviving sticky > MAX(media_id)),
 * and monotonic library_rev invalidation for sub-50ms album screen startup.
 */
final class AlbumRepository {
    static final String STICKY_COVER_ORDER = "sticky_max_id";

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

    private static final class PendingOrdinaryCover {
        final long albumId;
        final int count;
        final long modified;
        final long coverMediaId;
        final String coverUri;
        final String ruleHash;

        PendingOrdinaryCover(long albumId, int count, long modified,
                             long coverMediaId, String coverUri, String ruleHash) {
            this.albumId = albumId;
            this.count = count;
            this.modified = modified;
            this.coverMediaId = coverMediaId;
            this.coverUri = coverUri;
            this.ruleHash = ruleHash;
        }
    }

    private static final Object CACHE_WRITE_LOCK = new Object();
    private static final ExecutorService CACHE_WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "AlbumStatsCacheWriter");
        t.setDaemon(true);
        return t;
    });

    private AlbumRepository() {}

    static void flushPendingCacheWrites() {
        try {
            Future<?> barrier = CACHE_WRITER.submit(() -> {});
            barrier.get();
        } catch (Exception ignored) {
        }
    }

    static List<Models.Album> getAlbumDefinitions(AppDatabase db, boolean includeSmart) {
        SQLiteDatabase sql = db.getReadableDatabase();
        long currentRev = LibrarySchema.readLibraryRevision(sql);
        long today = LocalDate.now().toEpochDay();
        String query = "WITH members AS ("
                + "SELECT ai.album_id,COUNT(*) AS count,MAX(m.date_modified) AS modified,MAX(ai.media_id) AS latest_id "
                + "FROM album_items ai JOIN media m ON m.id=ai.media_id "
                + "WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 GROUP BY ai.album_id),"
                + "children AS (SELECT parent_id,COUNT(*) AS count FROM albums WHERE parent_id IS NOT NULL GROUP BY parent_id) "
                + "SELECT a.*,COALESCE(members.count,0) AS cnt,COALESCE(members.modified,0) AS modified,"
                + "COALESCE(children.count,0) AS child_cnt,"
                + "c.media_count AS cache_cnt,c.latest_modified AS cache_mod,c.cover_media_id AS cache_cover_id,"
                + "c.cover_uri AS cache_cover,c.cover_order AS cache_cover_order,c.library_rev AS cache_rev,"
                + "c.rule_hash AS cache_rule_hash,c.computed_day AS cache_day,"
                + "c.time_sensitive AS cache_time_sensitive,c.album_id AS cache_hit,"
                + "(SELECT m.uri FROM media m WHERE m.id=a.cover_media_id AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.is_video=0) AS pinned_cover,"
                + "CASE WHEN a.is_smart=0 AND c.cover_media_id>0 AND ms.id IS NOT NULL"
                + " AND EXISTS(SELECT 1 FROM album_items ai2 WHERE ai2.album_id=a.id AND ai2.media_id=ms.id)"
                + " THEN ms.uri ELSE NULL END AS sticky_ordinary_cover,"
                + "ml.uri AS latest_ordinary_cover,"
                + "COALESCE(members.latest_id,0) AS latest_ordinary_id "
                + "FROM albums a "
                + "LEFT JOIN members ON members.album_id=a.id "
                + "LEFT JOIN children ON children.parent_id=a.id "
                + "LEFT JOIN album_stats_cache c ON c.album_id=a.id "
                + "LEFT JOIN media ms ON ms.id=c.cover_media_id AND ms.deleted=0 AND ms.excluded=0 AND ms.offline=0 "
                + "LEFT JOIN media ml ON ml.id=members.latest_id"
                + (includeSmart ? "" : " WHERE a.is_smart=0")
                + " ORDER BY a.sort_order ASC,a.name COLLATE NOCASE ASC";
        List<Models.Album> out = new ArrayList<>();
        List<PendingOrdinaryCover> toPersist = new ArrayList<>();
        try (Cursor c = sql.rawQuery(query, null)) {
            int idxCacheCnt = c.getColumnIndex("cache_cnt");
            int idxCacheMod = c.getColumnIndex("cache_mod");
            int idxCacheCover = c.getColumnIndex("cache_cover");
            int idxCacheRev = c.getColumnIndex("cache_rev");
            int idxCacheHash = c.getColumnIndex("cache_rule_hash");
            int idxCacheDay = c.getColumnIndex("cache_day");
            int idxCacheTime = c.getColumnIndex("cache_time_sensitive");
            int idxCacheHit = c.getColumnIndex("cache_hit");
            int idxPinnedCover = c.getColumnIndex("pinned_cover");
            int idxStickyOrd = c.getColumnIndex("sticky_ordinary_cover");
            int idxLatestOrd = c.getColumnIndex("latest_ordinary_cover");
            int idxLatestOrdId = c.getColumnIndex("latest_ordinary_id");
            while (c.moveToNext()) {
                Models.Album a = db.readAlbum(c);
                applyCacheColumns(a, c, currentRev, today, toPersist,
                        idxCacheCnt, idxCacheMod, idxCacheCover,
                        idxCacheRev, idxCacheHash, idxCacheDay, idxCacheTime, idxCacheHit,
                        idxPinnedCover, idxStickyOrd, idxLatestOrd, idxLatestOrdId);
                out.add(a);
            }
        }
        schedulePersistOrdinaryCovers(db, toPersist, currentRev, today);
        return out;
    }

    static List<Models.Album> getChildAlbumDefinitions(AppDatabase db, long parentId) {
        SQLiteDatabase sql = db.getReadableDatabase();
        long currentRev = LibrarySchema.readLibraryRevision(sql);
        long today = LocalDate.now().toEpochDay();
        String query = "WITH members AS ("
                + "SELECT ai.album_id,COUNT(*) AS count,MAX(m.date_modified) AS modified,MAX(ai.media_id) AS latest_id "
                + "FROM albums a0 JOIN album_items ai ON ai.album_id=a0.id JOIN media m ON m.id=ai.media_id "
                + "WHERE a0.parent_id=? AND m.deleted=0 AND m.excluded=0 AND m.offline=0 GROUP BY ai.album_id) "
                + "SELECT a.*,COALESCE(members.count,0) AS cnt,COALESCE(members.modified,0) AS modified,"
                + "(SELECT COUNT(*) FROM albums b WHERE b.parent_id=a.id) AS child_cnt,"
                + "c.media_count AS cache_cnt,c.latest_modified AS cache_mod,c.cover_media_id AS cache_cover_id,"
                + "c.cover_uri AS cache_cover,c.cover_order AS cache_cover_order,c.library_rev AS cache_rev,"
                + "c.rule_hash AS cache_rule_hash,c.computed_day AS cache_day,"
                + "c.time_sensitive AS cache_time_sensitive,c.album_id AS cache_hit,"
                + "(SELECT m.uri FROM media m WHERE m.id=a.cover_media_id AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.is_video=0) AS pinned_cover,"
                + "CASE WHEN a.is_smart=0 AND c.cover_media_id>0 AND ms.id IS NOT NULL"
                + " AND EXISTS(SELECT 1 FROM album_items ai2 WHERE ai2.album_id=a.id AND ai2.media_id=ms.id)"
                + " THEN ms.uri ELSE NULL END AS sticky_ordinary_cover,"
                + "ml.uri AS latest_ordinary_cover,"
                + "COALESCE(members.latest_id,0) AS latest_ordinary_id "
                + "FROM albums a "
                + "LEFT JOIN members ON members.album_id=a.id "
                + "LEFT JOIN album_stats_cache c ON c.album_id=a.id "
                + "LEFT JOIN media ms ON ms.id=c.cover_media_id AND ms.deleted=0 AND ms.excluded=0 AND ms.offline=0 "
                + "LEFT JOIN media ml ON ml.id=members.latest_id "
                + "WHERE a.parent_id=? "
                + "ORDER BY a.sort_order,a.name COLLATE NOCASE";
        List<Models.Album> out = new ArrayList<>();
        List<PendingOrdinaryCover> toPersist = new ArrayList<>();
        String pid = Long.toString(parentId);
        try (Cursor c = sql.rawQuery(query, new String[]{pid, pid})) {
            int idxCacheCnt = c.getColumnIndex("cache_cnt");
            int idxCacheMod = c.getColumnIndex("cache_mod");
            int idxCacheCover = c.getColumnIndex("cache_cover");
            int idxCacheRev = c.getColumnIndex("cache_rev");
            int idxCacheHash = c.getColumnIndex("cache_rule_hash");
            int idxCacheDay = c.getColumnIndex("cache_day");
            int idxCacheTime = c.getColumnIndex("cache_time_sensitive");
            int idxCacheHit = c.getColumnIndex("cache_hit");
            int idxPinnedCover = c.getColumnIndex("pinned_cover");
            int idxStickyOrd = c.getColumnIndex("sticky_ordinary_cover");
            int idxLatestOrd = c.getColumnIndex("latest_ordinary_cover");
            int idxLatestOrdId = c.getColumnIndex("latest_ordinary_id");
            while (c.moveToNext()) {
                Models.Album a = db.readAlbum(c);
                applyCacheColumns(a, c, currentRev, today, toPersist,
                        idxCacheCnt, idxCacheMod, idxCacheCover,
                        idxCacheRev, idxCacheHash, idxCacheDay, idxCacheTime, idxCacheHit,
                        idxPinnedCover, idxStickyOrd, idxLatestOrd, idxLatestOrdId);
                out.add(a);
            }
        }
        schedulePersistOrdinaryCovers(db, toPersist, currentRev, today);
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
        String query = "WITH members AS ("
                + "SELECT ai.album_id,COUNT(*) AS count,MAX(m.date_modified) AS modified,MAX(ai.media_id) AS latest_id "
                + "FROM album_items ai JOIN media m ON m.id=ai.media_id "
                + "WHERE ai.album_id=? AND m.deleted=0 AND m.excluded=0 AND m.offline=0 GROUP BY ai.album_id) "
                + "SELECT a.*,COALESCE(members.count,0) AS cnt,COALESCE(members.modified,0) AS modified,"
                + "(SELECT COUNT(*) FROM albums b WHERE b.parent_id=a.id) AS child_cnt,"
                + "c.media_count AS cache_cnt,c.latest_modified AS cache_mod,c.cover_media_id AS cache_cover_id,"
                + "c.cover_uri AS cache_cover,c.cover_order AS cache_cover_order,c.library_rev AS cache_rev,"
                + "c.rule_hash AS cache_rule_hash,c.computed_day AS cache_day,"
                + "c.time_sensitive AS cache_time_sensitive,c.album_id AS cache_hit,"
                + "(SELECT m.uri FROM media m WHERE m.id=a.cover_media_id AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.is_video=0) AS pinned_cover,"
                + "CASE WHEN a.is_smart=0 AND c.cover_media_id>0 AND ms.id IS NOT NULL"
                + " AND EXISTS(SELECT 1 FROM album_items ai2 WHERE ai2.album_id=a.id AND ai2.media_id=ms.id)"
                + " THEN ms.uri ELSE NULL END AS sticky_ordinary_cover,"
                + "ml.uri AS latest_ordinary_cover,"
                + "COALESCE(members.latest_id,0) AS latest_ordinary_id "
                + "FROM albums a "
                + "LEFT JOIN members ON members.album_id=a.id "
                + "LEFT JOIN album_stats_cache c ON c.album_id=a.id "
                + "LEFT JOIN media ms ON ms.id=c.cover_media_id AND ms.deleted=0 AND ms.excluded=0 AND ms.offline=0 "
                + "LEFT JOIN media ml ON ml.id=members.latest_id "
                + "WHERE a.id=?";
        Models.Album a = null;
        List<PendingOrdinaryCover> toPersist = new ArrayList<>(1);
        String sid = Long.toString(id);
        try (Cursor c = sql.rawQuery(query, new String[]{sid, sid})) {
            if (c.moveToFirst()) {
                a = db.readAlbum(c);
                applyCacheColumns(a, c, currentRev, today, toPersist,
                        c.getColumnIndex("cache_cnt"), c.getColumnIndex("cache_mod"),
                        c.getColumnIndex("cache_cover"), c.getColumnIndex("cache_rev"),
                        c.getColumnIndex("cache_rule_hash"), c.getColumnIndex("cache_day"),
                        c.getColumnIndex("cache_time_sensitive"), c.getColumnIndex("cache_hit"),
                        c.getColumnIndex("pinned_cover"), c.getColumnIndex("sticky_ordinary_cover"),
                        c.getColumnIndex("latest_ordinary_cover"), c.getColumnIndex("latest_ordinary_id"));
            }
        }
        schedulePersistOrdinaryCovers(db, toPersist, currentRev, today);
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
        AlbumRules.CompiledRule compiled = AlbumRules.compile(db, album.id, sharedDefs);

        String pinnedCover = album.coverMediaId > 0 ? queryPinnedCover(sql, album.coverMediaId) : null;
        long prevStickyId = pinnedCover == null ? readCachedCoverMediaId(sql, album.id) : 0L;
        int count = 0;
        long modified = 0L;
        long resolvedCoverId = pinnedCover != null ? album.coverMediaId : 0L;
        String coverUri = pinnedCover;
        boolean coverComputed = true;

        if (compiled.valid) {
            String[] args = compiled.sql.args.toArray(new String[0]);
            long latestId = 0L;
            try (Cursor rows = sql.rawQuery(
                    "SELECT COUNT(*),COALESCE(MAX(m.date_modified),0),COALESCE(MAX(m.id),0) FROM media m WHERE ("
                            + compiled.sql.where + ")",
                    args)) {
                if (rows.moveToFirst()) {
                    count = rows.getInt(0);
                    modified = rows.getLong(1);
                    latestId = rows.getLong(2);
                }
            }
            if (pinnedCover == null && count > 0) {
                if (prevStickyId > 0L) {
                    String[] stickyArgs = new String[args.length + 1];
                    stickyArgs[0] = Long.toString(prevStickyId);
                    System.arraycopy(args, 0, stickyArgs, 1, args.length);
                    try (Cursor sticky = sql.rawQuery(
                            "SELECT m.id,m.uri FROM media m WHERE m.id=? AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND ("
                                    + compiled.sql.where + ") LIMIT 1",
                            stickyArgs)) {
                        if (sticky.moveToFirst()) {
                            String uri = sticky.getString(1);
                            if (uri != null && !uri.isEmpty()) {
                                resolvedCoverId = sticky.getLong(0);
                                coverUri = uri;
                            }
                        }
                    }
                }
                if (coverUri == null) {
                    if (latestId > 0L) {
                        String latestUri = queryLiveMediaUri(sql, latestId);
                        if (latestUri != null) {
                            resolvedCoverId = latestId;
                            coverUri = latestUri;
                        }
                    }
                    if (coverUri == null) {
                        try (Cursor latest = sql.rawQuery(
                                "SELECT m.id,m.uri FROM media m WHERE (" + compiled.sql.where
                                        + ") ORDER BY m.id DESC LIMIT 1",
                                args)) {
                            if (latest.moveToFirst()) {
                                String uri = latest.getString(1);
                                if (uri != null && !uri.isEmpty()) {
                                    resolvedCoverId = latest.getLong(0);
                                    coverUri = uri;
                                }
                            }
                        }
                    }
                }
            }
        }

        if (revBefore >= 0) {
            persistStats(db, album.id, count, modified, resolvedCoverId, coverUri,
                    STICKY_COVER_ORDER, revBefore, ruleHash(album), today, compiled.timeSensitive);
        }
        return new RefreshResult(count, modified, coverUri, coverComputed);
    }

    static String resolveAlbumCoverUri(AppDatabase db, Models.Album album) {
        if (db == null || album == null) return null;
        SQLiteDatabase sql = db.getReadableDatabase();
        try (Cursor selected = sql.rawQuery(
                "SELECT m.uri FROM albums a JOIN media m ON m.id=a.cover_media_id"
                        + " WHERE a.id=? AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.is_video=0",
                new String[]{Long.toString(album.id)})) {
            if (selected.moveToFirst()) return selected.getString(0);
        }
        long prevStickyId = readCachedCoverMediaId(sql, album.id);
        if (!album.smart) {
            if (prevStickyId > 0L) {
                try (Cursor sticky = sql.rawQuery(
                        "SELECT m.uri FROM album_items ai JOIN media m ON m.id=ai.media_id"
                                + " WHERE ai.album_id=? AND ai.media_id=? AND m.deleted=0 AND m.excluded=0 AND m.offline=0 LIMIT 1",
                        new String[]{Long.toString(album.id), Long.toString(prevStickyId)})) {
                    if (sticky.moveToFirst()) {
                        String uri = sticky.getString(0);
                        if (uri != null && !uri.isEmpty()) return uri;
                    }
                }
            }
            try (Cursor latest = sql.rawQuery(
                    "SELECT m.id,m.uri FROM album_items ai JOIN media m ON m.id=ai.media_id"
                            + " WHERE ai.album_id=? AND m.deleted=0 AND m.excluded=0 AND m.offline=0"
                            + " ORDER BY ai.media_id DESC LIMIT 1",
                    new String[]{Long.toString(album.id)})) {
                if (latest.moveToFirst()) {
                    long mediaId = latest.getLong(0);
                    String uri = latest.getString(1);
                    if (uri != null && !uri.isEmpty()) {
                        long rev = LibrarySchema.readLibraryRevision(sql);
                        if (rev >= 0) {
                            persistStats(db, album.id, album.count, album.modified, mediaId, uri,
                                    STICKY_COVER_ORDER, rev, ruleHash(album), LocalDate.now().toEpochDay(), false);
                        }
                        return uri;
                    }
                }
            }
            return null;
        }
        AlbumRules.CompiledRule compiled = AlbumRules.compile(db, album.id, null);
        if (!compiled.valid) return null;
        String[] args = compiled.sql.args.toArray(new String[0]);
        if (prevStickyId > 0L) {
            String[] stickyArgs = new String[args.length + 1];
            stickyArgs[0] = Long.toString(prevStickyId);
            System.arraycopy(args, 0, stickyArgs, 1, args.length);
            try (Cursor sticky = sql.rawQuery(
                    "SELECT m.uri FROM media m WHERE m.id=? AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND ("
                            + compiled.sql.where + ") LIMIT 1",
                    stickyArgs)) {
                if (sticky.moveToFirst()) {
                    String uri = sticky.getString(0);
                    if (uri != null && !uri.isEmpty()) return uri;
                }
            }
        }
        try (Cursor latest = sql.rawQuery(
                "SELECT m.id,m.uri FROM media m WHERE (" + compiled.sql.where + ") ORDER BY m.id DESC LIMIT 1",
                args)) {
            if (latest.moveToFirst()) {
                long mediaId = latest.getLong(0);
                String uri = latest.getString(1);
                if (uri != null && !uri.isEmpty()) {
                    long rev = LibrarySchema.readLibraryRevision(sql);
                    if (rev >= 0) {
                        persistStats(db, album.id, album.count, album.modified, mediaId, uri,
                                STICKY_COVER_ORDER, rev, ruleHash(album), LocalDate.now().toEpochDay(), compiled.timeSensitive);
                    }
                    return uri;
                }
            }
        }
        return null;
    }

    static void cacheOrdinaryCover(AppDatabase db, Models.Album album, String coverUri) {
        if (db == null || album == null || album.smart || coverUri == null) return;
        SQLiteDatabase sql = db.getReadableDatabase();
        long rev = LibrarySchema.readLibraryRevision(sql);
        if (rev < 0) return;
        long coverId = 0L;
        try (Cursor c = sql.rawQuery("SELECT id FROM media WHERE uri=? LIMIT 1", new String[]{coverUri})) {
            if (c.moveToFirst()) coverId = c.getLong(0);
        } catch (Exception ignored) {
        }
        persistStats(db, album.id, album.count, album.modified, coverId, coverUri, STICKY_COVER_ORDER,
                rev, ruleHash(album), LocalDate.now().toEpochDay(), false);
    }

    private static void schedulePersistOrdinaryCovers(AppDatabase db, List<PendingOrdinaryCover> batch,
                                                      long rev, long today) {
        if (batch == null || batch.isEmpty() || rev < 0) return;
        final List<PendingOrdinaryCover> copy = new ArrayList<>(batch);
        CACHE_WRITER.execute(() -> {
            synchronized (CACHE_WRITE_LOCK) {
                try {
                    SQLiteDatabase writable = db.getWritableDatabase();
                    if (writable.isReadOnly()) return;
                    if (LibrarySchema.readLibraryRevision(writable) != rev) return;
                    writable.beginTransactionNonExclusive();
                    try {
                        if (LibrarySchema.readLibraryRevision(writable) != rev) return;
                        long now = System.currentTimeMillis();
                        for (int i = 0, n = copy.size(); i < n; i++) {
                            PendingOrdinaryCover item = copy.get(i);
                            writable.execSQL(
                                    "INSERT OR REPLACE INTO album_stats_cache("
                                            + "album_id,media_count,latest_modified,cover_media_id,cover_uri,cover_order,"
                                            + "library_rev,rule_hash,computed_day,time_sensitive,updated_at) "
                                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                                    new Object[]{
                                            item.albumId,
                                            item.count,
                                            item.modified,
                                            item.coverMediaId,
                                            item.coverUri,
                                            STICKY_COVER_ORDER,
                                            rev,
                                            item.ruleHash,
                                            today,
                                            0,
                                            now
                                    });
                        }
                        writable.setTransactionSuccessful();
                    } finally {
                        writable.endTransaction();
                    }
                } catch (Exception ignored) {
                }
            }
        });
    }

    private static void persistStats(AppDatabase db, long albumId, int count, long modified,
                                     long coverMediaId, String coverUri, String coverOrder, long libraryRev,
                                     String ruleHash, long computedDay, boolean timeSensitive) {
        synchronized (CACHE_WRITE_LOCK) {
            try {
                SQLiteDatabase writable = db.getWritableDatabase();
                if (writable.isReadOnly()) return;
                writable.execSQL(
                        "INSERT OR REPLACE INTO album_stats_cache("
                                + "album_id,media_count,latest_modified,cover_media_id,cover_uri,cover_order,"
                                + "library_rev,rule_hash,computed_day,time_sensitive,updated_at) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                        new Object[]{
                                albumId,
                                count,
                                modified,
                                coverUri != null ? coverMediaId : 0L,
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
                                          List<PendingOrdinaryCover> toPersist,
                                          int idxCacheCnt, int idxCacheMod, int idxCacheCover,
                                          int idxCacheRev, int idxCacheHash, int idxCacheDay, int idxCacheTime,
                                          int idxCacheHit, int idxPinnedCover,
                                          int idxStickyOrd, int idxLatestOrd, int idxLatestOrdId) {
        String pinned = idxPinnedCover >= 0 && !c.isNull(idxPinnedCover) ? c.getString(idxPinnedCover) : null;
        if (pinned != null && !pinned.isEmpty()) a.coverUri = pinned;
        boolean cacheHit = idxCacheHit >= 0 && !c.isNull(idxCacheHit);
        if (!a.smart) {
            a.statsStale = false;
            if (a.coverUri == null && a.count > 0) {
                String sticky = idxStickyOrd >= 0 && !c.isNull(idxStickyOrd) ? c.getString(idxStickyOrd) : null;
                if (sticky != null && !sticky.isEmpty()) {
                    a.coverUri = sticky;
                } else {
                    String latest = idxLatestOrd >= 0 && !c.isNull(idxLatestOrd) ? c.getString(idxLatestOrd) : null;
                    long latestId = idxLatestOrdId >= 0 && !c.isNull(idxLatestOrdId) ? c.getLong(idxLatestOrdId) : 0L;
                    if (latest != null && !latest.isEmpty()) {
                        a.coverUri = latest;
                        if (latestId > 0L && toPersist != null) {
                            toPersist.add(new PendingOrdinaryCover(a.id, a.count, a.modified, latestId, latest, ruleHash(a)));
                        }
                    }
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
            if (a.coverUri == null && a.count > 0) {
                String cachedCover = c.getString(idxCacheCover);
                if (cachedCover != null && !cachedCover.isEmpty()) {
                    a.coverUri = cachedCover;
                }
            }
        }
        a.statsStale = !fresh;
    }

    private static long readCachedCoverMediaId(SQLiteDatabase sql, long albumId) {
        try (Cursor c = sql.rawQuery("SELECT cover_media_id FROM album_stats_cache WHERE album_id=?",
                new String[]{Long.toString(albumId)})) {
            if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) {
        }
        return 0L;
    }

    private static String queryPinnedCover(SQLiteDatabase sql, long coverMediaId) {
        try (Cursor c = sql.rawQuery(
                "SELECT uri FROM media WHERE id=? AND deleted=0 AND excluded=0 AND offline=0 AND is_video=0",
                new String[]{Long.toString(coverMediaId)})) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    private static String queryLiveMediaUri(SQLiteDatabase sql, long mediaId) {
        try (Cursor c = sql.rawQuery(
                "SELECT uri FROM media WHERE id=? AND deleted=0 AND excluded=0 AND offline=0",
                new String[]{Long.toString(mediaId)})) {
            if (c.moveToFirst()) {
                String uri = c.getString(0);
                return (uri != null && !uri.isEmpty()) ? uri : null;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    static String coverOrderKey(AppDatabase db) {
        return STICKY_COVER_ORDER;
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
