package com.animeshelf.app.hidden;

/** Shared by all background queries. A process restart starts with hidden media out of sight. */
public final class HiddenPrefs {
    private static volatile boolean showHidden;

    private HiddenPrefs() {}

    public static boolean showHiddenInApp() { return showHidden; }

    private static long visibilityRevision;
    private static final java.util.concurrent.CopyOnWriteArraySet<Runnable> observers =
            new java.util.concurrent.CopyOnWriteArraySet<>();

    /** Visible theme surfaces must disappear before the next frame, ahead of database refreshes. */
    public static void observeVisibility(Runnable observer, boolean enabled) {
        if (enabled) observers.add(observer);
        else observers.remove(observer);
    }

    public static synchronized long visibilityRevision() { return visibilityRevision; }

    static void toggle() {
        synchronized (HiddenPrefs.class) {
            showHidden = !showHidden;
            visibilityRevision++;
        }
        for (Runnable observer : observers) observer.run();
    }
}
