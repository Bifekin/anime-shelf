package com.animeshelf.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One visit to one actual viewer member. UI submissions and callbacks are main-thread only. */
final class OcrSession {
    record Line(int block, String text, RectF box) {}
    interface Reader {
        List<Line> read(Bitmap bitmap, boolean japanese) throws IOException;
        void close();
    }
    interface Source {
        void verify() throws IOException;
        OcrDecoder.Frame prepare(RectF region, int edge) throws IOException;
    }
    interface Listener {
        void display(OcrDecoder.Frame frame, List<Line> lines);
        void failed(String message);
        void copyVerified();
    }

    private static final class Original implements Source {
        final Context context;
        final Models.MediaItem item;
        final OcrIndex.Entry saved;
        OcrAccess access;

        Original(Context context, Models.MediaItem item, OcrIndex.Entry saved) {
            this.context = context;
            this.item = item;
            this.saved = saved;
        }
        @Override public void verify() throws IOException {
            if (access == null) access = OcrAccess.check(context, item);
            else access.recheck(context);
            if (saved != null && (!saved.stamp().equals(access.stamp()) || !saved.key().equals(OcrIndex.key(item))
                    || !saved.equals(OcrIndex.existing(context).entry(item.id))))
                throw new IOException("识别结果已变化，请重新打开详情");
        }
        @Override public OcrDecoder.Frame prepare(RectF area, int edge) throws IOException {
            return OcrDecoder.decode(context, access, area, edge);
        }
    }

    // Only one native task at a time, even across rapid close / reopen. No permanent thread.
    private static final ThreadPoolExecutor WORK = new ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), job -> new Thread(() -> {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                job.run();
            }, "image-text"));
    private static final Handler UI = new Handler(Looper.getMainLooper());
    // The batch hands back the worker after each photo so a foreground request can go next.
    static void batch(Runnable task) { WORK.execute(task); }
    private final Source source;
    private final Reader reader;
    private Listener listener;
    private Runnable queued;
    private volatile long generation;

    OcrSession(Context context, Models.MediaItem item, Listener listener) {
        this(context, item, listener, null);
    }
    OcrSession(Context context, Models.MediaItem item, Listener listener, OcrIndex.Entry saved) {
        this(new Original(context.getApplicationContext(), item, saved),
                saved == null ? new OcrEngine(context.getApplicationContext()) : new Reader() {
                    private final Context app = context.getApplicationContext();
                    public List<Line> read(Bitmap bitmap, boolean japanese) { return OcrIndex.existing(app).lines(saved); }
                    public void close() {}
                }, listener);
    }
    OcrSession(Source source, Reader reader, Listener listener) {
        this.source = source;
        this.reader = reader;
        this.listener = listener;
    }

    void submit(RectF area, boolean japanese, boolean preview) {
        if (listener == null) return;
        long ticket = ++generation;
        RectF frozen = area == null ? null : new RectF(area);
        replace(() -> run(ticket, frozen, japanese, preview, false));
    }
    void verifyCopy() {
        if (listener == null) return;
        long ticket = ++generation;
        replace(() -> run(ticket, null, false, false, true));
    }
    private void replace(Runnable next) {
        if (queued != null) WORK.remove(queued);
        queued = next;
        WORK.execute(next);
    }
    private void run(long ticket, RectF area, boolean japanese, boolean preview, boolean copy) {
        OcrDecoder.Frame input = null;
        try {
            if (ticket != generation) return;
            source.verify();
            if (ticket != generation) return;
            if (copy) {
                UI.post(() -> {
                    if (generation == ticket && listener != null) listener.copyVerified();
                });
                return;
            }
            boolean displayOnly = preview || source instanceof Original file && file.saved != null;
            input = source.prepare(area, displayOnly ? 1280 : OcrDecoder.RECOGNITION_EDGE);
            if (ticket != generation) return;
            List<Line> lines = preview ? List.of() : reader.read(input.bitmap, japanese);
            if (ticket != generation) return;
            source.verify();
            OcrDecoder.Frame ready = input;
            UI.post(() -> {
                if (generation == ticket && listener != null) listener.display(ready, lines);
                else ready.recycle();
            });
            input = null; // UI owns it now.
        } catch (IOException safe) {
            fail(ticket, safe.getMessage());
        } catch (OutOfMemoryError tooLarge) {
            fail(ticket, "内存不足，请稍后重试或缩小范围");
        } catch (RuntimeException | LinkageError unavailable) {
            fail(ticket, "图片文字处理失败，请重新打开");
        } finally {
            if (input != null) input.recycle();
        }
    }
    private void fail(long ticket, String message) {
        UI.post(() -> {
            if (generation == ticket && listener != null) listener.failed(message);
        });
    }
    void close() {
        if (listener == null) {
            return;
        }
        listener = null;
        generation++;
        if (queued != null) {
            WORK.remove(queued);
        }
        queued = null;
        WORK.execute(() -> {
            try { reader.close(); }
            catch (RuntimeException | LinkageError ignored) { /* no retry after closing */ }
        });
    }

    static String original(List<Line> lines) {
        StringBuilder text = new StringBuilder();
        int block = -1;
        for (Line line : lines) {
            if (text.length() > 0) text.append(block == line.block() ? "\n" : "\n\n");
            text.append(line.text());
            block = line.block();
        }
        return text.toString();
    }
}
