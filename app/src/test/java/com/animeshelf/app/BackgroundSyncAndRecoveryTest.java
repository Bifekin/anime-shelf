package com.animeshelf.app;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import androidx.work.Configuration;
import androidx.work.ListenableWorker;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import androidx.work.testing.SynchronousExecutor;
import androidx.work.testing.TestWorkerBuilder;
import androidx.work.testing.WorkManagerTestInitHelper;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class BackgroundSyncAndRecoveryTest {
    private Context context;
    private AppDatabase db;

    @Before
    public void setup() throws Exception {
        LibraryDatabaseTest reset = new LibraryDatabaseTest();
        reset.setup();
        context = reset.context;
        db = reset.db;
    }

    @Test
    public void workManagerSchedulesPeriodicMaintenanceWithChargingAndIdleConstraints() throws Exception {
        Configuration config = new Configuration.Builder()
                .setExecutor(new SynchronousExecutor())
                .build();
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config);

        LibraryMaintenanceWorker.schedule(context);
        LibraryMaintenanceWorker.schedule(context);

        List<WorkInfo> infos = WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(LibraryMaintenanceWorker.UNIQUE_WORK_NAME)
                .get();
        assertEquals(1, infos.size());
        WorkInfo info = infos.get(0);
        assertTrue(info.getConstraints().requiresCharging());
        assertTrue(info.getConstraints().requiresDeviceIdle());
        assertEquals(WorkInfo.State.ENQUEUED, info.getState());
    }

    @Test
    public void maintenanceBeforeFirstLaunchDoesNotCreateAnEmptyLibrary() {
        db.close();
        assertTrue(context.deleteDatabase(AppDatabase.DB_NAME));
        LibraryMaintenanceWorker worker = TestWorkerBuilder.from(
                context, LibraryMaintenanceWorker.class, new SynchronousExecutor()).build();
        assertEquals(ListenableWorker.Result.success(), worker.doWork());
        assertFalse(context.getDatabasePath(AppDatabase.DB_NAME).exists());
    }

    @Test
    public void maintenanceWorkerOptimizesDbSyncsBigramsAndPurgesOnlyExpiredTrash() throws Exception {
        // Insert an active media item with CJK name and clear bigrams to verify rebuild
        Models.MediaItem active = new Models.MediaItem();
        active.uri = "content://maintenance/active.png";
        active.name = "星空少女.png";
        active.relativePath = "Pictures/Anime/";
        active.id = db.upsertMedia(active);
        db.getWritableDatabase().delete("media_bigrams", null, null);

        // Create two trashed items: one expired (40 days old) and one fresh (2 days old)
        Models.MediaItem expired = createTrashedItem("expired.png", 40L);
        Models.MediaItem fresh = createTrashedItem("fresh.png", 2L);

        LibraryMaintenanceWorker.setTrashRetentionDays(context, 30);

        LibraryMaintenanceWorker worker = TestWorkerBuilder.from(
                context,
                LibraryMaintenanceWorker.class,
                Executors.newSingleThreadExecutor()).build();
        ListenableWorker.Result result = worker.doWork();
        assertEquals(ListenableWorker.Result.success(), result);

        // Bigrams were synchronized for active item
        try (Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM media_bigrams WHERE media_id=?",
                new String[]{Long.toString(active.id)})) {
            assertTrue(c.moveToFirst());
            assertTrue("Expected bigrams synced for active item", c.getInt(0) > 0);
        }

        // Expired trashed item was purged, fresh trashed item and active item remain intact
        assertNull("Expired trash must be purged", db.getMedia(expired.id));
        assertFalse("Expired trash file must be deleted", new File(expired.path).exists());
        assertNotNull("Fresh trash must survive", db.getMedia(fresh.id));
        assertTrue("Fresh trash file must survive", new File(fresh.path).exists());
        assertNotNull("Active item must survive", db.getMedia(active.id));
        assertEquals(1, context.getSharedPreferences(LibraryMaintenanceWorker.PREFS_NAME, 0)
                .getInt(LibraryMaintenanceWorker.KEY_LAST_PURGED, -1));
    }

    @Test
    public void mediaContentObserverDebouncesBurstsAndIgnoresNonMediaUris() {
        Handler main = new Handler(Looper.getMainLooper());
        AtomicInteger triggers = new AtomicInteger();
        MediaContentObserver observer = new MediaContentObserver(main, 1_500L, triggers::incrementAndGet);
        ContentResolver resolver = context.getContentResolver();
        observer.register(resolver);
        assertTrue(observer.isRegistered());

        // Non-media audio URI must be ignored
        observer.onChange(false, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI);
        assertEquals(0, observer.pendingEventCount());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000));
        assertEquals(0, triggers.get());

        // Rapid burst of 10 image/video updates within 500ms coalesces into exactly 1 callback
        for (int i = 0; i < 10; i++) {
            Uri uri = (i % 2 == 0)
                    ? Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Integer.toString(i + 1))
                    : Uri.withAppendedPath(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, Integer.toString(i + 1));
            observer.onChange(false, uri);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50));
        }
        assertEquals(0, triggers.get());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_600));
        assertEquals(1, triggers.get());

        // Unregister cancels any pending debounced trigger
        observer.onChange(false, MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
        observer.unregister(resolver);
        assertFalse(observer.isRegistered());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000));
        assertEquals(1, triggers.get());
    }

    @Test
    public void fileJobsRecoverIdempotentlyAfterStagingCommittedAndPurgingPowerLoss() throws Exception {
        Feedback49Test fixture = new Feedback49Test();
        fixture.setup();
        File targetDir = fixture.target();
        FileJobs jobs = FileJobs.get(context);

        // 1) STAGING power loss: sudden process kill right after IMAGE_COPIED (before DB commit)
        Models.MediaItem stagingItem = fixture.media("powerloss-staging.jpg");
        byte[] stagingBytes = Files.readAllBytes(new File(stagingItem.path).toPath());
        String stagingTask = jobs.create("COPY", Collections.singletonList(stagingItem.id), new StorageAccess.Ref(null, targetDir));
        FileJobs.Item stagingRow = jobs.items(stagingTask).get(0);
        FileOperations crashAtStaging = new FileOperations(context);
        crashAtStaging.taskItem = stagingRow.id;
        crashAtStaging.checkpoint = (point, job) -> {
            if ("IMAGE_COPIED".equals(point)) throw new Error("Simulated power loss at STAGING");
        };
        try {
            crashAtStaging.transferLocked(stagingItem, new StorageAccess.Ref(null, targetDir), stagingItem.name, false, 0, "COPY", null);
            fail("Expected simulated STAGING crash");
        } catch (Error expected) {
            assertTrue(expected.getMessage().contains("STAGING"));
        }
        assertEquals(1, FileOperations.recoverableCount(context));
        jobs.state(stagingTask, "RUNNING");

        jobs.run(stagingTask, msg -> {});
        assertEquals("COMPLETE", jobs.summary(stagingTask).status);
        assertEquals(0, FileOperations.recoverableCount(context));
        File copiedDest = new File(targetDir, "powerloss-staging.jpg");
        assertTrue("Original source must remain intact", new File(stagingItem.path).exists());
        assertTrue("Destination copy must succeed after STAGING recovery", copiedDest.exists());
        assertArrayEquals("Bytes must match with 0 data loss", stagingBytes, Files.readAllBytes(copiedDest.toPath()));

        // 2) COMMITTED power loss: sudden process kill right after COMMITTED (before source cleanup & item DONE)
        Models.MediaItem committedItem = fixture.media("powerloss-committed.jpg");
        File committedSrc = new File(committedItem.path);
        byte[] committedBytes = Files.readAllBytes(committedSrc.toPath());
        String committedTask = jobs.create("MOVE", Collections.singletonList(committedItem.id), new StorageAccess.Ref(null, targetDir));
        FileJobs.Item committedRow = jobs.items(committedTask).get(0);
        FileOperations crashAtCommitted = new FileOperations(context);
        crashAtCommitted.taskItem = committedRow.id;
        crashAtCommitted.checkpoint = (point, job) -> {
            if ("COMMITTED".equals(point)) throw new Error("Simulated power loss at COMMITTED");
        };
        try {
            crashAtCommitted.transferLocked(committedItem, new StorageAccess.Ref(null, targetDir), committedItem.name, true, 0, "MOVE", null);
            fail("Expected simulated COMMITTED crash");
        } catch (Error expected) {
            assertTrue(expected.getMessage().contains("COMMITTED"));
        }
        assertEquals(1, FileOperations.recoverableCount(context));
        jobs.state(committedTask, "RUNNING");

        jobs.run(committedTask, msg -> {});
        assertEquals("COMPLETE", jobs.summary(committedTask).status);
        assertEquals(0, FileOperations.recoverableCount(context));
        File movedDest = new File(targetDir, "powerloss-committed.jpg");
        assertTrue("Committed destination must survive", movedDest.exists());
        assertFalse("Original moved source must be cleaned after COMMITTED recovery", committedSrc.exists());
        assertArrayEquals("Committed destination bytes intact", committedBytes, Files.readAllBytes(movedDest.toPath()));

        // 3) PURGING power loss: file already deleted during purge before DB row cleared -> resumes idempotently
        Models.MediaItem purgingItem = createTrashedItem("powerloss-purge.png", 5L);
        String purgeTask = jobs.create("PURGE", Collections.singletonList(purgingItem.id), null);
        TrashPurger purger = new TrashPurger(context);
        StorageAccess.Ref bucketRef = TrashPurger.privateDirectory(context, purgingItem);
        JSONObject purgeManifest = purger.prepare(purgingItem, bucketRef);
        new FileOperations(context).journal(purgingItem.id, "PURGE", bucketRef, bucketRef, purgeManifest, "PURGING");
        assertTrue(new File(purgingItem.path).delete());
        jobs.state(purgeTask, "RUNNING");

        jobs.run(purgeTask, msg -> {});
        assertEquals("COMPLETE", jobs.summary(purgeTask).status);
        assertNull("Purged DB record must be cleanly removed after recovery", db.getMedia(purgingItem.id));
    }

    private Models.MediaItem createTrashedItem(String name, long ageDays) throws Exception {
        Models.MediaItem item = new Models.MediaItem();
        item.name = name;
        item.uri = "content://temp-placeholder/" + name;
        item.relativePath = "Pictures/Test/";
        item.size = 12;
        item.dateModified = System.currentTimeMillis();
        item.id = db.upsertMedia(item);

        File root = TrashPurger.root(context);
        File bucket = new File(root, item.id + "-1");
        assertTrue(bucket.exists() || bucket.mkdirs());
        File trashedFile = new File(bucket, name);
        Files.write(trashedFile.toPath(), ("data-" + name).getBytes(StandardCharsets.UTF_8));
        long stamp = System.currentTimeMillis() - ageDays * 24L * 60L * 60L * 1000L;
        assertTrue(trashedFile.setLastModified(stamp));
        assertTrue(bucket.setLastModified(stamp));

        String fileUri = Uri.fromFile(trashedFile).toString();
        db.getWritableDatabase().execSQL(
                "UPDATE media SET deleted=1, offline=0, uri=?, path=?, size=? WHERE id=?",
                new Object[]{fileUri, trashedFile.getAbsolutePath(), trashedFile.length(), item.id});
        return db.getMedia(item.id);
    }
}
