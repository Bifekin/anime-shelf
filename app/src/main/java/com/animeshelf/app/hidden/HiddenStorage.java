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

    private static final String[] BUCKET_NAMES = new String[256];

    static {
        for (int i = 0; i < BUCKET_NAMES.length; i++) BUCKET_NAMES[i] = String.format(Locale.ROOT, "%02x", i);
    }

    static String bucket(long id) { return BUCKET_NAMES[(int) (id & 255L)]; }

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

    static void prepareHiddenDirectory(File root) throws IOException {
        File directory = inside(root, new File(root, DIRECTORY));
        mkdir(directory);
        File marker = inside(root, new File(directory, ".nomedia"));
        if (!marker.createNewFile() && (!marker.isFile() || marker.length() != 0))
            throw new IOException("隐藏目录的 .nomedia 不可用");
    }

    static long prepareBucket(File root, File directory) throws IOException {
        inside(root, directory);
        mkdir(directory);
        inside(root, directory);
        return directoryDevice(directory);
    }

    static long directoryDevice(File directory) throws IOException {
        StructStat status = stat(directory);
        if (status == null || !OsConstants.S_ISDIR(status.st_mode))
            throw new IOException("无法核对目标目录");
        return status.st_dev;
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

    static String identity(StructStat stat) throws IOException {
        if (stat == null) return null;
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_ino == 0)
            throw new IOException("只能隐藏可直接访问的本地普通文件");
        // Linux assigns a new device ID when a volume is remounted. Persist the file proof
        // within its validated volume and compare live device IDs only for the actual move.
        return stat.st_ino + ":" + stat.st_size + ":" + stat.st_mtime;
    }

    static void move(File from, File to, String identity) throws IOException {
        moveChecked(from, to, identity, directoryDevice(to.getParentFile()));
    }

    static void moveVerified(File root, File from, File to, String identity, long targetDevice) throws IOException {
        // Directory setup and the journal may precede the move. Recheck both live paths against
        // external changes even though this entry's layout and target device were already verified.
        inside(root, from);
        inside(root, to);
        moveChecked(from, to, identity, targetDevice);
    }

    private static void moveChecked(File from, File to, String identity, long targetDevice) throws IOException {
        StructStat source = stat(from);
        if (identity == null || !identity.equals(identity(source)))
            throw new IOException("原文件已变化，保留现有文件");
        if (source.st_dev != targetDevice || !LocalFileMove.move(from, to))
            throw new IOException("此存储位置不支持同卷原子移动，已跳过");
        if (!identity.equals(identity(to))) throw new IOException("移动后无法核对文件");
    }
}
