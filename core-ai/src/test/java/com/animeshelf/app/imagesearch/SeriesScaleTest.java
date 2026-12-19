package com.animeshelf.app.imagesearch;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;
import com.animeshelf.app.imagesearch.SeriesMatcher.Review;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/**
 * Mechanism/throughput probe on the same deterministic features, with and without history.
 * Each family has ten images; every fifth family contains two unrelated poses with three
 * loose variants each. Only the historical run is told the four original images belong
 * together. Synthetic matches are not evidence of real-world image recognition quality.
 */
public class SeriesScaleTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static final class Input {
        final Random base = new Random(), noise = new Random();
        final byte[] dino = new byte[384 * 6], copy = new byte[512];
        final ByteBuffer header = ByteBuffer.allocate(144);

        void fill(int id, int groups) {
            int family = (id - 1) % groups, wave = (id - 1) / groups;
            boolean secondPose = family % 5 == 0 && wave % 2 == 1;
            base.setSeed(9401L + family * 87211L + (secondPose ? 32771 : 0));
            noise.setSeed(1147L + id * 51721L);
            header.putLong(0, noise.nextLong());
            header.putLong(32, noise.nextLong());
            feature(dino);
            feature(copy);
        }

        private void feature(byte[] out) {
            base.nextBytes(out);
            for (int i = 0; i < out.length; i++) out[i] = (byte) ((out[i] >> 3) + noise.nextInt(9) - 4);
        }
    }

    private static void report(String mode, int groups, long[] leaders, long nanos,
                               long visited, long checked, long reads, long bytes, String review) {
        int recovered = 0, crossed = 0;
        for (int i = groups * 4; i < leaders.length; i++) {
            if (leaders[i] == leaders[i % groups]) recovered++;
            if ((leaders[i] - 1) % groups != i % groups) crossed++;
        }
        int total = groups * 6;
        System.out.println("SERIES " + mode + " n=" + leaders.length + " elapsed_ms=" + nanos / 1_000_000L
                + " found=" + recovered + "/" + total + " wrong=" + crossed
                + " visits=" + visited + " scored=" + checked
                + " spillReadBytes=" + reads + " spillBytes=" + bytes + review);
        assertTrue("Separate synthetic families incorrectly joined", crossed == 0);
        if ("anchored".equals(mode)) assertTrue(recovered >= total * .97);
    }

    @Test public void isolatedSeriesAndLateVariants() throws Exception {
        int n = Integer.parseInt(System.getenv().getOrDefault("SERIES_SCALE", "10000"));
        int rounds = Integer.parseInt(System.getenv().getOrDefault("SERIES_ROUNDS", "1"));
        assertTrue(n == 10000 || n == 50000 || n == 100000);
        assertTrue(rounds > 0 && rounds <= 20);
        int groups = n / 10;
        Input f = new Input();
        File spool = temp.newFile();
        try (SimilarImageMatcher baseline = new SimilarImageMatcher(spool)) {
            long[] leaders = new long[n];
            long nanos = 0;
            for (int i = 0; i < n; i++) {
                f.fill(i + 1, groups);
                var item = new SimilarImageMatcher.Image(i + 1, null, f.header.array(), f.dino, f.copy);
                long start = System.nanoTime();
                leaders[i] = baseline.classify(item).id();
                nanos += System.nanoTime() - start;
            }
            report("legacy", groups, leaders, nanos, -1, baseline.verifiedCandidates(), -1, spool.length(), "");
        } finally {
            Files.deleteIfExists(spool.toPath());
        }
        for (boolean known : new boolean[]{false, true}) {
            // Mixed-order pairs, one warm-up pair before repeated measurements.
            long[][] elapsed = new long[2][rounds];
            Review[] modes = {Review.OFF, Review.FULL};
            for (int r = rounds > 1 ? -1 : 0; r < rounds; r++) {
                long[] first = null;
                for (int j = 0; j < 2; j++) {
                    int k = j ^ (r & 1);
                    Sample sample = run(n, known, modes[k], r);
                    if (r >= 0) elapsed[k][r] = sample.nanos;
                    if (first == null) first = sample.leaders;
                    else assertArrayEquals("Normal families changed", first, sample.leaders);
                }
            }
            for (int i = 0; i < modes.length; i++) {
                long[] times = elapsed[i];
                Arrays.sort(times);
                double median = (times[(rounds - 1) / 2] + times[rounds / 2]) / 2_000_000d;
                System.out.println("SERIES_PAIR " + modes[i] + " n=" + n + " known=" + known
                        + " rounds=" + rounds + " medianMs=" + median + " minMs=" + times[0] / 1e6
                        + " maxMs=" + times[rounds - 1] / 1e6);
            }
        }
    }

    private record Sample(long[] leaders, long nanos) {}

    private Sample run(int n, boolean known, Review mode, int round) throws Exception {
        int groups = n / 10;
        Input f = new Input();
        File file = temp.newFile();
        try (SeriesMatcher matcher = new SeriesMatcher(file, n, mode)) {
            long nanos = 0;
            for (int i = 0; i < n; i++) {
                f.fill(i + 1, groups);
                long start = System.nanoTime();
                matcher.add(i + 1, null, f.header.array(), f.dino, f.copy,
                        known && i < groups * 4 ? i % groups + 1 : 0);
                nanos += System.nanoTime() - start;
            }
            long start = System.nanoTime();
            long[] leaders = matcher.finish(() -> false);
            nanos += System.nanoTime() - start;
            report(known ? "anchored" : "fresh", groups, leaders, nanos,
                    matcher.visitedCandidates(), matcher.verifiedCandidates(), matcher.spoolBytesRead(), file.length(),
                    " mode=" + mode + " round=" + round + " reviewed=" + matcher.reviewedGroups()
                            + " adjusted=" + matcher.adjustedGroups() + " extra=" + matcher.extraComparisons());
            assertTrue(matcher.verifiedCandidates() <= 32L * n);
            assertTrue(matcher.visitedCandidates() <= 512L * n);
            return new Sample(leaders, nanos);
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }
}
