package com.animeshelf.app;

import android.content.Context;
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
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class FileConflictUxTest {
    private static final byte[] BYTES_A = {1, 2, 3, 4, 5, 6};
    private static final byte[] BYTES_B = {9, 8, 7, 6, 5, 4, 3};

    private Context context;
    private AppDatabase db;
    private FileJobs jobs;
    private File sourceDir;
    private File targetDir;

    @Before
    public void setUp() throws Exception {
        context = RuntimeEnvironment.getApplication();
        resetSingleton(AppDatabase.class, "INSTANCE");
        resetSingleton(FileJobs.class, "instance");
        context.deleteDatabase("anime_shelf.db");
        context.deleteDatabase("file_tasks.db");
        db = AppDatabase.get(context);
        jobs = FileJobs.get(context);

        File root = new File(context.getFilesDir(), "conflict-ux-" + UUID.randomUUID());
        sourceDir = new File(root, "src");
        targetDir = new File(root, "dst");
        assertTrue(sourceDir.mkdirs());
        assertTrue(targetDir.mkdirs());
    }

    private static void resetSingleton(Class<?> cls, String fieldName) throws Exception {
        Field f = cls.getDeclaredField(fieldName);
        f.setAccessible(true);
        f.set(null, null);
    }

    private Models.MediaItem insertMedia(File dir, String rel, String name, byte[] bytes) throws Exception {
        File file = new File(dir, name);
        Files.write(file.toPath(), bytes);
        assertTrue(file.setLastModified(1700000000000L));
        Models.MediaItem m = new Models.MediaItem();
        m.name = name;
        m.path = file.getAbsolutePath();
        m.uri = Uri.fromFile(file).toString();
        m.mime = name.endsWith(".jpg") ? "image/jpeg" : "image/png";
        m.volume = LibrarySchema.volumeForPath(m.path);
        m.relativePath = StoragePaths.relativeDirectory(m.volume, dir);
        m.size = file.length();
        m.dateModified = file.lastModified();
        return db.getMedia(db.upsertMedia(m));
    }

    @Test
    public void sameDirectoryMoveAndIdenticalCopyAreMarkedSkippedAndNotRetried() throws Exception {
        Models.MediaItem item = insertMedia(sourceDir, "src/", "same.jpg", BYTES_A);
        StorageAccess.Ref srcRef = new StorageAccess.Ref(null, sourceDir);

        String moveTask = jobs.create("MOVE", Collections.singletonList(item.id), srcRef);
        jobs.run(moveTask, s -> {});
        FileJobs.Summary moveSum = jobs.summary(moveTask);
        assertNotNull(moveSum);
        assertEquals("COMPLETE", moveSum.status);
        assertEquals(1, moveSum.skipped);
        assertEquals(0, moveSum.failed);

        // Re-running must keep SKIPPED terminal state untouched.
        jobs.run(moveTask, s -> {});
        FileJobs.Summary afterRetry = jobs.summary(moveTask);
        assertNotNull(afterRetry);
        assertEquals(1, afterRetry.skipped);
        assertEquals(0, afterRetry.done);

        // Identical-content copy to targetDir -> SKIPPED
        insertMedia(targetDir, "dst/", "same.jpg", BYTES_A);
        StorageAccess.Ref dstRef = new StorageAccess.Ref(null, targetDir);
        String copyTask = jobs.create("COPY", Collections.singletonList(item.id), dstRef);
        jobs.run(copyTask, s -> {});
        FileJobs.Summary copySum = jobs.summary(copyTask);
        assertNotNull(copySum);
        assertEquals("COMPLETE", copySum.status);
        assertEquals(1, copySum.skipped);
        assertEquals(0, copySum.failed);
        List<FileJobs.Item> skippedItems = jobs.itemsByFilter(copyTask, "skipped", 0, 10);
        assertEquals(1, skippedItems.size());
        assertEquals("SKIPPED", skippedItems.get(0).status);
    }

    @Test
    public void sameStemDifferentExtensionMoveSilentlyMergesSharedXmpAndSyncsBothMedia() throws Exception {
        Models.MediaItem incomingPng = insertMedia(sourceDir, "src/", "hero.png", BYTES_A);
        db.addTagToMedia(incomingPng.id, "图A", "MANUAL", 1);
        db.addTagToMedia(incomingPng.id, "共有", "MANUAL", 1);
        db.setRating(incomingPng.id, 5);
        db.setFavorite(incomingPng.id, false);
        assertTrue(new SidecarManager(context, db).exportById(incomingPng.id));

        Models.MediaItem existingJpg = insertMedia(targetDir, "dst/", "hero.jpg", BYTES_B);
        String existingXmpText = "<?xpacket begin=\"\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n"
                + "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">\n"
                + "  <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n"
                + "    <rdf:Description rdf:about=\"\"\n"
                + "        xmlns:dc=\"http://purl.org/dc/elements/1.1/\"\n"
                + "        xmlns:xmp=\"http://ns.adobe.com/xap/1.0/\"\n"
                + "        xmlns:fstop=\"http://www.fstopapp.com/xmp/\"\n"
                + "        xmlns:crs=\"http://ns.adobe.com/camera-raw-settings/1.0/\"\n"
                + "        xmp:Rating=\"3\" fstop:favorite=\"1\" crs:Exposure2012=\"+0.30\">\n"
                + "      <dc:subject><rdf:Bag><rdf:li>图B</rdf:li><rdf:li>共有</rdf:li></rdf:Bag></dc:subject>\n"
                + "    </rdf:Description>\n"
                + "  </rdf:RDF>\n"
                + "</x:xmpmeta>\n"
                + "<?xpacket end=\"w\"?>";
        File dstXmp = new File(targetDir, "hero.xmp");
        Files.write(dstXmp.toPath(), existingXmpText.getBytes(StandardCharsets.UTF_8));
        db.addTagToMedia(existingJpg.id, "图B", "MANUAL", 1);
        db.addTagToMedia(existingJpg.id, "共有", "MANUAL", 1);
        db.setRating(existingJpg.id, 3);
        db.setFavorite(existingJpg.id, true);
        db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='SAVED' WHERE media_id=?", new Object[]{existingJpg.id});

        String taskId = jobs.create("MOVE", Collections.singletonList(incomingPng.id),
                new StorageAccess.Ref(null, targetDir));
        jobs.run(taskId, s -> {});

        FileJobs.Summary sum = jobs.summary(taskId);
        assertNotNull(sum);
        assertEquals("Must succeed silently without conflict", "COMPLETE", sum.status);
        assertEquals(1, sum.done);
        assertEquals(0, sum.failed);

        // Verify merged disk XMP has union tags, favorite=true, rating=5, and third-party crs field.
        byte[] mergedBytes = Files.readAllBytes(dstXmp.toPath());
        assertTrue(new String(mergedBytes, StandardCharsets.UTF_8).contains("+0.30"));
        XmpCodec.Data diskData = XmpCodec.read(mergedBytes);
        assertEquals(3, diskData.tags.size());
        assertTrue(diskData.tags.containsAll(Arrays.asList("图A", "图B", "共有")));
        assertEquals(Integer.valueOf(5), diskData.rating);
        assertEquals(Boolean.TRUE, diskData.favorite);

        // Verify both incomingPng and existingJpg in DB were synced to merged metadata & SAVED!
        Models.MediaItem movedPng = db.getMedia(incomingPng.id);
        Models.MediaItem syncedJpg = db.getMedia(existingJpg.id);
        assertEquals(5, movedPng.rating);
        assertTrue(movedPng.favorite);
        assertEquals(3, db.getTagsForMedia(movedPng.id).size());
        assertEquals(5, syncedJpg.rating);
        assertTrue(syncedJpg.favorite);
        assertEquals(3, db.getTagsForMedia(syncedJpg.id).size());

        // Source XMP should have been cleaned up since no other same-stem media remained in sourceDir.
        assertFalse(new File(sourceDir, "hero.xmp").exists());
    }

    @Test
    public void restoreConflictSupportsNumberingRetry() throws Exception {
        Models.MediaItem original = insertMedia(sourceDir, "src/", "dup.jpg", BYTES_A);
        new FileOperations(context).trash(original, new TaskUi.Progress(null, null));

        // Put a different file at the original path to force restore conflict.
        insertMedia(sourceDir, "src/", "dup.jpg", BYTES_B);

        String restoreTask = jobs.create("RESTORE", Collections.singletonList(original.id), null);
        jobs.run(restoreTask, s -> {});
        FileJobs.Summary first = jobs.summary(restoreTask);
        assertNotNull(first);
        assertEquals("PARTIAL", first.status);
        assertEquals(1, first.failed);

        // Re-run with numberConflicts=true!
        jobs.run(restoreTask, s -> {}, true);
        FileJobs.Summary second = jobs.summary(restoreTask);
        assertNotNull(second);
        assertEquals("COMPLETE", second.status);
        assertEquals(1, second.done);
        assertEquals(0, second.failed);

        Models.MediaItem restored = db.getMedia(original.id);
        assertNotNull(restored);
        assertEquals(0, deletedFlag(original.id));
        assertEquals("dup (1).jpg", restored.name);
        assertTrue(new File(sourceDir, "dup (1).jpg").exists());
        assertArrayEquals(BYTES_A, Files.readAllBytes(new File(sourceDir, "dup (1).jpg").toPath()));
    }

    @Test
    public void safeOverwriteTrashesCatalogedTargetAndProtectsUncatalogedFiles() throws Exception {
        // Case 1: Cataloged target -> moved to trash, incoming item committed.
        Models.MediaItem incoming = insertMedia(sourceDir, "src/", "cover.jpg", BYTES_A);
        Models.MediaItem existing = insertMedia(targetDir, "dst/", "cover.jpg", BYTES_B);
        StorageAccess.Ref dstRef = new StorageAccess.Ref(null, targetDir);

        String taskId = jobs.create("MOVE", Collections.singletonList(incoming.id), dstRef);
        jobs.run(taskId, s -> {});
        assertEquals("PARTIAL", jobs.summary(taskId).status);

        TransferConflictResolver.Outcome outcome = TransferConflictResolver.safeOverwrite(
                context, taskId, null, new TaskUi.Progress(null, null));
        assertEquals(1, outcome.resolved);
        assertEquals(0, outcome.failed);
        assertEquals("COMPLETE", jobs.summary(taskId).status);

        // Old target is safely in trash (deleted=1), new file is at targetDir/cover.jpg!
        assertEquals("Replaced target must be in recycle bin", 1, deletedFlag(existing.id));
        assertArrayEquals(BYTES_A, Files.readAllBytes(new File(targetDir, "cover.jpg").toPath()));

        // Case 2: Uncataloged external file -> protected, not deleted; then skipConflicts finishes task.
        Models.MediaItem incoming2 = insertMedia(sourceDir, "src/", "external.jpg", BYTES_A);
        File uncataloged = new File(targetDir, "external.jpg");
        Files.write(uncataloged.toPath(), BYTES_B);

        String task2 = jobs.create("MOVE", Collections.singletonList(incoming2.id), dstRef);
        jobs.run(task2, s -> {});
        assertEquals("PARTIAL", jobs.summary(task2).status);

        TransferConflictResolver.Outcome protectedOutcome = TransferConflictResolver.safeOverwrite(
                context, task2, null, new TaskUi.Progress(null, null));
        assertEquals(0, protectedOutcome.resolved);
        assertEquals(1, protectedOutcome.failed);
        assertArrayEquals("Uncataloged external file must not be deleted", BYTES_B, Files.readAllBytes(uncataloged.toPath()));

        TransferConflictResolver.Outcome skipOutcome = TransferConflictResolver.skipConflicts(context, task2, null);
        assertEquals(1, skipOutcome.skipped);
        assertEquals("COMPLETE", jobs.summary(task2).status);
    }

    private int deletedFlag(long mediaId) {
        try (android.database.Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT deleted FROM media WHERE id=?", new String[]{String.valueOf(mediaId)})) {
            return c.moveToFirst() ? c.getInt(0) : -1;
        }
    }
}
