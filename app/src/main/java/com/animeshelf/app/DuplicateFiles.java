package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.IntConsumer;

final class DuplicateFiles {
    static final String VISIBLE="deleted=0 AND excluded=0 AND offline=0";
    static final String FROM="media m JOIN duplicate_checks d ON d.media_id=m.id "
            +"AND d.uri=m.uri AND d.indexed_size=COALESCE(m.size,0) AND d.modified=COALESCE(m.date_modified,0)";
    static final String MATCH="EXISTS (SELECT 1 FROM duplicate_checks other JOIN media peer ON peer.id=other.media_id "
            +"WHERE other.hash=d.hash AND other.media_id<>d.media_id AND peer.deleted=0 AND peer.excluded=0 "
            +"AND peer.offline=0 AND other.uri=peer.uri AND other.indexed_size=COALESCE(peer.size,0) AND other.modified=COALESCE(peer.date_modified,0))";

    static void ensure(SQLiteDatabase sql){
        sql.execSQL("CREATE TABLE IF NOT EXISTS duplicate_checks (media_id INTEGER PRIMARY KEY REFERENCES media(id) ON DELETE CASCADE,"
                +"uri TEXT NOT NULL,indexed_size INTEGER NOT NULL,modified INTEGER NOT NULL,hash TEXT NOT NULL)");
        sql.execSQL("CREATE INDEX IF NOT EXISTS duplicate_checks_hash ON duplicate_checks(hash)");
    }

    private static final class Candidate {
        final long id,indexedSize,modified;
        final Uri uri;
        final String localPath;
        File file;
        long size=-1,mtime;
        String hash;
        boolean failed;
        Candidate(Cursor row){
            id=row.getLong(0);uri=Uri.parse(row.getString(1));
            indexedSize=row.getLong(3);modified=row.getLong(4);
            localPath="file".equals(uri.getScheme())?uri.getPath():row.getString(2);
        }
        void resolveLocal(){
            String path=localPath;
            if(path!=null&&!path.isEmpty()){
                File local=new File(path);
                if(local.isFile()&&local.canRead())file=local;
            }
        }
    }

    static int verify(Context context,AppDatabase db,IntConsumer progress)throws Exception{
        SQLiteDatabase sql=db.getWritableDatabase();
        List<Candidate> candidates=new ArrayList<>();
        try(Cursor rows=sql.rawQuery("SELECT id,uri,path,COALESCE(size,0),COALESCE(date_modified,0) FROM media WHERE "+VISIBLE,null)){
            while(rows.moveToNext()){checkInterrupted();candidates.add(new Candidate(rows));}
        }
        Map<Long,Integer> sizes=new HashMap<>();
        byte[] buffer=new byte[128*1024];
        int unreadable=0,checked=0;
        for(Candidate candidate:candidates){
            checkInterrupted();
            try{
                candidate.resolveLocal();
                if(candidate.file!=null){
                    candidate.size=candidate.file.length();
                    candidate.mtime=candidate.file.lastModified();
                }else{
                    try(ParcelFileDescriptor descriptor=context.getContentResolver().openFileDescriptor(candidate.uri,"r")){
                        if(descriptor!=null)candidate.size=descriptor.getStatSize();
                    }catch(IOException|RuntimeException ignored){}
                    if(candidate.size<0){
                        hash(context,candidate,buffer);
                        if(++checked%16==0||checked==1)progress.accept(checked);
                    }
                }
                sizes.merge(candidate.size,1,Integer::sum);
            }catch(IOException|RuntimeException error){candidate.failed=true;unreadable++;}
        }
        Map<String,Integer> counts=new HashMap<>();
        for(Candidate candidate:candidates){
            checkInterrupted();
            if(candidate.failed||sizes.getOrDefault(candidate.size,0)<2)continue;
            try{
                if(candidate.hash==null){
                    hash(context,candidate,buffer);
                    if(++checked%16==0||checked==1)progress.accept(checked);
                }
                counts.merge(candidate.hash,1,Integer::sum);
            }catch(IOException|RuntimeException error){candidate.failed=true;unreadable++;}
        }
        synchronized(SidecarManager.LOCK){
            checkInterrupted();
            sql.beginTransactionNonExclusive();
            try(SQLiteStatement insert=sql.compileStatement("INSERT INTO duplicate_checks(media_id,uri,indexed_size,modified,hash) "
                    +"SELECT id,uri,COALESCE(size,0),COALESCE(date_modified,0),? FROM media WHERE id=? AND uri=? "
                    +"AND COALESCE(size,0)=? AND COALESCE(date_modified,0)=? AND "+VISIBLE)){
                sql.delete("duplicate_checks",null,null);
                for(Candidate candidate:candidates){
                    if(candidate.failed||candidate.hash==null||counts.getOrDefault(candidate.hash,0)<2)continue;
                    checkInterrupted();
                    insert.bindString(1,candidate.hash);insert.bindLong(2,candidate.id);insert.bindString(3,candidate.uri.toString());
                    insert.bindLong(4,candidate.indexedSize);insert.bindLong(5,candidate.modified);insert.executeInsert();
                }
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
        }
        return unreadable;
    }

    private static void hash(Context context,Candidate candidate,byte[] buffer)throws Exception{
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        long size=0;
        try(InputStream in=candidate.file!=null?new FileInputStream(candidate.file)
                :context.getContentResolver().openInputStream(candidate.uri)){
            if(in==null)throw new IOException("无法读取媒体");
            int read;
            while((read=in.read(buffer))!=-1){
                checkInterrupted();digest.update(buffer,0,read);size+=read;
            }
        }
        if((candidate.size>=0&&size!=candidate.size)||candidate.file!=null
                &&(candidate.file.length()!=size||candidate.file.lastModified()!=candidate.mtime))
            throw new IOException("校验期间文件已变化");
        candidate.size=size;candidate.hash=FileOperations.hex(digest.digest());
    }

    private static void checkInterrupted()throws InterruptedException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
    }
}
