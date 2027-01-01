package com.animeshelf.app;

import android.database.DatabaseUtils;
import org.json.*;
import java.io.IOException;
import java.util.*;
import static com.animeshelf.app.BatchStore.*;

/** One bounded, explicit slice of the frozen scope. Never a synthetic SimilarReview.Group. */
final class BatchPlan {
    static final String EXACT="EXACT_BYTES";
    final JSONObject doc;
    final Map<Long,JSONObject> members=new LinkedHashMap<>();
    final List<JSONObject> units=new ArrayList<>();
    final List<Long> survivors=new ArrayList<>();
    int trash,stacks,moves;
    long target;
    final long appendCover;
    BatchPlan(JSONObject doc)throws Exception{
        // Never reinterpret historical visual choices as approval to recycle.
        check(doc.optBoolean("quick")&&doc.optBoolean("stack")&& !doc.has("manualUnit")
                && !doc.has("offers")&& !doc.has("keepAll")&& !doc.has("manual")
                && (!doc.has("excluded")||doc.getJSONArray("excluded").length()==0));
        this.doc=doc;
        appendCover=doc.optLong("appendCover");
        JSONArray images=doc.getJSONArray("images");
        check(images.length()>=2&&images.length()<=999);
        for(int i=0;i<images.length();i++){
            JSONObject m=images.getJSONObject(i);
            check(members.put(m.getLong("id"),m)==null);
        }
        calculate();
    }
    // Only the exact subset approved in QuickStack can request a new merge.
    static BatchPlan inspect(BatchStore store,Group group,Batch batch,Map<Long,String> copies)throws Exception{
        check(copies!=null&&"RUNNING".equals(batch.state())&&group.batch().equals(batch.id()));
        if(group.count()<2)throw new IOException("仅命中 1 张，保留原件");
        List<Long> list=store.members(group);
        store.checkScope(group,list);
        if(store.jobs.busy(list,store.epoch))throw new IOException("成员已有文件任务");
        var rows=MediaMetadataMerger.ordinaryRows(store.db,list);
        check(rows.size()==list.size());
        rows.sort(Comparator.comparingLong(m->m.id));
        FileOperations files=new FileOperations(store.context);
        JSONObject doc=new JSONObject().put("merge",!copies.isEmpty()).put("stack",true).put("quick",true)
                .put("scopeGeneration",StackScopeState.capture(store.sql).generation());
        long cover=StackRepository.appendTarget(store.sql,rows);
        if(cover>0)doc.put("appendCover",cover);
        JSONArray images=new JSONArray();doc.put("images",images);
        Set<String> owners=new HashSet<>();
        long metadataSize=0;
        for(var m:rows){
            cancelPoint();
            var dir=files.storage.requireOrdinaryLocation(files.storage.directory(m),"存储位置不可用");
            var file=files.directories.get(dir).named(m.name);
            check(file!=null&&file.size()==m.size&&m.size>0);
            if(dir.file!=null&&(!dir.file.canWrite()||file.file!=null&&!file.file.canRead()))throw new IOException("文件或目录权限不足");
            JSONObject snap=files.sourceSnapshot(m);
            String identity=snap.has("owner")&&!snap.optString("identity").startsWith("null|")?
                    snap.getString("owner"):file.token();
            if(!owners.add(identity))throw new IOException("同一物理文件存在多个记录");
            String directory=StackConvergeCoordinator.key(dir);
            JSONObject data=new JSONObject().put("id",m.id).put("name",m.name).put("uri",m.uri)
                    .put("path",m.path).put("dir",directory).put("token",dir.token())
                    .put("identity",identity).put("snapshot",snap).put("size",m.size)
                    .put("modified",m.dateModified).put("oldStack",m.stackId);
            images.put(data);
            if(copies.containsKey(m.id)){
                var ref=MediaMetadataMerger.checkXmp(files,m);
                if(ref!=null) {
                    var state=files.fileState(ref);
                    data.put("xmpOwner",state.optString("owner",ref.token()));
                }
                if(ref!=null){
                    metadataSize+=ref.size();
                    if(ref.size()>MergeArchive.MAX_BYTES||metadataSize>4L*1024*1024)
                        throw new IOException("原始附件过大，请分段处理");
                }
                JSONObject annotations=MergeArchive.annotations(store.sql,m.id);
                metadataSize+=annotations.toString().length()*3L;
                if(metadataSize>4L*1024*1024)throw new IOException("单组标注超出预算，请分段选择");
                data.put("meta",MergeArchive.hash(annotations.toString())).put("xmp",ref==null?"":files.digest(ref));
                String sha=files.proof(file).getString("sha256");
                FileOperations.compareProof(snap,files.sourceSnapshot(m));
                data.put("sha",sha);
                check(sha.equalsIgnoreCase(copies.get(m.id)));
            }
        }
        return new BatchPlan(doc);
    }

    void checkMembership(BatchStore store,List<Models.MediaItem> rows)throws Exception{
        for(var row:rows)check(row.stackId==members.get(row.id).getLong("oldStack"));
        long existing=StackRepository.singleStack(rows);
        if(appendCover>0){
            check(existing>0&&StackRepository.appendCover(store.sql,existing)==appendCover);
        }
    }
    void preflight(BatchStore store,Group group)throws Exception{
        check(members.keySet().equals(new LinkedHashSet<>(store.members(group))));
        store.checkScope(group,members.keySet());
        check(!store.jobs.busy(members.keySet(),store.epoch));
        var rows=MediaMetadataMerger.ordinaryRows(store.db,new ArrayList<>(members.keySet()));
        check(rows.size()==members.size());
        checkMembership(store,rows);
        Map<Long,Models.MediaItem> byId=new HashMap<>();
        for(var m:rows)byId.put(m.id,m);
        for(JSONObject unit:units){
            List<Models.MediaItem> picked=new ArrayList<>();
            for(long id:ids(unit.getJSONArray("ids")))picked.add(byId.get(id));
            requireClosure(store.sql,picked,unit.getLong("keep"));
        }
        if(stacks>0||appendCover>0)requireClosure(store.sql,rows,0);
        if(moves>0){
            StorageAccess storage=new StorageAccess(store.context);
            StackConvergeCoordinator.writable(storage,storage.fromToken(members.get(target).getString("token")));
        }
        if(DatabaseUtils.longForQuery(store.sql,"SELECT EXISTS(SELECT 1 FROM review_resource r "
                +"JOIN review_claim c ON c.resource=r.resource WHERE r.batch=? AND r.leader=? "
                +"AND (c.batch<>r.batch OR c.leader<>r.leader))",new String[]{group.batch(),""+group.leader()})!=0)
            throw new IOException("另一批次占用文件或 XMP");
    }
    Set<String> resources()throws Exception{
        Set<String> keys=new HashSet<>();
        for(var m:members.values()){
            keys.add("media:"+m.getLong("id"));
            if(!keys.add("file:"+m.getString("identity")))throw new IOException("媒体文件别名冲突");
            if(m.has("xmpOwner")&&!keys.add("file:"+m.getString("xmpOwner")))throw new IOException("附件别名冲突");
            String name=m.getString("name");int dot=name.lastIndexOf('.');
            String key=m.getString("dir")+"/"+(dot>0?name.substring(0,dot):name).toLowerCase(Locale.ROOT);
            if(!keys.add("xmp:"+key))throw new IOException("多张图片可能共享 XMP");
            if(m.getLong("oldStack")>0)keys.add("stack:"+m.getLong("oldStack"));
        }
        return keys;
    }
    private long oldest(List<Long> list){
        return list.stream().min(Comparator.<Long>comparingLong(id->{
            long time=members.get(id).optLong("modified");
            return time>0?time:Long.MAX_VALUE;
        }).thenComparingLong(Long::longValue)).orElseThrow();
    }
    private void calculate()throws Exception{
        Map<String,List<Long>> copies=new LinkedHashMap<>();
        if(doc.getBoolean("merge")){
            for(var entry:members.entrySet()){
                if(!entry.getValue().has("sha"))continue;
                String hash=entry.getValue().getString("sha");
                check(MediaMetadataMerger.isValidSha256(hash));
                copies.computeIfAbsent(hash,k->new ArrayList<>()).add(entry.getKey());
            }
        }
        Set<Long> donors=new HashSet<>();
        for(List<Long> group:copies.values()){
            if(group.size()<2)continue;
            long keep=oldest(group);
            if(appendCover>0)for(long id:group){
                if(members.get(id).getLong("oldStack")>0){keep=id;break;}
            }
            units.add(new JSONObject().put("ids",new JSONArray(group)).put("keep",keep)
                    .put("reason","文件内容完全相同").put("mode",EXACT).put("explicit",false));
            for(long id:group)if(id!=keep){
                if(appendCover>0)check(members.get(id).optLong("oldStack")==0);
                donors.add(id);
            }
        }
        trash=donors.size();
        for(long id:members.keySet())if(!donors.contains(id))survivors.add(id);
        if(survivors.size()>1&&(appendCover==0||survivors.stream().anyMatch(id->members.get(id).optLong("oldStack")==0))){
            stacks=1;
            target=appendCover==0?oldest(survivors):appendCover;
            if(!members.containsKey(target))throw new IOException("请选中原堆叠全部成员再补入");
            String directory=members.get(target).getString("dir");
            for(long id:survivors)if(!directory.equals(members.get(id).getString("dir"))){
                if(members.get(id).optLong("oldStack")!=0)
                    throw new IOException("已有堆叠的目录不一致，已保留全部原图");
                moves++;
            }
        }
    }
}
