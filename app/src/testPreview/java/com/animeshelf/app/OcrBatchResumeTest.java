package com.animeshelf.app;

import android.app.Application;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.CancellationSignal;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static com.animeshelf.app.OcrBatchStore.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, shadows=OcrAccessTest.Stat.class, instrumentedPackages="com.animeshelf.app")
public class OcrBatchResumeTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();
    private Application app;
    private SQLiteDatabase gallery, cache;
    private Models.MediaItem image;
    private MappingReadAccess grants;
    private OcrAccess access;
    private Pending item;

    @Before public void open() throws Exception {
        app = OcrIndexTest.cleanApp();
        var library = AppDatabase.get(app);
        gallery = library.getWritableDatabase();
        cache = OcrIndex.get(app).db();
        OcrAccessTest.Stat.inode = 333;
        var original = files.newFile("fixture.jpg").getCanonicalFile();
        Files.write(original.toPath(), new byte[]{1,2,3});
        image = new Models.MediaItem();
        image.name = original.getName();
        image.path = original.getPath();
        image.relativePath = "Pictures/";
        image.uri = Uri.fromFile(original).toString();
        image.size = original.length();
        image.dateModified = original.lastModified();
        image.mime = "image/jpeg";
        image.id = library.upsertMedia(image);
        grants = new MappingReadAccess(app);
        access = OcrAccess.check(app,image);
        long job = begin(cache,"initial","多选",false,1,0,0);
        var row = new OcrBatchPlan.Row(image.id,OcrIndex.key(image),false,false,0,image.size);
        addPage(cache,job,List.of(row),Set.of());
        ready(cache,job,"initial");
        resume(cache,latest(cache),"continued");
        item = page(cache,latest(cache)).get(0);
    }

    @After public void close() {
        OcrIndexTest.closeApp(app);
    }

    private void move() {
        gallery.execSQL("INSERT INTO file_journal(media_id,status,operation) VALUES(?,'STAGING','MOVE')",
                new Object[]{image.id});
    }

    // Execute the resumed worker's first step without scheduling ML Kit or a real device task.
    private Write infer(Pending row) throws ReflectiveOperationException {
        var constructor = OcrBatch.class.getDeclaredConstructor(Context.class);
        constructor.setAccessible(true);
        var batch = constructor.newInstance(app);
        var permissions = OcrBatch.class.getDeclaredField("grants");
        permissions.setAccessible(true);
        permissions.set(batch,grants);
        var method = OcrBatch.class.getDeclaredMethod("infer",Pending.class);
        method.setAccessible(true);
        try {
            return (Write) method.invoke(batch,row);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException cause) throw cause;
            throw e;
        }
    }

    private void commit(Write write) {
        cache.beginTransactionNonExclusive();
        try {
            OcrBatchStore.record(cache, latest(cache), List.of(write), 1);
            cache.setTransactionSuccessful();
        } finally { cache.endTransaction(); }
    }

    @Test public void interruptedMoveOrOfflineVolumeRetainsThePendingRowUntilResolved() throws Exception {
        var prepared = new Write(item,Result.EMPTY,null,access,OcrIndex.prepare(List.of()),false);
        var failed = Write.error(item,Result.FAILED,"读取失败");
        move();
        assertThrows(OcrBatch.Pause.class,()->infer(item));
        assertThrows(OcrBatch.Pause.class,()->OcrBatch.revalidate(app,grants,prepared));
        assertThrows(OcrBatch.Pause.class,()->OcrBatch.revalidate(app,grants,failed));
        gallery.execSQL("DELETE FROM file_journal");
        gallery.execSQL("UPDATE media SET offline=1");
        assertThrows(OcrBatch.Pause.class,()->infer(item));
        assertThrows(OcrBatch.Pause.class,()->OcrBatch.revalidate(app,grants,prepared));
        assertEquals(0,latest(cache).done());
        assertEquals(List.of(item),page(cache,latest(cache)));
        gallery.execSQL("UPDATE media SET offline=0");
        assertSame(prepared,OcrBatch.revalidate(app,grants,prepared));
        commit(prepared);
        assertEquals(DONE,latest(cache).state());
        assertEquals(1,latest(cache).empty());
    }

    @Test public void explicitRevocationDuringMoveStillSkipsAndNeverRestoresOldAuthorization() throws Exception {
        move();
        gallery.execSQL("UPDATE media SET hidden=1");
        gallery.execSQL("UPDATE media SET hidden=0");
        OcrLookup.drain(app);
        var revoked = page(cache,latest(cache)).get(0);
        assertEquals("",revoked.key());
        var skipped = infer(revoked);
        assertEquals(Result.SKIPPED,skipped.result());
        commit(OcrBatch.revalidate(app,grants,skipped));
        assertEquals(1,latest(cache).skipped());
        assertEquals(0,latest(cache).failed());
    }

    @Test public void replacedFileRejectsPreparedText() {
        var old = new Write(item,Result.TEXT,null,access,OcrIndex.prepare(List.of(OcrIndexTest.line("old"))),false);
        OcrAccessTest.Stat.inode++;
        var rejected = OcrBatch.revalidate(app,grants,old);
        assertEquals(Result.SKIPPED,rejected.result());
        assertNull(rejected.access());
        assertNull(rejected.prepared());
    }

    @Test public void singleRetryMustStillReferToTheSameFailureAndSourceAtStart() throws Exception {
        commit(Write.error(item,Result.FAILED,"读取失败"));
        var job = latest(cache);
        var scope = new OcrBatchPlan.Scope(SelectionStore.save(app,new long[]{image.id}),null,0,false);
        var plan = OcrBatchPlan.read(app,scope,new CancellationSignal());
        var retry = new OcrFailurePage.Retry(item.id(),item.key(),job.id(),job.token(),access.stamp());
        assertTrue(OcrBatch.matchesRetry(app,plan,retry));
        OcrAccessTest.Stat.inode++;
        assertFalse(OcrBatch.matchesRetry(app,plan,retry));
        OcrAccessTest.Stat.inode--;
        cache.execSQL("UPDATE ocr_error SET job=job+1");
        assertFalse(OcrBatch.matchesRetry(app,plan,retry));
    }
}
