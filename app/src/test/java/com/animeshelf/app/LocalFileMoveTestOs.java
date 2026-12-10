package com.animeshelf.app;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;

/** Uses the host filesystem for the two Os calls used by same-volume file moves. */
@Implements(Os.class)
public class LocalFileMoveTestOs {
    @Implementation protected static StructStat lstat(String path) throws ErrnoException {
        try {
            BasicFileAttributes info = Files.readAttributes(
                    Paths.get(path), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            int mode = info.isDirectory() ? OsConstants.S_IFDIR
                    : (info.isSymbolicLink() ? OsConstants.S_IFLNK : OsConstants.S_IFREG);
            return new StructStat(1, Objects.hashCode(info.fileKey()), mode, 1, 0, 0, 0,
                    info.size(), 0, info.lastModifiedTime().toMillis() / 1000, 0, 4096, 1);
        } catch (IOException e) {
            throw errno("lstat", e);
        }
    }

    @Implementation protected static void rename(String from, String to) throws ErrnoException {
        try {
            Files.move(Paths.get(from), Paths.get(to),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw errno("rename", e);
        }
    }

    private static ErrnoException errno(String call, IOException error) {
        int code = error instanceof NoSuchFileException ? OsConstants.ENOENT
                : error instanceof AtomicMoveNotSupportedException ? OsConstants.EXDEV
                : error instanceof AccessDeniedException ? OsConstants.EACCES : OsConstants.EIO;
        return new ErrnoException(call, code, error);
    }
}
