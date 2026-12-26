package com.animeshelf.app;

import android.Manifest;
import android.app.Application;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.system.StructTimespec;

import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.hidden.HiddenRepository;
import com.animeshelf.app.hidden.HiddenPrefs;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.file.Files;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, shadows = OcrAccessTest.Stat.class, instrumentedPackages = "com.animeshelf.app")
public class OcrAccessTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final Application context = RuntimeEnvironment.getApplication();
    private MediaItem item;
    private File file;
    private AppDatabase db;
    private SQLiteDatabase sql;

    @Before public void setup() throws Exception {
        Stat.inode = 7;
        var instance = AppDatabase.class.getDeclaredField("INSTANCE");
        instance.setAccessible(true);
        AppDatabase old = (AppDatabase) instance.get(null);
        if (old != null) old.close();
        instance.set(null, null);
        context.deleteDatabase("anime_shelf.db");
        db = AppDatabase.get(context);
        sql = db.getWritableDatabase();
        file = temp.newFile("private-ocr-canary.jpg").getCanonicalFile();
        Files.write(file.toPath(), new byte[]{1, 2, 3});
        item = new MediaItem();
        item.name = file.getName();
        item.path = file.getPath();
        item.uri = Uri.fromFile(file).toString();
        item.mime = "image/jpeg";
        item.size = file.length();
        item.dateModified = file.lastModified();
        item.id = db.upsertMedia(item);
    }

    @Test public void onlyActiveSupportedLibraryImagesAreEligible() {
        assertFalse(OcrAccess.eligible(null));
        assertTrue(OcrAccess.eligible(item));
        item.video = true;
        assertFalse(OcrAccess.eligible(item));
        item.video = false;
        item.mime = "image/gif";
        assertFalse(OcrAccess.eligible(item));
        item.mime = "image/webp";
        item.uri = "content://share/temporary";
        assertFalse(OcrAccess.eligible(item));
        item.uri = "content://media/external/images/media/34";
        assertTrue(OcrAccess.eligible(item));
        item.hidden = true;
        assertFalse(OcrAccess.eligible(item));
        item.hidden = false;
        item.offline = true;
        assertFalse(OcrAccess.eligible(item));
    }

    @Test public void fileStampIsFrozenAndDoesNotLeakDetailsWhenStale() throws Exception {
        OcrAccess visit = OcrAccess.check(context, item);
        item.uri = "offline:another";
        assertEquals(Uri.fromFile(file).toString(), visit.source.uri);
        visit.recheck(context);
        FileDescriptor fd = new FileDescriptor();
        Stat.opened = file;
        visit.requireSameFile(fd);
        Stat.inode++; // Same path, byte count and timestamp, different file.
        assertThrows(IOException.class, () -> visit.requireSameFile(fd));
        assertThrows(IOException.class, () -> visit.recheck(context));
        assertTrue(file.delete());
        IOException error = assertThrows(IOException.class, () -> visit.recheck(context));
        assertFalse(error.getMessage().contains(file.getName()));
        assertNull(error.getCause());
    }

    @Test public void viewerAccessDoesNotOverrideHiddenTrashOrPendingState() throws Exception {
        OcrAccess visit = OcrAccess.check(context, item);
        if (!HiddenPrefs.showHiddenInApp()) HiddenRepository.toggleInAppVisibility();
        try {
            for (String field : new String[]{"hidden", "offline", "deleted", "excluded", "is_video"}) {
                sql.execSQL("UPDATE media SET " + field + "=1");
                assertThrows(IOException.class, () -> visit.recheck(context));
                assertThrows(IOException.class, () -> OcrAccess.check(context, item));
                sql.execSQL("UPDATE media SET " + field + "=0");
            }
            sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,"
                    + "hidden_path,hidden_sidecar_path,volume_key,hidden_at,image_key)"
                    + " VALUES(?,'x','x','x','x','x','x','primary',0,'x')", new Object[]{item.id});
            assertThrows(IOException.class, () -> visit.recheck(context));
        } finally {
            if (HiddenPrefs.showHiddenInApp()) HiddenRepository.toggleInAppVisibility();
        }
    }

    @Test public void activeTransferOrLibraryReplacementInvalidatesAccess() throws Exception {
        OcrAccess visit = OcrAccess.check(context, item);
        sql.execSQL("INSERT INTO file_journal(media_id,status,operation) VALUES(?,'STAGING','MOVE')",
                new Object[]{item.id});
        assertThrows(IOException.class, () -> visit.recheck(context));
        sql.execSQL("DELETE FROM file_journal");
        visit.recheck(context);
        db.publishFileEpoch(db.fileEpoch() + 1);
        assertThrows(IOException.class, () -> visit.recheck(context));
    }

    @Test public void fileIdentityAndGrantsRevalidatedBeforeCopy() throws Exception {
        Shadows.shadowOf(context).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        OcrAccess visit = OcrAccess.check(context, item);
        Shadows.shadowOf(context).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        assertThrows(IOException.class, () -> visit.recheck(context));
        OcrAccess next = OcrAccess.check(context, item);
        sql.execSQL("UPDATE media SET date_modified=date_modified+1000");
        assertThrows(IOException.class, () -> next.recheck(context));
        assertThrows(IOException.class, () -> OcrAccess.check(context, item));
    }

    @Test public void rejectsVaultMarkerAndUnrelatedLocalUri() throws Exception {
        OcrAccess visit = OcrAccess.check(context, item);
        assertTrue(new File(file.getParentFile(), VaultRepository.HEADER).createNewFile());
        assertThrows(IOException.class, () -> visit.recheck(context));
        File other = temp.newFolder();
        item.path = new File(other, "other.jpg").getPath();
        sql.execSQL("UPDATE media SET path=?", new Object[]{item.path});
        assertThrows(IOException.class, () -> OcrAccess.check(context, item));
    }

    @Implements(Os.class)
    public static class Stat {
        static long inode;
        static File opened;
        @Implementation protected static StructStat fstat(FileDescriptor descriptor) {
            return lstat(opened.getPath());
        }
        @Implementation protected static StructStat lstat(String path) {
            File file = new File(path);
            long time = file.lastModified();
            StructTimespec changed = new StructTimespec(time / 1000, time % 1000 * 1_000_000);
            return new StructStat(1, inode, OsConstants.S_IFREG, 1, 0, 0, 0,
                    file.length(), changed, changed, changed, 4096, 1);
        }
    }
}
