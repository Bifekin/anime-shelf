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
        LibraryQuery q=new LibraryQuery();q.filter="excluded";try{SmartSource.convert(q);fail();}catch(IllegalArgumentException expected){}SmartRule malicious=new SmartRule();q.mode="smart";q.filter="all";malicious.conditions.add(new SmartRule.Condition("queryScope","eq",q.json()));assertEquals("0=1",malicious.toSql().where);
        q=new LibraryQuery();q.mode="tag";q.id=f.tag;long album=f.db.createAlbum("智能",null,true,SmartSource.convert(q).toJson()),target=f.db.createTag("合并目标");assertTrue(f.db.renameTag(f.tag,"重命名后的标签"));SmartRule result=SmartRule.fromJson(f.db.getAlbum(album).ruleJson);assertEquals(f.tag,SmartSource.parse(result.conditions.get(0).value).id);
    }

    private long media(String name,boolean offline){
        Models.MediaItem m=new Models.MediaItem();m.uri="content://smart-source/"+name;m.name=name;
        m.relativePath="Pictures/Scope/";long id=f.db.upsertMedia(m);
        if(offline)f.db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{id});
        return id;
    }

    private SmartRule.Condition scope(String filter){
        LibraryQuery query=new LibraryQuery();query.filter=filter;
        return new SmartRule.Condition("queryScope","eq",query.json());
    }

    @Test public void galleryScopesAgreeAcrossPreviewSavedAlbumAndPagedResults(){
        long archived=media("archived.jpg",false);f.db.softDelete(archived);
        long offline=media("offline.jpg",true);
        for(String filter:new String[]{"all","trash","pending","offline"}){
            SmartRule rule=new SmartRule();rule.conditions.add(scope(filter));
            LibraryQuery original=new LibraryQuery();original.filter=filter;
            List<Long> expected=original.ids(f.db);
            if("trash".equals(filter))assertEquals(Collections.singletonList(archived),expected);
            if("offline".equals(filter))assertEquals(Collections.singletonList(offline),expected);
            assertEquals(expected.size(),f.db.countSmartPublic(rule));
            assertEquals(new HashSet<>(expected),f.db.getMediaBySmart(rule,100).stream().map(m->m.id).collect(java.util.stream.Collectors.toSet()));
            long id=f.db.createAlbum(filter,null,true,rule.toJson());
            LibraryQuery album=new LibraryQuery();album.mode="smart";album.id=id;
            assertEquals(expected.size(),f.db.getAlbum(id).count);
            assertEquals(expected,album.ids(f.db));
            assertEquals(expected,album.page(f.db,0,100).stream().map(m->m.id).collect(java.util.stream.Collectors.toList()));
        }
    }

    @Test public void unrelatedOrBranchesDoNotAdmitTrashOrOffline(){
        long permitted=media("archived-selected.jpg",false), other=media("archived-other.jpg",false), offline=media("offline.jpg",true);
        f.db.softDelete(permitted);f.db.softDelete(other);f.db.setFavorite(other,true);f.db.setFavorite(offline,true);
        SmartRule rule=new SmartRule();rule.match="any";rule.conditions.add(new SmartRule.Condition("favorite","eq","1"));
        SmartRule.Group branch=new SmartRule.Group();branch.match="all";
        branch.conditions.add(scope("trash"));branch.conditions.add(new SmartRule.Condition("name","contains","selected"));rule.groups.add(branch);
        LibraryQuery query=new LibraryQuery();query.mode="smart";query.rule=rule.toJson();query.volume="primary";
        assertEquals(new HashSet<>(Arrays.asList(f.first,permitted)),new HashSet<>(query.ids(f.db)));
        assertTrue(query.contains(f.db,permitted));assertFalse(query.contains(f.db,other));
        assertEquals(2,query.page(f.db,0,10).size());
        branch.not=true;query.rule=rule.toJson();
        assertEquals(new HashSet<>(Arrays.asList(f.first,f.second)),new HashSet<>(query.ids(f.db)));
    }

    @Test public void savedSmartAlbumSourcePreservesTrashAndItsNameFilter(){
        long wanted=media("source-selected.jpg",false), other=media("source-other.jpg",false);
        f.db.softDelete(wanted);f.db.softDelete(other);
        SmartRule archive=new SmartRule();archive.conditions.add(scope("trash"));
        long sourceId=f.db.createAlbum("回收站来源",null,true,archive.toJson());
        LibraryQuery source=new LibraryQuery();source.mode="smart";source.id=sourceId;source.filename="selected";
        assertEquals(Collections.singletonList(wanted),source.ids(f.db));
        assertEquals(source.ids(f.db),converted(source).ids(f.db));
        f.db.getWritableDatabase().execSQL("UPDATE media SET deleted=0 WHERE id=?",new Object[]{wanted});
        assertTrue(converted(source).ids(f.db).isEmpty());
    }

    @Test public void smartTrashViewerAdvancesToAnotherArchivedItemOnRestore()throws Exception{
        long first=media("viewer-first.jpg",false),second=media("viewer-second.jpg",false);
        f.db.softDelete(first);f.db.softDelete(second);
        SmartRule rule=new SmartRule();rule.conditions.add(scope("trash"));
        LibraryQuery source=new LibraryQuery();source.mode="smart";source.rule=rule.toJson();
        Intent intent=new Intent(f.c,ViewerActivity.class).putExtra("query",source.json()).putExtra("selectedId",first)
                .putExtra("selection",SelectionStore.save(f.c,Arrays.asList(first,second)));
        try(ActivityController<ViewerActivity> host=Robolectric.buildActivity(ViewerActivity.class,intent).setup()){
            ViewerActivity viewer=host.get();
            java.util.concurrent.ExecutorService io=(java.util.concurrent.ExecutorService)f.field(viewer,"io");
            io.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertTrue(viewer.readOnly());assertEquals(first,((Models.MediaItem)f.field(viewer,"media")).id);
            f.db.getWritableDatabase().execSQL("UPDATE media SET deleted=0 WHERE id=?",new Object[]{first});
            viewer.onFilesChanged();
            ViewerRenderingTest.settleFileUpdates(viewer);
            assertEquals(second,((Models.MediaItem)f.field(viewer,"media")).id);
            assertTrue(viewer.readOnly());
        }
    }

    @Test public void saveShortcutAppearsOnlyInActualAlbumContents(){
        try(ActivityController<android.app.Activity> host=Robolectric.buildActivity(android.app.Activity.class).setup()){
            android.app.Activity activity=host.get();android.widget.Button anchor=new android.widget.Button(activity);activity.setContentView(anchor);
            for(String mode:new String[]{"filter","tag","tagGroup","folder","duplicate","album","smart"}){
                LibraryQuery query=new LibraryQuery();query.mode=mode;query.id=f.album;
                for(String filter:new String[]{"all","favorites","trash","pending","offline"}){
                    query.filter=filter;
                    android.widget.PopupMenu menu=MediaBrowseUi.menu(activity,anchor,query,()->{},()->{});
                    boolean album=Arrays.asList("album","smart").contains(mode);
                    assertEquals(mode+"/"+filter,album,menu.getMenu().findItem(6)!=null);menu.dismiss();
                }
            }
        }
    }
    @Test public void galleryScopeChooseMediaAndStorageInlineWithoutDiscardingSource()throws Exception{
        LibraryQuery original=new LibraryQuery();
        original.mode="folder";
        original.folder="primary|Pictures/Test";
        original.filter="images";
        original.filename="abc";
        try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            SmartAlbumActivity activity=host.get();
            activity.name.setCursorVisible(false);
            activity.openCondition(activity.editor,null,new SmartRule.Condition("queryScope","eq",original.json()));
            SettingsLayoutTest.settle();
            SmartAlbumActivity.ConditionForm form=activity.activeForm;
            assertEquals(android.view.View.GONE,form.choose.getVisibility());
            assertEquals("图库范围",form.field.getSelectedItem());
            assertNotNull(ActivitySmokeTest.text(form.scopeFields.root,"媒体范围"));
            assertNotNull(ActivitySmokeTest.text(form.scopeFields.root,"存储位置"));
            android.widget.Spinner media=(android.widget.Spinner)form.scopeFields.root.getChildAt(1);
            android.widget.Spinner storage=(android.widget.Spinner)form.scopeFields.root.getChildAt(3);
            assertEquals("图片",media.getSelectedItem());
            media.setSelection(1);
            storage.setSelection(1);
            assertTrue(activity.draft().conditions.isEmpty());
            activity.activeDialog.confirm.performClick();
            LibraryQuery updated=SmartSource.parse(activity.collect().conditions.get(0).value);
            assertEquals("trash",updated.filter);
            assertEquals("primary",updated.volume);
            assertEquals(original.folder,updated.folder);
            assertEquals(original.filename,updated.filename);
        }
    }
    @Test public void queryOpensEditableRuleWithoutSavingOrWritingMetadata(){
        LibraryQuery q=new LibraryQuery();q.filter="pending";q.filename="abc";int before=f.db.getAlbums().size();
        try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class,new Intent(f.c,SmartAlbumActivity.class).putExtra("sourceQuery",q.json())).setup()){
            SmartAlbumActivity a=host.get();assertEquals(q.ids(f.db),converted(q).ids(f.db));assertEquals("queryScope",a.collect().conditions.get(0).field);assertEquals(before,f.db.getAlbums().size());assertTrue(a.collect().describe().contains("待保存元数据"));
        }
    }
}
