package com.animeshelf.app.imagesearch;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Process;
import androidx.core.content.IntentCompat;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;

final class ImageSearchSharedQuery {
    private static final long MAX_BYTES=100L*1024*1024;
    private static final long KEEP_MS=7L*24*60*60*1000;

    static Uri incoming(Intent intent) {
        if (!Intent.ACTION_SEND.equals(intent.getAction()) || intent.getType()==null
                || !intent.getType().startsWith("image/")) return null;
        try {
            Uri uri=IntentCompat.getParcelableExtra(intent,Intent.EXTRA_STREAM,Uri.class);
            ClipData clip=intent.getClipData();
            if (uri==null && clip!=null && clip.getItemCount()>0) uri=clip.getItemAt(0).getUri();
            return uri!=null && "content".equals(uri.getScheme()) && uri.getAuthority()!=null?uri:null;
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    static Uri persist(Context context,Uri uri) throws IOException {
        String authority=uri.getAuthority();
        String ownShare=context.getPackageName()+".share";
        if (!"content".equals(uri.getScheme()) || authority==null
                || authority.equals(ownShare) || authority.endsWith("@"+ownShare)
                || context.checkUriPermission(uri,Process.myPid(),Process.myUid(),Intent.FLAG_GRANT_READ_URI_PERMISSION)
                !=PackageManager.PERMISSION_GRANTED) throw new IOException("没有分享图片的读取授权");
        File directory=new File(context.getCacheDir(),"image-search-share");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("无法创建分享缓存");
        File[] files=directory.listFiles();
        if (files!=null) {
            long expire=System.currentTimeMillis()-KEEP_MS;
            for (File old:files) if (old.lastModified()<expire) old.delete();
        }
        File temp=File.createTempFile("query-",".part",directory);
        try {
            try (InputStream in=context.getContentResolver().openInputStream(uri);
                 FileOutputStream out=new FileOutputStream(temp)) {
                if (in==null) throw new IOException("无法打开分享图片");
                byte[] buffer=new byte[64*1024];
                long total=0;
                int count;
                while ((count=in.read(buffer))!=-1) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                    total+=count;
                    if (total>MAX_BYTES) throw new IOException("分享图片超过 100 MB");
                    out.write(buffer,0,count);
                }
                if (total==0) throw new IOException("分享图片为空");
            }
            File saved=new File(directory,temp.getName().replace(".part",".img"));
            if (!temp.renameTo(saved)) throw new IOException("无法保存分享图片");
            return Uri.fromFile(saved);
        } finally {
            temp.delete();
        }
    }
}
