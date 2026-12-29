package com.animeshelf.app;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowEnvironment;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class StorageRobustnessTest {
    private Context context;
    private AppDatabase db;
    private File root;

    @Before
    public void setUp() throws Exception {
        context = RuntimeEnvironment.getApplication();
        resetSingleton(AppDatabase.class, "INSTANCE");
        resetSingleton(FileJobs.class, "instance");
        context.deleteDatabase("anime_shelf.db");
        context.deleteDatabase("file_tasks.db");
        db = AppDatabase.get(context);
        root = new File(context.getFilesDir(), "robustness-" + UUID.randomUUID());
        assertTrue(root.mkdirs());
        File journalDir = new StorageAccess(context).journalDir();
        File[] leftover = journalDir.listFiles();
        if (leftover != null) {
            for (File f : leftover) f.delete();
        }
    }

    private static void resetSingleton(Class<?> clazz, String fieldName) throws Exception {
        Field f = clazz.getDeclaredField(fieldName);
        f.setAccessible(true);
        f.set(null, null);
    }

    private Models.MediaItem insertMedia(File dir, String relPath, String name, byte[] bytes) throws Exception {
        File file = new File(dir, name);
        Files.write(file.toPath(), bytes);
        assertTrue(file.setLastModified(1700000000000L));
        Models.MediaItem m = new Models.MediaItem();
        m.name = name;
        m.path = file.getAbsolutePath();
        m.uri = Uri.fromFile(file).toString();
        m.mime = name.endsWith(".jpg") ? "image/jpeg" : "image/png";
        m.volume = "primary";
        m.relativePath = relPath;
        m.size = file.length();
        m.dateModified = file.lastModified();
        return db.getMedia(db.upsertMedia(m));
    }

    private Set<String> tagSet(long mediaId) {
        Set<String> out = new HashSet<>();
        for (Models.Tag t : db.getTagsForMedia(mediaId)) out.add(t.name);
        return out;
    }

    // F1: Transferring a dirty source (unsaved DB changes) into a folder with an existing shared XMP
    // must preserve the source's unsaved DB tags, rating, and favorite in both disk XMP and DB.
    @Test
    @Config(sdk = 34, shadows = TrashDeletionTest.PermissionEnvironment.class)
    public void transfer_sharedXmpMerge_preservesUnsavedSourceDbTags() throws Exception {
        ShadowEnvironment.setExternalStorageDirectory(root.toPath());
        TrashDeletionTest.PermissionEnvironment.allowed = true;
        try {
            File srcDir = new File(root, "src");
            File dstDir = new File(root, "dst");
            assertTrue(srcDir.mkdirs());
            assertTrue(dstDir.mkdirs());

        Models.MediaItem src = insertMedia(srcDir, "src/", "hero.jpg", new byte[]{1, 2, 3, 4});
        db.addTagToMedia(src.id, "diskSrc", "MANUAL", 1);
        db.setRating(src.id, 2);
        assertTrue(new SidecarManager(context, db).exportById(src.id));

        // Now add unsaved DB edits (do NOT export -> status is PENDING).
        db.addTagToMedia(src.id, "unsavedDb", "MANUAL", 1);
        db.setRating(src.id, 5);
        db.setFavorite(src.id, true);
        assertEquals("PENDING", new SidecarManager(context, db).job(src.id).status);

        // Destination already has a same-stem sibling with its own saved XMP.
        Models.MediaItem dstSibling = insertMedia(dstDir, "dst/", "hero.png", new byte[]{9, 8, 7, 6});
        db.addTagToMedia(dstSibling.id, "destTag", "MANUAL", 1);
        db.setRating(dstSibling.id, 3);
        assertTrue(new SidecarManager(context, db).exportById(dstSibling.id));

        // Move src into dst -> triggers shared XMP merge.
        Models.MediaItem moved = new FileOperations(context)
                .transfer(db.getMedia(src.id), new StorageAccess.Ref(null, dstDir), "hero.jpg", true, false, null);

        File mergedXmpFile = new File(dstDir, "hero.xmp");
        assertTrue(mergedXmpFile.isFile());
        XmpCodec.Data onDisk = XmpCodec.read(Files.readAllBytes(mergedXmpFile.toPath()));
        assertEquals(new HashSet<>(Arrays.asList("diskSrc", "unsavedDb", "destTag")), onDisk.tags);
        assertEquals(Integer.valueOf(5), onDisk.rating);
        assertEquals(Boolean.TRUE, onDisk.favorite);

        // Both moved media and destination sibling must have the full merged metadata & SAVED status.
        assertEquals(new HashSet<>(Arrays.asList("diskSrc", "unsavedDb", "destTag")), tagSet(moved.id));
        assertEquals(5, db.getMedia(moved.id).rating);
        assertTrue(db.getMedia(moved.id).favorite);
        assertEquals("SAVED", new SidecarManager(context, db).job(moved.id).status);

        assertEquals(new HashSet<>(Arrays.asList("diskSrc", "unsavedDb", "destTag")), tagSet(dstSibling.id));
        assertEquals(5, db.getMedia(dstSibling.id).rating);
        assertTrue(db.getMedia(dstSibling.id).favorite);

        // Also verify when source disk XMP bytes == dest disk XMP bytes, but source has unsaved DB edits.
        Models.MediaItem srcSame = insertMedia(srcDir, "src/", "same.jpg", new byte[]{11, 12, 13});
        db.addTagToMedia(srcSame.id, "common", "MANUAL", 1);
        assertTrue(new SidecarManager(context, db).exportById(srcSame.id));
        byte[] identicalXmp = Files.readAllBytes(new File(srcDir, "same.xmp").toPath());
        Files.write(new File(dstDir, "same.xmp").toPath(), identicalXmp);
        db.addTagToMedia(srcSame.id, "unsavedOnly", "MANUAL", 1);
        assertEquals("PENDING", new SidecarManager(context, db).job(srcSame.id).status);

            Models.MediaItem movedSame = new FileOperations(context)
                    .transfer(db.getMedia(srcSame.id), new StorageAccess.Ref(null, dstDir), "same.jpg", true, false, null);
            XmpCodec.Data sameDisk = XmpCodec.read(Files.readAllBytes(new File(dstDir, "same.xmp").toPath()));
            assertEquals(new HashSet<>(Arrays.asList("common", "unsavedOnly")), sameDisk.tags);
            assertEquals(new HashSet<>(Arrays.asList("common", "unsavedOnly")), tagSet(movedSame.id));
        } finally {
            TrashDeletionTest.PermissionEnvironment.allowed = false;
        }
    }

    private static byte[] attributed(String name,String value) {
        return ("<x:xmpmeta xmlns:x='adobe:ns:meta/'><rdf:RDF xmlns:rdf='"+XmpCodec.RDF+"'>"
                +"<rdf:Description xmlns:xmp='"+XmpCodec.XMP+"' xmp:Rating='2' xmlns:art='urn:art' art:"+name+"='"+value+"'/>"
                +"</rdf:RDF></x:xmpmeta>").getBytes(StandardCharsets.UTF_8);
    }

    @Test public void dualNamesNeverDiscardDamagedOrUnrelatedThirdPartyFields() throws Exception {
        var manager=new SidecarManager(context,db);
        var media=insertMedia(root,"dual/","risk.jpg",new byte[]{1});
        var primary=new File(root,"risk.xmp").toPath();
        var legacy=new File(root,"risk.jpg.xmp").toPath();
        byte[] author=attributed("author","A"), source=attributed("origin","site"),
               changed=attributed("author","B"), broken={8,2};
        for(byte[][] pair:new byte[][][]{{author,source},{author,changed},{broken,author},{author,broken},{broken,broken}}){
            Files.write(primary,pair[0]);
            Files.write(legacy,pair[1]);
            assertThrows(Exception.class,()->manager.mergeConflict(media.id));
            assertFalse(manager.exportById(media.id,true));
            for(boolean pick:new boolean[]{true,false})
                assertThrows(Exception.class,()->manager.acceptDualExternal(media.id,pick,StorageAccess.hash(pair[0]),StorageAccess.hash(pair[1])));
            assertArrayEquals(pair[0],Files.readAllBytes(primary));
            assertArrayEquals(pair[1],Files.readAllBytes(legacy));
        }
        Files.write(primary,author);
        Files.write(legacy,author);
        assertTrue(manager.mergeConflict(media.id));
        assertFalse(Files.exists(legacy));
        assertTrue(new String(Files.readAllBytes(primary),StandardCharsets.UTF_8).contains("art:author=\"A\""));
    }

    @Test public void complexPacketsKeepAttributionOnConsecutiveWrites() throws Exception {
        byte[] original=attributed("author","Artist");
        for(int i=0;i<100;i++){
            byte[] next=XmpCodec.write(original,List.of("tag"+i),4,true);
            assertTrue(new String(next,StandardCharsets.UTF_8).contains("Artist"));
            assertTrue(XmpCodec.read(next).tags.contains("tag"+i));
        }
        assertThrows(Exception.class,()->XmpCodec.write(new byte[]{12},List.of("tag"),4,false));
    }

    // F2: Dual-naming XMP coexistence (a.xmp + a.jpg.xmp with different contents) must be inspectable
    // and cleanly resolvable via 3-way merge, force library overwrite, or explicit dual external choice.
    @Test
    public void dualXmpConflict_mergeAndForceLibrary_bothResolveCleanly() throws Exception {
        File dir = new File(root, "dual");
        assertTrue(dir.mkdirs());

        // Case A: Inspect + 3-way merge
        Models.MediaItem m1 = insertMedia(dir, "dual/", "merge.jpg", new byte[]{1, 1, 1});
        db.addTagToMedia(m1.id, "libTag", "MANUAL", 1);
        db.setRating(m1.id, 3);
        Files.write(new File(dir, "merge.xmp").toPath(),
                XmpCodec.write(null, Collections.singleton("canonTag"), 2, false));
        Files.write(new File(dir, "merge.jpg.xmp").toPath(),
                XmpCodec.write(null, Collections.singleton("legacyTag"), 5, true));

        SidecarManager manager = new SidecarManager(context, db);
        assertEquals(SidecarManager.ScanImport.CONFLICT, manager.importForScan(db.getMedia(m1.id), true));

        try (ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup()) {
            MetadataConflict.Inspection info = MetadataConflict.inspect(controller.get(), db, m1.id);
            assertTrue("Dual XMP must be inspectable (not deadlocked)", info.available);
            assertTrue(info.dualNamingConflict);
            assertEquals("双 XMP 共存", info.badge);
            assertNotNull(info.canonicalHash);
            assertNotNull(info.legacyHash);

            assertTrue(manager.mergeConflict(m1.id, info.externalHash, true));
        }

        assertTrue(new File(dir, "merge.xmp").isFile());
        assertFalse("Redundant legacy .ext.xmp must be removed after merge",
                new File(dir, "merge.jpg.xmp").exists());
        XmpCodec.Data mergedDisk = XmpCodec.read(Files.readAllBytes(new File(dir, "merge.xmp").toPath()));
        assertEquals(new HashSet<>(Arrays.asList("libTag", "canonTag", "legacyTag")), mergedDisk.tags);
        assertEquals(Integer.valueOf(5), mergedDisk.rating);
        assertEquals(Boolean.TRUE, mergedDisk.favorite);
        assertEquals("SAVED", manager.job(m1.id).status);
        assertEquals(new HashSet<>(Arrays.asList("libTag", "canonTag", "legacyTag")), tagSet(m1.id));

        // Case B: Force library overwrite (exportById(id, true))
        Models.MediaItem m2 = insertMedia(dir, "dual/", "force.jpg", new byte[]{2, 2, 2});
        db.addTagToMedia(m2.id, "onlyLib", "MANUAL", 1);
        db.setRating(m2.id, 4);
        Files.write(new File(dir, "force.xmp").toPath(),
                XmpCodec.write(null, Collections.singleton("oldCanon"), 1, false));
        Files.write(new File(dir, "force.jpg.xmp").toPath(),
                XmpCodec.write(null, Collections.singleton("oldLegacy"), 2, false));

        assertTrue("exportById(id, true) must resolve dual XMP conflict", manager.exportById(m2.id, true));
        assertTrue(new File(dir, "force.xmp").isFile());
        assertFalse(new File(dir, "force.jpg.xmp").exists());
        XmpCodec.Data forceDisk = XmpCodec.read(Files.readAllBytes(new File(dir, "force.xmp").toPath()));
        assertEquals(Collections.singleton("onlyLib"), forceDisk.tags);
        assertEquals(Integer.valueOf(4), forceDisk.rating);
        assertEquals("SAVED", manager.job(m2.id).status);

        // Case C: acceptDualExternal choosing legacy .ext.xmp
        Models.MediaItem m3 = insertMedia(dir, "dual/", "pick.jpg", new byte[]{3, 3, 3});
        Files.write(new File(dir, "pick.xmp").toPath(),
                XmpCodec.write(null, Collections.singleton("canonVal"), 1, false));
        Files.write(new File(dir, "pick.jpg.xmp").toPath(),
                XmpCodec.write(null, Collections.singleton("legacyVal"), 5, true));
        try (ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup()) {
            MetadataConflict.Inspection info = MetadataConflict.inspect(controller.get(), db, m3.id);
            assertTrue(info.dualNamingConflict);
            assertTrue(manager.acceptDualExternal(m3.id, true, info.canonicalHash, info.legacyHash));
        }
        assertTrue(new File(dir, "pick.xmp").isFile());
        assertFalse(new File(dir, "pick.jpg.xmp").exists());
        assertEquals(Collections.singleton("legacyVal"), tagSet(m3.id));
        assertEquals(5, db.getMedia(m3.id).rating);
        assertTrue(db.getMedia(m3.id).favorite);
        assertEquals("SAVED", manager.job(m3.id).status);
    }

    // F3: Bulk write batch with >= 16 items containing same-stem shared siblings in the same chunk
    // must serialize shared items so sibling #2 never clobbers sibling #1 or hits a false Conflict.
    @Test
    public void bulkWriteBatch_sharedSiblingsInSameChunk_noClobberOrFalseConflict() throws Exception {
        File dir = new File(root, "bulk");
        assertTrue(dir.mkdirs());

        // Create 16 exclusive items + 2 pairs of shared siblings (20 total -> triggers runBulkPage).
        List<Long> exclusiveIds = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            Models.MediaItem item = insertMedia(dir, "bulk/", String.format("img_%02d.jpg", i), new byte[]{(byte) i, 1, 2});
            db.addTagToMedia(item.id, "tag_" + i, "MANUAL", 1);
            exclusiveIds.add(item.id);
        }

        // Pair 1: identical edits on shared XMP -> both should end SAVED with zero false conflict.
        Models.MediaItem sameJpg = insertMedia(dir, "bulk/", "same.jpg", new byte[]{21, 22});
        Models.MediaItem samePng = insertMedia(dir, "bulk/", "same.png", new byte[]{23, 24});
        db.addTagToMedia(sameJpg.id, "sharedOk", "MANUAL", 1);
        db.setRating(sameJpg.id, 4);
        db.addTagToMedia(samePng.id, "sharedOk", "MANUAL", 1);
        db.setRating(samePng.id, 4);

        // Pair 2: diverging edits on shared XMP -> first saves, second must be preserved as CONFLICT (no silent clobber).
        Models.MediaItem divJpg = insertMedia(dir, "bulk/", "diverge.jpg", new byte[]{31, 32});
        Models.MediaItem divPng = insertMedia(dir, "bulk/", "diverge.png", new byte[]{33, 34});
        db.addTagToMedia(divJpg.id, "alpha", "MANUAL", 1);
        db.addTagToMedia(divPng.id, "beta", "MANUAL", 1);

        MetadataWriteBatch batch = new MetadataWriteBatch(context);
        MetadataWriteBatch.Run run = batch.create(null, false);
        assertEquals(20, run.total);
        MetadataWriteBatch.Run finished = batch.run(run.id, null);
        assertEquals("COMPLETED", finished.status);
        assertEquals(19, finished.saved);
        assertEquals(1, finished.failed);

        SidecarManager mgr = new SidecarManager(context, db);
        for (long id : exclusiveIds) {
            assertEquals("SAVED", mgr.job(id).status);
        }
        assertEquals("SAVED", mgr.job(sameJpg.id).status);
        assertEquals("SAVED", mgr.job(samePng.id).status);
        XmpCodec.Data sameDisk = XmpCodec.read(Files.readAllBytes(new File(dir, "same.xmp").toPath()));
        assertEquals(Collections.singleton("sharedOk"), sameDisk.tags);
        assertEquals(Integer.valueOf(4), sameDisk.rating);

        assertEquals("SAVED", mgr.job(divJpg.id).status);
        assertEquals("CONFLICT", mgr.job(divPng.id).status);
        XmpCodec.Data divDisk = XmpCodec.read(Files.readAllBytes(new File(dir, "diverge.xmp").toPath()));
        assertEquals("Second sibling must not clobber first sibling's XMP", Collections.singleton("alpha"), divDisk.tags);
        assertEquals("Second sibling's DB tag must remain preserved for user review", Collections.singleton("beta"), tagSet(divPng.id));
    }

    // F4: If a crash occurs in mergeConflict() after saveChecked() writes the merged XMP to disk
    // but before applyExternal() commits to SQLite, there must be NO sidecar_receipts row that
    // could falsely mark SAVED without importing merged tags; retrying mergeConflict() is idempotent.
    @Test
    public void mergeConflict_crashBeforeApplyExternal_retryIsIdempotentAndPreservesTags() throws Exception {
        File dir = new File(root, "merge-crash");
        assertTrue(dir.mkdirs());

        Models.MediaItem m = insertMedia(dir, "merge-crash/", "crash.jpg", new byte[]{5, 6, 7});
        db.addTagToMedia(m.id, "baseTag", "MANUAL", 1);
        assertTrue(new SidecarManager(context, db).exportById(m.id));

        // External edit adds extTag + rating 4; local DB edit adds libTag + favorite true.
        File xmpFile = new File(dir, "crash.xmp");
        Files.write(xmpFile.toPath(), XmpCodec.write(null, Arrays.asList("baseTag", "extTag"), 4, false));
        db.addTagToMedia(m.id, "libTag", "MANUAL", 1);
        db.setFavorite(m.id, true);

        SidecarManager crashing = new SidecarManager(context, db);
        assertEquals(SidecarManager.ScanImport.CONFLICT, crashing.importForScan(db.getMedia(m.id), true));

        crashing.afterWrite = () -> {
            throw new RuntimeException("simulated crash between saveChecked and applyExternal");
        };
        try {
            crashing.mergeConflict(m.id);
            fail("Expected simulated crash");
        } catch (RuntimeException expected) {
            assertTrue(expected.getMessage().contains("simulated crash"));
        }

        // Verify NO sidecar_receipts row was inserted during mergeConflict!
        try (Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM sidecar_receipts WHERE media_id=?", new String[]{Long.toString(m.id)})) {
            assertTrue(c.moveToFirst());
            assertEquals("mergeConflict must not leave a sidecar_receipts row", 0, c.getInt(0));
        }

        // Disk already has merged XMP; DB still has CONFLICT (did not lose extTag via false SAVED).
        XmpCodec.Data diskAfterCrash = XmpCodec.read(Files.readAllBytes(xmpFile.toPath()));
        assertEquals(new HashSet<>(Arrays.asList("baseTag", "extTag", "libTag")), diskAfterCrash.tags);
        assertEquals("CONFLICT", new SidecarManager(context, db).job(m.id).status);

        // Retrying mergeConflict() must succeed idempotently and import extTag + rating 4 into DB.
        SidecarManager recovered = new SidecarManager(context, db);
        assertTrue(recovered.mergeConflict(m.id));
        assertEquals("SAVED", recovered.job(m.id).status);
        assertEquals(new HashSet<>(Arrays.asList("baseTag", "extTag", "libTag")), tagSet(m.id));
        assertEquals(4, db.getMedia(m.id).rating);
        assertTrue(db.getMedia(m.id).favorite);
    }

    // F5: FolderOps.rename() must block on unresolved XMP journal, active MetadataWriteBatch,
    // and PAUSED/PARTIAL FileJobs tasks touching the folder; upon success it rewrites
    // sidecar_receipts.target & metadata_save_items.folder and increments SidecarManager.locationGeneration.
    @Test
    @Config(sdk = 34, shadows = TrashDeletionTest.PermissionEnvironment.class)
    public void folderRename_blocksOnPendingXmpOrConflictFileTask_andBumpsLocationGeneration() throws Exception {
        File externalRoot = new File(root, "ext");
        File folder = new File(externalRoot, "Pictures/OldDir");
        assertTrue(folder.mkdirs());
        ShadowEnvironment.setExternalStorageDirectory(externalRoot.toPath());
        TrashDeletionTest.PermissionEnvironment.allowed = true;
        try {
            Models.MediaItem item = insertMedia(folder, "Pictures/OldDir/", "pic.jpg", new byte[]{1, 2, 3});
            String key = "primary|Pictures/OldDir";

            // Gate A: Active MetadataWriteBatch must block rename.
            db.addTagToMedia(item.id, "pendingTag", "MANUAL", 1);
            MetadataWriteBatch batch = new MetadataWriteBatch(context);
            MetadataWriteBatch.Run run = batch.create(null, false);
            assertTrue(run.active());
            try {
                FolderOps.rename(context, key, "NewDir");
                fail("Active MetadataWriteBatch must block folder rename");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("元数据保存批次"));
            }
            batch.finish(run.id, "COMPLETED", null);

            // Gate B: PAUSED/PARTIAL FileJobs task with unfinished item inside the folder must block rename.
            SQLiteDatabase jobsDb = FileJobs.get(context).getWritableDatabase();
            String taskId = UUID.randomUUID().toString();
            ContentValues tv = new ContentValues();
            tv.put("id", taskId);
            tv.put("operation", "MOVE");
            tv.put("status", "PARTIAL");
            tv.put("epoch", FileJobs.epoch(context));
            tv.put("created", System.currentTimeMillis());
            tv.put("updated", System.currentTimeMillis());
            jobsDb.insertOrThrow("tasks", null, tv);
            ContentValues iv = new ContentValues();
            iv.put("id", UUID.randomUUID().toString());
            iv.put("task_id", taskId);
            iv.put("position", 0);
            iv.put("media_id", item.id);
            iv.put("source_path", item.path);
            iv.put("target_dir", "");
            iv.put("target_name", item.name);
            iv.put("status", "FAILED");
            iv.put("error", "冲突");
            jobsDb.insertOrThrow("items", null, iv);

            try {
                FolderOps.rename(context, key, "NewDir");
                fail("PARTIAL FileJobs task touching folder must block rename");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("文件任务"));
            }
            jobsDb.delete("tasks", "id=?", new String[]{taskId});

            // Gate C: Unresolved XMP journal record must block rename.
            File brokenJournal = new File(new StorageAccess(context).journalDir(), "broken.json");
            Files.write(brokenJournal.toPath(), "{not-valid-json".getBytes(StandardCharsets.UTF_8));
            try {
                FolderOps.rename(context, key, "NewDir");
                fail("Unresolved XMP journal must block rename");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("未恢复的 XMP"));
            }
            assertTrue(brokenJournal.delete());

            // Setup sidecar_receipts row and verify metadata_save_items.folder rewrite + locationGeneration bump.
            String oldTarget = new StorageAccess.Ref(null, new File(folder, "pic.xmp")).token();
            db.getWritableDatabase().execSQL(
                    "INSERT OR REPLACE INTO sidecar_receipts(media_id,revision,expected_hash,target) VALUES(?,1,'abc',?)",
                    new Object[]{item.id, oldTarget});
            long genBefore = SidecarManager.locationGeneration;

            FolderOps.rename(context, key, "NewDir");

            assertTrue("FolderOps.rename must bump SidecarManager.locationGeneration",
                    SidecarManager.locationGeneration > genBefore);
            File renamedDir = new File(externalRoot, "Pictures/NewDir");
            assertTrue(renamedDir.isDirectory());
            assertFalse(folder.exists());

            String expectedNewTarget = new StorageAccess.Ref(null, new File(renamedDir, "pic.xmp")).token();
            try (Cursor c = db.getReadableDatabase().rawQuery(
                    "SELECT target FROM sidecar_receipts WHERE media_id=?", new String[]{Long.toString(item.id)})) {
                assertTrue(c.moveToFirst());
                assertEquals(expectedNewTarget, c.getString(0));
            }
            try (Cursor c = db.getReadableDatabase().rawQuery(
                    "SELECT folder FROM metadata_save_items WHERE media_id=?", new String[]{Long.toString(item.id)})) {
                assertTrue(c.moveToFirst());
                assertEquals("Pictures/NewDir", c.getString(0));
            }
        } finally {
            TrashDeletionTest.PermissionEnvironment.allowed = false;
        }
    }

    // F6: EmptyXmpCleaner must skip groups with any offline sibling or active FileJobs item,
    // and must reset DB baseline BEFORE unlinking disk file so failures never cause false conflicts.
    @Test
    public void emptyXmpCleaner_skipsOfflineSibling_andResetsDbBeforeDelete() throws Exception {
        File dir = new File(root, "cleaner");
        assertTrue(dir.mkdirs());

        // Case A: Offline sibling sharing the same XMP stem must cause skip.
        Models.MediaItem onlineSib = insertMedia(dir, "cleaner/", "shared.jpg", new byte[]{1, 2, 3});
        Models.MediaItem offlineSib = insertMedia(dir, "cleaner/", "shared.png", new byte[]{4, 5, 6});
        db.addTagToMedia(onlineSib.id, "temp", "MANUAL", 1);
        assertTrue(new SidecarManager(context, db).exportById(onlineSib.id));
        long tempTagId = db.getTagsForMedia(onlineSib.id).get(0).id;
        db.removeTagFromMedia(onlineSib.id, tempTagId);
        assertTrue(new SidecarManager(context, db).exportById(onlineSib.id));
        // Mark sibling offline in DB.
        db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?", new Object[]{offlineSib.id});

        File sharedXmp = new File(dir, "shared.xmp");
        assertTrue(sharedXmp.isFile());
        assertTrue(XmpCodec.isEmptyShell(Files.readAllBytes(sharedXmp.toPath())));

        // Case B: Item referenced by an active/PAUSED FileJobs task must be skipped.
        Models.MediaItem jobbed = insertMedia(dir, "cleaner/", "jobbed.jpg", new byte[]{7, 8, 9});
        db.addTagToMedia(jobbed.id, "temp2", "MANUAL", 1);
        assertTrue(new SidecarManager(context, db).exportById(jobbed.id));
        long temp2Id = db.getTagsForMedia(jobbed.id).get(0).id;
        db.removeTagFromMedia(jobbed.id, temp2Id);
        assertTrue(new SidecarManager(context, db).exportById(jobbed.id));
        File jobbedXmp = new File(dir, "jobbed.xmp");
        assertTrue(jobbedXmp.isFile());

        SQLiteDatabase jobsDb = FileJobs.get(context).getWritableDatabase();
        String taskId = UUID.randomUUID().toString();
        ContentValues tv = new ContentValues();
        tv.put("id", taskId);
        tv.put("operation", "COPY");
        tv.put("status", "PAUSED");
        tv.put("epoch", FileJobs.epoch(context));
        tv.put("created", System.currentTimeMillis());
        tv.put("updated", System.currentTimeMillis());
        jobsDb.insertOrThrow("tasks", null, tv);
        ContentValues iv = new ContentValues();
        iv.put("id", UUID.randomUUID().toString());
        iv.put("task_id", taskId);
        iv.put("position", 0);
        iv.put("media_id", jobbed.id);
        iv.put("source_path", jobbed.path);
        iv.put("target_dir", "");
        iv.put("target_name", jobbed.name);
        iv.put("status", "PENDING");
        iv.put("error", "");
        jobsDb.insertOrThrow("items", null, iv);

        // Case C: Clean standalone item should be cleaned and reset baseline_hash = NULL.
        Models.MediaItem cleanItem = insertMedia(dir, "cleaner/", "safe.jpg", new byte[]{10, 11, 12});
        db.addTagToMedia(cleanItem.id, "temp3", "MANUAL", 1);
        assertTrue(new SidecarManager(context, db).exportById(cleanItem.id));
        long temp3Id = db.getTagsForMedia(cleanItem.id).get(0).id;
        db.removeTagFromMedia(cleanItem.id, temp3Id);
        assertTrue(new SidecarManager(context, db).exportById(cleanItem.id));
        File safeXmp = new File(dir, "safe.xmp");
        assertTrue(safeXmp.isFile());

        EmptyXmpCleaner.Summary summary = EmptyXmpCleaner.clean(context, new TaskUi.Progress(null, null));
        assertEquals(1, summary.cleanedFiles);
        assertTrue(summary.skippedPendingOrSibling >= 2);
        assertTrue("Offline sibling's shared XMP must NOT be deleted", sharedXmp.isFile());
        assertTrue("Active FileJobs item's XMP must NOT be deleted", jobbedXmp.isFile());
        assertFalse("Clean empty XMP must be deleted", safeXmp.exists());

        SidecarManager mgr = new SidecarManager(context, db);
        assertNull(mgr.job(cleanItem.id).baseline);
        assertEquals(SidecarManager.ScanImport.NO_FILE, mgr.importForScan(db.getMedia(cleanItem.id), true));

        // Verify crash-safety when DB is already reset before disk unlink (e.g. if file remained):
        // Writing the empty XMP back simulates crash between resetSidecarJobs() and access.delete()
        // -> next scan (fresh SidecarManager) cleanly re-imports without any false conflict!
        Files.write(safeXmp.toPath(), XmpCodec.write(null, Collections.emptyList(), 0, false));
        SidecarManager nextScan = new SidecarManager(context, db);
        SidecarManager.ScanImport rescan = nextScan.importForScan(db.getMedia(cleanItem.id), true);
        assertEquals(SidecarManager.ScanImport.IMPORTED, rescan);
        assertEquals("SAVED", nextScan.job(cleanItem.id).status);
    }

    // F7: StorageAccess.saveChecked() and recover() must clean up .bak files (and orphan .bak files)
    // so sidecar-journal/ does not leak backup files indefinitely.
    @Test
    public void storageAccess_saveAndRecover_cleansUpBakFiles() throws Exception {
        File dir = new File(root, "journal-cleanup");
        assertTrue(dir.mkdirs());
        StorageAccess access = new StorageAccess(context);
        StorageAccess.Ref dirRef = new StorageAccess.Ref(null, dir);

        // Save initial XMP then overwrite it twice -> .bak must be deleted after each commit.
        byte[] v1 = XmpCodec.write(null, Collections.singleton("v1"), 1, false);
        byte[] v2 = XmpCodec.write(null, Collections.singleton("v2"), 2, false);
        StorageAccess.Ref ref = access.save(dirRef, "item.xmp", null, v1);
        ref = access.saveChecked(dirRef, "item.xmp", ref, v2, v1);
        assertArrayEquals(v2, Files.readAllBytes(ref.file.toPath()));

        File[] afterSave = access.journalDir().listFiles();
        assertEquals("No leftover .json or .bak after successful saveChecked",
                0, afterSave == null ? 0 : afterSave.length);

        // Simulate interrupted write (.json + .bak) AND an orphan .bak with no .json.
        File target = new File(dir, "interrupted.xmp");
        Files.write(target.toPath(), v1);
        File bak = new File(access.journalDir(), "tx1.bak");
        SidecarWriteJournal.prepare(new File(access.journalDir(), "tx1.json"),
                new StorageAccess.Ref(null,target), v1, v2);
        Files.write(target.toPath(), java.util.Arrays.copyOf(v2, 64));
        File orphanBak = new File(access.journalDir(), "orphan-legacy.bak");
        Files.write(orphanBak.toPath(), v1);

        assertEquals(0, access.recover());
        assertArrayEquals("Interrupted write must be rolled back to backup bytes",
                v1, Files.readAllBytes(target.toPath()));
        assertFalse("Recovered tx1.bak must be cleaned up", bak.exists());
        assertFalse("Orphan .bak must be swept on global recover()", orphanBak.exists());
        File[] afterRecover = access.journalDir().listFiles();
        assertEquals(0, afterRecover == null ? 0 : afterRecover.length);
    }
}
