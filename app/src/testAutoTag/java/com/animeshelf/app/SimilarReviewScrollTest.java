package com.animeshelf.app;

import android.os.Looper;
import android.widget.Button;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.SimpleItemAnimator;

import com.animeshelf.app.grid.MediaRecyclerAdapter;
import com.animeshelf.app.grid.MediaRecyclerView;
import com.animeshelf.app.imagesearch.SimilarImagesActivity;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w360dp-h800dp-mdpi")
public class SimilarReviewScrollTest {
    private static final int GROUPS = 28;
    private static final int FIRST_GROUP = 13;
    private AppDatabase db;
    private MediaRecyclerView grid;
    private PagedGrid pager;
    private ExecutorService reader;

    @Before public void publishSameFolderGroups() throws Exception {

        new ActivitySmokeTest().setup();
        db = AppDatabase.get(RuntimeEnvironment.getApplication());
        var sql = db.getWritableDatabase();
        sql.beginTransaction();
        try {
            sql.execSQL("WITH RECURSIVE ids(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM ids WHERE n<"
                    + GROUPS * 2 + ") INSERT INTO media(id,uri,name,relative_path,folder_key,mime,date_modified)"
                    + " SELECT n,'content://similar/'||n,'pic-'||n||'.jpg','Pictures/Test/','Pictures/Test',"
                    + "'image/jpeg',1700000000000+n FROM ids");
            sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,summary,sscd)"
                    + " SELECT id,?,uri,size,date_modified,width,height,X'00',zeroblob(?) FROM media",
                    new Object[]{ImageSearchIndex.VERSION, ImageSearchIndex.SSCD_DIMS});
            sql.execSQL("INSERT INTO similar_image_state VALUES(1,'scroll',?)", new Object[]{GROUPS * 2});
            sql.execSQL("INSERT INTO similar_image_members(run,media_id,leader)"
                    + " SELECT 'scroll',id,id-(id+1)%2 FROM media");
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
    }

    private void settle() throws Exception {
        for (int pass = 0; pass < 3; pass++) {
            BatchRunner.lane.submit(() -> {}).get(15, TimeUnit.SECONDS);
            TaskUi.worker.submit(() -> {}).get(15, TimeUnit.SECONDS);
            reader.submit(() -> {}).get(15, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            pager.worker.submit(() -> {}).get(15, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
        GalleryInteractionTest.layout(grid, 360, 540);
    }

    private void enterReview(SimilarImagesActivity activity) throws Exception {
        pager = ReflectionHelpers.getField(activity, "pager");
        reader = ReflectionHelpers.getField(activity, "reader");
        grid = ReflectionHelpers.getField(activity, "grid");
        settle();
        Button quick = ReflectionHelpers.getField(activity, "quick");
        assertTrue(quick.performClick());
        settle();
        assertEquals(GROUPS, grid.sectionCount());
        assertTrue(pager.query.onlyPendingSimilar);
        int target = headerOf(FIRST_GROUP);
        // Start inside a heading, away from the previous row's item decoration.
        int inset = Ui.dp(activity, 8);
        grid.setSelectionFromTop(target, -inset);
        GalleryInteractionTest.layout(grid, 360, 540);
        var heading = grid.getLayoutManager().findViewByPosition(target);
        assertNotNull(heading);
        grid.scrollBy(0, heading.getTop() - grid.getPaddingTop() + inset);
        GalleryInteractionTest.layout(grid, 360, 540);
        assertVisibleHeader(target);
        long[] anchor = grid.scrollAnchor();
        assertNotNull(anchor);
        assertEquals(grid.recyclerAdapter().getItem(target + 1).media.id, anchor[0]);
    }

    private int headerOf(int group) {
        var entries = grid.recyclerAdapter().getCurrentList();
        int count = 0;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).header && ++count == group) return i;
        }
        throw new AssertionError("Missing group " + group);
    }

    private void assertVisibleHeader(int position) {
        var heading = grid.getLayoutManager().findViewByPosition(position);
        assertTrue(heading instanceof MediaGroupHeader);
        assertTrue(heading.getBottom() > grid.getPaddingTop());
        assertTrue(heading.getTop() < grid.getHeight() - grid.getPaddingBottom());
    }

    private int generation() { return ReflectionHelpers.getField(pager, "generation"); }

    @Test public void refreshDoesNotOverlapSelectionOrBatchActions() throws Exception {
        try (var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()) {
            var activity=host.get();
            enterReview(activity);
            var key=grid.recyclerAdapter().getItem(headerOf(FIRST_GROUP)).key;
            MediaRecyclerAdapter.GroupReview review=ReflectionHelpers.getField(activity,"review");
            BatchWorkbench work=ReflectionHelpers.getField(activity,"batches");
            review.select(key);
            settle();
            assertEquals(2,pager.adapter.getSelected().size());
            var menu=activity.showMenu();
            assertFalse(menu.getMenu().findItem(3).isEnabled());
            menu.dismiss();
            review.select(key);
            settle();
            assertFalse(pager.adapter.isSelectionMode());
            try {
                ReflectionHelpers.setField(work,"busy",true);
                menu=activity.showMenu();
                assertFalse(menu.getMenu().findItem(3).isEnabled());
                menu.dismiss();
            } finally {
                ReflectionHelpers.setField(work,"busy",false);
            }
            try {
                ReflectionHelpers.setStaticField(SimilarImagesActivity.class,"running",true);
                ReflectionHelpers.callInstanceMethod(activity,"renderStatus");
                Button action=ReflectionHelpers.getField(activity,"batch");
                assertFalse(action.isEnabled());
                review.stack(key);
                review.select(key);
                review.ignore(key);
                settle();
                assertFalse(work.busy());
                assertFalse(pager.adapter.isSelectionMode());
                assertEquals(0,new SimilarReview(activity).ignoredCount());
                assertEquals(GROUPS,grid.sectionCount());
            } finally {
                ReflectionHelpers.setStaticField(SimilarImagesActivity.class,"running",false);
                ReflectionHelpers.callInstanceMethod(activity,"renderStatus");
            }
        }
    }

    @Test public void filterSurvivesRotationAtThirteenthGroup() throws Exception {
        checkFilterRotation(false);
    }

    @Test public void masonryReviewKeepsHeadingAndFilterWithAsymmetricPairs() throws Exception {
        new MediaPresentation("masonry",3,true,true,2,false).save(db.context());
        // Keep the seeded model features valid for the dimensions of each fixture.
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE media SET width=320,height=CASE id%2 WHEN 1 THEN 620 ELSE 160 END");
        sql.execSQL("UPDATE image_search_features SET width=320,height=CASE media_id%2 WHEN 1 THEN 620 ELSE 160 END");
        checkFilterRotation(true);
    }

    private void checkFilterRotation(boolean masonry) throws Exception {
        try (var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()) {
            enterReview(host.get());
            assertEquals(masonry,grid.isMasonry());
            long[] anchor=grid.scrollAnchor();
            ReflectionHelpers.callInstanceMethod(host.get(),"applyFilters",
                    ReflectionHelpers.ClassParameter.from(int.class,LibraryQuery.SAME),
                    ReflectionHelpers.ClassParameter.from(int.class,1));
            settle();
            assertEquals(LibraryQuery.SAME,pager.query.groupFilters());
            assertArrayEquals(anchor,grid.scrollAnchor());
            host.recreate();
            pager=ReflectionHelpers.getField(host.get(),"pager");
            reader=ReflectionHelpers.getField(host.get(),"reader");
            grid=ReflectionHelpers.getField(host.get(),"grid");
            settle();
            assertEquals(LibraryQuery.SAME,pager.query.groupFilters());
            assertTrue(pager.query.onlyPendingSimilar);
            assertEquals(anchor[0],grid.scrollAnchor()[0]);
            assertEquals(anchor[1],grid.scrollAnchor()[1],2);
        }
    }

    @Test public void batchStackRemovesVisibleGroupsInPlaceWithOneAnimatedRefresh() throws Exception {
        try (var host = Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()) {
            SimilarImagesActivity activity = host.get();
            enterReview(activity);
            MediaRecyclerAdapter.GroupReview review = ReflectionHelpers.getField(activity, "review");
            MediaRecyclerAdapter adapter = grid.recyclerAdapter();
            for (int header : new int[]{headerOf(FIRST_GROUP), headerOf(FIRST_GROUP + 1)}) {
                assertVisibleHeader(header);
                review.select(adapter.getItem(header).key);
                settle();
            }
            assertEquals(4, pager.adapter.getSelected().size());
            long[] before = grid.scrollAnchor();
            assertNotNull(before);
            assertEquals(adapter.getItem(headerOf(FIRST_GROUP) + 1).media.id, before[0]);
            long successor = adapter.getItem(headerOf(FIRST_GROUP + 2) + 1).media.id;
            assertTrue(grid.getItemAnimator() instanceof SimpleItemAnimator);
            var original = (SimpleItemAnimator) grid.getItemAnimator();
            assertFalse(original.getSupportsChangeAnimations());
            assertTrue(original.getRemoveDuration() > 0 && original.getMoveDuration() > 0);
            class Animations extends DefaultItemAnimator {
                int removes;
                @Override public boolean animateRemove(@NonNull RecyclerView.ViewHolder holder) {
                    removes++;
                    return super.animateRemove(holder);
                }
            }
            var animations = new Animations();
            animations.setSupportsChangeAnimations(false);
            grid.setItemAnimator(animations);
            class Changes extends RecyclerView.AdapterDataObserver {
                int removed, inserted;
                @Override public void onChanged() { fail("Full list invalidation"); }
                @Override public void onItemRangeRemoved(int start, int count) { removed += count; }
                @Override public void onItemRangeInserted(int start, int count) { inserted += count; }
            }
            var changes = new Changes();
            adapter.registerAdapterDataObserver(changes);
            int initial = generation();
            Button stack = ReflectionHelpers.getField(activity, "stackSelected");
            assertTrue(stack.isEnabled());
            assertTrue(stack.performClick());
            settle();
            assertEquals(initial, generation());
            assertEquals(0, db.getMedia(before[0]).stackId);
            var confirmation = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(confirmation.isShowing());
            Button proceed = confirmation.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
            assertEquals("快速堆叠", proceed.getText().toString());
            assertTrue(proceed.performClick());
            settle();
            assertEquals(initial + 1, generation());
            assertTrue(db.getMedia(before[0]).stackId > 0);
            assertFalse(pager.adapter.isSelectionMode());
            assertEquals(GROUPS - 2, grid.sectionCount());
            assertEquals(6, changes.removed);
            assertEquals(0, changes.inserted);
            assertTrue("Expected real visible remove animations", animations.removes > 0);
            animations.endAnimations();
            GalleryInteractionTest.layout(grid, 360, 540);
            long[] after = grid.scrollAnchor();
            assertNotNull(after);
            assertEquals(successor, after[0]);
            assertEquals(before[1], after[1], 2);
        }
    }

    @Test public void independentBroadcastsDuringRefreshKeepThePendingAnchorAndRows() throws Exception {
        try (var host = Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()) {
            SimilarImagesActivity activity = host.get();
            enterReview(activity);
            long[] anchor = grid.scrollAnchor();
            assertNotNull(anchor);
            var rows = grid.recyclerAdapter().getCurrentList();
            int initial = generation();
            long local = ReflectionHelpers.getField(activity, "stackChangeSource");
            CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
            pager.worker.submit(() -> {
                started.countDown();
                release.await();
                return null;
            });
            try {
                assertTrue(started.await(10, TimeUnit.SECONDS));
                StackRepository.changed(activity, local);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                assertEquals(initial, generation());
                StackRepository.changed(activity, local + 1);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                assertEquals(initial + 1, generation());
                assertFalse(pager.ready());
                assertTrue(pager.hasLoadedOrPending());
                assertTrue(pager.activeQuery().onlyPendingSimilar);
                StackRepository.changed(activity);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                assertEquals(initial + 2, generation());
                assertSame("Do not clear the grid while waiting", rows, grid.recyclerAdapter().getCurrentList());
            } finally {
                release.countDown();
            }
            settle();
            assertTrue(pager.ready());
            assertArrayEquals(anchor, grid.scrollAnchor());
        }
    }
}
