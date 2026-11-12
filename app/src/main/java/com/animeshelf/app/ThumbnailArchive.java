package com.animeshelf.app;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.os.CancellationSignal;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Cache payloads are bounded, staged and restricted to generated flat filenames. */
final class ThumbnailArchive {
    static boolean valid(String name){return name.matches("[0-9a-f]{64}-[0-9a-f]{64}\\.webp");}
    static void write(Context c,ZipOutputStream zip,Set<String> allowed,SQLiteDatabase db)throws Exception{
        ThumbnailLoader loader=ThumbnailLoader.get(c);
        Set<String> written=new HashSet<>();
        long total=0;
        synchronized(loader.diskLock){
            File[] files=loader.disk.listFiles();
            if(files!=null)for(File file:files){
                String name=file.getName();
                if(!valid(name)||!file.isFile()||!allowed.contains(name.substring(0,64)))continue;
                total=checkSize(total,file.length());
                zip.putNextEntry(new ZipEntry("thumbnails/"+name));
                Files.copy(file.toPath(),zip);
                zip.closeEntry();
                written.add(name);
            }
        }
        // A restored image may never have been opened at its current URI.
        try(Cursor restored=db.rawQuery("SELECT m.uri,m.date_modified,m.size,m.is_video FROM media m "
                +"JOIN (SELECT DISTINCT media_id FROM file_journal WHERE operation='TRASH' "
                +"AND status IN('COMPLETE','BACKUP_COMPLETE')) j ON j.media_id=m.id WHERE m.deleted=0 AND m.offline=0",null)){
            while(restored.moveToNext()){
                String uri=restored.getString(0);
                String name=ThumbnailLoader.cacheName(uri,uri+"@320@"+restored.getLong(1)+":"+restored.getLong(2));
                if(written.contains(name))continue;
                byte[] bytes=generate(loader,uri,restored.getInt(3)!=0);
                if(bytes==null)continue;
                total=checkSize(total,bytes.length);
                zip.putNextEntry(new ZipEntry("thumbnails/"+name));
                zip.write(bytes);
                zip.closeEntry();
                written.add(name);
            }
        }
    }
    private static byte[] generate(ThumbnailLoader loader,String uri,boolean video){
        Bitmap bitmap=null;
        try{
            bitmap=loader.decode(uri,320,new CancellationSignal(),video);
            if(bitmap==null)return null;
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            return bitmap.compress(Bitmap.CompressFormat.WEBP,80,out)?out.toByteArray():null;
        }catch(Exception|OutOfMemoryError unavailable){
            return null;
        }finally{if(bitmap!=null)bitmap.recycle();}
    }
    private static long checkSize(long total,long size)throws IOException{
        if(size>2*1024*1024||total+size>256L*1024*1024)
            throw new IOException("缩略图缓存超过备份限制，请清理缓存后重试");
        return total+size;
    }
    static int stage(Context c,android.net.Uri uri,File db)throws Exception{File dir=new File(db.getPath()+".thumbs");int count=0;long total=0;Set<String> seen=new HashSet<>();try(InputStream in=c.getContentResolver().openInputStream(uri);ZipInputStream zip=new ZipInputStream(in)){ZipEntry e;byte[] buffer=new byte[32768];while((e=zip.getNextEntry())!=null){if(!e.getName().startsWith("thumbnails/"))continue;String name=e.getName().substring(11);if(!valid(name)||!seen.add(name)||++count>100000)throw new IOException("缩略图备份条目无效");if(!dir.isDirectory()&&!dir.mkdir())throw new IOException("无法准备缩略图恢复");long size=0;try(OutputStream out=new FileOutputStream(new File(dir,name))){int n;while((n=zip.read(buffer))!=-1){size+=n;total+=n;if(size>2*1024*1024||total>256L*1024*1024)throw new IOException("缩略图备份过大");out.write(buffer,0,n);}}}}catch(Exception error){discard(dir);throw error;}return count;}
    static void discard(File dir){File[] files=dir.listFiles();if(files!=null)for(File f:files)if(f.isFile())f.delete();dir.delete();}
    static void restore(Context c,File db)throws Exception{File staged=new File(db.getPath()+".thumbs");ThumbnailLoader loader=ThumbnailLoader.get(c);synchronized(loader.requests){for(ThumbnailLoader.Request request:loader.requests.values()){request.cancel.cancel();loader.workers.remove(request);}loader.requests.clear();}loader.clearMemory();synchronized(loader.diskLock){File[] old=loader.disk.listFiles();if(old!=null)for(File f:old)if(f.isFile()&&!f.delete())throw new IOException("图库已还原，但旧缩略图缓存无法清理");File[] files=staged.listFiles();if(files!=null)for(File file:files){if(!valid(file.getName()))throw new IOException("缩略图恢复文件名无效");Files.copy(file.toPath(),new File(loader.disk,file.getName()).toPath(),StandardCopyOption.REPLACE_EXISTING);}}discard(staged);}
}
