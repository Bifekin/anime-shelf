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
    static ThumbnailLoader INSTANCE;
    final Context context;final LruCache<String,Bitmap> memory;
    final ThreadPoolExecutor workers;final Handler main=new Handler(Looper.getMainLooper());
    final Map<String,Request> requests=new HashMap<>();final File disk;
    int writes;final Object diskLock=new Object();
    public static synchronized ThumbnailLoader get(Context c){Context app=c.getApplicationContext();if(INSTANCE==null||INSTANCE.context!=app){if(INSTANCE!=null)INSTANCE.workers.shutdownNow();INSTANCE=new ThumbnailLoader(app);}return INSTANCE;}
    private ThumbnailLoader(Context c){
        context=c;disk=new File(c.getCacheDir(),"thumbnails-v2");disk.mkdirs();
        memory=new LruCache<String,Bitmap>((int)Math.min(32*1024*1024,Runtime.getRuntime().maxMemory()/10)){
            protected int sizeOf(String k,Bitmap b){return b.getAllocationByteCount();}
        };
        workers=new ThreadPoolExecutor(2,2,20,TimeUnit.SECONDS,new ArrayBlockingQueue<>(96),(task,pool)->{
            Runnable old=pool.getQueue().poll();
            if(old instanceof Request){synchronized(requests){requests.remove(((Request)old).key);}}
            if(!pool.isShutdown())pool.execute(task);
        });workers.allowCoreThreadTimeOut(true);
    }
    public void load(Models.MediaItem m,ImageView view,int size){
        enqueue(m.uri,m.video,view,size,m.dateModified+":"+m.size);
    }
    public Bitmap peek(Models.MediaItem m,int size){return memory.get(m.uri+"@"+size+"@"+m.dateModified+":"+m.size);}
    public void loadUri(String uri,boolean video,ImageView view,int size){enqueue(uri,video,view,size,"");}
    private void enqueue(String uri,boolean video,ImageView view,int size,String version){
        if(uri==null||view==null)return;String key=uri+"@"+size+"@"+version;
        synchronized(requests){
            Object previous=view.getTag();
            if(previous instanceof String&&!key.equals(previous)){
                Request old=requests.get(previous);
                if(old!=null){old.views.removeIf(ref->ref.get()==null||ref.get()==view);if(old.views.isEmpty()){
                    old.cancel.cancel();workers.remove(old);requests.remove(previous);
                }}
            }
            view.setTag(key);Bitmap cached=memory.get(key);
            if(cached!=null&&!cached.isRecycled()){view.setImageBitmap(cached);return;}
            view.setImageDrawable(new ColorDrawable(0xff202431));
            Request r=requests.get(key);if(r==null){r=new Request(key,uri,size);requests.put(key,r);r.views.add(new WeakReference<>(view));workers.execute(r);}
            else{boolean has=false;for(WeakReference<ImageView> ref:r.views)if(ref.get()==view)has=true;if(!has)r.views.add(new WeakReference<>(view));}
        }
    }
    class Request implements Runnable {
        final String key,uri;final int size;final CancellationSignal cancel=new CancellationSignal();
        final List<WeakReference<ImageView>> views=new ArrayList<>();
        Request(String k,String u,int s){key=k;uri=u;size=s;}
        public void run(){
            Bitmap bitmap=null;
            try{
                File file=new File(disk,StorageAccess.hash(uri.getBytes(java.nio.charset.StandardCharsets.UTF_8))+"-"+StorageAccess.hash(key.getBytes(java.nio.charset.StandardCharsets.UTF_8))+".webp");
                if(file.isFile()){bitmap=BitmapFactory.decodeFile(file.getAbsolutePath());file.setLastModified(System.currentTimeMillis());}
                if(bitmap==null&&!cancel.isCanceled()){
                    try{bitmap=context.getContentResolver().loadThumbnail(Uri.parse(uri),new Size(size,size),cancel);}
                    catch(Exception ignored){
                        if(!cancel.isCanceled())bitmap=ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.getContentResolver(),Uri.parse(uri)),(decoder,info,source)->{
                            int w=info.getSize().getWidth(),h=info.getSize().getHeight();float r=Math.min(1f,(float)size/Math.max(w,h));
                            decoder.setTargetSize(Math.max(1,Math.round(w*r)),Math.max(1,Math.round(h*r)));decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                        });
                    }
                    if(bitmap!=null&&!cancel.isCanceled())try{writeDisk(this,bitmap,file);}catch(Exception ignored){}
                }
                synchronized(requests){if(bitmap!=null&&!cancel.isCanceled()&&requests.get(key)==this)memory.put(key,bitmap);}
            }catch(Exception|OutOfMemoryError ignored){}
            final Bitmap result=bitmap;final List<WeakReference<ImageView>> targets;
            synchronized(requests){targets=new ArrayList<>(views);}
            main.post(()->{synchronized(requests){for(WeakReference<ImageView> ref:targets){
                ImageView view=ref.get();if(view!=null&&key.equals(view.getTag())&&result!=null&&!result.isRecycled()&&!cancel.isCanceled())view.setImageBitmap(result);
            }if(requests.get(key)==this)requests.remove(key);}});
        }
    }
    void writeDisk(Request request,Bitmap bitmap,File file)throws IOException{
        synchronized(diskLock){
            if(request.cancel.isCanceled())return;File temp=new File(disk,file.getName()+".tmp");
            try{
                try(FileOutputStream out=new FileOutputStream(temp)){if(!bitmap.compress(Bitmap.CompressFormat.WEBP,80,out))throw new IOException("缩略图编码失败");}
                if(request.cancel.isCanceled())return;
                Files.move(temp.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING);if(++writes%32==0)trimDisk();
            }finally{if(temp.exists())temp.delete();}
        }
    }
    void trimDisk(){
        File[] files=disk.listFiles();if(files==null)return;
        Arrays.sort(files,Comparator.comparingLong(File::lastModified));long bytes=0;for(File f:files)bytes+=f.length();
        for(File f:files){if(bytes<=160L*1024*1024)break;long n=f.length();if(f.delete())bytes-=n;}
    }
    public void clearMemory(){memory.evictAll();}
    public void clearDisk(){workers.execute(()->{synchronized(diskLock){File[] files=disk.listFiles();if(files!=null)for(File f:files)f.delete();}});}
    public static void trim(){if(INSTANCE!=null)INSTANCE.clearMemory();}
    static void invalidate(Context context,Collection<String> uris)throws Exception{
        ThumbnailLoader loader=get(context);Set<String> prefixes=new HashSet<>();
        for(String uri:uris)prefixes.add(StorageAccess.hash(uri.getBytes(java.nio.charset.StandardCharsets.UTF_8))+"-");
        synchronized(loader.requests){
            Iterator<Request> pending=loader.requests.values().iterator();
            while(pending.hasNext()){Request request=pending.next();if(uris.contains(request.uri)){request.cancel.cancel();loader.workers.remove(request);pending.remove();}}
            for(String key:loader.memory.snapshot().keySet())for(String uri:uris)if(key.startsWith(uri+"@")){loader.memory.remove(key);break;}
        }
        synchronized(loader.diskLock){
            File[] cached=loader.disk.listFiles();if(cached!=null)for(File file:cached){
                String name=file.getName();boolean remove=name.matches("[0-9a-f]{64}\\.webp(\\.tmp)?"); // Old opaque keys cannot be assigned safely to a URI.
                for(String prefix:prefixes)if(name.startsWith(prefix))remove=true;
                if(remove&&file.exists()&&!file.delete())throw new IOException("图片已移除，但缩略图缓存尚未清理，请重试");
            }
        }
    }
}
