package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** A dialog owns the exact IDs and versions it describes, even without an explicit selection.
 * Only digests go into the run. Neither raw sidecars nor an Activity survive the preview. */
final class ConflictSelection {
    static final int DETAILS=300;
    record Entry(long id,String volume,String folder,long saved,String fingerprint){}
    record Version(String fingerprint,String primary,String legacy){
        String compared(){
            if(primary==null)return legacy;
            if(legacy==null || primary.equals(legacy))return primary;
            return SidecarManager.dualComparisonHash(primary,legacy);
        }
    }
    static final class Changed extends Exception {
        Changed(){super("确认后图库、可见范围或 XMP 已变化，已跳过，请重新核对");}
    }

    final long epoch;
    final List<Entry> entries=new ArrayList<>();
    int inspected,unreadable,missing;
    private ConflictSelection(long epoch){this.epoch=epoch;}

    static ConflictSelection preview(MetadataWriteBatch batch,List<Long> selection,boolean details){
        var result=new ConflictSelection(FileJobs.epoch(batch.context));
        var ids=selection==null?MetadataSave.conflictIds(batch.context):new ArrayList<>(new LinkedHashSet<>(selection));
        var reader=new Reader(batch);
        for(int start=0;start<ids.size();start+=MetadataWriteBatch.PAGE){
            if(Thread.currentThread().isInterrupted())throw new IllegalStateException("已取消核对");
            var part=ids.subList(start,Math.min(start+MetadataWriteBatch.PAGE,ids.size()));
            try(var c=rows(batch.sql,part)){
                var media=new AppDatabase.MediaReader(c);
                while(c.moveToNext()){
                    var m=media.read();
                    String proof=null;
                    boolean inspect=details && result.inspected<DETAILS;
                    if(inspect)result.inspected++;
                    try{proof=reader.version(m,c,inspect?result:null).fingerprint();}
                    catch(Exception unavailable){result.unreadable++;}
                    result.entries.add(new Entry(m.id,m.volume,FolderUtils.normalize(m.relativePath),
                            c.getLong(c.getColumnIndexOrThrow("guard_saved")),proof));
                }
            }
        }
        return result;
    }

    private static Cursor rows(SQLiteDatabase sql,List<Long> ids){
        String[] args=new String[ids.size()];
        for(int i=0;i<args.length;i++)args[i]=Long.toString(ids.get(i));
        return sql.rawQuery("SELECT m.*,j.revision AS guard_revision,j.saved_at AS guard_saved,j.baseline_hash AS guard_base"
                +MetadataSave.pendingFrom()+" AND j.status='CONFLICT' AND m.excluded=0 AND m.id IN("
                +BulkMetadataEdit.marks(ids.size())+") ORDER BY m.volume,m.folder_key,m.id",args);
    }

    static void install(SQLiteDatabase sql){
        sql.execSQL("CREATE TABLE IF NOT EXISTS metadata_conflict_guards(run_id INTEGER NOT NULL,"
                +"media_id INTEGER NOT NULL,proof TEXT,PRIMARY KEY(run_id,media_id),"
                +"FOREIGN KEY(run_id,media_id) REFERENCES metadata_save_items(run_id,media_id) ON DELETE CASCADE)");
    }
    void persist(SQLiteDatabase sql,long run){
        install(sql);
        try(SQLiteStatement item=sql.compileStatement("INSERT INTO metadata_save_items(run_id,media_id,volume,folder,saved_before) VALUES(?,?,?,?,?)");
            SQLiteStatement proof=sql.compileStatement("INSERT INTO metadata_conflict_guards(run_id,media_id,proof) VALUES(?,?,?)")){
            for(Entry e:entries){
                item.bindLong(1,run);item.bindLong(2,e.id);item.bindString(3,Objects.toString(e.volume,""));
                item.bindString(4,e.folder);item.bindLong(5,e.saved);item.executeInsert();
                proof.bindLong(1,run);proof.bindLong(2,e.id);
                if(e.fingerprint==null)proof.bindNull(3);else proof.bindString(3,e.fingerprint);
                proof.executeInsert();
            }
        }
    }

    static final class Reader {
        private final MetadataWriteBatch batch;
        private final StorageAccess access;
        private String lastDirectory;
        private RestoreSidecars.Stamp stamp;
        private long listed;
        private SidecarManager.IndexedSidecars files;
        Reader(MetadataWriteBatch batch){this.batch=batch;access=new StorageAccess(batch.context);}

        Version requireCurrent(long run,long id)throws Exception{
            String expected;
            try(var q=batch.sql.rawQuery("SELECT proof FROM metadata_conflict_guards WHERE run_id=? AND media_id=?",
                    new String[]{""+run,""+id})){
                if(!q.moveToFirst()||q.isNull(0))throw new Changed();
                expected=q.getString(0);
            }
            try(var c=rows(batch.sql,List.of(id))){
                if(!c.moveToFirst())throw new Changed();
                var current=version(new AppDatabase.MediaReader(c).read(),c,null);
                if(!expected.equals(current.fingerprint))throw new Changed();
                return current;
            }catch(Exception unavailable){throw new Changed();}
        }

        private Version version(Models.MediaItem m,Cursor c,ConflictSelection detail)throws Exception{
            if(m.offline)throw new Changed();
            var dir=access.directory(m);
            String token=dir.token(),name=m.hidden?new File(m.path).getName():m.name;
            String first=SidecarManager.canonicalName(m),second=SidecarManager.legacyName(m);
            if(access.hasPendingWrite(dir,first)||access.hasPendingWrite(dir,second))throw new Changed();
            var current=dir.file==null?null:RestoreSidecars.stamp(dir.file,true);
            long now=android.os.SystemClock.elapsedRealtime();
            if(current==null||!token.equals(lastDirectory)||!current.equals(stamp)||now-listed>=3000
                    || changed(dir.file,first) || changed(dir.file,second)){
                files=new SidecarManager.IndexedSidecars(access.listForRestore(dir,name),false);
                stamp=current;listed=now;lastDirectory=token;
            }
            var a=SidecarManager.named(files,first);
            var b=SidecarManager.named(files,second);
            byte[] primary=a==null?null:access.read(a,16*1024*1024);
            byte[] legacy=b==null?null:access.read(b,16*1024*1024);
            if(detail!=null){
                if(primary==null&&legacy==null)detail.missing++;
                else if(primary==null||legacy==null)XmpCodec.readForSync(primary==null?legacy:primary);
                else XmpMerger.merge(XmpCodec.readForSync(primary),primary,XmpCodec.readForSync(legacy),legacy);
            }
            String ha=primary==null?null:StorageAccess.hash(primary),hb=legacy==null?null:StorageAccess.hash(legacy);
            var identity=new org.json.JSONArray();
            for(Object value:new Object[]{m.id,m.uri,m.path,m.volume,m.relativePath,m.documentParent,m.name,m.size,
                    m.dateModified,m.hash,m.hidden,m.rating,m.favorite,c.getLong(c.getColumnIndexOrThrow("guard_revision")),
                    c.getLong(c.getColumnIndexOrThrow("guard_saved")),c.getString(c.getColumnIndexOrThrow("guard_base")),
                    token,dir.file==null?null:RestoreSidecars.stamp(new File(dir.file,name),false).toString(),
                    a==null?null:a.token(),ha,b==null?null:b.token(),hb})identity.put(value);
            return new Version(StorageAccess.hash(identity.toString().getBytes(StandardCharsets.UTF_8)),ha,hb);
        }

        private boolean changed(File dir,String name)throws IOException{
            if(name==null)return false;
            var known=files.named(name);
            return known!=null?!known.file.isFile():new File(dir,name).exists();
        }
    }
}
