package com.animeshelf.app;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentCallbacks2;
import android.os.Build;
import android.os.Bundle;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.os.StrictMode;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class GalleryApplication extends Application implements androidx.work.Configuration.Provider {
    @Override @androidx.annotation.NonNull
    public androidx.work.Configuration getWorkManagerConfiguration() {
        return new androidx.work.Configuration.Builder().build();
    }

    private static final int MAX_CRASH_LOGS = 10;
    private static final long ANR_TIMEOUT_MS = 4_000L;
    private static final Pattern STORAGE_EMULATED_PATH =
            Pattern.compile("/storage/emulated/\\d+");
    private static final Pattern STORAGE_VOLUME_PATH =
            Pattern.compile("/storage/(?:self/primary|(?!emulated\\b|self\\b)[A-Za-z0-9._-]+)(?=/)");
    private static final Pattern SDCARD_PATH =
            Pattern.compile("(?<![A-Za-z0-9._-])/(?:mnt/)?sdcard(?=/|\\b)");
    private static final Pattern WINDOWS_USER_PATH =
            Pattern.compile("[A-Za-z]:[/\\\\]Users[/\\\\][^/\\\\\\s'\"()\\[\\],;:]+");
    private static final Pattern UNIX_USER_PATH =
            Pattern.compile("(?<![A-Za-z0-9._-])/(?:Users|home)/[^/\\s'\"()\\[\\],;:]+");

    final TaskFeedback taskFeedback = new TaskFeedback(this);
    private static volatile boolean crashLoggerInstalled;
    private volatile int startedActivities;
    private Thread anrWatchdog;

    static String sanitizeDiagnosticText(String text) {
        if (text == null || text.isEmpty()) return "";
        String out = STORAGE_EMULATED_PATH.matcher(text).replaceAll("<storage>");
        out = STORAGE_VOLUME_PATH.matcher(out).replaceAll("<storage>");
        out = SDCARD_PATH.matcher(out).replaceAll("<storage>");
        out = WINDOWS_USER_PATH.matcher(out).replaceAll("<storage>");
        out = UNIX_USER_PATH.matcher(out).replaceAll("<storage>");
        return out;
    }

    /** Exports a sanitized diagnostic ZIP bundle (summary, device info, crash/ANR logs) with zero PII. */
    public static File exportDiagnosticBundle(android.content.Context context, String summary) throws IOException {
        File outDir = new File(context.getCacheDir(), "diagnostics");
        if (!outDir.exists() && !outDir.mkdirs()) {
            throw new IOException("Cannot create diagnostics directory");
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        File zipFile = new File(outDir, "animeshelf-diagnostics-" + stamp + ".zip");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipFile))) {
            writeZipText(zos, "summary.txt", sanitizeDiagnosticText(summary == null ? "" : summary));
            String deviceInfo = "app=" + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n"
                    + "schema=" + AppDatabase.DB_VERSION + "\n"
                    + "sdk=" + Build.VERSION.SDK_INT + "\n"
                    + "device=" + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                    + "abis=" + Arrays.toString(Build.SUPPORTED_ABIS) + "\n";
            writeZipText(zos, "device.txt", sanitizeDiagnosticText(deviceInfo));

            File crashDir = new File(context.getFilesDir(), "crashes");
            File[] logs = crashDir.listFiles((d, name) -> name.endsWith(".log"));
            if (logs != null) {
                Arrays.sort(logs, Comparator.comparingLong(File::lastModified).reversed());
                for (File log : logs) {
                    String raw = new String(Files.readAllBytes(log.toPath()), StandardCharsets.UTF_8);
                    writeZipText(zos, "logs/" + log.getName(), sanitizeDiagnosticText(raw));
                }
            }
        }
        return zipFile;
    }

    private static void writeZipText(ZipOutputStream zos, String entryName, String content) throws IOException {
        zos.putNextEntry(new ZipEntry(entryName));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        installCrashLogger();
        PerformanceBudget.startProcess();
        installForegroundTracking();
        if (!"robolectric".equalsIgnoreCase(Build.FINGERPRINT) && getPackageName().equals(Application.getProcessName())) {
            // Existing periodic work remains scheduled. Do not open WorkManager's database
            // while the first activity is inflating, or in the isolated accelerator process.
            new Handler(Looper.getMainLooper()).postDelayed(
                    () -> TaskUi.worker.execute(() -> LibraryMaintenanceWorker.schedule(this)), 4000L);
        }
        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(new StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build());
            StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder()
                    .detectLeakedClosableObjects()
                    .detectLeakedSqlLiteObjects()
                    .penaltyLog()
                    .build());
            if (!"robolectric".equalsIgnoreCase(Build.FINGERPRINT)) {
                installAnrWatchdog();
            }
        }
    }

    @Override
    public void onTerminate() {
        Thread w = anrWatchdog;
        if (w != null) {
            w.interrupt();
            anrWatchdog = null;
        }
        super.onTerminate();
    }

    private void installForegroundTracking() {
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override public void onActivityStarted(Activity activity) { startedActivities++; Haptics.install(activity); }
            @Override public void onActivityStopped(Activity activity) { startedActivities = Math.max(0, startedActivities - 1); }
            @Override public void onActivityCreated(Activity activity, Bundle savedInstanceState) {}
            @Override public void onActivityResumed(Activity activity) { Haptics.install(activity); }
            @Override public void onActivityPaused(Activity activity) {}
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle outState) {}
            @Override public void onActivityDestroyed(Activity activity) {}
        });
    }

    private void installAnrWatchdog() {
        final Handler mainHandler = new Handler(Looper.getMainLooper());
        Thread watchdog = new Thread(() -> {
            final AtomicBoolean responded = new AtomicBoolean(false);
            final Runnable ping = () -> responded.set(true);
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(ANR_TIMEOUT_MS);
                } catch (InterruptedException e) {
                    return;
                }
                if (startedActivities <= 0 || Debug.isDebuggerConnected()) continue;
                responded.set(false);
                mainHandler.post(ping);
                try {
                    Thread.sleep(ANR_TIMEOUT_MS);
                } catch (InterruptedException e) {
                    return;
                }
                if (!responded.get() && startedActivities > 0 && !Debug.isDebuggerConnected()) {
                    writeMainThreadStallLog();
                }
            }
        }, "AnrWatchdog");
        watchdog.setDaemon(true);
        anrWatchdog = watchdog;
        watchdog.start();
    }

    private void writeMainThreadStallLog() {
        Thread main = Looper.getMainLooper().getThread();
        StringBuilder sb = new StringBuilder();
        sb.append("main_thread_stall_ms=").append(ANR_TIMEOUT_MS).append('\n');
        for (StackTraceElement el : main.getStackTrace()) {
            sb.append("  at ").append(el).append('\n');
        }
        writeDiagnosticFile("anr-", sb.toString());
    }

    private void installCrashLogger() {
        if (crashLoggerInstalled) return;
        crashLoggerInstalled = true;
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                writeCrashLog(thread, throwable);
            } catch (Throwable ignored) {
            }
            if (previous != null) {
                previous.uncaughtException(thread, throwable);
            }
        });
    }

    private void writeCrashLog(Thread thread, Throwable throwable) {
        StringWriter sw = new StringWriter();
        throwable.printStackTrace(new PrintWriter(sw));
        String body = "thread=" + (thread == null ? "unknown" : thread.getName()) + "\n\n" + sw;
        writeDiagnosticFile("crash-", body);
    }

    private void writeDiagnosticFile(String prefix, String body) {
        File dir = new File(getFilesDir(), "crashes");
        if (!dir.exists() && !dir.mkdirs()) return;
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(new Date());
        File out = new File(dir, prefix + stamp + ".log");
        String report = "time=" + stamp
                + "\nversion=" + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")"
                + "\nschema=" + AppDatabase.DB_VERSION
                + "\nsdk=" + Build.VERSION.SDK_INT + " (" + Build.MANUFACTURER + " " + Build.MODEL + ")"
                + "\n" + body;
        String sanitized = sanitizeDiagnosticText(report);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(sanitized.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
        File[] logs = dir.listFiles((d, name) -> name.endsWith(".log"));
        if (logs != null && logs.length > MAX_CRASH_LOGS) {
            Arrays.sort(logs, Comparator.comparingLong(File::lastModified));
            for (int i = 0; i < logs.length - MAX_CRASH_LOGS; i++) {
                logs[i].delete();
            }
        }
    }

    private void releaseIdleModels() {
        com.animeshelf.app.imagesearch.ImageSearchModel.releaseIdle();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        PerformanceBudget.trim(level);
        ThumbnailLoader.trim(level);
        ThumbnailGlyphs.trim();
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            releaseIdleModels();
        }
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        PerformanceBudget.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL);
        ThumbnailLoader.trim();
        ThumbnailGlyphs.trim();
        releaseIdleModels();
    }
}
