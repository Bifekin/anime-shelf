package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import java.util.*;

/** Only pending members survive a successful commit. Original text belongs to OcrIndex alone. */
final class OcrBatchStore {
    static final int PREPARE=0, READY=1, DONE=2, CANCELLED=3;
    record Job(long id, String token, String scope, boolean japanese, int state, int total,
               int reused, int text, int empty, int kept, int failed, int skipped, int low,
               int trial, long spent, long bytes, long created) {
        int done() { return reused + text + empty + kept + failed + skipped; }
        int remaining() { return total - done(); }
        int attempted() { return text + empty + failed + kept; }
    }
    record Pending(long id, String key, boolean trial) {}
    enum Result { TEXT, EMPTY, KEPT, FAILED, SKIPPED, REUSED }
    record Write(Pending item, Result result, String error, OcrAccess access,
                 OcrIndex.Prepared prepared, boolean low) {
        static Write error(Pending item, Result result, String reason) {
            return new Write(item, result, reason, null, null, false);
        }
    }

    static void install(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS ocr_job(id INTEGER PRIMARY KEY AUTOINCREMENT,token TEXT NOT NULL,"
                + "scope TEXT NOT NULL,japanese INTEGER NOT NULL,state INTEGER NOT NULL DEFAULT 0,total INTEGER NOT NULL,"
                + "reused INTEGER NOT NULL DEFAULT 0,found INTEGER NOT NULL DEFAULT 0,blank INTEGER NOT NULL DEFAULT 0,"
                + "kept INTEGER NOT NULL DEFAULT 0,failed INTEGER NOT NULL DEFAULT 0,skipped INTEGER NOT NULL DEFAULT 0,"
                + "low INTEGER NOT NULL DEFAULT 0,trial INTEGER NOT NULL DEFAULT 0,spent INTEGER NOT NULL DEFAULT 0,"
                + "estimated INTEGER NOT NULL DEFAULT 0,created INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS ocr_item(job INTEGER NOT NULL,sample INTEGER NOT NULL,"
                + "media_id INTEGER NOT NULL,source_key TEXT NOT NULL,PRIMARY KEY(job,sample,media_id)) WITHOUT ROWID");
        db.execSQL("CREATE TABLE IF NOT EXISTS ocr_error(media_id INTEGER PRIMARY KEY,job INTEGER NOT NULL,"
                + "source_key TEXT NOT NULL,reason TEXT NOT NULL)");
    }

    static List<Job> recent(SQLiteDatabase db) { return recent(db,24); }

    private static List<Job> recent(SQLiteDatabase db,int limit) {
        List<Job> jobs = new ArrayList<>();
        try (var c = db.rawQuery("SELECT id,token,scope,japanese,state,total,reused,found,blank,kept,failed,skipped,"
                + "low,trial,spent,estimated,created FROM ocr_job WHERE state<>0 ORDER BY id DESC LIMIT " + limit, null)) {
            while (c.moveToNext()) jobs.add(new Job(c.getLong(0), c.getString(1), c.getString(2), c.getInt(3)!=0,
                    c.getInt(4), c.getInt(5), c.getInt(6), c.getInt(7), c.getInt(8), c.getInt(9), c.getInt(10),
                    c.getInt(11), c.getInt(12), c.getInt(13), c.getLong(14), c.getLong(15), c.getLong(16)));
        }
        return jobs;
    }
    static Job latest(SQLiteDatabase db) {
        var jobs = recent(db,1);
        return jobs.isEmpty() ? null : jobs.get(0);
    }

    static void discardDrafts(SQLiteDatabase db) {
        db.execSQL("DELETE FROM ocr_item WHERE job IN (SELECT id FROM ocr_job WHERE state=0)");
        db.execSQL("DELETE FROM ocr_job WHERE state=0");
    }

    /**
     * Tombstone old authorizations even when a picture is hidden and quickly restored.
     * A pending write using the old version will fail its conditional delete and roll
     * back. On resume, the blank key cannot equal any new source fingerprint.
     */
    static void revoke(SQLiteDatabase db, long[] ids) {
        if (ids.length==0) return;
        boolean own = !db.inTransaction();
        if (own) db.beginTransactionNonExclusive();
        try {
            for (int at=0; at<ids.length; at+=OcrBatchPlan.PAGE) {
                int count = Math.min(OcrBatchPlan.PAGE,ids.length-at);
                Object[] args = new Object[count];
                for (int n=0; n<count; n++) args[n] = ids[at+n];
                String clause = "media_id IN (" + BulkMetadataEdit.marks(count) + ")";
                db.execSQL("DELETE FROM ocr_error WHERE " + clause,args);
                db.execSQL("UPDATE ocr_item SET source_key='' WHERE job IN (SELECT id FROM ocr_job WHERE state IN (0,1))"
                        + " AND sample IN (0,1) AND " + clause,args);
            }
            if (own) db.setTransactionSuccessful();
        } finally { if (own) db.endTransaction(); }
    }

    static long begin(SQLiteDatabase db, String token, String scope, boolean japanese,
                      int total, int reused, int trial) {
        discardDrafts(db);
        Job previous = latest(db);
        if (previous != null && previous.state == READY)
            throw new IllegalStateException("请先完成或结束上一次识别");
        try (SQLiteStatement s = db.compileStatement("INSERT INTO ocr_job"
                + "(token,scope,japanese,total,reused,trial,created) VALUES(?,?,?,?,?,?,?)")) {
            s.bindString(1, token); s.bindString(2, scope); s.bindLong(3, japanese?1:0);
            s.bindLong(4, total); s.bindLong(5, reused); s.bindLong(6, trial);
            s.bindLong(7, System.currentTimeMillis());
            return s.executeInsert();
        }
    }

    static void addPage(SQLiteDatabase db, long job, List<OcrBatchPlan.Row> rows, Set<Long> sample) {
        db.beginTransactionNonExclusive();
        try (SQLiteStatement add = db.compileStatement("INSERT INTO ocr_item(job,sample,media_id,source_key) VALUES(?,?,?,?)")) {
            add.bindLong(1, job);
            for (var row : rows) {
                add.bindLong(2, sample.contains(row.id())?0:1);
                add.bindLong(3, row.id());
                add.bindString(4, row.key());
                add.executeInsert();
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    static void ready(SQLiteDatabase db, long id, String token) {
        try (SQLiteStatement update = db.compileStatement("UPDATE ocr_job SET state=1 WHERE id=? AND token=? AND state=0"
                + " AND total-reused=(SELECT count(*) FROM ocr_item WHERE job=?)")) {
            update.bindLong(1,id); update.bindString(2,token); update.bindLong(3,id);
            if (update.executeUpdateDelete()!=1) throw new IllegalStateException("任务清单不完整");
        }
    }

    static void resume(SQLiteDatabase db, Job job, String token) {
        try (SQLiteStatement s = db.compileStatement("UPDATE ocr_job SET token=? WHERE id=? AND token=? AND state=1")) {
            s.bindString(1, token); s.bindLong(2, job.id); s.bindString(3, job.token);
            if (s.executeUpdateDelete()!=1) throw new IllegalStateException("任务已变化");
        }
    }

    static List<Pending> page(SQLiteDatabase db, Job job) {
        var items = new ArrayList<Pending>();
        try (var c = db.rawQuery("SELECT media_id,source_key,sample FROM ocr_item WHERE job=?"
                + (job.trial > 0 ? " AND sample=0" : "") + " ORDER BY sample,media_id LIMIT 128",
                new String[]{Long.toString(job.id)})) {
            while (c.moveToNext()) items.add(new Pending(c.getLong(0), c.getString(1), c.getInt(2)==0));
        }
        return items;
    }

    static void stop(SQLiteDatabase db, Job expected) {
        db.beginTransactionNonExclusive();
        try {
            try (SQLiteStatement update = db.compileStatement("UPDATE ocr_job SET state=3 WHERE id=? AND token=? AND state=1")) {
                update.bindLong(1, expected.id); update.bindString(2,expected.token);
                if (update.executeUpdateDelete()!=1) throw new IllegalStateException("任务已变化");
            }
            db.execSQL("DELETE FROM ocr_item WHERE job=?",new Object[]{expected.id});
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    /** Called inside the same transaction as the corresponding index writes. */
    static void record(SQLiteDatabase db, Job job, List<Write> writes, long spent) {
        int[] counts = new int[Result.values().length];
        int low = 0, trial = 0;
        long bytes = 0;
        try (SQLiteStatement done = db.compileStatement("DELETE FROM ocr_item WHERE job=? AND sample=? AND media_id=? AND source_key=?")) {
            done.bindLong(1,job.id);
            for (Write write : writes) {
                Pending item = write.item;
                done.bindLong(2,item.trial ? 0 : 1);
                done.bindLong(3,item.id); done.bindString(4,item.key);
                if (done.executeUpdateDelete()!=1) throw new IllegalStateException("任务范围已变化");
                if (write.result == Result.FAILED)
                    db.execSQL("INSERT OR REPLACE INTO ocr_error VALUES(?,?,?,?)",new Object[]{item.id,job.id,item.key,write.error});
                else if (write.result != Result.SKIPPED)
                    db.execSQL("DELETE FROM ocr_error WHERE media_id=?",new Object[]{item.id});
                counts[write.result.ordinal()]++;
                if (write.low) low++;
                if (item.trial) trial++;
                if (write.prepared != null) bytes += write.prepared.bytes();
            }
        }
        boolean complete = job.remaining() == writes.size();
        db.execSQL("UPDATE ocr_job SET found=found+?,blank=blank+?,kept=kept+?,failed=failed+?,skipped=skipped+?,"
                + "reused=reused+?,low=low+?,trial=trial-?,spent=spent+?,estimated=estimated+?,state=?"
                + " WHERE id=? AND token=? AND state=1",new Object[]{
                counts[Result.TEXT.ordinal()],counts[Result.EMPTY.ordinal()],counts[Result.KEPT.ordinal()],
                counts[Result.FAILED.ordinal()],counts[Result.SKIPPED.ordinal()],counts[Result.REUSED.ordinal()],
                low,trial,Math.max(1,spent),bytes,complete?DONE:READY,job.id,job.token});
        try (var c = db.rawQuery("SELECT changes()",null)) {
            if (!c.moveToFirst() || c.getLong(0)!=1) throw new IllegalStateException("任务已失效");
        }
        if (complete) try (var c = db.rawQuery("SELECT 1 FROM ocr_item WHERE job=? LIMIT 1", new String[]{Long.toString(job.id)})) {
            if (c.moveToFirst()) throw new IllegalStateException("仍有未处理图片");
        }
    }
}
