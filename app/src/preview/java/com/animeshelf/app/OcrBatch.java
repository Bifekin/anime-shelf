package com.animeshelf.app;

import android.app.KeyguardManager;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteFullException;
import android.os.*;
import com.animeshelf.app.security.AppLockManager;
import java.io.IOException;
import java.util.*;
import static com.animeshelf.app.OcrBatchStore.*;

/** Process-wide, foreground only. A single worker turn consumes at most one image. */
final class OcrBatch {
    static final long MIB = 1L << 20;
    static final Handler UI = new Handler(Looper.getMainLooper());
    private static volatile boolean foreground;
    static volatile OcrBatch active;
    static volatile String notice = "";
    static volatile long revision;
    private final Context app;
    private final String token = UUID.randomUUID().toString();
    private final OcrEngine engine;
    private final ArrayDeque<Pending> window = new ArrayDeque<>();
    private final ArrayList<Write> pending = new ArrayList<>(4);
    private final Runnable locked = this::invalidate;
    private final CancellationSignal preparation = new CancellationSignal();
    private volatile boolean stopping, invalidated;
    private OcrIndex index;
    private String generation;
    private long epoch, since, estimated;
    private long recentStart;
    private int recentAttempts;
    volatile double recentRate;
    private PerformanceBudget.Batch budget;
    private MappingReadAccess grants;
    volatile Job job;
    volatile String progress = "正在核对范围…";

    private OcrBatch(Context c) {
        app = c.getApplicationContext();
        engine = new OcrEngine(app);
    }

    static void install(SQLiteDatabase db) { OcrBatchStore.install(db); }

    static void foreground(boolean enabled) {
        foreground = enabled;
        var task = active;
        if (!enabled && task != null) task.invalidate();
    }

    static int limit(Context c) { return c.getSharedPreferences("ocr_budget", 0).getInt("mib", 256); }

    static boolean start(Context context, OcrBatchPlan plan, OcrBatchPlan.Mode mode,
                         boolean japanese, boolean trial, Job resume) {
        return start(context, plan, mode, japanese, trial, resume, null);
    }

    static synchronized boolean start(Context context, OcrBatchPlan plan, OcrBatchPlan.Mode mode,
                                      boolean japanese, boolean trial, Job resume, OcrFailurePage.Retry retry) {
        if (active != null || !foreground) return false;
        OcrBatch next = new OcrBatch(context);
        if (!ModelGate.acquire(next.token)) return false;
        active = next;
        notice = "";
        AppLockManager.observeLock(next.locked, true);
        TaskUi.worker.execute(() -> next.startWorker(plan, mode, japanese, trial, resume, retry));
        return true;
    }

    private void startWorker(OcrBatchPlan plan, OcrBatchPlan.Mode mode, boolean ja, boolean trial, Job resume,
                             OcrFailurePage.Retry retry) {
        try {
            if (!available()) throw new Pause("已停止准备");
            if (app.getNoBackupFilesDir().getUsableSpace() <= 512*MIB)
                throw new Pause("设备存储不足，请预留至少 512 MiB 后再继续");
            budget = PerformanceBudget.batch(app);
            grants = new MappingReadAccess(app);
            AppDatabase library = AppDatabase.get(app);
            epoch = library.fileEpoch();
            OcrLookup.drain(app,preparation);
            if (!available() || stopping) throw new Pause("准备已停止，请重新核对范围");
            index = OcrIndex.get(app);
            generation = index.generation();
            SQLiteDatabase db = index.db();
            if (resume != null) {
                if (!space(0)) throw new Pause("存储空间或缓存额度不足，已暂停");
                OcrBatchStore.resume(db, resume, token);
            } else {
                plan.check(library,index);
                int needed = plan.count(mode);
                if (needed < 1) throw new Pause("没有需要处理的图片");
                if (!space(needed * 96L)) throw new Pause("空间不足以保存任务清单，请缩小范围或提高额度");
                Set<Long> sample = trial && mode == OcrBatchPlan.Mode.FILL ? OcrBatchPlan.trial(plan.rows) : Set.of();
                int reused = mode == OcrBatchPlan.Mode.FILL ? plan.text + plan.empty : 0;
                if (retry != null) {
                    if (mode != OcrBatchPlan.Mode.RETRY || !matchesRetry(app, plan, retry))
                        throw new Pause("失败项已变化，请重新核对");
                    check();
                }
                long id = begin(db, token, plan.scope.type(), ja, needed + reused, reused, sample.size());
                List<OcrBatchPlan.Row> page = new ArrayList<>(OcrBatchPlan.PAGE);
                try {
                    int added = 0;
                    for (var row : plan.rows) if (row.include(mode)) {
                        page.add(row);
                        if (page.size() == OcrBatchPlan.PAGE) {
                            check();
                            if (!space(page.size()*96L)) throw new Pause("任务清单超过额度，请缩小范围或提高额度");
                            addPage(db, id, page, sample);
                            added += page.size();
                            page.clear();
                            progress = "正在固定图片范围   " + added + " / " + needed;
                        }
                    }
                    if (!page.isEmpty()) addPage(db, id, page, sample);
                    check();
                    if (!space(0)) throw new Pause("任务清单超过额度，请缩小范围或提高额度");
                    plan.check(library,index);
                    ready(db,id,token);
                } finally {
                    discardDrafts(db);
                }
            }
            job = current();
            since = SystemClock.elapsedRealtime();
            recentStart = since;
            recentAttempts = job.attempted();
            schedule(0);
        } catch (RuntimeException | OutOfMemoryError e) {
            finish(e instanceof OperationCanceledException ? "准备已停止，请重新核对范围" : message(e));
        }
    }

    static boolean matchesRetry(Context app, OcrBatchPlan plan, OcrFailurePage.Retry retry) {
        if (plan.rows.size() != 1) return false;
        var only = plan.rows.get(0);
        return only.failed() && only.id() == retry.id() && only.key().equals(retry.key()) && retry.current(app);
    }

    void pause() {
        stopping = true;
        progress = job == null ? "正在停止准备…" : "正在结束当前图片…";
        if (job == null) preparation.cancel();
    }

    private void invalidate() {
        invalidated = true;
        pause();
    }

    private boolean available() {
        var power = app.getSystemService(PowerManager.class);
        var lock = app.getSystemService(KeyguardManager.class);
        return foreground && !invalidated && active == this && power != null && power.isInteractive()
                && (lock == null || !lock.isKeyguardLocked()) && !AppLockManager.needsUnlock(app);
    }

    private void check() {
        if (!available() || job == null && stopping)
            throw new Pause(job == null ? "准备已停止，请重新核对范围" : "已暂停，继续时会核对未完成的图片");
        if (epoch != AppDatabase.get(app).fileEpoch() || !generation.equals(index.generation()))
            throw new Pause("图库或缓存已更新，请重新核对");
        if (!grants.current()) throw new Pause("读取权限已变化，请检查后继续");
    }

    private Job current() {
        Job row = latest(index.db());
        if (row == null || !token.equals(row.token())) throw new Pause("当前任务已失效");
        return row;
    }

    private void schedule(int millis) {
        if (millis > 0) UI.postDelayed(() -> OcrSession.batch(this::step), millis);
        else OcrSession.batch(this::step);
    }

    private boolean space(long delta) {
        long peak = delta*2 + 65536; // Main pages + WAL, including task progress.
        return index.bytes() + peak <= limit(app) * MIB
                && app.getNoBackupFilesDir().getUsableSpace() > Math.max(512*MIB, 2*peak);
    }

    private void step() {
        try {
            check();
            boolean busy = FileJobs.get(app).isWorking() || ScanService.libraryRunning() || MetadataWriteService.busy();
            if (stopping) {
                // A manual pause may finish the currently authorized image. Losing visibility
                // revokes the whole uncommitted buffer instead, even on a rapid return.
                if (!busy && !pending.isEmpty() && flush()) return;
                finish("已暂停，继续时会核对未完成的图片");
                return;
            }
            if (busy || PerformanceBudget.browsing()) {
                if (!pending.isEmpty() && !busy) {
                    if (flush()) return;
                }
                progress = busy ? "等待文件或图库任务结束…" : "浏览优先 · 空闲后继续";
                schedule(220);
                return;
            }
            if (PerformanceBudget.refresh(app)) {
                PowerManager power = app.getSystemService(PowerManager.class);
                if (power.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE)
                    throw new Pause("设备温度过高，已暂停");
            }
            if (window.isEmpty()) window.addAll(page(index.db(),job));
            if (stopping) { schedule(0); return; }
            Pending item = window.pollFirst();
            if (item == null) throw new Pause("任务清单不完整，请结束后重新核对");
            progress = "正在识别第 " + (job.done()+pending.size()+1) + " 张";
            Write write = infer(item);
            pending.add(write);
            if (write.prepared()!=null) estimated += write.prepared().bytes();
            if (pending.size() >= 4 || estimated >= 512*1024 || window.isEmpty()
                    || SystemClock.elapsedRealtime()-since >= 1000) {
                if (flush()) return;
            }
            schedule(PerformanceBudget.yieldMillis(false));
        } catch (RuntimeException | OutOfMemoryError | LinkageError e) {
            finish(message(e));
        }
    }

    private Write infer(Pending item) {
        if (item.key().isEmpty()) return Write.error(item,Result.SKIPPED,"授权已撤销");
        var source = AppDatabase.get(app).getMedia(item.id());
        if (!OcrAccess.eligible(source) || !item.key().equals(OcrIndex.key(source))) {
            if (source != null && source.offline) requireResolved(app, item);
            return Write.error(item, Result.SKIPPED, "图片已变化");
        }
        OcrAccess access;
        try {
            access = OcrAccess.check(app, source);
        } catch (IOException denied) {
            requireReadable(app, grants, item, source.uri);
            return Write.error(item, Result.FAILED, "无法读取原图");
        }
        check();
        if (stopping) throw new Pause("已暂停，未提交项将在继续时重新处理");
        try {
            var frame = OcrDecoder.decode(app, access, null, OcrDecoder.RECOGNITION_EDGE);
            try {
                check();
                if (stopping) throw new Pause("已暂停，未提交项将在继续时重新处理");
                var lines = engine.read(frame.bitmap, job.japanese());
                check();
                if (lines.isEmpty()) {
                    var old = index.entry(item.id());
                    if (old != null && !old.empty() && old.key().equals(item.key())
                            && old.stamp().equals(access.stamp()))
                        return new Write(item, Result.KEPT, null, access, null, false);
                }
                var prepared = OcrIndex.prepare(lines, frame.bitmap.getWidth(), frame.bitmap.getHeight());
                return new Write(item, lines.isEmpty()?Result.EMPTY:Result.TEXT, null, access, prepared, frame.low);
            } finally { frame.recycle(); }
        } catch (IOException failure) {
            // OcrDecoder and OcrEngine return sanitized messages only.
            return Write.error(item, Result.FAILED, failure.getMessage());
        } catch (IllegalArgumentException tooLong) {
            return Write.error(item, Result.FAILED, "文字过长，请手动处理");
        }
    }

    // A stopped file service can still have a recoverable journal entry. Only
    // probe the journal on failures, never once more for every successful image.
    private static void requireResolved(Context app, Pending item) {
        if (!item.key().isEmpty() && OcrBatchFiles.deferred(AppDatabase.get(app), item.id()))
            throw new Pause("图片离线或文件操作未完成，恢复后可继续");
    }

    private static void requireReadable(Context app, MappingReadAccess grants, Pending item, String uri) {
        requireResolved(app, item);
        if (!grants.current() || !grants.readable(Map.of(item.id(), uri)).contains(item.id()))
            throw new Pause("图片权限已变化，请核对范围后继续");
    }

    static Write revalidate(Context app, MappingReadAccess grants, Write write) {
        if (write.access() == null) {
            // A move may have started after the read or while decoding failed.
            requireResolved(app, write.item());
        } else {
            try {
                write.access().recheck(app);
            } catch (IOException changed) {
                requireReadable(app, grants, write.item(), write.access().source.uri);
                return Write.error(write.item(), Result.SKIPPED, "提交前图片已变化");
            }
        }
        return write;
    }

    private boolean flush() {
        check();
        if (!space(estimated)) throw new Pause("存储空间或缓存额度不足，已暂停");
        for (int i=0; i<pending.size(); i++)
            pending.set(i, revalidate(app, grants, pending.get(i)));
        check();
        int sample = job.trial();
        boolean changed = false, replaced = false;
        SQLiteDatabase db = index.db();
        long committing = SystemClock.elapsedRealtime();
        db.beginTransactionNonExclusive();
        try {
            for (Write w : pending) {
                if (w.prepared()==null) continue;
                replaced |= index.putPrepared(w.access().source, w.access().stamp(), job.japanese(), w.low(), w.prepared());
                changed = true;
            }
            OcrBatchStore.record(db,job,pending,committing-since);
            if (!available() || epoch!=AppDatabase.get(app).fileEpoch())
                throw new Pause("已暂停，未提交项将在继续时重新处理");
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        pending.clear();
        estimated = 0;
        since = committing;
        job = current();
        int attempted = job.attempted() - recentAttempts;
        if (attempted >= 100 || attempted > 0 && since-recentStart >= 15*60*1000L) {
            recentRate = attempted*1000d / Math.max(1,since-recentStart);
            recentAttempts = job.attempted();
            recentStart = since;
        }
        if (changed) OcrLookup.changed(app,replaced);
        if (job.state()==DONE) {
            finish(job.failed()+job.skipped()==0 ? "识别结束" : "处理结束，部分图片失败或跳过");
            return true;
        }
        if (sample > 0 && job.trial()==0) {
            finish("试识别结束，结果已保存。可继续处理剩余图片");
            return true;
        }
        return false;
    }

    static final class Pause extends RuntimeException {
        Pause(String message) { super(message); }
    }
    private String message(Throwable e) {
        if (e instanceof Pause) return e.getMessage();
        if (e instanceof SQLiteFullException) return "空间不足，请释放空间后继续";
        if (e instanceof OutOfMemoryError) return "可用内存不足，已停止识别";
        if (e instanceof OcrIndex.Stale) return "图库或缓存已更新，请重新核对";
        return "任务未完成，请检查图片范围和可用空间";
    }
    private void finish(String reason) {
        AppLockManager.observeLock(locked,false);
        try { engine.close(); } catch (RuntimeException | LinkageError ignored) {}
        if (budget!=null) budget.close();
        synchronized (OcrBatch.class) {
            if (active==this) {
                notice = reason;
                ModelGate.release(token);
                active = null;
                revision++;
            }
        }
    }
}
