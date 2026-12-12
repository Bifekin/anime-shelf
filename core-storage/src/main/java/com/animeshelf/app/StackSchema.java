package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

final class StackSchema {
    static final String DEFAULT_ORDER = "(COALESCE(m.date_modified,0)<=0), CASE WHEN m.date_modified>0 THEN m.date_modified ELSE 0 END, "
            + "(lower(m.mime)='image/png' OR si.role='lossless') DESC, "
            + "CAST(m.width AS INTEGER)*m.height DESC, m.size DESC, m.id ASC";
    private static final String IMPORT_GUARD = "COALESCE((SELECT value FROM library_settings WHERE key='sync_import'),'0')='0'";

    static void install(SQLiteDatabase sql) {
        boolean added = false;
        try (Cursor columns = sql.rawQuery("PRAGMA table_info(media)", null)) {
            while (columns.moveToNext()) if ("stack_id".equals(columns.getString(1))) added = true;
        }
        if (!added) sql.execSQL("ALTER TABLE media ADD COLUMN stack_id INTEGER NOT NULL DEFAULT 0");
        sql.execSQL("CREATE TABLE IF NOT EXISTS media_stacks (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "cover_media_id INTEGER NOT NULL REFERENCES media(id) ON DELETE CASCADE,"
                + "kind TEXT NOT NULL DEFAULT 'version' CHECK(kind IN ('version','variant')),"
                + "created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
        sql.execSQL("CREATE TABLE IF NOT EXISTS media_stack_items ("
                + "media_id INTEGER PRIMARY KEY REFERENCES media(id) ON DELETE CASCADE,"
                + "stack_id INTEGER NOT NULL REFERENCES media_stacks(id) ON DELETE CASCADE,"
                + "role TEXT NOT NULL DEFAULT '', sort_order INTEGER NOT NULL DEFAULT 0)");
        sql.execSQL("CREATE INDEX IF NOT EXISTS idx_stack_items_stack ON media_stack_items(stack_id,sort_order,media_id)");
        sql.execSQL("CREATE INDEX IF NOT EXISTS idx_media_stack ON media(stack_id) WHERE stack_id > 0");
        sql.execSQL("CREATE TABLE IF NOT EXISTS stack_reconcile (stack_id INTEGER PRIMARY KEY"
                + " REFERENCES media_stacks(id) ON DELETE CASCADE)");
        sql.execSQL("CREATE TRIGGER IF NOT EXISTS stack_insert_member AFTER INSERT ON media_stack_items WHEN " + IMPORT_GUARD
                + " BEGIN UPDATE media SET stack_id=NEW.stack_id WHERE id=NEW.media_id; END");
        installMemberRemoval(sql);
        // Remove membership before a foreign-key cascade can remove the current cover's stack.
        sql.execSQL("CREATE TRIGGER IF NOT EXISTS stack_media_delete BEFORE DELETE ON media"
                + " WHEN OLD.stack_id>0 AND " + IMPORT_GUARD
                + " BEGIN DELETE FROM media_stack_items WHERE media_id=OLD.id; END");
        sql.execSQL("CREATE TRIGGER IF NOT EXISTS stack_media_archive AFTER UPDATE OF deleted ON media"
                + " WHEN OLD.stack_id>0 AND NEW.deleted<>0 AND " + IMPORT_GUARD
                + " BEGIN DELETE FROM media_stack_items WHERE media_id=NEW.id; END");
        sql.execSQL("CREATE TRIGGER IF NOT EXISTS stack_location_changed AFTER UPDATE OF volume,folder_key,document_parent ON media"
                + " WHEN NEW.stack_id>0 AND (lower(OLD.volume) IS NOT lower(NEW.volume)"
                + " OR OLD.folder_key IS NOT NEW.folder_key OR OLD.document_parent IS NOT NEW.document_parent) AND " + IMPORT_GUARD
                + " BEGIN INSERT INTO stack_reconcile(stack_id) SELECT NEW.stack_id"
                + " WHERE NOT EXISTS(SELECT 1 FROM stack_reconcile WHERE stack_id=NEW.stack_id); END");
    }

    static void installReview(SQLiteDatabase sql) {
        sql.execSQL("CREATE TABLE IF NOT EXISTS similar_ignored_groups(signature TEXT PRIMARY KEY,created_at INTEGER NOT NULL)");
    }

    static void upgradeMemberRemoval(SQLiteDatabase sql) {
        sql.execSQL("DROP TRIGGER IF EXISTS stack_remove_member");
        installMemberRemoval(sql);
    }

    private static void installMemberRemoval(SQLiteDatabase sql) {
        // A cascade may delete thousands of members. Probe at most two indexed rows
        // per deletion and clear the last survivor by primary key, never scan media.
        String singleton = "NOT EXISTS(SELECT 1 FROM media_stack_items WHERE stack_id=OLD.stack_id LIMIT 1 OFFSET 1)";
        sql.execSQL("CREATE TRIGGER IF NOT EXISTS stack_remove_member AFTER DELETE ON media_stack_items WHEN " + IMPORT_GUARD
                + " BEGIN UPDATE media SET stack_id=0 WHERE id=OLD.media_id AND stack_id=OLD.stack_id;"
                + " UPDATE media SET stack_id=0 WHERE id=(SELECT media_id FROM media_stack_items"
                + " WHERE stack_id=OLD.stack_id LIMIT 1) AND " + singleton + ";"
                + " DELETE FROM media_stacks WHERE id=OLD.stack_id AND " + singleton + ";"
                + " UPDATE media_stacks SET cover_media_id=(SELECT m.id FROM media_stack_items si JOIN media m"
                + " ON m.id=si.media_id WHERE si.stack_id=OLD.stack_id ORDER BY " + DEFAULT_ORDER + " LIMIT 1),"
                + " updated_at=CAST(strftime('%s','now') AS INTEGER)*1000"
                + " WHERE id=OLD.stack_id AND cover_media_id=OLD.media_id; END");
    }

    private StackSchema() {}
}
