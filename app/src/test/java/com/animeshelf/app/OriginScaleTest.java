package com.animeshelf.app;

import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class OriginScaleTest {
    private AppDatabase db;
    private SQLiteDatabase sql;
    private OriginStore store;

    @Before public void prepare() throws Exception {
        StackRepositoryTest f=new StackRepositoryTest();
        f.prepare();
        db=f.db;
        sql=db.getWritableDatabase();
        store=new OriginStore(db);
    }

    @Test public void stableScanDoesNoOriginWork() throws Exception {
        List<Models.MediaItem> input=new ArrayList<>();
        for(int i=0;i<256;i++){
            java.io.File file=new java.io.File(db.context().getFilesDir(),"image"+i+".jpg");
            java.nio.file.Files.write(file.toPath(),new byte[]{1,2,3,4});
            var m=new Models.MediaItem();
            m.name=file.getName();m.uri=file.toURI().toASCIIString();m.path=file.getPath();
            m.volume="primary";m.relativePath="Art/";m.mime="image/jpeg";
            m.size=file.length();m.dateModified=file.lastModified();
            input.add(m);
        }
        long[][] times=new long[2][7];
        for(int round=-1;round<times[0].length;round++){
            for(int test=0;test<2;test++){
                int mode=(test+round+1)%2;
                store.save(store.config(),new JSONObject().put("enabled",mode==1));
                sql.delete("media",null,null);
                MediaScanner scanner=new MediaScanner(db.context(),db);
                OriginStore.Probe probe=new OriginStore.Probe();
                OriginStore.probe=probe;
                try{
                    long start=System.nanoTime();
                    for(int i=0;i<256;i+=128)assertEquals(128,scanner.indexBatch(input.subList(i,i+128),1L));
                    if(round>=0)times[mode][round]=System.nanoTime()-start;
                    assertEquals(mode*256,probe.matched.get());
                    long reads=probe.reads.get();
                    for(int i=0;i<256;i+=128)assertEquals(128,scanner.indexBatch(input.subList(i,i+128),2L));
                    assertEquals(reads,probe.reads.get());
                    assertEquals(mode*256,probe.matched.get());
                    assertEquals(0,probe.writes.get());
                    assertEquals(0,scanner.mediaOpenCount.get());
                    assertEquals(0,scanner.metadataSidecarReads);
                }finally{OriginStore.probe=null;}
            }
        }
        Arrays.sort(times[0]);Arrays.sort(times[1]);
        System.out.println("PLAN45 scan256 off_ms="+times[0][3]/1e6+" on_ms="+times[1][3]/1e6);
    }

    @Test public void longNamesBoundedGlobsAndCrossVolumeExclusions() throws Exception {
        var rules=new JSONArray();
        for(int i=0;i<200;i++){
            rules.put(new OriginRules.Rule("glob","*word"+i+"_*",i%2==0?"x":"pixiv",false,true).json());
        }
        var batch=new OriginRules(new JSONObject().put("rules",rules).toString()).new Batch(db.context());
        String deep="path/".repeat(100);
        assertNull(batch.match("primary",deep,"z".repeat(4096)+".png",Set.of()));
        assertEquals(OriginRules.CONFLICT,batch.match("primary",deep,"word0_word1_.png",Set.of()).state());
    }

    private void seed(int total){
        sql.beginTransaction();
        try{
            sql.execSQL("UPDATE library_settings SET value='1' WHERE [key]='sync_import'");
            sql.execSQL("WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<"+total+")"
                    +" INSERT INTO media(id,uri,name,volume,folder_key,relative_path,date_modified)"
                    +" SELECT n,'test:'||n,'file-'||n||'.jpg','primary','Art/F'||((n-1)/50),"
                    +" 'Art/F'||((n-1)/50)||'/',1700000000000+n FROM seq");
            sql.execSQL("UPDATE library_settings SET value='0' WHERE [key]='sync_import'");
            sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at)"
                    +" SELECT id/5,id,0,0 FROM media WHERE id<=50000 AND id%5=0");
            sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order)"
                    +" SELECT id,(id+4)/5,(id-1)%5 FROM media WHERE id<=50000");
            LibrarySchema.bumpLibraryRevision(sql);
            LibrarySchema.bumpStackRevision(sql);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
    private LibraryQuery source(String key){
        SmartRule rule=new SmartRule();
        rule.conditions.add(new SmartRule.Condition("origin","in","[\""+key+"\"]"));
        LibraryQuery q=new LibraryQuery();
        q.mode="smart";
        q.foldStacks=true;
        q.rule=rule.toJson();
        return q;
    }
    @Test public void sparsePopularUnknownPlansAndFoldedCardinality(){
        seed(100000);
        LibraryQuery ordinary=new LibraryQuery();
        ordinary.foldStacks=true;
        String baseline=ordinary.browse(db).select("m.id");
        assertFalse(baseline.contains("media_origin"));
        assertEquals(60000,source("unknown").count(db));
        sql.execSQL("INSERT INTO media_origin SELECT id,CASE WHEN id%250=0 THEN 'x' ELSE 'pixiv' END,2,'',1,id"
                +" FROM media WHERE id%2=0");
        assertEquals(35000,source("unknown").count(db));
        assertEquals(34800,source("pixiv").count(db));
        assertEquals(400,source("x").count(db));
        for(String key:List.of("x","pixiv","unknown")){
            LibraryQuery q=source(key);
            var browse=q.browse(db);
            List<String> plan=new ArrayList<>();
            try(Cursor c=sql.rawQuery("EXPLAIN QUERY PLAN "+browse.select("m.id")+" ORDER BY "+q.order(),
                    browse.args().toArray(new String[0]))){
                while(c.moveToNext())plan.add(c.getString(c.getColumnCount()-1));
            }
            assertTrue(plan.toString(),plan.stream().anyMatch(t->t.contains("media_origin")||t.contains("origin_by_platform")));
            if(!key.equals("unknown"))assertTrue(plan.toString(),plan.stream().anyMatch(t->t.contains("origin_by_platform")));
            assertEquals(q.count(db),q.ids(db).size());
            var rows=q.page(db,0,240);
            assertEquals(240,rows.size());
            for(var row:rows)assertTrue(key.equals("unknown")?row.id%2!=0:key.equals("x")?row.id%250==0:row.id%2==0&&row.id%250!=0);
            System.out.println("PLAN45 "+key+" "+String.join(" | ",plan));
        }
        sql.execSQL("INSERT INTO media_origin SELECT id,'other',1,'',0,id FROM media WHERE id%2=1 AND id<99900");
        assertEquals(50,source("unknown").count(db));
        assertEquals(baseline,ordinary.browse(db).select("m.id"));
        assertEquals(60000,ordinary.count(db));
        assertEquals(100000,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM media",null));
    }

    private void timing(String stage,LibraryQuery query){
        long[] ns=new long[30];
        for(int i=-2;i<ns.length;i++){
            long start=System.nanoTime();
            var page=query.page(db,0,240);
            if(i>=0)ns[i]=System.nanoTime()-start;
            assertEquals(240,page.size());
        }
        Arrays.sort(ns);
        System.out.println("PLAN45 "+stage+" p50_ms="+(ns[14]+ns[15])/2e6+" p95_ms="+ns[28]/1e6);
    }

    @Test public void equalTagAndOriginScopesAndConcurrentFill() throws Exception {
        seed(10000);
        long id=db.createTag("Local");
        sql.execSQL("INSERT INTO media_tags(media_id,tag_id) SELECT id,? FROM media WHERE id%10=0",new Object[]{id});
        sql.execSQL("INSERT INTO media_origin SELECT id,'x',1,'',0,id FROM media WHERE id%10=0");
        LibraryQuery tag=new LibraryQuery();
        tag.mode="tag";tag.id=id;tag.foldStacks=true;
        LibraryQuery origin=source("x");
        assertEquals(tag.ids(db),origin.ids(db));
        timing("tag1000",tag);
        timing("source1000",origin);
        store.save(store.config(),new JSONObject().put("rules",new JSONArray()
                .put(new OriginRules.Rule("prefix","file-","pixiv",false,true).json())));
        var task=new OriginHistory(store,store.config(),"",true,false);
        task.run(false,null,()->false,k->{});
        LibraryQuery all=new LibraryQuery();
        all.foldStacks=true;
        timing("idle10k",all);
        var started=new java.util.concurrent.CountDownLatch(1);
        var job=OriginHistory.worker.submit(()->{
            task.run(true,null,()->false,n->started.countDown());
            return null;
        });
        try{
            assertTrue(started.await(20,java.util.concurrent.TimeUnit.SECONDS));
            timing("concurrent10k",all);
            job.get(120,java.util.concurrent.TimeUnit.SECONDS);
        }finally{job.cancel(true);}
        assertEquals(9000,task.written);
        assertEquals(tag.ids(db),origin.ids(db));
    }

    @Test public void rulesAndBoundedBackfill() throws Exception {
        seed(10000);
        for(int n:new int[]{0,20,200}){
            JSONArray rules=new JSONArray();
            for(int i=0;i<n;i++)rules.put(new OriginRules.Rule("folder","primary|Art/F"+i,"pixiv",true,true).json());
            store.save(store.config(),new JSONObject().put("rules",rules));
            var scan=new OriginHistory(store,store.config(),"",true,true);
            long start=System.nanoTime();
            scan.run(false,null,()->false,k->{});
            assertEquals(n*50,scan.automatic);
            assertTrue(scan.sample.size()<=6);
            assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM media_origin",null));
            System.out.println("PLAN45 rules="+n+" preview_ms="+(System.nanoTime()-start)/1e6);
            if(n==200){
                List<Long> batches=new ArrayList<>();
                OriginStore.probe=new OriginStore.Probe(){
                    @Override void transaction(long ns){batches.add(ns);}
                };
                try{scan.run(true,null,()->false,k->{});}
                finally{OriginStore.probe=null;}
                Collections.sort(batches);
                System.out.println("PLAN45 batches="+batches.size()+" write_p95_ms="
                        +batches.get((int)Math.ceil(.95*batches.size())-1)/1e6);
                assertEquals(10000,scan.written);
                assertEquals(2000,source("pixiv").count(db));
                long[] elapsed=new long[50];
                for(int i=0;i<elapsed.length;i++){
                    long when=System.nanoTime();
                    assertTrue(store.get(i+1).known());
                    elapsed[i]=System.nanoTime()-when;
                }
                Arrays.sort(elapsed);
                System.out.println("PLAN45 detail_p50_ms="+elapsed[24]/1e6+" detail_p95_ms="+elapsed[47]/1e6);
            }
        }
    }
}
