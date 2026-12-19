package com.animeshelf.app.imagesearch;

import java.io.IOException;
import static com.animeshelf.app.imagesearch.SimilarImageMatcher.HEADER;
import static com.animeshelf.app.imagesearch.SeriesFeatures.*;

/** Ranking for grouping only. A match is never proof that a file can be removed. */
final class SeriesSimilarity {
    static final int REPRESENTATIVE = 760;
    private final SeriesFeatures data;
    private final byte[] left = new byte[RECORD], right = new byte[RECORD];
    private final float[] matches = new float[LANES * LANES];
    private int loaded = -1;
    long verified;
    // Non-zero only when matched corners alone allowed a pair through the gate.
    byte regional;
    // Pair eligibility is checked before name, vote and locked-group bonuses.
    boolean weakSupplement;

    SeriesSimilarity(SeriesFeatures data) { this.data = data; }

    int score(int i, int j) throws IOException {
        return score(i, j, 0);
    }

    int score(int i, int j, int commonCorners) throws IOException {
        if (loaded != i) {
            data.read(i, left);
            loaded = i;
        }
        data.read(j, right);
        verified++;
        float semantic = data.cosine(i, left, GLOBAL, j, right, GLOBAL);
        float copy = data.cosine(i, left, SSCD, j, right, SSCD);
        boolean hint = data.hints[i] != 0 && data.hints[i] == data.hints[j];
        long a = data.signs[HASH][i], b = data.signs[HASH][j];
        int distance = a == 0 || b == 0 ? 64 : Long.bitCount(a ^ b);
        float color = 0;
        if (distance <= 8) {
            int dot = 0;
            for (int p = 80; p < HEADER; p++) dot += left[p] * right[p];
            color = dot / (127f * 127);
        }

        // A repeated frame/background must not contribute multiple votes. Require distinct
        // source and target corners with different content for the second vote.
        float local = 0, independent = 0, crop = 0;
        int matchedCorners = 0;
        regional = 0;
        weakSupplement = false;
        if (copy < .83f && semantic < .94f) {
            int bestX = -1, bestY = -1;
            for (int x = MEAN; x < LANES; x++) {
                if (data.signs[x][i] == 0 || (commonCorners & (1 << x)) != 0) continue;
                for (int y = MEAN; y < LANES; y++) {
                    if (data.signs[y][j] == 0 || (commonCorners & (1 << y)) != 0
                            || signatureDistance(i, x, j, y) > 18) continue;
                    float sim = data.cosine(i, left, x, j, right, y);
                    if (x == MEAN || y == MEAN) {
                        if (x != y) crop = Math.max(crop, sim);
                    } else {
                        matches[x * LANES + y] = sim;
                        if (sim >= .77f) matchedCorners |= (1 << x) | (1 << y);
                        if (sim > local) {
                            local = sim;
                            bestX = x;
                            bestY = y;
                        }
                    }
                }
            }
            for (int x = CORNER; x < LANES; x++) {
                for (int y = CORNER; y < LANES; y++) {
                    int slot = x * LANES + y;
                    float sim = matches[slot];
                    matches[slot] = 0;
                    if (bestX >= 0 && sim > independent && signatureDistance(i, x, i, bestX) >= 5
                            && signatureDistance(j, y, j, bestY) >= 5) independent = sim;
                }
            }
        }
        boolean shape = distance <= 6 && color >= .88f && (semantic >= .65f || copy >= .45f)
                || distance <= 4 && color >= .90f && (semantic >= .55f || copy >= .35f);
        boolean direct = semantic >= .82f || copy >= .69f || (semantic >= .61f && copy >= .38f);
        boolean regions = local >= .85f && independent >= .77f && (semantic >= .38f || copy >= .20f)
                || crop >= .89f && (semantic >= .42f || copy >= .26f);
        boolean related = hint && (semantic >= .69f || copy >= .54f) && (local >= .70f || copy >= .28f);
        if (!direct && !regions && !shape && !related) return 0;
        if (data.stacks[j] > 0 && data.stacks[i] == 0) {
            // Keep shape, crop and independent-corner evidence. Tighten only the
            // borderline whole-image and name-assisted routes into a real stack.
            boolean clear = semantic >= .84f || copy >= .71f || (semantic >= .64f && copy >= .41f);
            boolean sequence = hint && (semantic >= .72f || copy >= .57f)
                    && (local >= .73f || copy >= .31f);
            weakSupplement = !clear && !sequence && !shape && !regions;
        }
        if (regions && !direct && !shape && !related && crop < .89f)
            regional = (byte) matchedCorners;

        float whole = Math.max(semantic, copy) * .78f + Math.max(0, semantic) * .12f + Math.max(0, copy) * .10f;
        float regional = regions ? Math.max(.48f * local + .38f * independent, .84f * crop) : 0;
        float confidence = Math.max(whole, regional) + (shape ? .04f : 0) + (hint ? .026f : 0);
        return Math.max(1, Math.round(confidence * 1000));
    }

    private int signatureDistance(int i, int lane1, int j, int lane2) {
        return Long.bitCount(data.signs[lane1][i] ^ data.signs[lane2][j]);
    }
}
