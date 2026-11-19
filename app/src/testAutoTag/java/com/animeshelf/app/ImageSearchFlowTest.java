package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.RectF;
import android.os.Bundle;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34})
public class ImageSearchFlowTest {
    Context context;
    AppDatabase db;
    ImageSearchIndex index;
    final LibraryQuery all=new LibraryQuery();

    @Before public void setup() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.IMAGE_SEARCH);
        new ActivitySmokeTest().setup();
        context=RuntimeEnvironment.getApplication();
        db=AppDatabase.get(context);
        index=new ImageSearchIndex(db);
    }

    private Models.MediaItem image(String name,String directory) {
        Models.MediaItem media=new Models.MediaItem();
        media.name=name+".png";
        media.uri="content://image-search-test/"+media.name;
        media.relativePath=directory;
        media.dateModified=88;
        media.size=100;
        media.width=200;
        media.height=200;
        return db.getMedia(db.upsertMedia(media));
    }

    private ImageSearchIndex.Features features(String digest,int axis) {
        int[] image=new int[80*80];
        java.util.Arrays.fill(image,0xff223344);
        VisualFingerprint fingerprint=new VisualFingerprint(new VisualFingerprint.Frame(80,80,image));
        byte[] dino=new byte[ImageSearchModel.DIMS*ImageSearchModel.BLOCKS];
        dino[axis]=127;
        return new ImageSearchIndex.Features(digest,fingerprint.summary(),fingerprint.local(),dino,null);
    }

    @Test public void folderAndAlbumRespectLiveMediaAndNestPolicy() {
        Models.MediaItem parent=image("parent","Pictures/A/");
        Models.MediaItem child=image("child","Pictures/A/B/");
        Models.MediaItem offline=image("offline","Pictures/A/");
        Models.MediaItem trashed=image("trashed","Pictures/A/");
        Models.MediaItem excluded=image("excluded","Pictures/A/");
        Models.MediaItem video=image("video","Pictures/A/");
        for (Models.MediaItem item:List.of(parent,child,offline,trashed,excluded,video))
            assertTrue(index.save(item,features(item.name,0)));
        db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id="+offline.id);
        db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id="+trashed.id);
        db.getWritableDatabase().execSQL("UPDATE media SET excluded=1 WHERE id="+excluded.id);
        db.getWritableDatabase().execSQL("UPDATE media SET is_video=1 WHERE id="+video.id);
        LibraryQuery folder=new LibraryQuery();
        folder.mode="folder";
        folder.folder="primary|Pictures/A";
        folder.text="query that belongs to text search";
        assertEquals(new ImageSearchIndex.Coverage(1,1),index.coverage(ImageSearchIndex.searchScope(folder)));
        folder.descendants=true;
        assertEquals(new ImageSearchIndex.Coverage(2,2),index.coverage(ImageSearchIndex.searchScope(folder)));
        LibraryQuery album=new LibraryQuery();
        album.mode="album";
        album.id=db.createAlbum("一张",null,false,null);
        db.getWritableDatabase().execSQL("INSERT INTO album_items(album_id,media_id) VALUES(?,?)",new Object[]{album.id,child.id});
        assertEquals(new ImageSearchIndex.Coverage(1,1),index.coverage(album));
        try (Cursor rows=index.candidates(album,0,false)) {
            assertTrue(rows.moveToFirst());
            assertEquals(child.id,rows.getLong(0));
            assertFalse(rows.moveToNext());
        }
    }

    @Test public void staleCacheInvalidatesAndRenameCanReuseMatchingDigest() {
        Models.MediaItem item=image("before","Pictures/A/");
        assertTrue(index.save(item,features("content-sha",0)));
        db.addTagToMedia(item.id,db.createTag("拷贝参考"),"MANUAL",1);
        assertNotNull(index.cached(item.id));
        db.getWritableDatabase().execSQL("UPDATE media SET uri=?,name=?,relative_path=? WHERE id=?",
                new Object[]{"content://image-search-test/after","after","Pictures/B/",item.id});
        assertNull(index.cached(item.id));
        assertFalse(index.save(item,features("stale",0)));
        ImageSearchIndex.Features reused=index.previous(item.id,"content-sha");
        assertNotNull(reused);
        Models.MediaItem newer=index.media(item.id);
        assertTrue(index.save(newer,reused));
        assertEquals("content-sha",index.cached(item.id).digest());
        db.getWritableDatabase().execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id="+item.id);
        assertNull(index.cached(item.id));
        assertNull(index.previous(item.id,"replacement-sha"));
        assertFalse(index.save(newer,reused));
        assertEquals(1,index.pending(all,0,index.ceiling()).size());
    }

    @Test public void interruptedTaskKeepsProgressAndRetriesOnlyUnindexedRows() {
        Models.MediaItem a=image("a","Pictures/A/"),b=image("b","Pictures/A/"),gif=image("gif","Pictures/A/");
        ModelTasks tasks=new ModelTasks(db);
        tasks.start(ModelTasks.IMAGE_SEARCH,"scan-a",all.json());
        assertTrue(index.save(a,features("a",0),"scan-a"));
        assertTrue(index.save(gif,null));
        tasks.progress("scan-a",1,1,2);
        tasks.pause("scan-a");
        assertFalse(index.save(b,features("late",0),"scan-a"));
        tasks.finish("scan-a","PAUSED","暂停");
        long task=tasks.latest(ModelTasks.IMAGE_SEARCH).id;
        assertEquals(new ImageSearchIndex.Coverage(2,1),index.coverage(all));
        tasks.start(ModelTasks.IMAGE_SEARCH,"scan-b",all.json());
        assertEquals(task,tasks.latest(ModelTasks.IMAGE_SEARCH).id);
        List<Models.MediaItem> pending=index.pending(all,0,index.ceiling());
        assertEquals(1,pending.size());
        assertEquals(b.id,pending.get(0).id);
        assertTrue(index.save(b,features("b",0),"scan-b"));
        assertEquals(new ImageSearchIndex.Coverage(2,2),index.coverage(all));
        db.getWritableDatabase().delete("media","id=?",new String[]{Long.toString(b.id)});
        assertNull(index.previous(b.id,"b"));
    }

    @Test public void indexedQueryRanksExactCopyFirstAndKeepsLooseNeighborsOutOfCopyTab() throws Exception {
        Models.MediaItem query=image("query","Pictures/A/"),copy=image("copy","Pictures/A/"),
                similar=image("similar","Pictures/A/"),outside=image("outside","Pictures/B/");
        assertTrue(index.save(query,features("query-sha",0)));
        assertTrue(index.save(copy,features("query-sha",1)));
        assertTrue(index.save(similar,features("other-sha",0)));
        assertTrue(index.save(outside,features("query-sha",1)));
        LibraryQuery folder=new LibraryQuery();
        folder.mode="folder";folder.folder="primary|Pictures/A";
        List<ImageSearchEngine.Hit> hits=new ImageSearchEngine(context).search(android.net.Uri.parse(query.uri),query.id,null,folder,()->false);
        assertEquals(2,hits.size());
        assertEquals(copy.id,hits.get(0).media().id);
        assertTrue(hits.get(0).same());
        assertEquals(similar.id,hits.get(1).media().id);
        assertFalse(hits.get(1).same());
    }

    @Test public void localSearchUsesOverlapVectorsAndIgnoresEmptyLetterbox() {
        float[][][] tokens=new float[1][257][384];
        tokens[0][0][0]=1;
        for (int i=1;i<257;i++) tokens[0][i][1]=1;
        try {
            byte[] features=ImageSearchModel.dinoTokens(tokens,new RectF(0,0,224,224));
            byte[] altered=features.clone();
            altered[0]=0;
            altered[2]=127;
            assertEquals(0,ImageSearchEngine.dino(features,altered,false),.01);
            assertEquals(1,ImageSearchEngine.dino(features,altered,true),.01);
            byte[] thin=ImageSearchModel.dinoTokens(tokens,new RectF(111,0,113,224));
            assertEquals(0,thin[ImageSearchModel.DIMS+1]);
        } catch (java.io.IOException impossible) {
            throw new AssertionError(impossible);
        }
    }

    @Test public void entryOpensAndRestoresScope() {
        LibraryQuery scope=new LibraryQuery();scope.mode="folder";scope.descendants=true;scope.folder="primary|Pictures/A";
        Intent intent=new Intent(context,ImageSearchActivity.class).putExtra("imageSearchScope",scope.json());
        try (ActivityController<ImageSearchActivity> controller=Robolectric.buildActivity(ImageSearchActivity.class,intent).setup()) {
            assertFalse(controller.get().isFinishing());
            Bundle saved=new Bundle();
            controller.get().onSaveInstanceState(saved);
            assertEquals(scope.json(),saved.getString("scope"));
        }
    }
}
