package com.animeshelf.app;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class StackQueryTest {
    StackRepositoryTest fixture;
    AppDatabase db;
    StackRepository stacks;
    LibraryQuery browse;

    @Before public void prepare() throws Exception {
        fixture=new StackRepositoryTest();
        fixture.prepare();
        db=fixture.db;
        stacks=fixture.stacks;
        browse=new LibraryQuery();
        browse.foldStacks=true;
    }

    @Test public void sortedPagesFollowDisplayedRepresentativeAndRespectFilters() throws Exception {
        var earlier=fixture.image("a.jpg","A/",10,4,5,10);
        var later=fixture.image("z.png","A/",30,6,7,30);
        var other=fixture.image("m.png","A/",20,5,5,20);
        long group=stacks.group(List.of(earlier.id,later.id),null);
        assertEquals(List.of(other.id,earlier.id),browse.ids(db));
        stacks.covers(Map.of(group,later.id),browse);
        db.setRating(later.id,5);
        db.setRating(other.id,3);
        assertEquals(List.of(later.id,other.id),browse.ids(db));
        assertEquals(2,browse.count(db));
        List<Models.MediaItem> page=browse.pageAfter(db,null,1);
        assertEquals(later.id,page.get(0).id);
        assertEquals(2,page.get(0).stackVisibleCount);
        assertEquals(other.id,browse.pageAfter(db,browse.cursorFor(page.get(0)),1).get(0).id);
        browse.sort="name";
        assertEquals(List.of(other.id,later.id),browse.ids(db));
        browse.sort="path";
        browse.ascending=true;
        assertEquals(List.of(other.id,later.id),browse.ids(db));
        browse.sort="size";
        browse.ascending=false;
        assertEquals(List.of(later.id,other.id),browse.ids(db));
        browse.sort="rating";
        assertEquals(List.of(later.id,other.id),browse.ids(db));
        stacks.covers(Map.of(group,earlier.id),browse);
        assertEquals(List.of(other.id,earlier.id),browse.ids(db));
        stacks.covers(Map.of(group,later.id),browse);
        browse.mode="smart";
        SmartRule rule=new SmartRule();
        rule.conditions.add(new SmartRule.Condition("extension","eq","jpg"));
        browse.rule=rule.toJson();
        assertEquals(List.of(earlier.id),browse.ids(db));
        assertEquals(1,browse.page(db,0,10).get(0).stackVisibleCount);
    }

    @Test public void hiddenMemberDoesNotContributeBadgeOrExpansion() throws Exception {
        var publicImage=fixture.image("public.jpg","A/",10,4,5,10);
        var hiddenImage=fixture.image("hidden.png","A/",30,6,7,30);
        long group=stacks.group(List.of(publicImage.id,hiddenImage.id),null);
        db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{hiddenImage.id});
        assertEquals(List.of(publicImage.id),browse.ids(db));
        assertEquals(1,browse.page(db,0,10).get(0).stackVisibleCount);
        assertEquals(List.of(publicImage.id),stacks.expand(List.of(publicImage.id),List.of(group),browse));
        assertTrue(stacks.groups(List.of(group),browse).isEmpty());
    }

    @Test public void stackGridKeepsCoverFirstAndUsesCurrentVisibility() throws Exception {
        var a=fixture.image("a.jpg","A/",10,4,5,10);
        var b=fixture.image("b.png","A/",30,6,7,30);
        var c=fixture.image("c.jpg","A/",20,5,5,20);
        var outside=fixture.image("outside.jpg","A/",40,5,5,20);
        long group=stacks.group(List.of(a.id,b.id,c.id),null);
        LibraryQuery grid=new LibraryQuery();
        grid.mode="stack";grid.id=group;grid.foldStacks=true;grid.sort="stack";
        assertFalse(grid.canFoldStacks());
        assertEquals(List.of(a.id,c.id,b.id),grid.ids(db));
        grid.ascending=false;
        assertEquals(List.of(a.id,b.id,c.id),grid.ids(db));
        grid.ascending=null;
        assertFalse(grid.ids(db).contains(outside.id));
        assertTrue(grid.page(db,0,10).get(0).stackPrimary);
        assertFalse(grid.page(db,0,10).get(1).stackPrimary);
        stacks.covers(Map.of(group,c.id),grid);
        assertEquals(List.of(c.id,a.id,b.id),grid.ids(db));
        grid.sort="name";
        assertEquals(List.of(a.id,b.id,c.id),grid.ids(db));
        db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{c.id});
        assertEquals(List.of(a.id,b.id),grid.ids(db));
        grid.filter="hidden";
        assertEquals(List.of(c.id),grid.ids(db));
    }

    @Test public void sameScopeUsesEarliestVisibleMemberWithoutReplacingCover() throws Exception {
        var a=fixture.image("a.jpg","A/",10,4,5,10);
        var b=fixture.image("b.png","A/",30,6,7,30);
        var c=fixture.image("c.jpg","A/",20,5,5,20);
        long group=stacks.group(List.of(a.id,b.id,c.id),null);
        db.setRating(b.id,5);
        db.setRating(c.id,4);
        browse.filter="rated";
        assertEquals(List.of(c.id),browse.ids(db));
        assertEquals(a.id,stacks.groups(List.of(group),null).get(0).cover());
        var prefs=RuntimeEnvironment.getApplication().getSharedPreferences("display",0);
        prefs.edit().putString("stackSort:sort","name").putBoolean("stackSort:sortAscending",true).apply();
        assertEquals(List.of(b.id,c.id),stacks.expandedGroups(List.of(group),browse).get(group)
                .stream().map(m->m.id).collect(java.util.stream.Collectors.toList()));
    }

    @Test public void expandedRowsKeepScopeAndAllThumbnailStates() throws Exception {
        var cover=fixture.image("cover.jpg","Scope/",10,10,10,10);
        var tagged=fixture.image("tagged.jpg","Scope/",20,12,14,20);
        var plain=fixture.image("plain.jpg","Scope/",30,40,50,30);
        var offline=fixture.image("offline.jpg","Scope/",40,40,50,40);
        long group=stacks.group(List.of(cover.id,tagged.id,plain.id,offline.id),null);
        long albumId=db.createAlbum("Visible",null,false,null);
        db.addToAlbum(albumId,List.of(tagged.id,plain.id,offline.id));
        db.addTagToMedia(tagged.id,"Test","MANUAL",1);
        db.setFavorite(tagged.id,true);
        db.setRating(tagged.id,4);
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{offline.id});
        sql.execSQL("UPDATE media SET hash='sample',gps_present=1,metadata_done=1 WHERE id=?",new Object[]{tagged.id});
        sql.execSQL("UPDATE sidecar_jobs SET status='CONFLICT' WHERE media_id=?",new Object[]{tagged.id});
        if(BuildConfig.AUTO_TAG){
            AssistEngine engine=AssistEngine.HARUKA;
            sql.execSQL("INSERT INTO "+engine.table+"(media_id,model,uri,bytes,modified,width,height,scores)"
                    +" SELECT id,?,uri,size,date_modified,width,height,? FROM media WHERE id=?",
                    new Object[]{engine.id,AssistStore.pack(new byte[engine.outputs]),tagged.id});
        }

        LibraryQuery album=new LibraryQuery();
        album.mode="album";
        album.id=albumId;
        if(BuildConfig.AUTO_TAG){
            // Once media has a digest, neither missing nor mismatched evidence can light the model badge.
            assertFalse(stacks.expandedGroups(List.of(group),album).get(group).get(0).modelRead);
            String update="UPDATE "+AssistEngine.HARUKA.table+" SET digest=? WHERE media_id=?";
            sql.execSQL(update,new Object[]{"different",tagged.id});
            assertFalse(stacks.expandedGroups(List.of(group),album).get(group).get(0).modelRead);
            sql.execSQL(update,new Object[]{"sample",tagged.id});
        }
        var rows=stacks.expandedGroups(List.of(group),album).get(group);
        assertEquals(2,rows.size());
        assertEquals(tagged.id,rows.get(0).id);
        assertEquals(plain.id,rows.get(1).id);
        assertTrue(rows.get(0).hasTags);
        assertTrue(rows.get(0).metadataPending);
        assertEquals("CONFLICT",rows.get(0).metadataSaveState);
        assertEquals(BuildConfig.AUTO_TAG,rows.get(0).modelRead);
        assertFalse(rows.get(1).hasTags);
        assertFalse(rows.get(1).modelRead);
        for(var member:rows){
            var full=db.rawMedia("SELECT * FROM media WHERE id=?",new String[]{Long.toString(member.id)}).get(0);
            for(var field:Models.MediaItem.class.getFields())
                assertEquals(field.getName(),field.get(full),field.get(member));
        }

        LibraryQuery tag=new LibraryQuery();
        tag.mode="tag";
        tag.id=db.getTagsForMedia(tagged.id).get(0).id;
        assertTrue(stacks.expandedGroups(List.of(group),tag).isEmpty());
        db.addTagToMedia(plain.id,tag.id,"MANUAL",1);
        assertEquals(2,stacks.groups(List.of(group),tag).get(0).images().size());
        assertEquals(2,stacks.expandedGroups(List.of(group),tag).get(group).size());
        var snapshot=LibraryQuery.forMediaIds(db,List.of(cover.id,plain.id));
        assertEquals(java.util.Set.of(cover.id,plain.id),new java.util.HashSet<>(
                stacks.expand(List.of(),List.of(group),snapshot)));
        sql.execSQL("INSERT INTO stack_reconcile(stack_id) VALUES(?)",new Object[]{group});
        assertTrue(stacks.expandedGroups(List.of(group),album).isEmpty());
        assertTrue(stacks.groups(List.of(group),tag).isEmpty());
    }

    @Test public void batchedExpansionUsesSharedAndLocalOrdersAndFallsBackWithoutACustomList() throws Exception {
        var prefs=RuntimeEnvironment.getApplication().getSharedPreferences("display",0);
        java.util.List<Long> groups=new java.util.ArrayList<>();
        for(int i=0;i<4;i++){
            String folder="Order-"+i+"/";
            long first=fixture.image("z.jpg",folder,20,4,5,10).id;
            long second=fixture.image("a.png",folder,10,6,7,30).id;
            long third=fixture.image("m.png",folder,30,5,5,20).id;
            long id=stacks.group(List.of(first,second,third),null);
            groups.add(id);
            if(i==0||i==3){
                LibraryQuery custom=new LibraryQuery();
                custom.mode="stack";custom.id=id;
                CustomOrder.save(db,custom,List.of(first,third,second));
                assertEquals(CustomOrder.scope(custom),CustomOrder.stackScope(id));
            }
        }
        prefs.edit().putString("stackSort:sort","custom")
                .putBoolean("mediaSort:stack:"+groups.get(2)+":enabled",true)
                .putString("mediaSort:stack:"+groups.get(2)+":sort","name")
                .putBoolean("mediaSort:stack:"+groups.get(3)+":enabled",true)
                .putString("mediaSort:stack:"+groups.get(3)+":sort","custom").apply();
        assertEquals(java.util.Set.of(CustomOrder.stackScope(groups.get(0)),CustomOrder.stackScope(groups.get(3))),
                CustomOrder.existingScopes(db,groups.stream().map(CustomOrder::stackScope)
                        .collect(java.util.stream.Collectors.toList())));
        var ordered=stacks.expandedGroups(groups,browse);
        for(long id:groups){
            LibraryQuery stack=new LibraryQuery();
            stack.mode="stack";stack.id=id;
            DisplayOptions.applyMedia(fixture.context,stack);
            assertEquals(stack.ids(db),ordered.get(id).stream().map(m->m.id).collect(java.util.stream.Collectors.toList()));
        }
    }

    @Test public void stackSortUsesSharedDefaultsAndCanOverrideOneGroup(){
        var context=RuntimeEnvironment.getApplication();
        var prefs=context.getSharedPreferences("display",0);
        prefs.edit().clear().putString("sort","manual").apply();
        LibraryQuery first=new LibraryQuery();first.mode="stack";first.id=1;
        LibraryQuery second=LibraryQuery.parse(first.json());second.id=2;
        assertEquals("modified",new MediaSort(context,browse).sort());
        MediaSort order=new MediaSort(context,first);
        assertEquals("stack",order.sort());
        prefs.edit().putString(order.key("sort"),"size").apply();
        assertEquals("size",new MediaSort(context,second).sort());
        order.setLocal(true);
        assertEquals("size",order.sort());
        prefs.edit().putString(order.key("sort"),"name").apply();
        assertEquals("name",order.sort());
        assertEquals("size",new MediaSort(context,second).sort());
        order.setLocal(false);
        assertEquals("size",order.sort());
    }

    @Test public void foldedSmartAlbumCanBindHiddenSourceWithRepeatedParameters() throws Exception {
        var a=fixture.image("hidden-a.jpg","A/",10,4,5,10);
        var b=fixture.image("hidden-b.png","A/",30,6,7,30);
        long group=stacks.group(List.of(a.id,b.id),null);
        db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE stack_id=?",new Object[]{group});
        LibraryQuery hidden=new LibraryQuery();
        hidden.filter="hidden";
        hidden.volume="primary";
        hidden.filename="hidden";
        browse.mode="smart";
        browse.rule=SmartSource.convert(hidden).toJson();
        var toggle=com.animeshelf.app.hidden.HiddenPrefs.class.getDeclaredMethod("toggle");
        toggle.setAccessible(true);
        boolean wasVisible=com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp();
        if(!wasVisible)toggle.invoke(null);
        try{
            assertEquals(List.of(a.id),browse.ids(db));
            assertEquals(1,browse.count(db));
            assertEquals(2,browse.pageAfter(db,null,10).get(0).stackVisibleCount);
        }finally{
            if(!wasVisible)toggle.invoke(null);
        }
    }

    @Test public void flattenedParametersRetainLiteralsAndOccurrenceOrder(){
        SmartRule.Sql sql=SmartRule.flattenIndexedBindings("m.name='it''s ?2' OR m.id=?2 OR m.id=?1 OR m.name=?2",
                List.of("one","two"));
        assertEquals("m.name='it''s ?2' OR m.id=? OR m.id=? OR m.name=?",sql.where);
        assertEquals(List.of("two","one","two"),sql.args);
    }

    @Test public void countersTrackMixedAddRemoveAndAllSelection() {
        StackSelection selection=new StackSelection();
        selection.use(Map.of(10L,new StackSelection.Card(6,4),20L,new StackSelection.Card(8,2)));
        selection.addAll(List.of(10L,11L,20L));
        assertEquals(3,selection.size());
        assertEquals(2,selection.stacks());
        assertEquals(7,selection.expandedSize());
        selection.removeIf(id->id==10L);
        assertEquals(1,selection.stacks());
        assertEquals(3,selection.expandedSize());
        selection.clear();
        assertEquals(0,selection.expandedSize());
    }
}
