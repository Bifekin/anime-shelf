package com.animeshelf.app;

import android.app.Activity;
import android.widget.LinearLayout;
import androidx.recyclerview.widget.RecyclerView;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w393dp-h800dp-mdpi")
public class ViewerPreviewsTest {
    @Test public void adaptivePreviewBounds(){
        assertEquals(1280,ViewerPreviews.previewEdge(1080));
        assertEquals(1440,ViewerPreviews.previewEdge(1440));
        assertEquals(1600,ViewerPreviews.previewEdge(3200));
        int mb=1024*1024;
        assertEquals(new android.util.Size(1600,1200),ViewerPreviews.targetSize(3200,2400,1600,64*mb));
        assertEquals(new android.util.Size(240,320),ViewerPreviews.targetSize(240,320,1600,64*mb));
        var square=ViewerPreviews.targetSize(4096,4096,1600,64*mb);
        assertTrue((long)square.getWidth()*square.getHeight()<=1_920_000);
        var compact=ViewerPreviews.targetSize(4096,4096,1600,16*mb);
        assertTrue(3L*4*compact.getWidth()*compact.getHeight()<=16*mb);
        assertEquals(16*mb,ViewerPreviews.computeCacheBudget(64L*mb));
        assertEquals(32*mb,ViewerPreviews.computeCacheBudget(256L*mb));
        assertEquals(64*mb,ViewerPreviews.computeCacheBudget(1024L*mb));
    }

    @Test public void discardStaleEntriesBeforeEvictingLowerPriorityVersions(){
        try(var previews=new ViewerPreviews(org.robolectric.RuntimeEnvironment.getApplication(),()->{})){
            var small=android.graphics.Bitmap.createBitmap(32,32,android.graphics.Bitmap.Config.ARGB_8888);
            int bytes=small.getAllocationByteCount();
            assertTrue(bytes>0);
            previews.wanted=new LinkedHashSet<>(List.of("next","previous","version"));
            previews.cache.put("stale",small);
            previews.cache.put("version",small);
            assertTrue(previews.fitInCache("previous",previews.maxCacheBytes-bytes));
            assertFalse(previews.cache.containsKey("stale"));
            assertSame(small,previews.cache.get("version"));
            assertTrue(previews.fitInCache("next",previews.maxCacheBytes));
            assertFalse(previews.cache.containsKey("version"));
            previews.cache.put("next",small);
            assertFalse(previews.fitInCache("version",previews.maxCacheBytes));
            assertSame(small,previews.cache.get("next"));
        }
    }

    @Test public void galleryNeighborsLeadEachDistanceInBothDirections(){
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var activity=host.get();
            var strip=new ViewerStackStrip(activity,new LinearLayout(activity),new LibraryQuery(),(id,at)->{});
            var items=new ArrayList<Models.MediaItem>();
            for(int i=0;i<9;i++){
                var item=new Models.MediaItem();
                item.id=i+1;
                items.add(item);
            }
            strip.show(new StackRepository.VersionGroup(1,3,items.subList(0,5)),2);
            for(int direction:new int[]{1,-1}){
                var window=ViewerActivity.buildPreviewWindow(items.get(2),items.get(5),items.get(6),
                        items.get(7),items.get(8),strip,direction);
                assertEquals(direction>0?List.of(3L,7L,6L,4L,2L,9L,8L,5L,1L):List.of(3L,6L,7L,4L,2L,8L,9L,5L,1L),
                        window.stream().map(m->m.id).toList());
            }
            assertEquals(5,ViewerActivity.buildPreviewWindow(items.get(2),items.get(1),items.get(3),
                    items.get(0),items.get(4),strip,1).size());
        }
    }

    @Test public void compactDockAndVersionWindow(){checkDock(393);}

    @Test @Config(qualifiers="w360dp-h800dp-mdpi")
    public void narrowPhoneHasFourAndAHalfSlots(){checkDock(360);}

    private void checkDock(int width){
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var activity=host.get();
            var bottom=new LinearLayout(activity);
            bottom.setOrientation(LinearLayout.VERTICAL);
            activity.setContentView(bottom);
            var strip=new ViewerStackStrip(activity,bottom,new LibraryQuery(),(id,at)->{});
            var items=new ArrayList<Models.MediaItem>();
            for(int i=1;i<=7;i++){
                var item=new Models.MediaItem();
                item.id=i;item.stackId=1;item.uri="content://stack/"+i;item.name="v"+i;
                items.add(item);
            }
            var group=new StackRepository.VersionGroup(1,4,items);
            int[] ready={0};
            strip.onGroupReady(()->ready[0]++);
            strip.show(group,3);
            assertEquals(1,ready[0]);
            assertEquals(List.of(5L,3L,6L,2L),strip.neighborVersions(2).stream().map(m->m.id).toList());
            GalleryInteractionTest.layout(bottom,width,64);
            GalleryInteractionTest.layout(bottom,width,64);
            var shell=(LinearLayout)bottom.getChildAt(0);
            var dock=(LinearLayout)shell.getChildAt(0);
            assertEquals(38,dock.getWidth());
            assertEquals(64,dock.getHeight());
            for(int i=0;i<2;i++){
                assertEquals(38,dock.getChildAt(i).getWidth());
                assertEquals(32,dock.getChildAt(i).getHeight());
            }
            assertEquals("打开版本组网格",dock.getChildAt(0).getTooltipText());
            assertTrue(dock.getChildAt(1).isSelected());
            assertEquals(26,shell.getChildAt(1).getWidth());
            assertEquals(26,shell.getChildAt(3).getWidth());
            var tiles=(RecyclerView)shell.getChildAt(2);
            assertEquals(width-90,tiles.getWidth());
            var tile=tiles.findViewHolderForAdapterPosition(3).itemView;
            assertEquals(54,tile.getWidth());
            var params=(RecyclerView.LayoutParams)tile.getLayoutParams();
            assertEquals(3,params.leftMargin);
            assertEquals(3,params.rightMargin);
            for(int i=width==393?1:2;i<=(width==393?5:4);i++){
                var view=tiles.findViewHolderForAdapterPosition(i).itemView;
                assertTrue(view.getLeft()>=0&&view.getRight()<=tiles.getWidth());
            }
            strip.show(group,0);
            GalleryInteractionTest.layout(bottom,width,64);
            assertEquals(3,tiles.findViewHolderForAdapterPosition(0).itemView.getLeft());
            if(width==393)assertTrue(tiles.findViewHolderForAdapterPosition(4).itemView.getRight()<=303);
            assertEquals(List.of(items.get(1),items.get(2)),strip.neighborVersions(2));
            assertFalse(shell.getChildAt(1).isEnabled());
            assertFalse(dock.getChildAt(1).isSelected());
            assertTrue(dock.getChildAt(1).isClickable());
            strip.show(group,6);
            GalleryInteractionTest.layout(bottom,width,64);
            assertEquals(tiles.getWidth()-3,tiles.findViewHolderForAdapterPosition(6).itemView.getRight());
            assertFalse(shell.getChildAt(3).isEnabled());
        }
    }
}
