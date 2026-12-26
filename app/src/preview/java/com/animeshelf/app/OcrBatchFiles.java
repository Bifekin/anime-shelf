package com.animeshelf.app;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import com.animeshelf.app.security.AppLockManager;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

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

    /**
     * Only on the OCR task screen. The selected set may have narrowed without a flag
     * change. Check only IDs known to OCR, never open an image or scan the gallery.
     * Offline rows are invisible to search but retain their text for revalidation.
     */
    static void audit(Context context, CancellationSignal stop) {
        if (!OcrIndex.exists(context)) return;
        var library = AppDatabase.get(context);
        var index = OcrIndex.get(context);
        var db = index.db();
        var grants = new MappingReadAccess(context);
        var sources = new ArrayList<>(List.of("ocr_entry WHERE ","ocr_error WHERE "));
        var last = OcrBatchStore.latest(db);
        if (last!=null && last.state()==OcrBatchStore.READY) {
            for (int sample=0; sample<=1; sample++)
                sources.add("ocr_item WHERE job="+last.id()+" AND sample="+sample+" AND source_key<>'' AND ");
        }
        boolean removed = false;
        try {
            for (String source : sources) {
                long after = 0;
                for (;;) {
                    stop.throwIfCanceled();
                    long[] ids = next(db,after,source,stop);
                    if (ids.length==0) break;
                    after = ids[ids.length-1];
                    String[] args = new String[ids.length];
                    for (int i=0;i<ids.length;i++) args[i] = Long.toString(ids[i]);
                    var check = new HashMap<Long,String>();
                    try (var c = library.getReadableDatabase().rawQuery("SELECT id,uri FROM media WHERE offline=0"
                            + " AND id IN (" + BulkMetadataEdit.marks(ids.length) + ")",args,stop)) {
                        while (c.moveToNext()) {
                            String uri = c.getString(1);
                            // Direct file readability is rechecked before use. A sleeping
                            // removable volume is not evidence of a revoked URI grant.
                            if (grants.fullyGranted(uri) || uri!=null && uri.startsWith("file:")) continue;
                            check.put(c.getLong(0),uri);
                        }
                    }
                    if (check.isEmpty()) {
                        continue;
                    }
                    check.keySet().removeAll(grants.readableStrict(check,stop));
                    if (check.isEmpty()) continue;
                    long[] denied = check.keySet().stream().mapToLong(Long::longValue).toArray();
                    db.beginTransactionNonExclusive();
                    try {
                        for (var row : index.entries(denied).values()) {
                            stop.throwIfCanceled();
                            index.remove(row);
                        }
                        OcrBatchStore.revoke(db,denied);
                        stop.throwIfCanceled();
                        if (!grants.current()) throw new IllegalStateException("图片权限已变化");
                        db.setTransactionSuccessful();
                        removed = true;
                    } finally { db.endTransaction(); }
                }
            }
            if (!grants.current()) throw new IllegalStateException("图片权限已变化");
        } finally {
            if (removed) OcrLookup.changed(context,true);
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
                if (action == Action.RANGE) {
                    if (offset >= plan.rows.size()) break;
                    remove = new long[Math.min(OcrBatchPlan.PAGE,plan.rows.size()-offset)];
                    for (int i=0;i<remove.length;i++) remove[i] = plan.rows.get(offset+i).id();
                } else {
                    long[] page = next(db,after,"ocr_entry WHERE ",locked);
                    if (page.length == 0) break;
                    after = page[page.length-1];
                    stale = OcrLookup.invalid(context,index,page,locked);
                    remove = stale.stream().mapToLong(OcrIndex.Entry::id).toArray();
                    // A lock rejects every verification; it is never proof of stale data.
                    locked.throwIfCanceled();
                    if (AppLockManager.needsUnlock(context)) throw new IllegalStateException("应用已锁定");
                }
                if (remove.length == 0) continue;
                index.db().beginTransactionNonExclusive();
                try {
                    for (int n=0; n<remove.length; n++) {
                        locked.throwIfCanceled();
                        long id = remove[n];
                        if (stale == null) index.remove(id);
                        else if (!index.remove(stale.get(n))) continue;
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

    // Reveal names only for still-readable current members. Never store a path or native error.
    record Failure(long id, String label) {}
    static List<Failure> failures(Context context, OcrBatchStore.Job job, int page) {
        List<Failure> rows = new ArrayList<>();
        var index = OcrIndex.get(context);
        var library = AppDatabase.get(context);
        try (var c = index.db().rawQuery("SELECT media_id,source_key,reason FROM ocr_error WHERE job=?"
                + " ORDER BY media_id LIMIT 20 OFFSET ?",new String[]{Long.toString(job.id()),Integer.toString(page*20)})) {
            while (c.moveToNext()) {
                var media = library.getMedia(c.getLong(0));
                if (!OcrAccess.eligible(media) || !c.getString(1).equals(OcrIndex.key(media))) {
                    rows.add(new Failure(0,"图片已变化或不可用"));
                    continue;
                }
                try {
                    OcrAccess.check(context, media);
                    rows.add(new Failure(media.id, media.name + "\n" + c.getString(2) + " · 点按重试"));
                } catch (java.io.IOException refused) { rows.add(new Failure(0,"图片不可用，请核对权限")); }
            }
        }
        return rows;
    }
}
