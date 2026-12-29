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
    private static void settlePage(PagedGrid pager)throws Exception{
        for(int i=0;i<3;i++){
            pager.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        }
        assertTrue(pager.ready());
    }

    @Test public void bookmarkPageWaitsForFreshVisibilityWhenReturningFromAnotherApp()throws Exception{
        var a=f.media("page-a.png");var b=f.media("page-b.png");
        save(List.of(a.id,b.id),true);
        var intent=new android.content.Intent(f.context,GalleryActivity.class)
                .putExtra("query",q.json()).putExtra("title",PictureBookmarks.TITLE);
        try(var host=org.robolectric.Robolectric.buildActivity(GalleryActivity.class,intent).setup().visible()){
            GalleryActivity page=host.get();
            PagedGrid pager=org.robolectric.util.ReflectionHelpers.getField(page,"pager");
            var grid=page.findViewById(R.id.grid);settlePage(pager);
            assertEquals(2,pager.displayedTotal());
            host.pause().stop();
            assertEquals(android.view.View.INVISIBLE,grid.getVisibility());
            db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id="+a.id);
            host.start().resume();settlePage(pager);
            assertEquals(android.view.View.VISIBLE,grid.getVisibility());
            assertEquals(List.of(b.id),pager.searchOrder());
            host.pause().stop();FileJobs.invalidateLibrary(f.context);
            host.start().resume();
            assertTrue(page.isFinishing());
            assertNotEquals(android.view.View.VISIBLE,grid.getVisibility());
        }
    }

    @Test public void bookmarkDrawerDropsOldCardsUntilRechecked()throws Exception{
        var a=f.media("card-a.png");save(List.of(a.id),true);
        var type=BookmarkPanel.class;
        boolean old=org.robolectric.util.ReflectionHelpers.getStaticField(type,"expandedInProcess");
        org.robolectric.util.ReflectionHelpers.setStaticField(type,"expandedInProcess",true);
        try(var host=org.robolectric.Robolectric.buildActivity(MainActivity.class).setup().visible()){
            var home=host.get();
            NavigationMenu.show(home,NavigationMenu.ALL,noOp->{});
            var drawer=org.robolectric.shadows.ShadowDialog.getLatestDialog();
            try{
                SettingsLayoutTest.settle();
                var button=drawer.findViewById(R.id.navigationBookmarks);
                assertEquals("书签，已展开",button.getContentDescription().toString());
                assertNull(SettingsLayoutTest.text(drawer.getWindow().getDecorView(),
                        home.getString(R.string.bookmark_empty_help)));
                var parent=(android.view.ViewGroup)button.getParent();
                var panel=(android.widget.FrameLayout)parent.getChildAt(parent.indexOfChild(button)+1);
                var body=(android.view.ViewGroup)panel.getChildAt(0);
                assertTrue(body.getChildCount()>0);
                android.view.View previous=body.getChildAt(0);
                Bookmarks.changed(home);host.pause().stop();SettingsLayoutTest.settle();
                assertEquals(0,body.getChildCount());
                db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id="+a.id);
                host.start().resume();SettingsLayoutTest.settle();
                assertTrue(body.getChildCount()>0);assertNotSame(previous,body.getChildAt(0));
                assertNull(PictureBookmarks.card(db).cover());
                var filter=new LibraryQuery();filter.mode="album";filter.id=db.createAlbum("天空",null,false,null);
                assertEquals(1,Bookmarks.insert(db,List.of(new Bookmarks.Target("天空",filter))));
                home.drawerBookmarks.reload();SettingsLayoutTest.settle();
                assertEquals("书签，1 个集合，已展开",button.getContentDescription().toString());
                assertNull(SettingsLayoutTest.text(drawer.getWindow().getDecorView(),
                        home.getString(R.string.bookmark_empty_help)));
            }finally{drawer.dismiss();}
        }finally{org.robolectric.util.ReflectionHelpers.setStaticField(type,"expandedInProcess",old);}
    }

    private static void drainBookmarkViewer(ViewerActivity viewer)throws Exception{
        java.util.concurrent.ExecutorService files=org.robolectric.util.ReflectionHelpers.getField(viewer,"filesWorker");
        for(int i=0;i<2;i++){
            drainViewer(viewer);
            files.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        }
    }

    @Test public void bookmarkViewerRevalidatesNeighboursAndRejectsAReplacedLibrary()throws Exception{
        var first=f.media("first.png");var revoked=f.media("old.png");var next=f.media("next.png");
        var selected=List.of(first.id,revoked.id,next.id);
        save(selected,true);
        var intent=new android.content.Intent(f.context,ViewerActivity.class)
                .putExtra("query",q.json()).putExtra("selectedId",first.id)
                .putExtra("selection",SelectionStore.save(f.context,selected));
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE media SET hidden=1 WHERE id="+revoked.id);
        try(var host=org.robolectric.Robolectric.buildActivity(ViewerActivity.class,intent).setup().visible()){
            var viewer=host.get();drainBookmarkViewer(viewer);
            assertTrue(viewer.viewing(first.id));
            assertArrayEquals(new long[]{first.id,next.id},org.robolectric.util.ReflectionHelpers.getField(viewer,"ids"));
            host.pause().stop();
            assertEquals(android.view.View.INVISIBLE,viewer.findViewById(android.R.id.content).getVisibility());
            sql.execSQL("UPDATE media SET offline=1 WHERE id="+next.id);
            host.start().resume();drainBookmarkViewer(viewer);
            assertTrue(viewer.viewing(first.id));
            assertEquals(android.view.View.VISIBLE,viewer.findViewById(android.R.id.content).getVisibility());
            assertArrayEquals(new long[]{first.id},org.robolectric.util.ReflectionHelpers.getField(viewer,"ids"));
            host.pause().stop();
            FileJobs.invalidateLibrary(f.context);
            host.start().resume();drainBookmarkViewer(viewer);
            assertTrue(viewer.isFinishing());
            assertEquals(android.view.View.INVISIBLE,viewer.findViewById(android.R.id.content).getVisibility());
        }
    }

    @Test public void searchAndStackMenusAcrossPagesNeverExpandImplicitMembers()throws Exception{
        var sql=db.getWritableDatabase();
        sql.execSQL("WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<500)"
                +" INSERT INTO media(id,uri,name) SELECT i,'content://media/external_primary/images/media/'||i,'act-'||i||'.jpg' FROM n");
        long stack=new StackRepository(db).group(List.of(1L,2L),null);
        var query=new SearchSpec();query.term="act-";query.fields.clear();query.fields.add(GlobalSearch.Category.FILES);
        try(var host=org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible()){
            var a=host.get();Ui.prepare(a);var anchor=a.getWindow().getDecorView();
            StackUi.setWholeGroupEnabled(a,true);
            List<Long> chosen=new ArrayList<>();
            for(long id=2;id<=500;id+=2)chosen.add(id);
            var selection=new StackSelection.Targets(chosen,Map.of(2L,new StackSelection.Card(stack,2)),chosen.size()+1);
            var searchMenu=SelectionActions.show(a,anchor,selection,query.query(),()->{});
            TaskUi.interactionWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            ActivitySmokeTest.drain();
            assertTrue(searchMenu.getMenu().performIdentifierAction(PictureBookmarks.MENU,0));
            TaskUi.quickWriteWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            ActivitySmokeTest.drain();
            assertEquals(250,q.count(db));assertEquals(new HashSet<>(chosen),new HashSet<>(q.ids(db)));
            assertFalse(PictureBookmarks.contains(db,1L));
            var first=q.page(db,0,240);var next=q.page(db,240,240);
            assertEquals(240,first.size());assertEquals(10,next.size());
            assertEquals(500,first.get(0).id);assertEquals(2,next.get(9).id);
            var separate=SelectionActions.show(a,anchor,List.of(3L,4L),com.animeshelf.app.imagesearch.SimilarImageClusters.gridQuery(),()->{});
            assertTrue(separate.getMenu().performIdentifierAction(PictureBookmarks.MENU,0));
            TaskUi.quickWriteWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            ActivitySmokeTest.drain();
            assertEquals(251,q.count(db));assertEquals(3L,(long)q.ids(db).get(0));
            assertFalse(PictureBookmarks.contains(db,1L));
        }
    }

    @Test @Config(sdk=34,shadows=TrashDeletionTest.PermissionEnvironment.class)
    public void fullGrantOptimizationNeverAcceptsMoreThanTheUriGuard(){
        var app=org.robolectric.Shadows.shadowOf((android.app.Application)f.context);
        var sql=db.getReadableDatabase();
        String primary="content://media/external_primary/images/media/";
        String local="file:///storage/emulated/0/Pictures/";
        List<String> uris=List.of(primary+"1",primary+"012",primary+"0",primary+"3?x",primary+"1#12",
                primary+"123456789012345678",primary+"123456789012345678999",primary+"-2",
                primary+"1/../2",primary+"123a","content://media/external/images/media/99",
                "content://media/external_primary/video/media/9","content://else/tree/root/document/secret",
                local+"猫.jpg",local+"a%20b.png",local+"%E7%8C%AB.png",local+"..%2fsecret",
                local+"%2E%2E/secret",local+"../secret",local+"x.png?v",local+"x.png#part",
                "file:outside","file://remote/share/a","file:/storage/abc.png","",primary+"12%2f..");
        try{
            for(boolean all:new boolean[]{false,true}){
                TrashDeletionTest.PermissionEnvironment.allowed=all;
                var access=new IntegrityLibraryAccess(f.context);
                String direct=access.directImagesSql();
                assertNotNull(direct);
                var allowed=new ArrayList<String>();
                for(String uri:uris){
                    try(var r=sql.rawQuery("SELECT "+direct+" FROM (SELECT ? uri) m",new String[]{uri})){
                        assertTrue(r.moveToFirst());
                        if(r.getInt(0)==0)continue;
                        assertTrue(uri,access.accept(1L,uri,false));
                        assertFalse(access.hasDeferredChecks());
                        allowed.add(uri);
                    }
                }
                assertTrue(allowed.contains(primary+"1"));
                assertEquals(all,allowed.contains(local+"猫.jpg"));
                assertEquals(all,allowed.contains(local+"%E7%8C%AB.png"));
                assertFalse(allowed.contains(primary+"123a"));
                assertFalse(allowed.contains(local+"%2E%2E/secret"));
            }
            TrashDeletionTest.PermissionEnvironment.allowed=false;
            app.denyPermissions(android.Manifest.permission.READ_MEDIA_IMAGES);
            app.grantPermissions(android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
            assertNull(new IntegrityLibraryAccess(f.context).directImagesSql());
        }finally{
            TrashDeletionTest.PermissionEnvironment.allowed=false;
            app.denyPermissions(android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        }
    }

    @Test public void restoredTimesControlPagesAndCoverEvenWhenRowIdsAreOutOfOrder()throws Exception{
        var sql=db.getWritableDatabase();
        sql.execSQL("WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<489)"
                +" INSERT INTO media(id,uri,name) SELECT i,'content://media/external_primary/images/media/'||i,i||'.jpg' FROM n");
        // Restores can retain original times but assign new row IDs.
        sql.execSQL("INSERT INTO picture_bookmarks(id,media_id,added_at)"
                +" SELECT id*5,id,CASE WHEN id<4 THEN 9999 ELSE id/2 END FROM media");
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=3");
        var expected=new ArrayList<Long>();
        try(var c=sql.rawQuery("SELECT media_id FROM picture_bookmarks WHERE media_id<>3 ORDER BY added_at DESC,id DESC",null)){
            while(c.moveToNext())expected.add(c.getLong(0));
        }
        var card=PictureBookmarks.card(db);
        assertEquals(488,card.count());
        assertEquals(db.getMedia(2L).uri,card.cover());
        assertEquals(expected,q.ids(db));
        var pages=new ArrayList<Long>();
        for(int start=0;start<expected.size();start+=240){
            for(var item:q.page(db,start,240))pages.add(item.id);
        }
        assertEquals(expected,pages);
        q.ascending=true;
        Collections.reverse(expected);
        assertEquals(expected,q.ids(db));
        q.filename="89.";
        assertEquals(List.of(89L,189L,289L,389L,489L),q.ids(db));
        assertEquals(488,PictureBookmarks.clear(db,scope,PictureBookmarks.snapshot(db)));
        assertNull(PictureBookmarks.card(db).cover());
        sql.execSQL("UPDATE media SET hidden=0 WHERE id=3");
        assertEquals(List.of(3L),PictureBookmarks.query().ids(db));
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
