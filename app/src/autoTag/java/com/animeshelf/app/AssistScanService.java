package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.*;
import org.json.JSONObject;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

public final class AssistScanService extends Service {
    private static final String CHANNEL="assist_tag";
    private static final int NOTICE=187;
    static volatile boolean running,pausing;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    static String selection(String selection){return "selection:"+selection;}
    static String scope(String query,long tag){
        try{return new JSONObject().put("query",query).put("tag",tag).toString();}
        catch(Exception e){throw new IllegalArgumentException(e);}
    }
    static boolean launch(Activity a,String spec,Uri imported,boolean mirror){
        if(running||AutoTagScanService.running){Ui.toast(a,"已有识别或索引任务，请等待或先暂停");return false;}
        Intent intent=new Intent(a,AssistScanService.class).putExtra("spec",spec).putExtra("mirror",mirror);
        if(imported!=null){intent.setData(imported);intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);}
        try{
            a.startForegroundService(intent);Ui.toast(a,"本地识别已启动，可以离开此页");
            if(Build.VERSION.SDK_INT>=33&&a.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED
                    &&!a.getPreferences(0).getBoolean("askedAssistNotice",false)){
                a.getPreferences(0).edit().putBoolean("askedAssistNotice",true).apply();
                a.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},187);
            }
            return true;
        }catch(RuntimeException error){Ui.toast(a,SidecarManager.message(error));return false;}
    }
    static void requestPause(Context c){
        if(!running)return;pausing=true;AutoTagScanService.changed(c);
    }
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(running)return START_NOT_STICKY;
        String spec=intent==null?null:intent.getStringExtra("spec");
        if(spec==null||AutoTagScanService.running){stopSelf(id);return START_NOT_STICKY;}
        NotificationManager manager=getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,"辅助标注",NotificationManager.IMPORTANCE_LOW));
        running=true;pausing=false;
        startForeground(NOTICE,notice(spec,"正在准备本地识别",true),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        worker.execute(()->scan(spec,intent.getData(),intent.getBooleanExtra("mirror",false),id,manager));
        return START_NOT_STICKY;
    }
    private Notification notice(String spec,String text,boolean active){
        Intent intent=new Intent(this,AssistActivity.class);
        if(spec.startsWith("selection:"))intent.putExtra("selection",spec.substring(10));
        else try{
            JSONObject saved=new JSONObject(spec);long tag=saved.getLong("tag");
            intent=new Intent(this,AutoTagActivity.class).putExtra("tag",tag)
                    .putExtra("request",new AutoTagScanService.Request(LibraryQuery.parse(saved.getString("query")),tag,Collections.emptyList()).json());
        }catch(Exception ignored){}
        return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_gallery)
                .setContentTitle("次元相册 · 辅助标注").setContentText(text).setOnlyAlertOnce(true)
                .setOngoing(active).setAutoCancel(!active)
                .setContentIntent(PendingIntent.getActivity(this,NOTICE,intent,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE)).build();
    }
    private void report(NotificationManager nm,String spec,String text,boolean active){
        if(Build.VERSION.SDK_INT<33||checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED)
            nm.notify(active?NOTICE:NOTICE+1,notice(spec,text,active));
    }
    private void scan(String spec,Uri uri,boolean mirror,int id,NotificationManager manager){
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        AssistStore store=new AssistStore(AppDatabase.get(this));
        String token=UUID.randomUUID().toString(),state="PAUSED",message="已暂停；已识别的图片会保留";
        long[] checked={-1000};boolean[] invalid={false};
        BooleanSupplier stopped=()->{
            if(pausing||Thread.currentThread().isInterrupted())return true;
            long now=SystemClock.elapsedRealtime();
            if(now-checked[0]>=500){AutoTagStore.Scan s=store.scan();invalid[0]=s==null||!token.equals(s.token)||!"RUNNING".equals(s.state);checked[0]=now;}
            return invalid[0];
        };
        try{
            store.start(token,spec);AutoTagScanService.changed(this);
            if(!WdModel.install(this,uri,mirror,stopped,p->{if(p%5==0){
                store.progress(token,p,0,0);report(manager,spec,(uri==null?"正在下载":"正在导入")+" WD Tagger · "+p+"%",true);
            }})||stopped.getAsBoolean())return;
            int[] result=process(store,spec,token,stopped,manager);
            if(!stopped.getAsBoolean()){
                state="DONE";message="识别结束 · 新增 "+result[0]+" 张"+(result[1]==0?"":" · "+result[1]+" 张未能处理，可重试");
            }
        }catch(Exception e){if(!pausing){state="ERROR";message=SidecarManager.message(e);}}
        catch(OutOfMemoryError|LinkageError e){state="ERROR";message="此设备未能加载 WD 模型，请释放内存后重试";}
        finally{
            try{store.finish(token,state,message);}finally{
                String summary=message;
                new Handler(Looper.getMainLooper()).post(()->{
                    running=false;stopForeground(STOP_FOREGROUND_REMOVE);report(manager,spec,summary,false);
                    AutoTagScanService.changed(this);stopSelf();
                });
            }
        }
    }
    private int[] process(AssistStore store,String spec,String token,BooleanSupplier stop,NotificationManager manager)throws Exception{
        List<Long> ids=spec.startsWith("selection:")?SelectionStore.read(this,spec.substring(10)):null;
        LibraryQuery query=ids==null?LibraryQuery.parse(new JSONObject(spec).getString("query")):null;
        int total=ids==null?store.counts(query)[0]:ids.size(),done=0,failed=0;
        store.progress(token,0,0,total);
        long ceiling=ids==null?store.index.ceiling():0,last=0,reportAt=0;
        byte[] buffer=new byte[128*1024];WdModel model=null;
        try{
            for(int start=0;!stop.getAsBoolean();start+=48){
                List<Models.MediaItem> page=ids==null?store.missing(query,last,ceiling):start>=ids.size()?Collections.emptyList():
                        store.index.media(ids.subList(start,Math.min(start+48,ids.size())));
                if(ids!=null&&start>=ids.size()||ids==null&&page.isEmpty())break;
                for(Models.MediaItem m:page){
                    last=m.id;if(stop.getAsBoolean())break;
                    if(ids!=null&&store.score(m.id)!=null)continue;
                    if(!AutoTagScanService.waitForIdle(this,stop))break;
                    Uri input=Uri.parse(m.uri);String digest;
                    try{digest=AutoTagModel.digest(this,input,stop,buffer);}
                    catch(Exception e){failed++;continue;}
                    if(digest==null||stop.getAsBoolean())break;
                    byte[] scores=store.digest(digest);
                    if(scores==null){
                        if(model==null)model=new WdModel(this);
                        try{scores=model.infer(this,input);}catch(Exception e){failed++;continue;}
                    }
                    if(!stop.getAsBoolean()&&store.cache(m,digest,scores,token))done++;
                    long now=SystemClock.elapsedRealtime();
                    if(now-reportAt>1250){reportAt=now;store.progress(token,done,failed,total);report(manager,spec,"本次已识别 "+done+" 张",true);}
                    Thread.sleep(20);
                }
            }
        }finally{if(model!=null)model.close();}
        store.progress(token,done,failed,total);return new int[]{done,failed};
    }
    @Override public void onTimeout(int startId,int type){pausing=true;stopSelf(startId);}
    @Override public void onDestroy(){if(running)pausing=true;worker.shutdownNow();super.onDestroy();}
}
