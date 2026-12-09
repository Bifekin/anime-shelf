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

            // Topbar group filter button switches group cleanly
            Button groupBtn = activity.groupBtn;
            assertEquals("全部标签", groupBtn.getText().toString());
            groupBtn.performClick();
            PopupWindow popup = Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
            assertNotNull(popup);
            ActivitySmokeTest.text(popup.getContentView(), "角色 (1)").performClick();
            ActivitySmokeTest.drain();
            assertEquals("角色", groupBtn.getText().toString());
            assertEquals(1, activity.rows.size());
            assertEquals(t1, activity.rows.get(0).id);

            // Switch back to all and enter multi-select
            groupBtn.performClick();
            popup = Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
            ActivitySmokeTest.text(popup.getContentView(), "全部标签").performClick();
            ActivitySmokeTest.drain();
            assertEquals(2, activity.rows.size());

            activity.enterSelectionMode(t1);
            ReflectionHelpers.callInstanceMethod(activity, "showMoreMenu");
            PopupMenu singleMenu = ShadowPopupMenu.getLatestPopupMenu();
            assertEquals(List.of("加入标签组", "重命名", "修改颜色", "删除标签"), menuTitles(singleMenu));
            assertTrue(singleMenu.getMenu().getItem(1).isEnabled());
            singleMenu.dismiss();

            // Multi-select keeps rename enabled and identical order
            activity.selected.add(t2);
            ReflectionHelpers.callInstanceMethod(activity, "showMoreMenu");
            PopupMenu multiMenu = ShadowPopupMenu.getLatestPopupMenu();
            assertEquals(List.of("加入标签组", "重命名", "修改颜色", "删除标签"), menuTitles(multiMenu));
            assertTrue(multiMenu.getMenu().getItem(1).isEnabled());
            multiMenu.dismiss();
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
            assertTrue(titles.indexOf("保存元数据") < titles.indexOf("裁剪与旋转（另存）"));
            assertTrue(titles.indexOf("裁剪与旋转（另存）") < titles.indexOf("分享"));
            assertEquals("移入加密保险箱", titles.get(titles.size() - 1));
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
                assertEquals(1, m.findItem(7).getGroupId());
                assertEquals(2, m.findItem(1).getGroupId());
                assertEquals(3, m.findItem(5).getGroupId());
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
}
