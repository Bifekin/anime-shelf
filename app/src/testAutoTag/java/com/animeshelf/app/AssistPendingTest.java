package com.animeshelf.app;

import android.app.AlertDialog;
import android.view.View;
import android.widget.EditText;
import android.widget.ListView;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static com.animeshelf.app.AssistReviewTest.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="zh-rCN-w320dp-h640dp-night-mdpi")
public class AssistPendingTest {
    private final AssistReviewTest fixture=new AssistReviewTest();
    private Models.MediaItem high,low;
    private long sky;
    @Before public void setup()throws Exception{
        fixture.setup();
        sky=fixture.db.createTag("天空");
        fixture.store.link("blue_sky",sky);
        high=fixture.image("high","blue_sky=243");
        low=fixture.image("low","blue_sky=242");
    }
    @After public void teardown(){fixture.stop();}

    private static void approve(){
        AlertDialog before=dialog();
        assertNotNull(before.getButton(-1));
        assertTrue(before.getButton(-1).performClick());
        settle();
    }

    private static void start(AssistActivity screen){
        screen.workflow().batch("推荐标签",screen.currentResult().known);
        settle();
    }

    @Test public void explicitPreviewUsesPerPhotoBoundaryAndStaysDraftOnly()throws Exception{
        try(var host=fixture.open()){
            AssistActivity screen=host.get();
            start(screen);
            approve();
            assertTrue(message().contains("95%"));
            assertTrue(message().contains("预计新增 1 条关联"));
            assertTrue(screen.stateHolder().staged.isEmpty());
            approve();
            var staged=screen.stateHolder().staged.get("t"+sky);
            assertNotNull(staged);
            assertEquals(Map.of(high.id,"blue_sky"),staged.sources);
            assertEquals(1,staged.images.size());
            assertEquals(high.id,staged.images.get(0).id);
            assertTrue(fixture.store.tagsFor(high.id,false).isEmpty());
            assertTrue(fixture.store.tagsFor(low.id,false).isEmpty());
        }
    }

    @Test public void customThresholdAndMappingChangeCannotExpandLastPreview()throws Exception{
        try(var host=fixture.open()){
            AssistActivity screen=host.get();
            start(screen);
            action("自定义");
            EditText percent=child(dialog().getWindow().getDecorView(),EditText.class);
            percent.setText("101");
            approve();
            assertNotNull(percent.getError());
            percent.setText("90");
            approve();
            assertTrue(message().contains("预计新增 2 条关联"));
            fixture.store.link("blue_sky",fixture.db.createTag("另一标签"));
            approve();
            assertTrue(screen.stateHolder().staged.isEmpty());
            assertTrue(fixture.store.tagsFor(high.id,false).isEmpty());
        }
    }

    @Test public void quickAddUsesEligibleImagesAndRemoveAllCanBeUndone()throws Exception{
        try(var host=fixture.open()){
            AssistActivity screen=host.get();
            var flow=screen.workflow();
            var row=screen.currentResult().known.get(0);
            flow.shortcut(row);
            settle();
            assertTrue(flow.quickAdded(row));
            assertEquals(2,screen.stateHolder().staged.get(row.key()).images.size());
            flow.pending();
            settle();
            ListView list=child(dialog().getWindow().getDecorView(),ListView.class);
            assertEquals(1,list.getCount());
            action("移出全部");
            assertTrue(screen.stateHolder().staged.isEmpty());
            assertFalse(flow.quickAdded(row));
            action("撤销移出");
            assertTrue(flow.quickAdded(row));
            assertEquals(1,list.getCount());
            var item=list.getAdapter().getView(0,null,list);
            assertTrue(ActivitySmokeTest.text(item,"移出").performClick());
            settle();
            assertTrue(screen.stateHolder().staged.isEmpty());
            assertFalse(flow.quickAdded(row));
            assertTrue(fixture.store.tagsFor(high.id,false).isEmpty());
        }
    }

    @Test public void tapsOnTwoDifferentButtonsStageBothEvenWithDuplicateTapAndOpeningPending()throws Exception{
        long kimono=fixture.db.createTag("和服");
        fixture.store.link("kimono",kimono);
        var extra=fixture.image("kimono","kimono=242");
        fixture.context.getSharedPreferences("assist",0).edit().putBoolean("recommendationShortcuts",true).apply();
        try(var host=fixture.open()){
            AssistActivity screen=host.get();
            View root=screen.findViewById(android.R.id.content);
            GalleryInteractionTest.layout(root,320,640);
            var rows=AssistRecyclerTestUi.recommendationRows(root);
            View first=rows.visible(AssistNavigationTest.indexOf(rows,"天空 · "));
            View second=rows.visible(AssistNavigationTest.indexOf(rows,"和服 · "));
            assertNotNull(first);
            assertNotNull(second);
            View a=ActivitySmokeTest.text(first,"＋"),b=ActivitySmokeTest.text(second,"＋");
            assertNotNull(a);
            assertNotNull(b);
            CountDownLatch gate=holdReads();
            try{
                assertTrue(a.performClick());
                assertTrue(a.performClick());
                assertTrue(b.performClick());
                assertTrue(screen.workflow().adding());
                screen.workflow().pending();
            }finally{gate.countDown();}
            settle();settle();
            assertFalse(screen.workflow().adding());
            assertEquals(List.of("t"+sky,"t"+kimono),List.copyOf(screen.stateHolder().staged.keySet()));
            assertEquals(2,child(dialog().getWindow().getDecorView(),ListView.class).getCount());
            assertTrue(fixture.store.tagsFor(extra.id,false).isEmpty());
            assertTrue(fixture.store.tagsFor(high.id,false).isEmpty());
        }
    }

    private static CountDownLatch holdReads(){
        CountDownLatch gate=new CountDownLatch(1);
        TaskUi.interactionWorker.execute(()->{
            try{gate.await(10,TimeUnit.SECONDS);}
            catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
        });
        return gate;
    }

    @Test public void plusReopensAnEditedReviewAndKeepsTheManualSelection()throws Exception{
        fixture.context.getSharedPreferences("assist",0).edit().putBoolean("recommendationShortcuts",true).apply();
        try(var host=fixture.open()){
            AssistActivity screen=host.get();
            var rows=AssistRecyclerTestUi.recommendationRows(screen.findViewById(android.R.id.content));
            int index=AssistNavigationTest.indexOf(rows,"天空 · ");
            assertNotNull(ActivitySmokeTest.text(rows.bind(index,null),"＋"));
            assertTrue(rows.tap(index));settle();
            View pane=dialog().getWindow().getDecorView();
            assertTrue(AssistRecyclerTestUi.reviewGrid(pane).tap(0));
            assertTrue(description(pane,"关闭核对窗口").performClick());settle();
            assertTrue(rows.textAt(index).contains("已调整"));
            GalleryInteractionTest.layout(screen.findViewById(android.R.id.content),320,640);
            View plus=ActivitySmokeTest.text(rows.visible(index),"＋");
            assertTrue(plus.getContentDescription().toString().contains("继续核对"));
            assertTrue(plus.performClick());settle();
            assertNotNull(containing(dialog().getWindow().getDecorView(),"已选 1 / 2"));
            assertTrue(screen.stateHolder().staged.isEmpty());
        }
    }

    @Test public void quickReceiptCanUndoOnlyTheOriginalUneditedDraft()throws Exception{
        try(var host=fixture.open()){
            AssistActivity screen=host.get();
            View root=screen.findViewById(android.R.id.content);
            var flow=screen.workflow();
            var row=screen.currentResult().known.get(0);
            flow.shortcut(row);
            settle();
            assertNotNull(containing(root,"已加入待应用 · 2 张"));
            assertTrue(ActivitySmokeTest.text(root,"撤回").performClick());
            settle();
            assertTrue(screen.stateHolder().staged.isEmpty());
            flow.shortcut(row);
            settle();
            var manual=new AssistStore.Confirmation(sky,null,row.title,List.of(high));
            screen.stateHolder().staged.put(row.key(),manual);
            assertTrue(ActivitySmokeTest.text(root,"撤回").performClick());
            assertSame(manual,screen.stateHolder().staged.get(row.key()));
            assertTrue(fixture.store.tagsFor(high.id,false).isEmpty());
        }
    }

    @Test public void applyingIndependentLabelDoesNotPublishOldDecisionDuringManualRecheck()throws Exception{
        long kimono=fixture.db.createTag("和服");
        fixture.store.link("kimono",kimono);
        var other=fixture.image("kimono","kimono=251");
        try(var host=fixture.open()){
            var screen=host.get();
            var a=screen.currentResult().known.stream().filter(r->r.tag==sky).findFirst().orElseThrow();
            var b=screen.currentResult().known.stream().filter(r->r.tag==kimono).findFirst().orElseThrow();
            var flow=screen.workflow();
            flow.shortcut(a);settle();
            flow.shortcut(b);settle();
            flow.edit(a.key());settle();
            var pane=dialog().getWindow().getDecorView();
            assertTrue(AssistRecyclerTestUi.reviewGrid(pane).tap(0));
            assertTrue(description(pane,"关闭核对窗口").performClick());settle();
            assertEquals(java.util.Set.of(a.key()),flow.unconfirmedKeys());
            screen.applyPending();settle();
            assertNotNull(containing(dialog().getWindow().getDecorView(),"1 项调整未确认"));
            approve();
            assertEquals(java.util.Set.of(kimono),fixture.store.tagsFor(other.id,false));
            assertTrue(fixture.store.tagsFor(high.id,false).isEmpty());
            assertTrue(fixture.store.tagsFor(low.id,false).isEmpty());
            assertEquals(java.util.Set.of(a.key()),screen.stateHolder().staged.keySet());
            flow.edit(a.key());settle();
            assertNotNull(containing(dialog().getWindow().getDecorView(),"已选 1 / 2"));
            action("加入本批");
            assertTrue(flow.unconfirmedKeys().isEmpty());
            assertEquals(1,screen.stateHolder().staged.get(a.key()).images.size());
        }
    }

    @Test public void stoppedScopeDropsQueuedItemsAndPreventsLateCompletion()throws Exception{
        fixture.store.link("kimono",fixture.db.createTag("和服"));
        fixture.image("other","kimono=246");
        try(var host=fixture.open()){
            AssistActivity screen=host.get();
            var flow=screen.workflow();
            var rows=screen.currentResult().known;
            CountDownLatch gate=holdReads();
            try{
                flow.shortcut(rows.get(0));
                flow.shortcut(rows.get(1));
                assertTrue(flow.adding());
                flow.pause();
                assertFalse(flow.adding());
            }finally{gate.countDown();}
            settle();
            assertTrue(screen.stateHolder().staged.isEmpty());
            assertTrue(flow.memory.shortcuts.isEmpty());
        }
    }

    @Test public void unconfirmedManualEditKeepsWholeCandidateOutOfBulkAccept()throws Exception{
        try(var host=fixture.open()){
            AssistActivity screen=host.get();
            var row=screen.currentResult().known.get(0);
            var edit=new AssistCheckSelection();
            edit.toggle(high.id,false);
            screen.workflow().memory.edits.put(row.key(),edit);
            start(screen);
            approve();
            assertTrue(message().contains("临时选择"));
            assertTrue(screen.stateHolder().staged.isEmpty());
            assertTrue(edit.excluded.contains(high.id));
        }
    }

    @Test public void visitingWithoutEditingDoesNotBlockHighConfidence()throws Exception{
        try(var host=fixture.open()){
            AssistActivity screen=host.get();
            var row=screen.currentResult().known.get(0);
            var edit=new AssistCheckSelection();
            edit.seed(fixture.images,row,null,null);
            screen.workflow().memory.edits.put(row.key(),edit);
            start(screen);
            approve();
            approve();
            assertEquals(1,screen.stateHolder().staged.get(row.key()).images.size());
            assertFalse(screen.workflow().memory.edits.containsKey(row.key()));
        }
    }

    @Test public void cancelledPreparationCannotPublishAfterDismissal()throws Exception{
        try(var host=fixture.open()){
            AssistActivity screen=host.get();
            start(screen);
            CountDownLatch gate=holdReads();
            try{
                dialog().getButton(-1).performClick();
                dialog().cancel();
            }finally{gate.countDown();}
            settle();
            assertTrue(screen.stateHolder().staged.isEmpty());
            assertFalse(dialog().isShowing());
        }
    }
}
