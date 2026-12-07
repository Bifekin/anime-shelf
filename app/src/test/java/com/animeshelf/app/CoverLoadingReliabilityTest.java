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
            ThumbnailLoader.INSTANCE.clearPendingDeliveries();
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

    private static void dispatchScrolled(RecyclerView rv, int dx, int dy) throws Exception {
        Method m = RecyclerView.class.getDeclaredMethod("dispatchOnScrolled", int.class, int.class);
        m.setAccessible(true);
        m.invoke(rv, dx, dy);
    }

    private static CategoryCovers.RatingStat findRatingStat(List<CategoryCovers.RatingStat> stats, int bucket) {
        for (CategoryCovers.RatingStat s : stats) {
            if (s.rating == bucket) return s;
        }
        return null;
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

        // Cold tree definitions now carry MAX(media_id) covers on first frame
        List<Models.FolderNode> roots = db.getFolderTreeDefinitions();
        List<Models.FolderNode> flat = FolderBrowser.flat(roots);
        assertFalse(flat.isEmpty());
        for (Models.FolderNode n : flat) {
            assertNotNull("Expected first-frame coverUri for " + n.path, n.coverUri);
            n.coverUri = null;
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
        assertEquals(256, CoverCards.coverSizeBucket(200));
        assertEquals(384, CoverCards.coverSizeBucket(320));
        assertEquals(480, CoverCards.coverSizeBucket(540));
        assertEquals(480, CoverCards.coverSizeBucket(640));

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

        // Clear targetHeight to exercise parent container fallback + bucketing directly
        CoverCards.Holder holder = (CoverCards.Holder) card.getTag();
        holder.targetHeight = 0;
        CoverCards.showCover(ctx, card, "content://test/cover.jpg");
        ImageView image = holder.image;
        assertEquals("content://test/cover.jpg@480@", image.getTag());

        container.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 200));
        CoverCards.showCover(ctx, card, "content://test/cover200.jpg");
        assertEquals("content://test/cover200.jpg@256@", image.getTag());

        container.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 320));
        CoverCards.showCover(ctx, card, "content://test/cover320.jpg");
        assertEquals("content://test/cover320.jpg@384@", image.getTag());

        container.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 640));
        CoverCards.showCover(ctx, card, "content://test/cover640.jpg");
        assertEquals("content://test/cover640.jpg@480@", image.getTag());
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
            ((CoverCards.Holder) card.getTag()).targetHeight = 0;

            CoverCards.showCover(ctx, card, "content://test/pending-cover.jpg");
            ImageView image = ((CoverCards.Holder) card.getTag()).image;
            String tag = (String) image.getTag();
            assertEquals("content://test/pending-cover.jpg@384@", tag);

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

    @Test
    public void coverCards_rebindAttachedCard_doesNotSwapLayoutParams() {
        RecyclerView rv = new RecyclerView(ctx);
        rv.layout(0, 0, 1080, 1920);

        // 1. TagAdapter rebind keeps identical FrameLayout.LayoutParams instance (no LP ping-pong)
        Models.Tag t1 = new Models.Tag();
        t1.id = 1L;
        t1.name = "Tag One";
        t1.count = 10;
        Models.Tag t2 = new Models.Tag();
        t2.id = 2L;
        t2.name = "Tag Two";
        t2.count = 20;
        TagAdapter tagAdapter = new TagAdapter(ctx);
        tagAdapter.presentation(CategoryView.GRID, 2);
        tagAdapter.onAttachedToRecyclerView(rv);
        tagAdapter.setItems(java.util.Arrays.asList(t1, t2));

        TagAdapter.Holder tagHolder = tagAdapter.onCreateViewHolder(rv, CategoryView.GRID);
        tagAdapter.onBindViewHolder(tagHolder, 0);
        View firstTagCard = tagHolder.card;
        ViewGroup.LayoutParams firstTagCardLp = firstTagCard.getLayoutParams();
        ViewGroup.LayoutParams firstTagContainerLp = tagHolder.container.getLayoutParams();
        assertTrue(firstTagCardLp instanceof FrameLayout.LayoutParams);
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, firstTagCardLp.width);
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, firstTagCardLp.height);

        tagAdapter.onBindViewHolder(tagHolder, 1);
        assertSame("Rebound TagAdapter card must be reused", firstTagCard, tagHolder.card);
        assertSame("Rebound TagAdapter card must not swap LayoutParams",
                firstTagCardLp, tagHolder.card.getLayoutParams());
        assertSame("Rebound TagAdapter container must not reallocate LayoutParams when height unchanged",
                firstTagContainerLp, tagHolder.container.getLayoutParams());

        // 2. FolderAdapter rebind keeps identical FrameLayout.LayoutParams instance
        Models.FolderNode f1 = new Models.FolderNode();
        f1.path = "primary|Pictures/A";
        f1.name = "Folder A";
        f1.directCount = 4;
        f1.totalCount = 4;
        Models.FolderNode f2 = new Models.FolderNode();
        f2.path = "primary|Pictures/B";
        f2.name = "Folder B";
        f2.directCount = 8;
        f2.totalCount = 8;
        FolderAdapter folderAdapter = new FolderAdapter(ctx);
        folderAdapter.presentation(CategoryView.GRID, true, 2);
        folderAdapter.onAttachedToRecyclerView(rv);
        folderAdapter.setItems(java.util.Arrays.asList(f1, f2));

        FolderAdapter.Holder folderHolder = folderAdapter.onCreateViewHolder(rv, CategoryView.GRID);
        folderAdapter.onBindViewHolder(folderHolder, 0);
        ViewGroup.LayoutParams firstFolderCardLp = folderHolder.card.getLayoutParams();
        assertTrue(firstFolderCardLp instanceof FrameLayout.LayoutParams);
        folderAdapter.onBindViewHolder(folderHolder, 1);
        assertSame("Rebound FolderAdapter card must not swap LayoutParams",
                firstFolderCardLp, folderHolder.card.getLayoutParams());

        // 3. AlbumAdapter rebind keeps identical FrameLayout.LayoutParams instance
        Models.Album a1 = new Models.Album();
        a1.id = 10L;
        a1.name = "Album A";
        a1.count = 5;
        Models.Album a2 = new Models.Album();
        a2.id = 20L;
        a2.name = "Album B";
        a2.count = 9;
        AlbumAdapter albumAdapter = new AlbumAdapter(ctx, db);
        albumAdapter.presentation(CategoryView.GRID, 2);
        albumAdapter.onAttachedToRecyclerView(rv);
        albumAdapter.setItems(java.util.Arrays.asList(a1, a2));

        AlbumAdapter.Holder albumHolder = albumAdapter.onCreateViewHolder(rv, CategoryView.GRID);
        albumAdapter.onBindViewHolder(albumHolder, 0);
        ViewGroup.LayoutParams firstAlbumCardLp = albumHolder.card.getLayoutParams();
        assertTrue(firstAlbumCardLp instanceof FrameLayout.LayoutParams);
        albumAdapter.onBindViewHolder(albumHolder, 1);
        assertSame("Rebound AlbumAdapter card must not swap LayoutParams",
                firstAlbumCardLp, albumHolder.card.getLayoutParams());
    }

    @Test
    public void thumbnailLoader_deliveryQueue_throttlesPerFrameAndDrainsAll() {
        ThumbnailLoader loader = ThumbnailLoader.get(ctx);
        int total = 10;
        ImageView[] views = new ImageView[total];
        Bitmap[] bitmaps = new Bitmap[total];
        try {
            for (int i = 0; i < total; i++) {
                String uri = "content://throttle-test/img-" + i + ".png";
                String key = ThumbnailLoader.key(uri, 256, "", false);
                ImageView iv = new ImageView(ctx);
                iv.setTag(key);
                views[i] = iv;
                bitmaps[i] = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);

                ThumbnailLoader.Request req = loader.new Request(key, uri, 256, false, false, true);
                req.views.add(new java.lang.ref.WeakReference<>(iv));
                synchronized (loader.requests) {
                    loader.requests.put(key, req);
                }
                req.deliver(bitmaps[i]);
            }

            // First frame drain binds at most 4 ImageViews and schedules the next frame
            loader.drainDeliveryQueue();
            int boundAfterFirstFrame = 0;
            for (ImageView iv : views) {
                if (iv.getDrawable() != null) boundAfterFirstFrame++;
            }
            assertEquals("First drainDeliveryQueue() must throttle to 4 bitmaps per frame",
                    4, boundAfterFirstFrame);
            synchronized (loader.pendingDeliveries) {
                assertEquals(6, loader.pendingDeliveries.size());
                assertTrue(loader.deliveryDrainScheduled);
            }

            // Idling main looper drains remaining frames until all 10 ImageViews are bound
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            int boundAfterAllFrames = 0;
            for (ImageView iv : views) {
                if (iv.getDrawable() != null) boundAfterAllFrames++;
            }
            assertEquals("All 10 ImageViews must be bound after scheduled frame drains complete",
                    total, boundAfterAllFrames);
            synchronized (loader.pendingDeliveries) {
                assertTrue(loader.pendingDeliveries.isEmpty());
                assertFalse(loader.deliveryDrainScheduled);
            }
        } finally {
            for (Bitmap bmp : bitmaps) {
                if (bmp != null && !bmp.isRecycled()) bmp.recycle();
            }
        }
    }

    @Test
    public void thumbnailLoader_prefetchUri_enqueuesLowPriorityVersionlessRequest() throws Exception {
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

        Bitmap cachedBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        try {
            // 1. Fresh URI enqueues a low-priority versionless prefetch request
            String prefetchUri = "content://prefetch-test/fresh.jpg";
            String prefetchKey = ThumbnailLoader.key(prefetchUri, 384, "", false);
            loader.prefetchUri(prefetchUri, 384);
            ThumbnailLoader.Request prefetchReq;
            synchronized (loader.requests) {
                prefetchReq = loader.requests.get(prefetchKey);
            }
            assertNotNull("prefetchUri() must enqueue request for uncached URI", prefetchReq);
            assertTrue("prefetchUri() request must be low-priority prefetch", prefetchReq.prefetch);
            assertTrue("prefetchUri() request must be versionless", prefetchReq.versionless);

            // 2. Visible active request must NOT be overwritten by prefetchUri()
            String visibleUri = "content://prefetch-test/visible.jpg";
            ImageView visibleView = new ImageView(ctx);
            loader.loadUri(visibleUri, false, visibleView, 384);
            String visibleKey = (String) visibleView.getTag();
            ThumbnailLoader.Request visibleReqBefore;
            synchronized (loader.requests) {
                visibleReqBefore = loader.requests.get(visibleKey);
            }
            assertNotNull(visibleReqBefore);
            assertFalse(visibleReqBefore.prefetch);

            loader.prefetchUri(visibleUri, 384);
            ThumbnailLoader.Request visibleReqAfter;
            synchronized (loader.requests) {
                visibleReqAfter = loader.requests.get(visibleKey);
            }
            assertSame("prefetchUri() must not overwrite active visible request",
                    visibleReqBefore, visibleReqAfter);
            assertFalse("Active visible request must keep prefetch=false", visibleReqAfter.prefetch);

            // 3. Memory-cached URI must be skipped completely without enqueueing
            String memUri = "content://prefetch-test/in-memory.jpg";
            String memKey = ThumbnailLoader.key(memUri, 384, "", false);
            loader.memory.put(memKey, cachedBitmap);
            loader.prefetchUri(memUri, 384);
            synchronized (loader.requests) {
                assertFalse("prefetchUri() must skip URI already present in memory cache",
                        loader.requests.containsKey(memKey));
            }
        } finally {
            releaseGate.countDown();
            cachedBitmap.recycle();
        }
    }

    @Test
    public void albums_ordinaryFirstFrameCoverAndSmartStickyAcrossSortChanges() {
        long m1 = seedMedia("Pictures/AlbumCov/", "a1.png", 1_000L);
        long m2 = seedMedia("Pictures/AlbumCov/", "a2.png", 2_000L);
        long m3 = seedMedia("Pictures/AlbumCov/", "a3.png", 3_000L);

        long rootAlbum = db.createAlbum("普通根相册", null, false, null);
        long childAlbum = db.createAlbum("普通子相册", rootAlbum, false, null);
        db.addToAlbum(rootAlbum, java.util.Arrays.asList(m1, m2));
        db.addToAlbum(childAlbum, Collections.singletonList(m1));

        // First-frame ordinary root and child album definitions return covers immediately
        List<Models.Album> defs = db.getAlbumDefinitions(true);
        Models.Album foundRoot = null;
        for (Models.Album a : defs) {
            if (a.id == rootAlbum) foundRoot = a;
        }
        assertNotNull(foundRoot);
        assertEquals("content://cover-reliability/Pictures/AlbumCov/a2.png", foundRoot.coverUri);
        AlbumRepository.flushPendingCacheWrites();

        List<Models.Album> childDefs = db.getChildAlbumDefinitions(rootAlbum);
        assertEquals(1, childDefs.size());
        assertEquals("content://cover-reliability/Pictures/AlbumCov/a1.png", childDefs.get(0).coverUri);
        AlbumRepository.flushPendingCacheWrites();

        // Adding a newer item to ordinary album keeps sticky default cover stable
        db.addToAlbum(rootAlbum, Collections.singletonList(m3));
        List<Models.Album> afterAdd = db.getAlbumDefinitions(true);
        for (Models.Album a : afterAdd) {
            if (a.id == rootAlbum) foundRoot = a;
        }
        assertEquals("Sticky ordinary album cover must remain stable after adding newer media",
                "content://cover-reliability/Pictures/AlbumCov/a2.png", foundRoot.coverUri);

        // Smart album cover survives media sort order changes without invalidating
        SmartRule rule = new SmartRule();
        rule.conditions.add(new SmartRule.Condition("nestedFolder", "in",
                SmartValues.folders(Collections.singletonList("primary|Pictures/AlbumCov"), true)));
        long smartId = db.createAlbum("粘性智能相册", null, true, rule.toJson());
        ctx.getSharedPreferences("display", 0).edit()
                .putString("sort", "modified")
                .putBoolean("sortAscending", false)
                .commit();
        Models.Album smart = db.getAlbum(smartId);
        AlbumRepository.RefreshResult r1 = AlbumRepository.refreshSmartAlbum(db, smart, null);
        assertEquals("content://cover-reliability/Pictures/AlbumCov/a3.png", r1.coverUri);

        ctx.getSharedPreferences("display", 0).edit()
                .putString("sort", "name")
                .putBoolean("sortAscending", true)
                .commit();
        List<Models.Album> afterSort = db.getAlbumDefinitions(true);
        Models.Album foundSmart = null;
        for (Models.Album a : afterSort) {
            if (a.id == smartId) foundSmart = a;
        }
        assertNotNull(foundSmart);
        assertEquals("Smart album cover must stay cached across sort changes",
                "content://cover-reliability/Pictures/AlbumCov/a3.png", foundSmart.coverUri);
        assertEquals("content://cover-reliability/Pictures/AlbumCov/a3.png",
                AlbumRepository.refreshSmartAlbum(db, foundSmart, null).coverUri);
    }

    @Test
    public void ratingStats_singleAggregationStickyCoverAndFallbackOnDelete() {
        long m1 = seedMedia("Pictures/Rating/", "r1.png", 1_000L);
        long m2 = seedMedia("Pictures/Rating/", "r2.png", 2_000L);
        long m3 = seedMedia("Pictures/Rating/", "r3.png", 3_000L);
        db.setRating(m1, 5);
        db.setRating(m2, 5);
        db.setRating(m3, 3);

        // Single-pass aggregation picks MAX(id) cover per bucket and persists sticky default
        List<CategoryCovers.RatingStat> stats = CategoryCovers.loadRatingStats(db);
        CategoryCovers.RatingStat s5 = findRatingStat(stats, 5);
        CategoryCovers.RatingStat s3 = findRatingStat(stats, 3);
        assertNotNull(s5);
        assertNotNull(s3);
        assertEquals(2, s5.count);
        assertEquals("content://cover-reliability/Pictures/Rating/r2.png", s5.coverUri);
        assertEquals(1, s3.count);
        assertEquals("content://cover-reliability/Pictures/Rating/r3.png", s3.coverUri);

        // Adding another 5-star photo keeps r2.png as sticky default cover
        long m4 = seedMedia("Pictures/Rating/", "r4.png", 4_000L);
        db.setRating(m4, 5);
        CategoryCovers.RatingStat afterInsert5 = findRatingStat(CategoryCovers.loadRatingStats(db), 5);
        assertNotNull(afterInsert5);
        assertEquals(3, afterInsert5.count);
        assertEquals("Sticky rating cover must survive new media addition",
                "content://cover-reliability/Pictures/Rating/r2.png", afterInsert5.coverUri);

        // Deleting sticky media r2 automatically switches to surviving MAX(id) (r4.png)
        db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?", new Object[]{m2});
        CategoryCovers.RatingStat afterDelete5 = findRatingStat(CategoryCovers.loadRatingStats(db), 5);
        assertNotNull(afterDelete5);
        assertEquals(2, afterDelete5.count);
        assertEquals("Deleting sticky rating cover must switch to surviving MAX(id)",
                "content://cover-reliability/Pictures/Rating/r4.png", afterDelete5.coverUri);

        // Manual rating cover overrides sticky, and reset (0) clears both manual & sticky default
        CategoryCovers.rating(db, 5, m1);
        CategoryCovers.RatingStat manual5 = findRatingStat(CategoryCovers.loadRatingStats(db), 5);
        assertNotNull(manual5);
        assertEquals("content://cover-reliability/Pictures/Rating/r1.png", manual5.coverUri);
        CategoryCovers.rating(db, 5, 0L);
        CategoryCovers.RatingStat reset5 = findRatingStat(CategoryCovers.loadRatingStats(db), 5);
        assertNotNull(reset5);
        assertEquals("content://cover-reliability/Pictures/Rating/r4.png", reset5.coverUri);
    }

    @Test
    public void modelRecommendationBrowser_doesNotBlockOnTaskUiWorker() throws Exception {
        CountDownLatch workerBlocked = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        TaskUi.worker.execute(() -> {
            workerBlocked.countDown();
            try {
                if (!releaseWorker.await(5, TimeUnit.SECONDS)) {
                    Thread.currentThread().interrupt();
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(workerBlocked.await(5, TimeUnit.SECONDS));

        try (ActivityController<MainActivity> host = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = host.get();
            ModelRecommendationBrowser browser = new ModelRecommendationBrowser(activity);
            // Wait for interactionWorker to finish reload() while TaskUi.worker is completely blocked
            CountDownLatch interactionDrained = new CountDownLatch(1);
            TaskUi.interactionWorker.execute(interactionDrained::countDown);
            assertTrue("ModelRecommendationBrowser.reload() must execute on interactionWorker, not TaskUi.worker",
                    interactionDrained.await(5, TimeUnit.SECONDS));
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals("Expected all AssistEngine cards loaded even while TaskUi.worker is blocked",
                    AssistEngine.values().length, browser.getAdapter().getCount());
        } finally {
            releaseWorker.countDown();
        }
    }

    @Test
    public void thumbnailLoader_prefixReuseAndSystemThumbnailRejectLowResBitmaps() throws Exception {
        // 1. Pixel lower-bound gates directly
        Bitmap lowResPrefix = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888);
        Bitmap okPrefix = Bitmap.createBitmap(384, 384, Bitmap.Config.ARGB_8888);
        Bitmap lowResSys = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888);
        Bitmap okSys = Bitmap.createBitmap(360, 240, Bitmap.Config.ARGB_8888);
        try {
            assertFalse("160x160 prefix cache must be rejected for 480px cover",
                    ThumbnailLoader.isAcceptablePrefixBitmap(lowResPrefix, 480));
            assertTrue("384x384 prefix cache must be accepted for 480px cover",
                    ThumbnailLoader.isAcceptablePrefixBitmap(okPrefix, 480));
            assertFalse("160x120 system thumbnail must be rejected for 480px cover",
                    ThumbnailLoader.isAcceptableSystemThumbnail(lowResSys, 480));
            assertTrue("360x240 system thumbnail must be accepted for 480px cover",
                    ThumbnailLoader.isAcceptableSystemThumbnail(okSys, 480));

            // 2. DiskProbe end-to-end: 160x160 disk cache entry must NOT be reused for a 480px versionless request
            ThumbnailLoader loader = ThumbnailLoader.get(ctx);
            String uri = "content://prefix-gate-test/photo.jpg";
            String lowKey = ThumbnailLoader.key(uri, 160, "", false);
            String lowCacheName = ThumbnailLoader.cacheName(uri, lowKey);
            File lowFile = loader.cacheFile(lowCacheName);
            File parent = lowFile.getParentFile();
            if (parent != null) parent.mkdirs();
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(lowFile)) {
                lowResPrefix.compress(Bitmap.CompressFormat.JPEG, 90, out);
            }
            assertTrue(lowFile.isFile());

            // Block decode workers so we can verify DiskProbe rejected the 160px file and forwarded to workers
            int workerCount = loader.workers.getCorePoolSize();
            CountDownLatch workersBusy = new CountDownLatch(workerCount);
            CountDownLatch releaseWorkers = new CountDownLatch(1);
            for (int i = 0; i < workerCount; i++) {
                loader.workers.execute(() -> {
                    workersBusy.countDown();
                    try {
                        if (!releaseWorkers.await(5, TimeUnit.SECONDS)) {
                            Thread.currentThread().interrupt();
                        }
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            assertTrue(workersBusy.await(5, TimeUnit.SECONDS));
            try {
                String highKey = ThumbnailLoader.key(uri, 480, "", false);
                ThumbnailLoader.Request req = loader.new Request(highKey, uri, 480, false, false, true);
                synchronized (loader.requests) {
                    loader.requests.put(highKey, req);
                }
                loader.new DiskProbe(req).run();
                assertNull("DiskProbe must NOT populate 480px memory cache with rejected 160px prefix bitmap",
                        loader.memory.get(highKey));
            } finally {
                releaseWorkers.countDown();
            }
        } finally {
            lowResPrefix.recycle();
            okPrefix.recycle();
            lowResSys.recycle();
            okSys.recycle();
        }
    }

    @Test
    public void onScrolled_downwardTriggersThreeRowPrefetchAcrossBrowsers() throws Exception {
        for (int i = 0; i < 20; i++) {
            String folder = String.format(java.util.Locale.ROOT, "Pictures/Prefetch%02d/", i);
            long mid = seedMedia(folder, "img" + i + ".png", 1_000L + i);
            long tid = db.createTag(String.format(java.util.Locale.ROOT, "PrefTag%02d", i));
            db.addTagToMedia(mid, tid, "MANUAL", 1.0);
            long aid = db.createAlbum(String.format(java.util.Locale.ROOT, "PrefAlbum%02d", i), null, false, null);
            db.addToAlbum(aid, Collections.singletonList(mid));
        }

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
            // 1. TagBrowser downward scroll triggers 3-row prefetch ahead
            try (ActivityController<MainActivity> host = Robolectric.buildActivity(
                    MainActivity.class, new Intent(ctx, MainActivity.class).putExtra("section", 2)).setup()) {
                TagBrowser browser = (TagBrowser) getField(host.get(), "tagBrowser");
                drainUiAndWorkers();
                layoutRecyclerView(browser.grid);
                drainUiAndWorkers();
                synchronized (loader.requests) {
                    loader.requests.clear();
                }
                dispatchScrolled(browser.grid, 0, 120);
                androidx.recyclerview.widget.GridLayoutManager glm =
                        (androidx.recyclerview.widget.GridLayoutManager) browser.grid.getLayoutManager();
                assertNotNull(glm);
                int cols = Math.max(1, glm.getSpanCount());
                int last = glm.findLastVisibleItemPosition();
                int expectedEnd = Math.min(browser.adapter.getCount(), last + 1 + cols * 3);
                assertTrue("Expected additional rows below visible viewport for prefetch", expectedEnd > last + 1);
                int enqueued = 0;
                synchronized (loader.requests) {
                    for (int i = last + 1; i < expectedEnd; i++) {
                        String uri = browser.adapter.getItem(i).coverUri;
                        for (ThumbnailLoader.Request req : loader.requests.values()) {
                            if (req.prefetch && uri.equals(req.uri)) {
                                enqueued++;
                                break;
                            }
                        }
                    }
                }
                assertEquals("TagBrowser onScrolled(dy>0) must prefetch cols*3 covers ahead",
                        expectedEnd - (last + 1), enqueued);
            }

            // 2. FolderBrowser downward scroll triggers 3-row prefetch ahead
            try (ActivityController<MainActivity> host = Robolectric.buildActivity(
                    MainActivity.class, new Intent(ctx, MainActivity.class).putExtra("section", 3)).setup()) {
                FolderBrowser browser = (FolderBrowser) getField(host.get(), "folderBrowser");
                drainUiAndWorkers();
                layoutRecyclerView(browser.grid);
                drainUiAndWorkers();
                synchronized (loader.requests) {
                    loader.requests.clear();
                }
                dispatchScrolled(browser.grid, 0, 120);
                androidx.recyclerview.widget.GridLayoutManager glm =
                        (androidx.recyclerview.widget.GridLayoutManager) browser.grid.getLayoutManager();
                assertNotNull(glm);
                int cols = Math.max(1, glm.getSpanCount());
                int last = glm.findLastVisibleItemPosition();
                int expectedEnd = Math.min(browser.adapter.getCount(), last + 1 + cols * 3);
                assertTrue(expectedEnd > last + 1);
                int enqueued = 0;
                synchronized (loader.requests) {
                    for (int i = last + 1; i < expectedEnd; i++) {
                        String uri = browser.adapter.getItem(i).coverUri;
                        for (ThumbnailLoader.Request req : loader.requests.values()) {
                            if (req.prefetch && uri.equals(req.uri)) {
                                enqueued++;
                                break;
                            }
                        }
                    }
                }
                assertEquals("FolderBrowser onScrolled(dy>0) must prefetch cols*3 covers ahead",
                        expectedEnd - (last + 1), enqueued);
            }

            // 3. AlbumBrowser downward scroll triggers 3-row prefetch ahead
            try (ActivityController<MainActivity> host = Robolectric.buildActivity(
                    MainActivity.class, new Intent(ctx, MainActivity.class).putExtra("section", 1)).setup()) {
                AlbumBrowser browser = (AlbumBrowser) getField(host.get(), "albumBrowser");
                drainUiAndWorkers();
                layoutRecyclerView(browser.grid);
                drainUiAndWorkers();
                synchronized (loader.requests) {
                    loader.requests.clear();
                }
                dispatchScrolled(browser.grid, 0, 120);
                androidx.recyclerview.widget.GridLayoutManager glm =
                        (androidx.recyclerview.widget.GridLayoutManager) browser.grid.getLayoutManager();
                assertNotNull(glm);
                int cols = Math.max(1, glm.getSpanCount());
                int last = glm.findLastVisibleItemPosition();
                int expectedEnd = Math.min(browser.adapter.getCount(), last + 1 + cols * 3);
                assertTrue(expectedEnd > last + 1);
                int enqueued = 0;
                synchronized (loader.requests) {
                    for (int i = last + 1; i < expectedEnd; i++) {
                        String uri = browser.adapter.getItem(i).coverUri;
                        for (ThumbnailLoader.Request req : loader.requests.values()) {
                            if (req.prefetch && uri.equals(req.uri)) {
                                enqueued++;
                                break;
                            }
                        }
                    }
                }
                assertEquals("AlbumBrowser onScrolled(dy>0) must prefetch cols*3 covers ahead",
                        expectedEnd - (last + 1), enqueued);
            }
        } finally {
            releaseGate.countDown();
        }
    }
}
