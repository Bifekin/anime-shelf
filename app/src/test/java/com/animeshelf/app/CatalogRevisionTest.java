package com.animeshelf.app;

import static org.junit.Assert.*;

import android.database.sqlite.SQLiteDatabase;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class CatalogRevisionTest {
    private final LibraryDatabaseTest f = new LibraryDatabaseTest();
    private AppDatabase db;
    private SQLiteDatabase sql;
    private long id;

    @Before public void setup() throws Exception {
        f.setup();
        db = f.db;
        sql = db.getWritableDatabase();
        id = f.media("art.png").id;
    }

    @After public void close() {
        AlbumRepository.flushPendingCacheWrites();
        FolderStatsCache.flushPendingCacheWrites();
        db.close();
    }

    private long album(String field, String op, String value) {
        SmartRule rule = new SmartRule();
        rule.conditions.add(new SmartRule.Condition(field, op, value));
        return db.createAlbum(field + value, null, true, rule.toJson());
    }

    private void stale(Long... ids) {
        Set<Long> actual = new HashSet<>();
        for (Models.Album a : db.getAlbumDefinitions(true)) if (a.statsStale) actual.add(a.id);
        assertEquals(Set.of(ids), actual);
    }

    private boolean folderHit() {
        return FolderStatsCache.readTree(f.context, db, false, true).cacheHit;
    }

    @Test public void onlyResolvedDependenciesExpireOnAnnotationAndMembershipChanges() throws Exception {
        long ordinary = db.createAlbum("收藏册", null, false, null);
        long rating = album("rating", "gte", "4");
        long child = album("albumRef", "eq", "" + rating);
        long favorite = album("favorite", "eq", "1");
        long member = album("albumId", "eq", "" + ordinary);
        long tags = album("tagCount", "eq", "0");
        long format = album("extension", "eq", "png");
        long folder = album("nestedFolder", "in", SmartValues.folders(List.of("primary|Test"), true));
        long tag = db.createTag("天台");
        db.getAlbums();
        AlbumRepository.flushPendingCacheWrites();
        assertEquals(1, db.getAlbum(format).count);
        assertEquals(1, db.getAlbum(folder).count);
        stale();
        assertFalse(folderHit());
        FolderStatsCache.flushPendingCacheWrites();
        assertTrue(folderHit());
        sql.execSQL("UPDATE album_stats_cache SET updated_at=0");
        db.setRating(id, 4);
        stale(rating, child);
        assertEquals(1, db.getAlbum(child).count);
        db.getAlbums();
        db.setFavorite(id, true);
        stale(favorite);
        db.getAlbums();
        BulkMetadataEdit.tags(db, List.of(id), List.of(tag), List.of(), null);
        stale(tags);
        assertEquals(0, db.getAlbum(tags).count);
        db.addTagToMedia(id, db.createTag("夏日"), "MANUAL", 1);
        stale(tags);
        db.getAlbums();
        AlbumRepository.flushPendingCacheWrites();
        assertEquals(4, f.scalar("SELECT COUNT(*) FROM album_stats_cache WHERE updated_at=0"));
        FolderStatsCache.invalidate();
        assertTrue("annotations must retain the on-disk tree", folderHit());
        db.addToAlbum(ordinary, List.of(id));
        stale(member);
        assertEquals(1, db.getAlbum(ordinary).count);
        assertEquals(1, db.getAlbum(member).count);
        assertTrue(folderHit());
        db.getAlbums();
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=" + id);
        stale(rating, child, favorite, member, tags, format, folder);
        assertFalse(folderHit());
        for (Models.Album a : db.getAlbums()) {
            assertEquals(0, a.count);
            assertNull(a.coverUri);
        }
    }

    @Test public void mixedChangesRollbackAndUnknownChangesAreConservative() {
        long png = album("extension", "eq", "png");
        long tags = album("tagCount", "eq", "0");
        long star = album("favorite", "eq", "1");
        db.getAlbums();
        var old = CatalogRevision.read(sql);
        sql.beginTransaction();
        try {
            sql.execSQL("UPDATE media SET rating=3, favorite=1, offline=1");
            assertTrue(CatalogRevision.folders(sql) > old.forMask(0));
        } finally { sql.endTransaction(); }
        assertEquals(old, CatalogRevision.read(sql));
        stale();
        CatalogRevision.imported(sql);
        stale(tags, star);
        db.getAlbums();
        LibrarySchema.bumpLibraryRevision(sql);
        stale(png, tags, star);
        db.getAlbums();
        sql.execSQL("UPDATE media SET rating=3, favorite=1, offline=1");
        stale(png, tags, star);
        for (Models.Album a : db.getAlbums()) assertEquals(0, a.count);
    }

    @Test public void nextRollingBoundaryIgnoresEarlierInvisibleAndOutOfWindowRows() throws Exception {
        long soon = System.currentTimeMillis() + 900_000;
        long future = f.media("future.png").id;
        long hidden = f.media("hidden.png").id;
        sql.execSQL("UPDATE media SET date_modified=? WHERE id=?", new Object[]{soon, future});
        sql.execSQL("UPDATE media SET date_modified=?,hidden=1 WHERE id=?", new Object[]{soon - 60_000, hidden});
        long rolling = album("dateModified", "rollingDays", "7");
        assertEquals(0, db.getAlbum(rolling).count);
        String hash = android.database.DatabaseUtils.stringForQuery(sql,
                "SELECT rule_hash FROM album_stats_cache WHERE album_id=" + rolling, null);
        long midnight = java.time.LocalDate.now().plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault())
                .toInstant().toEpochMilli();
        assertTrue(hash, hash.endsWith("," + Math.min(soon, midnight)));
        sql.execSQL("UPDATE media SET date_modified=? WHERE id=?", new Object[]{System.currentTimeMillis()-10_000, id});
        assertEquals(1, db.getAlbum(rolling).count);
    }

    @Test public void installingTwicePreservesCountersAndLegacyCacheCanBeRefreshed() {
        long recent = album("dateModified", "lastDays", "7");
        db.getAlbums();
        db.setFavorite(id, true);
        CatalogRevision before = CatalogRevision.read(sql);
        // SQLiteOpenHelper performs schema DDL on the writer connection.
        sql.beginTransaction();
        try {
            LibrarySchema.installRevisionTriggers(sql);
            LibrarySchema.installRevisionTriggers(sql);
            sql.setTransactionSuccessful();
        } finally { sql.endTransaction(); }
        assertEquals(before, CatalogRevision.read(sql));
        stale();
        sql.execSQL("UPDATE album_stats_cache SET rule_hash='legacy'");
        stale(recent);
        db.getAlbums();
        stale();
    }
}
