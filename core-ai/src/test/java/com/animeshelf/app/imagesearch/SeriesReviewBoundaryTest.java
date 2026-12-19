package com.animeshelf.app.imagesearch;

import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** No file names or tags. One large, visually uniform work, plus independent satellite families. */
public class SeriesReviewBoundaryTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static void add(SeriesMatcher matcher, int id, int family, int alias) throws Exception {
        byte[] header = ByteBuffer.allocate(144).putLong(id).putLong(32, 19L).array();
        byte[] semantic = new byte[384];
        semantic[0] = 86;
        if (family != 0) semantic[family] = 51;
        semantic[10 + id%367] = 3;
        matcher.add(4_000_000_000L + id, "proof"+alias, header, semantic, null, 0);
    }

    @Test public void configurableReviewBudgetNeverPublishesPartialSplit() throws Exception {
        for (int limit : new int[]{16, 24, 32, 64}) {
            for (int budget : new int[]{0, 2, 5, 10}) {
                try (SeriesMatcher matcher = new SeriesMatcher(temp.newFile(), 33,
                        SeriesMatcher.Review.FULL, limit, budget)) {
                    for (int i = 0; i <= 32; i++) add(matcher, i, i == 0 ? 0 : 1 + i%4, i);
                    long[] out = matcher.finish(() -> false);
                    long distinct = Arrays.stream(out).distinct().count();
                    assertTrue(distinct == 1 || distinct == 4);
                    if (limit > 33 || budget == 0) assertEquals(1, distinct);
                    if (limit <= 33 && budget >= 5) assertEquals(4, distinct);
                    assertTrue(matcher.extraComparisons() * 100 <= budget * matcher.verifiedCandidates());
                    System.out.println("REVIEW_GRID minimum="+limit+" budget="+budget+" groups="+distinct
                            +" extra="+matcher.extraComparisons()+" measured="+matcher.verifiedCandidates());
                }
            }
        }
    }

    @Test public void protectedCgsSurviveCommonFramesAndAlternatingPosesAtScale() throws Exception {
        for (int n : new int[]{40,50,100,200,300,500,1000}) {
            // Both sparse descriptors (with/without a perceptual hint) can already
            // fragment in 3.1.0. Test exact membership parity on those, plus a dense
            // shared descriptor as a positive control that must stay in one group.
            for (int variant=0; variant<3; variant++) {
                long[] baseline = poses(n, variant, SeriesMatcher.Review.OFF);
                long[] labels = poses(n, variant, SeriesMatcher.Review.FULL);
                long count = Arrays.stream(baseline).distinct().count();
                System.out.println("POSES n="+n+" variant="+variant+" original="+count
                        +" reviewed="+Arrays.stream(labels).distinct().count());
                assertArrayEquals("size "+n+" variant="+variant,baseline,labels);
                if (variant==2) assertEquals("size "+n, 1, count);
            }
        }
    }

    private long[] poses(int n, int variant, SeriesMatcher.Review mode) throws Exception {
        try (SeriesMatcher matcher = new SeriesMatcher(temp.newFile(), n, mode)) {
            for (int i = 0; i < n; i++) {
                byte[] header = ByteBuffer.allocate(144).putLong(1L+i).putLong(32,variant==0?0:19).array();
                byte[] semantic = new byte[384];
                semantic[i%6] = 90;
                byte[] copy = new byte[512];
                copy[0] = 100;
                copy[1+i%503] = 2;
                if (variant==2) Arrays.fill(copy,(byte)15);
                matcher.add(1L+i, null, header, semantic, copy, 0);
            }
            long[] labels = matcher.finish(() -> false);
            assertEquals(0,matcher.adjustedGroups());
            return labels;
        }
    }

    @Test public void storageOrderAndReassignedIdsDoNotChooseWhichFamilyIsKept() throws Exception {
        for (int pass = 0; pass < 6; pass++) {
            var order = new java.util.ArrayList<Integer>();
            for (int i = 0; i < 33; i++) order.add(i);
            if (pass == 1) java.util.Collections.reverse(order);
            if (pass >= 2) java.util.Collections.shuffle(order, new java.util.Random(3100+pass));
            try (SeriesMatcher matcher = new SeriesMatcher(temp.newFile(), 33)) {
                for (int i : order) {
                    byte[] header = ByteBuffer.allocate(144).putLong(1L+i).array();
                    byte[] dino = new byte[384];
                    dino[0] = 86;
                    if (i != 0) dino[1 + (i-1)%4] = 51;
                    dino[32+i] = 3;
                    matcher.add(pass == 5 ? 8_000_000_000L-i : i+1L, null, header, dino, null, 0);
                }
                long[] labels = matcher.finish(() -> false), ordered = new long[33];
                for (int i=0; i<33; i++) ordered[order.get(i)] = labels[i];
                assertEquals(4, Arrays.stream(ordered).distinct().count());
                assertEquals(ordered[0], ordered[1]);
                for (int i=5; i<33; i++) assertEquals(ordered[i-4], ordered[i]);
            }
        }
    }

    @Test public void exactAliasTravelsWithItsFamilyAndIsNotAnExtraVote() throws Exception {
        try (SeriesMatcher matcher = new SeriesMatcher(temp.newFile(), 34)) {
            for (int i = 0; i <= 32; i++) add(matcher, i, i == 0 ? 0 : 1 + i%4, i);
            add(matcher, 33, 3, 2);
            long[] out = matcher.finish(() -> false);
            assertEquals(out[2], out[33]);
            for (int i = 5; i <= 32; i++) assertEquals(out[i-4], out[i]);
            assertTrue(Arrays.stream(out).allMatch(id -> id >= 4_000_000_000L));
        }
    }

    @Test public void stopAfterMatchingDoesNotPublishPartialReview() throws Exception {
        boolean[] ready = {false};
        try (SeriesMatcher matcher = new SeriesMatcher(temp.newFile(), 240)) {
            for (int i = 0; i < 240; i++) add(matcher, i, 0, i);
            assertThrows(InterruptedIOException.class, () -> matcher.finish(() -> ready[0], n -> ready[0] = n == 240));
        }
    }

    @Test public void unaffectedFrozenGroupIsNotRescored() throws Exception {
        try (SeriesMatcher matcher = new SeriesMatcher(temp.newFile(), 100)) {
            long[] previous = new long[100];
            Arrays.fill(previous, 4_000_000_000L);
            for (int i = 0; i < 100; i++) add(matcher, i, 0, i);
            assertArrayEquals(previous, matcher.finish(() -> false, n -> {}, previous));
            assertEquals(0, matcher.verifiedCandidates());
            assertEquals(0, matcher.reviewedGroups());
            assertFalse(matcher.rebuiltForReview());
        }
    }

    @Test public void appendOnlyRebuildsTheTouchedRecommendationWithoutBorrowingAStack() throws Exception {
        for (int added : new int[]{1,100,1000}) {
            int n = 100 + added;
            long[] previous = new long[n];
            Arrays.fill(previous, 0, 100, 4_000_000_000L);
            try (SeriesMatcher matcher = new SeriesMatcher(temp.newFile(), n)) {
                for (int i = 0; i < n; i++) add(matcher, i, 0, i);
                long[] out = matcher.finish(() -> false, ignored -> {}, previous);
                assertEquals(1, Arrays.stream(out).distinct().count());
                assertFalse(matcher.rebuiltForReview());
                assertEquals(0, matcher.discardedComparisons());
                assertTrue(matcher.replayComparisons() <= 32L*100);
                assertTrue(matcher.verifiedCandidates() <= 32L*added);
                System.out.println("APPEND_ONLY added="+added+" initial="+matcher.verifiedCandidates()
                        +" replay="+matcher.replayComparisons()+" witnesses="+matcher.extraComparisons());
            }
        }
    }

    @Test public void weakCachedSuggestionDoesNotBecomeAnOldStackAnchor() throws Exception {
        long[] prior = new long[25];
        Arrays.fill(prior, 0, 24, 1);
        for (var mode : new SeriesMatcher.Review[]{SeriesMatcher.Review.OFF,SeriesMatcher.Review.FULL}) {
            try (SeriesMatcher matcher = new SeriesMatcher(temp.newFile(), prior.length, mode)) {
                for (int i = 0; i < prior.length; i++) {
                    byte[] dino = new byte[384];
                    if (i == 0) dino[0] = 100;
                    else if (i < 23) dino[i+1] = 100;
                    else if (i == 23) { dino[0] = 83; dino[1] = 56; }
                    else { dino[0] = 38; dino[1] = 92; }
                    matcher.add(i+1, null, ByteBuffer.allocate(144).putLong(i+1).array(), dino, null, i<23 ? 7 : 0);
                }
                long[] out = matcher.finish(() -> false, ignored -> {}, prior);
                for (int i=0; i<24; i++) assertEquals(1, out[i]);
                assertFalse("Reject the weak vote before placement without a full replay", matcher.rebuiltForReview());
                assertEquals(mode == SeriesMatcher.Review.FULL ? 25 : 1, out[24]);
            }
        }
    }

    @Test public void cachedAliasesCannotProvideIndependentEvidence() throws Exception {
        for (int n : new int[]{32,33,34}) {
            long[] previous = new long[n];
            Arrays.fill(previous, 0, n - 1, 4_000_000_000L);
            try (SeriesMatcher matcher = new SeriesMatcher(temp.newFile(), n)) {
                for (int i = 0; i < n; i++) add(matcher, i, 0, i < 8 ? 0 : i);
                long[] out = matcher.finish(() -> false, ignored -> {}, previous);
                assertTrue(matcher.rebuiltForReview());
                assertEquals(0, matcher.replayComparisons());
                assertTrue(matcher.discardedComparisons()>0);
                assertEquals(1, Arrays.stream(out).distinct().count());
            }
        }
    }

    @Test public void largeUniformGroupHasBoundedWorkAndSafeAppendFallback() throws Exception {
        int n = "1".equals(System.getenv("SERIES_EXTREME")) ? 50_000 : 2050;
        long[] previous = new long[n];
        Arrays.fill(previous, 0, n - 1, 4_000_000_000L);
        try (SeriesMatcher matcher = new SeriesMatcher(temp.newFile(), n)) {
            for (int i = 0; i < n; i++) add(matcher, i, 0, i);
            long start = System.nanoTime();
            long[] out = matcher.finish(() -> false, ignored -> {}, previous);
            assertTrue(matcher.rebuiltForReview());
            assertEquals(1, Arrays.stream(out).distinct().count());
            assertEquals(0, matcher.extraComparisons());
            assertTrue(matcher.verifiedCandidates() <= n*32L);
            System.out.println("UNIFORM n="+n+" elapsedMs="+(System.nanoTime()-start)/1_000_000
                    +" comparisons="+matcher.verifiedCandidates()+" extra="+matcher.extraComparisons());
        }
    }
}
