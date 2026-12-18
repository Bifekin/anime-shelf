package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import com.animeshelf.app.imagesearch.ImageSearchService;

/** One low priority scan. Every committed vector can be reused after pause or process death. */
public final class AutoTagScanService extends Service {
    static final String CHANNEL="autotag_scan";
    static final int NOTICE=185;
    public static volatile boolean running, pause;
    static volatile String liveToken;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    static final class Request {
        final LibraryQuery query;
        final long tag;
        final List<Long> examples;
        Request(LibraryQuery query,long tag,List<Long> examples){this.query=query;this.tag=tag;this.examples=examples;}
        String json() {
            try{return new JSONObject().put("query",query.json()).put("tag",tag).put("examples",new JSONArray(examples)).toString();}
            catch(JSONException e){throw new IllegalArgumentException(e);}
        }
        static Request parse(String text)throws JSONException{
            JSONObject json=new JSONObject(text);JSONArray a=json.optJSONArray("examples");List<Long> ids=new ArrayList<>();
            if(a!=null)for(int i=0;i<Math.min(16,a.length());i++)ids.add(a.getLong(i));
            return new Request(LibraryQuery.parse(json.getString("query")),json.getLong("tag"),ids);
        }
    }
    static void start(Activity c,String request,Uri imported,boolean mirror) {
        Intent intent=new Intent(c,AutoTagScanService.class).putExtra("request",request).putExtra("mirror",mirror);
        if(imported!=null){intent.setData(imported);intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);}
        c.startForegroundService(intent);
    }
    public static void changed(Context c){
        changed(c,null);
    }
    public static void changed(Context c,String source){
        Intent intent=new Intent(c.getPackageName()+ModelTasks.CHANGED).setPackage(c.getPackageName());
        if(source!=null)intent.putExtra(ModelTasks.EXTRA_SOURCE,source);
        c.sendBroadcast(intent);
    }
    static void requestPause(Context c){if(running){pause=true;changed(c,ModelTasks.VISUAL_INDEX);}}
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(running)return START_NOT_STICKY;
        String spec=intent==null?null:intent.getStringExtra("request");
        if(spec==null||AssistScanService.running||ImageSearchService.running()){stopSelf(id);return START_NOT_STICKY;}
        NotificationManager manager=getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,"自动补标索引",NotificationManager.IMPORTANCE_LOW));
        String token=UUID.randomUUID().toString();liveToken=token;running=true;pause=false;
        startForeground(NOTICE,notification("正在准备视觉索引",true),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        TaskFeedback.started(this,token,"正在建立视觉索引");
        worker.execute(()->run(token,spec,intent.getData(),intent.getBooleanExtra("mirror",false)));
        return START_NOT_STICKY;
    }
    private Notification notification(String text,boolean ongoing){
        Intent open=new Intent(this,ModelTasksActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent p=PendingIntent.getActivity(this,NOTICE,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_gallery)
                .setContentTitle("次元相册 · 自动补标").setContentText(text).setContentIntent(p)
                .setOnlyAlertOnce(true).setOngoing(ongoing).setAutoCancel(!ongoing).build();
    }
    private void report(String text){
        TaskFeedback.post(this,null,NOTICE,notification(text,true));
    }
    private void run(String token,String spec,Uri imported,boolean mirror){
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        String state="PAUSED",message="已暂停，可继续扫描";
        AutoTagStore store=new AutoTagStore(AppDatabase.get(this));
        ModelTasks tasks=new ModelTasks(store.library);
        long[] lastCheck={-1000};boolean[] invalid={false};
        BooleanSupplier stopped=()->{
            if(pause||Thread.currentThread().isInterrupted())return true;
            long now=SystemClock.elapsedRealtime();
            if(now-lastCheck[0]>=350){
                AutoTagStore.Scan saved=store.attempt(token);invalid[0]=saved==null||!"RUNNING".equals(saved.state);
                lastCheck[0]=now;
            }
            return invalid[0];
        };
        try(var budget=PerformanceBudget.batch(this)){
            store.start(token,spec);changed(this,ModelTasks.VISUAL_INDEX);Request request=Request.parse(spec);
            IntConsumer download=percent->{if(percent%5==0){tasks.preparing(token,percent);report("准备视觉模型 "+percent+"%");}};
            if(!AutoTagModel.install(this,imported,mirror,stopped,download)||stopped.getAsBoolean())return;
            try(AutoTagModel model=new AutoTagModel(this)){
                Stats result=scan(this,store,request,token,stopped,model::embedding,
                        (done,failed,total)->report("已索引 "+done+" 张，失败 "+failed+" 张"));
                if(!stopped.getAsBoolean()){
                    state=result.failed==0?"DONE":"PARTIAL";message="本次新增索引 "+result.done+" 张"+(result.failed==0?"":"，未能处理 "+result.failed+" 张");
                }
            }
        }catch(Exception e){if(!pause){state="ERROR";message=SidecarManager.message(e);}}
        catch(OutOfMemoryError|LinkageError e){state="ERROR";message="设备无法运行视觉识别模型";}
        finally{
            try{store.finish(token,state,message);}finally{
                String summary=message,feedback=TaskFeedback.modelOutcome("视觉索引",state);
                new Handler(Looper.getMainLooper()).post(()->{
                    liveToken=null;running=false;stopForeground(STOP_FOREGROUND_REMOVE);
                    TaskFeedback.finished(this,token,feedback);
                    TaskFeedback.post(this,token,NOTICE+1,notification(feedback+" · "+summary,false));
                    changed(this,ModelTasks.VISUAL_INDEX);stopSelf();
                });
            }
        }
    }
    interface Encode {byte[] run(Context c,Uri uri)throws Exception;}
    interface Progress {void update(int done,int failed,int total);}
    static final class Stats {int done,failed;}
    static Stats scan(Context c,AutoTagStore store,Request request,String token,BooleanSupplier stopped,
                      Encode encoder,Progress progress)throws Exception{
        SmartRule.Sql scope=store.scope(request.query);
        int total=store.counts(request.query)[0];
        Stats stats=new Stats();byte[] buffer=new byte[128*1024];
        store.progress(token,0,0,total);
        long ceiling=store.ceiling(),last=0;
        for(Models.MediaItem image:store.missingExamples(request.tag,request.examples)){
            if(!waitForIdle(c,stopped))break;
            process(c,store,image,token,stopped,encoder,buffer,stats);
        }
        long report=0;
        while(!stopped.getAsBoolean()){
            List<Models.MediaItem> page=store.scanPage(scope,last,ceiling,token);
            if(page.isEmpty())break;
            for(Models.MediaItem image:page){
                if(!waitForIdle(c,stopped))break;
                process(c,store,image,token,stopped,encoder,buffer,stats);last=image.id;
                long now=SystemClock.elapsedRealtime();
                if(now-report>=1200){report=now;store.progress(token,stats.done,stats.failed,total);progress.update(stats.done,stats.failed,total);}
                PerformanceBudget.refresh(c);
                int pause=PerformanceBudget.yieldMillis(true);
                if(pause>0)Thread.sleep(pause);
            }
        }
        store.progress(token,stats.done,stats.failed,total);
        return stats;
    }
    public static boolean waitForIdle(Context c,BooleanSupplier stopped)throws InterruptedException{
        while(!stopped.getAsBoolean()&&(FileJobs.get(c).isWorking()||ScanService.libraryRunning()||MetadataWriteService.busy()))Thread.sleep(200);
        return !stopped.getAsBoolean();
    }
    private static void process(Context c,AutoTagStore store,Models.MediaItem item,String token,BooleanSupplier stopped,Encode encoder,byte[] buffer,Stats stats)throws Exception{
        Uri uri=Uri.parse(item.uri);String digest=null;byte[] vector=null;
        try{
            digest=AutoTagModel.digest(c,uri,stopped,buffer);
            if(digest==null||stopped.getAsBoolean())return;
            vector=store.byDigest(digest);
            if(vector==null)vector=encoder.run(c,uri);
        }catch(InterruptedException e){throw e;}
        catch(Exception e){if(!stopped.getAsBoolean()&&store.cache(item,digest,null,token))stats.failed++;return;}
        if(!stopped.getAsBoolean()&&store.cache(item,digest,vector,token))stats.done++;
    }
    @Override public void onTimeout(int startId,int type){pause=true;stopSelf(startId);}
    @Override public void onDestroy(){pause=true;worker.shutdownNow();super.onDestroy();}
}
