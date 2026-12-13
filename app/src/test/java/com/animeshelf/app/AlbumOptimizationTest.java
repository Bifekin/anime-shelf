package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Correctness tests for v21 schema migration, tag_count triggers, album_stats_cache invalidation,
 * AlbumRules LRU compilation cache, and combined smart-album stats+cover equivalence.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class AlbumOptimizationTest {
    private Context ctx;
    private AppDatabase db;

    @Before
    public void setUp() throws Exception {
        ctx = RuntimeEnvironment.getApplication();
        resetSingleton();
        ctx.deleteDatabase("anime_shelf.db");
        ctx.getSharedPreferences("display", 0).edit().clear().commit();
    }

    @After
    public void tearDown() throws Exception {
        if (db != null) {
            db.close();
            db = null;
        }
        resetSingleton();
    }

    private void resetSingleton() throws Exception {
        java.lang.reflect.Field singleton = AppDatabase.class.getDeclaredField("INSTANCE");
        singleton.setAccessible(true);
        AppDatabase prev = (AppDatabase) singleton.get(null);
        if (prev != null) prev.close();
        singleton.set(null, null);
        AlbumRules.invalidateCache();
        TagCatalogCache.invalidate();
    }

    @Test
    public void upgradeFromV20ToV21BackfillsTagCountExtensionsAndCreatesStatsCache() {
        File dbFile = ctx.getDatabasePath("anime_shelf.db");
        if (dbFile.getParentFile() != null) {
            assertTrue(dbFile.getParentFile().exists() || dbFile.getParentFile().mkdirs());
        }
        try (SQLiteDatabase legacy = SQLiteDatabase.openOrCreateDatabase(dbFile, null)) {
            legacy.execSQL("CREATE TABLE media(id INTEGER PRIMARY KEY AUTOINCREMENT,uri TEXT UNIQUE NOT NULL,path TEXT,relative_path TEXT,volume TEXT,folder_key TEXT,name TEXT NOT NULL,mime TEXT,size INTEGER DEFAULT 0,width INTEGER DEFAULT 0,height INTEGER DEFAULT 0,duration INTEGER DEFAULT 0,is_video INTEGER DEFAULT 0,date_added INTEGER DEFAULT 0,date_modified INTEGER DEFAULT 0,date_taken INTEGER DEFAULT 0,effective_time INTEGER DEFAULT 0,rating INTEGER DEFAULT 0,favorite INTEGER DEFAULT 0,note TEXT DEFAULT '',sidecar_key TEXT,sidecar_state TEXT DEFAULT 'CLEAN',deleted INTEGER DEFAULT 0,trashed_at INTEGER DEFAULT 0,original_path TEXT,offline INTEGER DEFAULT 0,excluded INTEGER DEFAULT 0,hash TEXT,sha256 TEXT,dhash INTEGER,file_sig TEXT,sort_name TEXT,extension TEXT DEFAULT '',aspect_ratio REAL DEFAULT 0,camera_make TEXT DEFAULT '',camera_model TEXT DEFAULT '',lens_model TEXT DEFAULT '',color_space TEXT DEFAULT '',exposure_time REAL DEFAULT 0,f_number REAL DEFAULT 0,iso INTEGER DEFAULT 0,focal_length REAL DEFAULT 0,gps_lat REAL,gps_lon REAL,pending_sync INTEGER DEFAULT 0,sync_error TEXT,media_store_id INTEGER DEFAULT 0,media_version INTEGER DEFAULT 0)");
            legacy.execSQL("CREATE TABLE tags(id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT UNIQUE NOT NULL,color TEXT DEFAULT '#5EAFE8',parent_id INTEGER,cover_media_id INTEGER DEFAULT 0,created_at INTEGER DEFAULT 0)");
            legacy.execSQL("CREATE TABLE tag_aliases(alias TEXT PRIMARY KEY,tag_id INTEGER NOT NULL)");
            legacy.execSQL("CREATE TABLE media_tags(media_id INTEGER NOT NULL,tag_id INTEGER NOT NULL,source TEXT DEFAULT 'MANUAL',confidence REAL DEFAULT 1,confirmed INTEGER DEFAULT 1,PRIMARY KEY(media_id,tag_id))");
            legacy.execSQL("CREATE TABLE albums(id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT NOT NULL,parent_id INTEGER,is_smart INTEGER DEFAULT 0,rule_json TEXT,sort_order INTEGER DEFAULT 0,cover_media_id INTEGER DEFAULT 0,created_at INTEGER DEFAULT 0)");
            legacy.execSQL("CREATE TABLE album_items(album_id INTEGER NOT NULL,media_id INTEGER NOT NULL,position INTEGER DEFAULT 0,PRIMARY KEY(album_id,media_id))");
            legacy.execSQL("CREATE TABLE library_settings(key TEXT PRIMARY KEY,value TEXT)");

            legacy.execSQL("INSERT INTO media(id,uri,name,extension,folder_key,relative_path,volume,date_modified,effective_time) VALUES(1,'content://v20/1','a.PNG','PNG','Pictures/A','Pictures/A/','primary',1000,1000)");
            legacy.execSQL("INSERT INTO media(id,uri,name,extension,folder_key,relative_path,volume,date_modified,effective_time) VALUES(2,'content://v20/2','b.JPG','JPG','Pictures/A','Pictures/A/','primary',2000,2000)");
            legacy.execSQL("INSERT INTO tags(id,name) VALUES(10,'初音'),(11,'白毛')");
            legacy.execSQL("INSERT INTO media_tags(media_id,tag_id) VALUES(1,10),(1,11)");
            legacy.setVersion(20);
        }

        db = AppDatabase.get(ctx);
        SQLiteDatabase sql = db.getWritableDatabase();
        assertEquals(AppDatabase.DB_VERSION, sql.getVersion());

        try (Cursor fk = sql.rawQuery("PRAGMA foreign_key_check", null)) {
            assertFalse("Foreign key check must be clean after v20->v21 migration", fk.moveToFirst());
        }
        try (Cursor c = sql.rawQuery("SELECT id,tag_count,extension FROM media ORDER BY id", null)) {
            assertTrue(c.moveToFirst());
            assertEquals(1L, c.getLong(0));
            assertEquals(2, c.getInt(1));
            assertEquals("png", c.getString(2));
            assertTrue(c.moveToNext());
            assertEquals(2L, c.getLong(0));
            assertEquals(0, c.getInt(1));
            assertEquals("jpg", c.getString(2));
        }

        // Verify triggers maintain tag_count on subsequent insert/delete
        db.addTagToMedia(2L, 10L, "MANUAL", 1.0);
        assertEquals(1L, queryLong(sql, "SELECT tag_count FROM media WHERE id=2"));
        db.removeTagFromMedia(1L, 10L);
        assertEquals(1L, queryLong(sql, "SELECT tag_count FROM media WHERE id=1"));
        db.removeTagFromMedia(1L, 11L);
        assertEquals(0L, queryLong(sql, "SELECT tag_count FROM media WHERE id=1"));

        // This upgraded table has a primary key but no media foreign key. An orphan
        // cannot count towards a group or displace its valid latest cover.
        sql.execSQL("INSERT INTO tag_groups(id,name) VALUES(1,'Legacy')");
        sql.execSQL("INSERT INTO tag_group_items(group_id,tag_id) VALUES(1,10)");
        sql.execSQL("INSERT INTO media_tags(media_id,tag_id) VALUES(999,10)");
        assertEquals(0L,queryLong(sql,"SELECT "+TagCatalog.ALL_VISIBLE));
        try(Cursor c=sql.rawQuery(TagCatalog.groupStatsSql(false),new String[]{"1"})){
            assertTrue(c.moveToFirst());
            assertEquals(1,c.getInt(1));
            assertEquals(2L,c.getLong(2)); // media 1 was detached above
        }

        // Verify album_stats_cache and revisions exist
        assertTrue(LibrarySchema.readLibraryRevision(sql) >= 1L);
        assertTrue(LibrarySchema.readAlbumDefRevision(sql) >= 1L);
        try (Cursor c = sql.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name='album_stats_cache'", null)) {
            assertTrue(c.moveToFirst());
        }
    }

    @Test
    public void smartAlbumCacheInvalidatesOnMutationsRuleEditsAndDayRollover() throws Exception {
        db = AppDatabase.get(ctx);
        long now = System.currentTimeMillis();
        long m1 = insertMedia("content://opt/1", "a.png", "Pictures/A", now - 1000L, 5);
        long m2 = insertMedia("content://opt/2", "b.jpg", "Pictures/B", now - 2000L, 2);
        long tagId = db.createTag("角色");
        db.addTagToMedia(m1, tagId, "MANUAL", 1.0);

        SmartRule ratedRule = new SmartRule();
        ratedRule.conditions.add(new SmartRule.Condition("rating", "gte", "4"));
        long ratedAlbum = db.createAlbum("高评分", null, true, ratedRule.toJson());

        SmartRule recentRule = new SmartRule();
        recentRule.conditions.add(new SmartRule.Condition("dateModified", "lastDays", "7"));
        long recentAlbum = db.createAlbum("最近7天", null, true, recentRule.toJson());

        SmartRule tagRule = new SmartRule();
        tagRule.conditions.add(new SmartRule.Condition("tag", "anyTags", SmartTagRules.value(Collections.singletonList(tagId))));
        long tagAlbum = db.createAlbum("按标签", null, true, tagRule.toJson());

        // Cold definitions are stale until computed
        List<Models.Album> coldDefs = db.getAlbumDefinitions(true);
        assertEquals(3, coldDefs.size());
        for (Models.Album a : coldDefs) assertTrue(a.statsStale);

        // Warm via getAlbums()
        List<Models.Album> warmed = db.getAlbums();
        assertEquals(1, findAlbum(warmed, ratedAlbum).count);
        assertEquals(2, findAlbum(warmed, recentAlbum).count);
        assertEquals(1, findAlbum(warmed, tagAlbum).count);

        // Subsequent definition read is fresh from album_stats_cache
        List<Models.Album> freshDefs = db.getAlbumDefinitions(true);
        for (Models.Album a : freshDefs) assertFalse("Cached smart album should be fresh", a.statsStale);

        // 1. Rating mutation bumps library_rev and invalidates cache
        long revBefore = LibrarySchema.readLibraryRevision(db.getReadableDatabase());
        db.setRating(m2, 5);
        assertTrue(LibrarySchema.readLibraryRevision(db.getReadableDatabase()) > revBefore);
        assertTrue(findAlbum(db.getAlbumDefinitions(true), ratedAlbum).statsStale);
        assertEquals(2, db.getAlbum(ratedAlbum).count);
        assertFalse(findAlbum(db.getAlbumDefinitions(true), ratedAlbum).statsStale);

        // 2. Bulk tag edit bumps library_rev and updates tag smart album
        BulkMetadataEdit.tags(db, Collections.singletonList(m2), Collections.singletonList(tagId), Collections.emptyList(), null);
        assertTrue(findAlbum(db.getAlbumDefinitions(true), tagAlbum).statsStale);
        assertEquals(2, db.getAlbum(tagAlbum).count);

        // 3. Rule edit bumps album_def_rev and recalculates
        long defRevBefore = LibrarySchema.readAlbumDefRevision(db.getReadableDatabase());
        SmartRule tighter = new SmartRule();
        tighter.conditions.add(new SmartRule.Condition("extension", "eq", "png"));
        db.updateSmartAlbum(ratedAlbum, "高评分", tighter.toJson());
        assertTrue(LibrarySchema.readAlbumDefRevision(db.getReadableDatabase()) > defRevBefore);
        assertEquals(1, db.getAlbum(ratedAlbum).count);

        // Re-warm all albums
        db.getAlbums();
        for (Models.Album a : db.getAlbumDefinitions(true)) assertFalse(a.statsStale);

        // 4. Cross-day rollover invalidates ONLY time-sensitive (lastDays) smart albums
        db.getWritableDatabase().execSQL("UPDATE album_stats_cache SET computed_day = computed_day - 1");
        List<Models.Album> afterRollover = db.getAlbumDefinitions(true);
        assertTrue("Time-sensitive album must become stale across day boundary",
                findAlbum(afterRollover, recentAlbum).statsStale);
        assertFalse("Static smart album must stay fresh across day boundary",
                findAlbum(afterRollover, ratedAlbum).statsStale);
        assertFalse("Tag smart album must stay fresh across day boundary",
                findAlbum(afterRollover, tagAlbum).statsStale);
    }

    @Test
    public void combinedSmartAlbumStatsCoverMatchesGetAlbumCoverUriAcrossSortModes() {
        db = AppDatabase.get(ctx);
        long m1 = insertMedia("content://cov/1", "z_oldest.png", "Pictures/C", 1000L, 5);
        insertMedia("content://cov/2", "a_middle.png", "Pictures/C", 2000L, 3);
        long m3 = insertMedia("content://cov/3", "m_newest.png", "Pictures/C", 3000L, 4);

        SmartRule rule = new SmartRule();
        rule.conditions.add(new SmartRule.Condition("nestedFolder", "in",
                SmartValues.folders(Collections.singletonList("primary|Pictures/C"), true)));
        long smartId = db.createAlbum("封面测试", null, true, rule.toJson());

        // 1. Default modified DESC (combined single-query path)
        ctx.getSharedPreferences("display", 0).edit()
                .putString("sort", "modified")
                .putBoolean("sortAscending", false)
                .commit();
        Models.Album album = db.getAlbum(smartId);
        AlbumRepository.RefreshResult resDefault = AlbumRepository.refreshSmartAlbum(db, album, null);
        assertEquals(3, resDefault.count);
        assertEquals(3000L, resDefault.modified);
        assertEquals("content://cov/3", resDefault.coverUri);
        assertEquals(db.getAlbumCoverUri(album), resDefault.coverUri);

        // 2. Non-default sort: name ASC -> sticky default cover stays stable across sort changes
        ctx.getSharedPreferences("display", 0).edit()
                .putString("sort", "name")
                .putBoolean("sortAscending", true)
                .commit();
        AlbumRepository.RefreshResult resNameAsc = AlbumRepository.refreshSmartAlbum(db, album, null);
        assertEquals(3, resNameAsc.count);
        assertEquals("content://cov/3", resNameAsc.coverUri);
        assertEquals(db.getAlbumCoverUri(album), resNameAsc.coverUri);

        // 3. Non-default sort: rating DESC -> sticky default cover still stays stable
        ctx.getSharedPreferences("display", 0).edit()
                .putString("sort", "rating")
                .putBoolean("sortAscending", false)
                .commit();
        AlbumRepository.RefreshResult resRating = AlbumRepository.refreshSmartAlbum(db, album, null);
        assertEquals("content://cov/3", resRating.coverUri);
        assertEquals(db.getAlbumCoverUri(album), resRating.coverUri);

        // 4. Deleting sticky media m3 automatically falls back to surviving MAX(id) (cov/2)
        db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?", new Object[]{m3});
        AlbumRepository.RefreshResult resAfterDelete = AlbumRepository.refreshSmartAlbum(db, album, null);
        assertEquals(2, resAfterDelete.count);
        assertEquals("content://cov/2", resAfterDelete.coverUri);
        assertEquals(db.getAlbumCoverUri(album), resAfterDelete.coverUri);
        db.getWritableDatabase().execSQL("UPDATE media SET deleted=0 WHERE id=?", new Object[]{m3});

        // 5. Pinned cover overrides sticky cover and survives sort order change
        CategoryCovers.album(db, smartId, m1);
        ctx.getSharedPreferences("display", 0).edit()
                .putString("sort", "modified")
                .putBoolean("sortAscending", false)
                .commit();
        Models.Album pinned = db.getAlbum(smartId);
        assertEquals("content://cov/1", pinned.coverUri);
        assertEquals(db.getAlbumCoverUri(pinned), pinned.coverUri);

        // 6. Resetting manual cover clears sticky cache and falls back to MAX(id) (cov/3)
        CategoryCovers.album(db, smartId, 0L);
        Models.Album reset = db.getAlbum(smartId);
        assertEquals("content://cov/3", db.getAlbumCoverUri(reset));
        assertEquals(m3, db.getMedia(m3).id);
    }

    @Test
    public void albumRuleLruCacheHandlesTimeSensitiveAndCyclicRules() {
        db = AppDatabase.get(ctx);
        SmartRule r1 = new SmartRule();
        r1.conditions.add(new SmartRule.Condition("rating", "gte", "4"));
        long a1 = db.createAlbum("A1", null, true, r1.toJson());

        SmartRule r2 = new SmartRule();
        r2.conditions.add(new SmartRule.Condition("dateModified", "lastDays", "3"));
        long a2 = db.createAlbum("A2", null, true, r2.toJson());

        AlbumRules.CompiledRule c1First = AlbumRules.compile(db, a1, null);
        AlbumRules.CompiledRule c1Second = AlbumRules.compile(db, a1, null);
        assertTrue(c1First.valid);
        assertFalse(c1First.timeSensitive);
        assertSame("Static compiled SQL should be reused from LRU cache", c1First.sql, c1Second.sql);

        AlbumRules.CompiledRule c2First = AlbumRules.compile(db, a2, null);
        AlbumRules.CompiledRule c2Second = AlbumRules.compile(db, a2, null);
        assertTrue(c2First.valid);
        assertTrue(c2First.timeSensitive);
        assertNotSame("Time-sensitive rules must rebuild SQL timestamps on each call", c2First.sql, c2Second.sql);

        // Cyclic reference fails closed cleanly
        SmartRule selfRef = new SmartRule();
        selfRef.conditions.add(new SmartRule.Condition("albumRef", "eq", Long.toString(a1)));
        db.updateSmartAlbum(a1, "A1", selfRef.toJson());
        AlbumRules.CompiledRule cyclic = AlbumRules.compile(db, a1, null);
        assertFalse(cyclic.valid);
        assertEquals("0=1", cyclic.sql.where);
    }

    @Test
    public void ordinaryCatalogCachesAllBatchesAndOnlyRepairsIncompatibleEntries() {
        db = AppDatabase.get(ctx);
        SQLiteDatabase sql = db.getWritableDatabase();
        long first = insertMedia("content://batch/a", "a.jpg", "Pictures/A", 3000, 0);
        long second = insertMedia("content://batch/b", "b.jpg", "Pictures/A", 1000, 0);
        sql.execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<403)"
                + " INSERT INTO albums(id,name,parent_id) SELECT n,'组'||n,CASE WHEN n>1 THEN 1 END FROM seq");
        sql.execSQL("INSERT INTO album_items(album_id,media_id) SELECT a.id,m.id FROM albums a"
                + " CROSS JOIN media m WHERE a.id<>1");
        CategoryCovers.album(db, 403L, first);
        List<Models.Album> cold = db.getAlbumDefinitions(false);
        assertEquals(403, cold.size());
        assertEquals(402, findAlbum(cold, 1).childCount);
        for (Models.Album album : cold) {
            assertEquals(album.id == 1 ? 0 : 2, album.count);
            assertEquals(album.id == 1 ? 0 : 3000, album.modified);
            if (album.id == 1) assertNull(album.coverUri);
            else assertEquals(album.id == 403 ? "content://batch/a" : "content://batch/b", album.coverUri);
        }
        AlbumRepository.flushPendingCacheWrites();
        assertEquals(403, queryLong(sql, "SELECT COUNT(*) FROM album_stats_cache"));

        // A missing row and a legacy row must not cause writes to the other 401 warm entries.
        sql.execSQL("UPDATE album_stats_cache SET updated_at=0");
        sql.execSQL("DELETE FROM album_stats_cache WHERE album_id=2");
        sql.execSQL("UPDATE album_stats_cache SET rule_hash='',media_count=0 WHERE album_id=3");
        List<Models.Album> children = db.getChildAlbumDefinitions(1);
        assertEquals(402, children.size());
        for (Models.Album child : children) assertEquals(2, child.count);
        AlbumRepository.flushPendingCacheWrites();
        assertEquals(401, queryLong(sql, "SELECT COUNT(*) FROM album_stats_cache WHERE updated_at=0"));
        db.removeFromAlbum(2, List.of(second));
        Models.Album changed = db.getAlbum(2);
        assertEquals(1, changed.count);
        assertEquals("content://batch/a", changed.coverUri);
        AlbumRepository.flushPendingCacheWrites();
    }

    @Test
    public void stackedMembersKeepCatalogCountsAndRespectHiddenAndPendingChanges() throws Exception {
        db = AppDatabase.get(ctx);
        SQLiteDatabase sql = db.getWritableDatabase();
        long a = insertMedia("content://stack/a", "a.jpg", "Pictures/A", 3000, 5);
        long b = insertMedia("content://stack/b", "b.jpg", "Pictures/A", 1000, 5);
        long ordinary = db.createAlbum("普通", null, false, null);
        db.addToAlbum(ordinary, List.of(a, b));
        SmartRule rule = new SmartRule();
        rule.conditions.add(new SmartRule.Condition("rating", "gte", "4"));
        long smart = db.createAlbum("高分", null, true, rule.toJson());
        db.getAlbums();
        AlbumRepository.flushPendingCacheWrites();

        new StackRepository(db).group(List.of(a, b), null);
        for (Models.Album album : db.getAlbumDefinitions(true)) {
            assertFalse(album.statsStale);
            assertEquals(2, album.count);
            assertEquals(3000L, album.modified);
            assertEquals("content://stack/b", album.coverUri);
        }
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=?", new Object[]{a});
        for (Models.Album album : db.getAlbums()) {
            assertEquals(1, album.count);
            assertEquals(1000L, album.modified);
        }
        AlbumRepository.flushPendingCacheWrites();
        com.animeshelf.app.hidden.HiddenRepository.toggleInAppVisibility();
        try {
            assertEquals(2, db.getAlbum(ordinary).count);
            assertEquals(2, db.getAlbum(smart).count);
        } finally {
            com.animeshelf.app.hidden.HiddenRepository.toggleInAppVisibility();
        }
        assertEquals(2, queryLong(sql, "SELECT COUNT(*) FROM album_stats_cache WHERE media_count=1"));
        sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,hidden_path,"
                + "hidden_sidecar_path,volume_key,hidden_at,state,image_key) VALUES(?,'u','p','d','n','h','s','v',0,0,'k')",
                new Object[]{b});
        for (Models.Album album : db.getAlbums()) {
            assertEquals(0, album.count);
            assertNull(album.coverUri);
        }
        AlbumRepository.flushPendingCacheWrites();
        sql.execSQL("DELETE FROM hidden_records WHERE media_id=?", new Object[]{b});
        for (Models.Album album : db.getAlbums()) {
            assertEquals(1, album.count);
            assertEquals("content://stack/b", album.coverUri);
        }
        AlbumRepository.flushPendingCacheWrites();
    }

    private long insertMedia(String uri, String name, String folder, long modified, int rating) {
        Models.MediaItem item = new Models.MediaItem();
        item.uri = uri;
        item.name = name;
        item.relativePath = folder + "/";
        item.volume = "primary";
        item.dateModified = modified;
        long id = db.upsertMedia(item);
        if (rating > 0) db.setRating(id, rating);
        return id;
    }

    private static Models.Album findAlbum(List<Models.Album> albums, long id) {
        for (Models.Album a : albums) {
            if (a.id == id) return a;
        }
        throw new AssertionError("Album not found: " + id);
    }

    private static long queryLong(SQLiteDatabase sql, String query) {
        try (Cursor c = sql.rawQuery(query, null)) {
            assertTrue(c.moveToFirst());
            return c.getLong(0);
        }
    }
}
