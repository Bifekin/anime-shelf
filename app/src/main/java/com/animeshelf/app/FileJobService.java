package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.os.*;
import android.content.pm.ServiceInfo;
import java.util.*;
import java.util.concurrent.*;

/** File work outlives its screen. After process death it resumes only on user request. */
public final class FileJobService extends Service {
    final ExecutorService worker=Executors.newSingleThreadExecutor();final Set<String> queued=new HashSet<>();
    static void start(Context c,String task){c.startForegroundService(new Intent(c,FileJobService.class).putExtra("task",task));}
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        String task=intent==null?null:intent.getStringExtra("task");if(task==null){stopSelf(startId);return START_NOT_STICKY;}
        NotificationManager nm=getSystemService(NotificationManager.class);nm.createNotificationChannel(new NotificationChannel("files","文件任务",NotificationManager.IMPORTANCE_LOW));
        startForeground(29,notification(task,"正在准备文件任务"),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        synchronized(queued){if(!queued.add(task))return START_NOT_STICKY;}
        worker.execute(()->{
            try{FileJobs.get(this).run(task,text->{if(Build.VERSION.SDK_INT<33||checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED)nm.notify(29,notification(task,text));});MetadataQueue.changed(this);}catch(Exception ignored){}
            sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));
            synchronized(queued){queued.remove(task);if(queued.isEmpty()){stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}}
        });return START_NOT_STICKY;
    }
    Notification notification(String task,String text){PendingIntent open=PendingIntent.getActivity(this,29,new Intent(this,FileJobsActivity.class).putExtra("task",task),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);return new Notification.Builder(this,"files").setSmallIcon(android.R.drawable.ic_menu_gallery).setContentTitle("次元相册 · 文件任务").setContentText(text).setContentIntent(open).setOngoing(true).build();}
    @Override public void onDestroy(){synchronized(queued){for(String id:queued)FileJobs.get(this).cancel(id);}worker.shutdown();super.onDestroy();}
    @Override public void onTimeout(int startId,int type){synchronized(queued){for(String id:queued)FileJobs.get(this).cancel(id);}stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
}
