package com.animeshelf.app;

/** Pixel sizes for still images. Callers supply dimensions in display orientation. */
public final class ThumbnailSizePolicy {
    private static final int[] EDGES = {200, 320, 512, 768, 1080, 1440, 1920, 2048};
    private static final int MAX_EDGE = EDGES[EDGES.length - 1];

    private ThumbnailSizePolicy() {}

    /** Requested long edge, or zero if the tile is not measured or upgrades are disabled. */
    public static int target(int srcW, int srcH, int viewW, int viewH, boolean fit, int maxPixels) {
        if (viewW <= 0 || viewH <= 0 || maxPixels <= 0) return 0;
        if (srcW <= 0 || srcH <= 0) {
            // No file probe during binding. Assume a square until the decoder has real dimensions.
            return boundedEdge(MAX_EDGE, MAX_EDGE, bucket(Math.max(viewW, viewH)), maxPixels);
        }
        int major = Math.max(srcW, srcH);
        // Round up before bucketing without promoting exact boundaries due to float error.
        long byWidth = ((long) viewW * major + srcW - 1) / srcW;
        long byHeight = ((long) viewH * major + srcH - 1) / srcH;
        long needed = fit ? Math.min(byWidth, byHeight) : Math.max(byWidth, byHeight);
        return boundedEdge(major, Math.min(srcW, srcH), bucket(needed), maxPixels);
    }

    public static boolean sufficient(int actualW, int actualH, int target) {
        return actualW > 0 && actualH > 0 && target > 0
                && 100L * Math.max(actualW, actualH) >= 95L * target;
    }

    /** Recheck bounds using the decoder header even when the stored dimensions are stale. */
    public static int[] decodedSize(int srcW, int srcH, int target, int maxPixels) {
        if (srcW <= 0 || srcH <= 0 || target <= 0 || maxPixels <= 0) return new int[]{1, 1};
        int major = Math.max(srcW, srcH);
        int minor = Math.min(srcW, srcH);
        int edge = boundedEdge(major, minor, target, maxPixels);
        int other = shortEdge(major, minor, edge);
        return srcW >= srcH ? new int[]{edge, other} : new int[]{other, edge};
    }

    private static int bucket(long needed) {
        for (int edge : EDGES) if (edge >= needed) return edge;
        return MAX_EDGE;
    }

    private static int shortEdge(int major, int minor, int edge) {
        return Math.max(1, (int) (((long) minor * edge + major / 2) / major));
    }

    private static int boundedEdge(int major, int minor, int requested, int maxPixels) {
        int high = Math.min(major, Math.min(requested, MAX_EDGE));
        if (high * shortEdge(major, minor, high) <= maxPixels) return high;
        // Only the over-budget path needs a search. Both rounded edges stay in [1, 2048].
        int low = 1;
        while (low < high) {
            int mid = (low + high + 1) / 2;
            if (mid * shortEdge(major, minor, mid) <= maxPixels) low = mid;
            else high = mid - 1;
        }
        return low;
    }
}
