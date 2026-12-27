package com.animeshelf.app;

import static org.junit.Assert.*;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import com.animeshelf.app.grid.MediaRecyclerView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h820dp-night-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class MediaInfoRowTest {
    private static MediaRecyclerView grid(Activity a,List<Models.MediaItem> items,String grouping) {
        a.getSharedPreferences("display",0).edit().clear().commit();
        Ui.prepare(a);
        new MediaPresentation("info",3,false,false,4,true).save(a);
        new MediaOverlay(0,0,true,true).save(a);
        for (var m:items) {
            m.path = "/storage/emulated/0/Pictures/夏日纪行/设定集/" + m.name;
            m.tagCount = (int)m.id * 7;
            m.hasTags = true;
            m.metadataSaveState = switch ((int)m.id % 6) {
                case 1 -> "PENDING";
                case 3 -> "CONFLICT";
                case 5 -> "FAILED";
                default -> "SAVED";
            };
            m.metadataPending = !"SAVED".equals(m.metadataSaveState);
        }
        var grid = new MediaRecyclerView(a);
        grid.setItemAnimator(null);
        grid.recyclerAdapter().setOnStackClick(m -> {});
        var adapter = new MediaAdapter(a);
        adapter.setItems(items);
        grid.setMediaAdapter(adapter);
        var q = new LibraryQuery();
        q.grouping = grouping;
        grid.configure(q);
        a.setContentView(grid);
        return grid;
    }

    private static void layout(MediaRecyclerView grid,int w,int h) {
        GalleryInteractionTest.layout(grid,w,h);
        GalleryInteractionTest.layout(grid,w,h);
    }

    private static void snapshot(MediaRecyclerView grid, String name) throws Exception {
        File dir=new File("build/reports/gallery356");
        assertTrue(dir.isDirectory()||dir.mkdirs());
        var bitmap=Bitmap.createBitmap(grid.getWidth(),grid.getHeight(),Bitmap.Config.ARGB_8888);
        try(var out=new FileOutputStream(new File(dir,"info-"+name+".png"))) {
            grid.draw(new Canvas(bitmap));
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
        } finally { bitmap.recycle(); }
    }

    @Test public void groupedListKeepsStackHitTargetClickAndSelectionOnModeSwitch() throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            var a=host.get();
            var all=JustifiedGalleryRenderTest.sample(a,60);
            var cover=all.get(0);
            for (var item:all.subList(0,3)) item.stackId=20;
            cover.stackVisibleCount=3;
            all.get(2).metadataSaveState="CONFLICT";
            all.get(2).metadataPending=true;
            var base=new ArrayList<>(all);
            base.subList(1,3).clear();
            var grid=grid(a,base,"day");
            var clicks=new ArrayList<Integer>();
            grid.setOnMediaClickListener(clicks::add);
            grid.recyclerAdapter().setOnStackClick(m -> clicks.add((int)m.stackId));
            layout(grid,390,770);
            assertEquals(1,grid.mediaColumns());
            assertEquals(3,grid.collectionColumns());
            assertEquals(1,grid.gridLayoutManager().getSpanCount());
            assertTrue(grid.recyclerAdapter().getItem(0).header);
            MediaInfoRow row=grid.findViewWithTag(cover.id);
            assertEquals(390,row.getWidth());
            assertEquals(grid.thumbnailSide(),row.tile.getWidth());
            assertTrue(row.tile.getWidth()>=80 && row.tile.getWidth()<=104);
            assertTrue(((ImageView)row.findViewById(R.id.image)).getDrawable() instanceof BitmapDrawable);
            String summary=row.getContentDescription().toString();
            for(String text:List.of(cover.name,"已收藏","待保存","7 个标签","3 个版本","5 星"))
                assertTrue(summary,summary.contains(text));
            assertFalse(summary.contains("夏日纪行"));
            assertFalse(summary.contains("修改于"));
            assertTrue(row.performClick());
            View hit=ReflectionHelpers.getField(grid.getChildViewHolder(row),"stackBadgeHit");
            assertTrue(hit.performClick());
            assertEquals(List.of(0,20),clicks);
            snapshot(grid,"grouped");
            grid.setInlineStacks(base,Map.of(20L,all.subList(0,3)));
            grid.mediaAdapter().setItems(all);
            layout(grid,390,770);
            View selected=grid.findViewWithTag(2L);
            assertTrue(selected.performLongClick());
            layout(grid,390,770);
            assertTrue(grid.mediaAdapter().isSelected(2L));
            assertTrue(grid.findViewWithTag(2L).isSelected());
            assertTrue(grid.findViewWithTag(3L).getContentDescription().toString().contains("元数据冲突"));
            assertNotNull(grid.findViewWithTag(1L).getForeground());
            snapshot(grid,"selection");
            for(String mode:List.of("grid","justified","info","waterfall","info")) {
                new MediaPresentation(mode,3,false,false,2,false).save(a);
                grid.refreshPresentation();
                layout(grid,390,770);
                View tile=grid.findViewWithTag(2L);
                assertNotNull(mode,tile);
                assertEquals(mode,"info".equals(mode),tile instanceof MediaInfoRow);
                assertEquals(View.VISIBLE,tile.findViewById(R.id.selectionOverlay).getVisibility());
                assertEquals(3,MediaPresentation.read(a).columns());
            }
            grid.setPresentationEnabled(false);
            layout(grid,390,770);
            assertEquals("grid",grid.layoutMode());
            assertEquals(3,grid.mediaColumns());
        }
    }

    private static void checkRows(View v) {
        if (v.getVisibility()!=View.VISIBLE) return;
        if (v instanceof TextView text && text.length()>0) {
            assertTrue(text.getText().toString(),text.getHeight()>=text.getLineHeight());
            assertTrue(text.getWidth()>0);
        }
        if (v instanceof ViewGroup group)
            for(int i=0;i<group.getChildCount();i++)checkRows(group.getChildAt(i));
    }

    private static void inspect(int w,int h,String name) throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            var a=host.get();
            var all=JustifiedGalleryRenderTest.sample(a,240);
            var grid=grid(a,all,"none");
            layout(grid,w,h);
            grid.scrollToMedia(121,false,false);
            layout(grid,w,h);
            assertEquals(121,grid.firstMediaPosition());
            long[] anchor=grid.scrollAnchor();
            MediaPresentation.saveListDetails(a,true,true);
            grid.refreshPresentation();
            layout(grid,w,h);
            assertEquals(anchor[0],grid.scrollAnchor()[0]);
            for(int i=0;i<grid.getChildCount();i++) {
                var row=(MediaInfoRow)grid.getChildAt(i);
                assertEquals(w,row.getWidth());
                assertEquals(grid.mediaSide(),row.getHeight());
                String description=row.getContentDescription().toString();
                assertTrue(description,description.contains("夏日纪行/设定集"));
                assertTrue(description,description.contains("修改于"));
                checkRows(row.getChildAt(1));
                assertTrue(row.getChildAt(1).getBottom()<=row.getHeight());
            }
            snapshot(grid,name);
            MediaPresentation.saveListDetails(a,MediaOverlay.COLLECTED,true);
            grid.refreshPresentation();layout(grid,w,h);
            assertTrue(grid.getChildAt(0).getContentDescription().toString().contains("收录"));
            assertEquals(anchor[0],grid.scrollAnchor()[0]);
            MediaPresentation.saveListDetails(a,MediaOverlay.TAKEN,true);
            grid.refreshPresentation();layout(grid,w,h);
            assertTrue(grid.getChildAt(0).getContentDescription().toString().contains("拍摄"));
            assertEquals(anchor[0],grid.scrollAnchor()[0]);
            grid.stepPinchColumns(6);
            assertEquals(3,MediaPresentation.read(a).columns());
            assertEquals(239,grid.scrollToMedia(239,false,true));
            layout(grid,w,h);
            assertEquals(239,grid.lastMediaPosition());
            MediaPresentation.saveListDetails(a,false,false);
            grid.refreshPresentation();
            layout(grid,w,h);
            assertFalse(grid.getChildAt(0).getContentDescription().toString().contains("修改于"));
        }
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h720dp-night-mdpi",fontScale=1.35f)
    public void narrowLargeFont() throws Exception { inspect(320,680,"narrow"); }

    @Test @Config(qualifiers="zh-rCN-w840dp-h480dp-land-notnight-mdpi")
    public void wideDaylight() throws Exception { inspect(840,440,"wide"); }
}
