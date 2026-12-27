package com.animeshelf.app;

import static org.junit.Assert.*;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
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
public class MasonryStackTest {
    private static final int W=360,H=720;

    private static MediaRecyclerView create(Activity activity,MediaAdapter data){
        var grid=new MediaRecyclerView(activity);
        grid.setMasonrySupported(true);
        grid.setLayoutMode(MediaRecyclerView.LAYOUT_MASONRY);
        grid.setMediaColumns(2);
        grid.setItemAnimator(null);
        grid.setMediaAdapter(data);
        activity.setContentView(grid,new ViewGroup.LayoutParams(W,H));
        return grid;
    }

    private static LibraryQuery all(){
        var query=new LibraryQuery();
        query.sort="modified";
        query.ascending=false;
        query.grouping="none";
        return query;
    }

    private static void layout(PagedGrid pager)throws Exception{
        new MediaBrowseTest().drain(pager);
        GalleryInteractionTest.layout(pager.grid,W,H);
        assertTrue(pager.grid.isMasonry());
    }

    private static int indexOf(MediaAdapter data,long id){
        for(int i=0;i<data.getCount();i++)if(data.getItem(i).id==id)return i;
        fail("Missing "+id);
        return -1;
    }

    @Test public void tappedCoverRetainsItsOffsetWhenLastInCustomStackOrder()throws Exception{
        var f=new StackRepositoryTest();
        f.prepare();
        var ids=new ArrayList<Long>();
        for(int i=0;i<24;i++)ids.add(f.image(i+".jpg","Versions/",400+i,160,160,512).id);
        for(int i=0;i<32;i++)f.image("single"+i+".jpg","Rest/",i<2?600+i:100+i,160,160,512);
        var detail=new LibraryQuery();
        detail.mode="stack";
        detail.id=f.stacks.group(ids,null);
        var sort=new MediaSort(f.context,detail);
        sort.setLocal(true);
        sort.prefs.edit().putString(sort.key("sort"),"custom").apply();
        long id=ids.get(0);
        Collections.reverse(ids);
        CustomOrder.save(f.db,detail,ids);
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var data=new MediaAdapter(host.get());
            var grid=create(host.get(),data);
            host.visible();
            try(var pager=new PagedGrid(host.get(),grid,data,n->{})){
                pager.load(all());
                layout(pager);
                var cover=data.getItem(indexOf(data,id));
                View tile=grid.findViewWithTag(id);
                assertNotNull(tile);
                int y=tile.getTop();
                assertTrue(y>0);
                pager.toggleStackExpand(cover);
                TaskUi.interactionWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
                layout(pager);
                assertEquals(56,data.getCount());
                assertEquals(25,indexOf(data,id));
                assertTrue(grid.isMediaVisible(id));
                assertEquals(y,grid.findViewWithTag(id).getTop());
                pager.toggleStackExpand(cover);
                layout(pager);
                assertEquals(33,data.getCount());
                assertTrue(grid.isMediaVisible(id));
                assertEquals(y,grid.findViewWithTag(id).getTop());
            }
        }
    }

    private static void page(PagedGrid pager,boolean before)throws Exception{
        var grid=pager.grid;
        int start=pager.absolutePosition(0);
        grid.setSelectionFromTop(before?8:pager.loadedItems()-12,0);
        GalleryInteractionTest.layout(grid,W,H);
        int first=grid.firstVisibleAdapterPosition(),last=grid.lastVisibleAdapterPosition();
        pager.onMediaScroll(first,last-first+1,grid.recyclerAdapter().getItemCount(),false);
        layout(pager);
        assertTrue(before?pager.absolutePosition(0)<start:pager.absolutePosition(0)>start);
        assertTrue(pager.loadedItems()<=PagedGrid.MAX_INLINE_DISPLAY);
    }

    @Test public void tenThousandExpandedStacksRetainIndividualDragAcrossEvictionsAndReversal()throws Exception{
        new ActivitySmokeTest().setup();
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var sql=AppDatabase.get(host.get()).getWritableDatabase();
            sql.beginTransaction();
            try{
                sql.execSQL("UPDATE library_settings SET value='1' WHERE [key]='sync_import'");
                sql.execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<50000)"
                        +" INSERT INTO media(id,uri,name,date_modified,folder_key,relative_path,width,height,mime)"
                        +" SELECT n,'content://dense/'||n,'image-'||n||'.jpg',1700000000000+n*60000,"
                        +" 'Dense','Dense/',320,CASE n%3 WHEN 0 THEN 100 WHEN 1 THEN 680 ELSE 320 END,'image/jpeg' FROM seq");
                sql.execSQL("UPDATE library_settings SET value='0' WHERE [key]='sync_import'");
                sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at)"
                        +" SELECT (id+4)/5,id,0,0 FROM media WHERE (id-1)%5=0");
                sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order)"
                        +" SELECT id,(id+4)/5,(id-1)%5 FROM media");
                LibrarySchema.bumpLibraryRevision(sql);
                LibrarySchema.bumpStackRevision(sql);
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
            var data=new MediaAdapter(host.get());
            var grid=create(host.get(),data);
            var drag=new SelectionDrag(grid,data,()->{});
            host.visible();
            try(var pager=new PagedGrid(host.get(),grid,data,n->{})){
                pager.load(all());
                layout(pager);
                assertEquals(10000,pager.totalItems());
                pager.expandAllInlineStacks();
                layout(pager);
                assertEquals(50000,pager.displayedTotal());
                long firstCard=pager.representativeId(data.getItem(0).id);
                var expected=new ArrayList<Long>();
                int next=0;
                drag.begin(0);
                for(int page=0;page<2;page++){
                    int end=data.getCount()-12;
                    for(int i=next;i<=end;i++)expected.add(data.getItem(i).id);
                    drag.move(end);
                    long held=data.getItem(end).id;
                    page(pager,false);
                    next=indexOf(data,held)+1;
                    drag.move(next);
                    expected.add(data.getItem(next++).id);
                    assertTrue(drag.isActive());
                    assertEquals(expected,data.getSelectedList());
                    assertEquals(Set.copyOf(expected),data.getSelected());
                    assertEquals(0,data.selected.stacks());
                }
                drag.move(8);
                long held=data.getItem(8).id;
                page(pager,true);
                int through=indexOf(data,held)-1;
                drag.move(through);
                assertTrue(drag.isActive());
                int stop=expected.indexOf(data.getItem(through).id);
                assertTrue(stop>0);
                assertEquals(expected.subList(0,stop+1),data.getSelectedList());
                assertEquals(Set.copyOf(expected.subList(0,stop+1)),data.getSelected());
                assertEquals(0,data.selected.stacks());

                // A discontinuous seek has no overlap and must end the old gesture.
                pager.seek(8000);
                layout(pager);
                drag.move(0);
                assertFalse(drag.isActive());
                assertEquals(expected.subList(0,stop+1),data.getSelectedList());
                assertEquals(Set.copyOf(expected.subList(0,stop+1)),data.getSelected());
                // The previous cover still exists in the index, but its siblings
                // are not loaded. A fresh gesture may only add its tapped item.
                drag.anchor=firstCard;
                drag.begin(0);
                assertEquals(stop+2,data.getSelected().size());
                assertTrue(data.getSelected().contains(data.getItem(0).id));
                data.setSelectionMode(false);
                assertFalse(data.selected.hasInlineRanks());
            }
        }
    }

    @Test public void scopedStacksStayRestrictedAcrossInlineFlatLayoutChangesAndCollapse()throws Exception{
        var f=new StackRepositoryTest();
        f.prepare();
        long a=f.image("a.jpg","A/",10,120,160,256).id;
        long b=f.image("b.jpg","A/",20,160,100,256).id;
        long c=f.image("c.jpg","A/",30,120,160,256).id;
        f.stacks.group(List.of(a,b,c),null);
        var rule=new SmartRule();
        rule.conditions.add(new SmartRule.Condition("rating","gte","4"));
        long smart=f.db.createAlbum("Rated",null,true,rule.toJson());
        for(long id:List.of(b,c)){
            f.db.setRating(id,5);
            f.db.getWritableDatabase().execSQL("INSERT INTO global_search_media(token,media_id,created) VALUES(?,?,?)",
                    new Object[]{"masonry",id,System.currentTimeMillis()});
        }
        for(String mode:List.of("smart","globalSearch")){
            var query=all();
            query.mode=mode;
            if(mode.equals("smart"))query.id=smart;
            else query.rule="masonry";
            try(var host=Robolectric.buildActivity(Activity.class).setup()){
                host.get().getIntent().putExtra("searchManage",mode.equals("globalSearch"));
                var data=new MediaAdapter(host.get());
                var grid=create(host.get(),data);
                host.visible();
                try(var pager=new PagedGrid(host.get(),grid,data,n->{})){
                    pager.load(query);
                    layout(pager);
                    // Saved search results preserve the originating search's flat mode.
                    if(mode.equals("globalSearch")){
                        assertEquals(2,data.getCount());
                        assertTrue(pager.hasStackActions());
                        pager.collapseAllStacks();
                        layout(pager);
                    }
                    assertEquals(mode,1,data.getCount());
                    assertNotEquals(a,data.getItem(0).id);
                    long representative=data.getItem(0).id;
                    pager.expandAllInlineStacks();
                    layout(pager);
                    assertEquals(2,data.getCount());
                    assertEquals(representative,pager.representativeId(b));
                    assertEquals(representative,pager.representativeId(c));
                    grid.setLayoutMode(MediaRecyclerView.LAYOUT_JUSTIFIED);
                    GalleryInteractionTest.layout(grid,W,H);
                    assertTrue(grid.isJustified());
                    grid.setLayoutMode(MediaRecyclerView.LAYOUT_MASONRY);
                    layout(pager);
                    assertTrue(grid.isMediaVisible(b));
                    assertTrue(grid.isMediaVisible(c));
                    pager.expandAllFlatStacks();
                    layout(pager);
                    assertEquals(2,data.getCount());
                    assertEquals(c,data.getItem(0).id);
                    assertEquals(b,data.getItem(1).id);
                    pager.collapseAllStacks();
                    layout(pager);
                    assertEquals(1,data.getCount());
                    assertEquals(representative,data.getItem(0).id);
                }
            }
        }
    }
}
