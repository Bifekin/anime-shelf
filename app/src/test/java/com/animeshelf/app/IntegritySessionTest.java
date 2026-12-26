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
public class IntegritySessionTest {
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

    private List<String> snapshot() throws Exception {
        List<String> contents=new ArrayList<>();
        for(String table:new String[]{"media","media_tags","tags","albums","album_items","media_stacks",
                "media_stack_items","sidecar_jobs","sidecar_receipts","metadata_save_runs","metadata_save_items",
                "file_journal","library_settings","scope_roots","scope_definitions","stack_reconcile"}){
            try(var c=db.rawQuery("SELECT * FROM "+table,null)){
                while (c.moveToNext()){
                    String[] values=new String[c.getColumnCount()];
                    for (int i=0;i<values.length;i++) values[i]=c.getString(i);
                    contents.add(table+Arrays.toString(values));
                }
            }
        }
        contents.add("total changes "+fixture.scalar("SELECT total_changes()"));
        try(var paths=Files.newDirectoryStream(fixture.directory.toPath())) {
            for (var p:paths) contents.add(p.getFileName()+" "+p.toFile().lastModified()+" "+StorageAccess.hash(Files.readAllBytes(p)));
        }
        Collections.sort(contents);
        return contents;
    }

    @Test public void standardAndRecheckAreReadOnlyAndKeepIssueScopeFrozen() throws Exception {
        long none=image("unmarked"), edited=image("pending"), missing=image("removed"), odd=image("external");
        fixture.db.setFavorite(edited,true);
        db.execSQL("INSERT OR REPLACE INTO sidecar_jobs(media_id,status,baseline_hash) VALUES(?,'SAVED',?)",
                new Object[]{missing,StorageAccess.hash(new byte[]{1})});
        Files.write(new File(fixture.directory,"external.xmp").toPath(),XmpCodec.write(null,Set.of("private marker"),5,true));
        Files.write(new File(fixture.directory,"removed.xmp.part").toPath(),new byte[]{4,5,6});
        var lib=new IntegrityLibrary(fixture.context,control);
        var before=snapshot();
        try(var quick=new IntegrityScan(fixture.context,control,Scope.all(),false,null,x->{})) {
            quick.run();
            assertEquals(0,quick.listings);
            assertEquals(1,quick.progress(Phase.DONE,"").pending());
            assertEquals(0,quick.files);
        }
        try (var check=new IntegrityScan(fixture.context,control,Scope.all(),true,null,x->{})) {
            check.run();
            var p=check.progress(Phase.DONE,"");
            assertEquals(p.toString(),1,p.normal());
            assertEquals(1,p.pending());
            assertEquals(2,p.review());
            assertEquals(3,p.issues());
            assertEquals(1,check.reads);
            assertEquals(1,check.listings);
            Page issues=check.findings.page(lib,control,"","",0);
            assertEquals(3,issues.items().size());
            assertFalse(issues.more());
            for (var issue:issues.items()) {
                assertNotEquals(none,issue.id());
                var live=check.detail(issue,lib,control);
                assertNotNull(live);
                assertFalse(live.detail().contains("private marker"));
            }
            assertEquals(before,snapshot());
            long later=image("later");
            fixture.db.setRating(later,4);
            db.execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{odd});
            Page stale=check.findings.page(lib,control,"REVIEW","",0);
            assertFalse(stale.toString().contains("external.png"));
            var second=snapshot();
            try(var retry=new IntegrityScan(fixture.context,control,Scope.all(),true,check,x->{})) {
                retry.run();
                var after=retry.progress(Phase.DONE,"");
                assertTrue(after.recheck());
                assertEquals(3,after.total());
                assertEquals(1,after.blocked());
                assertEquals(1,after.pending());
                assertEquals(second,snapshot());
            }
        }
    }

    @Test public void deepScanAndRetryAreReadOnlyAndKeepUnrelatedFindingsOut() throws Exception {
        long id=image("deep");
        fixture.db.addTagToMedia(id,"夏天","MANUAL",1);
        fixture.db.setRating(id,4);
        assertTrue(new SidecarManager(fixture.context,fixture.db).exportById(id));
        File file=new File(fixture.directory,"deep.xmp");
        long stamp=file.lastModified();
        byte[] original=Files.readAllBytes(file.toPath());
        byte[] external=XmpCodec.write(null,Set.of("冬天"),4,false);
        assertEquals(original.length,external.length);
        Files.write(file.toPath(),external);
        assertTrue(file.setLastModified(stamp));
        var before=snapshot();
        var scope=new Scope(Kind.ALL,"",false,null,"全部图库",true,false);
        var lib=new IntegrityLibrary(fixture.context,control);
        try (var scan=new IntegrityScan(fixture.context,control,scope,true,null,p->{})) {
            scan.run();
            assertEquals(1,scan.reads);
            var item=scan.page(lib,control,"DIFFERENT","",0).items().get(0);
            var compared=scan.detail(item,lib,control);
            assertNotNull(compared.decision());
            assertTrue(compared.fields().stream().anyMatch(f->!f.same() && f.local().equals("夏天")
                    && f.external().equals("冬天")));
            assertEquals(before,snapshot());
            fixture.db.setFavorite(image("unrelated"),true);
            var second=snapshot();
            try (var retry=new IntegrityScan(fixture.context,control,scope,true,scan,p->{})) {
                retry.run();
                assertEquals(1,retry.progress(Phase.DONE,"").total());
                assertEquals(1,retry.reads);
                assertEquals(second,snapshot());
            }
        }
    }

    @Test public void visibleDecisionIsSingleUseAndOnlyVerifiedItemLeavesResults() throws Exception {
        long id=image("approved");
        long untouched=image("other");
        fixture.db.setRating(id,2);
        fixture.db.setFavorite(untouched,true);
        var file=new File(fixture.directory,"approved.xmp").toPath();
        Files.write(file,XmpCodec.write(null,Set.of("蓝天"),5,true));
        var session=new IntegritySession(fixture.context);
        try {
            session.start(Scope.all(),true);
            waitUntil(()->session.progress().phase()==Phase.DONE);
            assertEquals(2,session.progress().issues());
            var items=new ArrayList<Issue>();
            session.page("","",0,page->items.addAll(page.items()));
            waitUntil(()->items.size()==2);
            var item=items.stream().filter(i->i.id()==id).findFirst().orElseThrow();
            var details=new ArrayList<Issue>();
            session.detail(item,details::add);
            waitUntil(()->details.size()==1);
            var old=details.get(0);
            assertNotNull(old.decision());
            var locations=new ArrayList<String>();
            session.location(old,locations::add);
            waitUntil(()->!locations.isEmpty());
            assertEquals("primary|Test/",locations.get(0));
            var messages=new ArrayList<String>();
            session.resolveReview(old,"external",o->messages.add(o.message()));
            assertTrue(messages.get(0).contains("失效"));
            assertEquals(2,fixture.db.getMedia(id).rating);
            session.detail(item,details::add);
            waitUntil(()->details.size()==2);
            session.resolveReview(details.get(1),"external",o->messages.add(o.message()));
            session.resolveReview(details.get(1),"library",o->messages.add(o.message()));
            waitUntil(()->messages.size()==3);
            assertTrue(messages.get(1).contains("失效"));
            assertTrue(messages.toString(),messages.get(2).contains("已处理并重新核实"));
            assertEquals(5,fixture.db.getMedia(id).rating);
            assertEquals(1,session.progress().issues());
            assertEquals(1,session.progress().verified());
            assertFalse(new File(fixture.directory,"other.xmp").exists());
            session.recheck();
            waitUntil(()->session.progress().phase()==Phase.DONE);
            assertEquals(1,session.progress().total());
            assertEquals(1,session.progress().pending());
        } finally { session.invalidate(); }
    }

    private Issue approvedComparison(IntegritySession session,long id) throws Exception {
        session.start(Scope.all(),true);
        waitUntil(()->session.progress().phase()==Phase.DONE);
        List<Issue> items=new ArrayList<>();
        session.page("","",0,p->items.addAll(p.items()));
        waitUntil(()->!items.isEmpty());
        assertEquals(id,items.get(0).id());
        List<Issue> visible=new ArrayList<>();
        session.detail(items.get(0),visible::add);
        waitUntil(()->!visible.isEmpty());
        assertNotNull(visible.get(0).decision());
        return visible.get(0);
    }

    @Test public void detachAfterCommitStillPublishesOnceWithoutKeepingTheWindow() throws Exception {
        long id=image("gone");
        fixture.db.setRating(id,1);
        var file=new File(fixture.directory,"gone.xmp").toPath();
        Files.write(file,XmpCodec.write(null,Set.of("夏天"),5,true));
        var session=new IntegritySession(fixture.context);
        try {
            Issue item=approvedComparison(session,id);
            var app=Shadows.shadowOf((android.app.Application)fixture.context.getApplicationContext());
            var outcomes=new ArrayList<IntegrityScan.Outcome>();
            int before=app.getBroadcastIntents().size();
            session.resolveReview(item,"merge",outcomes::add);
            // The main looper stays paused until after the writer commits. This
            // deterministically hits the lost callback window of the old read pipeline.
            for(int i=0;i<500 && fixture.db.getMedia(id).rating!=5;i++) Thread.sleep(10);
            assertEquals(5,fixture.db.getMedia(id).rating);
            assertTrue(outcomes.isEmpty());
            session.detachQueries();
            session.visible();
            waitUntil(()->!outcomes.isEmpty());
            assertTrue(outcomes.get(0).resolved());
            assertFalse(session.resolving());
            assertEquals(0,session.progress().issues());
            assertEquals(1,session.progress().verified());
            long notified=app.getBroadcastIntents().stream().skip(before)
                    .filter(i->(fixture.context.getPackageName()+".FILES_CHANGED").equals(i.getAction()))
                    .filter(i->i.getLongExtra(StackRepository.EXTRA_CHANGE_SOURCE,0)==IntegritySession.CHANGE_SOURCE)
                    .count();
            assertEquals(1,notified);
            session.resolveReview(item,"library",outcomes::add);
            assertTrue(outcomes.get(1).stale());
        } finally { session.invalidate(); }
    }

    @Test public void detachBeforeWriterHasTheLockRevokesTheGrant() throws Exception {
        long id=image("cancel");
        fixture.db.setRating(id,1);
        var file=new File(fixture.directory,"cancel.xmp").toPath();
        byte[] data=XmpCodec.write(null,Set.of("春天"),5,true);
        Files.write(file,data);
        var session=new IntegritySession(fixture.context);
        try {
            Issue item=approvedComparison(session,id);
            var outcomes=new ArrayList<IntegrityScan.Outcome>();
            synchronized(SidecarManager.LOCK) {
                session.resolveReview(item,"merge",outcomes::add);
                session.detachQueries();
            }
            waitUntil(()->!outcomes.isEmpty());
            assertFalse(outcomes.get(0).changed());
            assertEquals(1,fixture.db.getMedia(id).rating);
            assertArrayEquals(data,Files.readAllBytes(file));
            assertEquals(1,session.progress().issues());
        } finally { session.invalidate(); }
    }

    @Test public void partialAdoptionMovesOnlyThisIssueToPendingAndRequiresFreshApproval() throws Exception {
        long id=image("partial");
        fixture.db.setFavorite(id,true);
        fixture.db.setRating(id,1);
        assertTrue(new SidecarManager(fixture.context,fixture.db).exportById(id));
        fixture.db.addTagToMedia(id,"本地改动","MANUAL",1);
        Files.write(new File(fixture.directory,"partial.xmp").toPath(),
                ("<rdf:RDF xmlns:rdf='"+XmpCodec.RDF+"'><rdf:Description xmlns:xmp='http://ns.adobe.com/xap/1.0/'"
                        +" xmp:Rating='4'/></rdf:RDF>").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var session=new IntegritySession(fixture.context);
        try {
            Issue item=approvedComparison(session,id);
            assertEquals(State.REVIEW,item.state());
            var outcomes=new ArrayList<IntegrityScan.Outcome>();
            session.resolveReview(item,"external",outcomes::add);
            waitUntil(()->!outcomes.isEmpty());
            assertTrue(outcomes.get(0).changed());
            assertFalse(outcomes.get(0).resolved());
            assertEquals(1,session.progress().pending());
            assertEquals(0,session.progress().review());
            assertEquals(1,session.progress().issues());
            List<Page> pages=new ArrayList<>();
            session.page("REVIEW","",0,pages::add);
            waitUntil(()->!pages.isEmpty());
            assertTrue(pages.get(0).items().isEmpty());
            session.page("PENDING","",0,pages::add);
            waitUntil(()->pages.size()==2);
            var result=pages.get(1).items().get(0);
            assertEquals(id,result.id());
            assertEquals(State.PENDING,result.state());
            assertEquals("partial.png",result.title());
            session.resolveReview(item,"library",outcomes::add);
            assertTrue(outcomes.get(1).stale());
            var fresh=new ArrayList<Issue>();
            session.detail(result,fresh::add);
            waitUntil(()->!fresh.isEmpty());
            session.resolveReview(fresh.get(0),"library",outcomes::add);
            waitUntil(()->outcomes.size()==3);
            assertTrue(outcomes.get(2).resolved());
            assertEquals(0,session.progress().pending());
            assertEquals(0,session.progress().issues());
            assertEquals(1,session.progress().verified());
        } finally { session.invalidate(); }
    }

    @Test public void changeLibraryDuringScanInvalidatesTheOldSelection() throws Exception {
        image("a");
        AtomicBoolean replaced=new AtomicBoolean();
        try(var check=new IntegrityScan(fixture.context,control,Scope.all(),false,null,p->{
            if (replaced.compareAndSet(false,true)) fixture.db.publishFileEpoch(fixture.db.fileEpoch()+1);
        })) {
            assertThrows(IntegrityScan.Invalid.class,check::run);
        }
    }

    @Test public void oneScanPausesAcrossObserversAndStopsWithoutFabricatedCompletion() throws Exception {
        image("a");
        var session=new IntegritySession(fixture.context);
        AtomicBoolean once=new AtomicBoolean();
        Runnable callback=()->{
            if (session.progress().phase()==Phase.PREPARING && once.compareAndSet(false,true)) session.pause();
        };
        session.observe(callback,true);
        session.start(Scope.all(),false);
        session.start(Scope.all(),true);
        waitUntil(()->session.progress().phase()==Phase.PAUSED);
        assertFalse(session.progress().standard());
        session.observe(callback,false);
        session.stop();
        session.start(Scope.all(),true);
        waitUntil(()->session.progress().phase()==Phase.STOPPED);
        assertEquals(0,session.progress().processed());
        session.start(Scope.all(),true);
        waitUntil(()->session.progress().phase()==Phase.DONE);
        assertEquals(1,session.progress().normal());
        session.invalidate();
        assertEquals(Phase.IDLE,session.progress().phase());
    }

    private static void waitUntil(BooleanSupplier done) throws Exception {
        for(int i=0;i<400;i++) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            if (done.getAsBoolean()) return;
            Thread.sleep(10);
        }
        fail("check did not reach the expected phase");
    }

    @Test public void suspendedCheckReleasesReadWorkAndResumesAtLastCompletedPage() throws Exception {
        db.execSQL("WITH RECURSIVE n(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM n WHERE i<513)"
                +" INSERT INTO media(name,uri) SELECT 'entry-'||i,'content://media/external/images/media/'||i FROM n");
        db.execSQL("UPDATE media SET offline=1");
        var suspend=new AtomicBoolean(true);
        var current=new IntegrityScan[1];
        Control intermittent=new Control() {
            public void check() {
                if (suspend.get() && current[0].progress(Phase.RUNNING,"").processed()>=256)
                    throw new OperationCanceledException();
            }
            public CancellationSignal signal() { return control.signal(); }
        };
        try (var scan=new IntegrityScan(fixture.context,intermittent,Scope.all(),false,null,p->{})) {
            current[0]=scan;
            assertThrows(OperationCanceledException.class,scan::run);
            assertEquals(256,scan.progress(Phase.PAUSED,"").processed());
            long extra=image("too-late");
            assertTrue(extra>0);
            suspend.set(false);
            scan.run();
            var done=scan.progress(Phase.DONE,"");
            assertEquals(513,done.total());
            assertEquals(513,done.processed());
            assertEquals(513,done.blocked());
            assertEquals(513,done.issues());
        }
    }

    @Test public void pagedResultsStayBoundedAndDiscardPrivateTemporaryData() throws Exception {
        long active=image("selected");
        IntegrityLibrary lib=new IntegrityLibrary(fixture.context,control);
        Row row=lib.rows(new long[]{active}).get(active);
        assertNotNull(row);
        try(var findings=new IntegrityFindings(fixture.context)){
            Result result=new Result(State.REVIEW,"待检查","sensitive content");
            for(int i=0;i<10000;i++) findings.add(active,row,result,false);
            assertEquals(10000,findings.count());
            assertTrue(findings.page(lib,control,"REVIEW","",98).more());
            var last=findings.page(lib,control,"","",99);
            assertEquals(100,last.items().size());
            assertFalse(last.more());
            var clamped=findings.page(lib,control,"","",100);
            assertEquals(99,clamped.index());
            assertEquals(100,clamped.items().size());
            assertFalse(clamped.more());
            assertEquals(active,last.items().get(0).id());
            assertFalse(last.toString().contains("sensitive content"));
            assertFalse(row.folder().isEmpty());
            var next=findings.page(lib,control,"",row.folder(),90);
            assertEquals(100,next.items().size());
            int before=findings.loadedBlocks;
            assertEquals(100,findings.page(lib,control,"",row.folder(),91).items().size());
            assertTrue(findings.loadedBlocks-before<=2);
            db.execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{active});
            assertTrue(findings.page(lib,control,"",row.folder(),92).items().isEmpty());
            control.signal().cancel();
            assertThrows(OperationCanceledException.class,()->findings.page(lib,control,"","",0));
        }
        String[] scratch=fixture.context.getCacheDir().list((d,n)->n.startsWith("integrity-"));
        assertNotNull(scratch);
        assertEquals(0,scratch.length);
    }

    @Test public void conflictAndMissingHaveIndependentFiltersAndOneImage() throws Exception {
        long id=image("conflict");
        db.execSQL("INSERT OR REPLACE INTO sidecar_jobs(media_id,status,baseline_hash) VALUES(?,'CONFLICT',?)",
                new Object[]{id,StorageAccess.hash(new byte[]{1})});
        IntegrityLibrary lib=new IntegrityLibrary(fixture.context,control);
        try (var scan=new IntegrityScan(fixture.context,control,Scope.all(),true,null,p->{})) {
            scan.run();
            assertEquals(1,scan.progress(Phase.DONE,"").review());
            assertEquals(1,scan.findings.count());
            for (String filter:List.of("MISSING","CONFLICT","XMP 缺失","已有冲突")) {
                var items=scan.page(lib,control,filter,"",0).items();
                assertEquals(filter,1,items.size());
                var item=items.get(0);
                assertEquals(id,item.id());
                assertEquals(Flag.CONFLICT|Flag.MISSING,item.flags());
                Issue detail=scan.detail(item,lib,control);
                assertEquals(3,detail.fields().size());
                assertNotNull(detail.decision());
                assertTrue(detail.decision().missing());
                assertFalse(scan.resolve(detail,"external",lib,control).changed());
            }
        }
    }

    @Test public void unavailablePreservesReasonAndDoesNotRevealName() throws Exception {
        long first=image("private-offline"), second=image("private-busy");
        db.execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{first});
        db.execSQL("INSERT OR REPLACE INTO sidecar_jobs(media_id,status) VALUES(?,'WAITING_FILE')",
                new Object[]{second});
        IntegrityLibrary lib=new IntegrityLibrary(fixture.context,control);
        try (var scan=new IntegrityScan(fixture.context,control,Scope.all(),true,null,p->{})) {
            scan.run();
            for (String filter:List.of("OFFLINE","BUSY")) {
                var item=scan.page(lib,control,filter,"",0).items().get(0);
                assertEquals(filter.equals("OFFLINE")?"存储离线":"等待原任务",item.code());
                assertEquals(item,scan.detail(item,lib,control));
                assertFalse(item.toString().contains("private-"));
                assertNull(item.decision());
            }
            db.execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{second});
            var masked=scan.page(lib,control,"BUSY","",0).items().get(0);
            assertEquals("访问受限",masked.code());
            assertEquals(masked,scan.detail(masked,lib,control));
            assertFalse(masked.toString().contains("private-"));
        }
    }

    @Test public void pausedResumeAndPermissionRevocationDoNotReuseDetails() throws Exception {
        long id=image("scope");
        fixture.db.setRating(id,4);
        var session=new IntegritySession(fixture.context);
        AtomicBoolean paused=new AtomicBoolean();
        session.observe(()->{
            if (session.progress().phase()==Phase.PREPARING && paused.compareAndSet(false,true)) session.pause();
        },true);
        session.start(Scope.all(),false);
        waitUntil(()->session.progress().phase()==Phase.PAUSED);
        session.resume();
        waitUntil(()->session.progress().phase()==Phase.DONE);
        assertEquals(1,session.progress().pending());
        var seen=new ArrayList<Issue>();
        session.page("PENDING","",0,page->seen.addAll(page.items()));
        waitUntil(()->!seen.isEmpty());
        db.execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{id});
        var detail=new ArrayList<Issue>();
        session.detail(seen.get(0),detail::add);
        waitUntil(()->!detail.isEmpty());
        assertNull(detail.get(0));
        session.invalidate();
    }
}
