package com.animeshelf.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import com.animeshelf.app.MappingIndex.Query;
import com.animeshelf.app.MappingIndex.Word;
import com.animeshelf.app.MappingStore.Change;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Isolated word, target and range checks. Timings are host-side queries, not frame times. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class MappingIndexTest {
    private final AssistReviewTest f=new AssistReviewTest();
    private MappingStore store;

    @Before public void setup()throws Exception{
        f.setup();
        store=new MappingStore(f.store);
    }

    @After public void stop(){f.stop();}

    private Query query(String text,int source){return new Query(text,0,source,false,false,"feature",true);}

    @Test public void matchingOnlyTwoTermsNeverExpandsToTheOtherSix(){
        long group=f.db.createTag("个人偏好");
        f.db.getWritableDatabase().execSQL("INSERT INTO tag_aliases VALUES('my_favorites',?)",new Object[]{group});
        for(String name:List.of("high_ponytail","side_ponytail","cloud","blue_sky","sky","night","long_hair","old_key"))
            f.store.map(name,group);
        f.store.ignore(new AssistStore.Ignore(0,"blue_sky","蓝天"),true);
        var before=store.snapshot();
        var index=new MappingIndex(f.context,f.store,before);
        var matches=index.groups(query("PONYTAIL",1),()->false);
        assertEquals(1,matches.size());
        assertEquals(8,matches.get(0).total());
        var picked=matches.get(0).words();
        assertEquals(List.of("high_ponytail","side_ponytail"),picked.stream().map(Word::key).toList());
        assertEquals(8,index.manual(group).size());
        assertEquals(8,index.groups(query("my favorites",1),()->false).get(0).words().size());
        assertEquals(4,index.word("old_key").type());
        assertTrue(index.groups(query("旧标签",1),()->false).isEmpty());
        assertEquals(1,index.groups(new Query("",1,1,true,true,"count",false),()->false).get(0).words().size());
        assertEquals("blue_sky",index.groups(query("蓝天",1),()->false).get(0).words().get(0).key());
        var removed=store.save(picked.stream().map(w->new Change(w.key(),before.link(w.key()),null)).toList(),null);
        var updated=new MappingIndex(index,removed.snapshot());
        assertEquals(6,updated.manual(group).size());
        assertEquals(8,index.manual(group).size());
        assertTrue(updated.groups(query("ponytail",1),()->false).isEmpty());
        assertEquals(6,f.store.mappings().size());
        assertSame(index.word("old_key"),updated.word("old_key"));
    }

    @Test public void inferredMatchesAndManualOverridesRemainSeparateAcrossEdits(){
        long id=f.db.createTag("blue sky");
        long other=f.db.createTag("景色");
        long role=f.db.createTag("角色");
        f.store.map("character:remilia_scarlet",role);
        f.store.map("artist:dairi",f.db.createTag("画师"));
        var before=store.snapshot();
        var index=new MappingIndex(f.context,f.store,before);
        var inferred=index.words(query("blue sky",2),()->false);
        assertEquals(1,inferred.size());
        assertEquals(id,index.groups(query("blue_sky",2),()->false).get(0).tag().id());
        assertEquals("character:remilia_scarlet",index.words(query("character:remilia scarlet",1),()->false).get(0).key());
        assertEquals("artist:dairi",index.words(new Query("",3,1,false,false,"tag",false),()->false).get(0).key());
        assertEquals("remilia scarlet",index.words(query("蕾米莉亚·斯卡雷特",1),()->false).get(0).label());
        assertEquals(0,index.manual(id).size());
        var result=store.save(List.of(new Change("blue_sky",before.link("blue_sky"),before.tags.get(other))),null);
        var next=new MappingIndex(index,result.snapshot());
        assertTrue(next.words(query("blue sky",2),()->false).isEmpty());
        assertEquals(other,next.groups(query("blue_sky",0),()->false).get(0).tag().id());
        assertTrue(next.words(query("blue sky",4),()->false).stream().noneMatch(w->w.key().equals("blue_sky")));
        var undo=store.save(result.undo(),null);
        var reverted=new MappingIndex(next,undo.snapshot());
        assertEquals(inferred,reverted.words(query("blue_sky",2),()->false));
        assertSame(inferred.get(0),reverted.word("blue_sky"));
    }

    @Test public void targetSuggestionsDoNotCreateLinksAndReservedNamesDoNotAppear(){
        long exact=f.db.createTag("blue sky");
        long translated=f.db.createTag("蓝天");
        long alias=f.db.createTag("A");
        f.db.getWritableDatabase().execSQL("INSERT INTO tag_aliases VALUES('blue_sky',?)",new Object[]{alias});
        f.db.createTag("R-18");
        var index=new MappingIndex(f.context,f.store,store.snapshot());
        var selected=List.of(new Word("blue_sky","blue sky","蓝天",1));
        var suggestions=index.targets("",selected,()->false);
        assertEquals(List.of(exact,translated,alias),suggestions.stream().map(MappingStore.Target::id).toList());
        assertEquals(2,index.targets("Blue_sky",selected,()->false).size());
        assertTrue(f.store.mappings().isEmpty());
    }

    @Test public void tenThousandSyntheticLinksPreserveTheTwoThousandWordGroupsExactRange(){
        var sql=f.db.getWritableDatabase();
        String series=" WITH RECURSIVE seq(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM seq WHERE i<10000) ";
        sql.beginTransactionNonExclusive();
        try{
            sql.execSQL("INSERT INTO tags(id,name)"+series+"SELECT 100000+i,printf('目标 %05d',i) FROM seq");
            sql.execSQL("INSERT INTO assist_mapping(feature,tag_id)"+series+
                    "SELECT printf('synthetic_%05d',i),100000+max(1,i-1999) FROM seq");
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        var snapshot=store.snapshot();
        assertEquals(10000,snapshot.explicit.size());
        long start=System.nanoTime();
        var index=new MappingIndex(f.context,f.store,snapshot);
        var groups=index.groups(new Query("",0,1,false,false,"tag",true),()->false);
        long build=(System.nanoTime()-start)/1000;
        assertEquals(8001,groups.size());
        assertEquals(2000,groups.get(0).total());
        assertEquals(2000,index.manual(100001).size());
        assertEquals(10000,groups.stream().mapToInt(g->g.words().size()).sum());
        assertEquals(2000,index.groups(query("目标 00001",1),()->false).get(0).words().size());
        assertEquals(100001L,index.groups(new Query("",0,1,false,false,"count",false),()->false).get(0).tag().id());
        assertEquals(1,index.groups(new Query("",0,1,true,false,"tag",true),()->false).size());
        var narrow=new Query("synthetic_0001",0,1,false,false,"tag",true);
        long[] filterUs=new long[3];
        for(int round=-1;round<3;round++){
            long a=System.nanoTime();
            var result=index.groups(narrow,()->false);
            if(round>=0)filterUs[round]=(System.nanoTime()-a)/1000;
            assertEquals(1,result.size());
            assertEquals(2000,result.get(0).total());
            assertEquals(10,result.get(0).words().size());
            assertEquals("synthetic_00010",result.get(0).words().get(0).key());
        }
        System.out.println("MAPPING_INDEX synthetic=10000 groups=8001 dense=2000 hits=10 manualBuildUs="+
                build+" filteredUs="+Arrays.toString(filterUs));
    }

    @Test public void uncappedRealVocabularyAndWarmQueries()throws Exception{
        var index=new MappingIndex(f.context,f.store,store.snapshot());
        assertTrue(index.available());
        AtomicInteger calls=new AtomicInteger();
        assertTrue(index.words(query("hair",0),()->calls.incrementAndGet()>300).isEmpty());
        long start=System.nanoTime();
        var all=index.words(query("",0),()->false);
        long build=(System.nanoTime()-start)/1000;
        assertEquals(91664,all.size());
        assertEquals(21746,all.stream().filter(w->w.type()==1).count());
        assertEquals(31471,all.stream().filter(w->w.type()==2).count());
        assertEquals(38447,all.stream().filter(w->w.type()==3).count());
        assertEquals(91664,all.stream().map(Word::key).distinct().count());
        assertEquals(all.get(0),index.words(new Query("",0,0,false,false,"feature",false),()->false).get(all.size()-1));
        // Reproduce the 3.2.1 picker label construction on the same entries; avoid UI timing claims.
        long[] oldUs=new long[3],warmUs=new long[3];
        int hits=0;
        for(int round=-1;round<3;round++){
            long a=System.nanoTime();
            List<Word> baseline=new ArrayList<>();
            for(var word:all){
                String label=word.label().equals(word.key())?word.label():word.label()+" · "+word.key();
                if(!word.translation().isEmpty())label+=" · "+word.translation();
                if(label.toLowerCase(Locale.ROOT).contains("hair"))baseline.add(word);
            }
            long b=System.nanoTime();
            var result=index.words(query("hair",0),()->false);
            long c=System.nanoTime();
            assertEquals(baseline,result);
            hits=result.size();
            if(round>=0){oldUs[round]=(b-a)/1000;warmUs[round]=(c-b)/1000;}
        }
        assertTrue(hits>200);
        System.out.println("MAPPING_INDEX vocabulary="+all.size()+" hair="+hits+" buildUs="+build+
                " oldLabelFilterUs="+Arrays.toString(oldUs)+" indexedFilterUs="+Arrays.toString(warmUs));
    }
}
