package com.animeshelf.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.view.MotionEvent;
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

    @Test public void largeExpandedGroupStaysWithRepresentativeWithoutExtraCells() {
        Context context=RuntimeEnvironment.getApplication();
        MediaRecyclerView grid=new MediaRecyclerView(context);
        MediaAdapter data=new MediaAdapter(context);
        grid.setMediaAdapter(data);
        List<Models.MediaItem> images=sampleItems(20);
        Models.MediaItem cover=images.get(0), next=images.get(19);
        cover.stackId=5;
        next.dateModified=cover.dateModified-6*86_400_000L;
        grid.setInlineStacks(List.of(cover,next),Map.of(5L,images.subList(0,19)));
        data.setItems(images);
        var adapter=grid.recyclerAdapter();
        var entries=adapter.getCurrentList();
        int shown=0;
        int mediaCount=0;
        for(int i=0;i<entries.size();i++){
            var entry=entries.get(i);
            assertTrue(entry.header||entry.isMedia());
            if(entry.isMedia())mediaCount++;
            if(entry.isMedia()&&entry.expandedStackId==5){
                assertEquals(shown,entry.mediaIndex);
                assertEquals(shown==0,entry.expandedStackCover);
                shown++;
            }
        }
        assertEquals(20,mediaCount);
        assertEquals(19,shown);
        assertEquals(next.id,entries.get(entries.size()-1).media.id);
    }

    @Test public void reviewHeaderReceivesTouchesEvenWithGroupLongPressListener(){
        try(var host=org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible()){
            var activity=host.get();
            MediaRecyclerView grid=new MediaRecyclerView(activity);
            MediaAdapter data=new MediaAdapter(activity);
            grid.setMediaAdapter(data);
            activity.setContentView(grid);
            LibraryQuery scope=new LibraryQuery();
            scope.grouping=MediaSections.SIMILAR_GROUPS;
            scope.sort="name";
            grid.configure(scope);
            List<Models.MediaItem> items=sampleItems(2);
            for(var item:items){item.similarLeader=10;item.similarName="Representative.png";}
            data.setItems(items);
            List<String> actions=new ArrayList<>();
            grid.setOnGroupLongClickListener((key,view)->actions.add("hold "+key));
            var review=new MediaRecyclerAdapter.GroupReview(){
                @Override public void select(String key){actions.add("select "+key);}
                @Override public void stack(String key){actions.add("stack "+key);}
                @Override public void ignore(String key){actions.add("ignore "+key);}
            };
            grid.recyclerAdapter().setGroupReview(review,false,Map.of());
            GalleryInteractionTest.layout(grid,360,540);
            var header=(android.view.ViewGroup)grid.getChildAt(0);
            tapPart(grid,header.getChildAt(0));
            assertTrue(actions.isEmpty());
            long now=android.os.SystemClock.uptimeMillis();
            assertTrue(GalleryInteractionTest.touch(grid,android.view.MotionEvent.ACTION_DOWN,30,20,now));
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(
                    android.view.ViewConfiguration.getLongPressTimeout()+100,java.util.concurrent.TimeUnit.MILLISECONDS);
            GalleryInteractionTest.touch(grid,android.view.MotionEvent.ACTION_UP,30,20,now);
            assertEquals(List.of("select 10"),actions);
            var actionsRow=(android.view.ViewGroup)header.getChildAt(1);
            tapPart(grid,actionsRow.getChildAt(0));
            tapPart(grid,actionsRow.getChildAt(1));

            grid.recyclerAdapter().setGroupReview(review,true,Map.of(10L,1));
            GalleryInteractionTest.layout(grid,360,540);
            header=(android.view.ViewGroup)grid.getChildAt(0);
            tapPart(grid,((android.view.ViewGroup)header.getChildAt(1)).getChildAt(2));
            assertEquals(List.of("select 10","stack 10","ignore 10"),actions);
            assertTrue(header.performLongClick());
            assertEquals(List.of("select 10","stack 10","ignore 10","select 10"),actions);
        }
    }

    private static void tapPart(MediaRecyclerView grid,View part){
        android.graphics.Rect bounds=new android.graphics.Rect();
        part.getDrawingRect(bounds);
        grid.offsetDescendantRectToMyCoords(part,bounds);
        tapAt(grid,bounds.centerX(),bounds.centerY());
    }

    private static void tapAt(MediaRecyclerView grid,float x,float y){
        long now=android.os.SystemClock.uptimeMillis();
        assertTrue(GalleryInteractionTest.touch(grid,android.view.MotionEvent.ACTION_DOWN,x,y,now));
        assertTrue(GalleryInteractionTest.touch(grid,android.view.MotionEvent.ACTION_UP,x,y,now));
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    }

    @Test public void ordinaryTilesSkipStackViewsAndPooledBadgesUseTheCurrentGallery() {
        Context context = RuntimeEnvironment.getApplication();
        var grid = new MediaRecyclerView(context);
        var adapter = grid.recyclerAdapter();
        var images = sampleItems(3);
        images.forEach(item -> item.offline = true);
        images.get(1).stackId = 11;
        images.get(2).stackId = 12;
        images.get(1).stackVisibleCount = images.get(2).stackVisibleCount = 2;
        adapter.submitList(mediaEntries(images));
        List<Long> actions = new ArrayList<>();
        adapter.setOnStackClick(item -> actions.add(item.id));
        var holder = adapter.onCreateViewHolder(grid, MediaRecyclerAdapter.TYPE_MEDIA);
        adapter.onBindViewHolder(holder, 0);
        assertNull(org.robolectric.util.ReflectionHelpers.getField(holder, "stackBadgeHit"));
        assertNull(org.robolectric.util.ReflectionHelpers.getField(holder, "stackOutline"));

        adapter.onBindViewHolder(holder, 1);
        View hit = org.robolectric.util.ReflectionHelpers.getField(holder, "stackBadgeHit");
        assertTrue(hit.performClick());
        adapter.onViewRecycled(holder);
        var other = new MediaRecyclerAdapter(context);
        other.setOnStackClick(item -> actions.add(-item.id));
        other.setOnStackOpen(actions::add);
        other.submitList(mediaEntries(images));
        other.onBindViewHolder(holder, 2);
        assertSame(hit, org.robolectric.util.ReflectionHelpers.getField(holder, "stackBadgeHit"));
        assertTrue(hit.performClick());
        assertTrue(hit.performLongClick());
        other.onBindViewHolder(holder, 0);
        assertEquals(View.GONE, hit.getVisibility());
        hit.performClick();
        assertEquals(List.of(2L, -3L, 12L), actions);
    }

    @Test public void selectionAcrossPagesOnlyChecksMembershipInTheCurrentWindow() {
        Context context = RuntimeEnvironment.getApplication();
        var grid = new MediaRecyclerView(context);
        var source = new MediaAdapter(context) {
            final Set<Long> library = new java.util.AbstractSet<>() {
                @Override public int size() { return 100_000; }
                @Override public boolean contains(Object id) { return (Long) id % 2 == 0; }
                @androidx.annotation.NonNull @Override public java.util.Iterator<Long> iterator() {
                    throw new AssertionError("Full selection scan");
                }
            };
            @Override public Set<Long> getSelected() { return library; }
        };
        var query = new LibraryQuery();
        query.grouping = "none";
        grid.configure(query);
        source.setSelectionMode(true);
        grid.setMediaAdapter(source);
        var images = sampleItems(6);
        var adapter = grid.recyclerAdapter();
        var holder = adapter.onCreateViewHolder(grid, MediaRecyclerAdapter.TYPE_MEDIA);
        for (int start : new int[]{0, 3, 0}) {
            source.replaceWindow(images.subList(start, start + 3));
            for (int i = 0; i < 3; i++) {
                adapter.onBindViewHolder(holder, i, List.of(MediaRecyclerAdapter.PAYLOAD_SELECTION));
                assertEquals(images.get(start + i).id % 2 == 0, holder.itemView.isSelected());
            }
        }
    }

    @Test public void videoCoverSignalRebindsOnlyTheMatchingMediaRow(){
        try(var host=org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible()){
            var grid=new MediaRecyclerView(host.get());
            var data=new MediaAdapter(host.get());
            grid.setMediaAdapter(data);
            host.get().setContentView(grid);
            LibraryQuery scope=new LibraryQuery();
            scope.grouping="none";
            grid.configure(scope);
            var videos=sampleItems(3);
            for(var video:videos)video.video=true;
            data.setItems(videos);
            GalleryInteractionTest.layout(grid,360,440);
            List<Integer> changes=new ArrayList<>();
            grid.recyclerAdapter().registerAdapterDataObserver(new androidx.recyclerview.widget.RecyclerView.AdapterDataObserver(){
                @Override public void onChanged(){fail("Unexpected grid refresh");}
                @Override public void onItemRangeChanged(int start,int count){
                    assertEquals(1,count);
                    changes.add(start);
                }
            });
            MediaRecyclerAdapter.videoCoverChanged(videos.get(1).id,12500);
            assertEquals(List.of(1),changes);
            assertEquals(0,videos.get(0).coverFrameMs);
            assertEquals(12500,videos.get(1).coverFrameMs);
            assertEquals(0,videos.get(2).coverFrameMs);
        }
    }

    @Test public void rebindingAnUnchangedStackBadgeDoesNotRequestLayout(){
        Context context=RuntimeEnvironment.getApplication();
        class Badge extends android.widget.TextView {
            int layoutRequests;
            Badge(){super(context);}
            @Override public void requestLayout(){
                layoutRequests++;
                super.requestLayout();
            }
        }
        Badge badge=new Badge();
        badge.setLayoutParams(new android.widget.FrameLayout.LayoutParams(-2,18));
        badge.setBackground(new android.graphics.drawable.GradientDrawable());
        ThumbnailDecorations.bindStackBadge(badge,132,"⧉ 5",false,false);
        badge.layoutRequests=0;
        ThumbnailDecorations.bindStackBadge(badge,132,"⧉ 5",false,false);
        assertEquals(0,badge.layoutRequests);

        ThumbnailDecorations.bindStackBadge(badge,132,"★",true,false);
        assertEquals("★",badge.getText().toString());
        assertEquals(0xffffe08c,badge.getCurrentTextColor());
        assertTrue(badge.layoutRequests>0);
    }

    @Test public void stackBadgeScalesWithStatusIconsAndKeepsItsOwnTouchTarget(){
        try(var host=org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible()){
            var activity=host.get();
            MediaRecyclerView grid=new MediaRecyclerView(activity);
            grid.setItemAnimator(null);
            MediaAdapter data=new MediaAdapter(activity);
            grid.setMediaAdapter(data);
            activity.setContentView(grid);
            LibraryQuery scope=new LibraryQuery();
            scope.grouping="none";
            grid.configure(scope);
            grid.setMediaColumns(4);
            Models.MediaItem cover=sampleItems(1).get(0);
            cover.stackId=7;
            cover.stackVisibleCount=2;
            cover.favorite=true;
            List<String> actions=new ArrayList<>();
            grid.recyclerAdapter().setOnStackClick(item->actions.add("toggle "+item.id));
            grid.recyclerAdapter().setOnStackOpen(stack->actions.add("open "+stack));
            grid.setOnMediaClickListener(index->actions.add("tile "+index));
            data.setItems(List.of(cover));
            GalleryInteractionTest.layout(grid,360,440);

            View tile=grid.getChildAt(0);
            var holder=grid.getChildViewHolder(tile);
            View hit=org.robolectric.util.ReflectionHelpers.getField(holder,"stackBadgeHit");
            android.widget.TextView badge=org.robolectric.util.ReflectionHelpers.getField(holder,"stackBadge");
            assertEquals("⧉ 2",badge.getText().toString());
            assertEquals(tile.findViewById(R.id.badgeFav).getHeight(),badge.getHeight());
            assertTrue(badge.getHeight()<Ui.dp(activity,18));
            assertEquals(0xdb2544a0,((android.graphics.drawable.GradientDrawable)badge.getBackground()).getColor().getDefaultColor());
            assertTrue(hit.getWidth()>=Ui.dp(activity,36));
            assertTrue(hit.getHeight()>=Ui.dp(activity,36));

            android.graphics.Rect bounds=new android.graphics.Rect(0,0,hit.getWidth(),hit.getHeight());
            grid.offsetDescendantRectToMyCoords(hit,bounds);
            tapAt(grid,bounds.centerX(),bounds.bottom-2);
            assertEquals(List.of("toggle 1"),actions);
            assertTrue(hit.performLongClick());
            assertEquals(List.of("toggle 1","open 7"),actions);

            List<Models.MediaItem> expanded=sampleItems(2);
            expanded.set(0,cover);
            grid.setInlineStacks(List.of(cover),Map.of(cover.stackId,expanded));
            data.setItems(expanded);
            GalleryInteractionTest.layout(grid,360,440);
            holder=grid.getChildViewHolder(grid.getChildAt(0));
            badge=org.robolectric.util.ReflectionHelpers.getField(holder,"stackBadge");
            assertEquals("−",badge.getText().toString());
            assertEquals(badge.getWidth(),badge.getHeight());
            assertNotNull(holder.itemView.getForeground());
            grid.recyclerAdapter().setShowInlineStackOutline(false);
            GalleryInteractionTest.layout(grid,360,440);
            holder=grid.getChildViewHolder(grid.getChildAt(0));
            assertNull(holder.itemView.getForeground());
            badge=org.robolectric.util.ReflectionHelpers.getField(holder,"stackBadge");
            assertEquals("−",badge.getText().toString());
            assertEquals(View.VISIBLE,((View)badge.getParent()).getVisibility());
            grid.recyclerAdapter().setShowInlineStackOutline(true);
            GalleryInteractionTest.layout(grid,360,440);
            assertNotNull(grid.getChildAt(0).getForeground());

            Models.MediaItem primary=sampleItems(1).get(0);
            primary.stackId=cover.stackId;
            primary.stackPrimary=true;
            grid.setInlineStacks(null,Map.of());
            data.setItems(List.of(primary));
            GalleryInteractionTest.layout(grid,360,440);
            holder=grid.getChildViewHolder(grid.getChildAt(0));
            hit=org.robolectric.util.ReflectionHelpers.getField(holder,"stackBadgeHit");
            badge=org.robolectric.util.ReflectionHelpers.getField(holder,"stackBadge");
            assertEquals("★",badge.getText().toString());
            assertEquals("主图",badge.getContentDescription());
            assertEquals(0xffffe08c,badge.getCurrentTextColor());
            assertFalse(hit.isClickable());
            assertFalse(hit.isLongClickable());
            assertFalse(badge.isClickable());
            assertFalse(badge.isLongClickable());
            tapPart(grid,badge);
            assertEquals(List.of("toggle 1","open 7","tile 0"),actions);
        }
    }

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
    public void buildEntriesShowsSimilarGroupRepresentatives() {
        List<Models.MediaItem> items = sampleItems(4);
        items.get(0).similarLeader = 10L;
        items.get(1).similarLeader = 10L;
        items.get(2).similarLeader = 20L;
        items.get(3).similarLeader = 20L;
        for(var item:items)item.similarName=item.similarLeader==10L?"新图 A.png":"新图 B.png";
        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put("10", 2);
        counts.put("20", 2);

        List<MediaRecyclerAdapter.Entry> entries = MediaRecyclerAdapter.buildEntries(
                items, 3, MediaSections.SIMILAR_GROUPS, "name", 1, counts, TimeZone.getTimeZone("UTC"));
        List<MediaRecyclerAdapter.Entry> headers = new ArrayList<>();
        for (MediaRecyclerAdapter.Entry e : entries) if (e.header) headers.add(e);
        assertEquals(2, headers.size());
        assertEquals("新图 A.png", headers.get(0).label);
        assertEquals("新图 B.png", headers.get(1).label);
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
        holder.image.setTag("retired");
        adapter.onViewRecycled(holder);
        assertNull(holder.image.getTag());
        assertNull(holder.image.getDrawable());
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

        view.setMediaColumns(3);
        assertFalse(context.getSharedPreferences("display", 0).contains("columns"));
        view.stepPinchColumns(5);
        assertEquals(5, view.mediaColumns());
        assertEquals(5, view.gridLayoutManager().getSpanCount());
        assertEquals(5, context.getSharedPreferences("display", 0).getInt("columns", -1));

        view.stepPinchColumns(99);
        assertEquals(MediaPresentation.maxColumns(context, 1080), view.mediaColumns());
        view.stepPinchColumns(1);
        assertEquals(1, view.mediaColumns());
        assertEquals(1, MediaPresentation.read(context).columns());
        assertFalse(MediaPresentation.read(context).automatic());
        assertNotNull(view.scrollAnchor());
    }

    private static void spread(MediaRecyclerView grid, long down, int action, long dt, int radius) {
        var fingers = new MotionEvent.PointerProperties[2];
        var positions = new MotionEvent.PointerCoords[2];
        for (int i=0; i<2; i++) {
            fingers[i] = new MotionEvent.PointerProperties();
            fingers[i].id = i;
            fingers[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            positions[i] = new MotionEvent.PointerCoords();
            positions[i].x = 267;
            positions[i].y = 270 + (i == 0 ? -radius : radius);
            positions[i].pressure = positions[i].size = 1;
        }
        var event = MotionEvent.obtain(down, down + dt, action, action == MotionEvent.ACTION_DOWN ? 1 : 2,
                fingers, positions, 0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
        try { grid.dispatchTouchEvent(event); }
        finally { event.recycle(); }
    }

    @Test @Config(qualifiers="w360dp-h720dp-mdpi")
    public void reachingSingleColumnRequiresDeliberateSpreadAndFollowsTheTouchedTile() {
        Context context = RuntimeEnvironment.getApplication();
        MediaPresentation.saveColumns(context, 2);
        MediaRecyclerView grid = new MediaRecyclerView(context);
        LibraryQuery query = new LibraryQuery();
        query.grouping = "none";
        grid.configure(query);
        MediaAdapter data = new MediaAdapter(context);
        var items = sampleItems(16);
        for (var item : items) item.offline = true;
        data.setItems(items);
        grid.setMediaAdapter(data);
        GalleryInteractionTest.layout(grid, 360, 640);
        int target = grid.mediaPositionAt(267, 270);
        assertEquals(3, target);
        long down = android.os.SystemClock.uptimeMillis();
        spread(grid, down, MotionEvent.ACTION_DOWN, 0, 24);
        spread(grid, down, MotionEvent.ACTION_POINTER_DOWN | 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT, 10, 24);
        spread(grid, down, MotionEvent.ACTION_MOVE, 20, 92);
        spread(grid, down, MotionEvent.ACTION_MOVE, 30, 116);
        assertEquals(2, grid.mediaColumns());
        spread(grid, down, MotionEvent.ACTION_MOVE, 40, 148);
        spread(grid, down, MotionEvent.ACTION_CANCEL, 50, 148);
        GalleryInteractionTest.layout(grid, 360, 640);
        assertEquals(1, grid.mediaColumns());
        assertEquals(target, grid.mediaPositionAt(267, 270));
    }

    @Test @Config(qualifiers="w360dp-h720dp-mdpi")
    public void galleryPinchFollowsFocusWithoutOverwritingColumnsOrSelection() {
        var c = RuntimeEnvironment.getApplication();
        c.getSharedPreferences("display", 0).edit().clear().apply();
        new MediaPresentation(MediaRecyclerView.LAYOUT_JUSTIFIED, 5, false, true, 2, true).save(c);
        var grid = new MediaRecyclerView(c);
        var query = new LibraryQuery();
        query.grouping = "none";
        grid.configure(query);
        var bridge = new MediaAdapter(c);
        List<Models.MediaItem> items = sampleItems(90);
        for (int i = 0; i < items.size(); i++) {
            var m = items.get(i);
            m.offline = true;
            m.width = i % 3 == 0 ? 160 : 90;
            m.height = 120;
        }
        bridge.setItems(items);
        grid.setMediaAdapter(bridge);
        grid.setItemAnimator(null);
        GalleryInteractionTest.layout(grid, 360, 640);
        grid.scrollToMedia(40, false, false);
        GalleryInteractionTest.layout(grid, 360, 640);
        int focus = grid.mediaPositionAt(267, 270);
        assertTrue(focus >= 40);
        long id = items.get(focus).id;
        bridge.setSelectionMode(true);
        bridge.toggle(id);
        GalleryInteractionTest.layout(grid, 360, 640);
        var list = grid.recyclerAdapter().getCurrentList();
        long down = android.os.SystemClock.uptimeMillis();
        spread(grid, down, MotionEvent.ACTION_DOWN, 0, 24);
        spread(grid, down, MotionEvent.ACTION_POINTER_DOWN | 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT, 10, 24);
        spread(grid, down, MotionEvent.ACTION_MOVE, 20, 92);
        spread(grid, down, MotionEvent.ACTION_MOVE, 30, 126);
        spread(grid, down, MotionEvent.ACTION_CANCEL, 40, 126);
        GalleryInteractionTest.layout(grid, 360, 640);
        assertEquals(208, MediaPresentation.galleryHeightDp(c));
        assertSame(list, grid.recyclerAdapter().getCurrentList());
        View focused = grid.findViewWithTag(id);
        assertNotNull(focused);
        assertTrue(focused.getTop() <= 270 && focused.getBottom() >= 270);
        assertEquals(Set.of(id), bridge.getSelected());
        assertEquals(5, MediaPresentation.read(c).columns());
        assertTrue(grid.estimatedColumns() <= 2);
        assertTrue(grid.gridLayoutManager().getColumnCountForAccessibility(null,null) < 8);
        for (int i = 0; i < 30; i++) {
            grid.stepPinchColumns(i % 2 == 0 ? 6 : 4);
            GalleryInteractionTest.layout(grid, 360, 640);
            assertSame(list, grid.recyclerAdapter().getCurrentList());
        }
        long anchor = grid.scrollAnchor()[0];
        new MediaPresentation("grid", 5, false, true, 2, true).save(c);
        grid.refreshPresentation();
        GalleryInteractionTest.layout(grid, 360, 640);
        assertFalse(grid.isJustified());
        assertEquals(5, grid.gridLayoutManager().getSpanCount());
        assertNotNull(grid.findViewWithTag(anchor));
        assertEquals(Set.of(id), bridge.getSelected());
    }

    @Test @Config(qualifiers="w360dp-h720dp-mdpi")
    public void fixedTabletColumnsSurviveNarrowWindowAndLocalPickerPinch() {
        Context context = RuntimeEnvironment.getApplication();
        MediaPresentation.saveColumns(context, 9);
        MediaRecyclerView grid = new MediaRecyclerView(context);
        GalleryInteractionTest.layout(grid, 900, 600);
        assertEquals(9, grid.mediaColumns());
        GalleryInteractionTest.layout(grid, 360, 600);
        assertEquals(6, grid.mediaColumns());
        assertEquals(9, MediaPresentation.read(context).columns());
        GalleryInteractionTest.layout(grid, 900, 600);
        assertEquals(9, grid.mediaColumns());

        grid.setPresentationEnabled(false);
        grid.stepPinchColumns(2);
        assertEquals(2, grid.mediaColumns());
        assertEquals(9, MediaPresentation.read(context).columns());
        grid.setPresentationEnabled(true);
        assertEquals(9, grid.mediaColumns());
    }

    @Test @Config(qualifiers="w360dp-h720dp-mdpi")
    public void gapAndColumnsUseExistingWindowAndKeepClippedTileVisible() {
        Context context = RuntimeEnvironment.getApplication();
        MediaPresentation.saveColumns(context, 1);
        MediaRecyclerView grid = android.view.LayoutInflater.from(context)
                .inflate(R.layout.gallery_grid, null).findViewById(R.id.grid);
        grid.setPadding(2, 2, 2, 68);
        MediaAdapter bridge = new MediaAdapter(context);
        LibraryQuery q = new LibraryQuery();
        q.grouping = "none";
        grid.configure(q);
        var items = sampleItems(200);
        for (var item : items) item.offline = true;
        bridge.setItems(items);
        grid.setMediaAdapter(bridge);
        bridge.setSelectionMode(true);
        bridge.toggle(items.get(26).id);
        GalleryInteractionTest.layout(grid, 360, 600);
        grid.setSelectionFromTop(26, -214);
        GalleryInteractionTest.layout(grid, 360, 600);
        var window = grid.recyclerAdapter().getCurrentList();
        long id = grid.scrollAnchor()[0];
        assertEquals(items.get(26).id, id);

        for (int gap : new int[]{0, 4, 2}) {
            new MediaPresentation("grid", 6, false, true, gap, false).save(context);
            grid.refreshPresentation();
            GalleryInteractionTest.layout(grid, 360, 600);
            assertEquals(gap, grid.effectiveGapPx());
            assertEquals(gap, grid.getPaddingLeft());
            assertEquals(68, grid.getPaddingBottom());
            assertSame(window, grid.recyclerAdapter().getCurrentList());
            assertEquals(6, grid.mediaColumns());
            assertTrue(bridge.isSelected(id));
            assertNotNull(grid.findViewWithTag(id));
        }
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
        String key = ThumbnailLoader.key(cachedItem.uri, 200, ThumbnailLoader.mediaVersion(cachedItem), cachedItem.video);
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

        var previous = adapter.getCurrentList();
        LibraryQuery next = new LibraryQuery();
        next.sort = "name";
        next.grouping = "day";
        next.namePrefixChars = 2;
        grid.prepareWindow(next, Map.of("im", 1500), true);
        assertSame("No intermediate diff against old media", previous, adapter.getCurrentList());
        bridge.replaceWindow(sampleItems(6));
        assertEquals(2, grid.prefixCount());
        assertTrue(adapter.getItem(2).header);
        assertEquals(1500, adapter.getItem(2).count);
        next.filename = "missing";
        grid.prepareWindow(next, Map.of(), true);
        bridge.replaceWindow(List.of());
        assertEquals(0, grid.prefixCount());
        assertEquals(0, adapter.getItemCount());
    }

    @Test
    public void modelBadgePayloadKeepsTheThumbnailAndCombinesWithSelection() {
        Context context = RuntimeEnvironment.getApplication();
        MediaRecyclerAdapter adapter = new MediaRecyclerAdapter(context);
        List<Models.MediaItem> before = sampleItems(3);
        List<Models.MediaItem> after = sampleItems(3);
        after.get(1).modelRead = true;
        adapter.submitList(mediaEntries(before));
        List<Integer> positions = new ArrayList<>();
        List<Object> payloads = new ArrayList<>();
        adapter.registerAdapterDataObserver(new androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
            @Override public void onItemRangeChanged(int start, int count, Object payload) {
                for (int position = start; position < start + count; position++) {
                    positions.add(position);
                    payloads.add(payload);
                }
            }
        });

        adapter.submitList(mediaEntries(after));

        assertTrue(adapter.lastSubmitUsedFastPath());
        assertEquals(List.of(1), positions);
        Object badgePayload = payloads.get(0);
        assertNotNull(badgePayload);

        var holder = (MediaRecyclerAdapter.MediaHolder) adapter.onCreateViewHolder(
                new android.widget.FrameLayout(context), MediaRecyclerAdapter.TYPE_MEDIA);
        var thumbnail = new android.graphics.drawable.ColorDrawable(0xff8844bb);
        Object thumbnailRequest = new Object();
        holder.image.setImageDrawable(thumbnail);
        holder.image.setTag(thumbnailRequest);
        assertEquals(View.GONE, holder.itemView.findViewById(R.id.badgeModelRead).getVisibility());
        adapter.setSelectionState(true, Set.of(after.get(1).id));
        adapter.onBindViewHolder(holder, 1, List.of(badgePayload, MediaRecyclerAdapter.PAYLOAD_SELECTION));

        assertEquals(View.VISIBLE, holder.itemView.findViewById(R.id.badgeModelRead).getVisibility());
        assertEquals(View.VISIBLE, holder.overlay.getVisibility());
        assertSame(thumbnail, holder.image.getDrawable());
        assertSame(thumbnailRequest, holder.image.getTag());

        positions.clear();
        payloads.clear();
        List<Models.MediaItem> mixed = sampleItems(3);
        mixed.get(0).uri += "-moved";
        mixed.get(0).modelRead = true;
        mixed.get(2).offline = true;
        mixed.get(2).modelRead = true;
        adapter.submitList(mediaEntries(mixed));

        assertFalse(adapter.lastSubmitUsedFastPath());
        assertNull(payloads.get(positions.indexOf(0)));
        assertSame(badgePayload, payloads.get(positions.indexOf(1)));
        assertNull(payloads.get(positions.indexOf(2)));
    }

    private static List<MediaRecyclerAdapter.Entry> mediaEntries(List<Models.MediaItem> items) {
        List<MediaRecyclerAdapter.Entry> rows = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) rows.add(MediaRecyclerAdapter.Entry.media(items.get(i), i));
        return rows;
    }

    @Test
    public void pureAppendUsesFastPathAndOnlyNotifiesInsertedAndAffectedHeader() {
        Context context = RuntimeEnvironment.getApplication();
        MediaRecyclerAdapter adapter = new MediaRecyclerAdapter(context);

        List<Models.MediaItem> page1 = sampleItems(10); // 3 days: 4 + 4 + 2 (last day has 2)
        List<MediaRecyclerAdapter.Entry> entries1 = MediaRecyclerAdapter.buildEntries(
                page1, 3, "day", "modified", 1, Collections.emptyMap(), TimeZone.getTimeZone("UTC"));
        adapter.submitList(entries1);
        int oldSize = entries1.size();
        int lastHeaderPos = -1;
        for (int i = entries1.size() - 1; i >= 0; i--) {
            if (entries1.get(i).header) {
                lastHeaderPos = i;
                break;
            }
        }
        assertTrue(lastHeaderPos >= 0);
        assertEquals(2, entries1.get(lastHeaderPos).count);

        List<int[]> inserted = new ArrayList<>();
        List<int[]> changed = new ArrayList<>();
        List<int[]> removed = new ArrayList<>();
        List<int[]> moved = new ArrayList<>();
        adapter.registerAdapterDataObserver(new androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
            @Override public void onItemRangeInserted(int positionStart, int itemCount) {
                inserted.add(new int[]{positionStart, itemCount});
            }
            @Override public void onItemRangeChanged(int positionStart, int itemCount, Object payload) {
                changed.add(new int[]{positionStart, itemCount});
            }
            @Override public void onItemRangeRemoved(int positionStart, int itemCount) {
                removed.add(new int[]{positionStart, itemCount});
            }
            @Override public void onItemRangeMoved(int fromPosition, int toPosition, int itemCount) {
                moved.add(new int[]{fromPosition, toPosition, itemCount});
            }
        });

        // Append 6 more items: 2 continue the trailing day group (count 2 -> 4) and 4 form a new day group
        List<Models.MediaItem> page2 = sampleItems(16);
        List<MediaRecyclerAdapter.Entry> entries2 = MediaRecyclerAdapter.buildEntries(
                page2, 3, "day", "modified", 1, Collections.emptyMap(), TimeZone.getTimeZone("UTC"));
        adapter.submitList(entries2);

        assertTrue("Pure pagination append must use fast path", adapter.lastSubmitUsedFastPath());
        assertTrue("Pure append must not dispatch removals", removed.isEmpty());
        assertTrue("Pure append must not dispatch moves", moved.isEmpty());
        assertEquals("Only the affected trailing group header should be notified changed", 1, changed.size());
        assertEquals(lastHeaderPos, changed.get(0)[0]);
        assertEquals(1, changed.get(0)[1]);
        assertEquals(4, adapter.getItem(lastHeaderPos).count);
        assertEquals(1, inserted.size());
        assertEquals(oldSize, inserted.get(0)[0]);
        assertEquals(entries2.size() - oldSize, inserted.get(0)[1]);
    }

    @Test
    public void deepScrollAppendPreservesScrollPositionGroupCountsAndMultiSelection() {
        Context context = RuntimeEnvironment.getApplication();
        MediaRecyclerView grid = new MediaRecyclerView(context);
        MediaAdapter bridge = new MediaAdapter(context);
        grid.setMediaAdapter(bridge);
        grid.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        grid.layout(0, 0, 1080, 1920);

        List<Models.MediaItem> fiveThousand = sampleItems(5000);
        bridge.setItems(fiveThousand);
        grid.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        grid.layout(0, 0, 1080, 1920);

        // Deep scroll & enable multi-selection on visible items
        grid.scrollToPosition(1200);
        grid.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        grid.layout(0, 0, 1080, 1920);
        long[] anchorBefore = grid.scrollAnchor();
        assertNotNull(anchorBefore);

        bridge.setSelectionMode(true);
        bridge.toggle(fiveThousand.get(0).id);
        bridge.toggle(fiveThousand.get(1000).id);
        bridge.toggle(fiveThousand.get(4999).id);
        Set<Long> expectedSelected = new LinkedHashSet<>(bridge.getSelected());

        // Append one more page (240 items) via MediaAdapter.append (same path as PagedGrid)
        List<Models.MediaItem> all5240 = sampleItems(5240);
        List<Models.MediaItem> nextPage = all5240.subList(5000, 5240);
        bridge.append(nextPage);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        MediaRecyclerAdapter adapter = grid.recyclerAdapter();
        assertTrue("Appending page at 5k items must use fast append path", adapter.lastSubmitUsedFastPath());
        assertEquals(5240, bridge.getCount());
        assertTrue("Multi-select mode must remain active after append", bridge.isSelectionMode());
        assertEquals("Selected IDs must survive append", expectedSelected, bridge.getSelected());
        long[] anchorAfter = grid.scrollAnchor();
        assertNotNull(anchorAfter);
        assertEquals("Scroll anchor item ID must stay stable across append", anchorBefore[0], anchorAfter[0]);
    }

    @Test public void slidingWindowReusesTheSharedHeaderAndNotifiesOnlyTheChangedRanges(){
        Context context=RuntimeEnvironment.getApplication();
        MediaRecyclerAdapter adapter=new MediaRecyclerAdapter(context);
        List<Models.MediaItem> items=sampleItems(20);
        TimeZone zone=TimeZone.getTimeZone("UTC");
        List<MediaRecyclerAdapter.Entry> old=MediaRecyclerAdapter.buildEntries(
                items.subList(0,12),3,"day","modified",1,Collections.emptyMap(),zone);
        adapter.submitList(old);
        List<String> structural=new ArrayList<>();
        List<String> changed=new ArrayList<>();
        adapter.registerAdapterDataObserver(new androidx.recyclerview.widget.RecyclerView.AdapterDataObserver(){
            @Override public void onItemRangeRemoved(int start,int count){structural.add("remove "+start+" "+count);}
            @Override public void onItemRangeInserted(int start,int count){structural.add("insert "+start+" "+count);}
            @Override public void onItemRangeMoved(int from,int to,int count){fail("Retained items must not move");}
            @Override public void onItemRangeChanged(int start,int count,Object payload){
                changed.add(start+" "+count+" "+(payload!=null));
            }
        });
        List<MediaRecyclerAdapter.Entry> next=MediaRecyclerAdapter.buildEntries(
                items.subList(5,18),3,"day","modified",1,Collections.emptyMap(),zone);
        adapter.submitList(next);
        assertTrue(adapter.lastSubmitUsedFastPath());
        assertEquals(List.of("remove 0 5","remove 1 1","insert 9 8"),structural);
        assertEquals("0 1 false",changed.get(0));
        assertTrue(changed.contains("1 3 true"));
        assertEquals(items.get(5).id,adapter.getItem(1).media.id);
    }

    @Test
    public void sortOrGroupingChangeFallsBackToFullDiff() {
        Context context = RuntimeEnvironment.getApplication();
        MediaRecyclerAdapter adapter = new MediaRecyclerAdapter(context);
        List<Models.MediaItem> items = sampleItems(20);
        List<MediaRecyclerAdapter.Entry> byDay = MediaRecyclerAdapter.buildEntries(
                items, 3, "day", "modified", 1, Collections.emptyMap(), TimeZone.getTimeZone("UTC"));
        adapter.submitList(byDay);

        // Switch grouping from day -> none
        List<MediaRecyclerAdapter.Entry> flat = MediaRecyclerAdapter.buildEntries(
                items, 3, "none", "modified", 1, Collections.emptyMap(), TimeZone.getTimeZone("UTC"));
        adapter.submitList(flat);
        assertFalse("Grouping change must fall back to full DiffUtil", adapter.lastSubmitUsedFastPath());
        assertEquals(20, adapter.getItemCount());

        // Reverse sort order
        List<Models.MediaItem> reversed = new ArrayList<>(items);
        Collections.reverse(reversed);
        List<MediaRecyclerAdapter.Entry> reversedEntries = MediaRecyclerAdapter.buildEntries(
                reversed, 3, "none", "modified", 1, Collections.emptyMap(), TimeZone.getTimeZone("UTC"));
        adapter.submitList(reversedEntries);
        assertFalse("Sort order change must fall back to full DiffUtil", adapter.lastSubmitUsedFastPath());
        assertEquals(reversed.get(0).id, adapter.getItem(0).media.id);
    }
}
