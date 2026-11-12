package com.animeshelf.app;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.File;
import java.io.IOException;
import java.util.*;
import org.json.JSONObject;

/** Durable user requests live separately from library backups and physical transfer journals. */
final class FileJobs extends SQLiteOpenHelper {
    private static FileJobs instance;
    boolean interruptionNoticeShown;
    final Context context;final Map<String,TaskUi.Progress> active=new HashMap<>();
    static synchronized FileJobs get(Context c){if(instance==null)instance=new FileJobs(c.getApplicationContext());return instance;}
    FileJobs(Context c){super(c,"file_tasks.db",null,2);context=c.getApplicationContext();setWriteAheadLoggingEnabled(true);}
    @Override public void onConfigure(SQLiteDatabase db){db.setForeignKeyConstraintsEnabled(true);}
    @Override public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE tasks(id TEXT PRIMARY KEY,operation TEXT NOT NULL,status TEXT NOT NULL,epoch INTEGER NOT NULL,created INTEGER NOT NULL,updated INTEGER NOT NULL,cancelled INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE items(id TEXT PRIMARY KEY,task_id TEXT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,position INTEGER NOT NULL,media_id INTEGER NOT NULL,source_uri TEXT,source_name TEXT,source_path TEXT,target_dir TEXT,target_name TEXT,status TEXT NOT NULL,error TEXT NOT NULL DEFAULT '')");
        db.execSQL("CREATE INDEX task_items ON items(task_id,position)");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int old,int next){
        if(old!=1||next!=2)throw new IllegalStateException("不支持的任务数据库版本");
        db.execSQL("ALTER TABLE items ADD COLUMN source_path TEXT");
    }
    static long epoch(Context c){return c.getSharedPreferences("fileTasks",0).getLong("epoch",0);}
    static void invalidateLibrary(Context c){if(!c.getSharedPreferences("fileTasks",0).edit().putLong("epoch",epoch(c)+1).commit())throw new IllegalStateException("无法保存任务隔离状态，尚未替换图库");}
    static String label(String operation){switch(operation){case "COPY":return "复制文件";case "MOVE":return "移动文件";case "RENAME":return "批量重命名";case "TRASH":return "移入回收站";case "RESTORE":return "恢复文件";case "PURGE":return "永久删除";default:return operation;}}
    static final class Item {String id,uri,name,sourcePath,dir,target,status,error;long media;}
    static final class Summary {String id,operation,status;int total,done,failed;long updated,epoch;}
    String create(String operation,List<Long> ids,StorageAccess.Ref destination)throws Exception{
        return create(operation,ids,destination,UUID.randomUUID().toString());
    }
    String create(String operation,List<Long> ids,StorageAccess.Ref destination,String request)throws Exception{
        List<Item> items=new ArrayList<>();AppDatabase db=AppDatabase.get(context);
        for(long id:new LinkedHashSet<>(ids)){Models.MediaItem m=db.getMedia(id);if(m==null)throw new IOException("选择中的图片记录已变化，请重新选择");Item i=new Item();i.media=id;i.uri=m.uri;i.name=m.name;i.sourcePath=m.path;i.target=m.name;i.dir=destination==null?"":destination.token();items.add(i);}
        return create(operation,items,request);
    }
    String createRename(RenamePlan plan)throws Exception{
        List<Item> items=new ArrayList<>();for(RenamePlan.Entry entry:plan.entries){Item i=new Item();i.media=entry.id;i.uri=entry.uri;i.name=entry.before;i.sourcePath=entry.path;i.target=entry.after;i.dir=entry.directory.token();i.status=entry.changed?"PENDING":"DONE";items.add(i);}return create("RENAME",items,UUID.randomUUID().toString());
    }
    private String create(String operation,List<Item> items,String task)throws Exception{
        if(!Arrays.asList("COPY","MOVE","RENAME","TRASH","RESTORE","PURGE").contains(operation)||items.isEmpty())throw new IOException("文件任务参数无效");
        if(task==null||!task.matches("[0-9a-f-]{36}"))throw new IOException("任务编号无效");SQLiteDatabase sql=getWritableDatabase();sql.beginTransaction();
        try{
            try(Cursor c=sql.rawQuery("SELECT 1 FROM tasks WHERE id=?",new String[]{task})){if(c.moveToFirst()){sql.setTransactionSuccessful();return task;}}
            long now=System.currentTimeMillis();ContentValues v=new ContentValues();v.put("id",task);v.put("operation",operation);v.put("status","PENDING");v.put("epoch",epoch(context));v.put("created",now);v.put("updated",now);sql.insertOrThrow("tasks",null,v);
            int position=0;for(Item i:items){v=new ContentValues();v.put("id",UUID.randomUUID().toString());v.put("task_id",task);v.put("position",position++);v.put("media_id",i.media);v.put("source_uri",i.uri);v.put("source_name",i.name);v.put("source_path",i.sourcePath);v.put("target_dir",i.dir);v.put("target_name",i.target);v.put("status",i.status==null?"PENDING":i.status);sql.insertOrThrow("items",null,v);}
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}return task;
    }
    List<Item> items(String task){return items(task,false,0,Integer.MAX_VALUE);}
    List<Item> items(String task,boolean incomplete,int offset,int limit){
        List<Item> result=new ArrayList<>();
        String where="SELECT id,media_id,source_uri,source_name,target_dir,target_name,status,error,source_path FROM items WHERE task_id=?"
                +(incomplete?" AND status<>'DONE'":"")+" ORDER BY position";
        try(Cursor c=getReadableDatabase().rawQuery(where+" LIMIT ? OFFSET ?",new String[]{task,""+limit,""+Math.max(0,offset)})){
            while(c.moveToNext()){
                long id=c.getLong(1);
                Item item=new Item();
                item.id=c.getString(0);item.media=id;item.uri=c.getString(2);item.name=c.getString(3);
                item.dir=c.getString(4);item.target=c.getString(5);item.status=c.getString(6);item.error=c.getString(7);item.sourcePath=c.getString(8);
                result.add(item);
            }
        }
        return result;
    }
    List<Item> visibleItems(String task,boolean incomplete,int offset,int limit){return items(task,incomplete,offset,limit);}
    List<Summary> list(){return list(false,0,100);}
    synchronized int interruptedCount(){
        int count=0;
        try(Cursor rows=getReadableDatabase().rawQuery(
                "SELECT id FROM tasks WHERE epoch=? AND status IN('PENDING','RUNNING')",
                new String[]{Long.toString(epoch(context))})){
            while(rows.moveToNext())if(!active.containsKey(rows.getString(0)))count++;
        }
        return count;
    }
    int countLogs(boolean unfinished){
        try(Cursor c=getReadableDatabase().rawQuery("SELECT COUNT(*) FROM tasks WHERE operation IN('COPY','MOVE','RENAME','TRASH','RESTORE','PURGE')"
                +(unfinished?" AND status IN('PENDING','RUNNING','PAUSED','PARTIAL')":""),null)){
            c.moveToFirst();return c.getInt(0);
        }
    }
    List<Summary> list(boolean unfinished,int offset,int limit){
        return summaries("WHERE t.operation IN('COPY','MOVE','RENAME','TRASH','RESTORE','PURGE')"+(unfinished?" AND t.status IN('PENDING','RUNNING','PAUSED','PARTIAL')":""),new String[]{""+limit,""+offset});
    }
    Summary summary(String task){
        List<Summary> rows=summaries("WHERE t.operation IN('COPY','MOVE','RENAME','TRASH','RESTORE','PURGE') AND t.id=?",new String[]{task,"1","0"});
        return rows.isEmpty()?null:rows.get(0);
    }
    private List<Summary> summaries(String filter,String[] args){
        List<Summary> result=new ArrayList<>();
        String sql="SELECT t.id,t.operation,t.status,COUNT(i.id),COALESCE(SUM(i.status='DONE'),0),COALESCE(SUM(i.status='FAILED'),0),t.updated,t.epoch "
                +"FROM tasks t LEFT JOIN items i ON i.task_id=t.id "+filter+" GROUP BY t.id ORDER BY t.updated DESC,t.created DESC,t.id DESC LIMIT ? OFFSET ?";
        try(Cursor c=getReadableDatabase().rawQuery(sql,args)){
            while(c.moveToNext()){
                Summary summary=new Summary();
                summary.id=c.getString(0);summary.operation=c.getString(1);summary.status=c.getString(2);
                summary.total=c.getInt(3);summary.done=c.getInt(4);summary.failed=c.getInt(5);summary.updated=c.getLong(6);summary.epoch=c.getLong(7);
                result.add(summary);
            }
        }
        return result;
    }
    synchronized boolean deleteLog(String task){
        if(active.containsKey(task))return false;
        return getWritableDatabase().delete("tasks","id=?",new String[]{task})==1;
    }
    String sourceLocation(Summary task,Item item){
        if(hasLocation(item.sourcePath))return item.sourcePath;
        String path=localPath(item.uri);
        if(hasLocation(path))return path;
        if(task.epoch==epoch(context)){
            AppDatabase library=AppDatabase.get(context);
            try(Cursor rows=library.getReadableDatabase().rawQuery(
                    "SELECT payload FROM file_journal WHERE media_id=? ORDER BY id DESC",new String[]{Long.toString(item.media)})){
                while(rows.moveToNext()){
                    JSONObject payload=new JSONObject(rows.getString(0));
                    if(!item.id.equals(payload.optString("taskItem")))continue;
                    path=payload.optString("oldPath");
                    if(hasLocation(path))return path;
                    path=localPath(payload.optString("sourceImage"));
                    if(hasLocation(path))return path;
                }
            }catch(org.json.JSONException ignored){}
            Models.MediaItem media=library.getMedia(item.media);
            if(media!=null&&Objects.equals(item.uri,media.uri)&&Objects.equals(item.name,media.name)&&hasLocation(media.path))
                return media.path;
        }
        return hasLocation(item.uri)?item.uri:"记录中没有可用路径";
    }
    static String targetLocation(Item item){
        if(!hasLocation(item.dir)||!hasLocation(item.target))return null;
        String path=localPath(item.dir);
        return hasLocation(path)?new File(path,item.target).getPath():item.dir+" / "+item.target;
    }
    private static boolean hasLocation(String value){return value!=null&&!value.isEmpty();}
    private static String localPath(String token){
        if(!hasLocation(token))return null;
        Uri uri=Uri.parse(token);
        if("file".equals(uri.getScheme()))return uri.getPath();
        if(!FolderRules.STORAGE_PROVIDER.equals(uri.getAuthority()))return null;
        try{
            String document=uri.getPathSegments().contains("document")
                    ?DocumentsContract.getDocumentId(uri):DocumentsContract.getTreeDocumentId(uri);
            int split=document.indexOf(':');
            if(split<1)return null;
            String volume=document.substring(0,split),relative=document.substring(split+1);
            if("home".equalsIgnoreCase(volume))return new File(StoragePaths.root("primary"),"Documents/"+relative).getPath();
            if(!volume.matches("[A-Za-z0-9_-]+"))return null;
            return new File(StoragePaths.root(volume),relative).getPath();
        }catch(IllegalArgumentException ignored){return null;}
    }
    synchronized boolean running(String id){return active.containsKey(id);}
    synchronized void cancel(String id){getWritableDatabase().execSQL("UPDATE tasks SET cancelled=1 WHERE id=?",new Object[]{id});TaskUi.Progress p=active.get(id);if(p!=null)p.cancelled=true;}
    void itemState(String id,String state,String error){getWritableDatabase().execSQL("UPDATE items SET status=?,error=? WHERE id=?",new Object[]{state,error,id});}
    void state(String id,String state){getWritableDatabase().execSQL("UPDATE tasks SET status=?,updated=? WHERE id=?",new Object[]{state,System.currentTimeMillis(),id});}
    void startFailed(String id,String reason){SQLiteDatabase sql=getWritableDatabase();sql.beginTransaction();try{
        sql.execSQL("UPDATE items SET status='FAILED',error=? WHERE task_id=? AND status='PENDING' AND EXISTS(SELECT 1 FROM tasks WHERE id=? AND status='PENDING')",new Object[]{reason,id,id});
        sql.execSQL("UPDATE tasks SET status='PARTIAL',updated=? WHERE id=? AND status='PENDING'",new Object[]{System.currentTimeMillis(),id});sql.setTransactionSuccessful();
    }finally{sql.endTransaction();}}
    boolean completedJournal(Item item,FileOperations files,TaskUi.Progress p)throws Exception{
        boolean found=false;try(Cursor c=AppDatabase.get(context).getReadableDatabase().rawQuery("SELECT status,payload FROM file_journal WHERE media_id=? AND operation IN('COPY','MOVE','RENAME','TRASH','RESTORE','PURGE') ORDER BY id",new String[]{""+item.media})){
            while(c.moveToNext()){JSONObject payload=new JSONObject(c.getString(1));if(!item.id.equals(payload.optString("taskItem")))continue;
                if("COMMITTED".equals(c.getString(0))){
                    files.recoverFor(item.media,p);
                    return true;
                }
                if("COMPLETE".equals(c.getString(0)))return true;if("STAGING".equals(c.getString(0))){found=true;}
            }
        }if(found)files.recoverFor(item.media,p);return false;
    }
    void run(String task,java.util.function.Consumer<String> changed)throws Exception{
        run(task,changed,false);
    }
    void run(String task,java.util.function.Consumer<String> changed,boolean numberConflicts)throws Exception{
        String operation;long taskEpoch;
        TaskUi.Progress p=new TaskUi.Progress(null,null);
        synchronized(this){
            if(active.containsKey(task))return;
            try(Cursor c=getReadableDatabase().rawQuery("SELECT operation,epoch FROM tasks WHERE id=? AND operation IN('COPY','MOVE','RENAME','TRASH','RESTORE','PURGE')",new String[]{task})){
                if(!c.moveToFirst())return;
                operation=c.getString(0);taskEpoch=c.getLong(1);
            }
            active.put(task,p);
        }
        try{
            if(taskEpoch!=epoch(context)){state(task,"LIBRARY_CHANGED");throw new IOException("图库已从备份恢复，旧文件任务已停用，请重新选择图片");}
            getWritableDatabase().execSQL("UPDATE tasks SET cancelled=0 WHERE id=?",new Object[]{task});state(task,"RUNNING");
            List<Item> items=items(task);int position=0;boolean failed=false;
            FileOperations files=new FileOperations(context);
            TrashPurger purger="PURGE".equals(operation)?new TrashPurger(context):null;
            for(Item item:items){position++;if("DONE".equals(item.status))continue;if(p.cancelled)break;
                changed.accept(position+" / "+items.size()+" · "+item.name);itemState(item.id,"RUNNING","");
                try{synchronized(SidecarManager.LOCK){
                    if(taskEpoch!=epoch(context))throw new IOException("图库已更换，旧任务已停用");
                    files.taskItem=item.id;
                    if(!completedJournal(item,files,p)){
                        AppDatabase library=AppDatabase.get(context);
                        Models.MediaItem media=library.getMedia(item.media);
                        if("PURGE".equals(operation)&&media==null&&"RUNNING".equals(item.status)){itemState(item.id,"DONE","");continue;}
                        if(media==null||!Objects.equals(item.uri,media.uri)||!Objects.equals(item.name,media.name))throw new IOException("文件位置或记录已改变，请核对后重新选择");
                        p.check();
                        switch(operation){
                            case "COPY":case "MOVE":case "RENAME":
                                transferItem(files,media,item,operation,numberConflicts,p);
                                break;
                            case "TRASH":files.trash(media,p);break;
                            case "RESTORE":files.restore(media,p);break;
                            case "PURGE":purger.purge(item.media,p);break;
                        }
                    }
                }itemState(item.id,"DONE","");}catch(Exception error){failed=true;itemState(item.id,"FAILED",SidecarManager.message(error));if(p.cancelled)break;}
            }
            state(task,taskEpoch!=epoch(context)?"LIBRARY_CHANGED":p.cancelled?"PAUSED":failed?"PARTIAL":"COMPLETE");
            AppDatabase.get(context).getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='PENDING' WHERE status='WAITING_FILE' AND media_id NOT IN(SELECT media_id FROM file_journal WHERE status IN('STAGING','COMMITTED','PURGING'))");
        }finally{synchronized(this){active.remove(task);}}
    }
    private void transferItem(FileOperations files,Models.MediaItem media,Item item,String operation,
                              boolean numberConflicts,TaskUi.Progress progress)throws Exception{
        StorageAccess.Ref directory=files.storage.fromToken(item.dir);
        boolean move=!"COPY".equals(operation);
        try{
            files.transfer(media,directory,item.target,move,false,progress);
        }catch(FileOperations.TargetConflict conflict){
            if(!numberConflicts||"RENAME".equals(operation)||conflict.getSuppressed().length!=0)throw conflict;
            progress.check();
            String numbered=files.numberedName(directory,item.name);
            getWritableDatabase().execSQL("UPDATE items SET target_name=? WHERE id=?",new Object[]{numbered,item.id});
            files.transfer(media,directory,numbered,move,false,progress);
        }
    }
}
