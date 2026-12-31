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
            Intent request=new Intent(activity,MetadataWriteService.class).putExtra("run",run).putExtra("restore",restore);
            if(activity.startForegroundService(request)==null)throw new IllegalStateException("无法启动元数据任务");
        }catch(IllegalStateException|SecurityException error){
            String message=(restore?"元数据还原未启动":"元数据保存未启动")+" · "+SidecarManager.message(error);
            TaskFeedback.toast(activity,message,android.widget.Toast.LENGTH_LONG);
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
        String task=Long.toString(runId);
        TaskFeedback.retry(this,task,RESULT);
        var updates=new TaskFeedback.Updates();
        worker.execute(()->{
            String message,details;
            boolean review;
            try(var budget=PerformanceBudget.batch(this)){
                MetadataWriteBatch batch=new MetadataWriteBatch(this);
                MetadataWriteBatch.Run requested=batch.get(runId);
                if(requested==null||requested.restoring()!=restore)throw new IllegalStateException("元数据批次已变化，请重新核对");
                MetadataWriteBatch.Run completed=batch.run(runId,new MetadataWriteBatch.Progress(){
                    public boolean stopped(){return paused;}
                    public void update(MetadataWriteBatch.Run run){
                        if(run==null)return;
                        String text=progressText(run);
                        if(updates.due(text))TaskFeedback.post(MetadataWriteService.this,null,PROGRESS,notification(text));
                    }
                });
                review=needsReview(completed);
                message=restore?restoreOutcome(completed):outcome(completed);
                details=restore||completed==null||completed.total==0||"COMPLETED".equals(completed.status)&&completed.saved<completed.total
                        ?message:message+"（"+completed.saved+"/"+completed.total+" 张）";
            }catch(Exception error){
                review=true;
                message=(restore?"元数据还原已停止":"元数据保存失败")+" · "+SidecarManager.message(error);
                details=message;
            }
            showResult(this,task,message,details,review);
            main.post(()->{running=false;sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();});
        });return START_NOT_STICKY;
    }
    static boolean needsReview(MetadataWriteBatch.Run run){
        return run==null||!"COMPLETED".equals(run.status)||run.saved<run.total||run.failed>0;
    }

    static String progressText(MetadataWriteBatch.Run run){
        String action=run.restoring()?"正在还原":run.conflictsOnly()?"正在处理冲突":"正在保存";
        return action+" · "+run.processed+" / "+run.total+" 张"
                +(run.skipped()>0?" · 跳过 "+run.skipped()+" 张":"")+(run.failed>0?" · 失败 "+run.failed+" 张":"");
    }

    static String restoreOutcome(MetadataWriteBatch.Run run){
        if(run==null||"INVALIDATED".equals(run.status))return "图库已更换，还原已停止";
        if("COMPLETED".equals(run.status)&&run.total==0)return "没有待还原的元数据";
        if("COMPLETED".equals(run.status)&&run.saved==run.total&&run.total>0)
            return "元数据已还原（"+run.saved+"/"+run.total+" 张）";
        String label=run.active()?"元数据还原已暂停":"CANCELLED".equals(run.status)?"元数据还原已结束"
                :run.saved==0?"元数据还原失败":"元数据部分还原";
        return label+" · 已还原 "+run.saved+" 张，失败 "+run.failed+" 张"
                +(run.skipped()>0?"，跳过 "+run.skipped()+" 张":"")+"，未处理 "+(run.total-run.processed)+" 张";
    }

    static String outcome(MetadataWriteBatch.Run run){
        if(run!=null&&run.restoring())return restoreOutcome(run);
        if(run==null)return "元数据保存失败";
        if("INVALIDATED".equals(run.status))return "图库已更换，保存已停止";
        if(!"COMPLETED".equals(run.status))return run.active()?"元数据保存已暂停":"元数据保存已停止";
        if(run.total==0)return run.conflictsOnly()?"没有待处理的冲突":"没有待保存的元数据";
        if(run.saved==run.total)return run.conflictsOnly()?"冲突处理完成":"元数据已保存";
        int skipped=run.skipped();
        if(run.shuffled()&&skipped>0)
            return "已保存 "+run.saved+" 张，共享 XMP 涉及未选图片，跳过 "+skipped+" 张，失败 "+run.failed+" 张";
        if(run.conflictsOnly())
            return "处理 "+run.saved+"/"+run.total+" 张，失败 "+run.failed+" 张"+(skipped>0?"，跳过待核对 "+skipped+" 张":"");
        if(skipped==run.total)return "元数据保存 · 全部跳过 "+skipped+" 张";
        return (run.saved>0?"部分保存 ":"保存失败 ")+run.saved+"/"+run.total+" 张，失败 "+run.failed+" 张"
                +(skipped>0?"，跳过 "+skipped+" 张":"");
    }
    static void createChannel(Context context){
        context.getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL,"元数据保存",NotificationManager.IMPORTANCE_LOW));
    }
    static void dialogProgress(Context context,String task,String text){
        TaskFeedback.dialogProgress(context,task,RESULT,builder(context).setContentText(text).setOngoing(true).build());
    }

    static void showResult(Context context,String task,String message,String details,boolean review){
        createChannel(context);
        Notification notice=builder(context).setContentText(details).setAutoCancel(true)
                .setStyle(new Notification.BigTextStyle().bigText(details)).build();
        TaskFeedback.result(context,task,task,RESULT,message,notice,review);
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
