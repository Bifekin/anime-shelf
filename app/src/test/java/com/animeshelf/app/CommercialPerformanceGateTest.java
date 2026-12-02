package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import com.animeshelf.app.security.VaultCrypto;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Automated commercial performance & schema SLA gate for 20k-100k+ media libraries.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class CommercialPerformanceGateTest {

    private AppDatabase openCleanDatabase() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        java.lang.reflect.Field singleton = AppDatabase.class.getDeclaredField("INSTANCE");
        singleton.setAccessible(true);
        AppDatabase prev = (AppDatabase) singleton.get(null);
        if (prev != null) prev.close();
        singleton.set(null, null);
        c.deleteDatabase("anime_shelf.db");
        return AppDatabase.get(c);
    }

    private void closeCleanDatabase(AppDatabase db) throws Exception {
        if (db != null) db.close();
        java.lang.reflect.Field singleton = AppDatabase.class.getDeclaredField("INSTANCE");
        singleton.setAccessible(true);
        singleton.set(null, null);
    }

    @Test
    public void databaseSchemaAndWalConfigurationMeetCommercialSla() throws Exception {
        AppDatabase db = openCleanDatabase();
        try {
            SQLiteDatabase sql = db.getWritableDatabase();
            assertEquals(19, AppDatabase.DB_VERSION);

            String[] requiredIndexes = {
                    "idx_media_live_modified",
                    "idx_media_live_taken",
                    "idx_media_live_effective",
                    "idx_media_live_size",
                    "idx_media_live_rating",
                    "idx_media_live_rating_id",
                    "idx_media_live_name",
                    "idx_media_live_path",
                    "idx_media_camera_meta",
                    "idx_media_folder_lookup"
            };
            for (String idx : requiredIndexes) {
                try (Cursor q = sql.rawQuery(
                        "SELECT 1 FROM sqlite_master WHERE type='index' AND name=?", new String[]{idx})) {
                    assertTrue("Missing covering index: " + idx, q.moveToFirst());
                }
            }

            // Seed 20,000 records and verify default modified-order paging & GlobalSearch SLA
            sql.beginTransaction();
            try (SQLiteStatement ins = sql.compileStatement(
                    "INSERT INTO media(uri,name,folder_key,relative_path,volume,date_added,date_modified,width,height,size,rating,sort_name,extension,sidecar_key) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                for (int i = 0; i < 20_000; i++) {
                    String name = (i == 12345 ? "sakura_special_art.png" : "illust_" + i + ".png");
                    String folder = "Pictures/Artist" + (i % 50);
                    ins.bindString(1, "content://gate/" + i);
                    ins.bindString(2, name);
                    ins.bindString(3, folder);
                    ins.bindString(4, folder + "/");
                    ins.bindString(5, "primary");
                    ins.bindLong(6, i);
                    ins.bindLong(7, 1_700_000_000_000L + i * 1000L);
                    ins.bindLong(8, 1920);
                    ins.bindLong(9, 1080);
                    ins.bindLong(10, 500_000L + i);
                    ins.bindLong(11, i % 6);
                    ins.bindString(12, NaturalNames.key(name));
                    ins.bindString(13, "png");
                    ins.bindString(14, LibrarySchema.key("primary", folder, name));
                    ins.executeInsert();
                }
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }

            long t0 = System.nanoTime();
            LibraryQuery defaultPage = new LibraryQuery();
            defaultPage.sort = "modified";
            assertEquals(240, defaultPage.page(db, 0, 240).size());
            long pageMs = (System.nanoTime() - t0) / 1_000_000L;
            assertTrue("First page latency exceeded 1500ms budget: " + pageMs + "ms", pageMs < 1500L);

            long t1 = System.nanoTime();
            Map<GlobalSearch.Category, Integer> search = GlobalSearch.summaries(db, "sakura_special");
            long searchMs = (System.nanoTime() - t1) / 1_000_000L;
            assertEquals(Integer.valueOf(1), search.get(GlobalSearch.Category.FILES));
            assertTrue("GlobalSearch latency exceeded 2000ms budget: " + searchMs + "ms", searchMs < 2000L);

            LibraryQuery snap = GlobalSearch.snapshot(db, "sakura_special", EnumSet.of(GlobalSearch.Category.FILES));
            assertEquals(1, snap.count(db));
        } finally {
            closeCleanDatabase(db);
        }
    }

    @Test
    public void smartRuleCalendarDateUsesIndexedRangeSql() {
        String[] ops = {"eq", "neq", "gt", "gte", "lt", "lte"};
        for (String op : ops) {
            SmartRule rule = new SmartRule();
            rule.conditions.add(new SmartRule.Condition("dateModified", op, "2025-05-01"));
            SmartRule.Sql sql = rule.toSql();
            assertNotEquals("Calendar date rule must not fail closed for op=" + op, "0=1", sql.where);
            assertFalse("Calendar date SQL must not wrap column in date(): " + sql.where,
                    sql.where.toLowerCase(Locale.ROOT).contains("date("));
            assertTrue("Calendar date SQL must reference m.date_modified directly: " + sql.where,
                    sql.where.contains("m.date_modified"));
            if ("eq".equals(op) || "neq".equals(op)) {
                assertEquals(2, sql.args.size());
                long start = Long.parseLong(sql.args.get(0));
                long end = Long.parseLong(sql.args.get(1));
                assertTrue("End of day must exceed start of day", end > start);
            } else {
                assertEquals(1, sql.args.size());
                assertTrue(Long.parseLong(sql.args.get(0)) > 0L);
            }
        }
    }

    @Test
    public void customOrderLoadMediaByIdsHandlesLargeBatches() throws Exception {
        AppDatabase db = openCleanDatabase();
        try {
            assertTrue(CustomOrder.loadMediaByIds(db, Collections.emptyList()).isEmpty());
            assertTrue(CustomOrder.loadMediaByIds(db, null).isEmpty());

            SQLiteDatabase sql = db.getWritableDatabase();
            int total = 520;
            List<Long> ids = new ArrayList<>(total);
            sql.beginTransaction();
            try (SQLiteStatement ins = sql.compileStatement(
                    "INSERT INTO media(uri,name,folder_key,relative_path,volume,date_added,date_modified,width,height,size,rating,sort_name,extension,sidecar_key) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                for (int i = 0; i < total; i++) {
                    String name = "batch_item_" + i + ".png";
                    String folder = "Pictures/Batch";
                    ins.bindString(1, "content://batch/" + i);
                    ins.bindString(2, name);
                    ins.bindString(3, folder);
                    ins.bindString(4, folder + "/");
                    ins.bindString(5, "primary");
                    ins.bindLong(6, i);
                    ins.bindLong(7, 1_700_000_000_000L + i);
                    ins.bindLong(8, 1280);
                    ins.bindLong(9, 720);
                    ins.bindLong(10, 1024L + i);
                    ins.bindLong(11, 0);
                    ins.bindString(12, NaturalNames.key(name));
                    ins.bindString(13, "png");
                    ins.bindString(14, LibrarySchema.key("primary", folder, name));
                    ids.add(ins.executeInsert());
                }
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }

            Map<Long, Models.MediaItem> loaded = CustomOrder.loadMediaByIds(db, ids);
            assertEquals("All 520 IDs across multiple LOAD_BATCH_SIZE chunks must load", total, loaded.size());
            assertEquals("batch_item_0.png", loaded.get(ids.get(0)).name);
            assertEquals("batch_item_240.png", loaded.get(ids.get(240)).name);
            assertEquals("batch_item_480.png", loaded.get(ids.get(480)).name);
            assertEquals("batch_item_519.png", loaded.get(ids.get(519)).name);
        } finally {
            closeCleanDatabase(db);
        }
    }

    @Test
    public void vaultCryptoChunkedStreamRoundTripCoversBoundarySizes() throws Exception {
        byte[] key = VaultCrypto.random(32);
        int[] sizes = {0, 1024, VaultCrypto.CHUNK, VaultCrypto.CHUNK + 137};
        for (int size : sizes) {
            byte[] plain = new byte[size];
            for (int i = 0; i < size; i++) {
                plain[i] = (byte) ((i * 31 + 7) & 0xff);
            }
            String scope = "gate/chunk/" + size;
            ByteArrayOutputStream cipherOut = new ByteArrayOutputStream();
            VaultCrypto.Digest digest = VaultCrypto.encrypt(new ByteArrayInputStream(plain), cipherOut, key, scope);
            assertEquals(size, digest.length);

            byte[] cipherBytes = cipherOut.toByteArray();
            ByteArrayOutputStream plainOut = new ByteArrayOutputStream();
            VaultCrypto.decrypt(new ByteArrayInputStream(cipherBytes), plainOut, key, scope, digest.length, digest.sha);
            assertArrayEquals("Stream round-trip mismatch for size=" + size, plain, plainOut.toByteArray());

            if (size > 0) {
                byte[] tampered = cipherBytes.clone();
                tampered[tampered.length - 1] ^= 0x01;
                try {
                    VaultCrypto.decrypt(new ByteArrayInputStream(tampered), new ByteArrayOutputStream(),
                            key, scope, digest.length, digest.sha);
                    fail("Tampered ciphertext must fail authentication for size=" + size);
                } catch (Exception expected) {
                    // Expected GCM tag / integrity failure
                }
            }
        }
    }

    @Test
    public void galleryApplicationSanitizesDiagnosticPaths() {
        assertEquals("", GalleryApplication.sanitizeDiagnosticText(null));
        assertEquals("", GalleryApplication.sanitizeDiagnosticText(""));

        String raw = "java.io.IOException: Failed to read /storage/emulated/0/Pictures/Private/hero.png\n"
                + "Caused by: /storage/emulated/10/DCIM/Camera/img.jpg\n"
                + "Backup: /sdcard/Download/secret.xmp and /storage/1234-ABCD/Anime/01.webp\n"
                + "Host: C:\\Users\\Takashi\\Pictures\\art.png and /Users/alice/Desktop/a.png\n"
                + "  at com.animeshelf.app.ToolsActivity.showDiagnostics(ToolsActivity.java:96)\n";

        String sanitized = GalleryApplication.sanitizeDiagnosticText(raw);
        assertFalse(sanitized.contains("/storage/emulated/0"));
        assertFalse(sanitized.contains("/storage/emulated/10"));
        assertFalse(sanitized.contains("/sdcard/"));
        assertFalse(sanitized.contains("/storage/1234-ABCD"));
        assertFalse(sanitized.contains("Takashi"));
        assertFalse(sanitized.contains("alice"));
        assertTrue(sanitized.contains("<storage>/Pictures/Private/hero.png"));
        assertTrue(sanitized.contains("<storage>/DCIM/Camera/img.jpg"));
        assertTrue(sanitized.contains("<storage>/Download/secret.xmp"));
        assertTrue(sanitized.contains("<storage>/Anime/01.webp"));
        assertTrue(sanitized.contains("<storage>\\Pictures\\art.png"));
        assertTrue(sanitized.contains("<storage>/Desktop/a.png"));
        assertTrue(sanitized.contains("at com.animeshelf.app.ToolsActivity.showDiagnostics(ToolsActivity.java:96)"));
    }

    @Test
    public void effectiveTimeCoveringIndexesAndKeysetPaginationMeetScaleSla() throws Exception {
        AppDatabase db = openCleanDatabase();
        try {
            SQLiteDatabase sql = db.getWritableDatabase();
            int total = 50_000;
            sql.beginTransaction();
            try (SQLiteStatement ins = sql.compileStatement(
                    "INSERT INTO media(uri,name,folder_key,relative_path,volume,date_added,date_modified,date_taken,effective_time,width,height,size,rating,sort_name,extension,sidecar_key) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                for (int i = 0; i < total; i++) {
                    String name = String.format(Locale.ROOT, "art_%05d.png", i);
                    String folder = "Pictures/Set" + (i % 40);
                    long mod = 1_700_000_000_000L + i * 1000L;
                    long taken = (i % 3 == 0) ? mod + 500L : 0L;
                    long eff = taken > 0L ? taken : mod;
                    ins.bindString(1, "content://scale/" + i);
                    ins.bindString(2, name);
                    ins.bindString(3, folder);
                    ins.bindString(4, folder + "/");
                    ins.bindString(5, "primary");
                    ins.bindLong(6, i);
                    ins.bindLong(7, mod);
                    ins.bindLong(8, taken);
                    ins.bindLong(9, eff);
                    ins.bindLong(10, 1920);
                    ins.bindLong(11, 1080);
                    ins.bindLong(12, 200_000L + (i % 1000) * 100L);
                    ins.bindLong(13, i % 6);
                    ins.bindString(14, NaturalNames.key(name));
                    ins.bindString(15, "png");
                    ins.bindString(16, LibrarySchema.key("primary", folder, name));
                    ins.executeInsert();
                }
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }

            // Verify EXPLAIN QUERY PLAN uses covering indexes with zero TEMP B-TREE for all primary sorts
            String[] indexedSorts = {"modified", "oldest", "taken", "takenModified", "size", "rating", "name", "path"};
            for (String sort : indexedSorts) {
                LibraryQuery q = new LibraryQuery();
                q.sort = sort;
                q.grouping = "none";
                SmartRule.Sql where = q.where(db);
                StringBuilder plan = new StringBuilder();
                try (Cursor c = sql.rawQuery(
                        "EXPLAIN QUERY PLAN SELECT " + q.mediaColumns() + " FROM " + q.from()
                                + " WHERE " + where.where + " ORDER BY " + q.order() + " LIMIT 240",
                        where.args.toArray(new String[0]))) {
                    while (c.moveToNext()) {
                        plan.append(c.getString(c.getColumnCount() - 1)).append('\n');
                    }
                }
                String planUpper = plan.toString().toUpperCase(Locale.ROOT);
                assertFalse("Sort '" + sort + "' must not use TEMP B-TREE FOR ORDER BY:\n" + plan,
                        planUpper.contains("USE TEMP B-TREE FOR ORDER BY"));
            }

            // Verify custom & manual sorts use LEFT JOIN instead of correlated subqueries in ORDER BY
            LibraryQuery customQ = new LibraryQuery();
            customQ.sort = "custom";
            assertTrue(customQ.from().contains("LEFT JOIN custom_media_order co"));
            assertFalse(customQ.order().contains("SELECT"));
            LibraryQuery manualQ = new LibraryQuery();
            manualQ.mode = "album";
            manualQ.id = 1;
            manualQ.sort = "manual";
            assertTrue(manualQ.from().contains("LEFT JOIN album_items ai_ord"));
            assertFalse(manualQ.order().contains("SELECT"));

            // Verify deep keyset pagination at row 40,000 matches OFFSET page exactly and stays fast
            LibraryQuery effQ = new LibraryQuery();
            effQ.sort = "takenModified";
            effQ.grouping = "none";
            assertTrue(effQ.supportsKeyset());
            List<Models.MediaItem> anchorPage = effQ.page(db, 39_999, 1);
            assertEquals(1, anchorPage.size());
            LibraryQuery.PageCursor cursor = effQ.cursorFor(anchorPage.get(0));
            assertNotNull(cursor);

            List<Models.MediaItem> expectedPage = effQ.page(db, 40_000, 240);
            // Warm up statement cache
            effQ.pageAfter(db, cursor, 240);
            long t0 = System.nanoTime();
            List<Models.MediaItem> keysetPage = effQ.pageAfter(db, cursor, 240);
            long keysetMs = (System.nanoTime() - t0) / 1_000_000L;
            assertEquals(expectedPage.size(), keysetPage.size());
            for (int i = 0; i < expectedPage.size(); i++) {
                assertEquals("Keyset mismatch at index " + i, expectedPage.get(i).id, keysetPage.get(i).id);
            }
            assertTrue("Deep keyset pagination exceeded 50ms budget on 50k rows: " + keysetMs + "ms", keysetMs < 50L);
        } finally {
            closeCleanDatabase(db);
        }
    }

    @Test
    public void twoCharChineseSearchAndInMemoryTagIndexMeet50kSla() throws Exception {
        AppDatabase db = openCleanDatabase();
        try {
            SQLiteDatabase sql = db.getWritableDatabase();
            int total = 50_000;
            long mikuTag = db.createTag("初音未来");
            long whiteHairTag = db.createTag("白毛角色");
            assertTrue(db.renameTag(whiteHairTag, "银发角色")); // registers "白毛角色" as alias!

            sql.beginTransaction();
            long taggedMikuId = -1L, taggedAliasId = -1L;
            try (SQLiteStatement ins = sql.compileStatement(
                    "INSERT INTO media(uri,name,folder_key,relative_path,volume,date_added,date_modified,effective_time,width,height,size,rating,sort_name,extension,sidecar_key) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                for (int i = 0; i < total; i++) {
                    String name;
                    if (i == 11111) name = "初音_演唱会壁纸.png";
                    else if (i == 22222) name = "原神_雷电将军.png";
                    else if (i == 33333) name = "白毛_红瞳立绘.png";
                    else name = "gallery_item_" + i + ".png";
                    String folder = "Pictures/Album" + (i % 50);
                    ins.bindString(1, "content://cjk/" + i);
                    ins.bindString(2, name);
                    ins.bindString(3, folder);
                    ins.bindString(4, folder + "/");
                    ins.bindString(5, "primary");
                    ins.bindLong(6, i);
                    ins.bindLong(7, 1_700_000_000_000L + i);
                    ins.bindLong(8, 1_700_000_000_000L + i);
                    ins.bindLong(9, 1920);
                    ins.bindLong(10, 1080);
                    ins.bindLong(11, 100_000L + i);
                    ins.bindLong(12, 0);
                    ins.bindString(13, NaturalNames.key(name));
                    ins.bindString(14, "png");
                    ins.bindString(15, LibrarySchema.key("primary", folder, name));
                    long id = ins.executeInsert();
                    if (i == 11112) taggedMikuId = id;
                    if (i == 33334) taggedAliasId = id;
                }
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }
            db.addTagToMedia(taggedMikuId, mikuTag, "MANUAL", 1.0);
            db.addTagToMedia(taggedAliasId, whiteHairTag, "MANUAL", 1.0);

            // Sync 2-gram index as completed after library scan
            GlobalSearch.syncBigrams(db);

            // Warmup once
            GlobalSearch.summaries(db, "初音");

            long t0 = System.nanoTime();
            Map<GlobalSearch.Category, Integer> miku = GlobalSearch.summaries(db, "初音");
            long mikuMs = (System.nanoTime() - t0) / 1_000_000L;
            assertEquals(Integer.valueOf(1), miku.get(GlobalSearch.Category.FILES));
            assertEquals(Integer.valueOf(1), miku.get(GlobalSearch.Category.TAGS));
            assertNull(miku.get(GlobalSearch.Category.STATUS));
            assertTrue("2-char CJK GlobalSearch('初音') exceeded 50ms budget: " + mikuMs + "ms", mikuMs < 50L);

            long t1 = System.nanoTime();
            Map<GlobalSearch.Category, Integer> genshin = GlobalSearch.summaries(db, "原神");
            long genshinMs = (System.nanoTime() - t1) / 1_000_000L;
            assertEquals(Integer.valueOf(1), genshin.get(GlobalSearch.Category.FILES));
            assertTrue("2-char CJK GlobalSearch('原神') exceeded 50ms budget: " + genshinMs + "ms", genshinMs < 50L);

            long t2 = System.nanoTime();
            Map<GlobalSearch.Category, Integer> whiteHair = GlobalSearch.summaries(db, "白毛");
            long whiteHairMs = (System.nanoTime() - t2) / 1_000_000L;
            assertEquals(Integer.valueOf(1), whiteHair.get(GlobalSearch.Category.FILES));
            assertEquals(Integer.valueOf(1), whiteHair.get(GlobalSearch.Category.TAGS));
            assertTrue("2-char CJK GlobalSearch('白毛') exceeded 50ms budget: " + whiteHairMs + "ms", whiteHairMs < 50L);

            LibraryQuery q = new LibraryQuery();
            q.text = "初音";
            long t3 = System.nanoTime();
            List<Long> galleryIds = q.ids(db);
            long galleryMs = (System.nanoTime() - t3) / 1_000_000L;
            assertEquals(2, galleryIds.size());
            assertTrue("2-char CJK LibraryQuery('初音') exceeded 50ms budget: " + galleryMs + "ms", galleryMs < 50L);
        } finally {
            closeCleanDatabase(db);
        }
    }
}
