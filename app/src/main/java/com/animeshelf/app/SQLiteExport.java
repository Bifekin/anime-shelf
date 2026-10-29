package com.animeshelf.app;
import android.database.sqlite.SQLiteDatabase;
final class SQLiteExport {
    static void enqueue(AppDatabase db){
        SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
        try{
            sql.execSQL("INSERT OR IGNORE INTO sidecar_jobs(media_id) SELECT id FROM media WHERE deleted=0 AND excluded=0 AND offline=0");
            sql.execSQL("UPDATE sidecar_jobs SET revision=revision+1,status='PENDING' WHERE media_id IN(SELECT id FROM media WHERE deleted=0 AND excluded=0 AND offline=0)");
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
}
