package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

/** Only the result-ID bridge. No model, media files, OCR bodies or full library fixtures. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class OcrIdBridgeTest {
    private static final int COUNT = 100_000;

    private static long id(int n) {
        // Exercise padding, non-consecutive values, integer precision above 2^53 and Long.MAX_VALUE.
        return n < 4096 ? (1L << 32) + 103L * n
                : Long.MAX_VALUE - (COUNT - 1L - n) * 65537L;
    }

    @Test public void sixFigureSparseIdsRoundTripExactlyThroughTheMediaPrimaryKey() {
        try (var sql = SQLiteDatabase.create(null)) {
            sql.execSQL("CREATE TABLE media(id INTEGER PRIMARY KEY)");
            sql.execSQL("WITH RECURSIVE seq(n) AS (SELECT 0 UNION ALL SELECT n+1 FROM seq WHERE n<99999)"
                    + " INSERT INTO media(id) SELECT CASE WHEN n<4096 THEN 4294967296+103*n"
                    + " ELSE 9223372036854775807-65537*(99999-n) END FROM seq");
            // Every target has a non-member next to it. A range or float conversion must fail.
            sql.execSQL("INSERT INTO media(id) SELECT id-1 FROM media");
            FeatureSearch.Ids hits = new FeatureSearch.Ids();
            for (int i = COUNT-1; i >= 0; i--) {
                hits.add(id(i));
                if (i % 97 == 0) hits.add(id(i));
            }
            hits.add(Long.MAX_VALUE);
            long[] unique = hits.sorted();
            assertEquals(COUNT,unique.length);
            for (int i=0; i<COUNT; i++) assertEquals(id(i),unique[i]);

            var args = new ArrayList<String>();
            String rows = FeatureSearch.Ids.rows(unique, unique.length, args, 450);
            assertTrue(!args.isEmpty() && args.size() <= 450);
            String where = " FROM media m WHERE m.id IN (" + rows + ")";
            String[] values = args.toArray(new String[0]);
            try (var summary = sql.rawQuery("SELECT COUNT(*),MIN(m.id),MAX(m.id)" + where, values)) {
                assertTrue(summary.moveToFirst());
                assertEquals(COUNT, summary.getInt(0));
                assertEquals(id(0),summary.getLong(1));
                assertEquals(Long.MAX_VALUE,summary.getLong(2));
            }
            try (var result = sql.rawQuery("SELECT m.id" + where + " ORDER BY m.id DESC", values)) {
                int left = COUNT;
                while (result.moveToNext()) assertEquals(id(--left),result.getLong(0));
                assertEquals(0,left);
            }
            System.out.println("OCR_ID_BRIDGE unique=" + unique.length + " binds=" + values.length
                    + " sqlChars=" + rows.length() + " payloadChars="
                    + args.stream().mapToInt(String::length).sum());
        }
    }
}
