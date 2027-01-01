package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.util.*;

import static com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision;

/** Library-local work. Only MergeArchive tables are portable. */
final class BatchStore {
    // Only the foreground quick workflow may issue or resume file requests.
    static final String QUICK_RULE="{\"quick\":true}";
    final Context context;
    final AppDatabase db;
    final SQLiteDatabase sql;
    final FileJobs jobs;
    final long epoch;

    BatchStore(Context c){
        context=c.getApplicationContext();
        db=AppDatabase.get(context);
        sql=db.getWritableDatabase();
        jobs=FileJobs.get(context);
        epoch=FileJobs.epoch(context);
    }
    static void install(SQLiteDatabase s){
        MergeArchive.install(s);
        s.execSQL("CREATE TABLE IF NOT EXISTS review_batch(id TEXT PRIMARY KEY,epoch INTEGER,created INTEGER,state TEXT,revision INTEGER DEFAULT 0,rule TEXT)");
        String owner="batch TEXT REFERENCES review_batch(id) ON DELETE CASCADE,leader INTEGER,";
        s.execSQL("CREATE TABLE IF NOT EXISTS review_scope("+owner+"media INTEGER,run TEXT,visible INTEGER,proof TEXT,PRIMARY KEY(batch,leader,media))");
        s.execSQL("CREATE TABLE IF NOT EXISTS review_group("+owner+"state TEXT DEFAULT 'NEW',revision INTEGER DEFAULT 0,reason TEXT DEFAULT '',"
                +"[plan] TEXT,count INTEGER,visible INTEGER,trash INTEGER DEFAULT 0,moves INTEGER DEFAULT 0,PRIMARY KEY(batch,leader))");
        s.execSQL("CREATE INDEX IF NOT EXISTS review_work ON review_group(batch,state,leader)");
        s.execSQL("CREATE TABLE IF NOT EXISTS review_action("+owner+"request TEXT PRIMARY KEY,state TEXT,payload TEXT,detail TEXT,revision INTEGER)");
        s.execSQL("CREATE INDEX IF NOT EXISTS review_result ON review_action(batch,leader,state)");
        s.execSQL("CREATE TABLE IF NOT EXISTS review_claim("+owner+"resource TEXT PRIMARY KEY)");
        s.execSQL("CREATE TABLE IF NOT EXISTS review_resource("+owner+"resource TEXT NOT NULL,PRIMARY KEY(batch,resource))");
        s.execSQL("CREATE INDEX IF NOT EXISTS review_resource_group ON review_resource(batch,leader)");
        s.execSQL("CREATE INDEX IF NOT EXISTS review_claim_owner ON review_claim(batch,leader)");
    }
    // Only disposable review state is compacted. Do not break references to requests
    // held in the separate file-job database, or touch merge receipts and user stacks.
    static void compactIdleSchema(SQLiteDatabase sql){
        if(DatabaseUtils.longForQuery(sql,"SELECT EXISTS(SELECT 1 FROM review_claim)"
                +" OR EXISTS(SELECT 1 FROM review_action WHERE state<>'DONE')"
                +" OR EXISTS(SELECT 1 FROM review_group WHERE state NOT IN ('NEW','SKIP','DONE'))",null)!=0)return;
        for(String table:List.of("review_resource","review_claim","review_action","review_scope","review_group","review_batch"))
            sql.execSQL("DROP TABLE "+table);
        install(sql);
    }

    static List<Long> ids(JSONArray a)throws Exception{
        List<Long> out=new ArrayList<>(a.length());
        for(int i=0;i<a.length();i++)out.add(a.getLong(i));
        return out;
    }
    static IOException changed(){return new IOException("文件、范围或决定已变化，请重新核对");}
    static void check(boolean valid)throws IOException{if(!valid)throw changed();}
    static void cancelPoint()throws IOException{
        if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("已暂停");
    }
    static void requireClosure(SQLiteDatabase sql,List<Models.MediaItem> rows,long keeper)throws IOException{
        Map<Long,Integer> stacks=new HashMap<>();
        long lone=0;
        for(var m:rows)if(m.stackId>0){
            stacks.merge(m.stackId,1,Integer::sum);
            if(m.id==keeper)lone=m.stackId;
        }
        for(var e:stacks.entrySet()){
            if(lone==e.getKey()&&e.getValue()==1)continue;
            if(DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM media_stack_items WHERE stack_id=?",
                    new String[]{""+e.getKey()})!=e.getValue())throw new IOException("原堆叠未完整选中，请清除筛选并选中全部原成员再补入");
        }
    }
    static String run(SQLiteDatabase db){
        try(Cursor c=db.rawQuery("SELECT "+ImageSearchIndex.SIMILAR_RUN,null)){
            return c.moveToFirst()&&!c.isNull(0)?c.getString(0):"";
        }
    }
    // Scope proof is short lived. A matching live index alone cannot prove that a
    // re-indexed record is the one the user originally reviewed.
    private static final String PROOF="printf('%lld:%lld:%d:%d:%lld:%s:%s',e.bytes,e.modified,e.width,e.height,"
            +"m.stack_id,quote(e.digest),e.uri)";
    private static final String INDEX_JOIN=" JOIN image_search_features e ON e.media_id=m.id AND "
            +ImageSearchIndex.MATCH+" AND e.summary IS NOT NULL ";
    static final String FROZEN_JOIN=INDEX_JOIN+"AND s.proof="+PROOF+" ";

    // null selection means the caller explicitly chose all filtered hits. Empty never means all.
    String freeze(LibraryQuery scope,List<Long> selection,Long leader,String expectedRun)throws Exception{
        check(scope.similarClusters()&&(selection==null||!selection.isEmpty()));
        String batch=UUID.randomUUID().toString();
        long visibility=visibilityRevision();
        var w=scope.where(db);
        List<Object> args=new ArrayList<>();
        args.add(batch);args.addAll(w.args);
        String restrict=leader==null?"":" AND g.leader="+leader;
        sql.beginTransactionNonExclusive();
        try{
            String current=run(sql);
            check(!current.isEmpty()&&current.equals(expectedRun)&&epoch==FileJobs.epoch(context)&&ImageScope.current(sql));
            sql.execSQL("INSERT INTO review_batch(id,epoch,created,state,rule) VALUES(?,?,?,'RUNNING',?)",
                    new Object[]{batch,epoch,System.currentTimeMillis(),QUICK_RULE});
            List<Long> leaders=leader==null?new ArrayList<>():List.of(leader);
            if(selection!=null){
                sql.execSQL("CREATE TEMP TABLE IF NOT EXISTS batch_picks(id INTEGER PRIMARY KEY)");
                sql.execSQL("DELETE FROM batch_picks");
                try(SQLiteStatement st=sql.compileStatement("INSERT OR IGNORE INTO batch_picks VALUES(?)")){
                    for(long id:selection){cancelPoint();st.bindLong(1,id);st.executeInsert();}
                }
                // Restrict the inner aggregate to the selected groups, but apply picks only
                // to the outer rows. Group filters and pending state still see complete groups.
                if(leader==null){
                    try(Cursor groups=sql.rawQuery("SELECT DISTINCT p.leader FROM batch_picks b "
                            +"CROSS JOIN similar_image_members p ON p.media_id=b.id AND p.run=? LIMIT "
                            +(StackRepository.PAGE+1),new String[]{current})){
                        while(groups.moveToNext())leaders.add(groups.getLong(0));
                    }
                    if(leaders.isEmpty())throw new IOException("所选图片已不在相似组中");
                    // Keep the SQL bounded for full-library selections.
                    if(leaders.size()>StackRepository.PAGE)leaders.clear();
                }
                restrict+=" AND m.id IN (SELECT id FROM batch_picks)";
            }
            boolean upgrade;
            try(Cursor old=sql.rawQuery("SELECT * FROM review_scope LIMIT 0",null)){
                upgrade=old.getColumnIndex("proof")<0;
            }
            if(upgrade)sql.execSQL("ALTER TABLE review_scope ADD COLUMN proof TEXT");
            sql.execSQL("INSERT INTO review_scope(batch,leader,media,run,visible,proof) SELECT ?,g.leader,m.id,g.run,clusters.visible_count,"
                    +PROOF+" FROM "+scope.from(leaders,false)+INDEX_JOIN+" WHERE ("+w.where+") AND NOT "
                    +SimilarIgnoreState.ignored("g.run","g.leader")+restrict,args.toArray());
            if(selection!=null)sql.execSQL("DELETE FROM batch_picks");
            sql.execSQL("INSERT INTO review_group(batch,leader,count,visible) SELECT batch,leader,COUNT(*),MAX(visible) FROM review_scope WHERE batch=? GROUP BY leader",new Object[]{batch});
            if(DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM review_group WHERE batch=?",new String[]{batch})==0)
                throw new IOException("没有命中成员，未创建批次");
            cancelPoint();
            check(visibility==visibilityRevision());
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        return batch;
    }
    record Batch(String id,String state,int revision){}
    Batch get(String batch)throws Exception{
        try(Cursor c=sql.rawQuery("SELECT state,revision FROM review_batch WHERE id=? AND epoch=? AND rule=?",
                new String[]{batch,""+epoch,QUICK_RULE})){
            check(c.moveToFirst()&&epoch==FileJobs.epoch(context));
            return new Batch(batch,c.getString(0),c.getInt(1));
        }
    }
    record Group(String batch,long leader,int revision,String state,String reason,JSONObject plan,int count,int visible){}
    Group group(String batch,long leader)throws Exception{
        try(Cursor c=sql.rawQuery("SELECT revision,state,reason,[plan],count,visible FROM review_group WHERE batch=? AND leader=?",new String[]{batch,""+leader})){
            check(c.moveToFirst());
            return new Group(batch,leader,c.getInt(0),c.getString(1),c.getString(2),
                    c.isNull(3)?new JSONObject():new JSONObject(c.getString(3)),c.getInt(4),c.getInt(5));
        }
    }
    List<Long> members(Group g)throws Exception{
        // File jobs bind the members of a single group in one Android SQLite IN clause.
        if(g.count>999)throw new IOException("单组超过 999 张，请分段选择");
        List<Long> ids=new ArrayList<>();
        try(Cursor c=sql.rawQuery("SELECT media FROM review_scope WHERE batch=? AND leader=? ORDER BY media",new String[]{g.batch,""+g.leader})){
            while(c.moveToNext())ids.add(c.getLong(0));
        }
        check(ids.size()==g.count);
        return ids;
    }
    void checkScope(Group g,Collection<Long> ids)throws Exception{
        if(epoch!=FileJobs.epoch(context))throw new IOException("图库已更换，请重新选择图片");
        // Older decisions still carry the original published definition and run.
        if(ids.isEmpty()||!StackScopeState.current(sql,g.plan().optLong("scopeGeneration",-1)))
            throw new IOException("图片范围或可见性已变化，请重新核对");
        String list=android.text.TextUtils.join(",",ids);
        long valid=DatabaseUtils.longForQuery(sql,"SELECT count(*) FROM review_scope s JOIN similar_image_members p ON p.media_id=s.media AND p.leader=s.leader "
                +"WHERE s.batch=? AND s.leader=? AND s.media IN ("+list+") AND p.run=s.run AND p.run="+ImageSearchIndex.SIMILAR_RUN
                +" AND NOT "+SimilarIgnoreState.ignored("p.run","p.leader"),new String[]{g.batch,""+g.leader});
        if(valid!=ids.size())throw new IOException("相似组已变化或已忽略，请重新核对");
    }
    // Only called before the first mutation. Approved moves and trash operations
    // subsequently change these exact stamps and have their own recovery proofs.
    void checkFrozen(Group g,Collection<Long> selected)throws Exception{
        check(selected.size()==g.count);
        var ids=new ArrayList<>(selected);
        checkScope(g,ids);
        for(int start=0;start<ids.size();start+=StackRepository.PAGE){
            var page=ids.subList(start,Math.min(ids.size(),start+StackRepository.PAGE));
            long count=DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM review_scope s JOIN media m ON m.id=s.media"
                    +FROZEN_JOIN+"WHERE s.batch=? AND s.leader=? AND s.media IN ("+android.text.TextUtils.join(",",page)+")"
                    +" AND m.deleted=0 AND m.offline=0 AND m.is_video=0 AND m.excluded=0"
                    +com.animeshelf.app.hidden.HiddenSql.visibilityClause("m","all")
                    +com.animeshelf.app.hidden.HiddenSql.notPending("m"),new String[]{g.batch,""+g.leader});
            if(count!=page.size())throw new IOException("图片或索引已变化，已跳过此组，请刷新后重试");
        }
    }
    void state(Group g,String state,String reason){
        sql.execSQL("UPDATE review_group SET state=?,reason=? WHERE batch=? AND leader=? AND revision=?",
                new Object[]{state,reason,g.batch,g.leader,g.revision});
    }
    void save(Group g,BatchPlan plan)throws Exception{
        String json=plan.doc.toString();
        if(json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>700000)throw new IOException("单组数据过多，请分段选择");
        sql.beginTransactionNonExclusive();
        try{
            Batch b=get(g.batch);
            check("RUNNING".equals(b.state)&&"NEW".equals(g.state));
            checkFrozen(g,plan.members.keySet());
            List<String> resources=new ArrayList<>(plan.resources());
            for(int start=0;start<resources.size();start+=128){
                int count=Math.min(128,resources.size()-start);
                Object[] args=new Object[count*3];
                for(int i=0;i<count;i++){
                    args[3*i]=g.batch;
                    args[3*i+1]=g.leader;
                    args[3*i+2]=resources.get(start+i);
                }
                sql.execSQL("INSERT OR IGNORE INTO review_resource(batch,leader,resource) VALUES "
                        +String.join(",",Collections.nCopies(count,"(?,?,?)")),args);
                if(DatabaseUtils.longForQuery(sql,"SELECT changes()",null)!=count)
                    throw new IOException("批次内另一个组已使用相同的文件、堆叠或 XMP");
            }
            sql.execSQL("UPDATE review_group SET state='READY',[plan]=?,trash=?,moves=?,revision=revision+1 "
                    +"WHERE batch=? AND leader=? AND revision=? AND state='NEW'",
                    new Object[]{json,plan.trash,plan.moves,g.batch,g.leader,g.revision});
            check(DatabaseUtils.longForQuery(sql,"SELECT changes()",null)==1);
            sql.execSQL("UPDATE review_batch SET revision=revision+1 WHERE id=?",new Object[]{g.batch});
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
    void release(Group g){
        sql.delete("review_claim","batch=? AND leader=?",new String[]{g.batch,""+g.leader});
    }
    void complete(Group g,String reason){
        sql.beginTransactionNonExclusive();
        try{
            state(g,"DONE",reason);
            release(g);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
    void claim(Group g,BatchPlan plan)throws Exception{
        sql.beginTransactionNonExclusive();
        try{
            check(get(g.batch).state.equals("RUNNING"));
            Group saved=group(g.batch,g.leader);
            check(saved.revision==g.revision&&saved.plan.toString().equals(plan.doc.toString()));
            if("READY".equals(saved.state))checkFrozen(saved,plan.members.keySet());
            // Claim all keys in the transaction. Check actual keys, not just their
            // count: a partial replay or a different owner must roll back the group.
            String[] args={g.batch,""+g.leader};
            sql.execSQL("INSERT OR IGNORE INTO review_claim(batch,leader,resource) "
                    +"SELECT batch,leader,resource FROM review_resource WHERE batch=? AND leader=?",args);
            Set<String> needed=plan.resources();
            try(Cursor c=sql.rawQuery("SELECT resource FROM review_claim WHERE batch=? AND leader=?",args)){
                while(c.moveToNext())check(needed.remove(c.getString(0)));
            }
            if(!needed.isEmpty())throw new IOException("文件、堆叠或 XMP 已变化或被其他批次占用");
            state(g,"CLAIMED","已认领");
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
}
