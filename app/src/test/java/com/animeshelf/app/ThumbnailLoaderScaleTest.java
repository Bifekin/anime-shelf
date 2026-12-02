package com.animeshelf.app;

import android.content.Context;
import android.graphics.Bitmap;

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
            ThumbnailLoader.INSTANCE.workers.shutdownNow();
            ThumbnailLoader.INSTANCE.diskWorkers.shutdownNow();
            ThumbnailLoader.INSTANCE.videoWorkers.shutdownNow();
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
}
