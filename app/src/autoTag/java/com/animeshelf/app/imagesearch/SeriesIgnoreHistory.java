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
