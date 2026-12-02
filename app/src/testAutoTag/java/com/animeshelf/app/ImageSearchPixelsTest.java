package com.animeshelf.app;

import com.animeshelf.app.imagesearch.*;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.RectF;
import android.net.Uri;
import androidx.exifinterface.media.ExifInterface;
import java.io.File;
import java.io.FileOutputStream;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ImageSearchPixelsTest {
    private final Context context=RuntimeEnvironment.getApplication();

    private File write(Bitmap bitmap, Bitmap.CompressFormat format, String suffix) throws Exception {
        File file=File.createTempFile("image-search-",suffix,context.getCacheDir());
        try (FileOutputStream out=new FileOutputStream(file)) {
            assertTrue(bitmap.compress(format,95,out));
        } finally { bitmap.recycle(); }
        return file;
    }

    @Test public void exifRotationAppliesBeforeRegionCoordinates() throws Exception {
        Bitmap source=Bitmap.createBitmap(240,120,Bitmap.Config.ARGB_8888);
        for (int y=0;y<120;y++) for (int x=0;x<240;x++) source.setPixel(x,y,x<120?Color.RED:Color.BLUE);
        File file=write(source,Bitmap.CompressFormat.JPEG,".jpg");
        ExifInterface exif=new ExifInterface(file);
        exif.setAttribute(ExifInterface.TAG_ORIENTATION,Integer.toString(ExifInterface.ORIENTATION_ROTATE_90));
        exif.saveAttributes();
        Bitmap rotated=ImageSearchPixels.decode(context,Uri.fromFile(file),240,null);
        Bitmap region=ImageSearchPixels.decode(context,Uri.fromFile(file),240,new RectF(0,0,1,.40f));
        try {
            assertEquals(120,rotated.getWidth());
            assertEquals(240,rotated.getHeight());
            assertEquals(96,region.getHeight());
            int color=region.getPixel(region.getWidth()/2,region.getHeight()/2);
            assertTrue(Color.red(color)>200 && Color.blue(color)<45);
        } finally { rotated.recycle();region.recycle(); }
    }

    @Test public void veryLongTransparentPngHasBoundedPreviewAndRetainsAlpha() throws Exception {
        Bitmap source=Bitmap.createBitmap(64,3200,Bitmap.Config.ARGB_8888);
        source.setPixel(5,1400,Color.MAGENTA);
        File file=write(source,Bitmap.CompressFormat.PNG,".png");
        Bitmap full=ImageSearchPixels.decode(context,Uri.fromFile(file),448,null);
        Bitmap region=ImageSearchPixels.decode(context,Uri.fromFile(file),448,new RectF(0,.35f,1,.65f));
        try {
            assertEquals(448,full.getHeight());
            assertTrue(full.getWidth()<12);
            assertTrue(region.getHeight()>=446 && region.getHeight()<=449);
            assertEquals(0,Color.alpha(region.getPixel(0,0)));
            VisualFingerprint fingerprint=new VisualFingerprint(ImageSearchPixels.frame(full));
            assertEquals(127,fingerprint.palette[63]);
        } finally { full.recycle();region.recycle(); }
    }
}
