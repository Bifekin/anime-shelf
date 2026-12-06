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
import java.util.*;

public final class MediaScanner {
    public interface Callback{void onProgress(int done,int total);void onDone(int found);void onError(String message);}
    final Context context;final AppDatabase db;
    final TransferVisibility transfers;
    final Map<String,File> storageRoots=new HashMap<>();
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
    String mediaPath(String volume,String relative,String name){return new File(new File(storageRoot(volume),relative==null?"":relative),name).getAbsolutePath();}
    public volatile boolean cancelled;
    boolean verifyAllMetadata;long metadataDirectoryListings,metadataSidecarReads,metadataWriteTransactions;
    public volatile String phase="扫描媒体";
    final java.util.EnumMap<SidecarManager.ScanImport,Integer> metadata=new java.util.EnumMap<>(SidecarManager.ScanImport.class);
    String metadataSummary(){return "XMP 更新 "+metadata.getOrDefault(SidecarManager.ScanImport.IMPORTED,0)+" · 无变化 "+metadata.getOrDefault(SidecarManager.ScanImport.UNCHANGED,0)+" · 未找到 "+metadata.getOrDefault(SidecarManager.ScanImport.NO_FILE,0)+" · 冲突 "+metadata.getOrDefault(SidecarManager.ScanImport.CONFLICT,0)+" · 失败 "+metadata.getOrDefault(SidecarManager.ScanImport.FAILED,0);}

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
        VolumeState(String version,long generation){this.version=version;this.generation=generation;}
    }
    VolumeState volumeState(String volume){
        String version=Build.VERSION.SDK_INT>=30?MediaStore.getVersion(context,volume):MediaStore.getVersion(context);
        String internal=MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(volume)?"primary":volume;
        // Include permission changes and the active Android user's storage root.
        version=String.valueOf(version)+"|storage-root-v2:"+storageRoot(internal).getAbsolutePath()+"|access:"+StorageAccess.allFilesAccess()
                +":"+context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                +":"+context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)
                +":"+context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)
                +":"+(Build.VERSION.SDK_INT>=34?context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED):0);
        long generation=Build.VERSION.SDK_INT>=30?MediaStore.getGeneration(context,volume):legacyFingerprint(volume);
        return new VolumeState(version,generation);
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
    boolean needsScan(boolean notified){
        Set<String> volumes=MediaStore.getExternalVolumeNames(context);
        for(String volume:volumes){
            VolumeState state=volumeState(volume);
            try(Cursor q=db.getReadableDatabase().rawQuery("SELECT version,generation FROM scan_state WHERE volume=?",new String[]{volume})){
                if(!q.moveToFirst()||!state.version.equals(q.getString(0))||state.generation!=q.getLong(1))return true;
            }
        }
        return !volumes.isEmpty()&&Build.VERSION.SDK_INT<30&&notified;
    }
    public void scan(Callback cb){
        scan(true,Collections.emptySet(),cb);
    }
    void scan(boolean full,Set<String> requestedFolders,Callback cb){
        try{
            verifyAllMetadata=full;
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
                long last=0;boolean same=false;
                try(Cursor q=db.getReadableDatabase().rawQuery("SELECT version,generation FROM scan_state WHERE volume=?",new String[]{volume})){
                    if(q.moveToFirst()&&state.version.equals(q.getString(0))&&q.getLong(1)<=state.generation){
                        last=q.getLong(1);
                        same=last==state.generation;
                    }
                }
                if(!full&&same&&Build.VERSION.SDK_INT>=30)continue;
                if(images)found+=scanCollection(MediaStore.Images.Media.getContentUri(volume),false,internal,full?0:last,token,cb,full?null:affected);
                if(videos)found+=scanCollection(MediaStore.Video.Media.getContentUri(volume),true,internal,full?0:last,token,cb,full?null:affected);
                if(!images||!videos)db.getWritableDatabase().execSQL(
                        "UPDATE media SET offline=1 WHERE volume=? AND is_video=? AND offline=0 AND uri LIKE 'content://media/%'",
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
            }
            check();
            if(BuildConfig.AUTO_TAG){
                phase="核对还原的模型推荐标签";
                ModelRecommendationArchive.reconnect(context,db,()->cancelled||Thread.currentThread().isInterrupted());
                check();
            }
            for(Map.Entry<String,VolumeState> entry:checkpoints.entrySet()){
                VolumeState state=entry.getValue();
                db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO scan_state VALUES(?,?,?)",
                        new Object[]{entry.getKey(),state.version,state.generation});
            }
            if(found>500)db.optimizePlanner();
            MetadataQueue.changed(context);cb.onDone(found);
        }catch(Exception e){cb.onError(SidecarManager.message(e));}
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
            List<Models.MediaItem> rows=db.rawMedia("SELECT * FROM media WHERE deleted=0 AND excluded=0 AND offline=0 AND volume=? AND folder_key=? AND id>? UNION ALL SELECT * FROM media WHERE deleted=0 AND excluded=0 AND offline=0 AND volume=? AND folder_key>? UNION ALL SELECT * FROM media WHERE deleted=0 AND excluded=0 AND offline=0 AND volume>? ORDER BY volume,folder_key,id LIMIT 128",new String[]{lastVolume,lastFolder,""+after,lastVolume,lastFolder,lastVolume});
            if(rows.isEmpty())break;
            sidecar.importScanBatch(rows,verifyAllMetadata,PREFLIGHT_POOL,()->cancelled||Thread.currentThread().isInterrupted(),tagIdCache,metadata);
            for(Models.MediaItem m:rows){
                check();
                if(m.size<=0)m.size=MediaDetails.repairSize(context,db,m);
                readExif(m);
                if(readGps)GpsPresence.scanOne(context,db,m);
                after=m.id;lastVolume=m.volume;lastFolder=FolderUtils.normalize(m.relativePath);processed++;
            }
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
                List<Models.MediaItem> rows=db.rawMedia("SELECT * FROM media WHERE deleted=0 AND excluded=0 AND offline=0 AND "
                        +folder.where()+" AND id>? ORDER BY id LIMIT 128",folder.args(after));
                if(rows.isEmpty())break;
                sidecar.importScanBatch(rows,verifyFolder,PREFLIGHT_POOL,()->cancelled||Thread.currentThread().isInterrupted(),tagIdCache,metadata);
                for(Models.MediaItem item:rows){
                    check();
                    if(item.size<=0)item.size=MediaDetails.repairSize(context,db,item);
                    readExif(item);
                    if(gps)GpsPresence.scanOne(context,db,item);
                    after=item.id;processed++;
                }
                cb.onProgress(processed,processed);
            }
        }
        metadataDirectoryListings=sidecar.directoryListings;
        metadataSidecarReads=sidecar.sidecarReads;
        metadataWriteTransactions=sidecar.sidecarJobWriteTransactions;
    }
    /** Only reads presence flags; never imports sidecars or edits media annotations. */
    public void scanGps(Callback cb){
        try{
            if(!GpsPresence.allowed(context))throw new IOException("尚未允许读取原始位置元数据；GPS 状态保持未知");
            int total;try(Cursor c=db.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM media WHERE gps_present IS NULL AND deleted=0 AND excluded=0 AND offline=0",null)){c.moveToFirst();total=c.getInt(0);}
            long after=0;int processed=0,resolved=0;
            while(true){check();List<Models.MediaItem> rows=db.rawMedia("SELECT * FROM media WHERE id>? AND gps_present IS NULL AND deleted=0 AND excluded=0 AND offline=0 ORDER BY id LIMIT 128",new String[]{""+after});if(rows.isEmpty())break;
                for(Models.MediaItem m:rows){check();if(GpsPresence.scanOne(context,db,m)!=null)resolved++;after=m.id;processed++;}cb.onProgress(processed,total);
            }
            cb.onDone(resolved);
        }catch(Exception e){cb.onError(SidecarManager.message(e));}
    }
    int scanCollection(Uri collection,boolean video,String volume,long generation,long token,Callback cb)throws Exception{
        return scanCollection(collection,video,volume,generation,token,cb,null);
    }
    int scanCollection(Uri collection,boolean video,String volume,long generation,long token,Callback cb,Set<ScanFolder> affected)throws Exception{
        List<String> columns=new ArrayList<>(Arrays.asList("_id","_display_name","mime_type","_size","date_added","date_modified","width","height","relative_path","datetaken"));
        if(video)columns.add("duration");
        String where=Build.VERSION.SDK_INT>=30&&generation>0?"generation_modified>?":null;
        String[] args=where==null?null:new String[]{""+generation};
        int found=0;SQLiteDatabase sql=db.getWritableDatabase();
        try(Cursor c=context.getContentResolver().query(collection,columns.toArray(new String[0]),where,args,"_id")){
            if(c==null)throw new IOException("无法读取系统媒体索引");int total=c.getCount();
            List<Models.MediaItem> batch=new ArrayList<>(128);
            while(c.moveToNext()){
                check();Models.MediaItem m=new Models.MediaItem();
                m.uri=ContentUris.withAppendedId(collection,c.getLong(0)).toString();m.name=c.getString(1);m.mime=c.getString(2);
                m.size=c.getLong(3);m.dateAdded=c.getLong(4)*1000L;m.dateModified=c.getLong(5)*1000L;
                m.width=c.getInt(6);m.height=c.getInt(7);m.relativePath=c.getString(8);m.dateTaken=c.getLong(9);
                m.video=video;m.duration=video?c.getLong(10):0;m.volume=volume;
                if(m.relativePath==null)m.relativePath="";
                m.path=mediaPath(volume,m.relativePath,m.name);
                if(TrashPurger.trashPath(m.relativePath))continue;
                batch.add(m);
                if(batch.size()==128){found+=indexBatch(batch,token,affected,where!=null);batch.clear();cb.onProgress(found,total);}
            }
            found+=indexBatch(batch,token,affected,where!=null);
        }
        // Reconcile access using primitive long IDs (avoids allocating 100k+ Uri/String objects).
        long[] accessibleIds;
        int accessibleCount=0;
        try(Cursor c=context.getContentResolver().query(collection,new String[]{"_id"},null,null,null)){
            if(c==null)throw new IOException("无法核对系统媒体索引");
            accessibleIds=new long[Math.max(16,c.getCount())];
            while(c.moveToNext()){
                check();
                if(accessibleCount==accessibleIds.length)accessibleIds=Arrays.copyOf(accessibleIds,accessibleIds.length*2);
                accessibleIds[accessibleCount++]=c.getLong(0);
            }
        }
        Arrays.sort(accessibleIds,0,accessibleCount);
        String prefix=collection+"/";
        int prefixLen=prefix.length();
        List<Long> toOffline=new ArrayList<>();
        List<Long> toOnline=new ArrayList<>();
        try(Cursor previous=db.getReadableDatabase().rawQuery("SELECT id,uri,offline,relative_path FROM media WHERE volume=? AND is_video=? "
                +"AND deleted=0 AND uri LIKE ?",new String[]{volume,video?"1":"0",prefix+"%"})){
            while(previous.moveToNext()){
                check();
                long id=previous.getLong(0);
                if(transfers.protects(id))continue;
                long mediaStoreId=parseTrailingLong(previous.getString(1),prefixLen);
                boolean present=mediaStoreId>=0&&Arrays.binarySearch(accessibleIds,0,accessibleCount,mediaStoreId)>=0;
                boolean offline=!present;
                if(offline==(previous.getInt(2)!=0))continue;
                if(affected!=null)affected.add(new ScanFolder(volume,previous.getString(3)));
                if(offline)toOffline.add(id);else toOnline.add(id);
            }
        }
        if(!toOffline.isEmpty()||!toOnline.isEmpty()){
            synchronized(SidecarManager.LOCK){
                sql.beginTransactionNonExclusive();
                try{
                    batchUpdateOffline(sql,toOffline,1);
                    batchUpdateOffline(sql,toOnline,0);
                    sql.setTransactionSuccessful();
                }finally{sql.endTransaction();}
            }
        }
        return affected==null?accessibleCount:found;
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
    private void batchUpdateOffline(SQLiteDatabase sql,List<Long> ids,int offline)throws Exception{
        for(int off=0;off<ids.size();off+=256){
            check();
            int end=Math.min(ids.size(),off+256);
            List<Long> chunk=new ArrayList<>(end-off);
            for(int i=off;i<end;i++){
                long id=ids.get(i);
                if(!transfers.protects(id))chunk.add(id);
            }
            if(chunk.isEmpty())continue;
            Object[] args=new Object[chunk.size()+1];
            args[0]=offline;
            for(int i=0;i<chunk.size();i++)args[i+1]=chunk.get(i);
            sql.execSQL("UPDATE media SET offline=? WHERE id IN("+BulkMetadataEdit.marks(chunk.size())+")",args);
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

    private static final class ExistingRow {
        final long id,size,dateModified,scanToken;
        final String name,relativePath,path,documentParent;
        final int offline;
        ExistingRow(long id,String name,long size,long dateModified,String relativePath,int offline,long scanToken,String path,String documentParent){
            this.id=id;this.name=name;this.size=size;this.dateModified=dateModified;
            this.relativePath=relativePath;this.offline=offline;this.scanToken=scanToken;
            this.path=path;this.documentParent=documentParent;
        }
    }

    int indexBatch(List<Models.MediaItem> batch,long token,Set<ScanFolder> affected,boolean incremental)throws Exception{
        if(batch.isEmpty())return 0;
        List<Models.MediaItem> readable=new ArrayList<>(batch.size());
        for(Models.MediaItem m:batch){
            check();
            if(readableNow(m))readable.add(m);
        }
        if(readable.isEmpty())return 0;
        synchronized(SidecarManager.LOCK){
            List<Models.MediaItem> candidates=new ArrayList<>(readable.size());
            for(Models.MediaItem m:readable){
                if(!transfers.hides(m.path))candidates.add(m);
            }
            if(candidates.isEmpty())return 0;

            // Batch-prefetch existing media rows in a single IN query to avoid 128 point lookups & updates.
            String[] uriArgs=new String[candidates.size()];
            for(int i=0;i<candidates.size();i++)uriArgs[i]=candidates.get(i).uri;
            Map<String,ExistingRow> existingMap=new HashMap<>(candidates.size()*2);
            try(Cursor c=db.getReadableDatabase().rawQuery(
                    "SELECT id,uri,name,size,date_modified,relative_path,offline,scan_token,path,document_parent FROM media WHERE uri IN("+BulkMetadataEdit.marks(candidates.size())+")",
                    uriArgs)){
                while(c.moveToNext()){
                    existingMap.put(c.getString(1),new ExistingRow(
                            c.getLong(0),c.getString(2),c.getLong(3),c.getLong(4),
                            c.getString(5),c.getInt(6),c.getLong(7),c.getString(8),c.getString(9)));
                }
            }

            List<Models.MediaItem> toWrite=new ArrayList<>();
            int found=0;
            for(Models.MediaItem m:candidates){
                ExistingRow row=existingMap.get(m.uri);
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
                    if(row!=null&&row.offline==1&&(!Objects.equals(m.name,row.name)||m.size!=row.size||m.dateModified!=row.dateModified)){
                        sql.execSQL("UPDATE media SET uri=? WHERE id=?",new Object[]{"offline:"+UUID.randomUUID(),row.id});
                    }
                    m.id=db.upsertMedia(m);
                    applyFolderRules(m);
                    sql.execSQL("UPDATE media SET scan_token=? WHERE id=?",new Object[]{token,m.id});
                    found++;
                }
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
            return found;
        }
    }
    int indexBatch(List<Models.MediaItem> batch,long token)throws Exception{
        return indexBatch(batch,token,null,false);
    }
    void reconcileIdentity(Models.MediaItem incoming){
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT id,name,size,date_modified,offline FROM media WHERE uri=?",new String[]{incoming.uri})){
            if(c.moveToFirst()&&c.getInt(4)==1&&(!incoming.name.equals(c.getString(1))||incoming.size!=c.getLong(2)||incoming.dateModified!=c.getLong(3)))
                db.getWritableDatabase().execSQL("UPDATE media SET uri=? WHERE id=?",new Object[]{"offline:"+UUID.randomUUID(),c.getLong(0)});
        }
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
        List<Models.MediaItem> baseline=db.rawMedia("SELECT * FROM media WHERE document_parent=? AND deleted=0",new String[]{parent.toString()});
        Set<String> seen=new HashSet<>();
        List<Models.MediaItem> batch=new ArrayList<>(128);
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
                if(name.startsWith(".")&&FolderRules.excludeDot(context,FolderRules.DOT_FILES))continue;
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

    private int indexSafBatch(String parentUri,String volume,String rel,List<Models.MediaItem> batch)throws Exception{
        if(batch.isEmpty())return 0;
        List<Models.MediaItem> readable=new ArrayList<>(batch.size());
        for(Models.MediaItem m:batch){
            check();
            if(readableNow(m))readable.add(m);
        }
        if(readable.isEmpty())return 0;
        String folderKey=FolderUtils.normalize(rel);
        synchronized(SidecarManager.LOCK){
            List<Models.MediaItem> candidates=new ArrayList<>(readable.size());
            for(Models.MediaItem m:readable){
                if(!transfers.hides(m.path))candidates.add(m);
            }
            if(candidates.isEmpty())return 0;

            String[] uriArgs=new String[candidates.size()];
            for(int i=0;i<candidates.size();i++)uriArgs[i]=candidates.get(i).uri;
            Map<String,ExistingRow> existingMap=new HashMap<>(candidates.size()*2);
            try(Cursor c=db.getReadableDatabase().rawQuery(
                    "SELECT id,uri,name,size,date_modified,relative_path,offline,scan_token,path,document_parent FROM media WHERE uri IN("+BulkMetadataEdit.marks(candidates.size())+")",
                    uriArgs)){
                while(c.moveToNext()){
                    existingMap.put(c.getString(1),new ExistingRow(
                            c.getLong(0),c.getString(2),c.getLong(3),c.getLong(4),
                            c.getString(5),c.getInt(6),c.getLong(7),c.getString(8),c.getString(9)));
                }
            }

            List<Models.MediaItem> toWrite=new ArrayList<>();
            int found=0;
            for(Models.MediaItem m:candidates){
                ExistingRow row=existingMap.get(m.uri);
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
                    try(Cursor existing=sql.rawQuery("SELECT id,uri FROM media WHERE volume=? COLLATE NOCASE AND folder_key=? AND name=? AND size=? AND (offline=0 OR date_modified=?) AND uri NOT LIKE 'offline:%'",
                            new String[]{volume,folderKey,m.name,""+m.size,""+m.dateModified})){
                        if(existing.moveToFirst()){
                            long media=existing.getLong(0);Models.MediaItem previous=db.getMedia(media);
                            if(previous!=null){
                                m.width=previous.width;m.height=previous.height;m.duration=previous.duration;m.dateTaken=previous.dateTaken;
                            }
                            sql.execSQL("UPDATE media SET document_parent=?,uri=?,offline=0 WHERE id=?",new Object[]{parentUri,m.uri,media});
                        }
                    }
                    m.id=db.upsertMedia(m);
                    applyFolderRules(m);
                    found++;
                }
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
            return found;
        }
    }

    void reconcileDirectory(String parent,List<Models.MediaItem> previous,Set<String> seen)throws Exception{
        synchronized(SidecarManager.LOCK){
            SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
            try{for(Models.MediaItem before:previous){
                check();if(transfers.protects(before.id))continue;Models.MediaItem current=db.getMedia(before.id);
                if(current==null||!Objects.equals(current.uri,before.uri)||!Objects.equals(current.documentParent,parent)||seen.contains(current.uri))continue;
                // A concurrent move, partial query or revoked grant is not proof
                // of deletion. Only reconcile rows from the completed directory.
                if(current.path!=null&&new File(current.path).isFile())continue;
                sql.execSQL("UPDATE media SET offline=1 WHERE id=? AND deleted=0 AND uri=?",new Object[]{current.id,current.uri});
            }sql.setTransactionSuccessful();}finally{sql.endTransaction();}
        }
    }
    void applyFolderRules(Models.MediaItem m){
        FolderRules.refresh(context,db.getWritableDatabase(),m.id);
    }
    InputStream openMedia(Models.MediaItem m)throws IOException{
        Uri uri=Uri.parse(m.uri);
        if("file".equals(uri.getScheme())&&m.path!=null)return new FileInputStream(m.path);
        return context.getContentResolver().openInputStream(uri);
    }
    private static final java.util.concurrent.ExecutorService PREFLIGHT_POOL=java.util.concurrent.Executors.newFixedThreadPool(3,r->{
        Thread t=new Thread(r,"Scanner-Preflight");t.setDaemon(true);return t;
    });
    void readExif(Models.MediaItem m){
        if(m.metadataRead)return;
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT metadata_done FROM media WHERE id=?",new String[]{""+m.id})){if(q.moveToFirst()&&q.getInt(0)==1)return;}
        ContentValues v=new ContentValues();v.put("metadata_done",1);
        if(m.video&&(m.width==0||m.height==0||m.duration==0)){
            android.media.MediaMetadataRetriever retriever=new android.media.MediaMetadataRetriever();
            try{retriever.setDataSource(context,Uri.parse(m.uri));
                for(String[] field:new String[][]{{"width","18"},{"height","19"},{"duration","9"}}){
                    String value=retriever.extractMetadata(Integer.parseInt(field[1]));if(value!=null)v.put(field[0],Long.parseLong(value));
                }
            }catch(Exception ignored){}finally{try{retriever.release();}catch(Exception ignored){}}
        }
        if(!m.video&&(m.width==0||m.height==0)){
            try(InputStream in=openMedia(m)){
                android.graphics.BitmapFactory.Options bounds=new android.graphics.BitmapFactory.Options();bounds.inJustDecodeBounds=true;
                android.graphics.BitmapFactory.decodeStream(in,null,bounds);if(bounds.outWidth>0){v.put("width",bounds.outWidth);v.put("height",bounds.outHeight);}
            }catch(Exception ignored){}
        }
        if(!m.video)try(InputStream in=openMedia(m)){
            ExifInterface ex=new ExifInterface(in);
            v.put("camera_make",ex.getAttribute(ExifInterface.TAG_MAKE));v.put("camera_model",ex.getAttribute(ExifInterface.TAG_MODEL));
            v.put("lens",ex.getAttribute(ExifInterface.TAG_LENS_MODEL));
            String originalDate=ex.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
            if(originalDate!=null)try{
                java.text.SimpleDateFormat format=new java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss",Locale.ROOT);format.setLenient(false);
                String offset=ex.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL);if(offset!=null&&offset.matches("[+-]\\d{2}:\\d{2}"))format.setTimeZone(TimeZone.getTimeZone("GMT"+offset));
                java.util.Date date=format.parse(originalDate);if(date!=null)v.put("date_taken",date.getTime());
            }catch(Exception ignored){}
            byte[] xmp=ex.getAttributeBytes(ExifInterface.TAG_XMP);
            XmpCodec.Data embedded=xmp==null?new XmpCodec.Data():XmpCodec.read(xmp);
            if(("image/jpeg".equals(m.mime)||m.name.toLowerCase(Locale.ROOT).matches(".*\\.jpe?g$"))&&!embedded.tagsPresent){
                try(InputStream legacy=openMedia(m)){
                    XmpCodec.Data extra=EmbeddedMetadata.readJpeg(legacy);embedded.tags.addAll(extra.tags);embedded.tagsPresent=extra.tagsPresent;
                    if(embedded.rating==null)embedded.rating=extra.rating;
                }catch(Exception ignored){}
            }
            EmbeddedMetadata.apply(context,m,embedded);
            for(String[] p:new String[][]{{"iso",ExifInterface.TAG_ISO_SPEED_RATINGS},{"aperture",ExifInterface.TAG_F_NUMBER},{"exposure",ExifInterface.TAG_EXPOSURE_TIME},{"focal_length",ExifInterface.TAG_FOCAL_LENGTH}}){
                double value=ex.getAttributeDouble(p[1],Double.NaN);if(Double.isFinite(value))v.put(p[0],value);
            }
        }catch(Exception error){v.put("metadata_error",error.getClass().getSimpleName()+": "+SidecarManager.message(error));v.put("metadata_done",0);}
        db.getWritableDatabase().update("media",v,"id=?",new String[]{""+m.id});
        if(BuildConfig.IMAGE_SEARCH&&!m.video&&v.containsKey("width")&&v.containsKey("height")){
            ImageSearchIndex.syncDimensions(db.getWritableDatabase(),m,v.getAsInteger("width"),v.getAsInteger("height"));
        }
    }
}
