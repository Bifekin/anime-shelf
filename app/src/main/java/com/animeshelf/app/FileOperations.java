package com.animeshelf.app;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.DocumentsContract;
import org.json.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;

/** Pair operations use copy/verify/commit/delete, with a durable recovery record. */
public final class FileOperations {
    final Context context;final AppDatabase db;final StorageAccess storage;
    interface Checkpoint{void reached(String point,long job)throws Exception;}
    Checkpoint checkpoint=(point,job)->{};
    String taskItem="";
    public FileOperations(Context c){context=c.getApplicationContext();db=AppDatabase.get(c);storage=new StorageAccess(c);}
    InputStream input(StorageAccess.Ref r)throws Exception{r=storage.resolved(r);return r.file==null?context.getContentResolver().openInputStream(r.uri):new FileInputStream(r.file);}
    OutputStream output(StorageAccess.Ref r)throws Exception{r=storage.resolved(r);return r.file==null?context.getContentResolver().openOutputStream(r.uri,"rwt"):new FileOutputStream(r.file);}
    String digest(StorageAccess.Ref r)throws Exception{
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        try(InputStream in=input(r)){if(in==null)throw new IOException("无法读取文件");byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)sha.update(b,0,n);}
        return hex(sha.digest());
    }
    static String hex(byte[] h){StringBuilder out=new StringBuilder();for(byte b:h)out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();}
    JSONObject proof(StorageAccess.Ref original)throws Exception{
        StorageAccess.Ref ref=storage.resolved(original);JSONObject p=new JSONObject().put("sha256",digest(ref));
        if(ref.file!=null){
            if(java.nio.file.Files.isSymbolicLink(ref.file.toPath()))throw new IOException("文件位置已变化，已保留文件");
            java.nio.file.attribute.BasicFileAttributes a=java.nio.file.Files.readAttributes(ref.file.toPath(),java.nio.file.attribute.BasicFileAttributes.class,java.nio.file.LinkOption.NOFOLLOW_LINKS);
            p.put("identity",String.valueOf(a.fileKey())+"|"+a.creationTime()).put("modified",a.lastModifiedTime().toString()).put("size",a.size());
        }
        return p;
    }
    boolean exists(StorageAccess.Ref ref)throws Exception{
        ref=storage.resolved(ref);if(ref.file!=null)return java.nio.file.Files.exists(ref.file.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS);
        try(InputStream in=input(ref)){return in!=null;}catch(FileNotFoundException missing){return false;}
    }
    void checkProof(StorageAccess.Ref ref,JSONObject expected)throws Exception{
        if(expected==null)throw new IOException("旧任务缺少文件归属校验，文件已保留，请人工核对");
        JSONObject actual=proof(ref);
        for(String key:new String[]{"sha256","identity","modified","size"})if(expected.has(key)&&!String.valueOf(expected.get(key)).equals(String.valueOf(actual.opt(key))))throw new IOException("任务文件已变化，文件已保留，请核对后处理");
    }
    void rollback(JSONObject data)throws Exception{
        // Check the complete pair before removing either member; a reused path
        // or a partially written, unproven member must survive recovery.
        for(String key:new String[]{"destImage","destXmp"})if(data.has(key)){StorageAccess.Ref ref=storage.fromToken(data.getString(key));if(exists(ref))checkProof(ref,data.optJSONObject(key+"Proof"));}
        for(String key:new String[]{"destImage","destXmp"})if(data.has(key)){StorageAccess.Ref ref=storage.fromToken(data.getString(key));if(exists(ref)){checkProof(ref,data.optJSONObject(key+"Proof"));storage.delete(ref);}}
    }
    void verifySource(StorageAccess.Ref source,String expected)throws Exception{
        if(source.file!=null&&!source.file.exists())return;
        try{if(!expected.equals(digest(source)))throw new IOException("原文件在复制后发生变化，已保留原文件和目标文件，请核对后处理");}
        catch(FileNotFoundException alreadyRemoved){}
    }
    void removeVerifiedSources(JSONObject data)throws Exception{
        for(String key:new String[]{"sourceImage","sourceXmp"})if(!data.isNull(key))
            checkSource(data,key);
        for(String key:new String[]{"sourceImage","sourceXmp"})if(!data.isNull(key)){
            StorageAccess.Ref source=storage.fromToken(data.getString(key));
            checkSource(data,key);
            if(source.file!=null&&!source.file.exists())continue;
            try{storage.delete(source);}catch(FileNotFoundException alreadyRemoved){}
        }
    }
    void checkSource(JSONObject data,String key)throws Exception{
        StorageAccess.Ref ref=storage.fromToken(data.getString(key));if(!exists(ref))return;
        verifySource(ref,data.getString(key.equals("sourceImage")?"imageHash":"xmpHash"));
        if(data.has(key+"Proof"))checkProof(ref,data.getJSONObject(key+"Proof"));
    }
    void copy(StorageAccess.Ref from,StorageAccess.Ref to,TaskUi.Progress p)throws Exception{
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        try(InputStream in=input(from);OutputStream out=output(to)){
            if(in==null||out==null)throw new IOException("无法打开源文件或目标文件");byte[] b=new byte[65536];int n;
            while((n=in.read(b))!=-1){if(p!=null)p.check();sha.update(b,0,n);out.write(b,0,n);}out.flush();if(out instanceof FileOutputStream)((FileOutputStream)out).getFD().sync();
        }
        if(!hex(sha.digest()).equals(digest(to)))throw new IOException("复制校验失败，原文件已保留");
    }
    long journal(long id,String op,StorageAccess.Ref src,StorageAccess.Ref dest,JSONObject payload){
        ContentValues v=new ContentValues();v.put("media_id",id);v.put("operation",op);v.put("status","STAGING");
        v.put("source",src.token());v.put("destination",dest.token());v.put("payload",payload.toString());
        return db.getWritableDatabase().insertOrThrow("file_journal",null,v);
    }
    void state(long id,String status){db.getWritableDatabase().execSQL("UPDATE file_journal SET status=? WHERE id=?",new Object[]{status,id});}
    void requireUnique(Map<String,StorageAccess.Ref> files,String name)throws Exception{
        if(StorageAccess.named(files,name)!=null||StorageAccess.named(files,SidecarManager.baseName(name)+".xmp")!=null)
            throw new IOException("目标已有同名图片或 XMP："+name);
        for(String n:files.keySet())if(SidecarManager.baseName(n).equalsIgnoreCase(SidecarManager.baseName(name)))
            throw new IOException("目标目录存在主文件名冲突："+name);
    }
    public Models.MediaItem transfer(Models.MediaItem m,StorageAccess.Ref dest,String name,boolean move,boolean trash,TaskUi.Progress p)throws Exception{
        if(m==null)throw new IOException("图片记录已不存在，请刷新后重试");
        synchronized(SidecarManager.LOCK){return transferLocked(db.getMedia(m.id),dest,name,move,trash,p);}
    }
    private Models.MediaItem transferLocked(Models.MediaItem m,StorageAccess.Ref dest,String name,boolean move,boolean trash,TaskUi.Progress p)throws Exception{
        if(m==null)throw new IOException("图片记录已不存在，请刷新后重试");
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT 1 FROM file_journal WHERE media_id=? AND operation='PURGE' AND status='PURGING'",new String[]{""+m.id})){if(q.moveToFirst())throw new IOException("此图片已开始永久清理，请先完成剩余清理");}
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT 1 FROM file_journal WHERE media_id=? AND status IN('STAGING','COMMITTED')",new String[]{""+m.id})){if(q.moveToFirst())throw new IOException("此图片有未完成的文件任务，请先恢复任务后重试");}
        if(name.isEmpty()||name.contains("/")||name.contains("\\")||name.equals(".")||name.equals(".."))throw new IOException("文件名无效");
        boolean archive=trash;try(Cursor flags=db.getReadableDatabase().rawQuery("SELECT deleted FROM media WHERE id=?",new String[]{""+m.id})){if(flags.moveToFirst())archive|=flags.getInt(0)!=0;}
        boolean ambiguous=false;
        try(Cursor conflicts=db.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM media WHERE sidecar_key=? AND offline=0",new String[]{LibrarySchema.key(m.volume,m.relativePath,m.name)})){
            conflicts.moveToFirst();ambiguous=conflicts.getInt(0)>1;
        }
        StorageAccess.Ref source=storage.directory(m);Map<String,StorageAccess.Ref> from=storage.list(source),to=storage.list(dest);
        for(String sidecar:new String[]{SidecarManager.baseName(m.name)+".xmp",m.name+".xmp"}){
            String key=StorageAccess.hash((source.token()+"/"+sidecar).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if(new File(storage.journalDir(),key+".json").isFile())throw new IOException("此图片上次元数据保存尚未完成，请先恢复保存后再操作文件");
        }
        requireUnique(to,name);
        StorageAccess.Ref image=StorageAccess.named(from,m.name),canonical=StorageAccess.named(from,SidecarManager.baseName(m.name)+".xmp"),full=StorageAccess.named(from,m.name+".xmp");
        if(!ambiguous&&canonical!=null&&full!=null)throw new IOException("两种 XMP 命名同时存在，请先选择保留的数据，文件未改动");
        StorageAccess.Ref xmp=full!=null?full:ambiguous?null:canonical;boolean legacy=full!=null;boolean detached=ambiguous&&canonical!=null&&full==null;
        if(image==null)throw new IOException("图片或 XMP 不可读取");
        long sourceModified=image.file!=null?image.file.lastModified():image.modified;
        long keepModified=archive&&!trash&&m.dateModified>0?m.dateModified:sourceModified;
        if(keepModified<=0)throw new IOException("无法核实图片修改时间，已保留原文件，未执行操作");
        JSONObject payload=new JSONObject().put("oldUri",m.uri).put("oldPath",m.path).put("oldVolume",m.volume)
            .put("oldRelative",m.relativePath).put("oldName",m.name).put("oldParent",m.documentParent==null?"":m.documentParent)
            .put("sourceImage",image.token()).put("sourceXmp",xmp==null?JSONObject.NULL:xmp.token()).put("destName",name).put("archive",archive)
            .put("xmpAbsent",xmp==null).put("sourceImageProof",proof(image)).put("taskItem",taskItem).put("oldModified",keepModified);
        if(xmp!=null)payload.put("sourceXmpProof",proof(xmp));
        long job=journal(m.id,trash?"TRASH":move?"MOVE":"COPY",source,dest,payload);
        StorageAccess.Ref newImage=null,newXmp=null;boolean committed=false;
        try{
            newImage=storage.create(dest,name,m.mime);payload.put("destImage",newImage.token()).put("destImageProof",proof(newImage));updatePayload(job,payload);checkpoint.reached("IMAGE_CREATED",job);
            copy(image,newImage,p);
            Models.MediaItem destination=location(m,dest,newImage,name);
            preserveModified(newImage,destination.path,keepModified);
            payload.put("destImageProof",proof(newImage));updatePayload(job,payload);checkpoint.reached("IMAGE_COPIED",job);
            if(xmp!=null){
                newXmp=storage.create(dest,legacy?name+".xmp":SidecarManager.baseName(name)+".xmp","application/rdf+xml");
                payload.put("destXmp",newXmp.token()).put("destXmpProof",proof(newXmp));updatePayload(job,payload);
            }
            checkpoint.reached("XMP_CREATED",job);
            if(xmp!=null){copy(xmp,newXmp,p);payload.put("destXmpProof",proof(newXmp)).put("xmpHash",digest(newXmp));}
            payload.put("imageHash",digest(newImage));updatePayload(job,payload);checkpoint.reached("PAIR_VERIFIED",job);
            checkProof(image,payload.getJSONObject("sourceImageProof"));if(xmp!=null)checkProof(xmp,payload.getJSONObject("sourceXmpProof"));
            Models.MediaItem next=location(m,dest,newImage,name);
            next.dateModified=keepModified;
            SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
            try{
                if(move){
                    next.id=m.id;ContentValues values=new ContentValues();values.put("uri",next.uri);values.put("path",next.path);
                    values.put("name",name);values.put("sort_name",NaturalNames.key(name));values.put("extension",NaturalNames.extension(name));values.put("relative_path",next.relativePath);values.put("volume",next.volume);
                    values.put("document_parent",next.documentParent);values.put("folder_key",FolderUtils.normalize(next.relativePath));
                    values.put("sidecar_key",LibrarySchema.key(next.volume,next.relativePath,name));values.put("offline",0);
                    values.put("date_modified",keepModified);
                    values.put("deleted",trash?1:0);values.put("trashed_at",trash?System.currentTimeMillis():0);
                    sql.update("media",values,"id=?",new String[]{""+m.id});
                }else{
                    // Clone the current library snapshot, including technical metadata,
                    // without re-importing an older or externally changed XMP.
                    ContentValues cloned=row(sql,"media","id",m.id);cloned.remove("id");
                    cloned.put("offline",0);cloned.put("deleted",0);cloned.put("trashed_at",0);cloned.put("uri",next.uri);cloned.put("path",next.path);cloned.put("name",name);cloned.put("sort_name",NaturalNames.key(name));cloned.put("extension",NaturalNames.extension(name));cloned.put("relative_path",next.relativePath);cloned.put("volume",next.volume);cloned.put("document_parent",next.documentParent);cloned.put("folder_key",FolderUtils.normalize(next.relativePath));cloned.put("sidecar_key",LibrarySchema.key(next.volume,next.relativePath,name));cloned.put("date_modified",keepModified);cloned.put("created_at",System.currentTimeMillis());
                    try{next.id=sql.insertOrThrow("media",null,cloned);}catch(android.database.sqlite.SQLiteConstraintException conflict){throw new IOException("目标位置已有图库记录，未替换原有标注，请扫描核对后重试",conflict);}
                    sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
                    sql.execSQL("INSERT INTO media_tags(media_id,tag_id,source,confidence,confirmed) SELECT ?,tag_id,source,confidence,confirmed FROM media_tags WHERE media_id=?",new Object[]{next.id,m.id});
                    sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
                    ContentValues jobState=row(sql,"sidecar_jobs","media_id",m.id);if(jobState==null)jobState=new ContentValues();jobState.put("media_id",next.id);sql.insertOrThrow("sidecar_jobs",null,jobState);
                }
                if(detached){sql.execSQL("INSERT OR IGNORE INTO sidecar_jobs(media_id) VALUES(?)",new Object[]{next.id});sql.execSQL("UPDATE sidecar_jobs SET status='PENDING',baseline_hash=NULL,file_modified=0,file_size=0,error=NULL WHERE media_id=?",new Object[]{next.id});}
                // A receipt is transferable only when it proves these exact bytes.
                ContentValues receipt=row(sql,"sidecar_receipts","media_id",m.id);
                if(receipt!=null&&xmp!=null&&payload.getString("xmpHash").equals(receipt.getAsString("expected_hash"))&&(xmp.token().equals(receipt.getAsString("target"))||(source.token()+"/"+SidecarManager.baseName(m.name)+".xmp").equals(receipt.getAsString("target")))){
                    receipt.put("media_id",next.id);receipt.put("target",newXmp.token());sql.insertWithOnConflict("sidecar_receipts",null,receipt,SQLiteDatabase.CONFLICT_REPLACE);
                }
                state(job,"COMMITTED");sql.setTransactionSuccessful();committed=true;
            }finally{sql.endTransaction();}
            SidecarManager.locationGeneration++;
            checkpoint.reached("COMMITTED",job);
            if(move)removeVerifiedSources(payload);
            checkpoint.reached("SOURCE_REMOVED",job);
            state(job,"COMPLETE");return db.getMedia(next.id);
        }catch(Exception e){
            if(!committed){
                try{rollback(payload);state(job,"ROLLED_BACK");}catch(Exception cleanup){e.addSuppressed(cleanup);}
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
    Models.MediaItem location(Models.MediaItem original,StorageAccess.Ref dir,StorageAccess.Ref image,String name)throws Exception{
        Models.MediaItem m=new Models.MediaItem();m.uri=image.file==null?image.uri.toString():Uri.fromFile(image.file).toString();m.name=name;
        m.mime=original.mime;m.width=original.width;m.height=original.height;m.size=original.size;m.video=original.video;
        m.dateAdded=original.dateAdded;m.dateModified=original.dateModified;m.dateTaken=original.dateTaken;m.duration=original.duration;
        if(dir.file!=null){
            String path=new File(dir.file,name).getAbsolutePath();m.path=path;m.volume=LibrarySchema.volumeForPath(path);
            String prefix="primary".equals(m.volume)?"/storage/emulated/0/":"/storage/"+m.volume+"/";
            m.relativePath=(dir.file.getAbsolutePath().startsWith(prefix)?dir.file.getAbsolutePath().substring(prefix.length()):dir.file.getAbsolutePath())+"/";
        }else{
            String id=DocumentsContract.getDocumentId(dir.uri);int colon=id.indexOf(':');if(colon<0)throw new IOException("请选择本机存储目录");
            m.volume=id.substring(0,colon);m.relativePath=id.substring(colon+1);if(!m.relativePath.isEmpty())m.relativePath+="/";
            m.documentParent=dir.uri.toString();m.path=("primary".equals(m.volume)?"/storage/emulated/0/":"/storage/"+m.volume+"/")+m.relativePath+name;
        }return m;
    }
    StorageAccess.Ref directory(StorageAccess.Ref parent,String name)throws Exception{
        StorageAccess.Ref old=StorageAccess.named(storage.list(parent),name);if(old!=null)return old;
        return storage.create(parent,name,DocumentsContract.Document.MIME_TYPE_DIR);
    }
    public void trash(Models.MediaItem m,TaskUi.Progress p)throws Exception{
        synchronized(SidecarManager.LOCK){
        if(m==null)throw new IOException("图片记录已不存在，请刷新后重试");
        m=db.getMedia(m.id);if(m==null)throw new IOException("图片记录已不存在，请刷新后重试");
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT deleted FROM media WHERE id=?",new String[]{""+m.id})){if(q.moveToFirst()&&q.getInt(0)!=0)throw new IOException("图片已在回收站中");}
        StorageAccess.Ref parent=storage.directory(m),trash=directory(parent,".animeshelf-trash"),bucket=directory(trash,m.id+"-"+System.currentTimeMillis());
        transfer(m,bucket,m.name,true,true,p);
        }
    }
    public void restore(Models.MediaItem m,TaskUi.Progress p)throws Exception{
        synchronized(SidecarManager.LOCK){
        if(m==null)throw new IOException("图片记录不存在");m=db.getMedia(m.id);if(m==null)throw new IOException("图片记录不存在");
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT deleted FROM media WHERE id=?",new String[]{""+m.id})){if(!q.moveToFirst()||q.getInt(0)==0)throw new IOException("图片已不在回收站中");}
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT 1 FROM file_journal WHERE media_id=? AND operation='PURGE' AND status='PURGING'",new String[]{""+m.id})){if(q.moveToFirst())throw new IOException("此图片已开始永久清理，不能恢复；请继续清理剩余文件");}
        // Finish a committed trash transfer before resolving its restore target.
        // Otherwise a source-delete failure could unhide only the DB record.
        recoverFor(m.id,p);m=db.getMedia(m.id);
        JSONObject old=null;
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT payload FROM file_journal WHERE media_id=? AND operation='TRASH' AND status IN('COMPLETE','BACKUP_COMPLETE') ORDER BY id DESC LIMIT 1",new String[]{""+m.id})){if(q.moveToFirst())old=new JSONObject(q.getString(0));}
        if(old==null){if(TrashPurger.trashPath(m.relativePath))throw new IOException("缺少可核实的回收站来源，文件已保留，请先处理恢复记录");db.getWritableDatabase().execSQL("UPDATE media SET deleted=0,trashed_at=0 WHERE id=?",new Object[]{m.id});return;}
        Models.MediaItem original=new Models.MediaItem();original.path=old.getString("oldPath");original.volume=old.getString("oldVolume");original.relativePath=old.getString("oldRelative");original.documentParent=old.optString("oldParent");
        StorageAccess.Ref target=storage.writableDirectory(original);
        transfer(m,target,old.getString("oldName"),true,false,p);
        }
    }
    public int recover(TaskUi.Progress p)throws Exception{
        return recoverFor(0,p);
    }
    int recoverFor(long mediaId,TaskUi.Progress p)throws Exception{
        synchronized(SidecarManager.LOCK){
        int recovered=0;List<Object[]> jobs=new ArrayList<>();
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT id,operation,status,payload,media_id FROM file_journal WHERE status IN('STAGING','COMMITTED','PURGING')"+(mediaId==0?"":" AND media_id=?")+" ORDER BY id",mediaId==0?null:new String[]{""+mediaId})){
            while(c.moveToNext())jobs.add(new Object[]{c.getLong(0),c.getString(1),c.getString(2),c.getString(3),c.getLong(4)});
        }
        for(Object[] row:jobs){
            if(p!=null)p.check();JSONObject data=new JSONObject((String)row[3]);String status=(String)row[2],operation=(String)row[1];
            if("PURGE".equals(operation)&&"PURGING".equals(status)){new TrashPurger(context).purge((Long)row[4],p);recovered++;continue;}
            if("STAGING".equals(status)){
                rollback(data);
                state((Long)row[0],"ROLLED_BACK");
            }else{
                // Only remove originals when both verified destination members still exist.
                StorageAccess.Ref image=storage.fromToken(data.getString("destImage"));
                if(data.has("destImageProof"))checkProof(image,data.getJSONObject("destImageProof"));
                if(!digest(image).equals(data.optString("imageHash")))throw new IOException("目标文件已变化，保留原文件并等待处理");
                if(!data.optBoolean("xmpAbsent",false)){
                    StorageAccess.Ref xmp=storage.fromToken(data.getString("destXmp"));if(data.has("destXmpProof"))checkProof(xmp,data.getJSONObject("destXmpProof"));
                    if(!digest(xmp).equals(data.optString("xmpHash")))throw new IOException("目标 XMP 已变化，保留原文件并等待处理");
                }
                if(!"COPY".equals(operation)){
                    removeVerifiedSources(data);
                }state((Long)row[0],"COMPLETE");
            }SidecarManager.locationGeneration++;recovered++;
        }return recovered;
        }
    }
}
