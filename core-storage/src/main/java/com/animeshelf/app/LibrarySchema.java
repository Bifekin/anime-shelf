package com.animeshelf.app;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;

final class LibrarySchema {
    private static final String CHRONO_DDL="CREATE INDEX idx_media_live_modified"
            +" ON media(deleted,excluded,offline,date_modified DESC,id DESC,hidden)";
    private static final String STACK_DDL="CREATE INDEX idx_media_stack"
            +" ON media(stack_id,deleted,excluded,offline,hidden,date_modified) WHERE stack_id>0";

    // Both columns are installed after the original schema. Reuse existing index names so
    // upgrading an existing library never creates duplicate indexes.
    static void ensureBrowseIndexes(SQLiteDatabase db) {
        if (hasBrowseIndexes(db)) return;
        try {
            db.beginTransactionNonExclusive();
            try {
                if (!hasBrowseIndexes(db)) {
                    db.execSQL("DROP INDEX IF EXISTS idx_media_live_modified");
                    db.execSQL("DROP INDEX IF EXISTS idx_media_stack");
                    db.execSQL(CHRONO_DDL);
                    db.execSQL(STACK_DDL);
                }
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        } catch (android.database.sqlite.SQLiteFullException | android.database.sqlite.SQLiteDatabaseLockedException retryLater) {
            // Rollback retains both original indexes and the original media records.
            android.util.Log.w("AnimeShelf","Postponing optional gallery index update");
        }
    }

    private static boolean hasBrowseIndexes(SQLiteDatabase db) {
        try (Cursor row=db.rawQuery("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND sql IN (?,?)",
                new String[]{CHRONO_DDL,STACK_DDL})) {
            return row.moveToFirst() && row.getInt(0)==2;
        }
    }

    // A normal library has the primary key (media_id,tag_id) and the reverse covering index.
    // Retire only the media_id prefix in idle maintenance, never on the startup path.
    static void retireMediaTagPrefix(SQLiteDatabase db) {
        if (db.isReadOnly() || !hasLegacyTagIndexes(db)) return;
        db.beginTransactionNonExclusive();
        try {
            if (hasLegacyTagIndexes(db) && hasTagPrimaryKey(db)) {
                db.execSQL("DROP INDEX idx_media_tags_media");
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static boolean hasLegacyTagIndexes(SQLiteDatabase db) {
        try (Cursor row=db.rawQuery("SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND tbl_name='media_tags'"
                +" AND sql IN (?,?,?)",new String[]{
                "CREATE INDEX idx_media_tags_media ON media_tags(media_id)",
                "CREATE INDEX idx_media_tags_tag ON media_tags(tag_id)",
                "CREATE INDEX idx_media_tags_tag_media ON media_tags(tag_id,media_id)"})) {
            return row.moveToFirst() && row.getInt(0)==3;
        }
    }

    private static boolean hasTagPrimaryKey(SQLiteDatabase db) {
        int found=0;
        try (Cursor rows=db.rawQuery("PRAGMA table_info(media_tags)",null)) {
            int pos=rows.getColumnIndexOrThrow("pk"), name=rows.getColumnIndexOrThrow("name");
            while (rows.moveToNext()) {
                int part=rows.getInt(pos);
                if (part==0) continue;
                if (part==1 && "media_id".equals(rows.getString(name))) found|=1;
                else if (part==2 && "tag_id".equals(rows.getString(name))) found|=2;
                else return false;
            }
        }
        return found==3;
    }

    // Only positive millisecond timestamps that fit the calendar used by search are meaningful.
    static final long MAX_MEDIA_TIME=253402300799999L;
    static long validTime(long value){return value>0&&value<=MAX_MEDIA_TIME?value:0;}

    /** Called by the versioned upgrade and by staged archives before any path or mtime remap. */
    static void installMediaTimes(SQLiteDatabase db){
        boolean present=false;
        try(Cursor c=db.rawQuery("PRAGMA table_info(media)",null)){
            while(c.moveToNext())if("date_collected".equals(c.getString(1))){present=true;break;}
        }
        String effective="CASE WHEN date_taken BETWEEN 1 AND "+MAX_MEDIA_TIME
                +" THEN date_taken ELSE COALESCE(date_modified,0) END";
        if(!present){
            db.execSQL("ALTER TABLE media ADD COLUMN date_collected INTEGER NOT NULL DEFAULT 0");
            // Run exactly once, including offline, hidden and trashed items. Do not consult the clock.
            db.execSQL("UPDATE media SET date_collected=date_modified WHERE date_modified BETWEEN 1 AND "+MAX_MEDIA_TIME);
        }
        // Keep the indexed raw capture column consistent with the in-memory unknown value.
        db.execSQL("UPDATE media SET date_taken=0 WHERE date_taken IS NULL OR date_taken<0 OR date_taken>"+MAX_MEDIA_TIME);
        db.execSQL("UPDATE media SET effective_time="+effective+" WHERE effective_time IS NOT ("+effective+")");

        String next="CASE WHEN NEW.date_taken BETWEEN 1 AND "+MAX_MEDIA_TIME
                +" THEN NEW.date_taken ELSE COALESCE(NEW.date_modified,0) END";
        String recalculate=" ON media WHEN NEW.effective_time IS NOT ("+next+") BEGIN "
                +"UPDATE media SET effective_time="+next+" WHERE id=NEW.id; END";
        db.execSQL("DROP TRIGGER IF EXISTS media_effective_time_ai");
        db.execSQL("DROP TRIGGER IF EXISTS media_effective_time_au");
        db.execSQL("CREATE TRIGGER media_effective_time_ai AFTER INSERT"+recalculate);
        db.execSQL("CREATE TRIGGER media_effective_time_au AFTER UPDATE OF date_taken,date_modified"+recalculate);
        // Ordinary inserts bind the value up front. These guards also protect bulk imports and
        // the first valid revision of an initially undated file, without a read before each write.
        String fill=" ON media WHEN NEW.date_collected=0 AND NEW.date_modified BETWEEN 1 AND "+MAX_MEDIA_TIME
                +" BEGIN UPDATE media SET date_collected=NEW.date_modified WHERE id=NEW.id AND date_collected=0; END";
        db.execSQL("CREATE TRIGGER IF NOT EXISTS media_collected_ai AFTER INSERT"+fill);
        db.execSQL("CREATE TRIGGER IF NOT EXISTS media_collected_au AFTER UPDATE OF date_modified"+fill);
    }

    /** The hidden column is installed later than the base media schema. Staged archives need no index. */
    static void installCollectedIndex(SQLiteDatabase db){
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_live_collected"
                +" ON media(deleted,excluded,offline,date_collected DESC,id DESC,hidden)");
    }

    static void installPictureBookmarks(SQLiteDatabase sql){
        sql.execSQL("CREATE TABLE IF NOT EXISTS picture_bookmarks(id INTEGER PRIMARY KEY AUTOINCREMENT,"
                +"media_id INTEGER NOT NULL UNIQUE REFERENCES media(id) ON DELETE CASCADE,added_at INTEGER NOT NULL)");
        sql.execSQL("CREATE INDEX IF NOT EXISTS picture_bookmark_time ON picture_bookmarks(added_at,id)");
    }

    static void install(SQLiteDatabase db){
        Set<String> tagColumns=new HashSet<>();try(Cursor q=db.rawQuery("PRAGMA table_info(tags)",null)){while(q.moveToNext())tagColumns.add(q.getString(1));}
        if(!tagColumns.contains("cover_media_id"))db.execSQL("ALTER TABLE tags ADD COLUMN cover_media_id INTEGER DEFAULT 0");
        LinkedHashMap<String,String> columns=new LinkedHashMap<>();
        columns.put("volume","TEXT NOT NULL DEFAULT 'primary'");
        columns.put("extension","TEXT");columns.put("sort_name","TEXT");columns.put("sidecar_key","TEXT");columns.put("document_parent","TEXT");
        columns.put("duration","INTEGER DEFAULT 0");columns.put("date_taken","INTEGER DEFAULT 0");
        columns.put("cover_frame_ms","INTEGER NOT NULL DEFAULT 0");
        columns.put("effective_time","INTEGER DEFAULT 0");
        columns.put("camera_make","TEXT");columns.put("camera_model","TEXT");columns.put("lens","TEXT");
        columns.put("iso","REAL");columns.put("aperture","REAL");columns.put("exposure","REAL");columns.put("focal_length","REAL");
        columns.put("metadata_done","INTEGER DEFAULT 0");
        columns.put("metadata_error","TEXT");
        columns.put("gps_present","INTEGER CHECK(gps_present IN(0,1) OR gps_present IS NULL)");
        columns.put("excluded","INTEGER DEFAULT 0");columns.put("offline","INTEGER DEFAULT 0");
        columns.put("trashed_at","INTEGER DEFAULT 0");columns.put("hash","TEXT");
        columns.put("scan_token","INTEGER DEFAULT 0");
        columns.put("tag_count","INTEGER NOT NULL DEFAULT 0");
        Set<String> existing=new HashSet<>();
        try(Cursor c=db.rawQuery("PRAGMA table_info(media)",null)){while(c.moveToNext())existing.add(c.getString(1));}
        boolean addedTagCount=!existing.contains("tag_count");
        for(Map.Entry<String,String> e:columns.entrySet())if(!existing.contains(e.getKey()))
            db.execSQL("ALTER TABLE media ADD COLUMN "+e.getKey()+" "+e.getValue());
        installMediaTimes(db);
        db.execSQL("UPDATE media SET extension=LOWER(extension) WHERE extension IS NOT NULL AND extension<>LOWER(extension)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_folder ON media(volume,folder_key,deleted)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_identity ON media(volume COLLATE NOCASE,folder_key,name,offline,deleted,size,date_modified)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_metadata_scan ON media(volume,folder_key,id) WHERE deleted=0 AND excluded=0 AND offline=0");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_page ON media(deleted,excluded,date_added DESC,id DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_folder_lookup ON media(volume COLLATE NOCASE,folder_key,deleted,excluded,offline)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_live_folder ON media(deleted,excluded,offline,volume COLLATE NOCASE,folder_key,id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_live_folder_stats ON media(deleted,excluded,offline,volume,folder_key,date_modified)");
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
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_live_tag_count ON media(deleted,excluded,offline,tag_count,id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_tags_tag_media ON media_tags(tag_id,media_id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_camera_meta ON media(camera_make,camera_model,lens,mime,extension,id) WHERE camera_make IS NOT NULL OR camera_model IS NOT NULL OR lens IS NOT NULL OR mime>'~' OR extension>'~'");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_sidecar ON media(sidecar_key)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_hash ON media(hash)");
        db.execSQL("CREATE TABLE IF NOT EXISTS library_settings(key TEXT PRIMARY KEY,value TEXT)");
        db.execSQL("INSERT OR IGNORE INTO library_settings VALUES('sync_import','0')");
        db.execSQL("INSERT OR IGNORE INTO library_settings VALUES('library_rev','1')");
        db.execSQL("INSERT OR IGNORE INTO library_settings VALUES('album_def_rev','1')");
        db.execSQL("CREATE TABLE IF NOT EXISTS album_stats_cache("
                +"album_id INTEGER PRIMARY KEY REFERENCES albums(id) ON DELETE CASCADE,"
                +"media_count INTEGER NOT NULL DEFAULT 0,"
                +"latest_modified INTEGER NOT NULL DEFAULT 0,"
                +"cover_media_id INTEGER NOT NULL DEFAULT 0,"
                +"cover_uri TEXT,"
                +"cover_order TEXT NOT NULL DEFAULT '',"
                +"library_rev INTEGER NOT NULL DEFAULT 0,"
                +"rule_hash TEXT NOT NULL DEFAULT '',"
                +"computed_day INTEGER NOT NULL DEFAULT 0,"
                +"time_sensitive INTEGER NOT NULL DEFAULT 0,"
                +"updated_at INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE IF NOT EXISTS tag_stats_cache("
                +"tag_id INTEGER PRIMARY KEY REFERENCES tags(id) ON DELETE CASCADE,"
                +"media_count INTEGER NOT NULL DEFAULT 0,"
                +"cover_media_id INTEGER NOT NULL DEFAULT 0,"
                +"cover_uri TEXT,"
                +"library_rev INTEGER NOT NULL DEFAULT 0,"
                +"sort_key TEXT NOT NULL DEFAULT '')");
        db.execSQL("CREATE TABLE IF NOT EXISTS folder_stats_cache("
                +"folder_path TEXT PRIMARY KEY,"
                +"volume TEXT NOT NULL,"
                +"direct_count INTEGER NOT NULL DEFAULT 0,"
                +"direct_modified INTEGER NOT NULL DEFAULT 0,"
                +"cover_media_id INTEGER NOT NULL DEFAULT 0,"
                +"cover_uri TEXT,"
                +"library_rev INTEGER NOT NULL DEFAULT 0,"
                +"sort_key TEXT NOT NULL DEFAULT '')");
        ensureCacheCoverColumns(db);
        db.execSQL("CREATE TABLE IF NOT EXISTS sidecar_jobs(media_id INTEGER PRIMARY KEY REFERENCES media(id) ON DELETE CASCADE,revision INTEGER NOT NULL DEFAULT 0,status TEXT NOT NULL DEFAULT 'SAVED',baseline_hash TEXT,file_modified INTEGER DEFAULT 0,file_size INTEGER DEFAULT 0,error TEXT,saved_at INTEGER DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sidecar_status ON sidecar_jobs(status)");
        db.execSQL("CREATE TABLE IF NOT EXISTS sidecar_receipts(media_id INTEGER PRIMARY KEY REFERENCES media(id) ON DELETE CASCADE,revision INTEGER NOT NULL,expected_hash TEXT NOT NULL,target TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS metadata_save_runs(id INTEGER PRIMARY KEY AUTOINCREMENT,status TEXT NOT NULL,total INTEGER DEFAULT 0,processed INTEGER DEFAULT 0,saved INTEGER DEFAULT 0,failed INTEGER DEFAULT 0,force_write INTEGER DEFAULT 0,epoch INTEGER NOT NULL,updated_at INTEGER NOT NULL,error TEXT)");
        db.execSQL("CREATE TABLE IF NOT EXISTS metadata_save_items(run_id INTEGER REFERENCES metadata_save_runs(id) ON DELETE CASCADE,media_id INTEGER NOT NULL,volume TEXT NOT NULL,folder TEXT NOT NULL,saved_before INTEGER DEFAULT 0,status TEXT NOT NULL DEFAULT 'PENDING',error TEXT,PRIMARY KEY(run_id,media_id))");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_save_work ON metadata_save_items(run_id,status,volume,folder,media_id)");
        installRestoreGuards(db);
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
        installPictureBookmarks(db);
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
        db.execSQL("DROP TRIGGER IF EXISTS dirty_tag_name");
        db.execSQL("CREATE TRIGGER dirty_tag_name AFTER UPDATE OF name ON tags WHEN "+guard+" AND OLD.name<>NEW.name BEGIN INSERT OR IGNORE INTO sidecar_jobs(media_id) SELECT media_id FROM media_tags WHERE tag_id=NEW.id; UPDATE sidecar_jobs SET revision=revision+1,status='PENDING',error=NULL WHERE media_id IN(SELECT media_id FROM media_tags WHERE tag_id=NEW.id); INSERT OR IGNORE INTO tag_aliases(alias,tag_id) VALUES(OLD.name,NEW.id); END");
        db.execSQL("DROP TRIGGER IF EXISTS media_tag_count_ai");
        db.execSQL("CREATE TRIGGER media_tag_count_ai AFTER INSERT ON media_tags BEGIN UPDATE media SET tag_count=tag_count+1 WHERE id=NEW.media_id; END");
        db.execSQL("DROP TRIGGER IF EXISTS media_tag_count_ad");
        db.execSQL("CREATE TRIGGER media_tag_count_ad AFTER DELETE ON media_tags BEGIN UPDATE media SET tag_count=MAX(0,tag_count-1) WHERE id=OLD.media_id; END");
        installRevisionTriggers(db);
        TagSearchIndex.installTriggers(db);
        if(addedTagCount)reconcileTagCounts(db);
        List<Object[]> pending=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT id,name,relative_path,path FROM media WHERE sidecar_key IS NULL",null)){
            while(c.moveToNext())pending.add(new Object[]{c.getLong(0),c.getString(1),c.getString(2),c.getString(3)});
        }
        for(Object[] r:pending){
            String volume=volumeForPath((String)r[3]);
            db.execSQL("UPDATE media SET volume=?,folder_key=?,sidecar_key=?,sort_name=?,extension=? WHERE id=?",new Object[]{volume,FolderUtils.normalize((String)r[2]),key(volume,(String)r[2],(String)r[1]),NaturalNames.key((String)r[1]),NaturalNames.extension((String)r[1]),r[0]});
        }
    }
    static void installRestoreGuards(SQLiteDatabase db){
        // Only the current explicit disk-restore selection has guards. They are not library data
        // and must not be backed up or paired with a subsequent library generation.
        db.execSQL("CREATE TABLE IF NOT EXISTS metadata_restore_guards("
                +"run_id INTEGER NOT NULL,media_id INTEGER NOT NULL REFERENCES media(id) ON DELETE CASCADE,"
                +"uri TEXT,path TEXT,name TEXT,relative_path TEXT,document_parent TEXT,sidecar_key TEXT,"
                +"file_size INTEGER,modified INTEGER,digest TEXT,hidden INTEGER,excluded INTEGER,"
                +"revision INTEGER,job_status TEXT,baseline TEXT,xmp_modified INTEGER,xmp_size INTEGER,"
                +"PRIMARY KEY(run_id,media_id),FOREIGN KEY(run_id,media_id) "
                +"REFERENCES metadata_save_items(run_id,media_id) ON DELETE CASCADE)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_restore_guard_media ON metadata_restore_guards(media_id)");
    }

    static void ensureCacheCoverColumns(SQLiteDatabase db){
        for(String table:new String[]{"tag_stats_cache","folder_stats_cache","album_stats_cache"}){
            Set<String> cols=new HashSet<>();
            try(Cursor q=db.rawQuery("PRAGMA table_info("+table+")",null)){
                while(q.moveToNext())cols.add(q.getString(1));
            }
            if(!cols.isEmpty()&&!cols.contains("cover_media_id")){
                db.execSQL("ALTER TABLE "+table+" ADD COLUMN cover_media_id INTEGER NOT NULL DEFAULT 0");
            }
        }
    }
    static void reconcileTagCounts(SQLiteDatabase db){
        db.execSQL("UPDATE media SET tag_count=(SELECT COUNT(*) FROM media_tags mt WHERE mt.media_id=media.id)");
    }
    static void installRevisionTriggers(SQLiteDatabase db){
        CatalogRevision.install(db);
        String guard="COALESCE((SELECT value FROM library_settings WHERE key='sync_import'),'0')='0'";
        // Avoid INSERT OR IGNORE in triggers: SQLite overrides OR IGNORE under outer REPLACE or FK cascade/SET NULL.
        String bumpLib="INSERT INTO library_settings(key,value) SELECT 'library_rev','1' WHERE NOT EXISTS(SELECT 1 FROM library_settings WHERE key='library_rev');"
                +"UPDATE library_settings SET value=CAST(CAST(value AS INTEGER)+1 AS TEXT) WHERE key='library_rev';";
        String bumpDef="INSERT INTO library_settings(key,value) SELECT 'album_def_rev','1' WHERE NOT EXISTS(SELECT 1 FROM library_settings WHERE key='album_def_rev');"
                +"UPDATE library_settings SET value=CAST(CAST(value AS INTEGER)+1 AS TEXT) WHERE key='album_def_rev';";
        for(String name:new String[]{
                "lib_rev_media_ai","lib_rev_media_au","lib_rev_media_ad",
                "lib_rev_rating","lib_rev_favorite",
                "lib_rev_mt_ai","lib_rev_mt_ad",
                "lib_rev_ai_ai","lib_rev_ai_ad","lib_rev_ai_au",
                "lib_rev_albums_ai","lib_rev_albums_au","lib_rev_albums_ad",
                "lib_rev_tags_ai","lib_rev_tags_au","lib_rev_tags_ad",
                "lib_rev_alias_ai","lib_rev_alias_au","lib_rev_alias_ad",
                "lib_rev_fc_ai","lib_rev_fc_au","lib_rev_fc_ad"}){
            db.execSQL("DROP TRIGGER IF EXISTS "+name);
        }
        db.execSQL("CREATE TRIGGER lib_rev_media_ai AFTER INSERT ON media WHEN "+guard+" BEGIN "+bumpLib+" END");
        db.execSQL("CREATE TRIGGER lib_rev_media_au AFTER UPDATE OF deleted,excluded,offline,date_modified,date_taken,date_added,date_collected,folder_key,relative_path,volume,name,path,mime,extension,width,height,size,duration,is_video,gps_present,camera_make,camera_model,lens,iso,aperture,exposure,focal_length ON media WHEN "+guard+" BEGIN "+bumpLib+" END");
        db.execSQL("CREATE TRIGGER lib_rev_rating AFTER UPDATE OF rating ON media WHEN OLD.rating IS NOT NEW.rating AND "+guard+" BEGIN "+CatalogRevision.RATE+" END");
        db.execSQL("CREATE TRIGGER lib_rev_favorite AFTER UPDATE OF favorite ON media WHEN OLD.favorite IS NOT NEW.favorite AND "+guard+" BEGIN "+CatalogRevision.STAR+" END");
        db.execSQL("CREATE TRIGGER lib_rev_media_ad AFTER DELETE ON media WHEN "+guard+" BEGIN "+bumpLib+" END");
        db.execSQL("CREATE TRIGGER lib_rev_mt_ai AFTER INSERT ON media_tags WHEN "+guard+" BEGIN "+CatalogRevision.TAG+" END");
        db.execSQL("CREATE TRIGGER lib_rev_mt_ad AFTER DELETE ON media_tags WHEN "+guard+" BEGIN "+CatalogRevision.TAG+" END");
        db.execSQL("CREATE TRIGGER lib_rev_ai_ai AFTER INSERT ON album_items WHEN "+guard+" BEGIN "+CatalogRevision.MEMBER+" END");
        db.execSQL("CREATE TRIGGER lib_rev_ai_ad AFTER DELETE ON album_items WHEN "+guard+" BEGIN "+CatalogRevision.MEMBER+" END");
        db.execSQL("CREATE TRIGGER lib_rev_ai_au AFTER UPDATE ON album_items WHEN "+guard+" BEGIN "+CatalogRevision.MEMBER+" END");
        db.execSQL("CREATE TRIGGER lib_rev_albums_ai AFTER INSERT ON albums WHEN "+guard+" BEGIN "+bumpLib+bumpDef+" END");
        db.execSQL("CREATE TRIGGER lib_rev_albums_au AFTER UPDATE OF parent_id,is_smart,rule_json,cover_media_id ON albums WHEN "+guard+" BEGIN "+bumpLib+bumpDef+" END");
        db.execSQL("CREATE TRIGGER lib_rev_albums_ad AFTER DELETE ON albums WHEN "+guard+" BEGIN "+bumpLib+bumpDef+" END");
        db.execSQL("CREATE TRIGGER lib_rev_tags_ai AFTER INSERT ON tags WHEN "+guard+" BEGIN "+CatalogRevision.TAG+" END");
        db.execSQL("CREATE TRIGGER lib_rev_tags_au AFTER UPDATE OF name,cover_media_id ON tags WHEN "+guard+" AND (OLD.name<>NEW.name OR COALESCE(OLD.cover_media_id,0)<>COALESCE(NEW.cover_media_id,0)) BEGIN "+CatalogRevision.TAG+" END");
        db.execSQL("CREATE TRIGGER lib_rev_tags_ad AFTER DELETE ON tags WHEN "+guard+" BEGIN "+CatalogRevision.TAG+" END");
        db.execSQL("CREATE TRIGGER lib_rev_alias_ai AFTER INSERT ON tag_aliases WHEN "+guard+" BEGIN "+CatalogRevision.TAG+" END");
        db.execSQL("CREATE TRIGGER lib_rev_alias_au AFTER UPDATE ON tag_aliases WHEN "+guard+" BEGIN "+CatalogRevision.TAG+" END");
        db.execSQL("CREATE TRIGGER lib_rev_alias_ad AFTER DELETE ON tag_aliases WHEN "+guard+" BEGIN "+CatalogRevision.TAG+" END");
        db.execSQL("CREATE TRIGGER lib_rev_fc_ai AFTER INSERT ON folder_covers WHEN "+guard+" BEGIN "+bumpLib+" END");
        db.execSQL("CREATE TRIGGER lib_rev_fc_au AFTER UPDATE ON folder_covers WHEN "+guard+" BEGIN "+bumpLib+" END");
        db.execSQL("CREATE TRIGGER lib_rev_fc_ad AFTER DELETE ON folder_covers WHEN "+guard+" BEGIN "+bumpLib+" END");
    }
    // Installed after HiddenStore. The cached counts and cover URIs are shared across
    // collection screens, including while a hide or restore operation is pending.
    static void installVisibilityRevisions(SQLiteDatabase db){
        String guard=" AND COALESCE((SELECT value FROM library_settings WHERE key='sync_import'),'0')='0'";
        String bump=" BEGIN UPDATE library_settings SET value=CAST(value AS INTEGER)+1 WHERE key='library_rev'; END";
        db.execSQL("CREATE TRIGGER IF NOT EXISTS lib_rev_visibility AFTER UPDATE OF hidden,uri ON media"
                +" WHEN (NEW.hidden IS NOT OLD.hidden OR NEW.uri IS NOT OLD.uri)"+guard+bump);
        db.execSQL("CREATE TRIGGER IF NOT EXISTS lib_rev_pending_ai AFTER INSERT ON hidden_records"
                +" WHEN NEW.state<>1"+guard+bump);
        db.execSQL("CREATE TRIGGER IF NOT EXISTS lib_rev_pending_ad AFTER DELETE ON hidden_records"
                +" WHEN OLD.state<>1"+guard+bump);
        db.execSQL("CREATE TRIGGER IF NOT EXISTS lib_rev_pending_au AFTER UPDATE OF state ON hidden_records"
                +" WHEN (NEW.state=1)<>(OLD.state=1)"+guard+bump);
    }

    static long readLibraryRevision(SQLiteDatabase db){
        return readRevisionKey(db,"library_rev");
    }
    // A stack edit changes the folded scroll order without changing physical collection counts.
    static void bumpStackRevision(SQLiteDatabase db){
        bumpStackDisplayRevision(db);
        if(db!=null)db.execSQL("INSERT OR REPLACE INTO library_settings(key,value) "
                +"SELECT 'stack_members_rev',value FROM library_settings WHERE key='stack_rev'");
    }
    static void bumpStackDisplayRevision(SQLiteDatabase db){
        bumpRevisionKey(db,"stack_rev");
    }
    static long readAlbumDefRevision(SQLiteDatabase db){
        return readRevisionKey(db,"album_def_rev");
    }
    static void bumpLibraryRevision(SQLiteDatabase db){
        bumpRevisionKey(db,"library_rev");
    }
    static void bumpAlbumDefRevision(SQLiteDatabase db){
        bumpRevisionKey(db,"album_def_rev");
    }
    private static long readRevisionKey(SQLiteDatabase db,String key){
        if(db==null)return -1L;
        try(Cursor c=db.rawQuery("SELECT value FROM library_settings WHERE key=?",new String[]{key})){
            if(c.moveToFirst()){
                String v=c.getString(0);
                if(v!=null)return Long.parseLong(v);
            }
        }catch(Exception ignored){}
        return -1L;
    }
    private static void bumpRevisionKey(SQLiteDatabase db,String key){
        if(db==null)return;
        db.execSQL("INSERT OR IGNORE INTO library_settings(key,value) VALUES(?,'1')",new Object[]{key});
        db.execSQL("UPDATE library_settings SET value=CAST(CAST(value AS INTEGER)+1 AS TEXT) WHERE key=?",new Object[]{key});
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
