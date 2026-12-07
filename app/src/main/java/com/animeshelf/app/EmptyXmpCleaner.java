package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Safe empty-shell XMP cleaner:
 * 1. Uses a fast indexed SQL query for zero-metadata SAVED candidates (never scans 50k files).
 * 2. Verifies 4 safety gates under SidecarManager.LOCK:
 *    - No in-flight file_journal (STAGING / COMMITTED / PURGING) for any same-stem sibling.
 *    - All live same-stem siblings have 0 tags, 0 rating, favorite=0, and status='SAVED'.
 *    - The .xmp file itself passes XmpCodec.isEmptyShell(raw) (no third-party fields, valid XML).
 *    - mtime & size have not changed during inspection before deletion.
 * 3. Atomically resets sidecar_jobs.baseline_hash = NULL, file_modified = 0, file_size = 0, error = NULL
 *    and deletes sidecar_receipts for all siblings so the next scan yields NO_FILE (zero false conflicts),
 *    without touching media, albums, covers, model recommendations, or image search tables.
 */
final class EmptyXmpCleaner {
    private EmptyXmpCleaner() {}

    static final class Summary {
        int cleanableFiles;
        int cleanedFiles;
        int affectedMediaCount;
        int skippedThirdParty;
        int skippedPendingOrSibling;
        int skippedChangedOrFailed;
    }

    private static final class Group {
        final String sidecarKey;
        final List<Models.MediaItem> candidates = new ArrayList<>();

        Group(String sidecarKey) {
            this.sidecarKey = sidecarKey;
        }
    }

    static Summary preview(Context context, TaskUi.Progress progress) throws Exception {
        return run(context, false, progress);
    }

    static Summary clean(Context context, TaskUi.Progress progress) throws Exception {
        Summary summary = run(context, true, progress);
        if (summary.cleanedFiles > 0) {
            context.sendBroadcast(new Intent(context.getPackageName() + ".FILES_CHANGED")
                    .setPackage(context.getPackageName()));
        }
        return summary;
    }

    private static Summary run(Context context, boolean deleteFiles, TaskUi.Progress progress) throws Exception {
        Summary summary = new Summary();
        AppDatabase db = AppDatabase.get(context);
        StorageAccess access = new StorageAccess(context);
        Map<String, Group> groups = loadCandidateGroups(db);
        if (groups.isEmpty()) return summary;

        Map<String, Map<String, StorageAccess.Ref>> dirCache = new HashMap<>();
        int processed = 0;
        int total = groups.size();

        for (Group group : groups.values()) {
            if (progress != null) {
                progress.check();
                if (processed % 16 == 0) {
                    progress.set((deleteFiles ? "清理空 XMP " : "检查空 XMP ") + processed + " / " + total);
                }
            }
            processed++;

            synchronized (SidecarManager.LOCK) {
                if (progress != null) progress.check();
                Models.MediaItem rep = group.candidates.get(0);

                // Gate 1 & 2: Load ALL non-deleted same-stem siblings (including offline ones!) and verify none
                // are offline, have metadata, non-SAVED status, in-flight file_journal tasks, or active FileJobs items.
                List<Long> siblingIds = new ArrayList<>();
                List<String> siblingNames = new ArrayList<>();
                boolean siblingsClean = true;
                SQLiteDatabase readable = db.getReadableDatabase();
                try (Cursor c = readable.rawQuery(
                        "SELECT m.id, m.tag_count, m.rating, m.favorite, m.offline, m.name, COALESCE(j.status,'SAVED') "
                                + "FROM media m LEFT JOIN sidecar_jobs j ON j.media_id=m.id "
                                + "WHERE m.sidecar_key=? AND m.deleted=0",
                        new String[]{group.sidecarKey})) {
                    while (c.moveToNext()) {
                        long mid = c.getLong(0);
                        int tagCount = c.getInt(1);
                        int rating = c.getInt(2);
                        int fav = c.getInt(3);
                        int offline = c.getInt(4);
                        String sibName = c.getString(5);
                        String status = c.getString(6);
                        siblingIds.add(mid);
                        if (sibName != null && !sibName.isEmpty()) siblingNames.add(sibName);
                        if (offline != 0 || tagCount != 0 || rating != 0 || fav != 0 || !"SAVED".equals(status)) {
                            siblingsClean = false;
                        }
                    }
                }
                if (siblingIds.isEmpty() || !siblingsClean) {
                    summary.skippedPendingOrSibling++;
                    continue;
                }
                if (hasInFlightFileTask(readable, siblingIds) || hasActiveFileJobItem(context, siblingIds)) {
                    summary.skippedPendingOrSibling++;
                    continue;
                }

                StorageAccess.Ref dir;
                StorageAccess.Ref sidecar;
                try {
                    dir = access.directory(rep);
                    String canonicalName = SidecarManager.baseName(rep.name) + ".xmp";
                    boolean pendingWrite = access.hasPendingWrite(dir, canonicalName);
                    if (!pendingWrite) {
                        for (String sibName : siblingNames) {
                            if (access.hasPendingWrite(dir, sibName + ".xmp")) {
                                pendingWrite = true;
                                break;
                            }
                        }
                    }
                    if (pendingWrite) {
                        summary.skippedPendingOrSibling++;
                        continue;
                    }
                    String dirToken = dir.token();
                    Map<String, StorageAccess.Ref> files = dirCache.get(dirToken);
                    if (files == null) {
                        files = new SidecarManager.IndexedSidecars(access.list(dir));
                        if (dirCache.size() > 16) dirCache.clear();
                        dirCache.put(dirToken, files);
                    }
                    StorageAccess.Ref canonical = SidecarManager.named(files, canonicalName);
                    StorageAccess.Ref legacyRef = null;
                    boolean multipleLegacy = false;
                    for (String sibName : siblingNames) {
                        StorageAccess.Ref candidate = SidecarManager.named(files, sibName + ".xmp");
                        if (candidate != null) {
                            if (legacyRef != null && !legacyRef.token().equals(candidate.token())) {
                                multipleLegacy = true;
                                break;
                            }
                            legacyRef = candidate;
                        }
                    }
                    if (multipleLegacy || (canonical != null && legacyRef != null)) {
                        // Do not delete when canonical and legacy (or multiple legacy) files coexist.
                        summary.skippedPendingOrSibling++;
                        continue;
                    }
                    sidecar = canonical != null ? canonical : legacyRef;
                } catch (Exception unavailable) {
                    summary.skippedChangedOrFailed++;
                    continue;
                }

                if (sidecar == null) {
                    continue;
                }

                // Gate 3: Inspect XMP content and ensure it is a pure empty shell without third-party fields.
                long beforeMod = sidecar.modified();
                long beforeSize = sidecar.size();
                byte[] raw;
                try {
                    raw = access.read(sidecar, 16 * 1024 * 1024);
                } catch (Exception readError) {
                    summary.skippedChangedOrFailed++;
                    continue;
                }
                if (!XmpCodec.isEmptyShell(raw)) {
                    classifyNonEmpty(raw, summary);
                    continue;
                }

                summary.cleanableFiles++;
                summary.affectedMediaCount += siblingIds.size();

                if (!deleteFiles) continue;

                // Gate 4: Re-verify mtime & size before unlinking, then reset DB baseline FIRST (crash-safe)
                // and unlink disk file. If crash occurs between DB reset and unlink, next scan smoothly
                // re-imports the empty XMP with zero false conflicts.
                try {
                    if (sidecar.file != null) {
                        long nowMod = sidecar.modified();
                        long nowSize = sidecar.size();
                        if (nowMod != beforeMod || nowSize != beforeSize) {
                            summary.skippedChangedOrFailed++;
                            continue;
                        }
                    }
                    resetSidecarJobs(db.getWritableDatabase(), siblingIds);
                    access.delete(sidecar);
                    dirCache.remove(dir.token());
                    summary.cleanedFiles++;
                } catch (Exception deleteError) {
                    summary.skippedChangedOrFailed++;
                }
            }
        }
        return summary;
    }

    private static Map<String, Group> loadCandidateGroups(AppDatabase db) {
        Map<String, Group> groups = new LinkedHashMap<>();
        List<Models.MediaItem> candidates = db.rawMedia(
                "SELECT m.* FROM media m "
                        + "JOIN sidecar_jobs j ON j.media_id=m.id "
                        + "WHERE m.deleted=0 AND m.offline=0 "
                        + "AND m.tag_count=0 AND m.rating=0 AND m.favorite=0 "
                        + "AND j.status='SAVED' AND j.baseline_hash IS NOT NULL "
                        + "ORDER BY m.volume, m.folder_key, m.sidecar_key, m.id",
                null, false);
        for (Models.MediaItem m : candidates) {
            String key = LibrarySchema.key(m.volume, m.relativePath, m.name);
            groups.computeIfAbsent(key, Group::new).candidates.add(m);
        }
        return groups;
    }

    private static boolean hasInFlightFileTask(SQLiteDatabase readable, List<Long> mediaIds) {
        if (mediaIds.isEmpty()) return false;
        String[] args = new String[mediaIds.size()];
        for (int i = 0; i < mediaIds.size(); i++) args[i] = Long.toString(mediaIds.get(i));
        try (Cursor c = readable.rawQuery(
                "SELECT 1 FROM file_journal WHERE media_id IN(" + BulkMetadataEdit.marks(mediaIds.size())
                        + ") AND status IN('STAGING','COMMITTED','PURGING') LIMIT 1", args)) {
            return c.moveToFirst();
        }
    }

    private static boolean hasActiveFileJobItem(Context context, List<Long> mediaIds) {
        if (mediaIds.isEmpty()) return false;
        String[] args = new String[mediaIds.size()];
        for (int i = 0; i < mediaIds.size(); i++) args[i] = Long.toString(mediaIds.get(i));
        try (Cursor c = FileJobs.get(context).getReadableDatabase().rawQuery(
                "SELECT 1 FROM items i JOIN tasks t ON t.id=i.task_id "
                        + "WHERE i.media_id IN(" + BulkMetadataEdit.marks(mediaIds.size()) + ") "
                        + "AND t.status IN('PENDING','RUNNING','PAUSED','PARTIAL') "
                        + "AND i.status NOT IN('DONE','SKIPPED') LIMIT 1", args)) {
            return c.moveToFirst();
        }
    }

    private static void classifyNonEmpty(byte[] raw, Summary summary) {
        try {
            XmpCodec.Data parsed = XmpCodec.read(raw);
            if (parsed.hasUnknownFields) {
                summary.skippedThirdParty++;
            } else {
                summary.skippedPendingOrSibling++;
            }
        } catch (Exception corrupt) {
            summary.skippedThirdParty++;
        }
    }

    private static void resetSidecarJobs(SQLiteDatabase sql, List<Long> mediaIds) {
        if (mediaIds.isEmpty()) return;
        String marks = BulkMetadataEdit.marks(mediaIds.size());
        String[] args = new String[mediaIds.size()];
        for (int i = 0; i < mediaIds.size(); i++) args[i] = Long.toString(mediaIds.get(i));
        sql.beginTransaction();
        try {
            sql.execSQL("UPDATE sidecar_jobs SET status='SAVED',baseline_hash=NULL,file_modified=0,file_size=0,error=NULL WHERE media_id IN(" + marks + ")", args);
            sql.execSQL("DELETE FROM sidecar_receipts WHERE media_id IN(" + marks + ")", args);
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
    }
}
