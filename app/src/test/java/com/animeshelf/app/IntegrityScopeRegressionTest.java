package com.animeshelf.app;

import android.os.CancellationSignal;
import com.animeshelf.app.Integrity.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.InvocationTargetException;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class IntegrityScopeRegressionTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private final Control control=new Control() {
        final CancellationSignal signal=new CancellationSignal();
        public void check() { signal.throwIfCanceled(); }
        public CancellationSignal signal() { return signal; }
    };
    private IntegrityLibrary lib;

    @Before public void before() throws Exception {
        f.setup();
        lib=new IntegrityLibrary(f.context,control);
    }

    @After public void close() { f.close(); }

    @Test public void doubleSidecarWindowOverflowIsRetryableOnlyOnLocalStorage() throws Exception {
        for (int n:new int[]{32_000,32_001,32_768}) verifySlots(n);
    }

    private void verifySlots(int n) throws Exception {
        long id=f.media("a"+n+"_0.jpg").id;
        Row row=lib.rows(new long[]{id}).get(id);
        var dir=IntegrityDirectory.window(f.context,control,row,x->true,1);
        var target=IntegrityDirectory.class.getDeclaredMethod("addTarget",String.class);
        var add=IntegrityDirectory.class.getDeclaredMethod("add",String.class,String.class,long.class,long.class);
        add.setAccessible(true);
        target.setAccessible(true);
        String prefix="a"+n+"_";
        for (int i=1;i<n;i++) assertTrue((Boolean)target.invoke(dir,prefix+i+".jpg"));
        int accepted=1;
        for (int i=0;i<n;i++) {
            for (String suffix:new String[]{".jpg",".xmp",".jpg.xmp"}) {
                if (i==0 && suffix.equals(".jpg")) continue;
                try {
                    add.invoke(dir,prefix+i+suffix,null,-1L,-1L);
                    accepted++;
                } catch (InvocationTargetException limit) {
                    assertEquals(160_000-2*n,accepted);
                    assertTrue(n>32_000);
                    assertTrue(limit.getCause() instanceof IntegrityDirectory.Limit);
                    var full=(IntegrityDirectory.Limit)limit.getCause();
                    assertTrue("Local window overflow must allow a smaller batch",full.local);
                    var windows=new IntegrityDirectory.Windows(full);
                    assertEquals(n/2,windows.smaller(full,row));
                    assertThrows(IntegrityDirectory.Limit.class,()->windows.smaller(new IntegrityDirectory.Limit(),row));
                    return;
                }
            }
        }
        assertEquals(32_000,n);
        assertEquals(96_000,accepted);
    }

    @Test public void oneOversizedFamilyDoesNotExcludeOtherStemsOrPermitUnboundedRetries() throws Exception {
        long id=f.media("one.jpg").id;
        var row=lib.rows(new long[]{id}).get(id);
        var stamp=RestoreSidecars.stamp(f.directory,true);
        var windows=new IntegrityDirectory.Windows(new IntegrityDirectory.Limit(true,0,stamp));
        var charsLimited=new IntegrityDirectory.Limit(true,1_230,stamp);
        assertEquals(615,windows.smaller(charsLimited,row));
        assertEquals(0,windows.smaller(new IntegrityDirectory.Limit(true,1,stamp),row));
        assertTrue(windows.excluded("ONE.PNG"));
        assertTrue(windows.excluded("one.jpg.abc"));
        assertFalse(windows.excluded("two.jpg"));
        assertThrows(IntegrityDirectory.Changed.class,()->windows.verify(null));
        for (int n=0;n<18;n++) windows.smaller(charsLimited,row);
        assertThrows(IntegrityDirectory.Limit.class,()->windows.smaller(charsLimited,row));
        for (int n=0;n<64;n++) windows.begin();
        assertThrows(IntegrityDirectory.Limit.class,windows::begin);
    }

    @Test public void invalidSelectedAlbumReportsRelationshipWithoutScanningMedia() throws Exception {
        f.media("unrelated.jpg");
        long id=f.db.createAlbum("失效相册",null,true,"{\"tagId\":98765}");
        var scope=new Scope(Kind.ALBUM,Long.toString(id),false,null,"失效相册");
        try (var scan=new IntegrityScan(f.context,control,scope,true,null,p->{})) {
            scan.run();
            var result=scan.progress(Phase.DONE,"");
            assertEquals(-1,result.total());
            assertTrue(result.message().contains("未检查媒体"));
            assertEquals(1,result.extras().relations());
            assertEquals(0,result.processed());
            assertEquals(0,scan.listings);
            assertEquals(1,scan.page(lib,control,"RELATION","",0).items().size());
        }
    }

    @Test public void exactPageBoundariesAndFolderFiltersClampToActualLastPage() throws Exception {
        long id=f.media("one.png").id;
        var row=lib.rows(new long[]{id}).get(id);
        var visible=new Result(State.REVIEW,"原有 XMP 缺失","");
        for (int count:new int[]{0,99,100,101,200,201,301}) {
            try (var scan=new IntegrityScan(f.context,control,Scope.all(),false,null,p->{})) {
                for (int i=0;i<count;i++) scan.findings.add(id,row,visible,false);
                for (String folder:new String[]{"",row.folder()}) {
                    var page=scan.page(lib,control,"MISSING",folder,12);
                    assertEquals(count==0?0:(count-1)/100,page.index());
                    assertEquals(count==0?0:1+(count-1)%100,page.items().size());
                    assertFalse(page.more());
                    assertFalse(page.failed());
                }
                var empty=scan.page(lib,control,"MISSING","no such folder",12);
                assertTrue(empty.items().isEmpty());
                assertEquals(0,empty.index());
            }
        }
        assertTrue(Page.unavailable().failed());
    }

    @Test public void keepAnchorEvenIfItMovesTwoPagesEarlier() throws Exception {
        long id=f.media("one.png").id;
        Row row=lib.rows(new long[]{id}).get(id);
        var visible=new Result(State.REVIEW,"原有 XMP 缺失","");
        try (var scan=new IntegrityScan(f.context,control,Scope.all(),false,null,p->{})) {
            for (int i=1;i<=200;i++) scan.findings.add(id+i,null,visible,false);
            scan.findings.add(id,row,visible,false);
            for (int i=201;i<=500;i++) scan.findings.add(id+i,null,visible,false);
            for (int i=1;i<=200;i++) scan.findings.resolved(id+i,State.REVIEW);
            var anchor=scan.page(lib,control,"MISSING","",2,id);
            assertEquals(0,anchor.index());
            assertEquals(id,anchor.items().get(0).id());
            assertTrue(anchor.more());
            var removed=scan.page(lib,control,"MISSING","",2,id+1);
            assertEquals(2,removed.index());
        }
    }

    @Test public void shrinkingFilteredResultsFallsBackAcrossSeveralPages() throws Exception {
        long id=f.media("keep.jpg").id;
        Row row=lib.rows(new long[]{id}).get(id);
        try (var scan=new IntegrityScan(f.context,control,Scope.all(),false,null,p->{})) {
            var visible=new Result(State.REVIEW,"原有 XMP 缺失","");
            var other=new Result(State.PENDING,"待保存","");
            for (int i=1;i<=200;i++) scan.findings.add(id+i,null,visible,false);
            scan.findings.add(id,row,visible,false);
            for (int i=201;i<=450;i++) scan.findings.add(id+i,null,other,false);
            assertEquals(id,scan.page(lib,control,"MISSING","",2).items().get(0).id());
            for (int i=1;i<=200;i++) scan.findings.resolved(id+i,State.REVIEW);
            assertEquals(251,scan.findings.count());
            var page=scan.page(lib,control,"MISSING","",2);
            assertEquals(0,page.index());
            assertEquals(1,page.items().size());
            assertEquals(id,page.items().get(0).id());
            assertFalse(page.more());
        }
    }
}
