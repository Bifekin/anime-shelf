package com.animeshelf.app;

import android.app.Activity;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import static com.animeshelf.app.AssistRecyclerTestUi.*;
import static com.animeshelf.app.AssistReviewTest.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-mdpi")
public class AssistResumeTest {
    private final AssistReviewTest f=new AssistReviewTest();

    @Before public void setup()throws Exception{
        f.setup();
        f.store.link("blue_sky",f.db.createTag("蓝天"));
        f.store.link("kimono",f.db.createTag("和服"));
        f.store.link("cloud",f.db.createTag("云"));
        f.image("one","blue_sky=254","kimono=241","cloud=228");
        f.image("two","blue_sky=249","kimono=232","cloud=210");
    }
    @After public void close(){f.stop();}

    private static AssistWorkflow.Route enter(AssistActivity owner){
        var rows=recommendationRows(owner.findViewById(android.R.id.content));
        int header=AssistNavigationTest.indexOf(rows,"▾ 推荐标签");
        assertTrue(rows.adapter.activateExtra(header,false));
        var route=owner.workflow().memory.open;
        assertNotNull(route);
        assertEquals(3,route.keys.size());
        return route;
    }

    private static View panel(){return dialog().getWindow().getDecorView();}
    // Foreground reload publishes on main, then starts a separate candidate validation.
    private static void awaitItem(AssistActivity screen,View root){
        for(int pass=0;pass<8;pass++){
            settle();
            if(screen.recommendationsReady()&&ActivitySmokeTest.text(root,"下一项")!=null)return;
        }
        fail("Current review item was not bound after foreground validation");
    }
    private static View button(String name){
        var v=ActivitySmokeTest.text(panel(),name);
        assertNotNull(name,v);
        return v;
    }

    @Test public void pauseWithoutStopRejectsStaleNavigationBeforeAndAfterResume(){
        try(var host=f.open()){
            var owner=host.get();
            var route=enter(owner);settle();
            var stale=button("下一项");
            var confirm=containing(panel(),"并继续");
            assertNotNull(confirm);
            host.pause();
            stale.performClick();
            assertEquals("delayed click during pause",0,route.at);
            host.resume();settle();
            stale.performClick();
            confirm.performClick();settle();
            assertEquals(0,route.at);
            assertTrue(route.skipped.isEmpty());
            assertTrue(owner.stateHolder().staged.isEmpty());
            assertTrue(button("下一项").performClick());settle();
            assertEquals(1,route.at);
            assertEquals(Set.of(route.keys.get(0)),route.skipped);
        }
    }

    @Test public void fingerLiftFromBeforePauseCannotAdvanceTheRestoredItem(){
        try(var host=f.open()){
            var route=enter(host.get());settle();
            GalleryInteractionTest.layout(panel(),390,844);
            View old=button("下一项");
            float x=old.getWidth()/2f,y=old.getHeight()/2f;
            long down=SystemClock.uptimeMillis();
            assertTrue(GalleryInteractionTest.touch(old,MotionEvent.ACTION_DOWN,x,y,down));
            host.pause().resume();settle();
            GalleryInteractionTest.touch(old,MotionEvent.ACTION_UP,x,y,down);
            settle();
            assertEquals(0,route.at);
            assertTrue(route.skipped.isEmpty());
            GalleryInteractionTest.layout(panel(),390,844);
            View next=button("下一项");
            long fresh=SystemClock.uptimeMillis();
            assertTrue(GalleryInteractionTest.touch(next,MotionEvent.ACTION_DOWN,x,y,fresh));
            assertTrue(GalleryInteractionTest.touch(next,MotionEvent.ACTION_UP,x,y,fresh));
            settle();
            assertEquals(1,route.at);
            assertEquals(Set.of(route.keys.get(0)),route.skipped);
        }
    }

    @Test public void repeatedCallbacksAcrossNewButtonsAreCoalescedButFreshTapsStillWork(){
        try(var host=f.open()){
            var owner=host.get();
            var route=enter(owner);settle();
            host.pause().resume();settle();
            View before=button("下一项");
            assertTrue(before.performAccessibilityAction(
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK,null));settle();
            assertEquals(1,route.at);
            View next=button("下一项");
            assertNotSame(before,next);
            for(int i=0;i<3;i++){next.performClick();settle();}
            assertEquals(1,route.at);
            assertEquals(Set.of(route.keys.get(0)),route.skipped);
            GalleryInteractionTest.layout(panel(),390,844);
            float x=next.getWidth()/2f,y=next.getHeight()/2f;
            long down=SystemClock.uptimeMillis();
            assertTrue(GalleryInteractionTest.touch(next,MotionEvent.ACTION_DOWN,x,y,down));
            assertTrue(GalleryInteractionTest.touch(next,MotionEvent.ACTION_UP,x,y,down));
            settle();
            assertEquals(2,route.at);
            assertTrue(owner.stateHolder().staged.isEmpty());
        }
    }

    @Test public void immediateRestartsWhileFirstReadIsQueuedStayOnFirstCandidate()throws Exception{
        try(var host=f.open()){
            var owner=host.get();
            var release=new CountDownLatch(1);
            var blocker=TaskUi.interactionWorker.submit(()->release.await(15,TimeUnit.SECONDS));
            AssistWorkflow.Route route;
            try{
                route=enter(owner);
                for(int i=0;i<3;i++)host.pause().stop().restart().start().resume().visible();
            }finally{release.countDown();}
            assertTrue(blocker.get(15,TimeUnit.SECONDS));
            awaitItem(owner,panel());
            assertSame(route,owner.workflow().memory.open);
            assertEquals(0,route.at);
            assertNotNull(containing(panel(),"1 / 3"));
            assertTrue(route.skipped.isEmpty());
            assertTrue(route.confirmed.isEmpty());
            assertTrue(owner.stateHolder().staged.isEmpty());
            assertFalse(button("上一项").isEnabled());
            assertTrue(button("下一项").performClick());settle();
            assertEquals(1,route.at);
            assertNotNull(containing(panel(),"2 / 3"));
        }
    }

    @Test public void returningFromViewerAndBackgroundRetainsOrderPicksAndStagedItem(){
        try(var host=f.open()){
            var owner=host.get();
            var route=enter(owner);settle();
            var order=List.copyOf(route.keys);
            assertTrue(containing(panel(),"并继续").performClick());settle();
            assertEquals(1,route.at);
            var staged=Map.copyOf(owner.stateHolder().staged);
            assertEquals(Set.of(order.get(0)),staged.keySet());
            var grid=reviewGrid(panel());
            assertEquals(2,grid.count());
            long removed=grid.idAt(0),kept=grid.idAt(1);
            assertTrue(grid.tap(0));
            assertTrue(grid.hold(1));
            var viewer=Shadows.shadowOf(owner).getNextStartedActivityForResult();
            assertNotNull(viewer);
            assertEquals(kept,viewer.intent.getLongExtra("selectedId",-1));
            host.pause().stop().restart().start();
            owner.onActivityResult(AssistActivity.REVIEW_VIEWER,Activity.RESULT_CANCELED,null);
            host.resume().visible();awaitItem(owner,panel());
            for(int i=0;i<2;i++){
                var stale=button("下一项");
                host.pause().stop().restart().start().resume().visible();
                awaitItem(owner,panel());
                stale.performClick();settle();
                assertSame(route,owner.workflow().memory.open);
                assertEquals(order,route.keys);
                assertEquals(1,route.at);
                assertTrue(route.skipped.isEmpty());
                assertEquals(Set.of(order.get(0)),route.confirmed);
                assertEquals(staged,owner.stateHolder().staged);
                assertEquals(Set.of(kept),owner.workflow().memory.edits.get(order.get(1)).selected);
                assertEquals(removed,reviewGrid(panel()).idAt(0));
                assertNotNull(containing(panel(),"已选 1 / 2"));
            }
            assertTrue(button("上一项").performClick());settle();
            assertEquals(0,route.at);
            assertTrue(button("下一项").performClick());settle();
            assertEquals(1,route.at);
            assertNotNull(containing(panel(),"已选 1 / 2"));
            assertEquals(staged,owner.stateHolder().staged);
        }
    }

    @Test public void openFiltersPreventUnderlyingButtonsFromChangingTheRoute(){
        try(var host=f.open()){
            var owner=host.get();
            var route=enter(owner);settle();
            var quick=dialog();
            View next=button("下一项"),confirm=containing(panel(),"并继续");
            assertNotNull(confirm);
            assertTrue(description(panel(),"筛选").performClick());settle();
            var filters=dialog();
            assertNotSame(quick,filters);
            assertTrue(filters.isShowing());
            next.performClick();
            confirm.performClick();settle();
            assertEquals(0,route.at);
            assertTrue(route.skipped.isEmpty());
            assertTrue(owner.stateHolder().staged.isEmpty());
            filters.cancel();settle();
            assertTrue(quick.isShowing());
            assertTrue(ActivitySmokeTest.text(quick.getWindow().getDecorView(),"下一项").performClick());
            settle();
            assertEquals(1,route.at);
        }
    }

    @Test public void filterDraftAppliesOnlyAfterSameCandidateWasValidatedAgain()throws Exception{
        try(var host=f.open()){
            var owner=host.get();
            var route=enter(owner);settle();
            var review=dialog();
            var grid=reviewGrid(panel());
            assertTrue(grid.tap(0));
            long selected=grid.idAt(1);
            assertTrue(description(panel(),"筛选").performClick());settle();
            var filters=dialog();
            action("仅已选");
            var release=new CountDownLatch(1);
            var blocker=TaskUi.recommendationWorker.submit(()->release.await(15,TimeUnit.SECONDS));
            try{
                host.pause().stop().restart().start().resume().visible();
                // Until the visibility check completes, applying must leave this draft open.
                filters.getButton(-1).performClick();
                assertTrue(filters.isShowing());
            }finally{release.countDown();}
            assertTrue(blocker.get(15,TimeUnit.SECONDS));
            awaitItem(owner,review.getWindow().getDecorView());
            assertTrue(filters.getButton(-1).performClick());settle();
            assertFalse(filters.isShowing());
            assertTrue(review.isShowing());
            assertEquals(1,grid.count());
            assertEquals(selected,grid.idAt(0));
            assertEquals(0,route.at);
            assertTrue(route.skipped.isEmpty());
        }
    }

    @Test public void imagesHiddenWhileStoppedCannotComeBackOrAdvanceTheQueue(){
        try(var host=f.open()){
            var owner=host.get();
            var route=enter(owner);settle();
            var stale=button("下一项");
            host.pause().stop();
            f.db.getWritableDatabase().execSQL("UPDATE media SET hidden=1");
            host.restart().start().resume().visible();awaitItem(owner,panel());
            stale.performClick();settle();
            assertSame(route,owner.workflow().memory.open);
            assertEquals(0,route.at);
            assertNotNull(containing(panel(),"1 / 3"));
            assertNotEquals(View.VISIBLE,reviewGrid(panel()).view.getVisibility());
            assertNull(containing(panel(),"并继续"));
            assertNotNull(button("重试"));
            assertTrue(route.skipped.isEmpty());
            assertTrue(owner.stateHolder().staged.isEmpty());
        }
    }
}
