package com.animeshelf.app;

import android.os.CancellationSignal;
import com.animeshelf.app.Integrity.*;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static com.animeshelf.app.XmpTagExtensionsTest.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})
public class XmpTagWriteTest {
    private final LibraryDatabaseTest f = new LibraryDatabaseTest();
    private final byte[] attributed = packet(SKY + BLUE);
    private final Control control = new Control() {
        final CancellationSignal signal = new CancellationSignal();
        public CancellationSignal signal() { return signal; }
        public void check() { signal.throwIfCanceled(); }
    };

    @Before public void setUp() throws Exception { f.setup(); }
    @After public void close() { f.close(); }

    private Path side(long id) {
        return f.directory.toPath().resolve(SidecarManager.baseName(f.db.getMedia(id).name) + ".xmp");
    }

    private SidecarManager manager() { return new SidecarManager(f.context, f.db); }

    private long prepare(String name, byte[] raw) throws Exception {
        var media = f.media(name + ".png");
        f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=? WHERE id=?",
                new Object[]{new File(media.path).lastModified(), media.id});
        Files.write(side(media.id), raw);
        manager().acceptCurrentExternal(media.id);
        assertEquals("SAVED", f.state(media.id));
        f.db.setRating(media.id, 4);
        assertEquals("PENDING", f.state(media.id));
        return media.id;
    }

    private void dropSky(long id) {
        var sky = f.db.getTagsForMedia(id).stream().filter(t -> "sky".equals(t.name)).findFirst().orElseThrow();
        f.db.removeTagFromMedia(id, sky.id);
    }

    private void assertSaved(long id) throws Exception {
        byte[] raw = Files.readAllBytes(side(id));
        assertEquals("en", item(raw, "sky").getAttributeNS(XML, "lang"));
        assertEquals("character", item(raw, "blue").getAttributeNS(ART, "role"));
        assertTrue(XmpCodec.preservesExtensions(attributed, raw));
        assertEquals(Integer.valueOf(4), XmpCodec.read(raw).rating);
        assertEquals("SAVED", f.state(id));
        assertEquals(StorageAccess.hash(raw), manager().job(id).baseline);
        assertEquals(0, f.scalar("SELECT count(*) FROM sidecar_receipts"));
    }

    private void assertBlocked(long id) throws Exception {
        assertArrayEquals(attributed, Files.readAllBytes(side(id)));
        assertEquals(StorageAccess.hash(attributed), manager().job(id).baseline);
        assertEquals(4, f.db.getMedia(id).rating);
        assertEquals(1, f.db.getTagsForMedia(id).size());
        assertEquals("blue", f.db.getTagsForMedia(id).get(0).name);
        assertTrue(Set.of("PENDING", "CONFLICT").contains(f.state(id)));
        assertEquals(0, f.scalar("SELECT count(*) FROM sidecar_receipts"));
    }

    @Test public void singleSaveRoundTripsThroughRealFileAndDatabase() throws Exception {
        long id = prepare("single", attributed);
        assertTrue(manager().exportById(id));
        assertSaved(id);
        f.db.addTagToMedia(id, "added", "MANUAL", 1);
        assertTrue(manager().exportById(id));
        assertSaved(id);
        assertEquals(Set.of("added", "sky", "blue"), XmpCodec.read(Files.readAllBytes(side(id))).tags);
    }

    @Test public void removingQualifiedTagBlocksNormalAndConfirmedOverwriteBeforeReceipt() throws Exception {
        long id = prepare("lost", attributed);
        dropSky(id);
        var writer = manager();
        int[] writes = {0};
        writer.afterWrite = () -> writes[0]++;
        assertFalse(writer.exportById(id));
        assertBlocked(id);
        assertEquals("CONFLICT", f.state(id));
        assertFalse(writer.exportCompared(id, StorageAccess.hash(attributed), null));
        assertBlocked(id);
        var batch = new MetadataWriteBatch(f.context);
        batch.writer = writer;
        var run = batch.createConflicts(List.of(id), MetadataWriteBatch.CONFLICT_LIBRARY);
        var done = batch.run(run.id, null);
        assertEquals(1, done.processed);
        assertEquals(0, done.saved);
        assertEquals(1, done.failed);
        assertBlocked(id);
        assertEquals(0, writes[0]);
        // An explicit union keeps the qualified tag, so it can be written safely.
        assertTrue(writer.mergeConflict(id));
        assertEquals(1, writes[0]);
        assertEquals(2, f.db.getTagsForMedia(id).size());
        assertSaved(id);
    }

    @Test public void bulkRoundTripCountsOnlySafeFilesAndLeavesNoReceipts() throws Exception {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < MetadataWriteBatch.BULK_THRESHOLD + 2; i++) {
            ids.add(prepare("bulk" + i, i < 2 ? attributed : XmpCodec.writeFast(List.of("ordinary"), 2, false)));
        }
        long unsafe = ids.get(1);
        dropSky(unsafe);
        var batch = new MetadataWriteBatch(f.context);
        int[] writes = {0};
        batch.writer = new SidecarManager(f.context, f.db, true);
        batch.writer.afterWrite = () -> writes[0]++;
        var result = batch.run(batch.create(ids, false).id, null);
        assertEquals(ids.size(), result.processed);
        assertEquals(ids.size() - 1, result.saved);
        assertEquals(1, result.failed);
        assertEquals(result.saved, writes[0]);
        assertTrue(batch.writer.sidecarJobWriteTransactions < ids.size());
        assertSaved(ids.get(0));
        assertBlocked(unsafe);
        assertEquals("CONFLICT", f.state(unsafe));
        assertEquals(1, f.scalar("SELECT count(*) FROM metadata_save_items WHERE run_id=" + result.id
                + " AND media_id=" + unsafe + " AND status='FAILED'"));
        for (long id : ids.subList(2, ids.size())) {
            var disk = XmpCodec.read(Files.readAllBytes(side(id)));
            assertEquals(Integer.valueOf(4), disk.rating);
            assertEquals(Set.of("ordinary"), disk.tags);
        }
    }

    private IntegrityScan.Outcome adoptLibrary(long id, boolean success) throws Exception {
        var lib = new IntegrityLibrary(f.context, control);
        try (var scan = new IntegrityScan(f.context, control, Scope.all(), true, null, p -> {})) {
            scan.run();
            var row = scan.page(lib, control, "", "", 0).items().stream()
                    .filter(i -> i.id() == id).findFirst().orElseThrow();
            var detail = scan.detail(row, lib, control);
            assertNotNull(detail.decision());
            var result = scan.resolve(detail, "library", lib, control);
            assertEquals(result.message(), success, result.changed());
            assertEquals(result.message(), success, result.resolved());
            assertFalse(result.stale());
            assertEquals(success ? 0 : 1, scan.findings.count());
            return result;
        }
    }

    @Test public void integrityUseLibraryVerifiesTheActualReplacement() throws Exception {
        long id = prepare("check", attributed);
        adoptLibrary(id, true);
        assertSaved(id);
    }

    @Test public void integrityDoesNotResolveOrWriteAnUnsafeReplacement() throws Exception {
        long id = prepare("unsafe", attributed);
        dropSky(id);
        assertTrue(adoptLibrary(id, false).message().contains("扩展"));
        assertBlocked(id);
    }

    @Test public void integrityBlockedOnAnExternalChangeCannotLeaveAnOldSavedStatus() throws Exception {
        long id = prepare("external", XmpCodec.writeFast(List.of("blue"), 2, false));
        assertTrue(manager().exportById(id));
        String savedHash = manager().job(id).baseline;
        Files.write(side(id), attributed);
        assertEquals("SAVED", f.state(id));
        assertTrue(adoptLibrary(id, false).message().contains("扩展"));
        assertArrayEquals(attributed, Files.readAllBytes(side(id)));
        assertEquals(savedHash, manager().job(id).baseline);
        assertEquals("CONFLICT", f.state(id));
        assertEquals(0, f.scalar("SELECT count(*) FROM sidecar_receipts"));
    }

    @Test public void differentOwnersAcrossTwoNamesProtectBothOriginals() throws Exception {
        long id = prepare("dual", attributed);
        byte[] other = packet("<rdf:li xml:lang='en'>blue</rdf:li><rdf:li art:role='character'>sky</rdf:li>");
        Path legacy = f.directory.toPath().resolve("dual.png.xmp");
        Files.write(legacy, other);
        var writer = manager();
        assertThrows(Exception.class, () -> writer.mergeConflict(id));
        assertFalse(writer.exportById(id, true));
        for (boolean primary : new boolean[]{true, false}) {
            assertThrows(Exception.class, () -> writer.acceptDualExternal(id, primary,
                    StorageAccess.hash(attributed), StorageAccess.hash(other)));
        }
        assertArrayEquals(attributed, Files.readAllBytes(side(id)));
        assertArrayEquals(other, Files.readAllBytes(legacy));
        Files.write(legacy, attributed);
        dropSky(id);
        assertFalse(writer.exportById(id, true));
        assertBlocked(id);
        assertArrayEquals(attributed, Files.readAllBytes(legacy));
        assertTrue(writer.mergeConflict(id));
        assertFalse(Files.exists(legacy));
        assertSaved(id);
    }
}
