package com.animeshelf.app;

import android.Manifest;
import android.app.Application;
import android.content.*;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;

import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.security.AppLockManager;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadows.ShadowContentResolver;

import java.io.File;
import java.nio.file.Files;
import java.util.*;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class ShuffleSourceTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private final CancellationSignal stop=new CancellationSignal();
    private SQLiteDatabase sql;

    @Before public void open() throws Exception { f.setup(); sql=f.db.getWritableDatabase(); }
    @After public void close() { f.close(); }

    private ShuffleSource source(LibraryQuery q) { return new ShuffleSource(f.context,q); }
    private static LibraryQuery query(String mode,long id) {
        var q=new LibraryQuery();
        q.mode=mode;
        q.id=id;
        return q;
    }

    private void matchesFlat(LibraryQuery q,long... expected) {
        q.foldStacks=false;
        assertArrayEquals(expected,q.imageIds(f.db).stream().mapToLong(Long::longValue).sorted().toArray());
        q.foldStacks=true;
        String previous=q.json();
        var source=source(q);
        var read=source.read(false,0,stop);
        assertArrayEquals(q.mode,expected,read.ids());
        var page=source.verify(read.ids(),false,0,ShuffleEdit.NONE,stop);
        assertArrayEquals(q.mode,expected,page.keySet().stream().mapToLong(Long::longValue).sorted().toArray());
        assertEquals(previous,q.json());
    }

    @Test public void nonAdjacentRatingsChooseOnlyEligibleStackMembersAndRecheckEdits() throws Exception {
        long[] ids=new long[6];
        for(int star=0;star<=5;star++){
            ids[star]=f.media("stars-"+star+".png").id;
            f.db.setRating(ids[star],star);
        }
        new StackRepository(f.db).group(List.of(ids[4],ids[5],ids[0]),null);
        int selected=ShuffleRatings.toggle(ShuffleRatings.toggle(0,0),5);
        var reader=source(new LibraryQuery());
        var rows=reader.read(false,selected,stop);
        assertArrayEquals(new long[]{ids[0],ids[5]},rows.ids());
        assertTrue(rows.stacks()[0]>0);
        assertEquals(rows.stacks()[0],rows.stacks()[1]);
        assertEquals(Set.of(ids[0],ids[5]),reader.verify(ids,false,selected,ShuffleEdit.NONE,stop).keySet());
        f.db.setRating(ids[0],1);
        assertEquals(Set.of(ids[5]),reader.verify(ids,false,selected,ShuffleEdit.NONE,stop).keySet());
        var edit=ShuffleEdit.NONE.rating(ids[0],0,1);
        assertEquals(Set.of(ids[0],ids[5]),reader.verify(ids,false,selected,edit,stop).keySet());
        assertArrayEquals(new long[]{ids[3],ids[5]},reader.read(false,(1<<3)|(1<<5),stop).ids());
        assertArrayEquals(ids,reader.read(false,0,stop).ids());
    }

    @Test public void manyFoldersMatchSmallSelectionForParentChildRootAndSimilarNames() throws Exception {
        long[] ids=new long[6];
        String[] paths={"Art","Art/Blue","Art/Blue/Sky","Art-1","","未分类"};
        for(int n=0;n<paths.length;n++){
            ids[n]=f.media("tree-"+n+".png").id;
            String path=paths[n];
            sql.execSQL("UPDATE media SET folder_key=?,relative_path=? WHERE id=?",
                    new Object[]{path.isEmpty()?"未分类":path,path.isEmpty()?"":path+"/",ids[n]});
        }
        for(int width:new int[]{2,12,13,200}){
            for(boolean deep:new boolean[]{false,true}){
                for(String root:new String[]{"Art","","未分类"}){
                    var folders=new LinkedHashSet<String>();
                    folders.add("primary|"+root);
                    if(root.equals("Art"))folders.add("primary|Art/Blue");
                    while(folders.size()<width)folders.add("primary|Test"+folders.size());
                    var scope=new ShuffleScope(folders,deep,Map.of(),Set.of(),Set.of());
                    var reader=source(new LibraryQuery()).scoped(scope);
                    long[] expected=switch(root){
                        case "Art" -> Arrays.copyOf(ids,deep?3:2);
                        case "" -> deep?ids:new long[]{ids[4]};
                        default -> new long[]{ids[5]};
                    };
                    assertArrayEquals(root+" width="+width+" deep="+deep,expected,reader.read(false,0,stop).ids());
                    var checked=reader.window().verify(ids,false,0,ShuffleEdit.NONE,stop);
                    assertArrayEquals(expected,checked.keySet().stream().mapToLong(Long::longValue).sorted().toArray());
                }
            }
        }
    }

    @Test public void folderAlbumTagGroupRatingAndStableSearchMatchUnfoldedIds() throws Exception {
        long a=f.media("skyA.png").id,b=f.media("skyB.png").id,c=f.media("other.png").id;
        sql.execSQL("UPDATE media SET volume='primary',folder_key='Art',relative_path='Art/' WHERE id="+a);
        sql.execSQL("UPDATE media SET volume='primary',folder_key='Art/blue',relative_path='Art/blue/' WHERE id="+b);
        sql.execSQL("UPDATE media SET volume='primary',folder_key='Art-1',relative_path='Art-1/' WHERE id="+c);
        var folder=query("folder",0);
        folder.folder="primary|Art";
        matchesFlat(folder,a);
        folder.descendants=true;
        matchesFlat(folder,a,b);
        folder.filename="skyB";
        matchesFlat(folder,b);
        long album=f.db.createAlbum("Collection",null,false,null);
        f.db.addToAlbum(album,List.of(a,b));
        var manual=query("album",album);
        manual.sort="manual";
        matchesFlat(manual,a,b);
        long tag=f.db.createTag("blue");
        f.db.addTagToMedia(b,tag,"MANUAL",1);
        f.db.addTagToMedia(c,tag,"MANUAL",1);
        matchesFlat(query("tag",tag),b,c);
        var groups=new TagGroups(f.db);
        long group=groups.create("Colors");
        groups.add(group,tag);
        matchesFlat(query("tagGroup",group),b,c);
        f.db.setRating(a,4);
        f.db.setRating(b,5);
        matchesFlat(RatingBrowser.query(4),a);
        matchesFlat(RatingBrowser.query(0),c);
        var rule=new SmartRule();
        rule.conditions.add(new SmartRule.Condition("rating","gte","4"));
        matchesFlat(query("smart",f.db.createAlbum("Stars",null,true,rule.toJson())),a,b);
        var live=new SearchSpec();
        live.term="sky";
        matchesFlat(live.query(),a,b);
        var frozen=GlobalSearch.snapshotIds(f.db,List.of(b));
        matchesFlat(frozen,b);
        var session=source(frozen);
        assertArrayEquals(new long[]{b},session.read(false,0,stop).ids());
        GlobalSearch.discardSnapshot(f.db,frozen.rule);
        assertThrows(IllegalStateException.class,()->session.verify(new long[]{b},false,0,ShuffleEdit.NONE.favorite(b,true),stop));
        assertThrows(IllegalStateException.class,()->session.read(false,0,stop));
    }

    @Test public void favoritesIntersectFolderTreeAlbumTagAndTagGroupWithoutChangingTheSource() throws Exception {
        long root=f.media("root.png").id,child=f.media("child.png").id,neighbor=f.media("neighbor.png").id;
        long noStar=f.media("no-star.png").id,noAlbum=f.media("no-album.png").id;
        long noTag=f.media("no-tag.png").id,noGroup=f.media("no-group.png").id;
        long[] ids={root,child,neighbor,noStar,noAlbum,noTag,noGroup};
        long album=f.db.createAlbum("Selected",null,false,null);
        long character=f.db.createTag("Character"),work=f.db.createTag("Title");
        var groups=new TagGroups(f.db);
        long group=groups.create("Works");
        groups.add(group,work);
        for(long id:ids){
            String folder=id==neighbor?"Art-1":id==child?"Art/Sub":"Art";
            sql.execSQL("UPDATE media SET folder_key=?,relative_path=? WHERE id=?",new Object[]{folder,folder+"/",id});
            if(id!=noStar)f.db.setFavorite(id,true);
            if(id!=noAlbum)f.db.addToAlbum(album,List.of(id));
            if(id!=noTag)f.db.addTagToMedia(id,character,"MANUAL",1);
            if(id!=noGroup)f.db.addTagToMedia(id,work,"MANUAL",1);
        }
        var q=query("filter",0);
        q.filter="favorites";
        String original=q.json();
        var base=source(q);
        var narrowed=base.scoped(new ShuffleScope("primary|Art",album,false,character,group));
        assertTrue(narrowed.favoritesOnly());
        assertArrayEquals(new long[]{root,child},narrowed.read(false,0,stop).ids());
        assertEquals(Set.of(root,child),narrowed.window().verify(ids,false,0,ShuffleEdit.NONE,stop).keySet());
        assertArrayEquals(new long[]{root,child,neighbor,noAlbum,noTag,noGroup},base.read(false,0,stop).ids());
        assertEquals(original,q.json());

        sql.execSQL("DELETE FROM album_items WHERE album_id=? AND media_id=?",new Object[]{album,child});
        f.db.addToAlbum(album,List.of(noAlbum));
        assertEquals(Set.of(root),narrowed.verify(ids,false,0,ShuffleEdit.NONE,stop).keySet());
        assertArrayEquals(new long[]{root,noAlbum},narrowed.fork().read(false,0,stop).ids());
        sql.execSQL("UPDATE media SET hidden=1 WHERE id="+root);
        assertTrue(narrowed.verify(ids,false,0,ShuffleEdit.NONE.favorite(root,true),stop).isEmpty());
    }

    @Test public void additionalConditionsCannotReplaceTheEntryFolderAlbumTagGroupOrStack() throws Exception {
        long both=f.media("both.png").id,onlyEntry=f.media("entry.png").id,onlyExtra=f.media("extra.png").id;
        sql.execSQL("UPDATE media SET folder_key='Test/Sub',relative_path='Test/Sub/' WHERE id="+onlyExtra);
        long album=f.db.createAlbum("Entry",null,false,null),extra=f.db.createAlbum("Extra",null,false,null);
        long tag=f.db.createTag("Entry tag"),extraTag=f.db.createTag("Extra tag");
        var groups=new TagGroups(f.db);
        long group=groups.create("Entry group"),extraGroup=groups.create("Extra group");
        groups.add(group,tag);
        groups.add(extraGroup,extraTag);
        var entry=List.of(both,onlyEntry);
        var additional=List.of(both,onlyExtra);
        f.db.addToAlbum(album,entry);
        f.db.addToAlbum(extra,additional);
        for(long id:entry)f.db.addTagToMedia(id,tag,"MANUAL",1);
        for(long id:additional)f.db.addTagToMedia(id,extraTag,"MANUAL",1);
        long stack=new StackRepository(f.db).group(entry,null);
        var folder=query("folder",0);
        folder.folder="primary|Test";
        folder.descendants=false;
        var scope=new ShuffleScope("primary|Test",extra,false,extraTag,extraGroup);
        for(var q:List.of(folder,query("album",album),query("tag",tag),query("tagGroup",group),query("stack",stack))){
            var scoped=source(q).scoped(scope);
            assertArrayEquals(q.mode,new long[]{both},scoped.read(false,0,stop).ids());
            assertEquals(q.mode,Set.of(both),scoped.verify(new long[]{both,onlyEntry,onlyExtra},
                    false,0,ShuffleEdit.NONE,stop).keySet());
        }
    }

    @Test public void liveAndFrozenSearchRecheckSmartAlbumAndTagWithoutAdmittingNewMatches() throws Exception {
        long a=f.media("sky-one.png").id,b=f.media("sky-two.png").id;
        long c=f.media("other.png").id,d=f.media("sky-three.png").id;
        long tag=f.db.createTag("Clouds");
        for(long id:List.of(a,b,c))f.db.addTagToMedia(id,tag,"MANUAL",1);
        for(long id:List.of(a,c,d))f.db.setRating(id,5);
        var rule=new SmartRule();
        rule.conditions.add(new SmartRule.Condition("rating","gte","4"));
        long smart=f.db.createAlbum("Four or more",null,true,rule.toJson());
        var spec=new SearchSpec();
        spec.term="sky";
        var scope=new ShuffleScope("",smart,true,tag,0);
        var sources=List.of(source(spec.query()).scoped(scope),
                source(GlobalSearch.snapshotIds(f.db,List.of(a,b,d))).scoped(scope));
        long[] all={a,b,c,d};
        for(var s:sources){
            assertArrayEquals(new long[]{a},s.read(false,0,stop).ids());
            assertEquals(Set.of(a),s.verify(all,false,0,ShuffleEdit.NONE,stop).keySet());
        }
        f.db.setRating(a,2);
        f.db.setRating(b,4);
        for(var s:sources){
            assertTrue(s.window().verify(all,false,0,ShuffleEdit.NONE,stop).isEmpty());
            assertArrayEquals(new long[]{b},s.fork().read(false,0,stop).ids());
        }
    }

    @Test public void settingsBelongToSearchConditionsNotTheirPresentation(){
        var search=new SearchSpec();
        search.term="星空";
        String key=ShuffleSettings.key(search.query(),false);
        assertFalse(key.contains("星空"));
        search.sort="name";
        search.grouping="day";
        search.fold=false;
        search.ascending=true;
        assertEquals(key,ShuffleSettings.key(search.query(),false));
        search.filters.put("pending","1");
        assertNotEquals(key,ShuffleSettings.key(search.query(),false));
        search.filters.clear();
        search.term="雨天";
        assertNotEquals(key,ShuffleSettings.key(search.query(),false));
        var advanced=new SmartRule();
        advanced.unified=true;
        advanced.conditions.add(new SmartRule.Condition("rating","gte","4"));
        advanced.view=search.view();
        search.replaceTree(advanced);
        String nested=ShuffleSettings.key(search.query(),false);
        advanced.view=new SearchSpec().view();
        search.replaceTree(advanced);
        assertEquals(nested,ShuffleSettings.key(search.query(),false));
    }

    @Test public void liveSearchUsesPointChecksForQueueChangesAndDoesNotAddNewMatches() throws Exception {
        long a=f.media("sky-one.png").id,b=f.media("sky-two.png").id;
        f.db.setRating(a,4);
        var spec=new SearchSpec();
        spec.term="sky";
        spec.filters.put("pending","1");
        var source=source(spec.query());
        assertArrayEquals(new long[]{a},source.read(false,0,stop).ids());
        var all=new long[]{a,b};
        assertEquals(Set.of(a),source.verify(all,false,0,ShuffleEdit.NONE,stop).keySet());
        f.db.setRating(b,4);
        assertEquals(Set.of(a),source.verify(all,false,0,ShuffleEdit.NONE,stop).keySet());
        sql.execSQL("UPDATE sidecar_jobs SET status='SAVED' WHERE media_id="+a);
        assertTrue(source.verify(all,false,0,ShuffleEdit.NONE,stop).isEmpty());
        assertArrayEquals(new long[]{b},source.fork().read(false,0,stop).ids());
    }

    @Test public void invalidAndEmptySmartAlbumsAreNotExpandedToTheLibrary() throws Exception {
        long id=f.media("rated.png").id;
        var q=query("smart",f.db.createAlbum("bad",null,true,"{\"tagId\":9999}"));
        assertThrows(RuntimeException.class,()->source(q).read(false,0,stop));
        var source=source(RatingBrowser.query(5));
        assertEquals(0,source.read(false,0,stop).ids().length);
        f.db.setRating(id,5);
        assertArrayEquals(new long[]{id},source.read(false,0,stop).ids());
        f.db.setRating(id,4);
        assertTrue(source.verify(new long[]{id},false,0,ShuffleEdit.NONE,stop).isEmpty());
        assertTrue(source.verify(new long[]{id},false,0,ShuffleEdit.NONE.rating(id,5,4),stop).containsKey(id));
    }

    @Test public void onlyEligibleStackMembersParticipateAndFrozenRowsCannotBeWidened() throws Exception {
        long a=f.media("a.png").id,b=f.media("b.png").id,c=f.media("c.png").id;
        long stack=new StackRepository(f.db).group(List.of(a,b,c),null);
        sql.execSQL("UPDATE media_stacks SET cover_media_id="+a+" WHERE id="+stack);
        f.db.setFavorite(b,true); f.db.setFavorite(c,true);
        f.db.setRating(b,4); f.db.setRating(c,5);
        var favorites=new LibraryQuery();
        favorites.foldStacks=true;
        favorites.filter="favorites";
        var source=source(favorites);
        favorites.filter="all";
        assertTrue(source.favoritesOnly());
        var rows=source.read(false,0,stop);
        assertArrayEquals(new long[]{b,c},rows.ids());
        assertArrayEquals(new long[]{stack,stack},rows.stacks());
        var all=new long[]{a,b,c};
        var visible=source.verify(all,false,0,ShuffleEdit.NONE.favorite(a,true),stop);
        assertEquals(Set.of(b,c),visible.keySet());
        assertFalse(visible.get(b).stackPrimary);
        assertEquals(stack,visible.get(b).stackId);
        assertArrayEquals(new long[]{c},source.read(true,1<<5,stop).ids());
        assertEquals(Set.of(c),source.verify(all,true,1<<5,ShuffleEdit.NONE,stop).keySet());
        f.db.setFavorite(a,true); f.db.setFavorite(c,false);
        assertEquals(0,source.read(true,1<<5,stop).ids().length);
        assertEquals(Set.of(c),source.verify(all,true,1<<5,ShuffleEdit.NONE.favorite(c,true),stop).keySet());
        assertTrue(source.verify(all,true,1<<5,ShuffleEdit.NONE,stop).isEmpty());
        f.db.setFavorite(c,true);
        assertEquals(Set.of(c),source.verify(all,true,1<<5,ShuffleEdit.NONE,stop).keySet());
        var single=source(query("stack",stack));
        assertTrue(single.stackOnly());
        assertArrayEquals(all,single.read(false,0,stop).ids());
        assertTrue(single.verify(all,false,0,ShuffleEdit.NONE,stop).get(a).stackPrimary);
        var scope=query("filter",0);
        scope.filter="favorites";
        var clicked=source(scope.stackPage(stack));
        assertTrue(clicked.stackOnly());
        assertArrayEquals(all,clicked.read(false,0,stop).ids());
        sql.execSQL("INSERT OR IGNORE INTO stack_reconcile(stack_id) VALUES("+stack+")");
        assertTrue(single.verify(all,false,0,ShuffleEdit.NONE,stop).isEmpty());
        assertArrayEquals(new long[]{0,0,0},source(new LibraryQuery()).read(false,0,stop).stacks());
    }

    @Test public void hiddenTransitionDeletionAndPhysicalLossOverrideAllowCurrent() throws Exception {
        var flag=HiddenPrefs.class.getDeclaredField("showHidden");
        flag.setAccessible(true);
        boolean before=flag.getBoolean(null);
        flag.setBoolean(null,true);
        try {
            var source=source(new LibraryQuery());
            assertEquals(0,source.read(false,0,stop).ids().length);
            var flags=List.of("hidden","offline","deleted","excluded","is_video");
            for(String column:flags) {
                long id=f.media(column+".png").id;
                assertArrayEquals(new long[]{id},source.read(false,0,stop).ids());
                sql.execSQL("UPDATE media SET "+column+"=1 WHERE id="+id);
                assertTrue(column,source.verify(new long[]{id},false,0,ShuffleEdit.NONE.favorite(id,true),stop).isEmpty());
                assertEquals(column,0,source.read(false,0,stop).ids().length);
            }
            long inFlight=f.media("moving.png").id;
            source.read(false,0,stop);
            sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,hidden_path,"
                    +"hidden_sidecar_path,volume_key,hidden_at,state,image_key) VALUES(?,'','','','','','','',1,0,'')",
                    new Object[]{inFlight});
            assertTrue(source.verify(new long[]{inFlight},false,0,ShuffleEdit.NONE.favorite(inFlight,true),stop).isEmpty());
            assertEquals(0,source.read(false,0,stop).ids().length);
            var lost=f.media("lost.png");
            source.read(false,0,stop);
            Files.delete(new File(lost.path).toPath());
            assertTrue(source.verify(new long[]{lost.id},false,0,ShuffleEdit.NONE.favorite(lost.id,true),stop).isEmpty());
        } finally { flag.setBoolean(null,before); }
    }

    @Test public void undoGraceDoesNotFollowAMovedFileOrLeaveTheEntryAlbumAndSearch() throws Exception {
        long a=f.media("edited.png").id,b=f.media("other.png").id;
        f.db.setFavorite(a,true);
        long album=f.db.createAlbum("Keep",null,false,null);
        f.db.addToAlbum(album,List.of(a));
        var folder=query("folder",0);
        folder.folder="primary|Test";
        folder.filter="favorites";
        var token=GlobalSearch.snapshotIds(f.db,List.of(a,b));
        var origins=List.of(source(folder),source(query("album",album)),source(token));
        long[] targets={a};
        for(var source:origins) assertArrayEquals(targets,source.read(true,0,stop).ids());
        f.db.setFavorite(a,false);
        for(var source:origins) assertEquals(Set.of(a),source.verify(targets,true,0,ShuffleEdit.NONE.favorite(a,true),stop).keySet());
        sql.execSQL("UPDATE media SET folder_key='Elsewhere',relative_path='Elsewhere/' WHERE id="+a);
        sql.execSQL("DELETE FROM album_items WHERE media_id="+a);
        sql.execSQL("DELETE FROM global_search_media WHERE media_id="+a);
        for(var source:origins) assertTrue(source.verify(targets,true,0,ShuffleEdit.NONE.favorite(a,true),stop).isEmpty());
    }

    @Test public void editedFavoriteNeverBypassesSmartOrLiveFolderOrAlbum() throws Exception {
        long id=f.media("edit-sky.png").id;
        f.media("stays-in-folder.png");
        f.db.setFavorite(id,true);
        long album=f.db.createAlbum("Album",null,false,null);
        f.db.addToAlbum(album,List.of(id));
        var spec=new SearchSpec();
        spec.filters.put("folder:primary|Test","Test");
        spec.filters.put("album:"+album,"Album");
        spec.filters.put("favorite","1");
        var smart=query("smart",f.db.createAlbum("Smart",null,true,spec.rule(f.db,true).toJson()));
        var origins=List.of(source(smart),source(spec.query()));
        long[] one={id};
        for(var s:origins) assertArrayEquals(one,s.read(false,0,stop).ids());
        f.db.setFavorite(id,false);
        for(var s:origins) {
            assertFalse(s.verify(one,false,0,ShuffleEdit.NONE.favorite(id,true),stop).get(id).favorite);
            assertTrue(s.verify(one,false,0,ShuffleEdit.NONE,stop).isEmpty());
        }
        sql.execSQL("UPDATE media SET folder_key='Elsewhere',relative_path='Elsewhere/' WHERE id="+id);
        for(var s:origins) assertTrue("moved out of folder",s.verify(one,false,0,ShuffleEdit.NONE.favorite(id,true),stop).isEmpty());
        sql.execSQL("UPDATE media SET folder_key='Test',relative_path='Test/' WHERE id="+id);
        sql.execSQL("DELETE FROM album_items WHERE media_id="+id);
        for(var s:origins) assertTrue("removed from album",s.verify(one,false,0,ShuffleEdit.NONE.favorite(id,true),stop).isEmpty());
    }

    @Test public void onlyFieldsActuallyEditedCanPassTheOriginalPredicate() throws Exception {
        long id=f.media("limited.png").id;
        f.db.setRating(id,5);
        f.db.setFavorite(id,true);
        long tag=f.db.createTag("retain");
        f.db.addTagToMedia(id,tag,"MANUAL",1);
        var spec=new SearchSpec();
        spec.filters.put("tag:"+tag,"retain");
        spec.filters.put("favorite","1");
        var smart=query("smart",f.db.createAlbum("By tag",null,true,spec.rule(f.db,true).toJson()));
        var origins=List.of(source(smart),source(spec.query()),source(query("tag",tag)));
        long[] one={id};
        for(var s:origins) assertArrayEquals(one,s.read(true,1<<5,stop).ids());
        f.db.setFavorite(id,false);
        f.db.setRating(id,2);
        var favorite=ShuffleEdit.NONE.favorite(id,true);
        var both=favorite.rating(id,5,2);
        for(var s:origins) {
            assertTrue(s.verify(one,true,1<<5,favorite,stop).isEmpty());
            assertEquals(2,s.verify(one,true,1<<5,both,stop).get(id).rating);
        }
        sql.execSQL("DELETE FROM media_tags WHERE media_id="+id);
        for(var s:origins) {
            assertTrue(s.verify(one,true,1<<5,both,stop).isEmpty());
            assertTrue(s.verify(one,true,1<<5,both.tags(id,List.of(tag)),stop).containsKey(id));
        }
        sql.execSQL("UPDATE media SET hidden=1 WHERE id="+id);
        for(var s:origins) assertTrue(s.verify(one,true,1<<5,both.tags(id,List.of(tag)),stop).isEmpty());
    }

    @Test public void settingsForkAndPhysicalLossKeepOriginalRoundIsolated() throws Exception {
        var a=f.media("a.png");
        var b=f.media("b.png");
        f.db.setRating(a.id,5);
        var source=source(new LibraryQuery());
        var all=source.read(false,0,stop);
        var candidate=source.fork();
        assertArrayEquals(new long[]{a.id},candidate.read(false,1<<5,stop).ids());
        assertEquals(Set.of(a.id,b.id),source.verify(all.ids(),false,0,ShuffleEdit.NONE,stop).keySet());
        assertTrue(candidate.verify(new long[]{b.id},false,1<<5,ShuffleEdit.NONE.favorite(b.id,true),stop).isEmpty());
        var file=new File(b.path).toPath();
        var raw=Files.readAllBytes(file);
        Files.delete(file);
        assertEquals(Set.of(a.id),source.verify(all.ids(),false,0,ShuffleEdit.NONE.favorite(b.id,true),stop).keySet());
        assertArrayEquals(new long[]{a.id},source.read(false,0,stop).ids());
        Files.write(file,raw);
        assertArrayEquals(all.ids(),source.fork().read(false,0,stop).ids());
    }

    @Test @Config(sdk=34,shadows=TrashDeletionTest.PermissionEnvironment.class)
    public void plainFileFastPathNeverExtendsPrivateAccess() {
        TrashDeletionTest.PermissionEnvironment.allowed=false;
        var app=Shadows.shadowOf((Application)f.context);
        app.denyPermissions(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        String root=f.context.getApplicationInfo().dataDir.replace('\\','/');
        if(!root.startsWith("/")) root="/"+root;
        String local="file:"+root+"/";
        String[] uris={local+"one.jpg","file://"+root+"/two.png",local+"with%20space.png",
                local+"../third.jpg",local+"%2E%2E/secret.png","file://host"+root+"/x.png",
                local+"a.jpg?secret",local+"a.jpg#fragment","file:"+root+"-wrong/other.png",
                "file:/storage/emulated/0/normal.png","file:outside.png"};
        for(int i=0;i<uris.length;i++) sql.execSQL("INSERT INTO media(id,name,uri) VALUES(?,?,?)",
                new Object[]{i+1,"entry"+i+".png",uris[i]});
        var expected=new IntegrityLibraryAccess(f.context);
        var allowed=new ArrayList<Long>();
        for(int i=0;i<uris.length;i++) if(expected.accept(i+1,uris[i],false)) allowed.add(i+1L);
        assertEquals(List.of(1L,2L,3L),allowed);
        var source=source(new LibraryQuery());
        assertArrayEquals(new long[]{1,2,3},source.read(false,0,stop).ids());
        try {
            TrashDeletionTest.PermissionEnvironment.allowed=true;
            assertFalse(source.current());
            assertArrayEquals(new long[]{1,2,3,9,10},source(new LibraryQuery()).read(false,0,stop).ids());
        } finally { TrashDeletionTest.PermissionEnvironment.allowed=false; }
    }

    @Test public void noImplicitFallbackAndNoWritesOnReadRecheckOrCancel() throws Exception {
        for(String blocked:List.of("offline","trash","excluded","videos","hidden","pending")) {
            var q=new LibraryQuery(); q.filter=blocked;
            assertFalse(ShuffleSource.supports(q));
        }
        for(String mode:List.of("vault","modelRecommendations","duplicates","similarClusters","unavailable")) {
            var q=query(mode,1);
            assertFalse(ShuffleSource.supports(q));
            assertThrows(IllegalStateException.class,()->source(q));
        }
        var image=f.media("a.png");
        var source=source(new LibraryQuery());
        int changes=f.scalar("SELECT total_changes()");
        for(int i=0;i<3;i++) {
            var rows=source.read(false,0,stop);
            assertEquals(Set.of(image.id),source.verify(rows.ids(),false,0,ShuffleEdit.NONE,stop).keySet());
        }
        var cancelled=new CancellationSignal();
        cancelled.cancel();
        assertThrows(OperationCanceledException.class,()->source.read(false,0,cancelled));
        assertThrows(OperationCanceledException.class,()->source.verify(new long[]{image.id},false,0,ShuffleEdit.NONE,cancelled));
        assertEquals(changes,f.scalar("SELECT total_changes()"));
        assertFalse(new File(f.directory,"a.xmp").exists());
        try {
            AppLockManager.enablePin(f.context,"7512");
            AppLockManager.lockNow();
            assertFalse(source.current());
            assertThrows(IllegalStateException.class,()->source.read(false,0,stop));
        } finally {
            AppLockManager.disable(f.context);
            AppLockManager.resetProcessStateForTest();
        }
        f.db.publishFileEpoch(f.db.fileEpoch()+1);
        assertFalse(source.current());
        assertThrows(IllegalStateException.class,()->source.verify(new long[]{image.id},false,0,ShuffleEdit.NONE,stop));
    }

    @Test @Config(sdk=34,shadows=TrashDeletionTest.PermissionEnvironment.class)
    public void selectedMediaGrantIsBatchedAndRecheckedEvenWhenFlagsStayIdentical() throws Exception {
        TrashDeletionTest.PermissionEnvironment.allowed=false;
        var app=Shadows.shadowOf((Application)f.context);
        app.denyPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        app.grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        var provider=new ContentProvider() {
            int calls;
            boolean revoke;
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort) {
                calls++;
                assertTrue(args.length<=IntegrityLibrary.BATCH);
                var rows=new MatrixCursor(new String[]{"_id"});
                if(!revoke) for(String id:args) if(Integer.parseInt(id)%2==1) rows.addRow(new Object[]{id});
                return rows;
            }
            @Override public String getType(Uri uri) { return null; }
            @Override public Uri insert(Uri uri,ContentValues values) { throw new AssertionError(); }
            @Override public int delete(Uri uri,String where,String[] args) { throw new AssertionError(); }
            @Override public int update(Uri uri,ContentValues values,String where,String[] args) { throw new AssertionError(); }
        };
        ShadowContentResolver.registerProviderInternal("media",provider);
        sql.execSQL("WITH RECURSIVE n(x) AS (VALUES(1) UNION ALL SELECT x+1 FROM n WHERE x<513)"
                +" INSERT INTO media(id,name,uri) SELECT x,x||'.png','content://media/external_primary/images/media/'||x FROM n");
        var source=source(new LibraryQuery());
        var rows=source.read(false,0,stop);
        assertEquals(257,rows.ids().length);
        assertEquals(3,provider.calls);
        assertEquals(Set.of(1L,513L),source.verify(new long[]{1,2,513},false,0,ShuffleEdit.NONE,stop).keySet());
        var selected=java.util.stream.LongStream.rangeClosed(1,513).boxed().toList();
        var visible=PictureBookmarks.apply(f.db,PictureBookmarks.scope(f.context),selected,null,true);
        assertEquals(257,visible.changed());assertEquals(256,visible.skipped());
        assertEquals(257,PictureBookmarks.card(f.db).count());
        assertEquals(257,PictureBookmarks.query().count(f.db));
        provider.revoke=true;
        assertEquals(0,PictureBookmarks.card(f.db).count());
        assertNull(PictureBookmarks.card(f.db).cover());
        assertEquals(0,PictureBookmarks.snapshot(f.db).count());
        assertTrue(PictureBookmarks.query().ids(f.db).isEmpty());
        assertEquals(257,f.scalar("SELECT COUNT(*) FROM picture_bookmarks"));
        assertTrue(source.verify(new long[]{1},false,0,ShuffleEdit.NONE.favorite(1,true),stop).isEmpty());
        assertTrue(source.read(false,0,stop).ids().length==0);
        app.denyPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        assertFalse(source.current());
        assertThrows(IllegalStateException.class,()->source.verify(new long[]{1},false,0,ShuffleEdit.NONE.favorite(1,true),stop));
    }
}
