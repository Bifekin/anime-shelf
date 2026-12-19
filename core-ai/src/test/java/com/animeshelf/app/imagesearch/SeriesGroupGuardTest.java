package com.animeshelf.app.imagesearch;

import com.animeshelf.app.imagesearch.SeriesMatcher.Review;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/** Controlled visual counterexamples. No names, tags, sources or ground truth enter the matcher. */
public class SeriesGroupGuardTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private record Image(byte[] dino, byte[] copy, long stack, long hash) {}
    private record Run(long[] labels, int reviewed, int changed, long extra) {}

    private Run match(Image[] rows, Review mode, boolean reverse) throws Exception {
        return match(rows, mode, reverse, null);
    }

    private Run match(Image[] rows, Review mode, boolean reverse, long[] previous) throws Exception {
        try (SeriesMatcher matcher = new SeriesMatcher(temp.newFile(), rows.length, mode)) {
            for (int p = 0; p < rows.length; p++) {
                int i = reverse ? rows.length - p - 1 : p;
                Image row = rows[i];
                // Unique raster key. Hash gives the large fixtures a common retrieval bucket;
                // all palette bins are zero so a hash hit alone cannot pass shape verification.
                byte[] header = ByteBuffer.allocate(144).putLong(i + 1L).putLong(32, row.hash).array();
                matcher.add(i + 1L, null, header, row.dino, row.copy, row.stack);
            }
            long[] labels = matcher.finish(() -> false, ignored -> {}, previous);
            assertEquals(rows.length, labels.length);
            if (reverse) {
                long[] ordered = new long[labels.length];
                for (int i = 0; i < labels.length; i++) ordered[i] = labels[labels.length-1-i];
                labels = ordered;
            }
            for (long leader : labels) {
                assertTrue(leader >= 1 && leader <= labels.length);
                assertEquals(leader, labels[(int) leader - 1]);
            }
            return new Run(labels, matcher.reviewedGroups(), matcher.adjustedGroups(), matcher.extraComparisons());
        }
    }

    private static Image template(int axis, int variation, int noise) {
        byte[] dino = new byte[384];
        dino[0] = 86;
        if (axis > 0) dino[axis] = 51;
        dino[variation + 32] = (byte) noise;
        return new Image(dino, null, 0, 123);
    }

    private static Image[] mixed(int singles) {
        // Each family has seven close peers and one weak link to a very generic centre.
        // Different families have cosine ~.74, below the standalone semantic gate.
        Image[] rows = new Image[33+singles];
        rows[0] = template(0, 0, 0);
        for (int i = 1; i <= 32; i++) rows[i] = template(1+(i-1)%4, i, 3);
        for (int i = 33; i < rows.length; i++) rows[i] = template(5+i-33, i, 3);
        return rows;
    }

    private static void assertOne(long[] labels) {
        for (long label : labels) assertEquals(labels[0], label);
    }

    private static void assertFamilies(long[] labels, int start, int families, int copies) {
        for (int i = 0; i < families; i++) {
            for (int j = 1; j < copies; j++)
                assertEquals("split family " + i, labels[start+i], labels[start+i+j*families]);
        }
        assertTrue("all works still mixed", Arrays.stream(labels, start, start+families).distinct().count() >= 2);
        for (long id : labels)
            assertTrue("review hid a singleton", Arrays.stream(labels).filter(l -> l == id).count() >= 2);
    }

    @Test public void independentFamiliesAroundOneHubSplitWithoutLosingMembers() throws Exception {
        Image[] rows = mixed(0);
        Run original = match(rows, Review.OFF, false);
        assertOne(original.labels);
        Run observation = match(rows, Review.OBSERVE, false);
        assertArrayEquals(original.labels, observation.labels);
        assertEquals(0, observation.changed);
        assertTrue(observation.reviewed > 0);
        Run result = match(rows, Review.FULL, false);
        assertEquals(1, result.changed);
        assertFamilies(result.labels, 1, 4, 8);
        assertArrayEquals(result.labels, match(rows, Review.FULL, true).labels);
    }

    private static Image[] doublePivot() {
        Image[] rows = new Image[33];
        rows[0] = template(0, 0, 0);
        byte[] pivot = new byte[384];
        pivot[0] = 94;
        pivot[1] = pivot[2] = 8;
        pivot[3] = 18;
        rows[1] = new Image(pivot, null, 0, 123);
        for (int i = 2; i < 14; i++) rows[i] = template(1+i%2, i, 16);
        for (int i = 14; i < rows.length; i++) rows[i] = template(i, i, 16);
        return rows;
    }

    @Test public void twoWeakLinksAndManyUnrelatedSinglesDoNotEraseTheTwoRealFamilies() throws Exception {
        Image[] rows = doublePivot();
        assertOne(match(rows, Review.OFF, false).labels);
        long[] labels = match(rows, Review.FULL, false).labels;
        assertFamilies(labels, 2, 2, 6);
        for (int i = 14; i < rows.length; i++) assertEquals(labels[0], labels[i]);
    }

    @Test public void boundedCandidateSearchDoesNotHideAnUnsupportedTail() throws Exception {
        Image[] rows = mixed(48);
        assertOne(match(rows, Review.OFF, false).labels);
        long[] labels = match(rows, Review.FULL, false).labels;
        for (int i = 33; i < rows.length; i++) assertEquals(labels[0], labels[i]);
        for (int i = 5; i <= 32; i++) assertEquals(labels[i-4], labels[i]);
    }

    @Test public void cachedRecommendationAndAnActualUserStackAreDifferentAfterAppend() throws Exception {
        Image[] rows = mixed(0);
        long[] original = match(Arrays.copyOf(rows, 32), Review.OFF, false).labels;
        assertOne(original);
        long[] previous = Arrays.copyOf(original, 33); // 32 cached rows and one newly indexed variant
        long[] full = match(rows, Review.FULL, false).labels;
        assertFamilies(full, 1, 4, 8);
        assertArrayEquals(full, match(rows, Review.FULL, false, previous).labels);

        // With the same vectors and leaders but an explicit stack, only the new image is mutable.
        for (int i = 0; i < 32; i++) {
            Image row = rows[i];
            rows[i] = new Image(row.dino, row.copy, 101, row.hash);
        }
        assertOne(match(rows, Review.FULL, false, previous).labels);
    }

    @Test public void genuineSharedArtworkSurvivesMultiplePosesAndSizeBoundaries() throws Exception {
        for (int n : new int[]{15,16,17,23,24,25,31,32,33,34,63,64,65,240}) {
            Image[] rows = new Image[n];
            for (int i = 0; i < n; i++) {
                Image pose = template(i == 0 ? 0 : 1+i%4, i, 5);
                byte[] copy = new byte[512];
                copy[0] = 99;
                copy[i+1] = 20;
                rows[i] = new Image(pose.dino, copy, 0, pose.hash);
            }
            Run original = match(rows, Review.OFF, false);
            assertOne(original.labels);
            Run result = match(rows, Review.FULL, false);
            assertArrayEquals("size " + n, original.labels, result.labels);
            assertEquals(0, result.changed);
            if (result.reviewed == 0) assertEquals(0, result.extra);
        }
    }

    @Test public void nonCoverOldMemberAloneSupportsLateVariants() throws Exception {
        checkOldSupport(1);
        checkOldSupport(4);
    }

    private void checkOldSupport(int references) throws Exception {
        Image[] rows = new Image[80];
        for (int i = 0; i < rows.length; i++) {
            byte[] dino = new byte[384];
            int pose = i < 64 ? i : 63 - i % references;
            dino[pose] = 100;
            dino[100+i] = 4;
            rows[i] = new Image(dino, null, i < 64 ? 72 : 0, pose >= 64-references ? pose : 0);
        }
        Run original = match(rows, Review.OFF, false);
        assertOne(original.labels);
        assertArrayEquals(original.labels, match(rows, Review.FULL, true).labels);
    }

    // Two independent corner patterns occur in every frame. Poses in one work form
    // a connected arc. Between works, only those two corners explain the .86 link.
    private static Image[] sharedFrame(boolean realCopyEvidence) {
        Image[] rows = new Image[24];
        for (int i = 0; i < rows.length; i++) {
            int family = i % 2;
            byte[] dino = new byte[6*384];
            dino[0] = dino[1+family] = 70;
            dino[3+family] = (byte) (9*(i/2-6));
            for (int x = 0; x < 384; x++) {
                dino[2*384+x] = (byte) ((Integer.bitCount(x & 3) & 1) == 0 ? 6 : -6);
                dino[3*384+x] = (byte) ((Integer.bitCount(x & 19) & 1) == 0 ? 6 : -6);
            }
            byte[] copy = null;
            if (realCopyEvidence) {
                copy = new byte[512];
                copy[0] = 100;
                copy[1+i] = 10;
            }
            rows[i] = new Image(dino, copy, 0, 123);
        }
        return rows;
    }

    @Test public void commonCornersCanExplainAFalseBridgeButCannotOverrideCopyEvidence() throws Exception {
        Image[] rows = sharedFrame(false);
        assertOne(match(rows, Review.OFF, false).labels);
        assertOne(match(rows, Review.SPLIT, false).labels);
        assertFamilies(match(rows, Review.REGION, false).labels, 0, 2, 12);
        assertFamilies(match(rows, Review.FULL, false).labels, 0, 2, 12);
        assertOne(match(sharedFrame(true), Review.FULL, false).labels);
    }

    @Test public void compareReviewModesAndNeverLoseTheUnresolvedSixtySingles() throws Exception {
        Image[] singles = new Image[100];
        for (int i = 0; i < singles.length; i++) singles[i] = template(i < 40 ? 0 : i-39, i, 3);
        compare("one40+60", singles, 0, 1, 40);
        compare("four8", mixed(0), 1, 4, 8);
        compare("four8+48", mixed(48), 1, 4, 8);
        compare("two6+19", doublePivot(), 2, 2, 6);
        compare("template", sharedFrame(false), 0, 2, 12);
    }

    private void compare(String example, Image[] rows, int start, int families, int width) throws Exception {
        long[] truth = new long[rows.length];
        for (int i = 0; i < truth.length; i++) {
            boolean inFamily = i >= start && i < start + families * width;
            truth[i] = inFamily ? 1 + (i-start)%families : 1000+i;
        }
        for (Review mode : Review.values()) {
            Run run = match(rows, mode, false);
            SeriesQuality.Scores q = new SeriesQuality(truth, new long[rows.length], run.labels).scores;
            System.out.println("GUARD " + example + " " + mode + " complete=" + q.complete() + "/" + q.families()
                    + " foreign=" + q.foreign() + " serious=" + q.serious()
                    + " reviewed=" + run.reviewed + " changed=" + run.changed + " extra=" + run.extra);
            assertEquals(families, q.complete());
            if (families == 1) {
                assertOne(run.labels);
                assertEquals(60, q.foreign());
                assertEquals(1, q.serious());
            }
        }
    }
}
