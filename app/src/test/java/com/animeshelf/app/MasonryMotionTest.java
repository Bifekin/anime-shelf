package com.animeshelf.app;

import static org.junit.Assert.*;

import android.content.Context;
import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MasonryMotionTest {
    private final List<Models.MediaItem> all = new ArrayList<>();
    private MediaRecyclerView grid;
    private MediaAdapter data;
    private Context context;

    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("display",0).edit().clear().commit();
        new MediaPresentation("grid", 4, false, false, 2, false).save(context);
        new MediaPresentation("masonry", 4, false, false, 2, false).save(context);
        grid = new MediaRecyclerView(context);
        grid.setMasonrySupported(true);
        grid.setItemAnimator(null);
        var query = new LibraryQuery();
        query.grouping="none";
        grid.configure(query);
        data = new MediaAdapter(context);
        int[] heights = {280,45,110,72,136,230,62,167,79,111,84};
        for (int i=0; i<1440; i++) {
            var m = new Models.MediaItem();
            m.id = i+1;
            m.uri = "content://motion/"+i;
            m.offline = true;
            m.name = "illustration"+i+".jpg";
            m.width = 100;
            m.height = heights[i%heights.length];
            all.add(m);
        }
        data.setItems(all.subList(0,960));
        grid.setMediaAdapter(data);
        layout();
    }

    private void layout() { GalleryInteractionTest.layout(grid,360,720); }

    private Map<Long,Rect> visible() {
        var result = new LinkedHashMap<Long,Rect>();
        for (int i=0;i<grid.getChildCount();i++){
            View child = grid.getChildAt(i);
            if (child.getBottom()<=0 || child.getTop()>=720) continue;
            Rect r = new Rect(child.getLeft(),child.getTop(),child.getRight(),child.getBottom());
            for (var prior:result.values())assertFalse(r+" overlaps "+prior,Rect.intersects(r,prior));
            assertNull(result.put((Long)child.getTag(),r));
        }
        assertFalse(result.isEmpty());
        return result;
    }

    @Test public void twoWaySlideRetainsVisibleGeometryAndDoesNotStopFling() {
        assertTrue(grid.isMasonry());
        for(int cols : new int[]{2,3,6}) {
            grid.setMediaColumns(cols);
            layout();
            grid.setSelectionFromTop(460,-27);
            layout();
            grid.scrollBy(0,237);
            for (int start:new int[]{240,0}) {
                var before=visible();
                long[] anchor=grid.scrollAnchor();
                assertTrue(before.containsKey(anchor[0]));
                assertTrue(grid.fling(0,start==0?-1000:1000));
                data.replaceWindow(all.subList(start,start+960));
                grid.restoreWindowAnchor(anchor);
                grid.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(720,View.MeasureSpec.EXACTLY));
                grid.layout(0,0,360,720);
                assertEquals(MediaRecyclerView.SCROLL_STATE_SETTLING,grid.getScrollState());
                grid.stopScroll();
                var after=visible();
                assertEquals("cols "+cols+" start "+start,before,after);
            }
        }
    }

    @Test public void trueVisibilityAndIndependentColumnsSurviveSwitches() {
        assertTrue(grid.isMasonry());
        assertEquals(2,grid.mediaColumns());
        assertEquals(4,grid.collectionColumns());
        grid.scrollBy(0,145);
        assertTrue(grid.isMediaVisible(1));
        assertFalse(grid.isMediaVisible(2));
        assertTrue(grid.isMediaVisible(3));
        data.setSelectionMode(true);
        data.toggleFromTap(3);
        grid.stepPinchColumns(3);
        layout();
        assertEquals(3,grid.mediaColumns());
        for(String mode:List.of("info","grid","justified","waterfall","masonry")){
            grid.setLayoutMode(mode);
            layout();
            assertEquals(mode,grid.layoutMode());
            assertTrue(grid.isMediaVisible(1));
            assertEquals(List.of(3L),data.getSelectedList());
        }
        grid.setMasonrySupported(false);
        layout();
        assertFalse(grid.isMasonry());
        assertEquals(4,grid.mediaColumns());
        assertEquals("masonry",MediaPresentation.read(context).layout());
        grid.setMasonrySupported(true);
        layout();
        assertTrue(grid.isMasonry());
        assertEquals(3,grid.mediaColumns());
    }

    @Test public void prependPlacesEqualHeightTiesInReadingOrder() {
        for (var item : all) item.height = item.width;
        grid.setMediaColumns(3);
        data.replaceWindow(all.subList(240,1200));
        layout();
        grid.setSelectionFromTop(30,0);
        layout();
        long[] anchor = grid.scrollAnchor();
        data.replaceWindow(all.subList(0,960));
        grid.restoreWindowAnchor(anchor);
        layout();
        grid.scrollToMedia(0,true,false);
        layout();
        var shown = visible();
        assertEquals(0,shown.get(1L).left);
        assertEquals(shown.get(1L).top,shown.get(3L).top);
        assertTrue(shown.get(1L).left<shown.get(2L).left);
        assertTrue(shown.get(2L).left<shown.get(3L).left);
    }

    @Test public void sixColumnsAttachOnlyRealIntersectionsAndReuseRowsOnReversal() {
        for (int i=0;i<all.size();i++) all.get(i).height = i%31==0 ? 400 : 30;
        grid.setMediaColumns(6);
        layout();
        for (int i=0;i<45;i++) {
            grid.scrollBy(0,73);
            var shown = visible();
            assertEquals(shown.size(),grid.getChildCount());
        }
        var checkpoint=visible();
        grid.scrollBy(0,-660);
        grid.scrollBy(0,660);
        assertEquals(checkpoint,visible());
    }

    @Test public void pendingSeekAndLastTallColumnSurviveResize() {
        grid.setSelectionFromTop(150,-24);
        GalleryInteractionTest.layout(grid,420,660);
        assertTrue(grid.isMediaVisible(151));
        assertEquals(-24,grid.findViewWithTag(151L).getTop());
        grid.setMediaColumns(2);
        data.replaceWindow(all.subList(0,2));
        layout();
        assertFalse(grid.canScrollVertically(1));
        data.replaceWindow(all.subList(0,13));
        layout();
        grid.scrollToMedia(12,false,true);
        layout();
        assertFalse(grid.canScrollVertically(1));
        assertTrue(grid.isMediaVisible(13));
        grid.scrollToMedia(0,true,false);
        layout();
        assertFalse(grid.canScrollVertically(-1));
    }

    @Test public void changingInsetsAndWindowWidthPreservesFocusAndDoesNotRebuildUnchangedLanes() {
        grid.setSelectionFromTop(264,-19);
        layout();
        long id = grid.scrollAnchor()[0];
        var layout = grid.getLayoutManager();
        grid.setPadding(18,4,18,8);
        layout();
        assertSame(layout,grid.getLayoutManager());
        assertEquals(161,grid.recyclerAdapter().cellSide());
        assertTrue(grid.isMediaVisible(id));
        GalleryInteractionTest.layout(grid,480,560);
        assertSame(layout,grid.getLayoutManager());
        assertEquals(221,grid.recyclerAdapter().cellSide());
        assertTrue(grid.isMediaVisible(id));
        GalleryInteractionTest.layout(grid,860,380);
        assertEquals(4,grid.mediaColumns());
        assertTrue(grid.isMediaVisible(id));
        layout();
        assertEquals(2,grid.mediaColumns());
        assertTrue(grid.isMediaVisible(id));
        assertEquals(0,MediaPresentation.masonrySelection(context));
    }

    @Test public void spreadUsesTouchedTileRatherThanTheTallNeighbour() {
        int target=grid.mediaPositionAt(267,270);
        assertTrue(target>0);
        long down=android.os.SystemClock.uptimeMillis();
        spread(grid, down, MotionEvent.ACTION_DOWN, 0, 24);
        spread(grid, down, MotionEvent.ACTION_POINTER_DOWN | 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT, 10, 24);
        spread(grid, down, MotionEvent.ACTION_MOVE, 20, 92);
        spread(grid, down, MotionEvent.ACTION_MOVE, 30, 116);
        spread(grid, down, MotionEvent.ACTION_MOVE, 40, 148);
        spread(grid, down, MotionEvent.ACTION_CANCEL, 50, 148);
        layout();
        assertEquals(1,grid.mediaColumns());
        assertEquals(target,grid.mediaPositionAt(267,270));
        assertEquals(4,MediaPresentation.read(context).columns());
    }

    private static void spread(MediaRecyclerView grid,long down,int action,int dt,int radius) {
        var fingers=new MotionEvent.PointerProperties[2];
        var points=new MotionEvent.PointerCoords[2];
        for(int i=0;i<2;i++){
            fingers[i]=new MotionEvent.PointerProperties();
            fingers[i].id=i;
            fingers[i].toolType=MotionEvent.TOOL_TYPE_FINGER;
            points[i]=new MotionEvent.PointerCoords();
            points[i].x=267;
            points[i].y=270+(i==0?-radius:radius);
            points[i].pressure=points[i].size=1;
        }
        var event=MotionEvent.obtain(down,down+dt,action,action==MotionEvent.ACTION_DOWN?1:2,
                fingers,points,0,0,1,1,0,0,android.view.InputDevice.SOURCE_TOUCHSCREEN,0);
        try{grid.dispatchTouchEvent(event);}finally{event.recycle();}
    }
}
