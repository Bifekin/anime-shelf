package com.animeshelf.app;

import android.content.Context;
import android.content.ContentValues;
import java.util.*;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,manifest=Config.NONE)
public class LibraryNavigationRegressionTest {
    private Context context;
    private AppDatabase db;

    @Before public void setup()throws Exception{
        new ActivitySmokeTest().setup();
        context=RuntimeEnvironment.getApplication();
        context.getSharedPreferences("display",0).edit().clear().apply();
        db=AppDatabase.get(context);
    }

    private long media(String name,String path){
        Models.MediaItem item=new Models.MediaItem();
        item.name=name;
        item.uri="content://navigation/"+UUID.randomUUID();
        item.relativePath=path;
        return db.upsertMedia(item);
    }

    @Test public void recursiveDeletionCountsOverlappingSelectionsOnceAndLeavesMedia(){
        long media=media("sample.png","Pictures/");
        long top=db.createAlbum("顶层",null,false,null);
        long child=db.createAlbum("子相册",top,false,null);
        long grandchild=db.createAlbum("孙相册",child,false,null);
        long other=db.createAlbum("另一个顶层",null,false,null);
        db.addToAlbum(grandchild,Collections.singletonList(media));
        assertEquals(Integer.valueOf(2),NavigationMenu.counts(db).get(NavigationMenu.ALBUMS));
        assertEquals(3,AlbumOps.delete(db,Arrays.asList(top,child),true));
        assertNull(db.getAlbum(top));
        assertNull(db.getAlbum(child));
        assertNull(db.getAlbum(grandchild));
        assertNotNull(db.getAlbum(other));
        assertNotNull(db.getMedia(media));
    }

    @Test public void folderBookmarkCaptionsShortenPathsAndPreserveAliases(){
        LibraryQuery folder=FolderSelection.query("primary|Pictures/Reference/Anime",false);
        for(String path:List.of("/storage/emulated/0/Pictures/Reference/Anime/",
                "Pictures/Reference/Anime","primary|Pictures/Reference/Anime")){
            assertEquals("Anime",Bookmarks.displayName(new Bookmarks.Row(1,path,folder)));
        }
        assertEquals("待整理 / 本周",Bookmarks.displayName(new Bookmarks.Row(1,"待整理 / 本周",folder)));
        LibraryQuery root=FolderSelection.query("primary|",true);
        assertEquals("内部存储",Bookmarks.displayName(new Bookmarks.Row(2,"primary|",root)));
    }

    @Test public void bookmarkIdentitySurvivesRenamingAndLegacyDuplicates(){
        LibraryQuery folder=FolderSelection.query("primary|Pictures",true);
        LibraryQuery another=RatingBrowser.query(5);
        assertEquals(2,Bookmarks.insert(db,Arrays.asList(
                new Bookmarks.Target("原名称",folder),new Bookmarks.Target("5 星",another))));
        ContentValues oldDuplicate=new ContentValues();
        oldDuplicate.put("name","重复");
        oldDuplicate.put("spec",folder.json());
        db.getWritableDatabase().insertOrThrow("bookmarks",null,oldDuplicate);
        List<Bookmarks.Row> rows=Bookmarks.rows(db.getReadableDatabase());
        assertEquals(2,rows.size());
        Bookmarks.Row first=rows.get(0),second=rows.get(1);
        Bookmarks.rename(db,first,"快捷入口");
        Bookmarks.saveOrder(db,Arrays.asList(second.id(),first.id()));
        assertEquals(0,Bookmarks.insert(db,Collections.singletonList(new Bookmarks.Target("原名称",folder))));
        rows=Bookmarks.rows(db.getReadableDatabase());
        assertEquals("5 星",rows.get(0).name());
        assertEquals("快捷入口",rows.get(1).name());
        Bookmarks.remove(db,first);
        assertEquals(1,NavigationMenu.counts(db).get(NavigationMenu.BOOKMARKS).intValue());
    }

    @Test public void searchFindsAliasesAlbumsAndOfflineMetadataAndCombinesDistinctMedia(){
        long first=media("folio_100%.png","Pictures/");
        long second=media("second.png","Pictures/Folio/");
        long offline=media("offline.png","Pictures/");
        long tag=db.createTag("folio");
        db.addTagToMedia(first,tag,"MANUAL",1);
        assertTrue(db.renameTag(tag,"new-name"));
        long album=db.createAlbum("Folio collection",null,false,null);
        db.addToAlbum(album,Arrays.asList(first,second));
        SmartRule rule=new SmartRule();
        rule.conditions.add(new SmartRule.Condition("rating","eq","5"));
        db.setRating(second,5);
        db.createAlbum("Folio smart",null,true,rule.toJson());
        db.getWritableDatabase().execSQL("UPDATE media SET offline=1,camera_model=? WHERE id=?",
                new Object[]{"Folio camera",offline});

        Map<GlobalSearch.Category,Integer> found=GlobalSearch.summaries(db,"folio");
        assertEquals(Integer.valueOf(1),found.get(GlobalSearch.Category.FILES));
        assertEquals(Integer.valueOf(1),found.get(GlobalSearch.Category.TAGS));
        assertEquals(Integer.valueOf(2),found.get(GlobalSearch.Category.ALBUMS));
        assertEquals(Integer.valueOf(1),found.get(GlobalSearch.Category.SMART_ALBUMS));
        assertEquals(Integer.valueOf(1),found.get(GlobalSearch.Category.METADATA));
        LibraryQuery results=GlobalSearch.snapshot(db,"folio",found.keySet());
        // Offline metadata is searchable but the ordinary preview omits unavailable originals.
        assertEquals(Set.of(first,second),new HashSet<>(results.ids(db)));
        assertEquals(2,results.count(db));
        db.getWritableDatabase().execSQL("UPDATE media SET offline=0 WHERE id=?",new Object[]{offline});
        assertEquals(new HashSet<>(Arrays.asList(first,second,offline)),new HashSet<>(results.ids(db)));
        assertEquals(3,results.count(db));
        assertEquals(Collections.singletonList(first),GlobalSearch.snapshot(db,"_100%",
                EnumSet.of(GlobalSearch.Category.FILES)).ids(db));
    }

    @Test public void globalSearchKeepsSmartScopeBindingsWhenMaterializingMatches(){
        long wanted=media("needle-offline.png","Pictures/");
        long wrongVolume=media("needle-other.png","Pictures/");
        long wrongName=media("other-offline.png","Pictures/");
        db.getWritableDatabase().execSQL("UPDATE media SET offline=1,volume='CARD' WHERE id IN(?,?)",
                new Object[]{wanted,wrongName});
        db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{wrongVolume});
        LibraryQuery scoped=new LibraryQuery();
        scoped.filter="offline";scoped.volume="CARD";scoped.filename="needle";
        db.createAlbum("Archive match",null,true,SmartSource.convert(scoped).toJson());

        assertEquals(Integer.valueOf(1),GlobalSearch.summaries(db,"Archive match").get(GlobalSearch.Category.SMART_ALBUMS));
        LibraryQuery results=GlobalSearch.snapshot(db,"Archive match",EnumSet.of(GlobalSearch.Category.SMART_ALBUMS));
        assertTrue(results.ids(db).isEmpty());
        assertEquals(Collections.singletonList(wanted),scoped.ids(db));
        db.getWritableDatabase().execSQL("UPDATE media SET offline=0");
        assertEquals(Collections.singletonList(wanted),results.ids(db));
    }

    @Test public void globalSearchWritesDistinctMatchesAcrossBatchesAndRejectsAnAbortedRequest(){
        int size=32000;
        db.getWritableDatabase().execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<?) "
                +"INSERT INTO media(uri,name,relative_path) SELECT 'content://global-batch/'||n,'bulk'||n,'Pictures/bulk/' FROM seq",new Object[]{size});
        EnumSet<GlobalSearch.Category> categories=EnumSet.of(GlobalSearch.Category.FILES,GlobalSearch.Category.PATHS);
        android.os.CancellationSignal signal=new android.os.CancellationSignal();
        signal.cancel();
        assertThrows(android.os.OperationCanceledException.class,()->GlobalSearch.summaries(db,"bulk",signal));
        assertThrows(android.os.OperationCanceledException.class,()->GlobalSearch.snapshot(db,"bulk",categories,signal));
        assertEquals(0,db.getReadableDatabase().compileStatement("SELECT COUNT(*) FROM global_search_media").simpleQueryForLong());

        LibraryQuery matches=GlobalSearch.snapshot(db,"bulk",categories);
        assertEquals(size,matches.count(db));
        GlobalSearch.discardSnapshot(db,matches.rule);
        assertEquals(0,matches.count(db));
    }

    @Test public void localSortFollowsItsCollectionAndDisablingRestoresGlobalSort(){
        LibraryQuery folder=FolderSelection.query("primary|Pictures",false);
        MediaSort sort=new MediaSort(context,folder);
        sort.prefs.edit().putString("sort","modified").apply();
        sort.setLocal(true);
        sort.prefs.edit().putString(sort.key("sort"),"name").putBoolean(sort.key("sortAscending"),false).apply();
        LibraryQuery filtered=LibraryQuery.parse(folder.json());
        filtered.filename="sample";
        DisplayOptions.applyMedia(context,filtered);
        assertEquals("name",filtered.sort);
        assertEquals(Boolean.FALSE,filtered.ascending);
        LibraryQuery nested=LibraryQuery.parse(folder.json());
        nested.nestedFolderView=true;
        DisplayOptions.applyMedia(context,nested);
        assertEquals("modified",nested.sort);
        DisplayOptions.applyMedia(context,new LibraryQuery());
        assertEquals("modified",sort.prefs.getString("sort",null));
        sort.setLocal(false);
        DisplayOptions.applyMedia(context,filtered);
        assertEquals("modified",filtered.sort);
    }

    @Test public void turningOffFolderMemoryKeepsTheSavedAnchorForReenabling(){
        var prefs=context.getSharedPreferences("display",0);
        String key="primary|Pictures";
        prefs.edit().putBoolean("rememberFolderPosition",true).apply();
        FolderPosition.save(context,key,false,new PagedGrid.Position(new long[]{12,13,10},50,-1,-30));
        assertNull(FolderPosition.read(context,key,true));
        assertNull(FolderPosition.read(context,"primary|Different",false));
        prefs.edit().putBoolean("rememberFolderPosition",false).apply();
        assertNull(FolderPosition.read(context,key,false));
        FolderPosition.save(context,key,false,new PagedGrid.Position(new long[0],0,0,0));
        prefs.edit().putBoolean("rememberFolderPosition",true).apply();
        PagedGrid.Position restored=FolderPosition.read(context,key,false);
        assertNotNull(restored);
        assertArrayEquals(new long[]{12,13,10},restored.ids());
        assertEquals(50,restored.index());
        assertEquals(-30,restored.offset());
        assertEquals(72,restored.locate(Collections.singletonMap(12L,72),100));
        assertEquals(31,restored.locate(Collections.singletonMap(13L,31),100));
        assertEquals(19,restored.locate(Collections.emptyMap(),20));
    }
}
