package com.animeshelf.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.Rect;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Arrays;

/** CPU work on the theme worker only. All sizes are physical pixels. */
final class ThemePixels {
    private static final int MASTER_PIXELS = 4 * 1024 * 1024;
    private static final int EDGE = 3072;
    private static final int DISPLAY_PIXELS = 1536 * 1024;

    private ThemePixels() {}

    static void checkInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消图片处理");
    }

    // ImageDecoder applies EXIF (including mirrors) and returns one frame of animated input.
    static Bitmap read(ImageDecoder.Source source, int edge) throws IOException {
        checkInterrupted();
        Bitmap result = ImageDecoder.decodeBitmap(source, (decoder, info, unused) -> {
            int w = info.getSize().getWidth(), h = info.getSize().getHeight();
            // Animated codecs may allocate a full-size composition buffer before sampling.
            long limit = info.isAnimated() ? 32_000_000L : 300_000_000L;
            if (w <= 0 || h <= 0 || Math.max(w, h) > 65536 || (long) w * h > limit)
                throw new IllegalArgumentException("图片尺寸过大");
            double scale = Math.min(1d, Math.min((double) Math.min(edge, EDGE) / Math.max(w, h),
                    Math.sqrt((double) MASTER_PIXELS / ((long) w * h))));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
            decoder.setTargetSize(Math.max(1, (int) (w * scale)), Math.max(1, (int) (h * scale)));
        });
        if (result.getAllocationByteCount() > MASTER_PIXELS * 4) {
            result.recycle();
            throw new IOException("解码后图片过大，请更换小一些的图片");
        }
        result.setDensity(Bitmap.DENSITY_NONE);
        return result;
    }

    record Target(int width, int height, int radius) {}

    static Target target(int width, int height, int blurDp, float density) throws IOException {
        if (width < 1 || height < 1) throw new IOException("请等待预览区域就绪");
        double radiusPx = Math.max(0, Math.min(24, blurDp)) * (double) density;
        double scale = Math.min(1d, Math.min((double) EDGE / Math.max(width, height),
                Math.sqrt((double) DISPLAY_PIXELS / ((long) width * height))));
        // A large blur needs fewer pixels. Keep the apparent radius when the layer is scaled up.
        if (radiusPx > 0) scale = Math.min(scale, 12d / radiusPx);
        return new Target(Math.max(1, (int) (width * scale)), Math.max(1, (int) (height * scale)),
                radiusPx > 0 ? Math.max(1, (int) Math.round(radiusPx * scale)) : 0);
    }

    static Bitmap cover(ImageDecoder.Source source, Target target, float x, float y) throws IOException {
        checkInterrupted();
        Bitmap cropped = ImageDecoder.decodeBitmap(source, (decoder, info, unused) -> {
            int w = info.getSize().getWidth(), h = info.getSize().getHeight();
            if (w <= 0 || h <= 0 || w > EDGE || h > EDGE || (long) w * h > MASTER_PIXELS)
                throw new IllegalArgumentException("主题图片尺寸异常");
            double cover = Math.max((double) target.width / w, (double) target.height / h);
            double scale = Math.min(1d, cover);
            int sw = Math.max(1, (int) Math.round(w * scale)), sh = Math.max(1, (int) Math.round(h * scale));
            int cw = Math.min(sw, Math.max(1, (int) Math.round(target.width * scale / cover)));
            int ch = Math.min(sh, Math.max(1, (int) Math.round(target.height * scale / cover)));
            int left = Math.round((sw - cw) * x), top = Math.round((sh - ch) * y);
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
            decoder.setMutableRequired(target.radius > 0);
            decoder.setTargetSize(sw, sh);
            decoder.setCrop(new Rect(left, top, left + cw, top + ch));
        });
        Bitmap layer = cropped;
        try {
            checkInterrupted();
            if (cropped.getWidth() != target.width || cropped.getHeight() != target.height) {
                layer = Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888);
                new Canvas(layer).drawBitmap(cropped, null, new Rect(0, 0, target.width, target.height),
                        new Paint(Paint.FILTER_BITMAP_FLAG));
                cropped.recycle();
            }
            if (target.radius > 0) blur(layer, target.radius);
            layer.setDensity(Bitmap.DENSITY_NONE);
            return layer;
        } catch (IOException | RuntimeException | OutOfMemoryError failure) {
            layer.recycle();
            throw failure;
        }
    }

    // Two separable box passes with a sliding, alpha-weighted window. O(width * height).
    private static void blur(Bitmap image, int radius) throws IOException {
        int w = image.getWidth(), h = image.getHeight();
        int[] pixels = new int[w * h], line = new int[Math.max(w, h)];
        image.getPixels(pixels, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < 2; pass++) {
            checkInterrupted();
            for (int y = 0; y < h; y++) smooth(pixels, y * w, 1, w, radius, line);
            checkInterrupted();
            for (int x = 0; x < w; x++) smooth(pixels, x, w, h, radius, line);
        }
        image.setPixels(pixels, 0, w, 0, 0, w, h);
    }

    private static void smooth(int[] pixels, int start, int step, int n, int radius, int[] line) {
        for (int i = 0; i < n; i++) line[i] = pixels[start + i * step];
        int a = 0, r = 0, g = 0, b = 0;
        for (int i = -radius; i < n; i++) {
            if (i + radius < n) {
                int c = line[i + radius], alpha = Color.alpha(c);
                a += alpha;
                r += alpha * Color.red(c);
                g += alpha * Color.green(c);
                b += alpha * Color.blue(c);
            }
            if (i < 0) continue;
            if (i > radius) {
                int c = line[i - radius - 1], alpha = Color.alpha(c);
                a -= alpha;
                r -= alpha * Color.red(c);
                g -= alpha * Color.green(c);
                b -= alpha * Color.blue(c);
            }
            int count = Math.min(i + radius + 1, n) - Math.max(0, i - radius);
            pixels[start + i * step] = a == 0 ? 0 : Color.argb(a / count, r / a, g / a, b / a);
        }
    }

    static int[] palette(Bitmap sample) {
        int[] pixels = new int[sample.getWidth() * sample.getHeight()];
        sample.getPixels(pixels, 0, sample.getWidth(), 0, 0, sample.getWidth(), sample.getHeight());
        int[] count = new int[512], red = new int[512], green = new int[512], blue = new int[512];
        for (int c : pixels) {
            if (Color.alpha(c) < 128) continue;
            int r = Color.red(c), g = Color.green(c), b = Color.blue(c);
            int bin = (r >> 5) * 64 + (g >> 5) * 8 + (b >> 5);
            count[bin]++;
            red[bin] += r;
            green[bin] += g;
            blue[bin] += b;
        }
        int[] result = new int[3];
        int used = 0;
        while (used < result.length) {
            int best = -1, score = 0;
            for (int i = 0; i < count.length; i++) {
                if (count[i] == 0) continue;
                int chroma = Math.max(red[i], Math.max(green[i], blue[i]))
                        - Math.min(red[i], Math.min(green[i], blue[i]));
                int weight = count[i] * 64 + chroma;
                if (weight > score) { score = weight; best = i; }
            }
            if (best < 0) break;
            int n = count[best], r = red[best] / n, g = green[best] / n, b = blue[best] / n;
            count[best] = 0;
            boolean similar = false;
            for (int i = 0; i < used; i++) {
                int dr = r - Color.red(result[i]), dg = g - Color.green(result[i]), db = b - Color.blue(result[i]);
                if (dr * dr + dg * dg + db * db < 48 * 48) similar = true;
            }
            if (!similar) result[used++] = Color.rgb(r, g, b);
        }
        return Arrays.copyOf(result, used);
    }
}
