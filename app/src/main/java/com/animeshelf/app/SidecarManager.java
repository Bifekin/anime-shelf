package com.animeshelf.app;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;
public final class SidecarManager {
    public static final Object LOCK=new Object();
    static long locationGeneration;private long knownLocationGeneration=-1;
    private void refreshLocations(){if(knownLocationGeneration!=locationGeneration){listing.clear();listedAt.clear();scanDirectories.clear();tokenDirectory=null;directoryToken=null;knownLocationGeneration=locationGeneration;}}

    final AppDatabase db; final StorageAccess access;
    Runnable afterWrite=()->{};
    private final Map<String,StorageAccess.Ref> scanDirectories=new LinkedHashMap<String,StorageAccess.Ref>(16,.75f,true){protected boolean removeEldestEntry(Map.Entry<String,StorageAccess.Ref> entry){return size()>8;}};
    private StorageAccess.Ref directory(Models.MediaItem m)throws Exception{if(!scanSnapshot)return access.directory(m);String key=m.volume+"|"+m.relativePath+"|"+m.documentParent+"|"+new java.io.File(m.path).getParent();StorageAccess.Ref dir=scanDirectories.get(key);if(dir==null){dir=access.directory(m);scanDirectories.put(key,dir);}return dir;}

    static final class IndexedSidecars extends TreeMap<String,StorageAccess.Ref>{
        final Set<String> ambiguous=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        IndexedSidecars(Map<String,StorageAccess.Ref> source){super(String.CASE_INSENSITIVE_ORDER);for(Map.Entry<String,StorageAccess.Ref> entry:source.entrySet())if(entry.getKey().toLowerCase(Locale.ROOT).endsWith(".xmp")){if(put(entry.getKey(),entry.getValue())!=null)ambiguous.add(entry.getKey());}}
        StorageAccess.Ref named(String name)throws java.io.IOException{if(ambiguous.contains(name))throw new java.io.IOException("存在多个大小写不同的元数据文件");return get(name);}
    }
    static StorageAccess.Ref named(Map<String,StorageAccess.Ref> files,String name)throws java.io.IOException{return files instanceof IndexedSidecars?((IndexedSidecars)files).named(name):StorageAccess.named(files,name);}
    static StorageAccess.Ref paired(StorageAccess.Ref canonical, StorageAccess.Ref fullName) throws Conflict {
        if (canonical != null && fullName != null) throw new Conflict("两种 XMP 命名同时存在，请先选择保留的数据");
        return canonical == null ? fullName : canonical;
    }
    StorageAccess.Ref tokenDirectory;String directoryToken;
    private String externalDirectoryToken;
    private java.nio.file.attribute.FileTime externalDirectoryModified;
    final boolean scanSnapshot;
    long directoryListings,sidecarReads;
    private final Map<String,Map<String,StorageAccess.Ref>> listing=new LinkedHashMap<String,Map<String,StorageAccess.Ref>>(16,.75f,true){protected boolean removeEldestEntry(Map.Entry<String,Map<String,StorageAccess.Ref>> entry){return size()>8;}};
    private final Map<String,Long> listedAt=new HashMap<>();
    public SidecarManager(Context c,AppDatabase d){this(c,d,false);}
    SidecarManager(Context c,AppDatabase d,boolean snapshot){db=d;access=new StorageAccess(c);scanSnapshot=snapshot;}
    public static String baseName(String name){
        if(name==null)return "image";int i=name.lastIndexOf('.');return i>0?name.substring(0,i):name;
    }
    boolean fileTaskPending(long id){try(Cursor c=db.getReadableDatabase().rawQuery("SELECT 1 FROM file_journal WHERE media_id=? AND status IN('STAGING','COMMITTED','PURGING') LIMIT 1",new String[]{""+id})){return c.moveToFirst();}}
    static final class Job {int revision;String status="SAVED",baseline;long fileModified,fileSize;}
    private final Map<Long,Job> scanJobs=new HashMap<>();
    private boolean scanBatchPrepared;
    void prepareScanBatch(List<Models.MediaItem> rows){
        scanJobs.clear();scanBatchPrepared=scanSnapshot;if(!scanSnapshot||rows.isEmpty())return;List<String> marks=new ArrayList<>(),args=new ArrayList<>();for(Models.MediaItem m:rows){marks.add("?");args.add(""+m.id);}
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT media_id,revision,status,baseline_hash,file_modified,file_size FROM sidecar_jobs WHERE media_id IN("+String.join(",",marks)+")",args.toArray(new String[0]))){while(c.moveToNext()){Job j=new Job();j.revision=c.getInt(1);j.status=c.getString(2);j.baseline=c.getString(3);j.fileModified=c.getLong(4);j.fileSize=c.getLong(5);scanJobs.put(c.getLong(0),j);}}
    }
    private boolean unchanged(StorageAccess.Ref ref,Job previous){
        if(previous.baseline==null||!"SAVED".equals(previous.status))return false;
        try{long modified,size;if(scanSnapshot&&ref.file!=null){java.nio.file.attribute.BasicFileAttributes a=java.nio.file.Files.readAttributes(ref.file.toPath(),java.nio.file.attribute.BasicFileAttributes.class);modified=a.lastModifiedTime().toMillis();size=a.size();}else{modified=ref.modified();size=ref.size();}return modified>0&&modified==previous.fileModified&&size==previous.fileSize;}catch(Exception unavailable){return false;}
    }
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
        db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status=CASE WHEN revision=? THEN 'SAVED' ELSE 'PENDING' END,baseline_hash=?,error=NULL,saved_at=MAX(saved_at+1,?) WHERE media_id=?",new Object[]{revision,hash,System.currentTimeMillis(),id});
    }
    private void checkOwnership(Models.MediaItem m){} // Same stem formats intentionally share one XMP.
    private StorageAccess.Ref existing(StorageAccess.Ref dir,Models.MediaItem m)throws Exception{
        String token;if(scanSnapshot&&tokenDirectory==dir)token=directoryToken;else{token=dir.token();if(scanSnapshot){tokenDirectory=dir;directoryToken=token;}}Map<String,StorageAccess.Ref> files=listing.get(token);
        if(files==null||!scanSnapshot&&System.currentTimeMillis()-listedAt.getOrDefault(token,0L)>3000){files=new IndexedSidecars(access.list(dir));directoryListings++;listing.put(token,files);listedAt.put(token,System.currentTimeMillis());}
        StorageAccess.Ref a=named(files,baseName(m.name)+".xmp"),b=named(files,m.name+".xmp");
        return paired(a,b);
    }
    StorageAccess.Ref findSidecar(Models.MediaItem media)throws Exception{
        return existing(directory(media),media);
    }
    boolean acceptExternal(long id,String comparedHash)throws Exception{
        return acceptExternal(id,comparedHash,true);
    }
    void acceptCurrentExternal(long id)throws Exception{
        acceptExternal(id,null,false);
    }
    private boolean acceptExternal(long id,String comparedHash,boolean verifyComparison)throws Exception{
        synchronized(LOCK){
            refreshLocations();
            Models.MediaItem media=db.getMedia(id);
            if(media==null||media.offline||db.mediaState(id)!=0||fileTaskPending(id))
                throw new java.io.IOException("媒体暂不可读取，请先检查目录和未完成的文件任务");
            Job previous=job(id);
            StorageAccess.Ref dir=directory(media);
            if(access.hasPendingWrite(dir,baseName(media.name)+".xmp")||access.hasPendingWrite(dir,media.name+".xmp"))
                throw new java.io.IOException("此图片上次写入尚未恢复，请先处理写入恢复");
            String token=dir.token();
            java.nio.file.Path localDirectory=!verifyComparison&&dir.file!=null?dir.file.toPath():null;
            java.nio.file.attribute.FileTime directoryModified=localDirectory==null?null
                    :java.nio.file.Files.getLastModifiedTime(localDirectory);
            if(localDirectory==null||!token.equals(externalDirectoryToken)||!directoryModified.equals(externalDirectoryModified))
                listing.remove(token);
            StorageAccess.Ref ref=existing(dir,media);
            java.nio.file.Path localSidecar=ref==null||ref.file==null?null:ref.file.toPath();
            java.nio.file.attribute.FileTime before=localSidecar==null?null:java.nio.file.Files.getLastModifiedTime(localSidecar);
            byte[] raw=ref==null?null:access.read(ref,16*1024*1024);
            String hash=raw==null?null:StorageAccess.hash(raw);
            if(verifyComparison&&!Objects.equals(hash,comparedHash))throw new Conflict("外部 XMP 在比较后发生变化，请重新比较");
            XmpCodec.Data data;
            if(raw==null){
                data=new XmpCodec.Data();
                data.tagsPresent=true;
                data.rating=0;
                data.favorite=false;
            }else data=XmpCodec.read(raw);
            if(localDirectory!=null&&!directoryModified.equals(java.nio.file.Files.getLastModifiedTime(localDirectory))){
                listing.remove(token);
                throw new Conflict("读取期间目录发生变化，请重新核对外部 XMP");
            }
            if(localSidecar!=null&&(!before.equals(java.nio.file.Files.getLastModifiedTime(localSidecar))
                    ||raw.length!=java.nio.file.Files.size(localSidecar)))
                throw new Conflict("读取期间外部 XMP 发生变化，请重新核对");
            externalDirectoryToken=token;
            externalDirectoryModified=directoryModified;
            applyExternal(id,previous,data,hash,ref,false);
            return raw!=null;
        }
    }
    void checkBatchLibraryChoice(long id)throws Exception{
        refreshLocations();
        Models.MediaItem media=db.getMedia(id);
        if(media==null||media.offline||fileTaskPending(id))return;
        List<Models.MediaItem> peers=db.rawMedia("SELECT m.* FROM media m JOIN sidecar_jobs j ON j.media_id=m.id "
                +"WHERE m.sidecar_key=? AND m.id<>? AND m.deleted=0 AND m.offline=0 AND j.status<>'SAVED'",
                new String[]{LibrarySchema.key(media.volume,media.relativePath,media.name),Long.toString(id)});
        if(peers.isEmpty())return;
        StorageAccess.Ref target=findSidecar(media);
        Set<String> tags=tagNames(id);
        for(Models.MediaItem peer:peers){
            StorageAccess.Ref other=findSidecar(peer);
            boolean shared=target==null?other==null:other!=null&&target.token().equals(other.token());
            if(shared&&(media.rating!=peer.rating||media.favorite!=peer.favorite||!tags.equals(tagNames(peer.id))))
                throw new Conflict("同名图片共享一个 XMP，但图库标注不同，请逐张核对");
        }
    }
    private Set<String> tagNames(long id){
        Set<String> names=new HashSet<>();
        for(Models.Tag tag:db.getTagsForMedia(id))names.add(tag.name);
        return names;
    }
    public void importSidecar(Models.MediaItem m){importSidecar(m,false);}
    public enum ScanImport { NO_FILE, UNCHANGED, IMPORTED, CONFLICT, FAILED, SKIPPED }
    public ScanImport importForScan(Models.MediaItem m){return importForScan(m,true);}
    ScanImport importForScan(Models.MediaItem m,boolean verifyContents){
        synchronized(LOCK){
            refreshLocations();
            if(m==null||m.offline)return ScanImport.SKIPPED;
            // Scan candidates already come from a bounded online/non-trash query.
            // No-file results cannot change annotations; defer per-record safety
            // queries until a sidecar is present. The read path rechecks under LOCK.
            if(!scanSnapshot){if(fileTaskPending(m.id))return ScanImport.SKIPPED;try(android.database.Cursor flags=db.getReadableDatabase().rawQuery("SELECT deleted FROM media WHERE id=?",new String[]{""+m.id})){if(!flags.moveToFirst()||flags.getInt(0)!=0)return ScanImport.SKIPPED;}}
            try{
                Job previous=scanBatchPrepared?scanJobs.get(m.id):job(m.id);if(previous==null)previous=new Job();
                StorageAccess.Ref dir=directory(m),ref=existing(dir,m);
                if(ref==null){
                    if(previous.baseline==null)return ScanImport.NO_FILE;
                    if(fileTaskPending(m.id))return ScanImport.SKIPPED;
                    Job latest=job(m.id);
                    if(latest.baseline==null)return ScanImport.NO_FILE;
                    if(access.hasPendingWrite(dir,baseName(m.name)+".xmp")||access.hasPendingWrite(dir,m.name+".xmp"))return ScanImport.SKIPPED;
                    state(m.id,"CONFLICT","原有 XMP 已从外部删除，请核对图库标注");
                    return ScanImport.CONFLICT;
                }
                if(!verifyContents&&unchanged(ref,previous))return ScanImport.UNCHANGED;
                if(fileTaskPending(m.id))return ScanImport.SKIPPED;
                String before=previous.baseline;
                if(readSidecar(m,false,verifyContents))return Objects.equals(before,job(m.id).baseline)?ScanImport.UNCHANGED:ScanImport.IMPORTED;
                return "CONFLICT".equals(job(m.id).status)?ScanImport.CONFLICT:ScanImport.FAILED;
            }catch(Conflict e){state(m.id,"CONFLICT",e.getMessage());return ScanImport.CONFLICT;}
            catch(Exception e){return ScanImport.FAILED;}
        }
    }
    public boolean importSidecar(Models.MediaItem m,boolean force){return readSidecar(m,force,false);}
    private boolean readSidecar(Models.MediaItem m,boolean force,boolean verifyContents){
        synchronized(LOCK){
            refreshLocations();
            if(m!=null&&fileTaskPending(m.id))return false;
            if(m==null)return false;
            m=db.getMedia(m.id);if(m==null)return false;
            try(Cursor flags=db.getReadableDatabase().rawQuery("SELECT deleted FROM media WHERE id=?",new String[]{""+m.id})){if(!flags.moveToFirst()||flags.getInt(0)!=0)return false;}
            try{
                StorageAccess.Ref dir=directory(m),ref=existing(dir,m);if(ref==null)return true;
                StorageAccess.Ref full=named(listing.get(dir.token()),m.name+".xmp");if(full==null||!full.token().equals(ref.token()))checkOwnership(m);
                Job j=job(m.id);
                if(!verifyContents&&!force&&j.baseline!=null&&"SAVED".equals(j.status)&&ref.modified()>0&&ref.modified()==j.fileModified&&ref.size()==j.fileSize)return true;
                sidecarReads++;byte[] raw=access.read(ref,16*1024*1024);String hash=StorageAccess.hash(raw);
                if(hash.equals(j.baseline)&&!force){
                    db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET file_modified=?,file_size=? WHERE media_id=?",new Object[]{ref.modified(),ref.size(),m.id});return true;
                }
                if(!force&&!"SAVED".equals(j.status)){state(m.id,"CONFLICT","外部 XMP 已改变，本地也有未保存修改");return false;}
                applyExternal(m.id,j,XmpCodec.read(raw),hash,ref,!force);
                return true;
            }catch(Conflict e){state(m.id,"CONFLICT",e.getMessage());}
            catch(Exception e){if(!"SAVED".equals(job(m.id).status))state(m.id,"FAILED",message(e));}
            return false;
        }
    }
    private void applyExternal(long id,Job previous,XmpCodec.Data data,String hash,StorageAccess.Ref ref,boolean requireClean)throws Conflict{
        SQLiteDatabase sql=db.getWritableDatabase();
        String[] args={Long.toString(id)};
        sql.beginTransaction();
        try{
            Job latest=job(id);
            if(latest.revision!=previous.revision||(requireClean&&!"SAVED".equals(latest.status)))
                throw new Conflict("读取期间发生本地修改，已保留两边数据");
            sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            if(data.tagsPresent)sql.delete("media_tags","media_id=?",args);
            for(String tag:data.tags){
                long tagId=db.createMetadataTag(tag);
                if(tagId>0)db.addTagToMedia(id,tagId,"IMPORT",1);
            }
            if(data.rating!=null)db.setRating(id,data.rating);
            if(data.favorite!=null)db.setFavorite(id,data.favorite);
            sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            if(data.tagsPresent)TagSearchIndex.bumpRevision(sql);
            LibrarySchema.bumpLibraryRevision(sql);
            saved(id,previous.revision,hash);
            sql.execSQL("UPDATE sidecar_jobs SET file_modified=?,file_size=? WHERE media_id=?",
                    new Object[]{ref==null?0:ref.modified(),ref==null?0:ref.size(),id});
            sql.delete("sidecar_receipts","media_id=?",args);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
    public boolean export(Models.MediaItem m){return m!=null&&exportById(m.id);}
    public boolean exportById(long id){return exportById(id,false);}
    public boolean exportById(long id,boolean force){
        synchronized(LOCK){
            refreshLocations();
            Job j=job(id);
            Models.MediaItem m=db.getMedia(id);if(m==null)return false;
            if(fileTaskPending(id)){state(id,"WAITING_FILE","文件任务尚未完成，处理后会继续保存标注");return false;}
            // A queue batch may have been read just before trash acquired this lock.
            if(db.mediaState(id)!=0)return false;
            if(m.offline){state(id,"FAILED","文件暂不可访问，请授权并扫描后保存");return false;}
            try{
                checkOwnership(m);StorageAccess.Ref dir=directory(m);
                if(access.recoverFor(dir,baseName(m.name)+".xmp")+access.recoverFor(dir,m.name+".xmp")>0)throw new Exception("此图片上次写入尚未恢复，请检查目录授权");
                StorageAccess.Ref ref=existing(dir,m);String writeName=ref!=null&&named(listing.get(dir.token()),m.name+".xmp")!=null?m.name+".xmp":baseName(m.name)+".xmp";

                byte[] original=ref==null?null:access.read(ref,16*1024*1024);
                // The file can be verified just before process death, before the
                // database commits SAVED. Recognize only our exact durable receipt.
                boolean recovered=reconcileReceipt(id,ref,original);j=job(id);if(recovered&&"SAVED".equals(j.status))return true;
                if(original!=null){
                    XmpCodec.read(original);String hash=StorageAccess.hash(original);
                    if(!force&&j.baseline==null){
                        XmpCodec.Data external=XmpCodec.read(original);Set<String> local=new LinkedHashSet<>();for(Models.Tag t:db.getTagsForMedia(id))local.add(t.name);
                        if(local.equals(external.tags)&&(external.rating==null||external.rating==m.rating)&&(external.favorite==null||external.favorite==m.favorite))j.baseline=hash;
                    }
                    if(!force&&(j.baseline==null||!j.baseline.equals(hash)))throw new Conflict("外部数据与本地版本不同，请先比较后选择");
                }else if(j.baseline!=null&&!force)throw new Conflict("原有 XMP 已从外部删除，请确认是否重新创建");
                List<String> names=new ArrayList<>();
                for(Models.Tag t:db.getTagsForMedia(id))names.add(t.name);
                byte[] data=XmpCodec.write(original,names,m.rating,m.favorite);
                String hash=StorageAccess.hash(data),target=ref==null?dir.token()+"/"+baseName(m.name)+".xmp":ref.token();
                db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO sidecar_receipts(media_id,revision,expected_hash,target) VALUES(?,?,?,?)",new Object[]{id,j.revision,hash,target});
                StorageAccess.Ref written=access.saveChecked(dir,writeName,ref,data,original);
                Map<String,StorageAccess.Ref> cached=listing.get(dir.token());if(cached!=null)cached.put(writeName,written);
                afterWrite.run();
                SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();try{
                    saved(id,j.revision,hash);
                    sql.execSQL("UPDATE sidecar_jobs SET file_modified=?,file_size=? WHERE media_id=?",new Object[]{written.file==null?0:written.modified(),data.length,id});
                    sql.delete("sidecar_receipts","media_id=?",new String[]{""+id});sql.setTransactionSuccessful();
                }finally{sql.endTransaction();}
                // Refresh saved siblings; preserve unsaved sibling edits as explicit conflicts.
                List<Models.MediaItem> peers=db.rawMedia("SELECT * FROM media WHERE sidecar_key=? AND id<>? AND offline=0 AND deleted=0",new String[]{LibrarySchema.key(m.volume,m.relativePath,m.name),""+id});
                for(Models.MediaItem peer:peers){Set<String> local=new LinkedHashSet<>();for(Models.Tag t:db.getTagsForMedia(peer.id))local.add(t.name);
                    if("SAVED".equals(job(peer.id).status))readSidecar(peer,false,true);
                    else if(local.equals(new LinkedHashSet<>(names))&&peer.rating==m.rating&&peer.favorite==m.favorite)readSidecar(peer,true,true);
                    else state(peer.id,"CONFLICT","同名图片共享的 XMP 已保存；本地改动保留，请核对");}
                return "SAVED".equals(job(id).status);
            }catch(Conflict e){state(id,"CONFLICT",e.getMessage());}
            catch(Exception e){state(id,"FAILED",message(e));}return false;
        }
    }
    private boolean reconcileReceipt(long id,StorageAccess.Ref ref,byte[] raw)throws Exception{
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT revision,expected_hash,target FROM sidecar_receipts WHERE media_id=?",new String[]{""+id})){
            if(!c.moveToFirst())return false;
            String target=c.getString(2);boolean same=ref!=null&&target.equals(ref.token());
            // New-document SAF URIs are not known until allocation. The stable
            // parent/name key is checked against the current media directory too.
            if(ref!=null&&!same){Models.MediaItem m=db.getMedia(id);same=target.equals(directory(m).token()+"/"+baseName(m.name)+".xmp");}
            boolean matched=same&&raw!=null&&c.getString(1).equals(StorageAccess.hash(raw));
            SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();try{
                if(matched){saved(id,c.getInt(0),c.getString(1));sql.execSQL("UPDATE sidecar_jobs SET file_modified=?,file_size=? WHERE media_id=?",new Object[]{ref.file==null?0:ref.modified(),raw.length,id});}
                sql.delete("sidecar_receipts","media_id=?",new String[]{""+id});sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}return matched;
        }
    }
    public void convertLegacy(Models.MediaItem m)throws Exception{
        synchronized(LOCK){
            refreshLocations();
            if(m==null||fileTaskPending(m.id))throw new java.io.IOException("图片有未完成的文件任务，请先处理文件任务");
            checkOwnership(m);StorageAccess.Ref dir=directory(m);Map<String,StorageAccess.Ref> files=access.list(dir);
            StorageAccess.Ref old=named(files,m.name+".xmp");
            if(old==null)throw new Exception("没有旧命名 XMP");
            if(named(files,baseName(m.name)+".xmp")!=null)throw new Conflict("同名 XMP 已存在，不能覆盖");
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
