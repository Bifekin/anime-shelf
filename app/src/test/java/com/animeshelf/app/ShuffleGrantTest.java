package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.os.CancellationSignal;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class ShuffleGrantTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    @Before public void setup()throws Exception{f.setup();}
    @After public void close(){f.close();}

    private ShuffleGrant approve(List<Long> ids){
        var source=new LibraryQuery();
        source.filter="favorites";
        var session=new ShuffleSession(f.context,source,"收藏重温");
        session.round=session.round.draw(session.round.options(),ShuffleHistory.snapshot(),new CancellationSignal());
        var selected=new LinkedHashMap<Long,ShuffleSelection.Identity>();
        for(long id:ids)selected.put(id,ShuffleSelection.Identity.of(f.db.getMedia(id)));
        var grant=new ShuffleGrant(new ShuffleSelection.Batch(session,selected));
        grant.verify(f.context);
        return grant;
    }

    @Test public void saveDoesNotChangeSharedSiblingOrDiskAndReportsSkipAfterResume()throws Exception{
        var jpg=f.media("A.jpg");
        var png=f.media("A.png");
        f.db.setRating(png.id,2);
        assertTrue(new SidecarManager(f.context,f.db).exportById(png.id));
        var disk=new File(f.directory,"A.xmp").toPath();
        byte[] original=Files.readAllBytes(disk);
        f.db.setFavorite(jpg.id,true);
        var grant=approve(List.of(jpg.id));
        var run=new MetadataWriteBatch(f.context).create(grant,false);
        var result=new MetadataWriteBatch(f.context).run(run.id,null);
        assertEquals(1,result.total);
        assertEquals(1,result.processed);
        assertEquals(0,result.saved);
        assertEquals(0,result.failed);
        assertTrue(MetadataWriteService.outcome(result).contains("跳过 1 张"));
        assertEquals("SAVED",f.state(png.id));
        assertEquals("PENDING",f.state(jpg.id));
        assertFalse(f.db.getMedia(png.id).favorite);
        assertEquals(2,f.db.getMedia(png.id).rating);
        assertArrayEquals(original,Files.readAllBytes(disk));
    }

    @Test public void mixedBulkSavesPrivateFullNameAndSkipsSharedCreation()throws Exception{
        var ids=new ArrayList<Long>();
        long first=f.media("dual.jpg").id;
        long peer=f.media("dual.png").id;
        long independent=f.media("private.jpg").id;
        long other=f.media("private.png").id;
        f.db.setRating(independent,3);
        assertTrue(new SidecarManager(f.context,f.db).exportById(independent));
        Files.move(new File(f.directory,"private.xmp").toPath(),new File(f.directory,"private.jpg.xmp").toPath());
        ids.add(first);ids.add(independent);
        for(int i=0;i<20;i++)ids.add(f.media("image-"+i+".jpg").id);
        for(long id:ids)f.db.setFavorite(id,true);
        String peerStatus=f.state(peer),otherStatus=f.state(other);
        var tasks=new MetadataWriteBatch(f.context);
        var result=tasks.run(tasks.create(approve(ids),false).id,null);
        assertEquals(ids.size()-1,result.saved);
        assertEquals(0,result.failed);
        assertEquals(ids.size(),result.processed);
        assertFalse(new File(f.directory,"dual.xmp").exists());
        assertFalse(new File(f.directory,"private.xmp").exists());
        assertTrue(XmpCodec.read(Files.readAllBytes(new File(f.directory,"private.jpg.xmp").toPath())).favorite);
        assertEquals(peerStatus,f.state(peer));
        assertEquals(otherStatus,f.state(other));
    }

    @Test public void cannotReleaseTheLastUnselectedMemberEvenThroughRepository()throws Exception{
        var stacks=new StackRepository(f.db);
        for(int count:new int[]{2,3,6}){
            var members=new ArrayList<Long>();
            for(int i=0;i<count;i++){
                long id=f.media("group-"+count+"-"+i+".png").id;
                if(i<count-1)f.db.setFavorite(id,true);
                members.add(id);
            }
            long stack=stacks.group(members,null);
            var picked=approve(members.subList(0,count-1));
            var target=new StackRepository.MemberTarget(stack,0,null,count,FileJobs.epoch(f.context),
                    com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision());
            assertThrows(IllegalStateException.class,()->picked.requireCompleteStacks(f.context));
            assertThrows(IllegalStateException.class,()->stacks.removeMembers(picked,new LibraryQuery(),target));
            assertEquals(count,StackRepository.memberCount(f.db.getReadableDatabase(),stack));
            if(count==6){
                var subset=approve(members.subList(0,2));
                stacks.removeMembers(subset,new LibraryQuery(),target);
                assertEquals(4,StackRepository.memberCount(f.db.getReadableDatabase(),stack));
                assertEquals(stack,f.db.getMedia(members.get(count-1)).stackId);
            }
        }
    }

    @Test public void handoffIsSingleUseAndRejectsChangedSourceBeforeWrite()throws Exception{
        long id=f.media("only.png").id;
        f.db.setFavorite(id,true);
        var grant=approve(List.of(id));
        var intent=ShuffleGrant.attach(new Intent(f.context,Activity.class),grant);
        try(var first=Robolectric.buildActivity(Activity.class,intent).setup()){
            assertSame(grant,ShuffleGrant.claim(first.get()));
            first.recreate();
            assertSame(grant,ShuffleGrant.claim(first.get()));
        }
        try(var replay=Robolectric.buildActivity(Activity.class,intent).setup()){
            assertThrows(IllegalStateException.class,()->ShuffleGrant.claim(replay.get()));
        }
        f.db.setFavorite(id,false);
        assertThrows(IllegalStateException.class,()->new MetadataWriteBatch(f.context).create(grant,false));
        assertEquals(0,f.scalar("SELECT COUNT(*) FROM metadata_save_runs"));
    }
}
