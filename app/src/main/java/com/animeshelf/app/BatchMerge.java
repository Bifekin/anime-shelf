package com.animeshelf.app;

import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import org.json.JSONObject;
import java.io.IOException;
import java.util.*;

import static com.animeshelf.app.BatchStore.*;

/** Only verified byte-identical copies can enter the batch recycle path. */
final class BatchMerge {
    static void match(FileOperations files,Models.MediaItem m,JSONObject frozen)throws Exception{
        check(m.name.equals(frozen.getString("name"))&&m.uri.equals(frozen.getString("uri"))
                &&Objects.equals(m.path,frozen.optString("path",""))&&m.id==frozen.getLong("id")
                &&m.size==frozen.getLong("size")&&!m.hidden&&!m.offline&&!m.video);
        files.requireSourceSnapshot(m,frozen.getJSONObject("snapshot").toString());
    }

    static void prepare(BatchStore store,Group group,BatchPlan plan,int index,String request)throws Exception{
        JSONObject unit=plan.units.get(index);
        long keep=unit.getLong("keep");
        String mode=unit.getString("mode");
        check(BatchRunner.request(group,index).equals(request));
        List<Long> members=ids(unit.getJSONArray("ids"));
        check(members.contains(keep)&&members.size()>=2&&new HashSet<>(members).size()==members.size());
        check(BatchPlan.EXACT.equals(mode));
        store.checkScope(group,members);
        var rows=MediaMetadataMerger.ordinaryRows(store.db,members);
        check(rows.size()==members.size());
        SQLiteDatabase db=store.sql;
        FileOperations files=new FileOperations(store.context);
        String keeperHash=plan.members.get(keep).getString("sha");
        var archives=new LinkedHashMap<Long,MergeArchive.Source>();
        var owners=new HashSet<String>();
        JSONObject proofs=new JSONObject();
        rows.sort(Comparator.comparingInt(m->m.id==keep?1:0));
        long budget=0;
        for(var m:rows){
            cancelPoint();
            JSONObject frozen=plan.members.get(m.id);
            check(m.stackId==frozen.getLong("oldStack"));
            match(files,m,frozen);
            String sha=frozen.getString("sha");
            check(MediaMetadataMerger.isValidSha256(sha)&&sha.equals(keeperHash));
            MediaMetadataMerger.verifyImage(files,m,owners,sha);
            if(m.id==keep)continue;
            var source=MergeArchive.capture(files,m,frozen);
            budget+=source.xmp().length+source.info().toString().length()*3L;
            if(budget>6L*1024*1024)throw new IOException("单元附件超出预算，原文件已保留");
            archives.put(m.id,source);
            JSONObject proof=new JSONObject(frozen.getJSONObject("snapshot").toString())
                    .put("batchUnit",request).put("dedupMode",mode).put("dedupKeepId",keep)
                    .put("dedupHash",sha).put("keeperHash",keeperHash).put("version",1);
            proofs.put(""+m.id,proof.toString());
        }
        String payload=new JSONObject().put("operation","TRASH").put("epoch",store.epoch)
                .put("unit",unit).put("index",index).put("proofs",proofs).toString();
        check(payload.length()<=400000);
        synchronized(SidecarManager.LOCK){
            cancelPoint();
            check(!store.jobs.busy(members,store.epoch));
            files.directories.clear();
            for(var m:rows){
                match(files,m,plan.members.get(m.id));
                MediaMetadataMerger.checkXmp(files,m,plan.members.get(m.id).getString("xmp"));
            }
            db.beginTransactionNonExclusive();
            try{
                requireClaim(store,group,plan);
                store.checkScope(group,members);
                var fresh=MediaMetadataMerger.ordinaryRows(store.db,members);
                check(fresh.size()==members.size());
                requireClosure(db,fresh,keep);
                for(var m:fresh){
                    var frozen=plan.members.get(m.id);
                    check(m.stackId==frozen.getLong("oldStack")&&m.uri.equals(frozen.getString("uri")));
                    if(!MergeArchive.hash(MergeArchive.annotations(db,m.id).toString()).equals(frozen.getString("meta")))
                        throw new IOException("确认后标注已更改");
                }
                check(DatabaseUtils.longForQuery(db,"SELECT CAST(value AS INTEGER) FROM library_settings WHERE [key]='sync_import'",null)==0);
                db.execSQL("UPDATE library_settings SET value='1' WHERE [key]='sync_import'");
                AssistRecommendationCache.beginBulkTags(db);
                db.execSQL("CREATE TEMP TABLE IF NOT EXISTS merge_members(id INTEGER PRIMARY KEY)");
                db.execSQL("DELETE FROM merge_members");
                for(long id:members)db.execSQL("INSERT INTO merge_members VALUES(?)",new Object[]{id});
                for(var e:archives.entrySet())MergeArchive.save(db,request,keep,e.getKey(),e.getValue());
                MediaMetadataMerger.applyUnion(db,keep);
                db.execSQL("DELETE FROM merge_members");
                AssistRecommendationCache.endBulkTags(db);
                db.execSQL("UPDATE library_settings SET value='0' WHERE [key]='sync_import'");
                for(long donor:archives.keySet())MediaMetadataMerger.requireCoverage(files,donor,keep);
                LibrarySchema.bumpLibraryRevision(db);
                enqueue(db,group,request,payload);
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            MetadataQueue.changed(store.context);
        }
    }
    static void requireClaim(BatchStore s,Group g,BatchPlan p)throws Exception{
        if(!s.get(g.batch()).state().equals("RUNNING"))throw new IOException("请从快速堆叠批次继续任务");
        Group current=s.group(g.batch(),g.leader());
        if(current.revision()!=g.revision()||!current.plan().toString().equals(p.doc.toString()))
            throw new IOException("堆叠决定已变化，请重新核对");
        if(DatabaseUtils.longForQuery(s.sql,"SELECT count(*) FROM review_claim WHERE batch=? AND leader=?",
                new String[]{g.batch(),""+g.leader()})!=p.resources().size())
            throw new IOException("文件或堆叠占用已变化，请重新核对");
    }
    static void enqueue(SQLiteDatabase db,Group g,String request,String payload){
        db.execSQL("INSERT INTO review_action VALUES(?,?,?,'OUTBOX',?,'',?)",new Object[]{g.batch(),g.leader(),request,payload,g.revision()});
    }
    // One immutable decode per request, scoped to the FileOperations of this attempt.
    // Do not memoize any disk identity, digest, eligibility, live owner or receipt.
    record Verification(BatchStore store,String request,String payload,Group group,String rawPlan,
                        BatchPlan plan,int claims,JSONObject proofs,long keeper,Set<Long> ids){}

    private static Verification load(FileOperations files,String request)throws Exception{
        BatchStore s=new BatchStore(files.context);
        try(Cursor c=s.sql.rawQuery("SELECT batch,leader,payload,revision FROM review_action WHERE request=?",
                new String[]{request})){
            if(!c.moveToFirst())throw new IOException("快速堆叠授权已失效，请重新核对");
            Group g=s.group(c.getString(0),c.getLong(1));
            check(c.getInt(3)==g.revision());
            BatchPlan p=new BatchPlan(g.plan());
            String raw=c.getString(2);
            JSONObject payload=new JSONObject(raw);
            int index=payload.getInt("index");
            check(payload.getLong("epoch")==s.epoch&&BatchRunner.request(g,index).equals(request));
            JSONObject unit=p.units.get(index);
            check(unit.toString().equals(payload.getJSONObject("unit").toString()));
            check(BatchPlan.EXACT.equals(unit.getString("mode")));
            return new Verification(s,request,raw,g,g.plan().toString(),p,p.resources().size(),
                    payload.getJSONObject("proofs"),unit.getLong("keep"),new HashSet<>(ids(unit.getJSONArray("ids"))));
        }
    }

    static void verifyTask(FileOperations files,Models.MediaItem donor,JSONObject proof)throws Exception{
        String request=proof.getString("batchUnit");
        check(proof.getInt("version")==1);
        long keep=proof.getLong("dedupKeepId");
        Verification v=files.batchVerification;
        if(v==null||!v.request.equals(request))files.batchVerification=v=load(files,request);
        BatchStore s=v.store;
        Group g=v.group;
        if(!s.get(g.batch()).state().equals("RUNNING"))throw new IOException("请从快速堆叠批次继续任务");
        // Match the exact plan and payload on every donor, including changes made
        // without incrementing the revision. The original worker still owns every key.
        try(var c=s.sql.rawQuery("SELECT a.revision,g.revision,"
                +"(SELECT COUNT(*) FROM review_claim r JOIN review_resource w ON w.resource=r.resource"
                +" AND w.batch=r.batch AND w.leader=r.leader WHERE r.batch=g.batch AND r.leader=g.leader)"
                +" FROM review_action a JOIN review_group g ON g.batch=a.batch AND g.leader=a.leader"
                +" WHERE a.request=? AND a.batch=? AND a.leader=? AND a.state IN ('OUTBOX','QUEUED','RUNNING','FAILED')"
                +" AND a.payload=? AND g.[plan]=?",
                new String[]{request,g.batch(),Long.toString(g.leader()),v.payload,v.rawPlan})){
            if(!c.moveToFirst()||c.getInt(0)!=g.revision()||c.getInt(1)!=g.revision())
                throw new IOException("堆叠决定或文件任务已变化，请重新核对");
            if(c.getInt(2)!=v.claims)throw new IOException("文件或堆叠占用已变化，请重新核对");
        }
        check(v.proofs.getString(""+donor.id).equals(proof.toString())&&keep==v.keeper&&keep!=donor.id&&v.ids.contains(donor.id));
        check(BatchPlan.EXACT.equals(proof.getString("dedupMode"))&&proof.getString("dedupHash").equals(proof.getString("keeperHash")));
        s.checkScope(g,List.of(keep,donor.id));
        var rows=MediaMetadataMerger.ordinaryRows(files.db,List.of(keep,donor.id));
        if(rows.size()!=2)throw new IOException("保留图或副本已不可用，请重新核对");
        rows.sort(Comparator.comparingInt(m->m.id==keep?1:0));
        Set<String> owners=new HashSet<>();
        for(var m:rows){
            var frozen=v.plan.members.get(m.id);
            String hash=frozen.getString("sha");
            try{
                match(files,m,frozen);
                check(m.stackId==0||m.stackId==frozen.getLong("oldStack"));
                check(hash.equals(proof.getString(m.id==keep?"keeperHash":"dedupHash")));
                MediaMetadataMerger.verifyImage(files,m,owners,hash);
            }catch(IOException changed){
                throw new IOException((m.id==keep?"保留图片":"待回收副本")+"已变化或无法读取，请重新核对",changed);
            }
            MediaMetadataMerger.checkXmp(files,m,m.id==keep?null:frozen.getString("xmp"));
            if(m.id!=keep){
                JSONObject receipt=MergeArchive.verified(s.sql,request,keep,m.id);
                check(receipt.getString("sha256").equals(hash));
                if(!receipt.getJSONObject("annotations").toString().equals(MergeArchive.annotations(s.sql,m.id).toString()))
                    throw new IOException("副本标注已变化，请重新核对");
            }
        }
        MediaMetadataMerger.requireCoverage(files,donor.id,keep);
    }
}
