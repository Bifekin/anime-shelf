package com.animeshelf.app;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import com.animeshelf.app.grid.MediaRecyclerAdapter;
import com.animeshelf.app.grid.MediaRecyclerView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34}, qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MediaRecyclerAdapterStackOutlineTest {
    private static Models.MediaItem image(long id, long stack) {
        Models.MediaItem item = new Models.MediaItem();
        item.id = id;
        item.name = "photo-" + id;
        item.uri = null; // No background thumbnail requests in these binding tests.
        item.stackId = stack;
        item.stackVisibleCount = stack == 0 ? 1 : 2;
        return item;
    }

    private static final class Outline extends GradientDrawable {
        int strokes, fills, width, stroke, fill;

        @Override public void setStroke(int width, int color) {
            this.width = width;
            stroke = color;
            strokes++;
            super.setStroke(width, color);
        }

        @Override public void setColor(int color) {
            fill = color;
            fills++;
            super.setColor(color);
        }
    }

    @Test public void adjacentExpandedStacksReuseTheDrawableAndOnlyRepaintWhenColorChanges() {
        Context context = RuntimeEnvironment.getApplication();
        var grid = new MediaRecyclerView(context);
        var data = new MediaAdapter(context);
        grid.setMediaAdapter(data);
        LibraryQuery query = new LibraryQuery();
        query.grouping = "none";
        grid.configure(query);
        var a = image(1, 6);
        var b = image(2, 6);
        var c = image(3, 7);
        var d = image(4, 7);
        grid.setInlineStacks(List.of(a, c), Map.of(6L, List.of(a, b), 7L, List.of(c, d)));
        data.setItems(List.of(a, b, c, d));
        var adapter = grid.recyclerAdapter();
        var holder = adapter.onCreateViewHolder(grid, MediaRecyclerAdapter.TYPE_MEDIA);
        var outline = new Outline();
        ReflectionHelpers.setField(holder, "stackOutline", outline);
        for (int i = 0; i < 4; i++) {
            adapter.onBindViewHolder(holder, i);
            int color = i < 2 ? 0x38bdf8 : 0xf59e0b;
            assertSame(outline, holder.itemView.getForeground());
            assertEquals(3, outline.width);
            assertEquals(0xe6000000 | color, outline.stroke);
            assertEquals(0x1a000000 | color, outline.fill);
            assertEquals(i / 2 + 1, outline.strokes);
            assertEquals(outline.strokes, outline.fills);
        }
        adapter.onViewRecycled(holder);
        assertNull(holder.itemView.getForeground());
    }

    @Test public void similarMembersShowCompactPassiveBadgesAndOrdinaryRowsClearThem() {
        var grid = new MediaRecyclerView(RuntimeEnvironment.getApplication());
        var adapter = grid.recyclerAdapter();
        adapter.setCellSide(132);
        var primary = image(1, 6);
        primary.stackPrimary = true;
        var member = image(2, 6);
        var other = image(3, 7);
        var single = image(4, 0);
        adapter.submitList(List.of(MediaRecyclerAdapter.Entry.media(primary, 0),
                MediaRecyclerAdapter.Entry.media(member, 1), MediaRecyclerAdapter.Entry.media(other, 2),
                MediaRecyclerAdapter.Entry.media(single, 3)));
        adapter.setShowInlineStackOutline(false);
        adapter.setOnStackClick(item -> fail("Similar thumbnails must open the photo"));
        adapter.setOnStackOpen(id -> fail("Similar thumbnails must keep their normal long press"));
        adapter.setHighlightMemberStacks(true);
        var holder = adapter.onCreateViewHolder(grid, MediaRecyclerAdapter.TYPE_MEDIA);
        adapter.onBindViewHolder(holder, 0);
        TextView badge = ReflectionHelpers.getField(holder, "stackBadge");
        View hit = ReflectionHelpers.getField(holder, "stackBadgeHit");
        assertEquals("★", badge.getText().toString());
        assertEquals("主图", badge.getContentDescription());
        assertFalse(hit.isClickable());
        assertFalse(hit.isLongClickable());
        for (int i = 1; i <= 2; i++) {
            adapter.onBindViewHolder(holder, i);
            assertEquals(0, adapter.getItem(i).expandedStackId);
            assertNotNull(holder.itemView.getForeground());
            assertEquals("⧉", badge.getText().toString());
            assertEquals("堆叠成员", badge.getContentDescription());
            assertEquals(18, badge.getLayoutParams().width);
            assertEquals(i == 1 ? 0xff38bdf8 : 0xfff59e0b, badge.getCurrentTextColor());
            assertFalse(hit.isClickable());
            assertFalse(hit.isLongClickable());
            assertFalse(hit.isFocusable());
        }
        adapter.onBindViewHolder(holder, 3);
        assertNull(holder.itemView.getForeground());
        assertEquals(View.GONE, hit.getVisibility());

        List<Object> changes = new ArrayList<>();
        adapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
            @Override public void onItemRangeChanged(int start, int count, Object payload) { changes.add(payload); }
        });
        adapter.onBindViewHolder(holder, 1);
        adapter.setHighlightMemberStacks(false);
        adapter.setHighlightMemberStacks(false);
        assertEquals(1, changes.size());
        adapter.onBindViewHolder(holder, 1, changes);
        assertNull(holder.itemView.getForeground());
        assertEquals("⧉ 2", badge.getText().toString());
        assertEquals(0xffffffff, badge.getCurrentTextColor());
        assertTrue(hit.isClickable());
        assertTrue(hit.isLongClickable());
        adapter.onViewRecycled(holder);
        assertEquals(View.GONE, hit.getVisibility());
        assertFalse(hit.isClickable());
    }

    @Test public void similarBadgeTouchesReachTheUnderlyingThumbnail() {
        try (var host = Robolectric.buildActivity(android.app.Activity.class).setup().visible()) {
            var grid = new MediaRecyclerView(host.get());
            var data = new MediaAdapter(host.get());
            grid.setMediaAdapter(data);
            host.get().setContentView(grid);
            var query = new LibraryQuery();
            query.grouping = "none";
            grid.configure(query);
            var taps = new ArrayList<Integer>();
            grid.setOnMediaClickListener(taps::add);
            grid.recyclerAdapter().setHighlightMemberStacks(true);
            grid.recyclerAdapter().setOnStackClick(item -> fail("Unexpected expand"));
            data.setItems(List.of(image(1, 8)));
            GalleryInteractionTest.layout(grid, 360, 540);
            var holder = grid.getChildViewHolder(grid.getChildAt(0));
            TextView badge = ReflectionHelpers.getField(holder, "stackBadge");
            var bounds = new android.graphics.Rect();
            badge.getDrawingRect(bounds);
            grid.offsetDescendantRectToMyCoords(badge, bounds);
            long time = android.os.SystemClock.uptimeMillis();
            GalleryInteractionTest.touch(grid, android.view.MotionEvent.ACTION_DOWN, bounds.centerX(), bounds.centerY(), time);
            GalleryInteractionTest.touch(grid, android.view.MotionEvent.ACTION_UP, bounds.centerX(), bounds.centerY(), time);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals(List.of(0), taps);
        }
    }

    private static List<MediaRecyclerAdapter.Entry> headerPage(int flags) {
        var item = image(9, 0);
        item.similarLeader = 123;
        item.similarName = "long-example-name.jpg";
        item.similarFlags = flags;
        return MediaRecyclerAdapter.buildEntries(List.of(item), 3, MediaSections.SIMILAR_GROUPS,
                "name", 1, Map.of("123", 25), TimeZone.getDefault());
    }

    @Test public void partialPageShowsFullGroupFlagsAndRebindsWhenOnlyFlagsChange() {
        var grid = new MediaRecyclerView(RuntimeEnvironment.getApplication());
        var adapter = grid.recyclerAdapter();
        adapter.submitList(headerPage(7));
        var holder = (MediaRecyclerAdapter.HeaderHolder) adapter.onCreateViewHolder(grid, MediaRecyclerAdapter.TYPE_HEADER);
        adapter.onBindViewHolder(holder, 0);
        var header = holder.header;
        ViewGroup left = (ViewGroup) header.getChildAt(0);
        assertEquals("long-example-name.jpg，25 项，跨目录，完全同图，同名", header.getContentDescription());
        for (int i = 2; i < 5; i++) assertEquals(View.VISIBLE, left.getChildAt(i).getVisibility());
        var changed = new ArrayList<Integer>();
        adapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
            @Override public void onItemRangeChanged(int start, int count, Object payload) { changed.add(start); }
        });
        adapter.submitList(headerPage(1));
        assertEquals(List.of(0), changed);
        adapter.onBindViewHolder(holder, 0);
        assertEquals(View.VISIBLE, left.getChildAt(2).getVisibility());
        assertEquals(View.GONE, left.getChildAt(3).getVisibility());
        assertEquals(View.GONE, left.getChildAt(4).getVisibility());
        adapter.submitList(headerPage(0));
        adapter.onBindViewHolder(holder, 0);
        assertEquals(View.GONE, left.getChildAt(2).getVisibility());
        assertEquals("long-example-name.jpg，25 项", header.getContentDescription());
    }
}
