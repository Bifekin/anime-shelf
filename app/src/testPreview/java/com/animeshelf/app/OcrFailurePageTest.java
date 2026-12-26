package com.animeshelf.app;

import android.Manifest;
import android.app.Application;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;

import java.io.File;
import java.nio.file.Files;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,shadows=OcrAccessTest.Stat.class,instrumentedPackages="com.animeshelf.app")
public class OcrFailurePageTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private Application app;
    private SQLiteDatabase db;
    private OcrBatchStore.Job job;

    @Before public void open() throws ReflectiveOperationException {
        app=OcrIndexTest.cleanApp();
        OcrAccessTest.Stat.inode=1;
        db=OcrIndex.get(app).db();
        long id=OcrBatchStore.begin(db,"first","多选",true,41,0,0);
        // The historical failed count does not shrink when individual errors are resolved.
        db.execSQL("UPDATE ocr_job SET state=2,failed=41 WHERE id=?",new Object[]{id});
        job=OcrBatchStore.latest(db);
    }

    @After public void close(){
        OcrAccessTest.Stat.opened=null;
        OcrIndexTest.closeApp(app);
    }

    private OcrFailurePage read(int page) {
        return OcrFailurePage.read(app,job,page,new CancellationSignal());
    }

    private OcrAccess335Test.Photos pictures(int count) throws Exception {
        var photos=Robolectric.setupContentProvider(OcrAccess335Test.Photos.class,"media");
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        for (int i=1;i<=count;i++) {
            File file=folder.newFile(i+".jpg").getCanonicalFile();
            Files.write(file.toPath(),new byte[]{1,2,3});
            photos.files.put(""+i,file);
            var item=new Models.MediaItem();
            item.name=file.getName();
            item.path=file.getPath();
            item.uri="content://media/external_primary/images/media/"+i;
            item.relativePath="Pictures/";
            item.mime="image/jpeg";
            item.size=file.length();
            item.dateModified=file.lastModified();
            item.id=AppDatabase.get(app).upsertMedia(item);
            assertEquals(i,item.id);
            db.execSQL("INSERT INTO ocr_error VALUES(?,?,?,?)",new Object[]{i,job.id(),OcrIndex.key(item),"无法识别"});
        }
        return photos;
    }

    @Test public void boundariesIncludeAnonymousRowsButNeverOfferAnEmptyPage() {
        for (int count : new int[]{0,1,19,20,21,40,41}) {
            db.execSQL("DELETE FROM ocr_error");
            for (int i=count;i>0;i--)
                db.execSQL("INSERT INTO ocr_error VALUES(?,?,?,?)",new Object[]{i,job.id(),"old","已失效"});
            for(int page=0;page<=2;page++) {
                var result=read(page);
                assertEquals(Math.min(20,Math.max(0,count-20*page)),result.rows().size());
                assertEquals(count>20*(page+1),result.hasNext());
                for(var row:result.rows()) assertNull(row.retry());
            }
        }
    }

    @Test public void onlyTwentyFilesCheckedAndClicksUseExactFailureIdentities() throws Exception {
        var provider=pictures(21);
        var first=read(0);
        assertEquals(20,provider.opens);
        assertTrue(first.hasNext());
        var second=read(1);
        assertEquals(21,provider.opens);
        assertFalse(second.hasNext());
        var twentieth=first.rows().get(19).retry();
        var last=second.rows().get(0).retry();
        assertEquals(20,twentieth.id());
        assertEquals(21,last.id());
        assertTrue(twentieth.current(app));
        assertTrue(last.current(app));
        assertEquals(first,read(0));
        db.execSQL("DELETE FROM ocr_error WHERE media_id=1");
        assertTrue(read(1).rows().isEmpty());
        assertEquals(last,read(0).rows().get(19).retry());
        assertFalse(read(0).hasNext());

        db.execSQL("UPDATE ocr_error SET job=99 WHERE media_id=20");
        assertFalse(twentieth.current(app));
        assertTrue(last.current(app));
        db.execSQL("UPDATE ocr_error SET source_key='changed' WHERE media_id=21");
        assertFalse(last.current(app));
        assertNull(read(0).rows().get(18).retry());
        db.execSQL("UPDATE ocr_job SET token='replaced'");
        assertTrue(read(0).rows().isEmpty());
    }

    @Test public void unpublishedNamesAndOldClicksAreBlockedOnFileOrGrantChange() throws Exception {
        var photos=pictures(2);
        var retry=read(0).rows().get(0).retry();
        assertTrue(retry.current(app));
        OcrAccessTest.Stat.inode++;
        assertFalse(retry.current(app));
        var permissions=Shadows.shadowOf(app);
        permissions.denyPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        permissions.grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        var current=read(0).rows().get(0).retry();
        assertTrue(current.current(app));
        photos.afterRead=()->photos.files.remove("1");
        var result=read(0);
        assertNull(result.rows().get(0).retry());
        assertFalse(result.rows().get(0).label().contains("1.jpg"));
        assertEquals(2,result.rows().get(1).retry().id());
        assertFalse(current.current(app));
    }

    @Test public void auditFailureNeverSuggestsErasingPrivateData() {
        for (boolean selected : new boolean[]{true,false}) {
            String message=OcrTaskActivity.readError(new OcrBatchFiles.AuditUnavailable(),selected);
            assertTrue(message.contains("权限"));
            assertFalse(message.contains("清"));
            assertFalse(OcrTaskActivity.readError(new IllegalStateException(),selected).contains("清"));
            assertTrue(OcrTaskActivity.readError(new OcrIndex.Corrupt(),selected).contains("缓存损坏"));
        }
    }

    @Test public void cancellationStopsBeforeOpeningMoreFiles() throws Exception {
        var photos=pictures(3);
        var stop=new CancellationSignal();
        photos.afterRead=stop::cancel;
        assertThrows(OperationCanceledException.class,()->OcrFailurePage.read(app,job,0,stop));
        assertEquals(1,photos.opens);
    }
}
