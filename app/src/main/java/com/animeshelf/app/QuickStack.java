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
    record Prompt(Kind kind,int sets,int count,String directory,boolean remember,boolean append) {
        Prompt(Kind kind,int sets,int count,String directory,boolean remember){
            this(kind,sets,count,directory,remember,false);
        }
    }
    record Answer(boolean yes,boolean remember) {}
    record Undo(long stack,List<Long> members) {}
    record Progress(int completed,int total,int stacked,int skipped,int moved,int trashed,String detail) {}

    private final BatchStore store;
    private final StackRepository stacks;
    private final BatchRunner runner;
    private final Consumer<Progress> progress;
    private final String run;
    private final long visibility,scopeGeneration;
    final int total,members,singletons;
    private final boolean multiple;
    private final ArrayDeque<Long> page=new ArrayDeque<>();
    private long last;
    private final Set<Long> fallback=new HashSet<>();
    private byte[] hashBuffer;
    private Group current;
    private List<Long> ids;
    private List<Models.MediaItem> rows;
    private long appendCover;
    private Map<Long,String> copies;
    private BatchPlan plan;
    private Boolean mergeDefault,merge;
    private boolean moveDefault,move;
    private Prompt question;
    private int completed;
    volatile boolean stop;
    int stacked,moved,trashed,skipped;
    String error;
    private boolean fileCountsReported;
    Undo undo;

    QuickStack(BatchStore s,LibraryQuery query,String run,Long leader,List<Long> selection,
               Consumer<Progress> progress)throws Exception{
        this.store=s;
        this.stacks=new StackRepository(s.db);
        this.progress=progress;
        this.run=run;
        visibility=visibilityRevision();
        scopeGeneration=StackScopeState.capture(s.sql).generation();
        String id=s.freeze(query,selection,leader,run);
        runner=new BatchRunner(s,id,this::report);
        try(var c=s.sql.rawQuery("SELECT COUNT(*),SUM(count),SUM(CASE WHEN count<2 THEN 1 ELSE 0 END) "
                +"FROM review_group WHERE batch=?",new String[]{id})){
            c.moveToFirst();
            total=c.getInt(0);
            members=c.getInt(1);
            singletons=c.getInt(2);
        }
        multiple=leader==null&&total>1;
        BatchRunner.enter(id);
    }

    // The mode applies only to this frozen selection. Opting in enables checks, not recycling.
    void chooseBatchMode(boolean checkCopies){
        if(completed!=0||current!=null||question!=null)throw new IllegalStateException();
        mergeDefault=checkCopies?null:Boolean.FALSE;
    }

    private void report(String detail){
        progress.accept(new Progress(completed,total,stacked,skipped,moved,trashed,detail));
    }

    private void settled(int count){
        completed+=count;
        report("");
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
        Set<String> oldCopies=new HashSet<>();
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
            // Keep all existing members, even when several are byte-identical.
            // Only one of them is needed as a keeper for incoming duplicates.
            if(appendCover>0&&m.stackId>0&&!oldCopies.add(hash)){
                hashes.remove(m.id);
                continue;
            }
            counts.merge(hash,1,Integer::sum);
        }
        hashes.values().removeIf(hash->counts.get(hash)<2);
        return hashes;
    }

    private void checkLibrary()throws IOException{
        if(visibility!=visibilityRevision()||store.epoch!=FileJobs.epoch(store.context)||!run.equals(run(store.sql))
                ||!StackScopeState.current(store.sql,scopeGeneration))
            throw new IOException("图库或相似索引已变化，请重新选择");
    }

    private void fillPage(){
        int rows=0;
        fallback.clear();
        try(var c=store.sql.rawQuery("SELECT leader,count FROM review_group WHERE batch=? AND leader>?"
                +" ORDER BY leader LIMIT 64",new String[]{runner.batch,Long.toString(last)})){
            while(c.moveToNext()){
                int count=c.getInt(1);
                if(rows+count>StackRepository.PAGE&&!page.isEmpty())break;
                long leader=c.getLong(0);
                page.addLast(leader);
                if(count<2||count>StackRepository.PAGE)fallback.add(leader);
                rows+=count;
            }
        }
    }

    private boolean next()throws Exception{
        while(!stop){
            if(page.isEmpty())fillPage();
            if(page.isEmpty())return false;
            if(!fallback.contains(page.getFirst())){
                int count=0;
                try{count=localPrefix();}
                catch(android.database.SQLException failed){
                    // The entire transaction rolled back. Isolate failures using the normal per-group path.
                    fallback.addAll(page);
                }
                if(count>0){
                    for(int i=0;i<count;i++)last=page.removeFirst();
                    stacked+=count;
                    settled(count);
                    if(page.isEmpty())continue;
                }
            }
            if(stop)return false;
            last=page.removeFirst();
            current=store.group(runner.batch,last);
            return true;
        }
        return false;
    }

    // Do not go past a group that could need a decision. The rest is re-read after that decision.
    private int localPrefix()throws Exception{
        synchronized(SidecarManager.LOCK){
            var sql=store.sql;
            sql.beginTransactionNonExclusive();
            List<StackRepository.FreshGroup> ready=new ArrayList<>();
            long lastStack;
            try{
                checkLibrary();
                // Fetch one ordered row per group instead of hydrating every thumbnail.
                // Any missing member, mixed folder, WebP or existing stack stays on the
                // regular path. Root paths and document providers need the full key check.
                boolean checkCopies=!Boolean.FALSE.equals(mergeDefault);
                String query="SELECT leader,group_concat(id),"+(checkCopies?"group_concat(bytes)":"NULL")+",MIN(folder) FROM ("
                        +"SELECT s.leader,g.count expected,m.id,"+(checkCopies?"COALESCE(m.size,0) bytes,":"")
                        +"COALESCE(m.relative_path,'') folder,COALESCE(m.volume,'') storage "
                        +"FROM review_scope s JOIN review_group g ON g.batch=s.batch AND g.leader=s.leader "
                        +"JOIN similar_image_members p ON p.run=s.run AND p.leader=s.leader AND p.media_id=s.media "
                        +"JOIN media m ON m.id=s.media"+FROZEN_JOIN+"WHERE s.batch=? AND s.run=? AND s.leader BETWEEN ? AND ? "
                        +"AND m.deleted=0 AND m.offline=0 AND m.is_video=0 AND m.hidden=0 AND m.excluded=0 "
                        +"AND m.stack_id=0 AND lower(COALESCE(m.mime,''))<>'image/webp'"
                        +com.animeshelf.app.hidden.HiddenSql.notPending("m")
                        +" AND NOT "+SimilarIgnoreState.ignored("p.run","p.leader")
                        +" AND NOT EXISTS(SELECT 1 FROM review_claim WHERE resource='media:'||s.media)"
                        +" ORDER BY s.leader,"+StackSchema.DEFAULT_ORDER.replace("si.role","''")
                                .replace("lower(m.mime)","lower(COALESCE(m.mime,''))")
                        +" LIMIT -1) GROUP BY leader HAVING COUNT(*)=MAX(expected) AND COUNT(*)>=2"
                        +" AND MIN(storage)=MAX(storage) AND MIN(folder)=MAX(folder)";
                var groups=new HashMap<Long,StackRepository.FreshGroup>();
                var candidates=new LinkedHashSet<Long>();
                try(var c=sql.rawQuery(query,new String[]{runner.batch,run,""+page.getFirst(),""+page.getLast()})){
                    while(c.moveToNext()){
                        long leader=c.getLong(0);
                        String folder=FolderUtils.normalize(c.getString(3));
                        if(folder.isEmpty()||"未分类".equals(folder))continue;
                        String[] numbers=c.getString(1).split(",");
                        String[] sizes=checkCopies?c.getString(2).split(","):null;
                        if(sizes!=null&&numbers.length!=sizes.length)continue;
                        List<Long> group=new ArrayList<>(numbers.length);
                        var bySize=checkCopies?new HashMap<Long,Long>():null;
                        for(int i=0;i<numbers.length;i++){
                            long id=Long.parseLong(numbers[i]);
                            group.add(id);
                            if(!checkCopies)continue;
                            long bytes=Long.parseLong(sizes[i]);
                            if(bytes<=0)continue;
                            Long first=bySize.putIfAbsent(bytes,id);
                            if(first!=null){
                                candidates.add(first);
                                candidates.add(id);
                            }
                        }
                        long cover=group.get(0);
                        groups.put(leader,new StackRepository.FreshGroup(leader,cover,group));
                    }
                }
                for(long leader:page)if(!groups.containsKey(leader))fallback.add(leader);
                if(!candidates.isEmpty()){
                    var hashes=SimilarReview.indexedDigests(sql,new ArrayList<>(candidates));
                    for(var entry:groups.entrySet()){
                        var seen=new HashSet<String>();
                        for(long id:entry.getValue().members()){
                            if(!candidates.contains(id))continue;
                            String hash=hashes.get(id);
                            if(hash==null||!seen.add(hash)){fallback.add(entry.getKey());break;}
                        }
                    }
                }
                var members=new ArrayList<Long>();
                for(long leader:page){
                    var group=groups.get(leader);
                    if(group==null||fallback.contains(leader))break;
                    ready.add(group);
                    members.addAll(group.members());
                }
                if(ready.isEmpty()||stop)return 0;
                if(store.jobs.busy(members,store.epoch)){
                    fallback.addAll(page);
                    return 0;
                }
                lastStack=stacks.insertFresh(runner.batch,ready);
                checkLibrary();
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
            if(total==1)undo=new Undo(lastStack,List.copyOf(ready.get(0).members()));
            return ready.size();
        }
    }

    private void load()throws Exception{
        plan=null;
        if(current.count()<2)throw new IOException("仅命中一张图片");
        ids=store.members(current);
        store.checkFrozen(current,ids);
        rows=stacks.selected(ids,null);
        check(rows.size()==ids.size());
        appendCover=StackRepository.appendTarget(store.sql,rows);
        if(appendCover>0)requireClosure(store.sql,rows,0);
        merge=mergeDefault;
        move=moveDefault;
        copies=Boolean.FALSE.equals(merge)?Map.of():duplicates();
        if(copies.isEmpty())merge=false;
    }

    // Called on the serial worker. Return to the UI before any mutation requiring consent.
    Prompt advance(Answer answer)throws Exception{
        try(var budget=PerformanceBudget.batch(store.context)){
            return proceed(answer);
        }
    }

    private Prompt proceed(Answer answer)throws Exception{
        if(question!=null){
            check(answer!=null);
            if(question.kind()==Kind.COPIES){
                merge=answer.yes();
                if(question.remember()&&answer.remember()){
                    mergeDefault=merge;
                    if(!merge)fallback.clear();
                }
            }else if(answer.yes()){
                move=true;
                if(question.remember()&&answer.remember())moveDefault=true;
            }else{
                skipped++;
                settled(1);
                current=null;
            }
            question=null;
        }else check(answer==null);
        if(completed==0&&current==null)report("");
        while(!stop){
            boolean fresh=current==null;
            if(!fresh||page.isEmpty())checkLibrary();
            if(fresh&&!next())break;
            try{
                if(fresh){
                    report("正在核对图片");
                    load();
                }
                if(stop)break;
                if(merge==null){
                    int sets=new HashSet<>(copies.values()).size();
                    return question=new Prompt(Kind.COPIES,sets,copies.size()-sets,"",multiple,appendCover>0);
                }
                if(!merge&&stacks.canGroup(rows)){
                    if(!stackLocal())break;
                }else{
                    if(plan==null){
                        plan=BatchPlan.inspect(store,current,store.get(runner.batch),merge?copies:Map.of());
                        check(plan.appendCover==appendCover);
                        plan.checkMembership(store,rows);
                    }
                    if(plan.moves>0&&!move){
                        var target=plan.members.get(plan.target);
                        return question=new Prompt(Kind.MOVE,0,plan.moves,target.getString("dir"),multiple,appendCover>0);
                    }
                    if(stop)break;
                    checkLibrary();
                    store.save(current,plan);
                    if(!runner.executeGroup(store.group(runner.batch,last),()->stop)){
                        stop=true;
                        countPartialFiles();
                        break;
                    }
                    stacked+=plan.stacks;
                    moved+=plan.moves;
                    trashed+=plan.trash;
                }
            }catch(Exception failure){
                if(stop&&plan==null)break;
                skipped++;
                if(error==null){
                    error=SidecarManager.message(failure);
                    fileCountsReported=failure instanceof BatchRunner.UnfinishedFiles;
                }
                if(plan!=null)countPartialFiles();
            }
            settled(1);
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

    private boolean stackLocal()throws Exception{
        synchronized(SidecarManager.LOCK){
            if(stop)return false;
            long stack;
            boolean fresh=rows.stream().allMatch(m->m.stackId==0);
            store.sql.beginTransactionNonExclusive();
            try{
                checkLibrary();
                store.checkFrozen(current,ids);
                if(store.jobs.busy(ids,store.epoch))throw new IOException("已有文件任务占用");
                if(appendCover>0)check(StackRepository.appendCover(store.sql,
                        StackRepository.singleStack(rows))==appendCover);
                stack=stacks.groupSimilar(ids,current.leader());
                checkLibrary();
                store.sql.setTransactionSuccessful();
            }finally{store.sql.endTransaction();}
            if(total==1&&fresh)undo=new Undo(stack,List.copyOf(ids));
            stacked++;
            return true;
        }
    }

    void finish(long source){
        mergeDefault=null;
        moveDefault=false;
        try{finishBatch();}finally{BatchRunner.leave(runner.batch);}
        if(stacked>0||trashed>0||error!=null)StackRepository.changed(store.context,source);
    }
    private void finishBatch(){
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
    }

    String summary(){
        if(total==1&&fileCountsReported)return error;
        return (stop?"已停止 · ":"")+"已堆叠 "+stacked+" 组"+(moved>0?"，移动 "+moved+" 张":"")
                +(trashed>0?"，回收 "+trashed+" 张":"")+(skipped>0?"，跳过 "+skipped+" 组":"")
                +(error==null?"":"\n"+error);
    }
}
