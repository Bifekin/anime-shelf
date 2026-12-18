package com.animeshelf.app;

import android.database.DatabaseUtils;
import org.json.*;
import java.io.IOException;
import java.util.*;
import static com.animeshelf.app.BatchStore.*;

/** One bounded, explicit slice of the frozen scope. Never a synthetic SimilarReview.Group. */
final class BatchPlan {
    static final String EXACT="EXACT_BYTES", FRAME="USER_CONFIRMED_SAME_FRAME";
    final JSONObject doc;
    final Map<Long,JSONObject> members=new LinkedHashMap<>();
    final List<JSONObject> units=new ArrayList<>();
    final List<Long> survivors=new ArrayList<>();
    int exact,offers,chosen,trash,stacks,moves;
    long target;
    BatchPlan(JSONObject doc)throws Exception{
        this.doc=doc;
        JSONArray images=doc.optJSONArray("images");
        if(images!=null)for(int i=0;i<images.length();i++){
            JSONObject m=images.getJSONObject(i);
            check(members.put(m.getLong("id"),m)==null);
        }
        calculate();
    }
    Set<Long> excluded()throws Exception{
        return new LinkedHashSet<>(ids(doc.getJSONArray("excluded")));
    }
    // Only the exact subset approved in QuickStack can request a new merge.
    static BatchPlan inspect(BatchStore store,Group group,Batch batch,Map<Long,String> copies)throws Exception{
        check(copies!=null&&batch.quick()&&"RUNNING".equals(batch.state())&&group.batch().equals(batch.id()));
        if(group.count()<2)throw new IOException("仅命中 1 张，保留原件");
        List<Long> list=store.members(group);
        store.checkScope(group,list);
        if(store.jobs.busy(list,store.epoch))throw new IOException("成员已有文件任务");
        var rows=MediaMetadataMerger.ordinaryRows(store.db,list);
        check(rows.size()==list.size());
        rows.sort(Comparator.comparingLong(m->m.id));
        FileOperations files=new FileOperations(store.context);
        JSONObject doc=new JSONObject().put("merge",!copies.isEmpty()).put("stack",true)
                .put("quick",true).put("excluded",new JSONArray());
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
                    .put("path",m.path).put("dir",directory).put("label",StackConvergeCoordinator.label(dir))
                    .put("token",dir.token()).put("identity",identity).put("snapshot",snap)
                    .put("width",m.width).put("height",m.height).put("mime",m.mime)
                    .put("size",m.size).put("modified",m.dateModified).put("oldStack",m.stackId);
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
                data.put("meta",MergeArchive.hash(annotations.toString())).put("tags",annotations.getJSONArray("tags"))
                        .put("albums",annotations.getJSONArray("albums")).put("ratings",annotations.getJSONArray("media"))
                        .put("xmp",ref==null?"":files.digest(ref));
                String sha=files.proof(file).getString("sha256");
                FileOperations.compareProof(snap,files.sourceSnapshot(m));
                data.put("sha",sha);
                check(sha.equalsIgnoreCase(copies.get(m.id)));
            }
        }
        return new BatchPlan(doc);
    }
    void preflight(BatchStore store,Group group)throws Exception{
        check(members.keySet().equals(new LinkedHashSet<>(store.members(group))));
        store.checkScope(group,members.keySet());
        check(!store.jobs.busy(members.keySet(),store.epoch));
        var rows=MediaMetadataMerger.ordinaryRows(store.db,new ArrayList<>(members.keySet()));
        check(rows.size()==members.size());
        Map<Long,Models.MediaItem> byId=new HashMap<>();
        for(var m:rows)byId.put(m.id,m);
        for(JSONObject unit:units){
            List<Models.MediaItem> picked=new ArrayList<>();
            for(long id:ids(unit.getJSONArray("ids")))picked.add(byId.get(id));
            requireClosure(store.sql,picked,unit.getLong("keep"));
        }
        if(stacks>0)requireClosure(store.sql,rows,0);
        if(moves>0){
            StorageAccess storage=new StorageAccess(store.context);
            StackConvergeCoordinator.writable(storage,storage.fromToken(members.get(target).getString("token")));
        }
        for(String key:resources()){
            if(DatabaseUtils.longForQuery(store.sql,"SELECT count(*) FROM review_claim WHERE resource=? AND (batch<>? OR leader<>?)",
                    new String[]{key,group.batch(),""+group.leader()})>0)throw new IOException("另一批次占用文件或 XMP");
        }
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
    private void unit(List<Long> list,long keep,String reason,boolean selected)throws Exception{
        check(list.size()>1&&list.contains(keep)&&survivors.containsAll(list));
        String hash=members.get(keep).getString("sha");
        boolean exactBytes=true;
        for(long id:list)if(!hash.equals(members.get(id).getString("sha")))exactBytes=false;
        check(exactBytes||selected);
        if(!exactBytes)chosen++;
        units.add(new JSONObject().put("ids",new JSONArray(list)).put("keep",keep).put("reason",reason)
                .put("mode",exactBytes?EXACT:FRAME).put("explicit",selected));
        for(long id:list)if(id!=keep)survivors.remove(Long.valueOf(id));
        trash+=list.size()-1;
    }
    private long oldest(List<Long> list){
        return list.stream().min(Comparator.<Long>comparingLong(id->{
            long time=members.get(id).optLong("modified");
            return time>0?time:Long.MAX_VALUE;
        }).thenComparingLong(Long::longValue)).orElseThrow();
    }
    private long prefer(List<Long> list){
        if(doc.optBoolean("quick"))return oldest(list);
        return list.stream().max(Comparator.<Long>comparingLong(id->doc.optBoolean("newest")?members.get(id).optLong("modified"):0)
                .thenComparingLong(id->members.get(id).optLong("oldStack")>0?1:0).thenComparingLong(id->-id)).orElseThrow();
    }
    // Decode choices already made in older, confirmed batches. New quick plans never supply these.
    private void confirmedOffers(Map<String,List<Long>> bins,boolean manual)throws Exception{
        JSONArray suggestions=doc.getJSONArray("offers");
        offers=suggestions.length();
        Map<Long,List<Long>> picked=new LinkedHashMap<>();
        Map<Long,String> reasons=new HashMap<>();
        for(int i=0;i<suggestions.length();i++){
            JSONObject o=suggestions.getJSONObject(i);
            if(!o.optBoolean("selected"))continue;
            check(!manual);
            long k=o.getLong("keep"),d=o.getLong("donor");
            picked.computeIfAbsent(k,h->new ArrayList<>()).add(d);
            reasons.put(k,o.getString("reason"));
        }
        for(var e:picked.entrySet()){
            List<Long> list=new ArrayList<>(bins.remove(members.get(e.getKey()).getString("sha")));
            for(long d:e.getValue())list.addAll(bins.remove(members.get(d).getString("sha")));
            unit(list,e.getKey(),reasons.get(e.getKey()),true);
        }
    }
    private void calculate()throws Exception{
        survivors.addAll(members.keySet());
        boolean quick=doc.optBoolean("quick");
        if(quick)check(!doc.has("manualUnit")&&(!doc.has("offers")||doc.getJSONArray("offers").length()==0));
        if(doc.optBoolean("merge")&&!doc.optBoolean("keepAll")){
            Map<String,List<Long>> bins=new LinkedHashMap<>();
            var manual=doc.optJSONObject("manualUnit");
            Set<Long> taken=Collections.emptySet();
            if(manual!=null){
                List<Long> list=ids(manual.getJSONArray("ids"));
                unit(list,manual.getLong("keep"),manual.getString("reason"),true);
                taken=new HashSet<>(list);
            }
            for(long id:members.keySet())if(!taken.contains(id)&&(!quick||members.get(id).has("sha")))
                bins.computeIfAbsent(members.get(id).getString("sha"),h->new ArrayList<>()).add(id);
            for(var ids:bins.values())if(ids.size()>1)exact++;
            if(!quick)confirmedOffers(bins,manual!=null);
            for(var list:bins.values())if(list.size()>1)unit(list,prefer(list),"文件内容完全相同",false);
        }
        if(doc.optBoolean("stack")&&survivors.size()>1){
            stacks=1;
            Map<String,Integer> counts=new HashMap<>();
            for(long id:survivors)counts.merge(members.get(id).getString("dir"),1,Integer::sum);
            target=doc.optBoolean("quick")?oldest(survivors):survivors.stream().max(Comparator.<Long>comparingInt(id->doc.optBoolean("fewest")?counts.get(members.get(id).optString("dir")):0)
                    .thenComparingLong(id->members.get(id).optLong("modified")).thenComparingLong(id->-id)).orElseThrow();
            moves=survivors.size()-counts.get(members.get(target).getString("dir"));
        }
    }
}
