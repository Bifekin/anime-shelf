package com.animeshelf.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.widget.ImageView;
import java.lang.ref.WeakReference;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class ThumbnailLoaderScaleTest {
    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        resetLoader();
    }

    @After
    public void tearDown() {
        resetLoader();
    }

    private void resetLoader() {
        if (ThumbnailLoader.INSTANCE != null) {
            ThumbnailLoader.INSTANCE.details.shutdown();
            ThumbnailLoader.INSTANCE.workers.shutdownNow();
            ThumbnailLoader.INSTANCE.diskWorkers.shutdownNow();
            ThumbnailLoader.INSTANCE.diskWriteWorkers.shutdownNow();
            ThumbnailLoader.INSTANCE.videoWorkers.shutdownNow();
            ThumbnailLoader.INSTANCE.clearPendingDeliveries();
            ThumbnailLoader.INSTANCE.main.removeCallbacksAndMessages(null);
            ThumbnailLoader.INSTANCE = null;
        }
        File disk = new File(context.getCacheDir(), "thumbnails-v2");
        deleteRecursive(disk);
    }

    private static void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteRecursive(child);
        }
        file.delete();
    }

    private ThumbnailLoader.Request register(ThumbnailLoader loader,String uri,boolean prefetch){
        String key=ThumbnailLoader.key(uri,160,"",false);
        var request=loader.new Request(key,uri,160,false,prefetch,true);
        synchronized(loader.requests){loader.requests.put(key,request);}
        return request;
    }

    @Test public void publicationUsesInvalidationLockForBothDecodePaths()throws Exception{
        var loader=ThumbnailLoader.get(context);
        // Observe the exact memory.put boundary rather than racing two threads on a timer.
        List<Boolean> publishedUnderLock=new ArrayList<>();
        var cache=new android.util.LruCache<String,Bitmap>(16){
            @Override protected int sizeOf(String key,Bitmap bitmap){
                publishedUnderLock.add(Thread.holdsLock(loader.requests));
                return 1;
            }
        };
        org.robolectric.util.ReflectionHelpers.setField(loader,"memory",cache);
        Bitmap sample=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888);
        for(int i=0;i<2;i++){
            var request=register(loader,"content://publication/"+i,true);
            File file=new File(loader.disk,ThumbnailLoader.cacheName(request.uri,request.key));
            try(var out=Files.newOutputStream(file.toPath())){
                assertTrue(sample.compress(Bitmap.CompressFormat.PNG,100,out));
            }
            if(i==0)loader.new DiskProbe(request).run();else request.run();
            assertNotNull(loader.memory.get(request.key));
        }
        System.out.println("THUMB publicationLocks="+publishedUnderLock);
        assertEquals(List.of(true,true),publishedUnderLock);
        assertTrue(loader.requests.isEmpty());assertTrue(loader.pendingDeliveries.isEmpty());
        loader.invalidateUri("content://publication/0");
        assertEquals(1,cache.size());
    }

    @Test public void publicationBurstSkipsInvisibleAndStaleRequests(){
        var loader=ThumbnailLoader.get(context);
        Bitmap sample=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888);
        for(int i=0;i<1000;i++){
            var r=register(loader,"content://burst/"+i,true);
            switch(i%5){
                case 0: r.deliver(sample);break;
                case 1: r.cancel.cancel();r.deliver(sample);break;
                case 2:
                    var next=register(loader,r.uri,true);
                    r.deliver(sample);
                    assertSame(next,loader.requests.get(r.key));
                    loader.requests.remove(r.key);
                    break;
                case 3: r.deliver(null);break;
                default: r.prefetch=false;r.views.add(new WeakReference<>(null));r.deliver(sample);
            }
        }
        System.out.println("THUMB completions=1000 pending="+loader.pendingDeliveries.size()
                +" active="+loader.requests.size()+" scheduled="+loader.deliveryDrainScheduled);
        assertTrue(loader.pendingDeliveries.isEmpty());
        assertTrue(loader.requests.isEmpty());assertFalse(loader.deliveryDrainScheduled);
        var visible=register(loader,"content://burst/visible",false);
        ImageView target=new ImageView(context);
        loader.loadUri(visible.uri,false,target,160);
        visible.deliver(sample);
        assertEquals(1,loader.pendingDeliveries.size());
        loader.drainDeliveryQueue();
        assertSame(sample,((BitmapDrawable)target.getDrawable()).getBitmap());
    }

    @Test public void mediaBindConsultsMemoryOnceAndRecyclingOnlyDetachesItsOwnView(){
        var loader=ThumbnailLoader.get(context);
        var first=new MediaAdapter.FadeImageView(context);
        var second=new MediaAdapter.FadeImageView(context);
        String uri="content://publication/fades";
        Bitmap result=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888);
        var shared=register(loader,uri,true);
        int before=loader.memory.missCount();
        loader.loadUri(uri,false,first,160);
        assertEquals(before+1,loader.memory.missCount());
        loader.loadUri(uri,false,second,160);
        assertEquals(before+2,loader.memory.missCount());
        loader.cancel(first);
        first.setImageDrawable(null);
        shared.deliver(result);
        loader.drainDeliveryQueue();
        assertNull(first.getDrawable());
        assertSame(result,((BitmapDrawable)second.getDrawable()).getBitmap());
        assertEquals(1f,second.getAlpha(),0);
        int hits=loader.memory.hitCount();
        loader.loadUri(uri,false,first,160);
        assertEquals(hits+1,loader.memory.hitCount());
        assertSame(result,((BitmapDrawable)first.getDrawable()).getBitmap());
        assertEquals(1f,first.getAlpha(),0);
        loader.loadUri(null,false,first,160);
        assertNull(first.getTag());
        assertFalse(first.getDrawable() instanceof BitmapDrawable);
    }

    @Test public void publicationPromotionCancellationAndReplacement()throws Exception{
        var loader=ThumbnailLoader.get(context);
        Bitmap old=Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888);
        Bitmap fresh=Bitmap.createBitmap(6,6,Bitmap.Config.ARGB_8888);
        String uri="content://publication/promote";
        var promoted=register(loader,uri,true);
        ImageView first=new ImageView(context),second=new ImageView(context);
        loader.loadUri(uri,false,first,160);loader.loadUri(uri,false,second,160);
        assertFalse(promoted.prefetch);
        promoted.deliver(old);
        assertEquals(1,loader.pendingDeliveries.size());
        loader.cancel(first);
        assertEquals(1,loader.pendingDeliveries.size());
        loader.drainDeliveryQueue();
        assertFalse(first.getDrawable() instanceof BitmapDrawable);
        assertSame(old,((BitmapDrawable)second.getDrawable()).getBitmap());
        loader.invalidateUri(uri);
        var canceled=register(loader,uri,false);
        loader.loadUri(uri,false,first,160);canceled.deliver(old);
        loader.cancel(first);
        assertTrue(loader.pendingDeliveries.isEmpty());
        loader.invalidateUri(uri);
        var invalidated=register(loader,uri,false);
        loader.loadUri(uri,false,first,160);invalidated.deliver(old);
        loader.invalidateUri(uri);
        assertTrue(loader.pendingDeliveries.isEmpty());
        var current=register(loader,uri,false);
        loader.loadUri(uri,false,first,160);
        invalidated.deliver(old);
        assertNull(loader.memory.get(current.key));
        assertSame(current,loader.requests.get(current.key));
        current.deliver(fresh);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertSame(fresh,((BitmapDrawable)first.getDrawable()).getBitmap());
        assertTrue(loader.requests.isEmpty());assertFalse(loader.deliveryDrainScheduled);
    }

    @Test public void publicationRetaggedViewsConsumeBudgetAndDoNotStarveVisibleWork(){
        var loader=ThumbnailLoader.get(context);
        Bitmap sample=Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888);
        ImageView[] tiles=new ImageView[5];
        for(int i=0;i<tiles.length;i++){
            var request=register(loader,"content://retag/"+i,false);
            tiles[i]=new ImageView(context);
            loader.loadUri(request.uri,false,tiles[i],160);
            request.deliver(sample);
            if(i<4)tiles[i].setTag(null);
        }
        loader.drainDeliveryQueue();
        assertEquals(1,loader.pendingDeliveries.size());
        for(ImageView tile:tiles)assertFalse(tile.getDrawable() instanceof BitmapDrawable);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertSame(sample,((BitmapDrawable)tiles[4].getDrawable()).getBitmap());
        assertTrue(loader.requests.isEmpty());
    }

    @Test public void publicationPrefetchHitRebindAndVideoRelocation()throws Exception{
        var loader=ThumbnailLoader.get(context);
        Bitmap sample=Bitmap.createBitmap(6,6,Bitmap.Config.ARGB_8888);
        var prefetched=register(loader,"content://prefetched/hit",true);
        prefetched.deliver(sample);
        ImageView tile=new ImageView(context);
        var previous=register(loader,"content://prefetched/previous",false);
        loader.loadUri(previous.uri,false,tile,160);
        previous.deliver(Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888));
        loader.loadUri(prefetched.uri,false,tile,160);
        assertSame(sample,((BitmapDrawable)tile.getDrawable()).getBitmap());
        assertTrue(loader.pendingDeliveries.isEmpty());assertFalse(loader.deliveryDrainScheduled);
        assertTrue(loader.requests.isEmpty());
        String from="content://video/source",to="content://video/destination",version="12:34:f500";
        String oldKey=ThumbnailLoader.key(from,320,version,true);
        String newKey=ThumbnailLoader.key(to,320,version,true);
        loader.memory.put(oldKey,sample);
        ThumbnailLoader.relocateCache(context,List.of(new ThumbnailLoader.UriMove(from,to,version,true)));
        loader.diskWriteWorkers.submit(()->{}).get(5,TimeUnit.SECONDS);
        assertNull(loader.memory.get(oldKey));
        assertSame(sample,loader.memory.get(newKey));
        assertNull(loader.memory.get(ThumbnailLoader.key(to,320,"12:34",true)));
        loader.invalidateUri(to);
        assertNull(loader.memory.get(newKey));
    }

    @Test public void categoryPrefixIgnoresLargerPickedFrame() throws Exception {
        var loader=ThumbnailLoader.get(context);
        String uri="content://media/external/video/media/929";
        String first=ThumbnailLoader.cacheName(uri,ThumbnailLoader.key(uri,320,"77:99",true));
        String picked=ThumbnailLoader.cacheName(uri,ThumbnailLoader.key(uri,320,"77:99:f12500",true));
        File original=new File(loader.disk,first);
        File custom=new File(loader.disk,picked);
        Files.write(original.toPath(),new byte[20]);
        Files.write(custom.toPath(),new byte[200]);
        synchronized(loader.diskLock){
            loader.diskIndexed=true;
            loader.indexEntryLocked(first,20);
            loader.indexEntryLocked(picked,200);
        }
        String[] matched=new String[1];
        File chosen=org.robolectric.util.ReflectionHelpers.callInstanceMethod(loader,"findBestPrefixCacheFile",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(String.class,uri),
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(String[].class,matched));
        assertEquals(original,chosen);
        assertEquals(first,matched[0]);
    }

    @Test public void pickedFrameHasAnIsolatedKeyAndUsesMicroseconds() throws Exception {
        var video=new Models.MediaItem();
        video.uri="content://movie/part:f777@video";
        video.video=true;
        video.dateModified=77;
        video.size=99;
        assertEquals("77:99",ThumbnailLoader.mediaVersion(video));
        String first=ThumbnailLoader.key(video.uri,160,ThumbnailLoader.mediaVersion(video),true);
        assertEquals(0,ThumbnailLoader.frameMillis(first));
        video.coverFrameMs=12500;
        assertEquals("77:99:f12500",ThumbnailLoader.mediaVersion(video));
        String picked=ThumbnailLoader.key(video.uri,160,ThumbnailLoader.mediaVersion(video),true);
        assertEquals(12500,ThumbnailLoader.frameMillis(picked));
        assertTrue(ThumbnailLoader.cacheName(video.uri,picked).endsWith(".frame.webp"));
        assertFalse(ThumbnailLoader.cacheName(video.uri,first).endsWith(".frame.webp"));
        var uri=android.net.Uri.parse(video.uri);
        var source=org.robolectric.shadows.util.DataSource.toDataSource(context,uri);
        Bitmap frame=Bitmap.createBitmap(160,90,Bitmap.Config.ARGB_8888);
        org.robolectric.shadows.ShadowMediaMetadataRetriever.addScaledFrame(source,12500000L,160,160,frame);
        var loader=ThumbnailLoader.get(context);
        assertSame(frame,loader.decode(video.uri,160,new android.os.CancellationSignal(),true,video.coverFrameMs));
        org.robolectric.shadows.ShadowMediaMetadataRetriever.addScaledFrame(source,12500000L,640,640,frame);
        try(var previews=new ViewerPreviews(context,()->{})){
            assertSame(frame,previews.decode(video,new android.os.CancellationSignal()));
        }
        video.video=false;
        String photo=ThumbnailLoader.mediaVersion(video);
        video.coverFrameMs=0;
        assertEquals(photo,ThumbnailLoader.mediaVersion(video));
    }

    @Test public void videoFrameMigrationPreservesOtherRowsAndCategoryCaches() throws Exception {
        new ActivitySmokeTest().setup();
        AppDatabase db=AppDatabase.get(context);
        var sql=db.getWritableDatabase();
        var video=new Models.MediaItem();
        video.uri="content://movie/1";video.name="a.mp4";video.video=true;video.dateModified=78;
        long id=db.upsertMedia(video);
        video.uri="content://movie/2";video.name="b.mp4";
        long other=db.upsertMedia(video);
        try(var old=android.database.sqlite.SQLiteDatabase.create(null)){
            old.execSQL("CREATE TABLE media(id INTEGER PRIMARY KEY,is_video INTEGER)");
            old.setVersion(31);
            db.onUpgrade(old,31,32);
            old.execSQL("INSERT INTO media(id,is_video) VALUES(1,1)");
            AppDatabase.ensureVideoCoverFrame(old);
            assertEquals(0,android.database.DatabaseUtils.longForQuery(old,
                    "SELECT cover_frame_ms FROM media WHERE id=1",null));
        }
        AppDatabase.ensureVideoCoverFrame(sql);
        assertEquals(0,db.getMedia(id).coverFrameMs);
        sql.execSQL("INSERT INTO albums(id,name) VALUES(991,'Frame')");
        sql.execSQL("INSERT INTO album_stats_cache(album_id,cover_media_id,cover_uri) VALUES(991,?,'A')",new Object[]{id});
        sql.execSQL("INSERT INTO folder_stats_cache(folder_path,volume,cover_media_id,cover_uri) VALUES('Frame','primary',?,'F')",new Object[]{id});
        long revision=LibrarySchema.readLibraryRevision(sql);
        db.setVideoCoverFrame(id,12500);
        assertEquals(12500,db.getMedia(id).coverFrameMs);
        assertEquals(12500,db.windowMedia("media m"," WHERE m.id=?",new String[]{""+id}).get(0).coverFrameMs);
        assertEquals(78,db.getMedia(id).dateModified);
        assertEquals(0,db.getMedia(other).coverFrameMs);
        assertEquals(revision,LibrarySchema.readLibraryRevision(sql));
        assertEquals(1,android.database.DatabaseUtils.longForQuery(sql,
                "SELECT count(*) FROM album_stats_cache WHERE cover_media_id=? AND cover_uri='A'",new String[]{""+id}));
        assertEquals(1,android.database.DatabaseUtils.longForQuery(sql,
                "SELECT count(*) FROM folder_stats_cache WHERE cover_media_id=? AND cover_uri='F'",new String[]{""+id}));
        db.setVideoCoverFrame(id,0);
        assertEquals(0,db.getMedia(id).coverFrameMs);
    }

    @Test public void indexScanPreservesInProgressWriteButRemovesAbandonedTemp() throws Exception {
        ThumbnailLoader loader=ThumbnailLoader.get(context);
        loader.diskCacheStats();
        String uri="content://concurrent-test/first.jpg";
        String key=ThumbnailLoader.key(uri,160,"test",false);
        File target=loader.cacheFile(ThumbnailLoader.cacheName(uri,key));
        var parent=java.util.Objects.requireNonNull(target.getParentFile()).toPath();
        Files.createDirectories(parent);
        var abandoned=Files.createFile(parent.resolve("orphan.tmp"));
        var request=loader.new Request(key,uri,160);
        Bitmap bitmap=Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888);
        ExecutorService writer=Executors.newSingleThreadExecutor();
        try(var watch=parent.getFileSystem().newWatchService()){
            parent.register(watch,java.nio.file.StandardWatchEventKinds.ENTRY_CREATE);
            Future<?> write;
            synchronized(loader.diskLock){
                // Hold publication, but let the encoder create its private temporary file.
                write=writer.submit(()->{loader.writeDisk(request,bitmap,target);return null;});
                var change=watch.poll(10,TimeUnit.SECONDS);
                assertNotNull("WebP writer must create a temporary file before publishing",change);
                var event=change.pollEvents().get(0);
                var temp=parent.resolve((java.nio.file.Path)event.context());
                assertTrue(temp.toString().endsWith(".tmp"));
                loader.diskIndexed=false;
                assertEquals(0,loader.diskCacheStats()[1]);
                assertFalse(Files.exists(abandoned));
                assertTrue("Indexing removed an active write",Files.exists(temp));
            }
            write.get(10,TimeUnit.SECONDS);
            assertTrue(target.length()>0);
            assertEquals(1,loader.diskCacheStats()[1]);
        }finally{
            writer.shutdownNow();
            bitmap.recycle();
        }
    }

    @Test
    public void editedImageInvalidatesSameSizeAndTimestampVariants() throws Exception {
        ThumbnailLoader loader = ThumbnailLoader.get(context);
        Models.MediaItem image = new Models.MediaItem();
        image.uri = "file:///Pictures/edited.jpg";
        image.dateModified = 1700000000000L;
        image.size = 4096;
        image.width = 640;
        image.height = 480;

        String first = ThumbnailLoader.key(image.uri, 320, ThumbnailLoader.mediaVersion(image), false);
        Bitmap old = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        loader.memory.put(first, old);
        File webp = loader.cacheFile(ThumbnailLoader.cacheName(image.uri, first));
        loader.writeDisk(loader.new Request(first,image.uri,320),old,webp);
        assertSame(old,loader.peek(image,320));
        assertTrue(webp.isFile());

        image.hash = "a".repeat(64);
        assertNull(loader.peek(image,320));
        loader.invalidateUri(image.uri);
        assertNull(loader.memory.get(first));
        assertFalse(webp.exists());
    }

    @Test
    public void hiddenVideoKeepsItsMemoryAndWebpThumbnailInBothDirections() throws Exception {
        ThumbnailLoader loader = ThumbnailLoader.get(context);
        Models.MediaItem video = new Models.MediaItem();
        video.video = true;
        video.uri = "file:///Pictures/movie.mp4";
        video.dateModified = 1700000000000L;
        video.size = 420;
        String visible = video.uri;
        String hidden = "file:///Pictures/.AnimeShelfHidden/12/12.asvid";
        String version = video.dateModified + ":" + video.size;
        assertTrue(ThumbnailLoader.isLikelyVideoUri(hidden));

        for (int edge : new int[]{200, 320, 512}) {
            String key = ThumbnailLoader.key(visible, edge, version, true);
            Bitmap bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
            loader.memory.put(key, bitmap);
            File cache = loader.cacheFile(ThumbnailLoader.cacheName(visible, key));
            loader.writeDisk(loader.new Request(key, visible, edge, true), bitmap, cache);
            assertTrue(cache.isFile());
        }
        for (String target : new String[]{hidden, visible}) {
            String source = video.uri;
            Bitmap cached = loader.peek(video, 320);
            assertNotNull(cached);
            ThumbnailLoader.relocateCache(context,
                    List.of(new ThumbnailLoader.UriMove(source, target, video.dateModified, video.size, true)));
            assertNull(loader.peek(video, 320));
            video.uri = target;
            assertSame(cached, loader.peek(video, 320));
            loader.diskWriteWorkers.submit(() -> {}).get(5, TimeUnit.SECONDS);
            for (int edge : new int[]{200, 320, 512}) {
                String previous = ThumbnailLoader.key(source, edge, version, true);
                String next = ThumbnailLoader.key(target, edge, version, true);
                assertFalse(loader.cacheFile(ThumbnailLoader.cacheName(source, previous)).exists());
                assertTrue(loader.cacheFile(ThumbnailLoader.cacheName(target, next)).length() > 0);
            }
        }
        assertEquals(0, loader.videoWorkers.getTaskCount());
    }

    @Test
    public void invalidateWithTenThousandEntriesSkipsDirectoryScanAndFinishesUnder10ms() throws Exception {
        ThumbnailLoader loader = ThumbnailLoader.get(context);
        // Ensure startup disk index has completed deterministically
        loader.diskCacheStats();

        String targetUri = "content://scale-test/target-image-5000.png";
        String targetKey160 = ThumbnailLoader.key(targetUri, 160, "1000:2048", false);
        String targetKey320 = ThumbnailLoader.key(targetUri, 320, "1000:2048", false);
        String targetName160 = ThumbnailLoader.cacheName(targetUri, targetKey160);
        String targetName320 = ThumbnailLoader.cacheName(targetUri, targetKey320);

        File targetFile160 = loader.cacheFile(targetName160);
        File targetFile320 = loader.cacheFile(targetName320);
        assertEquals(targetName160.substring(0, 2), targetFile160.getParentFile().getName());
        assertTrue(targetFile160.getParentFile().mkdirs() || targetFile160.getParentFile().isDirectory());
        Files.write(targetFile160.toPath(), new byte[]{1, 2, 3, 4});
        Files.write(targetFile320.toPath(), new byte[]{5, 6, 7, 8});

        String keepUri = "content://scale-test/keep-image.png";
        String keepName = ThumbnailLoader.cacheName(keepUri, ThumbnailLoader.key(keepUri, 160, "1:1", false));
        File keepFile = loader.cacheFile(keepName);
        assertTrue(keepFile.getParentFile().mkdirs() || keepFile.getParentFile().isDirectory());
        Files.write(keepFile.toPath(), new byte[]{9, 10});

        // Simulate 10,000 indexed cache entries across 256 shards in memory
        synchronized (loader.diskLock) {
            loader.diskIndexed = true;
            loader.indexEntryLocked(targetName160, 4L);
            loader.indexEntryLocked(targetName320, 4L);
            loader.indexEntryLocked(keepName, 2L);
            for (int i = 0; i < 9_997; i++) {
                String shard = String.format("%02x", i & 0xff);
                String fakePrefix = shard + String.format("%062x", i + 1);
                String fakeName = fakePrefix + "-" + String.format("%064x", i + 100_000) + ".webp";
                loader.indexEntryLocked(fakeName, 1024L);
            }
            assertEquals(10_000, loader.diskIndex.size());
        }

        int scansBefore = loader.directoryScanCount.get();
        long startNs = System.nanoTime();
        ThumbnailLoader.invalidate(context, Collections.singletonList(targetUri));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);

        assertEquals("invalidate() must not trigger full directory scan when indexed",
                scansBefore, loader.directoryScanCount.get());
        System.out.println("THUMB10K invalidateMs="+elapsedMs);
        assertTrue("invalidate() over 10,000 entries must finish < 10ms, actual=" + elapsedMs + "ms",
                elapsedMs < 10L);
        assertFalse("Target 160px thumbnail must be deleted", targetFile160.exists());
        assertFalse("Target 320px thumbnail must be deleted", targetFile320.exists());
        assertTrue("Unrelated thumbnail must remain untouched", keepFile.exists());
        assertEquals(9_998, loader.diskCacheStats()[1]);
    }

    @Test
    public void concurrentShardedWritesLeaveNoDeadlockAndNoTempFiles() throws Exception {
        ThumbnailLoader loader = ThumbnailLoader.get(context);
        loader.diskCacheStats();

        int threadCount = 8;
        int writesPerThread = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        List<File> writtenFiles = Collections.synchronizedList(new ArrayList<>());

        try {
            for (int t = 0; t < threadCount; t++) {
                final int tid = t;
                futures.add(pool.submit(() -> {
                    Bitmap bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888);
                    try {
                        assertTrue(startGate.await(5, TimeUnit.SECONDS));
                        for (int i = 0; i < writesPerThread; i++) {
                            String uri = "content://concurrent-test/" + tid + "/" + i + ".png";
                            String key = ThumbnailLoader.key(uri, 160, "100:" + i, false);
                            String name = ThumbnailLoader.cacheName(uri, key);
                            File target = loader.cacheFile(name);
                            ThumbnailLoader.Request req = loader.new Request(key, uri, 160);
                            loader.writeDisk(req, bmp, target);
                            writtenFiles.add(target);
                        }
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    } finally {
                        bmp.recycle();
                    }
                }));
            }
            startGate.countDown();
            for (Future<?> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(threadCount * writesPerThread, writtenFiles.size());
        for (File f : writtenFiles) {
            assertTrue("Expected sharded cache file to exist: " + f, f.isFile());
            assertTrue("Expected non-empty WebP payload: " + f, f.length() > 0);
            String shardDir = f.getParentFile().getName();
            assertTrue("Expected 2-hex-char shard directory, got: " + shardDir,
                    ThumbnailLoader.isShardDirName(shardDir));
            assertEquals(f.getName().substring(0, 2), shardDir);
        }

        // Verify zero leftover .tmp files anywhere under thumbnails-v2
        List<File> leftoverTemps = new ArrayList<>();
        collectTempFiles(loader.disk, leftoverTemps);
        assertTrue("No .tmp files may remain after concurrent writes: " + leftoverTemps,
                leftoverTemps.isEmpty());
        assertEquals(threadCount * writesPerThread, loader.diskCacheStats()[1]);
    }

    @Test
    public void legacyFlatAndOpaqueFilesAreLazilyCleanedOnInvalidate() throws Exception {
        String uri = "content://legacy-cleanup/sample.png";
        String hash = StorageAccess.hash(uri.getBytes(StandardCharsets.UTF_8));
        File disk = new File(context.getCacheDir(), "thumbnails-v2");
        assertTrue(disk.mkdirs() || disk.isDirectory());

        File legacyFlat = new File(disk, hash + "-" + StorageAccess.hash("k".getBytes(StandardCharsets.UTF_8)) + ".webp");
        File legacyOpaque = new File(disk, hash + ".webp");
        Files.write(legacyFlat.toPath(), new byte[]{1, 2, 3});
        Files.write(legacyOpaque.toPath(), new byte[]{4, 5, 6});

        ThumbnailLoader loader = ThumbnailLoader.get(context);
        loader.diskCacheStats();
        assertTrue(loader.hasLegacyFiles);

        int scansBefore = loader.directoryScanCount.get();
        ThumbnailLoader.invalidate(context, Collections.singletonList(uri));
        assertEquals(scansBefore, loader.directoryScanCount.get());
        assertFalse(legacyFlat.exists());
        assertFalse(legacyOpaque.exists());
        assertFalse(loader.hasLegacyFiles);
    }

    private static void collectTempFiles(File dir, List<File> out) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) collectTempFiles(child, out);
            else if (child.getName().endsWith(".tmp")) out.add(child);
        }
    }

    @Test
    public void placeholderDrawableIsReusedAcrossCalls() {
        ThumbnailLoader loader = ThumbnailLoader.get(context);
        android.graphics.drawable.ColorDrawable first = loader.placeholderDrawable(context);
        android.graphics.drawable.ColorDrawable second = loader.placeholderDrawable(context);
        assertNotNull(first);
        assertSame("Placeholder ColorDrawable must be reused for identical theme color", first, second);
        assertEquals(context.getColor(R.color.media_placeholder), first.getColor());
    }

    @Test
    public void priorityPoolOrdersVisibleLifoAheadOfPrefetchAndEvictsLowestPriorityWhenFull() throws Exception {
        ThumbnailLoader loader = ThumbnailLoader.get(context);
        java.util.concurrent.ThreadPoolExecutor pool = loader.newBoundedPool(1, 3);
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch allExecuted = new CountDownLatch(3);

        try {
            // Occupy the single worker thread so queued tasks build up deterministically
            pool.execute(() -> {
                workerStarted.countDown();
                try {
                    assertTrue(releaseWorker.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(workerStarted.await(5, TimeUnit.SECONDS));

            // Create 2 prefetch + 2 visible tasks (increasing sequence numbers)
            ThumbnailLoader.Request p1 = loader.new Request("p1", "content://p1", 160, false, true) {
                @Override public void run() { order.add("p1"); allExecuted.countDown(); }
            };
            ThumbnailLoader.Request p2 = loader.new Request("p2", "content://p2", 160, false, true) {
                @Override public void run() { order.add("p2"); allExecuted.countDown(); }
            };
            ThumbnailLoader.Request v1 = loader.new Request("v1", "content://v1", 160, false, false) {
                @Override public void run() { order.add("v1"); allExecuted.countDown(); }
            };
            ThumbnailLoader.Request v2 = loader.new Request("v2", "content://v2", 160, false, false) {
                @Override public void run() { order.add("v2"); allExecuted.countDown(); }
            };
            ThumbnailLoader.Request p3Overflow = loader.new Request("p3", "content://p3", 160, false, true) {
                @Override public void run() { order.add("p3"); allExecuted.countDown(); }
            };

            pool.execute(p1);
            pool.execute(p2);
            pool.execute(v1);
            assertEquals(3, pool.getQueue().size());

            // Submitting v2 overflows queueCapacity=3: must evict oldest lowest-priority prefetch (p1), NOT v1
            pool.execute(v2);
            assertTrue("Oldest prefetch p1 must be cancelled on eviction", p1.cancel.isCanceled());
            assertFalse("Visible task v1 must not be evicted", v1.cancel.isCanceled());
            assertFalse("Newest visible task v2 must not be evicted", v2.cancel.isCanceled());

            // Submitting another prefetch while queue is full must drop incoming prefetch immediately
            pool.execute(p3Overflow);
            assertTrue("Incoming prefetch must be dropped when queue is full", p3Overflow.cancel.isCanceled());

            releaseWorker.countDown();
            assertTrue(allExecuted.await(5, TimeUnit.SECONDS));
            assertEquals("Execution order must be visible LIFO (v2, v1) ahead of prefetch (p2)",
                    java.util.Arrays.asList("v2", "v1", "p2"), order);
        } finally {
            releaseWorker.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    public void actionSnackbarUsesThemeTokenAndAvoidsVisibleBottomChrome() {
        try (org.robolectric.android.controller.ActivityController<MainActivity> host =
                     org.robolectric.Robolectric.buildActivity(MainActivity.class).setup().visible()) {
            MainActivity activity = host.get();
            android.view.View bottomNav = activity.findViewById(R.id.bottomNav);
            assertNotNull(bottomNav);
            bottomNav.setVisibility(android.view.View.VISIBLE);
            bottomNav.layout(0, 0, 1080, 140);

            android.view.View bar = ActionSnackbar.show(activity, "已移入回收站", "撤销", 0L, () -> {});
            assertNotNull(bar);
            android.widget.FrameLayout.LayoutParams lp =
                    (android.widget.FrameLayout.LayoutParams) bar.getLayoutParams();
            assertTrue("Snackbar bottomMargin must clear visible bottomNav height (140px), got " + lp.bottomMargin,
                    lp.bottomMargin >= 140);
            assertTrue(bar.getBackground() instanceof android.graphics.drawable.GradientDrawable);
            ActionSnackbar.dismiss(activity);
        }
    }
}
