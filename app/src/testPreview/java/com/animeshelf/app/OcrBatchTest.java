package com.animeshelf.app;

import android.Manifest;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;

import com.animeshelf.app.OcrBatchPlan.Mode;
import com.animeshelf.app.OcrBatchPlan.Row;
import com.animeshelf.app.OcrBatchPlan.Scope;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import java.io.IOException;
import java.util.*;

import static com.animeshelf.app.OcrBatchStore.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class OcrBatchTest {
    private Application app;
    private OcrIndex index;
    private SQLiteDatabase db;
    @Before public void open() throws ReflectiveOperationException {
        app = RuntimeEnvironment.getApplication();
        var instance = AppDatabase.class.getDeclaredField("INSTANCE");
        instance.setAccessible(true);
        instance.set(null,null);
        app.deleteDatabase("anime_shelf.db");
        OcrIndex.clearAll(app);
        index = OcrIndex.get(app);
        db = index.db();
    }
    @After public void clear() {
        try { OcrIndex.clearAll(app); }
        finally { AppDatabase.get(app).close(); }
    }

    private static Row row(int id) { return new Row(id,"revision"+id,false,false,id%4,id*4096L); }
    private Job create() {
        long id=begin(db,"first","多选",false,4,1,1);
        addPage(db,id,List.of(row(1),row(2),row(3)),Set.of(2L));
        ready(db,id,"first");
        return latest(db);
    }
    private void write(Job job,List<Write> writes) {
        db.beginTransactionNonExclusive();
        try {
            OcrBatchStore.record(db,job,writes,750);
            db.setTransactionSuccessful();
        } finally {db.endTransaction();}
    }

    @Test public void trialAndResumePreserveExactlyThePendingSet() {
        Job first=create();
        List<Pending> sample=page(db,first);
        assertEquals(1,sample.size());
        assertEquals(2L,sample.get(0).id());
        write(first,List.of(Write.error(sample.get(0),Result.EMPTY,null)));
        Job paused=latest(db);
        assertEquals(2,paused.done());
        assertEquals(0,paused.trial());
        assertEquals(READY,paused.state());
        resume(db,paused,"second");
        var remaining=page(db,latest(db));
        assertEquals(2,remaining.size());
        assertEquals(1,remaining.get(0).id());
        assertEquals(3,remaining.get(1).id());
        assertThrows(IllegalStateException.class,()->write(paused,List.of(Write.error(remaining.get(0),Result.TEXT,null))));
        assertEquals(2,page(db,latest(db)).size());
        write(latest(db),List.of(Write.error(remaining.get(0),Result.KEPT,null),
                Write.error(remaining.get(1),Result.FAILED,"读取失败")));
        Job done=latest(db);
        assertEquals(1,done.failed());
        assertEquals(1,done.kept());
        assertEquals(1,done.reused());
        assertEquals(1,done.empty());
        assertEquals(0,done.remaining());
        assertEquals(DONE,done.state());
        assertTrue(page(db,done).isEmpty());
        assertThrows(IllegalStateException.class,()->resume(db,paused,"old"));
    }

    @Test public void interruptedSnapshotCannotBecomeAnAuthorizedJob() {
        long id=begin(db,"restore","文件夹",true,3,0,0);
        addPage(db,id,List.of(row(1),row(2)),Set.of());
        assertThrows(IllegalStateException.class,()->ready(db,id,"restore"));
        assertNull(latest(db));
        discardDrafts(db);
        Job job=create();
        stop(db,job);
        assertEquals(CANCELLED,latest(db).state());
        assertEquals(3,latest(db).remaining());
        assertTrue(page(db,job).isEmpty());
    }

    @Test public void hiddenThenRestoredRevokesEvenAnInFlightResult() {
        Job job = create();
        Pending inFlight = page(db,job).get(0);
        OcrBatchStore.revoke(db,new long[]{inFlight.id()});
        assertThrows(IllegalStateException.class,
                () -> write(job,List.of(Write.error(inFlight,Result.TEXT,null))));
        var invalid = page(db,job).get(0);
        assertEquals("",invalid.key());
        write(job,List.of(Write.error(invalid,Result.SKIPPED,"已变化")));
        assertEquals(1,latest(db).skipped());
        assertEquals(0,latest(db).text());
    }

    @Test public void rollbackRetainsBothOriginalContentAndTaskCursor() {
        Job job=create();
        Pending next=page(db,job).get(0);
        Models.MediaItem image=OcrIndexTest.item(next.id());
        index.put(image,"source",false,false,List.of(OcrIndexTest.line("old")));
        db.beginTransactionNonExclusive();
        try {
            index.put(image,"source",true,false,List.of(OcrIndexTest.line("new")));
            OcrBatchStore.record(db,job,List.of(Write.error(next,Result.TEXT,null)),100);
            // No setTransactionSuccessful: cancellation or a disk failure before commit.
        } finally {db.endTransaction();}
        assertEquals("old",index.lines(index.entry(next.id())).get(0).text());
        assertEquals(next,page(db,job).get(0));
        assertEquals(job.done(),latest(db).done());
    }

    @Test public void previewAndRetryAreDistinctAndBounded() {
        List<Row> rows = new ArrayList<>();
        for(int i=1; i<=5000; i++) rows.add(row(i));
        rows.add(new Row(10001,"x",true,false,4,1));
        rows.add(new Row(10002,"y",false,true,5,1));
        Row previous=new Row(10003,"z",true,true,5,1);
        rows.add(previous);
        Set<Long> sample=OcrBatchPlan.trial(rows);
        assertEquals(100,sample.size());
        assertTrue(sample.stream().allMatch(id->id>=1 && id<=5000));
        assertTrue(previous.include(Mode.RETRY));
        assertTrue(previous.include(Mode.REPLACE));
        assertFalse(previous.include(Mode.FILL));
        assertThrows(IllegalArgumentException.class,()->new Scope(null,null,0,false).query());
        assertThrows(IllegalArgumentException.class,()->new Scope("stale",null,0,true).query());
        assertThrows(IOException.class,()->OcrBatchPlan.read(app,new Scope("expired",null,0,false),new CancellationSignal()));
    }

    @Test public void selectedIdsStayDeduplicatedAndEmptyResultsSurviveLanguageSwitch() throws Exception {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        var library=AppDatabase.get(app);
        var a=OcrIndexTest.item(1);
        var b=OcrIndexTest.item(2);
        a.uri="content://media/external/images/media/321";
        b.uri="content://media/external/images/media/322";
        a.id=library.upsertMedia(a);
        b.id=library.upsertMedia(b);
        index.put(a,"stamp",true,false,List.of());
        String selection=SelectionStore.save(app,new long[]{a.id,b.id,a.id});
        var scope=new Scope(selection,null,0,false);
        var plan=OcrBatchPlan.read(app,scope,new CancellationSignal());
        assertEquals(2,plan.rows.size());
        assertEquals(1,plan.count(Mode.FILL));
        assertEquals(1,plan.empty);
        assertEquals(1,plan.japanese);
        assertEquals(2,plan.count(Mode.REPLACE));
        assertEquals(0,plan.count(Mode.RETRY));
        assertEquals(Set.of(b.id),OcrBatchPlan.trial(plan.rows));
        var signal=new CancellationSignal();
        signal.cancel();
        assertThrows(OperationCanceledException.class,()->OcrBatchPlan.read(app,scope,signal));
    }

    public static final class SelectedPhotos extends ContentProvider {
        int readable;
        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri uri,String[] fields,String sql,String[] args,String sort) {
            if (readable < 0) return null;
            var rows = new MatrixCursor(new String[]{"_id"});
            if (readable>0) rows.addRow(new Object[]{readable});
            return rows;
        }
        @Override public String getType(Uri uri) { return "image/jpeg"; }
        @Override public Uri insert(Uri uri,ContentValues values) { throw new UnsupportedOperationException(); }
        @Override public int delete(Uri uri,String where,String[] args) { throw new UnsupportedOperationException(); }
        @Override public int update(Uri uri,ContentValues values,String where,String[] args) { throw new UnsupportedOperationException(); }
    }

    @Test public void partialGrantAuditedEveryVisitWithoutPurgingOfflineOrProviderErrors() {
        var photos = org.robolectric.Robolectric.setupContentProvider(SelectedPhotos.class,"media");
        var permissions = Shadows.shadowOf(app);
        permissions.grantPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        var media = AppDatabase.get(app);
        for (int i=1;i<=3;i++) {
            var image=OcrIndexTest.item(i);
            image.uri="content://media/external/images/media/"+(320+i);
            image.id=media.upsertMedia(image);
            assertEquals(i,image.id);
            index.put(image,"stamp",true,false,List.of());
        }
        media.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=3");
        var job = create();
        OcrBatchFiles.audit(app,new CancellationSignal());
        assertEquals(3,OcrBatchFiles.stats(app).entries());
        permissions.denyPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        permissions.grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        photos.readable=-1;
        assertThrows(IllegalStateException.class,()->OcrBatchFiles.audit(app,new CancellationSignal()));
        assertEquals(3,OcrBatchFiles.stats(app).entries());
        photos.readable=321;
        OcrBatchFiles.audit(app,new CancellationSignal());
        assertNotNull(index.entry(1));
        assertNull(index.entry(2));
        assertEquals("",page(db,job).get(0).key());
        photos.readable=322;
        OcrBatchFiles.audit(app,new CancellationSignal());
        assertNull(index.entry(1));
        assertNull(index.entry(2));
        assertNotNull(index.entry(3));
    }

    /** No native inference here. Count exactly which IDs the real scope planner would dispatch. */
    @Test public void cachedNinetyNinePercentLeaveOnlyNewIdsForInference() throws Exception {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        SQLiteDatabase media = AppDatabase.get(app).getWritableDatabase();
        int size = "1".equals(System.getenv("OCR_INDEX_SCALE")) ? 100_000 : 1000;
        media.beginTransactionNonExclusive();
        try {
            media.execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<" + size + ")"
                    + " INSERT INTO media(id,uri,name,path,relative_path,mime,size,date_modified)"
                    + " SELECT n,'content://media/external/images/media/' || n, n||'.png','/fixture/' || n || '.png',"
                    + " 'fixture/', 'image/png', 1024, 2000 FROM seq");
            media.setTransactionSuccessful();
        } finally { media.endTransaction(); }
        Scope all = new Scope(null,null,0,true);
        OcrBatchPlan cold = OcrBatchPlan.read(app,all,new CancellationSignal());
        assertEquals(size,cold.count(Mode.FILL));
        db.beginTransactionNonExclusive();
        try (var insert = db.compileStatement("INSERT INTO ocr_entry(media_id,source_key,stamp,japanese,low,empty)"
                + " VALUES(?,?,'s',0,0,1)")) {
            for (var row : cold.rows) if (row.id()%100 != 0) {
                insert.bindLong(1,row.id());
                insert.bindString(2,row.key());
                insert.executeInsert();
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        long start = System.nanoTime();
        OcrBatchPlan delta = OcrBatchPlan.read(app,all,new CancellationSignal());
        long elapsed = (System.nanoTime()-start)/1_000_000;
        assertEquals(size/100,delta.count(Mode.FILL));
        assertEquals(size-size/100,delta.empty);
        for (var row : delta.rows) assertEquals(row.id()%100==0,row.include(Mode.FILL));
        System.out.println("OCR_SCOPE count="+size+" cached="+delta.empty+" pending="+delta.count(Mode.FILL)
                +" elapsedMs="+elapsed);
    }
}
