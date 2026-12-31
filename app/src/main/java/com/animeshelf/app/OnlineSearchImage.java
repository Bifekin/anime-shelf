package com.animeshelf.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import com.animeshelf.app.hidden.HiddenSql;
import com.animeshelf.app.hidden.HiddenStorage;
import com.animeshelf.app.imagesearch.ImageSearchPixels;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;

/** Only the approved pixels may cross the browser boundary. Never fall back to the original. */
final class OnlineSearchImage {
    static final int EDGE=1600, LIMIT=2_000_000;
    static final String UNAVAILABLE="图片已变化或不可用于网络搜图，请重新选图";
    private static final String VISIBLE=LibraryQuery.visibleMedia("all")
            +" AND m.hidden=0 AND m.is_video=0"+HiddenSql.notPending("m");

    record Source(long epoch,long id,Uri local,Uri sharedFrom,long bytes,long modified) {
        static Source media(long epoch,Models.MediaItem item) {
            return new Source(epoch,item.id,Uri.parse(item.uri),null,item.size,item.dateModified);
        }

        private static boolean restricted(Context c,Uri uri) throws IOException {
            String authority=uri.getAuthority();
            String own=c.getPackageName()+".share";
            return !"content".equals(uri.getScheme()) || authority==null || own.equals(authority)
                    || authority.endsWith("@"+own) || HiddenStorage.isHiddenRelativePath(uri.getPath())
                    || HiddenStorage.isHiddenLocation(new StorageAccess.Ref(uri,null));
        }

        // A revoked document grant or detached volume may not have reached the scanner yet.
        // Reopen read-only, without decoding, only when handing an existing copy to the browser.
        void requireTransferable(Context c) throws IOException {
            requireLive(c);
            if (id>0 && "content".equals(local.getScheme())) {
                try (var fd=c.getContentResolver().openAssetFileDescriptor(local,"r")) {
                    if (fd==null || fd.getLength()==0) throw new IOException(UNAVAILABLE);
                }
            }
        }

        void requireLive(Context c) throws IOException {
            checkCancelled();
            AppDatabase db=AppDatabase.get(c);
            if (epoch!=db.fileEpoch() || local==null) throw new IOException(UNAVAILABLE);
            if (sharedFrom!=null) {
                // A share must be the app's imported query copy, never an arbitrary file URI.
                if (id!=0 || restricted(c,sharedFrom)
                        || !"file".equals(local.getScheme()) || local.getPath()==null) throw new IOException(UNAVAILABLE);
                File copy=new File(local.getPath());
                File root=new File(c.getCacheDir(),"image-search-share").getCanonicalFile();
                if (!copy.getName().matches("query-[a-zA-Z0-9_-]+[.]img") || !copy.isFile()
                        || !root.equals(copy.getCanonicalFile().getParentFile())) throw new IOException(UNAVAILABLE);
                try (var blocked=db.getReadableDatabase().rawQuery(
                        "SELECT 1 FROM media m WHERE m.uri=? AND NOT ("+VISIBLE+") LIMIT 1",
                        new String[]{sharedFrom.toString()})) {
                    if (blocked.moveToFirst()) throw new IOException(UNAVAILABLE);
                }
                return;
            }
            if (id<=0 || HiddenStorage.isHiddenRelativePath(local.getPath())) throw new IOException(UNAVAILABLE);
            try (var row=db.getReadableDatabase().rawQuery(
                    "SELECT m.path FROM media m WHERE m.id=? AND m.uri=? AND m.size=? AND m.date_modified=? AND "+VISIBLE,
                    new String[]{Long.toString(id),local.toString(),Long.toString(bytes),Long.toString(modified)})) {
                if (!row.moveToFirst() || HiddenStorage.isHiddenRelativePath(row.getString(0)))
                    throw new IOException(UNAVAILABLE);
                if ("file".equals(local.getScheme()) && local.getPath()!=null) {
                    File f=new File(local.getPath());
                    if (!f.isFile() || !f.canRead() || HiddenStorage.isHiddenPath(f)
                            || !f.getCanonicalFile().equals(new File(row.getString(0)).getCanonicalFile())
                            || (bytes>0 && f.length()!=bytes)
                            || (modified>0 && f.lastModified()/1000!=modified/1000)) throw new IOException(UNAVAILABLE);
                } else if (restricted(c,local)) throw new IOException(UNAVAILABLE);
            }
        }
    }

    record Copy(byte[] jpeg,int width,int height) {}

    static Copy prepare(Context context,Source source,RectF crop) throws IOException {
        source.requireLive(context);
        if (crop!=null && !(crop.left>=0 && crop.top>=0 && crop.right<=1 && crop.bottom<=1
                && crop.left<crop.right && crop.top<crop.bottom))
            throw new IOException("框选区域无效，请重新框选");
        Bitmap decoded=ImageSearchPixels.decode(context,source.local(),EDGE,crop);
        try {
            return encode(decoded);
        } finally {
            decoded.recycle();
        }
    }

    // A fresh, opaque sRGB canvas drops alpha, EXIF, XMP, gain maps and source profiles.
    static Copy encode(Bitmap image) throws IOException {
        int edge=EDGE;
        while (edge>=640) {
            checkCancelled();
            float ratio=Math.min(1f,(float)edge/Math.max(image.getWidth(),image.getHeight()));
            int w=Math.max(1,Math.round(image.getWidth()*ratio)), h=Math.max(1,Math.round(image.getHeight()*ratio));
            Bitmap clean=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            try {
                Canvas canvas=new Canvas(clean);
                canvas.drawColor(Color.WHITE);
                canvas.drawBitmap(image,null,new Rect(0,0,w,h),new Paint(Paint.FILTER_BITMAP_FLAG));
                ByteArrayOutputStream buffer=new ByteArrayOutputStream(65536);
                for(int quality : new int[]{90,80}) {
                    checkCancelled();
                    buffer.reset();
                    if (!clean.compress(Bitmap.CompressFormat.JPEG,quality,buffer) || buffer.size()==0)
                        throw new IOException("生成搜图副本失败");
                    if (buffer.size()<=LIMIT) return new Copy(buffer.toByteArray(),w,h);
                }
            } finally {
                clean.recycle();
            }
            edge=edge*3/4;
        }
        throw new IOException("副本过大，请缩小框选范围");
    }

    static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }
}
