package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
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

        private static long number(Cursor row,String name) {
            int index=row.getColumnIndex(name);
            return index<0 || row.isNull(index)?-1:row.getLong(index);
        }

        // Unknown attributes require seeing this exact JPEG. A positive mismatch always blocks
        // delivery, even if the user already saw a preview. Never query providers while browsing.
        private boolean matchesProvider(Context c) throws IOException {
            if (sharedFrom!=null) return false;
            if ("file".equals(local.getScheme())) return bytes>0 && modified>0;
            boolean media=MediaStore.AUTHORITY.equals(local.getAuthority());
            String time=media?MediaStore.MediaColumns.DATE_MODIFIED:DocumentsContract.Document.COLUMN_LAST_MODIFIED;
            String[] columns=!media?new String[]{OpenableColumns.SIZE,time}
                    :Build.VERSION.SDK_INT>=30?new String[]{OpenableColumns.SIZE,time,MediaStore.MediaColumns.IS_PENDING,
                        MediaStore.MediaColumns.RELATIVE_PATH,MediaStore.MediaColumns.IS_TRASHED}
                    :new String[]{OpenableColumns.SIZE,time,MediaStore.MediaColumns.IS_PENDING,MediaStore.MediaColumns.RELATIVE_PATH};
            try (Cursor row=c.getContentResolver().query(local,columns,null,null,null)) {
                if (row==null) return false;
                if (!row.moveToFirst()) throw new IOException(UNAVAILABLE);
                if (media) {
                    int path=row.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH);
                    if (number(row,MediaStore.MediaColumns.IS_PENDING)>0
                            || Build.VERSION.SDK_INT>=30 && number(row,MediaStore.MediaColumns.IS_TRASHED)>0
                            || path>=0 && HiddenStorage.isHiddenRelativePath(row.getString(path))) throw new IOException(UNAVAILABLE);
                }
                long size=number(row,OpenableColumns.SIZE), stamp=number(row,time);
                // The library stores milliseconds. MediaStore returns seconds, documents use millis.
                long expected=media?modified/1000:modified;
                if (size==0 || size>0 && bytes>0 && size!=bytes || stamp>0 && expected>0 && stamp!=expected)
                    throw new IOException(UNAVAILABLE);
                return size>0 && bytes>0 && stamp>0 && expected>0;
            } catch (SecurityException revoked) {
                throw new IOException(UNAVAILABLE,revoked);
            } catch (RuntimeException unsupported) {
                // Some providers expose a readable stream without supporting all requested columns.
                return false;
            }
        }

        boolean requireTransferable(Context c) throws IOException {
            requireLive(c);
            if (id>0 && "content".equals(local.getScheme())) {
                try (var fd=c.getContentResolver().openAssetFileDescriptor(local,"r")) {
                    if (fd==null) throw new IOException(UNAVAILABLE);
                    long length=fd.getLength();
                    if (length==0 || length>0 && bytes>0 && length!=bytes) throw new IOException(UNAVAILABLE);
                }
            }
            return matchesProvider(c);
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

    record Copy(byte[] jpeg,int width,int height,boolean verified) {}

    static Copy prepare(Context context,Source source,RectF crop) throws IOException {
        source.requireLive(context);
        if (crop!=null && !(crop.left>=0 && crop.top>=0 && crop.right<=1 && crop.bottom<=1
                && crop.left<crop.right && crop.top<crop.bottom))
            throw new IOException("框选区域无效，请重新框选");
        boolean verified=source.matchesProvider(context);
        checkCancelled();
        Bitmap decoded=ImageSearchPixels.decode(context,source.local(),EDGE,crop);
        try {
            return encode(decoded,verified);
        } finally {
            decoded.recycle();
        }
    }

    // A fresh, opaque sRGB canvas drops alpha, EXIF, XMP, gain maps and source profiles.
    static Copy encode(Bitmap image) throws IOException { return encode(image,false); }

    private static Copy encode(Bitmap image,boolean verified) throws IOException {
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
                    if (buffer.size()<=LIMIT) return new Copy(buffer.toByteArray(),w,h,verified);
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
