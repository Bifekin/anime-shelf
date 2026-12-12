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
        org.junit.Assume.assumeTrue(BuildConfig.IMAGE_SEARCH);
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

    @Test public void groupChangesAndAnotherStacksMembershipBlockEntireQueuedMove()throws Exception{
        org.junit.Assume.assumeTrue(BuildConfig.IMAGE_SEARCH);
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
        org.junit.Assume.assumeTrue(BuildConfig.IMAGE_SEARCH);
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
        org.junit.Assume.assumeTrue(BuildConfig.IMAGE_SEARCH);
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
        assertEquals("COMPLETE",jobs.summary(task).status);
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
