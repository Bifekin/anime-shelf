package com.animeshelf.app;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class AssistReviewRulesTest {
    private final AssistRank.Row row=new AssistRank.Row(10,new AssistRank.Feature(1,"blue_sky",0),"蓝天");

    private List<Models.MediaItem> images(int n){
        List<Models.MediaItem> items=new ArrayList<>();
        for(int i=0;i<n;i++){
            Models.MediaItem image=new Models.MediaItem();
            image.id=10_000_000_000L+13L*i;
            items.add(image);
            row.add(image.id,i<60?203:243);
        }
        return items;
    }

    @Test public void lowScoreCheckChangesOnlyExplicitPicksAndThresholdPreservesThem(){
        var images=images(1000);
        var choice=new AssistCheckSelection();
        choice.seed(images,row,null,null);
        choice.below=80;
        var low=images.stream().filter(m->choice.matches(m,row,Set.of())).toList();
        assertEquals(60,low.size());
        for(var m:low.subList(0,8))choice.toggle(m.id,false);
        assertEquals(992,choice.selected.size());
        choice.all(low,false);
        assertEquals(940,choice.selected.size());
        choice.undo();
        assertEquals(992,choice.selected.size());
        choice.toggle(images.get(999).id,false);
        choice.toggle(images.get(0).id,true);
        choice.high(images,row,95);
        assertTrue(choice.selected.contains(images.get(0).id));
        assertFalse(choice.selected.contains(images.get(999).id));
        assertEquals(940,choice.selected.size());
        assertFalse(AssistCheckSelection.meets(242,95));
        assertTrue(AssistCheckSelection.meets(243,95));
        assertFalse(AssistCheckSelection.meets(-1,80));
    }

    @Test public void samplingKeepsAllLowAndAtMostTwelveDistinctHighWithoutMutatingSelection(){
        var images=images(1000);
        var choice=new AssistCheckSelection();
        choice.seed(images,row,null,null);
        choice.sample=1;
        choice.sample(images,row);
        var sample=images.stream().filter(m->choice.matches(m,row,Set.of())).toList();
        assertEquals(72,sample.size());
        assertTrue(sample.containsAll(images.subList(0,60)));
        choice.toggle(sample.get(68).id,false);
        choice.sample++;
        choice.sample(images,row);
        assertEquals(999,choice.selected.size());
        assertEquals(Set.of(sample.get(68).id),choice.excluded);
        choice.filter=AssistCheckSelection.SELECTED;
        assertFalse(choice.matches(sample.get(68),row,Set.of()));
    }
    @Test public void draftAndManualAdditionsAreNotReplacedByDefaults(){
        var items=images(150);
        Models.MediaItem extra=new Models.MediaItem();extra.id=55;items.add(extra);
        var selected=List.of(items.get(62),extra);
        var previous=new AssistStore.Confirmation(10,null,row.title,selected,false);
        var choice=new AssistCheckSelection();
        choice.seed(items,row,previous,null);
        assertTrue(choice.manualRemovals.isEmpty());
        choice.high(items,row,80);
        assertEquals(Set.of(extra.id,items.get(62).id),choice.selected);
        choice.reset(items,row);
        assertEquals(150,choice.selected.size());
        assertFalse(choice.selected.contains(extra.id));
        choice.undo();
        assertEquals(Set.of(extra.id,items.get(62).id),choice.selected);
    }

    @Test public void onlyExplicitRemovalsMayBeOfferedAsNegativeExamples(){
        var items=images(100);
        var choice=new AssistCheckSelection();
        var draft=new AssistStore.Confirmation(10,null,row.title,items.subList(60,100),false);
        choice.seed(items,row,draft,null);
        assertEquals(60,choice.excluded.size());
        assertTrue(choice.manualRemovals.isEmpty());
        choice.high(items,row,95);
        choice.undo();
        assertFalse(choice.manual);
        long id=items.get(70).id;
        choice.toggle(id,false);
        assertEquals(Set.of(id),choice.manualRemovals);
        choice.all(items,false);
        assertTrue(choice.manualRemovals.isEmpty());
        choice.undo();
        assertEquals(Set.of(id),choice.manualRemovals);
        choice.toggle(id,true);
        assertTrue(choice.manualRemovals.isEmpty());
        choice.seed(items,row,draft,Set.of(items.get(82).id));
        assertTrue(choice.manualRemovals.isEmpty());
        assertFalse(choice.selected.contains(items.get(82).id));
    }

    @Test public void reselectOverridesOnlyThePriorExclusionThatWasReconsidered(){
        var items=images(3);
        var choice=new AssistCheckSelection();
        long edited=items.get(0).id,later=items.get(1).id;
        choice.seed(items,row,null,Set.of(edited));
        assertFalse(choice.selected.contains(edited));
        choice.toggle(edited,true);
        choice.all(items,false);
        choice.undo();
        choice.seed(items,row,null,Set.of(edited,later));
        assertEquals(Set.of(edited,items.get(2).id),choice.selected);
        assertEquals(Set.of(later),choice.excluded);
        choice.all(items,false);
        choice.toggle(edited,true);
        choice.seed(items,row,null,Set.of(edited,later));
        assertEquals(Set.of(edited),choice.selected);
        choice.seed(items.subList(1,3),row,null,Set.of(edited,later));
        assertTrue(choice.selected.isEmpty());
    }
}
