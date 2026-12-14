package com.animeshelf.app;

import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import org.json.JSONObject;
import java.io.IOException;
import java.util.*;

import static com.animeshelf.app.BatchStore.*;

/** The only writer of a batch TRASH intent. Exact and explicit visual decisions remain separate. */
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
        check(BatchPlan.EXACT.equals(mode)||BatchPlan.FRAME.equals(mode)&&unit.getBoolean("explicit"));
        store.checkScope(group,members);
        var rows=MediaMetadataMerger.ordinaryRows(store.db,members);
        check(rows.size()==members.size());
        Set<Long> excluded=plan.excluded();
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
            check(MediaMetadataMerger.isValidSha256(sha)&&(!BatchPlan.EXACT.equals(mode)||sha.equals(keeperHash)));
            MediaMetadataMerger.verifyImage(files,m,owners,sha,null);
            if(m.id==keep)continue;
            var source=MergeArchive.capture(files,m,frozen,excluded);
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
                var ref=MediaMetadataMerger.checkXmp(files,m);
                check(plan.members.get(m.id).getString("xmp").equals(ref==null?"":files.digest(ref)));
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
                if(BuildConfig.AUTO_TAG)AssistRecommendationCache.beginBulkTags(db);
                db.execSQL("CREATE TEMP TABLE IF NOT EXISTS merge_members(id INTEGER PRIMARY KEY)");
                db.execSQL("DELETE FROM merge_members");
                for(long id:members)db.execSQL("INSERT INTO merge_members VALUES(?)",new Object[]{id});
                for(var e:archives.entrySet())MergeArchive.save(db,request,keep,e.getKey(),e.getValue());
                MediaMetadataMerger.applyUnion(db,keep,excluded);
                db.execSQL("DELETE FROM merge_members");
                if(BuildConfig.AUTO_TAG)AssistRecommendationCache.endBulkTags(db);
                db.execSQL("UPDATE library_settings SET value='0' WHERE [key]='sync_import'");
                for(long donor:archives.keySet())MediaMetadataMerger.requireCoverage(files,donor,keep,excluded);
                LibrarySchema.bumpLibraryRevision(db);
                enqueue(db,group,request,payload);
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            MetadataQueue.changed(store.context);
        }
    }
    static void requireClaim(BatchStore s,Group g,BatchPlan p)throws Exception{
        check(s.get(g.batch()).state().equals("RUNNING"));
        Group current=s.group(g.batch(),g.leader());
        check(current.revision()==g.revision()&&current.plan().toString().equals(p.doc.toString()));
        check(DatabaseUtils.longForQuery(s.sql,"SELECT count(*) FROM review_claim WHERE batch=? AND leader=?",
                new String[]{g.batch(),""+g.leader()})==p.resources().size());
    }
    static void enqueue(SQLiteDatabase db,Group g,String request,String payload){
        db.execSQL("INSERT INTO review_action VALUES(?,?,?,'OUTBOX',?,'',?)",new Object[]{g.batch(),g.leader(),request,payload,g.revision()});
    }
    static void verifyTask(FileOperations files,Models.MediaItem donor,JSONObject proof)throws Exception{
        String request=proof.getString("batchUnit");
        check(proof.getInt("version")==1);
        long keep=proof.getLong("dedupKeepId");
        BatchStore s=new BatchStore(files.context);
        try(Cursor c=s.sql.rawQuery("SELECT batch,leader,payload,revision FROM review_action WHERE request=? AND state IN ('OUTBOX','QUEUED','RUNNING','FAILED')",
                new String[]{request})){
            check(c.moveToFirst());
            Group g=s.group(c.getString(0),c.getLong(1));
            check(c.getInt(3)==g.revision());
            BatchPlan p=new BatchPlan(g.plan());
            requireClaim(s,g,p);
            JSONObject payload=new JSONObject(c.getString(2));
            check(payload.getLong("epoch")==s.epoch&&payload.getJSONObject("proofs").getString(""+donor.id).equals(proof.toString()));
            check(BatchRunner.request(g,payload.getInt("index")).equals(request));
            JSONObject unit=p.units.get(payload.getInt("index"));
            check(unit.toString().equals(payload.getJSONObject("unit").toString()));
            String mode=proof.getString("dedupMode");
            check(mode.equals(unit.getString("mode"))&&keep==unit.getLong("keep")&&keep!=donor.id&&ids(unit.getJSONArray("ids")).contains(donor.id));
            check(BatchPlan.EXACT.equals(mode)?proof.getString("dedupHash").equals(proof.getString("keeperHash")):
                    BatchPlan.FRAME.equals(mode)&&unit.getBoolean("explicit"));
            s.checkScope(g,List.of(keep,donor.id));
            var rows=MediaMetadataMerger.ordinaryRows(files.db,List.of(keep,donor.id));
            check(rows.size()==2);
            rows.sort(Comparator.comparingInt(m->m.id==keep?1:0));
            Set<String> owners=new HashSet<>();
            for(var m:rows){
                var frozen=p.members.get(m.id);
                match(files,m,frozen);
                check(m.stackId==0||m.stackId==frozen.getLong("oldStack"));
                String hash=frozen.getString("sha");
                check(hash.equals(proof.getString(m.id==keep?"keeperHash":"dedupHash")));
                MediaMetadataMerger.verifyImage(files,m,owners,hash,null);
                var ref=MediaMetadataMerger.checkXmp(files,m);
                if(m.id!=keep){
                    check(frozen.getString("xmp").equals(ref==null?"":files.digest(ref)));
                    JSONObject receipt=MergeArchive.verified(s.sql,request,keep,m.id);
                    check(receipt.getString("sha256").equals(hash));
                    check(receipt.getJSONObject("annotations").toString().equals(MergeArchive.annotations(s.sql,m.id).toString()));
                    check(ids(receipt.getJSONArray("archiveOnlyTags")).equals(new ArrayList<>(p.excluded())));
                }
            }
            MediaMetadataMerger.requireCoverage(files,donor.id,keep,p.excluded());
        }
    }
}
