package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.recyclerview.widget.RecyclerView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowMediaMetadataRetriever;
import org.robolectric.shadows.util.DataSource;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/**
 * Regression tests for cover blackscreen, scroll state cover dispatch,
 * payload height fallback, request cancellation, video URI routing, and
 * async disk-write decoupling (v2.0.49).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w360dp-h800dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class CoverLoadingReliabilityTest {
    private Context ctx;
    private AppDatabase db;

    @Before
    public void setUp() throws Exception {
        new ActivitySmokeTest().setup();
        ctx = RuntimeEnvironment.getApplication();
        db = AppDatabase.get(ctx);
        resetLoader();
    }

    @After
    public void tearDown() {
        resetLoader();
    }

    private void resetLoader() {
        if (ThumbnailLoader.INSTANCE != null) {
            ThumbnailLoader.INSTANCE.workers.shutdownNow();
            ThumbnailLoader.INSTANCE.diskWorkers.shutdownNow();
            ThumbnailLoader.INSTANCE.diskWriteWorkers.shutdownNow();
            ThumbnailLoader.INSTANCE.videoWorkers.shutdownNow();
            ThumbnailLoader.INSTANCE.main.removeCallbacksAndMessages(null);
            ThumbnailLoader.INSTANCE = null;
        }
        File disk = new File(ctx.getCacheDir(), "thumbnails-v2");
        deleteRecursive(disk);
    }

    private static void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteRecursive(child);
        }
        if (!file.delete()) {
            file.deleteOnExit();
        }
    }

    private long seedMedia(String relativePath, String name, long modified) {
        Models.MediaItem m = new Models.MediaItem();
        m.volume = "primary";
        m.relativePath = relativePath;
        m.name = name;
        m.uri = "content://cover-reliability/" + relativePath + name;
        m.dateModified = modified;
        m.size = 2048L;
        return db.upsertMedia(m);
    }

    private static void drainUiAndWorkers() {
        for (int pass = 0; pass < 6; pass++) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS);
            ActivitySmokeTest.drain();
        }
    }

    private static Object getField(Object owner, String name) throws Exception {
        Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    private static void dispatchScrollState(RecyclerView rv, int state) throws Exception {
        Method m = RecyclerView.class.getDeclaredMethod("dispatchOnScrollStateChanged", int.class);
        m.setAccessible(true);
        m.invoke(rv, state);
    }

    private static void layoutRecyclerView(RecyclerView rv) {
        rv.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        rv.layout(0, 0, 1080, 1920);
    }

    @Test
    public void resolveFolderCoversBatch_doesNotMutateInputNodes_andFolderBrowserNotifiesAdapter() throws Exception {
        seedMedia("Pictures/DirectAlpha/", "alpha.png", 1_000L);
        seedMedia("Pictures/Container/Leaf/", "leaf.png", 2_000L);

        // Fresh cold tree definitions have null coverUri until resolved
        List<Models.FolderNode> roots = db.getFolderTreeDefinitions();
        List<Models.FolderNode> flat = FolderBrowser.flat(roots);
        assertFalse(flat.isEmpty());
        for (Models.FolderNode n : flat) {
            assertNull("Expected uncached initial coverUri for " + n.path, n.coverUri);
        }

        String sortKey = CategoryCovers.folderSortKey(ctx, db);
        Map<String, String> resolved = CategoryCovers.resolveFolderCoversBatch(ctx, db, flat, sortKey);
        assertEquals("content://cover-reliability/Pictures/DirectAlpha/alpha.png",
                resolved.get("primary|Pictures/DirectAlpha"));
        assertEquals("content://cover-reliability/Pictures/Container/Leaf/leaf.png",
                resolved.get("primary|Pictures/Container/Leaf"));

        // Crucial Fix-1 guarantee: resolveFolderCoversBatch must NOT mutate caller-owned FolderNode objects
        for (Models.FolderNode n : flat) {
            assertNull("resolveFolderCoversBatch must not mutate input node.coverUri for " + n.path,
                    n.coverUri);
        }

        // Verify pure container child also stays unmutated while returning resolved leaf cover
        List<Models.FolderNode> children = db.getChildFolderDefinitions("primary|Pictures");
        Models.FolderNode container = null;
        for (Models.FolderNode child : children) {
            if ("Container".equals(child.name)) container = child;
        }
        assertNotNull(container);
        container.coverUri = null;
        Map<String, String> childResolved = CategoryCovers.resolveFolderCoversBatch(
                ctx, db, Collections.singletonList(container), sortKey);
        assertEquals("content://cover-reliability/Pictures/Container/Leaf/leaf.png",
                childResolved.get(container.path));
        assertNull("Pure container FolderNode must remain unmutated after batch resolve",
                container.coverUri);

        // End-to-end FolderBrowser verification: UI thread updates model + adapter notifies visible holder
        db.getWritableDatabase().delete("folder_stats_cache", null, null);
        try (ActivityController<MainActivity> host = Robolectric.buildActivity(
                MainActivity.class, new Intent(ctx, MainActivity.class).putExtra("section", 3)).setup()) {
            MainActivity activity = host.get();
            FolderBrowser browser = (FolderBrowser) getField(activity, "folderBrowser");
            drainUiAndWorkers();
            layoutRecyclerView(browser.grid);
            drainUiAndWorkers();

            assertTrue(browser.adapter.getCount() >= 2);
            Models.FolderNode first = browser.adapter.getItem(0);
            assertNotNull("FolderBrowser must assign coverUri on UI thread", first.coverUri);

            RecyclerView.ViewHolder vh = browser.grid.findViewHolderForAdapterPosition(0);
            assertNotNull("Expected bound visible ViewHolder at position 0", vh);
            assertTrue(vh instanceof FolderAdapter.Holder);
            ImageView img = ((CoverCards.Holder) ((FolderAdapter.Holder) vh).card.getTag()).image;
            assertNotNull("Visible FolderAdapter cell must have image tag bound after notifyCoversLoaded",
                    img.getTag());
            assertTrue("Visible FolderAdapter image tag must reference resolved cover URI",
                    img.getTag().toString().startsWith(first.coverUri + "@"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void scrollState_settlingToDraggingToIdle_stillDispatchesVisibleCovers() throws Exception {
        long m1 = seedMedia("Pictures/ScrollFolder/", "f1.png", 1_000L);
        long tagId = db.createTag("ScrollTag");
        db.addTagToMedia(m1, tagId, "MANUAL", 1.0);
        long albumId = db.createAlbum("ScrollAlbum", null, false, null);
        db.addToAlbum(albumId, Collections.singletonList(m1));

        // 1. FolderBrowser: SETTLING -> DRAGGING -> IDLE must still dispatch visible covers
        try (ActivityController<MainActivity> host = Robolectric.buildActivity(
                MainActivity.class, new Intent(ctx, MainActivity.class).putExtra("section", 3)).setup()) {
            MainActivity activity = host.get();
            FolderBrowser browser = (FolderBrowser) getField(activity, "folderBrowser");
            drainUiAndWorkers();
            layoutRecyclerView(browser.grid);
            drainUiAndWorkers();

            Set<String> requested = (Set<String>) getField(browser, "requestedCovers");
            Models.FolderNode node = browser.adapter.getItem(0);
            node.coverUri = null;
            requested.clear();

            dispatchScrollState(browser.grid, RecyclerView.SCROLL_STATE_SETTLING);
            dispatchScrollState(browser.grid, RecyclerView.SCROLL_STATE_DRAGGING);
            assertTrue("Covers must not dispatch yet during DRAGGING", requested.isEmpty());

            dispatchScrollState(browser.grid, RecyclerView.SCROLL_STATE_IDLE);
            assertTrue("FolderBrowser must dispatch visible covers on SETTLING->DRAGGING->IDLE",
                    requested.contains(node.path));
        }

        // 2. TagBrowser: SETTLING -> DRAGGING -> IDLE must still dispatch visible covers
        try (ActivityController<MainActivity> host = Robolectric.buildActivity(
                MainActivity.class, new Intent(ctx, MainActivity.class).putExtra("section", 2)).setup()) {
            MainActivity activity = host.get();
            TagBrowser browser = (TagBrowser) getField(activity, "tagBrowser");
            drainUiAndWorkers();
            layoutRecyclerView(browser.grid);
            drainUiAndWorkers();

            Set<Long> requested = (Set<Long>) getField(browser, "requestedCovers");
            Models.Tag tag = browser.adapter.getItem(0);
            tag.coverUri = null;
            requested.clear();

            dispatchScrollState(browser.grid, RecyclerView.SCROLL_STATE_SETTLING);
            dispatchScrollState(browser.grid, RecyclerView.SCROLL_STATE_DRAGGING);
            assertTrue("Tag covers must not dispatch yet during DRAGGING", requested.isEmpty());

            dispatchScrollState(browser.grid, RecyclerView.SCROLL_STATE_IDLE);
            assertTrue("TagBrowser must dispatch visible covers on SETTLING->DRAGGING->IDLE",
                    requested.contains(tag.id));
        }

        // 3. AlbumBrowser: SETTLING -> DRAGGING -> IDLE must still dispatch visible covers
        try (ActivityController<MainActivity> host = Robolectric.buildActivity(
                MainActivity.class, new Intent(ctx, MainActivity.class).putExtra("section", 1)).setup()) {
            MainActivity activity = host.get();
            AlbumBrowser browser = (AlbumBrowser) getField(activity, "albumBrowser");
            drainUiAndWorkers();
            layoutRecyclerView(browser.grid);
            drainUiAndWorkers();

            Set<Long> requested = (Set<Long>) getField(browser, "requestedCovers");
            Models.Album album = browser.adapter.getItem(0);
            album.coverUri = null;
            requested.clear();

            dispatchScrollState(browser.grid, RecyclerView.SCROLL_STATE_SETTLING);
            dispatchScrollState(browser.grid, RecyclerView.SCROLL_STATE_DRAGGING);
            assertTrue("Album covers must not dispatch yet during DRAGGING", requested.isEmpty());

            dispatchScrollState(browser.grid, RecyclerView.SCROLL_STATE_IDLE);
            assertTrue("AlbumBrowser must dispatch visible covers on SETTLING->DRAGGING->IDLE",
                    requested.contains(album.id));
        }
    }

    @Test
    public void coverCards_payloadUpdateWithMatchParentCard_usesContainerHeightNot160() {
        FrameLayout container = new FrameLayout(ctx);
        container.setLayoutParams(new RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 540));

        View card = CoverCards.collection(ctx, null, container, CategoryView.GRID, "Folder", 1, "", null, 2);
        card.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        container.addView(card);

        // Neither container nor card has been laid out yet -> card.getHeight() == 0 and lp.height == -1
        assertEquals(0, card.getHeight());
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, card.getLayoutParams().height);

        CoverCards.showCover(ctx, card, "content://test/cover.jpg");

        ImageView image = ((CoverCards.Holder) card.getTag()).image;
        assertEquals("content://test/cover.jpg@540@", image.getTag());
    }

    @Test
    public void coverCards_showCoverNull_cancelsPendingRequest() throws Exception {
        ThumbnailLoader loader = ThumbnailLoader.get(ctx);
        CountDownLatch releaseGate = new CountDownLatch(1);

        // Occupy diskWorkers threads so the enqueued cover request stays pending in loader.requests
        int coreCount = loader.diskWorkers.getCorePoolSize();
        CountDownLatch allStarted = new CountDownLatch(coreCount);
        for (int i = 0; i < coreCount; i++) {
            loader.diskWorkers.execute(() -> {
                allStarted.countDown();
                try {
                    if (!releaseGate.await(5, TimeUnit.SECONDS)) {
                        Thread.currentThread().interrupt();
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        assertTrue(allStarted.await(5, TimeUnit.SECONDS));

        try {
            FrameLayout container = new FrameLayout(ctx);
            container.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 360));
            View card = CoverCards.collection(ctx, null, container, CategoryView.GRID, "Tag", 3, "", null, 2);
            card.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            container.addView(card);

            CoverCards.showCover(ctx, card, "content://test/pending-cover.jpg");
            ImageView image = ((CoverCards.Holder) card.getTag()).image;
            String tag = (String) image.getTag();
            assertEquals("content://test/pending-cover.jpg@360@", tag);

            ThumbnailLoader.Request pending;
            synchronized (loader.requests) {
                pending = loader.requests.get(tag);
            }
            assertNotNull("Expected pending request in ThumbnailLoader.requests", pending);
            assertFalse(pending.cancel.isCanceled());

            CoverCards.showCover(ctx, card, null);
            assertNull("showCover(null) must clear image tag", image.getTag());
            assertNull("showCover(null) must clear image drawable", image.getDrawable());
            assertTrue("showCover(null) must cancel pending request", pending.cancel.isCanceled());
            synchronized (loader.requests) {
                assertFalse("showCover(null) must remove orphaned request from loader.requests",
                        loader.requests.containsKey(tag));
            }
        } finally {
            releaseGate.countDown();
        }
    }

    @Test
    public void thumbnailLoader_isLikelyVideoUri_routesVideoCoverToVideoWorkers() throws Exception {
        assertTrue(ThumbnailLoader.isLikelyVideoUri("content://media/external/video/media/42"));
        assertTrue(ThumbnailLoader.isLikelyVideoUri("file:///sdcard/a.mp4"));
        assertTrue(ThumbnailLoader.isLikelyVideoUri("file:///sdcard/clip.MKV"));
        assertTrue(ThumbnailLoader.isLikelyVideoUri("content://provider/movies/demo.webm"));
        assertFalse(ThumbnailLoader.isLikelyVideoUri("content://media/external/images/media/42"));
        assertFalse(ThumbnailLoader.isLikelyVideoUri("file:///sdcard/cover.jpg"));
        assertFalse(ThumbnailLoader.isLikelyVideoUri(""));
        assertFalse(ThumbnailLoader.isLikelyVideoUri(null));

        ThumbnailLoader loader = ThumbnailLoader.get(ctx);
        int coreCount = loader.diskWorkers.getCorePoolSize();
        CountDownLatch allStarted = new CountDownLatch(coreCount);
        CountDownLatch releaseGate = new CountDownLatch(1);
        for (int i = 0; i < coreCount; i++) {
            loader.diskWorkers.execute(() -> {
                allStarted.countDown();
                try {
                    if (!releaseGate.await(5, TimeUnit.SECONDS)) {
                        Thread.currentThread().interrupt();
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        assertTrue(allStarted.await(5, TimeUnit.SECONDS));

        try {
            ImageView image = new ImageView(ctx);
            loader.loadUri("content://media/external/video/media/42", false, image, 320);
            String tag = (String) image.getTag();
            assertEquals("content://media/external/video/media/42@320@@first-frame", tag);
            ThumbnailLoader.Request req;
            synchronized (loader.requests) {
                req = loader.requests.get(tag);
            }
            assertNotNull(req);
            assertTrue("Video cover URI must set Request.video=true for videoWorkers routing", req.video);
        } finally {
            releaseGate.countDown();
        }
    }

    @Test
    public void thumbnailLoader_deliverBeforeAsyncDiskWrite_doesNotBreakExistingScaleTests() throws Exception {
        ThumbnailLoader loader = ThumbnailLoader.get(ctx);
        String uriStr = "content://async-write-test/sample.mp4";
        Uri uri = Uri.parse(uriStr);
        Bitmap decoded = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        ShadowMediaMetadataRetriever.addScaledFrame(
                DataSource.toDataSource(ctx, uri), 0, 240, 240, decoded);

        CountDownLatch writerBlocked = new CountDownLatch(1);
        CountDownLatch releaseWriter = new CountDownLatch(1);
        CountDownLatch writerDrained = new CountDownLatch(1);
        try {
            // Block the single-thread diskWriteWorkers so any synchronous disk write would deadlock
            loader.diskWriteWorkers.execute(() -> {
                writerBlocked.countDown();
                try {
                    if (!releaseWriter.await(5, TimeUnit.SECONDS)) {
                        Thread.currentThread().interrupt();
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(writerBlocked.await(5, TimeUnit.SECONDS));

            String key = ThumbnailLoader.key(uriStr, 240, "", true);
            ImageView image = new ImageView(ctx);
            image.setTag(key);

            ThumbnailLoader.Request req = loader.new Request(key, uriStr, 240, true, false, true);
            req.views.add(new java.lang.ref.WeakReference<>(image));
            synchronized (loader.requests) {
                loader.requests.put(key, req);
            }

            // Running req synchronously must NOT block on diskWriteWorkers
            req.run();

            // Memory cache is immediately populated before async disk write runs
            assertSame("Decoded bitmap must be visible in memory cache immediately",
                    decoded, loader.memory.get(key));

            // Delivering on UI thread populates ImageView even while diskWriteWorkers is still blocked
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertNotNull("ImageView must receive decoded bitmap before async disk write completes",
                    image.getDrawable());

            // Disk file should not exist yet while diskWriteWorkers is blocked
            String cacheName = ThumbnailLoader.cacheName(uriStr, key);
            File targetFile = loader.cacheFile(cacheName);
            assertFalse("Disk write must be deferred asynchronously to diskWriteWorkers",
                    targetFile.exists());

            // Enqueue a barrier after the async write task, then unblock diskWriteWorkers
            loader.diskWriteWorkers.execute(writerDrained::countDown);
            releaseWriter.countDown();
            assertTrue("Async disk write barrier should finish promptly",
                    writerDrained.await(5, TimeUnit.SECONDS));
            assertTrue("Async disk write should persist sharded cache file once unblocked",
                    targetFile.isFile() && targetFile.length() > 0);
        } finally {
            releaseWriter.countDown();
            decoded.recycle();
        }
    }
}
