package com.animeshelf.app;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.function.BooleanSupplier;
import java.util.UUID;

/** A URI is a locator, not proof that a returning file owns the annotations at that URI. */
final class OfflineIdentity {
    private OfflineIdentity() {}

    static final String UNPROTECTED =
            " AND NOT EXISTS(SELECT 1 FROM hidden_records h WHERE h.media_id=media.id AND h.state<>1)"
            +" AND NOT EXISTS(SELECT 1 FROM file_journal j WHERE j.media_id=media.id AND j.status IN('STAGING','COMMITTED','PURGING'))";
    static final String ELIGIBLE = "deleted=0 AND excluded=0 AND hidden=0"+UNPROTECTED;

    record Match(long id,String uri,String hash,long modified,String path) {}
    enum Result { SAME, DIFFERENT, RETRY }
    static final class Retry extends IllegalStateException {
        Retry(){super("暂时无法核实离线文件，已保留原记录，请重试");}
    }
    record Stamp(Object key,long size,long modified){
        static Stamp read(File file)throws IOException{
            var a=Files.readAttributes(file.toPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(!a.isRegularFile())throw new IOException("媒体文件类型变化");
            return new Stamp(a.fileKey(),a.size(),a.lastModifiedTime().toMillis());
        }
    }
    record Proof(Match before,String location,long size,long modified,Stamp stamp,Result result){
        boolean current(Models.MediaItem m,String uri){
            if(result==Result.RETRY||!location.equals(uri)||size!=m.size||modified!=m.dateModified)return false;
            if(stamp==null)return true;
            try{return stamp.equals(Stamp.read(new File(m.path)));}
            catch(IOException|SecurityException changed){return false;}
        }
    }

    // Two plausible owners are enough to refuse the association. Never arbitrarily pick the first.
    static Match candidate(SQLiteDatabase db,Models.MediaItem image) {
        if(image.size<=0 || image.name==null || image.name.isEmpty())return null;
        String sql="SELECT id,uri,hash,date_modified,path FROM media WHERE volume=? COLLATE NOCASE AND folder_key=?"
                +" AND name=? AND offline=1 AND deleted=0 AND size=? AND hidden=0 AND is_video=?"
                +" AND uri NOT LIKE 'offline:migration-proof/%'"
                +" AND ((date_modified=? AND date_modified>0) OR hash<>'') LIMIT 2";
        String[] args={image.volume,FolderUtils.normalize(image.relativePath),image.name,""+image.size,
                image.video?"1":"0",""+image.dateModified};
        try(var c=db.rawQuery(sql,args)){
            if(!c.moveToFirst())return null;
            Match match=new Match(c.getLong(0),c.getString(1),c.getString(2),c.getLong(3),c.getString(4));
            return c.moveToNext()?null:match;
        }
    }

    // Only returning files with an existing digest need a content read. The transaction only rechecks the row and cheap local file attributes.
    static Proof preflight(Context context,SQLiteDatabase db,Models.MediaItem image,BooleanSupplier stop){
        Match old=candidate(db,image);
        if(old==null||old.hash==null||old.hash.isEmpty())return null;
        if(!old.uri.equals(image.uri)){
            try(var c=db.rawQuery("SELECT 1 FROM media WHERE uri=? AND offline=0",new String[]{image.uri})){
                if(c.moveToFirst())return null;
            }
        }
        return verify(context,image,old,image.uri,stop);
    }

    static Proof verify(Context context,Models.MediaItem image,Match old,String location,BooleanSupplier stop){
        var retry=new Proof(old,location,image.size,image.dateModified,null,Result.RETRY);
        if(stop.getAsBoolean()||Thread.currentThread().isInterrupted())return retry;
        if(old.hash==null||old.hash.isEmpty()){
            if(image.dateModified<=0)return retry;
            return new Proof(old,location,image.size,image.dateModified,null,
                    image.dateModified==old.modified?Result.SAME:Result.DIFFERENT);
        }
        if(!BackupMedia.validDigest(old.hash))return retry;
        Uri uri=Uri.parse(location);
        File file=null;
        Stamp stamp=null;
        try{
            if("file".equals(uri.getScheme())){
                if(image.path==null||uri.getPath()==null)return retry;
                file=new File(image.path);
                if(!Uri.fromFile(file).equals(uri)&&!file.equals(new File(uri.getPath())))return retry;
                stamp=Stamp.read(file);
                if(stamp.size!=image.size||stamp.modified!=image.dateModified)return retry;
            }else if(!"content".equals(uri.getScheme()))return retry;
            else if(image.path!=null&&new File(image.path).isFile()){
                stamp=Stamp.read(new File(image.path));
                if(stamp.size!=image.size||stamp.modified!=image.dateModified)return retry;
            }
            // Read the actual document, never a local namesake. A short stream is not evidence of replacement.
            MessageDigest sha=MessageDigest.getInstance("SHA-256");
            long bytes=0;
            try(InputStream in=file==null?context.getContentResolver().openInputStream(uri):new FileInputStream(file)){
                if(in==null)return retry;
                byte[] buffer=new byte[64*1024];
                for(int n;(n=in.read(buffer))!=-1;){
                    if(n==0||stop.getAsBoolean()||Thread.currentThread().isInterrupted())return retry;
                    bytes+=n;
                    if(bytes>image.size)return retry;
                    sha.update(buffer,0,n);
                }
            }
            if(bytes!=image.size||stop.getAsBoolean()||Thread.currentThread().isInterrupted()
                    ||stamp!=null&&!stamp.equals(Stamp.read(new File(image.path))))return retry;
            if(stamp==null&&!providerUnchanged(context,uri,image))return retry;
            return new Proof(old,location,bytes,image.dateModified,stamp,
                    old.hash.equalsIgnoreCase(StorageAccess.hex(sha.digest()))?Result.SAME:Result.DIFFERENT);
        }catch(Exception unavailable){return retry;}
    }

    // For documents without a readable path the provider is the only source of a version.
    private static boolean providerUnchanged(Context context,Uri uri,Models.MediaItem m){
        boolean system="media".equals(uri.getAuthority());
        String[] columns={"_display_name","_size",system?"date_modified":"last_modified"};
        try(var q=context.getContentResolver().query(uri,columns,null,null,null)){
            if(q==null||!q.moveToFirst()||!m.name.equals(q.getString(0))||m.size!=q.getLong(1))return false;
            long modified=q.getLong(2);
            return (system?modified*1000L:modified)==m.dateModified&&!q.moveToNext();
        }
    }

    static String prepare(SQLiteDatabase db,Models.MediaItem incoming,Proof proof) {
        if(proof!=null&&!proof.current(incoming,incoming.uri))throw new Retry();
        long occupied=0;
        try(var row=db.rawQuery("SELECT id,offline,deleted,hidden FROM media WHERE uri=?",new String[]{incoming.uri})){
            if(row.moveToFirst()){
                if(row.getInt(1)==0){
                    if(proof!=null)throw new Retry();
                    return null;
                }
                if(row.getInt(2)!=0||row.getInt(3)!=0)throw new IllegalStateException("离线记录当前不可修改");
                if(incoming.size<=0)throw new Retry();
                occupied=row.getLong(0);
            }
        }
        Match target=candidate(db,incoming);
        if(proof!=null&&!proof.before.equals(target))throw new Retry();
        boolean verified=false;
        if(target!=null&&(occupied==0||occupied==target.id())){
            if(target.hash==null||target.hash.isEmpty()){
                verified=incoming.dateModified>0&&incoming.dateModified==target.modified;
            }else{
                if(proof==null)throw new Retry();
                verified=proof.result==Result.SAME;
            }
        }
        if(Thread.currentThread().isInterrupted())throw new Retry();
        if(verified||occupied!=0){
            // Free the unique URI on mismatch but retain the old row, historical date and all relations.
            long id=verified?target.id():occupied;
            var values=new android.content.ContentValues();
            values.put("uri",verified?incoming.uri:"offline:replaced/"+UUID.randomUUID());
            if(db.update("media",values,"id=? AND offline=1 AND deleted=0 AND hidden=0"+UNPROTECTED,
                    new String[]{""+id})!=1)throw new Retry();
        }
        return verified&&BackupMedia.validDigest(target.hash())?target.hash():null;
    }
}
