package com.animeshelf.app;
import android.content.Intent;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SmartSourceTest {
    MediaBrowseTest f;
    @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
    LibraryQuery converted(LibraryQuery q){LibraryQuery out=new LibraryQuery();out.mode="smart";out.rule=SmartSource.convert(q).toJson();return out;}
    @Test public void allExistingVisibleScopesAndFiltersRetainExactMembership(){
        List<LibraryQuery> scopes=new ArrayList<>();LibraryQuery q=new LibraryQuery();scopes.add(q);q=new LibraryQuery();q.mode="album";q.id=f.album;scopes.add(q);q=new LibraryQuery();q.mode="tag";q.id=f.tag;scopes.add(q);q=new LibraryQuery();q.mode="folder";q.folder="primary|Pictures";q.descendants=true;scopes.add(q);q=new LibraryQuery();q.mode="folder";q.folder="primary|Pictures/Test";scopes.add(q);TagGroups groups=new TagGroups(f.db);long g=groups.create("作品");groups.add(g,f.tag);q=new LibraryQuery();q.mode="tagGroup";q.id=g;scopes.add(q);
        SearchNameFixture.put(f.c,f.tag,"character");for(LibraryQuery scope:scopes)for(String filter:new String[]{"all","favorites","videos","images","untagged","rated","pending","offline","large"}){scope.filter=filter;for(String name:new String[]{"","_100%","no match"}){scope.filename=name;assertEquals(new HashSet<>(scope.ids(f.db)),new HashSet<>(converted(scope).ids(f.db)));}}
        q=new LibraryQuery();q.text="character";assertEquals(new HashSet<>(q.ids(f.db)),new HashSet<>(converted(q).ids(f.db)));q.filename="%";assertEquals(q.ids(f.db),converted(q).ids(f.db));
    }
    @Test public void nestedBooleanRulesAndDynamicResultsSurviveConversion(){
        SmartRule rule=new SmartRule();SmartRule.Group any=new SmartRule.Group();any.conditions.add(new SmartRule.Condition("favorite","eq","1"));any.conditions.add(new SmartRule.Condition("rating","gte","4"));rule.groups.add(any);SmartRule.Group exclude=new SmartRule.Group();exclude.not=true;exclude.conditions.add(new SmartRule.Condition("name","contains","other"));rule.groups.add(exclude);LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=rule.toJson();q.filename="abc";LibraryQuery saved=converted(q);assertEquals(Collections.singletonList(f.first),saved.ids(f.db));f.db.setFavorite(f.first,false);f.db.setRating(f.first,0);assertTrue(saved.ids(f.db).isEmpty());f.db.setRating(f.first,5);assertEquals(Collections.singletonList(f.first),saved.ids(f.db));assertTrue(SmartRule.fromJson(saved.rule).describe().contains("文件名包含"));
    }
    @Test public void unsupportedOrRecursiveSourcesFailClosedAndTagRenameKeepsReferences()throws Exception{
        LibraryQuery q=new LibraryQuery();q.filter="trash";assertFalse(SmartSource.supported(q));try{SmartSource.convert(q);fail();}catch(IllegalArgumentException expected){}SmartRule malicious=new SmartRule();q.mode="smart";q.filter="all";malicious.conditions.add(new SmartRule.Condition("queryScope","eq",q.json()));assertEquals("0=1",malicious.toSql().where);
        q=new LibraryQuery();q.mode="tag";q.id=f.tag;long album=f.db.createAlbum("智能",null,true,SmartSource.convert(q).toJson()),target=f.db.createTag("合并目标");assertTrue(f.db.renameTag(f.tag,"重命名后的标签"));SmartRule result=SmartRule.fromJson(f.db.getAlbum(album).ruleJson);assertEquals(f.tag,SmartSource.parse(result.conditions.get(0).value).id);
    }
    @Test public void queryOpensEditableRuleWithoutSavingOrWritingMetadata(){
        LibraryQuery q=new LibraryQuery();q.filter="pending";q.filename="abc";int before=f.db.getAlbums().size();
        try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class,new Intent(f.c,SmartAlbumActivity.class).putExtra("sourceQuery",q.json())).setup()){
            SmartAlbumActivity a=host.get();assertEquals(q.ids(f.db),converted(q).ids(f.db));assertEquals("queryScope",a.collect().conditions.get(0).field);assertEquals(before,f.db.getAlbums().size());assertTrue(a.collect().describe().contains("待保存元数据"));
        }
    }
}
