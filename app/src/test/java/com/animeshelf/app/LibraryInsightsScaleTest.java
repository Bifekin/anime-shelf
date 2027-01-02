package com.animeshelf.app;

import android.Manifest;
import android.app.Application;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;
import static com.animeshelf.app.LibraryInsights.Bucket.*;
import static org.junit.Assert.*;

/** Synthetic, indexed DB only. The report runs the same read as the activity on a background thread. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class LibraryInsightsScaleTest {
    private static void seed(SQLiteDatabase sql,int start,int end){
        sql.beginTransaction();
        try{
            sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            sql.execSQL("WITH RECURSIVE seq(i) AS (VALUES("+start+") UNION ALL SELECT i+1 FROM seq WHERE i<"+end+")"
                    +" INSERT INTO media(id,uri,name,is_video,size,date_collected,tag_count,rating,favorite,folder_key)"
                    +" SELECT i,'content://media/external_primary/'||CASE WHEN i>50000 AND i%10=0 THEN 'video' ELSE 'images' END"
                    +"||'/media/'||i,'s'||i,i>50000 AND i%10=0,1048576,CASE WHEN i%40=0 THEN 0 ELSE 1799000000000-(i%400)*86400000 END,"
                    +"i%4,i%6,i%3=0,'A' FROM seq");
            sql.execSQL("INSERT INTO sidecar_jobs(media_id,status) SELECT id,CASE WHEN id%50=0 THEN 'FAILED'"
                    +" WHEN id%20=0 THEN 'CONFLICT' ELSE 'PENDING' END FROM media WHERE id%5=0 AND id>="+start);
            sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            LibrarySchema.bumpLibraryRevision(sql);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    private static void stack(SQLiteDatabase sql){
        sql.beginTransaction();
        try{
            sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at)"
                    +" SELECT id/5,id,0,0 FROM media WHERE id<=50000 AND id%5=0");
            sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order)"
                    +" SELECT id,(id+4)/5,(id-1)%5 FROM media WHERE id<=50000");
            LibrarySchema.bumpStackRevision(sql);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    @Test public void fullGrantReadsAreBoundedWithDenseStacksAndJobs() throws Exception {
        var library=new LibraryDatabaseTest();
        library.setup();
        var app=(Application)library.context;
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO);
        try{
            var db=library.db;
            var sql=db.getWritableDatabase();
            seed(sql,1,50_000);
            measure(db,50_000,0);
            seed(sql,50_001,100_000);
            stack(sql);
            measure(db,100_000,10_000);
        }finally{library.close();}
    }

    private static void measure(AppDatabase db,int count,int stacks)throws Exception{
        var scope=new LibraryQuery().where(db);
        String direct=new IntegrityLibraryAccess(db.appContext()).directMediaSql();
        long[] times=new long[3];
        LibraryInsights.Snapshot data=null;
        for(int i=-1;i<times.length;i++){
            long before=System.nanoTime();
            data=TaskUi.albumReadWorker.submit(()->LibraryInsights.read(db,LibraryInsightsTest.NOW,
                    LibraryInsightsTest.ZONE,new CancellationSignal())).get(30,java.util.concurrent.TimeUnit.SECONDS);
            long us=(System.nanoTime()-before)/1000;
            if(i>=0)times[i]=us;
            System.out.println("insights count="+count+" stacks="+stacks+" round="+i+" us="+us);
            assertEquals(count,data.count(ALL));
            assertEquals((count-50000)/10,data.count(VIDEOS));
            assertEquals(count/4,data.count(UNTAGGED));
            assertEquals(count/40,data.count(TIME_UNKNOWN));
            assertEquals(count/5,data.count(UNSAVED));
            assertEquals(count/50,data.count(FAILED));
            assertEquals(1048576L*count,data.bytes());
            assertEquals(stacks,data.stacks);
            assertEquals(stacks*5,data.count(STACKED));
        }
        Arrays.sort(times);
        System.out.println("insights median-us="+times[1]+" spread-us="+times[0]+".."+times[2]);
        long[] bounds=new long[13];
        for(int i=0;i<12;i++)bounds[i]=data.periods.get(i).start();
        bounds[12]=data.periods.get(11).end();
        String query=LibraryInsights.summarySql(scope.where,direct,bounds,true);
        var plan=new StringBuilder();
        try(var rows=db.getReadableDatabase().rawQuery("EXPLAIN QUERY PLAN "+query,null)){
            while(rows.moveToNext())plan.append(rows.getString(3)).append('\n');
        }
        System.out.println(plan);
        assertTrue(plan.toString(),Arrays.stream(plan.toString().split("\\n")).anyMatch(row->
                (row.startsWith("SEARCH j ")||row.startsWith("SEARCH TABLE sidecar_jobs AS j "))
                        &&row.contains("PRIMARY KEY")));
        assertEquals(count/5,data.query(UNSAVED).count(db));
        assertEquals(stacks*5,data.query(STACKED).count(db));
    }
}
