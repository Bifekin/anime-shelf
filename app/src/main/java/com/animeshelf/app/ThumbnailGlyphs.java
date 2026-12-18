package com.animeshelf.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.util.LruCache;

/** Pixel-sized copies of fixed thumbnail artwork. No photo, theme, view or Context is cached. */
final class ThumbnailGlyphs {
    static final int LIMIT=256*1024;
    private static final LruCache<Integer,Bitmap> CACHE=new LruCache<>(LIMIT) {
        @Override protected int sizeOf(Integer key,Bitmap value) {return value.getAllocationByteCount();}
    };

    private ThumbnailGlyphs() {}

    static Bitmap get(MediaSymbols symbol) {
        Rect b=symbol.getBounds();
        int size=b.width();
        if (!symbol.thumbnail || !symbol.selected || symbol.alpha!=255 || size<8 || size>96
                || b.height()!=size || symbol.paint.getColorFilter()!=null) return null;
        int shape=switch(symbol.kind) {
            case "star" -> 1;
            case "heart" -> 2;
            case "tag" -> 3;
            case "sync" -> 4;
            case "modelRead" -> 5;
            case "offline" -> 6;
            default -> 0;
        };
        if (shape==0) return null;
        int id=(size<<3)|shape;
        if(symbol.lastArtworkKey==null||symbol.lastArtworkKey!=id)symbol.lastArtworkKey=id;
        Integer key=symbol.lastArtworkKey;
        Bitmap image=CACHE.get(key);
        if (image==null) {
            image=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888);
            image.setDensity(Bitmap.DENSITY_NONE);
            Canvas canvas=new Canvas(image);
            canvas.translate(-b.left,-b.top);
            symbol.drawVector(canvas);
            CACHE.put(key,image);
        }
        return image;
    }

    static int bytes() { return CACHE.size(); }
    // RenderThread may still own a display list containing an evicted bitmap.
    static void trim() { CACHE.evictAll(); }
}
