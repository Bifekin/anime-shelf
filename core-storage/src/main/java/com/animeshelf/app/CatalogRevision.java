package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

/**
 * Each narrow change contributes exactly one tick to both the global counter and
 * its own disjoint counter, in the same transaction. All other changes, including
 * visibility and manual invalidations, remain in every projection.
 */
record CatalogRevision(long library, long ratings, long favorites, long tags, long members, long imports) {
    static final int RATING = 1, FAVORITE = 2, TAGS = 4, MEMBERS = 8;
    static final int ALL = RATING | FAVORITE | TAGS | MEMBERS;
    private static final String[] KEYS = {"library_rev", "rev_ratings", "rev_favorites",
            "rev_tags", "rev_members", "rev_annotations"};
    private static final String READ = "SELECT (SELECT value FROM library_settings WHERE key='"
            + String.join("'),(SELECT value FROM library_settings WHERE key='", KEYS) + "')";
    private static final String IMPORT = bump("rev_annotations");
    static final String TAG = bump("rev_tags");
    static final String MEMBER = bump("rev_members");
    static final String RATE = bump("rev_ratings");
    static final String STAR = bump("rev_favorites");

    static void install(SQLiteDatabase db) {
        for (int i = 1; i < KEYS.length; i++) {
            db.execSQL("INSERT OR IGNORE INTO library_settings(key,value) VALUES(?,'0')", new Object[]{KEYS[i]});
        }
        try (Cursor c = db.rawQuery("PRAGMA table_info(album_stats_cache)", null)) {
            while (c.moveToNext()) if ("dependencies".equals(c.getString(1))) return;
        }
        db.execSQL("ALTER TABLE album_stats_cache ADD COLUMN dependencies INTEGER NOT NULL DEFAULT " + ALL);
    }

    private static String bump(String key) {
        return "UPDATE library_settings SET value=CAST(value AS INTEGER)+1 WHERE key IN('library_rev','" + key + "');";
    }

    static void imported(SQLiteDatabase db) {
        db.execSQL(IMPORT);
    }

    static CatalogRevision read(SQLiteDatabase db) {
        try (Cursor c = db.rawQuery(READ, null)) {
            return c.moveToFirst() ? read(c) : invalid();
        }
    }

    private static CatalogRevision read(Cursor c) {
        for (int i = 0; i < KEYS.length; i++) if (c.isNull(i)) return invalid();
        return new CatalogRevision(c.getLong(0), c.getLong(1), c.getLong(2),
                c.getLong(3), c.getLong(4), c.getLong(5));
    }

    // The selection token and the dependency counters must come from the same snapshot.
    record Browse(long library, long stacks, CatalogRevision catalog) {}
    static Browse browse(SQLiteDatabase db) {
        try (Cursor c = db.rawQuery(READ + ",(SELECT value FROM library_settings WHERE key='stack_rev')", null)) {
            if (!c.moveToFirst()) throw new IllegalStateException("无法读取图库版本");
            return new Browse(c.getLong(0), c.getLong(KEYS.length), read(c));
        }
    }

    private static CatalogRevision invalid() {
        return new CatalogRevision(-1, 0, 0, 0, 0, 0);
    }

    long forMask(int mask) {
        long value = library;
        if ((mask & RATING) == 0) value -= ratings;
        if ((mask & FAVORITE) == 0) value -= favorites;
        if ((mask & TAGS) == 0) value -= tags;
        if ((mask & MEMBERS) == 0) value -= members;
        if ((mask & (RATING | FAVORITE | TAGS)) == 0) value -= imports;
        return value;
    }

    static long folders(SQLiteDatabase db) {
        return read(db).forMask(0);
    }
}
