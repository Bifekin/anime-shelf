package com.animeshelf.app;

import static org.junit.Assert.*;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.provider.DocumentsContract;

import androidx.exifinterface.media.ExifInterface;

import com.animeshelf.app.hidden.HiddenPrefs;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ThemeImagesTest {
    private Context app;

    @Before public void setup() throws Exception {
        new ActivitySmokeTest().setup();
        app = RuntimeEnvironment.getApplication();
        ThemeImages.trim();
    }

    private File fixture(int width, int height, boolean jpeg, int... colors) throws IOException {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint p = new Paint();
        for (int i = 0; i < colors.length; i++) {
            p.setColor(colors[i]);
            canvas.drawRect(i * width / colors.length, 0, (i + 1) * width / colors.length, height, p);
        }
        File file = File.createTempFile("fixture", jpeg ? ".jpg" : ".png", app.getCacheDir());
        try (FileOutputStream out = new FileOutputStream(file)) {
            assertTrue(bitmap.compress(jpeg ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG, 98, out));
        }
        bitmap.recycle();
        return file;
    }

    private File master(String id) { return new File(app.getFilesDir(), "theme/" + id + ".img"); }

    private String bands() throws IOException {
        return ThemeImages.importImage(app, Uri.fromFile(fixture(300, 100, false, Color.RED, Color.GREEN, Color.BLUE)));
    }

    private Bitmap layer(String id, float x, int blur) throws IOException {
        return ThemeImages.render(app, id, 100, 100, x, 0.5f, blur);
    }

    @Test public void independentFocusAndPaletteSurviveSourceRemoval() throws Exception {
        File original = fixture(300, 100, false, Color.RED, Color.GREEN, Color.BLUE);
        byte[] before = Files.readAllBytes(original.toPath());
        String id = ThemeImages.importImage(app, Uri.fromFile(original));
        assertTrue(ThemeImages.validId(id));
        assertArrayEquals(before, Files.readAllBytes(original.toPath()));
        assertTrue(original.delete());
        assertEquals(3, ThemeImages.colors(app, id).length);
        assertEquals(Color.RED, layer(id, 0, 0).getPixel(50, 50));
        assertEquals(Color.GREEN, layer(id, .5f, 0).getPixel(50, 50));
        assertEquals(Color.BLUE, layer(id, 1, 0).getPixel(50, 50));
    }

    @Test public void orientationIsAppliedBeforeCroppingAndMetadataIsRemoved() throws Exception {
        File source = fixture(200, 100, true, Color.RED, Color.BLUE);
        ExifInterface exif = new ExifInterface(source);
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, "6");
        exif.setAttribute(ExifInterface.TAG_ARTIST, "private");
        exif.saveAttributes();
        String id = ThemeImages.importImage(app, Uri.fromFile(source));
        Bitmap image = ThemeImages.source(app, id, 400);
        assertEquals(100, image.getWidth());
        assertEquals(200, image.getHeight());
        assertTrue(Color.red(image.getPixel(50, 50)) > 220);
        assertTrue(Color.blue(image.getPixel(50, 150)) > 220);
        assertNull(new ExifInterface(master(id)).getAttribute(ExifInterface.TAG_ARTIST));
    }

    @Test public void monochromeGivesOneChoiceAndLargeAssetsStayBounded() throws Exception {
        String id = ThemeImages.importImage(app, Uri.fromFile(fixture(4096, 1280, false, Color.WHITE)));
        assertArrayEquals(new int[]{Color.WHITE}, ThemeImages.colors(app, id));
        Bitmap wallpaper = ThemeImages.render(app, id, 1440, 3200, .5f, .5f, 0);
        Bitmap softened = ThemeImages.render(app, id, 1440, 3200, .5f, .5f, 24);
        Bitmap header = ThemeImages.render(app, id, 1080, 300, .5f, .5f, 0);
        Bitmap preview = ThemeImages.source(app, id, 720);
        assertTrue(wallpaper.getAllocationByteCount() <= 6 * 1024 * 1024);
        assertTrue(softened.getAllocationByteCount() <= wallpaper.getAllocationByteCount());
        assertEquals(720, preview.getWidth());
        assertEquals(1080, header.getWidth());
        assertEquals(Color.WHITE, softened.getPixel(0, 0));
        System.out.println("THEME_BYTES wallpaper=" + wallpaper.getAllocationByteCount() + " blur="
                + softened.getAllocationByteCount() + " header=" + header.getAllocationByteCount()
                + " preview=" + preview.getAllocationByteCount());
    }

    @Test public void blurAndDiskCacheRebuildUseTheSameMaster() throws Exception {
        String id = bands();
        Bitmap sharp = layer(id, .25f, 0);
        Bitmap soft = layer(id, .25f, 12);
        assertNotSame(sharp, soft);
        assertEquals(0, Color.green(sharp.getPixel(49, 50)));
        assertTrue(Color.green(soft.getPixel(soft.getWidth() / 2 - 1, soft.getHeight() / 2)) > 0);
        for (int i = 0; i < 20; i++) assertSame(soft, layer(id, .25f, 12));
        assertSame(soft, ThemeImages.peek(app, id, 100, 100, .25f, .5f, 12));
        assertNull(ThemeImages.peek(app, id, 100, 100, .75f, .5f, 12));
        ThemeImages.trim();
        assertNull(ThemeImages.peek(app, id, 100, 100, .25f, .5f, 12));
        Bitmap disk = layer(id, .25f, 12);
        assertNotSame(soft, disk);
        assertTrue(soft.sameAs(disk));
        ThemeImages.trim();
        File[] files = new File(app.getCacheDir(), "theme").listFiles();
        assertNotNull(files);
        assertTrue(files.length > 0);
        for (File file : files) assertTrue(file.delete());
        assertTrue(soft.sameAs(layer(id, .25f, 12)));
        ThemeImages.validate(app, id);
    }

    @Test public void unsuccessfulImportAndCancelPreserveLiveAndSharedCopies() throws Exception {
        String live = bands(), draft = bands();
        app.getSharedPreferences("display", 0).edit().putString("themeBackgroundId", live)
                .putString("themeHeaderId", live).commit();
        ThemeSpec before = ThemeSpec.load(app);
        ThemeImages.discard(app, live);
        ThemeImages.discard(app, draft);
        assertFalse(master(draft).exists());
        assertTrue(master(live).isFile());
        File bad = File.createTempFile("corrupt", ".jpg", app.getCacheDir());
        Files.write(bad.toPath(), new byte[]{1, 2, 3});
        assertThrows(IOException.class, () -> ThemeImages.importImage(app, Uri.fromFile(bad)));
        ThemeImages.validate(app, live);
        app.getSharedPreferences("display", 0).edit().remove("themeBackgroundId").commit();
        ThemeSpec headerOnly = ThemeSpec.load(app);
        ThemeImages.cleanup(app, before, headerOnly);
        assertTrue(master(live).isFile());
        app.getSharedPreferences("display", 0).edit().remove("themeHeaderId").commit();
        ThemeImages.cleanup(app, headerOnly, ThemeSpec.load(app));
        assertFalse(master(live).exists());
        assertThrows(IOException.class, () -> layer(live, .5f, 0));
    }

    @Test public void hiddenDatabaseIdentityAndPrivateTreeAreRejected() throws Exception {
        File visible = fixture(20, 20, false, Color.GREEN);
        Models.MediaItem item = new Models.MediaItem();
        item.name = visible.getName();
        item.uri = Uri.fromFile(visible).toString();
        item.path = visible.getAbsolutePath();
        AppDatabase library = AppDatabase.get(app);
        long id = library.upsertMedia(item);
        library.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id=?", new Object[]{id});
        assertThrows(IOException.class, () -> ThemeInput.check(app, Uri.fromFile(visible)));
        Uri hidden = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",
                "primary:Pictures/.AnimeShelfHidden/ab/one.jpg");
        assertThrows(IOException.class, () -> ThemeInput.check(app, hidden));
        Uri vault = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Private");
        app.getSharedPreferences("vault", 0).edit().putString("tree", vault.toString()).commit();
        Uri secret = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Private/one.jpg");
        assertThrows(IOException.class, () -> ThemeInput.check(app, secret));
        ThemeInput.check(app, DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",
                "primary:Private-not-vault/one.jpg"));
    }

    @Test public void invalidIdentifierAndMissingMasterCannotReachOtherFiles() throws Exception {
        File marker = fixture(40, 40, false, Color.BLACK);
        String outside = "../" + marker.getName();
        ThemeImages.discard(app, outside);
        assertTrue(marker.exists());
        assertThrows(IOException.class, () -> ThemeImages.validate(app, outside));
        assertThrows(IOException.class, () -> ThemeImages.source(app, UUID.randomUUID().toString(), 88));
        String id = bands();
        assertThrows(IOException.class, () -> ThemeImages.render(app, id, 0, 100, 0, 0, 0));
    }

    @Test public void startupReclaimsOnlyInterruptedAssetsOnce() throws Exception {
        String disabled = bands(), abandoned = bands();
        app.getSharedPreferences("display", 0).edit().putString("themeBackgroundId", disabled).commit();
        File temp = new File(master(disabled).getParentFile(), UUID.randomUUID() + ".tmp");
        assertTrue(temp.createNewFile());
        ReflectionHelpers.setStaticField(ThemeImages.class, "pruned", false);
        String draft = bands();
        assertFalse(temp.exists());
        assertFalse(master(abandoned).exists());
        String anotherDraft = bands();
        ThemeImages.validate(app, disabled);
        ThemeImages.validate(app, draft);
        ThemeImages.validate(app, anotherDraft);
    }

    @Test public void cachedPicturesCannotBypassPrivacyOrCancellation() throws Exception {
        String id = bands();
        Bitmap loaded = layer(id, .5f, 0);
        ReflectionHelpers.setStaticField(HiddenPrefs.class, "showHidden", true);
        try {
            assertNull(ThemeImages.peek(app, id, 100, 100, .5f, .5f, 0));
            assertThrows(IOException.class, () -> layer(id, .5f, 0));
            assertThrows(IOException.class, () -> ThemeImages.colors(app, id));
        } finally {
            ReflectionHelpers.setStaticField(HiddenPrefs.class, "showHidden", false);
        }
        Thread.currentThread().interrupt();
        try {
            assertThrows(IOException.class, () -> layer(id, .5f, 0));
        } finally {
            Thread.interrupted();
        }
        assertSame(loaded, layer(id, .5f, 0));
    }
}
