package com.animeshelf.app;

import android.app.Activity;
import android.database.Cursor;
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
public class QueryScaleTest {
    @Test public void singleStack5000() throws Exception {large(5000);}
    @Test public void singleStack50000() throws Exception {large(50000);}
    private void large(int count)throws Exception{
        StackRepositoryTest fixture=new StackRepositoryTest();fixture.prepare();
        AppDatabase db=fixture.db;
        SQLiteDatabase sql=db.getWritableDatabase();
        sql.beginTransaction();
        try{
            sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            sql.execSQL("WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<"+count+")"
                    +" INSERT INTO media(id,uri,name,date_modified,folder_key,relative_path,width,height,mime,rating)"
                    +" SELECT n,'content://large/'||n,'image-'||n||'.jpg',1700000000000+n,"
                    +" 'Large','Large/',1920,1080,'image/jpeg',n%2 FROM seq");
            sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,2,0,0)");
            sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) SELECT id,1,id FROM media");
            assertEquals(count,android.database.DatabaseUtils.longForQuery(sql,"SELECT count(*) FROM media WHERE stack_id=1",null));
            LibrarySchema.bumpLibraryRevision(sql);LibrarySchema.bumpStackRevision(sql);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();
            MediaRecyclerView grid=new MediaRecyclerView(activity);
            MediaAdapter adapter=new MediaAdapter(activity);grid.setMediaAdapter(adapter);
            try(PagedGrid pager=new PagedGrid(activity,grid,adapter,ignored->{})){
                SearchSpec s=new SearchSpec();s.filters.put("stack","stacked");s.filters.put("rating","1");
                pager.load(s.query());drain(pager);
                assertEquals(1,pager.total);assertEquals(count/2,pager.rawSearchCount());
                assertEquals(1,adapter.getCount());assertEquals(1,adapter.getItem(0).id%2);
                pager.toggleStackExpand(adapter.getItem(0));
                var intent=Shadows.shadowOf(activity).getNextStartedActivity();
                assertNotNull(intent);
                LibraryQuery detail=LibraryQuery.parse(intent.getStringExtra("query"));
                assertEquals(1,detail.matchedStack);assertFalse(detail.canFoldStacks());
                long start=System.nanoTime();
                java.util.concurrent.atomic.AtomicBoolean first=new java.util.concurrent.atomic.AtomicBoolean();
                pager.firstSearchPage=rows->{
                    first.set(true);
                    assertFalse(pager.ready());
                    assertTrue(rows.size()<=96);assertEquals(count-1,rows.get(0).id);
                    System.out.println("PLAN53 single"+count+" prefixMs="+(System.nanoTime()-start)/1e6);
                };
                pager.load(detail);
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(60);
                while(!pager.ready()&&System.nanoTime()<deadline){
                    Shadows.shadowOf(Looper.getMainLooper()).idle();
                    if(!pager.ready())Thread.sleep(2);
                }
                assertTrue(first.get());assertTrue(pager.ready());
                System.out.println("PLAN53 single"+count+" fullMs="+(System.nanoTime()-start)/1e6);
                assertEquals(count/2,pager.total);
                assertTrue(adapter.getCount()<=240);
                pager.seek(count/2-1);drain(pager);
                assertTrue(adapter.getCount()<=PagedGrid.MAX_INLINE_DISPLAY);
                assertTrue(adapter.getItems().stream().allMatch(row->row.id%2==1));
                assertTrue(adapter.getItems().stream().anyMatch(row->row.id==1));
            }
        }
    }

    @Test public void reverseIndexCostAndPlan(){
        try(SQLiteDatabase db=SQLiteDatabase.create(null)){
            for(boolean indexed:new boolean[]{false,true}){
                db.execSQL("CREATE TABLE grams(gram TEXT NOT NULL,media_id INTEGER NOT NULL,PRIMARY KEY(gram,media_id)) WITHOUT ROWID");
                if(indexed)db.execSQL("CREATE INDEX reverse_gram ON grams(media_id)");
                long start=System.nanoTime();
                db.execSQL("WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM n WHERE x<50000)"
                        +" INSERT INTO grams SELECT '词'||x%100,x FROM n");
                double write=(System.nanoTime()-start)/1e6;
                String plan;
                try(Cursor c=db.rawQuery("EXPLAIN QUERY PLAN DELETE FROM grams WHERE media_id=95",null)){
                    assertTrue(c.moveToFirst());plan=c.getString(3);
                }
                assertTrue(plan,plan.contains(indexed?"SEARCH":"SCAN"));
                long bytes=(android.database.DatabaseUtils.longForQuery(db,"PRAGMA page_count",null)
                        -android.database.DatabaseUtils.longForQuery(db,"PRAGMA freelist_count",null))*db.getPageSize();
                start=System.nanoTime();
                for(int i=1;i<=100;i++)db.execSQL("DELETE FROM grams WHERE media_id=?",new Object[]{i});
                System.out.println("PLAN53 reverse="+indexed+" bytes="+bytes+" insertMs="+write+" deleteMs="+(System.nanoTime()-start)/1e6+" "+plan);
                db.execSQL("DROP TABLE grams");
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
