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
        assertEquals(List.of(b.id,a.id,c.id),grid.ids(db));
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
