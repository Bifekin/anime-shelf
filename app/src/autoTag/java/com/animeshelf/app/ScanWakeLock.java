package com.animeshelf.app;

import android.content.Context;
import android.os.PowerManager;
import android.os.SystemClock;
import java.util.function.BooleanSupplier;

/**
 * Safe partial wake lock with bounded lease renewal and thermal pacing helpers shared by
 * long-running background indexing/recognition foreground services.
 */
public final class ScanWakeLock {
    private static final long LEASE_MS = 2L * 60L * 60L * 1000L; // 2 hours
    private static final long RENEW_AFTER_MS = 90L * 60L * 1000L; // 90 minutes

    private final PowerManager.WakeLock wakeLock;
    private long acquiredAt;

    private ScanWakeLock(PowerManager.WakeLock wakeLock, long acquiredAt) {
        this.wakeLock = wakeLock;
        this.acquiredAt = acquiredAt;
    }

    public static ScanWakeLock acquire(Context context, String tag) {
        PowerManager.WakeLock wl = null;
        long now = SystemClock.elapsedRealtime();
        try {
            PowerManager pm = context.getSystemService(PowerManager.class);
            if (pm != null) {
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, context.getPackageName() + ":" + tag);
                wl.setReferenceCounted(false);
                wl.acquire(LEASE_MS);
            }
        } catch (RuntimeException ignored) {
            wl = null;
        }
        return new ScanWakeLock(wl, now);
    }

    public void renewIfNeeded() {
        if (wakeLock == null) return;
        long now = SystemClock.elapsedRealtime();
        if (now - acquiredAt < RENEW_AFTER_MS) return;
        try {
            wakeLock.acquire(LEASE_MS);
            acquiredAt = now;
        } catch (RuntimeException ignored) {
        }
    }

    public void release() {
        if (wakeLock == null) return;
        try {
            if (wakeLock.isHeld()) wakeLock.release();
        } catch (RuntimeException ignored) {
        }
    }

    public boolean isHeld() {
        if (wakeLock == null) return false;
        try {
            return wakeLock.isHeld();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    public static long thermalCooldownMs(Context context) {
        try {
            PowerManager pm = context.getSystemService(PowerManager.class);
            if (pm == null) return 0L;
            int status = pm.getCurrentThermalStatus();
            if (status >= PowerManager.THERMAL_STATUS_SEVERE) return 300L;
            if (status >= PowerManager.THERMAL_STATUS_MODERATE) return 150L;
        } catch (RuntimeException ignored) {
        }
        return 0L;
    }

    public static void sleepInterruptible(long ms, BooleanSupplier stop) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + ms;
        while (!stop.getAsBoolean() && !Thread.currentThread().isInterrupted()) {
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0L) return;
            Thread.sleep(Math.min(50L, remaining));
        }
    }
}
