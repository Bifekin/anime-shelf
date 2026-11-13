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
import java.util.zip.*;

/** Streaming archive and isolated SQLite staging keep 100k-record restore off the Java heap. */
public final class LibraryBackup {
    static final String[] TABLES={"folders","media","tags","albums","album_items","media_tags",
        "tag_aliases","tag_groups","tag_group_items","tag_usage","folder_rules",
        "bookmarks","edit_history","file_journal","sidecar_jobs","scan_state","folder_covers","custom_media_order"};
    public static void beforeUpgrade(Context c,SQLiteDatabase db,int version){
        File dir=new File(c.getFilesDir(),"migration-backups");dir.mkdirs();
        File file=new File(dir,"schema-"+version+"-"+System.currentTimeMillis()+".zip");
        try(FileOutputStream out=new FileOutputStream(file)){write(db,out,c,false,true);}
        catch(Exception e){throw new IllegalStateException("升级前备份失败，原数据库保持原状",e);}
    }
    public static void export(Context c,Uri uri)throws Exception{export(c,uri,false);}
    public static void export(Context c,Uri uri,boolean thumbnails)throws Exception{
        export(c,uri,thumbnails,false);
    }
    static void export(Context c,Uri uri,boolean thumbnails,boolean modelRecommendations)throws Exception{
        synchronized(SidecarManager.LOCK){
        AppDatabase library=AppDatabase.get(c);
        SQLiteDatabase db=library.getWritableDatabase();
        try(OutputStream out=c.getContentResolver().openOutputStream(uri,"wt")){
            if(out==null)throw new IOException("无法创建备份");
            db.beginTransactionNonExclusive();
            try{write(db,out,c,thumbnails,modelRecommendations);db.setTransactionSuccessful();}finally{db.endTransaction();}
        }
        }
    }
    static void write(SQLiteDatabase db,OutputStream output)throws Exception{write(db,output,null);}
    static void write(SQLiteDatabase db,OutputStream output,Context context)throws Exception{write(db,output,context,false);}
    static void write(SQLiteDatabase db,OutputStream output,Context context,boolean thumbnails)throws Exception{
        write(db,output,context,thumbnails,false);
    }
    static void write(SQLiteDatabase db,OutputStream output,Context context,boolean thumbnails,boolean modelRecommendations)throws Exception{
        Set<Long> unsupportedIds=new HashSet<>();
        try(Cursor hidden=db.rawQuery("SELECT id FROM media WHERE deleted<>0",null)){
            while(hidden.moveToNext())unsupportedIds.add(hidden.getLong(0));
        }
        ZipOutputStream zip=new ZipOutputStream(output);zip.putNextEntry(new ZipEntry("library.json"));
        JsonWriter w=new JsonWriter(new OutputStreamWriter(zip,StandardCharsets.UTF_8));
        w.beginObject().name("format").value("AnimeShelf").name("version").value(2).name("schema").value(db.getVersion())
            .name("createdAt").value(System.currentTimeMillis());
        boolean includeModels=modelRecommendations&&ModelRecommendationArchive.hasData(db);
        if(includeModels)w.name(ModelRecommendationArchive.FLAG).value(true);
        if(context!=null)w.name("display").value(new JSONObject(context.getSharedPreferences("display",0).getAll()).toString());
        if(context!=null){JSONObject settings=new JSONObject();boolean exists;try(Cursor q=db.rawQuery("SELECT 1 FROM sqlite_master WHERE name='library_settings' AND type='table'",null)){exists=q.moveToFirst();}if(exists)try(Cursor q=db.rawQuery("SELECT key,value FROM library_settings WHERE (key LIKE 'folderPin:%' OR key LIKE 'ratingCover:%' OR key LIKE 'tagPin:%' OR key LIKE 'tagOrder:%' OR key='folderOrder')",null)){while(q.moveToNext()){String key=q.getString(0),value=q.getString(1);if(!key.startsWith("ratingCover:")||!unsupportedReference(unsupportedIds,value))settings.put(key,value);}}w.name("organization").value(settings.toString());}
        FolderMigration.writeManifest(context,db,w);
        w.name("tables").beginObject();Set<String> tables=new HashSet<>();
        try(Cursor c=db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'",null)){while(c.moveToNext())tables.add(c.getString(0));}
        for(String table:TABLES){
            if(!tables.contains(table))continue;w.name(table).beginArray();
            try(Cursor rows=db.rawQuery("SELECT * FROM "+table,null)){
                while(rows.moveToNext()){
                    if(!includeBackupRow(table,rows,unsupportedIds))continue;
                    w.beginObject();for(int i=0;i<rows.getColumnCount();i++){
                        String column=rows.getColumnName(i);
                        w.name(column);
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
        if(includeModels)ModelRecommendationArchive.write(db,w);
        w.endObject();w.flush();zip.closeEntry();if(thumbnails&&context!=null)ThumbnailArchive.write(context,zip,thumbnailPrefixes(db),db);zip.finish();zip.flush();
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
        return inspect(context,uri,true);
    }
    static JSONObject inspect(Context context,Uri uri,boolean modelRecommendations)throws Exception{
        File directory=new File(context.getCacheDir(),"restore-staging");directory.mkdirs();
        File target=new File(directory,UUID.randomUUID()+".db");
        SQLiteDatabase live=AppDatabase.get(context).getReadableDatabase();
        SQLiteDatabase staged=SQLiteDatabase.openOrCreateDatabase(target,null);
        Set<String> allowed=new HashSet<>(Arrays.asList(TABLES));Map<String,Set<String>> columns=new HashMap<>();
        try{
            staged.setForeignKeyConstraintsEnabled(true);
            for(String table:TABLES){
                try(Cursor q=live.rawQuery("SELECT sql FROM sqlite_master WHERE name=?",new String[]{table})){if(q.moveToFirst())staged.execSQL(q.getString(0));}
                Set<String> names=new HashSet<>();try(Cursor q=live.rawQuery("PRAGMA table_info("+table+")",null)){while(q.moveToNext())names.add(q.getString(1));}columns.put(table,names);
            }
            staged.beginTransaction();
            JSONObject summary=new JSONObject().put("stage",target.getCanonicalPath()),counts=new JSONObject();Set<String> seen=new HashSet<>();
            boolean validFormat=false,validVersion=false,found=false,modelFlag=false,modelPayload=false;int schema=0,modelCount=0;
            try{
                staged.execSQL("PRAGMA defer_foreign_keys=ON");
                try(InputStream in=context.getContentResolver().openInputStream(uri);ZipInputStream z=new ZipInputStream(in)){
                    ZipEntry e;while((e=z.getNextEntry())!=null)if("library.json".equals(e.getName())){
                        found=true;
                        JsonReader r=new JsonReader(new InputStreamReader(z,StandardCharsets.UTF_8));
                        r.beginObject();
                        while(r.hasNext()){
                            String key=r.nextName();
                            if("format".equals(key))validFormat="AnimeShelf".equals(r.nextString());
                            else if("version".equals(key)){validVersion=r.nextInt()==2;if(!validVersion)throw new IOException("备份格式不支持，请选择新版备份");}
                            else if("schema".equals(key))schema=r.nextInt();
                            else if(ModelRecommendationArchive.FLAG.equals(key))modelFlag=r.nextBoolean();
                            else if(ModelRecommendationArchive.PAYLOAD.equals(key)){
                                if(modelPayload)throw new IOException("备份包含重复的模型推荐标签数据");
                                modelPayload=true;
                                if(BuildConfig.AUTO_TAG&&modelRecommendations)modelCount=ModelRecommendationArchive.read(staged,r);
                                else r.skipValue();
                            }
                            else if("migration".equals(key))FolderMigration.readManifest(r,staged);
                            else if("organization".equals(key)){String settings=r.nextString();new JSONObject(settings);summary.put("organization",settings);}
                            else if("display".equals(key)){String display=r.nextString();new JSONObject(display);summary.put("display",display);}
                            else if("tables".equals(key)){
                                r.beginObject();
                                while(r.hasNext()){
                                    String table=r.nextName();if(!allowed.contains(table)||!seen.add(table))throw new IOException("备份包含未知或重复的数据表");
                                    int count=0;r.beginArray();
                                    while(r.hasNext()){
                                        ContentValues values=new ContentValues();Set<String> fields=new HashSet<>();r.beginObject();
                                        while(r.hasNext()){
                                            String field=r.nextName();if(!columns.get(table).contains(field)||!fields.add(field))throw new IOException("备份字段无效："+field);
                                            JsonToken token=r.peek();
                                            if(token==JsonToken.NULL){r.nextNull();values.putNull(field);}
                                            else if(token==JsonToken.NUMBER){String n=r.nextString();try{values.put(field,Long.parseLong(n));}catch(NumberFormatException x){double d=Double.parseDouble(n);if(!Double.isFinite(d))throw new IOException("无效数字");values.put(field,d);}}
                                            else if(token==JsonToken.STRING)values.put(field,r.nextString());
                                            else if(token==JsonToken.BOOLEAN)values.put(field,r.nextBoolean()?1:0);
                                            else throw new IOException("备份行包含非标量字段");
                                        }
                                        r.endObject();staged.insertOrThrow(table,null,values);count++;
                                    }r.endArray();counts.put(table,count);
                                }r.endObject();
                            }else r.skipValue();
                        }r.endObject();break;
                    }
                }
                if(!found||!validFormat||!validVersion||(schema<14||schema>AppDatabase.DB_VERSION)||!seen.contains("media"))throw new IOException("备份格式或版本不兼容");
                if(modelFlag!=modelPayload)throw new IOException("模型推荐标签备份不完整");
                try(Cursor q=staged.rawQuery("PRAGMA foreign_key_check",null)){if(q.moveToFirst())throw new IOException("备份关联数据不完整");}
                validateTrees(staged);
                staged.setTransactionSuccessful();
            }finally{staged.endTransaction();}
            LibrarySchema.install(staged);TagGroups.migrateLegacy(staged);TagColors.migrateGroups(staged);TagColors.fillMissing(staged);staged.setVersion(AppDatabase.DB_VERSION);
            summary.put("thumbnailCount",ThumbnailArchive.stage(context,uri,target));
            return summary.put("counts",counts).put("mediaCount",counts.optInt("media"))
                    .put("modelRecommendationCount",modelCount)
                    .put("restoreModelRecommendations",BuildConfig.AUTO_TAG&&modelRecommendations&&modelPayload);
        }catch(Exception e){staged.close();target.delete();ThumbnailArchive.discard(new File(target.getPath()+".thumbs"));throw e;}finally{if(staged.isOpen())staged.close();}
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
    private static void requireSupportedMediaStates(SQLiteDatabase db,String table)throws IOException{
        String invalid="restored.media".equals(table)?"deleted<>0":"deleted NOT IN(0,1)";
        try(Cursor row=db.rawQuery("SELECT 1 FROM "+table+" WHERE "+invalid+" LIMIT 1",null)){
            if(row.moveToFirst())throw new IOException("图库包含不支持的媒体状态，原数据已保留");
        }
    }
    public static void restore(Context c,JSONObject backup)throws Exception{
        File directory=new File(c.getCacheDir(),"restore-staging").getCanonicalFile();
        File target=new File(backup.getString("stage")).getCanonicalFile();
        if(!target.getPath().startsWith(directory.getPath()+File.separator)||!target.isFile())throw new IOException("备份预览已失效，请重新选择");
        synchronized(SidecarManager.LOCK){
            AppDatabase library=AppDatabase.get(c);
            SQLiteDatabase db=library.getWritableDatabase();
            requireSupportedMediaStates(db,"media");
            beforeUpgrade(c,db,db.getVersion());
            db.execSQL("ATTACH DATABASE ? AS restored",new Object[]{target.getAbsolutePath()});
            try{
                requireSupportedMediaStates(db,"restored.media");
                FileJobs.invalidateLibrary(c);
                db.beginTransaction();
                try{
                    db.execSQL("PRAGMA defer_foreign_keys=ON");db.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
                    if(BuildConfig.AUTO_TAG)db.delete("model_tasks",null,null);
                    db.delete("metadata_save_runs",null,null);db.delete("sidecar_receipts",null,null);
                    for(int i=TABLES.length-1;i>=0;i--)db.delete(TABLES[i],null,null);
                    for(String table:TABLES)db.execSQL("INSERT INTO "+table+" SELECT * FROM restored."+table);
                    // A library archive is not proof that old physical file jobs
                    // still own today's paths. Keep their history, never replay it.
                    db.execSQL("UPDATE file_journal SET status=CASE WHEN status IN('COMPLETE','BACKUP_COMPLETE') THEN 'BACKUP_COMPLETE' ELSE 'BACKUP_HISTORY' END");
                    db.delete("scan_state",null,null);db.delete("library_settings","(key LIKE 'folderPin:%' OR key LIKE 'ratingCover:%' OR key LIKE 'tagPin:%' OR key LIKE 'tagOrder:%' OR key='folderOrder')",null);if(backup.has("organization")){JSONObject settings=new JSONObject(backup.getString("organization"));Iterator<String> keys=settings.keys();while(keys.hasNext()){String pin=keys.next();if(pin.startsWith("folderPin:")||pin.matches("ratingCover:[0-5]")||pin.matches("tagPin:[0-9]+")||pin.matches("tagOrder:-?[0-9]+")||pin.equals("folderOrder"))db.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",new Object[]{pin,settings.getString(pin)});}}
                    db.delete("library_settings","key='folderRename'",null);
                    db.delete("library_settings","key LIKE 'album_restore/%'",null);
                    if(backup.has("migrationMatched")){db.execSQL("UPDATE media SET offline=CASE WHEN scan_token=-55 THEN 0 ELSE 1 END");db.execSQL("UPDATE media SET scan_token=0");}else db.execSQL("UPDATE media SET offline=1");
                    // Provider row IDs belong to the old device/library. Free
                    // those URIs so scanning must match the recorded identity.
                    db.execSQL("UPDATE media SET uri='restored://media/'||id WHERE uri LIKE 'content://media/%'");
                    if(BuildConfig.AUTO_TAG&&backup.optBoolean("restoreModelRecommendations"))
                        ModelRecommendationArchive.restore(db);
                    try(Cursor q=db.rawQuery("PRAGMA foreign_key_check",null)){if(q.moveToFirst())throw new IOException("恢复后的数据关联不完整");}
                    db.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");db.setTransactionSuccessful();
                }finally{db.endTransaction();}
            }finally{db.execSQL("DETACH DATABASE restored");}
            if(backup.has("display")){
                JSONObject display=new JSONObject(backup.getString("display"));SharedPreferences.Editor editor=c.getSharedPreferences("display",0).edit();
                Iterator<String> names=display.keys();Set<String> allowed=new HashSet<>(Arrays.asList("destinationNested","destinationImagesOnly","tagEditorCurrentLayout","tagEditorAllLayout","tagEditorGroupLayout","theme","sort","columns","fit","advanceRating","slideSeconds","sortAscending","tagSort","tagAscending","tagView","tagColumns","showUntaggedTag","folderSort","folderAscending","albumSort","albumAscending","folderView","folderColumns","albumView","albumColumns","ratingView","ratingColumns","dateGrouping","dateGroupUnit","namePrefixChars"));
                while(names.hasNext()){
                    String key=names.next();if(key.startsWith("asked")||key.length()>100)continue;Object value=display.get(key);
                    if(value instanceof Boolean)editor.putBoolean(key,(Boolean)value);
                    else if(value instanceof Number){if("tagEditorGroup".equals(key))editor.putLong(key,((Number)value).longValue());else editor.putInt(key,((Number)value).intValue());}
                    else if(value instanceof String)editor.putString(key,(String)value);
                }editor.apply();
            }
            ThumbnailArchive.restore(c,target);
        }
    }
}
