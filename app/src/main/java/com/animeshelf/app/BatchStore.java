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
        s.execSQL("CREATE TABLE IF NOT EXISTS review_batch(id TEXT PRIMARY KEY,epoch INTEGER,created INTEGER,[query] TEXT,state TEXT,merge_files INTEGER,revision INTEGER DEFAULT 0,rule TEXT,visible INTEGER)");
        String owner="batch TEXT REFERENCES review_batch(id) ON DELETE CASCADE,leader INTEGER,";
        s.execSQL("CREATE TABLE IF NOT EXISTS review_scope("+owner+"media INTEGER,run TEXT,visible INTEGER,PRIMARY KEY(batch,leader,media))");
        s.execSQL("CREATE TABLE IF NOT EXISTS review_group("+owner+"state TEXT DEFAULT 'NEW',revision INTEGER DEFAULT 0,reason TEXT DEFAULT '',"
                +"[plan] TEXT,count INTEGER,visible INTEGER,exact INTEGER DEFAULT 0,offers INTEGER DEFAULT 0,chosen INTEGER DEFAULT 0,trash INTEGER DEFAULT 0,"
                +"stacks INTEGER DEFAULT 0,moves INTEGER DEFAULT 0,PRIMARY KEY(batch,leader))");
        s.execSQL("CREATE INDEX IF NOT EXISTS review_work ON review_group(batch,state,leader)");
        s.execSQL("CREATE TABLE IF NOT EXISTS review_action("+owner+"request TEXT PRIMARY KEY,state TEXT,payload TEXT,detail TEXT,revision INTEGER)");
        s.execSQL("CREATE INDEX IF NOT EXISTS review_result ON review_action(batch,leader,state)");
        s.execSQL("CREATE TABLE IF NOT EXISTS review_claim("+owner+"resource TEXT PRIMARY KEY)");
        s.execSQL("CREATE TABLE IF NOT EXISTS review_resource("+owner+"resource TEXT NOT NULL,PRIMARY KEY(batch,resource))");
        s.execSQL("CREATE INDEX IF NOT EXISTS review_resource_group ON review_resource(batch,leader)");
        s.execSQL("CREATE INDEX IF NOT EXISTS review_claim_owner ON review_claim(batch,leader)");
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
                    new String[]{""+e.getKey()})!=e.getValue())throw new IOException("旧堆叠包含未授权成员，保留全部");
        }
    }
    static String run(SQLiteDatabase db){
        try(Cursor c=db.rawQuery("SELECT "+ImageSearchIndex.SIMILAR_RUN,null)){
            return c.moveToFirst()&&!c.isNull(0)?c.getString(0):"";
        }
    }
    // null selection means the caller explicitly chose all filtered hits. Empty never means all.
    String freeze(LibraryQuery scope,List<Long> selection,Long leader,String expectedRun,boolean merge)throws Exception{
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
            check(!current.isEmpty()&&current.equals(expectedRun)&&epoch==FileJobs.epoch(context));
            sql.execSQL("INSERT INTO review_batch(id,epoch,created,[query],state,merge_files,rule,visible) VALUES(?,?,?,?,'SCAN',?,'{}',?)",
                    new Object[]{batch,epoch,System.currentTimeMillis(),scope.json(),merge?1:0,visibility});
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
            sql.execSQL("INSERT INTO review_scope SELECT ?,g.leader,m.id,g.run,clusters.visible_count FROM "
                    +scope.from(leaders,false)+" WHERE ("+w.where+")"+restrict,args.toArray());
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
    record Batch(String id,String state,boolean merge,int revision,JSONObject rule){}
    Batch get(String batch)throws Exception{
        try(Cursor c=sql.rawQuery("SELECT state,merge_files,revision,rule FROM review_batch WHERE id=? AND epoch=?",new String[]{batch,""+epoch})){
            check(c.moveToFirst()&&epoch==FileJobs.epoch(context));
            return new Batch(batch,c.getString(0),c.getInt(1)!=0,c.getInt(2),new JSONObject(c.getString(3)));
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
        if(g.count>128){
            int limit=get(g.batch).rule.optBoolean("quick")?999:128;
            if(g.count>limit)throw new IOException("单组超过 "+limit+" 张，请分段选择");
        }
        List<Long> ids=new ArrayList<>();
        try(Cursor c=sql.rawQuery("SELECT media FROM review_scope WHERE batch=? AND leader=? ORDER BY media",new String[]{g.batch,""+g.leader})){
            while(c.moveToNext())ids.add(c.getLong(0));
        }
        check(ids.size()==g.count);
        return ids;
    }
    void checkScope(Group g,Collection<Long> ids)throws Exception{
        check(epoch==FileJobs.epoch(context)&&!ids.isEmpty());
        String list=android.text.TextUtils.join(",",ids);
        long valid=DatabaseUtils.longForQuery(sql,"SELECT count(*) FROM review_scope s JOIN similar_image_members p ON p.media_id=s.media AND p.leader=s.leader "
                +"WHERE s.batch=? AND s.leader=? AND s.media IN ("+list+") AND p.run="+ImageSearchIndex.SIMILAR_RUN,new String[]{g.batch,""+g.leader});
        check(valid==ids.size());
    }
    void state(Group g,String state,String reason){
        sql.execSQL("UPDATE review_group SET state=?,reason=? WHERE batch=? AND leader=? AND revision=?",
                new Object[]{state,reason,g.batch,g.leader,g.revision});
    }
    void save(Group g,BatchPlan plan,String state,String reason)throws Exception{
        String json=plan.doc.toString();
        if(json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>700000)throw new IOException("单组数据过多，请分段选择");
        sql.beginTransactionNonExclusive();
        try{
            Batch b=get(g.batch);
            check(b.state.equals("SCAN")||b.state.equals("DRAFT")
                    ||b.state.equals("RUNNING")&&b.rule.optBoolean("quick")&&plan.doc.optBoolean("quick")
                    &&"NEW".equals(g.state)&&"READY".equals(state));
            sql.delete("review_resource","batch=? AND leader=?",new String[]{g.batch,""+g.leader});
            if(state.equals("READY")){
                try(SQLiteStatement add=sql.compileStatement("INSERT OR IGNORE INTO review_resource VALUES(?,?,?)")){
                    add.bindString(1,g.batch);add.bindLong(2,g.leader);
                    for(String key:plan.resources()){
                        add.bindString(3,key);
                        if(add.executeInsert()==-1)throw new IOException("批次内另一个组已使用相同的文件、堆叠或 XMP");
                    }
                }
            }
            sql.execSQL("UPDATE review_group SET state=?,reason=?,[plan]=?,exact=?,offers=?,chosen=?,trash=?,stacks=?,moves=?,revision=revision+1 "
                    +"WHERE batch=? AND leader=? AND revision=?",new Object[]{state,reason,json,plan.exact,plan.offers,plan.chosen,
                    plan.trash,plan.stacks,plan.moves,g.batch,g.leader,g.revision});
            check(DatabaseUtils.longForQuery(sql,"SELECT changes()",null)==1);
            sql.execSQL("UPDATE review_batch SET revision=revision+1 WHERE id=?",new Object[]{g.batch});
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
    // Retrying a blocked group requires a new decision, isolated from the original execution.
    String retryBlocked(String original)throws Exception{
        String next=UUID.randomUUID().toString();
        sql.beginTransactionNonExclusive();
        try{
            check("PARTIAL".equals(get(original).state()));
            sql.execSQL("INSERT INTO review_batch(id,epoch,created,[query],state,merge_files,rule,visible) "
                    +"SELECT ?,epoch,?,[query],'SCAN',merge_files,rule,visible FROM review_batch WHERE id=?",
                    new Object[]{next,System.currentTimeMillis(),original});
            sql.execSQL("INSERT INTO review_scope SELECT ?,s.leader,s.media,s.run,s.visible FROM review_scope s JOIN review_group g "
                    +"ON g.batch=s.batch AND g.leader=s.leader WHERE s.batch=? AND g.state='BLOCKED'",new Object[]{next,original});
            check(DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM review_scope WHERE batch=?",new String[]{next})>0);
            sql.execSQL("INSERT INTO review_group(batch,leader,count,visible) SELECT batch,leader,count(*),max(visible) FROM review_scope WHERE batch=? GROUP BY leader",new Object[]{next});
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        return next;
    }
    void release(Group g){
        sql.delete("review_claim","batch=? AND leader=?",new String[]{g.batch,""+g.leader});
    }
    void claim(Group g,BatchPlan plan)throws Exception{
        sql.beginTransactionNonExclusive();
        try{
            check(get(g.batch).state.equals("RUNNING"));
            check(group(g.batch,g.leader).revision==g.revision);
            for(String key:plan.resources()){
                sql.execSQL("INSERT OR IGNORE INTO review_claim VALUES(?,?,?)",new Object[]{g.batch,g.leader,key});
                if(DatabaseUtils.longForQuery(sql,"SELECT 1 FROM review_claim WHERE resource=? AND batch=? AND leader=? UNION ALL SELECT 0 LIMIT 1",
                        new String[]{key,g.batch,""+g.leader})!=1)throw new IOException("资源已由其他批次占用");
            }
            state(g,"CLAIMED","已认领");
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
    void confirm(Batch b)throws Exception{
        sql.beginTransactionNonExclusive();
        try{
            check(epoch==FileJobs.epoch(context)&&"DRAFT".equals(b.state));
            sql.execSQL("UPDATE review_batch SET state='RUNNING' WHERE id=? AND revision=? AND state='DRAFT' AND epoch=?",new Object[]{b.id,b.revision,epoch});
            check(DatabaseUtils.longForQuery(sql,"SELECT changes()",null)==1);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
}
