package com.animeshelf.app;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.system.Os;

import com.animeshelf.app.hidden.HiddenRepository;
import com.animeshelf.app.hidden.HiddenStore;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Publishes encoded files and keeps file identity, metadata and indexes in sync. */
final class ImageEditStorage {
    static final String EDIT = "EDIT_IMAGE";
    private static final String STAGE_PREFIX = ".animeshelf-edit-";
    private static final ThreadLocal<byte[]> COPY_BUFFER = ThreadLocal.withInitial(() -> new byte[256 * 1024]);

    record PendingCommit(Models.MediaItem item, long job, JSONObject data, String uri) {}

    // All accesses use SidecarManager.LOCK. After a process restart, these jobs are recoverable.
    private static final Set<Long> ACTIVE_BATCH_JOBS = new HashSet<>();

    static void requireNoActiveBatch() throws IOException {
        if (!ACTIVE_BATCH_JOBS.isEmpty()) throw new IOException("图片正在批量旋转，请完成后再还原图库");
    }

    static boolean heldForBatch(long job) {
        return ACTIVE_BATCH_JOBS.contains(job);
    }

    static void holdForBatch(PendingCommit pending) {
        ACTIVE_BATCH_JOBS.add(pending.job);
    }

    static void releaseBatch(List<PendingCommit> pending) {
        for (PendingCommit entry : pending) ACTIVE_BATCH_JOBS.remove(entry.job);
    }

    static Models.MediaItem requireCurrent(Context context, Models.MediaItem original, long epoch, String proof)
            throws Exception {
        List<Models.MediaItem> current = AppDatabase.get(context).rawMedia(
                "SELECT * FROM media WHERE id=? AND deleted=0", new String[]{Long.toString(original.id)}, false);
        Models.MediaItem item = requireCurrent(context, original, epoch, current.isEmpty() ? null : current.get(0));
        new FileOperations(context).requireSourceSnapshot(item, proof);
        return item;
    }

    static Models.MediaItem requireCurrent(Context context, Models.MediaItem original, long epoch,
                                           Models.MediaItem item) throws Exception {
        if (epoch != FileJobs.epoch(context) || item == null || item.offline || item.video
                || !Objects.equals(item.uri, original.uri) || !Objects.equals(item.path, original.path)
                || item.hidden != original.hidden)
            throw new IOException("源图片位置或图库已变化，请重新打开图片");
        AppDatabase db = AppDatabase.get(context);
        if (new SidecarManager(context, db).fileTaskPending(item.id)) {
            if (HiddenStore.protects(db.getReadableDatabase(), item.id))
                throw new IOException("图片的隐藏操作尚未完成");
            throw new IOException("图片有未完成的文件任务，请先恢复任务");
        }
        return item;
    }

    static StorageAccess.Ref sourceRef(Context context, Models.MediaItem item) throws Exception {
        if (item.hidden) {
            File file = new HiddenRepository(AppDatabase.get(context)).verifiedHiddenFile(item);
            return new StorageAccess.Ref(null, file);
        }
        StorageAccess storage = new StorageAccess(context);
        Uri uri = Uri.parse(item.uri);
        File file = "file".equals(uri.getScheme()) ? new File(uri.getPath())
                : item.path == null || item.path.isEmpty() ? null : new File(item.path);
        if (file != null && file.isFile() && !storage.requiresDirectoryGrant(file.getParentFile()))
            return storage.requireOrdinaryLocation(new StorageAccess.Ref(null, file), "源位置待核对");
        return storage.requireOrdinaryLocation(new StorageAccess.Ref(uri, null), "源位置待核对");
    }

    static File stage(Context context, StorageAccess.Ref overwrite) throws IOException {
        return stagingFile(context, overwrite, ".part");
    }

    static File documentBackup(Context context) throws IOException {
        return stagingFile(context, null, ".bak");
    }

    private static File stagingFile(Context context, StorageAccess.Ref overwrite, String suffix) throws IOException {
        File dir = overwrite != null && overwrite.file != null ? overwrite.file.getParentFile()
                : new File(context.getFilesDir(), "image-edit-staging");
        if (dir == null || !dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory())
            throw new IOException("无法创建图片编辑暂存目录");
        return File.createTempFile(STAGE_PREFIX, suffix, dir);
    }

    static void copy(InputStream input, OutputStream output, TaskUi.Progress progress) throws Exception {
        copy(input, output, true, progress);
    }

    static void copy(InputStream input, OutputStream output, boolean sync, TaskUi.Progress progress) throws Exception {
        if (output == null) throw new IOException("无法写入图片文件");
        transfer(input, output, sync, progress, null);
    }

    static String copyAndDigest(InputStream input, OutputStream output, boolean sync,
                                TaskUi.Progress progress) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        transfer(input, output, sync, progress, digest);
        return FileOperations.hex(digest.digest());
    }

    static String digest(InputStream input, TaskUi.Progress progress) throws Exception {
        return copyAndDigest(input, null, false, progress);
    }

    private static void transfer(InputStream input, OutputStream output, boolean sync,
                                 TaskUi.Progress progress, MessageDigest digest) throws Exception {
        if (input == null) throw new IOException("无法读取图片文件");
        byte[] buffer = Objects.requireNonNull(COPY_BUFFER.get());
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (progress != null) progress.check();
            if (output != null) output.write(buffer, 0, count);
            if (digest != null) digest.update(buffer, 0, count);
        }
        if (output != null) output.flush();
        if (sync && output instanceof FileOutputStream file) file.getFD().sync();
    }

    static PendingCommit journal(FileOperations files, Models.MediaItem item, ImageTransformEngine.PreparedEdit edit)
            throws Exception {
        StorageAccess.Ref target = edit.source().ref();
        File stage = edit.stage();
        long modified = target.file == null ? item.dateModified : target.file.lastModified();
        if (target.file != null && (modified <= 0 || !stage.setLastModified(modified)))
            throw new IOException("无法保留图片修改时间");

        JSONObject data = new JSONObject().put("uri", item.uri).put("path", item.path)
                .put("editTarget", target.token()).put("editStage", stage.getPath())
                .put("previousHash", edit.beforeHash()).put("hash", edit.afterHash()).put("bytes", stage.length())
                .put("width", edit.width()).put("height", edit.height()).put("modified", item.dateModified);
        if (edit.backup() != null) data.put("editBackup", edit.backup().getPath());
        long job = files.journal(item.id, EDIT, target, target, data);
        return new PendingCommit(item, job, data, item.uri);
    }

    static void publish(Context context, FileOperations files, PendingCommit pending,
                           ImageTransformEngine.PreparedEdit edit) throws Exception {
        try {
            files.requireSourceSnapshot(pending.item, edit.source().proof());
        } catch (Exception stale) {
            files.state(pending.job, "ROLLED_BACK");
            throw stale;
        }
        StorageAccess.Ref target = edit.source().ref();
        try {
            if (target.file != null) {
                Files.move(edit.stage().toPath(), target.file.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } else {
                writeDocument(context, target.uri, edit.stage());
                if (!edit.afterHash().equals(files.digest(target))) throw new IOException("无法校验文档写入");
            }
        } catch (Exception failure) {
            try {
                if (resolvePublication(context, files, pending)) return;
            } catch (Exception recovery) {
                failure.addSuppressed(recovery);
                throw new UnresolvedEdit(failure);
            }
            throw failure;
        }
    }

    static final class UnresolvedEdit extends IOException {
        UnresolvedEdit(Exception cause) {
            super("编辑任务待恢复，原始数据已保留供核对", cause);
        }
    }

    private static void writeDocument(Context context, Uri uri, File from) throws Exception {
        ParcelFileDescriptor fd = null;
        try {
            fd = context.getContentResolver().openFileDescriptor(uri, "rw");
            if (fd != null) {
                Os.lseek(fd.getFileDescriptor(), 0, android.system.OsConstants.SEEK_SET);
                Os.ftruncate(fd.getFileDescriptor(), 0);
            }
        } catch (IOException | android.system.ErrnoException | UnsupportedOperationException unavailable) {
            if (fd != null) fd.close();
            fd = null;
        }
        if (fd != null) {
            try (InputStream input = new FileInputStream(from);
                 OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(fd)) {
                copy(input, output, null);
            }
        } else {
            try (InputStream input = new FileInputStream(from);
                 OutputStream output = context.getContentResolver().openOutputStream(uri, "rwt")) {
                copy(input, output, null);
            }
        }
    }

    static void recover(Context context, FileOperations files, long mediaId, long job, JSONObject data) throws Exception {
        Models.MediaItem item = AppDatabase.get(context).getMedia(mediaId);
        if (item == null || !Objects.equals(item.uri, data.getString("uri"))
                || !Objects.equals(item.path, data.getString("path")))
            throw new IOException("图片位置已变化，请核对编辑暂存文件");
        PendingCommit pending = new PendingCommit(item, job, data, item.uri);
        boolean published = resolvePublication(context, files, pending);
        if (published) {
            commitBatch(files, List.of(pending));
            notifyChanged(context, List.of(item.uri));
        }
        removeStageUnlessJournaled(context, new File(data.getString("editStage")));
        if (data.has("editBackup")) removeStageUnlessJournaled(context, new File(data.getString("editBackup")));
    }

    private static boolean resolvePublication(Context context, FileOperations files, PendingCommit pending) throws Exception {
        JSONObject data = pending.data;
        StorageAccess.Ref target = files.storage.fromToken(data.getString("editTarget"));
        String current = files.digest(target);
        String after = data.getString("hash"), before = data.getString("previousHash");
        if (current.equals(after) && !current.equals(before)) return true;
        if (!current.equals(before)) {
            File staged = new File(data.getString("editStage"));
            File backup = data.has("editBackup") ? new File(data.getString("editBackup")) : null;
            if (target.file != null || backup == null
                    || !before.equals(files.digest(new StorageAccess.Ref(null, backup)))
                    || !after.equals(files.digest(new StorageAccess.Ref(null, staged)))
                    || !isPrefix(files, target, staged))
                throw new IOException("图片包含任务之外的修改，已保留暂存文件和原始副本");
            writeDocument(context, target.uri, backup);
            if (!before.equals(files.digest(target))) throw new IOException("无法核对恢复后的图片");
        }
        files.state(pending.job, "ROLLED_BACK");
        return false;
    }

    private static boolean isPrefix(FileOperations files, StorageAccess.Ref target, File stage) throws Exception {
        try (InputStream raw = files.input(target); InputStream saved = new FileInputStream(stage)) {
            if (raw == null) return false;
            java.io.BufferedInputStream current = new java.io.BufferedInputStream(raw);
            java.io.BufferedInputStream expected = new java.io.BufferedInputStream(saved);
            int value;
            while ((value = current.read()) != -1) if (value != expected.read()) return false;
            return true;
        }
    }

    static void rollBackUnattempted(FileOperations files, List<PendingCommit> pending) {
        if (!pending.isEmpty()) updateJobs(files.db.getWritableDatabase(), pending, "ROLLED_BACK");
    }

    private static int updateJobs(SQLiteDatabase sql, List<PendingCommit> pending, String state) {
        String[] ids = pending.stream().map(entry -> Long.toString(entry.job)).toArray(String[]::new);
        ContentValues values = new ContentValues();
        values.put("status", state);
        int updated = sql.update("file_journal", values,
                "status='STAGING' AND id IN (" + BulkMetadataEdit.marks(ids.length) + ")", ids);
        FileOperations.journalGeneration++;
        return updated;
    }

    static void commitBatch(FileOperations files, List<PendingCommit> batch) throws Exception {
        if (batch.isEmpty()) return;
        SQLiteDatabase sql = files.db.getWritableDatabase();
        HiddenRepository hidden = new HiddenRepository(files.db);
        String[] mediaIds = new String[batch.size()];
        sql.beginTransactionNonExclusive();
        try (SQLiteStatement update = sql.compileStatement(
                "UPDATE media SET size=?,width=?,height=?,date_modified=?,hash=? WHERE id=? AND deleted=0 AND uri=?")) {
            for (int i = 0; i < batch.size(); i++) {
                PendingCommit entry = batch.get(i);
                JSONObject data = entry.data;
                update.bindLong(1, data.getLong("bytes"));
                update.bindLong(2, data.getInt("width"));
                update.bindLong(3, data.getInt("height"));
                update.bindLong(4, data.getLong("modified"));
                update.bindString(5, data.getString("hash"));
                update.bindLong(6, entry.item.id);
                update.bindString(7, entry.uri);
                if (update.executeUpdateDelete() != 1) throw new IOException("图库记录已变化");
                if (entry.item.hidden) hidden.refreshEditedIdentity(sql, entry.item);
                mediaIds[i] = Long.toString(entry.item.id);
            }
            clearDerived(sql, mediaIds);
            if (updateJobs(sql, batch, "COMPLETE") != batch.size()) throw new IOException("编辑任务记录已变化");
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
    }

    static void notifyChanged(Context context, Collection<String> uris) {
        if (uris.isEmpty()) return;
        if (BuildConfig.IMAGE_SEARCH) ImageSearchIndex.notifyVectorCacheDirty();
        try {
            ThumbnailLoader.invalidate(context, uris);
        } catch (Exception failure) {
            android.util.Log.w("AnimeShelf", "Thumbnail cache invalidation failed", failure);
        }
        changed(context);
    }

    private static void clearDerived(SQLiteDatabase sql, String[] ids) {
        String marks = BulkMetadataEdit.marks(ids.length);
        String byMedia = "media_id IN (" + marks + ")";
        sql.delete("duplicate_checks", byMedia, ids);
        if (BuildConfig.AUTO_TAG) {
            for (AssistEngine engine : AssistEngine.values()) sql.delete(engine.table, byMedia, ids);
            sql.delete("autotag_embedding", byMedia, ids);
        }
        if (BuildConfig.IMAGE_SEARCH) {
            sql.delete("image_search_features", byMedia, ids);
            String[] members = new String[ids.length * 2];
            System.arraycopy(ids, 0, members, 0, ids.length);
            System.arraycopy(ids, 0, members, ids.length, ids.length);
            sql.delete("similar_image_members", byMedia + " OR leader IN (" + marks + ")", members);
        }
    }

    static Models.MediaItem saveCopy(Context context, FileOperations files, Models.MediaItem item,
                                     File stage, int width, int height, ImageTransformEngine.Format format,
                                     boolean keepHidden, String operation, TaskUi.Progress progress) throws Exception {
        AppDatabase db = AppDatabase.get(context);
        StorageAccess storage = files.storage;
        HiddenRepository hidden = new HiddenRepository(db);
        StorageAccess.Ref dir;
        if (item.hidden) {
            File original = hidden.originalDirectory(item);
            if (!keepHidden && !original.isDirectory() && !original.mkdirs() && !original.isDirectory())
                throw new IOException("无法创建原文件夹");
            dir = new StorageAccess.Ref(null, original);
        } else {
            dir = storage.requireOrdinaryLocation(storage.writableDirectory(item), "请选择图库文件夹");
        }
        Map<String, StorageAccess.Ref> names = dir.file == null || dir.file.isDirectory() ? storage.list(dir) : Map.of();
        String stem = SidecarManager.baseName(item.name) + "." + operation + "-"
                + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        String name = availableName(db, dir, names, stem, format.extension);
        String sidecarName = SidecarManager.baseName(name) + ".xmp";
        StorageAccess.Ref existing = new SidecarManager(context, db).findSidecar(item);
        byte[] previous = existing == null ? null : storage.read(existing, 16 * 1024 * 1024);
        List<String> tags = new ArrayList<>();
        for (Models.Tag tag : db.getTagsForMedia(item.id)) tags.add(tag.name);
        byte[] xmp = XmpCodec.write(previous, tags, item.rating, item.favorite);
        String digest = files.digest(new StorageAccess.Ref(null, stage));
        progress.check();

        if (item.hidden && keepHidden) {
            File logical = new File(dir.file, name);
            Models.MediaItem next = files.location(item, dir, new StorageAccess.Ref(null, logical), name);
            fill(next, stage, width, height, format, digest);
            hidden.createEditedCopy(item, next, stage, xmp);
            changed(context);
            return db.getMedia(next.id);
        }

        StorageAccess.Ref image = storage.create(dir, name, format.mime), sidecar = null;
        try {
            try (InputStream in = new FileInputStream(stage); OutputStream out = files.output(image)) {
                copy(in, out, progress);
            }
            if (!digest.equals(files.digest(image))) throw new IOException("无法校验副本");
            sidecar = storage.save(dir, sidecarName, null, xmp);
            progress.check();
            Models.MediaItem next = files.location(item, dir, image, name);
            fill(next, stage, width, height, format, digest);
            if (image.modified() > 0) next.dateModified = image.modified();
            SQLiteDatabase sql = db.getWritableDatabase();
            sql.beginTransactionNonExclusive();
            try {
                next.id = db.upsertMedia(next);
                sql.execSQL("UPDATE media SET hash=? WHERE id=?", new Object[]{digest, next.id});
                if (!new SidecarManager(context, db).importSidecar(next, true))
                    throw new IOException("无法写入副本标注");
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }
            changed(context);
            return db.getMedia(next.id);
        } catch (Exception failure) {
            if (sidecar != null) removeCopyMember(storage, sidecar, failure);
            removeCopyMember(storage, image, failure);
            throw failure;
        }
    }

    private static String availableName(AppDatabase db, StorageAccess.Ref dir, Map<String,StorageAccess.Ref> names,
                                        String stem, String extension) throws IOException {
        for (int suffix = 0; suffix < 10000; suffix++) {
            String base = suffix == 0 ? stem : stem + "-" + suffix;
            String name = base + "." + extension;
            if (StorageAccess.named(names, name) != null || StorageAccess.named(names, base + ".xmp") != null)
                continue;
            if (dir.file == null || !HiddenMediaIntegration.catalogOwnsTarget(db.getReadableDatabase(), 0, new File(dir.file, name)))
                return name;
        }
        throw new IOException("目标目录没有可用的副本名称");
    }

    private static void fill(Models.MediaItem next, File stage, int width, int height,
                             ImageTransformEngine.Format format, String digest) {
        next.mime = format.mime;
        next.size = stage.length();
        next.width = width;
        next.height = height;
        next.dateAdded = System.currentTimeMillis();
        next.dateModified = next.dateAdded;
        next.hash = digest;
    }

    static void removeStageUnlessJournaled(Context context, File stage) {
        if (stage == null || !stage.getName().startsWith(STAGE_PREFIX) || !stage.isFile()) return;
        try (Cursor cursor = AppDatabase.get(context).getReadableDatabase().rawQuery(
                "SELECT 1 FROM file_journal WHERE operation=? AND status='STAGING' AND instr(payload,?)>0 LIMIT 1",
                new String[]{EDIT, stage.getName()})) {
            if (!cursor.moveToFirst()) Files.deleteIfExists(stage.toPath());
        } catch (Exception failure) {
            android.util.Log.w("AnimeShelf", "Could not remove image edit staging file", failure);
        }
    }

    private static void removeCopyMember(StorageAccess storage, StorageAccess.Ref ref, Exception failure) {
        try { storage.delete(ref); }
        catch (Exception cleanup) { failure.addSuppressed(cleanup); }
    }

    private static void changed(Context context) {
        context.sendBroadcast(new Intent(context.getPackageName() + ".FILES_CHANGED").setPackage(context.getPackageName()));
    }

    private ImageEditStorage() {}
}
