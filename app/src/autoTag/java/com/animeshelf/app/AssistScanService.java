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
    static volatile String liveToken;
    private static volatile TagInference activeModel;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private String inferenceSummary="";
    static String selection(String selection){return "selection:"+selection;}
    static String scope(String query,long tag){
        try{return new JSONObject().put("query",query).put("tag",tag).toString();}
        catch(Exception e){throw new IllegalArgumentException(e);}
    }
    static boolean launch(Activity a,String spec,Uri imported,boolean mirror){
        if(running||AutoTagScanService.running||ImageSearchService.running()){Ui.toast(a,"已有识别或索引任务，请等待或先暂停");return false;}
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
        if(!running)return;pausing=true;
        TagInference model=activeModel;if(model!=null)model.cancel();
        AutoTagScanService.changed(c);
    }
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(running)return START_NOT_STICKY;
        String spec=intent==null?null:intent.getStringExtra("spec");
        if(spec==null||AutoTagScanService.running||ImageSearchService.running()){stopSelf(id);return START_NOT_STICKY;}
        NotificationManager manager=getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,"辅助标注",NotificationManager.IMPORTANCE_LOW));
        String token=UUID.randomUUID().toString();liveToken=token;running=true;pausing=false;
        startForeground(NOTICE,notice(spec,"正在准备本地识别",true),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        worker.execute(()->scan(token,spec,intent.getData(),intent.getBooleanExtra("mirror",false),manager));
        return START_NOT_STICKY;
    }
    private Notification notice(String spec,String text,boolean active){
        Intent intent=new Intent(this,ModelTasksActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_gallery)
                .setContentTitle("次元相册 · 辅助标注").setContentText(text).setOnlyAlertOnce(true)
                .setOngoing(active).setAutoCancel(!active)
                .setContentIntent(PendingIntent.getActivity(this,NOTICE,intent,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE)).build();
    }
    private void report(NotificationManager nm,String spec,String text,boolean active){
        if(Build.VERSION.SDK_INT<33||checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED)
            nm.notify(active?NOTICE:NOTICE+1,notice(spec,text,active));
    }
    private void scan(String token,String spec,Uri uri,boolean mirror,NotificationManager manager){
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        AssistEngine engine=AssistEngine.ofRequest(spec);AssistStore store=new AssistStore(AppDatabase.get(this),engine);
        String state="PAUSED",message="已暂停；已识别的图片会保留";
        boolean[] newScores={false};
        ModelTasks tasks=new ModelTasks(store.library);
        long[] checked={-1000};boolean[] invalid={false};
        BooleanSupplier stopped=()->{
            if(pausing||Thread.currentThread().isInterrupted())return true;
            long now=SystemClock.elapsedRealtime();
            if(now-checked[0]>=500){AutoTagStore.Scan s=store.attempt(token);invalid[0]=s==null||!"RUNNING".equals(s.state);checked[0]=now;}
            return invalid[0];
        };
        try{
            store.start(token,spec);AutoTagScanService.changed(this);
            String payload=AssistEngine.payload(spec);
            if(payload.startsWith("selection:"))try{SelectionStore.keepForModelTask(this,payload.substring(10));}
                catch(java.io.FileNotFoundException e){throw new java.io.IOException("原来的选图记录已丢失，请从图库重新选择图片",e);}
            if(!AssistModel.install(this,engine,uri,mirror,stopped,p->{if(p%5==0){
                tasks.preparing(token,p);report(manager,spec,(uri==null?"正在下载":"正在导入")+"识别模型 · "+p+"%",true);
            }})||stopped.getAsBoolean())return;
            int[] result=process(store,spec,token,stopped,manager,newScores);
            if(!stopped.getAsBoolean()){
                state=result[1]==0?"DONE":"PARTIAL";message="本次新增识别 "+result[0]+" 张"+(result[1]==0?"":" · "+result[1]+" 张未能处理，可重试");
            }
        }catch(Exception e){if(!pausing){state="ERROR";message=SidecarManager.message(e);}}
        catch(OutOfMemoryError|LinkageError e){state="ERROR";message="此设备未能运行此模型，请释放内存或切换到 Haruka Base 448";}
        finally{
            if(!inferenceSummary.isEmpty())message+="\n"+inferenceSummary;
            try{store.finish(token,state,message);}finally{
                String summary=message;
                new Handler(Looper.getMainLooper()).post(()->{
                    liveToken=null;running=false;stopForeground(STOP_FOREGROUND_REMOVE);report(manager,spec,summary,false);
                    AutoTagScanService.changed(this);
                    if(newScores[0])sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));
                    stopSelf();
                });
            }
        }
    }
    private int[] process(AssistStore store,String spec,String token,BooleanSupplier stop,NotificationManager manager,boolean[] newScores)throws Exception{
        String payload=AssistEngine.payload(spec);
        List<Long> ids=payload.startsWith("selection:")?SelectionStore.read(this,payload.substring(10)):null;
        LibraryQuery query=ids==null?LibraryQuery.parse(new JSONObject(payload).getString("query")):null;
        if(ids!=null)ids=new ArrayList<>(new LinkedHashSet<>(ids));
        int[] known=ids==null?store.counts(query):store.counts(ids);
        int total=known[0],cached=known[1],done=0,failed=0;
        android.os.PowerManager power=getSystemService(android.os.PowerManager.class);
        android.app.ActivityManager memory=getSystemService(android.app.ActivityManager.class);
        android.app.ActivityManager.MemoryInfo available=new android.app.ActivityManager.MemoryInfo();
        if(memory!=null)memory.getMemoryInfo(available);
        boolean conserve=available.lowMemory||power!=null&&(power.isPowerSaveMode()
                ||power.getCurrentThermalStatus()>=android.os.PowerManager.THERMAL_STATUS_MODERATE);
        int threads=cpuThreads(total-cached,Runtime.getRuntime().availableProcessors(),conserve);
        store.progress(token,cached,0,total);
        long ceiling=ids==null?store.index.ceiling():0,last=0,reportAt=0;
        byte[] buffer=new byte[128*1024];TagInference model=null;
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
                    catch(Exception e){if(stop.getAsBoolean())break;store.progress(token,cached+done,++failed,total);continue;}
                    if(digest==null||stop.getAsBoolean())break;
                    byte[] scores=store.digest(digest);
                    if(scores==null){
                        if(model==null){model=TagInference.open(this,store.engine,threads,total-cached,text->{
                            tasksMessage(store,token,text);report(manager,spec,text,true);
                        });activeModel=model;}
                        try{scores=model.infer(this,input,stop);}catch(Exception e){if(stop.getAsBoolean())break;store.progress(token,cached+done,++failed,total);continue;}
                    }
                    if(scores==null)break;
                    if(!stop.getAsBoolean()){
                        if(store.cache(m,digest,scores,token)){done++;newScores[0]=true;}
                        else if(!stop.getAsBoolean())failed++;
                    }
                    long now=SystemClock.elapsedRealtime();
                    if(now-reportAt>1250){reportAt=now;store.progress(token,cached+done,failed,total);report(manager,spec,"已识别 "+(cached+done)+" / "+total+" 张",true);}
                    Thread.sleep(20);
                }
            }
        }finally{activeModel=null;if(model!=null)model.close();}
        if(model==null&&failed==0&&cached+done>0&&!stop.getAsBoolean())tasksMessage(store,token,"已读取本地识别缓存，无需重新推理");
        store.progress(token,cached+done,failed,total);return new int[]{done,failed};
    }
    static int cpuThreads(int remaining,int cores,boolean conserve){
        if(conserve||remaining<4||cores<4)return 1;
        return remaining>=16&&cores>=8?4:2;
    }
    private void tasksMessage(AssistStore store,String token,String text){
        inferenceSummary=text;
        new ModelTasks(store.library).note(token,text);AutoTagScanService.changed(this);
    }
    @Override public void onTimeout(int startId,int type){requestPause(this);stopSelf(startId);}
    @Override public void onDestroy(){if(running)requestPause(this);worker.shutdownNow();super.onDestroy();}
}
