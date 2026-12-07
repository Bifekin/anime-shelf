package com.animeshelf.app;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import java.io.File;
import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class StartupUpgradeAsyncTest {
    private Context context;

    @Before
    public void setup() throws Exception {
        new ActivitySmokeTest().setup();
        context = RuntimeEnvironment.getApplication();
        File backups = new File(context.getFilesDir(), "migration-backups");
        if (backups.isDirectory()) {
            File[] files = backups.listFiles();
            if (files != null) {
                for (File f : files) f.delete();
            }
        }
    }

    private static void resetDatabaseSingleton() throws Exception {
        Field singleton = AppDatabase.class.getDeclaredField("INSTANCE");
        singleton.setAccessible(true);
        AppDatabase old = (AppDatabase) singleton.get(null);
        if (old != null) old.close();
        singleton.set(null, null);
    }

    @Test
    public void coldStartDatabaseUpgradeRunsOffMainThreadAndCreatesSingleFastPreUpgradeBackup() throws Exception {
        // Seed a valid database with 1 media item, then set user_version = 23 on disk.
        AppDatabase initial = AppDatabase.get(context);
        Models.MediaItem media = new Models.MediaItem();
        media.name = "upgrade_sample.png";
        media.uri = "content://upgrade-test/1";
        media.relativePath = "Pictures/Upgrade/";
        media.dateModified = 1700000000000L;
        media.size = 2048;
        media.width = 200;
        media.height = 200;
        long mediaId = initial.upsertMedia(media);
        assertTrue(mediaId > 0);
        resetDatabaseSingleton();

        File dbFile = context.getDatabasePath(AppDatabase.DB_NAME);
        assertTrue(dbFile.isFile());
        try (SQLiteDatabase raw = SQLiteDatabase.openDatabase(dbFile.getPath(), null, SQLiteDatabase.OPEN_READWRITE)) {
            raw.setVersion(AppDatabase.DB_VERSION - 1);
            // Force WAL checkpoint so user_version is reflected in the main SQLite header bytes 60..63.
            try (android.database.Cursor c = raw.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)) {
                if (c != null) c.moveToFirst();
            }
        }

        assertEquals(AppDatabase.DB_VERSION - 1, AppDatabase.peekFileVersion(context));
        assertTrue(AppDatabase.needsUpgrade(context));

        CountDownLatch gate = new CountDownLatch(1);
        TaskUi.worker.execute(() -> {
            try {
                gate.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });
        try (ActivityController<MainActivity> host = Robolectric.buildActivity(MainActivity.class).create().start().resume()) {
            MainActivity activity = host.get();
            // UI thread must NOT have synchronously opened or upgraded SQLite.
            assertFalse("Main thread must not synchronously open DB during cold start upgrade",
                    AppDatabase.get(context).isOpened());
            assertTrue((Boolean) ReflectionHelpers.getField(activity, "recoveringStartup"));
            TextView status = ReflectionHelpers.getField(activity, "startupStatusView");
            assertNotNull(status);
            assertEquals(View.VISIBLE, status.getVisibility());
            assertEquals(context.getString(R.string.startup_upgrading_library), status.getText().toString());

            // Release background worker and wait for upgrade + UI completion.
            gate.countDown();
            TaskUi.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            assertFalse((Boolean) ReflectionHelpers.getField(activity, "recoveringStartup"));
            assertNull(ReflectionHelpers.getField(activity, "startupStatusView"));
            assertTrue(AppDatabase.get(context).isOpened());
            assertEquals(AppDatabase.DB_VERSION, AppDatabase.get(context).getReadableDatabase().getVersion());
            assertNotNull(AppDatabase.get(context).getMedia(mediaId));

            // Pre-upgrade fast snapshot should have created exactly ONE schema-23 backup file (not duplicated in onUpgrade).
            File backups = new File(context.getFilesDir(), "migration-backups");
            File[] files = backups.listFiles((dir, name) ->
                    name.startsWith("schema-" + (AppDatabase.DB_VERSION - 1) + "-") && name.endsWith(".db"));
            assertNotNull(files);
            assertEquals("Expected exactly 1 pre-upgrade snapshot file", 1, files.length);
            assertTrue(files[0].length() > 0);
        } finally {
            gate.countDown();
        }
    }

    @Test
    public void normalColdStartDelaysLoadingPlaceholderToAvoidFlicker() throws Exception {
        // Initialize DB at current version, then reset singleton to simulate cold process launch.
        AppDatabase.get(context).getWritableDatabase();
        resetDatabaseSingleton();
        assertFalse(AppDatabase.needsUpgrade(context));

        CountDownLatch gate = new CountDownLatch(1);
        TaskUi.worker.execute(() -> {
            try {
                gate.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });
        try (ActivityController<MainActivity> host = Robolectric.buildActivity(MainActivity.class).create().start().resume()) {
            MainActivity activity = host.get();
            assertFalse(AppDatabase.get(context).isOpened());
            assertTrue((Boolean) ReflectionHelpers.getField(activity, "recoveringStartup"));
            TextView status = ReflectionHelpers.getField(activity, "startupStatusView");
            assertNotNull(status);
            assertEquals("Normal cold start should keep placeholder invisible for first 180ms",
                    View.INVISIBLE, status.getVisibility());
            assertEquals(context.getString(R.string.startup_loading_library), status.getText().toString());

            // After 200ms with DB still loading, the placeholder becomes visible.
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS);
            assertEquals(View.VISIBLE, status.getVisibility());

            gate.countDown();
            TaskUi.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            assertFalse((Boolean) ReflectionHelpers.getField(activity, "recoveringStartup"));
            assertTrue(AppDatabase.get(context).isOpened());
        } finally {
            gate.countDown();
        }
    }
}
