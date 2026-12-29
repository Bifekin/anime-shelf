package com.animeshelf.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class AppDatabase extends SQLiteOpenHelper {

    static final String DB_NAME = "anime_shelf.db";
    static final int DB_VERSION = 38;
    final MenuCounts menuCounts = new MenuCounts();
    private static final byte[] SQLITE_MAGIC = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
    private volatile boolean openedOnce;
    private final Object upgradePrepLock = new Object();
    private int preUpgradeSnapshotVersion = -1;
    private static AppDatabase INSTANCE;
    private final Context context;
    // This key is local to the live database. It is never imported from a portable backup.
    private volatile Long fileEpoch;

    // Used by the viewer's main-thread generation check. Never open a database here.
    Long cachedFileEpoch() { return fileEpoch; }

    long fileEpoch() {
        Long value=fileEpoch;
        if(value==null){
            getReadableDatabase();
            value=fileEpoch;
        }
        if(value==null)throw new IllegalStateException("图库当前不可用");
        return value;
    }

    long stageFileEpoch(SQLiteDatabase db) {
        if(!db.inTransaction())throw new IllegalStateException("必须与图库替换一起提交");
        long next=Math.incrementExact(fileEpoch());
        db.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES('file_epoch',?)",
                new Object[]{Long.toString(next)});
        return next;
    }

    void publishFileEpoch(long committed) {
        fileEpoch=committed;
    }

    public static synchronized AppDatabase get(Context context) {
        if (INSTANCE == null) {
            INSTANCE = new AppDatabase(context.getApplicationContext());
        }
        return INSTANCE;
    }

    private AppDatabase(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
        this.context=context;
        setWriteAheadLoggingEnabled(true);
    }

    public Context appContext() {
        return context;
    }

    boolean isOpened() {
        return openedOnce;
    }

    static boolean hasExistingDatabaseFile(Context context) {
        File dbFile = context.getDatabasePath(DB_NAME);
        return dbFile != null && dbFile.isFile() && dbFile.length() > 0;
    }

    /**
     * Reads SQLite header bytes 60..63 (big-endian user_version) with zero SQLite overhead.
     * Returns 0 when the database file does not exist yet or is not a valid SQLite 3 file.
     */
    static int peekFileVersion(Context context) {
        File dbFile = context.getDatabasePath(DB_NAME);
        if (dbFile == null || !dbFile.isFile() || dbFile.length() < 64) return 0;
        byte[] header = new byte[64];
        try (InputStream in = new FileInputStream(dbFile)) {
            int read = 0;
            while (read < header.length) {
                int n = in.read(header, read, header.length - read);
                if (n < 0) return 0;
                read += n;
            }
        } catch (Exception ignored) {
            return 0;
        }
        for (int i = 0; i < SQLITE_MAGIC.length; i++) {
            if (header[i] != SQLITE_MAGIC[i]) return 0;
        }
        return ((header[60] & 0xff) << 24)
                | ((header[61] & 0xff) << 16)
                | ((header[62] & 0xff) << 8)
                | (header[63] & 0xff);
    }

    static boolean needsUpgrade(Context context) {
        int fileVersion = peekFileVersion(context);
        return fileVersion > 0 && fileVersion < DB_VERSION;
    }

    /**
     * Runs LibraryBackup.beforeUpgrade() outside SQLiteOpenHelper's upgrade transaction so
     * VACUUM INTO / wal_checkpoint + atomic copy can complete in <1s instead of slow row-by-row copy.
     */
    void prepareForUpgradeIfNeeded() {
        if (openedOnce) return;
        int headerVersion = peekFileVersion(context);
        if (headerVersion <= 0 || headerVersion >= DB_VERSION) return;
        synchronized (upgradePrepLock) {
            if (openedOnce || preUpgradeSnapshotVersion == headerVersion) return;
            File dbFile = context.getDatabasePath(DB_NAME);
            if (dbFile == null || !dbFile.isFile()) return;
            SQLiteDatabase standalone = null;
            try {
                standalone = SQLiteDatabase.openDatabase(dbFile.getPath(), null, SQLiteDatabase.OPEN_READWRITE);
                int actualVersion = standalone.getVersion();
                if (actualVersion > 0 && actualVersion < DB_VERSION) {
                    if (preUpgradeSnapshotVersion != actualVersion) {
                        LibraryBackup.beforeUpgrade(context, standalone, actualVersion);
                        preUpgradeSnapshotVersion = actualVersion;
                    }
                }
            } catch (Exception ignored) {
                // Fall back cleanly to onUpgrade()'s own LibraryBackup.beforeUpgrade().
                preUpgradeSnapshotVersion = -1;
            } finally {
                if (standalone != null && standalone.isOpen()) standalone.close();
            }
        }
    }

    private boolean consumePreUpgradeSnapshot(int oldVersion) {
        synchronized (upgradePrepLock) {
            if (preUpgradeSnapshotVersion == oldVersion && oldVersion > 0) {
                preUpgradeSnapshotVersion = -1;
                return true;
            }
            return false;
        }
    }

    @Override
    public SQLiteDatabase getWritableDatabase() {
        if (!openedOnce) prepareForUpgradeIfNeeded();
        return super.getWritableDatabase();
    }

    @Override
    public SQLiteDatabase getReadableDatabase() {
        if (!openedOnce) prepareForUpgradeIfNeeded();
        return super.getReadableDatabase();
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.setForeignKeyConstraintsEnabled(true);
        pragma(db, "PRAGMA synchronous=NORMAL");
        pragma(db, "PRAGMA temp_store=MEMORY");
        pragma(db, "PRAGMA cache_size=-16000");
        pragma(db, "PRAGMA mmap_size=67108864");
        pragma(db, "PRAGMA busy_timeout=5000");
    }

    private static void pragma(SQLiteDatabase db, String sql) {
        try (Cursor c = db.rawQuery(sql, null)) {
            if (c != null) c.moveToFirst();
        } catch (Exception ignored) {
        }
    }

    @Override
    public void close() {
        TagCatalog.flushPendingCacheWrites();
        FolderStatsCache.flushPendingCacheWrites();
        AlbumRepository.flushPendingCacheWrites();
        synchronized (this) {
            openedOnce = false;
            synchronized (upgradePrepLock) {
                preUpgradeSnapshotVersion = -1;
            }
            TagSearchIndex.invalidate();
            TagCatalogCache.invalidate();
            FolderStatsCache.invalidate();
            AlbumRules.invalidateCache();
            super.close();
            fileEpoch=null;
        }
    }

    void optimizePlanner() {
        try (Cursor ignored = getWritableDatabase().rawQuery("PRAGMA optimize", null)) {
            if (ignored != null) ignored.moveToFirst();
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onOpen(SQLiteDatabase db){
        super.onOpen(db);
        if(!db.isReadOnly() && !openedOnce){
            openedOnce=true;
            LibrarySchema.ensureCacheCoverColumns(db);
            LibrarySchema.installPictureBookmarks(db);
            LibrarySchema.ensureBrowseIndexes(db);
            VideoDimensions.ensureIndex(db);
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_offline_id ON media(id) WHERE offline=1");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_trash_time ON media(deleted,trashed_at DESC,id DESC) WHERE deleted=1");
            db.execSQL("CREATE INDEX IF NOT EXISTS media_missing_folder_key ON media(folder_key) WHERE folder_key IS NULL OR folder_key=''");
            DuplicateFiles.ensure(db);
            GlobalSearch.ensure(db);
            AutoTagStore.install(db);
            ModelTasks.install(db);
            AssistStore.install(db);
            AssistRecommendationCache.install(db);
            PersonalSettings.watchStacks(db);
            ImageSearchIndex.install(db);
            ImageSearchIndex.installSimilarGroups(db);
            MenuCounts.install(db);
            ImageScope.install(db);
            SimilarIgnoreState.install(db);
            // Old imported rows can have a relative path but no key. Repair before a
            // persisted folder count is used, even when the first page is a deep link.
            backfillFolderKeys(db);
        }
        try(Cursor row=db.rawQuery("SELECT value FROM library_settings WHERE key='file_epoch'",null)){
            fileEpoch=row.moveToFirst()?Long.parseLong(row.getString(0)):
                    context.getSharedPreferences("fileTasks",0).getLong("epoch",0);
        }
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE folders (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "uri TEXT NOT NULL UNIQUE," +
                "name TEXT," +
                "added_at INTEGER DEFAULT 0," +
                "last_scan INTEGER DEFAULT 0)");

        db.execSQL("CREATE TABLE media (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "uri TEXT NOT NULL UNIQUE," +
                "path TEXT," +
                "folder_key TEXT," +
                "name TEXT NOT NULL," +
                "relative_path TEXT," +
                "mime TEXT," +
                "size INTEGER DEFAULT 0," +
                "date_added INTEGER DEFAULT 0," +
                "date_modified INTEGER DEFAULT 0," +
                "width INTEGER DEFAULT 0," +
                "height INTEGER DEFAULT 0," +
                "is_video INTEGER DEFAULT 0," +
                "favorite INTEGER DEFAULT 0," +
                "rating INTEGER DEFAULT 0," +
                "deleted INTEGER DEFAULT 0," +
                "analyzed INTEGER DEFAULT 0," +
                "tag_count INTEGER NOT NULL DEFAULT 0," +
                "created_at INTEGER DEFAULT 0)");

        db.execSQL("CREATE INDEX idx_media_date ON media(date_added)");
        db.execSQL("CREATE INDEX idx_media_video ON media(is_video)");
        db.execSQL("CREATE INDEX idx_media_fav ON media(favorite)");
        db.execSQL("CREATE INDEX idx_media_deleted ON media(deleted)");
        db.execSQL("CREATE INDEX idx_media_analyzed ON media(analyzed)");

        db.execSQL("CREATE TABLE albums (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "name TEXT NOT NULL," +
                "parent_id INTEGER," +
                "cover_media_id INTEGER DEFAULT 0," +
                "is_smart INTEGER DEFAULT 0," +
                "rule_json TEXT," +
                "created_at INTEGER DEFAULT 0," +
                "sort_order INTEGER DEFAULT 0," +
                "FOREIGN KEY(parent_id) REFERENCES albums(id) ON DELETE SET NULL)");

        db.execSQL("CREATE INDEX idx_albums_parent ON albums(parent_id)");

        db.execSQL("CREATE TABLE album_items (" +
                "album_id INTEGER NOT NULL," +
                "media_id INTEGER NOT NULL," +
                "position INTEGER DEFAULT 0," +
                "added_at INTEGER DEFAULT 0," +
                "PRIMARY KEY(album_id, media_id)," +
                "FOREIGN KEY(album_id) REFERENCES albums(id) ON DELETE CASCADE," +
                "FOREIGN KEY(media_id) REFERENCES media(id) ON DELETE CASCADE)");

        db.execSQL("CREATE INDEX idx_album_items_album ON album_items(album_id, position)");
        db.execSQL("CREATE INDEX idx_album_items_media ON album_items(media_id)");

        db.execSQL("CREATE TABLE tags (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "name TEXT NOT NULL UNIQUE," +
                "parent_id INTEGER," +
                "color TEXT," +
                "created_at INTEGER DEFAULT 0)");

        db.execSQL("CREATE TABLE media_tags (" +
                "media_id INTEGER NOT NULL," +
                "tag_id INTEGER NOT NULL," +
                "source TEXT DEFAULT 'MANUAL'," +
                "confidence REAL DEFAULT 1.0," +
                "confirmed INTEGER DEFAULT 1," +
                "PRIMARY KEY(media_id, tag_id)," +
                "FOREIGN KEY(media_id) REFERENCES media(id) ON DELETE CASCADE," +
                "FOREIGN KEY(tag_id) REFERENCES tags(id) ON DELETE CASCADE)");

        db.execSQL("CREATE INDEX idx_media_tags_tag ON media_tags(tag_id)");
        // The primary key covers media lookups. Keep the narrower tag index for hot counts.

        LibrarySchema.install(db);
        TagGroups.migrateLegacy(db);
        com.animeshelf.app.hidden.HiddenStore.install(db);
        LibrarySchema.installCollectedIndex(db);
        StackSchema.install(db);
        StackSchema.installReview(db);
        LibrarySchema.installVisibilityRevisions(db);
        OriginStore.install(db);
        BatchStore.install(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (!consumePreUpgradeSnapshot(oldVersion)) {
            LibraryBackup.beforeUpgrade(context, db, oldVersion);
        }
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE media ADD COLUMN path TEXT");
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE tags ADD COLUMN parent_id INTEGER");
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE media ADD COLUMN folder_key TEXT");
        }
        if(oldVersion<5){
            LibrarySchema.install(db);
            db.execSQL("INSERT OR IGNORE INTO sidecar_jobs(media_id,status) SELECT id,'PENDING' FROM media WHERE favorite<>0 OR rating<>0 OR EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=media.id)");
        }
        if(oldVersion<6)TagGroups.migrateLegacy(db);
        if(oldVersion<7){LibrarySchema.install(db);}
        if(oldVersion<8)LibrarySchema.install(db);
        if(oldVersion<9)LibrarySchema.install(db);
        if(oldVersion<10)LibrarySchema.install(db);
        if(oldVersion<11)LibrarySchema.install(db);
        if(oldVersion<12)LibrarySchema.install(db);
        if(oldVersion<13){LibrarySchema.install(db);for(String retired:new String[]{"suggestions","templates","import_profiles","label_rules","import_staging"})db.execSQL("DROP TABLE IF EXISTS "+retired);}
        if(oldVersion<15)LibrarySchema.install(db);
        if(oldVersion<16)TagColors.migrateGroups(db);
        if(oldVersion<17)TagColors.fillMissing(db);
        if(oldVersion<18)LibrarySchema.install(db);
        if(oldVersion<19)LibrarySchema.install(db);
        if(oldVersion<20){
            AssistStore.installScores(db);
            AssistStore.installCandidates(db);
        }
        if(oldVersion<21){
            LibrarySchema.install(db);
            LibrarySchema.reconcileTagCounts(db);
        }
        if(oldVersion<22){
            LibrarySchema.install(db);
        }
        if(oldVersion<23){
            LibrarySchema.install(db);
        }
        if(oldVersion<24){
            LibrarySchema.install(db);
        }
        if(oldVersion<25){
            LibrarySchema.install(db);
            if(AssistRecommendationCache.isInstalled(db)){
                AssistRecommendationCache.reinstallTagWatches(db);
            }
        }
        if(oldVersion<26){
            if(AssistRecommendationCache.isInstalled(db)){
                AssistRecommendationCache.upgradeMediaStampRev(db);
            }
        }
        if(oldVersion<27)com.animeshelf.app.hidden.HiddenStore.install(db);
        if(oldVersion<28)StackSchema.install(db);
        if(oldVersion<29)StackSchema.installReview(db);
        if(oldVersion<30){
            StackSchema.upgradeMemberRemoval(db);
            LibrarySchema.installVisibilityRevisions(db);
            LibrarySchema.bumpLibraryRevision(db);
        }
        if(oldVersion<31)OriginStore.install(db);
        if(oldVersion<32)ensureVideoCoverFrame(db);
        if(oldVersion<33)BatchStore.install(db);
        if(oldVersion<34&&newVersion>=34){
            LibrarySchema.installRestoreGuards(db);
            LibrarySchema.installRevisionTriggers(db);
            LibrarySchema.bumpLibraryRevision(db);
        }
        if(oldVersion<35&&newVersion>=35){
            ModelTasks.retireLegacyIndexes(db);
        }
        if(oldVersion>=33&&oldVersion<36&&newVersion>=36)BatchStore.compactIdleSchema(db);
        if(oldVersion<37&&newVersion>=37)PersonalSettings.upgrade(db);
        if(oldVersion<38&&newVersion>=38){
            LibrarySchema.installMediaTimes(db);
            LibrarySchema.installCollectedIndex(db);
            LibrarySchema.installRevisionTriggers(db);
            LibrarySchema.bumpLibraryRevision(db);
        }
    }

    static void ensureVideoCoverFrame(SQLiteDatabase db){
        try(Cursor columns=db.rawQuery("PRAGMA table_info(media)",null)){
            while(columns.moveToNext())if("cover_frame_ms".equals(columns.getString(1)))return;
        }
        db.execSQL("ALTER TABLE media ADD COLUMN cover_frame_ms INTEGER NOT NULL DEFAULT 0");
    }

    void setVideoCoverFrame(long mediaId,long frameMs){
        ContentValues values=new ContentValues();
        values.put("cover_frame_ms",Math.max(0L,frameMs));
        if(getWritableDatabase().update("media",values,
                "id=? AND is_video=1 AND deleted=0 AND offline=0",new String[]{Long.toString(mediaId)})!=1)
            throw new IllegalStateException("视频不可用，请刷新后重试");
    }

    // ------------------------------------------------------------
    // media
    // ------------------------------------------------------------

    Context context() { return context; }

    public long upsertMedia(Models.MediaItem m) {
        return upsertMedia(m, null);
    }

    long upsertMedia(Models.MediaItem m, Integer excluded) {
        SQLiteDatabase db = getWritableDatabase();
        if(db.inTransaction())return writeMedia(db,m,excluded,null);
        var proof=Thread.holdsLock(SidecarManager.LOCK)?null:OfflineIdentity.preflight(context,db,m,()->false);
        db.beginTransactionNonExclusive();
        try{
            long id=writeMedia(db,m,excluded,proof);
            db.setTransactionSuccessful();
            return id;
        }finally{db.endTransaction();}
    }

    long writeMedia(SQLiteDatabase db,Models.MediaItem m,Integer excluded,OfflineIdentity.Proof proof){
        if(!db.inTransaction())throw new IllegalStateException("媒体更新需要写事务");
        if(m.uri!=null&&m.uri.startsWith("content://media/")){
            try(Cursor known=db.rawQuery("SELECT uri,document_parent FROM media WHERE volume=? COLLATE NOCASE AND folder_key=? AND name=? AND deleted=0 AND hidden=0 AND offline=0 AND (uri LIKE 'content://%/document/%' OR uri LIKE 'file:%') LIMIT 2",new String[]{m.volume,FolderUtils.normalize(m.relativePath),m.name})){
                if(known.moveToFirst()){String uri=known.getString(0),parent=known.getString(1);if(!known.moveToNext()){m.uri=uri;m.documentParent=parent;}}
            }
        }
        String restoredDigest=OfflineIdentity.prepare(db,m,proof);
        ContentValues v = new ContentValues();
        v.put("uri", m.uri);
        v.put("volume",m.volume);
        v.put("document_parent",m.documentParent);
        v.put("sidecar_key",LibrarySchema.key(m.volume,m.relativePath,m.name));
        v.put("offline",0);
        if (excluded != null) v.put("excluded", excluded);
        v.put("duration",m.duration);
        m.dateTaken=LibrarySchema.validTime(m.dateTaken);
        v.put("date_taken",m.dateTaken);
        v.put("path", m.path == null ? "" : m.path);
        v.put("folder_key", FolderUtils.normalize(m.relativePath));
        v.put("name", m.name == null ? "" : m.name);
        v.put("sort_name",NaturalNames.key(m.name));
        v.put("extension",NaturalNames.extension(m.name));
        v.put("relative_path", m.relativePath == null ? "" : m.relativePath);
        v.put("mime", m.mime == null ? "" : m.mime);
        v.put("size", m.size);
        v.put("date_added", m.dateAdded);
        v.put("date_modified", m.dateModified);
        m.dateCollected=LibrarySchema.validTime(m.dateModified);
        v.put("date_collected",m.dateCollected);
        v.put("effective_time", m.dateTaken > 0 ? m.dateTaken : m.dateModified);
        v.put("width", m.width);
        v.put("height", m.height);
        v.put("is_video", m.video ? 1 : 0);
        v.put("created_at", System.currentTimeMillis());

        long id = db.insertWithOnConflict("media", null, v, SQLiteDatabase.CONFLICT_IGNORE);
        if (id == -1) {
            Cursor c = db.query("media", new String[]{"id", "date_modified", "analyzed", "size", "is_video", "metadata_done", "width", "height", "duration",
                    "date_collected", "date_taken", "name", "folder_key", "volume"},
                    "uri=?", new String[]{m.uri}, null, null, null);
            if (c.moveToFirst()) {
                id = c.getLong(0);
                long oldModified = c.getLong(1);
                if(c.getLong(9)>0)m.dateCollected=c.getLong(9);
                int analyzed = c.getInt(2);
                ContentValues u = new ContentValues();
                u.put("path", m.path);
                u.put("volume",m.volume);
                if(m.documentParent!=null&&!m.documentParent.isEmpty())u.put("document_parent",m.documentParent);
                u.put("sidecar_key",LibrarySchema.key(m.volume,m.relativePath,m.name));
                u.put("offline",0);
                if (excluded != null) u.put("excluded", excluded);
                boolean sameType = (c.getInt(4) != 0) == m.video;
                boolean sameRevision = sameType && (oldModified == m.dateModified || restoredDigest!=null) && c.getLong(3) == m.size;
                if(restoredDigest!=null&&sameRevision){
                    // Directory listings may not supply dimensions, duration or EXIF.
                    if(c.getInt(6)>0&&c.getInt(7)>0){m.width=c.getInt(6);m.height=c.getInt(7);}
                    if(c.getLong(8)>0)m.duration=c.getLong(8);
                    if(c.getLong(10)>0)m.dateTaken=c.getLong(10);
                    if(m.dateModified<=0)m.dateModified=oldModified;
                }
                // A provider alias may have no capture time although EXIF was already decoded.
                // Only reuse it for an unchanged file at the same location, never a reused URI.
                if(sameRevision && m.dateTaken==0 && c.getLong(10)>0
                        && c.getString(11).equals(m.name) && v.getAsString("folder_key").equals(c.getString(12))
                        && m.volume!=null && m.volume.equalsIgnoreCase(c.getString(13))){
                    m.dateTaken=LibrarySchema.validTime(c.getLong(10));
                }
                if (m.video && sameRevision && c.getInt(5) == VideoDimensions.VERIFIED) {
                    // Renames, restored aliases and provider refreshes can carry raw track dimensions.
                    m.width = c.getInt(6);
                    m.height = c.getInt(7);
                    if (m.duration <= 0) m.duration = c.getLong(8);
                }
                // Rescan saw a different revision at a reused URI. App moves and verified restores keep identity.
                if(!sameRevision)db.delete("picture_bookmarks","media_id=?",new String[]{Long.toString(id)});
                if (!sameType || (m.video && !sameRevision)) u.put("metadata_done", 0);
                u.put("duration",m.duration);
                u.put("date_taken",m.dateTaken);
                u.put("folder_key", FolderUtils.normalize(m.relativePath));
                u.put("name", m.name);
                u.put("sort_name",NaturalNames.key(m.name));
                u.put("extension",NaturalNames.extension(m.name));
                u.put("relative_path", m.relativePath);
                u.put("mime", m.mime);
                u.put("size", m.size);
                u.put("date_added", m.dateAdded);
                u.put("date_modified", m.dateModified);
                u.put("effective_time", m.dateTaken > 0 ? m.dateTaken : m.dateModified);
                u.put("width", m.width);
                u.put("height", m.height);
                u.put("is_video", m.video ? 1 : 0);
                if (restoredDigest!=null) {
                    u.put("hash",restoredDigest);
                } else if (oldModified != m.dateModified || c.getLong(3) != m.size) {
                    // A reused MediaStore URI is not proof of identity. In-app moves update in place.
                    db.delete("media_origin","media_id=?",new String[]{Long.toString(id)});
                    u.put("analyzed", 0);
                    u.put("metadata_done",0);
                    u.putNull("hash");
                    u.putNull("gps_present");
                } else {
                    u.put("analyzed", analyzed);
                }
                db.update("media", u, "id=?", new String[]{String.valueOf(id)});
                if(restoredDigest!=null)BackupMedia.attachDerived(db,id,restoredDigest,m);
            }
            c.close();
        }
        return id;
    }

    public List<Models.MediaItem> getMediaByFilter(String filter, String query, int limit) {
        StringBuilder where = new StringBuilder("m.deleted=0");
        List<String> args = new ArrayList<>();
        if ("favorites".equals(filter)) {
            where.append(" AND m.favorite=1");
        } else if ("videos".equals(filter)) {
            where.append(" AND m.is_video=1");
        } else if ("untagged".equals(filter)) {
            where.append(" AND NOT EXISTS (SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id)");
        } else if ("rated".equals(filter)) {
            where.append(" AND m.rating>0");
        }
        if (query != null && !query.trim().isEmpty()) {
            String q = "%" + query.trim() + "%";
            where.append(" AND (m.name LIKE ? OR m.relative_path LIKE ? OR EXISTS (" +
                    "SELECT 1 FROM media_tags mt JOIN tags t ON t.id=mt.tag_id " +
                    "WHERE mt.media_id=m.id AND t.name LIKE ?))");
            args.add(q);
            args.add(q);
            args.add(q);
        }
        return queryMedia(where.toString(), args.toArray(new String[0]),
                "m.date_added DESC, m.id DESC", limit);
    }

    public List<Models.MediaItem> getMediaByAlbum(long albumId, int limit) {
        String sql = "SELECT m.* FROM media m JOIN album_items ai ON ai.media_id=m.id " +
                "WHERE m.deleted=0 AND ai.album_id=? ORDER BY ai.position ASC, m.date_added DESC LIMIT ?";
        return rawMedia(sql, new String[]{String.valueOf(albumId), String.valueOf(limit)});
    }

    public List<Models.MediaItem> getMediaByTag(long tagId, int limit) {
        String sql = "SELECT m.* FROM media m JOIN media_tags mt ON mt.media_id=m.id " +
                "WHERE m.deleted=0 AND mt.tag_id=? ORDER BY m.date_added DESC, m.id DESC LIMIT ?";
        return rawMedia(sql, new String[]{String.valueOf(tagId), String.valueOf(limit)});
    }

    public List<Models.MediaItem> getMediaBySmart(SmartRule rule, int limit) {
        SmartRule.Sql sql = AlbumRules.sql(this,rule);
        return queryMedia(visibleSmartWhere(sql), sql.args.toArray(new String[0]),
                "m.date_added DESC, m.id DESC", limit);
    }

    public Models.MediaItem getMedia(long id) {
        try(Cursor c=getReadableDatabase().query("media",null,"id=? AND deleted IN(0,1)",
                new String[]{""+id},null,null,null)){
            return c.moveToFirst()?new MediaReader(c).read():null;
        }
    }
    int mediaState(long id){
        try(Cursor c=getReadableDatabase().rawQuery("SELECT deleted FROM media WHERE id=?",new String[]{""+id})){
            return c.moveToFirst()?c.getInt(0):-1;
        }
    }

    public void setFavorite(long mediaId, boolean favorite) {
        ContentValues v = new ContentValues();
        v.put("favorite", favorite ? 1 : 0);
        getWritableDatabase().update("media", v, "id=? AND deleted IN(0,1)", new String[]{String.valueOf(mediaId)});
    }

    public void setRating(long mediaId, int rating) {
        ContentValues v = new ContentValues();
        v.put("rating", Math.max(0, Math.min(5, rating)));
        getWritableDatabase().update("media", v, "id=? AND deleted IN(0,1)", new String[]{String.valueOf(mediaId)});
    }

    /** Compare the visible identity and previous rating in the UPDATE, including on a delayed write. */
    boolean rateDisplayed(Models.MediaItem item, int before, int stars, FileTaskMedia.Stamp scope, boolean random) {
        SQLiteDatabase sql=getWritableDatabase();
        sql.beginTransactionNonExclusive();
        try{
            if(!scope.current(appContext()))return false;
            ContentValues v=new ContentValues();
            v.put("rating",stars);
            String where="id=? AND uri=? AND size=? AND date_modified=? AND rating=? AND deleted=0"
                    +" AND excluded=0 AND hidden=? AND offline=? AND is_video=?"
                    +com.animeshelf.app.hidden.HiddenSql.notPending("media");
            if(random)where+=" AND offline=0 AND hidden=0 AND is_video=0"
                    +" AND NOT EXISTS(SELECT 1 FROM hidden_records WHERE media_id=media.id)";
            String[] args={""+item.id,item.uri,""+item.size,""+item.dateModified,""+before,
                    item.hidden?"1":"0",item.offline?"1":"0",item.video?"1":"0"};
            if(sql.update("media",v,where,args)!=1)return false;
            MetadataQueue.changed(appContext());
            if(!scope.current(appContext()))return false;
            sql.setTransactionSuccessful();
            return true;
        }finally{sql.endTransaction();}
    }

    public void softDelete(long mediaId) {
        ContentValues v = new ContentValues();
        v.put("deleted", 1);
        v.put("trashed_at",System.currentTimeMillis());
        getWritableDatabase().update("media", v, "id=? AND deleted IN(0,1)", new String[]{String.valueOf(mediaId)});
    }

    public List<Models.MediaItem> getMediaByFolder(String folderPath, int limit) {
        backfillFolderKeys(getWritableDatabase());
        String key = folderPath == null ? "未分类" : folderPath;
        String sql = "SELECT m.* FROM media m WHERE m.deleted=0 AND m.folder_key=? " +
                "ORDER BY m.date_added DESC, m.id DESC LIMIT ?";
        return rawMedia(sql, new String[]{key, String.valueOf(limit)});
    }

    static String missingFolderKeys(String columns,int limit) {
        String select="SELECT "+columns+" FROM media INDEXED BY media_missing_folder_key WHERE ";
        return select+"folder_key IS NULL UNION ALL "+select+"folder_key='' LIMIT "+limit;
    }

    static void backfillFolderKeys(SQLiteDatabase db) {
        try(Cursor check=db.rawQuery(missingFolderKeys("1",1),null)){
            if(!check.moveToFirst())return;
        }
        boolean ownTransaction=!db.inTransaction();
        if(ownTransaction)db.beginTransactionNonExclusive();
        try(android.database.sqlite.SQLiteStatement update=db.compileStatement("UPDATE media SET folder_key=? WHERE id=?")){
            List<Long> ids=new ArrayList<>(512);
            List<String> keys=new ArrayList<>(512);
            while(true){
                ids.clear();
                keys.clear();
                try(Cursor rows=db.rawQuery(missingFolderKeys("id,relative_path",512),null)){
                    while(rows.moveToNext()){
                        ids.add(rows.getLong(0));
                        keys.add(FolderUtils.normalize(rows.getString(1)));
                    }
                }
                if(ids.isEmpty())break;
                for(int n=0;n<ids.size();n++){
                    update.bindString(1,keys.get(n));
                    update.bindLong(2,ids.get(n));
                    update.executeUpdateDelete();
                }
            }
            if(ownTransaction)db.setTransactionSuccessful();
        }finally{if(ownTransaction)db.endTransaction();}
    }

    public List<Models.FolderNode> getFolderTree(){return getFolderTree(true);}
    List<Models.FolderNode> getFolderTree(boolean covers) {
        return getFolderTree(covers,false);
    }
    List<Models.FolderNode> getFolderTree(boolean covers,boolean imagesOnly) {
        FolderStatsCache.TreeResult tree=FolderStatsCache.readTree(context,this,imagesOnly,false);
        if(covers)resolveFolderCovers(tree.nodes);
        return tree.roots;
    }

    public List<Models.FolderNode> getFolderTreeDefinitions() {
        return getFolderTreeDefinitions(false);
    }

    List<Models.FolderNode> getFolderTreeDefinitions(boolean imagesOnly) {
        return FolderStatsCache.readTree(context,this,imagesOnly,true).roots;
    }

    public List<Models.FolderNode> getChildFolderDefinitions(String folderPath) {
        return FolderStatsCache.readChildFolderDefinitions(context,this,folderPath);
    }

    void resolveFolderCovers(Map<String,Models.FolderNode> nodes){
        if(nodes==null||nodes.isEmpty())return;
        Map<String,String> resolved=CategoryCovers.resolveFolderCoversBatch(context,this,new ArrayList<>(nodes.values()),
                CategoryCovers.folderSortKey(context,this),false);
        for(Map.Entry<String,String> entry:resolved.entrySet()){
            Models.FolderNode node=nodes.get(entry.getKey());
            if(node!=null&&node.coverUri==null)node.coverUri=entry.getValue();
        }
    }

    public List<Models.FolderNode> getChildFolders(String folderPath) {
        if(folderPath==null||folderPath.isEmpty())return getFolderTree();
        int separator=folderPath.indexOf('|');
        if(separator<1)return new ArrayList<>();
        String volume=folderPath.substring(0,separator),path=folderPath.substring(separator+1);
        // Use the NOCASE index while retaining the exact volume identity used by the tree.
        String scope=" AND volume=? COLLATE NOCASE AND volume=? COLLATE BINARY";
        String[] args={volume,volume};
        if(!path.isEmpty()){
            // In binary order the character after '/' is '0', so this range contains only descendants.
            scope+=" AND folder_key>=? AND folder_key<?";
            args=new String[]{volume,volume,path+"/",path+"0"};
        }
        List<Models.FolderNode> roots=readFolderTreeScoped(scope,args);
        if(roots.isEmpty())return new ArrayList<>();
        Models.FolderNode found=findFolder(roots.get(0),folderPath);
        if(found==null)return new ArrayList<>();
        Map<String,Models.FolderNode> children=new java.util.LinkedHashMap<>();
        for(Models.FolderNode child:found.children)children.put(child.path,child);
        if(!children.isEmpty())resolveFolderCovers(children);
        return found.children;
    }

    private List<Models.FolderNode> readFolderTreeScoped(String scope,String[] args) {
        List<Models.FolderNode> roots=new ArrayList<>();java.util.Map<String,Models.FolderNode> nodes=new java.util.LinkedHashMap<>();
        String sql="SELECT volume,CASE WHEN COALESCE(relative_path,'')='' THEN '' ELSE folder_key END AS folder,COUNT(*),MAX(date_modified) FROM media WHERE deleted=0 AND excluded=0 AND offline=0"
                +scope+" GROUP BY volume,folder ORDER BY volume,folder";
        try(Cursor c=getReadableDatabase().rawQuery(sql,args)){
            while(c.moveToNext()){
                String volume=c.getString(0),path=c.getString(1);if(path==null)path="未分类";
                int count=c.getInt(2);String key=volume+"|";
                Models.FolderNode parent=nodes.get(key);
                if(parent==null){parent=new Models.FolderNode();parent.path=key;parent.name="primary".equalsIgnoreCase(volume)?"内部存储":"存储卡 "+volume;parent.nameLower();parent.pathLower();nodes.put(key,parent);roots.add(parent);}
                parent.modified=Math.max(parent.modified,c.getLong(3));parent.totalCount+=count;
                for(String part:path.split("/")){
                    if(part.isEmpty())continue;key+=part;Models.FolderNode node=nodes.get(key);
                    if(node==null){node=new Models.FolderNode();node.path=key;node.name=part;node.nameLower();node.pathLower();nodes.put(key,node);parent.children.add(node);}
                    node.modified=Math.max(node.modified,c.getLong(3));node.totalCount+=count;parent=node;key+="/";
                }
                parent.directCount+=count;parent.directModified=Math.max(parent.directModified,c.getLong(3));
            }
        }
        CategoryOrder.folders(context,roots);
        return roots;
    }

    private Models.FolderNode findFolder(Models.FolderNode node, String path) {
        if (node.path.equals(path)) return node;
        for (Models.FolderNode child : node.children) {
            Models.FolderNode found = findFolder(child, path);
            if (found != null) return found;
        }
        return null;
    }

    // ------------------------------------------------------------
    // albums
    // ------------------------------------------------------------

    public List<Models.Album> getAlbumDefinitions(boolean includeSmart) {
        return AlbumRepository.getAlbumDefinitions(this, includeSmart);
    }

    List<Models.Album> getChildAlbumDefinitions(long parentId) {
        return AlbumRepository.getChildAlbumDefinitions(this, parentId);
    }

    public List<Models.Album> getAlbums() {
        return AlbumRepository.getAlbums(this);
    }

    private static final String STATE_JOIN = " LEFT JOIN sidecar_jobs thumb_job ON thumb_job.media_id=m.id";

    private static String thumbnailColumns() {
        String modelRead = "(m.is_video=0 AND (" + AssistStore.ANY_CACHED + "))";
        return "m.tag_count,COALESCE(thumb_job.status,'SAVED')," + modelRead;
    }

    private static void readThumbnailState(Cursor rows, int start, Models.MediaItem item) {
        item.tagCount = rows.getInt(start);
        item.hasTags = item.tagCount > 0;
        item.metadataSaveState = rows.getString(start + 1);
        item.metadataPending = !"SAVED".equals(item.metadataSaveState);
        item.modelRead = rows.getInt(start + 2) != 0;
    }

    private void thumbnailStates(List<Models.MediaItem> rows){
        if (rows.isEmpty()) return;
        String select = "SELECT m.id," + thumbnailColumns() + " FROM media m" + STATE_JOIN + " WHERE m.id IN(";
        for(int start=0;start<rows.size();start+=240){
            List<String> args=new ArrayList<>();java.util.Map<Long,Models.MediaItem> items=new java.util.HashMap<>();
            for(int i=start;i<Math.min(start+240,rows.size());i++){
                Models.MediaItem m=rows.get(i);args.add(""+m.id);items.put(m.id,m);
            }
            try(Cursor states=getReadableDatabase().rawQuery(select
                    +BulkMetadataEdit.marks(args.size())+")",args.toArray(new String[0]))){
                while(states.moveToNext()){
                    Models.MediaItem item = items.get(states.getLong(0));
                    if (item != null) readThumbnailState(states, 1, item);
                }
            }
        }
    }

    public Models.Album getAlbum(long id) {
        return AlbumRepository.getAlbum(this, id);
    }

    public long createAlbum(String name, Long parentId, boolean smart, String ruleJson) {
        SQLiteDatabase sql=getWritableDatabase();sql.beginTransaction();
        try{ContentValues v=new ContentValues();v.put("name",AlbumOps.name(this,name,parentId,0));if(parentId==null)v.putNull("parent_id");else v.put("parent_id",parentId);v.put("is_smart",smart?1:0);if(ruleJson!=null)v.put("rule_json",ruleJson);v.put("created_at",System.currentTimeMillis());long id=sql.insertOrThrow("albums",null,v);sql.setTransactionSuccessful();return id;}finally{sql.endTransaction();}
    }

    public boolean renameAlbum(long id,String name) {
        SQLiteDatabase sql=getWritableDatabase();sql.beginTransaction();
        try{ContentValues v=new ContentValues();v.put("name",AlbumOps.name(this,name,AlbumOps.require(this,id).parentId,id));boolean changed=sql.update("albums",v,"id=?",new String[]{""+id})>0;sql.setTransactionSuccessful();return changed;}finally{sql.endTransaction();}
    }

    public void updateSmartAlbum(long id,String name,String ruleJson) {
        SQLiteDatabase sql=getWritableDatabase();sql.beginTransaction();
        try{ContentValues v=new ContentValues();v.put("name",AlbumOps.name(this,name,AlbumOps.require(this,id).parentId,id));v.put("rule_json",ruleJson);v.put("is_smart",1);sql.update("albums",v,"id=?",new String[]{""+id});sql.setTransactionSuccessful();}finally{sql.endTransaction();}
    }

    public void deleteAlbum(long id) {AlbumOps.delete(this,id);}

    public void addToAlbum(long albumId,List<Long> mediaIds) {
        SQLiteDatabase sql=getWritableDatabase();
        sql.beginTransaction();
        try {
            if(AlbumOps.require(this,albumId).smart)throw new IllegalArgumentException("智能相册按条件自动收集，不能手动添加图片");
            List<Long> ids=new ArrayList<>(new java.util.LinkedHashSet<>(mediaIds));
            long position;
            try(Cursor c=sql.rawQuery("SELECT COALESCE(MAX(position),0) FROM album_items WHERE album_id=?",new String[]{Long.toString(albumId)})){
                c.moveToFirst();
                position=c.getLong(0);
            }
            for(int start=0;start<ids.size();start+=200){
                List<Long> batch=ids.subList(start,Math.min(start+200,ids.size()));
                String[] mediaArgs=new String[batch.size()];
                for(int i=0;i<batch.size();i++)mediaArgs[i]=String.valueOf(batch.get(i));
                try(Cursor c=sql.rawQuery("SELECT COUNT(*) FROM media WHERE id IN("+BulkMetadataEdit.marks(batch.size())+")",mediaArgs)){
                    c.moveToFirst();
                    if(c.getInt(0)!=batch.size())throw new IllegalArgumentException("部分图片已删除，请刷新后重试");
                }
                String values=String.join(",",java.util.Collections.nCopies(batch.size(),"(?,?,?,?)"));
                Object[] args=new Object[batch.size()*4];
                long addedAt=System.currentTimeMillis();
                for(int i=0;i<batch.size();i++){
                    args[4*i]=albumId;
                    args[4*i+1]=batch.get(i);
                    args[4*i+2]=++position;
                    args[4*i+3]=addedAt;
                }
                sql.execSQL("INSERT OR IGNORE INTO album_items(album_id,media_id,position,added_at) VALUES "+values,args);
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    public void removeFromAlbum(long albumId,List<Long> mediaIds) {
        SQLiteDatabase sql=getWritableDatabase();
        sql.beginTransaction();
        try{
            for(int start=0;start<mediaIds.size();start+=400){
                List<Long> batch=mediaIds.subList(start,Math.min(start+400,mediaIds.size()));
                String[] args=new String[batch.size()+1];
                args[0]=Long.toString(albumId);
                for(int i=0;i<batch.size();i++)args[i+1]=String.valueOf(batch.get(i));
                sql.delete("album_items","album_id=? AND media_id IN("+BulkMetadataEdit.marks(batch.size())+")",args);
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    String firstCover(LibraryQuery query){return CategoryCovers.first(context,this,query);}

    android.content.SharedPreferences displayPreferences(){return context.getSharedPreferences("display",0);}

    public String getAlbumCoverUri(long albumId) {
        Models.Album album=AlbumRepository.getAlbum(this,albumId);
        return album==null?null:album.coverUri;
    }

    String getAlbumCoverUri(Models.Album album) {
        return album==null?null:getAlbumCoverUri(album.id);
    }

    private int countSmart(SmartRule rule) {
        return countSmartSql(AlbumRules.sql(this,rule));
    }
    private int countSmartSql(SmartRule.Sql sql){
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM media m WHERE " + visibleSmartWhere(sql),
                sql.args.toArray(new String[0]));
        int n = c.moveToFirst() ? c.getInt(0) : 0;
        c.close();
        return n;
    }

    private static String visibleSmartWhere(SmartRule.Sql sql) {
        return "(" + sql.where + ")" + com.animeshelf.app.hidden.HiddenSql.visibilityClause("m","all")
                + com.animeshelf.app.hidden.HiddenSql.notPending("m");
    }

    public int countSmartPublic(SmartRule rule) {
        return countSmart(rule);
    }

    public List<Models.Album> getChildAlbums(long parentId) {
        return AlbumRepository.getChildAlbums(this, parentId);
    }

    // ------------------------------------------------------------
    // tags
    // ------------------------------------------------------------

    public List<Models.Tag> getTags() {
        String sql = "WITH counts AS (SELECT mt.tag_id,COUNT(*) AS count FROM media_tags mt"
                +" JOIN media m ON m.id=mt.media_id WHERE m.deleted=0 GROUP BY mt.tag_id)"
                +" SELECT t.*,COALESCE(counts.count,0) AS cnt FROM tags t LEFT JOIN counts ON counts.tag_id=t.id"
                +" ORDER BY t.parent_id,cnt DESC,t.name COLLATE NOCASE ASC";
        List<Models.Tag> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(sql, null)) {
            while (c.moveToNext()) {
                Models.Tag t = new Models.Tag();
                t.id = c.getLong(c.getColumnIndexOrThrow("id"));
                t.name = c.getString(c.getColumnIndexOrThrow("name"));
                int pi = c.getColumnIndexOrThrow("parent_id");
                t.parentId = c.isNull(pi) ? null : c.getLong(pi);
                t.count = c.getInt(c.getColumnIndexOrThrow("cnt"));
                t.color = TagColors.parse(c.getString(c.getColumnIndexOrThrow("color")));
                out.add(t);
            }
        }
        return out;
    }

    public Models.Tag getTag(long id) {
        try (Cursor c = getReadableDatabase().query("tags", null, "id=?",
                new String[]{String.valueOf(id)}, null, null, null)) {
            Models.Tag t = null;
            if (c.moveToFirst()) {
                t = new Models.Tag();
                t.id = c.getLong(c.getColumnIndexOrThrow("id"));
                t.name = c.getString(c.getColumnIndexOrThrow("name"));
                t.color = TagColors.parse(c.getString(c.getColumnIndexOrThrow("color")));
                int pi = c.getColumnIndexOrThrow("parent_id");
                t.parentId = c.isNull(pi) ? null : c.getLong(pi);
            }
            return t;
        }
    }

    public long createTag(String name) {
        return createTag(name,0);
    }

    long createTag(String name,int color) {
        if(name==null||name.trim().isEmpty())return -1;String clean=name.trim();
        try(Cursor alias=getReadableDatabase().rawQuery("SELECT tag_id FROM tag_aliases WHERE alias=?",new String[]{clean})){if(alias.moveToFirst())return alias.getLong(0);}
        long id=getWritableDatabase().insertWithOnConflict("tags",null,tagValues(clean,color),SQLiteDatabase.CONFLICT_IGNORE);
        if(id<0)try(Cursor q=getReadableDatabase().rawQuery("SELECT id FROM tags WHERE name=?",new String[]{clean})){if(q.moveToFirst())id=q.getLong(0);}
        else {TagSearchIndex.invalidate();TagCatalogCache.invalidate();}
        return id;
    }

    private static ContentValues tagValues(String name,int color){
        ContentValues values=new ContentValues();
        values.put("name",name);
        values.put("created_at",System.currentTimeMillis());
        values.put("color",TagColors.hex(color==0?TagColors.randomColor():color));
        return values;
    }

    /** Explicit adoption of disk metadata uses its literal names, not search aliases. */
    public long createMetadataTag(String name){
        String clean=name==null?"":name.trim();if(clean.isEmpty())throw new IllegalArgumentException("元数据标签名为空");
        SQLiteDatabase sql=getWritableDatabase();sql.beginTransaction();try{
            long id=createMetadataTagInTransaction(sql,clean,null,null);
            sql.setTransactionSuccessful();
            TagSearchIndex.invalidate();
            TagCatalogCache.invalidate();
            return id;
        }finally{sql.endTransaction();}
    }

    /** Resolves or creates a literal metadata tag inside an active transaction, reusing a session cache. */
    long createMetadataTagInTransaction(SQLiteDatabase sql,String name,Map<String,Long> cache,boolean[] created){
        String clean=name==null?"":name.trim();if(clean.isEmpty())throw new IllegalArgumentException("元数据标签名为空");
        Long cached=cache==null?null:cache.get(clean);
        if(cached!=null)return cached;
        long id=-1;
        try(Cursor q=sql.rawQuery("SELECT id FROM tags WHERE name=?",new String[]{clean})){if(q.moveToFirst())id=q.getLong(0);}
        if(id<0){
            id=sql.insertOrThrow("tags",null,tagValues(clean,0));
            if(created!=null&&created.length>0)created[0]=true;
        }
        if(sql.delete("tag_aliases","alias=? AND tag_id<>?",new String[]{clean,""+id})>0){
            if(created!=null&&created.length>0)created[0]=true;
        }
        if(cache!=null)cache.put(clean,id);
        return id;
    }
    public enum AliasStatus {
        ADDED,
        EMPTY,
        SAME_AS_CURRENT,
        ALREADY_EXISTS,
        CONFLICT_TAG,
        CONFLICT_ALIAS
    }

    public static final class AliasResult {
        public final AliasStatus status;
        public final String conflictName;

        public AliasResult(AliasStatus status, String conflictName) {
            this.status = status;
            this.conflictName = conflictName;
        }
    }

    public boolean renameTag(long id, String name) {
        return renameTag(id, name, true);
    }

    public boolean renameTag(long id, String name, boolean keepOldAsAlias) {
        String clean=name==null?"":name.trim();if(clean.isEmpty())return false;
        SQLiteDatabase sql=getWritableDatabase();sql.beginTransaction();try{
            String oldName;
            try(Cursor q=sql.rawQuery("SELECT name FROM tags WHERE id=?",new String[]{""+id})){
                if(!q.moveToFirst())return false;
                oldName=q.getString(0);
            }
            if(clean.equals(oldName)){
                sql.setTransactionSuccessful();
                return true;
            }
            try(Cursor existing=sql.rawQuery("SELECT 1 FROM tags WHERE name=? AND id<>?",new String[]{clean,""+id})){if(existing.moveToFirst())return false;}
            try(Cursor alias=sql.rawQuery("SELECT 1 FROM tag_aliases WHERE alias=? AND tag_id<>?",new String[]{clean,""+id})){if(alias.moveToFirst())return false;}
            sql.delete("tag_aliases","alias=? AND tag_id=?",new String[]{clean,""+id});
            ContentValues v=new ContentValues();v.put("name",clean);boolean ok=sql.update("tags",v,"id=?",new String[]{""+id})>0;
            if(ok){
                if(!keepOldAsAlias&&oldName!=null&&!oldName.isEmpty()){
                    sql.delete("tag_aliases","alias=? AND tag_id=?",new String[]{oldName,""+id});
                }
                sql.execSQL("UPDATE sidecar_jobs SET error=NULL WHERE media_id IN(SELECT media_id FROM media_tags WHERE tag_id=?) AND status='PENDING'",new Object[]{id});
            }
            sql.setTransactionSuccessful();
            if(ok){TagSearchIndex.invalidate();TagCatalogCache.invalidate();}
            return ok;
        }catch(Exception error){return false;}finally{sql.endTransaction();}
    }

    public List<String> getTagAliases(long tagId) {
        List<String> list = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT alias FROM tag_aliases WHERE tag_id=? ORDER BY alias COLLATE NOCASE ASC, alias ASC",
                new String[]{String.valueOf(tagId)})) {
            while (c.moveToNext()) list.add(c.getString(0));
        }
        return list;
    }

    public Map<Long, Integer> getTagAliasCounts() {
        Map<Long, Integer> counts = new java.util.HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT tag_id, COUNT(*) FROM tag_aliases GROUP BY tag_id", null)) {
            while (c.moveToNext()) counts.put(c.getLong(0), c.getInt(1));
        }
        return counts;
    }

    public AliasResult addTagAlias(long tagId, String alias) {
        String clean = alias == null ? "" : alias.trim();
        if (clean.isEmpty()) return new AliasResult(AliasStatus.EMPTY, null);
        SQLiteDatabase sql = getWritableDatabase();
        sql.beginTransaction();
        try {
            String currentName;
            try (Cursor c = sql.rawQuery("SELECT name FROM tags WHERE id=?", new String[]{String.valueOf(tagId)})) {
                if (!c.moveToFirst()) return new AliasResult(AliasStatus.EMPTY, null);
                currentName = c.getString(0);
            }
            if (clean.equals(currentName)) {
                return new AliasResult(AliasStatus.SAME_AS_CURRENT, currentName);
            }
            try (Cursor c = sql.rawQuery("SELECT id, name FROM tags WHERE name=? LIMIT 1", new String[]{clean})) {
                if (c.moveToFirst()) {
                    long owner = c.getLong(0);
                    if (owner == tagId) return new AliasResult(AliasStatus.SAME_AS_CURRENT, c.getString(1));
                    return new AliasResult(AliasStatus.CONFLICT_TAG, c.getString(1));
                }
            }
            try (Cursor c = sql.rawQuery(
                    "SELECT a.tag_id, t.name FROM tag_aliases a LEFT JOIN tags t ON t.id=a.tag_id WHERE a.alias=? LIMIT 1",
                    new String[]{clean})) {
                if (c.moveToFirst()) {
                    long owner = c.getLong(0);
                    if (owner == tagId) return new AliasResult(AliasStatus.ALREADY_EXISTS, currentName);
                    return new AliasResult(AliasStatus.CONFLICT_ALIAS, c.getString(1));
                }
            }
            ContentValues v = new ContentValues();
            v.put("alias", clean);
            v.put("tag_id", tagId);
            sql.insertOrThrow("tag_aliases", null, v);
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
        TagSearchIndex.invalidate();
        TagCatalogCache.invalidate();
        return new AliasResult(AliasStatus.ADDED, null);
    }

    public boolean deleteTagAlias(long tagId, String alias) {
        if (alias == null) return false;
        int removed = getWritableDatabase().delete("tag_aliases", "tag_id=? AND alias=?",
                new String[]{String.valueOf(tagId), alias});
        if (removed > 0) {
            TagSearchIndex.invalidate();
            TagCatalogCache.invalidate();
        }
        return removed > 0;
    }

    public void deleteTag(long id) {
        getWritableDatabase().delete("tags","id=?",new String[]{String.valueOf(id)});
        TagSearchIndex.invalidate();
        TagCatalogCache.invalidate();
    }

    public void addTagToMedia(long mediaId, long tagId, String source, double confidence) {
        ContentValues v = new ContentValues();
        v.put("media_id", mediaId);
        v.put("tag_id", tagId);
        v.put("source", source);
        v.put("confidence", confidence);
        v.put("confirmed", "MANUAL".equals(source) ? 1 : 1);
        int mode = "MANUAL".equals(source)
                ? SQLiteDatabase.CONFLICT_REPLACE
                : SQLiteDatabase.CONFLICT_IGNORE;
        getWritableDatabase().insertWithOnConflict("media_tags", null, v, mode);
    }

    public long addTagToMedia(long mediaId, String tagName, String source, double confidence) {
        long tagId = createTag(tagName);
        if (tagId > 0) addTagToMedia(mediaId, tagId, source, confidence);
        return tagId;
    }

    public void removeTagFromMedia(long mediaId, long tagId) {
        getWritableDatabase().delete("media_tags", "media_id=? AND tag_id=?",
                new String[]{String.valueOf(mediaId), String.valueOf(tagId)});
    }

    /** Single-transaction quick toggle: updates media_tags and tag_usage atomically in one WAL commit. */
    void toggleTagInTransaction(long mediaId, long tagId, boolean adding, long now) {
        SQLiteDatabase sql = getWritableDatabase();
        sql.beginTransactionNonExclusive();
        try {
            if (adding) {
                ContentValues v = new ContentValues();
                v.put("media_id", mediaId);
                v.put("tag_id", tagId);
                v.put("source", "MANUAL");
                v.put("confidence", 1.0);
                v.put("confirmed", 1);
                sql.insertWithOnConflict("media_tags", null, v, SQLiteDatabase.CONFLICT_REPLACE);
                TagGroups.recordUseUpsert(sql, tagId, now);
            } else {
                sql.delete("media_tags", "media_id=? AND tag_id=?",
                        new String[]{Long.toString(mediaId), Long.toString(tagId)});
            }
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
    }

    /** Covering-index lookup of tag IDs assigned to a single media item without joining tags. */
    Set<Long> getTagIdsForMedia(long mediaId) {
        Set<Long> ids = new HashSet<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT tag_id FROM media_tags WHERE media_id=?",
                new String[]{Long.toString(mediaId)})) {
            while (c.moveToNext()) ids.add(c.getLong(0));
        }
        return ids;
    }

    public List<Models.Tag> getTagsForMedia(long mediaId) {
        String sql = "SELECT t.*, 0 AS cnt FROM tags t JOIN media_tags mt ON mt.tag_id=t.id " +
                "WHERE mt.media_id=? ORDER BY t.name COLLATE NOCASE ASC";
        List<Models.Tag> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(sql, new String[]{String.valueOf(mediaId)})) {
            while (c.moveToNext()) {
                Models.Tag t = new Models.Tag();
                t.id = c.getLong(c.getColumnIndexOrThrow("id"));
                t.name = c.getString(c.getColumnIndexOrThrow("name"));
                t.color = TagColors.parse(c.getString(c.getColumnIndexOrThrow("color")));
                out.add(t);
            }
        }
        return out;
    }

    // ------------------------------------------------------------
    // retired auxiliary APIs removed
    // ------------------------------------------------------------

    // ------------------------------------------------------------
    // stats
    // ------------------------------------------------------------

    public Models.Stats getStats() {
        Models.Stats s = new Models.Stats();
        SQLiteDatabase db = getReadableDatabase();
        s.photos = count(db, "SELECT COUNT(*) FROM media WHERE deleted=0 AND is_video=0");
        s.videos = count(db, "SELECT COUNT(*) FROM media WHERE deleted=0 AND is_video=1");
        s.albums = count(db, "SELECT COUNT(*) FROM albums");
        s.tags = count(db, "SELECT COUNT(*) FROM tags");
        s.favorites = count(db, "SELECT COUNT(*) FROM media WHERE deleted=0 AND favorite=1");
        return s;
    }

    private int count(SQLiteDatabase db, String sql) {
        Cursor c = db.rawQuery(sql, null);
        int n = c.moveToFirst() ? c.getInt(0) : 0;
        c.close();
        return n;
    }

    // ------------------------------------------------------------
    // mapping
    // ------------------------------------------------------------

    private List<Models.MediaItem> queryMedia(String where, String[] args, String order, int limit) {
        String sql = "SELECT m.* FROM media m WHERE " + where + " ORDER BY " + order + " LIMIT ?";
        String[] full;
        if (args == null || args.length == 0) {
            full = new String[]{String.valueOf(limit)};
        } else {
            full = new String[args.length + 1];
            System.arraycopy(args, 0, full, 0, args.length);
            full[args.length] = String.valueOf(limit);
        }
        return rawMedia(sql, full);
    }

    public List<Models.MediaItem> rawMedia(String sql, String[] args) {
        return rawMedia(sql,args,true);
    }

    public List<Models.MediaItem> rawMedia(String sql,String[] args,boolean withThumbnailStates){
        List<Models.MediaItem> out = mediaRows(sql, args, false);
        if (withThumbnailStates) thumbnailStates(out);
        return out;
    }

    /** A bounded window of ordinary media rows. Skip unrelated EXIF and scan fields in the sorter. */
    List<Models.MediaItem> windowMedia(String from, String whereAndOrder, String[] args) {
        String sql = "SELECT m.id,m.uri,m.hash,m.volume,m.document_parent,m.duration,m.cover_frame_ms,m.date_taken,m.offline,"
                + "m.stack_id,m.hidden,m.metadata_done,m.path,m.name,m.relative_path,m.mime,m.size,m.date_added,"
                + "m.date_modified,m.date_collected,m.width,m.height,m.is_video,m.favorite,m.rating,m.analyzed,m.gps_present,"
                + thumbnailColumns() + " FROM " + from + STATE_JOIN + whereAndOrder;
        return mediaRows(sql, args, true);
    }

    private List<Models.MediaItem> mediaRows(String sql, String[] args, boolean projectedStates) {
        List<Models.MediaItem> out = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery(sql, args)) {
            if (!rows.moveToFirst()) return out;
            MediaReader reader = new MediaReader(rows);
            int states = rows.getColumnCount() - 3;
            do {
                Models.MediaItem item = reader.read();
                if (projectedStates) readThumbnailState(rows, states, item);
                out.add(item);
            } while (rows.moveToNext());
        }
        return out;
    }

    /** Resolve the projection once per cursor, including the optional search and stack columns. */
    static final class MediaReader {
        private final Cursor c;
        private final int id, uri, hash, volume, documentParent, duration, coverFrame, dateTaken, offline;
        private final int stack, primary, visibleCount, hidden, metadataRead, path, name, relativePath, mime;
        private final int size, dateAdded, dateModified, dateCollected, trashedAt, width, height, video, favorite, rating, analyzed, gps;
        private final int leader, similarFlags, similarExisting, repDate, repSize, repRating, repName, repPath;

        MediaReader(Cursor c) {
            this.c = c;
            id = c.getColumnIndexOrThrow("id");
            uri = c.getColumnIndexOrThrow("uri");
            int duplicateHash = c.getColumnIndex("duplicate_hash");
            hash = duplicateHash >= 0 ? duplicateHash : c.getColumnIndex("hash");
            volume = c.getColumnIndexOrThrow("volume");
            documentParent = c.getColumnIndexOrThrow("document_parent");
            duration = c.getColumnIndexOrThrow("duration");
            coverFrame = c.getColumnIndex("cover_frame_ms");
            dateTaken = c.getColumnIndexOrThrow("date_taken");
            offline = c.getColumnIndexOrThrow("offline");
            stack = c.getColumnIndex("stack_id");
            primary = c.getColumnIndex("stack_primary");
            visibleCount = c.getColumnIndex("stack_visible_count");
            hidden = c.getColumnIndex("hidden");
            metadataRead = c.getColumnIndexOrThrow("metadata_done");
            path = c.getColumnIndexOrThrow("path");
            name = c.getColumnIndexOrThrow("name");
            relativePath = c.getColumnIndexOrThrow("relative_path");
            mime = c.getColumnIndexOrThrow("mime");
            size = c.getColumnIndexOrThrow("size");
            dateAdded = c.getColumnIndexOrThrow("date_added");
            dateModified = c.getColumnIndexOrThrow("date_modified");
            dateCollected = c.getColumnIndexOrThrow("date_collected");
            trashedAt = c.getColumnIndex("trashed_at");
            width = c.getColumnIndexOrThrow("width");
            height = c.getColumnIndexOrThrow("height");
            video = c.getColumnIndexOrThrow("is_video");
            favorite = c.getColumnIndexOrThrow("favorite");
            rating = c.getColumnIndexOrThrow("rating");
            analyzed = c.getColumnIndexOrThrow("analyzed");
            gps = c.getColumnIndex("gps_present");
            leader = c.getColumnIndex("similar_leader");
            similarFlags = c.getColumnIndex("similar_flags");
            similarExisting = leader < 0 ? -1 : c.getColumnIndex("similar_existing");
            repDate = leader < 0 ? -1 : c.getColumnIndexOrThrow("rep_date");
            repSize = leader < 0 ? -1 : c.getColumnIndexOrThrow("rep_size");
            repRating = leader < 0 ? -1 : c.getColumnIndexOrThrow("rep_rating");
            repName = leader < 0 ? -1 : c.getColumnIndexOrThrow("rep_name");
            repPath = leader < 0 ? -1 : c.getColumnIndexOrThrow("rep_path");
        }

        Models.MediaItem read() {
            Models.MediaItem m = new Models.MediaItem();
            m.id = c.getLong(id);
            m.uri = c.getString(uri);
            if (hash >= 0) m.hash = c.getString(hash);
            if (leader >= 0) {
                m.similarLeader = c.getLong(leader);
                if (similarFlags >= 0) m.similarFlags = c.getInt(similarFlags);
                if (similarExisting >= 0) m.similarExisting = c.getInt(similarExisting);
                m.similarDate = c.getLong(repDate);
                m.similarSize = c.getLong(repSize);
                m.similarRating = c.getInt(repRating);
                m.similarName = c.getString(repName);
                m.similarPath = c.getString(repPath);
            }
            m.volume = c.getString(volume);
            m.documentParent = c.getString(documentParent);
            m.duration = c.getLong(duration);
            m.coverFrameMs = coverFrame<0?0:Math.max(0L,c.getLong(coverFrame));
            m.dateTaken = LibrarySchema.validTime(c.getLong(dateTaken));
            m.offline = c.getInt(offline) != 0;
            if (stack >= 0) m.stackId = c.getLong(stack);
            m.stackPrimary = primary >= 0 && c.getInt(primary) != 0;
            if (visibleCount >= 0) m.stackVisibleCount = Math.max(1, c.getInt(visibleCount));
            m.hidden = hidden >= 0 && c.getInt(hidden) != 0;
            String filePath = c.getString(path);
            m.path = filePath == null ? "" : filePath;
            m.name = c.getString(name);
            m.relativePath = c.getString(relativePath);
            m.mime = c.getString(mime);
            m.size = c.getLong(size);
            m.dateAdded = c.getLong(dateAdded);
            m.dateModified = c.getLong(dateModified);
            m.dateCollected = c.getLong(dateCollected);
            if(trashedAt>=0)m.trashedAt=c.getLong(trashedAt);
            m.width = c.getInt(width);
            m.height = c.getInt(height);
            m.video = c.getInt(video) == 1;
            m.metadataRead = VideoDimensions.complete(m.video, c.getInt(metadataRead));
            m.favorite = c.getInt(favorite) == 1;
            m.rating = c.getInt(rating);
            m.analyzed = c.getInt(analyzed) == 1;
            if (gps >= 0 && !c.isNull(gps)) m.gpsPresent = c.getInt(gps);
            return m;
        }
    }

    Models.Album readAlbum(Cursor c) {
        Models.Album a = new Models.Album();
        a.id = c.getLong(c.getColumnIndexOrThrow("id"));
        a.name = c.getString(c.getColumnIndexOrThrow("name"));
        int pi = c.getColumnIndexOrThrow("parent_id");
        a.parentId = c.isNull(pi) ? null : c.getLong(pi);
        a.coverMediaId = c.getLong(c.getColumnIndexOrThrow("cover_media_id"));
        a.smart = c.getInt(c.getColumnIndexOrThrow("is_smart")) == 1;
        a.ruleJson = c.getString(c.getColumnIndexOrThrow("rule_json"));
        a.createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"));
        int modified=c.getColumnIndex("modified");if(modified>=0)a.modified=c.getLong(modified);
        a.sortOrder = c.getLong(c.getColumnIndexOrThrow("sort_order"));
        a.count = c.getInt(c.getColumnIndexOrThrow("cnt"));
        a.childCount = c.getInt(c.getColumnIndexOrThrow("child_cnt"));
        return a;
    }
}
