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
import com.animeshelf.app.AssistScanService;
import com.animeshelf.app.AutoTagScanService;
import com.animeshelf.app.AutoTagStore;
import com.animeshelf.app.ImageSearchIndex;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.ModelTasks;
import com.animeshelf.app.ModelTasksActivity;
import com.animeshelf.app.Models;
import com.animeshelf.app.R;
import com.animeshelf.app.SidecarManager;
import com.animeshelf.app.TaskFeedback;
import com.animeshelf.app.TaskUi;
import com.animeshelf.app.Ui;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

/** Uses the existing model task history and yields at image boundaries to file operations. */
public final class ImageSearchService extends Service {
    private static final String CHANNEL="image_search_index";
    private static final int NOTICE=190;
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
    public static boolean modelBusy() { return running() || AssistScanService.running || AutoTagScanService.running; }

    public static boolean launch(Activity context, LibraryQuery scope, ImageSearchModel.Kind setup, Uri imported) {
        if (modelBusy()) {
            Ui.toast(context,"已有模型任务正在处理，请先暂停或等待完成");
            return false;
        }
        Intent intent=new Intent(context,ImageSearchService.class).putExtra("scope",scope.json());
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
            AutoTagScanService.changed(context);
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

    private void scan(int id,String token,String scope,ImageSearchModel.Kind setup,Uri imported) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        ImageSearchEngine engine=new ImageSearchEngine(this);
        ModelTasks tasks=new ModelTasks(engine.index.library);
        String state="PAUSED", message="已暂停，可继续扫描";
        String modelFeedback=null;
        int done=0, failed=0, total=0;
        long[] lastCheck={0};
        boolean[] interrupted={false};
        BooleanSupplier stop=()->{
            if (pausing || Thread.currentThread().isInterrupted()) return true;
            long now=SystemClock.elapsedRealtime();
            if (now-lastCheck[0]>=400) {
                AutoTagStore.Scan attempt=tasks.attempt(ModelTasks.IMAGE_SEARCH,token);
                interrupted[0]=attempt==null || !"RUNNING".equals(attempt.state);
                lastCheck[0]=now;
            }
            return interrupted[0];
        };
        try {
            tasks.start(ModelTasks.IMAGE_SEARCH,token,scope);
            LibraryQuery query=ImageSearchIndex.searchScope(LibraryQuery.parse(scope));
            ImageSearchIndex.Coverage coverage=engine.index.coverage(query);
            total=coverage.total();
            if (setup==null) tasks.progress(token,done,failed,total);
            liveProgress=new Progress(token,scope,coverage,done,failed);
            AutoTagScanService.changed(this);
            TaskFeedback.post(this,null,NOTICE,notification(liveProgress.summary(this),true));
            if (setup!=null) {
                if (!ImageSearchModel.install(this,setup,imported,stop,percent->{
                    if (percent%5==0) {
                        tasks.preparing(token,percent);
                        AutoTagScanService.changed(this);
                        TaskFeedback.post(this,null,NOTICE,notification(liveProgress.summary(this)+" · 正在准备 "+setup.label+" "+percent+"%",true));
                    }
                })) {
                    if (!stop.getAsBoolean()) throw new IOException("无法保存 "+setup.label+" 模型");
                    return;
                }
                tasks.progress(token,done,failed,total);
                AutoTagScanService.changed(this);
            }
            ImageSearchModel.Kind missing=ImageSearchModel.missing(this);
            if (missing!=null) {
                message=(setup==null?"":setup.label+" 模型已就绪 · ")+"请继续准备 "+missing.label+" 模型";
                modelFeedback=setup==null?"搜图模型尚未就绪":setup.label+" 模型已就绪";
                return;
            }
            long ceiling=engine.index.ceiling(), after=0, reported=0;
            byte[] buffer=new byte[128*1024];
            try (ImageSearchModel model=new ImageSearchModel(this)) {
                while (!stop.getAsBoolean()) {
                    List<Models.MediaItem> items=engine.index.pending(query,after,ceiling);
                    if (items.isEmpty()) break;
                    for (Models.MediaItem item:items) {
                        if (!AutoTagScanService.waitForIdle(this,stop)) break;
                        after=item.id;
                        try {
                            ImageSearchEngine.BuildResult result=engine.build(item,model,token,buffer,stop);
                            if (result==ImageSearchEngine.BuildResult.INDEXED) done++;
                            else if (result==ImageSearchEngine.BuildResult.STALE && !stop.getAsBoolean()) {
                                failed++;
                                android.util.Log.w("ImageSearch","Skipped indexing media "+item.id+" (file or metadata changed during scan)");
                            }
                        } catch (IOException | SecurityException | IllegalArgumentException error) {
                            failed++;
                            android.util.Log.w("ImageSearch","Failed indexing media "+item.id+": "+SidecarManager.message(error));
                        }
                        long now=SystemClock.elapsedRealtime();
                        if (now-reported>=1000) {
                            coverage=engine.index.coverage(query);
                            total=coverage.total();
                            Progress snapshot=new Progress(token,scope,coverage,done,failed);
                            tasks.progress(token,done,failed,total);
                            liveProgress=snapshot;
                            AutoTagScanService.changed(this);
                            TaskFeedback.post(this,null,NOTICE,notification(snapshot.summary(this)
                                    +(failed==0?"":" · 失败 "+failed+" 张"),true));
                            reported=now;
                        }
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
            try {
                tasks.progress(token,done,failed,total);
                tasks.finish(token,state,message);
            } finally {
                liveProgress=null;
                liveToken=null;
                AutoTagScanService.changed(this);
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
