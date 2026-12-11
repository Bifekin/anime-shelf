package com.animeshelf.app;
import android.content.Intent;
import android.os.Bundle;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class AlbumScopeTest {
    MediaBrowseTest f;
    @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
    SmartRule rule(String field,String op,String value,boolean scoped){SmartRule r=new SmartRule();r.parentOnly=scoped;r.conditions.add(new SmartRule.Condition(field,op,value));return r;}
    LibraryQuery query(long id){LibraryQuery q=new LibraryQuery();q.mode="smart";q.id=id;return q;}
    Set<Long> ids(long id){return new HashSet<>(query(id).ids(f.db));}
    @Test public void batchesPreserveMembershipOrderAndRollBackAnInvalidLastBatch(){
        android.database.sqlite.SQLiteDatabase sql=f.db.getWritableDatabase();
        sql.execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<725) "
                +"INSERT INTO media(uri,name,date_modified) SELECT 'content://large-album/'||n,'photo'||n,n FROM seq");
        List<Long> ordered=new LibraryQuery().ids(f.db);
        long target=f.db.createAlbum("大批次",null,false,null);
        LibraryQuery members=queryForAlbum(target);members.sort="manual";
        List<Long> invalid=new ArrayList<>(ordered);
        invalid.add(Long.MAX_VALUE);
        assertThrows(IllegalArgumentException.class,()->f.db.addToAlbum(target,invalid));
        assertTrue(members.ids(f.db).isEmpty());

        List<Long> withDuplicates=new ArrayList<>(ordered);
        withDuplicates.add(ordered.get(0));
        f.db.addToAlbum(target,withDuplicates);
        f.db.addToAlbum(target,ordered.subList(0,2));
        assertEquals(ordered,members.ids(f.db));
        f.db.removeFromAlbum(target,ordered.subList(0,401));
        assertEquals(ordered.subList(401,ordered.size()),members.ids(f.db));
    }

    @Test public void deepAlbumTreesKeepDepthAndIncludeOrphans(){
        List<Models.Album> input=new ArrayList<>();
        for(int id=3000;id>0;id--){
            Models.Album album=new Models.Album();
            album.id=id;album.parentId=id==1?null:(long)id-1;
            input.add(album);
        }
        Models.Album orphan=new Models.Album();orphan.id=4000;orphan.parentId=3999L;
        input.add(0,orphan);
        List<Models.Album> rows=Models.flattenAlbums(input);
        assertEquals(3001,rows.size());
        assertEquals(1,rows.get(0).id);
        assertEquals(3000,rows.get(2999).id);
        assertEquals(2999,rows.get(2999).depth);
        assertSame(orphan,rows.get(3000));
        assertEquals(0,orphan.depth);
    }

    @Test public void parentScopeTracksOrdinaryMembersAndCountsExcludeHiddenFiles(){
        long parent=f.db.createAlbum("范围",null,false,null);f.db.addToAlbum(parent,Collections.singletonList(f.first));long child=f.db.createAlbum("子条件",parent,true,rule("rating","gte","0",true).toJson());assertEquals(Collections.singleton(f.first),ids(child));assertEquals(1,f.db.getAlbum(child).count);f.db.addToAlbum(parent,Collections.singletonList(f.second));assertEquals(new HashSet<>(Arrays.asList(f.first,f.second)),ids(child));f.db.removeFromAlbum(parent,Collections.singletonList(f.first));assertEquals(Collections.singleton(f.second),ids(child));f.db.getWritableDatabase().execSQL("UPDATE media SET excluded=1 WHERE id=?",new Object[]{f.second});assertTrue(ids(child).isEmpty());assertEquals(0,f.db.getAlbum(child).count);assertEquals(0,f.db.countSmartPublic(AlbumRules.resolve(f.db,child,new LinkedHashSet<>())));assertTrue(MediaSections.counts(f.db,query(child)).isEmpty());
    }
    @Test public void hiddenSmartAlbumUsesLiveVisibilityWithoutPersistingHiddenCountsOrCovers() {
        if (com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp())
            com.animeshelf.app.hidden.HiddenRepository.toggleInAppVisibility();
        AppDatabase db = f.db;
        long r15 = db.createTag("R15");
        db.addTagToMedia(f.first,r15,"MANUAL",1);
        db.addTagToMedia(f.second,r15,"MANUAL",1);
        db.getWritableDatabase().execSQL("UPDATE media SET hidden=1,is_video=1,excluded=1 WHERE id=?",
                new Object[]{f.first});

        LibraryQuery scope = new LibraryQuery();
        scope.filter = "hidden";
        SmartRule rule = SmartSource.convert(scope);
        rule.conditions.add(new SmartRule.Condition("tagId","eq",Long.toString(r15)));
        long album = db.createAlbum("核对隐藏媒体",null,true,rule.toJson());
        LibraryQuery contents = query(album);
        assertEquals(Set.of(f.first),new HashSet<>(scope.ids(db)));
        assertEquals(0,contents.count(db));
        assertEquals(0,db.countSmartPublic(rule));
        assertTrue(db.getMediaBySmart(rule,5).isEmpty());
        assertEquals(0,db.getAlbum(album).count);
        assertNull(db.getAlbumCoverUri(album));

        String hiddenUri = db.getMedia(f.first).uri;
        com.animeshelf.app.hidden.HiddenRepository.toggleInAppVisibility();
        try {
            assertEquals(Set.of(f.first),ids(album));
            assertEquals(1,db.countSmartPublic(rule));
            assertEquals(1,db.getAlbum(album).count);
            assertEquals(hiddenUri,db.getAlbumCoverUri(album));
            try (android.database.Cursor rows = db.getReadableDatabase().rawQuery(
                    "SELECT media_count,cover_uri,rule_hash FROM album_stats_cache WHERE album_id=?",
                    new String[]{Long.toString(album)})) {
                assertTrue(rows.moveToFirst());
                assertEquals(0,rows.getInt(0));
                assertTrue(rows.isNull(1));
                assertTrue(rows.getString(2).endsWith("|h0"));
            }
            CategoryCovers.album(db,album,f.second);
            assertEquals(db.getMedia(f.second).uri,db.getAlbumCoverUri(album));
            db.getWritableDatabase().execSQL("UPDATE media SET excluded=0 WHERE id=?",new Object[]{f.first});
            CategoryCovers.album(db,album,f.first);
            assertEquals(hiddenUri,db.getAlbumCoverUri(album));
            try (android.database.Cursor rows = db.getReadableDatabase().rawQuery(
                    "SELECT 1 FROM album_stats_cache WHERE album_id=?",
                    new String[]{Long.toString(album)})) {
                assertFalse(rows.moveToFirst());
            }
        } finally {
            com.animeshelf.app.hidden.HiddenRepository.toggleInAppVisibility();
        }
        assertEquals(0,contents.count(db));
        assertEquals(0,db.getAlbum(album).count);
        assertNull(db.getAlbum(album).coverUri);
        assertNull(db.getAlbumCoverUri(album));
        assertFalse(com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp());
    }

    @Test public void smartParentAndNestedBooleanRulesStayDynamic(){
        long parent=f.db.createAlbum("收藏范围",null,true,rule("favorite","eq","1",false).toJson());SmartRule r=rule("rating","gte","4",true);r.match="any";r.conditions.add(new SmartRule.Condition("name","eq","never"));long child=f.db.createAlbum("组合",parent,true,r.toJson());assertEquals(Collections.singleton(f.first),ids(child));f.db.setFavorite(f.second,true);f.db.setRating(f.second,5);assertEquals(new HashSet<>(Arrays.asList(f.first,f.second)),ids(child));f.db.setFavorite(f.first,false);assertEquals(Collections.singleton(f.second),ids(child));assertTrue(SmartRule.fromJson(f.db.getAlbum(child).ruleJson).parentOnly);
    }
    @Test public void convertedSmartSourceKeepsLiveReferencesAndMissingNegationFailsClosed(){
        long source=f.db.createAlbum("原智能",null,true,rule("rating","gte","4",false).toJson());LibraryQuery q=query(source);q.rule=f.db.getAlbum(source).ruleJson;SmartRule converted=SmartSource.convert(q);long derived=f.db.createAlbum("派生",null,true,converted.toJson());assertEquals(Collections.singleton(f.first),ids(derived));f.db.setRating(f.second,5);f.db.updateSmartAlbum(source,"原智能",rule("rating","eq","5",false).toJson());assertEquals(Collections.singleton(f.second),ids(derived));long negative=f.db.createAlbum("排除引用",null,true,rule("albumRef","neq",""+source,false).toJson());assertEquals(Collections.singleton(f.first),ids(negative));f.db.deleteAlbum(source);assertTrue(ids(derived).isEmpty());assertTrue(ids(negative).isEmpty());assertEquals(0,f.db.getAlbum(negative).count);
    }
    @Test public void movingCannotCreateTreeOrRuleCyclesAndRollbackKeepsParent(){
        long parent=f.db.createAlbum("父",null,false,null);long child=f.db.createAlbum("子",parent,true,rule("rating","gte","0",true).toJson());try{AlbumOps.move(f.db,parent,child);fail();}catch(IllegalArgumentException expected){}assertNull(f.db.getAlbum(parent).parentId);long linked=f.db.createAlbum("引用子",null,true,rule("albumRef","eq",""+child,false).toJson());try{AlbumOps.move(f.db,child,linked);fail();}catch(IllegalArgumentException expected){}assertEquals(Long.valueOf(parent),f.db.getAlbum(child).parentId);try{AlbumOps.move(f.db,child,null);fail();}catch(IllegalArgumentException expected){}assertEquals(Long.valueOf(parent),f.db.getAlbum(child).parentId);try{f.db.createAlbum("子",parent,false,null);fail();}catch(IllegalArgumentException expected){}
    }
    @Test public void deletingParentNeverWidensScopedChildrenOrTouchesMedia(){
        long grand=f.db.createAlbum("祖先",null,false,null),parent=f.db.createAlbum("父",grand,false,null);f.db.addToAlbum(grand,Arrays.asList(f.first,f.second));f.db.addToAlbum(parent,Collections.singletonList(f.first));long child=f.db.createAlbum("受限",parent,true,rule("rating","gte","0",true).toJson());assertEquals(Collections.singleton(f.first),ids(child));Models.MediaItem before=f.db.getMedia(f.first);f.db.deleteAlbum(parent);assertEquals(Long.valueOf(grand),f.db.getAlbum(child).parentId);assertTrue(ids(child).isEmpty());assertEquals(2,queryForAlbum(grand).count(f.db));Models.MediaItem after=f.db.getMedia(f.first);assertEquals(before.uri,after.uri);assertEquals(before.dateModified,after.dateModified);assertEquals(before.favorite,after.favorite);assertEquals(before.rating,after.rating);assertEquals(2,f.db.getStats().photos);
    }
    LibraryQuery queryForAlbum(long id){LibraryQuery q=new LibraryQuery();q.mode="album";q.id=id;return q;}
    @Test public void mergingRemapsConditionsAndKeepsMembersChildrenAndMarks(){
        long source=f.db.createAlbum("待合并",null,false,null),target=f.db.createAlbum("目标",null,false,null);f.db.addToAlbum(source,Collections.singletonList(f.first));f.db.addToAlbum(target,Collections.singletonList(f.second));long child=f.db.createAlbum("子",source,false,null);SmartRule refer=rule("albumRef","eq",""+source,false);LibraryQuery original=queryForAlbum(source);refer.conditions.addAll(SmartSource.convert(original).conditions);long smart=f.db.createAlbum("引用",null,true,refer.toJson());assertEquals(Collections.singleton(f.first),ids(smart));AlbumOps.merge(f.db,source,target);assertNull(f.db.getAlbum(source));assertEquals(Long.valueOf(target),f.db.getAlbum(child).parentId);assertEquals(new HashSet<>(Arrays.asList(f.first,f.second)),new HashSet<>(queryForAlbum(target).ids(f.db)));assertEquals(new HashSet<>(Arrays.asList(f.first,f.second)),ids(smart));assertEquals(1,f.db.getTagsForMedia(f.first).size());assertTrue(f.db.getMedia(f.first).favorite);
    }
    @Test public void freezeIsAnExplicitSnapshotAndInvalidMemberBatchRollsBack(){
        long source=f.db.createAlbum("动态",null,true,rule("favorite","eq","1",false).toJson()),fixed=AlbumOps.freeze(f.db,source,"固定");f.db.setFavorite(f.second,true);assertEquals(2,ids(source).size());assertEquals(Collections.singletonList(f.first),queryForAlbum(fixed).ids(f.db));try{f.db.addToAlbum(fixed,Arrays.asList(f.second,999999L));fail();}catch(IllegalArgumentException expected){}assertEquals(Collections.singletonList(f.first),queryForAlbum(fixed).ids(f.db));try{f.db.addToAlbum(source,Collections.singletonList(f.second));fail();}catch(IllegalArgumentException expected){}
    }
    @Test public void batchDeletionValidatesPromotedNamesAndKeepsTheNearestSurvivingParent(){
        long parent=f.db.createAlbum("上级",null,false,null);
        long removing=f.db.createAlbum("待删",parent,false,null);
        long selectedChild=f.db.createAlbum("待删子相册",removing,false,null);
        long surviving=f.db.createAlbum("同名",selectedChild,true,rule("rating","gte","0",true).toJson());
        long sibling=f.db.createAlbum("同名",parent,false,null);
        assertThrows(IllegalArgumentException.class,()->AlbumOps.delete(f.db,List.of(removing,selectedChild)));
        assertEquals(Long.valueOf(selectedChild),f.db.getAlbum(surviving).parentId);
        assertNotNull(f.db.getAlbum(removing));
        assertNotNull(f.db.getAlbum(selectedChild));
        f.db.renameAlbum(sibling,"改名");
        AlbumOps.delete(f.db,List.of(selectedChild,removing));
        assertEquals(Long.valueOf(parent),f.db.getAlbum(surviving).parentId);
        assertNull(f.db.getAlbum(selectedChild));
        assertNull(f.db.getAlbum(removing));
        assertTrue(ids(surviving).isEmpty());
    }
    @Test public void nestedEditorRestoresScopeAndSavesOnlyToItsParent()throws Exception{
        Bundle state=new Bundle();Intent intent=new Intent(f.c,SmartAlbumActivity.class).putExtra("parentId",f.album);try(ActivityController<SmartAlbumActivity> h=Robolectric.buildActivity(SmartAlbumActivity.class,intent).setup()){SmartAlbumActivity a=h.get();a.name.setText("待保存子条件");a.editor.add(new SmartRule.Condition("rating","gte","4"));a.parentOnly.setChecked(true);h.saveInstanceState(state);}
        try(ActivityController<SmartAlbumActivity> h=Robolectric.buildActivity(SmartAlbumActivity.class,intent).create(state).start().resume().visible()){SmartAlbumActivity a=h.get();assertTrue(a.parentOnly.isChecked());assertTrue(a.collect().parentOnly);a.save();a.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);ActivitySmokeTest.drain();Models.Album created=f.db.getAlbums().stream().filter(x->x.name.equals("待保存子条件")).findFirst().get();assertEquals(Long.valueOf(f.album),created.parentId);assertEquals(Collections.singleton(f.first),ids(created.id));assertTrue(a.isFinishing());}
    }
}
