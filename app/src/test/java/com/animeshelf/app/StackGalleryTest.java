package com.animeshelf.app;

import android.app.Activity;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.animeshelf.app.grid.MediaRecyclerView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class StackGalleryTest {
    @Test public void multipleInlineGroupsRemainIndependentWhileAllExpansionUsesTheFlatQuery() throws Exception {
        StackRepositoryTest fixture=new StackRepositoryTest();
        fixture.prepare();
        List<Long> group=new ArrayList<>();
        for(int i=0;i<18;i++)group.add(fixture.image("large"+i+".jpg","A/",100+i,8,8,10).id);
        var a=fixture.image("small-a.png","A/",80,8,8,10);
        var b=fixture.image("small-b.jpg","A/",90,8,8,10);
        fixture.stacks.group(group,null);
        fixture.stacks.group(List.of(a.id,b.id),null);
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();
            MediaRecyclerView grid=new MediaRecyclerView(activity);
            MediaAdapter adapter=new MediaAdapter(activity);
            grid.setMediaAdapter(adapter);
            activity.setContentView(grid);
            try(PagedGrid pager=new PagedGrid(activity,grid,adapter,ignored->{})){
                pager.load(new LibraryQuery());
                idlePager(pager);
                assertTrue(pager.query.foldStacks);
                assertEquals(2,adapter.getCount());
                Models.MediaItem first=adapter.getItem(0), second=adapter.getItem(1);
                adapter.getSelected().add(first.id);
                adapter.setSelectionMode(true);
                LinearLayout top=SelectionUi.top(activity,adapter::getSelectedList,()->pager.query);
                SelectionUi.updateScope(top,adapter.selected);
                TextView pill=(TextView)top.getChildAt(0);
                assertEquals("含整组 · 18",pill.getText().toString());
                pill.performClick();
                assertEquals("仅主图",pill.getText().toString());

                pager.toggleStackExpand(first);
                idleInteraction();
                assertEquals(19,adapter.getCount());
                assertEquals(0,adapter.selected.stacks());
                SelectionUi.updateScope(top,adapter.selected);
                assertEquals(android.view.View.GONE,pill.getVisibility());

                pager.toggleStackExpand(second);
                idleInteraction();
                assertEquals(20,adapter.getCount());
                assertEquals(2,grid.recyclerAdapter().getCurrentList().stream().filter(e->e.expandedStackCover).count());
                assertEquals(first.id,pager.representativeId(adapter.getItem(1).id));
                pager.toggleStackExpand(second);
                assertEquals(19,adapter.getCount());
                assertTrue(pager.hasExpandedStacks());
                fixture.db.setRating(first.id,4);
                pager.refreshVisible(grid);
                idlePager(pager);
                assertTrue(pager.hasExpandedStacks());
                assertEquals(19,adapter.getCount());
                assertEquals(4,adapter.getItem(0).rating);

                pager.expandAllStacks();
                idlePager(pager);
                assertFalse(pager.query.foldStacks);
                assertEquals(20,pager.total);
                assertFalse(grid.recyclerAdapter().getCurrentList().stream().anyMatch(e->e.expandedStackCover));
                pager.collapseAllStacks();
                idlePager(pager);
                assertTrue(pager.query.foldStacks);
                assertEquals(2,adapter.getCount());
            }
        }
    }

    private static void idlePager(PagedGrid pager) throws Exception {
        pager.worker.submit(()->{}).get(10,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static void idleInteraction() throws Exception {
        TaskUi.interactionWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
}
