package com.animeshelf.app.imagesearch;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Mechanism tests on anonymous vectors. They do not measure real artwork recall. */
public class SeriesMatcherTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static byte[] header(int id) {
        return ByteBuffer.allocate(144).putInt(id).array();
    }

    private static byte[] axis(int index) {
        byte[] result = new byte[384];
        result[index] = 90;
        return result;
    }

    private static byte[] point(int x, int y) {
        byte[] result = new byte[384];
        result[0] = (byte) x;
        result[1] = (byte) y;
        return result;
    }

    private static void add(SeriesMatcher matcher, int id, byte[] semantic, int stack) throws IOException {
        matcher.add(id, "digest-" + id, header(id), semantic, null, stack);
    }

    private SeriesMatcher create() throws IOException {
        return new SeriesMatcher(temp.newFile(), 1);
    }

    @Test public void baselineMissesTheLastVariationButAnOrdinaryMemberRecoversIt() throws Exception {
        byte[][] vectors = {point(100, 0), point(87, 50), point(50, 87)};
        try (SimilarImageMatcher baseline = new SimilarImageMatcher(temp.newFile());
             SeriesMatcher next = create()) {
            long[] old = new long[3];
            for (int i = 0; i < vectors.length; i++) {
                old[i] = baseline.classify(new SimilarImageMatcher.Image(i+1, "d"+i,
                        header(i+1), vectors[i], new byte[512])).id();
                add(next, i+1, vectors[i], 0);
            }
            assertArrayEquals(new long[]{1, 1, 3}, old);
            assertArrayEquals(new long[]{1, 1, 1}, next.finish(() -> false));
        }
    }

    @Test public void twoExistingCentresAreNotChainedByClosestNeighbours() throws Exception {
        byte[][] vectors = {point(100, 0), point(50, 87), point(83, 56), point(95, 31)};
        long[] expected = {1, 2, 2, 1};
        for (int[] order : new int[][]{{0,1,2,3}, {3,2,1,0}, {2,0,3,1}}) {
            try (SeriesMatcher matcher = create()) {
                for (int idx : order) add(matcher, idx+1, vectors[idx], 0);
                long[] rows = matcher.finish(() -> false);
                for (int i = 0; i < order.length; i++) assertEquals(expected[order[i]], rows[i]);
            }
        }
    }

    @Test public void laterMemberOfAnOldStackCanRecoverAnEarlierLooseImage() throws Exception {
        try (SeriesMatcher matcher = create()) {
            add(matcher, 1, axis(3), 0);
            add(matcher, 12, axis(2), 70);
            add(matcher, 8, axis(1), 42);
            add(matcher, 11, axis(3), 42);
            add(matcher, 14, axis(4), 70);
            assertArrayEquals(new long[]{8,12,8,8,12}, matcher.finish(() -> false));
        }
    }

    @Test public void equallyPlausibleOldStacksRemainSeparateAndDoNotAutoAttach() throws Exception {
        try (SeriesMatcher matcher = create()) {
            add(matcher, 1, point(87,50), 10);
            add(matcher, 2, point(87,-50), 20);
            add(matcher, 3, point(100,0), 0);
            assertArrayEquals(new long[]{1,2,3}, matcher.finish(() -> false));
        }
    }

    @Test public void anExactCopyInTwoOldStacksCannotMergeThem() throws Exception {
        try (SeriesMatcher matcher = create()) {
            for (int i = 1; i <= 3; i++) matcher.add(i, "shared", header(i), axis(3), null, i < 3 ? i : 0);
            assertArrayEquals(new long[]{1,2,3}, matcher.finish(() -> false));
        }
    }

    private static byte[] regions(byte[] global, int... codes) {
        byte[] data = new byte[6*384];
        System.arraycopy(global, 0, data, 0, 384);
        for (int i = 0; i < codes.length; i++) {
            for (int x = 0; x < 384; x++)
                data[(i + 2)*384 + x] = (byte) ((Integer.bitCount(x & codes[i]) & 1) == 0 ? 6 : -6);
        }
        return data;
    }

    @Test public void crossCornerEvidenceRecoversPostureChangeButOneReusedCornerDoesNot() throws Exception {
        try (SeriesMatcher matcher = create()) {
            add(matcher, 1, regions(point(100,0), 3,19,29,43), 0);
            add(matcher, 2, regions(point(50,87), 19,37,3,47), 0);
            add(matcher, 3, regions(point(50,-87), 3,5,7,11), 0);
            assertArrayEquals(new long[]{1,1,3}, matcher.finish(() -> false));
        }
    }

    @Test public void nameHintAloneCannotMatchUnrelatedImages() throws Exception {
        try (SeriesMatcher matcher = create()) {
            matcher.add(1, null, new byte[144], axis(1), null, 0, 900);
            matcher.add(2, null, new byte[144], axis(2), null, 0, 900);
            assertArrayEquals(new long[]{1,2}, matcher.finish(() -> false));
        }
    }

    @Test public void appendDoesNotTurnLooseSingletonsIntoTwoCuratedCompetitors()throws Exception{
        for(boolean userStack:new boolean[]{false,true}){
            long[] full=null;
            for(boolean incremental:new boolean[]{false,true})try(SeriesMatcher matcher=create()){
                add(matcher,1,point(100,0),userStack?7:0);
                add(matcher,2,point(50,87),0);
                if(userStack)add(matcher,3,axis(7),7);
                add(matcher,4,point(87,50),0);
                long[] previous=userStack?new long[]{1,2,1,0}:new long[]{1,2,0};
                long[] out=matcher.finish(()->false,n->{},incremental?previous:null);
                if(incremental){
                    assertArrayEquals("existing stack="+userStack,full,out);
                    assertFalse(matcher.rebuiltForReview());
                }else{
                    full=out;
                    assertEquals(1,full[full.length-1]);
                    if(!userStack)assertEquals(1,full[1]);
                }
            }
        }
    }

    @Test public void incrementalReuseDoesNotRescoreFrozenRowsAndStillAllowsNewMembers() throws Exception {
        try (SeriesMatcher matcher = create()) {
            add(matcher, 1, axis(1), 0);
            add(matcher, 2, axis(2), 0);
            add(matcher, 3, axis(3), 0);
            add(matcher, 4, axis(2), 0);
            AtomicInteger progress = new AtomicInteger();
            assertArrayEquals(new long[]{1,1,3,1},
                    matcher.finish(() -> false, progress::set, new long[]{1,1,3,0}));
            assertEquals(4, progress.get());
            assertEquals(3, matcher.verifiedCandidates());
        }
    }

    @Test public void incrementalNewFeatureStillBelongsToItsExistingStack() throws Exception {
        try (SeriesMatcher matcher = create()) {
            add(matcher, 1, axis(7), 22);
            add(matcher, 2, axis(10), 13);
            add(matcher, 3, axis(10), 22);
            add(matcher, 4, axis(7), 0);
            assertArrayEquals(new long[]{1,2,1,1},
                    matcher.finish(() -> false, n -> {}, new long[]{1,2,0,0}));
        }
    }

    @Test public void inconsistentHistoricalGroupsCannotCollapseIndependentStacks() throws Exception {
        try (SeriesMatcher matcher = create()) {
            add(matcher, 1, axis(1), 8);
            add(matcher, 2, axis(1), 9);
            assertThrows(IOException.class,
                    () -> matcher.finish(() -> false, n -> {}, new long[]{1,1}));
        }
    }

    @Test public void spilledDescriptorsAndChannelBudgetsRemainBounded() throws Exception {
        Random random = new Random(7);
        int pairs = 1100;
        try (SeriesMatcher matcher = create()) {
            byte[] sscd = new byte[512];
            byte[] dino = new byte[384];
            for (int i = 0; i < pairs*2; i++) {
                if (i % 2 == 0) random.nextBytes(sscd);
                random.nextBytes(dino);
                matcher.add(i+1, null, header(i+1), dino, sscd, 0);
            }
            long[] result = matcher.finish(() -> false);
            for (int i = 0; i < pairs; i++) {
                assertEquals(2*i+1, result[2*i]);
                assertEquals(2*i+1, result[2*i+1]);
            }
            assertTrue(matcher.verifiedCandidates() <= 32L * result.length);
            assertTrue(matcher.visitedCandidates() <= 512L * result.length);
        }
    }

    @Test public void cancelledQueryProducesNoMemberships() throws Exception {
        try (SeriesMatcher matcher = create()) {
            for (int i = 1; i <= 300; i++) add(matcher, i, axis(i), 0);
            AtomicInteger progress = new AtomicInteger();
            assertThrows(InterruptedIOException.class,
                    () -> matcher.finish(() -> progress.get() > 0, progress::set));
        }
    }
}
