package com.animeshelf.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.util.LruCache;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Immutable local assets. The worker lock serializes publication, trimming of disk derivatives
 * and decoding so concurrent UI requests for the same layer share work. No lock on UI trim().
 */
final class ThemeImages {
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final int MEMORY_LIMIT = 12 * 1024 * 1024;
    private static final int DISK_LIMIT = 24 * 1024 * 1024;
    private static final LruCache<String, Bitmap> MEMORY = new LruCache<>(MEMORY_LIMIT) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };
    private static boolean pruned;
    // Single writer under render's lock. Instrumentation reads deltas, never asset identities.
    static volatile long decodeCount, renderCount, writeCount, blurCount;

    private ThemeImages() {}

    static boolean validId(String id) { return id != null && ID.matcher(id).matches(); }

    /** Caller owns the new ID until ThemeSpec has been committed. */
    static synchronized String importImage(Context context, Uri uri) throws IOException {
        File stage = null;
        Bitmap imported = null;
        try {
            ThemePixels.checkInterrupted();
            ThemeInput.check(context, uri);
            prune(context);
            String id = UUID.randomUUID().toString();
            File dir = directory(context.getFilesDir());
            stage = new File(dir, id + ".tmp");
            ImageDecoder.Source source = "file".equals(uri.getScheme())
                    ? ImageDecoder.createSource(new File(uri.getPath()))
                    : ImageDecoder.createSource(context.getContentResolver(), uri);
            imported = ThemePixels.read(source, 3072);
            ThemePixels.checkInterrupted();
            try {
                write(stage, imported, true);
            } catch (IOException error) {
                throw new IOException("无法写入主题副本，请检查存储空间", error);
            }
            imported.recycle();
            imported = null;
            verify(stage);
            ThemePixels.checkInterrupted();
            ThemeInput.check(context, uri);
            if (!stage.renameTo(new File(dir, id + ".img"))) throw new IOException("无法保存主题副本");
            return id;
        } catch (OutOfMemoryError error) {
            throw memoryFailure(error);
        } catch (SecurityException denied) {
            throw new IOException("无法访问这张图片，请重新选择", denied);
        } catch (ImageDecoder.DecodeException | RuntimeException | java.io.FileNotFoundException invalid) {
            throw new IOException("无法读取图片，请选择其他可用图片", invalid);
        } finally {
            if (imported != null) imported.recycle();
            if (stage != null) stage.delete();
        }
    }

    static synchronized void validate(Context context, String id) throws IOException {
        requireVisible(context, id);
        try {
            verify(master(context, id));
        } catch (OutOfMemoryError error) {
            throw memoryFailure(error);
        } catch (RuntimeException | IOException error) {
            throw new IOException("主题副本不可用，请重新选择图片", error);
        }
    }

    private static void verify(File file) throws IOException {
        ThemePixels.read(ImageDecoder.createSource(file), 64).recycle();
    }

    static synchronized int[] colors(Context context, String id) throws IOException {
        try {
            return ThemePixels.palette(source(context, id, 96));
        } catch (OutOfMemoryError error) {
            throw memoryFailure(error);
        }
    }

    /** Shared, uncropped preview. The caller must not recycle it. */
    static synchronized Bitmap source(Context context, String id, int maxEdgePx) throws IOException {
        requireVisible(context, id);
        int edge = Math.min(1440, Math.max(1, maxEdgePx));
        String key = id + "-source-" + edge;
        Bitmap hit = MEMORY.get(key);
        if (hit != null) return hit;
        try {
            Bitmap image = ThemePixels.read(ImageDecoder.createSource(master(context, id)), edge);
            return publish(context, id, key, image);
        } catch (OutOfMemoryError error) {
            throw memoryFailure(error);
        } catch (RuntimeException | IOException error) {
            throw new IOException("无法读取主题副本，请重新选择图片", error);
        }
    }

    /** UI fast path. Does not take the worker lock or touch the file system. */
    static Bitmap peek(Context context, String id, int width, int height, float x, float y, int blurDp) {
        if (width <= 0 || height <= 0 || !validId(id) || !ThemeSpec.allowed(context)) return null;
        try {
            ThemePixels.Target target = ThemePixels.target(width, height, blurDp,
                    context.getResources().getDisplayMetrics().density);
            return MEMORY.get(layerKey(id, target, focus(x), focus(y)));
        } catch (IOException unavailable) {
            return null;
        }
    }

    private static String layerKey(String id, ThemePixels.Target target, int fx, int fy) {
        return id + "-1-" + target.width() + "x" + target.height() + "-" + fx + "-" + fy + "-" + target.radius();
    }

    /** Shared cover layer. Colors and scrim opacity are deliberately not part of its cache key. */
    static synchronized Bitmap render(Context context, String id, int width, int height,
                                      float x, float y, int blurDp) throws IOException {
        requireVisible(context, id);
        ThemePixels.Target target = ThemePixels.target(width, height, blurDp,
                context.getResources().getDisplayMetrics().density);
        int fx = focus(x), fy = focus(y);
        String key = layerKey(id, target, fx, fy);
        Bitmap hit = MEMORY.get(key);
        if (hit != null) return hit;
        try {
            File file = master(context, id);
            Bitmap image = cached(context, key, target);
            if (image == null) {
                if(BuildConfig.DEBUG){
                    decodeCount++;
                    renderCount++;
                    if(target.radius()>0)blurCount++;
                }
                image = ThemePixels.cover(ImageDecoder.createSource(file), target, fx / 10000f, fy / 10000f);
                requireVisible(context, id);
                cache(context, key, image);
            }
            return publish(context, id, key, image);
        } catch (OutOfMemoryError error) {
            throw memoryFailure(error);
        } catch (RuntimeException | IOException error) {
            throw new IOException("主题副本不可用，请重新选择图片", error);
        }
    }

    private static int focus(float value) {
        return Float.isFinite(value) ? Math.max(0, Math.min(10000, Math.round(value * 10000f))) : 5000;
    }

    private static void requireVisible(Context context, String id) throws IOException {
        ThemePixels.checkInterrupted();
        if (!validId(id) || !ThemeSpec.allowed(context)) throw new IOException("当前不可使用主题图片");
    }

    private static Bitmap publish(Context context, String id, String key, Bitmap image) throws IOException {
        requireVisible(context, id);
        MEMORY.put(key, image);
        return image;
    }

    private static IOException memoryFailure(OutOfMemoryError error) {
        trim();
        return new IOException("内存不足，请稍后重试或换一张较小的图片", error);
    }

    static void trim() {
        // Displayed bitmaps remain owned by the corresponding views.
        MEMORY.evictAll();
    }

    private static File master(Context context, String id) throws IOException {
        if (!validId(id)) throw new IOException("主题图片标识无效");
        prune(context);
        File image = new File(directory(context.getFilesDir()), id + ".img");
        if (!image.isFile() || Files.isSymbolicLink(image.toPath())) throw new IOException("主题副本已丢失");
        return image;
    }

    private static File directory(File root) throws IOException {
        File dir = new File(root, "theme");
        if (Files.isSymbolicLink(dir.toPath()) || (!dir.isDirectory() && !dir.mkdirs()))
            throw new IOException("无法访问主题目录");
        return dir;
    }

    private static void write(File stage, Bitmap image, boolean persistent) throws IOException {
        if (!stage.createNewFile()) throw new IOException("无法创建临时文件");
        Bitmap.CompressFormat format = persistent && !image.hasAlpha()
                ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG;
        try (FileOutputStream out = new FileOutputStream(stage)) {
            if (!image.compress(format, 95, out)) throw new IOException("图像编码失败");
            if (persistent) out.getFD().sync();
        }
    }

    private static Bitmap cached(Context context, String key, ThemePixels.Target target) {
        try {
            File file = new File(directory(context.getCacheDir()), key + ".png");
            if (!file.isFile() || Files.isSymbolicLink(file.toPath())) return null;
            if(BuildConfig.DEBUG)decodeCount++;
            Bitmap image = ThemePixels.read(ImageDecoder.createSource(file), Math.max(target.width(), target.height()));
            if (image.getWidth() == target.width() && image.getHeight() == target.height()) return image;
            image.recycle();
        } catch (IOException | RuntimeException ignored) {
            // Regenerate from the private master even when the system has evicted a cache file.
        }
        return null;
    }

    private static void cache(Context context, String key, Bitmap image) {
        File stage = null;
        try {
            File dir = directory(context.getCacheDir());
            stage = new File(dir, key + ".tmp");
            if(BuildConfig.DEBUG)writeCount++;
            write(stage, image, false);
            if (!stage.renameTo(new File(dir, key + ".png"))) return;
            File[] entries = dir.listFiles((parent, name) -> name.endsWith(".png"));
            if (entries == null) return;
            Arrays.sort(entries, Comparator.comparingLong(File::lastModified).reversed());
            long bytes = 0;
            for (int i = 0; i < entries.length; i++) {
                bytes += entries[i].length();
                if (i >= 12 || bytes > DISK_LIMIT) entries[i].delete();
            }
        } catch (IOException | RuntimeException ignored) {
            // Disk cache is expendable. Do not fail a usable in-memory render.
        } finally {
            if (stage != null) stage.delete();
        }
    }

    // Only the first operation in a process sweeps orphan drafts. Subsequent edits can be active.
    private static void prune(Context context) {
        if (pruned) return;
        ThemeSpec live = ThemeSpec.load(context);
        sweep(context.getFilesDir(), live, null);
        sweep(context.getCacheDir(), live, null);
        pruned = true;
    }

    private static boolean references(ThemeSpec spec, String id) {
        return id.equals(spec.background) || id.equals(spec.header);
    }

    private static void sweep(File root, ThemeSpec live, String only) {
        File dir = new File(root, "theme");
        if (Files.isSymbolicLink(dir.toPath())) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            String name = file.getName();
            if (name.length() <= 36) continue;
            String id = name.substring(0, 36);
            if (!validId(id) || (only != null && !only.equals(id))) continue;
            if (name.endsWith(".tmp") || !references(live, id)) file.delete();
        }
    }

    static synchronized void discard(Context context, String id) {
        if (!validId(id)) return;
        ThemeSpec live = ThemeSpec.load(context);
        if (references(live, id)) return;
        for (String key : MEMORY.snapshot().keySet()) if (key.startsWith(id + "-")) MEMORY.remove(key);
        sweep(context.getFilesDir(), live, id);
        sweep(context.getCacheDir(), live, id);
    }

    /** Called on the worker only after successful publication of the new configuration. */
    static synchronized void cleanup(Context context, ThemeSpec before, ThemeSpec after) {
        if (validId(before.background) && !references(after, before.background)) discard(context, before.background);
        if (validId(before.header) && !references(after, before.header)) discard(context, before.header);
    }
}
