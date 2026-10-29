package com.animeshelf.app;
import android.app.AlertDialog;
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

@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class AlbumManagementUiTest {
    MediaBrowseTest f;
    @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
    @Test public void managementUsesDirectEditingAndAnchoredSubalbumMenu(){
        SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("favorite","eq","1"));long smart=f.db.createAlbum("智能",null,true,r.toJson());
        try(ActivityController<AlbumManagementActivity> h=Robolectric.buildActivity(AlbumManagementActivity.class).setup()){
            AlbumManagementActivity a=h.get();ActivitySmokeTest.drain();assertEquals(2,a.adapter.getCount());Models.Album album=f.db.getAlbum(f.album);a.edit(album);AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertNotNull(ActivitySmokeTest.text(dialog.getWindow().getDecorView(),"重命名相册"));EditText input=new TagBrowserUiTest().findType(dialog.getWindow().getDecorView(),EditText.class);input.setCursorVisible(false);input.clearFocus();dialog.getButton(-2).performClick();assertEquals("Album",f.db.getAlbum(f.album).name);a.edit(f.db.getAlbum(smart));assertEquals(smart,Shadows.shadowOf(a).getNextStartedActivity().getLongExtra("albumId",0));View row=a.adapter.getView(0,null,a.list);GalleryInteractionTest.layout(row,360,68);AlbumManagementActivity.Row holder=(AlbumManagementActivity.Row)row.getTag();holder.more.performClick();PopupMenu popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();android.view.MenuItem children=null;for(int n=0;n<popup.getMenu().size();n++)if(popup.getMenu().getItem(n).getTitle().equals("新建子相册"))children=popup.getMenu().getItem(n);assertNotNull(children);assertEquals(2,children.getSubMenu().size());assertEquals(2,f.db.getAlbums().size());popup.dismiss();
        }
    }
    @Test public void pinIsHonoredAndMergeNameConflictRollsBackAllRelations(){
        long target=f.db.createAlbum("目标",null,false,null),child=f.db.createAlbum("同名子",f.album,false,null);f.db.createAlbum("同名子",target,false,null);f.db.addToAlbum(target,Collections.singletonList(f.second));try{AlbumOps.merge(f.db,f.album,target);fail();}catch(IllegalArgumentException expected){}assertNotNull(f.db.getAlbum(f.album));assertEquals(Long.valueOf(f.album),f.db.getAlbum(child).parentId);LibraryQuery q=new LibraryQuery();q.mode="album";q.id=target;assertEquals(Collections.singletonList(f.second),q.ids(f.db));AlbumOps.pin(f.db,target);List<Models.Album> rows=f.db.getAlbums();CategoryOrder.albums(f.c,rows);assertEquals(target,rows.get(0).id);assertTrue(rows.get(0).sortOrder<0);f.c.getSharedPreferences("display",0).edit().putBoolean("albumAscending",false).apply();CategoryOrder.albums(f.c,rows);assertEquals(target,rows.get(0).id);
    }
}
