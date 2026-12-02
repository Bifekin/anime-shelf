package com.animeshelf.app;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

/** Compact whole-image, overlapping region and multiscale corner descriptors. */
public final class VisualFingerprint {
    public static final int EDGE = 448;
    private static final int BANDS = 4, BAND_SIZE = 1 << 16, MAX_POINTS = 360;
    private static final int[] SCALES = {384, 305, 242, 192, 152, 121, 96, 76};
    private static final float[][] DCT = new float[8][32];
    private static final int[][] PAIRS = new int[128][4];
    // Full frame, center, and four overlapping corners. Coordinates are fractions of twelve.
    public static final int[][] REGIONS = {{0,0,12,12}, {2,2,10,10}, {0,0,8,8}, {4,0,12,8}, {0,4,8,12}, {4,4,12,12}};

    static {
        for (int u = 0; u < 8; u++) for (int x = 0; x < 32; x++)
            DCT[u][x] = (float) Math.cos(Math.PI * (x + .5) * u / 32);
        Random random = new Random(90125);
        for (int[] pair : PAIRS) for (int i = 0; i < pair.length; i++)
            pair[i] = Math.max(-11, Math.min(11, (int) Math.round(random.nextGaussian() * 4.6)));
    }

    public record Frame(int width, int height, int[] rgb) {}
    public record Point(float x, float y, long a, long b) {
        int distance(Point other) {
            return Long.bitCount(a ^ other.a) + Long.bitCount(b ^ other.b);
        }
        int band(int band) {
            int shift = band * 16;
            return (int) ((a >>> shift & 255) | (b >>> shift & 255) << 8);
        }
    }

    final long[] hashes;
    final byte[] palette;
    final byte[] pixels;
    public final List<Point> points;

    public byte[] queryPixels() { return pixels; }
    public long[] queryHashes() { return hashes; }
    public byte[] queryPalette() { return palette; }

    public VisualFingerprint(byte[] summary, byte[] local) {
        ByteBuffer in=ByteBuffer.wrap(summary);
        pixels=new byte[32];
        in.get(pixels);
        hashes=new long[REGIONS.length];
        for (int i=0;i<hashes.length;i++) hashes[i]=in.getLong();
        palette=new byte[64];
        in.get(palette);
        points=points(local);
    }

    public VisualFingerprint(Frame frame) {
        int[] gray = new int[frame.rgb.length];
        int[] colors = new int[64];
        ByteBuffer raster = ByteBuffer.allocate(8 + 4 * frame.rgb.length);
        raster.putInt(frame.width).putInt(frame.height);
        for (int i = 0; i < gray.length; i++) {
            int color = frame.rgb[i];
            int alpha = color >>> 24;
            int red = 255 - ((255 - (color >>> 16 & 255)) * alpha + 127) / 255;
            int green = 255 - ((255 - (color >>> 8 & 255)) * alpha + 127) / 255;
            int blue = 255 - ((255 - (color & 255)) * alpha + 127) / 255;
            gray[i] = (red * 77 + green * 150 + blue * 29) >> 8;
            colors[(red >> 6) * 16 + (green >> 6) * 4 + (blue >> 6)]++;
            raster.putInt(red << 16 | green << 8 | blue);
        }
        try {
            pixels = MessageDigest.getInstance("SHA-256").digest(raster.array());
        } catch (NoSuchAlgorithmException error) {
            throw new AssertionError(error);
        }
        palette = new byte[colors.length];
        for (int i = 0; i < colors.length; i++) palette[i] = (byte) Math.round(127 * Math.sqrt(colors[i] / (double) gray.length));
        hashes = new long[REGIONS.length];
        for (int i = 0; i < hashes.length; i++) hashes[i] = hash(gray, frame.width, frame.height, REGIONS[i]);
        points = new ArrayList<>();
        int largest = Math.max(frame.width, frame.height);
        int previous = 0;
        for (int target : SCALES) {
            int size = Math.min(largest, target);
            if (size == previous) continue;
            previous = size;
            int width = Math.max(1, Math.round(frame.width * (float) size / largest));
            int height = Math.max(1, Math.round(frame.height * (float) size / largest));
            if (Math.min(width, height) < 30) break;
            float[] level = resize(gray, frame.width, frame.height, width, height, 0, 0, frame.width, frame.height);
            corners(blur(level, width, height), width, height, points);
        }
    }

    private static long hash(int[] gray, int width, int height, int[] region) {
        float[] sample = resize(gray, width, height, 32, 32, region[0] * width / 12f, region[1] * height / 12f,
                (region[2] - region[0]) * width / 12f, (region[3] - region[1]) * height / 12f);
        float[][] rows = new float[32][8];
        for (int y = 0; y < 32; y++) for (int u = 0; u < 8; u++) for (int x = 0; x < 32; x++)
            rows[y][u] += sample[y * 32 + x] * DCT[u][x];
        float[] coefficients = new float[63];
        for (int v = 0; v < 8; v++) for (int u = 0; u < 8; u++) {
            if (u == 0 && v == 0) continue;
            for (int y = 0; y < 32; y++) coefficients[v * 8 + u - 1] += rows[y][u] * DCT[v][y];
        }
        float[] ordered = coefficients.clone();
        Arrays.sort(ordered);
        if (ordered[62] - ordered[0] < 350) return 0;
        long bits = 0;
        for (int i = 0; i < coefficients.length; i++) if (coefficients[i] > ordered[31]) bits |= 1L << i;
        return bits;
    }

    private static float[] resize(int[] data, int width, int height, int outWidth, int outHeight,
                                  float left, float top, float regionWidth, float regionHeight) {
        float[] result = new float[outWidth * outHeight];
        float stepX = regionWidth / outWidth, stepY = regionHeight / outHeight;
        for (int y = 0; y < outHeight; y++) for (int x = 0; x < outWidth; x++) {
            float sx = left + (x + .5f) * stepX - .5f, sy = top + (y + .5f) * stepY - .5f;
            if (stepX > 2 || stepY > 2) {
                float dx = stepX / 4, dy = stepY / 4;
                result[y * outWidth + x] = (sample(data,width,height,sx-dx,sy-dy) + sample(data,width,height,sx+dx,sy-dy)
                        + sample(data,width,height,sx-dx,sy+dy) + sample(data,width,height,sx+dx,sy+dy)) / 4;
            } else result[y * outWidth + x] = sample(data, width, height, sx, sy);
        }
        return result;
    }

    private static float sample(int[] data, int width, int height, float x, float y) {
        x = Math.max(0, Math.min(width - 1, x));
        y = Math.max(0, Math.min(height - 1, y));
        int ix = (int) x, iy = (int) y;
        int nextX = Math.min(ix + 1, width - 1), nextY = Math.min(iy + 1, height - 1);
        float top = data[iy * width + ix] + (x - ix) * (data[iy * width + nextX] - data[iy * width + ix]);
        float bottom = data[nextY * width + ix] + (x - ix) * (data[nextY * width + nextX] - data[nextY * width + ix]);
        return top + (y - iy) * (bottom - top);
    }

    private static float[] blur(float[] pixels, int width, int height) {
        float[] result = pixels.clone();
        for (int y = 1; y < height - 1; y++) for (int x = 1; x < width - 1; x++) {
            int i = y * width + x;
            result[i] = (4 * pixels[i] + 2 * (pixels[i-1] + pixels[i+1] + pixels[i-width] + pixels[i+width])
                    + pixels[i-width-1] + pixels[i-width+1] + pixels[i+width-1] + pixels[i+width+1]) / 16;
        }
        return result;
    }

    private record Corner(int x, int y, float score) {}

    private static void corners(float[] image, int width, int height, List<Point> output) {
        List<Corner> corners = new ArrayList<>();
        int cell = Math.max(10, Math.max(width, height) / 9);
        for (int y = 12; y < height - 12; y += cell) for (int x = 12; x < width - 12; x += cell) {
            Corner best = null;
            for (int cy = y; cy < Math.min(y + cell, height - 12); cy += 2)
                for (int cx = x; cx < Math.min(x + cell, width - 12); cx += 2) {
                    float xx = 0, yy = 0, xy = 0;
                    for (int dy = -2; dy <= 2; dy += 2) for (int dx = -2; dx <= 2; dx += 2) {
                        int i = (cy + dy) * width + cx + dx;
                        float gx = image[i+1] - image[i-1], gy = image[i+width] - image[i-width];
                        xx += gx * gx;
                        yy += gy * gy;
                        xy += gx * gy;
                    }
                    float score = (xx * yy - xy * xy) / (xx + yy + 1);
                    if (score >= 110 && (best == null || score > best.score)) best = new Corner(cx, cy, score);
                }
            if (best != null) corners.add(best);
        }
        corners.sort(Comparator.comparingDouble(Corner::score).reversed());
        float edge = Math.max(width, height);
        for (int i = 0; i < Math.min(45, corners.size()); i++) {
            Corner corner = corners.get(i);
            long a = 0, b = 0;
            for (int bit = 0; bit < PAIRS.length; bit++) {
                int[] pair = PAIRS[bit];
                if (image[(corner.y + pair[1]) * width + corner.x + pair[0]] <=
                        image[(corner.y + pair[3]) * width + corner.x + pair[2]]) continue;
                if (bit < 64) a |= 1L << bit; else b |= 1L << (bit - 64);
            }
            output.add(new Point((corner.x + .5f) / edge, (corner.y + .5f) / edge, a, b));
        }
    }

    public byte[] summary() {
        int samples=Math.min(144,points.size());
        ByteBuffer out = ByteBuffer.allocate(pixels.length + hashes.length * 8 + palette.length + samples * BANDS * 2);
        out.put(pixels);
        for (long hash : hashes) out.putLong(hash);
        out.put(palette);
        for (int i=0;i<samples;i++) {
            Point point=points.get(i*points.size()/samples);
            for (int band=0;band<BANDS;band++) out.putShort((short)point.band(band));
        }
        return out.array();
    }

    public byte[] local() {
        ByteBuffer out = ByteBuffer.allocate(points.size() * 20);
        for (Point p : points) out.putShort((short) (p.x * 32767)).putShort((short) (p.y * 32767)).putLong(p.a).putLong(p.b);
        return out.array();
    }

    public static List<Point> points(byte[] local) {
        if (local == null || local.length % 20 != 0 || local.length / 20 > MAX_POINTS) return Collections.emptyList();
        ByteBuffer in = ByteBuffer.wrap(local);
        List<Point> result = new ArrayList<>(local.length / 20);
        while (in.hasRemaining()) result.add(new Point(in.getShort() / 32767f, in.getShort() / 32767f, in.getLong(), in.getLong()));
        return result;
    }

    public record Similarity(boolean identical, int wholeDistance, int regionDistance, float colors, float corners) {}

    public final class Lookup {
        private final byte[] bands = new byte[BANDS * BAND_SIZE];

        public Lookup() {
            for (Point point : points) for (int band = 0; band < BANDS; band++) {
                int idx = (band << 16) | point.band(band);
                if (bands[idx] < 4) bands[idx]++;
            }
        }

        public byte[] flatBands() {
            return bands;
        }

        public Similarity compare(byte[] summary) {
            return compare(summary, summary == null ? 0 : summary.length);
        }

        public Similarity compare(byte[] summary, int length) {
            int header = pixels.length + 8 * hashes.length + palette.length;
            if (summary == null || length < header || length > summary.length || (length - header) % (2 * BANDS) != 0)
                return new Similarity(false, 64, 64, 0, 0);
            ByteBuffer in = ByteBuffer.wrap(summary, 0, length);
            boolean exact = true;
            for (int i = 0; i < pixels.length && exact; i++) exact = pixels[i] == summary[i];
            in.position(pixels.length);
            int whole = 64, region = 64;
            for (int i = 0; i < hashes.length; i++) {
                long other = in.getLong();
                if (other == 0) continue;
                for (int j = 0; j < hashes.length; j++) {
                    if (hashes[j] == 0) continue;
                    int distance = Long.bitCount(hashes[j] ^ other);
                    if (i == 0 && j == 0) whole = distance;
                    else region = Math.min(region, distance);
                }
            }
            int dot = 0;
            for (byte value : palette) dot += value * in.get();
            float votes = 0;
            while (in.hasRemaining()) {
                int hits = 0;
                for (int band = 0; band < BANDS; band++) {
                    int count = bands[(band << 16) | (in.getShort() & 65535)];
                    if (count == 1 || count == 2) hits++;
                }
                if (hits > 0) votes += hits == 1 ? 1 : 2.5f * hits;
            }
            return new Similarity(exact, whole, region, dot / (127f * 127), votes / Math.max(20, Math.min(points.size(), (length - header) / 8)));
        }
    }
}
