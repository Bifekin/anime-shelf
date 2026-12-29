package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * Batch conflict resolution helpers for file tasks (COPY / MOVE / RESTORE):
 * - Batch skip conflicts -> marks FAILED items as SKIPPED and completes task if no pending/failed left.
 * - Batch safe overwrite -> moves cataloged local conflicting destination media (and its exclusive XMP)
 *   into private trash via FileOperations.trash(...) before committing incoming item, with rollback on failure.
 */
final class TransferConflictResolver {
    private TransferConflictResolver() {}

    static final String RECOVERY="新文件提交失败，原目标未能自动恢复。请在回收站核对并恢复原目标，若未找到请在文件任务中核对中断操作。";
    static final class Outcome {
        boolean recoveryRequired(){return notes.stream().anyMatch(note->note.endsWith(RECOVERY));}
        final int resolved;
        final int skipped;
        final int failed;
        final List<String> notes;

        Outcome(int resolved, int skipped, int failed, List<String> notes) {
            this.resolved = resolved;
            this.skipped = skipped;
            this.failed = failed;
            this.notes = notes;
        }
    }

    // File tasks already on disk use these messages. Keep the partial index and the row action in sync.
    private static final String[] CONFLICT_TEXT = {"目标已有", "目标共享", "目标位置已有", "重名"};
    static String nonConflictSql(String column) {
        String probe = "instr(" + column + ",'";
        return "NOT (" + probe + String.join("')>0 OR " + probe, CONFLICT_TEXT) + "')>0)";
    }

    static boolean isConflictItem(FileJobs.Item item) {
        if (item == null || !"FAILED".equals(item.status) || item.error == null) return false;
        for (String text : CONFLICT_TEXT) if (item.error.contains(text)) return true;
        return false;
    }

    static Outcome skipConflicts(Context context, String taskId, Collection<String> selectedItemIds) throws IOException {
        FileJobs jobs = FileJobs.get(context);
        if (jobs.running(taskId) || !jobs.schedule(taskId)) throw new IOException("任务正在处理中，请先停止");
        int skipped;
        try {
            synchronized (SidecarManager.LOCK) {
                FileJobs.Summary summary = jobs.summary(taskId);
                if (summary == null) throw new IOException("任务不存在");
                if (!supportsConflictBatch(summary.operation) || summary.epoch != FileJobs.epoch(context))
                    throw new IOException("任务状态已变化，请刷新后重试");
                skipped = jobs.skipFailed(taskId, selectedItemIds);
                if (skipped > 0) jobs.finishConverge(taskId);
            }
        } finally {
            jobs.unschedule(taskId);
        }
        if (skipped > 0) broadcastChanged(context, taskId);
        return new Outcome(0, skipped, 0, new ArrayList<>());
    }

    private record ApprovedTarget(String item, long media, String sourceProof, String destination, String name,
                                  long target, String targetUri, String targetPath, String proof,
                                  String canonical, String legacy, boolean shared) {}

    static final class OverwritePreview {
        final int overwriteable;
        final int protectedCount;
        private final String task;
        private final long epoch;
        private final String operation;
        private final List<ApprovedTarget> approved;

        private OverwritePreview(String task, FileJobs.Summary summary, List<ApprovedTarget> approved, int protectedCount) {
            this.task = task;
            epoch = summary == null ? -1 : summary.epoch;
            operation = summary == null ? null : summary.operation;
            this.approved = List.copyOf(approved);
            overwriteable = approved.size();
            this.protectedCount = protectedCount;
        }
    }

    private static String sidecarProof(FileOperations files, StorageAccess.Ref ref) throws Exception {
        return ref == null ? null : ref.token() + "\n" + files.proof(ref);
    }

    private static ApprovedTarget identify(FileOperations files, FileJobs.Item item,
            StorageAccess.Ref dir, String name, Models.MediaItem target) throws Exception {
        if (target == null || target.id == item.media || target.offline || target.hidden || target.path == null)
            throw new IOException("重名目标不可安全覆盖");
        File file = new File(target.path);
        File actual = resolveExistingTargetFile(files,dir,name);
        if (actual == null || !file.isFile() || java.nio.file.Files.isSymbolicLink(file.toPath())
                || java.nio.file.Files.isSymbolicLink(actual.toPath())
                || !java.nio.file.Files.isSameFile(actual.toPath(),file.toPath()))
            throw new IOException("重名目标身份不明");
        TransferDirectories.Listing folder = files.directories.get(dir);
        return new ApprovedTarget(item.id, item.media, item.sourceProof, dir.token(), name, target.id,
                target.uri, target.path, files.proof(new StorageAccess.Ref(null, file)).toString(),
                sidecarProof(files,folder.named(SidecarManager.canonicalName(target))),
                sidecarProof(files,folder.named(SidecarManager.legacyName(target))),
                folder.sharesCanonicalXmp(target.name));
    }

    static OverwritePreview previewSafeOverwrite(Context context, String taskId, Collection<String> selectedItemIds) {
        FileJobs jobs = FileJobs.get(context);
        FileJobs.Summary summary = jobs.summary(taskId);
        if (summary == null || !supportsConflictBatch(summary.operation) || summary.epoch != FileJobs.epoch(context))
            return new OverwritePreview(taskId, summary, List.of(), 0);
        FileOperations files = new FileOperations(context);
        AppDatabase db = AppDatabase.get(context);
        List<ApprovedTarget> approved = new ArrayList<>();
        int[] protectedCount = {0};
        jobs.eachFailed(taskId, selectedItemIds, item -> {
            if (!isConflictItem(item)) return;
            try {
                Models.MediaItem sourceMedia = db.getMedia(item.media);
                if (sourceMedia == null) {
                    protectedCount[0]++;
                    return;
                }
                StorageAccess.Ref destDir = "RESTORE".equals(summary.operation)
                        ? files.resolveRestoreDirectory(sourceMedia)
                        : files.storage.resolved(files.storage.fromToken(item.dir));
                if (destDir == null || destDir.file == null) {
                    protectedCount[0]++;
                    return;
                }
                String targetName = item.target != null && !item.target.isEmpty() ? item.target : item.name;
                File targetFile = resolveExistingTargetFile(files, destDir, targetName);
                Models.MediaItem existingTarget = findCatalogedLiveMedia(db, targetFile);
                files.requireSourceSnapshot(sourceMedia, item.sourceProof);
                approved.add(identify(files,item,destDir,targetName,existingTarget));
            } catch (Exception ignored) {
                protectedCount[0]++;
            }
        });
        return new OverwritePreview(taskId, summary, approved, protectedCount[0]);
    }

    static int countSafeOverwriteTargets(Context context, String taskId, Collection<String> selectedItemIds) {
        return previewSafeOverwrite(context, taskId, selectedItemIds).overwriteable;
    }

    static boolean supportsConflictBatch(String operation) {
        return "COPY".equals(operation) || "MOVE".equals(operation) || "RESTORE".equals(operation);
    }

    static Outcome safeOverwrite(Context context, String taskId, OverwritePreview preview,
                                 TaskUi.Progress progress) throws Exception {
        return safeOverwrite(context, taskId, preview, progress, new FileOperations(context));
    }

    static Outcome safeOverwrite(Context context, String taskId, OverwritePreview preview,
                                 TaskUi.Progress progress, FileOperations files) throws Exception {
        if (preview == null || !Objects.equals(taskId,preview.task)) throw new IOException("请先确认此任务的覆盖范围");
        FileJobs jobs = FileJobs.get(context);
        if (jobs.running(taskId)) throw new IOException("任务正在处理中，请先停止");
        FileJobs.Summary summary = jobs.summary(taskId);
        if (summary == null) throw new IOException("任务不存在");
        if (!supportsConflictBatch(summary.operation)) {
            throw new IOException("当前任务类型不支持安全覆盖");
        }
        if (summary.epoch != FileJobs.epoch(context)) {
            jobs.state(taskId, "LIBRARY_CHANGED");
            throw new IOException("图库已更换，旧任务已停用");
        }

        if (preview.epoch != summary.epoch || !Objects.equals(preview.operation,summary.operation))
            throw new IOException("任务已变化，请重新检查覆盖范围");
        AppDatabase db = AppDatabase.get(context);
        int resolved = 0, skipped = 0, failed = preview.protectedCount;
        List<String> notes = new ArrayList<>();

        try {
            for (ApprovedTarget approved : preview.approved) {
                if (progress != null) progress.check();
                FileJobs.Item item = jobs.itemById(taskId, approved.item());
                if (!isConflictItem(item) || jobs.running(taskId)) {
                    skipped++;
                    notes.add("任务项已变化，未覆盖");
                    continue;
                }

                try {
                    synchronized (SidecarManager.LOCK) {
                        if (summary.epoch != FileJobs.epoch(context)) {
                            throw new IOException("图库已更换，旧任务已停用");
                        }
                        Models.MediaItem sourceMedia = db.getMedia(item.media);
                        if (sourceMedia == null || !Objects.equals(item.uri, sourceMedia.uri)
                                || !Objects.equals(item.name, sourceMedia.name)
                                || (item.sourcePath != null && !Objects.equals(item.sourcePath, sourceMedia.path))) {
                            throw new IOException("源文件位置或记录已改变，请核对后重新选择");
                        }
                        files.requireSourceSnapshot(sourceMedia, item.sourceProof);

                        StorageAccess.Ref destDir = "RESTORE".equals(summary.operation)
                                ? files.resolveRestoreDirectory(sourceMedia)
                                : files.storage.resolved(files.storage.fromToken(item.dir));
                        if (destDir == null || destDir.file == null) {
                            String msg = "重名冲突：目标为 SAF 目录，不支持安全覆盖，请改用编号或跳过";
                            jobs.itemState(item.id, "FAILED", msg);
                            failed++;
                            notes.add(msg);
                            continue;
                        }

                        String targetName = item.target != null && !item.target.isEmpty() ? item.target : item.name;
                        files.directories.clear();
                        File targetFile = resolveExistingTargetFile(files, destDir, targetName);
                        Models.MediaItem existingTarget = findCatalogedLiveMedia(db, targetFile);
                        if (!approved.equals(identify(files,item,destDir,targetName,existingTarget))) {
                            throw new IOException("重名冲突：确认后的目标或侧车已变化，请重新核对");
                        }

                        // Never broaden the confirmed set, even if another target is now cataloged.
                        files.taskItem = "";
                        files.expectedSource = files.sourceSnapshot(existingTarget).toString();
                        files.trash(existingTarget, progress);
                        files.directories.clear();

                        // Step 2: Commit incoming item; if it fails, restore the trashed target back!
                        files.taskItem = item.id;
                        files.expectedSource = item.sourceProof;
                        try {
                            if ("RESTORE".equals(summary.operation)) {
                                String override = !targetName.equals(item.name) ? targetName : null;
                                files.restore(sourceMedia, override, progress);
                            } else {
                                boolean move = !"COPY".equals(summary.operation);
                                files.transferLocked(sourceMedia, destDir, targetName, move, 0, summary.operation, progress);
                            }
                            jobs.itemState(item.id, "DONE", "");
                            resolved++;
                        } catch (Exception commitError) {
                            files.taskItem = "";
                            files.expectedSource = null;
                            try {
                                files.directories.clear();
                                files.restore(db.getMedia(existingTarget.id), progress);
                            } catch (Exception restoreError) {
                                commitError.addSuppressed(restoreError);
                                throw new IOException(RECOVERY,commitError);
                            }
                            throw commitError;
                        } finally {
                            files.taskItem = "";
                            files.expectedSource = null;
                        }
                    }
                } catch (FileOperations.SkipItemException skipEx) {
                    jobs.itemState(item.id, "SKIPPED", skipEx.getMessage() == null ? "已跳过" : skipEx.getMessage());
                    skipped++;
                } catch (Exception itemError) {
                    String msg = SidecarManager.message(itemError);
                    jobs.itemState(item.id, "FAILED", msg);
                    failed++;
                    notes.add(msg);
                }
            }
        } finally {
            files.taskItem = "";
            files.expectedSource = null;
            files.flushMediaChanges();
        }

        boolean stillIncomplete;
        try (Cursor c = jobs.getReadableDatabase().rawQuery(
                "SELECT 1 FROM items WHERE task_id=? AND status NOT IN('DONE','SKIPPED') LIMIT 1",
                new String[]{taskId})) {
            stillIncomplete = c.moveToFirst();
        }
        jobs.state(taskId, stillIncomplete ? "PARTIAL" : "COMPLETE");
        jobs.finishConverge(taskId);
        broadcastChanged(context, taskId);
        return new Outcome(resolved, skipped, failed, notes);
    }

    private static File resolveExistingTargetFile(FileOperations files, StorageAccess.Ref destDir, String targetName) {
        try {
            StorageAccess.Ref ref = files.directories.get(destDir).named(targetName);
            return ref == null ? null : ref.file;
        } catch (Exception unavailable) { return null; }
    }

    private static Models.MediaItem findCatalogedLiveMedia(AppDatabase db, File targetFile) {
        if (targetFile == null) return null;
        String path = targetFile.getAbsolutePath();
        List<Models.MediaItem> matches = db.rawMedia(
                "SELECT * FROM media WHERE path=? AND deleted=0 LIMIT 1",
                new String[]{path}, false);
        if (!matches.isEmpty()) return matches.get(0);
        String canonical = null;
        try {
            canonical = targetFile.getCanonicalPath();
            if (!canonical.equals(path)) {
                matches = db.rawMedia(
                        "SELECT * FROM media WHERE path=? AND deleted=0 LIMIT 1",
                        new String[]{canonical}, false);
                if (!matches.isEmpty()) return matches.get(0);
            }
        } catch (IOException ignored) {}

        String queryPath = canonical != null ? canonical : path;
        matches = db.rawMedia(
                "SELECT * FROM media WHERE path=? COLLATE NOCASE AND deleted=0",
                new String[]{queryPath}, false);
        File targetParent = targetFile.getParentFile();
        for (Models.MediaItem candidate : matches) {
            if (candidate.path == null || candidate.path.isEmpty()) continue;
            File candFile = new File(candidate.path);
            if (sameDirectory(targetParent, candFile.getParentFile()) && candFile.isFile()) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean sameDirectory(File a, File b) {
        if (a == null || b == null) return false;
        try {
            return a.getCanonicalPath().equalsIgnoreCase(b.getCanonicalPath());
        } catch (IOException ignored) {
            return a.getAbsolutePath().equalsIgnoreCase(b.getAbsolutePath());
        }
    }

    private static void broadcastChanged(Context context, String taskId) {
        context.sendBroadcast(new Intent(context.getPackageName() + ".FILES_CHANGED")
                .setPackage(context.getPackageName())
                .putExtra("finishedFileTask", taskId));
    }
}
