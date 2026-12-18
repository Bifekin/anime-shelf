package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import com.animeshelf.app.hidden.HiddenSql;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Persistent folder statistics cache (folder_stats_cache) with O(F) in-memory tree reconstruction,
 * 3-tier sticky default cover resolution (manual > surviving sticky > MAX(id)),
 * post-order pure-parent cover inheritance, and write-behind persistence.
 */
final class FolderStatsCache {
    // An older app may have cached a pending URI at the current revision. Rebuild once
    // and salvage only sticky IDs that pass the current visibility and folder checks.
    static final String SETTING_REV = "folder_stats_rev_scoped_v3";
    static final String MANUAL_SORT_KEY = "*";
    static final String STICKY_SORT_KEY = "sticky_max_id";

    private static final Object WRITE_LOCK = new Object();
    private static final Object MEMORY_LOCK = new Object();
    private static final ScheduledExecutorService CACHE_WRITER = Executors.newSingleThreadScheduledExecutor(r -> {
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
        final long coverMediaId;
        final String coverUri;
        final String sortKey;

        DirectRow(String folderPath, String volume, String relativeFolder,
                  int directCount, long directModified, long coverMediaId, String coverUri, String sortKey) {
            this.folderPath = folderPath;
            this.volume = volume;
            this.relativeFolder = relativeFolder;
            this.directCount = directCount;
            this.directModified = directModified;
            this.coverMediaId = coverMediaId;
            this.coverUri = coverUri;
            this.sortKey = sortKey == null ? "" : sortKey;
        }
    }

    private static final class CachedCover {
        final long coverMediaId;
        final String coverUri;
        final long libraryRev;
        final String sortKey;

        CachedCover(long coverMediaId, String coverUri, long libraryRev, String sortKey) {
            this.coverMediaId = coverMediaId;
            this.coverUri = coverUri;
            this.libraryRev = libraryRev;
            this.sortKey = sortKey == null ? "" : sortKey;
        }
    }

    static final class ValidCover {
        final long mediaId;
        final String uri;

        ValidCover(long mediaId, String uri) {
            this.mediaId = mediaId;
            this.uri = uri;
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

    /** Read only a current in-memory snapshot. Never wake a storage provider for a suggestion. */
    static Map<String, Long> folderModifiedMap(AppDatabase db) {
        long revision = CatalogRevision.folders(db.getReadableDatabase());
        List<DirectRow> snapshot;
        synchronized (MEMORY_LOCK) {
            if (revision < 0 || cachedRev != revision || cachedDbId != System.identityHashCode(db)
                    || cachedRows == null) return Map.of();
            snapshot = cachedRows;
        }
        Map<String, Long> latest = new HashMap<>();
        for (DirectRow row : snapshot) {
            latest.put(row.volume.toLowerCase(Locale.ROOT) + "|" + row.relativeFolder, row.directModified);
        }
        return Collections.unmodifiableMap(latest);
    }

    static void invalidate() {
        synchronized (MEMORY_LOCK) {
            cachedDbId = 0;
            cachedRev = -1L;
            cachedRows = null;
            pendingCovers.clear();
        }
    }

    // Let the first visible cover requests run before a large background write takes
    // the database connection. A later update or flush drains the snapshot first.
    private static FutureTask<Void> deferredSnapshot;
    private static synchronized Future<?> enqueueWrite(Runnable write, boolean defer) {
        if (deferredSnapshot != null) {
            // FutureTask runs at most once, even if its timer has already fired.
            if (!deferredSnapshot.isDone()) CACHE_WRITER.execute(deferredSnapshot);
            deferredSnapshot = null;
        }
        if (!defer) return CACHE_WRITER.submit(write);
        deferredSnapshot = new FutureTask<>(write, null);
        CACHE_WRITER.schedule(deferredSnapshot, 64, TimeUnit.MILLISECONDS);
        return deferredSnapshot;
    }

    static void flushPendingCacheWrites() {
        try {
            Future<?> barrier = enqueueWrite(() -> {}, false);
            barrier.get();
        } catch (Exception ignored) {
        }
        invalidate();
    }

    static void onManualCoverChanged(AppDatabase db, String folderPath, String newCoverUri) {
        onManualCoverChanged(db, folderPath, 0L, newCoverUri);
    }

    static void onManualCoverChanged(AppDatabase db, String folderPath, long coverMediaId, String newCoverUri) {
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
                wdb.execSQL("UPDATE folder_stats_cache SET cover_media_id=0,cover_uri=NULL,sort_key='' WHERE folder_path=?",
                        new Object[]{folderPath});
            } else {
                wdb.execSQL("UPDATE folder_stats_cache SET cover_media_id=?,cover_uri=?,sort_key=? WHERE folder_path=?",
                        new Object[]{coverMediaId, newCoverUri, MANUAL_SORT_KEY, folderPath});
            }
        } catch (Exception ignored) {
        }
    }

    static TreeResult readTree(Context context, AppDatabase db, boolean imagesOnly, boolean inheritPureParentCovers) {
        SQLiteDatabase sql = db.getReadableDatabase();
        CategoryOrder.prepareNames(CACHE_WRITER);
        long currentRev = CatalogRevision.folders(sql);
        String sortKey = STICKY_SORT_KEY;

        if (imagesOnly) {
            List<DirectRow> rows = queryDirectRowsFromMedia(sql, true, "", null);
            Map<String, Models.FolderNode> nodes = new LinkedHashMap<>(rows.size() * 2 + 8);
            List<Models.FolderNode> roots = buildTreeFromRows(rows, nodes, null);
            CategoryCovers.applyFolders(db, nodes);
            CategoryOrder.folders(context, roots);
            if (inheritPureParentCovers) inheritPureParentCovers(roots);
            return new TreeResult(roots, nodes, currentRev, sortKey, false);
        }

        int dbId = System.identityHashCode(db);
        List<DirectRow> rows = null;
        Map<String, CachedCover> coverOverlay;
        boolean cacheHit = false;

        synchronized (MEMORY_LOCK) {
            if (cachedDbId == dbId && currentRev >= 0 && cachedRev == currentRev && cachedRows != null) {
                rows = cachedRows;
                cacheHit = true;
            }
            coverOverlay = pendingOverlay(dbId, currentRev);
        }

        if (!cacheHit && currentRev >= 0 && readCacheRev(sql) == currentRev) {
            rows = queryDirectRowsFromCache(sql, currentRev, null);
            // Binary search below uses UTF-16 order, which can differ from SQLite for supplementary characters.
            rows.sort(Comparator.comparing(r -> r.folderPath));
            cacheHit = true;
            synchronized (MEMORY_LOCK) {
                if (cachedDbId != dbId) pendingCovers.clear();
                cachedDbId = dbId;
                cachedRev = currentRev;
                cachedRows = rows;
                coverOverlay = pendingOverlay(dbId, currentRev);
            }
        }

        if (!cacheHit) {
            Map<String, ValidCover> survivingSticky = readSurvivingStickyCovers(sql);
            rows = queryDirectRowsFromMedia(sql, false, "", null);
            Map<String, ValidCover> manualCovers = readManualCoversMap(sql);
            if (!manualCovers.isEmpty() || !survivingSticky.isEmpty()) {
                // These rows have not been published yet. Only replace changed covers.
                for (int i = 0, n = rows.size(); i < n; i++) {
                    DirectRow r = rows.get(i);
                    ValidCover manual = manualCovers.get(r.folderPath);
                    ValidCover desired = manual != null ? manual : survivingSticky.get(r.folderPath);
                    if (desired == null) continue;
                    String sort = manual == null ? STICKY_SORT_KEY : MANUAL_SORT_KEY;
                    if (desired.mediaId == r.coverMediaId && desired.uri.equals(r.coverUri) && sort.equals(r.sortKey)) continue;
                    rows.set(i, new DirectRow(r.folderPath, r.volume, r.relativeFolder,
                            r.directCount, r.directModified, desired.mediaId, desired.uri, sort));
                }
            }
            rows.sort(Comparator.comparing(r -> r.folderPath));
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
        List<Models.FolderNode> roots = buildTreeFromRows(rows, nodes, coverOverlay);
        CategoryOrder.folders(context, roots);
        if (inheritPureParentCovers) inheritPureParentCovers(roots);
        if (!cacheHit && currentRev >= 0) {
            final List<DirectRow> toPersist = rows;
            final long revToPersist = currentRev;
            enqueueWrite(() -> persistFullSnapshot(db, toPersist, revToPersist), toPersist.size() >= 512);
        }
        return new TreeResult(roots, nodes, currentRev, sortKey, cacheHit);
    }

    // Called with MEMORY_LOCK held. A write queued before a move or hide must not restore an old URI.
    private static Map<String, CachedCover> pendingOverlay(int dbId, long revision) {
        if (cachedDbId != dbId || pendingCovers.isEmpty()) return null;
        Map<String, CachedCover> overlay = new HashMap<>();
        for (Map.Entry<String, CachedCover> entry : pendingCovers.entrySet()) {
            if (entry.getValue().libraryRev == revision) overlay.put(entry.getKey(), entry.getValue());
        }
        return overlay;
    }

    private static int lowerBound(List<DirectRow> rows, String key) {
        int lo = 0, hi = rows.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (rows.get(mid).folderPath.compareTo(key) < 0) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    static List<Models.FolderNode> readChildFolderDefinitions(Context context, AppDatabase db, String folderPath) {
        if (folderPath == null || folderPath.isEmpty()) {
            return readTree(context, db, false, true).roots;
        }
        int separator = folderPath.indexOf('|');
        if (separator < 1) return new ArrayList<>();

        SQLiteDatabase sql = db.getReadableDatabase();
        long currentRev = CatalogRevision.folders(sql);
        int dbId = System.identityHashCode(db);

        List<DirectRow> memRows = null;
        Map<String, CachedCover> coverOverlay;
        synchronized (MEMORY_LOCK) {
            if (cachedDbId == dbId && currentRev >= 0 && cachedRev == currentRev) memRows = cachedRows;
            coverOverlay = pendingOverlay(dbId, currentRev);
        }

        String volume = folderPath.substring(0, separator);
        String path = folderPath.substring(separator + 1);
        // '/' is followed by '0' and '|' by '}' in both binary orders. Exclude similarly named siblings.
        String lower = path.isEmpty() ? folderPath : folderPath + "/";
        String upper = path.isEmpty() ? volume + "}" : folderPath + "0";
        List<DirectRow> sliced = null;
        if (memRows != null) {
            sliced = memRows.subList(lowerBound(memRows, lower), lowerBound(memRows, upper));
        } else if (currentRev >= 0 && readCacheRev(sql) == currentRev) {
            sliced = queryDirectRowsFromCache(sql, currentRev, new String[]{lower, upper});
        }
        if (sliced != null) {
            if (sliced.isEmpty()) return new ArrayList<>();
            Map<String, Models.FolderNode> nodes = new LinkedHashMap<>(sliced.size() * 2 + 8);
            List<Models.FolderNode> roots = buildTreeFromRows(sliced, nodes, coverOverlay);
            CategoryOrder.folders(context, roots);
            inheritPureParentCovers(roots);
            Models.FolderNode target = nodes.get(folderPath);
            return target != null ? target.children : new ArrayList<>();
        }

        // Cold cache: slice only the requested folder prefix using idx_media_live_folder_stats,
        // applying manual > surviving sticky > MAX(id) and pure-parent inheritance.
        String scope = " AND volume=? COLLATE NOCASE AND volume=? COLLATE BINARY";
        String[] args = {volume, volume};
        if (!path.isEmpty()) {
            scope += " AND folder_key>=? AND folder_key<?";
            args = new String[]{volume, volume, path + "/", path + "0"};
        }

        List<DirectRow> scopedRows = queryDirectRowsFromMedia(sql, false, scope, args);
        if (scopedRows.isEmpty()) return new ArrayList<>();
        Map<String, ValidCover> sticky = readSurvivingStickyCoversScoped(sql, scopedRows);
        if (!sticky.isEmpty()) {
            List<DirectRow> merged = new ArrayList<>(scopedRows.size());
            for (int i = 0, n = scopedRows.size(); i < n; i++) {
                DirectRow r = scopedRows.get(i);
                ValidCover s = sticky.get(r.folderPath);
                if (s != null) {
                    merged.add(new DirectRow(r.folderPath, r.volume, r.relativeFolder,
                            r.directCount, r.directModified, s.mediaId, s.uri, STICKY_SORT_KEY));
                } else {
                    merged.add(r);
                }
            }
            scopedRows = merged;
        }
        Map<String, Models.FolderNode> nodes = new LinkedHashMap<>(scopedRows.size() * 2 + 8);
        List<Models.FolderNode> roots = buildTreeFromRows(scopedRows, nodes, null);
        CategoryCovers.applyFolders(db, nodes);
        CategoryOrder.folders(context, roots);
        inheritPureParentCovers(roots);
        Models.FolderNode target = nodes.get(folderPath);
        return target != null ? target.children : new ArrayList<>();
    }

    static void recordResolvedCovers(AppDatabase db, Map<String, String> coversByPath, String sortKey, long expectedRev) {
        recordResolvedCovers(db, coversByPath, null, sortKey, expectedRev);
    }

    static void recordResolvedCovers(AppDatabase db, Map<String, String> coversByPath,
                                     Map<String, Long> coverIdsByPath, String sortKey, long expectedRev) {
        if (db == null || coversByPath == null || coversByPath.isEmpty() || expectedRev < 0) return;
        String effectiveSort = STICKY_SORT_KEY;
        int dbId = System.identityHashCode(db);
        Map<String, String> snapshot = new HashMap<>(coversByPath);
        Map<String, Long> idSnapshot = coverIdsByPath != null ? new HashMap<>(coverIdsByPath) : Collections.emptyMap();

        synchronized (MEMORY_LOCK) {
            if (cachedDbId != dbId) {
                pendingCovers.clear();
                cachedRows = null;
                cachedRev = -1L;
                cachedDbId = dbId;
            }
            for (Map.Entry<String, String> entry : snapshot.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    Long cidObj = idSnapshot.get(entry.getKey());
                    long cid = cidObj != null ? cidObj : 0L;
                    pendingCovers.put(entry.getKey(), new CachedCover(cid, entry.getValue(), expectedRev, effectiveSort));
                }
            }
            if (cachedRev == expectedRev && cachedRows != null) {
                List<DirectRow> updated = null;
                for (Map.Entry<String, String> entry : snapshot.entrySet()) {
                    String key = entry.getKey(), resolved = entry.getValue();
                    if (key == null || resolved == null) continue;
                    int index = lowerBound(cachedRows, key);
                    if (index == cachedRows.size()) continue;
                    DirectRow r = cachedRows.get(index);
                    if (!key.equals(r.folderPath)) continue;
                    Long id = idSnapshot.get(key);
                    long cid = id != null ? id : r.coverMediaId;
                    if (resolved.equals(r.coverUri) && cid == r.coverMediaId && effectiveSort.equals(r.sortKey)) continue;
                    if (updated == null) updated = new ArrayList<>(cachedRows);
                    updated.set(index, new DirectRow(r.folderPath, r.volume, r.relativeFolder,
                            r.directCount, r.directModified, cid, resolved, effectiveSort));
                }
                if (updated != null) cachedRows = updated;
            }
        }

        enqueueWrite(() -> {
            persistCoverUpdates(db, snapshot, idSnapshot, effectiveSort, expectedRev);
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
        }, false);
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
            Map<String, CachedCover> coverOverlay) {
        List<Models.FolderNode> roots = new ArrayList<>(4);
        // Consecutive rows generally share several directories. Keep the previous path
        // by depth so only the changed suffix needs strings, map probes and node creation.
        Models.FolderNode[] ancestors = new Models.FolderNode[8];
        int shared = 0;
        String lastVolume = null;
        Models.FolderNode root = null;
        for (int i = 0, n = rows.size(); i < n; i++) {
            DirectRow row = rows.get(i);
            String volume = row.volume;
            int count = row.directCount;
            long modified = row.directModified;

            if (root == null || !volume.equals(lastVolume)) {
                lastVolume = volume;
                shared = 0;
                String rootKey = volume + "|";
                root = nodes.get(rootKey);
                if (root == null) {
                    root = new Models.FolderNode();
                    root.path = rootKey;
                    root.name = "primary".equalsIgnoreCase(volume) ? "内部存储" : "存储卡 " + volume;
                    nodes.put(rootKey, root);
                    roots.add(root);
                }
            }
            Models.FolderNode parent = root;
            if (modified > root.modified) root.modified = modified;
            root.totalCount += count;

            String path = row.folderPath;
            int depth = 0;
            for (int start = root.path.length(), len = path.length(); start < len; ) {
                int slash = path.indexOf('/', start);
                int end = slash < 0 ? len : slash;
                if (end > start) {
                    Models.FolderNode node = depth < shared ? ancestors[depth] : null;
                    if (node == null || node.name.length() != end - start || !path.startsWith(node.name, start)) {
                        String name = path.substring(start, end);
                        String key = end == len && parent.path.length() + (parent == root ? 0 : 1) == start
                                ? path : parent == root ? parent.path + name : parent.path + "/" + name;
                        node = nodes.get(key);
                        if (node == null) {
                            node = new Models.FolderNode();
                            node.path = key;
                            node.name = name;
                            nodes.put(key, node);
                            parent.children.add(node);
                        }
                        if (depth == ancestors.length) ancestors = Arrays.copyOf(ancestors, depth * 2);
                        ancestors[depth] = node;
                        shared = depth + 1;
                    }
                    depth++;
                    if (modified > node.modified) node.modified = modified;
                    node.totalCount += count;
                    parent = node;
                }
                start = end + 1;
            }
            shared = depth;

            parent.directCount += count;
            if (modified > parent.directModified) parent.directModified = modified;

            String cover = (row.coverUri != null && !row.coverUri.isEmpty()) ? row.coverUri : null;
            if (coverOverlay != null) {
                CachedCover pending = coverOverlay.get(parent.path);
                if (pending != null && pending.coverUri != null && !pending.coverUri.isEmpty()) {
                    cover = pending.coverUri;
                }
            }
            if (cover != null) parent.coverUri = cover;
        }
        return roots;
    }

    private static long readCacheRev(SQLiteDatabase sql) {
        try (Cursor c = sql.rawQuery("SELECT value FROM library_settings WHERE [key]=?", new String[]{SETTING_REV})) {
            if (c.moveToFirst()) {
                String v = c.getString(0);
                if (v != null) return Long.parseLong(v);
            }
        } catch (Exception ignored) {
        }
        return -1L;
    }

    private static List<DirectRow> queryDirectRowsFromCache(SQLiteDatabase sql, long currentRev, String[] range) {
        // The full cache is sorted once in Java for UTF-16 binary search.
        String scope = range == null ? "" : " WHERE folder_path>=? AND folder_path<? ORDER BY folder_path";
        String[] args = range == null ? new String[]{Long.toString(currentRev)}
                : new String[]{Long.toString(currentRev),range[0],range[1]};
        try (Cursor raw = sql.rawQuery(
                "SELECT folder_path,direct_count,direct_modified,cover_media_id,"
                        + "CASE WHEN library_rev=? THEN cover_uri END,sort_key"
                        + " FROM folder_stats_cache" + scope,args)) {
            CursorRows c = new CursorRows(raw);
            List<DirectRow> rows = new ArrayList<>(c.count);
            String volume = null;
            while (c.moveToNext()) {
                String folderPath = c.getString(0);
                int split = folderPath.indexOf('|');
                if (split < 0) continue;
                if (volume == null || split != volume.length() || !folderPath.startsWith(volume))
                    volume = folderPath.substring(0,split);
                String cover = c.getString(4);
                boolean valid = cover != null && !cover.isEmpty();
                rows.add(new DirectRow(folderPath,volume,folderPath.substring(split + 1),c.getInt(1),c.getLong(2),
                        valid ? c.getLong(3) : 0L,valid ? cover : null,valid ? c.getString(5) : ""));
            }
            return rows;
        }
    }

    static boolean matchesFolderRow(String key, String volume, String folderKey, String relativePath) {
        int split = key.indexOf('|');
        if (split < 0) return false;
        String path = key.substring(split + 1);
        return key.substring(0, split).equalsIgnoreCase(volume)
                && (path.isEmpty()
                ? (relativePath == null || relativePath.isEmpty())
                : (path.equals(folderKey) && relativePath != null && !relativePath.isEmpty()));
    }

    private static Map<String, ValidCover> readSurvivingStickyCovers(SQLiteDatabase sql) {
        Map<String, ValidCover> sticky = new HashMap<>();
        String q = "SELECT c.folder_path,m.id,m.uri,m.volume,m.folder_key,m.relative_path"
                + " FROM folder_stats_cache c CROSS JOIN media m ON m.id=c.cover_media_id"
                + " WHERE c.cover_media_id>0 AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0" + HiddenSql.notPending("m");
        try (Cursor c = sql.rawQuery(q, null)) {
            while (c.moveToNext()) {
                String key = c.getString(0);
                String uri = c.getString(2);
                if (uri == null || uri.isEmpty()) continue;
                if (matchesFolderRow(key, c.getString(3), c.getString(4), c.isNull(5) ? null : c.getString(5))) {
                    sticky.put(key, new ValidCover(c.getLong(1), uri));
                }
            }
        } catch (Exception ignored) {
        }
        return sticky;
    }

    private static Map<String, ValidCover> readSurvivingStickyCoversScoped(SQLiteDatabase sql, List<DirectRow> scopedRows) {
        if (scopedRows == null || scopedRows.isEmpty()) return Collections.emptyMap();
        List<String> keys = new ArrayList<>(scopedRows.size());
        for (int i = 0, n = scopedRows.size(); i < n; i++) {
            keys.add(scopedRows.get(i).folderPath);
        }
        return readSurvivingStickyCoversForKeys(sql, keys);
    }

    static Map<String, ValidCover> readSurvivingStickyCoversForKeys(SQLiteDatabase sql, Collection<String> folderKeys) {
        Map<String, ValidCover> sticky = new HashMap<>();
        if (folderKeys == null || folderKeys.isEmpty()) return sticky;
        List<String> keys = new ArrayList<>(folderKeys);
        for (int start = 0; start < keys.size(); start += 200) {
            List<String> chunk = keys.subList(start, Math.min(start + 200, keys.size()));
            String q = "SELECT c.folder_path,m.id,m.uri,m.volume,m.folder_key,m.relative_path"
                    + " FROM folder_stats_cache c CROSS JOIN media m ON m.id=c.cover_media_id"
                    + " WHERE c.folder_path IN (" + BulkMetadataEdit.marks(chunk.size()) + ")"
                    + " AND c.cover_media_id>0 AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0" + HiddenSql.notPending("m");
            try (Cursor c = sql.rawQuery(q, chunk.toArray(new String[0]))) {
                while (c.moveToNext()) {
                    String key = c.getString(0);
                    String uri = c.getString(2);
                    if (uri == null || uri.isEmpty()) continue;
                    if (matchesFolderRow(key, c.getString(3), c.getString(4), c.isNull(5) ? null : c.getString(5))) {
                        sticky.put(key, new ValidCover(c.getLong(1), uri));
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return sticky;
    }

    private static Map<String, ValidCover> readManualCoversMap(SQLiteDatabase sql) {
        Map<String, ValidCover> manual = new HashMap<>();
        String q = "SELECT c.folder,m.id,m.uri,m.volume,m.folder_key,m.relative_path"
                + " FROM folder_covers c CROSS JOIN media m ON m.id=c.media_id"
                + " WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0" + HiddenSql.notPending("m");
        try (Cursor c = sql.rawQuery(q, null)) {
            while (c.moveToNext()) {
                String key = c.getString(0);
                String uri = c.getString(2);
                if (uri == null || uri.isEmpty()) continue;
                if (matchesFolderRow(key, c.getString(3), c.getString(4), c.isNull(5) ? null : c.getString(5))) {
                    manual.put(key, new ValidCover(c.getLong(1), uri));
                }
            }
        } catch (Exception ignored) {
        }
        return manual;
    }

    // Keep the full-library pass on the covering index. Only look for an earlier visible
    // candidate when a folder's maximum id is hidden or pending. Counts and dates still include hidden rows.
    static String directStatsSql(String scope) {
        return "SELECT agg.volume,agg.folder_key,agg.cnt,agg.mod,COALESCE(latest.id,ml.id),COALESCE(latest.uri,ml.uri) FROM ("
                + "SELECT volume,folder_key,COUNT(*) AS cnt,MAX(date_modified) AS mod,MAX(id) AS latest_id"
                + " FROM media INDEXED BY idx_media_live_folder_stats"
                + " WHERE deleted=0 AND excluded=0 AND offline=0" + scope
                + " GROUP BY volume,folder_key"
                + ") agg LEFT JOIN media latest ON latest.id=agg.latest_id AND latest.hidden=0" + HiddenSql.pendingExclusion("latest")
                + " LEFT JOIN media ml ON ml.id=CASE WHEN latest.id IS NULL THEN ("
                + "SELECT m.id FROM media m INDEXED BY idx_media_live_folder"
                + " WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0" + HiddenSql.notPending("m")
                + " AND m.volume=agg.volume COLLATE NOCASE AND m.volume=agg.volume COLLATE BINARY"
                + " AND m.folder_key=agg.folder_key AND m.id<agg.latest_id ORDER BY m.id DESC LIMIT 1) END";
    }

    private static List<DirectRow> queryDirectRowsFromMedia(
            SQLiteDatabase sql, boolean imagesOnly, String scope, String[] args) {
        if (imagesOnly) {
            List<DirectRow> rows = new ArrayList<>();
            String query = "SELECT agg.volume,agg.folder,agg.cnt,agg.mod,agg.latest_id,ml.uri FROM ("
                    + "SELECT volume,CASE WHEN COALESCE(relative_path,'')='' THEN '' ELSE folder_key END AS folder,"
                    + "COUNT(*) AS cnt,MAX(date_modified) AS mod,MAX(CASE WHEN hidden=0"
                    + HiddenSql.pendingExclusion("media") + " THEN id END) AS latest_id"
                    + " FROM media WHERE deleted=0 AND excluded=0 AND offline=0 AND is_video=0"
                    + scope
                    + " GROUP BY volume,folder"
                    + ") agg LEFT JOIN media ml ON ml.id=agg.latest_id"
                    + " ORDER BY agg.volume,agg.folder";
            try (Cursor c = sql.rawQuery(query, args)) {
                while (c.moveToNext()) {
                    String volume = c.getString(0);
                    String folder = c.getString(1);
                    if (folder == null) folder = "未分类";
                    long latestId = c.getLong(4);
                    String latestUri = c.getString(5);
                    if (latestUri != null && latestUri.isEmpty()) latestUri = null;
                    rows.add(new DirectRow(volume + "|" + folder, volume, folder,
                            c.getInt(2), c.getLong(3),
                            latestUri != null ? latestId : 0L, latestUri,
                            latestUri != null ? STICKY_SORT_KEY : ""));
                }
            }
            return rows;
        }

        List<DirectRow> rows;
        Set<String> splitVolumes = new LinkedHashSet<>();
        try (Cursor raw = sql.rawQuery(directStatsSql(scope), args)) {
            CursorRows c = new CursorRows(raw);
            rows = new ArrayList<>(c.count);
            while (c.moveToNext()) {
                String volume = c.getString(0);
                String folderKey = c.getString(1);
                if (folderKey == null || folderKey.isEmpty() || "未分类".equals(folderKey)) {
                    splitVolumes.add(volume);
                    continue;
                }
                long latestId = c.getLong(4);
                String latestUri = c.getString(5);
                if (latestUri != null && latestUri.isEmpty()) latestUri = null;
                rows.add(new DirectRow(volume + "|" + folderKey, volume, folderKey,
                        c.getInt(2), c.getLong(3),
                        latestUri != null ? latestId : 0L, latestUri,
                        latestUri != null ? STICKY_SORT_KEY : ""));
            }
        }
        // The storage root and a real folder named 未分类 can share a key. Restrict
        // the relative_path lookup to these keys on matching volumes, not a second library scan.
        List<String> volumes = new ArrayList<>(splitVolumes);
        for (int start = 0; start < volumes.size(); start += 200) {
            List<String> chunk = volumes.subList(start, Math.min(start + 200, volumes.size()));
            String splitQuery = "WITH roots(v) AS (VALUES " + String.join(",", Collections.nCopies(chunk.size(), "(?)"))
                    + "), special(k) AS (VALUES(NULL),(''),('未分类'))"
                    + " SELECT agg.volume,agg.folder,agg.cnt,agg.mod,agg.latest_id,ml.uri FROM ("
                    + "SELECT volume,CASE WHEN COALESCE(relative_path,'')='' THEN '' ELSE COALESCE(folder_key,'未分类') END AS folder,"
                    + "COUNT(*) AS cnt,MAX(date_modified) AS mod,MAX(CASE WHEN hidden=0"
                    + HiddenSql.pendingExclusion("media") + " THEN id END) AS latest_id"
                    + " FROM roots CROSS JOIN special CROSS JOIN media INDEXED BY idx_media_live_folder_stats"
                    + " WHERE deleted=0 AND excluded=0 AND offline=0 AND volume=roots.v AND folder_key IS special.k"
                    + " GROUP BY volume,folder"
                    + ") agg LEFT JOIN media ml ON ml.id=agg.latest_id";
            try (Cursor c = sql.rawQuery(splitQuery, chunk.toArray(new String[0]))) {
                while (c.moveToNext()) {
                    String volume = c.getString(0);
                    String folder = c.getString(1);
                    if (folder == null) folder = "";
                    long latestId = c.getLong(4);
                    String latestUri = c.getString(5);
                    if (latestUri != null && latestUri.isEmpty()) latestUri = null;
                    rows.add(new DirectRow(volume + "|" + folder, volume, folder,
                            c.getInt(2), c.getLong(3),
                            latestUri != null ? latestId : 0L, latestUri,
                            latestUri != null ? STICKY_SORT_KEY : ""));
                }
            }
        }
        return rows;
    }

    private static void persistFullSnapshot(AppDatabase db, List<DirectRow> rows, long expectedRev) {
        synchronized (WRITE_LOCK) {
            try {
                SQLiteDatabase wdb = db.getWritableDatabase();
                if (CatalogRevision.folders(wdb) != expectedRev) return;
                wdb.beginTransactionNonExclusive();
                try {
                    if (CatalogRevision.folders(wdb) != expectedRev) return;
                    wdb.delete("folder_stats_cache", null, null);
                    // Keep the entire revision atomic, with at most 800 bindings per statement.
                    final int batchSize = 100;
                    String insert = null;
                    Object[] args = null;
                    for (int start = 0; start < rows.size(); start += batchSize) {
                        int count = Math.min(batchSize, rows.size() - start);
                        if (args == null || args.length != count * 8) {
                            insert = "INSERT OR REPLACE INTO folder_stats_cache"
                                    + "(folder_path,volume,direct_count,direct_modified,cover_media_id,cover_uri,library_rev,sort_key)"
                                    + " VALUES " + String.join(",", Collections.nCopies(count, "(?,?,?,?,?,?,?,?)"));
                            args = new Object[count * 8];
                        }
                        int at = 0;
                        for (int i = 0; i < count; i++) {
                            DirectRow r = rows.get(start + i);
                            args[at++] = r.folderPath;
                            args[at++] = r.volume;
                            args[at++] = r.directCount;
                            args[at++] = r.directModified;
                            args[at++] = r.coverMediaId;
                            args[at++] = r.coverUri;
                            args[at++] = expectedRev;
                            args[at++] = r.sortKey;
                        }
                        wdb.execSQL(insert, args);
                    }
                    wdb.execSQL("INSERT OR REPLACE INTO library_settings([key],value) VALUES(?,?)",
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
                                            Map<String, Long> coverIdsByPath, String sortKey, long expectedRev) {
        synchronized (WRITE_LOCK) {
            try {
                SQLiteDatabase wdb = db.getWritableDatabase();
                if (CatalogRevision.folders(wdb) != expectedRev) return;
                wdb.beginTransactionNonExclusive();
                try {
                    if (CatalogRevision.folders(wdb) != expectedRev) return;
                    for (Map.Entry<String, String> entry : coversByPath.entrySet()) {
                        if (entry.getKey() == null || entry.getValue() == null) continue;
                        Long cidObj = coverIdsByPath != null ? coverIdsByPath.get(entry.getKey()) : null;
                        long cid = cidObj != null ? cidObj : 0L;
                        wdb.execSQL("UPDATE folder_stats_cache SET cover_media_id=?,cover_uri=?,sort_key=?"
                                + " WHERE folder_path=? AND library_rev=?",
                                new Object[]{cid, entry.getValue(), sortKey, entry.getKey(), expectedRev});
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
