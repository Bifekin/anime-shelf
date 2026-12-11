package com.animeshelf.app;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Size;

import androidx.exifinterface.media.ExifInterface;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Source coordinates are EXIF-oriented. The editor applies its transform after selecting that region. */
final class ImageTransformEngine {
    private static final int MAX_EDGE = 16384;
    private static final long MAX_PIXELS = 64_000_000;
    static final RectF FULL = new RectF(0, 0, 1, 1);
    private static final int MEDIA_PAGE = 400;
    private static final int MAX_IN_FLIGHT = 8;
    private static final int BATCH_COMMIT_SIZE = 64;
    private static final int BATCH_THREADS = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
    private static final Object ROTATE_LOCK = new Object();
    private static final Semaphore PIXEL_PERMITS = new Semaphore(2);
    private static final ThreadPoolExecutor BATCH_POOL = new ThreadPoolExecutor(BATCH_THREADS, BATCH_THREADS,
            0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(MAX_IN_FLIGHT), work -> {
                Thread thread = new Thread(work, "ImageRotate");
                thread.setDaemon(true);
                return thread;
            });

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
        return inspect(context, item, new FileOperations(context), FileJobs.epoch(context));
    }

    private static Source inspect(Context context, Models.MediaItem item, FileOperations files, long epoch) throws Exception {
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
        int sample = regionSample(w, h, false);
        w = Math.max(1, (w + sample - 1) / sample);
        h = Math.max(1, (h + sample - 1) / sample);
        return transform.swapsAxes() ? new Size(h, w) : new Size(w, h);
    }

    record PreparedEdit(Source source, File stage, File backup, int width, int height,
                        String beforeHash, String afterHash, boolean resized) {
        void clean(Context context) {
            ImageEditStorage.removeStageUnlessJournaled(context, stage);
            ImageEditStorage.removeStageUnlessJournaled(context, backup);
        }
    }

    static Result save(Context context, Source source, RectF selection, ImageOrientation transform,
                       Format format, boolean overwrite, boolean keepHidden, boolean losslessRotation,
                       String operation, TaskUi.Progress progress) throws Exception {
        if (overwrite && !source.canOverwrite(format))
            throw new IOException("覆盖须保留原格式。动图和其他格式可另存静态副本。");
        FileOperations files = new FileOperations(context);
        PreparedEdit edit = prepare(context, files, source, selection, transform, format,
                overwrite, losslessRotation, false, progress);
        try {
            synchronized (SidecarManager.LOCK) {
                progress.check();
                Models.MediaItem item = currentEditTarget(context, source,
                        eligibleMedia(files.db, List.of(source.item.id)).get(source.item.id));
                if (!overwrite) {
                    files.requireSourceSnapshot(item, source.proof);
                    Models.MediaItem copy = ImageEditStorage.saveCopy(context, files, item, edit.stage,
                            edit.width, edit.height, format, keepHidden, operation, progress);
                    return new Result(copy, edit.resized);
                }
                ImageEditStorage.PendingCommit pending = ImageEditStorage.journal(files, item, edit);
                ImageEditStorage.publish(context, files, pending, edit);
                ImageEditStorage.commitBatch(files, List.of(pending));
                ImageEditStorage.notifyChanged(context, List.of(pending.uri()));
                return new Result(files.db.getMedia(item.id), edit.resized);
            }
        } finally {
            edit.clean(context);
        }
    }

    private static Models.MediaItem currentEditTarget(Context context, Source source, Models.MediaItem current)
            throws Exception {
        Models.MediaItem item = ImageEditStorage.requireCurrent(context, source.item, source.epoch, current);
        if (!source.ref.token().equals(ImageEditStorage.sourceRef(context, item).token()))
            throw new IOException("源图片位置已变化，请重新打开图片");
        return item;
    }

    private static PreparedEdit prepare(Context context, FileOperations files, Source source, RectF selection,
                                        ImageOrientation transform, Format format, boolean overwrite,
                                        boolean losslessRotation, boolean batch, TaskUi.Progress progress) throws Exception {
        boolean exifOnly = losslessRotation && source.jpeg() && format == Format.JPEG && FULL.equals(selection);
        StorageAccess.Ref target = source.ref;
        File stage = null, backup = null;
        boolean ready = false;
        try {
            progress.check();
            stage = ImageEditStorage.stage(context, overwrite ? target : null);
            String before = null;
            if (overwrite && target.file == null) {
                backup = ImageEditStorage.documentBackup(context);
                try (InputStream input = open(files, target); FileOutputStream out = new FileOutputStream(backup)) {
                    before = ImageEditStorage.copyAndDigest(input, out, true, progress);
                }
            }

            int width, height;
            boolean resized = false;
            if (exifOnly) {
                try (InputStream input = backup == null ? open(files, target) : new FileInputStream(backup);
                     FileOutputStream out = new FileOutputStream(stage)) {
                    if (overwrite && before == null)
                        before = ImageEditStorage.copyAndDigest(input, out, false, progress);
                    else ImageEditStorage.copy(input, out, false, progress);
                }
                progress.check();
                ExifInterface exif = new ExifInterface(stage);
                exif.setAttribute(ExifInterface.TAG_ORIENTATION, Integer.toString(source.exif.then(transform).exif()));
                exif.saveAttributes();
                width = transform.swapsAxes() ? source.height() : source.width();
                height = transform.swapsAxes() ? source.width() : source.height();
            } else {
                if (overwrite && before == null) before = digest(files, target, progress);
                Rect section = pixelRect(selection, source.width(), source.height());
                PIXEL_PERMITS.acquire();
                try {
                    progress.check();
                    StorageAccess.Ref input = backup == null ? target : new StorageAccess.Ref(null, backup);
                    Bitmap bitmap = decodeRegion(context, source, input, section, transform, batch);
                    try {
                        progress.check();
                        width = bitmap.getWidth();
                        height = bitmap.getHeight();
                        resized = width < (transform.swapsAxes() ? section.height() : section.width())
                                || height < (transform.swapsAxes() ? section.width() : section.height());
                        writeBitmap(stage, bitmap, format, source.losslessWebp, false);
                        preserveExif(readExif(files, input), stage, width, height);
                    } finally {
                        bitmap.recycle();
                    }
                } finally {
                    PIXEL_PERMITS.release();
                }
            }
            verify(stage, format, !batch || target.file == null);
            String after = overwrite ? digest(files, new StorageAccess.Ref(null, stage), progress) : null;
            progress.check();
            ready = true;
            return new PreparedEdit(source, stage, backup, width, height, before, after, resized);
        } catch (OutOfMemoryError tooLarge) {
            throw new IOException("设备内存不足，请缩小选区后重试", tooLarge);
        } finally {
            if (!ready) {
                ImageEditStorage.removeStageUnlessJournaled(context, stage);
                ImageEditStorage.removeStageUnlessJournaled(context, backup);
            }
        }
    }

    private static String digest(FileOperations files, StorageAccess.Ref ref, TaskUi.Progress progress) throws Exception {
        try (InputStream input = open(files, ref)) {
            return ImageEditStorage.digest(input, progress);
        }
    }

    static String rotateBatch(Context context, List<Long> ids, ImageOrientation transform,
                              TaskUi.Progress progress) throws Exception {
        return rotateBatch(context, ids, transform, progress, new FileOperations(context));
    }

    static String rotateBatch(Context context, List<Long> ids, ImageOrientation transform,
                              TaskUi.Progress progress, FileOperations files) throws Exception {
        synchronized (ROTATE_LOCK) {
            return new BatchRotation(context, files, transform, progress).run(ids);
        }
    }

    private static Map<Long, Models.MediaItem> eligibleMedia(AppDatabase db, List<Long> ids) {
        String[] args = ids.stream().map(String::valueOf).toArray(String[]::new);
        Map<Long, Models.MediaItem> result = new HashMap<>();
        for (Models.MediaItem item : db.rawMedia("SELECT * FROM media WHERE deleted=0 AND offline=0"
                + " AND is_video=0 AND id IN (" + BulkMetadataEdit.marks(args.length) + ")", args, false))
            result.put(item.id, item);
        return result;
    }

    private record Candidate(Models.MediaItem item, PreparedEdit edit, Exception failure) {}
    private record Publication(PreparedEdit edit, ImageEditStorage.PendingCommit pending) {}

    private static final class BatchRotation {
        private final Context context;
        private final FileOperations files;
        private final ImageOrientation transform;
        private final TaskUi.Progress progress;
        private final long epoch;
        private final List<ImageEditStorage.PendingCommit> pending = new ArrayList<>();
        private final Set<String> changed = new LinkedHashSet<>();
        private final List<String> errors = new ArrayList<>();
        private int total, done, skipped;
        private long lastProgressMs = -80;
        private int lastReported = -1;

        BatchRotation(Context context, FileOperations files, ImageOrientation transform, TaskUi.Progress progress) {
            this.context = context;
            this.files = files;
            this.transform = transform;
            this.progress = progress;
            epoch = FileJobs.epoch(context);
        }

        String run(List<Long> ids) throws Exception {
            List<Long> unique = new ArrayList<>(new LinkedHashSet<>(ids));
            total = unique.size();
            report();
            List<Models.MediaItem> items = loadItems(unique);
            if (!progress.cancelled) {
                skipped = total - items.size();
                report();
            }
            try {
                for (int offset = 0; offset < items.size() && !progress.cancelled; offset += MAX_IN_FLIGHT) {
                    runWave(items.subList(offset, Math.min(offset + MAX_IN_FLIGHT, items.size())));
                }
            } finally {
                try {
                    synchronized (SidecarManager.LOCK) {
                        flush();
                    }
                } finally {
                    ImageEditStorage.notifyChanged(context, changed);
                }
            }
            String summary = "已旋转 " + done + " 张，跳过 " + skipped + " 项";
            if (progress.cancelled) summary += "，已停止";
            return errors.isEmpty() ? summary : summary + "\n" + String.join("\n", errors);
        }

        private List<Models.MediaItem> loadItems(List<Long> ids) {
            List<Models.MediaItem> result = new ArrayList<>();
            for (int start = 0; start < ids.size() && !progress.cancelled; start += MEDIA_PAGE) {
                List<Long> page = ids.subList(start, Math.min(start + MEDIA_PAGE, ids.size()));
                Map<Long, Models.MediaItem> samePage = eligibleMedia(files.db, page);
                for (Long id : page) {
                    Models.MediaItem item = samePage.get(id);
                    if (item != null) result.add(item);
                }
            }
            return result;
        }

        private Candidate prepareItem(Models.MediaItem item) {
            try {
                progress.check();
                FileOperations worker = new FileOperations(context);
                Source source = inspect(context, item, worker, epoch);
                if (!source.canOverwrite(source.format)) return new Candidate(item, null, null);
                PreparedEdit edit = prepare(context, worker, source, FULL, transform, source.format,
                        true, true, true, progress);
                return new Candidate(item, edit, null);
            } catch (Exception failure) {
                return new Candidate(item, null, failure);
            }
        }

        private void runWave(List<Models.MediaItem> items) throws Exception {
            List<CompletableFuture<Candidate>> work = new ArrayList<>(items.size());
            try {
                for (Models.MediaItem item : items) {
                    if (progress.cancelled) break;
                    work.add(CompletableFuture.supplyAsync(() -> prepareItem(item), BATCH_POOL));
                }
                List<PreparedEdit> ready = new ArrayList<>(work.size());
                for (CompletableFuture<Candidate> future : work) {
                    Candidate candidate = future.join();
                    if (progress.cancelled) break;
                    if (candidate.edit == null) skip(candidate.item, candidate.failure);
                    else ready.add(candidate.edit);
                }
                if (ready.isEmpty() || progress.cancelled) return;
                synchronized (SidecarManager.LOCK) {
                    publishWave(registerIntents(ready));
                }
            } finally {
                for (CompletableFuture<Candidate> future : work) {
                    // The worker still owns its stage until it exits.
                    Candidate candidate = future.handle((result, failure) -> result).join();
                    if (candidate != null && candidate.edit != null) candidate.edit.clean(context);
                }
            }
        }

        private List<Publication> registerIntents(List<PreparedEdit> ready) throws Exception {
            List<Publication> publications = new ArrayList<>(ready.size());
            SQLiteDatabase sql = files.db.getWritableDatabase();
            // Recovery must see durable intents before any of the original files are replaced.
            sql.beginTransactionNonExclusive();
            try {
                List<Long> ids = new ArrayList<>(ready.size());
                for (PreparedEdit edit : ready) ids.add(edit.source.item.id);
                Map<Long, Models.MediaItem> current = eligibleMedia(files.db, ids);
                for (PreparedEdit edit : ready) {
                    if (progress.cancelled) break;
                    Models.MediaItem item;
                    try {
                        item = currentEditTarget(context, edit.source, current.get(edit.source.item.id));
                    } catch (Exception stale) {
                        skip(edit.source.item, stale);
                        continue;
                    }
                    try {
                        publications.add(new Publication(edit, ImageEditStorage.journal(files, item, edit)));
                    } catch (IOException unavailable) {
                        skip(item, unavailable);
                    }
                }
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }
            return publications;
        }

        private void publishWave(List<Publication> publications) throws Exception {
            boolean hasDocument = false;
            int attempted = 0;
            try {
                while (attempted < publications.size() && !progress.cancelled) {
                    Publication publication = publications.get(attempted++);
                    PreparedEdit edit = publication.edit;
                    try {
                        ImageEditStorage.publish(context, files, publication.pending, edit);
                    } catch (ImageEditStorage.UnresolvedEdit uncertain) {
                        throw uncertain;
                    } catch (Exception failure) {
                        skip(edit.source.item, failure);
                        continue;
                    }
                    pending.add(publication.pending);
                    ImageEditStorage.holdForBatch(publication.pending);
                    hasDocument |= edit.backup != null;
                    done++;
                    files.checkpoint.reached("EDIT_PUBLISHED", publication.pending.job());
                    if (pending.size() == BATCH_COMMIT_SIZE) flush();
                    report();
                }
            } finally {
                try {
                    ImageEditStorage.rollBackUnattempted(files, publications.subList(attempted, publications.size())
                            .stream().map(Publication::pending).collect(java.util.stream.Collectors.toList()));
                } finally {
                    // A document provider needs its rollback files until the DB commit succeeds.
                    if (hasDocument || progress.cancelled) flush();
                }
            }
        }

        private void flush() throws Exception {
            if (pending.isEmpty()) return;
            try {
                if (epoch != FileJobs.epoch(context)) throw new IOException("图库已变化，编辑任务待恢复");
                ImageEditStorage.commitBatch(files, pending);
                for (ImageEditStorage.PendingCommit edit : pending) changed.add(edit.uri());
            } finally {
                ImageEditStorage.releaseBatch(pending);
                pending.clear();
            }
        }

        private void skip(Models.MediaItem item, Exception failure) {
            skipped++;
            if (failure != null && errors.size() < 3)
                errors.add(item.name + "：" + SidecarManager.message(failure));
            report();
        }

        private void report() {
            int processed = done + skipped;
            long now = SystemClock.uptimeMillis();
            if (!progress.cancelled && processed != lastReported
                    && (processed == total || now - lastProgressMs >= 80)) {
                progress.set("正在处理 " + processed + " / " + total);
                lastProgressMs = now;
                lastReported = processed;
            }
        }
    }

    private static InputStream open(FileOperations files, StorageAccess.Ref ref) throws Exception {
        InputStream in = files.input(ref);
        if (in == null) throw new IOException("无法读取图片");
        return in;
    }

    private static ImageDecoder.Source decoderSource(Context context, Source source) {
        return decoderSource(context, source.ref);
    }

    private static ImageDecoder.Source decoderSource(Context context, StorageAccess.Ref ref) {
        return ref.file != null ? ImageDecoder.createSource(ref.file)
                : ImageDecoder.createSource(context.getContentResolver(), ref.uri);
    }

    private static Rect pixelRect(RectF unit, int width, int height) {
        int left = Math.max(0, Math.min(width - 1, Math.round(unit.left * width)));
        int top = Math.max(0, Math.min(height - 1, Math.round(unit.top * height)));
        int right = Math.max(left + 1, Math.min(width, Math.round(unit.right * width)));
        int bottom = Math.max(top + 1, Math.min(height, Math.round(unit.bottom * height)));
        return new Rect(left, top, right, bottom);
    }

    private static float safetyScale(int width, int height, boolean batch) {
        // Each of the two concurrent decoders can hold both its input and output.
        long budget = Math.min(MAX_PIXELS,
                Math.max(1_000_000L, Runtime.getRuntime().maxMemory() / (batch ? 24L : 12L)));
        return (float)Math.min(1, Math.min((double)MAX_EDGE / Math.max(width, height),
                Math.sqrt((double)budget / ((long)width * height))));
    }

    private static int regionSample(int width, int height, boolean batch) {
        float scale = safetyScale(width, height, batch);
        int sample = 1;
        while (1f / sample > scale) sample *= 2;
        return sample;
    }

    @SuppressWarnings("deprecation")
    private static Bitmap decodeRegion(Context context, Source source, StorageAccess.Ref input,
                                       Rect upright, ImageOrientation transform, boolean batch) throws Exception {
        RectF unit = new RectF((float)upright.left / source.width(), (float)upright.top / source.height(),
                (float)upright.right / source.width(), (float)upright.bottom / source.height());
        Rect raw = pixelRect(source.exif.inverse().mapUnit(unit), source.rawWidth, source.rawHeight);
        boolean whole = raw.left == 0 && raw.top == 0 && raw.right == source.rawWidth
                && raw.bottom == source.rawHeight;
        if (!whole) {
            try (ParcelFileDescriptor descriptor = input.file != null
                    ? ParcelFileDescriptor.open(input.file, ParcelFileDescriptor.MODE_READ_ONLY)
                    : context.getContentResolver().openFileDescriptor(input.uri, "r")) {
                if (descriptor != null) {
                    BitmapRegionDecoder region = BitmapRegionDecoder.newInstance(descriptor.getFileDescriptor(), false);
                    if (region != null) try {
                        BitmapFactory.Options options = new BitmapFactory.Options();
                        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
                        options.inSampleSize = regionSample(raw.width(), raw.height(), batch);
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
        Bitmap fallback = ImageDecoder.decodeBitmap(decoderSource(context, input), (decoder, info, data) -> {
            int width = info.getSize().getWidth(), height = info.getSize().getHeight();
            float safe = safetyScale(width, height, batch);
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

    static void writeBitmap(File stage, Bitmap bitmap, Format format, boolean losslessWebp) throws IOException {
        writeBitmap(stage, bitmap, format, losslessWebp, true);
    }

    @SuppressWarnings("deprecation")
    private static void writeBitmap(File stage, Bitmap bitmap, Format format, boolean losslessWebp,
                                    boolean sync) throws IOException {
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
            if (sync) out.getFD().sync();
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

    private static void verify(File file, Format format, boolean durableSync) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), bounds);
        if (file.length() <= 0 || bounds.outWidth <= 0 || bounds.outHeight <= 0
                || !format.mime.equals(bounds.outMimeType))
            throw new IOException("无法校验编码后的图片");
        if (durableSync) {
            try (java.io.RandomAccessFile durable = new java.io.RandomAccessFile(file, "rw")) {
                durable.getFD().sync();
            }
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
