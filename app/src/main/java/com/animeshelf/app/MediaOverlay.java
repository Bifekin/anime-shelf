package com.animeshelf.app;

import android.content.Context;
import android.content.SharedPreferences;

/** Only optional decorations belong here. Clean browsing masks the preferences without clearing them. */
public record MediaOverlay(int badges, int captions, boolean clean, boolean namePriority) {
    public static final int FAVORITE = 1, RATING = 2, TAGS = 4, MODEL = 8, METADATA = 16, STACK = 32, VIDEO = 64;
    public static final int ALL = FAVORITE | RATING | TAGS | MODEL | METADATA | STACK | VIDEO;
    public static final int NAME = 1, RESOLUTION = 2, SIZE = 4, DATE = 8;
    // DATE remains the original last-modified flag in saved display settings.
    public static final int COLLECTED = 16, TAKEN = 32;
    static final int DATES = DATE | COLLECTED | TAKEN;
    private static final int DETAILS = RESOLUTION | SIZE | DATES;

    static long timestamp(Models.MediaItem item, int field) {
        return switch (field & DATES) {
            case COLLECTED -> item.dateCollected;
            case DATE -> item.dateModified;
            case TAKEN -> item.dateTaken;
            default -> 0;
        };
    }
    private static final String BADGES_KEY = "mediaOptionalBadges";
    private static final String DETAILS_KEY = "mediaCaptionDetails";
    private static final String CLEAN_KEY = "mediaCleanBrowsing";
    private static final String PRIORITY_KEY = "mediaFilenamePriority";
    public static final MediaOverlay DEFAULT = new MediaOverlay(ALL, 0, false);

    public MediaOverlay(int badges, int captions, boolean clean) {
        this(badges, captions, clean, false);
    }

    public int visibleBadges() { return clean ? 0 : namePriority ? badges & ~RATING : badges; }
    public int visibleCaptions() { return clean ? 0 : namePriority ? NAME : captions; }

    public static MediaOverlay read(Context context) {
        return read(context.getSharedPreferences("display", Context.MODE_PRIVATE));
    }

    static MediaOverlay read(SharedPreferences prefs) {
        int badges = flags(prefs, BADGES_KEY, ALL, ALL);
        int details = flags(prefs, DETAILS_KEY, DETAILS, 0);
        if (Integer.bitCount(details & DATES) > 1) details &= ~(COLLECTED | TAKEN);
        if (MediaPresentation.flag(prefs, "showFilenames", false)) details |= NAME;
        boolean clean = MediaPresentation.flag(prefs, CLEAN_KEY, false);
        boolean priority = MediaPresentation.flag(prefs, PRIORITY_KEY, false);
        if (badges == ALL && details == 0 && !clean && !priority) return DEFAULT;
        return new MediaOverlay(badges, details, clean, priority);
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
                .putBoolean(CLEAN_KEY, clean).putBoolean(PRIORITY_KEY, namePriority).apply();
    }
}
