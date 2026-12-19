package com.animeshelf.app;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Environment;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.json.*;

final class FolderOps {
 static void exclude(Context c,List<String> keys,boolean nested){
  SQLiteDatabase sql=AppDatabase.get(c).getWritableDatabase();
  sql.beginTransaction();
  try{
   for(String key:new LinkedHashSet<>(keys)){
    int split=key.indexOf('|');
    if(split<1)throw new IllegalArgumentException("文件夹位置无效");
    String volume=key.substring(0,split),path=key.substring(split+1);
    sql.execSQL("INSERT OR REPLACE INTO folder_rules(volume,path,mode) VALUES(?,?,"
            +"CASE WHEN EXISTS(SELECT 1 FROM folder_rules WHERE volume=? AND path=? AND mode='exclude') "
            +"THEN 'exclude' ELSE ? END)",new Object[]{volume,path,volume,path,nested?"exclude":"exclude_direct"});
   }
   FolderRules.refresh(c,sql,null);
   sql.setTransactionSuccessful();
  }finally{sql.endTransaction();}
 }
 static boolean pinned(Context c,String key){try(Cursor q=AppDatabase.get(c).getReadableDatabase().rawQuery("SELECT 1 FROM library_settings WHERE key=?",new String[]{"folderPin:"+key})){return q.moveToFirst();}}
 static void pin(Context c,String key,boolean on){SQLiteDatabase db=AppDatabase.get(c).getWritableDatabase();if(on)db.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,'1')",new Object[]{"folderPin:"+key});else db.delete("library_settings","key=?",new String[]{"folderPin:"+key});}
 static String prefix(String value,String old,String next){return value!=null&&(value.equals(old)||value.startsWith(old+"/")||value.startsWith(old+File.separator))?next+value.substring(old.length()):value;}
 static File directory(String key)throws Exception{int split=key.indexOf('|');if(split<1||split==key.length()-1)throw new IOException("不能重命名存储根目录");String volume=key.substring(0,split);if(!volume.matches("[A-Za-z0-9_-]+"))throw new IOException("存储卷无效");File root="primary".equalsIgnoreCase(volume)?Environment.getExternalStorageDirectory():new File("/storage",volume);File target=new File(root,key.substring(split+1));if(!target.getCanonicalFile().toPath().startsWith(root.getCanonicalFile().toPath())||target.getCanonicalFile().equals(root.getCanonicalFile()))throw new IOException("文件夹位置无效");File part=root;for(String piece:key.substring(split+1).split("/")){if(piece.equals(".")||piece.equals("..")||piece.isEmpty())throw new IOException("文件夹位置无效");part=new File(part,piece);if(Files.isSymbolicLink(part.toPath()))throw new IOException("文件夹包含符号链接");}return target;}
 static void rename(Context c,String key,String name)throws Exception{
  synchronized(SidecarManager.LOCK){
   recover(c);
   name=name.trim();
   if(name.isEmpty()||name.equals(".")||name.equals("..")||name.contains("/")||name.contains("\\")||name.indexOf(0)>=0)throw new IOException("文件夹名称无效");
   File old=directory(key),next=new File(old.getParentFile(),name);
   if(old.equals(next))return;
   if(!old.isDirectory())throw new IOException("文件夹已不存在");
   if(next.exists())throw new IOException("目标文件夹已存在，未覆盖");
   if(new StorageAccess(c).requiresDirectoryGrant(old.getParentFile()))throw new IOException("重命名文件夹需要先在设置中开启统一文件授权");
   SQLiteDatabase db=AppDatabase.get(c).getWritableDatabase();
   try(Cursor q=db.rawQuery("SELECT 1 FROM file_journal WHERE status IN('STAGING','COMMITTED','PURGING') LIMIT 1",null)){
    if(q.moveToFirst())throw new IOException("请先完成未完成的文件操作");
   }
   try(Cursor q=db.rawQuery("SELECT 1 FROM hidden_records WHERE state<>1 LIMIT 1",null)){
    if(q.moveToFirst())throw new IOException("请先处理未完成的隐藏操作");
   }
   if(new StorageAccess(c).recover()>0)throw new IOException("存在未恢复的 XMP 写入记录，请先在元数据任务中恢复后再重命名文件夹");
   MetadataWriteBatch.Run metaRun=new MetadataWriteBatch(c).latest();
   if(metaRun!=null&&metaRun.active())throw new IOException("请先暂停并结束当前元数据保存批次后再重命名文件夹");
   if(FileJobs.get(c).isWorking())throw new IOException("请先完成文件任务");
   try(Cursor q=FileJobs.get(c).getReadableDatabase().rawQuery("SELECT 1 FROM tasks WHERE status IN('PENDING','RUNNING') LIMIT 1",null)){
    if(q.moveToFirst())throw new IOException("请先完成文件任务");
   }
   if(hasUnfinishedFileTaskForFolder(c,key,old.getAbsolutePath()))
    throw new IOException("该文件夹下有未完成或待处理冲突的文件任务，请先处理或删除后再重命名");
   String nextKey=key.substring(0,key.indexOf('|')+1)+key.substring(key.indexOf('|')+1,key.lastIndexOf('/')>=0?key.lastIndexOf('/')+1:key.indexOf('|')+1)+name;
   JSONObject intent=new JSONObject().put("oldKey",key).put("newKey",nextKey).put("oldPath",old.getAbsolutePath()).put("newPath",next.getAbsolutePath());
   db.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES('folderRename',?)",new Object[]{intent.toString()});
   if(!old.renameTo(next)){db.delete("library_settings","key='folderRename'",null);throw new IOException("无法重命名文件夹，原文件保留");}
   recover(c);
  }
 }
 private static boolean hasUnfinishedFileTaskForFolder(Context c,String oldKey,String oldPath){
  try(Cursor q=FileJobs.get(c).getReadableDatabase().rawQuery(
    "SELECT i.source_path, i.target_dir FROM items i JOIN tasks t ON t.id=i.task_id "
      +"WHERE t.status IN('PAUSED','PARTIAL') AND i.status NOT IN('DONE','SKIPPED')",null)){
   while(q.moveToNext()){
    String srcPath=q.getString(0);
    String targetDir=q.getString(1);
    if(pathHitsFolder(srcPath,oldPath,oldKey)||pathHitsFolder(targetDir,oldPath,oldKey))return true;
   }
  }
  return false;
 }
 private static boolean pathHitsFolder(String value,String oldPath,String oldKey){
  if(value==null||value.isEmpty())return false;
  if(!value.equals(prefix(value,oldPath,oldPath+"\0")))return true;
  if(value.startsWith("file:")){
   String raw=Uri.parse(value).getPath();
   if(raw!=null&&!raw.equals(prefix(raw,oldPath,oldPath+"\0")))return true;
  }
  if(value.startsWith("content:")&&value.contains("/document/")){
   try{
    String doc=android.provider.DocumentsContract.getDocumentId(Uri.parse(value));
    String docKey=doc.replaceFirst(":","|");
    if(!docKey.equals(prefix(docKey,oldKey,oldKey+"\0")))return true;
   }catch(IllegalArgumentException ignored){}
  }
  return false;
 }
 static boolean needsRecovery(Context c){
  try(Cursor rows=AppDatabase.get(c).getReadableDatabase().rawQuery(
    "SELECT 1 FROM library_settings WHERE key='folderRename' LIMIT 1",null)){
   return rows.moveToFirst();
  }
 }
 static void recover(Context c)throws Exception{synchronized(SidecarManager.LOCK){SQLiteDatabase db=AppDatabase.get(c).getWritableDatabase();String json=null;try(Cursor q=db.rawQuery("SELECT value FROM library_settings WHERE key='folderRename'",null)){if(q.moveToFirst())json=q.getString(0);}if(json==null)return;JSONObject j=new JSONObject(json);String oldKey=j.getString("oldKey"),newKey=j.getString("newKey"),oldPath=j.getString("oldPath"),newPath=j.getString("newPath");File old=directory(oldKey),next=directory(newKey);if(!old.getAbsolutePath().equals(oldPath)||!next.getAbsolutePath().equals(newPath))throw new IOException("文件夹恢复记录无效");if(old.exists()&&!next.exists()){db.delete("library_settings","key='folderRename'",null);return;}if(old.exists()||!next.isDirectory())throw new IOException("文件夹重命名状态需要核对");String volume=oldKey.substring(0,oldKey.indexOf('|')),oldRel=oldKey.substring(oldKey.indexOf('|')+1),newRel=newKey.substring(newKey.indexOf('|')+1);db.beginTransaction();try{
 List<Models.MediaItem> media=AppDatabase.get(c).rawMedia("SELECT * FROM media WHERE volume=? COLLATE NOCASE AND COALESCE(relative_path,'')<>'' AND (folder_key=? OR instr(folder_key,?)=1)",new String[]{volume,oldRel,oldRel+"/"},false);for(Models.MediaItem m:media){String path=prefix(m.path,oldPath,newPath),rel=prefix(FolderUtils.normalize(m.relativePath),oldRel,newRel);ContentValues v=new ContentValues();v.put("path",path);v.put("relative_path",rel+"/");v.put("folder_key",rel);if(!m.hidden)v.put("uri",Uri.fromFile(new File(path)).toString());v.put("document_parent","");v.put("sidecar_key",LibrarySchema.key(m.volume,rel,m.name));db.update("media",v,"id=?",new String[]{""+m.id});}
 for(String col:new String[]{"orig_path","orig_dir","orig_sidecar_path"})rewrite(db,"hidden_records",col,oldPath,newPath,false);
 rewrite(db,"hidden_records","orig_uri","file:"+oldPath,"file:"+newPath,false);
 // Rewrite only path-bearing values, never tag text or display names.
 rewrite(db,"folder_covers","folder",oldKey,newKey,false);rewrite(db,"library_settings","key","folderPin:"+oldKey,"folderPin:"+newKey,false);CategoryOrderEditor.renameFolder(db,oldKey,newKey);
 ImageScopeArchive.rename(db,oldKey,newKey);
 try(Cursor q=db.rawQuery("SELECT id,path FROM folder_rules WHERE volume=? COLLATE NOCASE",new String[]{volume})){while(q.moveToNext())db.execSQL("UPDATE folder_rules SET path=? WHERE id=?",new Object[]{prefix(q.getString(1),oldRel,newRel),q.getLong(0)});}
 for(String[] col:new String[][]{{"bookmarks","spec"},{"custom_media_order","scope"},{"albums","rule_json"},{"file_journal","payload"}})rewriteJson(db,col[0],col[1],oldKey,newKey,oldRel,newRel,oldPath,newPath);
 for(String col:new String[]{"source","destination"})rewrite(db,"file_journal",col,"file:"+oldPath,"file:"+newPath,false);
 rewrite(db,"sidecar_receipts","target","file:"+oldPath,"file:"+newPath,false);
 try(Cursor q=db.rawQuery("SELECT rowid,folder FROM metadata_save_items WHERE volume=? COLLATE NOCASE AND (folder=? OR instr(folder,?)=1)",new String[]{volume,oldRel,oldRel+"/"})){
  while(q.moveToNext()){
   ContentValues v=new ContentValues();
   v.put("folder",prefix(q.getString(1),oldRel,newRel));
   db.update("metadata_save_items",v,"rowid=?",new String[]{q.getString(0)});
  }
 }
 db.delete("library_settings","key='folderRename'",null);db.setTransactionSuccessful();}finally{db.endTransaction();}SidecarManager.locationGeneration++;}}
 static void rewrite(SQLiteDatabase db,String table,String col,String old,String next,boolean unused){try(Cursor q=db.rawQuery("SELECT rowid,"+col+" FROM "+table,null)){while(q.moveToNext()){String before=q.getString(1),after=prefix(before,old,next);if(before!=null&&before.startsWith("file:")&&old.startsWith("file:")){String raw=Uri.parse(before).getPath(),mapped=prefix(raw,old.substring(5),next.substring(5));if(!Objects.equals(raw,mapped)){after=new File(mapped).toURI().toASCIIString();}else{String oldUri=new File(old.substring(5)).toURI().toASCIIString();String nextUri=new File(next.substring(5)).toURI().toASCIIString();String oldBase=oldUri.endsWith("/")?oldUri.substring(0,oldUri.length()-1):oldUri;String nextBase=nextUri.endsWith("/")?nextUri.substring(0,nextUri.length()-1):nextUri;after=prefix(before,oldBase,nextBase);}}if(!Objects.equals(before,after)){ContentValues v=new ContentValues();v.put(col,after);db.update(table,v,"rowid=?",new String[]{q.getString(0)});}}}}
 static void rewriteJson(SQLiteDatabase db,String table,String col,String... map)throws Exception{try(Cursor q=db.rawQuery("SELECT rowid,"+col+" FROM "+table+" WHERE "+col+" IS NOT NULL",null)){while(q.moveToNext()){String before=q.getString(1);Object data;try{data=new JSONTokener(before).nextValue();}catch(JSONException malformed){continue;}String after=transform(data,map,false).toString();if(!before.equals(after)){ContentValues v=new ContentValues();v.put(col,after);db.update(table,v,"rowid=?",new String[]{q.getString(0)});}}}}
 static Object transform(Object value,String[] map,boolean path)throws Exception{if(value instanceof JSONObject){JSONObject o=(JSONObject)value;String field=o.optString("field");List<String> keys=new ArrayList<>();Iterator<String> it=o.keys();while(it.hasNext())keys.add(it.next());for(String key:keys){boolean use=path||Arrays.asList("folder","paths","path","relative_path","oldRelative","oldPath","oldUri","oldParent","sourceImage","sourceXmp","destImage","destXmp","directory").contains(key)||"value".equals(key)&&Arrays.asList("folder","nestedFolder","path","fullPath","queryScope").contains(field);o.put(key,transform(o.get(key),map,use));}return o;}if(value instanceof JSONArray){JSONArray a=(JSONArray)value;for(int n=0;n<a.length();n++)a.put(n,transform(a.get(n),map,path));return a;}if(value instanceof String){String s=(String)value;if(s.startsWith("{")||s.startsWith("["))try{return transform(new JSONTokener(s).nextValue(),map,path).toString();}catch(JSONException ignored){}if(path){if(s.startsWith("content:")&&s.contains("/document/")){try{String doc=android.provider.DocumentsContract.getDocumentId(Uri.parse(s));String key=doc.replaceFirst(":","|");String mapped=prefix(key,map[0],map[1]);if(!mapped.equals(key))return new File(SmartValues.folderLabel(mapped)).toURI().toASCIIString();}catch(IllegalArgumentException ignored){}}if(s.startsWith("file:")){String before=Uri.parse(s).getPath(),after=prefix(before,map[4],map[5]);if(!Objects.equals(before,after))return new File(after).toURI().toASCIIString();}s=prefix(s,map[0],map[1]);s=prefix(s,map[4],map[5]);s=prefix(s,"file:"+map[4],"file:"+map[5]);s=prefix(s,map[2],map[3]);}return s;}return value;}
}
