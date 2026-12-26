package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;

import com.animeshelf.app.TagQualityScan.Scope;
import com.animeshelf.app.TagQualityScan.Type;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;

import java.util.*;
import java.util.concurrent.*;

import static org.junit.Assert.*;

/** Host-side SQLite/Java measurements. No Gallery files, model weights or phone are required. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class TagQualityScaleTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private final Scope all=new Scope(TagGroups.ALL,List.of());
    private SQLiteDatabase sql;

    @Before public void before() throws Exception { f.setup(); sql=f.db.getWritableDatabase(); }
    @After public void after() { f.close(); }

    private static String sequence(int last) {
        return "WITH RECURSIVE n(x) AS (VALUES(1) UNION ALL SELECT x+1 FROM n WHERE x<"+last+") ";
    }

    // Synthetic fixture only. Reinstall the exact production triggers and secondary indexes
    // within the same transaction, before executing any reads or timings on the sample.
    private void seed(int tags,int aliases,int images,int density) {
        long begin=System.nanoTime();
        sql.beginTransactionNonExclusive();
        try {
            var definitions=new LinkedHashMap<String,String>();
            try (var rows=sql.rawQuery("SELECT type,name,sql FROM sqlite_master WHERE tbl_name='media_tags'"
                    +" AND type IN ('trigger','index') AND sql IS NOT NULL ORDER BY rowid",null)) {
                while (rows.moveToNext()) {
                    String name=rows.getString(1);
                    assertTrue(name.matches("[a-zA-Z0-9_]+"));
                    definitions.put("DROP "+rows.getString(0)+" "+name,rows.getString(2));
                }
            }
            for (String drop:definitions.keySet()) sql.execSQL(drop);
            sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            AssistRecommendationCache.beginBulkTags(sql);
            sql.execSQL(sequence(tags)+"INSERT INTO tags(id,name) SELECT x,CASE x WHEN 1 THEN 'blue_hair'"
                    +" WHEN 2 THEN 'Blue Hair' ELSE 'palette_'||x END FROM n");
            sql.execSQL(sequence(aliases)+"INSERT INTO tag_aliases(alias,tag_id)"
                    +" SELECT 'spelling_'||x,(x-1)%"+tags+"+1 FROM n");
            sql.execSQL(sequence(images)+"INSERT INTO media(id,uri,name,tag_count,volume,relative_path)"
                    +" SELECT x,?||x||'.png',x||'.png',"+density+",'primary','Test/' FROM n",
                    new Object[]{f.directory.toURI().toASCIIString()});
            sql.execSQL(sequence(density)+"INSERT INTO media_tags(media_id,tag_id)"
                    +" SELECT m.id,((m.id-1)*"+density+"+n.x-1)%"+tags+"+1 FROM media m CROSS JOIN n");
            for (String create:definitions.values()) sql.execSQL(create);
            sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            AssistRecommendationCache.endBulkTags(sql);
            LibrarySchema.bumpLibraryRevision(sql);
            TagSearchIndex.bumpRevision(sql);
            sql.setTransactionSuccessful();
        } finally { sql.endTransaction(); }
        TagCatalogCache.invalidate();
        TagSearchIndex.invalidate();
        assertEquals(images*density,f.scalar("SELECT COUNT(*) FROM media_tags"));
        assertEquals(aliases,f.scalar("SELECT COUNT(*) FROM tag_aliases"));
        System.out.println("QUALITY seed tags="+tags+" aliases="+aliases+" images="+images+" links="+(images*density)
                +" ms="+(System.nanoTime()-begin)/1_000_000);
    }

    private String explain(String query) {
        StringJoiner steps=new StringJoiner(" | ");
        try (var rows=sql.rawQuery("EXPLAIN QUERY PLAN "+query,null)) {
            while (rows.moveToNext()) steps.add(rows.getString(3));
        }
        return steps.toString();
    }

    private static long heap() {
        var runtime=Runtime.getRuntime();
        return (runtime.totalMemory()-runtime.freeMemory())/1024;
    }

    private static final class Sample extends Thread {
        volatile long peak=heap();

        @Override public void run() {
            try {
                while (!isInterrupted()) {
                    peak=Math.max(peak,heap());
                    Thread.sleep(20);
                }
            } catch (InterruptedException done) { /* sampler stopped */ }
        }
    }

    private void trial(int tags,int round) throws Exception {
        System.gc();
        var scan=new TagQualityScan(f.context);
        int changes=f.scalar("SELECT total_changes()");
        var sample=new Sample();
        long initial=sample.peak;
        sample.start();
        try {
            var timings=new ArrayList<Long>();
            long start=System.nanoTime();
            scan.run(all,new CancellationSignal(),s->timings.add((System.nanoTime()-start)/1_000_000));
            long ready=System.nanoTime();
            assertTrue(scan.current());
            assertEquals(tags,scan.checked());
            assertTrue(scan.findings().stream().anyMatch(hit->hit.type()==Type.NEAR
                    && hit.ids().equals(List.of(1L,2L))));
            assertFalse(scan.findings().stream().anyMatch(hit->hit.type()==Type.REFERENCE));
            long refresh=System.nanoTime();
            var hot=scan.refresh(List.of(1L),new CancellationSignal());
            long end=System.nanoTime();
            assertTrue(hot.current());
            assertEquals(scan.findings(),hot.findings());
            assertEquals(changes,f.scalar("SELECT total_changes()"));
            assertEquals(0,f.scalar("SELECT COUNT(*) FROM sidecar_jobs"));
            System.out.println("QUALITY trial="+round+" tags="+tags+" progressMs="+timings
                    +" scanMs="+(ready-start)/1_000_000+" refreshMs="+(end-refresh)/1_000_000
                    +" javaStartKiB="+initial+" javaPeakKiB="+Math.max(heap(),sample.peak));
        } finally {
            sample.interrupt();
            sample.join();
        }
    }

    private void browse(int tags,String phase) {
        long[] read=new long[12],search=new long[12];
        var q=new LibraryQuery();
        q.sort="modified";
        for (int i=0;i<read.length;i++) {
            long start=System.nanoTime();
            assertTrue(TagSearchIndex.search(TagSearchIndex.snapshot(sql),"spelling_1",null).contains(1L));
            long found=System.nanoTime();
            assertEquals(120,q.page(f.db,(i%5)*120,120).size());
            read[i]=(System.nanoTime()-found)/1000;
            search[i]=(found-start)/1000;
        }
        Arrays.sort(read);
        Arrays.sort(search);
        System.out.println("QUALITY browse="+phase+" tags="+tags+" pageP50us="+read[6]+" searchP50us="+search[6]);
    }

    private void exercise(int tags,int aliases,int images,int density) throws Exception {
        seed(tags,aliases,images,density);
        assertEquals(tags,TagQualityScan.count(f.context,all,new CancellationSignal()));
        String probe=explain("SELECT mt.media_id FROM media_tags mt CROSS JOIN media m ON m.id=mt.media_id"
                +" WHERE mt.tag_id=1 AND m.offline=0 AND "+IntegrityLibrary.VISIBLE+" LIMIT 1");
        assertTrue(probe,probe.contains("idx_media_tags_tag_media") && probe.contains("SEARCH")
                && probe.contains("tag_id=?"));
        System.out.println("QUALITY witness="+probe+" references="+explain("SELECT 1 FROM"
                +" (SELECT DISTINCT tag_id FROM media_tags) r LEFT JOIN tags t ON t.id=r.tag_id"
                +" WHERE t.id IS NULL LIMIT 1"));
        for (int i=1;i<=3;i++) trial(tags,i);
        browse(tags,"before");
        var started=new CountDownLatch(1);
        var worker=Executors.newSingleThreadExecutor();
        try {
            var active=worker.submit(()->{
                var scan=new TagQualityScan(f.context);
                scan.run(all,new CancellationSignal(),s->started.countDown());
                return scan.checked();
            });
            assertTrue(started.await(10,TimeUnit.SECONDS));
            browse(tags,"during");
            assertEquals(tags,(int)active.get(45,TimeUnit.SECONDS));
        } finally { worker.shutdownNow(); }
        browse(tags,"after");
        int baseline=f.scalar("SELECT total_changes()");
        var cancellation=new CancellationSignal();
        var aborted=new TagQualityScan(f.context);
        assertThrows(OperationCanceledException.class,()->aborted.run(all,cancellation,s->cancellation.cancel()));
        assertTrue(aborted.findings().isEmpty());
        assertEquals(baseline,f.scalar("SELECT total_changes()"));
    }

    @Test public void everyday() throws Exception { exercise(1_000,500,1_000,3); }

    @Test public void largeOrThreeMillionLinks() throws Exception {
        if ("1".equals(System.getenv("ANIMESHELF_QUALITY_STRESS"))) exercise(50_000,100_000,100_000,30);
        else exercise(10_000,20_000,50_000,3);
    }

    @Test public void fiveThousandSpellingsAreOneBucketNotMillionsOfPairs() {
        sql.beginTransaction();
        try (var insert=sql.compileStatement("INSERT INTO tags(name) VALUES(?)")) {
            for (int i=0;i<5000;i++) {
                String raw=Integer.toBinaryString(8192+i).substring(1).replace('0','a').replace('1','A');
                insert.bindString(1,raw);
                insert.executeInsert();
            }
            sql.setTransactionSuccessful();
        } finally { sql.endTransaction(); }
        sql.execSQL("INSERT INTO tag_aliases(alias,tag_id) SELECT replace(name,'a','ａ'),id"
                +" FROM tags WHERE name LIKE '%a%' AND instr(name,'a')>0 LIMIT 1");
        int changes=f.scalar("SELECT total_changes()");
        var scan=new TagQualityScan(f.context);
        long start=System.nanoTime();
        scan.run(all,new CancellationSignal(),s->{});
        long groups=0;
        for (var hit:scan.findings()) if (hit.type()==Type.NEAR) {
            assertEquals(5000,hit.ids().size());
            groups++;
        }
        assertEquals(1,groups);
        assertEquals(changes,f.scalar("SELECT total_changes()"));
        System.out.println("QUALITY bucket=5000 groups="+groups+" ms="+(System.nanoTime()-start)/1_000_000);
    }
}
