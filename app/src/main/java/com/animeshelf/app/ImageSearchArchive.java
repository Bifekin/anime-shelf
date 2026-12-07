package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Portable descriptors stored natively in v4 SQLite snapshots. */
final class ImageSearchArchive {
    static final String TABLE="image_search_features", FLAG="hasImageSearchIndex";
    private static final String FIELDS="media_id,version,uri,bytes,modified,width,height,digest,summary,dino_global,sscd,dino,local";
    private static final Set<String> EXPECTED_COLUMNS=new HashSet<>(Arrays.asList(FIELDS.split(",")));

    static boolean available(SQLiteDatabase db) {
        try (Cursor rows=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='"+TABLE+"'",null)) {
            return rows.moveToFirst();
        }
    }

    /** Returns {dbFeatureBytes, recordCount, localMmapBytes} for image search cache sizing. */
    static long[] cacheStats(Context context, SQLiteDatabase db) {
        long dbBytes = 0L;
        long count = 0L;
        long mmapBytes = 0L;
        if (db != null && available(db)) {
            try (Cursor row = db.rawQuery(
                    "SELECT COUNT(*),COALESCE(SUM("
                            + "COALESCE(length(summary),0)+COALESCE(length(dino_global),0)"
                            + "+COALESCE(length(sscd),0)+COALESCE(length(dino),0)"
                            + "+COALESCE(length(local),0)+COALESCE(length(digest),0)),0)"
                            + " FROM "+TABLE, null)) {
                if (row.moveToFirst()) {
                    count = row.getLong(0);
                    dbBytes = row.getLong(1);
                }
            } catch (Exception ignored) {}
        }
        if (context != null) {
            try {
                File dir = context.getNoBackupFilesDir();
                File[] files = dir == null ? null : dir.listFiles((d, name) -> name.startsWith("image-search-vectors"));
                if (files != null) {
                    for (File f : files) {
                        if (f.isFile()) mmapBytes += f.length();
                    }
                }
            } catch (Exception ignored) {}
        }
        return new long[]{dbBytes, count, mmapBytes};
    }

    static String portableWhere() {
        return "m.deleted=0 AND m.is_video=0"
                +" AND length(e.summary) BETWEEN 144 AND 1296 AND (length(e.summary)-144)%8=0"
                +" AND length(e.local) BETWEEN 0 AND 7200 AND length(e.local)%20=0"
                +" AND length(e.dino)="+(6*ImageSearchIndex.DINO_DIMS)
                +" AND length(e.dino_global)="+ImageSearchIndex.DINO_DIMS
                +" AND length(e.sscd)="+ImageSearchIndex.SSCD_DIMS
                +" AND length(e.digest)=64 AND e.digest NOT GLOB '*[^0-9a-f]*'"
                +" AND (("+ImageSearchIndex.MATCH+") OR (e.version="+ImageSearchIndex.VERSION
                +" AND e.uri='"+ImageSearchIndex.PENDING+"'))";
    }

    static void copyToPortable(SQLiteDatabase db, String alias) {
        db.execSQL("INSERT INTO "+alias+"."+TABLE+"("+FIELDS+")"
                +" SELECT e.media_id,e.version,'"+ImageSearchIndex.PENDING+"',0,0,0,0,"
                +" e.digest,e.summary,e.dino_global,e.sscd,e.dino,e.local"
                +" FROM main."+TABLE+" e JOIN main.media m ON m.id=e.media_id WHERE "+portableWhere());
    }

    /** Validates native image_search_features in a staged v4 DB. Returns row count, or -1 if version mismatched. */
    static int validateStaged(SQLiteDatabase stage, boolean expectPresent) throws IOException {
        boolean present=available(stage);
        if (present!=expectPresent) throw new IOException("备份的可选数据不完整");
        if (!present) return 0;
        Set<String> cols=new HashSet<>();
        try (Cursor info=stage.rawQuery("PRAGMA table_info("+TABLE+")",null)) {
            while (info.moveToNext()) cols.add(info.getString(1));
        }
        if (!cols.equals(EXPECTED_COLUMNS)) throw new IOException("以图搜图索引表结构无效");
        int total=0;
        try (Cursor c=stage.rawQuery("SELECT COUNT(*) FROM "+TABLE,null)) {
            if (c.moveToFirst()) total=c.getInt(0);
        }
        if (total==0) return 0;
        try (Cursor badVer=stage.rawQuery("SELECT 1 FROM "+TABLE+" WHERE version<>? LIMIT 1",
                new String[]{Integer.toString(ImageSearchIndex.VERSION)})) {
            if (badVer.moveToFirst()) return -1;
        }
        try (Cursor invalid=stage.rawQuery("SELECT 1 FROM "+TABLE
                +" WHERE media_id<=0 OR digest IS NULL OR length(digest)<>64 OR digest GLOB '*[^0-9a-f]*'"
                +" OR summary IS NULL OR length(summary) NOT BETWEEN 144 AND 1296 OR (length(summary)-144)%8<>0"
                +" OR local IS NULL OR length(local) NOT BETWEEN 0 AND 7200 OR length(local)%20<>0"
                +" OR dino IS NULL OR length(dino)<>"+(6*ImageSearchIndex.DINO_DIMS)
                +" OR dino_global IS NULL OR length(dino_global)<>"+ImageSearchIndex.DINO_DIMS
                +" OR sscd IS NULL OR length(sscd)<>"+ImageSearchIndex.SSCD_DIMS+" LIMIT 1",null)) {
            if (invalid.moveToFirst()) throw new IOException("以图搜图索引记录无效");
        }
        stage.execSQL("UPDATE "+TABLE+" SET uri=?,bytes=0,modified=0,width=0,height=0 WHERE uri<>?",
                new Object[]{ImageSearchIndex.PENDING,ImageSearchIndex.PENDING});
        return total;
    }

    static void restore(SQLiteDatabase db) {
        db.execSQL("INSERT INTO "+TABLE+"("+FIELDS+")"
                +" SELECT m.id,e.version,CASE WHEN m.offline=0 AND m.hash=e.digest THEN m.uri ELSE ? END,"
                +" COALESCE(m.size,0),COALESCE(m.date_modified,0),COALESCE(m.width,0),COALESCE(m.height,0),"
                +" e.digest,e.summary,e.dino_global,e.sscd,e.dino,e.local"
                +" FROM restored."+TABLE+" e JOIN media m ON m.id=e.media_id WHERE m.is_video=0",
                new Object[]{ImageSearchIndex.PENDING});
        ImageSearchIndex.notifyVectorCacheDirty();
    }
}
