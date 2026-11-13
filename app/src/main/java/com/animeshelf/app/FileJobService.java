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
    static void start(Context c,String task){start(c,task,false);}
    static void start(Context c,String task,boolean numberConflicts){
        c.startForegroundService(new Intent(c,FileJobService.class).putExtra("task",task).putExtra("numberConflicts",numberConflicts));
    }
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        String task=intent==null?null:intent.getStringExtra("task");if(task==null){stopSelf(startId);return START_NOT_STICKY;}
        boolean numberConflicts=intent.getBooleanExtra("numberConflicts",false);
        NotificationManager nm=getSystemService(NotificationManager.class);createChannel(nm);
        startForeground(PROGRESS_NOTIFICATION,notification(task,"正在准备文件任务"),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        synchronized(queued){
            if(stopping||!queued.add(task))return START_NOT_STICKY;
            FileJobs.get(this).prepareStart(task);
        }
        worker.execute(()->{
            final long[] lastNotification={-1000};
            try{FileJobs.get(this).runQueued(task,text->{
                long now=SystemClock.elapsedRealtime();
                if(now-lastNotification[0]<750)return;
                if(canNotify(this)){
                    lastNotification[0]=now;
                    nm.notify(PROGRESS_NOTIFICATION,notification(task,text));
                }
            },numberConflicts);MetadataQueue.changed(this);}catch(Exception ignored){}
            resultNotice(this,task);
            sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()).putExtra("finishedFileTask",task));
            synchronized(queued){queued.remove(task);if(queued.isEmpty()){stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}}
        });return START_NOT_STICKY;
    }
    private static void createChannel(NotificationManager manager){
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,"文件任务",NotificationManager.IMPORTANCE_LOW));
    }
    private static boolean canNotify(Context context){
        return Build.VERSION.SDK_INT<33||context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED;
    }
    private static Notification.Builder taskNotice(Context context,String task,int request,String text){
        PendingIntent open=PendingIntent.getActivity(context,request,new Intent(context,FileJobsActivity.class).putExtra("task",task),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(context,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_gallery)
                .setContentTitle("次元相册 · 文件任务").setContentText(text).setContentIntent(open);
    }
    Notification notification(String task,String text){return taskNotice(this,task,PROGRESS_NOTIFICATION,text).setOngoing(true).build();}
    static void resultNotice(Context context,String task){
        FileJobs.Summary result=FileJobs.get(context).summary(task);
        if(result==null)return;
        String label;
        switch(result.operation){case "TRASH":case "PURGE":label="删除";break;case "COPY":label="复制";break;case "MOVE":label="移动";break;case "RENAME":label="重命名";break;case "RESTORE":label="恢复";break;default:return;}
        boolean success="COMPLETE".equals(result.status);
        String count="（"+result.done+"/"+result.total+"）";
        String message=success?label+"成功": "PAUSED".equals(result.status)?label+"已暂停"+count+"，可在文件任务继续":
                "LIBRARY_CHANGED".equals(result.status)?label+"任务已停用，图库已更换":
                result.done>0?label+"部分完成"+count+"，详情见文件任务":label+"失败，详情见文件任务";
        Context app=context.getApplicationContext();
        new Handler(Looper.getMainLooper()).post(()->android.widget.Toast.makeText(app,message,success?android.widget.Toast.LENGTH_SHORT:android.widget.Toast.LENGTH_LONG).show());
        if(result.total>1&&canNotify(app))try{
            NotificationManager manager=app.getSystemService(NotificationManager.class);
            createChannel(manager);
            manager.notify(RESULT_NOTIFICATION,taskNotice(app,task,RESULT_NOTIFICATION,success?message+count:message).setAutoCancel(true).build());
        }catch(SecurityException revoked){android.util.Log.d("AnimeShelf","File task notification permission changed",revoked);}
    }
    private void stopWork(){
        synchronized(queued){stopping=true;for(String id:queued)FileJobs.get(this).cancel(id);}
        worker.shutdownNow();
    }
    @Override public void onDestroy(){stopWork();super.onDestroy();}
    @Override public void onTimeout(int startId,int type){stopWork();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
}
