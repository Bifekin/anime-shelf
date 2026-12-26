package com.animeshelf.app;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Size;
import androidx.exifinterface.media.ExifInterface;

import java.io.DataInputStream;
import java.io.FileInputStream;
import java.io.IOException;

/** Worker-only. Never borrow a bitmap from the viewer or the thumbnail cache. */
final class OcrDecoder {
    private static final int MAX_EDGE = 2048;
    private static final long MAX_PIXELS = 4_000_000;
    private static final int MIN_SELECTION = 12;
    private static final String UNSUPPORTED = "仅支持静态 JPEG、PNG 和 WebP 图片";
    private static final String TOO_LARGE = "图片过大，请尝试框选较小的区域";
    private static final String UNREADABLE = "无法读取图片，请检查文件是否完整";

    static final class Frame {
        final Bitmap bitmap;
        final int width, height; // Full-resolution upright coordinate space.
        final RectF bounds;       // Decoded rectangle in that space, normalized.
        final String path;
        boolean low;

        Frame(Bitmap bitmap, int width, int height, RectF bounds, String path) {
            this.bitmap = bitmap;
            this.width = width;
            this.height = height;
            this.bounds = bounds;
            this.path = path;
        }

        void recycle() { bitmap.recycle(); }
    }

    static boolean valid(RectF area, int width, int height) {
        return area != null && width > 0 && height > 0
                && area.left >= 0 && area.top >= 0 && area.right <= 1 && area.bottom <= 1
                && area.width() * width >= MIN_SELECTION - .001f && area.height() * height >= MIN_SELECTION - .001f;
    }

    // Public failures must never contain a path, URI or provider exception.
    private static final class Failure extends IOException {
        Failure(String message) { super(message); }
    }

    private static void verify(OcrAccess access, FileInputStream stream) throws Failure {
        try {
            access.requireSameFile(stream.getFD());
        } catch (IOException error) {
            throw new Failure("图片已变化，请重新打开图片");
        }
    }

    static Frame decode(Context context, OcrAccess access, RectF region, int maxEdge) throws IOException {
        Frame frame = null;
        try {
            PerformanceBudget.beforeDecode(context);
            int edge = PerformanceBudget.refresh(context) ? Math.min(maxEdge, 1280) : maxEdge;
            Uri uri = Uri.parse(access.source.uri);
            ParcelFileDescriptor file = context.getContentResolver().openFileDescriptor(uri, "r");
            if (file == null) throw new Failure(UNREADABLE);
            // Inspect and decode the same descriptor, even if the original URI is replaced.
            try (FileInputStream stream = new ParcelFileDescriptor.AutoCloseInputStream(file)) {
                verify(access, stream);
                frame = decodeFile(stream, region, edge);
                frame.low = edge < maxEdge;
                verify(access, stream);
            }
            Frame result = frame;
            frame = null;
            return result;
        } catch (Failure error) {
            throw error;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Failure("已停止识别");
        } catch (SecurityException revoked) {
            throw new Failure("图片读取权限已变化，请重新打开");
        } catch (OutOfMemoryError error) {
            throw new Failure(TOO_LARGE);
        } catch (IOException | RuntimeException error) {
            throw new Failure(UNREADABLE);
        } finally {
            if (frame != null) frame.recycle();
        }
    }

    /** Only operate on a seekable handle supplied by the validated caller. */
    static Frame decodeFile(FileInputStream stream, RectF region, int maxEdge) throws IOException {
        int edge = Math.min(maxEdge, MAX_EDGE);
        if (edge < 32) throw new Failure(TOO_LARGE);
        stream.getChannel().position(0);
        checkStatic(new DataInputStream(stream));
        stream.getChannel().position(0);
        ImageOrientation orientation = ImageOrientation.fromExif(new ExifInterface(stream)
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, 1));
        stream.getChannel().position(0);
        // ImageDecoder can hit the exact target without creating a full-size intermediate.
        // Apply non-trivial EXIF ourselves so even mirrored PNG/WebP match the tiled viewer.
        return region == null && orientation == ImageOrientation.NORMAL
                ? whole(stream, edge) : cropped(stream, orientation, region, edge);
    }

    // PNG's animation control must precede the first IDAT. Never scan the compressed image.
    static void checkStatic(DataInputStream data) throws IOException {
        int magic = data.readInt();
        if ((magic >>> 8) == 0xffd8ff) return;
        if (magic == 0x52494646) { // RIFF / WEBP
            data.readInt();
            if (data.readInt() == 0x57454250) {
                int type = data.readInt();
                if (type == 0x56503820 || type == 0x5650384c) return; // VP8 / VP8L
                if (type == 0x56503858) { // VP8X
                    data.readInt();
                    if ((data.readUnsignedByte() & 2) == 0) return;
                }
            }
        } else if (magic == 0x89504e47 && data.readInt() == 0x0d0a1a0a) {
            for (int i = 0; i < 4096; i++) {
                int size = data.readInt();
                int type = data.readInt();
                if (type == 0x6163544c) throw new Failure(UNSUPPORTED); // acTL
                if (type == 0x49444154) return; // IDAT
                if (size < 0 || size > Integer.MAX_VALUE - 4 || data.skipBytes(size + 4) != size + 4)
                    throw new Failure(UNREADABLE);
            }
        }
        throw new Failure(UNSUPPORTED);
    }

    static Size targetSize(int width, int height, int edge) {
        double factor = Math.min(1d, Math.min((double) edge / Math.max(width, height),
                Math.sqrt((double) MAX_PIXELS / ((long) width * height))));
        return new Size(Math.max(1, (int) (width * factor)), Math.max(1, (int) (height * factor)));
    }

    private static Frame whole(FileInputStream stream, int edge) throws IOException {
        Size[] original = new Size[1];
        ImageDecoder.Source source = ImageDecoder.createSource(() -> new AssetFileDescriptor(
                ParcelFileDescriptor.dup(stream.getFD()), 0, AssetFileDescriptor.UNKNOWN_LENGTH));
        Bitmap bitmap = ImageDecoder.decodeBitmap(source, (decoder, info, ignored) -> {
            if (info.isAnimated()) throw new IllegalArgumentException();
            original[0] = info.getSize();
            Size target = targetSize(original[0].getWidth(), original[0].getHeight(), edge);
            decoder.setTargetSize(target.getWidth(), target.getHeight());
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setMutableRequired(true);
        });
        return new Frame(orient(bitmap, ImageOrientation.NORMAL), original[0].getWidth(), original[0].getHeight(),
                new RectF(0, 0, 1, 1), "whole");
    }

    record Crop(int width, int height, Rect raw, RectF bounds, int sample) {}

    static Crop plan(int rawWidth, int rawHeight, ImageOrientation orientation,
                     RectF region, int edge) throws IOException {
        int width = orientation.swapsAxes() ? rawHeight : rawWidth;
        int height = orientation.swapsAxes() ? rawWidth : rawHeight;
        if (width < 1 || height < 1 || edge < 1) throw new Failure(UNREADABLE);
        Rect raw = new Rect(0, 0, rawWidth, rawHeight);
        if (region != null) {
            if (!valid(region, width, height)) throw new Failure("选框过小或超出图片，请重新框选");
            RectF padded = orientation.inverse().mapUnit(region);
            padded.set(padded.left * rawWidth, padded.top * rawHeight,
                    padded.right * rawWidth, padded.bottom * rawHeight);
            padded.inset(-.08f * padded.width(), -.08f * padded.height());
            padded.roundOut(raw);
            if (!raw.intersect(0, 0, rawWidth, rawHeight)) throw new Failure("请在图片范围内框选");
            // Keep tiny signatures at native resolution and include enough surrounding pixels.
            if (raw.width() < 32) {
                raw.left = Math.max(0, Math.min(rawWidth - 32, raw.centerX() - 16));
                raw.right = Math.min(rawWidth, raw.left + 32);
            }
            if (raw.height() < 32) {
                raw.top = Math.max(0, Math.min(rawHeight - 32, raw.centerY() - 16));
                raw.bottom = Math.min(rawHeight, raw.top + 32);
            }
        }
        RectF bounds = orientation.mapUnit(new RectF((float) raw.left / rawWidth,
                (float) raw.top / rawHeight, (float) raw.right / rawWidth, (float) raw.bottom / rawHeight));
        int sample = 1;
        while (true) {
            long w = (raw.width() + (long) sample - 1) / sample;
            long h = (raw.height() + (long) sample - 1) / sample;
            if (Math.max(w, h) <= edge && w * h <= MAX_PIXELS) break;
            if (sample >= (1 << 16)) throw new Failure(TOO_LARGE);
            sample *= 2;
        }
        return new Crop(width, height, raw, bounds, sample);
    }

    @SuppressWarnings("deprecation") // FileDescriptor overload supports API 29.
    private static Frame cropped(FileInputStream stream, ImageOrientation orientation,
                                 RectF region, int edge) throws IOException {
        BitmapRegionDecoder decoder = BitmapRegionDecoder.newInstance(stream.getFD(), false);
        if (decoder == null) throw new Failure(UNREADABLE);
        Bitmap input;
        Crop crop;
        try {
            crop = plan(decoder.getWidth(), decoder.getHeight(), orientation, region, edge);
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inPreferredConfig = Bitmap.Config.ARGB_8888;
            options.inMutable = true;
            options.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB);
            options.inSampleSize = crop.sample;
            input = decoder.decodeRegion(crop.raw, options);
            if (input == null) throw new Failure(UNREADABLE);
        } finally {
            decoder.recycle();
        }
        return new Frame(orient(input, orientation), crop.width, crop.height, crop.bounds,
                region == null ? "oriented" : "region");
    }

    static Bitmap orient(Bitmap input, ImageOrientation orientation) {
        // The preview also uses white. Do not feed invisible RGB under transparent pixels to OCR.
        if (orientation == ImageOrientation.NORMAL) {
            if (!input.hasAlpha()) return input;
            if (input.isMutable()) {
                new Canvas(input).drawColor(Color.WHITE, PorterDuff.Mode.DST_OVER);
                input.setHasAlpha(false);
                return input;
            }
        }
        try {
            int w = input.getWidth(), h = input.getHeight();
            Bitmap result = Bitmap.createBitmap(orientation.swapsAxes() ? h : w,
                    orientation.swapsAxes() ? w : h, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(result);
            if (input.hasAlpha()) canvas.drawColor(Color.WHITE);
            canvas.drawBitmap(input, orientation.matrix(w, h), null);
            result.setHasAlpha(false);
            return result;
        } finally {
            input.recycle();
        }
    }

    private OcrDecoder() {}
}
