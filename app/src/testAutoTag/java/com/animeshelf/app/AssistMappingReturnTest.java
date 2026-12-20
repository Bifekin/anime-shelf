package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.view.View;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.animeshelf.app.AssistRecyclerTestUi.reviewGrid;
import static com.animeshelf.app.AssistReviewTest.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class AssistMappingReturnTest {
    private final AssistReviewTest f=new AssistReviewTest();

    @Before public void prepare()throws Exception{f.setup();}
    @After public void close(){f.stop();}

    private static View panel(){return dialog().getWindow().getDecorView();}
    private static void confirm(){
        assertTrue(containing(panel(),"并继续").performClick());
        settle();
    }

    @Test public void restartRechecksOnlyChangedSourcesAndDoesNotQueueASecondRead()throws Exception{
        long sky=f.db.createTag("天空类"),blue=f.db.createTag("蓝天"),garment=f.db.createTag("和服");
        f.store.link("blue_sky",sky);
        f.store.link("cloud",sky);
        f.store.link("kimono",garment);
        var one=f.image("one","blue_sky=240");
        var two=f.image("two","cloud=248");
        var other=f.image("other","kimono=230");
        try(var host=f.open()){
            var owner=host.get();
            var flow=owner.workflow();
            var rows=owner.currentResult().known;
            var group=rows.stream().filter(row->row.tag==sky).findFirst().orElseThrow();
            var extra=rows.stream().filter(row->row.tag==garment).findFirst().orElseThrow();
            flow.start("推荐标签",List.of(group,extra),false);
            settle();confirm();
            assertTrue(reviewGrid(panel()).tap(0));
            dialog().dismiss();settle();
            var edit=flow.memory.edits.get(extra.key());
            assertNotNull(edit);
            assertTrue(edit.manual);
            var route=flow.memory.resumes.get("推荐标签");
            assertEquals(1,route.at);
            var staged=owner.stateHolder().staged;
            assertEquals(2,staged.get(group.key()).images.size());
            host.pause().stop();
            f.store.link("blue_sky",blue);
            // On API 34 Robolectric's restart() calls performRestart(true), which already
            // dispatches onStart. Calling start() again would enqueue an artificial second read.
            int stoppedGeneration=ReflectionHelpers.getField(owner,"generation");
            host.restart();
            assertEquals(stoppedGeneration+1,(int)ReflectionHelpers.getField(owner,"generation"));
            assertFalse((boolean)ReflectionHelpers.getField(owner,"refreshQueued"));
            long before=Shadows.shadowOf(owner.getApplication()).getBroadcastIntents().stream()
                    .filter(i->(owner.getPackageName()+".FILES_CHANGED").equals(i.getAction())).count();
            owner.onActivityResult(AssistActivity.MAPPING,Activity.RESULT_OK,null);
            assertFalse((boolean)ReflectionHelpers.getField(owner,"refreshQueued"));
            host.resume().visible();
            settle();
            assertEquals(stoppedGeneration+1,(int)ReflectionHelpers.getField(owner,"generation"));
            assertEquals(before,Shadows.shadowOf(owner.getApplication()).getBroadcastIntents().stream()
                    .filter(i->(owner.getPackageName()+".FILES_CHANGED").equals(i.getAction())).count());
            assertFalse(owner.stateHolder().libraryChanged);
            assertSame(route,flow.memory.resumes.get("推荐标签"));
            assertEquals(1,route.at);
            assertSame(edit,flow.memory.edits.get(extra.key()));
            assertTrue(edit.manual);
            assertEquals(blue,(long)owner.currentResult().links.get("blue_sky"));
            assertEquals(Set.of(group.key()),staged.keySet());
            var kept=staged.get(group.key());
            assertEquals(sky,kept.tag);
            assertEquals(Map.of(two.id,"cloud"),kept.sources);
            assertTrue(flow.memory.quickConfirmed.contains(kept));
            assertEquals(1,f.store.preview(List.of(kept),Set.of()).total());
            for(var image:List.of(one,two,other))assertTrue(f.store.tagsFor(image.id,false).isEmpty());
        }
    }

    @Test public void unlinkingANewlyMappedFeatureCannotReopenTheOldTarget()throws Exception{
        var tag=f.db.createTag("服装");
        f.image("a","kimono=235");
        try(var host=f.open()){
            var owner=host.get();
            var flow=owner.workflow();
            var row=owner.currentResult().novel.get(0);
            flow.start("发现新特征",List.of(row),false);settle();
            f.store.link("kimono",tag);
            flow.linked(new AssistWorkflow.Target(tag,"服装"));
            settle();confirm();settle();
            assertTrue(flow.memory.mapped.containsKey(row.key()));
            assertEquals(1,owner.stateHolder().staged.size());
            host.pause();
            f.store.unmapFeature("kimono");
            owner.onActivityResult(AssistActivity.MAPPING,Activity.RESULT_OK,null);
            host.resume();settle();
            assertFalse(flow.memory.mapped.containsKey(row.key()));
            assertTrue(owner.stateHolder().staged.isEmpty());
            flow.start("发现新特征",owner.currentResult().novel,false);settle();
            assertNotNull(ActivitySmokeTest.text(panel(),"关联已有"));
            assertNull(containing(panel(),"并继续"));
            dialog().dismiss();
        }
    }

    @Test public void artistKeyCannotCarryOldPicksOrConfirmationToAnotherTag()throws Exception{
        var first=f.db.createTag("画师：原目标");
        var second=f.db.createTag("画师：新目标");
        f.store.link("artist:kantoku",first);
        f.image("a","kantoku=248");
        f.image("b","kantoku=235");
        try(var host=f.open()){
            var owner=host.get();
            var flow=owner.workflow();
            var row=owner.currentResult().artists.get(0);
            flow.start("已有画师",List.of(row),false);settle();
            assertTrue(reviewGrid(panel()).tap(0));
            confirm();
            assertEquals(first,owner.stateHolder().staged.get(row.key()).tag);
            flow.start("已有画师",List.of(row),true);settle();
            assertTrue(reviewGrid(panel()).tap(0));
            dialog().dismiss();settle();
            assertTrue(flow.memory.edits.get(row.key()).manual);
            host.pause().stop();
            f.store.link("artist:kantoku",second);
            owner.onActivityResult(AssistActivity.MAPPING,Activity.RESULT_OK,null);
            host.restart().resume().visible();settle();
            var latest=owner.currentResult().artists.get(0);
            assertEquals(row.key(),latest.key());
            assertEquals(second,latest.tag);
            assertFalse(flow.memory.edits.containsKey(row.key()));
            assertTrue(owner.stateHolder().staged.isEmpty());
            flow.start("已有画师",List.of(latest),false);settle();
            assertNotNull(containing(panel(),"画师：新目标"));
            assertNotNull(containing(panel(),"待确认"));
            assertNotNull(containing(panel(),"已选 2 / 2"));
            dialog().dismiss();
        }
    }

    @Test public void removingAnExplicitLinkWithTheSameInferredTargetPreservesTheDecision()throws Exception{
        long tag=f.db.createTag("blue sky");
        f.store.link("blue_sky",tag);
        f.image("a","blue_sky=240");
        try(var host=f.open()){
            var owner=host.get();
            var row=owner.currentResult().known.get(0);
            owner.workflow().start("推荐标签",List.of(row),false);
            settle();confirm();
            var decision=owner.stateHolder().staged.get(row.key());
            assertNotNull(decision);
            host.pause();
            f.store.unmapFeature("blue_sky");
            f.db.createTag("新增标签");
            owner.onActivityResult(AssistActivity.MAPPING,Activity.RESULT_OK,
                    new Intent().putExtra(AssistActivity.EXTRA_TAG_CREATED,true));
            host.resume();settle();
            assertEquals(tag,(long)owner.currentResult().links.get("blue_sky"));
            assertTrue(owner.stateHolder().libraryChanged);
            assertSame(decision,owner.stateHolder().staged.get(row.key()));
            assertTrue(owner.workflow().memory.quickConfirmed.contains(decision));
        }
    }
}
