package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Synthetic query costs only. No file I/O, decoding, or device frame timing is included. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class MediaTimeScaleTest {
    private static void seed(SQLiteDatabase sql,int start,int end){
        sql.beginTransaction();
        try{
            sql.execSQL("UPDATE library_settings SET value='1' WHERE [key]='sync_import'");
            String m="CASE WHEN i%20=0 THEN 0 ELSE 1700000000000+(i/500)*60000 END";
            String t="CASE WHEN i%4=0 THEN 1680000000000+i*1000 ELSE 0 END";
            String c="CASE WHEN i%20=0 THEN 0 ELSE 1690000000000+((i*7)%300)*60000 END";
            sql.execSQL("WITH RECURSIVE seq(i) AS (SELECT "+start+" UNION ALL SELECT i+1 FROM seq WHERE i<"+end+")"
                    +" INSERT INTO media(id,uri,name,date_modified,date_taken,date_collected,effective_time,folder_key)"
                    +" SELECT i,'content://times/'||i,'file'||i||'.png',"+m+","+t+","+c+","
                    +" CASE WHEN i%4=0 THEN "+t+" ELSE "+m+" END,'A' FROM seq");
            sql.execSQL("UPDATE library_settings SET value='0' WHERE [key]='sync_import'");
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

    private static String explain(SQLiteDatabase db,String sql,String[] args){
        StringBuilder plan=new StringBuilder();
        try(var c=db.rawQuery("EXPLAIN QUERY PLAN "+sql,args)){
            while(c.moveToNext()){
                var row=c.getString(3);
                if(row.contains("media_live_")||row.contains("TEMP B-TREE")||row.contains("idx_media_stack"))
                    plan.append(row).append("; ");
            }
        }
        return plan.toString();
    }

    @Test public void flatAndDenseIndexesAgreeWithSeekAndWindow()throws Exception{
        var fixture=new StackRepositoryTest();
        fixture.prepare();
        AppDatabase db=fixture.db;
        var sql=db.getWritableDatabase();
        try{
            seed(sql,1,50000);
            measure(db,50000,false);
            seed(sql,50001,100000);
            measure(db,100000,false);
            stack(sql);
            measure(db,60000,true);
        }finally{db.close();}
    }

    private static void measure(AppDatabase db,int expected,boolean folded){
        SQLiteDatabase sql=db.getReadableDatabase();
        for(String sort:List.of("modified","collected","taken","takenModified"))for(boolean up:List.of(false,true)){
            var q=new LibraryQuery();q.sort=sort;q.ascending=up;q.foldStacks=folded;
            var scope=q.indexScope(db,false);
            var source=q.indexBrowse(scope,folded);
            String projection="m.id,"+MediaSections.expression(sort)+(folded?",m.stack_id,cards.visible_count":"");
            String ordered=q.orderedIndexSql(scope,source,projection);
            String[] args=source.args().toArray(new String[0]);
            String plan=explain(sql,ordered,args);
            String kind="rows="+expected+" stacks="+(folded?10000:0)+" sort="+sort+" asc="+up;
            if(!folded){
                assertFalse(kind+" "+plan,plan.contains("TEMP B-TREE"));
                assertTrue(kind+" "+plan,plan.contains("idx_media_live_"));
            }
            long[] ids=new long[expected],cost=new long[3];
            for(int round=0;round<3;round++){
                int n=0;
                long start=System.nanoTime();
                try(var scan=IndexWindow.open(db,ordered,args,null)){
                    while(scan.rows.moveToNext())ids[n++]=scan.rows.getLong(0);
                }
                cost[round]=System.nanoTime()-start;
                assertEquals(expected,n);
            }
            Arrays.sort(cost);
            int anchor=expected-1300;
            var edge=q.page(db,anchor,1).get(0);
            assertEquals(ids[anchor],edge.id);
            long start=System.nanoTime();
            var page=q.pageAfter(db,q.cursorFor(edge),240);
            long pageCost=System.nanoTime()-start;
            assertEquals(240,page.size());
            for(int i=0;i<page.size();i++)assertEquals(ids[anchor+i+1],page.get(i).id);
            System.out.println("TIME364 "+kind+" indexMs="+cost[1]/1e6+" seekMs="+pageCost/1e6+" plan="+plan);
        }
    }
}
