package com.animeshelf.app;

import android.system.OsConstants;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Uses the kernel's no-replace operation. The caller owns the durable journal. */
public final class LocalFileMove {
    private static final boolean AVAILABLE = load();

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
        if (!AVAILABLE) return false;
        int error = renameNoReplace(path(source), path(target));
        if (error == 0) return true;
        if (error == OsConstants.EEXIST || error == OsConstants.ENOTEMPTY)
            throw new FileOperations.TargetConflict("目标已有同名文件，未覆盖：" + target.getName());
        if (error == OsConstants.EXDEV || error == OsConstants.EINVAL || error == OsConstants.ENOSYS
                || error == OsConstants.EOPNOTSUPP || error == OsConstants.EPERM || error == OsConstants.EACCES)
            return false;
        throw new IOException("系统移动失败（" + error + "），请检查文件任务");
    }

    private static byte[] path(File file) {
        byte[] path = file.getAbsolutePath().getBytes(StandardCharsets.UTF_8);
        return Arrays.copyOf(path, path.length + 1);
    }

    private static native int renameNoReplace(byte[] source, byte[] target);
}
