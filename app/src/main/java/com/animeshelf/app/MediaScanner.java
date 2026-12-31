package com.animeshelf.app;
import android.Manifest;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.exifinterface.media.ExifInterface;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

public final class MediaScanner {
    public interface Callback{void onProgress(int done,int total);void onDone(int found);void onError(String message);}
    final Context context;final AppDatabase db;
    final TransferVisibility transfers;
    StackRepository.ScanNames pairing;
    final Map<String,File> storageRoots=new HashMap<>();
    private FolderRules.Matcher cachedFolderRules;
    File storageRoot(String volume){
        return storageRoots.computeIfAbsent(volume,key->{
            if(Build.VERSION.SDK_INT>=30&&!"primary".equalsIgnoreCase(key)){
                android.os.storage.StorageManager manager=context.getSystemService(android.os.storage.StorageManager.class);
                if(manager!=null)for(android.os.storage.StorageVolume storage:manager.getStorageVolumes()){
                    if(key.equalsIgnoreCase(storage.getUuid())&&storage.getDirectory()!=null)return storage.getDirectory();
                }
            }
            return StoragePaths.root(key);
        });
    }
    FolderRules.Matcher folderRules(){
        if(cachedFolderRules==null)cachedFolderRules=FolderRules.Matcher.load(context,db.getReadableDatabase());
        return cachedFolderRules;
    }
    String mediaPath(String volume,String relative,String name){return new File(new File(storageRoot(volume),relative==null?"":relative),name).getAbsolutePath();}
    public volatile boolean cancelled;
    private final Set<String> deferredVolumes=new HashSet<>();
    private int deferredChecks;

    // Per scan, shortlist names only (never file contents or verification decisions).
    // A missing/stale hint cannot grant a restore: prepare() rechecks every owner in the transaction.
    private Set<String> offlineNames;
    private boolean manyOffline;

    private Map<Models.MediaItem,OfflineIdentity.Proof> preflight(List<Models.MediaItem> rows)throws Exception{
        SQLiteDatabase sql=db.getReadableDatabase();
        if(offlineNames==null){
            offlineNames=new HashSet<>();
            try(Cursor c=sql.rawQuery("SELECT name,hash FROM media INDEXED BY idx_media_offline_id"
                    +" WHERE offline=1 AND id>0 ORDER BY id LIMIT 1025",null)){
                manyOffline=c.getCount()>1024;
                if(!manyOffline)while(c.moveToNext()){
                    if(!c.isNull(1)&&!c.getString(1).isEmpty())offlineNames.add(c.getString(0));
                }
            }
        }
        if(!manyOffline&&offlineNames.isEmpty())return Collections.emptyMap();
        // When many files are offline, let the batched URI lookup exclude ordinary online rows.
        Map<String,ExistingRow> existing=manyOffline?existingRows(rows):Collections.emptyMap();
        Map<Models.MediaItem,OfflineIdentity.Proof> proofs=new IdentityHashMap<>();
        for(var m:rows){
            check();
            if(!manyOffline&&!offlineNames.contains(m.name))continue;
            var row=existing.get(m.uri);
            if(row!=null&&(row.offline==0||transfers.protects(row.id)))continue;
            if(m.path.contains("/.AnimeShelfHidden/")||transfers.hides(m.path))continue;
            var proof=OfflineIdentity.preflight(context,sql,m,()->cancelled);
            if(proof!=null)proofs.put(m,proof);
        }
        return proofs;
    }

    boolean writeScanned(SQLiteDatabase sql,Models.MediaItem item,int excluded,OfflineIdentity.Proof proof)throws Exception{
        check();
        try{
            item.id=db.writeMedia(sql,item,excluded,proof);
            return true;
        }catch(OfflineIdentity.Retry unavailable){
            deferredChecks++;
            offlineNames=null;
            deferredVolumes.add(item.volume);
            return false;
        }
    }
    boolean verifyAllMetadata;
    long metadataDirectoryListings,metadataSidecarReads,metadataWriteTransactions;
    long fastReconcileSkips,fullReconcileRuns;
    long directoryWriteTransactions,directoryAncestorChecks;
    long exifWriteTransactions;
    final AtomicLong mediaOpenCount=new AtomicLong();
    public volatile String phase="扫描媒体";
    final EnumMap<SidecarManager.ScanImport,Integer> metadata=new EnumMap<>(SidecarManager.ScanImport.class);
    String metadataSummary(){return "XMP 更新 "+metadata.getOrDefault(SidecarManager.ScanImport.IMPORTED,0)+" · 无变化 "+metadata.getOrDefault(SidecarManager.ScanImport.UNCHANGED,0)+" · 未找到 "+metadata.getOrDefault(SidecarManager.ScanImport.NO_FILE,0)+" · 冲突 "+metadata.getOrDefault(SidecarManager.ScanImport.CONFLICT,0)+" · 失败 "+metadata.getOrDefault(SidecarManager.ScanImport.FAILED,0)
            +(deferredChecks==0?"":"\n离线核验暂缓 "+deferredChecks+" 次，请恢复访问后重新检查");}

    String metadataIssues(){
        int conflicts=metadata.getOrDefault(SidecarManager.ScanImport.CONFLICT,0);
        int failed=metadata.getOrDefault(SidecarManager.ScanImport.FAILED,0);
        StringJoiner issues=new StringJoiner(" · ");
        if(conflicts>0)issues.add("XMP 冲突 "+conflicts+" 项");
        if(failed>0)issues.add("XMP 失败 "+failed+" 项");
        if(deferredChecks>0)issues.add("离线核验暂缓 "+deferredChecks+" 次");
        return issues.toString();
    }

    public MediaScanner(Context c,AppDatabase d){context=c.getApplicationContext();db=d;transfers=new TransferVisibility(d);}
    void check()throws InterruptedIOException{if(cancelled||Thread.currentThread().isInterrupted())throw new InterruptedIOException("扫描已暂停，已有进度已保存");}
    static boolean canRead(Context c,boolean video){
        if(StorageAccess.allFilesAccess())return true;
        if(Build.VERSION.SDK_INT<33)return c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED;
        return c.checkSelfPermission(video?Manifest.permission.READ_MEDIA_VIDEO:Manifest.permission.READ_MEDIA_IMAGES)==PackageManager.PERMISSION_GRANTED
                ||(Build.VERSION.SDK_INT>=34&&c.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)==PackageManager.PERMISSION_GRANTED);
    }
    static final class VolumeState {
        final String version;
        final long generation;
        final boolean limited;
        VolumeState(String version,long generation,boolean limited){
            this.version=version;this.generation=generation;this.limited=limited;
        }
    }
    /** A system picker change can replace IDs without changing the version or generation. */
    private static final class Access {
        final boolean all;
        final int images,videos,selected;
        Access(Context context){
            all=StorageAccess.allFilesAccess();
            images=context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES);
            videos=context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO);
            selected=Build.VERSION.SDK_INT>=34?context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED):0;
        }
        boolean limited(int access){
            return Build.VERSION.SDK_INT>=34&&!all&&selected==PackageManager.PERMISSION_GRANTED
                    &&access!=PackageManager.PERMISSION_GRANTED;
        }
        boolean limited(){return limited(images)||limited(videos);}
    }
    static boolean limitedSelection(Context context){
        return Build.VERSION.SDK_INT>=34&&new Access(context).limited();
    }

    private String selectionFingerprint(Uri collection)throws IOException{
        check();
        java.security.MessageDigest digest;
        try{digest=java.security.MessageDigest.getInstance("SHA-256");}
        catch(java.security.NoSuchAlgorithmException e){throw new AssertionError(e);}
        // Stable ID order, constant memory. Never persist the selected ID list.
        java.nio.ByteBuffer ids=java.nio.ByteBuffer.allocate(4096);
        try(Cursor c=context.getContentResolver().query(collection,new String[]{"_id"},null,null,"_id ASC")){
            if(c==null)throw new IOException("无法核对系统授权的媒体范围");
            while(c.moveToNext()){
                check();
                ids.putLong(c.getLong(0));
                if(!ids.hasRemaining()){
                    digest.update(ids.array());
                    ids.clear();
                }
            }
        }
        digest.update(ids.array(),0,ids.position());
        return StorageAccess.hex(digest.digest());
    }
    VolumeState volumeState(String volume)throws IOException{
        String version=Build.VERSION.SDK_INT>=30?MediaStore.getVersion(context,volume):MediaStore.getVersion(context);
        String internal=MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(volume)?"primary":volume;
        // Include permission changes and the active Android user's storage root.
        Access access=new Access(context);
        version=String.valueOf(version)+"|storage-root-v2:"+storageRoot(internal).getAbsolutePath()+"|access:"+access.all
                +":"+context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                +":"+access.images+":"+access.videos+":"+access.selected;
        long generation=Build.VERSION.SDK_INT>=30?MediaStore.getGeneration(context,volume):legacyFingerprint(volume);
        if(access.limited(access.images))
            version+="|images:"+selectionFingerprint(MediaStore.Images.Media.getContentUri(volume));
        if(access.limited(access.videos))
            version+="|videos:"+selectionFingerprint(MediaStore.Video.Media.getContentUri(volume));
        return new VolumeState(version,generation,access.limited());
    }
    private long legacyFingerprint(String volume){
        long result=0;
        for(boolean video:new boolean[]{false,true}){
            if(!canRead(context,video))continue;
            Uri uri=video?MediaStore.Video.Media.getContentUri(volume):MediaStore.Images.Media.getContentUri(volume);
            try(Cursor c=context.getContentResolver().query(uri,new String[]{"_id","date_modified"},null,null,"date_modified DESC, _id DESC")){
                if(c!=null&&c.moveToFirst())result=Objects.hash(result,c.getCount(),c.getLong(0),c.getLong(1));
            }
        }
        return result;
    }
    boolean needsScan(boolean notified)throws IOException{
        Set<String> volumes=MediaStore.getExternalVolumeNames(context);
        for(String volume:volumes){
            VolumeState state=volumeState(volume);
            try(Cursor q=db.getReadableDatabase().rawQuery("SELECT version,generation FROM scan_state WHERE volume=?",new String[]{volume})){
                if(!q.moveToFirst()||!state.version.equals(q.getString(0))||state.generation!=q.getLong(1))return true;
            }
        }
        return (!volumes.isEmpty()&&Build.VERSION.SDK_INT<30&&notified)
                ||VideoDimensions.pending(db.getReadableDatabase());
    }
    public void scan(Callback cb){
        scan(true,Collections.emptySet(),cb);
    }
    void scan(boolean full,Set<String> requestedFolders,Callback cb){
        try{
            deferredVolumes.clear();deferredChecks=0;offlineNames=null;
            verifyAllMetadata=full;
            if(!full&&autoPairEnabled())pairing=new StackRepository.ScanNames(transfers,
                    ()->cancelled||Thread.currentThread().isInterrupted());
            cachedFolderRules=FolderRules.Matcher.load(context,db.getReadableDatabase());
            Set<ScanFolder> affected=new LinkedHashSet<>();
            Set<ScanFolder> current=new LinkedHashSet<>();
            for(String key:requestedFolders)current.addAll(ScanFolder.fromGallery(key));
            int found=0;long token=System.currentTimeMillis();
            Set<String> volumes=MediaStore.getExternalVolumeNames(context);
            Map<String,VolumeState> checkpoints=new LinkedHashMap<>();
            boolean images=canRead(context,false),videos=canRead(context,true);
            for(String volume:volumes){
                check();
                if(!images&&!videos)break;
                String internal=MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(volume)?"primary":volume;
                VolumeState state=volumeState(volume);
                long last=0;boolean same=false,discardCheckpoint=false;
                try(Cursor q=db.getReadableDatabase().rawQuery("SELECT version,generation FROM scan_state WHERE volume=?",new String[]{volume})){
                    if(q.moveToFirst()){
                        boolean compatible=state.version.equals(q.getString(0));
                        if(compatible&&q.getLong(1)<=state.generation){
                            last=q.getLong(1);
                            same=last==state.generation;
                        }
                        discardCheckpoint=state.limited||!compatible;
                    }
                }
                if(!full&&same&&Build.VERSION.SDK_INT>=30)continue;
                // A stopped A -> B scan may already have changed visibility. A later switch
                // back to A must not reuse the checkpoint from before that partial write.
                if(discardCheckpoint)db.getWritableDatabase().delete("scan_state","volume=?",new String[]{volume});
                if(images)found+=scanCollection(MediaStore.Images.Media.getContentUri(volume),false,internal,full?0:last,token,cb,full?null:affected);
                if(videos)found+=scanCollection(MediaStore.Video.Media.getContentUri(volume),true,internal,full?0:last,token,cb,full?null:affected);
                if(!images||!videos)db.getWritableDatabase().execSQL(
                        "UPDATE media SET offline=1 WHERE volume=? AND is_video=? AND hidden=0 AND offline=0 AND id NOT IN(SELECT media_id FROM hidden_records WHERE state<>1) AND uri LIKE 'content://media/%'"+OfflineIdentity.UNPROTECTED,
                        new Object[]{internal,images?1:0});
                checkpoints.put(volume,state);
            }
            ScanDirectories directories=new ScanDirectories(this);
            phase="核对媒体目录";
            if(full){
                found+=directories.full(volumes,cb);
                scanMetadata(cb);
            }else{
                affected.addAll(current);
                found+=directories.quick(affected,cb);
                scanScopedMetadata(affected,current,cb);
                repairVideoDimensions(cb);
            }
            check();
            phase="核对还原的模型推荐标签";
            ModelRecommendationArchive.reconnect(context,db,()->cancelled||Thread.currentThread().isInterrupted());
            check();
            for(Map.Entry<String,VolumeState> entry:checkpoints.entrySet()){
                String volume=entry.getKey();
                if(deferredVolumes.contains(MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(volume)?"primary":volume))continue;
                VolumeState state=entry.getValue();
                if(state.limited&&!state.version.equals(volumeState(entry.getKey()).version))
                    throw new IOException("系统授权的媒体范围已变化，请重新刷新图库");
                check();
                db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO scan_state VALUES(?,?,?)",
                        new Object[]{entry.getKey(),state.version,state.generation});
            }
            StackRepository stacks=new StackRepository(db);
            stacks.reconcile();
            if(!cancelled&&autoPairEnabled()){
                if(full)stacks.groupCandidates(stacks.sameNameCandidates(),null);
                else if(pairing!=null)stacks.groupChangedNames(pairing);
            }
            if(found>500)db.optimizePlanner();
            MetadataQueue.changed(context);cb.onDone(found);
        }catch(Exception e){cb.onError(SidecarManager.message(e));}
        finally{pairing=null;offlineNames=null;}
    }
    private boolean autoPairEnabled(){
        return context.getSharedPreferences("display",0).getBoolean("autoStackSameName",false);
    }
    // Revisit every indexed available record, including unchanged images and
    // later pages. Sidecar changes need not alter the image modification time.
    void scanMetadata(Callback cb)throws Exception{
        phase="读取 XMP 元数据";metadata.clear();boolean readGps=GpsPresence.allowed(context);int total=new LibraryQuery().count(db);
        SidecarManager sidecar=new SidecarManager(context,db,true);
        Map<String,Long> tagIdCache=new HashMap<>();
        long after=0;String lastVolume="",lastFolder="";int processed=0;
        while(true){
            check();
            List<Models.MediaItem> rows=db.rawMedia("SELECT * FROM media WHERE deleted=0 AND excluded=0 AND hidden=0 AND id NOT IN(SELECT media_id FROM hidden_records WHERE state<>1) AND offline=0 AND volume=? AND folder_key=? AND id>? UNION ALL SELECT * FROM media WHERE deleted=0 AND excluded=0 AND hidden=0 AND id NOT IN(SELECT media_id FROM hidden_records WHERE state<>1) AND offline=0 AND volume=? AND folder_key>? UNION ALL SELECT * FROM media WHERE deleted=0 AND excluded=0 AND hidden=0 AND id NOT IN(SELECT media_id FROM hidden_records WHERE state<>1) AND offline=0 AND volume>? ORDER BY volume,folder_key,id LIMIT 128",new String[]{lastVolume,lastFolder,""+after,lastVolume,lastFolder,lastVolume},false);
            if(rows.isEmpty())break;
            sidecar.importScanBatch(rows,verifyAllMetadata,PREFLIGHT_POOL,()->cancelled||Thread.currentThread().isInterrupted(),tagIdCache,metadata);
            processMetadataBatch(rows,readGps);
            Models.MediaItem tail=rows.get(rows.size()-1);
            after=tail.id;lastVolume=tail.volume;lastFolder=FolderUtils.normalize(tail.relativePath);
            processed+=rows.size();
            cb.onProgress(processed,Math.max(processed,total));
        }
        metadataDirectoryListings=sidecar.directoryListings;
        metadataSidecarReads=sidecar.sidecarReads;
        metadataWriteTransactions=sidecar.sidecarJobWriteTransactions;
    }
    void scanScopedMetadata(Set<ScanFolder> affected,Set<ScanFolder> verify,Callback cb)throws Exception{
        phase="读取 XMP 元数据";
        metadata.clear();
        SidecarManager sidecar=new SidecarManager(context,db,true);
        Map<String,Long> tagIdCache=new HashMap<>();
        boolean gps=GpsPresence.allowed(context);
        int processed=0;
        for(ScanFolder folder:affected){
            boolean verifyFolder=verify.contains(folder);
            long after=0;
            while(true){
                check();
                List<Models.MediaItem> rows=db.rawMedia("SELECT * FROM media WHERE deleted=0 AND excluded=0 AND hidden=0 AND id NOT IN(SELECT media_id FROM hidden_records WHERE state<>1) AND offline=0 AND "
                        +folder.where()+" AND id>? ORDER BY id LIMIT 128",folder.args(after),false);
                if(rows.isEmpty())break;
                sidecar.importScanBatch(rows,verifyFolder,PREFLIGHT_POOL,()->cancelled||Thread.currentThread().isInterrupted(),tagIdCache,metadata);
                processMetadataBatch(rows,gps);
                after=rows.get(rows.size()-1).id;
                processed+=rows.size();
                cb.onProgress(processed,processed);
            }
        }
        metadataDirectoryListings=sidecar.directoryListings;
        metadataSidecarReads=sidecar.sidecarReads;
        metadataWriteTransactions=sidecar.sidecarJobWriteTransactions;
    }
    /** Only reads presence flags; never imports sidecars or edits media annotations. */
    // Quick scans normally visit only changed folders. Upgrade old, visible videos even if
    // the provider generation has not advanced. No XMP, thumbnail or model work here.
    void repairVideoDimensions(Callback cb)throws Exception{
        long after=0;
        int processed=0;
        boolean gps=GpsPresence.allowed(context);
        while(true){
            check();
            List<Models.MediaItem> rows=db.rawMedia("SELECT *"+VideoDimensions.LEGACY_ROWS
                    +" AND id>? ORDER BY id LIMIT 64",new String[]{""+after},false);
            if(rows.isEmpty())return;
            phase="校正视频显示尺寸";
            processMetadataBatch(rows,gps);
            after=rows.get(rows.size()-1).id;
            processed+=rows.size();
            cb.onProgress(processed,processed);
        }
    }
    public void scanGps(Callback cb){
        try{
            if(!GpsPresence.allowed(context))throw new IOException("尚未允许读取原始位置元数据；GPS 状态保持未知");
            int total;try(Cursor c=db.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM media WHERE gps_present IS NULL AND deleted=0 AND excluded=0 AND hidden=0 AND id NOT IN(SELECT media_id FROM hidden_records WHERE state<>1) AND offline=0",null)){c.moveToFirst();total=c.getInt(0);}
            long after=0;int processed=0,resolved=0;
            while(true){
                check();
                List<Models.MediaItem> rows=db.rawMedia("SELECT * FROM media WHERE id>? AND gps_present IS NULL AND deleted=0 AND excluded=0 AND hidden=0 AND id NOT IN(SELECT media_id FROM hidden_records WHERE state<>1) AND offline=0 ORDER BY id LIMIT 128",new String[]{""+after},false);
                if(rows.isEmpty())break;
                Boolean[] values=readGpsBatch(rows);
                check();
                SQLiteDatabase sql=db.getWritableDatabase();
                boolean hasAny=false;
                for(Boolean v:values)if(v!=null){hasAny=true;break;}
                if(hasAny){
                    sql.beginTransaction();
                    try{
                        ContentValues update=new ContentValues(1);
                        for(int i=0;i<rows.size();i++){
                            Boolean value=values[i];
                            if(value==null)continue;
                            Models.MediaItem m=rows.get(i);
                            update.put("gps_present",value?1:0);
                            if(sql.update("media",update,"id=? AND uri=? AND date_modified=? AND size=? AND deleted=0 AND gps_present IS NULL",
                                    new String[]{""+m.id,m.uri,""+m.dateModified,""+m.size})>0){
                                m.gpsPresent=value?1:0;
                                resolved++;
                            }
                        }
                        sql.setTransactionSuccessful();
                    }finally{sql.endTransaction();}
                }
                after=rows.get(rows.size()-1).id;
                processed+=rows.size();
                cb.onProgress(processed,total);
            }
            cb.onDone(resolved);
        }catch(Exception e){cb.onError(SidecarManager.message(e));}
    }
    private Boolean[] readGpsBatch(List<Models.MediaItem> rows)throws Exception{
        Boolean[] out=new Boolean[rows.size()];
        if(rows.size()<4){
            for(int i=0;i<rows.size();i++){
                check();
                try{out[i]=GpsPresence.read(context,rows.get(i));}catch(Exception ignored){}
            }
            return out;
        }
        List<Future<?>> futures=new ArrayList<>(3);
        int chunks=PerformanceBudget.scanWorkers(context,Math.min(3,rows.size()));
        int slice=(rows.size()+chunks-1)/chunks;
        for(int start=0;start<rows.size();start+=slice){
            final int from=start,to=Math.min(rows.size(),start+slice);
            futures.add(PREFLIGHT_POOL.submit(()->{
                for(int i=from;i<to;i++){
                    if(cancelled||Thread.currentThread().isInterrupted())return;
                    try{out[i]=GpsPresence.read(context,rows.get(i));}catch(Exception ignored){}
                }
            }));
        }
        awaitFutures(futures);
        return out;
    }
    int scanCollection(Uri collection,boolean video,String volume,long generation,long token,Callback cb)throws Exception{
        return scanCollection(collection,video,volume,generation,token,cb,null);
    }
    int scanCollection(Uri collection,boolean video,String volume,long generation,long token,Callback cb,Set<ScanFolder> affected)throws Exception{
        List<String> columns=new ArrayList<>(Arrays.asList("_id","_display_name","mime_type","_size","date_added","date_modified","width","height","relative_path","datetaken"));
        if(video)columns.add("duration");
        String where=Build.VERSION.SDK_INT>=30&&generation>0?"generation_modified>?":null;
        String[] args=where==null?null:new String[]{""+generation};
        boolean incremental=where!=null;
        String prefix=collection+"/";
        int[] skippedInIncremental={0};
        Set<Long> unreadable=new HashSet<>();
        int found=0;SQLiteDatabase sql=db.getWritableDatabase();
        try(Cursor c=context.getContentResolver().query(collection,columns.toArray(new String[0]),where,args,"_id")){
            if(c==null)throw new IOException("无法读取系统媒体索引");int total=c.getCount();
            List<Models.MediaItem> batch=new ArrayList<>(128);
            while(c.moveToNext()){
                check();Models.MediaItem m=new Models.MediaItem();
                m.uri=ContentUris.withAppendedId(collection,c.getLong(0)).toString();m.name=c.getString(1);m.mime=c.getString(2);
                m.size=c.getLong(3);m.dateAdded=c.getLong(4)*1000L;
                long modifiedSeconds=c.getLong(5);
                m.dateModified=modifiedSeconds>0&&modifiedSeconds<=LibrarySchema.MAX_MEDIA_TIME/1000L?modifiedSeconds*1000L:0;
                m.width=c.getInt(6);m.height=c.getInt(7);m.relativePath=c.getString(8);m.dateTaken=c.getLong(9);
                m.video=video;m.duration=video?c.getLong(10):0;m.volume=volume;
                if(m.relativePath==null)m.relativePath="";
                m.path=mediaPath(volume,m.relativePath,m.name);
                if(TrashPurger.trashPath(m.relativePath)){
                    if(incremental)skippedInIncremental[0]++;
                    continue;
                }
                batch.add(m);
                if(batch.size()==128){found+=indexBatch(batch,token,affected,incremental,prefix,incremental?skippedInIncremental:null,unreadable);batch.clear();cb.onProgress(found,total);}
            }
            found+=indexBatch(batch,token,affected,incremental,prefix,incremental?skippedInIncremental:null,unreadable);
        }
        // Reconcile access: reuse a single _id cursor so the count fast path incurs zero extra Binder queries.
        long[] accessibleIds;
        int accessibleCount=0;
        try(Cursor c=context.getContentResolver().query(collection,new String[]{"_id"},null,null,null)){
            if(c==null)throw new IOException("无法核对系统媒体索引");
            int mediaStoreTotal=c.getCount();
            if(incremental&&skippedInIncremental[0]==0&&canSkipReconcile(collection,volume,video,prefix,mediaStoreTotal)){
                fastReconcileSkips++;
                return affected==null?mediaStoreTotal:found;
            }
            fullReconcileRuns++;
            accessibleIds=new long[Math.max(16,mediaStoreTotal)];
            while(c.moveToNext()){
                check();
                long mediaStoreId=c.getLong(0);
                // The provider can still enumerate a stale row after opening its bytes failed.
                if(!unreadable.isEmpty()&&unreadable.contains(mediaStoreId))continue;
                if(accessibleCount==accessibleIds.length)accessibleIds=Arrays.copyOf(accessibleIds,accessibleIds.length*2);
                accessibleIds[accessibleCount++]=mediaStoreId;
            }
        }
        Arrays.sort(accessibleIds,0,accessibleCount);
        int prefixLen=prefix.length();
        List<OfflineMedia.Version> toOffline=new ArrayList<>();
        // Only a successful metadata/readability check in indexBatch may bring an offline row
        // back online. An incremental ID-only query cannot establish file identity or access.
        try(Cursor previous=db.getReadableDatabase().rawQuery("SELECT id,uri,relative_path,path,size,date_modified FROM media WHERE volume=? AND is_video=? "
                +"AND deleted=0 AND hidden=0 AND offline=0 AND uri LIKE ?",new String[]{volume,video?"1":"0",prefix+"%"})){
            while(previous.moveToNext()){
                check();
                long id=previous.getLong(0);
                if(transfers.protects(id))continue;
                long mediaStoreId=parseTrailingLong(previous.getString(1),prefixLen);
                boolean present=mediaStoreId>=0&&Arrays.binarySearch(accessibleIds,0,accessibleCount,mediaStoreId)>=0;
                if(present)continue;
                if(affected!=null)affected.add(new ScanFolder(volume,previous.getString(2)));
                toOffline.add(new OfflineMedia.Version(id,previous.getString(1),previous.getString(3),
                        previous.getLong(4),previous.getLong(5)));
            }
        }
        if(!toOffline.isEmpty()){
            synchronized(SidecarManager.LOCK){
                sql.beginTransactionNonExclusive();
                try{
                    batchUpdateOffline(sql,toOffline);
                    sql.setTransactionSuccessful();
                }finally{sql.endTransaction();}
            }
        }
        return affected==null?accessibleCount:found;
    }
    /**
     * Mathematical sufficiency check for skipping full _id offline reconciliation:
     * Given incremental == true and skippedInIncremental == 0, every current MediaStore row is in S_local
     * when localOffline == 0 and localDeleted == 0 (S_ms subseteq S_local).
     * Under that condition, |S_local| == |S_ms| holds if and only if S_local == S_ms (zero external deletions).
     */
    private boolean canSkipReconcile(Uri collection,String volume,boolean video,String prefix,int mediaStoreTotal){
        if(mediaStoreTotal<0)return false;
        // '/' is ASCII 47, '0' is ASCII 48, so [prefix, collection+"0") is an exact B-tree range for startsWith(prefix).
        String prefixUpper=collection+"0";
        long localOnline=0,localOffline=0,localDeleted=0;
        try(Cursor q=db.getReadableDatabase().rawQuery(
                "SELECT "
                +"COALESCE(SUM(CASE WHEN deleted=0 AND offline=0 THEN 1 ELSE 0 END),0),"
                +"COALESCE(SUM(CASE WHEN deleted=0 AND offline=1 THEN 1 ELSE 0 END),0),"
                +"COALESCE(SUM(CASE WHEN deleted=1 THEN 1 ELSE 0 END),0) "
                +"FROM media WHERE uri>=? AND uri<? AND volume=? AND is_video=?",
                new String[]{prefix,prefixUpper,volume,video?"1":"0"})){
            if(q.moveToFirst()){
                localOnline=q.getLong(0);
                localOffline=q.getLong(1);
                localDeleted=q.getLong(2);
            }
        }
        return localOffline==0&&localDeleted==0&&localOnline==mediaStoreTotal;
    }
    private static long parseTrailingLong(String uri,int prefixLen){
        if(uri==null||uri.length()<=prefixLen)return -1L;
        long value=0;
        for(int i=prefixLen,len=uri.length();i<len;i++){
            char ch=uri.charAt(i);
            if(ch<'0'||ch>'9')return -1L;
            long next=value*10L+(ch-'0');
            if(next<value)return -1L; // overflow
            value=next;
        }
        return value;
    }
    void batchUpdateOffline(SQLiteDatabase sql,List<OfflineMedia.Version> missing)throws Exception{
        for(int start=0;start<missing.size();start+=256){
            check();
            var rows=missing.subList(start,Math.min(missing.size(),start+256));
            var current=OfflineMedia.unchanged(sql,rows,transfers);
            if(current.isEmpty())continue;
            if(pairing!=null)pairing.beforeOffline(sql,current);
            OfflineMedia.markMissing(sql,current);
        }
    }
    boolean readableNow(Models.MediaItem m)throws Exception{
        File local=new File(m.path);
        if(local.isFile()){
            if(m.size<=0)m.size=local.length();
            long modified=local.lastModified();
            if(modified>0)m.dateModified=modified;
            return true;
        }
        try(android.os.ParcelFileDescriptor descriptor=context.getContentResolver().openFileDescriptor(Uri.parse(m.uri),"r")){return descriptor!=null;}
        catch(FileNotFoundException|SecurityException missing){return false;}
    }

    private List<Models.MediaItem> filterReadable(List<Models.MediaItem> batch,boolean allowParallel,
                                                  Set<Long> unreadable)throws Exception{
        int size=batch.size();
        if(!allowParallel||size<16){
            List<Models.MediaItem> readable=new ArrayList<>(size);
            for(Models.MediaItem m:batch){
                check();
                if(readableNow(m))readable.add(m);
                else if(unreadable!=null)unreadable.add(ContentUris.parseId(Uri.parse(m.uri)));
            }
            return readable;
        }
        boolean[] ok=new boolean[size];
        Exception[] failure={null};
        int chunks=PerformanceBudget.scanWorkers(context,3);
        int slice=(size+chunks-1)/chunks;
        List<Future<?>> futures=new ArrayList<>(chunks);
        for(int start=0;start<size;start+=slice){
            final int from=start,to=Math.min(size,start+slice);
            futures.add(PREFLIGHT_POOL.submit(()->{
                for(int i=from;i<to;i++){
                    if(cancelled||Thread.currentThread().isInterrupted()||failure[0]!=null)return;
                    try{
                        ok[i]=readableNow(batch.get(i));
                    }catch(Exception e){
                        failure[0]=e;
                        return;
                    }
                }
            }));
        }
        awaitFutures(futures);
        check();
        if(failure[0]!=null)throw failure[0];
        List<Models.MediaItem> readable=new ArrayList<>(size);
        for(int i=0;i<size;i++){
            Models.MediaItem item=batch.get(i);
            if(ok[i])readable.add(item);
            else if(unreadable!=null)unreadable.add(ContentUris.parseId(Uri.parse(item.uri)));
        }
        return readable;
    }

    private static final class ExistingRow {
        final long id,size,dateModified,scanToken;
        final String name,relativePath,path,documentParent,visibleVolume;
        final int offline;
        ExistingRow(long id,String name,long size,long dateModified,String relativePath,int offline,long scanToken,String path,String documentParent,String visibleVolume){
            this.id=id;this.name=name;this.size=size;this.dateModified=dateModified;
            this.relativePath=relativePath;this.offline=offline;this.scanToken=scanToken;
            this.path=path;this.documentParent=documentParent;this.visibleVolume=visibleVolume;
        }
    }

    private Map<String,ExistingRow> existingRows(List<Models.MediaItem> items){
        String[] uris=new String[items.size()];
        for(int i=0;i<items.size();i++)uris[i]=items.get(i).uri;
        Map<String,ExistingRow> existing=new HashMap<>(items.size()*2);
        // Retain the original volume only for visible image rows in an automatic quick scan.
        String previous=pairing==null?"":",CASE WHEN deleted=0 AND hidden=0 AND excluded=0 AND is_video=0 AND offline=0 THEN volume END";
        String select="SELECT id,uri,name,size,date_modified,relative_path,offline,scan_token,path,document_parent"
                +previous+" FROM media WHERE uri IN("+BulkMetadataEdit.marks(items.size())+")";
        try(Cursor c=db.getReadableDatabase().rawQuery(select,uris)){
            while(c.moveToNext())existing.put(c.getString(1),new ExistingRow(
                    c.getLong(0),c.getString(2),c.getLong(3),c.getLong(4),c.getString(5),c.getInt(6),
                    c.getLong(7),c.getString(8),c.getString(9),pairing==null?null:c.getString(10)));
        }
        return existing;
    }

    private void trackPairChange(ExistingRow before,Models.MediaItem item,int excluded){
        if(pairing==null||transfers.protects(item.id))return;
        if(before!=null&&before.offline==0){
            // Metadata-only edits, revised bytes and rescans must not undo a manual unstack.
            if(Objects.equals(before.name,item.name)&&Objects.equals(before.relativePath,item.relativePath)
                    &&Objects.equals(before.path,item.path))return;
            pairing.add(before.visibleVolume,before.relativePath,before.documentParent,before.path,before.name);
        }
        if(excluded==0)pairing.add(item);
    }

    int indexBatch(List<Models.MediaItem> batch,long token,Set<ScanFolder> affected,boolean incremental)throws Exception{
        return indexBatch(batch,token,affected,incremental,null,null,null);
    }

    private int indexBatch(List<Models.MediaItem> batch,long token,Set<ScanFolder> affected,boolean incremental,
                           String expectedPrefix,int[] skippedOut,Set<Long> unreadable)throws Exception{
        if(batch.isEmpty())return 0;
        List<Models.MediaItem> readable=filterReadable(batch,true,unreadable);
        if(skippedOut!=null)skippedOut[0]+=(batch.size()-readable.size());
        if(readable.isEmpty())return 0;
        FolderRules.Matcher rules=folderRules();
        var proofs=preflight(readable);
        synchronized(SidecarManager.LOCK){
            List<Models.MediaItem> candidates=new ArrayList<>(readable.size());
            for(Models.MediaItem m:readable){
                if(!m.path.contains("/.AnimeShelfHidden/")&&!transfers.hides(m.path))candidates.add(m);
                else if(skippedOut!=null)skippedOut[0]++;
            }
            if(candidates.isEmpty())return 0;

            // Batch-prefetch existing media rows in a single IN query to avoid 128 point lookups & updates.
            Map<String,ExistingRow> existingMap=existingRows(candidates);
            List<Models.MediaItem> toWrite=new ArrayList<>();
            List<Models.MediaItem> originChanges=new ArrayList<>();
            int found=0;
            for(Models.MediaItem m:candidates){
                ExistingRow row=existingMap.get(m.uri);
                if(row!=null&&transfers.protects(row.id))continue;
                boolean unchanged=row!=null&&row.offline==0&&row.scanToken!=0
                        &&Objects.equals(m.name,row.name)
                        &&m.size==row.size
                        &&m.dateModified==row.dateModified
                        &&Objects.equals(m.relativePath,row.relativePath)
                        &&Objects.equals(m.path,row.path);
                if(unchanged){
                    m.id=row.id;
                    if(affected!=null&&incremental){
                        ScanFolder folder=new ScanFolder(m.volume,m.relativePath);
                        affected.add(folder);
                    }
                    found++;
                }else{
                    toWrite.add(m);
                }
            }
            if(toWrite.isEmpty())return found;

            SQLiteDatabase sql=db.getWritableDatabase();
            sql.beginTransaction();
            try{
                for(Models.MediaItem m:toWrite){
                    check();
                    ExistingRow row=existingMap.get(m.uri);
                    if(affected!=null){
                        ScanFolder folder=new ScanFolder(m.volume,m.relativePath);
                        if(row!=null){
                            ScanFolder before=new ScanFolder(m.volume,row.relativePath);
                            if(incremental||!before.equals(folder)||!Objects.equals(m.name,row.name)
                                    ||m.size!=row.size||m.dateModified!=row.dateModified||row.offline!=0){
                                affected.add(before);
                                affected.add(folder);
                            }
                        }else{
                            affected.add(folder);
                        }
                    }
                    int excluded=rules.isExcluded(m.volume,m.relativePath,null,m.name)?1:0;
                    String incomingUri=m.uri;
                    if(!writeScanned(sql,m,excluded,proofs.get(m))){
                        if(skippedOut!=null)skippedOut[0]++;
                        continue;
                    }
                    // A MediaStore alias rebound to an existing local/SAF row is not a new file.
                    if(row!=null||Objects.equals(incomingUri,m.uri))trackPairChange(row,m,excluded);
                    if(excluded==0&&!m.video&&(row==null||!Objects.equals(m.name,row.name)
                            ||!Objects.equals(m.relativePath,row.relativePath)||m.size!=row.size
                            ||m.dateModified!=row.dateModified))originChanges.add(m);
                    if(skippedOut!=null&&expectedPrefix!=null&&(m.uri==null||!m.uri.startsWith(expectedPrefix))){
                        skippedOut[0]++;
                    }
                    sql.execSQL("UPDATE media SET scan_token=? WHERE id=?",new Object[]{token,m.id});
                    found++;
                }
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
            OriginStore.scanned(db,originChanges);
            return found;
        }
    }
    int indexBatch(List<Models.MediaItem> batch,long token)throws Exception{
        return indexBatch(batch,token,null,false,null,null,null);
    }
    int scanTree(Uri tree,String id,Callback cb,Set<String> visited,int depth)throws Exception{
        return scanTree(tree,id,cb,visited,depth,true);
    }
    int scanTree(Uri tree,String id,Callback cb,Set<String> visited,int depth,boolean recursive)throws Exception{
        check();if(depth>64||!visited.add(id))return 0;int found=0;
        ScanFolder folder=ScanFolder.fromDocument(id);
        if(folder==null||ScanDirectories.hidden(context,folder.path))return 0;
        String volume=folder.volume,rel=folder.path.isEmpty()?"":folder.path+"/";
        Uri parent=DocumentsContract.buildDocumentUriUsingTree(tree,id);
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id);
        List<Models.MediaItem> baseline=db.rawMedia("SELECT * FROM media WHERE document_parent=? AND deleted=0 AND hidden=0",new String[]{parent.toString()},false);
        Set<String> seen=new HashSet<>();
        List<Models.MediaItem> batch=new ArrayList<>(128);
        boolean excludeDotFiles=folderRules().excludeDotFiles;
        try(Cursor q=context.getContentResolver().query(children,new String[]{"document_id","_display_name","mime_type","_size","last_modified"},null,null,null)){
            if(q==null)return 0;
            while(q.moveToNext()){
                check();
                if(".nomedia".equalsIgnoreCase(q.getString(1))||VaultRepository.HEADER.equals(q.getString(1)))return 0;
            }
            q.moveToPosition(-1);
            while(q.moveToNext()){
                check();String child=q.getString(0),name=q.getString(1),mime=q.getString(2);
                if(name==null)continue;
                if(DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)){
                    if(!batch.isEmpty()){found+=indexSafBatch(parent.toString(),volume,rel,batch);batch.clear();}
                    if(recursive)found+=scanTree(tree,child,cb,visited,depth+1);continue;
                }
                if(mime==null||(!mime.startsWith("image/")&&!mime.startsWith("video/")))continue;
                String uri=DocumentsContract.buildDocumentUriUsingTree(tree,child).toString();
                seen.add(uri);
                if(name.startsWith(".")&&excludeDotFiles)continue;
                Models.MediaItem m=new Models.MediaItem();m.volume=volume;m.relativePath=rel;m.name=name;
                m.uri=uri;m.documentParent=parent.toString();
                m.mime=mime;m.size=q.getLong(3);m.dateModified=q.getLong(4);m.dateAdded=m.dateModified;m.video=mime.startsWith("video/");
                m.path=mediaPath(volume,rel,name);
                batch.add(m);
                if(batch.size()==128){found+=indexSafBatch(parent.toString(),volume,rel,batch);batch.clear();}
            }
            if(!batch.isEmpty()){found+=indexSafBatch(parent.toString(),volume,rel,batch);batch.clear();}
        }
        check();reconcileDirectory(parent.toString(),baseline,seen);return found;
    }

    /** Local and SAF image scans re-read EXIF for changed revisions. Their directory listings
     * have no capture timestamp, so do not seed a replacement file with its predecessor's EXIF. */
    static long priorCaptureForScan(Models.MediaItem previous,long modified,long bytes,boolean video,int excluded){
        if(!video&&excluded==0&&(previous.dateModified!=modified||previous.size!=bytes))return 0;
        return previous.dateTaken;
    }

    private int indexSafBatch(String parentUri,String volume,String rel,List<Models.MediaItem> batch)throws Exception{
        if(batch.isEmpty())return 0;
        List<Models.MediaItem> readable=filterReadable(batch,StorageAccess.allFilesAccess(),null);
        if(readable.isEmpty())return 0;
        String folderKey=FolderUtils.normalize(rel);
        FolderRules.Matcher rules=folderRules();
        var proofs=preflight(readable);
        synchronized(SidecarManager.LOCK){
            List<Models.MediaItem> candidates=new ArrayList<>(readable.size());
            for(Models.MediaItem m:readable){
                if(!m.path.contains("/.AnimeShelfHidden/")&&!transfers.hides(m.path))candidates.add(m);
            }
            if(candidates.isEmpty())return 0;

            Map<String,ExistingRow> existingMap=existingRows(candidates);
            List<Models.MediaItem> toWrite=new ArrayList<>();
            List<Models.MediaItem> originChanges=new ArrayList<>();
            int found=0;
            for(Models.MediaItem m:candidates){
                ExistingRow row=existingMap.get(m.uri);
                if(row!=null&&transfers.protects(row.id))continue;
                boolean unchanged=row!=null&&row.offline==0
                        &&Objects.equals(m.name,row.name)
                        &&m.size==row.size
                        &&m.dateModified==row.dateModified
                        &&Objects.equals(m.relativePath,row.relativePath)
                        &&Objects.equals(parentUri,row.documentParent)
                        &&Objects.equals(m.path,row.path);
                if(unchanged){
                    m.id=row.id;
                    found++;
                }else{
                    toWrite.add(m);
                }
            }
            if(toWrite.isEmpty())return found;

            SQLiteDatabase sql=db.getWritableDatabase();
            sql.beginTransaction();
            try{
                for(Models.MediaItem m:toWrite){
                    check();
                    int excluded=rules.isExcluded(m.volume,rel,folderKey,m.name)?1:0;
                    boolean alias=false;
                    // Returning rows must use the same proof check as local and MediaStore scans.
                    try(Cursor existing=sql.rawQuery("SELECT id FROM media WHERE hidden=0 AND deleted=0 AND offline=0"
                            +" AND volume=? COLLATE NOCASE AND folder_key=? AND name=? AND size=?"
                            +" AND (uri=? OR NOT EXISTS(SELECT 1 FROM media WHERE uri=?)) LIMIT 2",
                            new String[]{volume,folderKey,m.name,""+m.size,m.uri,m.uri})){
                        if(existing.moveToFirst()&&existing.getCount()==1){
                            long media=existing.getLong(0);
                            if(transfers.protects(media))continue;
                            Models.MediaItem previous=db.getMedia(media);
                            if(previous!=null){
                                alias=!previous.offline;
                                m.width=previous.width;m.height=previous.height;m.duration=previous.duration;
                                m.dateTaken=priorCaptureForScan(previous,m.dateModified,m.size,m.video,excluded);
                            }
                            sql.execSQL("UPDATE media SET document_parent=?,uri=? WHERE id=? AND offline=0",new Object[]{parentUri,m.uri,media});
                        }
                    }
                    ExistingRow row=existingMap.get(m.uri);
                    if(!writeScanned(sql,m,excluded,alias?null:proofs.get(m)))continue;
                    if(row!=null||!alias)trackPairChange(row,m,excluded);
                    if(excluded==0&&!m.video&&(row==null||!Objects.equals(m.name,row.name)
                            ||!Objects.equals(m.relativePath,row.relativePath)||m.size!=row.size
                            ||m.dateModified!=row.dateModified))originChanges.add(m);
                    found++;
                }
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
            OriginStore.scanned(db,originChanges);
            return found;
        }
    }

    void reconcileDirectory(String parent,List<Models.MediaItem> previous,Set<String> seen)throws Exception{
        synchronized(SidecarManager.LOCK){
            SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
            try{
                List<OfflineMedia.Version> missing=new ArrayList<>();
                for(Models.MediaItem before:previous){
                    check();
                    if(seen.contains(before.uri)||transfers.protects(before.id))continue;
                    Models.MediaItem current=db.getMedia(before.id);
                    // Recheck the provider identity in the same write transaction as the offline batch.
                    if(current==null||current.offline||!Objects.equals(current.uri,before.uri)
                            ||!Objects.equals(current.documentParent,parent))continue;
                    if(current.path!=null&&new File(current.path).isFile())continue;
                    missing.add(OfflineMedia.Version.of(before));
                }
                batchUpdateOffline(sql,missing);
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
        }
    }
    void applyFolderRules(Models.MediaItem m){
        FolderRules.refresh(context,db.getWritableDatabase(),m.id);
    }
    InputStream openMedia(Models.MediaItem m)throws IOException{
        Uri uri=Uri.parse(m.uri);
        if("file".equals(uri.getScheme())&&m.path!=null&&!m.path.isEmpty())return new FileInputStream(m.path);
        return context.getContentResolver().openInputStream(uri);
    }
    private InputStream openUriStream(Uri uri,Models.MediaItem m)throws IOException{
        if("file".equals(uri.getScheme())){
            String path=m.path!=null&&!m.path.isEmpty()?m.path:uri.getPath();
            if(path==null)throw new FileNotFoundException("Missing file path");
            return new FileInputStream(path);
        }
        return context.getContentResolver().openInputStream(uri);
    }
    private static final ExecutorService PREFLIGHT_POOL=Executors.newFixedThreadPool(3,r->{
        Thread t=new Thread(r,"Scanner-Preflight");t.setDaemon(true);return t;
    });
    private static final ThreadLocal<SimpleDateFormat> EXIF_DATE_FORMAT=ThreadLocal.withInitial(()->{
        SimpleDateFormat format=new SimpleDateFormat("yyyy:MM:dd HH:mm:ss",Locale.ROOT);
        format.setLenient(false);
        return format;
    });
    private static final int STREAM_MARK_LIMIT=256*1024;

    private static final class ParsedMetadata {
        final Models.MediaItem item;
        long repairedSize;
        ContentValues exifValues;
        XmpCodec.Data embedded;
        Boolean gpsPresent;
        ParsedMetadata(Models.MediaItem item){this.item=item;}
        boolean hasDbWrite(){
            return repairedSize>0||exifValues!=null||gpsPresent!=null||(embedded!=null&&(embedded.tagsPresent||embedded.rating!=null||embedded.favorite!=null));
        }
    }

    private static void awaitFutures(List<Future<?>> futures)throws Exception{
        for(Future<?> f:futures){
            try{
                f.get();
            }catch(InterruptedException ie){
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("扫描已暂停，已有进度已保存");
            }catch(ExecutionException ee){
                Throwable cause=ee.getCause();
                if(cause instanceof Exception)throw (Exception)cause;
                if(cause instanceof Error)throw (Error)cause;
                throw new IOException(cause);
            }
        }
    }

    private void processMetadataBatch(List<Models.MediaItem> rows,boolean readGps)throws Exception{
        List<Models.MediaItem> pending=new ArrayList<>();
        for(Models.MediaItem m:rows){
            boolean needSize=m.size<=0;
            boolean needExif=!m.metadataRead;
            // Unknown GPS on an already indexed image is resolved only on explicit request.
            if(needSize||needExif)pending.add(m);
        }
        if(pending.isEmpty())return;

        ParsedMetadata[] parsed=new ParsedMetadata[pending.size()];
        if(pending.size()<4){
            for(int i=0;i<pending.size();i++){
                check();
                Models.MediaItem m=pending.get(i);
                parsed[i]=parseMediaMetadata(m,m.size<=0,!m.metadataRead,readGps&&m.gpsPresent==null);
            }
        }else{
            int chunks=PerformanceBudget.scanWorkers(context,Math.min(3,pending.size()));
            int slice=(pending.size()+chunks-1)/chunks;
            List<Future<?>> futures=new ArrayList<>(chunks);
            for(int start=0;start<pending.size();start+=slice){
                final int from=start,to=Math.min(pending.size(),start+slice);
                futures.add(PREFLIGHT_POOL.submit(()->{
                    for(int i=from;i<to;i++){
                        if(cancelled||Thread.currentThread().isInterrupted())return;
                        Models.MediaItem m=pending.get(i);
                        parsed[i]=parseMediaMetadata(m,m.size<=0,!m.metadataRead,readGps&&m.gpsPresent==null);
                    }
                }));
            }
            awaitFutures(futures);
            check();
        }

        boolean anyWrite=false;
        for(ParsedMetadata r:parsed){
            if(r!=null&&r.hasDbWrite()){anyWrite=true;break;}
        }
        if(!anyWrite)return;

        SQLiteDatabase sql=db.getWritableDatabase();
        sql.beginTransaction();
        exifWriteTransactions++;
        try{
            Map<Models.MediaItem,XmpCodec.Data> embeddedBatch=new LinkedHashMap<>();
            ContentValues sizeCv=new ContentValues(1);
            ContentValues gpsCv=new ContentValues(1);
            for(ParsedMetadata r:parsed){
                if(r==null||!r.hasDbWrite())continue;
                check();
                applyParsedInTransaction(sql,r,sizeCv,gpsCv,embeddedBatch);
            }
            if(!embeddedBatch.isEmpty()){
                EmbeddedMetadata.applyBatchInTransaction(context,db,sql,embeddedBatch);
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    private void applyParsedInTransaction(SQLiteDatabase sql,ParsedMetadata r,ContentValues sizeCv,ContentValues gpsCv,Map<Models.MediaItem,XmpCodec.Data> embeddedBatch){
        Models.MediaItem m=r.item;
        if(r.repairedSize>0){
            sizeCv.put("size",r.repairedSize);
            if(sql.update("media",sizeCv,"id=? AND uri=? AND size<=0 AND deleted=0",new String[]{""+m.id,m.uri})>0){
                m.size=r.repairedSize;
            }
        }
        if(m.video&&r.exifValues!=null){
            VideoDimensions.apply(sql,m,r.exifValues,r.gpsPresent);
            return;
        }
        boolean gpsApplied=false;
        if(r.exifValues!=null){
            boolean dimensions=!m.video
                    &&r.exifValues.containsKey("width")&&r.exifValues.containsKey("height");
            long imageRev=dimensions?ImageSearchIndex.revisionNumber(sql):-1L;
            boolean mergedGps=r.gpsPresent!=null;
            int updated;
            if(mergedGps){
                r.exifValues.put("gps_present",r.gpsPresent?1:0);
                updated=sql.update("media",r.exifValues,"id=? AND uri=? AND date_modified=? AND size=? AND metadata_done=0 AND deleted=0",
                        new String[]{""+m.id,m.uri,""+m.dateModified,""+m.size});
                if(updated>0){
                    gpsApplied=true;
                    m.gpsPresent=r.gpsPresent?1:0;
                }else{
                    r.exifValues.remove("gps_present");
                    updated=sql.update("media",r.exifValues,"id=? AND metadata_done=0 AND deleted=0",new String[]{""+m.id});
                }
            }else{
                updated=sql.update("media",r.exifValues,"id=? AND metadata_done=0 AND deleted=0",new String[]{""+m.id});
            }
            if(updated>0){
                Integer done=r.exifValues.getAsInteger("metadata_done");
                m.metadataRead=done!=null&&done==1;
                if(dimensions){
                    ImageSearchIndex.syncDimensions(sql,m,r.exifValues.getAsInteger("width"),r.exifValues.getAsInteger("height"),imageRev);
                }
                if(r.embedded!=null&&(r.embedded.tagsPresent||r.embedded.rating!=null||r.embedded.favorite!=null)){
                    embeddedBatch.put(m,r.embedded);
                }
            }
        }
        if(r.gpsPresent!=null&&!gpsApplied){
            gpsCv.put("gps_present",r.gpsPresent?1:0);
            if(sql.update("media",gpsCv,"id=? AND uri=? AND date_modified=? AND size=? AND deleted=0 AND gps_present IS NULL",
                    new String[]{""+m.id,m.uri,""+m.dateModified,""+m.size})>0){
                m.gpsPresent=r.gpsPresent?1:0;
            }
        }
    }

    private static final java.util.regex.Pattern JPEG_NAME =
            java.util.regex.Pattern.compile(".*\\.jpe?g$",java.util.regex.Pattern.CASE_INSENSITIVE);
    // Existing camera searches depend on these fields. Extract them from the already-open EXIF only.
    private static final String[][] PHOTO_FIELDS={{"iso",ExifInterface.TAG_ISO_SPEED_RATINGS},
            {"aperture",ExifInterface.TAG_F_NUMBER},{"exposure",ExifInterface.TAG_EXPOSURE_TIME},
            {"focal_length",ExifInterface.TAG_FOCAL_LENGTH}};

    private ParsedMetadata parseMediaMetadata(Models.MediaItem m,boolean needSize,boolean needExif,boolean needGps){
        ParsedMetadata out=new ParsedMetadata(m);
        if(needSize){
            long size=MediaDetails.fileSize(context,m);
            if(size>0)out.repairedSize=size;
        }
        if(!needExif)return out;

        if(m.video){
            // Even complete-looking system dimensions may be encoded, not displayed.
            // Failure keeps the prior size and permits a retry on the next scoped/full scan.
            ContentValues v=new ContentValues();
            v.put("metadata_done",0);
            Uri source=Uri.parse(m.uri);
            boolean gpsEligible=false;
            if(needGps){
                try{
                    source=GpsPresence.original(context,source);
                    gpsEligible=true;
                }catch(Exception ignored){}
            }
            try(android.media.MediaMetadataRetriever reader=new android.media.MediaMetadataRetriever()){
                mediaOpenCount.incrementAndGet();
                reader.setDataSource(context,source);
                VideoDimensions.read(reader,m,v);
                if(gpsEligible)
                    out.gpsPresent=GpsPresence.video(reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_LOCATION));
            }catch(Exception ignored){ /* Keep pending when the provider or track is unavailable. */ }
            out.exifValues=v;
            return out;
        }

        // Static image: single-pass open for dimensions + EXIF + GPS + legacy JPEG metadata.
        ContentValues v=new ContentValues();
        v.put("metadata_done",1);
        Uri sourceUri=Uri.parse(m.uri);
        boolean gpsEligible=false;
        if(needGps){
            try{
                sourceUri=GpsPresence.original(context,sourceUri);
                gpsEligible=true;
            }catch(Exception ignored){}
        }
        boolean needDims=m.width==0||m.height==0;
        boolean isJpeg="image/jpeg".equals(m.mime) || m.name!=null&&JPEG_NAME.matcher(m.name).matches();
        mediaOpenCount.incrementAndGet();
        InputStream extraStream=null;
        try(InputStream raw=openUriStream(sourceUri,m)){
            if(raw==null)throw new FileNotFoundException("无法打开媒体文件");
            boolean seekableFile=raw.getClass()==FileInputStream.class;
            InputStream stream=seekableFile?raw:new BufferedInputStream(raw,65536);

            if(needDims){
                if(!seekableFile)stream.mark(STREAM_MARK_LIMIT);
                try{
                    android.graphics.BitmapFactory.Options bounds=new android.graphics.BitmapFactory.Options();
                    bounds.inJustDecodeBounds=true;
                    android.graphics.BitmapFactory.decodeStream(stream,null,bounds);
                    if(bounds.outWidth>0){v.put("width",bounds.outWidth);v.put("height",bounds.outHeight);}
                }catch(Exception ignored){}
                InputStream next=rewindOrReopen(stream,seekableFile,sourceUri,m);
                if(next!=stream){
                    extraStream=next;
                    stream=next;
                    seekableFile=stream.getClass()==FileInputStream.class;
                }
            }

            if(isJpeg&&!seekableFile)stream.mark(STREAM_MARK_LIMIT);
            ExifInterface ex=new ExifInterface(stream);
            v.put("camera_make",ex.getAttribute(ExifInterface.TAG_MAKE));
            v.put("camera_model",ex.getAttribute(ExifInterface.TAG_MODEL));
            v.put("lens",ex.getAttribute(ExifInterface.TAG_LENS_MODEL));
            String originalDate=ex.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
            if(originalDate!=null){
                try{
                    SimpleDateFormat format=EXIF_DATE_FORMAT.get();
                    if(format!=null){
                        String offset=ex.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL);
                        if(offset!=null&&offset.matches("[+-]\\d{2}:\\d{2}"))format.setTimeZone(TimeZone.getTimeZone("GMT"+offset));
                        else format.setTimeZone(TimeZone.getDefault());
                        Date date=format.parse(originalDate);
                        if(date!=null)v.put("date_taken",LibrarySchema.validTime(date.getTime()));
                    }
                }catch(Exception ignored){}
            }
            if(needGps&&gpsEligible){
                out.gpsPresent=GpsPresence.photo(ex);
            }
            byte[] xmp=ex.getAttributeBytes(ExifInterface.TAG_XMP);
            XmpCodec.Data embedded=xmp==null?new XmpCodec.Data():XmpCodec.read(xmp);
            if(isJpeg&&!embedded.tagsPresent){
                try{
                    InputStream legacy=rewindOrReopen(stream,seekableFile,sourceUri,m);
                    try{
                        XmpCodec.Data extra=EmbeddedMetadata.readJpeg(legacy);
                        embedded.tags.addAll(extra.tags);
                        embedded.tagsPresent=extra.tagsPresent;
                        if(embedded.rating==null)embedded.rating=extra.rating;
                    }finally{
                        if(legacy!=stream)closeQuietly(legacy);
                    }
                }catch(Exception ignored){}
            }
            out.embedded=embedded;
            for(String[] p:PHOTO_FIELDS){
                if(!ex.hasAttribute(p[1]))continue;
                double value=ex.getAttributeDouble(p[1],Double.NaN);
                if(Double.isFinite(value))v.put(p[0],value);
            }
        }catch(Exception error){
            v.put("metadata_error",error.getClass().getSimpleName()+": "+SidecarManager.message(error));
            v.put("metadata_done",0);
        }finally{
            if(extraStream!=null)closeQuietly(extraStream);
        }
        out.exifValues=v;
        return out;
    }

    private static void closeQuietly(Closeable c){
        try{c.close();}catch(Exception ignored){}
    }

    private InputStream rewindOrReopen(InputStream stream,boolean seekableFile,Uri sourceUri,Models.MediaItem m)throws IOException{
        if(seekableFile){
            ((FileInputStream)stream).getChannel().position(0);
            return stream;
        }
        try{
            stream.reset();
            return stream;
        }catch(IOException exceededMark){
            mediaOpenCount.incrementAndGet();
            InputStream reopened=openUriStream(sourceUri,m);
            if(reopened==null)throw new FileNotFoundException("无法重新打开媒体文件");
            return reopened;
        }
    }

    void readExif(Models.MediaItem m){
        if(m.metadataRead)return;
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT metadata_done FROM media WHERE id=?",new String[]{""+m.id})){
            if(q.moveToFirst()&&VideoDimensions.complete(m.video,q.getInt(0))){m.metadataRead=true;return;}
        }
        ParsedMetadata parsed=parseMediaMetadata(m,false,true,false);
        SQLiteDatabase sql=db.getWritableDatabase();
        sql.beginTransaction();
        exifWriteTransactions++;
        try{
            Map<Models.MediaItem,XmpCodec.Data> embeddedBatch=new LinkedHashMap<>();
            applyParsedInTransaction(sql,parsed,new ContentValues(1),new ContentValues(1),embeddedBatch);
            if(!embeddedBatch.isEmpty()){
                EmbeddedMetadata.applyBatchInTransaction(context,db,sql,embeddedBatch);
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
}
