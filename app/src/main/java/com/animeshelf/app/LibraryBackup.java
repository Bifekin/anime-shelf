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
        try(FileOutputStream out=new FileOutputStream(file)){write(db,out,c);}
        catch(Exception e){throw new IllegalStateException("升级前备份失败，原数据库保持原状",e);}
    }
    public static void export(Context c,Uri uri)throws Exception{export(c,uri,false);}
    public static void export(Context c,Uri uri,boolean thumbnails)throws Exception{
        SQLiteDatabase db=AppDatabase.get(c).getWritableDatabase();
        try(OutputStream out=c.getContentResolver().openOutputStream(uri,"wt")){
            if(out==null)throw new IOException("无法创建备份");
            db.beginTransactionNonExclusive();
            try{write(db,out,c,thumbnails);db.setTransactionSuccessful();}finally{db.endTransaction();}
        }
    }
    static void write(SQLiteDatabase db,OutputStream output)throws Exception{write(db,output,null);}
    static void write(SQLiteDatabase db,OutputStream output,Context context)throws Exception{write(db,output,context,false);}
    static void write(SQLiteDatabase db,OutputStream output,Context context,boolean thumbnails)throws Exception{
        ZipOutputStream zip=new ZipOutputStream(output);zip.putNextEntry(new ZipEntry("library.json"));
        JsonWriter w=new JsonWriter(new OutputStreamWriter(zip,StandardCharsets.UTF_8));
        w.beginObject().name("format").value("AnimeShelf").name("version").value(1).name("schema").value(db.getVersion())
            .name("createdAt").value(System.currentTimeMillis());
        if(context!=null)w.name("display").value(new JSONObject(context.getSharedPreferences("display",0).getAll()).toString());
        if(context!=null){JSONObject settings=new JSONObject();boolean exists;try(Cursor q=db.rawQuery("SELECT 1 FROM sqlite_master WHERE name='library_settings' AND type='table'",null)){exists=q.moveToFirst();}if(exists)try(Cursor q=db.rawQuery("SELECT key,value FROM library_settings WHERE (key LIKE 'folderPin:%' OR key LIKE 'ratingCover:%')",null)){while(q.moveToNext())settings.put(q.getString(0),q.getString(1));}w.name("organization").value(settings.toString());}
        w.name("tables").beginObject();Set<String> tables=new HashSet<>();
        try(Cursor c=db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'",null)){while(c.moveToNext())tables.add(c.getString(0));}
        for(String table:TABLES){
            if(!tables.contains(table))continue;w.name(table).beginArray();
            try(Cursor rows=db.rawQuery("SELECT * FROM "+table,null)){
                while(rows.moveToNext()){
                    w.beginObject();for(int i=0;i<rows.getColumnCount();i++){
                        w.name(rows.getColumnName(i));switch(rows.getType(i)){
                            case Cursor.FIELD_TYPE_NULL:w.nullValue();break;
                            case Cursor.FIELD_TYPE_INTEGER:w.value(rows.getLong(i));break;
                            case Cursor.FIELD_TYPE_FLOAT:w.value(rows.getDouble(i));break;
                            case Cursor.FIELD_TYPE_BLOB:throw new IOException("备份不支持二进制数据库字段");
                            default:w.value(rows.getString(i));
                        }
                    }w.endObject();
                }
            }w.endArray();
        }w.endObject().endObject();w.flush();zip.closeEntry();if(thumbnails&&context!=null)ThumbnailArchive.write(context,zip);zip.finish();zip.flush();
    }
    public static JSONObject inspect(Context context,Uri uri)throws Exception{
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
            boolean validFormat=false,validVersion=false,found=false;int schema=0;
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
                            else if("version".equals(key))validVersion=r.nextInt()==1;
                            else if("schema".equals(key))schema=r.nextInt();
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
                if(!found||!validFormat||!validVersion||schema<1||schema>AppDatabase.DB_VERSION||!seen.contains("media"))throw new IOException("备份格式或版本不兼容");
                try(Cursor q=staged.rawQuery("PRAGMA foreign_key_check",null)){if(q.moveToFirst())throw new IOException("备份关联数据不完整");}
                validateTrees(staged);
                staged.setTransactionSuccessful();
            }finally{staged.endTransaction();}
            LibrarySchema.install(staged);TagGroups.migrateLegacy(staged);staged.setVersion(AppDatabase.DB_VERSION);
            summary.put("thumbnailCount",ThumbnailArchive.stage(context,uri,target));
            return summary.put("counts",counts).put("mediaCount",counts.optInt("media"));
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
    public static void restore(Context c,JSONObject backup)throws Exception{
        File directory=new File(c.getCacheDir(),"restore-staging").getCanonicalFile();
        File target=new File(backup.getString("stage")).getCanonicalFile();
        if(!target.getPath().startsWith(directory.getPath()+File.separator)||!target.isFile())throw new IOException("备份预览已失效，请重新选择");
        synchronized(SidecarManager.LOCK){
            SQLiteDatabase db=AppDatabase.get(c).getWritableDatabase();beforeUpgrade(c,db,db.getVersion());
            db.execSQL("ATTACH DATABASE ? AS restored",new Object[]{target.getAbsolutePath()});
            try{
                FileJobs.invalidateLibrary(c);
                db.beginTransaction();
                try{
                    db.execSQL("PRAGMA defer_foreign_keys=ON");db.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
                    db.delete("metadata_save_runs",null,null);db.delete("sidecar_receipts",null,null);
                    for(int i=TABLES.length-1;i>=0;i--)db.delete(TABLES[i],null,null);
                    for(String table:TABLES)db.execSQL("INSERT INTO "+table+" SELECT * FROM restored."+table);
                    // A library archive is not proof that old physical file jobs
                    // still own today's paths. Keep their history, never replay it.
                    db.execSQL("UPDATE file_journal SET status=CASE WHEN status IN('COMPLETE','BACKUP_COMPLETE') THEN 'BACKUP_COMPLETE' ELSE 'BACKUP_HISTORY' END");
                    db.delete("scan_state",null,null);db.delete("library_settings","(key LIKE 'folderPin:%' OR key LIKE 'ratingCover:%')",null);if(backup.has("organization")){JSONObject settings=new JSONObject(backup.getString("organization"));Iterator<String> keys=settings.keys();while(keys.hasNext()){String pin=keys.next();if(pin.startsWith("folderPin:")||pin.matches("ratingCover:[0-5]"))db.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",new Object[]{pin,settings.getString(pin)});}}
                    db.delete("library_settings","key='folderRename'",null);
                    db.delete("library_settings","key LIKE 'album_restore/%'",null);
                    db.execSQL("UPDATE media SET offline=1");
                    // Provider row IDs belong to the old device/library. Free
                    // those URIs so scanning must match the recorded identity.
                    db.execSQL("UPDATE media SET uri='restored://media/'||id WHERE uri LIKE 'content://media/%'");
                    try(Cursor q=db.rawQuery("PRAGMA foreign_key_check",null)){if(q.moveToFirst())throw new IOException("恢复后的数据关联不完整");}
                    db.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");db.setTransactionSuccessful();
                }finally{db.endTransaction();}
            }finally{db.execSQL("DETACH DATABASE restored");}
            if(backup.has("display")){
                JSONObject display=new JSONObject(backup.getString("display"));SharedPreferences.Editor editor=c.getSharedPreferences("display",0).edit();
                Iterator<String> names=display.keys();Set<String> allowed=new HashSet<>(Arrays.asList("destinationNested","destinationImagesOnly","tagEditorCurrentLayout","tagEditorAllLayout","tagEditorGroupLayout","theme","sort","columns","fit","advanceRating","slideSeconds","sortAscending","tagSort","tagAscending","tagView","tagColumns","showUntaggedTag","folderSort","folderAscending","albumSort","albumAscending","folderView","albumView","dateGrouping","dateGroupUnit","namePrefixChars"));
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
