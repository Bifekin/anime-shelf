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
        assertEquals(1600,ViewerPreviews.previewEdge(1080));
        assertEquals(1920,ViewerPreviews.previewEdge(1920));
        assertEquals(2048,ViewerPreviews.previewEdge(3200));
        int mb=1024*1024;
        assertEquals(16*mb,ViewerPreviews.computeCacheBudget(64L*mb));
        assertEquals(32*mb,ViewerPreviews.computeCacheBudget(256L*mb));
        assertEquals(64*mb,ViewerPreviews.computeCacheBudget(1024L*mb));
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
