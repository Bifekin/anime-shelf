package com.animeshelf.app;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.File;
import java.io.IOException;
import java.util.*;
import com.animeshelf.app.rename.RenamePlan;
import org.json.JSONObject;

/** Durable user requests live separately from library backups and physical transfer journals. */
public final class FileJobs extends SQLiteOpenHelper {
    public static final int BULK_THRESHOLD=32;
    private static final int VIEW_POSITION_FLUSH_THRESHOLD=256;
    private static final int CREATE_PAGE=240;
    private static final int WORK_PAGE=64;
    private static final int VAULT_PAGE=VaultBatch.SIZE;
    private static final String OPERATIONS="('COPY','MOVE','RENAME','TRASH','RESTORE','PURGE','VAULT_MOVE')";
    private static final List<String> UNFINISHED = List.of("RUNNING", "PENDING");
    private static final List<String> ALL_STATES = List.of("FAILED", "RUNNING", "PENDING", "SKIPPED", "DONE");
    private static final int SCOPE_CHUNK = 320;
    private static FileJobs instance;
    boolean interruptionNoticeShown;
    final Context context;final Map<String,TaskUi.Progress> active=new HashMap<>();
    private final Map<String,Boolean> scheduled=new java.util.concurrent.ConcurrentHashMap<>();
    public static synchronized FileJobs get(Context c){if(instance==null)instance=new FileJobs(c.getApplicationContext());return instance;}
    private static final String DB_NAME="file_tasks.db";
    private static final int DB_VERSION=6;
    FileJobs(Context c){super(c,DB_NAME,null,DB_VERSION);context=c.getApplicationContext();setWriteAheadLoggingEnabled(true);}
    @Override public void onConfigure(SQLiteDatabase db){db.setForeignKeyConstraintsEnabled(true);}
    @Override public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE tasks(id TEXT PRIMARY KEY,operation TEXT NOT NULL,status TEXT NOT NULL,epoch INTEGER NOT NULL,created INTEGER NOT NULL,updated INTEGER NOT NULL,cancelled INTEGER NOT NULL DEFAULT 0,post_action TEXT,post_result TEXT)");
        db.execSQL("CREATE TABLE items(id TEXT PRIMARY KEY,task_id TEXT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,position INTEGER NOT NULL,media_id INTEGER NOT NULL,source_uri TEXT,source_name TEXT,source_path TEXT,source_proof TEXT,target_dir TEXT,target_name TEXT,status TEXT NOT NULL,error TEXT NOT NULL DEFAULT '')");
        db.execSQL("CREATE INDEX task_items ON items(task_id,position)");
        installBindings(db);
        installPages(db);
    }
    @Override public void onUpgrade(SQLiteDatabase db,int old,int next){
        if(old==1)db.execSQL("ALTER TABLE items ADD COLUMN source_path TEXT");
        if(old<3)db.execSQL("ALTER TABLE items ADD COLUMN source_proof TEXT");
        if(old<4){
            db.execSQL("ALTER TABLE tasks ADD COLUMN post_action TEXT");
            db.execSQL("ALTER TABLE tasks ADD COLUMN post_result TEXT");
        }
        if(old<5){
            installBindings(db);
            try(Cursor rows=db.rawQuery("SELECT id,post_action FROM tasks WHERE post_action IS NOT NULL",null)){
                while(rows.moveToNext())try{indexPost(db,rows.getString(0),rows.getString(1));}
                catch(Exception stale){android.util.Log.w("FileJobs","Invalid legacy move plan",stale);}
            }
        }
        if(old<6&&next>=6)installPages(db);
    }

    private static void installPages(SQLiteDatabase db){
        db.execSQL("CREATE INDEX IF NOT EXISTS task_pages ON items(task_id,status,position)");
        // Most writes are pending, successful or naming conflicts. Materialize only the exception
        // so that checking a mixed task never has to read 50,000 error strings during a poll.
        db.execSQL("ALTER TABLE items ADD COLUMN other_failure INTEGER NOT NULL DEFAULT 0");
        db.execSQL("UPDATE items SET other_failure=1 WHERE status='FAILED' AND "
                +TransferConflictResolver.nonConflictSql("error"));
        String other=TransferConflictResolver.nonConflictSql("NEW.error");
        for(String event:List.of("INSERT","UPDATE OF status,error")){
            db.execSQL("CREATE TRIGGER file_failure_"+(event.equals("INSERT")?"insert":"update")
                    +" AFTER "+event+" ON items WHEN NEW.status='FAILED' AND NEW.other_failure<>("+other+")"
                    +" BEGIN UPDATE items SET other_failure=("+other+") WHERE rowid=NEW.rowid; END");
        }
        db.execSQL("CREATE INDEX IF NOT EXISTS other_failures ON items(task_id) WHERE status='FAILED' AND other_failure=1");
    }
    private static void installBindings(SQLiteDatabase sql){
        sql.execSQL("CREATE INDEX IF NOT EXISTS file_item_media ON items(media_id,status,task_id)");
        sql.execSQL("CREATE TABLE task_members(task TEXT REFERENCES tasks(id) ON DELETE CASCADE,media INTEGER,PRIMARY KEY(media,task))");
        sql.execSQL("CREATE TABLE task_bindings(task TEXT PRIMARY KEY REFERENCES tasks(id) ON DELETE CASCADE,payload TEXT NOT NULL,protected INTEGER NOT NULL)");
    }
    private static void indexPost(SQLiteDatabase sql,String task,String post)throws Exception{
        if(post==null)return;
        for(long id:StackConvergeCoordinator.members(new JSONObject(post)))
            sql.execSQL("INSERT OR IGNORE INTO task_members VALUES(?,?)",new Object[]{task,id});
    }
    boolean busy(Collection<Long> ids,long epoch){
        if(ids.isEmpty())return false;
        SQLiteDatabase sql=getReadableDatabase();
        // Both branches require a task. Probe afresh on each large page, never across pages.
        if(ids.size()>=BULK_THRESHOLD&&android.database.DatabaseUtils.longForQuery(
                sql,"SELECT EXISTS(SELECT 1 FROM tasks)",null)==0)return false;
        // Reuse the same bound selection for both task checks in one database snapshot.
        String picked="WITH picked(media) AS (VALUES "
                +String.join(",",java.util.Collections.nCopies(ids.size(),"(?)"))+") ";
        String query=picked+"SELECT 1 FROM items i JOIN tasks t ON t.id=i.task_id WHERE t.epoch="+epoch
                +" AND i.media_id IN (SELECT media FROM picked) AND i.status NOT IN ('DONE','SKIPPED')"
                +" AND t.status IN ('PENDING','RUNNING','PAUSED','PARTIAL')"
                +" UNION ALL SELECT 1 FROM task_members m JOIN tasks t ON t.id=m.task WHERE t.epoch="+epoch
                +" AND m.media IN (SELECT media FROM picked) AND t.post_action IS NOT NULL LIMIT 1";
        try(Cursor c=sql.rawQuery(query,StackRepository.args(ids))){
            return c.moveToFirst();
        }
    }

    // Bind the request and payload in the same transaction as the queue entries.
    String deliver(String request,String payload)throws Exception{
        synchronized(SidecarManager.LOCK){
            JSONObject p=new JSONObject(payload);
            if(p.getLong("epoch")!=epoch(context))throw new IOException("图库已更换");
            String digest=StorageAccess.hash(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            SQLiteDatabase sql=getWritableDatabase();
            sql.beginTransactionNonExclusive();
            try{
                try(Cursor c=sql.rawQuery("SELECT b.payload FROM tasks t LEFT JOIN task_bindings b ON b.task=t.id WHERE t.id=?",new String[]{request})){
                    if(c.moveToFirst()){
                        if(!digest.equals(c.getString(0)))throw new IOException("任务编号已绑定其他文件计划");
                        sql.setTransactionSuccessful();
                        return request;
                    }
                }
                if("TRASH".equals(p.getString("operation"))){
                    Map<Long,String> proofs=new LinkedHashMap<>();
                    JSONObject data=p.getJSONObject("proofs");
                    for(Iterator<String> it=data.keys();it.hasNext();){
                        String id=it.next();
                        proofs.put(Long.parseLong(id),data.getString(id));
                    }
                    create("TRASH",new ArrayList<>(proofs.keySet()),null,request,null,proofs);
                }else if("MOVE".equals(p.getString("operation"))){
                    JSONObject post=p.getJSONObject("post");
                    create("MOVE",BatchStore.ids(p.getJSONArray("moving")),new StorageAccess(context).fromToken(post.getString("directory")),request,post.toString());
                }else throw new IOException("未知批次动作");
                sql.execSQL("INSERT INTO task_bindings VALUES(?,?,1)",new Object[]{request,digest});
                sql.setTransactionSuccessful();
                return request;
            }finally{sql.endTransaction();}
        }
    }
    void acknowledged(String task){
        getWritableDatabase().execSQL("UPDATE task_bindings SET protected=0 WHERE task=?",new Object[]{task});
    }
    public static long epoch(Context c){return AppDatabase.get(c).fileEpoch();}
    static void invalidateLibrary(Context c){
        synchronized(SidecarManager.LOCK){
            var library=AppDatabase.get(c);
            var db=library.getWritableDatabase();
            if(db.inTransaction())throw new IllegalStateException("请在图库事务完成后更新任务世代");
            long next;
            db.beginTransaction();
            try{
                next=library.stageFileEpoch(db);
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            library.publishFileEpoch(next);
        }
    }
    static String label(String operation){switch(operation){case "COPY":return "复制文件";case "MOVE":return "移动文件";case "RENAME":return "批量重命名";case "TRASH":return "移入回收站";case "RESTORE":return "恢复文件";case "PURGE":return "永久删除";case VaultMoveJobs.OPERATION:return "移入保险箱";default:return operation;}}
    static String action(String operation){
        return switch(operation){
            case "TRASH","PURGE" -> "删除";
            case "COPY" -> "复制";
            case "MOVE" -> "移动";
            case "RENAME" -> "重命名";
            case "RESTORE" -> "恢复";
            case VaultMoveJobs.OPERATION -> "移入保险箱";
            default -> "处理";
        };
    }
    static final class Item {String id,uri,name,sourcePath,sourceProof,dir,target,status,error;long media;int position;boolean redacted;Models.MediaItem preview;}
    static final class Summary {
        String id,operation,status,postResult;
        int total,done,failed,skipped,otherFailures;
        int pending(){return Math.max(0,total-done-skipped-failed);}
        int conflicts(){return failed-otherFailures;}
        boolean retryStack(){return postPending&&pending()==0&&failed==0&&"PARTIAL".equals(status);}
        long updated,epoch;
        boolean postPending,batchProtected,batchBusy,batchRevoked;
        boolean allSkipped(){return "COMPLETE".equals(status)&&total>0&&skipped==total;}

        String skippedMessage(){
            if(allSkipped())return "全部跳过 "+skipped+" 项";
            return "完成 "+done+" / "+total+" · 已跳过 "+skipped+(failed>0?" · 失败 "+failed:"");
        }
    }
    static final class BannerState {
        int runningTaskCount;
        int runningDone;
        int runningTotal;
        int fileConflictTaskCount;
        int fileFailedItemCount;
        String firstConflictTaskId;
        int metaConflictCount;
    }
    String create(String operation,List<Long> ids,StorageAccess.Ref destination)throws Exception{
        return create(operation,ids,destination,UUID.randomUUID().toString());
    }
    String create(String operation,List<Long> ids,StorageAccess.Ref destination,String request)throws Exception{
        return create(operation,ids,destination,request,null);
    }
    String createConverge(List<Long> moving,StorageAccess.Ref destination,String post)throws Exception{
        return create("MOVE",moving,destination,UUID.randomUUID().toString(),post);
    }
    String createVerifiedTrash(Map<Long,String> sourceProofs)throws Exception{
        Map<Long,String> proofs=new LinkedHashMap<>(sourceProofs);
        return create("TRASH",new ArrayList<>(proofs.keySet()),null,UUID.randomUUID().toString(),null,proofs);
    }
    private String create(String operation,List<Long> ids,StorageAccess.Ref destination,String request,String post)throws Exception{
        return create(operation,ids,destination,request,post,null);
    }
    private String create(String operation,List<Long> ids,StorageAccess.Ref destination,String request,String post,
                          Map<Long,String> verifiedTrash)throws Exception{
        return create(operation,ids,destination,request,post,verifiedTrash,null);
    }
    String createCopy(List<Long> ids,StorageAccess.Ref destination,Set<Long> confirmedHidden)throws Exception{
        return create("COPY",ids,destination,UUID.randomUUID().toString(),null,null,confirmedHidden);
    }
    private String create(String operation,List<Long> ids,StorageAccess.Ref destination,String request,String post,
                          Map<Long,String> verifiedTrash,Set<Long> confirmedHidden)throws Exception{
        synchronized(SidecarManager.LOCK){
            List<Long> unique=new ArrayList<>(new LinkedHashSet<>(ids));
            List<Item> items=new ArrayList<>(unique.size());FileOperations files=new FileOperations(context);
            String targetDirectory=destination==null?"":destination.token();
            SQLiteDatabase library=files.db.getReadableDatabase();
            for(int offset=0;offset<unique.size();offset+=CREATE_PAGE){
                List<Long> page=unique.subList(offset,Math.min(unique.size(),offset+CREATE_PAGE));
                try(Cursor c=library.rawQuery("SELECT 1 FROM review_claim r WHERE resource IN ("+
                        page.stream().map(id->"'media:"+id+"'").collect(java.util.stream.Collectors.joining(","))+
                        ") AND NOT EXISTS(SELECT 1 FROM review_action a WHERE a.batch=r.batch AND a.leader=r.leader AND a.request=?) LIMIT 1",
                        new String[]{request==null?"":request})){
                    if(c.moveToFirst())throw new IOException("成员已有批次，请先完成或核对批次记录");
                }
            }
            for(int offset=0;offset<unique.size();offset+=CREATE_PAGE){
                List<Long> page=unique.subList(offset,Math.min(offset+CREATE_PAGE,unique.size()));
                Map<Long,Models.MediaItem> indexed=new HashMap<>();
                String[] args=page.stream().map(String::valueOf).toArray(String[]::new);
                for(Models.MediaItem media:files.db.rawMedia("SELECT * FROM media WHERE deleted IN(0,1) AND id IN("+BulkMetadataEdit.marks(page.size())+")",args,false))
                    indexed.put(media.id,media);
                for(long id:page){
                    Models.MediaItem m=indexed.get(id);
                    if(m==null)throw new IOException("选择中的图片记录已变化，请重新选择");
                    if(confirmedHidden!=null&&m.hidden!=confirmedHidden.contains(id))
                        throw new IOException("隐藏状态已变化，请重新选择");
                    Item item=new Item();item.media=id;item.uri=m.uri;item.name=m.name;item.sourcePath=m.path;
                    item.target=m.name;item.dir=targetDirectory;
                    if(verifiedTrash!=null){
                        String proof=verifiedTrash.get(id);
                        if(proof==null||new JSONObject(proof).optLong("dedupKeepId")<=0)
                            throw new IOException("缺少保留图或副本的核对记录");
                        files.requireSourceSnapshot(m,proof);
                        item.sourceProof=proof;
                    }else if(!"PURGE".equals(operation)){
                        try{item.sourceProof=files.sourceSnapshot(m).toString();}
                        catch(Exception inaccessible){
                            if(post!=null)throw inaccessible;
                            item.error=SidecarManager.message(inaccessible);
                        }
                    }
                    items.add(item);
                }
            }
            return create(operation,items,request,post);
        }
    }
    public String createRename(RenamePlan plan)throws Exception{
        List<Item> items=new ArrayList<>();for(RenamePlan.Entry entry:plan.entries){Item i=new Item();i.media=entry.id;i.uri=entry.uri;i.name=entry.before;i.sourcePath=entry.path;i.sourceProof=entry.sourceProof;i.target=entry.after;i.dir=entry.directory.token();i.status=entry.changed?"PENDING":"DONE";items.add(i);}return create("RENAME",items,UUID.randomUUID().toString());
    }
    String createVault(VaultRepository vault,List<VaultRepository.Source> sources)throws Exception{
        String task=UUID.randomUUID().toString();
        List<Item> items=new ArrayList<>();
        for(VaultRepository.Source source:sources){
            if("ORPHAN".equals(source.status))continue;
            Item item=new Item();
            item.dir=vault.id;
            item.sourceProof=VaultMoveJobs.encode(vault,task,items.size(),source);
            items.add(item);
        }
        return create(VaultMoveJobs.OPERATION,items,task);
    }

    String vaultDestination(String task){
        try(Cursor row=getReadableDatabase().rawQuery("SELECT target_dir FROM items WHERE task_id=? LIMIT 1",new String[]{task})){
            return row.moveToFirst()?row.getString(0):null;
        }
    }

    private String create(String operation,List<Item> items,String task)throws Exception{
        return create(operation,items,task,null);
    }
    private String create(String operation,List<Item> items,String task,String post)throws Exception{
        if(!Arrays.asList("COPY","MOVE","RENAME","TRASH","RESTORE","PURGE",VaultMoveJobs.OPERATION).contains(operation)||items.isEmpty())throw new IOException("文件任务参数无效");
        if(task==null||!task.matches("[0-9a-f-]{36}"))throw new IOException("任务编号无效");SQLiteDatabase sql=getWritableDatabase();sql.beginTransaction();
        try{
            try(Cursor c=sql.rawQuery("SELECT 1 FROM tasks WHERE id=?",new String[]{task})){if(c.moveToFirst()){sql.setTransactionSuccessful();return task;}}
            if(post!=null){
                // A second tap with a different primary or numbering option must not race
                // the first move. Include completed moves whose stack is awaiting recovery.
                JSONObject request=new JSONObject(post);
                Set<Long> members=new HashSet<>(StackConvergeCoordinator.members(request));
                List<Long> affected=new ArrayList<>(members);
                for(int start=0;start<affected.size();start+=400){
                    List<Long> slice=affected.subList(start,Math.min(start+400,affected.size()));
                    try(Cursor existing=sql.rawQuery("SELECT DISTINCT t.post_action FROM task_members m JOIN tasks t ON t.id=m.task WHERE t.epoch="+epoch(context)
                            +" AND m.media IN ("+BulkMetadataEdit.marks(slice.size())+") AND post_action IS NOT NULL"
                            +" AND status IN('PENDING','RUNNING','PAUSED','PARTIAL','COMPLETE')",StackRepository.args(slice))){
                    while(existing.moveToNext()){
                        JSONObject action=new JSONObject(existing.getString(0));
                        if(!"CONVERGE_STACK".equals(action.optString("action")))continue;
                        List<Long> other=StackConvergeCoordinator.members(action);
                        boolean workbench=request.optLong("primaryId")>0||action.optLong("primaryId")>0;
                        if(workbench?!Collections.disjoint(members,other)
                                :members.size()==other.size()&&members.containsAll(other))
                            throw new IOException("该批图片已有汇聚任务，请在文件任务中查看");
                    }
                    }
                }
            }
            long now=System.currentTimeMillis();ContentValues v=new ContentValues();v.put("id",task);v.put("operation",operation);v.put("status","PENDING");v.put("epoch",epoch(context));v.put("created",now);v.put("updated",now);v.put("post_action",post);sql.insertOrThrow("tasks",null,v);
            int position=0;for(Item i:items){v=new ContentValues();v.put("id",UUID.randomUUID().toString());v.put("task_id",task);v.put("position",position++);v.put("media_id",i.media);v.put("source_uri",i.uri);v.put("source_name",i.name);v.put("source_path",i.sourcePath);v.put("source_proof",i.sourceProof);v.put("target_dir",i.dir);v.put("target_name",i.target);v.put("status",i.status==null?"PENDING":i.status);if(i.error!=null)v.put("error",i.error);sql.insertOrThrow("items",null,v);}
            indexPost(sql,task,post);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}return task;
    }
    List<Item> items(String task){return items(task,false,0,Integer.MAX_VALUE);}
    List<Item> items(String task,boolean incomplete,int offset,int limit){
        return readItems(task,incomplete,offset,limit,-1);
    }
    private static final String ITEM_COLUMNS = "id,media_id,source_uri,source_name,target_dir,target_name,status,error,source_path,source_proof,position";
    private static final String ITEM_SELECT = "SELECT "+ITEM_COLUMNS+" FROM items WHERE task_id=?";

    private static Item readItem(Cursor c){
        Item item=new Item();
        item.id=c.getString(0);item.media=c.getLong(1);item.uri=c.getString(2);item.name=c.getString(3);
        item.dir=c.getString(4);item.target=c.getString(5);item.status=c.getString(6);item.error=c.getString(7);
        item.sourcePath=c.getString(8);item.sourceProof=c.getString(9);item.position=c.getInt(10);
        return item;
    }

    Item itemById(String task, String id) {
        try (Cursor c=getReadableDatabase().rawQuery(ITEM_SELECT+" AND id=?",new String[]{task,id})) {
            return c.moveToFirst()?readItem(c):null;
        }
    }

    private List<Item> readItems(String task,boolean incomplete,int offset,int limit,int after){
        return readItems(task, incomplete, offset, limit, after, null,false);
    }

    private List<Item> readItems(String task, boolean incomplete, int offset, int limit, int after, Set<String> selected,boolean conflictsOnly){
        List<Item> result=new ArrayList<>();
        ArrayList<String> args=new ArrayList<>();
        args.add(task);
        String where=ITEM_SELECT+(conflictsOnly?" AND status='FAILED' AND other_failure=0"
                :incomplete?" AND status NOT IN('DONE','SKIPPED')":"");
        if (selected != null && !selected.isEmpty() && selected.size() <= SCOPE_CHUNK) {
            where += " AND id IN(" + BulkMetadataEdit.marks(selected.size()) + ")";
            args.addAll(selected);
        }
        if(after>=0){where+=" AND position>?";args.add(""+after);}
        args.add(""+limit);
        args.add(""+Math.max(0,offset));
        try(Cursor c=getReadableDatabase().rawQuery(where+" ORDER BY position LIMIT ? OFFSET ?",args.toArray(new String[0]))){
            while(c.moveToNext())result.add(readItem(c));
        }
        return result;
    }
    private boolean current(String task){
        try(Cursor c=getReadableDatabase().rawQuery("SELECT 1 FROM tasks WHERE id=? AND epoch=?",
                new String[]{task,Long.toString(epoch(context))})){return c.moveToFirst();}
    }
    List<Item> visibleItems(String task,boolean incomplete,int offset,int limit){
        if(!current(task))return List.of();
        var page=items(task,incomplete,offset,limit);
        FileTaskMedia.sanitize(context,page);
        return page;
    }
    List<Item> itemsByFilter(String task, String filter, int offset, int limit) {
        var stamp=FileTaskMedia.stamp(context);
        if(!current(task))return List.of();
        List<String> states = switch (filter == null ? "" : filter) {
            case "failed" -> List.of("FAILED");
            case "pending" -> UNFINISHED;
            case "skipped" -> List.of("SKIPPED");
            case "done" -> List.of("DONE");
            default -> ALL_STATES;
        };
        // One SQLite snapshot even if the worker is publishing results during a page turn.
        // Seek each state by its index and sort only bounded row IDs, never all source proofs.
        List<String> args = new ArrayList<>();
        StringJoiner parts = new StringJoiner(" UNION ALL ");
        for (int i = 0; i < states.size(); i++) {
            String skip = "?";
            args.add(task);
            args.add(Integer.toString(limit));
            args.add(Integer.toString(Math.max(0, offset)));
            if (offset > 0 && i > 0) {
                String earlier = String.join("','", states.subList(0, i));
                skip = "MAX(0,?-(SELECT COUNT(*) FROM items WHERE task_id=? AND status IN('" + earlier + "')))";
                args.add(task);
            }
            parts.add("SELECT * FROM (SELECT rowid AS rid,position AS seq," + i + " AS priority FROM items"
                    + " WHERE task_id=? AND status='" + states.get(i) + "' ORDER BY position LIMIT ? OFFSET " + skip + ")");
        }
        args.add(Integer.toString(limit));
        args.add(task);
        String query = "SELECT " + ITEM_COLUMNS + " FROM (SELECT rid,seq,priority FROM (" + parts
                + ") ORDER BY priority,seq LIMIT ?) page CROSS JOIN items i ON i.rowid=page.rid AND i.task_id=?"
                + " ORDER BY page.priority,page.seq";
        List<Item> result = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(query, args.toArray(new String[0]))) {
            while (c.moveToNext()) result.add(readItem(c));
        }
        FileTaskMedia.sanitize(context,result);
        return stamp.current(context)?result:List.of();
    }

    String newestKey(){
        try(Cursor c=getReadableDatabase().rawQuery("SELECT id,updated FROM tasks WHERE operation IN"+OPERATIONS
                +" AND epoch=? ORDER BY updated DESC,created DESC,id DESC LIMIT 1",new String[]{""+epoch(context)})){
            return c.moveToFirst()?c.getString(0)+":"+c.getLong(1):"";
        }
    }

    boolean onlyConflicts(Summary task){
        if (task == null || task.failed == 0 || task.done + task.skipped + task.failed != task.total) return false;
        try (Cursor c = getReadableDatabase().rawQuery("SELECT 1 FROM items INDEXED BY other_failures WHERE task_id=? AND status='FAILED' AND other_failure=1 LIMIT 1", new String[]{task.id})) {
            return !c.moveToFirst();
        }
    }

    // All selected IDs must also be failed rows of this task. A null scope means all failures.
    // Close each cursor before resolving file identities or contacting a storage provider.
    void eachFailed(String task, Collection<String> scope, java.util.function.Consumer<Item> visit) {
        List<String> ids = scope == null ? null : new ArrayList<>(new LinkedHashSet<>(scope));
        int after = -1, start = 0;
        while (ids == null || start < ids.size()) {
            List<String> args = new ArrayList<>();
            args.add(task);
            String query = ITEM_SELECT + " AND status='FAILED'";
            if (ids == null) {
                query += " AND position>? ORDER BY position LIMIT " + SCOPE_CHUNK;
                args.add(Integer.toString(after));
            } else {
                int end = Math.min(start + SCOPE_CHUNK, ids.size());
                query += " AND id IN(" + BulkMetadataEdit.marks(end - start) + ") ORDER BY position";
                args.addAll(ids.subList(start, end));
                start = end;
            }
            List<Item> page = new ArrayList<>();
            try (Cursor c = getReadableDatabase().rawQuery(query, args.toArray(new String[0]))) {
                while (c.moveToNext()) page.add(readItem(c));
            }
            for (Item item : page) visit.accept(item);
            if (ids == null) {
                if (page.size() < SCOPE_CHUNK) break;
                after = page.get(page.size() - 1).position;
            }
        }
    }

    int skipFailed(String task, Collection<String> selected) {
        // An implicit scope contains only name conflicts, never IO or permission failures.
        List<String> scope = selected == null || selected.isEmpty() ? null : new ArrayList<>(new LinkedHashSet<>(selected));
        ContentValues values = new ContentValues();
        values.put("status", "SKIPPED");
        values.put("error", "用户选择跳过");
        SQLiteDatabase sql=getWritableDatabase();
        int changed=0;
        sql.beginTransactionNonExclusive();
        try {
            String where="task_id=? AND status='FAILED' AND other_failure=0";
            if(scope==null) changed=sql.update("items",values,where,new String[]{task});
            else for(int start=0;start<scope.size();start+=SCOPE_CHUNK){
                int end=Math.min(scope.size(),start+SCOPE_CHUNK);
                List<String> args=new ArrayList<>();
                args.add(task);
                args.addAll(scope.subList(start,end));
                changed+=sql.update("items",values,where+" AND id IN("+BulkMetadataEdit.marks(end-start)+")",
                        args.toArray(new String[0]));
            }
            if(changed>0)sql.execSQL("UPDATE tasks SET updated=?,status=CASE WHEN EXISTS("
                    +"SELECT 1 FROM items WHERE task_id=? AND status NOT IN('DONE','SKIPPED')) THEN status ELSE 'COMPLETE' END"
                    +" WHERE id=?",new Object[]{System.currentTimeMillis(),task,task});
            sql.setTransactionSuccessful();
            return changed;
        } finally {sql.endTransaction();}
    }

    List<Summary> list(){return list(false,0,100);}
    synchronized int interruptedCount(){
        int count=0;
        try(Cursor rows=getReadableDatabase().rawQuery(
                "SELECT id FROM tasks WHERE epoch=? AND status IN('PENDING','RUNNING')",
                new String[]{Long.toString(epoch(context))})){
            while(rows.moveToNext())if(!running(rows.getString(0)))count++;
        }
        return count;
    }
    int countLogs(boolean unfinished){
        try(Cursor c=getReadableDatabase().rawQuery("SELECT COUNT(*) FROM tasks WHERE operation IN"+OPERATIONS
                +" AND epoch=?"+(unfinished?" AND status IN('PENDING','RUNNING','PAUSED','PARTIAL')":""),
                new String[]{""+epoch(context)})){
            c.moveToFirst();return c.getInt(0);
        }
    }
    BannerState queryBannerState(){
        BannerState state=new BannerState();
        String sql="SELECT t.id,t.status,COUNT(i.id),COALESCE(SUM(i.status IN('DONE','SKIPPED')),0),COALESCE(SUM(i.status='FAILED'),0) "
                +"FROM tasks t LEFT JOIN items i ON i.task_id=t.id "
                +"WHERE t.operation IN"+OPERATIONS+" AND t.status IN('PENDING','RUNNING','PARTIAL') "
                +"AND t.epoch=? GROUP BY t.id ORDER BY t.updated DESC,t.created DESC,t.id DESC";
        try(Cursor c=getReadableDatabase().rawQuery(sql,new String[]{""+epoch(context)})){
            while(c.moveToNext()){
                String id=c.getString(0);
                String status=c.getString(1);
                int total=c.getInt(2);
                int finished=c.getInt(3);
                int failed=c.getInt(4);
                boolean liveRunning=running(id)||VaultMoveJobs.session(id)!=null;
                if(liveRunning&&("PENDING".equals(status)||"RUNNING".equals(status))){
                    state.runningTaskCount++;
                    state.runningDone+=finished;
                    state.runningTotal+=total;
                }else if("PARTIAL".equals(status)&&!liveRunning&&failed>0){
                    state.fileConflictTaskCount++;
                    state.fileFailedItemCount+=failed;
                    if(state.firstConflictTaskId==null)state.firstConflictTaskId=id;
                }
            }
        }
        try(Cursor c=AppDatabase.get(context).getReadableDatabase().rawQuery(
                "SELECT COUNT(*)"+MetadataSave.pendingFrom()+" AND m.offline=0 AND m.excluded=0 AND j.status='CONFLICT'",null)){
            if(c.moveToFirst())state.metaConflictCount=c.getInt(0);
        }catch(Exception ignored){}
        return state;
    }
    List<Summary> list(boolean unfinished,int offset,int limit){
        return summaries("WHERE t.operation IN"+OPERATIONS+" AND t.epoch=?"+(unfinished?" AND t.status IN('PENDING','RUNNING','PAUSED','PARTIAL')":""),new String[]{""+epoch(context),""+limit,""+offset});
    }
    Summary summary(String task){
        List<Summary> rows=summaries("WHERE t.operation IN"+OPERATIONS+" AND t.id=?",new String[]{task,"1","0"});
        return rows.isEmpty()?null:rows.get(0);
    }
    private static String itemCount(String status){
        return "(SELECT COUNT(*) FROM items WHERE task_id=t.id"
                +(status.isEmpty()?"":" AND status='"+status+"'")+")";
    }

    private List<Summary> summaries(String filter,String[] args){
        List<Summary> result=new ArrayList<>();
        String order=" ORDER BY t.updated DESC,t.created DESC,t.id DESC";
        String sql="SELECT t.id,t.operation,t.status,"+itemCount("")+","+itemCount("DONE")+","
                +itemCount("FAILED")+","+itemCount("SKIPPED")+",t.updated,t.epoch,t.post_result,t.post_action IS NOT NULL"
                +",(SELECT COUNT(*) FROM items WHERE task_id=t.id AND status='FAILED' AND other_failure=1)"
                +",EXISTS(SELECT 1 FROM task_bindings b WHERE b.task=t.id AND b.protected=1)"
                +" FROM tasks t "+filter+order+" LIMIT ? OFFSET ?";
        try(Cursor c=getReadableDatabase().rawQuery(sql,args)){
            while(c.moveToNext()){
                Summary summary=new Summary();
                summary.id=c.getString(0);summary.operation=c.getString(1);summary.status=c.getString(2);
                summary.total=c.getInt(3);summary.done=c.getInt(4);summary.failed=c.getInt(5);summary.skipped=c.getInt(6);
                summary.updated=c.getLong(7);summary.epoch=c.getLong(8);
                summary.postResult=c.getString(9);summary.postPending=c.getInt(10)!=0;summary.otherFailures=c.getInt(11);
                summary.batchProtected=c.getInt(12)!=0;
                result.add(summary);
            }
        }
        return result;
    }
    synchronized boolean deleteTask(String task){
        if(running(task))return false;
        return getWritableDatabase().delete("tasks","id=? AND id NOT IN (SELECT task FROM task_bindings WHERE protected=1)",new String[]{task})==1;
    }

    // Only after revoking the approved batch. Never delete a different binding or acknowledged history.
    synchronized void deleteRevoked(long epoch,Map<String,String> bindings)throws IOException{
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransactionNonExclusive();
        try{
            for(var entry:bindings.entrySet()){
                String task=entry.getKey();
                if(running(task)||db.delete("tasks","id=? AND epoch=? AND EXISTS(SELECT 1 FROM task_bindings b"
                        +" WHERE b.task=tasks.id AND b.protected=1 AND b.payload=?)",
                        new String[]{task,Long.toString(epoch),entry.getValue()})!=1)
                    throw new IOException("文件任务状态已变化，请刷新后重试");
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    synchronized int deleteCompleted(){
        String where="((status='COMPLETE' AND post_action IS NULL AND id NOT IN "
                +"(SELECT task FROM task_bindings WHERE protected=1)) OR epoch<>"+epoch(context)+") AND operation IN"+OPERATIONS;
        Set<String> protectedTasks=new HashSet<>(active.keySet());
        protectedTasks.addAll(scheduled.keySet());
        String[] running=protectedTasks.toArray(new String[0]);
        if(running.length>0)where+=" AND id NOT IN ("+BulkMetadataEdit.marks(running.length)+")";
        return getWritableDatabase().delete("tasks",where,running);
    }
    String sourceLocation(Summary task,Item item){
        if(task==null||task.epoch!=epoch(context)||item.redacted||!FileTaskMedia.visible(AppDatabase.get(context),item.media))
            return null;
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
    synchronized boolean schedule(String id){return scheduled.putIfAbsent(id,false)==null;}
    void unschedule(String id){scheduled.remove(id);}
    boolean requestStop(String id){return scheduled.computeIfPresent(id,(key,stopping)->true)!=null;}
    boolean stopRequested(String id){return Boolean.TRUE.equals(scheduled.get(id));}
    synchronized boolean running(String id){return scheduled.containsKey(id)||active.containsKey(id);}
    synchronized boolean isWorking(){return !scheduled.isEmpty()||!active.isEmpty();}
    synchronized void prepareStart(String id){getWritableDatabase().execSQL("UPDATE tasks SET cancelled=0 WHERE id=?",new Object[]{id});}
    synchronized void cancel(String id){
        getWritableDatabase().execSQL("UPDATE tasks SET cancelled=1 WHERE id=?",new Object[]{id});
        TaskUi.Progress p=active.get(id);
        if(p!=null)p.cancelled=true;
        else getWritableDatabase().execSQL("UPDATE tasks SET status='PAUSED',updated=? WHERE id=? AND status IN('PENDING','RUNNING')",new Object[]{System.currentTimeMillis(),id});
    }
    void itemState(String id,String state,String error){getWritableDatabase().execSQL("UPDATE items SET status=?,error=? WHERE id=?",new Object[]{state,error,id});}
    void state(String id,String state){getWritableDatabase().execSQL("UPDATE tasks SET status=?,updated=? WHERE id=?",new Object[]{state,System.currentTimeMillis(),id});}
    String skipReason(String task){
        // Only report a common, non-sensitive reason. Mixed causes stay in the item list.
        try(Cursor c=getReadableDatabase().rawQuery("SELECT MIN(error),MAX(error) FROM items "
                +"WHERE task_id=? AND status='SKIPPED'",new String[]{task})){
            if(c.moveToFirst()&&!c.isNull(0)&&c.getString(0).equals(c.getString(1))){
                return switch(c.getString(0)){
                    case "已在目标目录" -> "已在目标目录";
                    case "目标已有相同文件" -> "目标已有相同文件";
                    default -> "";
                };
            }
        }
        return "";
    }
    String convergeResult(String id){
        try(Cursor row=getReadableDatabase().rawQuery("SELECT post_result FROM tasks WHERE id=?",new String[]{id})){
            return row.moveToFirst()?row.getString(0):null;
        }
    }

    Map<Long,String> copiedPage(String task,int[] after){
        Map<Long,String> items=new LinkedHashMap<>();
        try(Cursor c=getReadableDatabase().rawQuery("SELECT media_id,id,position FROM items"
                +" WHERE task_id=? AND status='DONE' AND position>? ORDER BY position LIMIT 240",
                new String[]{task,Integer.toString(after[0])})){
            while(c.moveToNext()){
                items.put(c.getLong(0),c.getString(1));
                after[0]=c.getInt(2);
            }
        }
        return items;
    }
    void finishConverge(String task){
        synchronized(SidecarManager.LOCK){
            SQLiteDatabase sql=getWritableDatabase();
            String payload;
            try(Cursor row=sql.rawQuery("SELECT post_action FROM tasks WHERE id=? AND status IN ('COMPLETE','PARTIAL')"
                    +" AND epoch=? AND post_action IS NOT NULL",new String[]{task,Long.toString(epoch(context))})){
                if(!row.moveToFirst()||hasIncompleteItems(task))return;
                payload=row.getString(0);
            }
            try{
                int moved=summary(task).done;
                int members=StackConvergeCoordinator.finish(context,payload);
                if(members<2){
                    // No move was accepted. A deliberate skip is final and must not be retried later.
                    Summary s=summary(task);
                    if(s.done==0&&s.skipped==s.total){
                        sql.execSQL("UPDATE tasks SET status='COMPLETE',post_action=NULL,post_result=? WHERE id=?",
                                new Object[]{"已移入 0 张，目标目录未满足堆叠张数",task});
                        return;
                    }
                    throw new IOException("目标目录未满足堆叠张数");
                }
                String result="已移入 "+moved+" 张并组成 "+members+" 张版本堆叠";
                sql.execSQL("UPDATE tasks SET status='COMPLETE',post_action=NULL,post_result=? WHERE id=?",new Object[]{result,task});
            }catch(Exception error){
                android.util.Log.w("AnimeShelf","Could not finish directory convergence",error);
                sql.execSQL("UPDATE tasks SET status='PARTIAL',post_result=? WHERE id=?",
                        new Object[]{"文件已移动，堆叠未完成。请核对目标目录后重试堆叠",task});
            }
        }
    }

    String retryStack(String task)throws IOException{
        if(running(task)||!schedule(task))throw new IOException("任务正在处理");
        try{
            synchronized(SidecarManager.LOCK){
                Summary s=summary(task);
                if(s==null||s.epoch!=epoch(context)||s.batchProtected||!s.retryStack())throw new IOException("任务状态已变化，请刷新");
                finishConverge(task);
                return convergeResult(task);
            }
        }finally{unschedule(task);}
    }

    void recoverConvergences(){
        List<String> ready=new ArrayList<>();
        try(Cursor rows=getReadableDatabase().rawQuery("SELECT id FROM tasks WHERE status IN ('COMPLETE','PARTIAL')"
                +" AND epoch=? AND post_action IS NOT NULL AND NOT EXISTS(SELECT 1 FROM task_bindings b"
                +" WHERE b.task=tasks.id AND b.protected=1)",new String[]{Long.toString(epoch(context))})){
            while(rows.moveToNext())ready.add(rows.getString(0));
        }
        for(String task:ready)if(!running(task))finishConverge(task);
    }

    void startFailed(String id,String reason){SQLiteDatabase sql=getWritableDatabase();sql.beginTransaction();try{
        sql.execSQL("UPDATE items SET status='FAILED',error=? WHERE task_id=? AND status='PENDING' AND EXISTS(SELECT 1 FROM tasks WHERE id=? AND status='PENDING')",new Object[]{reason,id,id});
        sql.execSQL("UPDATE tasks SET status='PARTIAL',updated=? WHERE id=? AND status='PENDING'",new Object[]{System.currentTimeMillis(),id});sql.setTransactionSuccessful();
    }finally{sql.endTransaction();}}
    boolean completedJournal(Item item,FileOperations files,TaskUi.Progress p)throws Exception{
        boolean found=false;
        String marker="%\"taskItem\":\""+item.id+"\"%";
        try(Cursor c=AppDatabase.get(context).getReadableDatabase().rawQuery(
                "SELECT status,payload FROM file_journal WHERE media_id=? AND operation IN('COPY','MOVE','RENAME','TRASH','RESTORE','PURGE') AND payload LIKE ? ORDER BY id",
                new String[]{""+item.media,marker})){
            while(c.moveToNext()){
                JSONObject payload=new JSONObject(c.getString(1));
                if(!item.id.equals(payload.optString("taskItem")))continue;
                String state=c.getString(0);
                if("COMMITTED".equals(state)||"COMPLETE".equals(state)){
                    if("COMMITTED".equals(state))files.recoverFor(item.media,p);
                    // Recover the final numbered name if the process stopped between the
                    // file journal commit and the task receipt. Failed attempts keep the original.
                    if(!payload.optBoolean("archive"))recordTarget(item,payload.optString("destName"));
                    return true;
                }
                if("STAGING".equals(c.getString(0))){found=true;}
            }
        }
        if(found)files.recoverFor(item.media,p);
        return false;
    }
    private boolean hasActiveOrFailedItems(String task){
        try(Cursor c=getReadableDatabase().rawQuery(
                "SELECT 1 FROM items WHERE task_id=? AND status IN('RUNNING','FAILED') LIMIT 1",new String[]{task})){
            return c.moveToFirst();
        }
    }
    private static boolean isTerminal(String status){
        return "DONE".equals(status)||"SKIPPED".equals(status);
    }
    private boolean hasIncompleteItems(String task){
        try(Cursor c=getReadableDatabase().rawQuery(
                "SELECT 1 FROM items WHERE task_id=? AND status NOT IN('DONE','SKIPPED') LIMIT 1",new String[]{task})){
            return c.moveToFirst();
        }
    }
    private void batchMarkRunning(List<Item> page){
        List<String> ids=new ArrayList<>(page.size());
        for(Item item:page)if(!isTerminal(item.status))ids.add(item.id);
        if(!ids.isEmpty())getWritableDatabase().execSQL("UPDATE items SET status='RUNNING',error='' "
                +"WHERE id IN("+BulkMetadataEdit.marks(ids.size())+") AND status NOT IN('DONE','SKIPPED')",ids.toArray());
    }
    void run(String task,java.util.function.Consumer<String> changed)throws Exception{
        run(task,changed,false);
    }
    void run(String task,java.util.function.Consumer<String> changed,boolean numberConflicts)throws Exception{
        run(task,changed,numberConflicts,null);
    }
    void run(String task,java.util.function.Consumer<String> changed,boolean numberConflicts,Set<String> onlyItemIds)throws Exception{
        prepareStart(task);
        runQueued(task,changed,numberConflicts,onlyItemIds);
    }
    void runQueued(String task,java.util.function.Consumer<String> changed,boolean numberConflicts)throws Exception{
        runQueued(task,changed,numberConflicts,null);
    }
    void runQueued(String task,java.util.function.Consumer<String> changed,boolean numberConflicts,Set<String> onlyItemIds)throws Exception{
        runQueued(task,changed,numberConflicts,onlyItemIds,null);
    }
    void runQueued(String task,java.util.function.Consumer<String> changed,boolean numberConflicts,Set<String> onlyItemIds,
                   java.util.function.BooleanSupplier leaving)throws Exception{
        String operation,initialStatus;long taskEpoch;
        boolean convergence;
        boolean numberedRetry=numberConflicts;
        StackConvergeCoordinator.MoveCheck check=null;
        TaskUi.Progress p=new TaskUi.Progress(null,null);
        synchronized(this){
            if(active.containsKey(task))return;
            if(stopRequested(task)){cancel(task);return;}
            try(Cursor c=getReadableDatabase().rawQuery("SELECT operation,epoch,cancelled,status,post_action FROM tasks WHERE id=? AND operation IN"+OPERATIONS,new String[]{task})){
                if(!c.moveToFirst()||c.getInt(2)!=0)return;
                operation=c.getString(0);taskEpoch=c.getLong(1);initialStatus=c.getString(3);
                if("COMPLETE".equals(initialStatus)||"LIBRARY_CHANGED".equals(initialStatus))return;
                convergence="MOVE".equals(operation)&&!c.isNull(4);
                // Reopening a paused task must preserve the workbench's collision policy.
                if(convergence){
                    JSONObject post=new JSONObject(c.getString(4));
                    numberConflicts|=post.optBoolean("numberConflicts");
                    if(post.optLong("primaryId")>0)check=new StackConvergeCoordinator.MoveCheck(task,post);
                }
            }
            active.put(task,p);
        }
        if(VaultMoveJobs.OPERATION.equals(operation)){
            try{runVault(task,taskEpoch,p,changed);}
            finally{synchronized(this){active.remove(task);}}
            return;
        }
        FileOperations files=new FileOperations(context);
        files.isolateConvergence=convergence&&numberConflicts;
        if("COPY".equals(operation))files.stackCopyTask=task;
        TrashPurger purger="PURGE".equals(operation)?new TrashPurger(context):null;
        Set<String> pendingViewPositions=purger!=null?new HashSet<>():null;

        try(var budget=PerformanceBudget.batch(context)){
            if(taskEpoch!=epoch(context)){state(task,"LIBRARY_CHANGED");throw new IOException("图库已从备份恢复，旧文件任务已停用，请重新选择图片");}
            boolean freshTaskRun="PENDING".equals(initialStatus)&&!hasActiveOrFailedItems(task);
            Summary summary=summary(task);
            boolean selective=onlyItemIds!=null;
            boolean conflictsOnly=numberedRetry&&"PARTIAL".equals(initialStatus)&&summary.failed>0;
            int total=conflictsOnly?summary.conflicts():summary.total-summary.done-summary.skipped;
            if(selective){
                int[] count={0};
                eachFailed(task,onlyItemIds,item->{
                    if(!conflictsOnly||TransferConflictResolver.isConflictItem(item))count[0]++;
                });
                total=count[0];
            }
            if((selective||conflictsOnly)&&total==0)return;
            int attempt=0;
            state(task,"RUNNING");
            boolean bulk=total>=BULK_THRESHOLD,failed=false;
            files.bulk=bulk;
            if(purger!=null&&!selective&&total>WORK_PAGE&&total<=20000){
                Set<Long> candidates=new HashSet<>();
                try(Cursor c=getReadableDatabase().rawQuery("SELECT media_id FROM items WHERE task_id=?"
                        +" AND status NOT IN('DONE','SKIPPED')",new String[]{task})){
                    while(c.moveToNext())candidates.add(c.getLong(0));
                }
                purger.indexHistory(candidates,p);
            }
            for(int after=-1;!p.cancelled&&!stopRequested(task)&&taskEpoch==epoch(context);){
                List<Item> page=readItems(task,true,0,WORK_PAGE,after,onlyItemIds,conflictsOnly);
                if(page.isEmpty())break;
                after=page.get(page.size()-1).position;
                if(selective){
                    var selected=onlyItemIds;
                    page.removeIf(item -> !"FAILED".equals(item.status)||!selected.contains(item.id));
                    if(page.isEmpty())continue;
                }
                List<Item> outcomes=new ArrayList<>();
                Map<Item,TrashPurger.Removed> removed=new LinkedHashMap<>();
                if(bulk&&purger!=null){
                    batchMarkRunning(page);
                    Map<Item,TrashPurger.Prepared> prepared;
                    synchronized(SidecarManager.LOCK){
                        if(taskEpoch!=epoch(context))break;
                        Set<Long> media=new HashSet<>();
                        for(Item item:page)if(!isTerminal(item.status))media.add(item.media);
                        boolean historyChecked=purger.validateBatchHistory(media);
                        prepared=purger.prepareBatch(page,historyChecked,p);
                    }
                    int stoppedAt=-1;
                    for(int i=0;i<page.size();i++){
                        Item item=page.get(i);
                        if(p.cancelled||stopRequested(task)||taskEpoch!=epoch(context)){stoppedAt=i;break;}
                        if(isTerminal(item.status))continue;
                        changed.accept((++attempt)+" / "+total);
                        try{
                            TrashPurger.Prepared prep=prepared.get(item);
                            TrashPurger.Removed result;
                            synchronized(SidecarManager.LOCK){
                                if(taskEpoch!=epoch(context))throw new IOException("图库已更换，旧任务已停用");
                                p.check();
                                result=prep==null?null:purger.removePrepared(prep,p);
                            }
                            if(result!=null)removed.put(item,result);
                            item.status="DONE";item.error="";
                        }catch(Exception error){item.status="FAILED";item.error=SidecarManager.message(error);}
                        outcomes.add(item);
                        failed|="FAILED".equals(item.status);
                    }
                    if(stoppedAt>=0){
                        List<Long> unstartedJournals=new ArrayList<>();
                        for(int i=stoppedAt;i<page.size();i++){
                            TrashPurger.Prepared prep=prepared.get(page.get(i));
                            if(prep!=null&&prep.fresh&&prep.journalId>0)unstartedJournals.add(prep.journalId);
                        }
                        if(!unstartedJournals.isEmpty()){
                            synchronized(SidecarManager.LOCK){purger.cleanupUnstartedJournals(unstartedJournals);}
                        }
                    }
                }else{
                    for(Item item:page){
                        if(p.cancelled||stopRequested(task)||taskEpoch!=epoch(context))break;
                        if(isTerminal(item.status))continue;
                        // Foreground quick-stack stop is a boundary between complete media/XMP pairs.
                        if(leaving!=null&&leaving.getAsBoolean()){p.cancelled=true;break;}
                        changed.accept((++attempt)+" / "+total);
                        if(!bulk)itemState(item.id,"RUNNING","");
                        try{
                            runItem(item,operation,taskEpoch,files,purger,p,numberConflicts,freshTaskRun,check);
                            item.status="DONE";item.error="";
                        }catch(FileOperations.SkipItemException skip){
                            item.status="SKIPPED";item.error=skip.getMessage()==null?"已跳过":skip.getMessage();
                        }catch(Exception error){
                            item.status="FAILED";item.error=SidecarManager.message(error);
                        }
                        if(bulk)outcomes.add(item);else itemState(item.id,item.status,item.error);
                        failed|="FAILED".equals(item.status);
                    }
                }
                if(!removed.isEmpty()){
                    completePurges(purger,removed,taskEpoch,pendingViewPositions);
                    if(purger!=null&&pendingViewPositions!=null&&pendingViewPositions.size()>=VIEW_POSITION_FLUSH_THRESHOLD){
                        purger.flushViewPositions(pendingViewPositions);
                        pendingViewPositions.clear();
                    }
                }
                if(!outcomes.isEmpty()){
                    writeOutcomes(outcomes);
                    for(Item item:outcomes)failed|="FAILED".equals(item.status);
                }
            }
            if(purger!=null&&pendingViewPositions!=null&&!pendingViewPositions.isEmpty()){
                purger.flushViewPositions(pendingViewPositions);
                pendingViewPositions.clear();
            }
            boolean anyRemaining=failed||hasIncompleteItems(task);
            state(task,taskEpoch!=epoch(context)?"LIBRARY_CHANGED":(p.cancelled||stopRequested(task))?"PAUSED":anyRemaining?"PARTIAL":"COMPLETE");
            MetadataQueue.changed(context);
        }finally{
            if(purger!=null&&pendingViewPositions!=null&&!pendingViewPositions.isEmpty()){
                try{purger.flushViewPositions(pendingViewPositions);}
                catch(IOException ignored){}
                pendingViewPositions.clear();
            }
            try {
                synchronized(SidecarManager.LOCK){
                    for(long group:files.movingStacks)StackRepository.releaseMove(group);
                    StackRepository stacks=new StackRepository(files.db);
                    stacks.reconcile();
                    if(files.stackCopyTask!=null&&taskEpoch==epoch(context))stacks.groupCopies(task,this);
                    finishConverge(task);
                }
            } catch(Exception failure) {
                android.util.Log.w("AnimeShelf","Could not update version stacks after file task",failure);
            } finally { files.flushMediaChanges(); synchronized(this){active.remove(task);} }
        }
    }
    private void runVault(String task,long taskEpoch,TaskUi.Progress progress,java.util.function.Consumer<String> changed)throws Exception{
        if(taskEpoch!=epoch(context)){state(task,"LIBRARY_CHANGED");return;}
        VaultRepository vault=VaultMoveJobs.session(task);
        if(vault==null){state(task,"PAUSED");return;}
        state(task,"RUNNING");
        Summary initial=summary(task);
        int[] processed={initial.done};
        boolean[] failed={false};
        java.util.function.BooleanSupplier stopped=()->progress.cancelled||taskEpoch!=epoch(context)
                ||Thread.currentThread().isInterrupted();
        java.util.function.BiConsumer<String,Exception> complete=(id,error)->{
            if(error==null)getWritableDatabase().execSQL("UPDATE items SET status='DONE',error='',source_proof=NULL WHERE id=?",new Object[]{id});
            else{
                failed[0]=true;
                itemState(id,"FAILED","加密副本或原文件未能通过核对");
            }
            changed.accept((++processed[0])+" / "+initial.total);
        };
        for(int after=-1;!stopped.getAsBoolean();){
            List<Item> items=readItems(task,true,0,VAULT_PAGE,after);
            if(items.isEmpty())break;
            after=items.get(items.size()-1).position;
            List<VaultMove.Entry> batch=new ArrayList<>();
            for(Item item:items){
                if(stopped.getAsBoolean())break;
                try{batch.add(new VaultMove.Entry(item.id,VaultMoveJobs.decode(context,vault,task,item)));}
                catch(Exception error){complete.accept(item.id,error);}
            }
            if(!batch.isEmpty())VaultMove.batch(context,vault,batch,stopped,
                    ready->changed.accept(processed[0]+" / "+initial.total+" · 准备本批 "+ready+" / "+batch.size()),complete);
        }
        state(task,taskEpoch!=epoch(context)?"LIBRARY_CHANGED":stopped.getAsBoolean()?"PAUSED":failed[0]?"PARTIAL":"COMPLETE");
    }

    private void runItem(Item item,String operation,long taskEpoch,FileOperations files,
                         TrashPurger purger,TaskUi.Progress progress,boolean numberConflicts,boolean freshTaskRun,
                         StackConvergeCoordinator.MoveCheck check)throws Exception{
        synchronized(SidecarManager.LOCK){
            if(taskEpoch!=epoch(context))throw new IOException("图库已更换，旧任务已停用");
            files.taskItem=item.id;
            files.expectedSource=item.sourceProof;
            if(!freshTaskRun&&completedJournal(item,files,progress))return;
            if(check!=null)check.verify(this,files);
            Models.MediaItem media=files.db.getMedia(item.media);
            if(purger!=null&&media==null&&"RUNNING".equals(item.status))return;
            if(media==null||!Objects.equals(item.uri,media.uri)||!Objects.equals(item.name,media.name)
                    ||item.sourcePath!=null&&!Objects.equals(item.sourcePath,media.path))
                throw new IOException("文件位置或记录已改变，请核对后重新选择");
            progress.check();
            if(purger!=null){
                purger.purge(item.media,progress);
                return;
            }
            if(item.sourceProof==null&&hasLocation(item.error))throw new IOException(item.error+"，请重新选择文件");
            switch(operation){
                case "COPY":case "MOVE":case "RENAME":
                    transferItem(files,media,item,operation,numberConflicts,progress);break;
                case "TRASH":
                    files.requireSourceSnapshot(media,item.sourceProof);
                    JSONObject proof=new JSONObject(item.sourceProof);
                    if(proof.has("dedupKeepId"))
                        MediaMetadataMerger.verifyTaskItem(files,media,item.sourceProof);
                    files.trash(media,progress);
                    if(proof.has("batchUnit")&&proof.has("dedupKeepId"))
                        StackScopeState.recycled(files.db.getWritableDatabase(),proof.getString("batchUnit"),media.id);
                    break;
                case "RESTORE":
                    files.requireSourceSnapshot(media,item.sourceProof);
                    restoreItem(files,media,item,numberConflicts,progress);break;
            }
        }
    }
    private void completePurges(TrashPurger purger,Map<Item,TrashPurger.Removed> removed,long taskEpoch,Set<String> pendingViewPositions){
        synchronized(SidecarManager.LOCK){
            if(taskEpoch!=epoch(context)){
                for(Item item:removed.keySet()){item.status="FAILED";item.error="图库已更换，旧任务已停用";}
                return;
            }
            try{purger.complete(removed.values(),pendingViewPositions);}
            catch(Exception batchError){
                for(Map.Entry<Item,TrashPurger.Removed> entry:removed.entrySet()){
                    // Recovery may already have finalized an item between this page's file operations.
                    if(purger.db.mediaState(entry.getKey().media)==-1)continue;
                    try{purger.complete(Collections.singletonList(entry.getValue()),pendingViewPositions);}
                    catch(Exception error){entry.getKey().status="FAILED";entry.getKey().error=SidecarManager.message(error);}
                }
            }
        }
    }
    private void writeOutcomes(List<Item> outcomes){
        SQLiteDatabase sql=getWritableDatabase();sql.beginTransaction();
        try{
            List<String> done=new ArrayList<>(outcomes.size());
            for(Item item:outcomes){
                if("DONE".equals(item.status)&&"".equals(item.error))done.add(item.id);
                else itemState(item.id,item.status,item.error);
            }
            if(!done.isEmpty())sql.execSQL("UPDATE items SET status='DONE',error='' WHERE id IN("
                    +BulkMetadataEdit.marks(done.size())+")",done.toArray());
            sql.setTransactionSuccessful();
        }
        finally{sql.endTransaction();}
    }
    private void transferItem(FileOperations files,Models.MediaItem media,Item item,String operation,
                              boolean numberConflicts,TaskUi.Progress progress)throws Exception{
        StorageAccess.Ref directory=files.storage.fromToken(item.dir);
        boolean move=!"COPY".equals(operation);
        if(move&&media.stackId>0&&files.movingStacks.add(media.stackId))StackRepository.holdMove(media.stackId);
        if(item.sourceProof==null)files.requireSourceSnapshot(media,null);
        try{
            files.transferLocked(media,directory,item.target,move,0,operation,progress);
        }catch(FileOperations.TargetConflict conflict){
            if(!numberConflicts||"RENAME".equals(operation)||conflict.getSuppressed().length!=0)throw conflict;
            progress.check();
            String numbered=files.numberedName(directory,item.name);
            files.transferLocked(media,directory,numbered,move,0,operation,progress);
            recordTarget(item,numbered);
        }
    }

    private void recordTarget(Item item,String name){
        if(name==null||name.isEmpty()||name.equals(item.target))return;
        getWritableDatabase().execSQL("UPDATE items SET target_name=? WHERE id=?",new Object[]{name,item.id});
        item.target=name;
    }
    private void restoreItem(FileOperations files,Models.MediaItem media,Item item,
                             boolean numberConflicts,TaskUi.Progress progress)throws Exception{
        String override=item.target!=null&&!item.target.isEmpty()&&!item.target.equals(item.name)?item.target:null;
        try{
            files.restore(media,override,progress);
        }catch(FileOperations.TargetConflict conflict){
            if(!numberConflicts||conflict.getSuppressed().length!=0)throw conflict;
            progress.check();
            StorageAccess.Ref targetDir=files.resolveRestoreDirectory(media);
            String numbered=files.numberedName(targetDir,item.name);
            files.restore(media,numbered,progress);
            getWritableDatabase().execSQL("UPDATE items SET target_name=? WHERE id=?",new Object[]{numbered,item.id});
            item.target=numbered;
        }
    }
}
