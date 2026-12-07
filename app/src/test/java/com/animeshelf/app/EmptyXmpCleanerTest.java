package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.UUID;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class EmptyXmpCleanerTest {
    private Context context;
    private AppDatabase db;
    private File dir;

    @Before
    public void setUp() throws Exception {
        context = RuntimeEnvironment.getApplication();
        Field instance = AppDatabase.class.getDeclaredField("INSTANCE");
        instance.setAccessible(true);
        instance.set(null, null);
        Field jobsInstance = FileJobs.class.getDeclaredField("instance");
        jobsInstance.setAccessible(true);
        jobsInstance.set(null, null);
        context.deleteDatabase("anime_shelf.db");
        context.deleteDatabase("file_tasks.db");
        db = AppDatabase.get(context);
        dir = new File(context.getFilesDir(), "empty-xmp-" + UUID.randomUUID());
        assertTrue(dir.mkdirs());
    }

    private Models.MediaItem insertMedia(String name) throws Exception {
        File f = new File(dir, name);
        Files.write(f.toPath(), new byte[]{1, 2, 3, 4});
        assertTrue(f.setLastModified(1700000000000L));
        Models.MediaItem m = new Models.MediaItem();
        m.name = name;
        m.path = f.getAbsolutePath();
        m.uri = Uri.fromFile(f).toString();
        m.mime = name.endsWith(".jpg") ? "image/jpeg" : "image/png";
        m.volume = "primary";
        m.relativePath = "empty-xmp/";
        m.size = f.length();
        m.dateModified = f.lastModified();
        return db.getMedia(db.upsertMedia(m));
    }

    @Test
    public void deletesPureEmptyXmpResetsBaselineProducesZeroScanConflictsAndPreservesAlbums() throws Exception {
        Models.MediaItem m = insertMedia("cleanme.jpg");
        // Add to an album to verify album membership is untouched.
        long albumId = db.createAlbum("测试相册", null, false, null);
        db.addToAlbum(albumId, Collections.singletonList(m.id));

        // Write a tag, export XMP, then remove tag and re-export -> leaves a pure empty-shell XMP on disk!
        db.addTagToMedia(m.id, "临时", "MANUAL", 1);
        assertTrue(new SidecarManager(context, db).exportById(m.id));
        long tagId = db.getTagsForMedia(m.id).get(0).id;
        db.removeTagFromMedia(m.id, tagId);
        assertTrue(new SidecarManager(context, db).exportById(m.id));

        File xmpFile = new File(dir, "cleanme.xmp");
        assertTrue(xmpFile.exists());
        assertTrue(XmpCodec.isEmptyShell(Files.readAllBytes(xmpFile.toPath())));

        // Preview must detect 1 cleanable empty XMP without deleting it.
        EmptyXmpCleaner.Summary preview = EmptyXmpCleaner.preview(context, new TaskUi.Progress(null, null));
        assertEquals(1, preview.cleanableFiles);
        assertEquals(0, preview.cleanedFiles);
        assertTrue(xmpFile.exists());

        // Clean deletes it and resets sidecar_jobs.baseline_hash to NULL.
        EmptyXmpCleaner.Summary cleaned = EmptyXmpCleaner.clean(context, new TaskUi.Progress(null, null));
        assertEquals(1, cleaned.cleanedFiles);
        assertFalse("Empty XMP must be deleted", xmpFile.exists());

        try (Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT status, baseline_hash, file_modified, file_size FROM sidecar_jobs WHERE media_id=?",
                new String[]{String.valueOf(m.id)})) {
            assertTrue(c.moveToFirst());
            assertEquals("SAVED", c.getString(0));
            assertTrue("baseline_hash must be reset to NULL", c.isNull(1));
            assertEquals(0L, c.getLong(2));
            assertEquals(0L, c.getLong(3));
        }

        // Subsequent scanMetadata must yield NO_FILE and 0 conflicts!
        SidecarManager.ScanImport scanOutcome = new SidecarManager(context, db).importForScan(db.getMedia(m.id));
        assertEquals(SidecarManager.ScanImport.NO_FILE, scanOutcome);
        assertTrue(MetadataSave.conflictIds(context).isEmpty());

        // Album membership must remain intact.
        try (Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM album_items WHERE album_id=? AND media_id=?",
                new String[]{String.valueOf(albumId), String.valueOf(m.id)})) {
            assertTrue(c.moveToFirst());
            assertEquals(1, c.getInt(0));
        }
    }

    @Test
    public void preservesXmpContainingThirdPartyFields() throws Exception {
        Models.MediaItem m = insertMedia("lightroom.jpg");
        String withThirdParty = "<?xpacket begin=\"\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n"
                + "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">\n"
                + "  <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n"
                + "    <rdf:Description rdf:about=\"\"\n"
                + "        xmlns:dc=\"http://purl.org/dc/elements/1.1/\"\n"
                + "        xmlns:xmp=\"http://ns.adobe.com/xap/1.0/\"\n"
                + "        xmlns:crs=\"http://ns.adobe.com/camera-raw-settings/1.0/\"\n"
                + "        xmp:Rating=\"0\" crs:Exposure2012=\"+0.25\">\n"
                + "      <dc:title><rdf:Alt><rdf:li xml:lang=\"x-default\">Keep Me</rdf:li></rdf:Alt></dc:title>\n"
                + "    </rdf:Description>\n"
                + "  </rdf:RDF>\n"
                + "</x:xmpmeta>\n"
                + "<?xpacket end=\"w\"?>";
        File xmpFile = new File(dir, "lightroom.xmp");
        byte[] raw = withThirdParty.getBytes(StandardCharsets.UTF_8);
        Files.write(xmpFile.toPath(), raw);
        db.getWritableDatabase().execSQL(
                "INSERT OR REPLACE INTO sidecar_jobs(media_id,status,baseline_hash,file_modified,file_size,error) VALUES(?,'SAVED',?,?,?,NULL)",
                new Object[]{m.id, StorageAccess.hash(raw), xmpFile.lastModified(), xmpFile.length()});

        EmptyXmpCleaner.Summary cleaned = EmptyXmpCleaner.clean(context, new TaskUi.Progress(null, null));
        assertEquals(0, cleaned.cleanedFiles);
        assertEquals(1, cleaned.skippedThirdParty);
        assertTrue("XMP with third-party fields must NOT be deleted", xmpFile.exists());
    }

    @Test
    public void preservesSharedXmpWhenSameStemSiblingHasMetadata() throws Exception {
        Models.MediaItem emptyJpg = insertMedia("pair.jpg");
        Models.MediaItem taggedPng = insertMedia("pair.png");
        db.addTagToMedia(taggedPng.id, "保留标签", "MANUAL", 1);

        File xmpFile = new File(dir, "pair.xmp");
        byte[] emptyShell = XmpCodec.write(null, Collections.emptyList(), 0, false);
        Files.write(xmpFile.toPath(), emptyShell);
        String hash = StorageAccess.hash(emptyShell);
        db.getWritableDatabase().execSQL(
                "INSERT OR REPLACE INTO sidecar_jobs(media_id,status,baseline_hash,file_modified,file_size,error) VALUES(?,'SAVED',?,?,?,NULL)",
                new Object[]{emptyJpg.id, hash, xmpFile.lastModified(), xmpFile.length()});

        EmptyXmpCleaner.Summary cleaned = EmptyXmpCleaner.clean(context, new TaskUi.Progress(null, null));
        assertEquals(0, cleaned.cleanedFiles);
        assertEquals(1, cleaned.skippedPendingOrSibling);
        assertTrue("Shared XMP must NOT be deleted when sibling has tags", xmpFile.exists());
    }
}
