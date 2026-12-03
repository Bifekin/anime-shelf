package com.animeshelf.app;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Build;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Fast, zero-dependency dominant color palette extractor for anime artwork metadata cards.
 * Uses quantized 4-bit RGB histogram clustering with perceptual distance filtering.
 * Safely handles Bitmap.Config.HARDWARE and uses bulk getPixels() for minimal JNI overhead.
 */
public final class DominantPalette {
    private static final int MAX_SAMPLE_DIM = 48;
    private static final int MIN_COLOR_DIST_SQ = 42 * 42;

    private DominantPalette() {}

    public static int[] extract(Bitmap source, int maxColors) {
        if (source == null || source.isRecycled() || maxColors <= 0) return new int[0];
        int width = source.getWidth();
        int height = source.getHeight();
        if (width <= 0 || height <= 0) return new int[0];

        Bitmap software = source;
        boolean ownsSoftware = false;
        Bitmap scaled = null;
        try {
            if (Build.VERSION.SDK_INT >= 26 && source.getConfig() == Bitmap.Config.HARDWARE) {
                software = source.copy(Bitmap.Config.ARGB_8888, false);
                if (software == null) return new int[0];
                ownsSoftware = true;
            }

            Bitmap sampleTarget = software;
            int sampleW = width;
            int sampleH = height;
            if (width > MAX_SAMPLE_DIM || height > MAX_SAMPLE_DIM) {
                float scale = (float) MAX_SAMPLE_DIM / (float) Math.max(width, height);
                sampleW = Math.max(1, Math.round(width * scale));
                sampleH = Math.max(1, Math.round(height * scale));
                scaled = Bitmap.createScaledBitmap(software, sampleW, sampleH, false);
                if (scaled != null) {
                    sampleTarget = scaled;
                    sampleW = scaled.getWidth();
                    sampleH = scaled.getHeight();
                } else {
                    sampleW = width;
                    sampleH = height;
                }
            }

            int[] counts = new int[4096];
            long[] sumR = new long[4096];
            long[] sumG = new long[4096];
            long[] sumB = new long[4096];
            int totalSamples = 0;

            int pixelCount = sampleW * sampleH;
            if (pixelCount <= MAX_SAMPLE_DIM * MAX_SAMPLE_DIM * 4) {
                int[] pixels = new int[pixelCount];
                sampleTarget.getPixels(pixels, 0, sampleW, 0, 0, sampleW, sampleH);
                for (int i = 0; i < pixelCount; i++) {
                    int pixel = pixels[i];
                    if (Color.alpha(pixel) < 128) continue;
                    int r = Color.red(pixel);
                    int g = Color.green(pixel);
                    int b = Color.blue(pixel);
                    int bucket = ((r >> 4) << 8) | ((g >> 4) << 4) | (b >> 4);
                    counts[bucket]++;
                    sumR[bucket] += r;
                    sumG[bucket] += g;
                    sumB[bucket] += b;
                    totalSamples++;
                }
            } else {
                int stepX = Math.max(1, sampleW / MAX_SAMPLE_DIM);
                int stepY = Math.max(1, sampleH / MAX_SAMPLE_DIM);
                for (int y = 0; y < sampleH; y += stepY) {
                    for (int x = 0; x < sampleW; x += stepX) {
                        int pixel = sampleTarget.getPixel(x, y);
                        if (Color.alpha(pixel) < 128) continue;
                        int r = Color.red(pixel);
                        int g = Color.green(pixel);
                        int b = Color.blue(pixel);
                        int bucket = ((r >> 4) << 8) | ((g >> 4) << 4) | (b >> 4);
                        counts[bucket]++;
                        sumR[bucket] += r;
                        sumG[bucket] += g;
                        sumB[bucket] += b;
                        totalSamples++;
                    }
                }
            }

            if (totalSamples == 0) return new int[0];

            Integer[] buckets = new Integer[4096];
            int nonEmpty = 0;
            for (int i = 0; i < 4096; i++) {
                if (counts[i] > 0) buckets[nonEmpty++] = i;
            }
            Arrays.sort(buckets, 0, nonEmpty, (a, b) -> Integer.compare(counts[b], counts[a]));

            List<Integer> selected = new ArrayList<>(maxColors);
            for (int i = 0; i < nonEmpty && selected.size() < maxColors; i++) {
                int idx = buckets[i];
                int c = counts[idx];
                int avgR = (int) (sumR[idx] / c);
                int avgG = (int) (sumG[idx] / c);
                int avgB = (int) (sumB[idx] / c);
                int color = Color.rgb(avgR, avgG, avgB);
                if (isDistinct(color, selected)) {
                    selected.add(color);
                }
            }
            int[] out = new int[selected.size()];
            for (int i = 0; i < out.length; i++) out[i] = selected.get(i);
            return out;
        } finally {
            if (scaled != null && scaled != software && scaled != source && !scaled.isRecycled()) {
                scaled.recycle();
            }
            if (ownsSoftware && software != null && software != source && !software.isRecycled()) {
                software.recycle();
            }
        }
    }

    public static String toHex(int color) {
        return String.format(Locale.ROOT, "#%06X", color & 0xFFFFFF);
    }

    private static boolean isDistinct(int candidate, List<Integer> existing) {
        int r1 = Color.red(candidate), g1 = Color.green(candidate), b1 = Color.blue(candidate);
        for (int other : existing) {
            int dr = r1 - Color.red(other);
            int dg = g1 - Color.green(other);
            int db = b1 - Color.blue(other);
            if (dr * dr + dg * dg + db * db < MIN_COLOR_DIST_SQ) return false;
        }
        return true;
    }
}
