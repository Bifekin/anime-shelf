package com.animeshelf.app;

import android.content.Intent;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.List;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static com.animeshelf.app.ShuffleGridTest.await;
import static com.animeshelf.app.ShuffleGridTest.steady;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-night-mdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class MasonryShuffleTest {
    private final ShuffleGridTest fixture=new ShuffleGridTest();

    @Before public void init()throws Exception{
        fixture.init();
        presentation(MediaRecyclerView.LAYOUT_MASONRY);
        MediaPresentation.saveMasonryColumns(fixture.f.context,2);
    }
    @After public void close(){fixture.cleanup();}

    private void presentation(String layout){
        new MediaPresentation(layout,4,false,false,2,false).save(fixture.f.context);
    }
    private void samples(int count)throws Exception{
        for(int i=0;i<count;i++)fixture.make(i,false);
        fixture.f.db.getWritableDatabase().execSQL(
                "UPDATE media SET width=CASE id%3 WHEN 0 THEN 360 WHEN 1 THEN 128 ELSE 242 END,height=240");
    }

    @Test public void boundedSlidesReverseAndSeekAcrossWindowsWithoutChangingDrawOrSelection()throws Exception{
        samples(195);
        try(var owner=fixture.grid(false)){
            var a=owner.get();
            var c=a.controller;
            var p=c.pager;
            assertTrue(p.grid.isMasonry());
            assertEquals(1,p.windowAlignment());
            assertEquals(2,p.grid.mediaColumns());
            var order=c.session.round.order();
            long[] ids=order.ids().clone();
            long round=c.session.number;
            int end=p.page.end;
            assertTrue(end<ids.length);
            p.grid.scrollToMedia(p.loadedItems()-1,false,true);
            p.schedule();
            steady(a);
            assertTrue(p.page.end>end);
            assertSame(order,c.session.round.order());
            p.seek(ids.length-1);
            steady(a);
            assertEquals(1f,p.scrollFraction(),0f);
            int start=p.page.start;
            assertTrue(start>0);
            p.grid.scrollToMedia(0,true,false);
            p.schedule();
            steady(a);
            assertTrue(p.page.start<start);
            assertTrue(p.grid.isMediaVisible(ids[start]));
            c.tap(p.page.local(start),true);
            for(int at:new int[]{0,131,42,181,83}){
                p.seek(at);
                steady(a);
                assertTrue("missing target "+at,p.grid.isMediaVisible(ids[at]));
                assertTrue(p.loadedItems()<=ShuffleGridWindow.LIMIT);
                assertSame(order,c.session.round.order());
                assertEquals(List.of(ids[start]),c.selection.ids());
                assertEquals(ids[at],p.adapter.getItem(p.page.local(at)).id);
            }
            c.clearSelection();
            for(String mode:List.of(MediaRecyclerView.LAYOUT_GRID,MediaRecyclerView.LAYOUT_MASONRY)){
                presentation(mode);
                p.refresh(false);
                steady(a);
                assertEquals(mode.equals(MediaRecyclerView.LAYOUT_MASONRY),p.grid.isMasonry());
                assertSame(order,c.session.round.order());
                assertArrayEquals(ids,order.ids());
                assertEquals(round,c.session.number);
            }
            assertEquals(0,ShuffleHistory.snapshot().ids().length);
        }
    }

    @Test public void homeTabAndRecreationKeepMasonryAndTheRememberedMedia()throws Exception{
        samples(100);
        var intent=new Intent(fixture.f.context,MainActivity.class).putExtra("section",3);
        try(var owner=Robolectric.buildActivity(MainActivity.class,intent).setup()){
            var a=owner.get();
            assertTrue(a.findViewById(R.id.navTabShuffle).performClick());
            steady(a.shuffle);
            var c=a.shuffle;
            var order=c.session.round.order();
            assertTrue(c.pager.grid.isMasonry());
            c.pager.seek(54);
            steady(c);
            var anchor=c.pager.anchor();
            assertTrue(anchor.position()>0);
            assertTrue(a.findViewById(R.id.navTabAll).performClick());
            assertTrue(a.findViewById(R.id.navTabShuffle).performClick());
            steady(a.shuffle);
            assertSame(order,a.shuffle.session.round.order());
            assertTrue(a.shuffle.pager.grid.isMediaVisible(anchor.member()));
            anchor=a.shuffle.pager.anchor();
            owner.recreate();
            var next=owner.get().shuffle;
            assertNotNull(next);
            steady(next);
            assertTrue(next.pager.grid.isMasonry());
            assertSame(order,next.session.round.order());
            assertTrue(next.pager.grid.isMediaVisible(anchor.member()));
        }
    }

    @Test public void viewerReturnFollowsTheTappedVersionAndKeepsTheFavoriteSubset()throws Exception{
        long b=fixture.make(1,true),d=fixture.make(2,true),outside=fixture.make(3,false);
        new StackRepository(fixture.f.db).group(List.of(b,d,outside),null);
        for(int i=4;i<=35;i++)fixture.make(i,true);
        try(var owner=fixture.grid(true)){
            var a=owner.get();
            var c=a.controller;
            var p=c.pager;
            var order=c.session.round.order();
            int at=order.position(b);
            assertEquals(-1,order.position(outside));
            p.seek(at);
            steady(a);
            var row=p.adapter.getItem(p.page.local(at));
            assertEquals(2,row.stackVisibleCount);
            long version=row.id==b?d:b;
            c.toggleStack(row);
            steady(a);
            assertEquals(at,p.page.layout.expanded);
            assertEquals(order.size()+1,p.page.layout.size);
            int local=p.page.local(p.page.layout.locate(version));
            p.grid.scrollToMedia(local,false,false);
            steady(a);
            assertTrue(p.grid.isMediaVisible(version));
            c.tap(p.page.local(p.page.layout.locate(version)),false);
            var launch=Shadows.shadowOf(a).getNextStartedActivity();
            assertNotNull(launch);
            owner.pause().stop();
            try(var viewer=Robolectric.buildActivity(ViewerActivity.class,launch).setup()){
                var v=viewer.get();
                await(()->v.shuffle!=null&&v.shuffle.ready()&&v.viewing(version));
                assertEquals(2,v.shuffle.members());
                v.finish();
            }
            owner.restart().start().resume().visible();
            steady(a);
            assertSame(order,c.session.round.order());
            assertEquals(at,p.page.layout.expanded);
            assertTrue(p.grid.isMediaVisible(version));
            assertTrue(c.back());
            steady(a);
            assertEquals(-1,p.page.layout.expanded);
            assertEquals(-1,p.page.layout.locate(outside));
            assertEquals(version,order.gridId(at));
        }
    }
}
