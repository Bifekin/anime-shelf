package com.animeshelf.app;

import android.database.Cursor;
import android.database.CursorWindow;
import android.database.sqlite.SQLiteCursor;

/** A single forward pass. Read directly only when the first window holds every row.
 * The caller owns and closes the cursor, including any window attached to it. */
final class CursorRows {
    private final Cursor cursor;
    private final CursorWindow window;
    final int count;
    private int index = -1;

    CursorRows(Cursor cursor) {
        this.cursor = cursor;
        count = cursor.getCount();
        CursorWindow first = cursor instanceof SQLiteCursor sql ? sql.getWindow() : null;
        window = first != null && first.getStartPosition() == 0 && first.getNumRows() == count ? first : null;
    }

    boolean singleWindow() { return window != null; }
    boolean moveToNext() { return window != null ? ++index < count : cursor.moveToNext(); }
    String getString(int col) { return window != null ? window.getString(index,col) : cursor.getString(col); }
    long getLong(int col) { return window != null ? window.getLong(index,col) : cursor.getLong(col); }
    int getInt(int col) { return (int)getLong(col); }
    boolean isNull(int col) {
        return window != null ? window.getType(index,col) == Cursor.FIELD_TYPE_NULL : cursor.isNull(col);
    }
}
