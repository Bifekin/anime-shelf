package com.animeshelf.app;

import android.database.DatabaseUtils;
import java.io.IOException;
import java.util.*;
import org.json.JSONObject;

/** Reconcile the existing quick-stack outbox with file_tasks.db. Never issues a new authorization. */
final class BatchRecovery {
    private BatchRecovery(){}
    static final String REVOKED="ABANDONING";
    static final String BUSY="快速堆叠仍在处理，请等待安全停止";
    private static final String CHANGED="批次或文件任务已变化，请重新核对";

    record Ticket(BatchStore.Batch batch,long epoch,int groups,int trash,int moves,
                  int recycled,int moved,Map<String,String> tasks){
        boolean revoked(){return REVOKED.equals(batch.state());}
        int remaining(){return Math.max(0,trash-recycled)+Math.max(0,moves-moved);}
        String summary(){
            StringBuilder text=new StringBuilder(groups+" 组 · "+tasks.size()+" 个关联文件任务");
            if(trash>0)text.append("\n已回收 ").append(recycled).append(" / ").append(trash).append(" 张");
            if(moves>0)text.append("\n已移动 ").append(moved).append(" / ").append(moves).append(" 张");
            return text.toString();
        }
    }

    static BatchStore.Batch owner(BatchStore s,String task){
        try(var c=s.sql.rawQuery("SELECT b.id,b.state,b.revision FROM review_action a JOIN review_batch b ON b.id=a.batch "
                +"WHERE a.request=? AND b.epoch=? AND b.rule=?",
                new String[]{task,Long.toString(s.epoch),BatchStore.QUICK_RULE})){
            if(!c.moveToFirst())return null;
            return new BatchStore.Batch(c.getString(0),c.getString(1),c.getInt(2));
        }
    }

    // Called on explicit recovery/deletion only, never while binding rows or scrolling.
    static Ticket inspect(BatchStore s,String id)throws Exception{
        var batch=s.get(id);
        if(!List.of("RUNNING","PAUSED","PARTIAL",REVOKED).contains(batch.state()))throw new IOException(CHANGED);
        int groups,trash,moves,recycled=0,moved=0;
        String[] args={id};
        try(var c=s.sql.rawQuery("SELECT COUNT(*),SUM(trash),SUM(moves) FROM review_group "
                +"WHERE batch=? AND state IN ('READY','CLAIMED','FAILED','QUEUED','RUNNING')",args)){
            c.moveToFirst();
            groups=c.getInt(0);trash=c.getInt(1);moves=c.getInt(2);
        }
        if(groups==0&&!REVOKED.equals(batch.state()))throw new IOException(CHANGED);
        var tasks=new LinkedHashMap<String,String>();
        try(var c=s.sql.rawQuery("SELECT a.request,a.payload,a.state FROM review_action a JOIN review_group g"
                +" ON g.batch=a.batch AND g.leader=a.leader WHERE a.batch=? AND g.state NOT IN ('DONE','SKIP')",args)){
            while(c.moveToNext()){
                String request=c.getString(0);
                if(s.jobs.running(request))throw new IOException(BUSY);
                var job=s.jobs.summary(request);
                boolean completed="DONE".equals(c.getString(2));
                if(job==null){
                    if(completed){
                        // Already acknowledged history can be cleared independently.
                        var payload=new JSONObject(c.getString(1));
                        if(payload.has("proofs"))recycled+=payload.getJSONObject("proofs").length();
                        else moved+=payload.getJSONArray("moving").length();
                    }else if(!"OUTBOX".equals(c.getString(2))&&!REVOKED.equals(batch.state()))throw new IOException(CHANGED);
                    continue;
                }
                if(job.epoch!=s.epoch||!Set.of("TRASH","MOVE").contains(job.operation))throw new IOException(CHANGED);
                if("TRASH".equals(job.operation))recycled+=job.done;else moved+=job.done;
                if(!job.batchProtected){
                    if(!completed||!"COMPLETE".equals(job.status))throw new IOException(CHANGED);
                    continue;
                }
                String digest=MergeArchive.hash(c.getString(1));
                if(DatabaseUtils.longForQuery(s.jobs.getReadableDatabase(),
                        "SELECT COUNT(*) FROM task_bindings WHERE task=? AND payload=? AND protected=1",
                        new String[]{request,digest})!=1)throw new IOException("文件任务与已确认的计划不一致");
                tasks.put(request,digest);
            }
        }
        return new Ticket(batch,s.epoch,groups,trash,moves,recycled,moved,Map.copyOf(tasks));
    }

    // A process can stop between the physical commit and its item receipt. Only settle
    // this request's journal entries. Never start another move or recycle during discard.
    static void settle(BatchStore s,Ticket ticket,boolean discard)throws Exception{
        synchronized(SidecarManager.LOCK){
            if(!s.get(ticket.batch.id()).equals(ticket.batch)||s.epoch!=ticket.epoch)throw new IOException(CHANGED);
            var files=new FileOperations(s.context);
            try{
                if(!ImageScope.current(s.sql))repairAcknowledged(s,ticket.batch.id(),discard);
                for(String request:ticket.tasks.keySet()){
                    if(s.jobs.running(request))throw new IOException(BUSY);
                    var job=s.jobs.summary(request);
                    if(job==null||!job.batchProtected||job.epoch!=s.epoch)throw new IOException(CHANGED);
                    for(var item:s.jobs.items(request)){
                        reconcile(s,files,request,job.operation,item,discard);
                    }
                }
            }finally{files.flushMediaChanges();}
        }
    }

    // RC7 could acknowledge the entire file job, then fail at the final stack.
    // Its history can already be gone. The durable DONE action, sealed receipt
    // and committed source/destination pair must still identify the same donor.
    private static void repairAcknowledged(BatchStore s,String batch,boolean discard)throws Exception{
        String sql="SELECT a.request,r.keeper,r.donor,j.payload,m.path FROM review_action a"
                +" JOIN merge_receipt r ON r.unit=a.request JOIN media m ON m.id=r.donor"
                +" JOIN similar_image_members p ON p.media_id=r.donor AND p.run="+ImageSearchIndex.SIMILAR_RUN
                +" JOIN file_journal j ON j.id=(SELECT MAX(id) FROM file_journal WHERE media_id=m.id AND operation='TRASH')"
                +" WHERE a.batch=? AND a.state='DONE' AND m.deleted=1 AND j.status='COMPLETE'";
        record Recycled(String request,long donor){}
        var finished=new ArrayList<Recycled>();
        try(var c=s.sql.rawQuery(sql,new String[]{batch})){
            while(c.moveToNext()){
                String request=c.getString(0);
                long donor=c.getLong(2);
                var log=new JSONObject(c.getString(3));
                try{
                    var receipt=MergeArchive.verified(s.sql,request,c.getLong(1),donor);
                    if(receipt.getString("uri").equals(log.optString("oldUri"))&&log.optString("newPath").equals(c.getString(4)))
                        finished.add(new Recycled(request,donor));
                }catch(IOException invalid){
                    if(!discard)throw invalid;
                }
            }
        }
        // Finish reading first. Removing rows while the cursor refills could skip the next page.
        for(var item:finished)StackScopeState.recycled(s.sql,item.request,item.donor);
    }

    private static void reconcile(BatchStore s,FileOperations files,String request,String operation,
                                  FileJobs.Item item,boolean discard)throws Exception{
        String[] args={Long.toString(item.media),operation};
        String query="SELECT j.status,j.payload,m.deleted,m.path FROM file_journal j LEFT JOIN media m ON m.id=j.media_id "
                +"WHERE j.media_id=? AND j.operation=? AND j.status IN ('STAGING','COMMITTED','COMPLETE')"
                +" ORDER BY j.status='COMPLETE',j.id DESC LIMIT 1";
        boolean recycle="TRASH".equals(operation);
        boolean finished=false;
        for(int attempt=0;attempt<2;attempt++){
            try(var c=s.sql.rawQuery(query,args)){
                if(!c.moveToFirst())break;
                JSONObject log=new JSONObject(c.getString(1));
                if(!item.id.equals(log.optString("taskItem"))){
                    if(!"COMPLETE".equals(c.getString(0)))throw new IOException("存在其他中断的搬运，请先核对文件操作");
                    break;
                }
                if("COMPLETE".equals(c.getString(0))){
                    finished=true;
                    if(recycle&&c.getInt(2)==1&&Objects.equals(item.uri,log.optString("oldUri"))
                            &&Objects.equals(c.getString(3),log.optString("newPath"))){
                        // RC7 already moved this particular donor. Repair only its old result
                        // after matching the actual file receipt and the approved merge.
                        var proof=new JSONObject(item.sourceProof);
                        if(!request.equals(proof.optString("batchUnit")))throw new IOException(CHANGED);
                        long keeper=proof.getLong("dedupKeepId");
                        try{
                            var receipt=MergeArchive.verified(s.sql,request,keeper,item.media);
                            if(!receipt.getString("sha256").equals(proof.getString("dedupHash")))throw new IOException(CHANGED);
                            StackScopeState.recycled(s.sql,request,item.media);
                        }catch(IOException invalid){
                            // Discard may still revoke an unusable decision, but cannot retire an unverified result.
                            if(!discard)throw invalid;
                        }
                    }
                    break;
                }
            }
            if(attempt!=0||files.recoverFor(item.media,null,item.id)!=1)
                throw new IOException("搬运日志尚未核对完成，已保留任务和文件");
        }
        if(discard&&recycle)s.sql.execSQL("UPDATE merge_receipt SET outcome=? WHERE unit=? AND donor=?",
                new Object[]{finished||"DONE".equals(item.status)?"已转入回收站":"标注已融合，文件未回收",request,item.media});
    }

    static void abandon(BatchStore s,Ticket confirmed)throws Exception{
        String id=confirmed.batch.id();
        BatchRunner.enter(id);
        try{
            synchronized(SidecarManager.LOCK){
                if(!confirmed.equals(inspect(s,id)))throw new IOException(CHANGED);
                settle(s,confirmed,true);
                // Two databases, two commits. Once revoked, a crash can only lead to
                // another cleanup, never a re-delivery. Release claims after queue removal.
                if(!confirmed.revoked()){
                    var values=new android.content.ContentValues();
                    values.put("state",REVOKED);
                    values.put("revision",confirmed.batch.revision()+1);
                    if(s.sql.update("review_batch",values,"id=? AND epoch=? AND rule=? AND revision=? AND state=?",
                            new String[]{id,Long.toString(s.epoch),BatchStore.QUICK_RULE,
                                    Integer.toString(confirmed.batch.revision()),confirmed.batch.state()})!=1)
                        throw new IOException(CHANGED);
                }
                s.jobs.deleteRevoked(s.epoch,confirmed.tasks);
                // A merge can be durable before delivery creates the first task row.
                s.sql.execSQL("UPDATE merge_receipt SET outcome='标注已融合，文件未回收' WHERE outcome='已融合，等待回收'"
                        +" AND unit IN (SELECT request FROM review_action WHERE batch=? AND state='OUTBOX')",
                        new Object[]{id});
                if(s.sql.delete("review_batch","id=? AND epoch=? AND rule=? AND state=?",
                        new String[]{id,Long.toString(s.epoch),BatchStore.QUICK_RULE,REVOKED})!=1)
                    throw new IOException(CHANGED);
            }
        }finally{BatchRunner.leave(id);}
    }
}
