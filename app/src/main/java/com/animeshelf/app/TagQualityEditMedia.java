package com.animeshelf.app;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;

/** Evidence for a single global rename. Never retain the affected media or their names. */
final class TagQualityEditMedia {
    private TagQualityEditMedia() {}
    record Impact(int total, int pending, String fingerprint, String expectedJobs) {}

    // Seek using the existing (tag_id,media_id) index. The LEFT JOIN is deliberate:
    // a missing, hidden or unauthorized owner must invalidate a global rename.
    private static final int PAGE = IntegrityLibrary.BATCH;
    private static final String FROM = " FROM media_tags mt INDEXED BY idx_media_tags_tag_media"
            + " LEFT JOIN media m ON m.id=mt.media_id LEFT JOIN sidecar_jobs j ON j.media_id=mt.media_id"
            + " WHERE mt.tag_id=? AND mt.media_id>? ORDER BY mt.media_id LIMIT " + PAGE;
    private static final String QUERY = "SELECT mt.media_id,m.uri,m.is_video,("
            + IntegrityLibrary.VISIBLE + " AND m.offline=0),"
            + "(" + IntegrityLibrary.BUSY
            + " OR EXISTS(SELECT 1 FROM review_claim rc WHERE rc.resource='media:'||m.id)"
            + "),"
            + "j.status,j.revision,j.saved_at,m.size,m.date_modified,j.baseline_hash" + FROM;

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static void text(MessageDigest hash, String value) {
        if (value!=null) hash.update(value.getBytes(StandardCharsets.UTF_8));
        hash.update((byte)0);
    }

    static Impact inspect(Context app, SQLiteDatabase sql, long tag, long epoch, CancellationSignal signal) {
        var rows = new HashMap<Long,Boolean>(PAGE * 2);
        var evidence = digest();
        var jobs = digest();
        var buffer = ByteBuffer.allocate(48);
        var files = FileJobs.get(app);
        long after = Long.MIN_VALUE;
        int total = 0, pending = 0;
        boolean busy = false;
        do {
            signal.throwIfCanceled();
            var access = new IntegrityLibraryAccess(app);
            rows.clear();
            try (var c = sql.rawQuery(QUERY, new String[]{Long.toString(tag),Long.toString(after)},signal)) {
                while (c.moveToNext()) {
                    if ((total & 31)==0) signal.throwIfCanceled();
                    long id = c.getLong(0);
                    String uri = c.getString(1);
                    if (id<=after || id<=0 || c.getInt(3)==0 || !access.accept(id,uri,c.getInt(2)!=0))
                        throw restricted();
                    rows.put(id,Boolean.TRUE);
                    after = id;
                    total++;
                    String status = c.getString(5);
                    if ("PENDING".equals(status)) pending++;
                    else if (status!=null && !"SAVED".equals(status)) busy = true;
                    if (c.getInt(4)!=0) busy = true;
                    long revision = c.getLong(6);
                    buffer.clear();
                    buffer.putLong(id).putLong(revision+1);
                    jobs.update(buffer.array(),0,16);
                    buffer.putLong(c.getLong(7)).putLong(c.getLong(8)).putLong(c.getLong(9)).putLong(c.getInt(2));
                    evidence.update(buffer.array());
                    text(evidence,uri);
                    text(evidence,status);
                    text(evidence,c.getString(10));
                }
            }
            int expected = rows.size();
            access.filter(rows,signal);
            if (rows.size()!=expected) throw restricted();
            if (!busy && !rows.isEmpty() && files.busy(rows.keySet(),epoch)) busy = true;
        } while (rows.size()==PAGE);
        if (busy) throw new IllegalStateException("关联图片有冲突或未完成的任务，请先到元数据任务或文件任务中核对。");
        return new Impact(total,pending,StorageAccess.hex(evidence.digest()),StorageAccess.hex(jobs.digest()));
    }

    private static IllegalStateException restricted() {
        return new IllegalStateException("无法核实全部关联图片，请检查访问范围和存储状态。");
    }

    // dirty_tag_name must advance exactly one revision per owner, without exporting anything.
    static void verify(SQLiteDatabase sql, long tag, Impact expected) {
        var hash = digest();
        var pair = ByteBuffer.allocate(16);
        long after = Long.MIN_VALUE;
        int count;
        do {
            count = 0;
            try (var c = sql.rawQuery("SELECT mt.media_id,j.revision,j.status" + FROM,
                    new String[]{Long.toString(tag),Long.toString(after)})) {
                while (c.moveToNext()) {
                    if (!"PENDING".equals(c.getString(2))) throw stale();
                    after = c.getLong(0);
                    pair.clear();
                    pair.putLong(after).putLong(c.getLong(1));
                    hash.update(pair.array());
                    count++;
                }
            }
        } while (count==PAGE);
        if (!StorageAccess.hex(hash.digest()).equals(expected.expectedJobs)) throw stale();
    }

    private static IllegalStateException stale() {
        return new IllegalStateException("元数据任务未正确更新，已撤销本次改名。");
    }
}
