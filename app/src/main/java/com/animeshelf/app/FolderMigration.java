package com.animeshelf.app;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.util.JsonReader;
import android.util.JsonWriter;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

/** Migration work is explicit. Ordinary scans never traverse storage or hash media. */
final class FolderMigration {
 static final String MARKER=".AnimeShelf.ini";
 static final int MAX_MARKER=16*1024*1024;
 static void check(TaskUi.Progress p)throws Exception{if(p!=null&&p.cancelled)throw new IOException("操作已停止，当前图库未替换");if(Thread.currentThread().isInterrupted())throw new IOException("操作已停止，当前图库未替换");}
 static String hash(File file,TaskUi.Progress p)throws Exception{MessageDigest sha=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(file)){byte[] buffer=new byte[131072];int n;long read=0,last=android.os.SystemClock.elapsedRealtime();while((n=in.read(buffer))!=-1){check(p);sha.update(buffer,0,n);read+=n;long now=android.os.SystemClock.elapsedRealtime();if(p!=null&&now-last>=500){last=now;p.set("正在校验："+file.getName()+" · "+Ui.size(read)+" / "+Ui.size(file.length()));}}}return FileOperations.hex(sha.digest());}
 static final class Record {String id;final LinkedHashSet<String> paths=new LinkedHashSet<>();JSONObject files=new JSONObject();boolean legacy;byte[] original;}
 static Record decode(byte[] raw)throws Exception{
  String text=new String(raw,StandardCharsets.UTF_8).trim();Record r=new Record();
  if(text.startsWith("{")){JSONObject obj=new JSONObject(text);if(obj.getInt("version")!=2)throw new IOException("迁移记录版本不支持");r.id=obj.getString("id");if(!r.id.matches("[0-9a-f-]{36}"))throw new IOException("迁移目录标识无效");JSONArray paths=obj.getJSONArray("paths");for(int n=0;n<paths.length();n++){String path=paths.getString(n);if(!path.startsWith("/")&&!new File(path).isAbsolute())throw new IOException("迁移路径无效");r.paths.add(path);}r.files=obj.optJSONObject("files");if(r.files==null)r.files=new JSONObject();}
  else throw new IOException("迁移记录不是新版格式，请重新准备文件夹");
  if(r.paths.isEmpty())throw new IOException("迁移记录缺少路径");return r;
 }
 static byte[] encode(Record r)throws Exception{return new JSONObject().put("version",2).put("id",r.id).put("paths",new JSONArray(r.paths)).toString().getBytes(StandardCharsets.UTF_8);}
 static byte[] localBytes(File file)throws Exception{if(!file.exists())return null;if(!file.isFile()||Files.isSymbolicLink(file.toPath())||file.length()>MAX_MARKER)throw new IOException("迁移记录无效："+file);byte[] bytes=Files.readAllBytes(file.toPath());return bytes.length==0?null:bytes;}
 static byte[] markerBytes(File directory)throws Exception{File file=new File(directory,MARKER),backup=new File(directory,MARKER+".bak");byte[] bytes=localBytes(file);if(backup.isFile()){boolean valid=false;try{if(bytes!=null){decode(bytes);valid=true;}}catch(Exception ignored){}if(!valid){byte[] prior=localBytes(backup);if(prior!=null){decode(prior);Files.move(backup.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);bytes=prior;}}}return bytes;}
 static Record read(File directory)throws Exception{byte[] bytes=markerBytes(directory);if(bytes==null)return null;Record record=decode(bytes);record.original=bytes;return record;}
 static void writeRecord(File directory,byte[] data,byte[] expected)throws Exception{if(!Arrays.equals(markerBytes(directory),expected))throw new IOException("准备期间迁移记录已改变，原记录保留，请重试");File file=new File(directory,MARKER),pending=new File(directory,MARKER+".pending");try{
  try(java.nio.channels.FileChannel out=java.nio.channels.FileChannel.open(pending.toPath(),StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){java.nio.ByteBuffer buffer=java.nio.ByteBuffer.wrap(data);while(buffer.hasRemaining())out.write(buffer);out.force(true);}
  if(!Arrays.equals(markerBytes(directory),expected))throw new IOException("准备期间迁移记录已改变，原记录保留，请重试");Files.move(pending.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
 }finally{try{Files.deleteIfExists(pending.toPath());}catch(Exception ignored){}}
 if(!Arrays.equals(markerBytes(directory),data))throw new IOException("迁移记录写入校验失败，请重试");}
 static String prepare(Context c,TaskUi.Progress progress)throws Exception{
  StorageAccess access=new StorageAccess(c);AppDatabase app=AppDatabase.get(c);int written=0,unchanged=0,failed=0;List<String> errors=new ArrayList<>();Map<String,String> identities=new HashMap<>();long progressAt=0;
  try(Cursor q=app.getReadableDatabase().rawQuery("SELECT MIN(id),volume,folder_key FROM media WHERE deleted=0 AND offline=0 GROUP BY volume,folder_key",null)){
   while(q.moveToNext()){check(progress);try{synchronized(SidecarManager.LOCK){Models.MediaItem m=app.getMedia(q.getLong(0));StorageAccess.Ref dir=access.resolved(access.directory(m));if(dir.file==null)throw new IOException("请开启统一文件授权");if(access.recoverFor(dir,MARKER)>0)throw new IOException("上次准备尚未恢复，请检查目录权限");
    byte[] original=markerBytes(dir.file);Record record;if(original!=null&&!new String(original,StandardCharsets.UTF_8).trim().startsWith("{")){String obsolete=new String(original,StandardCharsets.UTF_8).trim();if(!obsolete.startsWith("/")&&!new File(obsolete).isAbsolute())throw new IOException("迁移记录无效，请先核对");record=new Record();record.id=UUID.randomUUID().toString();record.original=original;}else{record=read(dir.file);if(record==null){record=new Record();record.id=UUID.randomUUID().toString();}}String actual=dir.file.getCanonicalPath();String other=identities.putIfAbsent(record.id,actual);if(other!=null&&!other.equals(actual))throw new IOException("发现重复目录标识："+other+" 与 "+actual+"，已保留原记录供核对");record.paths.add(dir.file.getAbsolutePath());record.paths.add(dir.file.getCanonicalPath());record.files=new JSONObject();Map<Long,String> hashes=new LinkedHashMap<>();
    try(Cursor rows=app.getReadableDatabase().rawQuery("SELECT id,name FROM media WHERE volume=? AND folder_key=? AND deleted=0 AND offline=0 ORDER BY name,id",new String[]{q.getString(1),q.getString(2)})){
     while(rows.moveToNext()){check(progress);String name=rows.getString(1);if(progress!=null&&android.os.SystemClock.elapsedRealtime()-progressAt>=250){progressAt=android.os.SystemClock.elapsedRealtime();progress.set("正在校验："+name);}File image=new File(dir.file,name);if(!image.getCanonicalFile().getParentFile().equals(dir.file.getCanonicalFile()))throw new IOException("媒体名称越出目录");java.nio.file.attribute.BasicFileAttributes before=Files.readAttributes(image.toPath(),java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);if(!before.isRegularFile())throw new IOException("媒体不是普通文件："+name);String sha=hash(image,progress);java.nio.file.attribute.BasicFileAttributes after=Files.readAttributes(image.toPath(),java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);if(before.size()!=after.size()||!before.lastModifiedTime().equals(after.lastModifiedTime())||!Objects.equals(before.fileKey(),after.fileKey()))throw new IOException("校验期间媒体发生变化："+name);hashes.put(rows.getLong(0),sha);if(hashes.size()>=128)saveHashes(app.getWritableDatabase(),hashes);}
    }
    saveHashes(app.getWritableDatabase(),hashes);byte[] data=encode(record);if(data.length>MAX_MARKER)throw new IOException("单目录迁移记录过大");if(!Arrays.equals(markerBytes(dir.file),record.original))throw new IOException("准备期间迁移记录已改变，原记录保留，请重试");if(Arrays.equals(record.original,data))unchanged++;else{writeRecord(dir.file,data,record.original);written++;}
   }}catch(Exception e){check(progress);failed++;if(errors.size()<8)errors.add(SidecarManager.message(e));}}
  }
  return "已更新 "+written+" 个目录，未变化 "+unchanged+" 个，失败 "+failed+" 个。历史路径已保留。请先导出图库备份，再将隐藏记录、媒体和 XMP 一起迁移。"+(errors.isEmpty()?"":"\n\n"+String.join("\n",errors));
 }
 static void saveHashes(SQLiteDatabase db,Map<Long,String> hashes){if(hashes.isEmpty())return;db.beginTransactionNonExclusive();try(android.database.sqlite.SQLiteStatement statement=db.compileStatement("UPDATE media SET hash=? WHERE id=?")){for(Map.Entry<Long,String> row:hashes.entrySet()){statement.bindString(1,row.getValue());statement.bindLong(2,row.getKey());statement.executeUpdateDelete();}db.setTransactionSuccessful();hashes.clear();}finally{db.endTransaction();}}
 static void missing(SQLiteDatabase db,long id,String proof,boolean strict){if(strict||proof!=null&&proof.matches("[0-9a-f]{64}"))db.execSQL("UPDATE media SET uri=? WHERE id=?",new Object[]{"offline:migration-proof/"+id,id});}
 static final class Located {File dir;Record record;}
 static final class Index {final Map<String,List<Located>> paths=new HashMap<>(),ids=new HashMap<>();final Set<String> visited=new HashSet<>();int unreadable,invalid;
  void add(File dir,Record record)throws Exception{Located l=new Located();l.dir=dir;l.record=record;if(record.id!=null)ids.computeIfAbsent(record.id,k->new ArrayList<>()).add(l);for(String path:record.paths){String k;try{k=key(path);}catch(Exception unsupportedHistoricalPath){continue;}List<Located> list=paths.computeIfAbsent(k,x->new ArrayList<>());if(!list.contains(l))list.add(l);}}
  Located find(String path,String id)throws Exception{List<Located> list=id==null?paths.get(path):ids.get(id);if(list==null)return null;if(list.size()>1)throw new IOException("发现同一迁移目录的多个副本，无法安全选择："+path+"。当前图库未替换，请核对重复目录或迁移记录。");return list.get(0);}
 }
 static Index search(Collection<File> roots,TaskUi.Progress p)throws Exception{
  Index index=new Index();Deque<File> pending=new ArrayDeque<>(roots);
  while(!pending.isEmpty()){check(p);File directory=pending.removeLast();if(Files.isSymbolicLink(directory.toPath())&&!roots.contains(directory))continue;File dir=directory.getAbsoluteFile();if(!index.visited.add(dir.getCanonicalPath()))continue;if(index.visited.size()>250000)throw new IOException("迁移目录数量超出本次处理范围，当前图库未替换");if(!dir.isDirectory()||!dir.canRead()){index.unreadable++;continue;}if(p!=null&&index.visited.size()%100==0)p.set("正在自动查找迁移目录："+index.visited.size());try{Record record=read(dir);if(record!=null){record.files=new JSONObject();index.add(dir,record);}}catch(Exception e){index.invalid++;}
   File[] children=dir.listFiles(f->f.isDirectory()&&!Files.isSymbolicLink(f.toPath()));if(children==null){index.unreadable++;continue;}Collections.addAll(pending,children);
  }return index;
 }
 static List<File> roots(Context c)throws Exception{LinkedHashMap<String,File> roots=new LinkedHashMap<>();File primary=StoragePaths.root("primary");roots.put(primary.getCanonicalPath(),primary);for(File file:c.getExternalFilesDirs(null))if(file!=null){String path=file.getAbsolutePath();int at=path.indexOf(File.separator+"Android"+File.separator);if(at>0){File root=new File(path.substring(0,at));roots.put(root.getCanonicalPath(),root);}}StorageAccess access=new StorageAccess(c);for(Uri grant:access.roots())try{StorageAccess.Ref ref=access.resolved(new StorageAccess.Ref(android.provider.DocumentsContract.buildDocumentUriUsingTree(grant,android.provider.DocumentsContract.getTreeDocumentId(grant)),null));if(ref.file!=null)roots.put(ref.file.getCanonicalPath(),ref.file);}catch(Exception ignored){}return new ArrayList<>(roots.values());}
 static Map<String,File> discover(File root)throws Exception{Index index=search(Collections.singletonList(root),null);Map<String,File> found=new LinkedHashMap<>();for(String path:index.paths.keySet())found.put(path,index.find(path,null).dir);return found;}
 static void writeManifest(Context c,SQLiteDatabase db,JsonWriter w)throws Exception{
  w.name("migration").beginArray();boolean supported=false;try(Cursor cols=db.rawQuery("PRAGMA table_info(media)",null)){while(cols.moveToNext())if("volume".equals(cols.getString(1)))supported=true;}
  if(c!=null&&supported){StorageAccess access=new StorageAccess(c);try(Cursor rows=db.rawQuery("SELECT MIN(id),volume,folder_key FROM media WHERE deleted=0 AND offline=0 GROUP BY volume,folder_key",null)){while(rows.moveToNext()){Record record=null;String relative=null;try(Cursor source=db.rawQuery("SELECT path,uri,relative_path,document_parent FROM media WHERE id=?",new String[]{rows.getString(0)})){if(source.moveToFirst()){Models.MediaItem m=new Models.MediaItem();m.path=source.getString(0);m.uri=source.getString(1);m.relativePath=source.getString(2);relative=m.relativePath;m.documentParent=source.getString(3);m.volume=rows.getString(1);StorageAccess.Ref ref=access.resolved(access.directory(m));if(ref.file!=null)record=read(ref.file);}}catch(Exception unavailable){continue;}if(record==null||record.id==null)continue;String folder=relative!=null&&relative.trim().isEmpty()?"":rows.getString(2);w.beginObject().name("folder").value(rows.getString(1)+"|"+folder).name("record").value(new String(encode(record),StandardCharsets.UTF_8)).endObject();}}}
  w.endArray();
 }
 static void readManifest(JsonReader reader,SQLiteDatabase db)throws Exception{db.execSQL("CREATE TABLE IF NOT EXISTS migration_snapshot(folder TEXT PRIMARY KEY,record TEXT NOT NULL)");reader.beginArray();while(reader.hasNext()){String folder=null,record=null;reader.beginObject();while(reader.hasNext()){String name=reader.nextName();if(name.equals("folder"))folder=reader.nextString();else if(name.equals("record"))record=reader.nextString();else reader.skipValue();}reader.endObject();if(folder==null||record==null||record.length()>MAX_MARKER)throw new IOException("备份迁移信息无效");Record checked=decode(record.getBytes(StandardCharsets.UTF_8));if(checked.id==null)throw new IOException("备份缺少目录标识");db.execSQL("INSERT INTO migration_snapshot(folder,record) VALUES(?,?)",new Object[]{folder,record});}reader.endArray();}
 static String key(String path)throws Exception{
  String normalized=path.replace('\\','/').replaceAll("/+$","");
  if(normalized.matches("/storage/emulated/[0-9]+(/.*)?"))return "primary|"+normalized.replaceFirst("^/storage/emulated/[0-9]+/?","");
  if(normalized.startsWith("/sdcard"))return "primary|"+normalized.substring(7).replaceFirst("^/","");
  String primary=StoragePaths.root("primary").getCanonicalPath().replace('\\','/'),actual=new File(path).getCanonicalPath().replace('\\','/');
  if(actual.equals(primary)||actual.startsWith(primary+"/"))return "primary|"+(actual.equals(primary)?"":actual.substring(primary.length()+1));
  return SmartValues.folderKey(normalized);
 }
 static String rewrite(String text,Map<String,String> map){
  List<String> keys=new ArrayList<>(map.keySet());keys.sort((a,b)->Integer.compare(b.length(),a.length()));
  for(String from:keys)if(text.equals(from)||text.startsWith(from+"/"))return map.get(from)+text.substring(from.length());
  try{if(text.startsWith("{")){JSONObject o=new JSONObject(text);Iterator<String> it=o.keys();while(it.hasNext()){String name=it.next();Object v=o.get(name);if(v instanceof String)o.put(name,rewrite((String)v,map));else if(v instanceof JSONObject||v instanceof JSONArray)o.put(name,new org.json.JSONTokener(rewrite(v.toString(),map)).nextValue());}return o.toString();}
   if(text.startsWith("[")){JSONArray a=new JSONArray(text);for(int i=0;i<a.length();i++){Object v=a.get(i);if(v instanceof String)a.put(i,rewrite((String)v,map));else if(v instanceof JSONObject||v instanceof JSONArray)a.put(i,new org.json.JSONTokener(rewrite(v.toString(),map)).nextValue());}return a.toString();}
  }catch(Exception ignored){}return text;
 }
 static void apply(Context c,JSONObject backup,File root)throws Exception{apply(c,backup,search(Collections.singletonList(root),null),null);}
 static void applyAuto(Context c,JSONObject backup,TaskUi.Progress p)throws Exception{if(android.os.Build.VERSION.SDK_INT>=30&&!StorageAccess.allFilesAccess())throw new IOException("请先开启当前空间的统一文件授权，再执行自动文件夹迁移");apply(c,backup,search(roots(c),p),p);}
 static void apply(Context c,JSONObject backup,Index index,TaskUi.Progress progress)throws Exception{
  File stage=new File(backup.getString("stage")).getCanonicalFile(),allowed=new File(c.getCacheDir(),"restore-staging").getCanonicalFile();if(!stage.isFile()||!stage.getPath().startsWith(allowed.getPath()+File.separator))throw new IOException("备份预览已失效");
  SQLiteDatabase db=SQLiteDatabase.openDatabase(stage.getPath(),null,SQLiteDatabase.OPEN_READWRITE);int matched=0,missing=0,verified=0;Map<String,String> mappings=new LinkedHashMap<>(),rewrites=new HashMap<>();String organization=backup.optString("organization",null);
  try{db.execSQL("CREATE TABLE IF NOT EXISTS migration_snapshot(folder TEXT PRIMARY KEY,record TEXT NOT NULL)");db.beginTransaction();try{db.execSQL("UPDATE media SET scan_token=0");String last=null;Record expected=null;Located location=null;
   try(Cursor q=db.rawQuery("SELECT id,volume,folder_key,name,size,relative_path,uri,hash FROM media WHERE deleted=0 ORDER BY volume,folder_key,id",null)){
    while(q.moveToNext()){check(progress);String old=q.getString(1)+"|"+((q.getString(5)!=null&&q.getString(5).trim().isEmpty())?"":q.getString(2));if(!old.equals(last)){last=old;expected=null;try(Cursor proof=db.rawQuery("SELECT record FROM migration_snapshot WHERE folder=?",new String[]{old})){if(proof.moveToFirst())expected=decode(proof.getString(0).getBytes(StandardCharsets.UTF_8));}location=expected==null?null:index.find(old,expected.id);if(location!=null){String dest=key(location.dir.getPath());mappings.put(old,dest);if(expected!=null)for(String path:expected.paths)mappings.put(path,location.dir.getPath());else for(String path:location.record.paths)mappings.put(path,location.dir.getPath());}}
     File dir=location==null?null:location.dir;
     String sha=q.getString(7);boolean hasProof=sha!=null&&sha.matches("[0-9a-f]{64}");File image=dir==null?null:new File(dir,q.getString(3));if(image==null||!image.getCanonicalFile().getParentFile().equals(dir.getCanonicalFile())||!image.isFile()||Files.isSymbolicLink(image.toPath())||image.length()!=q.getLong(4)){missing(db,q.getLong(0),sha,true);missing++;continue;}
     if(!hasProof){missing(db,q.getLong(0),sha,true);missing++;continue;}if(hasProof){java.nio.file.attribute.BasicFileAttributes before=Files.readAttributes(image.toPath(),java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);String actual=hash(image,progress);java.nio.file.attribute.BasicFileAttributes after=Files.readAttributes(image.toPath(),java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);if(!before.lastModifiedTime().equals(after.lastModifiedTime())||before.size()!=after.size()||!Objects.equals(before.fileKey(),after.fileKey()))throw new IOException("校验期间媒体发生变化，当前图库未替换："+image.getName());if(!sha.equals(actual)){missing(db,q.getLong(0),sha,true);missing++;continue;}verified++;}
     String destination=key(dir.getPath());int split=destination.indexOf('|');String volume=destination.substring(0,split),folder=destination.substring(split+1);ContentValues v=new ContentValues();v.put("volume",volume);v.put("folder_key",FolderUtils.normalize(folder));v.put("relative_path",folder.isEmpty()?"":folder+"/");v.put("path",image.getAbsolutePath());v.put("uri",Uri.fromFile(image).toString());v.putNull("document_parent");v.put("sidecar_key",LibrarySchema.key(volume,folder,q.getString(3)));v.put("scan_token",-55);db.update("media",v,"id=?",new String[]{q.getString(0)});matched++;if(progress!=null&&matched%100==0)progress.set("已核对 "+matched+" 项，未匹配 "+missing+" 项");
    }
   }
   for(String[] field:new String[][]{{"albums","rule_json"},{"bookmarks","spec"},{"custom_media_order","scope"},{"folder_covers","folder"}}){try(Cursor rows=db.rawQuery("SELECT rowid,"+field[1]+" FROM "+field[0],null)){while(rows.moveToNext()){String before=rows.getString(1);if(before==null)continue;String cacheKey=field[0]+"|"+before;String after=rewrites.get(cacheKey);if(after==null){after=rewrite(before,mappings);if(field[0].equals("custom_media_order"))after=CustomOrder.scope(LibraryQuery.parse(after));rewrites.put(cacheKey,after);}if(!before.equals(after))db.execSQL("UPDATE "+(field[0].equals("custom_media_order")||field[0].equals("folder_covers")?"OR REPLACE ":"")+field[0]+" SET "+field[1]+"=? WHERE rowid=?",new Object[]{after,rows.getLong(0)});}}}
   try(Cursor rows=db.rawQuery("SELECT id,volume,path FROM folder_rules",null)){while(rows.moveToNext()){String before=rows.getString(1)+"|"+rows.getString(2),after=rewrite(before,mappings);if(!after.equals(before)){int split=after.indexOf('|');db.execSQL("UPDATE OR REPLACE folder_rules SET volume=?,path=? WHERE id=?",new Object[]{after.substring(0,split),after.substring(split+1),rows.getLong(0)});}}}
   if(organization!=null){JSONObject org=new JSONObject(organization),changed=new JSONObject();Iterator<String> it=org.keys();while(it.hasNext()){String name=it.next();changed.put(name.startsWith("folderPin:")?"folderPin:"+rewrite(name.substring(10),mappings):name,org.get(name));}organization=changed.toString();}
   check(progress);db.delete("folders",null,null);db.delete("scan_state",null,null);db.setTransactionSuccessful();
  }finally{db.endTransaction();}}finally{db.close();}
  if(organization!=null)backup.put("organization",organization);backup.put("migrationMatched",matched).put("migrationMissing",missing).put("migrationVerified",verified).put("migrationUnreadable",index.unreadable).put("migrationInvalid",index.invalid);
 }
}
