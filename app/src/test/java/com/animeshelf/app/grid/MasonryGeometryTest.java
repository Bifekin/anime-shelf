package com.animeshelf.app.grid;

import static org.junit.Assert.*;

import android.app.Activity;
import android.content.Context;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.animeshelf.app.MediaGroupHeader;
import com.animeshelf.app.Models;
import com.animeshelf.app.grid.MediaRecyclerAdapter.Entry;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="w420dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MasonryGeometryTest {
    private static final int WIDTH=420, HEIGHT=760, SIDE=132, GAP=4;
    private final Context context=RuntimeEnvironment.getApplication();
    private final RecyclerView grid=new RecyclerView(context);
    private final MediaRecyclerAdapter adapter=new MediaRecyclerAdapter(context);
    private final MasonryLayout manager=new MasonryLayout(adapter,3,GAP);

    private static Models.MediaItem tile(long id) {
        var m=new Models.MediaItem();
        m.id=id;
        m.width=m.height=100;
        m.name="image-"+id+".jpg";
        m.offline=true;
        return m;
    }

    private void prepare(List<Entry> items) {
        grid.setItemAnimator(null);
        grid.setItemViewCacheSize(0);
        grid.setPadding(8,5,8,7);
        grid.setLayoutManager(manager);
        adapter.setLayoutMode(MediaRecyclerView.LAYOUT_MASONRY);
        adapter.setCellSide(SIDE);
        adapter.submitList(items);
        grid.setAdapter(adapter);
        layout();
    }

    private void layout() {
        grid.measure(View.MeasureSpec.makeMeasureSpec(WIDTH,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(HEIGHT,View.MeasureSpec.EXACTLY));
        grid.layout(0,0,WIDTH,HEIGHT);
    }

    private View at(int pos) {
        var holder=grid.findViewHolderForAdapterPosition(pos);
        assertNotNull("Expected visible position "+pos,holder);
        return holder.itemView;
    }

    private Rect bounds(int pos) {
        View child=at(pos);
        return new Rect(child.getLeft(),child.getTop(),child.getRight(),child.getBottom());
    }

    private void focus(int position,int y) {
        manager.scrollToPositionWithOffset(position,y);
        layout();
    }

    private static List<Entry> cards(int start,boolean expand) {
        List<Entry> items=new ArrayList<>();
        for(int i=start;i<start+360;i++) {
            var m=tile(i+1);
            if(i==222) {
                m.stackId=99;
                m.stackVisibleCount=3;
                if(expand) {
                    items.add(Entry.media(m,items.size(),99,true));
                    for(long id:new long[]{901L,902L}) {
                        var member=tile(id);
                        member.stackId=99;
                        member.height=id==901?190:50;
                        items.add(Entry.media(member,items.size(),99,false));
                    }
                    continue;
                }
            }
            items.add(Entry.media(m,items.size()));
        }
        return items;
    }

    @Test public void inlineStackAfterNonAlignedSlideKeepsCoverAndEarlierColumns() {
        adapter.setOnStackClick(item->{});
        prepare(cards(0,false));
        focus(222,180);
        Rect original=bounds(222);
        Rect prior=bounds(219);
        // Remove a non-integral number of rows to simulate a window cropped at a stack.
        int position=222-121;
        for(boolean expand:new boolean[]{false,true,false}) {
            adapter.submitList(cards(121,expand));
            focus(position,180);
            assertEquals(original,bounds(position));
            assertEquals(prior,bounds(position-3));
            assertEquals(223L,at(position).getTag());
            assertEquals(expand,at(position).getForeground()!=null);
            if(expand) {
                assertEquals(901L,at(position+1).getTag());
                assertEquals(902L,at(position+2).getTag());
                assertFalse(Rect.intersects(bounds(position+1),bounds(position+2)));
            }
        }
    }

    @Test public void prependingFolderPrefixAndSplitHeadingKeepsVisibleCardsAndInsets() {
        List<Entry> old=new ArrayList<>(), first=new ArrayList<>();
        old.add(Entry.header("day","今天",480));
        old.addAll(cards(121,false));
        prepare(old);
        focus(50,-10);
        Rect before=bounds(50);
        adapter.setPrefix(new MediaRecyclerView.Prefix() {
            @Override public int count() {return 1;}
            @Override public View view(int position,View recycled,ViewGroup parent) {
                View view=recycled!=null?recycled:new View(context);
                view.setLayoutParams(new ViewGroup.LayoutParams(-1,63));
                return view;
            }
        });
        first.add(Entry.prefix(0,this));
        first.add(Entry.header("day","今天",480));
        first.addAll(cards(0,false));
        adapter.submitList(first);
        focus(50+121+1,-10);
        assertEquals(before,bounds(50+121+1));
        manager.scrollToEdge(false);
        layout();
        assertEquals(new Rect(8,5,412,68),bounds(0));
        assertEquals(new Rect(8,72,412,72+MediaGroupHeader.HEIGHT_DP),bounds(1));
        for(int i=0;i<grid.getChildCount();i++) {
            View v=grid.getChildAt(i);
            assertTrue(v.getLeft()>=8 && v.getRight()<=412);
            if(grid.getChildAdapterPosition(v)>=2)assertEquals(SIDE,v.getWidth());
            for(int j=0;j<i;j++) {
                View u=grid.getChildAt(j);
                assertTrue(v.getLeft()>=u.getRight()+GAP || u.getLeft()>=v.getRight()+GAP
                        || v.getTop()>=u.getBottom()+GAP || u.getTop()>=v.getBottom()+GAP);
            }
        }
    }

    @Test public void changedReviewHeightIncludesDistantHeadersWithoutMovingVisibleMedia() {
        List<Entry> items=new ArrayList<>();
        for(int i=0;i<24;i++) {
            items.add(Entry.header(""+(i+1),"相似组 "+i,3));
            for(int j=0;j<3;j++)items.add(Entry.media(tile(3*i+j+1),3*i+j));
        }
        prepare(items);
        int range=grid.computeVerticalScrollRange();
        focus(40,-18);
        Rect before=bounds(41);
        int[] clicks={0};
        var review=new MediaRecyclerAdapter.GroupReview(){
            @Override public void select(String key) {clicks[0]++;}
            @Override public void stack(String key) {}
            @Override public void ignore(String key) {}
        };
        adapter.setGroupReview(review,false,Map.of(),true);
        layout();
        assertEquals(before,bounds(41));
        assertEquals(MediaGroupHeader.REVIEW_HEIGHT_DP,at(40).getHeight());
        assertEquals(range+24*(MediaGroupHeader.REVIEW_HEIGHT_DP-MediaGroupHeader.HEIGHT_DP),
                grid.computeVerticalScrollRange());
        assertTrue(at(40).performLongClick());
        assertEquals(1,clicks[0]);
        focus(4,0);
        assertEquals(MediaGroupHeader.REVIEW_HEIGHT_DP,at(4).getHeight());
        adapter.setGroupReview(null,false,Map.of());
        layout();
        assertEquals(range,grid.computeVerticalScrollRange());
        assertEquals(MediaGroupHeader.HEIGHT_DP,at(4).getHeight());
        assertFalse(at(4).isLongClickable());
    }

    @Test public void tallNeighbourDoesNotHideRealScrollDirectionOrReportedColumn() {
        List<Entry> entries=new ArrayList<>();
        entries.add(Entry.header("a","今天",60));
        for(int i=0;i<60;i++) {
            var item=tile(i+1);
            item.height=i==0?280:i==1?40:100;
            entries.add(Entry.media(item,i));
        }
        prepare(entries);
        assertEquals(0,manager.edge(true,false));
        assertEquals(1,manager.edge(true,true));
        var header=AccessibilityNodeInfoCompat.obtain();
        manager.onInitializeAccessibilityNodeInfoForItem(null,new RecyclerView.State(),at(0),header);
        assertEquals(3,header.getCollectionItemInfo().getColumnSpan());
        var card=AccessibilityNodeInfoCompat.obtain();
        manager.onInitializeAccessibilityNodeInfoForItem(null,new RecyclerView.State(),at(4),card);
        assertEquals(1,card.getCollectionItemInfo().getColumnIndex());
        assertEquals(1,card.getCollectionItemInfo().getColumnSpan());
        grid.scrollBy(0,122);
        assertEquals(1,manager.edge(true,true));
        assertNull(grid.findViewHolderForAdapterPosition(2));
        assertTrue(manager.computeScrollVectorForPosition(2).y<0);
        assertTrue(manager.computeScrollVectorForPosition(50).y>0);
        int last=grid.getChildAdapterPosition(grid.getChildAt(grid.getChildCount()-1));
        assertEquals(last,manager.edge(false,true));
    }

    @Test public void detachedPageReleasesCardsAndReattachesAtTheSamePosition() {
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            var root=new FrameLayout(host.get());
            host.get().setContentView(root);
            root.addView(grid,new FrameLayout.LayoutParams(WIDTH,HEIGHT));
            prepare(cards(0,false));
            focus(120,-40);
            Rect original=bounds(120);
            var holder=(MediaRecyclerAdapter.MediaHolder)grid.findViewHolderForAdapterPosition(120);
            assertNotNull(holder);
            assertSame(adapter,holder.owner);
            root.removeView(grid);
            assertEquals(0,grid.getChildCount());
            assertNull(holder.owner);
            assertNull(holder.image.getDrawable());
            root.addView(grid,new FrameLayout.LayoutParams(WIDTH,HEIGHT));
            layout();
            assertEquals(original,bounds(120));
        }
    }
}
