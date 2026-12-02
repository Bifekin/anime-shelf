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
}
