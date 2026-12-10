package com.animeshelf.app;

import android.database.Cursor;
import android.net.Uri;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;

/** Scans must not adopt an uncommitted target or a committed move's old file. */
final class TransferVisibility {
    private final AppDatabase db;
    private final Set<String> paths = new HashSet<>();
    private final Set<Long> pendingMedia = new HashSet<>();
    private long journalRevision = -1;
    private long libraryRevision = -1;

    TransferVisibility(AppDatabase db) { this.db = db; }

    boolean hides(String path) { refresh(); return paths.contains(path); }
    boolean protects(long mediaId) { refresh(); return pendingMedia.contains(mediaId); }

    private void refresh() {
        if (journalRevision == FileOperations.journalGeneration && libraryRevision == SidecarManager.locationGeneration) return;
        paths.clear();
        pendingMedia.clear();
        try (Cursor rows = db.getReadableDatabase().rawQuery(
                "SELECT media_id,status,operation,payload FROM file_journal WHERE " + FileOperations.RECOVERABLE, null)) {
            while (rows.moveToNext()) {
                pendingMedia.add(rows.getLong(0));
                try {
                    JSONObject data = new JSONObject(rows.getString(3));
                    String path = "STAGING".equals(rows.getString(1)) ? data.optString("newPath")
                            : "COPY".equals(rows.getString(2)) ? "" : data.optString("oldPath");
                    if (path.isEmpty() && "STAGING".equals(rows.getString(1))) {
                        Uri uri = Uri.parse(data.optString("destImage"));
                        if ("file".equals(uri.getScheme())) path = uri.getPath();
                    }
                    if (path != null && !path.isEmpty()) paths.add(path);
                } catch (JSONException malformed) {
                    // The recovery screen reports the unreadable journal; keep the original record.
                }
            }
        }
        try (Cursor rows = db.getReadableDatabase().rawQuery(
                "SELECT media_id,orig_path,hidden_path,restore_path FROM hidden_records WHERE state<>1", null)) {
            while (rows.moveToNext()) {
                pendingMedia.add(rows.getLong(0));
                for (int i = 1; i <= 3; i++) if (!rows.isNull(i)) paths.add(rows.getString(i));
            }
        }
        journalRevision = FileOperations.journalGeneration;
        libraryRevision = SidecarManager.locationGeneration;
    }
}
