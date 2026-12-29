package com.animeshelf.app;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Looper;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.*;

/**
 * Correctness, migration, cache consistency, multi-volume isolation, pure-parent cover inheritance,
 * API 29/34 SQLite fallback, search ranking/debounce, and nested navigation tests for v6 folder optimization.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class FolderOptimizationTest {
    private Context ctx;
    private AppDatabase db;

    @Before
    public void setUp() throws Exception {
        ctx = RuntimeEnvironment.getApplication();
        resetDbSingleton();
        ctx.deleteDatabase("anime_shelf.db");
        FolderStatsCache.invalidate();
    }

    @After
    public void tearDown() throws Exception {
        if (db != null) db.close();
        resetDbSingleton();
        FolderStatsCache.invalidate();
    }

    private void resetDbSingleton() throws Exception {
        java.lang.reflect.Field singleton = AppDatabase.class.getDeclaredField("INSTANCE");
        singleton.setAccessible(true);
        AppDatabase prev = (AppDatabase) singleton.get(null);
        if (prev != null) prev.close();
        singleton.set(null, null);
    }

    private long seedMedia(String volume, String relativePath, String name, long modified) {
        Models.MediaItem m = new Models.MediaItem();
        m.volume = volume;
        m.relativePath = relativePath;
        m.name = name;
        m.uri = "content://folder-opt/" + volume + "/" + relativePath + name;
        m.dateModified = modified;
        m.dateTaken = modified;
        return db.upsertMedia(m);
    }

    private void markPending(long id,int state){
        db.getWritableDatabase().execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,"
                +"hidden_path,hidden_sidecar_path,volume_key,hidden_at,state,image_key)"
                +" SELECT id,uri,uri,'dir',name,'hidden','sidecar',volume,0,?,'key' FROM media WHERE id=?",
                new Object[]{state,id});
    }

    private Models.FolderNode unresolved(String path){
        var node=new Models.FolderNode();node.path=path;node.directCount=node.totalCount=1;
        return node;
    }

    @Test public void snapshotBatchesKeepNullCoversAndRollbackTheWholeRevisionOnTailFailure() {
        db = AppDatabase.get(ctx);
        SQLiteDatabase sql = db.getWritableDatabase();
        // A deferred write with six full batches and a short tail. Reusing bindings must not leak a URI.
        sql.execSQL("WITH RECURSIVE seq(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM seq WHERE i<605)"
                + " INSERT INTO media(uri,name,volume,folder_key,relative_path,date_modified,hidden)"
                + " SELECT 'content://batch/'||i,'test.jpg','primary',printf('Series/F%03d',i),"
                + " printf('Series/F%03d/',i),i,i=101 FROM seq");
        var first = FolderStatsCache.readTree(ctx, db, false, true);
        assertFalse(first.cacheHit);
        FolderStatsCache.flushPendingCacheWrites();
        var cached = FolderStatsCache.readTree(ctx, db, false, true);
        assertTrue(cached.cacheHit);
        assertEquals(605, cached.nodes.get("primary|Series").totalCount);
        assertNull(cached.nodes.get("primary|Series/F101").coverUri);
        assertEquals("content://batch/605", cached.nodes.get("primary|Series/F605").coverUri);

        sql.execSQL("UPDATE media SET date_modified=999 WHERE folder_key='Series/F001'");
        sql.execSQL("CREATE TRIGGER fail_tail BEFORE INSERT ON folder_stats_cache "
                + "WHEN NEW.folder_path='primary|Series/F605' BEGIN SELECT RAISE(ABORT,'tail'); END");
        var changed = FolderStatsCache.readTree(ctx, db, false, true);
        assertFalse(changed.cacheHit);
        assertEquals(999L, changed.nodes.get("primary|Series/F001").directModified);
        FolderStatsCache.flushPendingCacheWrites();
        try (Cursor c = sql.rawQuery("SELECT COUNT(*),MIN(direct_modified),MAX(library_rev) FROM folder_stats_cache", null)) {
            assertTrue(c.moveToFirst());
            assertEquals(605, c.getInt(0));
            assertEquals(1L, c.getLong(1));
            assertEquals(first.libraryRev, c.getLong(2));
        }
    }

    @Test public void persistedLargeTreeSpansWindowsAndChecksEachCoverRevision(){
        db=AppDatabase.get(ctx);
        SQLiteDatabase sql=db.getWritableDatabase();
        long rev=CatalogRevision.folders(sql);
        sql.execSQL("INSERT OR REPLACE INTO library_settings([key],value) VALUES(?,?)",
                new Object[]{FolderStatsCache.SETTING_REV,Long.toString(rev)});
        // Over 4 MiB. Alternate volumes and include a delimiter in the relative folder.
        sql.execSQL("WITH RECURSIVE seq(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM seq WHERE i<2100),"
                +" data AS (SELECT i,CASE WHEN i%2=0 THEN 'primary' ELSE 'card' END AS v FROM seq)"
                +" INSERT INTO folder_stats_cache(folder_path,volume,direct_count,direct_modified,"
                +"cover_media_id,cover_uri,library_rev,sort_key)"
                +" SELECT v||'|Art/A|'||i,v,1,10000+i,i,'content://cover/'||i||'/'||hex(zeroblob(1024)),"
                +" ?-CASE WHEN i%9=0 THEN 1 ELSE 0 END,'sticky_max_id' FROM data",new Object[]{rev});
        var tree=FolderStatsCache.readTree(ctx,db,false,true);
        assertTrue(tree.cacheHit);
        assertEquals(1050,tree.nodes.get("card|Art").totalCount);
        assertEquals(1050,tree.nodes.get("primary|Art").totalCount);
        for (int i=1;i<=2100;i++) {
            var node=tree.nodes.get((i%2==0?"primary":"card")+"|Art/A|"+i);
            assertNotNull(node);
            assertEquals(10000+i,node.directModified);
            if (i%9==0) assertNull(node.coverUri);
            else assertTrue(node.coverUri.startsWith("content://cover/"+i+"/"));
        }
    }

    @Test public void pendingAfterWarmManualCoverFallsBackAndRestores(){
        db=AppDatabase.get(ctx);
        String path="primary|A/Art/Leaf",visible="content://folder-opt/primary/A/Art/Leaf/visible.png";
        seedMedia("primary","A/Art/Leaf/","visible.png",100);
        long id=seedMedia("primary","A/Art/Leaf/","private.png",900);
        String original=db.getMedia(id).uri;
        CategoryCovers.folder(db,path,id);
        var warm=FolderStatsCache.readTree(ctx,db,false,true);
        assertEquals(original,warm.nodes.get(path).coverUri);
        FolderStatsCache.flushPendingCacheWrites();
        assertTrue(FolderStatsCache.readTree(ctx,db,false,true).cacheHit);
        for(int state:new int[]{0,2}){
            markPending(id,state);
            assertThrows(IllegalArgumentException.class,()->CategoryCovers.folder(db,path,id));
            assertEquals(visible,db.getChildFolderDefinitions("primary|A").get(0).coverUri);
            for(boolean images:new boolean[]{true,false,false}){
                var tree=FolderStatsCache.readTree(ctx,db,images,true);
                var leaf=tree.nodes.get(path);
                assertEquals(2,leaf.directCount);assertEquals(900,leaf.directModified);
                assertEquals(visible,leaf.coverUri);
                assertEquals(visible,tree.nodes.get("primary|A").coverUri);
            }
            FolderStatsCache.flushPendingCacheWrites();
            assertEquals(visible,db.getChildFolderDefinitions("primary|A/Art").get(0).coverUri);
            var persisted=FolderStatsCache.readTree(ctx,db,false,true);
            assertTrue(persisted.cacheHit);assertEquals(visible,persisted.nodes.get(path).coverUri);
            db.getWritableDatabase().execSQL("DELETE FROM hidden_records WHERE media_id=?",new Object[]{id});
            assertEquals(original,FolderStatsCache.readTree(ctx,db,false,true).nodes.get(path).coverUri);
            FolderStatsCache.flushPendingCacheWrites();
        }
    }

    @Test public void pendingColdDirectAndRootKeepCountsWithoutCrossingDirectories(){
        db=AppDatabase.get(ctx);
        for(String folder:List.of("","未分类/","Art/Leaf/","Art/Empty/")){
            if(!folder.endsWith("Empty/"))seedMedia("primary",folder,"safe.jpg",10);
            markPending(seedMedia("primary",folder,"private.jpg",30),0);
            markPending(seedMedia("primary",folder,"restoring.jpg",50),2);
        }
        seedMedia("primary","Artwork/Empty/","sibling.jpg",100);
        seedMedia("card","Art/Empty/","other.jpg",200);
        for(boolean images:new boolean[]{false,true}){
            var tree=FolderStatsCache.readTree(ctx,db,images,true);
            for(String folder:List.of("","未分类","Art/Leaf")){
                var node=tree.nodes.get("primary|"+folder);
                assertEquals(3,node.directCount);assertEquals(50,node.directModified);
                assertEquals("content://folder-opt/primary/"+(folder.isEmpty()?"":folder+"/")+"safe.jpg",node.coverUri);
            }
            assertNull(tree.nodes.get("primary|Art/Empty").coverUri);
            assertEquals("content://folder-opt/card/Art/Empty/other.jpg",tree.nodes.get("card|Art/Empty").coverUri);
        }
        FolderStatsCache.flushPendingCacheWrites();
    }

    @Test public void pendingBatchRejectsStaleNodesAndFallbacks(){
        db=AppDatabase.get(ctx);
        String path="primary|Art/Leaf",safe="content://folder-opt/primary/Art/Leaf/safe.jpg";
        seedMedia("primary","Art/Leaf/","safe.jpg",1);
        long id=seedMedia("primary","Art/Leaf/","private.jpg",2);
        String stale=db.getMedia(id).uri;
        markPending(id,2);
        markPending(seedMedia("primary","","root.jpg",3),0);
        var root=unresolved("primary|");var leaf=unresolved(path);
        var batch=CategoryCovers.resolveFolderCoversBatch(ctx,db,List.of(root,leaf),"");
        assertEquals(safe,batch.get(path));
        assertFalse(batch.containsKey(root.path));
        assertEquals(safe,db.getChildFolders("primary|Art").get(0).coverUri);
        leaf.coverUri=stale;
        var parent=unresolved("primary|Art");parent.directCount=0;parent.children.add(leaf);
        assertEquals(safe,CategoryCovers.resolveFolderCoversBatch(ctx,db,List.of(parent),"").get(parent.path));
        leaf.coverUri=stale;
        assertEquals(safe,CategoryCovers.resolveFolderCoversBatch(ctx,db,List.of(leaf),"").get(path));
        FolderStatsCache.flushPendingCacheWrites();
    }

    @Test public void pendingOldSnapshotCannotRestoreStickyCover(){
        db=AppDatabase.get(ctx);
        String path="primary|Art";
        seedMedia("primary","Art/","safe.jpg",1);
        long id=seedMedia("primary","Art/","private.jpg",2);
        FolderStatsCache.readTree(ctx,db,false,true);
        FolderStatsCache.flushPendingCacheWrites();
        markPending(id,0);
        var sql=db.getWritableDatabase();
        long rev=LibrarySchema.readLibraryRevision(sql);
        sql.execSQL("UPDATE folder_stats_cache SET library_rev=?",new Object[]{rev});
        sql.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES('folder_stats_rev',?)",new Object[]{rev});
        String safe="content://folder-opt/primary/Art/safe.jpg";
        assertEquals(safe,db.getChildFolderDefinitions("primary|").get(0).coverUri);
        assertEquals(safe,FolderStatsCache.readTree(ctx,db,false,true).nodes.get(path).coverUri);
        FolderStatsCache.flushPendingCacheWrites();
    }

    @Test public void pendingLargeManualMapAndScopedLookupsUseOnlyVisibleCandidates(){
        db=AppDatabase.get(ctx);
        String path="primary|Direct",safe="content://folder-opt/primary/Direct/safe.jpg";
        seedMedia("primary","Direct/","safe.jpg",10);
        long id=seedMedia("primary","Direct/","private.jpg",20);
        CategoryCovers.folder(db,path,id);
        Map<String,Models.FolderNode> many=new HashMap<>();
        many.put(path,unresolved(path));
        for(int i=0;i<200;i++)many.put("primary|Other"+i,unresolved("primary|Other"+i));
        markPending(id,0);
        CategoryCovers.applyFolders(db,many);
        assertNull(many.get(path).coverUri);
        var sql=db.getReadableDatabase();
        String[] args={"primary","Direct"};
        try(Cursor c=sql.rawQuery(CategoryCovers.scopedSingleFolderSql("m.id DESC"),args)){
            assertTrue(c.moveToFirst());assertEquals(safe,c.getString(0));
        }
        if(TagCatalog.supportsWindowFunctions(sql)){
            try(Cursor c=sql.rawQuery(CategoryCovers.scopedBatchWindowSql("m.id DESC",1),args)){
                assertTrue(c.moveToFirst());assertEquals(safe,c.getString(2));
            }
        }
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{id});
        sql.execSQL("UPDATE hidden_records SET state=1 WHERE media_id=?",new Object[]{id});
        CategoryCovers.applyFolders(db,many);
        assertNull(many.get(path).coverUri);
        sql.execSQL("UPDATE hidden_records SET state=2 WHERE media_id=?",new Object[]{id});
        sql.execSQL("UPDATE media SET hidden=0 WHERE id=?",new Object[]{id});
        CategoryCovers.applyFolders(db,many);
        assertNull(many.get(path).coverUri);
        sql.execSQL("DELETE FROM hidden_records WHERE media_id=?",new Object[]{id});
        CategoryCovers.applyFolders(db,many);
        assertEquals("content://folder-opt/primary/Direct/private.jpg",many.get(path).coverUri);
    }

    @Test public void pendingRatingPinIsIgnoredUntilRestore(){
        db=AppDatabase.get(ctx);
        long safe=seedMedia("primary","A/","visible.jpg",1);
        long id=seedMedia("primary","A/","private.jpg",2);
        String visible=db.getMedia(safe).uri,original=db.getMedia(id).uri;
        var sql=db.getWritableDatabase();sql.execSQL("UPDATE media SET rating=4");
        CategoryCovers.rating(db,4,id);
        for(int state:new int[]{0,2}){
            markPending(id,state);
            assertThrows(IllegalArgumentException.class,()->CategoryCovers.rating(db,4,id));
            assertEquals(visible,CategoryCovers.ratingCover(db,4));
            var row=CategoryCovers.loadRatingStats(db).stream().filter(r->r.rating==4).findFirst().get();
            assertEquals(1,row.count);assertEquals(visible,row.coverUri);
            sql.execSQL("DELETE FROM hidden_records WHERE media_id=?",new Object[]{id});
            assertEquals(original,CategoryCovers.ratingCover(db,4));
        }
    }

    @Test
    public void upgradeFromV22ToV23CreatesFolderStatsCacheAndMaintainsForeignKeys() throws Exception {
        db = AppDatabase.get(ctx);
        seedMedia("primary", "Pictures/Migrate/", "m1.png", 1_000L);
        SQLiteDatabase sql = db.getWritableDatabase();
        sql.beginTransaction();
        try {
            sql.execSQL("DROP TABLE IF EXISTS folder_stats_cache");
            sql.execSQL("DROP TRIGGER IF EXISTS lib_rev_fc_ai");
            sql.execSQL("DROP TRIGGER IF EXISTS lib_rev_fc_au");
            sql.execSQL("DROP TRIGGER IF EXISTS lib_rev_fc_ad");
            sql.setVersion(22);
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
        db.close();
        resetDbSingleton();

        db = AppDatabase.get(ctx);
        sql = db.getWritableDatabase();
        assertEquals(AppDatabase.DB_VERSION, sql.getVersion());

        try (Cursor c = sql.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='folder_stats_cache'", null)) {
            assertTrue("folder_stats_cache must exist after v22->v23 upgrade", c.moveToFirst());
        }
        try (Cursor fk = sql.rawQuery("PRAGMA foreign_key_check", null)) {
            assertFalse("Foreign key check must pass after v22->v23 upgrade", fk.moveToFirst());
        }

        List<Models.FolderNode> flat = FolderBrowser.flat(db.getFolderTreeDefinitions());
        assertEquals(1, flat.size());
        assertEquals("primary|Pictures/Migrate", flat.get(0).path);
        assertEquals(1, flat.get(0).directCount);
    }

    @Test
    public void upgradeFromV23ToV24AddsCoverMediaIdColumnsIdempotently() throws Exception {
        db = AppDatabase.get(ctx);
        long m1 = seedMedia("primary", "Pictures/UpgradeV24/", "u1.png", 1_000L);
        long tag = db.createTag("升级标签");
        db.addTagToMedia(m1, tag, "MANUAL", 1.0);
        long album = db.createAlbum("升级相册", null, false, null);
        db.addToAlbum(album, Collections.singletonList(m1));

        SQLiteDatabase sql = db.getWritableDatabase();
        sql.beginTransaction();
        try {
            sql.execSQL("DROP TABLE IF EXISTS folder_stats_cache");
            sql.execSQL("CREATE TABLE folder_stats_cache("
                    + "folder_path TEXT PRIMARY KEY,"
                    + "volume TEXT NOT NULL,"
                    + "direct_count INTEGER NOT NULL DEFAULT 0,"
                    + "direct_modified INTEGER NOT NULL DEFAULT 0,"
                    + "cover_uri TEXT,"
                    + "library_rev INTEGER NOT NULL DEFAULT 0,"
                    + "sort_key TEXT NOT NULL DEFAULT '')");
            sql.execSQL("DROP TABLE IF EXISTS tag_stats_cache");
            sql.execSQL("CREATE TABLE tag_stats_cache("
                    + "tag_id INTEGER PRIMARY KEY REFERENCES tags(id) ON DELETE CASCADE,"
                    + "media_count INTEGER NOT NULL DEFAULT 0,"
                    + "cover_uri TEXT,"
                    + "library_rev INTEGER NOT NULL DEFAULT 0,"
                    + "sort_key TEXT NOT NULL DEFAULT '')");
            sql.execSQL("DROP TABLE IF EXISTS album_stats_cache");
            sql.execSQL("CREATE TABLE album_stats_cache("
                    + "album_id INTEGER PRIMARY KEY REFERENCES albums(id) ON DELETE CASCADE,"
                    + "media_count INTEGER NOT NULL DEFAULT 0,"
                    + "latest_modified INTEGER NOT NULL DEFAULT 0,"
                    + "cover_uri TEXT,"
                    + "cover_order TEXT NOT NULL DEFAULT '',"
                    + "library_rev INTEGER NOT NULL DEFAULT 0,"
                    + "rule_hash TEXT NOT NULL DEFAULT '',"
                    + "computed_day INTEGER NOT NULL DEFAULT 0,"
                    + "time_sensitive INTEGER NOT NULL DEFAULT 0,"
                    + "updated_at INTEGER NOT NULL DEFAULT 0)");
            sql.setVersion(23);
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
        db.close();
        resetDbSingleton();

        db = AppDatabase.get(ctx);
        sql = db.getWritableDatabase();
        assertEquals(AppDatabase.DB_VERSION, sql.getVersion());

        for (String table : new String[]{"folder_stats_cache", "tag_stats_cache", "album_stats_cache"}) {
            boolean found = false;
            try (Cursor c = sql.rawQuery("PRAGMA table_info(" + table + ")", null)) {
                while (c.moveToNext()) {
                    if ("cover_media_id".equalsIgnoreCase(c.getString(1))) {
                        found = true;
                        break;
                    }
                }
            }
            assertTrue("cover_media_id must exist on " + table + " after v23->v24 upgrade", found);
        }
        try (Cursor fk = sql.rawQuery("PRAGMA foreign_key_check", null)) {
            assertFalse("Foreign key check must pass after v23->v24 upgrade", fk.moveToFirst());
        }

        // Calling ensureCacheCoverColumns again must be idempotent
        LibrarySchema.ensureCacheCoverColumns(sql);
        List<Models.FolderNode> flat = FolderBrowser.flat(db.getFolderTreeDefinitions());
        assertEquals(1, flat.size());
        assertEquals("content://folder-opt/primary/Pictures/UpgradeV24/u1.png", flat.get(0).coverUri);
        List<Models.Tag> tags = TagCatalog.readCatalog(db, TagGroups.ALL, false);
        assertEquals("content://folder-opt/primary/Pictures/UpgradeV24/u1.png", tags.get(0).coverUri);
        List<Models.Album> albums = db.getAlbumDefinitions(true);
        assertEquals("content://folder-opt/primary/Pictures/UpgradeV24/u1.png", albums.get(0).coverUri);
    }

    @Test
    public void folderStatsCacheStaysConsistentAcrossInsertMoveDeleteExcludeManualCoverAndSortChange() {
        db = AppDatabase.get(ctx);
        long oldPhoto = seedMedia("primary", "Pictures/Alpha/", "a_old.png", 1_000L);
        long newPhoto = seedMedia("primary", "Pictures/Alpha/", "z_new.png", 5_000L);

        // Cold read resolves MAX(media_id) cover immediately on first frame (z_new.png)
        List<Models.FolderNode> flat = FolderBrowser.flat(db.getFolderTreeDefinitions());
        assertEquals(1, flat.size());
        assertEquals(2, flat.get(0).directCount);
        assertEquals("content://folder-opt/primary/Pictures/Alpha/z_new.png", flat.get(0).coverUri);

        // Flush cache and confirm warm cache hit preserves cover
        FolderStatsCache.flushPendingCacheWrites();
        FolderStatsCache.TreeResult warm = FolderStatsCache.readTree(ctx, db, false, true);
        assertTrue(warm.cacheHit);
        assertEquals("content://folder-opt/primary/Pictures/Alpha/z_new.png",
                warm.nodes.get("primary|Pictures/Alpha").coverUri);

        // Sort order change (modified ASC) preserves sticky default cover (z_new.png)
        ctx.getSharedPreferences("display", 0).edit()
                .putString("sort", "modified")
                .putBoolean("sortAscending", true)
                .commit();
        FolderStatsCache.TreeResult ascTree = FolderStatsCache.readTree(ctx, db, false, true);
        Models.FolderNode ascNode = ascTree.nodes.get("primary|Pictures/Alpha");
        assertTrue(ascTree.cacheHit);
        assertEquals("Sticky default cover must survive sort change",
                "content://folder-opt/primary/Pictures/Alpha/z_new.png", ascNode.coverUri);

        // Adding a newer photo to the same folder keeps the sticky default cover stable
        long newestPhoto = seedMedia("primary", "Pictures/Alpha/", "zz_newest.png", 9_000L);
        FolderStatsCache.TreeResult afterInsert = FolderStatsCache.readTree(ctx, db, false, true);
        assertEquals(3, afterInsert.nodes.get("primary|Pictures/Alpha").directCount);
        assertEquals("Sticky default cover must survive new media insertion",
                "content://folder-opt/primary/Pictures/Alpha/z_new.png",
                afterInsert.nodes.get("primary|Pictures/Alpha").coverUri);
        FolderStatsCache.flushPendingCacheWrites();

        // Manual cover overrides sticky cover and survives sort order change
        CategoryCovers.folder(db, "primary|Pictures/Alpha", oldPhoto);
        FolderStatsCache.flushPendingCacheWrites();
        ctx.getSharedPreferences("display", 0).edit()
                .putBoolean("sortAscending", false)
                .commit();
        FolderStatsCache.TreeResult manualTree = FolderStatsCache.readTree(ctx, db, false, true);
        assertEquals("content://folder-opt/primary/Pictures/Alpha/a_old.png",
                manualTree.nodes.get("primary|Pictures/Alpha").coverUri);

        // Reset manual cover -> clears sticky cache and next read immediately falls back to MAX(media_id) (zz_newest.png)
        CategoryCovers.folder(db, "primary|Pictures/Alpha", 0L);
        FolderStatsCache.flushPendingCacheWrites();
        FolderStatsCache.TreeResult resetTree = FolderStatsCache.readTree(ctx, db, false, true);
        assertEquals("content://folder-opt/primary/Pictures/Alpha/zz_newest.png",
                resetTree.nodes.get("primary|Pictures/Alpha").coverUri);
        FolderStatsCache.flushPendingCacheWrites();

        // Move newestPhoto to Pictures/Beta -> Alpha falls back to next surviving MAX(id) (z_new.png), Beta gets zz_newest.png
        ContentValues move = new ContentValues();
        move.put("folder_key", "Pictures/Beta");
        move.put("relative_path", "Pictures/Beta/");
        db.getWritableDatabase().update("media", move, "id=?", new String[]{Long.toString(newestPhoto)});
        FolderStatsCache.TreeResult moved = FolderStatsCache.readTree(ctx, db, false, true);
        assertEquals(2, moved.nodes.get("primary|Pictures/Alpha").directCount);
        assertEquals("content://folder-opt/primary/Pictures/Alpha/z_new.png",
                moved.nodes.get("primary|Pictures/Alpha").coverUri);
        assertEquals(1, moved.nodes.get("primary|Pictures/Beta").directCount);
        assertEquals("content://folder-opt/primary/Pictures/Alpha/zz_newest.png",
                moved.nodes.get("primary|Pictures/Beta").coverUri);
        FolderStatsCache.flushPendingCacheWrites();

        // Soft-delete z_new.png -> Alpha falls back to a_old.png; soft-delete a_old.png -> Alpha disappears
        db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?", new Object[]{newPhoto});
        FolderStatsCache.TreeResult afterDeleteOne = FolderStatsCache.readTree(ctx, db, false, true);
        assertEquals(1, afterDeleteOne.nodes.get("primary|Pictures/Alpha").directCount);
        assertEquals("content://folder-opt/primary/Pictures/Alpha/a_old.png",
                afterDeleteOne.nodes.get("primary|Pictures/Alpha").coverUri);

        db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?", new Object[]{oldPhoto});
        FolderStatsCache.TreeResult trashed = FolderStatsCache.readTree(ctx, db, false, true);
        assertNull(trashed.nodes.get("primary|Pictures/Alpha"));
        assertEquals(1, trashed.nodes.get("primary|Pictures/Beta").directCount);

        db.getWritableDatabase().execSQL("UPDATE media SET deleted=0 WHERE id=?", new Object[]{oldPhoto});
        FolderStatsCache.TreeResult restored = FolderStatsCache.readTree(ctx, db, false, true);
        assertEquals(1, restored.nodes.get("primary|Pictures/Alpha").directCount);
        assertEquals("content://folder-opt/primary/Pictures/Alpha/a_old.png",
                restored.nodes.get("primary|Pictures/Alpha").coverUri);

        // Exclude newestPhoto -> Beta disappears
        db.getWritableDatabase().execSQL("UPDATE media SET excluded=1 WHERE id=?", new Object[]{newestPhoto});
        FolderStatsCache.TreeResult excluded = FolderStatsCache.readTree(ctx, db, false, true);
        assertNull(excluded.nodes.get("primary|Pictures/Beta"));
    }

    @Test
    public void coveredStatsPassKeepsHiddenDatesAndFallsBackToLatestVisibleInExactFolder() {
        db = AppDatabase.get(ctx);
        seedMedia("primary", "A/Art/Leaf/", "first.png", 100L);
        seedMedia("primary", "A/Art/Leaf/", "visible.png", 200L);
        long hidden = seedMedia("primary", "A/Art/Leaf/", "hidden.png", 900L);
        long hiddenOnly = seedMedia("primary", "A/Art/Other/", "hidden.png", 300L);
        long deleted = seedMedia("primary", "A/Art/Leaf/", "deleted.png", 1000L);
        seedMedia("primary", "A/Artwork/Leaf/", "sibling.png", 400L);
        seedMedia("card", "A/Art/Leaf/", "other-volume.png", 500L);
        SQLiteDatabase sql = db.getWritableDatabase();
        sql.execSQL("UPDATE media SET hidden=1 WHERE id IN (?,?)", new Object[]{hidden, hiddenOnly});
        sql.execSQL("UPDATE media SET deleted=1 WHERE id=?", new Object[]{deleted});

        StringBuilder plan = new StringBuilder();
        try (Cursor rows = sql.rawQuery("EXPLAIN QUERY PLAN " + FolderStatsCache.directStatsSql(""), null)) {
            while (rows.moveToNext()) plan.append(rows.getString(3)).append('\n');
        }
        assertTrue(plan.toString(), plan.toString().contains("COVERING INDEX idx_media_live_folder_stats"));
        assertFalse(plan.toString(), plan.toString().contains("TEMP B-TREE FOR GROUP BY"));

        assertScopedChildren(); // cold prefix
        db.getFolderTreeDefinitions();
        assertScopedChildren(); // shared in-memory snapshot
        FolderStatsCache.flushPendingCacheWrites();
        assertScopedChildren(); // persisted prefix
        assertEquals(1, db.getChildFolderDefinitions("primary|").size());
        assertTrue(db.getChildFolderDefinitions("primary|A/Ar").isEmpty());
    }

    private void assertScopedChildren() {
        List<Models.FolderNode> children = db.getChildFolderDefinitions("primary|A/Art");
        assertEquals(2, children.size());
        Map<String, Models.FolderNode> byName = new HashMap<>();
        for (Models.FolderNode child : children) byName.put(child.name, child);
        Models.FolderNode leaf = byName.get("Leaf"), other = byName.get("Other");
        assertNotNull(leaf);
        assertNotNull(other);
        assertEquals(3, leaf.directCount);
        assertEquals(900L, leaf.directModified);
        assertEquals("content://folder-opt/primary/A/Art/Leaf/visible.png", leaf.coverUri);
        assertNull(other.coverUri);
    }

    @Test public void reopeningRepairsMissingDirectoryKeysBeforeShowingCountsOrOpeningMedia() throws Exception {
        db=AppDatabase.get(ctx);
        SQLiteDatabase sql=db.getWritableDatabase();
        long named=seedMedia("primary","未分类/","named.jpg",2_000);
        long root=seedMedia("primary","","root.jpg",2_001);
        long other=seedMedia("card","RC3 Check/","other.jpg",2_002);
        sql.execSQL("WITH RECURSIVE seq(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM seq WHERE i<513)"
                +" INSERT INTO media(uri,name,volume,folder_key,relative_path,date_modified)"
                +" SELECT 'content://test/missing/'||i,i||'.png','primary',"
                +" CASE WHEN i%2=0 THEN '' ELSE NULL END,'RC3 Check/',i FROM seq");
        var ids=new LibraryQuery().ids(db);
        assertEquals(516,ids.size());
        resetDbSingleton();
        db=AppDatabase.get(ctx);
        var folders=FolderStatsCache.readTree(ctx,db,false,true);
        var fixed=folders.nodes.get("primary|RC3 Check");
        assertNotNull(fixed);
        assertEquals(513,fixed.directCount);
        var scoped=FolderSelection.query(fixed.path,false).ids(db);
        assertEquals(513,scoped.size());
        assertFalse(scoped.contains(other));
        assertEquals(List.of(other),FolderSelection.query("card|RC3 Check",false).ids(db));
        assertEquals(List.of(named),FolderSelection.query("primary|未分类",false).ids(db));
        assertEquals(List.of(root),FolderSelection.query("primary|",false).ids(db));
        assertEquals(ids,new LibraryQuery().ids(db));
        assertEquals(0,android.database.DatabaseUtils.longForQuery(db.getReadableDatabase(),
                "SELECT COUNT(*) FROM sidecar_jobs",null));
        long revision=LibrarySchema.readLibraryRevision(db.getReadableDatabase());
        db.close();
        db.getWritableDatabase();
        assertEquals(revision,LibrarySchema.readLibraryRevision(db.getReadableDatabase()));
    }

    @Test
    public void multiVolumeAndStorageRootVersusUncategorizedFolderStayIsolated() {
        db = AppDatabase.get(ctx);
        seedMedia("primary", "", "root_item.png", 1_000L);
        seedMedia("primary", "未分类/", "named_uncat.png", 2_000L);
        seedMedia("primary", "Pictures/Art/", "primary_art.png", 3_000L);
        seedMedia("ABCD-1234", "Pictures/Art/", "sd_art.png", 4_000L);

        FolderStatsCache.TreeResult tree = FolderStatsCache.readTree(ctx, db, false, true);
        assertEquals(2, tree.roots.size());

        Models.FolderNode primaryRoot = tree.nodes.get("primary|");
        Models.FolderNode uncatFolder = tree.nodes.get("primary|未分类");
        Models.FolderNode primaryArt = tree.nodes.get("primary|Pictures/Art");
        Models.FolderNode sdArt = tree.nodes.get("ABCD-1234|Pictures/Art");
        assertNotNull(primaryRoot);
        assertNotNull(uncatFolder);
        assertNotNull(primaryArt);
        assertNotNull(sdArt);

        assertEquals(1, primaryRoot.directCount);
        assertEquals(3, primaryRoot.totalCount);
        assertEquals(1, uncatFolder.directCount);
        assertEquals(1, primaryArt.directCount);
        assertEquals(1, sdArt.directCount);

        List<Models.FolderNode> targets = Arrays.asList(primaryRoot, uncatFolder, primaryArt, sdArt);
        Map<String, String> covers = CategoryCovers.resolveFolderCoversBatch(ctx, db, targets, tree.sortKey);
        assertEquals("content://folder-opt/primary/root_item.png", covers.get("primary|"));
        assertEquals("content://folder-opt/primary/未分类/named_uncat.png", covers.get("primary|未分类"));
        assertEquals("content://folder-opt/primary/Pictures/Art/primary_art.png", covers.get("primary|Pictures/Art"));
        assertEquals("content://folder-opt/ABCD-1234/Pictures/Art/sd_art.png", covers.get("ABCD-1234|Pictures/Art"));
    }

    @Test
    public void pureContainerParentInheritsCoverAndScopedBatchCoverWorksAcrossSdk29And34() {
        db = AppDatabase.get(ctx);
        seedMedia("primary", "Pictures/Container/Deep/Leaf/", "leaf_old.png", 1_000L);
        seedMedia("primary", "Pictures/Container/Deep/Leaf/", "leaf_new.png", 9_000L);
        seedMedia("primary", "Pictures/Direct/", "direct.png", 5_000L);

        // Populate full folder_stats_cache snapshot first (as Folders tab does), then check child definitions
        db.getFolderTreeDefinitions();

        // Child definitions for Pictures -> Container (pure parent, directCount=0) and Direct (directCount=1)
        List<Models.FolderNode> children = db.getChildFolderDefinitions("primary|Pictures");
        assertEquals(2, children.size());
        Models.FolderNode container = null;
        Models.FolderNode direct = null;
        for (Models.FolderNode n : children) {
            if ("Container".equals(n.name)) container = n;
            if ("Direct".equals(n.name)) direct = n;
        }
        assertNotNull(container);
        assertNotNull(direct);
        assertEquals(0, container.directCount);
        assertEquals(2, container.totalCount);
        // First-frame child definitions already carry inherited / direct covers immediately
        assertEquals("content://folder-opt/primary/Pictures/Container/Deep/Leaf/leaf_new.png",
                container.coverUri);
        assertEquals("content://folder-opt/primary/Pictures/Direct/direct.png", direct.coverUri);

        // Clear coverUri to verify scoped batch cover resolution resolves both without mutating caller nodes
        container.coverUri = null;
        direct.coverUri = null;
        Map<String, String> resolved = CategoryCovers.resolveFolderCoversBatch(
                ctx, db, children, CategoryCovers.folderSortKey(ctx, db));
        assertEquals("content://folder-opt/primary/Pictures/Container/Deep/Leaf/leaf_new.png",
                resolved.get(container.path));
        assertNull("resolveFolderCoversBatch must not mutate input FolderNode", container.coverUri);
        assertEquals("content://folder-opt/primary/Pictures/Direct/direct.png", resolved.get(direct.path));
        assertNull("resolveFolderCoversBatch must not mutate input FolderNode", direct.coverUri);

        // Flush cache, reload tree -> pure container parent inherits cached leaf cover in post-order pass (0 extra SQL)
        FolderStatsCache.flushPendingCacheWrites();
        FolderStatsCache.TreeResult warm = FolderStatsCache.readTree(ctx, db, false, true);
        assertTrue(warm.cacheHit);
        assertEquals("content://folder-opt/primary/Pictures/Container/Deep/Leaf/leaf_new.png",
                warm.nodes.get("primary|Pictures/Container").coverUri);
        assertEquals("content://folder-opt/primary/Pictures/Container/Deep/Leaf/leaf_new.png",
                warm.nodes.get("primary|Pictures/Container/Deep").coverUri);
    }

    @Test
    public void folderRealtimeSearchRanksMatchesAndDebouncesWithInstantClear() throws Exception {
        db = AppDatabase.get(ctx);
        seedMedia("primary", "Pictures/Art/Sub/", "1.png", 100L);
        seedMedia("primary", "Pictures/StarArt/", "2.png", 200L);
        seedMedia("primary", "Pictures/ArtWorks/", "3.png", 300L);
        seedMedia("primary", "Pictures/Other/", "4.png", 400L);

        List<Models.FolderNode> flat = FolderBrowser.flat(db.getFolderTreeDefinitions());
        List<Models.FolderNode> ranked = FolderBrowser.searchFolders(flat, "art", false);
        assertEquals(3, ranked.size());
        // Rank 0: prefix name match ("ArtWorks"), Rank 1: name contains ("StarArt"), Rank 2: path contains ("Sub" under Pictures/Art/Sub)
        assertEquals("ArtWorks", ranked.get(0).name);
        assertEquals("StarArt", ranked.get(1).name);
        assertEquals("Sub", ranked.get(2).name);

        // Verify 60ms debounce vs 0ms clear in live FolderBrowser
        try (ActivityController<MainActivity> host = Robolectric.buildActivity(
                MainActivity.class, new Intent(ctx, MainActivity.class).putExtra("section", 3)).setup()) {
            MainActivity a = host.get();
            SettingsLayoutTest.settle();
            java.lang.reflect.Field f = MainActivity.class.getDeclaredField("folderBrowser");
            f.setAccessible(true);
            FolderBrowser b = (FolderBrowser) f.get(a);
            assertNotNull(b);
            assertEquals(4, b.adapter.getCount());

            // Type query: before 60ms debounce fires, adapter hasn't filtered yet
            b.header.input.setText("art");
            assertEquals(4, b.adapter.getCount());

            // Advance 60ms debounce and drain background filterWorker
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(FolderBrowser.SEARCH_DEBOUNCE_MS, TimeUnit.MILLISECONDS);
            FolderBrowser.filterWorker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(3, b.adapter.getCount());
            assertEquals("ArtWorks", b.adapter.getItem(0).name);

            // Clearing query applies immediately (0ms debounce)
            b.header.input.setText("");
            assertEquals(4, b.adapter.getCount());
        }
    }

    @Test
    public void nestedGalleryRapidNavigationCancelsStaleChildCallbacks() throws Exception {
        db = AppDatabase.get(ctx);
        seedMedia("primary", "Pictures/A/SubA1/", "a1.png", 100L);
        seedMedia("primary", "Pictures/A/SubA2/", "a2.png", 200L);
        seedMedia("primary", "Pictures/B/SubB1/", "b1.png", 300L);

        Intent intent = new Intent(ctx, GalleryActivity.class)
                .putExtra("mode", "folder")
                .putExtra("folderPath", "primary|Pictures")
                .putExtra(GalleryActivity.NESTED_FOLDER, true)
                .putExtra("title", "Pictures");
        try (ActivityController<GalleryActivity> host = Robolectric.buildActivity(GalleryActivity.class, intent).setup()) {
            GalleryActivity a = host.get();
            // Rapidly switch directories back-to-back without draining in between
            a.navigateFolder("primary|Pictures/A");
            a.navigateFolder("primary|Pictures/B");
            a.navigateFolder("primary|Pictures/A");
            a.navigateFolder("primary|Pictures/B");

            TaskUi.interactionWorker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            TaskUi.drainAlbumReads();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            assertEquals("primary|Pictures/B", a.getIntent().getStringExtra("folderPath"));
            com.animeshelf.app.grid.MediaRecyclerView grid = a.findViewById(R.id.grid);
            java.lang.reflect.Field prefixField = com.animeshelf.app.grid.MediaRecyclerView.class.getDeclaredField("prefix");
            prefixField.setAccessible(true);
            FolderPrefix prefix = (FolderPrefix) prefixField.get(grid);
            assertNotNull(prefix);
            assertEquals(1, prefix.folders.size());
            assertEquals("SubB1", prefix.folders.get(0).name);
            assertNotNull("Visible child cover should resolve for current folder", prefix.folders.get(0).coverUri);
        }
    }
}
