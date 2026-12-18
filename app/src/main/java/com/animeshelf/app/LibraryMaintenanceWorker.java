package com.animeshelf.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Idle & charging periodic maintenance worker backed by Jetpack WorkManager.
 * Performs SQLite query-planner optimization, bigram index sync, thumbnail cache trim/warmup,
 * optional expired-trash cleanup, and AI/image-search vector cache compaction.
 */
public final class LibraryMaintenanceWorker extends Worker {
    static final String UNIQUE_WORK_NAME = "animeshelf_idle_maintenance";
    static final String PREFS_NAME = "maintenance";
    static final String KEY_TRASH_RETENTION_DAYS = "trashRetentionDays";
    static final String KEY_LAST_RUN_AT = "lastRunAt";
    static final String KEY_LAST_PURGED = "lastPurgedCount";
    static final String KEY_LAST_WARMED = "lastWarmedCount";
    private static final String TAG = "LibraryMaintenance";
    private static final int MAX_WARMUP_ITEMS = 24;
    private static final int WARMUP_THUMB_EDGE = 256;
    private static final long DAY_MS = 24L * 60L * 60L * 1000L;

    public LibraryMaintenanceWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    static Constraints maintenanceConstraints() {
        return new Constraints.Builder()
                .setRequiresCharging(true)
                .setRequiresDeviceIdle(true)
                .build();
    }

    static PeriodicWorkRequest buildRequest() {
        return new PeriodicWorkRequest.Builder(
                LibraryMaintenanceWorker.class,
                24, TimeUnit.HOURS,
                4, TimeUnit.HOURS)
                .setConstraints(maintenanceConstraints())
                .addTag(UNIQUE_WORK_NAME)
                .build();
    }

    static void schedule(Context context) {
        if (context == null) return;
        try {
            WorkManager.getInstance(context.getApplicationContext()).enqueueUniquePeriodicWork(
                    UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    buildRequest());
        } catch (IllegalStateException error) {
            Log.w(TAG, "WorkManager unavailable for maintenance scheduling", error);
        }
    }

    static int trashRetentionDays(Context context) {
        return Math.max(0, context.getSharedPreferences(PREFS_NAME, 0).getInt(KEY_TRASH_RETENTION_DAYS, 0));
    }

    static void setTrashRetentionDays(Context context, int days) {
        context.getSharedPreferences(PREFS_NAME, 0).edit()
                .putInt(KEY_TRASH_RETENTION_DAYS, Math.max(0, days))
                .apply();
    }

    @NonNull
    @Override
    public Result doWork() {
        Context app = getApplicationContext();
        if (LibraryHandoff.holdMaintenance(app)) return Result.success();
        AppDatabase db = AppDatabase.get(app);
        int purged = 0;
        int warmed = 0;

        try {
            if (isStopped()) return Result.retry();
            optimizeDatabase(db);

            if (isStopped()) return Result.retry();
            if (!HandoffAccess.holdTrash(app)) purged = purgeExpiredTrash(app, db);

            if (isStopped()) return Result.retry();
            warmed = maintainThumbnails(app, db);

            if (isStopped()) return Result.retry();
            compactImageSearchCache(app, db);

            SharedPreferences prefs = app.getSharedPreferences(PREFS_NAME, 0);
            prefs.edit()
                    .putLong(KEY_LAST_RUN_AT, System.currentTimeMillis())
                    .putInt(KEY_LAST_PURGED, purged)
                    .putInt(KEY_LAST_WARMED, warmed)
                    .apply();
            return Result.success();
        } catch (Throwable error) {
            Log.w(TAG, "Idle maintenance encountered error", error);
            return Result.retry();
        }
    }

    private void optimizeDatabase(AppDatabase db) {
        GlobalSearch.syncBigrams(db);
        if (isStopped()) return;
        SQLiteDatabase sql = db.getWritableDatabase();
        try {
            LibrarySchema.retireMediaTagPrefix(sql);
        } catch (android.database.sqlite.SQLiteFullException | android.database.sqlite.SQLiteDatabaseLockedException e) {
            Log.w(TAG, "Postponing optional tag index cleanup");
        }
        if (isStopped()) return;
        try (Cursor ignored = sql.rawQuery("PRAGMA optimize", null)) {
            if (ignored.moveToFirst()) {
                // Statement executed.
            }
        }
    }

    private int purgeExpiredTrash(Context app, AppDatabase db) {
        int retentionDays = trashRetentionDays(app);
        if (retentionDays <= 0) return 0;
        long cutoff = System.currentTimeMillis() - retentionDays * DAY_MS;
        List<Long> expired = new ArrayList<>();
        try (Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT id, path FROM media WHERE deleted = 1 AND offline = 0", null)) {
            while (c.moveToNext()) {
                if (isStopped()) return 0;
                long id = c.getLong(0);
                String path = c.getString(1);
                if (path == null || path.isEmpty()) continue;
                File file = new File(path);
                File bucket = file.getParentFile();
                long bucketStamp = bucket != null && bucket.exists() ? bucket.lastModified() : file.lastModified();
                if (bucketStamp > 0 && bucketStamp <= cutoff) {
                    expired.add(id);
                }
            }
        }
        if (expired.isEmpty()) return 0;
        TrashPurger purger = new TrashPurger(app);
        TaskUi.Progress progress = new TaskUi.Progress(null, null);
        int count = 0;
        for (long id : expired) {
            if (isStopped()) {
                progress.cancelled = true;
                break;
            }
            try {
                purger.purge(id, progress);
                count++;
            } catch (Exception ignored) {
                // Keep item intact for manual review/retry if verification fails.
            }
        }
        return count;
    }

    private int maintainThumbnails(Context app, AppDatabase db) {
        ThumbnailLoader loader = ThumbnailLoader.get(app);
        loader.trimDisk();
        PerformanceBudget.refresh(app);
        if (isStopped() || !PerformanceBudget.allowWarmup()) return 0;
        List<Models.MediaItem> recent = db.rawMedia(
                "SELECT * FROM media WHERE deleted = 0 AND offline = 0 AND hidden=0 AND excluded=0 ORDER BY effective_time DESC, id DESC LIMIT ?",
                new String[]{Integer.toString(MAX_WARMUP_ITEMS)},
                false);
        int warmed = 0;
        for (Models.MediaItem item : recent) {
            if (isStopped() || !PerformanceBudget.allowWarmup()) break;
            if (item == null || item.uri == null || item.uri.isEmpty()) continue;
            loader.prefetch(item, WARMUP_THUMB_EDGE);
            warmed++;
        }
        return warmed;
    }

    private void compactImageSearchCache(Context app, AppDatabase db) {
        try {
            com.animeshelf.app.imagesearch.ImageSearchVectorCache.compactNow(app, new ImageSearchIndex(db));
        } finally {
            com.animeshelf.app.imagesearch.ImageSearchModel.releaseIdle();
        }
    }
}
