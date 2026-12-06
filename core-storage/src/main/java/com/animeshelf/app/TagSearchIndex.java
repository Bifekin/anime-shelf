package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lightweight resident in-memory prefix + substring index for tags and tag_aliases.
 * Holds only lowercased tag/alias strings and primitive tag IDs (< 2 MB for thousands of tags),
 * automatically synchronized via a trigger-maintained SQLite revision counter and an in-process
 * generation counter for zero-SQL continuous typing.
 */
final class TagSearchIndex {
    private static final String REV_KEY = "tag_index_rev";
    private static final long[] EMPTY_IDS = new long[0];
    private static final int[] EMPTY_INDICES = new int[0];
    private static final byte[] EMPTY_RANKS = new byte[0];

    static final byte RANK_EXACT = 0;
    static final byte RANK_PREFIX = 1;
    static final byte RANK_CONTAINS = 2;

    static final class Snapshot {
        final String dbPath;
        final long revision;
        final long localGeneration;
        /** Non-decreasing tag IDs aligned with lowerTerms for O(K) sorted deduplication. */
        final long[] tagIds;
        final String[] lowerTerms;

        Snapshot(String dbPath, long revision, long localGeneration, long[] tagIds, String[] lowerTerms) {
            this.dbPath = dbPath;
            this.revision = revision;
            this.localGeneration = localGeneration;
            this.tagIds = tagIds;
            this.lowerTerms = lowerTerms;
        }
    }

    static final class SearchResult {
        static final SearchResult EMPTY = new SearchResult(null, "", EMPTY_INDICES, EMPTY_IDS, EMPTY_RANKS);

        final Snapshot snapshot;
        final String needle;
        final int[] matchedIndices;
        final long[] sortedTagIds;
        final byte[] sortedRanks;

        SearchResult(Snapshot snapshot, String needle, int[] matchedIndices,
                     long[] sortedTagIds, byte[] sortedRanks) {
            this.snapshot = snapshot;
            this.needle = needle;
            this.matchedIndices = matchedIndices;
            this.sortedTagIds = sortedTagIds;
            this.sortedRanks = sortedRanks;
        }

        int rankOf(long tagId) {
            int idx = Arrays.binarySearch(sortedTagIds, tagId);
            return idx >= 0 ? sortedRanks[idx] : -1;
        }

        boolean contains(long tagId) {
            return Arrays.binarySearch(sortedTagIds, tagId) >= 0;
        }

        int size() {
            return sortedTagIds.length;
        }

        boolean isEmpty() {
            return sortedTagIds.length == 0;
        }
    }

    private static final Object LOCK = new Object();
    private static final AtomicLong LOCAL_GENERATION = new AtomicLong(1L);
    private static volatile Snapshot cached;

    private TagSearchIndex() {}

    static void installTriggers(SQLiteDatabase db) {
        db.execSQL("INSERT OR IGNORE INTO library_settings(key,value) VALUES('" + REV_KEY + "','0')");
        String guard = "COALESCE((SELECT value FROM library_settings WHERE key='sync_import'),'0')='0'";
        String bump = "INSERT INTO library_settings(key,value) SELECT '" + REV_KEY + "','0' "
                + "WHERE NOT EXISTS(SELECT 1 FROM library_settings WHERE key='" + REV_KEY + "');"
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
        LOCAL_GENERATION.incrementAndGet();
        cached = null;
    }

    /**
     * Zero-SQL fast check returning the resident snapshot if no in-process tag/alias mutation
     * has invalidated it for the same database file.
     */
    static Snapshot peekIfValid(SQLiteDatabase sql) {
        if (sql == null) return null;
        Snapshot current = cached;
        if (current == null || current.localGeneration != LOCAL_GENERATION.get()) return null;
        return pathMatches(current.dbPath, sql.getPath()) ? current : null;
    }

    /**
     * Returns a snapshot verified against SQLite's tag_index_rev and the in-process generation.
     */
    static Snapshot snapshot(SQLiteDatabase sql) {
        if (sql == null) return null;
        return load(sql);
    }

    /**
     * Pure in-memory search (0 SQL) with O(K) incremental prefix narrowing and match-quality ranking.
     */
    static SearchResult search(Snapshot snap, String query, SearchResult prev) {
        if (snap == null || query == null) return SearchResult.EMPTY;
        String needle = query.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty() || snap.tagIds.length == 0) return SearchResult.EMPTY;

        boolean canNarrow = prev != null
                && prev.snapshot == snap
                && !prev.needle.isEmpty()
                && needle.startsWith(prev.needle);
        if (canNarrow && needle.equals(prev.needle)) {
            return prev;
        }

        String[] terms = snap.lowerTerms;
        long[] ids = snap.tagIds;
        int[] sourceIndices = canNarrow ? prev.matchedIndices : null;
        int scanLen = sourceIndices != null ? sourceIndices.length : terms.length;
        if (scanLen == 0) {
            return new SearchResult(snap, needle, EMPTY_INDICES, EMPTY_IDS, EMPTY_RANKS);
        }

        int initialCap = Math.min(scanLen, 32);
        int[] matchedIdx = new int[initialCap];
        long[] outIds = new long[initialCap];
        byte[] outRanks = new byte[initialCap];
        int matchCount = 0;
        int uniqueCount = 0;
        int needleLen = needle.length();

        for (int pos = 0; pos < scanLen; pos++) {
            int i = sourceIndices != null ? sourceIndices[pos] : pos;
            String term = terms[i];
            int hitAt = term.indexOf(needle);
            if (hitAt < 0) continue;

            byte rank = hitAt == 0
                    ? (term.length() == needleLen ? RANK_EXACT : RANK_PREFIX)
                    : RANK_CONTAINS;
            if (matchCount == matchedIdx.length) {
                matchedIdx = Arrays.copyOf(matchedIdx, matchedIdx.length * 2);
            }
            matchedIdx[matchCount++] = i;

            long tagId = ids[i];
            if (uniqueCount > 0 && outIds[uniqueCount - 1] == tagId) {
                if (rank < outRanks[uniqueCount - 1]) {
                    outRanks[uniqueCount - 1] = rank;
                }
            } else {
                if (uniqueCount == outIds.length) {
                    outIds = Arrays.copyOf(outIds, outIds.length * 2);
                    outRanks = Arrays.copyOf(outRanks, outRanks.length * 2);
                }
                outIds[uniqueCount] = tagId;
                outRanks[uniqueCount] = rank;
                uniqueCount++;
            }
        }

        if (matchCount == 0) {
            return new SearchResult(snap, needle, EMPTY_INDICES, EMPTY_IDS, EMPTY_RANKS);
        }
        return new SearchResult(
                snap,
                needle,
                matchCount == matchedIdx.length ? matchedIdx : Arrays.copyOf(matchedIdx, matchCount),
                uniqueCount == outIds.length ? outIds : Arrays.copyOf(outIds, uniqueCount),
                uniqueCount == outRanks.length ? outRanks : Arrays.copyOf(outRanks, uniqueCount));
    }

    static long[] matchingTagIds(SQLiteDatabase sql, String query) {
        if (sql == null || query == null) return EMPTY_IDS;
        String needle = query.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) return EMPTY_IDS;
        Snapshot snap = load(sql);
        if (snap.tagIds.length == 0) return EMPTY_IDS;
        return search(snap, needle, null).sortedTagIds;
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
        long localGen = LOCAL_GENERATION.get();
        long rev = readRevision(sql);
        Snapshot current = cached;
        if (matches(current, path, rev, localGen)) {
            return current;
        }
        synchronized (LOCK) {
            localGen = LOCAL_GENERATION.get();
            rev = readRevision(sql);
            current = cached;
            if (matches(current, path, rev, localGen)) {
                return current;
            }
            long[] ids = new long[64];
            String[] terms = new String[64];
            int count = 0;
            try (Cursor c = sql.rawQuery(
                    "SELECT id,name FROM tags UNION ALL SELECT tag_id,alias FROM tag_aliases ORDER BY 1", null)) {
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
                    localGen,
                    count == ids.length ? ids : Arrays.copyOf(ids, count),
                    count == terms.length ? terms : Arrays.copyOf(terms, count));
            if (rev >= 0 && localGen == LOCAL_GENERATION.get()) {
                cached = fresh;
            }
            return fresh;
        }
    }

    private static boolean matches(Snapshot current, String path, long rev, long localGen) {
        return rev >= 0
                && current != null
                && current.revision == rev
                && current.localGeneration == localGen
                && pathMatches(current.dbPath, path);
    }

    private static boolean pathMatches(String a, String b) {
        return a == null ? b == null : a.equals(b);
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
