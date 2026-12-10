package com.animeshelf.app;

import com.animeshelf.app.imagesearch.*;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import java.util.Arrays;
import java.util.Random;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class ImageSearchScaleProbeTest {
    @Test public void shortlistOneHundredThousandRows() throws Exception {
        assumeTrue(BuildConfig.IMAGE_SEARCH && "1".equals(System.getenv("IMAGE_SEARCH_SCALE_PROBE")));
        new ActivitySmokeTest().setup();
        Context context=RuntimeEnvironment.getApplication();
        AppDatabase library=AppDatabase.get(context);
        SQLiteDatabase sql=library.getWritableDatabase();
        ImageSearchEngine engine=new ImageSearchEngine(context);
        Random random=new Random(98013);
        int[] pixels=new int[448*448];
        for (int i=0;i<pixels.length;i++) pixels[i]=0xff000000|random.nextInt(0x1000000);
        VisualFingerprint fingerprint=new VisualFingerprint(new VisualFingerprint.Frame(448,448,pixels));
        byte[] dino=new byte[6*384],sscd=new byte[512];
        random.nextBytes(dino);
        random.nextBytes(sscd);
        byte[] summary=fingerprint.summary(), local=fingerprint.local();
        ImageSearchIndex.Features data=new ImageSearchIndex.Features("search",summary,local,dino,sscd);
        sql.beginTransaction();
        try {
            sql.execSQL("WITH RECURSIVE fixture(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM fixture WHERE n<100000) "+
                    "INSERT INTO media(id,uri,name,date_modified,size,width,height) "+
                    "SELECT n,'content://search-probe/'||n,'fixture-'||n,100,10,448,448 FROM fixture");
            sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,digest,summary,dino_global,sscd,dino,local) "+
                    "SELECT id,1,uri,size,date_modified,width,height,'file-'||id,?,?,?,?,? FROM media",
                    new Object[]{summary,Arrays.copyOf(dino,384),sscd,dino,local});
            sql.setTransactionSuccessful();
        } finally { sql.endTransaction(); }
        LibraryQuery scope=new LibraryQuery();
        assertEquals(new ImageSearchIndex.Coverage(100000,100000),engine.index.coverage(scope));
        for (boolean crop:new boolean[]{false,true}) {
            long[] ms=new long[10];
            for (int i=-1;i<ms.length;i++) {
                long started=System.nanoTime();
                assertTrue(engine.shortlist(data,fingerprint,scope,0,crop,()->false).size()>=60);
                long elapsed=(System.nanoTime()-started)/1_000_000;
                if (i<0) System.out.println("search crop="+crop+" first_ms="+elapsed);
                else ms[i]=elapsed;
            }
            Arrays.sort(ms);
            System.out.println("search crop="+crop+" p50_ms="+((ms[4]+ms[5])/2)+" p95_ms="+ms[9]
                    +" timings_ms="+Arrays.toString(ms));
        }
        String builtPath=ImageSearchVectorCache.currentBuiltPathForTest();
        ImageSearchVectorCache.awaitIvfPersistForTest();
        ImageSearchVectorCache.resetInMemoryForTest();
        long restoredAt=System.nanoTime();
        var restored=ImageSearchVectorCache.openSnapshot(context,engine.index,()->false);
        long restoredMs=(System.nanoTime()-restoredAt)/1_000_000;
        assertTrue(restored!=null&&restored.mainCount==100000);
        assertEquals(builtPath,ImageSearchVectorCache.currentBuiltPathForTest());
        System.out.println("cold_mmap_restore_ms="+restoredMs);
        System.out.println("summary="+summary.length+" local="+local.length+" dino="+dino.length+" sscd="+sscd.length);
        System.out.println("database_bytes="+context.getDatabasePath("anime_shelf.db").length()
                +" wal_bytes="+context.getDatabasePath("anime_shelf.db-wal").length());
    }
}
