package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Opt in with OCR_INDEX_SCALE=1. This is an isolated index probe, not an inference benchmark. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class OcrIndexScaleTest {
    private final List<List<OcrSession.Line>> samples = new ArrayList<>();
    private final List<OcrIndex.Prepared> packed = new ArrayList<>();

    private void templates() {
        for (int i = 0; i < 100; i++) {
            List<OcrSession.Line> lines = i >= 50 ? List.of() : List.of(
                    OcrIndexTest.line(i < 20 ? "蓝天与星光" : "白昼与星光"),
                    OcrIndexTest.line("水印编号 00123456"),
                    OcrIndexTest.line("＠Ｍｉｏ＿" + (i < 10 ? "0" : "") + i),
                    OcrIndexTest.line("雨がやんだら、一緒に帰ろう"),
                    OcrIndexTest.line("100% abc-def/ghi"),
                    OcrIndexTest.line("风吹过那片遥远的山野"));
            samples.add(lines);
            packed.add(OcrIndex.prepare(lines,1280,960));
        }
    }

    /** Replicate prepared rows for a bounded fixture; do not time native SQL fixture construction as Java ingest. */
    private void fixture(SQLiteDatabase sql, int from, int end) {
        int repetitions = (end - from) / 100;
        String seq = "WITH RECURSIVE seq(n) AS (VALUES(0) UNION ALL SELECT n+1 FROM seq WHERE n+1<"
                + repetitions + ") ";
        for (int i = 0; i < 100; i++) {
            if (i % 5 == 0) sql.beginTransactionNonExclusive();
            try {
                int first = from + i + 1;
                var prepared = packed.get(i);
                sql.execSQL(seq + "INSERT INTO ocr_entry(media_id,source_key,stamp,japanese,low,empty)"
                        + " SELECT " + first + "+n*100,?,?,0,0,? FROM seq",
                        new Object[]{"k".repeat(44), "s".repeat(68), prepared.body().length == 0 ? 1 : 0});
                if (prepared.body().length > 0) {
                    sql.execSQL(seq + "INSERT INTO ocr_body(media_id,part,data) SELECT "
                            + first + "+n*100,0,? FROM seq", new Object[]{prepared.body()});
                    StringBuilder keys = new StringBuilder();
                    for (long key : prepared.keys()) {
                        if (keys.length() > 0) keys.append(" UNION ALL ");
                        keys.append("SELECT ").append(key).append(" AS term");
                    }
                    sql.execSQL(seq + "INSERT INTO ocr_posting(term,media_id) SELECT term,"
                            + first + "+n*100 FROM (" + keys + ") CROSS JOIN seq");
                }
                if (i % 5 == 4) sql.setTransactionSuccessful();
            } catch (RuntimeException | Error error) {
                if (i % 5 != 4) sql.endTransaction();
                throw error;
            } finally {
                if (i % 5 == 4) sql.endTransaction();
            }
        }
    }

    private void compare(OcrIndex index, int total, String term, String label) {
        // Independently enumerate every row in ID order using literal, folded substrings.
        boolean[] templateMatches = new boolean[100];
        String needle = OcrIndexText.query(term);
        for (int i = 0; i < 100; i++) {
            for (var line : samples.get(i)) {
                if (OcrIndexText.fold(line.text(), null).contains(needle)) templateMatches[i] = true;
            }
        }
        long[] expected = new long[total];
        int count = 0;
        for (int i=0; i<total; i++) if (templateMatches[i%100]) expected[count++] = i + 1;
        long[] actual = new long[total];
        long start = System.nanoTime();
        int[] hits = {0};
        index.search(term, new CancellationSignal(), e -> actual[hits[0]++] = e.id());
        long elapsed = System.nanoTime() - start;
        assertEquals(count, hits[0]);
        assertArrayEquals(expected, actual);
        System.out.println("OCR_INDEX count=" + total + " probe=" + label + " hits=" + count
                + " queryMs=" + elapsed/1_000_000 + " bytes=" + index.bytes());
    }

    @Test public void mixedLoadMatchesLineOracle() throws ReflectiveOperationException {
        var app = OcrIndexTest.cleanApp();
        try {
            templates();
            var index = OcrIndex.get(app);
            String flag = System.getenv("OCR_INDEX_SCALE");
            int[] sizes = "1".equals(flag) ? new int[]{10000,50000,100000} : new int[]{1000};
            int filled = 0;
            for (int size : sizes) {
                fixture(index.db(),filled,size);
                filled = size;
                try (var c=index.db().rawQuery("SELECT COUNT(*) FROM ocr_posting", null)) {
                    assertTrue(c.moveToFirst());
                    System.out.println("OCR_INDEX count=" + size + " postings=" + c.getLong(0));
                }
                compare(index,size,"蓝","common");
                compare(index,size,"@mio_03","rare");
                compare(index,size,"蓝天与星光水印","crossLine");
                compare(index,size,"00123456","half");
                compare(index,size,"不存在","absent");
            }
        } finally { OcrIndexTest.closeApp(app); }
    }
}
