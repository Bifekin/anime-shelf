package com.animeshelf.app;

import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.ParcelFileDescriptor;
import android.util.Size;
import java.io.FileInputStream;
import java.io.IOException;

/** Isolated fixture decoder. A = 334, B = adaptive cap, C = bounded resampling at A's cap.
 * None of the alternatives are linked to the shipping preview. Caller owns the frame.
 */
final class OcrDecodeTrial {
    private static final int A_EDGE = 2048;
    private static final int BAND_PIXELS = 1 << 20;

    static int adaptiveEdge(int width, int height) {
        int length = Math.max(width, height);
        return length <= A_EDGE ? A_EDGE : length <= 4096 ? 2560 : 3072;
    }

    @SuppressWarnings("deprecation")
    static OcrDecoder.Frame decode(FileInputStream stream, RectF region, String mode) throws IOException {
        if (!"A".equals(mode) && !"B".equals(mode) && !"C".equals(mode)) throw new IllegalArgumentException();
        ImageOrientation orientation = OcrDecoder.inspect(stream);
        if (region == null && orientation == ImageOrientation.NORMAL)
            return "B".equals(mode) ? adaptiveWhole(stream) : OcrDecoder.whole(stream, A_EDGE);
        BitmapRegionDecoder decoder = BitmapRegionDecoder.newInstance(stream.getFD(), false);
        if (decoder == null) throw new IOException("无法解码测试图");
        try {
            int width = decoder.getWidth(), height = decoder.getHeight();
            Rect raw = OcrDecoder.selectedPixels(width, height, orientation, region);
            // The original release padded to 32 source pixels *before* sampling.
            if (region != null) {
                if (raw.width() < 32) {
                    raw.left = Math.max(0, Math.min(width - 32, raw.centerX() - 16));
                    raw.right = Math.min(width, raw.left + 32);
                }
                if (raw.height() < 32) {
                    raw.top = Math.max(0, Math.min(height - 32, raw.centerY() - 16));
                    raw.bottom = Math.min(height, raw.top + 32);
                }
            }
            int edge = "B".equals(mode) ? adaptiveEdge(raw.width(), raw.height()) : A_EDGE;
            int sample = OcrDecoder.sampleSize(raw.width(), raw.height(), edge);
            Size target = OcrDecoder.targetSize(raw.width(), raw.height(), edge);
            boolean resample = "C".equals(mode) && sample > 1 && benefits(raw, sample, target);
            RectF bounds = orientation.mapUnit(new RectF((float)raw.left/width, (float)raw.top/height,
                    (float)raw.right/width, (float)raw.bottom/height));
            Bitmap bitmap = resample ? resample(decoder, orientation, raw, sample / 2, target)
                    : OcrDecoder.orient(OcrDecoder.regionBitmap(decoder, raw, sample), orientation);
            return new OcrDecoder.Frame(bitmap, orientation.swapsAxes() ? height : width,
                    orientation.swapsAxes() ? width : height, bounds,
                    resample ? "bands" : region == null ? "oriented" : "region");
        } finally { decoder.recycle(); }
    }

    private static OcrDecoder.Frame adaptiveWhole(FileInputStream stream) throws IOException {
        Size[] sourceSize = new Size[1];
        ImageDecoder.Source source = ImageDecoder.createSource(() -> new AssetFileDescriptor(
                ParcelFileDescriptor.dup(stream.getFD()), 0, AssetFileDescriptor.UNKNOWN_LENGTH));
        Bitmap input = ImageDecoder.decodeBitmap(source, (decoder, info, ignored) -> {
            if (info.isAnimated()) throw new IllegalArgumentException();
            Size size = sourceSize[0] = info.getSize();
            int w = size.getWidth(), h = size.getHeight();
            Size target = OcrDecoder.targetSize(w, h, adaptiveEdge(w,h));
            decoder.setTargetSize(target.getWidth(), target.getHeight());
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setMutableRequired(true);
        });
        return new OcrDecoder.Frame(OcrDecoder.orient(input, ImageOrientation.NORMAL),
                sourceSize[0].getWidth(), sourceSize[0].getHeight(), new RectF(0,0,1,1), "whole");
    }

    static boolean benefits(Rect raw, int sample, Size target) {
        return target.getWidth() > (raw.width() + (long)sample - 1) / sample
                || target.getHeight() > (raw.height() + (long)sample - 1) / sample;
    }

    static int rowsPerBand(int width, int sample) {
        int sampledWidth = (int)((width + (long)sample - 1) / sample);
        // Keep one extra row on each edge for interpolation.
        return Math.max(1, BAND_PIXELS / sampledWidth - 2);
    }

    /** Decode a single level finer, one band at a time, into a single upright bitmap.
     * No full-resolution staging bitmap. Exactly one inference on the finished image.
     */
    private static Bitmap resample(BitmapRegionDecoder decoder, ImageOrientation orientation,
                                   Rect raw, int sample, Size target) throws IOException {
        int w = target.getWidth(), h = target.getHeight();
        Bitmap out = Bitmap.createBitmap(orientation.swapsAxes() ? h : w,
                orientation.swapsAxes() ? w : h, Bitmap.Config.ARGB_8888);
        boolean complete = false;
        try {
            Canvas canvas = new Canvas(out);
            canvas.drawColor(Color.WHITE);
            canvas.concat(orientation.matrix(w,h));
            float factor = (float) h / raw.height();
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            long step = (long)rowsPerBand(raw.width(), sample) * sample;
            for (int at = raw.top; at < raw.bottom;) {
                int end = (int)Math.min(raw.bottom, at + step);
                Rect band = new Rect(raw.left, Math.max(raw.top, at - sample), raw.right,
                        (int)Math.min(raw.bottom, end + (long)sample));
                Bitmap input = OcrDecoder.regionBitmap(decoder, band, sample);
                try {
                    if ((long)input.getWidth() * input.getHeight() > BAND_PIXELS)
                        throw new IOException("测试解码超过分条预算");
                    canvas.save();
                    canvas.clipRect(0, Math.round((at - raw.top) * factor),
                            w, Math.round((end - raw.top) * factor));
                    canvas.drawBitmap(input, null, new RectF(0, (band.top - raw.top) * factor,
                            w, (band.bottom - raw.top) * factor), paint);
                    canvas.restore();
                } finally { input.recycle(); }
                at = end;
            }
            out.setHasAlpha(false);
            complete = true;
            return out;
        } finally { if (!complete) out.recycle(); }
    }

    private OcrDecodeTrial() {}
}
