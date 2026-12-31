package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.Switch;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.grid.MediaRecyclerAdapter;
import com.animeshelf.app.grid.MediaRecyclerView;
import com.animeshelf.app.rename.RenameDialog;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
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
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowPopupMenu;
import org.robolectric.shadows.ShadowToast;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class InteractionEnhancementsTest {
    private Context context;
    private AppDatabase db;
    private long day1a, day1b, day2a;

    @Before
    public void setup() throws Exception {
        new ActivitySmokeTest().setup();
        context = RuntimeEnvironment.getApplication();
        db = AppDatabase.get(context);
        context.getSharedPreferences("display", 0).edit().clear().apply();

        long day1 = 1710000000000L; // 2024-03-09
        long day2 = day1 + 86_400_000L * 2; // 2024-03-11
        day1a = insertMedia("a1.jpg", day1);
        day1b = insertMedia("a2.jpg", day1 + 1000L);
        day2a = insertMedia("b1.jpg", day2);
    }

    private long insertMedia(String name, long modified) {
        Models.MediaItem m = new Models.MediaItem();
        m.name = name;
        m.uri = "content://enhance/" + name;
        m.relativePath = "Pictures/Test/";
        m.dateModified = modified;
        m.size = 4096;
        return db.upsertMedia(m);
    }

    private static Object field(Object owner, String name) throws Exception {
        Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    private static void drain(PagedGrid pager) throws Exception {
        for (int i = 0; i < 3; i++) {
            pager.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }

    private static void settle() {
        for (int i = 0; i < 4; i++) {
            ActivitySmokeTest.drain();
        }
    }

    private static boolean containsEditText(View root) {
        if (root instanceof EditText) return true;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (containsEditText(g.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private static boolean containsExactText(View root, String text) {
        if (root instanceof TextView && text.contentEquals(((TextView) root).getText())) return true;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (containsExactText(g.getChildAt(i), text)) return true;
            }
        }
        return false;
    }

    @Test
    public void repeatedFlingRequestsFinishOnceAndReverseOrSnapImmediately() throws Exception {
        try (ActivityController<MainActivity> host = Robolectric.buildActivity(
                MainActivity.class, new Intent(context, MainActivity.class).putExtra("section", 0)).setup()) {
            MainActivity a = host.get();
            View bar = a.findViewById(R.id.bottomNavContainer);
            bar.layout(0, 0, 360, 60);
            int[] starts = {0};
            bar.animate().setListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationStart(android.animation.Animator animation) { starts[0]++; }
            });
            for (int step = 0; step < 12; step++) {
                a.setBottomNavAutoHidden(true, true);
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20));
            }
            assertEquals(1, starts[0]);
            assertEquals(60f, bar.getTranslationY(), 0.01f);
            assertEquals(0f, bar.getAlpha(), 0.01f);
            a.setBottomNavAutoHidden(false, true);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50));
            a.setBottomNavAutoHidden(true, true);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200));
            assertEquals(3, starts[0]);
            assertEquals(60f, bar.getTranslationY(), 0.01f);
            bar.layout(0, 0, 360, 75);
            a.setBottomNavAutoHidden(true, true);
            a.setBottomNavAutoHidden(true, false);
            assertEquals(75f, bar.getTranslationY(), 0.01f);
            a.setBottomNavAutoHidden(false, false);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200));
            assertEquals(0f, bar.getTranslationY(), 0.01f);
            assertEquals(1f, bar.getAlpha(), 0.01f);
            bar.animate().setListener(null);
        }
    }

    @Test
    public void floatingCapsuleAndResponsiveBottomNavScrollAndSelectionSwap() throws Exception {
        // Seed enough items so photosGrid is scrollable
        for (int i = 0; i < 40; i++) {
            insertMedia("extra_" + i + ".jpg", 1700000000000L + i * 1000L);
        }
        try (ActivityController<MainActivity> host = Robolectric.buildActivity(
                MainActivity.class, new Intent(context, MainActivity.class).putExtra("section", 0)).setup()) {
            MainActivity activity = host.get();
            PagedGrid pager = (PagedGrid) field(activity, "photosPager");
            MediaAdapter adapter = (MediaAdapter) field(activity, "photosAdapter");
            MediaRecyclerView grid = (MediaRecyclerView) field(activity, "photosGrid");
            LinearLayout selectionBar = (LinearLayout) field(activity, "selectionBar");
            View bottomNavContainer = activity.findViewById(R.id.bottomNavContainer);
            drain(pager);

            // Floating rounded capsule style verified
            assertTrue("Selection bar should use rounded capsule GradientDrawable",
                    selectionBar.getBackground() instanceof GradientDrawable);
            assertTrue("Selection bar should have floating elevation", selectionBar.getElevation() > 0f);
            assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, selectionBar.getLayoutParams().width);

            // Default entry: bottom nav visible
            assertFalse(activity.isBottomNavAutoHidden());
            assertEquals(0f, bottomNavContainer.getTranslationY(), 0.01f);

            // Finger-linked 1:1 tracking during DRAGGING
            List<RecyclerView.OnScrollListener> listeners =
                    org.robolectric.util.ReflectionHelpers.getField(grid, "mScrollListeners");
            assertNotNull(listeners);
            assertFalse(listeners.isEmpty());
            java.util.function.IntConsumer dispatchState = state -> {
                for (RecyclerView.OnScrollListener l : listeners) l.onScrollStateChanged(grid, state);
            };
            java.util.function.IntConsumer dispatchDy = dy -> {
                for (RecyclerView.OnScrollListener l : listeners) l.onScrolled(grid, 0, dy);
            };

            dispatchState.accept(RecyclerView.SCROLL_STATE_DRAGGING);
            dispatchDy.accept(24);
            assertEquals(24f, bottomNavContainer.getTranslationY(), 0.5f);
            dispatchDy.accept(-10);
            assertEquals(14f, bottomNavContainer.getTranslationY(), 0.5f);

            // Immediate scroll-down hide & scroll-up reveal
            dispatchState.accept(RecyclerView.SCROLL_STATE_IDLE);
            dispatchDy.accept(20);
            assertTrue("Scrolling down should immediately hide bottom nav", activity.isBottomNavAutoHidden());
            dispatchDy.accept(-20);
            assertFalse("Scrolling up should immediately reveal bottom nav", activity.isBottomNavAutoHidden());

            // Multi-select swaps bottom nav out for floating capsule, and exiting keeps bottom nav hidden
            adapter.setSelectionMode(true);
            adapter.toggle(day1a);
            org.robolectric.util.ReflectionHelpers.callInstanceMethod(activity, "updateSelectionBar");
            assertTrue("Entering multi-select should hide bottom nav", activity.isBottomNavAutoHidden());
            assertEquals(View.VISIBLE, selectionBar.getVisibility());

            adapter.setSelectionMode(false);
            org.robolectric.util.ReflectionHelpers.callInstanceMethod(activity, "updateSelectionBar");
            assertTrue("Exiting multi-select should keep bottom nav hidden until scroll up",
                    activity.isBottomNavAutoHidden());

            // Scrolling up after exiting multi-select reveals bottom nav again
            dispatchDy.accept(-20);
            assertFalse("Scrolling up after exiting multi-select reveals bottom nav",
                    activity.isBottomNavAutoHidden());
        }
    }

    @Test
    public void groupHeaderVisibilityToggleAndLongPressSelectAllGroup() throws Exception {
        try (ActivityController<MainActivity> host = Robolectric.buildActivity(
                MainActivity.class, new Intent(context, MainActivity.class).putExtra("section", 0)).setup()) {
            MainActivity activity = host.get();
            PagedGrid pager = (PagedGrid) field(activity, "photosPager");
            MediaAdapter adapter = (MediaAdapter) field(activity, "photosAdapter");
            MediaRecyclerView grid = (MediaRecyclerView) field(activity, "photosGrid");
            drain(pager);

            // Default: group headers shown (2 distinct dates => 2 headers)
            List<MediaRecyclerAdapter.Entry> entries = grid.recyclerAdapter().getCurrentList();
            List<MediaRecyclerAdapter.Entry> headers = new ArrayList<>();
            for (MediaRecyclerAdapter.Entry e : entries) {
                if (e.header) headers.add(e);
            }
            assertEquals(2, headers.size());

            // Simulate long-press on the day1 header (which has 2 items: day1a and day1b)
            MediaRecyclerAdapter.Entry day1Header = headers.get(1);
            assertEquals(2, day1Header.count);
            MediaGroupHeader dummyHeader = new MediaGroupHeader(activity);
            @SuppressWarnings("unchecked")
            java.util.function.BiConsumer<String, View> groupListener =
                    (java.util.function.BiConsumer<String, View>) org.robolectric.util.ReflectionHelpers.getField(
                            grid.recyclerAdapter(), "onGroupLongClick");
            assertNotNull("Normal media grid must wire group long-press listener", groupListener);
            groupListener.accept(day1Header.key, dummyHeader);
            drain(pager);

            assertTrue("Long-pressing group header should enter multi-select mode", adapter.isSelectionMode());
            assertEquals(2, adapter.getSelected().size());
            assertTrue(adapter.getSelected().contains(day1a));
            assertTrue(adapter.getSelected().contains(day1b));
            assertFalse(adapter.getSelected().contains(day2a));

            // Long-pressing the same group header again deselects the group and exits selection mode
            groupListener.accept(day1Header.key, dummyHeader);
            drain(pager);
            assertFalse("Second long-press on selected group must deselect it", adapter.isSelectionMode());
            assertTrue(adapter.getSelected().isEmpty());

            // Now turn OFF showMediaGroupHeaders in prefs and resume -> headers disappear, flat continuous sort
            host.pause();
            context.getSharedPreferences("display", 0).edit().putBoolean("showMediaGroupHeaders", false).apply();
            host.resume();
            drain(pager);

            List<MediaRecyclerAdapter.Entry> flatEntries = grid.recyclerAdapter().getCurrentList();
            for (MediaRecyclerAdapter.Entry e : flatEntries) {
                assertFalse("Group headers must be hidden when showMediaGroupHeaders is false", e.header);
            }
            assertEquals(3, flatEntries.size());
            // Default modified DESC order: day2a, day1b, day1a
            assertEquals(day2a, flatEntries.get(0).media.id);
            assertEquals(day1b, flatEntries.get(1).media.id);
            assertEquals(day1a, flatEntries.get(2).media.id);
        }
    }

    private static List<TextView> visibleChips(RecyclerView recycler) {
        List<TextView> out = new ArrayList<>();
        for (int i = 0; i < recycler.getChildCount(); i++) {
            View row = recycler.getChildAt(i);
            if (row instanceof ViewGroup) {
                ViewGroup rowGroup = (ViewGroup) row;
                for (int j = 0; j < rowGroup.getChildCount(); j++) {
                    View child = rowGroup.getChildAt(j);
                    if (child instanceof TextView && child.getVisibility() == View.VISIBLE) {
                        out.add((TextView) child);
                    }
                }
            }
        }
        return out;
    }

    @Test
    public void viewerTagSheetSpaceMaximizedLayoutGroupMemoryAndContinuousAutoAdvance() throws Exception {
        long t1 = db.createTag("白发");
        long t2 = db.createTag("双马尾");
        long t3 = db.createTag("风景");
        TagColors.save(db, t1, 0xff5eafe8);
        TagColors.save(db, t2, 0xffdf748c);
        TagGroups groups = new TagGroups(db);
        long gCharacter = groups.create("角色特征");
        long gScene = groups.create("场景");
        groups.add(gCharacter, t1);
        groups.add(gCharacter, t2);
        groups.add(gScene, t3);

        try (ActivityController<ViewerActivity> host = Robolectric.buildActivity(
                ViewerActivity.class,
                new Intent(context, ViewerActivity.class).putExtra("ids", new long[]{day1a, day1b, day2a})).setup()) {
            settle();
            ViewerActivity viewer = host.get();
            viewer.openQuickTagSheet();
            viewer.tagSheetForTest().awaitPendingWorkForTest();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            View overlay = viewer.findViewById(R.id.tagSheetOverlay);
            assertNotNull("ViewerTagSheet overlay should be attached", overlay);
            // Strictly NO search EditText, has "快速打标签" title to the left of x / y counter
            assertFalse("ViewerTagSheet must NOT contain a search box", containsEditText(overlay));
            TextView sheetTitle = viewer.findViewById(R.id.tagSheetTitle);
            assertNotNull("ViewerTagSheet should show 快速打标签 title", sheetTitle);
            assertEquals("快速打标签", sheetTitle.getText().toString());

            // Row 1: 快速打标签 + x / y + auto-advance switch + full editor button
            TextView counter = viewer.findViewById(R.id.tagSheetCounter);
            Switch autoAdvance = viewer.findViewById(R.id.tagSheetAutoAdvance);
            TextView fullEdit = viewer.findViewById(R.id.tagSheetFullEditor);
            ViewGroup row1 = (ViewGroup) sheetTitle.getParent();
            assertEquals(row1, counter.getParent());
            assertTrue("Title must appear left of counter", row1.indexOfChild(sheetTitle) < row1.indexOfChild(counter));
            assertEquals("1 / 3", counter.getText().toString());
            assertFalse(autoAdvance.isChecked());
            assertEquals("完整编辑", fullEdit.getText().toString());

            // Row 2: Group selector + Prev/Next
            TextView groupSelector = viewer.findViewById(R.id.tagSheetGroupSelector);
            TextView prevBtn = viewer.findViewById(R.id.tagSheetPrev);
            TextView nextBtn = viewer.findViewById(R.id.tagSheetNext);
            assertFalse(prevBtn.isEnabled());
            assertTrue(nextBtn.isEnabled());

            // Switch group to "场景" and verify memory + chip update
            groupSelector.performClick();
            PopupMenu groupMenu = ShadowPopupMenu.getLatestPopupMenu();
            assertNotNull(groupMenu);
            assertEquals(3, groupMenu.getMenu().size()); // 场景, 角色特征, 全部标签
            int sceneIdx = -1;
            int charIdx = -1;
            for (int i = 0; i < groupMenu.getMenu().size(); i++) {
                String title = groupMenu.getMenu().getItem(i).getTitle().toString();
                if ("场景".equals(title)) sceneIdx = i;
                if ("角色特征".equals(title)) charIdx = i;
            }
            assertTrue(sceneIdx >= 0 && charIdx >= 0);
            groupMenu.getMenu().performIdentifierAction(sceneIdx, 0);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(gScene, context.getSharedPreferences("display", 0)
                    .getLong(ViewerTagSheet.PREF_SELECTED_GROUP, -99));
            RecyclerView chips = viewer.findViewById(R.id.tagSheetChips);
            assertNotNull("tagSheetChips should be a virtualized RecyclerView", chips);
            List<TextView> sceneChips = visibleChips(chips);
            assertEquals(1, sceneChips.size());
            assertEquals("风景", sceneChips.get(0).getText().toString());

            // Switch to "角色特征"
            groupSelector.performClick();
            ShadowPopupMenu.getLatestPopupMenu().getMenu().performIdentifierAction(charIdx, 0);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            List<TextView> charChips = visibleChips(chips);
            assertEquals(2, charChips.size());

            // Tap first chip (auto-advance OFF): compact chip with NO dot/checkmark icon,
            // optimistic instant UI update + async single-transaction DB persistence
            TextView chip1 = charChips.get(0);
            long chip1TagId = (Long) chip1.getTag();
            assertFalse("Unselected chip must not contain ● prefix", chip1.getText().toString().startsWith("●"));
            chip1.performClick();
            assertTrue("Optimistic chip selection must be immediate", chip1.isSelected());
            assertFalse("Selected chip must not contain ✓ prefix", chip1.getText().toString().startsWith("✓"));
            TextView viewerTagsBar = viewer.findViewById(R.id.viewerTags);
            assertEquals(chip1.getText().toString(), viewerTagsBar.getText().toString());
            viewer.tagSheetForTest().awaitPendingWorkForTest();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, db.getTagsForMedia(day1a).size());
            assertEquals(chip1TagId, db.getTagsForMedia(day1a).get(0).id);
            assertEquals("1 / 3", counter.getText().toString());

            // Click Next button: smoothly switches to image 2 while keeping sheet open
            nextBtn.performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350));
            assertNotNull("Sheet must stay open when navigating", viewer.findViewById(R.id.tagSheetOverlay));
            assertEquals("2 / 3", counter.getText().toString());
            assertTrue(prevBtn.isEnabled());
            TextView chip1Image2 = visibleChips(chips).get(0);
            assertFalse("Image 2 does not have tag yet", chip1Image2.isSelected());

            // Enable auto-advance switch (persists to shared pref with ToolsActivity)
            autoAdvance.performClick();
            assertTrue(context.getSharedPreferences("display", 0)
                    .getBoolean(ViewerTagSheet.PREF_AUTO_ADVANCE, false));

            // Tap chip on image 2 -> immediately saves AND auto-advances to image 3 without closing sheet!
            chip1Image2.performClick();
            viewer.tagSheetForTest().awaitPendingWorkForTest();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
            assertEquals(1, db.getTagsForMedia(day1b).size());
            assertNotNull("Sheet must stay open after auto-advance", viewer.findViewById(R.id.tagSheetOverlay));
            assertEquals("3 / 3", counter.getText().toString());
            assertFalse("Next button disabled on last image", nextBtn.isEnabled());

            // Clicking Full edit opens TagEditorActivity
            fullEdit.performClick();
            Intent started = Shadows.shadowOf(viewer).getNextStartedActivity();
            assertNotNull(started);
            assertEquals(TagEditorActivity.class.getName(), started.getComponent().getClassName());

            // Pressing back dismisses sheet without finishing ViewerActivity
            viewer.onBackPressed();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250));
            assertNull(viewer.findViewById(R.id.tagSheetOverlay));
            assertFalse(viewer.isFinishing());

            // Reopening reuses the exact same view tree (zero view re-inflation)
            viewer.openQuickTagSheet();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            View reopenedOverlay = viewer.findViewById(R.id.tagSheetOverlay);
            assertSame("Reopening ViewerTagSheet must reuse cached overlay view tree", overlay, reopenedOverlay);
        }
    }

    @Test
    public void tagCatalogCacheInvalidatesAcrossAllTagAndGroupMutations() {
        TagCatalogCache.invalidate();
        long t1 = db.createTag("初始标签");
        long t2 = db.createTag("常用标签");
        TagGroups groups = new TagGroups(db);
        long gid = groups.saveDefinition(0, "分组一", Arrays.asList(t1), 1, 0);

        TagCatalogCache.Snapshot snap1 = TagCatalogCache.snapshot(db);
        assertSame("Unchanged catalog must hit resident snapshot cache", snap1, TagCatalogCache.snapshot(db));
        assertEquals(2, snap1.allTags.size());
        assertEquals(1, snap1.groups.size());
        assertEquals(1, snap1.fixedGroupTags.get(gid).size());

        // Dynamic recent shortcut works via tagsLite with LIMIT
        TagGroups.recordUse(db, t2, System.currentTimeMillis());
        List<Models.Tag> withRecent = groups.tagsLite(gid);
        assertEquals(2, withRecent.size());
        assertEquals(t1, withRecent.get(0).id);
        assertEquals(t2, withRecent.get(1).id);

        // Color change invalidates cache
        TagColors.save(db, t1, 0xff22c1dd);
        TagCatalogCache.Snapshot snap2 = TagCatalogCache.snapshot(db);
        assertNotSame(snap1, snap2);
        assertEquals(0xff22c1dd, snap2.tagsById.get(t1).color);

        // Rename invalidates cache
        assertTrue(db.renameTag(t1, "改名标签"));
        TagCatalogCache.Snapshot snap3 = TagCatalogCache.snapshot(db);
        assertNotSame(snap2, snap3);
        assertEquals("改名标签", snap3.tagsById.get(t1).name);

        // Group membership change invalidates cache
        groups.add(gid, t2);
        TagCatalogCache.Snapshot snap4 = TagCatalogCache.snapshot(db);
        assertNotSame(snap3, snap4);
        assertEquals(2, snap4.fixedGroupTags.get(gid).size());

        // Tag deletion invalidates cache
        db.deleteTag(t2);
        TagCatalogCache.Snapshot snap5 = TagCatalogCache.snapshot(db);
        assertNotSame(snap4, snap5);
        assertEquals(1, snap5.allTags.size());
        assertEquals(1, snap5.fixedGroupTags.get(gid).size());
    }

    @Test
    public void multiSelectFavoriteShowsToastOnlyWithoutExtraDialogOrSnackbar() throws Exception {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = host.get();
            ShadowToast.reset();
            ShadowAlertDialog.reset();
            SelectionUi.favorite(a, Arrays.asList(day1a, day1b), null);
            ActivitySmokeTest.drain();
            assertTrue(db.getMedia(day1a).favorite);
            assertTrue(db.getMedia(day1b).favorite);
            assertNotNull("Favorite action should show a toast", ShadowToast.getTextOfLatestToast());
            assertNull("Favorite action must not pop up an extra dialog", ShadowAlertDialog.getLatestAlertDialog());
            assertFalse("Favorite action must not show an extra undo banner",
                    containsExactText(a.findViewById(android.R.id.content), a.getString(R.string.action_undo)));
        }
    }

    @Test
    public void mediaDetailsLongPressTitleCopiesFilenameAndFolderAndTagChipsOpenGallery() throws Exception {
        long tagId = db.createTag("风景");
        db.addTagToMedia(day1a, tagId, "MANUAL", 1.0);
        Models.MediaItem media = db.getMedia(day1a);
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = host.get();
            MediaDetails details = MediaDetails.read(a, db, media);
            details.show(a);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(dialog);
            View decor = dialog.getWindow().getDecorView();

            // Long-pressing the title copies the filename
            View titleView = ActivitySmokeTest.text(decor, media.name);
            assertNotNull("Dialog title should be found", titleView);
            assertTrue("Long-press on title must copy filename", titleView.performLongClick());
            ClipboardManager cb = a.getSystemService(ClipboardManager.class);
            assertNotNull(cb.getPrimaryClip());
            assertEquals(media.name, cb.getPrimaryClip().getItemAt(0).getText().toString());

            // Click folder chip -> opens GalleryActivity in folder mode
            View folderChip = decor.findViewWithTag("folder_chip");
            assertNotNull("Details must contain clickable folder chip", folderChip);
            assertTrue(folderChip.performClick());
            Intent folderIntent = Shadows.shadowOf(a).getNextStartedActivity();
            assertNotNull(folderIntent);
            assertEquals(GalleryActivity.class.getName(), folderIntent.getComponent().getClassName());
            assertEquals("folder", folderIntent.getStringExtra("mode"));

            // Click tag chip -> opens GalleryActivity in tag mode
            View tagChip = decor.findViewWithTag(tagId);
            assertNotNull("Details must contain clickable tag chip", tagChip);
            assertTrue(tagChip.performClick());
            Intent tagIntent = Shadows.shadowOf(a).getNextStartedActivity();
            assertNotNull(tagIntent);
            assertEquals(GalleryActivity.class.getName(), tagIntent.getComponent().getClassName());
            assertEquals("tag", tagIntent.getStringExtra("mode"));
            assertEquals(tagId, tagIntent.getLongExtra("id", 0));
        }
    }

    @Test
    public void tagBrowserGroupTitleMatchesMainToolbarTitleSize() {
        try (ActivityController<MainActivity> host = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity main = host.get();
            TextView mainTitle = main.findViewById(R.id.title);
            TagBrowser browser = new TagBrowser(main, db, TagGroups.ALL, id -> {});
            assertEquals(mainTitle.getTextSize(), browser.groupButton.getTextSize(), 0.5f);
            assertEquals(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 18,
                    main.getResources().getDisplayMetrics()), browser.groupButton.getTextSize(), 0.5f);
        }
    }

    @Test
    public void renameDialogFieldUsesWrapContentAndAtLeast52dpHeight() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = host.get();
            LinearLayout body = new LinearLayout(a);
            body.setOrientation(LinearLayout.VERTICAL);
            EditText input = RenameDialog.field(a, body, "新文件名", "1234567890", false);
            assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, input.getLayoutParams().height);
            assertTrue(input.getMinimumHeight() >= Ui.dp(a, 52));
            assertTrue(input.getIncludeFontPadding());
        }
    }

    @Test
    public void fileJobsDetailShowsBlackPlaceholderForMissingMediaAndOpensViewerForLiveMedia() throws Exception {
        File liveFile = new File(context.getCacheDir(), "file-job-live.jpg");
        try (FileOutputStream out = new FileOutputStream(liveFile)) {
            out.write(new byte[]{1, 2, 3, 4});
        }
        Models.MediaItem live = new Models.MediaItem();
        live.uri = "content://media/external/images/media/901";
        live.name = "live_photo.jpg";
        live.relativePath = "Pictures/Jobs/";
        live.path = liveFile.getAbsolutePath();
        live.mime = "image/jpeg";
        live.volume = "primary";
        live.dateModified = 1710200000000L;
        long liveId = db.upsertMedia(live);

        Models.MediaItem deleted = new Models.MediaItem();
        deleted.uri = "content://media/external/images/media/902";
        deleted.name = "deleted_photo.jpg";
        deleted.relativePath = "Pictures/Jobs/";
        deleted.path = new File(context.getCacheDir(), "does-not-exist-902.jpg").getAbsolutePath();
        deleted.mime = "image/jpeg";
        deleted.volume = "primary";
        deleted.dateModified = 1710200001000L;
        long deletedId = db.upsertMedia(deleted);

        FileJobs jobs = FileJobs.get(context);
        String taskId = jobs.create("COPY", Arrays.asList(liveId, deletedId), null);
        db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?", new Object[]{deletedId});

        try (ActivityController<FileJobsActivity> host = Robolectric.buildActivity(
                FileJobsActivity.class, new Intent(context, FileJobsActivity.class).putExtra("task", taskId)).setup()) {
            ActivitySmokeTest.drain();
            FileJobsActivity a = host.get();

            ImageView liveThumb = findImageByDesc(a.body, live.name);
            assertNotNull("Live file item must show left thumbnail", liveThumb);
            assertNull("A removed filename must not leak into accessibility text", findImageByDesc(a.body, deleted.name));
            assertFalse(containsExactText(a.body, deleted.name));
            ImageView deletedThumb = null;
            for (int i = 0; i < a.body.getChildCount(); i++) {
                if (a.body.getChildAt(i) instanceof ViewGroup row && containsExactText(row, "不可见或已移除的媒体")) {
                    for (int j = 0; j < row.getChildCount(); j++) {
                        if (row.getChildAt(j) instanceof ImageView thumb) deletedThumb = thumb;
                    }
                }
            }
            assertNotNull("Deleted file item must still show left thumbnail placeholder", deletedThumb);
            assertNull(deletedThumb.getContentDescription());
            assertEquals(Color.BLACK, ((ColorDrawable) deletedThumb.getBackground()).getColor());
            assertFalse("Deleted media thumbnail must not open viewer", deletedThumb.isClickable());
            assertTrue("Live media thumbnail must be clickable", liveThumb.isClickable());

            assertTrue(liveThumb.performClick());
            ActivitySmokeTest.drain(); // openTaskMedia rechecks visibility on the read queue.
            Intent started = Shadows.shadowOf(a).getNextStartedActivity();
            assertNotNull(started);
            assertEquals(ViewerActivity.class.getName(), started.getComponent().getClassName());
            assertEquals(liveId, started.getLongExtra("selectedId", 0));
            assertArrayEquals(new long[]{liveId}, started.getLongArrayExtra("ids"));
        } finally {
            assertTrue(liveFile.delete() || !liveFile.exists());
        }
    }

    @Test
    public void mediaDetailsUsesStructuredVisualHierarchyAndSplitsRatingAndFavoriteRows() throws Exception {
        String longPath = "/storage/emulated/0/Pictures/AnimeShelf/VeryLongCollectionName/2026/hero_01.jpg";
        db.getWritableDatabase().execSQL(
                "UPDATE media SET rating=4, favorite=1, path=? WHERE id=?",
                new Object[]{longPath, day1a});
        Models.MediaItem media = db.getMedia(day1a);
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = host.get();
            MediaDetails details = MediaDetails.read(a, db, media);
            assertTrue("Plain text copy should have Rating on its own line",
                    details.basic.contains("\n" + a.getString(R.string.details_rating, 4) + "\n"));
            assertTrue("Plain text copy should have Favorite on its own line",
                    details.basic.contains("\n" + a.getString(R.string.details_favorite, a.getString(R.string.common_yes)) + "\n"));

            details.show(a);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(dialog);
            View decor = dialog.getWindow().getDecorView();

            View fileCard = decor.findViewWithTag("details_file_card");
            View locationCard = decor.findViewWithTag("details_location_card");
            assertNotNull("Basic tab must show structured File Info card", fileCard);
            assertNotNull("Basic tab must show dedicated Location card", locationCard);

            View ratingRow = fileCard.findViewWithTag("detail_row_rating");
            View favoriteRow = fileCard.findViewWithTag("detail_row_favorite");
            assertNotNull("Rating must have its own dedicated row", ratingRow);
            assertNotNull("Favorite must have its own dedicated row", favoriteRow);
            assertNotSame("Rating and Favorite must be separate rows", ratingRow, favoriteRow);

            TextView ratingVal = ratingRow.findViewWithTag("detail_value");
            TextView favoriteVal = favoriteRow.findViewWithTag("detail_value");
            assertEquals("Rating shows 5 stars without x/5 suffix", "★★★★☆", ratingVal.getText().toString());
            assertEquals("Rating stars sync color with normal text", a.getColor(R.color.text), ratingVal.getCurrentTextColor());
            assertEquals("Favorite shows plain text without star icon", a.getString(R.string.details_favorite_yes), favoriteVal.getText().toString());
            assertEquals("Favorite text syncs color with normal text", a.getColor(R.color.text), favoriteVal.getCurrentTextColor());

            TextView dimLabel = fileCard.findViewWithTag("detail_row_dimensions").findViewWithTag("detail_label");
            TextView dimValue = fileCard.findViewWithTag("detail_row_dimensions").findViewWithTag("detail_value");
            assertNotNull(dimLabel);
            assertNotNull(dimValue);
            assertTrue("Value text should be larger than muted label text",
                    dimValue.getTextSize() > dimLabel.getTextSize());
            assertNotEquals("Label and value should use distinct text colors",
                    dimLabel.getCurrentTextColor(), dimValue.getCurrentTextColor());
            assertNotEquals("Label and value should use distinct typefaces",
                    dimLabel.getTypeface(), dimValue.getTypeface());

            TextView pathBox = locationCard.findViewWithTag("detail_path_file");
            assertNotNull("File path must be rendered in dedicated location block", pathBox);
            assertEquals(longPath, pathBox.getText().toString());
            assertEquals(android.graphics.Typeface.MONOSPACE, pathBox.getTypeface());
            assertTrue("Clicking path block copies path", pathBox.performClick());
            ClipboardManager cb = a.getSystemService(ClipboardManager.class);
            assertNotNull(cb.getPrimaryClip());
            assertEquals(longPath, cb.getPrimaryClip().getItemAt(0).getText().toString());
            dialog.dismiss();

            // Unrated & unfavorited item retains muted styling
            Models.MediaItem plain = db.getMedia(day1b);
            MediaDetails plainDetails = MediaDetails.read(a, db, plain);
            plainDetails.show(a);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            AlertDialog plainDialog = ShadowAlertDialog.getLatestAlertDialog();
            View plainCard = plainDialog.getWindow().getDecorView().findViewWithTag("details_file_card");
            TextView unratedVal = plainCard.findViewWithTag("detail_row_rating").findViewWithTag("detail_value");
            TextView unfavedVal = plainCard.findViewWithTag("detail_row_favorite").findViewWithTag("detail_value");
            assertEquals(a.getString(R.string.details_rating_unrated), unratedVal.getText().toString());
            assertEquals(a.getColor(R.color.muted), unratedVal.getCurrentTextColor());
            assertEquals(a.getString(R.string.details_favorite_no), unfavedVal.getText().toString());
            assertEquals(a.getColor(R.color.muted), unfavedVal.getCurrentTextColor());
            plainDialog.dismiss();
        }
    }

    @Test
    public void globalHapticToggleControlsFeedbackAndDecorHaptics() {
        assertTrue("Haptic feedback should default to enabled", Haptics.enabled(context));
        try (ActivityController<ToolsActivity> host = Robolectric.buildActivity(ToolsActivity.class).setup()) {
            ToolsActivity a = host.get();
            SettingsLayoutTest.enter(a,"浏览与操作",ToolsActivity.Page.BROWSE);
            Switch hapticSwitch = (Switch) SettingsLayoutTest.action(a,"触控震动");
            assertNotNull(hapticSwitch);
            assertTrue(hapticSwitch.isChecked());

            int[] calls = {0};
            View spy = new View(a) {
                @Override
                public boolean performHapticFeedback(int feedbackConstant) {
                    calls[0]++;
                    return true;
                }
            };
            assertTrue(Haptics.perform(spy, android.view.HapticFeedbackConstants.LONG_PRESS));
            assertEquals(1, calls[0]);

            // Turn off globally
            hapticSwitch.performClick();
            assertFalse(hapticSwitch.isChecked());
            assertFalse(Haptics.enabled(a));
            assertFalse(a.getWindow().getDecorView().isHapticFeedbackEnabled());
            assertFalse(Haptics.perform(spy, android.view.HapticFeedbackConstants.LONG_PRESS));
            assertEquals("Turning haptics off must block all haptic calls", 1, calls[0]);

            // Turn back on
            hapticSwitch.performClick();
            assertTrue(hapticSwitch.isChecked());
            assertTrue(Haptics.enabled(a));
            assertTrue(a.getWindow().getDecorView().isHapticFeedbackEnabled());
            assertTrue(Haptics.perform(spy, android.view.HapticFeedbackConstants.LONG_PRESS));
            assertEquals(2, calls[0]);
        }
    }

    @Test
    public void selectionDragAutoScrollAcceleratesDynamicallyTowardBothEdgesAndScrollsSmoothly() {
        int height = 800;
        int edge = 120;
        assertEquals(0f, SelectionDrag.autoScrollVelocityDpPerSec(400f, height, edge), 0.001f);

        // Downward acceleration increases monotonically toward and past bottom edge
        float downShallow = SelectionDrag.autoScrollVelocityDpPerSec(height - edge + 15f, height, edge);
        float downMid = SelectionDrag.autoScrollVelocityDpPerSec(height - edge / 2f, height, edge);
        float downAtEdge = SelectionDrag.autoScrollVelocityDpPerSec(height, height, edge);
        float downBeyond = SelectionDrag.autoScrollVelocityDpPerSec(height + 30f, height, edge);
        assertTrue(downShallow > 0f);
        assertTrue("Closer to bottom must scroll faster", downMid > downShallow);
        assertTrue("At bottom edge must scroll faster than mid-zone", downAtEdge > downMid);
        assertTrue("Peak downward speed should be brisk (> 1100 dp/s)", downAtEdge > 1100f);
        assertTrue("Pressing beyond edge reaches max speed", downBeyond >= downAtEdge);

        // Upward acceleration is symmetric in magnitude and negative in sign
        float upShallow = SelectionDrag.autoScrollVelocityDpPerSec(edge - 15f, height, edge);
        float upMid = SelectionDrag.autoScrollVelocityDpPerSec(edge / 2f, height, edge);
        float upAtEdge = SelectionDrag.autoScrollVelocityDpPerSec(0f, height, edge);
        assertEquals(-downShallow, upShallow, 0.01f);
        assertEquals(-downMid, upMid, 0.01f);
        assertEquals(-downAtEdge, upAtEdge, 0.01f);

        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = host.get();
            MediaRecyclerView grid = new MediaRecyclerView(a);
            grid.setMediaColumns(3);
            MediaAdapter adapter = new MediaAdapter(a);
            List<Models.MediaItem> items = new ArrayList<>();
            for (int i = 1; i <= 60; i++) {
                Models.MediaItem m = new Models.MediaItem();
                m.id = i;
                m.uri = "content://drag/" + i;
                m.name = "img_" + i + ".jpg";
                m.dateModified = 1_700_000_000_000L - i * 1000L;
                m.width = 400;
                m.height = 400;
                items.add(m);
            }
            grid.setMediaAdapter(adapter);
            adapter.setItems(items);
            SelectionDrag drag = new SelectionDrag(grid, adapter, () -> {});
            a.setContentView(grid, new ViewGroup.LayoutParams(360, 600));
            GalleryInteractionTest.layout(grid, 360, 600);

            drag.begin(0);
            drag.x = 180f;
            // Shallow bottom edge step vs deep bottom edge step at 120Hz dt
            drag.y = 600f - drag.edgeZonePx() + 12f;
            int shallowStep = drag.stepAutoScroll(1f / 60f);
            drag.y = 595f;
            int deepStep = drag.stepAutoScroll(1f / 60f);
            assertTrue("Shallow edge should scroll downward", shallowStep > 0);
            assertTrue("Deep bottom edge should scroll significantly faster than shallow edge",
                    deepStep > shallowStep * 2);

            // Step several frames downward so we can scroll back upward smoothly
            for (int f = 0; f < 6; f++) drag.stepAutoScroll(1f / 60f);
            assertTrue("Drag selection should expand as grid auto-scrolls", adapter.getSelected().size() > 1);

            // Now drag near top edge: must scroll upward smoothly (negative step) and accelerate closer to top
            drag.y = drag.edgeZonePx() - 12f;
            int upShallowStep = drag.stepAutoScroll(1f / 60f);
            drag.y = 5f;
            int upDeepStep = drag.stepAutoScroll(1f / 60f);
            assertTrue("Top edge must scroll upward (negative dy)", upShallowStep < 0);
            assertTrue("Closer to top edge must scroll upward faster", Math.abs(upDeepStep) > Math.abs(upShallowStep) * 2);

            drag.active = false;
            grid.removeCallbacks(drag.scroll);
        }
    }

    private static ImageView findImageByDesc(View root, String desc) {
        if (root instanceof ImageView iv && iv.getContentDescription() != null
                && desc.equals(iv.getContentDescription().toString())) return iv;
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                ImageView found = findImageByDesc(group.getChildAt(i), desc);
                if (found != null) return found;
            }
        }
        return null;
    }
}
