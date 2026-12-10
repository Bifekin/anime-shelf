package com.animeshelf.app.hidden;

import android.content.ContentValues;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;

import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.HiddenMediaIntegration;
import com.animeshelf.app.Models;
import com.animeshelf.app.SidecarManager;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.BooleanSupplier;

public final class HiddenRepository {
    private final AppDatabase library;

    public HiddenRepository(AppDatabase library) { this.library = library; }

    public record Result(int succeeded, int skipped, String reason) {}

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
        if(actual!=null&&!HiddenEngine.sameFile(e.imageKey(),actual))
            throw new IOException("隐藏位置的文件已发生替换，已保留文件");
        return e.hidden();
    }

    public File originalDirectory(Models.MediaItem media) throws IOException {
        verifiedHiddenFile(media);
        return HiddenEngine.load(library.getReadableDatabase(), media.id).original().getParentFile();
    }

    public static void toggleInAppVisibility() { HiddenPrefs.toggle(); }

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
            if (target.equals(entry.original())) return;
            if (target.getPath().startsWith(new File(root, HiddenStorage.DIRECTORY).getPath() + File.separator))
                throw new IOException("请选择图库文件夹");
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
