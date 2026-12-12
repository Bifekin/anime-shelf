package com.animeshelf.app;

import android.app.Activity;
import android.database.sqlite.SQLiteDatabase;
import android.os.Looper;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;

/** Check work and output sizes independently of the speed of the host running Robolectric. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class DenseStackPerformanceTest {
    private static final int IMAGES=50_000, GROUPS=10_000;

    private static void seed(SQLiteDatabase sql) {
        sql.beginTransaction();
        try {
            sql.execSQL("UPDATE library_settings SET value='1' WHERE [key]='sync_import'");
            sql.execSQL("WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<50000)"
                    +" INSERT INTO media(id,uri,name,date_modified,folder_key,relative_path,width,height,mime)"
                    +" SELECT n,'content://scale/'||n,'image-'||n||'.jpg',1700000000000+n*60000,"
                    +" 'Dense/F'||((n-1)/50),'Dense/F'||((n-1)/50)||'/',1920,1080,'image/jpeg' FROM seq");
            sql.execSQL("INSERT INTO albums(id,name) VALUES(1,'All'),(2,'Partial')");
            sql.execSQL("INSERT INTO album_items(album_id,media_id) SELECT 1,id FROM media");
            sql.execSQL("INSERT INTO album_items(album_id,media_id) SELECT 2,id FROM media WHERE id%10<>0");
            sql.execSQL("UPDATE library_settings SET value='0' WHERE [key]='sync_import'");
            sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at)"
                    +" SELECT id/5,id,0,0 FROM media WHERE id%5=0");
            sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order)"
                    +" SELECT id,(id+4)/5,(id-1)%5 FROM media");
            LibrarySchema.bumpLibraryRevision(sql);
            LibrarySchema.bumpStackRevision(sql);
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
    }

    @Test public void ordinaryFirstPageCost() throws Exception { firstPage("empty"); }
    @Test public void disabledFirstPageCost() throws Exception { firstPage("off"); }
    @Test public void halfFirstPageCost() throws Exception { firstPage("half"); }
    @Test public void fullFirstPageCost() throws Exception { firstPage("full"); }

    private void firstPage(String stage) throws Exception {
        StackRepositoryTest fixture=new StackRepositoryTest();
        fixture.prepare();
        AppDatabase db=fixture.db;
        SQLiteDatabase sql=db.getWritableDatabase();
        seed(sql);
        sql.execSQL("WITH RECURSIVE seq(n) AS (SELECT 3 UNION ALL SELECT n+1 FROM seq WHERE n<503)"
                +" INSERT INTO albums(id,name) SELECT n,'A'||n FROM seq");
        sql.execSQL("INSERT INTO album_items(album_id,media_id) SELECT 3+id%501,id FROM media");
        OriginStore origin=new OriginStore(db);
        if("off".equals(stage))origin.save(origin.config(),new org.json.JSONObject().put("enabled",false));
        if("half".equals(stage)||"full".equals(stage)){
            sql.execSQL("INSERT INTO media_origin SELECT id,'x',1,'',0,id FROM media WHERE id%2=0");
        }
        if("full".equals(stage)){
            sql.execSQL("INSERT INTO media_origin SELECT id,'pixiv',2,'',0,id FROM media WHERE id%2=1 AND id<49900");
        }
        measure(db,stage);
    }

    private static void measure(AppDatabase db,String stage){
        OriginStore.Probe counters=new OriginStore.Probe();
        OriginStore.probe=counters;
        try{
            for(String mode:List.of("album","folder")){
                LibraryQuery q=new LibraryQuery();
                q.mode=mode;
                q.id=1;
                q.sort="modified";
                q.folder="primary|Dense";
                q.descendants=q.foldStacks=true;
                var source=q.browse(db);
                assertFalse(source.select("m.id").contains("media_origin"));
                long[] ns=new long[30];
                for(int round=-2;round<ns.length;round++){
                    long start=System.nanoTime();
                    var rows=q.page(db,0,240);
                    if(round>=0)ns[round]=System.nanoTime()-start;
                    assertEquals(240,rows.size());
                    assertEquals(IMAGES,rows.get(0).id);
                }
                java.util.Arrays.sort(ns);
                System.out.println("PLAN45 "+stage+" "+mode+" p50_ms="+(ns[14]+ns[15])/2e6+" p95_ms="+ns[28]/1e6);
            }
            assertEquals(0,counters.reads.get());
            assertEquals(0,counters.matched.get());
            assertEquals(0,counters.writes.get());
            assertEquals(0,counters.invalidations.get());
        }finally{OriginStore.probe=null;}
    }

    @Test public void fiftyThousandImagesProduceOnlyVisibleIndexRows() throws Exception {
        StackRepositoryTest fixture=new StackRepositoryTest();
        fixture.prepare();
        AppDatabase db=fixture.db;
        SQLiteDatabase sql=db.getWritableDatabase();
        seed(sql);
        LibraryQuery album=new LibraryQuery();
        album.mode="album";
        album.id=1;
        album.sort="modified";
        album.foldStacks=true;
        LibraryQuery folder=new LibraryQuery();
        folder.mode="folder";
        folder.folder="primary|Dense";
        folder.descendants=true;
        folder.foldStacks=true;
        LibraryQuery partial=LibraryQuery.parse(album.json());
        partial.id=2;

        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();
            MediaRecyclerView grid=new MediaRecyclerView(activity);
            MediaAdapter adapter=new MediaAdapter(activity);
            grid.setMediaAdapter(adapter);
            activity.setContentView(grid);
            try(PagedGrid pager=new PagedGrid(activity,grid,adapter,ignored->{})){
                pager.onLoadError(error->{throw new AssertionError(error);});
                for(LibraryQuery query:List.of(folder,partial,album)){
                    assertCardRows(db,query,false);
                    pager.load(query);
                    PagedGrid.ScrollIndex cold=drain(pager);
                    assertEquals(GROUPS,cold.size());
                    assertEquals(GROUPS,cold.stacks.size());
                    assertEquals(query==partial?45_000:IMAGES,cold.size()+cold.stackExtras);
                    assertEquals(GROUPS,cold.sectionCounts.values().stream().mapToInt(Integer::intValue).sum());
                    assertEquals(query==partial?IMAGES-4:IMAGES,cold.idAt(0));
                    assertEquals(query==partial?4:5,adapter.getItem(0).stackVisibleCount);
                    pager.load(query);
                    PagedGrid.ScrollIndex warm=drain(pager);
                    assertSame(cold.ids,warm.ids);
                    assertNotSame(cold.formattedAnchorCache,warm.formattedAnchorCache);
                }
                pager.expandAllInlineStacks();
                drain(pager);
                assertEquals(IMAGES,pager.displayedTotal());
                for(int target:new int[]{9500,350,7200,9999}){
                    pager.seek(target);
                    drain(pager);
                    assertTrue(adapter.getCount()<=PagedGrid.MAX_INLINE_DISPLAY);
                    assertTrue(adapter.getItems().stream().anyMatch(row->row.id==(GROUPS-target)*5L));
                    assertEquals(adapter.getCount(),adapter.getItems().stream().map(row->row.id).distinct().count());
                    assertEquals(0,adapter.getCount()%5);
                }
                // Keep all 10,000 groups, freeing one singleton from each of them.
                sql.beginTransaction();
                try {
                    sql.execSQL("DELETE FROM media_stack_items WHERE media_id%5=1");
                    LibrarySchema.bumpStackRevision(sql);
                    sql.setTransactionSuccessful();
                } finally {
                    sql.endTransaction();
                }
                assertCardRows(db,album,true);
                pager.load(album);
                PagedGrid.ScrollIndex mixed=drain(pager);
                assertEquals(GROUPS*2,mixed.size());
                assertEquals(IMAGES,mixed.size()+mixed.stackExtras);
                assertEquals(4,adapter.getItem(0).stackVisibleCount);
                assertEquals(1,adapter.getItem(1).stackVisibleCount);
            }
        }
    }

    private static void assertCardRows(AppDatabase db,LibraryQuery query,boolean mixed){
        LibraryQuery.Browse browse=query.browse(db);
        try(var rows=db.getReadableDatabase().rawQuery(browse.select("m.id,cards.visible_count")
                +" ORDER BY "+query.order(),browse.args().toArray(new String[0]))){
            assertEquals(mixed?2*GROUPS:GROUPS,rows.getCount());
            for(int i=GROUPS;i>0;i--){
                boolean filtered="album".equals(query.mode)&&query.id==2&&i%2==0;
                assertTrue(rows.moveToNext());
                assertEquals(5L*i-(filtered?4:0),rows.getLong(0));
                assertEquals(mixed||filtered?4:5,rows.getInt(1));
                if(mixed){
                    assertTrue(rows.moveToNext());
                    assertEquals(5L*i-4,rows.getLong(0));
                    assertEquals(1,rows.getInt(1));
                }
            }
        }
    }

    private static PagedGrid.ScrollIndex drain(PagedGrid pager) throws Exception {
        // A seek requested during adjacent-page prefetch is queued by that page's UI callback.
        // Allow exactly one handoff back to the worker, within the original timeout.
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(60);
        for(int pass=0;pass<2;pass++){
            pager.worker.submit(()->{}).get(deadline-System.nanoTime(),TimeUnit.NANOSECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            if(!pager.waitingForSeek())break;
        }
        assertTrue(pager.ready());
        assertFalse(pager.waitingForSeek());
        return ReflectionHelpers.getField(pager,"index");
    }
}
