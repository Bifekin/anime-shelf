package com.animeshelf.app;

import com.animeshelf.app.AssistRank.Row;
import com.animeshelf.app.AssistStore.Confirmation;
import com.animeshelf.app.Models.MediaItem;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class PersonalDecisionTest {
    final AssistReviewTest f=new AssistReviewTest();
    MediaItem example,both,low,model,extra;
    long target;
    Row row;
    AssistSelectionIndex index;

    @Before public void setup()throws Exception{
        f.setup();
        target=f.db.createTag("晴日");
        f.store.link("blue_sky",target);
        example=f.image("example");
        both=f.image("both","blue_sky=250");
        low=f.image("low","blue_sky=184");
        model=f.image("model","blue_sky=252");
        extra=f.image("extra");
        f.select();
        index=new AssistSelectionIndex(f.images.stream().map(i->i.id).toList(),f.images);
        var feature=new AssistRank.Feature(1,"blue_sky",0);
        row=new Row(target,null,"晴日");
        row.add(example.id,200,-1,null,.98f);
        row.add(both.id,190,-1,null,.91f);
        row.add(both.id,250,250,feature,-1);
        row.add(low.id,184,184,feature,-1);
        row.add(low.id,201,-1,null,.99f);
        row.add(model.id,252,252,feature,-1);
    }
    @After public void stop(){f.stop();}

    private Confirmation stage(int source,boolean shortcut){
        var scope=row.filtered(source);
        return AssistAcceptance.prepare(f.store,index,List.of(scope),95,Map.of(),Map.of(),
                ()->false,n->{},shortcut,source).choices().get(row.key());
    }

    @Test public void shortcutAndConfidenceAreIndependent(){
        assertEquals(4,row.scores.size());
        assertEquals(3,row.scores.rawCount());
        assertEquals((250+184+252)/3d,row.scores.rawMean(),.01);
        assertEquals("模型 3 · 个性化 3 · 重合 2 · 共 4 张",AssistReviewPane.sourceSummary(row));
        var high=stage(0,false);
        assertEquals(List.of(both,model),high.images);
        assertEquals(Confirmation.HIGH,high.decision(0));
        assertEquals(List.of(both),stage(2,false).images);
        assertEquals(List.of(both,low,model),stage(1,true).images);
        var full=stage(0,true);
        assertEquals(List.of(example,both,low,model),full.images);
        assertNull(full.source(example.id));
        assertEquals(1,AssistBatchPresenter.outsideSource(List.of(full),List.of(row.filtered(2))));
        assertEquals(1,AssistBatchPresenter.outsideSource(List.of(full),List.of(row.filtered(1))));
        assertEquals(0,AssistBatchPresenter.outsideSource(List.of(full),List.of(row)));
        assertEquals("blue_sky",full.source(both.id));
        var personal=stage(2,true);
        assertEquals(List.of(example,both,low),personal.images);
        assertTrue(personal.sources.isEmpty());
        for(int i=0;i<3;i++)assertEquals(Confirmation.PERSONAL,personal.decision(i));
        assertTrue(f.store.tagsFor(example.id,false).isEmpty());
    }

    @Test public void restoredDecisionDoesNotChangeEvidenceWhenMappingChanges()throws Exception{
        String session=UUID.randomUUID().toString();
        Confirmation first=stage(0,true);
        AssistReviewDraft.save(f.context,session,f.selection,f.store.engine,Map.of(row.key(),first));
        var loaded=AssistReviewDraft.read(f.context,session,f.selection,f.store,f.images);
        assertEquals(Confirmation.PERSONAL,loaded.get(row.key()).decision(0));
        assertEquals(Confirmation.REVIEW,loaded.get(row.key()).decision(1));
        long next=f.db.createTag("新目标");
        f.store.link("blue_sky",next);
        var changes=AssistWorkflow.mappingChanges(loaded,Map.of("blue_sky",next),()->false);
        assertEquals(1,changes.size());
        var kept=changes.get(0).remaining();
        assertEquals(List.of(example),kept.images);
        assertEquals(Confirmation.PERSONAL,kept.decision(0));
        var approved=f.store.preview(List.of(kept),Set.of());
        assertEquals(1,approved.total());
        f.store.apply(approved,session,null);
        assertTrue(f.store.tagsFor(example.id,false).contains(target));
        assertTrue(f.store.tagsFor(both.id,false).isEmpty());
        assertEquals(1,f.store.undo(f.store.lastBatch(session),session));
        assertTrue(f.store.tagsFor(example.id,false).isEmpty());
    }

    @Test public void personalApprovalDoesNotSurviveReclassificationAsCharacter()throws Exception{
        var personal=stage(2,true);
        var approved=f.store.preview(List.of(personal),Set.of());
        assertEquals(3,approved.total());
        TagGroups groups=new TagGroups(f.db);
        groups.add(groups.create("角色"),target);
        assertEquals(0,f.store.preview(List.of(personal),Set.of()).total());
        assertThrows(IllegalStateException.class,()->f.store.apply(approved,"expired",null));
        assertTrue(f.store.tagsFor(example.id,false).isEmpty());
    }

    @Test public void pureExamplesRequireManualApprovalAndStayWithinScope(){
        Row only=new Row(target,null,"晴日");
        only.add(example.id,205,-1,null,1);
        only.add(low.id,188,-1,null,.92f);
        only.add(extra.id,140,-1,null,-1);
        var outside=new MediaItem();outside.id=99999;
        only.add(outside.id,205,-1,null,1);
        for(boolean shortcut:List.of(false,true)){
            var p=AssistAcceptance.prepare(f.store,index,List.of(only),0,Map.of(),
                    Map.of(only.key(),Set.of(low.id)),()->false,n->{},shortcut,2);
            assertEquals(shortcut?1:0,p.links());
            if(shortcut)assertEquals(List.of(example),p.choices().get(only.key()).images);
        }
    }

    @Test public void switchingSourceRetainsManualDecisionsWithoutAddingHiddenSelections(){
        var choice=new AssistCheckSelection();
        var personal=row.filtered(2);
        choice.seed(List.of(example,both,low),personal,null,Set.of(),2);
        choice.toggle(both.id,false);
        choice.toggle(example.id,true);
        choice.seed(List.of(both,low,model),row.filtered(1),null,Set.of(),1);
        assertEquals(Set.of(low.id,model.id),choice.selected);
        choice.seed(List.of(example,both,low),personal,null,Set.of(),2);
        assertEquals(Set.of(example.id,low.id),choice.selected);
        var old=stage(1,true);
        var remaining=AssistBatchPresenter.remaining(Map.of(row.key(),stage(0,true)),List.of(old));
        assertEquals(List.of(example),remaining.get(row.key()).images);
        assertEquals(Confirmation.PERSONAL,remaining.get(row.key()).decision(0));
    }
}
