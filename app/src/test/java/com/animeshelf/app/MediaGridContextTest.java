package com.animeshelf.app;

import android.app.Activity;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.PopupMenu;
import com.animeshelf.app.grid.MediaRecyclerAdapter;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowPopupMenu;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34},qualifiers="w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MediaGridContextTest {
    private static MotionEvent mouse(View tile,int action,int buttons) {
        long now=SystemClock.uptimeMillis();
        MotionEvent.PointerProperties mouse=new MotionEvent.PointerProperties();
        mouse.id=0;mouse.toolType=MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords coords=new MotionEvent.PointerCoords();
        coords.x=tile.getX()+tile.getWidth()/2f;coords.y=tile.getY()+tile.getHeight()/2f;
        return MotionEvent.obtain(now,now,action,1,new MotionEvent.PointerProperties[]{mouse},
                new MotionEvent.PointerCoords[]{coords},0,buttons,1f,1f,0,0,InputDevice.SOURCE_MOUSE,0);
    }

    private static void secondary(MediaRecyclerView grid,View tile) {
        MotionEvent down=mouse(tile,MotionEvent.ACTION_DOWN,MotionEvent.BUTTON_SECONDARY);
        MotionEvent up=mouse(tile,MotionEvent.ACTION_UP,0);
        try {
            assertTrue(grid.dispatchTouchEvent(down));
            assertTrue(grid.dispatchTouchEvent(up));
        } finally {down.recycle();up.recycle();}
    }

    @Test public void rightClickRetainsExistingSelectionOrReplacesItWithoutStartingDrag()throws Exception{
        MediaBrowseTest fixture=new MediaBrowseTest();
        fixture.setup();
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity a=host.get();
            MediaRecyclerView grid=new MediaRecyclerView(a);
            MediaAdapter adapter=new MediaAdapter(a);
            grid.setMediaAdapter(adapter);
            a.setContentView(grid);
            var changes=new ArrayList<Integer>();
            var drag=new SelectionDrag(grid,adapter,()->changes.add(adapter.getSelected().size()));
            drag.bindContextMenu(()->{});
            grid.setOnMediaClickListener(position->fail("unexpected preview"));
            try(PagedGrid pager=new PagedGrid(a,grid,adapter,count->{})){
                LibraryQuery q=new LibraryQuery();q.grouping="none";pager.load(q);
                fixture.drain(pager);GalleryInteractionTest.layout(grid,360,540);
                View first=grid.findViewWithTag(fixture.first),second=grid.findViewWithTag(fixture.second);
                assertNotNull(first);assertNotNull(second);
                secondary(grid,first);
                PopupMenu menu=ShadowPopupMenu.getLatestPopupMenu();
                assertNotNull(menu);
                assertTrue(menu.getMenu().findItem(8).isEnabled());
                assertEquals(OnlineImageSearch.LABEL,menu.getMenu().findItem(15).getTitle());
                menu.dismiss();
                assertEquals(Set.of(fixture.first),adapter.getSelected());
                secondary(grid,second);
                assertEquals(Set.of(fixture.second),adapter.getSelected());
                ShadowPopupMenu.getLatestPopupMenu().dismiss();
                adapter.toggleFromTap(fixture.first);
                secondary(grid,first);
                assertEquals(Set.of(fixture.first,fixture.second),adapter.getSelected());
                PopupMenu batch=ShadowPopupMenu.getLatestPopupMenu();
                for(int id:new int[]{8,9,11,15})assertNull(batch.getMenu().findItem(id));
                assertTrue(batch.getMenu().findItem(14).isEnabled());
                batch.dismiss();
                assertEquals(List.of(1,1),changes);
                assertFalse(drag.isActive());assertEquals(fixture.first,drag.anchor);

                grid.recyclerAdapter().setGroupReview(new MediaRecyclerAdapter.GroupReview(){
                    public void select(String key){fail();}
                    public void stack(String key){fail();}
                    public void ignore(String key){fail();}
                },false,Map.of());
                adapter.setSelectionMode(false);
                PopupMenu previous=ShadowPopupMenu.getLatestPopupMenu();
                secondary(grid,second);
                assertEquals(Set.of(fixture.second),adapter.getSelected());
                assertSame(previous,ShadowPopupMenu.getLatestPopupMenu());
            }
        }
    }

    @Test public void keyboardUsesFocusedItemAndIgnoresStaleOrUnregisteredTiles(){
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity a=host.get();
            MediaRecyclerView grid=new MediaRecyclerView(a);
            MediaAdapter adapter=new MediaAdapter(a);
            grid.setMediaAdapter(adapter);a.setContentView(grid);
            LibraryQuery query=new LibraryQuery();query.grouping="none";grid.configure(query);
            var item=GalleryInteractionTest.media(10L,10);item.offline=true;
            adapter.setItems(List.of(item));
            GalleryInteractionTest.layout(grid,360,540);
            View tile=grid.findViewWithTag(10L);
            assertNotNull(tile);assertTrue(tile.isFocusable());
            var requests=new ArrayList<Integer>();
            grid.setOnMediaClickListener(position->fail("unexpected primary click"));
            secondary(grid,tile);
            grid.setOnMediaContextRequest((anchor,index)->{assertSame(tile,anchor);requests.add(index);});
            // Pooled cells must keep their normal touch behavior after keyboard navigation.
            assertFalse(tile.isFocusableInTouchMode());
            assertTrue(tile.requestFocusFromTouch());
            long now=SystemClock.uptimeMillis();
            assertTrue(grid.dispatchKeyEvent(new KeyEvent(now,now,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_F10,0,
                    KeyEvent.META_SHIFT_ON)));
            assertTrue(grid.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_F10)));
            assertEquals(List.of(0),requests);
            assertTrue(grid.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_MENU)));
            assertTrue(grid.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_MENU)));
            assertEquals(List.of(0,0),requests);
            tile.setTag(11L);
            secondary(grid,tile);
            tile.setTag(10L);grid.setSelectOnLongPress(false);
            secondary(grid,tile);
            assertEquals(List.of(0,0),requests);
            assertFalse(adapter.isSelectionMode());
        }
    }
}
