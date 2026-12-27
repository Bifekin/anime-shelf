package com.animeshelf.app;

import android.os.CancellationSignal;
import java.util.*;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SearchPrefixTest {
    private final LibraryDatabaseTest fixture=new LibraryDatabaseTest();
    private final CancellationSignal stop=new CancellationSignal();
    private AppDatabase db;

    @Before public void start()throws Exception{
        fixture.setup();
        db=fixture.db;
        db.context().getSharedPreferences("search_history",0).edit().clear().commit();
    }
    @After public void close(){fixture.close();}

    private SearchSpec byName(int length){
        SearchSpec s=new SearchSpec();
        s.sort="name";s.grouping="day";s.ascending=true;s.fold=false;
        s.filters.put("extension","png");
        s.namePrefixChars=length;
        return s;
    }

    @Test public void missingAndOldLengthsKeepTheirMeaningAndDraftDoesNotChangeScope()throws Exception{
        SearchSpec s=byName(1);
        String before=s.json();
        assertFalse(new JSONObject(before).has("namePrefixChars"));
        assertEquals(1,SearchSpec.parse(before).namePrefixChars);
        assertEquals(1,QueryDefinition.ViewSpec.read(s.view().json()).namePrefixChars());
        String key=ShuffleSettings.key(s.query(),false);
        SearchDraft draft=new SearchDraft(s);
        for(int n=1;n<=8;n++){
            draft.spec.namePrefixChars=n;
            assertEquals(n==1,draft.same(s));
            var copy=SearchSpec.parse(draft.spec.json());
            assertEquals(n,copy.namePrefixChars);
            assertEquals(n,LibraryQuery.parse(copy.query().json()).namePrefixChars);
            assertEquals(n,QueryDefinition.ViewSpec.read(copy.view().json()).namePrefixChars());
            assertEquals(key,ShuffleSettings.key(copy.query(),false));
        }
        assertEquals(before,s.json());
        var old=new JSONObject(before).put("schema",1);
        assertEquals(1,SearchSpec.parse(old.toString()).namePrefixChars);
        assertEquals(4,SearchSpec.parse(old.put("namePrefixChars",4).toString()).namePrefixChars);
        assertEquals(8,SearchSpec.parse(old.put("namePrefixChars",99).toString()).namePrefixChars);
        assertEquals(1,SearchSpec.parse(old.put("namePrefixChars",-1).toString()).namePrefixChars);
    }

    @Test public void savedHistoryAndCombinedSmartAlbumKeepDisplayWithoutChangingMembership()throws Exception{
        long hit=fixture.media("summer-01.png").id;
        fixture.media("summer-02.png");
        db.setRating(hit,5);
        var s=byName(7);
        var tree=new SmartRule();
        tree.conditions.add(new SmartRule.Condition("rating","eq","5"));
        s.advanced=tree.toJson();
        var history=new SearchHistory(db.context());
        history.save(null,"夏日",s);
        s.namePrefixChars=8;
        history.record(s);
        var reopened=new SearchHistory(db.context());
        assertEquals(1,reopened.recent.size());
        assertEquals(8,SearchSpec.parse(reopened.recent.get(0).query()).namePrefixChars);
        assertEquals(7,SearchSpec.parse(reopened.saved.get(0).query()).namePrefixChars);
        long id=s.saveAlbum(db,"夏日",stop);
        var persisted=SmartRule.fromJson(AlbumRules.definition(db,id).ruleJson);
        assertNull(persisted.error);
        assertEquals(s.view(),persisted.view);
        var smart=new LibraryQuery();
        smart.mode="smart";smart.id=id;
        persisted.view.apply(smart);
        assertEquals(8,smart.namePrefixChars);
        assertEquals(List.of(hit),smart.ids(db));
        var edited=new SearchSpec();
        edited.replaceTree(persisted);
        assertEquals(s.view(),edited.view());
        assertEquals(List.of(hit),edited.query().ids(db));
        edited.namePrefixChars=5;
        assertEquals(5,SmartRule.fromJson(edited.rule(db,true).toJson()).view.namePrefixChars());
    }

    @Test public void oldSmartAlbumInheritsPrefixButNewOneCanExplicitlySaveOne()throws Exception{
        var view=byName(1).view().json();
        var target=new LibraryQuery();
        target.namePrefixChars=4;
        QueryDefinition.ViewSpec.read(view).apply(target);
        assertEquals(1,target.namePrefixChars);
        view.remove("namePrefixChars");
        target.namePrefixChars=4;
        var legacy=QueryDefinition.ViewSpec.read(view);
        legacy.apply(target);
        assertEquals(4,target.namePrefixChars);
        assertFalse(legacy.json().has("namePrefixChars"));
    }

    @Test public void smartAlbumReopensWithLocalPrefixUntilDisabledAndKeepsFlatRule()throws Exception{
        fixture.media("summer-1.png");fixture.media("summer-2.png");
        var spec=byName(2);
        long id=spec.saveAlbum(db,"局部前缀",stop);
        var scope=new LibraryQuery();scope.mode="smart";scope.id=id;
        var order=new MediaSort(db.context(),scope);
        order.setLocal(true);
        order.prefs.edit().putString(order.key("sort"),"name").putInt(order.key("namePrefixChars"),8)
                .putString(order.key("dateGrouping"),"day").commit();
        for(int n:new int[]{8,2}){
            var intent=new android.content.Intent(db.context(),GalleryActivity.class)
                    .putExtra("mode","smart").putExtra("id",id);
            try(var screen=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
                PagedGrid pager=ReflectionHelpers.getField(screen.get(),"pager");
                LibraryDatabaseTest.drain(pager);
                assertEquals(n,pager.query.namePrefixChars);
                assertFalse(pager.query.foldStacks);
            }
            order.setLocal(false);
        }
    }

    @Test public void groupSelectionMatchesDisplayedCountForFullwidthCase()throws Exception{
        fixture.media("1234567Ａ.png");fixture.media("1234567Ｂ.png");fixture.media("1234567ａ.png");
        LibraryQuery q=byName(8).query();
        var counts=MediaSections.counts(db,q);
        var rows=MediaSections.rows(q.page(db,0,10),2,q.grouping,q.sort,q.namePrefixChars,
                counts,TimeZone.getDefault());
        // Preserve SQLite's established filename order. Only ASCII folds under NOCASE.
        assertEquals(Map.of("1234567Ａ",1,"1234567Ｂ",1,"1234567ａ",1),counts);
        assertEquals(3,rows.stream().filter(row->row.header).map(row->row.label).distinct().count());
        assertEquals(counts.size(),rows.stream().filter(row->row.header).count());
        for(var group:counts.entrySet())
            assertEquals(group.getKey(),(int)group.getValue(),MediaSections.groupIds(db,q,group.getKey()).size());
    }

    @Test public void sqlCountsAndSelectedGroupsAgreeWithUnicodeHeadersAcrossAllLengths()throws Exception{
        long a=fixture.media("星🌙abcdeX-1.png").id;
        long b=fixture.media("星🌙abcdex-2.png").id;
        long c=fixture.media("星🌙abcdeY.png").id;
        fixture.media("星🌙abcdeX-3.jpg");
        String x="星🌙abcdex",y="星🌙abcdey";
        for(int n=1;n<=8;n++){
            LibraryQuery q=byName(n).query();
            String key=x.substring(0,x.offsetByCodePoints(0,n));
            var expected=n==8?Map.of(x,2,y,1):Map.of(key,3);
            assertEquals(expected,MediaSections.counts(db,q));
            assertEquals(n==8?Set.of(a,b):Set.of(a,b,c),new HashSet<>(MediaSections.groupIds(db,q,key)));
            var rows=MediaSections.rows(q.page(db,0,10),2,q.grouping,q.sort,q.namePrefixChars,
                    expected,TimeZone.getDefault());
            assertEquals(expected.size(),rows.stream().filter(row->row.header).count());
            for(var row:rows)if(row.header)assertEquals(expected.get(row.key).intValue(),row.end-row.start);
        }
        assertEquals("短",MediaSections.prefix("短",8));
        assertEquals(x,MediaSections.prefix(x+"suffix",100));
        var noGroup=byName(8).query();
        noGroup.grouping="none";
        assertTrue(noGroup.supportsKeyset());
        assertTrue(MediaSections.counts(db,noGroup).isEmpty());
        assertFalse(noGroup.order().contains("substr"));
    }

    @Test public void liveSearchAndBothSnapshotPathsCarryPrefixWithoutWritingGalleryDefaults()throws Exception{
        fixture.media("galleryA.png");fixture.media("galleryB.png");
        var prefs=db.context().getSharedPreferences("display",0);
        prefs.edit().putString("sort","name").putInt("namePrefixChars",6).commit();
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var screen=host.get();
            SearchSpec initial=ReflectionHelpers.getField(screen,"spec");
            assertEquals(6,initial.namePrefixChars);
            SearchSpec s=byName(8);
            screen.apply(s);
            PagedGrid pager=ReflectionHelpers.getField(screen,"pager");
            LibraryDatabaseTest.drain(pager);
            assertEquals(8,pager.query.namePrefixChars);
            assertEquals(2,pager.rawSearchCount());
            SearchEvidence details=new SearchEvidence(db,s,pager.searchRevision(),null,2);
            var match=details.open(new SearchEvidence.Row(null,null,"全部",2),stop);
            try{
                assertEquals(8,match.namePrefixChars);
                assertEquals(pager.searchOrder(),match.ids(db));
            }finally{
                details.release();
                GlobalSearch.discardSnapshot(db,match.rule);
            }
            ReflectionHelpers.callInstanceMethod(screen,"manage",ReflectionHelpers.ClassParameter.from(long.class,0L));
            LibraryDatabaseTest.drain(pager);
            var intent=Shadows.shadowOf(screen).getNextStartedActivity();
            assertNotNull(intent);
            var result=LibraryQuery.parse(intent.getStringExtra("query"));
            try{
                assertEquals(8,result.namePrefixChars);
                assertEquals(pager.searchOrder(),result.ids(db));
            }finally{GlobalSearch.discardSnapshot(db,result.rule);}
            assertEquals(6,prefs.getInt("namePrefixChars",0));
        }
    }
}
