package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import android.os.Looper;
import android.os.OperationCanceledException;

import com.animeshelf.app.Integrity.*;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.io.File;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class IntegrityRecheckTest {
    final LibraryDatabaseTest fixture=new LibraryDatabaseTest();
    SQLiteDatabase db;
    private final Control control=new Control() {
        final CancellationSignal stop=new CancellationSignal();
        public void check(){ stop.throwIfCanceled(); }
        public CancellationSignal signal(){ return stop; }
    };

    @Before public void setup() throws Exception {
        fixture.setup();
        db=fixture.db.getWritableDatabase();
    }

    @After public void close() { fixture.close(); }

    private long image(String name) throws Exception {
        var m=fixture.media(name+".png");
        db.execSQL("UPDATE media SET date_modified=? WHERE id=?",new Object[]{new File(m.path).lastModified(),m.id});
        return m.id;
    }

    @Test public void retryDoesNotForgetContentDifferenceFoundAfterFileReturned() throws Exception {
        long id=image("retry");
        fixture.db.addTagToMedia(id,"夏天","MANUAL",1);
        assertTrue(new SidecarManager(fixture.context,fixture.db).exportById(id));
        File file=new File(fixture.directory,"retry.xmp");
        long stamp=file.lastModified(), size=file.length();
        Files.delete(file.toPath());
        var lib=new IntegrityLibrary(fixture.context,control);
        try (var scan=new IntegrityScan(fixture.context,control,Scope.all(),true,null,p->{})) {
            scan.run();
            var missing=scan.page(lib,control,"MISSING","",0).items().get(0);
            Files.write(file.toPath(),XmpCodec.write(null,Set.of("冬天"),0,false));
            assertEquals(size,file.length());
            assertTrue(file.setLastModified(stamp));
            assertTrue((scan.detail(missing,lib,control).flags()&Flag.DIFFERENT)!=0);
            try (var repeat=new IntegrityScan(fixture.context,control,Scope.all(),true,scan,p->{})) {
                repeat.run();
                assertEquals(1,repeat.page(lib,control,"DIFFERENT","",0).items().size());
                assertEquals(1,repeat.reads);
            }
        }
    }

    @Test public void explicitRefreshIsIdempotentAndDoesNotEraseIndependentFindings() throws Exception {
        long id=image("repair");
        fixture.db.setRating(id,3);
        assertTrue(new SidecarManager(fixture.context,fixture.db).exportById(id));
        File side=new File(fixture.directory,"repair.xmp");
        byte[] original=Files.readAllBytes(side.toPath());
        Files.delete(side.toPath());
        var lib=new IntegrityLibrary(fixture.context,control);
        try (var scan=new IntegrityScan(fixture.context,control,Scope.all(),true,null,p->{})) {
            scan.run();
            var first=scan.page(lib,control,"MISSING","",0).items().get(0);
            int changed=fixture.scalar("SELECT total_changes()");
            Files.write(side.toPath(),XmpCodec.write(null,Set.of("新增"),4,false));
            var differences=scan.prepare(first,lib,control);
            assertFalse(differences.clean());
            assertEquals(1,scan.page(lib,control,"MISSING","",0).items().size());
            scan.apply(differences);
            assertTrue(scan.page(lib,control,"MISSING","",0).items().isEmpty());
            assertEquals(1,scan.page(lib,control,"DIFFERENT","",0).items().size());
            assertEquals(1,scan.page(lib,control,"CHANGED","",0).items().size());
            assertEquals(1,scan.progress(Phase.DONE,"").review());
            Files.write(side.toPath(),original);
            assertEquals(State.VERIFIED,scan.detail(first,lib,control).state());
            assertEquals(1,scan.findings.count());
            var checked=scan.prepare(first,lib,control);
            assertTrue(checked.clean());
            scan.apply(checked);
            scan.apply(checked);
            assertNull(scan.prepare(first,lib,control));
            var p=scan.progress(Phase.DONE,"");
            assertEquals(0,p.issues());
            assertEquals(0,p.review());
            assertEquals(1,p.verified());
            assertEquals(changed,fixture.scalar("SELECT total_changes()"));
            assertArrayEquals(original,Files.readAllBytes(side.toPath()));
        }
    }

    @Test public void unavailableItemRemainsInTheListWithoutItsName() throws Exception {
        long id=image("hidden");
        fixture.db.setRating(id,3);
        var lib=new IntegrityLibrary(fixture.context,control);
        try (var scan=new IntegrityScan(fixture.context,control,Scope.all(),true,null,p->{})) {
            scan.run();
            var first=scan.page(lib,control,"PENDING","",0).items().get(0);
            db.execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{id});
            var checked=scan.prepare(first,lib,control);
            assertFalse(checked.clean());
            scan.apply(checked);
            assertEquals(1,scan.progress(Phase.DONE,"").blocked());
            assertEquals(0,scan.progress(Phase.DONE,"").pending());
            assertFalse(scan.page(lib,control,"BLOCKED","",0).items().get(0).title().contains("hidden"));
        }
    }

    private static void await(BooleanSupplier done) throws Exception {
        for (int i=0;i<400 && !done.getAsBoolean();i++) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(10);
        }
        assertTrue(done.getAsBoolean());
    }

    @Test public void cancelledRefreshAndDoubleTapCannotConsumeOldGrantOrMoveCountTwice() throws Exception {
        long id=image("once");
        fixture.db.setRating(id,4);
        assertTrue(new SidecarManager(fixture.context,fixture.db).exportById(id));
        File file=new File(fixture.directory,"once.xmp");
        byte[] saved=Files.readAllBytes(file.toPath());
        Files.delete(file.toPath());
        var session=new IntegritySession(fixture.context);
        try {
            session.start(Scope.all(),true);
            await(()->session.progress().phase()==Phase.DONE);
            var rows=new ArrayList<Issue>();
            session.page("","",0,p->rows.addAll(p.items()));
            await(()->!rows.isEmpty());
            session.detail(rows.get(0),rows::add);
            await(()->rows.size()==2);
            Issue old=rows.get(1);
            assertNotNull(old.decision());
            Files.write(file.toPath(),saved);
            var stale=new AtomicBoolean();
            session.recheckOne(old,r->stale.set(true));
            session.detachQueries();
            var messages=new ArrayList<IntegrityScan.Outcome>();
            session.resolveReview(old,"library",messages::add);
            assertTrue(messages.get(0).stale());
            assertEquals(1,session.progress().issues());
            var results=new ArrayList<IntegrityScan.Checked>();
            session.recheckOne(old,r->stale.set(true));
            session.recheckOne(old,results::add);
            await(()->!results.isEmpty());
            assertTrue(results.get(0).clean());
            assertFalse(stale.get());
            assertEquals(0,session.progress().issues());
            assertEquals(1,session.progress().verified());
        } finally { session.invalidate(); }
    }

    @Test public void hundredExplicitChecksClearOnlyTheLastPageAndLeaveOneRetryTarget() throws Exception {
        var copies=new HashMap<Long,byte[]>();
        var manager=new SidecarManager(fixture.context,fixture.db);
        for (int n=0;n<101;n++) {
            long id=image("page"+n);
            fixture.db.setRating(id,3);
            assertTrue(manager.exportById(id));
            var file=new File(fixture.directory,"page"+n+".xmp");
            copies.put(id,Files.readAllBytes(file.toPath()));
            Files.delete(file.toPath());
        }
        var lib=new IntegrityLibrary(fixture.context,control);
        try (var scan=new IntegrityScan(fixture.context,control,Scope.all(),true,null,p->{})) {
            scan.run();
            var first=scan.page(lib,control,"MISSING","",0);
            assertEquals(100,first.items().size());
            assertTrue(first.more());
            var last=scan.page(lib,control,"MISSING","",1).items().get(0);
            var items=new ArrayList<>(first.items());
            var remaining=items.remove(0);
            items.add(0,last);
            int changes=fixture.scalar("SELECT total_changes()");
            for (Issue item:items) {
                var file=new File(fixture.directory,SidecarManager.baseName(item.title())+".xmp");
                Files.write(file.toPath(),copies.get(item.id()));
                var check=scan.prepare(item,lib,control);
                assertTrue(check.clean());
                scan.apply(check);
                if (item==last) {
                    var back=scan.page(lib,control,"MISSING","",1);
                    assertEquals(0,back.index());
                    assertEquals(100,back.items().size());
                    assertFalse(back.more());
                }
            }
            assertEquals(100,scan.progress(Phase.DONE,"").verified());
            assertEquals(1,scan.progress(Phase.DONE,"").review());
            assertEquals(remaining.id(),scan.page(lib,control,"REVIEW","",0).items().get(0).id());
            try (var retry=new IntegrityScan(fixture.context,control,Scope.all(),true,scan,p->{})) {
                retry.run();
                assertEquals(1,retry.progress(Phase.DONE,"").total());
                assertEquals(1,retry.findings.count());
                assertEquals(0,retry.reads);
            }
            assertEquals(changes,fixture.scalar("SELECT total_changes()"));
        }
    }

    @Test public void twoBrokenCoversRemainIndividuallyAddressable() {
        db.execSQL("INSERT INTO albums(id,name,cover_media_id) VALUES(1,'first',421),(2,'second',423)");
        try (var scan=new IntegrityScan(fixture.context,control,Scope.all(),false,null,p->{})) {
            scan.run();
            var list=scan.page(new IntegrityLibrary(fixture.context,control),control,"RELATION","",0).items();
            assertEquals(2,list.size());
            var p=scan.progress(Phase.DONE,"");
            assertEquals(2,p.extras().relations());
            assertEquals(0,p.review());
            assertEquals(0,p.total());
            assertNotEquals(list.get(0).id(),list.get(1).id());
        }
    }
}
