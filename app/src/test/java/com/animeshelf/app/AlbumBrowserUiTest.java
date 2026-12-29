package com.animeshelf.app;
import android.content.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w320dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class AlbumBrowserUiTest {
    Context c;AppDatabase db;long parent,child;
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();c=RuntimeEnvironment.getApplication();db=AppDatabase.get(c);parent=db.createAlbum("作品",null,false,null);child=db.createAlbum("角色子相册",parent,false,null);SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("rating","gte","4"));db.createAlbum("高评分",null,true,r.toJson());}
    AlbumBrowser browser(MainActivity a)throws Exception{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("albumBrowser");f.setAccessible(true);return (AlbumBrowser)f.get(a);}
    void settle(MainActivity a)throws Exception{AlbumBrowser b=browser(a);b.header.input.setCursorVisible(false);b.header.input.clearFocus();TagDraftTest.drain();}
    @Test public void inlineSearchFindsNestedAlbumsAndRecoversWithoutLosingHierarchy()throws Exception{
        Bundle state=new Bundle();try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",1)).setup()){
            MainActivity a=host.get();settle(a);AlbumBrowser b=browser(a);assertEquals(2,b.adapter.getCount());
            boolean smart=false,ordinary=false;
            for(int i=0;i<b.adapter.getCount();i++){
                Models.Album album=b.adapter.getItem(i);
                assertEquals(0,album.count);
                if(album.smart)smart=true;else ordinary=true;
            }
            assertTrue(smart&&ordinary);
            a.findViewById(R.id.btnSearch).performClick();b.header.input.setText("角色");assertEquals(1,b.adapter.getCount());assertEquals(child,b.adapter.getItem(0).id);ViewGroup bar=(ViewGroup)b.header.input.getParent();GalleryInteractionTest.layout(bar,320,56);assertTrue(b.header.input.getWidth()>=48);b.header.input.setText("不存在");assertEquals(0,b.adapter.getCount());assertFalse(a.isFinishing());host.saveInstanceState(state);
        }
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class).create(state).start().resume().visible()){
            MainActivity a=host.get();settle(a);AlbumBrowser b=browser(a);assertTrue(b.header.expanded());assertEquals("不存在",b.header.input.getText().toString());a.onBackPressed();settle(a);assertEquals(2,b.adapter.getCount());assertFalse(a.isFinishing());EditText old=b.header.input;a.showSection(3);assertNull(old.getParent());assertEquals(a.getString(R.string.action_sort),a.findViewById(R.id.btnSort).getContentDescription());
        }
    }
    @Test @Config(qualifiers="zh-rCN-w320dp-h800dp-mdpi")
    public void chineseAlbumSearchRestoresItsToolbar()throws Exception{
        inlineSearchFindsNestedAlbumsAndRecoversWithoutLosingHierarchy();
    }
    @Test @Config(qualifiers="ja-rJP-w320dp-h800dp-mdpi")
    public void albumSearchRestoresItsToolbarOnJapaneseDevices()throws Exception{
        inlineSearchFindsNestedAlbumsAndRecoversWithoutLosingHierarchy();
    }
    @Test public void aNestedAlbumLoadsItsCoverAfterItsCardIsShown()throws Exception{
        Models.MediaItem item=new Models.MediaItem();
        item.name="封面.jpg";item.uri="content://album-cover/child";
        long mediaId=db.upsertMedia(item);
        db.addToAlbum(child,java.util.List.of(mediaId));
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,
                new Intent(c,MainActivity.class).putExtra("section",1)).setup()){
            MainActivity activity=host.get();
            settle(activity);
            AlbumBrowser browser=browser(activity);
            java.util.List<Models.Album> catalog=org.robolectric.util.ReflectionHelpers.getField(browser,"catalog");
            Models.Album nested=catalog.stream().filter(album->album.id==child).findFirst().orElseThrow();
            assertEquals(item.uri,nested.coverUri);

            browser.header.input.setText("角色");
            assertEquals(1,browser.adapter.getCount());
            AlbumAdapter.Holder vh=browser.adapter.onCreateViewHolder(browser.grid,browser.adapter.getItemViewType(0));
            browser.adapter.onBindViewHolder(vh,0);
            AlbumBrowser.coverWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals(item.uri,nested.coverUri);
        }
    }

    @Test public void countOrderCompletesAllFortyWithoutScrolling()throws Exception{verifyCountSort(40);}
    @Test public void countOrderCompletesAllHundredWithoutScrolling()throws Exception{verifyCountSort(100);}
    private void verifyCountSort(int size)throws Exception{
        var pref=c.getSharedPreferences("display",0);
        pref.edit().putString("albumSort","count").putBoolean("albumAscending",false).commit();
        Models.MediaItem item=new Models.MediaItem();item.name="one.jpg";item.uri="content://test/card";
        db.upsertMedia(item);
        long largest=0;
        for(int i=1;i<size;i++){
            var rule=new SmartRule();
            rule.conditions.add(new SmartRule.Condition("rating","gte",i==size-1?"0":"5"));
            largest=db.createAlbum(String.format(java.util.Locale.ROOT,"A%03d",i),null,true,rule.toJson());
        }
        try(var h=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",1)).setup()){
            var a=h.get();settle(a);var b=browser(a);
            for(int i=0;i<12;i++){
                TaskUi.drainAlbumReads();
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(180));
            }
            assertEquals(size+1,b.adapter.getCount());
            for(int i=0;i<b.adapter.getCount();i++)assertFalse(b.adapter.getItem(i).name,b.adapter.getItem(i).statsStale);
            assertEquals(largest,b.adapter.getItem(0).id);assertEquals(1,b.adapter.getItem(0).count);
        }finally{pref.edit().remove("albumSort").remove("albumAscending").commit();}
    }
    @Test public void dedicatedCreationAndViewMenusDoNotChangeFiles()throws Exception{
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",1)).setup()){
            MainActivity a=host.get();settle(a);AlbumBrowser b=browser(a);assertEquals(a.getString(R.string.action_new_album),a.findViewById(R.id.btnAlbumAdd).getContentDescription());a.findViewById(R.id.btnAlbumAdd).performClick();PopupMenu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();assertEquals(2,menu.getMenu().size());menu.getMenu().performIdentifierAction(1,0);assertEquals(SmartAlbumActivity.class.getName(),Shadows.shadowOf(a).getNextStartedActivity().getComponent().getClassName());assertEquals(3,db.getAlbums().size());PopupWindow views=b.presentation();ActivitySmokeTest.text(views.getContentView(),"列表视图").performClick();settle(a);assertEquals(1,b.columnCount());assertEquals(3,db.getAlbums().size());menu=b.more();menu.getMenu().performIdentifierAction(2,0);Intent archive=Shadows.shadowOf(a).getNextStartedActivity();assertEquals(AlbumArchiveActivity.class.getName(),archive.getComponent().getClassName());assertEquals("export",archive.getStringExtra("action"));menu=b.more();menu.getMenu().performIdentifierAction(4,0);assertEquals("restore",Shadows.shadowOf(a).getNextStartedActivity().getStringExtra("action"));menu.dismiss();
        }
    }
}
