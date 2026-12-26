package com.animeshelf.app;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.Size;
import androidx.exifinterface.media.ExifInterface;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class OcrDecoderTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();

    @Test public void readsCurrentExifFromTheOpenedFileAndKeepsTheSourceIntact() throws Exception {
        File image = files.newFile("upright.jpg");
        Bitmap raw = Bitmap.createBitmap(160, 96, Bitmap.Config.ARGB_8888);
        ImageTransformEngine.writeBitmap(image, raw, ImageTransformEngine.Format.JPEG, false);
        raw.recycle();
        ExifInterface exif = new ExifInterface(image);
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, "6");
        exif.saveAttributes();
        byte[] before = java.nio.file.Files.readAllBytes(image.toPath());
        RectF box = new RectF(0, 0, .5f, .5f);
        try (FileInputStream stream = new FileInputStream(image)) {
            OcrDecoder.Frame frame = OcrDecoder.decodeFile(stream, box, 2048);
            assertEquals(96, frame.width);
            assertEquals(160, frame.height);
            assertTrue(frame.bounds.contains(box));
            // Robolectric's region shadow only supplies dimensions. Pixel transforms are tested below.
            assertEquals(52, frame.bitmap.getWidth());
            assertEquals(87, frame.bitmap.getHeight());
            frame.recycle();
        }
        assertArrayEquals(before, java.nio.file.Files.readAllBytes(image.toPath()));
    }

    @Test public void allExifTransformsMapTheSameCornerBackToItsSourcePixels() throws Exception {
        RectF original = new RectF(0, 0, .25f, .25f);
        for (ImageOrientation exif : ImageOrientation.values()) {
            RectF displayed = exif.mapUnit(original);
            OcrDecoder.Crop crop = OcrDecoder.plan(800, 400, exif, displayed, 2048);
            assertEquals(exif.swapsAxes() ? 400 : 800, crop.width());
            assertEquals(exif.swapsAxes() ? 800 : 400, crop.height());
            assertEquals(exif.name(), new Rect(0, 0, 216, 108), crop.raw());
            assertTrue(crop.bounds().contains(displayed));
            assertEquals(.27f, crop.bounds().width(), .0001f);
            assertEquals(.27f, crop.bounds().height(), .0001f);
            Bitmap raw = Bitmap.createBitmap(216, 108, Bitmap.Config.ARGB_8888);
            raw.setPixel(13, 38, Color.RED);
            Bitmap upright = OcrDecoder.orient(raw, exif);
            if (upright != raw) assertTrue(raw.isRecycled());
            assertEquals(Color.WHITE, upright.getPixel(0, 0));
            int[] x = {13, 202, 202, 13, 38, 69, 69, 38};
            int[] y = {38, 38, 69, 69, 13, 13, 202, 202};
            assertEquals(exif.name(), Color.RED, upright.getPixel(x[exif.ordinal()], y[exif.ordinal()]));
            upright.recycle();
        }
    }

    @Test public void signatureUsesOriginalPixelsEvenWhenSmallerThanOnePercent() throws Exception {
        RectF selection = new RectF(1 - 12f / 8192, 1 - 12f / 4096, 1, 1);
        RectF unchanged = new RectF(selection);
        OcrDecoder.Crop crop = OcrDecoder.plan(8192, 4096, ImageOrientation.NORMAL, selection, 2048);
        assertEquals(new Rect(8160, 4064, 8192, 4096), crop.raw());
        assertEquals(unchanged, selection);
        assertEquals(1, crop.sample());
        assertEquals(1f, crop.bounds().bottom, 0);
        assertEquals(1f, crop.bounds().right, 0);
    }

    @Test public void emptyTinyOrOutOfImageNeverSubmitsTheWholePage() {
        for (RectF bad : new RectF[]{new RectF(), new RectF(0, 0, .011f, 1),
                new RectF(-.1f, 0, 1, 1), new RectF(0, 1, 1, 0),
                new RectF(0, Float.NaN, 1, 1), new RectF(0, 0, 1, Float.POSITIVE_INFINITY)}) {
            assertThrows(IOException.class, () -> OcrDecoder.plan(1000, 2000, ImageOrientation.NORMAL, bad, 1280));
        }
    }

    @Test public void pixelsAndLongEdgeAreBoundedBeforeBothDecodePaths() throws Exception {
        assertEquals(new Size(1280, 640), OcrDecoder.targetSize(4096, 2048, 1280));
        assertEquals(new Size(2048, 1024), OcrDecoder.targetSize(4096, 2048, 2048));
        assertEquals(new Size(240, 320), OcrDecoder.targetSize(240, 320, 2048));
        assertEquals(new Size(2000, 2000), OcrDecoder.targetSize(8192, 8192, 2048));
        for (int[] size : new int[][]{{8192, 8192}, {4097, 4097}, {1281, 1080}, {240, 131072}}) {
            for (int edge : new int[]{1280, 2048}) {
                OcrDecoder.Crop crop = OcrDecoder.plan(size[0], size[1], ImageOrientation.LEFT, null, edge);
                long w = (size[0] + crop.sample() - 1) / crop.sample();
                long h = (size[1] + crop.sample() - 1) / crop.sample();
                assertTrue(w * h <= 4_000_000);
                assertTrue(Math.max(w, h) <= edge);
                assertEquals(new RectF(0, 0, 1, 1), crop.bounds());
            }
        }
    }

    @Test public void animatedWebpAndApngAreRejectedEvenWithStaticExtensions() throws Exception {
        byte[] webp = ByteBuffer.allocate(21).putInt(0x52494646).putInt(0).putInt(0x57454250)
                .putInt(0x56503858).putInt(0).put((byte) 0x12).array();
        assertThrows(IOException.class, () -> probe(webp));
        webp[20] = 0x10;
        probe(webp);
        ByteBuffer png = ByteBuffer.allocate(41).putLong(0x89504e470d0a1a0aL)
                .putInt(13).putInt(0x49484452).put(new byte[17]).putInt(0).putInt(0x6163544c);
        assertThrows(IOException.class, () -> probe(png.array()));
        png.putInt(37, 0x49444154);
        probe(png.array());
        assertThrows(IOException.class, () -> probe(new byte[]{'G', 'I', 'F', '8'}));
        assertThrows(IOException.class, () -> probe(new byte[]{1, 2, 3}));
    }

    private static void probe(byte[] bytes) throws IOException {
        OcrDecoder.checkStatic(new DataInputStream(new ByteArrayInputStream(bytes)));
    }
}
