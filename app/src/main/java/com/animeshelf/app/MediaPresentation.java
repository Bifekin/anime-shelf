package com.animeshelf.app;

import android.content.Context;
import android.content.SharedPreferences;
import com.animeshelf.app.grid.MediaRecyclerView;

/** Display-only settings. Read legacy backups lazily, without changing unrelated preferences. */
public record MediaPresentation(String layout, int columns, boolean automatic,
                                boolean fit, int gapDp, boolean filenames) {
    static final String FIXED = "mediaColumnsFixed";
    static final String GAP = "mediaGapDp";
    static final String GALLERY_HEIGHT = "mediaGalleryHeightDp";
    private static final String MASONRY_COLUMNS = "mediaMasonryColumns";
    private static final String PREVIOUS_LAYOUT = "mediaLayoutBeforeMasonry";
    private static final String LIST_DATE = "mediaListDate";
    private static final String LIST_DATE_FIELD = "mediaListDateField";
    private static final String LIST_PATH = "mediaListPath";
    static final int DEFAULT_GALLERY_HEIGHT_DP = 148;
    private static final int[] GALLERY_HEIGHTS = {100, DEFAULT_GALLERY_HEIGHT_DP, 208, 280};
    static final MediaPresentation DEFAULT = new MediaPresentation(
            MediaRecyclerView.LAYOUT_GRID, 3, true, false, 2, false);

    public static MediaPresentation read(Context context) {
        SharedPreferences p = context.getSharedPreferences("display", 0);
        String mode;
        try { mode = p.getString("layoutMode", DEFAULT.layout); }
        catch (ClassCastException badValue) { mode = DEFAULT.layout; }
        int gap = number(p, GAP, MediaRecyclerView.LAYOUT_BORDERLESS.equals(mode) ? 0 : 2);
        if (gap != 0 && gap != 2 && gap != 4) gap = 2;
        String layout = MediaRecyclerView.LAYOUT_WATERFALL.equals(mode)
                || MediaRecyclerView.LAYOUT_MASONRY.equals(mode)
                || MediaRecyclerView.LAYOUT_JUSTIFIED.equals(mode)
                || MediaRecyclerView.LAYOUT_INFO.equals(mode) ? mode : DEFAULT.layout;
        int count = number(p, "columns", 3);
        boolean fixed = flag(p, FIXED, count == 1);
        if (count < 1 || count > (fixed && p.contains(FIXED) ? 12 : 6)) {
            count = 3;
            fixed = false;
        }
        return new MediaPresentation(layout, count, !fixed && count != 1,
                flag(p, "fit", false), gap, flag(p, "showFilenames", false));
    }

    public static boolean listDate(Context context) {
        return flag(context.getSharedPreferences("display", 0), LIST_DATE, false);
    }

    public static int listDateField(Context context) {
        var prefs = context.getSharedPreferences("display", 0);
        if (!flag(prefs, LIST_DATE, false)) return 0;
        int field = number(prefs, LIST_DATE_FIELD, MediaOverlay.DATE);
        return field == MediaOverlay.COLLECTED || field == MediaOverlay.TAKEN ? field : MediaOverlay.DATE;
    }

    public static boolean listPath(Context context) {
        return flag(context.getSharedPreferences("display", 0), LIST_PATH, false);
    }

    static void saveListDetails(Context context, boolean date, boolean path) {
        saveListDetails(context, date ? MediaOverlay.DATE : 0, path);
    }

    static void saveListDetails(Context context, int dateField, boolean path) {
        context.getSharedPreferences("display", 0).edit()
                .putBoolean(LIST_DATE, dateField != 0).putInt(LIST_DATE_FIELD, dateField)
                .putBoolean(LIST_PATH, path).apply();
    }

    private static int number(SharedPreferences p, String key, int fallback) {
        try { return p.getInt(key, fallback); }
        catch (ClassCastException badValue) { return fallback; }
    }

    static boolean flag(SharedPreferences p, String key, boolean fallback) {
        try { return p.getBoolean(key, fallback); }
        catch (ClassCastException badValue) { return fallback; }
    }

    private static int widthDp(Context context, int availableWidthPx) {
        var r = context.getResources();
        return availableWidthPx > 0 ? Math.round(availableWidthPx / r.getDisplayMetrics().density)
                : r.getConfiguration().screenWidthDp;
    }

    public static int maxColumns(Context context, int availableWidthPx) {
        int width = widthDp(context, availableWidthPx);
        if (width <= 0) return 6;
        int cap = width >= 1200 ? 12 : width >= 840 ? 10 : width >= 600 ? 8 : 6;
        return Math.max(1, Math.min(cap, (width - 4) / 44));
    }

    public int resolvedColumns(Context context, int availableWidthPx) {
        int count = columns;
        if (automatic) {
            // Older preferences store a phone baseline, not the number shown on a tablet.
            int width = widthDp(context, availableWidthPx);
            if (width >= 840) count = Math.min(6, Math.max(columns + 2, 5));
            else if (width >= 600) count = Math.max(columns, 4);
        }
        return Math.min(count, maxColumns(context, availableWidthPx));
    }

    /** Zero is automatic. Keep a tablet's fixed choice even when its window is temporarily narrow. */
    static int masonrySelection(Context context) {
        int fixed = number(context.getSharedPreferences("display", 0), MASONRY_COLUMNS, 0);
        return fixed >= 1 && fixed <= 12 ? fixed : 0;
    }

    public static int masonryColumns(Context context, int availableWidthPx) {
        int count = masonrySelection(context);
        if (count == 0) {
            int width = widthDp(context, availableWidthPx);
            count = width >= 1200 ? 5 : width >= 840 ? 4 : width >= 600 ? 3 : 2;
        }
        return Math.min(count, maxColumns(context, availableWidthPx));
    }

    public static void saveMasonryColumns(Context context, int fixed) {
        var edit = context.getSharedPreferences("display", 0).edit();
        if (fixed <= 0) edit.remove(MASONRY_COLUMNS);
        else edit.putInt(MASONRY_COLUMNS, Math.min(12, fixed));
        edit.apply();
    }

    public static String fallbackLayout(Context context) {
        String previous;
        try { previous = context.getSharedPreferences("display", 0).getString(PREVIOUS_LAYOUT, null); }
        catch (ClassCastException badValue) { previous = null; }
        return MediaRecyclerView.LAYOUT_GRID.equals(previous)
                || MediaRecyclerView.LAYOUT_JUSTIFIED.equals(previous)
                || MediaRecyclerView.LAYOUT_INFO.equals(previous) ? previous : MediaRecyclerView.LAYOUT_WATERFALL;
    }

    public static MediaPresentation forHost(Context context, boolean supportsMasonry) {
        var selected = read(context);
        if (supportsMasonry || !MediaRecyclerView.LAYOUT_MASONRY.equals(selected.layout)) return selected;
        return new MediaPresentation(fallbackLayout(context), selected.columns, selected.automatic,
                selected.fit, selected.gapDp, selected.filenames);
    }

    /** Small dedicated grids do not inherit single-column or extra-wide browsing modes. */
    public static int compactColumns(Context context) {
        return Math.min(6, Math.max(2, read(context).columns));
    }

    /** Gallery density is independent of the user's fixed or automatic grid column setting. */
    public static int galleryHeightDp(Context context) {
        int value = number(context.getSharedPreferences("display", 0), GALLERY_HEIGHT, DEFAULT_GALLERY_HEIGHT_DP);
        return GALLERY_HEIGHTS[galleryHeightIndex(value)];
    }

    public static void saveGalleryHeight(Context context, int dp) {
        context.getSharedPreferences("display", 0).edit()
                .putInt(GALLERY_HEIGHT, GALLERY_HEIGHTS[galleryHeightIndex(dp)]).apply();
    }

    static int galleryHeightIndex(int dp) {
        for (int i = 0; i < GALLERY_HEIGHTS.length; i++) if (dp == GALLERY_HEIGHTS[i]) return i;
        return 1;
    }

    static int galleryHeightAt(int index) {
        return GALLERY_HEIGHTS[Math.max(0, Math.min(index, GALLERY_HEIGHTS.length - 1))];
    }

    public static int stepGalleryHeight(int currentDp, int direction) {
        return galleryHeightAt(galleryHeightIndex(currentDp) + Integer.signum(direction));
    }

    public static void saveColumns(Context context, int fixed) {
        context.getSharedPreferences("display", 0).edit()
                .putInt("columns", Math.max(1, Math.min(12, fixed))).putBoolean(FIXED, true).apply();
    }

    void save(Context context) {
        save(context, true);
    }

    void save(Context context, boolean supportsMasonry) {
        String previous = read(context).layout;
        var edit = context.getSharedPreferences("display", 0).edit();
        if (!supportsMasonry && MediaRecyclerView.LAYOUT_MASONRY.equals(previous)) {
            // A specialist screen can change its own fallback without opting the main gallery out.
            edit.putString(PREVIOUS_LAYOUT, layout);
        } else {
            if (MediaRecyclerView.LAYOUT_MASONRY.equals(layout) && !layout.equals(previous))
                edit.putString(PREVIOUS_LAYOUT, previous);
            edit.putString("layoutMode", layout);
        }
        edit.putInt("columns", columns).putBoolean(FIXED, !automatic)
                .putBoolean("fit", fit).putInt(GAP, gapDp).putBoolean("showFilenames", filenames).apply();
    }
}
