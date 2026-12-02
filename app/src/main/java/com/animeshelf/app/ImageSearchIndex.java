package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Derived data tied to a live image revision. Backups use a portable, digest-bound representation. */
public final class ImageSearchIndex {
    public static final int VERSION = 1;
    static final String PENDING = "restored-image-search:";
    public static final int DINO_DIMS = 384, SSCD_DIMS = 512;
    // Older unbundled builds could index only DINO. Rebuild those rows but keep complete and skipped rows.
    private static final String HAS_COPY = "length(e.sscd)="+SSCD_DIMS;
    public static final String MATCH = "e.version="+VERSION+" AND e.uri=m.uri AND e.bytes=COALESCE(m.size,0)"
            +" AND e.modified=COALESCE(m.date_modified,0) AND e.width=COALESCE(m.width,0) AND e.height=COALESCE(m.height,0)"
            +" AND (e.summary IS NULL OR "+HAS_COPY+")";
    private static final String JOIN = " LEFT JOIN image_search_features e ON e.media_id=m.id AND "+MATCH;
    private static final String FEATURES = "e.digest,e.summary,e.local,e.dino,e.sscd";

    public record Features(String digest, byte[] summary, byte[] local, byte[] dino, byte[] sscd) {}
    public record Coverage(int total, int ready) {}

    public final AppDatabase library;

    public ImageSearchIndex(AppDatabase library) { this.library = library; }

    static void install(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS image_search_features("
                +"media_id INTEGER PRIMARY KEY REFERENCES media(id) ON DELETE CASCADE,"
                +"version INTEGER NOT NULL,uri TEXT NOT NULL,bytes INTEGER NOT NULL,modified INTEGER NOT NULL,"
                +"width INTEGER NOT NULL,height INTEGER NOT NULL,digest TEXT,summary BLOB,dino_global BLOB,sscd BLOB,dino BLOB,local BLOB)");
    }

    public static final String SIMILAR_RUN="(SELECT active_run FROM similar_image_state WHERE id=1)";
    static final String INDEXED_IMAGE="EXISTS(SELECT 1 FROM image_search_features e WHERE e.media_id=m.id AND "
            +MATCH+" AND e.summary IS NOT NULL)";

    static void installSimilarGroups(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS similar_image_state(id INTEGER PRIMARY KEY,active_run TEXT NOT NULL,compared INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS similar_image_members(run TEXT NOT NULL,media_id INTEGER NOT NULL"
                +" REFERENCES image_search_features(media_id) ON DELETE CASCADE,leader INTEGER NOT NULL"
                +" REFERENCES image_search_features(media_id) ON DELETE CASCADE,PRIMARY KEY(run,media_id))");
        db.execSQL("CREATE INDEX IF NOT EXISTS similar_image_group_order ON similar_image_members(run,leader,media_id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS similar_image_member_media ON similar_image_members(media_id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS similar_image_member_leader ON similar_image_members(leader)");
    }

    private SQLiteDatabase db() { return library.getWritableDatabase(); }

    private SmartRule.Sql scope(LibraryQuery query) {
        SmartRule.Sql base = query.where(library);
        return new SmartRule.Sql("("+base.where+") AND "+AutoTagStore.LIVE, base.args);
    }

    public Coverage coverage(LibraryQuery query) {
        SmartRule.Sql scope = scope(query);
        try (Cursor rows = db().rawQuery("SELECT COUNT(*)-COUNT(e.media_id)+COUNT(e.summary),COUNT(e.summary)"
                +" FROM media m"+JOIN+" WHERE "+scope.where, AutoTagStore.args(scope))) {
            rows.moveToFirst();
            return new Coverage(rows.getInt(0), rows.getInt(1));
        }
    }

    public long ceiling() {
        try (Cursor rows = db().rawQuery("SELECT COALESCE(MAX(id),0) FROM media", null)) {
            rows.moveToFirst();
            return rows.getLong(0);
        }
    }

    public List<Models.MediaItem> pending(LibraryQuery query, long after, long ceiling) {
        SmartRule.Sql scope = scope(query);
        return library.rawMedia("SELECT m.* FROM media m"+JOIN+" WHERE "+scope.where+
                " AND e.media_id IS NULL AND m.id>? AND m.id<=? ORDER BY m.id LIMIT 48",
                AutoTagStore.args(scope, after, ceiling));
    }

    public Cursor candidates(LibraryQuery query, long exclude, boolean crop) {
        SmartRule.Sql scope = scope(query);
        return db().rawQuery("SELECT m.id,e.digest,e.summary,"+(crop?"e.dino":"e.dino_global")+",e.sscd FROM media m"+JOIN+
                " WHERE "+scope.where+" AND e.summary IS NOT NULL AND m.id<>?", AutoTagStore.args(scope, exclude));
    }

    public List<Models.MediaItem> media(LibraryQuery query, List<Long> ids) {
        if (ids.isEmpty()) return new ArrayList<>();
        SmartRule.Sql scope = scope(query);
        return library.rawMedia("SELECT m.* FROM media m WHERE "+scope.where+" AND m.id IN ("+
                BulkMetadataEdit.marks(ids.size())+")", AutoTagStore.args(scope, ids.toArray()));
    }

    public Models.MediaItem media(long id) {
        List<Models.MediaItem> rows = media(new LibraryQuery(), java.util.Collections.singletonList(id));
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Features cached(long id) {
        try (Cursor rows = db().rawQuery("SELECT "+FEATURES+" FROM media m"+JOIN+
                " WHERE e.summary IS NOT NULL AND "+AutoTagStore.LIVE+" AND m.id=?", new String[]{Long.toString(id)})) {
            return features(rows);
        }
    }

    public Features previous(long id, String digest) {
        try (Cursor rows = db().rawQuery("SELECT "+FEATURES+" FROM image_search_features e "+
                "WHERE e.media_id=? AND e.version=? AND e.digest=? AND "+HAS_COPY,
                new String[]{Long.toString(id),Integer.toString(VERSION),digest})) {
            return features(rows);
        }
    }

    public String duplicateDigest(Models.MediaItem item) {
        try (Cursor rows = db().rawQuery("SELECT d.hash FROM "+DuplicateFiles.FROM+" WHERE m.id=? AND "+AutoTagStore.LIVE,
                new String[]{Long.toString(item.id)})) {
            return rows.moveToFirst() ? rows.getString(0) : null;
        }
    }

    private static Features features(Cursor rows) {
        return rows.moveToFirst() ? new Features(rows.getString(0), rows.getBlob(1), rows.getBlob(2), rows.getBlob(3), rows.getBlob(4)) : null;
    }

    public boolean save(Models.MediaItem item, Features value) {
        return save(item,value,null);
    }

    public boolean save(Models.MediaItem item, Features value, String taskToken) {
        try (android.database.sqlite.SQLiteStatement statement = db().compileStatement(
                "INSERT OR REPLACE INTO image_search_features(media_id,version,uri,bytes,modified,width,height,digest,summary,dino_global,sscd,dino,local)"
                +" SELECT m.id,?,m.uri,COALESCE(m.size,0),COALESCE(m.date_modified,0),COALESCE(m.width,0),COALESCE(m.height,0),?,?,?,?,?,?"
                +" FROM media m WHERE "+AutoTagStore.LIVE+" AND m.id=? AND m.uri=? AND COALESCE(m.size,0)=?"
                +" AND COALESCE(m.date_modified,0)=? AND COALESCE(m.width,0)=? AND COALESCE(m.height,0)=?"
                +(taskToken==null?"":" AND EXISTS(SELECT 1 FROM model_tasks WHERE token=? AND state='RUNNING' AND kind='image_search')"))) {
            statement.bindLong(1, VERSION);
            if (value == null) {
                for (int i=2;i<=7;i++) statement.bindNull(i);
            } else {
                statement.bindString(2, value.digest);
                statement.bindBlob(3, value.summary);
                statement.bindBlob(4, Arrays.copyOf(value.dino,DINO_DIMS));
                if (value.sscd == null) statement.bindNull(5); else statement.bindBlob(5,value.sscd);
                statement.bindBlob(6, value.dino);
                statement.bindBlob(7, value.local);
            }
            statement.bindLong(8, item.id);
            statement.bindString(9, item.uri);
            statement.bindLong(10, item.size);
            statement.bindLong(11, item.dateModified);
            statement.bindLong(12, item.width);
            statement.bindLong(13, item.height);
            if (taskToken!=null) statement.bindString(14,taskToken);
            boolean saved = statement.executeInsert() != -1;
            if (saved) notifyVectorCacheDirty();
            return saved;
        }
    }

    static void notifyVectorCacheDirty() {
        if (!BuildConfig.AUTO_TAG) return;
        try { Class.forName("com.animeshelf.app.imagesearch.ImageSearchVectorCache").getDeclaredMethod("markDirty").invoke(null); }
        catch (Throwable ignored) {}
    }

    public String activeVectorSignature() {
        try (Cursor rows = library.getReadableDatabase().rawQuery(
                "SELECT COUNT(*),COALESCE(MAX(m.id),0),COALESCE(SUM(m.id),0),"
                        + "COALESCE(SUM(e.bytes),0),COALESCE(SUM(e.modified),0) FROM media m"
                        + " JOIN image_search_features e ON e.media_id=m.id AND " + MATCH
                        + " WHERE " + AutoTagStore.LIVE + " AND e.summary IS NOT NULL", null)) {
            if (rows.moveToFirst()) {
                return rows.getLong(0) + ":" + rows.getLong(1) + ":" + rows.getLong(2)
                        + ":" + rows.getLong(3) + ":" + rows.getLong(4);
            }
        } catch (Exception ignored) {}
        return null;
    }

    public static LibraryQuery searchScope(LibraryQuery source) {
        LibraryQuery clean = new LibraryQuery();
        switch (source.mode) {
            case "folder":
                clean.mode = "folder";
                clean.folder = source.folder;
                clean.descendants = source.descendants;
                clean.volume = source.volume;
                break;
            case "album":
            case "smart":
                clean.mode = source.mode;
                clean.id = source.id;
                clean.rule = source.rule;
                break;
        }
        return clean;
    }

    public static String scopeLabel(AppDatabase library, LibraryQuery scope) {
        if ("folder".equals(scope.mode)) return SmartValues.folderLabel(scope.folder)+(scope.descendants?"（含子目录）":"");
        if ("album".equals(scope.mode) || "smart".equals(scope.mode)) {
            Models.Album album = AlbumRules.definition(library, scope.id);
            return album == null ? "相册已删除" : album.name;
        }
        return "全库";
    }
}
