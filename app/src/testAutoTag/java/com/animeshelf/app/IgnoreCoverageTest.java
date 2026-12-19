package com.animeshelf.app;

import org.junit.Test;
import java.util.*;
import java.util.stream.Collectors;
import static org.junit.Assert.*;

public class IgnoreCoverageTest {
    @Test public void malformedRecordsNeverAddPartialCoverage(){
        long[] ids={1,2,3,4,Long.MAX_VALUE};
        var coverage=new IgnoreCoverage(ids,new long[]{1,1,3,3,Long.MAX_VALUE},5);
        var hits=new BitSet();
        for(String invalid:List.of("1,1","1,2,2","1,2,","1,2,0","1,2,-7","1,2,z","1,2,9223372036854775808",
                "",",1,2","2,1","1,02","1,,2","1,3","2,4","3","4","9223372036854775807")){
            coverage.accumulate(invalid,null,hits);
            assertTrue(invalid,hits.isEmpty());
        }
        coverage.accumulate("1,2,9223372036854775807",null,hits);
        assertEquals(BitSet.valueOf(new long[]{1}),hits);
        assertEquals("2,9223372036854775807",SimilarIgnoreState.restrictToMedia("2,5,9223372036854775807",ids));
        assertNull(SimilarIgnoreState.restrictToMedia("1,1,2",ids));
        assertNull(SimilarIgnoreState.restrictToMedia("1,9",ids));
        assertNull(SimilarIgnoreState.restrictToMedia("1,2,3,",ids));
    }

    @Test public void randomizedMatchesNaiveSingleSourceSets(){
        var random=new Random(311);
        for(int turn=0;turn<600;turn++){
            int n=random.nextInt(80);
            long[] ids=new long[n],leaders=new long[n];
            Map<Long,Set<Long>> groups=new HashMap<>();
            for(int i=0;i<n;i++){
                ids[i]=3_000_000_000L+2*i;
                leaders[i]=i==0||random.nextInt(4)==0?ids[i]:leaders[random.nextInt(i)];
                groups.computeIfAbsent(leaders[i],k->new HashSet<>()).add(ids[i]);
            }
            var coverage=new IgnoreCoverage(ids,leaders,n);
            var actual=new BitSet();
            var expected=new BitSet();
            for(int j=0;j<12;j++){
                var history=new TreeSet<Long>();
                for(long id:ids)if(random.nextBoolean())history.add(id);
                if(random.nextBoolean())history.add(42L);
                if(random.nextBoolean())history.add(Long.MAX_VALUE);
                coverage.accumulate(history.stream().map(String::valueOf).collect(Collectors.joining(",")),null,actual);
                groups.forEach((leader,group)->{
                    if(group.size()>1&&history.containsAll(group))expected.set(Arrays.binarySearch(ids,leader));
                });
                assertEquals(expected,actual);
            }
        }
    }

    @Test public void largeReceiptAndOneMillionOverlappingReferences(){
        for(int n:new int[]{10_000,50_000,100_000}){
            long[] ids=new long[n],leaders=new long[n];
            for(int i=0;i<n;i++){
                ids[i]=3_000_000_000L+i*3;
                leaders[i]=ids[i-i%10];
            }
            int count=n/10;
            String[] history=new String[count];
            for(int i=0;i<count;i++){
                var s=new StringJoiner(",");
                for(int j=0;j<20;j++)s.add(Long.toString(ids[(10*i+j)%n]));
                history[i]=s.toString();
            }
            for(int receipts:new int[]{1_000,10_000,50_000}){
                long[] timings=new long[3];
                for(int trial=0;trial<timings.length;trial++){
                    long start=System.nanoTime();
                    var coverage=new IgnoreCoverage(ids,leaders,n);
                    var hits=new BitSet();
                    for(int j=0;j<receipts;j++)coverage.accumulate(history[j%count],null,hits);
                    timings[trial]=(System.nanoTime()-start)/1_000;
                    assertEquals(Math.min(count,receipts+1),hits.cardinality());
                }
                Arrays.sort(timings);
                System.out.println("IGNORE rows="+n+" groups="+count+" receipts="+receipts
                        +" refs="+(receipts*20)+" min_median_max_us="+Arrays.toString(timings));
            }
            if(n==100_000){
                Arrays.fill(leaders,ids[0]);
                var coverage=new IgnoreCoverage(ids,leaders,50_000);
                var hits=new BitSet();
                coverage.accumulate(Arrays.stream(ids).mapToObj(String::valueOf).collect(Collectors.joining(",")),null,hits);
                assertEquals(1,hits.cardinality());
            }
        }
    }

    // Isolate lookup cost from parsing. Open-address slots are used only for this comparison.
    @Test public void comparePrimitiveLookupStrategies(){
        int n=100_000;
        long[] ids=new long[n];
        for(int i=0;i<n;i++)ids[i]=3_000_000_000L+i*19;
        int[] probes=new Random(311).ints(1_000_000,0,n).toArray();
        long[] binary=new long[3],hashed=new long[3];
        int capacity=1<<18;
        for(int trial=0;trial<3;trial++){
            long before=System.nanoTime();
            long first=0,second=0;
            for(int probe:probes)first+=Arrays.binarySearch(ids,ids[probe]);
            binary[trial]=(System.nanoTime()-before)/1000;
            before=System.nanoTime();
            int[] slots=new int[capacity];
            for(int i=0;i<n;i++){
                int slot=Long.hashCode(ids[i])&(capacity-1);
                while(slots[slot]!=0)slot=(slot+1)&(capacity-1);
                slots[slot]=i+1;
            }
            for(int probe:probes){
                int slot=Long.hashCode(ids[probe])&(capacity-1);
                while(ids[slots[slot]-1]!=ids[probe])slot=(slot+1)&(capacity-1);
                second+=slots[slot]-1;
            }
            hashed[trial]=(System.nanoTime()-before)/1000;
            assertEquals(first,second);
        }
        Arrays.sort(binary);
        Arrays.sort(hashed);
        System.out.println("IGNORE_LOOKUP random_refs="+probes.length+" binary_us="+Arrays.toString(binary)
                +" hash_us="+Arrays.toString(hashed)+" hash_extra_bytes="+(capacity*4));
    }
}
