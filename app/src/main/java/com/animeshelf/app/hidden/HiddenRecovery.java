package com.animeshelf.app.hidden;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.media.MediaScannerConnection;
import android.util.Log;

import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.Models;
import com.animeshelf.app.SidecarManager;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class HiddenRecovery {
    private static final ExecutorService WORKER =
            Executors.newSingleThreadExecutor(task -> new Thread(task, "AnimeShelf-HiddenRecovery"));

    private HiddenRecovery() {}

    public static void request(AppDatabase library) { request(library, null); }

    public static void request(AppDatabase library, Runnable done) {
        WORKER.execute(() -> {
            try {
                recover(library);
                syncMediaStore(library);
            } catch (RuntimeException failure) {
                Log.w("AnimeShelf", "Hidden media recovery failed", failure);
            } finally {
                if (done != null) done.run();
            }
        });
    }

    static void recover(AppDatabase library) {
        HiddenEngine engine = new HiddenEngine(library);
        List<Long> pending = new ArrayList<>();
        SQLiteDatabase sql = library.getWritableDatabase();
        try (Cursor rows = sql.rawQuery("SELECT media_id FROM hidden_records WHERE state<>1 ORDER BY media_id", null)) {
            while (rows.moveToNext()) pending.add(rows.getLong(0));
        }
        for (long id : pending) {
            synchronized (SidecarManager.LOCK) {
                HiddenEngine.Entry entry = HiddenEngine.load(sql, id);
                Models.MediaItem media = library.getMedia(id);
                if (entry == null || entry.state() == HiddenStore.HIDDEN || media == null || !engine.integration.isLive(id))
                    continue;
                if (entry.hiding() ? media.hidden || !entry.originalUri().equals(media.uri)
                        : !media.hidden || !entry.hidden().getPath().equals(media.path)) continue;
                try {
                    boolean moved = HiddenEngine.reconcile(entry, false);
                    engine.commit(sql, List.of(new HiddenEngine.Completed(new HiddenEngine.Prepared(media, entry), moved)));
                } catch (Exception unresolved) {
                    Log.w("AnimeShelf", "Hidden media pair still pending for id " + id);
                }
            }
        }
    }

    private record Sync(long id, String oldUri, String path, boolean hide) {}

    private static void syncMediaStore(AppDatabase library) {
        SQLiteDatabase sql = library.getWritableDatabase();
        List<Sync> pending = new ArrayList<>();
        try (Cursor c = sql.rawQuery("SELECT media_id,old_uri,path,hide FROM hidden_store_sync", null)) {
            while (c.moveToNext()) pending.add(new Sync(c.getLong(0), c.getString(1), c.getString(2), c.getInt(3) == 1));
        }
        java.util.Map<String,List<Sync>> scans = new java.util.HashMap<>();
        for (Sync row : pending) {
            synchronized (SidecarManager.LOCK) {
                Models.MediaItem media = library.getMedia(row.id);
                try {
                    File path = new File(row.path);
                    if (media != null && (row.hide
                            ? HiddenStorage.stat(path) == null
                            : !media.hidden && row.path.equals(media.path) && path.isFile())) {
                        scans.computeIfAbsent(row.path, ignored -> new ArrayList<>()).add(row);
                    } else {
                        clear(sql, row);
                    }
                } catch (Exception unavailable) {
                    Log.w("AnimeShelf", "MediaStore sync still pending for id " + row.id);
                }
            }
        }
        if (scans.isEmpty()) return;
        // Scan the old, now missing path so Android removes its stale index entry.
        // Deleting a MediaStore URI directly can unlink a different file that reused that path.
        MediaScannerConnection.scanFile(library.appContext(), scans.keySet().toArray(new String[0]), null, (path, uri) -> {
            List<Sync> rows=scans.get(path);
            if(rows!=null)for(Sync row:rows)if(row.hide || uri!=null) clear(sql,row);
        });
    }

    private static void clear(SQLiteDatabase sql, Sync row) {
        sql.delete("hidden_store_sync", "media_id=? AND old_uri=? AND path=? AND hide=?",
                new String[]{Long.toString(row.id), row.oldUri, row.path, row.hide ? "1" : "0"});
    }
}
