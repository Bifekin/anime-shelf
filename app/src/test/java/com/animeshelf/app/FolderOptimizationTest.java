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
    public void folderStatsCacheStaysConsistentAcrossInsertMoveDeleteExcludeManualCoverAndSortChange() {
        db = AppDatabase.get(ctx);
        long oldPhoto = seedMedia("primary", "Pictures/Alpha/", "a_old.png", 1_000L);
        long newPhoto = seedMedia("primary", "Pictures/Alpha/", "z_new.png", 5_000L);

        // Initial default sort (modified DESC): cover is z_new.png
        List<Models.FolderNode> flat = FolderBrowser.flat(db.getFolderTreeDefinitions());
        assertEquals(1, flat.size());
        assertEquals(2, flat.get(0).directCount);
        Map<String, String> initialCovers = CategoryCovers.resolveFolderCoversBatch(
                ctx, db, flat, CategoryCovers.folderSortKey(ctx, db));
        assertEquals("content://folder-opt/primary/Pictures/Alpha/z_new.png",
                initialCovers.get(flat.get(0).path));

        // Flush cache and confirm warm cache hit preserves cover
        FolderStatsCache.flushPendingCacheWrites();
        FolderStatsCache.TreeResult warm = FolderStatsCache.readTree(ctx, db, false, true);
        assertTrue(warm.cacheHit);
        assertEquals("content://folder-opt/primary/Pictures/Alpha/z_new.png",
                warm.nodes.get("primary|Pictures/Alpha").coverUri);

        // Sort order change (modified ASC) invalidates automatic cover -> resolves to a_old.png
        ctx.getSharedPreferences("display", 0).edit()
                .putString("sort", "modified")
                .putBoolean("sortAscending", true)
                .commit();
        FolderStatsCache.TreeResult ascTree = FolderStatsCache.readTree(ctx, db, false, true);
        Models.FolderNode ascNode = ascTree.nodes.get("primary|Pictures/Alpha");
        assertNull("Auto cover from DESC sort must not leak into ASC sort", ascNode.coverUri);
        Map<String, String> ascCovers = CategoryCovers.resolveFolderCoversBatch(
                ctx, db, Collections.singletonList(ascNode), ascTree.sortKey);
        assertEquals("content://folder-opt/primary/Pictures/Alpha/a_old.png",
                ascCovers.get(ascNode.path));

        // Manual cover survives sort order change
        CategoryCovers.folder(db, "primary|Pictures/Alpha", newPhoto);
        FolderStatsCache.flushPendingCacheWrites();
        ctx.getSharedPreferences("display", 0).edit()
                .putBoolean("sortAscending", false)
                .commit();
        FolderStatsCache.TreeResult manualTree = FolderStatsCache.readTree(ctx, db, false, true);
        assertEquals("content://folder-opt/primary/Pictures/Alpha/z_new.png",
                manualTree.nodes.get("primary|Pictures/Alpha").coverUri);

        // Reset manual cover -> clears cached cover cleanly
        CategoryCovers.folder(db, "primary|Pictures/Alpha", 0L);
        FolderStatsCache.flushPendingCacheWrites();
        FolderStatsCache.TreeResult resetTree = FolderStatsCache.readTree(ctx, db, false, true);
        assertNull(resetTree.nodes.get("primary|Pictures/Alpha").coverUri);

        // Move one photo to Pictures/Beta -> Alpha drops to 1, Beta appears with 1
        ContentValues move = new ContentValues();
        move.put("folder_key", "Pictures/Beta");
        move.put("relative_path", "Pictures/Beta/");
        db.getWritableDatabase().update("media", move, "id=?", new String[]{Long.toString(newPhoto)});
        FolderStatsCache.TreeResult moved = FolderStatsCache.readTree(ctx, db, false, true);
        assertEquals(1, moved.nodes.get("primary|Pictures/Alpha").directCount);
        assertEquals(1, moved.nodes.get("primary|Pictures/Beta").directCount);

        // Soft-delete oldPhoto -> Alpha disappears from live folders; restore brings it back
        db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?", new Object[]{oldPhoto});
        FolderStatsCache.TreeResult trashed = FolderStatsCache.readTree(ctx, db, false, true);
        assertNull(trashed.nodes.get("primary|Pictures/Alpha"));
        assertEquals(1, trashed.nodes.get("primary|Pictures/Beta").directCount);

        db.getWritableDatabase().execSQL("UPDATE media SET deleted=0 WHERE id=?", new Object[]{oldPhoto});
        FolderStatsCache.TreeResult restored = FolderStatsCache.readTree(ctx, db, false, true);
        assertEquals(1, restored.nodes.get("primary|Pictures/Alpha").directCount);

        // Exclude newPhoto -> Beta disappears
        db.getWritableDatabase().execSQL("UPDATE media SET excluded=1 WHERE id=?", new Object[]{newPhoto});
        FolderStatsCache.TreeResult excluded = FolderStatsCache.readTree(ctx, db, false, true);
        assertNull(excluded.nodes.get("primary|Pictures/Beta"));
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

        // Scoped batch cover resolution resolves both direct folder and pure container parent's leaf cover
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
