package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.hidden.HiddenSql;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import static com.animeshelf.app.NavigationMenu.*;

/** One snapshot per gallery handle. A changed projection recomputes only its counters. */
final class MenuCounts {
    private record Stamp(CatalogRevision catalog, long epoch, long visibility, String stacks, long pending) {}
    private record Snapshot(SQLiteDatabase db, Stamp stamp, Map<Integer,Integer> values) {}
    private volatile Snapshot snapshot;

    static void install(SQLiteDatabase sql) {
        // These two sets can change independently of the media and stack revisions.
        sql.execSQL("INSERT OR IGNORE INTO library_settings(key,value) VALUES('library_rev','0')");
        watch(sql, "similar_ignored_groups", "ignore", false);
        watch(sql, "sidecar_jobs", "pending", true);
    }

    private static void watch(SQLiteDatabase sql, String table, String name, boolean pending) {
        String key = "menu_" + name;
        sql.execSQL("INSERT OR IGNORE INTO library_settings(key,value) VALUES('"+key+"','0')");
        String bump = " BEGIN UPDATE library_settings SET value=CAST(value AS INTEGER)+1 WHERE key='"+key+"'; END";
        for (String event : new String[]{"INSERT","DELETE","UPDATE"}) {
            String when = event.equals("UPDATE") && pending
                    ? " WHEN (OLD.status='SAVED')<>(NEW.status='SAVED') OR OLD.media_id<>NEW.media_id" : "";
            if (event.equals("UPDATE") && !pending) when=" WHEN OLD.signature<>NEW.signature";
            sql.execSQL("CREATE TRIGGER IF NOT EXISTS "+key+"_"+event+" AFTER "+event+" ON "+table+when+bump);
        }
    }

    private static Stamp readStamp(AppDatabase db, SQLiteDatabase sql) {
        CatalogRevision revision = CatalogRevision.read(sql);
        try (Cursor c = sql.rawQuery("SELECT (SELECT value FROM library_settings WHERE key='stack_rev'),"
                +"(SELECT value FROM library_settings WHERE key='image_search_rev'),"
                +"(SELECT active_run FROM similar_image_state WHERE id=1),"
                +"(SELECT value FROM library_settings WHERE key='menu_ignore'),"
                +"(SELECT value FROM library_settings WHERE key='menu_pending'),"
                +"(SELECT value FROM library_settings WHERE key='stack_scope_rev'),"
                +"(SELECT value FROM library_settings WHERE key='stack_input_rev')",null)) {
            if (!c.moveToFirst()) throw new IllegalStateException("无法读取图库状态");
            return new Stamp(revision, db.fileEpoch(), HiddenPrefs.visibilityRevision(),
                    c.getString(0)+"/"+c.getString(1)+"/"+c.getString(2)+"/"+c.getString(3)+"/"+c.getString(5)+"/"+c.getString(6), c.getLong(4));
        }
    }

    private static int count(AppDatabase db, String filter) {
        LibraryQuery q = new LibraryQuery();
        q.filter = filter;
        return q.count(db);
    }

    Map<Integer,Integer> read(AppDatabase db, BooleanSupplier cancelled) {
        SQLiteDatabase sql = db.getReadableDatabase();
        for (int retry=0; retry<2 && !cancelled.getAsBoolean(); retry++) {
            Stamp now = readStamp(db,sql);
            Snapshot saved = snapshot;
            boolean cacheable = !sql.inTransaction() && now.catalog.library() >= 0;
            Stamp prev = cacheable && saved != null && saved.db == sql ? saved.stamp : null;
            if (now.equals(prev)) return saved.values;
            boolean base = prev == null || now.epoch != prev.epoch || now.visibility != prev.visibility
                    || now.catalog.forMask(0) != prev.catalog.forMask(0);
            Map<Integer,Integer> counts = prev == null ? new HashMap<>() : new HashMap<>(saved.values);
            String visible = "m.deleted=0 AND m.excluded=0"+ HiddenSql.visibilityClause("m","all")
                    + HiddenSql.pendingExclusion("m");
            if (base) {
                counts.put(ALL,count(db,"all"));
                counts.put(VIDEOS,count(db,"videos"));
                counts.put(TRASH,count(db,"trash"));
                counts.put(OFFLINE,count(db,"offline"));
                counts.put(HIDDEN,count(db,"hidden"));
                counts.put(ALBUMS,scalar(db,"SELECT COUNT(*) FROM albums WHERE parent_id IS NULL"));
                if (cancelled.getAsBoolean()) return Map.of();
                counts.put(FOLDERS,scalar(db,"SELECT COUNT(*) FROM (SELECT m.volume,m.folder_key FROM media m WHERE "
                        +visible+" GROUP BY m.volume,m.folder_key)"));
            }
            if (base || now.catalog.forMask(CatalogRevision.RATING)!=prev.catalog.forMask(CatalogRevision.RATING))
                counts.put(RATINGS,count(db,"rated"));
            if (base || now.catalog.forMask(CatalogRevision.FAVORITE)!=prev.catalog.forMask(CatalogRevision.FAVORITE))
                counts.put(FAVORITES,count(db,"favorites"));
            if (base || now.pending!=prev.pending)
                counts.put(PENDING,(int)LibraryQuery.pendingHomeCount(db));
            if (cancelled.getAsBoolean()) return Map.of();
            if (base || now.catalog.forMask(CatalogRevision.TAGS)!=prev.catalog.forMask(CatalogRevision.TAGS))
                counts.put(TAGS,scalar(db,"SELECT COUNT(DISTINCT mt.tag_id) FROM media_tags mt JOIN media m"
                        +" ON m.id=mt.media_id WHERE m.offline=0 AND "+visible));
            if (cancelled.getAsBoolean()) return Map.of();
            if (base || !now.stacks.equals(prev.stacks))
                counts.put(IMAGE_STACKS,ImageScope.current(sql)?SimilarReview.pendingGroupCount(db):-1);
            if (!now.equals(readStamp(db,sql))) continue;
            Map<Integer,Integer> result = java.util.Collections.unmodifiableMap(counts);
            if (cacheable) snapshot = new Snapshot(sql, now, result);
            return result;
        }
        return Map.of();
    }
}
