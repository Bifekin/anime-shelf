package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Context;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import com.animeshelf.app.imagesearch.SimilarImageClusters;
import com.animeshelf.app.imagesearch.SimilarImagesActivity;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h720dp-mdpi")
public class SimilarConflictWorkbenchTest {
    Context context;
    AppDatabase db;
    SQLiteDatabase sql;
    FileJobs jobs;
    int serial;

    @Before public void setup() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.IMAGE_SEARCH);
        new ActivitySmokeTest().setup();
        context=RuntimeEnvironment.getApplication();
        db=AppDatabase.get(context);
        sql=db.getWritableDatabase();
        jobs=FileJobs.get(context);
        sql.execSQL("INSERT INTO similar_image_state(id,active_run,compared) VALUES(1,'demo',100)");
    }

    private long add(String folder,String name,int version,long leader) throws Exception {
        File dir=new File(context.getFilesDir(),folder);
        assertTrue(dir.isDirectory()||dir.mkdirs());
        File file=new File(dir,name);
        byte[] bytes={8,4,2,(byte)version};
        Files.write(file.toPath(),bytes);
        assertTrue(file.setLastModified(1700000000000L+1000L*++serial));
        Models.MediaItem m=new Models.MediaItem();
        m.name=name;
        m.uri=Uri.fromFile(file).toString();
        m.path=file.getAbsolutePath();
        m.relativePath=folder+"/";
        m.dateModified=file.lastModified();
        m.size=bytes.length;
        m.width=2480;m.height=3508;
        m.mime="image/jpeg";
        long id=db.upsertMedia(m);
        sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,digest,summary,sscd)"
                +" SELECT id,?,uri,size,date_modified,width,height,?,X'00',zeroblob(?) FROM media WHERE id=?",
                new Object[]{ImageSearchIndex.VERSION,StorageAccess.hash(bytes),ImageSearchIndex.SSCD_DIMS,id});
        sql.execSQL("INSERT INTO similar_image_members VALUES('demo',?,?)",new Object[]{id,leader==0?id:leader});
        return id;
    }

    private long taskCount(){
        return DatabaseUtils.longForQuery(jobs.getReadableDatabase(),"SELECT COUNT(*) FROM tasks",null);
    }
    private static View find(AlertDialog dialog,String text){
        return ActivitySmokeTest.text(dialog.getWindow().getDecorView(),text);
    }
    private static void press(View view){
        assertNotNull(view);
        assertTrue(view.isEnabled());
        assertTrue(view.performClick());
    }
    private static void idle(SimilarImagesActivity a)throws Exception{
        for(int i=0;i<3;i++){
            BatchRunner.lane.submit(()->{}).get(20,TimeUnit.SECONDS);
            TaskUi.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
            ExecutorService reader=ReflectionHelpers.getField(a,"reader");
            reader.submit(()->{}).get(10,TimeUnit.SECONDS);
            PagedGrid pager=ReflectionHelpers.getField(a,"pager");
            pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }
    private static AlertDialog submitAll(SimilarImagesActivity activity)throws Exception{
        idle(activity);
        var menu=activity.showMenu();
        assertTrue(menu.getMenu().performIdentifierAction(40,0));
        menu.dismiss();
        idle(activity);
        PagedGrid pager=ReflectionHelpers.getField(activity,"pager");
        pager.selectAll();
        Button button=ReflectionHelpers.getField(activity,"stackSelected");
        press(button);
        idle(activity);
        return ShadowAlertDialog.getLatestAlertDialog();
    }

    private QuickStack start(Long leader,List<Long> ids)throws Exception{
        return new QuickStack(new BatchStore(context),SimilarImageClusters.gridQuery(),"demo",leader,ids,v->{});
    }

    private static QuickStack.Answer yes(boolean remember){return new QuickStack.Answer(true,remember);}
    private static QuickStack.Answer no(boolean remember){return new QuickStack.Answer(false,remember);}

    @Test public void mergeLocalCopiesWithDifferentNamesOnlyAfterConfirmation()throws Exception{
        long a=add("Local","first.jpg",1,0),b=add("Local","second.jpg",1,a);
        db.addTagToMedia(a,"甲","MANUAL",1);
        db.addTagToMedia(b,"乙","MANUAL",1);
        db.setRating(b,5);
        db.setFavorite(b,true);
        long album=db.createAlbum("示例",null,false,null);
        db.addToAlbum(album,List.of(b));
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var activity=host.get();
            var dialog=submitAll(activity);
            assertNotNull(find(dialog,"发现完全相同的图片"));
            assertNotNull(find(dialog,"仅堆叠"));
            assertNull(find(dialog,"本批后续完全同图使用相同选择"));
            assertNull(ActivitySmokeTest.text(activity.findViewById(android.R.id.content),"合并同图"));
            assertEquals(0,taskCount());
            dialog.cancel();idle(activity);
            assertEquals(0,taskCount());
            assertEquals(1,db.getTagsForMedia(a).size());
            press(ReflectionHelpers.getField(activity,"stackSelected"));
            idle(activity);
            var confirm=ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE);
            press(confirm);
            confirm.performClick();
            idle(activity);
            assertEquals(1,taskCount());
            assertEquals(2,db.getTagsForMedia(a).size());
            assertEquals(5,db.getMedia(a).rating);
            assertTrue(db.getMedia(a).favorite);
            assertEquals(1,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM album_items WHERE album_id="+album+" AND media_id="+a,null));
            assertEquals("PENDING",new SidecarManager(context,db).job(a).status);
            assertEquals(0,db.mediaState(a));
            assertEquals(1,db.mediaState(b));
            assertEquals(0,db.getMedia(a).stackId);
        }
    }

    @Test public void mixedGroupOnlyMergesExactBucketsAndUsesOldestInEach()throws Exception{
        long a=add("Mix","a.jpg",1,0),aa=add("Mix","copyA.jpg",1,a);
        long b=add("Mix","b.jpg",2,a),bb=add("Mix","copyB.jpg",2,a);
        long c=add("Mix","diff.png",3,a);
        sql.execSQL("UPDATE image_search_features SET digest=NULL WHERE media_id="+bb);
        db.addTagToMedia(bb,"B","MANUAL",1);
        var q=start(a,null);
        var p=q.advance(null);
        assertNotNull(q.summary(),p);
        assertEquals(QuickStack.Kind.COPIES,p.kind());
        assertEquals(2,p.sets());assertEquals(2,p.count());
        assertFalse(p.remember());
        assertNull(q.advance(yes(true)));
        assertNull(q.error,q.error);q.finish(0);
        assertEquals(1,q.stacked);assertEquals(2,q.trashed);
        assertEquals(1,db.mediaState(aa));assertEquals(1,db.mediaState(bb));
        assertEquals(0,db.mediaState(a));assertEquals(0,db.mediaState(b));
        assertTrue(db.getTagsForMedia(a).isEmpty());
        assertEquals(1,db.getTagsForMedia(b).size());
        assertTrue(db.getMedia(a).stackId>0);
        assertEquals(db.getMedia(a).stackId,db.getMedia(c).stackId);
        assertEquals(db.getMedia(b).stackId,db.getMedia(c).stackId);
        assertEquals(2,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM merge_receipt",null));
    }

    @Test public void noConsentNeverRecyclesAndIsScopedToThisInvocation()throws Exception{
        long a=add("Local","orig.jpg",1,0);
        long b=add("Local","copy.jpg",1,a);
        long c=add("Local","new.jpg",1,0);
        long d=add("Local","copy2.jpg",1,c);
        var quick=start(null,List.of(a,b,c,d));
        assertTrue(quick.advance(null).remember());
        assertNull(quick.advance(no(true)));
        assertEquals(2,quick.stacked);quick.finish(0);
        assertEquals(0,taskCount());
        assertNotEquals(db.getMedia(a).stackId,db.getMedia(c).stackId);
        var next=start(c,null);
        assertEquals(QuickStack.Kind.COPIES,next.advance(null).kind());
        next.stop=true;next.finish(0);
        assertEquals(0,db.mediaState(d));
    }

    @Test public void changedBytesAndRevokedMembershipCannotRecycle()throws Exception{
        long a=add("Local","first.jpg",1,0),b=add("Local","copy.jpg",1,a);
        db.addTagToMedia(b,"不应写入","MANUAL",1);
        var q=start(a,null);assertNotNull(q.advance(null));
        File file=new File(db.getMedia(b).path);
        long time=file.lastModified();
        Files.write(file.toPath(),new byte[]{8,4,2,9});
        assertTrue(file.setLastModified(time));
        assertNull(q.advance(yes(false)));q.finish(0);
        assertEquals(1,q.skipped);assertEquals(0,taskCount());
        assertTrue(db.getTagsForMedia(a).isEmpty());
        assertEquals(0,db.mediaState(b));
        Files.write(file.toPath(),new byte[]{8,4,2,1});
        q=start(a,null);assertNotNull(q.advance(null));
        sql.execSQL("DELETE FROM similar_image_members WHERE media_id="+b);
        assertNull(q.advance(yes(false)));q.finish(0);
        assertEquals(1,q.skipped);assertEquals(0,taskCount());
    }

    @Test public void skippingMoveAfterChoosingMergeLeavesWholeGroupUntouched()throws Exception{
        long a=add("A","a.jpg",1,0),b=add("B","b.jpg",1,a);
        add("B","diff.jpg",2,a);
        var q=start(a,null);
        assertEquals(QuickStack.Kind.COPIES,q.advance(null).kind());
        assertEquals(QuickStack.Kind.MOVE,q.advance(yes(false)).kind());
        assertNull(q.advance(no(false)));q.finish(0);
        assertEquals(0,taskCount());assertEquals(0,db.mediaState(b));
        assertEquals(0,db.getMedia(a).stackId);
    }

    @Test public void normalMenuRemovesOnlySelectedMembersOfOneStack()throws Exception{
        long a=add("A","one.jpg",1,0),b=add("A","two.jpg",2,a),c=add("A","three.jpg",3,a);
        long d=add("A","four.jpg",4,a),e=add("A","five.jpg",5,a),f=add("A","six.jpg",6,a);
        long other=add("A","other.jpg",7,a),loose=add("A","loose.jpg",8,a);
        var repo=new StackRepository(db);
        long stack=repo.groupSimilar(List.of(a,b,c,d,e),a);
        long separate=repo.groupSimilar(List.of(f,other),a);
        repo.covers(Map.of(stack,b),null);
        var q=SimilarImageClusters.gridQuery();q.similarState=2;
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var owner=host.get();idle(owner);
            Button anchor=ReflectionHelpers.getField(owner,"crossFilter");
            for(var ids:List.of(List.of(a,loose),List.of(a,f),List.of(loose))){
                var m=SelectionActions.show(owner,anchor,ids,q,()->{});
                assertNull(m.getMenu().findItem(50));
                assertNull(m.getMenu().findItem(43));
                m.dismiss();
            }
            var m=SelectionActions.show(owner,anchor,List.of(b),q,()->{});
            assertEquals("取消堆叠",m.getMenu().findItem(50).getTitle());
            assertTrue(m.getMenu().performIdentifierAction(50,0));
            m.dismiss();idle(owner);
            assertEquals(0,db.getMedia(b).stackId);
            var remaining=repo.groups(List.of(stack),null).get(0);
            assertEquals(4,remaining.images().size());
            assertEquals(a,remaining.cover());
            m=SelectionActions.show(owner,anchor,List.of(c,d),q,()->{});
            assertNull(m.getMenu().findItem(40));
            assertTrue(m.getMenu().performIdentifierAction(50,0));
            m.dismiss();idle(owner);
            assertEquals(0,db.getMedia(c).stackId);
            assertEquals(0,db.getMedia(d).stackId);
            assertEquals(stack,db.getMedia(a).stackId);
            assertEquals(stack,db.getMedia(e).stackId);
            for(int answer:new int[]{-2,-1}){
                m=SelectionActions.show(owner,anchor,List.of(e),q,()->{});
                assertTrue(m.getMenu().performIdentifierAction(50,0));
                m.dismiss();idle(owner);
                assertEquals(stack,db.getMedia(e).stackId);
                press(ShadowAlertDialog.getLatestAlertDialog().getButton(answer));idle(owner);
                assertEquals(answer==-2?stack:0,db.getMedia(e).stackId);
            }
            assertFalse(repo.exists(stack));
            assertEquals(0,db.getMedia(a).stackId);
            assertEquals(separate,db.getMedia(other).stackId);
            assertEquals(separate,db.getMedia(f).stackId);
            assertEquals(0,taskCount());
            assertTrue(new File(db.getMedia(b).path).isFile());
        }
    }

    @Test public void staleOrCrossGroupSelectionNeverRemovesMembers()throws Exception{
        long a=add("A","one.jpg",1,0),b=add("A","two.jpg",2,a);
        long x=add("A","three.jpg",3,0),y=add("A","four.jpg",4,x);
        var repo=new StackRepository(db);
        long stack=repo.group(List.of(a,b,x,y),null);
        var q=SimilarImageClusters.gridQuery();
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var owner=host.get();idle(owner);
            Button anchor=ReflectionHelpers.getField(owner,"crossFilter");
            var m=SelectionActions.show(owner,anchor,List.of(a,x),q,()->{});
            assertNull(m.getMenu().findItem(50));m.dismiss();
        }
        var target=new StackRepository.SimilarTarget(stack,a,"demo",4,FileJobs.epoch(context),
                com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision());
        assertThrows(java.io.IOException.class,()->repo.removeSimilar(List.of(a,x),q,target));
        sql.execSQL("UPDATE similar_image_state SET active_run='changed'");
        assertThrows(java.io.IOException.class,()->repo.removeSimilar(List.of(b),q,target));
        assertEquals(4,StackRepository.memberCount(sql,stack));
    }

    @Test public void fastPathStopsBeforeACopyAndContinuesAfterExplicitAnswer()throws Exception{
        long a=add("A","a.jpg",1,0);
        add("A","b.jpg",2,a);
        long b=add("B","a.jpg",3,0);
        add("B","b.jpg",3,b);
        long c=add("C","a.jpg",4,0);
        add("C","b.jpg",5,c);
        var quick=start(null,null);
        assertEquals(QuickStack.Kind.COPIES,quick.advance(null).kind());
        assertTrue(db.getMedia(a).stackId>0);
        assertEquals(0,db.getMedia(b).stackId);
        assertEquals(0,db.getMedia(c).stackId);
        assertNull(quick.advance(no(true)));
        quick.finish(0);
        assertEquals(3,quick.stacked);
        assertEquals(0,taskCount());
    }

    @Test public void stoppingAtAPageBoundaryLeavesTheNextGroupAlone()throws Exception{
        long last=0;
        for(int i=0;i<65;i++){
            last=add("Local"+i,"one.jpg",1,0);
            add("Local"+i,"two.jpg",2,last);
        }
        QuickStack[] q=new QuickStack[1];
        q[0]=new QuickStack(new BatchStore(context),SimilarImageClusters.gridQuery(),"demo",null,null,
                progress->{if(progress.contains("64 / 65"))q[0].stop=true;});
        assertNull(q[0].advance(null));
        q[0].finish(0);
        assertEquals(64,q[0].stacked);
        assertEquals(0,db.getMedia(last).stackId);
    }

    @Test public void sameFolderLargeSelectionKeepsQuickPath()throws Exception{
        List<Long> all=new ArrayList<>();
        for(int i=0;i<65;i++){
            long a=add("Local"+i,"1.jpg",1,0);
            all.add(a);all.add(add("Local"+i,"2.jpg",2,a));
        }
        var q=start(null,all);
        assertNull(q.advance(null));q.finish(0);
        assertEquals(q.summary(),65,q.stacked);assertEquals(0,q.skipped);
        assertEquals(0,taskCount());
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM review_scope",null));
    }

    @Test public void onlySelectedHitsMayStackAndCanUndo()throws Exception{
        long a=add("A","one.jpg",1,0),b=add("A","two.jpg",2,a);
        long c=add("B","one.jpg",1,a);
        var q=start(null,List.of(a,b));
        assertNull(q.advance(null));q.finish(0);
        assertEquals(0,taskCount());assertEquals(0,db.getMedia(c).stackId);
        assertTrue(db.getMedia(a).stackId>0);
        new SimilarReview(context).undoStack(q.undo.stack(),q.undo.members(),0);
        assertEquals(0,db.getMedia(a).stackId);
        LibraryQuery query=SimilarImageClusters.gridQuery();query.filename="two";
        q=new QuickStack(new BatchStore(context),query,"demo",a,null,v->{});
        assertNull(q.advance(null));q.finish(0);
        assertEquals(1,q.skipped);assertEquals(0,db.getMedia(b).stackId);
    }

    @Test public void filterAllRequiresConfirmationAndCheckedChoiceAppliesToNextGroup()throws Exception{
        long a=add("Local","a1.jpg",1,0),b=add("Local","a2.jpg",1,a);
        long c=add("Remote","b1.jpg",1,0),d=add("Remote","b2.jpg",1,c);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var activity=host.get();
            idle(activity);
            Button bulk=ReflectionHelpers.getField(activity,"batch");
            press(bulk);
            var filter=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(find(filter,"堆叠当前筛选结果"));
            assertEquals(0,taskCount());
            press(filter.getButton(-1));idle(activity);
            var prompt=ShadowAlertDialog.getLatestAlertDialog();
            var box=(android.widget.CheckBox)find(prompt,"本批后续完全同图使用相同选择");
            assertFalse(box.isChecked());
            assertTrue(box.isEnabled());
            box.performClick();
            assertTrue(box.isChecked());
            press(prompt.getButton(-1));idle(activity);
            assertEquals(2,taskCount());
            assertEquals(1,db.mediaState(b));assertEquals(1,db.mediaState(d));
            assertEquals(0,db.mediaState(a));assertEquals(0,db.mediaState(c));
        }
    }

    @Test public void oneGroupOverOldLimitCanStackWithoutAnyFileJob()throws Exception{
        long a=add("Large","original.jpg",0,0);
        for(int i=1;i<=129;i++)add("Large",i+".jpg",i,a);
        var q=start(a,null);
        assertNull(q.advance(null));q.finish(0);
        assertEquals(q.summary(),1,q.stacked);
        assertEquals(130,DatabaseUtils.longForQuery(sql,"SELECT count(*) FROM media_stack_items",null));
        assertEquals(0,taskCount());
    }

    @Test public void multipleGroupsDoNotRememberWithoutCheck()throws Exception{
        long a=add("A","a.jpg",1,0);add("A","b.jpg",1,a);
        long b=add("B","a.jpg",2,0);add("B","b.jpg",2,b);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var activity=host.get();var first=submitAll(activity);
            assertNotNull(find(first,"本批后续完全同图使用相同选择"));
            press(first.getButton(-2));idle(activity);
            var second=ShadowAlertDialog.getLatestAlertDialog();
            assertNotSame(first,second);
            assertNotNull(find(second,"发现完全相同的图片"));
            press(second.getButton(-2));idle(activity);
            assertEquals(0,taskCount());
            assertTrue(db.getMedia(a).stackId>0&&db.getMedia(b).stackId>0);
        }
    }

    @Test public void largeQueueIsClassifiedAcrossSqlBatchesWithoutMovingAnything()throws Exception{
        final int total=1050;
        sql.beginTransaction();
        try{
            sql.execSQL("WITH RECURSIVE ids(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM ids WHERE n<2100)"
                    +" INSERT INTO media(id,uri,name,relative_path,folder_key,date_modified)"
                    +" SELECT n,'content://review/'||n,'same-'||((n+1)/2)||'.jpg',"
                    +" CASE WHEN n%2=0 THEN 'A/' ELSE 'B/' END,CASE WHEN n%2=0 THEN 'A' ELSE 'B' END,n FROM ids");
            sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,summary,sscd,digest)"
                    +" SELECT id,?,uri,size,date_modified,width,height,X'00',zeroblob(?),printf('%064d',(id+1)/2) FROM media",
                    new Object[]{ImageSearchIndex.VERSION,ImageSearchIndex.SSCD_DIMS});
            sql.execSQL("INSERT INTO similar_image_members SELECT 'demo',id,id-(id+1)%2 FROM media");
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        LibraryQuery query=SimilarImageClusters.gridQuery();
        query.onlyCrossDirectory=true;
        query.onlyPendingSimilar=true;
        SimilarReview store=new SimilarReview(context);
        List<Long> all=query.ids(db);
        assertEquals(total*2,all.size());
        var groups=store.forSelection(all,query);
        assertEquals(total,groups.size());
        for(var group:groups){
            assertTrue(group.identical());
            assertTrue(group.sameName());
            assertTrue(group.crossDirectory());
        }
        assertEquals(2*total,store.candidates(groups,Map.of()).size());
        Map<Long,Integer> counts=new java.util.HashMap<>();
        for(var group:groups)counts.put(group.leader(),2);
        long started=System.nanoTime();
        var plan=StackConflictWorkbenchDialog.Queue.forMerge(store,counts,all,query,FileJobs.epoch(context),null);
        System.out.println("MERGE104 plan groups="+plan.remaining()+" elapsed_ms="+((System.nanoTime()-started)/1_000_000));
        assertEquals(total,plan.remaining());
        assertEquals(0,taskCount());
    }

    @Test public void currentFolderSnapshotIsUsedAndStaleFolderTimesAreDiscarded()throws Exception{
        long a=add("Active","first.jpg",1,0);
        long b=add("Old","second.jpg",1,a);
        long newest=add("Active","later.jpg",2,0);
        SimilarReview review=new SimilarReview(context);
        var groups=review.forLeaders(List.of(a),SimilarImageClusters.gridQuery());
        db.getFolderTreeDefinitions();
        var candidates=review.candidates(groups,review.folderTimes());
        assertEquals(db.getMedia(newest).dateModified,candidates.get(a).folderModified());
        assertEquals(db.getMedia(b).dateModified,candidates.get(b).folderModified());
        db.setRating(newest,5);
        assertTrue(review.folderTimes().isEmpty());
    }

    @Test public void crossFilterUsesWholeGroupAndOnlyLightsUpRealStackMembers()throws Exception{
        long a=add("A","first.jpg",1,0);
        long b=add("A","second.jpg",2,a);
        long c=add("B","same.jpg",3,0);
        long d=add("C","same.jpg",3,c);
        long e=add("C","third.jpg",3,c);
        LibraryQuery query=SimilarImageClusters.gridQuery();
        query.onlyCrossDirectory=true;
        query=LibraryQuery.parse(query.json());
        assertTrue(query.onlyCrossDirectory);
        assertEquals(3,query.count(db));
        assertEquals(Map.of(Long.toString(c),3),MediaSections.counts(db,query));
        assertEquals(List.of(c,d,e),MediaSections.groupIds(db,query,Long.toString(c)));
        SimilarReview store=new SimilarReview(context);
        assertFalse(store.forSelection(List.of(c,d),query).get(0).identical());
        var group=store.forLeaders(List.of(c),query).get(0);
        assertTrue(group.identical());
        assertTrue(group.crossDirectory());
        assertTrue(group.sameName());
        long stack=new StackRepository(db).group(List.of(d,e),null);
        new StackRepository(db).covers(Map.of(stack,e),null);
        var rows=query.page(db,0,10);
        assertEquals(3,rows.size());
        for(var image:rows){
            assertEquals(7,image.similarFlags);
            assertEquals(image.id==e,image.stackPrimary);
            assertEquals(image.id==c?0:stack,image.stackId);
        }
        query.filename="third";
        assertEquals(List.of(e),query.ids(db));
        query.filename="";
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{e});
        assertFalse(store.forLeaders(List.of(c),query).get(0).identical());
        assertEquals(0,query.page(db,0,2).get(0).similarFlags & Models.MediaItem.IDENTICAL);
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{c});
        assertEquals(0,query.count(db));
        query.onlyCrossDirectory=false;
        assertEquals(List.of(a,b),query.ids(db));
    }
}
