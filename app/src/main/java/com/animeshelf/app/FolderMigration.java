package com.animeshelf.app;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.util.JsonReader;
import android.util.JsonWriter;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.json.*;

/** Migration work is explicit. Ordinary scans never traverse storage or hash media. */
final class FolderMigration {
 static final String MARKER=".AnimeShelf.ini";
 static final int MAX_MARKER=16*1024*1024;
 private static final int HASH_THREADS=4;
 private static final int HASH_BATCH=64;
 private static final int HASH_BUFFER_BYTES=128*1024;
 static void check(TaskUi.Progress p)throws Exception{if(p!=null&&p.cancelled)throw new IOException("操作已停止，当前图库未替换");if(Thread.currentThread().isInterrupted())throw new IOException("操作已停止，当前图库未替换");}
 static String hash(File file,TaskUi.Progress p,byte[] buffer)throws Exception{MessageDigest sha=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(file)){int n;long read=0,last=android.os.SystemClock.elapsedRealtime();while((n=in.read(buffer))!=-1){check(p);sha.update(buffer,0,n);read+=n;long now=android.os.SystemClock.elapsedRealtime();if(p!=null&&now-last>=500){last=now;p.set("正在校验："+file.getName()+" · "+Ui.size(read)+" / "+Ui.size(file.length()));}}}return FileOperations.hex(sha.digest());}
 private static ExecutorService newHashPool(){
  AtomicInteger seq=new AtomicInteger(1);
  return Executors.newFixedThreadPool(HASH_THREADS,runnable->{
   Thread thread=new Thread(runnable,"migration-hash-"+seq.getAndIncrement());
   thread.setDaemon(true);
   return thread;
  });
 }
 private static <T> List<T> computeBatch(List<Callable<T>> tasks,TaskUi.Progress progress,ExecutorService pool)throws Exception{
  List<T> results=new ArrayList<>(tasks.size());
  if(tasks.size()==1){
   check(progress);
   results.add(tasks.get(0).call());
   return results;
  }
  List<Future<T>> futures=new ArrayList<>(tasks.size());
  for(Callable<T> task:tasks)futures.add(pool.submit(task));
  try{
   for(Future<T> future:futures){
    check(progress);
    results.add(future.get());
   }
   return results;
  }catch(InterruptedException interrupted){
   cancelAll(futures);
   Thread.currentThread().interrupt();
   check(progress);
   throw interrupted;
  }catch(ExecutionException failed){
   cancelAll(futures);
   check(progress);
   Throwable cause=failed.getCause();
   if(cause instanceof Exception ex)throw ex;
   if(cause instanceof Error err)throw err;
   throw new IOException(cause);
  }catch(Exception cancelled){
   cancelAll(futures);
   throw cancelled;
  }
 }
 private static <T> void cancelAll(List<Future<T>> futures){
  for(Future<T> future:futures)future.cancel(true);
 }
 private record PrepareCandidate(long id,String name,File image) {}
 private record ApplyCandidate(long id,String name,long size,String sha,File directory,String destinationVolume,String destinationFolder,File image) {}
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
  StorageAccess access=new StorageAccess(c);AppDatabase app=AppDatabase.get(c);int written=0,unchanged=0,failed=0;List<String> errors=new ArrayList<>();Map<String,String> identities=new HashMap<>();AtomicLong progressAt=new AtomicLong(0);
  ExecutorService pool=newHashPool();
  ThreadLocal<byte[]> buffers=ThreadLocal.withInitial(()->new byte[HASH_BUFFER_BYTES]);
  try(Cursor q=app.getReadableDatabase().rawQuery("SELECT MIN(id),volume,folder_key FROM media WHERE deleted=0 AND offline=0 GROUP BY volume,folder_key",null)){
   while(q.moveToNext()){
    check(progress);
    long sampleId=q.getLong(0);
    String volume=q.getString(1),folderKey=q.getString(2);
    try{
     StorageAccess.Ref dir;
     File canonicalDir;
     Record record;
     synchronized(SidecarManager.LOCK){
      Models.MediaItem m=app.getMedia(sampleId);
      dir=access.resolved(access.directory(m));
      if(dir.file==null)throw new IOException("请开启统一文件授权");
      if(access.recoverFor(dir,MARKER)>0)throw new IOException("上次准备尚未恢复，请检查目录权限");
      byte[] original=markerBytes(dir.file);
      if(original!=null&&!new String(original,StandardCharsets.UTF_8).trim().startsWith("{")){
       String obsolete=new String(original,StandardCharsets.UTF_8).trim();
       if(!obsolete.startsWith("/")&&!new File(obsolete).isAbsolute())throw new IOException("迁移记录无效，请先核对");
       record=new Record();record.id=UUID.randomUUID().toString();record.original=original;
      }else{
       record=read(dir.file);
       if(record==null){record=new Record();record.id=UUID.randomUUID().toString();}
      }
      canonicalDir=dir.file.getCanonicalFile();
      String actual=canonicalDir.getPath();
      String other=identities.putIfAbsent(record.id,actual);
      if(other!=null&&!other.equals(actual))throw new IOException("发现重复目录标识："+other+" 与 "+actual+"，已保留原记录供核对");
      record.paths.add(dir.file.getAbsolutePath());
      record.paths.add(actual);
      record.files=new JSONObject();
     }
     Map<Long,String> hashes=new LinkedHashMap<>();
     List<PrepareCandidate> batch=new ArrayList<>(HASH_BATCH);
     try(Cursor rows=app.getReadableDatabase().rawQuery("SELECT id,name FROM media WHERE volume=? AND folder_key=? AND deleted=0 AND offline=0 ORDER BY name,id",new String[]{volume,folderKey})){
      while(rows.moveToNext()){
       check(progress);
       String name=rows.getString(1);
       batch.add(new PrepareCandidate(rows.getLong(0),name,new File(dir.file,name)));
       if(batch.size()>=HASH_BATCH){
        flushPrepareBatch(app.getWritableDatabase(),canonicalDir,batch,hashes,progress,progressAt,pool,buffers);
        batch.clear();
       }
      }
     }
     if(!batch.isEmpty()){
      flushPrepareBatch(app.getWritableDatabase(),canonicalDir,batch,hashes,progress,progressAt,pool,buffers);
      batch.clear();
     }
     saveHashes(app.getWritableDatabase(),hashes);
     byte[] data=encode(record);
     if(data.length>MAX_MARKER)throw new IOException("单目录迁移记录过大");
     synchronized(SidecarManager.LOCK){
      if(!Arrays.equals(markerBytes(dir.file),record.original))throw new IOException("准备期间迁移记录已改变，原记录保留，请重试");
      if(Arrays.equals(record.original,data))unchanged++;
      else{writeRecord(dir.file,data,record.original);written++;}
     }
    }catch(Exception e){check(progress);failed++;if(errors.size()<8)errors.add(SidecarManager.message(e));}
   }
  }finally{
   pool.shutdownNow();
   buffers.remove();
  }
  return "已更新 "+written+" 个目录，未变化 "+unchanged+" 个，失败 "+failed+" 个。历史路径已保留。请先导出图库备份，再将隐藏记录、媒体和 XMP 一起迁移。"+(errors.isEmpty()?"":"\n\n"+String.join("\n",errors));
 }
 private static void flushPrepareBatch(SQLiteDatabase db,File canonicalDir,List<PrepareCandidate> batch,Map<Long,String> hashes,
   TaskUi.Progress progress,AtomicLong progressAt,ExecutorService pool,ThreadLocal<byte[]> buffers)throws Exception{
  List<Callable<String>> tasks=new ArrayList<>(batch.size());
  for(PrepareCandidate item:batch){
   tasks.add(()->{
    check(progress);
    if(progress!=null){
     long now=android.os.SystemClock.elapsedRealtime();
     long prev=progressAt.get();
     if(now-prev>=250&&progressAt.compareAndSet(prev,now))progress.set("正在校验："+item.name());
    }
    if(!item.image().getCanonicalFile().getParentFile().equals(canonicalDir))throw new IOException("媒体名称越出目录");
    BasicFileAttributes before=Files.readAttributes(item.image().toPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
    if(!before.isRegularFile())throw new IOException("媒体不是普通文件："+item.name());
    String sha=hash(item.image(),progress,buffers.get());
    BasicFileAttributes after=Files.readAttributes(item.image().toPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
    if(before.size()!=after.size()||!before.lastModifiedTime().equals(after.lastModifiedTime())||!Objects.equals(before.fileKey(),after.fileKey()))
     throw new IOException("校验期间媒体发生变化："+item.name());
    return sha;
   });
  }
  List<String> computed=computeBatch(tasks,progress,pool);
  for(int i=0;i<batch.size();i++){
   check(progress);
   hashes.put(batch.get(i).id(),computed.get(i));
   if(hashes.size()>=128)saveHashes(db,hashes);
  }
 }
 static void saveHashes(SQLiteDatabase db,Map<Long,String> hashes){if(hashes.isEmpty())return;db.beginTransactionNonExclusive();try(SQLiteStatement statement=db.compileStatement("UPDATE media SET hash=? WHERE id=?")){for(Map.Entry<Long,String> row:hashes.entrySet()){statement.bindString(1,row.getValue());statement.bindLong(2,row.getKey());statement.executeUpdateDelete();}db.setTransactionSuccessful();hashes.clear();}finally{db.endTransaction();}}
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
 static List<String[]> readManifestEntries(JsonReader reader)throws Exception{
  List<String[]> entries=new ArrayList<>();
  Set<String> seen=new HashSet<>();
  reader.beginArray();
  while(reader.hasNext()){
   String folder=null,record=null;
   reader.beginObject();
   while(reader.hasNext()){
    String name=reader.nextName();
    if(name.equals("folder"))folder=reader.nextString();
    else if(name.equals("record"))record=reader.nextString();
    else reader.skipValue();
   }
   reader.endObject();
   if(folder==null||record==null||record.length()>MAX_MARKER||!seen.add(folder))throw new IOException("备份迁移信息无效");
   Record checked=decode(record.getBytes(StandardCharsets.UTF_8));
   if(checked.id==null)throw new IOException("备份缺少目录标识");
   entries.add(new String[]{folder,record});
  }
  reader.endArray();
  return entries;
 }
 static void writeMigrationSnapshot(SQLiteDatabase db,List<String[]> entries){
  db.execSQL("CREATE TABLE IF NOT EXISTS migration_snapshot(folder TEXT PRIMARY KEY,record TEXT NOT NULL)");
  if(entries==null||entries.isEmpty())return;
  try(SQLiteStatement insert=db.compileStatement("INSERT INTO migration_snapshot(folder,record) VALUES(?,?)")){
   for(String[] entry:entries){
    insert.bindString(1,entry[0]);
    insert.bindString(2,entry[1]);
    insert.executeInsert();
   }
  }
 }
 static void readManifest(JsonReader reader,SQLiteDatabase db)throws Exception{
  writeMigrationSnapshot(db,readManifestEntries(reader));
 }
 static String key(String path)throws Exception{
  String normalized=path.replace('\\','/').replaceAll("/+$","");
  if(normalized.matches("/storage/emulated/[0-9]+(/.*)?"))return "primary|"+normalized.replaceFirst("^/storage/emulated/[0-9]+/?","");
  if(normalized.startsWith("/sdcard"))return "primary|"+normalized.substring(7).replaceFirst("^/","");
  String primary=StoragePaths.root("primary").getCanonicalPath().replace('\\','/'),actual=new File(path).getCanonicalPath().replace('\\','/');
  if(actual.equals(primary)||actual.startsWith(primary+"/"))return "primary|"+(actual.equals(primary)?"":actual.substring(primary.length()+1));
  return SmartValues.folderKey(normalized);
 }
 static String rewrite(String text,Map<String,String> map){
  if(text==null||map==null||map.isEmpty())return text;
  List<String> keys=sortedKeys(map);
  return rewrite(text,map,keys);
 }
 private static List<String> sortedKeys(Map<String,String> map){
  List<String> keys=new ArrayList<>(map.keySet());
  keys.sort((a,b)->Integer.compare(b.length(),a.length()));
  return keys;
 }
 private static String rewrite(String text,Map<String,String> map,List<String> keys){
  if(text==null)return null;
  for(String from:keys)if(text.equals(from)||text.startsWith(from+"/"))return map.get(from)+text.substring(from.length());
  try{
   if(text.startsWith("{")){
    JSONObject o=new JSONObject(text);
    return rewriteJsonObject(o,map,keys)?o.toString():text;
   }
   if(text.startsWith("[")){
    JSONArray a=new JSONArray(text);
    return rewriteJsonArray(a,map,keys)?a.toString():text;
   }
  }catch(Exception ignored){}
  return text;
 }
 private static boolean rewriteJsonObject(JSONObject o,Map<String,String> map,List<String> keys)throws JSONException{
  boolean changed=false;
  Iterator<String> it=o.keys();
  while(it.hasNext()){
   String name=it.next();
   Object v=o.get(name);
   if(v instanceof String s){
    String updated=rewrite(s,map,keys);
    if(!s.equals(updated)){o.put(name,updated);changed=true;}
   }else if(v instanceof JSONObject child){
    if(rewriteJsonObject(child,map,keys))changed=true;
   }else if(v instanceof JSONArray child){
    if(rewriteJsonArray(child,map,keys))changed=true;
   }
  }
  return changed;
 }
 private static boolean rewriteJsonArray(JSONArray a,Map<String,String> map,List<String> keys)throws JSONException{
  boolean changed=false;
  for(int i=0;i<a.length();i++){
   Object v=a.get(i);
   if(v instanceof String s){
    String updated=rewrite(s,map,keys);
    if(!s.equals(updated)){a.put(i,updated);changed=true;}
   }else if(v instanceof JSONObject child){
    if(rewriteJsonObject(child,map,keys))changed=true;
   }else if(v instanceof JSONArray child){
    if(rewriteJsonArray(child,map,keys))changed=true;
   }
  }
  return changed;
 }
 static void apply(Context c,JSONObject backup,File root)throws Exception{apply(c,backup,search(Collections.singletonList(root),null),null);}
 static void applyAuto(Context c,JSONObject backup,TaskUi.Progress p)throws Exception{if(android.os.Build.VERSION.SDK_INT>=30&&!StorageAccess.allFilesAccess())throw new IOException("请先开启当前空间的统一文件授权，再执行自动文件夹迁移");apply(c,backup,search(roots(c),p),p);}
 static void apply(Context c,JSONObject backup,Index index,TaskUi.Progress progress)throws Exception{
  File stage=LibraryBackup.stageFile(c,backup);
  int[] counts=new int[2]; // [0]=matched, [1]=missing
  Map<String,String> mappings=new LinkedHashMap<>();
  Map<String,String> scopeMappings=new HashMap<>();
  try(SQLiteDatabase db=SQLiteDatabase.openDatabase(stage.getPath(),null,SQLiteDatabase.OPEN_READWRITE)){
   db.execSQL("CREATE TABLE IF NOT EXISTS migration_snapshot(folder TEXT PRIMARY KEY,record TEXT NOT NULL)");
   db.beginTransaction();
   ExecutorService pool=newHashPool();
   ThreadLocal<byte[]> buffers=ThreadLocal.withInitial(()->new byte[HASH_BUFFER_BYTES]);
   try{
    db.execSQL("UPDATE media SET scan_token=0,uri='restored://media/'||id WHERE deleted=0");
    String last=null,destinationVolume=null,destinationFolder=null;
    File directory=null;
    List<ApplyCandidate> batch=new ArrayList<>(HASH_BATCH);
    // A bind can change both sort keys. Keep the original order across CursorWindow refills.
    db.execSQL("CREATE TEMP TABLE migration_inputs AS SELECT id FROM media WHERE deleted=0 ORDER BY volume,folder_key,id");
    try(Cursor rows=db.rawQuery("SELECT m.id,m.volume,m.folder_key,m.name,m.size,m.relative_path,m.hash"
      +" FROM migration_inputs i JOIN media m ON m.id=i.id ORDER BY i.rowid",null)){
     while(rows.moveToNext()){
      check(progress);
      long id=rows.getLong(0),size=rows.getLong(4);
      String name=rows.getString(3),relative=rows.getString(5),sha=rows.getString(6);
      String old=rows.getString(1)+"|"+(relative!=null&&relative.trim().isEmpty()?"":rows.getString(2));
      if(!old.equals(last)){
       last=old;
       Record expected=null;
       try(Cursor proof=db.rawQuery("SELECT record FROM migration_snapshot WHERE folder=?",new String[]{old})){
        if(proof.moveToFirst())expected=decode(proof.getString(0).getBytes(StandardCharsets.UTF_8));
       }
       Located found=expected==null?null:index.find(old,expected.id);
       directory=found==null?null:found.dir.getCanonicalFile();
       if(directory!=null){
        String key=key(directory.getPath());
        int split=key.indexOf('|');
        destinationVolume=key.substring(0,split);
        destinationFolder=key.substring(split+1);
        mappings.put(old,key);
        for(String path:expected.paths)mappings.put(path,directory.getPath());
       }
       scopeMappings.put(old,mappings.getOrDefault(old,old));
      }
      if(directory==null){
       if(backup.optInt("archiveVersion")<3)missing(db,id,sha,true);
       counts[1]++;continue;
      }
      if(name.isEmpty()||name.contains("/")||name.contains("\\")||!BackupMedia.validDigest(sha)){
       missing(db,id,sha,true);counts[1]++;continue;
      }
      batch.add(new ApplyCandidate(id,name,size,sha,directory,destinationVolume,destinationFolder,new File(directory,name)));
      if(batch.size()>=HASH_BATCH){
       flushApplyBatch(db,batch,counts,progress,pool,buffers);
       batch.clear();
      }
     }
    }finally{db.execSQL("DROP TABLE temp.migration_inputs");}
    if(!batch.isEmpty()){
     flushApplyBatch(db,batch,counts,progress,pool,buffers);
     batch.clear();
    }
    rewriteScopes(db,backup,mappings,progress,scopeMappings);
    check(progress);
    db.delete("folders",null,null);db.delete("scan_state",null,null);
    db.setTransactionSuccessful();
   }finally{
    pool.shutdownNow();
    buffers.remove();
    db.endTransaction();
   }
  }
  backup.put("migrationMatched",counts[0]).put("migrationMissing",counts[1]).put("migrationVerified",counts[0])
    .put("migrationUnreadable",index.unreadable).put("migrationInvalid",index.invalid);
 }
 private static void flushApplyBatch(SQLiteDatabase db,List<ApplyCandidate> batch,int[] counts,
   TaskUi.Progress progress,ExecutorService pool,ThreadLocal<byte[]> buffers)throws Exception{
  List<Callable<String>> tasks=new ArrayList<>(batch.size());
  for(ApplyCandidate item:batch){
   tasks.add(()->{
    check(progress);
    if(!item.directory().equals(item.image().getCanonicalFile().getParentFile())||!item.image().isFile())return null;
    return BackupMedia.verifyFile(item.image(),item.size(),progress,buffers.get());
   });
  }
  List<String> digests=computeBatch(tasks,progress,pool);
  for(int i=0;i<batch.size();i++){
   check(progress);
   ApplyCandidate item=batch.get(i);
   String actual=digests.get(i);
   if(actual==null||!item.sha().equals(actual)){
    missing(db,item.id(),item.sha(),true);
    counts[1]++;
    continue;
   }
   BackupMedia.bind(db,item.id(),item.name(),item.destinationVolume(),item.destinationFolder(),
     Uri.fromFile(item.image()).toString(),item.image().getAbsolutePath(),item.image().lastModified());
   counts[0]++;
   if(progress!=null&&counts[0]%100==0)progress.set("已核对 "+counts[0]+" 项，未匹配 "+counts[1]+" 项");
  }
 }

 // OR REPLACE may remove later rows. Close each page before editing and seek by
 // the last rowid, so changing a scope cannot reorder a live cursor or shift offsets.
 private record ScopeRow(long id,String value) {}
 private static void visitScopes(SQLiteDatabase db,String table,String expression,TaskUi.Progress progress,
                                 java.util.function.Consumer<ScopeRow> writer)throws Exception{
  String sql="SELECT rowid,"+expression+" FROM "+table;
  final int pageSize=128;
  List<ScopeRow> page=new ArrayList<>(pageSize);
  String[] args=null;
  while(true){
   check(progress);
   page.clear();
   try(Cursor rows=db.rawQuery(sql+(args==null?"":" WHERE rowid>?")+" ORDER BY rowid LIMIT "+pageSize,args)){
    while(rows.moveToNext())page.add(new ScopeRow(rows.getLong(0),rows.getString(1)));
   }
   for(ScopeRow row:page){
    check(progress);
    writer.accept(row);
   }
   if(page.size()<pageSize)return;
   args=new String[]{Long.toString(page.get(page.size()-1).id())};
  }
 }

 static void rewriteScopes(SQLiteDatabase db,JSONObject backup,Map<String,String> mappings)throws Exception{
  rewriteScopes(db,backup,mappings,null);
 }
 static void rewriteScopes(SQLiteDatabase db,JSONObject backup,Map<String,String> mappings,TaskUi.Progress progress)throws Exception{
   rewriteScopes(db,backup,mappings,progress,mappings);
 }
 static void rewriteScopes(SQLiteDatabase db,JSONObject backup,Map<String,String> mappings,TaskUi.Progress progress,
                           Map<String,String> scopeMappings)throws Exception{
   ImageScopeArchive.rewrite(db,backup,scopeMappings);
   if(mappings.isEmpty())return;
   List<String> keys=sortedKeys(mappings);
   Map<String,String> rewrites=new HashMap<>();
   String organization=backup.optString("organization",null);
   for(String[] field:new String[][]{{"albums","rule_json"},{"bookmarks","spec"},{"custom_media_order","scope"},{"folder_covers","folder"}}){
    String updateSql="UPDATE "+(field[0].equals("custom_media_order")||field[0].equals("folder_covers")?"OR REPLACE ":"")+field[0]+" SET "+field[1]+"=? WHERE rowid=?";
    try(SQLiteStatement update=db.compileStatement(updateSql)){
     visitScopes(db,field[0],field[1],progress,row->{
      String before=row.value();if(before==null)return;
      String cacheKey=field[0]+"|"+before;
      String after=rewrites.get(cacheKey);
      if(after==null){
       after=rewrite(before,mappings,keys);
       if(field[0].equals("custom_media_order"))after=CustomOrder.scope(LibraryQuery.parse(after));
       rewrites.put(cacheKey,after);
      }
      if(!before.equals(after)){
       update.bindString(1,after);
       update.bindLong(2,row.id());
       update.executeUpdateDelete();
      }
     });
    }
   }
   try(SQLiteStatement update=db.compileStatement("UPDATE OR REPLACE folder_rules SET volume=?,path=? WHERE id=?")){
    visitScopes(db,"folder_rules","volume||'|'||path",progress,row->{
     String before=row.value(),after=rewrite(before,mappings,keys);
     if(!after.equals(before)){
      int split=after.indexOf('|');
      update.bindString(1,after.substring(0,split));
      update.bindString(2,after.substring(split+1));
      update.bindLong(3,row.id());
      update.executeUpdateDelete();
     }
    });
   }
   if(organization!=null){
    check(progress);
    JSONObject org=new JSONObject(organization),changed=new JSONObject();
    Iterator<String> it=org.keys();
    while(it.hasNext()){
     String name=it.next();Object value=org.get(name);
     if("folderOrder".equals(name)&&value instanceof String)value=rewrite((String)value,mappings,keys);
     changed.put(name.startsWith("folderPin:")?"folderPin:"+rewrite(name.substring(10),mappings,keys):name,value);
    }
    backup.put("organization",changed.toString());
   }
 }
}
