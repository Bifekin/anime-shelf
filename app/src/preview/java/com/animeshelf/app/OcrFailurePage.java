package com.animeshelf.app;

import android.content.Context;
import android.os.CancellationSignal;
import com.animeshelf.app.security.AppLockManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

/** A bounded, read-only page. Never pass a filename or list position to the retry worker. */
record OcrFailurePage(List<Row> rows, boolean hasNext) {
    private static final int SIZE = 20;
    private static final Row UNAVAILABLE = new Row(null,"图片暂不可用，请核对文件和权限");
    private record Source(long id, String key, String reason) {}
    record Row(Retry retry, String label) {}

    // The same media ID may already have failed in a different job, or point at a replaced file.
    record Retry(long id, String key, long job, String token, String stamp) {
        boolean current(Context context) {
            try {
                var media = AppDatabase.get(context).getMedia(id);
                if (!OcrAccess.eligible(media) || !key.equals(OcrIndex.key(media))
                        || !stamp.equals(OcrAccess.check(context,media).stamp())) return false;
                try (var c = OcrIndex.existing(context).db().rawQuery(
                        "SELECT 1 FROM ocr_error e JOIN ocr_job j ON j.id=e.job"
                        + " WHERE e.media_id=? AND e.source_key=? AND e.job=? AND j.token=?",
                        new String[]{Long.toString(id),key,Long.toString(job),token})) {
                    return c.moveToFirst() && !AppLockManager.needsUnlock(context);
                }
            } catch (IOException | RuntimeException unavailable) {
                return false;
            }
        }
    }

    static OcrFailurePage read(Context context, OcrBatchStore.Job job, int page, CancellationSignal signal) {
        signal.throwIfCanceled();
        if (page < 0) throw new IllegalArgumentException();
        var index = OcrIndex.existing(context);
        long revision = OcrLookup.revision();
        var errors = new ArrayList<Source>(SIZE);
        boolean more;
        // Close the index cursor before any external I/O. Row 21 is only a look-ahead.
        try (var c = index.db().rawQuery("SELECT e.media_id,e.source_key,e.reason FROM ocr_error e"
                + " JOIN ocr_job j ON j.id=e.job WHERE e.job=? AND j.token=?"
                + " ORDER BY e.media_id LIMIT " + (SIZE+1) + " OFFSET ?",
                new String[]{Long.toString(job.id()),job.token(),Long.toString((long)page*SIZE)},signal)) {
            while (errors.size()<SIZE && c.moveToNext()) {
                errors.add(new Source(c.getLong(0),c.getString(1),c.getString(2)));
            }
            more = errors.size()==SIZE && c.moveToNext();
        }
        if (errors.isEmpty()) return new OcrFailurePage(List.of(),false);

        var library = AppDatabase.get(context);
        var grants = new MappingReadAccess(context);
        var limited = new HashMap<Long,String>();
        var rows = new ArrayList<Row>(errors.size());
        String[] ids = new String[errors.size()];
        for (int i=0;i<ids.length;i++) ids[i]=Long.toString(errors.get(i).id());
        var members = new HashMap<Long,Models.MediaItem>();
        for (var media : library.rawMedia("SELECT m.* FROM media m WHERE m.id IN ("
                + BulkMetadataEdit.marks(ids.length) + ") AND " + OcrLookup.VISIBLE,ids,false)) {
            members.put(media.id,media);
        }
        for (Source error : errors) {
            signal.throwIfCanceled();
            var media = members.get(error.id());
            if (!OcrAccess.eligible(media) || !error.key().equals(OcrIndex.key(media))) {
                rows.add(UNAVAILABLE);
                continue;
            }
            try {
                var access = OcrAccess.check(context,media);
                if (!grants.fullyGranted(media.uri) && !media.uri.startsWith("file:")) limited.put(media.id,media.uri);
                var retry = new Retry(media.id,error.key(),job.id(),job.token(),access.stamp());
                rows.add(new Row(retry,media.name+"\n"+error.reason()+" · 点按重试"));
            } catch (IOException unavailable) {
                rows.add(UNAVAILABLE);
            }
        }

        // A partial grant may narrow during a later row's provider call with no flag change.
        var granted = grants.readable(limited,signal);
        var visible = new java.util.HashSet<Long>();
        try (var c=library.getReadableDatabase().rawQuery("SELECT m.id FROM media m WHERE m.id IN ("
                + BulkMetadataEdit.marks(ids.length) + ") AND " + OcrLookup.VISIBLE,ids,signal)) {
            while (c.moveToNext()) visible.add(c.getLong(0));
        }
        for (int i=0;i<rows.size();i++) {
            long id=errors.get(i).id();
            if (!visible.contains(id) || limited.containsKey(id) && !granted.contains(id))
                rows.set(i,UNAVAILABLE);
        }
        signal.throwIfCanceled();
        if (revision != OcrLookup.revision() || !grants.current() || AppLockManager.needsUnlock(context))
            throw new OcrIndex.Stale();
        return new OcrFailurePage(Collections.unmodifiableList(rows),more);
    }
}
