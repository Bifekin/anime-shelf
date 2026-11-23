package com.animeshelf.app;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.provider.MediaStore;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** Match physical copies without using the previous device's provider IDs or timestamps. */
final class BackupMedia {
    private static final Pattern DIGEST=Pattern.compile("[0-9a-f]{64}");
    private static final String RESTORED="restored://media/";
    static final int VERIFIED_TOKEN=-55;

    static boolean validDigest(String value) { return value!=null && DIGEST.matcher(value).matches(); }

    static String proof(Context context,Cursor row,TaskUi.Progress progress,byte[] buffer) throws Exception {
        String existing=row.getString(row.getColumnIndexOrThrow("backup_proof"));
        if (validDigest(existing)) return existing;
        if (context==null || row.getInt(row.getColumnIndexOrThrow("offline"))!=0) return null;
        try {
            Uri uri=Uri.parse(row.getString(row.getColumnIndexOrThrow("uri")));
            String path=row.getString(row.getColumnIndexOrThrow("path"));
            File file=path==null || path.isEmpty()?null:new File(path);
            long bytes=row.getLong(row.getColumnIndexOrThrow("size"));
            if (file!=null && file.isFile()) return verifyFile(file,bytes,progress,buffer);
            return StorageAccess.hash(context,uri,()->stopped(progress),buffer);
        } catch (IOException | SecurityException unavailable) {
            FolderMigration.check(progress);
            return null;
        }
    }

    private static boolean stopped(TaskUi.Progress progress) {
        return Thread.currentThread().isInterrupted() || progress!=null && progress.cancelled;
    }

    static String verifyFile(File file,long size,TaskUi.Progress progress,byte[] buffer) throws Exception {
        BasicFileAttributes before=attributes(file);
        if (!before.isRegularFile() || before.size()!=size) return null;
        String digest=FolderMigration.hash(file,progress,buffer);
        FolderMigration.check(progress);
        BasicFileAttributes after=attributes(file);
        if (!before.lastModifiedTime().equals(after.lastModifiedTime()) || before.size()!=after.size()
                || !Objects.equals(before.fileKey(),after.fileKey())) throw new IOException("校验期间文件发生变化："+file.getName());
        return digest;
    }

    private static BasicFileAttributes attributes(File file) throws IOException {
        return Files.readAttributes(file.toPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
    }

    static void bind(SQLiteDatabase db,long id,String name,String volume,String folder,String uri,String path,long modified) {
        ContentValues values=new ContentValues();
        values.put("volume",volume);
        values.put("folder_key",FolderUtils.normalize(folder));
        values.put("relative_path",folder.isEmpty()?"":folder+"/");
        values.put("path",path);
        values.put("uri",uri);
        values.put("date_modified",modified);
        values.putNull("document_parent");
        values.put("sidecar_key",LibrarySchema.key(volume,folder,name));
        values.put("scan_token",VERIFIED_TOKEN);
        db.update("media",values,"id=?",new String[]{Long.toString(id)});
    }

    static void resolve(Context context,JSONObject backup,TaskUi.Progress progress) throws Exception {
        if (backup.optInt("archiveVersion")<3) return;
        File stage=LibraryBackup.stageFile(context,backup);
        try (SQLiteDatabase db=SQLiteDatabase.openDatabase(stage.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
            db.beginTransaction();
            try {
                db.execSQL("CREATE TEMP TABLE old_locations AS SELECT id,volume,folder_key,name,size,hash FROM media");
                db.execSQL("CREATE INDEX old_location_proof ON old_locations(name,size,hash)");
                db.execSQL("CREATE INDEX old_location_slot ON old_locations(volume,folder_key,name,size,hash)");
                db.execSQL("CREATE INDEX IF NOT EXISTS restore_media_slot ON media(volume,folder_key,name,scan_token)");
                db.execSQL("UPDATE media SET uri='"+RESTORED+"'||id,document_parent=NULL WHERE scan_token<>"
                        +VERIFIED_TOKEN+" AND uri NOT LIKE 'offline:migration-proof/%'"
                        +" AND (hash IS NOT NULL OR uri LIKE 'content://media/%')");
                db.execSQL("UPDATE media SET uri='offline:migration-proof/'||id,document_parent=NULL WHERE hash IS NULL AND scan_token=0");
                byte[] buffer=new byte[128*1024];
                MediaScanner scanner=new MediaScanner(context,AppDatabase.get(context));
                exactPaths(context,db,scanner,progress,buffer);
                FolderMigration.check(progress);
                if (scalar(db,"SELECT count(*) FROM media WHERE scan_token=0 AND hash IS NOT NULL AND uri NOT LIKE 'offline:migration-proof/%'")>0) {
                    inventory(context,db,scanner,progress);
                    matchInventory(context,db,progress,buffer);
                }
                Map<String,String> folders=changedFolders(db);
                FolderMigration.rewriteScopes(db,backup,folders);
                FolderMigration.check(progress);
                int count=scalar(db,"SELECT COUNT(*) FROM media WHERE scan_token="+VERIFIED_TOKEN);
                backup.put("migrationMatched",count).put("migrationVerified",count)
                        .put("migrationMissing",scalar(db,"SELECT COUNT(*) FROM media")-count);
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        }
    }

    private static void exactPaths(Context context,SQLiteDatabase db,MediaScanner scanner,TaskUi.Progress progress,byte[] buffer) throws Exception {
        try (Cursor rows=db.rawQuery("SELECT o.id,o.volume,o.folder_key,o.name,o.size,o.hash,m.relative_path FROM old_locations o JOIN media m ON m.id=o.id"
                +" WHERE o.hash IS NOT NULL AND m.scan_token=0 AND m.uri NOT LIKE 'offline:migration-proof/%'"
                +" AND "+uniqueSlot("o")+" ORDER BY o.id",null)) {
            while (rows.moveToNext()) {
                FolderMigration.check(progress);
                String volume=rows.getString(1),folder=rows.getString(2),name=rows.getString(3),digest=rows.getString(5);
                if (volume==null || !volume.matches("(?i)primary|external_primary|[a-f0-9]{4}-[a-f0-9]{4}")
                        || !validDigest(digest) || name.contains("/") || name.contains("\\")) continue;
                if (rows.getString(6)!=null && rows.getString(6).isEmpty()) folder="";
                File root=scanner.storageRoot(volume).getCanonicalFile();
                File directory=new File(root,folder).getCanonicalFile();
                File file=new File(directory,name);
                if ((!directory.equals(root) && !directory.getPath().startsWith(root.getPath()+File.separator))
                        || ScanDirectories.hidden(context,folder)) continue;
                if (!file.getCanonicalFile().getParentFile().equals(directory) || !file.isFile()) continue;
                String actual;
                try { actual=verifyFile(file,rows.getLong(4),progress,buffer); }
                catch (IOException | SecurityException unavailable) { FolderMigration.check(progress); continue; }
                if (!digest.equals(actual) || occupied(db,Uri.fromFile(file).toString())) continue;
                bind(db,rows.getLong(0),name,volume,folder,Uri.fromFile(file).toString(),file.getPath(),file.lastModified());
            }
        }
    }

    private static boolean occupied(SQLiteDatabase db,String uri) {
        try (Cursor row=db.rawQuery("SELECT 1 FROM media WHERE uri=?",new String[]{uri})) { return row.moveToFirst(); }
    }

    private static void inventory(Context context,SQLiteDatabase db,MediaScanner scanner,TaskUi.Progress progress) throws Exception {
        db.execSQL("CREATE TEMP TABLE candidates(uri TEXT PRIMARY KEY,volume TEXT,folder TEXT,name TEXT,bytes INTEGER,mtime INTEGER,path TEXT,digest TEXT,UNIQUE(volume,folder,name))");
        db.execSQL("CREATE INDEX candidate_proof ON candidates(name,bytes,digest)");
        try (SQLiteStatement save=db.compileStatement("INSERT OR IGNORE INTO candidates(uri,volume,folder,name,bytes,mtime,path) SELECT ?,?,?,?,?,?,?"
                +" WHERE EXISTS(SELECT 1 FROM old_locations o JOIN media m ON m.id=o.id"
                +" WHERE o.name=? AND o.size=? AND o.hash IS NOT NULL AND m.scan_token=0 AND m.uri NOT LIKE 'offline:migration-proof/%')"
                +" AND NOT EXISTS(SELECT 1 FROM media WHERE volume=? AND folder_key=? AND name=? AND scan_token="+VERIFIED_TOKEN+")")) {
            for (String volume:MediaStore.getExternalVolumeNames(context)) {
                String storage=MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(volume)?"primary":volume;
                for (boolean video:new boolean[]{false,true}) {
                    if (!MediaScanner.canRead(context,video)) continue;
                    Uri collection=video?MediaStore.Video.Media.getContentUri(volume):MediaStore.Images.Media.getContentUri(volume);
                    try (Cursor rows=context.getContentResolver().query(collection,new String[]{"_id","relative_path","_display_name","_size","date_modified"},null,null,null)) {
                        while (rows!=null && rows.moveToNext()) {
                            FolderMigration.check(progress);
                            String name=rows.getString(2);
                            if (name==null || name.isEmpty()) continue;
                            String folder=rows.getString(1);
                            folder=folder==null||folder.trim().isEmpty()?"":FolderUtils.normalize(folder);
                            if(ScanDirectories.hidden(context,folder))continue;
                            save.bindString(1,ContentUris.withAppendedId(collection,rows.getLong(0)).toString());
                            save.bindString(2,storage);
                            save.bindString(3,folder);
                            save.bindString(4,name);
                            save.bindLong(5,rows.getLong(3));
                            save.bindLong(6,rows.getLong(4)*1000);
                            save.bindString(7,scanner.mediaPath(storage,folder,name));
                            save.bindString(8,name);
                            save.bindLong(9,rows.getLong(3));
                            save.bindString(10,storage);
                            save.bindString(11,FolderUtils.normalize(folder));
                            save.bindString(12,name);
                            save.executeInsert();
                        }
                    } catch (SecurityException unavailable) { FolderMigration.check(progress); }
                }
            }
        }
    }

    private static void matchInventory(Context context,SQLiteDatabase db,TaskUi.Progress progress,byte[] buffer) throws Exception {
        try (Cursor rows=db.rawQuery("SELECT uri,path,bytes FROM candidates",null);
             SQLiteStatement save=db.compileStatement("UPDATE candidates SET digest=? WHERE uri=?")) {
            while (rows.moveToNext()) {
                FolderMigration.check(progress);
                String uri=rows.getString(0);
                File local=new File(rows.getString(1));
                String digest;
                try {
                    digest=local.isFile()?verifyFile(local,rows.getLong(2),progress,buffer)
                            :StorageAccess.hash(context,Uri.parse(uri),()->stopped(progress),buffer);
                } catch (IOException | SecurityException unavailable) { FolderMigration.check(progress); continue; }
                if (digest==null) continue;
                save.bindString(1,digest);
                save.bindString(2,uri);
                save.executeUpdateDelete();
            }
        }
        matchCandidates(db,progress,true);
        matchCandidates(db,progress,false);
    }

    private static void matchCandidates(SQLiteDatabase db,TaskUi.Progress progress,boolean sameFolder) throws Exception {
        String proof="c.name=o.name AND c.bytes=o.size AND c.digest=o.hash";
        String identity=sameFolder?" AND c.volume=o.volume AND (CASE WHEN c.folder='' THEN '未分类' ELSE c.folder END)=o.folder_key AND "+uniqueSlot("o"):
                " AND (SELECT COUNT(*) FROM old_locations other WHERE other.name=o.name AND other.size=o.size"
                +" AND (other.hash=o.hash OR other.hash IS NULL))=1"
                +" AND (SELECT COUNT(*) FROM candidates d WHERE d.name=c.name AND d.bytes=c.bytes"
                +" AND (d.digest=c.digest OR d.digest IS NULL))=1";
        try (Cursor rows=db.rawQuery("SELECT o.id,c.name,c.volume,c.folder,c.uri,c.path,c.mtime FROM old_locations o"
                +" JOIN candidates c ON "+proof+identity+" JOIN media m ON m.id=o.id"
                +" WHERE m.scan_token=0 AND m.uri NOT LIKE 'offline:migration-proof/%' ORDER BY o.id",null)) {
            while (rows.moveToNext()) {
                FolderMigration.check(progress);
                String uri=rows.getString(4),path=rows.getString(5);
                if (occupied(db,uri)) continue;
                File file=new File(path);
                bind(db,rows.getLong(0),rows.getString(1),rows.getString(2),rows.getString(3),uri,path,
                        file.isFile()?file.lastModified():rows.getLong(6));
            }
        }
    }

    private static String uniqueSlot(String alias) {
        return "(SELECT COUNT(*) FROM old_locations same WHERE same.volume="+alias+".volume AND same.folder_key="+alias+".folder_key"
                +" AND same.name="+alias+".name AND same.size="+alias+".size AND same.hash="+alias+".hash)=1";
    }

    private static Map<String,String> changedFolders(SQLiteDatabase db) {
        Map<String,String> result=new LinkedHashMap<>();
        String source="o.volume||'|'||o.folder_key",destination="m.volume||'|'||m.folder_key";
        try (Cursor rows=db.rawQuery("WITH verified AS (SELECT "+source+" AS source,MIN("+destination+") AS destination"
                +" FROM old_locations o JOIN media m ON m.id=o.id GROUP BY "+source+" HAVING MIN(m.scan_token)="+VERIFIED_TOKEN
                +" AND MAX(m.scan_token)="+VERIFIED_TOKEN+" AND COUNT(DISTINCT "+destination+")=1)"
                +" SELECT MIN(source),destination FROM verified GROUP BY destination HAVING COUNT(*)=1 AND MIN(source)<>destination",null)) {
            while (rows.moveToNext()) result.put(rows.getString(0),rows.getString(1));
        }
        return result;
    }

    private static int scalar(SQLiteDatabase db,String sql) {
        try (SQLiteStatement statement=db.compileStatement(sql)) { return (int)statement.simpleQueryForLong(); }
    }

    static String verifyIncoming(Context context,Models.MediaItem incoming,String expected) {
        byte[] buffer=new byte[128*1024];
        try {
            File local=incoming.path==null||incoming.path.isEmpty()?null:new File(incoming.path);
            String actual=local!=null&&local.isFile()?verifyFile(local,incoming.size,null,buffer)
                    :StorageAccess.hash(context,Uri.parse(incoming.uri),Thread.currentThread()::isInterrupted,buffer);
            return expected.equals(actual)?actual:null;
        } catch (Exception unavailable) { return null; }
    }

    static void attachDerived(SQLiteDatabase db,long id,String digest,Models.MediaItem image) {
        ContentValues values=new ContentValues();
        values.put("uri",image.uri);
        values.put("bytes",image.size);
        values.put("modified",image.dateModified);
        values.put("width",image.width);
        values.put("height",image.height);
        if (BuildConfig.AUTO_TAG) {
            for (AssistEngine engine:AssistEngine.values()) attach(db,engine.table,ModelRecommendationArchive.PENDING,id,digest,values);
        }
        if (BuildConfig.IMAGE_SEARCH) attach(db,"image_search_features",ImageSearchIndex.PENDING,id,digest,values);
    }

    private static void attach(SQLiteDatabase db,String table,String pending,long id,String digest,ContentValues values) {
        db.update(table,values,"media_id=? AND uri=? AND digest=?",new String[]{Long.toString(id),pending,digest});
    }
}
