package com.animeshelf.app;

import android.content.*;
import android.database.Cursor;
import java.text.CollationKey;
import java.text.Collator;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.*;

public final class CategoryOrder {
    private static final int MAX_KEY_CACHE = 8192;
    private static final ThreadLocal<Collator> CHINA_COLLATOR =
            ThreadLocal.withInitial(() -> Collator.getInstance(Locale.CHINA));
    private static final ConcurrentHashMap<String, CollationKey> CHINA_KEYS = new ConcurrentHashMap<>(512);

    private static final java.util.concurrent.atomic.AtomicBoolean NAMES_STARTED =
            new java.util.concurrent.atomic.AtomicBoolean();

    // The first non-ASCII comparison can initialize all locale data. Start this once,
    // in parallel with the initial folder query. Sorting never waits for a worker.
    static void prepareNames(Executor executor) {
        if (NAMES_STARTED.compareAndSet(false,true)) executor.execute(CHINA_COLLATOR::get);
    }

    private static CollationKey collationKey(String value) {
        String s = value == null ? "" : value;
        CollationKey key = CHINA_KEYS.get(s);
        if (key != null) return key;
        key = CHINA_COLLATOR.get().getCollationKey(s);
        if (CHINA_KEYS.size() >= MAX_KEY_CACHE) CHINA_KEYS.clear();
        CHINA_KEYS.put(s, key);
        return key;
    }

    private static int compareNames(String a, String b) {
        String sa = a == null ? "" : a;
        String sb = b == null ? "" : b;
        if (sa.equals(sb)) return 0;
        int fast = fastPrimaryCompare(sa, sb);
        if (fast != 0) return fast;
        return collationKey(sa).compareTo(collationKey(sb));
    }

    /**
     * Exact fast path for Locale.CHINA Collator when two strings share an identical prefix
     * and diverge at simple non-combining ASCII alphanumerics with distinct primary weights.
     * Returns 0 to defer to full CollationKey comparison whenever primary weights tie or
     * non-ASCII / punctuation / combining marks are encountered.
     */
    private static int fastPrimaryCompare(String a, String b) {
        int la = a.length();
        int lb = b.length();
        int min = Math.min(la, lb);
        int i = 0;
        while (i < min && a.charAt(i) == b.charAt(i)) i++;
        if (i >= min) return 0;
        char ca = a.charAt(i);
        char cb = b.charAt(i);
        if (ca > 127 || cb > 127) return 0;
        // Guard against Unicode combining marks following ASCII base characters.
        if (i + 1 < la && isCombining(a.charAt(i + 1))) return 0;
        if (i + 1 < lb && isCombining(b.charAt(i + 1))) return 0;
        int ra = asciiAlnumPrimary(ca);
        if (ra == 0) return 0;
        int rb = asciiAlnumPrimary(cb);
        if (rb == 0) return 0;
        return Integer.compare(ra, rb);
    }

    private static boolean isCombining(char c) {
        return c >= 0x0300 && c <= 0x036F;
    }

    private static int asciiAlnumPrimary(char c) {
        if (c >= '0' && c <= '9') return 1 + (c - '0');
        if (c >= 'a' && c <= 'z') return 11 + (c - 'a');
        if (c >= 'A' && c <= 'Z') return 11 + (c - 'A');
        return 0;
    }

    static <T> Comparator<T> comparator(Context a, String category, Function<T, String> name, ToIntFunction<T> count) {
        SharedPreferences p = a.getSharedPreferences("display", 0);
        boolean number = "count".equals(p.getString(category + "Sort", "name"));
        boolean asc = p.getBoolean(category + "Ascending", true);
        return (x, y) -> {
            int c = number ? Integer.compare(count.applyAsInt(x), count.applyAsInt(y)) : 0;
            if (c == 0) c = compareNames(name.apply(x), name.apply(y));
            return asc ? c : -c;
        };
    }

    static Comparator<Models.FolderNode> folderComparator(Context a, boolean nested) {
        Set<String> pins = pinnedFolderSet(AppDatabase.get(a));
        Comparator<Models.FolderNode> base = folderBaseComparator(a, nested);
        if (pins.isEmpty()) return base;
        return (x, y) -> {
            boolean px = pins.contains(x.path);
            boolean py = pins.contains(y.path);
            if (px != py) return px ? -1 : 1;
            return base.compare(x, y);
        };
    }

    private static Set<String> pinnedFolderSet(AppDatabase db) {
        Set<String> pins = null;
        try (Cursor q = db.getReadableDatabase().rawQuery("SELECT key FROM library_settings WHERE key LIKE 'folderPin:%'", null)) {
            while (q.moveToNext()) {
                if (pins == null) pins = new HashSet<>();
                pins.add(q.getString(0).substring(10));
            }
        }
        return pins == null ? Collections.emptySet() : pins;
    }

    private static Comparator<Models.FolderNode> pinnedFolders(AppDatabase db) {
        Set<String> pins = pinnedFolderSet(db);
        if (pins.isEmpty()) return (x, y) -> 0;
        return (x, y) -> {
            boolean px = pins.contains(x.path);
            boolean py = pins.contains(y.path);
            return px == py ? 0 : (px ? -1 : 1);
        };
    }

    static Comparator<Models.FolderNode> folderBaseComparator(Context a, boolean nested) {
        SharedPreferences p = a.getSharedPreferences("display", 0);
        String sort = p.getString("folderSort", "name");
        boolean asc = p.getBoolean("folderAscending", true);
        if ("modified".equals(sort)) {
            return (x, y) -> {
                int c = Long.compare(x.directModified, y.directModified);
                if (c == 0) c = compareNames(x.name, y.name);
                return asc ? c : -c;
            };
        }
        boolean byCount = "count".equals(sort);
        return (x, y) -> {
            int c = byCount ? Integer.compare(nested ? x.totalCount : x.directCount, nested ? y.totalCount : y.directCount) : 0;
            if (c == 0) c = compareNames(x.name, y.name);
            return asc ? c : -c;
        };
    }

    public static void folders(Context a, List<Models.FolderNode> rows) {
        if (!rows.isEmpty()) sortFolderTree(rows, folderComparator(a, true));
    }

    private static void sortFolderTree(List<Models.FolderNode> rows, Comparator<Models.FolderNode> comparator) {
        if (rows.size() > 1) rows.sort(comparator);
        for (int i = 0, n = rows.size(); i < n; i++) {
            sortFolderTree(rows.get(i).children, comparator);
        }
    }

    public static void flatFolders(Context a, List<Models.FolderNode> rows) {
        if (rows.size() <= 1) return;
        SharedPreferences prefs = a.getSharedPreferences("display", 0);
        if (!"custom".equals(prefs.getString("folderSort", "name"))) {
            rows.sort(folderComparator(a, false));
            return;
        }
        AppDatabase db = AppDatabase.get(a);
        rows.sort(pinnedFolders(db).thenComparing(CategoryOrderEditor.ranked(db, CategoryOrderEditor.FOLDER_ORDER,
                        folder -> folder.path, prefs.getBoolean("folderAscending", true)))
                .thenComparing(Comparator.comparingLong((Models.FolderNode folder) -> folder.directModified).reversed())
                .thenComparing(folder -> folder.path));
    }

    static void storageRoots(Context context, AppDatabase db, List<Models.FolderNode> roots) {
        if (roots.size() < 2) return;
        LibraryQuery media = new LibraryQuery();
        DisplayOptions.apply(context, media);
        SmartRule.Sql filter = media.where(db);
        Set<String> remaining = new HashSet<>();
        for (Models.FolderNode root : roots) remaining.add(root.path);
        Map<String, Integer> rank = new HashMap<>();
        // Root media share a synthetic folder key with uncategorized media, so use the stored relative path.
        try (Cursor rows = db.getReadableDatabase().rawQuery(
                "SELECT m.volume FROM " + media.from() + " WHERE " + filter.where + " AND COALESCE(m.relative_path,'')='' ORDER BY " + media.order(),
                filter.args.toArray(new String[0]))) {
            while (!remaining.isEmpty() && rows.moveToNext()) {
                String root = rows.getString(0) + "|";
                if (remaining.remove(root)) rank.put(root, rank.size());
            }
        }
        roots.sort(pinnedFolders(db)
                .thenComparingInt(root -> rank.getOrDefault(root.path, Integer.MAX_VALUE))
                .thenComparing(root -> root.name, String.CASE_INSENSITIVE_ORDER));
    }

    public static void albums(Context a, List<Models.Album> rows) {
        if (rows.size() <= 1) return;
        Comparator<Models.Album> names = comparator(a, "album", x -> x.name, x -> x.count);
        SharedPreferences p = a.getSharedPreferences("display", 0);
        String sort = p.getString("albumSort", "name");
        boolean created = "created".equals(sort) || "modified".equals(sort);
        boolean counts = "count".equals(sort);
        boolean asc = p.getBoolean("albumAscending", true);
        rows.sort((x, y) -> {
            if (x.sortOrder < 0 || y.sortOrder < 0) {
                int order = Long.compare(x.sortOrder, y.sortOrder);
                if (order != 0) return order;
            }
            if (counts) {
                int availability = Boolean.compare(x.statsStale || x.statsProblem != null,
                        y.statsStale || y.statsProblem != null);
                if (availability != 0) return availability;
            }
            if (created) {
                int order = Long.compare(x.createdAt, y.createdAt);
                if (order != 0) return asc ? order : -order;
            }
            return names.compare(x, y);
        });
    }
}
