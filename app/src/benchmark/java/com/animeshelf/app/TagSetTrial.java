package com.animeshelf.app;

import android.os.SystemClock;
import java.util.Arrays;
import java.util.BitSet;
import java.util.function.Consumer;

/** Compare in-memory intersections only. Synthetic contiguous IDs fit int, product IDs need not. */
final class TagSetTrial {
    private final AppDatabase db;
    private final int count;
    private final Consumer<String> log;
    private final int[][] rows=new int[4][];
    private final BitSet[] bits=new BitSet[4];

    TagSetTrial(AppDatabase db,int count,Consumer<String> out) {
        this.db=db;this.count=count;this.log=out;
    }

    void run() {
        int[] every={1,2,5,997};
        long[] loads=new long[5],packed=new long[5];
        for(int pass=-1;pass<loads.length;pass++) {
            long start=now();
            for (int k=0;k<rows.length;k++) {
                try(IndexWindow scan=IndexWindow.open(db,"SELECT media_id FROM media_tags WHERE tag_id=? ORDER BY media_id",
                        new String[]{""+(k+1)},null)) {
                    int n=scan.rows.getCount();
                    if(n!=count/every[k]) throw new AssertionError("Tag distribution "+k);
                    int[] result=new int[n];
                    int i=0;
                    while(scan.rows.moveToNext()) {
                        long id=scan.rows.getLong(0);
                        if (id!=(long)(i+1)*every[k])throw new AssertionError("Unstable order");
                        result[i++]=(int)id;
                    }
                    rows[k]=result;
                }
            }
            long loaded=now();
            for(int k=0;k<bits.length;k++) {
                bits[k]=new BitSet(count+1);
                for(int id:rows[k])bits[k].set(id);
            }
            if(pass>=0){loads[pass]=loaded-start;packed[pass]=now()-loaded;}
        }
        long arrayBytes=0,bitBytes=0;
        for(int i=0;i<rows.length;i++) {
            arrayBytes+=4L*rows[i].length;
            bitBytes+=bits[i].size()/8;
        }
        log.accept("posting intBytes="+arrayBytes+" bitBytes="+bitBytes
                +" loadUs="+BenchmarkQueries.summary(loads)+" packUs="+BenchmarkQueries.summary(packed));
        for(int third:new int[]{2,3}) {
            int[] expected=intersection(third);
            if (expected.length!=count/(third==2?10:1994)) throw new AssertionError("Wrong intersection");
            long[][] times=new long[2][5];
            for(int pass=-1;pass<5;pass++) {
                for(int turn=0;turn<2;turn++) {
                    int which=(pass+turn+1)%2;
                    long start=now();
                    int[] result=which==0?intersection(third):bitmap(third);
                    long duration=now()-start;
                    if(!Arrays.equals(expected,result))throw new AssertionError("Candidate sets differ");
                    if(pass>=0)times[which][pass]=duration;
                }
            }
            log.accept("posting hits="+expected.length+" intUs="+BenchmarkQueries.summary(times[0])
                    +" bitUs="+BenchmarkQueries.summary(times[1]));
        }
    }

    private static long now(){return SystemClock.elapsedRealtimeNanos();}

    private int[] intersection(int third) {
        int[] small=rows[third],out=new int[small.length];
        int n=0;
        if (small.length*32<rows[1].length) {
            for (int id:small)
                if(Arrays.binarySearch(rows[1],id)>=0 && Arrays.binarySearch(rows[0],id)>=0)out[n++]=id;
        } else {
            int a=0,b=0;
            for (int id:small) {
                while(a<rows[1].length && rows[1][a]<id)a++;
                while(b<rows[0].length && rows[0][b]<id)b++;
                if (a==rows[1].length || b==rows[0].length)break;
                if (rows[1][a]==id && rows[0][b]==id)out[n++]=id;
            }
        }
        return Arrays.copyOf(out,n);
    }

    private int[] bitmap(int third) {
        var match=(BitSet)bits[third].clone();
        match.and(bits[1]);match.and(bits[0]);
        int[] out=new int[match.cardinality()];
        int n=0;
        for (int id=match.nextSetBit(0);id>=0;id=match.nextSetBit(id+1))out[n++]=id;
        return out;
    }
}
