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
    @Test public void customInlineOrderKeepsRepresentativeInItsOwnSlot() throws Exception {
        StackRepositoryTest f=new StackRepositoryTest();
        f.prepare();
        long a=f.image("a.jpg","Order/",10,8,8,10).id;
        long b=f.image("b.jpg","Order/",20,8,8,10).id;
        long c=f.image("c.jpg","Order/",30,8,8,10).id;
        LibraryQuery q=new LibraryQuery();
        q.mode="stack";
        q.id=f.stacks.group(List.of(a,b,c),null);
        var sort=new MediaSort(f.context,q);
        sort.setLocal(true);
        sort.prefs.edit().putString(sort.key("sort"),"custom").apply();
        CustomOrder.save(f.db,q,List.of(c,a,b));
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            MediaRecyclerView grid=new MediaRecyclerView(host.get());
            MediaAdapter adapter=new MediaAdapter(host.get());
            grid.setMediaAdapter(adapter);
            host.get().setContentView(grid);
            try(PagedGrid pager=new PagedGrid(host.get(),grid,adapter,ignored->{})){
                pager.load(new LibraryQuery());
                idlePager(pager);
                pager.toggleStackExpand(adapter.getItem(0));
                idleInteraction();
                long[] order={c,a,b};
                assertArrayEquals(order,pager.expandedStackOrder(adapter.getItem(0)));
                assertArrayEquals(order,grid.recyclerAdapter().getCurrentList().stream()
                        .filter(e->e.isMedia()).mapToLong(e->e.media.id).toArray());
                for(int i=0;i<3;i++){
                    assertEquals(order[i],adapter.getItem(i).id);
                    assertEquals(a,pager.representativeId(order[i]));
                    assertEquals(0,pager.absolutePosition(i));
                }
                assertNull(f.stacks.bindOrdered(q.id,new long[]{a,b},q));
                assertNull(f.stacks.bindOrdered(q.id,new long[]{a,a,b},q));
                assertEquals(b,f.stacks.bindOrdered(q.id,new long[]{b,a,c},q).images().get(0).id);
            }
        }
    }

    @Test public void expansionOptionsShareOneSubmenuAndCollapseStaysOnTop() throws Exception {
        var fixture=new StackRepositoryTest();
        fixture.prepare();
        var a=fixture.image("one.jpg","Menu/",10,8,8,10);
        var b=fixture.image("two.jpg","Menu/",20,8,8,10);
        fixture.stacks.group(List.of(a.id,b.id),null);
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();
            var grid=new MediaRecyclerView(activity);
            var adapter=new MediaAdapter(activity);
            grid.setMediaAdapter(adapter);
            activity.setContentView(grid);
            try(PagedGrid pager=new PagedGrid(activity,grid,adapter,ignored->{})){
                pager.load(new LibraryQuery());
                idlePager(pager);
                java.util.function.Supplier<android.widget.PopupMenu> show=()->MediaBrowseUi.menu(
                        activity,grid,pager.query,()->{},()->{},pager,null);
                var popup=show.get();
                var items=popup.getMenu();
                assertEquals(6,items.size());
                assertEquals("更改视图",items.getItem(0).getTitle());
                assertNull(items.findItem(1)); // filenames belong in the presentation panel
                assertEquals("随机浏览",items.findItem(R.id.navigationShuffle).getTitle());
                var expand=items.getItem(3);
                var collapse=items.getItem(4);
                assertEquals(94,expand.getItemId());
                assertEquals(91,collapse.getItemId());
                assertEquals("展开所有堆叠",expand.getTitle());
                assertEquals("收起所有堆叠",collapse.getTitle());
                assertNotEquals(items.getItem(2).getGroupId(),expand.getGroupId());
                assertEquals(expand.getGroupId(),collapse.getGroupId());
                assertFalse(collapse.isEnabled());
                var children=expand.getSubMenu();
                assertNotNull(children);
                assertEquals(2,children.size());
                assertEquals("原地展开所有堆叠",children.getItem(0).getTitle());
                assertEquals("按原位置平铺堆叠",children.getItem(1).getTitle());
                assertTrue(children.getItem(1).isEnabled());
                assertTrue(children.performIdentifierAction(90,0));
                popup.dismiss();idlePager(pager);
                assertTrue(pager.isInlineExpandAll());

                popup=show.get();
                children=popup.getMenu().findItem(94).getSubMenu();
                assertNotNull(children);
                assertFalse(children.getItem(0).isEnabled());
                assertTrue(children.performIdentifierAction(93,0));
                popup.dismiss();idlePager(pager);
                assertFalse(pager.query.foldStacks);
                popup=show.get();
                children=popup.getMenu().findItem(94).getSubMenu();
                assertNotNull(children);
                assertTrue(children.getItem(0).isEnabled());
                assertFalse(children.getItem(1).isEnabled());
                assertTrue(popup.getMenu().performIdentifierAction(91,0));
                popup.dismiss();idlePager(pager);
                assertEquals(0,pager.stackMode());

                var flat=new LibraryQuery();
                flat.filter="videos";
                pager.load(flat);
                idlePager(pager);
                popup=show.get();
                assertNull(popup.getMenu().findItem(94));
                assertNull(popup.getMenu().findItem(R.id.navigationShuffle));
                assertNull(popup.getMenu().findItem(91));
                popup.dismiss();
            }
        }
    }

    @Test public void individualAndAllStackModesCanBeSwitchedAndCollapsed() throws Exception {
        checkStackLayouts(MediaRecyclerView.LAYOUT_GRID);
    }

    @Test public void listUsesTheSameSelectionScopeAndExpandedMembers() throws Exception {
        checkStackLayouts(MediaRecyclerView.LAYOUT_INFO);
    }

    private void checkStackLayouts(String layout) throws Exception {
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
            new MediaPresentation(layout,3,false,false,2,false).save(activity);
            MediaRecyclerView grid=new MediaRecyclerView(activity);
            assertEquals(layout,grid.layoutMode());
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
                android.widget.FrameLayout pill=(android.widget.FrameLayout)top.getChildAt(0);
                TextView label=(TextView)pill.getChildAt(0);
                assertEquals("18",label.getText().toString());
                pill.performClick();
                assertEquals("1",label.getText().toString());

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

                pager.expandAllInlineStacks();
                idlePager(pager);
                assertTrue(pager.isInlineExpandAll());
                assertTrue(pager.query.foldStacks);
                assertEquals(20,adapter.getCount());
                assertEquals(first.id,adapter.getItem(0).id);
                assertEquals(second.id,adapter.getItem(18).id);
                assertEquals(first.id,pager.representativeId(adapter.getItem(17).id));
                assertEquals(second.id,pager.representativeId(adapter.getItem(19).id));

                pager.expandAllFlatStacks();
                idlePager(pager);
                assertFalse(pager.query.foldStacks);
                assertFalse(pager.isInlineExpandAll());
                assertEquals(20,pager.total);
                assertEquals(group.get(17).longValue(),adapter.getItem(0).id);
                assertFalse(grid.recyclerAdapter().getCurrentList().stream().anyMatch(e->e.expandedStackCover));
                pager.expandAllInlineStacks();
                idlePager(pager);
                assertTrue(pager.query.foldStacks);
                assertTrue(pager.isInlineExpandAll());
                assertEquals(20,adapter.getCount());
                pager.collapseAllStacks();
                assertTrue(pager.query.foldStacks);
                assertFalse(pager.hasExpandedStacks());
                assertEquals(2,adapter.getCount());
            }
        }
    }

    @Test public void autoInlineUsesOnlyLoadedWindowsAndResetsOnQueryChanges() throws Exception {
        StackRepositoryTest fixture=new StackRepositoryTest();
        fixture.prepare();
        long first=fixture.image("first.jpg","A/",9000,8,8,10).id;
        long firstChild=fixture.image("first-child.png","A/",9001,8,8,10).id;
        long middle=fixture.image("middle.jpg","A/",1250,8,8,10).id;
        long middleChild=fixture.image("middle-child.png","A/",1251,8,8,10).id;
        long last=fixture.image("last.jpg","A/",100,8,8,10).id;
        long lastChild=fixture.image("last-child.png","A/",101,8,8,10).id;
        var sql=fixture.db.getWritableDatabase();
        sql.beginTransaction();
        try{
            for(int i=0;i<520;i++)fixture.image("filler-"+i+".jpg","A/",1000L+i,8,8,10);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        fixture.stacks.group(List.of(first,firstChild),null);
        fixture.stacks.group(List.of(middle,middleChild),null);
        fixture.stacks.group(List.of(last,lastChild),null);

        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();
            MediaRecyclerView grid=new MediaRecyclerView(activity);
            MediaAdapter adapter=new MediaAdapter(activity);
            grid.setMediaAdapter(adapter);
            activity.setContentView(grid);
            try(PagedGrid pager=new PagedGrid(activity,grid,adapter,ignored->{})){
                pager.load(new LibraryQuery());
                idlePager(pager);
                pager.expandAllInlineStacks();
                idlePager(pager);
                assertEquals(first,pager.representativeId(firstChild));
                assertEquals(middleChild,pager.representativeId(middleChild));
                assertEquals(lastChild,pager.representativeId(lastChild));
                assertEquals(526,pager.displayedTotal());
                pager.selectAll();
                idlePager(pager);
                assertTrue(adapter.getSelected().contains(lastChild));
                assertEquals(526,adapter.getSelected().size());
                assertEquals(0,adapter.selected.stacks());
                assertEquals(lastChild,pager.representativeId(lastChild));
                pager.toggleAll();
                idlePager(pager);
                assertFalse(adapter.isSelectionMode());

                // The next window appends its auto-expanded groups without dropping the current window.
                grid.scrollToMedia(adapter.getCount()-1,false,true);
                GalleryInteractionTest.layout(grid,360,540);
                int count=grid.recyclerAdapter().getItemCount();
                pager.onMediaScroll(count-1,1,count,false);
                idlePager(pager);
                assertEquals(first,pager.representativeId(firstChild));
                assertEquals(middle,pager.representativeId(middleChild));
                assertEquals(lastChild,pager.representativeId(lastChild));

                adapter.setSelectionMode(true);
                adapter.getSelected().add(first);
                adapter.getSelected().add(firstChild);
                pager.seek(pager.total-1);
                idlePager(pager);
                assertEquals(firstChild,pager.representativeId(firstChild));
                assertEquals(last,pager.representativeId(lastChild));
                assertEquals(0,adapter.selected.stacks());
                assertTrue(adapter.getSelected().contains(firstChild));

                pager.seek(0);
                idlePager(pager);
                assertEquals(first,pager.representativeId(firstChild));
                assertEquals(lastChild,pager.representativeId(lastChild));
                LibraryQuery changed=LibraryQuery.parse(pager.query.json());
                changed.filename="first";
                pager.filter(changed);
                idlePager(pager);
                assertFalse(pager.hasExpandedStacks());
                assertEquals(1,adapter.getCount());
            }
        }
    }

    @Test public void ordinarySelectionRemovesOnlyMembersAndProtectsLastPair()throws Exception{
        var f=new StackRepositoryTest();f.prepare();
        var ids=new ArrayList<Long>();
        for(int i=0;i<8;i++)ids.add(f.image("m"+i+".jpg","A/",i+1,8,8,4).id);
        long stack=f.stacks.group(ids.subList(0,5),null);
        long other=f.stacks.group(ids.subList(5,7),null);
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();
            var anchor=new android.widget.Button(a);a.setContentView(anchor);
            var q=new LibraryQuery();
            for(var invalid:List.of(List.of(ids.get(0),ids.get(5)),List.of(ids.get(0),ids.get(7)),List.of(ids.get(7)))){
                var bad=SelectionUi.menu(a,anchor,invalid,q,()->{});
                assertNull(bad.getMenu().findItem(50));
                bad.dismiss();
            }
            q.foldStacks=true;
            var one=SelectionUi.menu(a,anchor,List.of(ids.get(0)),q,()->{});
            assertNotNull(one.getMenu().findItem(45));
            assertNull(one.getMenu().findItem(43));
            assertTrue(one.getMenu().performIdentifierAction(50,0));
            one.dismiss();idleWrites();
            assertEquals(0,f.db.getMedia(ids.get(0)).stackId);
            assertNotEquals(ids.get(0).longValue(),f.stacks.groups(List.of(stack),null).get(0).cover());
            q.foldStacks=false;
            var two=SelectionUi.menu(a,anchor,ids.subList(1,3),q,()->{});
            assertNull(two.getMenu().findItem(40));
            assertTrue(two.getMenu().performIdentifierAction(50,0));two.dismiss();idleWrites();
            assertEquals(2,StackRepository.memberCount(f.db.getReadableDatabase(),stack));
            for(int answer:new int[]{-2,-1}){
                var last=SelectionUi.menu(a,anchor,List.of(ids.get(3)),q,()->{});
                assertTrue(last.getMenu().performIdentifierAction(50,0));last.dismiss();
                var confirmation=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
                assertTrue(confirmation.getButton(answer).performClick());
                idleWrites();
                assertEquals(answer==-2?stack:0L,f.db.getMedia(ids.get(4)).stackId);
            }
            assertTrue(f.stacks.exists(other));
        }
    }

    private static void idleWrites()throws Exception{
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        TaskUi.worker.submit(()->{}).get(10,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void memberRemovalChecksTheCurrentFolderAlbumTagAndSearchScope()throws Exception{
        var f=new StackRepositoryTest();f.prepare();
        var db=f.db;var sql=db.getWritableDatabase();
        long album=db.createAlbum("Local",null,false,null);
        var rule=new SmartRule();
        rule.conditions.add(new SmartRule.Condition("rating","gte","4"));
        long smart=db.createAlbum("Rated",null,true,rule.toJson());
        for(String mode:List.of("folder","album","smart","tag","globalSearch")){
            long a=f.image(mode+"A.jpg","A/",10,8,8,10).id;
            long b=f.image(mode+"B.jpg","A/",20,8,8,11).id;
            long c=f.image(mode+"C.jpg","A/",30,8,8,12).id;
            long stack=f.stacks.group(List.of(a,b,c),null);
            LibraryQuery scope=new LibraryQuery();scope.mode=mode;
            switch(mode){
                case "album":scope.id=album;db.addToAlbum(album,List.of(a));break;
                case "folder":scope.folder="primary|A";scope.filename=mode+"A";break;
                case "smart":db.setRating(a,5);scope.id=smart;break;
                case "tag":scope.id=db.addTagToMedia(a,"group","MANUAL",1);break;
                case "globalSearch":
                    scope.rule="token113";
                    sql.execSQL("INSERT INTO global_search_media(token,media_id,created) VALUES(?,?,?)",
                            new Object[]{scope.rule,a,System.currentTimeMillis()});
                    break;
            }
            assertEquals(mode,List.of(a),scope.ids(db));
            var target=new StackRepository.MemberTarget(stack,0,null,3,FileJobs.epoch(f.context),
                    com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision());
            assertThrows(java.io.IOException.class,()->f.stacks.removeMembers(List.of(b),scope,target));
            f.stacks.removeMembers(List.of(a),scope,target);
            assertEquals(mode,0,db.getMedia(a).stackId);
            assertEquals(mode,stack,db.getMedia(b).stackId);
            assertEquals(mode,stack,db.getMedia(c).stackId);
        }
    }

    @Test public void foldedMenuCountsAllMembersAndDissolvesOnlyFoldedCards()throws Exception{
        var f=new StackRepositoryTest();f.prepare();
        var ids=new ArrayList<Long>();
        for(int i=0;i<8;i++)ids.add(f.image((i==0||i==3||i>=5?"visible":"other")+i+".jpg","A/",i+1,8,8,4).id);
        long first=f.stacks.group(ids.subList(0,3),null);
        long second=f.stacks.group(ids.subList(3,5),null);
        long untouched=f.stacks.group(ids.subList(5,7),null);
        var selected=new StackSelection();
        selected.use(java.util.Map.of(ids.get(0),new StackSelection.Card(first,1),ids.get(3),new StackSelection.Card(second,1)));
        selected.addAll(List.of(ids.get(0),ids.get(3),ids.get(5),ids.get(7)));
        var q=new LibraryQuery();q.foldStacks=true;q.filename="visible";
        var snapshot=(StackSelection.Targets)selected.snapshot(List.copyOf(selected));
        var plan=f.stacks.previewDissolve(snapshot,q);
        assertEquals(5,plan.total());
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();var anchor=new android.widget.Button(a);a.setContentView(anchor);
            for(int answer:new int[]{-2,-1}){
                var menu=SelectionUi.menu(a,anchor,snapshot,q,()->{});
                assertNull(menu.getMenu().findItem(50));
                assertEquals(a.getString(R.string.stack_dissolve),menu.getMenu().findItem(43).getTitle());
                assertTrue(menu.getMenu().performIdentifierAction(43,0));
                menu.dismiss();idleInteraction();
                var dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
                assertNotNull(ActivitySmokeTest.text(dialog.getWindow().getDecorView(),
                        a.getString(R.string.stack_dissolve_confirm,2,5)));
                assertTrue(dialog.getButton(answer).performClick());
                idleWrites();
                assertEquals(answer==-2,f.stacks.exists(first));
                assertEquals(answer==-2,f.stacks.exists(second));
                assertTrue(f.stacks.exists(untouched));
                assertEquals(0,f.db.getMedia(ids.get(7)).stackId);
            }
            assertThrows(java.io.IOException.class,()->f.stacks.dissolveConfirmed(plan));
        }
    }

    @Test public void singleExpandedMemberCanBeSetAsCoverFromTheGridMenu() throws Exception {
        StackRepositoryTest fixture=new StackRepositoryTest();
        fixture.prepare();
        long original=fixture.image("original.jpg","A/",100,8,8,10).id;
        long alternate=fixture.image("alternate.png","A/",200,8,8,10).id;
        long stack=fixture.stacks.group(List.of(original,alternate),null);
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity activity=host.get();
            android.widget.Button anchor=new android.widget.Button(activity);
            activity.setContentView(anchor);
            LibraryQuery scope=new LibraryQuery();
            scope.foldStacks=true;
            var menu=SelectionUi.menu(activity,anchor,List.of(alternate),scope,()->{});
            assertEquals("设为主图",menu.getMenu().findItem(45).getTitle().toString());
            assertTrue(menu.getMenu().performIdentifierAction(45,0));
            TaskUi.worker.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(alternate,fixture.stacks.groups(List.of(stack),null).get(0).cover());
        }
    }

    @Test public void denseInlinePaginationTrimsWholeStacksAndUsesTheSlideFastPath() throws Exception {
        checkDensePaging(MediaRecyclerView.LAYOUT_GRID);
    }

    @Test public void justifiedInlinePaginationKeepsStacksWholeAndSeekSurvivesResize() throws Exception {
        checkDensePaging(MediaRecyclerView.LAYOUT_JUSTIFIED);
    }

    @Test public void infoListInlinePaginationAndSeekKeepStackBoundaries() throws Exception {
        checkDensePaging(MediaRecyclerView.LAYOUT_INFO);
    }

    private void checkDensePaging(String layout) throws Exception {
        boolean justified=MediaRecyclerView.LAYOUT_JUSTIFIED.equals(layout);
        StackRepositoryTest fixture=new StackRepositoryTest();
        fixture.prepare();
        var db=fixture.db.getWritableDatabase();
        db.beginTransaction();
        try{
            db.execSQL("WITH RECURSIVE ids(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM ids WHERE n<4100)"
                    +" INSERT INTO media(id,uri,name,date_modified,relative_path)"
                    +" SELECT n,'content://dense/'||n,'image-'||n,1+n,'Dense/' FROM ids");
            if(justified)db.execSQL("UPDATE media SET height=120,width=CASE id%3 WHEN 0 THEN 90 WHEN 1 THEN 160 ELSE 100 END");
            db.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at)"
                    +" SELECT (id+4)/5,id,0,0 FROM media WHERE (id-1)%5=0");
            db.execSQL("INSERT INTO media_stack_items(media_id,stack_id) SELECT id,(id+4)/5 FROM media");
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}

        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();
            new MediaPresentation(layout,3,false,false,2,false).save(activity);
            MediaRecyclerView grid=new MediaRecyclerView(activity);
            assertEquals(layout,grid.layoutMode());
            MediaAdapter adapter=new MediaAdapter(activity);
            grid.setMediaAdapter(adapter);
            activity.setContentView(grid);
            try(PagedGrid pager=new PagedGrid(activity,grid,adapter,ignored->{})){
                LibraryQuery scope=new LibraryQuery();
                scope.sort="modified";
                scope.grouping="none";
                pager.load(scope);
                idlePager(pager);
                pager.expandAllInlineStacks();
                idlePager(pager);
                assertEquals(PagedGrid.MAX_INLINE_DISPLAY,adapter.getCount());
                assertEquals(4100,pager.displayedTotal());
                long tail=adapter.getItem(adapter.getCount()-1).id;
                for(int page=0;page<5;page++){
                    int rows=grid.recyclerAdapter().getItemCount();
                    grid.scrollToMedia(adapter.getCount()-1,false,true);
                    GalleryInteractionTest.layout(grid,360,540);
                    long[] anchor=grid.scrollAnchor();
                    assertNotNull(anchor);
                    pager.onMediaScroll(rows-1,1,rows,false);
                    idlePager(pager);
                    assertTrue("page "+page+" before="+tail+" now="+adapter.getItem(adapter.getCount()-1).id
                            +" anchor="+anchor[0]+" first="+grid.firstMediaPosition()+" last="+grid.lastMediaPosition()
                            +" range="+pager.absolutePosition(0)+".."+pager.absolutePosition(adapter.getCount()-1)
                            +" count="+adapter.getCount()+" layout="+grid.layoutMode(),grid.recyclerAdapter().lastSubmitUsedFastPath());
                    assertTrue("page "+page+" contains "+adapter.getCount()+" images",
                            adapter.getCount()<=PagedGrid.MAX_INLINE_DISPLAY);
                    assertTrue(adapter.getItems().stream().anyMatch(item->item.id==anchor[0]));
                    assertEquals(0,adapter.getCount()%5);
                    long next=adapter.getItem(adapter.getCount()-1).id;
                    assertTrue(next<tail);
                    tail=next;
                }
                assertTrue("the last stack is present",tail>=1&&tail<=5);
                pager.seek(410);
                idlePager(pager);
                assertEquals(PagedGrid.MAX_INLINE_DISPLAY,adapter.getCount());
                assertEquals(4100,pager.displayedTotal());
                int target=0;
                for(int offset=0;offset<adapter.getCount();offset+=5){
                    Models.MediaItem cover=adapter.getItem(offset);
                    if(pager.absolutePosition(offset)==410)target++;
                    assertEquals(5,cover.stackVisibleCount);
                    assertEquals(1,cover.id%5);
                    for(int member=1;member<5;member++){
                        Models.MediaItem child=adapter.getItem(offset+member);
                        assertEquals(cover.stackId,child.stackId);
                        assertEquals(cover.id,pager.representativeId(child.id));
                    }
                }
                assertEquals(1,target);
            }
        }
    }

    private static void idlePager(PagedGrid pager) throws Exception {
        pager.worker.submit(()->{}).get(35,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static void idleInteraction() throws Exception {
        TaskUi.interactionWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
}
