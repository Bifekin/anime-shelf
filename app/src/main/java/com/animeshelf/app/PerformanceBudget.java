package com.animeshelf.app;

import android.app.ActivityManager;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.os.PowerManager;
import android.os.SystemClock;
import java.util.concurrent.atomic.AtomicInteger;

/** Process-local resource policy. The hot paths read only primitives, never a service or preference. */
public final class PerformanceBudget {
    public enum Mode {
        BALANCED("balanced"), BROWSE("browse"), PROCESS("process");
        final String code;
        Mode(String value) { code=value; }
        static Mode parse(String value) {
            if (BROWSE.code.equals(value)) return BROWSE;
            if (PROCESS.code.equals(value)) return PROCESS;
            return BALANCED;
        }
    }

    private static final String KEY="performanceMode";
    private static final AtomicInteger jobs=new AtomicInteger();
    private static volatile Mode mode=Mode.BALANCED;
    private static volatile long activeUntil,trimUntil,nextCheck;
    private static volatile boolean conserve;

    static Mode bind(Context context) {
        try { return mode=Mode.parse(context.getSharedPreferences("display",0).getString(KEY,null)); }
        catch (ClassCastException unknown) { return mode=Mode.BALANCED; }
    }

    static void choose(Context context,Mode choice) {
        context.getSharedPreferences("display",0).edit().putString(KEY,choice.code).apply();
        mode=choice;
    }

    static void startProcess() {
        // The application owns the lifetime of all cached pressure and interaction signals.
        activeUntil=trimUntil=nextCheck=0;
        conserve=false;
        mode=Mode.BALANCED;
    }

    public static void interaction() {
        long now=SystemClock.uptimeMillis();
        if (activeUntil-now<400L) activeUntil=now+600L;
    }

    static boolean browsing() {
        return mode==Mode.BROWSE && SystemClock.uptimeMillis()<activeUntil;
    }

    static void trim(int level) {
        if (level!=ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && level>=ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)
            trimUntil=SystemClock.uptimeMillis()+15_000L;
    }

    // Called from a worker at safe job/page boundaries only.
    public static boolean refresh(Context context) {
        long now=SystemClock.uptimeMillis();
        if (now>=nextCheck) {
            boolean limited=false;
            try {
                PowerManager power=context.getSystemService(PowerManager.class);
                limited=power!=null && (power.isPowerSaveMode()
                        || power.getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_MODERATE);
                ActivityManager memory=context.getSystemService(ActivityManager.class);
                if (memory!=null) {
                    ActivityManager.MemoryInfo info=new ActivityManager.MemoryInfo();
                    memory.getMemoryInfo(info);
                    limited|=info.lowMemory;
                }
            } catch (RuntimeException unavailable) { limited=true; }
            conserve=limited;
            nextCheck=now+4_000L;
        }
        return limited(now);
    }

    private static boolean limited(long now) { return now<trimUntil || conserve && now<nextCheck; }

    public static final class Batch implements AutoCloseable {
        private boolean closed;
        private Batch(Context context) {
            bind(context);
            refresh(context);
            jobs.incrementAndGet();
        }
        @Override public void close() {
            if (!closed) { closed=true; jobs.decrementAndGet(); }
        }
    }

    public static Batch batch(Context context) { return new Batch(context); }

    public static int prefetchRows() {
        long now=SystemClock.uptimeMillis();
        if (limited(now)) return 0;
        return mode==Mode.PROCESS && jobs.get()>0 ? 1 : 2;
    }

    static int previews(int requested) {
        if (limited(SystemClock.uptimeMillis())) return Math.min(2,requested);
        if (mode==Mode.PROCESS && jobs.get()>0) return Math.min(3,requested);
        return requested;
    }

    static int scanWorkers(Context c,int normal) {
        refresh(c);
        return prepWorkers(normal);
    }

    public static int prepWorkers(int normal) {
        long now=SystemClock.uptimeMillis();
        if (normal<=1) return normal;
        if (limited(now) || mode==Mode.BROWSE || (mode==Mode.BALANCED && now<activeUntil)) return 1;
        return normal;
    }

    public static int inferenceThreads(int normal) {
        // Do not recreate expensive runtime sessions in response to momentary scroll events.
        if (mode==Mode.BROWSE || limited(SystemClock.uptimeMillis())) return Math.min(2,normal);
        return normal;
    }

    /** No delays inside a transaction, a file lock, or a producer queue. A single delay is capped at 16 ms. */
    public static int yieldMillis(boolean legacyIndex) {
        long now=SystemClock.uptimeMillis();
        if (limited(now)) return 16;
        Mode value=mode;
        if (value==Mode.PROCESS) return 0;
        if (now<activeUntil) return value==Mode.BROWSE?16:(legacyIndex?12:4);
        return legacyIndex?12:0;
    }

    public static void beforeDecode(Context context) throws InterruptedException {
        refresh(context);
        int pause=yieldMillis(false);
        if (pause>0) Thread.sleep(pause);
    }

    static boolean allowWarmup() {
        long now=SystemClock.uptimeMillis();
        return !limited(now) && now>=activeUntil && jobs.get()==0;
    }

    private PerformanceBudget() {}
}
