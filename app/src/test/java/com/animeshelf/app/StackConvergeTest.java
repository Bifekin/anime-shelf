package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Looper;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import android.content.Context;
import java.io.File;
import java.nio.file.Files;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class StackConvergeTest {
    private StackRepositoryTest fixture;
    private Context context;
    private FileJobs jobs;

    @Before public void setup()throws Exception{
        fixture=new StackRepositoryTest();
        fixture.prepare();
        context=fixture.context;
        jobs=FileJobs.get(context);
    }

    private Models.MediaItem image(String name,String directory,long modified)throws Exception{
        var row=fixture.image(name,directory,modified,10,10,4);
        File file=new File(row.path);
        assertTrue(file.getParentFile().isDirectory()||file.getParentFile().mkdirs());
        Files.write(file.toPath(),new byte[]{1,3,3,7});
        assertTrue(file.setLastModified(modified));
        var registered=new FileOperations(context).location(row,new StorageAccess.Ref(null,file.getParentFile()),
                new StorageAccess.Ref(null,file),name);
        assertEquals(row.id,fixture.db.upsertMedia(registered));
        return fixture.db.getMedia(row.id);
    }

    private static SimilarReview.Group ordinary(Models.MediaItem a,Models.MediaItem b){
        List<Long> ids=List.of(b.id,a.id);
        return new SimilarReview.Group(0,Math.min(a.id,b.id)+","+Math.max(a.id,b.id),ids,ids,false);
    }

    @Test public void ordinaryAlbumWorkbenchKeepsScopeAndNumbersSameNamesOnRetry()throws Exception{
        var variant=image("pair.jpg","Source/",1700000000000L);
        var primary=image("pair.jpg","Chosen/",1700000001000L);
        File target=new File(primary.path);
        byte[] original={4,5,6,7};
        Files.write(target.toPath(),original);
        assertTrue(target.setLastModified(primary.dateModified));
        LibraryQuery scope=new LibraryQuery();
        scope.mode="album";
        scope.id=fixture.db.createAlbum("精选",null,false,null);
        fixture.db.addToAlbum(scope.id,List.of(variant.id,primary.id));
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            int[] callbacks={0,0};
            StackConvergeDialog.submit(host.get(),ordinary(variant,primary),scope,primary.id,
                    ()->callbacks[0]++,()->callbacks[1]++);
            TaskUi.worker.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertArrayEquals(new int[]{1,0},callbacks);
            Intent request=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
            assertTrue(request.getBooleanExtra("numberConflicts",false));
            String task=request.getStringExtra("task");
            assertEquals(1,jobs.items(task).size());
            assertEquals(variant.id,jobs.items(task).get(0).media);
            File away=new File(primary.path+".away");
            Files.move(target.toPath(),away.toPath());
            jobs.run(task,ignored->{});
            assertEquals("PARTIAL",jobs.summary(task).status);
            assertTrue(new File(variant.path).isFile());
            Files.move(away.toPath(),target.toPath());
            jobs.run(task,ignored->{},false);
            assertEquals(jobs.items(task).get(0).error,"COMPLETE",jobs.summary(task).status);
            var moved=fixture.db.getMedia(variant.id);
            assertEquals("pair (1).jpg",moved.name);
            assertArrayEquals(original,Files.readAllBytes(target.toPath()));
            assertEquals(primary.id,fixture.stacks.groups(List.of(moved.stackId),null).get(0).cover());
        }
    }

    @Test public void ordinaryMergeRechecksBytesAndRetriesWithoutSearchFeatures()throws Exception{
        var keep=image("one.jpg","First/",1700000000000L);
        var copy=image("two.jpg","Second/",1700000001000L);
        File file=new File(copy.path);
        byte[] content=Files.readAllBytes(file.toPath());
        String hash=StorageAccess.hash(content);
        assertTrue(MediaMetadataMerger.isValidSha256(hash));
        assertTrue(MediaMetadataMerger.isValidSha256(hash.toUpperCase(java.util.Locale.ROOT)));
        assertFalse(MediaMetadataMerger.isValidSha256("g"+hash.substring(1)));
        assertFalse(MediaMetadataMerger.isValidSha256(hash.substring(1)));
        assertFalse(MediaMetadataMerger.isValidSha256(null));
        // Stale and absent database hashes must never take precedence over actual bytes.
        var db=fixture.db;
        db.getWritableDatabase().execSQL("UPDATE media SET hash=? WHERE id=?",new Object[]{"f".repeat(64),copy.id});
        keep.hash=hash.toUpperCase(java.util.Locale.ROOT);
        copy.hash=hash;
        db.addTagToMedia(copy.id,"新增","MANUAL",1);
        db.setRating(copy.id,5);
        long album=db.createAlbum("普通",null,false,null);
        db.addToAlbum(album,List.of(copy.id));
        var choice=new MediaMetadataMerger.Choice(ordinary(keep,copy),keep.id,List.of(keep,copy));
        long epoch=FileJobs.epoch(context);
        Files.write(file.toPath(),new byte[]{9,8,7,6});
        assertTrue(file.setLastModified(copy.dateModified));
        assertThrows(java.io.IOException.class,()->MediaMetadataMerger.mergeUnion(context,List.of(choice),epoch));
        assertTrue(jobs.list().isEmpty());
        assertTrue(db.getTagsForMedia(keep.id).isEmpty());

        Files.write(file.toPath(),content);
        assertTrue(file.setLastModified(copy.dateModified));
        String task=MediaMetadataMerger.mergeUnion(context,List.of(choice),epoch);
        assertEquals("TRASH",jobs.summary(task).operation);
        assertEquals(copy.id,jobs.items(task).get(0).media);
        assertEquals(5,db.getMedia(keep.id).rating);
        assertEquals("新增",db.getTagsForMedia(keep.id).get(0).name);
        assertEquals(2,db.getAlbum(album).count);
        assertEquals("PENDING",new SidecarManager(context,db).job(keep.id).status);
        Files.write(file.toPath(),new byte[]{6,7,8,9});
        assertTrue(file.setLastModified(copy.dateModified));
        jobs.run(task,ignored->{});
        assertEquals("PARTIAL",jobs.summary(task).status);
        assertEquals(0,db.mediaState(copy.id));

        Files.write(file.toPath(),content);
        assertTrue(file.setLastModified(copy.dateModified));
        jobs.run(task,ignored->{});
        assertEquals(jobs.items(task).get(0).error,"COMPLETE",jobs.summary(task).status);
        assertEquals(1,db.mediaState(copy.id));
        assertEquals(0,db.mediaState(keep.id));
        assertArrayEquals(content,Files.readAllBytes(new File(keep.path).toPath()));
    }

    @Test public void ordinaryWorkbenchRejectsPartialAndHiddenSelectionsBeforeEnqueue()throws Exception{
        var keep=image("one.jpg","First/",1700000000000L);
        var copy=image("two.jpg","Second/",1700000001000L);
        keep.hash=copy.hash=StorageAccess.hash(Files.readAllBytes(new File(keep.path).toPath()));
        long epoch=FileJobs.epoch(context);
        var group=ordinary(keep,copy);
        var partial=new SimilarReview.Group(0,group.signature(),group.members(),List.of(keep.id),false);
        var invalid=new MediaMetadataMerger.Choice(partial,keep.id,List.of(keep,copy));
        assertThrows(java.io.IOException.class,()->MediaMetadataMerger.mergeUnion(context,List.of(invalid),epoch));
        assertThrows(java.io.IOException.class,()->StackConvergeCoordinator.submit(
                context,partial,new LibraryQuery(),keep.id,epoch));
        var choice=new MediaMetadataMerger.Choice(group,keep.id,List.of(keep,copy));
        fixture.db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{copy.id});
        assertThrows(java.io.IOException.class,()->MediaMetadataMerger.mergeUnion(context,List.of(choice),epoch));
        assertThrows(java.io.IOException.class,()->StackConvergeCoordinator.submit(
                context,group,new LibraryQuery(),keep.id,epoch));
        assertTrue(jobs.list().isEmpty());
    }

    private Intent pickOtherDirectory() {
        File other=new File(context.getFilesDir(),"Third");
        assertTrue(other.isDirectory()||other.mkdirs());
        return new Intent().putExtra("directory",new StorageAccess.Ref(null,other).token());
    }

    private static void drainPicker()throws Exception{
        TaskUi.interactionWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private void changeScope(boolean restoreLibrary){
        if(restoreLibrary)FileJobs.invalidateLibrary(context);
        else{
            com.animeshelf.app.hidden.HiddenRepository.toggleInAppVisibility();
            com.animeshelf.app.hidden.HiddenRepository.toggleInAppVisibility();
        }
    }

    @Test public void pickerPreservesOriginalVersionAcrossProcessRecreation()throws Exception{
        var first=image("first.jpg","First/",1700000000000L);
        var second=image("second.jpg","Second/",1700000001000L);
        for(boolean restoreLibrary:new boolean[]{true,false}){
            android.os.Bundle state=new android.os.Bundle();
            try(var host=Robolectric.buildActivity(Activity.class).setup()){
                FileActionUi.get(host.get()).chooseConverge(List.of(first.id,second.id),new LibraryQuery(),null);
                host.saveInstanceState(state);
            }
            changeScope(restoreLibrary);
            try(var host=Robolectric.buildActivity(Activity.class).create(state).start().resume().visible()){
                var picker=FileActionUi.get(host.get());
                assertTrue(picker.pending);
                picker.onActivityResult(FileActionUi.DIRECTORY,Activity.RESULT_OK,pickOtherDirectory());
                assertFalse(picker.pending);
                assertTrue(String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
                        .contains("图库或显隐范围已变化"));
                assertTrue(jobs.list().isEmpty());
            }
        }
    }

    @Test public void pickerDoesNotSilentlyDropOneOfThreeOriginalImages()throws Exception{
        var one=image("one.jpg","A/",1700000000000L);
        var two=image("two.jpg","B/",1700000001000L);
        var missing=image("three.jpg","C/",1700000002000L);
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            int[] closed={0};
            var picker=FileActionUi.get(host.get());
            picker.chooseConverge(List.of(one.id,two.id,missing.id),new LibraryQuery(),()->closed[0]++);
            fixture.db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{missing.id});
            picker.onActivityResult(FileActionUi.DIRECTORY,Activity.RESULT_OK,pickOtherDirectory());
            drainPicker();
            assertEquals(1,closed[0]);
            assertTrue(jobs.list().isEmpty());
        }
    }

    @Test public void pickerRechecksOriginalVersionAfterConfirmationBeforeWorkerCreatesTask()throws Exception{
        var first=image("one.jpg","First/",1700000000000L);
        var second=image("two.jpg","Second/",1700000001000L);
        for(boolean restoreLibrary:new boolean[]{true,false}){
            try(var host=Robolectric.buildActivity(Activity.class).setup()){
                var picker=FileActionUi.get(host.get());
                picker.chooseConverge(List.of(first.id,second.id),new LibraryQuery(),null);
                picker.onActivityResult(FileActionUi.DIRECTORY,Activity.RESULT_OK,pickOtherDirectory());
                drainPicker();
                var dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
                assertNotNull(dialog);
                assertTrue(dialog.isShowing());
                CountDownLatch release=new CountDownLatch(1);
                TaskUi.worker.execute(()->{
                    try{release.await(10,TimeUnit.SECONDS);}
                    catch(InterruptedException error){Thread.currentThread().interrupt();}
                });
                try{
                    assertTrue(dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick());
                    changeScope(restoreLibrary);
                }finally{release.countDown();}
                TaskUi.worker.submit(()->{}).get(10,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                assertTrue(jobs.list().isEmpty());
            }
        }
    }

    @Test public void ordinarySelectionCanMoveBothImagesIntoAThirdDirectory()throws Exception{
        var a=image("same.jpg","First/",1700000000000L);
        var b=image("same.jpg","Second/",1700000001000L);
        File other=new File(context.getFilesDir(),"Third");
        assertTrue(other.isDirectory()||other.mkdirs());
        String task;
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var picker=FileActionUi.get(host.get());
            picker.chooseConverge(List.of(a.id,b.id),new LibraryQuery(),null);
            picker.onActivityResult(FileActionUi.DIRECTORY,Activity.RESULT_OK,pickOtherDirectory());
            drainPicker();
            var dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(dialog);
            assertTrue(dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick());
            TaskUi.worker.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1,jobs.list().size());
            task=jobs.list().get(0).id;
        }
        jobs.run(task,ignored->{});
        assertEquals("COMPLETE",jobs.summary(task).status);
        var first=fixture.db.getMedia(a.id);
        var second=fixture.db.getMedia(b.id);
        assertEquals(other.getCanonicalFile(),new File(first.path).getCanonicalFile().getParentFile());
        assertEquals(other.getCanonicalFile(),new File(second.path).getCanonicalFile().getParentFile());
        assertNotEquals(first.name,second.name);
        assertTrue(first.stackId>0);
        assertEquals(first.stackId,second.stackId);
    }

    private SimilarReview.Group publish(LibraryQuery scope,Models.MediaItem... images){
        var sql=fixture.db.getWritableDatabase();
        scope.mode="similarClusters";
        scope.id=images[0].id;
        sql.execSQL("INSERT INTO similar_image_state(id,active_run,compared) VALUES(1,'pairs',?)",new Object[]{images.length});
        for(var item:images)indexMember(item,scope.id);
        return new SimilarReview(context).forLeaders(List.of(scope.id),scope).get(0);
    }

    private void indexMember(Models.MediaItem item,long leader){
        var index=new ImageSearchIndex(fixture.db);
        assertTrue(index.save(item,new ImageSearchIndex.Features("pair-"+item.id,new byte[144],new byte[0],
                new byte[ImageSearchIndex.DINO_DIMS*6],new byte[ImageSearchIndex.SSCD_DIMS])));
        fixture.db.getWritableDatabase().execSQL("INSERT INTO similar_image_members(run,media_id,leader) VALUES('pairs',?,?)",
                new Object[]{item.id,leader});
    }

    @Test public void missingPrimaryStopsMovesAndARecoveredPrimaryAllowsRetry()throws Exception{

        var variant=image("diff.jpg","Before/",1700000000000L);
        var primary=image("main.jpg","After/",1700000001000L);
        LibraryQuery scope=new LibraryQuery();
        String task=StackConvergeCoordinator.submit(context,publish(scope,variant,primary),scope,primary.id,FileJobs.epoch(context));
        File original=new File(primary.path), missing=new File(primary.path+".away");
        Files.move(original.toPath(),missing.toPath());
        jobs.run(task,ignored->{});
        assertEquals("PARTIAL",jobs.summary(task).status);
        assertTrue(new File(variant.path).isFile());
        assertTrue(jobs.summary(task).postPending);
        Files.move(missing.toPath(),original.toPath());
        jobs.run(task,ignored->{});
        assertEquals("COMPLETE",jobs.summary(task).status);
        assertFalse(jobs.summary(task).postPending);
        assertEquals(fixture.db.getMedia(primary.id).stackId,fixture.db.getMedia(variant.id).stackId);
    }

    @Test @Config(shadows=TrashDeletionTest.PermissionEnvironment.class)
    public void insightsSelectionCannotAbsorbAnUnselectedStackAfterEnqueue()throws Exception{
        TrashDeletionTest.PermissionEnvironment.allowed=true;
        try{insightsQueuedMove();}finally{TrashDeletionTest.PermissionEnvironment.allowed=false;}
    }

    private void insightsQueuedMove()throws Exception{
        var a=image("one.jpg","Source/",1700000000000L);
        var b=image("two.jpg","Chosen/",1700000001000L);
        var other=image("outside.jpg","Chosen/",1700000002000L);
        fixture.db.setFavorite(a.id,true);
        fixture.db.setFavorite(b.id,true);
        var scope=LibraryInsights.read(fixture.db,java.time.Instant.now(),java.time.ZoneId.systemDefault(),
                new android.os.CancellationSignal()).query(LibraryInsights.Bucket.FAVORITES);
        assertEquals(2,scope.count(fixture.db));
        String task=StackConvergeCoordinator.submit(context,ordinary(a,b),scope,b.id,FileJobs.epoch(context));
        long prior=fixture.stacks.group(List.of(b.id,other.id),null);
        jobs.run(task,ignored->{});
        assertEquals("PARTIAL",jobs.summary(task).status);
        assertTrue(new File(a.path).isFile());
        assertEquals(prior,fixture.db.getMedia(other.id).stackId);
        assertEquals(2,StackRepository.memberCount(fixture.db.getReadableDatabase(),prior));
        fixture.stacks.remove(List.of(other.id),null);
        jobs.run(task,ignored->{});
        assertEquals("COMPLETE",jobs.summary(task).status);
        assertEquals(0,fixture.db.getMedia(other.id).stackId);
        assertTrue(fixture.db.getMedia(a.id).stackId>0);
        assertEquals(fixture.db.getMedia(a.id).stackId,fixture.db.getMedia(b.id).stackId);
    }

    @Test public void groupChangesAndAnotherStacksMembershipBlockEntireQueuedMove()throws Exception{

        var first=image("first.jpg","Before/",1700000000000L);
        var second=image("second.jpg","Before/",1700000001000L);
        var primary=image("main.jpg","After/",1700000002000L);
        var outsider=image("other.jpg","After/",1700000003000L);
        LibraryQuery scope=new LibraryQuery();
        var group=publish(scope,first,second,primary);
        String task=StackConvergeCoordinator.submit(context,group,scope,primary.id,FileJobs.epoch(context));
        var overlap=new SimilarReview(context).forSelection(List.of(first.id,primary.id),scope).get(0);
        assertThrows(java.io.IOException.class,()->StackConvergeCoordinator.submit(
                context,overlap,scope,primary.id,FileJobs.epoch(context)));

        var sql=fixture.db.getWritableDatabase();
        sql.execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{second.id});
        jobs.run(task,ignored->{});
        assertEquals("PARTIAL",jobs.summary(task).status);
        assertTrue(new File(first.path).isFile());
        sql.execSQL("UPDATE media SET offline=0 WHERE id=?",new Object[]{second.id});
        indexMember(outsider,outsider.id);
        long prior=fixture.stacks.group(List.of(primary.id,outsider.id),null);
        jobs.run(task,ignored->{});
        assertEquals("PARTIAL",jobs.summary(task).status);
        assertTrue(new File(first.path).isFile());
        assertTrue(new File(second.path).isFile());
        assertEquals(prior,fixture.db.getMedia(primary.id).stackId);
        assertEquals(prior,fixture.db.getMedia(outsider.id).stackId);
    }

    @Test public void unavailablePrimaryAfterCommittedMoveKeepsPostActionRetryable()throws Exception{

        var variant=image("diff.jpg","Initial/",1700000000000L);
        var primary=image("main.jpg","Final/",1700000001000L);
        LibraryQuery scope=new LibraryQuery();
        var group=publish(scope,variant,primary);
        String task=StackConvergeCoordinator.submit(context,group,scope,primary.id,FileJobs.epoch(context));
        var files=new FileOperations(context);
        var item=jobs.items(task).get(0);
        files.taskItem=item.id;
        files.transfer(variant,files.storage.directory(primary),variant.name,true,false,null);
        jobs.itemState(item.id,"DONE","");
        jobs.state(task,"COMPLETE");
        var sql=fixture.db.getWritableDatabase();
        sql.execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{primary.id});
        jobs.finishConverge(task);
        assertTrue(jobs.summary(task).postPending);
        assertEquals(0,fixture.db.getMedia(variant.id).stackId);
        sql.execSQL("UPDATE media SET offline=0 WHERE id=?",new Object[]{primary.id});
        jobs.recoverConvergences();
        assertFalse(jobs.summary(task).postPending);
        long stack=fixture.db.getMedia(variant.id).stackId;
        assertEquals(primary.id,fixture.stacks.groups(List.of(stack),null).get(0).cover());
    }

    @Test public void workbenchUsesSelectedPrimaryAndKeepsNumberingAfterPause()throws Exception{

        var variant=image("pair.jpg","Incoming/",1700000000000L);
        var primary=image("pair.jpg","Chosen/",1700000001000L);
        byte[] original={4,5,6,7};
        File target=new File(primary.path);
        Files.write(target.toPath(),original);
        assertTrue(target.setLastModified(primary.dateModified));
        File dir=target.getParentFile();
        var metadata=new SidecarManager(context,fixture.db);
        fixture.db.addTagToMedia(variant.id,"差分","MANUAL",1);
        assertTrue(metadata.exportById(variant.id));
        byte[] xmp=Files.readAllBytes(new File(new File(variant.path).getParentFile(),"pair.xmp").toPath());
        Files.write(new File(dir,"pair (1).xmp").toPath(),original);
        Files.write(new File(dir,"pair (2).jpg.xmp").toPath(),original);

        LibraryQuery scope=new LibraryQuery();
        var group=publish(scope,variant,primary);
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            int[] accepted={0};
            StackConvergeDialog.submit(host.get(),group,scope,primary.id,()->accepted[0]++,()->fail("Submission failed"));
            TaskUi.worker.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1,accepted[0]);
            Intent request=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
            assertNotNull(request);
            assertTrue(request.getBooleanExtra("numberConflicts",false));
            String task=request.getStringExtra("task");
            assertEquals(1,jobs.items(task).size());
            assertEquals(variant.id,jobs.items(task).get(0).media);
            jobs.cancel(task);
            assertThrows(java.io.IOException.class,()->StackConvergeCoordinator.submit(context,
                    List.of(primary.id,variant.id),new LibraryQuery(),new StorageAccess.Ref(null,dir)));
            jobs.run(task,ignored->{},false);
            assertEquals(jobs.items(task).get(0).error,"COMPLETE",jobs.summary(task).status);
            var moved=fixture.db.getMedia(variant.id);
            assertEquals("pair (3).jpg",moved.name);
            assertEquals(moved.name,jobs.items(task).get(0).target);
            assertArrayEquals(original,Files.readAllBytes(target.toPath()));
            assertArrayEquals(original,Files.readAllBytes(new File(dir,"pair (1).xmp").toPath()));
            assertArrayEquals(original,Files.readAllBytes(new File(dir,"pair (2).jpg.xmp").toPath()));
            assertArrayEquals(xmp,Files.readAllBytes(new File(dir,"pair (3).xmp").toPath()));
            assertEquals(primary.id,fixture.stacks.groups(List.of(moved.stackId),null).get(0).cover());
        }
    }

    @Test public void orphanSidecarAloneForcesConvergenceNumbering()throws Exception{
        var variant=image("copy.jpg","Source/",1700000000000L);
        var active=image("main.png","Destination/",1700000001000L);
        var dir=new File(active.path).getParentFile();
        var orphan=new File(dir,"copy.xmp");
        byte[] protectedBytes={5,4,3};
        Files.write(orphan.toPath(),protectedBytes);
        fixture.db.addTagToMedia(variant.id,"差分","MANUAL",1);
        String task=StackConvergeCoordinator.submit(context,List.of(variant.id,active.id),
                new LibraryQuery(),new StorageAccess.Ref(null,dir),true);
        jobs.run(task,ignored->{});
        assertEquals("COMPLETE",jobs.summary(task).status);
        assertEquals("copy (1).jpg",fixture.db.getMedia(variant.id).name);
        assertArrayEquals(protectedBytes,Files.readAllBytes(orphan.toPath()));
    }

    @Test public void ordinaryDoubleTapIsGuardedAndWorkbenchFailureReleasesItsAction()throws Exception{
        var image=image("guard.jpg","Guard/",1700000000000L);
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            int[] callbacks={0,0};
            for(int i=0;i<2;i++)FileWorkUi.submit(host.get(),"删除",
                    ()->jobs.create("TRASH",List.of(image.id),null),()->callbacks[0]++);
            FileWorkUi.submit(host.get(),"汇聚",true,()->{throw new java.io.IOException("组已变化");},
                    ()->fail("Rejected group cannot be accepted"),()->callbacks[1]++);
            TaskUi.worker.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertArrayEquals(new int[]{1,1},callbacks);
            assertEquals(1,jobs.list().size());
        }
    }

    @Test public void consecutiveSubmissionsQueueBothJobsAndCoalesceRepeatedServiceStart()throws Exception{
        var first=image("first.jpg","Source/",1700000000000L);
        var second=image("second.jpg","Source/",1700000001000L);
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            int[] accepted={0};
            for(var item:List.of(first,second)){
                FileWorkUi.submit(host.get(),"删除",false,()->jobs.create("TRASH",List.of(item.id),null),
                        ()->accepted[0]++,()->fail("Queued request failed"));
            }
            TaskUi.worker.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(2,accepted[0]);
            var app=Shadows.shadowOf(RuntimeEnvironment.getApplication());
            Intent a=app.getNextStartedService(), b=app.getNextStartedService();
            assertFalse(a.getBooleanExtra("numberConflicts",true));
            assertNotEquals(a.getStringExtra("task"),b.getStringExtra("task"));
            var controller=Robolectric.buildService(FileJobService.class).create();
            CountDownLatch release=new CountDownLatch(1);
            try{
                var service=controller.get();
                service.worker.submit(()->{assertTrue(release.await(10,TimeUnit.SECONDS));return null;});
                service.onStartCommand(a,0,1);
                service.onStartCommand(a,0,2);
                service.onStartCommand(b,0,3);
                assertEquals(2,service.queued.size());
                release.countDown();
                service.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
                assertFalse(jobs.isWorking());
                for(Intent request:List.of(a,b)){
                    FileJobs.Summary summary=jobs.summary(request.getStringExtra("task"));
                    assertNotNull(summary);
                    assertEquals("COMPLETE",summary.status);
                }
                assertEquals(1,fixture.db.mediaState(first.id));
                assertEquals(1,fixture.db.mediaState(second.id));
            }finally{
                release.countDown();
                controller.destroy();
            }
        }
    }

    @Test public void latestDirectoryReceivesImageAndItsSidecarWithoutRenaming()throws Exception{
        var old=image("001.jpg","Old/",1700000000000L);
        var active=image("001.png","Active/",1700000001000L);
        SidecarManager metadata=new SidecarManager(context,fixture.db);
        fixture.db.addTagToMedia(old.id,"版本","MANUAL",1);
        assertTrue(metadata.exportById(old.id));
        List<Long> ids=List.of(old.id,active.id);
        LibraryQuery scope=new LibraryQuery();
        var plan=StackConvergeCoordinator.plan(context,ids,scope);
        assertEquals("Active",plan.directories().get(0).label());
        String task=StackConvergeCoordinator.submit(context,ids,scope,plan.directories().get(0).ref());
        assertThrows(java.io.IOException.class,()->StackConvergeCoordinator.submit(context,
                List.of(active.id,old.id),scope,plan.directories().get(0).ref()));
        assertEquals(1,jobs.items(task).size());
        assertEquals(old.id,jobs.items(task).get(0).media);
        jobs.run(task,ignored->{});
        assertEquals(jobs.items(task).get(0).error+" / "+jobs.convergeResult(task),"COMPLETE",jobs.summary(task).status);
        assertEquals("已移入 1 张并组成 2 张版本堆叠",jobs.convergeResult(task));
        var moved=fixture.db.getMedia(old.id);
        assertTrue(moved.stackId>0);
        assertEquals(moved.stackId,fixture.db.getMedia(active.id).stackId);
        assertEquals("001.jpg",moved.name);
        assertEquals(old.dateModified,moved.dateModified);
        assertFalse(new File(old.path).exists());
        assertTrue(new File(new File(active.path).getParentFile(),"001.xmp").isFile());
        jobs.finishConverge(task);
        assertEquals(moved.stackId,fixture.db.getMedia(old.id).stackId);
    }

    @Test public void skippingLastConflictGroupsOnlyMembersAlreadyAtDestination()throws Exception{
        var blocked=image("001.jpg","Old/",1700000000000L);
        var one=image("001.jpg","Active/",1700000001000L);
        var two=image("002.jpg","Active/",1700000002000L);
        List<Long> ids=List.of(blocked.id,one.id,two.id);
        var plan=StackConvergeCoordinator.plan(context,ids,new LibraryQuery());
        String task=StackConvergeCoordinator.submit(context,ids,new LibraryQuery(),plan.directories().get(0).ref());
        jobs.run(task,ignored->{});
        assertEquals("PARTIAL",jobs.summary(task).status);
        assertEquals(0,fixture.db.getMedia(one.id).stackId);
        assertTrue(new File(blocked.path).exists());
        assertEquals(1,TransferConflictResolver.skipConflicts(context,task,List.of()).skipped);
        assertEquals("COMPLETE",jobs.summary(task).status);
        assertEquals("已移入 0 张并组成 2 张版本堆叠",jobs.convergeResult(task));
        long stack=fixture.db.getMedia(one.id).stackId;
        assertTrue(stack>0);
        assertEquals(stack,fixture.db.getMedia(two.id).stackId);
        assertEquals(0,fixture.db.getMedia(blocked.id).stackId);
    }

    @Test public void numberedRetryCompletesTheSameConvergence()throws Exception{
        var blocked=image("001.jpg","Old/",1700000000000L);
        var one=image("001.jpg","Active/",1700000001000L);
        List<Long> ids=List.of(blocked.id,one.id);
        var plan=StackConvergeCoordinator.plan(context,ids,new LibraryQuery());
        String task=StackConvergeCoordinator.submit(context,ids,new LibraryQuery(),plan.directories().get(0).ref());
        jobs.run(task,ignored->{});
        assertEquals("PARTIAL",jobs.summary(task).status);
        jobs.run(task,ignored->{},true);
        assertEquals("已移入 1 张并组成 2 张版本堆叠",jobs.convergeResult(task));
        assertEquals(one.name,fixture.db.getMedia(one.id).name);
        assertNotEquals(blocked.name,fixture.db.getMedia(blocked.id).name);
    }

    @Test public void skipsFinalConflictWithoutEnoughImagesToStack()throws Exception{
        var blocked=image("001.jpg","Old/",1700000000000L);
        var one=image("001.jpg","Active/",1700000001000L);
        List<Long> ids=List.of(blocked.id,one.id);
        var plan=StackConvergeCoordinator.plan(context,ids,new LibraryQuery());
        String task=StackConvergeCoordinator.submit(context,ids,new LibraryQuery(),plan.directories().get(0).ref());
        jobs.run(task,ignored->{});
        assertEquals("PARTIAL",jobs.summary(task).status);
        TransferConflictResolver.skipConflicts(context,task,List.of());
        assertEquals("已移入 0 张，目标目录未满足堆叠张数",jobs.convergeResult(task));
        assertEquals(0,fixture.db.getMedia(one.id).stackId);
    }
}
