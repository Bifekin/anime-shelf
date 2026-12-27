package com.animeshelf.app;

import android.Manifest;
import android.app.Application;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;

import java.util.*;

import static org.junit.Assert.*;

/** Host measurements only. Synthetic URIs exercise the authorization path, not provider decode. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class ShuffleScaleTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private SQLiteDatabase sql;
    private static final String STORE="content://media/external_primary/images/media/";

    @Before public void open() throws Exception {
        f.setup();
        sql=f.db.getWritableDatabase();
        Shadows.shadowOf((Application)f.context).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES);
    }

    @After public void close() {
        Shadows.shadowOf((Application)f.context).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        f.close();
    }

    private void seed(int from,int end,int stacks,int size) {
        sql.beginTransactionNonExclusive();
        try {
            sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            sql.execSQL("WITH RECURSIVE n(x) AS (VALUES("+from+") UNION ALL SELECT x+1 FROM n WHERE x<"+end+")"
                    +" INSERT INTO media(id,uri,name,volume,relative_path,stack_id,favorite)"
                    +" SELECT x,?||x,x||'.jpg','primary','Test/',"
                    +" CASE WHEN x<="+(stacks*size)+" THEN ((x-1)/"+size+")+1 ELSE 0 END,"
                    +" CASE WHEN x IN (2,40000) THEN 1 ELSE 0 END FROM n",new Object[]{STORE});
            if(stacks>0) {
                sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at)"
                        +" SELECT stack_id,MIN(id),1,1 FROM media WHERE stack_id>0 GROUP BY stack_id");
                sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order)"
                        +" SELECT id,stack_id,id FROM media WHERE stack_id>0");
            }
            sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            LibrarySchema.bumpLibraryRevision(sql);
            LibrarySchema.bumpStackRevision(sql);
            sql.setTransactionSuccessful();
        } finally { sql.endTransaction(); }
    }

    private static long heap() {
        Runtime rt=Runtime.getRuntime();
        return (rt.totalMemory()-rt.freeMemory())/1024;
    }

    private static final class Sampler extends Thread {
        volatile long peak=heap();
        @Override public void run() {
            try {
                while(!isInterrupted()) {
                    peak=Math.max(peak,heap());
                    Thread.sleep(8);
                }
            } catch(InterruptedException done) { /* sampler stopped */ }
        }
    }

    private void measure(String name,int physical,int count,boolean favorites,boolean independent,
                         boolean checkWindow) throws Exception {
        int baseline=f.scalar("SELECT total_changes()");
        var signal=new CancellationSignal();
        // Same candidate reader, same seed, alternating order. Trial zero warms both paths.
        for(int pass=0;pass<12;pass++) {
            int trial=pass/2;
            boolean withGrid=((pass+trial)&1)!=0;
            System.gc();
            var source=new ShuffleSource(f.context,new LibraryQuery());
            var sampler=new Sampler();
            long initial=sampler.peak;
            sampler.start();
            try {
                long t0=System.nanoTime();
                var rows=source.read(favorites,0,signal);
                long t1=System.nanoTime();
                assertEquals(physical,rows.ids().length);
                for(int i=1;i<physical;i++) if(rows.ids()[i]<=rows.ids()[i-1]) fail("non-monotonic id");
                var order=new ShuffleOrder(rows.ids(),rows.stacks(),independent,new Random(123+trial),
                        new long[0],new long[0],signal::throwIfCanceled);
                long indexed=System.nanoTime();
                if(withGrid)order.indexPositions(signal::throwIfCanceled);
                long t2=System.nanoTime();
                assertEquals(count,order.size());
                if(withGrid&&count>0)assertEquals(count-1,order.position(order.gridId(count-1)));
                if(checkWindow) {
                    long[] ids;
                    if(count==1) {
                        assertEquals(physical,order.memberCount(0));
                        int n=Math.min(21,physical);
                        ids=new long[n];
                        for(int i=0;i<n;i++) ids[i]=order.member(0,physical-n+i);
                    } else ids=Arrays.copyOf(order.ids(),Math.min(count,5));
                    var checked=source.verify(ids,favorites,0,ShuffleEdit.NONE,signal);
                    assertEquals(ids.length,checked.size());
                    for(long id:ids) assertTrue(checked.containsKey(id));
                }
                long t3=System.nanoTime();
                long firstUs=0,seekUs=0;
                if(withGrid&&checkWindow){
                    var round=new ShuffleSession.Round(source,order,new ShuffleSession.Options(favorites,0,independent));
                    var expansion=count==1 && physical>480?
                            new ShuffleGridWindow.Expansion(order.stack(0),order.gridId(0),true):ShuffleGridWindow.Expansion.NONE;
                    long begin=System.nanoTime();
                    var first=ShuffleGridWindow.read(round,expansion,ShuffleGridWindow.Anchor.TOP,4,64,null,java.util.Set.of(),signal);
                    firstUs=(System.nanoTime()-begin)/1000;
                    int at=first.layout.size*9/10;
                    var target=new ShuffleGridWindow.Anchor(first.layout.id(at),at,0);
                    begin=System.nanoTime();
                    var jumped=ShuffleGridWindow.read(round,expansion,target,4,64,null,java.util.Set.of(),signal);
                    seekUs=(System.nanoTime()-begin)/1000;
                    assertEquals(target.member(),jumped.rows.get(jumped.local(at)).id);
                    assertTrue(first.rows.size()<=67&&jumped.rows.size()<=67);
                    assertSame(order,jumped.round.order());
                }
                long peak=Math.max(heap(),sampler.peak);
                // Report retention separately from transient allocation and Android's native cursor memory.
                System.gc();
                long steady=heap();
                assertEquals(count,order.size());
                assertTrue(source.current());
                System.out.println((withGrid?"SHUFFLE sample=":"LEGACY sample=")+name+" trial="+trial+" rows="+physical+" positions="+count
                        +" firstUs="+firstUs+" seekUs="+seekUs
                        +" readMs="+(t1-t0)/1_000_000+" shuffleMs="+(indexed-t1)/1_000_000
                        +" indexUs="+(t2-indexed)/1000
                        +" readyMs="+(t2-t0)/1_000_000+" verifyUs="+(t3-t2)/1000
                        +" javaStartKiB="+initial+" javaPeakKiB="+peak+" retainedDeltaKiB="+(steady-initial));
            } finally {
                sampler.interrupt();
                sampler.join();
            }
        }
        assertEquals(baseline,f.scalar("SELECT total_changes()"));
        assertEquals(0,f.scalar("SELECT COUNT(*) FROM sidecar_jobs"));
    }

    @Test public void singlesAndLocalPaths() throws Exception {
        int last=0;
        for(int end:new int[]{10_000,50_000,100_000}) {
            seed(last+1,end,0,1);
            measure("single",end,end,false,false,true);
            last=end;
        }
        measure("sparseFavorites",2,2,true,false,true);
        sql.execSQL("UPDATE media SET uri=?||id||'.jpg'",new Object[]{f.directory.toURI().toASCIIString()});
        measure("localUri",100_000,100_000,false,false,false);
    }

    @Test public void denseStacksUseRealMembersAndBothDrawModes() throws Exception {
        seed(1,100_000,10_000,6);
        measure("dense",100_000,50_000,false,false,true);
        measure("independent",100_000,100_000,false,true,true);
    }

    @Test public void giantStackOnlyHydratesAWindowAndCanHaveTwoFavorites() throws Exception {
        seed(1,50_000,1,50_000);
        measure("oneStack",50_000,1,false,false,true);
        measure("oneStackFavorites",2,1,true,false,true);
    }
}
