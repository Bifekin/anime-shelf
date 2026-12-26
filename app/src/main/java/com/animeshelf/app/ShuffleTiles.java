package com.animeshelf.app;

import android.os.CancellationSignal;
import android.widget.ImageView;
import com.animeshelf.app.Models.MediaItem;
import java.util.*;
import java.util.function.Consumer;

/** Coalesces binds from both filmstrips. Neither strip can fall back to unscoped getMedia(). */
final class ShuffleTiles {
    private record Binding(long id,long stack,Consumer<MediaItem> display) {}
    private final ViewerActivity host;
    private final ShuffleViewer viewer;
    private final Map<ImageView,Binding> pending=new IdentityHashMap<>();
    private final Runnable flush=this::fetch;
    private CancellationSignal active;
    private boolean posted;
    ShuffleTiles(ViewerActivity host,ShuffleViewer viewer) {
        this.host=host;
        this.viewer=viewer;
    }

    void bind(ImageView image,long id,long stack,Consumer<MediaItem> display) {
        unbind(image);
        var item=viewer.checked(id);
        if (item!=null && (stack==0 || item.stackId==stack)) {
            display.accept(item);
            return;
        }
        ThumbnailLoader.get(host).cancel(image);
        image.setImageDrawable(null);
        image.setContentDescription(null);
        pending.put(image,new Binding(id,stack,display));
        schedule();
    }
    void unbind(ImageView image) { pending.remove(image); }
    void page() { schedule(); }

    private void schedule() {
        if (active==null && !posted && !pending.isEmpty()) {
            posted=true;
            host.getWindow().getDecorView().post(flush);
        }
    }
    private void fetch() {
        posted=false;
        if (pending.isEmpty() || !viewer.ready()) return;
        var batch=new IdentityHashMap<>(pending);
        long[] ids=batch.values().stream().mapToLong(Binding::id).distinct().toArray();
        var signal=new CancellationSignal();
        active=signal;
        viewer.enqueue(()->{
            try {
                var items=viewer.verifyTiles(ids,signal);
                host.runOnUiThread(()->{
                    if (active!=signal) return;
                    active=null;
                    if (!viewer.ready()) return;
                    batch.forEach((view,request)->{
                        if (pending.get(view)!=request) return;
                        pending.remove(view);
                        var item=items.get(request.id);
                        if (item!=null && (request.stack==0 || request.stack==item.stackId))
                            request.display.accept(item);
                    });
                    schedule();
                });
            } catch (RuntimeException invalid) {
                host.runOnUiThread(()->{ if (active==signal) viewer.expire(); });
            }
        });
    }
    void clear() {
        host.getWindow().getDecorView().removeCallbacks(flush);
        posted=false;
        pending.clear();
        if (active!=null) TaskUi.worker.execute(active::cancel);
        active=null;
    }
    void close() { clear(); }
}
