package com.animeshelf.app.hidden;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;

import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.HiddenMediaIntegration;
import com.animeshelf.app.Models;
import com.animeshelf.app.SidecarManager;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.function.BooleanSupplier;

import static com.animeshelf.app.hidden.HiddenStore.*;

final class HiddenEngine {
    static final int BATCH_SIZE = 96;
    final AppDatabase library;
    final HiddenMediaIntegration integration;

    HiddenEngine(AppDatabase library) {
        this.library = library;
        integration = new HiddenMediaIntegration(library);
    }

    record Entry(long id, String volume, String originalUri, File original, File originalSidecar,
                 File hidden, File hiddenSidecar, String imageKey, String sidecarKey,
                 File restore, File restoreSidecar, int state) {
        boolean hiding() { return state == PENDING_HIDE; }
        File source() { return hiding() ? original : hidden; }
        File target() { return hiding() ? hidden : restore; }
        File sourceSidecar() { return hiding() ? originalSidecar : hiddenSidecar; }
        File targetSidecar() { return hiding() ? hiddenSidecar : restoreSidecar; }
    }

    record Prepared(Models.MediaItem media, Entry entry) {}
    record Completed(Prepared prepared, boolean atTarget) {}

    HiddenRepository.Result run(List<Long> requested, boolean hide, Long rule, IntConsumer progress, BooleanSupplier stop) {
        List<Long> ids = new ArrayList<>(new LinkedHashSet<>(requested));
        int success = 0;
        String reason = "";
        for (int from = 0; from < ids.size(); from += BATCH_SIZE) {
            if (stop.getAsBoolean()) break;
            List<Long> batch = ids.subList(from, Math.min(ids.size(), from + BATCH_SIZE));
            synchronized (SidecarManager.LOCK) {
                SQLiteDatabase sql = library.getWritableDatabase();
                List<Prepared> prepared = new ArrayList<>();
                Set<File> reserved = new HashSet<>();
                Set<Long> queued=integration.activeFiles(batch);
                for (long id : batch) {
                    try {
                        Models.MediaItem item = library.getMedia(id);
                        if (item == null || item.hidden == hide || item.video || item.offline || !integration.isLive(id))
                            throw new IOException("仅支持可访问的本地图片");
                        if (queued.contains(id) || integration.filePending(id)) throw new IOException("图片有未完成的文件任务");
                        Entry e = hide ? prepareHide(item) : prepareRestore(item, reserved);
                        prepared.add(new Prepared(item, e));
                        reserved.add(e.target());
                        if (e.sidecarKey != null) reserved.add(e.targetSidecar());
                    } catch (Exception error) {
                        reason = userMessage(error);
                    }
                }
                if (!prepared.isEmpty()) {
                    sql.beginTransactionNonExclusive();
                    try {
                        for (Prepared p : prepared) writeIntent(sql, p.entry, rule);
                        sql.setTransactionSuccessful();
                    } finally {
                        sql.endTransaction();
                    }
                    HiddenMediaIntegration.locationsChanged();
                }
                List<Completed> completed = new ArrayList<>();
                for (Prepared p : prepared) {
                    try {
                        move(p.entry);
                        completed.add(new Completed(p, true));
                    } catch (Exception failure) {
                        reason = userMessage(failure);
                        try {
                            completed.add(new Completed(p, reconcile(p.entry, true)));
                        } catch (IOException retryOnStartup) {
                            reason = "有未完成的隐藏或恢复操作，已保留文件供重试";
                        }
                    }
                }
                success += commit(sql, completed);
            }
            if (progress != null) progress.accept(from + batch.size());
        }
        HiddenRecovery.request(library);
        return new HiddenRepository.Result(success, ids.size() - success, reason);
    }

    private Entry prepareHide(Models.MediaItem m) throws Exception {
        File root = HiddenStorage.root(m.volume);
        File source = HiddenStorage.inside(root, new File(m.path));
        if (source.getPath().startsWith(new File(root, HiddenStorage.DIRECTORY).getPath() + File.separator)
                || !source.getName().equals(m.name)
                || !source.equals(new File(new File(root,m.relativePath==null?"":m.relativePath),m.name).getCanonicalFile()))
            throw new IOException("仅支持可直接访问的原存储卷图片");
        if (!integration.isDirectSource(m,source))
            throw new IOException("仅支持本地文件，纯 SAF 图片已跳过");
        String identity = HiddenStorage.identity(source);
        if (identity == null || m.size > 0 && source.length() != m.size)
            throw new IOException("原图片已变化，请先刷新图库");
        File hidden = HiddenStorage.hiddenPath(root, m.id, ".asimg");
        File hiddenSidecar = HiddenStorage.hiddenPath(root, m.id, ".asxmp");
        HiddenStorage.prepareBucket(root, hidden);
        if (HiddenStorage.stat(hidden) != null || HiddenStorage.stat(hiddenSidecar) != null)
            throw new IOException("隐藏位置已有文件，已保留原文件");
        File sidecar = integration.sourceSidecar(source);
        String sidecarKey = sidecar == null ? null : HiddenStorage.identity(HiddenStorage.inside(root, sidecar));
        return new Entry(m.id, m.volume, m.uri, source, sidecar, hidden, hiddenSidecar,
                identity, sidecarKey, null, null, PENDING_HIDE);
    }

    private Entry prepareRestore(Models.MediaItem media, Set<File> reserved) throws Exception {
        SQLiteDatabase sql = library.getReadableDatabase();
        Entry record = load(sql, media.id);
        if (record == null || record.state != HIDDEN || !record.hidden.getPath().equals(media.path))
            throw new IOException("缺少可核实的原文件位置");
        File root = verifyPaths(record);
        File original = record.original;
        File directory = original.getParentFile();
        HiddenStorage.mkdir(directory);
        HiddenStorage.inside(root, original);
        File target = original;
        int suffix = 1;
        while (integration.targetOccupied(target) || HiddenMediaIntegration.catalogOwnsTarget(sql, media.id, target)
                || reserved.contains(target) || reserved.contains(HiddenMediaIntegration.canonicalSidecar(target))) {
            if (suffix == 1 && integration.targetOccupied(original)) {
                target = integration.numberedTarget(original);
                suffix++;
                continue;
            }
            if (suffix > 10000) throw new IOException("目标目录没有可用的编号名称");
            String name = original.getName();
            int dot = name.lastIndexOf('.');
            if (dot < 1) dot = name.length();
            target = new File(directory, name.substring(0, dot) + " (" + suffix++ + ")" + name.substring(dot));
        }
        String image = HiddenStorage.identity(record.hidden);
        if (image == null || !sameFile(record.imageKey, image)) throw new IOException("隐藏图片已变化或原存储卷未连接");
        if(integration.hasSidecarWrite(record.hiddenSidecar))
            throw new IOException("隐藏图片有未完成的 XMP 写入，请先重试保存元数据");
        String xmp = HiddenStorage.identity(record.hiddenSidecar);
        return new Entry(media.id, record.volume, record.originalUri, original, record.originalSidecar,
                record.hidden, record.hiddenSidecar, image, xmp, target,
                HiddenMediaIntegration.canonicalSidecar(target), PENDING_RESTORE);
    }

    static boolean sameFile(String a, String b) {
        if(a==null||b==null)return false;
        int inode = a.indexOf(':');
        return inode >= 0 && b.startsWith(a.substring(0, inode + 1));
    }

    static File verifyPaths(Entry e) throws IOException {
        File root = HiddenStorage.root(e.volume);
        if (!HiddenStorage.hiddenPath(root, e.id, ".asimg").equals(e.hidden)
                || !HiddenStorage.hiddenPath(root, e.id, ".asxmp").equals(e.hiddenSidecar))
            throw new IOException("隐藏路径不符合存储布局");
        HiddenStorage.inside(root, e.hidden);
        HiddenStorage.inside(root, e.hiddenSidecar);
        HiddenStorage.inside(root, e.original);
        if (e.originalSidecar != null) {
            HiddenStorage.inside(root, e.originalSidecar);
            if (!e.originalSidecar.getParentFile().equals(e.original.getParentFile()))
                throw new IOException("XMP 路径已变化");
        }
        if (e.restore != null) {
            HiddenStorage.inside(root, e.restore);
            if (!e.restore.getParentFile().equals(e.original.getParentFile())
                    || !HiddenMediaIntegration.canonicalSidecar(e.restore).equals(e.restoreSidecar))
                throw new IOException("恢复路径不符合记录");
            HiddenStorage.inside(root, e.restoreSidecar);
        }
        return root;
    }

    static void move(Entry e) throws IOException {
        verifyPaths(e);
        HiddenStorage.move(e.source(), e.target(), e.imageKey);
        if (e.sidecarKey != null)
            HiddenStorage.move(e.sourceSidecar(), e.targetSidecar(), e.sidecarKey);
    }

    /** The verified image location decides which side wins. Reconcile its XMP before publishing. */
    static boolean reconcile(Entry e, boolean preferRollback) throws IOException {
        verifyPaths(e);
        String source = HiddenStorage.identity(e.source());
        String target = HiddenStorage.identity(e.target());
        boolean atTarget = source == null && e.imageKey.equals(target);
        if (!atTarget && !(target == null && e.imageKey.equals(source)))
            throw new IOException("图片两侧状态有冲突，已保留文件");
        if (e.sidecarKey == null) return atTarget;
        File from = atTarget ? e.sourceSidecar() : e.targetSidecar();
        File to = atTarget ? e.targetSidecar() : e.sourceSidecar();
        String other = HiddenStorage.identity(from);
        String expected = HiddenStorage.identity(to);
        if (other == null && e.sidecarKey.equals(expected)) return atTarget;
        if (expected == null && e.sidecarKey.equals(other)) {
            try {
                HiddenStorage.move(from, to, e.sidecarKey);
                return atTarget;
            } catch (IOException failure) {
                if (!preferRollback || !atTarget) throw failure;
                HiddenStorage.move(e.target(), e.source(), e.imageKey);
                return reconcile(e, false);
            }
        }
        if (atTarget && preferRollback && e.sidecarKey.equals(other)) {
            HiddenStorage.move(e.target(), e.source(), e.imageKey);
            // The original pair is intact. An unrelated target XMP is preserved in place.
            return false;
        }
        throw new IOException("XMP 两侧状态有冲突，已保留文件");
    }

    int commit(SQLiteDatabase sql, List<Completed> completed) {
        if (completed.isEmpty()) return 0;
        int success = 0;
        sql.beginTransactionNonExclusive();
        try {
            for (Completed c : completed) {
                Entry e = c.prepared.entry;
                if (c.atTarget) {
                    try {
                        publish(sql, c.prepared);
                        success++;
                    } catch (IOException | android.database.sqlite.SQLiteConstraintException conflict) {
                        // Let the outer transaction roll back every row, including this publish.
                        throw new IllegalStateException("文件已移动，待重启后恢复图库记录", conflict);
                    }
                } else if (e.hiding()) {
                    sql.delete("hidden_records", "media_id=?", args(e.id));
                } else {
                    steady(sql, e.id);
                }
            }
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
            HiddenMediaIntegration.locationsChanged();
        }
        return success;
    }

    private void publish(SQLiteDatabase sql, Prepared p) throws IOException {
        Entry e = p.entry;
        File root = HiddenStorage.root(e.volume);
        HiddenMediaIntegration.updateIdentity(sql, p.media, Uri.fromFile(e.target()).toString(), e.target(),
                e.hiding(), root, e.sidecarKey == null ? null : e.sourceSidecar(),
                e.sidecarKey == null ? null : e.targetSidecar());
        if (e.hiding()) {
            steady(sql, e.id);
        } else {
            sql.delete("hidden_records", "media_id=?", args(e.id));
        }
        sql.execSQL("INSERT OR REPLACE INTO hidden_store_sync(media_id,old_uri,path,hide) VALUES(?,?,?,?)",
                new Object[]{e.id, e.originalUri, e.hiding() ? e.original.getPath() : e.target().getPath(), e.hiding() ? 1 : 0});
    }

    private static void steady(SQLiteDatabase sql, long id) {
        sql.execSQL("UPDATE hidden_records SET state=1,restore_path=NULL,restore_sidecar_path=NULL WHERE media_id=?",
                new Object[]{id});
    }

    private static void writeIntent(SQLiteDatabase sql, Entry e, Long rule) {
        if (!e.hiding()) {
            sql.execSQL("UPDATE hidden_records SET state=2,restore_path=?,restore_sidecar_path=?,image_key=?,sidecar_key=? WHERE media_id=?",
                    new Object[]{path(e.restore), path(e.restoreSidecar), e.imageKey, e.sidecarKey, e.id});
            return;
        }
        sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,orig_sidecar_path,"
                        + "hidden_path,hidden_sidecar_path,volume_key,rule_id,hidden_at,state,image_key,sidecar_key)"
                        + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                new Object[]{e.id, e.originalUri, path(e.original), path(e.original.getParentFile()), e.original.getName(),
                        path(e.originalSidecar), path(e.hidden), path(e.hiddenSidecar), e.volume,
                        rule, System.currentTimeMillis(), e.state, e.imageKey, e.sidecarKey});
    }

    static Entry load(SQLiteDatabase sql, long id) {
        try (Cursor c = sql.rawQuery("SELECT media_id,volume_key,orig_uri,orig_path,orig_sidecar_path,hidden_path,"
                + "hidden_sidecar_path,image_key,sidecar_key,restore_path,restore_sidecar_path,state"
                + " FROM hidden_records WHERE media_id=?", args(id))) {
            if (!c.moveToFirst()) return null;
            return new Entry(c.getLong(0), c.getString(1), c.getString(2), file(c, 3), file(c, 4), file(c, 5),
                    file(c, 6), c.getString(7), c.getString(8), file(c, 9), file(c, 10), c.getInt(11));
        }
    }

    private static File file(Cursor c, int i) { return c.isNull(i) ? null : new File(c.getString(i)); }
    private static String path(File file) { return file == null ? null : file.getPath(); }

    private static String userMessage(Exception e) {
        return e instanceof IOException && e.getMessage() != null ? e.getMessage() : "无法访问图片或原存储卷";
    }
}
