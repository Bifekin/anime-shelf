package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.provider.MediaStore;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.hidden.HiddenStorage;
import com.animeshelf.app.security.AppLockManager;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/** One explicit OCR visit. Never use a stack representative, cached grant or thumbnail as proof. */
final class OcrAccess {
    private static final String CHANGED = "图片或可见范围已变化，请重新打开图片";
    private static final String DENIED = "读取权限已变化，请重新授权后打开图片";
    private static final String READ_FAILED = "无法核实原图，请检查文件和读取权限";

    // A detached item: the viewer may replace or update its MediaItem while a task is running.
    final MediaItem source;
    private final MappingReadAccess grants;
    private final long epoch;
    private final Stamp initial;

    private record Stamp(long device, long inode, long bytes, long seconds, long nanos,
                         long changedSeconds, long changedNanos, long generation) {}

    static boolean eligible(MediaItem item) {
        if (item == null || item.id <= 0 || item.video || item.hidden || item.offline
                || item.uri == null || item.size <= 0 || item.dateModified <= 0) return false;
        if (!"image/jpeg".equalsIgnoreCase(item.mime) && !"image/jpg".equalsIgnoreCase(item.mime)
                && !"image/png".equalsIgnoreCase(item.mime) && !"image/webp".equalsIgnoreCase(item.mime))
            return false;
        return item.uri.startsWith("file:") || item.uri.startsWith("content://media/")
                || item.uri.startsWith("content://") && item.uri.contains("/tree/");
    }

    // A background gallery refresh can reconstruct an unchanged row while details are open.
    static boolean sameVersion(MediaItem shown, MediaItem captured) {
        return eligible(shown) && shown.id == captured.id && shown.size == captured.size
                && shown.dateModified == captured.dateModified && shown.uri.equals(captured.uri)
                && shown.name.equals(captured.name) && shown.path.equals(captured.path)
                && shown.mime.equals(captured.mime);
    }

    static OcrAccess check(Context context, MediaItem item) throws IOException {
        if (!eligible(item)) throw new IOException(CHANGED);
        try {
            return new OcrAccess(context.getApplicationContext(), item);
        } catch (RuntimeException unavailable) {
            throw new IOException(READ_FAILED);
        }
    }

    private OcrAccess(Context context, MediaItem item) throws IOException {
        source = new MediaItem();
        source.id = item.id;
        source.uri = item.uri;
        source.name = item.name;
        source.path = item.path;
        source.relativePath = item.relativePath;
        source.volume = item.volume;
        source.mime = item.mime;
        source.size = item.size;
        source.dateModified = item.dateModified;
        source.width = item.width;
        source.height = item.height;
        epoch = AppDatabase.get(context).fileEpoch();
        grants = new MappingReadAccess(context);
        initial = verify(context);
    }

    void recheck(Context context) throws IOException {
        if (!initial.equals(verify(context))) throw new IOException(CHANGED);
    }

    String stamp() { return encode(initial); }
    enum State { VALID, INVALID, UNAVAILABLE }

    // The page has checked gallery visibility and grants. A failed read is never
    // evidence of a different original: hide both failure states, purge only INVALID.
    static State probe(Context context, MediaItem item, String expected, MediaRow row, CancellationSignal stop) {
        stop.throwIfCanceled();
        try {
            Stamp actual = inspect(context, item, row, stop);
            stop.throwIfCanceled();
            return expected.equals(encode(actual)) ? State.VALID : State.INVALID;
        } catch (OperationCanceledException cancelled) {
            throw cancelled;
        } catch (AccessFailure | StorageAccess.HiddenDestination changed) {
            return State.INVALID;
        } catch (Exception unavailable) {
            stop.throwIfCanceled();
            return State.UNAVAILABLE;
        }
    }
    private static String encode(Stamp s) {
        return s.device + ":" + s.inode + ":" + s.bytes + ":" + s.seconds + ":" + s.nanos
                + ":" + s.changedSeconds + ":" + s.changedNanos + ":" + s.generation;
    }

    /** Check the descriptor the decoder actually opened, before it reads any bytes. */
    void requireSameFile(FileDescriptor descriptor) throws IOException {
        try {
            if (!initial.equals(stamp(Os.fstat(descriptor), initial.generation)))
                throw new IOException(CHANGED);
        } catch (ErrnoException | RuntimeException unavailable) {
            throw new IOException(READ_FAILED);
        }
    }

    private static Stamp stamp(StructStat file, long generation) {
        return new Stamp(file.st_dev, file.st_ino, file.st_size, file.st_mtim.tv_sec, file.st_mtim.tv_nsec,
                file.st_ctim.tv_sec, file.st_ctim.tv_nsec, generation);
    }

    private Stamp verify(Context context) throws IOException {
        try {
            AppDatabase db = AppDatabase.get(context);
            if (AppLockManager.needsUnlock(context) || db.fileEpoch() != epoch || !live(db)
                    || OcrLookup.revoked(db, source.id))
                throw new AccessFailure(CHANGED);
            // A selected-photo grant can change its subset without changing permission flags.
            if (!grants.readable(Map.of(source.id, source.uri)).contains(source.id))
                throw new AccessFailure(DENIED);
            return inspect(context, source, null, null);
        } catch (AccessFailure safe) {
            throw safe;
        } catch (SecurityException denied) {
            throw new IOException(DENIED);
        } catch (Exception unavailable) {
            // Provider errors can contain private document names and paths.
            throw new IOException(READ_FAILED);
        }
    }

    private static Stamp inspect(Context context, MediaItem source, MediaRow row, CancellationSignal stop)
            throws Exception {
        Uri uri = Uri.parse(source.uri);
        File path = new File(source.path);
        if (HiddenStorage.isHiddenPath(path) || TrashPurger.trashPath(path.getCanonicalPath())
                || HiddenStorage.isHiddenRelativePath(source.relativePath)
                || new File(path.getParentFile(), VaultRepository.HEADER).exists())
            throw new AccessFailure(CHANGED);
        StructStat file;
        long generation = 0;
        if ("file".equals(uri.getScheme())) {
            if (!path.equals(new File(uri.getPath()))) throw new AccessFailure(CHANGED);
            file = Os.lstat(path.getPath());
        } else {
            if (MediaStore.AUTHORITY.equals(uri.getAuthority())) {
                if (row == null) {
                    var fields = columns();
                    try (var c = context.getContentResolver().query(uri, fields, null, null, null, stop)) {
                        if (c == null || !java.util.Arrays.equals(fields,c.getColumnNames()) || !c.moveToFirst())
                            throw new IOException(READ_FAILED);
                        row = mediaRow(c);
                    }
                }
                if (row.trashed) throw new AccessFailure(CHANGED);
                if (row.pending) throw new IOException(READ_FAILED);
                if (!source.name.equals(row.name) || !source.relativePath.equals(row.folder))
                    throw new AccessFailure(CHANGED);
                generation = row.generation;
            } else {
                new StorageAccess(context).requireOrdinaryLocation(new StorageAccess.Ref(uri, null), CHANGED);
            }
            // Batched MediaStore metadata cannot prove the identity of an opened descriptor.
            try (var fd = context.getContentResolver().openFileDescriptor(uri, "r", stop)) {
                if (fd == null) throw new IOException(READ_FAILED);
                file = Os.fstat(fd.getFileDescriptor());
            }
        }
        if (!OsConstants.S_ISREG(file.st_mode) || file.st_ino == 0) throw new IOException(READ_FAILED);
        // MediaStore can round to seconds. Pin the exact descriptor times and inode from here on.
        if (file.st_size != source.size || file.st_mtim.tv_sec != source.dateModified / 1000
                || source.dateModified % 1000 != 0 && file.st_mtim.tv_nsec / 1_000_000 != source.dateModified % 1000)
            throw new AccessFailure(CHANGED);
        return stamp(file, generation);
    }

    private boolean live(AppDatabase db) {
        // Even when "show hidden" is on, neither hidden items nor in-flight moves are eligible.
        try (var row = db.getReadableDatabase().rawQuery(
                "SELECT 1 FROM media m WHERE m.id=? AND m.uri=? AND m.path=? AND m.name=?"
                        + " AND m.mime=? AND m.size=? AND m.date_modified=?"
                        + " AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0 AND m.is_video=0"
                        + " AND NOT EXISTS(SELECT 1 FROM hidden_records WHERE media_id=m.id)"
                        + " AND NOT EXISTS(SELECT 1 FROM file_journal WHERE media_id=m.id AND "
                        + FileOperations.RECOVERABLE + ")",
                new String[]{Long.toString(source.id), source.uri, source.path, source.name, source.mime,
                        Long.toString(source.size), Long.toString(source.dateModified)})) {
            return row.moveToFirst();
        }
    }

    record MediaRow(String name, String folder, boolean pending, boolean trashed, long generation) {}

    private static String[] columns() {
        return Build.VERSION.SDK_INT >= 30
                ? new String[]{"_display_name", "relative_path", "is_pending", "is_trashed", "generation_modified"}
                : new String[]{"_display_name", "relative_path", "is_pending"};
    }

    private static MediaRow mediaRow(Cursor row) throws IOException {
        boolean modern = Build.VERSION.SDK_INT >= 30;
        if (row.isNull(0) || row.isNull(2) || modern && (row.isNull(3) || row.isNull(4)))
            throw new IOException(READ_FAILED);
        return new MediaRow(row.getString(0), row.isNull(1) ? "" : row.getString(1),
                row.getInt(2) != 0, modern && row.getInt(3) != 0, modern ? row.getLong(4) : 0);
    }

    // Page-local only. Group by collection as _id is a provider ID, not a gallery ID.
    // Unsupported or incomplete projections fall back to the original point check.
    static Map<String,MediaRow> metadata(Context context, Collection<MediaItem> items,
                                         MappingReadAccess grants, CancellationSignal stop) {
        if (items.size() < 2) return Map.of();
        Map<String,Map<String,String>> groups = new HashMap<>();
        for (var item : items) {
            if (!grants.fullyGranted(item.uri)) continue;
            int slash = item.uri.lastIndexOf('/');
            groups.computeIfAbsent(item.uri.substring(0,slash), k -> new HashMap<>())
                    .put(item.uri.substring(slash+1), item.uri);
        }
        if (groups.isEmpty()) return Map.of();
        String[] fields = columns();
        String[] projection = java.util.Arrays.copyOf(fields,fields.length+1);
        projection[fields.length] = "_id";
        Map<String,MediaRow> rows = new HashMap<>();
        for (var group : groups.entrySet()) {
            stop.throwIfCanceled();
            var ids = group.getValue();
            if (ids.size() < 2) continue;
            var page = new HashMap<String,MediaRow>();
            String where = "_id IN (" + BulkMetadataEdit.marks(ids.size()) + ")";
            try (var c = context.getContentResolver().query(Uri.parse(group.getKey()), projection,
                    where, ids.keySet().toArray(new String[0]), null, stop)) {
                if (c == null || !java.util.Arrays.equals(projection,c.getColumnNames())) continue;
                while (c.moveToNext()) {
                    stop.throwIfCanceled();
                    String uri = ids.get(c.getString(fields.length));
                    if (uri == null || page.put(uri,mediaRow(c)) != null) throw new IOException(READ_FAILED);
                }
                rows.putAll(page);
            } catch (OperationCanceledException cancelled) {
                throw cancelled;
            } catch (IOException | RuntimeException unavailable) {
                stop.throwIfCanceled();
            }
        }
        return rows;
    }

    private static final class AccessFailure extends IOException {
        AccessFailure(String message) { super(message); }
    }
}
