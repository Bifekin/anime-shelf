package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Persistent folder statistics cache (folder_stats_cache) with O(F) in-memory tree reconstruction,
 * post-order pure-parent cover inheritance, and write-behind persistence.
 */
final class FolderStatsCache {
    static final String SETTING_REV = "folder_stats_rev";
    static final String MANUAL_SORT_KEY = "*";

    private static final Object WRITE_LOCK = new Object();
    private static final Object MEMORY_LOCK = new Object();
    private static final ExecutorService CACHE_WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "FolderStatsCacheWriter");
        t.setDaemon(true);
        return t;
    });

    private static int cachedDbId;
    private static long cachedRev = -1L;
    private static List<DirectRow> cachedRows;
    private static final Map<String, CachedCover> pendingCovers = new HashMap<>();

    static final class DirectRow {
        final String folderPath;
        final String volume;
        final String relativeFolder;
        final int directCount;
        final long directModified;
        final String coverUri;
        final String sortKey;

        DirectRow(String folderPath, String volume, String relativeFolder,
                  int directCount, long directModified, String coverUri, String sortKey) {
            this.folderPath = folderPath;
            this.volume = volume;
            this.relativeFolder = relativeFolder;
            this.directCount = directCount;
            this.directModified = directModified;
            this.coverUri = coverUri;
            this.sortKey = sortKey == null ? "" : sortKey;
        }
    }

    private static final class CachedCover {
        final String coverUri;
        final long libraryRev;
        final String sortKey;

        CachedCover(String coverUri, long libraryRev, String sortKey) {
            this.coverUri = coverUri;
            this.libraryRev = libraryRev;
            this.sortKey = sortKey == null ? "" : sortKey;
        }
    }

    static final class TreeResult {
        final List<Models.FolderNode> roots;
        final Map<String, Models.FolderNode> nodes;
        final long libraryRev;
        final String sortKey;
        final boolean cacheHit;

        TreeResult(List<Models.FolderNode> roots, Map<String, Models.FolderNode> nodes,
                   long libraryRev, String sortKey, boolean cacheHit) {
            this.roots = roots;
            this.nodes = nodes;
            this.libraryRev = libraryRev;
            this.sortKey = sortKey;
            this.cacheHit = cacheHit;
        }
    }

    private FolderStatsCache() {}

    static void invalidate() {
        synchronized (MEMORY_LOCK) {
            cachedDbId = 0;
            cachedRev = -1L;
            cachedRows = null;
            pendingCovers.clear();
        }
    }

    static void flushPendingCacheWrites() {
        try {
            Future<?> barrier = CACHE_WRITER.submit(() -> {});
            barrier.get();
        } catch (Exception ignored) {
        }
        invalidate();
    }

    static void onManualCoverChanged(AppDatabase db, String folderPath, String newCoverUri) {
        if (db == null || folderPath == null) return;
        int dbId = System.identityHashCode(db);
        synchronized (MEMORY_LOCK) {
            if (cachedDbId == dbId) {
                cachedRev = -1L;
                cachedRows = null;
                pendingCovers.remove(folderPath);
            }
        }
        try {
            SQLiteDatabase wdb = db.getWritableDatabase();
            if (newCoverUri == null) {
                wdb.execSQL("UPDATE folder_stats_cache SET cover_uri=NULL,sort_key='' WHERE folder_path=?",
                        new Object[]{folderPath});
            } else {
                wdb.execSQL("UPDATE folder_stats_cache SET cover_uri=?,sort_key=? WHERE folder_path=?",
                        new Object[]{newCoverUri, MANUAL_SORT_KEY, folderPath});
            }
        } catch (Exception ignored) {
        }
    }

    static TreeResult readTree(Context context, AppDatabase db, boolean imagesOnly, boolean inheritPureParentCovers) {
        SQLiteDatabase sql = db.getReadableDatabase();
        long currentRev = LibrarySchema.readLibraryRevision(sql);
        String sortKey = CategoryCovers.folderSortKey(context, db);

        if (imagesOnly) {
            List<DirectRow> rows = queryDirectRowsFromMedia(sql, true, "", null);
            Map<String, Models.FolderNode> nodes = new LinkedHashMap<>(rows.size() * 2 + 8);
            List<Models.FolderNode> roots = buildTreeFromRows(rows, nodes, sortKey, null);
            CategoryCovers.applyFolders(db, nodes);
            CategoryOrder.folders(context, roots);
            if (inheritPureParentCovers) inheritPureParentCovers(roots);
            return new TreeResult(roots, nodes, currentRev, sortKey, false);
        }

        int dbId = System.identityHashCode(db);
        List<DirectRow> rows = null;
        Map<String, CachedCover> coverOverlay = null;
        boolean cacheHit = false;

        synchronized (MEMORY_LOCK) {
            if (cachedDbId == dbId && currentRev >= 0 && cachedRev == currentRev && cachedRows != null) {
                rows = cachedRows;
                cacheHit = true;
            }
            if (cachedDbId == dbId && !pendingCovers.isEmpty()) {
                coverOverlay = new HashMap<>(pendingCovers);
            }
        }

        if (!cacheHit && currentRev >= 0 && readCacheRev(sql) == currentRev) {
            rows = queryDirectRowsFromCache(sql, currentRev, sortKey);
            cacheHit = true;
            synchronized (MEMORY_LOCK) {
                cachedDbId = dbId;
                cachedRev = currentRev;
                cachedRows = rows;
                if (!pendingCovers.isEmpty()) {
                    coverOverlay = new HashMap<>(pendingCovers);
                }
            }
        }

        if (!cacheHit) {
            Map<String, String> existingCovers = readValidCachedCovers(sql, currentRev, sortKey);
            rows = queryDirectRowsFromMedia(sql, false, "", null);
            Map<String, String> manualCovers = readManualCoversMap(sql);
            List<DirectRow> enriched = new ArrayList<>(rows.size());
            for (int i = 0, n = rows.size(); i < n; i++) {
                DirectRow r = rows.get(i);
                String cover = manualCovers.get(r.folderPath);
                String rowSort = cover != null ? MANUAL_SORT_KEY : "";
                if (cover == null) {
                    String kept = existingCovers.get(r.folderPath);
                    if (kept != null) {
                        cover = kept;
                        rowSort = sortKey;
                    }
                }
                enriched.add(new DirectRow(r.folderPath, r.volume, r.relativeFolder,
                        r.directCount, r.directModified, cover, rowSort));
            }
            rows = enriched;
            if (currentRev >= 0) {
                synchronized (MEMORY_LOCK) {
                    if (cachedDbId != dbId) pendingCovers.clear();
                    cachedDbId = dbId;
                    cachedRev = currentRev;
                    cachedRows = rows;
                }
            }
        }

        Map<String, Models.FolderNode> nodes = new LinkedHashMap<>(rows.size() * 2 + 8);
        List<Models.FolderNode> roots = buildTreeFromRows(rows, nodes, sortKey, coverOverlay);
        CategoryOrder.folders(context, roots);
        if (inheritPureParentCovers) inheritPureParentCovers(roots);
        if (!cacheHit && currentRev >= 0) {
            final List<DirectRow> toPersist = rows;
            final long revToPersist = currentRev;
            CACHE_WRITER.execute(() -> persistFullSnapshot(db, toPersist, revToPersist));
        }
        return new TreeResult(roots, nodes, currentRev, sortKey, cacheHit);
    }

    static List<Models.FolderNode> readChildFolderDefinitions(Context context, AppDatabase db, String folderPath) {
        if (folderPath == null || folderPath.isEmpty()) {
            return readTree(context, db, false, true).roots;
        }
        int separator = folderPath.indexOf('|');
        if (separator < 1) return new ArrayList<>();

        SQLiteDatabase sql = db.getReadableDatabase();
        long currentRev = LibrarySchema.readLibraryRevision(sql);
        String sortKey = CategoryCovers.folderSortKey(context, db);
        int dbId = System.identityHashCode(db);

        List<DirectRow> memRows = null;
        Map<String, CachedCover> coverOverlay = null;
        synchronized (MEMORY_LOCK) {
            if (cachedDbId == dbId && currentRev >= 0 && cachedRev == currentRev && cachedRows != null) {
                memRows = cachedRows;
                if (!pendingCovers.isEmpty()) coverOverlay = new HashMap<>(pendingCovers);
            }
        }

        String volume = folderPath.substring(0, separator);
        String path = folderPath.substring(separator + 1);
        String relPrefix = path.isEmpty() ? "" : (path + "/");

        if (memRows != null) {
            List<DirectRow> sliced = new ArrayList<>();
            for (int i = 0, n = memRows.size(); i < n; i++) {
                DirectRow r = memRows.get(i);
                if (!volume.equalsIgnoreCase(r.volume)) continue;
                if (path.isEmpty()) {
                    if (!r.relativeFolder.isEmpty()) sliced.add(r);
                } else if (r.relativeFolder.startsWith(relPrefix)) {
                    sliced.add(r);
                }
            }
            if (sliced.isEmpty()) return new ArrayList<>();
            Map<String, Models.FolderNode> nodes = new LinkedHashMap<>(sliced.size() * 2 + 8);
            List<Models.FolderNode> roots = buildTreeFromRows(sliced, nodes, sortKey, coverOverlay);
            CategoryOrder.folders(context, roots);
            inheritPureParentCovers(roots);
            Models.FolderNode target = nodes.get(folderPath);
            return target != null ? target.children : new ArrayList<>();
        }

        if (currentRev >= 0 && readCacheRev(sql) == currentRev) {
            TreeResult tree = readTree(context, db, false, true);
            Models.FolderNode target = tree.nodes.get(folderPath);
            return target != null ? target.children : new ArrayList<>();
        }

        // Cold cache: slice only the requested folder prefix using idx_media_live_folder_stats.
        String scope = " AND volume=? COLLATE NOCASE AND volume=? COLLATE BINARY";
        String[] args = {volume, volume};
        if (!path.isEmpty()) {
            scope += " AND folder_key>=? AND folder_key<?";
            args = new String[]{volume, volume, path + "/", path + "0"};
        }

        List<DirectRow> scopedRows = queryDirectRowsFromMedia(sql, false, scope, args);
        if (scopedRows.isEmpty()) return new ArrayList<>();
        Map<String, Models.FolderNode> nodes = new LinkedHashMap<>(scopedRows.size() * 2 + 8);
        List<Models.FolderNode> roots = buildTreeFromRows(scopedRows, nodes, sortKey, null);
        CategoryCovers.applyFolders(db, nodes);
        CategoryOrder.folders(context, roots);
        inheritPureParentCovers(roots);
        Models.FolderNode target = nodes.get(folderPath);
        return target != null ? target.children : new ArrayList<>();
    }

    static void recordResolvedCovers(AppDatabase db, Map<String, String> coversByPath, String sortKey, long expectedRev) {
        if (db == null || coversByPath == null || coversByPath.isEmpty() || expectedRev < 0) return;
        String effectiveSort = sortKey == null ? "" : sortKey;
        int dbId = System.identityHashCode(db);
        Map<String, String> snapshot = new HashMap<>(coversByPath);

        synchronized (MEMORY_LOCK) {
            if (cachedDbId != dbId) {
                pendingCovers.clear();
                cachedDbId = dbId;
            }
            for (Map.Entry<String, String> entry : snapshot.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    pendingCovers.put(entry.getKey(), new CachedCover(entry.getValue(), expectedRev, effectiveSort));
                }
            }
            if (cachedRev == expectedRev && cachedRows != null) {
                List<DirectRow> updated = new ArrayList<>(cachedRows.size());
                boolean changed = false;
                for (int i = 0, n = cachedRows.size(); i < n; i++) {
                    DirectRow r = cachedRows.get(i);
                    String resolved = snapshot.get(r.folderPath);
                    if (resolved != null && (!resolved.equals(r.coverUri) || !effectiveSort.equals(r.sortKey))) {
                        updated.add(new DirectRow(r.folderPath, r.volume, r.relativeFolder,
                                r.directCount, r.directModified, resolved, effectiveSort));
                        changed = true;
                    } else {
                        updated.add(r);
                    }
                }
                if (changed) cachedRows = updated;
            }
        }

        CACHE_WRITER.execute(() -> {
            persistCoverUpdates(db, snapshot, effectiveSort, expectedRev);
            synchronized (MEMORY_LOCK) {
                if (cachedDbId == dbId) {
                    for (Map.Entry<String, String> entry : snapshot.entrySet()) {
                        CachedCover cur = pendingCovers.get(entry.getKey());
                        if (cur != null && cur.libraryRev == expectedRev
                                && Objects.equals(cur.coverUri, entry.getValue())
                                && effectiveSort.equals(cur.sortKey)) {
                            pendingCovers.remove(entry.getKey());
                        }
                    }
                }
            }
        });
    }

    static void inheritPureParentCovers(List<Models.FolderNode> roots) {
        if (roots == null || roots.isEmpty()) return;
        for (int i = 0, n = roots.size(); i < n; i++) {
            inheritPostOrder(roots.get(i));
        }
    }

    private static String inheritPostOrder(Models.FolderNode node) {
        String firstChildCover = null;
        List<Models.FolderNode> children = node.children;
        for (int i = 0, n = children.size(); i < n; i++) {
            String childCover = inheritPostOrder(children.get(i));
            if (firstChildCover == null && childCover != null) {
                firstChildCover = childCover;
            }
        }
        if (node.coverUri == null && node.directCount == 0 && node.totalCount > 0 && firstChildCover != null) {
            node.coverUri = firstChildCover;
        }
        return node.coverUri != null ? node.coverUri : firstChildCover;
    }

    static Models.FolderNode firstDirectDescendant(Models.FolderNode node) {
        if (node == null) return null;
        if (node.directCount > 0) return node;
        List<Models.FolderNode> children = node.children;
        for (int i = 0, n = children.size(); i < n; i++) {
            Models.FolderNode found = firstDirectDescendant(children.get(i));
            if (found != null) return found;
        }
        return null;
    }

    private static List<Models.FolderNode> buildTreeFromRows(
            List<DirectRow> rows,
            Map<String, Models.FolderNode> nodes,
            String sortKey,
            Map<String, CachedCover> coverOverlay) {
        List<Models.FolderNode> roots = new ArrayList<>(4);
        StringBuilder keyBuilder = new StringBuilder(96);

        for (int i = 0, n = rows.size(); i < n; i++) {
            DirectRow row = rows.get(i);
            String volume = row.volume;
            String rel = row.relativeFolder;
            int count = row.directCount;
            long modified = row.directModified;

            String rootKey = volume + "|";
            Models.FolderNode parent = nodes.get(rootKey);
            if (parent == null) {
                parent = new Models.FolderNode();
                parent.path = rootKey;
                parent.name = "primary".equalsIgnoreCase(volume) ? "内部存储" : "存储卡 " + volume;
                nodes.put(rootKey, parent);
                roots.add(parent);
            }
            if (modified > parent.modified) parent.modified = modified;
            parent.totalCount += count;

            if (rel != null && !rel.isEmpty()) {
                keyBuilder.setLength(0);
                keyBuilder.append(rootKey);
                int start = 0;
                int len = rel.length();
                while (start < len) {
                    int slash = rel.indexOf('/', start);
                    int end = slash < 0 ? len : slash;
                    if (end > start) {
                        String part = rel.substring(start, end);
                        if (keyBuilder.length() > rootKey.length()) keyBuilder.append('/');
                        keyBuilder.append(part);
                        String nodeKey = keyBuilder.toString();
                        Models.FolderNode node = nodes.get(nodeKey);
                        if (node == null) {
                            node = new Models.FolderNode();
                            node.path = nodeKey;
                            node.name = part;
                            nodes.put(nodeKey, node);
                            parent.children.add(node);
                        }
                        if (modified > node.modified) node.modified = modified;
                        node.totalCount += count;
                        parent = node;
                    }
                    start = slash < 0 ? len : slash + 1;
                }
            }

            parent.directCount += count;
            if (modified > parent.directModified) parent.directModified = modified;

            boolean rowCoverMatches = MANUAL_SORT_KEY.equals(row.sortKey) || sortKey.equals(row.sortKey);
            String cover = rowCoverMatches ? row.coverUri : null;
            if (coverOverlay != null) {
                CachedCover pending = coverOverlay.get(parent.path);
                if (pending != null && (MANUAL_SORT_KEY.equals(pending.sortKey) || sortKey.equals(pending.sortKey))) {
                    cover = pending.coverUri;
                }
            }
            if (cover != null) parent.coverUri = cover;
        }
        return roots;
    }

    private static long readCacheRev(SQLiteDatabase sql) {
        try (Cursor c = sql.rawQuery("SELECT value FROM library_settings WHERE key=?", new String[]{SETTING_REV})) {
            if (c.moveToFirst()) {
                String v = c.getString(0);
                if (v != null) return Long.parseLong(v);
            }
        } catch (Exception ignored) {
        }
        return -1L;
    }

    private static List<DirectRow> queryDirectRowsFromCache(SQLiteDatabase sql, long currentRev, String sortKey) {
        List<DirectRow> rows = new ArrayList<>();
        try (Cursor c = sql.rawQuery(
                "SELECT folder_path,volume,direct_count,direct_modified,cover_uri,library_rev,sort_key"
                        + " FROM folder_stats_cache ORDER BY folder_path", null)) {
            while (c.moveToNext()) {
                String folderPath = c.getString(0);
                String volume = c.getString(1);
                int directCount = c.getInt(2);
                long directModified = c.getLong(3);
                String coverUri = c.getString(4);
                long rowRev = c.getLong(5);
                String rowSort = c.getString(6);
                int split = folderPath.indexOf('|');
                String rel = split >= 0 ? folderPath.substring(split + 1) : "";
                boolean coverValid = rowRev == currentRev
                        && (MANUAL_SORT_KEY.equals(rowSort) || sortKey.equals(rowSort));
                rows.add(new DirectRow(folderPath, volume, rel, directCount, directModified,
                        coverValid ? coverUri : null, coverValid ? rowSort : ""));
            }
        }
        return rows;
    }

    private static Map<String, String> readValidCachedCovers(SQLiteDatabase sql, long currentRev, String sortKey) {
        if (currentRev < 0) return Collections.emptyMap();
        Map<String, String> covers = new HashMap<>();
        try (Cursor c = sql.rawQuery(
                "SELECT folder_path,cover_uri FROM folder_stats_cache"
                        + " WHERE library_rev=? AND sort_key=? AND cover_uri IS NOT NULL",
                new String[]{Long.toString(currentRev), sortKey})) {
            while (c.moveToNext()) {
                covers.put(c.getString(0), c.getString(1));
            }
        } catch (Exception ignored) {
        }
        return covers;
    }

    private static Map<String, String> readManualCoversMap(SQLiteDatabase sql) {
        Map<String, String> manual = new HashMap<>();
        String q = "SELECT c.folder,m.uri,m.volume,m.folder_key,m.relative_path"
                + " FROM folder_covers c CROSS JOIN media m ON m.id=c.media_id"
                + " WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.is_video=0";
        try (Cursor c = sql.rawQuery(q, null)) {
            while (c.moveToNext()) {
                String key = c.getString(0);
                int split = key.indexOf('|');
                if (split < 0) continue;
                String path = key.substring(split + 1);
                String actual = c.getString(3);
                if (key.substring(0, split).equalsIgnoreCase(c.getString(2))
                        && (path.isEmpty()
                                ? (c.isNull(4) || c.getString(4).isEmpty())
                                : (path.equals(actual) && c.getString(4) != null && !c.getString(4).isEmpty()))) {
                    manual.put(key, c.getString(1));
                }
            }
        } catch (Exception ignored) {
        }
        return manual;
    }

    private static List<DirectRow> queryDirectRowsFromMedia(
            SQLiteDatabase sql, boolean imagesOnly, String scope, String[] args) {
        if (imagesOnly) {
            List<DirectRow> rows = new ArrayList<>();
            String query = "SELECT volume,CASE WHEN COALESCE(relative_path,'')='' THEN '' ELSE folder_key END AS folder,"
                    + "COUNT(*),MAX(date_modified) FROM media WHERE deleted=0 AND excluded=0 AND offline=0 AND is_video=0"
                    + scope
                    + " GROUP BY volume,folder ORDER BY volume,folder";
            try (Cursor c = sql.rawQuery(query, args)) {
                while (c.moveToNext()) {
                    String volume = c.getString(0);
                    String folder = c.getString(1);
                    if (folder == null) folder = "未分类";
                    rows.add(new DirectRow(volume + "|" + folder, volume, folder,
                            c.getInt(2), c.getLong(3), null, ""));
                }
            }
            return rows;
        }

        List<DirectRow> rows = new ArrayList<>();
        boolean needsUncategorizedSplit = false;
        String query = "SELECT volume,folder_key,COUNT(*),MAX(date_modified)"
                + " FROM media"
                + " WHERE deleted=0 AND excluded=0 AND offline=0"
                + scope
                + " GROUP BY volume,folder_key";
        try (Cursor c = sql.rawQuery(query, args)) {
            while (c.moveToNext()) {
                String volume = c.getString(0);
                String folderKey = c.getString(1);
                if (folderKey == null || folderKey.isEmpty() || "未分类".equals(folderKey)) {
                    needsUncategorizedSplit = true;
                    continue;
                }
                rows.add(new DirectRow(volume + "|" + folderKey, volume, folderKey,
                        c.getInt(2), c.getLong(3), null, ""));
            }
        }
        if (needsUncategorizedSplit) {
            String splitQuery = "SELECT volume,CASE WHEN COALESCE(relative_path,'')='' THEN '' ELSE COALESCE(folder_key,'未分类') END AS folder,"
                    + "COUNT(*),MAX(date_modified) FROM media"
                    + " WHERE deleted=0 AND excluded=0 AND offline=0"
                    + " AND (folder_key IS NULL OR folder_key='' OR folder_key='未分类')"
                    + scope
                    + " GROUP BY volume,folder";
            try (Cursor c = sql.rawQuery(splitQuery, args)) {
                while (c.moveToNext()) {
                    String volume = c.getString(0);
                    String folder = c.getString(1);
                    if (folder == null) folder = "";
                    rows.add(new DirectRow(volume + "|" + folder, volume, folder,
                            c.getInt(2), c.getLong(3), null, ""));
                }
            }
        }
        return rows;
    }

    private static void persistFullSnapshot(AppDatabase db, List<DirectRow> rows, long expectedRev) {
        synchronized (WRITE_LOCK) {
            try {
                SQLiteDatabase wdb = db.getWritableDatabase();
                if (LibrarySchema.readLibraryRevision(wdb) != expectedRev) return;
                wdb.beginTransactionNonExclusive();
                try {
                    if (LibrarySchema.readLibraryRevision(wdb) != expectedRev) return;
                    wdb.delete("folder_stats_cache", null, null);
                    try (SQLiteStatement ins = wdb.compileStatement(
                            "INSERT OR REPLACE INTO folder_stats_cache"
                                    + "(folder_path,volume,direct_count,direct_modified,cover_uri,library_rev,sort_key)"
                                    + " VALUES(?,?,?,?,?,?,?)")) {
                        for (int i = 0, total = rows.size(); i < total; i++) {
                            DirectRow r = rows.get(i);
                            ins.clearBindings();
                            ins.bindString(1, r.folderPath);
                            ins.bindString(2, r.volume);
                            ins.bindLong(3, r.directCount);
                            ins.bindLong(4, r.directModified);
                            if (r.coverUri == null) ins.bindNull(5);
                            else ins.bindString(5, r.coverUri);
                            ins.bindLong(6, expectedRev);
                            ins.bindString(7, r.sortKey);
                            ins.executeInsert();
                        }
                    }
                    wdb.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",
                            new Object[]{SETTING_REV, Long.toString(expectedRev)});
                    wdb.setTransactionSuccessful();
                } finally {
                    wdb.endTransaction();
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static void persistCoverUpdates(AppDatabase db, Map<String, String> coversByPath,
                                            String sortKey, long expectedRev) {
        synchronized (WRITE_LOCK) {
            try {
                SQLiteDatabase wdb = db.getWritableDatabase();
                if (LibrarySchema.readLibraryRevision(wdb) != expectedRev) return;
                wdb.beginTransactionNonExclusive();
                try {
                    if (LibrarySchema.readLibraryRevision(wdb) != expectedRev) return;
                    for (Map.Entry<String, String> entry : coversByPath.entrySet()) {
                        if (entry.getKey() == null || entry.getValue() == null) continue;
                        wdb.execSQL("UPDATE folder_stats_cache SET cover_uri=?,sort_key=?"
                                + " WHERE folder_path=? AND library_rev=?",
                                new Object[]{entry.getValue(), sortKey, entry.getKey(), expectedRev});
                    }
                    wdb.setTransactionSuccessful();
                } finally {
                    wdb.endTransaction();
                }
            } catch (Exception ignored) {
            }
        }
    }
}
