package com.animeshelf.app;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;

import com.animeshelf.app.security.AppLockManager;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Recheck persisted OCR grants on the task screen. Never opens originals or scans unrelated media. */
final class OcrGrantAudit {
    private final Context context;
    private final AppDatabase library;
    private final OcrIndex index;
    private final SQLiteDatabase db;
    private final MappingReadAccess access;
    private final CancellationSignal stop;
    // Keep at most one page for the current screen. Larger unavailable volumes are
    // checked again on entry, while each read still verifies the original.
    private final FeatureSearch.Ids deferred = new FeatureSearch.Ids();
    private boolean removed;
    // No errors or pending authorizations at scan start: one monotonic watermark
    // fences the whole scan. A revisit or mixed queue needs per-row identities.
    private long entryCeiling = -1;

    static long[] run(Context context, CancellationSignal stop, long[] revisit) {
        stop.throwIfCanceled();
        if (!OcrIndex.exists(context)) return new long[0];
        var audit = new OcrGrantAudit(context, stop);
        try {
            audit.check();
            if (revisit == null) {
                audit.scan();
            } else if (revisit.length != 0) {
                String[] ids = new String[revisit.length];
                for (int i=0; i<ids.length; i++) ids[i] = Long.toString(revisit[i]);
                audit.page(ids);
            }
            audit.check();
            return audit.deferred.sorted();
        } finally {
            if (audit.removed) OcrLookup.changed(context,true);
        }
    }

    private OcrGrantAudit(Context context, CancellationSignal stop) {
        this.context = context;
        this.stop = stop;
        library = AppDatabase.get(context);
        index = OcrIndex.existing(context);
        db = index.db();
        access = new MappingReadAccess(context);
    }

    private void check() {
        stop.throwIfCanceled();
        index.generation();
        if (AppLockManager.needsUnlock(context) || !access.current())
            throw new OcrBatchFiles.AuditUnavailable();
    }

    private void scan() {
        // Each branch seeks on its own ordered key. A picture with text, an error and a
        // remaining task must see just one permission decision, even across page boundaries.
        var latest = OcrBatchStore.latest(db);
        boolean pending = latest != null && latest.state() == OcrBatchStore.READY;
        if (!pending) {
            try (var c = db.rawQuery("SELECT COALESCE(MAX(version),0),EXISTS(SELECT 1 FROM ocr_error)"
                    + " FROM ocr_entry",null,stop)) {
                if (c.moveToFirst() && c.getInt(1)==0) entryCeiling = c.getLong(0);
            }
            if (entryCeiling == 0) return;
        }
        String sql = "SELECT media_id FROM ocr_entry WHERE media_id>?1";
        if (entryCeiling < 0) sql += " UNION SELECT media_id FROM ocr_error WHERE media_id>?1";
        if (pending) {
            for (int sample=0; sample<=1; sample++)
                sql += " UNION SELECT media_id FROM ocr_item WHERE job=" + latest.id()
                        + " AND sample=" + sample + " AND media_id>?1 AND source_key<>''";
        }
        sql += " ORDER BY media_id LIMIT " + OcrBatchPlan.PAGE;
        long after = 0;
        String[] args = new String[OcrBatchPlan.PAGE];
        for (;;) {
            stop.throwIfCanceled();
            int n = 0;
            try (var rows = db.rawQuery(sql, new String[]{Long.toString(after)}, stop)) {
                while (rows.moveToNext()) {
                    after = rows.getLong(0);
                    args[n++] = Long.toString(after);
                }
            }
            if (n == 0) break;
            page(n == args.length ? args : Arrays.copyOf(args,n));
            if (n < args.length) break;
        }
    }

    private Map<Long,String> candidates(String[] args) {
        var result = new HashMap<Long,String>();
        String sql = "SELECT m.id,m.uri,(" + OcrLookup.ONLINE + ") FROM media m WHERE m.id IN ("
                + BulkMetadataEdit.marks(args.length) + ") AND " + OcrLookup.PERMITTED;
        try (var c = library.getReadableDatabase().rawQuery(sql,args,stop)) {
            while (c.moveToNext()) {
                stop.throwIfCanceled();
                if (c.getInt(2)==0) {
                    if (deferred.n < OcrBatchPlan.PAGE) deferred.add(c.getLong(0));
                    continue;
                }
                // A temporarily unmounted file is not a withdrawn content grant.
                String uri = c.getString(1);
                if (uri != null && !uri.isEmpty() && !uri.startsWith("file:") && !access.fullyGranted(uri))
                    result.put(c.getLong(0),uri);
            }
        }
        return result;
    }

    private void retainDenied(Map<Long,String> rows) {
        try {
            rows.keySet().removeAll(access.readableStrict(rows,stop));
        } catch (OperationCanceledException cancelled) {
            throw cancelled;
        } catch (IllegalStateException | SecurityException unavailable) {
            throw new OcrBatchFiles.AuditUnavailable();
        }
        check();
    }

    private void page(String[] ids) {
        var rows = candidates(ids);
        if (rows.isEmpty()) return;
        var before = entryCeiling < 0 ? snapshot(db, keys(rows), stop) : null;
        retainDenied(rows);
        if (rows.isEmpty()) return;

        // A new selected set can have identical permission flags. Only requery missing
        // IDs, then re-read the library in case a move began during either provider call.
        retainDenied(rows);
        if (rows.isEmpty()) return;
        var now = candidates(keys(rows));
        rows.entrySet().removeIf(e -> !e.getValue().equals(now.get(e.getKey())));
        if (rows.isEmpty()) return;
        check();
        db.beginTransactionNonExclusive();
        try {
            var current = snapshot(db, keys(rows), stop);
            rows.keySet().removeIf(id -> {
                var live = current.get(id);
                if (before != null) return !live.equals(before.get(id));
                // A replacement always receives a fresh SQLite AUTOINCREMENT version.
                // Never revoke an error or a task which appeared during this scan.
                return live.version() <= 0 || live.version() > entryCeiling
                        || live.errorKey() != null || live.key() != null;
            });
            if (rows.isEmpty()) return;
            long[] confirmed = rows.keySet().stream().mapToLong(Long::longValue).toArray();
            for (var entry : index.entries(confirmed).values()) {
                stop.throwIfCanceled();
                if (!index.remove(entry)) throw new OcrIndex.Stale();
            }
            OcrBatchStore.revoke(db,confirmed);
            index.generation();
            stop.throwIfCanceled();
            if (AppLockManager.needsUnlock(context)) throw new OcrBatchFiles.AuditUnavailable();
            db.setTransactionSuccessful();
            removed = true;
        } finally {
            db.endTransaction();
        }
    }

    private static String[] keys(Map<Long,?> rows) {
        String[] ids = new String[rows.size()];
        int i=0;
        for (long id : rows.keySet()) ids[i++] = Long.toString(id);
        return ids;
    }

    // Entry versions are monotonic. A failure or queued authorization can also exist
    // without an entry. Include the run token because resuming a job replaces it.
    record Revision(long version, long errorJob, String errorKey,
                    long job, String token, int sample, String key) {}

    static Map<Long,Revision> snapshot(SQLiteDatabase db, long[] ids, CancellationSignal stop) {
        String[] args = new String[ids.length];
        for (int i=0; i<ids.length; i++) args[i] = Long.toString(ids[i]);
        return snapshot(db,args,stop);
    }

    private static Map<Long,Revision> snapshot(SQLiteDatabase db, String[] ids, CancellationSignal stop) {
        String sql = "WITH wanted(id) AS (VALUES (" + BulkMetadataEdit.marks(ids.length).replace(",", "),(") + "))"
                + " SELECT w.id,e.version,f.job,f.source_key,i.job,j.token,i.sample,i.source_key"
                + " FROM wanted w LEFT JOIN ocr_entry e ON e.media_id=w.id"
                + " LEFT JOIN ocr_error f ON f.media_id=w.id"
                + " LEFT JOIN ocr_item i ON i.job=(SELECT MAX(id) FROM ocr_job)"
                + " AND i.sample IN (0,1) AND i.media_id=w.id"
                + " LEFT JOIN ocr_job j ON j.id=i.job";
        var result = new HashMap<Long,Revision>();
        try (var c = db.rawQuery(sql,ids,stop)) {
            while (c.moveToNext()) {
                if (result.put(c.getLong(0),new Revision(c.getLong(1),c.getLong(2),c.getString(3),
                        c.getLong(4),c.getString(5),c.getInt(6),c.getString(7))) != null)
                    throw new OcrIndex.Stale();
            }
        }
        if (result.size()!=ids.length) throw new OcrIndex.Stale();
        return result;
    }
}
