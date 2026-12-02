package com.animeshelf.app;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;

final class LibrarySchema {
    static void install(SQLiteDatabase db){
        Set<String> tagColumns=new HashSet<>();try(Cursor q=db.rawQuery("PRAGMA table_info(tags)",null)){while(q.moveToNext())tagColumns.add(q.getString(1));}
        if(!tagColumns.contains("cover_media_id"))db.execSQL("ALTER TABLE tags ADD COLUMN cover_media_id INTEGER DEFAULT 0");
        LinkedHashMap<String,String> columns=new LinkedHashMap<>();
        columns.put("volume","TEXT NOT NULL DEFAULT 'primary'");
        columns.put("extension","TEXT");columns.put("sort_name","TEXT");columns.put("sidecar_key","TEXT");columns.put("document_parent","TEXT");
        columns.put("duration","INTEGER DEFAULT 0");columns.put("date_taken","INTEGER DEFAULT 0");
        columns.put("effective_time","INTEGER DEFAULT 0");
        columns.put("camera_make","TEXT");columns.put("camera_model","TEXT");columns.put("lens","TEXT");
        columns.put("iso","REAL");columns.put("aperture","REAL");columns.put("exposure","REAL");columns.put("focal_length","REAL");
        columns.put("metadata_done","INTEGER DEFAULT 0");
        columns.put("metadata_error","TEXT");
        columns.put("gps_present","INTEGER CHECK(gps_present IN(0,1) OR gps_present IS NULL)");
        columns.put("excluded","INTEGER DEFAULT 0");columns.put("offline","INTEGER DEFAULT 0");
        columns.put("trashed_at","INTEGER DEFAULT 0");columns.put("hash","TEXT");
        columns.put("scan_token","INTEGER DEFAULT 0");
        Set<String> existing=new HashSet<>();
        try(Cursor c=db.rawQuery("PRAGMA table_info(media)",null)){while(c.moveToNext())existing.add(c.getString(1));}
        for(Map.Entry<String,String> e:columns.entrySet())if(!existing.contains(e.getKey()))
            db.execSQL("ALTER TABLE media ADD COLUMN "+e.getKey()+" "+e.getValue());
        db.execSQL("UPDATE media SET effective_time=CASE WHEN date_taken>0 THEN date_taken ELSE date_modified END"
                +" WHERE effective_time IS NULL OR effective_time<>(CASE WHEN date_taken>0 THEN date_taken ELSE date_modified END)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_folder ON media(volume,folder_key,deleted)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_identity ON media(volume COLLATE NOCASE,folder_key,name,offline,deleted,size,date_modified)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_metadata_scan ON media(volume,folder_key,id) WHERE deleted=0 AND excluded=0 AND offline=0");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_page ON media(deleted,excluded,date_added DESC,id DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_folder_lookup ON media(volume COLLATE NOCASE,folder_key,deleted,excluded,offline)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_live_modified ON media(deleted,excluded,offline,date_modified DESC,id DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_live_taken ON media(deleted,excluded,offline,date_taken DESC,id DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_live_effective ON media(deleted,excluded,offline,effective_time DESC,id DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_live_size ON media(deleted,excluded,offline,size DESC,id DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_live_rating ON media(deleted,excluded,offline,rating DESC,date_modified DESC,id DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_live_rating_id ON media(deleted,excluded,offline,rating DESC,id DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_live_name ON media(deleted,excluded,offline,sort_name COLLATE BINARY,id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_live_path ON media(deleted,excluded,offline,volume COLLATE NOCASE,relative_path COLLATE NOCASE,sort_name COLLATE BINARY,id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_live_ext ON media(deleted,excluded,offline,extension,id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_live_fav ON media(deleted,excluded,offline,favorite,date_modified DESC,id DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_camera_meta ON media(camera_make,camera_model,lens,mime,extension,id) WHERE camera_make IS NOT NULL OR camera_model IS NOT NULL OR lens IS NOT NULL OR mime>'~' OR extension>'~'");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_sidecar ON media(sidecar_key)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_hash ON media(hash)");
        db.execSQL("CREATE TABLE IF NOT EXISTS library_settings(key TEXT PRIMARY KEY,value TEXT)");
        db.execSQL("INSERT OR IGNORE INTO library_settings VALUES('sync_import','0')");
        db.execSQL("CREATE TABLE IF NOT EXISTS sidecar_jobs(media_id INTEGER PRIMARY KEY REFERENCES media(id) ON DELETE CASCADE,revision INTEGER NOT NULL DEFAULT 0,status TEXT NOT NULL DEFAULT 'SAVED',baseline_hash TEXT,file_modified INTEGER DEFAULT 0,file_size INTEGER DEFAULT 0,error TEXT,saved_at INTEGER DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sidecar_status ON sidecar_jobs(status)");
        db.execSQL("CREATE TABLE IF NOT EXISTS sidecar_receipts(media_id INTEGER PRIMARY KEY REFERENCES media(id) ON DELETE CASCADE,revision INTEGER NOT NULL,expected_hash TEXT NOT NULL,target TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS metadata_save_runs(id INTEGER PRIMARY KEY AUTOINCREMENT,status TEXT NOT NULL,total INTEGER DEFAULT 0,processed INTEGER DEFAULT 0,saved INTEGER DEFAULT 0,failed INTEGER DEFAULT 0,force_write INTEGER DEFAULT 0,epoch INTEGER NOT NULL,updated_at INTEGER NOT NULL,error TEXT)");
        db.execSQL("CREATE TABLE IF NOT EXISTS metadata_save_items(run_id INTEGER REFERENCES metadata_save_runs(id) ON DELETE CASCADE,media_id INTEGER NOT NULL,volume TEXT NOT NULL,folder TEXT NOT NULL,saved_before INTEGER DEFAULT 0,status TEXT NOT NULL DEFAULT 'PENDING',error TEXT,PRIMARY KEY(run_id,media_id))");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_save_work ON metadata_save_items(run_id,status,volume,folder,media_id)");
        db.execSQL("CREATE TABLE IF NOT EXISTS tag_aliases(alias TEXT PRIMARY KEY,tag_id INTEGER NOT NULL REFERENCES tags(id) ON DELETE CASCADE)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tag_aliases_tag ON tag_aliases(tag_id,alias)");
        db.execSQL("CREATE TABLE IF NOT EXISTS tag_groups(id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT NOT NULL UNIQUE)");
        Set<String> groupColumns=new HashSet<>();try(Cursor q=db.rawQuery("PRAGMA table_info(tag_groups)",null)){while(q.moveToNext())groupColumns.add(q.getString(1));}
        if(!groupColumns.contains("chip_color"))db.execSQL("ALTER TABLE tag_groups ADD COLUMN chip_color INTEGER NOT NULL DEFAULT 0");
        if(!groupColumns.contains("recent_count"))db.execSQL("ALTER TABLE tag_groups ADD COLUMN recent_count INTEGER NOT NULL DEFAULT 0 CHECK(recent_count BETWEEN 0 AND 50)");
        if(!groupColumns.contains("frequent_count"))db.execSQL("ALTER TABLE tag_groups ADD COLUMN frequent_count INTEGER NOT NULL DEFAULT 0 CHECK(frequent_count BETWEEN 0 AND 50)");
        db.execSQL("CREATE TABLE IF NOT EXISTS tag_usage(tag_id INTEGER PRIMARY KEY REFERENCES tags(id) ON DELETE CASCADE,last_used INTEGER NOT NULL DEFAULT 0,use_count INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tag_usage_recent ON tag_usage(last_used DESC,tag_id DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tag_usage_frequent ON tag_usage(use_count DESC,last_used DESC,tag_id DESC)");
        db.execSQL("CREATE TABLE IF NOT EXISTS tag_group_items(group_id INTEGER REFERENCES tag_groups(id) ON DELETE CASCADE,tag_id INTEGER REFERENCES tags(id) ON DELETE CASCADE,PRIMARY KEY(group_id,tag_id))");
        db.execSQL("CREATE TABLE IF NOT EXISTS folder_rules(id INTEGER PRIMARY KEY AUTOINCREMENT,volume TEXT NOT NULL,path TEXT NOT NULL,mode TEXT NOT NULL,UNIQUE(volume,path))");
        db.execSQL("CREATE TABLE IF NOT EXISTS folder_covers(folder TEXT PRIMARY KEY,media_id INTEGER NOT NULL REFERENCES media(id) ON DELETE CASCADE)");
        db.execSQL("CREATE TABLE IF NOT EXISTS custom_media_order(scope TEXT NOT NULL,media_id INTEGER NOT NULL REFERENCES media(id) ON DELETE CASCADE,position INTEGER NOT NULL,PRIMARY KEY(scope,media_id))");
        db.execSQL("CREATE TABLE IF NOT EXISTS bookmarks(id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT NOT NULL,spec TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS edit_history(id INTEGER PRIMARY KEY AUTOINCREMENT,created_at INTEGER NOT NULL,kind TEXT NOT NULL,payload TEXT NOT NULL,undone INTEGER DEFAULT 0)");
        db.execSQL("CREATE TABLE IF NOT EXISTS file_journal(id INTEGER PRIMARY KEY AUTOINCREMENT,media_id INTEGER,operation TEXT,status TEXT,source TEXT,destination TEXT,payload TEXT)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_file_journal_media ON file_journal(media_id,id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_file_journal_in_progress ON file_journal(status) WHERE status IN('STAGING','COMMITTED','PURGING')");
        db.execSQL("CREATE TABLE IF NOT EXISTS scan_state(volume TEXT PRIMARY KEY,version TEXT,generation INTEGER DEFAULT 0)");
        String guard="(SELECT value FROM library_settings WHERE key='sync_import')='0'";
        // Avoid a conflict entirely: SQLite propagates an outer REPLACE policy into triggers.
        String dirty="INSERT INTO sidecar_jobs(media_id) SELECT NEW.id WHERE NOT EXISTS(SELECT 1 FROM sidecar_jobs WHERE media_id=NEW.id); UPDATE sidecar_jobs SET revision=revision+1,status='PENDING',error=NULL WHERE media_id=NEW.id;";
        db.execSQL("CREATE TRIGGER IF NOT EXISTS dirty_rating AFTER UPDATE OF rating,favorite ON media WHEN "+guard+" AND (OLD.rating<>NEW.rating OR OLD.favorite<>NEW.favorite) BEGIN "+dirty+" END");
        for(String event:new String[]{"INSERT","DELETE"}){
            String row=event.equals("INSERT")?"NEW":"OLD";
            // Cascading deletion runs AFTER DELETE on media_tags after its parent has gone.
            // A dirty job for that absent parent violates the job's foreign key.
            db.execSQL("DROP TRIGGER IF EXISTS dirty_tag_"+event);
            db.execSQL("CREATE TRIGGER dirty_tag_"+event+" AFTER "+event+" ON media_tags WHEN "+guard+" AND EXISTS(SELECT 1 FROM media WHERE id="+row+".media_id) BEGIN INSERT INTO sidecar_jobs(media_id) SELECT "+row+".media_id WHERE NOT EXISTS(SELECT 1 FROM sidecar_jobs WHERE media_id="+row+".media_id); UPDATE sidecar_jobs SET revision=revision+1,status='PENDING',error=NULL WHERE media_id="+row+".media_id; END");
        }
        db.execSQL("CREATE TRIGGER IF NOT EXISTS dirty_tag_name AFTER UPDATE OF name ON tags WHEN OLD.name<>NEW.name BEGIN INSERT OR IGNORE INTO sidecar_jobs(media_id) SELECT media_id FROM media_tags WHERE tag_id=NEW.id; UPDATE sidecar_jobs SET revision=revision+1,status='PENDING' WHERE media_id IN(SELECT media_id FROM media_tags WHERE tag_id=NEW.id); INSERT OR IGNORE INTO tag_aliases(alias,tag_id) VALUES(OLD.name,NEW.id); END");
        db.execSQL("CREATE TRIGGER IF NOT EXISTS media_effective_time_ai AFTER INSERT ON media WHEN NEW.effective_time<>(CASE WHEN NEW.date_taken>0 THEN NEW.date_taken ELSE NEW.date_modified END) BEGIN UPDATE media SET effective_time=CASE WHEN NEW.date_taken>0 THEN NEW.date_taken ELSE NEW.date_modified END WHERE id=NEW.id; END");
        db.execSQL("CREATE TRIGGER IF NOT EXISTS media_effective_time_au AFTER UPDATE OF date_taken,date_modified ON media WHEN NEW.effective_time<>(CASE WHEN NEW.date_taken>0 THEN NEW.date_taken ELSE NEW.date_modified END) BEGIN UPDATE media SET effective_time=CASE WHEN NEW.date_taken>0 THEN NEW.date_taken ELSE NEW.date_modified END WHERE id=NEW.id; END");
        TagSearchIndex.installTriggers(db);
        List<Object[]> pending=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT id,name,relative_path,path FROM media WHERE sidecar_key IS NULL",null)){
            while(c.moveToNext())pending.add(new Object[]{c.getLong(0),c.getString(1),c.getString(2),c.getString(3)});
        }
        for(Object[] r:pending){
            String volume=volumeForPath((String)r[3]);
            db.execSQL("UPDATE media SET volume=?,folder_key=?,sidecar_key=?,sort_name=?,extension=? WHERE id=?",new Object[]{volume,FolderUtils.normalize((String)r[2]),key(volume,(String)r[2],(String)r[1]),NaturalNames.key((String)r[1]),NaturalNames.extension((String)r[1]),r[0]});
        }
    }
    static String volumeForPath(String path){
        if(path!=null&&path.startsWith("/storage/")&&!path.startsWith("/storage/emulated/")){
            String[] p=path.split("/");if(p.length>2)return p[2];
        }return "primary";
    }
    static String key(String volume,String rel,String name){
        return volume.toLowerCase(Locale.ROOT)+"|"+FolderUtils.normalize(rel)+"|"+baseName(name).toLowerCase(Locale.ROOT);
    }
    private static String baseName(String name){
        if(name==null)return "image";
        int dot=name.lastIndexOf('.');
        return dot>0?name.substring(0,dot):name;
    }
}
