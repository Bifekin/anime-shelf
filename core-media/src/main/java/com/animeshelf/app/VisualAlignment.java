package com.animeshelf.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Finds scale and translation supported by distinctive points in both images. */
public final class VisualAlignment {
    private static final float ERROR = .015f;
    private static final int MIN_MATCHES = 7, MAX_MATCHES = 64;

    public record Box(float left, float top, float right, float bottom) {}
    public record Evidence(Box query, Box match, int inliers, float coverage, float agreement, boolean reframed) {}

    public static final float WHOLE_MIN_SEMANTIC = .61f, WHOLE_MIN_COPY = .38f;

    public static boolean copyEvidence(VisualFingerprint.Similarity fingerprint, Evidence evidence, float copyScore) {
        if (fingerprint.identical() && copyScore>=.75f) return true;
        if (fingerprint.wholeDistance()<=8 && fingerprint.colors()>.84f && copyScore>=.79f) return true;
        if (evidence==null || evidence.inliers()<10 || evidence.agreement()<.72f) return false;
        // When framing is unchanged, a shared background can provide nearly all of the inliers.
        if (!evidence.reframed()) return copyScore>=.82f && evidence.agreement()>=.80f;
        return copyScore>=.55f || (evidence.agreement()>=.87f && fingerprint.regionDistance()<=13);
    }

    public static boolean hasDisplayEvidence(boolean crop, VisualFingerprint.Similarity fingerprint,
                                             Evidence alignment, float semantic, float copy) {
        if (fingerprint.identical()) return true;
        if (alignment != null && alignment.inliers() >= 8 && alignment.agreement() >= .54f) return true;
        if (alignment != null && alignment.inliers() >= 12 && alignment.agreement() >= .42f && copy >= .42f) return true;
        if (crop) return semantic >= .85f || copy >= .67f
                || (semantic >= .58f && copy >= .235f && semantic + copy >= .92f);
        return semantic >= .82f || copy >= .69f || (semantic >= WHOLE_MIN_SEMANTIC && copy >= WHOLE_MIN_COPY)
                || (fingerprint.wholeDistance() <= 6 && fingerprint.colors() >= .88f && (semantic >= .65f || copy >= .45f))
                || (fingerprint.wholeDistance() <= 4 && fingerprint.colors() >= .90f && (semantic >= .55f || copy >= .35f));
    }
    private record Match(VisualFingerprint.Point query, VisualFingerprint.Point image, int distance) {}
    private record Transform(float scale, float x, float y) {
        boolean fits(Match match) {
            float dx = scale * match.query.x() + x - match.image.x();
            float dy = scale * match.query.y() + y - match.image.y();
            float limit = ERROR * Math.min(1, scale);
            return dx * dx + dy * dy < limit * limit;
        }
    }

    public static Evidence verify(VisualFingerprint.Frame query, List<VisualFingerprint.Point> queryPoints,
                           VisualFingerprint.Frame image, List<VisualFingerprint.Point> imagePoints) {
        List<Match> matches = matches(queryPoints, imagePoints);
        if (matches.size() < MIN_MATCHES) return null;
        Transform best = null;
        int support = MIN_MATCHES - 1;
        for (int i = 0; i < matches.size(); i++) for (int j = i + 1; j < matches.size(); j++) {
            Match first = matches.get(i), second = matches.get(j);
            float x = first.query.x() - second.query.x(), y = first.query.y() - second.query.y();
            float separation = x * x + y * y;
            if (separation < .0144f) continue;
            float scale = (x * (first.image.x() - second.image.x()) + y * (first.image.y() - second.image.y())) / separation;
            if (scale < .12f || scale > 8) continue;
            Transform transform = new Transform(scale,
                    (first.image.x() + second.image.x() - scale * (first.query.x() + second.query.x())) / 2,
                    (first.image.y() + second.image.y() - scale * (first.query.y() + second.query.y())) / 2);
            int count = 0;
            for (Match match : matches) if (transform.fits(match)) count++;
            if (count > support) {
                support = count;
                best = transform;
            }
        }
        if (best == null) return null;
        List<Match> inliers = new ArrayList<>();
        for (Match match : matches) if (best.fits(match)) inliers.add(match);
        float qEdge = Math.max(query.width(), query.height()), iEdge = Math.max(image.width(), image.height());
        Box q = bounds(inliers, true, qEdge / query.width(), qEdge / query.height());
        Box m = bounds(inliers, false, iEdge / image.width(), iEdge / image.height());
        if (area(q) < .035f || area(m) < .022f || occupied(inliers, qEdge, query) < 4) return null;
        best = refine(inliers);
        float agreement = agreement(query, image, best);
        if (agreement < .29f) return null;
        boolean reframed=Math.abs(1-best.scale)>.095f || Math.max(Math.abs(best.x),Math.abs(best.y))>.065f;
        return new Evidence(q, m, support, (float) Math.sqrt(area(q) * area(m)), agreement, reframed);
    }

    private static List<Match> matches(List<VisualFingerprint.Point> query, List<VisualFingerprint.Point> image) {
        int[] reverseDistance = new int[image.size()], reverse = new int[image.size()];
        int[] forward = new int[query.size()], distances = new int[query.size()];
        Arrays.fill(reverseDistance, 129);
        Arrays.fill(forward, -1);
        for (int qi = 0; qi < query.size(); qi++) {
            VisualFingerprint.Point point = query.get(qi);
            int best = 129, second = 129, bestIndex = -1;
            for (int ii = 0; ii < image.size(); ii++) {
                int distance = point.distance(image.get(ii));
                if (distance < reverseDistance[ii]) {
                    reverseDistance[ii] = distance;
                    reverse[ii] = qi;
                }
                if (distance < best) {
                    if (bestIndex >= 0 && !near(image.get(bestIndex), image.get(ii))) second = best;
                    best = distance;
                    bestIndex = ii;
                } else if (distance < second && !near(image.get(bestIndex), image.get(ii))) second = distance;
            }
            if (best <= 43 && best < .86f * second) {
                forward[qi] = bestIndex;
                distances[qi] = best;
            }
        }
        List<Match> candidates = new ArrayList<>();
        for (int i = 0; i < forward.length; i++) {
            int j = forward[i];
            if (j >= 0 && near(query.get(reverse[j]), query.get(i)))
                candidates.add(new Match(query.get(i), image.get(j), distances[i]));
        }
        candidates.sort(Comparator.comparingInt(Match::distance));
        List<Match> unique = new ArrayList<>();
        for (Match match : candidates) {
            boolean duplicate = false;
            for (Match prior : unique) {
                if (near(prior.query, match.query) || near(prior.image, match.image)) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) unique.add(match);
            if (unique.size() == MAX_MATCHES) break;
        }
        return unique;
    }

    private static boolean near(VisualFingerprint.Point a, VisualFingerprint.Point b) {
        return Math.abs(a.x() - b.x()) < .018f && Math.abs(a.y() - b.y()) < .018f;
    }

    private static Box bounds(List<Match> inliers, boolean query, float widthFactor, float heightFactor) {
        float left = 1, top = 1, right = 0, bottom = 0;
        for (Match match : inliers) {
            VisualFingerprint.Point point = query ? match.query : match.image;
            float x = point.x() * widthFactor, y = point.y() * heightFactor;
            left = Math.min(left, x); top = Math.min(top, y);
            right = Math.max(right, x); bottom = Math.max(bottom, y);
        }
        return new Box(left, top, right, bottom);
    }

    private static float area(Box box) {
        return (box.right - box.left) * (box.bottom - box.top);
    }

    private static int occupied(List<Match> inliers, float edge, VisualFingerprint.Frame query) {
        int mask = 0;
        for (Match match : inliers) {
            int x = Math.min(3, (int) (match.query.x() * edge * 4 / query.width()));
            int y = Math.min(3, (int) (match.query.y() * edge * 4 / query.height()));
            mask |= 1 << (4 * y + x);
        }
        return Integer.bitCount(mask);
    }

    private static Transform refine(List<Match> inliers) {
        float qx = 0, qy = 0, ix = 0, iy = 0;
        for (Match match : inliers) {
            qx += match.query.x(); qy += match.query.y();
            ix += match.image.x(); iy += match.image.y();
        }
        qx /= inliers.size(); qy /= inliers.size(); ix /= inliers.size(); iy /= inliers.size();
        float cross = 0, squared = 0;
        for (Match match : inliers) {
            float x = match.query.x() - qx, y = match.query.y() - qy;
            cross += x * (match.image.x() - ix) + y * (match.image.y() - iy);
            squared += x * x + y * y;
        }
        float scale = cross / squared;
        return new Transform(scale, ix - scale * qx, iy - scale * qy);
    }

    // Count the fraction of visible texture supported across the overlap, including outside the keypoint boxes.
    private static float agreement(VisualFingerprint.Frame query, VisualFingerprint.Frame image, Transform transform) {
        float qEdge = Math.max(query.width(), query.height()), iEdge = Math.max(image.width(), image.height());
        float scale = iEdge * transform.scale / qEdge;
        float step = Math.max(2, Math.round(qEdge / 42));
        float radius = Math.max(2, 2 / scale);
        int support = 0, texture = 0;
        for (float y = radius; y < query.height() - radius - 1; y += step)
            for (float x = radius; x < query.width() - radius - 1; x += step) {
                float ix = x * scale + transform.x * iEdge, iy = y * scale + transform.y * iEdge;
                float ir = radius * scale;
                if (ix < ir || iy < ir || ix >= image.width() - ir - 1 || iy >= image.height() - ir - 1) continue;
                float qx = brightness(query, x + radius, y) - brightness(query, x - radius, y);
                float qy = brightness(query, x, y + radius) - brightness(query, x, y - radius);
                float mx = brightness(image, ix + ir, iy) - brightness(image, ix - ir, iy);
                float my = brightness(image, ix, iy + ir) - brightness(image, ix, iy - ir);
                float qa = qx * qx + qy * qy, ma = mx * mx + my * my;
                if (Math.max(qa, ma) < 180) continue;
                texture++;
                if (Math.min(qa, ma) >= 24 && qx * mx + qy * my >= .77 * Math.sqrt(qa * ma)) support++;
            }
        return texture >= 16 ? support / (float) texture : 0;
    }

    private static float brightness(VisualFingerprint.Frame frame, float x, float y) {
        int left = (int) x, top = (int) y;
        float fx = x - left, fy = y - top;
        int offset = top * frame.width() + left;
        float a = gray(frame.rgb()[offset]) * (1 - fx) + gray(frame.rgb()[offset + 1]) * fx;
        int bottom = offset + frame.width();
        float b = gray(frame.rgb()[bottom]) * (1 - fx) + gray(frame.rgb()[bottom + 1]) * fx;
        return a * (1 - fy) + b * fy;
    }

    private static int gray(int rgb) {
        int value = ((rgb >>> 16 & 255) * 77 + (rgb >>> 8 & 255) * 150 + (rgb & 255) * 29) >> 8;
        return 255 - ((255 - value) * (rgb >>> 24) + 127) / 255;
    }
}
