package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Switch;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w400dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class ViewerTagSheetTest {
    private Context context;
    private AppDatabase db;
    private long media1, media2, media3;

    @Before
    public void setup() throws Exception {
        new ActivitySmokeTest().setup();
        context = org.robolectric.RuntimeEnvironment.getApplication();
        db = AppDatabase.get(context);
        context.getSharedPreferences("display", 0).edit().clear().apply();
        TagCatalogCache.invalidate();

        media1 = insertMedia("img1.jpg", 1710000000000L);
        media2 = insertMedia("img2.jpg", 1710000001000L);
        media3 = insertMedia("img3.jpg", 1710000002000L);
    }

    private long insertMedia(String name, long modified) {
        Models.MediaItem m = new Models.MediaItem();
        m.name = name;
        m.uri = "content://swipe/" + name;
        m.relativePath = "Pictures/Swipe/";
        m.dateModified = modified;
        m.size = 4096;
        return db.upsertMedia(m);
    }

    private static void settle() {
        for (int i = 0; i < 4; i++) {
            ActivitySmokeTest.drain();
        }
    }

    private static void layoutTree(View root, int w, int h) {
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, w, h);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private TextView chip(ViewerTagSheet sheet, long tag) {
        layoutTree(sheet.overlayForTest(), 400, 850);
        return visibleChips(sheet.chipRecyclerViewForTest()).stream()
                .filter(v -> Long.valueOf(tag).equals(v.getTag()))
                .findFirst().orElseThrow(() -> new AssertionError("Missing chip " + tag));
    }

    private ActivityController<ViewerActivity> openViewer() {
        ActivityController<ViewerActivity> host = Robolectric.buildActivity(ViewerActivity.class,
                new Intent(context, ViewerActivity.class).putExtra("ids", new long[]{media1, media2, media3})).setup();
        settle();
        return host;
    }

    private ViewerTagSheet coldOpen(ViewerActivity viewer) throws Exception {
        TagCatalogCache.invalidate();
        viewer.openQuickTagSheet();
        ViewerTagSheet sheet = viewer.tagSheetForTest();
        // Drain the serial reader, leaving the posted catalog callback on the paused main looper.
        TaskUi.interactionWorker.submit(() -> {}).get(10, java.util.concurrent.TimeUnit.SECONDS);
        return sheet;
    }

    @Test @Config(sdk = {34, 35})
    public void fastSwipeWithRestoredIntegerKeepsSelectedGroupForColdAndWarmCatalogs() {
        TagGroups groups = new TagGroups(db);
        long first = groups.create("A"), second = groups.create("B");
        long tagA = db.createTag("first"), tagB = db.createTag("second");
        groups.add(first, tagA);
        groups.add(second, tagB);
        var prefs = context.getSharedPreferences("display", 0);
        String key = ViewerTagSheet.PREF_SELECTED_GROUP;
        try (var host = openViewer()) {
            ViewerActivity viewer = host.get();
            ZoomImageView image = viewer.findViewById(R.id.image);
            layoutTree(viewer.findViewById(android.R.id.content), 400, 850);
            image.setImageBitmap(android.graphics.Bitmap.createBitmap(200, 425, android.graphics.Bitmap.Config.ARGB_8888));
            assertTrue(image.canPage());
            TagCatalogCache.invalidate();
            prefs.edit().putInt(key, Math.toIntExact(second)).putBoolean(ViewerTagSheet.PREF_AUTO_ADVANCE, true).apply();
            dispatchSwipe(image, 200, 680, 200, 210, 90);
            settle();
            ViewerTagSheet sheet = viewer.tagSheetForTest();
            assertTrue(sheet.isShowing());
            assertNotNull(chip(sheet, tagB));
            assertEquals(second, prefs.getLong(key, 0));
            assertTrue(prefs.getBoolean(ViewerTagSheet.PREF_AUTO_ADVANCE, false));
            sheet.dismiss(false);
            assertNotNull(TagCatalogCache.peekIfValid(db));
            prefs.edit().putInt(key, (int) TagGroups.ALL).apply();
            viewer.openQuickTagSheet();
            settle();
            assertNotNull(chip(sheet, tagA));
            assertNotNull(chip(sheet, tagB));
            assertEquals(TagGroups.ALL, prefs.getLong(key, 0));
            prefs.edit().putString(key, "invalid").apply();
            sheet.reloadCatalog();
            settle();
            assertNotNull(chip(sheet, tagA));
            assertFalse(prefs.contains(key));
            assertEquals(1, visibleChips(sheet.chipRecyclerViewForTest()).size());
            assertTrue(db.getTagIdsForMedia(media1).isEmpty());
        }
    }

    @Test public void coldCatalogAfterSwipePreservesSecondImageAndTapDirection() throws Exception {
        long a = db.createTag("A"), b = db.createTag("B");
        db.addTagToMedia(media1, a, "MANUAL", 1);
        db.addTagToMedia(media2, b, "MANUAL", 1);
        try (ActivityController<ViewerActivity> host = openViewer()) {
            ViewerTagSheet sheet = coldOpen(host.get());
            assertEquals(0, sheet.rowCountForTest());
            sheet.bindMedia(db.getMedia(media2), 1, 3);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue("B must keep its own tag", chip(sheet, b).isSelected());
            assertFalse(chip(sheet, a).isSelected());
            chip(sheet, a).performClick();
            sheet.awaitPendingWorkForTest();
            assertEquals(java.util.Set.of(a, b), db.getTagIdsForMedia(media2));
            assertEquals(java.util.Set.of(a), db.getTagIdsForMedia(media1));
        }
    }

    @Test public void coldCatalogAfterRoundTripKeepsNewerSelectionForSameId() throws Exception {
        long a = db.createTag("A");
        try (ActivityController<ViewerActivity> host = openViewer()) {
            ViewerTagSheet sheet = coldOpen(host.get());
            sheet.bindMedia(db.getMedia(media2), 1, 3);
            db.addTagToMedia(media1, a, "MANUAL", 1);
            sheet.bindMedia(db.getMedia(media1), 0, 3);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(chip(sheet, a).isSelected());
        }
    }

    @Test public void coldCatalogInvalidationAndExplicitReloadCannotRollBackNewTap() throws Exception {
        db.createTag("A");
        try (ActivityController<ViewerActivity> host = openViewer()) {
            ViewerTagSheet sheet = coldOpen(host.get());
            long b = db.createTag("B");
            TagCatalogCache.invalidate();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            sheet.awaitPendingWorkForTest();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse(chip(sheet, b).isSelected());
            sheet.dismiss(false);
            coldOpen(host.get());
            assertNotEquals(View.VISIBLE, sheet.chipRecyclerViewForTest().getVisibility());
            sheet.reloadCatalog();
            // Synchronous layout without draining the stale callback first.
            View root = sheet.overlayForTest();
            root.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(850, View.MeasureSpec.EXACTLY));
            root.layout(0, 0, 400, 850);
            visibleChips(sheet.chipRecyclerViewForTest()).stream()
                    .filter(v -> Long.valueOf(b).equals(v.getTag())).findFirst().orElseThrow().performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(chip(sheet, b).isSelected());
            sheet.awaitPendingWorkForTest();
            assertTrue(db.getTagIdsForMedia(media1).contains(b));
        }
    }

    @Test public void queuedWritesSurviveRepeatsReopenAndAutoAdvance() throws Exception {
        long a = db.createTag("A");
        try (ActivityController<ViewerActivity> host = openViewer()) {
            ViewerTagSheet sheet = coldOpen(host.get());
            sheet.dismiss(false);
            host.get().openQuickTagSheet();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
            TaskUi.quickWriteWorker.submit(() -> release.await(15, java.util.concurrent.TimeUnit.SECONDS));
            try {
                chip(sheet, a).performClick();
                sheet.bindMedia(db.getMedia(media2), 1, 3);
                assertFalse(chip(sheet, a).isSelected());
                sheet.bindMedia(db.getMedia(media1), 0, 3);
                assertTrue(chip(sheet, a).isSelected());
                chip(sheet, a).performClick();
                sheet.dismiss(false);
                host.get().openQuickTagSheet();
                assertFalse(chip(sheet, a).isSelected());
                host.get().findViewById(R.id.tagSheetAutoAdvance).performClick();
                chip(sheet, a).performClick();
                assertTrue(chip(sheet, a).isSelected());
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250));
                TextView counter = host.get().findViewById(R.id.tagSheetCounter);
                assertEquals("2 / 3", counter.getText().toString());
                assertFalse(chip(sheet, a).isSelected());
                assertTrue(db.getTagIdsForMedia(media1).isEmpty());
            } finally {
                release.countDown();
                sheet.awaitPendingWorkForTest();
            }
            assertEquals(java.util.Set.of(a), db.getTagIdsForMedia(media1));
            assertTrue(db.getTagIdsForMedia(media2).isEmpty());
        }
    }

    private static void dispatchSwipe(View target, float startX, float startY, float endX, float endY, long durationMs) {
        long downTime = SystemClock.uptimeMillis();
        int steps = 6;
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, startX, startY, 0);
        target.dispatchTouchEvent(down);
        down.recycle();
        for (int i = 1; i <= steps; i++) {
            float f = i / (float) steps;
            long eventTime = downTime + Math.max(1L, Math.round(durationMs * f));
            float x = startX + (endX - startX) * f;
            float y = startY + (endY - startY) * f;
            MotionEvent move = MotionEvent.obtain(downTime, eventTime, MotionEvent.ACTION_MOVE, x, y, 0);
            target.dispatchTouchEvent(move);
            move.recycle();
        }
        MotionEvent up = MotionEvent.obtain(downTime, downTime + durationMs + 4, MotionEvent.ACTION_UP, endX, endY, 0);
        target.dispatchTouchEvent(up);
        up.recycle();
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200));
    }

    private static List<TextView> visibleChips(RecyclerView chips) {
        List<TextView> out = new ArrayList<>();
        for (int i = 0; i < chips.getChildCount(); i++) {
            View row = chips.getChildAt(i);
            if (row instanceof ViewGroup vg) {
                for (int j = 0; j < vg.getChildCount(); j++) {
                    View child = vg.getChildAt(j);
                    if (child instanceof TextView && child.getVisibility() == View.VISIBLE) {
                        out.add((TextView) child);
                    }
                }
            }
        }
        return out;
    }

    @Test
    public void swipeLeftOnScrim_navigatesNext_andSwipeRight_navigatesPrev() throws Exception {
        db.createTag("白发");
        db.createTag("双马尾");

        try (ActivityController<ViewerActivity> host = Robolectric.buildActivity(
                ViewerActivity.class,
                new Intent(context, ViewerActivity.class).putExtra("ids", new long[]{media1, media2, media3})).setup()) {
            settle();
            ViewerActivity viewer = host.get();
            viewer.openQuickTagSheet();
            viewer.tagSheetForTest().awaitPendingWorkForTest();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            View overlay = viewer.findViewById(R.id.tagSheetOverlay);
            assertNotNull(overlay);
            layoutTree(overlay, 400, 850);

            TextView counter = viewer.findViewById(R.id.tagSheetCounter);
            assertEquals("1 / 3", counter.getText().toString());

            // Boundary: swipe right at index 0 is a no-op and keeps sheet open
            dispatchSwipe(overlay, 120, 120, 260, 120, 140);
            assertNotNull(viewer.findViewById(R.id.tagSheetOverlay));
            assertEquals("1 / 3", counter.getText().toString());

            // Swipe left on upper scrim navigates to next image while keeping sheet open
            dispatchSwipe(overlay, 280, 120, 160, 120, 140);
            assertNotNull(viewer.findViewById(R.id.tagSheetOverlay));
            assertEquals("2 / 3", counter.getText().toString());

            // Swipe left again to last image
            dispatchSwipe(overlay, 280, 120, 160, 120, 140);
            assertNotNull(viewer.findViewById(R.id.tagSheetOverlay));
            assertEquals("3 / 3", counter.getText().toString());

            // Boundary: swipe left at last image stays at 3 / 3
            dispatchSwipe(overlay, 280, 120, 160, 120, 140);
            assertNotNull(viewer.findViewById(R.id.tagSheetOverlay));
            assertEquals("3 / 3", counter.getText().toString());

            // Swipe right on upper scrim navigates to previous image
            dispatchSwipe(overlay, 120, 120, 240, 120, 140);
            assertNotNull(viewer.findViewById(R.id.tagSheetOverlay));
            assertEquals("2 / 3", counter.getText().toString());

            // Vertical swipe down on scrim dismisses sheet
            dispatchSwipe(overlay, 200, 80, 200, 220, 140);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250));
            assertNull("Vertical swipe down on scrim should dismiss sheet", viewer.findViewById(R.id.tagSheetOverlay));
        }
    }

    @Test
    public void swipeLeftOnChipArea_navigatesNext_whileVerticalScrollPassesToChipList() throws Exception {
        for (int i = 0; i < 60; i++) {
            db.createTag("测试标签_" + i);
        }

        try (ActivityController<ViewerActivity> host = Robolectric.buildActivity(
                ViewerActivity.class,
                new Intent(context, ViewerActivity.class).putExtra("ids", new long[]{media1, media2, media3})).setup()) {
            settle();
            ViewerActivity viewer = host.get();
            viewer.openQuickTagSheet();
            viewer.tagSheetForTest().awaitPendingWorkForTest();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            View overlay = viewer.findViewById(R.id.tagSheetOverlay);
            assertNotNull(overlay);
            layoutTree(overlay, 400, 850);

            TextView counter = viewer.findViewById(R.id.tagSheetCounter);
            RecyclerView chipList = viewer.findViewById(R.id.tagSheetChips);
            assertNotNull(chipList);
            assertTrue("Chip list should be vertically scrollable", chipList.canScrollVertically(1));

            // Vertical drag on chip area must NOT trigger horizontal navigation and must scroll chipList
            int offsetBefore = chipList.computeVerticalScrollOffset();
            dispatchSwipe(overlay, 200, 760, 200, 560, 160);
            assertEquals("1 / 3", counter.getText().toString());
            assertTrue("Vertical drag should scroll chipList",
                    chipList.computeVerticalScrollOffset() > offsetBefore);

            // Horizontal swipe left over chip area navigates to next image without toggling any tag
            dispatchSwipe(overlay, 290, 680, 170, 680, 140);
            viewer.tagSheetForTest().awaitPendingWorkForTest();
            assertNotNull(viewer.findViewById(R.id.tagSheetOverlay));
            assertEquals("2 / 3", counter.getText().toString());
            assertTrue("Horizontal swipe over chip area must not accidentally apply a tag",
                    db.getTagsForMedia(media1).isEmpty());
        }
    }

    @Test
    public void edgeSwipeWithin24dp_isNotIntercepted_andAutoAdvanceIsCancelledOnManualSwipe() throws Exception {
        db.createTag("白发");
        db.createTag("红瞳");

        try (ActivityController<ViewerActivity> host = Robolectric.buildActivity(
                ViewerActivity.class,
                new Intent(context, ViewerActivity.class).putExtra("ids", new long[]{media1, media2, media3})).setup()) {
            settle();
            ViewerActivity viewer = host.get();
            viewer.openQuickTagSheet();
            viewer.tagSheetForTest().awaitPendingWorkForTest();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            View overlay = viewer.findViewById(R.id.tagSheetOverlay);
            assertNotNull(overlay);
            layoutTree(overlay, 400, 850);

            TextView counter = viewer.findViewById(R.id.tagSheetCounter);
            Switch autoAdvance = viewer.findViewById(R.id.tagSheetAutoAdvance);
            RecyclerView chips = viewer.findViewById(R.id.tagSheetChips);
            assertEquals("1 / 3", counter.getText().toString());

            // 1) Left edge swipe starting within 24dp must not be intercepted
            dispatchSwipe(overlay, 10, 120, 160, 120, 140);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
            assertEquals("Left edge swipe must not navigate", "1 / 3", counter.getText().toString());

            // 2) Right edge swipe starting within 24dp must not be intercepted
            dispatchSwipe(overlay, 390, 120, 240, 120, 140);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
            assertEquals("Right edge swipe must not navigate", "1 / 3", counter.getText().toString());

            // 3) Horizontal drag starting on autoAdvanceSwitch must be exempted
            int[] swLoc = new int[2];
            int[] ovLoc = new int[2];
            autoAdvance.getLocationInWindow(swLoc);
            overlay.getLocationInWindow(ovLoc);
            float swCenterX = (swLoc[0] - ovLoc[0]) + autoAdvance.getWidth() * 0.5f;
            float swCenterY = (swLoc[1] - ovLoc[1]) + autoAdvance.getHeight() * 0.5f;
            dispatchSwipe(overlay, swCenterX, swCenterY, swCenterX - 110, swCenterY, 140);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
            assertEquals("Switch drag must not navigate", "1 / 3", counter.getText().toString());

            // 4) Manual horizontal swipe cancels pending auto-advance (no double skip)
            autoAdvance.performClick();
            assertTrue(autoAdvance.isChecked());

            List<TextView> chipViews = visibleChips(chips);
            assertFalse(chipViews.isEmpty());
            chipViews.get(0).performClick(); // schedules auto-advance at +120ms
            assertEquals("Immediately after chip click, must still be on image 1", "1 / 3", counter.getText().toString());
            assertNotNull("Auto-advance runnable must be scheduled after tagging",
                    org.robolectric.util.ReflectionHelpers.getField(viewer.tagSheetForTest(), "pendingAdvance"));

            // Perform manual horizontal swipe left BEFORE auto-advance fires
            long downTime = SystemClock.uptimeMillis();
            MotionEvent d = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 280, 120, 0);
            overlay.dispatchTouchEvent(d);
            d.recycle();
            MotionEvent m1 = MotionEvent.obtain(downTime, downTime + 20, MotionEvent.ACTION_MOVE, 220, 120, 0);
            overlay.dispatchTouchEvent(m1);
            m1.recycle();
            MotionEvent m2 = MotionEvent.obtain(downTime, downTime + 40, MotionEvent.ACTION_MOVE, 160, 120, 0);
            overlay.dispatchTouchEvent(m2);
            m2.recycle();
            MotionEvent u = MotionEvent.obtain(downTime, downTime + 50, MotionEvent.ACTION_UP, 160, 120, 0);
            overlay.dispatchTouchEvent(u);
            u.recycle();

            assertNull("Manual horizontal swipe must cancel pending auto-advance immediately",
                    org.robolectric.util.ReflectionHelpers.getField(viewer.tagSheetForTest(), "pendingAdvance"));

            // Wait well past the original 120ms auto-advance deadline and pager transition
            viewer.tagSheetForTest().awaitPendingWorkForTest();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
            assertEquals("Manual swipe must advance once (1 -> 2), not double-skip to 3",
                    "2 / 3", counter.getText().toString());
        }
    }
}
