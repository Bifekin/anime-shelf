package com.animeshelf.app;

import android.database.DatabaseUtils;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;
import static com.animeshelf.app.GlobalSearch.Category.*;
import static org.junit.Assert.*;

/** Synthetic, isolated host measurements. Does not measure phone frame timing or inference. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class FeatureScaleTest {
    final FeatureSearchTest f=new FeatureSearchTest();
    @Before public void start()throws Exception{f.start();}
    @After public void close(){f.close();}
    @Test public void large()throws Exception{run(100000,22);}
    @Test public void medium()throws Exception{run(50000,12);}
    @Test public void small()throws Exception{run(10000,8);}
    long pages(){
        return DatabaseUtils.longForQuery(f.sql,"PRAGMA page_size",null)
                *(DatabaseUtils.longForQuery(f.sql,"PRAGMA page_count",null)
                -DatabaseUtils.longForQuery(f.sql,"PRAGMA freelist_count",null));
    }
    static double ms(long since){return (System.nanoTime()-since)*1e-6;}
    void run(int n,int width)throws Exception{
        TaskUi.interactionWorker.submit(()->{
            measure(n,width);
            return null;
        }).get(10,java.util.concurrent.TimeUnit.MINUTES);
    }
    private void measure(int n,int width)throws Exception{
        var db=f.sql;
        db.beginTransaction();
        try{
            db.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            f.media(n);
            db.execSQL("UPDATE media SET rating=5 WHERE id<=100");
            int[] features=new int[width];
            int next=0,role=0,artist=0;
            for(var item:f.lex.words){
                if(item.id==61||item.id==1564)continue;
                if(AssistRank.selectable(item)&&next<Math.min(width,18)-1)features[next++]=item.id;
                if(width==22&&AssistRank.role(item)&&role++<3)features[18+role-1]=item.id;
                if(width==22&&AssistRank.artist(item)&&artist++==0)features[21]=item.id;
            }
            assertEquals(Math.min(width,18)-1,next);
            features[next]=61;
            f.recognize(1,n-100,features);
            features[next]=1564;
            f.recognize(n-99,n,features);
            db.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            if(n==100000){
                db.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) SELECT id/5,id,0,0 FROM media WHERE id%5=0 AND id<=50000");
                db.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) SELECT id,1+(id-1)/5,(id-1)%5 FROM media WHERE id<=50000");
            }
            if(n==100000)assertEquals(50000,f.count("media WHERE stack_id>0"));
            LibrarySchema.bumpLibraryRevision(db);LibrarySchema.bumpStackRevision(db);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        var cold=f.request("蓝发",MODEL_FEATURES);
        var rare=f.request("blue hairband",MODEL_FEATURES);
        var narrow=f.request("蓝发",MODEL_FEATURES);narrow.filters.put("rating","5");
        var standard=f.request(n+".jpg",FILES);
        double[] ordinary=new double[35];
        for(int i=0;i<35;i++){
            long start=System.nanoTime();assertFalse(standard.raw(f.fixture.db,f.stop).isEmpty());ordinary[i]=ms(start);
        }
        report(n,"ordinaryBefore",ordinary);
        for(int batch:new int[]{32,64,128}){
            FeatureIndex.clear(db);
            long before=pages(),t=System.nanoTime();
            String gen=FeatureIndex.build(f.store,f.lex,f.stop,null,batch);
            double time=ms(t);
            assertTrue(FeatureIndex.ready(db,gen));
            long count=f.count("feature_posting");
            System.out.println("FS "+n+" width="+width+" batch="+batch+" rows="+count+" bytes="+(pages()-before)+" build="+time);
            assertEquals((long)n*width,count);
        }
        assertEquals(n-100,cold.raw(f.fixture.db,f.stop).size());
        if(n==100000)assertEquals(59900,cold.query().ids(f.fixture.db).size());
        for(var spec:List.of(rare,narrow,cold)){
            var sql=spec.compile(f.fixture.db,f.stop);
            try(var rows=db.rawQuery("EXPLAIN QUERY PLAN SELECT m.id FROM media m NOT INDEXED WHERE "+sql.where,
                    sql.args.toArray(new String[0]))){
                while(rows.moveToNext()){
                    String line=rows.getString(3);
                    if(line.contains("posting")||line.contains("SCAN p")||line.contains("SEARCH p "))System.out.println("FS plan "+line);
                    assertFalse(line.startsWith("SCAN p ")||line.contains("SCAN feature_posting"));
                }
            }
        }
        for(int round=0;round<3;round++){
            double[] light=new double[35],subset=new double[35],dict=new double[35];
            for(int i=0;i<35;i++){
                long start=System.nanoTime();
                assertEquals(1,f.lex.findNormalized("blue hair",256,f.stop).ids().length);
                dict[i]=ms(start);
                start=System.nanoTime();var ids=rare.raw(f.fixture.db,f.stop);light[i]=ms(start);
                assertEquals(100,ids.size());assertTrue(ids.stream().allMatch(id->id>n-100));
                start=System.nanoTime();assertFalse(standard.raw(f.fixture.db,f.stop).isEmpty());ordinary[i]=ms(start);
                start=System.nanoTime();ids=narrow.raw(f.fixture.db,f.stop);subset[i]=ms(start);
                assertEquals(100,ids.size());assertTrue(ids.stream().allMatch(id->id<=100));
            }
            report(n,"dictionary",dict);report(n,"ordinaryAfter",ordinary);report(n,"rare",light);report(n,"narrow",subset);
            long hot=System.nanoTime();assertEquals(n-100,cold.raw(f.fixture.db,f.stop).size());
            System.out.println("FS "+n+" hot="+ms(hot));
        }
        for(int size:new int[]{1,100,1000,10000}){
            long start=System.nanoTime();
            db.execSQL("UPDATE "+f.store.engine.table+" SET model='retired-"+size+"' WHERE media_id<="+size);
            double mark=ms(start);assertEquals(size,f.count("feature_state WHERE status=0"));
            start=System.nanoTime();FeatureIndex.ensure(f.store,f.lex,f.stop,null);
            System.out.println("FS "+n+" invalidated="+size+" mark="+mark+" build="+ms(start));
            assertEquals((long)(n-size)*width,f.count("feature_posting"));
        }
    }
    static void report(int n,String name,double[] times){
        double[] sample=Arrays.copyOfRange(times,5,times.length);
        Arrays.sort(sample);
        System.out.printf(Locale.ROOT,"FS %d %s p50=%.3f p95=%.3f range=%.3f..%.3f%n",
                n,name,(sample[14]+sample[15])/2,sample[28],sample[0],sample[29]);
    }
}
