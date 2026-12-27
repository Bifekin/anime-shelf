package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import java.util.*;

/** Durable membership, bounded reads, one writer. Completed items never re-enter a resumed batch. */
final class MetadataWriteBatch {
    static final int PAGE=128;
    static final int BULK_THRESHOLD=16;
    static final int COMMIT_CHUNK=24;
    static final int CONFLICT_LIBRARY=2, CONFLICT_EXTERNAL=3, CONFLICT_MERGE=4, CONFLICT_EXTERNAL_SKIP_DELETED=5;
    private static final int RESTORE_DISK=6, SHUFFLE_SAVE=7;
    static final class Run {
        long id,epoch,updated;String status,error;int total,processed,saved,failed,policy;boolean force;
        boolean conflictsOnly(){return policy==CONFLICT_LIBRARY||policy==CONFLICT_EXTERNAL||policy==CONFLICT_MERGE||policy==CONFLICT_EXTERNAL_SKIP_DELETED;}
        boolean external(){return policy==CONFLICT_EXTERNAL||policy==CONFLICT_EXTERNAL_SKIP_DELETED;}
        boolean merge(){return policy==CONFLICT_MERGE;}
        boolean restoring(){return policy==RESTORE_DISK;}
        boolean shuffled(){return policy==SHUFFLE_SAVE;}
        boolean active(){return "READY".equals(status)||"RUNNING".equals(status)||"PAUSED".equals(status);}
    }
    static final class MergePreview {
        int total,mergeable,externalDeleted,tagsAdded,ratingUpgrades,favoritePreserved,unreadable;
    }
    interface Progress {boolean stopped();void update(Run run);}
    final Context context;final AppDatabase db;final SQLiteDatabase sql;
    long directoryListings;Runnable afterItem=()->{};SidecarManager writer;
    Runnable beforeRestoreCommit=()->{};
    int largestRestoreGroup,groupedRestores,restoreCommits;
    long restoreWriteNanos,maxRestoreWriteNanos;
    MetadataWriteBatch(Context c){context=c.getApplicationContext();db=AppDatabase.get(c);sql=db.getWritableDatabase();}
    Run latest(){try(Cursor q=sql.rawQuery("SELECT * FROM metadata_save_runs ORDER BY id DESC LIMIT 1",null)){return q.moveToFirst()?read(q):null;}}
    Run get(long id){try(Cursor q=sql.rawQuery("SELECT * FROM metadata_save_runs WHERE id=?",new String[]{""+id})){return q.moveToFirst()?read(q):null;}}
    private Run read(Cursor c){Run r=new Run();r.id=c.getLong(c.getColumnIndexOrThrow("id"));r.epoch=c.getLong(c.getColumnIndexOrThrow("epoch"));r.updated=c.getLong(c.getColumnIndexOrThrow("updated_at"));r.status=c.getString(c.getColumnIndexOrThrow("status"));r.error=c.getString(c.getColumnIndexOrThrow("error"));r.total=c.getInt(c.getColumnIndexOrThrow("total"));r.processed=c.getInt(c.getColumnIndexOrThrow("processed"));r.saved=c.getInt(c.getColumnIndexOrThrow("saved"));r.failed=c.getInt(c.getColumnIndexOrThrow("failed"));r.policy=c.getInt(c.getColumnIndexOrThrow("force_write"));r.force=r.policy==1||r.policy==CONFLICT_LIBRARY;return r;}
    Run create(List<Long> selection,boolean force){
        if(selection instanceof ShuffleGrant grant){
            synchronized(SidecarManager.LOCK){
                grant.verify(context);
                return create(selection,SHUFFLE_SAVE);
            }
        }
        return create(selection,force?1:0);
    }
    Run createRestore(List<Long> selection){
        if(selection==null||selection.isEmpty())throw new IllegalArgumentException("请选择要还原的图片");
        return create(new ArrayList<>(new LinkedHashSet<>(selection)),RESTORE_DISK);
    }
    Run createConflicts(boolean external){return createConflicts(null,external?CONFLICT_EXTERNAL:CONFLICT_LIBRARY);}
    Run createConflicts(List<Long> selection,int policy){return create(selection,policy);}
    private Run create(List<Long> selection,int policy){
        boolean conflictsOnly=policy==CONFLICT_LIBRARY||policy==CONFLICT_EXTERNAL||policy==CONFLICT_MERGE||policy==CONFLICT_EXTERNAL_SKIP_DELETED;
        synchronized(SidecarManager.LOCK){sql.beginTransaction();try{
            Run previous=latest();if(previous!=null&&previous.active()){
                if(previous.restoring())throw new IllegalStateException("请在元数据任务中继续还原或结束当前还原批次");
                if(selection==null&&!conflictsOnly){sql.setTransactionSuccessful();return previous;}
                throw new IllegalStateException("已有未结束的保存批次，请在保存状态页继续或结束该批次");
            }
            // Retain only the latest batch. Per-image pending/errors live independently in sidecar_jobs.
            sql.delete("metadata_save_runs",null,null);
            android.content.ContentValues values=new android.content.ContentValues();values.put("status","READY");values.put("force_write",policy);values.put("epoch",FileJobs.epoch(context));values.put("updated_at",System.currentTimeMillis());
            long id=sql.insertOrThrow("metadata_save_runs",null,values);
            String base="INSERT OR IGNORE INTO metadata_save_items(run_id,media_id,volume,folder,saved_before) SELECT ?,m.id,COALESCE(m.volume,''),COALESCE(m.folder_key,''),COALESCE(j.saved_at,0) FROM media m ";
            if(policy==RESTORE_DISK)RestoreSelection.capture(sql,id,selection);
            else if(selection==null)sql.execSQL(base+"JOIN sidecar_jobs j ON j.media_id=m.id WHERE m.deleted=0"
                    +com.animeshelf.app.hidden.HiddenSql.visibilityClause("m","all")
                    +com.animeshelf.app.hidden.HiddenSql.notPending("m")+" AND j.status"+(conflictsOnly?"='CONFLICT'":"<>'SAVED'"),new Object[]{id});
            else for(int start=0;start<selection.size();start+=PAGE){List<Long> part=selection.subList(start,Math.min(start+PAGE,selection.size()));List<String> marks=new ArrayList<>();List<Object> args=new ArrayList<>();args.add(id);for(long media:part){marks.add("?");args.add(media);}sql.execSQL(base+(conflictsOnly?"JOIN":"LEFT JOIN")+" sidecar_jobs j ON j.media_id=m.id WHERE m.deleted=0 "+(conflictsOnly?"AND j.status='CONFLICT' ":"")+"AND m.id IN("+String.join(",",marks)+")",args.toArray());}
            sql.execSQL("UPDATE metadata_save_runs SET total=(SELECT COUNT(*) FROM metadata_save_items WHERE run_id=?) WHERE id=?",new Object[]{id,id});
            Run run=get(id);
            if(conflictsOnly&&run.total==0)throw new IllegalStateException("没有需要批量处理的元数据冲突");
            if(run.restoring()&&run.total!=selection.size())throw new IllegalStateException("未能完整记录还原选区");
            if(run.shuffled()&&run.total!=selection.size())throw ShuffleSelection.Batch.changed();
            sql.setTransactionSuccessful();return run;
        }finally{sql.endTransaction();}}
    }
    static MergePreview previewMerge(Context context,List<Long> selection){
        MergePreview preview=new MergePreview();
        AppDatabase db=AppDatabase.get(context);
        SidecarManager manager=new SidecarManager(context,db,true);
        List<Long> ids=new ArrayList<>();
        if(selection!=null&&!selection.isEmpty()){
            ids.addAll(selection);
        }else{
            ids.addAll(MetadataSave.conflictIds(context));
        }
        preview.total=ids.size();
        int limit=Math.min(ids.size(),300);
        for(int i=0;i<limit;i++){
            long id=ids.get(i);
            Models.MediaItem m=db.getMedia(id);
            if(m==null||m.offline){preview.unreadable++;continue;}
            List<String> localTags=new ArrayList<>();
            for(Models.Tag t:db.getTagsForMedia(id))localTags.add(t.name);
            XmpCodec.Data libData=XmpMerger.fromLibrary(localTags,m.rating,m.favorite);
            try{
                StorageAccess.Ref dir=manager.access.directory(m);
                Map<String,StorageAccess.Ref> files=new SidecarManager.IndexedSidecars(manager.access.list(dir));
                StorageAccess.Ref canonical=SidecarManager.named(files,SidecarManager.canonicalName(m));
                StorageAccess.Ref full=SidecarManager.named(files,SidecarManager.legacyName(m));
                if(canonical==null&&full==null){
                    preview.externalDeleted++;
                    preview.mergeable++;
                    continue;
                }
                XmpCodec.Data extData;
                if(canonical!=null&&full!=null){
                    byte[] cRaw=manager.access.read(canonical,16*1024*1024);
                    byte[] fRaw=manager.access.read(full,16*1024*1024);
                    XmpCodec.Data cData=null,fData=null;
                    Exception err=null;
                    try{cData=XmpCodec.read(cRaw);}catch(Exception e){err=e;}
                    try{fData=XmpCodec.read(fRaw);}catch(Exception e){if(err==null)err=e;}
                    if(cData==null&&fData==null&&err!=null)throw err;
                    XmpMerger.MergedResult extUnion=XmpMerger.merge(cData,cRaw,fData,fRaw);
                    extData=XmpMerger.fromLibrary(extUnion.tags,extUnion.rating,extUnion.favorite);
                }else{
                    StorageAccess.Ref ref=canonical!=null?canonical:full;
                    byte[] raw=manager.access.read(ref,16*1024*1024);
                    extData=XmpCodec.read(raw);
                }
                XmpMerger.DiffSummary diff=XmpMerger.diff(libData,extData);
                preview.mergeable++;
                preview.tagsAdded+=diff.onlyInExternalTags.size()+diff.onlyInLibraryTags.size();
                if(diff.ratingDiff)preview.ratingUpgrades++;
                if(diff.favoriteDiff)preview.favoritePreserved++;
            }catch(Exception unreadable){
                preview.unreadable++;
            }
        }
        return preview;
    }
    void finish(long id,String status,String error){sql.execSQL("UPDATE metadata_save_runs SET status=?,error=?,updated_at=? WHERE id=?",new Object[]{status,error,System.currentTimeMillis(),id});}
    void cancel(long id){
        synchronized(SidecarManager.LOCK){
            Run current=get(id);
            if(current==null||!current.active())return;
            if(current.restoring())MetadataRestore.end(this,id,"CANCELLED",null);
            else finish(id,"CANCELLED",null);
        }
    }
    // Called inside the item's transaction. The batch records the chosen action,
    // independently of whether the image still has other metadata to save.
    private static void recordItem(SQLiteDatabase sql,long runId,long media,boolean success,boolean skipped,String error){
        try(SQLiteStatement item=sql.compileStatement("UPDATE metadata_save_items SET status=?,error=? "
                    +"WHERE run_id=? AND media_id=? AND status='PENDING'");
            SQLiteStatement run=sql.compileStatement("UPDATE metadata_save_runs SET processed=processed+1,"
                    +"saved=saved+?,failed=failed+?,updated_at=? WHERE id=? AND status='RUNNING'")){
            item.bindString(1,success?"SAVED":skipped?"SKIPPED":"FAILED");
            if(error==null)item.bindNull(2);else item.bindString(2,error);
            item.bindLong(3,runId);
            item.bindLong(4,media);
            if(item.executeUpdateDelete()!=1)throw new android.database.sqlite.SQLiteException("保存项已变化");
            run.bindLong(1,success?1:0);
            run.bindLong(2,success||skipped?0:1);
            run.bindLong(3,System.currentTimeMillis());
            run.bindLong(4,runId);
            if(run.executeUpdateDelete()!=1)throw new android.database.sqlite.SQLiteException("保存批次已变化");
        }
    }

    Run run(long id,Progress progress)throws Exception{
        Run initial=get(id);if(initial==null||!initial.active())return initial;
        if(initial.restoring()){
            if(writer==null)writer=new SidecarManager(context,db);
            try{return new MetadataRestore(this,initial,progress).run();}
            finally{
                directoryListings=writer.directoryListings;
                if(writer.restoreReader!=null)writer.restoreReader.clear();
            }
        }
        writer=writer==null?new SidecarManager(context,db,true):writer;
        writer.requiredSelection=initial.shuffled()?id:0;
        finish(id,"RUNNING",null);long[] lastUpdate={0};
        try{
            while(true){
                if(Thread.currentThread().isInterrupted()||progress!=null&&progress.stopped()){finish(id,"PAUSED",null);return get(id);}
                List<Long> page=new ArrayList<>();try(Cursor q=sql.rawQuery("SELECT media_id FROM metadata_save_items WHERE run_id=? AND status='PENDING' ORDER BY volume,folder,media_id LIMIT "+PAGE,new String[]{""+id})){while(q.moveToNext())page.add(q.getLong(0));}
                if(page.isEmpty()){finish(id,"COMPLETED",null);return get(id);}
                if(page.size()>=BULK_THRESHOLD&&!initial.conflictsOnly()){
                    Run early=runBulkPage(id,page,progress,lastUpdate);
                    if(early!=null)return early;
                    continue;
                }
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
                        boolean skippedDeleted=false,recorded=false;
                        String error=null;
                        if(!already){
                            try{
                                if(current.conflictsOnly()&&!"CONFLICT".equals(jobStatus))
                                    throw new IllegalStateException("冲突状态已变化，已保留当前数据");
                                if(current.policy==CONFLICT_MERGE){
                                    writer.mergeConflict(media);
                                    success=true;
                                }else if(current.external()){
                                    recorded=writer.adoptForBatch(media,current.policy==CONFLICT_EXTERNAL_SKIP_DELETED,
                                            transaction->recordItem(transaction,id,media,true,false,null));
                                    success=recorded;
                                    if(!recorded){
                                        skippedDeleted=true;
                                        error="外部 XMP 已删，已按保护规则跳过（图库标注已保留）";
                                    }
                                }else{
                                    if(current.policy==CONFLICT_LIBRARY)writer.checkBatchLibraryChoice(media);
                                    success=writer.exportById(media,current.force);
                                }
                            }catch(SidecarManager.OutsideSelection skipped){
                                skippedDeleted=true;
                                error=skipped.getMessage();
                            }catch(Exception failed){
                                // A failed database commit must remain retryable. Do not turn
                                // a rolled-back adoption into a terminal item failure.
                                if(current.external() && failed instanceof android.database.sqlite.SQLiteException)throw failed;
                                error=SidecarManager.message(failed);
                            }
                        }
                        if(!success&&!skippedDeleted&&error==null){
                            error="图片已变化或已移入回收站";
                            try(Cursor q=sql.rawQuery("SELECT error FROM sidecar_jobs WHERE media_id=?",new String[]{""+media})){
                                if(q.moveToFirst())error=q.isNull(0)?"处理期间发生新改动或文件任务尚未完成，请重试":q.getString(0);
                            }
                        }
                        if(!recorded){
                            sql.beginTransaction();try{
                                if(!success&&!skippedDeleted&&current.conflictsOnly())
                                    sql.execSQL("UPDATE sidecar_jobs SET error=? WHERE media_id=? AND status='CONFLICT'",new Object[]{error,media});
                                recordItem(sql,id,media,success,skippedDeleted,error);
                                sql.setTransactionSuccessful();
                            }finally{sql.endTransaction();}
                        }
                    }
                    afterItem.run();long now=android.os.SystemClock.elapsedRealtime();if(progress!=null&&now-lastUpdate[0]>=350){lastUpdate[0]=now;progress.update(get(id));}
                }
            }
        }catch(Exception e){finish(id,"PAUSED",SidecarManager.message(e));throw e;}
        finally{
            directoryListings=writer.directoryListings;
            if(writer.restoreReader!=null)writer.restoreReader.clear();
        }
    }

    /**
     * Bulk write fast path (>= 16 pending items): prefetches media, sidecar_jobs, file_journal,
     * tags, receipts and shared sidecar keys in batched IN queries, then commits in 24-item chunks.
     * Returns non-null Run only if the run terminated/paused early; returns null to continue paging.
     */
    private Run runBulkPage(long runId,List<Long> page,Progress progress,long[] lastUpdate){
        List<SidecarManager.BulkPrepared> prepared;
        Run current;
        synchronized(SidecarManager.LOCK){
            current=get(runId);if(current==null)return null;if(!current.active())return current;
            if(current.epoch!=FileJobs.epoch(context)){finish(runId,"INVALIDATED","图库已还原，请重新开始保存");return get(runId);}
            prepared=prefetchPage(runId,page);
        }
        for(int start=0;start<prepared.size();start+=COMMIT_CHUNK){
            if(Thread.currentThread().isInterrupted()||progress!=null&&progress.stopped()){finish(runId,"PAUSED",null);return get(runId);}
            int end=Math.min(prepared.size(),start+COMMIT_CHUNK);
            List<SidecarManager.BulkPrepared> exclusiveItems=new ArrayList<>(end-start);
            List<SidecarManager.BulkPrepared> sharedItems=new ArrayList<>();
            Set<String> seenKeys=new HashSet<>();
            Set<String> dupKeys=new HashSet<>();
            for(int i=start;i<end;i++){
                SidecarManager.BulkPrepared item=prepared.get(i);
                if(item.media!=null){
                    String key=LibrarySchema.key(item.media.volume,item.media.relativePath,item.media.name);
                    if(!seenKeys.add(key))dupKeys.add(key);
                }
            }
            for(int i=start;i<end;i++){
                SidecarManager.BulkPrepared item=prepared.get(i);
                String key=item.media==null?null:LibrarySchema.key(item.media.volume,item.media.relativePath,item.media.name);
                if(item.hasSharedSiblings||(key!=null&&dupKeys.contains(key))){
                    sharedItems.add(item);
                }else{
                    exclusiveItems.add(item);
                }
            }

            if(!exclusiveItems.isEmpty()){
                List<SidecarManager.StagedWrite> stagedList=new ArrayList<>(exclusiveItems.size());
                List<SidecarManager.StagedWrite> receiptStaged=new ArrayList<>();
                synchronized(SidecarManager.LOCK){
                    current=get(runId);if(current==null)return null;if(!current.active())return current;
                    if(current.epoch!=FileJobs.epoch(context)){finish(runId,"INVALIDATED","图库已还原，请重新开始保存");return get(runId);}
                    for(SidecarManager.BulkPrepared item:exclusiveItems){
                        if("SAVED".equals(item.job.status)&&item.savedAt>item.savedBefore){
                            SidecarManager.BulkOutcome ack=new SidecarManager.BulkOutcome(item.mediaId,true,true,item.job.revision,
                                    item.job.baseline,item.job.fileModified,item.job.fileSize,null,null,false,false,item.media,item.tagNames);
                            stagedList.add(new SidecarManager.StagedWrite(item,null,null,null,null,null,null,null,false,ack));
                        }else{
                            SidecarManager.StagedWrite staged=writer.stageBulkExport(item,current.force);
                            stagedList.add(staged);
                            if(staged.immediateOutcome==null&&staged.needsReceipt)receiptStaged.add(staged);
                        }
                    }
                    if(!receiptStaged.isEmpty()){
                        insertReceiptsBatch(receiptStaged);
                    }
                }
                List<SidecarManager.BulkOutcome> outcomes=new ArrayList<>(stagedList.size());
                List<Long> unusedReceiptIds=new ArrayList<>();
                for(int i=0;i<stagedList.size();i++){
                    if(Thread.currentThread().isInterrupted()||progress!=null&&progress.stopped()){
                        for(int j=i;j<stagedList.size();j++){
                            SidecarManager.StagedWrite rem=stagedList.get(j);
                            if(rem.immediateOutcome==null&&rem.needsReceipt)unusedReceiptIds.add(rem.item.mediaId);
                        }
                        synchronized(SidecarManager.LOCK){commitBulkOutcomes(runId,outcomes,unusedReceiptIds);}
                        finish(runId,"PAUSED",null);
                        return get(runId);
                    }
                    SidecarManager.StagedWrite staged=stagedList.get(i);
                    boolean invalidated=false;
                    synchronized(SidecarManager.LOCK){
                        if(current.epoch!=FileJobs.epoch(context)){
                            for(int j=i;j<stagedList.size();j++){
                                SidecarManager.StagedWrite rem=stagedList.get(j);
                                if(rem.immediateOutcome==null&&rem.needsReceipt)unusedReceiptIds.add(rem.item.mediaId);
                            }
                            commitBulkOutcomes(runId,outcomes,unusedReceiptIds);
                            finish(runId,"INVALIDATED","图库已还原，请重新开始保存");
                            invalidated=true;
                        }else{
                            SidecarManager.BulkOutcome outcome=writer.writeStagedBulk(staged);
                            outcomes.add(outcome);
                        }
                    }
                    if(invalidated)return get(runId);
                    afterItem.run();
                    long now=android.os.SystemClock.elapsedRealtime();
                    if(progress!=null&&now-lastUpdate[0]>=350){
                        lastUpdate[0]=now;
                        if(!outcomes.isEmpty()){
                            synchronized(SidecarManager.LOCK){commitBulkOutcomes(runId,outcomes,Collections.emptyList());}
                            outcomes.clear();
                        }
                        progress.update(get(runId));
                    }
                }
                if(!outcomes.isEmpty()){
                    synchronized(SidecarManager.LOCK){commitBulkOutcomes(runId,outcomes,Collections.emptyList());}
                }
            }

            // Shared same-stem items must execute serially so sibling #2 always sees sibling #1's
            // updated sidecar_jobs status, disk mtime/size, and XMP bytes (prevents stale staged clobber).
            for(SidecarManager.BulkPrepared item:sharedItems){
                if(Thread.currentThread().isInterrupted()||progress!=null&&progress.stopped()){finish(runId,"PAUSED",null);return get(runId);}
                synchronized(SidecarManager.LOCK){
                    current=get(runId);if(current==null)return null;if(!current.active())return current;
                    if(current.epoch!=FileJobs.epoch(context)){finish(runId,"INVALIDATED","图库已还原，请重新开始保存");return get(runId);}
                    boolean already=false;
                    try(Cursor q=sql.rawQuery("SELECT j.status,j.saved_at,i.saved_before FROM sidecar_jobs j "
                            +"JOIN metadata_save_items i ON i.media_id=j.media_id WHERE i.run_id=? AND j.media_id=?",
                            new String[]{""+runId,""+item.mediaId})){
                        if(q.moveToFirst())already="SAVED".equals(q.getString(0))&&q.getLong(1)>q.getLong(2);
                    }
                    boolean success=already,skipped=false;
                    String error=null;
                    if(!already){
                        try{
                            success=writer.exportById(item.mediaId,current.force);
                        }catch(SidecarManager.OutsideSelection outside){
                            skipped=true;
                            error=outside.getMessage();
                        }catch(Exception failed){
                            error=SidecarManager.message(failed);
                        }
                    }
                    if(!success&&error==null){
                        error="图片已变化或已移入回收站";
                        try(Cursor q=sql.rawQuery("SELECT error FROM sidecar_jobs WHERE media_id=?",new String[]{""+item.mediaId})){
                            if(q.moveToFirst())error=q.isNull(0)?"处理期间发生新改动或文件任务尚未完成，请重试":q.getString(0);
                        }
                    }
                    sql.beginTransaction();try{
                        recordItem(sql,runId,item.mediaId,success,skipped,error);
                        sql.setTransactionSuccessful();
                    }finally{sql.endTransaction();}
                }
                afterItem.run();
                long now=android.os.SystemClock.elapsedRealtime();
                if(progress!=null&&now-lastUpdate[0]>=350){lastUpdate[0]=now;progress.update(get(runId));}
            }
        }
        return null;
    }

    private List<SidecarManager.BulkPrepared> prefetchPage(long runId,List<Long> page){
        int n=page.size();
        String marks=BulkMetadataEdit.marks(n);
        String[] idArgs=new String[n];
        for(int i=0;i<n;i++)idArgs[i]=Long.toString(page.get(i));

        // 1. Prefetch live (non-deleted) media rows
        Map<Long,Models.MediaItem> mediaMap=new HashMap<>(n*2);
        Set<String> sidecarKeys=new LinkedHashSet<>();
        for(Models.MediaItem m:db.rawMedia("SELECT * FROM media WHERE deleted=0 AND id IN("+marks+")",idArgs)){
            mediaMap.put(m.id,m);
            if(!m.hidden)sidecarKeys.add(LibrarySchema.key(m.volume,m.relativePath,m.name));
        }

        // 2. Prefetch sidecar_jobs + saved_before
        Map<Long,SidecarManager.Job> jobMap=new HashMap<>(n*2);
        Map<Long,Long> savedAtMap=new HashMap<>(n*2);
        Map<Long,Long> savedBeforeMap=new HashMap<>(n*2);
        String[] jobArgs=new String[n+1];
        jobArgs[0]=Long.toString(runId);
        System.arraycopy(idArgs,0,jobArgs,1,n);
        try(Cursor c=sql.rawQuery("SELECT i.media_id,i.saved_before,j.revision,j.status,j.baseline_hash,j.file_modified,j.file_size,j.saved_at "
                +"FROM metadata_save_items i LEFT JOIN sidecar_jobs j ON j.media_id=i.media_id "
                +"WHERE i.run_id=? AND i.media_id IN("+marks+")",jobArgs)){
            while(c.moveToNext()){
                long mid=c.getLong(0);
                savedBeforeMap.put(mid,c.getLong(1));
                SidecarManager.Job j=new SidecarManager.Job();
                if(!c.isNull(3)){
                    j.revision=c.getInt(2);
                    j.status=c.getString(3);
                    j.baseline=c.getString(4);
                    j.fileModified=c.getLong(5);
                    j.fileSize=c.getLong(6);
                    savedAtMap.put(mid,c.getLong(7));
                }
                jobMap.put(mid,j);
            }
        }

        // 3. Prefetch pending file_journal tasks
        Set<Long> pendingFiles=new HashSet<>();
        try(Cursor c=sql.rawQuery("SELECT media_id FROM file_journal WHERE media_id IN("+marks+") AND status IN('STAGING','COMMITTED','PURGING')",idArgs)){
            while(c.moveToNext())pendingFiles.add(c.getLong(0));
        }

        try(Cursor c=sql.rawQuery("SELECT media_id FROM hidden_records WHERE media_id IN("+marks+") AND state<>1",idArgs)){
            while(c.moveToNext())pendingFiles.add(c.getLong(0));
        }

        // 4. Prefetch tag names per media
        Map<Long,List<String>> tagMap=new HashMap<>(n*2);
        try(Cursor c=sql.rawQuery("SELECT mt.media_id,t.name FROM media_tags mt JOIN tags t ON t.id=mt.tag_id WHERE mt.media_id IN("+marks+") ORDER BY mt.media_id,t.id",idArgs)){
            while(c.moveToNext()){
                long mid=c.getLong(0);
                List<String> list=tagMap.get(mid);
                if(list==null){list=new ArrayList<>(4);tagMap.put(mid,list);}
                list.add(c.getString(1));
            }
        }

        // 5. Prefetch active sidecar_receipts
        Set<Long> receipts=new HashSet<>();
        try(Cursor c=sql.rawQuery("SELECT media_id FROM sidecar_receipts WHERE media_id IN("+marks+")",idArgs)){
            while(c.moveToNext())receipts.add(c.getLong(0));
        }

        // 6. Identify shared sidecar_keys (same stem files in same directory)
        Set<String> sharedKeys=new HashSet<>();
        if(!sidecarKeys.isEmpty()){
            String[] keyArgs=sidecarKeys.toArray(new String[0]);
            try(Cursor c=sql.rawQuery("SELECT sidecar_key FROM media WHERE sidecar_key IN("+BulkMetadataEdit.marks(keyArgs.length)+") AND hidden=0 AND offline=0 AND deleted=0 GROUP BY sidecar_key HAVING COUNT(*)>1",keyArgs)){
                while(c.moveToNext())sharedKeys.add(c.getString(0));
            }
        }

        List<SidecarManager.BulkPrepared> result=new ArrayList<>(n);
        for(long mid:page){
            Models.MediaItem m=mediaMap.get(mid);
            SidecarManager.Job j=jobMap.get(mid);
            if(j==null)j=new SidecarManager.Job();
            List<String> tags=tagMap.get(mid);
            if(tags==null)tags=Collections.emptyList();
            boolean shared=m!=null&&!m.hidden&&sharedKeys.contains(LibrarySchema.key(m.volume,m.relativePath,m.name));
            Long savedAt=savedAtMap.get(mid),savedBefore=savedBeforeMap.get(mid);
            result.add(new SidecarManager.BulkPrepared(
                    mid,m,m==null,j,savedAt==null?0L:savedAt,savedBefore==null?0L:savedBefore,
                    pendingFiles.contains(mid),receipts.contains(mid),shared,tags));
        }
        return result;
    }

    private void insertReceiptsBatch(List<SidecarManager.StagedWrite> stagedList){
        sql.beginTransaction();
        try(SQLiteStatement stmt=sql.compileStatement("INSERT OR REPLACE INTO sidecar_receipts(media_id,revision,expected_hash,target) VALUES(?,?,?,?)")){
            for(SidecarManager.StagedWrite s:stagedList){
                stmt.clearBindings();
                stmt.bindLong(1,s.item.mediaId);
                stmt.bindLong(2,s.item.job.revision);
                stmt.bindString(3,s.hash);
                stmt.bindString(4,s.receiptTarget);
                stmt.executeInsert();
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    private void commitBulkOutcomes(long runId,List<SidecarManager.BulkOutcome> outcomes,List<Long> unusedReceiptIds){
        if(outcomes.isEmpty()&&unusedReceiptIds.isEmpty())return;
        sql.beginTransaction();
        try(SQLiteStatement ensureJob=sql.compileStatement("INSERT OR IGNORE INTO sidecar_jobs(media_id) VALUES(?)");
            SQLiteStatement saveJob=sql.compileStatement("UPDATE sidecar_jobs SET status=CASE WHEN revision=? THEN 'SAVED' ELSE 'PENDING' END,baseline_hash=?,error=NULL,saved_at=MAX(saved_at+1,?),file_modified=?,file_size=? WHERE media_id=?");
            SQLiteStatement failJob=sql.compileStatement("UPDATE sidecar_jobs SET status=?,error=? WHERE media_id=?");
            SQLiteStatement deleteReceipt=sql.compileStatement("DELETE FROM sidecar_receipts WHERE media_id=?");
            SQLiteStatement updateItem=sql.compileStatement("UPDATE metadata_save_items SET status=?,error=? WHERE run_id=? AND media_id=? AND status='PENDING'")){
            long now=System.currentTimeMillis();
            int savedDelta=0,failedDelta=0;
            for(SidecarManager.BulkOutcome o:outcomes){
                if(o.success){
                    if(!o.alreadyCommitted){
                        ensureJob.clearBindings();ensureJob.bindLong(1,o.mediaId);ensureJob.executeInsert();
                        saveJob.clearBindings();
                        saveJob.bindLong(1,o.revision);
                        saveJob.bindString(2,o.hash);
                        saveJob.bindLong(3,now);
                        saveJob.bindLong(4,o.fileModified);
                        saveJob.bindLong(5,o.fileSize);
                        saveJob.bindLong(6,o.mediaId);
                        saveJob.executeUpdateDelete();
                    }
                    if(o.hadReceipt){
                        deleteReceipt.clearBindings();deleteReceipt.bindLong(1,o.mediaId);deleteReceipt.executeUpdateDelete();
                    }
                    savedDelta++;
                }else{
                    if(o.failStatus!=null){
                        ensureJob.clearBindings();ensureJob.bindLong(1,o.mediaId);ensureJob.executeInsert();
                        failJob.clearBindings();
                        failJob.bindString(1,o.failStatus);
                        if(o.error==null)failJob.bindNull(2);else failJob.bindString(2,o.error);
                        failJob.bindLong(3,o.mediaId);
                        failJob.executeUpdateDelete();
                    }
                    if(o.hadReceipt){
                        deleteReceipt.clearBindings();deleteReceipt.bindLong(1,o.mediaId);deleteReceipt.executeUpdateDelete();
                    }
                    failedDelta++;
                }
                updateItem.clearBindings();
                updateItem.bindString(1,o.success?"SAVED":"FAILED");
                if(o.error==null)updateItem.bindNull(2);else updateItem.bindString(2,o.error);
                updateItem.bindLong(3,runId);
                updateItem.bindLong(4,o.mediaId);
                updateItem.executeUpdateDelete();
            }
            for(Long rid:unusedReceiptIds){
                deleteReceipt.clearBindings();deleteReceipt.bindLong(1,rid);deleteReceipt.executeUpdateDelete();
            }
            if(savedDelta>0||failedDelta>0){
                sql.execSQL("UPDATE metadata_save_runs SET processed=processed+?,saved=saved+?,failed=failed+?,updated_at=? WHERE id=?",
                        new Object[]{savedDelta+failedDelta,savedDelta,failedDelta,now,runId});
            }
            sql.setTransactionSuccessful();
            writer.sidecarJobWriteTransactions++;
        }finally{sql.endTransaction();}
    }
}
