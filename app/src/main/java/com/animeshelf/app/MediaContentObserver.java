package com.animeshelf.app;

import android.content.ContentResolver;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Foreground debounced ContentObserver for MediaStore image/video collections.
 * Coalesces burst media writes into a single incremental sync trigger.
 */
final class MediaContentObserver extends ContentObserver {
    static final long DEFAULT_DEBOUNCE_MS = 1_500L;

    private final Handler handler;
    private final long debounceMs;
    private final Runnable onDebouncedChange;
    private final AtomicInteger pendingEvents = new AtomicInteger();
    private boolean registered;

    private final Runnable fire = this::dispatchDebounced;

    private void dispatchDebounced() {
        if (!registered) return;
        pendingEvents.set(0);
        onDebouncedChange.run();
    }

    MediaContentObserver(Runnable onDebouncedChange) {
        this(new Handler(Looper.getMainLooper()), DEFAULT_DEBOUNCE_MS, onDebouncedChange);
    }

    MediaContentObserver(Handler handler, long debounceMs, Runnable onDebouncedChange) {
        super(handler);
        this.handler = handler;
        this.debounceMs = Math.max(100L, debounceMs);
        this.onDebouncedChange = onDebouncedChange;
    }

    static boolean isMediaUri(Uri uri) {
        if (uri == null) return true;
        List<String> segments = uri.getPathSegments();
        if (segments == null || segments.size() < 2) return true;
        String bucket = segments.get(1);
        return "images".equals(bucket) || "video".equals(bucket);
    }

    void register(ContentResolver resolver) {
        if (resolver == null || registered) return;
        registered = true;
        resolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, this);
        resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, this);
    }

    void unregister(ContentResolver resolver) {
        if (!registered) return;
        registered = false;
        handler.removeCallbacks(fire);
        pendingEvents.set(0);
        if (resolver != null) {
            resolver.unregisterContentObserver(this);
        }
    }

    boolean isRegistered() {
        return registered;
    }

    int pendingEventCount() {
        return pendingEvents.get();
    }

    @Override
    public void onChange(boolean selfChange) {
        onChange(selfChange, null);
    }

    @Override
    public void onChange(boolean selfChange, Uri uri) {
        if (!registered || !isMediaUri(uri)) return;
        pendingEvents.incrementAndGet();
        handler.removeCallbacks(fire);
        handler.postDelayed(fire, debounceMs);
    }
}
