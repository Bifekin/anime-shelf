package com.animeshelf.app;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class RangeSelectionTest {
    final List<Long> ids=Arrays.asList(10L,20L,30L,40L,50L,60L);
    static Set<Long> set(Long...ids){return new HashSet<>(Arrays.asList(ids));}
    @Test public void draggingAcrossRowsSelectsTheFullIntervalAndPreservesEarlierChoices(){
        RangeSelection<Long> r=new RangeSelection<>(ids,set(60L),0,true);assertEquals(set(10L,20L,30L,40L,50L,60L),r.at(4));
    }
    @Test public void reversingFingerShrinksOnlyTheGestureRange(){
        RangeSelection<Long> r=new RangeSelection<>(ids,set(60L),0,true);r.at(4);assertEquals(set(10L,20L,60L),r.at(1));
    }
    @Test public void reverseDirectionCanDeselectARangeWithoutRemovingOutsideSelection(){
        RangeSelection<Long> r=new RangeSelection<>(ids,set(10L,20L,30L,40L,50L,60L),4,false);assertEquals(set(10L,60L),r.at(1));assertEquals(set(10L,20L,30L,40L,60L),r.at(4));
    }
    @Test public void newlyLoadedPagesJoinTheSameRangeAndMissingAnchorsDoNotSelectUnrelatedItems(){
        RangeSelection<Long> r=new RangeSelection<>(ids.subList(0,3),set(99L),1,true);r.extend(ids);assertEquals(set(20L,30L,40L,50L,60L,99L),r.at(5));r.extend(Collections.singletonList(100L));assertEquals(set(99L),r.at(0));
    }
}
