package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import com.animeshelf.app.imagesearch.ImageSearchService;
import java.io.File;
import java.io.IOException;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Freeze only while streaming the two databases. No table is rebuilt from a lossy export. */
final class HandoffDatabase {
    static final String LIBRARY = "db/" + AppDatabase.DB_NAME;
    static final String TASKS = "db/" + FileJobs.DB_NAME;
    interface Copy { void run() throws IOException; }

    static void idle(Context c) throws IOException {
        var jobs = FileJobs.get(c);
        File logs = new File(c.getFilesDir(),"sidecar-journal");
        String[] unfinished = logs.list((dir,name) -> name.endsWith(".json"));
        if (ScanService.libraryRunning() || MetadataWriteService.busy() || ImageSearchService.modelBusy()
                || jobs.isWorking() || FolderOps.needsRecovery(c)
                || (logs.exists() && (unfinished == null || unfinished.length != 0))) throw busy();
    }

    static void snapshot(Context c, Copy copy) throws IOException {
        idle(c);
        var library = AppDatabase.get(c).getWritableDatabase();
        var tasks = FileJobs.get(c).getWritableDatabase();
        byte[] libraryWal=checkpoint(library);
        byte[] taskWal=checkpoint(tasks);
        library.beginTransactionNonExclusive();
        try {
            tasks.beginTransactionNonExclusive();
            try {
                if (!MessageDigest.isEqual(libraryWal,wal(library)) || !MessageDigest.isEqual(taskWal,wal(tasks))) throw busy();
                requireSettled(library);
                copy.run();
                tasks.setTransactionSuccessful();
                library.setTransactionSuccessful();
            } finally {
                tasks.endTransaction();
            }
        } finally {
            library.endTransaction();
        }
    }

    // FULL checkpoint can leave a preallocated WAL on disk. Require every frame to be
    // checkpointed and verify that no writer appended or reset the log before BEGIN IMMEDIATE.
    private static byte[] checkpoint(SQLiteDatabase db) throws IOException {
        byte[] before=wal(db);
        try (Cursor rows = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null)) {
            if (!rows.moveToFirst() || rows.getInt(0)!=0 || rows.getInt(1)!=rows.getInt(2)) throw busy();
        }
        byte[] after=wal(db);
        if (after.length!=0 && !MessageDigest.isEqual(before,after)) throw busy();
        return after;
    }

    private static byte[] wal(SQLiteDatabase db) throws IOException {
        File file=new File(db.getPath()+"-wal");
        if (file.length()<=32) return new byte[0];
        try (var in=new FileInputStream(file)) {
            MessageDigest hash=MessageDigest.getInstance("SHA-256");
            byte[] buffer=new byte[64*1024];
            int n;
            while ((n=in.read(buffer))!=-1) hash.update(buffer,0,n);
            return hash.digest();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static void requireSettled(SQLiteDatabase db) throws IOException {
        try (Cursor q = db.rawQuery("SELECT 1 FROM file_journal WHERE status IN ('STAGING','COMMITTED','PURGING')"
                + " UNION ALL SELECT 1 FROM hidden_records WHERE state<>1"
                + " UNION ALL SELECT 1 FROM library_settings WHERE key='folderRename' LIMIT 1",null)) {
            if (q.moveToFirst()) throw busy();
        }
    }

    private static IOException busy() {
        return new IOException("旧版有任务或文件日志尚未完成，请先完成或恢复这些任务");
    }

    private static SQLiteDatabase open(File path, int version) throws IOException {
        if (!path.isFile() || path.length()==0) throw new IOException("缺少数据库");
        SQLiteDatabase db = SQLiteDatabase.openDatabase(path.getPath(),null,SQLiteDatabase.OPEN_READWRITE);
        boolean valid = false;
        try {
            if (db.getVersion()!=version) throw new IOException("请使用配套版本迁移");
            db.setForeignKeyConstraintsEnabled(true);
            // The installed file must be self-contained even after trash paths have been rebased.
            db.disableWriteAheadLogging();
            check(db);
            valid = true;
            return db;
        } finally {
            if (!valid) db.close();
        }
    }

    private static void check(SQLiteDatabase db) throws IOException {
        try (Cursor q = db.rawQuery("PRAGMA quick_check(1)", null)) {
            if (!q.moveToFirst() || !"ok".equalsIgnoreCase(q.getString(0))) throw new IOException("数据库完整性校验失败");
        }
        try (Cursor q = db.rawQuery("PRAGMA foreign_key_check", null)) {
            if (q.moveToFirst()) throw new IOException("数据库存在失效关联");
        }
    }

    static String verify(Context c, File stage, String sourceFiles) throws IOException {
        String from = new File(sourceFiles, ".animeshelf-trash").getAbsolutePath() + File.separator;
        File target = TrashPurger.root(c);
        long total, tags, trash, jobs;
        try (SQLiteDatabase db = open(new File(stage,LIBRARY),AppDatabase.DB_VERSION)) {
            requireSettled(db);
            total = DatabaseUtils.queryNumEntries(db,"media");
            tags = DatabaseUtils.queryNumEntries(db,"tags");
            trash = DatabaseUtils.queryNumEntries(db,"media","deleted=1");
            var privateMedia=HandoffMedia.entries(db,new File(sourceFiles));
            if (trash>0 || !privateMedia.isEmpty()) {
                db.beginTransaction();
                try {
                    rebaseTrash(db,stage,from,target);
                    for (var item : privateMedia) {
                        File source=new File(stage,HandoffMedia.UNIT+"/"+item.relative);
                        if (!source.isFile()) throw new IOException("缺少已登记的私有媒体");
                        File next=new File(new File(c.getFilesDir(),"migrated-media"),item.relative);
                        HandoffMedia.relocate(db,item.id,item.uri,next);
                    }
                    if (!privateMedia.isEmpty()) {
                        db.delete("folder_stats_cache",null,null);
                        db.delete("tag_stats_cache",null,null);
                        db.delete("album_stats_cache",null,null);
                    }
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
                check(db);
            }
            checkpoint(db);
        }
        try (SQLiteDatabase db = open(new File(stage,TASKS),FileJobs.DB_VERSION)) {
            jobs = DatabaseUtils.queryNumEntries(db,"tasks");
            String oldUri = Uri.fromFile(new File(from)).toString()+"/";
            String newUri = Uri.fromFile(target).toString()+"/";
            // Preserve old proof data. A stale proof will require the user to reselect the file.
            db.execSQL("UPDATE items SET source_path=?||substr(source_path,?),source_uri=?||substr(source_uri,?)"
                    +" WHERE substr(source_path,1,?)=? AND substr(source_uri,1,?)=?",
                    new Object[]{target.getAbsolutePath()+File.separator,from.length()+1,newUri,oldUri.length()+1,
                            from.length(),from,oldUri.length(),oldUri});
            checkpoint(db);
        }
        return "媒体记录 "+total+" 条（含回收站 "+trash+" 条） · 标签 "+tags+" 个 · 文件任务 "+jobs+" 项";
    }

    private static void rebaseTrash(SQLiteDatabase db,File stage,String from,File target) throws IOException {
        try (Cursor rows=db.rawQuery("SELECT id,uri,path,name FROM media WHERE deleted=1 AND hidden=0",null)) {
            while (rows.moveToNext()) {
                long id=rows.getLong(0);
                String oldUri=rows.getString(1),path=rows.getString(2),name=rows.getString(3);
                if (path==null || !path.startsWith(from)) continue; // Older external trash stays in place.
                File old=new File(path);
                String bucket=old.getParentFile().getName();
                String suffix=bucket+File.separator+name;
                if (!bucket.matches(id+"-[0-9]+") || !old.getName().equals(name) || !path.equals(from+suffix)
                        || !Uri.fromFile(old).toString().equals(oldUri)
                        || !new File(stage,"files/.animeshelf-trash/"+suffix).isFile())
                    throw new IOException("旧版私有回收站记录与文件不一致");
                HandoffMedia.relocate(db,id,oldUri,new File(target,suffix));
            }
        }
    }

    private HandoffDatabase() {}
}
