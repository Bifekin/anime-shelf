package com.animeshelf.app;

import android.content.Context;
import android.content.SharedPreferences;
import com.animeshelf.app.grid.MediaRecyclerView;

/** Display-only settings. Read legacy backups lazily, without changing unrelated preferences. */
public record MediaPresentation(String layout, int columns, boolean automatic,
                                boolean fit, int gapDp, boolean filenames) {
    static final String FIXED = "mediaColumnsFixed";
    static final String GAP = "mediaGapDp";
    static final MediaPresentation DEFAULT = new MediaPresentation(
            MediaRecyclerView.LAYOUT_GRID, 3, true, false, 2, false);

    public static MediaPresentation read(Context context) {
        SharedPreferences p = context.getSharedPreferences("display", 0);
        String mode;
        try { mode = p.getString("layoutMode", DEFAULT.layout); }
        catch (ClassCastException badValue) { mode = DEFAULT.layout; }
        int gap = number(p, GAP, MediaRecyclerView.LAYOUT_BORDERLESS.equals(mode) ? 0 : 2);
        if (gap != 0 && gap != 2 && gap != 4) gap = 2;
        String layout = MediaRecyclerView.LAYOUT_WATERFALL.equals(mode) ? mode : DEFAULT.layout;
        int count = number(p, "columns", 3);
        boolean fixed = flag(p, FIXED, count == 1);
        if (count < 1 || count > (fixed && p.contains(FIXED) ? 12 : 6)) {
            count = 3;
            fixed = false;
        }
        return new MediaPresentation(layout, count, !fixed && count != 1,
                flag(p, "fit", false), gap, flag(p, "showFilenames", false));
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

    /** Small dedicated grids do not inherit single-column or extra-wide browsing modes. */
    public static int compactColumns(Context context) {
        return Math.min(6, Math.max(2, read(context).columns));
    }

    public static void saveColumns(Context context, int fixed) {
        context.getSharedPreferences("display", 0).edit()
                .putInt("columns", Math.max(1, Math.min(12, fixed))).putBoolean(FIXED, true).apply();
    }

    void save(Context context) {
        context.getSharedPreferences("display", 0).edit()
                .putString("layoutMode", layout).putInt("columns", columns).putBoolean(FIXED, !automatic)
                .putBoolean("fit", fit).putInt(GAP, gapDp).putBoolean("showFilenames", filenames).apply();
    }
}
