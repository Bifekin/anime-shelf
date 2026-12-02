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
    static void write(Context c,ZipOutputStream zip,Set<String> allowed,SQLiteDatabase db,TaskUi.Progress progress)throws Exception{
        ThumbnailLoader loader=ThumbnailLoader.get(c);
        Set<String> written=new HashSet<>();
        long total=0;
        byte[] copyBuf=new byte[65536];
        synchronized(loader.diskLock){
            for(File file:loader.listCachedFilesLocked()){
                FolderMigration.check(progress);
                String name=file.getName();
                if(!valid(name)||!file.isFile()||!allowed.contains(name.substring(0,64))||written.contains(name))continue;
                total=checkSize(total,file.length());
                zip.putNextEntry(new ZipEntry("thumbnails/"+name));
                try(InputStream in=new FileInputStream(file)){
                    for(int n;(n=in.read(copyBuf))!=-1;)zip.write(copyBuf,0,n);
                }
                zip.closeEntry();
                written.add(name);
            }
        }
        // A restored image may never have been opened at its current URI.
        try(Cursor restored=db.rawQuery("SELECT m.uri,m.date_modified,m.size,m.is_video FROM media m "
                +"JOIN (SELECT DISTINCT media_id FROM file_journal WHERE operation='TRASH' "
                +"AND status IN('COMPLETE','BACKUP_COMPLETE')) j ON j.media_id=m.id WHERE m.deleted=0 AND m.offline=0",null)){
            while(restored.moveToNext()){
                FolderMigration.check(progress);
                String uri=restored.getString(0);
                boolean video=restored.getInt(3)!=0;
                String name=ThumbnailLoader.cacheName(uri,ThumbnailLoader.key(uri,320,restored.getLong(1)+":"+restored.getLong(2),video));
                if(written.contains(name))continue;
                byte[] bytes=generate(loader,uri,video);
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
    static final class Staging {
        final File directory;
        final Set<String> seen=new HashSet<>();
        final byte[] buffer=new byte[131072];
        int count;
        long total;
        Staging(File db) { directory=new File(db.getPath()+".thumbs"); }

        boolean add(ZipInputStream zip,ZipEntry entry,TaskUi.Progress progress)throws Exception{
            if(!entry.getName().startsWith("thumbnails/"))return false;
            String name=entry.getName().substring(11);
            if(!valid(name)||!seen.add(name)||++count>100000)throw new IOException("缩略图备份条目无效");
            if(!directory.isDirectory()&&!directory.mkdir())throw new IOException("无法准备缩略图恢复");
            long size=0;
            try(OutputStream out=new FileOutputStream(new File(directory,name))){
                for(int n;(n=zip.read(buffer))!=-1;){
                    FolderMigration.check(progress);
                    size+=n;
                    total=checkSize(total,n);
                    if(size>2*1024*1024)throw new IOException("缩略图备份条目过大");
                    out.write(buffer,0,n);
                }
            }
            return true;
        }
    }

    static void discard(File dir){
        File[] files=dir.listFiles();
        if(files!=null)for(File file:files)if(file.isFile())file.delete();
        dir.delete();
    }

    static int restore(Context c,File stage)throws Exception{
        File staged=new File(stage.getPath()+".thumbs");
        ThumbnailLoader loader=ThumbnailLoader.get(c);
        synchronized(loader.requests){
            for(ThumbnailLoader.Request request:loader.requests.values()){
                request.cancel.cancel();
                loader.workers.remove(request);
            }
            loader.requests.clear();
        }
        loader.clearMemory();
        synchronized(loader.diskLock){
            loader.clearDiskFilesLocked(true);
            if(!staged.isDirectory())return 0;
            int count=install(staged,loader,stage);
            discard(staged);
            return count;
        }
    }

    private static int install(File staged,ThumbnailLoader loader,File database)throws Exception{
        File[] files=staged.listFiles();
        if(files==null)return 0;
        Map<String,List<File>> bySource=new HashMap<>();
        for(File file:files){
            if(!valid(file.getName()))throw new IOException("缩略图恢复文件名无效");
            bySource.computeIfAbsent(file.getName().substring(0,64),ignored->new ArrayList<>()).add(file);
        }
        int count=0;
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(database.getPath(),null,SQLiteDatabase.OPEN_READONLY);
            Cursor rows=db.rawQuery("SELECT s.uri,s.date_modified,s.size,m.uri,m.date_modified,m.size,m.scan_token,m.is_video"
                    +" FROM archive_thumbnail_sources s JOIN media m ON m.id=s.id",null)){
            while(rows.moveToNext()){
                String old=rows.getString(0),current=rows.getString(3);
                String prefix=StorageAccess.hash(old.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                List<File> candidates=bySource.get(prefix);
                if(candidates==null)continue;
                boolean verified=rows.getInt(6)==BackupMedia.VERIFIED_TOKEN;
                if(old.equals(current)&&rows.getLong(1)==rows.getLong(4)&&(!old.startsWith("content://media/")||verified)){
                    for(File file:candidates){copy(file,loader,file.getName());count++;}
                }else if(verified){
                    Map<String,String> keys=new HashMap<>();
                    for(int size:new int[]{160,240,320,480,512,640,720}){
                        for(boolean firstFrame:rows.getInt(7)!=0?new boolean[]{false,true}:new boolean[]{false}){
                            keys.put(ThumbnailLoader.cacheName(old,ThumbnailLoader.key(old,size,rows.getLong(1)+":"+rows.getLong(2),firstFrame)),
                                    ThumbnailLoader.cacheName(current,ThumbnailLoader.key(current,size,rows.getLong(4)+":"+rows.getLong(5),firstFrame)));
                            keys.put(ThumbnailLoader.cacheName(old,ThumbnailLoader.key(old,size,"",firstFrame)),
                                    ThumbnailLoader.cacheName(current,ThumbnailLoader.key(current,size,"",firstFrame)));
                        }
                    }
                    for(File file:candidates){
                        String name=keys.get(file.getName());
                        if(name!=null){copy(file,loader,name);count++;}
                    }
                }
            }
        }
        return count;
    }

    private static void copy(File from,ThumbnailLoader loader,String target)throws IOException{
        File dest=loader.cacheFile(target);
        File parent=dest.getParentFile();
        if(parent!=null&&!parent.isDirectory()&&!parent.mkdirs()&&!parent.isDirectory()){
            throw new IOException("无法创建缩略图目录");
        }
        Files.copy(from.toPath(),dest.toPath(),StandardCopyOption.REPLACE_EXISTING);
        loader.indexEntryLocked(target,dest.length());
    }
}
