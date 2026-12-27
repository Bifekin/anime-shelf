package com.animeshelf.app;

import static org.junit.Assert.*;

import android.app.Activity;
import android.view.ViewGroup;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w400dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MasonryPagingTest {
    private static final int W=360,H=720;

    private static MediaRecyclerView create(Activity host,MediaAdapter data){
        var grid=new MediaRecyclerView(host);
        grid.setMasonrySupported(true);
        grid.setLayoutMode(MediaRecyclerView.LAYOUT_MASONRY);
        grid.setMediaColumns(2);
        grid.setItemAnimator(null);
        grid.setMediaAdapter(data);
        host.setContentView(grid,new ViewGroup.LayoutParams(W,H));
        return grid;
    }

    private static void layout(MediaRecyclerView grid){
        GalleryInteractionTest.layout(grid,W,H);
        assertTrue(grid.isMasonry());
    }

    private static void edge(PagedGrid pager,boolean before){
        var grid=pager.grid;
        grid.setSelectionFromTop(before?8:pager.adapter.getCount()-12,0);
        layout(grid);
        int first=grid.firstVisibleAdapterPosition(),last=grid.lastVisibleAdapterPosition();
        assertTrue(first>=0&&last>=first);
        pager.onMediaScroll(first,last-first+1,grid.recyclerAdapter().getItemCount(),false);
    }

    @Test public void mixedAspectSeeksAndDragStayInOrderAcrossEvictionsAndReversal()throws Exception{
        new ActivitySmokeTest().setup();
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var activity=host.get();
            AppDatabase.get(activity).getWritableDatabase().execSQL(
                    "WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<100000)"
                    +" INSERT INTO media(uri,name,date_modified,width,height)"
                    +" SELECT 'content://masonry/'||n,'image'||n,n,320,"
                    +" CASE n%7 WHEN 0 THEN 72 WHEN 1 THEN 960 WHEN 2 THEN 0 WHEN 3 THEN 568 ELSE 320 END FROM seq");
            var data=new MediaAdapter(activity);
            var grid=create(activity,data);
            var drag=new SelectionDrag(grid,data,()->{});
            host.visible();
            try(var pager=new PagedGrid(activity,grid,data,count->{})){
                var query=new LibraryQuery();
                query.sort="modified";
                query.grouping="none";
                var fixture=new MediaBrowseTest();
                pager.load(query);
                fixture.drain(pager);
                layout(grid);
                assertEquals(100000,pager.totalItems());
                assertTrue(pager.loadedItems()<=240);

                // Turn around while an adjacent read is queued. Its completion must not
                // republish data under a viewport that is now at the other end.
                var gate=new CountDownLatch(1);
                pager.worker.submit(()->gate.await(10,TimeUnit.SECONDS));
                int prior=pager.loadedItems();
                try{
                    edge(pager,false);
                    grid.setSelectionFromTop(0,0);
                    layout(grid);
                }finally{gate.countDown();}
                fixture.drain(pager);
                layout(grid);
                assertEquals(prior,pager.loadedItems());
                assertEquals(0,pager.firstVisibleIndex());

                var order=pager.searchOrder();
                for(int target:new int[]{99999,50000,0}){
                    pager.seek(target);
                    fixture.drain(pager);
                    layout(grid);
                    assertTrue("seek "+target,grid.isMediaVisible(order.get(target)));
                    assertTrue(pager.loadedItems()<=960);
                }

                drag.begin(0);
                for(boolean before:new boolean[]{false,false,false,false,true,true}){
                    int start=pager.absolutePosition(0),last=pager.absolutePosition(data.getCount()-1);
                    var hold=new CountDownLatch(1);
                    pager.worker.submit(()->hold.await(10,TimeUnit.SECONDS));
                    long anchor;
                    try{
                        edge(pager,before);
                        anchor=grid.scrollAnchor()[0];
                    }finally{hold.countDown();}
                    fixture.drain(pager);
                    layout(grid);
                    assertTrue(grid.isMediaVisible(anchor));
                    if(before)assertTrue(pager.absolutePosition(0)<start);
                    else assertTrue(pager.absolutePosition(data.getCount()-1)>last);
                    assertTrue(pager.loadedItems()<=960);
                    drag.move(grid.lastMediaPosition());
                    int through=pager.absolutePosition(grid.lastMediaPosition());
                    assertEquals(order.subList(0,through+1),data.getSelectedList());
                }
            }
        }
    }

    @Test public void viewerReturnRemembersTappedMemberAcrossResizeThenReleasesTheAnchor()throws Exception{
        var library=new StackRepositoryTest();
        library.prepare();
        var ids=new java.util.ArrayList<Long>();
        for(int i=0;i<24;i++)ids.add(library.image(i+".jpg","Versions/",i+1,160,160,2048).id);
        long stack=library.stacks.group(ids,null);
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var data=new MediaAdapter(host.get());
            var grid=create(host.get(),data);
            host.visible();
            try(var pager=new PagedGrid(host.get(),grid,data,count->{})){
                var query=new LibraryQuery();
                query.grouping="none";
                var fixture=new MediaBrowseTest();
                pager.load(query);
                fixture.drain(pager);
                layout(grid);
                assertEquals(1,data.getCount());
                var cover=data.getItem(0);
                pager.toggleStackExpand(cover);
                TaskUi.interactionWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
                fixture.drain(pager);
                layout(grid);
                assertEquals(24,data.getCount());
                long target=data.getItem(6).id;
                assertNotEquals(cover.id,target);
                android.view.View tile=grid.findViewWithTag(target);
                assertNotNull(tile);
                pager.rememberMasonryViewer(target,tile);
                var anchor=pager.position();
                assertEquals(target,anchor.ids()[0]);
                assertEquals(cover.id,pager.representativeId(target));
                assertEquals(stack,anchor.stack());
                assertEquals(tile.getTop()-grid.getPaddingTop(),anchor.offset());
                GalleryInteractionTest.layout(grid,640,320);
                pager.refreshVisible(grid);
                fixture.drain(pager);
                GalleryInteractionTest.layout(grid,640,320);
                assertTrue(grid.isMediaVisible(target));
                grid.setSelectionFromTop(0,0);
                GalleryInteractionTest.layout(grid,640,320);
                assertEquals(0,pager.position().ids().length);
            }
        }
    }

    @Test public void shortColumnGutterAtBottomDoesNotSelectTheOppositeColumn(){
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var data=new MediaAdapter(host.get());
            var grid=create(host.get(),data);
            var drag=new SelectionDrag(grid,data,()->{});
            host.visible();
            var query=new LibraryQuery();
            query.grouping="none";
            grid.configure(query);
            var tall=GalleryInteractionTest.media(1,10);
            tall.width=200;tall.height=480;
            var second=GalleryInteractionTest.media(2,10);
            var third=GalleryInteractionTest.media(3,10);
            second.width=third.width=200;
            second.height=third.height=90;
            data.setItems(List.of(tall,second,third));
            layout(grid);
            assertEquals(0,grid.mediaPositionAt(W/4f,20));
            assertFalse(grid.canScrollVertically(1));
            drag.begin(0);
            drag.move(2);
            drag.x=W/4f;
            drag.y=H+5;
            assertEquals(-1,grid.mediaPositionAt(drag.x,H-1));
            assertEquals(0,drag.position());
            assertEquals(0,drag.stepAutoScroll(.04f));
            assertEquals(List.of(tall.id),data.getSelectedList());
        }
    }
}
