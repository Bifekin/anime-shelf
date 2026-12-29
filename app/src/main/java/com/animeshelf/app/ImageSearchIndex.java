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
    public static final int DINO_DIMS = VectorSimd.DINO_DIMS, SSCD_DIMS = VectorSimd.SSCD_DIMS;
    // Older unbundled builds could index only DINO. Rebuild those rows but keep complete and skipped rows.
    private static final String HAS_COPY = "length(e.sscd)="+SSCD_DIMS;
    public static final String MATCH = "e.version="+VERSION+" AND e.uri=m.uri AND e.bytes=COALESCE(m.size,0)"
            +" AND e.modified=COALESCE(m.date_modified,0) AND e.width=COALESCE(m.width,0) AND e.height=COALESCE(m.height,0)"
            +" AND (e.summary IS NULL OR "+HAS_COPY+")";
    private static final String JOIN = " LEFT JOIN image_search_features e ON e.media_id=m.id AND "+MATCH;
    private static final String FEATURES = "e.digest,e.summary,e.local,e.dino,e.sscd";

    public record Features(String digest, byte[] summary, byte[] local, byte[] dino, byte[] sscd) {}
    public record Coverage(int total, int ready) {}
    public record HashUpdate(long id, String uri, long size, long dateModified, String hash, String previousHash) {
        public HashUpdate(long id, String uri, long size, long dateModified, String hash) {
            this(id,uri,size,dateModified,hash,null);
        }
    }
    public record BatchSaveEntry(Models.MediaItem item, Features features) {}

    public final AppDatabase library;

    public ImageSearchIndex(AppDatabase library) { this.library = library; }

    private static final String REV_KEY = "image_search_rev";
    private static final String DB_ID_KEY = "image_search_db_id";

    private static boolean hasTable(SQLiteDatabase db, String table) {
        try (Cursor c = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", new String[]{table})) {
            return c.moveToFirst();
        } catch (Exception ignored) {
            return false;
        }
    }

    static void install(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS image_search_features("
                +"media_id INTEGER PRIMARY KEY REFERENCES media(id) ON DELETE CASCADE,"
                +"version INTEGER NOT NULL,uri TEXT NOT NULL,bytes INTEGER NOT NULL,modified INTEGER NOT NULL,"
                +"width INTEGER NOT NULL,height INTEGER NOT NULL,digest TEXT,summary BLOB,dino_global BLOB,sscd BLOB,dino BLOB,local BLOB)");
        if (!hasTable(db, "library_settings")) return;
        // The former triggers let the outer INSERT OR REPLACE replace the revision row
        // itself, repeatedly setting it to 1. Retire those triggers and their disk cache
        // together. Existing feature vectors and published similarity groups stay intact.
        db.beginTransactionNonExclusive();
        try {
            String[] oldTriggers={"img_feat_rev_ai","img_feat_rev_au","img_feat_rev_ad","img_media_rev_ad","img_media_rev_au"};
            boolean legacy;
            try (Cursor triggers=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='trigger'"
                    +" AND name IN (?,?,?,?,?) LIMIT 1",oldTriggers)) {
                legacy=triggers.moveToFirst();
            }
            if (legacy) {
                for (String trigger : oldTriggers) {
                    db.execSQL("DROP TRIGGER IF EXISTS "+trigger);
                }
                db.delete("library_settings","[key]=?",new String[]{DB_ID_KEY});
            }
            db.execSQL("INSERT OR IGNORE INTO library_settings([key],value) VALUES('"+REV_KEY+"','0')");
            db.execSQL("INSERT OR IGNORE INTO library_settings([key],value) VALUES('"+DB_ID_KEY+"',?)",
                    new Object[]{java.util.UUID.randomUUID().toString()});
            String bump="UPDATE library_settings SET value=CAST(CAST(value AS INTEGER)+1 AS TEXT) WHERE [key]='"+REV_KEY+"';";
            db.execSQL("CREATE TRIGGER IF NOT EXISTS img_feat_rev_ai_v2 AFTER INSERT ON image_search_features BEGIN "+bump+" END");
            db.execSQL("CREATE TRIGGER IF NOT EXISTS img_feat_rev_au_v2 AFTER UPDATE ON image_search_features BEGIN "+bump+" END");
            db.execSQL("CREATE TRIGGER IF NOT EXISTS img_feat_rev_ad_v2 AFTER DELETE ON image_search_features BEGIN "+bump+" END");
            if (hasTable(db, "media")) {
                db.execSQL("CREATE TRIGGER IF NOT EXISTS img_media_rev_ad_v2 AFTER DELETE ON media WHEN OLD.is_video=0 BEGIN "+bump+" END");
                db.execSQL("CREATE TRIGGER IF NOT EXISTS img_media_rev_au_v2 AFTER UPDATE OF uri,size,date_modified,width,height,deleted,excluded,offline,is_video ON media"
                        +" WHEN (OLD.is_video=0 OR NEW.is_video=0) AND EXISTS(SELECT 1 FROM image_search_features WHERE media_id=OLD.id) BEGIN "+bump+" END");
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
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

    public SmartRule.Sql scope(LibraryQuery query) {
        SmartRule.Sql base = query.where(library);
        return new SmartRule.Sql("("+base.where+") AND "+AutoTagStore.LIVE, base.args);
    }

    SmartRule.Sql countScope(LibraryQuery query){
        if(query.stackScope.isEmpty())return scope(query);
        LibraryQuery base=LibraryQuery.parse(query.json());
        base.stackScope="";
        SmartRule.Sql visible=scope(base);
        var args=new java.util.ArrayList<>(visible.args);
        String members=DirectoryScope.countCondition(db(),query.stackScope,args);
        return new SmartRule.Sql(visible.where+" AND "+members,args);
    }

    public Coverage coverage(LibraryQuery query) {
        SmartRule.Sql scope = countScope(query);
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

    /** Count only current members of a compatible published scope. */
    public int visibleSimilarCount() {
        if(!ImageScope.current(db()))return 0;
        String sql = "SELECT COUNT(*) FROM similar_image_members g JOIN media m ON m.id=g.media_id"
                + " WHERE g.run=" + SIMILAR_RUN + " AND " + AutoTagStore.visible() + " AND " + INDEXED_IMAGE;
        return (int) android.database.DatabaseUtils.longForQuery(db(), sql, null);
    }

    public long[] hiddenSearchIds() {
        // Match the SQLite candidate scope even if a restore has only updated media.hidden.
        // Both a pending hide and a pending restore are always excluded.
        String excluded = "SELECT media_id FROM hidden_records WHERE state<>1";
        if (!com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp()) {
            excluded += " UNION SELECT m.id AS media_id FROM media m WHERE m.hidden=1 AND " + AutoTagStore.LIVE;
        }
        try(Cursor rows=db().rawQuery(excluded + " ORDER BY media_id",null)){
            long[] ids=new long[rows.getCount()];int i=0;
            while(rows.moveToNext())ids[i++]=rows.getLong(0);
            return ids;
        }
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
        Models.MediaItem media=library.getMedia(id);
        LibraryQuery source=new LibraryQuery();if(media!=null&&media.hidden)source.filter="hidden";
        List<Models.MediaItem> rows = media(source, java.util.Collections.singletonList(id));
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Features cached(long id) {
        try (Cursor rows = db().rawQuery("SELECT "+FEATURES+" FROM media m"+JOIN+
                " WHERE e.summary IS NOT NULL AND "+AutoTagStore.LIVE+" AND m.id=?", new String[]{Long.toString(id)})) {
            return features(rows);
        }
    }

    /** Batch-fetches local alignment descriptors for a list of media IDs in a single SQL query. */
    public java.util.Map<Long, byte[]> cachedLocals(List<Long> ids) {
        java.util.Map<Long, byte[]> out = new java.util.HashMap<>();
        if (ids == null || ids.isEmpty()) return out;
        String[] args = new String[ids.size()];
        for (int i = 0; i < ids.size(); i++) args[i] = Long.toString(ids.get(i));
        try (Cursor rows = db().rawQuery("SELECT m.id,e.local FROM media m"+JOIN
                +" WHERE e.summary IS NOT NULL AND "+AutoTagStore.LIVE
                +" AND m.id IN ("+BulkMetadataEdit.marks(ids.size())+")", args)) {
            while (rows.moveToNext()) {
                byte[] local = rows.getBlob(1);
                if (local != null) out.put(rows.getLong(0), local);
            }
        }
        return out;
    }

    /** Batch-fetches 6-block DINO descriptors (e.dino) for crop re-ranking. */
    public java.util.Map<Long, byte[]> cachedDinoBlocks(List<Long> ids) {
        java.util.Map<Long, byte[]> out = new java.util.HashMap<>();
        if (ids == null || ids.isEmpty()) return out;
        for (int offset = 0; offset < ids.size(); offset += 500) {
            List<Long> part = ids.subList(offset, Math.min(offset + 500, ids.size()));
            String[] args = new String[part.size()];
            for (int i = 0; i < part.size(); i++) args[i] = Long.toString(part.get(i));
            try (Cursor rows = db().rawQuery("SELECT m.id,e.dino FROM media m"+JOIN
                    +" WHERE e.summary IS NOT NULL AND "+AutoTagStore.LIVE
                    +" AND m.id IN ("+BulkMetadataEdit.marks(part.size())+")", args)) {
                while (rows.moveToNext()) {
                    byte[] dino = rows.getBlob(1);
                    if (dino != null) out.put(rows.getLong(0), dino);
                }
            }
        }
        return out;
    }

    /** Backfills verified SHA-256 digests onto matching live media rows in one transaction. */
    public void backfillMediaHashes(List<HashUpdate> updates) {
        if (updates == null || updates.isEmpty()) return;
        SQLiteDatabase sql = db();
        sql.beginTransactionNonExclusive();
        try (android.database.sqlite.SQLiteStatement stmt = sql.compileStatement(
                "UPDATE media SET hash=? WHERE id=? AND uri=? AND COALESCE(size,0)=? AND COALESCE(date_modified,0)=?"
                +" AND (hash IS ? OR hash=?)")) {
            for (HashUpdate u : updates) {
                if (u.hash == null || u.hash.length() != 64) continue;
                stmt.bindString(1, u.hash);
                stmt.bindLong(2, u.id);
                stmt.bindString(3, u.uri);
                stmt.bindLong(4, u.size);
                stmt.bindLong(5, u.dateModified);
                if (u.previousHash == null) stmt.bindNull(6); else stmt.bindString(6,u.previousHash);
                stmt.bindString(7,u.hash);
                stmt.executeUpdateDelete();
            }
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
    }

    public Features previous(long id, String digest) {
        try (Cursor rows = db().rawQuery("SELECT "+FEATURES+" FROM image_search_features e "+
                "WHERE e.media_id=? AND e.version=? AND e.digest=? AND "+HAS_COPY,
                new String[]{Long.toString(id),Integer.toString(VERSION),digest})) {
            return features(rows);
        }
    }

    // A scan owns one index instance. Two 20-bit maps can reject a cold miss
    // without scanning feature blobs or adding a permanent SQLite index.
    // A stale negative only costs an inference. Positives never authorize reuse.
    private static final class DigestHints {
        private static final int MASK=(1<<20)-1;
        private final java.util.BitSet first=new java.util.BitSet(MASK+1),second=new java.util.BitSet(MASK+1);

        private static long key(String prefix){
            if(prefix==null||prefix.length()<10)return -1;
            long value=0;
            for(int i=0;i<10;i++){
                int digit=Character.digit(prefix.charAt(i),16);
                if(digit<0)return -1;
                value=(value<<4)|digit;
            }
            return value;
        }
        synchronized void add(String digest){
            long value=key(digest);
            if(value>=0){first.set((int)(value>>>20));second.set((int)value&MASK);}
        }
        synchronized boolean missing(String digest){
            long value=key(digest);
            return value>=0&&(!first.get((int)(value>>>20))||!second.get((int)value&MASK));
        }
    }
    private volatile DigestHints scanDigests;

    public void prepareDigestHints(java.util.function.BooleanSupplier stop) throws InterruptedException {
        DigestHints hints=new DigestHints();
        long after=0;
        final int page=1024;
        String query="SELECT e.media_id,substr(e.digest,1,10) FROM image_search_features e"
                +" CROSS JOIN media m ON m.id=e.media_id WHERE e.media_id>? AND e.version=?"
                +" AND e.summary IS NOT NULL AND "+AutoTagStore.visible()+" ORDER BY e.media_id LIMIT "+page;
        for(;;){
            if(stop.getAsBoolean())throw new InterruptedException();
            int rows=0;
            try(Cursor c=db().rawQuery(query,new String[]{Long.toString(after),Integer.toString(VERSION)})){
                while(c.moveToNext()){
                    after=c.getLong(0);hints.add(c.getString(1));rows++;
                }
            }
            if(rows<page)break;
        }
        if(stop.getAsBoolean())throw new InterruptedException();
        scanDigests=hints;
    }

    /** A digest narrows the lookup. Recheck the complete digest, version and live source. */
    public Features byDigest(String digest) {
        if (digest==null||digest.isEmpty())return null;
        DigestHints hints=scanDigests;
        if (hints!=null&&hints.missing(digest))return null;
        try (Cursor rows=db().rawQuery("SELECT "+FEATURES+" FROM image_search_features e"
                +" CROSS JOIN media m ON m.id=e.media_id WHERE e.digest=? AND e.summary IS NOT NULL"
                +" AND length(e.dino_global)="+DINO_DIMS+" AND "+MATCH+" AND "+AutoTagStore.visible()+" LIMIT 1",
                new String[]{digest})) {
            return features(rows);
        }
    }

    /** Finds live images in scope already verified in SQLite to have the exact same SHA-256 digest. */
    public List<Models.MediaItem> exactDigestMatches(LibraryQuery query, long exclude, String digest, int limit) {
        if (digest == null || digest.isEmpty()) return new ArrayList<>();
        SmartRule.Sql scope = scope(query);
        String sql = "SELECT m.* FROM media m WHERE "+scope.where+" AND m.id<>? AND ("
                +"EXISTS(SELECT 1 FROM image_search_features e WHERE e.media_id=m.id AND "+MATCH+" AND e.digest=?)"
                +" OR EXISTS(SELECT 1 FROM duplicate_checks d WHERE d.media_id=m.id AND d.uri=m.uri"
                +" AND d.indexed_size=COALESCE(m.size,0) AND d.modified=COALESCE(m.date_modified,0) AND d.hash=?)"
                +") ORDER BY m.id LIMIT ?";
        return library.rawMedia(sql, AutoTagStore.args(scope, exclude, digest, digest, limit));
    }

    /** Finds live images in scope with the exact same byte length (including unindexed images). */
    public List<Models.MediaItem> sameSizeCandidates(LibraryQuery query, long exclude, long bytes, long after, int limit) {
        if (bytes <= 0 || limit <= 0) return new ArrayList<>();
        SmartRule.Sql scope = scope(query);
        return library.rawMedia("SELECT m.* FROM media m WHERE "+scope.where
                +" AND m.id>? AND m.id<>? AND m.size=? ORDER BY m.id LIMIT ?",
                AutoTagStore.args(scope, after, exclude, bytes, limit));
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
        return saveBatch(List.of(new BatchSaveEntry(item,value)),taskToken)[0];
    }

    /**
     * Persists a batch of newly indexed features in a single SQLite transaction,
     * returning a boolean array indicating which entries were committed.
     */
    public boolean[] saveBatch(List<BatchSaveEntry> entries, String taskToken) {
        int n = entries == null ? 0 : entries.size();
        boolean[] results = new boolean[n];
        if (n == 0) return results;
        SQLiteDatabase sql = db();
        long revBefore,revAfter;
        String dbId;
        boolean notifyAfterCommit=!sql.inTransaction();
        List<BatchSaveEntry> committedEntries = new ArrayList<>(n);
        sql.beginTransactionNonExclusive();
        try (android.database.sqlite.SQLiteStatement statement = sql.compileStatement(
                "INSERT OR REPLACE INTO image_search_features(media_id,version,uri,bytes,modified,width,height,digest,summary,dino_global,sscd,dino,local)"
                +" SELECT m.id,?,m.uri,COALESCE(m.size,0),COALESCE(m.date_modified,0),COALESCE(m.width,0),COALESCE(m.height,0),?,?,?,?,?,?"
                +" FROM media m WHERE "+AutoTagStore.LIVE+" AND m.id=? AND m.uri=? AND COALESCE(m.size,0)=?"
                +" AND COALESCE(m.date_modified,0)=? AND COALESCE(m.width,0)=? AND COALESCE(m.height,0)=?"
                +" AND (m.hash IS NULL OR m.hash IS ? OR m.hash IS ?)"
                +(taskToken==null?"":" AND EXISTS(SELECT 1 FROM model_tasks WHERE token=? AND state='RUNNING' AND kind='image_search')"))) {
            dbId=databaseId(sql);
            revBefore=revisionNumber(sql);
            for (int idx = 0; idx < n; idx++) {
                BatchSaveEntry entry = entries.get(idx);
                Models.MediaItem item = entry.item;
                Features value = entry.features;
                statement.clearBindings();
                statement.bindLong(1, VERSION);
                if (value == null) {
                    for (int i = 2; i <= 7; i++) statement.bindNull(i);
                } else {
                    statement.bindString(2, value.digest);
                    statement.bindBlob(3, value.summary);
                    statement.bindBlob(4, Arrays.copyOf(value.dino, DINO_DIMS));
                    if (value.sscd == null) statement.bindNull(5); else statement.bindBlob(5, value.sscd);
                    statement.bindBlob(6, value.dino);
                    statement.bindBlob(7, value.local);
                }
                statement.bindLong(8, item.id);
                statement.bindString(9, item.uri);
                statement.bindLong(10, item.size);
                statement.bindLong(11, item.dateModified);
                statement.bindLong(12, item.width);
                statement.bindLong(13, item.height);
                if (item.hash == null) statement.bindNull(14); else statement.bindString(14,item.hash);
                if (value == null) statement.bindNull(15); else statement.bindString(15,value.digest);
                if (taskToken != null) statement.bindString(16, taskToken);
                if (statement.executeInsert() != -1) {
                    results[idx] = true;
                    committedEntries.add(entry);
                }
            }
            revAfter=revisionNumber(sql);
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
        if (!committedEntries.isEmpty()) {
            DigestHints hints=scanDigests;
            if (hints!=null)for(var entry:committedEntries)if(entry.features!=null)hints.add(entry.features.digest());
            if (notifyAfterCommit) notifyVectorCacheBatchUpsert(library.appContext(),committedEntries,dbId,revBefore,revAfter);
            else notifyVectorCacheDirty();
        }
        return results;
    }

    /** Preserves verified image-search features across byte-identical in-app copies, moves, and renames. */
    static void relocateFeatures(SQLiteDatabase sql, Models.MediaItem source, Models.MediaItem target,
                                 boolean move, long modified, long size) {
        relocateFeatures(sql,source,target,move,modified,size,-1);
    }

    static void relocateFeatures(SQLiteDatabase sql, Models.MediaItem source, Models.MediaItem target,
                                 boolean move, long modified, long size, long revBefore) {
        if (source == null || target == null || source.video) return;
        if (move) {
            int updated;
            try (android.database.sqlite.SQLiteStatement stmt = prepareFeatureMove(sql)) {
                updated = moveFeatures(stmt, source, target.uri, modified, size);
            }
            if (updated > 0) {
                notifyVectorCacheRevAdvanced(databaseId(sql), revBefore, revisionNumber(sql));
            }
        } else {
            sql.execSQL("INSERT OR REPLACE INTO image_search_features"
                    +"(media_id,version,uri,bytes,modified,width,height,digest,summary,dino_global,sscd,dino,local)"
                    +" SELECT ?,version,?,?,?,width,height,digest,summary,dino_global,sscd,dino,local"
                    +" FROM image_search_features"
                    +" WHERE media_id=? AND version=? AND uri=? AND bytes=? AND modified=? AND width=? AND height=?",
                    new Object[]{target.id, target.uri, size, modified, source.id, VERSION,
                            source.uri, source.size, source.dateModified, source.width, source.height});
            notifyVectorCacheDirty();
        }
    }

    static android.database.sqlite.SQLiteStatement prepareFeatureMove(SQLiteDatabase sql) {
        return sql.compileStatement("UPDATE image_search_features SET uri=?,bytes=?,modified=?"
                +" WHERE media_id=? AND version=? AND uri=? AND bytes=? AND modified=? AND width=? AND height=?");
    }

    static int moveFeatures(android.database.sqlite.SQLiteStatement stmt, Models.MediaItem source,
                            String uri, long modified, long size) {
        stmt.bindString(1, uri);
        stmt.bindLong(2, size);
        stmt.bindLong(3, modified);
        stmt.bindLong(4, source.id);
        stmt.bindLong(5, VERSION);
        stmt.bindString(6, source.uri);
        stmt.bindLong(7, source.size);
        stmt.bindLong(8, source.dateModified);
        stmt.bindLong(9, source.width);
        stmt.bindLong(10, source.height);
        return stmt.executeUpdateDelete();
    }

    static Runnable featureMoveNotification(SQLiteDatabase sql, long before) {
        String id = databaseId(sql);
        long after = revisionNumber(sql);
        return () -> notifyVectorCacheRevAdvanced(id, before, after);
    }

    /** Keeps image-search feature rows valid when EXIF/bounds repair populates previously-zero dimensions. */
    static void syncDimensions(SQLiteDatabase sql, Models.MediaItem item, int width, int height, long revBefore) {
        if (item == null || item.video || width <= 0 || height <= 0) return;
        int updated;
        try (android.database.sqlite.SQLiteStatement stmt = sql.compileStatement(
                "UPDATE image_search_features SET width=?,height=?"
                +" WHERE media_id=? AND version=? AND uri=? AND bytes=? AND modified=? AND width=? AND height=?")) {
            stmt.bindLong(1, width);
            stmt.bindLong(2, height);
            stmt.bindLong(3, item.id);
            stmt.bindLong(4, VERSION);
            stmt.bindString(5, item.uri);
            stmt.bindLong(6, item.size);
            stmt.bindLong(7, item.dateModified);
            stmt.bindLong(8, item.width);
            stmt.bindLong(9, item.height);
            updated = stmt.executeUpdateDelete();
        }
        if (updated > 0) {
            notifyVectorCacheRevAdvanced(databaseId(sql), revBefore, revisionNumber(sql));
        }
    }

    static void notifyVectorCacheDirty() {
        com.animeshelf.app.imagesearch.ImageSearchVectorCache.markDirty();
    }

    private static void notifyVectorCacheBatchUpsert(android.content.Context context, List<BatchSaveEntry> entries, String dbId, long revBefore, long revAfter) {
        try {
            com.animeshelf.app.imagesearch.ImageSearchVectorCache.onBatchSaved(context, entries, dbId, revBefore, revAfter);
        } catch (RuntimeException ignored) {
            notifyVectorCacheDirty();
        }
    }

    private static void notifyVectorCacheRevAdvanced(String dbId, long revBefore, long revAfter) {
        try {
            com.animeshelf.app.imagesearch.ImageSearchVectorCache.onMetadataRevAdvanced(dbId, revBefore, revAfter);
        } catch (RuntimeException ignored) {
            notifyVectorCacheDirty();
        }
    }

    public long revisionNumber() {
        return revisionNumber(library.getReadableDatabase());
    }

    static long revisionNumber(SQLiteDatabase sql) {
        try (Cursor rows = sql.rawQuery(
                "SELECT value FROM library_settings WHERE [key]=?", new String[]{REV_KEY})) {
            if (rows.moveToFirst()) {
                String val = rows.getString(0);
                if (val != null) return Long.parseLong(val);
            }
        } catch (Exception ignored) {}
        return -1L;
    }

    public String databaseId() {
        return databaseId(library.getReadableDatabase());
    }

    private static String databaseId(SQLiteDatabase sql) {
        try (Cursor rows = sql.rawQuery(
                "SELECT value FROM library_settings WHERE [key]=?", new String[]{DB_ID_KEY})) {
            if (rows.moveToFirst()) return rows.getString(0);
        } catch (Exception ignored) {}
        return null;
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
        clean.stackScope=source.stackScope;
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
        if(!scope.stackScope.isEmpty())return ImageScope.label(library,scope);
        android.content.Context context = library.context();
        if ("folder".equals(scope.mode)) {
            String folder = SmartValues.folderLabel(scope.folder);
            return scope.descendants ? context.getString(R.string.image_search_scope_descendants,folder) : folder;
        }
        if ("album".equals(scope.mode) || "smart".equals(scope.mode)) {
            // UNION visits each ancestor once, even in a malformed cycle. Reconstruct
            // the path by id rather than depending on the recursive query's row order.
            String sql = "WITH RECURSIVE lineage(id,parent_id,name,is_smart) AS ("
                    + "SELECT id,parent_id,name,is_smart FROM albums WHERE id=?"
                    + " UNION SELECT a.id,a.parent_id,a.name,a.is_smart"
                    + " FROM lineage p JOIN albums a ON a.id=p.parent_id) SELECT * FROM lineage";
            record Ancestor(long parent, String name, boolean smart) {}
            java.util.Map<Long,Ancestor> albums = new java.util.HashMap<>();
            try (Cursor rows = library.getReadableDatabase().rawQuery(sql, new String[]{Long.toString(scope.id)})) {
                while (rows.moveToNext())
                    albums.put(rows.getLong(0), new Ancestor(rows.getLong(1), rows.getString(2), rows.getInt(3) != 0));
            }
            Ancestor selected = albums.remove(scope.id);
            if (selected == null) return context.getString(R.string.image_search_scope_album_deleted);
            java.util.ArrayDeque<String> names = new java.util.ArrayDeque<>();
            for (Ancestor a = selected; a != null; a = albums.remove(a.parent())) names.addFirst(a.name());
            String path = String.join(" / ", names);
            return selected.smart() ? context.getString(R.string.image_search_scope_smart_album, path) : path;
        }
        return context.getString(R.string.image_search_scope_full_library);
    }
}
