package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.Menu;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.PopupWindow;
import android.widget.TextView;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowPopupMenu;
import org.robolectric.util.ReflectionHelpers;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w400dp-h850dp-mdpi")
public class Plan24FeatureTest {
    private Context context;
    private AppDatabase db;

    @Before
    public void setup() throws Exception {
        new ActivitySmokeTest().setup();
        context = RuntimeEnvironment.getApplication();
        db = AppDatabase.get(context);
    }

    private long seedMedia(String name, String folder, int rating) {
        Models.MediaItem m = new Models.MediaItem();
        m.name = name;
        m.uri = "content://plan24/" + name;
        m.relativePath = folder;
        m.path = "/storage/emulated/0/" + folder + "/" + name;
        m.rating = rating;
        m.size = 1024;
        m.width = 800;
        m.height = 600;
        long id = db.upsertMedia(m);
        String hex = String.format("%064x", id);
        db.getWritableDatabase().execSQL("UPDATE media SET hash=? WHERE id=?", new Object[]{hex, id});
        if (rating > 0) db.setRating(id, rating);
        return id;
    }

    private static List<String> menuTitles(PopupMenu popup) {
        Menu m = popup.getMenu();
        List<String> titles = new ArrayList<>();
        for (int i = 0; i < m.size(); i++) {
            CharSequence t = m.getItem(i).getTitle();
            titles.add(t == null ? "" : t.toString());
        }
        return titles;
    }

    @Test
    public void tagAliasLifecycleRenameToggleConflictChecksAndDeletion() {
        long blue = db.createTag("蓝天");
        long cloud = db.createTag("白云");

        // Rename keeping old name as alias
        assertTrue(db.renameTag(blue, "晴空", true));
        assertEquals(List.of("蓝天"), db.getTagAliases(blue));
        assertEquals(Integer.valueOf(1), db.getTagAliasCounts().get(blue));

        // Rename back to old alias cleans redundant self-alias
        assertTrue(db.renameTag(blue, "蓝天", true));
        assertEquals(List.of("晴空"), db.getTagAliases(blue));

        // Rename WITHOUT keeping old name as alias
        assertTrue(db.renameTag(blue, "蔚蓝", false));
        assertEquals(List.of("晴空"), db.getTagAliases(blue));
        assertFalse(db.getTagAliases(blue).contains("蓝天"));

        // Add alias conflict checks
        assertEquals(AppDatabase.AliasStatus.EMPTY, db.addTagAlias(blue, "   ").status);
        assertEquals(AppDatabase.AliasStatus.SAME_AS_CURRENT, db.addTagAlias(blue, "蔚蓝").status);
        assertEquals(AppDatabase.AliasStatus.ALREADY_EXISTS, db.addTagAlias(blue, "晴空").status);

        AppDatabase.AliasResult conflictTag = db.addTagAlias(blue, "白云");
        assertEquals(AppDatabase.AliasStatus.CONFLICT_TAG, conflictTag.status);
        assertEquals("白云", conflictTag.conflictName);

        AppDatabase.AliasResult conflictAlias = db.addTagAlias(cloud, "晴空");
        assertEquals(AppDatabase.AliasStatus.CONFLICT_ALIAS, conflictAlias.status);
        assertEquals("蔚蓝", conflictAlias.conflictName);

        assertEquals(AppDatabase.AliasStatus.ADDED, db.addTagAlias(blue, "blue_sky").status);
        assertTrue(db.getTagAliases(blue).contains("blue_sky"));

        // Delete alias
        assertTrue(db.deleteTagAlias(blue, "晴空"));
        assertEquals(List.of("blue_sky"), db.getTagAliases(blue));
        assertFalse(db.deleteTagAlias(blue, "晴空"));
    }

    @Test
    public void batchRenameRespectsKeepOldAliasToggle() {
        long t1 = db.createTag("tag_a");
        long t2 = db.createTag("tag_b");
        List<TagBatchRenameDialog.PreviewItem> plan = Arrays.asList(
                new TagBatchRenameDialog.PreviewItem(t1, "tag_a", "new_a", true, null),
                new TagBatchRenameDialog.PreviewItem(t2, "tag_b", "new_b", true, null));
        int noAlias = TagBatchRenameDialog.commit(db, plan, false);
        assertEquals(2, noAlias);
        assertTrue(db.getTagAliases(t1).isEmpty());
        assertTrue(db.getTagAliases(t2).isEmpty());

        List<TagBatchRenameDialog.PreviewItem> plan2 = Arrays.asList(
                new TagBatchRenameDialog.PreviewItem(t1, "new_a", "final_a", true, null),
                new TagBatchRenameDialog.PreviewItem(t2, "new_b", "final_b", true, null));
        int withAlias = TagBatchRenameDialog.commit(db, plan2, true);
        assertEquals(2, withAlias);
        assertEquals(List.of("new_a"), db.getTagAliases(t1));
        assertEquals(List.of("new_b"), db.getTagAliases(t2));
    }

    @Test
    public void tagManagementGroupFilterAndUnifiedBatchMenuOrder() {
        TagGroups groups = new TagGroups(db);
        long t1 = db.createTag("角色甲");
        long t2 = db.createTag("场景乙");
        long gRole = groups.create("角色");
        groups.add(gRole, t1);

        try (ActivityController<TagManagementActivity> host =
                     Robolectric.buildActivity(TagManagementActivity.class).setup().visible()) {
            TagManagementActivity activity = host.get();
            ActivitySmokeTest.drain();
            assertEquals(2, activity.rows.size());

            // M2: groupBtn uses WRAP_CONTENT inside weight=1 groupSlot so down arrow hugs group name
            TextView groupBtn = activity.groupBtn;
            assertEquals(Button.class.getName(), groupBtn.getAccessibilityClassName());
            LinearLayout groupSlot = activity.groupSlot;
            assertNotNull(groupSlot);
            assertSame(groupSlot, groupBtn.getParent());
            assertEquals(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, groupBtn.getLayoutParams().width);
            LinearLayout.LayoutParams slotLp = (LinearLayout.LayoutParams) groupSlot.getLayoutParams();
            assertEquals(0, slotLp.width);
            assertEquals(1f, slotLp.weight, 0.001f);

            // Topbar group filter button switches group cleanly
            assertEquals("全部标签", groupBtn.getText().toString());
            groupBtn.performClick();
            PopupWindow popup = Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
            assertNotNull(popup);
            ActivitySmokeTest.text(popup.getContentView(), "角色 (1)").performClick();
            ActivitySmokeTest.drain();
            assertEquals("角色", groupBtn.getText().toString());
            assertEquals(1, activity.rows.size());
            assertEquals(t1, activity.rows.get(0).id);

            // Switch back to all and verify M4 row menu deduplication (only 2 items)
            groupBtn.performClick();
            popup = Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
            ActivitySmokeTest.text(popup.getContentView(), "全部标签").performClick();
            ActivitySmokeTest.drain();
            assertEquals(2, activity.rows.size());

            PopupMenu rowMenu = activity.showRowMenu(groupBtn, activity.rows.get(0));
            assertEquals(List.of("管理别名", "所属标签组"), menuTitles(rowMenu));
            rowMenu.dismiss();

            // M3: single-select enables "管理别名", multi-select disables it; grouped G1 & G2
            activity.enterSelectionMode(t1);
            PopupMenu singleMenu = activity.showMoreMenu();
            assertEquals(List.of("加入标签组", "重命名", "管理别名", "修改颜色", "标签质量检查", "删除标签"), menuTitles(singleMenu));
            assertTrue(singleMenu.getMenu().getItem(1).isEnabled());
            assertTrue(singleMenu.getMenu().getItem(2).isEnabled());
            assertEquals(1, singleMenu.getMenu().getItem(0).getGroupId());
            assertEquals(2, singleMenu.getMenu().getItem(5).getGroupId());
            singleMenu.dismiss();

            // Multi-select keeps rename enabled, disables manage aliases
            activity.selected.add(t2);
            PopupMenu multiMenu = activity.showMoreMenu();
            assertEquals(List.of("加入标签组", "重命名", "管理别名", "修改颜色", "标签质量检查", "删除标签"), menuTitles(multiMenu));
            assertTrue(multiMenu.getMenu().getItem(1).isEnabled());
            assertFalse(multiMenu.getMenu().getItem(2).isEnabled());
            multiMenu.dismiss();
        }

        // M3: Group mode single-select enables "编辑标签组", multi-select disables it
        long gScene = groups.create("场景");
        try (ActivityController<TagManagementActivity> host = Robolectric.buildActivity(
                TagManagementActivity.class,
                new Intent(context, TagManagementActivity.class).putExtra("groups", true)).setup().visible()) {
            TagManagementActivity activity = host.get();
            ActivitySmokeTest.drain();
            activity.enterSelectionMode(gRole);
            PopupMenu singleGroupMenu = activity.showMoreMenu();
            assertEquals(List.of("编辑标签组", "批量删除"), menuTitles(singleGroupMenu));
            assertTrue(singleGroupMenu.getMenu().getItem(0).isEnabled());
            assertEquals(1, singleGroupMenu.getMenu().getItem(0).getGroupId());
            assertEquals(2, singleGroupMenu.getMenu().getItem(1).getGroupId());
            singleGroupMenu.dismiss();

            activity.selected.add(gScene);
            PopupMenu multiGroupMenu = activity.showMoreMenu();
            assertEquals(List.of("编辑标签组", "批量删除"), menuTitles(multiGroupMenu));
            assertFalse(multiGroupMenu.getMenu().getItem(0).isEnabled());
            assertTrue(multiGroupMenu.getMenu().getItem(1).isEnabled());
            multiGroupMenu.dismiss();
        }
    }

    @Test
    public void ratingPinsRoundTripBackupAndAllMatchPinRuleWorks() throws Exception {
        long m5 = seedMedia("star5.jpg", "Pictures/Ratings", 5);
        long m4 = seedMedia("star4.jpg", "Pictures/Ratings", 4);
        CategoryCovers.pinRatings(db, List.of(5), true);
        CategoryCovers.rating(db, 5, m5);
        assertEquals(Set.of(5), CategoryCovers.ratingPins(db));

        // Backup & restore preserves ratingPin and ratingCover
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        LibraryBackup.write(db.getReadableDatabase(), out, context);
        File zip = new File(context.getCacheDir(), "plan24-rating-backup.zip");
        Files.write(zip.toPath(), out.toByteArray());
        CategoryCovers.pinRatings(db, List.of(5), false);
        CategoryCovers.rating(db, 5, 0);
        assertTrue(CategoryCovers.ratingPins(db).isEmpty());

        LibraryBackup.restore(context, LibraryBackup.inspect(context, Uri.fromFile(zip)));
        assertEquals(Set.of(5), CategoryCovers.ratingPins(db));

        // Verify allMatch rule in FolderSelection (one pinned, one unpinned -> "置顶")
        long fa = seedMedia("a.jpg", "Pictures/A", 0);
        long fb = seedMedia("b.jpg", "Pictures/B", 0);
        assertTrue(fa > 0 && fb > 0 && m4 > 0);
        String keyA = "primary|Pictures/A", keyB = "primary|Pictures/B";
        FolderOps.pin(context, keyA, true);
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = host.get();
            LinearLayout root = new LinearLayout(a);
            LinearLayout bar = new LinearLayout(a);
            TextView title = new TextView(a);
            bar.addView(title);
            root.addView(bar);
            a.setContentView(root);
            FolderSelection fs = new FolderSelection(a, title, () -> {}, () -> {}, false);
            Models.FolderNode na = new Models.FolderNode();
            na.path = keyA; na.name = "A";
            Models.FolderNode nb = new Models.FolderNode();
            nb.path = keyB; nb.name = "B";
            fs.rows(List.of(na, nb));
            fs.toggle(na);
            fs.toggle(nb);
            PopupMenu menu = fs.menu();
            assertEquals("置顶", menu.getMenu().getItem(0).getTitle().toString());
            assertEquals("添加到书签", menu.getMenu().getItem(1).getTitle().toString());
            assertEquals("恢复默认缩略图", menu.getMenu().getItem(2).getTitle().toString());
            assertEquals("排除文件夹", menu.getMenu().getItem(menu.getMenu().size() - 1).getTitle().toString());
            menu.dismiss();

            // When both pinned -> "取消置顶"
            FolderOps.pin(context, keyB, true);
            menu = fs.menu();
            assertEquals("取消置顶", menu.getMenu().getItem(0).getTitle().toString());
            menu.dismiss();
        }
    }

    @Test
    public void tagEditorLongPressOpensTagPreviewAndPreservesUnsavedDraft() {
        long m = seedMedia("draft.jpg", "Pictures/Draft", 0);
        long t1 = db.createTag("预设标签");
        long t2 = db.createTag("待保存标签");
        db.addTagToMedia(m, t1, "MANUAL", 1);

        Intent intent = new Intent(context, TagEditorActivity.class)
                .putExtra("selection", SelectionStore.save(context, List.of(m)));
        try (ActivityController<TagEditorActivity> host =
                     Robolectric.buildActivity(TagEditorActivity.class, intent).setup().visible()) {
            TagEditorActivity activity = host.get();
            ActivitySmokeTest.drain();
            TagDraft draft = activity.draft;
            assertNotNull(draft);
            // Toggle t2 in draft without saving
            draft.toggle(t2, false);
            assertEquals(1, draft.changes.size());

            // Long-press tag chip opens GalleryActivity preview instead of color dialog
            TagChipAdapter adapter = ReflectionHelpers.getField(activity, "adapter");
            assertNotNull(adapter.onLongClick);
            ListView list = ReflectionHelpers.getField(activity, "list");
            TagChipAdapter.Holder holder = null;
            for (int i = 0; i < adapter.getCount(); i++) {
                if (!adapter.getItem(i).chips.isEmpty()) {
                    holder = (TagChipAdapter.Holder) adapter.getView(i, null, list).getTag();
                    break;
                }
            }
            assertNotNull(holder);
            assertTrue(holder.chips.get(0).performLongClick());

            Intent preview = Shadows.shadowOf(activity).getNextStartedActivity();
            assertNotNull(preview);
            assertNotNull(preview.getComponent());
            assertEquals(GalleryActivity.class.getName(), preview.getComponent().getClassName());
            assertNull(ShadowAlertDialog.getLatestAlertDialog());
            // Unsaved draft change is preserved
            assertEquals(1, draft.changes.size());
            assertFalse(activity.isFinishing());
        }
    }

    @Test
    public void viewerAndSelectionAndGalleryMenusFollowPlan24GroupingAndHiding() throws Exception {
        long m1 = seedMedia("v1.jpg", "Pictures/Menus", 5);
        long m2 = seedMedia("v2.jpg", "Pictures/Menus", 5);

        // 1) ViewerActivity.more() order & hidden cover when query unsupported
        Intent viewerIntent = new Intent(context, ViewerActivity.class)
                .putExtra("ids", new long[]{m1})
                .putExtra("query", new LibraryQuery().json());
        try (ActivityController<ViewerActivity> host =
                     Robolectric.buildActivity(ViewerActivity.class, viewerIntent).setup()) {
            ActionBarsTest.settle();
            ViewerActivity viewer = host.get();
            viewer.more();
            PopupMenu popup = ShadowPopupMenu.getLatestPopupMenu();
            List<String> titles = menuTitles(popup);
            assertNull(popup.getMenu().findItem(7)); // cover hidden in all-media query
            assertTrue(titles.indexOf("移动") < titles.indexOf("保存元数据"));
            assertTrue(titles.indexOf("保存元数据") < titles.indexOf("裁剪"));
            assertTrue(titles.indexOf("裁剪") < titles.indexOf("分享"));
            assertTrue(titles.contains("移入加密保险箱"));
            assertEquals("隐藏此图片", titles.get(titles.size() - 1));
            assertTrue(titles.contains("添加到普通相册"));
            popup.dismiss();
        }

        // 2) SelectionActions.show() hides customOrder and cover in duplicates & similarClusters
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = host.get();
            Button anchor = new Button(a);
            a.setContentView(anchor);
            for (String mode : List.of("duplicates", "similarClusters")) {
                LibraryQuery q = new LibraryQuery();
                q.mode = mode;
                PopupMenu popup = SelectionActions.show(a, anchor, List.of(m1, m2), q, () -> {});
                Menu m = popup.getMenu();
                assertNull("customOrder must be hidden in " + mode, m.findItem(2));
                assertNull("cover must be hidden in " + mode, m.findItem(6));
                assertFalse("showInFolder disabled for multi", m.findItem(8).isEnabled());
                assertFalse("crop disabled for multi", m.findItem(9).isEnabled());
                assertTrue("rotate available for multi", m.findItem(14).isEnabled());
                assertEquals(1, m.findItem(7).getGroupId());
                assertEquals(2, m.findItem(1).getGroupId());
                assertNull(m.findItem(3)); // Album is always in the selection bar.
                assertEquals(3, m.findItem(R.id.btnRating).getGroupId());
                assertEquals(6, m.findItem(R.id.btnRating).getSubMenu().size());
                assertEquals(6, m.findItem(5).getGroupId()); // Restore from disk is destructive.
                assertEquals(4, m.findItem(10).getGroupId());
                popup.dismiss();
            }
        }

        // 3) Rating GalleryActivity no longer adds "恢复默认缩略图"
        LibraryQuery rq = new LibraryQuery();
        rq.mode = "filter";
        rq.ratingBucket = 5;
        Intent ratingIntent = new Intent(context, GalleryActivity.class)
                .putExtra("query", rq.json())
                .putExtra("title", "5 星");
        try (ActivityController<GalleryActivity> host =
                     Robolectric.buildActivity(GalleryActivity.class, ratingIntent).setup().visible()) {
            GalleryActivity gallery = host.get();
            PagedGrid pager = ReflectionHelpers.getField(gallery, "pager");
            new MediaBrowseTest().drain(pager);
            gallery.findViewById(R.id.btnSelect).performClick();
            PopupMenu popup = ShadowPopupMenu.getLatestPopupMenu();
            assertNotNull(popup);
            assertFalse(menuTitles(popup).contains("恢复默认缩略图"));
            popup.dismiss();
        }

        // 4) MetadataStatusActivity.menu() uses G1 and G2 groups
        try (ActivityController<MetadataStatusActivity> host =
                     Robolectric.buildActivity(MetadataStatusActivity.class).setup()) {
            MetadataStatusActivity activity = host.get();
            ActivitySmokeTest.drain();
            PopupMenu popup = activity.menu();
            assertEquals(2, popup.getMenu().findItem(20).getGroupId());
            assertEquals(2, popup.getMenu().findItem(30).getGroupId());
            popup.dismiss();
        }
    }

    @Test
    public void appGuideContainsPlan24UpdatedEntries() {
        try (ActivityController<AppGuideActivity> host =
                     Robolectric.buildActivity(AppGuideActivity.class).setup().visible()) {
            AppGuideActivity guide = host.get();
            View root = guide.findViewById(android.R.id.content);

            ((View) ActivitySmokeTest.text(root, "标签与相册").getParent()).performClick();
            assertNotNull(ActivitySmokeTest.text(root, "标签别名"));
            assertNull(ActivitySmokeTest.text(root, "长按标注页里的已有标签"));
            guide.onBackPressed();

            ((View) ActivitySmokeTest.text(root, "移动、复制与重命名").getParent()).performClick();
            assertNotNull(ActivitySmokeTest.text(root, "查找完全相同的文件"));
            assertNull(ActivitySmokeTest.text(root, "查重与合并标签"));
        }
    }

    @Test
    public void rangeSelectionDragHelpersSelectAndDeselectContiguousRanges() {
        Set<Long> selected = new LinkedHashSet<>();
        RangeSelection<Long> range = new RangeSelection<>(Arrays.asList(10L, 20L, 30L, 40L), selected, 1, true);
        assertEquals(Set.of(20L), range.at(1));
        assertEquals(Set.of(20L, 30L, 40L), range.at(3));
        assertEquals(Set.of(10L, 20L), range.at(0));
        // Starting on an already selected item deselects the dragged range
        Set<Long> initial = new LinkedHashSet<>(Arrays.asList(10L, 20L, 30L));
        RangeSelection<Long> deselect = new RangeSelection<>(Arrays.asList(10L, 20L, 30L, 40L), initial, 0, false);
        assertEquals(Collections.singleton(30L), deselect.at(1));
    }

    @Test
    public void tagBrowserLongPressSingleTagEntersSelectionAndMenuHasManageAliases() {
        long m = seedMedia("tb.jpg", "Pictures/TB", 0);
        long t1 = db.createTag("星辰");
        long t2 = db.createTag("海洋");
        db.addTagToMedia(m, t1, "MANUAL", 1);
        db.addTagToMedia(m, t2, "MANUAL", 1);

        try (ActivityController<MainActivity> host = Robolectric.buildActivity(
                MainActivity.class, new Intent(context, MainActivity.class).putExtra("section", 2)).setup().visible()) {
            MainActivity activity = host.get();
            TagBrowser browser = ReflectionHelpers.getField(activity, "tagBrowser");
            for (int i = 0; i < 4; i++) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
                ActivitySmokeTest.drain();
            }
            assertEquals(2, browser.adapter.getCount());

            // M1: Long-pressing a single tag via selectionDrag.begin(0) must enter selection mode cleanly
            RecyclerSelectionDrag<Long> drag = ReflectionHelpers.getField(browser, "selectionDrag");
            drag.begin(0);
            assertTrue("Long-press single tag must keep selecting=true", browser.isSelecting());
            assertEquals(1, browser.adapter.selected.size());
            TextView title = activity.findViewById(R.id.title);
            assertEquals("1 / 2 ▾", title.getText().toString());

            // M3: Single-select menu enables "管理别名" in Group 2 and puts "删除标签" in Group 3
            PopupMenu single = browser.selectedMenu();
            assertEquals(List.of("置顶", "添加到书签", "恢复默认缩略图",
                    "加入标签组", "重命名", "管理别名", "修改颜色", "删除标签"), menuTitles(single));
            assertTrue(single.getMenu().findItem(13).isEnabled());
            assertEquals(2, single.getMenu().findItem(13).getGroupId());
            assertEquals(3, single.getMenu().findItem(12).getGroupId());
            single.dismiss();

            // Multi-select disables "管理别名"
            browser.toggle(browser.adapter.getItem(1).id);
            assertEquals(2, browser.adapter.selected.size());
            PopupMenu multi = browser.selectedMenu();
            assertFalse(multi.getMenu().findItem(13).isEnabled());
            multi.dismiss();
        }
    }

    @Test
    public void collectionSelectionsResetDragAnchorAfterToggleAll() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = host.get();
            LinearLayout root = new LinearLayout(a);
            LinearLayout bar = new LinearLayout(a);
            TextView title = new TextView(a);
            title.setId(R.id.title);
            bar.addView(title);
            root.addView(bar);
            a.setContentView(root);

            // 1) FolderSelection
            int[] folderResets = {0};
            FolderSelection fs = new FolderSelection(a, title, () -> {}, () -> {}, false);
            fs.setOnResetAnchor(() -> folderResets[0]++);
            Models.FolderNode fa = new Models.FolderNode(); fa.path = "primary|A"; fa.name = "A";
            Models.FolderNode fb = new Models.FolderNode(); fb.path = "primary|B"; fb.name = "B";
            fs.rows(List.of(fa, fb));
            fs.toggle(fa);
            assertEquals(0, folderResets[0]);
            fs.toggleAll();
            assertEquals(2, fs.selected.size());
            assertEquals(1, folderResets[0]);
            fs.cancel();

            // 2) AlbumSelection
            int[] albumResets = {0};
            AlbumSelection as = new AlbumSelection(a, title, () -> {}, () -> {});
            as.setOnResetAnchor(() -> albumResets[0]++);
            Models.Album a1 = new Models.Album(); a1.id = 1; a1.name = "A1";
            Models.Album a2 = new Models.Album(); a2.id = 2; a2.name = "A2";
            as.rows(List.of(a1, a2));
            as.toggle(a1);
            assertEquals(0, albumResets[0]);
            as.toggleAll();
            assertEquals(2, as.selected.size());
            assertEquals(1, albumResets[0]);
            as.cancel();

            // 3) CollectionBookmarkSelection
            int[] bookmarkResets = {0};
            CollectionBookmarkSelection cs = new CollectionBookmarkSelection(a, () -> {});
            cs.setOnResetAnchor(() -> bookmarkResets[0]++);
            LibraryQuery q1 = new LibraryQuery(); q1.ratingBucket = 5;
            LibraryQuery q2 = new LibraryQuery(); q2.ratingBucket = 4;
            Bookmarks.Target t1 = new Bookmarks.Target("5星", q1);
            Bookmarks.Target t2 = new Bookmarks.Target("4星", q2);
            cs.rows(List.of(t1, t2));
            cs.toggle(t1);
            assertEquals(0, bookmarkResets[0]);
            cs.toggleAll();
            assertEquals(2, cs.selected.size());
            assertEquals(1, bookmarkResets[0]);
            cs.cancel();
        }
    }
}
