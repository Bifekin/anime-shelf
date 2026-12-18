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
import java.io.File;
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
            assertEquals(AppDatabase.DB_VERSION, sql.getVersion());
            try (Cursor q = sql.rawQuery(
                    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='tag_stats_cache'", null)) {
                assertTrue("Missing tag_stats_cache table", q.moveToFirst());
            }
            try (Cursor q = sql.rawQuery(
                    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='folder_stats_cache'", null)) {
                assertTrue("Missing folder_stats_cache table", q.moveToFirst());
            }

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
                    "idx_media_folder_lookup",
                    "idx_media_live_folder",
                    "idx_media_live_folder_stats",
                    "idx_media_tags_tag_media",
                    "idx_media_live_tag_count"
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
        assertTrue(sanitized.contains("<storage>"));
        for (String name : new String[]{"Private","hero.png","Camera","img.jpg","secret.xmp",
                "01.webp","art.png","Desktop","a.png"}) assertFalse(name,sanitized.contains(name));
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

    @Test
    public void pagedGridSampledAnchorsAndKeysetSeekMeet50kScaleSla() throws Exception {
        AppDatabase db = openCleanDatabase();
        try {
            SQLiteDatabase sql = db.getWritableDatabase();
            int total = 50_000;
            sql.beginTransaction();
            try (SQLiteStatement ins = sql.compileStatement(
                    "INSERT INTO media(uri,name,path,folder_key,relative_path,volume,date_added,date_modified,date_taken,effective_time,width,height,size,rating,sort_name,extension,sidecar_key) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                for (int i = 0; i < total; i++) {
                    String num = String.format(Locale.ROOT, "%05d", i);
                    String name = "art_" + num + ".png";
                    String folder = "Pictures/Shelf" + (i % 50);
                    String path = "/storage/emulated/0/" + folder + "/" + name;
                    long ts = 1_700_000_000_000L + (long) i * 1000L;
                    ins.bindString(1, "content://paged50k/" + i);
                    ins.bindString(2, name);
                    ins.bindString(3, path);
                    ins.bindString(4, folder);
                    ins.bindString(5, folder + "/");
                    ins.bindString(6, "primary");
                    ins.bindLong(7, i);
                    ins.bindLong(8, ts);
                    ins.bindLong(9, ts);
                    ins.bindLong(10, ts);
                    ins.bindLong(11, 1920);
                    ins.bindLong(12, 1080);
                    ins.bindLong(13, 100_000L + (long) i * 10L);
                    ins.bindLong(14, i % 6);
                    ins.bindString(15, num);
                    ins.bindString(16, "png");
                    ins.bindString(17, LibrarySchema.key("primary", folder, name));
                    ins.executeInsert();
                }
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }

            int expectedAnchors = ((total - 1) >>> PagedGrid.ANCHOR_SHIFT) + 1;
            try (org.robolectric.android.controller.ActivityController<android.app.Activity> host =
                         org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup()) {
                android.app.Activity activity = host.get();
                com.animeshelf.app.grid.MediaRecyclerView grid = new com.animeshelf.app.grid.MediaRecyclerView(activity);
                MediaAdapter adapter = new MediaAdapter(activity);
                grid.setMediaAdapter(adapter);
                activity.setContentView(grid, new android.view.ViewGroup.LayoutParams(360, 720));
                host.visible();

                try (PagedGrid pager = new PagedGrid(activity, grid, adapter, count -> {})) {
                    // 1. Name sort: verify 256-stride sampled anchors instead of 50k String[]
                    LibraryQuery nameQ = new LibraryQuery();
                    nameQ.sort = "name";
                    nameQ.grouping = "none";
                    pager.load(nameQ);
                    pager.worker.submit(() -> {}).get(20, java.util.concurrent.TimeUnit.SECONDS);
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                    GalleryInteractionTest.layout(grid, 360, 720);

                    assertEquals(total, pager.total);
                    assertEquals(expectedAnchors, pager.anchorCountForTest());
                    assertEquals("art_00000.png", pager.label(0));
                    assertEquals("art_25600.png", pager.label(25_600));
                    assertEquals("art_25600.png", pager.label(25_700)); // sampled to 256-stride anchor
                    assertEquals("art_49999.png", pager.label(total - 1)); // exact tail anchor

                    // 10,000 rapid fast-scroll label lookups must be O(1) cached (< 25ms)
                    long scrubStart = System.nanoTime();
                    for (int k = 0; k < 10_000; k++) {
                        String lbl = pager.label((k * 5) % total);
                        assertFalse(lbl.isEmpty());
                    }
                    long scrubMs = (System.nanoTime() - scrubStart) / 1_000_000L;
                    assertTrue("10k fast-scroll sampled label lookups exceeded 25ms: " + scrubMs + "ms", scrubMs < 25L);

                    // Verify keyset seek SQL uses covering index (no TEMP B-TREE) & warm up seek path
                    pager.seek(20_000);
                    pager.worker.submit(() -> {}).get(20, java.util.concurrent.TimeUnit.SECONDS);
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

                    // Verify EXPLAIN QUERY PLAN for sampled-anchor keyset seek on 50k rows
                    LibraryQuery.PageCursor probeCursor = new LibraryQuery.PageCursor(0L, "41728", 41729L);
                    List<Models.MediaItem> directKeyset = nameQ.pageAfter(db, probeCursor, 240, 151);
                    assertEquals(240, directKeyset.size());
                    long keysetOnlyStart = System.nanoTime();
                    List<Models.MediaItem> timedKeyset = nameQ.pageAfter(db, probeCursor, 240, 151);
                    long keysetOnlyMs = (System.nanoTime() - keysetOnlyStart) / 1_000_000L;
                    assertEquals(240, timedKeyset.size());
                    assertTrue("Direct sampled-anchor keyset pageAfter at 42k exceeded 50ms: " + keysetOnlyMs + "ms", keysetOnlyMs < 50L);

                    // Deep keyset seek to position 42,000 (worker keyset read + UI window swap)
                    long seekStart = System.nanoTime();
                    pager.seek(42_000);
                    pager.worker.submit(() -> {}).get(20, java.util.concurrent.TimeUnit.SECONDS);
                    long workerMs = (System.nanoTime() - seekStart) / 1_000_000L;
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                    long seekMs = (System.nanoTime() - seekStart) / 1_000_000L;
                    GalleryInteractionTest.layout(grid, 360, 720);
                    assertEquals(42_000, pager.firstVisibleIndex(), 3);
                    assertTrue("Loaded window must stay bounded", adapter.getCount() <= 960);
                    assertTrue("Deep keyset seek worker read at 42k exceeded 100ms (worker=" + workerMs
                            + "ms, total=" + seekMs + "ms, keyset240=" + keysetOnlyMs + "ms)", workerMs < 100L);

                    // 2. Numeric keyset sort (takenModified DESC): verify sampled anchors + deep keyset seek
                    LibraryQuery effQ = new LibraryQuery();
                    effQ.sort = "takenModified";
                    effQ.grouping = "none";
                    pager.load(effQ);
                    pager.worker.submit(() -> {}).get(20, java.util.concurrent.TimeUnit.SECONDS);
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                    GalleryInteractionTest.layout(grid, 360, 720);
                    assertEquals(total, pager.total);
                    assertEquals(expectedAnchors, pager.anchorCountForTest());
                    assertTrue(pager.label(0).matches("\\d{4}/\\d{2}/\\d{2}"));
                    assertTrue(pager.label(total - 1).matches("\\d{4}/\\d{2}/\\d{2}"));

                    pager.seek(40_000);
                    pager.worker.submit(() -> {}).get(20, java.util.concurrent.TimeUnit.SECONDS);
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                    GalleryInteractionTest.layout(grid, 360, 720);
                    assertEquals(40_000, pager.firstVisibleIndex(), 3);

                    // 3. Path sort: verify only ~196 sampled paths hydrated instead of 50k full path strings
                    LibraryQuery pathQ = new LibraryQuery();
                    pathQ.sort = "path";
                    pathQ.grouping = "none";
                    pager.load(pathQ);
                    pager.worker.submit(() -> {}).get(20, java.util.concurrent.TimeUnit.SECONDS);
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                    assertEquals(total, pager.total);
                    assertEquals(expectedAnchors, pager.anchorCountForTest());
                    assertTrue(pager.label(0).startsWith("/storage/emulated/0/Pictures/"));
                    assertTrue(pager.label(total - 1).startsWith("/storage/emulated/0/Pictures/"));
                }
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            }
        } finally {
            closeCleanDatabase(db);
        }
    }

    @Test
    public void hundredThousandLibraryKeysetPagingAndSearchMeetCommercialSla() throws Exception {
        AppDatabase db = openCleanDatabase();
        try {
            SQLiteDatabase sql = db.getWritableDatabase();
            int total = 100_000;
            sql.beginTransaction();
            try (SQLiteStatement ins = sql.compileStatement(
                    "INSERT INTO media(uri,name,folder_key,relative_path,volume,date_added,date_modified,effective_time,width,height,size,rating,sort_name,extension,sidecar_key) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                for (int i = 0; i < total; i++) {
                    String name = (i == 88_888) ? "星空_100k纪念插画.png"
                            : String.format(Locale.ROOT, "shelf_%06d.png", i);
                    String folder = "Pictures/Mega" + (i % 100);
                    long ts = 1_700_000_000_000L + (long) i * 1000L;
                    ins.bindString(1, "content://mega100k/" + i);
                    ins.bindString(2, name);
                    ins.bindString(3, folder);
                    ins.bindString(4, folder + "/");
                    ins.bindString(5, "primary");
                    ins.bindLong(6, i);
                    ins.bindLong(7, ts);
                    ins.bindLong(8, ts);
                    ins.bindLong(9, 1920);
                    ins.bindLong(10, 1080);
                    ins.bindLong(11, 250_000L + i);
                    ins.bindLong(12, i % 6);
                    ins.bindString(13, NaturalNames.key(name));
                    ins.bindString(14, "png");
                    ins.bindString(15, LibrarySchema.key("primary", folder, name));
                    ins.executeInsert();
                }
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }

            GlobalSearch.syncBigrams(db);

            LibraryQuery q = new LibraryQuery();
            q.sort = "modified";
            q.grouping = "none";
            assertEquals(total, q.count(db));

            // Deep keyset seek at row 85,000 on 100k library
            List<Models.MediaItem> anchor = q.page(db, 84_999, 1);
            assertEquals(1, anchor.size());
            LibraryQuery.PageCursor cursor = q.cursorFor(anchor.get(0));
            assertNotNull(cursor);
            // Warm up prepared statement
            q.pageAfter(db, cursor, 240);
            long t0 = System.nanoTime();
            List<Models.MediaItem> page = q.pageAfter(db, cursor, 240);
            long keysetMs = (System.nanoTime() - t0) / 1_000_000L;
            assertEquals(240, page.size());
            assertTrue("100k deep keyset pageAfter exceeded 50ms budget: " + keysetMs + "ms", keysetMs < 50L);

            // 2-char CJK search on 100k library
            GlobalSearch.summaries(db, "星空"); // warm up
            long t1 = System.nanoTime();
            Map<GlobalSearch.Category, Integer> found = GlobalSearch.summaries(db, "星空");
            long searchMs = (System.nanoTime() - t1) / 1_000_000L;
            assertEquals(Integer.valueOf(1), found.get(GlobalSearch.Category.FILES));
            assertTrue("100k 2-char CJK search exceeded 80ms budget: " + searchMs + "ms", searchMs < 80L);
        } finally {
            closeCleanDatabase(db);
        }
    }

    @Test
    public void quickTagSheetWithThousandsOfTagsAndLargeLibraryMeetsCommercialSla() throws Exception {
        AppDatabase db = openCleanDatabase();
        Context ctx = RuntimeEnvironment.getApplication();
        ctx.getSharedPreferences("display", 0).edit()
                .putLong(ViewerTagSheet.PREF_SELECTED_GROUP, TagGroups.ALL)
                .commit();
        try {
            SQLiteDatabase sql = db.getWritableDatabase();
            int mediaCount = 20_000;
            int tagCount = 3_000;
            sql.beginTransaction();
            try (SQLiteStatement insMedia = sql.compileStatement(
                    "INSERT INTO media(uri,name,folder_key,relative_path,volume,date_added,date_modified,effective_time,width,height,size,rating,sort_name,extension,sidecar_key) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)");
                 SQLiteStatement insTag = sql.compileStatement(
                         "INSERT INTO tags(name,color,created_at) VALUES(?,?,?)");
                 SQLiteStatement insLink = sql.compileStatement(
                         "INSERT OR IGNORE INTO media_tags(media_id,tag_id,source,confidence,confirmed) VALUES(?,?,'MANUAL',1,1)")) {
                for (int i = 1; i <= mediaCount; i++) {
                    String name = String.format(Locale.ROOT, "art_%05d.png", i);
                    insMedia.bindString(1, "content://quicktag/" + i);
                    insMedia.bindString(2, name);
                    insMedia.bindString(3, "Pictures/QuickTag");
                    insMedia.bindString(4, "Pictures/QuickTag/");
                    insMedia.bindString(5, "primary");
                    insMedia.bindLong(6, i);
                    insMedia.bindLong(7, 1_700_000_000_000L + i * 1000L);
                    insMedia.bindLong(8, 1_700_000_000_000L + i * 1000L);
                    insMedia.bindLong(9, 1920);
                    insMedia.bindLong(10, 1080);
                    insMedia.bindLong(11, 200_000L);
                    insMedia.bindLong(12, 0);
                    insMedia.bindString(13, NaturalNames.key(name));
                    insMedia.bindString(14, "png");
                    insMedia.bindString(15, LibrarySchema.key("primary", "Pictures/QuickTag", name));
                    insMedia.executeInsert();
                }
                for (int t = 1; t <= tagCount; t++) {
                    insTag.bindString(1, String.format(Locale.ROOT, "标签_%04d", t));
                    insTag.bindString(2, "#5EAFE8");
                    insTag.bindLong(3, t);
                    insTag.executeInsert();
                }
                // 40,000 media_tags rows so COUNT(*) subqueries would be expensive
                for (int m = 1; m <= 10_000; m++) {
                    for (int k = 0; k < 4; k++) {
                        long tid = ((m * 7L + k * 13L) % tagCount) + 1;
                        insLink.bindLong(1, m);
                        insLink.bindLong(2, tid);
                        insLink.executeInsert();
                    }
                }
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }
            TagSearchIndex.bumpRevision(sql);
            TagCatalogCache.invalidate();

            TagGroups groups = new TagGroups(db);
            List<Long> subset = new ArrayList<>();
            for (long i = 1; i <= 50; i++) subset.add(i);
            long gId = groups.saveDefinition(0, "常用特征", subset, 10, 10);
            for (long i = 51; i <= 80; i++) {
                TagGroups.recordUse(db, i, 1_700_000_000_000L + i);
            }

            // 1. TagCatalogCache cold load + warm hit SLA
            long tCold0 = System.nanoTime();
            TagCatalogCache.Snapshot snap = TagCatalogCache.snapshot(db);
            long coldCatalogMs = (System.nanoTime() - tCold0) / 1_000_000L;
            assertEquals(tagCount, snap.allTags.size());
            assertTrue("Cold TagCatalogCache snapshot for 3,000 tags exceeded 200ms: " + coldCatalogMs + "ms",
                    coldCatalogMs < 200L);

            long tWarm0 = System.nanoTime();
            TagCatalogCache.Snapshot snapHit = TagCatalogCache.snapshot(db);
            long warmCatalogMs = (System.nanoTime() - tWarm0) / 1_000_000L;
            assertSame(snap, snapHit);
            assertTrue("Warm TagCatalogCache hit exceeded 5ms: " + warmCatalogMs + "ms", warmCatalogMs < 5L);

            // Dynamic shortcut group query with LIMIT
            long tDyn0 = System.nanoTime();
            List<Models.Tag> dynTags = groups.tagsLite(gId);
            long dynMs = (System.nanoTime() - tDyn0) / 1_000_000L;
            assertEquals(60, dynTags.size());
            assertTrue("Dynamic shortcut tagsLite exceeded 30ms: " + dynMs + "ms", dynMs < 30L);

            // 2. ViewerTagSheet with 3,000 tags: virtualized RecyclerView, fast open, fast reopen, fast tap
            try (org.robolectric.android.controller.ActivityController<ViewerActivity> host =
                         org.robolectric.Robolectric.buildActivity(
                                 ViewerActivity.class,
                                 new android.content.Intent(ctx, ViewerActivity.class)
                                         .putExtra("ids", new long[]{1L, 2L, 3L})).setup()) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                ViewerActivity viewer = host.get();

                long openStart = System.nanoTime();
                viewer.openQuickTagSheet();
                long openMainThreadMs = (System.nanoTime() - openStart) / 1_000_000L;
                viewer.tagSheetForTest().awaitPendingWorkForTest();
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

                // First open includes Robolectric first-time RecyclerView/Switch classloading; still must stay bounded
                assertTrue("ViewerTagSheet cold main-thread open for 3,000 tags exceeded 400ms: " + openMainThreadMs + "ms",
                        openMainThreadMs < 400L);
                androidx.recyclerview.widget.RecyclerView rv = viewer.tagSheetForTest().chipRecyclerViewForTest();
                assertNotNull(rv);
                assertTrue("All 3,000 tags should pack into hundreds of rows", viewer.tagSheetForTest().rowCountForTest() > 100);
                assertTrue("Virtualized RecyclerView must only instantiate visible rows, not 3,000 views: " + rv.getChildCount(),
                        rv.getChildCount() > 0 && rv.getChildCount() <= 40);

                // Tap a chip: optimistic instant UI + async single-transaction commit
                android.view.View firstRow = rv.getChildAt(0);
                assertTrue(firstRow instanceof android.view.ViewGroup);
                android.widget.TextView firstChip = (android.widget.TextView) ((android.view.ViewGroup) firstRow).getChildAt(0);
                long tappedTagId = (Long) firstChip.getTag();
                boolean initiallySelected = firstChip.isSelected();

                long tapStart = System.nanoTime();
                firstChip.performClick();
                long tapMainThreadMs = (System.nanoTime() - tapStart) / 1_000_000L;
                assertEquals(!initiallySelected, firstChip.isSelected());
                assertTrue("Quick-tag tap main-thread latency exceeded 20ms: " + tapMainThreadMs + "ms",
                        tapMainThreadMs < 20L);
                viewer.tagSheetForTest().awaitPendingWorkForTest();
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                assertEquals(!initiallySelected, db.getTagIdsForMedia(1L).contains(tappedTagId));

                // Diff-only bindMedia swipe across images must stay O(changed)
                Models.MediaItem img2 = db.getMedia(2L);
                long bindStart = System.nanoTime();
                viewer.tagSheetForTest().bindMedia(img2, 1, 3);
                long bindMs = (System.nanoTime() - bindStart) / 1_000_000L;
                assertTrue("Diff-only bindMedia exceeded 15ms: " + bindMs + "ms", bindMs < 15L);

                // Dismiss and reopen: must reuse exact same overlay View tree and be near-instant
                android.view.View firstOverlay = viewer.tagSheetForTest().overlayForTest();
                viewer.tagSheetForTest().dismiss(false);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                assertNull(viewer.findViewById(R.id.tagSheetOverlay));

                long reopenStart = System.nanoTime();
                viewer.openQuickTagSheet();
                long reopenMs = (System.nanoTime() - reopenStart) / 1_000_000L;
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                assertSame("Reopening must reuse cached view hierarchy",
                        firstOverlay, viewer.tagSheetForTest().overlayForTest());
                System.out.println("QUICK103 catalog/open/tap/bind/reopen ms " + coldCatalogMs + "/"
                        + openMainThreadMs + "/" + tapMainThreadMs + "/" + bindMs + "/" + reopenMs);
                assertTrue("Warm reopen with 3,000 tags exceeded 25ms: " + reopenMs + "ms", reopenMs < 25L);
            }
        } finally {
            closeCleanDatabase(db);
        }
    }

    @Test
    public void hundredSmartAlbumsOnLargeLibraryMeetCommercialSla() throws Exception {
        AppDatabase db = openCleanDatabase();
        try {
            SQLiteDatabase sql = db.getWritableDatabase();
            int mediaCount = 50_000;
            int tagCount = 2_000;
            String[] exts = {"png", "jpg", "webp", "gif"};
            sql.beginTransaction();
            try (SQLiteStatement insMedia = sql.compileStatement(
                    "INSERT INTO media(uri,name,folder_key,relative_path,volume,date_added,date_modified,effective_time,width,height,size,rating,sort_name,extension,sidecar_key) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)");
                 SQLiteStatement insTag = sql.compileStatement(
                         "INSERT INTO tags(name,color,created_at) VALUES(?,?,?)");
                 SQLiteStatement insLink = sql.compileStatement(
                         "INSERT OR IGNORE INTO media_tags(media_id,tag_id,source,confidence,confirmed) VALUES(?,?,'MANUAL',1,1)")) {
                long nowMs = System.currentTimeMillis();
                for (int i = 1; i <= mediaCount; i++) {
                    String ext = exts[i % exts.length];
                    String name = String.format(Locale.ROOT, "item_%05d.%s", i, ext);
                    String folder = "Pictures/Series" + (i % 50) + "/Sub" + (i % 5);
                    long mod = nowMs - (long) (i % 60) * 86_400_000L + i;
                    insMedia.bindString(1, "content://smart50k/" + i);
                    insMedia.bindString(2, name);
                    insMedia.bindString(3, folder);
                    insMedia.bindString(4, folder + "/");
                    insMedia.bindString(5, "primary");
                    insMedia.bindLong(6, i);
                    insMedia.bindLong(7, mod);
                    insMedia.bindLong(8, mod);
                    insMedia.bindLong(9, 1920);
                    insMedia.bindLong(10, 1080);
                    insMedia.bindLong(11, 200_000L + i);
                    insMedia.bindLong(12, i % 6);
                    insMedia.bindString(13, NaturalNames.key(name));
                    insMedia.bindString(14, ext);
                    insMedia.bindString(15, LibrarySchema.key("primary", folder, name));
                    insMedia.executeInsert();
                }
                for (int t = 1; t <= tagCount; t++) {
                    insTag.bindString(1, String.format(Locale.ROOT, "角色标签_%04d", t));
                    insTag.bindString(2, "#5EAFE8");
                    insTag.bindLong(3, t);
                    insTag.executeInsert();
                }
                // 100,000 media_tags across first 40,000 media (leaving 10,000 untagged)
                for (int m = 1; m <= 40_000; m++) {
                    long t1 = (m % tagCount) + 1;
                    long t2 = ((m * 3L + 7L) % tagCount) + 1;
                    long t3 = ((m * 11L + 19L) % tagCount) + 1;
                    insLink.bindLong(1, m);
                    insLink.bindLong(2, t1);
                    insLink.executeInsert();
                    insLink.bindLong(1, m);
                    insLink.bindLong(2, t2);
                    insLink.executeInsert();
                    if (m <= 20_000) {
                        insLink.bindLong(1, m);
                        insLink.bindLong(2, t3);
                        insLink.executeInsert();
                    }
                }
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }
            db.optimizePlanner();

            // Create 100 diverse smart albums
            for (int i = 0; i < 100; i++) {
                SmartRule rule = new SmartRule();
                switch (i % 7) {
                    case 0:
                        rule.conditions.add(new SmartRule.Condition("rating", "gte", String.valueOf(3 + (i % 3))));
                        break;
                    case 1:
                        rule.conditions.add(new SmartRule.Condition("tagCount", "eq", "0"));
                        break;
                    case 2:
                        rule.conditions.add(new SmartRule.Condition("nestedFolder", "in",
                                SmartValues.folders(Collections.singletonList("primary|Pictures/Series" + (i % 50)), true)));
                        break;
                    case 3:
                        rule.conditions.add(new SmartRule.Condition("extension", "in", "[\"png\",\"webp\"]"));
                        break;
                    case 4:
                        rule.conditions.add(new SmartRule.Condition("tag", "anyTags",
                                SmartTagRules.value(java.util.Arrays.asList((long) ((i % 100) + 1), (long) (((i + 10) % 100) + 1)))));
                        break;
                    case 5:
                        rule.conditions.add(new SmartRule.Condition("tag", "allTags",
                                SmartTagRules.value(java.util.Arrays.asList((long) ((i % 50) + 1), (long) (((i * 3 + 7) % 50) + 1)))));
                        break;
                    default:
                        rule.conditions.add(new SmartRule.Condition("dateModified", "lastDays", "7"));
                        break;
                }
                db.createAlbum("智能相册_" + i, null, true, rule.toJson());
            }

            // 1. Cold Phase 1: getAlbumDefinitions(true) must never execute smart rules
            long tDef0 = System.nanoTime();
            List<Models.Album> defs = db.getAlbumDefinitions(true);
            long coldDefMs = (System.nanoTime() - tDef0) / 1_000_000L;
            assertEquals(100, defs.size());
            for (Models.Album a : defs) {
                assertTrue("Cold smart album should be marked stale before refresh", a.statsStale);
            }
            assertTrue("Cold getAlbumDefinitions(true) for 100 smart albums exceeded 150ms: " + coldDefMs + "ms",
                    coldDefMs < 150L);

            // 2. Phase 2: concurrent refresh of first 12 smart albums via albumReadWorker
            Map<Long, Models.Album> defMap = AlbumRepository.buildDefinitionMap(db);
            long tFirst12Start = System.nanoTime();
            List<java.util.concurrent.Future<AlbumRepository.RefreshResult>> futures = new ArrayList<>(12);
            for (int i = 0; i < 12; i++) {
                Models.Album album = defs.get(i);
                futures.add(TaskUi.albumReadWorker.submit(() ->
                        AlbumRepository.refreshSmartAlbum(db, album, defMap)));
            }
            for (int i = 0; i < futures.size(); i++) {
                AlbumRepository.RefreshResult res = futures.get(i).get(15, java.util.concurrent.TimeUnit.SECONDS);
                assertTrue("Combined smart album refresh must compute cover flag", res.coverComputed);
            }
            long first12Ms = (System.nanoTime() - tFirst12Start) / 1_000_000L;
            assertTrue("First 12 smart albums concurrent refresh on 50k library exceeded 1500ms: " + first12Ms + "ms",
                    first12Ms < 1500L);

            // 3. Warm cache for all 100 smart albums, then verify warm getAlbums() SLA
            List<Models.Album> warmed = db.getAlbums();
            assertEquals(100, warmed.size());
            long tWarm0 = System.nanoTime();
            List<Models.Album> warmRead = db.getAlbums();
            long warmMs = (System.nanoTime() - tWarm0) / 1_000_000L;
            assertEquals(100, warmRead.size());
            for (Models.Album a : warmRead) {
                assertFalse("Warm smart album must not be stale", a.statsStale);
            }
            assertTrue("Warm getAlbums() for 100 smart albums exceeded 100ms: " + warmMs + "ms", warmMs < 100L);

            // 4. EXPLAIN QUERY PLAN checks for index usage
            assertExplainUsesIndex(sql,
                    "SELECT COUNT(*) FROM media m WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.tag_count=0",
                    null, "idx_media_live_tag_count");
            SmartRule folderRule = new SmartRule();
            folderRule.conditions.add(new SmartRule.Condition("nestedFolder", "in",
                    SmartValues.folders(Collections.singletonList("primary|Pictures/Series1"), true)));
            SmartRule.Sql folderSql = folderRule.toLibrarySql();
            assertFalse("Folder rule must use range query instead of instr()", folderSql.where.contains("instr("));
            assertExplainUsesIndex(sql,
                    "SELECT COUNT(*) FROM media m WHERE " + folderSql.where,
                    folderSql.args.toArray(new String[0]), "idx_media_live_folder");
            SmartRule extRule = new SmartRule();
            extRule.conditions.add(new SmartRule.Condition("extension", "in", "[\"png\",\"webp\"]"));
            SmartRule.Sql extSql = extRule.toLibrarySql();
            assertFalse("Extension IN rule must not wrap column in LOWER()", extSql.where.contains("LOWER("));
            assertExplainUsesIndex(sql,
                    "SELECT COUNT(*) FROM media m WHERE " + extSql.where,
                    extSql.args.toArray(new String[0]), "idx_media_live_ext");
            SmartRule anyTagRule = new SmartRule();
            anyTagRule.conditions.add(new SmartRule.Condition("tag", "anyTags",
                    SmartTagRules.value(java.util.Arrays.asList(1L, 2L, 3L))));
            SmartRule.Sql anyTagSql = anyTagRule.toLibrarySql();
            assertExplainUsesIndex(sql,
                    "SELECT COUNT(*) FROM media m WHERE " + anyTagSql.where,
                    anyTagSql.args.toArray(new String[0]), "idx_media_tags_tag_media");

            // 5. Dual-CTE TagCatalog.readCatalog() SLA on 2,000 tags + 100,000 media_tags
            long tCat0 = System.nanoTime();
            List<Models.Tag> tags = TagCatalog.readCatalog(db, TagGroups.ALL, false);
            long catMs = (System.nanoTime() - tCat0) / 1_000_000L;
            assertEquals(tagCount, tags.size());
            assertTrue("TagCatalog.readCatalog() for 2,000 tags / 100k links exceeded 500ms: " + catMs + "ms", catMs < 500L);
        } finally {
            closeCleanDatabase(db);
        }
    }

    @Test
    public void largeTagCatalogGroupAndRealtimeSearchMeetCommercialSla() throws Exception {
        AppDatabase db = openCleanDatabase();
        try {
            SQLiteDatabase sql = db.getWritableDatabase();
            final int mediaCount = 50_000;
            final int tagCount = 3_000;
            final int aliasCount = 1_500;
            final int groupCount = 30;
            final long targetGroupId = 1L;

            sql.beginTransaction();
            try {
                sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
                sql.execSQL("WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM seq WHERE i<" + mediaCount + ") "
                        + "INSERT INTO media(id,uri,name,sort_name,extension,folder_key,relative_path,volume,size,date_added,date_modified,date_taken,effective_time,rating,favorite,deleted,excluded,offline) "
                        + "SELECT i,'content://v5/'||i,'img_'||i||'.png',printf('img_%06d.png',i),'png',"
                        + "'Pictures/S'||(i%50),'Pictures/S'||(i%50)||'/','primary',"
                        + "100000+(i%50000),1700000000+i,1700000000+i,1700000000+i,1700000000+i,i%6,i%10=0,0,0,0 FROM seq");

                // 3,000 tags including exact/prefix/contains targets for "blue" / "blue_"
                sql.execSQL("WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM seq WHERE i<" + tagCount + ") "
                        + "INSERT INTO tags(id,name,color,created_at) "
                        + "SELECT i, CASE "
                        + "WHEN i=1 THEN 'mega_tag_1' "
                        + "WHEN i=2 THEN 'mega_tag_2' "
                        + "WHEN i=3 THEN 'mega_tag_3' "
                        + "WHEN i=100 THEN 'blue' "
                        + "WHEN i=101 THEN 'blue_hair' "
                        + "WHEN i=102 THEN 'blue_eyes' "
                        + "WHEN i=103 THEN 'dark_blue_sky' "
                        + "WHEN i=104 THEN 'sky_blue' "
                        + "ELSE printf('tag_%05d',i) END, '#5EAFE8', 1700000000+i FROM seq");

                // 1,500 aliases
                sql.execSQL("WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM seq WHERE i<" + aliasCount + ") "
                        + "INSERT INTO tag_aliases(alias,tag_id) "
                        + "SELECT CASE WHEN i=10 THEN 'blue_alias_exact' ELSE printf('alias_blue_%04d',i) END, "
                        + "((i*2)%3000)+1 FROM seq");

                // 30 tag groups, group 1 has 50 tags (ids 201..250)
                sql.execSQL("WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM seq WHERE i<" + groupCount + ") "
                        + "INSERT INTO tag_groups(id,name) SELECT i,printf('Group_%02d',i) FROM seq");
                sql.execSQL("WITH RECURSIVE seq(i) AS (VALUES(0) UNION ALL SELECT i+1 FROM seq WHERE i<49) "
                        + "INSERT INTO tag_group_items(group_id,tag_id) SELECT 1, 201+i FROM seq");
                sql.execSQL("WITH RECURSIVE seq(i) AS (VALUES(2) UNION ALL SELECT i+1 FROM seq WHERE i<" + groupCount + ") "
                        + "INSERT INTO tag_group_items(group_id,tag_id) SELECT i, 300+i FROM seq");

                // 3 mega-tags with 11,000 media each (= 33,000 links) + ~67,000 links across all 3,000 tags (~100k total)
                sql.execSQL("WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM seq WHERE i<11000) "
                        + "INSERT OR IGNORE INTO media_tags(media_id,tag_id) SELECT i*4, 1 FROM seq");
                sql.execSQL("WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM seq WHERE i<11000) "
                        + "INSERT OR IGNORE INTO media_tags(media_id,tag_id) SELECT i*4+1, 2 FROM seq");
                sql.execSQL("WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM seq WHERE i<11000) "
                        + "INSERT OR IGNORE INTO media_tags(media_id,tag_id) SELECT i*4+2, 3 FROM seq");
                sql.execSQL("WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM seq WHERE i<67000) "
                        + "INSERT OR IGNORE INTO media_tags(media_id,tag_id) "
                        + "SELECT ((i*7)%50000)+1, ((i-1)%2997)+4 FROM seq");

                sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
                TagSearchIndex.bumpRevision(sql);
                LibrarySchema.bumpLibraryRevision(sql);
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }
            TagCatalogCache.invalidate();
            TagSearchIndex.invalidate();

            // Pre-warm catalog snapshot & Robolectric classloading once (not part of cold group CTE test)
            TagCatalogCache.Snapshot tagSnap = TagCatalogCache.snapshot(db);
            TagCatalog.coverSortKey(db);
            TagColors.parse("#5EAFE8");

            // SLA 2: Cold cache switch to 50-tag group (CTE filter pushdown) < 20ms
            long tGroup0 = System.nanoTime();
            List<Models.Tag> groupTags = TagCatalog.readCatalog(db, targetGroupId, false);
            long groupMs = (System.nanoTime() - tGroup0) / 1_000_000L;
            System.out.println("TAG102 group="+groupMs+" ms");
            assertEquals(50, groupTags.size());
            assertTrue("Cold 50-tag group CTE pushdown exceeded 20ms: " + groupMs + "ms", groupMs < 20L);

            // Warm full 3,000-tag stats cache, then resolve first-screen 16 covers (including mega-tags 1,2,3)
            List<Models.Tag> coldAll = TagCatalog.readCatalog(db, TagGroups.ALL, false);
            assertEquals(tagCount, coldAll.size());

            List<Long> first16 = new ArrayList<>(16);
            first16.add(1L);
            first16.add(2L);
            first16.add(3L);
            for (long id = 4L; id <= 16L; id++) first16.add(id);

            // SLA 3: Batch resolve 16 visible tag covers (incl. 11,000-media mega-tags) < 150ms
            long tCover0 = System.nanoTime();
            Map<Long, String> covers = TagCatalog.resolveCoversBatch(db, first16);
            long coverMs = (System.nanoTime() - tCover0) / 1_000_000L;
            System.out.println("TAG102 covers16Ms="+coverMs);
            assertEquals(16, covers.size());
            assertEquals("content://v5/44000", covers.get(1L));
            assertEquals("content://v5/44001", covers.get(2L));
            assertEquals("content://v5/44002", covers.get(3L));
            assertTrue("Batch resolve 16 tag covers (with mega-tags) exceeded 150ms: " + coverMs + "ms",
                    coverMs < 150L);

            // Exercise the same fallback query used by resolveCoversBatch, including its visibility rules.
            String megaSql = TagCatalog.batchLatestCoverSql(first16.size(), false);
            StringBuilder megaPlan = new StringBuilder();
            String[] coverArgs = first16.stream().map(String::valueOf).toArray(String[]::new);
            try (Cursor c = sql.rawQuery("EXPLAIN QUERY PLAN " + megaSql, coverArgs)) {
                while (c.moveToNext()) megaPlan.append(c.getString(c.getColumnCount() - 1)).append('\n');
            }
            assertTrue("Latest cover should seek by tag and media id:\n" + megaPlan,
                    megaPlan.toString().contains("idx_media_tags_tag_media"));
            assertFalse("Mega-tag fast cover path must not use TEMP B-TREE:\n" + megaPlan,
                    megaPlan.toString().toUpperCase(Locale.ROOT).contains("TEMP B-TREE"));

            // SLA 1: Warm cache hit for all 3,000 tags (with counts & cached covers) < 40ms
            // Flush write-behind buffer first so SLA 1 genuinely measures SQLite tag_stats_cache read.
            TagCatalog.flushPendingCacheWrites();
            long tWarm0 = System.nanoTime();
            TagCatalog.CatalogResult warm = TagCatalog.readCatalogFast(db, TagGroups.ALL, false, tagSnap, false);
            long warmMs = (System.nanoTime() - tWarm0) / 1_000_000L;
            assertFalse("Warm cache read must not be stale", warm.stale);
            assertEquals(tagCount, warm.rows.size());
            assertTrue("Warm 3,000-tag catalog read exceeded 40ms: " + warmMs + "ms", warmMs < 40L);

            // SLA 4: 5 consecutive incremental prefix searches ("b"->"bl"->"blu"->"blue"->"blue_"), 0 SQL hot path, < 12ms each
            TagSearchIndex.Snapshot searchSnap = TagSearchIndex.snapshot(sql);
            assertSame("Zero-SQL peekIfValid must return resident snapshot", searchSnap, TagSearchIndex.peekIfValid(sql));
            String[] queries = {"b", "bl", "blu", "blue", "blue_"};
            TagSearchIndex.SearchResult prev = null;
            for (String q : queries) {
                long tSearch0 = System.nanoTime();
                TagSearchIndex.SearchResult res = TagSearchIndex.search(searchSnap, q, prev);
                long searchMs = (System.nanoTime() - tSearch0) / 1_000_000L;
                assertTrue("Incremental search '" + q + "' exceeded 12ms: " + searchMs + "ms", searchMs < 12L);
                assertTrue("Expected hits for '" + q + "'", res.size() > 0);
                if ("blue".equals(q)) {
                    assertEquals("Exact match 'blue' must have RANK_EXACT",
                            TagSearchIndex.RANK_EXACT, res.rankOf(100L));
                    assertEquals("Prefix match 'blue_hair' must have RANK_PREFIX",
                            TagSearchIndex.RANK_PREFIX, res.rankOf(101L));
                    assertEquals("Substring match 'dark_blue_sky' must have RANK_CONTAINS",
                            TagSearchIndex.RANK_CONTAINS, res.rankOf(103L));
                }
                prev = res;
            }

            // SLA 5: TagGroupEditor load 3,000 tags + single chip toggle < 20ms
            try (var host = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup()) {
                android.app.Activity activity = host.get();
                Ui.prepare(activity);
                long tLoad0 = System.nanoTime();
                TagGroupEditor.Data data = new TagGroupEditor.Data(db, targetGroupId);
                long loadMs = (System.nanoTime() - tLoad0) / 1_000_000L;
                assertEquals(tagCount, data.tags.size());
                assertEquals(50, data.selected.size());
                assertTrue("TagGroupEditor.Data load for 3,000 tags exceeded 20ms: " + loadMs + "ms", loadMs < 20L);

                TagGroupEditor editor = new TagGroupEditor(activity, targetGroupId, data, id -> {});
                long tToggle0 = System.nanoTime();
                editor.toggleChip(100L);
                long toggleMs = (System.nanoTime() - tToggle0) / 1_000_000L;
                assertTrue(editor.selected.contains(100L));
                assertTrue("TagGroupEditor single chip toggle exceeded 20ms: " + toggleMs + "ms", toggleMs < 20L);
            }
        } finally {
            closeCleanDatabase(db);
        }
    }

    @Test
    public void largeFolderTreeAndNestedBrowsingMeetCommercialSla() throws Exception {
        AppDatabase db = openCleanDatabase();
        Context ctx = RuntimeEnvironment.getApplication();
        try {
            SQLiteDatabase sql = db.getWritableDatabase();
            final int mediaCount = 50_000;
            final int totalFolders = 1_500;
            final String[] folderKeys = new String[totalFolders];
            // 80 direct child folders under Pictures/Hub (pure container parent)
            for (int i = 0; i < 80; i++) {
                folderKeys[i] = String.format(Locale.ROOT, "Pictures/Hub/Sub_%02d", i);
            }
            // Remaining 1,420 folders across depth 3-5 with Chinese/English mix and pure container parents
            String[] themes = {"插画", "壁纸", "漫画", "设定集", "同人", "角色", "风景", "草稿", "Pixiv", "Sketch"};
            for (int i = 80; i < totalFolders; i++) {
                int idx = i - 80;
                String theme = themes[idx % themes.length];
                int group = idx / 40;
                if (idx % 3 == 0) {
                    folderKeys[i] = String.format(Locale.ROOT, "Pictures/%s/系列_%02d/章节_%02d/子集_%04d",
                            theme, group, idx % 10, idx);
                } else {
                    folderKeys[i] = String.format(Locale.ROOT, "Pictures/%s/分组_%02d/目录_%04d",
                            theme, group, idx);
                }
            }

            sql.beginTransaction();
            try (SQLiteStatement ins = sql.compileStatement(
                    "INSERT INTO media(uri,name,folder_key,relative_path,volume,date_added,date_modified,date_taken,effective_time,width,height,size,rating,sort_name,extension,sidecar_key) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
                for (int i = 0; i < mediaCount; i++) {
                    String folderKey = folderKeys[i % totalFolders];
                    String name = String.format(Locale.ROOT, "f_%05d.png", i);
                    long ts = 1_700_000_000_000L + (long) i * 1000L;
                    ins.bindString(1, "content://v6/" + i);
                    ins.bindString(2, name);
                    ins.bindString(3, folderKey);
                    ins.bindString(4, folderKey + "/");
                    ins.bindString(5, "primary");
                    ins.bindLong(6, i);
                    ins.bindLong(7, ts);
                    ins.bindLong(8, ts);
                    ins.bindLong(9, ts);
                    ins.bindLong(10, 1920);
                    ins.bindLong(11, 1080);
                    ins.bindLong(12, 120_000L + i);
                    ins.bindLong(13, i % 6);
                    ins.bindString(14, name);
                    ins.bindString(15, "png");
                    ins.bindString(16, LibrarySchema.key("primary", folderKey, name));
                    ins.executeInsert();
                }
                sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
                LibrarySchema.bumpLibraryRevision(sql);
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }
            FolderStatsCache.invalidate();
            db.optimizePlanner();

            // Pre-warm Collator, DisplayOptions, and FolderStatsCache classloading once (not part of cold SQL SLA)
            CategoryCovers.folderSortKey(ctx, db);
            Models.FolderNode warmA = new Models.FolderNode();
            warmA.path = "primary|A";
            warmA.name = "测试A";
            Models.FolderNode warmB = new Models.FolderNode();
            warmB.path = "primary|B";
            warmB.name = "测试B";
            CategoryOrder.flatFolders(ctx, new ArrayList<>(java.util.Arrays.asList(warmA, warmB)));

            // SLA 2: Cold cache 1,500-folder tree definitions (incl. pure-parent inheritance) < 120ms
            long tCold0 = System.nanoTime();
            List<Models.FolderNode> coldRoots = db.getFolderTreeDefinitions();
            long coldMs = (System.nanoTime() - tCold0) / 1_000_000L;
            List<Models.FolderNode> flat = FolderBrowser.flat(coldRoots);
            assertEquals(totalFolders, flat.size());
            System.out.println("SCALE_FOLDERS coldMs="+coldMs);

            // SLA 3: Enter 80-child parent + batch resolve 16 visible child covers < 150ms
            long tEnter0 = System.nanoTime();
            List<Models.FolderNode> hubChildren = db.getChildFolderDefinitions("primary|Pictures/Hub");
            long childrenMs = (System.nanoTime() - tEnter0) / 1_000_000L;
            assertEquals(80, hubChildren.size());
            List<Models.FolderNode> first16 = hubChildren.subList(0, Math.min(16, hubChildren.size()));
            String sortKey = CategoryCovers.folderSortKey(ctx, db);
            Map<String, String> resolved16 = CategoryCovers.resolveFolderCoversBatch(ctx, db, first16, sortKey);
            long enterMs = (System.nanoTime() - tEnter0) / 1_000_000L;
            System.out.println("SCALE_FOLDERS childrenMs="+childrenMs+" resolveMs="+(enterMs-childrenMs));
            assertEquals(16, resolved16.size());
            for (Models.FolderNode child : first16) {
                assertNotNull("Expected cover for " + child.path, resolved16.get(child.path));
            }

            // SLA 1: Flush write-behind cache so we genuinely measure SQLite folder_stats_cache read (< 30ms)
            long flushStart=System.nanoTime();
            FolderStatsCache.flushPendingCacheWrites();
            long tWarm0 = System.nanoTime();
            FolderStatsCache.TreeResult warm = FolderStatsCache.readTree(ctx, db, false, true);
            List<Models.FolderNode> warmFlat = FolderBrowser.flat(warm.roots);
            long warmMs = (System.nanoTime() - tWarm0) / 1_000_000L;
            System.out.println("SCALE_FOLDERS flushMs="+(tWarm0-flushStart)/1_000_000L
                    +" coldThroughFlushMs="+(tWarm0-tCold0)/1_000_000L);
            assertTrue("Warm read must hit folder_stats_cache", warm.cacheHit);
            assertEquals(totalFolders, warmFlat.size());
            Models.FolderNode hubNode = warm.nodes.get("primary|Pictures/Hub");
            assertNotNull(hubNode);
            assertEquals(0, hubNode.directCount);
            assertTrue(hubNode.totalCount > 0);
            assertNotNull("Pure container parent must inherit cached child cover in post-order pass", hubNode.coverUri);

            // SLA 4: EXPLAIN QUERY PLAN for scoped folder cover lookup must use idx_media_folder_lookup
            LibraryQuery orderQ = new LibraryQuery();
            DisplayOptions.apply(ctx, orderQ);
            String windowSql = CategoryCovers.scopedBatchWindowSql(orderQ.order(), 16);
            assertTrue("Window batch cover SQL must pin idx_media_folder_lookup",
                    windowSql.contains("INDEXED BY idx_media_folder_lookup"));
            if (TagCatalog.supportsWindowFunctions(sql)) {
                String[] planArgs = new String[17];
                planArgs[0] = "primary";
                System.arraycopy(folderKeys, 0, planArgs, 1, 16);
                assertExplainUsesIndex(sql, windowSql, planArgs, "idx_media_folder_lookup");
            } else {
                String singleSql = CategoryCovers.scopedSingleFolderSql(orderQ.order());
                assertExplainUsesIndex(sql, singleSql, new String[]{"primary", folderKeys[0]}, "idx_media_folder_lookup");
            }

            // SLA 5: 1,500-folder realtime search + Chinese CollationKey sort < 15ms each
            FolderBrowser.searchFolders(warmFlat, "插画", false); // warm up
            long tSearch0 = System.nanoTime();
            List<Models.FolderNode> searchHits = FolderBrowser.searchFolders(warmFlat, "sub_0", false);
            long searchMs = (System.nanoTime() - tSearch0) / 1_000_000L;
            assertEquals(10, searchHits.size());

            ctx.getSharedPreferences("display", 0).edit()
                    .putString("folderSort", "name")
                    .putBoolean("folderAscending", true)
                    .commit();
            List<Models.FolderNode> toSort = new ArrayList<>(warmFlat);
            long tSort0 = System.nanoTime();
            CategoryOrder.flatFolders(ctx, toSort);
            long sortMs = (System.nanoTime() - tSort0) / 1_000_000L;
            assertEquals(totalFolders, toSort.size());
            System.out.println("SCALE_FOLDERS persistedMs="+warmMs+" coversMs="+enterMs+" searchMs="+searchMs+" sortMs="+sortMs);
            // Keep diagnostics after the first-read assertions. Separate aggregate SQL from the
            // in-memory path, which still constructs nodes, sorts and propagates covers.
            for (int i=0;i<5;i++) {
                long start=System.nanoTime();
                int count=0, folders=0;
                try (Cursor rows=sql.rawQuery(FolderStatsCache.directStatsSql(""),null)) {
                    while (rows.moveToNext()) {
                        count+=rows.getInt(2);
                        folders++;
                    }
                }
                long aggregate=System.nanoTime()-start;
                assertEquals(mediaCount,count);
                assertEquals(totalFolders,folders);
                start=System.nanoTime();
                var tree=FolderStatsCache.readTree(ctx,db,false,true);
                long rebuild=System.nanoTime()-start;
                assertTrue(tree.cacheHit);
                assertEquals(flat.size(),FolderBrowser.flat(tree.roots).size());
                System.out.println("SCALE_FOLDERS aggregateUs="+aggregate/1000+" nodesUs="+rebuild/1000);
            }
            String[] visibleUris=new String[16];
            for(int i=0;i<16;i++)visibleUris[i]=first16.get(i).coverUri;
            String legacy="SELECT m.uri FROM media m WHERE m.uri IN ("+BulkMetadataEdit.marks(16)+")"
                    +" AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0"
                    +com.animeshelf.app.hidden.HiddenSql.notPending("m");
            System.out.println("SCALE_FOLDERS previousPlan="+explainPlan(sql,legacy,visibleUris).replace('\n',' '));
            String coverPlan=explainPlan(sql,CategoryCovers.existingCoverSql(16),visibleUris);
            System.out.println("SCALE_FOLDERS coverPlan="+coverPlan.substring(Math.max(0,coverPlan.length()-210)).replace('\n',' '));
            assertTrue(coverPlan,coverPlan.contains("uri=?"));
            assertTrue("Cold 1,500-folder tree definitions exceeded 120ms: " + coldMs + "ms", coldMs < 120L);
            assertTrue("Enter 80-child parent + batch 16 covers exceeded 150ms: " + enterMs + "ms", enterMs < 150L);
            assertTrue("Warm 1,500-folder cache hit exceeded 30ms: " + warmMs + "ms", warmMs < 30L);
            assertTrue("1,500-folder realtime search exceeded 15ms: " + searchMs + "ms", searchMs < 15L);
            assertTrue("1,500-folder Chinese CollationKey sort exceeded 15ms: " + sortMs + "ms", sortMs < 15L);
        } finally {
            closeCleanDatabase(db);
        }
    }

    @Test
    public void bulkFileOperationsMeetCommercialThroughputSla() throws Exception {
        AppDatabase db = openCleanDatabase();
        Context ctx = RuntimeEnvironment.getApplication();
        java.lang.reflect.Field jobsField = FileJobs.class.getDeclaredField("instance");
        jobsField.setAccessible(true);
        FileJobs prevJobs = (FileJobs) jobsField.get(null);
        if (prevJobs != null) prevJobs.close();
        jobsField.set(null, null);
        ctx.deleteDatabase("file_tasks.db");
        if (ThumbnailLoader.INSTANCE != null) ThumbnailLoader.INSTANCE.workers.shutdownNow();
        ThumbnailLoader.INSTANCE = null;

        File root = new File(ctx.getFilesDir(), "v7-sla-" + java.util.UUID.randomUUID());
        File srcMove = new File(root, "src-move");
        File dstMove = new File(root, "dst-move");
        File srcCopy = new File(root, "src-copy");
        File dstCopy = new File(root, "dst-copy");
        assertTrue(srcMove.mkdirs() && dstMove.mkdirs() && srcCopy.mkdirs() && dstCopy.mkdirs());
        byte[] sampleBytes = new byte[16 * 1024];
        for (int i = 0; i < sampleBytes.length; i++) sampleBytes[i] = (byte) (i * 31 + 7);
        try {
            // 1) 500 same-volume atomic MOVE (merged 2-txn journal path)
            final int moveCount = 500;
            List<Models.MediaItem> moveItems = new ArrayList<>(moveCount);
            for (int i = 0; i < moveCount; i++) {
                String name = String.format(Locale.ROOT, "mv_%04d.png", i);
                File f = new File(srcMove, name);
                java.nio.file.Files.write(f.toPath(), sampleBytes);
                Models.MediaItem m = new Models.MediaItem();
                m.name = name;
                m.path = f.getAbsolutePath();
                m.uri = android.net.Uri.fromFile(f).toString();
                m.relativePath = "V7MoveSrc/";
                m.volume = "primary";
                m.mime = "image/png";
                m.size = f.length();
                m.dateModified = f.lastModified();
                m.id = db.upsertMedia(m);
                moveItems.add(db.getMedia(m.id));
            }
            int[] atomicMoveReads = {0};
            FileOperations atomicFiles = new FileOperations(ctx) {
                @Override boolean nativeMovesAvailable() { return true; }
                @Override LocalFileMove.Outcome moveLocalOutcome(File from, File to) throws java.io.IOException {
                    try {
                        java.nio.file.Files.move(from.toPath(), to.toPath());
                        return LocalFileMove.Outcome.MOVED;
                    }
                    catch (java.nio.file.FileAlreadyExistsException conflict) { throw new TargetConflict(to.getName()); }
                }
                @Override java.io.InputStream input(StorageAccess.Ref ref) throws Exception {
                    if (ref.file != null && ref.file.getName().endsWith(".png")) atomicMoveReads[0]++;
                    return super.input(ref);
                }
            };
            atomicFiles.setBulk(true);
            StorageAccess.Ref dstMoveRef = new StorageAccess.Ref(null, dstMove);
            long revBeforeMove = LibrarySchema.readLibraryRevision(db.getReadableDatabase());
            long journalGenBeforeMove = FileOperations.journalGeneration;
            long tMove0 = System.nanoTime();
            for (Models.MediaItem item : moveItems) {
                atomicFiles.transfer(item, dstMoveRef, item.name, true, false, null);
            }
            atomicFiles.flushMediaChanges();
            long moveMs = (System.nanoTime() - tMove0) / 1_000_000L;
            System.out.println("MOVE500 elapsedMs="+moveMs+" imageReads="+atomicMoveReads[0]
                    +" directories="+atomicFiles.directories.enumerations
                    +" journalWrites="+(FileOperations.journalGeneration-journalGenBeforeMove));
            assertEquals("Same-volume atomic MOVE must read 0 image bytes", 0, atomicMoveReads[0]);
            assertEquals("Directory listing must only enumerate source and destination once each",
                    2, atomicFiles.directories.enumerations);
            assertEquals("Merged same-volume MOVE must only perform 2 journal writes per file (STAGING + COMPLETE)",
                    moveCount * 2L, FileOperations.journalGeneration - journalGenBeforeMove);
            assertEquals(0, FileOperations.recoverableCount(ctx));
            assertTrue("library_rev must advance after MOVE",
                    LibrarySchema.readLibraryRevision(db.getReadableDatabase()) > revBeforeMove);

            // 2) 200 bulk COPY via FileJobs (fast bulk copy path: no fsync + no second SHA-256 re-read)
            final int copyCount = 200;
            List<Long> copyIds = new ArrayList<>(copyCount);
            long tagId = db.createTag("v7_copy_tag");
            for (int i = 0; i < copyCount; i++) {
                String name = String.format(Locale.ROOT, "cp_%04d.png", i);
                File f = new File(srcCopy, name);
                java.nio.file.Files.write(f.toPath(), sampleBytes);
                Models.MediaItem m = new Models.MediaItem();
                m.name = name;
                m.path = f.getAbsolutePath();
                m.uri = android.net.Uri.fromFile(f).toString();
                m.relativePath = "V7CopySrc/";
                m.volume = "primary";
                m.mime = "image/png";
                m.size = f.length();
                m.dateModified = f.lastModified();
                m.id = db.upsertMedia(m);
                db.addTagToMedia(m.id, tagId, "MANUAL", 1);
                copyIds.add(m.id);
            }
            FileJobs jobs = FileJobs.get(ctx);
            String copyTask = jobs.create("COPY", copyIds, new StorageAccess.Ref(null, dstCopy));
            long tCopy0 = System.nanoTime();
            jobs.run(copyTask, msg -> {});
            long copyMs = (System.nanoTime() - tCopy0) / 1_000_000L;
            FileJobs.Summary copySummary = jobs.summary(copyTask);
            assertNotNull(copySummary);
            assertEquals("COMPLETE", copySummary.status);
            assertEquals(copyCount, copySummary.done);
            assertEquals(0, copySummary.failed);
            assertEquals(0, FileOperations.recoverableCount(ctx));
            String[] leftoverParts = dstCopy.list((d, n) -> n.endsWith(".part"));
            assertNotNull(leftoverParts);
            assertEquals(0, leftoverParts.length);
            assertArrayEquals(sampleBytes, java.nio.file.Files.readAllBytes(new File(dstCopy, "cp_0000.png").toPath()));
            assertArrayEquals(sampleBytes, java.nio.file.Files.readAllBytes(new File(dstCopy, "cp_0199.png").toPath()));

            // 3) 500 bulk TRASH + 500 bulk PURGE (batched RUNNING + batched PURGING + deferred viewPositions flush)
            List<Long> purgeIds = new ArrayList<>(moveCount);
            android.content.SharedPreferences.Editor posEdit = ctx.getSharedPreferences("viewPositions", 0).edit();
            for (Models.MediaItem item : moveItems) {
                Models.MediaItem current = db.getMedia(item.id);
                purgeIds.add(current.id);
                posEdit.putFloat(current.uri + "@1z", 2.0f);
            }
            assertTrue(posEdit.commit());
            for (Models.MediaItem item : moveItems) {
                atomicFiles.trash(db.getMedia(item.id), null);
            }
            String purgeTask = jobs.create("PURGE", purgeIds, null);
            long journalGenBeforePurge = FileOperations.journalGeneration;
            long tPurge0 = System.nanoTime();
            jobs.run(purgeTask, msg -> {});
            long purgeMs = (System.nanoTime() - tPurge0) / 1_000_000L;
            FileJobs.Summary purgeSummary = jobs.summary(purgeTask);
            assertNotNull(purgeSummary);
            assertEquals("COMPLETE", purgeSummary.status);
            assertEquals(moveCount, purgeSummary.done);
            assertEquals(0, purgeSummary.failed);
            assertEquals(0, FileOperations.recoverableCount(ctx));
            // 500 items / 64 per page = 8 pages -> 8 batched PURGING writes + 8 batched complete writes = 16 (vs 508 before v7)
            long purgeJournalWrites = FileOperations.journalGeneration - journalGenBeforePurge;
            assertTrue("Batched bulk PURGE should coalesce journal writes per 64-item page (actual=" + purgeJournalWrites + ")",
                    purgeJournalWrites <= 20L);
            assertTrue("All 500 viewPositions entries must be cleaned after bulk PURGE",
                    ctx.getSharedPreferences("viewPositions", 0).getAll().isEmpty());
            // Report all independent timings even if the first operation misses its budget.
            System.out.println("V7_SLA move500Ms=" + moveMs + " copy200Ms=" + copyMs + " purge500Ms=" + purgeMs
                    + " purgeJournalWrites=" + purgeJournalWrites);
            assertTrue("500 same-volume atomic MOVEs exceeded 15000ms Robolectric SLA: " + moveMs + "ms", moveMs < 15_000L);
            assertTrue("200 bulk COPY via FileJobs exceeded 15000ms Robolectric SLA: " + copyMs + "ms", copyMs < 15_000L);
            assertTrue("500 bulk PURGE via FileJobs exceeded 15000ms Robolectric SLA: " + purgeMs + "ms", purgeMs < 15_000L);
        } finally {
            FileJobs currentJobs = (FileJobs) jobsField.get(null);
            if (currentJobs != null) currentJobs.close();
            jobsField.set(null, null);
            ctx.deleteDatabase("file_tasks.db");
            closeCleanDatabase(db);
        }
    }

    private static void assertExplainUsesIndex(SQLiteDatabase sql, String query, String[] args, String expectedIndex) {
        String text=explainPlan(sql,query,args);
        assertTrue("Expected index " + expectedIndex + " in query plan:\n" + text,
                text.contains(expectedIndex));
    }

    private static String explainPlan(SQLiteDatabase sql, String query, String[] args) {
        StringBuilder plan = new StringBuilder();
        try (Cursor c = sql.rawQuery("EXPLAIN QUERY PLAN " + query, args)) {
            while (c.moveToNext()) {
                plan.append(c.getString(c.getColumnCount() - 1)).append('\n');
            }
        }
        return plan.toString();
    }
}
