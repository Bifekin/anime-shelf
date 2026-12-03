package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Lightweight resident in-memory prefix + substring index for tags and tag_aliases.
 * Holds only lowercased tag/alias strings and primitive tag IDs (< 2 MB for thousands of tags),
 * automatically synchronized via a trigger-maintained SQLite revision counter.
 */
final class TagSearchIndex {
    private static final String REV_KEY = "tag_index_rev";
    private static final long[] EMPTY_IDS = new long[0];

    private static final class Snapshot {
        final String dbPath;
        final long revision;
        final long[] tagIds;
        final String[] lowerTerms;

        Snapshot(String dbPath, long revision, long[] tagIds, String[] lowerTerms) {
            this.dbPath = dbPath;
            this.revision = revision;
            this.tagIds = tagIds;
            this.lowerTerms = lowerTerms;
        }
    }

    private static final Object LOCK = new Object();
    private static volatile Snapshot cached;

    private TagSearchIndex() {}

    static void installTriggers(SQLiteDatabase db) {
        db.execSQL("INSERT OR IGNORE INTO library_settings(key,value) VALUES('" + REV_KEY + "','0')");
        String guard = "COALESCE((SELECT value FROM library_settings WHERE key='sync_import'),'0')='0'";
        String bump = "INSERT OR IGNORE INTO library_settings(key,value) VALUES('" + REV_KEY + "','0');"
                + "UPDATE library_settings SET value=CAST(CAST(value AS INTEGER)+1 AS TEXT) WHERE key='" + REV_KEY + "';";
        for (String name : new String[]{
                "tag_idx_tags_ai", "tag_idx_tags_au", "tag_idx_tags_ad",
                "tag_idx_alias_ai", "tag_idx_alias_au", "tag_idx_alias_ad"}) {
            db.execSQL("DROP TRIGGER IF EXISTS " + name);
        }
        db.execSQL("CREATE TRIGGER tag_idx_tags_ai AFTER INSERT ON tags WHEN " + guard + " BEGIN " + bump + " END");
        db.execSQL("CREATE TRIGGER tag_idx_tags_au AFTER UPDATE OF name ON tags WHEN " + guard + " AND OLD.name<>NEW.name BEGIN " + bump + " END");
        db.execSQL("CREATE TRIGGER tag_idx_tags_ad AFTER DELETE ON tags WHEN " + guard + " BEGIN " + bump + " END");
        db.execSQL("CREATE TRIGGER tag_idx_alias_ai AFTER INSERT ON tag_aliases WHEN " + guard + " BEGIN " + bump + " END");
        db.execSQL("CREATE TRIGGER tag_idx_alias_au AFTER UPDATE ON tag_aliases WHEN " + guard + " BEGIN " + bump + " END");
        db.execSQL("CREATE TRIGGER tag_idx_alias_ad AFTER DELETE ON tag_aliases WHEN " + guard + " BEGIN " + bump + " END");
        invalidate();
    }

    public static void bumpRevision(SQLiteDatabase db) {
        if (db == null) return;
        db.execSQL("INSERT OR IGNORE INTO library_settings(key,value) VALUES('" + REV_KEY + "','0')");
        db.execSQL("UPDATE library_settings SET value=CAST(CAST(value AS INTEGER)+1 AS TEXT) WHERE key='" + REV_KEY + "'");
        invalidate();
    }

    static void invalidate() {
        cached = null;
    }

    static long[] matchingTagIds(SQLiteDatabase sql, String query) {
        if (sql == null || query == null) return EMPTY_IDS;
        String needle = query.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) return EMPTY_IDS;
        Snapshot snap = load(sql);
        if (snap.tagIds.length == 0) return EMPTY_IDS;
        long[] hits = new long[16];
        int count = 0;
        String[] terms = snap.lowerTerms;
        long[] ids = snap.tagIds;
        for (int i = 0; i < terms.length; i++) {
            if (terms[i].contains(needle)) {
                if (count == hits.length) hits = Arrays.copyOf(hits, hits.length * 2);
                hits[count++] = ids[i];
            }
        }
        if (count == 0) return EMPTY_IDS;
        if (count == 1) return new long[]{hits[0]};
        Arrays.sort(hits, 0, count);
        int unique = 1;
        for (int i = 1; i < count; i++) {
            if (hits[i] != hits[unique - 1]) hits[unique++] = hits[i];
        }
        return unique == hits.length ? hits : Arrays.copyOf(hits, unique);
    }

    static Set<Long> matchingTagIdSet(SQLiteDatabase sql, String query) {
        long[] ids = matchingTagIds(sql, query);
        if (ids.length == 0) return Collections.emptySet();
        Set<Long> set = new HashSet<>(ids.length * 2);
        for (long id : ids) set.add(id);
        return set;
    }

    private static Snapshot load(SQLiteDatabase sql) {
        String path = sql.getPath();
        long rev = readRevision(sql);
        Snapshot current = cached;
        if (rev >= 0 && current != null && current.revision == rev
                && (path == null ? current.dbPath == null : path.equals(current.dbPath))) {
            return current;
        }
        synchronized (LOCK) {
            rev = readRevision(sql);
            current = cached;
            if (rev >= 0 && current != null && current.revision == rev
                    && (path == null ? current.dbPath == null : path.equals(current.dbPath))) {
                return current;
            }
            long[] ids = new long[64];
            String[] terms = new String[64];
            int count = 0;
            try (Cursor c = sql.rawQuery(
                    "SELECT id,name FROM tags UNION ALL SELECT tag_id,alias FROM tag_aliases", null)) {
                while (c.moveToNext()) {
                    String raw = c.getString(1);
                    if (raw == null || raw.isEmpty()) continue;
                    if (count == ids.length) {
                        ids = Arrays.copyOf(ids, ids.length * 2);
                        terms = Arrays.copyOf(terms, terms.length * 2);
                    }
                    ids[count] = c.getLong(0);
                    terms[count] = raw.toLowerCase(Locale.ROOT);
                    count++;
                }
            }
            Snapshot fresh = new Snapshot(
                    path,
                    rev,
                    count == ids.length ? ids : Arrays.copyOf(ids, count),
                    count == terms.length ? terms : Arrays.copyOf(terms, count));
            if (rev >= 0) cached = fresh;
            return fresh;
        }
    }

    static long readRevision(SQLiteDatabase sql) {
        try (Cursor c = sql.rawQuery("SELECT value FROM library_settings WHERE key=?", new String[]{REV_KEY})) {
            if (c.moveToFirst()) {
                String val = c.getString(0);
                if (val != null) return Long.parseLong(val);
            }
        } catch (Exception ignored) {
        }
        return -1L;
    }
}
