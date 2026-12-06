package com.animeshelf.app;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.util.*;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;

/** Streaming archive and isolated SQLite staging keep 100k-record restore off the Java heap. */
public final class LibraryBackup {
    static final String[] TABLES={"folders","media","tags","albums","album_items","media_tags",
        "tag_aliases","tag_groups","tag_group_items","tag_usage","folder_rules",
        "bookmarks","edit_history","file_journal","sidecar_jobs","scan_state","folder_covers","custom_media_order"};
    private static final String[] ASSIST_TABLES={"assist_mapping","assist_personal","assist_rejected","assist_ignore_tags","assist_ignore_features","autotag_excluded"};
    private static final String ORGANIZATION="(key LIKE 'folderPin:%' OR key LIKE 'ratingCover:%' OR key LIKE 'tagPin:%' OR key LIKE 'tagOrder:%' OR key='folderOrder' OR key='bookmarkOrder')";
    private static final String COMPLETE="backup-complete";
    record Options(boolean thumbnails,boolean recommendations,boolean imageIndex) {}
    public static void beforeUpgrade(Context c,SQLiteDatabase db,int version){
        File dir=new File(c.getFilesDir(),"migration-backups");dir.mkdirs();
        File file=new File(dir,"schema-"+version+"-"+System.currentTimeMillis()+".zip");
        try(FileOutputStream out=new FileOutputStream(file)){write(db,out,c,new Options(false,true,true),null,false);}
        catch(Exception e){throw new IllegalStateException("升级前备份失败，原数据库保持原状",e);}
    }
    public static void export(Context c,Uri uri)throws Exception{export(c,uri,false);}
    public static void export(Context c,Uri uri,boolean thumbnails)throws Exception{
        export(c,uri,thumbnails,false);
    }
    static void export(Context c,Uri uri,boolean thumbnails,boolean modelRecommendations)throws Exception{
        export(c,uri,new Options(thumbnails,modelRecommendations,false),null);
    }
    static void export(Context c,Uri uri,Options options,TaskUi.Progress progress)throws Exception{
        synchronized(SidecarManager.LOCK){
            SQLiteDatabase db=AppDatabase.get(c).getWritableDatabase();
            try(OutputStream out=c.getContentResolver().openOutputStream(uri,"wt")){
                if(out==null)throw new IOException("无法创建备份");
                db.beginTransactionNonExclusive();
                try{write(db,out,c,options,progress,true);db.setTransactionSuccessful();}finally{db.endTransaction();}
            }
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
        Set<Long> unsupportedIds=new HashSet<>();
        try(Cursor hidden=db.rawQuery("SELECT id FROM media WHERE deleted<>0",null)){
            while(hidden.moveToNext())unsupportedIds.add(hidden.getLong(0));
        }
        if(hashMissing&&context!=null)precomputeMissingHashes(db,context,progress);
        try(ZipOutputStream zip=new ZipOutputStream(new BufferedOutputStream(output,262144))){
        zip.setLevel(Deflater.BEST_SPEED);
        zip.putNextEntry(new ZipEntry("library.json"));
        JsonWriter w=new JsonWriter(new OutputStreamWriter(zip,StandardCharsets.UTF_8));
        boolean current=db.getVersion()>=AppDatabase.DB_VERSION;
        w.beginObject().name("format").value("AnimeShelf").name("version").value(current?3:2).name("schema").value(db.getVersion())
            .name("createdAt").value(System.currentTimeMillis());
        boolean includeModels=options.recommendations&&ModelRecommendationArchive.hasData(db);
        boolean includeIndex=options.imageIndex&&ImageSearchArchive.available(db);
        if(includeIndex)w.name(ImageSearchArchive.FLAG).value(true);
        if(options.thumbnails)w.name("hasThumbnails").value(true);
        if(includeModels)w.name(ModelRecommendationArchive.FLAG).value(true);
        if(context!=null){
            w.name("display").value(preferences(context,"display").toString());
            w.name("viewer").value(preferences(context,"viewer").toString());
            if(BuildConfig.AUTO_TAG){
                SharedPreferences assistPrefs=context.getSharedPreferences("assist",0);
                w.name("recommendationSort").value(assistPrefs.getInt("recommendationSort",0));
                w.name("recommendationModel").value(AssistEngine.selected(context).id);
                w.name("assistPreferences").value(preferences(context,"assist").toString());
            }
        }
        if(context!=null){JSONObject settings=new JSONObject();boolean exists;try(Cursor q=db.rawQuery("SELECT 1 FROM sqlite_master WHERE name='library_settings' AND type='table'",null)){exists=q.moveToFirst();}if(exists)try(Cursor q=db.rawQuery("SELECT key,value FROM library_settings WHERE "+ORGANIZATION,null)){while(q.moveToNext()){String key=q.getString(0),value=q.getString(1);if(!key.startsWith("ratingCover:")||!unsupportedReference(unsupportedIds,value))settings.put(key,value);}}w.name("organization").value(settings.toString());}
        FolderMigration.writeManifest(context,db,w);
        w.name("tables").beginObject();Set<String> tables=new HashSet<>();
        try(Cursor c=db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'",null)){while(c.moveToNext())tables.add(c.getString(0));}
        List<String> portableTables=new ArrayList<>(Arrays.asList(TABLES));
        Collections.addAll(portableTables,ASSIST_TABLES);
        byte[] buffer=new byte[128*1024];
        int checked=0;
        for(String table:portableTables){
            FolderMigration.check(progress);
            if(!tables.contains(table))continue;w.name(table).beginArray();
            boolean media="media".equals(table);
            try(Cursor rows=db.rawQuery(media&&current?mediaSnapshot(tables):"SELECT * FROM "+table,null)){
                while(rows.moveToNext()){
                    FolderMigration.check(progress);
                    if(!includeBackupRow(table,rows,unsupportedIds))continue;
                    if("media".equals(table)&&progress!=null&&++checked%100==0)progress.set("正在整理图库记录 · "+checked+" 项");
                    w.beginObject();for(int i=0;i<rows.getColumnCount();i++){
                        String column=rows.getColumnName(i);
                        if("backup_proof".equals(column))continue;
                        w.name(column);
                        if(media&&current&&"hash".equals(column)){
                            w.value(BackupMedia.proof(hashMissing?context:null,rows,progress,buffer));continue;
                        }
                        if("cover_media_id".equals(column)&&unsupportedIds.contains(rows.getLong(i))){w.value(0);continue;}
                        switch(rows.getType(i)){
                            case Cursor.FIELD_TYPE_NULL:w.nullValue();break;
                            case Cursor.FIELD_TYPE_INTEGER:w.value(rows.getLong(i));break;
                            case Cursor.FIELD_TYPE_FLOAT:w.value(rows.getDouble(i));break;
                            case Cursor.FIELD_TYPE_BLOB:throw new IOException("备份不支持二进制数据库字段");
                            default:w.value(rows.getString(i));
                        }
                    }w.endObject();
                }
            }w.endArray();
        }
        w.endObject();
        if(includeModels)ModelRecommendationArchive.write(db,w,progress);
        w.endObject();w.flush();zip.closeEntry();
        if(includeIndex){
            if(progress!=null)progress.set("正在备份以图搜图索引");
            ImageSearchArchive.write(db,zip,progress);
        }
        if(options.thumbnails&&context!=null){
            if(progress!=null)progress.set("正在备份缩略图");
            ThumbnailArchive.write(context,zip,thumbnailPrefixes(db),db,progress);
        }
        FolderMigration.check(progress);
        if(current){zip.putNextEntry(new ZipEntry(COMPLETE));zip.closeEntry();}
        }
    }
    private static void precomputeMissingHashes(SQLiteDatabase db,Context context,TaskUi.Progress progress)throws Exception{
        List<Object[]> missing=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT id,uri,path,size FROM media WHERE deleted=0 AND offline=0 AND (hash IS NULL OR length(hash)<>64)",null)){
            while(c.moveToNext()){
                missing.add(new Object[]{c.getLong(0),c.getString(1),c.getString(2),c.getLong(3)});
            }
        }
        if(missing.size()<8||db.isReadOnly())return;
        int threads=Math.max(2,Math.min(4,Runtime.getRuntime().availableProcessors()));
        ExecutorService pool=Executors.newFixedThreadPool(threads);
        java.util.concurrent.atomic.AtomicInteger done=new java.util.concurrent.atomic.AtomicInteger();
        int total=missing.size();
        List<Future<Object[]>> futures=new ArrayList<>(total);
        try{
            for(Object[] row:missing){
                futures.add(pool.submit(()->{
                    FolderMigration.check(progress);
                    byte[] buf=new byte[131072];
                    long id=(Long)row[0];
                    String uriStr=(String)row[1];
                    String path=(String)row[2];
                    long bytes=(Long)row[3];
                    String digest=null;
                    try{
                        File file=path==null||path.isEmpty()?null:new File(path);
                        if(file!=null&&file.isFile())digest=BackupMedia.verifyFile(file,bytes,progress,buf);
                        else digest=StorageAccess.hash(context,Uri.parse(uriStr),()->Thread.currentThread().isInterrupted()||(progress!=null&&progress.cancelled),buf);
                    }catch(IOException|SecurityException ignored){}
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
            }catch(android.database.sqlite.SQLiteReadOnlyDatabaseException ignored){}catch(ExecutionException ex){
                if(ex.getCause() instanceof Exception)throw (Exception)ex.getCause();
                throw new RuntimeException(ex.getCause());
            }
        }finally{
            pool.shutdownNow();
        }
    }
    private static void flushComputedHashes(SQLiteDatabase db,List<Object[]> batch){
        if(batch.isEmpty()||db.isReadOnly())return;
        db.beginTransactionNonExclusive();
        try(android.database.sqlite.SQLiteStatement upd=db.compileStatement("UPDATE media SET hash=? WHERE id=?")){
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
    private static JSONObject preferences(Context context,String group)throws JSONException{
        JSONObject result=new JSONObject();
        for(var item:context.getSharedPreferences(group,0).getAll().entrySet())
            if(!item.getKey().startsWith("asked"))result.put(item.getKey(),item.getValue());
        return result;
    }
    private static String mediaSnapshot(Set<String> tables){
        StringJoiner proofs=new StringJoiner(",","SELECT m.*,COALESCE(",") AS backup_proof FROM media m");
        proofs.add("m.hash");
        if(tables.contains("duplicate_checks"))proofs.add("(SELECT d.hash FROM duplicate_checks d WHERE d.media_id=m.id"
                +" AND d.uri=m.uri AND d.indexed_size=COALESCE(m.size,0) AND d.modified=COALESCE(m.date_modified,0))");
        if(tables.contains("image_search_features"))proofs.add("(SELECT e.digest FROM image_search_features e WHERE e.media_id=m.id"
                +" AND ("+ImageSearchIndex.MATCH+" OR e.uri='"+ImageSearchIndex.PENDING+"'))");
        for(AssistEngine engine:AssistEngine.values())if(tables.contains(engine.table))proofs.add("(SELECT w.digest FROM "+engine.table
                +" w WHERE w.media_id=m.id AND (("+AssistStore.revision(engine)+") OR w.uri='"+ModelRecommendationArchive.PENDING+"'))");
        return proofs.add("NULL").toString();
    }
    private static boolean unsupportedReference(Set<Long> ids,String value){
        try{return ids.contains(Long.parseLong(value));}catch(NumberFormatException ignored){return false;}
    }
    private static Set<String> thumbnailPrefixes(SQLiteDatabase db)throws Exception{
        Set<String> hashes=new HashSet<>();
        try(Cursor rows=db.rawQuery("SELECT uri FROM media WHERE deleted=0",null)){
            while(rows.moveToNext())hashes.add(StorageAccess.hash(rows.getString(0).getBytes(StandardCharsets.UTF_8)));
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
        File directory=new File(context.getCacheDir(),"restore-staging");directory.mkdirs();
        File target=new File(directory,UUID.randomUUID()+".db");
        SQLiteDatabase live=AppDatabase.get(context).getReadableDatabase();
        SQLiteDatabase staged=SQLiteDatabase.openOrCreateDatabase(target,null);
        for(String p:new String[]{"PRAGMA journal_mode=OFF","PRAGMA synchronous=OFF","PRAGMA temp_store=MEMORY","PRAGMA cache_size=-32000"}){
            try(Cursor q=staged.rawQuery(p,null)){if(q!=null)q.moveToFirst();}catch(Exception ignored){}
        }
        Set<String> allowed=new HashSet<>(Arrays.asList(TABLES));Map<String,Set<String>> columns=new HashMap<>();
        try{
            List<String> portableTables=new ArrayList<>(Arrays.asList(TABLES));
            if(BuildConfig.AUTO_TAG)Collections.addAll(portableTables,ASSIST_TABLES);
            staged.setForeignKeyConstraintsEnabled(true);
            for(String table:portableTables){
                try(Cursor q=live.rawQuery("SELECT sql FROM sqlite_master WHERE name=?",new String[]{table})){if(q.moveToFirst())staged.execSQL(q.getString(0));}
                Set<String> names=new HashSet<>();try(Cursor q=live.rawQuery("PRAGMA table_info("+table+")",null)){while(q.moveToNext())names.add(q.getString(1));}columns.put(table,names);
            }
            staged.beginTransaction();
            JSONObject summary=new JSONObject().put("stage",target.getCanonicalPath()),counts=new JSONObject();Set<String> seen=new HashSet<>();
            boolean validFormat=false,found=false,modelFlag=false,modelPayload=false,indexFlag=false,indexPayload=false,thumbFlag=false,complete=false;
            int schema=0,version=0,modelCount=0,indexCount=0;
            ThumbnailArchive.Staging thumbs=new ThumbnailArchive.Staging(target);
            try{
                staged.execSQL("PRAGMA defer_foreign_keys=ON");
                try(InputStream in=context.getContentResolver().openInputStream(uri);ZipInputStream z=new ZipInputStream(new BufferedInputStream(in,262144))){
                    ZipEntry e;while((e=z.getNextEntry())!=null){
                        FolderMigration.check(progress);
                        if(complete)throw new IOException("备份结束标记之后包含多余文件");
                        if(COMPLETE.equals(e.getName())){
                            if(z.read()!=-1)throw new IOException("备份结束标记无效");
                            complete=true;continue;
                        }
                        if(ImageSearchArchive.ENTRY.equals(e.getName())){
                            if(!found||indexPayload)throw new IOException("以图搜图索引条目无效");
                            indexPayload=true;
                            indexCount=ImageSearchArchive.read(staged,z,progress);
                            continue;
                        }
                        if(thumbs.add(z,e,progress))continue;
                        if(!"library.json".equals(e.getName())||found)throw new IOException("备份包含未知或重复的文件");
                        found=true;
                        Set<String> header=new HashSet<>();
                        JsonReader r=new JsonReader(new InputStreamReader(z,StandardCharsets.UTF_8));
                        r.beginObject();
                        while(r.hasNext()){
                            String key=r.nextName();
                            if(!header.add(key))throw new IOException("备份包含重复的字段");
                            if("format".equals(key))validFormat="AnimeShelf".equals(r.nextString());
                            else if("version".equals(key)){version=r.nextInt();if(version!=2&&version!=3)throw new IOException("备份格式不支持，请选择兼容的备份");}
                            else if("schema".equals(key))schema=r.nextInt();
                            else if("hasThumbnails".equals(key))thumbFlag=r.nextBoolean();
                            else if(ImageSearchArchive.FLAG.equals(key))indexFlag=r.nextBoolean();
                            else if("recommendationSort".equals(key))summary.put(key,r.nextInt());
                            else if("recommendationModel".equals(key))summary.put(key,r.nextString());
                            else if(ModelRecommendationArchive.FLAG.equals(key))modelFlag=r.nextBoolean();
                            else if(ModelRecommendationArchive.PAYLOAD.equals(key)){
                                if(modelPayload)throw new IOException("备份包含重复的模型推荐标签数据");
                                modelPayload=true;
                                if(BuildConfig.AUTO_TAG&&modelRecommendations)modelCount=ModelRecommendationArchive.read(staged,r,progress);
                                else r.skipValue();
                            }
                            else if("migration".equals(key))FolderMigration.readManifest(r,staged);
                            else if("organization".equals(key)){String settings=r.nextString();new JSONObject(settings);summary.put("organization",settings);}
                            else if("display".equals(key)||"viewer".equals(key)||"assistPreferences".equals(key)){String settings=r.nextString();new JSONObject(settings);summary.put(key,settings);}
                            else if("tables".equals(key)){
                                r.beginObject();
                                while(r.hasNext()){
                                    String table=r.nextName();
                                    boolean assist=Arrays.asList(ASSIST_TABLES).contains(table);
                                    if(!(allowed.contains(table)||assist)||!seen.add(table))throw new IOException("备份包含未知或重复的数据表");
                                    if(assist&&!BuildConfig.AUTO_TAG){r.skipValue();continue;}
                                    int count=0;r.beginArray();
                                    Set<String> allowedCols=columns.get(table);
                                    List<String> headerCols=null;
                                    Map<String,Integer> colPos=null;
                                    boolean[] boundCols=null;
                                    Object[] rowVals=null;
                                    android.database.sqlite.SQLiteStatement fastStmt=null;
                                    try{
                                        while(r.hasNext()){
                                            FolderMigration.check(progress);
                                            r.beginObject();
                                            if(headerCols==null){
                                                ContentValues values=new ContentValues();
                                                List<String> cols=new ArrayList<>();
                                                Set<String> fields=new HashSet<>();
                                                while(r.hasNext()){
                                                    String field=r.nextName();if(!allowedCols.contains(field)||!fields.add(field))throw new IOException("备份字段无效："+field);
                                                    cols.add(field);
                                                    readJsonScalar(r,values,field);
                                                }
                                                r.endObject();
                                                staged.insertOrThrow(table,null,values);
                                                if(!cols.isEmpty()){
                                                    headerCols=cols;
                                                    colPos=new HashMap<>(cols.size()*2);
                                                    for(int ci=0;ci<cols.size();ci++)colPos.put(cols.get(ci),ci+1);
                                                    boundCols=new boolean[cols.size()];
                                                    rowVals=new Object[cols.size()];
                                                    fastStmt=staged.compileStatement("INSERT INTO "+table+"("+String.join(",",cols)+") VALUES("+BulkMetadataEdit.marks(cols.size())+")");
                                                }
                                            }else{
                                                fastStmt.clearBindings();
                                                Arrays.fill(boundCols,false);
                                                Arrays.fill(rowVals,null);
                                                int seenCols=0;
                                                ContentValues fallback=null;
                                                Set<String> fallbackFields=null;
                                                while(r.hasNext()){
                                                    String field=r.nextName();
                                                    if(fallback==null){
                                                        Integer idx=colPos.get(field);
                                                        if(idx==null){
                                                            if(!allowedCols.contains(field))throw new IOException("备份字段无效："+field);
                                                            fallback=new ContentValues();
                                                            fallbackFields=new HashSet<>(headerCols.size()*2);
                                                            for(int k=0;k<headerCols.size();k++){
                                                                if(boundCols[k]){
                                                                    String col=headerCols.get(k);
                                                                    fallbackFields.add(col);
                                                                    putScalar(fallback,col,rowVals[k]);
                                                                }
                                                            }
                                                            fallbackFields.add(field);
                                                            readJsonScalar(r,fallback,field);
                                                        }else{
                                                            int slot=idx-1;
                                                            if(boundCols[slot])throw new IOException("备份字段无效："+field);
                                                            boundCols[slot]=true;
                                                            seenCols++;
                                                            JsonToken token=r.peek();
                                                            if(token==JsonToken.NULL){r.nextNull();fastStmt.bindNull(idx);rowVals[slot]=null;}
                                                            else if(token==JsonToken.NUMBER){String n=r.nextString();try{long lv=Long.parseLong(n);fastStmt.bindLong(idx,lv);rowVals[slot]=lv;}catch(NumberFormatException x){double d=Double.parseDouble(n);if(!Double.isFinite(d))throw new IOException("无效数字");fastStmt.bindDouble(idx,d);rowVals[slot]=d;}}
                                                            else if(token==JsonToken.STRING){String sv=r.nextString();fastStmt.bindString(idx,sv);rowVals[slot]=sv;}
                                                            else if(token==JsonToken.BOOLEAN){long bv=r.nextBoolean()?1L:0L;fastStmt.bindLong(idx,bv);rowVals[slot]=bv;}
                                                            else throw new IOException("备份行包含非标量字段");
                                                        }
                                                    }else{
                                                        if(!allowedCols.contains(field)||!fallbackFields.add(field))throw new IOException("备份字段无效："+field);
                                                        readJsonScalar(r,fallback,field);
                                                    }
                                                }
                                                r.endObject();
                                                if(fallback==null&&seenCols==headerCols.size()){
                                                    fastStmt.executeInsert();
                                                }else{
                                                    if(fallback==null){
                                                        fallback=new ContentValues();
                                                        for(int k=0;k<headerCols.size();k++){
                                                            if(boundCols[k])putScalar(fallback,headerCols.get(k),rowVals[k]);
                                                        }
                                                    }
                                                    staged.insertOrThrow(table,null,fallback);
                                                }
                                            }
                                            count++;
                                        }
                                    }finally{if(fastStmt!=null)fastStmt.close();}
                                    r.endArray();counts.put(table,count);
                                }r.endObject();
                            }else r.skipValue();
                        }r.endObject();
                        if(r.peek()!=JsonToken.END_DOCUMENT)throw new IOException("图库备份包含多余数据");
                    }
                }
                if(!found||!validFormat||version==0||(schema<14||schema>AppDatabase.DB_VERSION)||!seen.contains("media"))throw new IOException("备份格式或版本不兼容");
                if(version>=3&&(!complete||!seen.containsAll(Arrays.asList(TABLES))))throw new IOException("图库备份不完整");
                if(modelFlag!=modelPayload)throw new IOException("模型推荐标签备份不完整");
                if(indexFlag!=indexPayload||version>=3&&!thumbFlag&&thumbs.count>0)throw new IOException("备份的可选数据不完整");
                requireSupportedMediaStates(staged,"media",true);
                staged.execSQL("UPDATE media SET scan_token=0");
                if(thumbs.count>0)staged.execSQL("CREATE TABLE archive_thumbnail_sources AS SELECT id,uri,date_modified,size FROM media");
                try(Cursor q=staged.rawQuery("PRAGMA foreign_key_check",null)){if(q.moveToFirst())throw new IOException("备份关联数据不完整");}
                validateTrees(staged);
                staged.setTransactionSuccessful();
            }finally{staged.endTransaction();}
            LibrarySchema.install(staged);TagGroups.migrateLegacy(staged);TagColors.migrateGroups(staged);TagColors.fillMissing(staged);staged.setVersion(AppDatabase.DB_VERSION);
            return summary.put("archiveVersion",version).put("thumbnailCount",thumbs.count)
                    .put("counts",counts).put("mediaCount",counts.optInt("media"))
                    .put("imageSearchIndexCount",Math.max(0,indexCount)).put("imageSearchIndexIncluded",indexPayload)
                    .put("restoreImageSearchIndex",BuildConfig.IMAGE_SEARCH&&indexPayload&&indexCount>=0)
                    .put("restoreAssistSettings",BuildConfig.AUTO_TAG&&
                            (version>=3||Arrays.stream(ASSIST_TABLES).anyMatch(seen::contains)))
                    .put("modelRecommendationCount",modelCount)
                    .put("restoreModelRecommendations",BuildConfig.AUTO_TAG&&modelRecommendations&&modelPayload);
        }catch(Exception e){staged.close();target.delete();ThumbnailArchive.discard(new File(target.getPath()+".thumbs"));throw e;}finally{if(staged.isOpen())staged.close();}
    }
    private static void readJsonScalar(JsonReader r,ContentValues values,String field)throws IOException{
        JsonToken token=r.peek();
        if(token==JsonToken.NULL){r.nextNull();values.putNull(field);}
        else if(token==JsonToken.NUMBER){String n=r.nextString();try{values.put(field,Long.parseLong(n));}catch(NumberFormatException x){double d=Double.parseDouble(n);if(!Double.isFinite(d))throw new IOException("无效数字");values.put(field,d);}}
        else if(token==JsonToken.STRING)values.put(field,r.nextString());
        else if(token==JsonToken.BOOLEAN)values.put(field,r.nextBoolean()?1:0);
        else throw new IOException("备份行包含非标量字段");
    }
    private static void putScalar(ContentValues values,String field,Object value){
        if(value==null)values.putNull(field);
        else if(value instanceof Long)values.put(field,(Long)value);
        else if(value instanceof Double)values.put(field,(Double)value);
        else values.put(field,(String)value);
    }
    static void validateTrees(SQLiteDatabase db)throws Exception{
        for(String table:new String[]{"tags","albums"}){
            Map<Long,Long> parents=new HashMap<>();
            try(Cursor q=db.rawQuery("SELECT id,parent_id FROM "+table,null)){while(q.moveToNext())parents.put(q.getLong(0),q.isNull(1)?null:q.getLong(1));}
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
    static void discardStage(Context c,JSONObject backup){try{File directory=new File(c.getCacheDir(),"restore-staging").getCanonicalFile(),stage=new File(backup.getString("stage")).getCanonicalFile();if(stage.getPath().startsWith(directory.getPath()+File.separator)){ThumbnailArchive.discard(new File(stage.getPath()+".thumbs"));for(String suffix:new String[]{"","-journal","-wal","-shm"})new File(stage.getPath()+suffix).delete();}}catch(Exception ignored){}}
    private static void requireSupportedMediaStates(SQLiteDatabase db,String table,boolean strict)throws IOException{
        String invalid=strict?"deleted<>0":"deleted NOT IN(0,1)";
        try(Cursor row=db.rawQuery("SELECT 1 FROM "+table+" WHERE "+invalid+" LIMIT 1",null)){
            if(row.moveToFirst())throw new IOException("图库包含不支持的媒体状态，原数据已保留");
        }
    }
    static File stageFile(Context c,JSONObject backup)throws Exception{
        File directory=new File(c.getCacheDir(),"restore-staging").getCanonicalFile();
        File target=new File(backup.getString("stage")).getCanonicalFile();
        if(!target.getPath().startsWith(directory.getPath()+File.separator)||!target.isFile())throw new IOException("备份预览已失效，请重新选择");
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
            AppDatabase library=AppDatabase.get(c);
            SQLiteDatabase db=library.getWritableDatabase();
            requireSupportedMediaStates(db,"media",false);
            beforeUpgrade(c,db,db.getVersion());
            db.execSQL("ATTACH DATABASE ? AS restored",new Object[]{target.getAbsolutePath()});
            try{
                requireSupportedMediaStates(db,"restored.media",true);
                FileJobs.invalidateLibrary(c);
                db.beginTransaction();
                try{
                    db.execSQL("PRAGMA defer_foreign_keys=ON");db.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
                    if(BuildConfig.AUTO_TAG){
                        db.delete("model_tasks",null,null);
                        db.delete("autotag_batch",null,null);
                        db.delete("assist_batch",null,null);
                        if(backup.optBoolean("restoreAssistSettings"))for(String table:ASSIST_TABLES)db.delete(table,null,null);
                    }
                    db.delete("metadata_save_runs",null,null);db.delete("sidecar_receipts",null,null);
                    if(BuildConfig.IMAGE_SEARCH)db.delete("similar_image_state",null,null);
                    db.delete("duplicate_scan_state",null,null);
                    db.delete("album_stats_cache",null,null);
                    db.delete("tag_stats_cache",null,null);
                    db.delete("folder_stats_cache",null,null);
                    for(int i=TABLES.length-1;i>=0;i--)db.delete(TABLES[i],null,null);
                    for(String table:TABLES){
                        db.execSQL("INSERT INTO "+table+" SELECT * FROM restored."+table);
                        if("media".equals(table))db.execSQL("UPDATE media SET tag_count=0");
                    }
                    if(backup.optBoolean("restoreAssistSettings"))for(String table:ASSIST_TABLES)db.execSQL("INSERT INTO "+table+" SELECT * FROM restored."+table);
                    // A library archive is not proof that old physical file jobs
                    // still own today's paths. Keep their history, never replay it.
                    db.execSQL("UPDATE file_journal SET status=CASE WHEN status IN('COMPLETE','BACKUP_COMPLETE') THEN 'BACKUP_COMPLETE' ELSE 'BACKUP_HISTORY' END");
                    db.delete("scan_state",null,null);db.delete("library_settings",ORGANIZATION,null);if(backup.has("organization")){JSONObject settings=new JSONObject(backup.getString("organization"));Iterator<String> keys=settings.keys();while(keys.hasNext()){String pin=keys.next();if(pin.startsWith("folderPin:")||pin.matches("ratingCover:[0-5]")||pin.matches("tagPin:[0-9]+")||pin.matches("tagOrder:-?[0-9]+")||pin.equals("folderOrder")||pin.equals(Bookmarks.ORDER))db.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",new Object[]{pin,settings.getString(pin)});}}
                    db.delete("library_settings","key='folderRename'",null);
                    db.delete("library_settings","key LIKE 'album_restore/%'",null);
                    if(backup.has("migrationMatched")){db.execSQL("UPDATE media SET offline=CASE WHEN scan_token="+BackupMedia.VERIFIED_TOKEN+" THEN 0 ELSE 1 END");db.execSQL("UPDATE media SET scan_token=0");}else db.execSQL("UPDATE media SET offline=1");
                    // Provider row IDs belong to the old device/library. Free
                    // those URIs so scanning must match the recorded identity.
                    db.execSQL("UPDATE media SET uri='restored://media/'||id,document_parent=NULL WHERE offline=1 AND uri LIKE 'content://media/%'");
                    if(BuildConfig.AUTO_TAG&&backup.optBoolean("restoreModelRecommendations"))
                        ModelRecommendationArchive.restore(db);
                    if(backup.optBoolean("restoreImageSearchIndex"))ImageSearchArchive.restore(db);
                    try(Cursor q=db.rawQuery("PRAGMA foreign_key_check",null)){if(q.moveToFirst())throw new IOException("恢复后的数据关联不完整");}
                    db.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");TagSearchIndex.bumpRevision(db);LibrarySchema.bumpLibraryRevision(db);LibrarySchema.bumpAlbumDefRevision(db);TagCatalogCache.invalidate();FolderStatsCache.invalidate();AlbumRules.invalidateCache();db.setTransactionSuccessful();
                }finally{db.endTransaction();}
            }finally{db.execSQL("DETACH DATABASE restored");}
            restorePreferences(c,backup,"display");
            restorePreferences(c,backup,"viewer");
            c.getSharedPreferences("folderPositions",0).edit().clear().apply();
            c.getSharedPreferences("browseState",0).edit().clear().apply();
            if(BuildConfig.AUTO_TAG&&backup.has("assistPreferences"))restorePreferences(c,backup,"assistPreferences","assist");
            if(BuildConfig.AUTO_TAG&&backup.has("recommendationSort")){
                int sort=backup.optInt("recommendationSort",AssistRank.SORT_CONFIDENCE);
                if(sort>=AssistRank.SORT_CONFIDENCE&&sort<=AssistRank.SORT_COUNT)
                    c.getSharedPreferences("assist",0).edit().putInt("recommendationSort",sort).apply();
            }
            if(BuildConfig.AUTO_TAG){
                AssistEngine model=AssistEngine.byId(backup.optString("recommendationModel",null));
                if(model!=null)model.select(c);
            }
            try{backup.put("restoredThumbnailCount",ThumbnailArchive.restore(c,target));}
            catch(IOException cacheError){backup.put("thumbnailWarning","缩略图缓存未全部还原，打开图库时会按需生成。");}
        }
    }
    private static void restorePreferences(Context context,JSONObject backup,String group)throws JSONException{
        restorePreferences(context,backup,group,group);
    }
    private static void restorePreferences(Context context,JSONObject backup,String backupKey,String group)throws JSONException{
        if(!backup.has(backupKey))return;
        JSONObject values=new JSONObject(backup.getString(backupKey));
        SharedPreferences preferences=context.getSharedPreferences(group,0);
        SharedPreferences.Editor editor=preferences.edit();
        if(backup.optInt("archiveVersion")>=3)
            for(String key:preferences.getAll().keySet())if(!key.startsWith("asked"))editor.remove(key);
        Iterator<String> names=values.keys();
        while(names.hasNext()){
            String key=names.next();
            if(key.startsWith("asked")||key.length()>100)continue;
            Object value=values.get(key);
            if(value instanceof Boolean flag)editor.putBoolean(key,flag);
            else if(value instanceof Double fraction)editor.putFloat(key,fraction.floatValue());
            else if(value instanceof Number number){
                if("tagEditorGroup".equals(key))editor.putLong(key,number.longValue());
                else editor.putInt(key,number.intValue());
            }else if(value instanceof String text)editor.putString(key,text);
        }
        editor.apply();
    }
}
