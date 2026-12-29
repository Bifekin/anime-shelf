package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import java.util.concurrent.*;

/** Explicit foreground saves survive navigation. Process death leaves the durable batch resumable. */
public final class MetadataWriteService extends Service {
    private static final String CHANNEL="metadata";
    private static final int PROGRESS=41,RESULT=43;
    static volatile boolean running;
    private volatile boolean paused;
    private long runId;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    static boolean busy(){return running||MetadataRestore.running();}
    static void start(Activity activity,long run){start(activity,run,false);}
    static void start(Activity activity,long run,boolean restore){
        try{
            activity.startForegroundService(new Intent(activity,MetadataWriteService.class).putExtra("run",run).putExtra("restore",restore));
        }catch(IllegalStateException|SecurityException error){
            showResult(activity,Long.toString(run),restore?"元数据还原未启动":"元数据保存未启动",SidecarManager.message(error));
            return;
        }
    }
    static void pause(Context context){
        if(!MetadataRestore.pause())context.startService(new Intent(context,MetadataWriteService.class).setAction("pause"));
    }
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(intent!=null&&"pause".equals(intent.getAction())){paused=true;if(!running)stopSelf(startId);return START_NOT_STICKY;}
        if(running)return START_NOT_STICKY;
        runId=intent==null?0:intent.getLongExtra("run",0);if(runId==0){stopSelf(startId);return START_NOT_STICKY;}
        if(MetadataRestore.running()){stopSelf(startId);return START_NOT_STICKY;}
        boolean restore=intent.getBooleanExtra("restore",false);
        String starting=restore?"正在还原元数据":"正在保存元数据";
        paused=false;running=true;
        createChannel(this);
        startForeground(PROGRESS,notification(starting),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        TaskFeedback.started(this,Long.toString(runId),starting);
        worker.execute(()->{
            String message,details;
            try(var budget=PerformanceBudget.batch(this)){
                MetadataWriteBatch batch=new MetadataWriteBatch(this);
                MetadataWriteBatch.Run requested=batch.get(runId);
                if(requested==null||requested.restoring()!=restore)throw new IllegalStateException("元数据批次已变化，请重新核对");
                MetadataWriteBatch.Run completed=batch.run(runId,new MetadataWriteBatch.Progress(){
                    public boolean stopped(){return paused;}
                    public void update(MetadataWriteBatch.Run run){
                        if(run!=null)TaskFeedback.post(MetadataWriteService.this,null,PROGRESS,
                                notification("已处理 "+run.processed+"/"+run.total+" 张 · 成功 "+run.saved+" 张，失败 "+run.failed+" 张"));
                    }
                });
                message=restore?restoreOutcome(completed):outcome(completed);
                details=restore||completed==null||"COMPLETED".equals(completed.status)&&completed.saved<completed.total
                        ?message:message+"（"+completed.saved+"/"+completed.total+" 张）";
            }catch(Exception error){
                message=restore?"元数据还原已停止":"元数据保存失败";
                details=message+" · "+SidecarManager.message(error);
            }
            showResult(this,Long.toString(runId),message,details);
            main.post(()->{running=false;sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();});
        });return START_NOT_STICKY;
    }
    static String restoreOutcome(MetadataWriteBatch.Run run){
        if(run==null||"INVALIDATED".equals(run.status))return "图库已更换，还原已停止";
        if("COMPLETED".equals(run.status)&&run.saved==run.total&&run.total>0)
            return "元数据已还原（"+run.saved+"/"+run.total+" 张）";
        String label=run.active()?"元数据还原已暂停":"CANCELLED".equals(run.status)?"元数据还原已结束"
                :run.saved==0?"元数据还原失败":"元数据部分还原";
        return label+" · 已还原 "+run.saved+" 张，失败 "+run.failed+" 张，未处理 "+(run.total-run.processed)+" 张";
    }

    static String outcome(MetadataWriteBatch.Run run){
        if(run!=null&&run.restoring())return restoreOutcome(run);
        if(run==null)return "元数据保存失败";
        if("INVALIDATED".equals(run.status))return "图库已更换，保存已停止";
        if(!"COMPLETED".equals(run.status))return run.active()?"元数据保存已暂停":"元数据保存已停止";
        int failed=run.total-run.saved;
        if(run.shuffled()&&failed>run.failed)
            return "已保存 "+run.saved+" 张，共享 XMP 涉及未选图片，跳过 "+(failed-run.failed)+" 张，失败 "+run.failed+" 张";
        if(run.conflictsOnly()){
            if(failed==0)return "冲突处理完成";
            int skipped=failed-run.failed;
            return "处理 "+run.saved+"/"+run.total+" 张，失败 "+run.failed+" 张"+(skipped>0?"，跳过待核对 "+skipped+" 张":"");
        }
        if(failed==0)return "元数据已保存";
        return (run.saved>0?"部分保存 ":"保存失败 ")+run.saved+"/"+run.total+" 张，失败 "+failed+" 张";
    }
    private static void createChannel(Context context){
        context.getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL,"元数据保存",NotificationManager.IMPORTANCE_LOW));
    }
    static void showResult(Context context,String task,String message,String details){
        TaskFeedback.finished(context,task,message);
        report(context,task,details,false);
    }
    static void report(Context context,String task,String details,boolean ongoing){
        createChannel(context);
        Notification.Builder notice=builder(context).setContentText(details).setOngoing(ongoing).setAutoCancel(!ongoing);
        if(!ongoing)notice.setStyle(new Notification.BigTextStyle().bigText(details));
        TaskFeedback.post(context,task,RESULT,notice.build());
    }
    private static Notification.Builder builder(Context context){
        PendingIntent open=PendingIntent.getActivity(context,PROGRESS,new Intent(context,MetadataStatusActivity.class),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(context,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_save)
                .setContentTitle("次元相册 · 元数据任务").setContentIntent(open).setOnlyAlertOnce(true);
    }
    private Notification notification(String text){
        PendingIntent pause=PendingIntent.getService(this,42,new Intent(this,MetadataWriteService.class).setAction("pause"),PendingIntent.FLAG_IMMUTABLE);
        return builder(this).setContentText(text).setOngoing(true)
                .addAction(new Notification.Action.Builder(null,"安全暂停",pause).build()).build();
    }
    @Override public void onDestroy(){paused=true;worker.shutdown();super.onDestroy();}
    @Override public void onTimeout(int startId,int type){paused=true;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
}
