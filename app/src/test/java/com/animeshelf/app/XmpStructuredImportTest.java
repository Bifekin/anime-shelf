package com.animeshelf.app;

import com.animeshelf.app.Integrity.*;
import com.animeshelf.app.SidecarManager.ScanImport;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Executors;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static com.animeshelf.app.XmpStructuredTagTest.*;
import static com.animeshelf.app.XmpTagExtensionsTest.packet;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})
public class XmpStructuredImportTest {
    private final LibraryDatabaseTest f = new LibraryDatabaseTest();
    private final Control control = SidecarManager.commitControl();
    private final byte[] mixed = packet(COLLISION + INDIRECT);
    private final byte[] structured = packet(RESOURCE + COLLISION + DESCRIPTION);
    private final Map<Long, String> baselines = new HashMap<>();
    private SidecarManager manager;

    @Before public void open() throws Exception {
        f.setup();
        manager = new SidecarManager(f.context, f.db);
    }
    @After public void close() { f.close(); }

    private Path side(long id) {
        return f.directory.toPath().resolve(SidecarManager.canonicalName(f.db.getMedia(id)));
    }

    private long prepare(String name, byte[] external) throws Exception {
        var media = f.media(name + ".png");
        long id = media.id;
        f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=? WHERE id=?",
                new Object[]{new File(media.path).lastModified(), id});
        f.db.addTagToMedia(id, "本地", "MANUAL", 1);
        f.db.setRating(id, 5);
        f.db.setFavorite(id, true);
        assertTrue(manager.exportById(id));
        baselines.put(id, manager.job(id).baseline);
        Files.write(side(id), external);
        return id;
    }

    private Set<String> tags(long id) {
        Set<String> names = new HashSet<>();
        for (var tag : f.db.getTagsForMedia(id)) names.add(tag.name);
        return names;
    }

    private void protectedRow(long id, byte[] raw) throws Exception {
        assertEquals(Set.of("本地"), tags(id));
        assertEquals(5, f.db.getMedia(id).rating);
        assertTrue(f.db.getMedia(id).favorite);
        assertEquals(1, f.scalar("SELECT count(*) FROM media_tags WHERE source='MANUAL' AND media_id=" + id));
        assertArrayEquals(raw, Files.readAllBytes(side(id)));
        assertEquals(baselines.get(id), manager.job(id).baseline);
        assertEquals(0, f.scalar("SELECT count(*) FROM sidecar_receipts WHERE media_id=" + id));
        assertEquals("CONFLICT", f.state(id));
    }

    @Test public void metadataScannerReportsAnIncompleteDocumentAsConflictAndAllowsReview() throws Exception {
        long id = prepare("scanner", mixed);
        long valid = prepare("other", structured);
        f.db.getWritableDatabase().execSQL("UPDATE media SET metadata_done=1");
        var scanner = new MediaScanner(f.context, f.db);
        scanner.scanMetadata(new MediaScanner.Callback() {
            public void onProgress(int n, int total) {}
            public void onDone(int n) {}
            public void onError(String error) { fail(error); }
        });
        assertEquals(Integer.valueOf(1), scanner.metadata.get(ScanImport.CONFLICT));
        assertEquals(Integer.valueOf(1), scanner.metadata.get(ScanImport.IMPORTED));
        assertTrue(scanner.metadataSummary().contains("冲突 1"));
        protectedRow(id, mixed);
        assertEquals(Set.of("sky", "skycharacter"), tags(valid));
        try (var controller = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup()) {
            var comparison = MetadataConflict.inspect(controller.get(), f.db, id);
            assertFalse(comparison.available);
            assertTrue(comparison.unavailableReason.contains("标签"));
        }
    }

    @Test public void attributeOnlyListCannotClearStoredLabelsOrClaimSync() throws Exception {
        for (String fields : List.of(INDEXED, VALUE_ATTRIBUTE)) {
            byte[] raw = XmpTagExtensionsTest.document(fields);
            long id = prepare("opaque" + baselines.size(), raw);
            var result = manager.importForScan(f.db.getMedia(id));
            protectedRow(id, raw);
            assertEquals(ScanImport.CONFLICT, result);
            assertFalse(manager.exportById(id, true));
            assertThrows(XmpCodec.IncompleteTags.class, () -> manager.acceptCurrentExternal(id));
            protectedRow(id, raw);
        }
    }

    @Test public void mixedAttributeBatchPreservesOriginalsAndAppliesOnlyMediaLabels() throws Exception {
        byte[] mixedRaw = XmpTagExtensionsTest.document(MIXED_INDEX);
        String nested = nestedSubject("<rdf:li>nested</rdf:li>");
        byte[] nestedRaw = XmpTagExtensionsTest.document(nested);
        byte[] emptyRaw = XmpTagExtensionsTest.document(nestedSubject(""));
        byte[] bothRaw = XmpTagExtensionsTest.document(nested + MEDIA_TAGS);
        long bad = prepare("mixedAttribute", mixedRaw);
        long empty = prepare("emptyNested", emptyRaw);
        long other = prepare("nested", nestedRaw);
        long both = prepare("both", bothRaw);
        var batch = new SidecarManager(f.context, f.db, true);
        var counts = new EnumMap<ScanImport,Integer>(ScanImport.class);
        batch.importScanBatch(List.of(f.db.getMedia(bad), f.db.getMedia(empty),
                f.db.getMedia(other), f.db.getMedia(both)), true, null, () -> false, new HashMap<>(), counts);
        protectedRow(bad, mixedRaw);
        assertEquals(Map.of(ScanImport.CONFLICT, 1, ScanImport.IMPORTED, 3), counts);
        assertEquals(4, batch.sidecarReads);
        assertEquals(1, batch.sidecarJobWriteTransactions);
        assertEquals(Set.of("本地"), tags(empty));
        assertEquals(Set.of("本地"), tags(other));
        assertEquals(Set.of("media"), tags(both));
        assertArrayEquals(emptyRaw, Files.readAllBytes(side(empty)));
        assertArrayEquals(nestedRaw, Files.readAllBytes(side(other)));
        assertArrayEquals(bothRaw, Files.readAllBytes(side(both)));
    }

    @Test public void nestedOnlyScanKeepsManualTagsWhileImportingMediaRating() throws Exception {
        for (String items : List.of("", "<rdf:li>nested</rdf:li>")) {
            byte[] raw = XmpTagExtensionsTest.document(nestedSubject(items));
            long id = prepare("nestedOnly" + baselines.size(), raw);
            manager.importForScan(f.db.getMedia(id));
            assertEquals(Set.of("本地"), tags(id));
            assertEquals(2, f.db.getMedia(id).rating);
            assertEquals(1, f.scalar("SELECT count(*) FROM media_tags WHERE source='MANUAL' AND media_id=" + id));
            assertArrayEquals(raw, Files.readAllBytes(side(id)));
        }
    }

    @Test public void singleScanDoesNotClearLocalTagsForResourceOnlyInput() throws Exception {
        byte[] raw = packet(UNKNOWN);
        long id = prepare("resource", raw);
        var outcome = manager.importForScan(f.db.getMedia(id));
        protectedRow(id, raw);
        assertEquals(ScanImport.CONFLICT, outcome);
    }

    @Test public void parallelBatchScanDoesNotApplyTheReadableSubsetOrMarkItSaved() throws Exception {
        long mixedId = prepare("mixed", mixed);
        long unknownId = prepare("unknown", packet(UNKNOWN));
        long normalId = prepare("good", structured);
        long clearedId = prepare("empty", packet(""));
        var batch = new SidecarManager(f.context, f.db, true);
        var counts = new EnumMap<ScanImport,Integer>(ScanImport.class);
        var pool = Executors.newFixedThreadPool(2);
        try {
            batch.importScanBatch(List.of(f.db.getMedia(mixedId), f.db.getMedia(unknownId),
                    f.db.getMedia(normalId), f.db.getMedia(clearedId)), true, pool, () -> false, new HashMap<>(), counts);
        } finally { pool.shutdownNow(); }
        protectedRow(mixedId, mixed);
        protectedRow(unknownId, packet(UNKNOWN));
        assertEquals(Map.of(ScanImport.CONFLICT, 2, ScanImport.IMPORTED, 2), counts);
        assertEquals(4, batch.sidecarReads);
        assertEquals(1, batch.sidecarJobWriteTransactions);
        assertEquals(Set.of("sky", "skycharacter"), tags(normalId));
        assertTrue(tags(clearedId).isEmpty());
        assertEquals("SAVED", f.state(clearedId));
    }

    @Test public void manualRestoreAndConfirmedExternalCannotAdoptPartialLabels() throws Exception {
        long id = prepare("manual", mixed);
        var item = f.db.getMedia(id);
        assertFalse(manager.importSidecar(item, true));
        protectedRow(id, mixed);
        assertThrows(Exception.class, () -> manager.acceptCurrentExternal(id));
        assertThrows(Exception.class, () -> manager.acceptExternal(id, StorageAccess.hash(mixed)));
        assertThrows(Exception.class, () -> manager.mergeConflict(id));
        assertFalse(manager.exportById(id, true));
        protectedRow(id, mixed);
    }

    @Test public void restoreBatchKeepsOtherItemsAndRecordsOnlyCompleteImports() throws Exception {
        long bad = prepare("bad", mixed);
        List<Long> ids = new ArrayList<>(List.of(bad));
        for(int i=0;i<7;i++) ids.add(prepare("ok"+i, structured));
        var batch = new MetadataWriteBatch(f.context);
        var run = batch.run(batch.createRestore(ids).id, null);
        protectedRow(bad, mixed);
        assertEquals("PARTIAL", run.status);
        assertEquals(8, run.processed);
        assertEquals(7, run.saved);
        assertEquals(1, run.failed);
        for(long id : ids.subList(1, ids.size())) assertEquals(Set.of("sky", "skycharacter"), tags(id));
        assertEquals(1, f.scalar("SELECT count(*) FROM metadata_save_items WHERE media_id=" + bad
                + " AND run_id=" + run.id + " AND status='FAILED'"));
    }

    @Test public void completeStructureImportsAndWritesBackOnlyTheRequestedChanges() throws Exception {
        long id = prepare("safe", structured);
        assertEquals(ScanImport.IMPORTED, manager.importForScan(f.db.getMedia(id)));
        assertEquals(Set.of("sky", "skycharacter"), tags(id));
        assertEquals(2, f.db.getMedia(id).rating);
        assertFalse(f.db.getMedia(id).favorite);
        f.db.setRating(id, 4);
        assertTrue(manager.exportById(id));
        var raw = Files.readAllBytes(side(id));
        assertTrue(XmpCodec.preservesExtensions(structured, raw));
        var data = XmpCodec.read(raw);
        assertEquals(Integer.valueOf(4), data.rating);
        assertEquals(Set.of("sky", "skycharacter"), data.tags);
        f.db.addTagToMedia(id, "fresh", "MANUAL", 1);
        assertTrue(manager.exportById(id));
        var edited = Files.readAllBytes(side(id));
        assertEquals(Set.of("sky", "skycharacter", "fresh"), XmpCodec.read(edited).tags);
        assertTrue(XmpCodec.preservesExtensions(structured, edited));
        assertEquals("SAVED", f.state(id));
        assertEquals(StorageAccess.hash(edited), manager.job(id).baseline);
    }

    @Test public void integrityCannotAuthorizeIncompleteLabelsButCanAdoptStructuredTags() throws Exception {
        long bad = prepare("incomplete", mixed);
        long good = prepare("complete", structured);
        f.db.setRating(bad, 4);
        var lib = new IntegrityLibrary(f.context, control);
        try (var scan = new IntegrityScan(f.context, control, Scope.all(), true, null, p -> {})) {
            scan.run();
            var issues = scan.page(lib, control, "", "", 0).items();
            var invalid = scan.detail(issues.stream().filter(i -> i.id()==bad).findFirst().orElseThrow(), lib, control);
            assertFalse(scan.resolve(invalid, "external", lib, control).changed());
            assertNull(invalid.decision());
            assertTrue(invalid.detail(), invalid.detail().contains("标签"));
            assertEquals(Set.of("本地"), tags(bad));
            assertEquals(4, f.db.getMedia(bad).rating);
            assertEquals("PENDING", f.state(bad));
            assertEquals(baselines.get(bad), manager.job(bad).baseline);
            assertArrayEquals(mixed, Files.readAllBytes(side(bad)));
            var valid = scan.detail(issues.stream().filter(i -> i.id()==good).findFirst().orElseThrow(), lib, control);
            assertTrue(valid.decision().externalAvailable());
            assertTrue(scan.resolve(valid, "external", lib, control).resolved());
            assertEquals(1, scan.findings.count());
            assertEquals(Set.of("sky", "skycharacter"), tags(good));
            assertEquals(0, f.scalar("SELECT count(*) FROM sidecar_receipts"));
        }
    }

    @Test public void anUnreadableEntryCannotBeCertifiedEvenWhenTheVisibleTagsMatch() throws Exception {
        byte[] raw = packet("<rdf:li>本地</rdf:li>" + UNKNOWN);
        long id = prepare("partial", raw);
        assertFalse(manager.exportById(id, true));
        protectedRow(id, raw);
        var batch = new MetadataWriteBatch(f.context);
        var run = batch.run(batch.createConflicts(List.of(id), MetadataWriteBatch.CONFLICT_EXTERNAL).id, null);
        assertEquals(0, run.saved);
        assertEquals(1, run.failed);
        protectedRow(id, raw);
    }

    @Test public void aPreparedIncompletePacketCannotBeCommittedByTheRowWriter() throws Exception {
        long id = prepare("row", mixed);
        var before = manager.job(id);
        var sql = f.db.getWritableDatabase();
        sql.beginTransaction();
        try {
            var incomplete = XmpCodec.read(mixed);
            assertThrows(SidecarManager.Conflict.class, () -> manager.applyImportedRow(sql, id, before.revision,
                    incomplete, StorageAccess.hash(mixed), 1, mixed.length, null, new boolean[1]));
            assertEquals(Set.of("本地"), tags(id));
            assertEquals(before.baseline, manager.job(id).baseline);
            assertEquals(5, f.db.getMedia(id).rating);
        } finally { sql.endTransaction(); }
    }

    @Test public void mixedBatchExportCannotClaimSuccessWhenVisibleSubsetMatches() throws Exception {
        byte[] raw = packet("<rdf:li>本地</rdf:li>" + UNKNOWN);
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < MetadataWriteBatch.BULK_THRESHOLD + 1; i++) {
            long id = prepare("export" + i, i == 0 ? raw : structured);
            ids.add(id);
            if (i != 0) manager.acceptCurrentExternal(id);
            f.db.setRating(id, 3);
        }
        var batch = new MetadataWriteBatch(f.context);
        var run = batch.run(batch.create(ids, true).id, null);
        long bad = ids.get(0);
        assertEquals(ids.size(), run.processed);
        assertEquals(ids.size() - 1, run.saved);
        assertEquals(1, run.failed);
        assertEquals("CONFLICT", f.state(bad));
        assertEquals(Set.of("本地"), tags(bad));
        assertEquals(3, f.db.getMedia(bad).rating);
        assertEquals(baselines.get(bad), manager.job(bad).baseline);
        assertArrayEquals(raw, Files.readAllBytes(side(bad)));
        assertEquals(0, f.scalar("SELECT count(*) FROM sidecar_receipts"));
        for (long id : ids.subList(1,ids.size())) {
            byte[] bytes = Files.readAllBytes(side(id));
            assertEquals(Integer.valueOf(3), XmpCodec.read(bytes).rating);
            assertTrue(XmpCodec.preservesExtensions(structured,bytes));
        }
    }

    @Test public void validTwinCannotSilentlyDiscardAnUnidentifiedLegacyItem() throws Exception {
        byte[] valid = packet("<rdf:li>accepted</rdf:li>");
        long id = prepare("dual", valid);
        Path legacy = side(id).resolveSibling("dual.png.xmp");
        for (byte[] original : List.of(packet("<rdf:li/>"), packet(UNKNOWN), mixed)) {
            Files.write(legacy, original);
            String primary = StorageAccess.hash(valid), secondary = StorageAccess.hash(original);
            assertThrows(Exception.class, () -> manager.acceptDualExternal(id, false, primary, secondary));
            assertThrows(Exception.class, () -> manager.acceptDualExternal(id, true, primary, secondary));
            assertThrows(Exception.class, () -> manager.mergeConflict(id));
            assertFalse(manager.exportById(id,true));
            assertArrayEquals(original, Files.readAllBytes(legacy));
            protectedRow(id, valid);
        }
    }

    @Test public void correctedExternalFileCanBeAdoptedAfterBlockedImport() throws Exception {
        long id = prepare("repair", mixed);
        assertThrows(XmpCodec.IncompleteTags.class, () -> manager.acceptCurrentExternal(id));
        protectedRow(id, mixed);
        Files.write(side(id), structured);
        assertTrue(manager.acceptExternal(id, StorageAccess.hash(structured)));
        assertEquals(Set.of("sky", "skycharacter"), tags(id));
        assertEquals(2, f.db.getMedia(id).rating);
        assertFalse(f.db.getMedia(id).favorite);
        assertEquals("SAVED", f.state(id));
    }

    @Test public void embeddedUnknownDataCannotReplacePreviouslyImportedTags() throws Exception {
        var media = f.media("embedded.png");
        EmbeddedMetadata.apply(f.context, media, XmpCodec.read(XmpCodec.writeFast(Set.of("原有"), 5, true)));
        assertEquals(Set.of("原有"), tags(media.id));
        EmbeddedMetadata.apply(f.context, media, XmpCodec.read(mixed));
        EmbeddedMetadata.applyBatch(f.context, Map.of(media, XmpCodec.read(packet(UNKNOWN))));
        assertEquals(Set.of("原有"), tags(media.id));
        assertEquals(5, f.db.getMedia(media.id).rating);
        assertTrue(f.db.getMedia(media.id).favorite);
    }
}
