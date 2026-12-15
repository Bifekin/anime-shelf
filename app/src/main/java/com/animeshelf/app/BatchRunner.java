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
    final BatchStore s;
    final String batch;
    final Consumer<String> progress;
    volatile boolean stop;
    volatile String task;

    BatchRunner(BatchStore store,String id,Consumer<String> progress){
        s=store;batch=id;this.progress=progress;
    }
    synchronized void pause(){
        stop=true;
        String current=task;
        if(current!=null)s.jobs.cancel(current);
    }
    private long next(long last,String states){
        try(Cursor c=s.sql.rawQuery("SELECT leader FROM review_group WHERE batch=? AND leader>"+last+" AND state IN ("+states+") ORDER BY leader LIMIT 1",
                new String[]{batch})){
            return c.moveToFirst()?c.getLong(0):0;
        }
    }
    private void transition(String state){
        s.sql.execSQL("UPDATE review_batch SET state=? WHERE id=? AND epoch=?",new Object[]{state,batch,s.epoch});
    }
    void scan(boolean retry)throws Exception{
        Batch b=s.get(batch);
        check(b.state().equals("SCAN")||retry&&b.state().equals("DRAFT"));
        if(retry){
            transition("SCAN");
            s.sql.execSQL("UPDATE review_group SET state='NEW' WHERE batch=? AND state='BLOCKED'",new Object[]{batch});
        }
        long total=DatabaseUtils.longForQuery(s.sql,"SELECT count(*) FROM review_group WHERE batch=?",new String[]{batch});
        long last=0,n=0;
        while(!stop&&(last=next(last,"'NEW'"))>0){
            cancelPoint();
            Group g=s.group(batch,last);
            if(++n%10==1||n==total)progress.accept("预检 "+n+" / "+total+" 组");
            try{
                var plan=BatchPlan.inspect(s,g,b);
                cancelPoint();
                s.save(g,plan,"READY",plan.doc.optString("note"));
            }catch(Exception error){
                cancelPoint();
                s.state(g,"BLOCKED",SidecarManager.message(error));
            }
        }
        if(!stop)transition("DRAFT");
    }
    void rules(Batch b,JSONObject rule)throws Exception{
        check("DRAFT".equals(b.state()));
        long last=0;
        s.sql.beginTransactionNonExclusive();
        try{
            check(s.get(batch).revision()==b.revision());
            while((last=next(last,"'READY'"))>0){
                cancelPoint();
                Group g=s.group(batch,last);
                BatchPlan p=new BatchPlan(g.plan());
                p.rules(rule);
                if(rule.has("excluded")){
                    Set<Long> excluded=p.excluded();
                    excluded.addAll(ids(rule.getJSONArray("excluded")));
                    p.doc.put("excluded",new JSONArray(excluded));
                }
                s.save(g,p,"READY",g.reason());
            }
            s.sql.execSQL("UPDATE review_batch SET rule=?,revision=revision+1 WHERE id=?",new Object[]{rule.toString(),batch});
            s.sql.setTransactionSuccessful();
        }finally{s.sql.endTransaction();}
    }
    void execute(Batch decision)throws Exception{
        if(!active.add(batch))throw new IOException("该批次正在执行");
        try{
            if("DRAFT".equals(decision.state()))s.confirm(decision);
            else{
                Batch b=s.get(batch);
                check(decision.revision()==b.revision()&&List.of("RUNNING","PAUSED","PARTIAL").contains(b.state()));
                transition("RUNNING");
            }
            long last=0;
            while(!stop&&(last=next(last,"'READY','CLAIMED','FAILED','QUEUED','RUNNING'"))>0){
                Group g=s.group(batch,last);
                try{executeGroup(g);}catch(Exception failure){progress.accept(SidecarManager.message(failure));}
            }
            transition(stop?"PAUSED":next(0,"'FAILED','BLOCKED'")!=0?"PARTIAL":"DONE");
        }finally{
            active.remove(batch);
            StackRepository.changed(s.context);
        }
    }
    // Replay and fresh decisions use the same claims, receipts and file requests.
    void executeGroup(Group g)throws Exception{
        executeGroup(g,()->false);
    }

    // Foreground batches finish the current file unit. Never start another after leaving.
    boolean executeGroup(Group g,java.util.function.BooleanSupplier leaving)throws Exception{
        try{
            BatchPlan p=new BatchPlan(g.plan());
            if(g.state().equals("READY"))p.preflight(s,g);
            if(leaving.getAsBoolean())return false;
            s.claim(g,p);
            List<String> errors=new ArrayList<>();
            for(int i=0;i<p.units.size()&&!stop;i++){
                if(i>0&&leaving.getAsBoolean()){
                    if(errors.isEmpty())return false;
                    break;
                }
                try{
                    String id=request(g,i);
                    if(payload(id)==null)BatchMerge.prepare(s,g,p,i,id);
                    dispatch(g,id);
                }catch(Exception e){
                    errors.add("单元 "+(i+1)+" · "+SidecarManager.message(e));
                }
            }
            if(stop)return false;
            if(!errors.isEmpty())throw new IOException(String.join("\n",errors));
            if(!p.units.isEmpty()&&p.stacks>0&&leaving.getAsBoolean())return false;
            if(p.stacks>0)stack(g,p);
            if(stop)return false;
            s.state(g,"DONE",p.trash>0?"已融合并回收 "+p.trash+" 张":"已保留文件");
            s.release(g);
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
        if(stop)return;
        String payload=Objects.requireNonNull(payload(request));
        JSONObject p=new JSONObject(payload);
        if(DatabaseUtils.longForQuery(s.sql,"SELECT COUNT(*) FROM review_action WHERE request=? AND state='DONE'",new String[]{request})>0){
            s.jobs.acknowledged(request);return;
        }
        if(p.has("proofs")){
            JSONObject proofs=p.getJSONObject("proofs");
            for(Iterator<String> it=proofs.keys();it.hasNext();){
                String donor=it.next();
                MergeArchive.verified(s.sql,request,new JSONObject(proofs.getString(donor)).getLong("dedupKeepId"),Long.parseLong(donor));
            }
        }
        task=request;
        try{
            if(stop)return;
            synchronized(SidecarManager.LOCK){
                if(stop)return;
                check(s.get(batch).state().equals("RUNNING"));
                if(s.jobs.summary(request)==null){
                    if(p.has("proofs")){
                        var plan=new BatchPlan(g.plan());
                        var unit=plan.units.get(p.getInt("index"));
                        check(!s.jobs.busy(ids(unit.getJSONArray("ids")),s.epoch));
                    }else{
                        var files=new FileOperations(s.context);
                        var plan=new BatchPlan(g.plan());
                        var rows=new StackRepository(s.db).selected(plan.survivors,null);
                        check(rows.size()==plan.survivors.size()&&!s.jobs.busy(plan.survivors,s.epoch));
                        for(var m:rows)BatchMerge.match(files,m,plan.members.get(m.id));
                        requireClosure(s.sql,rows,0);
                    }
                }
                s.jobs.deliver(request,payload);
            }
            s.state(g,"QUEUED","已投递，等待文件操作");
            s.sql.execSQL("UPDATE review_action SET state='QUEUED' WHERE request=?",new Object[]{request});
            if(stop||s.jobs.running(request))throw new IOException("文件任务暂停或正在运行");
            s.state(g,"RUNNING","正在核对文件任务");
            synchronized(this){
                if(stop){s.jobs.cancel(request);return;}
                s.jobs.prepareStart(request);
            }
            s.jobs.runQueued(request,progress,false);
            var result=s.jobs.summary(request);
            if(result!=null&&result.postPending&&"COMPLETE".equals(result.status)){
                s.jobs.finishConverge(request);result=s.jobs.summary(request);
            }
            boolean ok=result!=null&&"COMPLETE".equals(result.status)&&!result.postPending&&result.done==result.total
                    &&result.skipped==0&&result.failed==0;
            String reason=ok?"完成":result==null?"任务记录不可用":"完成 "+result.done+" / "+result.total+" · "+result.status+
                    (result.postPending?" · "+result.postResult:"");
            s.sql.beginTransactionNonExclusive();
            try{
                s.sql.execSQL("UPDATE review_action SET state=?,detail=? WHERE request=?",new Object[]{ok?"DONE":"FAILED",reason,request});
                if(p.has("proofs"))for(var item:s.jobs.items(request))
                    s.sql.execSQL("UPDATE merge_receipt SET outcome=? WHERE unit=? AND donor=?",
                            new Object[]{"DONE".equals(item.status)?"已转入回收站":"标注已融合，文件未回收",request,item.media});
                s.sql.setTransactionSuccessful();
            }finally{s.sql.endTransaction();}
            if(!ok)throw new IOException(reason);
            s.jobs.acknowledged(request);
        }finally{task=null;}
    }
    private void stack(Group g,BatchPlan p)throws Exception{
        String request=request(g,-1);
        if(payload(request)!=null){dispatch(g,request);return;}
        synchronized(SidecarManager.LOCK){
            if(stop)return;
            BatchMerge.requireClaim(s,g,p);
            s.checkScope(g,p.survivors);
            if(s.jobs.busy(p.survivors,s.epoch))throw new IOException("已有文件任务占用");
            var files=new FileOperations(s.context);
            var repo=new StackRepository(s.db);
            var rows=repo.selected(p.survivors,null);
            check(rows.size()==p.survivors.size());
            requireClosure(s.sql,rows,0);
            var primary=p.members.get(p.target);
            List<Long> move=new ArrayList<>();
            for(var item:rows){
                JSONObject frozen=p.members.get(item.id);
                BatchMerge.match(files,item,frozen);
                if(!StackConvergeCoordinator.key(files.storage.directory(item)).equals(primary.getString("dir")))move.add(item.id);
            }
            check(move.size()==p.moves);
            if(move.isEmpty()){
                check(repo.canGroup(rows));
                s.sql.beginTransactionNonExclusive();
                try{
                    long stack=repo.groupSimilar(p.survivors,g.leader());
                    if(!p.doc.optBoolean("quick"))repo.covers(Map.of(stack,p.target),null);
                    s.state(g,"DONE","堆叠已完成");s.release(g);
                    s.sql.setTransactionSuccessful();
                }finally{s.sql.endTransaction();}
                return;
            }
            var dest=StackConvergeCoordinator.writable(files.storage,files.storage.fromToken(primary.getString("token")));
            JSONObject post=new JSONObject().put("action","CONVERGE_STACK").put("batchUnit",request)
                    .put("ids",new JSONArray(p.survivors)).put("directory",dest.token()).put("similarLeader",g.leader())
                    .put("primaryId",p.target).put("primaryProof",primary.getJSONObject("snapshot"))
                    .put("directoryOnly",p.doc.optBoolean("quick")).put("numberConflicts",true);
            BatchMerge.enqueue(s.sql,g,request,new JSONObject().put("operation","MOVE").put("epoch",s.epoch)
                    .put("moving",new JSONArray(move)).put("post",post).toString());
        }
        dispatch(g,request);
    }
}
