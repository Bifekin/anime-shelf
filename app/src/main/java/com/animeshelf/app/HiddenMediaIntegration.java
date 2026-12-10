package com.animeshelf.app;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Adapts the existing library, XMP and file-task contracts to hidden media. */
public final class HiddenMediaIntegration {
    private final AppDatabase library;
    private final FileOperations files;

    public HiddenMediaIntegration(AppDatabase library) {
        this.library = library;
        files = new FileOperations(library.appContext());
    }

    public boolean filePending(long id) {
        return new SidecarManager(library.appContext(), library).fileTaskPending(id);
    }

    public Map<Long, Models.MediaItem> availableMedia(List<Long> batch, boolean hidden) {
        Map<Long, Models.MediaItem> items = new HashMap<>();
        String where = "SELECT * FROM media WHERE deleted=0 AND excluded=0 AND offline=0"
                + " AND hidden=" + (hidden ? 1 : 0) + " AND id IN(" + BulkMetadataEdit.marks(batch.size()) + ")";
        for (Models.MediaItem item : library.rawMedia(where, mediaIds(batch), false)) items.put(item.id, item);
        return items;
    }

    public Set<Long> pendingJournalIds(List<Long> batch) {
        String marks = BulkMetadataEdit.marks(batch.size());
        String[] ids = mediaIds(batch), args = new String[ids.length * 2];
        System.arraycopy(ids, 0, args, 0, ids.length);
        System.arraycopy(ids, 0, args, ids.length, ids.length);
        Set<Long> pending = new HashSet<>();
        try (Cursor c = library.getReadableDatabase().rawQuery(
                "SELECT media_id FROM hidden_records WHERE state<>1 AND media_id IN(" + marks + ")"
                + " UNION ALL SELECT media_id FROM file_journal WHERE status IN('STAGING','COMMITTED','PURGING')"
                + " AND media_id IN(" + marks + ")", args)) {
            while (c.moveToNext()) pending.add(c.getLong(0));
        }
        return pending;
    }

    private static String[] mediaIds(List<Long> batch) {
        String[] args = new String[batch.size()];
        for (int i = 0; i < args.length; i++) args[i] = Long.toString(batch.get(i));
        return args;
    }

    public Set<Long> activeFiles(List<Long> batch) {
        String[] args=new String[batch.size()+1];
        args[0]=Long.toString(FileJobs.epoch(library.appContext()));
        for(int i=0;i<batch.size();i++)args[i+1]=Long.toString(batch.get(i));
        Set<Long> active = new HashSet<>();
        SQLiteDatabase tasks=FileJobs.get(library.appContext()).getReadableDatabase();
        try(Cursor c=tasks.rawQuery("SELECT i.media_id FROM items i JOIN tasks t ON t.id=i.task_id"
                +" WHERE t.epoch=? AND t.status IN('PENDING','RUNNING') AND i.status IN('PENDING','RUNNING')"
                +" AND i.media_id IN("+BulkMetadataEdit.marks(batch.size())+")",args)){
            while(c.moveToNext())active.add(c.getLong(0));
        }
        return active;
    }

    public boolean isDirectSource(Models.MediaItem media,File source) throws Exception {
        Uri uri=Uri.parse(media.uri);
        if("content".equals(uri.getScheme())&&"media".equals(uri.getAuthority()))return true;
        StorageAccess.Ref direct=files.storage.resolved(files.storage.fromToken(media.uri));
        return direct.file!=null&&source.equals(direct.file.getCanonicalFile());
    }

    public Set<String> snapshotPendingJournals() throws IOException {
        return files.storage.snapshotPendingJournals();
    }

    public boolean hasSidecarWrite(File sidecar, Set<String> snapshot) throws Exception {
        return files.storage.hasPendingWrite(new StorageAccess.Ref(null, sidecar.getParentFile()),
                sidecar.getName(), snapshot);
    }

    public File sourceSidecar(File image, Set<String> snapshot) throws Exception {
        StorageAccess.Ref dir = new StorageAccess.Ref(null, image.getParentFile());
        String name = image.getName(), stem = SidecarManager.baseName(name);
        String canonical = stem + ".xmp", legacy = name + ".xmp";
        if (files.storage.hasPendingWrite(dir, canonical, snapshot) || files.storage.hasPendingWrite(dir, legacy, snapshot))
            throw new IOException("图片有未完成的元数据写入");
        TransferDirectories.Listing listing = files.directories.get(dir);
        StorageAccess.Ref primary = listing.named(canonical), full = listing.named(legacy);
        if (primary != null && full != null) throw new IOException("存在两种 XMP，请先核对");
        if (primary != null && listing.sharesCanonicalXmp(name))
            throw new IOException("同名媒体共用 XMP，请先处理冲突");
        StorageAccess.Ref found = primary == null ? full : primary;
        return found == null ? null : found.file;
    }

    public boolean targetOccupied(File target) throws Exception {
        StorageAccess.Ref dir = new StorageAccess.Ref(null, target.getParentFile());
        TransferDirectories.Listing listing = files.directories.get(dir);
        return listing.named(target.getName()) != null
                || listing.named(SidecarManager.baseName(target.getName()) + ".xmp") != null
                || listing.named(target.getName() + ".xmp") != null;
    }

    public File numberedTarget(File target) throws Exception {
        return new File(target.getParentFile(), files.numberedName(
                new StorageAccess.Ref(null, target.getParentFile()), target.getName()));
    }

    public static File canonicalSidecar(File image) {
        return new File(image.getParentFile(), SidecarManager.baseName(image.getName()) + ".xmp");
    }

    public boolean isLive(long id) { return library.mediaState(id) == 0; }

    public static void logicalLocation(ContentValues values, String volume, File root, File target) {
        String name = target.getName();
        String path = root.toPath().relativize(target.getParentFile().toPath()).toString();
        String relative = path.isEmpty() ? "" : path + "/";
        values.put("name", name);
        values.put("sort_name", NaturalNames.key(name));
        values.put("extension", NaturalNames.extension(name));
        values.put("relative_path", relative);
        values.put("folder_key", FolderUtils.normalize(relative));
        values.put("sidecar_key", LibrarySchema.key(volume, relative, name));
        values.put("document_parent", "");
    }

    public static final class IdentityUpdates implements AutoCloseable {
        private final SQLiteDatabase sql;
        private final SQLiteStatement media;
        private final SQLiteStatement features;
        private final SQLiteStatement embedding;
        private final SQLiteStatement duplicates;
        private final SQLiteStatement receipts;
        private final long before;
        private boolean featuresMoved;

        public IdentityUpdates(SQLiteDatabase sql) {
            this.sql = sql;
            before = BuildConfig.IMAGE_SEARCH ? ImageSearchIndex.revisionNumber(sql) : -1;
            media = sql.compileStatement("UPDATE media SET uri=?,path=?,hidden=? WHERE id=? AND uri=? AND deleted=0");
            features = BuildConfig.IMAGE_SEARCH ? ImageSearchIndex.prepareFeatureMove(sql) : null;
            embedding = BuildConfig.AUTO_TAG ? sql.compileStatement("UPDATE autotag_embedding SET uri=?"
                    + " WHERE media_id=? AND uri=? AND modified=? AND bytes=? AND width=? AND height=?") : null;
            duplicates = sql.compileStatement("UPDATE duplicate_checks SET uri=?"
                    + " WHERE media_id=? AND uri=? AND indexed_size=? AND modified=?");
            receipts = sql.compileStatement("UPDATE sidecar_receipts SET target=? WHERE media_id=? AND target=?");
        }

        public void update(Models.MediaItem from, String uri, File path, boolean hide, File root,
                           File oldSidecar, File newSidecar) throws IOException {
            String id = Long.toString(from.id);
            int updated;
            if (!hide && !Objects.equals(path.getName(), from.name)) {
                ContentValues values = new ContentValues();
                values.put("uri", uri);
                values.put("path", path.getPath());
                values.put("hidden", 0);
                logicalLocation(values, from.volume, root, path);
                updated = sql.update("media", values, "id=? AND uri=? AND deleted=0", new String[]{id, from.uri});
            } else {
                updateLocation(uri, path, hide, from);
                updated = media.executeUpdateDelete();
            }
            if (updated != 1) throw new IOException("图库记录已变化");

            if (!from.video && features != null && ImageSearchIndex.moveFeatures(features, from, uri, from.dateModified, from.size) > 0)
                featuresMoved = true;
            if (!from.video && embedding != null) {
                Models.MediaItem to = new Models.MediaItem();
                to.id = from.id;
                to.uri = uri;
                to.size = from.size;
                to.dateModified = from.dateModified;
                to.width = from.width;
                to.height = from.height;
                AssistStore.relocateTrashScores(sql, from, to, from.dateModified, null, null);
                embedding.bindAllArgsAsStrings(new String[]{uri, id, from.uri, Long.toString(from.dateModified),
                        Long.toString(from.size), Integer.toString(from.width), Integer.toString(from.height)});
                embedding.executeUpdateDelete();
            }
            duplicates.bindAllArgsAsStrings(new String[]{uri, id, from.uri, Long.toString(from.size),
                    Long.toString(from.dateModified)});
            duplicates.executeUpdateDelete();
            if (oldSidecar != null && newSidecar != null) {
                receipts.bindAllArgsAsStrings(new String[]{newSidecar.toURI().toASCIIString(), id,
                        oldSidecar.toURI().toASCIIString()});
                receipts.executeUpdateDelete();
            }
        }

        private void updateLocation(String uri, File path, boolean hide, Models.MediaItem from) {
            media.bindString(1, uri);
            media.bindString(2, path.getPath());
            media.bindLong(3, hide ? 1 : 0);
            media.bindLong(4, from.id);
            media.bindString(5, from.uri);
        }

        public Runnable afterCommit() {
            return featuresMoved ? ImageSearchIndex.featureMoveNotification(sql, before) : () -> {};
        }

        @Override public void close() {
            media.close();
            if (features != null) features.close();
            if (embedding != null) embedding.close();
            duplicates.close();
            receipts.close();
        }
    }

    public static boolean catalogOwnsTarget(SQLiteDatabase sql, long id, File path) {
        try (Cursor c = sql.rawQuery("SELECT 1 FROM media WHERE id<>? AND deleted IN(0,1) AND (uri=? OR path=?) UNION ALL SELECT 1 FROM hidden_records WHERE media_id<>? AND orig_path=? LIMIT 1",
                new String[]{Long.toString(id), Uri.fromFile(path).toString(), path.getPath(), Long.toString(id), path.getPath()})) {
            return c.moveToFirst();
        }
    }

    public static void locationsChanged() { SidecarManager.locationGeneration++; }
}
