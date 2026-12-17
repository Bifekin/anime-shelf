package com.animeshelf.app;

import com.animeshelf.app.hidden.HiddenRepository;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class AssistForegroundTest {
    @Test public void onlyAnUnchangedActivePageRetainsItsMediaObjects()throws Exception{
        var f=new AssistReviewTest();f.setup();
        var a=f.image("a","kimono=240");var b=f.image("b","cloud=230");
        try(var host=f.open()){
            AssistActivity screen=host.get();
            var start=screen.currentImages();assertEquals(2,start.size());
            screen.refresh();AssistReviewTest.settle();
            assertSame(start,screen.currentImages());
            screen.reportChange();screen.refresh();AssistReviewTest.settle();
            assertNotSame(start,screen.currentImages());
            var beforeStop=screen.currentImages();
            host.pause().stop().restart().start().resume().visible();AssistReviewTest.settle();
            assertNotSame(beforeStop,screen.currentImages());
            var restarted=screen.currentImages();
            f.db.setFavorite(a.id,true);screen.refresh();AssistReviewTest.settle();
            assertNotSame(restarted,screen.currentImages());
            f.db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id="+b.id);
            screen.refresh();AssistReviewTest.settle();
            assertEquals(List.of(a.id),screen.currentImages().stream().map(m->m.id).toList());
            AssistIntegrityTest.makePending(f.db.getWritableDatabase(),a.id);
            screen.refresh();AssistReviewTest.settle();assertTrue(screen.currentImages().isEmpty());
        }finally{f.stop();}
    }

    @Test public void continuationWaitsForLargeListPublication()throws Exception{
        var f=new AssistReviewTest();f.setup();f.image("a","kimono=240");
        try(var host=f.open()){
            var activity=host.get();
            activity.state.showGlobalIgnored=true;
            f.db.getWritableDatabase().execSQL("WITH RECURSIVE s(i) AS(SELECT 1 UNION ALL SELECT i+1 FROM s WHERE i<300)"
                    +" INSERT INTO assist_ignore_features(feature,label) SELECT 'key'||i,'entry'||i FROM s");
            AtomicInteger callbacks=new AtomicInteger();
            var hold=new java.util.concurrent.CountDownLatch(1);
            var worker=TaskUi.presentationWorker.submit(()->hold.await(20,java.util.concurrent.TimeUnit.SECONDS));
            try{
                activity.definitionChanged(()->{
                    assertTrue(activity.recommendationsReady());
                    callbacks.incrementAndGet();
                });
                TaskUi.recommendationWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                assertFalse(activity.recommendationsReady());assertEquals(0,callbacks.get());
            }finally{hold.countDown();}
            assertTrue(worker.get());AssistReviewTest.settle();
            assertEquals(1,callbacks.get());
        }finally{f.stop();}
    }

    @Test public void checkEveryPageAndRefuseChangesEvenWithoutARevisionBump()throws Exception{
        var f=new LibraryDatabaseTest();var ids=BatchIntegrityTest.seed(f,1025);
        var store=new AssistStore(f.db);
        var sql=f.db.getWritableDatabase();
        var scope=remember(store,ids);
        assertTrue(scope.current(store,ids,()->true));
        assertFalse(scope.current(store,ids.subList(1,ids.size()),()->true));
        assertFalse(scope.current(new AssistStore(f.db,AssistEngine.PIXAI),ids,()->true));
        var reordered=new ArrayList<>(ids);
        Collections.swap(reordered,0,1000);
        assertFalse(scope.current(store,reordered,()->true));
        AtomicInteger guard=new AtomicInteger();
        assertFalse(scope.current(store,ids,()->guard.incrementAndGet()<3));
        HiddenRepository.toggleInAppVisibility();
        try{assertFalse(scope.current(store,ids,()->true));}
        finally{HiddenRepository.toggleInAppVisibility();}
        scope=remember(store,ids);
        sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
        AssistIntegrityTest.makePending(sql,1025);
        assertFalse(store.index.allVisible(ids,()->true));
        assertFalse(scope.current(store,ids,()->true));
        assertNull(remember(store,ids));
        sql.execSQL("DELETE FROM hidden_records");
        sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
        for(String change:List.of("hash='new'","width=10","offline=1","hidden=1","is_video=1","excluded=1")){
            var fresh=remember(store,ids);
            sql.execSQL("UPDATE media SET "+change+" WHERE id=1025");
            assertFalse(change,fresh.current(store,ids,()->true));
            sql.execSQL("UPDATE media SET hidden=0,offline=0,is_video=0,excluded=0 WHERE id=1025");
        }
        var finalView=remember(store,ids);
        FileJobs.invalidateLibrary(f.context);
        assertFalse(finalView.current(store,ids,()->true));
    }

    static AssistRecommendationCache.Foreground remember(AssistStore store,List<Long> ids){
        var before=AssistRecommendationCache.reviewRevision(store);
        var rows=store.index.reviewMedia(ids);
        var snapshot=AssistRecommendationCache.sessionSnapshot(store,rows);
        return AssistRecommendationCache.Foreground.capture(store,ids,before,snapshot,snapshot.key());
    }

    @Test public void fiftyThousandCurrentIdsAndLargeBatches()throws Exception{
        var f=new LibraryDatabaseTest();var ids=BatchIntegrityTest.seed(f,50000);
        var sql=f.db.getWritableDatabase();
        for(AssistEngine engine:AssistEngine.values()){
            var store=new AssistStore(f.db,engine);
            var review=remember(store,ids);
            assertTrue(review.current(store,ids,()->true));
            for(int run=1;run<=3;run++){
                long start=System.nanoTime();
                assertTrue(review.current(store,ids,()->true));
                long light=System.nanoTime();
                var full=store.index.reviewMedia(ids);
                var snapshot=AssistRecommendationCache.sessionSnapshot(store,full);
                assertEquals(review.snapshot().key(),snapshot.key());assertTrue(snapshot.current(store));
                long end=System.nanoTime();
                System.out.println("HOT125 engine="+engine.name()+" n="+ids.size()+" run="+run+
                        " light_us="+(light-start)/1000+" full_us="+(end-light)/1000);
            }
        }
        long tag=f.db.createTag("角色");
        BulkMetadataEdit.tags(f.db,ids,List.of(tag),List.of(),null);
        String stamp=AssistRecommendationCache.revision(sql);
        long start=System.nanoTime();
        BulkMetadataEdit.tags(f.db,ids,List.of(tag),List.of(),null);
        long repeat=System.nanoTime();
        assertEquals(stamp,AssistRecommendationCache.revision(sql));
        var favorite=BulkMetadataEdit.value(f.db,ids,null,true,null);
        long end=System.nanoTime();
        assertEquals(ids,favorite.changed());assertTrue(favorite.complete());
        assertTrue(SelectionUi.allFavorite(f.db,ids));
        assertEquals(50000,f.scalar("SELECT COUNT(*) FROM sidecar_jobs WHERE status='PENDING' AND revision=2"));
        System.out.println("BULK125 n="+ids.size()+" noop_us="+(repeat-start)/1000+
                " favorite_us="+(end-repeat)/1000);
    }
}
