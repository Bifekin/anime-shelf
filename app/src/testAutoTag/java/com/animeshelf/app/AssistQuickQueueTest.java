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

    private List<AssistRank.Row> candidates(AssistActivity owner,int count){
        var rows=new ArrayList<AssistRank.Row>();
        for(int i=0;i<count;i++){
            var row=new AssistRank.Row(0,new AssistRank.Feature(i,"queue_"+i,0),"候选 "+i);
            row.add(f.images.get(0).id,230);
            rows.add(row);
        }
        owner.currentResult().novel.addAll(rows);
        return rows;
    }

    @Test public void previousStopsOnIgnoredEntryAndConsecutiveEmptyEntriesEachNeedOneTap()throws Exception{
        try(var host=f.open()){
            var owner=host.get();
            var flow=owner.workflow();
            var rows=candidates(owner,4);
            for(int i=1;i<=2;i++)assertEquals(1,f.store.reject(rows.get(i).feature.key(),0,f.images,false).size());
            flow.start("发现新特征",rows,false);
            advance();
            var route=flow.memory.open;
            var root=dialog().getWindow().getDecorView();
            // A separate single-item request initiated before this queue may complete late.
            flow.detail(rows.get(3),0,"迟到的单项核对",new AssistStore.ReviewImages(f.images,Set.of()),
                    new AssistDialogs.Navigator(),null);
            assertNull(flow.memory.single);
            assertNotNull(containing(root,"候选 0"));
            var skip=ActivitySmokeTest.text(root,"下一项");
            assertTrue(skip.performClick());
            skip.performClick();
            flow.move(1,false); // No new candidate is bound yet.
            advance();
            assertEquals(1,route.at);
            assertEquals(Set.of(rows.get(0).key()),route.skipped);
            assertNotNull(containing(root,"2 / 4"));
            assertNotNull(containing(root,"没有可核对的图片"));
            owner.stateHolder().ignored.put(rows.get(0).key(),rows.get(0));
            var back=ActivitySmokeTest.text(root,"上一项");
            assertTrue(back.performClick());
            back.performClick();
            advance();
            assertEquals(0,route.at);
            assertNotNull(containing(root,"已忽略"));
            assertFalse(ActivitySmokeTest.text(root,"上一项").isEnabled());
            for(int step=1;step<=3;step++){
                assertTrue(ActivitySmokeTest.text(root,"下一项").performClick());
                advance();
                assertEquals(step,route.at);
                assertEquals(step,route.skipped.size());
                assertNotNull(containing(root,(step+1)+" / 4"));
            }
            assertTrue(flow.active());
            assertTrue(route.confirmed.isEmpty());
            assertTrue(owner.stateHolder().staged.isEmpty());
            dialog().dismiss();settle();
        }
    }

    @Test public void vanishedCandidatesStayAtCurrentPositionThroughReloadAndRecreation()throws Exception{
        try(var host=f.open()){
            var owner=host.get();
            var flow=owner.workflow();
            var rows=candidates(owner,4);
            flow.start("发现新特征",rows,false);
            advance();
            action("下一项");
            var route=flow.memory.open;
            assertEquals(1,route.at);
            // Real rankings do not contain the synthetic candidates inserted above.
            host.recreate();settle();
            var restored=host.get().workflow();
            assertSame(route,restored.memory.open);
            assertEquals(1,route.at);
            assertEquals(Set.of(rows.get(0).key()),route.skipped);
            var root=dialog().getWindow().getDecorView();
            assertNotNull(containing(root,"候选已变化"));
            assertNotNull(containing(root,"2 / 4"));
            action("重试");
            assertEquals(1,route.at);
            action("上一项");
            assertEquals(0,route.at);
            assertTrue(restored.active());
            assertTrue(host.get().stateHolder().staged.isEmpty());
            dialog().dismiss();settle();
        }
    }

    @Test public void revisitingAndRemovingAnItemClearsItsConfirmationCount()throws Exception{
        long sky=f.db.createTag("蓝天");
        f.store.link("blue_sky",sky);
        f.store.link("kimono",f.db.createTag("和服"));
        f.image("two","kimono=246");
        try(var host=f.open()){
            var owner=host.get();
            var rows=owner.currentResult().known;
            assertEquals(2,rows.size());
            owner.workflow().start("推荐标签",rows,false);
            advance();
            var route=owner.workflow().memory.open;
            var root=dialog().getWindow().getDecorView();
            assertNotNull(containing(root,"待确认"));
            assertTrue(containing(root,"并继续").performClick());advance();
            assertEquals(1,route.confirmed.size());
            assertNotNull(containing(root,"待确认"));
            action("上一项");
            assertNotNull(containing(root,"已确认"));
            action("清空");
            assertNotNull(containing(root,"已确认 · 修改待确认"));
            assertTrue(containing(root,"移出本批").performClick());advance();
            assertEquals(1,route.at);
            assertTrue(owner.stateHolder().staged.isEmpty());
            assertTrue(route.confirmed.isEmpty());
            assertEquals(Set.of(rows.get(0).key()),route.skipped);
            action("上一项");
            assertNotNull(containing(root,"待确认"));
            assertNull(containing(root,"已确认"));
            action("下一项");
            action("下一项");
            assertFalse(owner.workflow().active());
        }
    }

    @Test public void quickConfirmationSurvivesMappingReturnButDoesNotFollowANewVisit()throws Exception{
        f.store.link("blue_sky",f.db.createTag("蓝天"));
        f.store.link("kimono",f.db.createTag("和服"));
        f.image("two","kimono=246");
        try(var host=f.open()){
            var owner=host.get();
            var flow=owner.workflow();
            var rows=owner.currentResult().known;
            flow.start("推荐标签",rows,false);settle();
            var root=dialog().getWindow().getDecorView();
            assertTrue(containing(root,"并继续").performClick());settle();
            dialog().dismiss();settle();
            AssistMappingManager.open(owner,f.store,()->{});
            var intent=Shadows.shadowOf(owner).getNextStartedActivity();
            assertEquals(AssistMappingActivity.class.getName(),intent.getComponent().getClassName());
            host.pause().stop();
            try(var page=org.robolectric.Robolectric.buildActivity(AssistMappingActivity.class,intent).setup()){
                settle();
                page.get().finish();
            }
            host.restart().start().resume().visible();settle();
            flow.start("推荐标签",owner.currentResult().known,true);settle();
            assertNotNull(containing(dialog().getWindow().getDecorView(),"已确认"));
            dialog().dismiss();settle();
            var staged=owner.stateHolder().staged;
            var key=rows.get(0).key();
            var old=staged.get(key);
            staged.put(key,new AssistStore.Confirmation(old.tag,old.feature,old.name,old.images));
            flow.start("推荐标签",owner.currentResult().known,true);settle();
            assertNotNull(containing(dialog().getWindow().getDecorView(),"待确认"));
            dialog().dismiss();settle();
        }
        try(var host=f.open()){
            assertTrue(host.get().workflow().memory.quickConfirmed.isEmpty());
        }
    }

    @Test public void applyingAnotherTagKeepsSkippedManualExclusions()throws Exception{
        long sky=f.db.createTag("蓝天"),kimono=f.db.createTag("和服");
        f.store.link("blue_sky",sky);
        f.store.link("kimono",kimono);
        var second=f.image("two","kimono=246");
        try(var host=f.open()){
            var owner=host.get();
            var first=owner.currentResult().known.stream().filter(r->r.tag==sky).findFirst().orElseThrow();
            var other=owner.currentResult().known.stream().filter(r->r.tag==kimono).findFirst().orElseThrow();
            var flow=owner.workflow();
            flow.start("推荐标签",List.of(first,other),false);
            advance();
            var root=dialog().getWindow().getDecorView();
            assertTrue(reviewGrid(root).tap(0));
            action("下一项");
            assertTrue(containing(root,"并继续").performClick());settle();
            assertEquals(Set.of(other.key()),owner.stateHolder().staged.keySet());
            assertTrue(description(owner.findViewById(android.R.id.content),"应用已确认标签").performClick());settle();
            assertTrue(dialog().getButton(-1).performClick());settle();
            assertEquals(Set.of(kimono),f.store.tagsFor(second.id,false));
            assertTrue(owner.stateHolder().staged.isEmpty());
            var retained=flow.memory.edits.get(first.key());
            assertNotNull(retained);
            assertTrue(retained.manual);
            assertTrue(retained.excluded.contains(f.images.get(0).id));
            assertFalse(flow.memory.edits.containsKey(other.key()));
        }
    }

    @Test public void reselectingAnExcludedPhotoSurvivesBacktrackingAndRecreation()throws Exception{
        long sky=f.db.createTag("蓝天"),kimono=f.db.createTag("和服");
        f.store.link("blue_sky",sky);
        f.store.link("kimono",kimono);
        f.image("two","blue_sky=225","kimono=245");
        try(var host=f.open()){
            var owner=host.get();
            var first=owner.currentResult().known.stream().filter(r->r.tag==sky).findFirst().orElseThrow();
            var other=owner.currentResult().known.stream().filter(r->r.tag==kimono).findFirst().orElseThrow();
            var flow=owner.workflow();
            flow.start("推荐标签",List.of(first,other),false);
            advance();
            var root=dialog().getWindow().getDecorView();
            var grid=reviewGrid(root);
            long excluded=grid.idAt(0);
            assertTrue(grid.tap(0));
            assertTrue(containing(root,"并继续").performClick());advance();
            assertTrue(flow.memory.excluded.get(first.key()).contains(excluded));
            action("上一项");
            assertNotNull(containing(root,"已选 1 / 2"));
            assertTrue(grid.tap(0));
            action("下一项");
            action("上一项");
            assertNotNull(containing(root,"已选 2 / 2"));
            host.recreate();settle();advance();
            var restored=host.get().workflow();
            root=dialog().getWindow().getDecorView();
            assertNotNull(containing(root,"已选 2 / 2"));
            assertNotNull(containing(root,"已确认 · 修改待确认"));
            assertEquals(Set.of(first.key()),restored.unconfirmedKeys());
            assertEquals(1,host.get().stateHolder().staged.get(first.key()).images.size());
            assertTrue(containing(root,"并继续").performClick());advance();
            assertEquals(2,host.get().stateHolder().staged.get(first.key()).images.size());
            assertFalse(restored.memory.excluded.get(first.key()).contains(excluded));
            action("下一项");
        }
    }

    @Test public void undoRemoveAllRestoresManualDecisionsAndAppliesOnlyConfirmedTargets()throws Exception{
        long sky=f.db.createTag("蓝天"),kimono=f.db.createTag("和服");
        f.store.link("blue_sky",sky);
        f.store.link("kimono",kimono);
        var second=f.image("two","blue_sky=252","kimono=246");
        try(var host=f.open()){
            var owner=host.get();
            var first=owner.currentResult().known.stream().filter(r->r.tag==sky).findFirst().orElseThrow();
            var other=owner.currentResult().known.stream().filter(r->r.tag==kimono).findFirst().orElseThrow();
            var flow=owner.workflow();
            flow.shortcut(first);settle();
            flow.shortcut(other);settle();
            assertEquals(2,owner.stateHolder().staged.size());
            flow.start("推荐标签",List.of(first),true);
            advance();
            assertTrue(reviewGrid(dialog().getWindow().getDecorView()).tap(0));
            action("下一项");
            var edited=flow.memory.edits.get(first.key());
            assertEquals(1,edited.selected.size());
            flow.pending();settle();
            var root=dialog().getWindow().getDecorView();
            assertNotNull(containing(root,"预计新增 1 条关联"));
            assertNotNull(containing(root,"1 项调整未确认"));
            action("移出全部");
            assertTrue(owner.stateHolder().staged.isEmpty());
            assertTrue(flow.memory.edits.isEmpty());
            action("撤销移出");
            assertSame(edited,flow.memory.edits.get(first.key()));
            assertEquals(Set.of(first.key()),flow.unconfirmedKeys());
            assertNotNull(containing(root,"预计新增 1 条关联"));
            assertNotNull(containing(root,"1 项调整未确认"));
            assertEquals(2,child(root,android.widget.ListView.class).getCount());
            action("应用标注");
            assertTrue(dialog().getButton(-1).performClick());settle();
            assertTrue(f.store.tagsFor(f.images.get(0).id,false).isEmpty());
            assertEquals(Set.of(kimono),f.store.tagsFor(second.id,false));
            assertEquals(Set.of(first.key()),owner.stateHolder().staged.keySet());
            for(int attempt=0;attempt<5&&!owner.recommendationsReady();attempt++){
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
                settle();
            }
            assertTrue(owner.recommendationsReady());
            flow.pending();settle();
            root=dialog().getWindow().getDecorView();
            assertNotNull(containing(root,"预计新增 0 条关联"));
            assertFalse(ActivitySmokeTest.text(root,"应用标注").isEnabled());
            var list=child(root,android.widget.ListView.class);
            var item=list.getAdapter().getView(0,null,list);
            assertTrue(containing(item,"蓝天 · 调整未确认").performClick());settle();
            assertNotNull(containing(dialog().getWindow().getDecorView(),"已选 1 / 2"));
            dialog().dismiss();settle();
        }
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
                assertTrue(ActivitySmokeTest.text(root,"下一项").performClick());advance();
            }
            assertNotNull(containing(root,"11 / 13"));
            for(int i=0;i<10;i++){
                assertTrue(ActivitySmokeTest.text(root,"上一项").performClick());advance();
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
