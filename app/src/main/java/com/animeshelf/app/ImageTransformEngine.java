package com.animeshelf.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.util.Size;

import androidx.exifinterface.media.ExifInterface;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Set;

/** Source coordinates are EXIF-oriented. The editor applies its transform after selecting that region. */
final class ImageTransformEngine {
    private static final int MAX_EDGE = 16384;
    private static final long MAX_PIXELS = 64_000_000;
    static final RectF FULL = new RectF(0, 0, 1, 1);

    enum Format {
        JPEG("image/jpeg", "jpg"), PNG("image/png", "png"), WEBP("image/webp", "webp");

        final String mime, extension;
        Format(String mime, String extension) {
            this.mime = mime;
            this.extension = extension;
        }

        static Format fromMime(String mime) {
            for (Format format : values()) if (format.mime.equals(mime)) return format;
            return null;
        }
    }

    record Source(Models.MediaItem item, String proof, long epoch, StorageAccess.Ref ref,
                  int rawWidth, int rawHeight, ImageOrientation exif, Format format,
                  boolean losslessWebp, boolean animated) {
        int width() { return exif.swapsAxes() ? rawHeight : rawWidth; }
        int height() { return exif.swapsAxes() ? rawWidth : rawHeight; }
        boolean canOverwrite(Format output) { return format != null && format == output && !animated; }
        boolean jpeg() { return format == Format.JPEG; }
    }

    record Result(Models.MediaItem media, boolean resized) {
        String message(boolean overwrite) {
            return (overwrite ? "已更新 " : "已保存 ") + media.name
                    + (resized ? "，已按设备内存上限输出 " + media.width + " × " + media.height : "");
        }
    }

    static Source inspect(Context context, Models.MediaItem item) throws Exception {
        FileOperations files = new FileOperations(context);
        long epoch = FileJobs.epoch(context);
        String proof = files.sourceSnapshot(item).toString();
        StorageAccess.Ref ref = ImageEditStorage.sourceRef(context, item);
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream input = open(files, ref)) {
            BitmapFactory.decodeStream(input, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IOException("无法读取图片尺寸");
        ExifInterface metadata = readExif(files, ref);
        ImageOrientation orientation = metadata == null ? ImageOrientation.NORMAL
                : ImageOrientation.fromExif(metadata.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1));
        Format format = Format.fromMime(bounds.outMimeType);
        int webp = format == Format.WEBP ? webpFlags(files, ref) : 0;
        files.requireSourceSnapshot(item, proof);
        return new Source(item, proof, epoch, ref, bounds.outWidth, bounds.outHeight, orientation, format,
                (webp & 1) != 0, (webp & 2) != 0 || "image/gif".equals(bounds.outMimeType));
    }

    static Bitmap preview(Context context, Source source) throws Exception {
        return ImageDecoder.decodeBitmap(decoderSource(context, source), (decoder, info, input) -> {
            int w = info.getSize().getWidth(), h = info.getSize().getHeight();
            float factor = Math.min(1f, 1600f / Math.max(w, h));
            decoder.setTargetSize(Math.max(1, Math.round(w * factor)), Math.max(1, Math.round(h * factor)));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
    }

    static Size outputSize(Source source, RectF selection, ImageOrientation transform) {
        Rect section = pixelRect(selection, source.width(), source.height());
        int w = section.width(), h = section.height();
        int sample = regionSample(w, h);
        w = Math.max(1, (w + sample - 1) / sample);
        h = Math.max(1, (h + sample - 1) / sample);
        return transform.swapsAxes() ? new Size(h, w) : new Size(w, h);
    }

    static Result save(Context context, Source source, RectF selection, ImageOrientation transform,
                       Format format, boolean overwrite, boolean keepHidden, boolean losslessRotation,
                       String operation, TaskUi.Progress progress) throws Exception {
        if (overwrite && !source.canOverwrite(format))
            throw new IOException("覆盖须保留原格式。动图和其他格式可另存静态副本。");
        synchronized (SidecarManager.LOCK) {
            Models.MediaItem item = ImageEditStorage.requireCurrent(context, source.item, source.epoch, source.proof);
            FileOperations files = new FileOperations(context);
            StorageAccess.Ref ref = ImageEditStorage.sourceRef(context, item);
            boolean exifOnly = losslessRotation && source.jpeg() && format == Format.JPEG && FULL.equals(selection);
            File stage = ImageEditStorage.stage(context, overwrite ? ref : null);
            try {
                progress.check();
                final int width, height;
                boolean resized = false;
                if (exifOnly) {
                    try (InputStream input = open(files, ref); FileOutputStream out = new FileOutputStream(stage)) {
                        ImageEditStorage.copy(input, out, progress);
                    }
                    ExifInterface exif = new ExifInterface(stage);
                    exif.setAttribute(ExifInterface.TAG_ORIENTATION, Integer.toString(source.exif.then(transform).exif()));
                    exif.saveAttributes();
                    width = transform.swapsAxes() ? source.height() : source.width();
                    height = transform.swapsAxes() ? source.width() : source.height();
                } else {
                    Rect section = pixelRect(selection, source.width(), source.height());
                    Bitmap bitmap = decodeRegion(context, source, section, transform);
                    try {
                        width = bitmap.getWidth();
                        height = bitmap.getHeight();
                        resized = width < (transform.swapsAxes() ? section.height() : section.width())
                                || height < (transform.swapsAxes() ? section.width() : section.height());
                        writeBitmap(stage, bitmap, format, source.losslessWebp);
                        preserveExif(readExif(files, ref), stage, width, height);
                    } finally {
                        bitmap.recycle();
                    }
                }
                verify(stage, format);
                progress.check();
                files.requireSourceSnapshot(item, source.proof);
                Models.MediaItem result = overwrite
                        ? ImageEditStorage.replace(context, files, item, ref, stage, width, height, source.proof, progress)
                        : ImageEditStorage.saveCopy(context, files, item, stage, width, height, format, keepHidden, operation, progress);
                return new Result(result, resized);
            } catch (OutOfMemoryError tooLarge) {
                throw new IOException("设备内存不足，请缩小选区后重试", tooLarge);
            } finally {
                ImageEditStorage.removeStageUnlessJournaled(context, stage);
            }
        }
    }

    private static InputStream open(FileOperations files, StorageAccess.Ref ref) throws Exception {
        InputStream in = files.input(ref);
        if (in == null) throw new IOException("无法读取图片");
        return in;
    }

    private static ImageDecoder.Source decoderSource(Context context, Source source) {
        return source.ref.file != null ? ImageDecoder.createSource(source.ref.file)
                : ImageDecoder.createSource(context.getContentResolver(), source.ref.uri);
    }

    private static Rect pixelRect(RectF unit, int width, int height) {
        int left = Math.max(0, Math.min(width - 1, Math.round(unit.left * width)));
        int top = Math.max(0, Math.min(height - 1, Math.round(unit.top * height)));
        int right = Math.max(left + 1, Math.min(width, Math.round(unit.right * width)));
        int bottom = Math.max(top + 1, Math.min(height, Math.round(unit.bottom * height)));
        return new Rect(left, top, right, bottom);
    }

    private static float safetyScale(int width, int height) {
        // A transformed bitmap and its decoded input may coexist on the managed heap.
        long budget = Math.min(MAX_PIXELS, Math.max(1_000_000L, Runtime.getRuntime().maxMemory() / 12L));
        return (float)Math.min(1, Math.min((double)MAX_EDGE / Math.max(width, height),
                Math.sqrt((double)budget / ((long)width * height))));
    }

    private static int regionSample(int width, int height) {
        float scale = safetyScale(width, height);
        int sample = 1;
        while (1f / sample > scale) sample *= 2;
        return sample;
    }

    @SuppressWarnings("deprecation")
    private static Bitmap decodeRegion(Context context, Source source,
                                       Rect upright, ImageOrientation transform) throws Exception {
        RectF unit = new RectF((float)upright.left / source.width(), (float)upright.top / source.height(),
                (float)upright.right / source.width(), (float)upright.bottom / source.height());
        Rect raw = pixelRect(source.exif.inverse().mapUnit(unit), source.rawWidth, source.rawHeight);
        boolean whole = raw.left == 0 && raw.top == 0 && raw.right == source.rawWidth
                && raw.bottom == source.rawHeight;
        if (!whole) {
            try (ParcelFileDescriptor descriptor = source.ref.file != null
                    ? ParcelFileDescriptor.open(source.ref.file, ParcelFileDescriptor.MODE_READ_ONLY)
                    : context.getContentResolver().openFileDescriptor(source.ref.uri, "r")) {
                if (descriptor != null) {
                    BitmapRegionDecoder region = BitmapRegionDecoder.newInstance(descriptor.getFileDescriptor(), false);
                    if (region != null) try {
                        BitmapFactory.Options options = new BitmapFactory.Options();
                        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
                        options.inSampleSize = regionSample(raw.width(), raw.height());
                        Bitmap decoded = region.decodeRegion(raw, options);
                        if (decoded != null) return apply(decoded, source.exif.then(transform));
                    } finally {
                        region.recycle();
                    }
                }
            } catch (IOException | IllegalArgumentException unsupported) {
                // Some formats or non-seekable providers can only use ImageDecoder.
            }
        }
        Bitmap fallback = ImageDecoder.decodeBitmap(decoderSource(context, source), (decoder, info, data) -> {
            int width = info.getSize().getWidth(), height = info.getSize().getHeight();
            float safe = safetyScale(width, height);
            int w = Math.max(1, Math.round(width * safe)), h = Math.max(1, Math.round(height * safe));
            if (safe < 1) decoder.setTargetSize(w, h);
            if (!whole) decoder.setCrop(pixelRect(unit, w, h));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
        return apply(fallback, transform);
    }

    private static Bitmap apply(Bitmap bitmap, ImageOrientation transform) {
        if (transform == ImageOrientation.NORMAL) return bitmap;
        try {
            int width = bitmap.getWidth(), height = bitmap.getHeight();
            int targetWidth = transform.swapsAxes() ? height : width;
            int targetHeight = transform.swapsAxes() ? width : height;
            Bitmap.Config config = bitmap.getConfig() == Bitmap.Config.RGBA_F16
                    ? Bitmap.Config.RGBA_F16 : Bitmap.Config.ARGB_8888;
            Bitmap edited = bitmap.getColorSpace() == null
                    ? Bitmap.createBitmap(targetWidth, targetHeight, config)
                    : Bitmap.createBitmap(targetWidth,targetHeight,config,bitmap.hasAlpha(),bitmap.getColorSpace());
            new Canvas(edited).drawBitmap(bitmap,transform.matrix(width,height),null);
            bitmap.recycle();
            return edited;
        } catch (RuntimeException | OutOfMemoryError failure) {
            bitmap.recycle();
            throw failure;
        }
    }

    @SuppressWarnings("deprecation")
    static void writeBitmap(File stage, Bitmap bitmap, Format format, boolean losslessWebp) throws IOException {
        Bitmap.CompressFormat codec = switch (format) {
            case PNG -> Bitmap.CompressFormat.PNG;
            case JPEG -> Bitmap.CompressFormat.JPEG;
            case WEBP -> Build.VERSION.SDK_INT >= 30
                    ? (losslessWebp ? Bitmap.CompressFormat.WEBP_LOSSLESS : Bitmap.CompressFormat.WEBP_LOSSY)
                    : Bitmap.CompressFormat.WEBP;
        };
        int quality = format == Format.PNG || format == Format.WEBP && losslessWebp ? 100 : 95;
        try (FileOutputStream out = new FileOutputStream(stage)) {
            if (!bitmap.compress(codec, quality, out)) throw new IOException("图片编码失败");
            out.getFD().sync();
        }
    }

    private static ExifInterface readExif(FileOperations files, StorageAccess.Ref ref) throws Exception {
        try (InputStream input = open(files, ref)) {
            return new ExifInterface(input);
        } catch (IOException unsupported) {
            return null;
        }
    }

    private static final Set<String> EXIF_FIELDS = Set.of(
            ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_LENS_MODEL,
            ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_ARTIST, ExifInterface.TAG_COPYRIGHT,
            ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF);

    private static void preserveExif(ExifInterface source, File target, int width, int height) throws IOException {
        if (source == null) return;
        ExifInterface exif = new ExifInterface(target);
        boolean copied = false;
        for (String tag : EXIF_FIELDS) {
            String value = source.getAttribute(tag);
            if (value != null) {
                exif.setAttribute(tag, value);
                copied = true;
            }
        }
        if (!copied) return;
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, "1");
        exif.setAttribute(ExifInterface.TAG_IMAGE_WIDTH, Integer.toString(width));
        exif.setAttribute(ExifInterface.TAG_IMAGE_LENGTH, Integer.toString(height));
        exif.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, Integer.toString(width));
        exif.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, Integer.toString(height));
        exif.saveAttributes();
    }

    private static void verify(File file, Format format) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), bounds);
        if (file.length() <= 0 || bounds.outWidth <= 0 || bounds.outHeight <= 0
                || !format.mime.equals(bounds.outMimeType))
            throw new IOException("无法校验编码后的图片");
        try (java.io.RandomAccessFile durable = new java.io.RandomAccessFile(file, "rw")) {
            durable.getFD().sync();
        }
    }

    private static int webpFlags(FileOperations files, StorageAccess.Ref ref) throws Exception {
        try (DataInputStream input = new DataInputStream(open(files, ref))) {
            if (input.readInt() != 0x52494646) return 0; // RIFF
            input.readInt();
            if (input.readInt() != 0x57454250) return 0; // WEBP
            for (int chunks = 0; chunks < 64; chunks++) {
                int kind = input.readInt(), size = Integer.reverseBytes(input.readInt());
                if (kind == 0x5650384c) return 1; // VP8L
                if (kind == 0x56503820 || size <= 0 || size == Integer.MAX_VALUE) break;
                int remaining = size + (size & 1);
                if (kind == 0x56503858) { // VP8X
                    if ((input.readUnsignedByte() & 2) != 0) return 2;
                    remaining--;
                }
                while (remaining > 0) {
                    int skipped = input.skipBytes(remaining);
                    if (skipped == 0) return 0;
                    remaining -= skipped;
                }
            }
        } catch (java.io.EOFException incomplete) {
            return 0;
        }
        return 0;
    }

    private ImageTransformEngine() {}
}
