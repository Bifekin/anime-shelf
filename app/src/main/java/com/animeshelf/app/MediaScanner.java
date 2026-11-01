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
    public volatile boolean cancelled;
    boolean verifyAllMetadata;long metadataDirectoryListings,metadataSidecarReads;
    public volatile String phase="扫描媒体";
    final java.util.EnumMap<SidecarManager.ScanImport,Integer> metadata=new java.util.EnumMap<>(SidecarManager.ScanImport.class);
    String metadataSummary(){return "XMP 更新 "+metadata.getOrDefault(SidecarManager.ScanImport.IMPORTED,0)+" · 无变化 "+metadata.getOrDefault(SidecarManager.ScanImport.UNCHANGED,0)+" · 未找到 "+metadata.getOrDefault(SidecarManager.ScanImport.NO_FILE,0)+" · 冲突 "+metadata.getOrDefault(SidecarManager.ScanImport.CONFLICT,0)+" · 失败 "+metadata.getOrDefault(SidecarManager.ScanImport.FAILED,0);}

    public MediaScanner(Context c,AppDatabase d){context=c.getApplicationContext();db=d;}
    void check()throws InterruptedIOException{if(cancelled||Thread.currentThread().isInterrupted())throw new InterruptedIOException("扫描已暂停，已有进度已保存");}
    public void scan(Callback cb){
        try{
            int found=0;long token=System.currentTimeMillis();
            Set<String> volumes=MediaStore.getExternalVolumeNames(context);
            for(String volume:volumes){
                check();String internal="external_primary".equals(volume)?"primary":volume;
                String version=Build.VERSION.SDK_INT>=30?MediaStore.getVersion(context,volume):MediaStore.getVersion(context);
                // A wider grant must rescan older rows, not only newer generations.
                version=String.valueOf(version)+"|access:"+StorageAccess.allFilesAccess()+":"+context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)+":"+context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)+":"+context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)+":"+(Build.VERSION.SDK_INT>=34?context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED):0);
                long generation=Build.VERSION.SDK_INT>=30?MediaStore.getGeneration(context,volume):0;
                long last=0;boolean changedVersion=false;try(Cursor q=db.getReadableDatabase().rawQuery("SELECT version,generation FROM scan_state WHERE volume=?",new String[]{volume})){
                    if(q.moveToFirst()){if(version!=null&&version.equals(q.getString(0)))last=q.getLong(1);else changedVersion=true;}
                }
                if(changedVersion)db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE volume=? AND uri LIKE 'content://media/%'",new Object[]{internal});
                boolean imagePermission=StorageAccess.allFilesAccess()||(Build.VERSION.SDK_INT<33&&context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED)||context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)==PackageManager.PERMISSION_GRANTED
                    ||(Build.VERSION.SDK_INT>=34&&context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)==PackageManager.PERMISSION_GRANTED);
                boolean videoPermission=StorageAccess.allFilesAccess()||(Build.VERSION.SDK_INT<33&&context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED)||context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)==PackageManager.PERMISSION_GRANTED
                    ||(Build.VERSION.SDK_INT>=34&&context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)==PackageManager.PERMISSION_GRANTED);
                if(imagePermission)found+=scanCollection(MediaStore.Images.Media.getContentUri(volume),false,internal,last,token,cb);
                if(videoPermission)found+=scanCollection(MediaStore.Video.Media.getContentUri(volume),true,internal,last,token,cb);
                if(imagePermission||videoPermission)db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO scan_state VALUES(?,?,?)",new Object[]{volume,version,generation});
            }
            for(Uri tree:new StorageAccess(context).roots())if(DocumentsContract.isTreeUri(tree)){
                check();found+=scanTree(tree,DocumentsContract.getTreeDocumentId(tree),cb,new HashSet<>(),0);
            }
            scanMetadata(cb);
            MetadataQueue.changed(context);cb.onDone(found);
        }catch(Exception e){cb.onError(SidecarManager.message(e));}
    }
    // Revisit every indexed available record, including unchanged images and
    // later pages. Sidecar changes need not alter the image modification time.
    void scanMetadata(Callback cb)throws Exception{
        phase="读取 XMP 元数据";metadata.clear();boolean readGps=GpsPresence.allowed(context);int total=new LibraryQuery().count(db);
            SidecarManager sidecar=new SidecarManager(context,db,true);long after=0;String lastVolume="",lastFolder="";int processed=0;
            while(true){
                check();List<Models.MediaItem> rows=db.rawMedia("SELECT * FROM media WHERE deleted=0 AND excluded=0 AND offline=0 AND volume=? AND folder_key=? AND id>? UNION ALL SELECT * FROM media WHERE deleted=0 AND excluded=0 AND offline=0 AND volume=? AND folder_key>? UNION ALL SELECT * FROM media WHERE deleted=0 AND excluded=0 AND offline=0 AND volume>? ORDER BY volume,folder_key,id LIMIT 128",new String[]{lastVolume,lastFolder,""+after,lastVolume,lastFolder,lastVolume});
                if(rows.isEmpty())break;
                sidecar.prepareScanBatch(rows);
                for(Models.MediaItem m:rows){check();SidecarManager.ScanImport result=sidecar.importForScan(m,verifyAllMetadata);metadata.merge(result,1,Integer::sum);readExif(m);if(readGps)GpsPresence.scanOne(context,db,m);after=m.id;lastVolume=m.volume;lastFolder=FolderUtils.normalize(m.relativePath);processed++;}
                cb.onProgress(processed,Math.max(processed,total));
            }
        metadataDirectoryListings=sidecar.directoryListings;metadataSidecarReads=sidecar.sidecarReads;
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
        List<String> columns=new ArrayList<>(Arrays.asList("_id","_display_name","mime_type","_size","date_added","date_modified","width","height","relative_path","datetaken"));
        if(video)columns.add("duration");
        String where=Build.VERSION.SDK_INT>=30&&generation>0?"generation_modified>?":null;
        String[] args=where==null?null:new String[]{""+generation};
        int found=0;SQLiteDatabase sql=db.getWritableDatabase();
        try(Cursor c=context.getContentResolver().query(collection,columns.toArray(new String[0]),where,args,"_id")){
            if(c==null)return 0;int total=c.getCount();
            List<Models.MediaItem> batch=new ArrayList<>();
                while(c.moveToNext()){
                    check();Models.MediaItem m=new Models.MediaItem();
                    m.uri=ContentUris.withAppendedId(collection,c.getLong(0)).toString();m.name=c.getString(1);m.mime=c.getString(2);
                    m.size=c.getLong(3);m.dateAdded=c.getLong(4)*1000L;m.dateModified=c.getLong(5)*1000L;
                    m.width=c.getInt(6);m.height=c.getInt(7);m.relativePath=c.getString(8);m.dateTaken=c.getLong(9);
                    m.video=video;m.duration=video?c.getLong(10):0;m.volume=volume;
                    if(m.relativePath==null)m.relativePath="";
                    m.path=("primary".equals(volume)?"/storage/emulated/0/":"/storage/"+volume+"/")+m.relativePath+m.name;
                    if(TrashPurger.trashPath(m.relativePath))continue;
                    batch.add(m);
                    if(batch.size()==128){found+=indexBatch(batch,token);batch.clear();cb.onProgress(found,total);}
                }
            found+=indexBatch(batch,token);
        }
        // Reconcile access using a minimal ID-only query, even when metadata scanning is incremental.
        List<Long> accessible=new ArrayList<>();
        try(Cursor c=context.getContentResolver().query(collection,new String[]{"_id"},null,null,null)){
            if(c==null)return found;
            while(c.moveToNext()){check();accessible.add(c.getLong(0));}
        }
        sql.beginTransaction();
        try{
            android.database.sqlite.SQLiteStatement update=sql.compileStatement("UPDATE media SET scan_token=?,offline=0 WHERE uri=?");
            for(long id:accessible){update.bindLong(1,token);update.bindString(2,ContentUris.withAppendedId(collection,id).toString());update.executeUpdateDelete();}
            update.close();
            sql.execSQL("UPDATE media SET offline=1 WHERE volume=? AND is_video=? AND uri LIKE 'content://media/%' AND scan_token<>?",new Object[]{volume,video?1:0,token});
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        return accessible.size();
    }
    boolean readableNow(Models.MediaItem m)throws Exception{
        if(new File(m.path).isFile())return true;
        try(android.os.ParcelFileDescriptor descriptor=context.getContentResolver().openFileDescriptor(Uri.parse(m.uri),"r")){return descriptor!=null;}
        catch(FileNotFoundException|SecurityException missing){return false;}
    }
    int indexBatch(List<Models.MediaItem> batch,long token)throws Exception{
        synchronized(SidecarManager.LOCK){
            SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();int found=0;
            try{
                for(Models.MediaItem m:batch){
                    check();if(!readableNow(m))continue;
                    reconcileIdentity(m);m.id=db.upsertMedia(m);applyFolderRules(m);
                    sql.execSQL("UPDATE media SET scan_token=? WHERE id=?",new Object[]{token,m.id});found++;
                }
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}return found;
        }
    }
    void reconcileIdentity(Models.MediaItem incoming){
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT id,name,size,date_modified,offline FROM media WHERE uri=?",new String[]{incoming.uri})){
            if(c.moveToFirst()&&c.getInt(4)==1&&(!incoming.name.equals(c.getString(1))||incoming.size!=c.getLong(2)||incoming.dateModified!=c.getLong(3)))
                db.getWritableDatabase().execSQL("UPDATE media SET uri=? WHERE id=?",new Object[]{"offline:"+UUID.randomUUID(),c.getLong(0)});
        }
    }
    int scanTree(Uri tree,String id,Callback cb,Set<String> visited,int depth)throws Exception{
        check();if(depth>64||!visited.add(id))return 0;int found=0;
        if(TrashPurger.trashPath(id.substring(id.indexOf(':')+1)))return 0;
        Uri parent=DocumentsContract.buildDocumentUriUsingTree(tree,id);
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id);
        List<Models.MediaItem> baseline=db.rawMedia("SELECT * FROM media WHERE document_parent=? AND deleted=0",new String[]{parent.toString()});
        Set<String> seen=new HashSet<>();
        try(Cursor q=context.getContentResolver().query(children,new String[]{"document_id","_display_name","mime_type","_size","last_modified"},null,null,null)){
            if(q==null)return 0;
            while(q.moveToNext()){
                check();String child=q.getString(0),name=q.getString(1),mime=q.getString(2);
                if(DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)){
                    if(!name.equals(".animeshelf-trash")&&!name.startsWith(".animeshelf-stage"))found+=scanTree(tree,child,cb,visited,depth+1);continue;
                }
                if(mime==null||(!mime.startsWith("image/")&&!mime.startsWith("video/")))continue;
                seen.add(DocumentsContract.buildDocumentUriUsingTree(tree,child).toString());
                if(id.indexOf(':')<0)continue; // This version manages local filesystem trees, not cloud providers.
                String volume=id.substring(0,id.indexOf(':')),rel=id.substring(id.indexOf(':')+1);
                if(!rel.isEmpty()&&!rel.endsWith("/"))rel+="/";
                Models.MediaItem m=new Models.MediaItem();m.volume=volume;m.relativePath=rel;m.name=name;
                m.uri=DocumentsContract.buildDocumentUriUsingTree(tree,child).toString();m.documentParent=parent.toString();
                m.mime=mime;m.size=q.getLong(3);m.dateModified=q.getLong(4);m.dateAdded=m.dateModified;m.video=mime.startsWith("video/");
                m.path=("primary".equals(volume)?"/storage/emulated/0/":"/storage/"+volume+"/")+rel+name;
                synchronized(SidecarManager.LOCK){
                if(!readableNow(m))continue;
                try(Cursor existing=db.getReadableDatabase().rawQuery("SELECT id,uri FROM media WHERE volume=? COLLATE NOCASE AND folder_key=? AND name=? AND size=? AND (offline=0 OR date_modified=?) AND uri NOT LIKE 'offline:%'",new String[]{volume,FolderUtils.normalize(rel),name,""+m.size,""+m.dateModified})){
                    if(existing.moveToFirst()){
                        long media=existing.getLong(0);Models.MediaItem previous=db.getMedia(media);
                        m.width=previous.width;m.height=previous.height;m.duration=previous.duration;m.dateTaken=previous.dateTaken;
                        db.getWritableDatabase().execSQL("UPDATE media SET document_parent=?,uri=?,offline=0 WHERE id=?",new Object[]{parent.toString(),m.uri,media});
                    }
                }
                m.id=db.upsertMedia(m);applyFolderRules(m);found++;
                }
            }
        }
        check();reconcileDirectory(parent.toString(),baseline,seen);return found;
    }
    void reconcileDirectory(String parent,List<Models.MediaItem> previous,Set<String> seen)throws Exception{
        synchronized(SidecarManager.LOCK){
            SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
            try{for(Models.MediaItem before:previous){
                check();Models.MediaItem current=db.getMedia(before.id);
                if(current==null||!Objects.equals(current.uri,before.uri)||!Objects.equals(current.documentParent,parent)||seen.contains(current.uri))continue;
                // A concurrent move, partial query or revoked grant is not proof
                // of deletion. Only reconcile rows from the completed directory.
                if(current.path!=null&&new File(current.path).isFile())continue;
                sql.execSQL("UPDATE media SET offline=1 WHERE id=? AND deleted=0 AND uri=?",new Object[]{current.id,current.uri});
            }sql.setTransactionSuccessful();}finally{sql.endTransaction();}
        }
    }
    void applyFolderRules(Models.MediaItem m){
        String path=FolderUtils.normalize(m.relativePath);boolean hasIncludes=false,included=false,excluded=false;
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT path,mode FROM folder_rules WHERE volume=? COLLATE NOCASE",new String[]{m.volume})){
            while(c.moveToNext()){
                String p=c.getString(0),mode=c.getString(1);boolean matches=p.isEmpty()||path.equals(p)||path.startsWith(p+"/");
                if("include".equals(mode)){hasIncludes=true;if(matches)included=true;}else if(matches)excluded=true;
            }
        }
        db.getWritableDatabase().execSQL("UPDATE media SET excluded=? WHERE id=?",new Object[]{excluded||(hasIncludes&&!included)?1:0,m.id});
    }
    InputStream openMedia(Models.MediaItem m)throws IOException{
        Uri uri=Uri.parse(m.uri);
        if("file".equals(uri.getScheme())&&m.path!=null)return new FileInputStream(m.path);
        return context.getContentResolver().openInputStream(uri);
    }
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
    }
}
