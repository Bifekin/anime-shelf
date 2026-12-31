package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import java.util.*;
import java.util.concurrent.*;

public class ScanService extends Service {
    public static boolean begin(Activity activity){
        boolean started=request(activity,"full",null,true);
        if(started)TaskFeedback.requestNotifications(activity);
        return started;
    }
    static boolean requestFull(Activity activity){return request(activity,"full",null,true);}
    private static volatile boolean libraryRequested;
    private static final java.util.Set<Runnable> listeners=new java.util.LinkedHashSet<>();
    static boolean libraryRunning(){return libraryRequested;}
    static void listen(Runnable listener){listeners.add(listener);}
    static void unlisten(Runnable listener){listeners.remove(listener);}
    private static void setLibraryRunning(boolean running){
        if(libraryRequested==running)return;
        libraryRequested=running;
        for(Runnable listener:new java.util.ArrayList<>(listeners))listener.run();
        if(!running)AutoScan.scanFinished();
    }
    static boolean request(Activity activity){
        return request(activity,"quick",null,false);
    }
    static boolean request(Activity activity,String folder){
        return request(activity,"quick",folder,true);
    }
    private static boolean request(Activity activity,String action,String folder,boolean showResult){
        if(libraryRequested&&!showResult&&"quick".equals(action)&&folder==null)return true;
        try{
            activity.startForegroundService(new Intent(activity,ScanService.class).setAction(action).putExtra("folder",folder).putExtra("showResult",showResult));
            setLibraryRunning(true);
            return true;
        }catch(IllegalStateException|SecurityException error){
            android.util.Log.w("ScanService","Could not start scan",error);
            return false;
        }
    }
    public static volatile String status="尚未扫描";
    public static void beginGps(Activity activity){
        try{
            activity.startForegroundService(new Intent(activity,ScanService.class).setAction("gps"));
        }catch(IllegalStateException|SecurityException error){
            Ui.toast(activity,"GPS 检查未启动");
            return;
        }
    }
    static volatile ScanService active;
    @Override public void onCreate(){super.onCreate();active=this;}
    static void stopForRestore(Context c)throws Exception{ScanService service=active;if(service!=null){service.destroyed=true;if(service.scanner!=null)service.scanner.cancelled=true;service.worker.shutdownNow();c.stopService(new Intent(c,ScanService.class));if(!service.worker.awaitTermination(20,TimeUnit.SECONDS))throw new java.io.IOException("扫描尚未退出，当前图库未替换，请稍后重试");}}
    private volatile MediaScanner scanner;private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    boolean pendingGps,pendingQuick,pendingFull;
    private boolean showResult,pendingQuickResult;
    private String running;
    private String feedback;
    private final Set<String> pendingFolders=new LinkedHashSet<>();
    volatile boolean destroyed;
    public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(destroyed)return START_NOT_STICKY;
        String action=intent==null?null:intent.getAction();
        if("pause".equals(action)){
            pendingGps=pendingQuick=pendingFull=pendingQuickResult=false;pendingFolders.clear();
            if(scanner!=null)scanner.cancelled=true;else stopSelf();
            return START_NOT_STICKY;
        }
        if(action==null)action="full";
        String folder=intent==null?null:intent.getStringExtra("folder");
        boolean report=intent!=null&&intent.getBooleanExtra("showResult",false);
        if(scanner!=null){
            if("gps".equals(action))pendingGps=true;
            else if("full".equals(action))pendingFull=!"full".equals(running);
            else if(folder!=null||"gps".equals(running)){
                pendingQuick=true;
                pendingQuickResult|=report;
                if(folder!=null)pendingFolders.add(folder);
            }else if(report&&!showResult){
                showResult=true;
            }
            return START_NOT_STICKY;
        }
        launch(action,folder==null?Collections.emptySet():Collections.singleton(folder),report);return START_NOT_STICKY;
    }
    private void launch(String action,Set<String> folders,boolean report){
        running=action;
        boolean gps="gps".equals(action),full="full".equals(action);
        showResult=report||gps||full;
        feedback=UUID.randomUUID().toString();
        String label=gps?"GPS 检查":full?"全量扫描":"快速刷新";
        if(!gps)setLibraryRunning(true);
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("scan","图库扫描",NotificationManager.IMPORTANCE_LOW));
        status=gps?"正在读取 GPS 有无状态":full?"正在全量扫描图库":"正在快速刷新图库";
        startForeground(18,progressNotice(status),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        MediaScanner task=new MediaScanner(this,AppDatabase.get(this));scanner=task;
        var updates=new TaskFeedback.Updates();
        worker.execute(()->{MediaScanner.Callback callback=new MediaScanner.Callback(){
            public void onProgress(int done,int total){
                String progress=(gps?"GPS 已检查 ":task.phase+" ")+done+" / "+total;
                if(!updates.due(progress))return;
                main.post(()->{
                    if(destroyed||scanner!=task)return;
                    status=progress;
                    TaskFeedback.post(ScanService.this,null,18,progressNotice(status));
                });
            }
            public void onDone(int n){main.post(()->{
                if(destroyed||scanner!=task)return;
                String issue=gps?"":task.metadataIssues();
                String summary=gps?"GPS 检查完成 · 确认 "+n+" 个":label+(issue.isEmpty()?"完成":"")+" · 发现 "+n+" 项媒体";
                String brief=issue.isEmpty()?summary:label+" · "+issue;
                status=gps?summary+"，其他来源保持未知":summary+"\n"+task.metadataSummary();
                sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));
                finishScan(brief,!issue.isEmpty());
            });}
            public void onError(String s){main.post(()->{
                if(destroyed||scanner!=task)return;
                status=task.cancelled?label+"已暂停":label+"失败 · "+s;
                finishScan(status,!task.cancelled);
            });}
        };
            try(var budget=PerformanceBudget.batch(this)){
                if(gps)task.scanGps(callback);else task.scan(full,folders,callback);
            }
        });
    }
    private Notification.Builder notice(String text){
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,"scan").setSmallIcon(android.R.drawable.ic_menu_gallery)
                .setContentTitle("次元相册 · 图库扫描").setContentText(text).setContentIntent(open).setOnlyAlertOnce(true);
    }
    private Notification progressNotice(String text){
        PendingIntent pause=PendingIntent.getService(this,1,new Intent(this,ScanService.class).setAction("pause"),PendingIntent.FLAG_IMMUTABLE);
        return notice(text).setOngoing(true)
                .addAction(new Notification.Action.Builder(null,"暂停",pause).build()).build();
    }
    private void finishScan(String message,boolean failed){
        if(showResult||failed){
            // Repeated automatic scan warnings share one slot. Explicit requests have their own receipt.
            Notification result=notice(message).setAutoCancel(true)
                    .setStyle(new Notification.BigTextStyle().bigText(status)).build();
            // The notification opens the gallery, not a dedicated scan issue page.
            TaskFeedback.result(this,feedback,showResult?feedback:running,19,message,result,failed,null);
        }
        scanner=null;
        if(pendingFull){
            pendingFull=pendingQuick=pendingQuickResult=false;pendingFolders.clear();
            launch("full",Collections.emptySet(),true);
        }else if(pendingQuick){
            pendingQuick=false;
            Set<String> folders=new LinkedHashSet<>(pendingFolders);pendingFolders.clear();
            launch("quick",folders,pendingQuickResult);
            pendingQuickResult=false;
        }else{
            setLibraryRunning(false);
            if(pendingGps){pendingGps=false;launch("gps",Collections.emptySet(),true);}
            else{stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
        }
    }
    @Override public void onTimeout(int startId,int foregroundServiceType){if(scanner!=null)scanner.cancelled=true;stopSelf();}
    @Override public void onDestroy(){if(active==this){active=null;setLibraryRunning(false);}destroyed=true;pendingGps=pendingQuick=pendingFull=false;pendingFolders.clear();if(scanner!=null)scanner.cancelled=true;main.removeCallbacksAndMessages(null);worker.shutdownNow();super.onDestroy();}
}
