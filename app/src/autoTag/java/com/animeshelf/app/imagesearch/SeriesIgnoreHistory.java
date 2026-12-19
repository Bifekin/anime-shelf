package com.animeshelf.app.imagesearch;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Only permanently removed IDs may disappear from a user-confirmed ignore set. */
final class SeriesIgnoreHistory {
    private SeriesIgnoreHistory() {}

    record Change(String before, String after, long created) {}
    record Split(long leader, String signature, long created) {}

    // On a rules-only upgrade, preserve an ignored group as ONE undoable decision.
    // Require a disjoint partition of the exact old set. No visibility-filtered IDs,
    // partial overlaps, added members or signatures inferred from a parent subset.
    static List<Split> pureSplits(SQLiteDatabase db, String oldRun, String newRun,
                                  BooleanSupplier stopped) throws InterruptedException {
        if (stopped.getAsBoolean()) throw new InterruptedException();
        if (android.database.DatabaseUtils.longForQuery(db,
                "SELECT EXISTS(SELECT 1 FROM similar_ignored_groups)", null) == 0) return List.of();
        // Only count new groups belonging entirely to one old group. A member moved
        // elsewhere makes the sum smaller than the original size, failing the join.
        String query = "WITH parts AS (SELECT MIN(o.leader) leader,COUNT(*) n"
                + " FROM similar_image_members f LEFT JOIN similar_image_members o"
                + " ON o.run=? AND o.media_id=f.media_id WHERE f.run=? GROUP BY f.leader"
                + " HAVING COUNT(o.media_id)=COUNT(*) AND MIN(o.leader)=MAX(o.leader)),"
                + " splits AS (SELECT leader,SUM(n) n FROM parts GROUP BY leader HAVING COUNT(*)>1),"
                + " old_groups AS (SELECT leader,COUNT(*) n,group_concat(media_id) signature FROM"
                + " (SELECT leader,media_id FROM similar_image_members WHERE run=?"
                + " ORDER BY leader,media_id LIMIT -1) GROUP BY leader HAVING COUNT(*)>1)"
                + " SELECT g.leader,i.signature,i.created_at FROM old_groups g"
                + " JOIN splits s ON s.leader=g.leader AND s.n=g.n"
                + " JOIN similar_ignored_groups i ON i.signature=g.signature"
                // A stricter supplement rule may just have rejected a loose image.
                // Preserve the ignore receipt, but never undo that rejection by
                // reconstructing a recommendation around a real user stack.
                + " WHERE NOT EXISTS(SELECT 1 FROM similar_image_members prior"
                + " JOIN media m ON m.id=prior.media_id WHERE prior.run=?"
                + " AND prior.leader=g.leader AND m.stack_id>0)";
        List<Split> splits = new ArrayList<>();
        try (Cursor rows = db.rawQuery(query, new String[]{oldRun, newRun, oldRun, oldRun})) {
            while (rows.moveToNext()) {
                if (stopped.getAsBoolean()) throw new InterruptedException();
                splits.add(new Split(rows.getLong(0), rows.getString(1), rows.getLong(2)));
            }
        }
        return splits;
    }

    // Recheck the exact receipt in the short publication transaction. An undo or
    // reset during the comparison must win. No child ignore records are created.
    static void keepIgnored(SQLiteDatabase db, List<Split> splits, String oldRun, String newRun,
                            BooleanSupplier stopped) throws InterruptedException {
        if (splits.isEmpty()) return;
        try (SQLiteStatement keep = db.compileStatement("UPDATE similar_image_members SET leader=?"
                + " WHERE run=? AND leader<>? AND media_id IN"
                + " (SELECT media_id FROM similar_image_members WHERE run=? AND leader=?)"
                + " AND EXISTS(SELECT 1 FROM similar_ignored_groups WHERE signature=? AND created_at=?)"
                + " AND (SELECT active_run FROM similar_image_state WHERE id=1)=?")) {
            for (Split split : splits) {
                if (stopped.getAsBoolean()) throw new InterruptedException();
                keep.bindLong(1, split.leader);
                keep.bindString(2, newRun);
                keep.bindLong(3, split.leader);
                keep.bindString(4, oldRun);
                keep.bindLong(5, split.leader);
                keep.bindString(6, split.signature);
                keep.bindLong(7, split.created);
                keep.bindString(8, oldRun);
                keep.executeUpdateDelete();
            }
        }
    }

    static List<Change> prepare(SQLiteDatabase db, BooleanSupplier stopped) throws InterruptedException {
        List<Change> changes = new ArrayList<>();
        try (Cursor ignored = db.rawQuery("SELECT signature,created_at FROM similar_ignored_groups", null)) {
            if (!ignored.moveToFirst()) return changes;
            // Use the media table, never a filtered view or a list of indexed files.
            // Offline, hidden, trashed and temporarily unavailable members still exist.
            long[] ids;
            try (Cursor rows = db.rawQuery("SELECT id FROM media ORDER BY id", null)) {
                ids = new long[rows.getCount()];
                int n = 0;
                while (rows.moveToNext()) {
                    if ((n & 1023) == 0 && stopped.getAsBoolean()) throw new InterruptedException();
                    if (n == ids.length) return List.of();
                    ids[n++] = rows.getLong(0);
                }
                if (n != ids.length) return List.of();
            }
            do {
                if (stopped.getAsBoolean()) throw new InterruptedException();
                String signature = ignored.getString(0);
                String reduced = survivors(signature, ids);
                if (reduced != null) changes.add(new Change(signature, reduced, ignored.getLong(1)));
            } while (ignored.moveToNext());
        }
        return changes;
    }

    private static String survivors(String signature, long[] ids) {
        StringBuilder kept = null;
        int start = 0, count = 0;
        while (start < signature.length()) {
            int end = signature.indexOf(',', start);
            if (end < 0) end = signature.length();
            long id;
            try {
                id = Long.parseLong(signature.substring(start, end));
            } catch (NumberFormatException invalid) { return null; }
            if (Arrays.binarySearch(ids, id) < 0) {
                if (kept == null) kept = new StringBuilder(signature.substring(0, Math.max(0, start - 1)));
            } else {
                count++;
                if (kept != null) {
                    if (kept.length() != 0) kept.append(',');
                    kept.append(id);
                }
            }
            start = end + 1;
        }
        return count < 2 || kept == null ? null : kept.toString();
    }

    static void apply(SQLiteDatabase db, List<Change> changes, BooleanSupplier stopped) throws InterruptedException {
        if (changes.isEmpty()) return;
        try (SQLiteStatement update = db.compileStatement("UPDATE OR IGNORE similar_ignored_groups SET signature=?"
                + " WHERE signature=? AND created_at=?")) {
            for (Change change : changes) {
                if (stopped.getAsBoolean()) throw new InterruptedException();
                update.bindString(1, change.after);
                update.bindString(2, change.before);
                update.bindLong(3, change.created);
                update.executeUpdateDelete();
            }
        }
    }
}
