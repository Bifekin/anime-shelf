package com.animeshelf.app;

import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.util.Size;
import java.util.*;
import java.util.concurrent.*;

/** At most the current picture and its two immediate neighbors are retained. */
public final class ViewerPreviews implements AutoCloseable {
    final Context context;final Handler main=new Handler(Looper.getMainLooper());final ThreadPoolExecutor worker=new ThreadPoolExecutor(2,2,0,TimeUnit.MILLISECONDS,new LinkedBlockingQueue<>());
    private record Request(FutureTask<Void> task,CancellationSignal signal) {}
    final Map<String,Bitmap> cache=new HashMap<>();final Map<String,Request> requests=new HashMap<>();Set<String> wanted=Collections.emptySet();boolean closed;Runnable changed;
    interface Reader{Bitmap read(Models.MediaItem item)throws Exception;}
    final Reader reader;
    public ViewerPreviews(Context c,Runnable callback){this(c,callback,null);}
    ViewerPreviews(Context c,Runnable callback,Reader source){context=c.getApplicationContext();changed=callback;reader=source;}
    Bitmap decode(Models.MediaItem item,CancellationSignal signal)throws Exception{
        Uri uri=Uri.parse(item.uri);if(item.video)return context.getContentResolver().loadThumbnail(uri,new Size(640,640),signal);return ImageDecoder.decodeBitmap(TiledDrawable.source(context,uri),(decoder,info,source)->{int w=info.getSize().getWidth(),h=info.getSize().getHeight();float ratio=Math.min(1,1280f/Math.max(w,h));decoder.setTargetSize(Math.max(1,Math.round(w*ratio)),Math.max(1,Math.round(h*ratio)));decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);});
    }
    static String key(Models.MediaItem item){return item.uri+"@"+item.dateModified+":"+item.size;}
    public Bitmap get(Models.MediaItem item){return item==null?null:cache.get(key(item));}
    public void retain(List<Models.MediaItem> items){
        Set<String> next=new HashSet<>();for(Models.MediaItem item:items)if(item!=null&&!item.offline)next.add(key(item));wanted=next;cache.keySet().retainAll(next);
        for(String key:new ArrayList<>(requests.keySet()))if(!next.contains(key))cancel(requests.remove(key));
        for(Models.MediaItem item:items){if(item==null||item.offline)continue;String key=key(item);if(cache.containsKey(key)||requests.containsKey(key))continue;
            CancellationSignal signal=new CancellationSignal();
            FutureTask<Void> task=new FutureTask<>(()->{
                Bitmap bitmap=null;
                try{bitmap=reader==null?decode(item,signal):reader.read(item);}catch(Exception|OutOfMemoryError ignored){}
                Bitmap result=bitmap;
                main.post(()->{
                    Request current=requests.get(key);
                    if(closed||current==null||current.signal!=signal)return;
                    requests.remove(key);
                    if(result!=null&&wanted.contains(key)){cache.put(key,result);changed.run();}
                });
                return null;
            });
            requests.put(key,new Request(task,signal));
            worker.execute(task);
        }
    }
    private void cancel(Request request){
        request.task.cancel(true);
        request.signal.cancel();
        worker.remove(request.task);
    }
    public void close(){closed=true;changed=()->{};for(Request request:requests.values())cancel(request);requests.clear();cache.clear();worker.shutdownNow();main.removeCallbacksAndMessages(null);}
}
