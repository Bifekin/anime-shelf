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
    private void measure(int n)throws Exception{
        TaskUi.interactionWorker.submit(()->{runScale(n);return null;}).get(10,java.util.concurrent.TimeUnit.MINUTES);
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
    private static String stats(long[] a){
        Arrays.sort(a);
        return String.format(Locale.ROOT,"%.2f/%.2f [%.2f,%.2f]",a[14]/1e6,a[28]/1e6,a[0]/1e6,a[29]/1e6);
    }
}
