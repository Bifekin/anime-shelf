package com.animeshelf.app;

import android.view.View;
import androidx.recyclerview.widget.RecyclerView;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import static com.animeshelf.app.AssistReviewTest.*;
import static com.animeshelf.app.AssistRecyclerTestUi.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-mdpi")
public class AssistQuickQueueTest {
    private final AssistReviewTest f=new AssistReviewTest();

    @Before public void init()throws Exception{f.setup();f.image("one","blue_sky=248");}
    @After public void close(){f.stop();}
    private static void advance()throws Exception{
        TaskUi.interactionWorker.submit(()->{}).get(12,TimeUnit.SECONDS);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    }

    @Test public void oneGridAndNoHomeRebuildDuringOneHundredConfirmations()throws Exception{
        List<AssistRank.Row> entries=new ArrayList<>();
        for(int i=0;i<100;i++){
            long tag=f.db.createTag("角色"+i);
            AssistRank.Row row=new AssistRank.Row(tag,new AssistRank.Feature(i,"char_"+i,4),"角色"+i);
            row.add(f.images.get(0).id,249);
            entries.add(row);
        }
        try(var host=f.open()){
            AssistActivity owner=host.get();
            owner.currentResult().characters.addAll(entries);
            var list=recommendationRows(owner.findViewById(android.R.id.content));
            var before=list.adapter.lines();
            var flow=owner.workflow();
            flow.start("已有角色",entries,false);
            advance();
            var quick=dialog();
            View root=quick.getWindow().getDecorView();
            RecyclerView grid=reviewGrid(root).view;
            long[] elapsed=new long[100];
            for(int i=0;i<100;i++){
                assertTrue(flow.active());
                assertSame(before,list.adapter.lines());
                assertSame(grid,reviewGrid(root).view);
                assertNotNull("cursor "+i,containing(root,(i+1)+" / 100"));
                View confirm=containing(root,"并继续");
                long now=System.nanoTime();
                assertTrue(confirm.performClick());
                confirm.performClick(); // a stale callback cannot consume the next candidate
                advance();
                elapsed[i]=(System.nanoTime()-now)/1000;
                assertEquals(i+1,owner.stateHolder().staged.size());
            }
            assertFalse(flow.active());
            assertFalse(quick.isShowing());
            assertTrue(f.store.tagsFor(f.images.get(0).id,false).isEmpty());
            Arrays.sort(elapsed);
            System.out.println("ASSIST_QUEUE count=100 reuse=1 median_us="+elapsed[49]+" p95_us="+elapsed[94]);
            settle();
        }
    }

    @Test public void previousAndSkipDoNotChangeScopeOrDropManualExclusions()throws Exception{
        f.image("two","blue_sky=231");
        try(var host=f.open()){
            var owner=host.get();
            var result=owner.currentResult();
            var rows=new ArrayList<AssistRank.Row>();
            for(int i=0;i<13;i++){
                var row=new AssistRank.Row(0,new AssistRank.Feature(i,"item_"+i,0),"新特征 "+i);
                for(var image:f.images)row.add(image.id,230);
                result.novel.add(row);
                rows.add(row);
            }
            owner.workflow().start("发现新特征",rows,false);
            advance();
            View root=dialog().getWindow().getDecorView();
            assertTrue(reviewGrid(root).tap(0));
            for(int i=0;i<10;i++){
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250));
                assertTrue(ActivitySmokeTest.text(root,"跳过").performClick());advance();
            }
            assertNotNull(containing(root,"11 / 13"));
            for(int i=0;i<10;i++){
                assertTrue(ActivitySmokeTest.text(root,"上一个").performClick());advance();
            }
            assertNotNull(containing(root,"1 / 13"));
            assertNotNull(containing(root,"已选 1 / 2 张"));
            assertTrue(owner.stateHolder().staged.isEmpty());
            assertTrue(owner.stateHolder().ignored.isEmpty());
            dialog().dismiss();settle();
            assertFalse(owner.workflow().active());
        }
    }

    @Test public void linkingAfterPickingKeepsOriginalDecisionAndDoesNotAddTheExcludedImage()throws Exception{
        long id=f.db.createTag("服饰与天空");
        f.store.link("blue_sky",id);
        var first=f.images.get(0);
        var second=f.image("kimonoA","kimono=248");
        var third=f.image("kimonoB","kimono=240");
        try(var host=f.open()){
            var a=host.get();
            var original=a.currentResult().known.stream().filter(r->r.tag==id).findFirst().orElseThrow();
            var novel=a.currentResult().novel.stream().filter(r->r.title.equals("kimono")).findFirst().orElseThrow();
            a.workflow().start("推荐标签",List.of(original),false);
            settle();
            containing(dialog().getWindow().getDecorView(),"并继续").performClick();
            settle();
            assertEquals(1,a.stateHolder().staged.size());
            a.workflow().start("发现新特征",List.of(novel),false);
            settle();
            var page=dialog();
            View root=page.getWindow().getDecorView();
            var grid=reviewGrid(root);
            assertEquals(third.id,grid.idAt(0));
            assertTrue(grid.tap(0));
            action("关联已有");
            row(child(dialog().getWindow().getDecorView(),android.widget.ListView.class),"服饰与天空");
            settle();advance();
            assertTrue(page.isShowing());
            assertSame(grid.view,reviewGrid(root).view);
            assertNotNull(containing(root,"已选 2 / 3 张"));
            assertTrue(containing(root,"并继续").performClick());
            settle();
            var staged=a.stateHolder().staged.get(original.key());
            assertEquals(2,staged.images.size());
            assertEquals("blue_sky",staged.sources.get(first.id));
            assertEquals("kimono",staged.sources.get(second.id));
            assertFalse(staged.sources.containsKey(third.id));
            assertEquals(2,f.store.preview(List.of(staged),Set.of()).total());
            assertTrue(f.store.tagsFor(first.id,false).isEmpty());
        }
    }

    @Test public void newCandidatePreviewBecomesEditableWithoutReplacingTheGrid()throws Exception{
        f.image("pair","blue_sky=230");
        try(var host=f.open()){
            var a=host.get();
            Rows rows=recommendationRows(a.findViewById(android.R.id.content));
            row(rows,"发现新特征");
            row(rows,"blue sky · ");
            settle();
            var preview=dialog();
            View root=preview.getWindow().getDecorView();
            var before=reviewGrid(root);
            action("核对");
            assertSame(preview,dialog());
            assertSame(before.view,reviewGrid(root).view);
            assertTrue(before.tap(0));
            assertNotNull(containing(root,"已选 1 / 2 张"));
            assertTrue(a.stateHolder().staged.isEmpty());
            preview.dismiss();settle();
            assertTrue(f.store.mappings().isEmpty());
        }
    }
}
