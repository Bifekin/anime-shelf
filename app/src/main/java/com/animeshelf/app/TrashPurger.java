package com.animeshelf.app;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import org.json.*;
import java.io.*;
import java.util.*;

/** Permanently removes only an identified, isolated application trash bucket.
 * File deletion is not transactional: a durable manifest permits safe retries;
 * the media record survives until every expected member is verified absent. */
final class TrashPurger {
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
            requireDeleted(id);Models.MediaItem m=db.getMedia(id);StorageAccess.Ref dir=checkedDirectory(m);
            if(progress!=null)progress.check();
            long job=0;JSONObject manifest=null;
            try(Cursor q=db.getReadableDatabase().rawQuery("SELECT id,payload FROM file_journal WHERE media_id=? AND operation='PURGE' AND status='PURGING' ORDER BY id DESC LIMIT 1",new String[]{""+id})){
                if(q.moveToFirst()){job=q.getLong(0);manifest=new JSONObject(q.getString(1));}
            }
            try(Cursor q=db.getReadableDatabase().rawQuery("SELECT 1 FROM file_journal WHERE media_id=? AND status IN('STAGING','COMMITTED') LIMIT 1",new String[]{""+id})){
                if(q.moveToFirst())throw new IOException("该图片还有未完成的移动操作，请先恢复文件操作，防止留下原文件副本");
            }
            boolean fresh=manifest==null;
            if(fresh){
                manifest=prepare(m,dir);
                // Ensure history can be detached before starting irreversible file work.
                history(id,false);
                job=files.journal(id,"PURGE",dir,dir,manifest);files.state(job,"PURGING");
            }
            finish(m,dir,manifest,progress,fresh);
        }
    }
    JSONObject prepare(Models.MediaItem m,StorageAccess.Ref dir)throws Exception{
        Map<String,StorageAccess.Ref> members=storage.list(dir);JSONArray entries=new JSONArray();
        Set<String> permitted=new HashSet<>(Arrays.asList(m.name,SidecarManager.baseName(m.name)+".xmp",m.name+".xmp"));
        for(Map.Entry<String,StorageAccess.Ref> member:members.entrySet()){
            String name=member.getKey();boolean allowed=false;for(String candidate:permitted)if(candidate.equalsIgnoreCase(name))allowed=true;
            if(!allowed)throw new IOException("回收站目录含有其他文件，已停止清理："+name);
            StorageAccess.Ref ref=member.getValue();
            if(ref.file!=null&&(!ref.file.isFile()||java.nio.file.Files.isSymbolicLink(ref.file.toPath())||!ref.file.getCanonicalFile().getParentFile().equals(dir.file.getCanonicalFile())))throw new IOException("回收站文件类型异常，未删除");
            JSONObject proof=files.proof(ref);
            entries.put(new JSONObject().put("name",name).put("hash",proof.getString("sha256")).put("proof",proof));
        }
        Set<String> uris=new LinkedHashSet<>();uris.add(m.uri);uris.add(Uri.fromFile(new File(m.path)).toString());JSONArray histories=new JSONArray();
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT payload,operation,source FROM file_journal WHERE media_id=? AND operation<>'PURGE'",new String[]{""+m.id})){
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
            }
        }
        return new JSONObject().put("directory",dir.token()).put("members",entries).put("uris",new JSONArray(uris)).put("histories",histories);
    }
    void finish(Models.MediaItem m,StorageAccess.Ref dir,JSONObject manifest,TaskUi.Progress progress,boolean fresh)throws Exception{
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
        if(!storage.list(dir).isEmpty())throw new IOException("回收站目录仍有文件，未移除图片记录");
        if(progress!=null)progress.check();
        // Invalidate caches before removing the record, so failures remain retryable.
        List<String> uris=new ArrayList<>();JSONArray list=manifest.getJSONArray("uris");for(int i=0;i<list.length();i++)uris.add(list.getString(i));
        ThumbnailLoader.invalidate(context,uris);
        SharedPreferences positions=context.getSharedPreferences("viewPositions",0);SharedPreferences.Editor edit=positions.edit();
        for(String key:positions.getAll().keySet())for(String uri:uris)if(key.startsWith(uri+"@")){edit.remove(key);break;}edit.commit();
        SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
        try{
            requireDeleted(m.id);history(m.id,true);
            sql.execSQL("UPDATE albums SET cover_media_id=0 WHERE cover_media_id=?",new Object[]{m.id});
            sql.execSQL("UPDATE tags SET cover_media_id=0 WHERE cover_media_id=?",new Object[]{m.id});
            sql.delete("file_journal","media_id=?",new String[]{""+m.id});
            if(sql.delete("media","id=? AND deleted=1",new String[]{""+m.id})!=1)throw new IOException("图片记录已变化，未提交清理结果");
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        // Delete only an empty bucket, never recursively remove a directory.
        try{if(storage.list(dir).isEmpty())storage.delete(dir);}catch(Exception ignored){}
    }
    void history(long media,boolean apply)throws Exception{
        SQLiteDatabase sql=db.getWritableDatabase();List<Object[]> edits=new ArrayList<>();
        String needle="%\"id\":"+media;
        String compact="replace(replace(replace(replace(payload,' ',''),char(9),''),char(10),''),char(13),'')";
        try(Cursor q=sql.rawQuery("SELECT id,payload FROM edit_history WHERE "+compact+" LIKE ? OR "+compact+" LIKE ? OR "+compact+" LIKE '%\"operation\":\"album_add\"%'",new String[]{needle+",%",needle+"}%"})){
            while(q.moveToNext()){
                JSONObject item=new JSONObject(q.getString(1));
                if("album_add".equals(item.optString("operation"))){
                    JSONArray old=item.getJSONArray("added"),next=new JSONArray();boolean removed=false;
                    for(int i=0;i<old.length();i++)if(old.getLong(i)==media)removed=true;else next.put(old.getLong(i));
                    if(removed)edits.add(new Object[]{q.getLong(0),next.length()==0?null:item.put("added",next).toString()});
                }else if(item.optLong("id",-1)==media)edits.add(new Object[]{q.getLong(0),null});
            }
        }
        if(apply)for(Object[] row:edits)if(row[1]==null)sql.delete("edit_history","id=?",new String[]{""+row[0]});else sql.execSQL("UPDATE edit_history SET payload=? WHERE id=?",new Object[]{row[1],row[0]});
    }
}
