package com.animeshelf.app;

import android.content.Context;
import android.database.DatabaseUtils;
import android.os.CancellationSignal;
import com.animeshelf.app.Models.MediaItem;

import java.io.IOException;
import java.util.*;

/** A preview of one explicit scope. Holding IDs and compact versions avoids retaining MediaItems. */
final class OcrBatchPlan {
    enum Mode { FILL, RETRY, REPLACE }
    record Scope(String selection, String folder, long album, boolean all) {
        String type() { return selection != null ? "多选" : folder != null ? "文件夹" : album > 0 ? "普通相册" : "全部图片"; }

        LibraryQuery query() {
            if ((selection == null ? 0 : 1) + (folder == null ? 0 : 1) + (album > 0 ? 1 : 0) + (all ? 1 : 0) != 1)
                throw new IllegalArgumentException("请重新选择图片范围");
            var query = new LibraryQuery();
            if (folder != null) {
                if (folder.isEmpty()) throw new IllegalArgumentException("请重新选择文件夹");
                query.mode = "folder";
                query.folder = folder;
                query.descendants = true;
            } else if (album > 0) {
                query.mode = "album";
                query.id = album;
            }
            return query;
        }
    }
    record Row(long id, String key, boolean cached, boolean failed, int folder, long size) {
        boolean include(Mode mode) {
            return switch (mode) {
                case FILL -> !cached && !failed;
                case RETRY -> failed;
                case REPLACE -> true;
            };
        }
    }

    static final int PAGE = 256;
    final Scope scope;
    final String revision;
    final long epoch;
    final String generation;
    final List<Row> rows = new ArrayList<>();
    int excluded, text, empty, failed, failedWithCache, missing, japanese, low;
    private OcrBatchPlan(Scope scope, AppDatabase library, OcrIndex cache) {
        this.scope = scope;
        revision = BrowseIndexCache.revision(library);
        epoch = library.fileEpoch();
        generation = cache == null ? null : cache.generation();
    }
    int count(Mode mode) {
        return switch (mode) {
            case FILL -> missing;
            case RETRY -> failed;
            case REPLACE -> rows.size();
        };
    }

    void check(AppDatabase library, OcrIndex cache) {
        if (epoch != library.fileEpoch() || !revision.equals(BrowseIndexCache.revision(library))
                || generation != null && !generation.equals(cache.generation()))
            throw new IllegalStateException("图片范围已变化，请重新核对");
    }

    static OcrBatchPlan read(Context context, Scope scope, CancellationSignal signal) throws IOException {
        signal.throwIfCanceled();
        OcrLookup.drain(context,signal);
        return readAfterDrain(context,scope,signal);
    }

    // The task page already drains before its permission audit and history snapshot.
    static OcrBatchPlan readAfterDrain(Context context, Scope scope, CancellationSignal signal) throws IOException {
        signal.throwIfCanceled();
        LibraryQuery query = scope.query();
        AppDatabase library = AppDatabase.get(context);
        OcrIndex cache = OcrIndex.exists(context) ? OcrIndex.existing(context) : null;
        OcrBatchPlan plan = new OcrBatchPlan(scope, library, cache);
        if (scope.album > 0) {
            var album = AlbumRules.definition(library, scope.album);
            if (album == null || album.smart) throw new IllegalArgumentException("请选择普通相册");
        }
        long[] picks = null;
        if (scope.selection != null) {
            long[] selection = SelectionStore.readArray(context, scope.selection);
            signal.throwIfCanceled();
            Arrays.sort(selection);
            int used = 0;
            for (long id : selection)
                if (id > 0 && (used == 0 || selection[used-1] != id)) selection[used++] = id;
            if (used == 0) throw new IOException("选择已失效，请返回图库重选");
            picks = used == selection.length ? selection : Arrays.copyOf(selection, used);
            plan.excluded = used;
        }
        var access = new MappingReadAccess(context);
        var where = query.where(library);
        boolean hasErrors = cache != null && DatabaseUtils.longForQuery(cache.db(),
                "SELECT EXISTS(SELECT 1 FROM ocr_error)", null) != 0;
        long last = 0;
        for (int at = 0; picks == null || at < picks.length; at += PAGE) {
            signal.throwIfCanceled();
            List<String> args = new ArrayList<>(where.args);
            String window;
            if (picks == null) {
                window = "m.id>?";
                args.add(Long.toString(last));
            } else {
                int n = Math.min(PAGE, picks.length - at);
                window = "m.id IN (" + BulkMetadataEdit.marks(n) + ")";
                for (int j=0; j<n; j++) args.add(Long.toString(picks[at+j]));
            }
            String sql = "SELECT m.id,m.uri,m.path,m.name,m.mime,m.size,m.date_modified,m.relative_path,m.is_video"
                    + " FROM media m WHERE (" + where.where + ") AND " + window
                    + " AND m.hidden=0 AND NOT EXISTS (SELECT 1 FROM hidden_records WHERE media_id=m.id)"
                    + " AND NOT EXISTS (SELECT 1 FROM file_journal WHERE media_id=m.id AND "
                    + FileOperations.RECOVERABLE + ") ORDER BY m.id LIMIT " + PAGE;
            var batch = new ArrayList<MediaItem>(PAGE);
            try (var cursor = library.getReadableDatabase().rawQuery(sql, args.toArray(new String[0]), signal)) {
                while (cursor.moveToNext()) {
                    var item = new MediaItem();
                    item.id = cursor.getLong(0);
                    item.uri = cursor.getString(1);
                    item.path = cursor.getString(2);
                    item.name = cursor.getString(3);
                    item.mime = cursor.getString(4);
                    item.size = cursor.getLong(5);
                    item.dateModified = cursor.getLong(6);
                    item.relativePath = cursor.getString(7);
                    item.video = cursor.getInt(8)!=0;
                    batch.add(item);
                }
            }
            // accept() drops unsupported and denied rows in place. Even an entirely
            // filtered SQL page must advance to the next ID in the requested scope.
            int fetched = batch.size();
            if (picks == null) plan.excluded += fetched;
            if (fetched > 0) last = batch.get(fetched-1).id;
            plan.accept(batch, access, cache, hasErrors, signal);
            if (picks == null && fetched < PAGE) break;
        }
        signal.throwIfCanceled();
        if (!access.current()) throw new IllegalStateException("图片权限已变化");
        plan.check(library, cache);
        return plan;
    }

    private void accept(List<MediaItem> batch, MappingReadAccess access, OcrIndex cache, boolean hasErrors,
                        CancellationSignal stop) {
        stop.throwIfCanceled();
        if (!access.current()) throw new IllegalStateException("图片权限已变化");
        batch.removeIf(item -> !OcrAccess.eligible(item));
        Map<Long,String> uris = new HashMap<>();
        for (var item : batch) if (!access.fullyGranted(item.uri)) uris.put(item.id,item.uri);
        if (!uris.isEmpty()) {
            Set<Long> allowed = access.readableStrict(uris, stop);
            batch.removeIf(item -> uris.containsKey(item.id) && !allowed.contains(item.id));
        }
        if (batch.isEmpty()) return;
        // All three inputs are ordered by media ID. Planning does not need file
        // stamps or a separate Entry and hash-map allocation for every hit.
        String[] args = new String[batch.size()];
        for (int i=0; i<args.length; i++) args[i] = Long.toString(batch.get(i).id);
        String window = " WHERE media_id IN (" + BulkMetadataEdit.marks(args.length) + ") ORDER BY media_id";
        try (var saved = cache == null ? null : cache.db().rawQuery(
                "SELECT media_id,source_key,japanese,low,empty FROM ocr_entry" + window,args,stop);
             var errors = !hasErrors ? null : cache.db().rawQuery(
                     "SELECT media_id,source_key FROM ocr_error" + window,args,stop)) {
            boolean entry = saved != null && saved.moveToNext();
            boolean error = errors != null && errors.moveToNext();
            for (MediaItem item : batch) {
                stop.throwIfCanceled();
                String key = OcrIndex.key(item);
                boolean found = entry && saved.getLong(0) == item.id;
                boolean issue = error && errors.getLong(0) == item.id;
                boolean valid = found && key.equals(saved.getString(1));
                boolean retry = issue && key.equals(errors.getString(1));
                if (valid) {
                    if (saved.getInt(4)!=0) empty++; else text++;
                    if (saved.getInt(2)!=0) japanese++;
                    if (saved.getInt(3)!=0) low++;
                    if (retry) failedWithCache++;
                } else if (!retry) missing++;
                if (retry) failed++;
                if (found) entry = saved.moveToNext();
                if (issue) error = errors.moveToNext();
                excluded--;
                rows.add(new Row(item.id, key, valid, retry, Objects.hashCode(item.relativePath), item.size));
            }
        }
    }

    /** Sample evenly through folders and file sizes. Never sample an already processed item. */
    static Set<Long> trial(List<Row> rows) {
        var candidates = new ArrayList<Row>();
        for (Row row : rows) if (row.include(Mode.FILL)) candidates.add(row);
        candidates.sort(Comparator.comparingInt(Row::folder).thenComparingLong(Row::size).thenComparingLong(Row::id));
        var result = new HashSet<Long>();
        int n = Math.min(100, candidates.size());
        for (int i=0; i<n; i++) result.add(candidates.get((int)((2L*i+1)*candidates.size()/(2L*n))).id);
        return result;
    }
}
