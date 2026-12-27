package com.animeshelf.app;

import android.content.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class AlbumPresentationTest {
    MediaBrowseTest f;
    @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();f.c.getSharedPreferences("display",0).edit().clear().commit();f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=CASE WHEN id=? THEN 100 ELSE 400 END",new Object[]{f.first});}
    @Test public void modificationSortUsesCurrentMatchedFilesAndExcludesRemovedMedia(){
        Models.MediaItem hidden=new Models.MediaItem();hidden.name="hidden.jpg";hidden.uri="content://album/hidden";hidden.dateModified=900;hidden.id=f.db.upsertMedia(hidden);f.db.addToAlbum(f.album,Collections.singletonList(hidden.id));f.db.getWritableDatabase().execSQL("UPDATE media SET excluded=1 WHERE id=?",new Object[]{hidden.id});assertEquals(400,f.db.getAlbum(f.album).modified);
        SmartRule rule=new SmartRule();rule.conditions.add(new SmartRule.Condition("rating","gte","4"));long smart=f.db.createAlbum("高评分",null,true,rule.toJson()),empty=f.db.createAlbum("空相册",null,false,null);assertEquals(100,f.db.getAlbum(smart).modified);f.db.setRating(f.second,5);assertEquals(400,f.db.getAlbum(smart).modified);f.db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{f.second});assertEquals(100,f.db.getAlbum(smart).modified);assertEquals(100,f.db.getAlbum(f.album).modified);assertEquals(0,f.db.getAlbum(empty).modified);assertEquals(100,f.db.getMedia(f.first).dateModified);assertEquals(400,f.db.getMedia(f.second).dateModified);
        f.db.getWritableDatabase().execSQL("UPDATE albums SET created_at=CASE WHEN id=? THEN 1 ELSE 100 END",new Object[]{empty});
        List<Models.Album> rows=f.db.getAlbums();f.c.getSharedPreferences("display",0).edit().putString("albumSort","modified").putBoolean("albumAscending",false).commit();CategoryOrder.albums(f.c,rows);assertEquals(empty,rows.get(rows.size()-1).id);AlbumOps.pin(f.db,empty);rows=f.db.getAlbums();CategoryOrder.albums(f.c,rows);assertEquals(empty,rows.get(0).id);f.c.getSharedPreferences("display",0).edit().putBoolean("albumAscending",true).commit();CategoryOrder.albums(f.c,rows);assertEquals(empty,rows.get(0).id);
    }
    @Test public void childStatsAndMissingSmartReferencesStayConsistentWithTheirResults(){
        long child=f.db.createAlbum("子相册",f.album,false,null);f.db.addToAlbum(child,Collections.singletonList(f.second));assertEquals(400,f.db.getChildAlbums(f.album).get(0).modified);SmartRule rule=new SmartRule();rule.conditions.add(new SmartRule.Condition("albumRef","eq","999999"));long invalid=f.db.createAlbum("失效",null,true,rule.toJson());assertEquals(0,f.db.getAlbum(invalid).count);assertEquals(0,f.db.getAlbum(invalid).modified);for(Models.Album a:f.db.getAlbums())if(a.id==invalid){assertEquals(0,a.modified);assertEquals(0,a.count);}
    }
    @Test public void smartBadgesSurviveViewChangesAndNeverLeakToOrdinaryAlbums(){
        try(ActivityController<android.app.Activity> host=Robolectric.buildActivity(android.app.Activity.class).setup()){
            android.app.Activity a=host.get();GridView parent=new GridView(a);parent.setNumColumns(3);GalleryInteractionTest.layout(parent,360,800);Models.Album smart=new Models.Album();smart.name="智能作品";smart.smart=true;smart.count=12;Models.Album plain=new Models.Album();plain.name="普通作品";plain.count=3;
            View card=CoverCards.album(a,null,parent,0,smart);CoverCards.Holder holder=(CoverCards.Holder)card.getTag();assertEquals(View.VISIBLE,holder.badge.getVisibility());assertEquals("smart",((ToolbarIcons.Icon)holder.badge.getDrawable()).type);assertEquals(View.GONE,holder.detail.getVisibility());assertEquals("智能作品 12",holder.name.getText().toString());assertTrue(card.getContentDescription().toString().contains("智能相册"));assertTrue(card.getLayoutParams().height<130);
            assertSame(card,CoverCards.album(a,card,parent,0,plain));assertEquals(View.GONE,holder.badge.getVisibility());assertFalse(card.getContentDescription().toString().contains("智能相册"));card=CoverCards.album(a,card,parent,1,smart);holder=(CoverCards.Holder)card.getTag();assertNotNull(holder.name.getCompoundDrawables()[0]);assertEquals(View.VISIBLE,holder.detail.getVisibility());CoverCards.album(a,card,parent,1,plain);assertNull(holder.name.getCompoundDrawables()[0]);card=CoverCards.album(a,card,parent,2,smart);holder=(CoverCards.Holder)card.getTag();assertEquals(View.VISIBLE,holder.badge.getVisibility());CoverCards.bind(a,card,parent,2,"其他分类","2 张",null);assertEquals(View.GONE,holder.badge.getVisibility());
        }
    }
    @Test public void rootGridIsCompactAndCreationSortOffersBothDirections()throws Exception{
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",1)).setup()){
            MainActivity a=host.get();AlbumBrowserUiTest helper=new AlbumBrowserUiTest();helper.settle(a);AlbumBrowser browser=helper.browser(a);assertEquals(3,browser.columnCount());PopupWindow popup=browser.sort();
            View body=popup.getContentView();
            TextView created=(TextView)ActivitySmokeTest.text(body,"创建时间");
            created.performClick();
            assertTrue(popup.isShowing());
            assertTrue(created.isSelected());
            assertTrue(((RadioButton)created).isChecked());
            assertNull(((RadioButton)created).getButtonDrawable());
            assertEquals(0,created.getPaintFlags()&android.graphics.Paint.UNDERLINE_TEXT_FLAG);
            ActivitySmokeTest.text(body,"降序").performClick();
            assertFalse(popup.isShowing());helper.settle(a);assertEquals("created",a.getSharedPreferences("display",0).getString("albumSort",""));assertFalse(a.getSharedPreferences("display",0).getBoolean("albumAscending",true));
        }
    }
}
