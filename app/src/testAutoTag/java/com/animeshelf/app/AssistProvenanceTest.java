package com.animeshelf.app;

import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.hidden.HiddenRepository;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class AssistProvenanceTest {
    private final AssistReviewTest f=new AssistReviewTest();
    private AssistStore store;
    private long sky;
    @Before public void setup()throws Exception{
        f.setup();
        store=f.store;
        sky=f.db.createTag("天空");
        store.link("blue_sky",sky);
    }
    @After public void teardown(){f.stop();}

    private AssistStore.Confirmation sky(Models.MediaItem item){
        return new AssistStore.Confirmation(sky,null,"天空",List.of(item),false,Map.of(item.id,"blue_sky"));
    }

    @Test public void mixedScoresPreserveOrderSourcesAndUnscoredRows(){
        var primary=new AssistRank.Feature(1,"blue_sky",0);
        var other=new AssistRank.Feature(2,"cloud",0);
        var row=new AssistRank.Row(sky,primary,"天空");
        row.add(4,200);
        row.add(8,194);
        row.scores.add(2,261,239,other);
        row.scores.add(8,220,201,primary);
        row.scores.add(8,211,192,other);
        assertEquals(3,row.scores.size());
        assertEquals(2,row.scores.idAt(0));
        assertEquals("cloud",row.scores.sourceAt(0));
        assertEquals(239,row.scores.rawScore(2));
        assertEquals(200,row.scores.rawScore(4));
        assertEquals(201,row.scores.rawScore(8));
        assertEquals("blue_sky",row.scores.source(8));
        assertEquals(681d/3,row.scores.mean(),.00001);
        assertEquals(640d/3,row.scores.rawMean(),.00001);
        var legacy=new AssistRank.Row(sky,primary,"天空");
        legacy.add(2,280);
        legacy.scores.add(1,270,247,primary);
        assertEquals(-1,legacy.scores.rawScore(2));
        assertEquals(247,legacy.scores.rawMean(),0);
        assertNull(row.scores.source(9));
        assertEquals(-1,row.scores.rawScore(9));
        for(var feature:new AssistRank.Feature[]{null,AssistRank.R18}){
            var unrated=new AssistRank.Row(0,feature,"未分配模型分数");
            unrated.add(5,210);
            assertEquals(-1,unrated.scores.rawScore(5));
            assertEquals(-1,unrated.scores.rawMean(),0);
        }
    }

    @Test public void warmSummaryRetainsRawScoresAndAliasesAcrossParallelPages()throws Exception{
        store.link("cloud",sky);
        var example=f.image("example","blue_sky=250");
        f.db.addTagToMedia(example.id,sky,"MANUAL",1);
        var a=f.image("a","blue_sky=250");
        store.db().execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<1024)"
                +" INSERT INTO media(uri,name) SELECT 'content://cache/'||n,'filler-'||n FROM seq");
        var b=f.image("b","cloud=250");
        var c=f.image("c","blue_sky=230");
        var items=f.db.rawMedia("SELECT * FROM media ORDER BY id",null);
        var vocabulary=AssistRank.load(f.context);
        for(int round=0;round<2;round++){
            var reads=new AtomicInteger();
            var scope=AssistRecommendationCache.snapshot(store,items);
            var loaded=AssistRecommendationCache.load(f.context,store,vocabulary,items,scope,
                    ()->false,null,count->reads.incrementAndGet());
            assertEquals(round==0,reads.get()>0);
            var scores=loaded.result().known.stream().filter(row->row.tag==sky).findFirst().orElseThrow().scores;
            assertEquals("cloud",scores.source(b.id));
            assertEquals("blue_sky",scores.source(a.id));
            assertEquals(250,scores.rawScore(a.id));
            assertTrue(scores.get(a.id)>255);
            assertEquals(230,scores.rawScore(c.id));
            assertEquals(730d/3,scores.rawMean(),.00001);
            assertTrue(scores.get(c.id)>=243);
            assertTrue(scores.rawScore(c.id)<243);
        }
    }

    @Test public void changedSourceRejectsApprovedWriteWithoutClearingOtherSources()throws Exception{
        var a=f.image("a");
        var b=f.image("b");
        long other=f.db.createTag("其他");
        store.link("cloud",sky);
        var decision=new AssistStore.Confirmation(sky,null,"天空",List.of(a,b),false,
                Map.of(a.id,"blue_sky",b.id,"cloud"));
        var approved=store.preview(List.of(decision),Set.of());
        assertEquals(2,approved.total());
        store.link("cloud",other);
        assertThrows(IllegalStateException.class,()->store.apply(approved,"session",null));
        assertTrue(store.tagsFor(a.id,false).isEmpty());
        assertTrue(store.tagsFor(b.id,false).isEmpty());
        var reduced=store.previewBatch(List.of(decision,sky(a)),Set.of());
        assertEquals(1,reduced.total());
        assertEquals(2,reduced.skipped());
        assertEquals(Map.of(a.id,"blue_sky"),reduced.decisions().get(0).sources);
        store.ignore(new AssistStore.Ignore(0,"blue_sky","蓝天"),true);
        assertThrows(IllegalStateException.class,()->store.apply(reduced,"session",null));
        assertTrue(store.previewBatch(List.of(decision),Set.of()).decisions().isEmpty());
    }

    @Test public void normalizedAliasAndTargetIgnoreRecheckedInTransaction()throws Exception{
        var photo=f.image("sample");
        store.unmapFeature("blue_sky");
        store.db().execSQL("INSERT INTO tag_aliases(alias,tag_id) VALUES('Blue Sky',?)",new Object[]{sky});
        var decisions=List.of(sky(photo));
        var approved=store.preview(decisions,Set.of());
        assertEquals(1,approved.total());
        store.db().execSQL("DELETE FROM tag_aliases WHERE alias='Blue Sky'");
        assertThrows(IllegalStateException.class,()->store.apply(approved,"session",null));
        store.link("blue_sky",sky);
        store.ignore(new AssistStore.Ignore(sky,null,"天空"),true);
        assertThrows(IllegalStateException.class,()->store.apply(approved,"session",null));
        assertEquals(0,store.preview(decisions,Set.of()).total());
    }

    @Test public void artistConflictLeavesNeitherWinnerRegardlessOfOrder()throws Exception{
        var a=f.image("one");
        var b=f.image("two");
        long first=f.db.createTag("画师：甲"),second=f.db.createTag("画师：乙");
        store.link("artist:kantoku",first);
        store.link("artist:wlop",second);
        var one=new AssistStore.Confirmation(first,"artist:kantoku","画师：甲",List.of(a,b),false,
                Map.of(a.id,"artist:kantoku",b.id,"artist:kantoku"));
        var two=new AssistStore.Confirmation(second,"artist:wlop","画师：乙",List.of(a),false,
                Map.of(a.id,"artist:wlop"));
        for(var choices:List.of(List.of(one,two),List.of(two,one))){
            var preview=store.previewBatch(choices,Set.of());
            assertEquals(2,preview.conflicts());
            assertEquals(1,preview.total());
            assertEquals(List.of(b),preview.decisions().get(0).images);
        }
        assertEquals(1,store.apply(store.previewBatch(List.of(one,two),Set.of()),"session",null));
        assertEquals(Set.of(first),store.tagsFor(b.id,false));
        assertTrue(store.tagsFor(a.id,false).isEmpty());
    }

    @Test public void manualAdditionsRemainManualAndChangingAnApprovedIdentityRollsBack()throws Exception{
        var a=f.image("a");
        var b=f.image("b");
        var decision=new AssistStore.Confirmation(sky,null,"天空",List.of(a,b),false,Map.of(a.id,"blue_sky"));
        assertEquals(1,store.previewBatch(List.of(decision),Set.of()).total());
        var approved=store.preview(List.of(decision),Set.of());
        assertEquals(2,approved.total());
        long id=a.id;
        a.id=b.id;
        assertThrows(IllegalStateException.class,()->store.apply(approved,"session",null));
        a.id=id;
        assertTrue(store.tagsFor(a.id,false).isEmpty());
        assertTrue(store.tagsFor(b.id,false).isEmpty());
        assertEquals(2,store.apply(approved,"session",null));
        assertEquals(2,store.preview(List.of(decision),Set.of()).existing());
        assertEquals(2,store.undo(store.lastBatch("session"),"session"));
    }

    @Test public void rejectionAndRestoreReportOnlyChangedCurrentImages()throws Exception{
        var a=f.image("a");
        var b=f.image("b");
        var photos=List.of(a,b);
        store.db().execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id=?",new Object[]{b.id});
        for(long tag:new long[]{sky,0L}){
            assertEquals(Set.of(a.id),store.reject("blue_sky",tag,photos,false));
            assertTrue(store.reject("blue_sky",tag,photos,false).isEmpty());
            assertEquals(Set.of(a.id),store.reject("blue_sky",tag,photos,true));
            assertTrue(store.reject("blue_sky",tag,photos,true).isEmpty());
        }
    }

    @Test public void hiddenRemainExcludedOnBulkAcceptAndCancellationLeavesNoWrite()throws Exception{
        boolean wasVisible=HiddenPrefs.showHiddenInApp();
        try{
            if(!wasVisible)HiddenRepository.toggleInAppVisibility();
            var item=f.image("private");
            store.db().execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{item.id});
            var choices=List.of(sky(item));
            assertEquals(0,store.previewBatch(choices,Set.of()).total());
            assertThrows(CancellationException.class,()->store.previewBatch(choices,Set.of(),()->true));
            assertTrue(store.tagsFor(item.id,false).isEmpty());
        }finally{
            if(HiddenPrefs.showHiddenInApp()!=wasVisible)HiddenRepository.toggleInAppVisibility();
        }
    }
}
