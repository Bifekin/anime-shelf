package com.animeshelf.app;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import com.animeshelf.app.security.AppLockManager;
import java.io.File;
import java.util.List;
import java.util.Map;

final class OcrBatchFiles {
    enum Action { RANGE, INVALID, ALL, HISTORY, STOP }

    record Stats(List<OcrBatchStore.Job> history, int entries, long bytes, long wal, long shm, long available) {}
    static Stats stats(Context context) {
        long available = context.getNoBackupFilesDir().getUsableSpace();
        if (!OcrIndex.exists(context)) return new Stats(List.of(), 0, 0, 0, 0, available);
        OcrIndex index = OcrIndex.get(context);
        var db = index.db();
        int total;
        try (var c = db.rawQuery("SELECT count(*) FROM ocr_entry", null)) {
            c.moveToFirst();
            total = c.getInt(0);
        }
        String path = db.getPath();
        return new Stats(OcrBatchStore.recent(db), total, index.bytes(), new File(path+"-wal").length(),
                new File(path+"-shm").length(), available);
    }

    private static long[] next(SQLiteDatabase db,long previous,String source,CancellationSignal stop) {
        long[] page = new long[OcrBatchPlan.PAGE];
        int count = 0;
        try (var cursor = db.rawQuery("SELECT media_id FROM "+source+"media_id>? ORDER BY media_id LIMIT "
                + OcrBatchPlan.PAGE,new String[]{Long.toString(previous)},stop)) {
            while (cursor.moveToNext()) page[count++] = cursor.getLong(0);
        }
        return java.util.Arrays.copyOf(page,count);
    }

    static final class AuditUnavailable extends IllegalStateException {
        AuditUnavailable() { super("图片授权暂时无法核实，请稍后重试"); }
    }

    /** Return a bounded list of items to recheck when file operations finish. */
    static long[] audit(Context context, CancellationSignal stop) {
        return OcrGrantAudit.run(context, stop, null);
    }

    // Only used after a failed read. A revocation always takes precedence over waiting.
    static boolean deferred(AppDatabase library, long id) {
        String sql = "SELECT 1 FROM media m WHERE m.id=? AND " + OcrLookup.PERMITTED
                + " AND NOT (" + OcrLookup.ONLINE + ")";
        try (var row = library.getReadableDatabase().rawQuery(sql, new String[]{Long.toString(id)})) {
            return row.moveToFirst();
        }
    }

    static void update(Context context, Action action, OcrBatchPlan plan, OcrBatchStore.Job expected) {
        if (action == Action.ALL) {
            OcrIndex.clearAll(context);
            OcrLookup.changed(context,true);
            return;
        }
        OcrIndex index = OcrIndex.get(context);
        var db = index.db();
        if (action == Action.HISTORY) {
            db.execSQL("DELETE FROM ocr_job WHERE state IN (2,3)");
            return;
        }
        if (action == Action.STOP) {
            OcrBatchStore.stop(db,expected);
            return;
        }
        var pending = OcrBatchStore.latest(db);
        if (pending != null && pending.state()==OcrBatchStore.READY)
            throw new IllegalStateException("请先结束未完成任务");
        if (action == Action.RANGE) plan.check(AppDatabase.get(context),index);
        boolean changed = false;
        var locked = new CancellationSignal();
        Runnable invalidate = locked::cancel;
        AppLockManager.observeLock(invalidate,true);
        try {
            long after=0;
            for (int offset=0;;offset+=OcrBatchPlan.PAGE) {
                locked.throwIfCanceled();
                if (AppLockManager.needsUnlock(context)) throw new IllegalStateException("应用已锁定");
                long[] remove;
                List<OcrIndex.Entry> stale = null;
                Map<Long,OcrGrantAudit.Revision> before = null;
                if (action == Action.RANGE) {
                    if (offset >= plan.rows.size()) break;
                    remove = new long[Math.min(OcrBatchPlan.PAGE,plan.rows.size()-offset)];
                    for (int i=0;i<remove.length;i++) remove[i] = plan.rows.get(offset+i).id();
                } else {
                    long[] page = next(db,after,"ocr_entry WHERE ",locked);
                    if (page.length == 0) break;
                    after = page[page.length-1];
                    before = OcrGrantAudit.snapshot(db,page,locked);
                    stale = OcrLookup.invalid(context,index,page,locked);
                    remove = stale.stream().mapToLong(OcrIndex.Entry::id).toArray();
                    // A lock rejects every verification; it is never proof of stale data.
                    locked.throwIfCanceled();
                    if (AppLockManager.needsUnlock(context)) throw new IllegalStateException("应用已锁定");
                }
                if (remove.length == 0) continue;
                index.db().beginTransactionNonExclusive();
                try {
                    var current = stale == null ? null : OcrGrantAudit.snapshot(db,remove,locked);
                    for (int n=0; n<remove.length; n++) {
                        locked.throwIfCanceled();
                        long id = remove[n];
                        if (stale == null) index.remove(id);
                        else if (!before.get(id).equals(current.get(id)) || !index.remove(stale.get(n))) continue;
                        db.execSQL("DELETE FROM ocr_error WHERE media_id=?",new Object[]{id});
                    }
                    locked.throwIfCanceled();
                    db.setTransactionSuccessful();
                    changed = true;
                } finally { db.endTransaction(); }
            }
        } finally {
            AppLockManager.observeLock(invalidate,false);
            if (changed) OcrLookup.changed(context,true);
        }
    }
}
