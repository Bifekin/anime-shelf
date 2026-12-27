package com.animeshelf.app;

import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;

/** Uses one open retriever, only scaled frames and a fixed total budget per poster. */
final class VideoPoster {
    private static final int MAX_CALLS = 8;
    private static final long[] PROBES_MS = {0, 500, 1500, 3000};

    private VideoPoster() {}

    static Bitmap read(MediaMetadataRetriever reader, int size, long frameMs, CancellationSignal cancel) {
        check(cancel);
        if (size <= 0) return null;
        int edge = Math.min(1024, size);
        int calls = 0;
        Bitmap first = null;
        long duration = 0, previous = -1;
        // A selected frame can intentionally be black. Never probe another time for it.
        int count = frameMs > 0 ? 1 : PROBES_MS.length;
        for (int i = 0; i < count && calls < MAX_CALLS; i++) {
            if (i == 1) duration = durationMs(reader, cancel);
            long ms = frameMs > 0 ? frameMs : PROBES_MS[i];
            if (duration > 0) ms = Math.min(ms, duration * i / 4);
            if (ms <= previous) continue;
            previous = ms;
            long us = Math.min(ms, Long.MAX_VALUE / 1000) * 1000;

            int smaller = edge > 320 ? 320 : Math.min(edge, 160);
            // An unsupported timestamp must not spend the whole budget before the last probe.
            int remainingTimes = count - i - 1;
            int tries = Math.min(smaller < edge ? 4 : 2, MAX_CALLS - calls - remainingTimes);
            for (int attempt = 0; attempt < tries; attempt++) {
                int side = attempt < 2 ? edge : smaller;
                int option = (attempt & 1) == 0 ? MediaMetadataRetriever.OPTION_CLOSEST
                        : MediaMetadataRetriever.OPTION_CLOSEST_SYNC;
                check(cancel);
                calls++;
                Bitmap frame = null;
                try {
                    frame = reader.getScaledFrameAtTime(us, option, side, side);
                } catch (OperationCanceledException | SecurityException abort) {
                    throw abort;
                } catch (RuntimeException unsupported) {
                    // Some codecs reject exact seeks or a particular output size.
                }
                check(cancel);
                if (frame == null || frame.isRecycled()) continue;
                if (frameMs > 0 || !black(frame)) return frame;
                if (first == null) first = frame;
                edge = side;
                break;
            }
        }
        // Even an all-black clip has a valid cover. Do not replace it with an empty tile.
        return first;
    }

    private static long durationMs(MediaMetadataRetriever reader, CancellationSignal cancel) {
        check(cancel);
        try {
            String ms = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            // Beyond this cap all three probes already use their normal times.
            return ms == null ? 0 : Math.min(12000L, Long.parseLong(ms));
        } catch (OperationCanceledException | SecurityException abort) {
            throw abort;
        } catch (RuntimeException unknown) {
            return 0;
        } finally {
            check(cancel);
        }
    }

    private static void check(CancellationSignal cancel) {
        if (cancel != null) cancel.throwIfCanceled();
    }

    /** Conservative near-black test. A highlight, colour or dark gradient keeps the original. */
    static boolean black(Bitmap image) {
        if (image == null || image.isRecycled() || image.getConfig() == Bitmap.Config.HARDWARE) return false;
        int w = image.getWidth(), h = image.getHeight();
        int low = 255, high = 0;
        // Centre first, then the centres of an 8 × 8 grid. No pixel buffer or GPU readback.
        for (int p = -1; p < 64; p++) {
            int x = p < 0 ? w / 2 : (2 * (p % 8) + 1) * w / 16;
            int y = p < 0 ? h / 2 : (2 * (p / 8) + 1) * h / 16;
            int pixel = image.getPixel(x, y);
            int r = (pixel >> 16) & 255, g = (pixel >> 8) & 255, b = pixel & 255;
            high = Math.max(high, Math.max(r, Math.max(g, b)));
            if (high > 16) return false;
            low = Math.min(low, Math.min(r, Math.min(g, b)));
            if (high - low > 8) return false;
        }
        return true;
    }
}
