package com.animeshelf.app;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.view.ViewGroup;

import com.animeshelf.app.grid.MediaRecyclerAdapter;
import com.animeshelf.app.grid.MediaRecyclerView;

import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

/** Exercise the two RecyclerView paths which do not necessarily perform a full media bind. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w480dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class VideoTileRecoveryTest {
    private final Models.MediaItem video = new Models.MediaItem();
    private ThumbnailLoader loader;
    private ThumbnailLoader.Request first;
    private MediaRecyclerView grid;
    private MediaRecyclerAdapter adapter;
    private MediaRecyclerAdapter.MediaHolder holder;

    private String key(int bucket) {
        return ThumbnailLoader.key(video.uri,bucket,ThumbnailLoader.mediaVersion(video),true);
    }

    @Before public void bindPendingVideo() {
        var c = RuntimeEnvironment.getApplication();
        new MediaPresentation("grid",3,false,false,2,false).save(c);
        MediaPresentation.saveGalleryHeight(c,280);
        video.id=37;
        video.video=true;
        video.uri="content://tile-recovery/37";
        video.name="37.mp4";
        video.width=1920;
        video.height=1080;
        video.coverFrameMs=2900;
        loader=ThumbnailLoader.get(c);
        // Hold the initial request without starting a decoder. Its result is controlled by each test.
        first=loader.new Request(key(200),video.uri,200,true);
        synchronized(loader.requests){ loader.requests.put(first.key,first); }
        grid=new MediaRecyclerView(c);
        grid.setItemAnimator(null);
        grid.setLayoutParams(new ViewGroup.LayoutParams(480,720));
        var query=new LibraryQuery();
        query.grouping="none";
        grid.configure(query);
        var data=new MediaAdapter(c);
        data.setItems(List.of(video));
        grid.setMediaAdapter(data);
        GalleryInteractionTest.layout(grid,480,720);
        adapter=grid.recyclerAdapter();
        holder=(MediaRecyclerAdapter.MediaHolder)grid.findViewHolderForAdapterPosition(0);
        assertNotNull(holder);
        assertEquals(0,holder.getBindingAdapterPosition());
        assertEquals(key(200),holder.image.getTag());
        assertTrue(holder.image.getDrawable() instanceof ColorDrawable);
    }

    private Bitmap cache(int bucket) {
        var frame=Bitmap.createBitmap(32,18,Bitmap.Config.ARGB_8888);
        frame.eraseColor(0xff4864be);
        loader.memory.put(key(bucket),frame);
        return frame;
    }

    private void display() {
        adapter.onBindViewHolder(holder,0,List.of(MediaRecyclerAdapter.PAYLOAD_DISPLAY));
    }

    @Test public void layoutChangeRecoversFailedPlaceholderAtActualGalleryWidth() {
        assertFalse(first.deliver(null));
        Bitmap large=cache(512);
        grid.setLayoutMode(MediaRecyclerView.LAYOUT_JUSTIFIED);
        // The 280dp target height is in bucket 320, but the landscape thumbnail spans 480px.
        display();
        assertEquals(key(512),holder.image.getTag());
        assertSame(large,((BitmapDrawable)holder.image.getDrawable()).getBitmap());
        cache(200);
        grid.setLayoutMode(MediaRecyclerView.LAYOUT_GRID);
        display();
        assertSame(large,((BitmapDrawable)holder.image.getDrawable()).getBitmap());
    }

    @Test public void returningCachedHolderRecoversOnlyItsOwnFrameAndMediaId() {
        assertFalse(first.deliver(null));
        Bitmap selected=cache(200);
        holder.itemView.setTag(99L);
        adapter.onViewAttachedToWindow(holder);
        assertTrue(holder.image.getDrawable() instanceof ColorDrawable);
        holder.itemView.setTag(video.id);
        video.coverFrameMs=0;
        cache(200);
        adapter.onViewAttachedToWindow(holder);
        assertTrue(holder.image.getDrawable() instanceof ColorDrawable);
        video.coverFrameMs=2900;
        video.offline=true;
        adapter.onViewAttachedToWindow(holder);
        assertTrue(holder.image.getDrawable() instanceof ColorDrawable);
        video.offline=false;
        adapter.onViewAttachedToWindow(holder);
        assertSame(selected,((BitmapDrawable)holder.image.getDrawable()).getBitmap());
    }

    @Test public void reattachedTileResubscribesToRequestSharedByAnotherView() {
        var other = new android.widget.ImageView(holder.image.getContext());
        loader.load(video, other, 200);
        synchronized(loader.requests){
            first.views.removeIf(ref -> ref.get() == holder.image);
            assertEquals(1,first.views.size());
        }
        adapter.onViewAttachedToWindow(holder);
        display();
        assertEquals(2,first.views.size());
        var result = Bitmap.createBitmap(32,18,Bitmap.Config.ARGB_8888);
        assertTrue(first.deliver(result));
        loader.drainDeliveryQueue();
        assertSame(result,((BitmapDrawable)holder.image.getDrawable()).getBitmap());
        assertSame(result,((BitmapDrawable)other.getDrawable()).getBitmap());
    }

    @Test public void sameSizeInFlightRequestStaysSharedAndCanStillDeliver() {
        adapter.onViewAttachedToWindow(holder);
        display();
        synchronized(loader.requests){
            assertSame(first,loader.requests.get(first.key));
            assertEquals(1,first.views.size());
        }
        Bitmap result=Bitmap.createBitmap(32,18,Bitmap.Config.ARGB_8888);
        result.eraseColor(0xffd49c35);
        assertTrue(first.deliver(result));
        loader.drainDeliveryQueue();
        assertSame(result,((BitmapDrawable)holder.image.getDrawable()).getBitmap());
    }
}
