package com.animeshelf.app;

import android.app.Activity;
import android.content.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MediaBrowseTest {
    Context c;AppDatabase db;long first,second,tag,album;
    @Before public void setup()throws Exception{
        new ActivitySmokeTest().setup();c=RuntimeEnvironment.getApplication();c.getSharedPreferences("display",0).edit().clear().commit();db=AppDatabase.get(c);
        ThumbnailInputs.register(c,"content://browse/a","content://browse/b");
        Models.MediaItem m=new Models.MediaItem();m.name="abc_100%.jpg";m.uri="content://browse/a";m.relativePath="Pictures/Test/";first=db.upsertMedia(m);
        m=new Models.MediaItem();m.name="other.jpg";m.uri="content://browse/b";m.relativePath="Pictures/abc/";second=db.upsertMedia(m);
        tag=db.createTag("abc");db.addTagToMedia(first,tag,"MANUAL",1);db.addTagToMedia(second,tag,"MANUAL",1);
        album=db.createAlbum("Album",null,false,null);db.addToAlbum(album,Arrays.asList(first,second));db.setFavorite(first,true);db.setRating(first,4);
    }
    Object field(Object owner,String name)throws Exception{java.lang.reflect.Field f=owner.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(owner);}
    void drain(PagedGrid pager)throws Exception{for(int i=0;i<3;i++){pager.worker.submit(()->{}).get(10,TimeUnit.SECONDS);Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();}}
    @Test public void submittedFileTaskRemovesOnlyItsOriginalSelection()throws Exception{
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",0)).setup()){
            MainActivity activity=host.get();
            MediaAdapter adapter=(MediaAdapter)field(activity,"photosAdapter");
            adapter.setSelectionMode(true);adapter.toggle(first);adapter.toggle(second);
            BaseGalleryActivity.clearSubmittedSelection(activity,Collections.singletonList(first));
            assertTrue(adapter.isSelectionMode());
            assertEquals(Collections.singleton(second),adapter.getSelected());
            BaseGalleryActivity.clearSubmittedSelection(activity,Collections.singletonList(second));
            assertFalse(adapter.isSelectionMode());
        }
    }
    @Test public void filenameFilterIsLiteralAndStaysInsideEveryResultScope(){
        List<LibraryQuery> scopes=new ArrayList<>();LibraryQuery q=new LibraryQuery();scopes.add(q);
        q=new LibraryQuery();q.mode="tag";q.id=tag;scopes.add(q);q=new LibraryQuery();q.mode="album";q.id=album;scopes.add(q);
        q=CategoryCovers.folderQuery("primary|Pictures/Test");scopes.add(q);q=CategoryCovers.folderQuery("primary|Pictures");q.descendants=true;scopes.add(q);
        q=new LibraryQuery();q.filter="favorites";scopes.add(q);q=new LibraryQuery();q.filter="pending";scopes.add(q);
        q=new LibraryQuery();q.mode="smart";SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("rating","gte","4"));q.rule=r.toJson();scopes.add(q);
        for(LibraryQuery scope:scopes){scope.filename="abc";assertEquals(Collections.singletonList(first),scope.ids(db));assertEquals(1,scope.count(db));assertEquals(first,scope.page(db,0,1).get(0).id);assertEquals(scope.json(),LibraryQuery.parse(scope.json()).json());scope.filename="_100%";assertEquals(1,scope.count(db));scope.filename="missing";assertEquals(0,scope.count(db));}
        q=new LibraryQuery();q.filename="abc";q.filter="favorites";db.setFavorite(first,false);assertEquals(0,q.count(db));
    }
    @Test public void mainFiltersEveryEditKeepsLatestResultAndRestoresOnRecreation()throws Exception{
        Bundle saved=new Bundle();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",0)).setup()){
            MainActivity a=host.get();PagedGrid pager=(PagedGrid)field(a,"photosPager");drain(pager);
            ImageButton search=a.findViewById(R.id.btnSearch);
            assertEquals("search",((ToolbarIcons.Icon)search.getDrawable()).type);
            search.performClick();
            assertEquals("close",((ToolbarIcons.Icon)search.getDrawable()).type);
            EditText input=a.findViewById(R.id.mediaFilenameFilter);
            assertSame(a.findViewById(R.id.title).getParent(),input.getParent());input.setText("a");input.setText("ab");input.setText("abc");drain(pager);assertEquals(1,pager.total);assertEquals("abc",pager.query.filename);
            a.findViewById(R.id.btnSort).performClick();
            PopupWindow sort=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
            assertTrue(sort.isShowing());sort.dismiss();
            assertEquals("abc",input.getText().toString());host.saveInstanceState(saved);
        }
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class).create(saved).start().resume().visible()){
            MainActivity a=host.get();PagedGrid pager=(PagedGrid)field(a,"photosPager");drain(pager);assertEquals("abc",((EditText)a.findViewById(R.id.mediaFilenameFilter)).getText().toString());assertEquals(1,pager.total);a.findViewById(R.id.btnSearch).performClick();drain(pager);assertEquals(2,pager.total);assertEquals(View.GONE,a.findViewById(R.id.mediaFilenameFilter).getVisibility());
        }
    }
    @Test public void liveFilterKeepsOldRowsUntilTheLatestResultAndViewerSnapshotAreReady()throws Exception{
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",0)).setup()){
            MainActivity a=host.get();PagedGrid pager=(PagedGrid)field(a,"photosPager");drain(pager);String previous=pager.selectionToken;
            java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);pager.worker.execute(()->{try{release.await(10,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}});
            try{EditText input=a.findViewById(R.id.mediaFilenameFilter);input.setText("other");input.setText("abc");assertEquals(2,pager.adapter.getCount());assertEquals("",pager.query.filename);assertEquals(previous,pager.selectionToken);}finally{release.countDown();}
            drain(pager);assertEquals("abc",pager.query.filename);assertEquals(Collections.singletonList(first),SelectionStore.read(a,pager.selectionToken));assertEquals(1,pager.adapter.getCount());assertEquals(first,pager.adapter.getItem(0).id);
        }
    }
    @Test public void galleryRetainsCategoryAndFilterAcrossSelectionAndRecreation()throws Exception{
        Intent it=new Intent(c,GalleryActivity.class).putExtra("mode","tag").putExtra("id",tag).putExtra("title","abc");Bundle saved=new Bundle();
        try(ActivityController<GalleryActivity> host=Robolectric.buildActivity(GalleryActivity.class,it).setup()){
            GalleryActivity a=host.get();PagedGrid pager=(PagedGrid)field(a,"pager");drain(pager);a.findViewById(R.id.btnSearch).performClick();EditText input=a.findViewById(R.id.mediaFilenameFilter);input.setText("_100%");drain(pager);
            MediaAdapter adapter=((MediaRecyclerView)a.findViewById(R.id.grid)).mediaAdapter();((SelectionDrag)field(a,"drag")).begin(0);assertEquals(View.GONE,input.getVisibility());assertEquals("1 / 1 ▾",((TextView)a.findViewById(R.id.title)).getText().toString());a.onBackPressed();assertFalse(adapter.isSelectionMode());assertEquals(View.VISIBLE,input.getVisibility());assertEquals("_100%",pager.query.filename);host.saveInstanceState(saved);
        }
        try(ActivityController<GalleryActivity> host=Robolectric.buildActivity(GalleryActivity.class,it).create(saved).start().resume().visible()){
            GalleryActivity a=host.get();PagedGrid pager=(PagedGrid)field(a,"pager");drain(pager);assertEquals(1,pager.total);assertEquals(tag,pager.query.id);assertEquals("_100%",pager.query.filename);a.onBackPressed();drain(pager);assertEquals(2,pager.total);assertFalse(a.isFinishing());
        }
    }
    @Test public void compactMenuCombinesVisibilityAndColumnsInOnePanel(){
        try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=host.get();Button anchor=new Button(a);a.setContentView(anchor);int[] calls={0,0};PopupMenu menu=MediaBrowseUi.menu(a,anchor,new LibraryQuery(),()->calls[0]++,()->calls[1]++);
            assertEquals(3,menu.getMenu().size());
            assertNull(menu.getMenu().findItem(1));
            assertNull(menu.getMenu().findItem(6));
            String[] labels={"更改视图","设置自定义排序","显示已隐藏媒体"};
            for(int i=0;i<labels.length;i++)assertEquals(labels[i],menu.getMenu().getItem(i).getTitle());
            assertFalse(menu.getMenu().getItem(0).hasSubMenu());
            assertTrue(menu.getMenu().performIdentifierAction(0,0));
            var views=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            View content=views.getWindow().getDecorView();
            ActivitySmokeTest.text(content,"2").performClick();
            assertEquals(2,c.getSharedPreferences("display",0).getInt("columns",3));
            content.<View>findViewWithTag("row:captions").performClick();
            ActivitySmokeTest.text(content,"文件名").performClick();
            assertTrue(c.getSharedPreferences("display",0).getBoolean("showFilenames",false));
            assertTrue(views.isShowing());
            views.dismiss();
            menu.getMenu().performIdentifierAction(2,0);
            assertNull(menu.getMenu().findItem(3));
            assertArrayEquals(new int[]{2,1},calls);
            menu.dismiss();
        }
    }
    @Test public void pendingMenuAddsGlobalSaveAndStatusWithoutChangingOtherMenus(){
        try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=host.get();Button anchor=new Button(a);a.setContentView(anchor);LibraryQuery q=new LibraryQuery();q.filter="pending";q.filename="no-match";
            PopupMenu menu=MediaBrowseUi.menu(a,anchor,q,()->{},()->{});assertEquals(4,menu.getMenu().size());assertNull(menu.getMenu().findItem(1));assertNotNull(menu.getMenu().findItem(8));assertNull(menu.getMenu().findItem(6));assertNull(menu.getMenu().findItem(4));assertEquals("元数据任务",menu.getMenu().findItem(5).getTitle());
            menu.getMenu().performIdentifierAction(5,0);assertEquals(MetadataStatusActivity.class.getName(),Shadows.shadowOf(a).getNextStartedActivity().getComponent().getClassName());menu.dismiss();
            assertFalse(MetadataSave.rows(a,0,100).isEmpty());assertEquals(0,q.count(db));
        }
    }
    @Test public void emptyMainFilterStaysOpenAndTypingAgainRestoresResults()throws Exception{
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",0)).setup()){
            MainActivity a=host.get();PagedGrid pager=(PagedGrid)field(a,"photosPager");drain(pager);a.findViewById(R.id.btnSearch).performClick();EditText input=a.findViewById(R.id.mediaFilenameFilter);input.setText("no-match");drain(pager);
            assertFalse(a.isFinishing());assertEquals(0,pager.total);assertEquals(View.VISIBLE,input.getVisibility());assertEquals("no-match",input.getText().toString());assertNull(SettingsLayoutTest.text(a.getWindow().getDecorView(),"导入手机图库"));assertEquals(RecyclerView.NO_ID,pager.grid.recyclerAdapter().getItemId(0));
            input.setText("abc");drain(pager);assertEquals(1,pager.total);input.setText("");drain(pager);assertEquals(2,pager.total);assertFalse(a.isFinishing());
        }
    }
    @Test public void emptyCategoryFilterSurvivesRecreationWithoutLeavingItsCategory()throws Exception{
        Intent it=new Intent(c,GalleryActivity.class).putExtra("mode","tag").putExtra("id",tag).putExtra("title","abc");Bundle state=new Bundle();
        try(ActivityController<GalleryActivity> host=Robolectric.buildActivity(GalleryActivity.class,it).setup()){
            GalleryActivity a=host.get();PagedGrid pager=(PagedGrid)field(a,"pager");drain(pager);a.findViewById(R.id.btnSearch).performClick();((EditText)a.findViewById(R.id.mediaFilenameFilter)).setText("no-match");drain(pager);assertEquals(0,pager.total);assertFalse(a.isFinishing());assertEquals(View.GONE,a.findViewById(R.id.empty).getVisibility());assertEquals(View.VISIBLE,a.findViewById(R.id.mediaFilenameFilter).getVisibility());assertEquals(RecyclerView.NO_ID,pager.grid.recyclerAdapter().getItemId(0));host.saveInstanceState(state);
        }
        try(ActivityController<GalleryActivity> host=Robolectric.buildActivity(GalleryActivity.class,it).create(state).start().resume().visible()){
            GalleryActivity a=host.get();PagedGrid pager=(PagedGrid)field(a,"pager");drain(pager);assertEquals(0,pager.total);assertFalse(a.isFinishing());assertEquals(tag,pager.query.id);((EditText)a.findViewById(R.id.mediaFilenameFilter)).setText("");drain(pager);assertEquals(2,pager.total);
        }
    }
    @Test public void categoryMetadataPageHasNoDuplicateSaveBar()throws Exception{
        LibraryQuery q=new LibraryQuery();q.filter="pending";
        try(ActivityController<GalleryActivity> host=Robolectric.buildActivity(GalleryActivity.class,new Intent(c,GalleryActivity.class).putExtra("query",q.json())).setup()){
            GalleryActivity a=host.get();drain((PagedGrid)field(a,"pager"));assertNull(a.findViewById(R.id.metadataSaveBar));assertNull(ActivitySmokeTest.text(a.getWindow().getDecorView(),"保存全部未保存改动"));assertNull(ActivitySmokeTest.text(a.getWindow().getDecorView(),"查看失败原因"));a.findViewById(R.id.btnSelect).performClick();PopupMenu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();assertEquals(4,menu.getMenu().size());assertNull(menu.getMenu().findItem(1));assertNotNull(menu.getMenu().findItem(8));assertNull(menu.getMenu().findItem(6));assertNull(menu.getMenu().findItem(4));menu.dismiss();
        }
    }
    @Test public void filenamePresentationReplacesStarsKeepsBadgesAndResetsOnRecycling(){
        try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){
            MediaAdapter adapter=new MediaAdapter(host.get());adapter.setItems(new LibraryQuery().page(db,0,10));int position=adapter.getItem(0).id==first?0:1;GridView grid=new GridView(host.get());c.getSharedPreferences("display",0).edit().putBoolean("showFilenames",true).commit();View row=adapter.getView(position,null,grid);TextView filename=row.findViewById(R.id.mediaFilename);assertEquals("abc_100%.jpg",filename.getText().toString());assertEquals(View.VISIBLE,filename.getVisibility());assertEquals(0,((FrameLayout.LayoutParams)filename.getLayoutParams()).bottomMargin);assertEquals(View.GONE,row.findViewById(R.id.badgeRating).getVisibility());
            c.getSharedPreferences("display",0).edit().putBoolean("showFilenames",false).commit();adapter.getView(1-position,row,grid);assertEquals("other.jpg",filename.getText().toString());assertEquals(View.GONE,filename.getVisibility());assertEquals(0,((FrameLayout.LayoutParams)filename.getLayoutParams()).bottomMargin);
        }
    }
}
