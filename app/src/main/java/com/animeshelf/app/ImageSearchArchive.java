package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Portable descriptors. URI and timestamps are assigned only after verifying the destination file. */
final class ImageSearchArchive {
    static final String ENTRY="image-search.bin", FLAG="hasImageSearchIndex";
    private static final int MAGIC=0x41534958, FORMAT=1;
    private static final int STREAM_BUFFER_BYTES=64*1024;
    private static final int PROGRESS_STEP=256;
    private static final String FIELDS="media_id,version,uri,bytes,modified,width,height,digest,summary,dino_global,sscd,dino,local";

    static boolean available(SQLiteDatabase db) {
        try (Cursor rows=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='image_search_features'",null)) {
            return rows.moveToFirst();
        }
    }

    /** Returns {dbFeatureBytes, recordCount, localMmapBytes} for image search cache sizing. */
    static long[] cacheStats(android.content.Context context, SQLiteDatabase db) {
        long dbBytes = 0L;
        long count = 0L;
        long mmapBytes = 0L;
        if (db != null && available(db)) {
            try (Cursor row = db.rawQuery(
                    "SELECT COUNT(*),COALESCE(SUM("
                            + "COALESCE(length(summary),0)+COALESCE(length(dino_global),0)"
                            + "+COALESCE(length(sscd),0)+COALESCE(length(dino),0)"
                            + "+COALESCE(length(local),0)+COALESCE(length(digest),0)),0)"
                            + " FROM image_search_features", null)) {
                if (row.moveToFirst()) {
                    count = row.getLong(0);
                    dbBytes = row.getLong(1);
                }
            } catch (Exception ignored) {}
        }
        if (context != null) {
            try {
                java.io.File dir = context.getNoBackupFilesDir();
                java.io.File[] files = dir == null ? null : dir.listFiles((d, name) -> name.startsWith("image-search-vectors"));
                if (files != null) {
                    for (java.io.File f : files) {
                        if (f.isFile()) mmapBytes += f.length();
                    }
                }
            } catch (Exception ignored) {}
        }
        return new long[]{dbBytes, count, mmapBytes};
    }

    static void write(SQLiteDatabase db,ZipOutputStream zip,TaskUi.Progress progress) throws Exception {
        zip.putNextEntry(new ZipEntry(ENTRY));
        BufferedOutputStream buffered=new BufferedOutputStream(zip,STREAM_BUFFER_BYTES);
        DataOutputStream out=new DataOutputStream(buffered);
        out.writeInt(MAGIC);
        out.writeInt(FORMAT);
        out.writeInt(ImageSearchIndex.VERSION);
        int written=0;
        try (Cursor rows=db.rawQuery("SELECT e.media_id,e.digest,e.summary,e.local,e.dino,e.sscd"
                +" FROM image_search_features e JOIN media m ON m.id=e.media_id WHERE m.deleted=0 AND m.is_video=0"
                +" AND length(e.summary) BETWEEN 144 AND 1296 AND (length(e.summary)-144)%8=0"
                +" AND length(e.local) BETWEEN 0 AND 7200 AND length(e.local)%20=0"
                +" AND length(e.dino)="+6*ImageSearchIndex.DINO_DIMS+" AND length(e.sscd)="+ImageSearchIndex.SSCD_DIMS
                +" AND length(e.digest)=64 AND e.digest NOT GLOB '*[^0-9a-f]*'"
                +" AND (("+ImageSearchIndex.MATCH+") OR (e.version=? AND e.uri=?))",new String[]{
                ""+ImageSearchIndex.VERSION,ImageSearchIndex.PENDING})) {
            while (rows.moveToNext()) {
                FolderMigration.check(progress);
                out.writeLong(rows.getLong(0));
                out.writeUTF(rows.getString(1));
                for (int column=2;column<=5;column++) {
                    byte[] value=rows.getBlob(column);
                    out.writeInt(value.length);
                    out.write(value);
                }
                written++;
                if (progress!=null && written%PROGRESS_STEP==0) {
                    progress.set("正在导出以图搜图索引："+written);
                }
            }
        }
        out.writeLong(0);
        out.flush();
        zip.closeEntry();
    }

    static int read(SQLiteDatabase stage,ZipInputStream zip,TaskUi.Progress progress) throws Exception {
        DataInputStream in=new DataInputStream(new BufferedInputStream(zip,STREAM_BUFFER_BYTES));
        if (in.readInt()!=MAGIC || in.readInt()!=FORMAT) throw new IOException("以图搜图索引备份格式无效");
        if (in.readInt()!=ImageSearchIndex.VERSION) {
            zip.closeEntry();
            return -1;
        }
        ImageSearchIndex.install(stage);
        int count=0;
        byte[] dino=new byte[6*ImageSearchIndex.DINO_DIMS];
        byte[] dinoGlobal=new byte[ImageSearchIndex.DINO_DIMS];
        byte[] sscd=new byte[ImageSearchIndex.SSCD_DIMS];
        Map<Integer,byte[]> summaryBuffers=new HashMap<>();
        Map<Integer,byte[]> localBuffers=new HashMap<>();
        boolean manageTx=!stage.inTransaction();
        if (manageTx) stage.beginTransaction();
        try (SQLiteStatement insert=stage.compileStatement("INSERT INTO image_search_features("+FIELDS+")"
                +" VALUES(?,?,'"+ImageSearchIndex.PENDING+"',0,0,0,0,?,?,?,?,?,?)")) {
            for (long id;(id=in.readLong())!=0;) {
                FolderMigration.check(progress);
                String digest=in.readUTF();
                byte[] summary=readBlobReusable(in,144,1296,8,summaryBuffers);
                byte[] local=readBlobReusable(in,0,7200,20,localBuffers);
                readFixedBlob(in,dino);
                readFixedBlob(in,sscd);
                if (id<0 || !BackupMedia.validDigest(digest)) throw new IOException("以图搜图索引记录无效");
                System.arraycopy(dino,0,dinoGlobal,0,ImageSearchIndex.DINO_DIMS);
                insert.bindLong(1,id);
                insert.bindLong(2,ImageSearchIndex.VERSION);
                insert.bindString(3,digest);
                insert.bindBlob(4,summary);
                insert.bindBlob(5,dinoGlobal);
                insert.bindBlob(6,sscd);
                insert.bindBlob(7,dino);
                insert.bindBlob(8,local);
                insert.executeInsert();
                count++;
                if (progress!=null && count%PROGRESS_STEP==0) {
                    progress.set("正在导入以图搜图索引："+count);
                }
            }
            if (in.read()!=-1) throw new IOException("以图搜图索引包含多余数据");
            if (manageTx) stage.setTransactionSuccessful();
            return count;
        } finally {
            if (manageTx) stage.endTransaction();
        }
    }

    private static byte[] readBlobReusable(DataInputStream in,int min,int max,int stride,Map<Integer,byte[]> pool) throws IOException {
        int length=in.readInt();
        if (length<min || length>max || (length-min)%stride!=0) throw new IOException("以图搜图索引字段大小无效");
        byte[] data=pool.get(length);
        if (data==null) {
            data=new byte[length];
            pool.put(length,data);
        }
        in.readFully(data);
        return data;
    }

    private static void readFixedBlob(DataInputStream in,byte[] target) throws IOException {
        int length=in.readInt();
        if (length!=target.length) throw new IOException("以图搜图索引字段大小无效");
        in.readFully(target);
    }

    static void restore(SQLiteDatabase db) {
        db.execSQL("INSERT INTO image_search_features("+FIELDS+")"
                +" SELECT m.id,e.version,CASE WHEN m.offline=0 AND m.hash=e.digest THEN m.uri ELSE ? END,"
                +" COALESCE(m.size,0),COALESCE(m.date_modified,0),COALESCE(m.width,0),COALESCE(m.height,0),"
                +" e.digest,e.summary,e.dino_global,e.sscd,e.dino,e.local"
                +" FROM restored.image_search_features e JOIN media m ON m.id=e.media_id WHERE m.is_video=0",
                new Object[]{ImageSearchIndex.PENDING});
        ImageSearchIndex.notifyVectorCacheDirty();
    }
}
