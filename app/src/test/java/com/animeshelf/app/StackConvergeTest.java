package com.animeshelf.app;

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
