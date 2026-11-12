package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;

/** Durable membership, bounded reads, one writer. Completed items never re-enter a resumed batch. */
final class MetadataWriteBatch {
    static final int PAGE=128;
    static final int CONFLICT_LIBRARY=2, CONFLICT_EXTERNAL=3;
    static final class Run {
        long id,epoch,updated;String status,error;int total,processed,saved,failed,policy;boolean force;
        boolean conflictsOnly(){return policy==CONFLICT_LIBRARY||policy==CONFLICT_EXTERNAL;}
        boolean external(){return policy==CONFLICT_EXTERNAL;}
        boolean active(){return "READY".equals(status)||"RUNNING".equals(status)||"PAUSED".equals(status);}
        String message(){String action=conflictsOnly()?"冲突处理":"保存";String state="COMPLETED".equals(status)?action+"完成":active()?action+"已暂停或中断，可继续":"任务已结束";
            return state+"："+processed+" / "+total+" 张；成功 "+saved+"，未完成 "+failed+(error==null?"":"\n"+error);}
    }
    interface Progress {boolean stopped();void update(Run run);}
    final Context context;final AppDatabase db;final SQLiteDatabase sql;
    long directoryListings;Runnable afterItem=()->{};SidecarManager writer;
    MetadataWriteBatch(Context c){context=c.getApplicationContext();db=AppDatabase.get(c);sql=db.getWritableDatabase();}
    Run latest(){try(Cursor q=sql.rawQuery("SELECT * FROM metadata_save_runs ORDER BY id DESC LIMIT 1",null)){return q.moveToFirst()?read(q):null;}}
    Run get(long id){try(Cursor q=sql.rawQuery("SELECT * FROM metadata_save_runs WHERE id=?",new String[]{""+id})){return q.moveToFirst()?read(q):null;}}
    private Run read(Cursor c){Run r=new Run();r.id=c.getLong(c.getColumnIndexOrThrow("id"));r.epoch=c.getLong(c.getColumnIndexOrThrow("epoch"));r.updated=c.getLong(c.getColumnIndexOrThrow("updated_at"));r.status=c.getString(c.getColumnIndexOrThrow("status"));r.error=c.getString(c.getColumnIndexOrThrow("error"));r.total=c.getInt(c.getColumnIndexOrThrow("total"));r.processed=c.getInt(c.getColumnIndexOrThrow("processed"));r.saved=c.getInt(c.getColumnIndexOrThrow("saved"));r.failed=c.getInt(c.getColumnIndexOrThrow("failed"));r.policy=c.getInt(c.getColumnIndexOrThrow("force_write"));r.force=r.policy==1||r.policy==CONFLICT_LIBRARY;return r;}
    Run create(List<Long> selection,boolean force){return create(selection,force?1:0);}
    Run createConflicts(boolean external){return create(null,external?CONFLICT_EXTERNAL:CONFLICT_LIBRARY);}
    private Run create(List<Long> selection,int policy){
        boolean conflictsOnly=policy==CONFLICT_LIBRARY||policy==CONFLICT_EXTERNAL;
        synchronized(SidecarManager.LOCK){sql.beginTransaction();try{
            Run previous=latest();if(previous!=null&&previous.active()){
                if(selection==null&&!conflictsOnly){sql.setTransactionSuccessful();return previous;}
                throw new IllegalStateException("已有未结束的保存批次，请在保存状态页继续或结束该批次");
            }
            // Retain only the latest batch. Per-image pending/errors live independently in sidecar_jobs.
            sql.delete("metadata_save_runs",null,null);
            android.content.ContentValues values=new android.content.ContentValues();values.put("status","READY");values.put("force_write",policy);values.put("epoch",FileJobs.epoch(context));values.put("updated_at",System.currentTimeMillis());
            long id=sql.insertOrThrow("metadata_save_runs",null,values);
            String base="INSERT OR IGNORE INTO metadata_save_items(run_id,media_id,volume,folder,saved_before) SELECT ?,m.id,COALESCE(m.volume,''),COALESCE(m.folder_key,''),COALESCE(j.saved_at,0) FROM media m ";
            if(selection==null)sql.execSQL(base+"JOIN sidecar_jobs j ON j.media_id=m.id WHERE m.deleted=0 AND j.status"+(conflictsOnly?"='CONFLICT'":"<>'SAVED'"),new Object[]{id});
            else for(int start=0;start<selection.size();start+=PAGE){List<Long> part=selection.subList(start,Math.min(start+PAGE,selection.size()));List<String> marks=new ArrayList<>();List<Object> args=new ArrayList<>();args.add(id);for(long media:part){marks.add("?");args.add(media);}sql.execSQL(base+"LEFT JOIN sidecar_jobs j ON j.media_id=m.id WHERE m.deleted=0 AND m.id IN("+String.join(",",marks)+")",args.toArray());}
            sql.execSQL("UPDATE metadata_save_runs SET total=(SELECT COUNT(*) FROM metadata_save_items WHERE run_id=?) WHERE id=?",new Object[]{id,id});
            Run run=get(id);
            if(conflictsOnly&&run.total==0)throw new IllegalStateException("没有需要批量处理的元数据冲突");
            sql.setTransactionSuccessful();return run;
        }finally{sql.endTransaction();}}
    }
    void finish(long id,String status,String error){sql.execSQL("UPDATE metadata_save_runs SET status=?,error=?,updated_at=? WHERE id=?",new Object[]{status,error,System.currentTimeMillis(),id});}
    Run run(long id,Progress progress)throws Exception{
        Run initial=get(id);if(initial==null||!initial.active())return initial;
        writer=writer==null?new SidecarManager(context,db,true):writer;
        finish(id,"RUNNING",null);long lastUpdate=0;
        try{
            while(true){
                if(Thread.currentThread().isInterrupted()||progress!=null&&progress.stopped()){finish(id,"PAUSED",null);return get(id);}
                List<Long> page=new ArrayList<>();try(Cursor q=sql.rawQuery("SELECT media_id FROM metadata_save_items WHERE run_id=? AND status='PENDING' ORDER BY volume,folder,media_id LIMIT "+PAGE,new String[]{""+id})){while(q.moveToNext())page.add(q.getLong(0));}
                if(page.isEmpty()){finish(id,"COMPLETED",null);return get(id);}
                for(long media:page){
                    if(Thread.currentThread().isInterrupted()||progress!=null&&progress.stopped()){finish(id,"PAUSED",null);return get(id);}
                    synchronized(SidecarManager.LOCK){
                        Run current=get(id);if(current==null)return null;if(!current.active())return current;
                        if(current.epoch!=FileJobs.epoch(context)){finish(id,"INVALIDATED","图库已还原，请重新开始保存");return get(id);}
                        // If process death followed the file/database commit but preceded
                        // queue bookkeeping, acknowledge the SAVED job without touching disk.
                        boolean already=false;
                        String jobStatus=null;
                        try(Cursor q=sql.rawQuery("SELECT j.status,j.saved_at,i.saved_before FROM sidecar_jobs j "
                                +"JOIN metadata_save_items i ON i.media_id=j.media_id WHERE i.run_id=? AND j.media_id=?",
                                new String[]{""+id,""+media})){
                            if(q.moveToFirst()){jobStatus=q.getString(0);already="SAVED".equals(jobStatus)&&q.getLong(1)>q.getLong(2);}
                        }
                        boolean success=already;
                        String error=null;
                        if(!already){
                            try{
                                if(current.conflictsOnly()&&!"CONFLICT".equals(jobStatus))
                                    throw new IllegalStateException("冲突状态已变化，已保留当前数据");
                                if(current.external()){
                                    writer.acceptCurrentExternal(media);
                                    success=true;
                                }else{
                                    if(current.policy==CONFLICT_LIBRARY)writer.checkBatchLibraryChoice(media);
                                    success=writer.exportById(media,current.force);
                                }
                            }catch(Exception failed){error=SidecarManager.message(failed);}
                        }
                        if(!success&&error==null){
                            error="图片已变化或已移入回收站";
                            try(Cursor q=sql.rawQuery("SELECT error FROM sidecar_jobs WHERE media_id=?",new String[]{""+media})){
                                if(q.moveToFirst())error=q.isNull(0)?"处理期间发生新改动或文件任务尚未完成，请重试":q.getString(0);
                            }
                        }
                        sql.beginTransaction();try{
                            if(!success&&current.conflictsOnly())
                                sql.execSQL("UPDATE sidecar_jobs SET error=? WHERE media_id=? AND status='CONFLICT'",new Object[]{error,media});
                            sql.execSQL("UPDATE metadata_save_items SET status=?,error=? WHERE run_id=? AND media_id=? AND status='PENDING'",new Object[]{success?"SAVED":"FAILED",error,id,media});
                            sql.execSQL("UPDATE metadata_save_runs SET processed=processed+1,saved=saved+?,failed=failed+?,updated_at=? WHERE id=?",new Object[]{success?1:0,success?0:1,System.currentTimeMillis(),id});sql.setTransactionSuccessful();
                        }finally{sql.endTransaction();}
                    }
                    afterItem.run();long now=android.os.SystemClock.elapsedRealtime();if(progress!=null&&now-lastUpdate>=350){lastUpdate=now;progress.update(get(id));}
                }
            }
        }catch(Exception e){finish(id,"PAUSED",SidecarManager.message(e));throw e;}
        finally{directoryListings=writer.directoryListings;}
    }
}
