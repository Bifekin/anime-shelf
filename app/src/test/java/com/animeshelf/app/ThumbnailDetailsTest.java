package com.animeshelf.app;

import static org.junit.Assert.*;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.Looper;
import android.widget.ImageView;
import android.widget.LinearLayout;
import java.io.File;
import java.io.FileOutputStream;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class ThumbnailDetailsTest {
    private final ThumbnailLoaderScaleTest fixture = new ThumbnailLoaderScaleTest();
    private ActivityController<Activity> host;
    private ThumbnailLoader loader;
    private ImageView first, second;
    private Bitmap base;
    private File source;
    private Models.MediaItem item;

    @Before public void setUp() throws Exception {
        fixture.setUp();
        host = Robolectric.buildActivity(Activity.class).setup().visible();
        Activity a = host.get();
        loader = ThumbnailLoader.get(a);
        LinearLayout content = new LinearLayout(a);
        content.setOrientation(LinearLayout.VERTICAL);
        first = new MediaAdapter.FadeImageView(a);
        second = new MediaAdapter.FadeImageView(a);
        content.addView(first, 320, 320);
        content.addView(second, 320, 320);
        a.setContentView(content);
        host.windowFocusChanged(true);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64));
        source = File.createTempFile("details", ".png", a.getCacheDir());
        Bitmap original = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888);
        original.eraseColor(Color.BLUE);
        try (var out = new FileOutputStream(source)) {
            assertTrue(original.compress(Bitmap.CompressFormat.PNG, 100, out));
        } finally {
            original.recycle();
        }
        item = new Models.MediaItem();
        item.id = 1;
        item.uri = Uri.fromFile(source).toString();
        item.mime = "image/png";
        item.width = item.height = 640;
        item.size = source.length();
        item.dateModified = source.lastModified();
        base = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888);
        base.eraseColor(Color.RED);
        bind(item, first, base);
        bind(item, second, base);
    }

    @After public void tearDown() {
        if (loader != null) loader.details.shutdown();
        if (host != null) host.close();
        fixture.tearDown();
        if (source != null) source.delete();
    }

    private void bind(Models.MediaItem m, ImageView tile, Bitmap preview) {
        assertTrue(tile.getLocalVisibleRect(new Rect()) && tile.hasWindowFocus());
        loader.memory.put(ThumbnailLoader.key(m.uri, 200, ThumbnailLoader.mediaVersion(m), m.video), preview);
        loader.load(m, tile, 200);
        assertSame(preview, bitmap(tile));
    }

    private static Bitmap bitmap(ImageView tile) {
        return tile.getDrawable() instanceof BitmapDrawable d ? d.getBitmap() : null;
    }

    private void request(ImageView tile) {
        loader.details.request(item, tile, loader.details.pixelLimit(2));
    }

    // PAUSED keeps the completion on main until all visibility / binding changes are in place.
    private void finishDecode() throws Exception {
        var main = Shadows.shadowOf(Looper.getMainLooper());
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!loader.details.idle() && System.nanoTime() < limit) {
            main.idleFor(Duration.ofMillis(16));
            Thread.sleep(5);
        }
        assertTrue("Detail delivery did not settle", loader.details.idle());
        main.idle();
    }

    @Test public void subscribersShareOneBitmapAndMemoryTrimRestoresBothPreviews() throws Exception {
        request(first);
        request(second);
        assertFalse(loader.details.idle());
        assertSame(base, bitmap(first));
        assertSame(base, bitmap(second));
        finishDecode();
        Bitmap full = bitmap(first);
        assertSame(full, bitmap(second));
        assertEquals(320, full.getWidth());
        assertEquals(Color.BLUE, full.getPixel(32, 32));
        assertEquals(1f, first.getAlpha(), 0f);
        assertSame(base, loader.peek(item, 200));
        loader.details.release(first);
        assertSame(base, bitmap(first));
        request(first);
        assertSame("Memory hit must be synchronous", full, bitmap(first));
        assertTrue(loader.details.idle());
        assertArrayEquals(new long[]{0, 0}, loader.diskCacheStats());
        loader.clearMemory();
        assertSame(base, bitmap(first));
        assertSame(base, bitmap(second));
        assertEquals(0, loader.memory.size());
    }

    @Test public void rebindingOneSubscriberDoesNotCancelOrMisdeliverTheSharedJob() throws Exception {
        request(first);
        request(second);
        var replacement = new Models.MediaItem();
        replacement.id = 2;
        replacement.uri = "content://fixture/replacement";
        Bitmap other = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888);
        bind(replacement, first, other);
        finishDecode();
        assertSame(other, bitmap(first));
        assertEquals(320, bitmap(second).getWidth());
        assertEquals(Color.BLUE, bitmap(second).getPixel(32, 32));
    }

    @Test public void cancellingSubscribersDropsTheLateResult() throws Exception {
        request(first);
        request(second);
        loader.details.cancelPending(first);
        loader.cancel(second);
        finishDecode();
        assertSame(base, bitmap(first));
        assertSame(base, bitmap(second));
        assertNull(second.getTag());
        assertEquals(1, loader.memory.snapshot().size());
    }

    @Test public void hidingWhileDecodingPreventsDeliveryAndRetention() throws Exception {
        request(first);
        assertFalse(loader.details.idle());
        item.hidden = true;
        finishDecode();
        assertSame(base, bitmap(first));
        assertEquals(1, loader.memory.snapshot().size());
    }

    @Test public void uriInvalidationEvictsPreviewAndRejectsLateDecode() throws Exception {
        request(first);
        assertFalse(loader.details.idle());
        loader.invalidateUri(item.uri);
        finishDecode();
        assertNull(bitmap(first));
        assertNull(first.getTag());
        request(first);
        assertTrue(loader.details.idle());
        assertEquals(0, loader.memory.size());
    }

    @Test public void failedUpgradeKeepsPreviewAndCanRetryWhenVisibleAgain() throws Exception {
        first.setVisibility(android.view.View.INVISIBLE);
        request(first);
        finishDecode();
        assertSame(base, bitmap(first));
        first.setVisibility(android.view.View.VISIBLE);
        request(first);
        finishDecode();
        assertEquals(320, bitmap(first).getWidth());
    }

    @Test public void relocatingDuringDecodeInvalidatesBothAddresses() throws Exception {
        request(first);
        String oldUri = item.uri;
        item.uri += ".moved";
        ThumbnailLoader.relocateCache(host.get(), java.util.List.of(new ThumbnailLoader.UriMove(
                oldUri, item.uri, ThumbnailLoader.mediaVersion(item), false)));
        finishDecode();
        assertNull(first.getTag());
        assertNull(bitmap(first));
        assertSame(base, loader.peek(item, 200));
    }

    @Test public void videoHiddenAndOfflineNeverScheduleDetailDecoding() {
        item.video = true;
        bind(item, first, base);
        request(first);
        assertTrue(loader.details.idle());
        item.video = false;
        bind(item, first, base);
        item.hidden = true;
        request(first);
        assertTrue(loader.details.idle());
        item.hidden = false;
        item.offline = true;
        request(first);
        assertTrue(loader.details.idle());
        assertSame(base, bitmap(first));
    }
}
