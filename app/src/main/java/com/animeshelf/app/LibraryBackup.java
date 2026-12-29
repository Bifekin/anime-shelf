package com.animeshelf.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.util.JsonReader;
import android.util.JsonWriter;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Native SQLite v4 snapshot archive and isolated staging for fast 100k-record backup and restore. */
public final class LibraryBackup {
    static final String[] TABLES={"folders","media","tags","albums","album_items","media_tags",
            "tag_aliases","tag_groups","tag_group_items","tag_usage","folder_rules",
            "bookmarks","picture_bookmarks","edit_history","file_journal","sidecar_jobs","scan_state","folder_covers","custom_media_order","hidden_records","hidden_rules","media_stacks","media_stack_items","similar_ignored_groups","origin_config","media_origin","merge_payload","merge_receipt"};
    private static final Set<String> OPTIONAL_TABLES=Set.of("picture_bookmarks","hidden_records","hidden_rules","media_stacks","media_stack_items","similar_ignored_groups","origin_config","media_origin","merge_payload","merge_receipt");
    private static final String[] ASSIST_TABLES={"assist_mapping","assist_personal","assist_rejected","assist_ignore_tags","assist_ignore_features","autotag_excluded"};
    private static final String ORGANIZATION="(key LIKE 'folderPin:%' OR key LIKE 'ratingCover:%' OR key LIKE 'ratingPin:%' OR key LIKE 'modelPin:%' OR key LIKE 'modelCover:%' OR key LIKE 'tagPin:%' OR key LIKE 'tagOrder:%' OR key='folderOrder' OR key='bookmarkOrder' OR "+ImageScopeArchive.KEYS+")";
    static final String MANIFEST="manifest.json";
    static final String DATABASE="library.db";
    static final String COMPLETE="backup-complete";
    static final int ARCHIVE_VERSION=4;
    private static final int IO_BUFFER_BYTES=262144;
    private static final int MAX_MANIFEST_BYTES=16*1024*1024;
    private static final long MAX_DATABASE_BYTES=2L*1024*1024*1024;
    private static final int MAX_UPGRADE_BACKUPS=2;
    private static final byte[] SQLITE_HEADER="SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);

    record Options(boolean thumbnails,boolean recommendations,boolean imageIndex) {}

    private record PortableSnapshot(
            File file,
            int schemaVersion,
            long createdAt,
            boolean includeModels,
            boolean includeIndex,
            JSONObject organization,
            JSONObject counts
    ) {}

    public static void beforeUpgrade(Context c,SQLiteDatabase db,int version){
        if(!hasAnyMedia(db))return;
        File dir=new File(c.getFilesDir(),"migration-backups");
        dir.mkdirs();
        File file=uniqueSnapshotFile(dir,version);
        try{
            boolean created=false;
            if(!db.inTransaction()){
                try{
                    db.execSQL("VACUUM INTO ?",new Object[]{file.getAbsolutePath()});
                    created=file.isFile()&&file.length()>=100;
                }catch(SQLiteException ignored){
                    file.delete();
                }
            }
            if(!created){
                if(!db.inTransaction()){
                    try(Cursor q=db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null)){
                        if(q!=null)q.moveToFirst();
                    }catch(Exception ignored){}
                }
                File liveFile=liveDatabaseFile(db);
                File walFile=liveFile==null?null:new File(liveFile.getPath()+"-wal");
                boolean walHasData=walFile!=null&&walFile.isFile()&&walFile.length()>0;
                if(liveFile!=null&&(!db.inTransaction()||!walHasData)){
                    copyFileAtomically(liveFile,file);
                }else{
                    copyAllTablesSnapshot(db,file);
                }
            }
            pruneUpgradeBackups(dir);
        }catch(Exception e){
            deleteDbFiles(file);
            throw new IllegalStateException("升级前备份失败，原数据库保持原状",e);
        }
    }

    private static void validateHiddenRestore(SQLiteDatabase db,boolean restoresHidden)throws IOException{
        if(restoresHidden){
            try(Cursor c=db.rawQuery("SELECT 1 FROM restored.media m LEFT JOIN restored.hidden_records h ON h.media_id=m.id"
                    +" WHERE m.hidden NOT IN(0,1) OR (m.hidden=1 AND (h.media_id IS NULL OR h.state<>1 OR h.hidden_path<>m.path))"
                    +" OR (m.hidden=0 AND h.media_id IS NOT NULL) LIMIT 1",null)){
                if(c.moveToFirst())throw new IOException("备份中的隐藏图片记录不完整");
            }
        }
        String missing=restoresHidden?" WHERE NOT EXISTS(SELECT 1 FROM restored.hidden_records incoming"
                +" WHERE incoming.media_id=live.media_id AND incoming.hidden_path=live.hidden_path AND incoming.image_key=live.image_key AND incoming.state=1)":"";
        try(Cursor c=db.rawQuery("SELECT 1 FROM main.hidden_records live"+missing+" LIMIT 1",null)){
            if(c.moveToFirst())throw new IOException("请先处理当前图库中的隐藏图片，此备份无法保留其恢复位置");
        }
    }

    private static boolean hasAnyMedia(SQLiteDatabase db){
        try(Cursor t=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='media'",null)){
            if(!t.moveToFirst())return false;
        }
        try(Cursor q=db.rawQuery("SELECT EXISTS(SELECT 1 FROM media LIMIT 1)",null)){
            return q.moveToFirst()&&q.getInt(0)!=0;
        }
    }

    private static File uniqueSnapshotFile(File dir,int version){
        long now=System.currentTimeMillis();
        File candidate=new File(dir,"schema-"+version+"-"+now+".db");
        int seq=1;
        while(candidate.exists()){
            candidate=new File(dir,"schema-"+version+"-"+now+"-"+(seq++)+".db");
        }
        return candidate;
    }

    private static File liveDatabaseFile(SQLiteDatabase db){
        String path=db.getPath();
        if(path==null||path.isEmpty()||":memory:".equals(path))return null;
        File file=new File(path);
        return file.isFile()?file:null;
    }

    private static void copyFileAtomically(File src,File dest)throws IOException{
        File tmp=new File(dest.getParentFile(),dest.getName()+".tmp");
        try{
            Files.copy(src.toPath(),tmp.toPath(),StandardCopyOption.REPLACE_EXISTING);
            try{
                Files.move(tmp.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            }catch(IOException noAtomicMove){
                Files.move(tmp.toPath(),dest.toPath(),StandardCopyOption.REPLACE_EXISTING);
            }
        }finally{
            tmp.delete();
        }
    }

    private static void copyAllTablesSnapshot(SQLiteDatabase src,File dest)throws IOException{
        File tmp=new File(dest.getParentFile(),dest.getName()+".tmp");
        deleteDbFiles(tmp);
        SQLiteDatabase copy=SQLiteDatabase.openOrCreateDatabase(tmp,null);
        try{
            applyFastPragmas(copy);
            copy.setForeignKeyConstraintsEnabled(false);
            Map<String,String> tableSql=tableDdls(src);
            copy.beginTransaction();
            try{
                for(Map.Entry<String,String> entry:tableSql.entrySet()){
                    String name=entry.getKey();
                    if("android_metadata".equals(name)||name.startsWith("sqlite_"))continue;
                    copy.execSQL(entry.getValue());
                    copyTableByCursor(src,copy,name,null,Collections.emptySet());
                }
                copy.setVersion(src.getVersion());
                copy.setTransactionSuccessful();
            }finally{
                copy.endTransaction();
            }
            copy.close();
            try{
                Files.move(tmp.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            }catch(IOException noAtomicMove){
                Files.move(tmp.toPath(),dest.toPath(),StandardCopyOption.REPLACE_EXISTING);
            }
        }finally{
            if(copy.isOpen())copy.close();
            deleteDbFiles(tmp);
        }
    }

    private static void pruneUpgradeBackups(File dir){
        File[] files=dir.listFiles((d,name)->name.startsWith("schema-")&&(name.endsWith(".db")||name.endsWith(".zip")));
        if(files==null||files.length<=MAX_UPGRADE_BACKUPS)return;
        Arrays.sort(files,(a,b)->{
            int cmp=Long.compare(b.lastModified(),a.lastModified());
            return cmp!=0?cmp:b.getName().compareTo(a.getName());
        });
        for(int i=MAX_UPGRADE_BACKUPS;i<files.length;i++){
            deleteDbFiles(files[i]);
        }
    }

    public static void export(Context c,Uri uri)throws Exception{export(c,uri,false);}
    public static void export(Context c,Uri uri,boolean thumbnails)throws Exception{
        export(c,uri,thumbnails,false);
    }
    static void export(Context c,Uri uri,boolean thumbnails,boolean modelRecommendations)throws Exception{
        export(c,uri,new Options(thumbnails,modelRecommendations,false),null);
    }

    static void export(Context c,Uri uri,Options options,TaskUi.Progress progress)throws Exception{
        SQLiteDatabase db=AppDatabase.get(c).getWritableDatabase();
        // Phase 1 (off-lock): backfill reusable fingerprints from derived caches and hash only remaining media concurrently.
        backfillMediaHashes(db,progress);
        precomputeMissingHashes(db,c,progress);
        FolderMigration.check(progress);
        // Phase 2 (short lock): copy clean portable SQLite snapshot into staging file and immediately release SidecarManager.LOCK.
        PortableSnapshot snapshot;
        synchronized(SidecarManager.LOCK){
            snapshot=buildPortableDatabase(db,c,options,progress,false);
        }
        // Phase 3 (off-lock): stream manifest.json + library.db + STORED thumbnails + backup-complete.
        try{
            FolderMigration.check(progress);
            try(OutputStream out=openBackupOutput(c, uri, snapshot.file())){
                if(out==null)throw new IOException("无法创建备份");
                streamV4Archive(snapshot,out,c,options,progress);
            }
        }finally{
            deleteDbFiles(snapshot.file());
        }
    }

    static void write(SQLiteDatabase db,OutputStream output)throws Exception{write(db,output,null);}
    static void write(SQLiteDatabase db,OutputStream output,Context context)throws Exception{write(db,output,context,false);}
    static void write(SQLiteDatabase db,OutputStream output,Context context,boolean thumbnails)throws Exception{
        write(db,output,context,thumbnails,false);
    }
    static void write(SQLiteDatabase db,OutputStream output,Context context,boolean thumbnails,boolean modelRecommendations)throws Exception{
        write(db,output,context,new Options(thumbnails,modelRecommendations,false),null,true);
    }

    private static void write(SQLiteDatabase db,OutputStream output,Context context,Options options,TaskUi.Progress progress,boolean hashMissing)throws Exception{
        if(hashMissing&&context!=null&&!db.isReadOnly()&&!db.inTransaction()){
            backfillMediaHashes(db,progress);
            precomputeMissingHashes(db,context,progress);
        }
        PortableSnapshot snapshot=buildPortableDatabase(db,context,options,progress,hashMissing);
        try{
            requireReadableSize(snapshot.file().length());
            streamV4Archive(snapshot,output,context,options,progress);
        }finally{
            deleteDbFiles(snapshot.file());
        }
    }

    static void requireReadableSize(long bytes) throws IOException {
        if (bytes < 100) throw new IOException("备份数据库已损坏");
        if (bytes > MAX_DATABASE_BYTES) {
            throw new IOException("备份数据库超过可还原的 2 GiB 上限。请取消勾选模型推荐标签或以图搜图索引后重试。");
        }
    }

    static OutputStream openBackupOutput(Context context, Uri uri, File staged) throws IOException {
        // Opening a provider with "wt" can immediately truncate the only usable backup.
        requireReadableSize(staged.length());
        return context.getContentResolver().openOutputStream(uri, "wt");
    }

    private static PortableSnapshot buildPortableDatabase(SQLiteDatabase db,Context context,Options options,
            TaskUi.Progress progress,boolean hashMissing)throws Exception{
        File staging=createBackupStagingFile(context);
        boolean success=false;
        try{
            Map<String,String> tableSql=tableDdls(db);
            boolean hasDeletedCol=hasColumn(db,"media","deleted");
            if(tableSql.containsKey("hidden_records")){
                try(Cursor c=db.rawQuery("SELECT 1 FROM hidden_records WHERE state<>1 LIMIT 1",null)){
                    if(c.moveToFirst())throw new IOException("请先处理未完成的隐藏操作，再导出图库备份");
                }
            }
            Set<Long> unsupportedIds=new HashSet<>();
            if(hasDeletedCol){
                try(Cursor hidden=db.rawQuery("SELECT id FROM media WHERE deleted<>0",null)){
                    while(hidden.moveToNext())unsupportedIds.add(hidden.getLong(0));
                }
            }
            boolean includeModels=options.recommendations&&ModelRecommendationArchive.hasData(db);
            boolean includeIndex=options.imageIndex&&ImageSearchArchive.available(db);

            List<String> portableTables=new ArrayList<>(TABLES.length+ASSIST_TABLES.length);
            for(String table:TABLES)if(tableSql.containsKey(table))portableTables.add(table);
            for(String table:ASSIST_TABLES)if(tableSql.containsKey(table))portableTables.add(table);

            List<String> schemaTables=new ArrayList<>(portableTables);
            if(includeModels){
                for(AssistEngine engine:AssistEngine.values()){
                    if(tableSql.containsKey(engine.table))schemaTables.add(engine.table);
                }
            }
            if(includeIndex&&tableSql.containsKey(ImageSearchArchive.TABLE)){
                schemaTables.add(ImageSearchArchive.TABLE);
            }

            // Initialize clean schema-only SQLite file (no triggers, no views, no transient caches).
            SQLiteDatabase initDb=SQLiteDatabase.openOrCreateDatabase(staging,null);
            try{
                applyFastPragmas(initDb);
                initDb.setForeignKeyConstraintsEnabled(false);
                initDb.beginTransaction();
                try{
                    for(String table:schemaTables){
                        initDb.execSQL(tableSql.get(table));
                    }
                    initDb.setVersion(db.getVersion());
                    initDb.setTransactionSuccessful();
                }finally{
                    initDb.endTransaction();
                }
            }finally{
                initDb.close();
            }

            JSONObject counts=new JSONObject();
            JSONObject organization=new JSONObject();
            int schemaVersion=db.getVersion();
            long createdAt=System.currentTimeMillis();

            if(!db.inTransaction()&&!db.isReadOnly()){
                db.execSQL("ATTACH DATABASE ? AS export_db",new Object[]{staging.getAbsolutePath()});
                try{
                    applySchemaPragmas(db,"export_db");
                    db.beginTransactionNonExclusive();
                    try{
                        for(String table:portableTables){
                            FolderMigration.check(progress);
                            copyPortableTableViaAttach(db,"export_db",table,hasDeletedCol,unsupportedIds,tableSql.keySet());
                        }
                        if(includeModels){
                            FolderMigration.check(progress);
                            ModelRecommendationArchive.copyToPortable(db,"export_db");
                        }
                        if(includeIndex){
                            FolderMigration.check(progress);
                            ImageSearchArchive.copyToPortable(db,"export_db");
                        }
                        if(portableTables.contains("similar_ignored_groups"))
                            ImageScopeArchive.projectIgnored(db,"export_db",progress);
                        for(String table:portableTables){
                            counts.put(table,queryCount(db,"export_db."+table));
                        }
                        if(context!=null&&tableSql.containsKey("library_settings")){
                            readOrganization(db,unsupportedIds,organization);
                        }
                        db.setTransactionSuccessful();
                    }finally{
                        db.endTransaction();
                    }
                }finally{
                    db.execSQL("DETACH DATABASE export_db");
                }
            }else{
                // Fallback when caller already opened a transaction or read-only database handle.
                SQLiteDatabase exportDb=SQLiteDatabase.openDatabase(staging.getPath(),null,SQLiteDatabase.OPEN_READWRITE);
                try{
                    applyFastPragmas(exportDb);
                    exportDb.setForeignKeyConstraintsEnabled(false);
                    exportDb.beginTransaction();
                    try{
                        for(String table:portableTables){
                            FolderMigration.check(progress);
                            copyTableByCursor(db,exportDb,table,hasDeletedCol?"deleted=0":null,unsupportedIds);
                            if("similar_ignored_groups".equals(table))
                                ImageScopeArchive.projectIgnored(exportDb,"main",progress);
                            counts.put(table,queryCount(exportDb,table));
                        }
                        if(includeModels){
                            for(AssistEngine engine:AssistEngine.values()){
                                copyModelScoresByCursor(db,exportDb,engine);
                            }
                        }
                        if(includeIndex){
                            copyImageSearchByCursor(db,exportDb);
                        }
                        if(context!=null&&tableSql.containsKey("library_settings")){
                            readOrganization(db,unsupportedIds,organization);
                        }
                        exportDb.setTransactionSuccessful();
                    }finally{
                        exportDb.endTransaction();
                    }
                }finally{
                    exportDb.close();
                }
                if(hashMissing&&context!=null){
                    SQLiteDatabase patchDb=SQLiteDatabase.openDatabase(staging.getPath(),null,SQLiteDatabase.OPEN_READWRITE);
                    try{
                        applyFastPragmas(patchDb);
                        precomputeMissingHashes(patchDb,context,progress);
                    }finally{
                        patchDb.close();
                    }
                }
            }

            success=true;
            return new PortableSnapshot(staging,schemaVersion,createdAt,includeModels,includeIndex,organization,counts);
        }finally{
            if(!success)deleteDbFiles(staging);
        }
    }

    private static void copyPortableTableViaAttach(SQLiteDatabase db,String alias,String table,
            boolean hasDeletedCol,Set<Long> unsupportedIds,Set<String> allTables){
        List<String> cols=tableColumns(db,"main",table);
        if(cols.isEmpty())return;
        boolean hasDeleted=!unsupportedIds.isEmpty()&&hasDeletedCol;
        if("edit_history".equals(table)&&hasDeleted){
            copyEditHistoryFiltered(db,alias,cols,unsupportedIds);
            return;
        }
        StringBuilder select=new StringBuilder();
        for(int i=0;i<cols.size();i++){
            if(i>0)select.append(',');
            String col=cols.get(i);
            if("media".equals(table)&&"scan_token".equals(col)){
                select.append('0');
            }else if("media".equals(table)&&"hash".equals(col)){
                select.append(mediaHashFallbackExpr(allTables));
            }else if("cover_media_id".equals(col)&&hasDeleted){
                select.append("CASE WHEN cover_media_id IN(SELECT id FROM main.media WHERE deleted<>0) THEN 0 ELSE cover_media_id END");
            }else{
                select.append(col);
            }
        }
        String colList=String.join(",",cols);
        StringBuilder where=new StringBuilder();
        if("media".equals(table)&&hasDeletedCol){
            where.append(" WHERE deleted=0");
        }else if("file_journal".equals(table)){
            where.append(" WHERE operation IN('COPY','MOVE','RENAME','TRASH','RESTORE','PURGE')");
            if(hasDeleted&&cols.contains("media_id")){
                where.append(" AND media_id NOT IN(SELECT id FROM main.media WHERE deleted<>0)");
            }
        }else if(hasDeleted&&cols.contains("media_id")){
            where.append(" WHERE media_id NOT IN(SELECT id FROM main.media WHERE deleted<>0)");
        }
        db.execSQL("INSERT INTO "+alias+"."+table+"("+colList+") SELECT "+select+" FROM main."+table+" m"+where);
    }

    private static String mediaHashFallbackExpr(Set<String> tables){
        StringBuilder expr=new StringBuilder("COALESCE(CASE WHEN length(m.hash)=64 AND m.hash NOT GLOB '*[^0-9a-f]*' THEN m.hash END");
        if(tables.contains("duplicate_checks")){
            expr.append(",(SELECT d.hash FROM main.duplicate_checks d WHERE d.media_id=m.id AND d.uri=m.uri"
                    +" AND d.indexed_size=COALESCE(m.size,0) AND d.modified=COALESCE(m.date_modified,0)"
                    +" AND length(d.hash)=64 AND d.hash NOT GLOB '*[^0-9a-f]*' LIMIT 1)");
        }
        if(tables.contains(ImageSearchArchive.TABLE)){
            expr.append(",(SELECT e.digest FROM main."+ImageSearchArchive.TABLE+" e WHERE e.media_id=m.id"
                    +" AND ("+ImageSearchIndex.MATCH+" OR e.uri='"+ImageSearchIndex.PENDING+"')"
                    +" AND length(e.digest)=64 AND e.digest NOT GLOB '*[^0-9a-f]*' LIMIT 1)");
        }
        for(AssistEngine engine:AssistEngine.values()){
            if(tables.contains(engine.table)){
                expr.append(",(SELECT w.digest FROM main."+engine.table+" w WHERE w.media_id=m.id"
                        +" AND (("+AssistStore.revision(engine)+") OR w.uri='"+ModelRecommendationArchive.PENDING+"')"
                        +" AND length(w.digest)=64 AND w.digest NOT GLOB '*[^0-9a-f]*' LIMIT 1)");
            }
        }
        expr.append(",m.hash)");
        return expr.toString();
    }

    private static void copyEditHistoryFiltered(SQLiteDatabase db,String alias,List<String> cols,Set<Long> unsupportedIds){
        String colList=String.join(",",cols);
        try(Cursor rows=db.rawQuery("SELECT "+colList+" FROM main.edit_history",null);
            SQLiteStatement insert=db.compileStatement("INSERT INTO "+alias+".edit_history("+colList+") VALUES("+BulkMetadataEdit.marks(cols.size())+")")){
            while(rows.moveToNext()){
                if(!includeBackupRow("edit_history",rows,unsupportedIds))continue;
                bindCursorRow(insert,rows,cols,false,Collections.emptySet());
                insert.executeInsert();
            }
        }
    }

    private static void copyTableByCursor(SQLiteDatabase src,SQLiteDatabase dest,String table,
            String mediaWhere,Set<Long> unsupportedIds){
        List<String> cols=tableColumns(src,"main",table);
        if(cols.isEmpty())return;
        String colList=String.join(",",cols);
        String sql="SELECT "+colList+" FROM "+table+("media".equals(table)&&mediaWhere!=null?" WHERE "+mediaWhere:"");
        try(Cursor rows=src.rawQuery(sql,null);
            SQLiteStatement insert=dest.compileStatement("INSERT INTO "+table+"("+colList+") VALUES("+BulkMetadataEdit.marks(cols.size())+")")){
            boolean isMedia="media".equals(table);
            while(rows.moveToNext()){
                if(!includeBackupRow(table,rows,unsupportedIds))continue;
                bindCursorRow(insert,rows,cols,isMedia,unsupportedIds);
                insert.executeInsert();
            }
        }
    }

    private static void bindCursorRow(SQLiteStatement insert,Cursor rows,List<String> cols,
            boolean isMedia,Set<Long> unsupportedIds){
        insert.clearBindings();
        for(int i=0;i<cols.size();i++){
            String col=cols.get(i);
            int idx=i+1;
            if(isMedia&&"scan_token".equals(col)){
                insert.bindLong(idx,0);
                continue;
            }
            if("cover_media_id".equals(col)&&!rows.isNull(i)&&unsupportedIds.contains(rows.getLong(i))){
                insert.bindLong(idx,0);
                continue;
            }
            switch(rows.getType(i)){
                case Cursor.FIELD_TYPE_NULL:insert.bindNull(idx);break;
                case Cursor.FIELD_TYPE_INTEGER:insert.bindLong(idx,rows.getLong(i));break;
                case Cursor.FIELD_TYPE_FLOAT:insert.bindDouble(idx,rows.getDouble(i));break;
                case Cursor.FIELD_TYPE_BLOB:insert.bindBlob(idx,rows.getBlob(i));break;
                default:insert.bindString(idx,rows.getString(i));
            }
        }
    }

    private static void copyModelScoresByCursor(SQLiteDatabase src,SQLiteDatabase dest,AssistEngine engine){
        try(Cursor rows=src.rawQuery("SELECT w.media_id,w.model,w.digest,w.scores"+ModelRecommendationArchive.portableRows(engine,"main"),null);
            SQLiteStatement insert=dest.compileStatement("INSERT INTO "+engine.table
                    +"(media_id,model,uri,bytes,modified,width,height,digest,scores) VALUES(?,?,?,0,0,0,0,?,?)")){
            while(rows.moveToNext()){
                insert.clearBindings();
                insert.bindLong(1,rows.getLong(0));
                insert.bindString(2,rows.getString(1));
                insert.bindString(3,ModelRecommendationArchive.PENDING);
                insert.bindString(4,rows.getString(2));
                insert.bindBlob(5,rows.getBlob(3));
                insert.executeInsert();
            }
        }
    }

    private static void copyImageSearchByCursor(SQLiteDatabase src,SQLiteDatabase dest){
        try(Cursor rows=src.rawQuery("SELECT e.media_id,e.version,e.digest,e.summary,e.dino_global,e.sscd,e.dino,e.local"
                +" FROM "+ImageSearchArchive.TABLE+" e JOIN media m ON m.id=e.media_id WHERE "+ImageSearchArchive.portableWhere(),null);
            SQLiteStatement insert=dest.compileStatement("INSERT INTO "+ImageSearchArchive.TABLE
                    +"(media_id,version,uri,bytes,modified,width,height,digest,summary,dino_global,sscd,dino,local)"
                    +" VALUES(?,?,?,0,0,0,0,?,?,?,?,?,?)")){
            while(rows.moveToNext()){
                insert.clearBindings();
                insert.bindLong(1,rows.getLong(0));
                insert.bindLong(2,rows.getLong(1));
                insert.bindString(3,ImageSearchIndex.PENDING);
                insert.bindString(4,rows.getString(2));
                insert.bindBlob(5,rows.getBlob(3));
                insert.bindBlob(6,rows.getBlob(4));
                insert.bindBlob(7,rows.getBlob(5));
                insert.bindBlob(8,rows.getBlob(6));
                insert.bindBlob(9,rows.getBlob(7));
                insert.executeInsert();
            }
        }
    }

    private static void streamV4Archive(PortableSnapshot snap,OutputStream output,Context context,
            Options options,TaskUi.Progress progress)throws Exception{
        try(ZipOutputStream zip=new ZipOutputStream(new BufferedOutputStream(output,IO_BUFFER_BYTES))){
            zip.setLevel(Deflater.BEST_SPEED);
            // 1. manifest.json (DEFLATED, BEST_SPEED)
            FolderMigration.check(progress);
            zip.putNextEntry(new ZipEntry(MANIFEST));
            JsonWriter w=new JsonWriter(new OutputStreamWriter(zip,StandardCharsets.UTF_8));
            w.beginObject()
                    .name("format").value("AnimeShelf")
                    .name("version").value(ARCHIVE_VERSION)
                    .name("schema").value(snap.schemaVersion())
                    .name("createdAt").value(snap.createdAt());
            if(options.thumbnails)w.name("hasThumbnails").value(true);
            if(snap.includeModels())w.name(ModelRecommendationArchive.FLAG).value(true);
            if(snap.includeIndex())w.name(ImageSearchArchive.FLAG).value(true);
            if(context!=null){
                w.name("savedQueries").value(SearchHistory.archive(context).toString());
                w.name("display").value(preferences(context,"display").toString());
                w.name("viewer").value(preferences(context,"viewer").toString());
                SharedPreferences assistPrefs=context.getSharedPreferences("assist",0);
                w.name("recommendationSort").value(assistPrefs.getInt("recommendationSort",0));
                w.name("recommendationModel").value(AssistEngine.selected(context).id);
                w.name("assistPreferences").value(preferences(context,"assist").toString());
                w.name("organization").value(snap.organization().toString());
            }
            try(SQLiteDatabase snapshotDb=SQLiteDatabase.openDatabase(snap.file().getPath(),null,SQLiteDatabase.OPEN_READONLY)){
                FolderMigration.writeManifest(context,snapshotDb,w);
            }
            w.name("counts").beginObject();
            Iterator<String> countKeys=snap.counts().keys();
            while(countKeys.hasNext()){
                String k=countKeys.next();
                w.name(k).value(snap.counts().getLong(k));
            }
            w.endObject();
            w.endObject();
            w.flush();
            zip.closeEntry();

            // 2. library.db (DEFLATED, BEST_SPEED)
            FolderMigration.check(progress);
            if(progress!=null)progress.set("正在打包图库数据库");
            zip.putNextEntry(new ZipEntry(DATABASE));
            byte[] buf=new byte[IO_BUFFER_BYTES];
            try(InputStream in=new FileInputStream(snap.file())){
                for(int n;(n=in.read(buf))!=-1;){
                    FolderMigration.check(progress);
                    zip.write(buf,0,n);
                }
            }
            zip.closeEntry();

            // 3. thumbnails/*.webp (STORED)
            if(options.thumbnails&&context!=null){
                FolderMigration.check(progress);
                if(progress!=null)progress.set("正在备份缩略图");
                Set<String> allowed;
                try(SQLiteDatabase snapshotDb=SQLiteDatabase.openDatabase(snap.file().getPath(),null,SQLiteDatabase.OPEN_READONLY)){
                    allowed=thumbnailPrefixes(snapshotDb);
                }
                ThumbnailArchive.write(context,zip,allowed,progress);
            }

            // 4. backup-complete (STORED, 0 bytes sentinel)
            FolderMigration.check(progress);
            ZipEntry sentinel=new ZipEntry(COMPLETE);
            sentinel.setMethod(ZipEntry.STORED);
            sentinel.setSize(0);
            sentinel.setCompressedSize(0);
            sentinel.setCrc(0);
            zip.putNextEntry(sentinel);
            zip.closeEntry();
        }
    }

    private static void backfillMediaHashes(SQLiteDatabase db,TaskUi.Progress progress)throws Exception{
        if(db.isReadOnly()||db.inTransaction()||!hasColumn(db,"media","hash"))return;
        boolean needAny;
        try(Cursor c=db.rawQuery("SELECT EXISTS(SELECT 1 FROM media WHERE deleted=0 AND (hash IS NULL OR length(hash)<>64) LIMIT 1)",null)){
            needAny=c.moveToFirst()&&c.getInt(0)!=0;
        }
        if(!needAny)return;
        Set<String> tables=tableDdls(db).keySet();
        String missingWhere="deleted=0 AND (hash IS NULL OR length(hash)<>64)";
        if(tables.contains("duplicate_checks")){
            FolderMigration.check(progress);
            String sub="SELECT d.hash FROM duplicate_checks d WHERE d.media_id=media.id"
                    +" AND d.uri=media.uri AND d.indexed_size=COALESCE(media.size,0) AND d.modified=COALESCE(media.date_modified,0)"
                    +" AND length(d.hash)=64 AND d.hash NOT GLOB '*[^0-9a-f]*' LIMIT 1";
            runBackfillUpdate(db,"UPDATE media SET hash=("+sub+") WHERE "+missingWhere+" AND EXISTS("+sub+")");
        }
        if(tables.contains(ImageSearchArchive.TABLE)){
            FolderMigration.check(progress);
            String match=ImageSearchIndex.MATCH.replace("m.","media.");
            String sub="SELECT e.digest FROM "+ImageSearchArchive.TABLE+" e WHERE e.media_id=media.id"
                    +" AND (("+match+") OR e.uri='"+ImageSearchIndex.PENDING+"')"
                    +" AND length(e.digest)=64 AND e.digest NOT GLOB '*[^0-9a-f]*' LIMIT 1";
            runBackfillUpdate(db,"UPDATE media SET hash=("+sub+") WHERE "+missingWhere+" AND EXISTS("+sub+")");
        }
        for(AssistEngine engine:AssistEngine.values()){
            if(!tables.contains(engine.table))continue;
            FolderMigration.check(progress);
            String rev=AssistStore.revision(engine).replace("m.","media.");
            String sub="SELECT w.digest FROM "+engine.table+" w WHERE w.media_id=media.id"
                    +" AND (("+rev+") OR w.uri='"+ModelRecommendationArchive.PENDING+"')"
                    +" AND length(w.digest)=64 AND w.digest NOT GLOB '*[^0-9a-f]*' LIMIT 1";
            runBackfillUpdate(db,"UPDATE media SET hash=("+sub+") WHERE "+missingWhere+" AND EXISTS("+sub+")");
        }
    }

    private static void runBackfillUpdate(SQLiteDatabase db,String sql){
        db.beginTransactionNonExclusive();
        try{
            db.execSQL(sql);
            db.setTransactionSuccessful();
        }finally{
            db.endTransaction();
        }
    }

    private static void precomputeMissingHashes(SQLiteDatabase db,Context context,TaskUi.Progress progress)throws Exception{
        if(db.isReadOnly()||!hasColumn(db,"media","hash"))return;
        List<Object[]> missing=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT id,uri,path,size FROM media WHERE deleted=0 AND offline=0 AND (hash IS NULL OR length(hash)<>64)",null)){
            while(c.moveToNext()){
                missing.add(new Object[]{c.getLong(0),c.getString(1),c.getString(2),c.getLong(3)});
            }
        }
        if(missing.isEmpty())return;
        if(missing.size()==1){
            FolderMigration.check(progress);
            Object[] row=missing.get(0);
            String digest=computeSingleHash(context,(String)row[1],(String)row[2],(Long)row[3],progress,new byte[131072]);
            if(digest!=null)flushComputedHashes(db,Collections.singletonList(new Object[]{row[0],digest}));
            return;
        }
        int threads=Math.max(2,Math.min(4,Math.min(missing.size(),Runtime.getRuntime().availableProcessors())));
        AtomicInteger seq=new AtomicInteger(1);
        ExecutorService pool=Executors.newFixedThreadPool(threads,runnable->{
            Thread t=new Thread(runnable,"backup-prehash-"+seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
        ThreadLocal<byte[]> buffers=ThreadLocal.withInitial(()->new byte[131072]);
        AtomicInteger done=new AtomicInteger();
        int total=missing.size();
        List<Future<Object[]>> futures=new ArrayList<>(total);
        try{
            for(Object[] row:missing){
                futures.add(pool.submit(()->{
                    FolderMigration.check(progress);
                    long id=(Long)row[0];
                    String digest=computeSingleHash(context,(String)row[1],(String)row[2],(Long)row[3],progress,buffers.get());
                    int n=done.incrementAndGet();
                    if(progress!=null&&n%50==0)progress.set("正在校验媒体指纹 · "+n+" / "+total);
                    return digest!=null?new Object[]{id,digest}:null;
                }));
            }
            List<Object[]> batch=new ArrayList<>(256);
            try{
                for(Future<Object[]> f:futures){
                    FolderMigration.check(progress);
                    Object[] res=f.get();
                    if(res!=null){
                        batch.add(res);
                        if(batch.size()>=256){
                            flushComputedHashes(db,batch);
                            batch.clear();
                        }
                    }
                }
                if(!batch.isEmpty()){
                    flushComputedHashes(db,batch);
                    batch.clear();
                }
            }catch(android.database.sqlite.SQLiteReadOnlyDatabaseException ignored){
            }catch(ExecutionException ex){
                if(ex.getCause() instanceof Exception)throw (Exception)ex.getCause();
                throw new RuntimeException(ex.getCause());
            }
        }finally{
            pool.shutdownNow();
            buffers.remove();
        }
    }

    private static String computeSingleHash(Context context,String uriStr,String path,long bytes,
            TaskUi.Progress progress,byte[] buf)throws Exception{
        try{
            File file=path==null||path.isEmpty()?null:new File(path);
            if(file!=null&&file.isFile())return BackupMedia.verifyFile(file,bytes,progress,buf);
            if(uriStr==null||uriStr.isEmpty())return null;
            return StorageAccess.hash(context,Uri.parse(uriStr),()->Thread.currentThread().isInterrupted()||(progress!=null&&progress.cancelled),buf);
        }catch(IOException|SecurityException unavailable){
            FolderMigration.check(progress);
            return null;
        }
    }

    private static void flushComputedHashes(SQLiteDatabase db,List<Object[]> batch){
        if(batch.isEmpty()||db.isReadOnly())return;
        db.beginTransactionNonExclusive();
        try(SQLiteStatement upd=db.compileStatement("UPDATE media SET hash=? WHERE id=?")){
            for(Object[] res:batch){
                upd.bindString(1,(String)res[1]);
                upd.bindLong(2,(Long)res[0]);
                upd.executeUpdateDelete();
            }
            db.setTransactionSuccessful();
        }finally{
            db.endTransaction();
        }
    }

    private static void readOrganization(SQLiteDatabase db,Set<Long> unsupportedIds,JSONObject out)throws JSONException{
        try(Cursor q=db.rawQuery("SELECT key,value FROM library_settings WHERE "+ORGANIZATION,null)){
            while(q.moveToNext()){
                String key=q.getString(0),value=q.getString(1);
                if(value==null&&(ImageScope.STACK_KEY.equals(key)||ImageScope.SEARCH_KEY.equals(key)))
                    value=ImageScopeArchive.INVALID;
                if(retiredModelSetting(key))continue;
                if((!key.startsWith("ratingCover:")&&!key.startsWith("modelCover:"))||!unsupportedReference(unsupportedIds,value))out.put(key,value);
            }
        }
    }

    private static boolean retiredModelSetting(String key){
        return (key.startsWith("modelPin:")||key.startsWith("modelCover:"))
                &&AssistEngine.byId(key.substring(key.indexOf(':')+1))==null;
    }

    private static boolean includePreference(String group,String key){
        // The selected engine has its own normalized field in the manifest.
        return !key.startsWith("asked")
                &&!("assist".equals(group)&&"model".equals(key))
                &&!("display".equals(group)&&("language".equals(key)||ThemeSpec.deviceOnly(key)));
    }

    private static JSONObject preferences(Context context,String group)throws JSONException{
        JSONObject result=new JSONObject();
        for(var item:context.getSharedPreferences(group,0).getAll().entrySet())
            if(includePreference(group,item.getKey()))result.put(item.getKey(),item.getValue());
        return result;
    }

    private static boolean unsupportedReference(Set<Long> ids,String value){
        try{return ids.contains(Long.parseLong(value));}catch(NumberFormatException ignored){return false;}
    }

    private static Set<String> thumbnailPrefixes(SQLiteDatabase db)throws Exception{
        Set<String> hashes=new HashSet<>();
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        try(Cursor rows=db.rawQuery("SELECT uri FROM media WHERE deleted=0",null)){
            while(rows.moveToNext()){
                String uri=rows.getString(0);
                if(uri!=null)hashes.add(ThumbnailArchive.sha256Hex(sha,uri));
            }
        }
        return hashes;
    }

    private static boolean includeBackupRow(String table,Cursor row,Set<Long> ids){
        if("file_journal".equals(table)&&!Arrays.asList("COPY","MOVE","RENAME","TRASH","RESTORE","PURGE").contains(row.getString(row.getColumnIndexOrThrow("operation"))))return false;
        if(ids.isEmpty())return true;
        int media=row.getColumnIndex("media_id");
        if(media>=0&&ids.contains(row.getLong(media)))return false;
        if("media".equals(table))return !ids.contains(row.getLong(row.getColumnIndexOrThrow("id")));
        if(!"edit_history".equals(table))return true;
        try{
            JSONObject history=new JSONObject(row.getString(row.getColumnIndexOrThrow("payload")));
            if(history.has("id"))return !ids.contains(history.getLong("id"));
            JSONArray added=history.optJSONArray("added");
            if(added==null)return false;
            for(int i=0;i<added.length();i++)if(ids.contains(added.getLong(i)))return false;
            return true;
        }catch(JSONException invalid){return false;}
    }

    public static JSONObject inspect(Context context,Uri uri)throws Exception{
        return inspect(context,uri,true,null);
    }
    static JSONObject inspect(Context context,Uri uri,boolean modelRecommendations)throws Exception{
        return inspect(context,uri,modelRecommendations,null);
    }

    static JSONObject inspect(Context context,Uri uri,boolean modelRecommendations,TaskUi.Progress progress)throws Exception{
        File directory=new File(context.getCacheDir(),"restore-staging");
        directory.mkdirs();
        File target=new File(directory,shortId()+".db");
        ThumbnailArchive.Staging thumbs=new ThumbnailArchive.Staging(target);
        SQLiteDatabase staged=null;
        try{
            JSONObject summary=new JSONObject().put("stage",target.getCanonicalPath());
            boolean foundManifest=false,foundDb=false,complete=false;
            boolean validFormat=false,thumbFlag=false,modelFlag=false,indexFlag=false;
            int version=0,schema=0;
            long createdAt=0L;
            List<String[]> migrationRows=Collections.emptyList();
            byte[] ioBuf=new byte[IO_BUFFER_BYTES];

            // Phase 1: stream ZIP entries directly to disk (zero JSON table parsing).
            try(InputStream rawIn=context.getContentResolver().openInputStream(uri)){
                if(rawIn==null)throw new IOException("无法打开备份文件");
                try(ZipInputStream z=new ZipInputStream(new BufferedInputStream(rawIn,IO_BUFFER_BYTES))){
                    ZipEntry e;
                    while((e=z.getNextEntry())!=null){
                        FolderMigration.check(progress);
                        if(complete)throw new IOException("备份结束标记之后包含多余文件");
                        String name=e.getName();
                        if(COMPLETE.equals(name)){
                            if(z.read()!=-1)throw new IOException("备份结束标记无效");
                            complete=true;
                            continue;
                        }
                        if(MANIFEST.equals(name)){
                            if(foundManifest)throw new IOException("备份包含未知或重复的文件");
                            foundManifest=true;
                            String manifestText=readBoundedUtf8(z,MAX_MANIFEST_BYTES,progress);
                            Set<String> header=new HashSet<>();
                            try(JsonReader r=new JsonReader(new StringReader(manifestText))){
                                r.beginObject();
                                while(r.hasNext()){
                                    String key=r.nextName();
                                    if(!header.add(key))throw new IOException("备份包含重复的字段");
                                    if("format".equals(key))validFormat="AnimeShelf".equals(r.nextString());
                                    else if("version".equals(key))version=r.nextInt();
                                    else if("schema".equals(key))schema=r.nextInt();
                                    else if("createdAt".equals(key))createdAt=r.nextLong();
                                    else if("hasThumbnails".equals(key))thumbFlag=r.nextBoolean();
                                    else if(ModelRecommendationArchive.FLAG.equals(key))modelFlag=r.nextBoolean();
                                    else if(ImageSearchArchive.FLAG.equals(key))indexFlag=r.nextBoolean();
                                    else if("recommendationSort".equals(key))summary.put(key,r.nextInt());
                                    else if("recommendationModel".equals(key))summary.put(key,r.nextString());
                                    else if("migration".equals(key))migrationRows=FolderMigration.readManifestEntries(r);
                                    else if("savedQueries".equals(key)||"organization".equals(key)||"display".equals(key)||"viewer".equals(key)||"assistPreferences".equals(key)){
                                        String settings=r.nextString();
                                        if("savedQueries".equals(key)&&new JSONObject(settings).getInt("version")!=1)throw new IOException("不支持的查询备份");
                                        new JSONObject(settings);
                                        summary.put(key,settings);
                                    }else r.skipValue();
                                }
                                r.endObject();
                            }
                            continue;
                        }
                        if(DATABASE.equals(name)){
                            if(foundDb)throw new IOException("备份包含未知或重复的文件");
                            foundDb=true;
                            long totalBytes=0L;
                            try(OutputStream out=new FileOutputStream(target)){
                                for(int n;(n=z.read(ioBuf))!=-1;){
                                    FolderMigration.check(progress);
                                    totalBytes+=n;
                                    if(totalBytes>MAX_DATABASE_BYTES)throw new IOException("备份数据库体积超出限制");
                                    out.write(ioBuf,0,n);
                                }
                            }
                            if(totalBytes<100)throw new IOException("备份数据库已损坏");
                            continue;
                        }
                        if(thumbs.add(z,e,progress))continue;
                        throw new IOException("备份包含未知或重复的文件");
                    }
                }
            }

            if(!foundManifest||!validFormat||version!=ARCHIVE_VERSION||schema<14||schema>AppDatabase.DB_VERSION){
                throw new IOException("备份格式或版本不兼容");
            }
            if(!foundDb||!complete)throw new IOException("图库备份不完整");
            if(!thumbFlag&&thumbs.count>0)throw new IOException("备份的可选数据不完整");
            if(!hasSqliteHeader(target))throw new IOException("备份数据库已损坏");

            // Phase 2: offline SQLite integrity & security gate before touching live DB.
            try{
                staged=SQLiteDatabase.openDatabase(target.getPath(),null,SQLiteDatabase.OPEN_READWRITE);
            }catch(SQLiteException corrupt){
                throw new IOException("备份数据库已损坏",corrupt);
            }
            applyFastPragmas(staged);
            staged.setForeignKeyConstraintsEnabled(true);

            try(Cursor check=staged.rawQuery("PRAGMA quick_check",null)){
                if(!check.moveToFirst()||!"ok".equalsIgnoreCase(check.getString(0))||check.moveToNext()){
                    throw new IOException("备份数据库校验失败，文件可能已损坏");
                }
            }catch(SQLiteException corrupt){
                throw new IOException("备份数据库校验失败，文件可能已损坏",corrupt);
            }

            Set<String> allowedTables=new HashSet<>(Arrays.asList(TABLES));
            Collections.addAll(allowedTables,ASSIST_TABLES);
            Set<String> scoreTables=ModelRecommendationArchive.tables(schema,modelFlag);
            allowedTables.addAll(scoreTables);
            allowedTables.add(ImageSearchArchive.TABLE);
            allowedTables.add("sqlite_sequence");
            allowedTables.add("sqlite_stat1");
            allowedTables.add("android_metadata");

            Set<String> presentTables=new HashSet<>();
            try(Cursor master=staged.rawQuery("SELECT type,name FROM sqlite_master",null)){
                while(master.moveToNext()){
                    String type=master.getString(0),name=master.getString(1);
                    if("trigger".equalsIgnoreCase(type)||"view".equalsIgnoreCase(type)){
                        throw new IOException("备份数据库包含不受支持的对象："+type);
                    }
                    if("table".equalsIgnoreCase(type)){
                        if(!allowedTables.contains(name))throw new IOException("备份包含未知的数据表："+name);
                        presentTables.add(name);
                    }
                }
            }
            for(String table:TABLES){
                if(!presentTables.contains(table)&&!OPTIONAL_TABLES.contains(table))throw new IOException("图库备份不完整");
            }

            // Validate every whitelisted table's column set is a valid subset of the live schema.
            SQLiteDatabase live=AppDatabase.get(context).getReadableDatabase();
            Map<String,String> liveDdls=tableDdls(live);
            for(String table:TABLES){
                if(presentTables.contains(table))validateColumnsSubset(staged,live,table);
            }
            for(String table:ASSIST_TABLES){
                if(presentTables.contains(table)){
                    validateColumnsSubset(staged,live,table);
                }else if(liveDdls.containsKey(table)){
                    staged.execSQL(liveDdls.get(table));
                }
            }

            int modelCount=ModelRecommendationArchive.validateStaged(staged,schema,scoreTables,presentTables,modelRecommendations,progress);
            int indexCount=ImageSearchArchive.validateStaged(staged,indexFlag);

            JSONObject counts=new JSONObject();
            staged.beginTransaction();
            try{
                staged.execSQL("PRAGMA defer_foreign_keys=ON");
                if(presentTables.contains("assist_personal")){
                    PersonalSettings.prepareArchive(staged,schema);
                }
                FolderMigration.writeMigrationSnapshot(staged,migrationRows);
                requireSupportedMediaStates(staged,"media",true);
                staged.execSQL("UPDATE media SET scan_token=0");
                try(Cursor q=staged.rawQuery("PRAGMA foreign_key_check",null)){
                    if(q.moveToFirst())throw new IOException("备份关联数据不完整");
                }
                validateTrees(staged);
                validateStacks(staged,presentTables.contains("media_stacks"),presentTables.contains("media_stack_items"));
                OriginStore.validateArchive(staged,presentTables);
                MergeArchive.validate(staged,presentTables);
                if(presentTables.contains("similar_ignored_groups"))
                    ImageScopeArchive.projectIgnored(staged,"main",progress);
                ImageScopeArchive.rewrite(staged,summary,Collections.emptyMap());
                for(String table:TABLES){
                    if(presentTables.contains(table))counts.put(table,queryCount(staged,table));
                }
                staged.setTransactionSuccessful();
            }finally{
                staged.endTransaction();
            }

            LibrarySchema.install(staged);
            if(thumbs.count>0){
                staged.execSQL("CREATE TABLE archive_thumbnail_sources AS SELECT id,uri,date_modified,size,width,height,hash FROM media");
            }
            TagGroups.migrateLegacy(staged);
            TagColors.migrateGroups(staged);
            TagColors.fillMissing(staged);
            staged.setVersion(AppDatabase.DB_VERSION);

            return summary.put("archiveVersion",version)
                    .put("backupCreatedAt",createdAt)
                    .put("thumbnailCount",thumbs.count)
                    .put("counts",counts)
                    .put("mediaCount",counts.optInt("media"))
                    .put("imageSearchIndexCount",Math.max(0,indexCount))
                    .put("imageSearchIndexIncluded",indexFlag)
                    .put("restoreImageSearchIndex",indexFlag&&indexCount>=0)
                    .put("restoreAssistSettings",true)
                    .put("modelRecommendationCount",modelCount)
                    .put("restoreModelRecommendations",modelRecommendations&&modelFlag);
        }catch(Exception e){
            if(staged!=null&&staged.isOpen())staged.close();
            deleteDbFiles(target);
            ThumbnailArchive.discard(new File(target.getPath()+".thumbs"));
            throw e;
        }finally{
            if(staged!=null&&staged.isOpen())staged.close();
        }
    }

    private static String readBoundedUtf8(InputStream in,int maxBytes,TaskUi.Progress progress)throws Exception{
        ByteArrayOutputStream out=new ByteArrayOutputStream(4096);
        byte[] buf=new byte[8192];
        int total=0;
        for(int n;(n=in.read(buf))!=-1;){
            FolderMigration.check(progress);
            total+=n;
            if(total>maxBytes)throw new IOException("备份清单体积过大");
            out.write(buf,0,n);
        }
        return new String(out.toByteArray(),StandardCharsets.UTF_8);
    }

    private static boolean hasSqliteHeader(File file)throws IOException{
        byte[] header=new byte[SQLITE_HEADER.length];
        try(InputStream in=new FileInputStream(file)){
            int read=0;
            while(read<header.length){
                int n=in.read(header,read,header.length-read);
                if(n<0)return false;
                read+=n;
            }
        }
        return Arrays.equals(header,SQLITE_HEADER);
    }

    private static void validateColumnsSubset(SQLiteDatabase staged,SQLiteDatabase live,String table)throws IOException{
        Set<String> allowed=new HashSet<>(tableColumns(live,"main",table));
        List<String> actual=tableColumns(staged,"main",table);
        if(actual.isEmpty())throw new IOException("备份表结构无效："+table);
        for(String col:actual){
            if(!allowed.contains(col))throw new IOException("备份字段无效："+col);
        }
    }

    private static void validateStacks(SQLiteDatabase db,boolean hasStacks,boolean hasMembers)throws IOException{
        if(hasStacks!=hasMembers)throw new IOException("备份中的版本堆叠不完整");
        if(!hasStacks)return;
        try(Cursor rows=db.rawQuery("SELECT 1 FROM media_stacks s LEFT JOIN media_stack_items si ON si.stack_id=s.id"
                +" LEFT JOIN media m ON m.id=si.media_id GROUP BY s.id HAVING COUNT(m.id)<2"
                +" OR SUM(CASE WHEN si.media_id=s.cover_media_id THEN 1 ELSE 0 END)<>1"
                +" OR SUM(CASE WHEN m.is_video<>0 OR m.deleted<>0 THEN 1 ELSE 0 END)>0 LIMIT 1",null)){
            if(rows.moveToFirst())throw new IOException("备份中的版本堆叠成员不完整");
        }
    }

    static void validateTrees(SQLiteDatabase db)throws Exception{
        for(String table:new String[]{"tags","albums"}){
            Map<Long,Long> parents=new HashMap<>();
            try(Cursor q=db.rawQuery("SELECT id,parent_id FROM "+table,null)){
                while(q.moveToNext())parents.put(q.getLong(0),q.isNull(1)?null:q.getLong(1));
            }
            for(Long id:parents.keySet()){
                Set<Long> seen=new HashSet<>();Long current=id;int depth=0;
                while(current!=null){
                    if(!seen.add(current))throw new IOException("备份中存在循环层级");
                    if(!parents.containsKey(current))throw new IOException("备份中缺少上级节点");
                    current=parents.get(current);if(++depth>1000)throw new IOException("备份层级异常");
                }
            }
        }
    }

    static void discardStage(Context c,JSONObject backup){
        try{
            File directory=new File(c.getCacheDir(),"restore-staging").getCanonicalFile();
            File stage=new File(backup.getString("stage")).getCanonicalFile();
            if(stage.getPath().startsWith(directory.getPath()+File.separator)){
                ThumbnailArchive.discard(new File(stage.getPath()+".thumbs"));
                deleteDbFiles(stage);
            }
        }catch(Exception ignored){}
    }

    private static void requireSupportedMediaStates(SQLiteDatabase db,String table,boolean strict)throws IOException{
        String invalid=strict?"deleted<>0":"deleted NOT IN(0,1)";
        try(Cursor row=db.rawQuery("SELECT 1 FROM "+table+" WHERE "+invalid+" LIMIT 1",null)){
            if(row.moveToFirst())throw new IOException("图库包含不支持的媒体状态，原数据已保留");
        }
    }

    static File stageFile(Context c,JSONObject backup)throws Exception{
        File directory=new File(c.getCacheDir(),"restore-staging").getCanonicalFile();
        File target=new File(backup.getString("stage")).getCanonicalFile();
        if(!target.getPath().startsWith(directory.getPath()+File.separator)||!target.isFile())
            throw new IOException("备份预览已失效，请重新选择");
        return target;
    }

    static JSONObject restoreFromArchive(Context context,Uri selected,boolean migration,TaskUi.Progress progress)throws Exception{
        FolderMigration.check(progress);
        progress.set("正在校验备份数据");
        JSONObject backup=inspect(context,selected,true,progress);
        try{
            FolderMigration.check(progress);
            ScanService.stopForRestore(context);
            synchronized(SidecarManager.LOCK){
                if(migration){
                    progress.set("正在自动查找迁移记录");
                    FolderMigration.applyAuto(context,backup,progress);
                }
                FolderMigration.check(progress);
                progress.set("正在核对媒体文件");
                BackupMedia.resolve(context,backup,progress);
                FolderMigration.check(progress);
                progress.set("正在还原数据库");
                restore(context,backup);
            }
            return backup;
        }finally{discardStage(context,backup);}
    }

    public static void restore(Context c,JSONObject backup)throws Exception{
        File target=stageFile(c,backup);
        synchronized(SidecarManager.LOCK){
            ImageEditStorage.requireNoActiveBatch();
            AppDatabase library=AppDatabase.get(c);
            SQLiteDatabase db=library.getWritableDatabase();
            // A restore replaces file_journal and imports only inert history. Never discard
            // the live recovery record for bytes that may already have moved on disk.
            if(FileOperations.recoverableCount(c)>0)
                throw new IOException("请先在「文件任务」里核对中断的文件操作，再还原图库");
            requireSupportedMediaStates(db,"media",false);
            beforeUpgrade(c,db,db.getVersion());
            db.execSQL("ATTACH DATABASE ? AS restored",new Object[]{target.getAbsolutePath()});
            try{
                requireSupportedMediaStates(db,"restored.media",true);
                boolean hasHidden=tableColumns(db,"restored","media").contains("hidden");
                boolean restoresHidden=hasHidden&&!tableColumns(db,"restored","hidden_records").isEmpty();
                if(hasHidden&&!restoresHidden){
                    try(Cursor rows=db.rawQuery("SELECT 1 FROM restored.media WHERE hidden<>0 LIMIT 1",null)){
                        if(rows.moveToFirst())throw new IOException("备份缺少隐藏图片的恢复记录");
                    }
                }
                validateHiddenRestore(db,restoresHidden);
                long nextEpoch;
                db.beginTransaction();
                try{
                    db.execSQL("PRAGMA defer_foreign_keys=ON");
                    db.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
                    // Derived postings must not follow reused media IDs through a restore.
                    FeatureIndex.discard(db);
                    db.delete("model_tasks",null,null);
                    db.delete("autotag_batch",null,null);
                    db.delete("assist_batch",null,null);
                    if(backup.optBoolean("restoreAssistSettings"))for(String table:ASSIST_TABLES)db.delete(table,null,null);
                    db.delete("metadata_save_runs",null,null);
                    db.delete("sidecar_receipts",null,null);
                    db.delete("similar_image_state",null,null);
                    db.delete("similar_inherited",null,null);
                    db.delete("similar_scope_state",null,null);
                    db.delete("scope_roots",null,null);
                    db.delete("scope_definitions",null,null);
                    db.delete("duplicate_scan_state",null,null);
                    db.delete("album_stats_cache",null,null);
                    db.delete("tag_stats_cache",null,null);
                    db.delete("folder_stats_cache",null,null);
                    db.delete("review_batch",null,null);
                    for(int i=TABLES.length-1;i>=0;i--)db.delete(TABLES[i],null,null);

                    // Single-pass explicit-column projection eliminates redundant full-table UPDATE passes.
                    boolean hasMigration=backup.has("migrationMatched");
                    String offlineExpr=hasMigration?"(CASE WHEN scan_token="+BackupMedia.VERIFIED_TOKEN+" THEN 0 ELSE 1 END)":"1";
                    for(String table:TABLES){
                        if("scan_state".equals(table))continue;
                        List<String> cols=commonColumns(db,"main","restored",table);
                        if(cols.isEmpty())continue;
                        if("media".equals(table)){
                            StringBuilder projected=new StringBuilder();
                            for(int i=0;i<cols.size();i++){
                                if(i>0)projected.append(',');
                                String col=cols.get(i);
                                if("tag_count".equals(col))projected.append('0');
                                else if("scan_token".equals(col))projected.append('0');
                                else if("offline".equals(col))projected.append(restoresHidden
                                        ?"CASE WHEN hidden=1 THEN offline ELSE "+offlineExpr+" END":offlineExpr);
                                else if("uri".equals(col)){
                                    projected.append("CASE WHEN (").append(offlineExpr)
                                            .append(")=1 AND uri LIKE 'content://media/%' THEN 'restored://media/'||id ELSE uri END");
                                }else if("document_parent".equals(col)){
                                    projected.append("CASE WHEN (").append(offlineExpr)
                                            .append(")=1 AND uri LIKE 'content://media/%' THEN NULL ELSE document_parent END");
                                }else{
                                    projected.append(col);
                                }
                            }
                            db.execSQL("INSERT INTO media("+String.join(",",cols)+") SELECT "+projected+" FROM restored.media");
                            // Restore keeps this database open. Repair missing derived keys inside
                            // the import transaction, before rebuilding dependent scopes.
                            AppDatabase.backfillFolderKeys(db);
                        }else if("file_journal".equals(table)){
                            // Keep physical file job history without ever replaying old jobs.
                            StringBuilder projected=new StringBuilder();
                            for(int i=0;i<cols.size();i++){
                                if(i>0)projected.append(',');
                                String col=cols.get(i);
                                if("status".equals(col)){
                                    projected.append("CASE WHEN status IN('COMPLETE','BACKUP_COMPLETE') THEN 'BACKUP_COMPLETE' ELSE 'BACKUP_HISTORY' END");
                                }else{
                                    projected.append(col);
                                }
                            }
                            db.execSQL("INSERT INTO file_journal("+String.join(",",cols)+") SELECT "+projected+" FROM restored.file_journal");
                        }else{
                            String colList=String.join(",",cols);
                            db.execSQL("INSERT INTO "+table+"("+colList+") SELECT "+colList+" FROM restored."+table);
                        }
                    }

                    db.execSQL("UPDATE media SET stack_id=COALESCE((SELECT si.stack_id FROM media_stack_items si WHERE si.media_id=media.id),0)"
                            + " WHERE stack_id>0 OR id IN(SELECT media_id FROM media_stack_items)");
                    com.animeshelf.app.hidden.HiddenStore.install(db);
                    if(backup.optBoolean("restoreAssistSettings")){
                        for(String table:ASSIST_TABLES){
                            List<String> cols=commonColumns(db,"main","restored",table);
                            if(!cols.isEmpty()){
                                String colList=String.join(",",cols);
                                db.execSQL("INSERT INTO "+table+"("+colList+") SELECT "+colList+" FROM restored."+table);
                            }
                        }
                    }

                    db.delete("library_settings",ORGANIZATION,null);
                    if(backup.has("organization")){
                        JSONObject settings=new JSONObject(backup.getString("organization"));
                        Iterator<String> keys=settings.keys();
                        while(keys.hasNext()){
                            String pin=keys.next();
                            if(retiredModelSetting(pin))continue;
                            if(ImageScope.STACK_KEY.equals(pin)||ImageScope.SEARCH_KEY.equals(pin)
                                    ||pin.startsWith("folderPin:")||pin.matches("ratingCover:[0-5]")||pin.matches("ratingPin:[0-5]")
                                    ||pin.startsWith("modelPin:")||pin.startsWith("modelCover:")
                                    ||pin.matches("tagPin:[0-9]+")
                                    ||pin.matches("tagOrder:-?[0-9]+")||pin.equals("folderOrder")||pin.equals(Bookmarks.ORDER)){
                                db.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",new Object[]{pin,settings.getString(pin)});
                            }
                        }
                    }
                    db.delete("library_settings","key='folderRename'",null);
                    db.delete("library_settings","key LIKE 'album_restore/%'",null);
                    db.delete("library_settings","key='origin_progress'",null);

                    if(backup.optBoolean("restoreModelRecommendations"))
                        ModelRecommendationArchive.restore(db);
                    if(backup.optBoolean("restoreImageSearchIndex"))ImageSearchArchive.restore(db);
                    try(Cursor q=db.rawQuery("PRAGMA foreign_key_check",null)){
                        if(q.moveToFirst())throw new IOException("恢复后的数据关联不完整");
                    }
                    db.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
                    TagSearchIndex.bumpRevision(db);
                    LibrarySchema.bumpLibraryRevision(db);
                    LibrarySchema.bumpAlbumDefRevision(db);
                    TagCatalogCache.invalidate();
                    FolderStatsCache.invalidate();
                    AlbumRules.invalidateCache();
                    ShuffleSettings.bindLegacy(library);
                    nextEpoch=library.stageFileEpoch(db);
                    db.setTransactionSuccessful();
                }finally{db.endTransaction();}
                // Still under SidecarManager.LOCK. Rollbacks never publish an uncommitted generation.
                library.publishFileEpoch(nextEpoch);
            }finally{db.execSQL("DETACH DATABASE restored");}

            SearchHistory.restore(c,backup);
            restorePreferences(c,backup,"display");
            restorePreferences(c,backup,"viewer");
            c.getSharedPreferences("folderPositions",0).edit().clear().apply();
            c.getSharedPreferences("browseState",0).edit().clear().apply();
            ShuffleSettings.libraryReplaced(library);
            if(backup.has("assistPreferences"))restorePreferences(c,backup,"assistPreferences","assist");
            if(backup.has("recommendationSort")){
                int sort=backup.optInt("recommendationSort",AssistRank.SORT_CONFIDENCE);
                if(sort>=AssistRank.SORT_CONFIDENCE&&sort<=AssistRank.SORT_COUNT)
                    c.getSharedPreferences("assist",0).edit().putInt("recommendationSort",sort).apply();
            }
            if(backup.has("recommendationModel")){
                AssistEngine model=AssistEngine.byId(backup.optString("recommendationModel"));
                (model!=null?model:AssistEngine.HARUKA).select(c);
            }
            try{backup.put("restoredThumbnailCount",ThumbnailArchive.restore(c,target));}
            catch(IOException cacheError){backup.put("thumbnailWarning","缩略图缓存未全部还原，打开图库时会按需生成。");}
        }
    }

    private static void restorePreferences(Context context,JSONObject backup,String group)throws JSONException{
        restorePreferences(context,backup,group,group);
    }

    private static void restorePreferences(Context context,JSONObject backup,String backupKey,String group)throws JSONException{
        if(!backup.has(backupKey)){
            if("display".equals(group))ThemeSpec.detachImages(context);
            return;
        }
        JSONObject values=new JSONObject(backup.getString(backupKey));
        SharedPreferences preferences=context.getSharedPreferences(group,0);
        SharedPreferences.Editor editor=preferences.edit();
        for(String key:preferences.getAll().keySet())if(!key.startsWith("asked"))editor.remove(key);
        Iterator<String> names=values.keys();
        while(names.hasNext()){
            String key=names.next();
            if(!includePreference(group,key)||key.length()>100)continue;
            Object value=values.get(key);
            // JSON loses the distinction between a small long ID and an int display option.
            if("display".equals(group)&&("tagEditorGroup".equals(key)||ViewerTagSheet.PREF_SELECTED_GROUP.equals(key))){
                if(value instanceof Integer||value instanceof Long)editor.putLong(key,((Number)value).longValue());
            }else if(value instanceof Boolean flag)editor.putBoolean(key,flag);
            else if(value instanceof Double fraction)editor.putFloat(key,fraction.floatValue());
            else if(value instanceof Number number)editor.putInt(key,number.intValue());
            else if(value instanceof String text)editor.putString(key,text);
        }
        // A portable restore must never reattach local artwork, even on the original device.
        if("display".equals(group))ThemeSpec.detachImages(context,editor);
        else editor.apply();
    }

    private static String shortId(){
        return Long.toHexString(UUID.randomUUID().getMostSignificantBits());
    }

    private static File createBackupStagingFile(Context context)throws IOException{
        if(context!=null){
            File dir=new File(context.getCacheDir(),"bkp");
            dir.mkdirs();
            return new File(dir,shortId()+".db");
        }
        File temp=File.createTempFile("bkp-",".db");
        temp.delete();
        return temp;
    }

    private static void applyFastPragmas(SQLiteDatabase db){
        for(String p:new String[]{"PRAGMA journal_mode=OFF","PRAGMA synchronous=OFF","PRAGMA temp_store=MEMORY","PRAGMA cache_size=-32000"}){
            try(Cursor q=db.rawQuery(p,null)){if(q!=null)q.moveToFirst();}catch(Exception ignored){}
        }
    }

    private static void applySchemaPragmas(SQLiteDatabase db,String schema){
        for(String p:new String[]{"PRAGMA "+schema+".journal_mode=OFF","PRAGMA "+schema+".synchronous=OFF"}){
            try(Cursor q=db.rawQuery(p,null)){if(q!=null)q.moveToFirst();}catch(Exception ignored){}
        }
    }

    private static Map<String,String> tableDdls(SQLiteDatabase db){
        Map<String,String> result=new LinkedHashMap<>();
        try(Cursor c=db.rawQuery("SELECT name,sql FROM sqlite_master WHERE type='table' AND sql IS NOT NULL",null)){
            while(c.moveToNext())result.put(c.getString(0),c.getString(1));
        }
        return result;
    }

    private static List<String> tableColumns(SQLiteDatabase db,String schema,String table){
        List<String> cols=new ArrayList<>();
        try(Cursor c=db.rawQuery("PRAGMA "+schema+".table_info("+table+")",null)){
            while(c.moveToNext())cols.add(c.getString(1));
        }
        return cols;
    }

    private static List<String> commonColumns(SQLiteDatabase db,String destSchema,String srcSchema,String table){
        Set<String> srcCols=new LinkedHashSet<>(tableColumns(db,srcSchema,table));
        if(srcCols.isEmpty())return Collections.emptyList();
        List<String> destCols=tableColumns(db,destSchema,table);
        List<String> common=new ArrayList<>(destCols.size());
        for(String col:destCols){
            if(srcCols.contains(col))common.add(col);
        }
        return common;
    }

    private static boolean hasColumn(SQLiteDatabase db,String table,String column){
        return tableColumns(db,"main",table).contains(column);
    }

    private static long queryCount(SQLiteDatabase db,String tableExpr){
        try(SQLiteStatement stmt=db.compileStatement("SELECT COUNT(*) FROM "+tableExpr)){
            return stmt.simpleQueryForLong();
        }
    }

    private static void deleteDbFiles(File base){
        if(base==null)return;
        for(String suffix:new String[]{"","-journal","-wal","-shm"}){
            new File(base.getPath()+suffix).delete();
        }
    }
}
