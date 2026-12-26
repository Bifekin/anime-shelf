package com.animeshelf.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.provider.DocumentsContract;
import com.animeshelf.app.Integrity.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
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

    @Test public void standardRetryReadsOnlyKnownOrphansAndSeparatesMediaTotals() throws Exception {
        write("specific.xmp",new byte[0]);
        try (var first=new IntegrityScan(f.context,control,folder(false),true,null,ignored->{})) {
            first.run();
            assertEquals(0,first.reads);
            assertEquals(1,first.progress(Phase.DONE,"").extras().orphans());
            write("new.xmp",packet);
            try (var retry=new IntegrityScan(f.context,control,folder(false),true,first,ignored->{})) {
                retry.run();
                var p=retry.progress(Phase.DONE,"");
                assertEquals(1,retry.reads);
                assertEquals(0,p.total());
                assertEquals(0,p.review());
                assertEquals(1,p.extras().orphans());
                assertEquals(1,retry.page(lib,control,"EMPTY","",0).items().size());
                assertTrue(retry.page(lib,control,"INVALID","",0).items().isEmpty());
            }
        }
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

    @Test public void oversizedOrphanIsBlockedWithoutOpeningOrCallingItDamaged() throws Exception {
        File huge=new File(f.directory,"oversize.xmp");
        try (var out=new java.io.RandomAccessFile(huge,"rw")) { out.setLength(16L*1024*1024+1); }
        var review=new IntegrityFolderReview(f.context,folder(true),null);
        review.note(anchor);
        try (var findings=new IntegrityFindings(f.context)) {
            review.finish(lib,control,findings);
            assertEquals(1,review.count());
            assertEquals(1,review.limited());
            assertEquals(0,review.reads());
            assertEquals(0,review.bytes());
            assertTrue(findings.page(lib,control,"INVALID","",0,review.lookup(lib,control)).items().isEmpty());
            Issue item=findings.page(lib,control,"BLOCKED","",0,review.lookup(lib,control)).items().get(0);
            assertEquals(State.BLOCKED,item.state());
            assertTrue(item.code().contains("上限"));
            assertEquals(Flag.ORPHAN,item.flags());
            Issue detail=review.detail(item.id(),lib,control);
            assertEquals(item.state(),detail.state());
            assertEquals(item.code(),detail.code());
            assertNull(detail.decision());
            assertTrue(detail.fields().isEmpty());
        }
    }

    @Test public void replacingOrphanAtSamePathCannotRevealNewFields() throws Exception {
        File file=write("replace.xmp",packet);
        var review=new IntegrityFolderReview(f.context,folder(true),null);
        review.note(anchor);
        try (var findings=new IntegrityFindings(f.context)) {
            review.finish(lib,control,findings);
            Issue item=findings.page(lib,control,"ORPHAN","",0,review.lookup(lib,control)).items().get(0);
            var swap=write("other.tmp",XmpCodec.write(null,Set.of("substituted private value"),1,false));
            Files.move(swap.toPath(),file.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Issue detail=review.detail(item.id(),lib,control);
            assertEquals(State.BLOCKED,detail.state());
            assertEquals(0,detail.flags() & Flag.ORPHAN);
            assertFalse(detail.toString().contains("replace.xmp"));
            assertFalse(detail.toString().contains("substituted private value"));
            assertTrue(detail.fields().isEmpty());
        }
    }

    @Test public void deepReviewRejectsSameLengthSameTimeReplacement() throws Exception {
        File file=write("renamed.xmp",packet);
        var time=Files.getLastModifiedTime(file.toPath());
        var review=new IntegrityFolderReview(f.context,folder(true),null);
        review.note(anchor);
        try (var findings=new IntegrityFindings(f.context)) {
            review.finish(lib,control,findings);
            Issue item=findings.page(lib,control,"ORPHAN","",0,review.lookup(lib,control)).items().get(0);
            byte[] different=new String(packet,StandardCharsets.UTF_8)
                    .replace("private field","changed field").getBytes(StandardCharsets.UTF_8);
            assertEquals(packet.length,different.length);
            assertFalse(java.util.Arrays.equals(packet,different));
            Files.write(file.toPath(),different);
            Files.setLastModifiedTime(file.toPath(),time);
            Issue detail=review.detail(item.id(),lib,control);
            assertEquals(State.BLOCKED,detail.state());
            assertEquals(0,detail.flags() & Flag.ORPHAN);
            assertTrue(detail.fields().isEmpty());
            assertFalse(detail.toString().contains("renamed.xmp"));
            assertFalse(detail.toString().contains("changed field"));
        }
    }

    @Test public void bodyOutcomesKeepOwnershipSeparateAndCountOnlyActualReads() throws Exception {
        byte[] truncated=java.util.Arrays.copyOf(packet,packet.length/2);
        byte[] nested=("<a>".repeat(129)+"</a>".repeat(129)).getBytes(StandardCharsets.UTF_8);
        byte[] wide=("<a>"+"<b/>".repeat(131073)+"</a>").getBytes(StandardCharsets.UTF_8);
        write("normal.xmp",packet);
        write("truncated.xmp",truncated);
        write("empty.xmp",new byte[0]);
        write("nested.xmp",nested);
        write("wide.xmp",wide);
        for (boolean deep:List.of(false,true)) {
            var review=new IntegrityFolderReview(f.context,folder(deep),null);
            review.note(anchor);
            try (var findings=new IntegrityFindings(f.context)) {
                review.finish(lib,control,findings);
                assertFalse(review.blocked());
                assertEquals(5,review.count());
                assertEquals(deep?5:0,review.reads());
                assertEquals(deep?packet.length+truncated.length+nested.length+wide.length:0,review.bytes());
                var page=findings.page(lib,control,"ORPHAN","",0,review.lookup(lib,control));
                assertEquals(5,page.items().size());
                assertFalse(page.toString().contains("private field"));
                for (Issue item:page.items()) {
                    assertTrue(item.fields().isEmpty());
                    assertNull(item.decision());
                    if (!deep) {
                        assertEquals("疑似未配对 · 未读正文",item.code());
                        assertEquals(Flag.ORPHAN,item.flags());
                        continue;
                    }
                    Issue detail=review.detail(item.id(),lib,control);
                    assertEquals(item.state(),detail.state());
                    assertEquals(item.flags(),detail.flags());
                    assertEquals(item.code(),detail.code());
                    assertNull(detail.decision());
                    switch(item.title()) {
                        case "normal.xmp" -> assertEquals("疑似未配对 · 正文可读",item.code());
                        case "truncated.xmp" -> assertEquals(Flag.ORPHAN|Flag.INVALID,item.flags());
                        case "empty.xmp" -> assertEquals(Flag.ORPHAN|Flag.EMPTY,item.flags());
                        case "nested.xmp","wide.xmp" -> {
                            assertEquals(State.BLOCKED,item.state());
                            assertTrue(item.code().contains("上限"));
                            assertEquals(Flag.ORPHAN,item.flags());
                        }
                        default -> fail(item.title());
                    }
                }
                assertEquals(deep?2:0,review.limited());
                for (String filter:List.of("EMPTY","INVALID","BLOCKED"))
                    assertEquals(deep?filter.equals("BLOCKED")?2:1:0,
                            findings.page(lib,control,filter,"",0,review.lookup(lib,control)).items().size());
                assertEquals(deep?5:0,review.reads());
            }
        }
    }

    @Test public void exactlySixteenMiBIsParsed() throws Exception {
        byte[] data=java.util.Arrays.copyOf(packet,16*1024*1024);
        java.util.Arrays.fill(data,packet.length,data.length,(byte)' ');
        write("exact.xmp",data);
        var review=new IntegrityFolderReview(f.context,folder(true),null);
        review.note(anchor);
        try (var findings=new IntegrityFindings(f.context)) {
            review.finish(lib,control,findings);
            assertEquals(1,review.reads());
            assertEquals(data.length,review.bytes());
            assertEquals(0,review.limited());
            Issue item=findings.page(lib,control,"ORPHAN","",0,review.lookup(lib,control)).items().get(0);
            assertEquals("疑似未配对 · 正文可读",item.code());
        }
    }

    @Test public void unknownLengthStopsAtFirstExcessByteAndCandidateCapPrecedesReads() throws Exception {
        Uri tree=DocumentsContract.buildTreeDocumentUri(FolderRules.STORAGE_PROVIDER,"primary:Sample");
        Uri parent=DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Sample");
        Uri photo=DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Sample/anchor.jpg");
        Uri side=DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Sample/0.xmp");
        int[] size={1};
        Bundle extras=new Bundle();
        ShadowContentResolver.registerProviderInternal(FolderRules.STORAGE_PROVIDER,new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(Uri uri,String[] columns,String filter,String[] args,String sort) {
                MatrixCursor c=new MatrixCursor(columns);
                c.addRow(new Object[]{DocumentsContract.getDocumentId(photo),"anchor.jpg",32L,17L,"image/jpeg"});
                for (int i=0;i<size[0];i++)
                    c.addRow(new Object[]{"primary:Sample/"+i+".xmp",i+".xmp",null,null,"application/rdf+xml"});
                c.setExtras(extras);
                return c;
            }
            @Override public String getType(Uri uri) { return null; }
            @Override public Uri insert(Uri uri,ContentValues values) { throw new AssertionError(); }
            @Override public int delete(Uri uri,String where,String[] args) { throw new AssertionError(); }
            @Override public int update(Uri uri,ContentValues values,String where,String[] args) { throw new AssertionError(); }
        });
        var resolver=f.context.getContentResolver();
        resolver.takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        var image=new Row(10,"primary","Sample/","anchor.jpg","",photo.toString(),parent.toString(),
                false,false,0,false,0,"","",0,0,1,"",32,17);
        try {
            Shadows.shadowOf(resolver).registerInputStreamSupplier(side,
                    ()->new ByteArrayInputStream(new byte[16*1024*1024+999]));
            var stats=new IntegrityOrphans.Stats();
            var found=new java.util.ArrayList<Orphan>();
            IntegrityOrphans.inspect(f.context,control,image,true,k->true,found::add,stats);
            assertEquals(1,stats.reads);
            assertEquals(16L*1024*1024+1,stats.bytes);
            assertEquals(1,found.size());
            assertEquals(State.BLOCKED,found.get(0).state());
            assertEquals(Flag.ORPHAN,found.get(0).flags());
            found.clear();
            extras.putBoolean(DocumentsContract.EXTRA_LOADING,true);
            assertThrows(IllegalStateException.class,()->IntegrityOrphans.inspect(
                    f.context,control,image,true,k->true,found::add,stats));
            extras.clear();
            size[0]=8193;
            var limit=assertThrows(IntegrityOrphans.Limit.class,()->IntegrityOrphans.inspect(
                    f.context,control,image,true,k->true,found::add,stats));
            assertTrue(limit.getMessage().contains("8,192"));
            assertTrue(found.isEmpty());
            assertEquals(1,stats.reads);
            size[0]=8192;
            int[] count={0};
            IntegrityOrphans.inspect(f.context,control,image,false,k->true,entry->count[0]++,stats);
            assertEquals(8192,count[0]);
            assertEquals(1,stats.reads);
        } finally {
            resolver.releasePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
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
