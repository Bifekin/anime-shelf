package com.animeshelf.app.hidden;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import com.animeshelf.app.LocalFileMove;
import com.animeshelf.app.StoragePaths;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

final class HiddenStorage {
    static final String DIRECTORY = ".AnimeShelfHidden";

    private HiddenStorage() {}

    static String bucket(long id) { return String.format(Locale.ROOT, "%02x", id & 255L); }

    static File root(String volume) throws IOException {
        if (volume == null || !volume.matches("[A-Za-z0-9_-]+"))
            throw new IOException("无法确认本地存储卷");
        File root = StoragePaths.root(volume).getCanonicalFile();
        if (!root.isDirectory()) throw new IOException("原存储卷未连接");
        return root;
    }

    static File inside(File root, File file) throws IOException {
        File absolute = file.getAbsoluteFile();
        File canonical = absolute.getCanonicalFile();
        if (!absolute.equals(canonical) || !canonical.getPath().startsWith(root.getPath() + File.separator))
            throw new IOException("路径已变化或越过存储卷");
        return canonical;
    }

    static File hiddenPath(File root, long id, String extension) {
        return new File(new File(new File(root, DIRECTORY), bucket(id)), id + extension);
    }

    static void prepareBucket(File root, File target) throws IOException {
        inside(root, target);
        mkdir(target.getParentFile());
        inside(root, target);
        File marker = inside(root, new File(new File(root, DIRECTORY), ".nomedia"));
        if (!marker.createNewFile() && (!marker.isFile() || marker.length() != 0))
            throw new IOException("隐藏目录的 .nomedia 不可用");
    }

    static void mkdir(File directory) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
            throw new IOException("无法创建目标目录");
    }

    static StructStat stat(File file) throws IOException {
        try {
            return Os.lstat(file.getPath());
        } catch (ErrnoException error) {
            if (error.errno == OsConstants.ENOENT) return null;
            throw new IOException("无法访问文件位置", error);
        }
    }

    static String identity(File file) throws IOException {
        return identity(stat(file));
    }

    private static String identity(StructStat stat) throws IOException {
        if (stat == null) return null;
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_ino == 0)
            throw new IOException("只能隐藏可直接访问的本地普通文件");
        // Linux assigns a new device ID when a volume is remounted. Persist the file proof
        // within its validated volume and compare live device IDs only for the actual move.
        return stat.st_ino + ":" + stat.st_size + ":" + stat.st_mtime;
    }

    static void move(File from, File to, String identity) throws IOException {
        StructStat source=stat(from);
        if (identity == null || !identity.equals(identity(source)))
            throw new IOException("原文件已变化，保留现有文件");
        StructStat directory = stat(to.getParentFile());
        if (directory == null || !OsConstants.S_ISDIR(directory.st_mode)
                || source.st_dev!=directory.st_dev || !LocalFileMove.move(from, to))
            throw new IOException("此存储位置不支持同卷原子移动，已跳过");
        if (!identity.equals(identity(to))) throw new IOException("移动后无法核对文件");
    }
}
