package com.animeshelf.app.hidden;

/** Shared by all background queries. A process restart starts with hidden media out of sight. */
public final class HiddenPrefs {
    private static volatile boolean showHidden;

    private HiddenPrefs() {}

    public static boolean showHiddenInApp() { return showHidden; }

    private static long visibilityRevision;

    public static synchronized long visibilityRevision() { return visibilityRevision; }

    static synchronized void toggle() {
        showHidden = !showHidden;
        visibilityRevision++;
    }
}
