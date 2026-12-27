package com.animeshelf.app;

import android.content.Context;
import android.content.SharedPreferences;

/** Only optional decorations belong here. Clean browsing masks the preferences without clearing them. */
public record MediaOverlay(int badges, int captions, boolean clean) {
    public static final int FAVORITE = 1, RATING = 2, TAGS = 4, MODEL = 8, METADATA = 16, STACK = 32, VIDEO = 64;
    public static final int ALL = FAVORITE | RATING | TAGS | MODEL | METADATA | STACK | VIDEO;
    public static final int NAME = 1, RESOLUTION = 2, SIZE = 4, DATE = 8;
    private static final int DETAILS = RESOLUTION | SIZE | DATE;
    private static final String BADGES_KEY = "mediaOptionalBadges";
    private static final String DETAILS_KEY = "mediaCaptionDetails";
    private static final String CLEAN_KEY = "mediaCleanBrowsing";
    public static final MediaOverlay DEFAULT = new MediaOverlay(ALL, 0, false);

    public int visibleBadges() { return clean ? 0 : badges; }
    public int visibleCaptions() { return clean ? 0 : captions; }

    public static MediaOverlay read(Context context) {
        return read(context.getSharedPreferences("display", Context.MODE_PRIVATE));
    }

    static MediaOverlay read(SharedPreferences prefs) {
        int badges = flags(prefs, BADGES_KEY, ALL, ALL);
        int details = flags(prefs, DETAILS_KEY, DETAILS, 0);
        if (MediaPresentation.flag(prefs, "showFilenames", false)) details |= NAME;
        boolean clean = MediaPresentation.flag(prefs, CLEAN_KEY, false);
        if (badges == ALL && details == 0 && !clean) return DEFAULT;
        return new MediaOverlay(badges, details, clean);
    }

    private static int flags(SharedPreferences prefs, String key, int allowed, int fallback) {
        try {
            int value = prefs.getInt(key, fallback);
            return (value & ~allowed) == 0 ? value : fallback;
        } catch (ClassCastException malformed) {
            return fallback;
        }
    }

    public void save(Context context) {
        // Keep one filename key shared by old backups and the dedicated image search grid.
        context.getSharedPreferences("display", Context.MODE_PRIVATE).edit()
                .putBoolean("showFilenames", (captions & NAME) != 0)
                .putInt(BADGES_KEY, badges & ALL).putInt(DETAILS_KEY, captions & DETAILS)
                .putBoolean(CLEAN_KEY, clean).apply();
    }
}
