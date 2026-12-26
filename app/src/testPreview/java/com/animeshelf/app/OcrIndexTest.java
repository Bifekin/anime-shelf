package com.animeshelf.app;

import android.app.Application;
import android.graphics.RectF;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class OcrIndexTest {
    private Application app;
    private OcrIndex index;

    static Application cleanApp() throws ReflectiveOperationException {
        Application app = RuntimeEnvironment.getApplication();
        var instance = AppDatabase.class.getDeclaredField("INSTANCE");
        instance.setAccessible(true);
        instance.set(null, null);
        app.deleteDatabase("anime_shelf.db");
        OcrIndex.clearAll(app);
        return app;
    }
    @Before public void setup() throws ReflectiveOperationException {
        app = cleanApp();
        assertFalse(OcrIndex.exists(app));
        index = OcrIndex.get(app);
    }
    static void closeApp(Application app) {
        if (app == null) return;
        try { OcrIndex.clearAll(app); }
        finally { AppDatabase.get(app).close(); }
    }
    @After public void clear() { closeApp(app); }

    static Models.MediaItem item(long id) {
        Models.MediaItem image = new Models.MediaItem();
        image.id = id;
        image.mime = "image/png";
        image.path = "/fixture/" + id + ".png";
        image.name = id + ".png";
        image.uri = "file://" + image.path;
        image.size = 1024;
        image.dateModified = 2000;
        return image;
    }
    static OcrSession.Line line(String text) { return new OcrSession.Line(0, text, null); }
    private List<Long> search(String term) {
        var results = new ArrayList<Long>();
        index.search(term, new CancellationSignal(), e -> results.add(e.id()));
        return results;
    }
    private void put(long id, String... lines) {
        List<OcrSession.Line> list = new ArrayList<>();
        for (String text : lines) list.add(line(text));
        index.put(item(id), "stamp" + id, false, false, list);
    }

    @Test public void normalizationAndExactOffsetsNeverMutateTheOriginal() {
        String text = "𠀋ＡＢ　 \tＣ＿０１％";
        assertArrayEquals(new int[]{0,2}, OcrIndex.match(text,"𠀋"));
        assertArrayEquals(new int[]{2,8}, OcrIndex.match(text, "ab c"));
        assertArrayEquals(new int[]{8,12}, OcrIndex.match(text,"_01%"));
        assertNull(OcrIndex.match(text,"AB   C01"));
        assertNull(OcrIndex.match(text," "));
        String account = "@Ｍｉｏ_01　A. B/%";
        put(12, text, account, account);
        assertEquals(List.of(12L),search("  @MIO_01 "));
        assertEquals(List.of(12L),search("01 a.  b/%"));
        assertEquals(List.of(12L),search("％"));
        assertEquals(List.of(12L),search("𠀋A"));
        assertTrue(search("@Mio-01").isEmpty());
        assertTrue(search("@Mio_0l").isEmpty());
        assertTrue(search(" 　\t").isEmpty());
        assertEquals(account,index.lines(index.entry(12)).get(1).text());
    }

    @Test public void candidatePairsNeverJoinDifferentLinesOrRepeatedLetters() {
        put(5, "蓝天", "天空");
        put(4, "蓝天空", "蓝蓝");
        put(2, "蓝蓝蓝蓝", "雨がやんだら");
        put(10);
        assertEquals(List.of(2L,4L,5L),search("蓝"));
        assertEquals(List.of(4L),search("蓝天空"));
        assertEquals(List.of(2L),search("蓝蓝蓝"));
        assertEquals(List.of(2L),search("やんだ"));
        assertTrue(search("蓝雨").isEmpty());
        assertTrue(index.entry(10).empty());
        assertTrue(index.lines(index.entry(10)).isEmpty());
        assertEquals(3, index.entries(new long[]{2,5,10,200}).size());
    }

    @Test public void chunksCanSplitAMultibyteCodePointAndPhraseWithoutLosingTheLine() {
        String longLine = "x".repeat(32735) + "𠀋白髪の少女" + "光".repeat(20000);
        var box = new RectF(.1f,.3f,.71f,.86f);
        var packed = OcrIndex.prepare(List.of(new OcrSession.Line(3, longLine, box)), 1280, 600);
        index.putPrepared(item(5_000_000_000L), "stamp", true, true, packed);
        assertEquals(List.of(5_000_000_000L),search("x𠀋白髪の少女"));
        var row = index.entry(5_000_000_000L);
        assertTrue(row.low() && row.japanese());
        var output = index.lines(row).get(0);
        assertEquals(3, output.block());
        assertEquals(longLine, output.text());
        assertEquals(.71f, output.box().right, .00002f);
        assertThrows(IllegalArgumentException.class, () -> put(3,"字".repeat(100000)));
        assertNull(index.entry(3));
    }

    @Test public void transactionsAndConditionalDeletionPreserveLastCommittedVersion() {
        put(7,"a");
        var first = index.entry(7);
        var sql = index.db();
        sql.beginTransactionNonExclusive();
        try { put(7, "b"); } finally { sql.endTransaction(); }
        assertEquals(first, index.entry(7));
        assertEquals(List.of(7L),search("a"));
        assertTrue(search("b").isEmpty());
        put(7,"b");
        var second = index.entry(7);
        assertTrue(second.version()>first.version());
        assertFalse(index.remove(first));
        assertThrows(OcrIndex.Stale.class, () -> index.lines(first));
        assertTrue(search("a").isEmpty());
        assertTrue(index.remove(second));
        assertTrue(search("b").isEmpty());
        assertNull(index.entry(7));
    }

    @Test public void reindexUsesBodyAndDamagedBodyCannotAuthorizeAMatch() {
        put(11, "word");
        String previous = index.generation();
        index.db().execSQL("DELETE FROM ocr_posting");
        index.db().execSQL("UPDATE ocr_meta SET tokenizer=0");
        index.db().close();
        index = OcrIndex.get(app);
        assertEquals(previous, index.generation());
        assertEquals(List.of(11L), search("word"));
        index.db().execSQL("UPDATE ocr_body SET data=zeroblob(12)");
        assertThrows(OcrIndex.Corrupt.class, () -> search("word"));
        index.remove(11);
        assertNull(index.entry(11));
        try (var c = index.db().rawQuery("SELECT COUNT(*) FROM ocr_posting", null)) {
            assertTrue(c.moveToFirst());
            assertEquals(0, c.getInt(0));
        }
    }

    @Test public void clearAndLibraryRebuildRevokeOldHandlesEvenIfIdsAreReused() {
        put(3,"before");
        var old = index;
        String generation = index.generation();
        OcrIndex.Entry captured = old.entry(3);
        OcrIndex.clearAll(app);
        assertFalse(OcrIndex.exists(app));
        assertThrows(OcrIndex.Stale.class, () -> old.remove(3));
        index = OcrIndex.get(app);
        assertNotEquals(generation, index.generation());
        assertTrue(search("before").isEmpty());
        put(3, "again");
        assertThrows(OcrIndex.Stale.class, () -> index.lines(captured));
        assertFalse(index.remove(captured));
        AppDatabase.get(app).getWritableDatabase().execSQL("DELETE FROM library_settings WHERE key='ocr_library_uuid'");
        index = OcrIndex.get(app);
        assertNull(index.entry(3));
        assertTrue(search("again").isEmpty());
    }

    @Test public void bulkWritesAndExactDeletesDoNotLeaveAnyOldTerms() {
        String label = "abcdefghijklmnopqrstuvwxyz_0123456789/大图识别测试";
        put(1, label);
        put(2, label);
        assertEquals(List.of(1L,2L), search("6789/大图"));
        index.remove(1);
        assertEquals(List.of(2L), search("xyz_"));
        put(2);
        try (var c = index.db().rawQuery("SELECT COUNT(*) FROM ocr_posting", null)) {
            assertTrue(c.moveToFirst());
            assertEquals(0, c.getInt(0));
        }
    }

    @Test public void rollbackKeepsCacheAndSuccessfulRestoreRevokesIt() {
        put(3,"before");
        var library = AppDatabase.get(app);
        var sql = library.getWritableDatabase();
        sql.beginTransactionNonExclusive();
        try { library.stageFileEpoch(sql); } finally { sql.endTransaction(); }
        assertSame(index, OcrIndex.get(app));
        assertEquals(List.of(3L),search("before"));
        long next;
        sql.beginTransactionNonExclusive();
        try {
            next = library.stageFileEpoch(sql);
            sql.setTransactionSuccessful();
        } finally { sql.endTransaction(); }
        assertThrows(OcrIndex.Stale.class, () -> OcrIndex.get(app));
        library.publishFileEpoch(next);
        assertThrows(OcrIndex.Stale.class, () -> search("before"));
        index = OcrIndex.get(app);
        assertNull(index.entry(3));
    }

    @Test public void sparseScopeChecksVersionsAcrossPagesAndSkipsOtherBodies() {
        long[] ids = new long[1500];
        Arrays.setAll(ids,i -> 1+9L*i);
        var db=index.db();
        db.beginTransactionNonExclusive();
        try {
            for (int i=0;i<1200;i++) put(ids[i],i%3==0 ? "蓝天很蓝" : "蓝天");
            put(2,"蓝天很蓝");
            db.execSQL("UPDATE ocr_body SET data=x'00' WHERE media_id=2");
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        var hits=new ArrayList<Long>();
        index.search("蓝天很蓝",ids,null,row->{
            hits.add(row.id());
            if(hits.size()==1){
                put(ids[1401],"蓝天很蓝");
                put(ids[1197],"蓝天很蓝");
            }
        });
        assertEquals(399,hits.size());
        for(int i=0;i<hits.size();i++)assertEquals(ids[i*3],hits.get(i).longValue());
        var signal=new CancellationSignal();
        assertThrows(OperationCanceledException.class,()->index.search("蓝",ids,signal,row->signal.cancel()));
    }

    @Test public void searchPagesAreOrderedCancellableAndNeverIncludeNewCommits() {
        var sql = index.db();
        sql.beginTransactionNonExclusive();
        try {
            for (int i=320; i>0; i--) put(i, "蓝");
            sql.setTransactionSuccessful();
        } finally { sql.endTransaction(); }
        List<Long> matches = new ArrayList<>();
        index.search("蓝",null,row->{
            if (matches.isEmpty()) put(321,"蓝");
            matches.add(row.id());
        });
        assertEquals(320,matches.size());
        for(int i=0;i<320;i++)assertEquals(i+1L,matches.get(i).longValue());
        assertEquals(321,search("蓝").size());
        long[] subset = new long[160];
        Arrays.setAll(subset, i -> i * 2L + 1);
        matches.clear();
        index.search("蓝",subset,null,row -> matches.add(row.id()));
        assertArrayEquals(subset, matches.stream().mapToLong(Long::longValue).toArray());
        index.search("蓝",new long[0],null,row -> fail("Empty scope expanded"));
        long[] huge = new long[5000];
        Arrays.setAll(huge,i -> i * 2L + 1);
        matches.clear();
        index.search("蓝",huge,null,row -> matches.add(row.id()));
        assertArrayEquals(Arrays.copyOf(huge,161), matches.stream().mapToLong(Long::longValue).toArray());
        var signal = new CancellationSignal();
        assertThrows(OperationCanceledException.class, () -> index.search("蓝", signal, row -> signal.cancel()));
    }
}
