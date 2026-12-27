package com.animeshelf.app;

import android.os.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class SearchUiRevisionTest {
    private AppDatabase db;
    private final CancellationSignal signal=new CancellationSignal();
    @Before public void start()throws Exception{
        new ActivitySmokeTest().setup();
        db=AppDatabase.get(RuntimeEnvironment.getApplication());
    }
    private long add(String name){
        Models.MediaItem item=new Models.MediaItem();
        item.uri="content://test/"+name;item.name=name;item.volume="primary";item.relativePath="Pictures/A/";
        item.width=1920;item.height=1080;item.dateModified=1700000000000L;
        return db.upsertMedia(item);
    }
    private static <T>T field(Object a,String key){return org.robolectric.util.ReflectionHelpers.getField(a,key);}
    private static void drain(PagedGrid pager)throws Exception{
        // A recreated activity may enqueue another refresh from the first main-loop callback.
        var main=Shadows.shadowOf(Looper.getMainLooper());
        for(int i=0;i<8;i++){
            main.idle();
            pager.worker.submit(()->{}).get(30,java.util.concurrent.TimeUnit.SECONDS);
            main.idle();
            if(pager.ready()&&!(boolean)field(pager,"busy"))return;
        }
        fail("Gallery refresh failed, ready="+pager.ready()+" busy="+field(pager,"busy")
                +" closed="+field(pager,"closed")+" pending="+pager.activeQuery().sort
                +" toast="+org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
    }
    private static int headers(GalleryActivity screen)throws Exception{
        PagedGrid pager=field(screen,"pager");
        pager.onLoadError(error->{throw new AssertionError("Failed to load "+pager.activeQuery().sort,error);});
        drain(pager);
        var grid=pager.grid;var adapter=grid.recyclerAdapter();
        int headers=0;
        for(int i=0;i<adapter.getItemCount();i++)if(adapter.getItem(i).header)headers++;
        System.out.println("UI56 effective="+pager.query.sort+"/"+pager.query.grouping+" grid="+field(grid,"grouping")+" headers="+headers);
        return headers;
    }
    private Set<Long> ids(SearchSpec spec){return new HashSet<>(SearchSpec.parse(spec.json()).query().ids(db));}
    @Test public void discreteRatingsDoNotFillGapsAndSurviveSaving(){
        var spec=new SearchSpec();long[] media=new long[6];
        for(int i=0;i<=5;i++){media[i]=add("分数"+i+".jpg");db.setRating(media[i],i);}
        for(String v:List.of("1","3","4"))SearchSets.toggle(spec,"rating",v);
        assertEquals(1,SearchDraft.items(spec).size());
        var expected=Set.of(media[0],media[2],media[5]);assertEquals(expected,ids(spec));
        var album=new LibraryQuery();album.mode="smart";album.id=spec.saveAlbum(db,"离散",signal);
        assertEquals(expected,new HashSet<>(album.ids(db)));
        var reopened=new SearchSpec();reopened.replaceTree(SmartRule.fromJson(AlbumRules.definition(db,album.id).ruleJson));
        assertEquals(Set.of("0","2","5"),SearchSets.selected(reopened,"rating"));
        SearchSets.toggle(reopened,"rating","4");
        assertEquals(Set.of(media[0],media[2],media[4],media[5]),ids(reopened));
        SearchSets.clear(spec,"rating");spec.filters.put("minRating","2");spec.filters.put("maxRating","4");
        var draft=new SearchDraft(spec);draft.edit("minWidth","1");
        assertEquals(Set.of(media[2],media[3],media[4]),ids(draft.spec));
        SearchSets.toggle(draft.spec,"rating","3");
        assertFalse(draft.spec.filters.containsKey("minRating"));assertFalse(draft.spec.filters.containsKey("maxRating"));
        assertEquals(Set.of(media[2],media[4]),ids(draft.spec));
    }
    @Test public void legacyGifAndUnknownDimensions(){
        long image=add("类别.jpg"),gif=add("类别.GIF"),video=add("类别.mp4"),unknown=add("类别.png");
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE media SET is_video=1,width=900,height=1200 WHERE id="+video);
        sql.execSQL("UPDATE media SET width=height WHERE id="+gif);
        sql.execSQL("UPDATE media SET width=0,height=0 WHERE id="+unknown);
        var s=new SearchSpec();s.term="类别";s.filters.put("type","image");
        assertEquals(Set.of(image,gif,unknown),ids(s));
        assertEquals(Set.of("image","gif"),SearchSets.selected(s,"type"));
        SearchSets.toggle(s,"type","image");assertEquals(Set.of(gif),ids(s));
        SearchSets.clear(s,"type");SearchSets.toggle(s,"type","gif");
        assertEquals(Set.of(image,video,unknown),ids(s));
        var reopened=new SearchSpec();reopened.replaceTree(s.rule(db,true));
        assertEquals(Set.of("image","video"),SearchSets.selected(reopened,"type"));
        SearchSets.toggle(reopened,"type","gif");assertEquals(4,ids(reopened).size());
        SearchSets.toggle(s,"type","gif");assertFalse(s.filters.containsKey("typeSet"));
        SearchSets.toggle(s,"orientation","square");assertEquals(Set.of(image,video),ids(s));
        SearchSets.toggle(s,"orientation","square");assertEquals(4,ids(s).size());
        var explicit=new SmartRule();explicit.conditions.add(new SmartRule.Condition("orientation","in",
                new org.json.JSONArray(SearchSets.options("orientation")).toString()));
        s.advanced=explicit.toJson();assertEquals(Set.of(image,gif,video),ids(s));
        reopened.replaceTree(s.rule(db,true));assertEquals(Set.of(image,gif,video),ids(reopened));
        SearchSets.toggle(reopened,"orientation","square");SearchSets.toggle(reopened,"orientation","square");
        assertEquals(4,ids(reopened).size());
    }
    @Test public void emptyAndMalformedFailClosed(){
        for(String field:SearchSets.KEYS){
            SearchSpec s=new SearchSpec();s.term="不放宽";
            for(String v:SearchSets.options(field))SearchSets.toggle(s,field,v);
            assertFalse(new SearchDraft(s).valid());
            for(String bad:List.of("","-1","6","bad","0,0","image,","square,unknown")){
                s.filters.put(field+"Set",bad);
                assertThrows(IllegalArgumentException.class,()->s.compile(db,signal));
            }
        }
    }
    @Test public void hierarchyAndTransactionalRename(){
        long a=db.createAlbum("甲",null,false,""),b=db.createAlbum("乙",null,false,"");
        long x=db.createAlbum("分支",a,false,""),y=db.createAlbum("分支",b,false,"");
        for(int n=0;n<90;n++)db.createAlbum("目录"+n,null,false,"");
        assertTrue(ScopeCatalog.albums(db,true).size()>90);
        assertEquals("甲 / 分支",ScopeCatalog.albumPath(db,x));assertEquals("乙 / 分支",ScopeCatalog.albumPath(db,y));
        var s=new SearchSpec();s.term="原始";s.grouping="month";s.parent=x;
        long id=s.saveAlbum(db,"册",signal);var original=AlbumRules.definition(db,id);
        var rule=SmartRule.fromJson(original.ruleJson);
        db.createAlbum("Clash",x,false,"");db.createAlbum("新名字",y,false,"");
        assertThrows(IllegalArgumentException.class,()->QueryDefinition.save(db,rule,"clash",x,id,original.ruleJson,"册",null,signal));
        assertThrows(IllegalArgumentException.class,()->QueryDefinition.save(db,rule,"另存",x,0,null,null,"乙 / 分支",signal));
        assertEquals(id,QueryDefinition.save(db,rule,"新名字",x,id,original.ruleJson,"册",null,signal));
        assertThrows(IllegalArgumentException.class,()->QueryDefinition.save(db,rule,"过期",x,id,original.ruleJson,"册",null,signal));
        var updated=AlbumRules.definition(db,id);
        assertEquals("新名字",updated.name);assertEquals(original.parentId,updated.parentId);assertEquals(original.ruleJson,updated.ruleJson);
    }
    @Test public void renameFormRejectsCollisionAndDetectsChangesThroughRotation()throws Exception{
        var s=new SearchSpec();s.term="冲突";long id=s.saveAlbum(db,"原名",signal);db.createAlbum("存在",null,false,"");
        var intent=new android.content.Intent(db.context(),SmartAlbumActivity.class).putExtra("id",id);
        try(var host=Robolectric.buildActivity(SmartAlbumActivity.class,intent).setup()){
            var a=host.get();assertTrue(a.name.isFocusable());a.name.setText("存在");a.save();
            a.worker.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse(a.isFinishing());assertFalse(a.saving);assertNotNull(a.name.getError());
            a.name.setText("草稿");
            db.getWritableDatabase().execSQL("UPDATE albums SET name='外部' WHERE id="+id);
            host.recreate();a=host.get();assertEquals("草稿",a.name.getText().toString());a.save();
            a.worker.submit(()->{}).get();Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse(a.isFinishing());assertEquals("外部",AlbumRules.definition(db,id).name);
        }
    }
    private static void settleStack(PagedGrid pager)throws Exception{
        var main=Shadows.shadowOf(Looper.getMainLooper());
        for(int i=0;i<2;i++){
            TaskUi.interactionWorker.submit(()->{}).get();main.idle();
            TaskUi.worker.submit(()->{}).get();main.idle();
        }
        drain(pager);
    }

    @Test public void managementOnlyPrunesUnavailableItemsAndReleasesItsSnapshot()throws Exception{
        long a=add("pick-a.jpg"),b=add("pick-b.jpg"),c=add("pick-c.jpg"),d=add("pick-d.jpg");
        var scope=GlobalSearch.snapshotIds(db,List.of(a,b,c,d));
        scope.foldStacks=false;
        var intent=new android.content.Intent(db.context(),GalleryActivity.class).putExtra("query",scope.json())
                .putExtra("searchManage",true).putExtra("searchPick",a);
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE media SET offline=1 WHERE id="+a);
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
            var screen=host.get();PagedGrid pager=field(screen,"pager");drain(pager);
            assertFalse(screen.isFinishing());assertEquals(3,pager.total);
            MediaAdapter adapter=field(screen,"adapter");
            adapter.setSelectionMode(true);adapter.toggleFromTap(b);adapter.toggleFromTap(c);
            add("pick-new.jpg");
            sql.execSQL("UPDATE media SET name='changed.jpg',rating=4 WHERE id="+b);
            sql.execSQL("UPDATE media SET deleted=1 WHERE id="+c);
            sql.execSQL("UPDATE media SET hidden=1 WHERE id="+d);
            LibrarySchema.bumpLibraryRevision(sql);
            List<Long> submitted=new ArrayList<>();
            StackUi.withScope(screen,adapter.getSelectedList(),pager.query,submitted::addAll);
            settleStack(pager);
            assertTrue(submitted.isEmpty());assertFalse(screen.isFinishing());
            assertEquals(List.of(b),pager.searchOrder());
            assertEquals(Set.of(b),adapter.getSelected());
            StackUi.withScope(screen,adapter.getSelectedList(),pager.query,submitted::addAll);
            settleStack(pager);assertEquals(List.of(b),submitted);
            screen.finish();
        }
        TaskUi.worker.submit(()->{}).get();
        assertTrue(scope.ids(db).isEmpty());
    }

    @Test public void outsideMembersNeedConfirmationAndNeverJoinFileSelection()throws Exception{
        var repo=new StackRepository(db);
        long a=add("in-1.jpg"),b=add("in-2.jpg"),out=add("out.jpg"),c=add("in-3.jpg");
        long stack=repo.group(List.of(a,b,out),new LibraryQuery());
        var scope=GlobalSearch.snapshotIds(db,List.of(a,b,c));scope.foldStacks=true;
        var intent=new android.content.Intent(db.context(),GalleryActivity.class).putExtra("query",scope.json())
                .putExtra("searchManage",true);
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
            var screen=host.get();PagedGrid pager=field(screen,"pager");drain(pager);
            MediaAdapter adapter=field(screen,"adapter");adapter.setSelectionMode(true);
            for(long id:pager.searchOrder())adapter.toggleFromTap(id);
            var selected=adapter.getSelectedList();
            assertEquals(1,repo.previewDissolve(StackUi.targets(selected),scope).outside());
            List<Long> chosen=new ArrayList<>();
            StackUi.withScope(screen,selected,pager.query,chosen::addAll);settleStack(pager);
            assertEquals(Set.of(a,b,c),new HashSet<>(chosen));
            var preview=repo.previewMerge(chosen,scope);
            assertEquals(1,preview.outside());assertEquals(4,preview.membership().size());
            for(int button:new int[]{-2,-1}){
                StackUi.form(screen,chosen,pager.query,screen::refreshSelection);settleStack(pager);
                var dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
                assertTrue(dialog.isShowing());dialog.getButton(button).performClick();
                Shadows.shadowOf(Looper.getMainLooper()).idle();settleStack(pager);
                if(button==-2){assertTrue(repo.exists(stack));assertEquals(2,pager.total);}
                else{assertEquals(1,pager.total);assertEquals(3,pager.rawSearchCount());}
            }
            assertEquals(db.getMedia(c).stackId,db.getMedia(out).stackId);
            assertThrows(java.io.IOException.class,()->repo.groupConfirmed(chosen,scope,preview));
        }
    }

    @Test public void tenMergesInOneManagementSession()throws Exception{
        var repo=new StackRepository(db);
        List<Long> raw=new ArrayList<>();
        for(int i=0;i<11;i++){
            long a=add(i+"-a.jpg"),b=add(i+"-b.jpg");
            repo.group(List.of(a,b),new LibraryQuery());raw.add(a);raw.add(b);
        }
        var scope=GlobalSearch.snapshotIds(db,raw);
        scope.foldStacks=true;scope.sort="name";scope.grouping="none";
        var intent=new android.content.Intent(db.context(),GalleryActivity.class).putExtra("query",scope.json())
                .putExtra("searchManage",true).putExtra("searchRevision",BrowseIndexCache.revision(db))
                .putExtra("searchCount",raw.size()).putExtra("searchPick",0L);
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
            for(int round=0;round<10;round++){
                var screen=host.get();PagedGrid pager=field(screen,"pager");drain(pager);
                MediaAdapter adapter=field(screen,"adapter");
                assertEquals(11-round,pager.total);
                if(round>0){
                    assertTrue(adapter.isSelectionMode());
                    assertTrue(adapter.getSelected().isEmpty());
                }
                if(round==0)adapter.setSelectionMode(true);
                adapter.toggleFromTap(pager.searchOrder().get(0));
                adapter.toggleFromTap(pager.searchOrder().get(1));
                StackUi.withScope(screen,adapter.getSelectedList(),pager.query,chosen->
                        StackUi.form(screen,chosen,pager.query,()->org.robolectric.util.ReflectionHelpers.callInstanceMethod(screen,"load")));
                settleStack(pager);
                assertEquals("round "+(round+1)+" "+org.robolectric.shadows.ShadowToast.getTextOfLatestToast(),10-round,pager.total);
                assertEquals(raw.size(),pager.rawSearchCount());
                assertFalse(screen.isFinishing());
                if(round==4)host.recreate();
            }
        }
    }

    @Test public void managementKeepsSnapshotAndPicksAcrossEverySortAndRotation()throws Exception{
        checkManagedRotation(false);
    }

    @Test public void masonryKeepsSearchSnapshotAndSelectionAfterSortAndRotation()throws Exception{
        new MediaPresentation("masonry",3,true,true,2,false).save(db.context());
        checkManagedRotation(true);
    }

    private void checkManagedRotation(boolean masonry)throws Exception{
        long a=add("A.jpg"),b=add("B.jpg"),c=add("C.jpg");
        var scope=GlobalSearch.snapshotIds(db,List.of(a,b));scope.sort="modified";scope.grouping="none";scope.foldStacks=false;
        var intent=new android.content.Intent(db.context(),GalleryActivity.class).putExtra("query",scope.json()).putExtra("searchManage",true);
        var prefs=db.context().getSharedPreferences("display",0);
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
            var screen=host.get();PagedGrid pager=field(screen,"pager");drain(pager);
            assertEquals(masonry,pager.grid.isMasonry());
            var before=prefs.getAll();MediaAdapter adapter=field(screen,"adapter");
            adapter.setSelectionMode(true);adapter.toggleFromTap(b);
            screen.findViewById(R.id.btnSort).performClick();
            var sortDialog=(android.app.AlertDialog)org.robolectric.shadows.ShadowDialog.getLatestDialog();
            assertNotNull(sortDialog);
            sortDialog.findViewById(android.R.id.content).findViewWithTag("sort:name").performClick();
            sortDialog.findViewById(android.R.id.content).findViewWithTag("asc").performClick();
            sortDialog.getButton(-1).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle(); // Dialog dispatches the click via a Handler.
            drain(pager);
            assertEquals("name",pager.query.sort);assertEquals(Set.of(b),adapter.getSelected());
            for(String sort:List.of("name","rating","path","size","collected","modified","taken","takenModified")){
                for(boolean asc:new boolean[]{true,false}){
                    LibraryQuery change=LibraryQuery.parse(scope.json());change.rule="must not replace scope";
                    change.sort=sort;change.ascending=asc;change.grouping="week";screen.sortSession(change);drain(pager);
                    assertEquals(scope.rule,pager.query.rule);assertEquals(sort,pager.query.sort);assertEquals(asc,pager.query.isAscending());
                    assertEquals(Set.of(a,b),new HashSet<>(pager.searchOrder()));assertFalse(pager.hasSearchId(c));
                    assertEquals(Set.of(b),adapter.getSelected());assertEquals(pager.query.ids(db),pager.searchOrder());
                }
            }
            assertEquals(before,prefs.getAll());assertEquals(scope.json(),intent.getStringExtra("query"));
            host.recreate();pager=field(host.get(),"pager");drain(pager);adapter=field(host.get(),"adapter");
            assertEquals(masonry,pager.grid.isMasonry());
            assertEquals("takenModified",pager.query.sort);assertEquals(Set.of(b),adapter.getSelected());
            CustomOrder.save(db,pager.query,List.of(b,a));
            host.get().onActivityResult(93,android.app.Activity.RESULT_OK,null);drain(pager);
            assertEquals(List.of(b,a),pager.searchOrder());assertEquals(Set.of(b),adapter.getSelected());
            assertEquals(scope.rule,pager.query.rule);
            assertEquals(before,prefs.getAll());
        }
    }
    @Test public void boundaryFallsBackOnlyAbove480()throws Exception{
        var sql=db.getWritableDatabase();
        sql.execSQL("WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<481)"
                +" INSERT INTO media(id,uri,name,date_modified,folder_key,relative_path,width,height,mime,rating)"
                +" SELECT n,'content://test/group/'||n,'stack-'||n||'.jpg',1700000000000+n,"
                +" 'Large','Large/',1920,1080,'image/jpeg',CASE WHEN n=481 THEN 2 ELSE 1 END FROM seq");
        sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,2,0,0)");
        sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) SELECT id,1,id FROM media");
        LibrarySchema.bumpLibraryRevision(sql);LibrarySchema.bumpStackRevision(sql);
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            PagedGrid pager=field(host.get(),"pager");
            for(int count:new int[]{1,480,481}){
                var s=new SearchSpec();s.filters.put("ratingSet",count==1?"2":count==480?"1":"1,2");
                host.get().apply(s);drain(pager);assertEquals(count,pager.rawSearchCount());
                if(count==1){assertFalse(pager.stackActionsReady());continue;}
                pager.expandAllInlineStacks();drain(pager);
                assertEquals(count==480?1:2,pager.stackMode());assertEquals(count,pager.displayedTotal());
                assertEquals(count==480,s.fold);
                assertTrue(((MediaAdapter)field(host.get(),"adapter")).getCount()<=1200);
                pager.collapseAllStacks();drain(pager);assertEquals(1,pager.total);
            }
        }
    }
    @Test public void searchMoreUsesSameStackActionsAndRejectsAStaleMenu()throws Exception{
        long a=add("匹配一.jpg"),b=add("匹配二.jpg");
        new StackRepository(db).group(List.of(a,b,add("其他.jpg")),new LibraryQuery());
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var screen=host.get();
            var spec=new SearchSpec();spec.term="匹配";
            screen.apply(spec);
            PagedGrid pager=field(screen,"pager");
            drain(pager);
            android.widget.ImageButton more=field(screen,"more");
            more.performClick();
            var popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            var expand=popup.getMenu().getItem(1);
            assertEquals("展开所有堆叠",expand.getTitle());
            var children=expand.getSubMenu();
            assertNotNull(children);
            assertEquals(2,children.size());
            assertFalse(popup.getMenu().getItem(2).isEnabled());
            assertTrue(children.performIdentifierAction(93,0));
            popup.dismiss();drain(pager);
            assertEquals(2,pager.stackMode());
            assertEquals(Set.of(a,b),new HashSet<>(pager.searchOrder()));

            more.performClick();
            popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            var collapse=popup.getMenu().getItem(2);
            assertEquals("收起所有堆叠",collapse.getTitle());
            assertTrue(collapse.isEnabled());
            var next=new SearchSpec();next.term="配";next.fold=false;
            screen.apply(next);drain(pager);
            popup.getMenu().performIdentifierAction(collapse.getItemId(),0);
            popup.dismiss();drain(pager);
            assertEquals(2,pager.stackMode());
        }
    }

    @Test public void liveStackTogglesOnlyMatchedMembers()throws Exception{
        long a=add("命中1.jpg"),b=add("命中2.jpg");
        new StackRepository(db).group(List.of(a,b,add("未选3.jpg"),add("未选4.jpg"),add("未选5.jpg")),new LibraryQuery());
        var spec=new SearchSpec();spec.term="命中";
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            host.get().apply(spec);PagedGrid pager=field(host.get(),"pager");drain(pager);
            assertEquals(1,pager.total);assertEquals(2,pager.rawSearchCount());assertTrue(pager.stackActionsReady());
            pager.expandAllInlineStacks();drain(pager);assertEquals(1,pager.stackMode());assertEquals(2,pager.displayedTotal());
            pager.collapseAllStacks();assertEquals(1,pager.displayedTotal());
            pager.expandAllFlatStacks();drain(pager);assertEquals(2,pager.stackMode());assertEquals(Set.of(a,b),new HashSet<>(pager.searchOrder()));
            assertTrue(pager.stackActionsReady());pager.expandAllInlineStacks();drain(pager);
            assertEquals(1,pager.stackMode());assertEquals(2,pager.displayedTotal());
            pager.collapseAllStacks();assertEquals(0,pager.stackMode());
        }
    }
    @Test public void groupedHeadersFollowRuleChangesAndExplicitNone()throws Exception{
        add("分组标题.jpg");
        SearchSpec spec=new SearchSpec();spec.term="分组标题";spec.grouping="year";
        long id=spec.saveAlbum(db,"标题",signal);
        var intent=new android.content.Intent(db.context(),GalleryActivity.class)
                .putExtra("mode","smart").putExtra("id",id).putExtra("rule",AlbumRules.definition(db,id).ruleJson);
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
            assertEquals(1,headers(host.get()));
            for(String sort:List.of("collected","modified","taken","takenModified","name","rating","size","path")){
                spec.sort=sort;spec.grouping=sort.equals("modified")?"month":"day";
                var old=AlbumRules.definition(db,id);
                QueryDefinition.save(db,spec.rule(db,true),old.name,null,id,old.ruleJson,signal);
                host.get().onFilesChanged();assertEquals(sort,1,headers(host.get()));
            }
            var old=AlbumRules.definition(db,id);spec.grouping="none";
            QueryDefinition.save(db,spec.rule(db,true),old.name,null,id,old.ruleJson,signal);
            host.get().onFilesChanged();assertEquals(0,headers(host.get()));
            host.recreate();assertEquals(0,headers(host.get()));
        }
    }
    @Test public void saveDialogRetainsConflictAndAllowsRetry()throws Exception{
        db.createAlbum("已存在",null,false,"");
        var main=Shadows.shadowOf(Looper.getMainLooper());
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            SearchSpec s=new SearchSpec();s.term="已存在";host.get().apply(s);
            assertNull(host.get().findViewById(android.R.id.content).findViewWithTag("saveQuery"));
            org.robolectric.util.ReflectionHelpers.callInstanceMethod(host.get(),"saveAs");
            AlbumForm form=field(host.get(),"albumForm");
            android.app.AlertDialog dialog=field(form,"dialog");
            android.widget.EditText name=field(form,"name");
            main.idleFor(java.time.Duration.ofMillis(210));
            TaskUi.interactionWorker.submit(()->{}).get();main.idle();
            assertNotNull(name.getError());
            dialog.getButton(-1).performClick();
            TaskUi.interactionWorker.submit(()->{}).get();main.idle();
            assertTrue(dialog.isShowing());assertTrue(name.isEnabled());assertEquals("已存在",name.getText().toString());
            name.setText("重试成功");assertNull(name.getError());
            dialog.getButton(-1).performClick();
            TaskUi.interactionWorker.submit(()->{}).get();main.idle();
            assertFalse(dialog.isShowing());assertEquals(2,AlbumRules.definitions(db).size());
        }
    }
    @Test public void savedWeekHasRealHeadersEvenAfterVisibilityRefresh()throws Exception{
        add("相册A.jpg");long b=add("相册B.jpg");
        db.getWritableDatabase().execSQL("UPDATE media SET date_modified=date_modified+1209600000 WHERE id="+b);
        var s=new SearchSpec();s.term="相册";s.grouping="week";
        long id=s.saveAlbum(db,"测试分组",signal);
        var a=AlbumRules.definition(db,id);
        System.out.println("UI56 input="+s.view()+" persisted="+SmartRule.fromJson(a.ruleJson).view);
        db.context().getSharedPreferences("display",0).edit().putBoolean("showMediaGroupHeaders",false).commit();
        for(boolean immediate:new boolean[]{true,false}){
            var intent=new android.content.Intent(db.context(),GalleryActivity.class).putExtra("mode","smart").putExtra("id",id).putExtra("title",a.name);
            if(immediate)intent.putExtra("rule",a.ruleJson);
            try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
                assertEquals(2,headers(host.get()));
                org.robolectric.util.ReflectionHelpers.setField(host.get(),"showHidden",true);
                host.get().onFilesChanged();
                assertEquals(2,headers(host.get()));
            }
        }
    }
}
