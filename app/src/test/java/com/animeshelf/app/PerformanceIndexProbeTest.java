package com.animeshelf.app;

import android.net.Uri;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Real digest, selection and SQLite writes, deterministic stand-in for the CLIP encoder. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class PerformanceIndexProbeTest {
    @Test public void identicalOutputsAcrossModes() throws Exception {
        AutoTagFlowTest fixture=new AutoTagFlowTest();
        fixture.clean();
        int count=48;
        for (int i=0;i<count;i++) fixture.image("sample-"+i,"Pictures/Synthetic/");
        long tag=fixture.db.createTag("样本");
        LibraryQuery all=new LibraryQuery();
        var request=new AutoTagScanService.Request(all,tag,List.of());
        var modes=PerformanceBudget.Mode.values();
        var db=fixture.db.getWritableDatabase();
        try {
            for (int round=0;round<4;round++) for (int k=0;k<modes.length;k++) {
                var mode=modes[(round+k)%modes.length];
                PerformanceBudget.choose(fixture.context,mode);
                db.delete("autotag_embedding",null,null);
                String token="bench-"+round+"-"+mode;
                AtomicInteger calls=new AtomicInteger();
                fixture.store.start(token,request.json());
                PerformanceBudget.interaction();
                long start=System.nanoTime();
                try (var work=PerformanceBudget.batch(fixture.context)) {
                    var results=AutoTagScanService.scan(fixture.context,fixture.store,request,token,()->false,
                            (c,uri)->{
                                PerformanceBudget.interaction();
                                calls.incrementAndGet();
                                return fixture.feature(axis(uri),-1);
                            },(done,failed,total)->{});
                    long ms=(System.nanoTime()-start)/1_000_000L;
                    assertEquals(count,results.done);
                    assertEquals(0,results.failed);
                    assertEquals(count,calls.get());
                    assertArrayEquals(new int[]{count,count},fixture.store.counts(all));
                    try (var rows=db.rawQuery("SELECT uri,vector FROM autotag_embedding ORDER BY media_id",null)) {
                        assertEquals(count,rows.getCount());
                        while (rows.moveToNext())
                            assertArrayEquals(fixture.feature(axis(Uri.parse(rows.getString(0))),-1),rows.getBlob(1));
                    }
                    if (round>0) System.out.println("MODE130 round="+round+" mode="+mode+" n="+count+" ms="+ms);
                    fixture.store.finish(token,"DONE","ok");
                }
            }
        } finally { PerformanceBudget.choose(fixture.context,PerformanceBudget.Mode.BALANCED); }
    }
    private static int axis(Uri uri) { return Math.floorMod(uri.toString().hashCode(),AutoTagStore.DIMS); }
}
