package com.animeshelf.app;

import android.content.Context;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.OperationCanceledException;

import com.animeshelf.app.TagQualityScan.*;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.security.AppLockManager;

import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Retained across rotation only. Reads and write approvals never outlive the visible screen. */
final class TagQualitySession {
    static final long SOURCE=0x7155414cL;
    final Scope scope;
    final long epoch;
    int count=-1, page, memberPage, first, offset;
    String group="", notice="", progress="";
    TagQualityReport report;
    List<Finding> items=List.of();
    Type filter;
    Finding focus;
    final Set<Long> selected=new LinkedHashSet<>();
    boolean scanning,saving,checking;
    private volatile boolean paused;
    private volatile boolean closed;
    private final Context app;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=TaskUi.serial("TagQuality");
    private final Object gate=new Object();
    private CancellationSignal task,query,approval;
    private Runnable observer;
    private Consumer<Object> deliver;
    private final long privacy;
    private CancellationSignal committing;

    TagQualitySession(Context context, Scope scope,long epoch) {
        this.app=context.getApplicationContext();
        this.scope=scope;
        this.epoch=epoch;
        privacy=HiddenPrefs.visibilityRevision();
    }

    boolean valid() {
        return !closed && !AppLockManager.needsUnlock(app) && epoch==FileJobs.epoch(app)
                && privacy==HiddenPrefs.visibilityRevision();
    }

    private void draw() { if (observer!=null && !closed) observer.run(); }

    void attach(Runnable listener) {
        observer=listener;
        if (!valid()) { invalidate(); return; }
        if (scanning || saving) { draw(); return; }
        checkVisible();
    }

    private void checkVisible() {
        var prior=report;
        checking=true;
        draw();
        read(signal->{
            if (prior!=null && !prior.scan.current(signal)) throw TagQualityScan.stale();
            String name="";
            if (scope.groupId()>0) {
                var group=new TagGroups(AppDatabase.get(app)).get(scope.groupId());
                if (group==null) throw TagQualityScan.stale();
                name=group.name;
            }
            return new Range(name,TagQualityScan.count(app,scope,signal));
        },range->{
            group=range.group;
            count=range.count;
            checking=false;
            draw();
        });
    }

    private record Range(String group,int count) {}

    void detach() {
        observer=null;
        cancelRead();
        checking=false;
        if (scanning) pause(true);
        if (committing!=null) committing.cancel();
        if (saving && task!=null) cancel(task);
    }

    void close() {
        detach();
        closed=true;
        if (task!=null) cancel(task);
        pause(false);
        worker.shutdown();
    }

    private static void cancel(CancellationSignal signal) {
        if (signal!=null) TaskUi.worker.execute(signal::cancel);
    }

    void cancelRead() {
        var old=query;
        query=null;
        deliver=null;
        cancel(old);
        revoke();
    }

    void revoke() {
        if (approval!=null) approval.cancel();
        approval=null;
    }

    void invalidate() {
        cancelRead();
        if (committing!=null) committing.cancel();
        if (task!=null) cancel(task);
        pause(false);
        if (!saving) task=null;
        scanning=checking=false;
        clearReport();
        count=-1;
        group="";
        notice="图库或权限已变化，请返回标签管理重新选择。";
        draw();
    }

    private void clearReport() {
        report=null;
        items=List.of();
        page=memberPage=first=offset=0;
        filter=null;
        focus=null;
        selected.clear();
    }

    interface Read<T> { T run(CancellationSignal signal); }

    @SuppressWarnings("unchecked")
    <T> void read(Read<T> operation,Consumer<T> onResult) {
        if (closed || saving || scanning) return;
        cancelRead();
        var signal=new CancellationSignal();
        query=signal;
        deliver=item->onResult.accept((T)item);
        worker.execute(()->{
            try {
                if (!valid()) throw TagQualityScan.stale();
                T result=operation.run(signal);
                signal.throwIfCanceled();
                main.post(()->{
                    if (signal!=query || observer==null) return;
                    if (!valid()) { invalidate(); return; }
                    var receiver=deliver;
                    deliver=null;
                    query=null;
                    if (result instanceof TagQualityEdit.Preview) approval=signal;
                    receiver.accept(result);
                });
            } catch (RuntimeException ex) {
                main.post(()->{
                    if (signal!=query || observer==null) return;
                    cancelRead();
                    if (checking || !valid() || "内容已变化，请重新检查".equals(ex.getMessage())) {
                        clearReport();
                        count=checking?-1:count;
                    }
                    checking=false;
                    notice=error(ex);
                    draw();
                });
            }
        });
    }

    private static String error(RuntimeException ex) {
        String message=ex.getMessage();
        if ((ex.getClass()==IllegalArgumentException.class || ex.getClass()==IllegalStateException.class)
                && message!=null && message.matches("[\\p{IsHan}，。、“” ·0-9]+")) return message;
        return "暂时无法核实，请检查范围和权限后重试。";
    }

    void scan() {
        if (scanning || saving || checking || count<0 || !valid()) return;
        cancelRead();
        clearReport();
        scanning=true;
        paused=false;
        progress="正在准备检查";
        notice="";
        task=new CancellationSignal();
        var signal=task;
        draw();
        worker.execute(()->{
            try (var ignored=PerformanceBudget.batch(app)) {
                var scan=new TagQualityScan(app);
                scan.run(scope,signal,label->main.post(()->{
                    if (task==signal && scanning) { progress=label; draw(); }
                }),()->checkpoint(signal));
                var ready=new TagQualityReport(scan,null,signal);
                checkpoint(signal);
                if (!scan.current(signal)) throw TagQualityScan.stale();
                finish(signal,ready,"",false);
            } catch (OperationCanceledException stopped) {
                finish(signal,null,"检查已取消，未保留部分结果。",false);
            } catch (RuntimeException unavailable) {
                finish(signal,null,error(unavailable),false);
            }
        });
    }

    private void checkpoint(CancellationSignal signal) {
        synchronized (gate) {
            while (paused && !closed && !signal.isCanceled()) {
                try { gate.wait(250); }
                catch (InterruptedException stop) {
                    Thread.currentThread().interrupt();
                    throw new OperationCanceledException();
                }
            }
        }
        signal.throwIfCanceled();
        if (closed) throw new OperationCanceledException();
    }

    boolean paused() { return paused; }

    void pause(boolean state) {
        synchronized (gate) {
            paused=state;
            gate.notifyAll();
        }
        if (scanning) draw();
    }

    void stop() {
        if (!scanning) return;
        cancel(task);
        task=null;
        scanning=false;
        pause(false);
        notice="检查已取消，未保留部分结果。";
        draw();
    }

    void preview(TagQualityEdit.Request request, Consumer<TagQualityEdit.Preview> done) {
        var before=report;
        if (before==null) return;
        read(signal->{
            if (!before.scan.current(signal)) throw TagQualityScan.stale();
            for (long id:request.ids()) if (!before.scan.inScope(id)) throw TagQualityScan.stale();
            var result=new TagQualityEdit(app).preview(request,signal);
            if (!before.scan.current(signal)) throw TagQualityScan.stale();
            return result;
        },done);
    }

    void commit(TagQualityEdit.Preview change) {
        if (approval==null || saving || report==null || !valid()) return;
        var source=approval;
        approval=null;
        var before=report;
        saving=true;
        task=new CancellationSignal();
        var signal=task;
        committing=source;
        draw();
        worker.execute(()->{
            boolean committed=false;
            try {
                int changed=new TagQualityEdit(app).commit(change,signal);
                committed=changed>0;
                if (committed) StackRepository.changed(app,SOURCE);
                var next=committed ? new TagQualityReport(before.scan.refresh(change.request().ids(),signal),before,signal)
                        : before;
                finish(signal,next,committed?"已更新 "+changed+" 个标签，已复查相关项目。":"没有需要更改的项目。",true);
            } catch (RuntimeException problem) {
                finish(signal,null,committed?"已保存，需重新检查。":problem instanceof OperationCanceledException
                        ?"确认已失效，未提交。":error(problem),true);
            }
        });
    }

    private void finish(CancellationSignal signal,TagQualityReport next,String message,boolean write) {
        Type requested=filter;
        var active=next!=null && requested!=null && next.items(requested).isEmpty() ? null : requested;
        var shown=next==null ? List.<Finding>of() : next.remaining(active,new CancellationSignal());
        int ungrouped=write && next!=null && scope.ids().isEmpty() && scope.groupId()==TagGroups.UNGROUPED
                ? TagQualityScan.count(app,scope,signal) : -1;
        main.post(()->{
            if (closed || task!=signal) return;
            committing=null;
            task=null;
            saving=scanning=false;
            if (!valid()) { invalidate(); return; }
            if (next==null) clearReport();
            notice=message;
            if (next!=null) {
                report=next;
                if (ungrouped>=0) count=ungrouped;
                focus=null;
                selected.clear();
                filter=active;
                items=shown;
                page=Math.max(0,Math.min(page,(items.size()-1)/100));
            }
            draw();
        });
    }
}
