package com.animeshelf.app.imagesearch;

import java.io.BufferedReader;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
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

    private record Row(long id,long family,long oldStack,String digest,byte[] header,byte[] dino,byte[] copy) {}

    @Test public void replayAnonymousFeaturesInFiveOrders() throws Exception {
        List<Row> rows = new ArrayList<>();
        String input = System.getenv("SERIES_FIXTURE_TSV");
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

        for (String mode : List.of("baseline","fresh","append")) {
            Map<Long,Long> initial = new HashMap<>();
            for (int run = 0; run < 5; run++) {
                List<Row> replay = new ArrayList<>(rows);
                if (run == 1) Collections.reverse(replay);
                if (run > 1) Collections.shuffle(replay,new Random(3100L+run));
                long[] truth = replay.stream().mapToLong(Row::family).toArray();
                long[] groups = new long[rows.size()];
                if ("baseline".equals(mode)) {
                    try (var matcher = new SimilarImageMatcher(temp.newFile())) {
                        for (int i=0; i<replay.size(); i++) {
                            Row row = replay.get(i);
                            groups[i] = matcher.classify(new SimilarImageMatcher.Image(row.id, row.digest,
                                    row.header, row.dino, row.copy)).id();
                        }
                    }
                } else {
                    try (var matcher = new SeriesMatcher(temp.newFile(), rows.size())) {
                        for (Row row : replay) matcher.add(row.id, row.digest, row.header, row.dino, row.copy,
                                "append".equals(mode) ? row.oldStack : 0);
                        groups = matcher.finish(() -> false);
                    }
                }
                // Compare membership with a canonical ID independent of each pass's leader.
                Map<Long,Long> minimum = new HashMap<>();
                for (int i=0; i<groups.length; i++) minimum.merge(groups[i], replay.get(i).id, Math::min);
                int changed=0;
                for (int i=0; i<groups.length; i++) {
                    long id = replay.get(i).id, key = minimum.get(groups[i]);
                    if (run == 0) initial.put(id, key);
                    else if (initial.get(id) != key) changed++;
                }
                Measures result = measure(truth,groups);
                System.out.println("REPLAY "+mode+" order="+run+" differentLeader="+changed+" "+result);
                if (input == null || input.isBlank()) {
                    assertEquals(3,result.exact());
                    assertEquals(0,changed);
                }
            }
        }
    }
}
