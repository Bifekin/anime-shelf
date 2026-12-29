package com.animeshelf.app;

import android.os.*;
import android.widget.EditText;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class LiveSearchTest {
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
    @Test public void liveGridUsesTakenTimeAndFallsBackOnlyForCombinedSort()throws Exception{
        long a=add("chronology-a.jpg"),b=add("chronology-b.jpg"),c=add("chronology-c.jpg");
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE media SET date_taken=3000,date_modified=1000 WHERE id="+a);
        sql.execSQL("UPDATE media SET date_taken=1000,date_modified=3000 WHERE id="+b);
        sql.execSQL("UPDATE media SET date_taken=0,date_modified=2000 WHERE id="+c);
        var main=Shadows.shadowOf(Looper.getMainLooper());
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var screen=host.get();
            PagedGrid pager=ReflectionHelpers.getField(screen,"pager");
            var orders=Map.of("modified",List.of(b,c,a),"taken",List.of(a,b,c),"takenModified",List.of(a,c,b));
            for(String key:List.of("modified","taken","takenModified")){
                SearchSpec spec=new SearchSpec();spec.term="chronology";spec.sort=key;spec.grouping="week";
                screen.apply(SearchSpec.parse(spec.json()));
                pager.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);main.idle();
                assertEquals(key,orders.get(key),pager.searchOrder());
            }
        }
    }
    @Test public void aliasScopesAndDynamicRules(){
        long a=add("海边.jpg"),b=add("海边2.png"),id=db.createTag("初音未来");
        db.addTagToMedia(a,id,"MANUAL",1);assertTrue(db.renameTag(id,"Miku"));
        SearchSpec s=new SearchSpec();s.term="初音";
        assertEquals(List.of(a),s.query().ids(db));
        var hits=new SearchCandidates(db,s,signal,4).get(0,s.fields);
        assertEquals("tag:"+id,hits.get(0).key());
        assertTrue(hits.get(0).label().contains("初音未来"));
        s.filters.put(hits.get(0).key(),"Miku");
        s.filters.put("orientation","landscape");s.filters.put("minDate","2023-11-01");
        s.filters.put("maxDate","2023-11-30");
        s.term="海边";
        assertEquals(List.of(a),SearchSpec.parse(s.json()).query().ids(db));
        long multi=s.saveAlbum(db,"海边",signal);
        LibraryQuery saved=new LibraryQuery();saved.mode="smart";saved.id=multi;
        assertEquals(s.query().ids(db),saved.ids(db));
        s.fields.retainAll(EnumSet.of(GlobalSearch.Category.FILES));
        long album=s.saveAlbum(db,"海边图片",signal);
        var q=new LibraryQuery();q.mode="smart";q.id=album;
        assertEquals(List.of(a),q.ids(db));
        db.addTagToMedia(b,id,"MANUAL",1);
        assertEquals(Set.of(a,b),new HashSet<>(q.ids(db)));
        s.filters.put("exclude:"+id,"Miku");
        assertThrows(IllegalArgumentException.class,()->s.query().ids(db));
    }
    @Test public void scopeUnionsPrivacyAndInvalidReferences(){
        long a=add("a.jpg"),b=add("b.jpg"),c=add("c.jpg");
        long x=db.createAlbum("父级",null,false,""),y=db.createAlbum("孩子",x,false,"");
        var sql=db.getWritableDatabase();
        sql.execSQL("INSERT INTO album_items(album_id,media_id) VALUES("+x+","+a+"),("+y+","+b+"),("+y+","+c+")");
        sql.execSQL("UPDATE media SET hidden=1 WHERE id="+c);
        SearchSpec s=new SearchSpec();s.term="父级";
        assertTrue(s.query().ids(db).isEmpty());
        s.legacy=true;
        assertEquals(Set.of(a,b),new HashSet<>(s.query().ids(db)));
        assertEquals(2,new SearchCandidates(db,s,signal,10).get(3,s.fields).size());
        s.term="";s.filters.put("album:"+x,"父级");s.filters.put("album:"+y,"孩子");
        assertEquals(Set.of(a,b),new HashSet<>(s.raw(db,signal)));
        var folders=new SearchCandidates(db,s,signal,10).get(4,s.fields);
        assertTrue(folders.stream().anyMatch(h->h.key().equals("nestedFolder:primary|Pictures")&&h.gallery().descendants));
        s.filters.put("folder:primary|Pictures","Pictures");s.filters.put("children","1");
        assertEquals(Set.of(a,b),new HashSet<>(s.raw(db,signal)));
        s.filters.remove("folder:primary|Pictures");s.filters.remove("children");
        s.filters.put("folder:primary|Pictures/A","A");
        assertEquals(Set.of(a,b),new HashSet<>(s.raw(db,signal)));
        s.filters.put("album:999999","missing");
        assertThrows(IllegalArgumentException.class,()->s.raw(db,signal));
    }
    @Test public void noIndexRepairAndNoSnapshotDuringInput(){
        long id=add("双字_%中文.jpg");
        var sql=db.getWritableDatabase();
        GlobalSearch.syncBigrams(db);
        sql.execSQL("UPDATE media SET name='新词_%中文.jpg' WHERE id="+id);
        var s=new SearchSpec();
        for(String word:List.of("新","新词","新词_%","_%","中文","jpg")){
            s.term=word;
            assertEquals(word,List.of(id),s.query().ids(db));
        }
        assertEquals(1,sql.compileStatement("SELECT count(*) FROM media_bigram_dirty").simpleQueryForLong());
        assertEquals(0,sql.compileStatement("SELECT count(*) FROM global_search_media").simpleQueryForLong());
        signal.cancel();
        assertThrows(OperationCanceledException.class,()->s.raw(db,signal));
    }
    @Test public void historyBoundedPrivateAndSeparate(){
        var history=new SearchHistory(db.context());history.enabled=true;history.recent.clear();history.saved.clear();
        SearchSpec s=new SearchSpec();
        for(int i=0;i<24;i++){s.term="test"+i;history.record(s);}
        s.term=" TEST23 ";history.save(null,"常用",s);
        assertEquals(20,history.recent.size());assertEquals("test22",history.recent.get(1).name());
        history.enabled=false;history.recent.clear();history.persist();history.record(s);
        var next=new SearchHistory(db.context());assertTrue(next.recent.isEmpty());assertEquals(1,next.saved.size());
    }
    @Test public void longPressSelectsOnlyInDestinationGallery()throws Exception{
        add("preview-a.jpg");add("preview-b.jpg");
        var main=Shadows.shadowOf(Looper.getMainLooper());
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var screen=host.get();
            SearchSpec spec=new SearchSpec();spec.term="preview";spec.fold=false;
            screen.apply(spec);
            PagedGrid pager=ReflectionHelpers.getField(screen,"pager");
            pager.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);main.idle();
            MediaAdapter preview=ReflectionHelpers.getField(screen,"adapter");
            long pick=preview.getItem(0).id;
            Object grid=ReflectionHelpers.getField(screen,"grid");
            ReflectionHelpers.callInstanceMethod(grid,"dispatchLongClick",ReflectionHelpers.ClassParameter.from(int.class,0));
            assertFalse(preview.isSelectionMode());assertTrue(preview.getSelected().isEmpty());
            ReflectionHelpers.callInstanceMethod(grid,"updateDragSelect",ReflectionHelpers.ClassParameter.from(int.class,1));
            assertTrue(preview.getSelected().isEmpty());
            pager.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);main.idle();
            var intent=Shadows.shadowOf(screen).getNextStartedActivity();
            assertNotNull(intent);assertEquals(pick,intent.getLongExtra("searchPick",-1));
            assertTrue(preview.getSelected().isEmpty());
            host.pause().stop();
            try(var gallery=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
                PagedGrid selection=ReflectionHelpers.getField(gallery.get(),"pager");
                selection.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);main.idle();
                MediaAdapter target=ReflectionHelpers.getField(gallery.get(),"adapter");
                assertTrue(target.isSelectionMode());assertEquals(Set.of(pick),target.getSelected());
                Object targetGrid=ReflectionHelpers.getField(gallery.get(),"grid");
                assertTrue((boolean)ReflectionHelpers.getField(targetGrid,"selectOnLongPress"));
            }
            host.restart().start().resume();main.idle();
            assertTrue(preview.getSelected().isEmpty());assertFalse(preview.isSelectionMode());
        }
    }
    @Test public void managementSnapshotsAllMatchesWithoutEnteringSelection()throws Exception{
        for(int i=0;i<120;i++)add("frozen"+i+".jpg");
        var main=Shadows.shadowOf(Looper.getMainLooper());
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var screen=host.get();
            SearchSpec spec=new SearchSpec();spec.term="frozen";spec.fold=false;spec.ascending=true;
            screen.apply(spec);
            PagedGrid pager=ReflectionHelpers.getField(screen,"pager");
            pager.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);main.idle();
            assertEquals(120,pager.rawSearchCount());
            assertNull(pager.selectionToken);
            ReflectionHelpers.callInstanceMethod(screen,"manage",ReflectionHelpers.ClassParameter.from(long.class,0L));
            pager.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);main.idle();
            var intent=Shadows.shadowOf(screen).getNextStartedActivity();
            assertNotNull(intent);
            var frozen=LibraryQuery.parse(intent.getStringExtra("query"));
            assertFalse(frozen.rule.startsWith("live:"));
            assertEquals(pager.searchOrder(),frozen.ids(db));
            try(var gallery=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
                PagedGrid selection=ReflectionHelpers.getField(gallery.get(),"pager");
                selection.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);main.idle();
                MediaAdapter adapter=ReflectionHelpers.getField(gallery.get(),"adapter");
                assertFalse(gallery.get().isFinishing());
                assertFalse(adapter.isSelectionMode());
                assertEquals(120,selection.total);
                selection.toggleAll();
                assertEquals(120,adapter.getSelected().size());
            }
            add("frozen-new.jpg");
            assertEquals(120,frozen.ids(db).size());
            assertEquals(121,spec.query().ids(db).size());
        }
    }
    private void settle(java.util.concurrent.ExecutorService worker)throws Exception{
        worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private PagedGrid showPrefix(GlobalSearchActivity screen)throws Exception{
        db.getWritableDatabase().execSQL("WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<120)"
                +" INSERT INTO media(id,uri,name,date_modified,folder_key,relative_path,width,height,mime,rating)"
                +" SELECT n,'content://test/'||n,'p'||n||'.jpg',1700000000000+n,'Pictures','Pictures/',800,600,'image/jpeg',4 FROM seq");
        SearchSpec spec=new SearchSpec();spec.filters.put("rating","4");
        screen.apply(spec);
        PagedGrid pager=ReflectionHelpers.getField(screen,"pager");
        settle(pager.worker);
        assertFalse(pager.ready());
        assertNotNull(pager.firstSearchRevision);
        assertEquals(120,pager.adapter.getItem(0).id);
        assertTrue(pager.adapter.getCount()<=96);
        return pager;
    }

    private void press(PagedGrid pager,boolean select){
        ReflectionHelpers.callInstanceMethod(pager.grid,select?"dispatchLongClick":"dispatchClick",
                ReflectionHelpers.ClassParameter.from(int.class,0));
    }

    @Test public void prefixOnlyOpensOneReadOnlyPhotoAndNeverBuildsASelection()throws Exception{
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var screen=host.get();
            PagedGrid pager=showPrefix(screen);
            press(pager,false);
            settle(TaskUi.interactionWorker);
            var intent=Shadows.shadowOf(screen).getNextStartedActivity();
            assertNotNull(intent);
            assertTrue(intent.getBooleanExtra(ViewerActivity.SEARCH_PREVIEW,false));
            assertTrue(intent.getBooleanExtra("readOnlyReview",false));
            assertFalse(intent.hasExtra("selection"));assertFalse(intent.hasExtra("ids"));
            long id=intent.getLongExtra("selectedId",0);
            assertEquals(120,id);
            assertNull(pager.selectionToken);
            host.pause().stop();
            try(var viewer=Robolectric.buildActivity(ViewerActivity.class,intent).setup()){
                ViewerActivity photo=viewer.get();
                settle(ReflectionHelpers.getField(photo,"filesWorker"));
                assertTrue(photo.viewing(id));
                assertTrue(photo.readOnly());
                assertArrayEquals(new long[]{id},(long[])ReflectionHelpers.getField(photo,"ids"));
                photo.quickRating(1);
                assertEquals(4,db.getMedia(id).rating);
                db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{id});
                photo.onFilesChanged();
                settle(ReflectionHelpers.getField(photo,"filesWorker"));
                assertTrue(photo.isFinishing());
            }
        }
    }
    @Test public void prefixLongPressExpeditesFullScopeBeforeSelecting()throws Exception{
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var screen=host.get();
            PagedGrid pager=showPrefix(screen);
            press(pager,true);
            assertNull(Shadows.shadowOf(screen).getNextStartedActivity());
            settle(pager.worker);
            settle(pager.worker);
            var intent=Shadows.shadowOf(screen).getNextStartedActivity();
            assertNotNull(intent);
            assertEquals(120,intent.getLongExtra("searchPick",0));
            LibraryQuery q=LibraryQuery.parse(intent.getStringExtra("query"));
            assertEquals(120,q.ids(db).size());
            assertFalse(pager.adapter.isSelectionMode());
        }
    }
    @Test public void changedInputDropsPendingPrefixSelection()throws Exception{
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var screen=host.get();
            PagedGrid pager=showPrefix(screen);
            press(pager,true);
            ((EditText)ReflectionHelpers.getField(screen,"input")).setText("different");
            assertEquals(0L,(long)ReflectionHelpers.getField(screen,"pendingPick"));
            settle(pager.worker);
            assertNull(Shadows.shadowOf(screen).getNextStartedActivity());
            assertNull(pager.firstSearchRevision);
        }
    }
    @Test public void matchingRevisionCannotAuthorizeOtherResultsOrPendingHiddenItems(){
        long a=add("permitted.jpg"),b=add("excluded.jpg");
        SearchSpec s=new SearchSpec();s.term="permitted";
        String json=s.query().json(),revision=BrowseIndexCache.revision(db);
        assertTrue(ViewerActivity.canPreviewSearch(db,json,a,revision,signal));
        assertFalse(ViewerActivity.canPreviewSearch(db,json,b,revision,signal));
        db.getWritableDatabase().execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,"
                +"hidden_path,hidden_sidecar_path,volume_key,hidden_at,image_key)"
                +" VALUES(?,'uri','path','dir','file','hidden','xmp','primary',1,'key')",new Object[]{a});
        assertFalse(ViewerActivity.canPreviewSearch(db,json,a,BrowseIndexCache.revision(db),signal));
        assertFalse(ViewerActivity.canPreviewSearch(db,json,a,revision,signal));
    }
    @Test public void overviewDefersSmartWitnessesAndCancelsStaleRequests(){
        long id=add("witness.jpg");
        db.addTagToMedia(id,"matchTag","MANUAL",1);
        var rule=new SearchSpec();rule.term="witness";
        long album=rule.saveAlbum(db,"matchAlbum",signal);
        var s=new SearchSpec();s.term="match";
        var lookup=new SearchCandidates(db,s,signal,4);
        var initial=lookup.initialHints(s.fields);
        assertTrue(initial.stream().anyMatch(h->h.key().startsWith("tag:")));
        assertFalse(initial.stream().anyMatch(h->h.key().startsWith("album:")));
        assertTrue(lookup.hasSmartHints());
        assertEquals("album:"+album,lookup.checkedSmartHints().get(0).key());
        assertEquals("album:"+album,new SearchCandidates(db,s,signal,4).get(3,s.fields).get(0).key());
        signal.cancel();
        assertThrows(OperationCanceledException.class,lookup::checkedSmartHints);
    }
    @Test public void composingTextDoesNotStartSearch(){
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            EditText input=ReflectionHelpers.getField(host.get(),"input");
            var ime=new android.view.inputmethod.BaseInputConnection(input,true){
                @Override public android.text.Editable getEditable(){return input.getText();}
            };
            var main=Shadows.shadowOf(Looper.getMainLooper());
            ime.setComposingText("chu",1);main.idleFor(java.time.Duration.ofMillis(500));
            assertFalse((boolean)ReflectionHelpers.getField(host.get(),"dispatched"));
            ime.commitText("初",1);main.idleFor(java.time.Duration.ofMillis(200));
            assertTrue((boolean)ReflectionHelpers.getField(host.get(),"dispatched"));
        }
    }
    @Test public void twentyEditsOnlyDispatchLatest()throws Exception{
        long id=add("search19.jpg");
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var screen=host.get();
            EditText input=ReflectionHelpers.getField(screen,"input");
            PagedGrid pager=ReflectionHelpers.getField(screen,"pager");
            var main=Shadows.shadowOf(Looper.getMainLooper());
            for(int i=0;i<20;i++){
                input.setText("search"+i);
                main.idleFor(java.time.Duration.ofMillis(60));
                assertFalse((boolean)ReflectionHelpers.getField(screen,"dispatched"));
                assertFalse((boolean)ReflectionHelpers.getField(screen,"suggested"));
            }
            main.idleFor(java.time.Duration.ofMillis(125));
            pager.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);main.idle();
            assertEquals(List.of(id),pager.searchOrder());
            assertNull(pager.selectionToken);
            input.setText("");
            assertFalse((boolean)ReflectionHelpers.getField(screen,"ready"));
        }
    }
}
