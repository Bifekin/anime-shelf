package com.animeshelf.app.imagesearch;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import com.animeshelf.app.VisualFingerprint;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

public final class ImageSearchPixels {
    public static final class Animated extends IOException {
        public Animated() { super("图像搜索仅支持静态图片"); }
    }

    public static Bitmap decode(Context context, Uri uri, int edge, RectF region) throws IOException {
        ImageDecoder.Source source = "file".equals(uri.getScheme())
                ? ImageDecoder.createSource(new File(uri.getPath()))
                : ImageDecoder.createSource(context.getContentResolver(), uri);
        return decodeSource(source, edge, region);
    }

    public static Bitmap decode(byte[] data, int edge, RectF region) throws IOException {
        return decodeSource(ImageDecoder.createSource(ByteBuffer.wrap(data)), edge, region);
    }

    private static Bitmap decodeSource(ImageDecoder.Source source, int edge, RectF region) throws IOException {
        // ImageDecoder applies EXIF orientation before reporting the source dimensions.
        try {
            return ImageDecoder.decodeBitmap(source, (decoder, info, ignored) -> {
                if (info.isAnimated()) throw new AnimatedSource();
                int width = info.getSize().getWidth(), height = info.getSize().getHeight();
                int sourceEdge = Math.max(width,height);
                float fraction = region == null ? 1 : Math.max(region.width()*width,region.height()*height)/sourceEdge;
                // Bound the target canvas. The decoder applies the crop before returning a bitmap.
                float scale = Math.min(1, Math.min(4096f, edge / fraction) / sourceEdge);
                int w = Math.max(1,Math.round(width*scale)), h = Math.max(1,Math.round(height*scale));
                decoder.setTargetSize(w,h);
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
                if (region != null) {
                    int left = Math.min(w-1,Math.round(region.left*w)), top = Math.min(h-1,Math.round(region.top*h));
                    decoder.setCrop(new Rect(left,top,Math.min(w,Math.max(left+1,Math.round(region.right*w))),
                            Math.min(h,Math.max(top+1,Math.round(region.bottom*h)))));
                }
            });
        } catch (AnimatedSource error) {
            throw new Animated();
        }
    }

    public static VisualFingerprint.Frame frame(Bitmap bitmap) {
        int w=bitmap.getWidth(), h=bitmap.getHeight();
        int[] pixels=new int[w*h];
        bitmap.getPixels(pixels,0,w,0,0,w,h);
        return new VisualFingerprint.Frame(w,h,pixels);
    }

    private static final class AnimatedSource extends RuntimeException {}
}
