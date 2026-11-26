package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Portable descriptors. URI and timestamps are assigned only after verifying the destination file. */
final class ImageSearchArchive {
    static final String ENTRY="image-search.bin", FLAG="hasImageSearchIndex";
    private static final int MAGIC=0x41534958, FORMAT=1;
    private static final String FIELDS="media_id,version,uri,bytes,modified,width,height,digest,summary,dino_global,sscd,dino,local";

    static boolean available(SQLiteDatabase db) {
        try (Cursor rows=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='image_search_features'",null)) {
            return rows.moveToFirst();
        }
    }

    static void write(SQLiteDatabase db,ZipOutputStream zip,TaskUi.Progress progress) throws Exception {
        zip.putNextEntry(new ZipEntry(ENTRY));
        DataOutputStream out=new DataOutputStream(zip);
        out.writeInt(MAGIC);
        out.writeInt(FORMAT);
        out.writeInt(ImageSearchIndex.VERSION);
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
            }
        }
        out.writeLong(0);
        zip.closeEntry();
    }

    static int read(SQLiteDatabase stage,ZipInputStream zip,TaskUi.Progress progress) throws Exception {
        DataInputStream in=new DataInputStream(zip);
        if (in.readInt()!=MAGIC || in.readInt()!=FORMAT) throw new IOException("以图搜图索引备份格式无效");
        if (in.readInt()!=ImageSearchIndex.VERSION) {
            zip.closeEntry();
            return -1;
        }
        ImageSearchIndex.install(stage);
        int count=0;
        try (SQLiteStatement insert=stage.compileStatement("INSERT INTO image_search_features("+FIELDS+")"
                +" VALUES(?,?,'"+ImageSearchIndex.PENDING+"',0,0,0,0,?,?,?,?,?,?)")) {
            for (long id;(id=in.readLong())!=0;) {
                FolderMigration.check(progress);
                String digest=in.readUTF();
                byte[] summary=readBlob(in,144,1296,8),local=readBlob(in,0,7200,20);
                byte[] dino=readBlob(in,6*ImageSearchIndex.DINO_DIMS,6*ImageSearchIndex.DINO_DIMS,1);
                byte[] sscd=readBlob(in,ImageSearchIndex.SSCD_DIMS,ImageSearchIndex.SSCD_DIMS,1);
                if (id<0 || !BackupMedia.validDigest(digest)) throw new IOException("以图搜图索引记录无效");
                insert.bindLong(1,id);
                insert.bindLong(2,ImageSearchIndex.VERSION);
                insert.bindString(3,digest);
                insert.bindBlob(4,summary);
                insert.bindBlob(5,Arrays.copyOf(dino,ImageSearchIndex.DINO_DIMS));
                insert.bindBlob(6,sscd);
                insert.bindBlob(7,dino);
                insert.bindBlob(8,local);
                insert.executeInsert();
                count++;
            }
        }
        if (in.read()!=-1) throw new IOException("以图搜图索引包含多余数据");
        return count;
    }

    private static byte[] readBlob(DataInputStream in,int min,int max,int stride) throws IOException {
        int length=in.readInt();
        if (length<min || length>max || (length-min)%stride!=0) throw new IOException("以图搜图索引字段大小无效");
        byte[] data=new byte[length];
        in.readFully(data);
        return data;
    }

    static void restore(SQLiteDatabase db) {
        db.execSQL("INSERT INTO image_search_features("+FIELDS+")"
                +" SELECT m.id,e.version,CASE WHEN m.offline=0 AND m.hash=e.digest THEN m.uri ELSE ? END,"
                +" COALESCE(m.size,0),COALESCE(m.date_modified,0),COALESCE(m.width,0),COALESCE(m.height,0),"
                +" e.digest,e.summary,e.dino_global,e.sscd,e.dino,e.local"
                +" FROM restored.image_search_features e JOIN media m ON m.id=e.media_id WHERE m.is_video=0",
                new Object[]{ImageSearchIndex.PENDING});
    }
}
