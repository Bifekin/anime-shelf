package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Looper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34}, qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class TagBatchPerformanceTest {
    private LibraryDatabaseTest fixture;

    @Before
    public void setup() throws Exception {
        fixture = new LibraryDatabaseTest();
        fixture.setup();
        fixture.context.getSharedPreferences("display", 0).edit().clear().commit();
    }

    private void drain() throws Exception {
        for (int i = 0; i < 3; i++) {
            TaskUi.interactionWorker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            TaskUi.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }

    private long readSettingLong(SQLiteDatabase sql, String key) {
        try (Cursor c = sql.rawQuery("SELECT value FROM library_settings WHERE [key]=?", new String[]{key})) {
            assertTrue("Missing library_settings key: " + key, c.moveToFirst());
            return Long.parseLong(c.getString(0));
        }
    }

    private int scalarInt(SQLiteDatabase sql, String query, String... args) {
        try (Cursor c = sql.rawQuery(query, args)) {
            assertTrue(c.moveToFirst());
            return c.getInt(0);
        }
    }

    private String scalarString(SQLiteDatabase sql, String query, String... args) {
        try (Cursor c = sql.rawQuery(query, args)) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    @Test
    public void bulkDelete200TagsUpdatesCountsSidecarAndRevisionsOnce() throws Exception {
        SQLiteDatabase sql = fixture.db.getWritableDatabase();
        AutoTagStore.install(sql);
        AssistRecommendationCache.install(sql);

        List<Models.MediaItem> images = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            images.add(fixture.media("del_" + i + ".jpg"));
        }
        long keptTag = fixture.db.createTag("keep_me");
        for (int i = 0; i < 4; i++) {
            fixture.db.addTagToMedia(images.get(i).id, keptTag, "MANUAL", 1);
        }

        List<Long> toDelete = new ArrayList<>(200);
        for (int i = 0; i < 200; i++) {
            long tid = fixture.db.createTag("bulk_del_" + i);
            toDelete.add(tid);
            // Overlap multiple deleted tags onto the same media items
            fixture.db.addTagToMedia(images.get(i % images.size()).id, tid, "MANUAL", 1);
            fixture.db.addTagToMedia(images.get((i + 3) % images.size()).id, tid, "MANUAL", 1);
        }

        // Normalize sidecar_jobs to SAVED with known revision and stale error
        sql.beginTransaction();
        try {
            for (Models.MediaItem m : images) {
                sql.execSQL("INSERT OR REPLACE INTO sidecar_jobs(media_id,revision,status,error) VALUES(?,5,'SAVED','stale')",
                        new Object[]{m.id});
            }
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }

        long libRevBefore = LibrarySchema.readLibraryRevision(sql);
        long tagIdxBefore = readSettingLong(sql, "tag_index_rev");
        String assistBefore = AssistRecommendationCache.revision(sql);

        int deleted = new TagGroups(fixture.db).deleteTags(toDelete);
        assertEquals(200, deleted);

        // Deleted tags & media_tags completely removed
        assertEquals(1, scalarInt(sql, "SELECT COUNT(*) FROM tags"));
        assertEquals(4, scalarInt(sql, "SELECT COUNT(*) FROM media_tags"));

        // media.tag_count accurately decremented (1 for kept-tag media, 0 for others)
        for (int i = 0; i < images.size(); i++) {
            int expectedCount = i < 4 ? 1 : 0;
            assertEquals(expectedCount, scalarInt(sql, "SELECT tag_count FROM media WHERE id=?",
                    Long.toString(images.get(i).id)));
        }

        // Deduplicated sidecar_jobs: each affected media incremented revision by EXACTLY 1 and cleared error
        for (Models.MediaItem m : images) {
            try (Cursor c = sql.rawQuery("SELECT revision,status,error FROM sidecar_jobs WHERE media_id=?",
                    new String[]{Long.toString(m.id)})) {
                assertTrue(c.moveToFirst());
                assertEquals(6, c.getInt(0));
                assertEquals("PENDING", c.getString(1));
                assertTrue(c.isNull(2));
            }
        }

        // Revisions bumped exactly once and guards cleanly restored
        assertEquals(libRevBefore + 1, LibrarySchema.readLibraryRevision(sql));
        assertEquals(tagIdxBefore + 1, readSettingLong(sql, "tag_index_rev"));
        assertNotEquals(assistBefore, AssistRecommendationCache.revision(sql));
        assertEquals("0", scalarString(sql, "SELECT value FROM library_settings WHERE [key]='sync_import'"));
        assertEquals(0, scalarInt(sql, "SELECT COUNT(*) FROM library_settings WHERE [key]='assist_rank_bulk_tags'"));
    }

    @Test
    public void bulkRenameSwapAndChainLeavesNoTempAliasesMarksSidecarOnceAndClearsError() throws Exception {
        SQLiteDatabase sql = fixture.db.getWritableDatabase();
        AutoTagStore.install(sql);
        AssistRecommendationCache.install(sql);

        Models.MediaItem img = fixture.media("swap_chain.png");
        long tA = fixture.db.addTagToMedia(img.id, "A", "MANUAL", 1);
        long tB = fixture.db.addTagToMedia(img.id, "B", "MANUAL", 1);
        long tC = fixture.db.addTagToMedia(img.id, "C", "MANUAL", 1);
        long tD = fixture.db.addTagToMedia(img.id, "D", "MANUAL", 1);

        sql.execSQL("INSERT OR REPLACE INTO sidecar_jobs(media_id,revision,status,error) VALUES(?,3,'FAILED','io error')",
                new Object[]{img.id});

        long libRevBefore = LibrarySchema.readLibraryRevision(sql);
        long tagIdxBefore = readSettingLong(sql, "tag_index_rev");
        String assistBefore = AssistRecommendationCache.revision(sql);

        // Swap A <-> B and chain C -> D -> E in a single atomic commit
        List<TagBatchRenameDialog.PreviewItem> items = Arrays.asList(
                new TagBatchRenameDialog.PreviewItem(tA, "A", "B", true, null),
                new TagBatchRenameDialog.PreviewItem(tB, "B", "A", true, null),
                new TagBatchRenameDialog.PreviewItem(tC, "C", "D", true, null),
                new TagBatchRenameDialog.PreviewItem(tD, "D", "E", true, null));

        assertEquals(4, TagBatchRenameDialog.commit(fixture.db, items));

        assertEquals("B", fixture.db.getTag(tA).name);
        assertEquals("A", fixture.db.getTag(tB).name);
        assertEquals("D", fixture.db.getTag(tC).name);
        assertEquals("E", fixture.db.getTag(tD).name);

        // No temporary \u0000tbr_ aliases leaked
        assertEquals(0, scalarInt(sql, "SELECT COUNT(*) FROM tag_aliases WHERE alias LIKE ?", "\u0000tbr_%"));
        // Old name "C" is preserved as alias for tC; names reused as canonical ("A","B","D") are NOT aliases
        assertEquals(tC, (long) scalarInt(sql, "SELECT tag_id FROM tag_aliases WHERE alias='C'"));
        assertEquals(0, scalarInt(sql, "SELECT COUNT(*) FROM tag_aliases WHERE alias IN('A','B','D')"));

        // Shared media item marked dirty ONCE with error cleared
        try (Cursor c = sql.rawQuery("SELECT revision,status,error FROM sidecar_jobs WHERE media_id=?",
                new String[]{Long.toString(img.id)})) {
            assertTrue(c.moveToFirst());
            assertEquals(4, c.getInt(0));
            assertEquals("PENDING", c.getString(1));
            assertTrue(c.isNull(2));
        }

        assertEquals(libRevBefore + 1, LibrarySchema.readLibraryRevision(sql));
        assertEquals(tagIdxBefore + 1, readSettingLong(sql, "tag_index_rev"));
        assertNotEquals(assistBefore, AssistRecommendationCache.revision(sql));
        assertEquals("0", scalarString(sql, "SELECT value FROM library_settings WHERE [key]='sync_import'"));
        assertEquals(0, scalarInt(sql, "SELECT COUNT(*) FROM library_settings WHERE [key]='assist_rank_bulk_tags'"));
    }

    @Test
    public void bulkRecolorPreservesAssistRecommendationCacheAndCreatesNoDirtySidecarJobs() throws Exception {
        SQLiteDatabase sql = fixture.db.getWritableDatabase();
        AutoTagStore.install(sql);
        AssistRecommendationCache.install(sql);

        Models.MediaItem img = fixture.media("color.jpg");
        List<Long> tagIds = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            tagIds.add(fixture.db.addTagToMedia(img.id, "color_tag_" + i, "MANUAL", 1));
        }
        sql.execSQL("INSERT OR REPLACE INTO sidecar_jobs(media_id,revision,status,error) VALUES(?,2,'SAVED',NULL)",
                new Object[]{img.id});

        String assistBefore = AssistRecommendationCache.revision(sql);
        int targetColor = 0xff336699;
        assertEquals(20, TagColors.saveBatch(fixture.db, tagIds, targetColor));
        // Second call with identical color skips unchanged rows
        assertEquals(0, TagColors.saveBatch(fixture.db, tagIds, targetColor));

        for (long id : tagIds) {
            assertEquals(targetColor, fixture.db.getTag(id).color);
        }
        // Assist recommendation cache stamp must remain untouched
        assertEquals(assistBefore, AssistRecommendationCache.revision(sql));
        // Sidecar job must remain SAVED with untouched revision
        assertEquals("SAVED", fixture.state(img.id));
        assertEquals(2, scalarInt(sql, "SELECT revision FROM sidecar_jobs WHERE media_id=?", Long.toString(img.id)));
    }

    @Test
    public void bulkAddToGroupAndIncrementalUiRefreshSkipFullReload() throws Exception {
        SQLiteDatabase sql = fixture.db.getWritableDatabase();
        AutoTagStore.install(sql);
        AssistRecommendationCache.install(sql);

        long t1 = fixture.db.createTag("Alpha");
        long t2 = fixture.db.createTag("Beta");
        long t3 = fixture.db.createTag("Gamma");
        long g1 = new TagGroups(fixture.db).create("角色");
        long g2 = new TagGroups(fixture.db).create("画师");

        String stamp0 = AssistRecommendationCache.revision(sql);
        int added = new TagGroups(fixture.db).changeMemberships(Arrays.asList(t1, t2, t3), Arrays.asList(g1, g2), true);
        assertEquals(6, added);
        String stamp1 = AssistRecommendationCache.revision(sql);
        assertNotEquals(stamp0, stamp1);

        // No-op membership call should not bump assist_rank_revision
        assertEquals(0, new TagGroups(fixture.db).changeMemberships(Arrays.asList(t1, t2, t3), Arrays.asList(g1, g2), true));
        assertEquals(stamp1, AssistRecommendationCache.revision(sql));

        try (ActivityController<TagManagementActivity> host =
                     Robolectric.buildActivity(TagManagementActivity.class).setup()) {
            TagManagementActivity activity = host.get();
            drain();
            assertEquals(3, activity.rows.size());
            int reloadsAfterOpen = activity.reloadCount;

            // 1. In-place color update skips full reload
            int newColor = 0xff112233;
            TagColors.saveBatch(fixture.db, Arrays.asList(t1, t2), newColor);
            activity.enterSelectionMode(t1);
            activity.toggleSelection(t2);
            activity.applyColorsLocally(Arrays.asList(t1, t2), newColor);
            drain();
            assertEquals(reloadsAfterOpen, activity.reloadCount);
            assertFalse(activity.selectionMode);
            Map<Long, TagManagementActivity.Row> byId = new HashMap<>();
            for (TagManagementActivity.Row r : activity.rows) byId.put(r.id, r);
            assertEquals(newColor, byId.get(t1).color);
            assertEquals(newColor, byId.get(t2).color);

            // 2. Batch add to group exits selection without reloading
            activity.enterSelectionMode(t1);
            activity.onBatchAddedToGroup();
            drain();
            assertEquals(reloadsAfterOpen, activity.reloadCount);
            assertFalse(activity.selectionMode);

            // 3. Incremental rename updates name and re-sorts without reloading
            List<TagBatchRenameDialog.PreviewItem> renames = Collections.singletonList(
                    new TagBatchRenameDialog.PreviewItem(t3, "Gamma", "00_First", true, null));
            TagBatchRenameDialog.commit(fixture.db, renames);
            activity.applyRenamesLocally(renames);
            drain();
            assertEquals(reloadsAfterOpen, activity.reloadCount);
            assertEquals(t3, activity.rows.get(0).id);
            assertEquals("00_First", activity.rows.get(0).name);

            // 4. Incremental deletion removes rows in-place without reloading
            new TagGroups(fixture.db).deleteTags(Collections.singleton(t2));
            activity.applyDeletionsLocally(Collections.singleton(t2), true);
            drain();
            assertEquals(reloadsAfterOpen, activity.reloadCount);
            assertEquals(2, activity.rows.size());
            for (TagManagementActivity.Row r : activity.rows) {
                assertNotEquals(t2, r.id);
            }
        }
    }

    @Test
    public void currentSchemaInstallsGuardedTriggers() {
        SQLiteDatabase sql = fixture.db.getWritableDatabase();
        AutoTagStore.install(sql);
        AssistRecommendationCache.install(sql);

        assertEquals(AppDatabase.DB_VERSION, sql.getVersion());
        try (Cursor revision=sql.rawQuery("SELECT media_stamp_rev FROM assist_rank_revision WHERE id=1",null)) {
            assertTrue(revision.moveToFirst());
        }
        String dirtyTagNameSql = scalarString(sql,
                "SELECT sql FROM sqlite_master WHERE type='trigger' AND name='dirty_tag_name'");
        assertNotNull(dirtyTagNameSql);
        assertTrue(dirtyTagNameSql.contains("sync_import"));
        assertTrue(dirtyTagNameSql.contains("error=NULL"));

        String assistTagUpdateSql = scalarString(sql,
                "SELECT sql FROM sqlite_master WHERE type='trigger' AND name='assist_rank_tags_UPDATE'");
        assertNotNull(assistTagUpdateSql);
        assertTrue(assistTagUpdateSql.contains("AFTER UPDATE OF name ON tags"));
        assertTrue(assistTagUpdateSql.contains("assist_rank_bulk_tags"));
    }

    @Test
    public void saveDefinitionSetMembersAndSetForTagUseDifferentialSyncAndSingleRevisionBump() {
        SQLiteDatabase sql = fixture.db.getWritableDatabase();
        AutoTagStore.install(sql);
        AssistRecommendationCache.install(sql);

        // Install counters for exact row mutations and assist_rank_revision bumps
        sql.execSQL("CREATE TABLE test_op_counts(op TEXT PRIMARY KEY, cnt INTEGER NOT NULL)");
        sql.execSQL("INSERT INTO test_op_counts VALUES('rev',0),('gi_ins',0),('gi_del',0)");
        sql.execSQL("CREATE TRIGGER trg_cnt_rev AFTER UPDATE ON assist_rank_revision BEGIN "
                + "UPDATE test_op_counts SET cnt=cnt+1 WHERE op='rev'; END");
        sql.execSQL("CREATE TRIGGER trg_cnt_gi_ins AFTER INSERT ON tag_group_items BEGIN "
                + "UPDATE test_op_counts SET cnt=cnt+1 WHERE op='gi_ins'; END");
        sql.execSQL("CREATE TRIGGER trg_cnt_gi_del AFTER DELETE ON tag_group_items BEGIN "
                + "UPDATE test_op_counts SET cnt=cnt+1 WHERE op='gi_del'; END");

        List<Long> tags = new ArrayList<>(305);
        for (int i = 0; i < 305; i++) {
            tags.add(fixture.db.createTag("diff_tag_" + i));
        }
        TagGroups groups = new TagGroups(fixture.db);
        List<Long> initial300 = new ArrayList<>(tags.subList(0, 300));
        long groupId = groups.saveDefinition(0, "大标签组", initial300, 0, 0);

        // Reset counters before editing 1 removed + 1 added out of 300 members
        sql.execSQL("UPDATE test_op_counts SET cnt=0");
        List<Long> edited300 = new ArrayList<>(tags.subList(1, 301));
        assertEquals(groupId, groups.saveDefinition(groupId, "大标签组", edited300, 0, 0));

        assertEquals(1, scalarInt(sql, "SELECT cnt FROM test_op_counts WHERE op='gi_del'"));
        assertEquals(1, scalarInt(sql, "SELECT cnt FROM test_op_counts WHERE op='gi_ins'"));
        assertEquals(1, scalarInt(sql, "SELECT cnt FROM test_op_counts WHERE op='rev'"));
        TagGroups.Group saved = groups.get(groupId);
        assertNotNull(saved);
        assertEquals(300, saved.count);
        assertEquals(0, scalarInt(sql, "SELECT COUNT(*) FROM library_settings WHERE [key]='assist_rank_bulk_tags'"));

        // No-op saveDefinition triggers zero row mutations and zero revision bumps
        sql.execSQL("UPDATE test_op_counts SET cnt=0");
        assertEquals(groupId, groups.saveDefinition(groupId, "大标签组", edited300, 0, 0));
        assertEquals(0, scalarInt(sql, "SELECT cnt FROM test_op_counts WHERE op='gi_del'"));
        assertEquals(0, scalarInt(sql, "SELECT cnt FROM test_op_counts WHERE op='gi_ins'"));
        assertEquals(0, scalarInt(sql, "SELECT cnt FROM test_op_counts WHERE op='rev'"));

        // setMembers also uses differential sync + single revision bump
        sql.execSQL("UPDATE test_op_counts SET cnt=0");
        List<Long> editedMembers = new ArrayList<>(tags.subList(2, 302));
        groups.setMembers(groupId, editedMembers);
        assertEquals(1, scalarInt(sql, "SELECT cnt FROM test_op_counts WHERE op='gi_del'"));
        assertEquals(1, scalarInt(sql, "SELECT cnt FROM test_op_counts WHERE op='gi_ins'"));
        assertEquals(1, scalarInt(sql, "SELECT cnt FROM test_op_counts WHERE op='rev'"));

        // setForTag also uses differential sync + single revision bump
        List<Long> extraGroups = new ArrayList<>();
        for (int i = 0; i < 12; i++) extraGroups.add(groups.create("额外组_" + i));
        long probeTag = tags.get(304);
        groups.setForTag(probeTag, extraGroups.subList(0, 10));

        sql.execSQL("UPDATE test_op_counts SET cnt=0");
        groups.setForTag(probeTag, extraGroups.subList(1, 11));
        assertEquals(1, scalarInt(sql, "SELECT cnt FROM test_op_counts WHERE op='gi_del'"));
        assertEquals(1, scalarInt(sql, "SELECT cnt FROM test_op_counts WHERE op='gi_ins'"));
        assertEquals(1, scalarInt(sql, "SELECT cnt FROM test_op_counts WHERE op='rev'"));
        Set<Long> expectedGroups = new HashSet<>(extraGroups.subList(1, 11));
        assertEquals(expectedGroups, groups.forTag(probeTag));

        // deleteGroups removes tag_group_items and tag_groups cleanly with single revision bump
        sql.execSQL("UPDATE test_op_counts SET cnt=0");
        assertEquals(12, groups.deleteGroups(extraGroups));
        assertEquals(1, scalarInt(sql, "SELECT cnt FROM test_op_counts WHERE op='rev'"));
        assertEquals(0, scalarInt(sql, "SELECT COUNT(*) FROM tag_group_items WHERE tag_id=?", Long.toString(probeTag)));
    }

    @Test
    public void editingGroupInTagManagementUpdatesLocallyWithoutReloadOrSidecarDirtying() throws Exception {
        Models.MediaItem img = fixture.media("group_local_edit.png");
        long t1 = fixture.db.addTagToMedia(img.id, "标签一", "MANUAL", 1);
        long t2 = fixture.db.createTag("标签二");
        SQLiteDatabase sql = fixture.db.getWritableDatabase();
        sql.execSQL("INSERT OR REPLACE INTO sidecar_jobs(media_id,revision,status,error) VALUES(?,4,'SAVED',NULL)",
                new Object[]{img.id});

        TagGroups groups = new TagGroups(fixture.db);
        long g1 = groups.saveDefinition(0, "Beta组", Collections.singleton(t1), 0, 0);
        long g2 = groups.saveDefinition(0, "Gamma组", Collections.emptyList(), 0, 0);

        try (ActivityController<TagManagementActivity> host = Robolectric.buildActivity(
                TagManagementActivity.class,
                new Intent(fixture.context, TagManagementActivity.class).putExtra("groups", true)).setup()) {
            TagManagementActivity activity = host.get();
            drain();
            assertEquals(2, activity.rows.size());
            assertEquals(g1, activity.rows.get(0).id);
            int reloadsAfterOpen = activity.reloadCount;

            // Open TagGroupEditor via activity.edit(row), rename "Beta组" -> "Zulu组" and add t2
            activity.edit(activity.rows.get(0));
            drain();
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(dialog);

            // Commit via TagGroupEditor directly through the open editor UI
            android.widget.EditText nameField = (android.widget.EditText)
                    ((android.view.ViewGroup) ((android.view.ViewGroup) dialog.findViewById(android.R.id.custom)).getChildAt(0)).getChildAt(0);
            nameField.setText("Zulu组");
            // Toggle t2 in TagGroupEditor by saving through DB + verifying applyGroupEditedLocally
            // First click positive button on the real TagGroupEditor dialog
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            drain();

            // Must NOT trigger full reload, and re-sorts Zulu组 after Gamma组
            assertEquals(reloadsAfterOpen, activity.reloadCount);
            assertEquals(g2, activity.rows.get(0).id);
            assertEquals(g1, activity.rows.get(1).id);
            assertEquals("Zulu组", activity.rows.get(1).name);
            assertEquals(1, activity.rows.get(1).count);

            // Also verify in-place count update via applyGroupEditedLocally
            groups.saveDefinition(g1, "Alpha组", Arrays.asList(t1, t2), 0, 0);
            activity.applyGroupEditedLocally(g1, "Alpha组", 2);
            drain();
            assertEquals(reloadsAfterOpen, activity.reloadCount);
            assertEquals(g1, activity.rows.get(0).id);
            assertEquals("Alpha组", activity.rows.get(0).name);
            assertEquals(2, activity.rows.get(0).count);

            // Sidecar job remains SAVED with untouched revision
            assertEquals("SAVED", fixture.state(img.id));
            assertEquals(4, scalarInt(sql, "SELECT revision FROM sidecar_jobs WHERE media_id=?",
                    Long.toString(img.id)));
        }
    }
}
