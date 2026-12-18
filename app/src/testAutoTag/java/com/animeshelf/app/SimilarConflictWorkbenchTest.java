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

        new ActivitySmokeTest().setup();
        context=RuntimeEnvironment.getApplication();
        db=AppDatabase.get(context);
        sql=db.getWritableDatabase();
        jobs=FileJobs.get(context);
        sql.execSQL("INSERT INTO similar_image_state(id,active_run,compared) VALUES(1,'demo',100)");
    }

    private long add(String folder,String name,int version,long leader) throws Exception {
        return add(folder,name,version,leader,false);
    }

    private long add(String folder,String name,int version,long leader,boolean useDiskLocation) throws Exception {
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
        if(useDiskLocation)m=new FileOperations(context).location(m,new StorageAccess.Ref(null,dir),
                new StorageAccess.Ref(null,file),name);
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
        if(view instanceof android.widget.CheckBox box){
            // CompoundButton toggles before dispatching an optional OnClickListener.
            boolean before=box.isChecked();
            box.performClick();
            assertNotEquals(before,box.isChecked());
        }else assertTrue(view.performClick());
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
        var first=selectBatch(activity);
        var check=(android.widget.CheckBox)find(first,"合并完全同图");
        if(check==null)return first; // One selected group keeps the direct copy prompt.
        assertFalse(check.isChecked());
        press(check);
        press(first.getButton(-1));
        idle(activity);
        return ShadowAlertDialog.getLatestAlertDialog();
    }
    private static AlertDialog selectBatch(SimilarImagesActivity activity)throws Exception{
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

    private void indexCopy(long id)throws Exception{
        var media=db.getMedia(id);
        byte[] dino=new byte[6*ImageSearchIndex.DINO_DIMS];
        dino[0]=100;
        String digest=StorageAccess.hash(Files.readAllBytes(new File(media.path).toPath()));
        assertTrue(new ImageSearchIndex(db).save(media,new ImageSearchIndex.Features(digest,
                new byte[com.animeshelf.app.imagesearch.SimilarImageMatcher.HEADER],new byte[0],dino,
                new byte[ImageSearchIndex.SSCD_DIMS])));
    }

    @Test public void crossFolderMergePurgeThenCopyAgainFindsOnlyNewPair()throws Exception{
        long keeper=add("Original","image.jpg",1,0),copy=add("Copies","image.jpg",1,keeper);
        indexCopy(keeper);
        indexCopy(copy);
        var clusters=new SimilarImageClusters(context);
        clusters.refresh(()->false,p->{});
        String run=android.database.DatabaseUtils.stringForQuery(sql,
                "SELECT active_run FROM similar_image_state WHERE id=1",null);
        var q=new QuickStack(new BatchStore(context),SimilarImageClusters.gridQuery(),run,keeper,null,p->{});
        assertEquals(QuickStack.Kind.COPIES,q.advance(null).kind());
        assertNull(q.advance(yes(false)));
        q.finish(0);
        assertEquals(1,q.trashed);
        assertEquals(0,db.mediaState(keeper));
        assertEquals(1,db.mediaState(copy));
        jobs.run(jobs.create("PURGE",List.of(copy),null),x->{});
        assertNull(db.getMedia(copy));
        com.animeshelf.app.imagesearch.ImageSearchVectorCache.resetInMemoryForTest();
        long replacement=add("Copies","image.jpg",1,keeper);
        indexCopy(replacement);
        assertNotEquals(copy,replacement);
        clusters.refresh(()->false,p->{});
        assertEquals(2,clusters.status().compared());
        assertEquals(List.of(keeper,replacement),SimilarImageClusters.groupQuery(keeper).ids(db).stream().sorted().toList());
        assertEquals(1,SimilarReview.pendingGroupCount(db));
        assertEquals(0,db.mediaState(replacement));
    }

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
            assertNull(find(dialog,"本批后续同图沿用本次选择"));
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
        var target=new StackRepository.MemberTarget(stack,a,"demo",4,FileJobs.epoch(context),
                com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision());
        assertThrows(java.io.IOException.class,()->repo.removeMembers(List.of(a,x),q,target));
        sql.execSQL("UPDATE similar_image_state SET active_run='changed'");
        assertThrows(java.io.IOException.class,()->repo.removeMembers(List.of(b),q,target));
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
                progress->{if(progress.completed()==64&&progress.total()==65)q[0].stop=true;});
        assertNull(q[0].advance(null));
        q[0].finish(0);
        assertEquals(64,q[0].stacked);
        assertEquals(0,db.getMedia(last).stackId);
    }

    @Test public void freshPanelsKeepCoverTieBreakAndSeparateStackMembership()throws Exception{
        long a=add("First","first.jpg",1,0),b=add("First","tie.png",2,a);
        long c=add("Second","old.jpg",3,0),d=add("Second","recent.jpg",4,c);
        sql.execSQL("UPDATE media SET mime='image/png',date_modified=(SELECT date_modified FROM media WHERE id=?) WHERE id=?",new Object[]{a,b});
        sql.execSQL("UPDATE image_search_features SET modified=(SELECT date_modified FROM media WHERE id=?) WHERE media_id=?",new Object[]{a,b});
        var quick=start(null,null);
        assertNull(quick.advance(null));quick.finish(0);
        assertEquals(2,quick.stacked);
        long first=db.getMedia(a).stackId,second=db.getMedia(c).stackId;
        assertNotEquals(first,second);
        assertEquals(first,db.getMedia(b).stackId);
        assertEquals(second,db.getMedia(d).stackId);
        var repo=new StackRepository(db);
        assertEquals(b,repo.groups(List.of(first),null).get(0).cover());
        assertEquals(c,repo.groups(List.of(second),null).get(0).cover());
        assertEquals(0,taskCount());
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

    @Test public void ignoredFilterRestoresFromHeaderAndSelectionBar()throws Exception{
        long a=add("One","a.jpg",1,0);add("One","b.jpg",2,a);
        long b=add("Two","a.jpg",3,0);add("Two","b.jpg",4,b);
        var store=new SimilarReview(context);
        var q=SimilarImageClusters.gridQuery();
        assertEquals(2,store.ignoreSelection(List.of(a,b),null,q,"demo",FileJobs.epoch(context)).size());
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var owner=host.get();idle(owner);
            var menu=owner.showMenu();
            assertTrue(menu.getMenu().performIdentifierAction(40,0));menu.dismiss();idle(owner);
            Button filter=ReflectionHelpers.getField(owner,"crossFilter");
            press(filter);
            var sheet=ShadowAlertDialog.getLatestAlertDialog();
            press(find(sheet,"已忽略"));press(sheet.getButton(-1));idle(owner);
            com.animeshelf.app.grid.MediaRecyclerView grid=ReflectionHelpers.getField(owner,"grid");
            GalleryInteractionTest.layout(grid,360,540);
            var header=grid.getChildAt(0);
            press(ActivitySmokeTest.text(header,"取消忽略"));idle(owner);
            assertEquals(1,store.ignoredCount());
            GalleryInteractionTest.layout(grid,360,540);
            assertTrue(grid.getChildAt(0).performLongClick());idle(owner);
            Button button=ReflectionHelpers.getField(owner,"ignoreSelected");
            assertEquals("取消忽略",button.getText().toString());
            press(button);idle(owner);
            assertEquals(0,store.ignoredCount());
            PagedGrid pager=ReflectionHelpers.getField(owner,"pager");
            assertEquals(0,pager.total);
            assertTrue(filter.performLongClick());idle(owner);
            assertEquals(4,pager.total);
            assertEquals("忽略",button.getText().toString());
        }
    }

    @Test public void reviewSkipsRecognitionHeartbeatsAndRechecksWhenIndexingFinishes()throws Exception{
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup()){
            var a=host.get();idle(a);
            android.content.BroadcastReceiver receiver=ReflectionHelpers.getField(a,"changes");
            var event=new android.content.Intent(a.getPackageName()+ModelTasks.CHANGED);
            receiver.onReceive(a,event.putExtra(ModelTasks.EXTRA_SOURCE,ModelTasks.ASSIST));
            assertFalse((boolean)ReflectionHelpers.getField(a,"indexReloadScheduled"));
            var type=com.animeshelf.app.imagesearch.ImageSearchService.class;
            String token=ReflectionHelpers.getStaticField(type,"liveToken");
            Object previous=ReflectionHelpers.getStaticField(type,"liveProgress");
            try{
                ReflectionHelpers.setStaticField(type,"liveToken","scan");
                var status=new com.animeshelf.app.imagesearch.ImageSearchService.Progress(
                        "scan",new LibraryQuery().json(),new ImageSearchIndex.Coverage(20,11),11,0);
                ReflectionHelpers.setStaticField(type,"liveProgress",status);
                receiver.onReceive(a,event.putExtra(ModelTasks.EXTRA_SOURCE,ModelTasks.IMAGE_SEARCH));
                SimilarImageClusters.Status saved=ReflectionHelpers.getField(a,"saved");
                assertEquals(11,saved.coverage().ready());
                assertFalse((boolean)ReflectionHelpers.getField(a,"indexReloadScheduled"));
                ReflectionHelpers.setStaticField(type,"liveProgress",null);
                receiver.onReceive(a,event);
                assertTrue((boolean)ReflectionHelpers.getField(a,"indexReloadScheduled"));
            }finally{
                ReflectionHelpers.setStaticField(type,"liveProgress",previous);
                ReflectionHelpers.setStaticField(type,"liveToken",token);
            }
        }
    }

    @Test public void recoveryMenuHidesRetiredRulesAndOnlyResumesCurrentProofs()throws Exception{
        long keep=add("resume","a.jpg",1,0);
        long copy=add("resume","b.jpg",1,keep);
        var runner=ConfirmedBatchFixture.create(new BatchStore(context),"demo",null,true);
        sql.execSQL("UPDATE review_batch SET rule='{}' WHERE id=?",new Object[]{runner.batch});
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup()){
            var a=host.get();idle(a);
            BatchWorkbench work=ReflectionHelpers.getField(a,"batches");
            assertFalse(work.canRecover());
            sql.execSQL("UPDATE review_batch SET rule=? WHERE id=?",new Object[]{BatchStore.QUICK_RULE,runner.batch});
            work.checkRecovery();idle(a);assertTrue(work.canRecover());
            work.recover();
            var list=ShadowAlertDialog.getLatestAlertDialog();
            Shadows.shadowOf(list).clickOnItem(0);
            var confirm=ShadowAlertDialog.getLatestAlertDialog();
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            idle(a);
            assertFalse(work.busy());
            assertFalse(work.canRecover());
            assertEquals(0,db.mediaState(keep));assertEquals(1,db.mediaState(copy));
            assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM review_batch",null));
            assertEquals(1,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM merge_receipt",null));
        }
    }

    @Test public void stopDuringExactMergeLeavesNextUnitUntouchedAndCanFinishOnce()throws Exception{
        long a=add("Pairs","a.jpg",1,0),aa=add("Pairs","aCopy.jpg",1,a);
        long b=add("Pairs","b.jpg",2,a),bb=add("Pairs","bCopy.jpg",2,a);
        long diff=add("Pairs","diff.jpg",3,a);
        var store=new BatchStore(context);
        var current=new QuickStack[1];
        current[0]=new QuickStack(store,SimilarImageClusters.gridQuery(),"demo",null,null,p->{
            if(p.detail().contains(" / "))current[0].stop=true;
        });
        var q=current[0];
        assertEquals(QuickStack.Kind.COPIES,q.advance(null).kind());
        assertNull(q.advance(yes(true)));q.finish(0);
        assertTrue(q.stop);assertNull(q.error);
        assertEquals(1,q.trashed);assertEquals(0,q.stacked);
        assertEquals(1,db.mediaState(aa)+db.mediaState(bb));
        assertEquals(0,db.mediaState(diff));
        assertEquals(1,taskCount());
        String id=DatabaseUtils.stringForQuery(sql,"SELECT id FROM review_batch WHERE state='PARTIAL'",null);
        new BatchRunner(store,id,t->{}).execute(store.get(id));
        assertEquals(2,taskCount());
        assertEquals(1,db.mediaState(aa));assertEquals(1,db.mediaState(bb));
        long stack=db.getMedia(a).stackId;
        assertTrue(stack>0);assertEquals(stack,db.getMedia(b).stackId);assertEquals(stack,db.getMedia(diff).stackId);
    }

    @Test public void progressCountsSettledGroupsNotPromptsOrStartedWork()throws Exception{
        long a=add("A","one.jpg",1,0);add("A","two.jpg",2,a);
        long b=add("B","one.jpg",3,0);add("B","two.jpg",3,b);
        long c=add("C","one.jpg",4,0);add("D","two.jpg",5,c);
        var history=new ArrayList<QuickStack.Progress>();
        var q=new QuickStack(new BatchStore(context),SimilarImageClusters.gridQuery(),"demo",null,null,history::add);
        assertEquals(QuickStack.Kind.COPIES,q.advance(null).kind());
        assertEquals(1,history.get(history.size()-1).completed());
        assertEquals(QuickStack.Kind.MOVE,q.advance(no(false)).kind());
        assertEquals(2,history.get(history.size()-1).completed());
        assertNull(q.advance(no(false)));q.finish(0);
        int count=0;
        for(var point:history){
            assertEquals(3,point.total());
            assertTrue(point.completed()>=count&&point.completed()<=3);
            count=point.completed();
        }
        var last=history.get(history.size()-1);
        assertEquals(3,count);assertEquals(2,last.stacked());assertEquals(1,last.skipped());
        assertEquals(0,taskCount());
    }

    @Test public void rotationRetainsBatchAndUnansweredChoiceWithoutRecycling()throws Exception{
        long a=add("One","a.jpg",1,0);add("One","b.jpg",1,a);
        long b=add("Two","a.jpg",2,0);add("Two","b.jpg",2,b);
        int keep=android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var old=host.get();
            var prompt=submitAll(old);
            BatchWorkbench job=ReflectionHelpers.getField(old,"batches");
            String label="本批后续同图沿用本次选择";
            var checked=(android.widget.CheckBox)find(prompt,label);
            checked.performClick();
            assertTrue(checked.isChecked());
            assertTrue(job.busy());
            assertNotEquals(0,old.getWindow().getAttributes().flags&keep);
            host.recreate();
            var current=host.get();idle(current);
            assertSame(job,ReflectionHelpers.getField(current,"batches"));
            assertFalse(prompt.isShowing());
            var next=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(((android.widget.CheckBox)find(next,label)).isChecked());
            assertNotEquals(0,current.getWindow().getAttributes().flags&keep);
            assertEquals(0,taskCount());
            press(next.getButton(-2));idle(current);
            assertFalse(job.busy());
            assertEquals(0,current.getWindow().getAttributes().flags&keep);
            assertEquals(0,taskCount());
            assertTrue(db.getMedia(a).stackId>0&&db.getMedia(b).stackId>0);
        }
    }

    @Test public void leavingAtPromptStopsWithoutAcceptingOrStartingNextGroup()throws Exception{
        long a=add("One","a.jpg",1,0);add("One","b.jpg",1,a);
        long b=add("Two","a.jpg",2,0);add("Two","b.jpg",3,b);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var owner=host.get();
            var prompt=submitAll(owner);
            var box=(android.widget.CheckBox)find(prompt,"本批后续同图沿用本次选择");
            box.performClick();
            assertTrue(box.isChecked());
            BatchWorkbench job=ReflectionHelpers.getField(owner,"batches");
            host.pause().stop();
            idle(owner);
            assertFalse(prompt.isShowing());
            assertFalse(job.busy());
            assertEquals(0,owner.getWindow().getAttributes().flags&android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            host.restart().start().resume().visible();idle(owner);
            assertEquals(0,db.getMedia(a).stackId);
            assertEquals(0,db.getMedia(b).stackId);
            assertEquals(0,taskCount());
            assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM review_batch",null));
        }
    }

    @Test public void foregroundPanelAppearsAfterDelayAndStopReleasesScreen()throws Exception{
        long a=add("A","a.jpg",1,0),b=add("A","b.jpg",2,a);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var owner=host.get();idle(owner);
            BatchWorkbench job=ReflectionHelpers.getField(owner,"batches");
            var release=new java.util.concurrent.CountDownLatch(1);
            BatchRunner.lane.execute(()->{
                try{release.await(10,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}
            });
            try{
                job.start(SimilarImageClusters.gridQuery(),"demo",null,List.of(a,b));
                var main=Shadows.shadowOf(Looper.getMainLooper());
                main.idleFor(310,TimeUnit.MILLISECONDS);
                var panel=ShadowAlertDialog.getLatestAlertDialog();
                assertNotNull(find(panel,"正在核对整理范围…"));
                assertNotNull(find(panel,"停止"));
                press(panel.getButton(-2));
                assertEquals(0,owner.getWindow().getAttributes().flags&android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                assertFalse(panel.getButton(-2).isEnabled());
            }finally{release.countDown();}
            idle(owner);
            assertFalse(job.busy());assertEquals(0,db.getMedia(a).stackId);assertEquals(0,taskCount());
        }
    }

    @Test public void filterAllRequiresConfirmationAndCheckedChoiceAppliesToNextGroup()throws Exception{
        long a=add("Local","a1.jpg",1,0),b=add("Local","a2.jpg",1,a);
        long c=add("Remote","b1.jpg",1,0),d=add("Remote","b2.jpg",1,c);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var activity=host.get();
            idle(activity);
            Button bulk=ReflectionHelpers.getField(activity,"batch");
            press(bulk);idle(activity);
            var filter=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(find(filter,"堆叠当前筛选结果"));
            assertEquals(0,taskCount());
            assertNotNull(find(filter,"2 组 · 4 张"));
            press(find(filter,"合并完全同图"));
            assertEquals("查重并堆叠",filter.getButton(-1).getText().toString());
            press(filter.getButton(-1));idle(activity);
            var prompt=ShadowAlertDialog.getLatestAlertDialog();
            var box=(android.widget.CheckBox)find(prompt,"本批后续同图沿用本次选择");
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

    @Test public void selectedBatchDefaultsToPreservingEvenIdenticalFiles()throws Exception{
        long a=add("One","a.jpg",1,0),b=add("One","b.jpg",1,a);
        long c=add("Two","c.jpg",2,0),d=add("Two","d.jpg",2,c);
        sql.execSQL("UPDATE image_search_features SET digest=NULL");
        db.addTagToMedia(b,"独立标注","MANUAL",1);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var activity=host.get();
            var mode=selectBatch(activity);
            assertNotNull(find(mode,"堆叠所选图片"));
            assertNotNull(find(mode,"2 组 · 4 张"));
            assertFalse(((android.widget.CheckBox)find(mode,"合并完全同图")).isChecked());
            assertEquals("快速堆叠",mode.getButton(-1).getText().toString());
            assertEquals(0,db.getMedia(a).stackId);
            press(mode.getButton(-1));idle(activity);
            assertTrue(db.getMedia(a).stackId>0&&db.getMedia(c).stackId>0);
            assertEquals(db.getMedia(a).stackId,db.getMedia(b).stackId);
            assertEquals(db.getMedia(c).stackId,db.getMedia(d).stackId);
            assertNotEquals(db.getMedia(a).stackId,db.getMedia(c).stackId);
            assertTrue(db.getTagsForMedia(a).isEmpty());
            assertEquals(1,db.getTagsForMedia(b).size());
            assertEquals(0,taskCount());
            assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM review_scope",null));
        }
    }

    @Test public void batchModeKeepsFrozenPicksAcrossRotationAndCancelsWithoutMutation()throws Exception{
        long a=add("One","a.jpg",1,0),b=add("One","b.jpg",1,a);
        long c=add("Two","c.jpg",2,0);
        add("Two","d.jpg",2,c);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var owner=host.get();idle(owner);
            BatchWorkbench job=ReflectionHelpers.getField(owner,"batches");
            job.start(SimilarImageClusters.gridQuery(),"demo",null,List.of(a,b,c));
            idle(owner);
            var mode=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(find(mode,"2 组 · 3 张"));
            assertNotNull(find(mode,"其中 1 组只命中一张，将跳过。"));
            press(find(mode,"合并完全同图"));
            host.recreate();
            var current=host.get();idle(current);
            var restored=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(((android.widget.CheckBox)find(restored,"合并完全同图")).isChecked());
            assertNotNull(find(restored,"2 组 · 3 张"));
            press(restored.getButton(-2));idle(current);
            assertFalse(job.busy());
            assertEquals(0,db.getMedia(a).stackId);
            assertEquals(0,db.getMedia(c).stackId);
            assertEquals(0,taskCount());
            assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM review_batch",null));
        }
    }

    @Test public void stackOnlyStillConfirmsMovesAndKeepsNameCollisions()throws Exception{
        // The test sandbox sits outside shared storage. Use the same directory keys as file moves.
        long a=add("Old","picture.jpg",1,0,true),b=add("New","picture.jpg",1,a,true);
        long c=add("Other","second.jpg",2,0,true),d=add("Third","second.jpg",2,c,true);
        var q=start(null,null);
        q.chooseBatchMode(false);
        var prompt=q.advance(null);
        assertEquals(QuickStack.Kind.MOVE,prompt.kind());
        assertTrue(prompt.remember());
        assertEquals(0,taskCount());
        assertNull(q.advance(yes(true)));
        q.finish(0);
        assertEquals(q.summary(),2,q.stacked);
        assertEquals(2,q.moved);assertEquals(0,q.trashed);
        for(var pair:List.of(List.of(a,b),List.of(c,d))){
            var original=db.getMedia(pair.get(0));
            var moved=db.getMedia(pair.get(1));
            assertEquals(new File(original.path).getParent(),new File(moved.path).getParent());
            assertNotEquals(original.name,moved.name);
            assertEquals(original.stackId,moved.stackId);
            assertArrayEquals(Files.readAllBytes(new File(original.path).toPath()),Files.readAllBytes(new File(moved.path).toPath()));
        }
    }

    @Test public void multipleGroupsDoNotRememberWithoutCheck()throws Exception{
        long a=add("A","a.jpg",1,0);add("A","b.jpg",1,a);
        long b=add("B","a.jpg",2,0);add("B","b.jpg",2,b);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var activity=host.get();var first=submitAll(activity);
            assertNotNull(find(first,"本批后续同图沿用本次选择"));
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
        var snapshot=review.folderTimes();
        var candidates=review.candidates(groups,snapshot);
        assertEquals(db.getMedia(newest).dateModified,candidates.get(a).folderModified());
        assertEquals(db.getMedia(b).dateModified,candidates.get(b).folderModified());
        assertFalse(snapshot.isEmpty());
        db.setRating(newest,5);
        assertEquals("Changing a rating does not change folder times",snapshot,review.folderTimes());
        long later=db.getMedia(newest).dateModified+60_000;
        sql.execSQL("UPDATE media SET date_modified=? WHERE id=?",new Object[]{later,newest});
        assertTrue(review.folderTimes().isEmpty());
        db.getFolderTreeDefinitions();
        var refreshed=review.candidates(groups,review.folderTimes());
        assertEquals(later,refreshed.get(a).folderModified());
        assertEquals(candidates.get(b).folderModified(),refreshed.get(b).folderModified());
        sql.execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{newest});
        assertTrue(review.folderTimes().isEmpty());
        db.getFolderTreeDefinitions();
        assertEquals(db.getMedia(a).dateModified,review.candidates(groups,review.folderTimes()).get(a).folderModified());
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
