package com.animeshelf.app;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;

import java.io.File;
import java.io.IOException;
import java.util.Objects;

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

    public java.util.Set<Long> activeFiles(java.util.List<Long> batch) {
        String[] args=new String[batch.size()+1];
        args[0]=Long.toString(FileJobs.epoch(library.appContext()));
        for(int i=0;i<batch.size();i++)args[i+1]=Long.toString(batch.get(i));
        java.util.Set<Long> active=new java.util.HashSet<>();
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

    public boolean hasSidecarWrite(File sidecar) throws Exception {
        return files.storage.hasPendingWrite(new StorageAccess.Ref(null,sidecar.getParentFile()),sidecar.getName());
    }

    public File sourceSidecar(File image) throws Exception {
        StorageAccess.Ref dir = new StorageAccess.Ref(null, image.getParentFile());
        String name = image.getName(), stem = SidecarManager.baseName(name);
        String canonical = stem + ".xmp", legacy = name + ".xmp";
        if (files.storage.hasPendingWrite(dir, canonical) || files.storage.hasPendingWrite(dir, legacy))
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

    public static void updateIdentity(SQLiteDatabase sql, Models.MediaItem from, String uri, File path,
                                      boolean hide, File root, File oldSidecar, File newSidecar) throws IOException {
        Models.MediaItem to = new Models.MediaItem();
        to.id = from.id;
        to.uri = uri;
        to.size = from.size;
        to.dateModified = from.dateModified;
        to.width = from.width;
        to.height = from.height;
        ContentValues values = new ContentValues();
        values.put("uri", uri);
        values.put("path", path.getPath());
        values.put("hidden", hide ? 1 : 0);
        if (!hide && !Objects.equals(path.getName(), from.name))
            logicalLocation(values, from.volume, root, path);
        long revision = BuildConfig.IMAGE_SEARCH ? ImageSearchIndex.revisionNumber(sql) : -1;
        if (sql.update("media", values, "id=? AND uri=? AND deleted=0",
                new String[]{Long.toString(from.id), from.uri}) != 1)
            throw new IOException("图库记录已变化");
        if (BuildConfig.IMAGE_SEARCH)
            ImageSearchIndex.relocateFeatures(sql, from, to, true, to.dateModified, to.size, revision);
        if (BuildConfig.AUTO_TAG) {
            AssistStore.relocateTrashScores(sql, from, to, from.dateModified, null, null);
            sql.execSQL("UPDATE autotag_embedding SET uri=? WHERE media_id=? AND uri=? AND modified=? AND bytes=? AND width=? AND height=?",
                    new Object[]{uri, from.id, from.uri, from.dateModified, from.size, from.width, from.height});
        }
        sql.execSQL("UPDATE duplicate_checks SET uri=? WHERE media_id=? AND uri=? AND indexed_size=? AND modified=?",
                new Object[]{uri, from.id, from.uri, from.size, from.dateModified});
        if (oldSidecar != null && newSidecar != null)
            sql.execSQL("UPDATE sidecar_receipts SET target=? WHERE media_id=? AND target=?",
                    new Object[]{newSidecar.toURI().toASCIIString(), from.id, oldSidecar.toURI().toASCIIString()});
    }

    public static boolean catalogOwnsTarget(SQLiteDatabase sql, long id, File path) {
        try (Cursor c = sql.rawQuery("SELECT 1 FROM media WHERE id<>? AND deleted IN(0,1) AND (uri=? OR path=?) UNION ALL SELECT 1 FROM hidden_records WHERE media_id<>? AND orig_path=? LIMIT 1",
                new String[]{Long.toString(id), Uri.fromFile(path).toString(), path.getPath(), Long.toString(id), path.getPath()})) {
            return c.moveToFirst();
        }
    }

    public static void locationsChanged() { SidecarManager.locationGeneration++; }
}
