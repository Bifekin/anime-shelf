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
    private static final int[] RELOCATION_BUCKETS = {200, 320, 512};
    private static final long MIN_DISK_BYTES=256L*1024*1024;
    private static final long MAX_DISK_BYTES=1024L*1024*1024;
    private static final java.util.regex.Pattern LEGACY_CACHE=java.util.regex.Pattern.compile("[0-9a-f]{64}\\.webp(\\.tmp)?");
    private static final java.util.concurrent.atomic.AtomicLong TEMP_SEQ=new java.util.concurrent.atomic.AtomicLong();
    private static final Set<File> activeTemps=new HashSet<>();
    private static final java.util.concurrent.atomic.AtomicLong TASK_SEQ=new java.util.concurrent.atomic.AtomicLong();
    private int cachedPlaceholderColor;
    private ColorDrawable cachedPlaceholderDrawable;

    private static final int MAX_DELIVERIES_PER_FRAME=4;
    // Opaque WebP names only. A genuinely dark clip must not be re-extracted on every scroll.
    private final LruCache<String,Boolean> checkedPosters=new LruCache<>(512);
    static ThumbnailLoader INSTANCE;
    final Context context;
    final LruCache<String,Bitmap> memory;
    public final ThumbnailDetails details;
    private final Map<String, UriMove> movingCache = new LinkedHashMap<>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, UriMove> entry) {
            return size() > 2048;
        }
    };
    final ThreadPoolExecutor workers;
    final ThreadPoolExecutor diskWorkers;
    final ThreadPoolExecutor diskWriteWorkers;
    final ThreadPoolExecutor videoWorkers;
    volatile long diskEpoch;
    final Handler main=new Handler(Looper.getMainLooper());
    final Map<String,Request> requests=new HashMap<>();
    // Guarded by requests. Keep FIFO order, with O(1) removal when a tile is rebound.
    final LinkedHashMap<Request,Bitmap> pendingDeliveries=new LinkedHashMap<>();
    boolean deliveryDrainScheduled;
    private final Runnable drainDeliveries=this::drainDeliveryQueue;
    final File disk;
    final long maxDiskBytes;
    final Object diskLock=new Object();
    final LinkedHashMap<String,Long> diskIndex=new LinkedHashMap<>(256,0.75f,true);
    final Map<String,Set<String>> prefixIndex=new HashMap<>();
    final Set<String> legacyFiles=new HashSet<>();
    final java.util.concurrent.atomic.AtomicInteger directoryScanCount=new java.util.concurrent.atomic.AtomicInteger();
    long diskBytes;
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
        details=new ThumbnailDetails(this);
        int cpus=Math.max(2,Runtime.getRuntime().availableProcessors());
        int decodeThreads=Math.max(3,Math.min(6,cpus-2));
        workers=newBoundedPool(decodeThreads,128,"AnimeShelf-ThumbDecode");
        diskWorkers=newBoundedPool(Math.min(4,Math.max(2,cpus/2)),128,"AnimeShelf-ThumbDisk");
        diskWriteWorkers=new ThreadPoolExecutor(
                1,1,20,TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(128),
                r->{
                    Thread t=new Thread(()->{
                        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                        r.run();
                    },"AnimeShelf-ThumbDiskWrite");
                    t.setPriority(Thread.MIN_PRIORITY);
                    return t;
                },
                new ThreadPoolExecutor.DiscardOldestPolicy());
        diskWriteWorkers.allowCoreThreadTimeOut(true);
        videoWorkers=newBoundedPool(1,64,"AnimeShelf-ThumbVideo");
        diskWorkers.execute(this::buildDiskIndex);
    }

    static int taskPriority(Runnable r){
        if(r instanceof DiskProbe)return ((DiskProbe)r).request.prefetch?1:2;
        if(r instanceof Request)return ((Request)r).prefetch?1:2;
        return 3; // maintenance / index build tasks
    }

    static long taskSequence(Runnable r){
        if(r instanceof DiskProbe)return ((DiskProbe)r).request.seq;
        if(r instanceof Request)return ((Request)r).seq;
        return Long.MAX_VALUE;
    }

    static final Comparator<Runnable> TASK_ORDER=(a,b)->{
        int pa=taskPriority(a),pb=taskPriority(b);
        if(pa!=pb)return Integer.compare(pb,pa); // higher priority first: maintenance(3) > visible(2) > prefetch(1)
        return Long.compare(taskSequence(b),taskSequence(a)); // LIFO: newest first within same priority
    };

    private void dropQueuedTask(Runnable dropped){
        Request req=dropped instanceof Request r?r:dropped instanceof DiskProbe p?p.request:null;
        if(req==null||req.retryVisibleVideo())return;
        req.cancel.cancel();
        synchronized(requests){requests.remove(req.key,req);}
    }

    ThreadPoolExecutor newBoundedPool(int threads,int queueCapacity){
        return newBoundedPool(threads,queueCapacity,"AnimeShelf-Thumb");
    }

    ThreadPoolExecutor newBoundedPool(int threads,int queueCapacity,String namePrefix){
        PriorityBlockingQueue<Runnable> queue=new PriorityBlockingQueue<>(Math.max(16,queueCapacity),TASK_ORDER);
        java.util.concurrent.atomic.AtomicInteger threadSeq=new java.util.concurrent.atomic.AtomicInteger(1);
        ThreadFactory factory=r->new Thread(()->{
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            r.run();
        },namePrefix+"-"+threadSeq.getAndIncrement());
        ThreadPoolExecutor pool=new ThreadPoolExecutor(threads,threads,20,TimeUnit.SECONDS,queue,factory){
            @Override public void execute(Runnable command){
                if(command==null)return;
                if(getQueue().size()>=queueCapacity){
                    int incomingPriority=taskPriority(command);
                    if(incomingPriority<=1){
                        // Queue is full: reject low-priority prefetch rather than evicting visible work.
                        dropQueuedTask(command);
                        return;
                    }
                    // Evict the lowest-priority / oldest task (never head of PriorityBlockingQueue or maintenance tasks).
                    while(getQueue().size()>=queueCapacity){
                        Runnable worst=null;
                        for(Runnable candidate:getQueue()){
                            if(taskPriority(candidate)>=3)continue;
                            if(worst==null||TASK_ORDER.compare(candidate,worst)>0){
                                worst=candidate;
                            }
                        }
                        if(worst==null||TASK_ORDER.compare(worst,command)<=0)break;
                        if(getQueue().remove(worst)){
                            dropQueuedTask(worst);
                        }else{
                            break;
                        }
                    }
                }
                super.execute(command);
            }
        };
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    ColorDrawable placeholderDrawable(Context ctx){
        int color=ctx.getColor(R.color.media_placeholder);
        ColorDrawable d=cachedPlaceholderDrawable;
        if(d==null||cachedPlaceholderColor!=color){
            cachedPlaceholderColor=color;
            d=new ColorDrawable(color);
            cachedPlaceholderDrawable=d;
        }
        return d;
    }

    private void shutdownPools(){
        details.shutdown();
        workers.shutdownNow();
        diskWorkers.shutdownNow();
        diskWriteWorkers.shutdownNow();
        videoWorkers.shutdownNow();
        clearPendingDeliveries();
    }

    void clearPendingDeliveries(){
        synchronized(requests){
            for(Request r:pendingDeliveries.keySet())requests.remove(r.key,r);
            pendingDeliveries.clear();
            stopDrainIfEmpty();
        }
    }

    private void stopDrainIfEmpty(){
        if(deliveryDrainScheduled&&pendingDeliveries.isEmpty()){
            deliveryDrainScheduled=false;
            main.removeCallbacks(drainDeliveries);
        }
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

    static boolean isHexChar(char c){
        return (c>='0'&&c<='9')||(c>='a'&&c<='f');
    }

    static boolean isShardDirName(String name){
        return name!=null&&name.length()==2&&isHexChar(name.charAt(0))&&isHexChar(name.charAt(1));
    }

    static String shardKey(String name){
        if(name!=null&&name.length()>=2&&isHexChar(name.charAt(0))&&isHexChar(name.charAt(1))){
            return name.substring(0,2);
        }
        return null;
    }

    File cacheFile(String name){
        String shard=shardKey(name);
        return shard==null?new File(disk,name):new File(new File(disk,shard),name);
    }

    private File existingCacheFile(String name){
        File sharded=cacheFile(name);
        if(sharded.isFile())return sharded;
        File flat=new File(disk,name);
        return !flat.equals(sharded)&&flat.isFile()?flat:null;
    }

    /**
     * Returns an existing version-matched disk WebP thumbnail for {@code item} whose target edge
     * is at least {@code minEdge}, preferring sizes closest to or above 480px.
     */
    public File existingDiskThumbnail(Models.MediaItem item,int minEdge){
        if(item==null||item.uri==null||item.uri.isEmpty())return null;
        int[] candidateSizes={480,512,640,720,320};
        for(int size:candidateSizes){
            if(size<minEdge)continue;
            try{
                String key=key(item.uri,size,mediaVersion(item),item.video);
                File file=existingCacheFile(cacheName(item.uri,key));
                if(file==null&&!item.video&&item.hash==null){
                    String legacy=key(item.uri,size,item.dateModified+":"+item.size,false);
                    file=existingCacheFile(cacheName(item.uri,legacy));
                }
                if(file!=null&&file.length()>0)return file;
            }catch(Exception ignored){}
        }
        return null;
    }

    public record UriMove(String oldUri, String newUri, String version, boolean video) {
        public UriMove(String oldUri, String newUri, long modified, long size, boolean video) {
            this(oldUri,newUri,modified + ":" + size,video);
        }
    }

    public static String mediaVersion(Models.MediaItem item) {
        String version=mediaVersion(item.dateModified,item.size,item.width,item.height,item.hash,item.video);
        return item.video&&item.coverFrameMs>0?version+":f"+item.coverFrameMs:version;
    }

    static String mediaVersion(long modified,long size,int width,int height,String hash,boolean video) {
        String version = modified + ":" + size;
        return video ? version : version + ":" + width + "x" + height + (hash == null ? "" : ":" + hash);
    }

    public static void relocateCache(Context context, List<UriMove> moves) {
        if (moves.isEmpty()) return;
        ThumbnailLoader loader = get(context);
        synchronized (loader.movingCache) {
            for (UriMove move : moves) loader.movingCache.put(move.newUri, move);
        }
        Set<String> changed = new HashSet<>();
        for (UriMove move : moves) {
            changed.add(move.oldUri);
            changed.add(move.newUri);
        }
        loader.details.clear(changed);
        for (UriMove move : moves) {
            for (int edge : RELOCATION_BUCKETS) {
                String oldKey = key(move.oldUri, edge, move.version(), move.video);
                synchronized (loader.requests) {
                    Bitmap bitmap = loader.memory.get(oldKey);
                    if (bitmap != null && !bitmap.isRecycled()) {
                        loader.memory.remove(oldKey);
                        loader.memory.put(key(move.newUri, edge, move.version(), move.video), bitmap);
                    }
                }
            }
        }
        long epoch = loader.diskEpoch;
        try {
            loader.diskWriteWorkers.execute(() -> {
                for (UriMove move : moves) {
                    try { loader.relocateDisk(move, epoch); }
                    catch (Exception unavailable) { /* The thumbnail can be regenerated. */ }
                    finally {
                        synchronized (loader.movingCache) { loader.movingCache.remove(move.newUri, move); }
                    }
                }
            });
        } catch (RejectedExecutionException unavailable) {
            synchronized (loader.movingCache) {
                for (UriMove move : moves) loader.movingCache.remove(move.newUri, move);
            }
        }
    }

    private void relocateDisk(UriMove move, long epoch) throws Exception {
        synchronized (diskLock) {
            if (diskEpoch != epoch) return;
            for (int edge : RELOCATION_BUCKETS) {
                String fromName = cacheName(move.oldUri, key(move.oldUri, edge, move.version(), move.video));
                String toName = cacheName(move.newUri, key(move.newUri, edge, move.version(), move.video));
                File from = existingCacheFile(fromName);
                if (from == null || existingCacheFile(toName) != null) continue;
                File to = cacheFile(toName);
                File parent = to.getParentFile();
                if (parent == null || !parent.isDirectory() && !parent.mkdirs()) continue;
                if (!from.renameTo(to)) continue;
                if (diskIndexed) {
                    if (existingCacheFile(fromName) == null) removeEntryLocked(fromName);
                    indexEntryLocked(toName, to.length());
                }
            }
        }
    }

    private boolean isFlatFile(File file){
        File parent=file.getParentFile();
        return parent!=null&&parent.equals(disk);
    }

    // Indexing may race the first WebP encodes. Only clean abandoned temporary files.
    private static void collectDiskFile(List<File> found,File file){
        if(!file.getName().endsWith(".tmp")){
            found.add(file);
            return;
        }
        synchronized(activeTemps){
            if(!activeTemps.contains(file))file.delete();
        }
    }

    private List<File> scanDiskFiles(){
        directoryScanCount.incrementAndGet();
        List<File> found=new ArrayList<>();
        File[] top=disk.listFiles();
        if(top==null)return found;
        for(File entry:top){
            if(entry.isFile()){
                collectDiskFile(found,entry);
            }else if(entry.isDirectory()&&isShardDirName(entry.getName())){
                File[] sub=entry.listFiles();
                if(sub!=null){
                    for(File child:sub){
                        if(!child.isFile())continue;
                        collectDiskFile(found,child);
                    }
                }
            }
        }
        return found;
    }

    private void buildDiskIndex(){
        synchronized(diskLock){
            if(diskIndexed)return;
        }
        List<File> files=scanDiskFiles();
        files.sort(Comparator.comparingLong(File::lastModified));
        synchronized(diskLock){
            if(diskIndexed)return;
            mergeScannedFilesLocked(files);
            diskIndexed=true;
            evictDiskLocked();
        }
    }

    private void buildDiskIndexLocked(){
        if(diskIndexed)return;
        List<File> files=scanDiskFiles();
        files.sort(Comparator.comparingLong(File::lastModified));
        mergeScannedFilesLocked(files);
        diskIndexed=true;
        evictDiskLocked();
    }

    private void mergeScannedFilesLocked(List<File> files){
        for(File f:files){
            if(!f.isFile())continue;
            String name=f.getName();
            long len=f.length();
            if(isFlatFile(f)){
                legacyFiles.add(name);
                hasLegacyFiles=true;
            }
            if(!diskIndex.containsKey(name)){
                indexEntryLocked(name,len);
            }
        }
    }

    private static boolean isLegacyName(String name){
        return (name.length()==69||name.length()==73)&&LEGACY_CACHE.matcher(name).matches();
    }

    void indexEntryLocked(String name,long len){
        Long prev=diskIndex.put(name,len);
        if(prev!=null)diskBytes-=prev;
        diskBytes+=len;
        if(name.length()>=65){
            prefixIndex.computeIfAbsent(name.substring(0,65),k->new HashSet<>()).add(name);
        }
    }

    void removeEntryLocked(String name){
        checkedPosters.remove(name);
        Long prev=diskIndex.remove(name);
        if(prev!=null)diskBytes-=prev;
        legacyFiles.remove(name);
        if(legacyFiles.isEmpty())hasLegacyFiles=false;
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
            File sharded=cacheFile(name);
            File flat=new File(disk,name);
            boolean removed=(!sharded.exists()||sharded.delete())
                    &&(flat.equals(sharded)||!flat.exists()||flat.delete());
            if(removed){
                it.remove();
                diskBytes-=len;
                legacyFiles.remove(name);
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
        if(legacyFiles.isEmpty())hasLegacyFiles=false;
    }

    List<File> listCachedFilesLocked(){
        List<File> found=new ArrayList<>();
        File[] top=disk.listFiles();
        if(top==null)return found;
        for(File entry:top){
            if(entry.isFile()){
                if(!entry.getName().endsWith(".tmp"))found.add(entry);
            }else if(entry.isDirectory()&&isShardDirName(entry.getName())){
                File[] sub=entry.listFiles();
                if(sub!=null){
                    for(File child:sub){
                        if(child.isFile()&&!child.getName().endsWith(".tmp"))found.add(child);
                    }
                }
            }
        }
        return found;
    }

    void clearDiskFilesLocked(boolean failOnError)throws IOException{
        File[] top=disk.listFiles();
        if(top==null&&failOnError&&disk.exists())throw new IOException("无法访问缩略图缓存");
        if(top!=null){
            for(File entry:top){
                if(entry.isFile()){
                    if(!entry.delete()&&failOnError)throw new IOException("无法清理旧缩略图");
                }else if(entry.isDirectory()&&isShardDirName(entry.getName())){
                    File[] sub=entry.listFiles();
                    if(sub==null&&failOnError&&entry.exists())throw new IOException("无法访问缩略图子目录");
                    if(sub!=null){
                        for(File child:sub){
                            if(child.isFile()&&!child.delete()&&failOnError)throw new IOException("无法清理旧缩略图");
                        }
                    }
                    entry.delete();
                }
            }
        }
        diskIndex.clear();
        prefixIndex.clear();
        legacyFiles.clear();
        checkedPosters.evictAll();
        diskBytes=0;
        hasLegacyFiles=false;
        diskIndexed=true;
    }

    long[] diskCacheStats(){
        synchronized(diskLock){
            if(!diskIndexed)buildDiskIndexLocked();
            return new long[]{diskBytes,diskIndex.size()};
        }
    }

    public void load(Models.MediaItem m,ImageView view,int size){
        enqueue(m.uri,m.video,view,size,mediaVersion(m));
    }

    /** Display-only updates may reuse a tile after its first request has already failed. */
    public void recoverVideo(Models.MediaItem item,ImageView view,int size){
        if(!item.video||item.offline||item.uri==null||item.uri.isEmpty()||size<=0
                ||!(view.getTag() instanceof String previous)
                ||!(view.getDrawable() instanceof ColorDrawable placeholder)
                ||placeholder.getColor()!=view.getContext().getColor(R.color.media_placeholder))return;
        String version=mediaVersion(item);
        for(int edge:RELOCATION_BUCKETS){
            if(!previous.equals(key(item.uri,edge,version,true)))continue;
            synchronized(requests){
                // A prefetched request or another visible copy may own this key. The
                // returning tile still needs to subscribe if it was detached during retry.
                Request active=size==edge?requests.get(previous):null;
                if(active!=null&&!active.prefetch){
                    for(WeakReference<ImageView> ref:active.views)if(ref.get()==view)return;
                }
            }
            enqueue(item.uri,true,view,size,version);
            return;
        }
    }

    public Bitmap peek(Models.MediaItem m,int size){
        return memory.get(key(m.uri,size,mediaVersion(m),m.video));
    }

    public void prefetch(Models.MediaItem m,int size){
        if(m==null||m.offline||m.uri==null||size<=0)return;
        if(diskWorkers.isShutdown()||workers.isShutdown())return;
        if(diskWorkers.getQueue().size()>64||workers.getQueue().size()>48)return;
        String version=mediaVersion(m);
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

    static boolean isLikelyVideoUri(String uri){
        if(uri==null||uri.isEmpty())return false;
        String lower=uri.toLowerCase(Locale.ROOT);
        if(lower.contains("/video/"))return true;
        String ext=NaturalNames.extension(Uri.parse(uri).getLastPathSegment());
        if(ext==null||ext.isEmpty())return false;
        switch(ext.toLowerCase(Locale.ROOT)){
            case "asvid":
            case "mp4":
            case "mkv":
            case "webm":
            case "mov":
            case "avi":
            case "m4v":
            case "3gp":
            case "ts":
            case "mts":
            case "m2ts":
            case "mpg":
            case "mpeg":
            case "rmvb":
            case "flv":
            case "wmv":
                return true;
            default:
                return false;
        }
    }

    public void loadUri(String uri,boolean video,ImageView view,int size){
        enqueue(uri,video||isLikelyVideoUri(uri),view,size,"");
    }

    public void prefetchUri(String uri,int size){
        if(uri==null||uri.isEmpty()||size<=0)return;
        if(diskWorkers.isShutdown()||workers.isShutdown())return;
        if(diskWorkers.getQueue().size()>64||workers.getQueue().size()>48)return;
        boolean video=isLikelyVideoUri(uri);
        String key=key(uri,size,"",video);
        synchronized(requests){
            Bitmap cached=memory.get(key);
            if(cached!=null&&!cached.isRecycled())return;
            if(requests.containsKey(key))return;
            Request r=new Request(key,uri,size,video,true,true);
            requests.put(key,r);
            dispatch(r);
        }
    }

    // Called with requests held. Keep other views subscribed to the same result.
    private void detach(ImageView view,Object previous){
        if(!(previous instanceof String key))return;
        Request old=requests.get(key);
        if(old==null)return;
        old.views.removeIf(ref->ref.get()==null||ref.get()==view);
        if(old.prefetch||!old.views.isEmpty())return;
        requests.remove(key);
        if(pendingDeliveries.remove(old)!=null)stopDrainIfEmpty();
        old.cancel.cancel();
        workers.remove(old);
        videoWorkers.remove(old);
        if(old.probe!=null)diskWorkers.remove(old.probe);
    }

    public void cancel(ImageView view){
        if(view==null)return;
        synchronized(requests){
            details.forget(view);
            Object previous=view.getTag();
            view.setTag(null);
            detach(view,previous);
        }
    }

    private void enqueue(String uri,boolean video,ImageView view,int size,String version){
        if(view==null)return;
        if(uri==null||uri.isEmpty()||size<=0){
            if(view instanceof MediaAdapter.FadeImageView fade)fade.prepareForBind(false);
            cancel(view);
            view.setImageDrawable(placeholderDrawable(view.getContext()));
            return;
        }
        boolean versionless=version==null||version.isEmpty();
        String key=key(uri,size,version,video);
        synchronized(requests){
            details.forget(view);
            Object previous=view.getTag();
            if(!key.equals(previous))detach(view,previous);
            view.setTag(key);
            Bitmap cached=memory.get(key);
            boolean hit=cached!=null&&!cached.isRecycled();
            if(view instanceof MediaAdapter.FadeImageView fade)fade.prepareForBind(!hit);
            if(hit){
                view.setImageBitmap(cached);
                return;
            }
            view.setImageDrawable(placeholderDrawable(view.getContext()));
            Request r=requests.get(key);
            if(r==null){
                r=new Request(key,uri,size,video,false,versionless);
                requests.put(key,r);
                r.views.add(new WeakReference<>(view));
                dispatch(r);
            }else{
                boolean wasPrefetch=r.prefetch;
                boolean has=false;
                for(WeakReference<ImageView> ref:r.views)if(ref.get()==view){has=true;break;}
                if(!has)r.views.add(new WeakReference<>(view));
                if(wasPrefetch){
                    // Re-insert into PriorityBlockingQueue cleanly so heap invariant reflects promoted priority.
                    DiskProbe probe=r.probe;
                    boolean removedProbe=probe!=null&&diskWorkers.remove(probe);
                    boolean removedWork=!removedProbe&&workers.remove(r);
                    boolean removedVideo=!removedProbe&&!removedWork&&videoWorkers.remove(r);
                    r.prefetch=false;
                    r.seq=TASK_SEQ.incrementAndGet();
                    if(removedProbe)submitOrRelease(diskWorkers,probe,r);
                    else if(removedWork)submitOrRelease(workers,r,r);
                    else if(removedVideo)submitOrRelease(videoWorkers,r,r);
                }
            }
        }
    }

    private void dispatch(Request r){
        if(!diskWorkers.isShutdown()){
            DiskProbe probe=new DiskProbe(r);
            r.probe=probe;
            submitOrRelease(diskWorkers,probe,r);
        }else submitOrRelease(workers,r,r);
    }

    // A queued prefetch can be promoted while its executor is stopping. Never leave a
    // request registered after its last runnable has been removed from the queue.
    private void submitOrRelease(ThreadPoolExecutor pool,Runnable work,Request request){
        try{
            if(!pool.isShutdown()){pool.execute(work);return;}
        }catch(RejectedExecutionException stopped){ /* release below */ }
        request.deliver(null);
    }

    private File findBestPrefixCacheFile(String uri,String[] matchedName){
        try{
            String prefix=StorageAccess.hash(uri.getBytes(java.nio.charset.StandardCharsets.UTF_8))+"-";
            String bestName=null;
            long bestBytes=-1L;
            synchronized(diskLock){
                if(!diskIndexed)return null;
                Set<String> names=prefixIndex.get(prefix);
                if(names==null||names.isEmpty())return null;
                for(String cand:names){
                    // URI-only category covers must never adopt a picked video frame.
                    if(cand.endsWith(".frame.webp"))continue;
                    Long len=diskIndex.get(cand);
                    long bytes=len!=null?len:0L;
                    if(bestName==null||bytes>bestBytes){
                        bestName=cand;
                        bestBytes=bytes;
                    }
                }
            }
            if(bestName!=null){
                File file=existingCacheFile(bestName);
                if(file!=null){
                    matchedName[0]=bestName;
                    return file;
                }
            }
        }catch(Exception ignored){}
        return null;
    }

    final class DiskProbe implements Runnable {
        final Request request;
        DiskProbe(Request r){request=r;}
        @Override public void run(){
            if(request.cancel.isCanceled()){request.deliver(null);return;}
            Bitmap bitmap=null;
            try{
                String name=cacheName(request.uri,request.key);
                String hitName=name;
                boolean reusedPrefix=false;
                String previous = alternateCacheName(request);
                File file=existingCacheFile(name);
                if (file == null && previous != null) {
                    file = existingCacheFile(previous);
                    if (file != null) hitName = previous;
                }
                if(file==null&&request.versionless){
                    String[] reused=new String[1];
                    file=findBestPrefixCacheFile(request.uri,reused);
                    if(file!=null&&reused[0]!=null){
                        hitName=reused[0];
                        reusedPrefix=true;
                    }
                }
                if(file!=null){
                    bitmap=request.cached(file);
                    if(bitmap!=null&&reusedPrefix&&!isAcceptablePrefixBitmap(bitmap,request.size)){
                        bitmap=null;
                    }
                    if(bitmap!=null&&!hitName.equals(previous))touchDisk(hitName,file.length());
                }
            }catch(Exception|OutOfMemoryError ignored){}
            if(bitmap!=null){
                request.deliver(bitmap);
                return;
            }
            if(request.cancel.isCanceled()){request.deliver(null);return;}
            ThreadPoolExecutor target=request.video&&!videoWorkers.isShutdown()?videoWorkers:workers;
            submitOrRelease(target,request,request);
        }
    }

    private String alternateCacheName(Request request) throws Exception {
        UriMove move;
        synchronized (movingCache) { move = movingCache.get(request.uri); }
        if (move != null && move.video == request.video
                && ((request.versionless&&!move.version().contains(":f"))
                    || request.key.equals(key(request.uri,request.size,move.version(),request.video)))) {
            return cacheName(move.oldUri,key(move.oldUri,request.size,move.version(),request.video));
        }
        // Accept pre-upgrade thumbnails only for an image without a verified content hash.
        // An overwritten image always receives a new hash before its row is published.
        if (request.video || request.versionless) return null;
        String version = request.key.substring(request.key.lastIndexOf('@') + 1);
        int first = version.indexOf(':');
        int second = first < 0 ? -1 : version.indexOf(':',first+1);
        if (second < 0 || version.indexOf(':',second+1) >= 0) return null;
        return cacheName(request.uri,key(request.uri,request.size,version.substring(0,second),false));
    }

    private static Bitmap decodeCachedFile(File file,boolean readable){
        try{
            ImageDecoder.Source source=ImageDecoder.createSource(file);
            Bitmap decoded=ImageDecoder.decodeBitmap(source,(decoder,info,src)->{
                decoder.setAllocator(readable?ImageDecoder.ALLOCATOR_SOFTWARE:ImageDecoder.ALLOCATOR_HARDWARE);
                decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM);
            });
            if(decoded!=null)return decoded;
        }catch(Throwable ignored){
            // Fall back to BitmapFactory when ImageDecoder/hardware allocator is unavailable (e.g., Robolectric legacy).
        }
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inPreferredConfig=Bitmap.Config.RGB_565;
        Bitmap decoded=BitmapFactory.decodeFile(file.getAbsolutePath(),opts);
        return decoded!=null?decoded:BitmapFactory.decodeFile(file.getAbsolutePath());
    }

    class Request implements Runnable {
        final String key,uri;
        final int size;
        final CancellationSignal cancel=new CancellationSignal();
        final List<WeakReference<ImageView>> views=new ArrayList<>();
        final boolean video;
        final boolean versionless;
        volatile long seq=TASK_SEQ.incrementAndGet();
        volatile boolean prefetch;
        volatile DiskProbe probe;
        private boolean retried;
        private String rejectedPoster;

        private Bitmap cached(File file){
            // Older versions accepted a completely black first frame as a good WebP.
            // Never read back a hardware bitmap or inspect a chosen frame or a still image.
            String name=file.getName();
            if(name.equals(rejectedPoster))return null;
            boolean check=video&&frameMillis(key)==0&&checkedPosters.get(name)==null;
            Bitmap bitmap=decodeCachedFile(file,check);
            if(check&&bitmap!=null){
                if(VideoPoster.black(bitmap)){
                    rejectedPoster=name;
                    return null;
                }
                checkedPosters.put(name,Boolean.TRUE);
            }
            return bitmap;
        }

        // The justified row can require a different edge from the prefetched grid. On failure
        // borrow only the exact same file revision and cover time. Never persist a borrowed size.
        private Bitmap otherVideoSize(){
            if(!video||versionless||prefetch||cancel.isCanceled())return null;
            String prefix=uri+"@"+size+"@";
            if(!key.startsWith(prefix)||!key.endsWith(FIRST_FRAME_SUFFIX))return null;
            String suffix=key.substring(prefix.length());
            for(int i=RELOCATION_BUCKETS.length-1;i>=0;i--){
                int edge=RELOCATION_BUCKETS[i];
                if(edge==size||cancel.isCanceled())continue;
                String other=uri+"@"+edge+"@"+suffix;
                Bitmap memoryHit=memory.get(other);
                if(memoryHit!=null&&!memoryHit.isRecycled())return memoryHit;
                try{
                    File prior=existingCacheFile(cacheName(uri,other));
                    Bitmap result=prior==null?null:cached(prior);
                    if(result!=null)return result;
                }catch(Exception ignored){ /* Another size may still be usable. */ }
            }
            return null;
        }

        // A transient decoder failure or queue eviction can leave a visible tile with no
        // further bind. Keep the request registered for cancellation, never the actual View.
        private boolean retryVisibleVideo(){
            if(!video||prefetch||retried||cancel.isCanceled())return false;
            synchronized(requests){
                if(requests.get(key)!=this||views.isEmpty()||diskWorkers.isShutdown()
                        ||videoWorkers.isShutdown())return false;
                retried=true;
                return main.postDelayed(()->{
                    synchronized(requests){
                        if(requests.get(key)!=this||cancel.isCanceled())return;
                        views.removeIf(ref->{
                            ImageView v=ref.get();
                            return v==null||!key.equals(v.getTag())||!v.isAttachedToWindow()||!v.isShown();
                        });
                        if(views.isEmpty()||diskWorkers.isShutdown()||videoWorkers.isShutdown()){
                            requests.remove(key,this);
                            return;
                        }
                        seq=TASK_SEQ.incrementAndGet();
                        dispatch(this);
                    }
                },240);
            }
        }
        Request(String k,String u,int s){this(k,u,s,false,false,false);}
        Request(String k,String u,int s,boolean v){this(k,u,s,v,false,false);}
        Request(String k,String u,int s,boolean v,boolean p){this(k,u,s,v,p,false);}
        Request(String k,String u,int s,boolean v,boolean p,boolean vl){key=k;uri=u;size=s;video=v;prefetch=p;versionless=vl;}
        @Override public void run(){
            if(cancel.isCanceled()){deliver(null);return;}
            Bitmap bitmap=null;
            boolean needsDiskWrite=false;
            String name=null;
            long writeEpoch=diskEpoch;
            try{
                name=cacheName(uri,key);
                String previous = alternateCacheName(this);
                File existing=existingCacheFile(name);
                if(existing!=null){
                    bitmap=cached(existing);
                    if(bitmap!=null)touchDisk(name,existing.length());
                } else if (previous != null) {
                    File prior = existingCacheFile(previous);
                    if (prior != null) bitmap = cached(prior);
                    if (bitmap == null) {
                        File relocated = existingCacheFile(name);
                        if (relocated != null) bitmap = cached(relocated);
                    }
                }
                if(bitmap==null&&!cancel.isCanceled()){
                    bitmap=decode(uri,size,cancel,video,video?frameMillis(key):0);
                    if(bitmap!=null&&!cancel.isCanceled()){
                        needsDiskWrite=true;
                    }
                }
            }catch(OperationCanceledException|SecurityException|OutOfMemoryError unavailable){
                deliver(null);
                return;
            }catch(Exception ignored){}

            if(bitmap==null&&video) {
                try{bitmap=otherVideoSize();}
                catch(OutOfMemoryError lowMemory){deliver(null);return;}
            }
            if(bitmap==null&&retryVisibleVideo())return;
            if(!deliver(bitmap))return;

            if(needsDiskWrite&&bitmap!=null&&!bitmap.isRecycled()
                    &&!cancel.isCanceled()&&name!=null&&!diskWriteWorkers.isShutdown()){
                final Bitmap toSave=bitmap;
                final File targetFile=cacheFile(name);
                try{
                    diskWriteWorkers.execute(()->{
                        if(cancel.isCanceled()||toSave.isRecycled()||diskEpoch!=writeEpoch)return;
                        try{
                            writeDisk(this,toSave,targetFile,writeEpoch);
                            if(video&&!cancel.isCanceled()&&diskEpoch==writeEpoch&&frameMillis(key)==0)
                                checkedPosters.put(targetFile.getName(),Boolean.TRUE);
                        }catch(Exception ignored){}
                    });
                }catch(RejectedExecutionException ignored){}
            }
        }

        // Publish atomically with respect to invalidate(), cancellation and prefetch promotion.
        // Only an accepted result may be persisted by run(), outside this critical section.
        boolean deliver(Bitmap result){
            synchronized(requests){
                if(requests.get(key)!=this)return false;
                if(result==null||result.isRecycled()||cancel.isCanceled()){
                    requests.remove(key);
                    return false;
                }
                try{memory.put(key,result);}
                catch(OutOfMemoryError ignored){/* Still deliver to bound tiles. */}
                views.removeIf(ref->ref.get()==null);
                if(views.isEmpty()){
                    requests.remove(key);
                    return true;
                }
                pendingDeliveries.put(this,result);
                if(!deliveryDrainScheduled){
                    deliveryDrainScheduled=true;
                    main.post(drainDeliveries);
                }
                return true;
            }
        }
    }

    void drainDeliveryQueue(){
        // A collected or retagged view still consumes work. Bound attempts, not successes.
        for(int i=0;i<MAX_DELIVERIES_PER_FRAME;i++){
            synchronized(requests){
                if(pendingDeliveries.isEmpty())break;
                var entries=pendingDeliveries.entrySet().iterator();
                var next=entries.next();
                Request req=next.getKey();
                Bitmap result=next.getValue();
                entries.remove();
                if(!requests.remove(req.key,req)||req.cancel.isCanceled()||result.isRecycled())continue;
                for(WeakReference<ImageView> ref:req.views){
                    ImageView view=ref.get();
                    if(view!=null&&req.key.equals(view.getTag()))view.setImageBitmap(result);
                }
            }
        }
        synchronized(requests){
            if(pendingDeliveries.isEmpty())deliveryDrainScheduled=false;
            else main.post(drainDeliveries);
        }
    }

    static String key(String uri,int size,String version,boolean video){
        return uri+"@"+size+"@"+version+(video?FIRST_FRAME_SUFFIX:"");
    }

    static long frameMillis(String key){
        if(!key.endsWith(FIRST_FRAME_SUFFIX))return 0;
        int end=key.length()-FIRST_FRAME_SUFFIX.length();
        int marker=key.lastIndexOf(":f",end);
        if(marker<0||marker<=key.lastIndexOf('@',end-1))return 0;
        try{return Math.max(0L,Long.parseLong(key.substring(marker+2,end)));}
        catch(NumberFormatException ignored){return 0;}
    }

    static String cacheName(String uri,String key)throws Exception{
        return StorageAccess.hash(uri.getBytes(java.nio.charset.StandardCharsets.UTF_8))+"-"
                +StorageAccess.hash(key.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                +(frameMillis(key)>0?".frame.webp":".webp");
    }

    private Bitmap videoFrame(Uri uri,int size,long frameMs,CancellationSignal cancel)throws Exception{
        if(cancel!=null)cancel.throwIfCanceled();
        try(android.media.MediaMetadataRetriever reader=new android.media.MediaMetadataRetriever()){
            reader.setDataSource(context,uri);
            return VideoPoster.read(reader,size,frameMs,cancel);
        }
    }

    static boolean isAcceptablePrefixBitmap(Bitmap bitmap,int requestedSize){
        return bitmap!=null&&Math.max(bitmap.getWidth(),bitmap.getHeight())>=Math.round(requestedSize*0.75f);
    }

    static boolean isAcceptableSystemThumbnail(Bitmap bitmap,int requestedSize){
        return bitmap!=null&&Math.max(bitmap.getWidth(),bitmap.getHeight())>=Math.round(requestedSize*0.65f);
    }

    Bitmap decode(String value,int size,CancellationSignal cancel,boolean video)throws Exception{
        return decode(value,size,cancel,video,0);
    }

    Bitmap decode(String value,int size,CancellationSignal cancel,boolean video,long frameMs)throws Exception{
        cancel.throwIfCanceled();
        Uri uri=Uri.parse(value);
        if(video)return videoFrame(uri,size,frameMs,cancel);
        try{
            Bitmap bitmap=context.getContentResolver().loadThumbnail(uri,new Size(size,size),cancel);
            if(isAcceptableSystemThumbnail(bitmap,size))return bitmap;
        }catch(Exception ignored){}
        cancel.throwIfCanceled();
        try{
            String mime="file".equals(uri.getScheme())?android.webkit.MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(NaturalNames.extension(uri.getLastPathSegment())):context.getContentResolver().getType(uri);
            if(mime!=null&&mime.startsWith("video/"))video=true;
        }catch(RuntimeException ignored){}
        if(video)return videoFrame(uri,size,frameMs,cancel);
        ImageDecoder.Source source="file".equals(uri.getScheme())
                ?ImageDecoder.createSource(new File(uri.getPath())):ImageDecoder.createSource(context.getContentResolver(),uri);
        return ImageDecoder.decodeBitmap(source,(decoder,info,ignored)->{
            cancel.throwIfCanceled();
            int w=info.getSize().getWidth(),h=info.getSize().getHeight();
            float ratio=Math.min(1f,(float)size/Math.max(w,h));
            decoder.setTargetSize(Math.max(1,Math.round(w*ratio)),Math.max(1,Math.round(h*ratio)));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM);
        });
    }

    @SuppressWarnings("deprecation")
    private static Bitmap.CompressFormat webpFormat(){
        return Build.VERSION.SDK_INT>=30?Bitmap.CompressFormat.WEBP_LOSSY:Bitmap.CompressFormat.WEBP;
    }

    void writeDisk(Request request,Bitmap bitmap,File file)throws IOException{
        writeDisk(request,bitmap,file,-1L);
    }

    void writeDisk(Request request,Bitmap bitmap,File file,long expectedEpoch)throws IOException{
        if(request.cancel.isCanceled()||(expectedEpoch>=0&&diskEpoch!=expectedEpoch))return;
        File parent=file.getParentFile();
        if(parent!=null&&!parent.isDirectory()){
            if(!parent.mkdirs()&&!parent.isDirectory()){
                throw new IOException("无法创建缩略图目录");
            }
        }
        File temp=new File(parent!=null?parent:disk,
                file.getName()+"."+TEMP_SEQ.incrementAndGet()+".tmp");
        boolean moved=false;
        synchronized(activeTemps){activeTemps.add(temp);}
        try{
            // Compress WebP completely outside diskLock so multiple worker threads encode in parallel.
            try(FileOutputStream out=new FileOutputStream(temp)){
                if(!bitmap.compress(webpFormat(),80,out))throw new IOException("缩略图编码失败");
            }
            if(request.cancel.isCanceled()||(expectedEpoch>=0&&diskEpoch!=expectedEpoch))return;
            long len=temp.length();
            synchronized(diskLock){
                if(request.cancel.isCanceled()||(expectedEpoch>=0&&diskEpoch!=expectedEpoch))return;
                if(parent!=null&&!parent.isDirectory())parent.mkdirs();
                Files.move(temp.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING);
                moved=true;
                indexEntryLocked(file.getName(),len);
                if(isFlatFile(file)){
                    legacyFiles.add(file.getName());
                    hasLegacyFiles=true;
                }
                writes++;
                if(diskBytes>maxDiskBytes)evictDiskLocked();
            }
        }finally{
            synchronized(activeTemps){activeTemps.remove(temp);}
            if(!moved&&temp.exists())temp.delete();
        }
    }

    void trimDisk(){
        synchronized(diskLock){
            if(!diskIndexed)buildDiskIndexLocked();
            evictDiskLocked();
        }
    }

    public void clearMemory(){
        details.clear(null);
        memory.evictAll();
    }

    public void clearDisk(){
        diskWorkers.execute(()->{
            synchronized(diskLock){
                diskEpoch++;
                try{clearDiskFilesLocked(false);}catch(IOException ignored){}
            }
        });
    }

    /** Report the result only once the serialized disk clear has finished. */
    void clearCache(java.util.function.Consumer<Boolean> completion){
        clearMemory();
        TaskUi.worker.execute(()->{
            boolean success;
            synchronized(diskLock){
                diskEpoch++;
                try{
                    clearDiskFilesLocked(true);
                    success=true;
                }catch(IOException|SecurityException failure){
                    diskIndexed=false;
                    success=false;
                }
            }
            boolean cleared=success;
            main.post(()->completion.accept(cleared));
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
            loader.details.clear(null);
            loader.memory.trimToSize(Math.max(1,loader.memory.maxSize()/2));
        }
    }

    public void invalidateUri(String uri) throws Exception {
        invalidate(context, Collections.singletonList(uri));
    }

    static void invalidate(Context context,Collection<String> uris)throws Exception{
        ThumbnailLoader loader=get(context);
        Set<String> hashes=new HashSet<>();
        Set<String> prefixes=new HashSet<>();
        Set<String> targets=new HashSet<>(uris);
        synchronized(loader.movingCache){
            if(!loader.movingCache.isEmpty())
                loader.movingCache.values().removeIf(move->targets.contains(move.oldUri)||targets.contains(move.newUri));
        }
        for(String uri:targets){
            String hash=StorageAccess.hash(uri.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            hashes.add(hash);
            prefixes.add(hash+"-");
        }
        synchronized(loader.requests){
            loader.details.clear(targets);
            Iterator<Request> pending=loader.requests.values().iterator();
            while(pending.hasNext()){
                Request request=pending.next();
                if(targets.contains(request.uri)){
                    request.cancel.cancel();
                    loader.workers.remove(request);
                    loader.videoWorkers.remove(request);
                    if(request.probe!=null)loader.diskWorkers.remove(request.probe);
                    pending.remove();
                    loader.pendingDeliveries.remove(request);
                }
            }
            loader.stopDrainIfEmpty();
            if(loader.memory.size()>0)for(String key:loader.memory.snapshot().keySet()){
                int end=key.endsWith(FIRST_FRAME_SUFFIX)?key.length()-FIRST_FRAME_SUFFIX.length():key.length();
                int last=key.lastIndexOf('@',end-1);
                int separator=last>0?key.lastIndexOf('@',last-1):-1;
                if(separator>=0&&targets.contains(key.substring(0,separator)))loader.memory.remove(key);
            }
        }
        synchronized(loader.diskLock){
            loader.diskEpoch++;
            if(!loader.diskIndexed)loader.buildDiskIndexLocked();
            for(String prefix:prefixes){
                Set<String> names=loader.prefixIndex.get(prefix);
                if(names==null||names.isEmpty())continue;
                for(String name:new ArrayList<>(names)){
                    File sharded=loader.cacheFile(name);
                    if(!sharded.delete()&&sharded.exists()){
                        throw new IOException("图片已移除，但缩略图缓存尚未清理，请重试");
                    }
                    File flat=new File(loader.disk,name);
                    if(!flat.equals(sharded)&&flat.exists()&&!flat.delete()){
                        throw new IOException("图片已移除，但缩略图缓存尚未清理，请重试");
                    }
                    loader.removeEntryLocked(name);
                }
            }
            // Direct O(1) cleanup for legacy opaque <hash>.webp files without directory scanning.
            for(String hash:hashes){
                String opaque=hash+".webp";
                File directLegacy=new File(loader.disk,opaque);
                if(directLegacy.exists()){
                    if(!directLegacy.delete())throw new IOException("图片已移除，但缩略图缓存尚未清理，请重试");
                    loader.removeEntryLocked(opaque);
                }
            }
            // Lazy cleanup of indexed legacy flat files without calling disk.listFiles().
            if(loader.hasLegacyFiles&&!loader.legacyFiles.isEmpty()){
                for(String name:new ArrayList<>(loader.legacyFiles)){
                    boolean remove=isLegacyName(name);
                    if(name.length()>=65&&prefixes.contains(name.substring(0,65)))remove=true;
                    if(remove){
                        File file=new File(loader.disk,name);
                        if(file.exists()&&!file.delete()){
                            throw new IOException("图片已移除，但缩略图缓存尚未清理，请重试");
                        }
                        loader.removeEntryLocked(name);
                    }
                }
            }
        }
    }
}
