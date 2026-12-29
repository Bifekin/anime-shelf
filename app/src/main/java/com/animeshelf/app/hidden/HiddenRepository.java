package com.animeshelf.app.hidden;

import android.content.ContentValues;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;

import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.HiddenMediaIntegration;
import com.animeshelf.app.Models;
import com.animeshelf.app.SidecarManager;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.UUID;
import java.io.IOException;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.BooleanSupplier;

public final class HiddenRepository {
    private final AppDatabase library;

    public HiddenRepository(AppDatabase library) { this.library = library; }

    public record Result(int succeeded, int skipped, int unstarted, String reason) {}

    public Result hideMedia(List<Long> ids, IntConsumer progress, BooleanSupplier stop) {
        return new HiddenEngine(library).run(ids, true, null, progress, stop);
    }

    public Result unhideMedia(List<Long> ids, IntConsumer progress, BooleanSupplier stop) {
        return new HiddenEngine(library).run(ids, false, null, progress, stop);
    }

    public Result hideByRule(long rule, List<Long> preview, IntConsumer progress, BooleanSupplier stop) {
        List<Long> eligible = HiddenRules.matches(library, rule);
        java.util.Set<Long> approved = new java.util.HashSet<>(preview);
        eligible.removeIf(id -> !approved.contains(id));
        return new HiddenEngine(library).run(eligible, true, rule, progress, stop);
    }

    public File verifiedHiddenFile(Models.MediaItem media) throws IOException {
        HiddenEngine.Entry e = HiddenEngine.load(library.getReadableDatabase(), media.id);
        if (!media.hidden || e == null || e.state() != HiddenStore.HIDDEN || !e.hidden().getPath().equals(media.path)
                || !Uri.fromFile(e.hidden()).toString().equals(media.uri))
            throw new IOException("隐藏图片位置待核对，已保留文件");
        HiddenEngine.verifyPaths(e);
        String actual=HiddenStorage.identity(e.hidden());
        HiddenEngine engine=new HiddenEngine(library);
        if(actual!=null&&!engine.verified(media,e,e.hidden(),e.imageKey(),actual,false))
            throw new IOException("隐藏位置的文件已发生替换，已保留文件");
        String sidecar=HiddenStorage.identity(e.hiddenSidecar());
        if(sidecar!=null&&!engine.verified(media,e,e.hiddenSidecar(),e.sidecarKey(),sidecar,true))
            throw new IOException("隐藏位置的 XMP 已变化，已保留文件");
        return e.hidden();
    }

    public File originalDirectory(Models.MediaItem media) throws IOException {
        verifiedHiddenFile(media);
        return HiddenEngine.load(library.getReadableDatabase(), media.id).original().getParentFile();
    }

    public static void toggleInAppVisibility() { HiddenPrefs.toggle(); }

    /** Called in the edit transaction after replacing the verified hidden file. */
    public void refreshEditedIdentity(SQLiteDatabase sql, Models.MediaItem item) throws IOException {
        HiddenEngine.Entry entry = HiddenEngine.load(sql, item.id);
        if (entry == null || entry.state() != HiddenStore.HIDDEN || !entry.hidden().getPath().equals(item.path))
            throw new IOException("隐藏图片位置待核对");
        HiddenEngine.verifyPaths(entry);
        String identity = HiddenStorage.identity(entry.hidden());
        if (identity == null) throw new IOException("无法核对编辑后的隐藏图片");
        ContentValues values = new ContentValues();
        values.put("image_key", identity);
        if (sql.update("hidden_records", values, "media_id=? AND state=1", HiddenStore.args(item.id)) != 1)
            throw new IOException("无法更新隐藏图片记录");
    }

    /** Registers the copy directly in its original volume's hidden bucket. */
    public void createEditedCopy(Models.MediaItem original, Models.MediaItem copy, File encoded, byte[] metadata)
            throws Exception {
        synchronized (SidecarManager.LOCK) {
            verifiedHiddenFile(original);
            SQLiteDatabase sql = library.getWritableDatabase();
            HiddenEngine.Entry source = HiddenEngine.load(sql, original.id);
            File root = HiddenEngine.verifyPaths(source);
            File logical = HiddenStorage.inside(root, new File(source.original().getParentFile(), copy.name));
            if (HiddenStorage.isHiddenPath(logical) || HiddenMediaIntegration.catalogOwnsTarget(sql, 0, logical)
                    || new HiddenMediaIntegration(library).targetOccupied(logical))
                throw new IOException("副本的还原位置已被占用");
            copy.volume = source.volume();
            copy.uri = "edit-pending:" + UUID.randomUUID();
            File image = null, xmp = null;
            boolean imageCreated = false, xmpCreated = false, committed = false;
            sql.beginTransactionNonExclusive();
            try {
                copy.id = library.upsertMedia(copy);
                image = HiddenStorage.inside(root, HiddenStorage.hiddenPath(root, copy.id, ".asimg"));
                xmp = HiddenStorage.inside(root, HiddenStorage.hiddenPath(root, copy.id, ".asxmp"));
                HiddenStorage.prepareBucket(root, image.getParentFile());
                if (HiddenStorage.stat(image) != null || HiddenStorage.stat(xmp) != null
                        || HiddenStorage.stat(HiddenStorage.hiddenPath(root, copy.id, ".asvid")) != null)
                    throw new IOException("隐藏仓已有同名副本，已保留原文件");
                if (!image.createNewFile()) throw new IOException("隐藏图片位置已被占用");
                imageCreated = true;
                try (FileOutputStream out = new FileOutputStream(image)) {
                    Files.copy(encoded.toPath(), out);
                    out.getFD().sync();
                }
                if (image.length() != encoded.length()) throw new IOException("无法校验隐藏副本");
                if (!xmp.createNewFile()) throw new IOException("隐藏标注位置已被占用");
                xmpCreated = true;
                try (FileOutputStream out = new FileOutputStream(xmp)) {
                    out.write(metadata);
                    out.getFD().sync();
                }
                if (!image.setLastModified(copy.dateModified)) throw new IOException("无法记录副本修改时间");
                copy.path = image.getPath();
                copy.uri = Uri.fromFile(image).toString();
                copy.hidden = true;
                ContentValues values = new ContentValues();
                HiddenMediaIntegration.logicalLocation(values, source.volume(), root, logical);
                values.put("uri", copy.uri);
                values.put("path", copy.path);
                values.put("hidden", 1);
                values.put("hash", copy.hash);
                sql.update("media", values, "id=?", HiddenStore.args(copy.id));
                sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,hidden_path,"
                                + "hidden_sidecar_path,volume_key,hidden_at,state,image_key,sidecar_key) VALUES(?,?,?,?,?,?,?,?,?,1,?,?)",
                        new Object[]{copy.id, Uri.fromFile(logical).toString(), logical.getPath(), logical.getParent(),
                                copy.name, image.getPath(), xmp.getPath(), source.volume(), System.currentTimeMillis(),
                                HiddenStorage.identity(image), HiddenStorage.identity(xmp)});
                if (!new SidecarManager(library.appContext(), library).importSidecar(copy, true))
                    throw new IOException("无法导入隐藏副本标注");
                sql.setTransactionSuccessful();
                committed = true;
            } finally {
                sql.endTransaction();
                if (!committed) {
                    if (xmpCreated) xmp.delete();
                    if (imageCreated) image.delete();
                }
            }
        }
    }

    public void relocateHiddenMedia(Models.MediaItem item, File directory, String name) throws Exception {
        synchronized (SidecarManager.LOCK) {
            SQLiteDatabase sql = library.getWritableDatabase();
            HiddenEngine.Entry entry = HiddenEngine.load(sql, item.id);
            HiddenMediaIntegration integration = new HiddenMediaIntegration(library);
            Models.MediaItem current = library.getMedia(item.id);
            if (entry == null || entry.state() != HiddenStore.HIDDEN || current == null || !current.hidden
                    || !integration.isLive(item.id) || integration.filePending(item.id)
                    || !current.uri.equals(item.uri)) throw new IOException("隐藏图片或文件任务状态已变化");
            if (directory == null) throw new IOException("隐藏图片仅支持移动到原存储卷的本地目录");
            if (name == null || name.isEmpty() || name.equals(".") || name.equals("..")
                    || name.contains("/") || name.contains("\\"))
                throw new IOException("文件名无效");
            File root = HiddenEngine.verifyPaths(entry);
            File target = HiddenStorage.inside(root, new File(directory, name));
            if (HiddenStorage.isHiddenPath(target)) throw new IOException("请选择图库文件夹");
            if (target.equals(entry.original())) return;
            if (directory.isDirectory() && integration.targetOccupied(target)
                    || HiddenMediaIntegration.catalogOwnsTarget(sql, item.id, target))
                throw new IOException("目标已有同名文件或 XMP");
            ContentValues media = new ContentValues();
            HiddenMediaIntegration.logicalLocation(media, entry.volume(), root, target);
            sql.beginTransactionNonExclusive();
            try {
                if (sql.update("media", media, "id=? AND hidden=1 AND deleted=0", HiddenStore.args(item.id)) != 1)
                    throw new IOException("图库记录已变化");
                sql.execSQL("UPDATE hidden_records SET orig_uri=?,orig_path=?,orig_dir=?,orig_name=?,orig_sidecar_path=NULL WHERE media_id=?",
                        new Object[]{Uri.fromFile(target).toString(), target.getPath(), directory.getPath(), name, item.id});
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }
            HiddenMediaIntegration.locationsChanged();
        }
    }

    public void renameHiddenMedia(Models.MediaItem item, String name) throws Exception {
        synchronized (SidecarManager.LOCK) {
            HiddenEngine.Entry e = HiddenEngine.load(library.getReadableDatabase(), item.id);
            if (e == null) throw new IOException("隐藏图片缺少原目录记录");
            relocateHiddenMedia(item, e.original().getParentFile(), name);
        }
    }
}
