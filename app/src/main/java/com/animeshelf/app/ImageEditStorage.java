package com.animeshelf.app;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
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
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Publishes encoded files and keeps file identity, metadata and indexes in sync. */
final class ImageEditStorage {
    static final String EDIT = "EDIT_IMAGE";
    private static final String STAGE_PREFIX = ".animeshelf-edit-";

    static Models.MediaItem requireCurrent(Context context, Models.MediaItem original, long epoch, String proof) throws Exception {
        AppDatabase db = AppDatabase.get(context);
        Models.MediaItem item = db.getMedia(original.id);
        if (epoch != FileJobs.epoch(context) || item == null || db.mediaState(original.id) != 0
                || item.offline || item.video || !Objects.equals(item.uri, original.uri)
                || !Objects.equals(item.path, original.path) || item.hidden != original.hidden)
            throw new IOException("源图片位置或图库已变化，请重新打开图片");
        if (HiddenStore.protects(db.getReadableDatabase(), item.id))
            throw new IOException("图片的隐藏操作尚未完成");
        if (new SidecarManager(context, db).fileTaskPending(item.id))
            throw new IOException("图片有未完成的文件任务，请先恢复任务");
        new FileOperations(context).requireSourceSnapshot(item, proof);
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
        File dir = overwrite != null && overwrite.file != null ? overwrite.file.getParentFile()
                : new File(context.getFilesDir(), "image-edit-staging");
        if (dir == null || !dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory())
            throw new IOException("无法创建图片编辑暂存目录");
        return File.createTempFile(STAGE_PREFIX, ".part", dir);
    }

    static void copy(InputStream input, OutputStream output, TaskUi.Progress progress) throws Exception {
        if (input == null || output == null) throw new IOException("无法读写图片文件");
        byte[] buffer = new byte[256 * 1024];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (progress != null) progress.check();
            output.write(buffer, 0, count);
        }
        output.flush();
        if (output instanceof FileOutputStream file) file.getFD().sync();
    }

    static Models.MediaItem replace(Context context, FileOperations files, Models.MediaItem item,
                                    StorageAccess.Ref target, File stage, int width, int height,
                                    String proof, TaskUi.Progress progress) throws Exception {
        AppDatabase db = AppDatabase.get(context);
        StorageAccess.Ref staged = new StorageAccess.Ref(null, stage);
        String before = files.digest(target), after = files.digest(staged);
        long modified = target.file == null ? item.dateModified : target.file.lastModified();
        if (target.file != null && (modified <= 0 || !stage.setLastModified(modified)))
            throw new IOException("无法保留图片修改时间");

        File backup = null;
        try {
            if (target.file == null) {
                backup = stage(context, null);
                try (InputStream input = files.input(target); FileOutputStream output = new FileOutputStream(backup)) {
                    copy(input, output, progress);
                }
                if (!before.equals(files.digest(new StorageAccess.Ref(null, backup))))
                    throw new IOException("源图片已变化，请重新打开图片");
            }
            progress.check();
            files.requireSourceSnapshot(item, proof);
            JSONObject data = new JSONObject().put("uri", item.uri).put("path", item.path)
                    .put("editTarget", target.token()).put("editStage", stage.getPath())
                    .put("previousHash", before).put("hash", after).put("bytes", stage.length())
                    .put("width", width).put("height", height).put("modified", item.dateModified);
            if (backup != null) data.put("editBackup", backup.getPath());
            long job = files.journal(item.id, EDIT, target, target, data);
            try {
                files.requireSourceSnapshot(item,proof);
                if (target.file != null) {
                    Files.move(stage.toPath(), target.file.toPath(),
                            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } else {
                    writeDocument(context, target.uri, stage);
                    if (!after.equals(files.digest(target))) throw new IOException("无法校验文档写入");
                }
                complete(context, files, item, job, data);
            } catch (Exception failure) {
                try {
                    boolean edited = recover(context, files, item.id, job, data);
                    if (edited) return db.getMedia(item.id);
                } catch (Exception recovery) {
                    failure.addSuppressed(recovery);
                    throw new IOException("编辑任务待恢复，原始数据已保留供核对", failure);
                }
                throw failure;
            }
            return db.getMedia(item.id);
        } finally {
            if (backup != null) removeStageUnlessJournaled(context, backup);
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

    static boolean recover(Context context, FileOperations files, long mediaId, long job, JSONObject data) throws Exception {
        Models.MediaItem item = AppDatabase.get(context).getMedia(mediaId);
        if (item == null || !Objects.equals(item.uri, data.getString("uri"))
                || !Objects.equals(item.path, data.getString("path")))
            throw new IOException("图片位置已变化，请核对编辑暂存文件");
        StorageAccess.Ref target = files.storage.fromToken(data.getString("editTarget"));
        String current = files.digest(target);
        File staged = new File(data.getString("editStage"));
        File backup = data.has("editBackup") ? new File(data.getString("editBackup")) : null;
        if (current.equals(data.getString("hash")) && !current.equals(data.getString("previousHash"))) {
            complete(context, files, item, job, data);
            removeStageUnlessJournaled(context, staged);
            if (backup != null) removeStageUnlessJournaled(context, backup);
            return true;
        }
        if (!current.equals(data.getString("previousHash"))) {
            if (target.file != null || backup == null
                    || !data.getString("previousHash").equals(files.digest(new StorageAccess.Ref(null, backup)))
                    || !data.getString("hash").equals(files.digest(new StorageAccess.Ref(null, staged)))
                    || !isPrefix(files, target, staged))
                throw new IOException("图片包含任务之外的修改，已保留暂存文件和原始副本");
            writeDocument(context, target.uri, backup);
            if (!data.getString("previousHash").equals(files.digest(target)))
                throw new IOException("无法核对恢复后的图片");
        }
        files.state(job, "ROLLED_BACK");
        removeStageUnlessJournaled(context, staged);
        if (backup != null) removeStageUnlessJournaled(context, backup);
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

    private static void complete(Context context, FileOperations files, Models.MediaItem item,
                                 long job, JSONObject data) throws Exception {
        AppDatabase db = AppDatabase.get(context);
        SQLiteDatabase sql = db.getWritableDatabase();
        sql.beginTransactionNonExclusive();
        try {
            ContentValues values = new ContentValues();
            values.put("size", data.getLong("bytes"));
            values.put("width", data.getInt("width"));
            values.put("height", data.getInt("height"));
            values.put("date_modified", data.getLong("modified"));
            values.put("hash", data.getString("hash"));
            if (sql.update("media", values, "id=? AND deleted=0 AND uri=?",
                    new String[]{Long.toString(item.id), item.uri}) != 1)
                throw new IOException("图库记录已变化");
            if (item.hidden) new HiddenRepository(db).refreshEditedIdentity(sql, item);
            clearDerived(sql, item.id);
            files.state(job, "COMPLETE");
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
        if (BuildConfig.IMAGE_SEARCH) ImageSearchIndex.notifyVectorCacheDirty();
        try {
            ThumbnailLoader.get(context).invalidateUri(item.uri);
        } catch (Exception failure) {
            android.util.Log.w("AnimeShelf", "Thumbnail cache invalidation failed", failure);
        }
        changed(context);
    }

    private static void clearDerived(SQLiteDatabase sql, long id) {
        String[] args = {Long.toString(id)};
        sql.delete("duplicate_checks", "media_id=?", args);
        if (BuildConfig.AUTO_TAG) {
            for (AssistEngine engine : AssistEngine.values())
                sql.delete(engine.table, "media_id=?", args);
            sql.delete("autotag_embedding", "media_id=?", args);
        }
        if (BuildConfig.IMAGE_SEARCH) {
            sql.delete("image_search_features", "media_id=?", args);
            sql.delete("similar_image_members", "media_id=? OR leader=?", new String[]{args[0], args[0]});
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
