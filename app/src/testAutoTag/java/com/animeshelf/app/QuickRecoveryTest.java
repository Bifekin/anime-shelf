package com.animeshelf.app;
import android.content.Context;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.app.AlertDialog;
import android.content.Intent;
import org.robolectric.Robolectric;
import org.robolectric.Shadows;
import org.robolectric.shadows.ShadowAlertDialog;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.json.JSONObject;
import com.animeshelf.app.imagesearch.SimilarImageClusters;
import static org.junit.Assert.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class QuickRecoveryTest {
    private static final String[] PNG={"iVBORw0KGgoAAAANSUhEUgAAAAwAAAAMCAIAAADZF8uwAAAAFUlEQVR4nGP4z8BAEBFWMapoABQBAPuQj3FCf3VbAAAAAElFTkSuQmCC",
            "iVBORw0KGgoAAAANSUhEUgAAAAwAAAAMCAIAAADZF8uwAAAAEklEQVR4nGNg+M9AGI0qGoyKAGwgj3H2AM5vAAAAAElFTkSuQmCC",
            "iVBORw0KGgoAAAANSUhEUgAAAAwAAAAMCAIAAADZF8uwAAAAE0lEQVR4nGNgYPhPBBpVNAgVAQDcoY9xnYBDRgAAAABJRU5ErkJggg=="};

    Context context;
    AppDatabase db;
    SQLiteDatabase sql;
    FileJobs jobs;
    File root;
    List<Models.MediaItem> group;

    // Real PNGs with equal dimensions. The temporary database owns all paths and task IDs.
    private void setup(String pattern,String scope,boolean across,boolean append)throws Exception{
        new ActivitySmokeTest().setup();
        context=RuntimeEnvironment.getApplication();
        db=AppDatabase.get(context); sql=db.getWritableDatabase(); jobs=FileJobs.get(context);
        root=new File(context.getFilesDir(),UUID.randomUUID().toString());
        sql.execSQL("INSERT INTO similar_image_state VALUES(1,'scan',4)");
        group=new ArrayList<>();
        List<String> roots=new ArrayList<>();
        for(int i=0;i<pattern.length();i++){
            File dir=new File(root,across?"dir"+i:"dir");
            assertTrue(dir.isDirectory()||dir.mkdirs());
            File file=new File(dir,across?"same.png":"item"+i+".png");
            Files.write(file.toPath(),java.util.Base64.getDecoder().decode(PNG[pattern.charAt(i)-'A']));
            assertTrue(file.setLastModified(1500000000000L+i*10000L));
            Models.MediaItem m=new Models.MediaItem();
            m.name=file.getName();m.mime="image/png";m.size=file.length();m.dateModified=file.lastModified();m.width=m.height=12;
            var files=new FileOperations(context);
            long id=db.upsertMedia(files.location(m,new StorageAccess.Ref(null,dir),new StorageAccess.Ref(null,file),m.name));
            sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,digest,summary,sscd)"
                    +" SELECT id,?,uri,size,date_modified,width,height,?,X'00',zeroblob(?) FROM media WHERE id=?",
                    new Object[]{ImageSearchIndex.VERSION,StorageAccess.hash(Files.readAllBytes(file.toPath())),ImageSearchIndex.SSCD_DIMS,id});
            sql.execSQL("INSERT INTO similar_image_members VALUES('scan',?,?)",new Object[]{id,i==0?id:group.get(0).id});
            m=db.getMedia(id);group.add(m);roots.add(m.volume+"|"+m.relativePath);
        }
        if(append)new StackRepository(db).group(List.of(group.get(0).id,group.get(1).id),null);
        if(scope.equals("include"))ImageScope.saveStack(db,ImageScope.stack(false,roots));
        if(scope.equals("exclude"))ImageScope.saveStack(db,ImageScope.stack(true,List.of("primary|Excluded")));
        StackScopeState.publish(sql,"scan",StackScopeState.capture(sql));
        assertTrue(ImageScope.current(sql));
    }
    private long count(String from){return DatabaseUtils.longForQuery(sql,"SELECT count(*) FROM "+from,null);}
    private QuickStack runQuick()throws Exception{
        var action=new QuickStack(new BatchStore(context),SimilarImageClusters.gridQuery(),"scan",null,null,value->{});
        var prompt=action.advance(null);
        for(int i=0;prompt!=null&&i<4;i++)prompt=action.advance(new QuickStack.Answer(true,true));
        assertNull(prompt);action.finish(0);
        return action;
    }

    private void matrix(String scope)throws Exception{
        for(String scenario:List.of("AA","AAA","AAAAAAAAAA","AAA-cross","AAAAA-cross","AAAB","AAABBC","ABAA-append")){
            String types=scenario.split("-")[0];
            setup(types,scope,scenario.endsWith("cross"),scenario.endsWith("append"));
            long original=group.get(0).stackId;
            if(scenario.endsWith("append"))original=db.getMedia(group.get(0).id).stackId;
            var quick=runQuick();
            assertNull(scenario,quick.error);
            assertEquals(scenario,0,quick.skipped);
            long distinct=types.chars().distinct().count();
            assertEquals(types.length()-distinct,count("media WHERE deleted=1"));
            assertEquals(types.length()-distinct,count("merge_receipt"));
            assertEquals(types.length()-distinct,count("file_journal WHERE operation='TRASH' AND status='COMPLETE'"));
            assertEquals(0,count("review_claim"));
            assertTrue(ImageScope.current(sql));
            long stack=db.getMedia(group.get(0).id).stackId;
            if(original!=0)assertEquals(original,stack);
            assertEquals(distinct>1,stack>0);
            for(int i=0;i<types.length();i++){
                var item=group.get(i);
                boolean keep=types.indexOf(types.charAt(i))==i;
                assertEquals(keep?0:1,db.mediaState(item.id));
                assertTrue(new File(db.getMedia(item.id).path).isFile());
                if(keep)assertEquals(stack,db.getMedia(item.id).stackId);
            }
        }
    }

    @Test public void includedFolders()throws Exception{matrix("include");}
    @Test public void excludedFolders()throws Exception{matrix("exclude");}
    @Test public void wholeLibrary()throws Exception{matrix("all");}

    @Test public void earliestKeeperReceivesAnnotationsAndEveryDonorCanBeRestored()throws Exception{
        setup("AAAA","include",true,false);
        var keeper=group.get(3);
        assertTrue(new File(keeper.path).setLastModified(1400000000000L));
        sql.execSQL("UPDATE media SET date_modified=1400000000000 WHERE id="+keeper.id);
        sql.execSQL("UPDATE image_search_features SET modified=1400000000000 WHERE media_id="+keeper.id);
        long album=db.createAlbum("test",null,false,null);
        db.addToAlbum(album,List.of(group.get(0).id));
        db.setFavorite(group.get(1).id,true);db.setRating(group.get(2).id,5);
        for(int i=0;i<4;i++)db.addTagToMedia(group.get(i).id,"tag"+i,"MANUAL",1);
        assertTrue(new SidecarManager(context,db).exportById(group.get(1).id));
        assertEquals(3,runQuick().trashed);
        assertEquals(0,db.mediaState(keeper.id));
        assertEquals(4,db.getTagsForMedia(keeper.id).size());
        assertEquals(1,count("album_items WHERE media_id="+keeper.id));
        assertTrue(db.getMedia(keeper.id).favorite);assertEquals(5,db.getMedia(keeper.id).rating);
        for(var image:group)if(image.id!=keeper.id){
            new FileOperations(context).restore(db.getMedia(image.id),null);
            assertEquals(0,db.mediaState(image.id));assertTrue(new File(image.path).isFile());
        }
        assertEquals(3,count("merge_receipt WHERE keeper="+keeper.id));
        assertEquals(4,db.getTagsForMedia(keeper.id).size());
    }

    private BatchRunner stopAfterFirst()throws Exception{
        var store=new BatchStore(context);
        var runner=ConfirmedBatchFixture.create(store,"scan",null,true);
        var g=store.group(runner.batch,group.get(0).id);
        String request=BatchRunner.request(g,0);
        new BatchRunner(store,runner.batch,value->{
            if(value.startsWith("2 /"))jobs.cancel(request);
        }).execute(store.get(runner.batch));
        assertEquals(1,jobs.summary(request).done);
        assertFalse(jobs.running(request));assertFalse(jobs.deleteTask(request));
        assertTrue(count("review_claim")>0);
        return runner;
    }
    private String task(BatchRunner runner)throws Exception{
        return BatchRunner.request(runner.s.group(runner.batch,group.get(0).id),0);
    }

    @Test public void resumeOnlyUnfinishedFilesAfterFirstRecycle()throws Exception{
        setup("AAAA","include",false,false);
        var runner=stopAfterFirst();
        String task=task(runner);
        runner.execute(runner.s.get(runner.batch));
        assertEquals("DONE",runner.s.get(runner.batch).state());
        assertEquals(3,jobs.summary(task).done);
        assertEquals(3,count("merge_receipt"));
        assertEquals(3,count("file_journal WHERE operation='TRASH' AND status='COMPLETE'"));
        assertEquals(0,count("review_claim"));
    }

    private void rc7State(BatchRunner runner)throws Exception{
        // RC7 left a proven recycled donor in the old published result.
        long id=group.get(1).id;
        assertEquals(1,db.mediaState(id));
        sql.execSQL("INSERT OR IGNORE INTO similar_image_members VALUES('scan',?,?)",
                new Object[]{id,group.get(0).id});
        sql.execSQL("UPDATE library_settings SET value=CAST(value AS INTEGER)+1 WHERE key='stack_input_rev'");
        assertFalse(ImageScope.current(sql));
        assertTrue(jobs.summary(task(runner)).batchProtected);
    }

    @Test public void abandoningReleasesOnlyTheConfirmedBatchAndKeepsRestoreHistory()throws Exception{
        setup("AAAA","include",true,false);
        db.addTagToMedia(group.get(1).id,"manual","MANUAL",1);
        assertTrue(new SidecarManager(context,db).exportById(group.get(1).id));
        var runner=stopAfterFirst();
        rc7State(runner);
        String request=task(runner);
        var ticket=BatchRecovery.inspect(runner.s,runner.batch);
        assertEquals(2,ticket.remaining());assertEquals(1,ticket.tasks().size());
        assertTrue(jobs.schedule(request));
        try{
            assertThrows(IOException.class,()->BatchRecovery.abandon(runner.s,ticket));
            assertTrue(jobs.requestStop(request));
            assertThrows(IOException.class,()->BatchRecovery.abandon(runner.s,ticket));
        }finally{jobs.unschedule(request);}
        assertTrue(jobs.summary(request).batchProtected);
        BatchRecovery.abandon(runner.s,ticket);
        assertNull(jobs.summary(request));
        assertEquals(0,jobs.countLogs(true));
        assertEquals(0,count("review_batch"));assertEquals(0,count("review_claim"));
        assertEquals(0,count("review_resource"));assertEquals(0,count("review_action"));
        assertEquals(3,count("merge_receipt"));assertEquals(1,count("media WHERE deleted=1"));
        assertTrue(ImageScope.current(sql));
        assertEquals(1,db.getTagsForMedia(group.get(0).id).size());
        assertFalse(jobs.busy(List.of(group.get(2).id,group.get(3).id),runner.s.epoch));
        assertThrows(Exception.class,()->runner.execute(ticket.batch()));
        assertEquals(2,runQuick().trashed);
        var donor=group.get(1);
        new FileOperations(context).restore(db.getMedia(donor.id),null);
        assertTrue(new File(donor.path).isFile());assertEquals(0,db.mediaState(donor.id));
        assertTrue(MergeArchive.verified(sql,request,group.get(0).id,donor.id).getString("xmp").length()>0);
    }

    @Test public void noScopeOrIdentityBypassAfterInterruption()throws Exception{
        for(String cause:List.of("scope","move","hidden","run","keeper","donor","receipt","unrelatedTrash")){
            setup("AAAA","include",false,false);
            var r=stopAfterFirst();
            rc7State(r);
            String id=task(r);
            var keeper=group.get(0);
            var donor=group.get(2);
            switch(cause){
                case "scope" -> ImageScope.saveStack(db,new LibraryQuery());
                case "move" -> sql.execSQL("UPDATE media SET relative_path='out/',folder_key='out' WHERE id="+group.get(3).id);
                case "hidden" -> sql.execSQL("UPDATE media SET hidden=1 WHERE id="+group.get(3).id);
                case "run" -> sql.execSQL("UPDATE similar_image_state SET active_run='different'");
                case "receipt" -> sql.delete("merge_receipt","donor=?",new String[]{""+donor.id});
                case "unrelatedTrash" -> new FileOperations(context).trash(db.getMedia(group.get(3).id),null);
                default -> {
                    var path=new File((cause.equals("keeper")?keeper:donor).path).toPath();
                    var stamp=Files.getLastModifiedTime(path);
                    byte[] data=Files.readAllBytes(path);
                    data[30]^=1;
                    Files.write(path,data);Files.setLastModifiedTime(path,stamp);
                }
            }
            r.execute(r.s.get(r.batch));
            assertEquals(cause,"PARTIAL",r.s.get(r.batch).state());
            assertEquals(cause,0,db.mediaState(keeper.id));
            assertEquals(cause,0,db.mediaState(donor.id));
            assertTrue(new File(donor.path).isFile());
            assertTrue(jobs.summary(id).batchProtected);
            if(cause.equals("keeper")){
                assertTrue(jobs.items(id).stream().anyMatch(i->i.error.contains("保留图片")));
            }
            BatchRecovery.abandon(r.s,BatchRecovery.inspect(r.s,r.batch));
            assertEquals(0,count("review_claim"));
        }
    }

    @Test public void changedEpochOrBoundPayloadCannotAuthorizeAnOldDialog()throws Exception{
        setup("AAAA","include",false,false);
        var r=stopAfterFirst();
        var ticket=BatchRecovery.inspect(r.s,r.batch);
        String task=task(r);
        var fileSql=jobs.getWritableDatabase();
        fileSql.execSQL("UPDATE task_bindings SET payload='different'");
        assertThrows(IOException.class,()->BatchRecovery.abandon(r.s,ticket));
        assertThrows(IOException.class,()->r.execute(ticket.batch()));
        fileSql.execSQL("UPDATE task_bindings SET payload=?",new Object[]{ticket.tasks().get(task)});
        FileJobs.invalidateLibrary(context);
        assertThrows(IOException.class,()->BatchRecovery.abandon(r.s,ticket));
        assertThrows(IOException.class,()->r.execute(ticket.batch()));
        assertTrue(jobs.summary(task).batchProtected);assertEquals(1,count("media WHERE deleted=1"));
    }

    @Test public void interruptedDiscardCannotRestartAndCanBeCompletedIdempotently()throws Exception{
        for(boolean failQueue:List.of(true,false)){
            setup("AAA","include",false,false);
            var r=stopAfterFirst();
            String id=task(r);
            var ticket=BatchRecovery.inspect(r.s,r.batch);
            var database=failQueue?jobs.getWritableDatabase():sql;
            database.execSQL("CREATE TEMP TRIGGER stop_cleanup BEFORE DELETE ON "+(failQueue?"tasks":"review_batch")
                    +" BEGIN SELECT RAISE(ABORT,'fault'); END");
            assertThrows(android.database.SQLException.class,()->BatchRecovery.abandon(r.s,ticket));
            assertEquals(BatchRecovery.REVOKED,r.s.get(r.batch).state());
            assertTrue(count("review_claim")>0);
            assertEquals(failQueue,jobs.summary(id)!=null);
            assertThrows(IOException.class,()->r.execute(r.s.get(r.batch)));
            database.execSQL("DROP TRIGGER stop_cleanup");
            var reopened=new BatchStore(context);
            BatchRecovery.abandon(reopened,BatchRecovery.inspect(reopened,r.batch));
            assertNull(jobs.summary(id));assertEquals(0,count("review_claim"));
            assertEquals(1,count("media WHERE deleted=1"));
        }
    }

    @Test public void multipleRelatedRequestsAreDisclosedAndUnrelatedJobsSurvive()throws Exception{
        setup("AAABBBCC","include",false,false);
        var s=new BatchStore(context);
        var r=ConfirmedBatchFixture.create(s,"scan",null,true);
        var g=s.group(r.batch,group.get(0).id);
        var p=new BatchPlan(g.plan());
        s.claim(g,p);
        for(int i=0;i<3;i++){
            var id=BatchRunner.request(g,i);
            BatchMerge.prepare(s,g,p,i,id);
            jobs.deliver(id,r.payload(id));
            if(i==0)r.dispatch(g,id);else jobs.cancel(id);
        }
        String complete=BatchRunner.request(g,0);
        assertFalse(jobs.summary(complete).batchProtected);
        var before=BatchRecovery.inspect(s,r.batch);
        assertEquals(2,before.tasks().size());
        assertTrue(before.summary().contains("2 个关联文件任务"));
        File other=new File(root,"unrelated.png");
        Files.write(other.toPath(),Files.readAllBytes(new File(group.get(0).path).toPath()));
        var extra=new Models.MediaItem();
        extra.size=other.length();extra.dateModified=other.lastModified();extra.mime="image/png";
        long extraId=db.upsertMedia(new FileOperations(context).location(extra,new StorageAccess.Ref(null,root),
                new StorageAccess.Ref(null,other),other.getName()));
        String unrelated=jobs.create("TRASH",List.of(extraId),null);
        assertTrue(jobs.schedule(BatchRunner.request(g,2)));
        try{assertThrows(IOException.class,()->BatchRecovery.abandon(s,before));}
        finally{jobs.unschedule(BatchRunner.request(g,2));}
        BatchRecovery.abandon(s,before);
        assertNotNull(jobs.summary(complete));
        assertEquals("PENDING",jobs.summary(unrelated).status);assertTrue(other.isFile());
        assertEquals("COMPLETE",jobs.summary(complete).status);
        assertNull(jobs.summary(BatchRunner.request(g,1)));assertNull(jobs.summary(BatchRunner.request(g,2)));
        assertEquals(0,count("review_claim"));assertEquals(2,count("media WHERE deleted=1"));
    }

    private static void idle()throws Exception{
        for(int i=0;i<4;i++){
            TaskUi.worker.submit(()->{}).get(20,java.util.concurrent.TimeUnit.SECONDS);
            BatchRunner.lane.submit(()->{}).get(20,java.util.concurrent.TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        }
    }
    private static void tap(android.view.View root,String label){
        var row=ActivitySmokeTest.text(root,label);
        assertNotNull(label,row);
        while(!row.isClickable()&&row.getParent() instanceof android.view.View parent)row=parent;
        assertTrue(label,row.performClick());
    }
    @Test public void bothRecoveryEntriesContinueTheOriginalRequestOnce()throws Exception{
        for(boolean files:List.of(true,false)){
            setup("AAAA","include",false,false);
            var r=stopAfterFirst();
            rc7State(r);
            String id=task(r);
            var intent=new Intent(context,FileJobsActivity.class).putExtra("task",id);
            try(var host=Robolectric.buildActivity(FileJobsActivity.class,intent).setup()){
                var a=host.get();
                idle();
                BatchWorkbench work=null;
                if(files){
                    assertNotNull(ActivitySmokeTest.text(a.body,"快速堆叠 · 任务状态"));
                    tap(a.body,"继续未完成项目");
                }else{
                    work=new BatchWorkbench(a,0,()->{});
                    work.checkRecovery();idle();assertTrue(work.canRecover());
                    work.recover();
                    Shadows.shadowOf(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(0);
                }
                idle();
                var dialog=ShadowAlertDialog.getLatestAlertDialog();
                assertTrue(dialog.isShowing());
                assertEquals("继续",dialog.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();
                assertEquals("COMPLETE",jobs.summary(id).status);
                assertFalse(jobs.summary(id).batchProtected);
                assertEquals(3,jobs.summary(id).done);
                assertEquals(1,jobs.countLogs(false));
                assertEquals(3,count("merge_receipt"));
                assertEquals(3,count("file_journal WHERE operation='TRASH' AND status='COMPLETE'"));
                assertEquals(0,count("review_batch"));assertEquals(0,count("review_claim"));
                if(work!=null)work.close();
            }
            idle();
        }
    }

    @Test public void fileTaskDeleteNeedsExplicitConsentAndRefreshesList()throws Exception{
        setup("AAA","include",false,false);
        var r=stopAfterFirst();
        var id=task(r);
        var intent=new Intent(context,FileJobsActivity.class).putExtra("task",id);
        try(var host=Robolectric.buildActivity(FileJobsActivity.class,intent).setup()){
            var a=host.get();idle();
            for(int button:List.of(AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_POSITIVE)){
                tap(a.body,"删除任务");idle();
                var dialog=ShadowAlertDialog.getLatestAlertDialog();
                assertTrue(dialog.isShowing());
                assertEquals("放弃并删除",dialog.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
                dialog.getButton(button).performClick();idle();
                if(button==AlertDialog.BUTTON_NEGATIVE){
                    assertTrue(jobs.summary(id).batchProtected);
                    assertTrue(count("review_claim")>0);
                }
            }
            assertNull(jobs.summary(id));assertNull(a.selected);
            assertEquals(0,count("review_claim"));
            assertEquals(1,count("media WHERE deleted=1"));
        }
    }

    private static final class SimulatedDeath extends Error {}
    private BatchRunner dieDuringTrash(String point)throws Exception{
        setup("AAA","include",false,false);
        var store=new BatchStore(context);
        var runner=ConfirmedBatchFixture.create(store,"scan",null,true);
        var g=store.group(runner.batch,group.get(0).id);
        var p=new BatchPlan(g.plan());
        store.claim(g,p);
        String request=task(runner);
        BatchMerge.prepare(store,g,p,0,request);
        jobs.deliver(request,runner.payload(request));
        var item=jobs.items(request).get(0);
        var files=new FileOperations(context);
        files.taskItem=item.id;files.expectedSource=item.sourceProof;
        var donor=db.getMedia(item.media);
        MediaMetadataMerger.verifyTaskItem(files,donor,item.sourceProof);
        files.checkpoint=(stage,id)->{if(point.equals(stage))throw new SimulatedDeath();};
        jobs.state(request,"RUNNING");
        jobs.itemState(item.id,"RUNNING","");
        assertThrows(SimulatedDeath.class,()->files.trash(donor,null));
        assertEquals(1,FileOperations.recoverableCount(context));
        return runner;
    }

    @Test public void abandonmentSettlesOwnStagingAndCommitWithoutStartingAnotherTransfer()throws Exception{
        for(String point:List.of("IMAGE_COPIED","COMMITTED")){
            var r=dieDuringTrash(point);
            var ticket=BatchRecovery.inspect(r.s,r.batch);
            BatchRecovery.abandon(r.s,ticket);
            assertEquals(0,FileOperations.recoverableCount(context));
            assertEquals(0,count("review_claim"));
            assertEquals(1,count("file_journal WHERE operation='TRASH'"));
            assertEquals("COMMITTED".equals(point)?1:0,count("media WHERE deleted=1"));
            assertTrue(new File(group.get(2).path).isFile());
            assertTrue(new File(db.getMedia(group.get(1).id).path).isFile());
        }
    }

    @Test public void damagedCommittedDestinationBlocksDiscardUntilItCanBeVerified()throws Exception{
        var r=dieDuringTrash("COMMITTED");
        var ticket=BatchRecovery.inspect(r.s,r.batch);
        var target=new File(db.getMedia(group.get(1).id).path);
        File aside=new File(target.getParentFile(),"aside");
        assertTrue(target.renameTo(aside));
        Files.write(target.toPath(),new byte[]{2,3});
        assertThrows(Exception.class,()->BatchRecovery.abandon(r.s,ticket));
        assertEquals(1,FileOperations.recoverableCount(context));
        assertTrue(jobs.summary(task(r)).batchProtected);
        assertTrue(count("review_claim")>0);
        assertTrue(new File(group.get(1).path).isFile());
        Files.move(aside.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING);
        BatchRecovery.abandon(r.s,ticket);
        assertEquals(0,count("review_claim"));
        assertEquals(0,FileOperations.recoverableCount(context));
    }

    @Test public void replayCompletedExactUnitCanStillFinishStackingItsDistinctSurvivors()throws Exception{
        for(boolean cleared:List.of(false,true)){
            setup("AAB","include",false,false);
            var store=new BatchStore(context);
            var r=ConfirmedBatchFixture.create(store,"scan",null,true);
            var g=store.group(r.batch,group.get(0).id);
            var p=new BatchPlan(g.plan());
            store.claim(g,p);
            String request=task(r);
            BatchMerge.prepare(store,g,p,0,request);
            r.dispatch(g,request);
            assertFalse(jobs.summary(request).batchProtected);
            if(cleared)jobs.deleteCompleted();
            // A copy was already acknowledged on RC7. Only the final stack is pending.
            sql.execSQL("INSERT OR IGNORE INTO similar_image_members VALUES('scan',?,?)",
                    new Object[]{group.get(1).id,group.get(0).id});
            sql.execSQL("UPDATE library_settings SET value=CAST(value AS INTEGER)+1 WHERE key='stack_input_rev'");
            sql.execSQL("UPDATE review_group SET state='FAILED'");
            sql.execSQL("UPDATE review_batch SET state='PARTIAL'");
            assertFalse(ImageScope.current(sql));
            r.execute(store.get(r.batch));
            assertEquals("DONE",store.get(r.batch).state());
            assertEquals(1,count("media WHERE deleted=1"));
            assertEquals(1,count("file_journal WHERE operation='TRASH'"));
            long stack=db.getMedia(group.get(0).id).stackId;
            assertTrue(stack>0);
            assertEquals(stack,db.getMedia(group.get(2).id).stackId);
        }
    }

    @Test public void foregroundStopBetweenDonorsResumesWithoutAFalseFailure()throws Exception{
        setup("AAAA","include",false,false);
        QuickStack[] work=new QuickStack[1];
        work[0]=new QuickStack(new BatchStore(context),SimilarImageClusters.gridQuery(),"scan",null,null,
                v->{if(v.detail().startsWith("1 /"))work[0].stop=true;});
        var q=work[0];
        assertEquals(QuickStack.Kind.COPIES,q.advance(null).kind());
        assertNull(q.advance(new QuickStack.Answer(true,false)));
        q.finish(0);
        assertNull(q.error,q.error);assertEquals(1,q.trashed);
        var task=jobs.list(true,0,5).get(0);
        assertEquals("PAUSED",task.status);
        assertEquals(0,task.failed);assertEquals(2,task.pending());
        var store=new BatchStore(context);
        String batch=BatchRecovery.owner(store,task.id).id();
        new BatchRunner(store,batch,value->{}).execute(store.get(batch));
        assertEquals(3,jobs.summary(task.id).done);assertEquals(3,count("merge_receipt"));
        assertEquals(0,count("review_claim"));
    }

    @Test public void eachDonorRechecksFilenamesHashesLocksPlansAndProofs()throws Exception{
        for(String change:List.of("keeper","plan","payload","lock","visibility","range","xmp","metadata")){
            setup("AAA","include",false,false);
            var s=new BatchStore(context);
            var r=ConfirmedBatchFixture.create(s,"scan",null,true);
            var keep=group.get(0);
            var donor=group.get(2);
            String req=task(r);
            var test=new BatchRunner(s,r.batch,line->{
                if(!line.startsWith("2 /"))return;
                try{
                    switch(change){
                        case "keeper" -> {
                            File path=new File(keep.path);
                            byte[] bytes=Files.readAllBytes(path.toPath());bytes[40]^=1;
                            Files.write(path.toPath(),bytes);
                            assertTrue(path.setLastModified(keep.dateModified));
                        }
                        case "plan" -> sql.execSQL("UPDATE review_group SET [plan]=replace([plan],'modified','modified_changed')");
                        case "payload" -> sql.execSQL("UPDATE review_action SET payload=replace(payload,'EXACT_BYTES','STALE')");
                        case "lock" -> sql.execSQL("UPDATE review_claim SET resource='unrelated' WHERE resource='media:"+donor.id+"'");
                        case "visibility" -> sql.execSQL("UPDATE media SET hidden=1 WHERE id="+donor.id);
                        case "range" -> {
                            var old=ImageScope.loadStack(db);
                            ImageScope.saveStack(db,new LibraryQuery());ImageScope.saveStack(db,old);
                        }
                        case "xmp" -> Files.write(new File(root,"dir/item2.xmp").toPath(),new byte[]{4,3,2});
                        case "metadata" -> db.addTagToMedia(donor.id,"later","MANUAL",1);
                    }
                }catch(Exception badFixture){throw new AssertionError(badFixture);}
            });
            test.execute(s.get(r.batch));
            assertEquals(change,"PARTIAL",s.get(r.batch).state());
            assertEquals(change,1,jobs.summary(req).done);
            assertEquals(change,1,jobs.summary(req).failed);
            assertEquals(change,0,db.mediaState(donor.id));
            assertTrue(change,new File(donor.path).isFile());
            assertEquals(1,count("file_journal WHERE operation='TRASH' AND status='COMPLETE'"));
        }
    }

    @Test public void pausedMovesUseTheSameBatchOwnerAndReleaseAllMembersOnDiscard()throws Exception{
        for(boolean discard:List.of(false,true)){
            setup("ABC","include",true,false);
            var s=new BatchStore(context);
            var r=ConfirmedBatchFixture.create(s,"scan",null,false);
            boolean[] leaving={false};
            var worker=new BatchRunner(s,r.batch,line->{if(line.startsWith("1 /"))leaving[0]=true;});
            worker.execute(s.get(r.batch),()->leaving[0]);
            String task=BatchRunner.request(s.group(r.batch,group.get(0).id),-1);
            assertEquals("PAUSED",jobs.summary(task).status);
            assertEquals(1,jobs.summary(task).done);
            assertEquals(1,count("file_journal WHERE operation='MOVE' AND status='COMPLETE'"));
            var ids=List.of(group.get(0).id,group.get(1).id,group.get(2).id);
            assertTrue(jobs.busy(ids,s.epoch));
            var ticket=BatchRecovery.inspect(s,r.batch);
            assertEquals(1,ticket.remaining());
            assertEquals(task,ticket.tasks().keySet().iterator().next());
            if(discard){
                BatchRecovery.abandon(s,ticket);
                assertNull(jobs.summary(task));assertEquals(0,count("media_stacks"));
                assertTrue(new File(group.get(2).path).isFile());
                assertEquals(1,count("file_journal WHERE operation='MOVE' AND status='COMPLETE'"));
            }else{
                r.execute(ticket.batch());
                assertEquals("DONE",s.get(r.batch).state());
                assertEquals(2,jobs.summary(task).done);
                assertEquals(1,count("media_stacks"));assertEquals(3,count("media_stack_items"));
                assertEquals(2,count("file_journal WHERE operation='MOVE' AND status='COMPLETE'"));
            }
            for(long id:ids)assertTrue(new File(db.getMedia(id).path).isFile());
            assertFalse(jobs.busy(ids,s.epoch));
            assertEquals(0,count("review_claim"));
        }
    }

    @Test public void anInterruptedExistingStackReleasesItsClaimWithoutChangingCover()throws Exception{
        setup("ABAA","include",false,true);
        var base=db.getMedia(group.get(0).id);
        long cover=StackRepository.appendCover(sql,base.stackId);
        var r=stopAfterFirst();
        assertEquals(1,count("review_claim WHERE resource='stack:"+base.stackId+"'"));
        BatchRecovery.abandon(r.s,BatchRecovery.inspect(r.s,r.batch));
        assertEquals(0,count("review_claim"));assertEquals(2,StackRepository.memberCount(sql,base.stackId));
        assertEquals(cover,StackRepository.appendCover(sql,base.stackId));
        assertEquals(base.stackId,db.getMedia(group.get(1).id).stackId);
        assertEquals(1,count("media WHERE deleted=1"));
        assertEquals(1,runQuick().trashed);assertEquals(cover,StackRepository.appendCover(sql,base.stackId));
    }

    @Test public void foreignPendingJournalIsNeitherExecutedNorErasedByDiscard()throws Exception{
        setup("AAA","include",true,false);
        var r=stopAfterFirst();
        var ticket=BatchRecovery.inspect(r.s,r.batch);
        var donor=group.get(2);
        sql.execSQL("INSERT INTO file_journal(media_id,operation,status,payload) VALUES(?,'TRASH','STAGING',?)",
                new Object[]{donor.id,new JSONObject().put("taskItem","foreign").toString()});
        assertThrows(IOException.class,()->BatchRecovery.abandon(r.s,ticket));
        assertEquals(1,FileOperations.recoverableCount(context));
        assertTrue(jobs.summary(task(r)).batchProtected);
        assertTrue(new File(donor.path).isFile());
        assertEquals(0,db.mediaState(donor.id));
    }

    @Test public void mixedSetsPreserveCompletedReceiptsAndReportActualRemainder()throws Exception{
        setup("AAABBB","include",false,false);
        var s=new BatchStore(context);
        var r=ConfirmedBatchFixture.create(s,"scan",null,true);
        var g=s.group(r.batch,group.get(0).id);
        var p=new BatchPlan(g.plan());
        s.claim(g,p);
        for(int i=0;i<2;i++){
            String request=BatchRunner.request(g,i);
            BatchMerge.prepare(s,g,p,i,request);
            jobs.deliver(request,r.payload(request));
        }
        r.dispatch(g,task(r));
        String second=BatchRunner.request(g,1);
        File donor=new File(group.get(5).path);
        File aside=new File(root,"source-held.png");
        Files.move(donor.toPath(),aside.toPath());
        String message=r.execute(s.get(r.batch),()->false);
        assertEquals("PARTIAL",s.get(r.batch).state());assertEquals(3,count("media WHERE deleted=1"));
        assertEquals(1,jobs.summary(second).failed);assertTrue(message,message.contains("已回收 3 张，剩余 1 张"));
        assertEquals(4,count("merge_receipt"));
        Files.move(aside.toPath(),donor.toPath());
        r.execute(s.get(r.batch));
        assertEquals("DONE",s.get(r.batch).state());assertEquals(4,count("media WHERE deleted=1"));
        assertEquals(4,count("file_journal WHERE operation='TRASH' AND status='COMPLETE'"));
        assertEquals(4,count("merge_receipt"));assertEquals(1,count("media_stacks"));
        assertEquals(0,count("review_claim"));
    }

    @Test public void discardBeforeQueueCreationKeepsTheMergeWithoutAnOutstandingReceipt()throws Exception{
        setup("AAA","include",false,false);
        db.setFavorite(group.get(2).id,true);
        var s=new BatchStore(context);
        var r=ConfirmedBatchFixture.create(s,"scan",null,true);
        var g=s.group(r.batch,group.get(0).id);
        var plan=new BatchPlan(g.plan());
        s.claim(g,plan);
        BatchMerge.prepare(s,g,plan,0,task(r));
        var ticket=BatchRecovery.inspect(s,r.batch);
        assertTrue(ticket.tasks().isEmpty());assertEquals(2,ticket.remaining());
        assertEquals(2,count("merge_receipt WHERE outcome='已融合，等待回收'"));
        BatchRecovery.abandon(s,ticket);
        assertTrue(db.getMedia(group.get(0).id).favorite);
        assertEquals(2,count("merge_receipt WHERE outcome='标注已融合，文件未回收'"));
        assertEquals(0,count("review_claim"));assertEquals(0,count("file_journal"));
        assertTrue(jobs.list().isEmpty());
        for(var item:group)assertTrue(new File(item.path).isFile());
    }
}
