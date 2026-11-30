package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.os.*;
import android.content.pm.ServiceInfo;
import java.util.*;
import java.util.concurrent.*;

/** File work outlives its screen. After process death it resumes only on user request. */
public final class FileJobService extends Service {
    private static final String CHANNEL="files";
    private static final int PROGRESS_NOTIFICATION=29,RESULT_NOTIFICATION=30;
    final ExecutorService worker=Executors.newSingleThreadExecutor();final Set<String> queued=new HashSet<>();
    private boolean stopping;
    private int latestStart;
    static void start(Context c,String task,boolean numberConflicts,String feedback){
        c.startForegroundService(new Intent(c,FileJobService.class).putExtra("task",task)
                .putExtra("numberConflicts",numberConflicts).putExtra("feedback",feedback));
    }
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        String task=intent==null?null:intent.getStringExtra("task");if(task==null){stopSelf(startId);return START_NOT_STICKY;}
        boolean numberConflicts=intent.getBooleanExtra("numberConflicts",false);
        String feedback=intent.getStringExtra("feedback");
        synchronized(queued){
            latestStart=startId;
            if(stopping||!queued.add(task))return START_NOT_STICKY;
            if(queued.size()==1){
                createChannel(getSystemService(NotificationManager.class));
                startForeground(PROGRESS_NOTIFICATION,notification(task,"正在准备文件任务"),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            }
            if(VaultMoveJobs.session(task)==null)FileJobs.get(this).prepareStart(task);
        }
        worker.execute(()->{
            final long[] lastNotification={-1000};
            FileJobs jobs=FileJobs.get(this);
            try{
                FileJobs.Summary queuedTask=jobs.summary(task);
                if(queuedTask==null)return;
                String action=FileJobs.action(queuedTask.operation);
                progressNotice(task,"正在"+action);
                jobs.runQueued(task,text->{
                    long now=SystemClock.elapsedRealtime();
                    if(now-lastNotification[0]<750)return;
                    lastNotification[0]=now;
                    progressNotice(task,action+" · "+text);
                },numberConflicts);
                MetadataQueue.changed(this);
            }catch(Exception error){
                FileJobs.Summary failed=jobs.summary(task);
                if(failed!=null&&"RUNNING".equals(failed.status))jobs.state(task,"PARTIAL");
                android.util.Log.w("AnimeShelf","File task stopped",error);
            }finally{
                try{
                    VaultMoveJobs.release(task);
                    resultNotice(this,task,feedback,null);
                    sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()).putExtra("finishedFileTask",task));
                }finally{
                    synchronized(queued){queued.remove(task);if(queued.isEmpty()){stopForeground(STOP_FOREGROUND_REMOVE);stopSelf(latestStart);}}
                }
            }
        });return START_NOT_STICKY;
    }
    private static void createChannel(NotificationManager manager){
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,"文件任务",NotificationManager.IMPORTANCE_LOW));
    }
    private void progressNotice(String task,String text){
        TaskFeedback.post(this,null,PROGRESS_NOTIFICATION,notification(task,text));
    }
    private static Notification.Builder taskNotice(Context context,String task,int request,String text){
        Intent detail=new Intent(context,FileJobsActivity.class).setIdentifier(task).putExtra("task",task);
        PendingIntent open=PendingIntent.getActivity(context,request,detail,PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(context,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_gallery)
                .setContentTitle("次元相册 · 文件任务").setContentText(text).setContentIntent(open).setOnlyAlertOnce(true);
    }
    Notification notification(String task,String text){
        Notification.Builder notice=taskNotice(this,task,PROGRESS_NOTIFICATION,text).setOngoing(true);
        FileJobs.Summary summary=FileJobs.get(this).summary(task);
        if(summary!=null&&VaultMoveJobs.OPERATION.equals(summary.operation))
            notice.setProgress(summary.total,summary.done+summary.failed,false);
        return notice.build();
    }
    static void resultNotice(Context context,String task,String feedback,String startError){
        FileJobs.Summary result=FileJobs.get(context).summary(task);
        if(result==null)return;
        String label=FileJobs.action(result.operation);
        String count="（"+result.done+"/"+result.total+"）";
        String message=startError!=null?label+"未启动":switch(result.status){
            case "COMPLETE" -> label+"成功";
            case "PAUSED" -> label+"已暂停";
            case "LIBRARY_CHANGED" -> "图库已更换，任务已停用";
            default -> result.done>0?label+"部分完成":label+"失败";
        };
        TaskFeedback.finished(context,feedback,message+(startError==null&&"PARTIAL".equals(result.status)&&result.done>0?count:""));
        createChannel(context.getSystemService(NotificationManager.class));
        String details=message+count+(startError==null?"":" · "+startError);
        TaskFeedback.post(context,task,RESULT_NOTIFICATION,taskNotice(context,task,RESULT_NOTIFICATION,details)
                .setStyle(new Notification.BigTextStyle().bigText(details)).setAutoCancel(true).build());
    }
    static void recoveryNotice(Context context,String text,boolean ongoing){
        createChannel(context.getSystemService(NotificationManager.class));
        Notification.Builder notice=taskNotice(context,null,31,text).setOngoing(ongoing).setAutoCancel(!ongoing);
        if(!ongoing)notice.setStyle(new Notification.BigTextStyle().bigText(text));
        TaskFeedback.post(context,null,31,notice.build());
    }
    private void stopWork(){
        synchronized(queued){stopping=true;for(String id:queued)FileJobs.get(this).cancel(id);}
        worker.shutdown();
    }
    @Override public void onDestroy(){stopWork();super.onDestroy();}
    @Override public void onTimeout(int startId,int type){stopWork();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
}
