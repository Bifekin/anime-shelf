package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.hidden.HiddenSql;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Album catalog repository backed by persistent stats cache (album_stats_cache),
 * 3-tier sticky default covers (manual > surviving sticky > MAX(media_id)),
 * and dependency-specific revisions for annotation, membership and file changes.
 */
final class AlbumRepository {
    static final String STICKY_COVER_ORDER = "sticky_max_id";

    static final class RefreshResult {
        final int count;
        final long modified;
        final String coverUri;
        final boolean coverComputed;
        final String problem;

        RefreshResult(int count, long modified, String coverUri, boolean coverComputed) {
            this(count,modified,coverUri,coverComputed,null);
        }

        RefreshResult(int count, long modified, String coverUri, boolean coverComputed, String problem) {
            this.problem=problem;
            this.count = count;
            this.modified = modified;
            this.coverUri = coverUri;
            this.coverComputed = coverComputed;
        }
    }

    private record PendingOrdinaryCover(long albumId, int count, long modified, long coverMediaId,
                                        String coverUri, String ruleHash) {}

    private static final String INSERT_STATS = "INSERT OR REPLACE INTO album_stats_cache("
            + "album_id,media_count,latest_modified,cover_media_id,cover_uri,cover_order,"
            + "library_rev,rule_hash,computed_day,time_sensitive,updated_at,dependencies) ";
    private static final ExecutorService CACHE_WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "AlbumStatsCacheWriter");
        t.setDaemon(true);
        return t;
    });

    private AlbumRepository() {}

    private static String visible(String alias, boolean showHidden) {
        return (showHidden ? "" : " AND " + alias + ".hidden=0") + HiddenSql.notPending(alias);
    }

    static void flushPendingCacheWrites() {
        try {
            Future<?> barrier = CACHE_WRITER.submit(() -> {});
            barrier.get();
        } catch (Exception ignored) {
        }
    }

    static List<Models.Album> getAlbumDefinitions(AppDatabase db, boolean includeSmart) {
        return definitions(db, includeSmart ? "" : " WHERE a.is_smart=0", null);
    }

    static List<Models.Album> getChildAlbumDefinitions(AppDatabase db, long parentId) {
        return definitions(db, " WHERE a.parent_id=?", new String[]{Long.toString(parentId)});
    }

    // A warm catalog read never walks album_items. Validate cover visibility against live media
    // even when the cached count is usable. Hidden-inclusive results must stay out of this cache.
    private static List<Models.Album> definitions(AppDatabase db, String where, String[] args) {
        SQLiteDatabase sql = db.getReadableDatabase();
        CatalogRevision revisions = CatalogRevision.read(sql);
        String stackKey=stackKey(sql);
        long today = LocalDate.now().toEpochDay();
        boolean showHidden = HiddenPrefs.showHiddenInApp();
        String query = "SELECT a.*,COALESCE(c.media_count,0) AS cnt,COALESCE(c.latest_modified,0) AS modified,"
                + "(SELECT COUNT(*) FROM albums b WHERE b.parent_id=a.id) AS child_cnt,"
                + "c.library_rev,c.dependencies,c.rule_hash,c.computed_day,c.time_sensitive,c.cover_order,"
                + "p.uri AS pinned_cover,ms.uri AS cached_cover FROM albums a"
                + " LEFT JOIN album_stats_cache c ON c.album_id=a.id"
                + " LEFT JOIN media p ON p.id=a.cover_media_id AND p.deleted=0 AND p.excluded=0 AND p.offline=0"
                + visible("p", showHidden)
                + " LEFT JOIN media ms ON ms.id=c.cover_media_id AND ((a.is_smart=1 AND ms.deleted IN(0,1))"
                + " OR (ms.deleted=0 AND ms.excluded=0 AND ms.offline=0))" + visible("ms", showHidden)
                + where + " ORDER BY a.sort_order,a.name COLLATE NOCASE";
        List<Models.Album> out = new ArrayList<>();
        Map<Long, Models.Album> missing = new HashMap<>();
        try (Cursor c = sql.rawQuery(query, args)) {
            int rev = c.getColumnIndexOrThrow("library_rev");
            int dependencies = c.getColumnIndexOrThrow("dependencies");
            int hash = c.getColumnIndexOrThrow("rule_hash");
            int day = c.getColumnIndexOrThrow("computed_day");
            int timeSensitive = c.getColumnIndexOrThrow("time_sensitive");
            int order = c.getColumnIndexOrThrow("cover_order");
            int pinned = c.getColumnIndexOrThrow("pinned_cover");
            int cached = c.getColumnIndexOrThrow("cached_cover");
            while (c.moveToNext()) {
                Models.Album a = db.readAlbum(c);
                out.add(a);
                String expectedHash=ruleHash(a,false);
                if(a.smart&&c.getString(hash)!=null&&c.getString(hash).contains("|stack="))expectedHash+=stackKey;
                String savedHash=c.getString(hash);
                boolean inWindow=false;
                if(savedHash!=null&&savedHash.startsWith(expectedHash+"|window=")){
                    inWindow=currentWindow(savedHash,System.currentTimeMillis());
                    expectedHash=savedHash;
                }
                boolean compatible = !showHidden && STICKY_COVER_ORDER.equals(c.getString(order))
                        && (expectedHash.equals(c.getString(hash)) || a.smart&&(expectedHash+"|origin").equals(c.getString(hash)));
                long revision = revisions.forMask(a.smart ? c.getInt(dependencies) : CatalogRevision.MEMBERS);
                boolean fresh = compatible && revision >= 0 && c.getLong(rev) == revision
                        && (c.getInt(timeSensitive)==0||inWindow&&c.getLong(day)==today);
                String pin = c.getString(pinned);
                String sticky = c.getString(cached);
                if (a.smart) {
                    if (!compatible) {
                        a.count = 0;
                        a.modified = 0;
                    }
                    if (a.count > 0) a.coverUri = pin != null ? pin : sticky;
                    a.statsStale = !fresh || (a.count > 0 && a.coverUri == null);
                } else if (fresh && (a.count == 0 || sticky != null)) {
                    a.coverUri = pin != null ? pin : (a.count > 0 ? sticky : null);
                } else {
                    a.count = 0;
                    a.modified = 0;
                    a.coverUri = pin;
                    missing.put(a.id, a);
                }
            }
        }
        if (!missing.isEmpty()) refreshOrdinary(db, missing, showHidden, revisions.forMask(CatalogRevision.MEMBERS), today);
        return out;
    }

    private static void refreshOrdinary(AppDatabase db, Map<Long, Models.Album> missing,
                                        boolean showHidden, long revision, long today) {
        SQLiteDatabase sql = db.getReadableDatabase();
        List<Long> ids = new ArrayList<>(missing.keySet());
        List<PendingOrdinaryCover> writes = new ArrayList<>();
        for (int start = 0; start < ids.size(); start += 400) {
            String[] args = new String[Math.min(400, ids.size() - start)];
            for (int i = 0; i < args.length; i++) args[i] = Long.toString(ids.get(start + i));
            // LEFT JOIN also returns empty albums. Keep the previous sticky ID if all members
            // temporarily go offline, but never return an unavailable URI.
            String query = "WITH stats AS (SELECT a.id,COUNT(m.id) AS cnt,MAX(m.date_modified) AS modified,"
                    + "MAX(m.id) AS latest FROM albums a LEFT JOIN album_items ai ON ai.album_id=a.id"
                    + " LEFT JOIN media m ON m.id=ai.media_id AND m.deleted=0 AND m.excluded=0 AND m.offline=0"
                    + visible("m", showHidden)
                    + " WHERE a.is_smart=0 AND a.id IN(" + BulkMetadataEdit.marks(args.length) + ") GROUP BY a.id)"
                    + " SELECT s.id,s.cnt,COALESCE(s.modified,0),COALESCE(ms.id,s.latest,prev.media_id,0),"
                    + "COALESCE(ms.uri,ml.uri) FROM stats s"
                    + " LEFT JOIN album_stats_cache c ON c.album_id=s.id"
                    + " LEFT JOIN album_items prev ON prev.album_id=s.id AND prev.media_id=c.cover_media_id"
                    + " LEFT JOIN media ms ON ms.id=prev.media_id AND ms.deleted=0 AND ms.excluded=0 AND ms.offline=0"
                    + visible("ms", showHidden)
                    + " LEFT JOIN media ml ON ml.id=s.latest";
            try (Cursor c = sql.rawQuery(query, args)) {
                while (c.moveToNext()) {
                    Models.Album a = java.util.Objects.requireNonNull(missing.get(c.getLong(0)));
                    a.count = c.getInt(1);
                    a.modified = c.getLong(2);
                    String sticky = c.getString(4);
                    if (a.coverUri == null) a.coverUri = sticky;
                    if (!showHidden && revision >= 0) {
                        writes.add(new PendingOrdinaryCover(a.id, a.count, a.modified,
                                c.getLong(3), sticky, ruleHash(a, false)));
                    }
                }
            }
        }
        schedulePersistOrdinaryCovers(sql, writes, revision, today);
    }

    // Share an exact aggregate only during a single catalog load. Keep pinned and sticky
    // covers separate, and never reuse a result after an intervening library mutation.
    private record Filter(String where, List<String> args, long revision, long sticky) {}
    private record Stats(int count, long modified, long cover, String uri) {}
    static final class Aggregates {
        private final Map<Filter, Stats> values = new java.util.concurrent.ConcurrentHashMap<>();
    }

    private record PendingStats(long originRevision, Object[] values) {}
    private static final class ReadPass {
        final java.time.ZonedDateTime at = QueryDefinition.now();
        final Map<Filter, Stats> repeated;
        final Map<Filter, String> windows = new HashMap<>();
        private final SQLiteDatabase sql;
        private final List<PendingStats> pending = new ArrayList<>();

        ReadPass(AppDatabase db) { this(db, new Aggregates()); }
        ReadPass(AppDatabase db, Aggregates aggregates) {
            sql = db.getReadableDatabase();
            repeated = aggregates.values;
        }

        void store(long originRevision, Object[] values) {
            pending.add(new PendingStats(originRevision, values));
            if (pending.size() == 64) flush();
        }

        // All rule evaluation happens before taking the write lock. Only reproducible stats
        // are batched here. Every row still checks both global and applicable origin revisions.
        void flush() {
            if (pending.isEmpty()) return;
            try {
                if (!sql.isOpen() || sql.isReadOnly() || HiddenPrefs.showHiddenInApp()) return;
                boolean batch = pending.size() > 1 && !sql.inTransaction();
                if (batch) sql.beginTransactionNonExclusive();
                try {
                    for (PendingStats row : pending) {
                        sql.execSQL(INSERT_STATS + "SELECT ?,?,?,?,?,?,?,?,?,?,?,? WHERE ?="
                                + "(SELECT CAST(value AS INTEGER) FROM library_settings WHERE key='library_rev')"
                                + (row.originRevision < 0 ? "" : " AND " + OriginStore.REV + "=" + row.originRevision),
                                row.values);
                    }
                    if (batch) sql.setTransactionSuccessful();
                } finally {
                    if (batch) sql.endTransaction();
                }
            } catch (android.database.SQLException | IllegalStateException ignored) {
                // A closed or restored database will recompute these optional rows on demand.
            } finally {
                pending.clear();
            }
        }
    }

    static List<Models.Album> getAlbums(AppDatabase db) {
        List<Models.Album> rows = getAlbumDefinitions(db, true);
        Map<Long, Models.Album> sharedDefs = null;
        ReadPass pass = new ReadPass(db);
        for (int i = 0; i < rows.size(); i++) {
            Models.Album a = rows.get(i);
            if (!a.smart || !a.statsStale) continue;
            if (sharedDefs == null) {
                sharedDefs = new HashMap<>(rows.size() * 2);
                for (int j = 0; j < rows.size(); j++) {
                    Models.Album item = rows.get(j);
                    sharedDefs.put(item.id, item);
                }
            }
            RefreshResult res = refreshSmartAlbum(db, a, sharedDefs, pass);
            a.count = res.count;
            a.modified = res.modified;
            if (res.coverComputed) a.coverUri = res.coverUri;
            a.statsStale = false;
            a.statsProblem = res.problem;
        }
        pass.flush();
        return rows;
    }

    static Models.Album getAlbum(AppDatabase db, long id) {
        List<Models.Album> rows = definitions(db, " WHERE a.id=?", new String[]{Long.toString(id)});
        if (rows.isEmpty()) return null;
        Models.Album a = rows.get(0);
        if (a.smart && a.statsStale) {
            RefreshResult res = refreshSmartAlbum(db, a, null);
            a.count = res.count;
            a.modified = res.modified;
            if (res.coverComputed) a.coverUri = res.coverUri;
            a.statsStale = false;
            a.statsProblem = res.problem;
        }
        return a;
    }

    static List<Models.Album> getChildAlbums(AppDatabase db, long parentId) {
        List<Models.Album> children = getChildAlbumDefinitions(db, parentId);
        int staleCount = 0;
        for (int i = 0; i < children.size(); i++) {
            if (children.get(i).smart && children.get(i).statsStale) staleCount++;
        }
        if (staleCount == 0) return children;
        Map<Long, Models.Album> sharedDefs = staleCount > 1 ? buildDefinitionMap(db) : null;
        ReadPass pass = new ReadPass(db);
        for (int i = 0; i < children.size(); i++) {
            Models.Album child = children.get(i);
            if (!child.smart || !child.statsStale) continue;
            RefreshResult res = refreshSmartAlbum(db, child, sharedDefs, pass);
            child.count = res.count;
            child.modified = res.modified;
            if (res.coverComputed) child.coverUri = res.coverUri;
            child.statsStale = false;
            child.statsProblem = res.problem;
        }
        pass.flush();
        return children;
    }

    static Map<Long, Models.Album> buildDefinitionMap(AppDatabase db) {
        List<Models.Album> defs = AlbumRules.definitions(db);
        Map<Long, Models.Album> map = new HashMap<>(defs.size() * 2);
        for (int i = 0; i < defs.size(); i++) {
            Models.Album item = defs.get(i);
            map.put(item.id, item);
        }
        return map;
    }

    static RefreshResult refreshSmartAlbum(AppDatabase db, Models.Album album, Map<Long, Models.Album> sharedDefs) {
        return refreshSmartAlbum(db, album, sharedDefs, new Aggregates());
    }

    static RefreshResult refreshSmartAlbum(AppDatabase db, Models.Album album,
                                            Map<Long, Models.Album> sharedDefs, Aggregates aggregates) {
        ReadPass pass = new ReadPass(db, aggregates);
        RefreshResult result = refreshSmartAlbum(db, album, sharedDefs, pass);
        pass.flush();
        return result;
    }

    private static RefreshResult refreshSmartAlbum(AppDatabase db, Models.Album album,
                                                    Map<Long, Models.Album> sharedDefs, ReadPass pass) {
        SQLiteDatabase sql = pass.sql;
        CatalogRevision revisions = CatalogRevision.read(sql);
        String stackKey=stackKey(sql);
        long today = pass.at.toLocalDate().toEpochDay();
        boolean showHidden = HiddenPrefs.showHiddenInApp();
        String mediaVisibility = visible("m", showHidden);
        AlbumRules.CompiledRule compiled = AlbumRules.compile(db, album.id, sharedDefs, pass.at);
        if (!compiled.valid) return new RefreshResult(0, 0, null, true, "条件失效");
        long revBefore = revisions.forMask(compiled.dependencies);
        long originRevision=compiled.valid&&compiled.sql.where.contains("media_origin")?OriginStore.revision(sql):-1L;

        String pinnedCover = album.coverMediaId > 0 ? queryPinnedCover(sql, album.coverMediaId, showHidden) : null;
        long prevStickyId = pinnedCover == null ? readCachedCoverMediaId(sql, album.id) : 0L;
        String where = compiled.sql.where;
        boolean volatileRule = where.contains("sidecar_jobs")
                || where.contains("tag_group_items") || where.contains("model_");
        boolean share = !volatileRule && !showHidden && revBefore >= 0 && originRevision < 0
                && !where.contains("media_stacks") && compiled.dependencies != CatalogRevision.ALL
                && compiled.sql.args.size() <= 32 && where.length() <= 8192;
        Filter key = share ? new Filter(where, compiled.sql.args, revisions.library(), prevStickyId) : null;
        Stats stats;
        if (share && (pass.repeated.size() < 64 || pass.repeated.containsKey(key))) {
            stats = pass.repeated.computeIfAbsent(key, ignored ->
                    aggregate(sql, compiled.sql, prevStickyId, mediaVisibility));
        } else {
            stats = aggregate(sql, compiled.sql, prevStickyId, mediaVisibility);
        }
        long coverId = pinnedCover != null ? album.coverMediaId : stats.cover;
        String coverUri = stats.count == 0 ? null : pinnedCover != null ? pinnedCover : stats.uri;
        if (!showHidden && revBefore >= 0) {
            String deadline = "";
            if (compiled.timeSensitive) {
                if (share && (pass.windows.size() < 64 || pass.windows.containsKey(key))) {
                    deadline = pass.windows.computeIfAbsent(key, unused -> windowKey(sql, album, compiled, pass.at));
                } else deadline = windowKey(sql, album, compiled, pass.at);
            }
            String hash = ruleHash(album, false) + (where.contains("media_stacks") ? stackKey : "")
                    + deadline + (originRevision < 0 ? "" : "|origin");
            pass.store(originRevision, new Object[]{album.id, stats.count, stats.modified,
                    coverUri == null ? 0L : coverId, coverUri, STICKY_COVER_ORDER, revBefore, hash, today,
                    compiled.timeSensitive || volatileRule ? 1 : 0, System.currentTimeMillis(),
                    compiled.dependencies, revisions.library()});
        }
        return new RefreshResult(stats.count, stats.modified, coverUri, true);
    }

    private static Stats aggregate(SQLiteDatabase sql, SmartRule.Sql rule, long previous, String visibility) {
        String sticky = previous > 0
                ? "MAX(CASE WHEN m.id=? AND m.deleted=0 AND m.excluded=0 AND m.offline=0 THEN m.id END)," : "";
        List<String> args = new ArrayList<>(rule.args.size() + 1);
        if (previous > 0) args.add(Long.toString(previous));
        args.addAll(rule.args);
        String query = "SELECT s.cnt,s.modified,c.id,c.uri FROM ("
                + "SELECT COUNT(*) AS cnt,COALESCE(MAX(m.date_modified),0) AS modified,"
                + "COALESCE(" + sticky + "MAX(m.id),0) AS cover_id FROM media m WHERE ("
                + rule.where + ")" + visibility + ") s LEFT JOIN media c ON c.id=s.cover_id";
        try (Cursor rows = sql.rawQuery(query, args.toArray(new String[0]))) {
            if (!rows.moveToFirst()) return new Stats(0, 0, 0, null);
            return new Stats(rows.getInt(0), rows.getLong(1), rows.getLong(2), rows.getString(3));
        }
    }

    private static void schedulePersistOrdinaryCovers(SQLiteDatabase sql, List<PendingOrdinaryCover> batch,
                                                      long revision, long today) {
        if (batch.isEmpty() || sql.isReadOnly()) return;
        CACHE_WRITER.execute(() -> {
            // Keep the exact database handle that produced these rows. A close/restore must
            // never let an old worker open a new database and populate its cache.
            if (!sql.isOpen() || HiddenPrefs.showHiddenInApp()) return;
            try {
                if (CatalogRevision.read(sql).forMask(CatalogRevision.MEMBERS) != revision) return;
                sql.beginTransactionNonExclusive();
                try (SQLiteStatement write = sql.compileStatement(INSERT_STATS + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?)")) {
                    if (CatalogRevision.read(sql).forMask(CatalogRevision.MEMBERS) != revision) return;
                    write.bindString(6, STICKY_COVER_ORDER);
                    write.bindLong(7, revision);
                    write.bindLong(9, today);
                    write.bindLong(10, 0);
                    write.bindLong(11, System.currentTimeMillis());
                    write.bindLong(12, CatalogRevision.MEMBERS);
                    for (PendingOrdinaryCover item : batch) {
                        write.bindLong(1, item.albumId);
                        write.bindLong(2, item.count);
                        write.bindLong(3, item.modified);
                        write.bindLong(4, item.coverMediaId);
                        if (item.coverUri == null) write.bindNull(5);
                        else write.bindString(5, item.coverUri);
                        write.bindString(8, item.ruleHash);
                        write.executeInsert();
                    }
                    sql.setTransactionSuccessful();
                } finally {
                    sql.endTransaction();
                }
            } catch (android.database.SQLException | IllegalStateException ignored) {
                // A closed database or concurrent deletion can be retried on the next read.
            }
        });
    }

    // Older caches contain a day but no rolling deadline. Recompute those once.
    private static boolean currentWindow(String hash,long now){
        int start=hash.indexOf("|window=");
        if(start<0)return false;
        int end=hash.indexOf('|',start+8);
        String[] parts=hash.substring(start+8,end<0?hash.length():end).split(",");
        try{
            return parts.length==3&&parts[0].equals(java.time.ZoneId.systemDefault().getId())
                    &&now>=Long.parseLong(parts[1])&&now<Long.parseLong(parts[2]);
        }catch(NumberFormatException invalid){return false;}
    }

    private static long earliest(SQLiteDatabase sql,String field,long threshold){
        // Keep the live-media index prefix. Pending and hidden rows cannot move this deadline.
        try(Cursor c=sql.rawQuery("SELECT "+field+" FROM media m WHERE "+LibraryQuery.visibleMedia("all")
                +visible("m",false)+" AND "+field+">=? ORDER BY "+field+" ASC LIMIT 1",
                new String[]{Long.toString(Math.max(1, threshold))})){
            return c.moveToFirst()&&!c.isNull(0)?c.getLong(0):Long.MAX_VALUE;
        }
    }

    private static String windowKey(SQLiteDatabase sql,Models.Album album,AlbumRules.CompiledRule compiled,java.time.ZonedDateTime atTime){
        if(!compiled.timeSensitive||!compiled.valid)return "";
        // Composite rolling windows may enter/leave through multiple branches. Do not guess their expiry.
        SmartRule tree=SmartRule.fromJson(album.ruleJson);
        if(tree.parentOnly||!tree.groups.isEmpty()||tree.conditions.size()!=1)return "";
        SmartRule.Condition condition=tree.conditions.get(0);
        if(!condition.field.startsWith("date"))return "";
        java.time.ZoneId zone=atTime.getZone();
        long now=atTime.toInstant().toEpochMilli();
        long expires=atTime.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        if(QueryDefinition.relative(condition.op)&&!"calendarDays".equals(condition.op)){
            if(!java.util.Set.of("lastDays","rollingDays").contains(condition.op)||compiled.sql.args.size()!=2)return "";
            String field=SmartRule.NUM.get(condition.field);
            long from=Long.parseLong(compiled.sql.args.get(0));
            now=Long.parseLong(compiled.sql.args.get(1));
            long entering=earliest(sql,field,now+1);
            long oldest=earliest(sql,field,from);
            expires=Math.min(expires,entering);
            if(oldest<=now)expires=Math.min(expires,now+(oldest-from)+1);
            if("lastDays".equals(condition.op)){
                // A local-day offset is linear only until either endpoint crosses a zone transition.
                for(long endpoint:new long[]{from,now}){
                    var instant=java.time.Instant.ofEpochMilli(endpoint);
                    var rules=zone.getRules();
                    var transition=rules.nextTransition(instant);
                    if(transition!=null)expires=Math.min(expires,now+(transition.getInstant().toEpochMilli()-endpoint));
                    if(!rules.isFixedOffset()&&rules.getValidOffsets(instant.atZone(zone).toLocalDateTime()).size()!=1)return "";
                }
                var at=java.time.Instant.ofEpochMilli(now).atZone(zone);
                if(!at.toLocalTime().equals(java.time.Instant.ofEpochMilli(from).atZone(zone).toLocalTime()))return "";
            }
        }
        return "|window="+zone.getId()+","+now+","+expires;
    }

    private static String stackKey(SQLiteDatabase sql){
        return "|stack="+android.database.DatabaseUtils.stringForQuery(sql,
                "SELECT COALESCE((SELECT value FROM library_settings WHERE key='stack_rev'),'0')",null);
    }

    private static long readCachedCoverMediaId(SQLiteDatabase sql, long albumId) {
        try (Cursor c = sql.rawQuery("SELECT cover_media_id FROM album_stats_cache WHERE album_id=?",
                new String[]{Long.toString(albumId)})) {
            if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) {
        }
        return 0L;
    }

    private static String queryPinnedCover(SQLiteDatabase sql, long coverMediaId, boolean showHidden) {
        try (Cursor c = sql.rawQuery(
                "SELECT m.uri FROM media m WHERE m.id=? AND m.deleted=0 AND m.excluded=0 AND m.offline=0"
                        + visible("m", showHidden),
                new String[]{Long.toString(coverMediaId)})) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    static String coverOrderKey(AppDatabase db) {
        return STICKY_COVER_ORDER;
    }

    static boolean isDefaultModifiedDescCoverOrder(AppDatabase db) {
        LibraryQuery q = new LibraryQuery();
        DisplayOptions.readOrder(db.displayPreferences(), q);
        return "modified".equals(q.sort) && !q.isAscending();
    }

    static String ruleHash(Models.Album a) {
        return ruleHash(a, HiddenPrefs.showHiddenInApp());
    }

    private static String ruleHash(Models.Album a, boolean showHidden) {
        String rule = a.ruleJson == null ? "" : a.ruleJson;
        String parent = a.parentId == null ? "" : Long.toString(a.parentId);
        return parent + "|" + a.coverMediaId + "|" + Integer.toHexString(rule.hashCode()) + ":" + rule.length() + (showHidden ? "|h1" : "|h0");
    }
}
