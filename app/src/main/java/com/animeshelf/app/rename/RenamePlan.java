package com.animeshelf.app.rename;

import android.content.Context;
import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.FileJobs;
import com.animeshelf.app.FileOperations;
import com.animeshelf.app.MetadataQueue;
import com.animeshelf.app.Models;
import com.animeshelf.app.SidecarManager;
import com.animeshelf.app.StorageAccess;
import com.animeshelf.app.TaskUi;
import java.io.File;
import java.io.IOException;
import java.util.*;

public final class RenamePlan {
    private static final int LOAD_BATCH_SIZE = 240;

    public static final class Entry {
        public long id;
        public String before, after, uri, path, sourceProof;
        public StorageAccess.Ref directory;
        public boolean changed;
    }

    public final List<Entry> entries = new ArrayList<>();

    private static Map<Long, Models.MediaItem> loadMediaByIds(AppDatabase db, List<Long> ids) {
        Map<Long, Models.MediaItem> out = new HashMap<>(ids.size());
        int total = ids.size();
        for (int start = 0; start < total; start += LOAD_BATCH_SIZE) {
            int end = Math.min(start + LOAD_BATCH_SIZE, total);
            int count = end - start;
            StringBuilder marks = new StringBuilder(count * 2);
            String[] args = new String[count];
            for (int i = 0; i < count; i++) {
                if (i > 0) marks.append(',');
                marks.append('?');
                args[i] = Long.toString(ids.get(start + i));
            }
            for (Models.MediaItem item : db.rawMedia("SELECT * FROM media WHERE deleted IN(0,1) AND id IN(" + marks + ")", args, false)) {
                out.put(item.id, item);
            }
        }
        return out;
    }

    private static String directoryCacheKey(Models.MediaItem m) {
        String parent = m.path == null || m.path.isEmpty() ? "" : String.valueOf(new File(m.path).getParent());
        boolean mediaStore = m.uri != null && m.uri.startsWith("content://media/");
        return (mediaStore ? "1|" : "0|")
                + (m.volume == null ? "" : m.volume) + "|"
                + (m.relativePath == null ? "" : m.relativePath) + "|"
                + (m.documentParent == null ? "" : m.documentParent) + "|"
                + parent;
    }

    private static Map<Long, List<String>> loadTagsByMediaIds(AppDatabase db, List<Long> ids) {
        Map<Long, List<String>> out = new HashMap<>(ids.size());
        int total = ids.size();
        for (int start = 0; start < total; start += LOAD_BATCH_SIZE) {
            int end = Math.min(start + LOAD_BATCH_SIZE, total);
            int count = end - start;
            StringBuilder marks = new StringBuilder(count * 2);
            String[] args = new String[count];
            for (int i = 0; i < count; i++) {
                if (i > 0) marks.append(',');
                marks.append('?');
                args[i] = Long.toString(ids.get(start + i));
            }
            try (android.database.Cursor c = db.getReadableDatabase().rawQuery(
                    "SELECT mt.media_id, t.name FROM media_tags mt JOIN tags t ON t.id=mt.tag_id "
                            + "WHERE mt.media_id IN(" + marks + ") ORDER BY mt.media_id, t.name COLLATE NOCASE",
                    args)) {
                while (c.moveToNext()) {
                    long mediaId = c.getLong(0);
                    String tagName = c.getString(1);
                    if (tagName != null && !tagName.trim().isEmpty()) {
                        out.computeIfAbsent(mediaId, k -> new ArrayList<>()).add(tagName.trim());
                    }
                }
            }
        }
        return out;
    }

    public static RenamePlan preview(Context c, List<Long> ids, RenameSpec spec) throws Exception {
        RenamePlan plan = new RenamePlan();
        if (ids == null || ids.isEmpty()) return plan;
        FileOperations files = new FileOperations(c);
        AppDatabase db = files.db;
        StorageAccess storage = files.storage;
        List<Long> orderedIds = new ArrayList<>(new LinkedHashSet<>(ids));
        Map<Long, Models.MediaItem> mediaById = loadMediaByIds(db, orderedIds);
        Map<Long, List<String>> tagsById = spec.usesTags() ? loadTagsByMediaIds(db, orderedIds) : Collections.emptyMap();
        Map<String, StorageAccess.Ref> dirCache = new HashMap<>();
        Map<String, Set<String>> occupied = new HashMap<>();
        Set<String> seen = new HashSet<>(orderedIds.size() * 2);
        List<Models.MediaItem> changedMedia = new ArrayList<>();
        List<Entry> changedEntries = new ArrayList<>();
        int index = 0;
        for (long id : orderedIds) {
            Models.MediaItem m = mediaById.get(id);
            if (m == null || m.offline) throw new Exception("图片不可访问，请重新扫描后预览");
            Entry row = new Entry();
            row.id = id;
            row.before = m.name;
            row.uri = m.uri;
            row.path = m.path;
            row.after = spec.name(m, index++, tagsById.get(id));
            String dirKey = directoryCacheKey(m);
            StorageAccess.Ref dir = dirCache.get(dirKey);
            if (dir == null) {
                dir = m.hidden?storage.fromToken(new com.animeshelf.app.hidden.HiddenRepository(db)
                        .originalDirectory(m).toURI().toASCIIString()):storage.directory(m);
                dirCache.put(dirKey, dir);
            }
            row.directory = dir;
            row.changed = !row.after.equals(row.before);
            String token = row.directory.token();
            String afterStem = SidecarManager.baseName(row.after).toLowerCase(Locale.ROOT);
            String key = token + "|" + afterStem;
            if (!seen.add(key)) throw new Exception("多个结果共享同一个主文件名，无法独立保存 XMP：" + row.after);
            if (row.changed) {
                Set<String> names = occupied.get(token);
                if (names == null) {
                    names = new HashSet<>();
                    for (String name : storage.list(row.directory).keySet()) {
                        names.add(SidecarManager.baseName(name).toLowerCase(Locale.ROOT));
                    }
                    occupied.put(token, names);
                }
                if (names.contains(afterStem)) throw new IOException("目标目录已有同名图片或 XMP：" + row.after);
                changedEntries.add(row);
                changedMedia.add(m);
            }
            plan.entries.add(row);
        }
        for (int i = 0; i < changedEntries.size(); i++) {
            changedEntries.get(i).sourceProof = files.sourceSnapshot(changedMedia.get(i)).toString();
        }
        return plan;
    }

    public String execute(Context c, TaskUi.Progress progress) throws Exception {
        FileOperations files = new FileOperations(c);
        files.setBulk(entries.size() >= FileJobs.BULK_THRESHOLD);
        AppDatabase db = AppDatabase.get(c);
        int done = 0, skipped = 0;
        try {
            for (Entry row : entries) {
                progress.check();
                if (!row.changed) {
                    skipped++;
                    continue;
                }
                Models.MediaItem current = db.getMedia(row.id);
                if (current == null || !row.before.equals(current.name) || !Objects.equals(row.uri, current.uri))
                    throw new Exception("预览后文件位置已经改变，请重新预览。已完成 " + done + " 张");
                progress.set((done + skipped + 1) + " / " + entries.size() + " · " + row.before + " → " + row.after);
                files.requireSourceSnapshot(current, row.sourceProof);
                files.transfer(current, row.directory, row.after, true, false, progress);
                done++;
            }
        } finally {
            files.flushMediaChanges();
        }
        MetadataQueue.changed(c);
        return "已重命名 " + done + " 张；名称不变跳过 " + skipped + " 张";
    }
}
