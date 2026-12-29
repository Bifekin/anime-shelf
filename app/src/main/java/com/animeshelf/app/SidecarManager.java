package com.animeshelf.app;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import java.io.InterruptedIOException;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;

public final class SidecarManager {
    public static final Object LOCK=new Object();
    static long locationGeneration;private long knownLocationGeneration=-1;
    void refreshLocations(){if(knownLocationGeneration!=locationGeneration){if(restoreReader!=null)restoreReader.clear();listing.clear();listedAt.clear();scanDirectories.clear();tokenDirectory=null;directoryToken=null;knownLocationGeneration=locationGeneration;}}

    final AppDatabase db; final StorageAccess access;
    Runnable afterWrite=()->{};
    // Bound to one durable save run, including after service/process restart.
    long requiredSelection;
    boolean conflictBatch;
    static final class OutsideSelection extends IllegalStateException {
        OutsideSelection(){super("共享 XMP 涉及未选图片，已跳过");}
    }
    private void checkSharedTarget(Models.MediaItem m,String name){
        if(requiredSelection==0||!name.equalsIgnoreCase(canonicalName(m)))return;
        try(Cursor peers=db.getReadableDatabase().rawQuery("SELECT 1 FROM media p WHERE p.sidecar_key=?"
                +" AND p.deleted=0 AND p.hidden=0 AND p.id<>? AND NOT EXISTS"
                +" (SELECT 1 FROM metadata_save_items i WHERE i.run_id=? AND i.media_id=p.id) LIMIT 1",
                new String[]{LibrarySchema.key(m.volume,m.relativePath,m.name),
                        Long.toString(m.id),Long.toString(requiredSelection)})){
            if(peers.moveToFirst())throw new OutsideSelection();
        }
    }
    private final Map<String,StorageAccess.Ref> scanDirectories=new LinkedHashMap<String,StorageAccess.Ref>(16,.75f,true){protected boolean removeEldestEntry(Map.Entry<String,StorageAccess.Ref> entry){return size()>8;}};
    private StorageAccess.Ref directory(Models.MediaItem m)throws Exception{if(!scanSnapshot)return access.directory(m);String key=m.volume+"|"+m.relativePath+"|"+m.documentParent+"|"+new java.io.File(m.path).getParent();StorageAccess.Ref dir=scanDirectories.get(key);if(dir==null){dir=access.directory(m);scanDirectories.put(key,dir);}return dir;}

    static final class IndexedSidecars extends TreeMap<String,StorageAccess.Ref>{
        final Set<String> ambiguous=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        IndexedSidecars(Map<String,StorageAccess.Ref> source){this(source,true);}
        IndexedSidecars(Map<String,StorageAccess.Ref> source,boolean cleanParts){
            super(String.CASE_INSENSITIVE_ORDER);
            for(Map.Entry<String,StorageAccess.Ref> entry:source.entrySet()){
                String key=entry.getKey();
                if(StorageAccess.isPartFileName(key)){
                    StorageAccess.Ref ref=entry.getValue();
                    if(cleanParts&&ref!=null&&ref.file!=null&&ref.file.delete()){/* cleaned stale .xmp.part */}
                    continue;
                }
                if(key.toLowerCase(Locale.ROOT).endsWith(".xmp")||key.toLowerCase(Locale.ROOT).endsWith(".asxmp")){
                    if(put(key,entry.getValue())!=null)ambiguous.add(key);
                }
            }
        }
        StorageAccess.Ref named(String name)throws java.io.IOException{if(ambiguous.contains(name))throw new java.io.IOException("存在多个大小写不同的元数据文件");return get(name);}
    }
    static StorageAccess.Ref named(Map<String,StorageAccess.Ref> files,String name)throws java.io.IOException{if(name==null)return null;return files instanceof IndexedSidecars?((IndexedSidecars)files).named(name):StorageAccess.named(files,name);}
    static StorageAccess.Ref paired(StorageAccess.Ref canonical, StorageAccess.Ref fullName) throws Conflict {
        if (canonical != null && fullName != null) throw new Conflict("两种 XMP 命名同时存在，请先选择保留的数据");
        return canonical == null ? fullName : canonical;
    }
    static StorageAccess.Ref paired(StorageAccess access, StorageAccess.Ref canonical, StorageAccess.Ref fullName) throws Exception {
        if (canonical != null && fullName != null) {
            if (access != null) {
                try {
                    byte[] a = access.read(canonical, 16 * 1024 * 1024);
                    byte[] b = access.read(fullName, 16 * 1024 * 1024);
                    if (Arrays.equals(a,b)) {
                        XmpCodec.read(a);
                        return canonical;
                    }
                } catch (Exception ignored) {
                    // Fall through to explicit conflict if either file cannot be read.
                }
            }
            throw new Conflict("两种 XMP 命名同时存在，请先选择保留的数据");
        }
        return canonical == null ? fullName : canonical;
    }
    StorageAccess.Ref tokenDirectory;String directoryToken;
    RestoreSidecars restoreReader;
    RestoreSidecars restoreReader(){
        if(restoreReader==null)restoreReader=new RestoreSidecars(this);
        return restoreReader;
    }
    final boolean scanSnapshot;
    long directoryListings,sidecarReads,sidecarJobWriteTransactions;
    private final Map<String,Map<String,StorageAccess.Ref>> listing=new LinkedHashMap<String,Map<String,StorageAccess.Ref>>(16,.75f,true){protected boolean removeEldestEntry(Map.Entry<String,Map<String,StorageAccess.Ref>> entry){return size()>8;}};
    private final Map<String,Long> listedAt=new HashMap<>();
    public SidecarManager(Context c,AppDatabase d){this(c,d,false);}
    SidecarManager(Context c,AppDatabase d,boolean snapshot){db=d;access=new StorageAccess(c);scanSnapshot=snapshot;}
    public static String baseName(String name){
        if(name==null)return "image";int i=name.lastIndexOf('.');return i>0?name.substring(0,i):name;
    }
    boolean fileTaskPending(long id){try(Cursor c=db.getReadableDatabase().rawQuery("SELECT 1 FROM hidden_records WHERE media_id=? AND state<>1 UNION ALL SELECT 1 FROM file_journal WHERE media_id=? AND status IN('STAGING','COMMITTED','PURGING') LIMIT 1",new String[]{""+id,""+id})){return c.moveToFirst();}}
    static String canonicalName(Models.MediaItem media){return media.hidden?media.id+".asxmp":baseName(media.name)+".xmp";}
    static String legacyName(Models.MediaItem media){return media.hidden?null:media.name+".xmp";}
    static final class Job {int revision;String status="SAVED",baseline;long fileModified,fileSize;}
    private final Map<Long,Job> scanJobs=new HashMap<>();
    private final Set<Long> scanPendingFileTasks=new HashSet<>();
    private boolean scanBatchPrepared;
    void prepareScanBatch(List<Models.MediaItem> rows){
        scanJobs.clear();scanPendingFileTasks.clear();scanBatchPrepared=scanSnapshot;if(!scanSnapshot||rows.isEmpty())return;
        String[] args=new String[rows.size()];
        for(int i=0;i<rows.size();i++)args[i]=Long.toString(rows.get(i).id);
        String marks=BulkMetadataEdit.marks(rows.size());
        SQLiteDatabase readable=db.getReadableDatabase();
        try(Cursor c=readable.rawQuery("SELECT media_id,revision,status,baseline_hash,file_modified,file_size FROM sidecar_jobs WHERE media_id IN("+marks+")",args)){
            while(c.moveToNext()){Job j=new Job();j.revision=c.getInt(1);j.status=c.getString(2);j.baseline=c.getString(3);j.fileModified=c.getLong(4);j.fileSize=c.getLong(5);scanJobs.put(c.getLong(0),j);}
        }
        try(Cursor c=readable.rawQuery("SELECT media_id FROM file_journal WHERE media_id IN("+marks+") AND status IN('STAGING','COMMITTED','PURGING')",args)){
            while(c.moveToNext())scanPendingFileTasks.add(c.getLong(0));
        }
    }
    private boolean unchanged(StorageAccess.Ref ref,Job previous){
        if(previous.baseline==null||!"SAVED".equals(previous.status))return false;
        try{long modified,size;if(scanSnapshot&&ref.file!=null){java.nio.file.attribute.BasicFileAttributes a=java.nio.file.Files.readAttributes(ref.file.toPath(),java.nio.file.attribute.BasicFileAttributes.class);modified=a.lastModifiedTime().toMillis();size=a.size();}else{modified=ref.modified();size=ref.size();}return modified>0&&modified==previous.fileModified&&size==previous.fileSize;}catch(Exception unavailable){return false;}
    }
    Job job(long id){
        Job j=new Job();
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT revision,status,baseline_hash,file_modified,file_size FROM sidecar_jobs WHERE media_id=?",new String[]{""+id})){
            if(c.moveToFirst()){j.revision=c.getInt(0);j.status=c.getString(1);j.baseline=c.getString(2);j.fileModified=c.getLong(3);j.fileSize=c.getLong(4);}
        }return j;
    }
    void state(long id,String status,String error){
        SQLiteDatabase s=db.getWritableDatabase();
        s.execSQL("INSERT OR IGNORE INTO sidecar_jobs(media_id) VALUES(?)",new Object[]{id});
        s.execSQL("UPDATE sidecar_jobs SET status=?,error=? WHERE media_id=?",new Object[]{status,error,id});
        sidecarJobWriteTransactions++;
    }
    void saved(long id,int revision,String hash){
        db.getWritableDatabase().execSQL("INSERT OR IGNORE INTO sidecar_jobs(media_id) VALUES(?)",new Object[]{id});
        db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status=CASE WHEN revision=? THEN 'SAVED' ELSE 'PENDING' END,baseline_hash=?,error=NULL,saved_at=MAX(saved_at+1,?) WHERE media_id=?",new Object[]{revision,hash,System.currentTimeMillis(),id});
    }
    private void checkOwnership(Models.MediaItem m){} // Same stem formats intentionally share one XMP.
    private StorageAccess.Ref existing(StorageAccess.Ref dir,Models.MediaItem m)throws Exception{
        String token;if(scanSnapshot&&tokenDirectory==dir)token=directoryToken;else{token=dir.token();if(scanSnapshot){tokenDirectory=dir;directoryToken=token;}}Map<String,StorageAccess.Ref> files=listing.get(token);
        if(files==null||!scanSnapshot&&System.currentTimeMillis()-listedAt.getOrDefault(token,0L)>3000){
            files=new IndexedSidecars(access.list(dir));
            directoryListings++;
            listing.put(token,files);
            listedAt.put(token,System.currentTimeMillis());
        }
        StorageAccess.Ref a=named(files,canonicalName(m)),b=named(files,legacyName(m));
        return paired(access,a,b);
    }
    StorageAccess.Ref findSidecar(Models.MediaItem media)throws Exception{
        return existing(directory(media),media);
    }
    boolean acceptExternal(long id,String comparedHash)throws Exception{
        return acceptExternal(id,comparedHash,true,false,null);
    }
    void acceptCurrentExternal(long id)throws Exception{
        acceptExternal(id,null,false,false,null);
    }
    boolean acceptCurrentExternal(long id,boolean skipIfDeleted)throws Exception{
        return acceptExternal(id,null,false,skipIfDeleted,null);
    }
    // A missing file can be an explicit reset. Only an opted-in deletion skip
    // omits both the import and its batch acknowledgement.
    boolean adoptForBatch(long id,String compared,boolean skipIfDeleted,java.util.function.Consumer<SQLiteDatabase> acknowledge)throws Exception{
        boolean present=acceptExternal(id,compared,true,skipIfDeleted,acknowledge);
        return present || !skipIfDeleted;
    }
    static boolean hasCoreFields(XmpCodec.Data data){
        return data!=null && !data.hasUnreadableTags() && (data.updatesTags() || data.rating!=null || data.favorite!=null);
    }
    private static void requireCoreFields(XmpCodec.Data data)throws Conflict{
        if(!hasCoreFields(data))throw new Conflict("外部 XMP 未提供标签、评分或收藏，已保留当前标注");
    }
    private boolean acceptExternal(long id,String comparedHash,boolean verifyComparison,boolean skipIfDeleted,
                                   java.util.function.Consumer<SQLiteDatabase> acknowledge)throws Exception{
        synchronized(LOCK){
            refreshLocations();
            Models.MediaItem media=db.getMedia(id);
            if(media==null||media.offline||db.mediaState(id)!=0||fileTaskPending(id))
                throw new java.io.IOException("媒体暂不可读取，请先检查目录和未完成的文件任务");
            Job previous=job(id);
            if(acknowledge!=null && !"CONFLICT".equals(previous.status))throw new Conflict("冲突状态已变化");
            External input;
            try {
                input=readExternal(media,comparedHash,verifyComparison,skipIfDeleted,false);
            } catch (XmpCodec.IncompleteTags incomplete) {
                Job now=job(id);
                if(now.revision==previous.revision && Objects.equals(now.baseline,previous.baseline)
                        && now.status.equals(previous.status)) state(id,"CONFLICT",incomplete.getMessage());
                throw incomplete;
            }
            if(input==null)return false;
            boolean adopt=verifyComparison || "CONFLICT".equals(previous.status);
            if(adopt)requireCoreFields(input.data);
            applyExternal(id,previous,input.data,input.hash,input.match.ref(),
                    adopt?ImportUse.ADOPT:ImportUse.RESTORE,acknowledge);
            return input.hash!=null;
        }
    }

    record External(Models.MediaItem media,RestoreSidecars.Match match,XmpCodec.Data data,
                    String hash,long modified,long size) {}

    void requireRecovered(StorageAccess.Ref dir,Models.MediaItem media)throws Exception{
        if(access.hasPendingWrite(dir,canonicalName(media))||access.hasPendingWrite(dir,legacyName(media)))
            throw new java.io.IOException("此图片上次写入尚未恢复，请先处理写入恢复");
    }

    External readExternal(Models.MediaItem media,String comparedHash,boolean verifyComparison,
                          boolean skipIfDeleted,boolean checkOwner)throws Exception{
        StorageAccess.Ref dir=access.directory(media);
        requireRecovered(dir,media);
        var reader=restoreReader();
        var match=reader.find(dir,media,!verifyComparison||conflictBatch,checkOwner);
        StorageAccess.Ref ref=match.ref();
        byte[] raw;
        try{raw=ref==null?null:access.read(ref,16*1024*1024);}
        catch(Exception e){reader.forget(dir);throw e;}
        String hash=raw==null?null:StorageAccess.hash(raw);
        if(verifyComparison&&!Objects.equals(hash,comparedHash))throw new Conflict("外部 XMP 在比较后发生变化，请重新比较");
        if(raw==null&&skipIfDeleted)return null;
        XmpCodec.Data data;
        if(raw==null){
            data=new XmpCodec.Data();
            data.tagsPresent=true;
            data.rating=0;
            data.favorite=false;
        }else data=XmpCodec.read(raw);
        long modified=ref==null?0:ref.modified();
        long size=ref==null?0:ref.size();
        reader.verify(match,media,raw==null?0:raw.length);
        return new External(media,match,data.requireCompleteTags(),hash,modified,size);
    }

    static String dualComparisonHash(String canonicalHash,String legacyHash){
        return "dual:"+canonicalHash+"|"+legacyHash;
    }

    private void deleteRedundant(StorageAccess.Ref kept,String keptHash, StorageAccess.Ref ref,String hash) throws Exception {
        if (!Objects.equals(keptHash, StorageAccess.hash(access.read(kept,16*1024*1024)))
                || !Objects.equals(hash, StorageAccess.hash(access.read(ref,16*1024*1024))))
            throw new Conflict("外部 XMP 已变化，保留两份文件，请重新比较");
        access.delete(ref);
    }

    boolean acceptDualExternal(long id,boolean useLegacy,String expectedCanonicalHash,String expectedLegacyHash)throws Exception{
        synchronized(LOCK){
            refreshLocations();
            Models.MediaItem media=db.getMedia(id);
            if(media==null||media.offline||db.mediaState(id)!=0||fileTaskPending(id))
                throw new java.io.IOException("媒体暂不可读取，请先检查目录和未完成的文件任务");
            Job previous=job(id);
            StorageAccess.Ref dir=directory(media);
            String canonicalName=canonicalName(media);
            String fullName=legacyName(media);
            if(access.hasPendingWrite(dir,canonicalName)||access.hasPendingWrite(dir,fullName))
                throw new java.io.IOException("此图片上次写入尚未恢复，请先处理写入恢复");
            String token=dir.token();
            listing.remove(token);
            Map<String,StorageAccess.Ref> files=new IndexedSidecars(access.list(dir));
            directoryListings++;listing.put(token,files);listedAt.put(token,System.currentTimeMillis());
            StorageAccess.Ref canonical=named(files,canonicalName);
            StorageAccess.Ref fullRef=named(files,fullName);
            if(canonical==null||fullRef==null)
                throw new Conflict("双 XMP 共存状态已变化，请重新核对");
            byte[] canonicalRaw=access.read(canonical,16*1024*1024);
            byte[] fullRaw=access.read(fullRef,16*1024*1024);
            String canonicalHash=StorageAccess.hash(canonicalRaw);
            String fullHash=StorageAccess.hash(fullRaw);
            if(!Objects.equals(canonicalHash,expectedCanonicalHash)||!Objects.equals(fullHash,expectedLegacyHash))
                throw new Conflict("外部 XMP 在比较后发生变化，请重新比较");
            byte[] chosenRaw=useLegacy?fullRaw:canonicalRaw;
            XmpCodec.Data chosenData=XmpCodec.readForSync(chosenRaw);
            requireCoreFields(chosenData);
            byte[] discarded=useLegacy?canonicalRaw:fullRaw;
            XmpMerger.requirePreserved(XmpCodec.read(discarded),discarded,chosenRaw);
            StorageAccess.Ref written=canonical;
            if(useLegacy&&!fullHash.equals(canonicalHash)){
                written=access.saveChecked(dir,canonicalName,canonical,fullRaw,canonicalRaw);
                files.put(canonicalName,written);
                afterWrite.run();
            }
            deleteRedundant(written,useLegacy?fullHash:canonicalHash,fullRef,fullHash);
            files.remove(fullName);
            String finalHash=useLegacy?fullHash:canonicalHash;
            applyExternal(id,previous,chosenData,finalHash,written,ImportUse.ADOPT);
            Models.MediaItem updated=db.getMedia(id);
            if(updated!=null)refreshSharedSiblings(updated,new ArrayList<>(tagNames(id)));
            return true;
        }
    }

    boolean mergeConflict(long id)throws Exception{
        return mergeConflict(id,null,false);
    }

    boolean mergeConflict(long id,String comparedHash,boolean verifyComparison)throws Exception{
        synchronized(LOCK){
            refreshLocations();
            Models.MediaItem media=db.getMedia(id);
            if(media==null||media.offline||db.mediaState(id)!=0||fileTaskPending(id))
                throw new java.io.IOException("媒体暂不可读取，请先检查目录和未完成的文件任务");
            Job previous=job(id);
            StorageAccess.Ref dir=directory(media);
            String canonicalName=canonicalName(media);
            String fullName=legacyName(media);
            if(access.hasPendingWrite(dir,canonicalName)||access.hasPendingWrite(dir,fullName))
                throw new java.io.IOException("此图片上次写入尚未恢复，请先处理写入恢复");
            String token=dir.token();
            listing.remove(token);
            Map<String,StorageAccess.Ref> files=new IndexedSidecars(access.list(dir));
            directoryListings++;listing.put(token,files);listedAt.put(token,System.currentTimeMillis());
            StorageAccess.Ref canonical=named(files,canonicalName);
            StorageAccess.Ref fullRef=named(files,fullName);
            List<String> localTags=new ArrayList<>();
            for(Models.Tag t:db.getTagsForMedia(id))localTags.add(t.name);
            XmpCodec.Data libData=XmpMerger.fromLibrary(localTags,media.rating,media.favorite);

            checkSharedTarget(media,canonical==null&&fullRef!=null?fullName:canonicalName);
            if(canonical!=null&&fullRef!=null){
                byte[] canonicalRaw=access.read(canonical,16*1024*1024);
                byte[] fullRaw=access.read(fullRef,16*1024*1024);
                String canonicalHash=StorageAccess.hash(canonicalRaw);
                String fullHash=StorageAccess.hash(fullRaw);
                if(verifyComparison){
                    String expected=canonicalHash.equals(fullHash)?canonicalHash:dualComparisonHash(canonicalHash,fullHash);
                    if(!Objects.equals(expected,comparedHash)&&!Objects.equals(dualComparisonHash(canonicalHash,fullHash),comparedHash))
                        throw new Conflict("外部 XMP 在比较后发生变化，请重新比较");
                }
                XmpCodec.Data canonicalData=XmpCodec.readForSync(canonicalRaw),fullData=XmpCodec.readForSync(fullRaw);
                XmpMerger.MergedResult extMerged=XmpMerger.merge(canonicalData,canonicalRaw,fullData,fullRaw);
                XmpMerger.MergedResult combined=XmpMerger.merge(
                        libData,null,
                        XmpMerger.fromLibrary(extMerged.tags,extMerged.rating,extMerged.favorite),null);
                XmpMerger.MergedResult merged=new XmpMerger.MergedResult(
                        combined.tags,combined.rating,combined.favorite,
                        extMerged.templateBytes,extMerged.templateParsed);
                byte[] mergedBytes=merged.toBytes();
                String mergedHash=StorageAccess.hash(mergedBytes);
                StorageAccess.Ref written=canonical;
                if(!mergedHash.equals(canonicalHash)){
                    // Do not write sidecar_receipts before applyExternal: retry is idempotent and ensures DB imports merged tags.
                    written=access.saveChecked(dir,canonicalName,canonical,mergedBytes,canonicalRaw);
                    files.put(canonicalName,written);
                    afterWrite.run();
                }
                deleteRedundant(written,mergedHash,fullRef,fullHash);
                files.remove(fullName);
                XmpCodec.Data mergedData=XmpMerger.fromLibrary(merged.tags,merged.rating,merged.favorite);
                applyExternal(id,previous,mergedData,mergedHash,written,ImportUse.MERGED);
                Models.MediaItem updated=db.getMedia(id);
                if(updated!=null)refreshSharedSiblings(updated,new ArrayList<>(merged.tags));
                return true;
            }

            StorageAccess.Ref ref=canonical!=null?canonical:fullRef;
            String writeName=canonical==null&&fullRef!=null?fullName:canonicalName;
            byte[] raw=ref==null?null:access.read(ref,16*1024*1024);
            String origHash=raw==null?null:StorageAccess.hash(raw);
            if(verifyComparison&&!Objects.equals(origHash,comparedHash))
                throw new Conflict("外部 XMP 在比较后发生变化，请重新比较");
            XmpCodec.Data external=raw==null?null:XmpCodec.readForSync(raw);
            XmpMerger.MergedResult merged=XmpMerger.merge(libData,null,external,raw);
            byte[] mergedBytes=merged.toBytes();
            String mergedHash=StorageAccess.hash(mergedBytes);
            StorageAccess.Ref written=ref;
            if(raw==null||!mergedHash.equals(origHash)){
                // Intentionally omit sidecar_receipts: if crash happens before applyExternal, retry is idempotent
                // and ensures merged external tags are imported into SQLite rather than silently marked SAVED.
                written=access.saveChecked(dir,writeName,ref,mergedBytes,raw);
                files.put(writeName,written);
                afterWrite.run();
            }
            XmpCodec.Data mergedData=XmpMerger.fromLibrary(merged.tags,merged.rating,merged.favorite);
            applyExternal(id,previous,mergedData,mergedHash,written,ImportUse.MERGED);
            Models.MediaItem updated=db.getMedia(id);
            if(updated!=null)refreshSharedSiblings(updated,new ArrayList<>(merged.tags));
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
            if(!scanSnapshot){if(fileTaskPending(m.id))return ScanImport.SKIPPED;try(android.database.Cursor flags=db.getReadableDatabase().rawQuery("SELECT deleted FROM media WHERE id=?",new String[]{""+m.id})){if(!flags.moveToFirst()||flags.getInt(0)!=0)return ScanImport.SKIPPED;}}
            try{
                Job previous=scanBatchPrepared?scanJobs.get(m.id):job(m.id);if(previous==null)previous=new Job();
                StorageAccess.Ref dir=directory(m),ref=existing(dir,m);
                if(ref==null){
                    if(previous.baseline==null)return ScanImport.NO_FILE;
                    if(fileTaskPending(m.id))return ScanImport.SKIPPED;
                    Job latest=job(m.id);
                    if(latest.baseline==null)return ScanImport.NO_FILE;
                    if(access.hasPendingWrite(dir,canonicalName(m))||access.hasPendingWrite(dir,legacyName(m)))return ScanImport.SKIPPED;
                    state(m.id,"CONFLICT","原有 XMP 已从外部删除，请核对图库标注");
                    return ScanImport.CONFLICT;
                }
                if(!verifyContents&&unchanged(ref,previous))return ScanImport.UNCHANGED;
                if(scanBatchPrepared?scanPendingFileTasks.contains(m.id):fileTaskPending(m.id))return ScanImport.SKIPPED;
                String before=previous.baseline;
                if(readSidecar(m,false,verifyContents))return Objects.equals(before,job(m.id).baseline)?ScanImport.UNCHANGED:ScanImport.IMPORTED;
                return "CONFLICT".equals(job(m.id).status)?ScanImport.CONFLICT:ScanImport.FAILED;
            }catch(Conflict e){state(m.id,"CONFLICT",e.getMessage());return ScanImport.CONFLICT;}
            catch(Exception e){return ScanImport.FAILED;}
        }
    }

    private static final class ReadTask {
        final Models.MediaItem media;
        final Job previous;
        final StorageAccess.Ref ref;
        boolean readPerformed;
        String hash;
        long fileModified,fileSize;
        XmpCodec.Data parsed;
        Exception error;
        ReadTask(Models.MediaItem media,Job previous,StorageAccess.Ref ref){
            this.media=media;this.previous=previous;this.ref=ref;
        }
    }

    private static final class MissingCheck {
        final Models.MediaItem media;
        final StorageAccess.Ref dir;
        MissingCheck(Models.MediaItem media,StorageAccess.Ref dir){this.media=media;this.dir=dir;}
    }

    private static final class PendingScanWrite {
        static final int IMPORT=1, META_ONLY=2, CONFLICT=3, FAILED=4;
        final int kind;
        final long mediaId;
        final int revision;
        final XmpCodec.Data data;
        final String hash;
        final long fileModified,fileSize;
        final String error;
        PendingScanWrite(int kind,long mediaId,int revision,XmpCodec.Data data,String hash,long fileModified,long fileSize,String error){
            this.kind=kind;this.mediaId=mediaId;this.revision=revision;this.data=data;
            this.hash=hash;this.fileModified=fileModified;this.fileSize=fileSize;this.error=error;
        }
    }

    /**
     * Batch scan import: filters NO_FILE/UNCHANGED with zero I/O, reads & parses remaining XMPs
     * in parallel across PREFLIGHT_POOL, then applies all DB updates in a single transaction.
     */
    void importScanBatch(List<Models.MediaItem> rows,boolean verifyContents,ExecutorService pool,
                         BooleanSupplier cancelled,Map<String,Long> tagIdCache,
                         EnumMap<ScanImport,Integer> counts)throws Exception{
        if(rows.isEmpty())return;
        List<ReadTask> readTasks=new ArrayList<>();
        List<MissingCheck> missingChecks=new ArrayList<>();
        List<PendingScanWrite> earlyConflicts=new ArrayList<>();
        synchronized(LOCK){
            refreshLocations();
            prepareScanBatch(rows);
            for(Models.MediaItem m:rows){
                if(cancelled.getAsBoolean())throw new InterruptedIOException("扫描已暂停，已有进度已保存");
                if(m==null||m.offline){counts.merge(ScanImport.SKIPPED,1,Integer::sum);continue;}
                Job previous=scanJobs.get(m.id);
                if(previous==null)previous=new Job();
                StorageAccess.Ref dir,ref;
                try{
                    dir=directory(m);
                    ref=existing(dir,m);
                }catch(Conflict e){
                    earlyConflicts.add(new PendingScanWrite(PendingScanWrite.CONFLICT,m.id,previous.revision,null,null,0,0,e.getMessage()));
                    counts.merge(ScanImport.CONFLICT,1,Integer::sum);
                    continue;
                }catch(Exception e){
                    counts.merge(ScanImport.FAILED,1,Integer::sum);
                    continue;
                }
                if(ref==null){
                    if(previous.baseline==null){counts.merge(ScanImport.NO_FILE,1,Integer::sum);continue;}
                    missingChecks.add(new MissingCheck(m,dir));
                    continue;
                }
                if(!verifyContents&&unchanged(ref,previous)){counts.merge(ScanImport.UNCHANGED,1,Integer::sum);continue;}
                if(scanPendingFileTasks.contains(m.id)){counts.merge(ScanImport.SKIPPED,1,Integer::sum);continue;}
                readTasks.add(new ReadTask(m,previous,ref));
            }
        }
        // Step 2: Parallel disk read + SHA-256 + SAX parse off LOCK.
        if(!readTasks.isEmpty()){
            if(readTasks.size()>=4&&pool!=null){
                PerformanceBudget.refresh(db.appContext());
                int workers=PerformanceBudget.prepWorkers(3);
                int chunk=(readTasks.size()+workers-1)/workers;
                List<Future<?>> futures=new ArrayList<>(workers);
                for(int start=0;start<readTasks.size();start+=chunk){
                    final int from=start,to=Math.min(readTasks.size(),start+chunk);
                    futures.add(pool.submit(()->{
                        for(int i=from;i<to;i++){
                            if(cancelled.getAsBoolean()||Thread.currentThread().isInterrupted())return;
                            executeReadTask(readTasks.get(i));
                        }
                    }));
                }
                for(Future<?> f:futures){try{f.get();}catch(Exception ignored){}}
            }else{
                for(ReadTask task:readTasks){
                    if(cancelled.getAsBoolean())throw new InterruptedIOException("扫描已暂停，已有进度已保存");
                    executeReadTask(task);
                }
            }
            if(cancelled.getAsBoolean())throw new InterruptedIOException("扫描已暂停，已有进度已保存");
            for(ReadTask task:readTasks){
                if(task.readPerformed)sidecarReads++;
            }
        }
        if(readTasks.isEmpty()&&missingChecks.isEmpty()&&earlyConflicts.isEmpty())return;

        // Step 3: Re-verify state under LOCK and commit all writes in ONE transaction (or 0 transactions if nothing changed).
        synchronized(LOCK){
            Set<Long> checkIds=new LinkedHashSet<>();
            for(ReadTask t:readTasks)checkIds.add(t.media.id);
            for(MissingCheck mc:missingChecks)checkIds.add(mc.media.id);
            Map<Long,Boolean> liveMedia=new HashMap<>();
            Set<Long> activeFileTasks=new HashSet<>();
            Map<Long,Job> latestJobs=new HashMap<>();
            if(!checkIds.isEmpty()){
                String[] args=new String[checkIds.size()];
                int idx=0;for(Long id:checkIds)args[idx++]=Long.toString(id);
                String marks=BulkMetadataEdit.marks(checkIds.size());
                SQLiteDatabase readable=db.getReadableDatabase();
                try(Cursor c=readable.rawQuery("SELECT id,deleted FROM media WHERE id IN("+marks+")",args)){
                    while(c.moveToNext())liveMedia.put(c.getLong(0),c.getInt(1)==0);
                }
                try(Cursor c=readable.rawQuery("SELECT media_id FROM file_journal WHERE media_id IN("+marks+") AND status IN('STAGING','COMMITTED','PURGING')",args)){
                    while(c.moveToNext())activeFileTasks.add(c.getLong(0));
                }
                try(Cursor c=readable.rawQuery("SELECT media_id,revision,status,baseline_hash,file_modified,file_size FROM sidecar_jobs WHERE media_id IN("+marks+")",args)){
                    while(c.moveToNext()){
                        Job j=new Job();
                        j.revision=c.getInt(1);j.status=c.getString(2);j.baseline=c.getString(3);
                        j.fileModified=c.getLong(4);j.fileSize=c.getLong(5);
                        latestJobs.put(c.getLong(0),j);
                    }
                }
            }
            List<PendingScanWrite> writes=new ArrayList<>(earlyConflicts);
            for(MissingCheck mc:missingChecks){
                long id=mc.media.id;
                if(!Boolean.TRUE.equals(liveMedia.get(id))||activeFileTasks.contains(id)){counts.merge(ScanImport.SKIPPED,1,Integer::sum);continue;}
                Job latest=latestJobs.get(id);
                if(latest==null||latest.baseline==null){counts.merge(ScanImport.NO_FILE,1,Integer::sum);continue;}
                try{
                    if(access.hasPendingWrite(mc.dir,canonicalName(mc.media))||access.hasPendingWrite(mc.dir,legacyName(mc.media))){
                        counts.merge(ScanImport.SKIPPED,1,Integer::sum);continue;
                    }
                }catch(Exception ignored){counts.merge(ScanImport.FAILED,1,Integer::sum);continue;}
                writes.add(new PendingScanWrite(PendingScanWrite.CONFLICT,id,latest.revision,null,null,0,0,"原有 XMP 已从外部删除，请核对图库标注"));
                counts.merge(ScanImport.CONFLICT,1,Integer::sum);
            }
            for(ReadTask task:readTasks){
                long id=task.media.id;
                if(!Boolean.TRUE.equals(liveMedia.get(id))||activeFileTasks.contains(id)){counts.merge(ScanImport.SKIPPED,1,Integer::sum);continue;}
                Job latest=latestJobs.get(id);
                if(latest==null)latest=new Job();
                if(task.error!=null){
                    if(task.error instanceof Conflict){
                        writes.add(new PendingScanWrite(PendingScanWrite.CONFLICT,id,latest.revision,null,null,0,0,task.error.getMessage()));
                        counts.merge(ScanImport.CONFLICT,1,Integer::sum);
                    }else{
                        if(!"SAVED".equals(latest.status)){
                            writes.add(new PendingScanWrite(PendingScanWrite.FAILED,id,latest.revision,null,null,0,0,message(task.error)));
                        }
                        counts.merge(ScanImport.FAILED,1,Integer::sum);
                    }
                    continue;
                }
                if(task.hash.equals(latest.baseline)){
                    if(task.fileModified!=latest.fileModified||task.fileSize!=latest.fileSize){
                        writes.add(new PendingScanWrite(PendingScanWrite.META_ONLY,id,latest.revision,null,task.hash,task.fileModified,task.fileSize,null));
                    }
                    counts.merge(ScanImport.UNCHANGED,1,Integer::sum);
                    continue;
                }
                if(!"SAVED".equals(latest.status)||latest.revision!=task.previous.revision){
                    writes.add(new PendingScanWrite(PendingScanWrite.CONFLICT,id,latest.revision,null,null,0,0,"外部 XMP 已改变，本地也有未保存修改"));
                    counts.merge(ScanImport.CONFLICT,1,Integer::sum);
                    continue;
                }
                if(task.parsed==null){
                    // Baseline changed concurrently from matching to non-matching; fall back safely.
                    try{task.parsed=XmpCodec.read(access.read(task.ref,16*1024*1024));}
                    catch(Exception e){counts.merge(ScanImport.FAILED,1,Integer::sum);continue;}
                }
                if(task.parsed.hasUnreadableTags()){
                    writes.add(new PendingScanWrite(PendingScanWrite.CONFLICT,id,latest.revision,null,null,0,0,
                            XmpCodec.IncompleteTags.MESSAGE));
                    counts.merge(ScanImport.CONFLICT,1,Integer::sum);
                    continue;
                }
                writes.add(new PendingScanWrite(PendingScanWrite.IMPORT,id,latest.revision,task.parsed,task.hash,task.fileModified,task.fileSize,null));
                counts.merge(ScanImport.IMPORTED,1,Integer::sum);
            }
            if(writes.isEmpty())return;

            boolean hasImports=false;
            for(PendingScanWrite w:writes){if(w.kind==PendingScanWrite.IMPORT){hasImports=true;break;}}
            SQLiteDatabase sql=db.getWritableDatabase();
            boolean[] tagCatalogMutated={false};
            boolean anyTagsChanged=false;
            sql.beginTransaction();
            try{
                if(hasImports){
                    if(tagIdCache!=null&&tagIdCache.isEmpty()){
                        try(Cursor tc=sql.rawQuery("SELECT id,name FROM tags",null)){
                            while(tc.moveToNext())tagIdCache.put(tc.getString(1),tc.getLong(0));
                        }
                    }
                    sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
                }
                try(SQLiteStatement insertMediaTag=sql.compileStatement("INSERT OR IGNORE INTO media_tags(media_id,tag_id,source,confidence,confirmed) VALUES(?,?,'IMPORT',1,1)");
                    SQLiteStatement ensureJob=sql.compileStatement("INSERT OR IGNORE INTO sidecar_jobs(media_id) VALUES(?)");
                    SQLiteStatement saveJob=sql.compileStatement("UPDATE sidecar_jobs SET status=CASE WHEN revision=? THEN 'SAVED' ELSE 'PENDING' END,baseline_hash=?,error=NULL,saved_at=MAX(saved_at+1,?),file_modified=?,file_size=? WHERE media_id=?");
                    SQLiteStatement metaOnlyJob=sql.compileStatement("UPDATE sidecar_jobs SET file_modified=?,file_size=? WHERE media_id=?");
                    SQLiteStatement stateJob=sql.compileStatement("UPDATE sidecar_jobs SET status=?,error=? WHERE media_id=?");
                    SQLiteStatement deleteReceipt=sql.compileStatement("DELETE FROM sidecar_receipts WHERE media_id=?")){
                    long now=System.currentTimeMillis();
                    for(PendingScanWrite w:writes){
                        if(w.kind==PendingScanWrite.IMPORT){
                            String[] idArg={Long.toString(w.mediaId)};
                            if(w.data.updatesTags()){
                                sql.delete("media_tags","media_id=?",idArg);
                                anyTagsChanged=true;
                            }
                            for(String tag:w.data.tags){
                                long tagId=db.createMetadataTagInTransaction(sql,tag,tagIdCache,tagCatalogMutated);
                                if(tagId>0){
                                    insertMediaTag.clearBindings();
                                    insertMediaTag.bindLong(1,w.mediaId);
                                    insertMediaTag.bindLong(2,tagId);
                                    insertMediaTag.executeInsert();
                                }
                            }
                            if(w.data.rating!=null)db.setRating(w.mediaId,w.data.rating);
                            if(w.data.favorite!=null)db.setFavorite(w.mediaId,w.data.favorite);
                            ensureJob.clearBindings();ensureJob.bindLong(1,w.mediaId);ensureJob.executeInsert();
                            saveJob.clearBindings();
                            saveJob.bindLong(1,w.revision);
                            if(w.hash==null)saveJob.bindNull(2);else saveJob.bindString(2,w.hash);
                            saveJob.bindLong(3,now);
                            saveJob.bindLong(4,w.fileModified);
                            saveJob.bindLong(5,w.fileSize);
                            saveJob.bindLong(6,w.mediaId);
                            saveJob.executeUpdateDelete();
                            deleteReceipt.clearBindings();deleteReceipt.bindLong(1,w.mediaId);deleteReceipt.executeUpdateDelete();
                        }else if(w.kind==PendingScanWrite.META_ONLY){
                            metaOnlyJob.clearBindings();
                            metaOnlyJob.bindLong(1,w.fileModified);
                            metaOnlyJob.bindLong(2,w.fileSize);
                            metaOnlyJob.bindLong(3,w.mediaId);
                            metaOnlyJob.executeUpdateDelete();
                        }else{
                            ensureJob.clearBindings();ensureJob.bindLong(1,w.mediaId);ensureJob.executeInsert();
                            stateJob.clearBindings();
                            stateJob.bindString(1,w.kind==PendingScanWrite.CONFLICT?"CONFLICT":"FAILED");
                            if(w.error==null)stateJob.bindNull(2);else stateJob.bindString(2,w.error);
                            stateJob.bindLong(3,w.mediaId);
                            stateJob.executeUpdateDelete();
                        }
                    }
                }
                if(hasImports){
                    sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
                    if(anyTagsChanged)TagSearchIndex.bumpRevision(sql);
                    CatalogRevision.imported(sql);
                }
                sql.setTransactionSuccessful();
                sidecarJobWriteTransactions++;
            }finally{sql.endTransaction();}
            Map<Long,Set<String>> origins=new HashMap<>();
            for(PendingScanWrite w:writes)if(w.kind==PendingScanWrite.IMPORT&&!w.data.sourceHosts.isEmpty()){
                for(String host:w.data.sourceHosts){
                    String platform=OriginRules.hostPlatform(host);
                    if(platform!=null)origins.computeIfAbsent(w.mediaId,k->new java.util.LinkedHashSet<>()).add(platform);
                }
            }
            if(!origins.isEmpty())OriginStore.incremental(db,new ArrayList<>(origins.keySet()),origins);
            if(tagCatalogMutated[0]){
                TagSearchIndex.invalidate();
                TagCatalogCache.invalidate();
            }
        }
    }

    private void executeReadTask(ReadTask task){
        try{
            byte[] raw=access.read(task.ref,16*1024*1024);
            task.readPerformed=true;
            task.fileModified=task.ref.modified();
            task.fileSize=task.ref.size();
            task.hash=StorageAccess.hash(raw);
            if(!task.hash.equals(task.previous.baseline)&&"SAVED".equals(task.previous.status)){
                task.parsed=XmpCodec.read(raw);
            }
        }catch(Exception e){
            task.error=e;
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
                StorageAccess.Ref full=named(listing.get(dir.token()),legacyName(m));if(full==null||!full.token().equals(ref.token()))checkOwnership(m);
                Job j=job(m.id);
                long mod=ref.modified(),sz=ref.size();
                if(!verifyContents&&!force&&j.baseline!=null&&"SAVED".equals(j.status)&&mod>0&&mod==j.fileModified&&sz==j.fileSize)return true;
                sidecarReads++;byte[] raw=access.read(ref,16*1024*1024);String hash=StorageAccess.hash(raw);
                mod=ref.modified();sz=ref.size();
                if(hash.equals(j.baseline)&&!force){
                    if(mod!=j.fileModified||sz!=j.fileSize){
                        db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET file_modified=?,file_size=? WHERE media_id=?",new Object[]{mod,sz,m.id});
                        sidecarJobWriteTransactions++;
                    }
                    return true;
                }
                if(!force&&!"SAVED".equals(j.status)){state(m.id,"CONFLICT","外部 XMP 已改变，本地也有未保存修改");return false;}
                applyExternal(m.id,j,XmpCodec.readForSync(raw),hash,ref,force?ImportUse.RESTORE:ImportUse.SCAN);
                return true;
            }catch(Conflict | XmpCodec.IncompleteTags e){state(m.id,"CONFLICT",e.getMessage());}
            catch(Exception e){if(!"SAVED".equals(job(m.id).status))state(m.id,"FAILED",message(e));}
            return false;
        }
    }
    private enum ImportUse { SCAN, RESTORE, ADOPT, MERGED }
    private void applyExternal(long id,Job previous,XmpCodec.Data data,String hash,StorageAccess.Ref ref,ImportUse use)throws Conflict{
        applyExternal(id,previous,data,hash,ref,use,null);
    }
    private void applyExternal(long id,Job previous,XmpCodec.Data data,String hash,StorageAccess.Ref ref,
                               ImportUse use,java.util.function.Consumer<SQLiteDatabase> acknowledge)throws Conflict{
        SQLiteDatabase sql=db.getWritableDatabase();
        long modified=ref==null?0:ref.modified(),size=ref==null?0:ref.size();
        boolean[] tagCatalogMutated={false};
        sql.beginTransaction();
        try{
            Job latest=job(id);
            if(latest.revision!=previous.revision||(use==ImportUse.SCAN&&!"SAVED".equals(latest.status))
                    ||(acknowledge!=null&&!"CONFLICT".equals(latest.status)))
                throw new Conflict("读取期间发生本地修改，已保留两边数据");
            // A revision covers the whole image. For a partial adoption we cannot tell
            // which omitted fields were edited, including deliberate local clears.
            boolean keepPending=use==ImportUse.ADOPT && !"SAVED".equals(latest.status)
                    && (!data.updatesTags() || data.rating==null || data.favorite==null);
            sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            applyImportedRow(sql,id,previous.revision,data,hash,modified,size,null,tagCatalogMutated,keepPending);
            endImport(sql,data.updatesTags());
            // A partial adoption leaves the image PENDING. The run must remember
            // that this particular adoption succeeded in the very same commit.
            if(acknowledge!=null)acknowledge.accept(sql);
            sql.setTransactionSuccessful();
            sidecarJobWriteTransactions++;
        }finally{sql.endTransaction();}
        if(tagCatalogMutated[0])invalidateImportedTags();
    }

    // Only database work is allowed here. The caller owns the transaction and validates
    // the media identity, revision and disk state before applying this exact packet.
    void applyImportedRow(SQLiteDatabase sql,long id,int revision,XmpCodec.Data data,String hash,
                          long modified,long size,Map<String,Long> tagIds,boolean[] tagCatalogMutated)throws Conflict{
        applyImportedRow(sql,id,revision,data,hash,modified,size,tagIds,tagCatalogMutated,false);
    }

    private void applyImportedRow(SQLiteDatabase sql,long id,int revision,XmpCodec.Data data,String hash,
                          long modified,long size,Map<String,Long> tagIds,boolean[] tagCatalogMutated,boolean keepPending)throws Conflict{
        if(data.hasUnreadableTags())throw new Conflict(XmpCodec.IncompleteTags.MESSAGE);
        String[] args={Long.toString(id)};
        // Missing fields are partial updates. An empty collection or our clear marker is explicit.
        if(data.updatesTags())sql.delete("media_tags","media_id=?",args);
        for(String tag:data.tags){
            long tagId=db.createMetadataTagInTransaction(sql,tag,tagIds,tagCatalogMutated);
            if(tagId>0)db.addTagToMedia(id,tagId,"IMPORT",1);
        }
        if(data.rating!=null&&data.favorite!=null){
            sql.execSQL("UPDATE media SET rating=?,favorite=? WHERE id=? AND deleted IN(0,1)",
                    new Object[]{Math.max(0,Math.min(5,data.rating)),data.favorite?1:0,id});
        }else if(data.rating!=null)db.setRating(id,data.rating);
        else if(data.favorite!=null)db.setFavorite(id,data.favorite);
        sql.execSQL("INSERT OR IGNORE INTO sidecar_jobs(media_id) VALUES(?)",new Object[]{id});
        // Accept this exact external digest as the new comparison baseline. Only a
        // complete save or adoption may advance the save receipt for a dirty job.
        if(keepPending)sql.execSQL("UPDATE sidecar_jobs SET status='PENDING',baseline_hash=?,error=NULL,"
                        +"file_modified=?,file_size=? WHERE media_id=?",
                new Object[]{hash,modified,size,id});
        else sql.execSQL("UPDATE sidecar_jobs SET status=CASE WHEN revision=? THEN 'SAVED' ELSE 'PENDING' END,"
                        +"baseline_hash=?,error=NULL,saved_at=MAX(saved_at+1,?),file_modified=?,file_size=? WHERE media_id=?",
                new Object[]{revision,hash,System.currentTimeMillis(),modified,size,id});
        sql.delete("sidecar_receipts","media_id=?",args);
    }

    static void endImport(SQLiteDatabase sql,boolean tagsChanged){
        sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
        if(tagsChanged)TagSearchIndex.bumpRevision(sql);
        CatalogRevision.imported(sql);
    }

    static void invalidateImportedTags(){
        TagSearchIndex.invalidate();
        TagCatalogCache.invalidate();
    }

    /** Prefetched data for a single item in a bulk MetadataWriteBatch page. */
    static final class BulkPrepared {
        final long mediaId;
        final Models.MediaItem media;
        final boolean deleted;
        final Job job;
        final long savedAt;
        final long savedBefore;
        final boolean fileTaskPending;
        final boolean hasReceipt;
        final boolean hasSharedSiblings;
        final List<String> tagNames;
        BulkPrepared(long mediaId,Models.MediaItem media,boolean deleted,Job job,long savedAt,long savedBefore,
                     boolean fileTaskPending,boolean hasReceipt,boolean hasSharedSiblings,List<String> tagNames){
            this.mediaId=mediaId;this.media=media;this.deleted=deleted;this.job=job;
            this.savedAt=savedAt;this.savedBefore=savedBefore;this.fileTaskPending=fileTaskPending;
            this.hasReceipt=hasReceipt;this.hasSharedSiblings=hasSharedSiblings;this.tagNames=tagNames;
        }
    }

    /** Outcome produced by bulk file write, committed in chunked transactions by MetadataWriteBatch. */
    static final class BulkOutcome {
        final long mediaId;
        final boolean success;
        final boolean alreadyCommitted;
        final int revision;
        final String hash;
        final long fileModified,fileSize;
        final String failStatus; // null, "CONFLICT", "FAILED", "WAITING_FILE"
        final String error;
        final boolean hadReceipt;
        final boolean hasSharedSiblings;
        final Models.MediaItem media;
        final List<String> tagNames;
        BulkOutcome(long mediaId,boolean success,boolean alreadyCommitted,int revision,String hash,
                    long fileModified,long fileSize,String failStatus,String error,boolean hadReceipt,
                    boolean hasSharedSiblings,Models.MediaItem media,List<String> tagNames){
            this.mediaId=mediaId;this.success=success;this.alreadyCommitted=alreadyCommitted;
            this.revision=revision;this.hash=hash;this.fileModified=fileModified;this.fileSize=fileSize;
            this.failStatus=failStatus;this.error=error;this.hadReceipt=hadReceipt;
            this.hasSharedSiblings=hasSharedSiblings;this.media=media;this.tagNames=tagNames;
        }
    }

    /** Staged disk write ready for optional batched receipt insert + file write. */
    static final class StagedWrite {
        final BulkPrepared item;
        final StorageAccess.Ref dir;
        final StorageAccess.Ref existingRef;
        final String writeName;
        final byte[] original;
        final byte[] data;
        final String hash;
        final String receiptTarget;
        final boolean needsReceipt;
        final BulkOutcome immediateOutcome; // non-null if skipped/failed/recovered before writing
        StagedWrite(BulkPrepared item,StorageAccess.Ref dir,StorageAccess.Ref existingRef,String writeName,
                    byte[] original,byte[] data,String hash,String receiptTarget,
                    boolean needsReceipt,BulkOutcome immediateOutcome){
            this.item=item;this.dir=dir;this.existingRef=existingRef;this.writeName=writeName;
            this.original=original;
            this.data=data;this.hash=hash;this.receiptTarget=receiptTarget;
            this.needsReceipt=needsReceipt;this.immediateOutcome=immediateOutcome;
        }
    }

    /**
     * Phase 1 of bulk export: validates, parses original at most once, and serializes new XMP bytes.
     * Caller MUST hold SidecarManager.LOCK.
     */
    StagedWrite stageBulkExport(BulkPrepared item,boolean force){
        refreshLocations();
        long id=item.mediaId;
        if(item.media==null||item.deleted){
            return new StagedWrite(item,null,null,null,null,null,null,null,false,
                    new BulkOutcome(id,false,false,item.job.revision,null,0,0,null,"图片已变化或已移入回收站",false,false,null,null));
        }
        if(item.fileTaskPending){
            return new StagedWrite(item,null,null,null,null,null,null,null,false,
                    new BulkOutcome(id,false,false,item.job.revision,null,0,0,"WAITING_FILE","文件任务尚未完成，处理后会继续保存标注",false,false,item.media,item.tagNames));
        }
        if(item.media.offline){
            return new StagedWrite(item,null,null,null,null,null,null,null,false,
                    new BulkOutcome(id,false,false,item.job.revision,null,0,0,"FAILED","文件暂不可访问，请授权并扫描后保存",false,false,item.media,item.tagNames));
        }
        try{
            Models.MediaItem m=item.media;
            Job j=item.job;
            checkOwnership(m);
            StorageAccess.Ref dir=directory(m);
            if(access.recoverFor(dir,canonicalName(m))+access.recoverFor(dir,legacyName(m))>0)
                throw new java.io.IOException("上次 XMP 保存尚未恢复。"+access.recoveryError);
            StorageAccess.Ref ref=existing(dir,m);
            StorageAccess.Ref fullRef=named(listing.get(dir.token()),legacyName(m));
            String writeName=ref!=null&&fullRef!=null&&ref.token().equals(fullRef.token())?legacyName(m):canonicalName(m);
            byte[] original=ref==null?null:access.read(ref,16*1024*1024);
            XmpCodec.Data external=original==null?null:XmpCodec.readForSync(original);
            if(item.hasReceipt){
                boolean recovered=reconcileReceipt(id,ref,original);
                j=job(id);
                if(recovered&&"SAVED".equals(j.status)){
                    return new StagedWrite(item,dir,ref,writeName,original,null,j.baseline,null,false,
                            new BulkOutcome(id,true,true,j.revision,j.baseline,j.fileModified,j.fileSize,null,null,false,item.hasSharedSiblings,m,item.tagNames));
                }
            }
            if(original!=null){
                String origHash=StorageAccess.hash(original);
                if(!force&&j.baseline==null){
                    Set<String> local=new LinkedHashSet<>(item.tagNames);
                    if(local.equals(external.tags)&&(external.rating==null||external.rating==m.rating)&&(external.favorite==null||external.favorite==m.favorite))
                        j.baseline=origHash;
                }
                if(!force&&(j.baseline==null||!j.baseline.equals(origHash)))
                    throw new Conflict("外部数据与本地版本不同，请先比较后选择");
            }else if(j.baseline!=null&&!force){
                throw new Conflict("原有 XMP 已从外部删除，请确认是否重新创建");
            }
            byte[] data=XmpCodec.write(original,external,item.tagNames,m.rating,m.favorite);
            String hash=StorageAccess.hash(data);
            String target=ref==null?dir.token()+"/"+canonicalName(m):ref.token();
            boolean fastNewLocal=ref==null&&dir.file!=null&&access.atomicMover!=null&&access.atomicMover.available();
            boolean needsReceipt=!fastNewLocal;
            return new StagedWrite(item,dir,ref,writeName,original,data,hash,target,needsReceipt,null);
        }catch(Conflict | XmpCodec.ExtensionConflict | XmpCodec.IncompleteTags e){
            return new StagedWrite(item,null,null,null,null,null,null,null,false,
                    new BulkOutcome(id,false,false,item.job.revision,null,0,0,"CONFLICT",e.getMessage(),false,false,item.media,item.tagNames));
        }catch(Exception e){
            return new StagedWrite(item,null,null,null,null,null,null,null,false,
                    new BulkOutcome(id,false,false,item.job.revision,null,0,0,"FAILED",message(e),false,false,item.media,item.tagNames));
        }
    }

    /**
     * Phase 2 of bulk export: writes the staged XMP bytes to disk and updates directory cache.
     * Caller MUST hold SidecarManager.LOCK.
     */
    BulkOutcome writeStagedBulk(StagedWrite staged){
        if(staged.immediateOutcome!=null)return staged.immediateOutcome;
        long id=staged.item.mediaId;
        try{
            Models.MediaItem current=db.getMedia(id);
            if(current==null||db.mediaState(id)!=0||fileTaskPending(id)||!Objects.equals(current.uri,staged.item.media.uri))
                throw new java.io.IOException("图片位置已变化，请重新保存");
            checkSharedTarget(current,staged.writeName);
            StorageAccess.Ref written=access.saveChecked(staged.dir,staged.writeName,staged.existingRef,
                    staged.data,staged.original);
            Map<String,StorageAccess.Ref> cached=listing.get(staged.dir.token());
            if(cached!=null)cached.put(staged.writeName,written);
            afterWrite.run();
            long mod=written.file==null?0:written.modified();
            return new BulkOutcome(id,true,false,staged.item.job.revision,staged.hash,mod,staged.data.length,
                    null,null,staged.needsReceipt,staged.item.hasSharedSiblings,staged.item.media,staged.item.tagNames);
        }catch(OutsideSelection skipped){
            return new BulkOutcome(id,false,false,staged.item.job.revision,null,0,0,null,skipped.getMessage(),
                    staged.needsReceipt,false,staged.item.media,staged.item.tagNames);
        }catch(Conflict e){
            return new BulkOutcome(id,false,false,staged.item.job.revision,null,0,0,"CONFLICT",e.getMessage(),
                    staged.needsReceipt,false,staged.item.media,staged.item.tagNames);
        }catch(Exception e){
            return new BulkOutcome(id,false,false,staged.item.job.revision,null,0,0,"FAILED",message(e),
                    staged.needsReceipt,false,staged.item.media,staged.item.tagNames);
        }
    }

    void refreshSharedSiblings(Models.MediaItem m,List<String> names){
        if(m.hidden||conflictBatch)return;
        List<Models.MediaItem> peers=db.rawMedia("SELECT * FROM media WHERE sidecar_key=? AND id<>? AND hidden=0 AND offline=0 AND deleted=0",
                new String[]{LibrarySchema.key(m.volume,m.relativePath,m.name),Long.toString(m.id)});
        if(peers.isEmpty())return;
        Set<String> writtenTags=new LinkedHashSet<>(names);
        for(Models.MediaItem peer:peers){
            Set<String> local=new LinkedHashSet<>();
            for(Models.Tag t:db.getTagsForMedia(peer.id))local.add(t.name);
            if("SAVED".equals(job(peer.id).status))readSidecar(peer,false,true);
            else if(local.equals(writtenTags)&&peer.rating==m.rating&&peer.favorite==m.favorite)readSidecar(peer,true,true);
            else state(peer.id,"CONFLICT","同名图片共享的 XMP 已保存；本地改动保留，请核对");
        }
    }

    /**
     * Process only a freshly compared, single local target. The ordinary export and conflict
     * pipelines may recover other writes, remove duplicate files or refresh siblings. None
     * of those actions belongs to the user's decision for this one picture.
     */
    boolean resolveIntegrity(Integrity.Decision expected,String mode) throws Exception {
        return resolveIntegrity(expected,mode,commitControl());
    }

    static Integrity.Control commitControl() {
        return new Integrity.Control() {
            final android.os.CancellationSignal signal=new android.os.CancellationSignal();
            public android.os.CancellationSignal signal(){return signal;}
            public void check() {}
        };
    }

    boolean resolveIntegrity(Integrity.Decision expected,String mode,Integrity.Control control) throws Exception {
        boolean library="library".equals(mode), merge="merge".equals(mode);
        if ((!library && !merge && !"external".equals(mode)) || expected==null || expected.row()==null
                || expected.missing() && !library || "external".equals(mode) && !expected.externalAvailable()) return false;
        synchronized (LOCK) {
            var row=expected.row();
            long id=row.id();
            long[] ids={id};
            control.check();
            Context context=access.context;
            var check=new IntegrityLibrary(context,control);
            if (check.epoch()!=expected.epoch() || !row.equals(check.rows(ids).get(id))
                    || fileTaskPending(id) || com.animeshelf.app.security.AppLockManager.needsUnlock(context)) return false;
            Set<String> tags=check.tags(ids).get(id);
            if (tags==null || !tags.equals(expected.tags())) return false;
            XmpCodec.Data parsed;
            try (var disk=new IntegrityDisk(context,control,selected->selected==id)) {
                disk.mode(true,true);
                var result=disk.inspect(row,()->tags);
                if (!disk.exclusive() || !expected.equals(IntegrityComparison.build(row,tags,disk,result,check.epoch(),true).decision()))
                    return false;
                parsed=expected.missing()?null:disk.documents().get(0).data();
            }

            var dir=IntegrityDirectory.resolve(context,row);
            if (dir.file==null) return false;
            String name=baseName(row.name())+".xmp";
            var source=new java.io.File(dir.file,row.name());
            var file=new java.io.File(dir.file,name);
            var legacy=new java.io.File(dir.file,row.name()+".xmp");
            StorageAccess.Ref ref=expected.missing()?null:new StorageAccess.Ref(null,file);
            if (ref!=null && java.nio.file.Files.isSameFile(source.toPath(),file.toPath())) return false;
            var directoryBefore=RestoreSidecars.stamp(dir.file,true);
            byte[] prior=ref==null?null:readIntegrity(file);
            if (prior!=null && !expected.hash().equals(StorageAccess.hash(prior))) return false;
            Job previous=job(id);
            byte[] output=prior;
            XmpCodec.ExtensionConflict blocked=null;
            try {
                if (library) output=XmpCodec.write(prior,parsed,tags,row.rating(),row.favorite());
                if (merge) {
                    var merged=XmpMerger.merge(XmpMerger.fromLibrary(tags,row.rating(),row.favorite()),null,parsed,prior);
                    output=merged.toBytes();
                    parsed=XmpMerger.fromLibrary(merged.tags,merged.rating,merged.favorite);
                }
            } catch (XmpCodec.ExtensionConflict unsafe) {
                // Even reporting a conflict must refer to the same confirmation and revision.
                blocked=unsafe;
            }
            if (output.length>16*1024*1024) return false;
            String hash=StorageAccess.hash(output);
            if (!row.equals(check.rows(ids).get(id)) || previous.revision!=row.revision()
                    || check.epoch()!=expected.epoch() || !integrityIdentity(source,expected.originalToken())
                    || !integrityIdentity(file,expected.token()) || !integrityIdentity(legacy,null)
                    || !directoryBefore.equals(RestoreSidecars.stamp(dir.file,true))
                    || com.animeshelf.app.security.AppLockManager.needsUnlock(context)) return false;
            SQLiteDatabase sql=db.getWritableDatabase();
            if (blocked!=null) {
                control.check();
                sql.beginTransaction();
                try {
                    if (check.epoch()!=expected.epoch() || !row.equals(check.rows(ids).get(id))) return false;
                    state(id,"CONFLICT",blocked.getMessage());
                    sql.setTransactionSuccessful();
                } finally { sql.endTransaction(); }
                throw blocked;
            }
            boolean write=!Arrays.equals(prior,output);
            RestoreSidecars.Stamp written=null;
            if (write) {
                // Once the operation crosses the file boundary, finish the matching commit
                // even if the screen has gone away. A failed write retains its receipt.
                control.check();
                check=new IntegrityLibrary(context,commitControl());
                // As in mergeConflict, a merge must import the combined tags before it can
                // be considered saved. A library-only write uses the normal durable receipt.
                if (library) sql.execSQL("INSERT INTO sidecar_receipts(media_id,revision,expected_hash,target) VALUES(?,?,?,?)",
                        new Object[]{id,previous.revision,hash,ref==null?dir.token()+"/"+name:ref.token()});
                ref=access.saveChecked(dir,name,ref,output,prior);
                written=RestoreSidecars.stamp(file,false);
                afterWrite.run();
            }
            if (check.epoch()!=expected.epoch() || !integrityIdentity(source,expected.originalToken())
                    || !integrityIdentity(legacy,null) || !write && !integrityIdentity(file,expected.token())
                    || !hash.equals(StorageAccess.hash(readIntegrity(file)))
                    || write && !written.equals(RestoreSidecars.stamp(file,false))) return false;
            if (!library) {
                if (!row.equals(check.rows(ids).get(id))
                        || !write && com.animeshelf.app.security.AppLockManager.needsUnlock(context)) return false;
                if (!write) control.check();
                applyExternal(id,previous,parsed,hash,ref,merge?ImportUse.MERGED:ImportUse.ADOPT);
                return true;
            }
            long modified=ref.modified();
            if (!write) control.check();
            sql.beginTransaction();
            try {
                if (write && sql.delete("sidecar_receipts","media_id=? AND revision=? AND expected_hash=?",
                        new String[]{Long.toString(id),Integer.toString(previous.revision),hash})!=1) return false;
                if (!row.equals(check.rows(ids).get(id))) return false;
                saved(id,previous.revision,hash);
                sql.execSQL("UPDATE sidecar_jobs SET file_modified=?,file_size=? WHERE media_id=?",
                        new Object[]{modified,output.length,id});
                sql.setTransactionSuccessful();
                sidecarJobWriteTransactions++;
            } finally { sql.endTransaction(); }
            return true;
        }
    }

    private static byte[] readIntegrity(java.io.File file) throws java.io.IOException {
        long size=RestoreSidecars.stamp(file,false).size();
        if (size<0 || size>16*1024*1024) throw new java.io.IOException("XMP 超出读取上限");
        byte[] bytes=new byte[(int)size];
        try (var in=new java.io.DataInputStream(java.nio.file.Files.newInputStream(file.toPath(),
                java.nio.file.LinkOption.NOFOLLOW_LINKS))) {
            in.readFully(bytes);
            if (in.read()!=-1) throw new java.io.IOException("XMP 在读取期间发生变化");
        }
        return bytes;
    }

    private static boolean integrityIdentity(java.io.File file,String token) throws java.io.IOException {
        if (token==null) return java.nio.file.Files.notExists(file.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS);
        var stamp=RestoreSidecars.stamp(file,false);
        return token.equals(IntegrityDirectory.digest(file.getPath()+"\0"+stamp.key()+"\0"+stamp.size()+"\0"+stamp.modified()));
    }

    public boolean export(Models.MediaItem m){return m!=null&&exportById(m.id);}
    public boolean exportById(long id){return exportById(id,false);}
    public boolean exportById(long id,boolean force){
        return exportById(id,force,null);
    }
    private record ExpectedFiles(String primary, String secondary) {}
    boolean exportCompared(long id,String primary,String secondary){
        return exportById(id,true,new ExpectedFiles(primary,secondary));
    }
    private boolean exportById(long id,boolean force,ExpectedFiles expected){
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
                String canonicalName=canonicalName(m);
                String fullName=legacyName(m);
                if(access.recoverFor(dir,canonicalName)+access.recoverFor(dir,fullName)>0)throw new java.io.IOException("上次 XMP 保存尚未恢复。"+access.recoveryError);
                StorageAccess.Ref ref;
                StorageAccess.Ref redundantLegacy=null;
                String redundantHash=null;
                byte[] legacyPacket=null;
                String writeName;
                if(force){
                    String token=dir.token();
                    listing.remove(token);
                    Map<String,StorageAccess.Ref> files=new IndexedSidecars(access.list(dir));
                    directoryListings++;listing.put(token,files);listedAt.put(token,System.currentTimeMillis());
                    StorageAccess.Ref canonical=named(files,canonicalName);
                    StorageAccess.Ref fullRef=named(files,fullName);
                    if (fullRef != null && (expected != null || canonical != null))
                        redundantHash=StorageAccess.hash(legacyPacket=access.read(fullRef,16*1024*1024));
                    if (expected != null && (!Objects.equals(expected.primary(),
                            canonical==null?null:StorageAccess.hash(access.read(canonical,16*1024*1024)))
                            || !Objects.equals(expected.secondary(),redundantHash)))
                        throw new Conflict("外部 XMP 在比较后发生变化，请重新比较");
                    if(canonical!=null&&fullRef!=null){
                        ref=canonical;
                        writeName=canonicalName;
                        redundantLegacy=fullRef;
                    }else if(canonical!=null){
                        ref=canonical;
                        writeName=canonicalName;
                    }else if(fullRef!=null){
                        ref=fullRef;
                        writeName=fullName;
                    }else{
                        ref=null;
                        writeName=canonicalName;
                    }
                }else{
                    ref=existing(dir,m);
                    StorageAccess.Ref fullRef=named(listing.get(dir.token()),fullName);
                    writeName=ref!=null&&fullRef!=null&&ref.token().equals(fullRef.token())?fullName:canonicalName;
                }

                checkSharedTarget(m,writeName);
                byte[] original=ref==null?null:access.read(ref,16*1024*1024);
                if(expected!=null&&!Objects.equals(expected.primary()!=null?expected.primary():expected.secondary(),
                        original==null?null:StorageAccess.hash(original)))
                    throw new Conflict("外部 XMP 在比较后发生变化，请重新比较");
                XmpCodec.Data external=original==null?null:XmpCodec.readForSync(original);
                if(redundantLegacy!=null){
                    XmpMerger.requirePreserved(XmpCodec.readForSync(legacyPacket),legacyPacket,original);
                }
                // The file can be verified just before process death, before the
                // database commits SAVED. Recognize only our exact durable receipt.
                boolean recovered=reconcileReceipt(id,ref,original);j=job(id);if(recovered&&"SAVED".equals(j.status)){
                    if(redundantLegacy!=null){
                        deleteRedundant(ref,j.baseline,redundantLegacy,redundantHash);
                        Map<String,StorageAccess.Ref> cached=listing.get(dir.token());
                        if(cached!=null)cached.remove(fullName);
                    }
                    return true;
                }
                List<String> names=new ArrayList<>();
                for(Models.Tag t:db.getTagsForMedia(id))names.add(t.name);
                if(original!=null){
                    String hash=StorageAccess.hash(original);
                    if(!force&&j.baseline==null){
                        Set<String> local=new LinkedHashSet<>(names);
                        if(local.equals(external.tags)&&(external.rating==null||external.rating==m.rating)&&(external.favorite==null||external.favorite==m.favorite))j.baseline=hash;
                    }
                    if(!force&&(j.baseline==null||!j.baseline.equals(hash)))throw new Conflict("外部数据与本地版本不同，请先比较后选择");
                }else if(j.baseline!=null&&!force)throw new Conflict("原有 XMP 已从外部删除，请确认是否重新创建");
                byte[] data=XmpCodec.write(original,external,names,m.rating,m.favorite);
                String hash=StorageAccess.hash(data),target=ref==null?dir.token()+"/"+canonicalName:ref.token();
                db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO sidecar_receipts(media_id,revision,expected_hash,target) VALUES(?,?,?,?)",new Object[]{id,j.revision,hash,target});
                StorageAccess.Ref written=access.saveChecked(dir,writeName,ref,data,original);
                Map<String,StorageAccess.Ref> cached=listing.get(dir.token());if(cached!=null)cached.put(writeName,written);
                if(redundantLegacy!=null){
                    deleteRedundant(written,hash,redundantLegacy,redundantHash);
                    if(cached!=null)cached.remove(fullName);
                }
                afterWrite.run();
                SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();try{
                    saved(id,j.revision,hash);
                    sql.execSQL("UPDATE sidecar_jobs SET file_modified=?,file_size=? WHERE media_id=?",new Object[]{written.file==null?0:written.modified(),data.length,id});
                    sql.delete("sidecar_receipts","media_id=?",new String[]{""+id});sql.setTransactionSuccessful();
                    sidecarJobWriteTransactions++;
                }finally{sql.endTransaction();}
                // Refresh saved siblings; preserve unsaved sibling edits as explicit conflicts.
                if(requiredSelection==0||canonicalName.equalsIgnoreCase(writeName))
                    refreshSharedSiblings(m,names);
                return "SAVED".equals(job(id).status);
            }catch(OutsideSelection skipped){throw skipped;}
            catch(Conflict | XmpCodec.ExtensionConflict | XmpCodec.IncompleteTags e){state(id,"CONFLICT",e.getMessage());}
            catch(Exception e){state(id,"FAILED",message(e));}return false;
        }
    }
    private boolean reconcileReceipt(long id,StorageAccess.Ref ref,byte[] raw)throws Exception{
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT revision,expected_hash,target FROM sidecar_receipts WHERE media_id=?",new String[]{""+id})){
            if(!c.moveToFirst())return false;
            String target=c.getString(2);boolean same=ref!=null&&target.equals(ref.token());
            // New-document SAF URIs are not known until allocation. The stable
            // parent/name key is checked against the current media directory too.
            if(ref!=null&&!same){Models.MediaItem m=db.getMedia(id);same=target.equals(directory(m).token()+"/"+canonicalName(m));}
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
            StorageAccess.Ref old=named(files,legacyName(m));
            if(old==null)throw new Exception("没有旧命名 XMP");
            if(named(files,canonicalName(m))!=null)throw new Conflict("同名 XMP 已存在，不能覆盖");
            byte[] data=access.read(old,16*1024*1024);XmpCodec.readForSync(data);
            StorageAccess.Ref saved=access.save(dir,canonicalName(m),null,data);
            String digest=StorageAccess.hash(data);
            deleteRedundant(saved,digest,old,digest);
            listing.remove(dir.token());importSidecar(m,false);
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
