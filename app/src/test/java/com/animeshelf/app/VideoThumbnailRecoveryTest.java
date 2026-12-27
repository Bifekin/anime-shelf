package com.animeshelf.app;

import static org.junit.Assert.*;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.Looper;
import android.widget.ImageView;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowMediaMetadataRetriever;
import org.robolectric.shadows.util.DataSource;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class VideoThumbnailRecoveryTest {
    private final ThumbnailLoaderScaleTest fixture = new ThumbnailLoaderScaleTest();
    private ThumbnailLoader loader;
    private final Models.MediaItem video = new Models.MediaItem();

    @Before public void setUp() {
        fixture.setUp();
        loader = ThumbnailLoader.get(RuntimeEnvironment.getApplication());
        video.uri = "content://poster/clip.mp4";
        video.video = true;
        video.size = 99;
        video.dateModified = 77;
    }

    @After public void close() { fixture.tearDown(); }

    private static Bitmap solid(int color) {
        Bitmap b = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888);
        b.eraseColor(color);
        return b;
    }

    private void frame(long ms, int color) {
        DataSource src = DataSource.toDataSource(RuntimeEnvironment.getApplication(), Uri.parse(video.uri));
        ShadowMediaMetadataRetriever.addScaledFrame(src, ms*1000L, 512, 512, solid(color));
    }

    private String key(int size) {
        return ThumbnailLoader.key(video.uri, size, ThumbnailLoader.mediaVersion(video), true);
    }

    private File cache(int size, int color) throws Exception {
        String key = key(size);
        File f = loader.cacheFile(ThumbnailLoader.cacheName(video.uri, key));
        loader.writeDisk(loader.new Request(key, video.uri, size, true), solid(color), f);
        return f;
    }

    private void drain() throws Exception {
        var pools = List.of(loader.diskWorkers, loader.videoWorkers, loader.diskWriteWorkers, loader.workers);
        for(int i=0; i<1000; i++){
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS);
            synchronized(loader.requests){
                if(loader.requests.isEmpty() && loader.pendingDeliveries.isEmpty()
                        && pools.stream().allMatch(p -> p.getActiveCount()==0 && p.getQueue().isEmpty()))return;
            }
            Thread.sleep(5);
        }
        fail("Video thumbnail did not settle");
    }

    @Test public void oldBlackDefaultIsReplacedOnDiskButChosenBlackIsNeverReprobed() throws Exception {
        ImageView view = new ImageView(RuntimeEnvironment.getApplication());
        File legacy = cache(512, Color.BLACK);
        frame(0, Color.BLACK);
        frame(1500, Color.GREEN);
        loader.load(video, view, 512);
        drain();
        assertEquals(Color.GREEN, ((BitmapDrawable)view.getDrawable()).getBitmap().getPixel(5,5));
        assertTrue(Color.green(BitmapFactory.decodeFile(legacy.getPath()).getPixel(5,5)) > 200);
        long tasks = loader.videoWorkers.getTaskCount();
        assertEquals(1, tasks);
        loader.clearMemory();
        loader.load(video, view, 512);
        drain();
        video.coverFrameMs = 400;
        File manual = cache(512, Color.BLACK);
        frame(400, Color.RED);
        loader.load(video, view, 512);
        drain();
        assertEquals(tasks, loader.videoWorkers.getTaskCount());
        assertTrue(VideoPoster.black(BitmapFactory.decodeFile(manual.getPath())));
        assertTrue(view.getDrawable() instanceof BitmapDrawable);
    }

    private ThumbnailLoader.Request bind(ImageView view) {
        String key = key(512);
        var req = loader.new Request(key, video.uri, 512, true);
        view.setTag(key);
        req.views.add(new WeakReference<>(view));
        synchronized(loader.requests){ loader.requests.put(key, req); }
        return req;
    }

    @Test public void transientFailureGetsOneRetryOnStillVisibleVideo() throws Exception {
        try(var host = Robolectric.buildActivity(Activity.class).setup().visible()){
            ImageView view = new ImageView(host.get());
            host.get().setContentView(view);
            var req = bind(view);
            req.run();
            assertFalse(req.cancel.isCanceled());
            assertNull(view.getDrawable());
            assertSame(req, loader.requests.get(req.key));
            frame(0, Color.GREEN);
            drain();
            assertEquals(Color.GREEN, ((BitmapDrawable)view.getDrawable()).getBitmap().getPixel(5,5));
            assertEquals(1, loader.videoWorkers.getTaskCount());
        }
    }

    @Test public void evictedVisibleRequestRetriesOnceAndRecycledTileDoesNotRetry() throws Exception {
        try(var host = Robolectric.buildActivity(Activity.class).setup().visible()){
            ImageView view = new ImageView(host.get());
            host.get().setContentView(view);
            var req = bind(view);
            ReflectionHelpers.callInstanceMethod(loader,"dropQueuedTask",
                    ReflectionHelpers.ClassParameter.from(Runnable.class, req));
            drain();
            assertEquals(1, loader.videoWorkers.getTaskCount());
            assertNull(view.getDrawable());
            var removed = bind(view);
            removed.run();
            loader.cancel(view);
            frame(0, Color.GREEN);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS);
            drain();
            assertEquals(1, loader.videoWorkers.getTaskCount());
            assertNull(view.getDrawable());
        }
    }

    @Test public void alternateSizeRequiresSameTimeAndRevisionAndNeverWritesAsLarger() throws Exception {
        ImageView view = new ImageView(RuntimeEnvironment.getApplication());
        loader.memory.put(key(320), solid(Color.RED));
        video.coverFrameMs = 800;
        video.dateModified--;
        loader.memory.put(key(320), solid(Color.YELLOW));
        video.dateModified++;
        bind(view).run();
        drain();
        assertNull(view.getDrawable());
        Bitmap expected = solid(Color.GREEN);
        loader.memory.put(key(200), expected);
        bind(view).run();
        drain();
        assertSame(expected, ((BitmapDrawable)view.getDrawable()).getBitmap());
        assertFalse(loader.cacheFile(ThumbnailLoader.cacheName(video.uri, key(512))).exists());
    }
}
