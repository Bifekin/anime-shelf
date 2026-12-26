package com.animeshelf.app;

import android.os.CancellationSignal;
import android.os.OperationCanceledException;

import com.animeshelf.app.Integrity.Control;
import com.animeshelf.app.Integrity.Row;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.function.LongPredicate;

import static org.junit.Assert.*;

/** Small windows exercise the same ownership and rollover path as a large local directory. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class IntegrityLargeDirectoryTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private final Control control=new Control() {
        final CancellationSignal signal=new CancellationSignal();
        public CancellationSignal signal() { return signal; }
        public void check() { signal.throwIfCanceled(); }
    };

    @Before public void before() throws Exception { f.setup(); }
    @After public void after() { f.close(); }

    private Row media(String name) throws Exception {
        long id=f.media(name).id;
        return new IntegrityLibrary(f.context,control).rows(new long[]{id}).get(id);
    }

    private void file(String name) throws IOException {
        Files.write(new File(f.directory,name).toPath(),new byte[]{1});
    }

    private IntegrityDirectory one(Row row,LongPredicate selected) throws IOException {
        return IntegrityDirectory.window(f.context,control,row,selected,1);
    }

    @Test public void sparseScopeSkipsUnselectedNamesAndUsesNextWindowWhenFull() throws Exception {
        Row a=media("first.jpg"), skip=media("skip.png"), b=media("later.webp"), c=media("last.png");
        file("first.xmp");
        file("skip.xmp");
        file("LATER.XMP");
        file("last.png.xmp");
        LongPredicate selected=id->id!=skip.id();
        var dir=IntegrityDirectory.window(f.context,control,a,selected,2);
        assertTrue(dir.windowed());
        assertTrue(dir.covers(a));
        assertTrue(dir.covers(b));
        assertFalse(dir.covers(skip));
        assertFalse(dir.covers(c));
        assertNotNull(dir.original(b));
        assertNull(dir.original(skip));
        assertNull(dir.canonical(skip.name()));
        assertEquals("LATER.XMP",dir.canonical(b.name()).name);
        assertNull(dir.legacy(c.name()));
        var next=one(c,selected);
        assertTrue(next.covers(c));
        assertFalse(next.covers(a));
        assertEquals(1,next.legacy(c.name()).owners);
    }

    @Test public void canonicalAndLegacyOwnersOutsideWindowStillCount() throws Exception {
        Row jpg=media("page.jpg"), png=media("page.png"), nested=media("page.jpg.png");
        file("page.xmp");
        file("page.jpg.xmp");
        var first=one(jpg,id->true);
        assertFalse(first.covers(png));
        assertFalse(first.covers(nested));
        assertEquals(2,first.canonical(jpg.name()).owners);
        assertEquals(2,first.legacy(jpg.name()).owners);
        assertFalse(first.canonical(jpg.name()).inaccessible());
        assertFalse(first.legacy(jpg.name()).inaccessible());
        var last=one(nested,id->true);
        assertEquals(2,last.canonical(nested.name()).selectedOwners);
        var partial=one(jpg,id->id==jpg.id());
        assertTrue(partial.canonical(jpg.name()).inaccessible());
        assertTrue(partial.legacy(jpg.name()).inaccessible());
    }

    @Test public void protectedAndDatabaseOnlyOwnersAndUnsupportedExtensionsBlockReads() throws Exception {
        Row a=media("one.jpg"), sibling=media("one.png");
        file("one.xmp");
        file("one.jpg.xmp");
        file("ONE.JPG.unindexed");
        f.db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{sibling.id()});
        var hidden=one(a,id->true);
        assertTrue(hidden.canonical(a.name()).restricted);
        assertTrue(hidden.legacy(a.name()).inaccessible());
        f.db.getWritableDatabase().execSQL("UPDATE media SET hidden=0 WHERE id=?",new Object[]{sibling.id()});
        Files.delete(new File(sibling.path()).toPath());
        var missing=one(a,id->true);
        assertEquals(1,missing.canonical(a.name()).owners);
        assertTrue(missing.canonical(a.name()).inaccessible());
    }

    @Test public void detailedWindowCannotOfferWritesOrCertifyOrphans() throws Exception {
        Row a=media("one.jpg"), b=media("two.png");
        file("one.xmp");
        var ordinary=new IntegrityDirectory(f.context,control,a,id->true);
        assertFalse(ordinary.windowed());
        assertTrue(ordinary.covers(b));
        assertTrue(ordinary.exclusive(a,ordinary.canonical(a.name()),null));
        var details=IntegrityDirectory.window(f.context,control,a,id->true,true);
        assertFalse(details.covers(b));
        assertFalse(details.exclusive(a,details.canonical(a.name()),null));
        assertThrows(IntegrityDirectory.Limit.class,details::confirmOwners);
    }

    @Test public void pageRevalidatesFilesEvenWhenDirectoryClockIsUnchanged() throws Exception {
        Row a=media("one.jpg");
        file("one.xmp");
        var dir=one(a,id->true);
        dir.stamp(dir.original(a));
        dir.stamp(dir.canonical(a.name()));
        Files.write(new File(f.directory,"one.xmp").toPath(),new byte[]{1,2,3});
        dir.checkDirectory();
        assertThrows(IntegrityDirectory.Changed.class,dir::verifyListing);
    }

    @Test public void offlineOwnerOnNextSqlPageBlocksExclusivity() throws Exception {
        Row a=media("one.jpg");
        file("one.xmp");
        f.db.getWritableDatabase().execSQL("WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL "
                +"SELECT i+1 FROM seq WHERE i<1024) INSERT INTO media(uri,path,name,volume,relative_path,folder_key)"
                +" SELECT 'file:///tmp/'||i, '/tmp/'||i,'other'||i||'.jpg','primary','Test/','Test' FROM seq");
        Row last=media("one.png");
        f.db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{last.id()});
        Files.delete(new File(last.path()).toPath());
        var dir=one(a,id->true);
        assertTrue(dir.canonical(a.name()).restricted);
    }

    @Test public void unrelatedProtectionMarkersChangesAndCancellationAreNotFilteredOut() throws Exception {
        Row a=media("one.jpg");
        var dir=one(a,id->true);
        Files.setLastModifiedTime(f.directory.toPath(),FileTime.fromMillis(f.directory.lastModified()+5000));
        assertThrows(IntegrityDirectory.Changed.class,dir::verifyListing);
        file(".nomedia");
        assertThrows(IOException.class,()->one(a,id->true));
        Files.delete(new File(f.directory,".nomedia").toPath());
        file(VaultRepository.HEADER);
        assertThrows(IOException.class,()->one(a,id->true));
        control.signal().cancel();
        assertThrows(OperationCanceledException.class,()->one(a,id->true));
    }
}
