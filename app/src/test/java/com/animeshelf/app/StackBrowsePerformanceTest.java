package com.animeshelf.app;

import android.app.Activity;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Looper;

import com.animeshelf.app.grid.MediaRecyclerView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34})
public class StackBrowsePerformanceTest {
    private final StackRepositoryTest fixture = new StackRepositoryTest();
    private AppDatabase db;
    private SQLiteDatabase sql;

    @Before public void setup() throws Exception {
        fixture.prepare();
        db = fixture.db;
        sql = db.getWritableDatabase();
    }

    @Test public void presentationEditsPreserveStatsAndDissolveClearsEveryMember() throws Exception {
        var a = fixture.image("a.jpg","A/",10,4,5,10);
        var b = fixture.image("b.jpg","A/",20,4,5,10);
        var c = fixture.image("c.jpg","A/",30,4,5,10);
        long revision = LibrarySchema.readLibraryRevision(sql);
        long group = fixture.stacks.group(List.of(a.id,b.id,c.id),null);
        fixture.stacks.covers(Map.of(group,c.id),null);
        LibraryQuery stack = new LibraryQuery();
        stack.mode = "stack";
        stack.id = group;
        CustomOrder.save(db,stack,List.of(b.id,a.id,c.id));
        fixture.stacks.remove(List.of(a.id),null);
        assertEquals(revision,LibrarySchema.readLibraryRevision(sql));
        fixture.stacks.dissolve(List.of(group));
        for(long id : List.of(a.id,b.id,c.id)) assertEquals(0,db.getMedia(id).stackId);
        assertEquals(revision,LibrarySchema.readLibraryRevision(sql));
        sql.execSQL("UPDATE media SET uri='content://changed' WHERE id=?",new Object[]{b.id});
        assertTrue(LibrarySchema.readLibraryRevision(sql)>revision);
    }

    @Test public void upgradeFrom29KeepsMembershipAndReplacesRemovalTrigger() throws Exception {
        var a = fixture.image("a.jpg","A/",10,4,5,10);
        var b = fixture.image("b.jpg","A/",20,4,5,10);
        long group = fixture.stacks.group(List.of(a.id,b.id),null);
        sql.execSQL("DROP TRIGGER stack_remove_member");
        sql.execSQL("DROP TRIGGER lib_rev_visibility");
        sql.setVersion(29);
        db.close();
        sql = db.getWritableDatabase();
        assertEquals(AppDatabase.DB_VERSION,sql.getVersion());
        assertEquals(group,db.getMedia(a.id).stackId);
        fixture.stacks.remove(List.of(a.id),null);
        assertEquals(0,db.getMedia(b.id).stackId);
        assertFalse(StackRepository.hasStacks(db));
        long revision = LibrarySchema.readLibraryRevision(sql);
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{a.id});
        assertTrue(LibrarySchema.readLibraryRevision(sql)>revision);
        try(Cursor rows=sql.rawQuery("PRAGMA foreign_key_check",null)){assertFalse(rows.moveToFirst());}
    }

    @Test public void largeAlbumAndFolderPreserveCardsCountsAndDeepPages() throws Exception {
        sql.beginTransaction();
        try {
            // 400 stacks of 16 and 400 singletons. The album omits the manual cover
            // in half the stacks. The folder includes it. One stack stays unfolded.
            sql.execSQL("WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<6800)"
                    +" INSERT INTO media(id,uri,name,date_modified,relative_path,folder_key,rating)"
                    +" SELECT n,'content://dense/'||n,'image-'||n,1000+n,'Dense/','Dense',n%6 FROM seq");
            sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at)"
                    +" SELECT id/16,id,0,0 FROM media WHERE id<=6400 AND id%16=0");
            sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id) SELECT id,(id+15)/16 FROM media WHERE id<=6400");
            sql.execSQL("INSERT INTO albums(id,name) VALUES(1,'Mixed')");
            sql.execSQL("INSERT INTO album_items(album_id,media_id) SELECT 1,id FROM media WHERE id>6400 OR id%32<>0");
            sql.execSQL("UPDATE media SET hidden=1 WHERE id=16");
            sql.execSQL("INSERT INTO stack_reconcile(stack_id) VALUES(3)");
            sql.setTransactionSuccessful();
        } finally {sql.endTransaction();}

        for(String mode : List.of("album","folder")) {
            LibraryQuery q = new LibraryQuery();
            q.mode=mode;
            if ("album".equals(mode)) q.id=1;
            else q.folder="primary|Dense";
            q.sort="rating";
            q.grouping="rating";
            q.foldStacks=true;
            List<Long> expected=expectedIds("album".equals(mode),true);
            assertEquals(815,expected.size());
            assertEquals(expected,q.ids(db));
            long[] times=new long[3];
            for(int i=0;i<times.length;i++){
                long start=System.nanoTime();
                List<Long> ids=q.ids(db);
                times[i]=System.nanoTime()-start;
                assertEquals(expected,ids);
            }
            java.util.Arrays.sort(times);
            System.out.println("StackPerf "+mode+" sdk="+android.os.Build.VERSION.SDK_INT+" medianUs="+times[1]/1000);
            assertEquals(expected.size(),q.count(db));
            LibraryQuery.Browse source=q.browse(db);
            Map<Long,StackSelection.Card> cards=new java.util.HashMap<>();
            String projection=source.select("m.id,m.stack_id,cards.visible_count");
            try(Cursor rows=sql.rawQuery(projection,source.args().toArray(new String[0]))){
                assertEquals(expected.size(),rows.getCount());
                while(rows.moveToNext())if(rows.getInt(2)>1){
                    cards.put(rows.getLong(0),new StackSelection.Card(rows.getLong(1),rows.getInt(2)));
                }
            }
            assertEquals(399,cards.size());
            assertEquals(new StackSelection.Card(1L,15),cards.get(1L));
            assertTrue(cards.containsKey("album".equals(mode)?17L:32L));
            assertEquals(q.stackCounts(db,null).size(),cards.size());
            assertEquals(expected.subList(510,560),q.page(db,510,50).stream()
                    .map(item->item.id).collect(java.util.stream.Collectors.toList()));
            assertEquals(q.where(db).args,source.args());
            try(Cursor plan=sql.rawQuery("EXPLAIN QUERY PLAN "+projection,source.args().toArray(new String[0]))){
                while(plan.moveToNext()){
                    String step=plan.getString(3);
                    assertFalse(step,step.contains("CORRELATED LIST SUBQUERY"));
                }
            }
        }
        sql.delete("stack_reconcile",null,null);
        LibraryQuery album = new LibraryQuery();
        album.mode="album";
        album.id=1;
        album.foldStacks=true;
        album.sort="rating";
        album.grouping="rating";
        List<Long> expected=expectedIds(true,false);
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();
            MediaRecyclerView grid=new MediaRecyclerView(activity);
            MediaAdapter adapter=new MediaAdapter(activity);
            grid.setMediaAdapter(adapter);
            activity.setContentView(grid);
            try(PagedGrid pager=new PagedGrid(activity,grid,adapter,ignored->{})){
                pager.load(album);
                idle(pager);
                assertEquals(expected.size(),pager.total);
                assertTrue(pager.hasStackActions());
                assertEquals(6,grid.sectionCount());
                Map<String,Integer> totals=MediaSections.counts(db,album);
                for(var row:grid.recyclerAdapter().getCurrentList()){
                    if(row.header)assertEquals(totals.get(row.key),Integer.valueOf(row.count));
                }
                for(int target : new int[]{0,660}){
                    if(target!=0){pager.seek(target);idle(pager);}
                    int first=expected.indexOf(adapter.getItem(0).id);
                    assertTrue(first<=target && first+adapter.getCount()>target);
                    for(int i=0;i<adapter.getCount();i++){
                        var item=adapter.getItem(i);
                        assertEquals(expected.get(first+i).longValue(),item.id);
                        int count=item.stackId==0?1:item.stackId==1||item.stackId%2==0?15:16;
                        assertEquals(count,item.stackVisibleCount);
                    }
                }
                // Change an off-screen representative without a UI broadcast. The new cover
                // has the same rating and stays near the top. Seeking must rebuild the index.
                long revision=LibrarySchema.readLibraryRevision(sql);
                fixture.stacks.covers(Map.of(398L,6359L),album);
                assertEquals(revision,LibrarySchema.readLibraryRevision(sql));
                pager.seek(0);
                idle(pager);
                idle(pager);
                assertTrue(adapter.getItems().stream().anyMatch(item->item.id==6359L));
                assertFalse(adapter.getItems().stream().anyMatch(item->item.id==6353L));
            }
        }
    }

    private static void idle(PagedGrid pager) throws Exception {
        pager.worker.submit(()->{}).get(30,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static List<Long> expectedIds(boolean album,boolean reconciling) {
        List<Long> ids=new ArrayList<>();
        for(long group=1;group<=400;group++){
            long cover=group*16;
            if(reconciling && group==3){
                for(long id=cover-15;id<=cover;id++)ids.add(id);
            } else {
                boolean filtered=group==1 || (album && group%2==0);
                ids.add(filtered?cover-15:cover);
            }
        }
        for(long id=6401;id<=6800;id++)ids.add(id);
        ids.sort(Comparator.<Long>comparingLong(id->id%6).thenComparingLong(id->id).reversed());
        return ids;
    }
}
