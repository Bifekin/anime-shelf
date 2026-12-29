package com.animeshelf.app;

import com.animeshelf.app.imagesearch.*;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.util.List;
import java.util.Random;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ImageSearchVectorCacheTest {
    private Context context;
    private AppDatabase db;
    private ImageSearchIndex index;
    private ImageSearchEngine engine;
    private final LibraryQuery fullLibrary = new LibraryQuery();

    @Before
    public void setup() throws Exception {

        new ActivitySmokeTest().setup();
        context = RuntimeEnvironment.getApplication();
        db = AppDatabase.get(context);
        index = new ImageSearchIndex(db);
        engine = new ImageSearchEngine(context);
    }

    private record RichFixture(File file, ImageSearchIndex.Features features) {}

    /** Generates a real high-detail PNG file whose VisualFingerprint has many corners (summary.length > 144). */
    private RichFixture createRichFixture(String name, String digest, long seed) throws Exception {
        Random random = new Random(seed);
        int w = 160, h = 160;
        int[] rgb = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int checker = (((x / 8) ^ (y / 8)) & 1) == 0 ? 220 : 30;
                int noise = random.nextInt(35);
                int r = Math.min(255, checker + noise);
                int g = Math.min(255, (checker ^ ((int) seed & 0x7f)) + noise);
                int b = Math.min(255, ((x * 3 + y * 5) & 0xff));
                rgb[y * w + x] = 0xff000000 | (r << 16) | (g << 8) | b;
            }
        }
        File file = File.createTempFile(name, ".png", context.getCacheDir());
        Bitmap bmp = Bitmap.createBitmap(rgb, w, h, Bitmap.Config.ARGB_8888);
        try (FileOutputStream fos = new FileOutputStream(file)) {
            assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, fos));
        } finally {
            bmp.recycle();
        }
        VisualFingerprint fp = new VisualFingerprint(new VisualFingerprint.Frame(w, h, rgb));
        byte[] summary = fp.summary();
        assertTrue("Expected rich image to contain corner bands (summary > 144 bytes)",
                summary.length > ImageSearchVectorCache.MIN_SUMMARY_BYTES);
        byte[] dino = new byte[ImageSearchModel.DIMS * ImageSearchModel.BLOCKS];
        byte[] sscd = new byte[ImageSearchIndex.SSCD_DIMS];
        random.nextBytes(dino);
        random.nextBytes(sscd);
        return new RichFixture(file, new ImageSearchIndex.Features(digest, summary, fp.local(), dino, sscd));
    }

    private Models.MediaItem insertImage(String name, String directory, File file, long modified) {
        Models.MediaItem media = new Models.MediaItem();
        media.name = name + ".png";
        media.uri = Uri.fromFile(file).toString();
        media.relativePath = directory;
        media.dateModified = modified;
        media.size = file.length();
        media.width = 160;
        media.height = 160;
        return db.getMedia(db.upsertMedia(media));
    }

    private File copyToNewFile(File src, String prefix) throws Exception {
        File dst = File.createTempFile(prefix, ".png", context.getCacheDir());
        java.nio.file.Files.copy(src.toPath(), dst.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        return dst;
    }

    @Test
    public void fullLibrarySearchFindsAllCopiedCornerRichImagesViaMmapCache() throws Exception {
        int pairs = 10;
        Models.MediaItem[] originals = new Models.MediaItem[pairs];
        Models.MediaItem[] copies = new Models.MediaItem[pairs];

        for (int i = 0; i < pairs; i++) {
            String sha = String.format("sha256-copy-pair-%02d-abcdef0123456789", i);
            RichFixture fixture = createRichFixture("pair_" + i + "_", sha, 1000L + i * 97L);
            File copyFile = copyToNewFile(fixture.file(), "pair_copy_" + i + "_");
            originals[i] = insertImage("orig_" + i, "Pictures/Source/", fixture.file(), 1000 + i);
            copies[i] = insertImage("copy_" + i, "Pictures/Copied/", copyFile, 2000 + i);
            assertNotEquals(originals[i].id, copies[i].id);
            assertTrue(index.save(originals[i], fixture.features()));
            assertTrue(index.save(copies[i], fixture.features()));
        }

        // Verify ASV2 cache includes ALL 20 corner-rich images (ASV1 bug skipped every image with summary > 144)
        MappedByteBuffer mapped = ImageSearchVectorCache.openReady(context, index, () -> false);
        assertNotNull("Expected mmap vector cache to be built", mapped);
        assertEquals(ImageSearchVectorCache.MAGIC, mapped.getInt(0));
        assertEquals(pairs * 2, mapped.getInt(4));

        // Every single original image must find its copied twin in full-library search
        for (int i = 0; i < pairs; i++) {
            List<ImageSearchEngine.Hit> hits = engine.search(
                    Uri.parse(originals[i].uri), originals[i].id, null, fullLibrary, () -> false);
            assertFalse("Expected copy hit for pair " + i, hits.isEmpty());
            assertEquals("Copied image must be top hit for pair " + i, copies[i].id, hits.get(0).media().id);
            assertTrue("Copied image must be marked same=true for pair " + i, hits.get(0).same());
            assertEquals("文件内容一致", hits.get(0).evidence());
        }
    }

    @Test
    public void fullLibraryMmapSearchPreservesCornerBandsForDifferentDigestVisualCopy() throws Exception {
        RichFixture fixture = createRichFixture("art_orig_", "digest-original-001", 424242L);
        File copyFile = copyToNewFile(fixture.file(), "art_reencoded_");
        // Same visual features, different file digest (e.g., EXIF/XMP modified or re-saved copy)
        ImageSearchIndex.Features reencodedFeat = new ImageSearchIndex.Features(
                "digest-reencoded-002",
                fixture.features().summary(),
                fixture.features().local(),
                fixture.features().dino(),
                fixture.features().sscd());

        Models.MediaItem orig = insertImage("art_orig", "Pictures/A/", fixture.file(), 100);
        Models.MediaItem copy = insertImage("art_reencoded", "Pictures/B/", copyFile, 200);
        assertNotEquals(orig.id, copy.id);
        assertTrue(index.save(orig, fixture.features()));
        assertTrue(index.save(copy, reencodedFeat));

        // Ensure mmap cache path is active and returns the visual copy with corner bands intact
        MappedByteBuffer mapped = ImageSearchVectorCache.openReady(context, index, () -> false);
        assertNotNull(mapped);
        assertEquals(2, mapped.getInt(4));

        VisualFingerprint qFp = new VisualFingerprint(fixture.features().summary(), fixture.features().local());
        VisualFingerprint.Similarity direct = qFp.new Lookup().compare(reencodedFeat.summary());
        assertTrue("Expected high corner similarity from preserved corner bands", direct.corners() > 0.5f);

        List<ImageSearchEngine.Hit> hits = engine.search(
                Uri.parse(orig.uri), orig.id, null, fullLibrary, () -> false);
        assertFalse("Expected visual copy hit even when file digest differs", hits.isEmpty());
        assertEquals(copy.id, hits.get(0).media().id);
        assertTrue(hits.get(0).same());
    }

    @Test
    public void addingAndIndexingCopiedImagesLaterInvalidatesCacheAndFindsThem() throws Exception {
        RichFixture fixture = createRichFixture("inc_orig_", "digest-incremental-001", 77777L);
        Models.MediaItem orig = insertImage("inc_orig", "Pictures/A/", fixture.file(), 100);
        assertTrue(index.save(orig, fixture.features()));

        // Warm cache before copying
        List<ImageSearchEngine.Hit> beforeCopy = engine.search(
                Uri.parse(orig.uri), orig.id, null, fullLibrary, () -> false);
        assertTrue(beforeCopy.isEmpty());

        // Copy image to another folder and index it
        File copyFile = copyToNewFile(fixture.file(), "inc_copy_");
        Models.MediaItem copied = insertImage("inc_copy", "Pictures/B/", copyFile, 200);
        assertNotEquals(orig.id, copied.id);
        assertTrue(index.save(copied, fixture.features()));

        // Search again in full-library scope — cache must rebuild and include the new copy
        List<ImageSearchEngine.Hit> afterCopy = engine.search(
                Uri.parse(orig.uri), orig.id, null, fullLibrary, () -> false);
        assertEquals(1, afterCopy.size());
        assertEquals(copied.id, afterCopy.get(0).media().id);
        assertTrue(afterCopy.get(0).same());
    }

    @Test
    public void staleAsv1CacheFileIsRejectedAndCleanedUp() throws Exception {
        File legacy = ImageSearchVectorCache.cacheFile(context);
        File parent = legacy.getParentFile();
        if (parent != null) parent.mkdirs();
        try (FileOutputStream fos = new FileOutputStream(legacy)) {
            ByteBuffer hdr = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
            hdr.putInt(0x41535631); // legacy "ASV1"
            hdr.putInt(0);
            hdr.putLong(FileJobs.epoch(context));
            fos.write(hdr.array());
        }
        assertTrue(legacy.exists());

        RichFixture fixture = createRichFixture("upgrade_img_", "digest-asv2-upgrade", 99999L);
        Models.MediaItem item = insertImage("upgrade_img", "Pictures/A/", fixture.file(), 100);
        assertTrue(index.save(item, fixture.features()));

        MappedByteBuffer mapped = ImageSearchVectorCache.openReady(context, index, () -> false);
        assertNotNull(mapped);
        assertEquals(ImageSearchVectorCache.MAGIC, mapped.getInt(0));
        assertEquals(1, mapped.getInt(4));
        assertFalse("Legacy ASV1 file should be deleted after ASV2 rebuild", legacy.exists());
    }

    @Test
    public void unindexedIdenticalCopyIsFoundImmediatelyWithoutModelsOrScan() throws Exception {
        RichFixture fixture = createRichFixture("unindexed_orig_", "unused", 314159L);
        File copyFile = copyToNewFile(fixture.file(), "unindexed_copy_");
        Models.MediaItem orig = insertImage("unindexed_orig", "Pictures/A/", fixture.file(), 100);
        Models.MediaItem copy = insertImage("unindexed_copy", "Pictures/B/", copyFile, 200);
        // Intentionally do NOT save anything into image_search_features and do NOT install models.
        assertEquals(new ImageSearchIndex.Coverage(2, 0), index.coverage(fullLibrary));

        List<ImageSearchEngine.Hit> hits = engine.search(
                Uri.parse(orig.uri), orig.id, null, fullLibrary, () -> false);
        assertEquals("Unindexed byte-identical copy must still be found", 1, hits.size());
        assertEquals(copy.id, hits.get(0).media().id);
        assertTrue(hits.get(0).same());
        assertEquals("文件内容一致", hits.get(0).evidence());
    }

    @Test
    public void unindexedCopyIsFoundWhenOriginalIsIndexed() throws Exception {
        RichFixture fixture = createRichFixture("partial_orig_", "unused", 271828L);
        String realSha = StorageAccess.hash(context, Uri.fromFile(fixture.file()), () -> false, new byte[64 * 1024]);
        ImageSearchIndex.Features indexedFeat = new ImageSearchIndex.Features(
                realSha, fixture.features().summary(), fixture.features().local(),
                fixture.features().dino(), fixture.features().sscd());
        File copyFile = copyToNewFile(fixture.file(), "partial_copy_");
        Models.MediaItem orig = insertImage("partial_orig", "Pictures/A/", fixture.file(), 100);
        Models.MediaItem copy = insertImage("partial_copy", "Download/New/", copyFile, 200);
        assertTrue(index.save(orig, indexedFeat));
        // copy is NOT indexed yet!
        assertEquals(new ImageSearchIndex.Coverage(2, 1), index.coverage(fullLibrary));

        List<ImageSearchEngine.Hit> hits = engine.search(
                Uri.parse(orig.uri), orig.id, null, fullLibrary, () -> false);
        assertEquals(1, hits.size());
        assertEquals(copy.id, hits.get(0).media().id);
        assertTrue(hits.get(0).same());
        assertEquals("文件内容一致", hits.get(0).evidence());
    }

    @Test
    public void flatPixelIdenticalImageWithDifferentDigestStillQualifiesAsSameCopy() throws Exception {
        int w = 80, h = 80;
        int[] solid = new int[w * h];
        java.util.Arrays.fill(solid, 0xffddeeff);
        VisualFingerprint fp = new VisualFingerprint(new VisualFingerprint.Frame(w, h, solid));
        byte[] dino = new byte[ImageSearchModel.DIMS * ImageSearchModel.BLOCKS];
        byte[] sscd = new byte[ImageSearchIndex.SSCD_DIMS];
        dino[0] = 127;
        sscd[0] = 127;
        Models.MediaItem orig = insertImage("flat_orig", "Pictures/A/",
                File.createTempFile("flat_o_", ".png", context.getCacheDir()), 100);
        Models.MediaItem reencoded = insertImage("flat_reenc", "Pictures/B/",
                File.createTempFile("flat_r_", ".png", context.getCacheDir()), 200);
        assertTrue(index.save(orig, new ImageSearchIndex.Features("sha-flat-1", fp.summary(), fp.local(), dino, sscd)));
        assertTrue(index.save(reencoded, new ImageSearchIndex.Features("sha-flat-2", fp.summary(), fp.local(), dino, sscd)));

        List<ImageSearchEngine.Hit> hits = engine.search(
                Uri.parse(orig.uri), orig.id, null, fullLibrary, () -> false);
        assertEquals(1, hits.size());
        assertEquals(reencoded.id, hits.get(0).media().id);
        assertTrue("Pixel-identical copy with strong SSCD must be marked same=true", hits.get(0).same());
        assertEquals("画面特征一致 · 疑似同图", hits.get(0).evidence());
        assertEquals("疑似",hits.get(0).badgeLabel());
    }

    @Test
    public void alignmentDecodeFailureDoesNotDropValidVisualCandidate() throws Exception {
        RichFixture fixture = createRichFixture("align_orig_", "sha-align-1", 55555L);
        Models.MediaItem orig = insertImage("align_orig", "Pictures/A/", fixture.file(), 100);
        // Create candidate pointing to a non-existent URI so alignment frame() throws IOException
        Models.MediaItem unreadable = new Models.MediaItem();
        unreadable.name = "align_missing.png";
        unreadable.uri = "file:///non-existent-path/align_missing.png";
        unreadable.relativePath = "Pictures/B/";
        unreadable.dateModified = 200;
        unreadable.size = 12345;
        unreadable.width = 160;
        unreadable.height = 160;
        unreadable = db.getMedia(db.upsertMedia(unreadable));

        // Perturb first pixel hash byte so it goes through alignment path (not f.identical()), while keeping high DINO/SSCD
        byte[] tweakedSummary = fixture.features().summary().clone();
        tweakedSummary[0] ^= 0x55;
        ImageSearchIndex.Features candFeat = new ImageSearchIndex.Features(
                "sha-align-2", tweakedSummary, fixture.features().local(),
                fixture.features().dino(), fixture.features().sscd());
        assertTrue(index.save(orig, fixture.features()));
        assertTrue(index.save(unreadable, candFeat));

        List<ImageSearchEngine.Hit> hits = engine.search(
                Uri.parse(orig.uri), orig.id, null, fullLibrary, () -> false);
        assertEquals("Candidate must not be dropped when alignment decode fails", 1, hits.size());
        assertEquals(unreadable.id, hits.get(0).media().id);
    }

    @Test
    public void inconsistentCacheRetriesCompleteSearchAndClustersFromSqlite() throws Exception {
        RichFixture src = createRichFixture("guard_q_", "sha-guard", 5566L);
        Models.MediaItem first = insertImage("guard_first", "Pictures/A/",src.file(),31);
        Models.MediaItem copy = insertImage("guard_copy", "Pictures/B/",copyToNewFile(src.file(),"guard_c_"),32);
        assertTrue(index.save(first,src.features()));
        assertTrue(index.save(copy,src.features()));
        VisualFingerprint fp = new VisualFingerprint(src.features().summary(), src.features().local());
        var groups = new SimilarImageClusters(context);
        for (int i=0;i<2;i++) {
            var snapshot=ImageSearchVectorCache.openSnapshot(context,index,()->false);
            assertNotNull(snapshot);
            assertEquals(2,snapshot.mainCount);
            File cache=new File(ImageSearchVectorCache.currentBuiltPathForTest());
            ImageSearchVectorCache.resetInMemoryForTest();
            try (var file = new java.io.RandomAccessFile(cache,"rw")) {
                file.seek(VectorSimd.ASV3_HEADER_BYTES+24L);
                file.writeInt(0);
            }
            if (i==0) {
                var result=engine.shortlist(src.features(),fp,fullLibrary,first.id,false,()->false);
                assertEquals(1,result.size());
                assertEquals(copy.id,result.get(0).id());
                assertTrue(result.get(0).exact());
            } else {
                groups.refresh(()->false, progress->{});
                assertEquals(java.util.Set.of(first.id,copy.id),
                        new java.util.HashSet<>(SimilarImageClusters.gridQuery().ids(db)));
            }
            assertNotNull(ImageSearchVectorCache.openSnapshot(context,index,()->false));
            assertNotEquals(cache.getPath(),ImageSearchVectorCache.currentBuiltPathForTest());
        }
    }

    @Test
    public void mmapShortlistMatchesDirectSqliteShortlistExactly() throws Exception {
        RichFixture qFix = createRichFixture("par_q_", "sha-par-q", 11111L);
        RichFixture otherFix = createRichFixture("par_o_", "sha-par-o", 22222L);
        Models.MediaItem q = insertImage("par_q", "Pictures/A/", qFix.file(), 100);
        Models.MediaItem exact = insertImage("par_exact", "Pictures/B/", copyToNewFile(qFix.file(), "par_ex_"), 101);
        Models.MediaItem pixSame = insertImage("par_pix", "Pictures/C/", copyToNewFile(qFix.file(), "par_px_"), 102);
        Models.MediaItem other = insertImage("par_other", "Pictures/D/", otherFix.file(), 103);

        assertTrue(index.save(q, qFix.features()));
        assertTrue(index.save(exact, qFix.features()));
        assertTrue(index.save(pixSame, new ImageSearchIndex.Features(
                "sha-par-different", qFix.features().summary(), qFix.features().local(),
                qFix.features().dino(), qFix.features().sscd())));
        assertTrue(index.save(other, otherFix.features()));

        VisualFingerprint qFp = new VisualFingerprint(qFix.features().summary(), qFix.features().local());
        List<ImageSearchEngine.Candidate> mapped = engine.shortlist(qFix.features(), qFp, fullLibrary, q.id, false, () -> false);
        List<ImageSearchEngine.Candidate> direct = engine.shortlistDirect(qFix.features(), qFp, fullLibrary, q.id, false, () -> false);

        assertEquals(direct.size(), mapped.size());
        for (int i = 0; i < direct.size(); i++) {
            assertEquals("Mismatch at candidate rank " + i, direct.get(i).id(), mapped.get(i).id());
            assertEquals(direct.get(i).exact(), mapped.get(i).exact());
        }
        assertEquals(exact.id, mapped.get(0).id());
        assertTrue(mapped.get(0).exact());
        assertEquals(pixSame.id, mapped.get(1).id());
        assertTrue(mapped.get(1).fingerprint().identical());
    }

    @Test
    public void openingSearchFromFolderImageDefaultsToFullLibraryAndFindsCrossFolderCopy() throws Exception {
        RichFixture fixture = createRichFixture("cross_orig_", "unused", 98765L);
        File copyFile = copyToNewFile(fixture.file(), "cross_copy_");
        Models.MediaItem orig = insertImage("cross_orig", "Pictures/FolderA/", fixture.file(), 100);
        Models.MediaItem copy = insertImage("cross_copy", "Pictures/FolderB/", copyFile, 200);

        android.content.Intent intent = new android.content.Intent(context, ImageSearchActivity.class)
                .putExtra("imageSearchSource", orig.id);
        try (org.robolectric.android.controller.ActivityController<ImageSearchActivity> host =
                     org.robolectric.Robolectric.buildActivity(ImageSearchActivity.class, intent).setup()) {
            ImageSearchActivity activity = host.get();
            java.util.concurrent.ExecutorService meta =
                    org.robolectric.util.ReflectionHelpers.getField(activity, "metaWorker");
            java.util.concurrent.ExecutorService search =
                    org.robolectric.util.ReflectionHelpers.getField(activity, "searchWorker");
            for (int i = 0; i < 4; i++) {
                meta.submit(() -> {}).get(10, java.util.concurrent.TimeUnit.SECONDS);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                search.submit(() -> {}).get(10, java.util.concurrent.TimeUnit.SECONDS);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            }
            ImageSearchGrid grid = org.robolectric.util.ReflectionHelpers.getField(activity, "grid");
            assertEquals("Cross-folder identical copy must be found immediately when opened from FolderA",
                    1, grid.images.getCount());
            assertEquals(copy.id, grid.images.getItemId(0));
        }
    }

    @Test
    public void byDigestAndRelocateFeaturesPreserveIndexAcrossCopiesAndMoves() throws Exception {
        RichFixture fixture = createRichFixture("reloc_", "sha-reloc-001", 65432L);
        Models.MediaItem orig = insertImage("reloc_orig", "Pictures/A/", fixture.file(), 100);
        assertTrue(index.save(orig, fixture.features()));

        ImageSearchIndex.Features reused = index.byDigest("sha-reloc-001");
        assertNotNull(reused);
        assertEquals("sha-reloc-001", reused.digest());

        File copyFile = copyToNewFile(fixture.file(), "reloc_copy_");
        Models.MediaItem copy = insertImage("reloc_copy", "Pictures/B/", copyFile, 200);
        ImageSearchIndex.relocateFeatures(db.getWritableDatabase(), orig, copy, false, copy.dateModified, copy.size);
        assertNotNull("Cloned copy should immediately have valid cached features", index.cached(copy.id));
    }

    @Test
    public void incrementalDeltaLogUpdatesSingleImageFastWithoutRebuildingAndCompactsCleanly() throws Exception {
        RichFixture baseFix = createRichFixture("delta_base_", "sha-delta-base", 123123L);
        Models.MediaItem base = insertImage("delta_base", "Pictures/A/", baseFix.file(), 100);
        assertTrue(index.save(base, baseFix.features()));

        // Build initial ASV3 cache
        ImageSearchVectorCache.CacheSnapshot initial = ImageSearchVectorCache.openSnapshot(context, index, () -> false);
        assertNotNull(initial);
        assertEquals(1, initial.mainCount);
        assertEquals(0, initial.activeDeltaCount());
        String initialPath = ImageSearchVectorCache.currentBuiltPathForTest();
        assertNotNull(initialPath);

        // Add a single new copied image -> must append to Delta Log WITHOUT rewriting main .bin file
        File copyFile = copyToNewFile(baseFix.file(), "delta_copy_");
        Models.MediaItem copy = insertImage("delta_copy", "Pictures/B/", copyFile, 200);
        long t0 = System.nanoTime();
        assertTrue(index.save(copy, baseFix.features()));
        long updateMs = (System.nanoTime() - t0) / 1_000_000L;

        assertEquals("Single-image delta update must NOT rewrite main mmap file",
                initialPath, ImageSearchVectorCache.currentBuiltPathForTest());
        ImageSearchVectorCache.CacheSnapshot afterDelta = ImageSearchVectorCache.openSnapshot(context, index, () -> false);
        assertNotNull(afterDelta);
        assertEquals(1, afterDelta.mainCount);
        assertEquals(1, afterDelta.activeDeltaCount());
        assertTrue("Single-image delta update exceeded 50ms test budget (target < 5ms on device): " + updateMs + "ms",
                updateMs < 50L);

        File delta=new File(initialPath+".delta");
        long validLength=delta.length();
        try (FileOutputStream tail=new FileOutputStream(delta,true)) { tail.write(new byte[]{1,2,3}); }
        ImageSearchVectorCache.resetInMemoryForTest();
        ImageSearchVectorCache.CacheSnapshot cold=ImageSearchVectorCache.openSnapshot(context,index,()->false);
        assertNotNull(cold);
        assertEquals(initialPath,ImageSearchVectorCache.currentBuiltPathForTest());
        assertEquals(1,cold.mainCount);
        assertEquals(1,cold.activeDeltaCount());
        assertEquals(validLength,delta.length());

        // Search must immediately find the new image from the Delta Overlay
        List<ImageSearchEngine.Hit> hits = engine.search(
                Uri.parse(base.uri), base.id, null, fullLibrary, () -> false);
        assertEquals(1, hits.size());
        assertEquals(copy.id, hits.get(0).media().id);
        assertTrue(hits.get(0).same());

        // Compaction merges delta into a fresh compacted ASV3 file and preserves recall
        assertTrue(ImageSearchVectorCache.compactNow(context, index));
        ImageSearchVectorCache.CacheSnapshot afterCompact = ImageSearchVectorCache.openSnapshot(context, index, () -> false);
        assertNotNull(afterCompact);
        assertEquals(2, afterCompact.mainCount);
        assertEquals(0, afterCompact.activeDeltaCount());

        List<ImageSearchEngine.Hit> hitsAfterCompact = engine.search(
                Uri.parse(base.uri), base.id, null, fullLibrary, () -> false);
        assertEquals(1, hitsAfterCompact.size());
        assertEquals(copy.id, hitsAfterCompact.get(0).media().id);
    }

    @Test
    public void batchScanAndIvfAbove30kVectorsPreserveRecallUnder100ms() throws Exception {
        int total = 32_000;
        Random rng = new Random(202607L);
        int w = 64, h = 64;
        int[] solidA = new int[w * h];
        java.util.Arrays.fill(solidA, 0xff336699);
        VisualFingerprint baseFp = new VisualFingerprint(new VisualFingerprint.Frame(w, h, solidA));
        byte[] baseSummary = baseFp.summary();
        byte[] baseLocal = baseFp.local();

        // Create 32 distinct cluster prototypes so 32,000 vectors span the 384-dim space realistically
        int protoCount = 32;
        byte[][] protos = new byte[protoCount][ImageSearchIndex.DINO_DIMS];
        for (int p = 0; p < protoCount; p++) rng.nextBytes(protos[p]);

        byte[] queryDinoFull = new byte[ImageSearchModel.DIMS * ImageSearchModel.BLOCKS];
        byte[] queryDino = new byte[ImageSearchIndex.DINO_DIMS];
        rng.nextBytes(queryDino);
        System.arraycopy(queryDino, 0, queryDinoFull, 0, ImageSearchIndex.DINO_DIMS);
        byte[] querySscd = new byte[ImageSearchIndex.SSCD_DIMS];
        rng.nextBytes(querySscd);

        // Planted similar artwork vector (high cosine similarity to queryDino & querySscd, different digest)
        byte[] nearDino = queryDino.clone();
        for (int d = 0; d < 24; d++) nearDino[d] = (byte) (nearDino[d] ^ 0x0f);
        byte[] nearSscd = querySscd.clone();
        for (int d = 0; d < 24; d++) nearSscd[d] = (byte) (nearSscd[d] ^ 0x0f);

        android.database.sqlite.SQLiteDatabase sql = db.getWritableDatabase();
        sql.beginTransaction();
        try {
            sql.execSQL("WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<" + total + ") "
                    + "INSERT INTO media(id,uri,name,folder_key,relative_path,volume,date_modified,effective_time,size,width,height,sort_name,extension,sidecar_key) "
                    + "SELECT n,'content://ivf/'||n,'ivf_'||n||'.png','Pictures/IVF','Pictures/IVF/','primary',1700000000000+n,1700000000000+n,1024,64,64,'ivf_'||n,'png','k'||n FROM seq");
            byte[] fillerSscd = new byte[ImageSearchIndex.SSCD_DIMS];
            rng.nextBytes(fillerSscd);
            for (int p = 0; p < protoCount; p++) {
                sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,digest,summary,dino_global,sscd,dino,local) "
                                + "SELECT id,1,uri,size,date_modified,width,height,'sha-ivf-'||id,?,?,?,?,? FROM media WHERE (id % " + protoCount + ")=" + p,
                        new Object[]{baseSummary, protos[p], fillerSscd, protos[p], baseLocal});
            }
            // Plant query at id=1, exact copy at id=15000, visual-similar copy at id=31500
            sql.execSQL("UPDATE image_search_features SET digest=?,dino_global=?,sscd=?,dino=? WHERE media_id IN(1,15000)",
                    new Object[]{"sha-planted-exact", queryDino, querySscd, queryDinoFull});
            sql.execSQL("UPDATE image_search_features SET digest=?,dino_global=?,sscd=?,dino=? WHERE media_id=31500",
                    new Object[]{"sha-planted-near", nearDino, nearSscd, nearDino});
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }

        // Open snapshot -> > 30,000 records must automatically build 256-bucket IVF index
        ImageSearchVectorCache.CacheSnapshot snap = ImageSearchVectorCache.openSnapshot(context, index, () -> false);
        assertNotNull(snap);
        assertEquals(total, snap.mainCount);
        assertNotNull("Expected 256-bucket IVF index for > 30,000 vectors", snap.ivf);
        assertEquals(ImageSearchVectorCache.IVF_BUCKETS, snap.ivf.buckets);

        ImageSearchIndex.Features queryFeat = new ImageSearchIndex.Features(
                "sha-planted-exact", baseSummary, baseLocal, queryDinoFull, querySscd);

        // Warmup once
        engine.shortlist(queryFeat, baseFp, fullLibrary, 1L, false, () -> false);

        long t0 = System.nanoTime();
        List<ImageSearchEngine.Candidate> candidates = engine.shortlist(
                queryFeat, baseFp, fullLibrary, 1L, false, () -> false);
        long searchMs = (System.nanoTime() - t0) / 1_000_000L;

        assertFalse(candidates.isEmpty());
        assertEquals("Planted exact copy must be Rank #1 under IVF", 15000L, candidates.get(0).id());
        assertTrue(candidates.get(0).exact());
        boolean foundNear = false;
        for (ImageSearchEngine.Candidate c : candidates) {
            if (c.id() == 31500L) {
                foundNear = true;
                break;
            }
        }
        assertTrue("Planted visually similar neighbor must be recalled under IVF", foundNear);
        System.out.println("IVF32000 searchMs="+searchMs);
        assertTrue("32k IVF batch scan exceeded 100ms SLA: " + searchMs + "ms", searchMs < 100L);
    }

    @Test public void deepWholeImageAndScreenCaptureUseAllVectorsWithoutRebuilding() throws Exception {
        // Deliberately adversarial: a screenshot and its full image share SSCD,
        // while the DINO sketch puts the image in the opposite cluster.
        int[] pixels=new int[64*64];
        java.util.Arrays.fill(pixels,0xff2068ba);
        var artwork=new VisualFingerprint(new VisualFingerprint.Frame(64,64,pixels));
        java.util.Arrays.fill(pixels,0xffdfa130);
        var filler=new VisualFingerprint(new VisualFingerprint.Frame(64,64,pixels));
        byte[] dino=new byte[ImageSearchIndex.DINO_DIMS*ImageSearchModel.BLOCKS];
        dino[0]=127;
        byte[] left=new byte[384],right=new byte[384],related=new byte[512],other=new byte[512];
        left[1]=127;right[1]=-127;related[0]=127;other[1]=127;
        var q=new ImageSearchIndex.Features("capture",artwork.summary(),artwork.local(),dino,related);
        var sql=db.getWritableDatabase();
        sql.beginTransaction();
        try{
            sql.execSQL("WITH RECURSIVE data(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM data WHERE n<32000)"
                    +" INSERT INTO media(id,uri,name,size,width,height,date_modified,folder_key,relative_path,volume)"
                    +" SELECT n,'content://deep/'||n,'capture-'||n,1024,64,64,n,CASE WHEN n>16000 THEN 'B' ELSE 'A' END,"
                    +"CASE WHEN n>16000 THEN 'B/' ELSE 'A/' END,'primary' FROM data");
            sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,digest,summary,dino_global,sscd,dino,local)"
                    +" SELECT id,1,uri,size,date_modified,width,height,'other-'||id,?,CASE WHEN id>16000 THEN ? ELSE ? END,"
                    +" ?,zeroblob(384),? FROM media",new Object[]{filler.summary(),right,left,other,filler.local()});
            sql.execSQL("UPDATE image_search_features SET summary=?,sscd=?,local=? WHERE media_id IN(31998,31999)",
                    new Object[]{artwork.summary(),related,artwork.local()});
            sql.execSQL("UPDATE media SET hidden=1 WHERE id=31998");
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        var snap=ImageSearchVectorCache.openSnapshot(context,index,()->false);
        assertNotNull(snap);assertNotNull(snap.ivf);
        long builds=ImageSearchVectorCache.rebuildCountForTest();
        long revision=index.revisionNumber();
        var depth=ImageSearchEngine.Depth.DEEP;
        var fast=engine.shortlist(q,artwork,fullLibrary,1,false,()->false);
        assertFalse(fast.stream().anyMatch(c->c.id()==31999));
        var all=engine.shortlistDirect(q,artwork,fullLibrary,1,false,()->false);
        var expected=all.stream().map(ImageSearchEngine.Candidate::id).toList();
        assertEquals(31999L,all.get(0).id());
        long[] times=new long[5];
        for(int i=0;i<times.length;i++){
            long t=System.nanoTime();
            var deep=engine.shortlist(q,artwork,fullLibrary,1,false,depth,()->false);
            times[i]=(System.nanoTime()-t)/1000;
            assertEquals(expected,deep.stream().map(ImageSearchEngine.Candidate::id).toList());
            assertFalse(deep.stream().anyMatch(c->c.id()==31998||c.id()==1));
        }
        java.util.Arrays.sort(times);
        var external=engine.shortlist(q,artwork,fullLibrary,0,false,depth,()->false);
        assertEquals(31999L,external.get(0).id());
        var a=new LibraryQuery();a.mode="folder";a.folder="primary|A";
        var restricted=engine.shortlist(q,artwork,a,1,false,depth,()->false);
        assertFalse(restricted.isEmpty());assertTrue(restricted.stream().allMatch(c->c.id()>1&&c.id()<=16000));
        var cancel=new java.util.concurrent.atomic.AtomicInteger();
        assertThrows(InterruptedException.class,()->engine.shortlist(q,artwork,a,1,false,depth,()->cancel.incrementAndGet()>32));
        assertEquals(revision,index.revisionNumber());
        assertEquals(builds,ImageSearchVectorCache.rebuildCountForTest());
        ImageSearchVectorCache.awaitIvfPersistForTest();
        ImageSearchVectorCache.resetInMemoryForTest();
        assertEquals(expected,engine.shortlist(q,artwork,fullLibrary,1,false,depth,()->false).stream()
                .map(ImageSearchEngine.Candidate::id).toList());
        assertEquals(builds,ImageSearchVectorCache.rebuildCountForTest());
        System.out.println("ivf=32000 quickMissing=true deepRank=1 verified="+expected.size()+" full_us="+java.util.Arrays.toString(times));
    }

    @Test
    public void ivfSidecarPersistsColdLoadsAndFallsBackOnMismatchOrCorruption() throws Exception {
        int total = 320;
        Random rng = new Random(202618L);
        int w = 48, h = 48;
        int[] solid = new int[w * h];
        java.util.Arrays.fill(solid, 0xff4477aa);
        VisualFingerprint baseFp = new VisualFingerprint(new VisualFingerprint.Frame(w, h, solid));
        byte[] baseSummary = baseFp.summary();
        byte[] baseLocal = baseFp.local();

        android.database.sqlite.SQLiteDatabase sql = db.getWritableDatabase();
        sql.beginTransaction();
        try {
            sql.execSQL("WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<" + total + ") "
                    + "INSERT INTO media(id,uri,name,folder_key,relative_path,volume,date_modified,effective_time,size,width,height,sort_name,extension,sidecar_key) "
                    + "SELECT n,'content://ivf-sidecar/'||n,'s_'||n||'.png','Pictures/Sidecar','Pictures/Sidecar/','primary',1700000000000+n,1700000000000+n,512,48,48,'s_'||n,'png','sk'||n FROM seq");
            byte[] dino = new byte[ImageSearchIndex.DINO_DIMS];
            byte[] sscd = new byte[ImageSearchIndex.SSCD_DIMS];
            for (int i = 1; i <= total; i++) {
                rng.nextBytes(dino);
                rng.nextBytes(sscd);
                sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,digest,summary,dino_global,sscd,dino,local) "
                                + "VALUES(?,1,'content://ivf-sidecar/'||?,512,?,48,48,?,?,?,?,?,?)",
                        new Object[]{i, i, 1700000000000L + i, "sha-sc-" + i, baseSummary, dino.clone(), sscd.clone(), dino.clone(), baseLocal});
            }
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }

        ImageSearchVectorCache.setIvfThresholdForTest(300);
        try {
            File sidecar = ImageSearchVectorCache.ivfFile(context);
            if (sidecar.exists()) assertTrue(sidecar.delete());

            // 1) Initial build generates and persists image-search-vectors.ivf
            ImageSearchVectorCache.CacheSnapshot first = ImageSearchVectorCache.openSnapshot(context, index, () -> false);
            assertNotNull(first);
            assertNotNull(first.ivf);
            ImageSearchVectorCache.awaitIvfPersistForTest();
            assertTrue("Expected persisted IVF sidecar file", sidecar.isFile() && sidecar.length() > 24);
            File generated = new File(ImageSearchVectorCache.currentBuiltPathForTest());
            String generation = generated.getName();
            long mainFileSize = generated.length();

            // 2) Cold-start reload hits disk sidecar cleanly and matches centroids/bucketOffsets/bucketMembers
            ImageSearchVectorCache.IvfIndex directLoaded =
                    ImageSearchVectorCache.IvfIndex.load(sidecar, generation, total, mainFileSize);
            assertNotNull("Expected direct IVF sidecar hit", directLoaded);
            assertEquals(first.ivf.buckets, directLoaded.buckets);
            int[] firstOffsets = org.robolectric.util.ReflectionHelpers.getField(first.ivf, "bucketOffsets");
            int[] firstMembers = org.robolectric.util.ReflectionHelpers.getField(first.ivf, "bucketMembers");
            int[] loadedOffsets = org.robolectric.util.ReflectionHelpers.getField(directLoaded, "bucketOffsets");
            int[] loadedMembers = org.robolectric.util.ReflectionHelpers.getField(directLoaded, "bucketMembers");
            assertArrayEquals(firstOffsets, loadedOffsets);
            assertArrayEquals(firstMembers, loadedMembers);

            ImageSearchVectorCache.resetInMemoryForTest();
            long t0 = System.nanoTime();
            ImageSearchVectorCache.CacheSnapshot reloaded = ImageSearchVectorCache.openSnapshot(context, index, () -> false);
            long reloadMs = (System.nanoTime() - t0) / 1_000_000L;
            assertNotNull(reloaded);
            assertNotNull(reloaded.ivf);
            int[] reloadedOffsets = org.robolectric.util.ReflectionHelpers.getField(reloaded.ivf, "bucketOffsets");
            int[] reloadedMembers = org.robolectric.util.ReflectionHelpers.getField(reloaded.ivf, "bucketMembers");
            assertArrayEquals(firstOffsets, reloadedOffsets);
            assertArrayEquals(firstMembers, reloadedMembers);
            assertTrue("Cold-start sidecar load should be fast, took " + reloadMs + "ms", reloadMs < 500L);

            // 3) Main file size mismatch rejects stale sidecar
            assertNull("Mismatched mainFileSize must reject sidecar",
                    ImageSearchVectorCache.IvfIndex.load(sidecar, generation, total, mainFileSize + 16));

            // Equal count and size must not let a previous generation silently change the shortlist.
            assertNull(ImageSearchVectorCache.IvfIndex.load(sidecar, generation+"-different", total, mainFileSize));
            byte[] stale = java.nio.file.Files.readAllBytes(sidecar.toPath());
            byte[] changed = stale.clone();
            changed[24] ^= 1;
            java.nio.file.Files.write(sidecar.toPath(),changed);
            assertNull(ImageSearchVectorCache.IvfIndex.load(sidecar, generation, total, mainFileSize));
            java.nio.file.Files.write(sidecar.toPath(),stale);
            ImageSearchVectorCache.markDirty();
            assertNotNull(ImageSearchVectorCache.openSnapshot(context,index,()->false).ivf);
            ImageSearchVectorCache.awaitIvfPersistForTest();
            File replacement = new File(ImageSearchVectorCache.currentBuiltPathForTest());
            assertNotEquals(generation,replacement.getName());
            assertEquals(mainFileSize,replacement.length());
            assertNull(ImageSearchVectorCache.IvfIndex.load(sidecar,generation,total,mainFileSize));
            generation = replacement.getName();
            assertNotNull(ImageSearchVectorCache.IvfIndex.load(sidecar,generation,total,mainFileSize));

            // 4) Corrupted sidecar triggers automatic fallback rebuild and overwrites with valid sidecar
            try (FileOutputStream fos = new FileOutputStream(sidecar)) {
                fos.write(new byte[]{1, 2, 3, 4, 5, 6, 7, 8});
            }
            assertNull("Corrupted sidecar must fail validation",
                    ImageSearchVectorCache.IvfIndex.load(sidecar, generation, total, mainFileSize));

            ImageSearchVectorCache.resetInMemoryForTest();
            ImageSearchVectorCache.CacheSnapshot rebuilt = ImageSearchVectorCache.openSnapshot(context, index, () -> false);
            assertNotNull(rebuilt);
            assertNotNull("Corrupted sidecar must transparently rebuild IVF", rebuilt.ivf);
            ImageSearchVectorCache.awaitIvfPersistForTest();
            assertNotNull("Rebuilt sidecar should now validate cleanly",
                    ImageSearchVectorCache.IvfIndex.load(sidecar, generation, total, mainFileSize));
        } finally {
            ImageSearchVectorCache.setIvfThresholdForTest(-1);
        }
    }
}
