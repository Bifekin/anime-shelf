package com.animeshelf.app;

import android.os.CancellationSignal;

import com.animeshelf.app.Integrity.Control;
import com.animeshelf.app.Integrity.Row;
import com.animeshelf.app.Integrity.State;
import com.animeshelf.app.IntegrityDirectory.Entry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class IntegrityBudgetTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private final Control control=new Control() {
        final CancellationSignal signal=new CancellationSignal();
        public CancellationSignal signal() { return signal; }
        public void check() { signal.throwIfCanceled(); }
    };
    private Method add;

    @Before public void before() throws Exception {
        f.setup();
        // Feed the real indexer synthetic directory entries, not hundreds of thousands
        // of real files. No change to the production budget or counters.
        add=IntegrityDirectory.class.getDeclaredMethod("add",String.class,String.class,long.class,long.class);
        add.setAccessible(true);
    }

    @After public void after() { f.close(); }

    private Row media(String name) throws Exception {
        long id=f.media(name).id;
        return new IntegrityLibrary(f.context,control).rows(new long[]{id}).get(id);
    }

    private void add(IntegrityDirectory dir,String name) throws Exception {
        add.invoke(dir,name,null,-1L,-1L);
    }

    private void assertLocalLimit(IntegrityDirectory dir,String name) {
        var thrown=assertThrows(InvocationTargetException.class,()->add(dir,name));
        assertTrue(thrown.getCause() instanceof IntegrityDirectory.Limit);
        assertTrue(((IntegrityDirectory.Limit)thrown.getCause()).local);
    }

    private int count(IntegrityDirectory dir) {
        int n=0;
        for (Entry ignored:dir.entries()) n++;
        return n;
    }

    @Test public void exactly160000NamesFitAndTheNextNameTriggersLocalFallback() throws Exception {
        Row first=media("first.jpg");
        var dir=new IntegrityDirectory(f.context,control,first,id->true);
        for (int i=1;i<80_000;i++) {
            add(dir,"item"+i+".png");
            add(dir,"item"+i+".xmp");
        }
        assertEquals(159_999,count(dir));
        assertNotNull(dir.canonical("item79999.png"));
        add(dir,"first.xmp");
        assertEquals(160_000,count(dir));
        assertLocalLimit(dir,"outside.xmp");
        assertEquals(160_000,count(dir));
        assertNotNull(dir.original(first));
        assertEquals("first.xmp",dir.canonical(first.name()).name);
        assertNull(dir.canonical("outside.png"));
    }

    @Test public void characterBudgetCountsNamesNotBytesAndRejectsOnlyAfterEightMillion() throws Exception {
        Row first=media("seed.png");
        var dir=new IntegrityDirectory(f.context,control,first,id->true);
        String suffix="字".repeat(194);
        // 8 + 39,999 * 200 + 191 = 7,999,999 UTF-16 code units.
        for (int i=0;i<39_999;i++) add(dir,(100_000+i)+suffix);
        add(dir,"界".repeat(191));
        assertEquals(40_001,count(dir));
        add(dir,"末");
        assertEquals(40_002,count(dir));
        assertLocalLimit(dir,"越");
        assertEquals(40_002,count(dir));
        assertNotNull(dir.original(first));
    }

    private Row[] pair(String stem,byte[] raw,String hash) throws Exception {
        Files.write(new File(f.directory,stem+".xmp").toPath(),raw);
        Row[] owners={media(stem+".jpg"),media(stem+".png")};
        for (int i=0;i<owners.length;i++) {
            Row r=owners[i];
            owners[i]=new Row(r.id(),r.volume(),r.folder(),r.name(),r.path(),r.uri(),r.parent(),
                    false,false,0,false,0,"SAVED",hash,0,0,1,"",r.mediaSize(),0);
        }
        return owners;
    }

    // Keep one real first-owner entry. Model the remaining occupied slots with
    // distinct file identities and the same compact cached value. The overflow
    // pairs below go through real ownership checks, disk reads and parsing.
    @SuppressWarnings("unchecked")
    private static Map<Entry,Object> fill(IntegrityDisk disk) throws Exception {
        var field=IntegrityDisk.class.getDeclaredField("shared");
        field.setAccessible(true);
        var cache=(Map<Entry,Object>)field.get(disk);
        assertEquals(1,cache.size());
        Object value=cache.values().iterator().next();
        var count=IntegrityDisk.class.getDeclaredMethod("count",Entry.class);
        count.setAccessible(true);
        for (int i=1;i<8192;i++) {
            Entry file=new Entry("slot"+i+".xmp",null,-1,-1);
            file.owners=file.selectedOwners=2;
            count.invoke(disk,file);
            cache.put(file,value);
        }
        return cache;
    }

    @Test public void fullSharedCacheReadsOverflowPairsAndCountsOnceAcrossPagesAndResume() throws Exception {
        byte[] raw=XmpCodec.write(null,Set.of(),0,false);
        String hash=StorageAccess.hash(raw);
        var stored=pair("stored",raw,hash);
        var a=pair("overflowA",raw,hash);
        var b=pair("overflowB",raw,hash);
        var coverage=new IntegrityDisk.Coverage();
        try (var disk=new IntegrityDisk(f.context,control,id->true,coverage)) {
            assertEquals(State.VERIFIED,disk.inspect(stored[0],Set::of).state());
            var cache=fill(disk);
            disk.finishPage();
            assertEquals(8192,disk.files());
            assertEquals(1,disk.reads());
            assertEquals(State.VERIFIED,disk.inspect(a[0],Set::of).state());
            assertEquals(State.VERIFIED,disk.inspect(b[0],Set::of).state());
            assertEquals(8192,cache.size());
            assertEquals(8194,disk.files());
            assertEquals(3,disk.reads());
            disk.finishPage();
            assertEquals(State.VERIFIED,disk.inspect(a[1],Set::of).state());
            assertEquals(State.VERIFIED,disk.inspect(b[1],Set::of).state());
            assertEquals(State.VERIFIED,disk.inspect(stored[1],Set::of).state());
            assertEquals(8194,disk.files());
            assertEquals(5,disk.reads());
            disk.finishPage();
        }
        try (var resumed=new IntegrityDisk(f.context,control,id->true,coverage)) {
            assertEquals(State.VERIFIED,resumed.inspect(a[1],Set::of).state());
            assertEquals(1,resumed.reads());
            assertEquals(0,resumed.files());
        }
    }
}
