package com.animeshelf.app;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.util.HashSet;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One editor visit. Retain the draft and pending operations, never the old view tree. */
final class ThemeStudioSession {
    static final Handler MAIN = new Handler(Looper.getMainLooper());
    static final ThreadPoolExecutor IO = new ThreadPoolExecutor(1, 1, 15,
            TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> new Thread(r, "ThemeStudio"));
    static { IO.allowCoreThreadTimeOut(true); }

    final Context app;
    final ThemeSpec original;
    private final long openedAt;
    ThemeSpec draft;
    int page, scroll;
    boolean collapsed, advanced, picking, importing, saving, saved;
    String message;
    Runnable listener;
    private final HashSet<String> imported = new HashSet<>();
    private boolean closed;

    ThemeStudioSession(Context context) {
        app = context.getApplicationContext();
        openedAt = ThemeSpec.revision(context);
        original = ThemeSpec.load(context);
        draft = original.copy();
    }

    boolean dirty() { return !original.same(draft); }
    boolean busy() { return picking || importing || saving || saved; }

    void select(Uri uri, boolean header) {
        picking = false;
        if (closed || busy() || uri == null || !ThemeSpec.allowed(app)) return;
        if (!"content".equals(uri.getScheme()) || android.text.TextUtils.isEmpty(uri.getAuthority())) {
            message = "无法访问这张图片，请从系统选择器重新选择";
            changed();
            return;
        }
        importing = true;
        changed();
        IO.execute(() -> {
            try {
                String id = ThemeImages.importImage(app, uri);
                MAIN.post(() -> {
                    importing = false;
                    imported.add(id);
                    if (!closed && ThemeSpec.allowed(app)) {
                        if (header) {
                            draft.header = id;
                            draft.headerMode = 2;
                            draft.headX = draft.headY = .5f;
                            page = 1;
                        } else {
                            draft.background = id;
                            draft.enabled = true;
                            draft.bgX = draft.bgY = .5f;
                            page = 0;
                        }
                        collapsed = false;
                    }
                    discardUnused();
                    changed();
                });
            } catch (IOException | RuntimeException | OutOfMemoryError error) {
                MAIN.post(() -> {
                    importing = false;
                    message = error instanceof IOException && error.getMessage() != null
                            ? error.getMessage() : "无法读取图片，请更换一张重试";
                    changed();
                });
            }
        });
    }

    void apply() {
        if (closed || busy() || !dirty()) return;
        ThemeSpec selected = draft.copy();
        saving = true;
        changed();
        IO.execute(() -> {
            try {
                selected.save(app, openedAt);
                MAIN.post(() -> {
                    saving = false;
                    saved = true;
                    imported.clear(); // Active assets now belong to the persisted configuration.
                    changed();
                });
            } catch (IOException | RuntimeException | OutOfMemoryError error) {
                MAIN.post(() -> {
                    saving = false;
                    message = ThemeSpec.revision(app) != openedAt
                            ? "外观已更改，请退出并重新打开"
                            : "未能保存外观，请检查图片和存储空间后重试";
                    changed();
                });
            }
        });
    }

    void close() {
        closed = true;
        listener = null;
        discardUnused();
    }

    void discardUnused() {
        imported.removeIf(id -> {
            if (!closed && (id.equals(draft.background) || id.equals(draft.header))) return false;
            // Same queue as apply. A late close cannot delete an image the save just published.
            IO.execute(() -> ThemeImages.discard(app, id));
            return true;
        });
    }

    private void changed() {
        if (listener != null) listener.run();
    }
}
