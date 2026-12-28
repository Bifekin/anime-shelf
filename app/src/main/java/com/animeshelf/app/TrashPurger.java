package com.animeshelf.app;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import org.json.*;
import java.io.*;
import java.util.*;

/** Permanently removes only an identified, isolated application trash bucket.
 * File deletion is not transactional: a durable manifest permits safe retries;
 * the media record survives until every expected member is verified absent. */
final class TrashPurger {
    private static final int SQL_BATCH_SIZE=240;
    final Context context;final AppDatabase db;final FileOperations files;final StorageAccess storage;
    TrashPurger(Context c){context=c.getApplicationContext();db=AppDatabase.get(c);files=new FileOperations(c);storage=files.storage;}
    static File root(Context context){return new File(context.getFilesDir(),".animeshelf-trash");}
    static boolean trashPath(String path){
        if(path==null)return false;
        for(String part:path.replace('\\','/').split("/"))if(part.equals(".animeshelf-trash"))return true;
        return false;
    }
    static StorageAccess.Ref privateDirectory(Context context,Models.MediaItem media)throws IOException{
        File root=root(context);
        File image=new File(media.path==null?"":media.path);
        File bucket=image.getParentFile();
        if(bucket==null||!root.equals(bucket.getParentFile())||!bucket.getName().matches(media.id+"-[0-9]+")
                ||!image.getName().equals(media.name)||!Uri.fromFile(image).toString().equals(media.uri)
                ||java.nio.file.Files.isSymbolicLink(root.toPath())||java.nio.file.Files.isSymbolicLink(bucket.toPath())
                ||java.nio.file.Files.isSymbolicLink(image.toPath())||!bucket.isDirectory()
                ||!root.getCanonicalFile().equals(bucket.getCanonicalFile().getParentFile()))
            throw new IOException("该记录没有可核实的私有回收站位置，文件已保留");
        return new StorageAccess.Ref(null,bucket);
    }
    void requireDeleted(long id)throws IOException{
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT deleted FROM media WHERE id=?",new String[]{""+id})){
            if(!q.moveToFirst()||q.getInt(0)!=1)throw new IOException("图片已恢复或记录不存在，未执行永久删除");
        }
    }
    StorageAccess.Ref checkedDirectory(Models.MediaItem m)throws Exception{
        if(m.hidden){
            File image=new com.animeshelf.app.hidden.HiddenRepository(db).verifiedHiddenFile(m);
            return new StorageAccess.Ref(null,image.getParentFile());
        }
        return privateDirectory(context,m);
    }
    public void purge(long id,TaskUi.Progress progress)throws Exception{
        synchronized(SidecarManager.LOCK){
            complete(Collections.singletonList(removeFiles(id,progress,false)));
        }
    }

    // The PURGING manifest stays durable until both file and library cleanup finish.
    Removed removeFiles(long id,TaskUi.Progress progress,boolean historyChecked)throws Exception{
        requireDeleted(id);Models.MediaItem m=db.getMedia(id);StorageAccess.Ref dir=checkedDirectory(m);
        if(progress!=null)progress.check();
        JSONObject manifest=null;
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT payload FROM file_journal WHERE media_id=? AND operation='PURGE' AND status='PURGING' ORDER BY id DESC LIMIT 2",new String[]{""+id})){
            if(q.moveToFirst()){
                manifest=readManifest(q.getString(0));
                if(q.moveToNext())throw invalidManifest();
            }
        }
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT 1 FROM file_journal WHERE media_id=? AND status IN('STAGING','COMMITTED') LIMIT 1",new String[]{""+id})){
            if(q.moveToFirst())throw new IOException("该图片还有未完成的移动操作，请先恢复文件操作，防止留下原文件副本");
        }
        boolean fresh=manifest==null;
        if(fresh){
            manifest=prepare(m,dir);
            // Ensure history can be detached before starting irreversible file work.
            if(!historyChecked)history(Collections.singleton(id),false);
            files.journal(id,"PURGE",dir,dir,manifest,"PURGING");
        }
        return finishFiles(m,dir,manifest,progress,fresh);
    }

    static final class Prepared {
        final Models.MediaItem media;
        final StorageAccess.Ref dir;
        final JSONObject manifest;
        final boolean fresh;
        final boolean alreadyPurged;
        long journalId;
        final Exception error;
        private Prepared(Models.MediaItem media,StorageAccess.Ref dir,JSONObject manifest,boolean fresh,boolean alreadyPurged,Exception error){
            this.media=media;this.dir=dir;this.manifest=manifest;this.fresh=fresh;this.alreadyPurged=alreadyPurged;this.error=error;
        }
        static Prepared ready(Models.MediaItem media,StorageAccess.Ref dir,JSONObject manifest,boolean fresh){
            return new Prepared(media,dir,manifest,fresh,false,null);
        }
        static Prepared alreadyPurged(){return new Prepared(null,null,null,false,true,null);}
        static Prepared failed(Exception error){return new Prepared(null,null,null,false,false,error);}
    }

    private static final class JournalRow {
        final String payload,operation,source,status;
        JournalRow(String payload,String operation,String source,String status){
            this.payload=payload;this.operation=operation;this.source=source;this.status=status;
        }
    }

    Map<FileJobs.Item,Prepared> prepareBatch(List<FileJobs.Item> page,boolean historyChecked,TaskUi.Progress progress)throws Exception{
        if(progress!=null)progress.check();
        Map<FileJobs.Item,Prepared> result=new LinkedHashMap<>(page.size());
        Set<Long> idSet=new LinkedHashSet<>();
        for(FileJobs.Item item:page){
            if(!"DONE".equals(item.status))idSet.add(item.media);
        }
        if(idSet.isEmpty())return result;
        List<Long> idList=new ArrayList<>(idSet);
        Map<Long,Models.MediaItem> mediaById=new HashMap<>(idList.size());
        Map<Long,Integer> deletedById=new HashMap<>(idList.size());
        Map<Long,JSONObject> existingPurging=new HashMap<>();
        Set<Long> damaged=new HashSet<>();
        Set<Long> blockedByActiveTransfer=new HashSet<>();
        Map<Long,List<JournalRow>> nonPurgeHistory=new HashMap<>();
        SQLiteDatabase readable=db.getReadableDatabase();
        for(int start=0;start<idList.size();start+=SQL_BATCH_SIZE){
            int count=Math.min(SQL_BATCH_SIZE,idList.size()-start);
            String[] args=new String[count];
            for(int i=0;i<count;i++)args[i]=String.valueOf(idList.get(start+i));
            String inClause=" IN("+BulkMetadataEdit.marks(count)+")";
            for(Models.MediaItem m:db.rawMedia("SELECT * FROM media WHERE id"+inClause,args,false)){
                mediaById.put(m.id,m);
            }
            try(Cursor q=readable.rawQuery("SELECT id,deleted FROM media WHERE id"+inClause,args)){
                while(q.moveToNext())deletedById.put(q.getLong(0),q.getInt(1));
            }
            try(Cursor q=readable.rawQuery("SELECT media_id,operation,status,payload FROM file_journal WHERE media_id"+inClause+" AND status IN('STAGING','COMMITTED','PURGING') ORDER BY id",args)){
                while(q.moveToNext()){
                    long mid=q.getLong(0);
                    String op=q.getString(1),st=q.getString(2);
                    if("STAGING".equals(st)||"COMMITTED".equals(st))blockedByActiveTransfer.add(mid);
                    else if("PURGE".equals(op)&&"PURGING".equals(st)){
                        try{
                            if(existingPurging.put(mid,readManifest(q.getString(3)))!=null)damaged.add(mid);
                        }catch(Exception invalid){damaged.add(mid);}
                    }
                }
            }
            try(Cursor q=readable.rawQuery("SELECT media_id,payload,operation,source,status FROM file_journal WHERE media_id"+inClause+" AND operation<>'PURGE' ORDER BY id",args)){
                while(q.moveToNext()){
                    nonPurgeHistory.computeIfAbsent(q.getLong(0),k->new ArrayList<>())
                            .add(new JournalRow(q.getString(1),q.getString(2),q.getString(3),q.getString(4)));
                }
            }
        }
        List<Prepared> freshEntries=new ArrayList<>();
        for(FileJobs.Item item:page){
            if("DONE".equals(item.status))continue;
            Models.MediaItem media=mediaById.get(item.media);
            if(media==null&&"RUNNING".equals(item.status)){
                result.put(item,Prepared.alreadyPurged());
                continue;
            }
            if(media==null||!Objects.equals(item.uri,media.uri)||!Objects.equals(item.name,media.name)
                    ||item.sourcePath!=null&&!Objects.equals(item.sourcePath,media.path)){
                result.put(item,Prepared.failed(new IOException("文件位置或记录已改变，请核对后重新选择")));
                continue;
            }
            Integer del=deletedById.get(item.media);
            if(del==null||del!=1){
                result.put(item,Prepared.failed(new IOException("图片已恢复或记录不存在，未执行永久删除")));
                continue;
            }
            try{
                if(damaged.contains(item.media))throw invalidManifest();
                StorageAccess.Ref dir=checkedDirectory(media);
                if(blockedByActiveTransfer.contains(item.media))
                    throw new IOException("该图片还有未完成的移动操作，请先恢复文件操作，防止留下原文件副本");
                JSONObject manifest=existingPurging.get(item.media);
                boolean fresh=manifest==null;
                if(fresh){
                    List<JournalRow> rows=nonPurgeHistory.get(item.media);
                    manifest=prepare(media,dir,rows==null?Collections.emptyList():rows);
                    if(!historyChecked)history(Collections.singleton(item.media),false);
                }
                Prepared prepared=Prepared.ready(media,dir,manifest,fresh);
                result.put(item,prepared);
                if(fresh)freshEntries.add(prepared);
            }catch(Exception error){
                result.put(item,Prepared.failed(error));
            }
        }
        if(!freshEntries.isEmpty()){
            SQLiteDatabase sql=db.getWritableDatabase();
            sql.beginTransaction();
            try(SQLiteStatement ins=sql.compileStatement(
                    "INSERT INTO file_journal(media_id,operation,status,source,destination,payload) VALUES(?1,'PURGE','PURGING',?2,?2,?3)")){
                for(Prepared prepared:freshEntries){
                    String token=prepared.dir.token();
                    ins.clearBindings();
                    ins.bindLong(1,prepared.media.id);
                    ins.bindString(2,token);
                    ins.bindString(3,prepared.manifest.toString());
                    prepared.journalId=ins.executeInsert();
                }
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
            FileOperations.journalGeneration++;
        }
        return result;
    }

    Removed removePrepared(Prepared prepared,TaskUi.Progress progress)throws Exception{
        if(prepared.error!=null)throw prepared.error;
        if(prepared.alreadyPurged)return null;
        return finishFiles(prepared.media,prepared.dir,prepared.manifest,progress,prepared.fresh);
    }

    void cleanupUnstartedJournals(List<Long> journalIds){
        if(journalIds==null||journalIds.isEmpty())return;
        SQLiteDatabase sql=db.getWritableDatabase();
        sql.beginTransaction();
        try{
            for(int start=0;start<journalIds.size();start+=SQL_BATCH_SIZE){
                int count=Math.min(SQL_BATCH_SIZE,journalIds.size()-start);
                String[] args=new String[count];
                for(int i=0;i<count;i++)args[i]=String.valueOf(journalIds.get(start+i));
                sql.delete("file_journal","operation='PURGE' AND status='PURGING' AND id IN("+BulkMetadataEdit.marks(count)+")",args);
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        FileOperations.journalGeneration++;
    }

    boolean validateBatchHistory(Set<Long> ids){
        try{history(ids,false);return true;}
        catch(Exception malformed){return false;}
    }
    JSONObject prepare(Models.MediaItem m,StorageAccess.Ref dir)throws Exception{
        List<JournalRow> rows=new ArrayList<>();
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT payload,operation,source,status FROM file_journal WHERE media_id=? AND operation<>'PURGE' ORDER BY id",new String[]{""+m.id})){
            while(q.moveToNext())rows.add(new JournalRow(q.getString(0),q.getString(1),q.getString(2),q.getString(3)));
        }
        return prepare(m,dir,rows);
    }
    private JSONObject prepare(Models.MediaItem m,StorageAccess.Ref dir,List<JournalRow> historyRows)throws Exception{
        Map<String,StorageAccess.Ref> members=members(m,dir);JSONArray entries=new JSONArray();
        Set<String> permitted=new HashSet<>(Arrays.asList(m.hidden?new File(m.path).getName():m.name,
                SidecarManager.canonicalName(m),SidecarManager.legacyName(m)));
        permitted.remove(null);
        Set<String> uris=new LinkedHashSet<>();uris.add(m.uri);uris.add(Uri.fromFile(new File(m.path)).toString());JSONArray histories=new JSONArray();
        JSONObject latestTrash=null;
        for(JournalRow row:historyRows){
            JSONObject old=new JSONObject(row.payload);for(String key:new String[]{"oldUri","sourceImage","destImage"}){
                if("destImage".equals(key)&&"COPY".equals(row.operation))continue;
                if(old.has(key)&&!old.isNull(key)){String uri=old.getString(key);uris.add(uri);if(!"oldUri".equals(key)&&uri.startsWith("file:"))uris.add(Uri.fromFile(storage.fromToken(uri).file).toString());}
            }
            if(old.has("oldName")&&old.has("oldVolume")&&old.has("oldRelative")){
                String name=old.getString("oldName"),key=LibrarySchema.key(old.getString("oldVolume"),old.getString("oldRelative"),name);boolean shared;
                try(Cursor owner=db.getReadableDatabase().rawQuery("SELECT 1 FROM media WHERE sidecar_key=? AND id<>? AND offline=0 LIMIT 1",new String[]{key,""+m.id})){shared=owner.moveToFirst();}
                if(!shared){
                    histories.put(new JSONObject().put("directory",row.source).put("name",name));
                    File parent=new File(old.getString("oldPath")).getParentFile();if(parent!=null)histories.put(new JSONObject().put("directory",new StorageAccess.Ref(null,parent).token()).put("name",name));
                }
            }
            if("TRASH".equals(row.operation)&&"COMPLETE".equals(row.status))latestTrash=old;
        }
        TrashIdentity identity=new TrashIdentity();
        if(latestTrash!=null)identity.load(latestTrash);
        File bucket=dir.file.getCanonicalFile();
        for(Map.Entry<String,StorageAccess.Ref> member:members.entrySet()){
            String name=member.getKey();boolean allowed=false;for(String candidate:permitted)if(candidate.equalsIgnoreCase(name))allowed=true;
            if(!allowed)throw new IOException("回收站目录含有其他文件，已停止清理："+name);
            StorageAccess.Ref ref=member.getValue();
            if(!ref.file.isFile()||java.nio.file.Files.isSymbolicLink(ref.file.toPath())||!ref.file.getCanonicalFile().getParentFile().equals(bucket))throw new IOException("回收站文件类型异常，未删除");
            JSONObject proof=identity.verify(files,ref,ref.file.equals(new File(m.path)));
            if(proof==null||!proof.has("sha256")){
                JSONObject current=files.proof(ref);
                if(proof!=null)FileOperations.compareProof(proof,current);
                proof=current;
            }
            entries.put(new JSONObject().put("name",name).put("hash",proof.getString("sha256")).put("proof",proof));
        }
        identity.requireComplete();
        if(!members.containsKey(new File(m.path).getName()))throw new IOException("缺少回收站原文件，未开始永久删除");
        return new JSONObject().put("directory",dir.token()).put("members",entries).put("uris",new JSONArray(uris)).put("histories",histories);
    }
    private Map<String,StorageAccess.Ref> members(Models.MediaItem m,StorageAccess.Ref dir)throws Exception{
        Map<String,StorageAccess.Ref> actual=storage.list(dir);
        if(!m.hidden)return actual;
        Map<String,StorageAccess.Ref> owned=new LinkedHashMap<>();
        for(String name:Arrays.asList(new File(m.path).getName(),SidecarManager.canonicalName(m))){
            StorageAccess.Ref ref=actual.get(name);
            if(ref!=null)owned.put(name,ref);
        }
        return owned;
    }

    private static IOException invalidManifest(){
        return new IOException("永久删除记录不完整或重复，已保留剩余文件，请核对");
    }

    private static JSONObject readManifest(String payload)throws Exception{
        if(payload==null)throw invalidManifest();
        JSONTokener parser=new JSONTokener(payload);
        Object value=parser.nextValue();
        if(!(value instanceof JSONObject object)||parser.nextClean()!=0)throw invalidManifest();
        return object;
    }

    private Removed finishFiles(Models.MediaItem m,StorageAccess.Ref dir,JSONObject manifest,TaskUi.Progress progress,boolean fresh)throws Exception{
        if(!manifest.getString("directory").equals(dir.token()))
            throw new IOException("回收站位置已变化，未继续删除");
        JSONArray expected=manifest.getJSONArray("members");
        Map<String,StorageAccess.Ref> actual=members(m,dir);
        Map<String,JSONObject> members=new LinkedHashMap<>(),checked=new HashMap<>();
        String imageName=new File(m.path).getName();
        for(int i=0;i<expected.length();i++){
            JSONObject member=expected.getJSONObject(i);
            String name=member.getString("name");
            if(!imageName.equals(name)&&!name.equalsIgnoreCase(SidecarManager.canonicalName(m))
                    &&(m.hidden||!name.equalsIgnoreCase(SidecarManager.legacyName(m))))throw invalidManifest();
            if(members.put(name,member)!=null)throw invalidManifest();
            JSONObject proof=member.getJSONObject("proof");
            TrashIdentity.requireAttributes(proof);
            if(!member.getString("hash").equals(proof.getString("sha256")))throw invalidManifest();
        }
        if(!members.containsKey(imageName))throw invalidManifest();
        List<String> uris=new ArrayList<>();
        JSONArray list=manifest.getJSONArray("uris");
        for(int i=0;i<list.length();i++){
            if(!(list.get(i) instanceof String value)||value.isEmpty())throw invalidManifest();
            uris.add(value);
        }
        if(!uris.contains(m.uri))throw invalidManifest();
        // Rehash the remaining set after a restart. The current attempt already
        // hashed each private file before saving the manifest.
        for(Map.Entry<String,StorageAccess.Ref> entry:actual.entrySet()){
            if(progress!=null)progress.check();
            String name=entry.getKey();
            JSONObject member=members.get(name);
            if(member==null)throw new IOException("回收站文件已变化，保留剩余文件，请核对后处理："+name);
            JSONObject saved=member.optJSONObject("proof");
            if(fresh){
                files.checkFileState(entry.getValue(),saved);
                checked.put(name,saved);
            }else{
                JSONObject proof=files.proof(entry.getValue());
                if(!member.getString("hash").equals(proof.getString("sha256")))
                    throw new IOException("回收站文件已变化，保留剩余文件，请核对后处理："+name);
                if(saved!=null)FileOperations.compareProof(saved,proof);
                checked.put(name,proof);
            }
        }
        // Recovery backups must not recreate deleted sidecars on the next queue run.
        Set<String> keys=new LinkedHashSet<>();
        String prefix=dir.token()+"/";
        keys.add(prefix+SidecarManager.canonicalName(m));
        if(!m.hidden)keys.add(prefix+SidecarManager.legacyName(m));
        if(m.documentParent!=null&&!m.documentParent.isEmpty())addHistoryKeys(keys,m.documentParent,m.name);
        JSONArray histories=manifest.getJSONArray("histories");
        for(int i=0;i<histories.length();i++){
            JSONObject entry=histories.getJSONObject(i);String name=entry.getString("name");
            if(name.isEmpty()||name.contains("/")||name.contains("\\")||entry.getString("directory").isEmpty())
                throw invalidManifest();
            addHistoryKeys(keys,entry.getString("directory"),name);
        }
        storage.forgetSidecarHistory(keys);
        for(String name:members.keySet()){
            if(progress!=null)progress.check();
            StorageAccess.Ref ref=actual.get(name);
            if(ref==null)continue;
            files.checkFileState(ref,checked.get(name));
            storage.delete(ref);
        }
        if(progress!=null)progress.check();
        // Invalidate caches before removing the record, so failures remain retryable.

        return new Removed(m.id,dir.file,uris,m.hidden);
    }

    private void addHistoryKeys(Set<String> keys,String directory,String name){
        String prefix=storage.fromToken(directory).token()+"/";
        keys.add(prefix+SidecarManager.baseName(name)+".xmp");
        keys.add(prefix+name+".xmp");
    }

    static final class Removed {
        final long id;
        final File bucket;
        final List<String> uris;
        final boolean hidden;
        Removed(long id,File bucket,List<String> uris,boolean hidden){this.id=id;this.bucket=bucket;this.uris=uris;this.hidden=hidden;}
    }

    void complete(Collection<Removed> removed)throws Exception{
        complete(removed,null);
    }

    void complete(Collection<Removed> removed,Set<String> deferredViewPositions)throws Exception{
        if(removed==null||removed.isEmpty())return;
        Set<String> uris=new HashSet<>();Set<Long> ids=new LinkedHashSet<>();
        for(Removed item:removed){
            String[] remaining=item.hidden?item.bucket.list((dir,name)->name.equals(item.id+".asimg")||name.equals(item.id+".asvid")||name.equals(item.id+".asxmp")):item.bucket.list();
            if(remaining==null||remaining.length!=0)throw new IOException("回收站目录仍有文件或不可读取，未移除图片记录");
            uris.addAll(item.uris);ids.add(item.id);
        }
        ThumbnailLoader.invalidate(context,uris);
        if(deferredViewPositions!=null){
            deferredViewPositions.addAll(uris);
        }else{
            flushViewPositions(uris);
        }
        List<Long> idList=new ArrayList<>(ids);
        SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
        try{
            history(ids,true);
            int deletedMedia=0;
            for(int start=0;start<idList.size();start+=SQL_BATCH_SIZE){
                int count=Math.min(SQL_BATCH_SIZE,idList.size()-start);
                String[] args=new String[count];
                for(int i=0;i<count;i++)args[i]=String.valueOf(idList.get(start+i));
                String selected=" IN("+BulkMetadataEdit.marks(count)+")";
                sql.execSQL("UPDATE albums SET cover_media_id=0 WHERE cover_media_id"+selected,args);
                sql.execSQL("UPDATE tags SET cover_media_id=0 WHERE cover_media_id"+selected,args);
                sql.delete("file_journal","media_id"+selected,args);
                deletedMedia+=sql.delete("media","deleted=1 AND id"+selected,args);
            }
            if(deletedMedia!=ids.size())throw new IOException("图片记录已变化，未提交清理结果");
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        FileOperations.journalGeneration++;
        // Delete only an empty bucket, never recursively remove a directory.
        for(Removed item:removed)try{if(!item.hidden)item.bucket.delete();}catch(SecurityException ignored){}
    }

    void flushViewPositions(Set<String> uris)throws IOException{
        if(uris==null||uris.isEmpty())return;
        SharedPreferences positions=context.getSharedPreferences("viewPositions",0);
        Map<String,?> all=positions.getAll();
        if(all.isEmpty())return;
        SharedPreferences.Editor edit=positions.edit();
        boolean changed=false;
        for(String key:all.keySet()){
            int separator=key.lastIndexOf('@');
            if(separator>=0&&uris.contains(key.substring(0,separator))){edit.remove(key);changed=true;}
        }
        if(changed&&!edit.commit())throw new IOException("无法清理图片的查看位置，请重试");
    }
    private static boolean isJsonSpace(char c){
        return c==' '||c=='\t'||c=='\r'||c=='\n';
    }
    private static boolean mightAffectHistory(String payload,Set<Long> ids){
        if(payload==null||payload.isEmpty())return false;
        if(payload.indexOf('\\')>=0||payload.contains("album_add"))return true;
        int len=payload.length();
        int pos=0;
        while((pos=payload.indexOf("\"id\"",pos))>=0){
            int i=pos+4;
            while(i<len&&isJsonSpace(payload.charAt(i)))i++;
            if(i>=len||payload.charAt(i)!=':'){pos+=4;continue;}
            i++;
            while(i<len&&isJsonSpace(payload.charAt(i)))i++;
            if(i>=len)return true;
            char c=payload.charAt(i);
            if(c<'0'||c>'9')return true;
            long val=0;
            int digits=0;
            while(i<len){
                char d=payload.charAt(i);
                if(d<'0'||d>'9')break;
                if(++digits>18)return true;
                val=val*10+(d-'0');
                i++;
            }
            if(i<len&&(payload.charAt(i)=='.'||payload.charAt(i)=='e'||payload.charAt(i)=='E'))return true;if(ids.contains(val))return true;
            pos=i;
        }
        return false;
    }
    // Task-local lookup only. Entries contain row IDs, never snapshots of mutable JSON.
    // Other writers append new history. Purge can only shrink/delete the old rows.
    private Map<Long,List<Long>> historyRows;
    private Set<Long> historyScope;
    private long through;

    void indexHistory(Set<Long> scope,TaskUi.Progress progress)throws Exception{
        if(scope.size()<=FileJobs.BULK_THRESHOLD)return;
        Map<Long,List<Long>> rows=new HashMap<>();
        int links=0;
        long high=0;
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT id,payload FROM edit_history ORDER BY id",null)){
            while(c.moveToNext()){
                if((c.getPosition()&127)==0&&progress!=null&&progress.cancelled)return;
                long row=c.getLong(0);
                high=row;
                String json=c.getString(1);
                if(!mightAffectHistory(json,scope))continue;
                JSONObject record=new JSONObject(json);
                String key=memberList(record);
                JSONArray members=key==null?null:record.getJSONArray(key);
                for(int i=0;i<(members==null?1:members.length());i++){
                    long id=members==null?record.optLong("id",-1):memberId(key,members,i);
                    if(!scope.contains(id))continue;
                    if(++links>65536)return;
                    rows.computeIfAbsent(id,k->new ArrayList<>()).add(row);
                }
            }
        }catch(JSONException malformed){
            // Retain the existing item-by-item error handling for damaged history.
            return;
        }
        historyScope=scope;
        historyRows=rows;
        through=high;
    }

    private static String memberList(JSONObject record){
        return switch(record.optString("operation")){
            case "album_add" -> "added";
            case "album_remove" -> "removed";
            default -> null;
        };
    }

    private static long memberId(String key,JSONArray members,int index)throws JSONException{
        return "removed".equals(key)?members.getJSONObject(index).getLong("id"):members.getLong(index);
    }

    private Set<Long> matchingHistory(Set<Long> ids){
        if(historyRows==null||!historyScope.containsAll(ids))return null;
        Set<Long> matched=new HashSet<>();
        for(long media:ids){
            List<Long> rows=historyRows.get(media);
            if(rows==null)continue;
            if(rows.size()>800)return null;
            matched.addAll(rows);
            if(matched.size()>800)return null;
        }
        return matched;
    }

    private void history(Set<Long> ids,boolean apply)throws Exception{
        if(ids.isEmpty())return;
        SQLiteDatabase sql=apply?db.getWritableDatabase():db.getReadableDatabase();
        List<Long> deleteHistoryIds=new ArrayList<>();
        List<Object[]> updateHistoryRows=new ArrayList<>();
        String query="SELECT id,payload FROM edit_history";
        String[] args=null;
        Set<Long> matched=matchingHistory(ids);
        if(matched!=null){
            query+=" WHERE id>?";
            if(!matched.isEmpty())query+=" UNION ALL SELECT id,payload FROM edit_history WHERE id IN("
                    +BulkMetadataEdit.marks(matched.size())+")";
            args=new String[1+matched.size()];args[0]=Long.toString(through);
            int pos=1;
            for(long row:matched)args[pos++]=Long.toString(row);
        }else if(ids.size()==1){
            String onlyId=String.valueOf(ids.iterator().next());
            query+=" WHERE payload LIKE ? OR payload LIKE '%album_add%' OR payload LIKE '%\\%'";
            args=new String[]{"%"+onlyId+"%"};
        }
        try(Cursor q=sql.rawQuery(query,args)){
            while(q.moveToNext()){
                String payload=q.getString(1);
                if(!mightAffectHistory(payload,ids))continue;
                JSONObject item;
                try{item=new JSONObject(payload);}catch(JSONException malformed){
                    String stripped=payload.replaceAll("[ \\t\\r\\n]","");
                    if(stripped.contains("\"operation\":\"album_add\""))throw malformed;
                    for(long id:ids)if(stripped.contains("\"id\":"+id+",")||stripped.contains("\"id\":"+id+"}"))throw malformed;
                    continue;
                }
                String key=memberList(item);
                if(key!=null){
                    JSONArray old=item.getJSONArray(key),next=new JSONArray();boolean removed=false;
                    for(int i=0;i<old.length();i++){
                        long id=memberId(key,old,i);
                        if(ids.contains(id))removed=true;
                        else if(apply)next.put(old.get(i));
                    }
                    if(apply&&removed){
                        if(next.length()==0)deleteHistoryIds.add(q.getLong(0));
                        else updateHistoryRows.add(new Object[]{q.getLong(0),item.put(key,next).toString()});
                    }
                }else if(apply&&ids.contains(item.optLong("id",-1)))deleteHistoryIds.add(q.getLong(0));
            }
        }
        if(apply){
            for(int start=0;start<deleteHistoryIds.size();start+=SQL_BATCH_SIZE){
                int count=Math.min(SQL_BATCH_SIZE,deleteHistoryIds.size()-start);
                String[] delArgs=new String[count];
                for(int i=0;i<count;i++)delArgs[i]=String.valueOf(deleteHistoryIds.get(start+i));
                sql.delete("edit_history","id IN("+BulkMetadataEdit.marks(count)+")",delArgs);
            }
            if(!updateHistoryRows.isEmpty()){
                try(SQLiteStatement update=sql.compileStatement("UPDATE edit_history SET payload=? WHERE id=?")){
                    for(Object[] row:updateHistoryRows){
                        update.clearBindings();
                        update.bindString(1,(String)row[1]);
                        update.bindLong(2,(Long)row[0]);
                        update.executeUpdateDelete();
                    }
                }
            }
        }
    }
}
