package com.animeshelf.app;

import android.database.Cursor;
import android.database.CursorWindow;
import android.database.sqlite.SQLiteCursor;
import android.os.CancellationSignal;
import java.util.concurrent.atomic.AtomicBoolean;

/** One forward scan of narrow index rows. A refill can replay the whole sort/grouping. */
final class IndexWindow implements AutoCloseable {
    private static final AtomicBoolean IN_USE=new AtomicBoolean();
    private static final long MAX_BYTES=8L<<20;
    final Cursor rows;
    private boolean reserved;

    private IndexWindow(Cursor cursor) { rows=cursor; }

    static IndexWindow open(AppDatabase db,String sql,String[] args,CancellationSignal signal) {
        var database=db.getReadableDatabase();
        IndexWindow scan=new IndexWindow(database.rawQuery(sql,args,signal));
        try {
            if (scan.rows instanceof SQLiteCursor cursor) {
                cursor.setFillWindowForwardOnly(true);
                if (Runtime.getRuntime().maxMemory()>=(128L<<20) && !IN_USE.get()
                        && android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()
                        && !database.inTransaction()
                        && !PerformanceBudget.refresh(db.appContext()) && IN_USE.compareAndSet(false,true)) {
                    scan.reserved=true;
                    CursorWindow window;
                    try {
                        // Android grows to this ceiling as needed. SQLiteCursor owns the window.
                        window=new CursorWindow("GalleryIndex",MAX_BYTES);
                    } catch (RuntimeException | AssertionError allocationFailure) {
                        scan.release();
                        return scan;
                    }
                    cursor.setWindow(window);
                }
            }
            return scan;
        } catch (RuntimeException | Error failure) {
            scan.close();
            throw failure;
        }
    }

    private void release() {
        if (reserved) {
            reserved=false;
            IN_USE.set(false);
        }
    }

    @Override public void close() {
        try { rows.close(); }
        finally { release(); }
    }
}
