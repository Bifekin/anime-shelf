package com.animeshelf.app;

import android.app.AlertDialog;
import android.widget.LinearLayout;

/** The pilot has no dependency or entry point in production builds. */
final class OcrEntry {
    static void attach(ViewerActivity viewer, long id, LinearLayout pane, AlertDialog details) {}
}
