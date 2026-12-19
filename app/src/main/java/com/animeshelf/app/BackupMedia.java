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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/** Match physical copies without using the previous device's provider IDs or timestamps. */
final class BackupMedia {
    private static final Pattern DIGEST=Pattern.compile("[0-9a-f]{64}");
    private static final String RESTORED="restored://media/";
    private static final int HASH_THREADS=4;
    private static final int HASH_BATCH=64;
    private static final int HASH_BUFFER_BYTES=128*1024;
    private static final long RACY_MTIME_WINDOW_MS=2000L;
    static final int VERIFIED_TOKEN=-55;
    private static final String BIND_SQL="UPDATE media SET volume=?,folder_key=?,relative_path=?,path=?,uri=?,"
            +"date_modified=?,document_parent=NULL,sidecar_key=?,scan_token="+VERIFIED_TOKEN+" WHERE id=?";

    private record ExactCandidate(long id,String volume,String folder,String name,long size,String digest,File file) {}
    private record InventoryCandidate(String uri,File local,long size) {}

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
        try (SQLiteStatement stmt=compileBind(db)) {
            bind(stmt,id,name,volume,folder,uri,path,modified);
        }
    }

    private static SQLiteStatement compileBind(SQLiteDatabase db) {
        return db.compileStatement(BIND_SQL);
    }

    private static void bind(SQLiteStatement stmt,long id,String name,String volume,String folder,String uri,String path,long modified) {
        stmt.clearBindings();
        stmt.bindString(1,volume);
        stmt.bindString(2,FolderUtils.normalize(folder));
        stmt.bindString(3,folder.isEmpty()?"":folder+"/");
        if (path==null) stmt.bindNull(4); else stmt.bindString(4,path);
        stmt.bindString(5,uri);
        stmt.bindLong(6,modified);
        stmt.bindString(7,LibrarySchema.key(volume,folder,name));
        stmt.bindLong(8,id);
        stmt.executeUpdateDelete();
    }

    static void resolve(Context context,JSONObject backup,TaskUi.Progress progress) throws Exception {
        if (backup.optInt("archiveVersion")<3) return;
        File stage=LibraryBackup.stageFile(context,backup);
        try (SQLiteDatabase db=SQLiteDatabase.openDatabase(stage.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
            db.beginTransaction();
            ExecutorService pool=newHashPool();
            ThreadLocal<byte[]> buffers=ThreadLocal.withInitial(()->new byte[HASH_BUFFER_BYTES]);
            try (SQLiteStatement bindStmt=compileBind(db)) {
                boolean hasHidden=hasHiddenColumn(db);
                if(hasHidden){
                    db.execSQL("UPDATE media SET scan_token="+VERIFIED_TOKEN+" WHERE hidden=1");
                }
                // CursorWindow refills re-run the query. Snapshot eligibility before bind()
                // changes scan_token, uri and relative_path, without duplicating long paths.
                db.execSQL("CREATE TEMP TABLE old_locations AS SELECT id,volume,folder_key,name,size,date_modified,path,hash,"
                        +"relative_path='' AS at_root,scan_token=0 AND uri NOT LIKE 'offline:migration-proof/%' AS pending FROM media"
                        +(hasHidden?" WHERE hidden=0":"")+" ORDER BY id");
                db.execSQL("CREATE INDEX old_location_proof ON old_locations(name,size,hash)");
                db.execSQL("CREATE INDEX old_location_slot ON old_locations(volume,folder_key,name,size,hash)");
                db.execSQL("CREATE INDEX IF NOT EXISTS restore_media_slot ON media(volume,folder_key,name,scan_token)");
                db.execSQL("UPDATE media SET uri='"+RESTORED+"'||id,document_parent=NULL WHERE scan_token<>"
                        +VERIFIED_TOKEN+" AND uri NOT LIKE 'offline:migration-proof/%'"
                        +" AND (hash IS NOT NULL OR uri LIKE 'content://media/%')");
                db.execSQL("UPDATE media SET uri='offline:migration-proof/'||id,document_parent=NULL WHERE hash IS NULL AND scan_token=0");
                Set<String> occupiedUris=loadOccupiedUris(db);
                long backupCreatedAt=backup.optLong("backupCreatedAt",0L);
                MediaScanner scanner=new MediaScanner(context,AppDatabase.get(context));
                int[] fastAndHashed=exactPaths(context,db,bindStmt,occupiedUris,backupCreatedAt,scanner,progress,pool,buffers);
                FolderMigration.check(progress);
                if (scalar(db,"SELECT count(*) FROM media WHERE scan_token=0 AND hash IS NOT NULL AND uri NOT LIKE 'offline:migration-proof/%'")>0) {
                    inventory(context,db,scanner,progress);
                    matchInventory(context,db,bindStmt,occupiedUris,progress,pool,buffers);
                }
                Map<String,String> scopeFolders=new HashMap<>();
                Map<String,String> folders=changedFolders(db,scopeFolders);
                FolderMigration.rewriteScopes(db,backup,folders,progress,scopeFolders);
                FolderMigration.check(progress);
                int count=scalar(db,"SELECT COUNT(*) FROM media WHERE scan_token="+VERIFIED_TOKEN);
                backup.put("migrationMatched",count).put("migrationVerified",count)
                        .put("migrationMissing",scalar(db,"SELECT COUNT(*) FROM media")-count)
                        .put("fastPathMatched",fastAndHashed[0])
                        .put("strictHashChecked",fastAndHashed[1]);
                db.setTransactionSuccessful();
            } finally {
                pool.shutdownNow();
                buffers.remove();
                db.endTransaction();
            }
        }
    }

    private static boolean hasHiddenColumn(SQLiteDatabase db) {
        try (Cursor columns=db.rawQuery("PRAGMA table_info(media)",null)) {
            while(columns.moveToNext())if("hidden".equals(columns.getString(1)))return true;
            return false;
        }
    }

    private static Set<String> loadOccupiedUris(SQLiteDatabase db) {
        Set<String> uris=new HashSet<>();
        try (Cursor rows=db.rawQuery("SELECT uri FROM media WHERE uri IS NOT NULL",null)) {
            while (rows.moveToNext()) uris.add(rows.getString(0));
        }
        return uris;
    }

    private static ExecutorService newHashPool() {
        AtomicInteger seq=new AtomicInteger(1);
        return Executors.newFixedThreadPool(HASH_THREADS,runnable->{
            Thread thread=new Thread(runnable,"backup-hash-"+seq.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
    }

    private static List<String> computeBatch(List<Callable<String>> tasks,TaskUi.Progress progress,ExecutorService pool) throws Exception {
        List<String> results=new ArrayList<>(tasks.size());
        if (tasks.size()==1) {
            FolderMigration.check(progress);
            results.add(tasks.get(0).call());
            return results;
        }
        List<Future<String>> futures=new ArrayList<>(tasks.size());
        for (Callable<String> task:tasks) futures.add(pool.submit(task));
        try {
            for (Future<String> future:futures) {
                FolderMigration.check(progress);
                results.add(future.get());
            }
            return results;
        } catch (InterruptedException interrupted) {
            cancelAll(futures);
            Thread.currentThread().interrupt();
            FolderMigration.check(progress);
            throw interrupted;
        } catch (ExecutionException failed) {
            cancelAll(futures);
            FolderMigration.check(progress);
            Throwable cause=failed.getCause();
            if (cause instanceof Exception ex) throw ex;
            if (cause instanceof Error err) throw err;
            throw new IOException(cause);
        } catch (Exception cancelled) {
            cancelAll(futures);
            throw cancelled;
        }
    }

    private static void cancelAll(List<Future<String>> futures) {
        for (Future<String> future:futures) future.cancel(true);
    }

    private static int[] exactPaths(Context context,SQLiteDatabase db,SQLiteStatement bindStmt,Set<String> occupiedUris,
            long backupCreatedAt,MediaScanner scanner,TaskUi.Progress progress,
            ExecutorService pool,ThreadLocal<byte[]> buffers) throws Exception {
        Map<String,File> roots=new HashMap<>();
        Map<String,File> canonicalDirs=new HashMap<>();
        Map<String,File> canonicalOldParents=new HashMap<>();
        Set<String> rejectedDirs=new HashSet<>();
        List<ExactCandidate> batch=new ArrayList<>(HASH_BATCH);
        long now=System.currentTimeMillis();
        int fastMatched=0, strictChecked=0;
        try (Cursor rows=db.rawQuery("SELECT o.id,o.volume,o.folder_key,o.name,o.size,o.date_modified,o.path,o.hash,o.at_root"
                +" FROM old_locations o WHERE o.hash IS NOT NULL AND o.pending"
                +" AND "+uniqueSlot("o")+" ORDER BY o.rowid",null)) {
            while (rows.moveToNext()) {
                FolderMigration.check(progress);
                String volume=rows.getString(1),folder=rows.getString(2),name=rows.getString(3),digest=rows.getString(7);
                if (volume==null || !volume.matches("(?i)primary|external_primary|[a-f0-9]{4}-[a-f0-9]{4}")
                        || !validDigest(digest) || name.isEmpty() || name.contains("/") || name.contains("\\")) continue;
                if (rows.getInt(8)!=0) folder="";
                String dirKey=volume+"|"+folder;
                if (rejectedDirs.contains(dirKey)) continue;
                File directory=canonicalDirs.get(dirKey);
                if (directory==null) {
                    if (ScanDirectories.hidden(context,folder)) {
                        rejectedDirs.add(dirKey);
                        continue;
                    }
                    File root=roots.get(volume);
                    if (root==null) {
                        root=scanner.storageRoot(volume).getCanonicalFile();
                        roots.put(volume,root);
                    }
                    File candidateDir=new File(root,folder).getCanonicalFile();
                    if (!candidateDir.equals(root) && !candidateDir.getPath().startsWith(root.getPath()+File.separator)) {
                        rejectedDirs.add(dirKey);
                        continue;
                    }
                    directory=candidateDir;
                    canonicalDirs.put(dirKey,directory);
                }
                File file=new File(directory,name);
                if (Files.isSymbolicLink(file.toPath()) || !file.isFile()) continue;
                long id=rows.getLong(0);
                long expectedSize=rows.getLong(4);
                long expectedModified=rows.getLong(5);
                String oldPath=rows.getString(6);
                // Same-device fast path: exact original path + identical size & historical mtime outside race window.
                if (canUseFastPath(file,directory,name,oldPath,expectedSize,expectedModified,backupCreatedAt,now,canonicalOldParents)) {
                    String uri=Uri.fromFile(file).toString();
                    if (occupiedUris.add(uri)) {
                        bind(bindStmt,id,name,volume,folder,uri,file.getPath(),expectedModified);
                        fastMatched++;
                    }
                    continue;
                }
                batch.add(new ExactCandidate(id,volume,folder,name,expectedSize,digest,file));
                strictChecked++;
                if (batch.size()>=HASH_BATCH) {
                    flushExactBatch(bindStmt,occupiedUris,batch,progress,pool,buffers);
                    batch.clear();
                }
            }
        }
        if (!batch.isEmpty()) flushExactBatch(bindStmt,occupiedUris,batch,progress,pool,buffers);
        return new int[]{fastMatched,strictChecked};
    }

    private static boolean canUseFastPath(File file,File canonicalDir,String name,String oldPath,
            long expectedSize,long expectedModified,long backupCreatedAt,long now,Map<String,File> canonicalOldParents) {
        if (expectedModified<=0 || file.length()!=expectedSize || file.lastModified()!=expectedModified) return false;
        if (Math.abs(now-expectedModified)<RACY_MTIME_WINDOW_MS) return false;
        if (backupCreatedAt>0 && Math.abs(backupCreatedAt-expectedModified)<RACY_MTIME_WINDOW_MS) return false;
        if (oldPath==null || oldPath.isEmpty()) return false;
        if (oldPath.equals(file.getPath())) return true;
        File oldFile=new File(oldPath);
        if (!name.equals(oldFile.getName())) return false;
        String oldParentPath=oldFile.getParent();
        if (oldParentPath==null) return false;
        File canonicalOldParent=canonicalOldParents.get(oldParentPath);
        if (canonicalOldParent==null) {
            try {
                canonicalOldParent=new File(oldParentPath).getCanonicalFile();
                canonicalOldParents.put(oldParentPath,canonicalOldParent);
            } catch (IOException ignored) {
                return false;
            }
        }
        return canonicalDir.equals(canonicalOldParent);
    }

    private static void flushExactBatch(SQLiteStatement bindStmt,Set<String> occupiedUris,List<ExactCandidate> batch,
            TaskUi.Progress progress,ExecutorService pool,ThreadLocal<byte[]> buffers) throws Exception {
        List<Callable<String>> tasks=new ArrayList<>(batch.size());
        for (ExactCandidate item:batch) {
            tasks.add(()->{
                FolderMigration.check(progress);
                try { return verifyFile(item.file(),item.size(),progress,buffers.get()); }
                catch (IOException | SecurityException unavailable) {
                    FolderMigration.check(progress);
                    return null;
                }
            });
        }
        List<String> digests=computeBatch(tasks,progress,pool);
        for (int i=0;i<batch.size();i++) {
            FolderMigration.check(progress);
            String actual=digests.get(i);
            if (actual==null) continue;
            ExactCandidate item=batch.get(i);
            String uri=Uri.fromFile(item.file()).toString();
            if (!item.digest().equals(actual) || !occupiedUris.add(uri)) continue;
            bind(bindStmt,item.id(),item.name(),item.volume(),item.folder(),uri,item.file().getPath(),item.file().lastModified());
        }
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

    private static void matchInventory(Context context,SQLiteDatabase db,SQLiteStatement bindStmt,Set<String> occupiedUris,
            TaskUi.Progress progress,ExecutorService pool,ThreadLocal<byte[]> buffers) throws Exception {
        List<InventoryCandidate> batch=new ArrayList<>(HASH_BATCH);
        try (SQLiteStatement save=db.compileStatement("UPDATE candidates SET digest=? WHERE uri=?")) {
            long after=0;
            while (true) {
                FolderMigration.check(progress);
                try (Cursor rows=db.rawQuery("SELECT rowid,uri,path,bytes FROM candidates WHERE rowid>? ORDER BY rowid LIMIT "+HASH_BATCH,
                        new String[]{Long.toString(after)})) {
                    while (rows.moveToNext()) {
                        after=rows.getLong(0);
                        batch.add(new InventoryCandidate(rows.getString(1),new File(rows.getString(2)),rows.getLong(3)));
                    }
                }
                if (batch.isEmpty()) break;
                flushInventoryBatch(context,save,batch,progress,pool,buffers);
                batch.clear();
            }
        }
        matchCandidates(db,bindStmt,occupiedUris,progress,true);
        matchCandidates(db,bindStmt,occupiedUris,progress,false);
    }

    private static void flushInventoryBatch(Context context,SQLiteStatement save,List<InventoryCandidate> batch,
            TaskUi.Progress progress,ExecutorService pool,ThreadLocal<byte[]> buffers) throws Exception {
        List<Callable<String>> tasks=new ArrayList<>(batch.size());
        for (InventoryCandidate item:batch) {
            tasks.add(()->{
                FolderMigration.check(progress);
                try {
                    byte[] buf=buffers.get();
                    return item.local().isFile()?verifyFile(item.local(),item.size(),progress,buf)
                            :StorageAccess.hash(context,Uri.parse(item.uri()),()->stopped(progress),buf);
                } catch (IOException | SecurityException unavailable) {
                    FolderMigration.check(progress);
                    return null;
                }
            });
        }
        List<String> digests=computeBatch(tasks,progress,pool);
        for (int i=0;i<batch.size();i++) {
            FolderMigration.check(progress);
            String digest=digests.get(i);
            if (digest==null) continue;
            save.bindString(1,digest);
            save.bindString(2,batch.get(i).uri());
            save.executeUpdateDelete();
        }
    }

    private static void matchCandidates(SQLiteDatabase db,SQLiteStatement bindStmt,Set<String> occupiedUris,
            TaskUi.Progress progress,boolean sameFolder) throws Exception {
        String proof="c.name=o.name AND c.bytes=o.size AND c.digest=o.hash";
        String identity=sameFolder?" AND c.volume=o.volume AND (CASE WHEN c.folder='' THEN '未分类' ELSE c.folder END)=o.folder_key AND "+uniqueSlot("o"):
                " AND (SELECT COUNT(*) FROM old_locations other WHERE other.name=o.name AND other.size=o.size"
                +" AND (other.hash=o.hash OR other.hash IS NULL))=1"
                +" AND (SELECT COUNT(*) FROM candidates d WHERE d.name=c.name AND d.bytes=c.bytes"
                +" AND (d.digest=c.digest OR d.digest IS NULL))=1";
        // Freeze just the two IDs for this pass. The second pass must see the results
        // of the first, but neither may shrink its own cursor as rows are verified.
        FolderMigration.check(progress);
        db.execSQL("CREATE TEMP TABLE restore_matches AS SELECT o.id AS media_id,c.rowid AS candidate_id FROM old_locations o"
                +" JOIN candidates c ON "+proof+identity+" JOIN media m ON m.id=o.id"
                +" WHERE m.scan_token=0 AND m.uri NOT LIKE 'offline:migration-proof/%' ORDER BY o.id");
        try (Cursor rows=db.rawQuery("SELECT r.media_id,c.name,c.volume,c.folder,c.uri,c.path,c.mtime"
                +" FROM restore_matches r JOIN candidates c ON c.rowid=r.candidate_id ORDER BY r.rowid",null)) {
            while (rows.moveToNext()) {
                FolderMigration.check(progress);
                String uri=rows.getString(4),path=rows.getString(5);
                if (!occupiedUris.add(uri)) continue;
                File file=new File(path);
                bind(bindStmt,rows.getLong(0),rows.getString(1),rows.getString(2),rows.getString(3),uri,path,
                        file.isFile()?file.lastModified():rows.getLong(6));
            }
        } finally {
            db.execSQL("DROP TABLE temp.restore_matches");
        }
    }

    private static String uniqueSlot(String alias) {
        return "(SELECT COUNT(*) FROM old_locations same WHERE same.volume="+alias+".volume AND same.folder_key="+alias+".folder_key"
                +" AND same.name="+alias+".name AND same.size="+alias+".size AND same.hash="+alias+".hash)=1";
    }

    private static Map<String,String> changedFolders(SQLiteDatabase db,Map<String,String> scopeFolders) {
        Map<String,String> result=new LinkedHashMap<>();
        String source="o.volume||'|'||CASE WHEN o.at_root THEN '' ELSE o.folder_key END";
        String destination="m.volume||'|'||CASE WHEN m.relative_path='' THEN '' ELSE m.folder_key END";
        // A split, partial or many-to-one move cannot safely redirect a remembered exclusion.
        // Keep unchanged folders as evidence when a selected parent has no direct images.
        try (Cursor rows=db.rawQuery("WITH locations AS (SELECT "+source+" AS src,"+destination+" AS dst,"
                +"m.scan_token="+VERIFIED_TOKEN+" AS matched FROM old_locations o JOIN media m ON m.id=o.id),"
                +" folders AS (SELECT src,MIN(dst) target,MIN(matched) AND MIN(dst)=MAX(dst) certain,"
                +" MAX(matched AND src<>dst) moved FROM locations GROUP BY src),"
                +" unique_targets AS (SELECT target FROM folders WHERE certain GROUP BY target HAVING COUNT(*)=1)"
                +" SELECT src,target,certain AND target IN (SELECT target FROM unique_targets),moved FROM folders",null)) {
            while (rows.moveToNext()) {
                String from=rows.getString(0),to=rows.getString(1);
                if(rows.getInt(3)==0)scopeFolders.put(from,from);
                else if(rows.getInt(2)!=0){
                    result.put(from,to);
                    scopeFolders.put(from,to);
                }else scopeFolders.put(from,null);
            }
        }
        return result;
    }

    private static int scalar(SQLiteDatabase db,String sql) {
        try (SQLiteStatement statement=db.compileStatement(sql)) { return (int)statement.simpleQueryForLong(); }
    }

    static String verifyIncoming(Context context,Models.MediaItem incoming,String expected) {
        byte[] buffer=new byte[HASH_BUFFER_BYTES];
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
        for (AssistEngine engine:AssistEngine.values()) attach(db,engine.table,ModelRecommendationArchive.PENDING,id,digest,values);
        attach(db,"image_search_features",ImageSearchIndex.PENDING,id,digest,values);
    }

    private static void attach(SQLiteDatabase db,String table,String pending,long id,String digest,ContentValues values) {
        db.update(table,values,"media_id=? AND uri=? AND digest=?",new String[]{Long.toString(id),pending,digest});
    }
}
