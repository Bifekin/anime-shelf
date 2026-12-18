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

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class GlobalSearchTest {
    private Context context;
    private AppDatabase db;

    @Before
    public void setUp() throws Exception {
        context = RuntimeEnvironment.getApplication();
        java.lang.reflect.Field singleton = AppDatabase.class.getDeclaredField("INSTANCE");
        singleton.setAccessible(true);
        AppDatabase prev = (AppDatabase) singleton.get(null);
        if (prev != null) prev.close();
        singleton.set(null, null);
        context.deleteDatabase("anime_shelf.db");
        db = AppDatabase.get(context);
    }

    @Test public void optionalFtsProbeKeepsChineseBigramsAndProviderSpecificFallback() {
        var sql=db.getWritableDatabase();
        GlobalSearch.ensure(sql);
        if(!GlobalSearch.canProbeFts5(sql)) assertFalse(GlobalSearch.hasFts5(sql));
        try(Cursor indexes=sql.rawQuery("PRAGMA index_info(idx_bigrams_media)",null)) {
            assertTrue(indexes.moveToFirst());
            assertEquals("media_id",indexes.getString(2));
        }
    }

    @After
    public void tearDown() throws Exception {
        if (db != null) db.close();
        java.lang.reflect.Field singleton = AppDatabase.class.getDeclaredField("INSTANCE");
        singleton.setAccessible(true);
        singleton.set(null, null);
    }

    private long addMedia(String name, String folder) {
        Models.MediaItem item = new Models.MediaItem();
        item.uri = "content://global-search-test/" + folder + "/" + name;
        item.name = name;
        item.relativePath = folder;
        item.volume = "primary";
        item.dateAdded = 1_700_000_000_000L;
        item.dateModified = 1_700_000_000_000L;
        return db.upsertMedia(item);
    }

    @Test
    public void galleryTextSearchMatchesFilenamePathTagAndAliasAndWiresFts5() {
        long byName = addMedia("sakura_miku_2026.png", "Pictures/General/");
        long byPath = addMedia("portrait_01.png", "Pictures/SakuraEvent/");
        long byTag = addMedia("plain_02.png", "Pictures/General/");
        long byAlias = addMedia("plain_03.png", "Pictures/General/");
        long unrelated = addMedia("other_04.png", "Pictures/Other/");

        long sakuraTag = db.createTag("sakura_blossom");
        db.addTagToMedia(byTag, sakuraTag, "MANUAL", 1);

        long renamedTag = db.createTag("sakura_old_alias");
        db.addTagToMedia(byAlias, renamedTag, "MANUAL", 1);
        assertTrue(db.renameTag(renamedTag, "cherry_new"));

        LibraryQuery q = new LibraryQuery();
        q.text = "sakura";
        List<Long> matched = q.ids(db);
        assertEquals(new HashSet<>(Arrays.asList(byName, byPath, byTag, byAlias)), new HashSet<>(matched));
        assertFalse(matched.contains(unrelated));

        // Verify FTS5 SQL generation always uses media_fts for >=3 char text queries
        String ftsTerm = GlobalSearch.ftsTrigramQuery("sakura");
        assertEquals("\"sakura\"", ftsTerm);
        SmartRule.Sql ftsSql = LibraryQuery.textFilterSql("sakura", ftsTerm);
        assertTrue("FTS text clause must reference media_fts MATCH",
                ftsSql.where.contains("media_fts MATCH ?"));
        assertFalse("FTS text clause must not use nested correlated EXISTS",
                ftsSql.where.contains("EXISTS("));

        // When the runtime SQLite supports FTS5 trigram, verify EXPLAIN QUERY PLAN uses media_fts
        SQLiteDatabase sql = db.getReadableDatabase();
        if (GlobalSearch.hasFts5(sql)) {
            SmartRule.Sql where = q.where(db);
            assertTrue("where(db) must wire media_fts when FTS5 is available: " + where.where,
                    where.where.contains("media_fts"));
            StringBuilder plan = new StringBuilder();
            try (Cursor c = sql.rawQuery(
                    "EXPLAIN QUERY PLAN SELECT m.id FROM media m WHERE " + where.where,
                    where.args.toArray(new String[0]))) {
                while (c.moveToNext()) {
                    plan.append(c.getString(c.getColumnCount() - 1)).append('\n');
                }
            }
            assertTrue("EXPLAIN QUERY PLAN must hit media_fts, got:\n" + plan,
                    plan.toString().toLowerCase(Locale.ROOT).contains("media_fts"));
        }
    }

    @Test
    public void galleryTextSearchEscapesWildcardsAndHandlesShortTerms() {
        long percent = addMedia("rate_100%_final.png", "Pictures/");
        long other = addMedia("rate_1000_final.png", "Pictures/");

        LibraryQuery escaped = new LibraryQuery();
        escaped.text = "100%";
        assertEquals(Collections.singletonList(percent), escaped.ids(db));
        assertFalse(escaped.ids(db).contains(other));

        long cjk = addMedia("初音未来壁纸.png", "Pictures/");
        LibraryQuery twoChar = new LibraryQuery();
        twoChar.text = "初音";
        assertEquals(Collections.singletonList(cjk), twoChar.ids(db));
    }

    @Test
    public void globalSearchSkipsBlankTermsAndMatchesTagAliasesWithoutCorrelatedExists() {
        long tagged = addMedia("art.png", "Pictures/");
        long tag = db.createTag("hatsune_legacy");
        db.addTagToMedia(tagged, tag, "MANUAL", 1);
        assertTrue(db.renameTag(tag, "miku_current"));

        assertTrue(GlobalSearch.summaries(db, "   ").isEmpty());
        assertEquals(0, GlobalSearch.snapshot(db, "   ", EnumSet.allOf(GlobalSearch.Category.class)).count(db));

        Map<GlobalSearch.Category, Integer> found = GlobalSearch.summaries(db, "hatsune");
        assertEquals(Integer.valueOf(1), found.get(GlobalSearch.Category.TAGS));
        assertEquals(Collections.singletonList(tagged),
                GlobalSearch.snapshot(db, "hatsune", EnumSet.of(GlobalSearch.Category.TAGS)).ids(db));
    }

    @Test
    public void twoCharacterSearchUsesRowIdsBeforeSortingAndFolding() throws Exception {
        long byName=addMedia("星空.png","Sky/");
        long byTag=addMedia("night.jpg","Sky/");
        long excluded=addMedia("星空.jpg","Other/");
        db.addTagToMedia(byTag,"星空","MANUAL",1);
        db.getWritableDatabase().execSQL("UPDATE media SET excluded=1 WHERE id=?",new Object[]{excluded});
        new StackRepository(db).group(List.of(byName,byTag),null);
        LibraryQuery query=new LibraryQuery();
        query.text="星空";
        assertEquals(java.util.Set.of(byName,byTag),new HashSet<>(query.ids(db)));
        var source=query.browse(db);
        StringBuilder plan=new StringBuilder();
        try(Cursor rows=db.getReadableDatabase().rawQuery(
                "EXPLAIN QUERY PLAN "+source.select("m.id")+" ORDER BY "+query.order(),
                source.args().toArray(new String[0]))){
            while(rows.moveToNext())plan.append(rows.getString(rows.getColumnCount()-1)).append('\n');
        }
        assertTrue(plan.toString(),plan.toString().contains("media_bigrams"));
        assertTrue(plan.toString(),plan.toString().contains(" m USING INTEGER PRIMARY KEY"));
        query.foldStacks=true;
        assertEquals(1,query.count(db));
        assertEquals(2,query.page(db,0,8).get(0).stackVisibleCount);
        query.text="";
        query.filename="星空";
        assertEquals(List.of(byName),query.ids(db));
        LibraryQuery snapshot=GlobalSearch.snapshot(db,"星空",
                EnumSet.of(GlobalSearch.Category.FILES,GlobalSearch.Category.TAGS));
        assertEquals(java.util.Set.of(byName,byTag),new HashSet<>(snapshot.ids(db)));
    }

    @Test
    public void twoCharCjkBigramsAndTagIndexStayConsistentAcrossRenamesAndDeletes() {
        long m1 = addMedia("原神_刻晴.png", "Pictures/角色/");
        long m2 = addMedia("plain_01.png", "Pictures/角色/");
        long tagId = db.createTag("白毛");
        db.addTagToMedia(m2, tagId, "MANUAL", 1);

        assertEquals(Integer.valueOf(1), GlobalSearch.summaries(db, "原神").get(GlobalSearch.Category.FILES));
        assertEquals(Integer.valueOf(1), GlobalSearch.summaries(db, "白毛").get(GlobalSearch.Category.TAGS));

        // Rename media filename via raw SQL and verify dirty trigger refreshes media_bigrams
        db.getWritableDatabase().execSQL("UPDATE media SET name='初音_壁纸.png' WHERE id=?", new Object[]{m1});
        assertNull(GlobalSearch.summaries(db, "原神").get(GlobalSearch.Category.FILES));
        assertEquals(Integer.valueOf(1), GlobalSearch.summaries(db, "初音").get(GlobalSearch.Category.FILES));

        // Rename tag -> old name becomes alias; both old alias and new name must hit in-memory TagSearchIndex
        assertTrue(db.renameTag(tagId, "银发"));
        assertEquals(Integer.valueOf(1), GlobalSearch.summaries(db, "白毛").get(GlobalSearch.Category.TAGS));
        assertEquals(Integer.valueOf(1), GlobalSearch.summaries(db, "银发").get(GlobalSearch.Category.TAGS));

        // Delete tag -> TagSearchIndex invalidates automatically
        db.deleteTag(tagId);
        assertNull(GlobalSearch.summaries(db, "银发").get(GlobalSearch.Category.TAGS));
        assertNull(GlobalSearch.summaries(db, "白毛").get(GlobalSearch.Category.TAGS));
    }
}
