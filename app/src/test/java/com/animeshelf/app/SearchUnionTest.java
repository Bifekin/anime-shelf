package com.animeshelf.app;

import static org.junit.Assert.*;
import static com.animeshelf.app.GlobalSearch.Category.*;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import java.util.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class SearchUnionTest {
    private AppDatabase db;
    private final CancellationSignal signal=new CancellationSignal();
    @Before public void prepare()throws Exception{
        new ActivitySmokeTest().setup();
        db=AppDatabase.get(RuntimeEnvironment.getApplication());
    }
    private long photo(String volume,String folder,String name){
        var m=new Models.MediaItem();
        m.uri="content://test/"+volume+"/"+folder+"/"+name;
        m.name=name;m.volume=volume;m.relativePath=folder+"/";m.width=640;m.height=720;
        m.mime="image/png";m.dateModified=1700000000000L;
        return db.upsertMedia(m);
    }
    private static SearchSpec query(String term,GlobalSearch.Category... fields){
        var q=new SearchSpec();q.fields.clear();Collections.addAll(q.fields,fields);q.term=term;return q;
    }
    private List<SearchCandidates.Hit> suggestions(SearchSpec s,int tab){
        return new SearchCandidates(db,s,signal,80).get(tab,s.fields);
    }
    @Test public void onlyTheChosenParentOpensAndSavesWithDescendants(){
        long a=photo("primary","画师甲/A","1.jpg");
        photo("primary","画师甲-旧","2.jpg");photo("sd1","画师甲/A","3.jpg");
        long b=photo("primary","选中","4.jpg");
        photo("primary","选中/子图","5.jpg");
        var q=query("画师甲",PATHS);
        var parent=suggestions(q,4).stream().filter(h->h.gallery().folder.equals("primary|画师甲")).findFirst().orElseThrow();
        assertEquals(List.of(a),parent.gallery().ids(db));
        assertTrue(parent.label().contains("含子目录"));
        q.filters.put("folder:primary|选中","选中");
        assertTrue(suggestions(q,4).stream().anyMatch(h->h.key().equals(parent.key())));
        q.filters.put(parent.key(),parent.label());q.term="";
        assertEquals(Set.of(a,b),Set.copyOf(SearchSpec.parse(q.json()).raw(db,signal)));
        long saved=q.saveAlbum(db,"混合目录",signal);
        var smart=new LibraryQuery();smart.mode="smart";smart.id=saved;
        assertEquals(Set.of(a,b),Set.copyOf(smart.ids(db)));
        var direct=query("选中",PATHS);
        assertEquals(List.of(b),suggestions(direct,4).stream()
                .filter(h->h.gallery().folder.equals("primary|选中")).findFirst().orElseThrow().gallery().ids(db));
    }

    @Test public void unionSuggestionsRelaxExactlyOneDimension(){
        long a=photo("primary","A","a.jpg"),b=photo("primary","B","b.jpg");
        long other=photo("primary","C","c.jpg"),hidden=photo("primary","D","d.jpg");
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE media SET rating=5 WHERE id<>"+other);
        sql.execSQL("UPDATE media SET hidden=1 WHERE id="+hidden);
        long albumA=db.createAlbum("入选",null,false,null),albumB=db.createAlbum("追加 1",null,false,null);
        db.addToAlbum(albumA,List.of(a));db.addToAlbum(albumB,List.of(b));
        db.addToAlbum(db.createAlbum("追加 2",null,false,null),List.of(other));
        db.addToAlbum(db.createAlbum("追加 3",null,false,null),List.of(hidden));
        var s=query("追加",ALBUMS);s.filters.put("rating","5");s.filters.put("album:"+albumA,"入选");
        assertEquals(List.of("album:"+albumB),suggestions(s,3).stream().map(SearchCandidates.Hit::key).toList());
        s.term="";s.filters.put("album:"+albumB,"追加 1");
        assertEquals(Set.of(a,b),Set.copyOf(s.raw(db,signal)));
        long t1=db.createTag("蓝色"),t2=db.createTag("另一个");
        db.addTagToMedia(a,t1,"MANUAL",1);db.addTagToMedia(b,t2,"MANUAL",1);
        var tags=query("另一个",TAGS);tags.filters.put("tag:"+t1,"蓝色");
        assertTrue(suggestions(tags,2).isEmpty());
        tags.filters.put("any","1");
        assertEquals(List.of("tag:"+t2),suggestions(tags,2).stream().map(SearchCandidates.Hit::key).toList());
        tags.filters.put("album:"+albumA,"入选");assertTrue(suggestions(tags,2).isEmpty());
        tags.filters.remove("album:"+albumA);tags.filters.put("tag:"+t2,"另一个");tags.term="";
        assertEquals(Set.of(a,b),Set.copyOf(tags.raw(db,signal)));
    }

    @Test public void extendingAlbumAndOriginUnionsKeepsTheEntryScopeAndExclusions(){
        long a=photo("primary","A","a.png"),b=photo("primary","B","b.png");
        long blocked=photo("primary","C","c.png"),outside=photo("primary","D","d.png");
        long root=db.createAlbum("入口",null,false,null);
        db.addToAlbum(root,List.of(a,b,blocked));
        long initial=db.createAlbum("初选",null,false,null),target=db.createAlbum("追加甲",null,false,null);
        db.addToAlbum(initial,List.of(a));
        db.addToAlbum(target,List.of(b,outside));
        db.addToAlbum(db.createAlbum("追加乙",null,false,null),List.of(blocked));
        db.addToAlbum(db.createAlbum("追加丙",null,false,null),List.of(outside));
        var origins=new OriginStore(db);
        origins.manual(origins.config(),List.of(origins.get(a)),"x");
        origins.manual(origins.config(),List.of(origins.get(b),origins.get(outside)),"pixiv");
        origins.manual(origins.config(),List.of(origins.get(blocked)),"fantia");
        long excluded=db.createTag("排除");
        db.addTagToMedia(blocked,excluded,"MANUAL",1);
        var scope=new SmartRule();
        scope.conditions.add(new SmartRule.Condition("albumRef","eq",Long.toString(root)));
        var s=query("追加",ALBUMS);s.advanced=scope.toJson();
        s.filters.put("exclude:"+excluded,"排除");
        s.filters.put("album:"+initial,"初选");
        assertEquals(List.of("album:"+target),suggestions(s,3).stream().map(SearchCandidates.Hit::key).toList());
        s.filters.put("album:"+target,"追加甲");
        s.fields.clear();s.fields.add(STATUS);
        s.term="pixiv";s.filters.put("origin:x","X");
        assertEquals(List.of("origin:pixiv"),suggestions(s,5).stream().map(SearchCandidates.Hit::key).toList());
        s.term="fantia";assertTrue(suggestions(s,5).isEmpty());
        s.term="";s.filters.put("origin:pixiv","Pixiv");
        assertEquals(Set.of(a,b),Set.copyOf(SearchSpec.parse(s.json()).raw(db,signal)));
    }

    @Test public void deadSmartResultsCannotConsumeTheWholePage(){
        long a=photo("primary","A","target.jpg");
        var sql=db.getWritableDatabase();
        sql.execSQL("WITH RECURSIVE seq(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM seq WHERE i<84)"
                +" INSERT INTO albums(name,is_smart,rule_json) SELECT printf('画集%03d',i),1,'{}' FROM seq");
        long album=query("target",FILES).saveAlbum(db,"画集999",signal);
        var s=query("画集",SMART_ALBUMS);
        var overview=new SearchCandidates(db,s,signal,4);
        assertTrue(overview.initialHints(s.fields).isEmpty());assertTrue(overview.hasSmartHints());
        assertEquals(List.of("album:"+album),overview.checkedSmartHints().stream().map(SearchCandidates.Hit::key).toList());
        assertEquals(1,suggestions(s,3).size());
        assertEquals(List.of(a),suggestions(s,3).get(0).gallery().ids(db));
        signal.cancel();
        assertThrows(OperationCanceledException.class,overview::checkedSmartHints);
    }

    @Test public void standaloneEntitiesAreHintsUntilTheUserChoosesOne(){
        long a=photo("primary","A","画师.png"),b=photo("primary","A","b.png");
        long tag=db.createTag("作品");
        db.addTagToMedia(b,tag,"MANUAL",1);
        var groups=new TagGroups(db);long group=groups.create("画师");groups.add(group,tag);
        long album=db.createAlbum("画师",null,false,null);db.addToAlbum(album,List.of(b));
        query("b.png",FILES).saveAlbum(db,"画师参考",signal);
        for(var field:List.of(GROUPS,ALBUMS,SMART_ALBUMS)){
            var s=query("画师",field);
            assertTrue(s.raw(db,signal).isEmpty());assertTrue(s.query().ids(db).isEmpty());
            assertEquals(SearchSpec.PICK_FIRST,assertThrows(IllegalArgumentException.class,
                    ()->s.saveAlbum(db,"未选择",signal)).getMessage());
            var hits=suggestions(s,5);assertEquals(field.name(),1,hits.size());
            var hint=hits.get(0);
            s.fields.add(FILES);
            assertEquals(List.of(a),s.raw(db,signal));
            s.term="";s.filters.put(hint.key(),hint.label());
            assertEquals(List.of(b),s.raw(db,signal));
        }
        assertFalse(query("",GROUPS).active());
    }

    @Test public void entityScopesKeepParentMediaAndDoNotReviveInaccessibleCandidates(){
        long first=photo("primary","A","p.png"),second=photo("primary","B","p.png");
        long a=db.createAlbum("作用域",null,false,null),b=db.createAlbum("作用域二",null,false,null);
        db.addToAlbum(a,List.of(first));db.addToAlbum(b,List.of(second));
        var s=query("作用域",ALBUMS);s.filters.put("folder:primary|B","B");
        assertEquals(List.of("album:"+b),suggestions(s,5).stream().map(SearchCandidates.Hit::key).toList());
        var dbw=db.getWritableDatabase();
        dbw.execSQL("UPDATE media SET hidden=1 WHERE id="+second);
        assertThrows(IllegalArgumentException.class,()->suggestions(s,5)); // The entire folder is hidden.
        photo("primary","B","still-visible.png");
        assertTrue(suggestions(s,5).isEmpty()); // Visible folder, hidden album witness.
        s.filters.remove("folder:primary|B");
        s.filters.put("tagGroup:89999","不存在");
        assertThrows(IllegalArgumentException.class,()->suggestions(s,5));
        signal.cancel();
        assertThrows(OperationCanceledException.class,()->suggestions(s,5));
    }

    @Test public void shortUnicodeAndLiteralWildcardsDoNotUseAnImpossibleTrigram(){
        long id=photo("primary","A","𠮷野🌸图🌸🌸_123456789%P0.png");
        photo("primary","A","aaa123456789_P0.png");
        GlobalSearch.syncBigrams(db);
        for(String word:List.of("𠮷野","🌸图","🌸🌸","🌸","_123456789%p0")){
            if(word.codePointCount(0,word.length())<3)assertNull(GlobalSearch.ftsTrigramQuery(word));
            assertEquals(word,List.of(id),query(word,FILES).raw(db,signal));
            var folder=new LibraryQuery();folder.filename=word;
            assertEquals(word,List.of(id),folder.ids(db));
        }
        assertNull(GlobalSearch.ftsTrigramQuery("_p0.jpg"));
        assertNull(GlobalSearch.ftsTrigramQuery("202612_p0"));
        assertNull(GlobalSearch.ftsTrigramQuery("120000123_p0\""));
        assertEquals("\"120000123\"",GlobalSearch.ftsTrigramQuery("title_120000123_p3"));
        assertEquals("\"120000123\"",GlobalSearch.ftsTrigramQuery("120000123%p3"));
        long first=photo("primary","A","120000123_p3.jpg");
        long second=photo("primary","B","120000123_P3.jpg");
        long percent=photo("primary","B","120000123%p3.jpg");
        photo("primary","A","120000123xp3.jpg");
        assertEquals(Set.of(first,second),Set.copyOf(query("120000123_p3",FILES).raw(db,signal)));
        assertEquals(List.of(percent),query("120000123%p3",FILES).raw(db,signal));
    }
}
