package com.animeshelf.app;

import android.net.Uri;
import java.io.File;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class PictureBookmarksTest {
    private LibraryDatabaseTest f;
    private AppDatabase db;
    private LibraryQuery q;
    private PictureBookmarks.Scope scope;
    @Before public void setup() throws Exception{
        f=new LibraryDatabaseTest();f.setup();db=f.db;
        org.robolectric.Shadows.shadowOf((android.app.Application)f.context).grantPermissions(android.Manifest.permission.READ_MEDIA_IMAGES);
        q=PictureBookmarks.query();
        scope=PictureBookmarks.scope(f.context);
    }
    @After public void close(){
        org.robolectric.Shadows.shadowOf((android.app.Application)f.context).denyPermissions(android.Manifest.permission.READ_MEDIA_IMAGES);
        f.close();
    }
    @Test public void revocationDoesNotExposeOrRemoveAnInaccessibleBookmark()throws Exception{
        var item=f.media("allowed.png");
        db.getWritableDatabase().execSQL("UPDATE media SET uri='content://media/external_primary/images/media/78' WHERE id="+item.id);
        assertEquals(1,save(List.of(item.id),true).changed());
        var app=org.robolectric.Shadows.shadowOf((android.app.Application)f.context);
        app.denyPermissions(android.Manifest.permission.READ_MEDIA_IMAGES);
        assertTrue(q.ids(db).isEmpty());assertNull(PictureBookmarks.card(db).cover());
        assertEquals(0,PictureBookmarks.snapshot(db).count());assertEquals(1,save(List.of(item.id),false).skipped());
        app.grantPermissions(android.Manifest.permission.READ_MEDIA_IMAGES);
        assertEquals(List.of(item.id),q.ids(db));
    }
    private PictureBookmarks.Result save(List<Long> ids,boolean add)throws Exception{
        return PictureBookmarks.apply(db,scope,ids,null,add);
    }
    @Test public void singleMemberDoesNotExpandAndDuplicateDoesNotMoveOrDirtyTheLibrary()throws Exception{
        var a=f.media("a.jpg");var b=f.media("b.jpg");var c=f.media("c.png");
        long stack=new StackRepository(db).group(List.of(a.id,b.id),null);
        db.setRating(a.id,4);db.setFavorite(b.id,true);db.addTagToMedia(a.id,"原标签","MANUAL",1);
        long rev=LibrarySchema.readLibraryRevision(db.getReadableDatabase());
        var job=new SidecarManager(f.context,db).job(a.id);
        assertEquals(1,save(List.of(b.id,b.id),true).changed());
        assertEquals(List.of(b.id),q.ids(db));
        save(List.of(c.id),true);
        assertEquals(1,save(List.of(b.id),true).existing());
        assertEquals(List.of(c.id,b.id),q.ids(db));
        q.foldStacks=true;
        assertEquals(List.of(c.id,b.id),q.ids(db));
        assertEquals(2,PictureBookmarks.card(db).count());
        assertTrue(Bookmarks.rows(db.getReadableDatabase()).isEmpty());
        assertEquals(1,save(List.of(b.id),false).changed());
        assertEquals(List.of(c.id),q.ids(db));
        assertTrue(db.getMedia(b.id).favorite);
        assertEquals(4,db.getMedia(a.id).rating);
        assertEquals(stack,db.getMedia(a.id).stackId);
        assertEquals(1,db.getTagsForMedia(a.id).size());
        assertEquals(job.revision,new SidecarManager(f.context,db).job(a.id).revision);
        assertEquals(rev,LibrarySchema.readLibraryRevision(db.getReadableDatabase()));
    }
    @Test public void replacedAndPurgedItemsCannotAcquireABookmarkByReusingTheUriOrId()throws Exception{
        var a=f.media("a.jpg");var b=f.media("b.jpg");
        save(List.of(a.id,b.id),true);
        var old=PictureBookmarks.proofs(List.of(a));
        a.size++;a.dateModified++;db.upsertMedia(a);
        var sql=db.getWritableDatabase();
        sql.delete("media","id=?",new String[]{""+b.id});
        sql.execSQL("INSERT INTO media(id,uri,name) VALUES(?,?,?)",new Object[]{b.id,b.uri,b.name});
        assertTrue(q.ids(db).isEmpty());
        assertEquals(1,PictureBookmarks.apply(db,scope,List.of(a.id),old,true).skipped());
        FileJobs.invalidateLibrary(f.context);
        assertThrows(java.io.IOException.class,()->save(List.of(b.id),true));
        assertTrue(q.ids(db).isEmpty());
    }
    @Test public void backupTwicePreservesTheBookmarkAndAlbumBookmarkOrder()throws Exception{
        var item=f.media("backup.png");
        long album=db.createAlbum("天空",null,false,null);
        var a=new LibraryQuery();a.mode="album";a.id=album;
        var sql=db.getWritableDatabase();
        sql.execSQL("INSERT INTO bookmarks(name,spec) VALUES('云',?)",new Object[]{a.json()});
        save(List.of(item.id),true);
        File zip=new File(f.directory,"example.zip");
        LibraryBackup.export(f.context,Uri.fromFile(zip));
        for(int round=0;round<2;round++){
            var stage=LibraryBackup.inspect(f.context,Uri.fromFile(zip));
            try{LibraryBackup.restore(f.context,stage);}finally{LibraryBackup.discardStage(f.context,stage);}
            assertEquals(1,f.scalar("SELECT COUNT(*) FROM picture_bookmarks"));
            var bookmarks=Bookmarks.rows(db.getReadableDatabase());
            assertEquals(1,bookmarks.size());assertEquals("云",bookmarks.get(0).name());
            assertTrue(q.ids(db).isEmpty());
            db.getWritableDatabase().execSQL("UPDATE media SET offline=0");
            assertEquals(List.of(item.id),q.ids(db));
        }
    }
    private static void drainViewer(ViewerActivity viewer)throws Exception{
        java.util.concurrent.ExecutorService io=org.robolectric.util.ReflectionHelpers.getField(viewer,"io");
        for(int i=0;i<3;i++){
            io.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            TaskUi.quickWriteWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        }
    }
    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    public void viewerSixThirtyEightBookmarkIsIndependentOfReviewAndRotation()throws Exception{
        reviewToolbar(320,640,"dark",1.35f);
    }

    @Test @Config(qualifiers="zh-rCN-w680dp-h340dp-land-notnight-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    public void wideReviewKeepsBothActionsReachable()throws Exception{
        reviewToolbar(680,340,"light",1f);
    }

    private void reviewToolbar(int width,int height,String theme,float scale)throws Exception{
        f.context.getSharedPreferences("display",0).edit().putString("theme",theme).commit();
        org.robolectric.RuntimeEnvironment.setFontScale(scale);
        try{
        var sql=db.getWritableDatabase();
        sql.execSQL("WITH RECURSIVE s(i) AS(SELECT 1 UNION ALL SELECT i+1 FROM s WHERE i<2000)"
                +" INSERT INTO media(id,uri,name,width,height) SELECT i,'content://media/external_primary/images/media/'||i,'photo-'||i||'.jpg',1080,1600 FROM s");
        var art=android.graphics.Bitmap.createBitmap(96,144,android.graphics.Bitmap.Config.ARGB_8888);
        try{
            for(int i=626;i<=654;i++){
                art.eraseColor(0xff436681+i*13);
                File image=new File(f.directory,i+".png");
                try(var bytes=new java.io.FileOutputStream(image)){
                    assertTrue(art.compress(android.graphics.Bitmap.CompressFormat.PNG,100,bytes));
                }
                sql.execSQL("UPDATE media SET uri=?,path=?,size=? WHERE id=?",new Object[]{
                        image.toURI().toASCIIString(),image.getAbsolutePath(),image.length(),i});
            }
        }finally{art.recycle();}
        var ids=new ArrayList<Long>();
        for(long i=1;i<=2000;i++)ids.add(i);
        String all=SelectionStore.save(f.context,ids);
        var intent=new android.content.Intent(f.context,ViewerActivity.class).putExtra("readOnlyReview",true)
                .putExtra("selection",all).putExtra("index",637).putExtra(ViewerActivity.REVIEW_SELECTION,all);
        try(var host=org.robolectric.Robolectric.buildActivity(ViewerActivity.class,intent).setup().visible()){
            for(int pass=0;pass<2;pass++){
                var viewer=host.get();
                drainViewer(viewer);
                GalleryInteractionTest.layout(viewer.findViewById(android.R.id.content),width,height);
                android.widget.CheckBox check=org.robolectric.util.ReflectionHelpers.getField(viewer,"reviewCheck");
                android.widget.ImageButton mark=org.robolectric.util.ReflectionHelpers.getField(viewer,"reviewBookmark");
                assertTrue(viewer.viewing(638));
                assertEquals(android.view.View.VISIBLE,mark.getVisibility());
                assertTrue(mark.getRight()<=check.getLeft()&&mark.getWidth()>0&&check.getRight()<=width);
                assertEquals(pass==1,mark.isSelected());
                assertEquals(pass==0,check.isChecked());
                capture(viewer.findViewById(R.id.viewerToolbar),theme+"-review-"+pass);
                if(pass==1){
                    viewer.jumpTo(643);viewer.jumpTo(637);viewer.jumpTo(642);
                    drainViewer(viewer);
                    assertTrue(viewer.viewing(643));assertFalse(mark.isSelected());assertTrue(check.isChecked());
                    viewer.jumpTo(637);drainViewer(viewer);
                    host.pause().stop().start().resume();drainViewer(viewer);
                    assertTrue(viewer.viewing(638));assertTrue(mark.isSelected());assertFalse(check.isChecked());
                    break;
                }
                mark.performClick();drainViewer(viewer);
                assertTrue(mark.isSelected());assertTrue(check.isChecked());
                assertTrue(viewer.viewing(638));
                check.performClick();
                assertFalse(check.isChecked());
                host.recreate();
            }
        }
        assertEquals(List.of(638L),q.ids(db));
        }finally{org.robolectric.RuntimeEnvironment.setFontScale(1f);}
    }

    private static void capture(android.view.View root,String name)throws Exception{
        String path=System.getProperty("reviewScreens");
        if(path==null)return;
        var png=new File(path,name+".png");
        png.getParentFile().mkdirs();
        var b=android.graphics.Bitmap.createBitmap(root.getWidth(),root.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
        try(var out=new java.io.FileOutputStream(png)){
            root.draw(new android.graphics.Canvas(b));
            assertTrue(b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out));
        }finally{b.recycle();}
    }
    @Test @Config(qualifiers="w360dp-h780dp-mdpi")
    public void normalViewerAndAlbumCardUseTheSameSelectionAndLocalOrder()throws Exception{
        var first=f.media("a.jpg");var second=f.media("b.png");
        var prefs=f.context.getSharedPreferences("display",0);
        prefs.edit().putString("sort","rating").putBoolean("sortAscending",true).commit();
        try(var host=org.robolectric.Robolectric.buildActivity(ViewerActivity.class,
                new android.content.Intent(f.context,ViewerActivity.class).putExtra("ids",new long[]{first.id})).setup()){
            var a=host.get();drainViewer(a);a.more();
            var menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu().getMenu();
            assertEquals("添加到图片书签",menu.findItem(PictureBookmarks.MENU).getTitle());
            menu.performIdentifierAction(PictureBookmarks.MENU,0);drainViewer(a);
            assertTrue(PictureBookmarks.contains(db,first.id));
            a.more();
            assertEquals("移除图片书签",org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu()
                    .getMenu().findItem(PictureBookmarks.MENU).getTitle());
        }
        try(var host=org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup()){
            var a=host.get();Ui.prepare(a);
            var popup=SelectionActions.show(a,a.getWindow().getDecorView(),List.of(second.id),new LibraryQuery(),()->{});
            assertTrue(popup.getMenu().performIdentifierAction(PictureBookmarks.MENU,0));
            TaskUi.quickWriteWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            ActivitySmokeTest.drain();
            var card=PictureBookmarks.card(db);
            assertEquals(2,card.count());assertTrue(Bookmarks.open(a,card.row()));
            var intent=org.robolectric.Shadows.shadowOf(a).getNextStartedActivity();
            assertEquals(GalleryActivity.class.getName(),intent.getComponent().getClassName());
            var page=LibraryQuery.parse(intent.getStringExtra("query"));
            DisplayOptions.applyMedia(f.context,page);
            assertEquals(PictureBookmarks.ORDER,page.sort);
            assertEquals(List.of(second.id,first.id),page.ids(db));
            assertEquals("rating",prefs.getString("sort",""));
            var remove=SelectionActions.show(a,a.getWindow().getDecorView(),List.of(first.id),page,()->{});
            assertEquals("移除图片书签",remove.getMenu().findItem(PictureBookmarks.MENU).getTitle());
            assertTrue(remove.getMenu().performIdentifierAction(PictureBookmarks.MENU,0));
            TaskUi.quickWriteWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            ActivitySmokeTest.drain();
            assertEquals(List.of(second.id),page.ids(db));
        }
    }
    @Test public void manyManualExclusionsKeepOrderingAndDoNotAdoptTheRest()throws Exception{
        var sql=db.getWritableDatabase();
        sql.execSQL("WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<2000)"
                +" INSERT INTO media(id,uri,name) SELECT i,'content://media/external_primary/images/media/'||i,i||'.jpg' FROM n");
        var checks=new AssistCheckSelection();
        var items=q.page(db,0,1);
        assertTrue(items.isEmpty());
        items=new LibraryQuery().page(db,0,2000);
        for(var item:items)checks.selected.add(item.id);
        for(long id=630;id<645;id++)checks.toggle(id,false);
        checks.toggle(646,false);
        checks.toggle(646,true);
        checks.all(items.subList(0,10),false);
        assertEquals(15,checks.manualRemovals.size());
        save(List.of(630L,644L),true);
        var set=items.stream().filter(item->checks.manualRemovals.contains(item.id)).toList();
        var result=PictureBookmarks.apply(db,scope,set.stream().map(item->item.id).toList(),PictureBookmarks.proofs(set),true);
        assertEquals(13,result.changed());assertEquals(2,result.existing());
        assertEquals(15,q.count(db));assertTrue(PictureBookmarks.contains(db,638));
        assertFalse(PictureBookmarks.contains(db,646));
        checks.undo();
        assertEquals(15,q.count(db));
        assertEquals(15,checks.manualRemovals.size());
    }
    @Test public void hiddenOfflineTrashedAndOutsideScopeDoNotLeakIntoCoverOrClear()throws Exception{
        var a=f.media("a.png");var b=f.media("b.jpg");var c=f.media("c.png");var d=f.media("d.png");
        var ids=List.of(a.id,b.id,c.id,d.id);save(ids,true);
        var sql=db.getWritableDatabase();
        for(String col:List.of("hidden","offline","deleted","excluded")){
            sql.execSQL("UPDATE media SET "+col+"=1");
            assertTrue(q.ids(db).isEmpty());
            assertEquals(0,PictureBookmarks.card(db).count());
            assertNull(PictureBookmarks.card(db).cover());
            assertEquals(4,save(ids,false).skipped());
            sql.execSQL("UPDATE media SET "+col+"=0");
            assertEquals(4,q.count(db));
        }
        var snapshot=PictureBookmarks.snapshot(db);
        save(List.of(b.id),false);
        save(List.of(b.id),true);
        assertThrows(java.io.IOException.class,()->PictureBookmarks.clear(db,scope,snapshot));
        sql.execSQL("UPDATE media SET offline=1 WHERE id="+d.id);
        assertEquals(3,PictureBookmarks.clear(db,scope,PictureBookmarks.snapshot(db)));
        sql.execSQL("UPDATE media SET offline=0");
        assertEquals(List.of(d.id),q.ids(db));
    }
}
