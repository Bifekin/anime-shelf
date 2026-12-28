package com.animeshelf.app;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import java.io.File;
import java.util.UUID;

/** A URI is a locator, not proof that a returning file owns the annotations at that URI. */
final class OfflineIdentity {
    private OfflineIdentity() {}

    static final String UNPROTECTED =
            " AND NOT EXISTS(SELECT 1 FROM hidden_records h WHERE h.media_id=media.id AND h.state<>1)"
            +" AND NOT EXISTS(SELECT 1 FROM file_journal j WHERE j.media_id=media.id AND j.status IN('STAGING','COMMITTED','PURGING'))";
    static final String ELIGIBLE = "deleted=0 AND excluded=0 AND hidden=0"+UNPROTECTED;

    record Match(long id,String uri,String hash,long modified) {}

    // Two plausible owners are enough to refuse the association. Never arbitrarily pick the first.
    static Match candidate(SQLiteDatabase db,Models.MediaItem image) {
        if(image.size<=0 || image.name==null || image.name.isEmpty())return null;
        String sql="SELECT id,uri,hash,date_modified FROM media WHERE volume=? COLLATE NOCASE AND folder_key=?"
                +" AND name=? AND offline=1 AND deleted=0 AND size=? AND hidden=0 AND is_video=?"
                +" AND uri NOT LIKE 'offline:migration-proof/%'"
                +" AND ((date_modified=? AND date_modified>0) OR length(hash)=64) LIMIT 2";
        String[] args={image.volume,FolderUtils.normalize(image.relativePath),image.name,""+image.size,
                image.video?"1":"0",""+image.dateModified};
        try(var c=db.rawQuery(sql,args)){
            if(!c.moveToFirst())return null;
            Match match=new Match(c.getLong(0),c.getString(1),c.getString(2),c.getLong(3));
            return c.moveToNext()?null:match;
        }
    }

    static boolean verifies(Context context,Models.MediaItem image,Match match,TaskUi.Progress progress) {
        if(match==null||Thread.currentThread().isInterrupted()||progress!=null&&progress.cancelled)return false;
        String proof=match.hash();
        if(proof==null||proof.isEmpty())return image.dateModified>0&&image.dateModified==match.modified();
        if(!BackupMedia.validDigest(proof))return false;
        // A SAF document must prove its own contents, even when a same-named local path exists.
        Uri uri=Uri.parse(image.uri);
        if("content".equals(uri.getScheme())){
            try{
                return proof.equalsIgnoreCase(StorageAccess.hash(context,uri,()->Thread.currentThread().isInterrupted()||progress!=null&&progress.cancelled,new byte[64*1024]));
            }catch(Exception unavailable){
                if(progress!=null)throw new IllegalStateException("文件摘要核验失败",unavailable);
                return false;
            }
        }
        if(!"file".equals(uri.getScheme())||uri.getPath()==null)return false;
        if(image.path==null)return false;
        File file=new File(image.path);
        if(!Uri.fromFile(file).equals(uri)&&!file.equals(new File(uri.getPath())))return false;
        try{
            return proof.equalsIgnoreCase(BackupMedia.verifyFile(file,image.size,progress,new byte[64*1024]));
        }catch(Exception unavailable){
            if(progress!=null)throw new IllegalStateException("文件摘要核验失败",unavailable);
            return false;
        }
    }

    /** Runs inside the upsert transaction. Normal online updates never compute a digest. */
    static String prepare(Context context,SQLiteDatabase db,Models.MediaItem incoming) {
        long occupied=0;
        try(var row=db.rawQuery("SELECT id,offline,deleted,hidden FROM media WHERE uri=?",new String[]{incoming.uri})){
            if(row.moveToFirst()){
                if(row.getInt(1)==0)return null;
                if(row.getInt(2)!=0||row.getInt(3)!=0)throw new IllegalStateException("离线记录当前不可修改");
                occupied=row.getLong(0);
            }
        }
        Match target=candidate(db,incoming);
        boolean verified=target!=null&&(occupied==0||occupied==target.id())
                &&verifies(context,incoming,target,null);
        if(Thread.currentThread().isInterrupted())throw new IllegalStateException("扫描已停止");
        if(verified||occupied!=0){
            // Free the unique URI on mismatch but retain the old row, historical date and all relations.
            long id=verified?target.id():occupied;
            var values=new android.content.ContentValues();
            values.put("uri",verified?incoming.uri:"offline:replaced/"+UUID.randomUUID());
            if(db.update("media",values,"id=? AND offline=1 AND deleted=0 AND hidden=0"+UNPROTECTED,
                    new String[]{""+id})!=1)throw new IllegalStateException("离线记录正在处理或已变化");
        }
        return verified&&BackupMedia.validDigest(target.hash())?target.hash():null;
    }
}
