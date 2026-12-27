package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.grid.MediaRecyclerView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w400dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MediaFastScrollTest {

    private static void layout(View v, int w, int h) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        v.layout(0, 0, w, h);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static PagedGrid setupLargePagedGrid(ActivityController<Activity> host, MediaRecyclerView grid) throws Exception {
        Activity activity = host.get();
        AppDatabase db = AppDatabase.get(activity);
        db.getWritableDatabase().execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<18000) "
                + "INSERT INTO media(uri,name,sort_name,date_modified) SELECT 'content://fast-style-a/'||n,'图'||n,printf('%05d',n),n FROM seq");
        MediaAdapter adapter = new MediaAdapter(activity);
        grid.setMediaAdapter(adapter);
        activity.setContentView(grid, new ViewGroup.LayoutParams(360, 720));
        host.visible();
        Object attachInfo = ReflectionHelpers.getField(grid, "mAttachInfo");
        ReflectionHelpers.setField(attachInfo, "mInTouchMode", true);
        PagedGrid pager = new PagedGrid(activity, grid, adapter, count -> {});
        LibraryQuery query = new LibraryQuery();
        query.sort = "name";
        query.grouping = "none";
        pager.load(query);
        pager.worker.submit(() -> {}).get(15, TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        layout(grid, 360, 720);
        return pager;
    }

    private static void touch(MediaRecyclerView grid, long down, int action, float y) {
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 340, y, 0);
        try {
            assertTrue(grid.dispatchTouchEvent(event));
        } finally {
            event.recycle();
        }
    }

    @Test public void stationaryAndReleaseDoNotRepeatASeekOrAnimateTheBubbleAwayFromTheFinger() {
        try (var host = Robolectric.buildActivity(Activity.class).setup()) {
            var grid = new MediaRecyclerView(host.get());
            host.get().setContentView(grid, new ViewGroup.LayoutParams(360, 720));
            host.visible();
            layout(grid, 360, 720);
            class DelayedTarget implements MediaFastScroll.Target {
                int requests, destination = -1;
                @Override public int totalItems() { return 100000; }
                @Override public int loadedItems() { return 100; }
                @Override public int firstVisibleIndex() { return 0; }
                @Override public float scrollFraction() { return 0; }
                @Override public int seek(int position) { requests++; return destination = position; }
                @Override public boolean waitingForSeek() { return destination >= 0; }
                @Override public void cancelPendingSeek() { destination = -1; }
                @Override public String label(int position) { return "Image " + position; }
            }
            var target = new DelayedTarget();
            var scroller = new MediaFastScroll(grid, target);
            grid.setTouchOverlay(scroller);
            scroller.scrolled();
            var loop = Shadows.shadowOf(Looper.getMainLooper());
            long down = SystemClock.uptimeMillis();
            touch(grid, down, MotionEvent.ACTION_DOWN, 24);
            loop.idleFor(120, TimeUnit.MILLISECONDS);
            touch(grid, down, MotionEvent.ACTION_MOVE, 352);
            loop.idleFor(130, TimeUnit.MILLISECONDS);
            int expected = target.destination;
            assertEquals(50000, expected);
            for (int i=0; i<4; i++) {
                touch(grid, down, MotionEvent.ACTION_MOVE, 352 + (i%2)*.35f);
                loop.idleFor(60, TimeUnit.MILLISECONDS);
            }
            Canvas canvas = new Canvas();
            scroller.draw(canvas);
            android.graphics.RectF bubble = ReflectionHelpers.getField(scroller, "bubbleRect");
            android.graphics.RectF before = new android.graphics.RectF(bubble);
            assertFalse(before.isEmpty());
            touch(grid, down, MotionEvent.ACTION_UP, 352);
            loop.idleFor(100, TimeUnit.MILLISECONDS);
            scroller.draw(canvas);
            assertEquals(before, bubble);
            assertTrue("The handle must not jump to the old page before the result arrives",
                    grid.getSystemGestureExclusionRects().get(0).top > 250);
            assertEquals(expected, target.destination);
            assertEquals("A held finger and release do not restart the same read", 1, target.requests);
        }
    }

    @Test public void masonryBubbleKeepsRequestedLabelWhenAnotherColumnStartsEarlier() {
        try (var host=Robolectric.buildActivity(Activity.class).setup()) {
            var grid=new MediaRecyclerView(host.get());
            grid.setMasonrySupported(true);
            grid.setLayoutMode("masonry");
            host.get().setContentView(grid,new ViewGroup.LayoutParams(360,720));
            host.visible();
            layout(grid,360,720);
            class Columns implements MediaFastScroll.Target {
                int index;
                public int totalItems(){return 101;}
                public int loadedItems(){return 80;}
                public int firstVisibleIndex(){return Math.max(0,index-4);}
                public float scrollFraction(){return firstVisibleIndex()/100f;}
                public int seek(int position){return index=position;}
                public boolean waitingForSeek(){return false;}
                public void cancelPendingSeek(){}
                public String label(int position){return "tag-"+position;}
            }
            var columns=new Columns();
            var bar=new MediaFastScroll(grid,columns);
            bar.setSectionLabelProvider(()->"earlier-section");
            grid.setTouchOverlay(bar);
            bar.scrolled();
            var loop=Shadows.shadowOf(Looper.getMainLooper());
            long down=SystemClock.uptimeMillis();
            touch(grid,down,MotionEvent.ACTION_DOWN,24);
            loop.idleFor(120,TimeUnit.MILLISECONDS);
            touch(grid,down,MotionEvent.ACTION_MOVE,352);
            loop.idleFor(60,TimeUnit.MILLISECONDS);
            assertEquals(50,columns.index);
            bar.syncPosition();
            assertEquals("tag-50",ReflectionHelpers.getField(bar,"preview"));
            touch(grid,down,MotionEvent.ACTION_MOVE,188);
            loop.idleFor(60,TimeUnit.MILLISECONDS);
            bar.syncPosition();
            assertEquals("tag-25",ReflectionHelpers.getField(bar,"preview"));
            touch(grid,down,MotionEvent.ACTION_UP,188);
            assertFalse(bar.dragging());
        }
    }

    @Test public void reversedDragDropsOldWindowAndCancellationPreventsLateJumps() throws Exception {
        new ActivitySmokeTest().setup();
        try (var host = Robolectric.buildActivity(Activity.class).setup()) {
            var grid = new MediaRecyclerView(host.get());
            try (var pager = setupLargePagedGrid(host, grid)) {
                var loop = Shadows.shadowOf(Looper.getMainLooper());
                var gates = new CountDownLatch(1);
                pager.worker.submit(() -> gates.await(10, TimeUnit.SECONDS));
                pager.fastScroll.scrolled();
                long down = SystemClock.uptimeMillis();
                try {
                    touch(grid, down, MotionEvent.ACTION_DOWN, 24);
                    loop.idleFor(120, TimeUnit.MILLISECONDS);
                    touch(grid, down, MotionEvent.ACTION_MOVE, 650);
                    loop.idleFor(60, TimeUnit.MILLISECONDS);
                    assertTrue(pager.waitingForSeek());
                    touch(grid, down, MotionEvent.ACTION_MOVE, 195);
                    assertFalse("A superseded target is invalid even during throttle", pager.waitingForSeek());
                } finally {
                    gates.countDown();
                }
                new MediaBrowseTest().drain(pager);
                assertEquals(0, pager.absolutePosition(0));
                touch(grid, down, MotionEvent.ACTION_UP, 195);
                new MediaBrowseTest().drain(pager);
                layout(grid,360,720);
                int first = pager.firstVisibleIndex();
                assertEquals(Math.round(171f / 656 * 17999), first, 3);
                assertTrue(grid.recyclerAdapter().lastSubmitUsedFastPath());
                assertFalse(pager.waitingForSeek());
                down = SystemClock.uptimeMillis();
                touch(grid, down, MotionEvent.ACTION_DOWN, 195);
                loop.idleFor(120, TimeUnit.MILLISECONDS);
                touch(grid, down, MotionEvent.ACTION_MOVE, 680);
                touch(grid, down, MotionEvent.ACTION_CANCEL, 680);
                loop.idleFor(300, TimeUnit.MILLISECONDS);
                new MediaBrowseTest().drain(pager);
                layout(grid,360,720);
                assertEquals(first,pager.firstVisibleIndex());
                assertFalse(pager.waitingForSeek());
            }
        }
    }

    @Test
    public void restingState_ignoresTouchEvents() throws Exception {
        new ActivitySmokeTest().setup();
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            MediaRecyclerView grid = new MediaRecyclerView(host.get());
            try (PagedGrid pager = setupLargePagedGrid(host, grid)) {
                assertEquals(MediaFastScroll.STATE_RESTING, pager.fastScroll.state());
                assertTrue(grid.getSystemGestureExclusionRects().isEmpty());

                long now = SystemClock.uptimeMillis();
                MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 352, 24, 0);
                try {
                    assertFalse("Resting fast scroller must not intercept touches", pager.fastScroll.touch(down));
                } finally {
                    down.recycle();
                }
                assertFalse(pager.fastScroll.dragging());
                assertEquals(MediaFastScroll.STATE_RESTING, pager.fastScroll.state());
            }
        }
    }

    @Test
    public void awokenState_armsAfter110msHold_andYieldsToFastVerticalScroll() throws Exception {
        new ActivitySmokeTest().setup();
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            MediaRecyclerView grid = new MediaRecyclerView(host.get());
            try (PagedGrid pager = setupLargePagedGrid(host, grid)) {
                pager.fastScroll.scrolled();
                assertEquals(MediaFastScroll.STATE_AWOKEN, pager.fastScroll.state());

                // 1) Fast vertical swipe within 110ms yields to regular scroll and never arms
                long t0 = SystemClock.uptimeMillis();
                MotionEvent downFast = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 332, 24, 0);
                assertTrue(pager.fastScroll.touch(downFast));
                downFast.recycle();

                Shadows.shadowOf(Looper.getMainLooper()).idleFor(40, TimeUnit.MILLISECONDS);
                MotionEvent moveFast = MotionEvent.obtain(t0, t0 + 40, MotionEvent.ACTION_MOVE, 332, 90, 0);
                assertFalse("Moving beyond touchSlop before 110ms must yield to regular scroll",
                        pager.fastScroll.touch(moveFast));
                moveFast.recycle();

                Shadows.shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS);
                assertFalse(pager.fastScroll.dragging());
                assertEquals(MediaFastScroll.STATE_AWOKEN, pager.fastScroll.state());

                // 2) Short pause >= 110ms arms dragging and seeks
                long t1 = SystemClock.uptimeMillis();
                MotionEvent downHold = MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, 332, 24, 0);
                assertTrue(grid.dispatchTouchEvent(downHold));
                downHold.recycle();

                Shadows.shadowOf(Looper.getMainLooper()).idleFor(90, TimeUnit.MILLISECONDS);
                assertFalse("Must not arm before 110ms", pager.fastScroll.dragging());

                Shadows.shadowOf(Looper.getMainLooper()).idleFor(25, TimeUnit.MILLISECONDS);
                assertTrue("Must arm after 110ms hold", pager.fastScroll.dragging());
                assertEquals(MediaFastScroll.STATE_DRAGGING, pager.fastScroll.state());

                MotionEvent dragMove = MotionEvent.obtain(t1, t1 + 130, MotionEvent.ACTION_MOVE, 332, 360, 0);
                assertTrue(grid.dispatchTouchEvent(dragMove));
                dragMove.recycle();
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(64, TimeUnit.MILLISECONDS);
                pager.worker.submit(() -> {}).get(15, TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                layout(grid, 360, 720);
                assertTrue("Drag seek should jump near midpoint", pager.firstVisibleIndex() > 8000);

                MotionEvent dragUp = MotionEvent.obtain(t1, t1 + 200, MotionEvent.ACTION_UP, 332, 360, 0);
                assertTrue(grid.dispatchTouchEvent(dragUp));
                dragUp.recycle();
                assertFalse(pager.fastScroll.dragging());
                assertEquals(MediaFastScroll.STATE_AWOKEN, pager.fastScroll.state());

                // 3) Auto-collapses back to resting after 1600ms of inactivity
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(1700, TimeUnit.MILLISECONDS);
                assertEquals(MediaFastScroll.STATE_RESTING, pager.fastScroll.state());
            }
        }
    }

    @Test
    public void gestureExclusionRect_setWhenAwokenOrDragging_clearedWhenResting() throws Exception {
        new ActivitySmokeTest().setup();
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            MediaRecyclerView grid = new MediaRecyclerView(host.get());
            try (PagedGrid pager = setupLargePagedGrid(host, grid)) {
                // Resting: empty exclusion rects
                assertTrue(grid.getSystemGestureExclusionRects().isEmpty());

                // Awoken: single exclusion rect at right edge
                pager.fastScroll.scrolled();
                List<Rect> awokenRects = grid.getSystemGestureExclusionRects();
                assertEquals(1, awokenRects.size());
                Rect awokenRect = awokenRects.get(0);
                assertEquals(360, awokenRect.right);
                assertEquals(360 - 44, awokenRect.left);
                assertTrue("Exclusion rect height must stay within ~80dp budget", awokenRect.height() <= 80);

                // Dragging downward updates exclusion rect vertically
                long t0 = SystemClock.uptimeMillis();
                MotionEvent down = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 332, 24, 0);
                assertTrue(grid.dispatchTouchEvent(down));
                down.recycle();
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(120, TimeUnit.MILLISECONDS);
                assertTrue(pager.fastScroll.dragging());

                MotionEvent move = MotionEvent.obtain(t0, t0 + 140, MotionEvent.ACTION_MOVE, 332, 360, 0);
                assertTrue(grid.dispatchTouchEvent(move));
                move.recycle();
                List<Rect> dragRects = grid.getSystemGestureExclusionRects();
                assertEquals(1, dragRects.size());
                assertTrue("Dragging exclusion rect should track handle downward", dragRects.get(0).top > awokenRect.top + 100);

                MotionEvent up = MotionEvent.obtain(t0, t0 + 180, MotionEvent.ACTION_UP, 332, 360, 0);
                assertTrue(grid.dispatchTouchEvent(up));
                up.recycle();

                // Collapse to resting clears exclusion rects
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(1700, TimeUnit.MILLISECONDS);
                assertEquals(MediaFastScroll.STATE_RESTING, pager.fastScroll.state());
                assertTrue("Resting state must clear gesture exclusion rects",
                        grid.getSystemGestureExclusionRects().isEmpty());

                // Reset also clears immediately
                pager.fastScroll.scrolled();
                assertEquals(1, grid.getSystemGestureExclusionRects().size());
                pager.fastScroll.reset();
                assertTrue(grid.getSystemGestureExclusionRects().isEmpty());
            }
        }
    }

    @Test
    public void edgeFastScroll_worksForStandardRecyclerViewsAndCategoryBrowsers() throws Exception {
        new ActivitySmokeTest().setup();
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            RecyclerView rv = new RecyclerView(activity);
            LinearLayoutManager lm = new LinearLayoutManager(activity);
            rv.setLayoutManager(lm);
            rv.setAdapter(new SimpleTextAdapter(120));
            AtomicInteger dragEndCalls = new AtomicInteger();
            EdgeFastScroll scroller = EdgeFastScroll.attach(rv, pos -> "Item-" + pos, dragEndCalls::incrementAndGet);
            activity.setContentView(rv, new ViewGroup.LayoutParams(360, 720));
            host.visible();
            layout(rv, 360, 720);

            // Resting ignores touch and has no exclusion rects
            assertEquals(EdgeFastScroll.STATE_RESTING, scroller.state());
            assertTrue(rv.getSystemGestureExclusionRects().isEmpty());
            long now = SystemClock.uptimeMillis();
            MotionEvent restingDown = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 350, 24, 0);
            assertFalse(scroller.onInterceptTouchEvent(rv, restingDown));
            restingDown.recycle();

            // Scrolling wakes EdgeFastScroll and sets gesture exclusion rect
            rv.scrollBy(0, 60);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(EdgeFastScroll.STATE_AWOKEN, scroller.state());
            assertEquals(1, rv.getSystemGestureExclusionRects().size());

            // Short hold >= 110ms arms dragging, drags near end, and invokes onDragEnd on release
            long t1 = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, 336, 24, 0);
            assertFalse(scroller.onInterceptTouchEvent(rv, down));
            down.recycle();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(120, TimeUnit.MILLISECONDS);
            assertTrue(scroller.dragging());
            assertEquals(EdgeFastScroll.STATE_DRAGGING, scroller.state());

            MotionEvent move = MotionEvent.obtain(t1, t1 + 140, MotionEvent.ACTION_MOVE, 336, 680, 0);
            assertTrue(scroller.onInterceptTouchEvent(rv, move));
            move.recycle();
            layout(rv, 360, 720);
            assertTrue("Dragging EdgeFastScroll near bottom should jump near end",
                    lm.findFirstVisibleItemPosition() >= 90);

            Canvas canvas = new Canvas();
            scroller.onDrawOver(canvas, rv, new RecyclerView.State());

            MotionEvent up = MotionEvent.obtain(t1, t1 + 180, MotionEvent.ACTION_UP, 336, 680, 0);
            scroller.onTouchEvent(rv, up);
            up.recycle();
            assertFalse(scroller.dragging());
            assertEquals(1, dragEndCalls.get());

            // Auto-collapse after 1600ms clears gesture exclusion rects
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(1700, TimeUnit.MILLISECONDS);
            assertEquals(EdgeFastScroll.STATE_RESTING, scroller.state());
            assertTrue(rv.getSystemGestureExclusionRects().isEmpty());

            // Verify TagBrowser, FolderBrowser (flat & nested), and AlbumBrowser attach EdgeFastScroll
            TagBrowser tagBrowser = new TagBrowser(activity, AppDatabase.get(activity), TagGroups.ALL, g -> {});
            assertTrue("TagBrowser must attach EdgeFastScroll", hasEdgeFastScroll(tagBrowser.grid));

            FolderBrowser flatFolderBrowser = new FolderBrowser(activity, false);
            assertTrue("Flat FolderBrowser must attach EdgeFastScroll", hasEdgeFastScroll(flatFolderBrowser.grid));

            FolderBrowser nestedFolderBrowser = new FolderBrowser(activity, true);
            assertTrue("Nested FolderBrowser must attach EdgeFastScroll", hasEdgeFastScroll(nestedFolderBrowser.grid));

            AlbumBrowser albumBrowser = new AlbumBrowser(activity, "", a -> {}, () -> {}, () -> {});
            assertTrue("AlbumBrowser must attach EdgeFastScroll", hasEdgeFastScroll(albumBrowser.grid));
        }
    }

    private static boolean hasEdgeFastScroll(RecyclerView rv) {
        for (int i = 0; i < rv.getItemDecorationCount(); i++) {
            if (rv.getItemDecorationAt(i) instanceof EdgeFastScroll) {
                return true;
            }
        }
        return false;
    }

    private static final class SimpleTextAdapter extends RecyclerView.Adapter<SimpleTextAdapter.Holder> {
        private final int count;

        SimpleTextAdapter(int count) {
            this.count = count;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            TextView tv = new TextView(parent.getContext());
            tv.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 80));
            return new Holder(tv);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            holder.label.setText("Item " + position);
        }

        @Override
        public int getItemCount() {
            return count;
        }

        static final class Holder extends RecyclerView.ViewHolder {
            final TextView label;

            Holder(TextView label) {
                super(label);
                this.label = label;
            }
        }
    }
}
