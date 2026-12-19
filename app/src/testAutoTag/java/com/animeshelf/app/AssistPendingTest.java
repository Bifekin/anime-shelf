package com.animeshelf.app;

import android.app.AlertDialog;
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
            CountDownLatch gate=new CountDownLatch(1);
            TaskUi.interactionWorker.execute(()->{
                try{gate.await(10,TimeUnit.SECONDS);}
                catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
            });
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
