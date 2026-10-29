package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import java.util.concurrent.*;

public class ScanService extends Service {
    public static void begin(Activity activity){
        if(android.os.Build.VERSION.SDK_INT>=33&&activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED
                &&!activity.getSharedPreferences("display",0).getBoolean("askedScanNotification",false)){
            activity.getSharedPreferences("display",0).edit().putBoolean("askedScanNotification",true).apply();
            activity.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},508);
        }
        activity.startForegroundService(new Intent(activity,ScanService.class));
    }
    public static volatile String status="尚未扫描";
    private MediaScanner scanner;private final ExecutorService worker=Executors.newSingleThreadExecutor();
    public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(intent!=null&&"pause".equals(intent.getAction())){if(scanner!=null)scanner.cancelled=true;else stopSelf();return START_NOT_STICKY;}
        if(scanner!=null)return START_NOT_STICKY;
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("scan","图库扫描",NotificationManager.IMPORTANCE_LOW));
        startForeground(18,notification("正在扫描本地图库"),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        scanner=new MediaScanner(this,AppDatabase.get(this));
        worker.execute(()->scanner.scan(new MediaScanner.Callback(){
            public void onProgress(int done,int total){status="已处理 "+done+" / "+total;if(android.os.Build.VERSION.SDK_INT<33||checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED)nm.notify(18,notification(status));}
            public void onDone(int n){status="扫描完成："+n+" 个媒体";finishScan();}
            public void onError(String s){status=s;finishScan();}
        }));return START_NOT_STICKY;
    }
    private Notification notification(String text){
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE);
        PendingIntent pause=PendingIntent.getService(this,1,new Intent(this,ScanService.class).setAction("pause"),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,"scan").setSmallIcon(android.R.drawable.ic_menu_gallery).setContentTitle("次元相册")
            .setContentText(text).setContentIntent(open).setOngoing(true).addAction(new Notification.Action.Builder(null,"暂停",pause).build()).build();
    }
    private void finishScan(){scanner=null;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
    @Override public void onDestroy(){if(scanner!=null)scanner.cancelled=true;worker.shutdownNow();super.onDestroy();}
}
