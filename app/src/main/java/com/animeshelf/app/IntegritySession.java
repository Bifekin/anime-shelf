package com.animeshelf.app;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.OperationCanceledException;

import com.animeshelf.app.Integrity.*;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.security.AppLockManager;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** One foreground check per process. Only an unfinished flag survives process death. */
final class IntegritySession {
    private static volatile IntegritySession instance;
    // The active comparison manages its own navigation, so do not rebuild it on our own broadcast.
    static final long CHANGE_SOURCE=Long.MIN_VALUE;
    private final Application app;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Set<Runnable> listeners=new LinkedHashSet<>();
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,15,TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),task->new Thread(task,"metadata-check"));
    private final Runnable privacy=()->onMain(this::invalidate);
    private Progress latest=idle("");
    private IntegrityScan report;
    private Run running;
    private long generation, request;
    private long selectedEpoch=-1;
    private Read query;
    private Consumer<Object> recipient;
    private Decision grant;
    private Read resolving;
    private boolean watching, listeningForScreen;
    private final BroadcastReceiver screen=new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) pause();
        }
    };

    static synchronized IntegritySession get(Context context) {
        Context app=context.getApplicationContext();
        if (instance==null || instance.app!=app) instance=new IntegritySession(app);
        return instance;
    }

    static void background() {
        IntegritySession s=instance;
        if (s!=null) s.pause();
    }

    IntegritySession(Context app) {
        this.app=(Application)app.getApplicationContext();
        worker.allowCoreThreadTimeOut(true);
        worker.execute(()->{
            if (app.getSharedPreferences("integrity_check",0).getBoolean("unfinished",false)) {
                onMain(()->{
                    if (generation==0) {
                        latest=idle("上次检查未完成，请重新开始");
                        notifyViews();
                    }
                });
            }
        });
    }

    private static Progress idle(String message) {
        return new Progress(Scope.all(),true,false,Phase.IDLE,-1,0,0,0,0,0,0,0,0,0,0,0,message);
    }

    long reportGeneration() { return generation; }
    boolean resolving() { return resolving!=null; }

    Progress progress() { return latest; }
    void observe(Runnable listener,boolean add) {
        if (add) listeners.add(listener);
        else listeners.remove(listener);
    }

    private void notifyViews() {
        for (Runnable listener : new ArrayList<>(listeners)) listener.run();
    }

    private void onMain(Runnable action) {
        if (Looper.myLooper()==Looper.getMainLooper()) action.run();
        else main.post(action);
    }

    private void watch(boolean enable) {
        if (enable==watching) return;
        HiddenPrefs.observeVisibility(privacy,enable);
        AppLockManager.observeLock(privacy,enable);
        watching=enable;
    }

    private void screenEvents(boolean enable) {
        if (listeningForScreen==enable) return;
        if (enable) {
            var filter=new IntentFilter(Intent.ACTION_SCREEN_OFF);
            if (Build.VERSION.SDK_INT>=33) app.registerReceiver(screen,filter,Context.RECEIVER_NOT_EXPORTED);
            else app.registerReceiver(screen,filter);
        } else app.unregisterReceiver(screen);
        listeningForScreen=enable;
    }

    void start(Scope scope,boolean standard) { begin(scope,standard,null); }
    void recheck() {
        if (report!=null && latest.issues()>0) begin(report.scope,report.standard,report);
    }

    private void begin(Scope scope,boolean standard,IntegrityScan previous) {
        if (running!=null || resolving!=null || AppLockManager.needsUnlock(app)) return;
        detachQueries();
        long expected=previous!=null ? previous.epoch
                : selectedEpoch>=0 ? selectedEpoch : report==null ? -1 : report.epoch;
        if (report!=null && previous==null) worker.execute(report::close);
        report=null;
        watch(true);
        Run task=new Run(++generation,scope,standard,previous);
        task.scan.epoch=expected;
        running=task;
        screenEvents(true);
        latest=task.scan.progress(Phase.PREPARING,"正在确定检查范围");
        notifyViews();
        worker.execute(task);
    }

    private void status(Phase phase,String note) {
        Progress p=latest;
        latest=new Progress(p.scope(),p.standard(),p.recheck(),phase,p.total(),p.processed(),p.blocked(),
                p.review(),p.pending(),p.verified(),p.unchanged(),p.unknown(),p.normal(),p.issues(),
                p.files(),p.time(),note,p.extras());
        notifyViews();
    }

    void pause() {
        if (running==null || running.stopped || running.paused) return;
        running.paused=true;
        status(Phase.PAUSING,"等待当前读取结束");
    }

    void resume() {
        if (running==null || running.stopped || latest.phase()!=Phase.PAUSED) return;
        if (AppLockManager.needsUnlock(app)) { invalidate(); return; }
        screenEvents(true);
        running.paused=false;
        worker.execute(running);
        status(latest.total()<0 ? Phase.PREPARING : Phase.RUNNING,"继续核对剩余项目");
    }

    void stop() {
        if (running==null || running.stopped) return;
        boolean parked=latest.phase()==Phase.PAUSED;
        running.cancel();
        status(Phase.STOPPING,"已停止接收新结果，正在释放资源");
        if (parked) worker.execute(running);
    }

    void invalidate() {
        generation++;
        selectedEpoch=-1;
        screenEvents(false);
        detachQueries();
        if (running!=null) {
            boolean parked=latest.phase()==Phase.PAUSED;
            running.cancel();
            if (parked) worker.execute(running);
            running=null;
        }
        if (report!=null) worker.execute(report::close);
        report=null;
        watch(false);
        latest=idle("图库或访问范围已变化，请重新选择检查范围");
        notifyViews();
    }

    void visible() {
        if (AppLockManager.needsUnlock(app)) { invalidate(); return; }
        if (report!=null) worker.execute(report.findings::resetPages);
        long epoch=report!=null ? report.epoch : selectedEpoch;
        long serial=generation;
        if (epoch>=0) worker.execute(()->{
            if (epoch!=FileJobs.epoch(app))
                onMain(()->{if (serial==generation) invalidate();});
        });
    }

    void refresh() {
        detachQueries();
        visible();
        notifyViews();
    }

    private static class Read implements Control {
        private final CancellationSignal signal=new CancellationSignal();
        volatile boolean stopped;
        @Override public CancellationSignal signal() { return signal; }
        @Override public void check() {
            if (stopped) throw new OperationCanceledException();
        }
        void cancel() {
            if (stopped) return;
            stopped=true;
            // Some providers can block cancel() while a query is crossing Binder.
            TaskUi.worker.execute(signal::cancel);
        }
    }

    private final class Run extends Read implements Runnable {
        final long serial;
        final IntegrityScan scan;
        volatile boolean paused;
        Run(long serial,Scope scope,boolean standard,IntegrityScan previous) {
            this.serial=serial;
            scan=new IntegrityScan(app,this,scope,standard,previous,p->onMain(()->{
                if (this==running && !paused && !stopped) { latest=p; notifyViews(); }
            }));
        }

        @Override public void check() {
            super.check();
            if (paused) throw new OperationCanceledException();
        }

        @Override public void run() {
            Phase phase=Phase.DONE;
            String message="";
            var marker=app.getSharedPreferences("integrity_check",0);
            try (var ignored=PerformanceBudget.batch(app)) {
                // The interruption marker must be durable before the first batch starts.
                if (!marker.edit().putBoolean("unfinished",true).commit())
                    throw new IntegrityFindings.Limit();
                scan.run();
            } catch (IntegrityScan.Invalid invalid) {
                phase=Phase.IDLE;
            } catch (OperationCanceledException cancelled) {
                phase=paused && !stopped ? Phase.PAUSED : Phase.STOPPED;
                message=phase==Phase.PAUSED ? "已释放读取资源，继续时将复核未完成的批次"
                        : "仅保留已完成的检查，未检查部分没有结论";
            } catch (IntegrityLibrary.AlbumChanged changed) {
                phase=Phase.FAILED;
                message="相册定义已变化，请重新选择相册后检查";
            } catch (IntegrityFindings.Limit limit) {
                phase=Phase.FAILED;
                message="结果超过临时存储预算，请缩小检查范围";
            } catch (RuntimeException unavailable) {
                phase=Phase.FAILED;
                message="未能完成检查，请核对范围和读取权限后重试";
            } finally {
                if (phase!=Phase.PAUSED) marker.edit().remove("unfinished").apply();
            }
            Progress result=scan.progress(phase,message);
            onMain(()->finish(result));
        }

        private void finish(Progress result) {
            if (generation!=serial || this!=running) {
                worker.execute(scan::close);
                return;
            }
            screenEvents(false);
            if (result.phase()==Phase.PAUSED) {
                if (stopped) worker.execute(this);
                else { latest=result; notifyViews(); }
                return;
            }
            running=null;
            if (result.phase()==Phase.IDLE || AppLockManager.needsUnlock(app)) {
                worker.execute(scan::close);
                invalidate();
                return;
            }
            report=scan;
            selectedEpoch=scan.epoch;
            latest=result;
            notifyViews();
        }
    }

    void detachQueries() {
        if (query!=null) query.cancel();
        // Before committing, leaving the foreground revokes authorization. The writer
        // uses a separate, non-UI control to finish an already-started file commit.
        if (resolving!=null) resolving.cancel();
        grant=null;
        query=null;
        recipient=null;
        request++;
    }

    void choices(Kind kind,String filter,int page,Consumer<List<Choice>> callback) {
        read(null,(library,control)->library.choices(kind,filter,page),List.of(),callback);
    }

    void page(String code,String folder,int page,Consumer<Page> callback) {
        page(code,folder,page,0,callback);
    }

    void page(String code,String folder,int page,long anchor,Consumer<Page> callback) {
        IntegrityScan source=report;
        if (source==null) { callback.accept(Page.unavailable()); return; }
        read(source,(library,control)->source.page(library,control,code,folder,page,anchor),
                Page.unavailable(),callback);
    }

    void detail(Issue issue,Consumer<Issue> callback) {
        IntegrityScan source=report;
        if (source==null) { callback.accept(null); return; }
        read(source,(library,control)->source.detail(issue,library,control),null,ready->{
            grant=ready==null ? null : ready.decision();
            callback.accept(ready);
        });
    }

    void recheckOne(Issue item,Consumer<IntegrityScan.Checked> callback) {
        IntegrityScan source=report;
        if (source==null || resolving!=null) { callback.accept(null); return; }
        read(source,(library,control)->source.prepare(item,library,control),null,checked->{
            if (checked!=null && IntegrityScan.independent(checked.item())) {
                source.apply(checked);
                latest=source.progress(latest.phase(),latest.message());
                if (!checked.clean()) grant=checked.item().decision();
            }
            callback.accept(checked);
        });
    }

    void destination(Issue item,Consumer<android.content.Intent> callback) {
        IntegrityScan source=report;
        if (source==null) { callback.accept(null); return; }
        read(source,(library,control)->source.destination(item,library,control),null,callback);
    }

    void location(Issue item,Consumer<String> callback) {
        IntegrityScan source=report;
        if (source==null || item.id()==0 || IntegrityRelationReview.isRelation(item.id())
                || item.state()==State.BLOCKED) { callback.accept(null); return; }
        read(source,(library,control)->{
            Issue fresh=source.detail(item,library,control);
            if (fresh==null || fresh.state()==State.BLOCKED
                    || !item.folder().equals(fresh.folder()) || !item.title().equals(fresh.title())) return null;
            if (item.id()<0)
                return source.scope.orphans() && library.canInspectFolder(source.scope) ? source.scope.key() : null;
            Row row=library.rows(new long[]{item.id()}).get(item.id());
            if (IntegrityScan.quick(row).state()==State.BLOCKED
                    || !item.title().equals(row.name()) || !item.folder().equals(row.folder())) return null;
            return row.volume()+"|"+row.folder();
        },null,callback);
    }

    // The callback must retain only anonymous queue state and a weak reference to the
    // screen. Unlike a list read, a committed action survives detaching that screen.
    void resolveReview(Issue item,String mode,Consumer<IntegrityScan.Outcome> callback) {
        IntegrityScan source=report;
        if (source==null || resolving!=null || grant==null || item.decision()!=grant
                || AppLockManager.needsUnlock(app)) {
            callback.accept(IntegrityScan.Outcome.expired());
            return;
        }
        detachQueries();
        Read action=new Read();
        resolving=action;
        worker.execute(()->{
            IntegrityScan.Outcome result;
            try {
                action.check();
                result=source.resolve(item,mode,new IntegrityLibrary(app,action),action);
            } catch (OperationCanceledException cancelled) {
                result=IntegrityScan.Outcome.expired();
            } catch (RuntimeException unavailable) {
                result=IntegrityScan.Outcome.failed();
            }
            final var outcome=result;
            onMain(()->{
                if (resolving==action) resolving=null;
                // A gallery refresh belongs to the commit, never to the visibility of
                // the old dialog. A different report/library cannot inherit its result.
                if (outcome.changed()) StackRepository.changed(app,CHANGE_SOURCE);
                if (report!=source) {
                    callback.accept(IntegrityScan.Outcome.expired());
                    return;
                }
                if (source.epoch!=FileJobs.epoch(app) || AppLockManager.needsUnlock(app)) {
                    invalidate();
                    callback.accept(IntegrityScan.Outcome.expired());
                    return;
                }
                if (outcome.changed()) latest=source.progress(latest.phase(),latest.message());
                callback.accept(outcome);
            });
        });
    }

    private interface Fetch<T> { T load(IntegrityLibrary library,Control control); }

    // Only the activity's current request retains its callback. The worker never owns a window.
    @SuppressWarnings("unchecked")
    private <T> void read(IntegrityScan source,Fetch<T> operation,T fallback,Consumer<T> callback) {
        detachQueries();
        long serial=request;
        Read read=new Read();
        query=read;
        recipient=value->callback.accept((T)value);
        worker.execute(()->{
            if (read.stopped) return;
            T value=fallback;
            boolean invalid=false, failed=false;
            long epoch=-1;
            try {
                IntegrityLibrary library=new IntegrityLibrary(app,read);
                epoch=library.epoch();
                if (source!=null && source.epoch!=epoch) invalid=true;
                else value=operation.load(library,read);
                invalid|=library.epoch()!=epoch;
            } catch (OperationCanceledException cancelled) {
                if (read.stopped) return;
                failed=true;
            } catch (RuntimeException unavailable) {
                failed=true;
                // Never place paths, raw data or provider errors on a result row.
            }
            final T ready=value;
            final boolean changed=invalid, unavailable=failed;
            final long checkedEpoch=epoch;
            onMain(()->{
                if (serial!=request || query!=read || read.stopped) return;
                Consumer<Object> deliver=recipient;
                recipient=null;
                query=null;
                if (changed || checkedEpoch>=0 && FileJobs.epoch(app)!=checkedEpoch
                        || AppLockManager.needsUnlock(app)) { invalidate(); return; }
                if (unavailable) Ui.toast(app,"暂时无法读取清单，请检查范围和访问权限");
                else selectedEpoch=checkedEpoch;
                deliver.accept(ready);
            });
        });
    }
}
