package com.animeshelf.app;

import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;
import static com.animeshelf.app.GlobalSearch.Category.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class SearchEvidenceScaleTest {
    final FeatureSearchTest f=new FeatureSearchTest();
    final android.os.CancellationSignal stop=f.stop;
    @Before public void start()throws Exception{f.start();}
    @After public void close(){f.close();}
    @Test public void medium()throws Exception{measure(50000);}
    @Test public void large()throws Exception{measure(100000);}
    @Test public void ordinaryMedium()throws Exception{measureOrdinary(10000);}
    @Test public void ordinaryLarge()throws Exception{measureOrdinary(100000);}
    @Test public void filtersMedium()throws Exception{measureFilters(10000);}
    @Test public void filtersLarge()throws Exception{measureFilters(100000);}
    private void measure(int n)throws Exception{
        TaskUi.interactionWorker.submit(()->{runScale(n);return null;}).get(10,java.util.concurrent.TimeUnit.MINUTES);
    }
    private void measureOrdinary(int n)throws Exception{
        TaskUi.interactionWorker.submit(()->{runOrdinaryScale(n);return null;}).get(10,java.util.concurrent.TimeUnit.MINUTES);
    }
    private void measureFilters(int n)throws Exception{
        TaskUi.interactionWorker.submit(()->{runFilterScale(n);return null;}).get(10,java.util.concurrent.TimeUnit.MINUTES);
    }
    private void runScale(int n)throws Exception{
        f.sql.beginTransaction();
        try{
        f.sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
        f.media(n);
        f.recognize(1,n-100,61);
        f.sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
        LibrarySchema.bumpLibraryRevision(f.sql);
        f.sql.setTransactionSuccessful();
        }finally{f.sql.endTransaction();}
        var q=f.request("蓝发",MODEL_FEATURES,FILES);
        long start=System.nanoTime();
        var db=f.fixture.db;
        var base=new SearchEvidence(db,q,BrowseIndexCache.revision(db),FeatureSearch.prepare(db,q,stop,null),n-100);
        System.out.println("evidence "+n+" prepare ms "+(System.nanoTime()-start)/1e6);
        for(int round=0;round<3;round++){
            long[] first=new long[30],all=new long[30],one=new long[30];
            for(int i=-5;i<30;i++){
                var e=new SearchEvidence(f.fixture.db,q,base.revision,base.features,n-100);
                long t=System.nanoTime();
                long[] hit={0};
                var report=e.summary(stop,row->{if(hit[0]==0)hit[0]=System.nanoTime();});
                long done=System.nanoTime();
                assertEquals(n-100,report.rows().get(0).size());
                assertEquals(1,report.rows().size());
                long detail=System.nanoTime();
                assertTrue(e.explain(1,stop).contains("blue_hair"));
                if(i>=0){one[i]=System.nanoTime()-detail;first[i]=hit[0]-t;all[i]=done-t;}
                e.release();
            }
            System.out.println("evidence "+n+" first/all/item ms "+stats(first)+" "+stats(all)+" "+stats(one));
            long t=System.nanoTime();
            assertEquals(n-100,base.details(MODEL_FEATURES,0,stop).get(0).size());
            System.out.println("evidence "+n+" group ms "+(System.nanoTime()-t)/1e6);
        }
    }
    private String explainPlan(SmartRule.Sql bounds){
        var planArgs=new ArrayList<String>();planArgs.add("1");planArgs.addAll(bounds.args);
        var plan=new StringBuilder();
        try(var c=f.sql.rawQuery("EXPLAIN QUERY PLAN SELECT 1 FROM media m WHERE m.id=? AND ("+bounds.where+") LIMIT 1",
                planArgs.toArray(new String[0]))){
            while(c.moveToNext())plan.append(c.getString(c.getColumnCount()-1)).append('\n');
        }
        return plan.toString();
    }
    private void runOrdinaryScale(int n){
        f.sql.beginTransaction();
        try{
            f.sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            f.media(n);
            f.sql.execSQL("UPDATE media SET name='2.png',extension='png',stack_id=1 WHERE id=2");
            f.sql.execSQL("UPDATE media SET stack_id=1 WHERE id=1");
            f.sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            f.sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,1,1,1)");
            f.sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) VALUES(1,1,0),(2,1,1)");
            LibrarySchema.bumpLibraryRevision(f.sql);
            f.sql.setTransactionSuccessful();
        }finally{f.sql.endTransaction();}
        var db=f.fixture.db;
        String rev=BrowseIndexCache.revision(db);
        var q=f.request(".j",FILES);

        var check=new SearchEvidence(db,q,rev,null,n-1);
        SearchEvidenceTest.assertPointLookupPlan(explainPlan(check.boundsSql(stop)),"INTEGER PRIMARY KEY");
        check.release();

        long[] uncached=new long[30],sibling=new long[30],cached=new long[30];
        for(int i=-5;i<30;i++){
            var e=new SearchEvidence(db,q,rev,null,n-1);
            assertFalse(e.hasCachedMembers());
            long t=System.nanoTime();
            assertEquals("文件名　1.jpg",e.explain(1,stop));
            long d1=System.nanoTime()-t;
            long t2=System.nanoTime();
            assertEquals(SearchEvidence.STACK_SIBLING,e.explain(2,stop));
            long d2=System.nanoTime()-t2;
            if(i>=0){uncached[i]=d1;sibling[i]=d2;}
            e.release();
        }
        var cachedSession=new SearchEvidence(db,q,rev,null,n-1);
        assertFalse(cachedSession.details(null,0,stop).isEmpty());
        assertTrue("cachedSession must populate member IDs",cachedSession.hasCachedMembers());
        for(int i=-5;i<30;i++){
            long t=System.nanoTime();
            assertEquals("文件名　1.jpg",cachedSession.explain(1,stop));
            long d=System.nanoTime()-t;
            if(i>=0)cached[i]=d;
        }
        cachedSession.release();
        System.out.println("ordinary "+n+" uncached/sibling/cached ms "
                +stats(uncached)+" "+stats(sibling)+" "+stats(cached));
        Arrays.sort(uncached);Arrays.sort(sibling);
        assertTrue("uncached P95 too slow: "+uncached[28]/1e6+" ms",uncached[28]/1e6<15.0);
        assertTrue("sibling P95 too slow: "+sibling[28]/1e6+" ms",sibling[28]/1e6<15.0);
    }
    private long[] measureUncached(AppDatabase db,SearchSpec q,String rev,int count,String expected){
        var check=new SearchEvidence(db,q,rev,null,count);
        SearchEvidenceTest.assertPointLookupPlan(explainPlan(check.boundsSql(stop)),"INTEGER PRIMARY KEY");
        check.release();
        long[] times=new long[30];
        for(int i=-5;i<30;i++){
            var e=new SearchEvidence(db,q,rev,null,count);
            assertFalse(e.hasCachedMembers());
            long t=System.nanoTime();
            assertEquals(expected,e.explain(1,stop));
            long d=System.nanoTime()-t;
            if(i>=0)times[i]=d;
            e.release();
        }
        return times;
    }
    private void runFilterScale(int n){
        long tag1,tag2;
        f.sql.beginTransaction();
        try{
            f.sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            f.media(n);
            tag1=f.fixture.db.createTag("高频标签一");
            tag2=f.fixture.db.createTag("高频标签二");
            f.sql.execSQL("INSERT INTO media_tags(media_id,tag_id,source,confidence) SELECT id,"+tag1+",'MANUAL',1 FROM media");
            f.sql.execSQL("INSERT INTO media_tags(media_id,tag_id,source,confidence) SELECT id,"+tag2+",'MANUAL',1 FROM media");
            f.sql.execSQL("INSERT INTO tag_groups(id,name) VALUES(1,'高频组')");
            f.sql.execSQL("INSERT INTO tag_group_items(group_id,tag_id) VALUES(1,"+tag1+"),(1,"+tag2+")");
            f.sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            LibrarySchema.bumpLibraryRevision(f.sql);
            f.sql.setTransactionSuccessful();
        }finally{f.sql.endTransaction();}
        var db=f.fixture.db;
        String rev=BrowseIndexCache.revision(db);

        var allTags=f.request(".j",FILES);
        allTags.filters.put("tag:"+tag1,"高频标签一");
        allTags.filters.put("tag:"+tag2,"高频标签二");

        var anyTags=f.request(".j",FILES);
        anyTags.filters.put("tag:"+tag1,"高频标签一");
        anyTags.filters.put("tag:"+tag2,"高频标签二");
        anyTags.filters.put("any","1");

        var tagGroup=f.request(".j",FILES);
        tagGroup.filters.put("tagGroup:1","高频组");

        var rule=new SmartRule();
        rule.conditions.add(new SmartRule.Condition("mediaText","eq",QueryDefinition.text(".j",EnumSet.of(FILES))));
        var mediaText=new SearchSpec();
        mediaText.replaceTree(rule);

        long[] tAll=measureUncached(db,allTags,rev,n,"文件名　1.jpg");
        long[] tAny=measureUncached(db,anyTags,rev,n,"文件名　1.jpg");
        long[] tGroup=measureUncached(db,tagGroup,rev,n,"文件名　1.jpg");
        long[] tText=measureUncached(db,mediaText,rev,n,"");
        System.out.println("filters "+n+" allTags/anyTags/tagGroup/mediaText ms "
                +stats(tAll)+" "+stats(tAny)+" "+stats(tGroup)+" "+stats(tText));
        for(var entry:Map.of("allTags",tAll,"anyTags",tAny,"tagGroup",tGroup,"mediaText",tText).entrySet()){
            long[] arr=entry.getValue();
            Arrays.sort(arr);
            assertTrue(entry.getKey()+" P95 too slow at "+n+": "+arr[28]/1e6+" ms",arr[28]/1e6<15.0);
        }
    }
    private static String stats(long[] a){
        Arrays.sort(a);
        return String.format(Locale.ROOT,"%.2f/%.2f [%.2f,%.2f]",a[14]/1e6,a[28]/1e6,a[0]/1e6,a[29]/1e6);
    }
}
