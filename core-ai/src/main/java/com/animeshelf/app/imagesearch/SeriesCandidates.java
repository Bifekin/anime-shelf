package com.animeshelf.app.imagesearch;

import static com.animeshelf.app.imagesearch.SeriesFeatures.*;

/** Multi-probe LSH over all members. Each channel owns slots in the 32-entry shortlist. */
final class SeriesCandidates {
    static final int LIMIT = 32;
    private static final int PROBES = 8;
    private static final int EXACT_SAMPLE_BANDS = 4;
    private final SeriesFeatures data;
    private final Bins global, copy, hash, local, hint;
    private final int[] slots = new int[LIMIT], distances = new int[LIMIT];
    private int start, end, count, budget, query;
    private final int[] seen;
    final int[] selected = new int[LIMIT];
    long visited;

    SeriesCandidates(SeriesFeatures data) {
        this.data = data;
        seen = new int[data.size];
        boolean indexed = data.size > LIMIT + 1;
        global = indexed ? new Bins(5, 12, EXACT_SAMPLE_BANDS) : null;
        copy = indexed ? new Bins(5, 12, EXACT_SAMPLE_BANDS) : null;
        hash = indexed ? new Bins(4, 15, 0) : null;
        local = indexed ? new Bins(4, 15, 0) : null;
        hint = indexed ? new Bins(1, 14, 0) : null;
    }

    private static final class Bins {
        final int bands, bits, mask, exact;
        final int[] entries;
        Bins(int bands, int bits, int samples) {
            this.bands = bands;
            exact = bands + samples;
            this.bits = bits;
            this.mask = (1 << bits) - 1;
            this.entries = new int[exact * (1 << bits) * PROBES];
        }
        int base(int band, long value, long sampled) {
            long key = band < bands ? value >>> (band * bits) : sampled >>> ((band - bands) * bits);
            return ((band << bits) + ((int) key & mask)) * PROBES;
        }
        void insert(long value, long sampled, int encoded) {
            if (value == 0) return;
            for (int band = 0; band < exact; band++) {
                int offset = base(band, value, sampled);
                // Input is ordered by content fingerprint, independent of arrival time.
                for (int k = offset; k < offset + PROBES; k++) {
                    if (entries[k] == 0) {
                        entries[k] = encoded;
                        break;
                    }
                }
            }
        }
    }

    void add(int i) {
        if (data.size <= LIMIT + 1) return;
        global.insert(data.signs[GLOBAL][i], data.sampled[GLOBAL][i], i + 1);
        copy.insert(data.signs[SSCD][i], data.sampled[SSCD][i], i + 1);
        hash.insert(data.signs[HASH][i], 0, i + 1);
        hint.insert(data.hints[i], 0, i + 1);
        for (int x = MEAN; x < LANES; x++) {
            long sig = data.signs[x][i];
            if (sig == 0) continue;
            boolean duplicate = false;
            for (int y = MEAN; y < x; y++) if (data.signs[y][i] == sig) duplicate = true;
            if (!duplicate) local.insert(sig, 0, (i << 3) + x);
        }
    }

    int find(int i) {
        count = 0;
        if (data.size <= LIMIT + 1) {
            for (int j = 0; j < data.size; j++) if (i != j) selected[count++] = j;
            return count;
        }
        query = i;
        collect(copy, SSCD, 9, 176, 2);
        collect(global, GLOBAL, 9, 144, 1);
        collect(hash, HASH, 4, 32, 0);
        collect(local, MEAN, 7, 152, 1);
        collect(hint, -1, 3, 8, 0);
        return count;
    }

    // Probe the original keys in *all* bands before spending the remaining budget on neighbours.
    private void collect(Bins bins, int channel, int quota, int visits, int radius) {
        budget = visits;
        start = end = count;
        int last = bins == local ? LANES : channel + 1;
        for (int d = 0; d <= radius && budget > 0; d++) {
            if (d > 0 && end == start + quota && distances[end - 1] <= 9) break;
            int flips = d == 0 ? 1 : bins.bits;
            for (int bit = 0; bit < flips && budget > 0; bit++) {
                int mask = d == 0 ? 0 : 1 << bit;
                for (int second = d == 2 ? bit + 1 : -1; second < (d == 2 ? bins.bits : 0) && budget > 0; second++) {
                    int delta = second < 0 ? mask : mask | (1 << second);
                    for (int lane = channel; lane < last && budget > 0; lane++) {
                        long sig = lane < 0 ? data.hints[query] : data.signs[lane][query];
                        if (sig == 0) continue;
                        long sample = bins.exact == bins.bands ? 0 : data.sampled[lane][query];
                        // Probe independent coordinate signs exactly, spending only the
                        // remaining budget on random-projection neighbours.
                        int bands = d == 0 ? bins.exact : bins.bands;
                        for (int band = 0; band < bands && budget > 0; band++) {
                            int offset = bins.base(band, sig, sample) ^ (delta * PROBES);
                            visit(bins, offset, lane, sig, quota);
                        }
                    }
                }
            }
        }
        for (int k = start; k < end; k++) {
            int j = slots[k];
            seen[j] = query + 1;
            selected[count++] = j;
        }
    }

    private void visit(Bins bins, int offset, int lane, long sig, int quota) {
        for (int k = offset; k < offset + PROBES && budget > 0; k++) {
            int encoded = bins.entries[k];
            if (encoded == 0) return;
            visited++;
            budget--;
            int j = bins == local ? encoded >>> 3 : encoded - 1;
            if (j == query || seen[j] == query + 1) continue;
            int distance;
            if (lane < 0) {
                if (data.hints[j] != sig) continue;
                distance = Long.bitCount(data.signs[GLOBAL][query] ^ data.signs[GLOBAL][j]);
            } else {
                int other = bins == local ? encoded & 7 : lane;
                distance = Long.bitCount(sig ^ data.signs[other][j]);
                // Cheap angular tests before fetching either full descriptor. A filename
                // hint has its own quota and can still request a low-similarity pair.
                int cutoff = bins == local ? 14 : bins == copy ? 22 : bins == hash ? 14 : 21;
                if (distance > cutoff) continue;
                // An independent set of coordinate signs reduces accidental collisions in
                // crowded projection buckets. Keep very close projections unconditionally.
                if (lane != HASH) {
                    int sample = Long.bitCount(data.sampled[lane][query] ^ data.sampled[other][j]);
                    if (distance > 9 && sample > (bins == local ? 18 : 22)) continue;
                    distance += sample;
                }
            }
            if (end == start + quota && distance >= distances[end - 1]) continue;
            int pos = start;
            while (pos < end && slots[pos] != j) pos++;
            if (pos < end && distance >= distances[pos]) continue;
            if (pos == end) {
                if (end < start + quota) end++;
                pos = end - 1;
            }
            while (pos > start && distance < distances[pos - 1]) {
                distances[pos] = distances[pos - 1];
                slots[pos] = slots[pos - 1];
                pos--;
            }
            slots[pos] = j;
            distances[pos] = distance;
        }
    }
}
