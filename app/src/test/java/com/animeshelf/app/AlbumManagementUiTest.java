package com.animeshelf.app;
import android.content.*;
import android.view.View;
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
    @Test public void movePickerListsAllAlbumLevelsAndBlocksMovingIntoTheSourceBranch(){
        long child=f.db.createAlbum("源下级",f.album,false,null);
        long branch=f.db.createAlbum("其他相册",null,false,null);
        long middle=f.db.createAlbum("第二层",branch,false,null);
        long target=f.db.createAlbum("第三层",middle,false,null);
        Intent intent=new Intent(f.c,AlbumDestinationActivity.class).putExtra("source",f.album);
        try(ActivityController<AlbumDestinationActivity> h=Robolectric.buildActivity(AlbumDestinationActivity.class,intent).setup()){
            AlbumDestinationActivity a=h.get();ActivitySmokeTest.drain();
            ListView list=a.findViewById(android.R.id.list);ListAdapter adapter=list.getAdapter();
            assertEquals(6,adapter.getCount());
            assertFalse(adapter.isEnabled(0));
            int source=position(adapter,f.album),subalbum=position(adapter,child),destination=position(adapter,target);
            assertFalse(adapter.isEnabled(source));assertFalse(adapter.isEnabled(subalbum));assertTrue(adapter.isEnabled(destination));
            View targetRow=adapter.getView(destination,null,list);
            assertNotNull(ActivitySmokeTest.text(targetRow,"↳ 第三层"));
            assertTrue(targetRow.getPaddingStart()>adapter.getView(position(adapter,branch),null,list).getPaddingStart());
            Button move=(Button)ActivitySmokeTest.text(a.findViewById(android.R.id.content),"移动到所选位置");
            assertFalse(move.isEnabled());
            list.performItemClick(adapter.getView(destination,null,list),destination,target);
            assertTrue(move.isEnabled());move.performClick();ActivitySmokeTest.drain();
            assertEquals(Long.valueOf(target),f.db.getAlbum(f.album).parentId);
            assertEquals(Long.valueOf(f.album),f.db.getAlbum(child).parentId);
            assertEquals(2,f.db.getAlbum(f.album).count);
            assertTrue(a.isFinishing());
        }
    }

    private int position(ListAdapter adapter,long id){
        for(int n=0;n<adapter.getCount();n++)if(adapter.getItemId(n)==id)return n;
        throw new AssertionError("Missing album "+id);
    }

    @Test public void pinIsHonoredAndMergeNameConflictRollsBackAllRelations(){
        long target=f.db.createAlbum("目标",null,false,null),child=f.db.createAlbum("同名子",f.album,false,null);f.db.createAlbum("同名子",target,false,null);f.db.addToAlbum(target,Collections.singletonList(f.second));try{AlbumOps.merge(f.db,f.album,target);fail();}catch(IllegalArgumentException expected){}assertNotNull(f.db.getAlbum(f.album));assertEquals(Long.valueOf(f.album),f.db.getAlbum(child).parentId);LibraryQuery q=new LibraryQuery();q.mode="album";q.id=target;assertEquals(Collections.singletonList(f.second),q.ids(f.db));AlbumOps.pin(f.db,target);List<Models.Album> rows=f.db.getAlbums();CategoryOrder.albums(f.c,rows);assertEquals(target,rows.get(0).id);assertTrue(rows.get(0).sortOrder<0);f.c.getSharedPreferences("display",0).edit().putBoolean("albumAscending",false).apply();CategoryOrder.albums(f.c,rows);assertEquals(target,rows.get(0).id);
    }
}
