package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import android.text.TextUtils;

import com.animeshelf.app.hidden.HiddenPrefs;

import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.TimeZone;

/** Small process-local LRU for completed folded indexes. No views, cursors or media rows are retained. */
final class BrowseIndexCache {
    private static final int MAX_ENTRIES = 4;
    private static final int MAX_IMAGES = 200_000;
    private static final long MAX_BYTES = Math.min(12L << 20, Runtime.getRuntime().maxMemory() / 24);
    private static final Set<String> MODES = Set.of("filter", "folder", "album", "tag");
    private static final Set<String> FILTERS = Set.of("all", "favorites", "images", "untagged", "rated", "large");
    private static final Set<String> SORTS = Set.of("date", "oldest", "modified", "collected", "taken", "takenModified",
            "rating", "size", "name", "path", "manual");

    private record Entry(PagedGrid.ScrollIndex index, long images, long bytes, int dependencies) {}

    // Only the order/section index can be reused. Page hydration and selection checks
    // always see the current global revision and reload current media attributes.
    private static int dependencies(LibraryQuery spec) {
        int mask = 0;
        if ("rating".equals(spec.sort) || "rated".equals(spec.filter) || spec.ratingBucket >= 0)
            mask |= CatalogRevision.RATING;
        if ("favorites".equals(spec.filter)) mask |= CatalogRevision.FAVORITE;
        if ("tag".equals(spec.mode) || "untagged".equals(spec.filter)) mask |= CatalogRevision.TAGS;
        if ("album".equals(spec.mode)) mask |= CatalogRevision.MEMBERS;
        return mask;
    }

    private static final Object LOCK = new Object();
    private static final LinkedHashMap<String, Entry> CACHE = new LinkedHashMap<>(8, 0.75f, true);
    private static WeakReference<SQLiteDatabase> owner = new WeakReference<>(null);
    private static long handleGeneration;
    private static String activeRevision;
    private static String activeEnvironment;
    private static CatalogRevision.Browse previous;

    private BrowseIndexCache() {}

    // Capture before compiling the scope, then compare after hydrating the page. The visibility
    // counter detects even a show/hide cycle that happens entirely inside one background read.
    static String revision(AppDatabase db) {
        SQLiteDatabase sql = db.getReadableDatabase();
        CatalogRevision.Browse stamp = CatalogRevision.browse(sql);
        boolean inTransaction = sql.inTransaction();
        synchronized (LOCK) {
            if (owner.get() != sql) {
                owner = new WeakReference<>(sql);
                handleGeneration++;
            }
            String environment = environment();
            String token = environment + stamp.library() + "/" + stamp.stacks();
            if (!token.equals(activeRevision)) {
                if (previous == null || !environment.equals(activeEnvironment) || inTransaction
                        || stamp.stacks() != previous.stacks() || stamp.library() <= previous.library()
                        || previous.catalog().library() < 0 || stamp.catalog().library() < 0) {
                    CACHE.clear();
                } else {
                    CACHE.values().removeIf(entry -> previous.catalog().forMask(entry.dependencies)
                            != stamp.catalog().forMask(entry.dependencies));
                }
                previous = stamp;
                activeEnvironment = environment;
                activeRevision = token;
            }
            return token;
        }
    }

    private static String environment() {
        TimeZone zone = TimeZone.getDefault();
        return handleGeneration + "/" + HiddenPrefs.visibilityRevision() + "/"
                + zone.getID() + "/" + zone.getRawOffset() + "/";
    }

    // Restrict reuse to scopes fully invalidated by library_rev and stack_rev. In particular,
    // smart rules can depend on time, and tag group edits and search snapshots have separate lifetimes.
    private static boolean skip(LibraryQuery spec) {
        return spec.checkMediaGrants || !spec.foldStacks || !MODES.contains(spec.mode) || !FILTERS.contains(spec.filter)
                || !SORTS.contains(spec.sort) || !TextUtils.isEmpty(spec.text) || !TextUtils.isEmpty(spec.filename)
                || !TextUtils.isEmpty(spec.rule) || spec.onlyPendingSimilar || HiddenPrefs.showHiddenInApp();
    }

    private static boolean stale(SQLiteDatabase sql, String revision) {
        return owner.get() != sql || !revision.equals(activeRevision) || !revision.startsWith(environment());
    }

    static PagedGrid.ScrollIndex get(AppDatabase db, LibraryQuery spec, String revision) {
        if (revision == null || skip(spec)) return null;
        SQLiteDatabase sql = db.getReadableDatabase();
        if (sql.inTransaction()) return null;
        String key = spec.json();
        synchronized (LOCK) {
            if (stale(sql, revision)) return null;
            Entry hit = CACHE.get(key);
            if (hit == null) return null;
            PagedGrid.ScrollIndex view = hit.index.freshView();
            view.browseRevision = revision;
            return view;
        }
    }

    static void put(AppDatabase db, LibraryQuery spec, String revision, PagedGrid.ScrollIndex index) {
        if (revision == null || skip(spec) || index.isEmpty() || !revision.equals(index.browseRevision)
                || index.sectionCounts == null) return;
        SQLiteDatabase sql = db.getReadableDatabase();
        if (sql.inTransaction()) return;
        long images = (long) index.size + index.stackExtras;
        if (images > MAX_IMAGES) return;
        String key = spec.json();
        long bytes = estimateBytes(index, key);
        if (bytes > MAX_BYTES) return;
        synchronized (LOCK) {
            if (stale(sql, revision)) return;
            CACHE.put(key, new Entry(index.freshView(), images, bytes, dependencies(spec)));
            var oldest = CACHE.values().iterator();
            while (overBudget()) {
                oldest.next();
                oldest.remove();
            }
        }
    }

    private static boolean overBudget() {
        if (CACHE.size() > MAX_ENTRIES) return true;
        long images = 0, bytes = 0;
        for (Entry entry : CACHE.values()) {
            images += entry.images;
            bytes += entry.bytes;
        }
        return images > MAX_IMAGES || bytes > MAX_BYTES;
    }

    // Include the primitive position table, sparse anchor arrays, both boxed stack maps and
    // variable-length labels. A separate physical image cap also bounds densely folded queries.
    private static long estimateBytes(PagedGrid.ScrollIndex index, String key) {
        long bytes = 1024L + 2L * key.length() + 48L * index.ids.length + 384L * index.stacks.size()
                + 128L * index.anchorCount + 160L * index.sectionCounts.size();
        if(index.dateRuns!=null)bytes+=index.dateRuns.bytes();
        if (bytes > MAX_BYTES) return bytes;
        for (String label : index.sectionCounts.keySet()) bytes += 2L * label.length();
        if (index.lastText != null) bytes += 2L * index.lastText.length();
        if (index.anchorText != null)
            for (String text : index.anchorText) if (text != null) bytes += 2L * text.length();
        if (index.anchorSortText != null)
            for (String text : index.anchorSortText) if (text != null) bytes += 2L * text.length();
        return bytes;
    }
}
