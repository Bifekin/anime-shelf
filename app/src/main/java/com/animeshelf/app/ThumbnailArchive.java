package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.os.CancellationSignal;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Cache payloads are bounded, staged, stored uncompressed (STORED) and moved atomically on restore. */
final class ThumbnailArchive {
    private static final int[] PRIORITY_SIZES={320,240,480,160,512,640,720,200,256,384};

    static boolean valid(String name){return name.matches("[0-9a-f]{64}-[0-9a-f]{64}\\.webp");}

    static void write(Context c,ZipOutputStream zip,Set<String> allowed,SQLiteDatabase db,TaskUi.Progress progress)throws Exception{
        ThumbnailLoader loader=ThumbnailLoader.get(c);
        Set<String> written=new HashSet<>();
        long total=0;
        byte[] copyBuf=new byte[65536];
        CRC32 crc=new CRC32();
        ByteArrayOutputStream reusableBytes=new ByteArrayOutputStream(65536);
        synchronized(loader.diskLock){
            for(File file:loader.listCachedFilesLocked()){
                FolderMigration.check(progress);
                String name=file.getName();
                if(!valid(name)||!file.isFile()||!allowed.contains(name.substring(0,64))||written.contains(name))continue;
                total=checkSize(total,file.length());
                reusableBytes.reset();
                crc.reset();
                try(InputStream in=new FileInputStream(file)){
                    for(int n;(n=in.read(copyBuf))!=-1;){
                        crc.update(copyBuf,0,n);
                        reusableBytes.write(copyBuf,0,n);
                    }
                }
                int len=reusableBytes.size();
                ZipEntry entry=new ZipEntry("thumbnails/"+name);
                entry.setMethod(ZipEntry.STORED);
                entry.setSize(len);
                entry.setCompressedSize(len);
                entry.setCrc(crc.getValue());
                zip.putNextEntry(entry);
                reusableBytes.writeTo(zip);
                zip.closeEntry();
                written.add(name);
            }
        }
        // A restored image may never have been opened at its current URI.
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        try(Cursor restored=db.rawQuery("SELECT m.uri,m.date_modified,m.size,m.is_video,m.width,m.height,m.hash FROM media m "
                +"JOIN (SELECT DISTINCT media_id FROM file_journal WHERE operation='TRASH' "
                +"AND status IN('COMPLETE','BACKUP_COMPLETE')) j ON j.media_id=m.id WHERE m.deleted=0 AND m.offline=0",null)){
            while(restored.moveToNext()){
                FolderMigration.check(progress);
                String uri=restored.getString(0);
                boolean video=restored.getInt(3)!=0;
                String version=ThumbnailLoader.mediaVersion(restored.getLong(1),restored.getLong(2),
                        restored.getInt(4),restored.getInt(5),restored.getString(6),video);
                String name=sha256Hex(sha,uri)+"-"+sha256Hex(sha,ThumbnailLoader.key(uri,320,version,video))+".webp";
                if(written.contains(name))continue;
                byte[] bytes=generate(loader,uri,video);
                if(bytes==null)continue;
                total=checkSize(total,bytes.length);
                writeStoredBytes(zip,"thumbnails/"+name,bytes,crc);
                written.add(name);
            }
        }
    }

    private static void writeStoredBytes(ZipOutputStream zip,String entryName,byte[] bytes,CRC32 crc)throws IOException{
        crc.reset();
        crc.update(bytes);
        ZipEntry entry=new ZipEntry(entryName);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(bytes.length);
        entry.setCompressedSize(bytes.length);
        entry.setCrc(crc.getValue());
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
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
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(database.getPath(),null,SQLiteDatabase.OPEN_READONLY);
            Cursor rows=db.rawQuery("SELECT s.uri,s.date_modified,s.size,m.uri,m.date_modified,m.size,m.scan_token,m.is_video,"
                    +" s.width,s.height,s.hash,m.width,m.height,m.hash"
                    +" FROM archive_thumbnail_sources s JOIN media m ON m.id=s.id",null)){
            while(rows.moveToNext()){
                String old=rows.getString(0),current=rows.getString(3);
                String oldPrefix=sha256Hex(sha,old);
                List<File> candidates=bySource.get(oldPrefix);
                if(candidates==null)continue;
                boolean verified=rows.getInt(6)==BackupMedia.VERIFIED_TOKEN;
                boolean sameLocation=old.equals(current)&&rows.getLong(1)==rows.getLong(4)
                        &&rows.getLong(2)==rows.getLong(5)&&(!old.startsWith("content://media/")||verified);
                if(!sameLocation&&!verified)continue;

                boolean video=rows.getInt(7)!=0;
                String oldVersion=ThumbnailLoader.mediaVersion(rows.getLong(1),rows.getLong(2),
                        rows.getInt(8),rows.getInt(9),rows.getString(10),video);
                String newVersion=ThumbnailLoader.mediaVersion(rows.getLong(4),rows.getLong(5),
                        rows.getInt(11),rows.getInt(12),rows.getString(13),video);
                String oldLegacy=rows.getLong(1)+":"+rows.getLong(2);
                String oldWithoutHash=ThumbnailLoader.mediaVersion(rows.getLong(1),rows.getLong(2),
                        rows.getInt(8),rows.getInt(9),null,video);
                String currentPrefix=sha256Hex(sha,current);
                Map<String,File> remaining=new HashMap<>(candidates.size()*2);
                for(File file:candidates)remaining.put(file.getName(),file);
                boolean[] modes=video?new boolean[]{false,true}:new boolean[]{false};
                for(int size:PRIORITY_SIZES){
                    for(boolean firstFrame:modes){
                        String source=thumbName(sha,oldPrefix,old,size,oldVersion,firstFrame);
                        File hit=remaining.remove(source);
                        File unverifiedKey=remaining.remove(thumbName(sha,oldPrefix,old,size,oldWithoutHash,firstFrame));
                        File legacy=remaining.remove(thumbName(sha,oldPrefix,old,size,oldLegacy,firstFrame));
                        if(hit==null)hit=unverifiedKey!=null?unverifiedKey:legacy;
                        if(hit!=null){
                            installFile(hit,loader,thumbName(sha,currentPrefix,current,size,newVersion,firstFrame));
                            count++;
                        }
                        File untimed=remaining.remove(thumbName(sha,oldPrefix,old,size,"",firstFrame));
                        if(untimed!=null){
                            installFile(untimed,loader,thumbName(sha,currentPrefix,current,size,"",firstFrame));
                            count++;
                        }
                    }
                    if(remaining.isEmpty())break;
                }
                if(sameLocation){
                    for(File file:remaining.values()){installFile(file,loader,file.getName());count++;}
                }
            }
        }
        return count;
    }

    private static String thumbName(MessageDigest sha,String prefix,String uri,int size,String version,boolean video) {
        return prefix+"-"+sha256Hex(sha,ThumbnailLoader.key(uri,size,version,video))+".webp";
    }

    private static void installFile(File from,ThumbnailLoader loader,String target)throws IOException{
        File dest=loader.cacheFile(target);
        File parent=dest.getParentFile();
        if(parent!=null&&!parent.isDirectory()&&!parent.mkdirs()&&!parent.isDirectory()){
            throw new IOException("无法创建缩略图目录");
        }
        try{
            Files.move(from.toPath(),dest.toPath(),StandardCopyOption.REPLACE_EXISTING);
        }catch(IOException crossMount){
            Files.copy(from.toPath(),dest.toPath(),StandardCopyOption.REPLACE_EXISTING);
            from.delete();
        }
        loader.indexEntryLocked(target,dest.length());
    }

    static String sha256Hex(MessageDigest sha,String text){
        sha.reset();
        return FileOperations.hex(sha.digest(text.getBytes(StandardCharsets.UTF_8)));
    }
}
