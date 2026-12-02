package com.animeshelf.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.view.View;
import android.widget.ImageView;
import androidx.recyclerview.widget.GridLayoutManager;
import com.animeshelf.app.grid.MediaRecyclerAdapter;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MediaRecyclerViewTest {

    private static List<Models.MediaItem> sampleItems(int count) {
        List<Models.MediaItem> items = new ArrayList<>(count);
        long baseTime = 1710000000000L;
        for (int i = 0; i < count; i++) {
            Models.MediaItem m = new Models.MediaItem();
            m.id = i + 1L;
            m.name = String.format("img_%03d.png", i + 1);
            m.path = "/storage/emulated/0/Pictures/Anime/" + m.name;
            m.relativePath = "Pictures/Anime/";
            m.uri = "content://media/external/images/media/" + m.id;
            m.size = 1024L * (i + 1);
            m.dateModified = baseTime - (i / 4) * 86_400_000L;
            m.dateTaken = m.dateModified;
            m.dateAdded = m.dateModified;
            items.add(m);
        }
        return items;
    }

    @Test
    public void buildEntriesIncludesHeadersAndSpanLookupMatchesColumns() {
        Context context = RuntimeEnvironment.getApplication();
        List<Models.MediaItem> items = sampleItems(8);
        List<MediaRecyclerAdapter.Entry> entries = MediaRecyclerAdapter.buildEntries(
                items, 3, "day", "modified", 1, Collections.emptyMap(), TimeZone.getTimeZone("UTC"));
        assertTrue("Expected headers + 8 media entries", entries.size() > 8);
        assertTrue(entries.get(0).header);
        assertFalse(entries.get(1).header);
        assertEquals(0, entries.get(1).mediaIndex);

        MediaRecyclerAdapter adapter = new MediaRecyclerAdapter(context);
        adapter.submitList(entries);
        GridLayoutManager.SpanSizeLookup lookup = adapter.createSpanLookup(4);
        assertEquals(4, lookup.getSpanSize(0));
        assertEquals(1, lookup.getSpanSize(1));
    }

    @Test
    public void buildEntriesNumbersSimilarGroups() {
        List<Models.MediaItem> items = sampleItems(4);
        items.get(0).similarLeader = 10L;
        items.get(1).similarLeader = 10L;
        items.get(2).similarLeader = 20L;
        items.get(3).similarLeader = 20L;
        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put("10", 2);
        counts.put("20", 2);

        List<MediaRecyclerAdapter.Entry> entries = MediaRecyclerAdapter.buildEntries(
                items, 3, "day", MediaSections.SIMILAR_GROUPS, 1, counts, TimeZone.getTimeZone("UTC"));
        List<MediaRecyclerAdapter.Entry> headers = new ArrayList<>();
        for (MediaRecyclerAdapter.Entry e : entries) if (e.header) headers.add(e);
        assertEquals(2, headers.size());
        assertEquals("1", headers.get(0).label);
        assertEquals("2", headers.get(1).label);
    }

    @Test
    public void payloadSelectionUpdatesOverlayWithoutReloadingImage() {
        Context context = RuntimeEnvironment.getApplication();
        MediaRecyclerView view = new MediaRecyclerView(context);
        view.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 1080, 1920);

        MediaAdapter bridge = new MediaAdapter(context);
        List<Models.MediaItem> items = sampleItems(6);
        bridge.setItems(items);
        view.setMediaAdapter(bridge);

        MediaRecyclerAdapter adapter = view.recyclerAdapter();
        int mediaPos = -1;
        for (int i = 0; i < adapter.getItemCount(); i++) {
            if (adapter.getItemViewType(i) == MediaRecyclerAdapter.TYPE_MEDIA) {
                mediaPos = i;
                break;
            }
        }
        assertTrue(mediaPos >= 0);

        MediaRecyclerAdapter.MediaHolder holder =
                (MediaRecyclerAdapter.MediaHolder) adapter.onCreateViewHolder(view, MediaRecyclerAdapter.TYPE_MEDIA);
        adapter.onBindViewHolder(holder, mediaPos);
        assertTrue(holder.image instanceof MediaAdapter.FadeImageView);
        assertEquals(View.GONE, holder.overlay.getVisibility());

        // Inject a synthetic sentinel bitmap to confirm PAYLOAD_SELECTION does NOT replace image drawable
        Bitmap sentinel = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        holder.image.setImageBitmap(sentinel);
        Object drawableBefore = holder.image.getDrawable();

        Set<Long> selected = new LinkedHashSet<>();
        selected.add(items.get(0).id);
        adapter.setSelectionState(true, selected);
        adapter.onBindViewHolder(holder, mediaPos, Collections.singletonList(MediaRecyclerAdapter.PAYLOAD_SELECTION));

        assertEquals(View.VISIBLE, holder.overlay.getVisibility());
        assertTrue(holder.itemView.isSelected());
        assertSame("PAYLOAD_SELECTION must not reload or overwrite thumbnail drawable",
                drawableBefore, holder.image.getDrawable());
    }

    @Test
    public void pinchColumnsClampsPersistsAndUpdatesGridLayoutManager() {
        Context context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("display", 0).edit().clear().apply();

        MediaRecyclerView view = new MediaRecyclerView(context);
        MediaAdapter bridge = new MediaAdapter(context);
        bridge.setItems(sampleItems(12));
        view.setMediaAdapter(bridge);
        view.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 1080, 1920);

        view.stepPinchColumns(5);
        assertEquals(5, view.mediaColumns());
        assertEquals(5, view.gridLayoutManager().getSpanCount());
        assertEquals(5, context.getSharedPreferences("display", 0).getInt("columns", -1));

        view.stepPinchColumns(99);
        assertEquals(6, view.mediaColumns());
        view.stepPinchColumns(1);
        assertEquals(2, view.mediaColumns());
        assertNotNull(view.scrollAnchor());
    }

    @Test
    public void thumbnailPrefetchSkipsOfflineAndMemoryCachedAndHandsOffToView() {
        Context context = RuntimeEnvironment.getApplication();
        ThumbnailLoader loader = ThumbnailLoader.get(context);
        loader.clearMemory();

        Models.MediaItem offline = sampleItems(1).get(0);
        offline.offline = true;
        loader.prefetch(offline, 200);

        Models.MediaItem cachedItem = sampleItems(2).get(1);
        Bitmap bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        String key = ThumbnailLoader.key(cachedItem.uri, 200, cachedItem.dateModified + ":" + cachedItem.size, cachedItem.video);
        loader.memory.put(key, bmp);
        loader.prefetch(cachedItem, 200);
        assertSame(bmp, loader.peek(cachedItem, 200));

        ImageView target = new ImageView(context);
        loader.load(cachedItem, target, 200);
        assertEquals(key, target.getTag());
        assertNotNull(target.getDrawable());
    }

    @Test
    public void pullScanLayoutAcceptsRecyclerViewTarget() {
        Context context = RuntimeEnvironment.getApplication();
        PullScanLayout pull = new PullScanLayout(context);
        MediaRecyclerView grid = new MediaRecyclerView(context);
        pull.addView(grid);
        assertEquals(1, pull.getChildCount());
        assertFalse(grid.canScrollVertically(-1));
    }

    @Test
    public void sharedRecycledViewPoolIsReusedAcrossMediaRecyclerViewInstances() {
        Context context = RuntimeEnvironment.getApplication();
        MediaRecyclerView first = new MediaRecyclerView(context);
        MediaRecyclerView second = new MediaRecyclerView(context);
        assertSame("All MediaRecyclerView instances with the same theme should share a RecycledViewPool",
                first.getRecycledViewPool(), second.getRecycledViewPool());
        assertTrue(first.gridLayoutManager().getRecycleChildrenOnDetach());
    }

    @Test
    public void prefixRowsOccupyFullSpanAndPreservePrefixScrollAnchor() {
        Context context = RuntimeEnvironment.getApplication();
        MediaRecyclerView grid = new MediaRecyclerView(context);
        MediaAdapter bridge = new MediaAdapter(context);
        bridge.setItems(sampleItems(6));
        grid.setMediaAdapter(bridge);
        grid.setPrefix(new MediaRecyclerView.Prefix() {
            @Override
            public int count() {
                return 2;
            }

            @Override
            public View view(int position, View recycled, android.view.ViewGroup parent) {
                android.widget.TextView tv = recycled instanceof android.widget.TextView
                        ? (android.widget.TextView) recycled : new android.widget.TextView(context);
                tv.setText("Prefix " + position);
                tv.setLayoutParams(new android.view.ViewGroup.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 40)));
                return tv;
            }
        });

        assertTrue(grid.hasPrefix());
        assertEquals(2, grid.prefixCount());
        MediaRecyclerAdapter adapter = grid.recyclerAdapter();
        assertEquals(MediaRecyclerAdapter.TYPE_PREFIX, adapter.getItemViewType(0));
        assertEquals(MediaRecyclerAdapter.TYPE_PREFIX, adapter.getItemViewType(1));
        GridLayoutManager.SpanSizeLookup lookup = grid.gridLayoutManager().getSpanSizeLookup();
        assertEquals(grid.mediaColumns(), lookup.getSpanSize(0));
        assertEquals(grid.mediaColumns(), lookup.getSpanSize(1));

        grid.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        grid.layout(0, 0, 1080, 1920);
        long[] anchor = grid.scrollAnchor();
        assertNotNull(anchor);
        assertEquals(Long.MIN_VALUE, anchor[0]);
        assertEquals(0L, anchor[1]);

        grid.setFirstWindow(false);
        assertFalse(grid.hasPrefix());
        assertEquals(0, grid.prefixCount());
    }
}
