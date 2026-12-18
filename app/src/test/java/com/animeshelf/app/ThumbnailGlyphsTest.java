package com.animeshelf.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import java.util.List;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ThumbnailGlyphsTest {
    private static final List<String> KINDS=List.of("star","heart","tag","sync","offline","modelRead");

    @After public void clear() { ThumbnailGlyphs.trim(); }

    @Test public void matchesVectorArtAtTheSamePixelSizeRegardlessOfGridPosition() {
        for(int size:new int[]{13,21,36,53})for(String kind:KINDS) {
            var symbol=new MediaSymbols(kind,true,true);
            symbol.setBounds(23,11,23+size,11+size);
            Bitmap image=ThumbnailGlyphs.get(symbol);
            assertNotNull(image);
            assertEquals(Bitmap.DENSITY_NONE,image.getDensity());
            var local=new MediaSymbols(kind,true,true);
            local.setBounds(0,0,size,size);
            Bitmap reference=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888);
            local.drawVector(new Canvas(reference));
            assertTrue(kind+" at "+size,reference.sameAs(image));
            assertSame(image,ThumbnailGlyphs.get(local));
        }
    }

    @Test public void customPaintBoundsAndViewerIconsNeverReuseTheOpaqueGridArt() {
        var icon=new MediaSymbols("star",true,true);
        icon.setBounds(0,0,32,32);
        Bitmap image=ThumbnailGlyphs.get(icon);
        assertNotNull(image);
        icon.setAlpha(120);assertNull(ThumbnailGlyphs.get(icon));
        icon.setAlpha(255);
        icon.setColorFilter(new PorterDuffColorFilter(Color.MAGENTA,PorterDuff.Mode.SRC_IN));
        assertNull(ThumbnailGlyphs.get(icon));
        icon.setColorFilter(null);assertSame(image,ThumbnailGlyphs.get(icon));
        icon.setBounds(0,0,30,31);assertNull(ThumbnailGlyphs.get(icon));
        for(var other:List.of(new MediaSymbols("star",true,false),new MediaSymbols("star",false,true))){
            other.setBounds(0,0,32,32);
            assertNull(ThumbnailGlyphs.get(other));
        }
    }

    @Test public void pressureEvictsArtWithinBudgetWithoutRecyclingRecordedImages() {
        Bitmap held=null;
        for(int size=10;size<=96;size+=3)for(String kind:KINDS) {
            var icon=new MediaSymbols(kind,true,true);icon.setBounds(0,0,size,size);
            Bitmap image=ThumbnailGlyphs.get(icon);
            assertNotNull(image);
            if(held==null)held=image;
            assertTrue(ThumbnailGlyphs.bytes()<=ThumbnailGlyphs.LIMIT);
        }
        assertTrue(ThumbnailGlyphs.bytes()>0);
        ThumbnailGlyphs.trim();
        assertEquals(0,ThumbnailGlyphs.bytes());
        assertFalse(held.isRecycled());
    }
}
