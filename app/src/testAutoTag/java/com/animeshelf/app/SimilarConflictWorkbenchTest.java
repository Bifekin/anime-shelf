package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import androidx.recyclerview.widget.RecyclerView;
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

    private static Button mergeAll(SimilarImagesActivity activity)throws Exception {
        idle(activity);
        var menu=activity.showMenu();
        assertTrue(menu.getMenu().performIdentifierAction(40,0));
        menu.dismiss();
        idle(activity);
        PagedGrid pager=ReflectionHelpers.getField(activity,"pager");
        pager.selectAll();
        Button merge=(Button)ActivitySmokeTest.text(activity.findViewById(android.R.id.content),"合并同图");
        assertNotNull("Same-directory copies need an explicit merge action",merge);
        return merge;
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
            Button merge=mergeAll(activity);
            press(merge);
            merge.performClick();
            idle(activity);
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(find(dialog,"合并同图 · 1 / 1"));
            assertEquals(View.GONE,find(dialog,"汇聚并堆叠").getVisibility());
            Object review=ReflectionHelpers.getField(activity,"review");
            Object workbench=ReflectionHelpers.getField(review,"workbench");
            RecyclerView grid=ReflectionHelpers.getField(workbench,"grid");
            GalleryInteractionTest.layout(dialog.getWindow().getDecorView(),340,690);
            press(grid.getChildAt(0));
            press(find(dialog,"合并并回收副本"));
            press(ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE));
            idle(activity);
            assertEquals(0,taskCount());
            assertEquals(1,db.getTagsForMedia(a).size());
            press(find(dialog,"合并并回收副本"));
            Button confirm=ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE);
            press(confirm);
            confirm.performClick();
            idle(activity);
            assertEquals(1,taskCount());
            assertEquals(2,db.getTagsForMedia(a).size());
            assertEquals(5,db.getMedia(a).rating);
            assertTrue(db.getMedia(a).favorite);
            assertEquals(1,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM album_items WHERE album_id="+album+" AND media_id="+a,null));
            assertEquals("PENDING",new SidecarManager(context,db).job(a).status);
            String task=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService().getStringExtra("task");
            jobs.run(task,ignored->{});
            assertEquals("COMPLETE",jobs.summary(task).status);
            assertEquals(0,db.mediaState(a));
            assertEquals(1,db.mediaState(b));
        }
    }

    @Test public void mergeMixedBatchKeepsManualChoiceAndSkipsOtherVersions()throws Exception{
        long a=add("海边","a.jpg",1,0),b=add("海边","另存.jpg",1,a);
        long c=add("A","c.jpg",2,0),d=add("B","d.jpg",2,c);
        long e=add("A","same.jpg",3,0),f=add("B","same.jpg",4,e);
        db.addTagToMedia(c,"内容","MANUAL",1);
        db.addTagToMedia(b,"不优先","MANUAL",1);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var activity=host.get();
            press(mergeAll(activity));
            idle(activity);
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(find(dialog,"合并同图 · 1 / 2"));
            Object review=ReflectionHelpers.getField(activity,"review");
            Object workbench=ReflectionHelpers.getField(review,"workbench");
            RecyclerView grid=ReflectionHelpers.getField(workbench,"grid");
            GalleryInteractionTest.layout(dialog.getWindow().getDecorView(),340,690);
            press(grid.getChildAt(0));
            press(find(dialog,"下一组"));idle(activity);
            assertNotNull(find(dialog,"跨目录 · 2 张 · 留 1 张"));
            press(find(dialog,"合并 2 组同图"));
            var batch=ShadowAlertDialog.getLatestAlertDialog();
            var policy=(android.widget.RadioButton)find(batch,"标签与元数据更全");
            policy.performClick();
            assertTrue(policy.isChecked());
            assertEquals(0,taskCount());
            press(batch.getButton(AlertDialog.BUTTON_POSITIVE));idle(activity);
            assertEquals(1,taskCount());
            String task=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService().getStringExtra("task");
            assertEquals(2,jobs.items(task).size());
            jobs.run(task,ignored->{});
            assertEquals("COMPLETE",jobs.summary(task).status);
            for(long id:List.of(a,c,e,f)){
                assertEquals(0,db.mediaState(id));
                assertEquals(0,db.getMedia(id).stackId);
            }
            for(long id:List.of(b,d))assertEquals(1,db.mediaState(id));
            assertEquals(0,new SimilarReview(context).ignoredCount());
        }
    }

    @Test public void mergePreviewExcludesPartialIgnoredStaleAndReservedRows()throws Exception{
        long a=add("A","a.jpg",1,0),b=add("A","b.jpg",1,a);
        long c=add("A","c.jpg",2,0),d=add("B","d.jpg",2,c);
        long e=add("A","e.jpg",3,0),f=add("A","f.jpg",3,e);
        long g=add("A","g.jpg",4,0),h=add("A","h.jpg",4,g);
        long i=add("A","i.jpg",5,0),j=add("A","j.jpg",5,i);
        long k=add("A","k.jpg",6,0),l=add("A","l.jpg",6,k);
        var store=new SimilarReview(context);
        var scope=SimilarImageClusters.gridQuery();
        scope.onlyPendingSimilar=true;
        store.ignore(store.forLeaders(List.of(e),scope));
        var pending=new StackConflictWorkbenchDialog.Queue(store.forLeaders(List.of(c),scope),scope,FileJobs.epoch(context));
        pending.manual.put(c,d);
        pending.skipped.add(c);
        var counts=Map.of(a,1,c,2,e,2,g,2,i,2,k,2);
        var ids=List.of(a,c,d,e,f,g,h,i,j,k,l);
        sql.execSQL("UPDATE image_search_features SET digest=NULL WHERE media_id="+h);
        sql.execSQL("UPDATE media SET offline=1 WHERE id="+j);
        var plan=StackConflictWorkbenchDialog.Queue.forMerge(store,counts,ids,scope,FileJobs.epoch(context),pending);
        assertEquals(1,plan.remaining());
        assertEquals(k,plan.groups.get(0).leader());
        assertTrue(plan.exclusions(),plan.exclusions().contains("跳过 5 组"));
        assertEquals(Map.of(c,d),pending.manual);
        assertTrue(pending.skipped.contains(c));
        assertEquals(1,pending.remaining());
        pending.filter(LibraryQuery.SAME);
        assertEquals(0,pending.remaining());
        pending.filter(LibraryQuery.CROSS|LibraryQuery.EXACT);
        assertEquals(1,pending.remaining());
        pending.filter(LibraryQuery.NAMED);
        assertEquals(0,pending.remaining());
        pending.filter(0);
        assertEquals(Map.of(c,d),pending.manual);
        assertTrue(pending.skipped.contains(c));
        scope.filename="k.jpg";
        assertEquals(0,StackConflictWorkbenchDialog.Queue.forMerge(store,counts,ids,scope,FileJobs.epoch(context),pending).remaining());
        assertEquals(0,taskCount());
    }

    @Test public void mergeConfirmationRejectsLaterScopeAndMembershipChanges()throws Exception{
        long a=add("Local","first.jpg",1,0),b=add("Local","copy.jpg",1,a);
        db.addTagToMedia(b,"不应写入","MANUAL",1);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var activity=host.get();
            press(mergeAll(activity));idle(activity);
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            press(find(dialog,"合并并回收副本"));
            var confirmation=ShadowAlertDialog.getLatestAlertDialog();
            add("Local","late.jpg",1,a);
            press(confirmation.getButton(AlertDialog.BUTTON_POSITIVE));idle(activity);
            assertEquals(0,taskCount());
            assertTrue(db.getTagsForMedia(a).isEmpty());
            assertEquals(0,db.mediaState(a));
            assertEquals(0,db.mediaState(b));
        }
    }

    @Test public void mergeSkipRemovesGroupEvenWhenNavigatingBack()throws Exception{
        long a=add("Local","a.jpg",1,0),b=add("Local","b.jpg",1,a);
        long c=add("Local","c.jpg",2,0),d=add("Local","d.jpg",2,c);
        long e=add("Local","e.jpg",3,0),f=add("Local","f.jpg",3,e);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var activity=host.get();
            press(mergeAll(activity));idle(activity);
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            press(find(dialog,"下一组"));idle(activity);
            press(find(dialog,"跳过"));idle(activity);
            press(find(dialog,"上一组"));idle(activity);
            assertNotNull(find(dialog,"合并同图 · 1 / 3"));
            press(find(dialog,"合并 2 组同图"));
            var confirmation=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(find(confirmation,"图片最近修改"));
            assertNotNull(find(confirmation,"标签与元数据更全"));
            assertNull(find(confirmation,"最新文件夹位置"));
            assertNull(find(confirmation,"路径更浅"));
            press(confirmation.getButton(AlertDialog.BUTTON_POSITIVE));
            idle(activity);
            String task=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService().getStringExtra("task");
            assertEquals(2,jobs.items(task).size());
            for(var item:jobs.items(task))assertTrue(item.media!=c&&item.media!=d);
        }
    }

    @Test public void mixedBatchStacksFifteenWithoutBlockingAndOffersRemainingFive()throws Exception{
        List<Long> local=new ArrayList<>();
        for(int i=0;i<15;i++){
            long leader=add("Local"+i,"1.jpg",i,0);
            add("Local"+i,"2.jpg",i+1,leader);
            local.add(leader);
        }
        for(int i=0;i<5;i++){
            long leader=add("A","name"+i+".jpg",i,0);
            add("B","name"+i+".jpg",i+20,leader);
        }
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var a=host.get();
            var dialog=submitAll(a);
            assertTrue(dialog==null||!dialog.isShowing());
            for(long id:local)assertTrue(db.getMedia(id).stackId>0);
            assertEquals(0,taskCount());
            PagedGrid pager=ReflectionHelpers.getField(a,"pager");
            assertEquals(10,pager.total);
            View content=a.findViewById(android.R.id.content);
            assertNotNull(ActivitySmokeTest.text(content,"已堆叠 15 组，另有 5 组跨目录待处理"));
            press(ActivitySmokeTest.text(content,"去处理"));
            idle(a);
            dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(find(dialog,"跨目录处理 · 1 / 5"));
            assertEquals(View.GONE,find(dialog,"合并并回收副本").getVisibility());
            press(find(dialog,"跳过"));idle(a);
            assertNotNull(find(dialog,"跨目录处理 · 2 / 5"));
            press(find(dialog,"上一组"));idle(a);
            assertNotNull(find(dialog,"跨目录处理 · 1 / 5"));
            press(find(dialog,"忽略此组"));idle(a);
            assertEquals(1,new SimilarReview(context).ignoredCount());
            assertNotNull(find(dialog,"跨目录处理 · 2 / 5"));
            dialog.dismiss();idle(a);
            assertEquals(8,pager.total);
            var menu=a.showMenu();
            assertEquals("继续跨目录处理（4 组）",menu.getMenu().findItem(43).getTitle());
            menu.dismiss();
        }
    }

    @Test public void directWorkbenchDisplaysEqualColumnsAndBatchesOnlyExactGroups()throws Exception{
        long a=add("A","same.jpg",1,0),b=add("B","same.jpg",1,a);
        long c=add("C","c.jpg",2,0),d=add("D","other.jpg",2,c);
        long e=add("E","diff.jpg",3,0),f=add("F","diff.jpg",4,e);
        db.addTagToMedia(a,"标签甲","MANUAL",1);
        db.addTagToMedia(b,"标签乙","MANUAL",1);
        db.setRating(a,5);
        db.addTagToMedia(c,"更多","MANUAL",1);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var activity=host.get();
            AlertDialog dialog=submitAll(activity);
            assertTrue(dialog.isShowing());
            assertEquals(0,taskCount());
            assertNotNull(find(dialog,"完全同图 · 同名 · 2 张"));
            Object review=ReflectionHelpers.getField(activity,"review");
            Object workbench=ReflectionHelpers.getField(review,"workbench");
            RecyclerView grid=ReflectionHelpers.getField(workbench,"grid");
            GalleryInteractionTest.layout(dialog.getWindow().getDecorView(),340,690);
            assertTrue("comparison grid must have room to scroll",grid.getHeight()>=200);
            assertEquals(2,grid.getChildCount());
            assertEquals(grid.getChildAt(0).getWidth(),grid.getChildAt(1).getWidth(),1);
            assertNotNull(find(dialog,"+标签甲"));
            assertTrue(grid.getChildAt(1).isSelected());
            assertTrue(grid.getChildAt(0).performLongClick());
            Intent viewer=Shadows.shadowOf(activity).getNextStartedActivity();
            assertTrue(viewer.getBooleanExtra("readOnlyReview",false));
            assertArrayEquals(new long[]{a},viewer.getLongArrayExtra("ids"));
            press(grid.getChildAt(0));
            GalleryInteractionTest.layout(grid,320,400);
            assertTrue(grid.getChildAt(0).isSelected());
            assertNotNull(find(dialog,"+标签乙"));
            press(find(dialog,"一键去重同图 (2)"));
            AlertDialog batch=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(find(batch,"最新文件夹位置"));
            android.widget.RadioButton richest=(android.widget.RadioButton)find(batch,"标签与元数据更全");
            richest.performClick();
            assertTrue(richest.isChecked());
            assertNotNull(find(batch,"路径更浅"));
            assertEquals(0,taskCount());
            press(batch.getButton(AlertDialog.BUTTON_POSITIVE));
            idle(activity);
            assertEquals(1,taskCount());
            Intent service=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
            assertNotNull(service);
            String task=service.getStringExtra("task");
            assertEquals("TRASH",jobs.summary(task).operation);
            assertEquals(2,jobs.items(task).size());
            assertEquals(2,db.getTagsForMedia(a).size());
            assertNotNull(find(dialog,"跨目录处理 · 3 / 3"));
            assertEquals(View.GONE,find(dialog,"合并并回收副本").getVisibility());
            jobs.run(task,ignored->{});
            assertEquals("COMPLETE",jobs.summary(task).status);
            for(long id:List.of(a,c,e,f))assertEquals(0,db.mediaState(id));
            for(long id:List.of(b,d))assertEquals(1,db.mediaState(id));
            dialog.dismiss();
        }
    }

    @Test public void filterAndMoveUseTheChosenFolderAndAdvanceWithoutASecondDialog()throws Exception{
        long local=add("Local","a.jpg",1,0);
        add("Local","b.jpg",2,local);
        long source=add("Inbox","same.jpg",3,0),target=add("Sorted","same.jpg",4,source);
        long exact=add("Copies","other.jpg",5,0);
        add("Sorted","equal.jpg",5,exact);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var activity=host.get();
            idle(activity);
            Button filter=ReflectionHelpers.getField(activity,"crossFilter");
            press(filter);
            var filters=ShadowAlertDialog.getLatestAlertDialog();
            var cross=(android.widget.RadioButton)find(filters,activity.getString(R.string.group_cross));
            cross.performClick();
            assertTrue(cross.isChecked());
            assertFalse(filter.isSelected());
            press(filters.getButton(AlertDialog.BUTTON_POSITIVE));
            idle(activity);
            assertTrue(filter.isSelected());
            PagedGrid pager=ReflectionHelpers.getField(activity,"pager");
            assertEquals(4,pager.total);
            AlertDialog dialog=submitAll(activity);
            assertNotNull(find(dialog,"跨目录相似 · 同名 · 2 张"));
            assertEquals(0,db.getMedia(local).stackId);
            assertEquals(0,taskCount());
            press(find(dialog,"汇聚并堆叠"));
            idle(activity);
            assertEquals(1,taskCount());
            assertSame(dialog,ShadowAlertDialog.getLatestAlertDialog());
            assertNotNull(find(dialog,"跨目录处理 · 2 / 2"));
            Intent request=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
            assertTrue(request.getBooleanExtra("numberConflicts",false));
            String task=request.getStringExtra("task");
            assertEquals("MOVE",jobs.summary(task).operation);
            assertEquals(source,jobs.items(task).get(0).media);
            jobs.run(task,ignored->{});
            assertEquals("COMPLETE",jobs.summary(task).status);
            assertEquals("same (1).jpg",db.getMedia(source).name);
            assertEquals(db.getMedia(target).stackId,db.getMedia(source).stackId);
            press(find(dialog,"合并并回收副本"));
            AlertDialog confirmation=ShadowAlertDialog.getLatestAlertDialog();
            press(confirmation.getButton(AlertDialog.BUTTON_NEGATIVE));
            idle(activity);
            assertEquals(1,taskCount());
            assertTrue(dialog.isShowing());
            press(find(dialog,"合并并回收副本"));
            press(ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE));
            idle(activity);
            assertEquals(2,taskCount());
            assertFalse(dialog.isShowing());
            assertEquals("TRASH",jobs.summary(Shadows.shadowOf(RuntimeEnvironment.getApplication())
                    .getNextStartedService().getStringExtra("task")).operation);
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
