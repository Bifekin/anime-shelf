package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.util.EnumSet;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Automated commercial performance & schema SLA gate for 20k-100k+ media libraries.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class CommercialPerformanceGateTest {

    @Test
    public void databaseSchemaAndWalConfigurationMeetCommercialSla() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        java.lang.reflect.Field singleton = AppDatabase.class.getDeclaredField("INSTANCE");
        singleton.setAccessible(true);
        AppDatabase prev = (AppDatabase) singleton.get(null);
        if (prev != null) prev.close();
        singleton.set(null, null);
        c.deleteDatabase("anime_shelf.db");

        AppDatabase db = AppDatabase.get(c);
        SQLiteDatabase sql = db.getWritableDatabase();
        assertEquals(18, AppDatabase.DB_VERSION);

        String[] requiredIndexes = {
                "idx_media_live_modified",
                "idx_media_live_taken",
                "idx_media_live_size",
                "idx_media_live_rating",
                "idx_media_live_name",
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

        db.close();
    }
}
