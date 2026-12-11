package com.animeshelf.app.hidden;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

public final class HiddenStore {
    static final int PENDING_HIDE = 0, HIDDEN = 1, PENDING_RESTORE = 2;

    private HiddenStore() {}

    public static void install(SQLiteDatabase db) {
        boolean hasColumn = false;
        try (Cursor c = db.rawQuery("PRAGMA table_info(media)", null)) {
            while (c.moveToNext()) if ("hidden".equals(c.getString(1))) hasColumn = true;
        }
        if (!hasColumn) db.execSQL("ALTER TABLE media ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_hidden_state ON media(deleted,excluded,hidden,offline,is_video)");
        db.execSQL("CREATE TABLE IF NOT EXISTS hidden_records ("
                + "media_id INTEGER PRIMARY KEY REFERENCES media(id) ON DELETE CASCADE,"
                + "orig_uri TEXT NOT NULL,orig_path TEXT NOT NULL,orig_dir TEXT NOT NULL,orig_name TEXT NOT NULL,"
                + "orig_sidecar_path TEXT,hidden_path TEXT NOT NULL,hidden_sidecar_path TEXT NOT NULL,"
                + "volume_key TEXT NOT NULL,rule_id INTEGER,hidden_at INTEGER NOT NULL,state INTEGER NOT NULL DEFAULT 0,"
                + "image_key TEXT NOT NULL,sidecar_key TEXT,restore_path TEXT,restore_sidecar_path TEXT)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_hidden_records_state ON hidden_records(state)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_hidden_orig_path ON hidden_records(orig_path)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_live_media_file_path ON media(path) WHERE deleted IN(0,1)");
        db.execSQL("CREATE TABLE IF NOT EXISTS hidden_rules ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT NOT NULL,rule_type TEXT NOT NULL,expr_json TEXT NOT NULL,"
                + "enabled INTEGER NOT NULL DEFAULT 0,auto_apply_on_tag INTEGER NOT NULL DEFAULT 0,created_at INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS hidden_store_sync(media_id INTEGER NOT NULL REFERENCES media(id) ON DELETE CASCADE,"
                + "old_uri TEXT NOT NULL,path TEXT NOT NULL,hide INTEGER NOT NULL,PRIMARY KEY(media_id,hide,path))");
        db.execSQL("INSERT OR IGNORE INTO hidden_rules(id,name,rule_type,expr_json,created_at)"
                + " VALUES(1,'R16 及以上媒体','rating','[\"R16\",\"R18\"]',0)");
        db.execSQL("UPDATE hidden_rules SET name='R16 及以上媒体'"
                + " WHERE id=1 AND rule_type='rating' AND name='R16 及以上图片'");
    }

    public static boolean protects(SQLiteDatabase db, long id) {
        try (Cursor c = db.rawQuery("SELECT 1 FROM hidden_records WHERE media_id=? AND state<>1", args(id))) {
            return c.moveToFirst();
        }
    }

    static String[] args(long id) { return new String[]{Long.toString(id)}; }
}
