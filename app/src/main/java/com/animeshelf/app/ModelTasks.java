package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;

/** Durable task history. A retry changes the attempt token, not the task's identity. */
public final class ModelTasks {
    public static final String RECOGNITION="recognition", VISUAL="visual", CHANGED=".AUTO_TAG_CHANGED";
    public static final String IMAGE_SEARCH="image_search", ASSIST="assist", VISUAL_INDEX="visual_index";
    public static final String EXTRA_SOURCE="source";
    private static final String COLUMNS="token,scope,state,done,failed,total,message,id,kind,created,updated,preparing";
    final AppDatabase library;
    public ModelTasks(AppDatabase library){this.library=library;}
    static void install(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS model_tasks(id INTEGER PRIMARY KEY AUTOINCREMENT,kind TEXT NOT NULL,token TEXT NOT NULL UNIQUE,"
                +"scope TEXT NOT NULL,state TEXT NOT NULL,done INTEGER NOT NULL DEFAULT 0,failed INTEGER NOT NULL DEFAULT 0,"
                +"total INTEGER NOT NULL DEFAULT 0,message TEXT NOT NULL DEFAULT '',created INTEGER NOT NULL,updated INTEGER NOT NULL,preparing INTEGER NOT NULL DEFAULT -1)");
        db.execSQL("CREATE INDEX IF NOT EXISTS model_tasks_scope ON model_tasks(kind,scope,id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS model_tasks_recent ON model_tasks(updated DESC,id DESC)");
        if(!hasTable(db,"assist_scan")&&!hasTable(db,"autotag_scan"))return;
        db.beginTransactionNonExclusive();try{
            migrate(db,"assist_scan",RECOGNITION);migrate(db,"autotag_scan",VISUAL);db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    private static boolean hasTable(SQLiteDatabase db,String name){
        try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",new String[]{name})){return c.moveToFirst();}
    }
    private static void migrate(SQLiteDatabase db,String table,String kind){
        if(!hasTable(db,table))return;
        long now=System.currentTimeMillis();
        db.execSQL("INSERT OR IGNORE INTO model_tasks(kind,token,scope,state,done,failed,total,message,created,updated)"
                +" SELECT ?,token,scope,CASE WHEN state='DONE' AND failed>0 THEN 'PARTIAL' WHEN state IN ('RUNNING','PAUSING') THEN 'INTERRUPTED' ELSE state END,"
                +" CASE WHEN total=0 THEN 0 ELSE done END,failed,total,message,?,? FROM "+table,new Object[]{kind,now,now});
        db.execSQL("DROP TABLE "+table);
    }
    private SQLiteDatabase db(){return library.getWritableDatabase();}
    public static boolean unfinished(String state){return !"DONE".equals(state);}
    int count(){try(Cursor c=db().rawQuery("SELECT COUNT(*) FROM model_tasks WHERE state<>'DONE'",null)){c.moveToFirst();return c.getInt(0);}}
    List<AutoTagStore.Scan> list(boolean unfinished,int offset,int limit){
        List<AutoTagStore.Scan> rows=new ArrayList<>();
        try(Cursor c=db().rawQuery("SELECT "+COLUMNS+" FROM model_tasks"+(unfinished?" WHERE state<>'DONE'":"")
                +" ORDER BY (state='DONE'),updated DESC,id DESC LIMIT ? OFFSET ?",new String[]{""+limit,""+offset})){
            while(c.moveToNext())rows.add(new AutoTagStore.Scan(c));
        }return rows;
    }
    AutoTagStore.Scan get(long id){return one("id=?",new String[]{""+id});}
    public AutoTagStore.Scan attempt(String kind,String token){return one("kind=? AND token=?",new String[]{kind,token});}
    public AutoTagStore.Scan latest(String kind){return one("kind=?",new String[]{kind});}
    public AutoTagStore.Scan latest(String kind,String scope){return one("kind=? AND scope=?",new String[]{kind,scope});}
    private AutoTagStore.Scan one(String where,String[] args){
        try(Cursor c=db().rawQuery("SELECT "+COLUMNS+" FROM model_tasks WHERE "+where+" ORDER BY updated DESC,id DESC LIMIT 1",args)){
            return c.moveToFirst()?new AutoTagStore.Scan(c):null;
        }
    }
    public void start(String kind,String token,String scope){
        SQLiteDatabase sql=db();long now=System.currentTimeMillis();sql.beginTransactionNonExclusive();try{
            // Only one model service can run. A leftover active row belongs to an interrupted attempt.
            sql.execSQL("UPDATE model_tasks SET state='INTERRUPTED',message='上次任务已中断，可继续',preparing=-1 WHERE state IN ('RUNNING','PAUSING')");
            AutoTagStore.Scan prior=latest(kind,scope);
            if(prior!=null&&unfinished(prior.state))sql.execSQL("UPDATE model_tasks SET token=?,state='RUNNING',done=0,failed=0,total=0,message='',updated=?,preparing=0 WHERE id=?",
                    new Object[]{token,now,prior.id});
            else sql.execSQL("INSERT INTO model_tasks(kind,token,scope,state,created,updated,preparing) VALUES(?,?,?,'RUNNING',?,?,0)",
                    new Object[]{kind,token,scope,now,now});
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
    public void preparing(String token,int percent){
        db().execSQL("UPDATE model_tasks SET preparing=? WHERE token=? AND state='RUNNING'",new Object[]{percent,token});
    }
    public void note(String token,String message){
        db().execSQL("UPDATE model_tasks SET message=?,updated=? WHERE token=? AND state='RUNNING'",
                new Object[]{message,System.currentTimeMillis(),token});
    }
    public void pause(String token){db().execSQL("UPDATE model_tasks SET state='PAUSING' WHERE token=? AND state='RUNNING'",new Object[]{token});}
    public void progress(String token,int done,int failed,int total){
        db().execSQL("UPDATE model_tasks SET done=?,failed=?,total=?,preparing=-1,updated=? WHERE token=? AND state IN ('RUNNING','PAUSING')",
                new Object[]{done,failed,total,System.currentTimeMillis(),token});
    }
    public void finish(String token,String state,String message){
        db().execSQL("UPDATE model_tasks SET state=?,message=?,preparing=-1,updated=? WHERE token=? AND state IN ('RUNNING','PAUSING')",
                new Object[]{state,message,System.currentTimeMillis(),token});
    }
    boolean delete(AutoTagStore.Scan task,String liveToken){
        return !task.token.equals(liveToken)&&db().delete("model_tasks","id=? AND token=?",new String[]{""+task.id,task.token})==1;
    }
    int deleteCompleted(android.content.Context context){
        Set<String> selections=new HashSet<>();
        SQLiteDatabase sql=db();
        int count;
        sql.beginTransactionNonExclusive();
        try{
            try(Cursor rows=sql.rawQuery("SELECT DISTINCT scope FROM model_tasks WHERE state='DONE' AND kind=? AND scope LIKE '%selection:%'",new String[]{RECOGNITION})){
                while(rows.moveToNext()){
                    String payload=AssistEngine.payload(rows.getString(0));
                    if(payload.startsWith("selection:"))selections.add(payload.substring(10));
                }
            }
            count=sql.delete("model_tasks","state='DONE'",null);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        for(String key:selections)SelectionStore.releaseUnusedModelTask(context,this::usesSelection,key);
        return count;
    }
    boolean usesSelection(String selection){
        String scope="selection:"+selection;
        List<String> args=new ArrayList<>();args.add(RECOGNITION);
        for(AssistEngine engine:AssistEngine.values())args.add(engine.request(scope));
        try(Cursor c=db().rawQuery("SELECT 1 FROM model_tasks WHERE kind=? AND scope IN ("+BulkMetadataEdit.marks(args.size()-1)+") LIMIT 1",args.toArray(new String[0]))){
            return c.moveToFirst();
        }
    }
}
