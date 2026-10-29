package com.animeshelf.app;
import android.content.Context;

/** Pending-state maintenance only. File writes require an explicit save action. */
public final class MetadataQueue {
    private MetadataQueue(){}
    public static void changed(Context context){
        AppDatabase.get(context).getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='PENDING' WHERE status='WAITING_FILE' AND media_id NOT IN(SELECT media_id FROM file_journal WHERE status IN('STAGING','COMMITTED','PURGING'))");
    }
}
