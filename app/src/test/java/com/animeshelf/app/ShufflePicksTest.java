package com.animeshelf.app;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import com.animeshelf.app.ShuffleGridWindow.Expansion;
import com.animeshelf.app.ShuffleGridWindow.Layout;

/** The range index is independent of viewports, window sizes and column counts. */
public class ShufflePicksTest {
    private static ShuffleOrder order(int n,int stacked,boolean independent){
        long[] ids=new long[n],stacks=new long[n];
        for(int i=0;i<n;i++){ids[i]=i+1;stacks[i]=i<stacked?10:0;}
        var order=new ShuffleOrder(ids,stacks,independent,new Random(347),new long[0],new long[0],()->{});
        order.indexPositions(()->{});
        return order;
    }
    private static Models.MediaItem row(Layout layout,int pos){
        var item=new Models.MediaItem();
        item.id=layout.id(pos);
        item.uri="content://preview/"+item.id;
        item.stackId=layout.order.stack(layout.outer(pos));
        return item;
    }
    @Test public void allFollowsTheActualProjectionAndNotTheScrollbarCount(){
        for(int n:new int[]{2,384,480,481,50_000}){
            var order=order(n+4,n,false);
            var folded=new Layout(order,Expansion.NONE);
            var picks=new ShufflePicks();
            picks.all(folded,null,List.of());
            assertEquals(5,picks.size());
            assertTrue(picks.hasFolded());
            assertFalse(picks.whole());
            var cards=picks.snapshot();
            assertEquals(1,cards.stream().filter(id->id<=n).count());
            picks.whole(true);
            assertEquals(n+4,picks.expandedSize());
            assertEquals(n+4,new HashSet<>(picks.snapshot()).size());
            assertEquals(5,cards.size());
            var expanded=new Layout(order,new Expansion(10,1,n>ShuffleGridWindow.INLINE));
            picks.all(expanded,null,List.of());
            assertFalse(picks.whole());
            assertFalse(picks.hasFolded());
            assertEquals(n<=480?n+4:n,picks.size());
            assertEquals(picks.size(),new HashSet<>(picks.snapshot()).size());
            for(int i=0;i<expanded.size;i++)assertTrue(picks.containsKey(expanded.id(i)));
        }
    }
    @Test public void longRangeRestoresPreviousChecksWhenPinningAndReversingDirection(){
        var layout=new Layout(order(100_000,0,false),Expansion.NONE);
        var picks=new ShufflePicks();
        assertTrue(picks.toggle(layout,null,row(layout,5)));
        assertTrue(picks.toggle(layout,null,row(layout,400)));
        assertTrue(picks.begin(layout,null,layout.id(400),row(layout,700)));
        assertTrue(picks.extend(layout.id(700)));
        assertEquals(302,picks.size());
        assertTrue(picks.extend(layout.id(99_999)));
        assertEquals(99601,picks.size());
        var captured=picks.snapshot();
        assertTrue(picks.extend(layout.id(2)));
        assertEquals(399,picks.size());
        assertFalse(picks.containsKey(layout.id(701)));
        assertTrue(picks.containsKey(layout.id(5)));
        assertTrue(picks.extend(layout.id(400)));
        picks.finish(List.of());
        assertEquals(List.of(layout.id(5),layout.id(400)),picks.snapshot());
        assertEquals(99601,captured.size());
        assertEquals(layout.id(99_999),captured.get(captured.size()-1).longValue());
        assertTrue(picks.identities().size()<=3);
    }
    @Test public void clearingAndRestoringARangeCannotTransferChecksToReplacementCovers(){
        var order=order(900,6,false);
        var layout=new Layout(order,Expansion.NONE);
        var picks=new ShufflePicks();
        picks.all(layout,null,List.of());
        assertTrue(picks.begin(layout,null,0,row(layout,0)));
        assertTrue(picks.extend(layout.id(0)));
        assertTrue(picks.extend(layout.id(500)));
        assertEquals(layout.size-501,picks.size());
        assertTrue(picks.extend(layout.id(100)));
        assertEquals(layout.size-101,picks.size());
        picks.finish(List.of());
        var cover=order.gridId(order.position(1));
        picks.clear();
        assertTrue(picks.toggle(layout,null,row(layout,order.position(cover))));
        var changed=order.without(Set.of(cover),order.position(cover),()->{});
        var replacement=changed.gridId(changed.focus());
        assertNotEquals(cover,replacement);
        assertFalse(picks.containsKey(replacement));
        assertEquals(List.of(cover),picks.snapshot());
    }
    @Test public void independentCardsAndLargeAllSelectionKeepStableIdsWithoutPerRowObjects(){
        var order=order(100_000,50_000,true);
        order.choose(order.position(1),2);
        var layout=new Layout(order,Expansion.NONE);
        for(int n:new int[]{1,200,1000,10_000,100_000}){
            var picks=new ShufflePicks();
            long start=System.nanoTime();
            if(n==layout.size)picks.all(layout,null,List.of());
            else{
                assertTrue(picks.begin(layout,null,0,row(layout,0)));
                assertTrue(picks.extend(layout.id(n-1)));
                picks.finish(List.of());
            }
            var frozen=picks.snapshot();
            long micros=(System.nanoTime()-start)/1000;
            assertEquals(n,frozen.size());
            assertTrue(picks.identities().size()<=1);
            assertFalse(picks.hasFolded());
            picks.clear();
            for(int i=0;i<n;i++)assertEquals(layout.id(i),frozen.get(i).longValue());
            System.out.println("SHUFFLE selection count="+n+" snapshotUs="+micros);
        }
    }
}
