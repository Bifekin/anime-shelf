package com.animeshelf.app;

import com.animeshelf.app.imagesearch.*;
import com.animeshelf.app.grid.MediaRecyclerAdapter;
import android.content.Context;
import android.content.Intent;
import android.app.AlertDialog;
import android.database.Cursor;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.GridView;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34})
public class ImageSearchFlowTest {
    Context context;
    AppDatabase db;
    ImageSearchIndex index;
    final LibraryQuery all=new LibraryQuery();

    @Before public void setup() throws Exception {

        new ActivitySmokeTest().setup();
        context=RuntimeEnvironment.getApplication();
        db=AppDatabase.get(context);
        index=new ImageSearchIndex(db);
    }

    private Models.MediaItem image(String name,String directory) {
        Models.MediaItem media=new Models.MediaItem();
        media.name=name+".png";
        media.uri="content://image-search-test/"+media.name;
        media.relativePath=directory;
        media.dateModified=88;
        media.size=100;
        media.width=200;
        media.height=200;
        return db.getMedia(db.upsertMedia(media));
    }

    private ImageSearchIndex.Features features(String digest,int axis) {
        return features(digest,0xff223344,axis==0?127:0,axis==1?127:0);
    }

    private ImageSearchIndex.Features features(String digest,int color,int x,int y) {
        int[] image=new int[80*80];
        java.util.Arrays.fill(image,color);
        VisualFingerprint fingerprint=new VisualFingerprint(new VisualFingerprint.Frame(80,80,image));
        byte[] dino=new byte[ImageSearchModel.DIMS*ImageSearchModel.BLOCKS];
        dino[0]=(byte)x;
        dino[1]=(byte)y;
        return new ImageSearchIndex.Features(digest,fingerprint.summary(),fingerprint.local(),dino,new byte[ImageSearchIndex.SSCD_DIMS]);
    }

    @Test public void recognitionProgressDoesNotEnqueueImageIndexCoverage(){
        try(var host=Robolectric.buildActivity(ImageSearchActivity.class).setup()){
            var activity=host.get();
            android.os.Handler main=ReflectionHelpers.getField(activity,"main");
            Runnable refresh=ReflectionHelpers.getField(activity,"refreshCoverage");
            android.content.BroadcastReceiver receiver=ReflectionHelpers.getField(activity,"changes");
            var event=new Intent(activity.getPackageName()+ModelTasks.CHANGED);
            receiver.onReceive(activity,event.putExtra(ModelTasks.EXTRA_SOURCE,ModelTasks.ASSIST));
            assertFalse(main.hasCallbacks(refresh));
            receiver.onReceive(activity,event.putExtra(ModelTasks.EXTRA_SOURCE,ModelTasks.IMAGE_SEARCH));
            assertTrue(main.hasCallbacks(refresh));
            host.pause().stop();
            assertFalse(main.hasCallbacks(refresh));
        }
    }

    @Test public void folderAndAlbumRespectLiveMediaAndNestPolicy() {
        Models.MediaItem parent=image("parent","Pictures/A/");
        Models.MediaItem child=image("child","Pictures/A/B/");
        Models.MediaItem offline=image("offline","Pictures/A/");
        Models.MediaItem trashed=image("trashed","Pictures/A/");
        Models.MediaItem excluded=image("excluded","Pictures/A/");
        Models.MediaItem video=image("video","Pictures/A/");
        for (Models.MediaItem item:List.of(parent,child,offline,trashed,excluded,video))
            assertTrue(index.save(item,features(item.name,0)));
        db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id="+offline.id);
        db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id="+trashed.id);
        db.getWritableDatabase().execSQL("UPDATE media SET excluded=1 WHERE id="+excluded.id);
        db.getWritableDatabase().execSQL("UPDATE media SET is_video=1 WHERE id="+video.id);
        LibraryQuery folder=new LibraryQuery();
        folder.mode="folder";
        folder.folder="primary|Pictures/A";
        folder.text="query that belongs to text search";
        assertEquals(new ImageSearchIndex.Coverage(1,1),index.coverage(ImageSearchIndex.searchScope(folder)));
        folder.descendants=true;
        assertEquals(new ImageSearchIndex.Coverage(2,2),index.coverage(ImageSearchIndex.searchScope(folder)));
        LibraryQuery album=new LibraryQuery();
        album.mode="album";
        album.id=db.createAlbum("一张",null,false,null);
        db.getWritableDatabase().execSQL("INSERT INTO album_items(album_id,media_id) VALUES(?,?)",new Object[]{album.id,child.id});
        assertEquals(new ImageSearchIndex.Coverage(1,1),index.coverage(album));
        try (Cursor rows=index.candidates(album,0,false)) {
            assertTrue(rows.moveToFirst());
            assertEquals(child.id,rows.getLong(0));
            assertFalse(rows.moveToNext());
        }
    }

    @Test public void staleCacheInvalidatesAndRenameCanReuseMatchingDigest() {
        Models.MediaItem item=image("before","Pictures/A/");
        assertTrue(index.save(item,features("content-sha",0)));
        db.addTagToMedia(item.id,db.createTag("拷贝参考"),"MANUAL",1);
        assertNotNull(index.cached(item.id));
        db.getWritableDatabase().execSQL("UPDATE media SET uri=?,name=?,relative_path=? WHERE id=?",
                new Object[]{"content://image-search-test/after","after","Pictures/B/",item.id});
        assertNull(index.cached(item.id));
        assertFalse(index.save(item,features("stale",0)));
        ImageSearchIndex.Features reused=index.previous(item.id,"content-sha");
        assertNotNull(reused);
        Models.MediaItem newer=index.media(item.id);
        assertTrue(index.save(newer,reused));
        assertEquals("content-sha",index.cached(item.id).digest());
        db.getWritableDatabase().execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id="+item.id);
        assertNull(index.cached(item.id));
        assertNull(index.previous(item.id,"replacement-sha"));
        assertFalse(index.save(newer,reused));
        assertEquals(1,index.pending(all,0,index.ceiling()).size());
    }

    @Test public void interruptedTaskKeepsProgressAndRetriesOnlyUnindexedRows() {
        Models.MediaItem a=image("a","Pictures/A/"),b=image("b","Pictures/A/"),gif=image("gif","Pictures/A/");
        ModelTasks tasks=new ModelTasks(db);
        tasks.start(ModelTasks.IMAGE_SEARCH,"scan-a",all.json());
        assertTrue(index.save(a,features("a",0),"scan-a"));
        assertTrue(index.save(gif,null));
        tasks.progress("scan-a",1,1,2);
        tasks.pause("scan-a");
        assertFalse(index.save(b,features("late",0),"scan-a"));
        tasks.finish("scan-a","PAUSED","暂停");
        long task=tasks.latest(ModelTasks.IMAGE_SEARCH).id;
        assertEquals(new ImageSearchIndex.Coverage(2,1),index.coverage(all));
        tasks.start(ModelTasks.IMAGE_SEARCH,"scan-b",all.json());
        assertEquals(task,tasks.latest(ModelTasks.IMAGE_SEARCH).id);
        List<Models.MediaItem> pending=index.pending(all,0,index.ceiling());
        assertEquals(1,pending.size());
        assertEquals(b.id,pending.get(0).id);
        assertTrue(index.save(b,features("b",0),"scan-b"));
        assertEquals(new ImageSearchIndex.Coverage(2,2),index.coverage(all));
        db.getWritableDatabase().delete("media","id=?",new String[]{Long.toString(b.id)});
        assertNull(index.previous(b.id,"b"));
    }

    @Test public void onlySearchableRowsMissingTheCopyDescriptorAreRebuilt() {
        Models.MediaItem complete=image("complete","Pictures/A/"), old=image("old","Pictures/A/"), skipped=image("skipped","Pictures/A/");
        assertTrue(index.save(complete,features("complete",0)));
        assertTrue(index.save(old,features("old",0)));
        assertTrue(index.save(skipped,null));
        db.getWritableDatabase().execSQL("UPDATE image_search_features SET sscd=NULL WHERE media_id=?",new Object[]{old.id});
        assertEquals(new ImageSearchIndex.Coverage(2,1),index.coverage(all));
        assertNotNull(index.cached(complete.id));
        assertNull(index.cached(old.id));
        assertNull(index.previous(old.id,"old"));
        assertEquals(List.of(old.id),index.pending(all,0,index.ceiling()).stream().map(row->row.id).toList());
    }

    @Test public void digestHintsRejectStaleOrHiddenMatchesAndObserveSuccessfulBatchInserts()throws Exception {
        var a=image("same-name","A/");
        var b=image("other-name","A/");
        String d="01".repeat(32),newDigest="23".repeat(32);
        assertTrue(index.save(a,features(d,0)));
        assertThrows(InterruptedException.class,()->index.prepareDigestHints(()->true));
        assertNotNull(index.byDigest(d));
        index.prepareDigestHints(()->false);
        assertNull(index.byDigest(newDigest));
        assertTrue(index.save(b,features(newDigest,1)));
        assertEquals(newDigest,index.byDigest(newDigest).digest());
        assertNull(index.byDigest(newDigest.substring(0,10)+"bb".repeat(27)));
        db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id="+a.id);
        assertNull(index.byDigest(d));
        db.getWritableDatabase().execSQL("UPDATE media SET size=size+1 WHERE id="+b.id);
        assertNull(index.byDigest(newDigest));
    }

    @Test public void copyModelImportChecksIntegrityAndRemovesPartialFiles() throws Exception {
        ImageSearchModel.Kind sscd=ImageSearchModel.Kind.SSCD;
        File corrupted=new File(context.getCacheDir(),"corrupt-sscd.onnx");
        try (var output=new java.io.RandomAccessFile(corrupted,"rw")) { output.setLength(sscd.bytes); }
        assertEquals(sscd,ImageSearchModel.missing(context));
        var error=assertThrows(java.io.IOException.class,()->ImageSearchModel.install(context,sscd,Uri.fromFile(corrupted),()->false,n->{}));
        assertTrue(error.getMessage().contains("校验失败"));
        File partial=new File(sscd.file(context).getPath()+".part");
        assertFalse(sscd.installed(context));
        assertFalse(partial.exists());
        assertFalse(ImageSearchModel.install(context,sscd,Uri.fromFile(corrupted),()->true,n->{}));
        assertFalse(partial.exists());
        assertEquals(sscd,ImageSearchModel.missing(context));
    }

    @Test public void closingSearchTwiceDoesNotReleaseAnotherScannersSessions() {
        int before=ReflectionHelpers.getStaticField(ImageSearchModel.class,"users");
        int batches=ReflectionHelpers.getStaticField(ImageSearchModel.class,"backgroundUsers");
        try(var active=new ImageSearchModel(context,true);var finished=new ImageSearchModel(context,true)) {
            finished.close();
            finished.close();
            assertEquals(before+1,(int)ReflectionHelpers.getStaticField(ImageSearchModel.class,"users"));
            assertEquals(batches+1,(int)ReflectionHelpers.getStaticField(ImageSearchModel.class,"backgroundUsers"));
            ImageSearchModel.releaseIdle();
        }
        assertEquals(before,(int)ReflectionHelpers.getStaticField(ImageSearchModel.class,"users"));
        assertEquals(batches,(int)ReflectionHelpers.getStaticField(ImageSearchModel.class,"backgroundUsers"));
        ImageSearchModel.releaseIdle();
    }

    @Test public void imageModelReimportRejectsWrongFileAndLeavesOldFileOnCancel() throws Exception {
        var kind=ImageSearchModel.Kind.DINO;
        File old=kind.file(context);
        try(var out=new java.io.RandomAccessFile(old,"rw")) {
            out.setLength(kind.bytes);
            out.write(61);
        }
        File incoming=new File(context.getCacheDir(),"incoming-dino.onnx");
        try(var out=new java.io.RandomAccessFile(incoming,"rw")) { out.setLength(kind.bytes); }
        Uri uri=Uri.fromFile(incoming);
        assertTrue(kind.installed(context));
        assertThrows(java.io.IOException.class,()->ImageSearchModel.install(context,kind,uri,()->false,n->{}));
        var cancelled=new java.util.concurrent.atomic.AtomicBoolean();
        assertFalse(ImageSearchModel.install(context,kind,uri,cancelled::get,n->cancelled.set(true)));
        assertTrue(cancelled.get());
        assertEquals(kind.bytes,old.length());
        try(var in=new java.io.FileInputStream(old)) { assertEquals(61,in.read()); }
        assertEquals(0,old.getParentFile().listFiles((dir,name)->name.endsWith(".partial")).length);
    }

    @Test public void bothVerifiedModelsCanBeImportedWithoutNetworkAndReused() throws Exception {
        String modelDir=System.getenv("IMAGE_SEARCH_MODEL_FIXTURES");
        org.junit.Assume.assumeNotNull(modelDir);
        ImageSearchModel.Kind sscd=ImageSearchModel.Kind.SSCD,dino=ImageSearchModel.Kind.DINO;
        assertEquals(sscd,ImageSearchModel.missing(context));
        assertTrue(ImageSearchModel.install(context,sscd,Uri.fromFile(new File(modelDir,sscd.filename)),()->false,n->{}));
        assertEquals(dino,ImageSearchModel.missing(context));
        try(var out=new java.io.RandomAccessFile(dino.file(context),"rw")) { out.setLength(dino.bytes); }
        assertTrue(ImageSearchModel.install(context,dino,Uri.fromFile(new File(modelDir,"dinov2-small-q8.onnx")),()->false,n->{}));
        assertEquals(dino.sha,StorageAccess.hash(context,Uri.fromFile(dino.file(context)),()->false,new byte[65536]));
        assertNull(ImageSearchModel.missing(context));
        assertTrue(ImageSearchModel.install(context,sscd,null,()->false,n->fail("Already installed")));
        assertTrue(ImageSearchModel.install(context,dino,null,()->false,n->fail("Already installed")));
    }

    @Test public void freshSearchGuidesModelImportAndOffersOfflineDinoSetup() throws Exception {
        image("needs-index","Pictures/A/");
        try (ActivityController<ImageSearchActivity> host=Robolectric.buildActivity(ImageSearchActivity.class).setup()) {
            ImageSearchActivity activity=host.get();
            settleSearch(activity);
            View indexStatus=ReflectionHelpers.getField(activity,"indexStatus");
            assertFalse(indexStatus.isClickable());
            assertFalse(indexStatus.isLongClickable());
            assertFalse(indexStatus.performClick());
            var menu=activity.showMenu().getMenu();
            assertEquals("补齐索引",menu.getItem(0).getTitle().toString());
            assertTrue(menu.performIdentifierAction(menu.getItem(0).getItemId(),0));
            AlertDialog first=ShadowAlertDialog.getLatestAlertDialog();
            assertEquals("导入 SSCD",first.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
            first.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            var copyImport=Shadows.shadowOf(activity).getNextStartedActivityForResult();
            assertNotNull(copyImport);
            assertEquals(Intent.ACTION_OPEN_DOCUMENT,copyImport.intent.getAction());

            ImageSearchModel.Kind sscd=ImageSearchModel.Kind.SSCD;
            try (var output=new java.io.RandomAccessFile(sscd.file(context),"rw")) { output.setLength(sscd.bytes); }
            settleSearch(activity);
            menu=activity.showMenu().getMenu();
            assertTrue(menu.performIdentifierAction(menu.getItem(0).getItemId(),0));
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            AlertDialog second=ShadowAlertDialog.getLatestAlertDialog();
            assertEquals("下载 DINOv2",second.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
            assertEquals("导入 DINOv2",second.getButton(AlertDialog.BUTTON_NEUTRAL).getText().toString());
            second.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            var dinoImport=Shadows.shadowOf(activity).getNextStartedActivityForResult();
            assertNotNull(dinoImport);
            assertEquals(Intent.ACTION_OPEN_DOCUMENT,dinoImport.intent.getAction());
            assertNotEquals(copyImport.requestCode,dinoImport.requestCode);
        }
    }

    @Test public void indexedQueryRanksExactCopyFirstAndKeepsLooseNeighborsOutOfCopyTab() throws Exception {
        Models.MediaItem query=image("query","Pictures/A/"),copy=image("copy","Pictures/A/"),
                similar=image("similar","Pictures/A/"),outside=image("outside","Pictures/B/");
        assertTrue(index.save(query,features("query-sha",0)));
        assertTrue(index.save(copy,features("query-sha",1)));
        assertTrue(index.save(similar,features("other-sha",0)));
        assertTrue(index.save(outside,features("query-sha",1)));
        LibraryQuery folder=new LibraryQuery();
        folder.mode="folder";folder.folder="primary|Pictures/A";
        List<ImageSearchEngine.Hit> hits=new ImageSearchEngine(context).search(android.net.Uri.parse(query.uri),query.id,null,folder,()->false);
        assertEquals(2,hits.size());
        assertEquals(copy.id,hits.get(0).media().id);
        assertTrue(hits.get(0).same());
        assertEquals(similar.id,hits.get(1).media().id);
        assertFalse(hits.get(1).same());
    }

    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void hiddenSourceKeepsWallpaperOffUntilAnOrdinaryPictureReplacesIt() throws Exception {
        Models.MediaItem hidden=readableImage("private-source");
        Models.MediaItem ordinary=readableImage("ordinary-source");
        db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{hidden.id});
        assertFalse(com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp());
        Intent intent=new Intent(context,ImageSearchActivity.class).putExtra("imageSearchSource",hidden.id);
        try(var host=Robolectric.buildActivity(ImageSearchActivity.class,intent).setup().visible()){
            ImageSearchActivity activity=host.get();
            BaseGalleryActivity page=activity;
            assertTrue(page.themeArtRestricted());
            settleSearch(activity);
            Models.MediaItem source=ReflectionHelpers.getField(activity,"sourceMedia");
            assertNotNull(source);
            assertTrue(source.hidden);
            assertTrue(page.themeArtRestricted());
            assertTrue(ActivitySmokeTest.text(activity.getWindow().getDecorView(),"选图").performClick());
            var pick=Shadows.shadowOf(activity).getNextStartedActivityForResult();
            assertNotNull(pick);
            activity.onActivityResult(pick.requestCode,android.app.Activity.RESULT_OK,
                    new Intent().putExtra(ImageSearchPickerActivity.IMAGE_ID,ordinary.id));
            settleSearch(activity);
            source=ReflectionHelpers.getField(activity,"sourceMedia");
            assertEquals(ordinary.id,source.id);
            assertFalse(page.themeArtRestricted());
        }
    }

    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void similaritySettingChangesResultsAndSurvivesRecreation() throws Exception {
        Models.MediaItem query=readableImage("threshold-query");
        Models.MediaItem loose=image("loose","Pictures/B/"),balanced=image("balanced","Pictures/B/");
        ThumbnailInputs.register(context,loose.uri,balanced.uri);
        assertTrue(index.save(query,features("source-sha",0)));
        assertTrue(index.save(loose,features("loose-sha",0xffaabbcc,90,85)));
        assertTrue(index.save(balanced,features("balanced-sha",0xffaabbcc,105,65)));
        Intent intent=new Intent(context,ImageSearchActivity.class).putExtra("imageSearchSource",query.id);
        try (var host=Robolectric.buildActivity(ImageSearchActivity.class,intent).setup().visible()) {
            ImageSearchActivity activity=host.get();
            settleSearch(activity);
            ImageSearchGrid grid=ReflectionHelpers.getField(activity,"grid");
            assertEquals(1,grid.images.getCount());
            selectSimilarity(activity,ImageSearchEngine.SimilarityLevel.MEDIUM,ImageSearchEngine.SimilarityLevel.LOW);
            assertEquals(2,grid.images.getCount());

            host.recreate();
            activity=host.get();
            settleSearch(activity);
            grid=ReflectionHelpers.getField(activity,"grid");
            assertEquals(2,grid.images.getCount());
            selectSimilarity(activity,ImageSearchEngine.SimilarityLevel.LOW,ImageSearchEngine.SimilarityLevel.HIGH);
            assertEquals(0,grid.images.getCount());
        }
    }

    private static void selectSimilarity(ImageSearchActivity activity,ImageSearchEngine.SimilarityLevel current,
                                         ImageSearchEngine.SimilarityLevel next) throws Exception {
        var menu=activity.showMenu().getMenu();
        menu.performIdentifierAction(AssistNavigationTest.item(menu,"设置相似度").getItemId(),0);
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(current.ordinal(),dialog.getListView().getCheckedItemPosition());
        Object work=ReflectionHelpers.getField(activity,"searchWork");
        dialog.getListView().performItemClick(null,next.ordinal(),next.ordinal());
        assertSame("Switching thresholds must reuse the completed search",work,ReflectionHelpers.getField(activity,"searchWork"));
    }

    @Test public void uncorroboratedWeakScoresAndHashDoNotQualify() {
        VisualFingerprint.Similarity weak=new VisualFingerprint.Similarity(false,13,7,.9f,.1f);
        assertFalse(ImageSearchEngine.hasDisplayEvidence(false,weak,null,.51f,.54f));
        assertFalse(ImageSearchEngine.hasDisplayEvidence(false,weak,null,.75f,.20f));
        assertFalse(ImageSearchEngine.hasDisplayEvidence(true,weak,null,.79f,.19f));
        assertFalse(ImageSearchEngine.hasDisplayEvidence(false,weak,null,0,0));
        assertTrue(ImageSearchEngine.hasDisplayEvidence(false,weak,null,.62f,.42f));
        assertTrue(ImageSearchEngine.hasDisplayEvidence(true,weak,null,.70f,.30f));
        VisualAlignment.Evidence aligned=new VisualAlignment.Evidence(null,null,11,.40f,.68f,true);
        assertTrue(ImageSearchEngine.hasDisplayEvidence(false,weak,aligned,.38f,.22f));
    }

    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void indexedQueryWithOnlyWeakCandidatesShowsEmptyMessage() throws Exception {
        Models.MediaItem query=readableImage("empty-query");
        Models.MediaItem weak=image("unrelated","Pictures/A/");
        assertTrue(index.save(query,features("query-sha",0)));
        assertTrue(index.save(weak,features("weak-sha",0xffaabbcc,55,113)));
        Intent intent=new Intent(context,ImageSearchActivity.class).putExtra("imageSearchSource",query.id);
        try (ActivityController<ImageSearchActivity> host=Robolectric.buildActivity(ImageSearchActivity.class,intent).setup()) {
            ImageSearchActivity activity=host.get();
            settleSearch(activity);
            ImageSearchGrid grid=ReflectionHelpers.getField(activity,"grid");
            assertEquals(0,grid.images.getCount());
            assertNotNull(ActivitySmokeTest.text(activity.getWindow().getDecorView(),"没有相似图片"));
        }
    }

    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void tappingAResultShowsComparisonAndCanOpenViewerWhileSearchWorkerIsBusy() throws Exception {
        Models.MediaItem query=readableImage("tap-duplicate","Pictures/原图/"),
                result=readableImage("tap-duplicate","Download/副本/");
        String resultPath="/storage/1234-5678/Download/副本/"+result.name;
        db.getWritableDatabase().execSQL("UPDATE media SET path=?,volume=? WHERE id=?",
                new Object[]{resultPath,"1234-5678",result.id});
        result=db.getMedia(result.id);
        assertTrue(index.save(query,features("same-sha",0)));
        assertTrue(index.save(result,features("same-sha",0)));
        Intent intent=new Intent(context,ImageSearchActivity.class).putExtra("imageSearchSource",query.id);
        CountDownLatch blocked=new CountDownLatch(1),release=new CountDownLatch(1);
        try (ActivityController<ImageSearchActivity> host=Robolectric.buildActivity(ImageSearchActivity.class,intent).setup().visible()) {
            ImageSearchActivity activity=host.get();
            settleSearch(activity);
            ImageSearchGrid grid=ReflectionHelpers.getField(activity,"grid");
            assertEquals(1,grid.images.getCount());
            GalleryInteractionTest.layout(grid,360,400);
            View tile=grid.findViewWithTag(result.id);
            assertNotNull(tile);
            host.windowFocusChanged(true);
            float x=tile.getLeft()+tile.getWidth()/2f,y=tile.getTop()+tile.getHeight()/2f;
            long downTime=SystemClock.uptimeMillis();
            MotionEvent down=MotionEvent.obtain(downTime,downTime,MotionEvent.ACTION_DOWN,x,y,0);
            MotionEvent up=null;
            try {
                assertTrue(grid.dispatchTouchEvent(down));
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(android.view.ViewConfiguration.getLongPressTimeout()+200,TimeUnit.MILLISECONDS);
                up=MotionEvent.obtain(downTime,SystemClock.uptimeMillis(),MotionEvent.ACTION_UP,x,y,0);
                assertTrue(grid.dispatchTouchEvent(up));
            } finally {
                down.recycle();
                if (up!=null) up.recycle();
            }
            Intent directViewer=Shadows.shadowOf(activity).getNextStartedActivity();
            assertNotNull(directViewer);
            assertEquals(ViewerActivity.class.getName(),directViewer.getComponent().getClassName());
            assertArrayEquals(new long[]{result.id},directViewer.getLongArrayExtra("ids"));
            assertEquals(0,directViewer.getIntExtra("index",-1));
            assertNull(ReflectionHelpers.getField(activity,"comparisonDialog"));
            ExecutorService searchWorker=ReflectionHelpers.getField(activity,"searchWorker");
            searchWorker.submit(()->{
                blocked.countDown();
                release.await();
                return null;
            });
            try {
                assertTrue(blocked.await(5,TimeUnit.SECONDS));
                tapTile(grid,tile);
                AlertDialog comparison=ShadowAlertDialog.getLatestAlertDialog();
                assertNotNull(comparison);
                assertTrue(comparison.isShowing());
                View decor=comparison.getWindow().getDecorView();
                String queryPath=StoragePaths.media(query.volume,query.relativePath,query.name);
                View queryDetails=ActivitySmokeTest.text(decor,queryPath);
                View resultDetails=ActivitySmokeTest.text(decor,resultPath);
                assertNotNull(queryDetails);
                assertNotNull(resultDetails);
                assertTrue(queryDetails instanceof android.widget.TextView);
                assertTrue(resultDetails instanceof android.widget.TextView);
                assertTrue(((android.widget.TextView)queryDetails).getText() instanceof android.text.Spanned);
                assertTrue(((android.widget.TextView)resultDetails).getText() instanceof android.text.Spanned);
                View queryRow=(View)queryDetails.getParent();
                View resultRow=(View)resultDetails.getParent();
                assertSame(queryRow.getParent(),resultRow.getParent());
                android.view.ViewGroup stackedCard=(android.view.ViewGroup)queryRow.getParent();
                assertTrue(stackedCard.indexOfChild(queryRow)<stackedCard.indexOfChild(resultRow));
                assertNotNull(ActivitySmokeTest.text(queryRow,"查询图"));
                assertNotNull(ActivitySmokeTest.text(resultRow,"图库图"));
                assertNull(ActivitySmokeTest.text(decor,"返回"));
                assertNull(ActivitySmokeTest.text(decor,"打开大图"));
                assertNull(ActivitySmokeTest.text(decor,"点击任意图片进入大图浏览"));
                android.widget.Button positive=comparison.getButton(AlertDialog.BUTTON_POSITIVE);
                assertTrue(positive==null||positive.getVisibility()!=View.VISIBLE);

                // Tapping the original query comparison image opens full-screen ViewerActivity for query.
                View queryFrame=findByContentDescription(decor,"查询图");
                assertNotNull(queryFrame);
                assertTrue(queryFrame.performClick());
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                assertTrue(comparison.isShowing());
                Intent openedQuery=Shadows.shadowOf(activity).getNextStartedActivity();
                assertNotNull(openedQuery);
                assertEquals(ViewerActivity.class.getName(),openedQuery.getComponent().getClassName());
                assertArrayEquals(new long[]{query.id},openedQuery.getLongArrayExtra("ids"));
                assertEquals(0,openedQuery.getIntExtra("index",-1));

                // Returning from the viewer reveals the same dialog and its original paths.
                host.pause().stop().restart().start().resume().visible();
                assertTrue(comparison.isShowing());
                assertSame(comparison,ReflectionHelpers.getField(activity,"comparisonDialog"));
                long now=SystemClock.uptimeMillis();
                MotionEvent outside=MotionEvent.obtain(now,now,MotionEvent.ACTION_OUTSIDE,0,0,0);
                try { assertTrue(comparison.onTouchEvent(outside)); }
                finally { outside.recycle(); }
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                assertFalse(comparison.isShowing());

                // Re-open comparison, wait for verification, and tap the matched result image to open ViewerActivity.
                host.windowFocusChanged(true);
                tapTile(grid,tile);
                comparison=ShadowAlertDialog.getLatestAlertDialog();
                assertTrue(comparison.isShowing());
                ExecutorService previews=ReflectionHelpers.getField(activity,"comparisonWorker");
                previews.submit(()->{}).get(5,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                View resultFrame=findByContentDescription(comparison.getWindow().getDecorView(),"图库图");
                assertNotNull(resultFrame);
                assertTrue(resultFrame.isEnabled());
                assertNull(ActivitySmokeTest.text(comparison.getWindow().getDecorView(),"无法载入预览"));
                assertTrue(resultFrame.performClick());
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                assertTrue(comparison.isShowing());
                Intent opened=Shadows.shadowOf(activity).getNextStartedActivity();
                assertNotNull(opened);
                assertEquals(ViewerActivity.class.getName(),opened.getComponent().getClassName());
                assertArrayEquals(new long[]{result.id},opened.getLongArrayExtra("ids"));
                assertEquals(0,opened.getIntExtra("index",-1));
            } finally { release.countDown(); }
        } finally { release.countDown(); }
    }

    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void comparisonSurvivesHostRecreation() throws Exception {
        Models.MediaItem original=readableImage("recreate-source"),match=readableImage("recreate-result");
        assertTrue(index.save(original,features("recreate-sha",0)));
        assertTrue(index.save(match,features("recreate-sha",0)));
        Intent intent=new Intent(context,ImageSearchActivity.class).putExtra("imageSearchSource",original.id);
        try (var host=Robolectric.buildActivity(ImageSearchActivity.class,intent).setup().visible()) {
            settleSearch(host.get());
            ImageSearchGrid grid=ReflectionHelpers.getField(host.get(),"grid");
            GalleryInteractionTest.layout(grid,360,400);
            host.windowFocusChanged(true);
            tapTile(grid,grid.findViewWithTag(match.id));
            host.recreate();
            settleSearch(host.get());
            AlertDialog restored=ReflectionHelpers.getField(host.get(),"comparisonDialog");
            assertNotNull(restored);
            assertTrue(restored.isShowing());
            assertNotNull(ActivitySmokeTest.text(restored.getWindow().getDecorView(),
                    StoragePaths.media(match.volume,match.relativePath,match.name)));
            restored.dismiss();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertNull(ReflectionHelpers.getField(host.get(),"comparisonDialog"));
        }
    }

    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void compactResultTabsOpenGalleryWithQueryImage() throws Exception {
        Models.MediaItem query=readableImage("lp-query","Pictures/原图/"),
                copy=readableImage("lp-copy","Download/副本/"),
                similar=readableImage("lp-similar","Pictures/相似/");
        assertTrue(index.save(query,features("lp-same-sha",0)));
        assertTrue(index.save(copy,features("lp-same-sha",0)));
        assertTrue(index.save(similar,features("lp-similar-sha",0)));
        Intent intent=new Intent(context,ImageSearchActivity.class).putExtra("imageSearchSource",query.id);
        try (ActivityController<ImageSearchActivity> host=Robolectric.buildActivity(ImageSearchActivity.class,intent).setup().visible()) {
            ImageSearchActivity activity=host.get();
            settleSearch(activity);
            android.widget.Button similarButton=ReflectionHelpers.getField(activity,"similarButton");
            android.widget.Button copiesButton=ReflectionHelpers.getField(activity,"copiesButton");
            ImageSearchPreview originalPreview=ReflectionHelpers.getField(activity,"queryPreview");
            assertEquals(Ui.dp(activity,82),originalPreview.getLayoutParams().width);
            assertTrue(similarButton.getParent() instanceof SearchWrap);
            for(var button:new android.widget.Button[]{similarButton,copiesButton}){
                var params=(android.widget.LinearLayout.LayoutParams)button.getLayoutParams();
                assertEquals(android.view.ViewGroup.LayoutParams.WRAP_CONTENT,params.width);
                assertEquals(0f,params.weight,0f);
                assertEquals(Math.max(Ui.dp(activity,30),button.getLineHeight()+Ui.dp(activity,6)),button.getMinimumHeight());
            }
            assertTrue(originalPreview.performClick());
            Intent original=Shadows.shadowOf(activity).getNextStartedActivity();
            assertEquals(ViewerActivity.class.getName(),original.getComponent().getClassName());
            assertArrayEquals(new long[]{query.id},original.getLongArrayExtra("ids"));
            ExecutorService compWorker=ReflectionHelpers.getField(activity,"comparisonWorker");
            assertTrue(similarButton.performLongClick());
            compWorker.submit(()->{}).get(5,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            Intent allOpened=Shadows.shadowOf(activity).getNextStartedActivity();
            assertNotNull(allOpened);
            assertEquals(GalleryActivity.class.getName(),allOpened.getComponent().getClassName());
            LibraryQuery allQuery=LibraryQuery.parse(allOpened.getStringExtra("query"));
            assertEquals("globalSearch",allQuery.mode);
            List<Long> allIds=allQuery.ids(db);
            assertEquals(query.id,allOpened.getLongExtra(GalleryActivity.EXTRA_ORIGINAL_ID,0));
            assertEquals(3,allIds.size());
            assertTrue(allIds.contains(query.id));
            assertTrue(allIds.contains(copy.id));
            assertTrue(allIds.contains(similar.id));

            assertTrue(copiesButton.performLongClick());
            compWorker.submit(()->{}).get(5,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            Intent copiesOpened=Shadows.shadowOf(activity).getNextStartedActivity();
            assertNotNull(copiesOpened);
            assertEquals(GalleryActivity.class.getName(),copiesOpened.getComponent().getClassName());
            LibraryQuery copiesQuery=LibraryQuery.parse(copiesOpened.getStringExtra("query"));
            assertEquals("globalSearch",copiesQuery.mode);
            List<Long> copyIds=copiesQuery.ids(db);
            assertEquals(2,copyIds.size());
            assertTrue(copyIds.containsAll(List.of(query.id,copy.id)));

            try (var gallery=Robolectric.buildActivity(GalleryActivity.class,copiesOpened).create()) {
                com.animeshelf.app.grid.MediaRecyclerView tiles=gallery.get().findViewById(R.id.grid);
                var adapter=tiles.recyclerAdapter();
                adapter.submitList(List.of(MediaRecyclerAdapter.Entry.media(query,0),MediaRecyclerAdapter.Entry.media(copy,1)));
                var holder=adapter.onCreateViewHolder(tiles,MediaRecyclerAdapter.TYPE_MEDIA);
                View badge=holder.itemView.findViewById(R.id.imageSearchOriginalBadge);
                adapter.onBindViewHolder(holder,0);
                assertEquals(View.VISIBLE,badge.getVisibility());
                adapter.onBindViewHolder(holder,1);
                assertEquals(View.GONE,badge.getVisibility());
            }
        }
    }

    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void overflowMenuTogglesFilenameDisplayOnResultThumbnails() throws Exception {
        context.getSharedPreferences("display",0).edit().putBoolean("showFilenames",false).commit();
        Models.MediaItem query=readableImage("menu-query","Pictures/A/"),
                result=readableImage("menu-result","Pictures/B/");
        assertTrue(new IntegrityLibraryAccess(context).accept(result.id,result.uri,false));
        assertTrue(index.save(query,features("menu-sha",0)));
        assertTrue(index.save(result,features("menu-sha",0)));
        Intent intent=new Intent(context,ImageSearchActivity.class).putExtra("imageSearchSource",query.id);
        try (ActivityController<ImageSearchActivity> host=Robolectric.buildActivity(ImageSearchActivity.class,intent).setup().visible()) {
            ImageSearchActivity activity=host.get();
            settleSearch(activity);
            ImageSearchGrid grid=ReflectionHelpers.getField(activity,"grid");
            GalleryInteractionTest.layout(grid,360,400);
            View tile=grid.findViewWithTag(result.id);
            assertNotNull(tile);
            android.widget.TextView filename=tile.findViewById(R.id.mediaFilename);
            assertNotNull(filename);
            assertEquals(View.GONE,filename.getVisibility());
            android.widget.TextView badge=tile.findViewById(R.id.imageSearchOriginalBadge);
            assertEquals(View.VISIBLE,badge.getVisibility());
            assertEquals("相同",badge.getText().toString());

            View more=ReflectionHelpers.getField(activity,"moreButton");
            assertNotNull(more);
            assertTrue(more.performClick());
            var popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertNotNull(popup);
            assertEquals(5,popup.getMenu().size());
            var select=AssistNavigationTest.item(popup.getMenu(),"选择结果");
            assertTrue(popup.getMenu().performIdentifierAction(select.getItemId(),0));
            assertTrue(grid.images.isSelectionMode());
            assertTrue(grid.performItemClick(tile,0,result.id));
            assertEquals(java.util.Set.of(result.id),grid.images.getSelected());
            assertTrue(activity.findViewById(R.id.btnMoreViewer).performClick());
            var selectionMenu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertTrue(selectionMenu.getMenu().performIdentifierAction(PictureBookmarks.MENU,0));
            TaskUi.quickWriteWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(org.robolectric.shadows.ShadowToast.getTextOfLatestToast(),
                    List.of(result.id),PictureBookmarks.query().ids(db));
            assertEquals(java.util.Set.of(result.id),grid.images.getSelected());
            activity.onBackPressed();
            assertFalse(grid.images.isSelectionMode());
            assertTrue(more.performClick());
            popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertTrue(AssistNavigationTest.item(popup.getMenu(),"在图库中打开当前结果").isEnabled());
            assertEquals("补齐索引",popup.getMenu().getItem(0).getTitle().toString());
            assertNotNull(AssistNavigationTest.item(popup.getMenu(),"设置相似度"));
            var toggle=AssistNavigationTest.item(popup.getMenu(),"切换文件名可见");
            assertNotNull(toggle);
            assertFalse(toggle.isCheckable());
            assertTrue(popup.getMenu().performIdentifierAction(toggle.getItemId(),0));
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(context.getSharedPreferences("display",0).getBoolean("showFilenames",false));
            GalleryInteractionTest.layout(grid,360,400);
            tile=grid.findViewWithTag(result.id);
            assertEquals(View.VISIBLE,tile.findViewById(R.id.mediaFilename).getVisibility());
            assertEquals(result.name,((android.widget.TextView)tile.findViewById(R.id.mediaFilename)).getText().toString());

            assertTrue(more.performClick());
            popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            toggle=AssistNavigationTest.item(popup.getMenu(),"切换文件名可见");
            assertFalse(toggle.isCheckable());
            assertTrue(popup.getMenu().performIdentifierAction(toggle.getItemId(),0));
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse(context.getSharedPreferences("display",0).getBoolean("showFilenames",false));
            GalleryInteractionTest.layout(grid,360,400);
            tile=grid.findViewWithTag(result.id);
            assertEquals(View.GONE,tile.findViewById(R.id.mediaFilename).getVisibility());
        }
    }

    @Test @Config(sdk=34,qualifiers="zh-rCN-w320dp-h650dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void cropResetsTheCopiesTabUntilTheWholeImageIsRestored() throws Exception {
        Models.MediaItem query=readableImage("crop-tab","Pictures/A/");
        assertTrue(index.save(query,features("crop-sha",0)));
        Intent intent=new Intent(context,ImageSearchActivity.class).putExtra("imageSearchSource",query.id);
        try (var host=Robolectric.buildActivity(ImageSearchActivity.class,intent).setup().visible()) {
            var a=host.get();settleSearch(a);
            View root=a.getWindow().getDecorView();
            android.widget.Button copies=ReflectionHelpers.getField(a,"copiesButton");
            copies.performClick();assertTrue(copies.isSelected());
            recordSearch(a,"copies",320,650);
            ActivitySmokeTest.text(root,"框选区域").performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            var selector=(ImageSearchPreview)findByContentDescription(dialog.getWindow().getDecorView(),
                    a.getString(R.string.image_crop_hint));
            selector.show(ReflectionHelpers.getField(a,"preview"),new RectF(.04f,.05f,.96f,.95f),true);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse(dialog.isShowing());
            assertNotNull("missing crop after confirmation",ReflectionHelpers.getField(a,"crop"));
            assertFalse("still selected: "+copies.getText(),copies.isSelected());
            assertFalse("still enabled: "+copies.getText(),copies.isEnabled());
            android.widget.Button similar=ReflectionHelpers.getField(a,"similarButton");
            assertTrue(similar.isSelected());
            settleSearch(a);
            assertFalse(copies.isEnabled());
            recordSearch(a,"crop",320,650);
            host.recreate();a=host.get();settleSearch(a);
            copies=ReflectionHelpers.getField(a,"copiesButton");assertFalse(copies.isEnabled());
            ActivitySmokeTest.text(a.getWindow().getDecorView(),"恢复整图").performClick();
            settleSearch(a);
            assertTrue(copies.isEnabled());assertFalse(copies.isSelected());
            copies.performClick();assertTrue(copies.isSelected());
        }
    }

    @Test @Config(sdk=34,qualifiers="zh-rCN-w360dp-h740dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void deepLookupTraversesUnindexedNeighborsAt256Through300() throws Exception {
        context.getSharedPreferences("display",0).edit().putString("theme","light").commit();
        Models.MediaItem query=readableImage("byte-query","Pictures/A/");
        List<Long> wanted=new java.util.ArrayList<>();
        var sql=db.getWritableDatabase();sql.beginTransaction();
        try{
            for(int n=1;n<=300;n++){
                var item=readableImage("byte-copy-"+n,"Pictures/B/");
                if(n==256||n==257||n==300)wanted.add(item.id);
                else try(var bytes=new java.io.RandomAccessFile(new File(Uri.parse(item.uri).getPath()),"rw")){
                    bytes.seek(0);bytes.write(0);
                }
            }
            var hidden=readableImage("byte-hidden","Pictures/B/");
            sql.execSQL("UPDATE media SET hidden=1 WHERE id="+hidden.id);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        Intent intent=new Intent(context,ImageSearchActivity.class).putExtra("imageSearchSource",query.id);
        try(var host=Robolectric.buildActivity(ImageSearchActivity.class,intent).setup().visible()){
            var a=host.get();settleSearch(a);
            List<ImageSearchEngine.Hit> fast=ReflectionHelpers.getField(a,"allMatches");
            assertEquals(List.of(wanted.get(0)),fast.stream().map(h->h.media().id).toList());
            var deep=ActivitySmokeTest.text(a.getWindow().getDecorView(),"深入查找");
            assertNotNull(deep);
            recordSearch(a,"quick",360,740);
            CountDownLatch pending=new CountDownLatch(1);
            ExecutorService worker=ReflectionHelpers.getField(a,"searchWorker");
            worker.submit(()->{pending.await(8,TimeUnit.SECONDS);return null;});
            try{
                deep.performClick();
                assertEquals("取消查找",((android.widget.TextView)deep).getText().toString());
                recordSearch(a,"running",360,740);
                deep.performClick();
                assertSame(fast,ReflectionHelpers.getField(a,"allMatches"));
                assertEquals("深入查找",((android.widget.TextView)deep).getText().toString());
            }finally{pending.countDown();}
            settleSearch(a);
            assertSame(fast,ReflectionHelpers.getField(a,"allMatches"));
            deep.performClick();settleSearch(a);
            List<ImageSearchEngine.Hit> full=ReflectionHelpers.getField(a,"allMatches");
            assertEquals(wanted,full.stream().map(h->h.media().id).toList());
            recordSearch(a,"full",360,740);
            for(var hit:full)assertEquals("文件内容一致",hit.evidence());
            ImageSearchEngine.awaitHashBackfillForTest();
            assertEquals(0,index.coverage(all).ready());
        }
    }

    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void cropDialogOmitsDragHintNote() throws Exception {
        Models.MediaItem query=readableImage("crop-clean","Pictures/A/");
        assertTrue(index.save(query,features("crop-sha",0)));
        Intent intent=new Intent(context,ImageSearchActivity.class).putExtra("imageSearchSource",query.id);
        try (ActivityController<ImageSearchActivity> host=Robolectric.buildActivity(ImageSearchActivity.class,intent).setup().visible()) {
            ImageSearchActivity activity=host.get();
            settleSearch(activity);
            View cropButton=ActivitySmokeTest.text(activity.getWindow().getDecorView(),"框选区域");
            assertNotNull(cropButton);
            assertTrue(cropButton.performClick());
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());
            View decor=dialog.getWindow().getDecorView();
            assertNull(ActivitySmokeTest.text(decor,activity.getString(R.string.image_crop_hint)));
            assertNotNull(findByContentDescription(decor,activity.getString(R.string.image_crop_hint)));
            dialog.dismiss();
        }
    }

    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void resultGalleryOverflowMenuPutsLocateQueryFirstAndSmoothScrollsToTopRow() throws Exception {
        context.getSharedPreferences("display",0).edit()
                .putString("sort","name")
                .putBoolean("sortAscending",true)
                .putString("dateGrouping","none")
                .putInt("columns",3)
                .commit();
        List<Long> ids=new java.util.ArrayList<>();
        Models.MediaItem query=null,nearBottom=null;
        for (int i=0;i<36;i++) {
            String stem=String.format(java.util.Locale.ROOT,"img-%02d",i);
            Models.MediaItem item=readableImage(stem,"Pictures/A/");
            ids.add(item.id);
            if (i==16) query=item;
            if (i==34) nearBottom=item;
        }
        assertNotNull(query);
        assertNotNull(nearBottom);
        LibraryQuery snapshot=LibraryQuery.forMediaIds(db,ids);
        Intent intent=new Intent(context,GalleryActivity.class)
                .putExtra("query",snapshot.json())
                .putExtra(GalleryActivity.EXTRA_ORIGINAL_ID,query.id)
                .putExtra("title",context.getString(R.string.image_search_similar_gallery_title));
        try (ActivityController<GalleryActivity> host=Robolectric.buildActivity(GalleryActivity.class,intent).setup().visible()) {
            GalleryActivity activity=host.get();
            PagedGrid pager=ReflectionHelpers.getField(activity,"pager");
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while ((pager==null||!pager.ready()||pager.total<36)&&System.nanoTime()<deadline) {
                Thread.sleep(15);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                pager=ReflectionHelpers.getField(activity,"pager");
            }
            com.animeshelf.app.grid.MediaRecyclerView tiles=activity.findViewById(R.id.grid);
            GalleryInteractionTest.layout(tiles,360,360);
            assertEquals(0,tiles.firstVisibleAdapterPosition());

            View more=activity.findViewById(R.id.btnSelect);
            assertTrue(more.performClick());
            var popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertNotNull(popup);
            assertEquals("更改视图",popup.getMenu().getItem(0).getTitle().toString());
            assertNotNull(popup.getMenu().findItem(36));
            assertEquals("定位查询图",popup.getMenu().findItem(36).getTitle().toString());
            assertEquals(2,popup.getMenu().findItem(36).getGroupId());

            assertTrue(popup.getMenu().performIdentifierAction(36,0));
            assertTrue("Expected smooth scroll animation to start",tiles.isSmoothScrolling());
            for (int step=0;step<60&&tiles.isSmoothScrolling();step++) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(32,TimeUnit.MILLISECONDS);
                GalleryInteractionTest.layout(tiles,360,360);
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse("Smooth scroll should complete",tiles.isSmoothScrolling());
            int first=tiles.firstVisibleAdapterPosition();
            int last=tiles.lastVisibleAdapterPosition();
            assertTrue("Query item row should be first visible row (row start=15), got first="+first,
                    first>=15&&first<=16);
            assertTrue("Query item should be visible",16>=first&&16<=last);
        }

        // Near-bottom query image with too few items below to reach row 1 still smoothly scrolls into view.
        Intent bottomIntent=new Intent(context,GalleryActivity.class)
                .putExtra("query",snapshot.json())
                .putExtra(GalleryActivity.EXTRA_ORIGINAL_ID,nearBottom.id)
                .putExtra("title",context.getString(R.string.image_search_copies_gallery_title));
        try (ActivityController<GalleryActivity> host=Robolectric.buildActivity(GalleryActivity.class,bottomIntent).setup().visible()) {
            GalleryActivity activity=host.get();
            PagedGrid pager=ReflectionHelpers.getField(activity,"pager");
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while ((pager==null||!pager.ready()||pager.total<36)&&System.nanoTime()<deadline) {
                Thread.sleep(15);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                pager=ReflectionHelpers.getField(activity,"pager");
            }
            com.animeshelf.app.grid.MediaRecyclerView tiles=activity.findViewById(R.id.grid);
            GalleryInteractionTest.layout(tiles,360,360);
            View more=activity.findViewById(R.id.btnSelect);
            assertTrue(more.performClick());
            var popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertTrue(popup.getMenu().performIdentifierAction(36,0));
            assertTrue(tiles.isSmoothScrolling());
            for (int step=0;step<60&&tiles.isSmoothScrolling();step++) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(32,TimeUnit.MILLISECONDS);
                GalleryInteractionTest.layout(tiles,360,360);
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            int first=tiles.firstVisibleAdapterPosition();
            int last=tiles.lastVisibleAdapterPosition();
            assertTrue("Near-bottom query item (34) should be visible in ["+first+","+last+"]",34>=first&&34<=last);
        }

        // Ordinary gallery without EXTRA_ORIGINAL_ID does NOT show "定位查询图".
        Intent normal=new Intent(context,GalleryActivity.class)
                .putExtra("query",snapshot.json())
                .putExtra("title","普通图库");
        try (ActivityController<GalleryActivity> host=Robolectric.buildActivity(GalleryActivity.class,normal).setup().visible()) {
            GalleryActivity activity=host.get();
            PagedGrid pager=ReflectionHelpers.getField(activity,"pager");
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while ((pager==null||!pager.ready())&&System.nanoTime()<deadline) {
                Thread.sleep(15);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                pager=ReflectionHelpers.getField(activity,"pager");
            }
            View more=activity.findViewById(R.id.btnSelect);
            assertTrue(more.performClick());
            var popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertNotNull(popup);
            assertEquals("更改视图",popup.getMenu().getItem(0).getTitle().toString());
            for (int i=0;i<popup.getMenu().size();i++) {
                assertNotEquals("定位查询图",popup.getMenu().getItem(i).getTitle().toString());
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }

    static View findByContentDescription(View root,String desc) {
        if (root==null) return null;
        if (desc.equals(root.getContentDescription())) return root;
        if (root instanceof android.view.ViewGroup group) {
            for (int i=0;i<group.getChildCount();i++) {
                View found=findByContentDescription(group.getChildAt(i),desc);
                if (found!=null) return found;
            }
        }
        return null;
    }

    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void chooseImageUsesLibraryFoldersAndReturnsPickedImage() throws Exception {
        Models.MediaItem query=readableImage("folder-source");
        Models.MediaItem video=image("only-video","Movies/VideoOnly/");
        db.getWritableDatabase().execSQL("UPDATE media SET is_video=1 WHERE id=?",new Object[]{video.id});
        try (ActivityController<ImageSearchActivity> host=Robolectric.buildActivity(ImageSearchActivity.class).setup()) {
            ImageSearchActivity activity=host.get();
            View choose=ActivitySmokeTest.text(activity.getWindow().getDecorView(),"选图");
            assertNotNull(choose);
            choose.performClick();
            var request=Shadows.shadowOf(activity).getNextStartedActivityForResult();
            assertEquals(ImageSearchPickerActivity.class.getName(),request.intent.getComponent().getClassName());
            try (ActivityController<ImageSearchPickerActivity> pickerHost=Robolectric
                    .buildActivity(ImageSearchPickerActivity.class,request.intent).setup().visible()) {
                ImageSearchPickerActivity picker=pickerHost.get();
                FolderBrowser folders=ReflectionHelpers.getField(picker,"folders");
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                while (folders.adapter.getCount()==0 && System.nanoTime()<deadline) {
                    Thread.sleep(15);
                    Shadows.shadowOf(Looper.getMainLooper()).idle();
                }
                assertEquals(1,folders.adapter.getCount());
                assertEquals("primary|Pictures/A",folders.adapter.getItem(0).path);
                pickerHost.windowFocusChanged(true);
                GalleryInteractionTest.layout(folders.grid,360,400);
                tapTile(folders.grid,folders.grid.getChildAt(0));
                ExecutorService pickerWorker=ReflectionHelpers.getField(picker,"worker");
                pickerWorker.submit(()->{}).get(5,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                ImageSearchGrid images=ReflectionHelpers.getField(picker,"grid");
                assertEquals(1,images.images.getCount());
                GalleryInteractionTest.layout(images,360,400);
                tapTile(images,images.getChildAt(0));
                assertEquals(android.app.Activity.RESULT_OK,Shadows.shadowOf(picker).getResultCode());
                Intent returned=Shadows.shadowOf(picker).getResultIntent();
                assertEquals(query.id,returned.getLongExtra(ImageSearchPickerActivity.IMAGE_ID,0));
                activity.onActivityResult(request.requestCode,android.app.Activity.RESULT_OK,returned);
                settleSearch(activity);
                assertNotNull(ActivitySmokeTest.text(activity.getWindow().getDecorView(),"选图"));
            }
        }
    }

    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void cropCanMoveResizeRedrawAndCancel() {
        ImageSearchPreview view=new ImageSearchPreview(context);
        android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(200,200,android.graphics.Bitmap.Config.ARGB_8888);
        view.show(image,null,true);
        view.layout(0,0,200,200);
        view.draw(new android.graphics.Canvas(image));
        dragCrop(view,20,20,120,120,MotionEvent.ACTION_UP);
        assertEquals(new RectF(.1f,.1f,.6f,.6f),view.region());
        dragCrop(view,70,70,170,170,MotionEvent.ACTION_UP);
        RectF moved=view.region();
        assertEquals(.5f,moved.width(),.0001f);
        assertEquals(.5f,moved.height(),.0001f);
        assertEquals(1f,moved.right,.0001f);
        assertEquals(1f,moved.bottom,.0001f);
        dragCrop(view,100,100,60,80,MotionEvent.ACTION_UP);
        assertEquals(.3f,view.region().left,.0001f);
        assertEquals(.4f,view.region().top,.0001f);
        RectF resized=view.region();
        dragCrop(view,60,140,100,140,MotionEvent.ACTION_CANCEL);
        assertEquals(resized,view.region());
        dragCrop(view,10,10,40,50,MotionEvent.ACTION_UP);
        assertEquals(new RectF(.05f,.05f,.2f,.25f),view.region());
    }

    @Test public void cropPreviewWrapsBothWideAndTallImages() {
        ImageSearchPreview view=new ImageSearchPreview(context);
        int limit=View.MeasureSpec.makeMeasureSpec(300,View.MeasureSpec.AT_MOST);
        for (int[] shape:new int[][]{{400,100},{100,400}}) {
            android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(shape[0],shape[1],android.graphics.Bitmap.Config.ARGB_8888);
            view.show(image,null,true);
            view.measure(limit,limit);
            assertTrue(view.getMeasuredWidth()>0&&view.getMeasuredHeight()>0);
            assertTrue(Math.abs(view.getMeasuredWidth()*shape[1]-view.getMeasuredHeight()*shape[0])<=Math.max(shape[0],shape[1]));
        }
    }

    @Test public void comparisonMarksOnlyFileSizeWhenDimensionsMatch() {
        Models.MediaItem first=image("larger","Pictures/A/"),second=image("smaller","Pictures/B/");
        first.size=2049;
        second.size=2048;
        try (var host=Robolectric.buildActivity(ImageSearchActivity.class).setup()) {
            android.text.Spanned meta=ReflectionHelpers.callInstanceMethod(host.get(),"comparisonMeta",
                    ReflectionHelpers.ClassParameter.from(Models.MediaItem.class,first),
                    ReflectionHelpers.ClassParameter.from(Models.MediaItem.class,second),
                    ReflectionHelpers.ClassParameter.from(int.class,android.graphics.Color.RED));
            assertFalse(meta.toString().contains("较大"));
            assertFalse(meta.toString().contains("较小"));
            assertTrue(meta.toString().contains(java.text.NumberFormat.getIntegerInstance().format(first.size)+" B"));
            android.text.style.StyleSpan[] spans=meta.getSpans(0,meta.length(),android.text.style.StyleSpan.class);
            assertEquals(1,spans.length);
            assertTrue(meta.getSpanStart(spans[0])>meta.toString().indexOf(" · "));
        }
    }

    private static void dragCrop(ImageSearchPreview view,int x,int y,int endX,int endY,int action) {
        long time=SystemClock.uptimeMillis();
        for (int eventType:new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_MOVE,action}) {
            boolean down=eventType==MotionEvent.ACTION_DOWN;
            MotionEvent event=MotionEvent.obtain(time,time,eventType,down?x:endX,down?y:endY,0);
            try { assertTrue(view.onTouchEvent(event)); } finally { event.recycle(); }
        }
    }

    private static void tapTile(android.view.ViewGroup grid,View tile) {
        assertNotNull(tile);
        float x=tile.getLeft()+tile.getWidth()/2f,y=tile.getTop()+tile.getHeight()/2f;
        long time=SystemClock.uptimeMillis();
        MotionEvent down=MotionEvent.obtain(time,time,MotionEvent.ACTION_DOWN,x,y,0);
        MotionEvent up=MotionEvent.obtain(time,time+30,MotionEvent.ACTION_UP,x,y,0);
        try {
            assertTrue(grid.dispatchTouchEvent(down));
            assertTrue(grid.dispatchTouchEvent(up));
        } finally { down.recycle();up.recycle(); }
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(300,TimeUnit.MILLISECONDS);
    }

    private Models.MediaItem readableImage(String name) throws Exception {
        return readableImage(name,"Pictures/A/");
    }

    private Models.MediaItem readableImage(String name,String directory) throws Exception {
        File file=File.createTempFile(name,".jpg",context.getCacheDir());
        try (InputStream sample=getClass().getResourceAsStream("/plain.jpg")) {
            assertNotNull(sample);
            Files.copy(sample,file.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        Models.MediaItem media=new Models.MediaItem();
        media.name=name+".jpg";
        // Uri.fromFile encodes Windows drive paths with literal backslashes.
        // Mirror the slash-separated file URI the Android permission guard receives.
        media.uri=File.separatorChar=='\\'?file.toURI().toASCIIString():Uri.fromFile(file).toString();
        media.relativePath=directory;
        media.dateModified=file.lastModified();
        media.size=file.length();
        media.width=200;
        media.height=200;
        return db.getMedia(db.upsertMedia(media));
    }

    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void emptyResultGuidanceDistinguishesEmptyLibraryIncompleteIndexAndHighSimilarity() throws Exception {
        // 1) Empty library -> shows "图库暂无可搜图片"
        try (ActivityController<ImageSearchActivity> emptyHost=Robolectric.buildActivity(ImageSearchActivity.class).setup()) {
            ImageSearchActivity activity=emptyHost.get();
            settleSearch(activity);
            android.widget.TextView status=ReflectionHelpers.getField(activity,"resultsStatus");
            assertEquals(View.VISIBLE,status.getVisibility());
            assertEquals("图库暂无可搜图片",status.getText().toString());
        }

        // 2) Incomplete index (query indexed, candidate unindexed) -> guides "更多选项 → 补齐索引"
        Models.MediaItem query=readableImage("guide-query","Pictures/A/");
        Models.MediaItem unindexed=image("unindexed-other","Pictures/B/");
        assertTrue(index.save(query,features("guide-sha",0)));
        Intent intent=new Intent(context,ImageSearchActivity.class).putExtra("imageSearchSource",query.id);
        try (ActivityController<ImageSearchActivity> incompleteHost=Robolectric.buildActivity(ImageSearchActivity.class,intent).setup()) {
            ImageSearchActivity activity=incompleteHost.get();
            settleSearch(activity);
            android.widget.TextView status=ReflectionHelpers.getField(activity,"resultsStatus");
            assertEquals(View.VISIBLE,status.getVisibility());
            assertTrue("Expected incomplete-index guidance, got: "+status.getText(),
                    status.getText().toString().contains("更多选项 → 补齐索引"));
        }

        // 3) Fully indexed, HIGH similarity yields no matches while lower threshold has hits -> guides lowering similarity
        assertTrue(index.save(unindexed,features("balanced-sha",0xffaabbcc,105,65)));
        context.getSharedPreferences("imageSearch",0).edit().putString("similarity","HIGH").commit();
        try (ActivityController<ImageSearchActivity> highHost=Robolectric.buildActivity(ImageSearchActivity.class,intent).setup()) {
            ImageSearchActivity activity=highHost.get();
            settleSearch(activity);
            android.widget.TextView status=ReflectionHelpers.getField(activity,"resultsStatus");
            assertEquals(View.VISIBLE,status.getVisibility());
            assertTrue("Expected lower-similarity guidance, got: "+status.getText(),
                    status.getText().toString().contains("调低"));
            View indexStatus=ReflectionHelpers.getField(activity,"indexStatus");
            assertFalse("Index count badge must remain read-only",indexStatus.isClickable());
        }
    }

    @Test public void liveIndexProgressKeepsPreviousCoverageSeparateFromNewIndices() throws Exception {
        String token="live-index-progress";
        String scope=new LibraryQuery().json();
        ModelTasks tasks=new ModelTasks(db);
        tasks.start(ModelTasks.IMAGE_SEARCH,token,scope);
        tasks.progress(token,1,0,5);
        ImageSearchService.liveToken=token;
        ReflectionHelpers.setStaticField(ImageSearchService.class,"liveProgress",
                new ImageSearchService.Progress(token,scope,new ImageSearchIndex.Coverage(5,3),1,0));
        try (ActivityController<ImageSearchActivity> host=Robolectric.buildActivity(ImageSearchActivity.class).setup()) {
            ImageSearchActivity activity=host.get();
            settleSearch(activity);
            android.widget.TextView progress=ReflectionHelpers.getField(activity,"indexProgress");
            assertEquals(View.VISIBLE,progress.getVisibility());
            assertEquals(activity.getString(R.string.image_search_index_progress,3,5,1)+" · 正在扫描",progress.getText().toString());
        } finally {
            ImageSearchService.liveToken=null;
            ReflectionHelpers.setStaticField(ImageSearchService.class,"liveProgress",null);
        }
    }

    private static void recordSearch(ImageSearchActivity activity,String name,int width,int height)throws Exception{
        String directory=System.getProperty("reviewScreens");
        if(directory==null)return;
        View root=activity.findViewById(android.R.id.content);
        GalleryInteractionTest.layout(root,width,height);
        root.getViewTreeObserver().dispatchOnPreDraw();
        android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(width,height,android.graphics.Bitmap.Config.ARGB_8888);
        root.draw(new android.graphics.Canvas(image));
        var file=new File(directory,"image-search-"+name+".png");file.getParentFile().mkdirs();
        try(var output=new java.io.FileOutputStream(file)){
            assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,output));
        }finally{image.recycle();}
    }

    private static void settleSearch(ImageSearchActivity activity) throws Exception {
        ExecutorService meta=ReflectionHelpers.getField(activity,"metaWorker");
        ExecutorService search=ReflectionHelpers.getField(activity,"searchWorker");
        for (int i=0;i<3;i++) {
            meta.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            search.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }

    @Test public void localSearchUsesOverlapVectorsAndIgnoresEmptyLetterbox() {
        float[][][] tokens=new float[1][257][384];
        tokens[0][0][0]=1;
        for (int i=1;i<257;i++) tokens[0][i][1]=1;
        try {
            byte[] features=ImageSearchModel.dinoTokens(tokens,new RectF(0,0,224,224));
            byte[] altered=features.clone();
            altered[0]=0;
            altered[2]=127;
            assertEquals(0,ImageSearchEngine.dino(features,altered,false),.01);
            assertEquals(1,ImageSearchEngine.dino(features,altered,true),.01);
            byte[] thin=ImageSearchModel.dinoTokens(tokens,new RectF(111,0,113,224));
            assertEquals(0,thin[ImageSearchModel.DIMS+1]);
        } catch (java.io.IOException impossible) {
            throw new AssertionError(impossible);
        }
    }

    @Test public void explicitScopeIsNormalizedAndRestored() {
        LibraryQuery scope=new LibraryQuery();scope.mode="folder";scope.descendants=true;scope.folder="primary|Pictures/A";
        Intent intent=new Intent(context,ImageSearchActivity.class).putExtra("imageSearchScope",scope.json());
        try (ActivityController<ImageSearchActivity> controller=Robolectric.buildActivity(ImageSearchActivity.class,intent).setup()) {
            LibraryQuery activeScope=ReflectionHelpers.getField(controller.get(),"scope");
            assertEquals(ImageSearchIndex.searchScope(scope).json(),activeScope.json());
            Bundle saved=new Bundle();
            controller.get().onSaveInstanceState(saved);
            try (ActivityController<ImageSearchActivity> restored=Robolectric.buildActivity(ImageSearchActivity.class,intent).setup(saved)) {
                activeScope=ReflectionHelpers.getField(restored.get(),"scope");
                assertEquals(ImageSearchIndex.searchScope(scope).json(),activeScope.json());
            }
        }
    }

    @Test public void thumbnailSelectionMenuOpensImageSearchOnlyForOneAvailableImage() {
        Models.MediaItem first=image("source","Pictures/A/"),second=image("other","Pictures/A/"),
                unavailable=image("offline-source","Pictures/A/");
        db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{unavailable.id});
        LibraryQuery folder=new LibraryQuery();
        folder.mode="folder";
        folder.folder="primary|Pictures/A";
        folder.descendants=true;
        List<Long> selected=new java.util.ArrayList<>(List.of(first.id,second.id));
        try (ActivityController<android.app.Activity> host=Robolectric.buildActivity(android.app.Activity.class).setup()) {
            android.app.Activity activity=host.get();
            android.widget.LinearLayout bar=SelectionUi.bar(activity,()->selected,()->folder,()->{});
            activity.setContentView(bar);
            View more=bar.findViewById(R.id.btnMoreViewer);
            assertTrue(more.performClick());
            var menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            for(int id:new int[]{6,8,9,11,15})assertNull("single-only action "+id,menu.getMenu().findItem(id));
            assertTrue(menu.getMenu().findItem(14).isEnabled());
            menu.dismiss();
            assertNull(Shadows.shadowOf(activity).getNextStartedActivity());

            selected.clear();
            selected.add(unavailable.id);
            assertTrue(more.performClick());
            menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            // Since 3.3.7, an offline selection has a dedicated, restricted menu.
            assertTrue(AssistNavigationTest.item(menu.getMenu(),"重新检查所选媒体").isEnabled());
            assertNull(menu.getMenu().findItem(11));
            assertNull(menu.getMenu().findItem(15));
            for(int i=0;i<menu.getMenu().size();i++)
                assertNotEquals("以图搜图",menu.getMenu().getItem(i).getTitle().toString());
            assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
            menu.dismiss();

            selected.clear();
            selected.add(first.id);
            assertTrue(more.performClick());
            menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            var search=AssistNavigationTest.item(menu.getMenu(),"以图搜图");
            assertNull(menu.getMenu().findItem(15));
            assertEquals("加入普通相册",menu.getMenu().findItem(R.id.btnAddAlbum).getTitle().toString());
            assertTrue(search.isEnabled());
            assertTrue(menu.getMenu().performIdentifierAction(search.getItemId(),0));
            Intent opened=Shadows.shadowOf(activity).getNextStartedActivity();
            assertNotNull(opened);
            assertEquals(ImageSearchActivity.class.getName(),opened.getComponent().getClassName());
            assertEquals(first.id,opened.getLongExtra("imageSearchSource",0));
            assertFalse(opened.hasExtra("imageSearchScope"));
        }
    }

    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void parallelExactByteSearchFindsAllCopiesAndBackfillsMediaHash() throws Exception {
        Models.MediaItem query=readableImage("exact-par-q","Pictures/Origin/");
        List<Models.MediaItem> copies=new java.util.ArrayList<>();
        for (int i=0;i<6;i++) {
            Models.MediaItem copy=readableImage("exact-par-copy-"+i,"Pictures/Copies/");
            assertTrue(copy.hash==null || copy.hash.isEmpty());
            copies.add(copy);
        }
        // None are indexed; >= 4 same-size candidates exercises 4-thread parallel SHA-256 + async media.hash backfill.
        ImageSearchEngine engine=new ImageSearchEngine(context);
        List<ImageSearchEngine.Hit> hits=engine.search(Uri.parse(query.uri),query.id,null,all,()->false);
        assertEquals(copies.size(),hits.size());
        for (ImageSearchEngine.Hit hit:hits) {
            assertTrue(hit.same());
            assertEquals("文件内容一致",hit.evidence());
        }
        ImageSearchEngine.awaitHashBackfillForTest();
        String expectedSha=StorageAccess.hash(context,Uri.parse(query.uri),()->false,new byte[64*1024]);
        for (Models.MediaItem copy:copies) {
            assertEquals("Expected async media.hash backfill for "+copy.name,
                    expectedSha,db.getMedia(copy.id).hash);
        }
    }

    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void parallelLocalAlignmentUsesDiskThumbnailCacheAndPreservesResults() throws Exception {
        // Create textured PNGs so local corner alignment produces real keypoints.
        int w=360,h=360;
        int[] rgb=new int[w*h];
        java.util.Random rng=new java.util.Random(4242L);
        for (int y=0;y<h;y++) {
            for (int x=0;x<w;x++) {
                int block=(((x/12)^(y/12))&1)==0?215:35;
                int n=rng.nextInt(30);
                rgb[y*w+x]=0xff000000|((Math.min(255,block+n))<<16)|((Math.min(255,(block^0x33)+n))<<8)|((x*2+y*3)&0xff);
            }
        }
        android.graphics.Bitmap srcBmp=android.graphics.Bitmap.createBitmap(rgb,w,h,android.graphics.Bitmap.Config.ARGB_8888);
        File qFile=File.createTempFile("align-q-",".png",context.getCacheDir());
        try (java.io.FileOutputStream out=new java.io.FileOutputStream(qFile)) {
            assertTrue(srcBmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out));
        }
        Models.MediaItem query=new Models.MediaItem();
        query.name="align-q.png";
        query.uri=Uri.fromFile(qFile).toString();
        query.relativePath="Pictures/A/";
        query.dateModified=qFile.lastModified();
        query.size=qFile.length();
        query.width=w;
        query.height=h;
        query=db.getMedia(db.upsertMedia(query));

        VisualFingerprint qFp=new VisualFingerprint(new VisualFingerprint.Frame(w,h,rgb));
        byte[] dino=new byte[ImageSearchModel.DIMS*ImageSearchModel.BLOCKS];
        byte[] sscd=new byte[ImageSearchIndex.SSCD_DIMS];
        rng.nextBytes(dino);
        rng.nextBytes(sscd);
        assertTrue(index.save(query,new ImageSearchIndex.Features("sha-align-q",qFp.summary(),qFp.local(),dino,sscd)));

        // Create 4 candidates that require alignment (tweaked pixel hash byte so !f.identical()).
        byte[] tweakedSummary=qFp.summary().clone();
        tweakedSummary[0]^=0x55;
        List<Long> candIds=new java.util.ArrayList<>();
        ThumbnailLoader loader=ThumbnailLoader.get(context);
        for (int i=0;i<4;i++) {
            File cFile=File.createTempFile("align-c-"+i+"-",".png",context.getCacheDir());
            Files.copy(qFile.toPath(),cFile.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Models.MediaItem cand=new Models.MediaItem();
            cand.name="align-c-"+i+".png";
            cand.uri=Uri.fromFile(cFile).toString();
            cand.relativePath="Pictures/B/";
            cand.dateModified=cFile.lastModified()+i;
            cand.size=cFile.length();
            cand.width=w;
            cand.height=h;
            cand=db.getMedia(db.upsertMedia(cand));
            candIds.add(cand.id);
            assertTrue(index.save(cand,new ImageSearchIndex.Features("sha-align-c-"+i,tweakedSummary,qFp.local(),dino,sscd)));
            // Pre-populate a 480px WebP disk thumbnail for candidate 0 to exercise fast thumbnail decode path.
            if (i==0) {
                String key=cand.uri+"@480@"+ThumbnailLoader.mediaVersion(cand);
                String cacheName=ReflectionHelpers.callStaticMethod(ThumbnailLoader.class,"cacheName",
                        ReflectionHelpers.ClassParameter.from(String.class,cand.uri),
                        ReflectionHelpers.ClassParameter.from(String.class,key));
                File thumbFile=loader.cacheFile(cacheName);
                File parent=thumbFile.getParentFile();
                if (parent!=null) parent.mkdirs();
                try (java.io.FileOutputStream out=new java.io.FileOutputStream(thumbFile)) {
                    assertTrue(srcBmp.compress(android.graphics.Bitmap.CompressFormat.WEBP,90,out));
                }
                assertNotNull("Expected ThumbnailLoader to locate >=320px disk thumbnail",
                        loader.existingDiskThumbnail(cand,320));
            }
        }
        srcBmp.recycle();

        ImageSearchEngine engine=new ImageSearchEngine(context);
        List<ImageSearchEngine.Hit> hits=engine.search(Uri.parse(query.uri),query.id,null,all,()->false);
        assertEquals(4,hits.size());
        for (ImageSearchEngine.Hit hit:hits) {
            assertTrue(candIds.contains(hit.media().id));
            assertNotNull(hit.queryBox());
            assertNotNull(hit.matchBox());
        }
    }
}
