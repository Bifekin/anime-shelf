package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import com.animeshelf.app.hidden.HiddenSql;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Durable, per-run guards for an explicit restore. No image bytes or tags are copied. */
final class RestoreSelection {
    private RestoreSelection() {}

    private static final String READABLE = "m.deleted=0 AND m.offline=0" + HiddenSql.notPending("m")
            + " AND NOT EXISTS(SELECT 1 FROM file_journal f WHERE f.media_id=m.id"
            + " AND f.status IN('STAGING','COMMITTED','PURGING'))";
    private static final String FROM = " FROM metadata_save_items i"
            + " LEFT JOIN metadata_restore_guards g ON g.run_id=i.run_id AND g.media_id=i.media_id"
            + " LEFT JOIN media m ON m.id=i.media_id LEFT JOIN sidecar_jobs j ON j.media_id=m.id";
    private static final String PENDING = " WHERE i.run_id=? AND i.status='PENDING'";
    private static final String CURRENT = "g.media_id IS NOT NULL AND " + READABLE
            + " AND m.uri IS g.uri AND m.path IS g.path AND m.name IS g.name"
            + " AND COALESCE(m.volume,'')=i.volume AND COALESCE(m.folder_key,'')=i.folder"
            + " AND m.relative_path IS g.relative_path AND m.document_parent IS g.document_parent"
            + " AND m.sidecar_key IS g.sidecar_key AND m.size IS g.file_size AND m.date_modified IS g.modified"
            + " AND m.hash IS g.digest AND m.hidden IS g.hidden AND m.excluded IS g.excluded"
            + " AND j.revision IS g.revision AND j.status IS g.job_status AND j.baseline_hash IS g.baseline"
            + " AND j.file_modified IS g.xmp_modified AND j.file_size IS g.xmp_size"
            + " AND COALESCE(j.saved_at,0)=i.saved_before";
    private static final String SOLE = "m.sidecar_key IS NOT NULL AND m.sidecar_key<>''"
            + " AND NOT EXISTS(SELECT 1 FROM media sibling WHERE sibling.sidecar_key=m.sidecar_key AND sibling.id<>m.id)"
            + " AND NOT EXISTS(SELECT 1 FROM sidecar_receipts r WHERE r.media_id=m.id)";

    record Row(Models.MediaItem media, int revision, String status, String baseline,
               boolean current, boolean sole) {}

    static void capture(SQLiteDatabase sql, long runId, List<Long> ids) {
        // Keep missing/deleted IDs in the queue as explicit failures. Never silently reduce the denominator.
        for (int start=0; start<ids.size(); start+=MetadataWriteBatch.PAGE) {
            var part=ids.subList(start,Math.min(start+MetadataWriteBatch.PAGE,ids.size()));
            String selected=String.join(" UNION ALL ",Collections.nCopies(part.size(),"SELECT ? AS id"));
            List<Object> args=new ArrayList<>();
            args.add(runId);
            args.addAll(part);
            sql.execSQL("INSERT INTO metadata_save_items(run_id,media_id,volume,folder,saved_before)"
                    +" SELECT ?,s.id,COALESCE(m.volume,''),COALESCE(m.folder_key,''),COALESCE(j.saved_at,0)"
                    +" FROM ("+selected+") s LEFT JOIN media m ON m.id=s.id"
                    +" LEFT JOIN sidecar_jobs j ON j.media_id=s.id",args.toArray());
        }
        sql.execSQL("INSERT INTO metadata_restore_guards(run_id,media_id,uri,path,name,relative_path,"
                +"document_parent,sidecar_key,file_size,modified,digest,hidden,excluded,revision,"
                +"job_status,baseline,xmp_modified,xmp_size)"
                +" SELECT i.run_id,m.id,m.uri,m.path,m.name,m.relative_path,m.document_parent,m.sidecar_key,"
                +"m.size,m.date_modified,m.hash,m.hidden,m.excluded,j.revision,j.status,j.baseline_hash,"
                +"j.file_modified,j.file_size FROM metadata_save_items i JOIN media m ON m.id=i.media_id"
                +" LEFT JOIN sidecar_jobs j ON j.media_id=m.id WHERE i.run_id=? AND "+READABLE,new Object[]{runId});
    }

    static boolean singleLocalFolder(SQLiteDatabase sql, MetadataWriteBatch.Run run) {
        if(run.total<MetadataRestore.MIN_GROUP)return false;
        // Include already committed rows on resume. A mixed selection cannot turn into a
        // single-directory restore just because all its other directories finished earlier.
        try (Cursor c=sql.rawQuery("SELECT COUNT(*) FROM metadata_restore_guards g"
                +" JOIN metadata_save_items i ON i.run_id=g.run_id AND i.media_id=g.media_id"
                +" WHERE g.run_id=? AND g.path IS NOT NULL AND g.path<>''"
                +" AND COALESCE(g.document_parent,'')='' AND g.hidden=0"
                +" GROUP BY i.volume,i.folder,substr(g.path,1,length(g.path)-length(g.name)) LIMIT 1",
                new String[]{Long.toString(run.id)})) {
            return c.moveToFirst()&&c.getInt(0)==run.total;
        }
    }

    static List<Row> page(SQLiteDatabase sql,long id,boolean local){
        List<Row> rows=new ArrayList<>();
        try(Cursor c=sql.rawQuery("SELECT i.media_id,g.uri,g.path,g.name,i.volume,g.relative_path,g.document_parent,"
                +"g.file_size,g.modified,g.digest,g.hidden,g.revision,g.job_status,g.baseline,("+CURRENT+"),("
                +(local?SOLE:"0")+")"+FROM+PENDING
                +" ORDER BY i.volume,i.folder,i.media_id LIMIT "+MetadataWriteBatch.PAGE,
                new String[]{Long.toString(id)})){
            while(c.moveToNext()){
                Models.MediaItem m=new Models.MediaItem();
                m.id=c.getLong(0);
                m.uri=c.getString(1);
                m.path=c.getString(2);
                m.name=c.getString(3);
                m.volume=c.getString(4);
                m.relativePath=c.getString(5);
                m.documentParent=c.getString(6);
                m.size=c.getLong(7);
                m.dateModified=c.getLong(8);
                m.hash=c.getString(9);
                m.hidden=c.getInt(10)!=0;
                rows.add(new Row(m,c.getInt(11),c.isNull(12)?"SAVED":c.getString(12),
                        c.getString(13),c.getInt(14)!=0,c.getInt(15)!=0));
            }
        }
        return rows;
    }

    static void verify(SQLiteDatabase sql,long id,List<Long> ids,boolean requireSole)throws SidecarManager.Conflict{
        String[] args=new String[ids.size()+1];
        args[0]=Long.toString(id);
        for(int i=0;i<ids.size();i++)args[i+1]=Long.toString(ids.get(i));
        try(Cursor c=sql.rawQuery("SELECT COUNT(*)"+FROM+PENDING
                +" AND i.media_id IN("+BulkMetadataEdit.marks(ids.size())+") AND "+CURRENT
                +(requireSole?" AND "+SOLE:""),args)){
            if(!c.moveToFirst()||c.getInt(0)!=ids.size())
                throw new SidecarManager.Conflict("图片、标注或关联文件已变化，已保留当前数据");
        }
    }
}
