package com.animeshelf.app.imagesearch;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.IBinder;
import android.os.SystemClock;
import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.PerformanceBudget;
import com.animeshelf.app.AssistScanService;
import com.animeshelf.app.AutoTagStore;
import com.animeshelf.app.ImageSearchIndex;
import com.animeshelf.app.ImageScope;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.ModelTasks;
import com.animeshelf.app.ModelTasksActivity;
import com.animeshelf.app.Models;
import com.animeshelf.app.R;
import com.animeshelf.app.ScanWakeLock;
import com.animeshelf.app.SidecarManager;
import com.animeshelf.app.TaskFeedback;
import com.animeshelf.app.TaskUi;
import com.animeshelf.app.Ui;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** Uses the existing model task history and yields at image boundaries to file operations. */
public final class ImageSearchService extends Service {
    private static final String CHANNEL="image_search_index";
    private static final int NOTICE=190;
    private static final int PREP_THREADS=2;
    private static final int PREP_QUEUE_CAPACITY=4;
    private static final int SAVE_BATCH_SIZE=16;
    private static final int COVERAGE_CALIBRATE_BATCHES=20;
    private static final int THERMAL_CHECK_BATCHES=10;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    public static volatile String liveToken;
    public static volatile boolean pausing;
    private static volatile Progress liveProgress;

    public record Progress(String token,String scope,ImageSearchIndex.Coverage coverage,int added,int failed) {
        public String summary(Context context) {
            return context.getString(R.string.image_search_index_progress,coverage.ready(),coverage.total(),added);
        }
    }

    public static Progress progress() {
        Progress snapshot=liveProgress;
        return snapshot!=null&&snapshot.token().equals(liveToken)?snapshot:null;
    }

    public static boolean running() { return liveToken!=null; }
    public static boolean modelBusy() { return running() || AssistScanService.running || com.animeshelf.app.TagInference.benchmarkRunning(); }

    public static boolean launch(Activity context, LibraryQuery scope, ImageSearchModel.Kind setup, Uri imported) {
        return resume(context,scope.json(),setup,imported);
    }

    /** Keep the task's exact serialized selection through the model document picker. */
    public static boolean resume(Activity context,String request,ImageSearchModel.Kind setup,Uri imported) {
        if (request==null||request.isEmpty()) {
            Ui.toast(context,"原任务范围不可用，请重新选择");
            return false;
        }
        if (modelBusy()) {
            Ui.toast(context,"已有模型任务正在处理，请先暂停或等待完成");
            return false;
        }
        Intent intent=new Intent(context,ImageSearchService.class).putExtra("scope",request);
        if (setup!=null) intent.putExtra("setup",setup.name());
        if (imported!=null) intent.setData(imported).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            context.startForegroundService(intent);
            return true;
        } catch (RuntimeException error) {
            Ui.toast(context,"暂时无法启动图像搜索索引");
            return false;
        }
    }

    public static void requestPause(Context context) {
        String token=liveToken;
        if (token==null) return;
        pausing=true;
        TaskUi.worker.execute(()->{
            new ModelTasks(AppDatabase.get(context)).pause(token);
            ModelTasks.changed(context,ModelTasks.IMAGE_SEARCH);
        });
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent,int flags,int id) {
        if (running()) return START_NOT_STICKY;
        String spec=intent==null?null:intent.getStringExtra("scope");
        if (spec==null || modelBusy()) {
            stopSelf(id);
            return START_NOT_STICKY;
        }
        String token=UUID.randomUUID().toString();
        pausing=false;
        liveToken=token;
        NotificationManager notifications=getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL,"图像搜索索引",NotificationManager.IMPORTANCE_LOW));
        startForeground(NOTICE,notification("正在准备",true),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        String requested=intent.getStringExtra("setup");
        ImageSearchModel.Kind setup=requested==null?null:ImageSearchModel.Kind.valueOf(requested);
        TaskFeedback.started(this,token,setup==null?"正在建立搜图索引":"正在准备 "+setup.label+" 模型");
        worker.execute(()->scan(id,token,spec,setup,intent.getData()));
        return START_NOT_STICKY;
    }

    private Notification notification(String detail,boolean ongoing) {
        Intent intent=new Intent(this,ModelTasksActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent open=PendingIntent.getActivity(this,NOTICE,intent,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_gallery)
                .setContentTitle("图像搜索索引").setContentText(detail).setContentIntent(open)
                .setStyle(new Notification.BigTextStyle().bigText(detail))
                .setOnlyAlertOnce(true).setOngoing(ongoing).setAutoCancel(!ongoing).build();
    }

    /** Page queries are ordered, but producers need not finish in that order. */
    static long completedPage(long after,long last,int size,int consumed,List<Future<?>> workers,
                              BooleanSupplier stop)throws IOException,InterruptedException{
        if(stop.getAsBoolean())throw new InterruptedException();
        for(Future<?> worker:workers){
            try{worker.get();}
            catch(java.util.concurrent.ExecutionException|java.util.concurrent.CancellationException error){
                if(stop.getAsBoolean())throw new InterruptedException();
                throw new IOException("图像预处理异常，已保留完成的索引，请重试",error);
            }
        }
        if(stop.getAsBoolean())throw new InterruptedException();
        if(consumed!=size||size<=0||last<=after)
            throw new IOException("图像索引未能推进，已保留完成的索引，请重试");
        return last;
    }

    private void scan(int id,String token,String scope,ImageSearchModel.Kind setup,Uri imported) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        ImageSearchEngine engine=new ImageSearchEngine(this);
        ModelTasks tasks=new ModelTasks(engine.index.library);
        String state="PAUSED", message="已暂停，可继续扫描";
        String modelFeedback=null;
        int done=0, failed=0, total=0;
        java.util.concurrent.atomic.AtomicLong lastCheck=new java.util.concurrent.atomic.AtomicLong(-400L);
        AtomicBoolean interrupted=new AtomicBoolean();
        long visibility=HiddenPrefs.visibilityRevision();
        BooleanSupplier stop=()->{
            if (pausing || Thread.currentThread().isInterrupted() || visibility!=HiddenPrefs.visibilityRevision()) return true;
            long now=SystemClock.elapsedRealtime();
            long checked=lastCheck.get();
            if (now-checked>=400 && lastCheck.compareAndSet(checked,now)) {
                AutoTagStore.Scan attempt=tasks.attempt(ModelTasks.IMAGE_SEARCH,token);
                if (attempt==null || !"RUNNING".equals(attempt.state) || !scope.equals(attempt.scope)) interrupted.set(true);
            }
            return interrupted.get();
        };
        ExecutorService prepPool=Executors.newFixedThreadPool(PREP_THREADS,r->{
            Thread t=new Thread(()->{
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                r.run();
            },"ImageSearch-Prep");
            t.setDaemon(true);
            return t;
        });
        ScanWakeLock wakeLock=ScanWakeLock.acquire(this,"ImageSearchIndex");
        try (var budget=PerformanceBudget.batch(this)) {
            tasks.start(ModelTasks.IMAGE_SEARCH,token,scope);
            // Never replace an unknown, damaged or deleted task scope with the full library.
            LibraryQuery query=ImageScope.task(engine.index.library,scope);
            ImageSearchIndex.Coverage coverage=engine.index.coverage(query);
            total=coverage.total();
            int readyCount=coverage.ready();
            int batchesCommitted=0, batchesSinceCalibrate=0, lastThermalBatch=0;
            if (setup==null) tasks.progress(token,done,failed,total);
            liveProgress=new Progress(token,scope,coverage,done,failed);
            ModelTasks.changed(this,ModelTasks.IMAGE_SEARCH);
            TaskFeedback.post(this,null,NOTICE,notification(liveProgress.summary(this),true));
            if (setup!=null) {
                if (!ImageSearchModel.install(this,setup,imported,stop,percent->{
                    if (percent%5==0) {
                        tasks.preparing(token,percent);
                        ModelTasks.changed(this,ModelTasks.IMAGE_SEARCH);
                        TaskFeedback.post(this,null,NOTICE,notification(liveProgress.summary(this)+" · 正在准备 "+setup.label+" "+percent+"%",true));
                    }
                })) {
                    if (!stop.getAsBoolean()) throw new IOException("无法保存 "+setup.label+" 模型");
                    return;
                }
                tasks.progress(token,done,failed,total);
                ModelTasks.changed(this,ModelTasks.IMAGE_SEARCH);
            }
            ImageSearchModel.Kind missing=ImageSearchModel.missing(this);
            if (missing!=null) {
                message=(setup==null?"":setup.label+" 模型已就绪 · ")+"请继续准备 "+missing.label+" 模型";
                modelFeedback=setup==null?"搜图模型尚未就绪":setup.label+" 模型已就绪";
                return;
            }
            long ceiling=engine.index.ceiling(), after=0, reported=0;
            List<ImageSearchEngine.PendingSave> pendingSaves=new ArrayList<>(SAVE_BATCH_SIZE);
            try (ImageSearchModel model=new ImageSearchModel(this,true)) {
                while (!stop.getAsBoolean()) {
                    if (!ModelTasks.waitForIdle(this,stop)) break;
                    List<Models.MediaItem> items=engine.index.pending(query,after,ceiling);
                    // An app folder rename may have rewritten this task during the page query.
                    // Recheck before decoding anything found under a now-obsolete exclusion.
                    lastCheck.set(-400L);
                    if (stop.getAsBoolean()) break;
                    if (items.isEmpty()) break;
                    int pageSize=items.size();
                    // Pay for one bounded digest pass only for a substantial batch.
                    // This index instance, including its hints, dies with the task.
                    if(after==0 && pageSize>=16){
                        engine.index.prepareDigestHints(stop);
                        lastCheck.set(-400L);
                        if(stop.getAsBoolean())break;
                    }
                    ArrayBlockingQueue<ImageSearchEngine.PreparedImage> queue=new ArrayBlockingQueue<>(PREP_QUEUE_CAPACITY);
                    AtomicInteger nextIdx=new AtomicInteger(0);
                    AtomicBoolean pageAbort=new AtomicBoolean(false);
                    BooleanSupplier prepStop=()->pageAbort.get() || stop.getAsBoolean();
                    PerformanceBudget.refresh(this);
                    int workers=PerformanceBudget.prepWorkers(Math.min(PREP_THREADS,pageSize));
                    List<Future<?>> producers=new ArrayList<>(workers);
                    for (int w=0;w<workers;w++) {
                        producers.add(prepPool.submit(()->{
                            byte[] buf=new byte[128*1024];
                            for (;;) {
                                if (prepStop.getAsBoolean()) return;
                                int idx=nextIdx.getAndIncrement();
                                if (idx>=pageSize) return;
                                try { PerformanceBudget.beforeDecode(this); }
                                catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                                if (prepStop.getAsBoolean()) return;
                                ImageSearchEngine.PreparedImage prepared=engine.prepare(items.get(idx),buf,prepStop);
                                try {
                                    while (!prepStop.getAsBoolean()) {
                                        if (queue.offer(prepared,100,TimeUnit.MILLISECONDS)) {
                                            if(!pageAbort.get()||!queue.remove(prepared))prepared=null;
                                            break;
                                        }
                                    }
                                } catch (InterruptedException ignored) {
                                    Thread.currentThread().interrupt();
                                } finally {
                                    if (prepared!=null) prepared.recycle();
                                }
                            }
                        }));
                    }

                    int consumed=0;
                    try {
                        while (consumed<pageSize && !stop.getAsBoolean()) {
                            if (!ModelTasks.waitForIdle(this,stop)) throw new InterruptedException();
                            ImageSearchEngine.PreparedImage prepared=queue.poll(100,TimeUnit.MILLISECONDS);
                            if (prepared==null) {
                                boolean allDone=true;
                                for (Future<?> f:producers) {
                                    if (!f.isDone()) { allDone=false; break; }
                                }
                                if (allDone && queue.isEmpty()) break;
                                continue;
                            }
                            consumed++;
                            // Advance the SQL cursor only after all assigned slots are accounted for.
                            try {
                                ImageSearchEngine.PendingSave save=engine.finishPrepared(prepared,model,stop);
                                pendingSaves.add(save);
                            } catch (InterruptedException interruptedErr) {
                                throw interruptedErr;
                            } catch (IOException | SecurityException | IllegalArgumentException error) {
                                failed++;
                                android.util.Log.w("ImageSearch","Failed indexing media "+prepared.item.id+": "+SidecarManager.message(error));
                            }
                            if (pendingSaves.size()>=SAVE_BATCH_SIZE) {
                                int[] counts=engine.saveBatch(pendingSaves,token,stop);
                                pendingSaves.clear();
                                done+=counts[0];
                                readyCount=Math.min(total,readyCount+counts[0]);
                                if (counts[1]>0 && !stop.getAsBoolean()) failed+=counts[1];
                                batchesCommitted++;
                                batchesSinceCalibrate++;
                            }
                            long now=SystemClock.elapsedRealtime();
                            if (now-reported>=1000) {
                                if (!pendingSaves.isEmpty()) {
                                    int[] counts=engine.saveBatch(pendingSaves,token,stop);
                                    pendingSaves.clear();
                                    done+=counts[0];
                                    readyCount=Math.min(total,readyCount+counts[0]);
                                    if (counts[1]>0 && !stop.getAsBoolean()) failed+=counts[1];
                                    batchesCommitted++;
                                    batchesSinceCalibrate++;
                                }
                                if (batchesSinceCalibrate>=COVERAGE_CALIBRATE_BATCHES) {
                                    coverage=engine.index.coverage(query);
                                    total=coverage.total();
                                    readyCount=coverage.ready();
                                    batchesSinceCalibrate=0;
                                } else {
                                    coverage=new ImageSearchIndex.Coverage(total,readyCount);
                                }
                                Progress snapshot=new Progress(token,scope,coverage,done,failed);
                                tasks.progress(token,done,failed,total);
                                liveProgress=snapshot;
                                ModelTasks.changed(this,ModelTasks.IMAGE_SEARCH);
                                TaskFeedback.post(this,null,NOTICE,notification(snapshot.summary(this)
                                        +(failed==0?"":" · 失败 "+failed+" 张"),true));
                                reported=now;
                                wakeLock.renewIfNeeded();
                            }
                            if (batchesCommitted-lastThermalBatch>=THERMAL_CHECK_BATCHES) {
                                lastThermalBatch=batchesCommitted;
                                ScanWakeLock.sleepInterruptible(ScanWakeLock.thermalCooldownMs(this),stop);
                            }
                        }
                        after=completedPage(after,items.get(pageSize-1).id,pageSize,consumed,producers,stop);
                    } finally {
                        pageAbort.set(true);
                        for (Future<?> f:producers) f.cancel(true);
                        // Drain and recycle any unconsumed bitmaps immediately.
                        for (ImageSearchEngine.PreparedImage leftover;(leftover=queue.poll())!=null;) {
                            leftover.recycle();
                        }
                        if (!pendingSaves.isEmpty()&&!stop.getAsBoolean()) {
                            int[] counts=engine.saveBatch(pendingSaves,token,stop);
                            done+=counts[0];
                            readyCount=Math.min(total,readyCount+counts[0]);
                            if (counts[1]>0 && !stop.getAsBoolean()) failed+=counts[1];
                            batchesSinceCalibrate++;
                        }
                        pendingSaves.clear();
                    }
                }
            }
            if (!stop.getAsBoolean()) {
                coverage=engine.index.coverage(query);
                total=coverage.total();
                state=coverage.ready()==coverage.total()?"DONE":"PARTIAL";
                message="已索引 "+coverage.ready()+" / "+coverage.total()+" 张";
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (Exception error) {
            if (!stop.getAsBoolean()) { state="ERROR"; message=SidecarManager.message(error); }
        } catch (OutOfMemoryError | LinkageError error) {
            state="ERROR"; message="设备无法运行图像搜索模型";
        } finally {
            wakeLock.release();
            prepPool.shutdownNow();
            try {
                tasks.progress(token,done,failed,total);
                tasks.finish(token,state,message);
            } finally {
                liveProgress=null;
                liveToken=null;
                ModelTasks.changed(this,ModelTasks.IMAGE_SEARCH);
                stopForeground(STOP_FOREGROUND_REMOVE);
                String feedback=modelFeedback==null?TaskFeedback.modelOutcome("搜图索引",state):modelFeedback;
                TaskFeedback.finished(this,token,feedback);
                TaskFeedback.post(this,token,NOTICE+1,notification(feedback+" · "+message,false));
                stopSelf(id);
            }
        }
    }

    @Override public void onTimeout(int id,int type) {
        pausing=true;
        stopSelf(id);
    }

    @Override public void onDestroy() {
        pausing=true;
        worker.shutdownNow();
        super.onDestroy();
    }
}
