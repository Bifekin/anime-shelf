package com.animeshelf.app;

import android.os.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class QueryDefinitionTest {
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
    private LibraryQuery album(long id){
        LibraryQuery q=new LibraryQuery();q.mode="smart";q.id=id;return q;
    }
    @Test public void formalMembersAndStackCoverFollowChanges()throws Exception{
        long a=add("海风.jpg"),b=add("海风2.jpg"),c=add("海风3.jpg");
        long x=db.createTag("蓝色"),y=db.createTag("天空");
        db.addTagToMedia(a,x,"MANUAL",1);db.addTagToMedia(b,y,"MANUAL",1);
        var groups=new TagGroups(db);
        long group=groups.saveDefinition(0,"海风",List.of(x),5,5);
        var stacks=new StackRepository(db);
        long stack=stacks.group(List.of(a,b,c),new LibraryQuery());
        stacks.covers(Map.of(stack,c),new LibraryQuery());
        SearchSpec spec=new SearchSpec();spec.term="海风";spec.sort="size";spec.fold=false;
        spec.filters.put("tagGroup:"+group,"海风");spec.filters.put("stack","stacked");
        long id=spec.saveAlbum(db,"海风",signal);
        SmartRule tree=SmartRule.fromJson(AlbumRules.definition(db,id).ruleJson);
        assertEquals(spec.view(),tree.view);assertEquals(List.of(a),album(id).ids(db));
        SearchSpec clone=new SearchSpec();clone.replaceTree(tree);
        assertEquals(spec.query().ids(db),clone.query().ids(db));
        spec.filters.put("tag:"+y,"天空");assertTrue(spec.query().ids(db).isEmpty());
        spec.filters.remove("tag:"+y);
        spec.filters.put("stack","cover");assertTrue(spec.query().ids(db).isEmpty());
        groups.saveDefinition(group,"重命名",List.of(y),5,5);
        assertEquals(List.of(b),album(id).ids(db));
        assertEquals(List.of(b),clone.query().stackPage(stack).ids(db));
        assertEquals(1,db.getAlbum(id).count);
        stacks.dissolve(List.of(stack));assertTrue(album(id).ids(db).isEmpty());
        assertEquals(0,db.getAlbum(id).count);
    }
    @Test public void stackRevisionInvalidatesOnlyDependentCounts()throws Exception{
        long a=add("first.jpg"),b=add("second.jpg");
        SearchSpec spec=new SearchSpec();spec.filters.put("stack","stacked");
        long id=spec.saveAlbum(db,"已堆叠",signal);
        assertEquals(0,db.getAlbum(id).count);
        StackRepository stacks=new StackRepository(db);
        long stack=stacks.group(List.of(a,b),new LibraryQuery());
        assertEquals(2,db.getAlbum(id).count);
        stacks.dissolve(List.of(stack));assertEquals(0,db.getAlbum(id).count);
    }
    @Test public void missingExcludedTagAndCyclesFailClosed(){
        add("普通.jpg");long tag=db.createTag("禁止");
        SmartRule r=new SmartRule();
        r.conditions.add(new SmartRule.Condition("tag","noTags",SmartTagRules.value(List.of(tag))));
        long id=QueryDefinition.save(db,r,"排除",null,0,null,signal);
        assertFalse(album(id).ids(db).isEmpty());
        SmartRule nested=new SmartRule();
        nested.conditions.add(new SmartRule.Condition("albumRef","eq",""+id));
        long next=QueryDefinition.save(db,nested,"引用",null,0,null,signal);
        String before=AlbumRules.definition(db,id).ruleJson;
        nested.conditions.get(0).value=""+next;
        assertThrows(IllegalArgumentException.class,()->QueryDefinition.save(db,nested,"排除",null,id,before,signal));
        db.deleteTag(tag);
        assertTrue(album(id).ids(db).isEmpty());assertTrue(album(next).ids(db).isEmpty());
        assertFalse(AlbumRules.compile(db,id,null).valid);
        assertEquals(before,AlbumRules.definition(db,id).ruleJson);
    }
    @Test public void pendingAndOfflineHaveDifferentScopes(){
        long a=add("今日.jpg"),b=add("今日2.jpg");
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE media SET offline=1 WHERE id="+b);
        sql.execSQL("INSERT OR REPLACE INTO sidecar_jobs(media_id,status) VALUES("+a+",'PENDING')");
        SearchSpec s=new SearchSpec();s.term="今日";s.filters.put("pending","1");
        long id=s.saveAlbum(db,"今日",signal);
        assertEquals(List.of(a),album(id).ids(db));assertEquals(1,db.getAlbum(id).count);
        sql.execSQL("UPDATE sidecar_jobs SET status='SAVED'");
        assertEquals(0,db.getAlbum(id).count);s.filters.clear();
        assertEquals(List.of(a),s.query().ids(db));s.legacy=true;
        assertEquals(2,s.query().ids(db).size());
        assertThrows(IllegalArgumentException.class,()->s.saveAlbum(db,"错误",signal));
    }
    @Test public void migrationIsIdempotentAndNeverInjectsNames()throws Exception{
        var prefs=db.context().getSharedPreferences("search_history",0);
        SearchSpec s=new SearchSpec();s.term="星空";
        var old=new org.json.JSONObject(s.json());old.remove("schema");old.remove("advanced");old.remove("parent");
        var data=new org.json.JSONArray().put(new org.json.JSONObject().put("name","星空").put("query",old.toString()).put("pin",true))
                .put(1).put(new org.json.JSONObject().put("name","旧").put("query",old.toString()));
        prefs.edit().clear().putString("saved",data.toString()).commit();
        var rows=new SearchHistory(db.context()).saved;
        assertEquals(3,rows.size());assertTrue(rows.get(0).pinned());
        assertTrue(SearchSpec.parse(rows.get(0).query()).legacy);
        assertEquals(rows,new SearchHistory(db.context()).saved);
        assertEquals(data.toString(),prefs.getString("saved_v1_original",""));
        assertTrue(SearchSpec.parse(rows.get(2).query()).query().ids(db).isEmpty());
        assertTrue(AlbumRules.definitions(db).isEmpty());
        prefs.edit().clear().commit();
    }
    @Test public void calendarSpansDstWhereRollingWindowIsExact(){
        var now=java.time.ZonedDateTime.parse("2026-03-08T15:00-04:00[America/New_York]");
        SmartRule rule=new SmartRule();
        var condition=new SmartRule.Condition("dateModified","calendarDays","1");
        rule.conditions.add(condition);
        var args=QueryDefinition.compile(rule,now).args;
        assertEquals(23*3600000L,Long.parseLong(args.get(1))-Long.parseLong(args.get(0)));
        condition.op="rollingDays";args=QueryDefinition.compile(rule,now).args;
        assertEquals(24*3600000L,Long.parseLong(args.get(1))-Long.parseLong(args.get(0)));
        assertTrue(SmartRule.fromJson(rule.toJson().replace("unified-v1","future")).error!=null);
    }
    @Test public void formRoundTripKeepsBoundaryAndDisplay(){
        var rule=new SmartRule();
        var group=new SmartRule.Group();group.libraryScoped=true;group.not=true;
        group.conditions.add(new SmartRule.Condition("pending","eq","1"));
        rule.groups.add(group);rule.view=new QueryDefinition.ViewSpec("size","none",true,false);
        var intent=new android.content.Intent(db.context(),SmartAlbumActivity.class).putExtra("editTree",rule.toJson());
        try(var host=Robolectric.buildActivity(SmartAlbumActivity.class,intent).setup()){
            SmartAlbumActivity a=host.get();a.name.setCursorVisible(false);
            assertEquals(rule.toJson(),a.draft().toJson());
            a.save();assertTrue(a.isFinishing());
            String result=Shadows.shadowOf(a).getResultIntent().getStringExtra("tree");
            assertEquals(rule.toJson(),result);
            assertTrue(AlbumRules.definitions(db).isEmpty());
        }
    }
    @Test public void pinnedLegacyCrossRecordCannotCreateAlbum()throws Exception{
        String name="星空";
        long image=add("five.jpg");db.getWritableDatabase().execSQL("UPDATE media SET rating=5 WHERE id="+image);
        SearchSpec a=new SearchSpec();a.filters.put("rating","5");a.legacy=true;
        SearchSpec b=new SearchSpec();b.term=name;b.legacy=true;
        var rows=new org.json.JSONArray()
            .put(new org.json.JSONObject().put("name",name).put("query",a.json()).put("pin",true))
            .put(new org.json.JSONObject().put("name","动态").put("query",b.json()));
        var prefs=db.context().getSharedPreferences("search_history",0);
        prefs.edit().clear().putString("saved",rows.toString()).commit();
        assertTrue(b.query().ids(db).isEmpty());
        SearchHistory h=new SearchHistory(db.context());
        var migrated=SearchSpec.parse(h.saved.get(0).query());
        assertFalse(migrated.legacy);assertEquals(List.of(image),migrated.query().ids(db));
        assertTrue(h.saved.get(0).pinned());
        var compatible=SearchSpec.parse(h.saved.get(1).query());
        assertTrue(compatible.legacy);assertTrue(compatible.query().ids(db).isEmpty());
        migrated.saveAlbum(db,name,signal);
        assertEquals(List.of(image),compatible.query().ids(db));
        prefs.edit().clear().commit();
    }
    @Test public void archiveRemapsGroupAndView()throws Exception{
        long tag=db.createTag("ABC");var groups=new TagGroups(db);
        long old=groups.saveDefinition(0,"画风",List.of(tag),0,0);
        SearchSpec spec=new SearchSpec();spec.filters.put("tagGroup:"+old,"画风");
        spec.sort="size";spec.ascending=true;spec.saveAlbum(db,"落日",signal);
        var file=java.io.File.createTempFile("group-",".json",db.context().getCacheDir());
        AlbumArchive.export(db.context(),android.net.Uri.fromFile(file));groups.delete(old);
        long next=groups.saveDefinition(0,"画风",List.of(tag),0,0);
        assertNotEquals(old,next);
        var archive=AlbumArchive.inspect(db.context(),android.net.Uri.fromFile(file));
        var restored=AlbumArchive.restore(db.context(),archive.path,null);
        var copy=db.getChildAlbums(restored.container).stream().filter(x->"落日".equals(x.name)).findFirst().get();
        SmartRule rule=SmartRule.fromJson(copy.ruleJson);
        assertEquals(spec.view(),rule.view);
        assertEquals("tagGroup",rule.conditions.get(0).field);
        assertEquals(""+next,rule.conditions.get(0).value);
    }
    @Test public void searchWithinAlbumCannotBroadenThroughAnotherAlbum(){
        long a=add("1.jpg"),b=add("2.jpg");
        long first=db.createAlbum("来源",null,false,""),second=db.createAlbum("另一册",null,false,"");
        db.addToAlbum(first,List.of(a));db.addToAlbum(second,List.of(b));
        var intent=new android.content.Intent(db.context(),GlobalSearchActivity.class)
                .putExtra("within",first).putExtra("albumName","来源");
        try(var screen=Robolectric.buildActivity(GlobalSearchActivity.class,intent).setup()){
            SearchSpec spec=org.robolectric.util.ReflectionHelpers.getField(screen.get(),"spec");
            SearchSpec copy=SearchSpec.parse(spec.json());
            assertEquals(List.of(a),copy.query().ids(db));
            copy.filters.put("album:"+second,"另一册");
            assertTrue(copy.query().ids(db).isEmpty());
            SearchDraft draft=new SearchDraft(copy);draft.reset();
            assertEquals(List.of(a),draft.spec.query().ids(db));
        }
    }
    @Test public void sameDayRollingDeadlineExpiresIndependentlyOfLibraryRevision(){
        long id=add("clock.jpg");
        var sql=db.getWritableDatabase();long now=System.currentTimeMillis();
        sql.execSQL("UPDATE media SET date_modified=? WHERE id=?",new Object[]{now-3600000L,id});
        SmartRule tree=new SmartRule();tree.conditions.add(new SmartRule.Condition("dateModified","rollingDays","1"));
        long album=QueryDefinition.save(db,tree,"滚动窗口",null,0,null,signal);
        assertEquals(1,db.getAlbum(album).count);assertFalse(db.getAlbumDefinitions(true).get(0).statsStale);
        String hash=android.database.DatabaseUtils.stringForQuery(sql,"SELECT rule_hash FROM album_stats_cache WHERE album_id="+album,null);
        assertTrue(hash.contains("|window="));
        String[] parts=hash.substring(hash.indexOf("|window=")+8).split(",");
        long midnight=java.time.LocalDate.now().plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        assertEquals(Math.min(midnight,now+23*3600000L+1),Long.parseLong(parts[2]));
        sql.execSQL("UPDATE album_stats_cache SET rule_hash=? WHERE album_id=?",
                new Object[]{hash.substring(0,hash.indexOf("|window="))+"|window="+parts[0]+",1,2",album});
        assertTrue(db.getAlbumDefinitions(true).get(0).statsStale);
    }
    static void awaitRows(android.widget.ListView list)throws Exception{
        var main=Shadows.shadowOf(Looper.getMainLooper());
        main.idleFor(java.time.Duration.ofMillis(200));
        for(int i=0;i<300&&!list.isEnabled();i++){
            TaskUi.interactionWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            main.idle();
        }
        assertTrue(list.isEnabled());
    }
    @Test public void threeThousandTagsFilterAliasesAndKeepHiddenSelections()throws Exception{checkTags(3000);}
    @Test public void tenThousandTagsFilterAliasesAndKeepHiddenSelections()throws Exception{checkTags(10000);}
    private void checkTags(int count)throws Exception{
        long a=db.createTag("角色甲"),b=db.createTag("角色乙");
        db.renameTag(a,"新名字");
        var sql=db.getWritableDatabase();
        sql.execSQL("WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM n WHERE x<"+(count-2)+")"
                +" INSERT INTO tags(name) SELECT '绘画-'||x FROM n");
        new TagGroups(db).saveDefinition(0,"仅甲",List.of(a),5,5);
        try(var host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            var screen=host.get();screen.name.clearFocus();
            java.util.concurrent.atomic.AtomicReference<RulePage> ref=new java.util.concurrent.atomic.AtomicReference<>();
            Set<Long> result=new HashSet<>();
            QueryTagPicker.show(screen,db,SmartTagRules.value(List.of(b)),"anyTags",()->true,
                    (mode,names)->{assertEquals("anyTags",mode);result.addAll(names.keySet());},dialog->ref.set((RulePage)dialog));
            for(int i=0;i<1000&&ref.get()==null;i++){
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                Thread.sleep(10);
            }
            RulePage page=ref.get();assertNotNull(page);
            var list=(android.widget.ListView)page.root.getChildAt(2);
            var header=(android.widget.LinearLayout)page.root.getChildAt(1);
            awaitRows(list);assertEquals(count,list.getCount());assertTrue(list.getChildCount()<100);
            var search=(android.widget.EditText)header.getChildAt(0);
            search.setText("绘画");search.setText("角色甲");awaitRows(list);
            assertEquals(1,list.getCount());list.performItemClick(null,0,0);
            ((android.widget.Spinner)((android.widget.LinearLayout)header.getChildAt(2)).getChildAt(0)).setSelection(3);
            awaitRows(list);
            assertEquals(1,list.getCount());assertTrue(list.isItemChecked(0));
            page.confirm.performClick();assertEquals(Set.of(a,b),result);
        }
    }
    @Test public void missingModelCapabilityIsExplicit(){
        if(BuildConfig.AUTO_TAG)return;
        SmartRule r=new SmartRule();
        r.conditions.add(new SmartRule.Condition("mediaText","eq",QueryDefinition.text("abc",EnumSet.of(GlobalSearch.Category.MODELS))));
        assertThrows(IllegalArgumentException.class,()->AlbumRules.draft(db,r,null,0));
    }
    @Test public void indexBatchNeverDropsNewDirtyRows(){
        var sql=db.getWritableDatabase();
        long id=add("夏天.jpg");GlobalSearch.syncBigrams(db);
        sql.execSQL("UPDATE media SET name='蓝天.jpg' WHERE id="+id);
        sql.execSQL("CREATE TEMP TRIGGER next_dirty AFTER DELETE ON media_bigram_dirty WHEN OLD.media_id="+id
                +" BEGIN INSERT OR IGNORE INTO media_bigram_dirty(media_id) VALUES(999998); END");
        try{
            SearchSpec s=new SearchSpec();s.term="蓝天";
            assertEquals(List.of(id),s.query().ids(db));assertFalse(GlobalSearch.isBigramIndexUpToDate(sql));
            GlobalSearch.syncBigrams(db);assertTrue(GlobalSearch.isBigramIndexUpToDate(sql));
            assertEquals(List.of(id),s.query().ids(db));
        }finally{sql.execSQL("DROP TRIGGER next_dirty");}
    }
    @Test public void optimisticUpdateRejectsRenameAndDoesNotOverwrite(){
        var s=new SearchSpec();s.filters.put("favorite","1");
        long id=s.saveAlbum(db,"旧名",signal);
        String source=AlbumRules.definition(db,id).ruleJson;
        db.renameAlbum(id,"新名");
        assertThrows(IllegalArgumentException.class,()->QueryDefinition.save(db,s.rule(db,true),"旧名",null,id,source,signal));
        assertEquals("新名",AlbumRules.definition(db,id).name);
    }
}
