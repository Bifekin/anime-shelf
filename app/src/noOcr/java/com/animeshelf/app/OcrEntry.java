package com.animeshelf.app;

import android.app.AlertDialog;
import android.widget.LinearLayout;

/** The pilot has no dependency or entry point in production builds. */
final class OcrEntry {
    static boolean available() { return false; }
    static String privateQuery(LibraryQuery q) { return OcrMatches.privateQuery(q); }
    static void foreground(android.content.Context context,boolean active) {}
    static void tasks(android.app.Activity owner) {}
    static void selection(android.app.Activity owner,java.util.List<Long> ids,LibraryQuery q) {}
    static void attach(ViewerActivity viewer, long id, LinearLayout pane, AlertDialog details) {}
}
