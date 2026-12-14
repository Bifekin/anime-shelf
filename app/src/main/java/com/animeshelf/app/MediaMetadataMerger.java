package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** A confirmed exact-duplicate batch. Physical changes always go through the recoverable file queue. */
public final class MediaMetadataMerger {
    private MediaMetadataMerger() {}

    public static boolean isValidSha256(String hash) {
        if (hash == null || hash.length() != 64) return false;
        for (int i = 0; i < hash.length(); i++) {
            char c = hash.charAt(i);
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F')) return false;
        }
        return true;
    }

    record Image(long id, String uri, String path, String volume, String folder, String parent,
                         String name, long size, long modified, long stack, String hash) {
        Image(Models.MediaItem m, String digest) {
            this(m.id, m.uri, m.path, m.volume, m.relativePath, m.documentParent,
                    m.name, m.size, m.dateModified, m.stackId, digest);
        }
    }

    /** Capture the workbench rows before dispatching to a background worker. */
    public static final class Choice {
        private final SimilarReview.Group group;
        private final long keep;
        private final Map<Long, Image> images = new LinkedHashMap<>();

        public Choice(SimilarReview.Group group, long keepId, List<Models.MediaItem> members) {
            this.group = new SimilarReview.Group(group.leader(), group.signature(), List.copyOf(group.members()),
                    List.copyOf(group.selected()), group.ignored());
            this.keep = keepId;
            for (Models.MediaItem item : members) {
                if (images.put(item.id, new Image(item, item.hash)) != null) throw new IllegalArgumentException("图片重复");
            }
        }

        void validate(Set<Long> batch) throws IOException {
            String signature = images.keySet().stream().sorted().map(String::valueOf).collect(Collectors.joining(","));
            Image keeper = images.get(keep);
            if (images.size() < 2 || keeper == null || group.ignored() || group.leader() < 0
                    || !signature.equals(group.signature()) || incomplete(group.members()) || incomplete(group.selected()))
                throw new IOException("所选图片不完整或已被忽略，请重新核对");
            if (!isValidSha256(keeper.hash)) throw new IOException("保留图缺少有效的 SHA-256");
            for (Image image : images.values()) {
                if (!batch.add(image.id) || !isValidSha256(image.hash) || !keeper.hash.equalsIgnoreCase(image.hash))
                    throw new IOException("只支持整组文件哈希完全相同的图片，每张图片只能处理一次");
            }
        }

        private boolean ordinary() { return group.leader() == 0; }

        private String digest() { return Objects.requireNonNull(images.get(keep)).hash; }

        private boolean incomplete(List<Long> ids) {
            return ids.size() != images.size() || !images.keySet().equals(new HashSet<>(ids));
        }
    }

    // A displayed group can be a filtered subset. Count raw active-run members separately
    // before accepting any live rows, so hidden, pending and stale members cannot disappear.
    static final String LIVE = AutoTagStore.LIVE + " AND m.hidden=0"
            + " AND NOT EXISTS(SELECT 1 FROM hidden_records h WHERE h.media_id=m.id)"
            + " AND NOT EXISTS(SELECT 1 FROM file_journal f WHERE f.media_id=m.id AND " + FileOperations.RECOVERABLE + ")"
            + " AND NOT EXISTS(SELECT 1 FROM sidecar_receipts r WHERE r.media_id=m.id)"
            + " AND NOT EXISTS(SELECT 1 FROM sidecar_jobs j WHERE j.media_id=m.id AND j.status NOT IN('SAVED','PENDING'))"
            + " AND NOT EXISTS(SELECT 1 FROM stack_reconcile s WHERE s.stack_id=m.stack_id)";
    private static final String INDEXED = "SELECT m.*,COALESCE(NULLIF(m.hash,''),e.digest) AS duplicate_hash"
            + " FROM media m JOIN image_search_features e ON e.media_id=m.id AND " + ImageSearchIndex.MATCH
            + " AND e.summary IS NOT NULL AND (NULLIF(m.hash,'') IS NULL OR NULLIF(e.digest,'') IS NULL OR m.hash=e.digest)";

    private static IOException stale() {
        return new IOException("相似组、文件或元数据状态已变化，请刷新后重新核对");
    }

    // Ordinary selections have no cluster or feature rows, even in the image-search build.
    // A stored media.hash may describe a previous file. Only verifyImage can establish equality.
    static List<Models.MediaItem> ordinaryRows(AppDatabase db, List<Long> ids) {
        List<Models.MediaItem> result = new ArrayList<>(ids.size());
        for (int start = 0; start < ids.size(); start += 400) {
            List<Long> page = ids.subList(start, Math.min(start + 400, ids.size()));
            result.addAll(db.rawMedia("SELECT m.* FROM media m WHERE m.id IN("
                    + BulkMetadataEdit.marks(page.size()) + ") AND " + LIVE, StackRepository.args(page), false));
        }
        return result;
    }

    private static List<Models.MediaItem> similarRows(AppDatabase db, Choice choice) throws IOException {
        if (!BuildConfig.IMAGE_SEARCH) throw stale();
        SQLiteDatabase sql = db.getReadableDatabase();
        String leader = Long.toString(choice.group.leader());
        if (DatabaseUtils.longForQuery(sql, "SELECT COUNT(*) FROM similar_image_members WHERE run="
                + ImageSearchIndex.SIMILAR_RUN + " AND leader=?", new String[]{leader}) != choice.images.size())
            throw stale();
        return db.rawMedia(INDEXED
                + " JOIN similar_image_members p ON p.media_id=m.id AND p.run=" + ImageSearchIndex.SIMILAR_RUN
                + " WHERE p.leader=? AND NOT EXISTS(SELECT 1 FROM similar_ignored_groups WHERE signature=?) AND " + LIVE,
                new String[]{leader, choice.group.signature()}, false);
    }

    private static List<Models.MediaItem> current(AppDatabase db, Choice choice) throws IOException {
        SQLiteDatabase sql = db.getReadableDatabase();
        List<Models.MediaItem> rows = choice.ordinary()
                ? ordinaryRows(db, choice.group.members()) : similarRows(db, choice);
        if (rows.size() != choice.images.size()) throw stale();
        Map<Long, Integer> stacks = new HashMap<>();
        for (Models.MediaItem item : rows) {
            Image expected = choice.images.get(item.id);
            if (expected == null || !new Image(item, choice.ordinary() ? expected.hash : item.hash).equals(expected))
                throw stale();
            if (item.stackId > 0) stacks.merge(item.stackId, 1, Integer::sum);
        }
        for (var stack : stacks.entrySet()) {
            // Keeping a lone selected cover never removes a member from its original stack.
            if (choice.ordinary() && stack.getValue() == 1
                    && Objects.requireNonNull(choice.images.get(choice.keep)).stack == stack.getKey()) continue;
            if (DatabaseUtils.longForQuery(sql, "SELECT COUNT(*) FROM media_stack_items WHERE stack_id=?",
                    new String[]{stack.getKey().toString()}) != stack.getValue())
                throw new IOException("已有堆叠还包含其他图片，请先核对堆叠成员");
        }
        return rows;
    }

    private static void checkTasks(FileJobs jobs, Set<Long> media, long epoch) throws IOException {
        List<Long> ids = new ArrayList<>(media);
        for (int start = 0; start < ids.size(); start += 400) {
            List<Long> part = ids.subList(start, Math.min(start + 400, ids.size()));
            try (Cursor pending = jobs.getReadableDatabase().rawQuery(
                    "SELECT 1 FROM tasks t JOIN items i ON i.task_id=t.id WHERE t.epoch=" + epoch
                            + " AND t.status IN('PENDING','RUNNING','PAUSED','PARTIAL')"
                            + " AND i.status NOT IN('DONE','SKIPPED') AND i.media_id IN("
                            + BulkMetadataEdit.marks(part.size()) + ") LIMIT 1", StackRepository.args(part))) {
                if (pending.moveToFirst()) throw new IOException("图片已在文件任务中，请先核对任务进度");
            }
        }
    }

    /** Called only after confirmation. Returns one TRASH task ID for FileWorkUi to start. */
    public static String mergeUnion(Context context, List<Choice> confirmed, long expectedEpoch) throws Exception {
        return mergeUnion(context, confirmed, expectedEpoch, com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision());
    }

    static String mergeUnion(Context context, List<Choice> confirmed, long expectedEpoch, long visibility) throws Exception {
        return mergeUnion(context, confirmed, expectedEpoch, visibility, null);
    }

    static String mergeUnion(Context context, List<Choice> confirmed, long expectedEpoch, long visibility,
                             SameFolderCopies.Plan local) throws Exception {
        List<Choice> choices = List.copyOf(confirmed);
        if (choices.isEmpty() || FileJobs.epoch(context) != expectedEpoch) throw stale();
        FileOperations files = new FileOperations(context);
        FileJobs jobs = FileJobs.get(context);
        SQLiteDatabase sql = files.db.getWritableDatabase();
        if (sql.inTransaction()) throw new IOException("请在当前操作完成后再去重");
        Set<Long> ids = new HashSet<>();
        for (Choice choice : choices) choice.validate(ids);
        checkTasks(jobs, ids, expectedEpoch);

        // Stream file contents outside both the SQLite writer transaction and the sidecar lock.
        Set<String> owners = new HashSet<>();
        Map<Long, JSONObject> proofs = new HashMap<>();
        List<Models.MediaItem> members = new ArrayList<>();
        for (Choice choice : choices) {
            for (Models.MediaItem item : current(files.db, choice)) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("去重已取消");
                proofs.put(item.id, verifyImage(files, item, owners, choice.digest(), local));
                members.add(item);
            }
        }

        synchronized (SidecarManager.LOCK) {
            if (expectedEpoch != FileJobs.epoch(context) || sql != files.db.getWritableDatabase()) throw stale();
            checkTasks(jobs, ids, expectedEpoch);
            files.directories.clear();
            for (Models.MediaItem item : members) {
                files.requireSourceSnapshot(item, Objects.requireNonNull(proofs.get(item.id)).toString());
                checkXmp(files, item);
            }
            if (visibility != com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision()) throw stale();
            Map<Long, String> redundant = new LinkedHashMap<>();
            sql.beginTransactionNonExclusive();
            try {
                if (local != null) local.requireScope(context, files.db, ids);
                for (Choice choice : choices) current(files.db, choice);
                if (DatabaseUtils.longForQuery(sql, "SELECT CAST([value] AS INTEGER) FROM library_settings"
                        + " WHERE [key]='sync_import'", null) != 0) throw stale();
                sql.execSQL("UPDATE library_settings SET [value]='1' WHERE [key]='sync_import'");
                if (BuildConfig.AUTO_TAG) AssistRecommendationCache.beginBulkTags(sql);
                sql.execSQL("CREATE TEMP TABLE IF NOT EXISTS merge_members(id INTEGER PRIMARY KEY)");
                try (SQLiteStatement add = sql.compileStatement("INSERT INTO merge_members VALUES(?)")) {
                    for (Choice choice : choices) {
                        if (Thread.currentThread().isInterrupted()) throw new IOException("去重已取消");
                        for (Image image : choice.images.values()) {
                            add.bindLong(1, image.id);
                            add.executeInsert();
                            if (image.id != choice.keep) {
                                JSONObject proof = Objects.requireNonNull(proofs.get(image.id));
                                redundant.put(image.id, proof.put("dedupKeepId", choice.keep)
                                        .put("dedupHash", image.hash)
                                        .put("dedupOrdinary", choice.ordinary())
                                        .put("dedupKeepProof", proofs.get(choice.keep))
                                        .put("dedupStack", image.stack).toString());
                            }
                        }
                        applyUnion(sql, choice.keep);
                        OriginStore.suggestMerged(sql,choice.keep);
                        sql.execSQL("DELETE FROM merge_members");
                    }
                }
                if (BuildConfig.AUTO_TAG) AssistRecommendationCache.endBulkTags(sql);
                sql.execSQL("UPDATE library_settings SET [value]='0' WHERE [key]='sync_import'");
                if (visibility != com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision()) throw stale();
                if (local != null && !local.scope().valid(context)) throw stale();
                LibrarySchema.bumpLibraryRevision(sql);
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }
            MetadataQueue.changed(context);
            return jobs.createVerifiedTrash(redundant);
        }
    }

    private static void applyUnion(SQLiteDatabase sql, long keep) {
        applyUnion(sql,keep,Set.of());
    }

    static void applyUnion(SQLiteDatabase sql,long keep,Set<Long> excluded) {
        String filter=excluded.isEmpty()?"":" WHERE (t.media_id="+keep+" OR t.tag_id NOT IN ("
                +excluded.stream().map(String::valueOf).collect(Collectors.joining(","))+"))";
        // Read each complete group before replacing existing pairs. With sync_import enabled
        // the sidecar revision is advanced exactly once, including album-only unions.
        sql.execSQL("INSERT OR REPLACE INTO media_tags(media_id,tag_id,source,confidence,confirmed)"
                + " SELECT ?,t.tag_id,CASE WHEN MAX(t.source='MANUAL') THEN 'MANUAL'"
                + " ELSE COALESCE(MAX(CASE WHEN t.media_id=? THEN t.source END),MAX(t.source)) END,"
                + "MAX(t.confidence),MAX(t.confirmed) FROM merge_members g"
                + " CROSS JOIN media_tags t ON t.media_id=g.id"+filter+" GROUP BY t.tag_id", new Object[]{keep, keep});
        sql.execSQL("INSERT INTO album_items(album_id,media_id,position,added_at)"
                + " SELECT ai.album_id,?,(SELECT COALESCE(MAX(x.position),0)+1 FROM album_items x"
                + " WHERE x.album_id=ai.album_id),? FROM merge_members g"
                + " CROSS JOIN album_items ai ON ai.media_id=g.id JOIN albums a ON a.id=ai.album_id"
                + " WHERE a.is_smart=0 AND NOT EXISTS(SELECT 1 FROM album_items old"
                + " WHERE old.album_id=ai.album_id AND old.media_id=?) GROUP BY ai.album_id",
                new Object[]{keep, System.currentTimeMillis(), keep});
        sql.execSQL("UPDATE media SET tag_count=(SELECT COUNT(*) FROM media_tags WHERE media_id=media.id),"
                + "rating=(SELECT MAX(rating) FROM media WHERE id IN(SELECT id FROM merge_members)),"
                + "favorite=(SELECT MAX(favorite) FROM media WHERE id IN(SELECT id FROM merge_members)) WHERE id=?",
                new Object[]{keep});
        sql.execSQL("INSERT OR IGNORE INTO sidecar_jobs(media_id) VALUES(?)", new Object[]{keep});
        sql.execSQL("UPDATE sidecar_jobs SET revision=revision+1,status='PENDING',error=NULL WHERE media_id=?",
                new Object[]{keep});
    }

    static JSONObject verifyImage(FileOperations files, Models.MediaItem item, Set<String> owners,
                                          String expectedHash, SameFolderCopies.Plan local) throws Exception {
        StorageAccess access = files.storage;
        StorageAccess.Ref dir = access.requireOrdinaryLocation(access.directory(item), "无法处理隐藏目录中的图片");
        if (local != null) local.verifyFolder(item.id, dir);
        StorageAccess.Ref image = files.directories.get(dir).named(item.name);
        if (image == null || item.size <= 0 || image.size() != item.size || image.modified() <= 0) throw stale();
        if (image.file != null) {
            File actual = image.file.getCanonicalFile();
            if (!actual.equals(new File(item.path).getCanonicalFile())) throw stale();
            Uri uri = Uri.parse(item.uri);
            String path = uri.getPath();
            if ("file".equals(uri.getScheme()) && (path == null || !actual.equals(new File(path).getCanonicalFile())))
                throw stale();
        }
        JSONObject snapshot = files.sourceSnapshot(item);
        JSONObject proof = files.proof(image);
        FileOperations.compareProof(snapshot, proof);
        if (!expectedHash.equalsIgnoreCase(proof.getString("sha256"))) throw new IOException("图片内容已变化，已保留原文件");
        String key = proof.has("owner") && !proof.optString("identity").startsWith("null|")
                ? proof.getString("owner") : image.token();
        if (!owners.add(key)) throw new IOException("多条记录指向同一文件，无法安全去重");
        return snapshot;
    }

    static StorageAccess.Ref checkXmp(FileOperations files, Models.MediaItem item) throws Exception {
        StorageAccess access = files.storage;
        StorageAccess.Ref dir = access.resolved(access.directory(item));
        String canonical = SidecarManager.canonicalName(item), legacy = SidecarManager.legacyName(item);
        if (access.hasPendingWrite(dir, canonical) || access.hasPendingWrite(dir, legacy))
            throw new IOException("XMP 写入尚未恢复，请核对后重试");
        TransferDirectories.Listing listing = files.directories.get(dir);
        if (listing.sharesCanonicalXmp(item.name)) throw new IOException("同名图片可能共享 XMP，请先核对");
        StorageAccess.Ref primary = listing.named(canonical);
        StorageAccess.Ref alternate = legacy == null ? null : listing.named(legacy);
        // Also probe misses on local volumes with coarse directory timestamps. A new XMP
        // must not be mistaken for an absent file just because the cached stamp still matches.
        if (dir.file != null && ((primary == null && new File(dir.file, canonical).exists())
                || (legacy != null && alternate == null && new File(dir.file, legacy).exists()))) throw stale();
        StorageAccess.Ref xmp = SidecarManager.paired(access, primary, alternate);
        String actual = xmp == null ? null : files.proof(xmp).getString("sha256");
        SidecarManager.Job job = new SidecarManager(files.context, files.db).job(item.id);
        if (!Objects.equals(actual, job.baseline)) throw new IOException("外部 XMP 已变化，请先核对元数据");
        return xmp;
    }

    /** A queued task may run much later. Recheck the pair independently of already trashed siblings. */
    static void verifyTaskItem(FileOperations files, Models.MediaItem media, String sourceProof) throws Exception {
        JSONObject proof = new JSONObject(sourceProof);
        if (proof.has("batchUnit")) {
            BatchMerge.verifyTask(files,media,proof);
            return;
        }
        if (proof.has("dedupMode") && !"EXACT_BYTES".equals(proof.getString("dedupMode"))) throw stale();
        long keep = proof.getLong("dedupKeepId");
        String hash = proof.getString("dedupHash");
        // Jobs created before ordinary-selection support always require the search index.
        boolean ordinary = proof.optBoolean("dedupOrdinary", false);
        if (keep == media.id || !isValidSha256(hash) || (!ordinary && !BuildConfig.IMAGE_SEARCH)) throw stale();
        // Share the task's directory listings and I/O buffer. Image hashes and XMP contents
        // are still read from disk for each pair, including retries.
        String[] args = {Long.toString(keep), Long.toString(media.id)};
        List<Models.MediaItem> rows = ordinary ? ordinaryRows(files.db, List.of(keep, media.id))
                : files.db.rawMedia(INDEXED + " WHERE m.id IN(?,?) AND " + LIVE, args, false);
        if (rows.size() != 2) throw stale();
        Set<String> owners = new HashSet<>();
        // Verify the keeper last so a large, slow redundant image cannot postpone the
        // handoff to trash after the keeper has already been checked.
        if (rows.get(0).id == keep) java.util.Collections.swap(rows, 0, 1);
        for (Models.MediaItem item : rows) {
            if (!ordinary && !hash.equalsIgnoreCase(item.hash)) throw stale();
            if (item.id != keep && item.stackId != 0 && item.stackId != proof.getLong("dedupStack")) throw stale();
            JSONObject expected = item.id == keep ? proof.getJSONObject("dedupKeepProof") : proof;
            FileOperations.compareProof(expected, verifyImage(files, item, owners, hash, null));
        }
        for (Models.MediaItem item : rows) checkXmp(files, item);
        // New edits to the redundant row, or removal of annotations on the keeper, must not
        // silently invalidate the merge after confirmation.
        requireCoverage(files,media.id,keep,Set.of());
    }

    static void requireCoverage(FileOperations files,long donor,long keeper,Set<Long> excluded)throws Exception{
        String skip=excluded.isEmpty()?"":" AND t.tag_id NOT IN ("+excluded.stream().map(String::valueOf).collect(Collectors.joining(","))+")";
        String changed = "SELECT 1 FROM media k JOIN media d ON d.id=? WHERE k.id=?"
                + " AND (k.rating<d.rating OR k.favorite<d.favorite"
                + " OR EXISTS(SELECT 1 FROM media_tags t LEFT JOIN media_tags v ON v.media_id=k.id AND v.tag_id=t.tag_id"
                + " WHERE t.media_id=d.id"+skip+" AND (v.tag_id IS NULL OR v.confirmed<t.confirmed"
                + " OR v.confidence<t.confidence OR (t.source='MANUAL' AND v.source IS NOT 'MANUAL')))"
                + " OR EXISTS(SELECT 1 FROM album_items a JOIN albums b ON b.id=a.album_id AND b.is_smart=0"
                + " WHERE a.media_id=d.id AND NOT EXISTS(SELECT 1 FROM album_items x"
                + " WHERE x.album_id=a.album_id AND x.media_id=k.id)))";
        try (Cursor conflict = files.db.getReadableDatabase().rawQuery(changed, new String[]{Long.toString(donor),Long.toString(keeper)})) {
            if (conflict.moveToFirst()) throw new IOException("合并后标注已更改，请重新核对，原图已保留");
        }
    }
}
