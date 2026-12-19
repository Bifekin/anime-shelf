package com.animeshelf.app;

import static com.animeshelf.app.AssistRecyclerTestUi.*;

import android.app.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowToast;
import static org.junit.Assert.*;
import static com.animeshelf.app.AssistReviewTest.*;
import static com.animeshelf.app.AssistNavigationTest.awaitLinkedReview;
import static com.animeshelf.app.AssistNavigationTest.reviewCandidate;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34})
public class AssistSessionTest {
    AssistReviewTest f;
    @Before public void setup()throws Exception{f=new AssistReviewTest();f.setup();}
    @After public void stop(){f.stop();}
    static Grid grid(){return reviewGrid(dialog().getWindow().getDecorView());}
    private void apply(AssistActivity activity){description(activity.findViewById(android.R.id.content),"应用已确认标签").performClick();settle();dialog().getButton(-1).performClick();settle();}
    private static void awaitRecommendations(AssistActivity activity){
        for(int i=0;i<6;i++){
            settle();
            if(activity.recommendationsReady())return;
        }
        fail("Recommendations were not published after editing a mapping");
    }
    @Test public void creatingARecommendationTagPersistsItsDefinitionBeforeApplyingImages()throws Exception{
        Models.MediaItem image=f.image("a","kimono=240");
        try(var host=f.open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));
            row(rows,"发现新特征");row(rows,"kimono · ");
            var review=reviewCandidate();
            action("新建标签");
            assertTrue(dialog().getButton(-1).performClick());
            View root=awaitLinkedReview(review,"加入本批");
            long id=TagDraft.load(f.db,List.of()).names.get("kimono");
            assertTrue(id>0);assertEquals(Long.valueOf(id),f.store.mappings().get("kimono"));assertTrue(f.store.tagsFor(image.id,false).isEmpty());
            assertTrue(description(root,"关闭核对窗口").performClick());settle();
            assertFalse(review.isShowing());
            assertTrue(host.get().stateHolder().staged.isEmpty());
            assertNotNull(f.db.getTag(id));assertTrue(f.store.tagsFor(image.id,false).isEmpty());
        }
    }
    @Test public void linkingAnExistingTagKeepsManualExclusionsUntilApply()throws Exception{
        long tag=f.db.createTag("服饰");
        f.image("a","kimono=245");f.image("b","kimono=230");
        try(var host=f.open()){
            AssistActivity activity=host.get();
            Rows rows=recommendationRows(activity.findViewById(android.R.id.content));
            row(rows,"发现新特征");row(rows,"kimono · ");
            var review=reviewCandidate();
            Grid original=grid();
            long removed=original.idAt(0),kept=original.idAt(1);
            assertTrue(original.tap(0));
            action("关联已有");
            row(child(dialog().getWindow().getDecorView(),ListView.class),"服饰");
            View root=awaitLinkedReview(review,"加入本批");
            assertSame(original.view,reviewGrid(root).view);
            assertNotNull(containing(root,"已选 1 / 2"));
            assertEquals(Long.valueOf(tag),f.store.mappings().get("kimono"));
            assertTrue(activity.stateHolder().staged.isEmpty());
            assertTrue(ActivitySmokeTest.text(root,"加入本批").performClick());
            awaitRecommendations(activity);
            assertEquals(1,activity.stateHolder().staged.size());
            var staged=activity.stateHolder().staged.values().iterator().next();
            assertEquals(1,staged.images.size());
            assertEquals(kept,staged.images.get(0).id);
            assertTrue(f.store.tagsFor(removed,false).isEmpty());
            assertTrue(f.store.tagsFor(kept,false).isEmpty());
            apply(activity);
            awaitRecommendations(activity);
            assertEquals(Set.of(tag),f.store.tagsFor(kept,false));
            assertTrue(f.store.tagsFor(removed,false).isEmpty());
            assertFalse(f.store.rejected("kimono",removed));
        }
    }
    @Test public void anotherFeatureCanMapToANewlyAppliedTagWithoutAnEmptyGrid()throws Exception{
        Models.MediaItem a=f.image("a","blue_sky=240","cloud=235"),b=f.image("b","blue_sky=240","cloud=235");
        try(var host=f.open()){
            AssistActivity activity=host.get();Rows rows=recommendationRows(activity.findViewById(android.R.id.content));
            row(rows,"发现新特征");row(rows,"blue sky · ");
            var skyReview=reviewCandidate();
            action("新建标签");
            child(dialog().getWindow().getDecorView(),EditText.class).setText("天空类");
            assertTrue(dialog().getButton(-1).performClick());
            assertTrue(ActivitySmokeTest.text(awaitLinkedReview(skyReview,"加入本批"),"加入本批").performClick());
            awaitRecommendations(activity);
            assertTrue(f.store.tagsFor(a.id,false).isEmpty());
            assertTrue(f.store.tagsFor(b.id,false).isEmpty());
            assertEquals(1,activity.stateHolder().staged.size());
            apply(activity);
            awaitRecommendations(activity);
            long tag=TagDraft.load(f.db,List.of()).names.get("天空类");assertEquals(Set.of(tag),f.store.tagsFor(a.id,false));
            row(rows,"cloud · ");
            var cloudReview=reviewCandidate();
            var originalGrid=grid().view;
            action("关联已有");
            AlertDialog picker=dialog();
            assertNull(f.store.mappings().get("cloud"));
            row(child(picker.getWindow().getDecorView(),ListView.class),"天空类");
            View root=awaitLinkedReview(cloudReview,"无新增");
            assertFalse(picker.isShowing());
            assertEquals(Long.valueOf(tag),f.store.mappings().get("cloud"));
            assertNull(ActivitySmokeTest.text(activity.findViewById(android.R.id.content),"核对关联"));
            Grid grid=reviewGrid(root);
            assertSame(originalGrid,grid.view);
            assertEquals(2,grid.count());
            assertNotNull(containing(root,"已标 2 张不重复加入"));
            assertTrue(grid.bind(0).getContentDescription().toString().contains("已有此标签"));
            assertFalse(ActivitySmokeTest.text(root,"无新增").isEnabled());
            assertTrue(description(root,"关闭核对窗口").performClick());
            awaitRecommendations(activity);
            assertNotNull(containing(activity.findViewById(android.R.id.content),"待应用 0 项"));
            assertEquals(Set.of(tag),f.store.tagsFor(a.id,false));assertEquals(Set.of(tag),f.store.tagsFor(b.id,false));
            List<AssistMappingManager.Group> groups=AssistMappingManager.groups(f.store);assertEquals(1,groups.size());assertEquals(List.of("blue_sky","cloud"),groups.get(0).features());
        }
    }
    @Test public void undoStartsOverForEachVisitEvenWhenTheSelectionIsIdentical()throws Exception{
        long original=f.db.createTag("原有"),kimono=f.db.createTag("和服");f.store.link("kimono",kimono);Models.MediaItem image=f.image("a","kimono=240");f.db.addTagToMedia(image.id,original,"MANUAL",1);
        try(var host=f.open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));row(rows,"和服 · ");settle();action("加入本批");apply(host.get());
            call(host.get(),"undoBatch");assertNotNull(containing(dialog().getWindow().getDecorView(),"本次进入推荐页的第 1 批"));
            description(dialog().getWindow().getDecorView(),"关闭核对窗口").performClick();settle();
        }
        try(var host=f.open()){
            AlertDialog before=dialog();call(host.get(),"undoBatch");assertSame(before,dialog());assertTrue(ShadowToast.getTextOfLatestToast().contains("本次进入推荐页后没有"));
            assertEquals(Set.of(original,kimono),f.store.tagsFor(image.id,false));
        }
    }
    @Test public void sessionUndoNeverTouchesAnotherSessionAndCanWalkItsOwnBatches()throws Exception{
        Models.MediaItem image=f.image("a");long one=f.db.createTag("一"),two=f.db.createTag("二"),other=f.db.createTag("另一页");
        f.store.apply(List.of(new AssistStore.Confirmation(one,null,"一",List.of(image))),"visit-a");
        f.store.apply(List.of(new AssistStore.Confirmation(other,null,"另一页",List.of(image))),"visit-b");
        f.store.apply(List.of(new AssistStore.Confirmation(two,null,"二",List.of(image))),"visit-a");
        AssistStore.ReviewBatch batch=f.store.lastBatch("visit-a");assertEquals(2,batch.ordinal());assertEquals(1,batch.images().size());
        assertEquals(1,f.store.undo(batch.id(),"visit-a"));batch=f.store.lastBatch("visit-a");assertEquals(1,batch.ordinal());
        assertEquals(1,f.store.undo(batch.id(),"visit-a"));assertTrue(f.store.lastBatch("visit-a").tags().isEmpty());
        assertEquals(Set.of(other),f.store.tagsFor(image.id,false));assertFalse(f.store.lastBatch("visit-b").tags().isEmpty());assertTrue(f.store.lastBatch("fresh-visit").tags().isEmpty());
    }
    @Test public void rotatingThePagePreservesTheCurrentVisitAndUndo()throws Exception{
        long tag=f.db.createTag("和服");f.store.link("kimono",tag);Models.MediaItem image=f.image("a","kimono=240");
        try(var host=f.open()){
            row(recommendationRows(host.get().findViewById(android.R.id.content)),"和服 · ");settle();action("加入本批");apply(host.get());
            host.recreate();settle();call(host.get(),"undoBatch");assertNotNull(containing(dialog().getWindow().getDecorView(),"本次进入推荐页的第 1 批"));
            action("撤销本批标注");assertFalse(f.store.tagsFor(image.id,false).contains(tag));
        }
    }
    @Test public void rejectionRecordsShowMatchedPhotosAndRestoreOnlyCheckedPhotos()throws Exception{
        Models.MediaItem a=f.image("a","kimono=240"),b=f.image("b","kimono=240");
        try(var host=f.open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));row(rows,"发现新特征");row(rows,"kimono · ");action("不符合");
            assertEquals(a.id,grid().idAt(0));grid().tap(0);action("记为不符合");dialog().getButton(-1).performClick();settle();
            assertTrue(f.store.rejected("kimono",a.id));assertFalse(f.store.rejected("kimono",b.id));
            awaitRow(rows,"kimono · 1/2");
            AlertDialog records=AssistNavigationTest.records(host.get(),"不符合",1);
            row(AssistNavigationTest.list(records),"kimono · 不符合 1 张");assertEquals(1,grid().count());assertEquals(a.id,grid().idAt(0));
            action("重新加入候选");assertFalse(f.store.rejected("kimono",a.id));assertTrue(f.store.tagsFor(a.id,false).isEmpty());
            boolean found=false;for(int i=0;i<rows.count();i++)if(rows.textAt(i).toString().contains("kimono · 2/2"))found=true;assertTrue(found);
        }
    }
    private static void awaitRow(Rows list,String text){
        for(int attempt=0;attempt<8;attempt++){
            for(int i=1;i<list.count();i++)if(list.textAt(i).contains(text))return;
            settle();
        }
        fail("Missing refreshed row: "+text);
    }
    @Test public void mappingManagerShowsManyFeaturesForOneTagAndEditingKeepsFormalLabels()throws Exception{
        Models.MediaItem image=f.image("a");long tag=f.db.createTag("天空"),other=f.db.createTag("风景");f.db.addTagToMedia(image.id,tag,"MANUAL",1);
        f.store.link("blue_sky",tag);f.store.link("sky",tag);
        try(var host=Robolectric.buildActivity(AssistMappingActivity.class,AssistMappingActivity.intent(f.context,f.store.engine)).setup()){
            settle();
            ListView groups=child(host.get().getWindow().getDecorView(),ListView.class);row(groups,"天空 blue_sky、sky");
            child(dialog().getWindow().getDecorView(),ListView.class).performItemClick(null,0,0);action("更改映射对象");row(child(dialog().getWindow().getDecorView(),ListView.class),"风景");settle();
            assertEquals(2,AssistMappingManager.groups(f.store).size());assertEquals(Set.of(tag),f.store.tagsFor(image.id,false));
            assertEquals(Long.valueOf(other),f.store.mappings().get("blue_sky"));assertEquals(Long.valueOf(tag),f.store.mappings().get("sky"));
            assertEquals("修改映射成功",org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
        }
    }
    @Test public void characterAndArtistRowsUseTheSamePreviewSurface()throws Exception{
        f.image("a","hatsune_miku=245","kantoku=100");
        try(var host=f.open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));
            for(String[] candidate:List.of(new String[]{"角色候选","hatsune miku · "},new String[]{"画师候选","kantoku · "})){
                row(rows,candidate[0]);row(rows,candidate[1]);
                assertEquals(1,grid().count());
                var review=reviewCandidate();
                View root=review.getWindow().getDecorView();
                assertNull(ActivitySmokeTest.text(root,"下一项"));
                assertTrue(description(root,"关闭核对窗口").performClick());settle();
                assertFalse(review.isShowing());
            }
            assertTrue(f.store.mappings().isEmpty());
            assertTrue(host.get().stateHolder().staged.isEmpty());
        }
    }
    @Test public void applyingAnAlreadyReviewedArtistNeverOverwritesOrRecreatesEditedMappings()throws Exception{
        Models.MediaItem a=f.image("a"),b=f.image("b");long first=f.db.createTag("画师：原标签"),second=f.db.createTag("画师：新映射");
        f.store.link("artist:kantoku",first);
        var reviewed=new AssistStore.Confirmation(first,"artist:kantoku","画师：原标签",List.of(a),false);
        f.store.link("artist:kantoku",second);assertEquals(1,f.store.apply(List.of(reviewed),"visit"));
        assertEquals(Set.of(first),f.store.tagsFor(a.id,false));assertEquals(Long.valueOf(second),f.store.mappings().get("artist:kantoku"));
        f.store.unmapFeature("artist:kantoku");assertEquals(1,f.store.apply(List.of(new AssistStore.Confirmation(first,"artist:kantoku","画师：原标签",List.of(b),false)),"visit"));
        assertFalse(f.store.mappings().containsKey("artist:kantoku"));assertEquals(Set.of(first),f.store.tagsFor(b.id,false));
    }
}
