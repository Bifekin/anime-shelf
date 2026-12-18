package com.animeshelf.app;

import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Retains the current picture and its ±2 neighbors in distance-priority order. */
public final class ViewerPreviews implements AutoCloseable {
    final int maxEdge;
    private static final long MAX_PIXELS=1600L*1200L;
    private final boolean lowRam;
    private static final int MIN_CACHE_BYTES=16*1024*1024;
    private static final int MAX_CACHE_BYTES=64*1024*1024;
    private static final Comparator<Runnable> PRIORITY_ORDER=(left,right)->{
        int lp=left instanceof PriorityTask pt?pt.priority:Integer.MAX_VALUE;
        int rp=right instanceof PriorityTask pt?pt.priority:Integer.MAX_VALUE;
        if(lp!=rp)return Integer.compare(lp,rp);
        long ls=left instanceof PriorityTask pt?pt.sequence:Long.MAX_VALUE;
        long rs=right instanceof PriorityTask pt?pt.sequence:Long.MAX_VALUE;
        return Long.compare(ls,rs);
    };

    private static final class PriorityTask extends FutureTask<Void> {
        final int priority;
        final long sequence;
        PriorityTask(Callable<Void> callable,int priority,long sequence){
            super(callable);
            this.priority=priority;
            this.sequence=sequence;
        }
    }

    final Context context;
    final Handler main=new Handler(Looper.getMainLooper());
    final ThreadPoolExecutor worker;
    final int maxCacheBytes;
    private final AtomicLong taskSequence=new AtomicLong();
    private record Request(PriorityTask task,CancellationSignal signal,int priority) {}
    final Map<String,Bitmap> cache=new HashMap<>();
    final Map<String,Request> requests=new HashMap<>();
    volatile Set<String> wanted=Collections.emptySet();
    volatile boolean closed;
    Runnable changed;
    interface Reader{Bitmap read(Models.MediaItem item)throws Exception;}
    java.util.function.Consumer<String> failure=key->{};
    final Reader reader;
    public ViewerPreviews(Context c,Runnable callback){this(c,callback,null);}
    ViewerPreviews(Context c,Runnable callback,Reader source){
        context=c.getApplicationContext();
        changed=callback;
        reader=source;
        var metrics=c.getResources().getDisplayMetrics();
        maxEdge=previewEdge(Math.max(metrics.widthPixels,metrics.heightPixels));
        var manager=context.getSystemService(android.app.ActivityManager.class);
        lowRam=manager!=null&&manager.isLowRamDevice();
        maxCacheBytes=computeCacheBudget(Runtime.getRuntime().maxMemory());
        AtomicInteger seq=new AtomicInteger(1);
        worker=new ThreadPoolExecutor(2,2,30L,TimeUnit.SECONDS,new PriorityBlockingQueue<>(11,PRIORITY_ORDER),runnable->{
            Thread thread=new Thread(runnable,"viewer-preview-"+seq.getAndIncrement());
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY-1);
            return thread;
        });
        worker.allowCoreThreadTimeOut(true);
    }
    static int previewEdge(int screenEdge){return Math.max(1280,Math.min(1600,screenEdge));}
    static int computeCacheBudget(long heap){
        long share=heap/8L;
        return (int)Math.max(MIN_CACHE_BYTES,Math.min(MAX_CACHE_BYTES,share));
    }
    Bitmap decode(Models.MediaItem item,CancellationSignal signal)throws Exception{
        if(signal!=null)signal.throwIfCanceled();
        Uri uri=Uri.parse(item.uri);
        if(item.video)return ThumbnailLoader.get(context).decode(item.uri,640,signal,true,item.coverFrameMs);
        return ImageDecoder.decodeBitmap(TiledDrawable.source(context,uri),(decoder,info,source)->{
            if(signal!=null)signal.throwIfCanceled();
            int w=info.getSize().getWidth(),h=info.getSize().getHeight();
            android.util.Size size=targetSize(w,h,maxEdge,maxCacheBytes);
            decoder.setTargetSize(size.getWidth(),size.getHeight());
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            if(lowRam)decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM);
        });
    }
    static android.util.Size targetSize(int w,int h,int edge,int budget){
        // Reserve three ARGB_8888 previews even at the minimum cache budget.
        long pixelLimit=Math.min(MAX_PIXELS,budget/(3L*4));
        double scale=Math.min(1d,Math.min((double)edge/Math.max(w,h),
                Math.sqrt((double)pixelLimit/((long)w*h))));
        return new android.util.Size(Math.max(1,(int)(w*scale)),Math.max(1,(int)(h*scale)));
    }

    static String key(Models.MediaItem item){return item.uri+"@"+ThumbnailLoader.mediaVersion(item);}
    public Bitmap get(Models.MediaItem item){return item==null?null:cache.get(key(item));}
    public void retain(List<Models.MediaItem> items){
        if(closed)return;
        int limit=PerformanceBudget.previews(items.size());
        if (limit<items.size()) items=items.subList(0,limit);
        Set<String> next=new LinkedHashSet<>();
        for(Models.MediaItem item:items)if(item!=null&&!item.offline)next.add(key(item));
        wanted=Collections.unmodifiableSet(next);
        cache.keySet().retainAll(next);
        boolean cancelledAny=false;
        for(String key:new ArrayList<>(requests.keySet())){
            if(!next.contains(key)){cancel(requests.remove(key));cancelledAny=true;}
        }
        int priority=0;
        for(Models.MediaItem item:items){
            if(item==null||item.offline)continue;
            final int itemPriority=priority++;
            String key=key(item);
            if(cache.containsKey(key))continue;
            Request existing=requests.get(key);
            if(existing!=null){
                // Promote a still-queued lower-priority request when the user swipes closer to it.
                if(existing.priority>itemPriority&&worker.remove(existing.task)){
                    existing.task.cancel(false);
                    existing.signal.cancel();
                    requests.remove(key);
                    cancelledAny=true;
                }else{
                    continue;
                }
            }
            CancellationSignal signal=new CancellationSignal();
            PriorityTask task=new PriorityTask(()->{
                if(closed||signal.isCanceled()||Thread.currentThread().isInterrupted()||!wanted.contains(key))return null;
                Bitmap bitmap=null;
                try{bitmap=reader==null?decode(item,signal):reader.read(item);}catch(Exception|OutOfMemoryError ignored){}
                if(closed||signal.isCanceled()||!wanted.contains(key))return null;
                Bitmap result=bitmap;
                main.post(()->{
                    Request current=requests.get(key);
                    if(closed||current==null||current.signal!=signal)return;
                    requests.remove(key);
                    if(result!=null&&wanted.contains(key)&&fitInCache(key,bitmapBytes(result))){
                        cache.put(key,result);
                        changed.run();
                    }else if(wanted.contains(key))failure.accept(key);
                });
                return null;
            },itemPriority,taskSequence.incrementAndGet());
            requests.put(key,new Request(task,signal,itemPriority));
            try{worker.execute(task);}catch(RejectedExecutionException ignored){requests.remove(key);}
        }
        if(cancelledAny)worker.purge();
    }
    boolean fitInCache(String incomingKey,int incomingBytes){
        cache.keySet().retainAll(wanted);
        if(!wanted.contains(incomingKey)||incomingBytes>maxCacheBytes)return false;
        long total=totalCacheBytes();
        if(total+incomingBytes<=maxCacheBytes)return true;
        List<String> priority=new ArrayList<>(wanted);
        // Late decodes may only displace entries below them in the current window.
        int rank=priority.indexOf(incomingKey);
        long protectedBytes=0;
        for(int i=0;i<rank;i++)protectedBytes+=bitmapBytes(cache.get(priority.get(i)));
        if(protectedBytes+incomingBytes>maxCacheBytes)return false;
        for(int i=priority.size()-1;i>rank&&total+incomingBytes>maxCacheBytes;i--){
            total-=bitmapBytes(cache.remove(priority.get(i)));
        }
        return total+incomingBytes<=maxCacheBytes;
    }
    private long totalCacheBytes(){
        long total=0;
        for(Bitmap bitmap:cache.values())total+=bitmapBytes(bitmap);
        return total;
    }
    private static int bitmapBytes(Bitmap bitmap){
        return bitmap==null?0:Math.max(0,bitmap.getAllocationByteCount());
    }
    private void cancel(Request request){
        if(request==null)return;
        request.task.cancel(true);
        request.signal.cancel();
        worker.remove(request.task);
    }
    public void close(){
        closed=true;
        wanted=Collections.emptySet();
        changed=()->{};
        failure=key->{};
        for(Request request:requests.values())cancel(request);
        requests.clear();
        cache.clear();
        worker.shutdownNow();
        main.removeCallbacksAndMessages(null);
    }
}
