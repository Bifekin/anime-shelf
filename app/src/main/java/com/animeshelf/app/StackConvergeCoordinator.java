package com.animeshelf.app;

import android.content.Context;
import android.provider.DocumentsContract;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Resolves the planned move and its durable post-action against the current library. */
final class StackConvergeCoordinator {
    static final String TITLE="归入同目录并堆叠";

    record Directory(String key,StorageAccess.Ref ref,String label,List<Models.MediaItem> images) {
        long latest(){return images.stream().mapToLong(m->m.dateModified).max().orElse(0);}
    }

    record Plan(List<Long> ids,List<Directory> directories) {
        List<Long> movingTo(String key){
            return directories.stream().filter(dir->!dir.key.equals(key))
                    .flatMap(dir->dir.images.stream()).map(m->m.id).collect(java.util.stream.Collectors.toList());
        }
    }

    static Plan plan(Context context,List<Long> ids,LibraryQuery scope)throws Exception{
        if(scope!=null&&"hidden".equals(scope.filter))throw new IOException("隐藏媒体视图暂不支持跨目录汇聚");
        AppDatabase db=AppDatabase.get(context);
        StackRepository repo=new StackRepository(db);
        List<Models.MediaItem> rows=repo.selected(ids,scope);
        if(rows.size()<2)throw new IOException("请选择至少两张在线且有效的图片");
        if(scope!=null&&LibraryInsights.MODE.equals(scope.mode)){
            if(rows.size()!=ids.size())throw BatchStore.changed();
            BatchStore.requireClosure(db.getReadableDatabase(),rows,0);
        }
        long hidden=rows.stream().filter(m->m.hidden).count();
        if(hidden==rows.size())throw new IOException("隐藏媒体暂不支持跨目录汇聚");
        if(hidden>0)throw new IOException("隐藏媒体与普通媒体不能直接跨目录汇聚，请先统一隐藏状态");
        if(scope!=null&&scope.similarClusters()&&scope.id>0)
            repo.verifySimilarBoundary(db.getReadableDatabase(),rows,scope.id);
        StorageAccess storage=new StorageAccess(context);
        Map<String,Directory> dirs=new LinkedHashMap<>();
        for(Models.MediaItem row:rows){
            StorageAccess.Ref dir=storage.requireOrdinaryLocation(storage.directory(row),"不能汇聚到隐藏目录");
            String key=key(dir);
            dirs.computeIfAbsent(key,k->new Directory(k,dir,label(dir),new ArrayList<>())).images.add(row);
        }
        Comparator<Directory> byCount=Comparator.comparingInt((Directory d)->d.images.size()).reversed()
                .thenComparing(Directory::key);
        List<Directory> ordered=new ArrayList<>(dirs.values());
        Directory first=ordered.stream().min(Comparator.comparingLong(Directory::latest).reversed().thenComparing(byCount)).orElseThrow();
        ordered.sort(byCount);
        ordered.remove(first);
        ordered.add(0,first);
        return new Plan(rows.stream().map(m->m.id).collect(java.util.stream.Collectors.toList()),ordered);
    }

    static StorageAccess.Ref writable(StorageAccess storage,StorageAccess.Ref dest)throws Exception{
        StorageAccess.Ref dir=storage.requireOrdinaryLocation(dest,"不能汇聚到隐藏目录");
        if(dir.file!=null){
            if(!dir.file.isDirectory()||!dir.file.canWrite()||storage.requiresDirectoryGrant(dir.file))
                throw new StorageAccess.DirectoryAccessRequired();
        }else if(!storage.treeAccess(dir.uri,true))throw new StorageAccess.DirectoryAccessRequired();
        return dir;
    }

    static String submit(Context context,List<Long> ids,LibraryQuery scope,StorageAccess.Ref dest)throws Exception{
        return submit(context,ids,scope,dest,false);
    }

    static String submit(Context context,List<Long> ids,LibraryQuery scope,StorageAccess.Ref dest,
                         boolean numberConflicts)throws Exception{
        synchronized(SidecarManager.LOCK){
            return enqueue(context,ids,scope,plan(context,ids,scope),dest,null,null,numberConflicts);
        }
    }

    static String submit(Context context,SimilarReview.Group group,LibraryQuery scope,long primaryId,
                         long epoch)throws Exception{
        synchronized(SidecarManager.LOCK){
            if(epoch!=FileJobs.epoch(context))throw new IOException("图库已更换，请重新选择图片");
            if(group.leader()==0){
                if(group.ignored()||!selectionSignature(group.selected()).equals(group.signature())
                        ||!selectionSignature(group.members()).equals(group.signature()))
                    throw new IOException("所选图片已变化，请重新核对");
            }else{
                if(group.leader()<0||scope==null||!scope.similarClusters()
                        ||scope.id!=group.leader())throw new IOException("相似组已变化，请刷新后重试");
                var current=new SimilarReview(context).forLeaders(List.of(group.leader()),scope);
                if(current.size()!=1||!current.get(0).signature().equals(group.signature())
                        ||!new java.util.HashSet<>(current.get(0).members()).containsAll(group.selected()))
                    throw new IOException("相似组已变化，请刷新后重试");
            }
            Plan plan=plan(context,group.selected(),scope);
            for(Directory target:plan.directories){
                for(Models.MediaItem row:target.images){
                    if(row.id==primaryId)return enqueue(context,group.selected(),scope,plan,target.ref,row,group.signature(),true);
                }
            }
            throw new IOException("主图已变化，请重新选择");
        }
    }

    private static String selectionSignature(List<Long> ids){
        return ids.stream().sorted().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
    }

    private static String enqueue(Context context,List<Long> ids,LibraryQuery scope,Plan plan,StorageAccess.Ref dest,
                                  Models.MediaItem primary,String signature,boolean numberConflicts)throws Exception{
        if(plan.ids.size()!=ids.size())throw new IOException("所选图片已变化，请刷新后重试");
        StorageAccess.Ref dir=writable(new StorageAccess(context),dest);
        List<Long> moving=plan.movingTo(key(dir));
        if(moving.isEmpty())throw new IOException("图片已位于目标目录，请直接组成版本堆叠");
        List<Long> members=new ArrayList<>(plan.ids);
        members.sort(Long::compare);
        JSONObject post=new JSONObject().put("action","CONVERGE_STACK").put("ids",new JSONArray(members))
                .put("directory",dir.token()).put("similarLeader",scope!=null&&scope.similarClusters()?scope.id:0);
        if(ids instanceof ShuffleGrant)post.put("shuffleSelection",true);
        if(scope!=null&&LibraryInsights.MODE.equals(scope.mode))post.put("selectionOnly",true);
        if(primary!=null){
            post.put("primaryId",primary.id).put("signature",signature)
                    .put("primaryProof",new FileOperations(context).sourceSnapshot(primary));
        }
        if(numberConflicts)post.put("numberConflicts",true);
        return FileJobs.get(context).createConverge(moving,dir,post.toString());
    }

    static List<Long> members(JSONObject action)throws Exception{
        JSONArray stored=action.getJSONArray("ids");
        List<Long> ids=new ArrayList<>(stored.length());
        for(int i=0;i<stored.length();i++)ids.add(stored.getLong(i));
        return ids;
    }

    private static void checkBatchAction(JSONObject action)throws IOException{
        if(action.has("batchUnit")&&!action.optBoolean("directoryOnly"))
            throw new IOException("此批次的移动授权已停用，请重新选择图片");
    }
    private static void requirePrimary(FileOperations files,JSONObject action)throws Exception{
        checkBatchAction(action);
        long primary=action.getLong("primaryId");
        var rows=new StackRepository(files.db).selected(List.of(primary),new LibraryQuery());
        StorageAccess storage=files.storage;
        StorageAccess.Ref destination=writable(storage,storage.fromToken(action.getString("directory")));
        if(rows.size()!=1||rows.get(0).hidden
                ||!key(destination).equals(key(storage.resolved(storage.directory(rows.get(0))))))
            throw new IOException("目标目录中的主图不可用，请核对后重试");
        JSONObject proof=action.optJSONObject("primaryProof");
        if(proof!=null)files.requireSourceSnapshot(rows.get(0),proof.toString());
        else files.sourceSnapshot(rows.get(0));
        if(action.has("appendStack")){
            long stack=action.getLong("appendStack");
            if(stack<=0||rows.get(0).stackId!=stack||
                    StackRepository.appendCover(files.db.getReadableDatabase(),stack)!=primary)
                throw new IOException("原堆叠或封面已变化，请刷新后再补入");
        }
    }

    // Check the frozen boundary even if the file job resumes without BatchRunner.
    private static void requireAppendMembers(JSONObject action,List<Models.MediaItem> rows,boolean replay)throws Exception{
        if(!action.has("appendStack"))return;
        long stack=action.getLong("appendStack");
        if(replay&&rows.stream().allMatch(m->m.stackId==stack))return;
        var prior=new java.util.HashSet<>(BatchStore.ids(action.getJSONArray("priorMembers")));
        for(var row:rows)BatchStore.check(row.stackId==(prior.remove(row.id)?stack:0));
        BatchStore.check(prior.isEmpty());
    }

    /** Check the whole selection once per execution attempt, after journal recovery.
     * The primary itself must still be present before each individual move. */
    static final class MoveCheck {
        private final String task;
        private final JSONObject action;
        private boolean checked;
        private Exception failure;

        MoveCheck(String task,JSONObject action){this.task=task;this.action=action;}

        void verify(FileJobs jobs,FileOperations files)throws Exception{
            if(failure!=null)throw failure;
            try{
                requirePrimary(files,action);
                if(checked)return;
                List<Long> ids=members(action);
                long leader=action.getLong("similarLeader");
                var repo=new StackRepository(files.db);
                var rows=repo.selected(ids,new LibraryQuery());
                if(rows.size()!=ids.size())throw new IOException("所选图片已变化，请重新核对");
                requireAppendMembers(action,rows,false);
                if(action.has("batchUnit")||action.optBoolean("selectionOnly"))
                    BatchStore.requireClosure(files.db.getReadableDatabase(),rows,0);
                if(leader==0){
                    if(!selectionSignature(ids).equals(action.getString("signature")))
                        throw new IOException("所选图片已变化，请重新核对");
                }else{
                    if(leader<0)throw new IOException("此版本无法核对相似组");
                    repo.verifySimilarBoundary(files.db.getReadableDatabase(),rows,leader);
                    if(action.has("signature")){
                        var groups=new SimilarReview(files.context).forLeaders(List.of(leader),new LibraryQuery());
                        if(groups.size()!=1||!action.getString("signature").equals(groups.get(0).signature()))
                            throw new IOException("相似组已变化，请重新核对");
                    }
                }
                Map<Long,FileJobs.Item> moving=new LinkedHashMap<>();
                for(FileJobs.Item item:jobs.items(task))moving.put(item.media,item);
                StorageAccess storage=files.storage;
                String destination=key(storage.resolved(storage.fromToken(action.getString("directory"))));
                for(Models.MediaItem row:rows){
                    if(row.hidden)throw new IOException("所选图片的隐藏状态已变化");
                    FileJobs.Item item=moving.get(row.id);
                    if(item!=null&&"SKIPPED".equals(item.status))continue;
                    if(item!=null&&row.uri.equals(item.uri)){
                        files.requireSourceSnapshot(row,item.sourceProof);
                    }else if(!destination.equals(key(storage.resolved(storage.directory(row))))){
                        throw new IOException("汇聚成员已离开目标目录，请重新核对");
                    }
                }
                checked=true;
            }catch(Exception error){
                failure=error;
                throw error;
            }
        }
    }

    static int finish(Context context,String post)throws Exception{
        JSONObject action=new JSONObject(post);
        checkBatchAction(action);
        if(!"CONVERGE_STACK".equals(action.getString("action")))throw new IOException("未知文件任务后置操作");
        List<Long> ids=members(action);
        long primary=action.optLong("primaryId");
        if(primary>0)requirePrimary(new FileOperations(context),action);
        StorageAccess storage=new StorageAccess(context);
        String destination=key(storage.resolved(storage.fromToken(action.getString("directory"))));
        StackRepository repository=new StackRepository(AppDatabase.get(context));
        repository.reconcile();
        List<Models.MediaItem> ready=new ArrayList<>();
        for(Models.MediaItem row:repository.selected(ids,null)){
            if(row.hidden)continue;
            try{
                if(destination.equals(key(storage.resolved(storage.directory(row)))))ready.add(row);
            }catch(IOException|SecurityException inaccessible){
                // This member is no longer in an accessible target directory.
            }
        }
        List<Long> readyIds=ready.stream().map(m->m.id).collect(java.util.stream.Collectors.toList());
        if(primary>0&&!readyIds.contains(primary))throw new IOException("目标目录中的主图不可用，请核对后重试");
        if(action.has("batchUnit")){
            if(ready.size()!=ids.size())throw new IOException("批次尚有未移动的成员，暂不堆叠");
            requireAppendMembers(action,ready,true);
            BatchStore.requireClosure(AppDatabase.get(context).getReadableDatabase(),ready,0);
        }
        if(ready.size()<2)return 0;
        long leader=action.optLong("similarLeader");
        long stack;
        // Group and cover are one gallery transaction. A crash before the task receipt
        // is written can safely replay the same group and primary.
        var sql=AppDatabase.get(context).getWritableDatabase();
        sql.beginTransactionNonExclusive();
        try{
            if(action.optBoolean("shuffleSelection")||action.optBoolean("selectionOnly")){
                if(readyIds.size()!=ids.size())throw BatchStore.changed();
                var target=repository.previewMerge(readyIds,null);
                if(target.membership().size()!=readyIds.size())throw ShuffleGrant.incomplete();
            }
            stack=leader>0?repository.groupSimilar(readyIds,leader):repository.group(readyIds,null);
            // The anchor in a quick batch determines only the destination directory.
            if(primary>0&&!action.has("batchUnit"))repository.covers(Map.of(stack,primary),null);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        StackRepository.changed(context);
        return repository.groups(List.of(stack),null).get(0).images().size();
    }

    static String key(StorageAccess.Ref dir)throws IOException{
        if(dir.file!=null)return dir.file.getCanonicalPath();
        return dir.uri.getAuthority()+"/"+DocumentsContract.getDocumentId(dir.uri);
    }

    static String label(StorageAccess.Ref dir){
        if(dir.file!=null)return dir.file.getName().isEmpty()?dir.file.getPath():dir.file.getName();
        String name=DocumentsContract.getDocumentId(dir.uri);
        int split=Math.max(name.lastIndexOf('/'),name.lastIndexOf(':'));
        return split+1<name.length()?name.substring(split+1):name;
    }

    private StackConvergeCoordinator(){}
}
