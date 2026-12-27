package com.animeshelf.app;

import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Looper;
import android.widget.ImageView;

import com.animeshelf.app.hidden.HiddenPrefs;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ThreadPoolExecutor;

/** Optional, visible-only second pass. All state is guarded by the normal loader's request lock. */
public final class ThumbnailDetails {
    private final ThumbnailLoader loader;
    private final ThreadPoolExecutor worker;
    private final WeakHashMap<ImageView, Slot> slots = new WeakHashMap<>();
    private final LinkedHashMap<String, Job> jobs = new LinkedHashMap<>();
    // An index into the existing LRU, never a second store of bitmaps.
    private final LinkedHashMap<String, Cached> retained = new LinkedHashMap<>(8, .75f, true);
    private record Cached(String uri, int bytes) {}
    private final int maxBytes;
    private int bytes;
    private Job running;

    ThumbnailDetails(ThumbnailLoader loader) {
        this.loader = loader;
        worker = loader.newBoundedPool(1, 1, "AnimeShelf-VisibleDetail");
        maxBytes = loader.memory.maxSize() / 3;
    }

    /** Divide a finite allowance between visible tiles, including partly visible edge rows. */
    public int pixelLimit(int visible) {
        return Math.min(3 * 1024 * 1024, Math.min(maxBytes / 4,
                loader.memory.maxSize() / 8 / Math.max(1, visible)));
    }

    private static final class Slot {
        final Models.MediaItem item;
        final Object tag;
        final String uri;
        boolean invalid;
        final Bitmap base;
        final String key;
        final int width, height;
        final boolean fit;
        Job job;

        Slot(Models.MediaItem item, ImageView image, Bitmap base, String key) {
            this.item = item;
            this.uri = item.uri;
            this.tag = image.getTag();
            this.base = base;
            this.key = key;
            width = image.getWidth();
            height = image.getHeight();
            fit = image.getScaleType() == ImageView.ScaleType.FIT_CENTER;
        }
    }

    private static Bitmap bitmap(ImageView image) {
        return image.getDrawable() instanceof BitmapDrawable d ? d.getBitmap() : null;
    }

    private static void show(ImageView image, Bitmap bitmap) {
        if (image instanceof MediaAdapter.FadeImageView fade) fade.prepareForBind(false);
        image.setImageBitmap(bitmap);
    }

    /** True only while the first pass is outstanding. Never race the normal delivery queue. */
    public boolean request(Models.MediaItem item, ImageView image, int budget) {
        if (item == null || item.video || item.offline || item.hidden || item.uri == null
                || item.uri.isEmpty() || budget <= 0 || !(image.getTag() instanceof String tag)) return false;
        synchronized (loader.requests) {
            if (loader.requests.containsKey(tag)) return true;
            if (PerformanceBudget.prefetchRows() == 0) return false;
            Bitmap current = bitmap(image);
            if (current == null || current.isRecycled()) return false;
            String version = ThumbnailLoader.mediaVersion(item);
            int sep = tag.lastIndexOf('@');
            if (sep <= item.uri.length() || tag.lastIndexOf('@', sep - 1) != item.uri.length()
                    || !tag.startsWith(item.uri) || !tag.substring(sep + 1).equals(version)) return false;
            Slot old = slots.get(image);
            if (old != null && old.invalid) return false;
            Bitmap base = old == null ? current : old.base;
            int w = item.width, h = item.height;
            // Some providers store unrotated dimensions. The displayed preview is already oriented.
            if (w <= 0 || h <= 0) {
                // Estimate aspect only, leaving the actual source cap to the decoder header.
                int scale = 1 + 2048 / Math.max(base.getWidth(), base.getHeight());
                w = base.getWidth() * scale;
                h = base.getHeight() * scale;
            } else if (w != h && base.getWidth() != base.getHeight()
                    && (w > h) != (base.getWidth() > base.getHeight())) {
                int sw = w; w = h; h = sw;
            }
            boolean fit = image.getScaleType() == ImageView.ScaleType.FIT_CENTER;
            int target = ThumbnailSizePolicy.target(w, h, image.getWidth(), image.getHeight(), fit, budget);
            if (target <= 0 || ThumbnailSizePolicy.sufficient(base.getWidth(), base.getHeight(), target)) {
                if (old != null) release(image);
                return false;
            }
            // Negative size reserves an in-memory namespace; never look up or write a disk variant.
            String key = ThumbnailLoader.key(item.uri, -target, version, false);
            if (old != null && old.key.equals(key) && old.tag == tag && old.fit == fit
                    && old.width == image.getWidth() && old.height == image.getHeight()) return false;
            forget(image);
            if (current.getAllocationByteCount() > 4L * budget && current != base) show(image, base);
            Slot slot = new Slot(item, image, base, key);
            slots.put(image, slot);
            Bitmap hit = retained.get(key) != null ? loader.memory.get(key) : null;
            if (hit != null && !hit.isRecycled() && hit.getAllocationByteCount() <= 4L * budget) {
                show(image, hit);
                return false;
            }
            Job job = jobs.get(key);
            if (job == null) {
                job = new Job(item.uri, key, target, budget);
                jobs.put(key, job);
            }
            slot.job = job;
            startNext();
            return false;
        }
    }

    private void startNext() {
        if (running != null || jobs.isEmpty() || worker.isShutdown()) return;
        running = jobs.values().iterator().next();
        worker.execute(running);
    }

    private final class Job implements Runnable {
        final String uri, key;
        final int target, budget;
        final long visibility = HiddenPrefs.visibilityRevision();
        final CancellationSignal cancel = new CancellationSignal();

        Job(String uri, String key, int target, int budget) {
            this.uri = uri;
            this.key = key;
            this.target = target;
            this.budget = budget;
        }

        @Override public void run() {
            Bitmap result = null;
            try {
                if (!cancel.isCanceled() && !PerformanceBudget.refresh(loader.context)) {
                    Uri src = Uri.parse(uri);
                    ImageDecoder.Source source = "file".equals(src.getScheme())
                            ? ImageDecoder.createSource(new File(src.getPath()))
                            : ImageDecoder.createSource(loader.context.getContentResolver(), src);
                    result = ImageDecoder.decodeBitmap(source, (decoder, info, ignored) -> {
                        cancel.throwIfCanceled();
                        int[] size = ThumbnailSizePolicy.decodedSize(info.getSize().getWidth(),
                                info.getSize().getHeight(), target, budget);
                        decoder.setTargetSize(size[0], size[1]);
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    });
                }
            } catch (IOException | RuntimeException | OutOfMemoryError unavailable) {
                // Keep the already visible thumbnail. No failure placeholder or retry loop.
            }
            Bitmap decoded = result;
            loader.main.post(() -> finish(this, decoded));
        }
    }

    private void finish(Job job, Bitmap result) {
        synchronized (loader.requests) {
            if (running != job) return;
            running = null;
            if (PerformanceBudget.prefetchRows() == 0) {
                clear(null);
                return;
            }
            boolean accepted = jobs.remove(job.key, job) && !job.cancel.isCanceled()
                    && job.visibility == HiddenPrefs.visibilityRevision()
                    && result != null && result.getAllocationByteCount() <= 4L * job.budget;
            boolean used = false;
            var it = slots.entrySet().iterator();
            while (it.hasNext()) {
                var entry = it.next();
                ImageView image = entry.getKey();
                Slot slot = entry.getValue();
                if (slot.job != job) continue;
                slot.job = null;
                if (!accepted || image == null || image.getTag() != slot.tag
                        || !image.isAttachedToWindow() || !image.isShown() || !image.hasWindowFocus()
                        || image.getWidth() != slot.width || image.getHeight() != slot.height
                        || (image.getScaleType() == ImageView.ScaleType.FIT_CENTER) != slot.fit
                        || slot.item.hidden || slot.item.offline || slot.item.video
                        || !job.uri.equals(slot.item.uri)
                        || !job.key.equals(ThumbnailLoader.key(job.uri, -job.target,
                                ThumbnailLoader.mediaVersion(slot.item), false))) {
                    it.remove();
                    if (image != null && image.getTag() == slot.tag && bitmap(image) != slot.base)
                        show(image, slot.base);
                    continue;
                }
                show(image, result);
                used = true;
            }
            if (used) {
                try { remember(job, result); }
                catch (OutOfMemoryError pressure) { clear(null); }
            }
            startNext();
        }
    }

    private void remember(Job job, Bitmap result) {
        int size = result.getAllocationByteCount();
        if (size > maxBytes) return;
        evict(job.key);
        while (!retained.isEmpty() && bytes + size > maxBytes) evict(retained.keySet().iterator().next());
        retained.put(job.key, new Cached(job.uri, size));
        bytes += size;
        loader.memory.put(job.key, result);
    }

    private void evict(String key) {
        Cached entry = retained.remove(key);
        if (entry != null) {
            bytes -= entry.bytes;
            loader.memory.remove(key);
        }
    }

    // Caller holds loader.requests. Removing one subscriber must not cancel another tile's job.
    void forget(ImageView image) {
        Slot s = slots.remove(image);
        if (s == null || s.job == null) return;
        for (Slot other : slots.values()) if (other.job == s.job) return;
        jobs.remove(s.key, s.job);
        s.job.cancel.cancel();
    }

    public void cancelPending(ImageView image) {
        synchronized (loader.requests) {
            Slot slot = slots.get(image);
            if (slot != null && slot.job != null) release(image);
        }
    }

    public void release(ImageView image) {
        synchronized (loader.requests) {
            Slot slot = slots.get(image);
            if (slot == null || slot.invalid) return;
            forget(image);
            if (image.getTag() == slot.tag && bitmap(image) != slot.base)
                show(image, slot.base);
        }
    }

    /** File invalidation may run off main. Never touch a rebound view from a posted callback. */
    void clear(Set<String> uris) {
        synchronized (loader.requests) {
            for (String key : new ArrayList<>(retained.keySet())) {
                if (uris == null || uris.contains(retained.get(key).uri)) evict(key);
            }
            jobs.values().removeIf(job -> {
                if (uris != null && !uris.contains(job.uri)) return false;
                job.cancel.cancel();
                return true;
            });
            for (var entry : new ArrayList<>(slots.entrySet())) {
                ImageView image = entry.getKey();
                Slot slot = entry.getValue();
                if (image == null || (uris != null && !uris.contains(slot.uri))) continue;
                if (slot.invalid && uris == null) continue;
                slot.invalid = true;
                slot.job = null;
                boolean invalidate = uris != null;
                Runnable drop = () -> {
                    synchronized (loader.requests) {
                        if (!slots.remove(image, slot) || image.getTag() != slot.tag) return;
                        if (invalidate) {
                            image.setTag(null);
                            show(image, null);
                        } else if (bitmap(image) != slot.base) show(image, slot.base);
                    }
                };
                if (Looper.myLooper() == Looper.getMainLooper()) drop.run();
                else loader.main.post(drop);
            }
        }
    }

    public boolean idle() {
        synchronized (loader.requests) { return running == null && jobs.isEmpty(); }
    }

    void shutdown() {
        clear(null);
        worker.shutdownNow();
    }
}
