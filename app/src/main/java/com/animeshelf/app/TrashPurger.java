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
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT payload FROM file_journal WHERE media_id=? AND operation='PURGE' AND status='PURGING' ORDER BY id DESC LIMIT 1",new String[]{""+id})){
            if(q.moveToFirst())manifest=new JSONObject(q.getString(0));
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

    boolean validateBatchHistory(Set<Long> ids){
        try{history(ids,false);return true;}
        catch(Exception malformed){return false;}
    }
    JSONObject prepare(Models.MediaItem m,StorageAccess.Ref dir)throws Exception{
        Map<String,StorageAccess.Ref> members=storage.list(dir);JSONArray entries=new JSONArray();
        Set<String> permitted=new HashSet<>(Arrays.asList(m.name,SidecarManager.baseName(m.name)+".xmp",m.name+".xmp"));
        Set<String> uris=new LinkedHashSet<>();uris.add(m.uri);uris.add(Uri.fromFile(new File(m.path)).toString());JSONArray histories=new JSONArray();
        Map<String,JSONObject> verified=new HashMap<>();
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT payload,operation,source,status FROM file_journal WHERE media_id=? AND operation<>'PURGE' ORDER BY id",new String[]{""+m.id})){
            while(q.moveToNext()){
                JSONObject old=new JSONObject(q.getString(0));for(String key:new String[]{"oldUri","sourceImage","destImage"}){
                    if("destImage".equals(key)&&"COPY".equals(q.getString(1)))continue;
                    if(old.has(key)&&!old.isNull(key)){String uri=old.getString(key);uris.add(uri);if(!"oldUri".equals(key)&&uri.startsWith("file:"))uris.add(Uri.fromFile(storage.fromToken(uri).file).toString());}
                }
                if(old.has("oldName")&&old.has("oldVolume")&&old.has("oldRelative")){
                    String name=old.getString("oldName"),key=LibrarySchema.key(old.getString("oldVolume"),old.getString("oldRelative"),name);boolean shared;
                    try(Cursor owner=db.getReadableDatabase().rawQuery("SELECT 1 FROM media WHERE sidecar_key=? AND id<>? AND offline=0 LIMIT 1",new String[]{key,""+m.id})){shared=owner.moveToFirst();}
                    if(!shared){
                        histories.put(new JSONObject().put("directory",q.getString(2)).put("name",name));
                        File parent=new File(old.getString("oldPath")).getParentFile();if(parent!=null)histories.put(new JSONObject().put("directory",new StorageAccess.Ref(null,parent).token()).put("name",name));
                    }
                }
                if("TRASH".equals(q.getString(1))&&"COMPLETE".equals(q.getString(3))){
                    verified.clear();
                    for(String key:new String[]{"destImage","destXmp"}){
                        JSONObject proof=old.optJSONObject(key+"Proof");
                        if(proof!=null&&proof.has("sha256")&&proof.has("owner")&&proof.has("modified")&&proof.has("size"))
                            verified.put(old.optString(key),proof);
                    }
                }
            }
        }
        File bucket=dir.file.getCanonicalFile();
        for(Map.Entry<String,StorageAccess.Ref> member:members.entrySet()){
            String name=member.getKey();boolean allowed=false;for(String candidate:permitted)if(candidate.equalsIgnoreCase(name))allowed=true;
            if(!allowed)throw new IOException("回收站目录含有其他文件，已停止清理："+name);
            StorageAccess.Ref ref=member.getValue();
            if(!ref.file.isFile()||java.nio.file.Files.isSymbolicLink(ref.file.toPath())||!ref.file.getCanonicalFile().getParentFile().equals(bucket))throw new IOException("回收站文件类型异常，未删除");
            JSONObject proof=verified.get(ref.token());
            if(proof!=null)try{files.checkFileState(ref,proof);}catch(IOException changed){proof=null;}
            if(proof==null)proof=files.proof(ref);
            entries.put(new JSONObject().put("name",name).put("hash",proof.getString("sha256")).put("proof",proof));
        }
        return new JSONObject().put("directory",dir.token()).put("members",entries).put("uris",new JSONArray(uris)).put("histories",histories);
    }
    private Removed finishFiles(Models.MediaItem m,StorageAccess.Ref dir,JSONObject manifest,TaskUi.Progress progress,boolean fresh)throws Exception{
        if(!manifest.getString("directory").equals(dir.token()))
            throw new IOException("回收站位置已变化，未继续删除");
        JSONArray expected=manifest.getJSONArray("members");
        Map<String,StorageAccess.Ref> actual=storage.list(dir);
        Map<String,JSONObject> members=new LinkedHashMap<>(),checked=new HashMap<>();
        for(int i=0;i<expected.length();i++){
            JSONObject member=expected.getJSONObject(i);
            members.put(member.getString("name"),member);
        }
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
        storage.forgetSidecarHistory(dir,Arrays.asList(SidecarManager.baseName(m.name)+".xmp",m.name+".xmp"));
        if(m.documentParent!=null&&!m.documentParent.isEmpty())storage.forgetSidecarHistory(storage.fromToken(m.documentParent),Arrays.asList(SidecarManager.baseName(m.name)+".xmp",m.name+".xmp"));
        JSONArray histories=manifest.optJSONArray("histories");if(histories!=null)for(int i=0;i<histories.length();i++){
            JSONObject entry=histories.getJSONObject(i);String name=entry.getString("name");
            storage.forgetSidecarHistory(storage.fromToken(entry.getString("directory")),Arrays.asList(SidecarManager.baseName(name)+".xmp",name+".xmp"));
        }
        for(String name:members.keySet()){
            if(progress!=null)progress.check();
            StorageAccess.Ref ref=actual.get(name);
            if(ref==null)continue;
            files.checkFileState(ref,checked.get(name));
            storage.delete(ref);
        }
        if(progress!=null)progress.check();
        // Invalidate caches before removing the record, so failures remain retryable.
        List<String> uris=new ArrayList<>();JSONArray list=manifest.getJSONArray("uris");for(int i=0;i<list.length();i++)uris.add(list.getString(i));
        return new Removed(m.id,dir.file,uris);
    }

    static final class Removed {
        final long id;
        final File bucket;
        final List<String> uris;
        Removed(long id,File bucket,List<String> uris){this.id=id;this.bucket=bucket;this.uris=uris;}
    }

    void complete(Collection<Removed> removed)throws Exception{
        if(removed==null||removed.isEmpty())return;
        Set<String> uris=new HashSet<>();Set<Long> ids=new LinkedHashSet<>();
        for(Removed item:removed){
            String[] remaining=item.bucket.list();
            if(remaining==null||remaining.length!=0)throw new IOException("回收站目录仍有文件或不可读取，未移除图片记录");
            uris.addAll(item.uris);ids.add(item.id);
        }
        ThumbnailLoader.invalidate(context,uris);
        SharedPreferences positions=context.getSharedPreferences("viewPositions",0);SharedPreferences.Editor edit=positions.edit();
        boolean changed=false;
        for(String key:positions.getAll().keySet()){
            int separator=key.lastIndexOf('@');
            if(separator>=0&&uris.contains(key.substring(0,separator))){edit.remove(key);changed=true;}
        }
        if(changed&&!edit.commit())throw new IOException("无法清理图片的查看位置，请重试");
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
        for(Removed item:removed)try{item.bucket.delete();}catch(SecurityException ignored){}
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
    private void history(Set<Long> ids,boolean apply)throws Exception{
        if(ids.isEmpty())return;
        SQLiteDatabase sql=apply?db.getWritableDatabase():db.getReadableDatabase();
        List<Long> deleteHistoryIds=new ArrayList<>();
        List<Object[]> updateHistoryRows=new ArrayList<>();
        String query="SELECT id,payload FROM edit_history";
        String[] args=null;
        if(ids.size()==1){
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
                if("album_add".equals(item.optString("operation"))){
                    JSONArray old=item.getJSONArray("added"),next=new JSONArray();boolean removed=false;
                    for(int i=0;i<old.length();i++){
                        long id=old.getLong(i);
                        if(ids.contains(id))removed=true;
                        else if(apply)next.put(id);
                    }
                    if(apply&&removed){
                        if(next.length()==0)deleteHistoryIds.add(q.getLong(0));
                        else updateHistoryRows.add(new Object[]{q.getLong(0),item.put("added",next).toString()});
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
