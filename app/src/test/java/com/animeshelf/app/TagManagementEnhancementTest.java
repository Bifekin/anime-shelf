package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.PopupMenu;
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
public class TagManagementEnhancementTest {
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

    @Test
    public void searchWithTagSearchIndexAndEmptyFilterAndMemorizedSortWorkTogether() throws Exception {
        Models.MediaItem img1 = fixture.media("one.jpg");
        Models.MediaItem img2 = fixture.media("two.jpg");
        long tAlpha = fixture.db.createTag("Alpha");
        long tBeta = fixture.db.createTag("Beta");
        long tEmpty = fixture.db.createTag("EmptyTag");
        fixture.db.addTagToMedia(img1.id, tAlpha, "MANUAL", 1);
        fixture.db.addTagToMedia(img2.id, tAlpha, "MANUAL", 1);
        fixture.db.addTagToMedia(img1.id, tBeta, "MANUAL", 1);
        SearchNameFixture.put(fixture.context, tBeta, "secret_alias");

        // Pre-set memorized sort: count descending
        fixture.context.getSharedPreferences("display", 0).edit()
                .putString("tagManageSort", "count")
                .putBoolean("tagManageAscending", false)
                .commit();

        try (ActivityController<TagManagementActivity> host =
                     Robolectric.buildActivity(TagManagementActivity.class).setup()) {
            TagManagementActivity activity = host.get();
            drain();

            // Count descending: Alpha(2), Beta(1), EmptyTag(0)
            assertEquals(3, activity.rows.size());
            assertEquals(tAlpha, activity.rows.get(0).id);
            assertEquals(tBeta, activity.rows.get(1).id);
            assertEquals(tEmpty, activity.rows.get(2).id);

            // Row preserves 64dp min height, 4dp right padding, and original count format
            View rowView = activity.adapter.getView(0, null, activity.list);
            assertEquals(Ui.dp(activity, 64), rowView.getMinimumHeight());
            assertEquals(Ui.dp(activity, 4), rowView.getPaddingRight());
            TagManagementActivity.Holder h = (TagManagementActivity.Holder) rowView.getTag();
            assertEquals("带标签：2", h.count.getText().toString());

            // Search by alias via TagSearchIndex
            activity.searchBtn.performClick();
            assertEquals(View.VISIBLE, activity.searchContainer.getVisibility());
            activity.searchInput.setText("secret_alias");
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS);
            drain();
            assertEquals(1, activity.rows.size());
            assertEquals(tBeta, activity.rows.get(0).id);

            // Clear search with one-click X button
            activity.clearSearchBtn.performClick();
            drain();
            assertEquals(3, activity.rows.size());

            // Collapse search and toggle "筛选为空的标签"
            activity.searchBtn.performClick();
            assertEquals(View.GONE, activity.searchContainer.getVisibility());
            PopupMenu menu = activity.showMoreMenu();
            assertEquals("新建标签", menu.getMenu().getItem(0).getTitle());
            assertEquals("筛选为空的标签", menu.getMenu().getItem(1).getTitle());
            menu.getMenu().performIdentifierAction(2, 0);
            drain();
            assertTrue(activity.emptyOnly);
            assertEquals(1, activity.rows.size());
            assertEquals(tEmpty, activity.rows.get(0).id);

            // Dynamic menu label flips to "取消筛选为空标签"
            PopupMenu menu2 = activity.showMoreMenu();
            assertEquals("取消筛选为空标签", menu2.getMenu().getItem(1).getTitle());
            menu2.getMenu().performIdentifierAction(2, 0);
            drain();
            assertFalse(activity.emptyOnly);
            assertEquals(3, activity.rows.size());
        }
    }

    @Test
    public void longPressMultiSelectHighlightsEmptyTagsAndSupportsSelectAllToggleAndBatchOps() throws Exception {
        Models.MediaItem img = fixture.media("pic.png");
        long usedId = fixture.db.createTag("有图标签");
        long emptyId = fixture.db.createTag("空标签");
        fixture.db.addTagToMedia(img.id, usedId, "MANUAL", 1);
        long groupId = new TagGroups(fixture.db).create("目标组");

        try (ActivityController<TagManagementActivity> host =
                     Robolectric.buildActivity(TagManagementActivity.class).setup()) {
            TagManagementActivity activity = host.get();
            drain();
            assertEquals(2, activity.rows.size());

            int emptyIdx = activity.rows.get(0).id == emptyId ? 0 : 1;
            View emptyRowBefore = activity.adapter.getView(emptyIdx, null, activity.list);
            TagManagementActivity.Holder hBefore = (TagManagementActivity.Holder) emptyRowBefore.getTag();
            assertEquals(0.55f, hBefore.name.getAlpha(), 0.01f);

            // Long press empty row enters multi-select
            assertTrue(emptyRowBefore.performLongClick());
            assertTrue(activity.selectionMode);
            assertEquals("1 / 2 ▾", activity.titleView.getText().toString());
            assertEquals(View.GONE, activity.searchBtn.getVisibility());
            assertEquals(View.GONE, activity.sortBtn.getVisibility());

            // Triple high-contrast visual on selected empty tag + hidden trailing buttons
            View emptyRowSelected = activity.adapter.getView(emptyIdx, null, activity.list);
            TagManagementActivity.Holder hSel = (TagManagementActivity.Holder) emptyRowSelected.getTag();
            assertTrue(emptyRowSelected.getBackground() instanceof TagManagementActivity.SelectedRowDrawable);
            assertTrue(emptyRowSelected.isActivated());
            assertEquals(1.0f, hSel.name.getAlpha(), 0.001f);
            assertEquals(Typeface.BOLD, hSel.name.getTypeface().getStyle());
            assertEquals(activity.getColor(R.color.text), hSel.name.getCurrentTextColor());
            assertEquals(View.GONE, hSel.edit.getVisibility());
            assertEquals(View.GONE, hSel.delete.getVisibility());
            assertEquals(View.GONE, hSel.color.getVisibility());

            // Tap "1 / 2 ▾" selects all visible items -> "2 / 2 ▾"
            activity.titleView.performClick();
            assertEquals(2, activity.selected.size());
            assertEquals("2 / 2 ▾", activity.titleView.getText().toString());

            // The quality check shares the selection but never opens from the groups tab.
            PopupMenu selMenu = activity.showMoreMenu();
            assertEquals(6, selMenu.getMenu().size());
            assertEquals("加入标签组", selMenu.getMenu().getItem(0).getTitle());
            assertEquals("重命名", selMenu.getMenu().getItem(1).getTitle());
            assertEquals("管理别名", selMenu.getMenu().getItem(2).getTitle());
            assertFalse(selMenu.getMenu().getItem(2).isEnabled());
            assertEquals("修改颜色", selMenu.getMenu().getItem(3).getTitle());
            assertEquals("标签质量检查", selMenu.getMenu().getItem(4).getTitle());
            assertEquals("删除标签", selMenu.getMenu().getItem(5).getTitle());
            selMenu.dismiss();

            // Tap "2 / 2 ▾" again clears selection and auto-exits multi-select
            activity.titleView.performClick();
            assertFalse(activity.selectionMode);
            assertTrue(activity.selected.isEmpty());
            assertEquals(View.VISIBLE, activity.searchBtn.getVisibility());

            // Direct verification of batch helpers: addTagsToGroup & TagColors.saveBatch
            assertEquals(2, new TagGroups(fixture.db).addTagsToGroup(groupId, Arrays.asList(usedId, emptyId)));
            assertEquals(2, new TagGroups(fixture.db).get(groupId).count);
            int targetColor = 0xff123456;
            assertEquals(2, TagColors.saveBatch(fixture.db, Arrays.asList(usedId, emptyId), targetColor));
            assertEquals(targetColor, fixture.db.getTag(usedId).color);
            assertEquals(targetColor, fixture.db.getTag(emptyId).color);

            // Enter multi-select and tap the only selected row -> count drops to 0 -> auto-exit
            activity.enterSelectionMode(emptyId);
            assertTrue(activity.selectionMode);
            activity.toggleSelection(emptyId);
            assertFalse(activity.selectionMode);

            // Batch delete tags via menu
            activity.enterSelectionMode(emptyId);
            PopupMenu delMenu = activity.showMoreMenu();
            delMenu.getMenu().performIdentifierAction(10, 0);
            AlertDialog confirm = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(confirm);
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            drain();
            assertNull(fixture.db.getTag(emptyId));
            assertNotNull(fixture.db.getTag(usedId));
            assertFalse(activity.selectionMode);
        }
    }

    @Test
    public void groupModeBatchDeleteDeletesGroupsOnlyAndPreservesTags() throws Exception {
        long tag = fixture.db.createTag("保留标签");
        long g1 = new TagGroups(fixture.db).create("组A");
        long g2 = new TagGroups(fixture.db).create("组B");
        new TagGroups(fixture.db).add(g1, tag);
        new TagGroups(fixture.db).add(g2, tag);

        try (ActivityController<TagManagementActivity> host = Robolectric.buildActivity(
                TagManagementActivity.class,
                new Intent(fixture.context, TagManagementActivity.class).putExtra("groups", true)).setup()) {
            TagManagementActivity activity = host.get();
            drain();
            assertEquals(2, activity.rows.size());
            activity.enterSelectionMode(g1);
            activity.toggleSelection(g2);
            PopupMenu menu = activity.showMoreMenu();
            assertEquals(2, menu.getMenu().size());
            assertEquals("编辑标签组", menu.getMenu().getItem(0).getTitle());
            assertFalse(menu.getMenu().getItem(0).isEnabled());
            assertEquals("批量删除", menu.getMenu().getItem(1).getTitle());
            assertTrue(menu.getMenu().getItem(1).isEnabled());
            menu.getMenu().performIdentifierAction(20, 0);
            drain(); // Wait for the smart-album reference check and its confirmation.
            AlertDialog confirm = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(confirm);
            assertTrue(confirm.isShowing());
            assertEquals("批量删除标签组", Shadows.shadowOf(confirm).getTitle());
            assertEquals(2, new TagGroups(fixture.db).groups().size());
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            drain();
            assertTrue(new TagGroups(fixture.db).groups().isEmpty());
            assertNotNull(fixture.db.getTag(tag));
        }
    }

    @Test
    public void batchRenameRulesOrderConflictBlockingAndAtomicCommit() throws Exception {
        // 1. Verify exact 6-rule execution order:
        // removePrefix -> removeSuffix -> find/replace -> addPrefix -> addSuffix -> cleanSpaces
        TagBatchRenameDialog.Spec spec = new TagBatchRenameDialog.Spec(
                "  [角色] ", "  (终版)  ",
                "PRE_", "_suf",
                "old", "NEW",
                true, true);
        assertEquals("[角色] my NEW name (终版)", spec.apply("pre_my   OLD   name_SUF"));

        // 2. Conflict validation: empty name, batch duplicate, existing tag, existing alias
        Models.MediaItem img = fixture.media("batch.png");
        long t1 = fixture.db.addTagToMedia(img.id, "tag_a", "MANUAL", 1);
        long t2 = fixture.db.createTag("tag_b");
        long existing = fixture.db.createTag("taken");
        SearchNameFixture.put(fixture.context, existing, "taken_alias");
        SidecarManager sidecar = new SidecarManager(fixture.context, fixture.db);
        assertTrue(sidecar.exportById(img.id));
        assertEquals("SAVED", fixture.state(img.id));

        TagBatchRenameDialog.Snapshot snap = TagBatchRenameDialog.Snapshot.read(fixture.db.getReadableDatabase());
        List<TagBatchRenameDialog.Target> targets = Arrays.asList(
                new TagBatchRenameDialog.Target(t1, "tag_a"),
                new TagBatchRenameDialog.Target(t2, "tag_b"));

        // Empty name conflict
        TagBatchRenameDialog.Plan emptyPlan = TagBatchRenameDialog.preview(
                Collections.singletonList(new TagBatchRenameDialog.Target(t1, "tag_a")),
                new TagBatchRenameDialog.Spec("", "", "tag_a", "", "", "", false, true),
                snap.existingTags, snap.existingAliases);
        assertFalse(emptyPlan.canApply());
        assertEquals(1, emptyPlan.errorCount);

        // Batch duplicate conflict
        TagBatchRenameDialog.Plan dupPlan = TagBatchRenameDialog.preview(
                targets,
                new TagBatchRenameDialog.Spec("", "", "", "", "a", "b", false, false),
                snap.existingTags, snap.existingAliases);
        assertFalse(dupPlan.canApply());
        assertEquals(2, dupPlan.errorCount);

        // Existing tag conflict
        TagBatchRenameDialog.Plan existingPlan = TagBatchRenameDialog.preview(
                Collections.singletonList(new TagBatchRenameDialog.Target(t1, "tag_a")),
                new TagBatchRenameDialog.Spec("", "", "tag_a", "", "", "", false, false),
                snap.existingTags, snap.existingAliases);
        assertFalse(existingPlan.canApply());
        TagBatchRenameDialog.Plan collideExisting = TagBatchRenameDialog.preview(
                Collections.singletonList(new TagBatchRenameDialog.Target(t1, "tag_a")),
                new TagBatchRenameDialog.Spec("", "", "", "", "tag_a", "taken", false, false),
                snap.existingTags, snap.existingAliases);
        assertFalse(collideExisting.canApply());
        assertEquals("与已有标签重名", collideExisting.items.get(0).error);

        // Existing alias conflict
        TagBatchRenameDialog.Plan collideAlias = TagBatchRenameDialog.preview(
                Collections.singletonList(new TagBatchRenameDialog.Target(t1, "tag_a")),
                new TagBatchRenameDialog.Spec("", "", "", "", "tag_a", "taken_alias", false, false),
                snap.existingTags, snap.existingAliases);
        assertFalse(collideAlias.canApply());
        assertEquals("与已有别名重名", collideAlias.items.get(0).error);

        // Valid batch rename commits atomically and marks affected image PENDING
        TagBatchRenameDialog.Plan validPlan = TagBatchRenameDialog.preview(
                targets,
                new TagBatchRenameDialog.Spec("角色_", "_v2", "tag_", "", "", "", false, true),
                snap.existingTags, snap.existingAliases);
        assertTrue(validPlan.canApply());
        assertEquals(2, validPlan.changedCount);
        assertEquals(2, TagBatchRenameDialog.commit(fixture.db, validPlan.items));
        assertEquals("角色_a_v2", fixture.db.getTag(t1).name);
        assertEquals("角色_b_v2", fixture.db.getTag(t2).name);
        assertEquals("PENDING", fixture.state(img.id));
    }

    private static MotionEvent touchEvent(int action, float x, float y) {
        long now = SystemClock.uptimeMillis();
        return MotionEvent.obtain(now, now, action, x, y, 0);
    }

    private static float rowCenterY(TagManagementActivity activity, int pos) {
        int childIndex = pos - activity.list.getFirstVisiblePosition();
        View child = activity.list.getChildAt(childIndex);
        assertNotNull("Expected visible child at pos " + pos, child);
        return (child.getTop() + child.getBottom()) * 0.5f;
    }

    @Test
    public void multiSelectLongPressRangeSelectDeselectDragAndAutoExitWorkTogether() throws Exception {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            ids.add(fixture.db.createTag(String.format("T%02d", i)));
        }

        try (ActivityController<TagManagementActivity> host =
                     Robolectric.buildActivity(TagManagementActivity.class).setup()) {
            TagManagementActivity activity = host.get();
            drain();
            GalleryInteractionTest.layout(activity.list, 360, 800);
            assertEquals(10, activity.rows.size());
            assertTrue(activity.list.getChildCount() >= 9);

            // 1. Long press row 1 -> enters selection mode with {1}, lift sets anchor=1
            float y1 = rowCenterY(activity, 1);
            activity.list.getChildAt(1).performLongClick();
            assertTrue(activity.selectionMode);
            assertTrue(activity.selectionDrag.isActive());
            assertEquals(Collections.singleton(ids.get(1)), activity.selected);
            assertEquals("1 / 10 ▾", activity.titleView.getText().toString());
            MotionEvent up1 = touchEvent(MotionEvent.ACTION_UP, 100f, y1);
            assertTrue(activity.list.dispatchTouchEvent(up1));
            up1.recycle();
            assertFalse(activity.selectionDrag.isActive());
            assertEquals(ids.get(1), activity.selectionDrag.anchorKey());

            // 2. Long press unselected row 6 -> instantly selects range [1..6], lift sets anchor=6
            float y6 = rowCenterY(activity, 6);
            activity.list.getChildAt(6).performLongClick();
            Set<Long> expected1To6 = new HashSet<>(ids.subList(1, 7));
            assertEquals(expected1To6, activity.selected);
            assertEquals("6 / 10 ▾", activity.titleView.getText().toString());
            MotionEvent up6 = touchEvent(MotionEvent.ACTION_UP, 100f, y6);
            assertTrue(activity.list.dispatchTouchEvent(up6));
            up6.recycle();
            assertEquals(ids.get(6), activity.selectionDrag.anchorKey());

            // 3. Long press selected row 4 -> instantly deselects range [4..6], leaving {1,2,3}, anchor=4
            float y4 = rowCenterY(activity, 4);
            activity.list.getChildAt(4).performLongClick();
            Set<Long> expected1To3 = new HashSet<>(ids.subList(1, 4));
            assertEquals(expected1To3, activity.selected);
            assertEquals("3 / 10 ▾", activity.titleView.getText().toString());
            MotionEvent up4 = touchEvent(MotionEvent.ACTION_UP, 100f, y4);
            assertTrue(activity.list.dispatchTouchEvent(up4));
            up4.recycle();
            assertEquals(ids.get(4), activity.selectionDrag.anchorKey());

            // 4. Long press unselected row 5 and drag down to 8, then retract up to 6
            float y8 = rowCenterY(activity, 8);
            activity.list.getChildAt(5).performLongClick();
            assertEquals(new HashSet<>(ids.subList(1, 6)), activity.selected);

            MotionEvent move8 = touchEvent(MotionEvent.ACTION_MOVE, 100f, y8);
            assertTrue(activity.list.dispatchTouchEvent(move8));
            move8.recycle();
            assertEquals(new HashSet<>(ids.subList(1, 9)), activity.selected);
            assertEquals("8 / 10 ▾", activity.titleView.getText().toString());

            MotionEvent move6 = touchEvent(MotionEvent.ACTION_MOVE, 100f, y6);
            assertTrue(activity.list.dispatchTouchEvent(move6));
            move6.recycle();
            assertEquals(new HashSet<>(ids.subList(1, 7)), activity.selected);
            assertEquals("6 / 10 ▾", activity.titleView.getText().toString());

            MotionEvent upDrag = touchEvent(MotionEvent.ACTION_UP, 100f, y6);
            assertTrue(activity.list.dispatchTouchEvent(upDrag));
            upDrag.recycle();
            assertEquals(ids.get(6), activity.selectionDrag.anchorKey());

            // 5. Long press selected row 1 -> deselects [1..6] -> empty -> lift auto-exits selection mode
            activity.list.getChildAt(1).performLongClick();
            assertTrue(activity.selected.isEmpty());
            MotionEvent upEmpty = touchEvent(MotionEvent.ACTION_UP, 100f, y1);
            assertTrue(activity.list.dispatchTouchEvent(upEmpty));
            upEmpty.recycle();
            assertFalse(activity.selectionMode);
            assertNull(activity.selectionDrag.anchorKey());
        }
    }

    @Test
    public void multiSelectAnchorFallbackFastScrollGutterAndGroupModeWorkCorrectly() throws Exception {
        List<Long> tagIds = new ArrayList<>();
        tagIds.add(fixture.db.createTag("Alpha_0"));
        tagIds.add(fixture.db.createTag("Keep_1"));
        tagIds.add(fixture.db.createTag("Keep_2"));
        tagIds.add(fixture.db.createTag("Keep_3"));

        try (ActivityController<TagManagementActivity> host =
                     Robolectric.buildActivity(TagManagementActivity.class).setup()) {
            TagManagementActivity activity = host.get();
            drain();
            GalleryInteractionTest.layout(activity.list, 360, 600);
            assertTrue(activity.list instanceof SafeFastScrollListView);
            SafeFastScrollListView safeList = (SafeFastScrollListView) activity.list;

            // Fast-scroll 8dp right gutter stays completely unblocked when drag is inactive
            MotionEvent gutterDown = touchEvent(MotionEvent.ACTION_DOWN, 358f, 120f);
            safeList.dispatchTouchEvent(gutterDown);
            gutterDown.recycle();
            assertFalse(activity.selectionDrag.isActive());
            assertTrue(safeList.isAllowingFastScrollGesture());
            MotionEvent gutterCancel = touchEvent(MotionEvent.ACTION_CANCEL, 358f, 120f);
            safeList.dispatchTouchEvent(gutterCancel);
            gutterCancel.recycle();

            // Select Keep_1, then tap Alpha_0 so anchor = Alpha_0; filter to "Keep_" so Alpha_0 disappears
            activity.enterSelectionMode(tagIds.get(1));
            activity.toggleSelection(tagIds.get(0));
            assertEquals(tagIds.get(0), activity.selectionDrag.anchorKey());
            activity.currentQuery = "Keep_";
            activity.applyFilterAndSort();
            drain();
            GalleryInteractionTest.layout(activity.list, 360, 600);
            assertEquals(3, activity.rows.size());
            assertTrue(activity.selectionMode);
            assertEquals(Collections.singleton(tagIds.get(1)), activity.selected);

            // Anchor (Alpha_0) is invisible: long-pressing Keep_3 (index 2) falls back to Keep_3 itself
            activity.selectionDrag.begin(2);
            MotionEvent up = touchEvent(MotionEvent.ACTION_UP, 100f, 150f);
            safeList.dispatchTouchEvent(up);
            up.recycle();
            assertEquals(new HashSet<>(Arrays.asList(tagIds.get(1), tagIds.get(3))), activity.selected);
            assertEquals(tagIds.get(3), activity.selectionDrag.anchorKey());

            // Verify 72dp edge auto-scroll velocity curve (160~1400 dp/s)
            int edge = activity.selectionDrag.edgeZonePx();
            assertEquals(Ui.dp(activity, 72), edge);
            assertEquals(0f, AbsListViewSelectionDrag.autoScrollVelocityDpPerSec(300f, 600, edge), 0.001f);
            assertTrue(AbsListViewSelectionDrag.autoScrollVelocityDpPerSec(10f, 600, edge) <= -160f);
            assertTrue(AbsListViewSelectionDrag.autoScrollVelocityDpPerSec(590f, 600, edge) >= 160f);
            assertEquals(1400f, AbsListViewSelectionDrag.autoScrollVelocityDpPerSec(700f, 600, edge), 0.1f);
        }

        // Group management mode also supports long-press range select & deselect
        TagGroups groups = new TagGroups(fixture.db);
        long g0 = groups.create("组0");
        long g1 = groups.create("组1");
        long g2 = groups.create("组2");
        long g3 = groups.create("组3");
        try (ActivityController<TagManagementActivity> host = Robolectric.buildActivity(
                TagManagementActivity.class,
                new Intent(fixture.context, TagManagementActivity.class).putExtra("groups", true)).setup()) {
            TagManagementActivity activity = host.get();
            drain();
            GalleryInteractionTest.layout(activity.list, 360, 600);
            assertEquals(4, activity.rows.size());

            activity.selectionDrag.begin(0);
            MotionEvent up0 = touchEvent(MotionEvent.ACTION_UP, 100f, 30f);
            activity.list.dispatchTouchEvent(up0);
            up0.recycle();

            activity.selectionDrag.begin(3);
            MotionEvent up3 = touchEvent(MotionEvent.ACTION_UP, 100f, 200f);
            activity.list.dispatchTouchEvent(up3);
            up3.recycle();

            assertEquals(new HashSet<>(Arrays.asList(g0, g1, g2, g3)), activity.selected);
            assertEquals("4 / 4 ▾", activity.titleView.getText().toString());
        }
    }
}
