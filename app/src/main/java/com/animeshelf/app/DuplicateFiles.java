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
                +"uri TEXT NOT NULL,indexed_size INTEGER NOT NULL,modified INTEGER NOT NULL,hash TEXT NOT NULL,"
                +"verified_size INTEGER NOT NULL DEFAULT -1,file_modified INTEGER NOT NULL DEFAULT -1)");
        Set<String> columns=new HashSet<>();
        try(Cursor rows=sql.rawQuery("PRAGMA table_info(duplicate_checks)",null)){
            while(rows.moveToNext())columns.add(rows.getString(1));
        }
        if(!columns.contains("verified_size"))sql.execSQL("ALTER TABLE duplicate_checks ADD COLUMN verified_size INTEGER NOT NULL DEFAULT -1");
        if(!columns.contains("file_modified"))sql.execSQL("ALTER TABLE duplicate_checks ADD COLUMN file_modified INTEGER NOT NULL DEFAULT -1");
        sql.execSQL("CREATE INDEX IF NOT EXISTS duplicate_checks_hash ON duplicate_checks(hash)");
        sql.execSQL("CREATE TABLE IF NOT EXISTS duplicate_scan_state(id INTEGER PRIMARY KEY,unreadable INTEGER NOT NULL)");
    }

    static Integer saved(AppDatabase library){
        try(Cursor rows=library.getReadableDatabase().rawQuery("SELECT unreadable FROM duplicate_scan_state WHERE id=1"
                +" UNION ALL SELECT 0 WHERE EXISTS(SELECT 1 FROM duplicate_checks) LIMIT 1",null)){
            return rows.moveToFirst()?rows.getInt(0):null;
        }
    }

    private static final class Candidate {
        final long id,indexedSize,modified;
        final Uri uri;
        final String localPath;
        File file;
        final String previousHash;
        final long previousSize,previousMtime;
        long size=-1,mtime=-1;
        String hash;
        boolean failed;
        Candidate(Cursor row){
            id=row.getLong(0);uri=Uri.parse(row.getString(1));
            indexedSize=row.getLong(3);modified=row.getLong(4);
            localPath="file".equals(uri.getScheme())?uri.getPath():row.getString(2);
            previousHash=row.getString(5);
            previousSize=row.isNull(6)?-1:row.getLong(6);
            previousMtime=row.isNull(7)?-1:row.getLong(7);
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
        long epoch=FileJobs.epoch(context);
        try(Cursor rows=sql.rawQuery("SELECT m.id,m.uri,m.path,COALESCE(m.size,0),COALESCE(m.date_modified,0),"
                +"d.hash,d.verified_size,d.file_modified FROM media m LEFT JOIN duplicate_checks d ON d.media_id=m.id"
                +" AND d.uri=m.uri AND d.indexed_size=COALESCE(m.size,0) AND d.modified=COALESCE(m.date_modified,0)"
                +" WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0",null)){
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
                if(candidate.hash==null&&candidate.size==candidate.previousSize&&candidate.mtime==candidate.previousMtime)
                    candidate.hash=candidate.previousHash;
                sizes.merge(candidate.size,1,Integer::sum);
            }catch(IOException|RuntimeException error){candidate.failed=true;unreadable++;}
        }
        for(Candidate candidate:candidates){
            checkInterrupted();
            if(candidate.failed||sizes.getOrDefault(candidate.size,0)<2)continue;
            try{
                if(candidate.hash==null){
                    hash(context,candidate,buffer);
                    if(++checked%16==0||checked==1)progress.accept(checked);
                }
            }catch(IOException|RuntimeException error){candidate.failed=true;unreadable++;}
        }
        synchronized(SidecarManager.LOCK){
            checkInterrupted();
            if(FileJobs.epoch(context)!=epoch)throw new IOException("图库已更新，请重新查找");
            sql.beginTransactionNonExclusive();
            try(SQLiteStatement insert=sql.compileStatement("INSERT OR REPLACE INTO duplicate_checks"
                    +"(media_id,uri,indexed_size,modified,hash,verified_size,file_modified) "
                    +"SELECT id,uri,COALESCE(size,0),COALESCE(date_modified,0),?,?,? FROM media WHERE id=? AND uri=? "
                    +"AND COALESCE(size,0)=? AND COALESCE(date_modified,0)=? AND "+VISIBLE);
                SQLiteStatement remove=sql.compileStatement("DELETE FROM duplicate_checks WHERE media_id=? AND uri=? AND indexed_size=? AND modified=?")){
                for(Candidate candidate:candidates){
                    checkInterrupted();
                    if(candidate.failed||candidate.hash==null){
                        if(candidate.previousHash==null)continue;
                        remove.bindLong(1,candidate.id);
                        remove.bindString(2,candidate.uri.toString());
                        remove.bindLong(3,candidate.indexedSize);
                        remove.bindLong(4,candidate.modified);
                        remove.executeUpdateDelete();
                    }else if(!candidate.hash.equals(candidate.previousHash)||candidate.size!=candidate.previousSize||candidate.mtime!=candidate.previousMtime){
                        insert.bindString(1,candidate.hash);
                        insert.bindLong(2,candidate.size);
                        insert.bindLong(3,candidate.mtime);
                        insert.bindLong(4,candidate.id);
                        insert.bindString(5,candidate.uri.toString());
                        insert.bindLong(6,candidate.indexedSize);
                        insert.bindLong(7,candidate.modified);
                        insert.executeInsert();
                    }
                }
                sql.execSQL("INSERT OR REPLACE INTO duplicate_scan_state(id,unreadable) VALUES(1,?)",new Object[]{unreadable});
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
