package com.animeshelf.app;

import com.animeshelf.app.hidden.HiddenStorage;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.DocumentsContract;
import org.json.*;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** File pairs and their library records advance through one durable journal. */
public class FileOperations {
    static final String RECOVERABLE="status IN('STAGING','COMMITTED','PURGING') AND operation IN('COPY','MOVE','RENAME','TRASH','RESTORE','PURGE','EDIT_IMAGE')";
    private static final String HIDDEN_TRANSFER_TARGET = "不能将文件移动或复制到隐藏媒体内部目录";
    static long journalGeneration;
    final Context context;public final AppDatabase db;public final StorageAccess storage;
    final TransferDirectories directories;
    private static final int MAX_PUBLICATION_CACHE=512;
    private static final ConcurrentHashMap<String,Boolean> publicationSupport=new ConcurrentHashMap<>();
    private final Set<String> unavailableMoves=new HashSet<>();
    private final Set<String> mediaChanges=new LinkedHashSet<>();
    interface Checkpoint{void reached(String point,long job)throws Exception;}
    private static final Checkpoint NOOP_CHECKPOINT=(point,job)->{};
    Checkpoint checkpoint=NOOP_CHECKPOINT;
    String taskItem="",expectedSource;
    String stackCopyTask;
    final Set<Long> movingStacks=new HashSet<>();
    private static final int BUFFER_SIZE=256*1024;
    boolean bulk;
    boolean isolateConvergence;
    public void setBulk(boolean bulk){this.bulk=bulk;}
    private byte[] ioBuffer;
    private byte[] buffer(){int target=bulk?4*BUFFER_SIZE:BUFFER_SIZE;if(ioBuffer==null||ioBuffer.length!=target)ioBuffer=new byte[target];return ioBuffer;}
    public FileOperations(Context c){context=c.getApplicationContext();db=AppDatabase.get(c);storage=new StorageAccess(c);directories=new TransferDirectories(storage);}
    boolean nativeMovesAvailable(){return LocalFileMove.available();}
    LocalFileMove.Outcome moveLocalOutcome(File source,File target)throws IOException{
        return LocalFileMove.moveOutcome(source,target);
    }
    LocalFileMove.Outcome moveVacant(File source,File target)throws IOException{
        return LocalFileMove.moveWhenVacant(source,target);
    }
    private boolean moveLocal(File source,File target)throws IOException{
        return moveLocalOutcome(source,target)==LocalFileMove.Outcome.MOVED;
    }
    private enum LocalMoveResult { MOVED_NATIVE, MOVED_FALLBACK, UNAVAILABLE }
    private LocalMoveResult moveLocalDetailed(StorageAccess.Ref source,StorageAccess.Ref target,
                                              JSONObject expected,boolean allowFallback)throws Exception{
        checkFileState(source,expected);
        LocalFileMove.Outcome result=moveLocalOutcome(source.file,target.file);
        if(result==LocalFileMove.Outcome.MOVED)return LocalMoveResult.MOVED_NATIVE;
        if(result!=LocalFileMove.Outcome.UNSUPPORTED_NO_REPLACE||!allowFallback)return LocalMoveResult.UNAVAILABLE;
        checkFileState(source,expected);
        storage.requireOrdinaryLocation(target,HIDDEN_TRANSFER_TARGET);
        return moveVacant(source.file,target.file)==LocalFileMove.Outcome.MOVED
                ?LocalMoveResult.MOVED_FALLBACK:LocalMoveResult.UNAVAILABLE;
    }
    private JSONObject verifyFallbackMove(StorageAccess.Ref source,StorageAccess.Ref target,
                                          JSONObject expected)throws Exception{
        JSONObject actual=fileState(target);
        if(!actual.has("owner")||actual.getLong("size")!=expected.getLong("size")
                ||!actual.getString("modified").equals(expected.getString("modified"))||exists(source)){
            throw new IOException("移动后无法核对文件，已保留供核对");
        }
        actual.remove("identity");
        return actual;
    }
    private void recordMediaChanges(JSONObject data,boolean moved){
        for(String key:moved?new String[]{"oldPath","newPath"}:new String[]{"newPath"}){
            recordMediaChange(data.optString(key));
        }
        if(mediaChanges.size()>=128)flushMediaChanges();
    }
    private void recordMediaChange(String path){
        if(path.startsWith("/storage/")&&!path.contains("/Android/data/")&&!HiddenStorage.isHiddenRelativePath(path))
            mediaChanges.add(path);
    }
    public void flushMediaChanges(){
        if(mediaChanges.isEmpty())return;
        String[] paths=mediaChanges.toArray(new String[0]);
        mediaChanges.clear();
        try{android.media.MediaScannerConnection.scanFile(context,paths,null,null);}
        catch(RuntimeException unavailable){android.util.Log.w("AnimeShelf","System media scan unavailable",unavailable);}
    }
    InputStream input(StorageAccess.Ref r)throws Exception{r=storage.resolved(r);return r.file==null?context.getContentResolver().openInputStream(r.uri):new FileInputStream(r.file);}
    OutputStream output(StorageAccess.Ref r)throws Exception{r=storage.resolved(r);return r.file==null?context.getContentResolver().openOutputStream(r.uri,"rwt"):new FileOutputStream(r.file);}
    String digest(StorageAccess.Ref r)throws Exception{
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        try(InputStream in=input(r)){if(in==null)throw new IOException("无法读取文件");byte[] b=buffer();int n;while((n=in.read(b))!=-1){if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("已取消");sha.update(b,0,n);}}
        return hex(sha.digest());
    }
    static String hex(byte[] h){return StorageAccess.hex(h);}
    JSONObject fileState(StorageAccess.Ref ref)throws Exception{
        JSONObject state=new JSONObject();
        if(ref.file!=null){
            java.nio.file.attribute.BasicFileAttributes attrs=java.nio.file.Files.readAttributes(
                    ref.file.toPath(),java.nio.file.attribute.BasicFileAttributes.class,java.nio.file.LinkOption.NOFOLLOW_LINKS);
            if(!attrs.isRegularFile())throw new IOException("文件位置已变化，已保留文件");
            state.put("identity",String.valueOf(attrs.fileKey())+"|"+attrs.creationTime())
                    .put("owner",attrs.fileKey()==null?attrs.creationTime().toString():attrs.fileKey().toString())
                    .put("modified",attrs.lastModifiedTime().toString()).put("size",attrs.size());
        }else if("com.android.externalstorage.documents".equals(ref.uri.getAuthority())){
            try(android.os.ParcelFileDescriptor fd=context.getContentResolver().openFileDescriptor(ref.uri,"r")){
                if(fd==null)throw new FileNotFoundException(ref.uri.toString());
                android.system.StructStat stat=android.system.Os.fstat(fd.getFileDescriptor());
                if(android.system.OsConstants.S_ISREG(stat.st_mode))
                    state.put("owner",stat.st_dev+":"+stat.st_ino).put("modified",Long.toString(stat.st_mtime)).put("size",stat.st_size);
            }
        }
        return state;
    }
    public JSONObject sourceSnapshot(Models.MediaItem media)throws Exception{
        File path=new File(media.path==null?"":media.path);
        if(path.isFile())return fileState(new StorageAccess.Ref(null,path));
        StorageAccess.Ref ref=storage.resolved(new StorageAccess.Ref(Uri.parse(media.uri),null));
        JSONObject state=fileState(ref);
        return state.has("owner")?state:proof(ref);
    }
    public void requireSourceSnapshot(Models.MediaItem media,String expected)throws Exception{
        if(expected==null)throw new IOException("任务缺少源文件身份，请重新选择文件");
        compareProof(new JSONObject(expected),sourceSnapshot(media));
    }
    JSONObject proof(StorageAccess.Ref original)throws Exception{
        StorageAccess.Ref ref=storage.resolved(original);
        JSONObject before=fileState(ref);
        String hash=digest(ref);
        JSONObject after=fileState(ref);
        compareProof(before,after);
        return after.put("sha256",hash);
    }
    private JSONObject createdProof(StorageAccess.Ref original)throws Exception{
        StorageAccess.Ref ref=storage.resolved(original);
        JSONObject state=fileState(ref);
        if(ref.file!=null&&state.getLong("size")==0)return state.put("sha256",StorageAccess.hash(new byte[0]));
        return proof(ref);
    }
    static void compareProof(JSONObject expected,JSONObject actual)throws Exception{
        if(expected==null)throw new IOException("旧任务缺少文件归属校验，文件已保留，请人工核对");
        compareAttributes(expected,actual);
        if(expected.has("sha256")&&!expected.getString("sha256").equals(actual.optString("sha256")))
            throw new IOException("任务文件已变化，文件已保留，请核对后处理");
    }
    private static void compareAttributes(JSONObject expected,JSONObject actual)throws Exception{
        for(String key:new String[]{"identity","owner","modified","size"}){
            if(expected.has(key)&&!String.valueOf(expected.get(key)).equals(String.valueOf(actual.opt(key))))
                throw new IOException("任务文件已变化，文件已保留，请核对后处理");
        }
    }
    void checkFileState(StorageAccess.Ref original,JSONObject expected)throws Exception{
        StorageAccess.Ref ref=storage.resolved(original);
        if(ref.file!=null||expected.has("owner"))compareAttributes(expected,fileState(ref));
    }
    private JSONObject proofIfPresent(StorageAccess.Ref original)throws Exception{
        StorageAccess.Ref ref=storage.resolved(original);
        try{return proof(ref);}
        catch(java.nio.file.NoSuchFileException missing){return null;}
        catch(FileNotFoundException missing){
            if(ref.file==null||java.nio.file.Files.notExists(ref.file.toPath()))return null;
            throw missing;
        }
    }
    private void deleteVerified(StorageAccess.Ref original,JSONObject checked)throws Exception{
        StorageAccess.Ref ref=storage.resolved(original);
        try{
            // The pair was hashed at this checkpoint. Recheck local identity and attributes
            // before unlinking. Opaque providers need another read because they lack a local identity.
            if(ref.file!=null)checkFileState(ref,checked);
            else{
                JSONObject current=proofIfPresent(ref);
                if(current==null)return;
                compareProof(checked,current);
            }
            storage.delete(ref);
        }catch(java.nio.file.NoSuchFileException alreadyRemoved){}
        catch(FileNotFoundException missing){
            if(ref.file!=null&&!java.nio.file.Files.notExists(ref.file.toPath()))throw missing;
        }
    }
    private boolean exists(StorageAccess.Ref ref)throws Exception{
        if(ref.file==null)return proofIfPresent(ref)!=null;
        try{Files.readAttributes(ref.file.toPath(),java.nio.file.attribute.BasicFileAttributes.class,java.nio.file.LinkOption.NOFOLLOW_LINKS);return true;}
        catch(java.nio.file.NoSuchFileException missing){return false;}
    }
    private void rollback(long job,JSONObject data)throws Exception{
        Map<StorageAccess.Ref,JSONObject> verified=new LinkedHashMap<>();
        for(String key:new String[]{"destImage","destXmp","tempImage","tempXmp"})if(data.has(key)){
            if(key.equals("destImage")&&data.optBoolean("renamedImage"))continue;
            if(key.startsWith("dest")){
                String temporary="temp"+key.substring(4);
                if(data.has(temporary)&&exists(storage.fromToken(data.getString(temporary))))continue;
            }
            StorageAccess.Ref ref=storage.fromToken(data.getString(key));
            if(!exists(ref))continue;
            JSONObject expected=data.optJSONObject(key+"Proof");
            JSONObject actual;
            if(data.optBoolean(key+"Writing")&&expected!=null&&expected.has("owner")){
                actual=fileState(ref);
                compareAttributes(new JSONObject().put("owner",expected.getString("owner")),actual);
                if(key.startsWith("dest")&&actual.optLong("size")>0)verifyPartial(data,key,ref,actual);
            }else{
                actual=proof(ref);
                compareProof(expected,actual);
            }
            verified.put(ref,actual);
        }
        if(data.optBoolean("renamedImage"))undoRename(job,data);
        for(Map.Entry<StorageAccess.Ref,JSONObject> file:verified.entrySet())deleteVerified(file.getKey(),file.getValue());
        directories.clear();
    }
    private void verifyPartial(JSONObject data,String key,StorageAccess.Ref target,JSONObject targetState)throws Exception{
        JSONObject sourceState=data.optJSONObject(key+"InputState");
        if(sourceState==null||!sourceState.has("owner"))
            throw new IOException("无法确认未完成文件的内容，已保留文件供核对");
        StorageAccess.Ref source=storage.fromToken(data.getString(key+"Input"));
        checkFileState(source,sourceState);
        byte[] partial=buffer(),original=new byte[partial.length];
        try(InputStream written=input(target);DataInputStream input=new DataInputStream(input(source))){
            if(written==null)throw new IOException("无法核对未完成文件");
            int count;
            while((count=written.read(partial))!=-1){
                input.readFully(original,0,count);
                for(int i=0;i<count;i++)if(partial[i]!=original[i])
                    throw new IOException("未完成文件包含外部修改，已保留文件供核对");
            }
        }
        checkFileState(target,targetState);
        checkFileState(source,sourceState);
    }
    private void undoRename(long job,JSONObject data)throws Exception{
        StorageAccess.Ref source=storage.fromToken(data.getString("sourceImage"));
        StorageAccess.Ref target=storage.fromToken(data.getString("destImage"));
        JSONObject expected=data.getJSONObject("destImageProof");
        if(exists(source)){
            JSONObject restored=data.optJSONObject("rollbackImageProof");
            checkFileState(source,restored!=null?restored:expected);
            if(exists(target))throw new IOException("源和目标均有文件，已保留供核对");
            return;
        }
        LocalMoveResult result=moveLocalDetailed(target,source,expected,!data.optBoolean("archive"));
        if(result==LocalMoveResult.UNAVAILABLE)
            throw new IOException("无法安全恢复原文件位置，请核对源目录和目标目录");
        if(result==LocalMoveResult.MOVED_FALLBACK){
            data.put("rollbackImageProof",verifyFallbackMove(target,source,expected));
            updatePayload(job,data);
        }else checkFileState(source,expected);
    }
    void removeVerifiedSources(JSONObject data)throws Exception{
        removeVerifiedSources(data,false);
    }
    private JSONObject verifiedFreshLocalSource(StorageAccess.Ref original,JSONObject expectedProof){
        try{
            StorageAccess.Ref ref=storage.resolved(original);
            if(ref.file==null)return null;
            JSONObject current=fileState(ref);
            compareAttributes(expectedProof,current);
            return expectedProof;
        }catch(Exception changedOrMissing){
            return null;
        }
    }
    private void removeVerifiedSources(JSONObject data,boolean allowFreshStateFastPath)throws Exception{
        boolean fastPath=allowFreshStateFastPath&&getClass()==FileOperations.class;
        Map<StorageAccess.Ref,JSONObject> removable=new LinkedHashMap<>();
        for(String key:new String[]{"sourceImage","sourceXmp"})if(!data.isNull(key)){
            if(key.equals("sourceImage")&&data.optBoolean("renamedImage"))continue;
            if(key.equals("sourceXmp")&&(data.optBoolean("retainSourceXmp")||hasRemainingXmpPeer(data)))continue;
            StorageAccess.Ref ref=storage.fromToken(data.getString(key));
            String expectedHash=key.equals("sourceImage")
                    ?data.getString("imageHash")
                    :data.optString("sourceXmpHash",data.getString("xmpHash"));
            JSONObject expectedProof=data.optJSONObject(key+"Proof");
            JSONObject actual=null;
            if(fastPath&&ref.file!=null&&expectedProof!=null&&expectedProof.has("owner")
                    &&expectedProof.has("modified")&&expectedProof.has("size")
                    &&expectedHash.equals(expectedProof.optString("sha256"))){
                actual=verifiedFreshLocalSource(ref,expectedProof);
            }
            if(actual==null){
                actual=proofIfPresent(ref);
                if(actual==null)continue;
                if(!expectedHash.equals(actual.getString("sha256")))
                    throw new IOException("原文件在复制后发生变化，已保留原文件和目标文件，请核对后处理");
                if(expectedProof!=null)compareProof(expectedProof,actual);
            }
            removable.put(ref,actual);
        }
        for(Map.Entry<StorageAccess.Ref,JSONObject> file:removable.entrySet()){
            StorageAccess.Ref ref=file.getKey();
            StorageAccess.Ref parent=ref.file==null?null:new StorageAccess.Ref(null,ref.file.getParentFile());
            if(parent!=null)directories.get(parent);
            deleteVerified(ref,file.getValue());
            if(parent!=null)directories.changed(parent,ref.file.getName(),null);
        }
    }
    private boolean hasRemainingXmpPeer(JSONObject data)throws Exception{
        if(!data.optBoolean("canonicalSourceXmp"))return false;
        return directories.get(storage.fromToken(data.getString("sourceDirectory"))).sharesCanonicalXmp(data.getString("oldName"));
    }
    private static final class Copied {
        final long size;
        final JSONObject sourceProof;
        Copied(long size,JSONObject sourceProof){this.size=size;this.sourceProof=sourceProof;}
    }
    private Copied copySource(StorageAccess.Ref from,StorageAccess.Ref to,TaskUi.Progress progress,boolean syncOutput)throws Exception{
        StorageAccess.Ref source=storage.resolved(from);
        JSONObject before=fileState(source);
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        long size=0;
        try(InputStream in=input(source);OutputStream out=output(to)){
            if(in==null||out==null)throw new IOException("无法打开源文件或目标文件");
            byte[] buffer=buffer();
            int read;
            while((read=in.read(buffer))!=-1){
                if(progress!=null)progress.check();
                sha.update(buffer,0,read);out.write(buffer,0,read);size+=read;
            }
            out.flush();
            if(syncOutput&&out instanceof FileOutputStream)((FileOutputStream)out).getFD().sync();
        }
        JSONObject after=fileState(source);
        compareProof(before,after);
        if(after.has("size")&&after.getLong("size")!=size)throw new IOException("复制时源文件大小已变化");
        return new Copied(size,after.put("sha256",hex(sha.digest())));
    }
    private JSONObject verifyCopy(Copied source,StorageAccess.Ref destination)throws Exception{
        JSONObject target=proof(destination);
        if(!source.sourceProof.getString("sha256").equals(target.getString("sha256")))
            throw new IOException("复制校验失败，原文件已保留");
        return target;
    }
    private String publicationCacheKey(StorageAccess.Ref dir){
        String token=dir.token();
        return getClass()==FileOperations.class?token:getClass().getName()+"\n"+token;
    }
    private boolean canPublish(StorageAccess.Ref dir)throws Exception{
        if(dir.file==null||!nativeMovesAvailable())return false;
        String cacheKey=publicationCacheKey(dir);
        Boolean cached=publicationSupport.get(cacheKey);
        if(cached!=null)return cached;
        File probe=Files.createTempFile(dir.file.toPath(),".animeshelf-",".part").toFile();
        File result=new File(dir.file,probe.getName()+".probe");
        boolean supported=false;
        try{
            supported=moveLocal(probe,result);
            if(publicationSupport.size()>=MAX_PUBLICATION_CACHE)publicationSupport.clear();
            publicationSupport.put(cacheKey,supported);
            return supported;
        }finally{
            Files.deleteIfExists((supported?result:probe).toPath());
        }
    }
    private StorageAccess.Ref executePlannedRename(StorageAccess.Ref image,StorageAccess.Ref source,StorageAccess.Ref dest,
                                                   StorageAccess.Ref target,JSONObject expected,String route,
                                                   String name,long job,JSONObject payload)throws Exception{
        LocalMoveResult result;
        try{result=moveLocalDetailed(image,target,expected,!payload.optBoolean("archive"));}
        catch(TargetConflict conflict){clearRenameIntent(job,payload);throw conflict;}
        if(result==LocalMoveResult.UNAVAILABLE){
            unavailableMoves.add(route);
            clearRenameIntent(job,payload);
            return null;
        }
        if(result==LocalMoveResult.MOVED_FALLBACK){
            payload.put("destImageProof",verifyFallbackMove(image,target,expected));
            updatePayload(job,payload);
        }else checkFileState(target,expected);
        directories.changed(source,image.file.getName(),null);
        directories.changed(dest,name,target);
        checkpoint.reached("IMAGE_CREATED",job);
        checkpoint.reached("IMAGE_COPIED",job);
        return target;
    }
    private void clearRenameIntent(long job,JSONObject payload){
        payload.remove("renamedImage");payload.remove("destImage");payload.remove("destImageProof");
        updatePayload(job,payload);
    }
    private StorageAccess.Ref writeMember(StorageAccess.Ref from,StorageAccess.Ref dest,StorageAccess.Ref capabilityDir,String name,String mime,
            String key,long modified,String localPath,long job,JSONObject payload,TaskUi.Progress progress,boolean durableDeleteSource)throws Exception{
        boolean publish=canPublish(capabilityDir);
        boolean fastBulkCopy=bulk&&!durableDeleteSource;
        String stageName=publish?".animeshelf-"+UUID.randomUUID()+".part":name;
        String writingKey=(publish?"temp":"dest")+key;
        String finalKey="dest"+key;
        if(publish)directories.get(dest);
        StorageAccess.Ref stage=storage.create(dest,stageName,mime);
        directories.changed(dest,stageName,stage);
        payload.put(writingKey,stage.token()).put(writingKey+"Proof",createdProof(stage)).put(writingKey+"Writing",true);
        if(!publish)payload.put(writingKey+"Input",from.token()).put(writingKey+"InputState",fileState(storage.resolved(from)));
        updatePayload(job,payload);
        checkpoint.reached(key.equals("Image")?"IMAGE_CREATED":"XMP_CREATED",job);
        Copied copied=copySource(from,stage,progress,!fastBulkCopy);
        if(key.equals("Image"))payload.put("imageSize",copied.size);
        if(modified>0)preserveModified(stage,localPath,modified);
        JSONObject verified;
        if(fastBulkCopy){
            StorageAccess.Ref resolvedStage=storage.resolved(stage);
            JSONObject stageState=fileState(resolvedStage);
            if(stageState.has("size")){
                if(stageState.getLong("size")!=copied.size)
                    throw new IOException("复制校验失败，原文件已保留");
                verified=stageState.put("sha256",copied.sourceProof.getString("sha256"));
            }else{
                verified=verifyCopy(copied,stage);
            }
        }else{
            verified=verifyCopy(copied,stage);
        }
        payload.put(writingKey+"Proof",verified).remove(writingKey+"Writing");
        payload.remove(writingKey+"Input");payload.remove(writingKey+"InputState");
        payload.put("source"+key+"Proof",copied.sourceProof)
                .put(key.equals("Image")?"imageHash":"xmpHash",verified.getString("sha256"));
        if(publish){
            StorageAccess.Ref target=new StorageAccess.Ref(null,new File(dest.file,name));
            verified.remove("identity");
            if(directories.get(dest).named(name)!=null)throw new TargetConflict("目标已有同名文件，未覆盖："+name);
            payload.put(finalKey,target.token()).put(finalKey+"Proof",verified);
            updatePayload(job,payload);
            try{
                if(!moveLocal(stage.file,target.file))throw new IOException("目标目录无法安全提交暂存文件，请重试");
            }catch(TargetConflict conflict){
                payload.remove(finalKey);payload.remove(finalKey+"Proof");updatePayload(job,payload);
                throw conflict;
            }
            checkFileState(target,verified);
            payload.remove(writingKey);payload.remove(writingKey+"Proof");
            directories.changed(dest,stageName,null);
            directories.changed(dest,name,target);
            stage=target;
        }
        if(!(fastBulkCopy&&publish&&checkpoint==NOOP_CHECKPOINT)){
            updatePayload(job,payload);
        }
        if(key.equals("Image"))checkpoint.reached("IMAGE_COPIED",job);
        return stage;
    }
    long journal(long id,String op,StorageAccess.Ref src,StorageAccess.Ref dest,JSONObject payload){
        return journal(id,op,src,dest,payload,"STAGING");
    }
    long journal(long id,String op,StorageAccess.Ref src,StorageAccess.Ref dest,JSONObject payload,String status){
        return journal(id,op,src.token(),dest.token(),payload,status);
    }
    private long journal(long id,String op,String sourceToken,String destToken,JSONObject payload,String status){
        ContentValues v=new ContentValues();v.put("media_id",id);v.put("operation",op);v.put("status",status);
        v.put("source",sourceToken);v.put("destination",destToken);v.put("payload",payload.toString());
        long job=db.getWritableDatabase().insertOrThrow("file_journal",null,v);
        journalGeneration++;
        return job;
    }
    void state(long id,String status){db.getWritableDatabase().execSQL("UPDATE file_journal SET status=? WHERE id=?",new Object[]{status,id});journalGeneration++;}
    public static final class TargetConflict extends IOException {
        public TargetConflict(String message){super(message);}
    }
    static final class SkipItemException extends IOException {
        SkipItemException(String message){super(message);}
    }
    void requireUnique(Map<String,StorageAccess.Ref> files,String name)throws Exception{
        if(StorageAccess.named(files,name)!=null)throw new TargetConflict("目标已有同名图片："+name);
    }
    String numberedName(StorageAccess.Ref directory,String original)throws Exception{
        TransferDirectories.Listing listing=directories.get(directory);
        String base=SidecarManager.baseName(original);
        String extension=original.substring(base.length());
        for(int suffix=1;suffix<=100000;suffix++){
            String candidate=base+" ("+suffix+")";
            String name=candidate+extension;
            if(!listing.occupiedStem(candidate)&&listing.named(name)==null&&listing.named(name+".xmp")==null)return name;
        }
        throw new IOException("目标目录没有可用的编号名称");
    }
    public Models.MediaItem transfer(Models.MediaItem m,StorageAccess.Ref dest,String name,boolean move,boolean trash,TaskUi.Progress p)throws Exception{
        if(m==null)throw new IOException("图片记录已不存在，请刷新后重试");
        synchronized(SidecarManager.LOCK){
            Models.MediaItem current=db.getMedia(m.id);
            long id=transferLocked(current,dest,name,move,trash?1:0,trash?"TRASH":move?"MOVE":"COPY",p);
            if(move&&current.stackId>0)new StackRepository(db).reconcile();
            return db.getMedia(id);
        }
    }
    long transferLocked(Models.MediaItem m,StorageAccess.Ref dest,String name,boolean move,int targetState,String operation,TaskUi.Progress p)throws Exception{
        return transferLocked(m,dest,name,move,targetState,operation,p,null);
    }
    private long transferLocked(Models.MediaItem m,StorageAccess.Ref dest,String name,boolean move,int targetState,String operation,TaskUi.Progress p,JSONObject archiveRecord)throws Exception{
        String legacyTrashUri=archiveRecord==null?null:archiveRecord.optString("oldUri",null);
        if(m==null)throw new IOException("图片记录已不存在，请刷新后重试");
        // Read all three guards for this file in the same SQLite snapshot.
        int sourceState;
        try(Cursor q=db.getReadableDatabase().rawQuery(
                "SELECT m.deleted,j.status,EXISTS(SELECT 1 FROM hidden_records h WHERE h.media_id=m.id AND h.state<>1) "
                +"FROM media m LEFT JOIN file_journal j ON j.media_id=m.id AND "
                +"((j.operation='PURGE' AND j.status='PURGING') OR j.status IN('STAGING','COMMITTED')) WHERE m.id=? LIMIT 1",
                new String[]{""+m.id})){
            if(!q.moveToFirst())throw new IOException("图片记录已不存在，请刷新后重试");
            if(!q.isNull(1)){
                if("PURGING".equals(q.getString(1)))
                    throw new IOException("此图片已开始永久清理，请先完成剩余清理");
                throw new IOException("此图片有未完成的文件任务，请先恢复任务后重试");
            }
            sourceState=q.getInt(0);
            if(q.getInt(2)!=0)throw new IOException("图片有未完成的隐藏操作，请在隐藏媒体中重试");
        }
        if(name.isEmpty()||name.contains("/")||name.contains("\\")||name.equals(".")||name.equals(".."))throw new IOException("文件名无效");
        if(sourceState==1&&!"RESTORE".equals(operation))throw new IOException("请先从回收站恢复所选媒体");
        boolean hiddenRename = m.hidden && move && "RENAME".equals(operation);
        if (targetState == 0 && !hiddenRename)
            dest = storage.requireOrdinaryLocation(dest, HIDDEN_TRANSFER_TARGET);
        if(m.hidden&&move){
            com.animeshelf.app.hidden.HiddenRepository hidden=new com.animeshelf.app.hidden.HiddenRepository(db);
            if(targetState==1){archiveHidden(m,true,p);return m.id;}
            if(expectedSource!=null)requireSourceSnapshot(m,expectedSource);
            if(p!=null)p.check();
            SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransactionNonExclusive();
            try{
                if(hiddenRename)hidden.renameHiddenMedia(m,name);
                else hidden.relocateHiddenMedia(m,dest.file,name);
                finishHiddenTask(m,operation);
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
            return m.id;
        }
        boolean archive=targetState!=0||sourceState==1;
        StorageAccess.Ref source=storage.resolved(storage.directory(m));
        if (targetState != 0) dest=storage.resolved(dest);
        StorageAccess.Ref capabilityDir=dest;
        if(targetState==1&&dest.file!=null&&TrashPurger.root(context).equals(dest.file.getParentFile()))
            capabilityDir=new StorageAccess.Ref(null,dest.file.getParentFile());
        String sourceCanonical=SidecarManager.canonicalName(m),sourceFull=SidecarManager.legacyName(m);
        String canonicalName=SidecarManager.baseName(name)+".xmp",fullName=name+".xmp";
        String sourceName=m.hidden?new File(m.path).getName():m.name;
        TransferDirectories.Listing from=directories.get(source,sourceName),to=directories.get(dest);
        // File.toURI() checks directory metadata. Reuse these identities for this transfer only.
        String sourceToken=source.token(),destToken=dest.token();
        File journalDir=storage.journalDir();
        for(String sidecar:new String[]{sourceCanonical,sourceFull}){
            String key=StorageAccess.hash((sourceToken+"/"+sidecar).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if(new File(journalDir,key+".json").isFile())throw new IOException("此图片上次元数据保存尚未完成，请先恢复保存后再操作文件");
        }
        if(move&&targetState==0&&!"TRASH".equals(operation)&&!"RESTORE".equals(operation)
                &&sourceToken.equals(destToken)&&m.name.equals(name)){
            throw new SkipItemException("已在目标目录");
        }
        // A workbench merge keeps independent variants. A matching stem would share
        // the canonical XMP, even when the image extensions differ.
        if(isolateConvergence&&(to.occupiedStem(SidecarManager.baseName(name))||to.named(fullName)!=null))
            throw new TargetConflict("目标已有同名文件或 XMP，未覆盖："+name);
        StorageAccess.Ref existingDestImage=to.named(name);
        if(existingDestImage!=null){
            if(!m.hidden&&!move&&targetState==0&&"COPY".equals(operation)
                    &&!sourceToken.equals(destToken)
                    &&isIdenticalExistingCopy(m,from,to,existingDestImage,sourceCanonical,sourceFull,canonicalName,fullName)){
                throw new SkipItemException("目标已有相同文件");
            }
            throw new TargetConflict("目标已有同名图片："+name);
        }
        StorageAccess.Ref image=from.named(sourceName);
        StorageAccess.Ref canonical=from.named(sourceCanonical),full=sourceFull==null?null:from.named(sourceFull);
        StorageAccess.Ref xmp=SidecarManager.paired(storage,canonical,full);boolean legacy=full!=null&&xmp!=null&&xmp.token().equals(full.token());
        if(image==null)throw new IOException("图片或 XMP 不可读取");
        if(archiveRecord!=null){
            TrashIdentity identity=new TrashIdentity();
            identity.load(archiveRecord);
            identity.verify(this,image,true);
            if(xmp!=null)identity.verify(this,xmp,false);
            identity.requireComplete();
        }
        String targetXmp=legacy?fullName:canonicalName;
        String alternate=legacy?canonicalName:fullName;
        if(to.named(alternate)!=null)
            throw new TargetConflict("目标已有不匹配的 XMP，文件已保留");
        if(expectedSource!=null)requireSourceSnapshot(m,expectedSource);
        long sourceModified=image.file!=null?image.file.lastModified():image.modified;
        long keepModified=archive&&targetState==0&&m.dateModified>0?m.dateModified:sourceModified;
        if(keepModified<=0)throw new IOException("无法核实图片修改时间，已保留原文件，未执行操作");
        Models.MediaItem destination=destinationPath(m,dest,name);
        JSONObject payload=new JSONObject().put("oldUri",m.uri).put("oldPath",m.path).put("oldVolume",m.volume)
            .put("oldRelative",m.relativePath).put("oldName",m.name).put("oldParent",m.documentParent==null?"":m.documentParent)
            .put("newPath",destination.path)
            .put("sourceImage",image.token()).put("sourceXmp",xmp==null?JSONObject.NULL:xmp.token()).put("destName",name).put("archive",archive)
            .put("sourceDirectory",sourceToken).put("canonicalSourceXmp",canonical!=null&&!legacy)
            .put("xmpAbsent",xmp==null).put("taskItem",taskItem).put("oldModified",keepModified);
        StorageAccess.Ref plannedRenameTarget=null;
        JSONObject plannedRenameExpected=null;
        String plannedRenameRoute=null;
        if(move&&keepModified==sourceModified&&image.file!=null&&dest.file!=null&&(!archive||nativeMovesAvailable())){
            String route=sourceToken+"\n"+(capabilityDir==dest?destToken:capabilityDir.token());
            if(!unavailableMoves.contains(route)){
                JSONObject expected=fileState(image);
                if(expectedSource!=null)compareProof(new JSONObject(expectedSource),expected);
                expected.remove("identity");
                if(expected.has("owner")){
                    plannedRenameTarget=new StorageAccess.Ref(null,new File(dest.file,name));
                    plannedRenameExpected=expected;
                    plannedRenameRoute=route;
                    payload.put("renamedImage",true)
                            .put("destImage",plannedRenameTarget.token())
                            .put("destImageProof",plannedRenameExpected);
                }
            }
        }
        long job=journal(m.id,operation,sourceToken,destToken,payload,"STAGING");
        StorageAccess.Ref newImage=null,newXmp=null;boolean committed=false;
        StorageAccess.Ref overwrittenSharedXmp=null;
        String overwrittenSharedXmpName=null;
        byte[] previousSharedXmpBytes=null;
        byte[] mergedSharedXmpBytes=null;
        XmpMerger.MergedResult mergedXmpResult=null;
        String mergedXmpHash=null;
        long mergedXmpSize=0;
        boolean syncMergedSiblings=false;
        try{
            if(p!=null)p.check();
            if(plannedRenameTarget!=null)
                newImage=executePlannedRename(image,source,dest,plannedRenameTarget,plannedRenameExpected,plannedRenameRoute,name,job,payload);
            if(newImage==null){
                String localPath=dest.file!=null?new File(dest.file,name).getPath():destination.path;
                newImage=writeMember(image,dest,capabilityDir,name,m.mime,"Image",keepModified,localPath,job,payload,p,move);
            }
            destination.uri=mediaUri(newImage);
            JSONObject imageProof=payload.getJSONObject("destImageProof");
            if(xmp!=null){
                newXmp=directories.get(dest).named(targetXmp);
                if(newXmp!=null){
                    if(isolateConvergence)throw new TargetConflict("目标已有 XMP，未覆盖："+targetXmp);
                    JSONObject sourceProof=proof(xmp);
                    boolean sameFile=newXmp.token().equals(xmp.token());
                    JSONObject targetProof=sameFile?sourceProof:proof(newXmp);
                    SidecarManager.Job srcJob=sameFile?null:new SidecarManager(context,db).job(m.id);
                    boolean srcDirty=srcJob!=null&&!"SAVED".equals(srcJob.status);
                    if(!sameFile&&(!sourceProof.getString("sha256").equals(targetProof.getString("sha256"))||srcDirty)){
                        // Scenario A & C1: lossless auto-merge differing shared/orphan XMP (including unsaved source DB changes).
                        byte[] sourceBytes=storage.read(xmp,16*1024*1024);
                        byte[] targetBytes=storage.read(newXmp,16*1024*1024);
                        XmpCodec.Data srcData,dstData;
                        try{
                            srcData=XmpCodec.read(sourceBytes);
                            dstData=XmpCodec.read(targetBytes);
                        }catch(Exception parseError){
                            throw new TargetConflict("目标共享 XMP 无法解析，请先核对");
                        }
                        XmpMerger.MergedResult diskMerged=XmpMerger.merge(srcData,sourceBytes,dstData,targetBytes);
                        if(srcDirty){
                            List<String> srcDbTags=new ArrayList<>();
                            for(Models.Tag t:db.getTagsForMedia(m.id))srcDbTags.add(t.name);
                            XmpCodec.Data libData=XmpMerger.fromLibrary(srcDbTags,m.rating,m.favorite);
                            XmpMerger.MergedResult combined=XmpMerger.merge(
                                    XmpMerger.fromLibrary(diskMerged.tags,diskMerged.rating,diskMerged.favorite),
                                    null,libData,null);
                            mergedXmpResult=new XmpMerger.MergedResult(
                                    combined.tags,combined.rating,combined.favorite,
                                    diskMerged.templateBytes,diskMerged.templateParsed);
                        }else{
                            mergedXmpResult=diskMerged;
                        }
                        byte[] mergedBytes=mergedXmpResult.toBytes();
                        if(!Arrays.equals(mergedBytes,targetBytes)){
                            StorageAccess.Ref writtenXmp=storage.saveChecked(dest,targetXmp,newXmp,mergedBytes,targetBytes);
                            overwrittenSharedXmp=writtenXmp;
                            overwrittenSharedXmpName=targetXmp;
                            previousSharedXmpBytes=targetBytes;
                            mergedSharedXmpBytes=mergedBytes;
                            directories.changed(dest,targetXmp,writtenXmp);
                            newXmp=writtenXmp;
                            targetProof=proof(writtenXmp);
                            mergedXmpSize=mergedBytes.length;
                        }else{
                            mergedXmpSize=targetBytes.length;
                        }
                        mergedXmpHash=targetProof.getString("sha256");
                        syncMergedSiblings=true;
                    }
                    payload.put("sharedDestXmp",newXmp.token()).put("sharedDestXmpProof",targetProof)
                            .put("sourceXmpProof",sourceProof)
                            .put("sourceXmpHash",sourceProof.getString("sha256"))
                            .put("xmpHash",targetProof.getString("sha256"));
                    if(sameFile)payload.put("retainSourceXmp",true);
                    updatePayload(job,payload);
                    checkpoint.reached("XMP_CREATED",job);
                }else{
                    newXmp=writeMember(xmp,dest,capabilityDir,targetXmp,"application/rdf+xml","Xmp",0,null,job,payload,p,move);
                }
            }else{
                StorageAccess.Ref existingDestXmp=directories.get(dest).named(targetXmp);
                if(existingDestXmp!=null&&!archive){
                    if(isolateConvergence)throw new TargetConflict("目标已有 XMP，未覆盖："+targetXmp);
                    boolean hasLiveSibling=directories.get(dest).sharesCanonicalXmp(name);
                    byte[] targetBytes=storage.read(existingDestXmp,16*1024*1024);
                    List<String> srcTags=new ArrayList<>();
                    for(Models.Tag t:db.getTagsForMedia(m.id))srcTags.add(t.name);
                    boolean srcHasMeta=!srcTags.isEmpty()||m.rating>0||m.favorite;
                    if(!hasLiveSibling&&!srcHasMeta&&XmpCodec.isEmptyShell(targetBytes)){
                        // Scenario C2 (empty orphan XMP + clean source): remove orphan shell cleanly.
                        storage.delete(existingDestXmp);
                        directories.changed(dest,targetXmp,null);
                        checkpoint.reached("XMP_CREATED",job);
                    }else{
                        // Scenario B (live sibling with shared XMP) or Scenario C (orphan XMP with data): lossless merge.
                        XmpCodec.Data dstData;
                        try{
                            dstData=XmpCodec.read(targetBytes);
                        }catch(Exception parseError){
                            if(!hasLiveSibling&&srcHasMeta){
                                dstData=null;
                            }else{
                                throw new TargetConflict("目标共享 XMP 无法解析，请先核对");
                            }
                        }
                        XmpCodec.Data srcData=XmpMerger.fromLibrary(srcTags,m.rating,m.favorite);
                        mergedXmpResult=dstData==null
                                ?XmpMerger.merge(srcData,null,null,null)
                                :XmpMerger.merge(srcData,null,dstData,targetBytes);
                        StorageAccess.Ref writtenXmp=existingDestXmp;
                        byte[] finalBytes=targetBytes;
                        if(dstData==null||!mergedXmpResult.matchesData(dstData)){
                            finalBytes=mergedXmpResult.toBytes();
                            writtenXmp=storage.saveChecked(dest,targetXmp,existingDestXmp,finalBytes,targetBytes);
                            overwrittenSharedXmp=writtenXmp;
                            overwrittenSharedXmpName=targetXmp;
                            previousSharedXmpBytes=targetBytes;
                            mergedSharedXmpBytes=finalBytes;
                            directories.changed(dest,targetXmp,writtenXmp);
                        }
                        JSONObject targetProof=proof(writtenXmp);
                        newXmp=writtenXmp;
                        mergedXmpHash=targetProof.getString("sha256");
                        mergedXmpSize=finalBytes.length;
                        syncMergedSiblings=true;
                        payload.put("xmpAbsent",false)
                                .put("sharedDestXmp",writtenXmp.token())
                                .put("sharedDestXmpProof",targetProof)
                                .put("xmpHash",mergedXmpHash);
                        updatePayload(job,payload);
                        checkpoint.reached("XMP_CREATED",job);
                    }
                }else{
                    checkpoint.reached("XMP_CREATED",job);
                }
            }
            checkpoint.reached("PAIR_VERIFIED",job);
            if(!payload.optBoolean("renamedImage")){
                JSONObject sourceProof=payload.getJSONObject("sourceImageProof");
                if(expectedSource!=null&&image.file!=null)compareProof(new JSONObject(expectedSource),sourceProof);
                checkFileState(image,sourceProof);
                if(image.file!=null&&image.file.lastModified()!=sourceModified)
                    throw new IOException("源文件修改时间已变化，原文件已保留");
            }
            checkFileState(newImage,imageProof);
            if(xmp!=null){
                checkFileState(xmp,payload.getJSONObject("sourceXmpProof"));
                checkFileState(newXmp,payload.getJSONObject(payload.has("sharedDestXmp")?"sharedDestXmpProof":"destXmpProof"));
            }else if(newXmp!=null&&payload.has("sharedDestXmp")){
                checkFileState(newXmp,payload.getJSONObject("sharedDestXmpProof"));
            }
            Models.MediaItem next=destination;
            next.dateModified=keepModified;
            next.dateCollected=move?m.dateCollected:LibrarySchema.validTime(keepModified);
            long verifiedSize=payload.optLong("imageSize",-1);
            if(verifiedSize<0)verifiedSize=imageProof.optLong("size",-1);
            if(verifiedSize<0)verifiedSize=newImage.size();
            next.size=verifiedSize;
            String scoreDigest=imageProof.optString("sha256",null);
            if(legacyTrashUri!=null&&!legacyTrashUri.equals(m.uri)&&scoreDigest==null
                    &&AssistStore.hasScoresAt(db.getReadableDatabase(),m.id,legacyTrashUri)){
                // Trial 9 kept the score at the original address. A fast rename supplies only file identity.
                try{scoreDigest=digest(newImage);}
                catch(IOException|SecurityException unreadable){scoreDigest=null;}
                if(scoreDigest!=null)checkFileState(newImage,imageProof);
            }
            boolean completeDirectly=checkpoint==NOOP_CHECKPOINT&&(!move||(payload.optBoolean("renamedImage")&&xmp==null));
            boolean[] tagCatalogMutated={false};
            SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
            try{
                if(move){
                    next.id=m.id;
                    ContentValues values=new ContentValues();
                    values.put("uri",next.uri);values.put("path",next.path);
                    values.put("relative_path",next.relativePath);values.put("volume",next.volume);
                    values.put("document_parent",next.documentParent);values.put("folder_key",FolderUtils.normalize(next.relativePath));
                    values.put("sidecar_key",LibrarySchema.key(next.volume,next.relativePath,name));
                    // Listing unchanged columns in SET also maintains their indexes and fires UPDATE OF triggers.
                    boolean locationOnly=!archive&&!m.offline&&"MOVE".equals(operation)&&payload.optBoolean("renamedImage")
                            &&name.equals(m.name)&&verifiedSize==m.size&&keepModified==m.dateModified;
                    if(!locationOnly){
                        values.put("name",name);values.put("sort_name",NaturalNames.key(name));values.put("extension",NaturalNames.extension(name));
                        values.put("offline",0);values.put("date_modified",keepModified);values.put("size",verifiedSize);
                        values.put("deleted",targetState);values.put("trashed_at",targetState==1?System.currentTimeMillis():0);
                    }
                    long imageRev=targetState==0&&!archive&&!m.video&&!m.offline
                            ?ImageSearchIndex.revisionNumber(sql):-1L;
                    if(locationOnly){
                        int updated=sql.update("media",values,
                                "id=? AND uri=? AND name=? AND deleted=0 AND offline=0 AND hidden=0 AND size=? AND date_modified=?",
                                new String[]{""+m.id,m.uri,name,""+verifiedSize,""+keepModified});
                        if(updated!=1)throw new IOException("移动期间图库记录已变化，请刷新后重试");
                    }else sql.update("media",values,"id=?",new String[]{""+m.id});
                    if(targetState==0&&!m.video)
                        ImageSearchIndex.relocateFeatures(sql,m,next,true,keepModified,verifiedSize,imageRev);
                    if(archive&&!m.video)
                        AssistStore.relocateTrashScores(sql,m,next,sourceModified,scoreDigest,legacyTrashUri);
                }else{
                    // Clone the current library snapshot, including technical metadata,
                    // without re-importing an older or externally changed XMP.
                    ContentValues cloned=row(sql,"media","id",m.id);cloned.remove("id");cloned.put("stack_id",0);
                    cloned.put("date_collected",next.dateCollected);
                    cloned.put("hidden",0);cloned.put("offline",0);cloned.put("deleted",0);cloned.put("trashed_at",0);cloned.put("tag_count",0);cloned.put("uri",next.uri);cloned.put("path",next.path);cloned.put("name",name);cloned.put("sort_name",NaturalNames.key(name));cloned.put("extension",NaturalNames.extension(name));cloned.put("relative_path",next.relativePath);cloned.put("volume",next.volume);cloned.put("document_parent",next.documentParent);cloned.put("folder_key",FolderUtils.normalize(next.relativePath));cloned.put("sidecar_key",LibrarySchema.key(next.volume,next.relativePath,name));cloned.put("date_modified",keepModified);cloned.put("size",verifiedSize);cloned.put("created_at",System.currentTimeMillis());
                    try{next.id=sql.insertOrThrow("media",null,cloned);}catch(android.database.sqlite.SQLiteConstraintException conflict){throw new IOException("目标位置已有图库记录，未替换原有标注，请扫描核对后重试",conflict);}
                    if(stackCopyTask!=null&&m.stackId>0)
                        payload.put("copyTask",stackCopyTask).put("copyStack",m.stackId)
                                .put("copyId",next.id).put("copyFolder",StackRepository.key(next));
                    if(targetState==0&&!m.video)
                        ImageSearchIndex.relocateFeatures(sql,m,next,false,keepModified,verifiedSize);
                    sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
                    sql.execSQL("INSERT INTO media_tags(media_id,tag_id,source,confidence,confirmed) SELECT ?,tag_id,source,confidence,confirmed FROM media_tags WHERE media_id=?",new Object[]{next.id,m.id});
                    sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
                    LibrarySchema.bumpLibraryRevision(sql);
                    ContentValues jobState=row(sql,"sidecar_jobs","media_id",m.id);if(jobState==null)jobState=new ContentValues();jobState.put("media_id",next.id);sql.insertOrThrow("sidecar_jobs",null,jobState);
                }
                if(syncMergedSiblings&&mergedXmpResult!=null&&mergedXmpHash!=null){
                    syncMergedMetadataInTransaction(sql,next,mergedXmpResult,mergedXmpHash,newXmp,mergedXmpSize,tagCatalogMutated);
                }
                if(targetState==0)FolderRules.refresh(context,sql,next.id);
                // A receipt is transferable only when it proves these exact bytes.
                ContentValues receipt=xmp==null||syncMergedSiblings?null:row(sql,"sidecar_receipts","media_id",m.id);
                if(receipt!=null&&payload.getString("xmpHash").equals(receipt.getAsString("expected_hash"))&&(xmp.token().equals(receipt.getAsString("target"))||(source.token()+"/"+SidecarManager.baseName(m.name)+".xmp").equals(receipt.getAsString("target")))){
                    receipt.put("media_id",next.id);receipt.put("target",newXmp.token());sql.insertWithOnConflict("sidecar_receipts",null,receipt,SQLiteDatabase.CONFLICT_REPLACE);
                }
                if(completeDirectly&&!move){
                    sql.execSQL("UPDATE file_journal SET status='COMPLETE',payload=? WHERE id=?",new Object[]{payload.toString(),job});
                    journalGeneration++;
                }else{
                    state(job,completeDirectly?"COMPLETE":"COMMITTED");
                }
                sql.setTransactionSuccessful();committed=true;
            }finally{sql.endTransaction();}
            if(tagCatalogMutated[0]){
                TagSearchIndex.invalidate();
                TagCatalogCache.invalidate();
            }
            SidecarManager.locationGeneration++;
            if(completeDirectly){
                recordMediaChanges(payload,move);
                return next.id;
            }
            checkpoint.reached("COMMITTED",job);
            if(move){
                checkFileState(newImage,imageProof);
                if(newXmp!=null)checkFileState(newXmp,payload.getJSONObject(payload.has("sharedDestXmp")?"sharedDestXmpProof":"destXmpProof"));
                removeVerifiedSources(payload,true);
            }
            checkpoint.reached("SOURCE_REMOVED",job);
            state(job,"COMPLETE");recordMediaChanges(payload,move);return next.id;
        }catch(Exception e){
            if(!committed){
                if(overwrittenSharedXmp!=null&&previousSharedXmpBytes!=null){
                    try{
                        StorageAccess.Ref restored=storage.saveChecked(dest,overwrittenSharedXmpName,overwrittenSharedXmp,previousSharedXmpBytes,mergedSharedXmpBytes);
                        directories.changed(dest,overwrittenSharedXmpName,restored);
                    }catch(Exception restoreXmpError){
                        e.addSuppressed(restoreXmpError);
                    }
                }
                try{rollback(job,payload);state(job,"ROLLED_BACK");}catch(Exception cleanup){e.addSuppressed(cleanup);}
            }
            throw e;
        }
    }
    static ContentValues row(SQLiteDatabase sql,String table,String key,long id){try(Cursor c=sql.query(table,null,key+"=?",new String[]{""+id},null,null,null)){if(!c.moveToFirst())return null;ContentValues values=new ContentValues();android.database.DatabaseUtils.cursorRowToContentValues(c,values);return values;}}
    void updatePayload(long job,JSONObject p){db.getWritableDatabase().execSQL("UPDATE file_journal SET payload=? WHERE id=?",new Object[]{p.toString(),job});}
    void preserveModified(StorageAccess.Ref target,String localPath,long expected)throws Exception{
        StorageAccess.Ref actual=storage.resolved(target);File file=actual.file!=null?actual.file:new File(localPath);
        if(file.lastModified()==expected)return;
        if(!file.isFile()||!file.setLastModified(expected)||file.lastModified()!=expected)throw new IOException("目标存储未能保留图片修改时间，原文件已保留。请开启统一文件授权，或改用支持保留时间的本机目录");
    }
    void changeModifiedTime(Models.MediaItem expected,long modified,long epoch)throws Exception{
        synchronized(SidecarManager.LOCK){
            Models.MediaItem current=db.getMedia(expected.id);
            if(FileJobs.epoch(context)!=epoch||!AutoTagStore.same(expected,current)
                    ||!Objects.equals(expected.path,current.path)||current.offline||db.mediaState(expected.id)!=0)
                throw new IOException("媒体记录已变化，请重新打开后重试");
            if(new SidecarManager(context,db).fileTaskPending(current.id))
                throw new IOException("有未完成的文件操作，请先在文件任务中核对");

            File file=current.path==null?null:new File(current.path);
            if(file==null||!file.isFile())file=storage.resolved(storage.fromToken(current.uri)).file;
            if(file==null||!file.isFile()||!file.canWrite())
                throw new IOException("需要可写的本地文件，请检查文件位置和统一文件授权");
            file=file.getCanonicalFile();
            var path=file.toPath();
            FileTime before=Files.getLastModifiedTime(path);
            if(before.toMillis()==modified&&current.dateModified==modified)return;
            if(current.size>0&&current.size!=Files.size(path))
                throw new IOException("文件已变化，请刷新图库后重试");
            boolean sameVersion=before.toMillis()==current.dateModified&&current.size>0;
            boolean written=false;
            try{
                if(before.toMillis()!=modified){
                    Files.setLastModifiedTime(path,FileTime.fromMillis(modified));
                    written=true;
                    if(Files.getLastModifiedTime(path).toMillis()!=modified)
                        throw new IOException("此存储无法保存所选时间，请换一个时间重试");
                }
                SQLiteDatabase sql=db.getWritableDatabase();
                sql.beginTransactionNonExclusive();
                try{
                    ContentValues values=new ContentValues();
                    values.put("date_modified",modified);
                    if(!sameVersion){
                        values.put("analyzed",0);values.put("metadata_done",0);
                        values.putNull("hash");values.putNull("gps_present");
                    }
                    if(sql.update("media",values,"id=? AND deleted=0",new String[]{Long.toString(current.id)})!=1)
                        throw new IOException("无法更新图库中的修改时间");
                    updateTimestampIndexes(sql,current,modified,sameVersion);
                    sql.setTransactionSuccessful();
                }finally{sql.endTransaction();}
            }catch(Exception error){
                if(written)try{Files.setLastModifiedTime(path,before);}
                catch(IOException restore){error.addSuppressed(restore);}
                if(error instanceof java.nio.file.AccessDeniedException)
                    throw new IOException("没有权限修改文件时间，请检查统一文件授权",error);
                throw error;
            }
            recordMediaChange(file.getPath());
        }
        try{ThumbnailLoader.invalidate(context,Collections.singletonList(expected.uri));}
        catch(Exception error){android.util.Log.w("AnimeShelf","Thumbnail refresh unavailable",error);}
        flushMediaChanges();
    }
    private void updateTimestampIndexes(SQLiteDatabase sql,Models.MediaItem item,long modified,boolean sameVersion){
        List<String> tables=new ArrayList<>();
        tables.add("image_search_features");
        for(AssistEngine engine:AssistEngine.values())tables.add(engine.table);
        Object[] oldRevision={modified,item.id,item.uri,item.size,item.dateModified};
        for(String table:tables){
            // A backdated timestamp must not reactivate cached data from an older revision.
            sql.execSQL("UPDATE "+table+" SET modified=-1 WHERE media_id=? AND uri=? AND modified=?",
                    new Object[]{item.id,item.uri,modified});
            if(sameVersion)sql.execSQL("UPDATE "+table+" SET modified=? WHERE media_id=? AND uri=? AND bytes=? AND modified=?",oldRevision);
        }
        sql.execSQL("UPDATE duplicate_checks SET modified=-1 WHERE media_id=? AND uri=? AND modified=?",
                new Object[]{item.id,item.uri,modified});
        if(sameVersion)sql.execSQL("UPDATE duplicate_checks SET file_modified=?,modified=? WHERE media_id=? AND uri=?"
                        +" AND indexed_size=? AND verified_size=indexed_size AND modified=? AND file_modified=modified",
                new Object[]{modified,modified,item.id,item.uri,item.size,item.dateModified});
        ImageSearchIndex.notifyVectorCacheDirty();
    }
    Models.MediaItem location(Models.MediaItem original,StorageAccess.Ref dir,StorageAccess.Ref image,String name)throws Exception{
        Models.MediaItem m=destinationPath(original,dir,name);
        m.uri=mediaUri(image);
        return m;
    }
    private static String mediaUri(StorageAccess.Ref image){
        return image.file==null?image.uri.toString():Uri.fromFile(image.file).toString();
    }
    private static Models.MediaItem destinationPath(Models.MediaItem original,StorageAccess.Ref dir,String name)throws IOException{
        Models.MediaItem m=new Models.MediaItem();m.name=name;
        m.mime=original.mime;m.width=original.width;m.height=original.height;m.size=original.size;m.video=original.video;
        m.dateAdded=original.dateAdded;m.dateModified=original.dateModified;m.dateTaken=original.dateTaken;m.duration=original.duration;
        if(dir.file!=null){
            String path=new File(dir.file,name).getAbsolutePath();m.path=path;m.volume=LibrarySchema.volumeForPath(path);
            m.relativePath=StoragePaths.relativeDirectory(m.volume,dir.file);
        }else{
            String id=DocumentsContract.getDocumentId(dir.uri);int colon=id.indexOf(':');if(colon<0)throw new IOException("请选择本机存储目录");
            m.volume=id.substring(0,colon);m.relativePath=id.substring(colon+1);if(!m.relativePath.isEmpty())m.relativePath+="/";
            m.documentParent=dir.uri.toString();m.path=StoragePaths.media(m.volume,m.relativePath,name);
        }return m;
    }
    StorageAccess.Ref directory(StorageAccess.Ref parent,String name)throws Exception{
        String message = "不能在隐藏媒体内部目录新建文件夹";
        if (HiddenStorage.isHiddenDirectoryName(name.trim())) throw new StorageAccess.HiddenDestination(message);
        StorageAccess.Ref directory = storage.requireOrdinaryLocation(parent, message);
        StorageAccess.Ref old = StorageAccess.named(storage.list(directory), name);
        if (old != null) return storage.requireOrdinaryLocation(old, message);
        return storage.create(directory, name, DocumentsContract.Document.MIME_TYPE_DIR);
    }
    private void archiveHidden(Models.MediaItem m,boolean trash,TaskUi.Progress p)throws Exception{
        if(p!=null)p.check();
        if(new SidecarManager(context,db).fileTaskPending(m.id))throw new IOException("图片有未完成的文件任务");
        File image=new com.animeshelf.app.hidden.HiddenRepository(db).verifiedHiddenFile(m);
        if(!image.isFile())throw new IOException("隐藏图片暂不可访问");
        SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransactionNonExclusive();
        try{
            sql.execSQL("UPDATE media SET deleted=?,trashed_at=? WHERE id=? AND deleted=?",
                    new Object[]{trash?1:0,trash?System.currentTimeMillis():0,m.id,trash?0:1});
            finishHiddenTask(m,trash?"TRASH":"RESTORE");
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    private void finishHiddenTask(Models.MediaItem m,String operation)throws JSONException{
        if(taskItem.isEmpty())return;
        StorageAccess.Ref bucket=new StorageAccess.Ref(null,new File(m.path).getParentFile());
        journal(m.id,operation,bucket,bucket,new JSONObject().put("taskItem",taskItem),"COMPLETE");
    }

    public void trash(Models.MediaItem m,TaskUi.Progress p)throws Exception{
        synchronized(SidecarManager.LOCK){
        if(m==null)throw new IOException("图片记录已不存在，请刷新后重试");
        m=db.getMedia(m.id);if(m==null)throw new IOException("图片记录已不存在，请刷新后重试");
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT deleted FROM media WHERE id=?",new String[]{""+m.id})){if(q.moveToFirst()&&q.getInt(0)!=0)throw new IOException("图片已在回收站中");}
        if(m.hidden){archiveHidden(m,true,p);return;}
        File root=TrashPurger.root(context);
        if(java.nio.file.Files.isSymbolicLink(root.toPath()))
            throw new IOException("回收站目录是符号链接，原文件已保留");
        if(!root.isDirectory()&&!root.mkdir())throw new IOException("无法创建私有回收站");
        StorageAccess.Ref trash=new StorageAccess.Ref(null,root);
        StorageAccess.Ref bucket=storage.create(trash,m.id+"-"+System.currentTimeMillis(),DocumentsContract.Document.MIME_TYPE_DIR);
        directories.putEmpty(bucket);
        transferLocked(m,bucket,m.name,true,1,"TRASH",p);
        }
    }
    private boolean isIdenticalExistingCopy(Models.MediaItem m,TransferDirectories.Listing from,TransferDirectories.Listing to,
                                            StorageAccess.Ref existingTarget,String sourceCanonical,String sourceFull,
                                            String canonicalName,String fullName){
        try{
            StorageAccess.Ref sourceImg=from.named(m.name);
            if(sourceImg==null)return false;
            long srcSize=sourceImg.size(),dstSize=existingTarget.size();
            if(srcSize<=0||srcSize!=dstSize)return false;
            if(!digest(sourceImg).equals(digest(existingTarget)))return false;
            SidecarManager.Job job=new SidecarManager(context,db).job(m.id);
            if(!"SAVED".equals(job.status))return false;
            StorageAccess.Ref srcXmp=SidecarManager.paired(storage,from.named(sourceCanonical),from.named(sourceFull));
            StorageAccess.Ref dstXmp=SidecarManager.paired(storage,to.named(canonicalName),to.named(fullName));
            if(srcXmp==null&&dstXmp==null)return true;
            if(srcXmp==null||dstXmp==null)return false;
            return digest(srcXmp).equals(digest(dstXmp));
        }catch(Exception ignored){
            return false;
        }
    }
    private void syncMergedMetadataInTransaction(SQLiteDatabase sql,Models.MediaItem targetMedia,
                                                 XmpMerger.MergedResult merged,String mergedHash,
                                                 StorageAccess.Ref xmpRef,long xmpSize,boolean[] tagCatalogMutated){
        String sidecarKey=LibrarySchema.key(targetMedia.volume,targetMedia.relativePath,targetMedia.name);
        List<Long> affectedIds=new ArrayList<>();
        affectedIds.add(targetMedia.id);
        try(Cursor c=sql.rawQuery("SELECT id FROM media WHERE sidecar_key=? AND id<>? AND deleted=0 AND offline=0",
                new String[]{sidecarKey,Long.toString(targetMedia.id)})){
            while(c.moveToNext())affectedIds.add(c.getLong(0));
        }
        long modified=xmpRef==null?0:xmpRef.modified();
        long now=System.currentTimeMillis();
        sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
        try{
            for(long mid:affectedIds){
                String[] arg={Long.toString(mid)};
                sql.delete("media_tags","media_id=?",arg);
                for(String tag:merged.tags){
                    long tagId=db.createMetadataTagInTransaction(sql,tag,null,tagCatalogMutated);
                    if(tagId>0)sql.execSQL("INSERT OR IGNORE INTO media_tags(media_id,tag_id,source,confidence,confirmed) VALUES(?,?,'IMPORT',1,1)",
                            new Object[]{mid,tagId});
                }
                ContentValues mv=new ContentValues();
                mv.put("rating",merged.rating);
                mv.put("favorite",merged.favorite?1:0);
                sql.update("media",mv,"id=?",arg);
                sql.execSQL("INSERT OR IGNORE INTO sidecar_jobs(media_id) VALUES(?)",new Object[]{mid});
                sql.execSQL("UPDATE sidecar_jobs SET status='SAVED',baseline_hash=?,file_modified=?,file_size=?,error=NULL,saved_at=MAX(saved_at+1,?) WHERE media_id=?",
                        new Object[]{mergedHash,modified,xmpSize,now,mid});
                sql.delete("sidecar_receipts","media_id=?",arg);
            }
            TagSearchIndex.bumpRevision(sql);
            LibrarySchema.bumpLibraryRevision(sql);
        }finally{
            sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
        }
    }
    public void restore(Models.MediaItem m,TaskUi.Progress p)throws Exception{
        restore(m,null,p);
    }
    public void restore(Models.MediaItem m,String overrideName,TaskUi.Progress p)throws Exception{
        synchronized(SidecarManager.LOCK){
        if(m==null)throw new IOException("图片记录不存在");m=db.getMedia(m.id);if(m==null)throw new IOException("图片记录不存在");
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT deleted FROM media WHERE id=?",new String[]{""+m.id})){if(!q.moveToFirst()||q.getInt(0)!=1)throw new IOException("图片已不在回收站中");}
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT 1 FROM file_journal WHERE media_id=? AND operation='PURGE' AND status='PURGING'",new String[]{""+m.id})){if(q.moveToFirst())throw new IOException("此图片已开始永久清理，不能恢复；请继续清理剩余文件");}
        if(m.hidden){archiveHidden(m,false,p);return;}
        TrashPurger.privateDirectory(context,m);
        // Finish a committed trash transfer before resolving its restore target.
        // Otherwise a source-delete failure could unhide only the DB record.
        recoverFor(m.id,p);m=db.getMedia(m.id);
        JSONObject old=null;
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT payload FROM file_journal WHERE media_id=? AND operation='TRASH' AND status='COMPLETE' ORDER BY id DESC LIMIT 1",new String[]{""+m.id})){if(q.moveToFirst())old=new JSONObject(q.getString(0));}
        if(old==null)throw new IOException("缺少可核实的回收站来源，文件已保留");
        Models.MediaItem original=new Models.MediaItem();original.path=old.getString("oldPath");original.volume=old.getString("oldVolume");original.relativePath=old.getString("oldRelative");original.documentParent=old.optString("oldParent");
        StorageAccess.Ref target=storage.writableDirectory(original);
        String restoreName=overrideName!=null&&!overrideName.isEmpty()?overrideName:old.getString("oldName");
        transferLocked(m,target,restoreName,true,0,"RESTORE",p,old);
        }
    }
    StorageAccess.Ref resolveRestoreDirectory(Models.MediaItem m)throws Exception{
        JSONObject old=null;
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT payload FROM file_journal WHERE media_id=? AND operation='TRASH' AND status='COMPLETE' ORDER BY id DESC LIMIT 1",new String[]{""+m.id})){if(q.moveToFirst())old=new JSONObject(q.getString(0));}
        if(old==null)throw new IOException("缺少可核实的回收站来源，文件已保留");
        Models.MediaItem original=new Models.MediaItem();original.path=old.getString("oldPath");original.volume=old.getString("oldVolume");original.relativePath=old.getString("oldRelative");original.documentParent=old.optString("oldParent");
        return storage.writableDirectory(original);
    }
    private void verifyCommitted(JSONObject payload,String key,String hashKey)throws Exception{
        if(key.equals("destImage")&&payload.optBoolean("renamedImage")){
            checkFileState(storage.fromToken(payload.getString(key)),payload.getJSONObject(key+"Proof"));
            return;
        }
        JSONObject actual=proof(storage.fromToken(payload.getString(key)));
        JSONObject expected=payload.optJSONObject(key+"Proof");
        if(expected==null&&"sharedDestXmp".equals(key))expected=payload.optJSONObject("destXmpProof");
        if(expected!=null)compareProof(expected,actual);
        if(!payload.getString(hashKey).equals(actual.getString("sha256")))
            throw new IOException(("imageHash".equals(hashKey)?"目标文件":"目标 XMP")+"已变化，保留原文件并等待处理");
    }
    public int recover(TaskUi.Progress p)throws Exception{
        try{return recoverFor(0,p);}finally{new StackRepository(db).reconcile();flushMediaChanges();}
    }
    static int recoverableCount(Context context){
        return (int)android.database.DatabaseUtils.longForQuery(AppDatabase.get(context).getReadableDatabase(),
                "SELECT COUNT(*) FROM file_journal WHERE "+RECOVERABLE,null);
    }
    int recoverFor(long mediaId,TaskUi.Progress p)throws Exception{
        synchronized(SidecarManager.LOCK){
        int recovered=0;List<Object[]> jobs=new ArrayList<>();
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT id,operation,status,payload,media_id FROM file_journal WHERE "+RECOVERABLE+(mediaId==0?"":" AND media_id=?")+" ORDER BY id",mediaId==0?null:new String[]{""+mediaId})){
            while(c.moveToNext())jobs.add(new Object[]{c.getLong(0),c.getString(1),c.getString(2),c.getString(3),c.getLong(4)});
        }
        int blockedPurges=0;
        for(Object[] row:jobs){
            if(p!=null)p.check();
            String status=(String)row[2],operation=(String)row[1];
            if("PURGE".equals(operation)&&"PURGING".equals(status)){
                try{new TrashPurger(context).purge((Long)row[4],p);recovered++;}
                catch(Exception blocked){
                    if(mediaId!=0||p!=null&&p.cancelled||Thread.currentThread().isInterrupted())throw blocked;
                    blockedPurges++;
                }
                continue;
            }
            JSONObject data=new JSONObject((String)row[3]);
            if(ImageEditStorage.EDIT.equals(operation)){
                if(ImageEditStorage.heldForBatch((Long)row[0])){
                    if(mediaId!=0)throw new IOException("图片正在批量旋转");
                    continue;
                }
                ImageEditStorage.recover(context,this,(Long)row[4],(Long)row[0],data);
                recovered++;
                continue;
            }
            if("STAGING".equals(status)){
                rollback((Long)row[0],data);
                state((Long)row[0],"ROLLED_BACK");
            }else{
                // An older build could publish a normal file into the reserved hidden directory.
                // Leave that job for manual recovery and preserve any originals still present.
                if (!"TRASH".equals(operation)) {
                    try {
                        storage.requireOrdinaryLocation(storage.fromToken(data.getString("destImage")), HIDDEN_TRANSFER_TARGET);
                    } catch (StorageAccess.HiddenDestination blocked) {
                        if (mediaId != 0) throw blocked;
                        continue;
                    }
                }
                // Only remove originals when both verified destination members still exist.
                verifyCommitted(data,"destImage","imageHash");
                if(!data.optBoolean("xmpAbsent",false))
                    verifyCommitted(data,data.has("sharedDestXmp")?"sharedDestXmp":"destXmp","xmpHash");
                if(!"COPY".equals(operation)){
                    removeVerifiedSources(data);
                }state((Long)row[0],"COMPLETE");recordMediaChanges(data,!"COPY".equals(operation));
            }
            SidecarManager.locationGeneration++;recovered++;
        }
        if(blockedPurges>0)throw new IOException("已处理 "+recovered+" 项，另有 "+blockedPurges+" 条永久删除记录无法完成，请核对剩余文件");
        return recovered;
        }
    }
}
