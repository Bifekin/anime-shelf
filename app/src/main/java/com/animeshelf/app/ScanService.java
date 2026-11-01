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
    public static void beginGps(Activity activity){activity.startForegroundService(new Intent(activity,ScanService.class).setAction("gps"));}
    private MediaScanner scanner;private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    boolean pendingGps,pendingScan,destroyed;
    public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(intent!=null&&"pause".equals(intent.getAction())){pendingGps=false;pendingScan=false;if(scanner!=null)scanner.cancelled=true;else stopSelf();return START_NOT_STICKY;}
        boolean gps=intent!=null&&"gps".equals(intent.getAction());
        if(scanner!=null){if(gps)pendingGps=true;else pendingScan=true;return START_NOT_STICKY;}
        launch(gps);return START_NOT_STICKY;
    }
    private void launch(boolean gps){
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("scan","图库扫描",NotificationManager.IMPORTANCE_LOW));
        status=gps?"正在读取 GPS 有无状态":"正在扫描本地图库";
        startForeground(18,notification(status),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        MediaScanner task=new MediaScanner(this,AppDatabase.get(this));scanner=task;
        worker.execute(()->{MediaScanner.Callback callback=new MediaScanner.Callback(){
            public void onProgress(int done,int total){String progress=(gps?"GPS 已检查 ":task.phase+" ")+done+" / "+total;main.post(()->{if(destroyed||scanner!=task)return;status=progress;if(android.os.Build.VERSION.SDK_INT<33||checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED)nm.notify(18,notification(status));});}
            public void onDone(int n){main.post(()->{if(destroyed||scanner!=task)return;status=gps?"GPS 检查完成：确认 "+n+" 个，其他来源保持未知":"扫描完成："+n+" 个媒体\n"+task.metadataSummary();sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));finishScan();});}
            public void onError(String s){main.post(()->{if(!destroyed&&scanner==task){status=s;finishScan();}});}
        };if(gps)task.scanGps(callback);else task.scan(callback);});
    }
    private Notification notification(String text){
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE);
        PendingIntent pause=PendingIntent.getService(this,1,new Intent(this,ScanService.class).setAction("pause"),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,"scan").setSmallIcon(android.R.drawable.ic_menu_gallery).setContentTitle("次元相册")
            .setContentText(text).setContentIntent(open).setOngoing(true).addAction(new Notification.Action.Builder(null,"暂停",pause).build()).build();
    }
    private void finishScan(){scanner=null;if(pendingScan){pendingScan=false;launch(false);}else if(pendingGps){pendingGps=false;launch(true);}else{stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}}
    @Override public void onDestroy(){destroyed=true;pendingGps=false;pendingScan=false;if(scanner!=null)scanner.cancelled=true;main.removeCallbacksAndMessages(null);worker.shutdownNow();super.onDestroy();}
}
