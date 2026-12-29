package com.animeshelf.app;

import org.junit.Test;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CancellationException;
import static org.junit.Assert.*;

public class ShuffleOrderTest {
    private static final long[] NONE=new long[0];
    private static final Runnable CHECK=()->{};
    private static ShuffleOrder order(long[] ids,long[] stacks,boolean independent) {
        return new ShuffleOrder(ids,stacks,independent,new Random(343),NONE,NONE,CHECK);
    }
    private static long[] range(int size) {
        long[] ids=new long[size];
        Arrays.setAll(ids,i->i+1L);
        return ids;
    }
    private static Set<Long> positions(ShuffleOrder order) {
        Set<Long> seen=new HashSet<>();
        for (int i=0;i<order.size();i++) {
            long id=order.stack(i)==0 ? order.representative(i) : -order.stack(i);
            assertTrue(seen.add(id));
            assertTrue(order.memberIndex(i,order.ids()[i])>=0);
        }
        return seen;
    }

    @Test public void hugeExpansionTracksEachMemberWithoutGrowingTheOuterOrder() {
        for(int n:new int[]{480,481,50_000}){
            long[] ids=range(n+2),keys=new long[n+2];
            Arrays.fill(keys,0,n,1L);
            var order=order(ids,keys,false);
            order.indexPositions(CHECK);
            int at=order.position(1);
            var expansion=new ShuffleGridWindow.Expansion(1,order.gridId(at),n>ShuffleGridWindow.INLINE);
            var layout=new ShuffleGridWindow.Layout(order,expansion);
            assertEquals(n>480,layout.expansion.child());
            assertEquals(n>480?n:3,layout.total());
            assertEquals(n>480?n:n+2,layout.size);
            for(int i=0;i<n;i++){
                int pos=layout.locate(i+1L);
                assertEquals(i+1,layout.id(pos));
                assertEquals(at,layout.outer(pos));
            }
            assertEquals(3,order.size());
        }
    }

    @Test public void bulkCompactionKeepsNextSurvivorAndRebuildsTheReverseMapping() {
        var initial=order(range(100_000),new long[100_000],true);
        var drop=new HashSet<Long>();
        for(int i=0;i<90_000;i+=2)drop.add(initial.gridId(i));
        var updated=initial.without(drop,50_000,CHECK);
        updated.indexPositions(CHECK);
        assertEquals(55_000,updated.size());
        assertEquals(initial.gridId(50_001),updated.gridId(updated.focus()));
        for(int i=0;i<initial.size();i++){
            long id=initial.gridId(i);
            if(drop.contains(id))assertEquals(-1,updated.position(id));
            else assertEquals(id,updated.gridId(updated.position(id)));
        }
    }

    @Test public void stacksAndStandaloneImagesHaveExactlyOnePlaceEach() {
        long[] ids=range(1090),stacks=new long[1090];
        for (int i=90;i<1090;i++) stacks[i]=1+(i-90)/100;
        long[] copy=stacks.clone();
        var grouped=order(ids,stacks,false);
        assertEquals(100,grouped.size());
        assertArrayEquals(grouped.ids(),order(ids,stacks,false).ids());
        var keys=positions(grouped);
        for (long i=1;i<=90;i++) assertTrue(keys.contains(i));
        for (long i=1;i<=10;i++) assertTrue(keys.contains(-i));
        for (int i=0;i<grouped.size();i++)
            assertEquals(grouped.stack(i)==0 ? 1:100,grouped.memberCount(i));
        var flat=order(ids,stacks,true);
        assertEquals(1090,flat.size());
        long[] actual=flat.ids().clone();
        Arrays.sort(actual);
        assertArrayEquals(ids,actual);
        assertArrayEquals(range(1090),ids);
        assertArrayEquals(copy,stacks);
    }

    @Test public void reservoirAndOuterShuffleAreNotWeightedByStackSizeOrInputPosition() {
        long[] ids=range(10),stacks={7,0,7,7,7,7,7,7,7,7};
        var random=new Random(7);
        int[] votes=new int[10];
        int first=0;
        for (int t=0;t<18_000;t++) {
            var round=new ShuffleOrder(ids,stacks,false,random,NONE,NONE,CHECK);
            int at=round.stack(0)==7 ? 0 : 1;
            if (at==0) first++;
            votes[(int)round.representative(at)-1]++;
        }
        assertTrue(first>=8600 && first<=9400);
        assertEquals(0,votes[1]);
        for (int i=0;i<votes.length;i++) if (i!=1)
            assertTrue(Arrays.toString(votes),votes[i]>=1750 && votes[i]<=2250);
    }

    @Test public void visitsKeepManualVersionsButNeverChangeTheIndependentDraw() {
        long[] ids={17,12,17,93,33,94,Long.MAX_VALUE,0,-1};
        long[] stacks={17,17,17,0,17,0,Long.MAX_VALUE,0,1};
        var flat=order(ids,stacks,true);
        assertEquals(6,flat.size());
        int at=flat.indexOf(17),different=flat.indexOf(12);
        assertEquals(3,flat.memberCount(at));
        assertEquals(17,flat.member(at,0));
        assertEquals(12,flat.member(at,1));
        assertEquals(33,flat.member(at,2));
        assertEquals(-1,flat.memberIndex(at,93));
        assertThrows(IllegalArgumentException.class,()->flat.choose(at,93));
        long[] route=flat.ids();
        flat.choose(at,12);
        assertEquals(12,route[at]);
        assertEquals(17,flat.representative(at));
        assertEquals(12,flat.representative(different));
        assertEquals(12,route[different]);
        long next=route[(at+1)%route.length];
        assertEquals(12,route[at]);
        assertEquals(next,route[(at+1)%route.length]);
        var restored=flat.reconcile(ids,stacks,at,CHECK);
        assertArrayEquals(route,restored.ids());
        assertEquals(at,restored.focus());
        var dropped=flat.reconcile(new long[]{12,93,94},new long[]{17,0,0},at,CHECK);
        assertEquals(3,dropped.size());
        assertEquals(-1,dropped.indexOf(17));
        assertEquals(12,dropped.ids()[dropped.indexOf(12)]);
        assertArrayEquals(new long[]{17,12,17,93,33,94,Long.MAX_VALUE,0,-1},ids);
    }

    @Test public void recentAvoidanceUsesUnitTypeAndDoesNotStarveSmallRounds() {
        long[] ids={1,2,3,4,5,6},stacks={0,1,1,0,2,2};
        var random=new Random(991);
        for (int pass=0;pass<100;pass++) {
            var grouped=new ShuffleOrder(ids,stacks,false,random,new long[]{2,4},new long[]{1,0},CHECK);
            assertEquals(Set.of(1L,-1L,4L,-2L),positions(grouped));
            assertEquals(1L,grouped.stack(2)+grouped.stack(3));
            assertTrue(grouped.ids()[2]==4 || grouped.ids()[3]==4);
            var flat=new ShuffleOrder(ids,stacks,true,random,new long[]{2,4},new long[]{1,0},CHECK);
            assertTrue(flat.indexOf(2)>=4 && flat.indexOf(4)>=4);
            assertTrue(flat.indexOf(3)<4);
            var both=new ShuffleOrder(new long[]{1,2},new long[]{0,0},false,random,
                    new long[]{1,2},new long[]{0,0},CHECK);
            assertArrayEquals(new long[]{2,1},both.ids());
            var oneStack=new ShuffleOrder(new long[]{1,2},new long[]{7,7},false,random,
                    new long[]{1,2},new long[]{7,7},CHECK);
            assertArrayEquals(new long[]{2},oneStack.ids());
        }
        var empty=order(NONE,NONE,false);
        assertEquals(0,empty.size());
        assertEquals(-1,empty.focus());
        assertEquals(0,empty.reconcile(ids,stacks,0,CHECK).size());
        var single=new ShuffleOrder(new long[]{9},new long[]{0},false,random,new long[]{9},new long[]{0},CHECK);
        assertArrayEquals(new long[]{9},single.ids());
        single.remove(0);
        assertEquals(0,single.size());
        assertEquals(-1,single.reconcile(ids,stacks,0,CHECK).focus());
    }

    @Test public void newRoundAvoidsLastStackEvenWhenEveryStackWasRecent() {
        long[] ids={1,2,3,4},stacks={10,10,20,20},lastIds={1,3},lastStacks={10,20};
        var random=new Random(344);
        int repeated=0;
        int[] votes=new int[4];
        for (int i=0;i<10_000;i++) {
            var round=new ShuffleOrder(ids,stacks,false,random,lastIds,lastStacks,CHECK);
            assertEquals(2,round.size());
            assertNotEquals(round.stack(0),round.stack(1));
            if (round.stack(0)==10) repeated++;
            for (int j=0;j<2;j++) votes[(int)round.ids()[j]-1]++;
        }
        assertEquals(0,repeated);
        for (int count:votes) assertTrue(Arrays.toString(votes),count>=4700 && count<=5300);
    }

    @Test public void flatRoundCanLeadWithARecentStandaloneWithoutLosingFreshVersions() {
        long[] ids={1,2,3,4},stacks={10,10,10,0};
        var random=new Random(344);
        for (int i=0;i<100;i++) {
            var round=new ShuffleOrder(ids,stacks,true,random,new long[]{1,4},new long[]{10,0},CHECK);
            assertEquals(4,round.size());
            assertEquals(4,round.ids()[0]);
            assertEquals(1,round.ids()[3]);
            assertTrue(round.indexOf(2)>0 && round.indexOf(3)>0);
            var only=new ShuffleOrder(new long[]{1,2},new long[]{10,10},true,random,
                    new long[]{1,2},new long[]{10,10},CHECK);
            assertArrayEquals(new long[]{2,1},only.ids());
        }
    }

    @Test public void lossOfChosenVersionFallsBackToOldMemberButNewItemsNeverJoin() {
        long[] ids={1,2,3,4,5,6},stacks={0,5,5,5,0,0};
        var old=order(ids,stacks,false);
        int at=0;
        while (old.stack(at)!=5) at++;
        old.choose(at,4);
        var updated=old.reconcile(new long[]{1,3,5,6,7,8},new long[]{0,5,0,0,5,0},at,CHECK);
        assertEquals(at,updated.focus());
        assertEquals(3,updated.ids()[at]);
        assertEquals(1,updated.memberCount(at));
        assertEquals(-1,updated.memberIndex(at,7));
        assertEquals(4,updated.size());
        assertEquals(4,old.ids()[at]);
        var recovered=updated.reconcile(ids,stacks,at,CHECK);
        assertEquals(1,recovered.memberCount(at));
        assertEquals(3,recovered.ids()[at]);
        var split=old.reconcile(ids,new long[6],at,CHECK);
        assertEquals(4,split.size());
        assertEquals(4,split.memberTotal());
        assertTrue(split.survives(new ShuffleSource.Rows(ids,new long[6]),CHECK));
        assertEquals(4,split.ids()[split.focus()]);
        assertEquals(1,split.memberCount(split.focus()));
        assertEquals(4,split.reconcile(ids,stacks,split.focus(),CHECK).size());
    }

    @Test public void mergeFavorsRequestedPositionAndADeletedFocusFallsForwardThenBack() {
        long[] ids=range(6),stack=new long[6];
        var old=order(ids,stack,false);
        long[] original=old.ids().clone();
        stack[(int)original[0]-1]=22;
        stack[(int)original[3]-1]=22;
        var merged=old.reconcile(ids,stack,3,CHECK);
        assertEquals(5,merged.size());
        assertEquals(2,merged.focus());
        assertArrayEquals(Arrays.copyOfRange(original,1,6),merged.ids());
        assertEquals(2,merged.memberCount(merged.focus()));
        assertEquals(5,positions(merged).size());
        var fewer=merged.reconcile(new long[]{original[1],original[2],original[4],original[5]},new long[4],2,CHECK);
        assertEquals(original[4],fewer.ids()[fewer.focus()]);
        var earlier=fewer.reconcile(new long[]{original[1],original[2]},new long[2],fewer.focus(),CHECK);
        assertEquals(original[2],earlier.ids()[earlier.focus()]);
        earlier.remove(1);
        assertArrayEquals(new long[]{original[1]},earlier.reconcile(ids,new long[6],0,CHECK).ids());
        assertArrayEquals(original,old.ids());
    }

    @Test public void denseCatalogAndGiantSingleStackKeepBoundedLookupsAndSupportCancellation() {
        long[] ids=range(100_000),stacks=new long[100_000];
        for (int i=0;i<60_000;i++) stacks[i]=i/6+1;
        var first=order(ids,stacks,false);
        assertEquals(50_000,first.size());
        long[] seen=Arrays.copyOf(first.ids(),64),groups=new long[64];
        Arrays.setAll(groups,first::stack);
        var again=new ShuffleOrder(ids,stacks,false,new Random(343),seen,groups,CHECK);
        assertEquals(50_000,again.size());
        for (int i=0;i<64;i++) for (int j=0;j<64;j++)
            assertFalse(groups[j]>0 ? again.stack(i)==groups[j] : again.ids()[i]==seen[j]);
        int[] count={0};
        Runnable cancel=()->{ if (++count[0]>8) throw new CancellationException(); };
        assertThrows(CancellationException.class,()->new ShuffleOrder(ids,stacks,false,new Random(),NONE,NONE,cancel));
        count[0]=0;
        assertThrows(CancellationException.class,()->again.reconcile(ids,stacks,30,cancel));
        long[] big=range(50_000),one=new long[50_000];
        Arrays.fill(one,5);
        var single=order(big,one,false);
        assertEquals(1,single.size());
        assertEquals(50_000,single.memberCount(0));
        var independent=order(big,one,true);
        assertEquals(50_000,independent.size());
        for (int i=0;i<50_000;i++) {
            assertEquals(i+1,single.member(0,i));
            assertEquals(i,independent.memberIndex(i,i+1));
            assertEquals(50_000,independent.memberCount(i));
        }
    }
}
