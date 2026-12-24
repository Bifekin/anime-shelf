package com.animeshelf.app;

import android.database.Cursor;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;
import static com.animeshelf.app.GlobalSearch.Category.*;
import static org.junit.Assert.*;

/**
 * Host native-SQLite benchmarks for 3.3.2-alpha.6 local-valid broad model feature search.
 * Host measurements only; real-device timing is verified separately on phone.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class FeatureBroadScaleTest {
    final FeatureSearchTest f=new FeatureSearchTest();
    @Before public void start()throws Exception{f.start();}
    @After public void close(){f.close();}

    static double ms(long since){return (System.nanoTime()-since)*1e-6;}
    static String stats(double[] samples){
        double[] s=Arrays.copyOfRange(samples,5,samples.length);
        Arrays.sort(s);
        double p50=(s[14]+s[15])/2.0;
        double p95=s[28];
        return String.format(Locale.ROOT,"p50=%.2f p95=%.2f max=%.2f",p50,p95,s[s.length-1]);
    }
    static double p95(double[] samples){
        double[] s=Arrays.copyOfRange(samples,5,samples.length);
        Arrays.sort(s);
        return s[28];
    }

    /** Scales: 0 images, 50 images, and 100k library with only 50 recognized images (sparse coverage). */
    @Test public void sparseAndSmallScales()throws Exception{
        TaskUi.interactionWorker.submit(()->{runSparseAndSmall();return null;}).get(5,TimeUnit.MINUTES);
    }

    /** 100k high-coverage library with 10k stacks and 1,001 local valid features for "蓝", plus ignores/mappings & small folder & cancel latency. */
    @Test public void large100kOver1000Features()throws Exception{
        TaskUi.interactionWorker.submit(()->{runLarge100kBroad();return null;}).get(5,TimeUnit.MINUTES);
    }

    /** P2 (alpha.7): 30,000 formal tags + 1,001 local features with and without exclusions (single-pass mapping reuse). */
    @Test public void largeTagCatalogMappingReuse()throws Exception{
        TaskUi.interactionWorker.submit(()->{runLargeTagCatalog();return null;}).get(3,TimeUnit.MINUTES);
    }

    private void runSparseAndSmall()throws Exception{
        int[] blueIds=f.lex.find("蓝",f.stop).ids();
        assertTrue(blueIds.length>=1001);

        // 1. Scale 0 images
        double[] zero=new double[35];
        var qBlue=f.request("蓝",MODEL_FEATURES);
        for(int i=0;i<35;i++){
            long t=System.nanoTime();
            var s=FeatureSearch.prepare(f.fixture.db,qBlue,f.stop,null);
            zero[i]=ms(t);
            assertEquals(0,s.modelCount());
            assertEquals("暂无可搜索的识别结果",s.notice);
        }
        System.out.println("BROAD scale=0 blue prepare "+stats(zero));

        // 2. Scale 50 images (all recognized across 12 local blue features)
        f.media(50);
        for(int i=0;i<50;i++)f.recognize(i+1,i+1,blueIds[i%12],blueIds[(i+1)%12]);
        LibrarySchema.bumpLibraryRevision(f.sql);
        FeatureIndex.clear(f.sql);
        long coldStart=System.nanoTime();
        var cold50=FeatureSearch.prepare(f.fixture.db,qBlue,f.stop,null);
        double cold50Ms=ms(coldStart);
        assertEquals(50,cold50.modelCount());
        double[] hot50=new double[35], hotA50=new double[35], exp50=new double[35];
        var qA=f.request("a",MODEL_FEATURES);
        for(int i=0;i<35;i++){
            long t=System.nanoTime();
            var s=FeatureSearch.prepare(f.fixture.db,qBlue,f.stop,null);
            hot50[i]=ms(t);
            assertEquals(50,s.modelCount());
            t=System.nanoTime();
            assertFalse(s.explain(1,f.stop).isEmpty());
            exp50[i]=ms(t);
            t=System.nanoTime();
            var sa=FeatureSearch.prepare(f.fixture.db,qA,f.stop,null);
            hotA50[i]=ms(t);
            assertTrue(sa.modelCount()>0);
        }
        System.out.printf(Locale.ROOT,"BROAD scale=50 cold=%.2fms blue_prepare %s explain %s a_prepare %s%n",
                cold50Ms,stats(hot50),stats(exp50),stats(hotA50));

        // 3. Scale 100,000 library with ONLY 50 recognized images (exact user scenario!)
        f.sql.beginTransaction();
        try{
            f.sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            f.sql.execSQL("WITH RECURSIVE data(i) AS (SELECT 51 UNION ALL SELECT i+1 FROM data WHERE i<100000)"
                    +" INSERT INTO media(id,uri,name,size,date_modified) SELECT i,"
                    +"'content://media/external_primary/images/media/'||i,i||'.jpg',1024,i FROM data");
            f.sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            LibrarySchema.bumpLibraryRevision(f.sql);
            f.sql.setTransactionSuccessful();
        }finally{f.sql.endTransaction();}
        FeatureIndex.clear(f.sql);
        long tColdSparse=System.nanoTime();
        var sparse=FeatureSearch.prepare(f.fixture.db,qBlue,f.stop,null);
        double coldSparseMs=ms(tColdSparse);
        assertEquals(50,sparse.modelCount());
        double[] sparseBlue=new double[35], sparseA=new double[35], sparseNone=new double[35], sparseExp=new double[35];
        var qNone=f.request("绝对不存在的模型特征词",MODEL_FEATURES);
        for(int i=0;i<35;i++){
            long t=System.nanoTime();
            var s=FeatureSearch.prepare(f.fixture.db,qBlue,f.stop,null);
            sparseBlue[i]=ms(t);
            assertEquals(50,s.modelCount());
            t=System.nanoTime();
            assertFalse(s.explain(1,f.stop).isEmpty());
            sparseExp[i]=ms(t);
            t=System.nanoTime();
            assertTrue(FeatureSearch.prepare(f.fixture.db,qA,f.stop,null).modelCount()>0);
            sparseA[i]=ms(t);
            t=System.nanoTime();
            assertEquals(0,FeatureSearch.prepare(f.fixture.db,qNone,f.stop,null).modelCount());
            sparseNone[i]=ms(t);
        }
        System.out.printf(Locale.ROOT,"BROAD scale=100000_sparse50 cold=%.2fms blue %s a %s none %s explain %s%n",
                coldSparseMs,stats(sparseBlue),stats(sparseA),stats(sparseNone),stats(sparseExp));
        assertTrue("Sparse 100k single-item explain P95 must be <15ms",p95(sparseExp)<15.0);
    }

    private void runLarge100kBroad()throws Exception{
        int[] blueIds=f.lex.find("蓝",f.stop).ids();
        assertTrue("Need >=1001 blue features",blueIds.length>=1001);
        int n=100000;
        // Build 100k media, 10k stacks (50k stacked), 20 images in small folder, and 1,001 distinct local blue features!
        f.sql.beginTransaction();
        try{
            f.sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            f.media(n);
            f.sql.execSQL("UPDATE media SET volume='primary',relative_path='Pictures/Tiny',folder_key='Pictures/Tiny' WHERE id<=20");
            f.sql.execSQL("UPDATE media SET volume='primary',relative_path='Pictures/Main',folder_key='Pictures/Main' WHERE id>20");
            // Populate 50,000 recognized images across 1,001 distinct blue features (grouped in 1001 slices of ~50 images each)
            int perSlice=50000/1001;
            int idCursor=1;
            for(int k=0;k<1001;k++){
                int from=idCursor;
                int to=(k==1000)?50000:Math.min(50000,from+perSlice-1);
                f.recognize(from,to,blueIds[k],61);
                idCursor=to+1;
            }
            f.sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            // 10k stacks covering media 1..50000 (5 per stack) — sync_import must be 0 so stack_id triggers fire
            f.sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) SELECT id/5,id,0,0 FROM media WHERE id%5=0 AND id<=50000");
            f.sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) SELECT id,1+(id-1)/5,(id-1)%5 FROM media WHERE id<=50000");
            LibrarySchema.bumpLibraryRevision(f.sql);
            LibrarySchema.bumpStackRevision(f.sql);
            f.sql.setTransactionSuccessful();
        }finally{f.sql.endTransaction();}
        assertEquals(50000,f.count("media WHERE stack_id>0"));

        // Cold build
        FeatureIndex.clear(f.sql);
        long tBuild=System.nanoTime();
        String gen=FeatureIndex.ensure(f.store,f.lex,f.stop,null);
        double coldBuildMs=ms(tBuild);
        assertTrue(FeatureIndex.ready(f.sql,gen));
        System.out.printf(Locale.ROOT,"BROAD100K coldBuild=%.2fms postings=%d%n",coldBuildMs,f.count("feature_posting"));

        // Verify EXPLAIN QUERY PLAN for probe, loose scan, and reverse explain on 100k native SQLite
        String probePlan=plan("WITH c(fid) AS (VALUES ("+blueIds[0]+"),("+blueIds[1000]+"))"
                +" SELECT c.fid FROM c WHERE EXISTS(SELECT 1 FROM feature_posting p WHERE p.feature_id=c.fid)");
        String reversePlan=plan("SELECT p.feature_id FROM feature_posting p WHERE p.media_id=? ORDER BY p.feature_id","1");
        System.out.println("BROAD100K probePlan="+probePlan.replace('\n',' '));
        System.out.println("BROAD100K reversePlan="+reversePlan.replace('\n',' '));
        assertTrue(probePlan.contains("PRIMARY KEY")&&!probePlan.contains("SCAN feature_posting"));
        assertTrue(reversePlan.contains("feature_reverse")&&!reversePlan.contains("SCAN feature_posting"));

        var qBlue=f.request("蓝",MODEL_FEATURES);
        var qNarrow=f.request("蓝发",MODEL_FEATURES);
        var qFolder=f.request("蓝",MODEL_FEATURES);
        qFolder.filters.put("folder:primary|Pictures/Tiny","Pictures/Tiny");
        var qNone=f.request("完全不命中的词",MODEL_FEATURES);

        // 3 rounds on 100k with 1,001 local valid features (no ignores)
        for(int round=1;round<=3;round++){
            double[] dict=new double[35], probe=new double[35], prep=new double[35],
                    folderPrep=new double[35], narrowPrep=new double[35], nonePrep=new double[35],
                    firstField=new double[35], summaryAll=new double[35], itemExp=new double[35];
            FeatureSearch lastBroad=null;
            for(int i=0;i<35;i++){
                long t=System.nanoTime();
                int[] found=f.lex.findNormalized("蓝",f.stop).ids();
                dict[i]=ms(t);
                assertTrue(found.length>=1001);

                t=System.nanoTime();
                var s=FeatureSearch.prepare(f.fixture.db,qBlue,f.stop,null);
                prep[i]=ms(t);
                assertEquals(50000,s.modelCount());
                assertEquals(1001,s.activeFeatureCount());
                assertTrue("SQL args must stay <=900",s.sql.args.size()<=900);
                lastBroad=s;

                t=System.nanoTime();
                int[] present=s.probePresent(f.sql,found,f.stop);
                probe[i]=ms(t);
                assertEquals(1001,present.length);

                t=System.nanoTime();
                var sf=FeatureSearch.prepare(f.fixture.db,qFolder,f.stop,null);
                folderPrep[i]=ms(t);
                assertEquals(20,sf.modelCount());

                t=System.nanoTime();
                var sn=FeatureSearch.prepare(f.fixture.db,qNarrow,f.stop,null);
                narrowPrep[i]=ms(t);
                assertEquals(50000,sn.modelCount());

                t=System.nanoTime();
                var sz=FeatureSearch.prepare(f.fixture.db,qNone,f.stop,null);
                nonePrep[i]=ms(t);
                assertEquals(0,sz.modelCount());

                var ev=new SearchEvidence(f.fixture.db,qBlue,BrowseIndexCache.revision(f.fixture.db),s,50000);
                long[] first={0};
                t=System.nanoTime();
                var sum=ev.summary(f.stop,r->{if(first[0]==0)first[0]=System.nanoTime();});
                summaryAll[i]=ms(t);
                firstField[i]=(first[0]-t)*1e-6;
                assertEquals(50000,sum.rows().get(0).size());

                t=System.nanoTime();
                assertFalse(ev.explain(50000,f.stop).isEmpty());
                itemExp[i]=ms(t);
                ev.release();
            }
            // Measure Match Details first expand, pagination page 2, and subset open on 1,001 features
            var evDetail=new SearchEvidence(f.fixture.db,qBlue,BrowseIndexCache.revision(f.fixture.db),lastBroad,50000);
            long tDet=System.nanoTime();
            var page1=evDetail.details(MODEL_FEATURES,0,f.stop);
            double detailPage1Ms=ms(tDet);
            tDet=System.nanoTime();
            var page2=evDetail.details(MODEL_FEATURES,40,f.stop);
            double detailPage2Ms=ms(tDet);
            assertEquals(41,page1.size());
            assertEquals(41,page2.size());
            long tSub=System.nanoTime();
            var sub=evDetail.open(page1.get(1),f.stop);
            double subOpenMs=ms(tSub);
            assertFalse(sub.ids(f.fixture.db).isEmpty());
            GlobalSearch.discardSnapshot(f.fixture.db,sub.rule);
            evDetail.release();

            // Measure folded grid query time
            long tGrid=System.nanoTime();
            LibraryQuery folded=qBlue.query();folded.feature=lastBroad;folded.foldStacks=true;
            assertEquals(10000,folded.ids(f.fixture.db).size());
            double foldedGridMs=ms(tGrid);

            System.out.printf(Locale.ROOT,
                    "BROAD100K r=%d dict[%s] probe[%s] bluePrep[%s] folderPrep[%s] narrowPrep[%s] nonePrep[%s] firstField[%s] summary[%s] explain[%s] detail1=%.2f detail2=%.2f subOpen=%.2f foldedGrid=%.2f sqlArgs=%d%n",
                    round,stats(dict),stats(probe),stats(prep),stats(folderPrep),stats(narrowPrep),stats(nonePrep),
                    stats(firstField),stats(summaryAll),stats(itemExp),detailPage1Ms,detailPage2Ms,subOpenMs,foldedGridMs,lastBroad.sql.args.size());
            assertTrue("100k broad single-item explain P95 must be <15ms",p95(itemExp)<15.0);
        }

        // Now add ignores + mappings and measure 1,001 local features WITH exclusions path!
        int mapFid=blueIds[0]!=61?blueIds[0]:blueIds[1];
        int ignFid=blueIds[2]!=61&&blueIds[2]!=mapFid?blueIds[2]:blueIds[3];
        long tag=f.fixture.db.createTag("映射测试标签");
        f.store.map(f.lex.words[mapFid].key(),tag);
        f.store.ignore(new AssistStore.Ignore(0,f.lex.words[ignFid].key(),"ign"),true);
        f.sql.execSQL("INSERT INTO autotag_excluded(media_id,tag_id) VALUES(1,"+tag+")");
        LibrarySchema.bumpLibraryRevision(f.sql);
        double[] filtPrep=new double[35], filtExp=new double[35];
        for(int i=0;i<35;i++){
            long t=System.nanoTime();
            var sf=FeatureSearch.prepare(f.fixture.db,qBlue,f.stop,null);
            filtPrep[i]=ms(t);
            assertEquals(50000,sf.modelCount()); // all 50,000 also have 61 (blue_hair)
            t=System.nanoTime();
            String why=sf.explain(1,f.stop);
            filtExp[i]=ms(t);
            assertTrue(why.contains("blue_hair"));
            assertFalse(why.contains(f.lex.words[mapFid].key));
        }
        System.out.printf(Locale.ROOT,"BROAD100K_FILTERED prep[%s] explain[%s]%n",stats(filtPrep),stats(filtExp));
        assertTrue("100k filtered broad explain P95 must be <15ms",p95(filtExp)<15.0);

        // Cancellation latency on 100k broad search
        double[] cancelTimes=new double[10];
        for(int i=0;i<10;i++){
            var sig=new CancellationSignal();
            long t=System.nanoTime();
            assertThrows(OperationCanceledException.class,()->FeatureSearch.prepare(
                    f.fixture.db,qBlue,sig,msg->{if(msg.contains("匹配本地模型特征"))sig.cancel();}));
            cancelTimes[i]=ms(t);
        }
        Arrays.sort(cancelTimes);
        System.out.printf(Locale.ROOT,"BROAD100K cancel p50=%.2f max=%.2f cacheEntries=%d cacheIds=%d%n",
                cancelTimes[5],cancelTimes[9],f.lex.cachedEntryCount(),f.lex.cachedIdTotal());
        assertTrue("Cancel latency must be <200ms, was "+cancelTimes[9],cancelTimes[9]<200.0);
    }

    private void runLargeTagCatalog()throws Exception{
        int[] blueIds=f.lex.find("蓝",f.stop).ids();
        assertTrue(blueIds.length>=1001);
        f.sql.beginTransaction();
        try{
            f.sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            f.media(1001);
            for(int k=0;k<1001;k++)f.recognize(k+1,k+1,blueIds[k]);
            // Insert 30,000 formal tags + 5,000 aliases
            f.sql.execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<30000)"
                    +" INSERT INTO tags(name,color) SELECT 'catalog_tag_'||n,0 FROM seq");
            f.sql.execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<5000)"
                    +" INSERT INTO tag_aliases(alias,tag_id) SELECT 'catalog_alias_'||n,n FROM seq");
            f.sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            LibrarySchema.bumpLibraryRevision(f.sql);
            f.sql.setTransactionSuccessful();
        }finally{f.sql.endTransaction();}
        FeatureIndex.ensure(f.store,f.lex,f.stop,null);

        var qBlue=f.request("蓝",MODEL_FEATURES);
        double[] noEx=new double[35];
        for(int i=0;i<35;i++){
            long t=System.nanoTime();
            var s=FeatureSearch.prepare(f.fixture.db,qBlue,f.stop,null);
            noEx[i]=ms(t);
            assertEquals(1001,s.modelCount());
        }

        // Add one autotag_excluded entry so SearchResolver must infer mappings across 30,000 tags
        f.sql.execSQL("INSERT INTO autotag_excluded(media_id,tag_id) VALUES(1,1)");
        LibrarySchema.bumpLibraryRevision(f.sql);
        double[] withEx=new double[35], expEx=new double[35], detailEx=new double[35];
        for(int i=0;i<35;i++){
            long t=System.nanoTime();
            var s=FeatureSearch.prepare(f.fixture.db,qBlue,f.stop,null);
            withEx[i]=ms(t);
            assertEquals(1001,s.modelCount());
            t=System.nanoTime();
            assertFalse(s.explain(500,f.stop).isEmpty());
            expEx[i]=ms(t);
            if(i==34){
                var ev=new SearchEvidence(f.fixture.db,qBlue,BrowseIndexCache.revision(f.fixture.db),s,1001);
                t=System.nanoTime();
                assertEquals(41,ev.details(MODEL_FEATURES,0,f.stop).size());
                detailEx[i]=ms(t);
                ev.release();
            }
        }
        System.out.printf(Locale.ROOT,
                "TAGS30K_1001 noExcl[%s] withExcl[%s] explainExcl[%s] detailExcl=%.2fms%n",
                stats(noEx),stats(withEx),stats(expEx),detailEx[34]);
        assertTrue("30k-tag explain P95 must be <15ms",p95(expEx)<15.0);
    }

    private String plan(String sql,String... args){
        StringBuilder sb=new StringBuilder();
        try(Cursor c=f.sql.rawQuery("EXPLAIN QUERY PLAN "+sql,args.length==0?null:args)){
            while(c.moveToNext())sb.append(c.getString(c.getColumnCount()-1)).append('\n');
        }
        return sb.toString();
    }
}
