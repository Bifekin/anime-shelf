package com.animeshelf.app;

import android.database.Cursor;
import android.database.DatabaseUtils;
import org.json.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import static com.animeshelf.app.BatchStore.*;

/** One bounded lane for disk work, independent from the gallery/UI loaders. */
final class BatchRunner {
    static final ExecutorService lane=new ThreadPoolExecutor(1,1,30,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16),r->new Thread(r,"Similar batch"));
    private static final Set<String> active=ConcurrentHashMap.newKeySet();
    static final class UnfinishedFiles extends IOException {
        final int done,failed;
        UnfinishedFiles(String message,int done,int failed){
            super(message);this.done=done;this.failed=failed;
        }
    }
    final BatchStore s;
    final String batch;
    final Consumer<String> progress;

    static void enter(String batch)throws IOException{
        if(!active.add(batch))throw new IOException(BatchRecovery.BUSY);
    }
    static void leave(String batch){active.remove(batch);}
    static boolean busy(String batch){return active.contains(batch);}

    BatchRunner(BatchStore store,String id,Consumer<String> progress){
        s=store;batch=id;this.progress=progress;
    }
    private long next(long last,String states){
        try(Cursor c=s.sql.rawQuery("SELECT leader FROM review_group WHERE batch=? AND leader>? AND state IN ("+states+") ORDER BY leader LIMIT 1",
                new String[]{batch,""+last})){
            return c.moveToFirst()?c.getLong(0):0;
        }
    }
    private void transition(String state){
        s.sql.execSQL("UPDATE review_batch SET state=? WHERE id=? AND epoch=?",new Object[]{state,batch,s.epoch});
    }
    // Recovery is limited to already confirmed jobs. Drafts cannot grant file operations.
    void execute(Batch decision)throws Exception{
        execute(decision,()->false);
    }
    String execute(Batch decision,java.util.function.BooleanSupplier leaving)throws Exception{
        enter(batch);
        try{
            Exception firstFailure=null;
            boolean paused=false;
            var ticket=BatchRecovery.inspect(s,batch);
            check(ticket.batch().equals(decision)&&!ticket.revoked());
            if(!leaving.getAsBoolean()){
                progress.accept(ticket.remaining()>0?"正在重新核对 "+ticket.remaining()+" 张图片":"正在核对堆叠");
                BatchRecovery.settle(s,ticket,false);
            }
            transition("RUNNING");
            long last=0;
            while(!leaving.getAsBoolean()&&(last=next(last,"'READY','CLAIMED','FAILED','QUEUED','RUNNING'"))>0){
                Group g=s.group(batch,last);
                try{
                    if(!executeGroup(g,leaving)){paused=true;break;}
                }catch(Exception failure){
                    if(firstFailure==null)firstFailure=failure;
                }
            }
            boolean unfinished=next(0,"'READY','CLAIMED','FAILED','QUEUED','RUNNING'")!=0;
            paused|=leaving.getAsBoolean();
            transition(!unfinished?"DONE":paused?"PAUSED":"PARTIAL");
            if(!unfinished)return ticket.trash()>0?"已回收 "+ticket.trash()+" 张，文件任务已完成":"文件任务已完成";
            if(paused)return "已停止，未完成的任务可继续";
            if(firstFailure==null)return "尚有未完成的文件，请在文件任务中核对";
            if(ticket.groups()>1&&firstFailure instanceof UnfinishedFiles){
                var pending=BatchRecovery.inspect(s,batch);
                int left=pending.trash()-pending.recycled();
                if(left>0)return "已回收 "+(ticket.trash()-left)+" 张，剩余 "+left+" 张未完成，请在文件任务中核对";
            }
            return SidecarManager.message(firstFailure);
        }finally{
            leave(batch);
        }
    }
    // Foreground batches finish the current file unit. Never start another after leaving.
    boolean executeGroup(Group g,java.util.function.BooleanSupplier leaving)throws Exception{
        try{
            BatchPlan p=new BatchPlan(g.plan());
            if(g.state().equals("READY"))p.preflight(s,g);
            if(leaving.getAsBoolean())return false;
            s.claim(g,p);
            int recycled=0,failed=0,errors=0;
            Exception first=null;
            for(int i=0;i<p.units.size();i++){
                if(i>0&&leaving.getAsBoolean()){
                    if(errors==0)return false;
                    break;
                }
                try{
                    String id=request(g,i);
                    if(payload(id)==null)BatchMerge.prepare(s,g,p,i,id);
                    if(!dispatch(g,id,p,leaving))return false;
                    recycled+=p.units.get(i).getJSONArray("ids").length()-1;
                }catch(Exception e){
                    if(first==null)first=e;
                    errors++;
                    if(e instanceof UnfinishedFiles partial){
                        recycled+=partial.done;
                        failed+=partial.failed;
                    }
                }
            }
            if(first instanceof UnfinishedFiles){
                throw new UnfinishedFiles(counts("回收",recycled,p.trash,failed,false),recycled,failed);
            }
            if(first!=null)throw new IOException(SidecarManager.message(first)+(errors>1?"，另有 "+(errors-1)+" 套未完成":""),first);
            if(!p.units.isEmpty()&&p.stacks>0&&leaving.getAsBoolean())return false;
            if(p.stacks>0)return stack(g,p,leaving);
            s.complete(g,p.trash>0?"已融合并回收 "+p.trash+" 张":"已保留文件");
            return true;
        }catch(Exception failure){
            s.state(g,"FAILED",SidecarManager.message(failure));
            if(DatabaseUtils.longForQuery(s.sql,"SELECT count(*) FROM review_action WHERE batch=? AND leader=?",
                    new String[]{batch,""+g.leader()})==0)s.release(g);
            throw failure;
        }
    }

    static String request(Group g,int index){
        return UUID.nameUUIDFromBytes((g.batch()+":"+g.leader()+":"+g.revision()+":"+index).getBytes(StandardCharsets.UTF_8)).toString();
    }
    String payload(String request){
        try(Cursor c=s.sql.rawQuery("SELECT payload FROM review_action WHERE request=?",new String[]{request})){
            return c.moveToFirst()?c.getString(0):null;
        }
    }
    void dispatch(Group g,String request)throws Exception{
        dispatch(g,request,new BatchPlan(g.plan()),()->false);
    }
    private boolean dispatch(Group g,String request,BatchPlan plan,java.util.function.BooleanSupplier leaving)throws Exception{
        check(batch.equals(g.batch())&&"RUNNING".equals(s.get(batch).state()));
        String payload=Objects.requireNonNull(payload(request));
        if(DatabaseUtils.longForQuery(s.sql,"SELECT COUNT(*) FROM review_action WHERE request=? AND state='DONE'",new String[]{request})>0){
            s.jobs.acknowledged(request);return true;
        }
        JSONObject p=new JSONObject(payload);
        if(p.has("proofs")){
            JSONObject proofs=p.getJSONObject("proofs");
            for(Iterator<String> it=proofs.keys();it.hasNext();){
                String donor=it.next();
                JSONObject proof=new JSONObject(proofs.getString(donor));
                check(BatchPlan.EXACT.equals(proof.getString("dedupMode"))
                        &&proof.getString("dedupHash").equals(proof.getString("keeperHash")));
                MergeArchive.verified(s.sql,request,proof.getLong("dedupKeepId"),Long.parseLong(donor));
            }
        }else{
            check(p.getJSONObject("post").optBoolean("directoryOnly")&&request.equals(request(g,-1)));
            BatchMerge.requireClaim(s,g,plan);
            s.checkScope(g,plan.survivors);
        }
        synchronized(SidecarManager.LOCK){
            check(s.get(batch).state().equals("RUNNING"));
            if(s.jobs.summary(request)==null){
                if(p.has("proofs")){
                    var unit=plan.units.get(p.getInt("index"));
                    check(!s.jobs.busy(ids(unit.getJSONArray("ids")),s.epoch));
                }else{
                    var files=new FileOperations(s.context);
                    var rows=new StackRepository(s.db).selected(plan.survivors,null);
                    check(rows.size()==plan.survivors.size()&&!s.jobs.busy(plan.survivors,s.epoch));
                    plan.checkMembership(s,rows);
                    for(var m:rows)BatchMerge.match(files,m,plan.members.get(m.id));
                    requireClosure(s.sql,rows,0);
                }
            }
            s.jobs.deliver(request,payload);
        }
        s.state(g,"QUEUED","已投递，等待文件操作");
        s.sql.execSQL("UPDATE review_action SET state='QUEUED' WHERE request=?",new Object[]{request});
        if(s.jobs.running(request))throw new IOException("文件任务暂停或正在运行");
        s.state(g,"RUNNING","正在核对文件任务");
        s.jobs.prepareStart(request);
        s.jobs.runQueued(request,progress,false,null,leaving);
        var result=s.jobs.summary(request);
        if(result!=null&&result.postPending&&"COMPLETE".equals(result.status)){
            s.jobs.finishConverge(request);result=s.jobs.summary(request);
        }
        int expected=p.has("proofs")?p.getJSONObject("proofs").length():p.getJSONArray("moving").length();
        boolean ok=result!=null&&"COMPLETE".equals(result.status)&&!result.postPending&&result.done==result.total
                &&result.total==expected&&result.skipped==0&&result.failed==0;
        String reason=ok?"完成":failureMessage(result);
        s.sql.beginTransactionNonExclusive();
        try{
            s.sql.execSQL("UPDATE review_action SET state=?,detail=? WHERE request=?",new Object[]{ok?"DONE":"FAILED",reason,request});
            if(p.has("proofs")&&ok)
                s.sql.execSQL("UPDATE merge_receipt SET outcome='已转入回收站' WHERE unit=?",new Object[]{request});
            else if(p.has("proofs"))for(var item:s.jobs.items(request))
                s.sql.execSQL("UPDATE merge_receipt SET outcome=? WHERE unit=? AND donor=?",
                        new Object[]{"DONE".equals(item.status)?"已转入回收站":"标注已融合，文件未回收",request,item.media});
            s.sql.setTransactionSuccessful();
        }finally{s.sql.endTransaction();}
        if(result!=null&&"PAUSED".equals(result.status)){
            s.state(g,"QUEUED",reason);
            return false;
        }
        if(!ok){
            if(result!=null&&result.done<result.total)throw new UnfinishedFiles(reason,result.done,result.failed);
            throw new IOException(reason);
        }
        s.jobs.acknowledged(request);
        return true;
    }
    private String failureMessage(FileJobs.Summary result){
        if(result==null)return "任务记录不可用，请刷新文件任务";
        if(result.postPending&&result.postResult!=null&&result.done==result.total)return result.postResult;
        String action="TRASH".equals(result.operation)?"回收":"移动";
        return counts(action,result.done,result.total,result.failed,"PAUSED".equals(result.status));
    }
    private static String counts(String action,int done,int total,int failed,boolean paused){
        String text="已"+action+" "+done+" 张，剩余 "+(total-done)+" 张";
        if(paused)return text+"未处理，任务已暂停";
        if(failed>0&&failed==total-done)return text+"处理失败，请在文件任务中核对";
        return text+"未完成，请在文件任务中核对";
    }
    private boolean stack(Group g,BatchPlan p,java.util.function.BooleanSupplier leaving)throws Exception{
        String request=request(g,-1);
        if(payload(request)!=null){
            if(!dispatch(g,request,p,leaving))return false;
            s.complete(g,"堆叠已完成");
            return true;
        }
        synchronized(SidecarManager.LOCK){
            BatchMerge.requireClaim(s,g,p);
            s.checkScope(g,p.survivors);
            if(s.jobs.busy(p.survivors,s.epoch))throw new IOException("已有文件任务占用");
            var files=new FileOperations(s.context);
            var repo=new StackRepository(s.db);
            var rows=repo.selected(p.survivors,null);
            check(rows.size()==p.survivors.size());
            p.checkMembership(s,rows);
            requireClosure(s.sql,rows,0);
            var primary=p.members.get(p.target);
            List<Long> move=new ArrayList<>();
            for(var item:rows){
                JSONObject frozen=p.members.get(item.id);
                BatchMerge.match(files,item,frozen);
                if(!StackConvergeCoordinator.key(files.storage.directory(item)).equals(primary.getString("dir"))){
                    check(item.stackId==0);
                    move.add(item.id);
                }
            }
            check(move.size()==p.moves);
            if(move.isEmpty()){
                check(repo.canGroup(rows));
                s.sql.beginTransactionNonExclusive();
                try{
                    repo.groupSimilar(p.survivors,g.leader());
                    s.state(g,"DONE","堆叠已完成");s.release(g);
                    s.sql.setTransactionSuccessful();
                }finally{s.sql.endTransaction();}
                return true;
            }
            var dest=StackConvergeCoordinator.writable(files.storage,files.storage.fromToken(primary.getString("token")));
            JSONObject post=new JSONObject().put("action","CONVERGE_STACK").put("batchUnit",request)
                    .put("ids",new JSONArray(p.survivors)).put("directory",dest.token()).put("similarLeader",g.leader())
                    .put("primaryId",p.target).put("primaryProof",primary.getJSONObject("snapshot"))
                    .put("directoryOnly",true).put("numberConflicts",true);
            if(p.appendCover>0){
                JSONArray prior=new JSONArray();
                for(var row:rows)if(row.stackId>0)prior.put(row.id);
                post.put("appendStack",primary.getLong("oldStack")).put("priorMembers",prior);
            }
            BatchMerge.enqueue(s.sql,g,request,new JSONObject().put("operation","MOVE").put("epoch",s.epoch)
                    .put("moving",new JSONArray(move)).put("post",post).toString());
        }
        if(!dispatch(g,request,p,leaving))return false;
        s.complete(g,"堆叠已完成");
        return true;
    }
}
