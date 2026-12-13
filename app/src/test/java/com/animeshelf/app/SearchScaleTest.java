package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class SearchScaleTest {
    static AppDatabase seed(int dataset)throws Exception{
        var fixture=new StackRepositoryTest();
        fixture.prepare();
        var db=fixture.db;
        SQLiteDatabase sql=db.getWritableDatabase();
        int size=dataset==3?100000:50000;
        int group=dataset==2?4:5;
        sql.beginTransaction();
        try{
            sql.execSQL("UPDATE library_settings SET value='1' WHERE [key]='sync_import'");
            sql.execSQL("WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<"+size+")"
                    +" INSERT INTO media(id,uri,name,date_modified,folder_key,relative_path,width,height,mime,rating)"
                    +" SELECT n,'content://test/'||n,'测试'||CASE WHEN n=62 THEN '稀有' ELSE '' END||n||'.jpg',1700000000000+n,"
                    +" 'Dense/F'||((n-1)%50000/50),'Dense/F'||((n-1)%50000/50)||'/',1920,1080,'image/jpeg',5 FROM seq");
            sql.execSQL("INSERT INTO albums(id,name) VALUES(1,'All'),(2,'Partial')");
            sql.execSQL("WITH RECURSIVE seq(n) AS (SELECT 3 UNION ALL SELECT n+1 FROM seq WHERE n<600)"
                    +" INSERT INTO albums(id,name,is_smart,rule_json) SELECT n,'Album'||n,n>500,? FROM seq",
                    new Object[]{"{\"conditions\":[{\"field\":\"rating\",\"op\":\"eq\",\"value\":\"5\"}]}"});
            sql.execSQL("INSERT INTO album_items(album_id,media_id) SELECT 1,id FROM media");
            sql.execSQL("INSERT INTO album_items(album_id,media_id) SELECT 2,id FROM media WHERE id%5 IN(1,3)");
            sql.execSQL("INSERT INTO album_items(album_id,media_id) SELECT 3+id%498,id FROM media");
            sql.execSQL("UPDATE library_settings SET value='0' WHERE [key]='sync_import'");
            if(dataset!=0){
                sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at)"
                        +" SELECT id/"+group+",id,0,0 FROM media WHERE id%"+group+"=0 AND id<="+group*10000);
                sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order)"
                        +" SELECT id,1+(id-1)/"+group+",(id-1)%"+group+" FROM media WHERE id<="+group*10000);
            }
            LibrarySchema.bumpLibraryRevision(sql);
            LibrarySchema.bumpStackRevision(sql);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        GlobalSearch.syncBigrams(db);
        return db;
    }

    static void measure(AppDatabase db,int d,String stage){
        LibraryQuery album=new LibraryQuery();
        album.mode="album";album.id=1;album.foldStacks=true;album.sort="modified";
        int n=d==1||d==2?30:3;
        int expected=new int[]{50000,10000,20000,60000}[d];
        assertEquals(expected,album.count(db));
        long[] samples=new long[n];
        for(int i=-1;i<n;i++){
            long start=System.nanoTime();
            var rows=album.page(db,0,72);
            if(i>=0)samples[i]=System.nanoTime()-start;
            assertEquals(72,rows.size());
            assertEquals(d==3?100000:50000,rows.get(0).id);
        }
        report(d,stage,samples);
    }
    static void report(int d,String stage,long[] values){
        Arrays.sort(values);
        int n=values.length;
        System.out.println("PLAN53 D"+d+" "+stage+" n="+n+" p50="+values[(n-1)/2]/1e6
                +" p95="+values[(int)Math.ceil(n*.95)-1]/1e6+" max="+values[n-1]/1e6);
    }
    private void run(int d)throws Exception{
        var db=seed(d);
        measure(db,d,"album72");
        long t=System.nanoTime();
        var found=GlobalSearch.summaries(db,"稀有");
        assertEquals(Integer.valueOf(1),found.get(GlobalSearch.Category.FILES));
        LibraryQuery snap=GlobalSearch.snapshot(db,"稀有",found.keySet());
        snap.foldStacks=true;
        assertEquals(List.of(62L),snap.ids(db));
        report(d,"manualRare",new long[]{System.nanoTime()-t});
        GlobalSearch.discardSnapshot(db,snap.rule);
        SearchSpec spec=new SearchSpec();
        spec.term="稀有";
        long[] live=new long[d==1||d==2?30:3];
        for(int i=-1;i<live.length;i++){
            t=System.nanoTime();
            assertEquals(List.of(62L),spec.query().ids(db));
            if(i>=0)live[i]=System.nanoTime()-t;
        }
        report(d,"liveRareIds",live);
        if(d==1){
            LibraryQuery query=spec.query();
            LibraryQuery.Browse source=query.browse(db);
            try(var plan=db.getReadableDatabase().rawQuery("EXPLAIN QUERY PLAN "+source.select("m.id")+" ORDER BY "+query.order(),source.args().toArray(new String[0]))){
                StringJoiner steps=new StringJoiner(" / ");
                while(plan.moveToNext())steps.add(plan.getString(3));
                System.out.println("PLAN53 rarePlan "+steps);
            }
        }
        spec.term="测试";
        t=System.nanoTime();
        List<Long> all=spec.query().ids(db);
        report(d,"liveAllIds",new long[]{System.nanoTime()-t});
        assertEquals(new int[]{50000,10000,20000,60000}[d],all.size());
        assertEquals(d==3?100000L:50000L,all.get(0).longValue());
        if(d==1||d==2){
            for(int percent:new int[]{95,15,85,25,95}){
                int offset=all.size()*percent/100;
                assertEquals(all.subList(offset,offset+72),spec.query().page(db,offset,72).stream()
                        .map(m->m.id).collect(java.util.stream.Collectors.toList()));
            }
        }
        if(d==1)verifyMembers(db);
        if(d==0){
            var sql=db.getWritableDatabase();
            sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,50000,0,0)");
            sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) SELECT id,1,id-1 FROM media");
            LibrarySchema.bumpStackRevision(sql);
            assertEquals(List.of(50000L),spec.query().ids(db));
        }
        assertEquals(0,db.getReadableDatabase().compileStatement("SELECT count(*) FROM global_search_media").simpleQueryForLong());
    }

    private static void verifyMembers(AppDatabase db){
        SQLiteDatabase sql=db.getWritableDatabase();
        long[] tags=new long[6];
        for(int i=1;i<=5;i++){
            tags[i]=db.createTag("Member"+i);
            sql.execSQL("INSERT INTO media_tags(media_id,tag_id) SELECT id,"+tags[i]+" FROM media WHERE id%5="+(i%5));
        }
        SearchSpec s=new SearchSpec();
        s.term="不存在";
        assertTrue(s.query().ids(db).isEmpty());
        s.term="";
        for(int[] subset:new int[][]{{5},{2},{1,3},{2,5},{1,2,3,4,5}}){
            s.filters.clear();
            s.filters.put("any","1");
            for(int slot:subset)s.filters.put("tag:"+tags[slot],"Member"+slot);
            var raw=s.raw(db,new android.os.CancellationSignal());
            assertEquals(10000*subset.length,raw.size());
            var ids=s.query().ids(db);
            assertEquals(10000,ids.size());
            // A matching cover wins, otherwise the earliest positive modification date wins.
            if(Arrays.equals(subset,new int[]{1,3})){
                var members=new StackRepository(db).expandedGroups(List.of(1L),s.query()).get(1L);
                assertEquals(Set.of(1L,3L),new HashSet<>(members.stream().map(m->m.id).collect(java.util.stream.Collectors.toList())));
                var frozen=GlobalSearch.snapshotIds(db,raw);
                frozen.foldStacks=true;frozen.sort=s.sort;frozen.ascending=s.ascending;
                assertEquals(ids,frozen.ids(db));
                assertEquals(20000,new StackRepository(db).expand(ids,java.util.stream.LongStream.rangeClosed(1,10000).boxed()
                        .collect(java.util.stream.Collectors.toList()),frozen).size());
                GlobalSearch.discardSnapshot(db,frozen.rule);
            }
            int representative=subset[subset.length-1]==5?5:subset[0];
            for(int i=0;i<10000;i++)assertEquals((9999-i)*5L+representative,ids.get(i).longValue());
            assertEquals(ids.subList(9000,9072),s.query().page(db,9000,72).stream().map(m->m.id).collect(java.util.stream.Collectors.toList()));
        }
        s.filters.clear();
        s.filters.put("tag:"+tags[1],"one");s.filters.put("tag:"+tags[2],"two");
        assertTrue(s.query().ids(db).isEmpty());
        s.filters.clear();
        sql.execSQL("UPDATE media SET name='Member2.jpg' WHERE id%5=2");
        sql.execSQL("INSERT INTO albums(id,name) VALUES(601,'Member2')");
        sql.execSQL("INSERT INTO album_items(album_id,media_id) SELECT 601,id FROM media WHERE id%5=2");
        s.term="Member2";
        assertEquals(10000,s.raw(db,new android.os.CancellationSignal()).size());
        assertEquals(10000,s.query().ids(db).size());
    }
    @Test public void d0()throws Exception{run(0);}
    @Test public void d1()throws Exception{run(1);}
    @Test public void d2()throws Exception{run(2);}
    @Test public void d3()throws Exception{run(3);}
}
