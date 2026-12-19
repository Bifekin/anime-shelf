package com.animeshelf.app.imagesearch;

import java.io.BufferedReader;
import java.io.File;
import com.animeshelf.app.imagesearch.SeriesMatcher.Review;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/** Offline blind replay. No file names, paths, user tags or truth labels enter either scorer. */
public class SeriesEvaluationTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    record Measures(int families, double meanCoverage, int complete, int exact,
                    int displayed, int foreign, int totalShown, int serious) { }

    static Measures measure(long[] truth, long[] labels) {
        Map<Long,Integer> totals = new HashMap<>(), maximum = new HashMap<>();
        Map<Long, Map<Long,Integer>> groups = new HashMap<>();
        for (int i = 0; i < truth.length; i++) {
            totals.merge(truth[i], 1, Integer::sum);
            groups.computeIfAbsent(labels[i], ignored -> new HashMap<>()).merge(truth[i], 1, Integer::sum);
        }
        int exact = 0, displayed = 0, foreign = 0, totalShown = 0, serious = 0;
        for (var group : groups.values()) {
            int size = group.values().stream().mapToInt(Integer::intValue).sum();
            if (size < 2) continue;
            int best = 0, majorities = 0;
            for (var overlap : group.entrySet()) {
                int hit = overlap.getValue(), count = totals.get(overlap.getKey());
                maximum.merge(overlap.getKey(), hit, Math::max);
                best = Math.max(best, hit);
                if (hit == count && size == hit) exact++;
                if (hit >= 2 && hit * 2 > count) majorities++;
            }
            displayed++;
            if (majorities >= 2) serious++;
            foreign += size - best;
            totalShown += size;
        }
        int families = 0, complete = 0;
        double coverage = 0;
        for (var family : totals.entrySet()) {
            int count = family.getValue();
            if (count < 2) continue;
            families++;
            int best = maximum.getOrDefault(family.getKey(), 0);
            if (best == count) complete++;
            coverage += (double)best / count;
        }
        return new Measures(families, coverage / Math.max(1, families), complete, exact,
                displayed, foreign, totalShown, serious);
    }

    @Test public void completenessAndDirectlyUsableGroupsAreDifferent() {
        long[] truth = {1,1,1,2,2,3,4,4};
        assertEquals(new Measures(3, 2.0/3, 2, 1, 2, 1, 6, 0),
                measure(truth, new long[]{1,1,1,2,2,1,4,5}));
        assertEquals(1, measure(truth, new long[]{1,1,1,1,1,3,4,4}).serious());
    }

    @Test public void pollutionByUnrelatedSingletonsCannotDisappearFromTheScore() {
        long[] truth = new long[100], initial = new long[100], loose = new long[100];
        Arrays.fill(initial, 1);
        for (int i = 0; i < truth.length; i++) {
            truth[i] = i < 40 ? 1 : i + 1;
            loose[i] = i < 40 ? 1 : i + 1;
        }
        assertEquals(0, measure(truth, initial).serious()); // Existing multi-family metric misses this.
        var history = new long[100];
        var baseline = new SeriesQuality(truth, history, initial);
        assertEquals(1, baseline.scores.serious());
        assertEquals(60, baseline.scores.foreign());
        assertEquals(List.of(60), baseline.scores.worstTen());
        var pruned = new SeriesQuality(truth, history, loose);
        assertEquals(new SeriesQuality.Movement(0,0,0,60,0), baseline.compareTo(pruned).originalForeign());
        Arrays.fill(loose, 40, 100, 0);
        assertEquals(60, baseline.compareTo(new SeriesQuality(truth, history, loose)).originalForeign().missing());
        for (int i = 40; i < 100; i++) loose[i] = 100 + i / 4;
        var tinyGroups = new SeriesQuality(truth, history, loose);
        assertEquals(0, tinyGroups.scores.serious());
        assertEquals(60, tinyGroups.scores.foreign());
        assertEquals(60, baseline.compareTo(tinyGroups).originalForeign().differentError());
    }

    @Test public void strictRecallCountsPairsAndOnlyTheRightTargetCanEarnSupplementCredit() {
        long[] truth = {1,1,1,2,2,3,3}, stacks = {8,8,0,0,0,9,0};
        var clean = new SeriesQuality(truth, stacks, new long[]{1,1,1,4,4,6,6});
        var mixed = new SeriesQuality(truth, stacks, new long[]{1,1,6,6,1,6,1});
        assertEquals(2, clean.scores.expected());
        assertEquals(2, clean.scores.recovered());
        assertEquals(0, mixed.scores.recovered());
        assertEquals(4, mixed.scores.wrongStack());
        assertEquals(2, clean.compareTo(mixed).lostSupplements());
        assertEquals(3, clean.compareTo(mixed).cleanGroupsSplit());
        assertEquals((2d/3)/3, mixed.scores.strictMacro(), 1e-9);
        var foreignMajority = new SeriesQuality(new long[]{1,1,2,2,2}, new long[]{8,8,0,0,0},
                new long[]{1,1,1,1,1});
        assertEquals(3, foreignMajority.scores.wrongStack());
    }

    @Test public void aSplitCountsAllDescendantsAndRecognizesAChangedRepresentative() {
        long[] truth = {1,1,1,2,2}, none = new long[5];
        var merged = new SeriesQuality(truth, none, new long[]{1,1,1,1,1});
        var split = new SeriesQuality(truth, none, new long[]{1,1,1,4,4});
        assertEquals(2, merged.compareTo(split).originalForeign().corrected());
        var equivalent = new SeriesQuality(truth, none, new long[]{3,3,3,5,5});
        assertEquals(0, split.compareTo(equivalent).changedRows());
        assertEquals(5, split.compareTo(merged).changedRows());
    }

    private record Row(long id,long family,long oldStack,String digest,byte[] header,byte[] dino,byte[] copy) {}

    private List<Row> fixture(String input) throws Exception {
        List<Row> rows = new ArrayList<>();
        if (input == null || input.isBlank()) {
            for (int i = 0; i < 12; i++) {
                byte[] dino = new byte[384], header = new byte[144];
                dino[i % 3] = 100;
                header[0] = (byte)(i+1);
                rows.add(new Row(i+1, i%3+1, i<6 ? i%3+1 : 0, "d"+i, header, dino, new byte[512]));
            }
        } else {
            Base64.Decoder decoder = Base64.getDecoder();
            HashSet<Long> ids = new HashSet<>();
            try (BufferedReader in = Files.newBufferedReader(new File(input).toPath())) {
                String line;
                while ((line = in.readLine()) != null) {
                    if (line.isBlank() || line.startsWith("#")) continue;
                    String[] cols = line.split("\\t", -1);
                    assertEquals(7, cols.length);
                    long id = Long.parseLong(cols[0]);
                    assertTrue(id > 0 && ids.add(id));
                    rows.add(new Row(id, Long.parseLong(cols[1]), Long.parseLong(cols[2]),
                            cols[3].isEmpty() ? null : cols[3], decoder.decode(cols[4]),
                            decoder.decode(cols[5]), decoder.decode(cols[6])));
                }
            }
            assertFalse(rows.isEmpty());
        }

        return rows;
    }

    /** order describes the arrival order. Results are put back in fixture order before scoring. */
    private long[] replay(List<Row> rows, List<Integer> order, long[] stack, Review review,
                          int run, boolean incremental) throws Exception {
        int n = rows.size();
        if (incremental) {
            // Every established stack is complete before the first append. Two small append
            // steps exercise frozen recommendations without pretending they are user stacks.
            order = new ArrayList<>(order);
            order.sort(java.util.Comparator.comparing(i -> stack[i] == 0));
        }
        int anchored = 0;
        for (long key : stack) if (key > 0) anchored++;
        int step = Math.min(2048, Math.max(1, n / 20));
        int initial = incremental ? Math.max(Math.max(1, n - 2 * step), anchored) : n;
        long[] groups = null;
        for (int count = initial; ; count = Math.min(n, count + step)) {
            File spool = temp.newFile();
            try (SeriesMatcher matcher = new SeriesMatcher(spool, count, review)) {
                for (int i = 0; i < count; i++) {
                    int index = order.get(i);
                    Row row = rows.get(index);
                    long id = run == 5 ? 3_000_000_000L + n - index : row.id;
                    matcher.add(id, row.digest, row.header, row.dino, row.copy, stack[index]);
                }
                groups = matcher.finish(() -> false, completed -> {},
                        groups == null ? null : Arrays.copyOf(groups, count));
                if (run == 0) {
                    System.out.println("REVIEW mode=" + review + " size=" + count + " old=" + anchored
                            + " incremental=" + incremental + " reviewed=" + matcher.reviewedGroups()
                            + " adjusted=" + matcher.adjustedGroups() + " extra=" + matcher.extraComparisons()
                            + " unresolvedHubs=" + matcher.unresolvedHubs() + " replay=" + matcher.replayComparisons()
                            + " discarded=" + matcher.discardedComparisons() + " rebuilt=" + matcher.rebuiltForReview());
                }
            } finally {
                Files.deleteIfExists(spool.toPath());
            }
            if (count == n) break;
        }
        long[] result = new long[n];
        for (int i = 0; i < n; i++) {
            assertTrue("Missing member assignment", groups[i] > 0);
            result[order.get(i)] = groups[i];
        }
        return result;
    }

    private void replayLegacy(List<Row> rows, List<Integer> order, long[] truth, int run, boolean synthetic)
            throws Exception {
        long[] groups = new long[rows.size()];
        File spool = temp.newFile();
        try (var matcher = new SimilarImageMatcher(spool)) {
            for (int i : order) {
                Row row = rows.get(i);
                groups[i] = matcher.classify(new SimilarImageMatcher.Image(row.id, row.digest,
                        row.header, row.dino, row.copy)).id();
            }
        } finally {
            Files.deleteIfExists(spool.toPath());
        }
        Measures result = measure(truth, groups);
        System.out.println("REPLAY legacy order=" + run + " " + result);
        if (synthetic) assertEquals(3, result.exact());
    }

    @Test public void replayAnonymousFeaturesInFiveOrders() throws Exception {
        String input = System.getenv("SERIES_FIXTURE_TSV");
        boolean synthetic = input == null || input.isBlank();
        List<Row> rows = fixture(input);
        long[] truth = rows.stream().mapToLong(Row::family).toArray();
        for (boolean anchored : new boolean[]{false,true}) {
            long[] stacks = anchored ? rows.stream().mapToLong(Row::oldStack).toArray() : new long[rows.size()];
            Map<Review,SeriesQuality> first = new HashMap<>();
            for (int run = 0; run < 6; run++) {
                List<Integer> order = new ArrayList<>();
                for (int i = 0; i < rows.size(); i++) order.add(i);
                if (run == 1) Collections.reverse(order);
                if (run >= 2 && run < 5) Collections.shuffle(order, new Random(3100L+run));
                if (!anchored && run < 5) replayLegacy(rows, order, truth, run, synthetic);

                // OFF is the actual 3.1.0 pipeline. Compare each mode against that same order.
                long[] baseline = replay(rows, order, stacks, Review.OFF, run, false);
                SeriesQuality original = new SeriesQuality(truth, stacks, baseline);
                SeriesQuality previous = null;
                for (Review mode : Review.values()) {
                    if (run > 0 && mode != Review.OFF && mode != Review.FULL) continue;
                    long[] labels = mode == Review.OFF ? baseline : replay(rows, order, stacks, mode, run, false);
                    if (mode == Review.OBSERVE) assertArrayEquals(baseline, labels);
                    var now = mode == Review.OFF ? original : new SeriesQuality(truth, stacks, labels);
                    first.putIfAbsent(mode, now);
                    int changed = first.get(mode).compareTo(now).changedRows();
                    Measures result = measure(truth, labels);
                    System.out.println("REPLAY mode=" + mode + " old=" + anchored + " order=" + run
                            + " changedRows=" + changed + " " + result + " " + now.scores
                            + " vs310=" + original.compareTo(now));
                    if (synthetic) {
                        assertEquals(3, result.exact());
                        assertEquals(0, changed);
                    }
                    if ((mode == Review.OFF || mode == Review.FULL) && (run == 0 || run == 1 || run == 5)) {
                        var added = new SeriesQuality(truth, stacks, replay(rows, order, stacks, mode, run, true));
                        if (mode == Review.OFF) previous = added;
                        System.out.println("APPEND mode=" + mode + " old=" + anchored + " order=" + run
                                + " " + added.scores + " vsFull=" + now.compareTo(added)
                                + " vs310Append=" + previous.compareTo(added));
                        if (synthetic) assertEquals(0, now.compareTo(added).changedRows());
                    }
                }
            }
        }
    }
}
