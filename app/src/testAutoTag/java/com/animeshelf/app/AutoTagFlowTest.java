package com.animeshelf.app;

import android.content.*;
import android.database.Cursor;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import java.io.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34})
public class AutoTagFlowTest {
    Context context;AppDatabase db;AutoTagStore store;
    @Before public void clean()throws Exception{
        new ActivitySmokeTest().setup();
        context=RuntimeEnvironment.getApplication();db=AppDatabase.get(context);store=new AutoTagStore(db);
    }
    Models.MediaItem image(String name,String folder)throws Exception{
        Models.MediaItem row=new Models.MediaItem();row.uri="content://autotag-fixture/"+name+".png";
        contents(row.uri,name);
        row.name=name+".png";row.relativePath=folder;row.width=100;row.height=100;row.size=name.length();row.dateModified=123;
        row.id=db.upsertMedia(row);return db.getMedia(row.id);
    }
    private void contents(String uri,String contents){
        Shadows.shadowOf(context.getContentResolver()).registerInputStreamSupplier(android.net.Uri.parse(uri),
                ()->new ByteArrayInputStream(contents.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
    byte[] feature(int axis,int similar){
        byte[] row=new byte[AutoTagStore.DIMS];row[axis]=90;if(similar>=0)row[similar]=30;return row;
    }
    void cache(Models.MediaItem item,int axis,int similar){
        assertTrue(store.cache(item,item.name,feature(axis,similar),"test"));
    }
    List<Long> results(LibraryQuery query,long tag,List<Long> examples){
        List<Long> ids=new ArrayList<>();
        for(Models.MediaItem item:AutoTagRank.rank(store,query,tag,examples,()->false).images())ids.add(item.id);
        return ids;
    }
    @Test public void newTagReusesOldIndexAndReviewIsScopedByTagAndMedia()throws Exception{
        Models.MediaItem example=image("example","Pictures/A/"),candidate=image("candidate","Pictures/A/"),other=image("other","Pictures/B/");
        store.start("test","{}");cache(example,0,-1);cache(candidate,0,1);cache(other,2,-1);
        long tag=db.createTag("夏日氛围"),second=db.createTag("双马尾");
        LibraryQuery all=new LibraryQuery();
        assertEquals(List.of(candidate.id,other.id),results(all,tag,List.of(example.id)));
        LibraryQuery folder=new LibraryQuery();folder.mode="folder";folder.folder="primary|Pictures/A";
        assertArrayEquals(new int[]{2,2},store.counts(folder));
        assertEquals(List.of(candidate.id),results(folder,tag,List.of(example.id)));
        long album=db.createAlbum("单张",null,false,null);
        db.getWritableDatabase().execSQL("INSERT INTO album_items(album_id,media_id) VALUES(?,?)",new Object[]{album,other.id});
        LibraryQuery albumQuery=new LibraryQuery();albumQuery.mode="album";albumQuery.id=album;
        assertEquals(List.of(other.id),results(albumQuery,tag,List.of(example.id)));
        assertEquals(1,store.exclude(tag,List.of(candidate),false));
        assertEquals(List.of(other.id),results(all,tag,List.of(example.id)));
        assertTrue(results(all,second,List.of(example.id)).contains(candidate.id));
        assertEquals(1,store.exclude(tag,List.of(candidate),true));
        assertTrue(results(all,tag,List.of(example.id)).contains(candidate.id));
        assertArrayEquals(new int[]{3,3},store.counts(all));
    }
    @Test public void applyAndUndoOnlyTouchNewRelationsAndQueueMetadata()throws Exception{
        Models.MediaItem a=image("old","Pictures/A/"),b=image("new","Pictures/A/"),c=image("manual-again","Pictures/A/");
        long tag=db.createTag("双马尾"),other=db.createTag("角色A");
        db.addTagToMedia(a.id,tag,"MANUAL",1);
        db.addTagToMedia(b.id,other,"MANUAL",1);
        assertEquals(2,store.apply(tag,List.of(a,b,b,c)));
        long batch=store.lastBatch(tag);assertTrue(batch>0);
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT status FROM sidecar_jobs WHERE media_id=?",new String[]{""+b.id})){
            assertTrue(q.moveToFirst());assertEquals("PENDING",q.getString(0));
        }
        db.removeTagFromMedia(c.id,tag);db.addTagToMedia(c.id,tag,"MANUAL",1);
        assertEquals(1,store.undo(tag,batch));
        assertEquals(0,store.lastBatch(tag));
        assertEquals(List.of(tag),tagIds(a));assertEquals(List.of(other),tagIds(b));assertEquals(List.of(tag),tagIds(c));
        assertFalse(new File(context.getCacheDir(),"autotag-new.xmp").exists());
    }
    private List<Long> tagIds(Models.MediaItem media){
        List<Long> ids=new ArrayList<>();for(Models.Tag t:db.getTagsForMedia(media.id))ids.add(t.id);return ids;
    }
    @Test public void pausedScanResumesOnlyMissingOrChangedFilesAndRetriesFailures()throws Exception{
        Models.MediaItem a=image("a","Pictures/A/"),b=image("bb","Pictures/A/"),c=image("ccc","Pictures/A/");
        long tag=db.createTag("双马尾");LibraryQuery all=new LibraryQuery();
        AutoTagScanService.Request scope=new AutoTagScanService.Request(all,tag,List.of());
        AtomicInteger calls=new AtomicInteger();store.start("first",scope.json());
        assertEquals(3,store.scanPage(store.scope(all),0,store.ceiling(),"first").size());
        assertNotNull(AutoTagModel.digest(context,android.net.Uri.parse(a.uri),()->false,new byte[128]));
        AutoTagScanService.Stats first=AutoTagScanService.scan(context,store,scope,"first",()->store.counts(all)[1]>=1,
                (ctx,uri)->{calls.incrementAndGet();return feature(0,-1);},(x,y,z)->{});
        assertEquals("first batch: errors="+first.failed+", encoder calls="+calls.get(),1,first.done);
        assertArrayEquals(new int[]{3,1},store.counts(all));store.requestPause();store.finish("first","PAUSED","已暂停");
        assertFalse(store.cache(b,"late",feature(0,-1),"first"));
        store.start("second",scope.json());
        AutoTagScanService.Stats second=AutoTagScanService.scan(context,store,scope,"second",()->false,(ctx,uri)->{
            calls.incrementAndGet();if(uri.toString().contains("ccc"))throw new IOException("read failure");return feature(1,-1);
        },(x,y,z)->{});
        assertEquals(1,second.done);assertEquals(1,second.failed);assertEquals(3,calls.get());
        db.getWritableDatabase().execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id=?",new Object[]{a.id});
        contents(a.uri,"changed");
        store.start("third",scope.json());
        AutoTagScanService.scan(context,store,scope,"third",()->false,(ctx,uri)->{calls.incrementAndGet();return feature(2,-1);},(x,y,z)->{});
        assertEquals(5,calls.get());assertArrayEquals(new int[]{3,3},store.counts(all));
        assertNotNull(store.byDigest(AutoTagModel.digest(context,android.net.Uri.parse(c.uri),()->false,new byte[128])));
    }
    @Test public void rankPrefersDiverseExamplesAndTagEntryOpensWithNoExistingExamples()throws Exception{
        Models.MediaItem a=image("a","Pictures/A/"),b=image("b","Pictures/A/"),c=image("c","Pictures/A/");
        long tag=db.createTag("新建空标签");
        List<AutoTagRank.Vector> sample=List.of(new AutoTagRank.Vector(a.id,"a",feature(0,-1)),
                new AutoTagRank.Vector(b.id,"b",feature(0,-1)),new AutoTagRank.Vector(c.id,"c",feature(1,-1)));
        assertEquals(List.of(sample.get(0),sample.get(2)),AutoTagRank.diverse(sample));
        try(ActivityController<AutoTagActivity> controller=Robolectric.buildActivity(AutoTagActivity.class,
                new Intent(context,AutoTagActivity.class).putExtra("tag",tag)).setup()){
            AutoTagActivity activity=controller.get();View root=activity.getWindow().getDecorView();
            assertNotNull(button(root,"搜索范围"));assertNotNull(button(root,"挑选示例"));assertNotNull(button(root,"示例索引"));
            assertFalse(button(root,"批量应用").isEnabled());
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(250,TimeUnit.MILLISECONDS);
        }
        db.deleteTag(tag);
        try(ActivityController<AutoTagActivity> controller=Robolectric.buildActivity(AutoTagActivity.class,
                new Intent(context,AutoTagActivity.class).putExtra("tag",tag)).setup()){
            assertTrue(controller.get().isFinishing());
        }
    }
    private static Button button(View view,String title){
        if(view instanceof Button&&title.contentEquals(((Button)view).getText()))return (Button)view;
        if(view instanceof ViewGroup){ViewGroup group=(ViewGroup)view;for(int i=0;i<group.getChildCount();i++){Button b=button(group.getChildAt(i),title);if(b!=null)return b;}}
        return null;
    }
}
