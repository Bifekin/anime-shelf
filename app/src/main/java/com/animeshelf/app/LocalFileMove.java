package com.animeshelf.app;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Uses the kernel's no-replace operation. The caller owns the durable journal. */
public final class LocalFileMove {
    private static final int MAX_PATH_BYTES = 4096;
    private static final boolean AVAILABLE = load();

    public enum Outcome {
        MOVED, UNSUPPORTED_NO_REPLACE, CROSS_DEVICE, ACCESS_DENIED
    }

    private LocalFileMove() {}

    private static boolean load() {
        try {
            System.loadLibrary("animeshelf_fileops");
            return true;
        } catch (UnsatisfiedLinkError unavailable) {
            return false;
        }
    }

    static boolean available() { return AVAILABLE; }

    public static boolean move(File source, File target) throws IOException {
        return moveOutcome(source, target) == Outcome.MOVED;
    }

    public static Outcome moveOutcome(File source, File target) throws IOException {
        if (!AVAILABLE) return Outcome.UNSUPPORTED_NO_REPLACE;
        return outcome(renameNoReplace(path(source), path(target)), target);
    }

    /** The caller holds the app file lock. POSIX rename can replace a file created by another process after the check. */
    public static Outcome moveWhenVacant(File source, File target) throws IOException {
        try {
            Os.lstat(target.getPath());
            throw new FileOperations.TargetConflict("目标已有同名文件，未覆盖：" + target.getName());
        } catch (ErrnoException missing) {
            if (missing.errno != OsConstants.ENOENT) throw new IOException("无法核对目标路径", missing);
        }
        try {
            Os.rename(source.getPath(), target.getPath());
            return Outcome.MOVED;
        } catch (ErrnoException error) {
            return outcome(error.errno, target);
        }
    }

    static Outcome outcome(int error, File target) throws IOException {
        if (error == 0) return Outcome.MOVED;
        if (error == OsConstants.EEXIST || error == OsConstants.ENOTEMPTY)
            throw new FileOperations.TargetConflict("目标已有同名文件，未覆盖：" + target.getName());
        if (error == OsConstants.EXDEV) return Outcome.CROSS_DEVICE;
        if (error == OsConstants.EINVAL || error == OsConstants.ENOSYS
                || error == OsConstants.EOPNOTSUPP || error == OsConstants.EPERM)
            return Outcome.UNSUPPORTED_NO_REPLACE;
        if (error == OsConstants.EACCES || error == OsConstants.EROFS) return Outcome.ACCESS_DENIED;
        throw new IOException("系统移动失败（" + error + "），请检查文件任务");
    }

    private static byte[] path(File file) throws IOException {
        String absolute = file.getAbsolutePath();
        byte[] path = absolute.getBytes(StandardCharsets.UTF_8);
        if (path.length == 0 || path.length >= MAX_PATH_BYTES || absolute.indexOf(0) >= 0)
            throw new IOException("本地文件路径无效或过长");
        return Arrays.copyOf(path, path.length + 1);
    }

    private static native int renameNoReplace(byte[] source, byte[] target);
}
