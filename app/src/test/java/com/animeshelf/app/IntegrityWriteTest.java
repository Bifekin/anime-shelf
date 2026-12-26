package com.animeshelf.app;

import android.os.CancellationSignal;

import com.animeshelf.app.Integrity.Control;
import com.animeshelf.app.Integrity.Decision;
import com.animeshelf.app.Integrity.Row;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Set;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class IntegrityWriteTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private final Control control=new Control() {
        final CancellationSignal signal=new CancellationSignal();
        public CancellationSignal signal() { return signal; }
        public void check() { signal.throwIfCanceled(); }
    };
    private SidecarManager manager;
    private IntegrityLibrary library;
    private Path image, side;
    private long id;
    private byte[] external;

    @Before public void before() throws Exception {
        f.setup();
        manager=new SidecarManager(f.context,f.db);
        library=new IntegrityLibrary(f.context,control);
        Models.MediaItem m=f.media("image.jpg");
        id=m.id;
        image=new File(m.path).toPath();
        side=image.resolveSibling("image.xmp");
        f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=? WHERE id=?",
                new Object[]{image.toFile().lastModified(),id});
        f.db.addTagToMedia(id,"图库","MANUAL",1);
        f.db.setRating(id,2);
        assertTrue(manager.exportById(id));
        external=XmpCodec.write(null,Set.of("外部"),5,true);
        Files.write(side,external);
    }

    @After public void after() { f.close(); }

    private Row row() { return library.rows(new long[]{id}).get(id); }

    private Set<String> tags() { return library.tags(new long[]{id}).get(id); }

    private long savedAt() {
        try (var cursor=f.db.getReadableDatabase().rawQuery(
                "SELECT saved_at FROM sidecar_jobs WHERE media_id=?",new String[]{Long.toString(id)})) {
            assertTrue(cursor.moveToFirst());
            return cursor.getLong(0);
        }
    }

    private Decision decision() {
        try(var disk=new IntegrityDisk(f.context,control,k->k==id)) {
            disk.mode(true,true);
            var current=row();
            var local=tags();
            var result=disk.inspect(current,()->local);
            var approval=IntegrityComparison.build(current,local,disk,result,library.epoch(),true).decision();
            assertNotNull(result.toString(),approval);
            return approval;
        }
    }

    private void saved(Set<String> tags,int rating,boolean favorite) throws Exception {
        var disk=XmpCodec.read(Files.readAllBytes(side));
        assertEquals(tags,disk.tags);
        assertEquals(tags,tags());
        assertEquals(Integer.valueOf(rating),disk.rating);
        assertEquals(rating,row().rating());
        assertEquals(Boolean.valueOf(favorite),disk.favorite);
        assertEquals(favorite,row().favorite());
        assertEquals("SAVED",row().status());
        assertEquals(StorageAccess.hash(Files.readAllBytes(side)),row().hash());
        assertEquals(0,f.scalar("SELECT COUNT(*) FROM sidecar_receipts"));
    }

    @Test public void libraryPreservesForeignFieldsAndNeverCleansPartFiles() throws Exception {
        Files.write(side,("<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
                +"<rdf:Description xmlns:user=\"urn:app-test\" user:annotation=\"extra-value\"/></rdf:RDF>")
                .getBytes(StandardCharsets.UTF_8));
        Path part=side.resolveSibling(".animeshelf-other.xmp.part");
        Files.write(part,external);
        var expected=decision();
        assertTrue(manager.resolveIntegrity(expected,"library"));
        saved(Set.of("图库"),2,false);
        assertTrue(new String(Files.readAllBytes(side),StandardCharsets.UTF_8).contains("extra-value"));
        assertArrayEquals(external,Files.readAllBytes(part));
        assertFalse(manager.resolveIntegrity(expected,"library"));
    }

    @Test public void mergeRetainsBothTagSetsAndUsesExistingRatingAndFavoritePolicy() throws Exception {
        assertTrue(manager.resolveIntegrity(decision(),"merge"));
        saved(Set.of("图库","外部"),5,true);
    }

    @Test public void externalChangesOnlyExplicitFieldsWithoutWritingSidecar() throws Exception {
        f.db.setFavorite(id,true);
        f.db.addTagToMedia(id,"新增标签","MANUAL",1);
        byte[] raw=("<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
                +"<rdf:Description xmlns:xmp=\"http://ns.adobe.com/xap/1.0/\" xmp:Rating=\"4\"/></rdf:RDF>")
                .getBytes(StandardCharsets.UTF_8);
        Files.write(side,raw);
        var time=Files.getLastModifiedTime(side);
        long previousSave=savedAt();
        assertTrue(manager.resolveIntegrity(decision(),"external"));
        assertArrayEquals(raw,Files.readAllBytes(side));
        assertEquals(time,Files.getLastModifiedTime(side));
        assertEquals(4,row().rating());
        assertTrue(row().favorite());
        assertEquals(Set.of("图库","新增标签"),tags());
        assertEquals("PENDING",row().status());
        assertEquals(StorageAccess.hash(raw),row().hash());
        assertEquals(previousSave,savedAt());
        var batch=new MetadataWriteBatch(f.context);
        var run=batch.create(null,false);
        assertEquals(1,run.total);
        var result=batch.run(run.id,null);
        assertEquals("COMPLETED",result.status);
        assertEquals(1,result.saved);
        assertEquals(0,result.failed);
        saved(Set.of("图库","新增标签"),4,true);
        assertTrue(savedAt()>previousSave);
    }

    @Test public void foreignFieldsAloneCannotBeAdopted() throws Exception {
        f.db.setFavorite(id,true);
        var raw=("<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
                +"<rdf:Description xmlns:user=\"urn:app-test\" user:annotation=\"extra-value\"/></rdf:RDF>")
                .getBytes(StandardCharsets.UTF_8);
        Files.write(side,raw);
        var current=row();
        var approval=decision();
        assertFalse(approval.externalAvailable());
        assertFalse(manager.resolveIntegrity(approval,"external"));
        assertThrows(SidecarManager.Conflict.class,()->manager.acceptExternal(id,StorageAccess.hash(raw)));
        assertEquals(current,row());
        assertArrayEquals(raw,Files.readAllBytes(side));
    }

    @Test public void explicitClearsAndZeroValuesCanCompleteAPendingJob() throws Exception {
        f.db.setFavorite(id,true);
        Files.write(side,XmpCodec.write(null,Set.of(),0,false));
        var approval=decision();
        assertTrue(approval.externalAvailable());
        assertTrue(manager.resolveIntegrity(approval,"external"));
        saved(Set.of(),0,false);
        assertEquals(0,new MetadataWriteBatch(f.context).create(null,false).total);
    }

    @Test public void partialExternalDoesNotInventLocalEditsForACleanJob() throws Exception {
        Files.write(side,("<rdf:RDF xmlns:rdf='"+XmpCodec.RDF+"'><rdf:Description xmlns:xmp='"
                +XmpCodec.XMP+"' xmp:Rating='0'/></rdf:RDF>").getBytes(StandardCharsets.UTF_8));
        assertEquals("SAVED",row().status());
        assertTrue(manager.resolveIntegrity(decision(),"external"));
        assertEquals(0,row().rating());
        assertEquals(Set.of("图库"),tags());
        assertEquals("SAVED",row().status());
        assertEquals(0,new MetadataWriteBatch(f.context).create(null,false).total);
    }

    @Test public void partialExternalCannotClearFailedOrConflictedLocalEdits() throws Exception {
        f.db.setFavorite(id,true);
        for (String status:Set.of("FAILED","CONFLICT")) {
            manager.state(id,status,"上次保存失败");
            Files.write(side,("<rdf:RDF xmlns:rdf='"+XmpCodec.RDF+"'><rdf:Description xmlns:dc='"
                    +XmpCodec.DC+"'><dc:subject><rdf:Bag/></dc:subject></rdf:Description></rdf:RDF>")
                    .getBytes(StandardCharsets.UTF_8));
            assertTrue(manager.resolveIntegrity(decision(),"external"));
            assertTrue(tags().isEmpty());
            assertTrue(row().favorite());
            assertEquals("PENDING",row().status());
        }
    }

    @Test public void comparedAndBatchConflictAdoptionRetainPendingFields() throws Exception {
        f.db.addTagToMedia(id,"未写入","MANUAL",1);
        var batch=new MetadataWriteBatch(f.context);
        for (int rating:new int[]{3,4}) {
            manager.state(id,"CONFLICT","待比较");
            byte[] raw=("<rdf:RDF xmlns:rdf='"+XmpCodec.RDF+"'><rdf:Description xmlns:xmp='"
                    +XmpCodec.XMP+"' xmp:Rating='"+rating+"'/></rdf:RDF>").getBytes(StandardCharsets.UTF_8);
            Files.write(side,raw);
            if (rating==3) assertTrue(manager.acceptExternal(id,StorageAccess.hash(raw)));
            else assertEquals(1,batch.run(batch.createConflicts(true).id,null).saved);
            assertEquals(rating,row().rating());
            assertEquals("PENDING",row().status());
            assertEquals(StorageAccess.hash(raw),row().hash());
            assertArrayEquals(raw,Files.readAllBytes(side));
        }
        assertEquals(1,batch.run(batch.create(null,false).id,null).saved);
        saved(Set.of("图库","未写入"),4,false);
    }

    @Test public void missingAllowsOnlyRecreationAndOnlyWhileStillMissing() throws Exception {
        Files.delete(side);
        var expected=decision();
        assertTrue(expected.missing());
        for(String mode:Set.of("external","merge","other")) assertFalse(manager.resolveIntegrity(expected,mode));
        assertFalse(Files.exists(side));
        Files.write(side,external);
        assertFalse(manager.resolveIntegrity(expected,"library"));
        assertArrayEquals(external,Files.readAllBytes(side));
        Files.delete(side);
        assertTrue(manager.resolveIntegrity(decision(),"library"));
        saved(Set.of("图库"),2,false);
    }

    @Test public void changingEitherSideOrAddingAnOwnerInvalidatesTheDecision() throws Exception {
        var expected=decision();
        FileTime before=Files.getLastModifiedTime(side);
        byte[] replaced=XmpCodec.write(null,Set.of("新图"),5,true);
        assertEquals(external.length,replaced.length);
        Files.write(side,replaced);
        Files.setLastModifiedTime(side,before);
        assertFalse(manager.resolveIntegrity(expected,"library"));
        assertArrayEquals(replaced,Files.readAllBytes(side));
        expected=decision();
        f.db.setRating(id,3);
        assertFalse(manager.resolveIntegrity(expected,"external"));
        assertEquals(3,row().rating());
        expected=decision();
        Path alternate=side.resolveSibling("image.jpg.xmp");
        Files.write(alternate,replaced);
        assertFalse(manager.resolveIntegrity(expected,"merge"));
        assertArrayEquals(replaced,Files.readAllBytes(alternate));
        Files.delete(alternate);
        Path other=side.resolveSibling("image.unknown");
        Files.write(other,new byte[]{1});
        assertFalse(manager.resolveIntegrity(expected,"library"));
        Files.delete(other);
        Files.write(image,new byte[]{20,42});
        assertFalse(manager.resolveIntegrity(expected,"library"));
        assertArrayEquals(replaced,Files.readAllBytes(side));
        assertEquals(Set.of("图库"),tags());
    }

    @Test public void outstandingIntentIsLeftForTheRecoveryFlow() throws Exception {
        var expected=decision();
        var dir=new StorageAccess.Ref(null,f.directory);
        String key=StorageAccess.hash((dir.token()+"/image.xmp").getBytes(StandardCharsets.UTF_8));
        Path log=new File(manager.access.journalDir(),key+".json").toPath();
        Files.write(log,new byte[]{1,2});
        assertFalse(manager.resolveIntegrity(expected,"library"));
        assertArrayEquals(new byte[]{1,2},Files.readAllBytes(log));
        assertArrayEquals(external,Files.readAllBytes(side));
        assertEquals(0,f.scalar("SELECT COUNT(*) FROM sidecar_receipts"));
    }

    @Test public void cancelBeforeMutationAbortsButAfterMutationFinishesTheCommit() throws Exception {
        var expected=decision();
        var cancelled=new Control(){
            private final CancellationSignal stop=new CancellationSignal();
            public CancellationSignal signal() {return stop;}
            public void check(){stop.throwIfCanceled();}
        };
        cancelled.signal().cancel();
        assertThrows(android.os.OperationCanceledException.class,
                ()->manager.resolveIntegrity(expected,"library",cancelled));
        assertEquals(0,f.scalar("SELECT COUNT(*) FROM sidecar_receipts"));
        assertArrayEquals(external,Files.readAllBytes(side));
        manager.afterWrite=control.signal()::cancel;
        assertTrue(manager.resolveIntegrity(expected,"library",control));
        assertTrue(control.signal().isCanceled());
        assertEquals("SAVED",f.state(id));
        assertEquals(0,f.scalar("SELECT COUNT(*) FROM sidecar_receipts"));
        assertEquals(Set.of("图库"),XmpCodec.read(Files.readAllBytes(side)).tags);
    }

    @Test public void postWriteReplacementDoesNotCommitAnUnverifiedBaseline() throws Exception {
        var expected=decision();
        manager.afterWrite=()->{
            try { Files.write(side,external); }
            catch (java.io.IOException e) { throw new AssertionError(e); }
        };
        assertFalse(manager.resolveIntegrity(expected,"library"));
        assertEquals(1,f.scalar("SELECT COUNT(*) FROM sidecar_receipts"));
        assertArrayEquals(external,Files.readAllBytes(side));
        assertEquals(expected.row().hash(),row().hash());
    }
}
