package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** Explicit disk-to-library restores. Never writes the media, the XMP or a shared recovery log. */
final class MetadataRestore {
    static final int MIN_GROUP = 4;
    private static final int WIDTH = 8;
    private static final int MAX_PACKET = 256 * 1024;
    private static final AtomicReference<MetadataRestore> ACTIVE = new AtomicReference<>();

    private record Prepared(RestoreSelection.Row row, SidecarManager.External packet, RestoreSidecars.Stamp original) {}
    private static final class Stop extends Exception {}

    private final MetadataWriteBatch batch;
    private final MetadataWriteBatch.Run initial;
    private final MetadataWriteBatch.Progress progress;
    private final SidecarManager reader;
    private final SQLiteDatabase sql;
    private volatile boolean stop;
    private long lastReport;

    MetadataRestore(MetadataWriteBatch batch, MetadataWriteBatch.Run initial, MetadataWriteBatch.Progress progress) {
        this.batch = batch;
        this.initial = initial;
        this.progress = progress;
        reader = batch.writer;
        sql = batch.sql;
    }

    static boolean running(){return ACTIVE.get()!=null;}
    static boolean pause(){
        MetadataRestore active=ACTIVE.get();
        if(active==null)return false;
        active.stop=true;
        return true;
    }

    static void end(MetadataWriteBatch batch,long id,String status,String error){
        synchronized(SidecarManager.LOCK){
            var active=ACTIVE.get();
            if(active!=null&&active.initial.id==id)active.stop=true;
            SQLiteDatabase sql=batch.sql;
            sql.beginTransactionNonExclusive();
            try{
                var run=batch.get(id);
                if(run!=null&&run.active()&&run.restoring()){
                    batch.finish(id,status,error);
                    sql.delete("metadata_restore_guards","run_id=?",new String[]{Long.toString(id)});
                }
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
        }
    }

    MetadataWriteBatch.Run run() throws Exception {
        if(!ACTIVE.compareAndSet(null,this))throw new IllegalStateException("已有还原任务正在执行");
        try{
            synchronized(SidecarManager.LOCK){
                var current=batch.get(initial.id);
                if(current==null||!current.active()||!current.restoring())return current;
                check();
                batch.finish(initial.id,"RUNNING",null);
            }
            boolean local=RestoreSelection.singleLocalFolder(sql,initial);
            while(true){
                check();
                var rows=RestoreSelection.page(sql,initial.id,local);
                if(rows.isEmpty())return complete();
                for(int start=0;start<rows.size();start+=WIDTH){
                    restore(rows.subList(start,Math.min(start+WIDTH,rows.size())));
                }
            }
        }catch(Stop paused){
            // SQLite may need to wait for its connection to store PAUSED. Preserve the
            // interrupt for the caller after the last durable bookkeeping operation.
            boolean interrupted=Thread.interrupted();
            try{return pauseOrInvalidate(null);}
            finally{if(interrupted)Thread.currentThread().interrupt();}
        }catch(Exception error){
            pauseOrInvalidate(SidecarManager.message(error));
            throw error;
        }finally{
            ACTIVE.compareAndSet(this,null);
        }
    }

    private void check() throws Stop {
        if(stop||Thread.currentThread().isInterrupted()||(progress!=null&&progress.stopped())
                ||batch.db.fileEpoch()!=initial.epoch)throw new Stop();
    }

    private MetadataWriteBatch.Run pauseOrInvalidate(String reason)throws Exception{
        synchronized(SidecarManager.LOCK){
            var current=batch.get(initial.id);
            if(current!=null&&current.active()&&current.restoring()){
                if(current.epoch!=batch.db.fileEpoch())end(batch,initial.id,"INVALIDATED","图库已更换，请重新选择图片");
                else if(current.processed==current.total&&reason==null)return complete();
                else batch.finish(initial.id,"PAUSED",reason);
            }
            return batch.get(initial.id);
        }
    }

    private MetadataWriteBatch.Run complete() throws Exception {
        synchronized(SidecarManager.LOCK){
            if(batch.db.fileEpoch()!=initial.epoch)throw new Stop();
            var current=batch.get(initial.id);
            if(current==null||!current.active())return current;
            try(Cursor c=sql.rawQuery("SELECT COUNT(*),SUM(status='SAVED'),SUM(status='FAILED')"
                    +" FROM metadata_save_items WHERE run_id=?",new String[]{Long.toString(initial.id)})){
                if(!c.moveToFirst()||c.getInt(0)!=initial.total||c.getInt(1)!=current.saved
                        ||c.getInt(2)!=current.failed||current.processed!=initial.total
                        ||current.saved+current.failed!=initial.total)
                    throw new IOException("还原记录与实际结果不一致，已停止");
            }
            end(batch,initial.id,current.failed==0?"COMPLETED":"PARTIAL",
                    current.failed==0?null:errors(sql,initial.id));
            return batch.get(initial.id);
        }
    }

    private static String errors(SQLiteDatabase sql,long id){
        List<String> lines=new ArrayList<>();
        try(Cursor c=sql.rawQuery("SELECT i.media_id,m.name,i.error FROM metadata_save_items i"
                +" LEFT JOIN media m ON m.id=i.media_id AND m.hidden=0 AND m.deleted=0"
                +com.animeshelf.app.hidden.HiddenSql.notPending("m")
                +" WHERE i.run_id=? AND i.status='FAILED' ORDER BY i.media_id LIMIT 5",
                new String[]{Long.toString(id)})){
            while(c.moveToNext()){
                String error=c.getString(2);
                lines.add((c.isNull(1)?"图片 "+c.getLong(0):c.getString(1))+" · "+error);
            }
        }
        return String.join("\n",lines);
    }

    private void restore(List<RestoreSelection.Row> rows) throws Exception {
        List<Prepared> candidates=new ArrayList<>(WIDTH);
        for(var row:rows){
            check();
            boolean deferred=false;
            synchronized(SidecarManager.LOCK){
                check();
                try{
                    if(!row.current())throw new IOException("图片或标注已变化、离线或有未完成的文件操作");
                    boolean candidate=rows.size()>=MIN_GROUP&&canGroup(row);
                    reader.refreshLocations();
                    var packet=reader.readExternal(row.media(),null,false,false,candidate);
                    check();
                    var source=candidate?eligibleSource(row,packet):null;
                    var item=new Prepared(row,packet,source);
                    if(source!=null){
                        candidates.add(item);
                        deferred=true;
                    }else commit(List.of(item));
                }catch(Stop e){throw e;}
                catch(Exception failure){failed(row,failure);}
            }
            if(!deferred)published(1);
        }
        if(candidates.isEmpty())return;
        if(candidates.size()>=MIN_GROUP){
            batch.beforeRestoreCommit.run();
            try{
                synchronized(SidecarManager.LOCK){
                    for(Prepared item:candidates)verifyFiles(item,false);
                    commit(candidates);
                }
            }catch(Stop e){throw e;}
            catch(Exception rejected){
                // No part of this transaction was acknowledged. Recheck every original
                // packet independently. Never silently adopt a replacement or a deletion.
                retryIndividually(candidates);
                return;
            }
            published(candidates.size());
        }else retryIndividually(candidates);
    }

    private void retryIndividually(List<Prepared> candidates)throws Exception{
        for(Prepared item:candidates){
            synchronized(SidecarManager.LOCK){
                check();
                try{
                    verifyFiles(item,true);
                    commit(List.of(item));
                }catch(Stop e){throw e;}
                catch(Exception failure){failed(item.row,failure);}
            }
            published(1);
        }
    }

    private static boolean canGroup(RestoreSelection.Row row){
        var m=row.media();
        return row.sole()&&!m.hidden&&m.path!=null&&!m.path.isEmpty()&&m.name!=null
                &&(m.documentParent==null||m.documentParent.isEmpty())&&m.uri!=null
                &&(m.uri.startsWith("file:")||m.uri.startsWith("content://media/"))
                &&("SAVED".equals(row.status())||"PENDING".equals(row.status())&&row.baseline()!=null);
    }

    private RestoreSidecars.Stamp eligibleSource(RestoreSelection.Row row, SidecarManager.External input)throws Exception{
        var match=input.match();
        if(!match.exclusive()||match.dual()||match.file()==null||input.hash()==null
                ||input.size()<=0||input.size()>MAX_PACKET||input.data().tags.size()>128
                ||"PENDING".equals(row.status())&&!Objects.equals(row.baseline(),input.hash()))return null;
        var media=row.media();
        File source=new File(media.path);
        if(!source.getName().equals(media.name)||!match.dir().file.equals(source.getParentFile()))return null;
        var stamp=RestoreSidecars.stamp(source,false);
        if(!source.canRead()||media.size>0&&stamp.size()!=media.size)
            throw new IOException("原图已变化，请重新扫描");
        return stamp;
    }

    private void verifyFiles(Prepared item,boolean retry)throws Exception{
        check();
        reader.refreshLocations();
        var input=item.packet;
        var m=item.row.media();
        var before=input.match();
        var directory=reader.access.directory(m);
        if(directory.file==null||!directory.file.equals(before.dir().file))
            throw new IOException("图片目录已变化");
        reader.requireRecovered(directory,m);
        var index=reader.restoreReader();
        // A separate retry can accept an unrelated directory change, but not a different
        // source, a new alias/owner or changed bytes even if size and mtime match.
        var now=index.find(directory,m,true,true);
        if(!now.exclusive()||now.dual()||!before.file().equals(now.file())
                ||!before.ref().file.equals(now.ref().file)
                ||!retry&&!before.directory().equals(now.directory())
                ||!Files.notExists(new File(directory.file,SidecarManager.legacyName(m)).toPath(),LinkOption.NOFOLLOW_LINKS))
            throw new IOException("外部 XMP 的名称、归属或版本已变化");
        byte[] bytes=reader.access.read(now.ref(),MAX_PACKET);
        if(!Objects.equals(input.hash(),StorageAccess.hash(bytes)))
            throw new IOException("外部 XMP 内容已变化，请重新核对");
        if(!item.original.equals(RestoreSidecars.stamp(new File(m.path),false)))
            throw new IOException("原图已变化，请重新扫描");
        index.verify(now,m,bytes.length);
    }

    private void commit(List<Prepared> items)throws Exception{
        int count=items.size();
        if(count!=1&&(count<MIN_GROUP||count>WIDTH))throw new IllegalArgumentException("无效的还原批宽");
        check();
        List<Long> ids=new ArrayList<>(count);
        boolean[] catalogChanged={false};
        var tagIds=count>1?new java.util.HashMap<String,Long>():null;
        boolean tagsChanged=false;
        for(Prepared item:items){
            ids.add(item.row.media().id);
            tagsChanged|=item.packet.data().updatesTags();
        }
        // The short transaction contains only SQL. Acknowledgement and the corresponding
        // metadata changes commit together, including when the process dies between pages.
        sql.beginTransactionNonExclusive();
        long started=System.nanoTime();
        try{
            RestoreSelection.verify(sql,initial.id,ids,items.get(0).original!=null);
            sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            for(Prepared item:items){
                check();
                var packet=item.packet;
                reader.applyImportedRow(sql,item.row.media().id,item.row.revision(),packet.data(),
                        packet.hash(),packet.modified(),packet.size(),tagIds,catalogChanged);
            }
            SidecarManager.endImport(sql,tagsChanged);
            acknowledge(ids,null);
            check();
            sql.setTransactionSuccessful();
        }finally{
            sql.endTransaction();
            long elapsed=System.nanoTime()-started;
            batch.restoreWriteNanos+=elapsed;
            batch.maxRestoreWriteNanos=Math.max(batch.maxRestoreWriteNanos,elapsed);
        }
        batch.restoreCommits++;
        if(count>1){
            batch.largestRestoreGroup=Math.max(batch.largestRestoreGroup,count);
            batch.groupedRestores+=count;
        }
        reader.sidecarJobWriteTransactions++;
        if(catalogChanged[0])SidecarManager.invalidateImportedTags();
    }

    private void failed(RestoreSelection.Row row,Exception failure)throws Exception{
        check();
        String text=SidecarManager.message(failure);
        if(row.media().hidden)text="此项无法安全还原，请检查私密目录和外部文件";
        if(text.length()>256)text=text.substring(0,256);
        sql.beginTransactionNonExclusive();
        try{
            if (failure instanceof XmpCodec.IncompleteTags) {
                // Do not change the state of an item that left this restore selection.
                try {
                    RestoreSelection.verify(sql,initial.id,List.of(row.media().id),false);
                    reader.state(row.media().id,"CONFLICT",text);
                } catch (SidecarManager.Conflict stale) {
                    text=stale.getMessage();
                }
            }
            acknowledge(List.of(row.media().id),text);
            check();
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    private void acknowledge(List<Long> ids,String error)throws Exception{
        int count=ids.size();
        android.content.ContentValues values=new android.content.ContentValues();
        values.put("status",error==null?"SAVED":"FAILED");
        values.put("error",error);
        String[] args=new String[count+1];
        args[0]=Long.toString(initial.id);
        for(int i=0;i<count;i++)args[i+1]=Long.toString(ids.get(i));
        if(sql.update("metadata_save_items",values,"run_id=? AND status='PENDING' AND media_id IN("
                +BulkMetadataEdit.marks(count)+")",args)!=count)throw new IOException("还原队列已变化");
        try(var update=sql.compileStatement("UPDATE metadata_save_runs SET processed=processed+?,"
                +"saved=saved+?,failed=failed+?,updated_at=? WHERE id=? AND epoch=? AND status='RUNNING'")){
            update.bindLong(1,count);
            update.bindLong(2,error==null?count:0);
            update.bindLong(3,error==null?0:count);
            update.bindLong(4,System.currentTimeMillis());
            update.bindLong(5,initial.id);
            update.bindLong(6,initial.epoch);
            if(update.executeUpdateDelete()!=1)throw new Stop();
        }
    }

    private void published(int count){
        for(int i=0;i<count;i++)batch.afterItem.run();
        long now=android.os.SystemClock.elapsedRealtime();
        if(progress!=null&&(lastReport==0||now-lastReport>=750)){
            lastReport=now;
            var run=batch.get(initial.id);
            if(run!=null)progress.update(run);
        }
    }
}
