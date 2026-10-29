package com.animeshelf.app;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;
public final class SidecarManager {
    static final Object LOCK=new Object();
    final AppDatabase db; final StorageAccess access;
    Runnable afterWrite=()->{};
    private final Map<String,Map<String,StorageAccess.Ref>> listing=new HashMap<>();
    private final Map<String,Long> listedAt=new HashMap<>();
    public SidecarManager(Context c,AppDatabase d){db=d;access=new StorageAccess(c);}
    public static String baseName(String name){
        if(name==null)return "image";int i=name.lastIndexOf('.');return i>0?name.substring(0,i):name;
    }
    boolean fileTaskPending(long id){try(Cursor c=db.getReadableDatabase().rawQuery("SELECT 1 FROM file_journal WHERE media_id=? AND status IN('STAGING','COMMITTED','PURGING') LIMIT 1",new String[]{""+id})){return c.moveToFirst();}}
    static final class Job {int revision;String status="SAVED",baseline;long fileModified,fileSize;}
    private Job job(long id){
        Job j=new Job();
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT revision,status,baseline_hash,file_modified,file_size FROM sidecar_jobs WHERE media_id=?",new String[]{""+id})){
            if(c.moveToFirst()){j.revision=c.getInt(0);j.status=c.getString(1);j.baseline=c.getString(2);j.fileModified=c.getLong(3);j.fileSize=c.getLong(4);}
        }return j;
    }
    private void state(long id,String status,String error){
        SQLiteDatabase s=db.getWritableDatabase();
        s.execSQL("INSERT OR IGNORE INTO sidecar_jobs(media_id) VALUES(?)",new Object[]{id});
        s.execSQL("UPDATE sidecar_jobs SET status=?,error=? WHERE media_id=?",new Object[]{status,error,id});
    }
    private void saved(long id,int revision,String hash){
        db.getWritableDatabase().execSQL("INSERT OR IGNORE INTO sidecar_jobs(media_id) VALUES(?)",new Object[]{id});
        db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status=CASE WHEN revision=? THEN 'SAVED' ELSE 'PENDING' END,baseline_hash=?,error=NULL,saved_at=? WHERE media_id=?",new Object[]{revision,hash,System.currentTimeMillis(),id});
    }
    private void checkOwnership(Models.MediaItem m)throws Exception{
        String key=LibrarySchema.key(m.volume,m.relativePath,m.name);
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM media WHERE sidecar_key=? AND offline=0",new String[]{key})){
            c.moveToFirst();if(c.getInt(0)>1)throw new Conflict("同目录有主文件名相同的多张图片，请改名后保存");
        }
    }
    private StorageAccess.Ref existing(StorageAccess.Ref dir,Models.MediaItem m,boolean writing)throws Exception{
        String token=dir.token();Map<String,StorageAccess.Ref> files=listing.get(token);
        if(files==null||System.currentTimeMillis()-listedAt.getOrDefault(token,0L)>3000){files=access.list(dir);listing.put(token,files);listedAt.put(token,System.currentTimeMillis());}
        StorageAccess.Ref a=StorageAccess.named(files,baseName(m.name)+".xmp"),b=StorageAccess.named(files,m.name+".xmp");
        if(a!=null&&b!=null)throw new Conflict("两种 XMP 命名同时存在，请先选择保留的数据");
        if(a==null&&b!=null&&writing)throw new Conflict("发现旧命名 "+m.name+".xmp，请在工具中预览转换");
        return a==null?b:a;
    }
    public void importSidecar(Models.MediaItem m){importSidecar(m,false);}
    public boolean importSidecar(Models.MediaItem m,boolean force){
        synchronized(LOCK){
            if(m!=null&&fileTaskPending(m.id))return false;
            if(m==null)return false;
            m=db.getMedia(m.id);if(m==null)return false;
            try(Cursor flags=db.getReadableDatabase().rawQuery("SELECT deleted FROM media WHERE id=?",new String[]{""+m.id})){if(!flags.moveToFirst()||flags.getInt(0)!=0)return false;}
            try{
                checkOwnership(m);StorageAccess.Ref dir=access.directory(m),ref=existing(dir,m,false);if(ref==null)return true;
                Job j=job(m.id);
                if(!force&&j.baseline!=null&&"SAVED".equals(j.status)&&ref.modified()>0&&ref.modified()==j.fileModified&&ref.size()==j.fileSize)return true;
                byte[] raw=access.read(ref,16*1024*1024);String hash=StorageAccess.hash(raw);
                if(hash.equals(j.baseline)&&!force){
                    db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET file_modified=?,file_size=? WHERE media_id=?",new Object[]{ref.modified(),ref.size(),m.id});return true;
                }
                if(!force&&!"SAVED".equals(j.status)){state(m.id,"CONFLICT","外部 XMP 已改变，本地也有未保存修改");return false;}
                XmpCodec.Data data=XmpCodec.read(raw);SQLiteDatabase s=db.getWritableDatabase();s.beginTransaction();
                try{
                    if(!force){Job latest=job(m.id);if(latest.revision!=j.revision||!"SAVED".equals(latest.status))throw new Conflict("读取期间发生本地修改，已保留两边数据");}
                    s.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
                    if(data.tagsPresent&&j.baseline==null)s.delete("media_tags","media_id=? AND source='EMBEDDED'",new String[]{""+m.id});
                    if(data.tagsPresent&&(force||j.baseline!=null))s.delete("media_tags","media_id=?",new String[]{""+m.id});
                    for(String tag:data.tags){long tagId=force?db.createMetadataTag(tag):db.createTag(tag);if(tagId>0)db.addTagToMedia(m.id,tagId,"IMPORT",1);}
                    if(data.rating!=null)db.setRating(m.id,data.rating);
                    if(data.favorite!=null)db.setFavorite(m.id,data.favorite);
                    s.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
                    saved(m.id,j.revision,hash);s.execSQL("UPDATE sidecar_jobs SET file_modified=?,file_size=? WHERE media_id=?",new Object[]{ref.modified(),ref.size(),m.id});s.setTransactionSuccessful();
                }finally{s.endTransaction();}return true;
            }catch(Conflict e){state(m.id,"CONFLICT",e.getMessage());}
            catch(Exception e){if(!"SAVED".equals(job(m.id).status))state(m.id,"FAILED",message(e));}
            return false;
        }
    }
    public boolean export(Models.MediaItem m){return m!=null&&exportById(m.id);}
    public boolean exportById(long id){return exportById(id,false);}
    public boolean exportById(long id,boolean force){
        synchronized(LOCK){
            Job j=job(id);
            Models.MediaItem m=db.getMedia(id);if(m==null)return false;
            if(fileTaskPending(id)){state(id,"WAITING_FILE","文件任务尚未完成，处理后会继续保存标注");return false;}
            // A queue batch may have been read just before trash acquired this lock.
            try(Cursor flags=db.getReadableDatabase().rawQuery("SELECT deleted FROM media WHERE id=?",new String[]{""+id})){if(flags.moveToFirst()&&flags.getInt(0)!=0)return false;}
            if(m.offline){state(id,"FAILED","文件暂不可访问，请授权并扫描后保存");return false;}
            try{
                checkOwnership(m);StorageAccess.Ref dir=access.directory(m);
                if(access.recoverFor(dir,baseName(m.name)+".xmp")>0)throw new Exception("此图片上次写入尚未恢复，请检查目录授权");
                StorageAccess.Ref ref=existing(dir,m,true);byte[] original=ref==null?null:access.read(ref,16*1024*1024);
                if(original!=null){
                    XmpCodec.read(original);String hash=StorageAccess.hash(original);
                    if(!force&&j.baseline==null){
                        XmpCodec.Data external=XmpCodec.read(original);Set<String> local=new LinkedHashSet<>();for(Models.Tag t:db.getTagsForMedia(id))local.add(t.name);
                        if(local.equals(external.tags)&&(external.rating==null||external.rating==m.rating)&&(external.favorite==null||external.favorite==m.favorite))j.baseline=hash;
                    }
                    if(!force&&(j.baseline==null||!j.baseline.equals(hash)))throw new Conflict("外部数据与本地版本不同，请先比较后选择");
                }else if(j.baseline!=null&&!force)throw new Conflict("原有 XMP 已从外部删除，请确认是否重新创建");
                List<String> names=new ArrayList<>();for(Models.Tag t:db.getTagsForMedia(id))names.add(t.name);
                byte[] data=XmpCodec.write(original,names,m.rating,m.favorite);
                StorageAccess.Ref written=access.save(dir,baseName(m.name)+".xmp",ref,data);afterWrite.run();saved(id,j.revision,StorageAccess.hash(data));
                Map<String,StorageAccess.Ref> cached=listing.get(dir.token());if(cached!=null)cached.put(baseName(m.name)+".xmp",written);
                return "SAVED".equals(job(id).status);
            }catch(Conflict e){state(id,"CONFLICT",e.getMessage());}
            catch(Exception e){state(id,"FAILED",message(e));}return false;
        }
    }
    public void convertLegacy(Models.MediaItem m)throws Exception{
        synchronized(LOCK){
            if(m==null||fileTaskPending(m.id))throw new java.io.IOException("图片有未完成的文件任务，请先处理文件任务");
            checkOwnership(m);StorageAccess.Ref dir=access.directory(m);Map<String,StorageAccess.Ref> files=access.list(dir);
            StorageAccess.Ref old=StorageAccess.named(files,m.name+".xmp");
            if(old==null)throw new Exception("没有旧命名 XMP");
            if(StorageAccess.named(files,baseName(m.name)+".xmp")!=null)throw new Conflict("同名 XMP 已存在，不能覆盖");
            byte[] data=access.read(old,16*1024*1024);XmpCodec.read(data);
            access.save(dir,baseName(m.name)+".xmp",null,data);access.delete(old);listing.remove(dir.token());importSidecar(m,false);
        }
    }
    public static String message(Exception e){
        String message=e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();
        if(e instanceof SecurityException||message.contains("EACCES")||message.contains("EPERM")||message.contains("Permission denied")||message.contains("Operation not permitted"))return "目录不可访问，请在工具中授权图片所在目录；图库修改已保留";
        return message;
    }
    static class Conflict extends Exception{Conflict(String s){super(s);}}
    public static String xmpPreview(Models.MediaItem m,List<Models.Tag> tags){return baseName(m.name)+".xmp\n评分："+m.rating+"\n收藏："+m.favorite+"\n标签："+tags.size();}
}
