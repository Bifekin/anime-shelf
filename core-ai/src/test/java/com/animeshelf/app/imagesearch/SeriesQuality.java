package com.animeshelf.app.imagesearch;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

/** Test-only scoring. All arrays index the original fixture, regardless of replay or ID order. */
final class SeriesQuality {
    record Scores(double strictMacro, int complete, int families, int expected, int recovered,
                  int wrongStack, int ambiguousTarget, int foreign, int serious, List<Integer> worstTen) {}
    record Movement(int corrected, int sameError, int differentError, int ungrouped, int missing) {}
    record Changes(int changedRows, int cleanGroupsChanged, int cleanGroupsSplit, int lostSupplements,
                   int newSerious, Movement originalForeign) {}

    private static final long AMBIGUOUS = -1;
    private enum State { ORIGINAL, CORRECT, FOREIGN, LOOSE, MISSING, UNKNOWN }
    private static final class Group {
        final Map<Long,Integer> counts = new HashMap<>();
        long stack, family;
        int size, loose, foreign;
        boolean serious;
    }

    final Scores scores;
    private final long[] labels;
    private final State[] states;
    private final boolean[] recovered;
    private final Map<Long,Group> groups = new HashMap<>();

    SeriesQuality(long[] truth, long[] oldStack, long[] labels) {
        int n = truth.length;
        assertEquals(n, labels.length);
        assertEquals(n, oldStack.length);
        this.labels = labels;
        states = new State[n];
        recovered = new boolean[n];
        Map<Long,Integer> totals = new HashMap<>(), largest = new HashMap<>();
        Map<Long,Long> stackLabel = new HashMap<>(), stackTruth = new HashMap<>(), target = new HashMap<>();
        for (int i = 0; i < n; i++) {
            long family = truth[i], stack = oldStack[i], label = labels[i];
            assertTrue(family > 0 && stack >= 0);
            totals.merge(family, 1, Integer::sum);
            if (label <= 0) {
                assertEquals("Lost an established stack member", 0, stack);
                continue;
            }
            Group group = groups.computeIfAbsent(label, key -> new Group());
            group.counts.merge(family, 1, Integer::sum);
            group.size++;
            if (stack == 0) {
                group.loose++;
                continue;
            }
            assertTrue("Two established stacks were merged", group.stack == 0 || group.stack == stack);
            group.stack = stack;
            assertEquals("Established stack was split", label,
                    (long)stackLabel.computeIfAbsent(stack, key -> label));
            stackTruth.merge(stack, family, SeriesQuality::unique);
            target.merge(family, stack, SeriesQuality::unique);
        }

        for (Group g : groups.values()) {
            if (g.size < 2) continue;
            int best = 1, majorities = 0;
            for (var pair : g.counts.entrySet()) {
                int count = pair.getValue();
                if (count < 2) continue; // A lone true member in an unrelated group is no recall.
                long family = pair.getKey();
                largest.merge(family, count, Math::max);
                if (count * 2 > totals.get(family)) majorities++;
                if (count > best || (count == best && family < g.family)) {
                    best = count;
                    g.family = family;
                }
            }
            // The actual stack defines the target even if a different family outnumbers it.
            if (g.stack > 0) g.family = stackTruth.get(g.stack);
            g.serious = majorities >= 2;
        }

        int expected = 0, found = 0, wrong = 0, ambiguous = 0, foreign = 0;
        for (int i = 0; i < n; i++) {
            Group g = groups.get(labels[i]);
            if (oldStack[i] > 0) { states[i] = State.ORIGINAL; continue; }
            long aim = target.getOrDefault(truth[i], 0L);
            // Multiple possible old stacks or a mixed historical stack have no unique ground truth.
            if (aim == AMBIGUOUS || (aim > 0 && stackTruth.get(aim) == AMBIGUOUS)) ambiguous++;
            else if (aim > 0) {
                expected++;
                if (g != null && aim == g.stack) {
                    recovered[i] = true;
                    found++;
                }
            }
            if (g == null) states[i] = State.MISSING;
            else if (g.size < 2) states[i] = State.LOOSE;
            else if (g.family == AMBIGUOUS) states[i] = State.UNKNOWN;
            else if (g.family == truth[i]) states[i] = State.CORRECT;
            else {
                states[i] = State.FOREIGN;
                g.foreign++;
                foreign++;
                if (g.stack > 0) wrong++;
            }
        }
        int serious = 0, complete = 0, families = 0;
        List<Integer> worst = new ArrayList<>();
        for (Group g : groups.values()) {
            if (g.foreign > 0) worst.add(g.foreign);
            g.serious |= g.foreign >= 30 || (g.foreign >= 8 && g.foreign * 4 >= g.loose);
            if (g.serious) serious++;
        }
        worst.sort(Comparator.reverseOrder());
        double coverage = 0;
        for (var family : totals.entrySet()) {
            int total = family.getValue();
            if (total < 2) continue;
            int hit = largest.getOrDefault(family.getKey(), 0);
            if (hit == total) complete++;
            coverage += (double)hit / total;
            families++;
        }
        scores = new Scores(coverage / Math.max(1, families), complete, families, expected, found, wrong,
                ambiguous, foreign, serious, List.copyOf(worst.subList(0, Math.min(10, worst.size()))));
    }

    private static Long unique(Long a, Long b) { return a.equals(b) ? a : AMBIGUOUS; }

    // Match by exact member sets, not by the ID chosen to represent the result.
    Changes compareTo(SeriesQuality after) {
        assertEquals(labels.length, after.labels.length);
        Map<Long,Long> destinations = new HashMap<>();
        Set<Long> continued = new HashSet<>();
        int corrected = 0, same = 0, different = 0, loose = 0, missing = 0, lost = 0;
        for (int i = 0; i < labels.length; i++) {
            if (recovered[i] && !after.recovered[i]) lost++;
            Group from = groups.get(labels[i]);
            if (from == null) continue;
            destinations.merge(labels[i], after.labels[i], SeriesQuality::unique);
            if (!from.serious || states[i] != State.FOREIGN) continue;
            switch (after.states[i]) {
                case CORRECT -> corrected++;
                case MISSING -> missing++;
                case LOOSE -> loose++;
                default -> {
                    Group to = after.groups.get(after.labels[i]);
                    if (from.family == to.family && from.stack == to.stack) same++;
                    else different++;
                    if (to.serious) continued.add(after.labels[i]);
                }
            }
        }
        int changed = 0, cleanChanged = 0, cleanSplit = 0;
        for (var pair : groups.entrySet()) {
            Group from = pair.getValue();
            long destination = destinations.get(pair.getKey());
            Group to = after.groups.get(destination);
            if (to != null && from.size == to.size) continue;
            changed += from.size;
            if (from.size >= 2 && from.foreign == 0 && from.family > 0) {
                cleanChanged++;
                if (destination == AMBIGUOUS) cleanSplit++;
            }
        }
        return new Changes(changed, cleanChanged, cleanSplit, lost, after.scores.serious - continued.size(),
                new Movement(corrected, same, different, loose, missing));
    }
}
