package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w411dp-h860dp-mdpi")
public class BatchIntegrityTest {
    private static int boxes(View v) {
        if(v instanceof CheckBox)return 1;
        int n=0;
        if(v instanceof ViewGroup g)for(int i=0;i<g.getChildCount();i++)n+=boxes(g.getChildAt(i));
        return n;
    }

    @Test public void selectingFailedRowsStopsAtTheLastVisibleItem()throws Exception{
        new ActivitySmokeTest().setup();
        var c=RuntimeEnvironment.getApplication();
        var jobs=FileJobs.get(c);
        var sql=jobs.getWritableDatabase();
        // History actions are available only for visible rows of the current library.
        AppDatabase.get(c).getWritableDatabase().execSQL("WITH RECURSIVE s(i) AS(SELECT 1 UNION ALL SELECT i+1 FROM s WHERE i<203)"
                +" INSERT INTO media(id,uri,name) SELECT 50000+i,'content://audit/'||i,'p-'||i||'.png' FROM s");
        sql.execSQL("INSERT INTO tasks(id,operation,status,epoch,created,updated) VALUES('conflict','MOVE','PARTIAL',?,1,1)",
                new Object[]{FileJobs.epoch(c)});
        sql.execSQL("WITH RECURSIVE s(i) AS(SELECT 1 UNION ALL SELECT i+1 FROM s WHERE i<203) "+
                "INSERT INTO items(id,task_id,position,media_id,source_uri,source_name,status,error) "+
                "SELECT 'i'||i,'conflict',i-1,50000+i,'content://audit/'||i,'p-'||i||'.png','FAILED','目标已有同名文件' FROM s");
        try(var host=Robolectric.buildActivity(FileJobsActivity.class).setup().visible()){
            var a=host.get();SettingsLayoutTest.settle();
            a.selected="conflict";a.itemFilter="failed";a.render();SettingsLayoutTest.settle();
            assertEquals(200,boxes(a.body));
            assertTrue(SettingsLayoutTest.text(a.body,"全选本页冲突").performClick());
            SettingsLayoutTest.settle();
            assertEquals(200,a.selectedItemIds.size());
            assertTrue(a.selectedItemIds.contains("i200"));
            assertFalse(a.selectedItemIds.contains("i201"));
            a.page=1;a.rendered="";a.render();SettingsLayoutTest.settle();
            assertEquals(3,boxes(a.body));assertTrue(a.selectedItemIds.isEmpty());
            assertTrue(SettingsLayoutTest.text(a.body,"全选本页冲突").performClick());
            SettingsLayoutTest.settle();
            assertEquals(Set.of("i201","i202","i203"),a.selectedItemIds);
        }
    }

    @Test @Config(shadows={Feedback38Test.FolderEnvironment.class,GalleryScanUiTest.MediaState.class})
    public void fileTaskGenerationAdvancesOnlyOnCommittedLibraryReplacement()throws Exception{
        var fixture=new Migration58Test();fixture.setup();
        var ctx=fixture.f.c;
        var db=fixture.f.db.getWritableDatabase();
        long epoch=FileJobs.epoch(ctx);
        var stage=LibraryBackup.inspect(ctx,Uri.fromFile(fixture.archive("rollback")));
        var jobs=FileJobs.get(ctx);
        String task=jobs.create("TRASH",List.of(fixture.item.id),null);
        long marker=fixture.f.db.createTag("must-survive-rollback");
        try{
            db.execSQL("CREATE TEMP TRIGGER stop_restore BEFORE DELETE ON main.media BEGIN SELECT RAISE(ABORT, 'reject_restore'); END");
            Exception failure=assertThrows(Exception.class,()->LibraryBackup.restore(ctx,stage));
            assertTrue(failure.toString(),failure.toString().contains("reject_restore"));
            assertNotNull(fixture.f.db.getTag(marker));assertTrue(new File(fixture.item.path).isFile());
            assertEquals(epoch,FileJobs.epoch(ctx));assertEquals(epoch,jobs.summary(task).epoch);
            db.execSQL("DROP TRIGGER stop_restore");
            fixture.f.db.close();
            assertEquals(epoch,FileJobs.epoch(ctx));
            LibraryBackup.restore(ctx,stage);
            assertEquals(epoch+1,FileJobs.epoch(ctx));
            assertNotEquals(FileJobs.epoch(ctx),jobs.summary(task).epoch);
            fixture.f.db.close();
            assertEquals(epoch+1,FileJobs.epoch(ctx));
            assertFalse(fixture.f.db.getReadableDatabase().inTransaction());
        }finally{LibraryBackup.discardStage(ctx,stage);}
    }

    static List<Long> seed(LibraryDatabaseTest f,int count)throws Exception{
        f.setup();
        f.db.getWritableDatabase().execSQL("WITH RECURSIVE s(i) AS(SELECT 1 UNION ALL SELECT i+1 FROM s WHERE i<"+count+
                ") INSERT INTO media(id,uri,name) SELECT i,'content://isolated/'||i,'p-'||i||'.png' FROM s");
        ArrayList<Long> ids=new ArrayList<>();
        for(long i=1;i<=count;i++)ids.add(i);
        return ids;
    }

    @Test public void ratingAndFavoriteReportExactlyWhichPagesCommitted()throws Exception{
        for(int n:List.of(127,128,129)){
            var f=new LibraryDatabaseTest();var ids=seed(f,n);
            f.db.softDelete(n);
            var result=BulkMetadataEdit.value(f.db,ids,4,null,null);
            assertEquals(ids.subList(0,n-1),result.changed());
            assertEquals(List.of((long)n),result.failed());
            assertEquals(n-1,f.scalar("SELECT COUNT(*) FROM sidecar_jobs WHERE status='PENDING' AND revision=1"));
            assertEquals(0,f.db.getMedia(n).rating);
            assertTrue(result.message().contains("失败 1 张"));
            assertEquals(n-1,BulkMetadataEdit.value(f.db,ids,4,null,null).unchanged().size());
            assertEquals(n-1,f.scalar("SELECT COUNT(*) FROM sidecar_jobs WHERE status='PENDING' AND revision=1"));
        }
        var f=new LibraryDatabaseTest();var ids=seed(f,260);
        var db=f.db.getWritableDatabase();
        db.execSQL("CREATE TEMP TRIGGER stop_page BEFORE UPDATE OF favorite ON media WHEN new.id=129 BEGIN SELECT RAISE(ABORT,'test'); END");
        var result=BulkMetadataEdit.value(f.db,ids,null,true,null);
        assertEquals(128,result.changed().size());assertEquals(128,result.failed().size());
        assertEquals(4,result.pending().size());assertEquals(ids.subList(128,260),result.remaining());
        assertEquals(128,f.scalar("SELECT COUNT(*) FROM media WHERE favorite=1"));
        db.execSQL("DROP TRIGGER stop_page");
        f.db.setFavorite(1,false);
        var retry=BulkMetadataEdit.value(f.db,result.remaining(),result.rating(),result.favorite(),null,result.epoch());
        assertEquals(132,retry.changed().size());assertTrue(retry.complete());
        assertFalse(f.db.getMedia(1).favorite);
        assertEquals(259,f.scalar("SELECT COUNT(*) FROM media WHERE favorite=1"));
    }

    @Test public void cancelOrReplaceAfterFirstPagePreservesCountsAndPreventsCrossLibraryRetry()throws Exception{
        var f=new LibraryDatabaseTest();var ids=seed(f,257);
        var progress=new TaskUi.Progress[1];
        progress[0]=new TaskUi.Progress(text->{if(text.contains("128 /"))progress[0].cancelled=true;});
        var result=BulkMetadataEdit.value(f.db,ids,null,true,progress[0]);
        assertTrue(result.cancelled());assertEquals(128,result.processed());
        assertEquals(129,result.pending().size());assertTrue(result.failed().isEmpty());
        assertEquals(128,f.scalar("SELECT COUNT(*) FROM media WHERE favorite=1"));
        FileJobs.invalidateLibrary(f.context);
        var stale=BulkMetadataEdit.value(f.db,result.remaining(),null,true,null,result.epoch());
        assertEquals(129,stale.pending().size());assertEquals(0,stale.processed());
    }

    @Test public void actualGalleryAndHomeMatchTheFavoriteAction()throws Exception{
        var f=new MediaBrowseTest();f.setup();
        try(var gallery=Robolectric.buildActivity(GalleryActivity.class).setup().visible()){
            favoriteFromActivity(f,gallery.get(),"adapter","updateSelection");
        }
        f.db.setFavorite(f.first,true);
        try(var main=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",0)).setup().visible()){
            favoriteFromActivity(f,main.get(),"photosAdapter","updateSelectionBar");
        }
    }

    private static void favoriteFromActivity(MediaBrowseTest f,Activity a,String name,String method)throws Exception{
        SettingsLayoutTest.settle();
        var adapter=(MediaAdapter)f.field(a,name);
        adapter.setSelectionMode(true);adapter.toggle(f.first);
        ReflectionHelpers.callInstanceMethod(a,method);ActionBarsTest.settle();
        ViewerButton btn=a.findViewById(R.id.btnFav);
        assertEquals("取消收藏所选图片",btn.getContentDescription());
        assertEquals(btn.getContentDescription(),btn.getTooltipText());
        assertTrue(((ViewerButton.Glyph)btn.icon).selected);
        assertTrue(btn.performClick());ActionBarsTest.settle();
        assertFalse(f.db.getMedia(f.first).favorite);
    }

    @Test public void foldedScopeChangesBothLabelAndActualTarget()throws Exception{
        var f=new LibraryDatabaseTest();f.setup();
        long a=f.media("one.png").id,b=f.media("two.png").id;
        long stack=new StackRepository(f.db).group(List.of(a,b),null);
        f.db.setFavorite(a,true);
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var activity=host.get();StackUi.setWholeGroupEnabled(activity,true);
            var selection=new StackSelection();
            selection.use(Map.of(a,new StackSelection.Card(stack,2)));selection.add(a);
            var bar=SelectionUi.bar(activity,()->selection.snapshot(List.copyOf(selection)),LibraryQuery::new,()->{});
            var top=SelectionUi.top(activity,()->List.of(a),LibraryQuery::new);
            activity.setContentView(bar);
            SelectionUi.updateScope(top,selection,bar);
            SelectionUi.enabled(bar,true);ActionBarsTest.settle();
            ViewerButton heart=bar.findViewById(R.id.btnFav);
            assertEquals("收藏所选图片",heart.getContentDescription());
            top.getChildAt(0).performClick();ActionBarsTest.settle();
            assertEquals("取消收藏所选图片",heart.getContentDescription());
            heart.performClick();ActionBarsTest.settle();
            assertFalse(f.db.getMedia(a).favorite);assertFalse(f.db.getMedia(b).favorite);
            top.getChildAt(0).performClick();ActionBarsTest.settle();
            heart.performClick();ActionBarsTest.settle();
            assertTrue(f.db.getMedia(a).favorite);assertTrue(f.db.getMedia(b).favorite);
        }
    }

    @Test public void denseFavoritesPreviewVerifiesCountsAndNeverFillsGapsOnWrite()throws Exception{
        var f=new LibraryDatabaseTest();
        var ids=new ArrayList<>(seed(f,2048));
        var sql=f.db.getWritableDatabase();
        sql.execSQL("UPDATE media SET favorite=1");
        assertTrue(SelectionUi.favoritePreview(f.db,ids,()->true));
        List<Long> holes=List.of(170L,330L,500L,700L,970L,1150L,1520L);
        for(long id:holes)f.db.setFavorite(id,false);
        assertFalse(SelectionUi.favoritePreview(f.db,ids,()->true));
        ids.removeAll(holes);
        Collections.shuffle(ids,new Random(41));
        var before=new ArrayList<>(ids);
        assertTrue(SelectionUi.favoritePreview(f.db,ids,()->true));
        assertEquals(before,ids);
        ids.add(ids.get(0));
        assertTrue(SelectionUi.favoritePreview(f.db,ids,()->true));
        ids.remove(ids.size()-1);
        sql.execSQL("UPDATE media SET deleted=1 WHERE id=2047");
        assertFalse(SelectionUi.favoritePreview(f.db,ids,()->true));
        sql.execSQL("UPDATE media SET deleted=0 WHERE id=2047");
        ids.remove(2047L); // Nine segments must use the existing exact page reader.
        assertTrue(SelectionUi.favoritePreview(f.db,ids,()->true));
        f.db.setFavorite(2048L,false);
        assertFalse(SelectionUi.favoritePreview(f.db,ids,()->true));
        AtomicInteger checks=new AtomicInteger();
        assertFalse(SelectionUi.favoritePreview(f.db,before,()->checks.incrementAndGet()==1));
        assertEquals(2,checks.get());
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var a=host.get();
            var bar=SelectionUi.bar(a,()->ids,LibraryQuery::new,()->{});
            a.setContentView(bar);SelectionUi.enabled(bar,true);ActionBarsTest.settle();
            assertEquals("收藏所选图片",bar.findViewById(R.id.btnFav).getContentDescription());
            assertTrue(bar.findViewById(R.id.btnFav).performClick());ActionBarsTest.settle();
        }
        for(long id:holes)assertFalse(f.db.getMedia(id).favorite);
        assertTrue(f.db.getMedia(2048L).favorite);
        assertFalse(SelectionUi.favoritePreview(f.db,List.of(),()->true));
    }

    @Test public void explicitIdsRemainExactAcrossLongRangeAndPageBoundaries() throws Exception {
        var f=new LibraryDatabaseTest();
        f.setup();
        var sql=f.db.getWritableDatabase();
        long base=Long.MAX_VALUE-1025;
        sql.execSQL("WITH RECURSIVE s(i) AS(SELECT 0 UNION ALL SELECT i+1 FROM s WHERE i<1025)"
                +" INSERT INTO media(id,uri,name) SELECT ?+i,'content://big/'||i,'img-'||i||'.png' FROM s",
                new Object[]{base});
        List<Long> selected=new ArrayList<>();
        for(int i=0;i<=1025;i++)if(i!=127&&i!=128)selected.add(base+i);
        Collections.shuffle(selected,new Random(71));
        assertFalse(SelectionUi.favoritePreview(f.db,selected,()->true));
        var favorites=BulkMetadataEdit.value(f.db,selected,null,true,null);
        assertEquals(selected,favorites.changed());
        assertTrue(SelectionUi.favoritePreview(f.db,selected,()->true));
        assertTrue(SelectionUi.allFavorite(f.db,selected));
        assertEquals(selected,BulkMetadataEdit.value(f.db,selected,4,null,null).changed());
        assertEquals(1024,f.scalar("SELECT COUNT(*) FROM media WHERE rating=4 AND favorite=1"));
        assertEquals(1024,f.scalar("SELECT COUNT(*) FROM sidecar_jobs WHERE status='PENDING' AND revision=2"));
        for(long hole:List.of(base+127,base+128)){
            assertFalse(f.db.getMedia(hole).favorite);
            assertEquals(0,f.db.getMedia(hole).rating);
        }
        sql.execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{Long.MAX_VALUE});
        assertFalse(SelectionUi.favoritePreview(f.db,selected,()->true));
        assertEquals(List.of(Long.MAX_VALUE),BulkMetadataEdit.value(f.db,selected,4,null,null).failed());
    }

    @Test public void staleFavoriteReadsStopAtPageBoundariesAndNeverDropAQueuedWrite()throws Exception{
        var f=new LibraryDatabaseTest();var ids=seed(f,1024);
        assertTrue(BulkMetadataEdit.value(f.db,ids,null,true,null).complete());
        AtomicInteger checks=new AtomicInteger();
        assertFalse(SelectionUi.allFavorite(f.db,ids,()->checks.incrementAndGet()<=1));
        assertEquals(2,checks.get());
        assertTrue(SelectionUi.allFavorite(f.db,ids));
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            List<Long> selected=new ArrayList<>(ids);
            var bar=SelectionUi.bar(host.get(),()->selected,LibraryQuery::new,()->{});
            host.get().setContentView(bar);
            var hold=new CountDownLatch(1);
            var waiting=TaskUi.worker.submit(()->hold.await(15,TimeUnit.SECONDS));
            try{
                for(int i=0;i<10;i++)SelectionUi.enabled(bar,true);
                selected.clear();selected.add(1L);SelectionUi.enabled(bar,true);
                bar.findViewById(R.id.btnFav).performClick();
                selected.clear();selected.add(2L);SelectionUi.enabled(bar,true);
            }finally{hold.countDown();}
            assertTrue(waiting.get());ActionBarsTest.settle();
            assertFalse(f.db.getMedia(1).favorite);assertTrue(f.db.getMedia(2).favorite);
            assertEquals("取消收藏所选图片",bar.findViewById(R.id.btnFav).getContentDescription());
        }
    }
}
