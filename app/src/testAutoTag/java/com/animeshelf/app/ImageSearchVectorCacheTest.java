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
        org.junit.Assume.assumeTrue(BuildConfig.IMAGE_SEARCH);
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
}
