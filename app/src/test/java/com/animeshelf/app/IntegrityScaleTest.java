package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;

import com.animeshelf.app.Integrity.*;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;

import java.io.File;
import java.nio.file.Files;
import java.util.*;

import static org.junit.Assert.*;

/** Includes full DB-to-report flow. File fixtures have empty originals and actual XMP bodies. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class IntegrityScaleTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private final Control control=new Control() {
        final CancellationSignal signal=new CancellationSignal();
        public void check() { signal.throwIfCanceled(); }
        public CancellationSignal signal() { return signal; }
    };
    private SQLiteDatabase db;
    @Before public void setUp() throws Exception { f.setup(); db=f.db.getWritableDatabase(); }
    @After public void close() { f.close(); }

    private void seed(int start,int end,byte[] raw) throws Exception {
        String hash=raw==null ? "" : StorageAccess.hash(raw);
        db.beginTransaction();
        try (var row=db.compileStatement("INSERT INTO media(uri,path,name,volume,relative_path,folder_key,sidecar_key)"
                     +" VALUES(?,?,?,'primary','Set/','Set',?)");
             var job=db.compileStatement("INSERT INTO sidecar_jobs(media_id,status,baseline_hash,file_modified,file_size)"
                     +" VALUES(?,'SAVED',?,?,?)")) {
            db.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            for (int i=start;i<end;i++) {
                String base="sample"+i;
                File image=new File(f.directory,base+".png");
                row.bindString(1,image.toURI().toASCIIString());
                row.bindString(2,image.getAbsolutePath());
                row.bindString(3,image.getName());
                row.bindString(4,LibrarySchema.key("primary","Set/",image.getName()));
                long id=row.executeInsert();
                if (raw==null) continue;
                assertTrue(image.createNewFile());
                File side=new File(f.directory,base+".xmp");
                Files.write(side.toPath(), raw);
                job.bindLong(1,id);
                job.bindString(2,hash);
                job.bindLong(3,i%100==0 ? 1 : side.lastModified());
                job.bindLong(4,raw.length);
                job.executeInsert();
            }
            db.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    @Test public void quickCheckNeverProbesMissingOriginalsOrExpandsStacks() throws Exception {
        int start=0;
        for (int total : new int[]{10000,50000,100000}) {
            seed(start,total,null);
            if (total==100000) {
                db.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at)"
                        +" SELECT id,id,1,1 FROM media WHERE (id-1)%10=0");
                db.execSQL("INSERT INTO media_stack_items(media_id,stack_id) SELECT id,id-((id-1)%10) FROM media");
                assertEquals(10000,f.scalar("SELECT count(*) FROM media_stacks"));
            }
            measure(total,false);
            start=total;
        }
    }

    private void browse(int total,String stage) {
        var query=new LibraryQuery();
        query.sort="modified";
        long[] elapsed=new long[20];
        for (int i=0;i<elapsed.length;i++) {
            long start=System.nanoTime();
            var items=query.page(f.db,i*240,240);
            elapsed[i]=(System.nanoTime()-start)/1000;
            assertEquals(240,items.size());
        }
        Arrays.sort(elapsed);
        System.out.println("INTEGRITY browse="+stage+" total="+total+" p50us="+elapsed[10]+" p95us="+elapsed[18]);
    }

    @Test public void galleryPagesRemainAvailableDuringAndAfterReadOnlyCheck() throws Exception {
        int start=0;
        for (int total : new int[]{50_000,100_000}) {
            seed(start,total,null);
            var started=new java.util.concurrent.CountDownLatch(1);
            var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
            try (var scan=new IntegrityScan(f.context,control,Scope.all(),false,null,p->{
                if (p.total()>0 && p.message().contains("图库记录")) started.countDown();
            })) {
                browse(total,"before");
                var reading=worker.submit(scan::run);
                assertTrue(started.await(30,java.util.concurrent.TimeUnit.SECONDS));
                assertFalse(reading.isDone());
                browse(total,"during");
                reading.get(60,java.util.concurrent.TimeUnit.SECONDS);
                assertEquals(total,scan.progress(Phase.DONE,"").processed());
                assertEquals(0,scan.reads);
                browse(total,"after");
            } finally {
                worker.shutdownNow();
            }
            start=total;
        }
    }

    @Test public void singleFolderChangedOnePercentReadsOnlyChangedBodies() throws Exception {
        byte[] data=XmpCodec.write(null,List.of(),0,false);
        int start=0;
        for (int total : new int[]{100,1000,5000,20000}) {
            seed(start,total,data);
            measure(total,true);
            start=total;
        }
    }

    // Set ANIMESHELF_INTEGRITY_100K=1 to exercise the full 200k-entry fallback on demand.
    @Test public void sparsePicksAndFullDirectoryUseBoundedPasses() throws Exception {
        int total="1".equals(System.getenv("ANIMESHELF_INTEGRITY_100K")) ? 100_000 : 1_000;
        byte[] raw=XmpCodec.write(null,List.of(),0,false);
        seed(0,total,raw);
        long[] ids=new long[total];
        int n=0;
        try (var rows=db.rawQuery("SELECT id FROM media ORDER BY id",null)) {
            while (rows.moveToNext()) ids[n++]=rows.getLong(0);
        }
        assertEquals(total,n);
        for (int count:new int[]{1,10,1_000,total}) {
            long[] picks=new long[count];
            int expected=0;
            for (int i=0;i<count;i++) {
                int position=(int)((long)i*(total-1)/Math.max(1,count-1));
                picks[i]=ids[position];
                if (position%100==0) expected++;
            }
            var scope=count==total ? Scope.all() : new Scope(Kind.PICKS,"",false,picks,"选区");
            long start=System.nanoTime();
            try (var scan=new IntegrityScan(f.context,control,scope,true,null,p->{})) {
                scan.run();
                var p=scan.progress(Phase.DONE,"");
                System.out.println("INTEGRITY directory="+total+" picked="+count+" listings="+scan.listings
                        +" reads="+scan.reads+" bytes="+scan.bytes+" ms="+(System.nanoTime()-start)/1_000_000);
                assertEquals(count,p.processed());
                assertEquals(count,p.files());
                assertEquals(0,p.issues());
                assertEquals(expected,p.verified());
                assertEquals(expected,scan.reads);
                assertEquals((long)expected*raw.length,scan.bytes);
                assertEquals(count-expected,p.unchanged());
                assertEquals(total<=1_000 ? 1 : count==total ? 5 : 2,scan.listings);
            }
            if (count==total) break;
        }
    }

    @Test public void deepCheckVerifiesEveryUniqueBodyEvenWithUnchangedSizeAndTime() throws Exception {
        int total=1000;
        seed(0,total,XmpCodec.write(null,List.of(),0,false));
        Scope scope=new Scope(Kind.ALL,"",false,null,"全部图库",true,false);
        for (int trial=1;trial<=3;trial++) {
            long start=System.nanoTime();
            try (var scan=new IntegrityScan(f.context,control,scope,true,null,p->{})) {
                scan.run();
                var p=scan.progress(Phase.DONE,"");
                System.out.println("INTEGRITY deep "+total+" trial="+trial+" ms="+(System.nanoTime()-start)/1000000
                        +" listings="+scan.listings+" reads="+scan.reads+" issues="+p.issues());
                assertEquals(1,scan.listings);
                assertEquals(total,scan.reads);
                assertEquals(total,scan.files);
                assertEquals(total,p.verified());
                assertEquals(0,p.unchanged());
                assertEquals(0,p.issues());
            }
        }
    }

    private void measure(int total,boolean standard) {
        for (int trial=1;trial<=3;trial++) {
            long start=System.nanoTime();
            long[] stages=new long[2];
            try (var scan=new IntegrityScan(f.context,control,Scope.all(),standard,null,p->{
                if (stages[0]==0) stages[0]=System.nanoTime();
                else if (stages[1]==0 && !p.message().contains("图库关系")) stages[1]=System.nanoTime();
            })) {
                scan.run();
                var p=scan.progress(Phase.DONE,"");
                long ms=(System.nanoTime()-start)/1000000;
                System.out.println("INTEGRITY "+(standard?"standard":"quick")+" "+total+" trial="+trial+" ms="+ms
                        +" prepare="+(stages[0]-start)/1000000+" relations="+(stages[1]-stages[0])/1000000
                        +" listings="+scan.listings+" reads="+scan.reads+" blocked="+p.blocked()+" issues="+p.issues());
                assertEquals(total,p.total());
                assertEquals(total,p.processed());
                assertEquals(0,p.issues());
                assertEquals(standard ? 1 : 0,scan.listings);
                assertEquals(standard ? total : 0,scan.files);
                assertEquals(standard ? total/100 : 0,scan.reads);
                assertEquals(standard ? total/100 : 0,p.verified());
                assertEquals(standard ? total-total/100 : 0,p.unchanged());
                assertEquals(standard ? 0 : total,p.normal());
            }
        }
    }
}
