package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import com.animeshelf.app.Integrity.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class IntegrityFolderReviewTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private final Control control=new Control() {
        final CancellationSignal signal=new CancellationSignal();
        public void check(){ signal.throwIfCanceled(); }
        public CancellationSignal signal(){ return signal; }
    };
    private SQLiteDatabase sql;
    private IntegrityLibrary lib;
    private Row anchor;
    private byte[] packet;

    @Before public void setUp() throws Exception {
        f.setup();
        sql=f.db.getWritableDatabase();
        var item=f.media("anchor.png");
        sql.execSQL("UPDATE media SET date_modified=? WHERE id=?",new Object[]{new File(item.path).lastModified(),item.id});
        lib=new IntegrityLibrary(f.context,control);
        anchor=lib.verify(new long[]{item.id}).get(item.id);
        packet=XmpCodec.write(null,Set.of("private field"),4,true);
    }

    @After public void close() { f.close(); }

    private Scope folder(boolean deep) {
        return new Scope(Kind.FOLDER,"primary|Test",false,null,"Test",deep,true);
    }

    private File write(String name,byte[] content) throws Exception {
        File file=new File(f.directory,name);
        Files.write(file.toPath(),content);
        return file;
    }

    @Test public void explicitFolderOnlyAndNoUnsupportedOrLegacyOwnersAreMisclassified() throws Exception {
        write("anchor.xmp",packet);
        write("unknown.abc",new byte[]{1});
        write("unknown.xmp",packet);
        write("old.png.xmp",packet);
        write(".private.xmp",packet);
        write("alone.xmp",packet);
        int before=f.scalar("SELECT total_changes()");
        for (Scope scope : List.of(Scope.all(),new Scope(Kind.FOLDER,"primary|Test",false,null,"Test"),
                new Scope(Kind.FOLDER,"primary|Test",true,null,"Test",true,true),
                new Scope(Kind.PICKS,"",false,new long[]{anchor.id()},"pick",true,true))) {
            try (var findings=new IntegrityFindings(f.context)) {
                var review=new IntegrityFolderReview(f.context,scope,null);
                review.note(anchor);
                review.finish(lib,control,findings);
                assertEquals(0,findings.count());
            }
        }
        try (var findings=new IntegrityFindings(f.context)) {
            var review=new IntegrityFolderReview(f.context,folder(false),null);
            review.note(anchor);
            review.finish(lib,control,findings);
            assertEquals(1,review.count());
            assertEquals(0,review.reads());
            Page page=findings.page(lib,control,"ORPHAN","",0,review.lookup(lib,control));
            assertEquals(1,page.items().size());
            Issue listed=page.items().get(0);
            assertEquals("alone.xmp",listed.title());
            assertTrue(listed.id()<0);
            assertTrue(listed.fields().isEmpty());
            assertFalse(listed.toString().contains("private field"));
            Issue detail=review.detail(listed.id(),lib,control);
            assertNull(detail.decision());
            assertEquals(3,detail.fields().size());
            assertTrue(detail.fields().get(0).external().contains("private field"));
        }
        assertEquals(before,f.scalar("SELECT total_changes()"));
    }

    @Test public void newlyMatchedFileStopsDisplayingAndRetryDoesNotExpandToNewNames() throws Exception {
        write("one.xmp",packet);
        write("two.xmp",packet);
        try (var scan=new IntegrityScan(f.context,control,folder(true),true,null,ignored->{})) {
            scan.run();
            var page=scan.page(lib,control,"ORPHAN","",0);
            assertEquals(2,page.items().size());
            var first=page.items().get(0);
            assertEquals("one.xmp",first.title());
            write("one.unknown",new byte[]{1});
            write("other.xmp",packet);
            var unavailable=scan.detail(first,lib,control);
            assertEquals(State.BLOCKED,unavailable.state());
            assertFalse(unavailable.toString().contains("one.xmp"));
            assertFalse(unavailable.toString().contains("private field"));
            try (var retry=new IntegrityScan(f.context,control,folder(true),true,scan,ignored->{})) {
                retry.run();
                assertEquals(0,retry.progress(Phase.DONE,"").total());
                var subset=retry.page(lib,control,"ORPHAN","",0);
                assertEquals(1,subset.items().size());
                assertEquals("two.xmp",subset.items().get(0).title());
            }
        }
    }

    @Test public void protectedDirectoryAndLateRevocationRevealNoNamesOrFields() throws Exception {
        write("secret.xmp",packet);
        try (var active=new IntegrityFindings(f.context); var denied=new IntegrityFindings(f.context)) {
            var review=new IntegrityFolderReview(f.context,folder(true),null);
            review.note(anchor);
            review.finish(lib,control,active);
            assertEquals(1,review.count());
            sql.execSQL("UPDATE media SET hidden=1");
            var page=active.page(lib,control,"ORPHAN","",0,review.lookup(lib,control));
            Issue item=page.items().get(0);
            assertEquals(State.BLOCKED,item.state());
            assertFalse(item.toString().contains("secret.xmp"));
            assertEquals("",item.folder());
            assertTrue(review.detail(item.id(),lib,control).fields().isEmpty());
            var unavailable=new IntegrityFolderReview(f.context,folder(true),null);
            unavailable.note(anchor);
            unavailable.finish(lib,control,denied);
            assertTrue(unavailable.blocked());
            assertEquals(0,unavailable.count());
            assertEquals(1,denied.count());
        }
    }

    @Test public void cancellationDiscardsProvisionalKeysAndResumePublishesOnlyOnce() throws Exception {
        write("a.xmp",packet);
        write("b.xmp",packet);
        var review=new IntegrityFolderReview(f.context,folder(true),null);
        review.note(anchor);
        try (var findings=new IntegrityFindings(f.context)) {
            var pause=new Control() {
                int n;
                public CancellationSignal signal() { return control.signal(); }
                public void check() { if (++n==6) throw new OperationCanceledException(); }
            };
            assertThrows(OperationCanceledException.class,()->review.finish(lib,pause,findings));
            assertEquals(0,findings.count());
            review.finish(lib,control,findings);
            review.finish(lib,control,findings);
            assertEquals(2,findings.count());
            assertEquals(2,review.reads());
        }
    }

    @Test public void pageBoundaryAndMalformedCandidateKeepTheirOwnIds() throws Exception {
        for (int i=0;i<101;i++) write("x"+i+".xmp",packet);
        write("broken.xmp",new byte[]{1,2});
        var review=new IntegrityFolderReview(f.context,folder(true),null);
        review.note(anchor);
        try (var findings=new IntegrityFindings(f.context)) {
            review.finish(lib,control,findings);
            var first=findings.page(lib,control,"ORPHAN","",0,review.lookup(lib,control));
            var second=findings.page(lib,control,"ORPHAN","",1,review.lookup(lib,control));
            assertEquals(100,first.items().size());
            assertTrue(first.more());
            assertEquals(2,second.items().size());
            assertFalse(second.more());
            assertTrue(second.items().stream().noneMatch(first.items()::contains));
            var failed=findings.page(lib,control,"INVALID","",0,review.lookup(lib,control));
            assertEquals(1,failed.items().size());
            assertEquals("broken.xmp",failed.items().get(0).title());
            assertTrue(review.detail(failed.items().get(0).id(),lib,control).fields().isEmpty());
        }
    }
}
