package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Foreground-only, debounced event-driven incremental checks against the last successful scan. */
final class AutoScan {
    private static final long QUIET_MS = MediaContentObserver.DEFAULT_DEBOUNCE_MS;
    private static final long MIN_OBSERVER_INTERVAL_MS = 5_000L;
    private static final long MIN_POLL_INTERVAL_MS = 60_000L;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Executor worker = Executors.newSingleThreadExecutor();
    private static Activity foreground;
    private static boolean checking, pending, notified;
    private static long lastAutomatic = -MIN_POLL_INTERVAL_MS;
    private static final Runnable check = AutoScan::check;
    private static final MediaContentObserver observer = new MediaContentObserver(main, QUIET_MS, AutoScan::onObservedMediaChange);

    private static void onObservedMediaChange() {
        if (foreground == null) return;
        pending = true;
        notified = true;
        schedule(0);
    }

    static void resume(Activity activity) {
        if (foreground != null) pause(foreground);
        if (!MediaScanner.canRead(activity, false) && !MediaScanner.canRead(activity, true)) return;
        foreground = activity;
        observer.register(activity.getContentResolver());
        pending = true;
        schedule(400);
    }

    static void pause(Activity activity) {
        if (foreground != activity) return;
        foreground = null;
        observer.unregister(activity.getContentResolver());
        main.removeCallbacks(check);
    }

    static void scanFinished() {
        if (pending) schedule(QUIET_MS);
    }

    private static void schedule(long delay) {
        main.removeCallbacks(check);
        if (foreground != null) {
            if (delay <= 0) main.post(check);
            else main.postDelayed(check, delay);
        }
    }

    private static void check() {
        if (foreground == null || checking || !pending || ScanService.libraryRunning()) return;
        long cooldown = notified ? MIN_OBSERVER_INTERVAL_MS : MIN_POLL_INTERVAL_MS;
        long wait = cooldown - (SystemClock.elapsedRealtime() - lastAutomatic);
        // A new photo selection need not produce any MediaStore notification.
        // Only bypass the normal resume cooldown for limited access. Keep observer throttling.
        if (wait > 0 && (notified || !MediaScanner.limitedSelection(foreground))) {
            schedule(wait);
            return;
        }
        checking = true;
        pending = false;
        boolean observed = notified;
        notified = false;
        Context app = foreground.getApplicationContext();
        worker.execute(() -> {
            boolean needed = false;
            try {
                needed = new MediaScanner(app, AppDatabase.get(app)).needsScan(observed);
            } catch (Exception error) {
                android.util.Log.w("AutoScan", "Cannot check media changes", error);
            }
            boolean shouldScan = needed;
            main.post(() -> {
                checking = false;
                if (foreground == null) {
                    pending |= shouldScan;
                    notified |= observed && shouldScan;
                    return;
                }
                if (shouldScan) {
                    if (ScanService.libraryRunning()) {
                        pending = true;
                        notified |= observed;
                        return;
                    }
                    if (ScanService.request(foreground)) lastAutomatic = SystemClock.elapsedRealtime();
                }
                if (pending) schedule(QUIET_MS);
            });
        });
    }
}
