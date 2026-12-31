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
import com.animeshelf.app.imagesearch.ImageSearchService;

public final class AssistScanService extends Service {
    private static final String CHANNEL="assist_tag";
    private static final int NOTICE=187;
    public static volatile boolean running,pausing;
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
        if(!AssistEngine.supportsRequest(spec)){Ui.toast(a,"该任务的识别模型已停用");return false;}
        if(running||ImageSearchService.running()||TagInference.benchmarkRunning()){Ui.toast(a,"已有识别或索引任务，请等待或先暂停");return false;}
        Intent intent=new Intent(a,AssistScanService.class).putExtra("spec",spec).putExtra("mirror",mirror);
        if(imported!=null){intent.setData(imported);intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);}
        try{
            a.startForegroundService(intent);
            TaskFeedback.requestNotifications(a);
            return true;
        }catch(RuntimeException error){Ui.toast(a,SidecarManager.message(error));return false;}
    }
    static boolean current(String spec,AutoTagStore.Scan job){
        return running&&job!=null&&job.active()&&job.token.equals(liveToken)&&job.scope.equals(spec);
    }
    static void taskAction(Activity activity,String spec,AutoTagStore.Scan job){
        if(current(spec,job))requestPause(activity);
        else activity.startActivity(new Intent(activity,ModelTasksActivity.class));
    }
    static void requestPause(Context c){
        if(!running)return;pausing=true;
        TagInference model=activeModel;if(model!=null)model.cancel();
        ModelTasks.changed(c,ModelTasks.ASSIST);
    }
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(running)return START_NOT_STICKY;
        String spec=intent==null?null:intent.getStringExtra("spec");
        if(!AssistEngine.supportsRequest(spec)||ImageSearchService.running()||TagInference.benchmarkRunning()){stopSelf(id);return START_NOT_STICKY;}
        NotificationManager manager=getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,"辅助标注",NotificationManager.IMPORTANCE_LOW));
        String token=UUID.randomUUID().toString();liveToken=token;running=true;pausing=false;
        startForeground(NOTICE,notice("正在准备本地识别",true),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        worker.execute(()->scan(token,spec,intent.getData(),intent.getBooleanExtra("mirror",false)));
        return START_NOT_STICKY;
    }
    private Notification notice(String text,boolean active){
        Intent intent=new Intent(this,ModelTasksActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_gallery)
                .setContentTitle("次元相册 · 辅助标注").setContentText(text).setOnlyAlertOnce(true)
                .setOngoing(active).setAutoCancel(!active)
                .setContentIntent(PendingIntent.getActivity(this,NOTICE,intent,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE)).build();
    }
    private final TaskFeedback.Updates updates=new TaskFeedback.Updates();
    private void report(String text){
        if(updates.due(text))TaskFeedback.post(this,null,NOTICE,notice(text,true));
    }
    private static final int BATCH_COMMIT=12;
    private static final int INLINE_HASH_DECODE_MAX_BYTES=20*1024*1024;
    private static final long RACY_MTIME_WINDOW_MS=2_000L;

    private static final class PreparedAssist {
        final Models.MediaItem item;
        final Uri uri;
        final String digest;
        final AssistStore.DigestCache cached;
        final int[] colors;
        final Exception error;
        final boolean poison;

        PreparedAssist(Models.MediaItem item,Uri uri,String digest,AssistStore.DigestCache cached,int[] colors,Exception error,boolean poison){
            this.item=item;this.uri=uri;this.digest=digest;this.cached=cached;this.colors=colors;this.error=error;this.poison=poison;
        }
        static final PreparedAssist POISON=new PreparedAssist(null,null,null,null,null,null,true);
    }

    private void scan(String token,String spec,Uri uri,boolean mirror){
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        AssistEngine engine=AssistEngine.ofRequest(spec);AssistStore store=new AssistStore(AppDatabase.get(this),engine);
        String state="PAUSED",message="已暂停；已识别的图片会保留";
        Coverage coverage=new Coverage();
        ModelTasks tasks=new ModelTasks(store.library);
        java.util.concurrent.atomic.AtomicLong checked=new java.util.concurrent.atomic.AtomicLong(-500L);
        java.util.concurrent.atomic.AtomicBoolean invalid=new java.util.concurrent.atomic.AtomicBoolean();
        BooleanSupplier stopped=()->{
            if(pausing||Thread.currentThread().isInterrupted())return true;
            long now=SystemClock.elapsedRealtime();
            long previous=checked.get();
            if(now-previous>=500&&checked.compareAndSet(previous,now)){
                AutoTagStore.Scan task=store.attempt(token);
                if(task==null||!"RUNNING".equals(task.state))invalid.set(true);
            }
            return invalid.get();
        };
        ScanWakeLock wakeLock=ScanWakeLock.acquire(this,"AssistScan");
        try(var budget=PerformanceBudget.batch(this)){
            store.start(token,spec);ModelTasks.changed(this,ModelTasks.ASSIST);
            String payload=AssistEngine.payload(spec);
            if(payload.startsWith("selection:"))try{SelectionStore.keepForModelTask(this,payload.substring(10));}
                catch(java.io.FileNotFoundException e){throw new java.io.IOException("原来的选图记录已丢失，请从图库重新选择图片",e);}
            if(!AssistModel.install(this,engine,uri,mirror,stopped,p->{if(p%5==0){
                tasks.preparing(token,p);report((uri==null?"正在下载":"正在导入")+"识别模型 · "+p+"%");
            }})||stopped.getAsBoolean())return;
            process(store,spec,token,stopped,coverage,wakeLock);
            if(!stopped.getAsBoolean()){
                state=coverage.state();
                message=coverage.summary();
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();}
        catch(Exception e){if(!pausing){state="ERROR";message=SidecarManager.message(e);}}
        catch(OutOfMemoryError|LinkageError e){state="ERROR";message="此设备未能运行此模型，请释放内存或切换到 Haruka Base 448";}
        finally{
            wakeLock.release();
            if(coverage.started&&("ERROR".equals(state)||"PAUSED".equals(state)))
                message+="\n"+coverage.summary();
            if(!inferenceSummary.isEmpty())message+="\n"+inferenceSummary;
            try{store.finish(token,state,message);}finally{
                String summary=message,feedback=TaskFeedback.modelOutcome("识别",state);
                boolean review=!"DONE".equals(state);
                new Handler(Looper.getMainLooper()).post(()->{
                    liveToken=null;running=false;stopForeground(STOP_FOREGROUND_REMOVE);
                    TaskFeedback.result(this,token,token,NOTICE+1,feedback,notice(feedback+" · "+summary,false),review);
                    ModelTasks.changed(this,ModelTasks.ASSIST);
                    if(coverage.committed>0)sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));
                    stopSelf();
                });
            }
        }
    }

    private boolean canReuseStoredHash(Models.MediaItem item,Uri uri){
        if(item==null||item.hash==null||item.hash.length()!=64||item.size<=0||item.dateModified<=0)return false;
        for(int i=0;i<64;i++){
            char c=item.hash.charAt(i);
            if(!((c>='0'&&c<='9')||(c>='a'&&c<='f')))return false;
        }
        try{
            android.system.StructStat st;
            if("file".equals(uri.getScheme())){
                st=android.system.Os.stat(uri.getPath());
            }else{
                try(ParcelFileDescriptor pfd=getContentResolver().openFileDescriptor(uri,"r")){
                    if(pfd==null)return false;
                    st=android.system.Os.fstat(pfd.getFileDescriptor());
                }
            }
            if(!android.system.OsConstants.S_ISREG(st.st_mode)||st.st_size!=item.size)return false;
            long mtimeMs=st.st_mtim.tv_sec*1000L+st.st_mtim.tv_nsec/1_000_000L;
            boolean mtimeMatches=(mtimeMs==item.dateModified)
                    ||(item.dateModified%1000L==0L&&st.st_mtim.tv_sec*1000L==item.dateModified);
            return mtimeMatches&&Math.abs(System.currentTimeMillis()-mtimeMs)>RACY_MTIME_WINDOW_MS;
        }catch(Exception ignored){return false;}
    }

    private PreparedAssist prepareItem(AssistStore store,Models.MediaItem m,byte[] buffer,
                                       boolean prefetchPixels,BooleanSupplier stop){
        try{
            if(stop.getAsBoolean())return null;
            Uri input=Uri.parse(m.uri);
            String digest;
            byte[] rawBytes=null;
            if(canReuseStoredHash(m,input)){
                digest=m.hash;
            }else{
                int maxInline=(prefetchPixels&&(m.size<=0||m.size<=INLINE_HASH_DECODE_MAX_BYTES))
                        ?INLINE_HASH_DECODE_MAX_BYTES:0;
                StorageAccess.HashedBytes hashed=StorageAccess.readAndHash(this,input,maxInline,stop,buffer);
                if(hashed==null||stop.getAsBoolean())return null;
                digest=hashed.digest();
                rawBytes=hashed.bytes();
            }
            AssistStore.DigestCache hit=store.digestWithCandidate(digest);
            if(hit!=null){
                return new PreparedAssist(m,input,digest,hit,null,null,false);
            }
            int[] colors=null;
            if(prefetchPixels&&!stop.getAsBoolean()){
                colors=AssistModel.decodePixels(this,input,rawBytes);
            }
            return new PreparedAssist(m,input,digest,null,colors,null,false);
        }catch(Exception e){
            return new PreparedAssist(m,Uri.parse(m.uri),null,null,null,e,false);
        }
    }

    static final class Coverage {
        final java.util.concurrent.atomic.AtomicInteger enqueued=new java.util.concurrent.atomic.AtomicInteger();
        int total,cached,taken,committed,failed,verified=-1,available=-1;
        boolean started;
        String issue;
        int interrupted(){return Math.max(0,total-cached-committed-failed);}
        int completed(){return verified<0?cached+committed:Math.min(total,verified);}
        String state(){
            if(issue!=null)return "ERROR";
            int needed=total-cached;
            return failed==0&&committed==needed&&taken==needed&&enqueued.get()==needed
                    &&verified==total&&available==total?"DONE":"PARTIAL";
        }
        String summary(){
            String text="本次新增识别 "+committed+" 张 · 已有 "+cached+" 张 · 失败 "+failed+" 张";
            if(!"DONE".equals(state()))text+=" · 中断或未处理 "+interrupted()+" 张，可重试";
            if(verified>=0&&(verified!=total||available!=total))
                text+="\n当前可用范围已识别 "+verified+" / "+available+" 张";
            if(issue!=null)text+="\n"+issue;
            return text+"\n入队 "+enqueued.get()+" · 取出 "+taken+" · 提交 "+committed;
        }
    }

    private static void flushBatch(AssistStore store,List<AssistStore.CacheEntry> batch,String token,
                                   BooleanSupplier stop,Coverage coverage){
        if(batch.isEmpty()||stop.getAsBoolean())return;
        try{
            boolean[] saved=store.cacheBatch(batch,token);
            if(saved.length!=batch.size())throw new IllegalStateException("识别提交结果不完整");
            int committed=0;
            for(boolean ok:saved)if(ok)committed++;
            coverage.committed+=committed;
            if(committed<saved.length&&!stop.getAsBoolean())coverage.failed+=saved.length-committed;
        }catch(RuntimeException failure){
            coverage.failed+=batch.size();
            coverage.issue="识别结果提交失败";
            throw failure;
        }finally{batch.clear();}
    }

    void process(AssistStore store,String spec,String token,BooleanSupplier stop,
                 Coverage coverage,ScanWakeLock wakeLock)throws Exception{
        String payload=AssistEngine.payload(spec);
        List<Long> ids=payload.startsWith("selection:")?SelectionStore.read(this,payload.substring(10)):null;
        LibraryQuery query=ids==null?ImageScope.task(store.library,new JSONObject(payload).getString("query")):null;
        if(ids!=null)ids=new ArrayList<>(new LinkedHashSet<>(ids));
        int[] known=ids==null?store.counts(query):store.counts(ids);
        int total=coverage.total=known[0],cached=coverage.cached=known[1];
        coverage.started=true;
        android.os.PowerManager power=getSystemService(android.os.PowerManager.class);
        android.app.ActivityManager memory=getSystemService(android.app.ActivityManager.class);
        android.app.ActivityManager.MemoryInfo available=new android.app.ActivityManager.MemoryInfo();
        if(memory!=null)memory.getMemoryInfo(available);
        boolean conserve=available.lowMemory||power!=null&&(power.isPowerSaveMode()
                ||power.getCurrentThermalStatus()>=android.os.PowerManager.THERMAL_STATUS_MODERATE);
        int threads=PerformanceBudget.inferenceThreads(cpuThreads(total-cached,Runtime.getRuntime().availableProcessors(),conserve));
        store.progress(token,cached,0,total);
        long ceiling=ids==null?store.index.ceiling():0,last=0,reportAt=0,lastFlushAt=SystemClock.elapsedRealtime();
        int batchesCommitted=0;
        int maxProducers=conserve?1:Math.min(2,Math.max(1,Runtime.getRuntime().availableProcessors()/4));
        int queueCap=6;
        ExecutorService producers=Executors.newFixedThreadPool(maxProducers,r->{
            Thread t=new Thread(r,"AssistScan-Prefetch");
            t.setDaemon(true);
            return t;
        });
        java.util.concurrent.atomic.AtomicBoolean prefetchPixels=new java.util.concurrent.atomic.AtomicBoolean(false);
        List<AssistStore.CacheEntry> pendingBatch=new ArrayList<>(BATCH_COMMIT);
        TagInference model=null;
        try{
            for(int start=0;!stop.getAsBoolean()&&(ids==null||start<ids.size());start+=BulkMetadataEdit.PAGE){
                List<Models.MediaItem> page=ids==null?store.missing(query,last,ceiling):
                        store.missing(ids.subList(start,Math.min(start+BulkMetadataEdit.PAGE,ids.size())));
                if(ids==null&&page.isEmpty())break;
                if(page.isEmpty())continue;
                last=page.get(page.size()-1).id;
                ArrayBlockingQueue<PreparedAssist> queue=new ArrayBlockingQueue<>(queueCap);
                java.util.concurrent.atomic.AtomicInteger nextIdx=new java.util.concurrent.atomic.AtomicInteger(0);
                PerformanceBudget.refresh(this);
                int producerCount=PerformanceBudget.prepWorkers(maxProducers);
                java.util.concurrent.atomic.AtomicInteger activeProducers=new java.util.concurrent.atomic.AtomicInteger(producerCount);
                int offeredBefore=coverage.enqueued.get();
                List<Future<?>> futures=new ArrayList<>(producerCount);
                for(int w=0;w<producerCount;w++){
                    futures.add(producers.submit(()->{
                        try{
                            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                            byte[] buf=new byte[128*1024];
                            while(!stop.getAsBoolean()&&!Thread.currentThread().isInterrupted()){
                                int idx=nextIdx.getAndIncrement();
                                if(idx>=page.size())break;
                                PerformanceBudget.beforeDecode(this);
                                if(stop.getAsBoolean())break;
                                PreparedAssist prep=prepareItem(store,page.get(idx),buf,prefetchPixels.get(),stop);
                                if(prep==null||stop.getAsBoolean())break;
                                while(!stop.getAsBoolean()){
                                    if(queue.offer(prep,200,TimeUnit.MILLISECONDS)){
                                        coverage.enqueued.incrementAndGet();
                                        break;
                                    }
                                }
                            }
                        }finally{
                            // Never block a failing producer trying to add an end marker to a full queue.
                            if(activeProducers.decrementAndGet()==0)queue.offer(PreparedAssist.POISON);
                        }
                        return null;
                    }));
                }
                try{
                    while(!stop.getAsBoolean()){
                        if(activeProducers.get()==0&&queue.isEmpty())break;
                        PreparedAssist prep=queue.poll(200,TimeUnit.MILLISECONDS);
                        if(prep==null){
                            if(activeProducers.get()==0&&queue.isEmpty())break;
                            continue;
                        }
                        if(prep.poison)break;
                        coverage.taken++;
                        if(!ModelTasks.waitForIdle(this,stop))break;
                        if(prep.error!=null){
                            if(stop.getAsBoolean())break;
                            coverage.failed++;
                            store.progress(token,cached+coverage.committed,coverage.failed,total);
                            continue;
                        }
                        byte[] scores;
                        byte[] candidate;
                        if(prep.cached!=null){
                            scores=prep.cached.scores();
                            candidate=prep.cached.candidate();
                        }else{
                            if(model==null){
                                model=TagInference.open(this,store.engine,threads,total-cached,text->{
                                    tasksMessage(store,token,text);report(text);
                                });
                                activeModel=model;
                            }
                            prefetchPixels.set(model.prefersPrefetchedPixels());
                            TagInference.Result inferred;
                            try{
                                inferred=prep.colors!=null
                                        ?model.inferPrepared(this,prep.colors,prep.uri,stop)
                                        :model.inferResult(this,prep.uri,stop);
                                prefetchPixels.set(model.prefersPrefetchedPixels());
                            }catch(Exception e){
                                if(stop.getAsBoolean())break;
                                coverage.failed++;
                                store.progress(token,cached+coverage.committed,coverage.failed,total);
                                continue;
                            }
                            if(inferred==null||inferred.scores()==null){
                                if(stop.getAsBoolean())break;
                                coverage.failed++;
                                continue;
                            }
                            scores=inferred.scores();
                            candidate=inferred.candidate();
                        }
                        if(!stop.getAsBoolean()){
                            pendingBatch.add(new AssistStore.CacheEntry(prep.item,prep.digest,scores,candidate));
                            long now=SystemClock.elapsedRealtime();
                            if(pendingBatch.size()>=BATCH_COMMIT||now-lastFlushAt>=1000L){
                                flushBatch(store,pendingBatch,token,stop,coverage);
                                lastFlushAt=now;
                                batchesCommitted++;
                                if(batchesCommitted%10==0){
                                    wakeLock.renewIfNeeded();
                                    long cooldown=ScanWakeLock.thermalCooldownMs(this);
                                    if(cooldown>0)ScanWakeLock.sleepInterruptible(cooldown,stop);
                                }
                            }
                            if(now-reportAt>1250){
                                reportAt=now;
                                store.progress(token,cached+coverage.committed,coverage.failed,total);
                                report("已识别 "+(cached+coverage.committed)+" / "+total+" 张");
                            }
                        }
                    }
                    if(!stop.getAsBoolean()){
                        for(Future<?> future:futures){
                            try{future.get();}
                            catch(ExecutionException failure){
                                Throwable cause=failure.getCause();
                                coverage.issue=cause instanceof OutOfMemoryError?"预处理内存不足，请释放内存后重试":
                                        "预处理未完成："+cause.getClass().getSimpleName();
                            }
                        }
                        int offered=coverage.enqueued.get()-offeredBefore;
                        if(offered!=page.size()){
                            coverage.failed+=Math.max(0,Math.min(page.size(),nextIdx.get())-offered);
                            if(coverage.issue==null)coverage.issue="预处理提前结束";
                        }
                    }
                }finally{
                    for(Future<?> f:futures)if(!f.isDone())f.cancel(true);
                    queue.clear();
                }
                if(!pendingBatch.isEmpty()){
                    flushBatch(store,pendingBatch,token,stop,coverage);
                    lastFlushAt=SystemClock.elapsedRealtime();
                }
                if(coverage.issue!=null)break;
            }
            if(!stop.getAsBoolean()){
                int[] finalScope=ids==null?store.counts(query):store.counts(ids);
                coverage.available=finalScope[0];
                coverage.verified=finalScope[1];
                if(model==null&&"DONE".equals(coverage.state())&&total>0)
                    tasksMessage(store,token,"已读取本地识别缓存，无需重新推理");
            }
        }finally{
            producers.shutdownNow();
            activeModel=null;
            try{
                if(!producers.awaitTermination(2,TimeUnit.SECONDS))coverage.issue="预处理已停止接收新任务";
            }catch(InterruptedException stopped){Thread.currentThread().interrupt();}
            try{
                if(model!=null)model.close();
            }finally{
                store.progress(token,coverage.completed(),coverage.failed,total);
            }
        }
    }
    static int cpuThreads(int remaining,int cores,boolean conserve){
        if(conserve||remaining<4||cores<4)return 1;
        return remaining>=16&&cores>=8?4:2;
    }
    private void tasksMessage(AssistStore store,String token,String text){
        inferenceSummary=text;
        new ModelTasks(store.library).note(token,text);ModelTasks.changed(this,ModelTasks.ASSIST);
    }
    @Override public void onTimeout(int startId,int type){requestPause(this);stopSelf(startId);}
    @Override public void onDestroy(){if(running)requestPause(this);worker.shutdownNow();super.onDestroy();}
}
