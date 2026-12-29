package com.animeshelf.app.imagesearch;

import java.nio.ByteBuffer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/** Paired evidence around the admission boundary, independent of any source or manual tags. */
public class SeriesSupplementTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static byte[] vector(int dims, int x, int y) {
        byte[] v = new byte[dims];
        v[0] = (byte)x;
        v[1] = (byte)y;
        return v;
    }

    private static void add(SeriesMatcher m, int id, int dx, int dy, int sx, int sy,
                            long stack, int hint) throws Exception {
        m.add(id, "image-"+id, ByteBuffer.allocate(144).putLong(id).array(),
                vector(384, dx, dy), vector(512, sx, sy), stack, hint);
    }

    private boolean recommended(SeriesMatcher.Review mode, long stack, int[] v) throws Exception {
        try (var m = new SeriesMatcher(temp.newFile(), 3, mode)) {
            int hint = v.length > 4 ? 42 : 0;
            add(m, 1, 100,0,100,0,stack,hint);
            add(m, 2, -100,0,-100,0,stack,0);
            add(m, 3, v[0],v[1],v[2],v[3],0,hint);
            long[] labels = m.finish(() -> false);
            if (stack != 0) assertEquals(labels[0], labels[1]);
            return labels[0] == labels[2];
        }
    }

    @Test public void borderlineHitsNeedStrongerEvidenceOnlyWhenJoiningAUserStack() throws Exception {
        int[][] weak = {{82,57,0,0},{0,0,70,71},{62,78,39,92},{70,71,30,95,1}};
        int[][] retained = {{85,52,0,0},{0,0,72,69},{65,76,42,91},{74,67,34,94,1}};
        for (int[] pair : weak) {
            assertTrue(recommended(SeriesMatcher.Review.OFF, 9, pair));
            assertFalse(recommended(SeriesMatcher.Review.FULL, 9, pair));
            assertTrue(recommended(SeriesMatcher.Review.FULL, 0, pair));
        }
        for (int[] pair : retained) assertTrue(recommended(SeriesMatcher.Review.FULL, 9, pair));
    }

    @Test public void repeatedMarginalVotesDoNotQualifyButOneStrongNonCoverDoes() throws Exception {
        for (boolean strong : new boolean[]{false,true}) {
            try (var m = new SeriesMatcher(temp.newFile(), 7)) {
                for (int id=1; id<=5; id++) add(m,id,82,57,0,0,22,0);
                if (strong) add(m,6,98,10,0,0,22,0);
                add(m,7,100,0,0,0,0,0);
                long[] labels=m.finish(() -> false);
                assertEquals(strong,labels[0]==labels[labels.length-1]);
            }
        }
    }

    @Test public void oneEligibleNonCoverSurvivesSevenEightNineHigherWeakHits()throws Exception{
        for(int noise:new int[]{0,1000})for(int count:new int[]{7,8,9})for(boolean valid:new boolean[]{true,false}){
            try(var matcher=new SeriesMatcher(temp.newFile(),count+noise+2)){
                for(int i=1;i<=count;i++)add(matcher,i,82,57,0,0,7,0);
                if(valid)add(matcher,count+1,0,0,72,69,7,0);
                add(matcher,count+2,100,0,100,0,0,0);
                for(int i=0;i<noise;i++)add(matcher,40+i,-100,0,-100,0,0,0);
                long[] out=matcher.finish(()->false);
                assertEquals("weak="+count+" noise="+noise,valid,out[0]==out[count+(valid?1:0)]);
            }
        }
    }

    @Test public void weakTransitiveHitCannotUseAnUnconfirmedSupplementAsAnOldMember() throws Exception {
        for (boolean cached : new boolean[]{false,true}) {
            try (var m = new SeriesMatcher(temp.newFile(), 4)) {
                add(m,1,100,0,0,0,7,0);
                add(m,2,-100,0,0,0,7,0);
                add(m,3,87,50,0,0,0,0);
                add(m,4,50,87,0,0,0,0);
                long[] labels=m.finish(() -> false, n->{}, cached ? new long[]{1,1,1,0} : null);
                assertArrayEquals(new long[]{1,1,1,4},labels);
            }
        }
    }

    @Test public void strongIndependentCornersStillRecoverAPoseChangeFromANonCover() throws Exception {
        try (var m = new SeriesMatcher(temp.newFile(), 3)) {
            add(m,1,-100,0,0,0,7,0);
            for (int i=2; i<=3; i++) {
                byte[] dino = vector(6*384, i==2 ? 100 : 50, i==2 ? 0 : 87);
                int[] codes = i==2 ? new int[]{3,19,29,43} : new int[]{19,37,3,47};
                for (int lane=0; lane<4; lane++) {
                    for (int x=0; x<384; x++) {
                        dino[(2+lane)*384+x] = (byte)((Integer.bitCount(x & codes[lane]) & 1)==0 ? 6 : -6);
                    }
                }
                m.add(i,"image-"+i,ByteBuffer.allocate(144).putLong(i).array(),dino,null,i==2?7:0);
            }
            assertArrayEquals(new long[]{1,1,1},m.finish(() -> false));
        }
    }

    @Test public void aMarginalCompetitorDoesNotTurnATieIntoAnAutomaticJoin() throws Exception {
        try (var m = new SeriesMatcher(temp.newFile(), 5)) {
            add(m,1,84,54,0,0,11,0);
            add(m,2,-100,0,0,0,11,0);
            add(m,3,83,-55,0,0,12,0);
            add(m,4,-100,0,0,0,12,0);
            add(m,5,100,0,0,0,0,0);
            assertArrayEquals(new long[]{1,1,3,3,5},m.finish(() -> false));
        }
    }
}
