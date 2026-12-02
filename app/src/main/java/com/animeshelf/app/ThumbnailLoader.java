package com.animeshelf.app;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.*;
import android.util.*;
import android.widget.ImageView;
import java.io.*;
import java.lang.ref.WeakReference;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

public final class ThumbnailLoader {
    private static final String FIRST_FRAME_SUFFIX="@first-frame";
    private static final long MIN_DISK_BYTES=256L*1024*1024;
    private static final long MAX_DISK_BYTES=1024L*1024*1024;
    private static final java.util.regex.Pattern LEGACY_CACHE=java.util.regex.Pattern.compile("[0-9a-f]{64}\\.webp(\\.tmp)?");

    static ThumbnailLoader INSTANCE;
    final Context context;
    final LruCache<String,Bitmap> memory;
    final ThreadPoolExecutor workers;
    final ThreadPoolExecutor diskWorkers;
    final ThreadPoolExecutor videoWorkers;
    final Handler main=new Handler(Looper.getMainLooper());
    final Map<String,Request> requests=new HashMap<>();
    final File disk;
    final long maxDiskBytes;
    final Object diskLock=new Object();
    final LinkedHashMap<String,Long> diskIndex=new LinkedHashMap<>(256,0.75f,true);
    final Map<String,Set<String>> prefixIndex=new HashMap<>();
    long diskBytes;
    long lastKnownDiskMod;
    boolean diskIndexed;
    boolean hasLegacyFiles;
    int writes;

    public static synchronized ThumbnailLoader get(Context c){
        Context app=c.getApplicationContext();
        if(INSTANCE==null||INSTANCE.context!=app){
            if(INSTANCE!=null)INSTANCE.shutdownPools();
            INSTANCE=new ThumbnailLoader(app);
        }
        return INSTANCE;
    }

    private ThumbnailLoader(Context c){
        context=c;
        disk=new File(c.getCacheDir(),"thumbnails-v2");
        disk.mkdirs();
        maxDiskBytes=computeDiskCap(disk);
        long maxHeap=Runtime.getRuntime().maxMemory();
        int memCap=(int)Math.min(96L*1024*1024,Math.max(32L*1024*1024,maxHeap/6));
        memory=new LruCache<String,Bitmap>(memCap){
            @Override protected int sizeOf(String k,Bitmap b){return b.getAllocationByteCount();}
        };
        int cpus=Math.max(2,Runtime.getRuntime().availableProcessors());
        int decodeThreads=Math.max(3,Math.min(6,cpus-2));
        workers=newBoundedPool(decodeThreads,128);
        diskWorkers=newBoundedPool(Math.min(4,Math.max(2,cpus/2)),128);
        videoWorkers=newBoundedPool(1,64);
        diskWorkers.execute(this::buildDiskIndex);
    }

    private ThreadPoolExecutor newBoundedPool(int threads,int queueCapacity){
        ThreadPoolExecutor pool=new ThreadPoolExecutor(threads,threads,20,TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity),(task,executor)->{
            Runnable old=executor.getQueue().poll();
            if(old instanceof Request){
                synchronized(requests){requests.remove(((Request)old).key);}
            }else if(old instanceof DiskProbe){
                synchronized(requests){requests.remove(((DiskProbe)old).request.key);}
            }
            if(!executor.isShutdown())executor.execute(task);
        });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private void shutdownPools(){
        workers.shutdownNow();
        diskWorkers.shutdownNow();
        videoWorkers.shutdownNow();
    }

    private static long computeDiskCap(File dir){
        try{
            long usable=dir.getUsableSpace();
            if(usable<=0)return MIN_DISK_BYTES;
            return Math.max(MIN_DISK_BYTES,Math.min(MAX_DISK_BYTES,usable/20));
        }catch(Exception ignored){
            return MIN_DISK_BYTES;
        }
    }

    private void buildDiskIndex(){
        File[] files=disk.listFiles();
        synchronized(diskLock){
            if(diskIndexed)return;
            if(files!=null){
                Arrays.sort(files,Comparator.comparingLong(File::lastModified));
                for(File f:files){
                    if(!f.isFile())continue;
                    String name=f.getName();
                    if(name.endsWith(".tmp")){f.delete();continue;}
                    long len=f.length();
                    if(isLegacyName(name))hasLegacyFiles=true;
                    indexEntryLocked(name,len);
                }
            }
            diskIndexed=true;
            evictDiskLocked();
            lastKnownDiskMod=disk.lastModified();
        }
    }

    private static boolean isLegacyName(String name){
        return (name.length()==69||name.length()==73)&&LEGACY_CACHE.matcher(name).matches();
    }

    private void indexEntryLocked(String name,long len){
        Long prev=diskIndex.put(name,len);
        if(prev!=null)diskBytes-=prev;
        diskBytes+=len;
        if(name.length()>=65){
            prefixIndex.computeIfAbsent(name.substring(0,65),k->new HashSet<>()).add(name);
        }
    }

    private void removeEntryLocked(String name){
        Long prev=diskIndex.remove(name);
        if(prev!=null)diskBytes-=prev;
        if(name.length()>=65){
            String p=name.substring(0,65);
            Set<String> set=prefixIndex.get(p);
            if(set!=null){
                set.remove(name);
                if(set.isEmpty())prefixIndex.remove(p);
            }
        }
    }

    private void touchDisk(String name,long len){
        synchronized(diskLock){
            Long prev=diskIndex.get(name);
            if(prev==null)indexEntryLocked(name,len);
            else if(prev!=len){
                diskIndex.put(name,len);
                diskBytes+=len-prev;
            }
        }
    }

    private void evictDiskLocked(){
        if(diskBytes<=maxDiskBytes)return;
        Iterator<Map.Entry<String,Long>> it=diskIndex.entrySet().iterator();
        while(diskBytes>maxDiskBytes&&it.hasNext()){
            Map.Entry<String,Long> entry=it.next();
            String name=entry.getKey();
            long len=entry.getValue();
            File f=new File(disk,name);
            if(!f.exists()||f.delete()){
                it.remove();
                diskBytes-=len;
                if(name.length()>=65){
                    String p=name.substring(0,65);
                    Set<String> set=prefixIndex.get(p);
                    if(set!=null){
                        set.remove(name);
                        if(set.isEmpty())prefixIndex.remove(p);
                    }
                }
            }
        }
    }

    public void load(Models.MediaItem m,ImageView view,int size){
        enqueue(m.uri,m.video,view,size,m.dateModified+":"+m.size);
    }

    public Bitmap peek(Models.MediaItem m,int size){
        return memory.get(key(m.uri,size,m.dateModified+":"+m.size,m.video));
    }

    public void prefetch(Models.MediaItem m,int size){
        if(m==null||m.offline||m.uri==null||size<=0)return;
        if(diskWorkers.isShutdown()||workers.isShutdown())return;
        if(diskWorkers.getQueue().size()>64||workers.getQueue().size()>48)return;
        String version=m.dateModified+":"+m.size;
        String key=key(m.uri,size,version,m.video);
        synchronized(requests){
            Bitmap cached=memory.get(key);
            if(cached!=null&&!cached.isRecycled())return;
            if(requests.containsKey(key))return;
            Request r=new Request(key,m.uri,size,m.video,true);
            requests.put(key,r);
            dispatch(r);
        }
    }

    public void prefetchRange(List<Models.MediaItem> items,int start,int end,int size){
        if(items==null||items.isEmpty()||size<=0)return;
        int from=Math.max(0,start);
        int to=Math.min(items.size(),Math.min(end,from+18));
        for(int i=from;i<to;i++){
            if(diskWorkers.getQueue().size()>64||workers.getQueue().size()>48)break;
            prefetch(items.get(i),size);
        }
    }

    public void loadUri(String uri,boolean video,ImageView view,int size){
        enqueue(uri,video,view,size,"");
    }

    private void enqueue(String uri,boolean video,ImageView view,int size,String version){
        if(uri==null||view==null)return;
        String key=key(uri,size,version,video);
        synchronized(requests){
            Object previous=view.getTag();
            if(previous instanceof String&&!key.equals(previous)){
                Request old=requests.get(previous);
                if(old!=null){
                    old.views.removeIf(ref->ref.get()==null||ref.get()==view);
                    if(!old.prefetch&&old.views.isEmpty()){
                        old.cancel.cancel();
                        workers.remove(old);
                        videoWorkers.remove(old);
                        if(old.probe!=null)diskWorkers.remove(old.probe);
                        requests.remove(previous);
                    }
                }
            }
            view.setTag(key);
            Bitmap cached=memory.get(key);
            if(cached!=null&&!cached.isRecycled()){
                view.setImageBitmap(cached);
                return;
            }
            view.setImageDrawable(new ColorDrawable(view.getContext().getColor(R.color.media_placeholder)));
            Request r=requests.get(key);
            if(r==null){
                r=new Request(key,uri,size,video,false);
                requests.put(key,r);
                r.views.add(new WeakReference<>(view));
                dispatch(r);
            }else{
                r.prefetch=false;
                boolean has=false;
                for(WeakReference<ImageView> ref:r.views)if(ref.get()==view){has=true;break;}
                if(!has)r.views.add(new WeakReference<>(view));
            }
        }
    }

    private void dispatch(Request r){
        try{
            if(!diskWorkers.isShutdown()){
                DiskProbe probe=new DiskProbe(r);
                r.probe=probe;
                diskWorkers.execute(probe);
            }else if(!workers.isShutdown()){
                workers.execute(r);
            }
        }catch(RejectedExecutionException ignored){
            synchronized(requests){if(requests.get(r.key)==r)requests.remove(r.key);}
        }
    }

    final class DiskProbe implements Runnable {
        final Request request;
        DiskProbe(Request r){request=r;}
        @Override public void run(){
            if(request.cancel.isCanceled()){request.deliver(null);return;}
            Bitmap bitmap=null;
            try{
                String name=cacheName(request.uri,request.key);
                File file=new File(disk,name);
                if(file.isFile()){
                    bitmap=decodeCachedFile(file);
                    if(bitmap!=null)touchDisk(name,file.length());
                }
            }catch(Exception|OutOfMemoryError ignored){}
            if(bitmap!=null){
                synchronized(requests){
                    if(!request.cancel.isCanceled()&&requests.get(request.key)==request)memory.put(request.key,bitmap);
                }
                request.deliver(bitmap);
                return;
            }
            if(request.cancel.isCanceled()){request.deliver(null);return;}
            try{
                ThreadPoolExecutor target=request.video&&!videoWorkers.isShutdown()?videoWorkers:workers;
                if(!target.isShutdown())target.execute(request);
                else request.deliver(null);
            }catch(RejectedExecutionException ignored){
                request.deliver(null);
            }
        }
    }

    private static Bitmap decodeCachedFile(File file){
        return BitmapFactory.decodeFile(file.getAbsolutePath());
    }

    class Request implements Runnable {
        final String key,uri;
        final int size;
        final CancellationSignal cancel=new CancellationSignal();
        final List<WeakReference<ImageView>> views=new ArrayList<>();
        final boolean video;
        volatile boolean prefetch;
        volatile DiskProbe probe;
        Request(String k,String u,int s){this(k,u,s,false,false);}
        Request(String k,String u,int s,boolean v){this(k,u,s,v,false);}
        Request(String k,String u,int s,boolean v,boolean p){key=k;uri=u;size=s;video=v;prefetch=p;}
        @Override public void run(){
            Bitmap bitmap=null;
            try{
                String name=cacheName(uri,key);
                File file=new File(disk,name);
                if(file.isFile()){
                    bitmap=decodeCachedFile(file);
                    if(bitmap!=null)touchDisk(name,file.length());
                }
                if(bitmap==null&&!cancel.isCanceled()){
                    bitmap=decode(uri,size,cancel,video);
                    if(bitmap!=null&&!cancel.isCanceled()){
                        try{writeDisk(this,bitmap,file);}catch(Exception ignored){}
                    }
                }
                synchronized(requests){
                    if(bitmap!=null&&!cancel.isCanceled()&&requests.get(key)==this)memory.put(key,bitmap);
                }
            }catch(Exception|OutOfMemoryError ignored){}
            deliver(bitmap);
        }

        void deliver(final Bitmap result){
            main.post(()->{
                synchronized(requests){
                    if(requests.get(key)!=this)return;
                    requests.remove(key);
                    if(result==null||result.isRecycled()||cancel.isCanceled())return;
                    for(WeakReference<ImageView> ref:views){
                        ImageView view=ref.get();
                        if(view!=null&&key.equals(view.getTag()))view.setImageBitmap(result);
                    }
                }
            });
        }
    }

    static String key(String uri,int size,String version,boolean video){
        return uri+"@"+size+"@"+version+(video?FIRST_FRAME_SUFFIX:"");
    }

    static String cacheName(String uri,String key)throws Exception{
        return StorageAccess.hash(uri.getBytes(java.nio.charset.StandardCharsets.UTF_8))+"-"
                +StorageAccess.hash(key.getBytes(java.nio.charset.StandardCharsets.UTF_8))+".webp";
    }

    private Bitmap firstVideoFrame(Uri uri,int size,CancellationSignal cancel)throws Exception{
        cancel.throwIfCanceled();
        try(android.media.MediaMetadataRetriever reader=new android.media.MediaMetadataRetriever()){
            reader.setDataSource(context,uri);
            Bitmap first=reader.getScaledFrameAtTime(0L,android.media.MediaMetadataRetriever.OPTION_CLOSEST,size,size);
            return first!=null?first:reader.getScaledFrameAtTime(0L,android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,size,size);
        }
    }

    Bitmap decode(String value,int size,CancellationSignal cancel,boolean video)throws Exception{
        Uri uri=Uri.parse(value);
        if(video)return firstVideoFrame(uri,size,cancel);
        try{
            Bitmap bitmap=context.getContentResolver().loadThumbnail(uri,new Size(size,size),cancel);
            if(bitmap!=null)return bitmap;
        }catch(Exception ignored){}
        cancel.throwIfCanceled();
        try{
            String mime="file".equals(uri.getScheme())?android.webkit.MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(NaturalNames.extension(uri.getLastPathSegment())):context.getContentResolver().getType(uri);
            if(mime!=null&&mime.startsWith("video/"))video=true;
        }catch(RuntimeException ignored){}
        if(video)return firstVideoFrame(uri,size,cancel);
        ImageDecoder.Source source="file".equals(uri.getScheme())
                ?ImageDecoder.createSource(new File(uri.getPath())):ImageDecoder.createSource(context.getContentResolver(),uri);
        return ImageDecoder.decodeBitmap(source,(decoder,info,ignored)->{
            int w=info.getSize().getWidth(),h=info.getSize().getHeight();
            float ratio=Math.min(1f,(float)size/Math.max(w,h));
            decoder.setTargetSize(Math.max(1,Math.round(w*ratio)),Math.max(1,Math.round(h*ratio)));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
    }

    @SuppressWarnings("deprecation")
    private static Bitmap.CompressFormat webpFormat(){
        return Build.VERSION.SDK_INT>=30?Bitmap.CompressFormat.WEBP_LOSSY:Bitmap.CompressFormat.WEBP;
    }

    void writeDisk(Request request,Bitmap bitmap,File file)throws IOException{
        synchronized(diskLock){
            if(request.cancel.isCanceled())return;
            File temp=new File(disk,file.getName()+".tmp");
            try{
                try(FileOutputStream out=new FileOutputStream(temp)){
                    if(!bitmap.compress(webpFormat(),80,out))throw new IOException("缩略图编码失败");
                }
                if(request.cancel.isCanceled())return;
                Files.move(temp.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING);
                long len=file.length();
                indexEntryLocked(file.getName(),len);
                writes++;
                if(diskBytes>maxDiskBytes)evictDiskLocked();
                lastKnownDiskMod=disk.lastModified();
            }finally{
                if(temp.exists())temp.delete();
            }
        }
    }

    void trimDisk(){
        synchronized(diskLock){
            if(!diskIndexed){
                File[] files=disk.listFiles();
                if(files!=null){
                    Arrays.sort(files,Comparator.comparingLong(File::lastModified));
                    for(File f:files){
                        if(f.isFile()&&!f.getName().endsWith(".tmp"))indexEntryLocked(f.getName(),f.length());
                    }
                }
                diskIndexed=true;
            }
            evictDiskLocked();
        }
    }

    public void clearMemory(){memory.evictAll();}

    public void clearDisk(){
        diskWorkers.execute(()->{
            synchronized(diskLock){
                File[] files=disk.listFiles();
                if(files!=null)for(File f:files)f.delete();
                diskIndex.clear();
                prefixIndex.clear();
                diskBytes=0;
                hasLegacyFiles=false;
                diskIndexed=true;
            }
        });
    }

    public static void trim(){
        if(INSTANCE!=null)INSTANCE.clearMemory();
    }

    public static void trim(int level){
        ThumbnailLoader loader=INSTANCE;
        if(loader==null)return;
        if(level>=ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
                ||(level>=ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW&&level<ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)){
            loader.clearMemory();
        }else if(level>=ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN){
            loader.memory.trimToSize(Math.max(1,loader.memory.maxSize()/2));
        }
    }

    static void invalidate(Context context,Collection<String> uris)throws Exception{
        ThumbnailLoader loader=get(context);
        Set<String> prefixes=new HashSet<>();
        Set<String> targets=new HashSet<>(uris);
        for(String uri:uris)prefixes.add(StorageAccess.hash(uri.getBytes(java.nio.charset.StandardCharsets.UTF_8))+"-");
        synchronized(loader.requests){
            Iterator<Request> pending=loader.requests.values().iterator();
            while(pending.hasNext()){
                Request request=pending.next();
                if(targets.contains(request.uri)){
                    request.cancel.cancel();
                    loader.workers.remove(request);
                    loader.videoWorkers.remove(request);
                    if(request.probe!=null)loader.diskWorkers.remove(request.probe);
                    pending.remove();
                }
            }
            for(String key:loader.memory.snapshot().keySet()){
                int end=key.endsWith(FIRST_FRAME_SUFFIX)?key.length()-FIRST_FRAME_SUFFIX.length():key.length();
                int last=key.lastIndexOf('@',end-1);
                int separator=last>0?key.lastIndexOf('@',last-1):-1;
                if(separator>=0&&targets.contains(key.substring(0,separator)))loader.memory.remove(key);
            }
        }
        synchronized(loader.diskLock){
            File[] cached=loader.disk.listFiles();
            if(cached!=null)for(File file:cached){
                String name=file.getName();
                boolean remove=isLegacyName(name);
                if(name.length()>=65&&prefixes.contains(name.substring(0,65)))remove=true;
                if(remove){
                    if(file.exists()&&!file.delete())throw new IOException("图片已移除，但缩略图缓存尚未清理，请重试");
                    loader.removeEntryLocked(name);
                }
            }
            loader.hasLegacyFiles=false;
            loader.lastKnownDiskMod=loader.disk.lastModified();
        }
    }
}
