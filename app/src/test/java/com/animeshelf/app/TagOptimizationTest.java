package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.hidden.HiddenRepository;
import android.os.Looper;
import java.time.Duration;
import java.util.*;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.*;

/**
 * Targeted tests for v5 tag catalog optimization: DB v21->v22 migration, tag_stats_cache consistency,
 * CTE pushdown equivalence, TagSearchIndex zero-SQL hot path + relevance ranking, and TagGroupEditor O(1) toggle.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class TagOptimizationTest {
    private Context ctx;
    private AppDatabase db;

    @Before
    public void setUp() throws Exception {
        ctx = RuntimeEnvironment.getApplication();
        resetDbSingleton();
        ctx.deleteDatabase("anime_shelf.db");
        TagSearchIndex.invalidate();
        TagCatalogCache.invalidate();
    }

    @After
    public void tearDown() throws Exception {
        if (db != null) db.close();
        resetDbSingleton();
        TagSearchIndex.invalidate();
        TagCatalogCache.invalidate();
    }

    private void resetDbSingleton() throws Exception {
        java.lang.reflect.Field field = AppDatabase.class.getDeclaredField("INSTANCE");
        field.setAccessible(true);
        AppDatabase old = (AppDatabase) field.get(null);
        if (old != null) old.close();
        field.set(null, null);
    }

    private long seedMedia(String name, long modified) {
        Models.MediaItem m = new Models.MediaItem();
        m.name = name;
        m.uri = "content://tag-opt/" + name;
        m.dateModified = modified;
        m.dateTaken = modified;
        return db.upsertMedia(m);
    }

    private static void originalIndexes(SQLiteDatabase sql) {
        sql.execSQL("CREATE INDEX idx_media_tags_media ON media_tags(media_id)");
        sql.execSQL("CREATE INDEX IF NOT EXISTS idx_media_tags_tag ON media_tags(tag_id)");
    }

    private static long prefixCount(SQLiteDatabase sql) {
        return android.database.DatabaseUtils.longForQuery(sql,
                "SELECT count(*) FROM sqlite_master WHERE type='index' AND tbl_name='media_tags'"
                        +" AND name IN ('idx_media_tags_media','idx_media_tags_tag')",null);
    }

    @Test public void tagPrefixCleanupIsOptionalAtomicAndKeepsAllRelationships() {
        db=AppDatabase.get(ctx);
        long m=seedMedia("original.jpg",1000);
        long tag=db.createTag("保留标签");
        db.addTagToMedia(m,tag,"MANUAL",1.0);
        SQLiteDatabase sql=db.getWritableDatabase();
        assertEquals(1,prefixCount(sql));
        originalIndexes(sql);
        sql.beginTransaction();
        try {
            LibrarySchema.retireMediaTagPrefix(sql);
            assertEquals(1,prefixCount(sql));
        } finally {
            sql.endTransaction(); // Simulate interruption before commit.
        }
        assertEquals(2,prefixCount(sql));
        LibrarySchema.retireMediaTagPrefix(sql);
        LibrarySchema.retireMediaTagPrefix(sql);
        assertEquals(1,prefixCount(sql));
        assertEquals(1,android.database.DatabaseUtils.longForQuery(sql,
                "SELECT count(*) FROM media_tags INDEXED BY idx_media_tags_tag WHERE tag_id="+tag,null));
        assertEquals(1,android.database.DatabaseUtils.longForQuery(sql,
                "SELECT count(*) FROM media_tags INDEXED BY idx_media_tags_tag_media"
                        +" WHERE tag_id="+tag+" AND media_id="+m+" AND source='MANUAL'",null));
        assertEquals(1,android.database.DatabaseUtils.longForQuery(sql,
                "SELECT tag_count FROM media WHERE id="+m,null));
        sql.execSQL("DELETE FROM tags WHERE id="+tag);
        assertEquals(0,android.database.DatabaseUtils.longForQuery(sql,
                "SELECT tag_count FROM media WHERE id="+m,null));
        try (Cursor c=sql.rawQuery("PRAGMA foreign_key_check",null)) { assertFalse(c.moveToFirst()); }
    }

    @Test public void tagPrefixCleanupRejectsPartialOrCustomSchemas() {
        try(SQLiteDatabase sql=SQLiteDatabase.create(null)) {
            sql.execSQL("CREATE TABLE media_tags(media_id INTEGER,tag_id INTEGER, PRIMARY KEY(tag_id,media_id))");
            originalIndexes(sql);
            sql.execSQL("CREATE INDEX idx_media_tags_tag_media ON media_tags(tag_id,media_id)");
            LibrarySchema.retireMediaTagPrefix(sql);
            assertEquals(2,prefixCount(sql));
        }
        db=AppDatabase.get(ctx);
        SQLiteDatabase sql=db.getWritableDatabase();
        originalIndexes(sql);
        sql.execSQL("DROP INDEX idx_media_tags_tag_media");
        LibrarySchema.retireMediaTagPrefix(sql);
        assertEquals(2,prefixCount(sql));
        sql.execSQL("CREATE INDEX idx_media_tags_tag_media ON media_tags(tag_id,media_id) WHERE confirmed=1");
        LibrarySchema.retireMediaTagPrefix(sql);
        assertEquals(2,prefixCount(sql));
        sql.execSQL("DROP INDEX idx_media_tags_tag_media");
        sql.execSQL("CREATE INDEX idx_media_tags_tag_media ON media_tags(tag_id,media_id)");
        sql.execSQL("DROP INDEX idx_media_tags_media");
        sql.execSQL("CREATE INDEX idx_media_tags_media ON media_tags(media_id,confirmed)");
        LibrarySchema.retireMediaTagPrefix(sql);
        assertEquals(2,prefixCount(sql));
    }

    @Test
    public void upgradeFromV21ToV22CreatesTagStatsCacheAndMaintainsForeignKeys() throws Exception {
        // Create current DB, drop tag_stats_cache, downgrade version to 21, reopen -> upgrades to 22
        db = AppDatabase.get(ctx);
        long tag = db.createTag("迁移标签");
        long media = seedMedia("m1.png", 1000L);
        db.addTagToMedia(media, tag, "MANUAL", 1.0);
        SQLiteDatabase sql = db.getWritableDatabase();
        sql.execSQL("DROP TABLE IF EXISTS tag_stats_cache");
        sql.setVersion(21);
        db.close();
        resetDbSingleton();

        db = AppDatabase.get(ctx);
        sql = db.getWritableDatabase();
        assertEquals(AppDatabase.DB_VERSION, sql.getVersion());

        try (Cursor c = sql.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='tag_stats_cache'", null)) {
            assertTrue("tag_stats_cache must exist after v21->v22 upgrade", c.moveToFirst());
        }
        try (Cursor fk = sql.rawQuery("PRAGMA foreign_key_check", null)) {
            assertFalse("Foreign key check must pass after v21->v22 upgrade", fk.moveToFirst());
        }

        List<Models.Tag> rows = TagCatalog.readCatalog(db, TagGroups.ALL, false);
        assertEquals(1, rows.size());
        assertEquals(tag, rows.get(0).id);
        assertEquals(1, rows.get(0).count);

        // Cascade delete removes tag_stats_cache row
        db.deleteTag(tag);
        try (Cursor c = sql.rawQuery("SELECT COUNT(*) FROM tag_stats_cache WHERE tag_id=?",
                new String[]{Long.toString(tag)})) {
            assertTrue(c.moveToFirst());
            assertEquals(0, c.getInt(0));
        }
    }

    @Test
    public void tagStatsCacheStaysConsistentAcrossMediaTagAndCoverMutations() {
        db = AppDatabase.get(ctx);
        long tagA = db.createTag("角色A");
        long tagB = db.createTag("角色B");
        long m1 = seedMedia("a1.png", 1000L);
        long m2 = seedMedia("a2.png", 2000L);
        db.addTagToMedia(m1, tagA, "MANUAL", 1.0);
        db.addTagToMedia(m2, tagA, "MANUAL", 1.0);
        db.addTagToMedia(m1, tagB, "MANUAL", 1.0);

        // Cold load resolves MAX(media_id) covers immediately on first frame and warms tag_stats_cache
        List<Models.Tag> initial = TagCatalog.readCatalog(db, TagGroups.ALL, false);
        assertEquals(2, initial.size());
        Map<Long, Models.Tag> byId = new HashMap<>();
        for (Models.Tag t : initial) byId.put(t.id, t);
        assertEquals("content://tag-opt/a2.png", byId.get(tagA).coverUri);
        assertEquals("content://tag-opt/a1.png", byId.get(tagB).coverUri);
        TagCatalog.flushPendingCacheWrites();

        // Warm read returns cached covers without recomputing even after sort change
        ctx.getSharedPreferences("display", 0).edit()
                .putString("sort", "name")
                .putBoolean("sortAscending", true)
                .commit();
        TagCatalog.CatalogResult warm = TagCatalog.readCatalogFast(
                db, TagGroups.ALL, false, TagCatalogCache.snapshot(db), false);
        assertFalse(warm.stale);
        byId.clear();
        for (Models.Tag t : warm.rows) byId.put(t.id, t);
        assertEquals(2, byId.get(tagA).count);
        assertEquals("content://tag-opt/a2.png", byId.get(tagA).coverUri);

        // Adding a newer media to tagA preserves the sticky default cover (a2.png)
        long m3 = seedMedia("a3.png", 3000L);
        db.addTagToMedia(m3, tagA, "MANUAL", 1.0);
        List<Models.Tag> afterInsert = TagCatalog.readCatalog(db, TagGroups.ALL, false);
        byId.clear();
        for (Models.Tag t : afterInsert) byId.put(t.id, t);
        assertEquals(3, byId.get(tagA).count);
        assertEquals("Sticky default cover must survive new media addition",
                "content://tag-opt/a2.png", byId.get(tagA).coverUri);
        TagCatalog.flushPendingCacheWrites();

        // 1. Soft-delete m2 -> SWR detects stale library_rev and readCatalog falls back to surviving MAX(id) (a3.png)
        db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?", new Object[]{m2});
        TagCatalog.CatalogResult swr = TagCatalog.readCatalogFast(
                db, TagGroups.ALL, false, TagCatalogCache.snapshot(db), true);
        assertTrue("SWR read must detect stale library_rev after soft-delete", swr.stale);
        List<Models.Tag> afterDelete = TagCatalog.readCatalog(db, TagGroups.ALL, false);
        byId.clear();
        for (Models.Tag t : afterDelete) byId.put(t.id, t);
        assertEquals(2, byId.get(tagA).count);
        assertEquals("Deleting sticky cover must fall back immediately to surviving MAX(id)",
                "content://tag-opt/a3.png", byId.get(tagA).coverUri);
        TagCatalog.flushPendingCacheWrites();

        // 2. Restore m2 -> count returns to 3 while current sticky cover (a3.png) stays stable
        db.getWritableDatabase().execSQL("UPDATE media SET deleted=0 WHERE id=?", new Object[]{m2});
        List<Models.Tag> afterRestore = TagCatalog.readCatalog(db, TagGroups.ALL, false);
        byId.clear();
        for (Models.Tag t : afterRestore) byId.put(t.id, t);
        assertEquals(3, byId.get(tagA).count);
        assertEquals("content://tag-opt/a3.png", byId.get(tagA).coverUri);
        TagCatalog.flushPendingCacheWrites();

        // 3. Manual cover override -> overrides sticky cover and returns manual cover a1.png
        TagCatalog.cover(db, tagA, m1);
        assertEquals("content://tag-opt/a1.png",
                TagCatalog.resolveCoversBatch(db, Collections.singletonList(tagA)).get(tagA));

        // 4. resetCovers -> clears sticky cache and reverts to MAX(id) (a3.png)
        TagCatalog.resetCovers(db, Collections.singletonList(tagA));
        assertEquals("content://tag-opt/a3.png",
                TagCatalog.resolveCoversBatch(db, Collections.singletonList(tagA)).get(tagA));

        // 5. Remove tagB from m1 -> tagB drops from catalog (count = 0)
        db.removeTagFromMedia(m1, tagB);
        List<Models.Tag> afterUntag = TagCatalog.readCatalog(db, TagGroups.ALL, false);
        assertEquals(1, afterUntag.size());
        assertEquals(tagA, afterUntag.get(0).id);
    }

    @Test public void tagStatsIgnoreRatingFavoriteAndAlbumEditsButTrackMembershipAndUri() throws Exception {
        db = AppDatabase.get(ctx);
        SQLiteDatabase sql = db.getWritableDatabase();
        long tag = db.createTag("人物");
        long album = db.createAlbum("收藏集", null, false, null);
        long a = seedMedia("a.png", 1), b = seedMedia("b.png", 2);
        db.addTagToMedia(a, tag, "MANUAL", 1);
        var snap = TagCatalogCache.snapshot(db);
        var first = TagCatalog.readCatalogFast(db, TagGroups.ALL, true, snap, false);
        TagCatalog.flushPendingCacheWrites();
        long before = LibrarySchema.readLibraryRevision(sql);
        db.setRating(a, 4);
        db.setFavorite(a, true);
        db.addToAlbum(album, List.of(a, b));
        assertTrue(LibrarySchema.readLibraryRevision(sql) > before);
        var warm = TagCatalog.readCatalogFast(db, TagGroups.ALL, true, snap, true);
        assertEquals(first.libraryRev, warm.libraryRev);
        assertFalse(warm.stale);
        assertEquals(2, warm.rows.size()); // 人物 + 无标签
        assertEquals("content://tag-opt/a.png", warm.rows.get(0).coverUri);

        BulkMetadataEdit.tags(db, List.of(b), List.of(tag), List.of(), null);
        var changed = TagCatalog.readCatalogFast(db, TagGroups.ALL, true, snap, false);
        assertTrue(changed.libraryRev > warm.libraryRev);
        assertEquals(1, changed.rows.size());
        assertEquals(2, changed.rows.get(0).count);
        TagCatalog.flushPendingCacheWrites();
        sql.execSQL("UPDATE media SET uri='content://tag-opt/moved.png' WHERE id=?", new Object[]{a});
        assertEquals("content://tag-opt/moved.png", TagCatalog.readCatalog(db, TagGroups.ALL, true).get(0).coverUri);
        TagCatalog.flushPendingCacheWrites();

        sql.beginTransaction();
        try {
            sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            sql.execSQL("DELETE FROM media_tags WHERE media_id=?", new Object[]{a});
            SidecarManager.endImport(sql, true);
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
        var imported = TagCatalog.readCatalog(db, TagGroups.ALL, true);
        assertEquals(2, imported.size());
        assertEquals(1, imported.get(0).count);
        assertEquals("content://tag-opt/b.png", imported.get(0).coverUri);
        assertEquals("content://tag-opt/moved.png", imported.get(1).coverUri);
        TagCatalog.flushPendingCacheWrites();
    }

    @Test public void coverWriteCannotPromoteLegacyGlobalRevisionIntoTagStats() {
        db = AppDatabase.get(ctx);
        SQLiteDatabase sql = db.getWritableDatabase();
        long tag = db.createTag("旧统计");
        long media = seedMedia("only.png", 1);
        db.addTagToMedia(media, tag, "MANUAL", 1);
        db.setRating(media, 4);
        long revision = CatalogRevision.read(sql).forMask(CatalogRevision.TAGS);
        sql.execSQL("INSERT OR REPLACE INTO tag_stats_cache(tag_id,media_count,library_rev,sort_key)"
                + " VALUES(?,42,?,'sticky_visible_v2')", new Object[]{tag, revision});
        assertEquals("content://tag-opt/only.png", TagCatalog.resolveCoversBatch(db, List.of(tag)).get(tag));
        TagCatalog.flushPendingCacheWrites();
        var rows = TagCatalog.readCatalog(db, TagGroups.ALL, false);
        assertEquals(1, rows.get(0).count);
        TagCatalog.flushPendingCacheWrites();
    }

    @Test public void batchFallbackSelectsHighestVisibleMemberForEachRequestedTag() {
        db = AppDatabase.get(ctx);
        SQLiteDatabase sql = db.getWritableDatabase();
        long mixed = db.createTag("mixed"), missing = db.createTag("unavailable"), other = db.createTag("other");
        long oldest = seedMedia("oldest.png", 900L);
        long visible = seedMedia("visible.png", 100L);
        db.addTagToMedia(oldest, mixed, "MANUAL", 1);
        db.addTagToMedia(visible, mixed, "MANUAL", 1);
        db.addTagToMedia(oldest, other, "MANUAL", 1);
        for (String flag : List.of("deleted", "offline", "excluded")) {
            long id = seedMedia(flag + ".png", 1000L);
            db.addTagToMedia(id, mixed, "MANUAL", 1);
            db.addTagToMedia(id, missing, "MANUAL", 1);
            sql.execSQL("UPDATE media SET " + flag + "=1 WHERE id=?", new Object[]{id});
        }
        try {
            List<Long> ids = List.of(mixed, missing, other, mixed);
            Map<Long, String> expected = Map.of(mixed, "content://tag-opt/visible.png", other, "content://tag-opt/oldest.png");
            assertEquals(expected, TagCatalog.resolveCoversBatch(db, ids));
            // Upgraded libraries missing the optional compound index must still resolve covers.
            TagCatalog.flushPendingCacheWrites();
            sql.execSQL("DROP INDEX idx_media_tags_tag_media");
            assertEquals(expected, TagCatalog.resolveCoversBatch(db, ids));
        } finally {
            TagCatalog.flushPendingCacheWrites();
        }
    }

    @Test
    public void tagCoversNeverRevealHiddenOrPendingImagesThroughCachedCountsOrSearch() {
        db = AppDatabase.get(ctx);
        SQLiteDatabase sql = db.getWritableDatabase();
        long visible = seedMedia("public.png", 100L);
        long privateId = seedMedia("private.png", 200L);
        long both = db.createTag("shared");
        long privateOnly = db.createTag("private");
        db.addTagToMedia(visible, both, "MANUAL", 1);
        db.addTagToMedia(privateId, both, "MANUAL", 1);
        db.addTagToMedia(privateId, privateOnly, "MANUAL", 1);
        boolean original = HiddenPrefs.showHiddenInApp();
        if (original) HiddenRepository.toggleInAppVisibility();
        try {
            TagCatalog.cover(db, both, privateId);
            assertEquals(2, TagCatalog.readCatalog(db, TagGroups.ALL, false).size());
            TagCatalog.flushPendingCacheWrites();
            sql.execSQL("UPDATE media SET hidden=1 WHERE id=?", new Object[]{privateId});
            TagCatalog.CatalogResult immediate = TagCatalog.readCatalogFast(db, TagGroups.ALL, false,
                    TagCatalogCache.snapshot(db), true);
            for (Models.Tag tag : immediate.rows) assertNotEquals("content://tag-opt/private.png", tag.coverUri);
            assertVisibleTag(both, privateOnly);
            TagCatalog.flushPendingCacheWrites();

            HiddenRepository.toggleInAppVisibility();
            assertEquals(2, TagCatalog.readCatalog(db, TagGroups.ALL, false).size());
            assertEquals("content://tag-opt/private.png",
                    TagCatalog.resolveCoversBatch(db, List.of(both)).get(both));
            TagCatalog.flushPendingCacheWrites();
            HiddenRepository.toggleInAppVisibility();
            assertVisibleTag(both, privateOnly);

            sql.execSQL("UPDATE media SET hidden=0 WHERE id=?", new Object[]{privateId});
            sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,"
                    + "hidden_path,hidden_sidecar_path,volume_key,hidden_at,state,image_key)"
                    + " VALUES(?,'uri','path','dir','name','hidden','sidecar','primary',0,0,'key')",
                    new Object[]{privateId});
            assertVisibleTag(both, privateOnly);
            sql.execSQL("DELETE FROM hidden_records WHERE media_id=?", new Object[]{privateId});
            assertEquals("content://tag-opt/private.png",
                    TagCatalog.resolveCoversBatch(db, List.of(both)).get(both));
        } finally {
            if (HiddenPrefs.showHiddenInApp() != original) HiddenRepository.toggleInAppVisibility();
            TagCatalog.flushPendingCacheWrites();
        }
    }

    private void assertVisibleTag(long both, long privateOnly) {
        String uri = "content://tag-opt/public.png";
        List<Models.Tag> catalog = TagCatalog.readCatalog(db, TagGroups.ALL, false);
        assertEquals(1, catalog.size());
        assertEquals(both, catalog.get(0).id);
        assertEquals(1, catalog.get(0).count);
        assertEquals(uri, catalog.get(0).coverUri);
        assertEquals(Map.of(both, uri), TagCatalog.resolveCoversBatch(db, List.of(both, privateOnly)));
        assertEquals(uri, TagCatalog.coverUri(db, both, TagCatalog.coverProjection(db)));
        assertTrue(TagCatalog.load(db, TagGroups.ALL, "private", "name", true, false).isEmpty());
    }

    @Test
    public void untaggedCountAndCoverFollowVisibilityAndPendingChanges() {
        db = AppDatabase.get(ctx);
        SQLiteDatabase sql = db.getWritableDatabase();
        long visible = seedMedia("visible.png", 100L);
        long hidden = seedMedia("hidden.png", 200L);
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=?", new Object[]{hidden});
        boolean original = HiddenPrefs.showHiddenInApp();
        try {
            if (original) HiddenRepository.toggleInAppVisibility();
            assertUntagged(1, "visible.png");
            assertUntagged(1, "visible.png");
            HiddenRepository.toggleInAppVisibility();
            assertUntagged(2, "hidden.png");
            sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,"
                    + "hidden_path,hidden_sidecar_path,volume_key,hidden_at,state,image_key)"
                    + " VALUES(?,'uri','path','dir','name','hidden','sidecar','primary',0,2,'key')",
                    new Object[]{hidden});
            assertUntagged(1, "visible.png");
            sql.execSQL("UPDATE hidden_records SET state=1 WHERE media_id=?", new Object[]{hidden});
            assertUntagged(2, "hidden.png");
            HiddenRepository.toggleInAppVisibility();
            assertUntagged(1, "visible.png");
            db.addTagToMedia(visible, db.createTag("普通"), "MANUAL", 1.0);
            List<Models.Tag> rows = TagCatalog.readCatalog(db, TagGroups.ALL, true);
            assertEquals(1, rows.size());
            assertEquals("普通", rows.get(0).name);
        } finally {
            if (original != HiddenPrefs.showHiddenInApp()) HiddenRepository.toggleInAppVisibility();
        }
    }

    private void assertUntagged(int count, String name) {
        List<Models.Tag> rows = TagCatalog.readCatalog(db, TagGroups.ALL, true);
        assertEquals(1, rows.size());
        assertEquals(0L, rows.get(0).id);
        assertEquals(count, rows.get(0).count);
        assertEquals("content://tag-opt/" + name, rows.get(0).coverUri);
        assertEquals(rows.get(0).coverUri, TagCatalog.untaggedLatestCover(db));
    }

    @Test
    public void nameOnlyPickerKeepsGroupAliasEscapingAndLimitWithoutMediaCounts() {
        db = AppDatabase.get(ctx);
        TagGroups groups = new TagGroups(db);
        long group = groups.create("作品");
        long a = db.createTag("Alpha");
        long b = db.createTag("beta");
        db.createTag("gamma");
        groups.setMembers(group, Arrays.asList(a, b));
        db.getWritableDatabase().execSQL("INSERT INTO tag_aliases(alias,tag_id) VALUES('alias_11%',?)",
                new Object[]{b});
        for (long filter : new long[]{TagGroups.ALL, TagGroups.UNGROUPED, group}) {
            for (String needle : new String[]{"", "a", "_", "11%", "alias", "missing"}) {
                for (int limit : new int[]{1, 200}) {
                    List<TagGroups.TagMatch> expected = new ArrayList<>();
                    for (Models.Tag row : groups.tags(filter, needle, limit))
                        expected.add(new TagGroups.TagMatch(row.id,row.name));
                    assertEquals(expected, groups.matchingTags(filter, needle, limit));
                }
            }
        }
    }

    private static void drainTagPicker() throws Exception {
        TaskUi.interactionWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void singleTagPickerRejectsOldClicksAndKeepsTheCanonicalIdAfterAliasSearch() throws Exception {
        db=AppDatabase.get(ctx);
        long previous=db.createTag("Alpha");
        long chosen=db.createTag("蓝发");
        db.getWritableDatabase().execSQL("INSERT INTO tag_aliases(alias,tag_id) VALUES('blue_hair',?)",
                new Object[]{chosen});
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=host.get();
            Ui.prepare(a);
            List<TagGroups.TagMatch> accepted=new ArrayList<>();
            var dialog=TagPicker.chooseId(a,chosen,(id,name)->accepted.add(new TagGroups.TagMatch(id,name)));
            drainTagPicker();
            android.widget.ListView list=dialog.findViewById(android.R.id.list);
            android.widget.EditText search=dialog.findViewById(android.R.id.edit);
            assertEquals(android.view.Gravity.CENTER,dialog.getWindow().getAttributes().gravity);
            assertTrue(list.getAdapter().hasStableIds());
            assertEquals(previous,list.getItemIdAtPosition(0));
            assertEquals(chosen,list.getItemIdAtPosition(1));
            assertTrue(list.getAdapter().getView(1,null,list).isActivated());
            search.setText("no matches");
            search.setText("blue_");
            list.performItemClick(null,0,previous);
            assertTrue(accepted.isEmpty());
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(125));
            drainTagPicker();
            assertEquals(1,list.getCount());
            assertEquals(chosen,list.getItemIdAtPosition(0));
            list.performItemClick(null,0,previous);
            assertTrue(accepted.isEmpty());
            list.performItemClick(null,0,chosen);
            assertEquals(List.of(new TagGroups.TagMatch(chosen,"蓝发")),accepted);
            assertFalse(dialog.isShowing());

            List<String> names=new ArrayList<>();
            TagPicker.choose(a,names::add);
            drainTagPicker();
            var legacy=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            android.widget.ListView old=legacy.findViewById(android.R.id.list);
            old.performItemClick(null,0,old.getItemIdAtPosition(0));
            assertEquals(List.of("Alpha"),names);
        }
    }

    @Test public void fixedGroupVisibilityUsesIndexBoundsAndPreservesEmptyRows(){
        db=AppDatabase.get(ctx);
        SQLiteDatabase sql=db.getWritableDatabase();
        TagGroups groups=new TagGroups(db);
        long group=groups.create("Visibility"),tag=db.createTag("Linked"),empty=db.createTag("Empty");
        groups.setMembers(group,List.of(tag,empty));
        long a=seedMedia("a.jpg",1),b=seedMedia("b.jpg",2);
        for(long id:new long[]{a,b})db.addTagToMedia(id,tag,"MANUAL",1);
        String[] args={Long.toString(group)};
        StringBuilder plan=new StringBuilder();
        try(Cursor c=sql.rawQuery("EXPLAIN QUERY PLAN "+TagCatalog.groupStatsSql(false),args)){
            while(c.moveToNext())plan.append(c.getString(3)).append(' ');
        }
        System.out.println("TAG102 "+plan);
        assertTrue(plan.toString(),plan.toString().contains("COVERING INDEX idx_media_tags_tag_media"));
        assertTrue(plan.toString(),plan.toString().contains("COVERING INDEX idx_media_hidden_state"));
        assertFalse(plan.toString(),plan.toString().contains("TEMP B-TREE"));
        try(var fast=sql.compileStatement("SELECT "+TagCatalog.ALL_VISIBLE)){
            assertEquals(1,fast.simpleQueryForLong());
        }
        assertGroupStats(sql,args,tag,empty,false,2,b);
        for(String flag:List.of("deleted","excluded","offline","hidden")){
            sql.execSQL("UPDATE media SET "+flag+"=1 WHERE id="+b);
            assertGroupStats(sql,args,tag,empty,false,1,a);
            assertGroupStats(sql,args,tag,empty,true,flag.equals("hidden")?2:1,flag.equals("hidden")?b:a);
            sql.execSQL("UPDATE media SET "+flag+"=0 WHERE id="+b);
        }
        sql.execSQL("UPDATE media SET offline=NULL WHERE id="+b);
        assertGroupStats(sql,args,tag,empty,false,1,a);
        sql.execSQL("UPDATE media SET offline=0 WHERE id="+b);
        TagCatalog.cover(db,tag,b);
        assertEquals("content://tag-opt/b.jpg",TagCatalog.readCatalog(db,group,false).get(0).coverUri);
        TagCatalog.flushPendingCacheWrites();
        sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,"
                +"hidden_path,hidden_sidecar_path,volume_key,hidden_at,state,image_key)"
                +" VALUES(?,'uri','path','dir','name','hidden','sidecar','primary',0,0,'key')",new Object[]{b});
        for(int state:new int[]{0,2}){
            sql.execSQL("UPDATE hidden_records SET state=? WHERE media_id=?",new Object[]{state,b});
            assertGroupStats(sql,args,tag,empty,false,1,a);
            assertGroupStats(sql,args,tag,empty,true,1,a);
            var rows=TagCatalog.readCatalogFast(db,group,false,TagCatalogCache.snapshot(db),true).rows;
            assertEquals(1,rows.size());assertEquals(1,rows.get(0).count);
            assertEquals("content://tag-opt/a.jpg",rows.get(0).coverUri);
            TagCatalog.flushPendingCacheWrites();
        }
        sql.execSQL("DELETE FROM hidden_records WHERE media_id=?",new Object[]{b});
        var restored=TagCatalog.readCatalog(db,group,false);
        assertEquals(2,restored.get(0).count);
        assertEquals("content://tag-opt/b.jpg",restored.get(0).coverUri);
        TagCatalog.flushPendingCacheWrites();
        assertEquals(0,sql.compileStatement("SELECT media_count FROM tag_stats_cache WHERE tag_id="+empty).simpleQueryForLong());
        sql.execSQL("DROP INDEX idx_media_hidden_state");
        sql.execSQL("DROP INDEX idx_media_tags_tag_media");
        sql.execSQL("UPDATE media SET hidden=1 WHERE id="+b);
        assertGroupStats(sql,args,tag,empty,false,1,a);
        assertGroupStats(sql,args,tag,empty,true,2,b);
    }

    private void assertGroupStats(SQLiteDatabase sql,String[] args,long tag,long empty,boolean showHidden,int count,long latest){
        try(Cursor c=sql.rawQuery(TagCatalog.groupStatsSql(showHidden),args)){
            assertTrue(c.moveToFirst());assertEquals(tag,c.getLong(0));
            assertEquals(count,c.getInt(1));assertEquals(latest,c.getLong(2));
            assertTrue(c.moveToNext());assertEquals(empty,c.getLong(0));
            assertEquals(0,c.getInt(1));assertTrue(c.isNull(2));assertFalse(c.moveToNext());
        }
    }

    @Test
    public void ctePushdownMatchesAllGroupAndUngroupedScopesAndCategoryOrderUsesCache() {
        db = AppDatabase.get(ctx);
        TagGroups groups = new TagGroups(db);
        long g1 = groups.create("作品");
        long t1 = db.createTag("组内甲");
        long t2 = db.createTag("组内乙");
        long t3 = db.createTag("未分组丙");
        groups.setMembers(g1, Arrays.asList(t1, t2));
        long m1 = seedMedia("g1.png", 1000L);
        db.addTagToMedia(m1, t1, "MANUAL", 1.0);
        db.addTagToMedia(m1, t2, "MANUAL", 1.0);
        db.addTagToMedia(m1, t3, "MANUAL", 1.0);

        List<Models.Tag> inGroup = TagCatalog.readCatalog(db, g1, false);
        assertEquals(2, inGroup.size());
        Set<Long> inGroupIds = new HashSet<>();
        for (Models.Tag t : inGroup) {
            inGroupIds.add(t.id);
            assertEquals("作品", t.groupNames);
        }
        assertEquals(new HashSet<>(Arrays.asList(t1, t2)), inGroupIds);

        List<Models.Tag> ungrouped = TagCatalog.readCatalog(db, TagGroups.UNGROUPED, false);
        assertEquals(1, ungrouped.size());
        assertEquals(t3, ungrouped.get(0).id);
        assertNull(ungrouped.get(0).groupNames);

        // CategoryOrderEditor.load picks up covers already persisted in tag_stats_cache during readCatalog
        TagCatalog.flushPendingCacheWrites();
        Map<Long, Models.MediaItem> covers = new HashMap<>();
        Map<Long, String> keys = new HashMap<>();
        List<Long> defaults = new ArrayList<>();
        List<Long> order = CategoryOrderEditor.load(db, "tag", g1, covers, keys, defaults);
        assertEquals(2, order.size());
        assertEquals("content://tag-opt/g1.png", covers.get(t1).uri);
        assertEquals("content://tag-opt/g1.png", covers.get(t2).uri);
    }

    @Test
    public void tagSearchIndexIncrementalNarrowingAndRelevanceRanking() {
        db = AppDatabase.get(ctx);
        long exact = db.createTag("blue");
        long prefix = db.createTag("blue_hair");
        long contains = db.createTag("sky_blue_dress");
        long aliasHit = db.createTag("蓝发");
        db.getWritableDatabase().execSQL("INSERT INTO tag_aliases(alias,tag_id) VALUES('blue_alias',?)",
                new Object[]{aliasHit});
        TagSearchIndex.bumpRevision(db.getWritableDatabase());

        SQLiteDatabase sql = db.getReadableDatabase();
        TagSearchIndex.Snapshot snap = TagSearchIndex.snapshot(sql);
        assertSame(snap, TagSearchIndex.peekIfValid(sql));

        TagSearchIndex.SearchResult r1 = TagSearchIndex.search(snap, "b", null);
        TagSearchIndex.SearchResult r2 = TagSearchIndex.search(snap, "bl", r1);
        TagSearchIndex.SearchResult r3 = TagSearchIndex.search(snap, "blue", r2);
        assertEquals(4, r3.size());
        assertEquals(TagSearchIndex.RANK_EXACT, r3.rankOf(exact));
        assertEquals(TagSearchIndex.RANK_PREFIX, r3.rankOf(prefix));
        assertEquals(TagSearchIndex.RANK_PREFIX, r3.rankOf(aliasHit));
        assertEquals(TagSearchIndex.RANK_CONTAINS, r3.rankOf(contains));

        TagSearchIndex.SearchResult r4 = TagSearchIndex.search(snap, "blue_", r3);
        assertEquals(3, r4.size());
        assertFalse(r4.contains(exact));
        assertTrue(r4.contains(prefix));
        assertTrue(r4.contains(contains));
        assertTrue(r4.contains(aliasHit));

        // Invalidating in-process drops peekIfValid immediately
        TagSearchIndex.invalidate();
        assertNull(TagSearchIndex.peekIfValid(sql));
    }

    @Test
    public void tagGroupEditorSearchesRealtimeAndTogglesWithoutRemeasuring() {
        db = AppDatabase.get(ctx);
        TagGroups groups = new TagGroups(db);
        long g = groups.create("测试组");
        long exact = db.createTag("miku");
        long prefix = db.createTag("miku_append");
        long other = db.createTag("sakura");
        groups.setMembers(g, Collections.singletonList(exact));

        try (var host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = host.get();
            Ui.prepare(a);
            TagGroupEditor editor = new TagGroupEditor(a, g, new TagGroupEditor.Data(db, g), id -> {});
            assertEquals(Collections.singleton(exact), editor.selected);

            // Toggle chip updates cached row and selection count in O(1)
            editor.toggleChip(prefix);
            assertTrue(editor.selected.contains(prefix));
            assertEquals("固定标签：2", editor.count.getText().toString());
            boolean foundSelectedPrefix = false;
            for (TagChipAdapter.Row row : editor.adapter.rows) {
                if (row.header != null) continue;
                for (TagChipAdapter.Chip c : row.chips) {
                    if (c.id == prefix) {
                        assertEquals(TagDraft.ALL, c.state);
                        foundSelectedPrefix = true;
                    }
                }
            }
            assertTrue(foundSelectedPrefix);

            // Real-time search filters down to miku / miku_append with exact first
            editor.search.setText("miku");
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100));
            List<Long> visibleIds = new ArrayList<>();
            for (TagChipAdapter.Row row : editor.adapter.rows) {
                if (row.header != null) continue;
                for (TagChipAdapter.Chip c : row.chips) visibleIds.add(c.id);
            }
            assertEquals(Arrays.asList(exact, prefix), visibleIds);
            assertFalse(visibleIds.contains(other));

            // Clearing search immediately restores full list
            editor.search.setText("");
            visibleIds.clear();
            for (TagChipAdapter.Row row : editor.adapter.rows) {
                if (row.header != null) continue;
                for (TagChipAdapter.Chip c : row.chips) visibleIds.add(c.id);
            }
            assertEquals(3, visibleIds.size());
        }
    }
}
