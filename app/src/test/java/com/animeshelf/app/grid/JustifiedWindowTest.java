package com.animeshelf.app.grid;

import static org.junit.Assert.*;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;

import com.animeshelf.app.MediaOverlay;
import com.animeshelf.app.Models;
import com.animeshelf.app.R;
import com.animeshelf.app.grid.MediaRecyclerAdapter.Entry;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="w448dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class JustifiedWindowTest {
    private static List<Entry> page(int start, int count) {
        var result = new ArrayList<Entry>(count);
        for (int i = 0; i < count; i++) {
            var m = new Models.MediaItem();
            m.id = start + i + 1;
            m.name = "角色原画_长名称_昼夜光照差分_" + m.id + ".webp";
            m.width = m.height = 100;
            m.offline = true;
            result.add(Entry.media(m, i));
        }
        return result;
    }

    private static final class Changes extends RecyclerView.AdapterDataObserver {
        int display, other, full;
        @Override public void onChanged() { fail("Ordinary paging must not invalidate the entire adapter"); }
        @Override public void onItemRangeChanged(int start, int count, Object payload) {
            if (payload == MediaRecyclerAdapter.PAYLOAD_DISPLAY) display += count;
            else if (payload == null) full += count;
            else other += count;
        }
    }

    private static void layout(MediaRecyclerView grid) {
        grid.measure(View.MeasureSpec.makeMeasureSpec(448,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(670,View.MeasureSpec.EXACTLY));
        grid.layout(0,0,448,670);
    }

    @Test public void sharedRowsUpdatePositionsAndBadgesWithoutReformattingVisibleNames() {
        var grid = new MediaRecyclerView(RuntimeEnvironment.getApplication());
        grid.setItemAnimator(null);
        grid.setLayoutMode(MediaRecyclerView.LAYOUT_JUSTIFIED);
        var adapter = grid.recyclerAdapter();
        adapter.setDisplayOptions(false,new MediaOverlay(MediaOverlay.ALL,MediaOverlay.NAME,false),false);
        adapter.submitList(page(0,960));
        adapter.setSelectionState(true, Set.of(601L));
        layout(grid);
        grid.scrollToMedia(600,false,false);
        layout(grid);
        View sample = grid.findViewWithTag(601L);
        assertNotNull(sample);
        int[] writes = {0};
        int watched = 0;
        for (int i = 0; i < grid.getChildCount(); i++) {
            TextView label = grid.getChildAt(i).findViewById(R.id.mediaFilename);
            assertEquals(View.VISIBLE,label.getVisibility());
            label.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
                @Override public void onTextChanged(CharSequence s,int start,int before,int count) { writes[0]++; }
                @Override public void afterTextChanged(Editable text) {}
            });
            watched++;
        }
        assertTrue(watched > 0);
        var observer = new Changes();
        adapter.registerAdapterDataObserver(observer);
        for (int start : new int[]{240,0}) {
            var next = page(start,960);
            next.get(600-start).media.favorite = start > 0;
            long[] anchor = grid.scrollAnchor();
            adapter.submitList(next);
            grid.restoreWindowAnchor(anchor);
            layout(grid);
            assertSame(sample,grid.findViewWithTag(601L));
            assertEquals(600-start,sample.getTag(R.id.mediaFilename));
            assertTrue(sample.isSelected());
            assertEquals(start > 0 ? View.VISIBLE : View.GONE,sample.findViewById(R.id.badgeFav).getVisibility());
        }
        // Each page overlaps 720 items. All positions shift, but every row keeps the same geometry.
        assertEquals(1440,observer.other);
        assertEquals(0,observer.full);
        assertEquals(0,observer.display);
        assertEquals(0,writes[0]);
        System.out.println("GALLERY retained="+observer.other+" display="+observer.display
                +" watched="+watched+" captionWrites="+writes[0]);
    }

    @Test public void appendingACompleteRowDoesNotRebindItButEndingInsetsStillChange() {
        var adapter = new MediaRecyclerAdapter(RuntimeEnvironment.getApplication());
        var rows = new JustifiedRows(364,2,120,44);
        adapter.setGallery(rows);
        adapter.submitList(page(0,239));
        assertTrue(rows.endInset(238)>2);
        var observer = new Changes();
        adapter.registerAdapterDataObserver(observer);
        adapter.submitList(page(0,240));
        assertEquals(2,rows.endInset(238));
        assertEquals(1,observer.display);
        adapter.submitList(page(0,480));
        assertEquals(1,observer.display);
        assertEquals(0,observer.full);
    }

    @Test public void anUnchangedMediaIndexIsReboundWhenItsNeighbourChangesShape() {
        var adapter = new MediaRecyclerAdapter(RuntimeEnvironment.getApplication());
        var rows = new JustifiedRows(364,2,120,44);
        adapter.setGallery(rows);
        adapter.submitList(page(0,9));
        int oldHeight = rows.itemHeight(0);
        var observer = new Changes();
        adapter.registerAdapterDataObserver(observer);
        var updated = page(0,9);
        updated.get(1).media.width = 145;
        adapter.submitList(updated);
        assertNotEquals(oldHeight,rows.itemHeight(0));
        assertEquals(1,observer.full);
        assertTrue(observer.display > 0);
    }
}
