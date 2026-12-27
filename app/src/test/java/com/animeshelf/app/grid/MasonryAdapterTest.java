package com.animeshelf.app.grid;

import static com.animeshelf.app.grid.MediaRecyclerView.LAYOUT_GRID;
import static com.animeshelf.app.grid.MediaRecyclerView.LAYOUT_MASONRY;
import static com.animeshelf.app.grid.MediaRecyclerView.LAYOUT_WATERFALL;
import static org.junit.Assert.*;

import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.MediaOverlay;
import com.animeshelf.app.Models;
import com.animeshelf.app.grid.MediaRecyclerAdapter.Entry;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="w400dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MasonryAdapterTest {
    private static Entry tile(int i, int w, int h) {
        var item = new Models.MediaItem();
        item.id = i + 1L;
        item.width = w;
        item.height = h;
        item.name = "差分图 " + i + ".jpg";
        item.offline = true;
        return Entry.media(item, i);
    }

    @Test public void displayAspectAndLookupUseTheSameBoundedLongEdge() {
        var portrait = tile(0, 1080, 1920).media;
        portrait.video = true;
        assertEquals(356, MediaRecyclerAdapter.cellHeightFor(portrait, 200, LAYOUT_MASONRY));
        assertEquals(320, MediaRecyclerAdapter.masonryBucket(portrait, 200));
        assertEquals(512, MediaRecyclerAdapter.masonryBucket(portrait, 220));
        var tall = tile(1, 1, 5000).media;
        var wide = tile(2, 5000, 1).media;
        assertEquals(560, MediaRecyclerAdapter.cellHeightFor(tall, 200, LAYOUT_MASONRY));
        assertEquals(80, MediaRecyclerAdapter.cellHeightFor(wide, 200, LAYOUT_MASONRY));
        assertEquals(200, MediaRecyclerAdapter.masonryBucket(wide, 200));
        assertEquals(200, MediaRecyclerAdapter.cellHeightFor(tile(3, 0, 5).media, 200, LAYOUT_MASONRY));
        assertEquals(370, MediaRecyclerAdapter.cellHeightFor(tall, 200, LAYOUT_WATERFALL));
        assertEquals(130, MediaRecyclerAdapter.cellHeightFor(wide, 200, LAYOUT_WATERFALL));
        assertEquals(200, MediaRecyclerAdapter.cellHeightFor(portrait, 200, LAYOUT_GRID));
    }

    private static void layout(RecyclerView grid) {
        grid.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(900,View.MeasureSpec.EXACTLY));
        grid.layout(0,0,400,900);
    }

    private static View at(RecyclerView grid, int index) {
        RecyclerView.ViewHolder holder = grid.findViewHolderForAdapterPosition(index);
        assertNotNull("Missing tile " + index, holder);
        return holder.itemView;
    }

    @Test public void independentColumnsStopAtHeadersAndKeepVariableHeightPrefixes() {
        var c = RuntimeEnvironment.getApplication();
        RecyclerView grid = new RecyclerView(c);
        var adapter = new MediaRecyclerAdapter(c);
        grid.setLayoutManager(new MasonryLayout(adapter,2,0));
        grid.setItemAnimator(null);
        adapter.setCellSide(200);
        adapter.setLayoutMode(LAYOUT_MASONRY);
        int[] height = {40};
        adapter.setPrefix(new MediaRecyclerView.Prefix() {
            @Override public int count() { return 1; }
            @Override public View view(int position, View recycled, ViewGroup parent) {
                View prefix = recycled == null ? new View(c) : recycled;
                prefix.setLayoutParams(new ViewGroup.LayoutParams(-1, height[0]));
                return prefix;
            }
        });
        adapter.submitList(List.of(Entry.prefix(0,new Object()),Entry.header("a","A",3),
                tile(0,1,2),tile(1,2,1),tile(2,1,1),Entry.header("b","B",1),tile(3,1,1)));
        grid.setAdapter(adapter);
        for (int pass=0; pass<2; pass++) {
            layout(grid);
            assertEquals(height[0],at(grid,0).getHeight());
            for (int i : new int[]{0,1,5}) {
                View v = at(grid,i);
                assertEquals(400,v.getWidth());
            }
            View tall = at(grid,2), wide = at(grid,3), square = at(grid,4);
            assertEquals(200,tall.getWidth());
            assertEquals(200,wide.getWidth());
            assertEquals(200,square.getWidth());
            assertEquals(400,tall.getHeight());
            assertEquals(100,wide.getHeight());
            assertEquals(200,square.getHeight());
            assertEquals(tall.getTop(),wide.getTop());
            assertEquals(wide.getBottom(),square.getTop());
            assertEquals(wide.getLeft(),square.getLeft());
            assertEquals(tall.getBottom(),at(grid,5).getTop());
            assertEquals(at(grid,5).getBottom(),at(grid,6).getTop());
            if (pass==0) {
                height[0] = 72;
                adapter.invalidatePrefixViews(1);
            }
        }
    }

    @Test public void recycledGridParamsAndDisplayPayloadKeepScaleBadgesAndOverlayInBounds() {
        var c = RuntimeEnvironment.getApplication();
        var parent = new RecyclerView(c);
        parent.setLayoutManager(new GridLayoutManager(c,2));
        var adapter = new MediaRecyclerAdapter(c);
        adapter.setDisplayOptions(false,new MediaOverlay(MediaOverlay.ALL,MediaOverlay.NAME,false),false);
        adapter.setCellSide(200);
        adapter.submitList(List.of(tile(0,1,2),tile(1,3,1)));
        var holder = (MediaRecyclerAdapter.MediaHolder)adapter.onCreateViewHolder(parent,MediaRecyclerAdapter.TYPE_MEDIA);
        adapter.onBindViewHolder(holder,0);
        assertEquals(ImageView.ScaleType.CENTER_CROP, holder.image.getScaleType());
        adapter.setLayoutMode(LAYOUT_MASONRY);
        adapter.onBindViewHolder(holder,0,List.of(MediaRecyclerAdapter.PAYLOAD_DISPLAY));
        assertEquals(400,holder.itemView.getLayoutParams().height);
        assertEquals(ImageView.ScaleType.FIT_CENTER, holder.image.getScaleType());
        adapter.onBindViewHolder(holder,1);
        assertEquals(80,holder.itemView.getLayoutParams().height);
        assertEquals(80,holder.badgeSide);
        assertEquals(View.VISIBLE,holder.filename.getVisibility());
        assertTrue(holder.filename.getLayoutParams().height<=40);
        adapter.setLayoutMode(LAYOUT_GRID);
        adapter.onBindViewHolder(holder,1);
        assertEquals(200,holder.itemView.getLayoutParams().height);
        assertEquals(ImageView.ScaleType.CENTER_CROP, holder.image.getScaleType());
    }
}
