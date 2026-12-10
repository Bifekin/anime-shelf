package com.animeshelf.app.hidden;

import android.net.Uri;
import android.provider.DocumentsContract;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import com.animeshelf.app.FileOperations;
import com.animeshelf.app.LocalFileMove;
import com.animeshelf.app.StorageAccess;
import com.animeshelf.app.StoragePaths;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

public final class HiddenStorage {
    public static final String DIRECTORY = ".AnimeShelfHidden";

    private HiddenStorage() {}

    public static boolean isHiddenDirectoryName(String name) {
        return DIRECTORY.equalsIgnoreCase(name);
    }

    public static boolean isHiddenPath(File file) throws IOException {
        if (file == null) return false;
        return hasHiddenAncestor(file.getAbsoluteFile()) || hasHiddenAncestor(file.getCanonicalFile());
    }

    private static boolean hasHiddenAncestor(File file) {
        for (File current = file; current != null; current = current.getParentFile()) {
            if (isHiddenDirectoryName(current.getName())) return true;
        }
        return false;
    }

    public static boolean isHiddenRelativePath(String path) {
        if (path == null || path.isEmpty()) return false;
        String normalized = path.replace('\\', '/');
        int colon = normalized.indexOf(':'), slash = normalized.indexOf('/');
        if (colon >= 0 && (slash < 0 || colon < slash)) normalized = normalized.substring(colon + 1);
        for (String segment : normalized.split("/")) {
            if (isHiddenDirectoryName(segment)) return true;
        }
        return false;
    }

    public static boolean isHiddenLocation(StorageAccess.Ref ref) throws IOException {
        if (ref == null) return false;
        if (ref.file != null) return isHiddenPath(ref.file);
        Uri uri = ref.uri;
        if (uri == null) return false;
        if ("file".equals(uri.getScheme())) return isHiddenRelativePath(uri.getSchemeSpecificPart());
        if (DocumentsContract.isTreeUri(uri)
                && isHiddenRelativePath(DocumentsContract.getTreeDocumentId(uri))) return true;
        try {
            String id = DocumentsContract.getDocumentId(uri);
            if (isHiddenRelativePath(id)) return true;
            // Downloads can expose directly addressable local paths under a raw document ID.
            return id.startsWith("raw:") && isHiddenPath(new File(id.substring(4)));
        } catch (IllegalArgumentException notDocument) {
            return false;
        }
    }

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

    static void prepareBucket(File root, File directory) throws IOException {
        inside(root, directory);
        mkdir(directory);
        verifyDirectory(inside(root, directory));
    }

    static void verifyDirectory(File directory) throws IOException {
        StructStat status = stat(directory);
        if (status == null || !OsConstants.S_ISDIR(status.st_mode))
            throw new IOException("无法核对目标目录");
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
        // Device IDs can change after remounting or across FUSE views. The kernel checks
        // mount boundaries during rename, while this proof identifies the planned file.
        return stat.st_ino + ":" + stat.st_size + ":" + stat.st_mtime;
    }

    /** Returns the proof of the observed destination, including any virtual inode reassignment. */
    static String moveVerified(File root, File from, File to, String expected) throws IOException {
        inside(root, from);
        inside(root, to);
        StructStat source = requireSource(from, expected);
        LocalFileMove.Outcome outcome = LocalFileMove.moveOutcome(from, to);
        boolean fallback = outcome == LocalFileMove.Outcome.UNSUPPORTED_NO_REPLACE;
        if (fallback) {
            inside(root, from);
            inside(root, to);
            source = requireSource(from, expected);
            renameIfVacant(from, to);
        } else if (outcome != LocalFileMove.Outcome.MOVED) {
            throw new IOException("此存储位置不支持同卷原子移动，已跳过");
        }

        StructStat moved = stat(to);
        String proof = identity(moved);
        if (expected.equals(proof) && !fallback) return proof;
        if (moved != null && source.st_size == moved.st_size && source.st_mtime == moved.st_mtime
                && stat(from) == null) return proof;
        throw new IOException("移动后无法核对文件");
    }

    private static StructStat requireSource(File from, String expected) throws IOException {
        StructStat source = stat(from);
        if (expected == null || !expected.equals(identity(source)))
            throw new IOException("原文件已变化，保留现有文件");
        return source;
    }

    private static void renameIfVacant(File from, File to) throws IOException {
        // The caller holds the app file lock. POSIX rename cannot exclude an external writer
        // between this live target check and the syscall.
        if (stat(to) != null) throw targetConflict(to);
        try {
            Os.rename(from.getPath(), to.getPath());
        } catch (ErrnoException error) {
            if (error.errno == OsConstants.EEXIST || error.errno == OsConstants.ENOTEMPTY) throw targetConflict(to);
            if (error.errno == OsConstants.EXDEV || error.errno == OsConstants.EACCES
                    || error.errno == OsConstants.EROFS || error.errno == OsConstants.EPERM)
                throw new IOException("此存储位置不支持同卷原子移动，已跳过", error);
            throw new IOException("同卷移动失败（errno=" + error.errno + "）", error);
        }
    }

    private static FileOperations.TargetConflict targetConflict(File target) {
        return new FileOperations.TargetConflict("目标已有同名文件，未覆盖：" + target.getName());
    }
}
