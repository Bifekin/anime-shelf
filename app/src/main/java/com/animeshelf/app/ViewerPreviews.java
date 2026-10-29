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
    final Map<String,Bitmap> cache=new HashMap<>();final Map<String,FutureTask<Void>> requests=new HashMap<>();Set<String> wanted=Collections.emptySet();boolean closed;Runnable changed;
    interface Reader{Bitmap read(Models.MediaItem item)throws Exception;}
    final Reader reader;
    public ViewerPreviews(Context c,Runnable callback){this(c,callback,null);}
    ViewerPreviews(Context c,Runnable callback,Reader source){context=c.getApplicationContext();changed=callback;reader=source==null?this::decode:source;}
    Bitmap decode(Models.MediaItem item)throws Exception{
        Uri uri=Uri.parse(item.uri);if(item.video)return context.getContentResolver().loadThumbnail(uri,new Size(640,640),new CancellationSignal());return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.getContentResolver(),uri),(decoder,info,source)->{int w=info.getSize().getWidth(),h=info.getSize().getHeight();float ratio=Math.min(1,1280f/Math.max(w,h));decoder.setTargetSize(Math.max(1,Math.round(w*ratio)),Math.max(1,Math.round(h*ratio)));decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);});
    }
    static String key(Models.MediaItem item){return item.uri+"@"+item.dateModified+":"+item.size;}
    public Bitmap get(Models.MediaItem item){return item==null?null:cache.get(key(item));}
    public void retain(List<Models.MediaItem> items){
        Set<String> next=new HashSet<>();for(Models.MediaItem item:items)if(item!=null&&!item.offline)next.add(key(item));wanted=next;cache.keySet().retainAll(next);
        for(String key:new ArrayList<>(requests.keySet()))if(!next.contains(key)){FutureTask<Void> task=requests.remove(key);task.cancel(true);worker.remove(task);}
        for(Models.MediaItem item:items){if(item==null||item.offline)continue;String key=key(item);if(cache.containsKey(key)||requests.containsKey(key))continue;
            final FutureTask<?>[] current=new FutureTask<?>[1];FutureTask<Void> task=new FutureTask<>(()->{Bitmap bitmap=null;
                try{bitmap=reader.read(item);}catch(Exception|OutOfMemoryError ignored){}
                Bitmap result=bitmap;main.post(()->{if(closed||requests.get(key)!=current[0])return;requests.remove(key);if(result!=null&&wanted.contains(key)){cache.put(key,result);changed.run();}});return null;
            });current[0]=task;requests.put(key,task);worker.execute(task);
        }
    }
    public void close(){closed=true;changed=()->{};for(FutureTask<Void> task:requests.values())task.cancel(true);requests.clear();cache.clear();worker.shutdownNow();main.removeCallbacksAndMessages(null);}
}
