package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import java.util.concurrent.*;

/** Explicit foreground saves survive navigation. Process death leaves the durable batch resumable. */
public final class MetadataWriteService extends Service {
    static volatile boolean running;
    private volatile boolean paused;
    private long runId;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    static void start(Context context,long run){context.startForegroundService(new Intent(context,MetadataWriteService.class).putExtra("run",run));}
    static void pause(Context context){context.startService(new Intent(context,MetadataWriteService.class).setAction("pause"));}
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(intent!=null&&"pause".equals(intent.getAction())){paused=true;if(!running)stopSelf(startId);return START_NOT_STICKY;}
        if(running)return START_NOT_STICKY;
        runId=intent==null?0:intent.getLongExtra("run",0);if(runId==0){stopSelf(startId);return START_NOT_STICKY;}
        paused=false;running=true;
        NotificationManager notifications=getSystemService(NotificationManager.class);notifications.createNotificationChannel(new NotificationChannel("metadata","元数据保存",NotificationManager.IMPORTANCE_LOW));
        startForeground(41,notification("正在准备元数据任务"),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        worker.execute(()->{
            String outcome;try{MetadataWriteBatch.Run completed=new MetadataWriteBatch(this).run(runId,new MetadataWriteBatch.Progress(){public boolean stopped(){return paused;}public void update(MetadataWriteBatch.Run run){if(run!=null&&(Build.VERSION.SDK_INT<33||checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED))notifications.notify(41,notification(run.processed+" / "+run.total+" · 成功 "+run.saved+"，未完成 "+run.failed));}});outcome=completed==null?"元数据任务未完成":completed.message();}catch(Exception error){outcome="处理失败，详情见元数据任务";}final String message=outcome;
            main.post(()->{Ui.toast(this,message);running=false;sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();});
        });return START_NOT_STICKY;
    }
    private Notification notification(String text){PendingIntent open=PendingIntent.getActivity(this,41,new Intent(this,MetadataStatusActivity.class),PendingIntent.FLAG_IMMUTABLE);PendingIntent pause=PendingIntent.getService(this,42,new Intent(this,MetadataWriteService.class).setAction("pause"),PendingIntent.FLAG_IMMUTABLE);return new Notification.Builder(this,"metadata").setSmallIcon(android.R.drawable.ic_menu_save).setContentTitle("次元相册 · 元数据任务").setContentText(text).setContentIntent(open).setOngoing(true).addAction(new Notification.Action.Builder(null,"安全暂停",pause).build()).build();}
    @Override public void onDestroy(){paused=true;worker.shutdown();super.onDestroy();}
    @Override public void onTimeout(int startId,int type){paused=true;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
}
