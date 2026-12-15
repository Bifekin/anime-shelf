package com.animeshelf.app;

import android.database.DatabaseUtils;
import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;

import static com.animeshelf.app.BatchStore.*;
import static com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision;

/** One user invocation. The two answers stay in memory and never enter the file journal. */
final class QuickStack {
    enum Kind { COPIES, MOVE }
    record Prompt(Kind kind,int sets,int count,String directory,boolean remember) {}
    record Answer(boolean yes,boolean remember) {}
    record Undo(long stack,List<Long> members) {}

    private final BatchStore store;
    private final StackRepository stacks;
    private final BatchRunner runner;
    private final Consumer<String> progress;
    private final String run;
    private final long visibility;
    private final int total;
    private final boolean multiple;
    private final ArrayDeque<Long> page=new ArrayDeque<>();
    private long last;
    private byte[] hashBuffer;
    private Group current;
    private List<Long> ids;
    private List<Models.MediaItem> rows;
    private Map<Long,String> copies;
    private BatchPlan plan;
    private Boolean mergeDefault,merge;
    private boolean moveDefault,move;
    private Prompt question;
    private int visited;
    volatile boolean stop;
    int stacked,moved,trashed,skipped;
    String error;
    Undo undo;

    QuickStack(BatchStore s,LibraryQuery query,String run,Long leader,List<Long> selection,
               Consumer<String> progress)throws Exception{
        this.store=s;
        this.stacks=new StackRepository(s.db);
        this.progress=progress;
        this.run=run;
        visibility=visibilityRevision();
        String id=s.freeze(query,selection,leader,run,false);
        runner=new BatchRunner(s,id,progress);
        total=(int)DatabaseUtils.longForQuery(s.sql,"SELECT COUNT(*) FROM review_group WHERE batch=?",new String[]{id});
        multiple=leader==null&&total>1;
        s.sql.execSQL("UPDATE review_batch SET state='RUNNING',rule=? WHERE id=?",
                new Object[]{"{\"quick\":true}",id});
    }

    // Resolve only equal-size candidates. A cached digest is a hint, never authority to recycle.
    private Map<Long,String> duplicates()throws Exception{
        Map<Long,Integer> sizes=new HashMap<>();
        for(var m:rows)if(m.size>0)sizes.merge(m.size,1,Integer::sum);
        List<Long> candidates=new ArrayList<>();
        for(var m:rows)if(sizes.getOrDefault(m.size,0)>1)candidates.add(m.id);
        if(candidates.isEmpty())return Map.of();
        Map<Long,String> hashes=SimilarReview.indexedDigests(store.sql,candidates);
        Map<String,Integer> counts=new HashMap<>();
        for(var m:rows){
            if(stop)return Map.of();
            if(sizes.getOrDefault(m.size,0)<2)continue;
            String hash=hashes.get(m.id);
            if(hash==null){
                if(hashBuffer==null)hashBuffer=new byte[128*1024];
                hash=StorageAccess.hash(store.context,android.net.Uri.parse(m.uri),()->stop,hashBuffer);
                if(!MediaMetadataMerger.isValidSha256(hash))throw new IOException("无法核对同图，已保留原文件");
                hashes.put(m.id,hash);
            }
            counts.merge(hash,1,Integer::sum);
        }
        hashes.values().removeIf(hash->counts.get(hash)<2);
        return hashes;
    }

    private void checkLibrary()throws IOException{
        if(visibility!=visibilityRevision()||store.epoch!=FileJobs.epoch(store.context)||!run.equals(run(store.sql)))
            throw new IOException("图库或相似索引已变化，请重新选择");
    }

    private boolean next()throws Exception{
        if(page.isEmpty()){
            try(var cursor=store.sql.rawQuery("SELECT leader FROM review_group WHERE batch=? AND leader>"+last
                    +" ORDER BY leader LIMIT 64",new String[]{runner.batch})){
                while(cursor.moveToNext())page.addLast(cursor.getLong(0));
            }
        }
        if(page.isEmpty())return false;
        last=page.removeFirst();
        current=store.group(runner.batch,last);
        return true;
    }

    private void load()throws Exception{
        plan=null;
        if(current.count()<2)throw new IOException("仅命中一张图片");
        ids=store.members(current);
        rows=stacks.selected(ids,null);
        check(rows.size()==ids.size());
        merge=mergeDefault;
        move=moveDefault;
        copies=Boolean.FALSE.equals(merge)?Map.of():duplicates();
        if(copies.isEmpty())merge=false;
    }

    // Called on the serial worker. Return to the UI before any mutation requiring consent.
    Prompt advance(Answer answer)throws Exception{
        if(question!=null){
            check(answer!=null);
            if(question.kind()==Kind.COPIES){
                merge=answer.yes();
                if(question.remember()&&answer.remember())mergeDefault=merge;
            }else if(answer.yes()){
                move=true;
                if(question.remember()&&answer.remember())moveDefault=true;
            }else{
                skipped++;
                current=null;
            }
            question=null;
        }else check(answer==null);
        while(!stop){
            boolean fresh=current==null;
            if(!fresh||page.isEmpty())checkLibrary();
            if(fresh&&!next())break;
            try{
                if(fresh){
                    if(++visited%10==1||visited==total)progress.accept("正在整理 "+visited+" / "+total+" 组");
                    load();
                }
                if(stop)break;
                if(merge==null){
                    int sets=new HashSet<>(copies.values()).size();
                    return question=new Prompt(Kind.COPIES,sets,copies.size()-sets,"",multiple);
                }
                if(!merge&&stacks.canGroup(rows)){
                    stackLocal();
                }else{
                    if(plan==null)plan=BatchPlan.inspect(store,current,store.get(runner.batch),merge?copies:Map.of());
                    if(plan.moves>0&&!move){
                        var target=plan.members.get(plan.target);
                        return question=new Prompt(Kind.MOVE,0,plan.moves,target.getString("dir"),multiple);
                    }
                    if(stop)break;
                    checkLibrary();
                    store.save(current,plan,"READY","");
                    runner.executeGroup(store.group(runner.batch,last));
                    stacked+=plan.stacks;
                    moved+=plan.moves;
                    trashed+=plan.trash;
                }
            }catch(Exception failure){
                skipped++;
                if(error==null)error=SidecarManager.message(failure);
                if(plan!=null)countPartialFiles();
            }
            current=null;
        }
        return null;
    }

    // Count files that already reached their destination even if a later step failed.
    private void countPartialFiles(){
        try(var cursor=store.sql.rawQuery("SELECT request FROM review_action WHERE batch=? AND leader=?",
                new String[]{runner.batch,""+current.leader()})){
            while(cursor.moveToNext()){
                var result=store.jobs.summary(cursor.getString(0));
                if(result==null)continue;
                if("TRASH".equals(result.operation))trashed+=result.done;
                if("MOVE".equals(result.operation))moved+=result.done;
            }
        }
    }

    private void stackLocal()throws Exception{
        synchronized(SidecarManager.LOCK){
            if(stop)return;
            checkLibrary();
            store.checkScope(current,ids);
            if(store.jobs.busy(ids,store.epoch))throw new IOException("已有文件任务占用");
            boolean fresh=rows.stream().allMatch(m->m.stackId==0);
            long stack=stacks.groupSimilar(ids,current.leader());
            if(total==1&&fresh)undo=new Undo(stack,List.copyOf(ids));
            stacked++;
        }
    }

    void finish(long source){
        mergeDefault=null;
        moveDefault=false;
        String[] arg={runner.batch};
        // Keep only interrupted, already approved requests recoverable. NEW rows carry no decisions.
        store.sql.beginTransactionNonExclusive();
        try{
            boolean pending=DatabaseUtils.longForQuery(store.sql,
                    "SELECT EXISTS(SELECT 1 FROM review_claim WHERE batch=?)",arg)!=0;
            if(pending){
                store.sql.execSQL("UPDATE review_batch SET state='PARTIAL' WHERE id=?",arg);
                store.sql.execSQL("UPDATE review_group SET state='SKIP' WHERE batch=? AND state IN ('NEW','FAILED') "
                        +"AND NOT EXISTS(SELECT 1 FROM review_claim c WHERE c.batch=review_group.batch AND c.leader=review_group.leader)",arg);
            }else store.sql.delete("review_batch","id=?",arg);
            store.sql.setTransactionSuccessful();
        }finally{store.sql.endTransaction();}
        if(stacked>0||trashed>0||error!=null)StackRepository.changed(store.context,source);
    }

    String summary(){
        return (stop?"已停止 · ":"")+"已堆叠 "+stacked+" 组"+(moved>0?"，移动 "+moved+" 张":"")
                +(trashed>0?"，回收 "+trashed+" 张":"")+(skipped>0?"，跳过 "+skipped+" 组":"")
                +(error==null?"":"\n"+error);
    }
}
