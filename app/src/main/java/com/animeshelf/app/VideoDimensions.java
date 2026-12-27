package com.animeshelf.app;

import android.content.ContentValues;
import android.database.sqlite.SQLiteDatabase;
import android.media.MediaMetadataRetriever;

/** Video metadata_done: 0 pending/retry, 1 pre-rotation scanner, 2 verified display size.
 * Stills keep their original 0/1 convention. No new column or backup format is needed. */
final class VideoDimensions {
    static final int VERIFIED = 2;
    private static final String VISIBLE = "is_video=1 AND deleted=0 AND hidden=0 AND excluded=0 AND offline=0"
            + " AND NOT EXISTS(SELECT 1 FROM hidden_records WHERE media_id=media.id AND state<>1)";
    static final String LEGACY_ROWS = " FROM media INDEXED BY idx_video_legacy_dimensions"
            + " WHERE metadata_done=1 AND " + VISIBLE;

    private VideoDimensions() {}

    // The resume check must not walk a whole library after the last legacy item is fixed.
    static void ensureIndex(SQLiteDatabase db) {
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_video_legacy_dimensions ON media(id)"
                + " WHERE is_video=1 AND metadata_done=1");
    }

    static boolean pending(SQLiteDatabase db) {
        try (var cursor = db.rawQuery("SELECT id" + LEGACY_ROWS + " LIMIT 1", null)) {
            return cursor.moveToFirst();
        }
    }

    static boolean complete(boolean video, int state) {
        return video ? state == VERIFIED : state != 0;
    }

    // All three values must come from the same track. MediaStore may already have swapped
    // its columns, so never apply a rotation to the catalog's or provider's dimensions.
    static void read(MediaMetadataRetriever reader, Models.MediaItem item, ContentValues out) {
        int width = number(reader, MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH, 0);
        int height = number(reader, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT, 0);
        int rotation = number(reader, MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION, 0);
        if (width > 0 && height > 0 && rotation % 90 == 0) {
            boolean swap = rotation % 180 != 0;
            int w = swap ? height : width;
            int h = swap ? width : height;
            // UPDATE OF width,height advances library_rev even if a value hasn't changed.
            if (w != item.width || h != item.height) {
                out.put("width", w);
                out.put("height", h);
            }
            out.put("metadata_done", VERIFIED);
        }
        try {
            long ms = Long.parseLong(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            if (ms > 0 && ms != item.duration) out.put("duration", ms);
        } catch (NumberFormatException ignored) { /* A live or truncated track may omit duration. */ }
    }

    private static int number(MediaMetadataRetriever reader, int key, int missing) {
        String raw = reader.extractMetadata(key);
        if (raw == null || raw.isEmpty()) return missing;
        try { return Integer.parseInt(raw); }
        catch (NumberFormatException malformed) { return -1; }
    }

    static void apply(SQLiteDatabase db, Models.MediaItem item, ContentValues values, Boolean gps) {
        // A new file, changed visibility or completed concurrent scan invalidates this read.
        // Never use the image metadata path's id-only fallback.
        String where = "id=? AND uri=? AND date_modified=? AND size=? AND metadata_done IN (0,1) AND " + VISIBLE;
        String[] args = {"" + item.id, item.uri, "" + item.dateModified, "" + item.size};
        boolean written = false;
        if (gps != null) {
            values.put("gps_present", gps ? 1 : 0);
            written = db.update("media", values, where + " AND gps_present IS NULL", args) == 1;
            if (written) item.gpsPresent = gps ? 1 : 0;
            else values.remove("gps_present");
        }
        if (!written && db.update("media", values, where, args) == 0) return;
        item.metadataRead = values.getAsInteger("metadata_done") == VERIFIED;
        if (values.containsKey("width")) {
            item.width = values.getAsInteger("width");
            item.height = values.getAsInteger("height");
        }
        if (values.containsKey("duration")) item.duration = values.getAsLong("duration");
    }
}
