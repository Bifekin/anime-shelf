package com.animeshelf.app;

import android.content.Context;
import android.database.DatabaseUtils;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;

import androidx.exifinterface.media.ExifInterface;

import com.animeshelf.app.hidden.HiddenRepository;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.shadows.ShadowEnvironment;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, shadows = ImageTransformEngineTest.DecodingRegion.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ImageTransformEngineTest {
    private static final long MODIFIED = 1670000000000L;
    private Context context;
    private AppDatabase db;
    private File directory;

    @Before public void setUp() throws Exception {
        new ActivitySmokeTest().setup();
        context = RuntimeEnvironment.getApplication();
        db = AppDatabase.get(context);
        File root = Files.createTempDirectory(context.getFilesDir().toPath(), "image-edit-").toFile().getCanonicalFile();
        ShadowEnvironment.setExternalStorageDirectory(root.toPath());
        directory = new File(root, "Pictures");
        assertTrue(directory.mkdir());
    }

    private Models.MediaItem image(String name, int width, int height, ImageTransformEngine.Format format,
                                   int exif) throws Exception {
        File file = new File(directory, name);
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        int[] pixels = new int[width];
        Arrays.fill(pixels,0,width/2,Color.RED);
        Arrays.fill(pixels,width/2,width,Color.BLUE);
        for (int y = 0; y < height; y++) bitmap.setPixels(pixels,0,width,0,y,width,1);
        try {
            ImageTransformEngine.writeBitmap(file, bitmap, format, false);
        } finally {
            bitmap.recycle();
        }
        if (format == ImageTransformEngine.Format.JPEG) {
            ExifInterface metadata = new ExifInterface(file);
            metadata.setAttribute(ExifInterface.TAG_ORIENTATION, Integer.toString(exif));
            metadata.setAttribute(ExifInterface.TAG_MODEL, "Test camera");
            metadata.saveAttributes();
        }
        assertTrue(file.setLastModified(MODIFIED));
        Models.MediaItem item = new Models.MediaItem();
        item.name = name;
        item.uri = Uri.fromFile(file).toString();
        item.path = file.getPath();
        item.relativePath = "Pictures/";
        item.dateModified = MODIFIED;
        item.size = file.length();
        item.mime = format.mime;
        item.width = ImageOrientation.fromExif(exif).swapsAxes() ? height : width;
        item.height = ImageOrientation.fromExif(exif).swapsAxes() ? width : height;
        return db.getMedia(db.upsertMedia(item));
    }

    private ImageTransformEngine.Result save(Models.MediaItem item, RectF region, ImageOrientation transform,
                                             ImageTransformEngine.Format format, boolean overwrite,
                                             boolean hidden, boolean exifOnly) throws Exception {
        return ImageTransformEngine.save(context, ImageTransformEngine.inspect(context,item),region,transform,
                format,overwrite,hidden,exifOnly,"crop",new TaskUi.Progress(null,null));
    }

    @Test public void jpegComposesExifWithoutChangingTheCompressedScanAndClearsOldIndexes() throws Exception {
        Models.MediaItem original = image("photo.jpg", 96, 60, ImageTransformEngine.Format.JPEG, 2);
        File file = new File(original.path);
        byte[] encoded = scanBytes(Files.readAllBytes(file.toPath()));
        long album = db.createAlbum("测试相册", null, false, null);
        db.addToAlbum(album, List.of(original.id));
        db.addTagToMedia(original.id,"原标签","MANUAL",1);
        db.setRating(original.id,4);
        assertTrue(new SidecarManager(context,db).exportById(original.id));
        File xmp = new File(directory,"photo.xmp");
        byte[] annotation = Files.readAllBytes(xmp.toPath());
        if (BuildConfig.AUTO_TAG) {
            for (AssistEngine engine : AssistEngine.values()) {
                db.getWritableDatabase().execSQL("INSERT INTO " + engine.table
                                + "(media_id,model,uri,bytes,modified,width,height,scores) VALUES(?,?,?,?,?,?,?,x'01')",
                        new Object[]{original.id,engine.id,original.uri,original.size,MODIFIED,96,60});
            }
        }
        if (BuildConfig.IMAGE_SEARCH) {
            db.getWritableDatabase().execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,summary)"
                            + " VALUES(?,?,?,?,?,?,?,x'01')",
                    new Object[]{original.id,ImageSearchIndex.VERSION,original.uri,original.size,MODIFIED,96,60});
        }

        Models.MediaItem edited = save(original,new RectF(0,0,1,1),ImageOrientation.RIGHT,
                ImageTransformEngine.Format.JPEG,true,false,true).media();
        ExifInterface exif = new ExifInterface(file);
        assertEquals(ExifInterface.ORIENTATION_TRANSVERSE,exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,0));
        assertEquals("Test camera",exif.getAttribute(ExifInterface.TAG_MODEL));
        assertArrayEquals(encoded,scanBytes(Files.readAllBytes(file.toPath())));
        assertEquals(MODIFIED,file.lastModified());
        assertEquals(MODIFIED,edited.dateModified);
        assertEquals(original.id,edited.id);
        assertEquals(60,edited.width);
        assertEquals(96,edited.height);
        assertEquals(64,edited.hash.length());
        assertArrayEquals(annotation,Files.readAllBytes(xmp.toPath()));
        assertEquals(4,edited.rating);
        assertEquals(1,count("album_items",edited.id));
        if (BuildConfig.AUTO_TAG) for (AssistEngine engine : AssistEngine.values()) assertEquals(0,count(engine.table,edited.id));
        if (BuildConfig.IMAGE_SEARCH) assertEquals(0,count("image_search_features",edited.id));
        assertEquals(0,FileOperations.recoverableCount(context));
    }

    @Test public void largeJpegCropPreservesResolutionFormatAndSidecarAnnotations() throws Exception {
        Models.MediaItem original = image("large.jpg", 3300, 3000, ImageTransformEngine.Format.JPEG, 1);
        db.addTagToMedia(original.id,"继承标签","MANUAL",1);
        db.setRating(original.id,5);
        db.setFavorite(original.id,true);
        assertTrue(new SidecarManager(context,db).exportById(original.id));
        RectF selection = new RectF(100 / 3300f, 50 / 3000f, 3200 / 3300f, 2950 / 3000f);
        ImageTransformEngine.Result result = save(original,selection,ImageOrientation.NORMAL,
                ImageTransformEngine.Format.JPEG,false,false,false);
        Models.MediaItem copy = result.media();
        assertFalse(result.resized());
        assertNotEquals(original.id,copy.id);
        assertEquals(3100,copy.width);
        assertEquals(2900,copy.height);
        assertEquals("image/jpeg",copy.mime);
        assertTrue(copy.name.endsWith(".jpg"));
        assertEquals("Test camera",new ExifInterface(copy.path).getAttribute(ExifInterface.TAG_MODEL));
        assertEquals("继承标签",db.getTagsForMedia(copy.id).get(0).name);
        assertTrue(copy.favorite);
        assertEquals(5,copy.rating);
        assertTrue(new File(directory,SidecarManager.baseName(copy.name)+".xmp").isFile());
    }

    @Test
    @Config(shadows = {DecodingRegion.class, com.animeshelf.app.hidden.HiddenMediaTest.LocalRename.class,
            com.animeshelf.app.hidden.HiddenMediaTest.FileStat.class},
            instrumentedPackages = {"com.animeshelf.app"})
    public void pngPixelsRotateAndHiddenCopiesNeverPublishToTheOrdinaryDirectory() throws Exception {
        Models.MediaItem original = image("secret.png", 96, 60, ImageTransformEngine.Format.PNG, 1);
        db.addTagToMedia(original.id,"隐藏标签","MANUAL",1);
        assertTrue(new SidecarManager(context,db).exportById(original.id));
        HiddenRepository repository = new HiddenRepository(db);
        HiddenRepository.Result hiddenResult = repository.hideMedia(List.of(original.id),null,()->false);
        assertEquals(hiddenResult.reason(),1,hiddenResult.succeeded());
        Models.MediaItem hidden = db.getMedia(original.id);
        Models.MediaItem edited = save(hidden,new RectF(0,0,1,1),ImageOrientation.RIGHT,
                ImageTransformEngine.Format.PNG,true,true,false).media();
        assertTrue(edited.hidden);
        assertEquals(hidden.path,edited.path);
        assertEquals(MODIFIED,new File(edited.path).lastModified());
        Bitmap bitmap = BitmapFactory.decodeFile(repository.verifiedHiddenFile(edited).getPath());
        try {
            assertEquals(60,bitmap.getWidth());
            assertEquals(96,bitmap.getHeight());
            assertEquals(Color.RED,bitmap.getPixel(15,10));
            assertEquals(Color.BLUE,bitmap.getPixel(15,80));
        } finally {
            bitmap.recycle();
        }
        Models.MediaItem copy = save(edited,new RectF(0,0,1,.5f),ImageOrientation.NORMAL,
                ImageTransformEngine.Format.PNG,false,true,false).media();
        assertTrue(copy.hidden);
        File copyFile = repository.verifiedHiddenFile(copy);
        assertTrue(copyFile.isFile());
        Bitmap cropped = BitmapFactory.decodeFile(copyFile.getPath());
        try {
            assertEquals(48,cropped.getHeight());
            assertEquals(Color.RED,cropped.getPixel(15,10));
        } finally {
            cropped.recycle();
        }
        assertEquals("隐藏标签",db.getTagsForMedia(copy.id).get(0).name);
        assertFalse(new File(directory,copy.name).exists());
        assertTrue(new File(copy.path).getParentFile().toPath().resolve(copy.id + ".asxmp").toFile().isFile());
        assertEquals(1,repository.unhideMedia(List.of(copy.id),null,()->false).succeeded());
        assertTrue(new File(directory,copy.name).isFile());
    }

    @Test public void verifiesPublishedFileAndFinishesInterruptedAtomicEdit() throws Exception {
        Models.MediaItem original = image("interrupted.jpg", 80, 55, ImageTransformEngine.Format.JPEG, 1);
        FileOperations files = new FileOperations(context);
        StorageAccess.Ref target = ImageEditStorage.sourceRef(context,original);
        File stage = ImageEditStorage.stage(context,target);
        Files.copy(target.file.toPath(),stage.toPath(),StandardCopyOption.REPLACE_EXISTING);
        ExifInterface exif = new ExifInterface(stage);
        exif.setAttribute(ExifInterface.TAG_ORIENTATION,"6");
        exif.saveAttributes();
        assertTrue(stage.setLastModified(MODIFIED));
        JSONObject journal = new JSONObject().put("uri",original.uri).put("path",original.path)
                .put("editTarget",target.token()).put("editStage",stage.getPath())
                .put("previousHash",files.digest(target))
                .put("hash",files.digest(new StorageAccess.Ref(null,stage)))
                .put("bytes",stage.length()).put("width",55).put("height",80).put("modified",MODIFIED);
        files.journal(original.id,ImageEditStorage.EDIT,target,target,journal);
        Files.move(stage.toPath(),target.file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        assertEquals(1,files.recoverFor(original.id,null));
        assertEquals(55,db.getMedia(original.id).width);
        assertEquals(journal.getString("hash"),db.getMedia(original.id).hash);
        assertEquals(0,FileOperations.recoverableCount(context));
    }

    // Robolectric 4.14's region decoder creates a correctly sized but empty bitmap.
    // Use its native BitmapFactory to supply pixels while exercising our region coordinates.
    @Implements(BitmapRegionDecoder.class)
    public static class DecodingRegion {
        private Bitmap source;

        @Implementation
        protected static BitmapRegionDecoder newInstance(FileDescriptor fd, boolean shareable) throws IOException {
            Bitmap bitmap = BitmapFactory.decodeFileDescriptor(fd);
            if (bitmap == null) throw new IOException("Cannot decode test image");
            BitmapRegionDecoder decoder = ReflectionHelpers.callConstructor(
                    BitmapRegionDecoder.class, ReflectionHelpers.ClassParameter.from(long.class, 0L));
            DecodingRegion shadow = Shadow.extract(decoder);
            shadow.source = bitmap;
            return decoder;
        }

        @Implementation
        protected Bitmap decodeRegion(Rect rect, BitmapFactory.Options options) {
            Bitmap region = Bitmap.createBitmap(source,rect.left,rect.top,rect.width(),rect.height());
            int sample = Math.max(1,options.inSampleSize);
            if (sample == 1) return region;
            Bitmap scaled = Bitmap.createScaledBitmap(region,
                    (rect.width()+sample-1)/sample,(rect.height()+sample-1)/sample,false);
            if (scaled != region && region != source) region.recycle();
            return scaled;
        }

        @Implementation
        protected void recycle() { source.recycle(); }
    }

    private long count(String table, long media) {
        return DatabaseUtils.longForQuery(db.getReadableDatabase(),"SELECT COUNT(*) FROM " + table + " WHERE media_id=?",
                new String[]{Long.toString(media)});
    }

    private static byte[] scanBytes(byte[] jpeg) {
        int offset = 2;
        while (offset + 4 <= jpeg.length) {
            int marker = jpeg[offset + 1] & 255;
            if (marker == 0xda) return Arrays.copyOfRange(jpeg,offset,jpeg.length);
            int length = ((jpeg[offset + 2] & 255) << 8) | (jpeg[offset + 3] & 255);
            offset += length + 2;
        }
        throw new AssertionError("No JPEG scan");
    }
}
