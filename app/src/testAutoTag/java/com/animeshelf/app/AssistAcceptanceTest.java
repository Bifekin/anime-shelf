package com.animeshelf.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class AssistAcceptanceTest {
    private final AssistReviewTest fixture=new AssistReviewTest();
    private AssistStore store;
    private AppDatabase db;
    @Before public void start()throws Exception{
        fixture.setup();
        store=fixture.store;
        db=fixture.db;
    }
    @After public void stop(){fixture.stop();}

    private Models.MediaItem image(String name){
        var image=new Models.MediaItem();
        image.name=name+".jpg";
        image.relativePath="test/";
        image.uri="content://test/"+name;
        image.size=1024;
        image.width=100;
        image.height=100;
        image.dateModified=1;
        return db.getMedia(db.upsertMedia(image));
    }

    private AssistRank.Row linked(String label,String key,int category){
        long tag=db.createTag(label);
        var feature=new AssistRank.Feature(1,key,category);
        store.link(feature.key(),tag);
        return new AssistRank.Row(tag,feature,label);
    }

    private AssistSelectionIndex scope(List<Models.MediaItem> images){
        return new AssistSelectionIndex(images.stream().map(i->i.id).toList(),images);
    }

    @Test public void automaticThresholdUsesOnlyRawPredictionsAndNeverChangesTheLibrary(){
        assertFalse(AssistAcceptance.passes(203,80));
        assertTrue(AssistAcceptance.passes(204,80));
        assertFalse(AssistAcceptance.passes(242,95));
        assertTrue(AssistAcceptance.passes(243,95));
        var a=image("a");var b=image("b");var c=image("c");
        var d=image("d");var outside=image("outside");
        var row=linked("蓝天","blue_sky",0);
        row.scores.add(a.id,271,242,row.feature);
        row.scores.add(b.id,220,243,row.feature);
        row.add(c.id,252);
        row.scores.add(d.id,245,245,null);
        row.add(outside.id,255);
        var index=scope(List.of(b,a,c,d));
        var before=AssistAcceptance.prepare(store,index,List.of(row),95,Map.of(),
                Map.of(row.key(),Set.of(c.id)),()->false,n->{});
        assertEquals(1,before.tags());
        assertEquals(1,before.images());
        assertEquals(1,before.links());
        assertEquals(4,before.skipped());
        var choice=before.choices().get(row.key());
        assertEquals(List.of(b),choice.images);
        assertEquals("blue_sky",choice.sources.get(b.id));
        assertTrue(store.tagsFor(b.id,false).isEmpty());
        assertTrue(AssistAcceptance.prepare(store,index,List.of(row),80,before.choices(),Map.of(),
                ()->false,n->{}).choices().isEmpty());
        assertTrue(before.current(store));
        store.link("blue_sky",db.createTag("改映射"));
        assertFalse(before.current(store));
        assertEquals(0,AssistAcceptance.prepare(store,index,List.of(row),80,Map.of(),Map.of(),
                ()->false,n->{}).links());
    }

    @Test public void conflictsStayManualAndCancellationPublishesNothing(){
        var a=image("a");var b=image("b");
        var index=scope(List.of(a,b));
        var first=linked("画师甲","author_a",1);var second=linked("画师乙","author_b",1);
        var ignored=linked("人物","character_a",4);
        first.add(a.id,255);second.add(a.id,250);second.add(b.id,250);ignored.add(b.id,249);
        store.ignore(new AssistStore.Ignore(ignored.tag,null,ignored.title),true);
        var rows=List.of(first,second,ignored);
        AtomicInteger processed=new AtomicInteger();
        assertThrows(CancellationException.class,()->AssistAcceptance.prepare(store,index,rows,95,Map.of(),
                Map.of(),()->processed.get()>0,processed::set));
        assertEquals(1,processed.get());
        var batch=AssistAcceptance.prepare(store,index,rows,95,Map.of(),Map.of(),()->false,n->{});
        assertEquals(2,batch.conflicts());
        assertEquals(1,batch.links());
        assertEquals(List.of(b),batch.choices().get(second.key()).images);
        assertTrue(store.tagsFor(a.id,false).isEmpty());
        assertTrue(store.tagsFor(b.id,false).isEmpty());
    }

    @Test public void stackMajorityCountsOriginalHitsInsideTheSelectionOnly()throws Exception{
        List<Models.MediaItem> members=new ArrayList<>();
        for(int i=0;i<6;i++)members.add(image("frame"+i));
        long stack=new StackRepository(db).group(members.stream().map(i->i.id).toList(),null);
        var row=linked("角色甲","person_a",4);
        for(int i=0;i<4;i++)row.add(members.get(i).id,200);
        var index=scope(members.subList(0,5));
        var extra=members.get(4);
        var r=AssistStackSuggestions.load(store,index,row,row.tag,Set.of());
        assertEquals(List.of(extra),r.eligible());
        assertEquals(List.of(extra),r.majority());
        assertEquals(1,r.majorityStacks());
        assertEquals(4,row.scores.size());
        assertEquals(stack,db.getMedia(extra.id).stackId);
        assertTrue(AssistStackSuggestions.load(store,index,row,row.tag,Set.of(extra.id)).eligible().isEmpty());
        assertTrue(AssistStackSuggestions.load(store,scope(members),row,row.tag,Set.of()).majority().isEmpty());
        assertTrue(AssistStackSuggestions.load(store,scope(List.of(members.get(0),extra)),row,row.tag,Set.of())
                .majority().isEmpty());
        var general=linked("白发","white_hair",0);
        for(int i=0;i<4;i++)general.add(members.get(i).id,240);
        assertTrue(AssistStackSuggestions.load(store,index,general,general.tag,Set.of()).majority().isEmpty());
        db.addTagToMedia(extra.id,row.tag,"MANUAL",1);
        assertTrue(AssistStackSuggestions.load(store,index,row,row.tag,Set.of()).eligible().isEmpty());
    }

    @Test public void hiddenRejectedAndAlreadyAttributedPicturesDoNotLeakIntoStackSuggestions()throws Exception{
        List<Models.MediaItem> group=new ArrayList<>();
        for(int i=0;i<5;i++)group.add(image("frame"+i));
        new StackRepository(db).group(group.stream().map(i->i.id).toList(),null);
        var artist=linked("画师甲","author",1);
        artist.add(group.get(0).id,255);
        artist.add(group.get(1).id,255);
        store.db().execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{group.get(2).id});
        store.db().execSQL("INSERT INTO autotag_excluded(tag_id,media_id) VALUES(?,?)",
                new Object[]{artist.tag,group.get(3).id});
        db.addTagToMedia(group.get(4).id,db.createTag("画师:乙"),"MANUAL",1);
        var result=AssistStackSuggestions.load(store,scope(group),artist,artist.tag,Set.of());
        assertEquals(1,result.conflicts());
        assertTrue(result.eligible().isEmpty());
        assertTrue(result.majority().isEmpty());
    }
}
