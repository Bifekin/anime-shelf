package com.animeshelf.app.hidden;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.util.Log;

import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.Models;
import com.animeshelf.app.SidecarManager;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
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
                    File root = HiddenStorage.root(entry.volume());
                    HiddenEngine.Prepared row = new HiddenEngine.Prepared(media, entry, root);
                    engine.commit(sql, List.of(HiddenEngine.reconcile(row, entry.imageKey(), false)));
                } catch (Exception unresolved) {
                    Log.w("AnimeShelf", "Hidden media pair still pending for id " + id);
                }
            }
        }
    }

    static final int SYNC_BATCH_SIZE = 128;

    record Sync(long rowId, long id, String oldUri, String path, boolean hide) {}

    private static void syncMediaStore(AppDatabase library) {
        SQLiteDatabase sql = library.getWritableDatabase();
        Map<String, List<Sync>> scans = new HashMap<>();
        List<Sync> stale = new ArrayList<>(SYNC_BATCH_SIZE);
        try (Cursor c = sql.rawQuery("SELECT s.rowid,s.media_id,s.old_uri,s.path,s.hide,"
                + "m.id,m.hidden,m.path FROM hidden_store_sync s LEFT JOIN media m"
                + " ON m.id=s.media_id AND m.deleted IN(0,1)", null)) {
            while (c.moveToNext()) {
                Sync row = new Sync(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getInt(4) == 1);
                File path = new File(row.path);
                try {
                    boolean current = !c.isNull(5) && (row.hide
                            || c.getInt(6) == 0 && row.path.equals(c.getString(7)));
                    if (!current || row.hide && HiddenStorage.stat(path) != null) {
                        stale.add(row);
                    } else if (row.hide || path.isFile()) {
                        scans.computeIfAbsent(row.path, ignored -> new ArrayList<>()).add(row);
                    }
                } catch (IOException unavailable) {
                    Log.w("AnimeShelf", "MediaStore sync still pending for id " + row.id);
                }
            }
        }
        for (int start = 0; start < stale.size(); start += SYNC_BATCH_SIZE)
            clear(sql, stale.subList(start, Math.min(start + SYNC_BATCH_SIZE, stale.size())));
        if (scans.isEmpty()) return;

        // Scan a missing old path so Android clears its stale index. Direct URI deletion can unlink a replacement.
        ScanCompletion completion = new ScanCompletion(sql, scans, WORKER);
        MediaScannerConnection.scanFile(library.appContext(), scans.keySet().toArray(new String[0]), null, completion::accept);
    }

    static final class ScanCompletion {
        private final SQLiteDatabase sql;
        private final Map<String, List<Sync>> pending;
        private final Executor worker;
        private List<Sync> ready = new ArrayList<>(SYNC_BATCH_SIZE);

        ScanCompletion(SQLiteDatabase sql, Map<String, List<Sync>> scans, Executor worker) {
            this.sql = sql;
            pending = new HashMap<>(scans);
            this.worker = worker;
        }

        synchronized void accept(String path, Uri uri) {
            List<Sync> rows = pending.remove(path);
            if (rows == null) return;
            for (Sync row : rows) {
                if (!row.hide && uri == null) continue;
                ready.add(row);
                if (ready.size() == SYNC_BATCH_SIZE) submit();
            }
            if (pending.isEmpty() && !ready.isEmpty()) submit();
        }

        private void submit() {
            List<Sync> completed = ready;
            ready = new ArrayList<>(SYNC_BATCH_SIZE);
            worker.execute(() -> {
                try { clear(sql, completed); }
                catch (RuntimeException failure) { Log.w("AnimeShelf", "MediaStore sync cleanup failed", failure); }
            });
        }
    }

    private static void clear(SQLiteDatabase sql, List<Sync> rows) {
        sql.beginTransactionNonExclusive();
        try (SQLiteStatement delete = sql.compileStatement("DELETE FROM hidden_store_sync"
                + " WHERE rowid=? AND media_id=? AND old_uri=? AND path=? AND hide=?")) {
            // REPLACE assigns a new rowid, so delayed scans cannot consume a newer request for the same path.
            for (Sync row : rows) {
                delete.bindLong(1, row.rowId);
                delete.bindLong(2, row.id);
                delete.bindString(3, row.oldUri);
                delete.bindString(4, row.path);
                delete.bindLong(5, row.hide ? 1 : 0);
                delete.executeUpdateDelete();
            }
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
    }
}
