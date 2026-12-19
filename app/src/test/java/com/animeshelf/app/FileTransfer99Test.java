package com.animeshelf.app;

import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;
import com.animeshelf.app.hidden.HiddenStorage;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.*;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.UUID;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class FileTransfer99Test {
    private static final byte[] ORIGINAL = {1, 2, 3, 4};
    private static final byte[] REPLACEMENT = {8, 9, 10, 11, 12};
    private Context context;
    private AppDatabase db;
    private File source;
    private File destination;

    @Before public void setUp() throws Exception {
        context = RuntimeEnvironment.getApplication();
        java.lang.reflect.Field instance = AppDatabase.class.getDeclaredField("INSTANCE");
        instance.setAccessible(true);
        instance.set(null, null);
        context.deleteDatabase("anime_shelf.db");
        db = AppDatabase.get(context);
        File root = new File(context.getFilesDir(), UUID.randomUUID().toString());
        source = new File(root, "source");
        destination = new File(root, "target");
        assertTrue(source.mkdirs());
        assertTrue(destination.mkdir());
    }

    @Test public void nativeRenameDistinguishesUnsupportedCrossMountAndDenied() throws IOException {
        File target=new File(destination,"item.jpg");
        assertEquals(LocalFileMove.Outcome.MOVED,LocalFileMove.outcome(0,target));
        assertEquals(LocalFileMove.Outcome.UNSUPPORTED_NO_REPLACE,LocalFileMove.outcome(android.system.OsConstants.EINVAL,target));
        assertEquals(LocalFileMove.Outcome.UNSUPPORTED_NO_REPLACE,LocalFileMove.outcome(android.system.OsConstants.EPERM,target));
        assertEquals(LocalFileMove.Outcome.CROSS_DEVICE,LocalFileMove.outcome(android.system.OsConstants.EXDEV,target));
        assertEquals(LocalFileMove.Outcome.ACCESS_DENIED,LocalFileMove.outcome(android.system.OsConstants.EACCES,target));
        assertEquals(LocalFileMove.Outcome.ACCESS_DENIED,LocalFileMove.outcome(android.system.OsConstants.EROFS,target));
        assertThrows(FileOperations.TargetConflict.class,()->LocalFileMove.outcome(android.system.OsConstants.EEXIST,target));
    }

    @Test public void rejectsHiddenTargetsForMoveCopyAndOldQueuedJobs() throws Exception {
        Models.MediaItem item=media("protected.jpg");
        File xmp=new File(source,"protected.xmp");
        db.addTagToMedia(item.id,"保留的标签","MANUAL",1);
        assertTrue(new SidecarManager(context,db).exportById(item.id));
        byte[] originalXmp=Files.readAllBytes(xmp.toPath());
        File bucket=new File(destination,HiddenStorage.DIRECTORY+"/00");
        assertTrue(bucket.mkdirs());
        StorageAccess.Ref local=new StorageAccess.Ref(null,bucket);
        Uri tree=DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents","primary:");
        StorageAccess.Ref saf=new StorageAccess.Ref(
                DocumentsContract.buildDocumentUriUsingTree(tree,"primary:.animeshelfhidden/00"),null);
        FileOperations files=new FileOperations(context);
        for(StorageAccess.Ref target:java.util.List.of(local,saf))
            for(boolean move:new boolean[]{true,false}){
                IOException denied=assertThrows(IOException.class,()->files.transfer(item,target,item.name,move,false,null));
                assertEquals("不能将文件移动或复制到隐藏媒体内部目录",denied.getMessage());
            }
        assertThrows(IOException.class,()->files.directory(local,"new"));
        assertThrows(IOException.class,()->files.directory(new StorageAccess.Ref(null,destination)," .ANIMESHELFHIDDEN "));
        assertFalse(new File(bucket,"new").exists());

        try (FileJobs jobs=new FileJobs(context)) {
            String queued=jobs.create("MOVE",java.util.List.of(item.id),local);
            jobs.run(queued,ignored->{});
            FileJobs.Item failed=jobs.items(queued).get(0);
            assertEquals("FAILED",failed.status);
            assertEquals("不能将文件移动或复制到隐藏媒体内部目录",failed.error);
        }
        assertFalse(new File(bucket,item.name).exists());
        assertFalse(new File(bucket,xmp.getName()).exists());
        assertArrayEquals(ORIGINAL,Files.readAllBytes(new File(item.path).toPath()));
        assertArrayEquals(originalXmp,Files.readAllBytes(xmp.toPath()));
        assertEquals(item.uri,db.getMedia(item.id).uri);
        assertFalse(db.getMedia(item.id).hidden);
    }

    @Test public void recoveryDoesNotRemoveOriginalsForPreviouslyCommittedHiddenTargets() throws Exception {
        Models.MediaItem item=media("committed.jpg");
        File bucket=new File(destination,HiddenStorage.DIRECTORY+"/00");
        assertTrue(bucket.mkdirs());
        File misplaced=new File(bucket,item.name);
        Files.write(misplaced.toPath(),ORIGINAL);
        String payload=new org.json.JSONObject().put("destImage",misplaced.toURI().toASCIIString()).toString();
        db.getWritableDatabase().execSQL("INSERT INTO file_journal(media_id,operation,status,payload) VALUES(?,?,?,?)",
                new Object[]{item.id,"MOVE","COMMITTED",payload});
        FileOperations files=new FileOperations(context);
        assertThrows(IOException.class,()->files.recoverFor(item.id,null));
        assertEquals(0,files.recover(null));
        assertArrayEquals(ORIGINAL,Files.readAllBytes(new File(item.path).toPath()));
        assertArrayEquals(ORIGINAL,Files.readAllBytes(misplaced.toPath()));
        assertEquals(1,FileOperations.recoverableCount(context));
    }

    private Models.MediaItem media(String name) throws Exception {
        File file = new File(source, name);
        Files.write(file.toPath(), ORIGINAL);
        assertTrue(file.setLastModified(1700000000000L));
        Models.MediaItem m = new Models.MediaItem();
        m.name = name;
        m.path = file.getAbsolutePath();
        m.uri = Uri.fromFile(file).toString();
        m.video = name.endsWith(".mp4");
        m.mime = m.video ? "video/mp4" : name.endsWith(".jpg") ? "image/jpeg" : "image/png";
        m.volume = "primary";
        m.relativePath = "source/";
        m.size = file.length();
        m.dateModified = file.lastModified();
        return db.getMedia(db.upsertMedia(m));
    }

    @Test public void croppedCopyUsesItsActualPngFormatAndCurrentAnnotations()throws Exception {
        Models.MediaItem original=media("source.jpg");
        String proof=new FileOperations(context).sourceSnapshot(original).toString();
        db.setRating(original.id,5);
        db.setFavorite(original.id,true);
        db.addTagToMedia(original.id,"原有标签","MANUAL",1);
        android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(8,12,android.graphics.Bitmap.Config.ARGB_8888);
        try{
            Models.MediaItem copy=EditorActivity.saveCopy(context,original,FileJobs.epoch(context),proof,bitmap,
                    new TaskUi.Progress(null,null));
            Models.MediaItem indexed=db.getMedia(copy.id);
            assertNotEquals(original.id,copy.id);
            assertTrue(indexed.name.endsWith(".png"));
            assertEquals("image/png",indexed.mime);
            assertEquals(8,indexed.width);
            assertEquals(12,indexed.height);
            assertEquals(new File(indexed.path).length(),indexed.size);
            assertTrue(indexed.size>0);
            assertEquals(5,indexed.rating);
            assertTrue(indexed.favorite);
            assertEquals("原有标签",db.getTagsForMedia(indexed.id).get(0).name);
            assertArrayEquals(ORIGINAL,Files.readAllBytes(new File(original.path).toPath()));
        }finally{bitmap.recycle();}
    }

    @Test public void croppedCopyDoesNotPublishWhenThePreviewSourceChangesOrSavingIsCancelled()throws Exception {
        Models.MediaItem original=media("unchanged.jpg");
        String proof=new FileOperations(context).sourceSnapshot(original).toString();
        long epoch=FileJobs.epoch(context);
        android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(2,2,android.graphics.Bitmap.Config.ARGB_8888);
        try{
            TaskUi.Progress stopped=new TaskUi.Progress(null,null);
            stopped.cancelled=true;
            Exception canceled=assertThrows(Exception.class,()->EditorActivity.saveCopy(context,original,epoch,proof,bitmap,stopped));
            assertTrue(canceled.getMessage().contains("已取消"));
            Files.write(new File(original.path).toPath(),REPLACEMENT);
            assertThrows(IOException.class,()->EditorActivity.saveCopy(context,original,epoch,proof,bitmap,new TaskUi.Progress(null,null)));
            assertEquals(1,source.list().length);
            assertEquals(1,new LibraryQuery().count(db));
            assertArrayEquals(REPLACEMENT,Files.readAllBytes(new File(original.path).toPath()));
        }finally{bitmap.recycle();}
    }

    private StorageAccess.Ref target() { return new StorageAccess.Ref(null, destination); }
    private File target(Models.MediaItem media) { return new File(destination, media.name); }

    private class LocalMoves extends FileOperations {
        int mediaReads;
        LocalMoves() { super(FileTransfer99Test.this.context); }
        @Override boolean nativeMovesAvailable() { return true; }
        @Override LocalFileMove.Outcome moveLocalOutcome(File from, File to) throws IOException {
            try {
                Files.move(from.toPath(), to.toPath());
                return LocalFileMove.Outcome.MOVED;
            }
            catch (FileAlreadyExistsException conflict) { throw new TargetConflict(to.getName()); }
        }
        @Override InputStream input(StorageAccess.Ref ref) throws Exception {
            if (ref.file.getName().endsWith(".png") || ref.file.getName().endsWith(".mp4")) mediaReads++;
            return super.input(ref);
        }
    }

    private class FuseMoves extends LocalMoves {
        int nativeAttempts;
        int fallbackAttempts;
        LocalFileMove.Outcome fallbackOutcome = LocalFileMove.Outcome.MOVED;
        boolean createConflict;

        @Override boolean nativeMovesAvailable() { return false; }

        @Override LocalFileMove.Outcome moveLocalOutcome(File from, File to) throws IOException {
            if (!from.getName().endsWith(".probe")) {
                nativeAttempts++;
                if (createConflict) Files.write(to.toPath(), REPLACEMENT);
            }
            return LocalFileMove.Outcome.UNSUPPORTED_NO_REPLACE;
        }

        @Override LocalFileMove.Outcome moveVacant(File from, File to) throws IOException {
            fallbackAttempts++;
            if (fallbackOutcome != LocalFileMove.Outcome.MOVED) return fallbackOutcome;
            return super.moveVacant(from, to);
        }

        @Override org.json.JSONObject fileState(StorageAccess.Ref ref) throws Exception {
            org.json.JSONObject state = super.fileState(ref);
            String path = ref.file.getPath();
            state.put("owner", path).put("identity", path);
            return state;
        }
    }

    @Test public void fuseMoveAndBatchRenameRefreshProofWithoutReadingMedia() throws Exception {
        FuseMoves files = new FuseMoves();
        files.setBulk(true);
        for (String name : new String[]{"image.png", "movie.mp4", "second.png"}) {
            Models.MediaItem item = media(name);
            Models.MediaItem moved = files.transfer(item, target(), name, true, false, null);
            assertEquals(item.id, moved.id);
            assertFalse(new File(item.path).exists());
            assertTrue(new File(moved.path).isFile());

            String renamed = "renamed-" + name;
            long id;
            synchronized (SidecarManager.LOCK) {
                id = files.transferLocked(moved, target(), renamed, true, 0, "RENAME", null);
            }
            Models.MediaItem current = db.getMedia(id);
            assertEquals(item.id, id);
            assertEquals(renamed, current.name);
            assertEquals(item.dateModified, current.dateModified);
            assertFalse(new File(moved.path).exists());
            assertArrayEquals(ORIGINAL, Files.readAllBytes(new File(current.path).toPath()));
        }
        assertEquals(6, files.fallbackAttempts);
        assertEquals(0, files.mediaReads);
        assertEquals(0, files.recover(null));
    }

    @Test public void fuseRollbackAndCommitRecoveryUseRefreshedOwner() throws Exception {
        for (String boundary : new String[]{"XMP_CREATED", "COMMITTED"}) {
            Models.MediaItem item = media(boundary + ".mp4");
            db.addTagToMedia(item.id, "测试标签", "MANUAL", 1);
            assertTrue(new SidecarManager(context, db).exportById(item.id));
            File sidecar = new File(source, boundary + ".xmp");
            byte[] expectedXmp = Files.readAllBytes(sidecar.toPath());
            FuseMoves files = new FuseMoves();
            files.checkpoint = (point, id) -> { if (boundary.equals(point)) throw new SimulatedDeath(); };
            assertThrows(SimulatedDeath.class,
                    () -> files.transfer(item, target(), item.name, true, false, null));

            FuseMoves recovered = new FuseMoves();
            assertEquals(1, recovered.recoverFor(item.id, null));
            boolean committed = "COMMITTED".equals(boundary);
            assertEquals(committed, target(item).exists());
            assertEquals(!committed, new File(item.path).exists());
            assertEquals(!committed, sidecar.exists());
            File restoredXmp = new File(committed ? destination : source, sidecar.getName());
            assertArrayEquals(expectedXmp, Files.readAllBytes(restoredXmp.toPath()));
            assertArrayEquals(ORIGINAL, Files.readAllBytes(new File(db.getMedia(item.id).path).toPath()));
            assertEquals(committed ? 0 : 1, recovered.fallbackAttempts);
            assertEquals(0, files.mediaReads + recovered.mediaReads);
        }
    }

    @Test public void fuseChecksLiveConflictBeforeRename() throws Exception {
        Models.MediaItem item = media("fuse-conflict.mp4");
        FuseMoves files = new FuseMoves();
        files.createConflict = true;
        assertThrows(FileOperations.TargetConflict.class,
                () -> files.transfer(item, target(), item.name, true, false, null));
        assertEquals(1, files.fallbackAttempts);
        assertEquals(0, files.mediaReads);
        assertArrayEquals(ORIGINAL, Files.readAllBytes(new File(item.path).toPath()));
        assertArrayEquals(REPLACEMENT, Files.readAllBytes(target(item).toPath()));
        assertEquals(0, files.recover(null));
    }

    @Test public void fuseCrossDeviceOnlyProbesRouteOnceAndVerifiesCopies() throws Exception {
        FuseMoves files = new FuseMoves();
        files.fallbackOutcome = LocalFileMove.Outcome.CROSS_DEVICE;
        files.setBulk(true);
        for (String name : new String[]{"cross-fuse.mp4", "another.png"}) {
            Models.MediaItem item = media(name);
            files.transfer(item, target(), name, true, false, null);
            assertArrayEquals(ORIGINAL, Files.readAllBytes(target(item).toPath()));
            assertFalse(new File(item.path).exists());
        }
        assertEquals(1, files.nativeAttempts);
        assertEquals(1, files.fallbackAttempts);
        assertTrue(files.mediaReads >= 4);
        assertEquals(0, files.recover(null));
    }

    @Test public void nativeMoveKeepsIdAndMtimeWithoutReadingImageBytes() throws Exception {
        Models.MediaItem item = media("图片.png");
        db.setRating(item.id, 4);
        LocalMoves files = new LocalMoves();
        Models.MediaItem moved = files.transfer(item, target(), item.name, true, false, null);
        assertEquals(0, files.mediaReads);
        assertEquals(item.id, moved.id);
        assertEquals(4, moved.rating);
        assertEquals(item.dateModified, target(item).lastModified());
        assertFalse(new File(item.path).exists());
    }

    @Test public void newSourceAndSidecarAreVisibleWhenDirectoryStampDoesNotAdvance() throws Exception {
        LocalMoves files = new LocalMoves();
        Models.MediaItem first = media("first.png");
        files.transfer(first, target(), first.name, true, false, null);
        var stamp = Files.getLastModifiedTime(source.toPath());

        Models.MediaItem next = media("next.png");
        File xmp = new File(source, "next.xmp");
        byte[] expected = "<x:xmpmeta xmlns:x='adobe:ns:meta/'/>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(xmp.toPath(), expected);
        Files.setLastModifiedTime(source.toPath(), stamp);
        assertEquals(stamp, Files.getLastModifiedTime(source.toPath()));

        files.transfer(next, target(), next.name, true, false, null);
        assertArrayEquals(ORIGINAL, Files.readAllBytes(target(next).toPath()));
        assertArrayEquals(expected, Files.readAllBytes(new File(destination, "next.xmp").toPath()));
        assertFalse(new File(next.path).exists());
        assertFalse(xmp.exists());
    }

    @Test public void trashReusesCrossVolumeAndPublicationProbesAcrossPrivateBuckets()throws Exception{
        int[] attempts=new int[2];
        LocalMoves files=new LocalMoves(){
            @Override LocalFileMove.Outcome moveLocalOutcome(File from,File to)throws IOException{
                if(from.getParentFile().equals(source)){attempts[0]++;return LocalFileMove.Outcome.CROSS_DEVICE;}
                if(to.getName().endsWith(".probe"))attempts[1]++;
                return super.moveLocalOutcome(from,to);
            }
        };
        for(int i=0;i<4;i++){
            Models.MediaItem item=media("trash-route-"+i+".png");
            files.trash(item,null);
            assertArrayEquals(ORIGINAL,Files.readAllBytes(new File(db.getMedia(item.id).path).toPath()));
            assertFalse(new File(item.path).exists());
        }
        assertArrayEquals(new int[]{1,1},attempts);
    }

    @Test public void movePreflightChecksPendingJournalsAndHiddenWritesBeforeTouchingSource() throws Exception {
        Models.MediaItem item=media("blocked.png");
        LocalMoves files=new LocalMoves();
        var sql=db.getWritableDatabase();
        for(String state:new String[]{"STAGING","COMMITTED","PURGING"}){
            sql.execSQL("INSERT INTO file_journal(media_id,operation,status) VALUES(?,?,?)",
                    new Object[]{item.id,state.equals("PURGING")?"PURGE":"MOVE",state});
            assertThrows(IOException.class,()->files.transfer(item,target(),item.name,true,false,null));
            assertFalse(target(item).exists());
            sql.delete("file_journal","media_id=?",new String[]{""+item.id});
        }
        sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,hidden_path,"
                +"hidden_sidecar_path,volume_key,hidden_at,state,image_key) VALUES(?,'','','','','','','',0,0,'')",
                new Object[]{item.id});
        assertThrows(IOException.class,()->files.transfer(item,target(),item.name,true,false,null));
        assertFalse(target(item).exists());
        assertArrayEquals(ORIGINAL,Files.readAllBytes(new File(item.path).toPath()));
        assertEquals(0,FileOperations.recoverableCount(context));
    }

    @Test public void sameNameMoveDoesNotRewriteUnchangedIndexes() throws Exception {
        Models.MediaItem item=media("stable.png");
        db.getWritableDatabase().execSQL("CREATE TRIGGER guard_moved_columns BEFORE UPDATE OF "
                +"deleted,offline,name,extension,sort_name,size,date_modified ON media "
                +"BEGIN SELECT RAISE(ABORT,'unexpected rewrite'); END");
        try {
            Models.MediaItem moved=new LocalMoves().transfer(item,target(),item.name,true,false,null);
            assertEquals(target(item).getAbsolutePath(),moved.path);
            assertEquals(Uri.fromFile(target(item)).toString(),moved.uri);
            assertEquals(item.size,moved.size);
            assertEquals(item.dateModified,moved.dateModified);
        } finally {
            db.getWritableDatabase().execSQL("DROP TRIGGER guard_moved_columns");
        }
    }

    @Test public void sameNameMoveRollsBackWhenSourceRevisionChangesBeforePublish() throws Exception {
        Models.MediaItem item=media("revision.png");
        LocalMoves files=new LocalMoves();
        files.checkpoint=(point,job)->{
            if("PAIR_VERIFIED".equals(point)) db.getWritableDatabase().execSQL(
                    "UPDATE media SET offline=1 WHERE id=?",new Object[]{item.id});
        };
        assertThrows(IOException.class,()->files.transfer(item,target(),item.name,true,false,null));
        assertTrue(db.getMedia(item.id).offline);
        assertFalse(target(item).exists());
        assertArrayEquals(ORIGINAL,Files.readAllBytes(new File(item.path).toPath()));
        assertEquals(0,FileOperations.recoverableCount(context));
    }

    @Test public void nativeMoveRecoveryBeforeAndAfterCommit() throws Exception {
        for (String boundary : new String[]{"IMAGE_COPIED", "PAIR_VERIFIED", "COMMITTED"}) {
            Models.MediaItem item = media(boundary + ".png");
            LocalMoves files = new LocalMoves();
            files.checkpoint = (point, id) -> { if (boundary.equals(point)) throw new SimulatedDeath(); };
            try { files.transfer(item, target(), item.name, true, false, null); fail(); }
            catch (SimulatedDeath expected) { }
            assertTrue(new TransferVisibility(db).hides("COMMITTED".equals(boundary) ? item.path : target(item).getPath()));
            assertEquals(1, new LocalMoves().recoverFor(item.id, null));
            boolean committed = "COMMITTED".equals(boundary);
            assertEquals(committed, target(item).isFile());
            assertEquals(!committed, new File(item.path).isFile());
            assertArrayEquals(ORIGINAL, Files.readAllBytes(new File(db.getMedia(item.id).path).toPath()));
        }
    }

    @Test public void nativeMoveNeverOverwritesFileCreatedAfterPreflight() throws Exception {
        Models.MediaItem item = media("race.png");
        LocalMoves files = new LocalMoves() {
            @Override LocalFileMove.Outcome moveLocalOutcome(File from, File to) throws IOException {
                if (from.equals(new File(item.path))) Files.write(to.toPath(), REPLACEMENT);
                return super.moveLocalOutcome(from, to);
            }
        };
        try { files.transfer(item, target(), item.name, true, false, null); fail(); }
        catch (FileOperations.TargetConflict expected) { }
        assertArrayEquals(REPLACEMENT, Files.readAllBytes(target(item).toPath()));
        assertArrayEquals(ORIGINAL, Files.readAllBytes(new File(item.path).toPath()));
        assertEquals(0, files.recover(null));
    }

    @Test public void copyFailureRemovesOnlyTheOwnedPartialTargetAndAllowsRetry() throws Exception {
        Models.MediaItem item = media("partial.png");
        FileOperations files = new FileOperations(context) {
            @Override LocalFileMove.Outcome moveLocalOutcome(File from, File to) {
                return LocalFileMove.Outcome.CROSS_DEVICE;
            }
            @Override OutputStream output(StorageAccess.Ref ref) throws Exception {
                return new FilterOutputStream(super.output(ref)) {
                    @Override public void write(byte[] bytes, int offset, int count) throws IOException {
                        out.write(bytes, offset, 2);
                        throw new IOException("injected write failure");
                    }
                };
            }
        };
        try { files.transfer(item, target(), item.name, true, false, null); fail(); }
        catch (IOException expected) { assertEquals(0, expected.getSuppressed().length); }
        assertFalse(target(item).exists());
        assertArrayEquals(ORIGINAL, Files.readAllBytes(new File(item.path).toPath()));
        new FileOperations(context).transfer(item, target(), item.name, true, false, null);
        assertTrue(target(item).isFile());
    }

    @Test public void interruptedDirectCopyCanProveAndRemoveItsPartialBytes() throws Exception {
        Models.MediaItem item = media("interrupted.png");
        FileOperations files = new FileOperations(context) {
            @Override LocalFileMove.Outcome moveLocalOutcome(File from, File to) {
                return LocalFileMove.Outcome.CROSS_DEVICE;
            }
            @Override OutputStream output(StorageAccess.Ref ref) throws Exception {
                return new FilterOutputStream(super.output(ref)) {
                    @Override public void write(byte[] bytes, int offset, int count) throws IOException {
                        out.write(bytes, offset, 2);
                        throw new SimulatedDeath();
                    }
                };
            }
        };
        try { files.transfer(item, target(), item.name, true, false, null); fail(); }
        catch (SimulatedDeath expected) { }
        assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(target(item).toPath()));
        assertEquals(1, new FileOperations(context).recoverFor(item.id, null));
        assertFalse(target(item).exists());
        assertArrayEquals(ORIGINAL, Files.readAllBytes(new File(item.path).toPath()));
    }

    @Test public void supportedStorageStagesCopyUnderHiddenNameUntilVerified() throws Exception {
        Models.MediaItem item = media("staged.png");
        LocalMoves files = new LocalMoves();
        files.checkpoint = (point, id) -> {
            if ("IMAGE_CREATED".equals(point)) {
                assertFalse(target(item).exists());
                assertEquals(1, destination.list((dir, name) -> name.endsWith(".part")).length);
            }
        };
        files.transfer(item, target(), item.name, false, false, null);
        assertArrayEquals(ORIGINAL, Files.readAllBytes(target(item).toPath()));
        assertEquals(1, destination.list().length);
        assertTrue(new File(item.path).isFile());
    }

    @Test public void canonicalSidecarSurvivesMovingAFileWhenItsPeerIsUnindexed() throws Exception {
        Models.MediaItem item = media("shared.jpg");
        Files.write(new File(source, "shared.png").toPath(), REPLACEMENT);
        File xmp = new File(source, "shared.xmp");
        byte[] xml = XmpCodec.write(null, Collections.singletonList("共享"), 3, false);
        Files.write(xmp.toPath(), xml);
        new FileOperations(context).transfer(item, target(), item.name, true, false, null);
        assertArrayEquals(xml, Files.readAllBytes(xmp.toPath()));
        assertArrayEquals(xml, Files.readAllBytes(new File(destination, xmp.getName()).toPath()));
    }

    @Test public void dualSidecarNamesConflictEvenWhenThereIsAnIndexedSibling() throws Exception {
        Models.MediaItem item = media("dual.jpg");
        media("dual.png");
        Files.write(new File(source, "dual.xmp").toPath(), ORIGINAL);
        Files.write(new File(source, "dual.jpg.xmp").toPath(), REPLACEMENT);
        try { new FileOperations(context).transfer(item, target(), item.name, true, false, null); fail(); }
        catch (SidecarManager.Conflict expected) { }
        assertTrue(new File(item.path).isFile());
        assertFalse(target(item).exists());
    }

    @Test public void queuedMovePreservesReplacementFileAndDoesNotCarryItsPredecessorsRating() throws Exception {
        Models.MediaItem item = media("queued.png");
        db.setRating(item.id, 4);
        try (FileJobs jobs = new FileJobs(context)) {
            String task = jobs.create("MOVE", Collections.singletonList(item.id), target());
            File external = new File(source, "replacement");
            Files.write(external.toPath(), REPLACEMENT);
            Files.move(external.toPath(), new File(item.path).toPath(), StandardCopyOption.REPLACE_EXISTING);
            jobs.run(task, text -> {});
            assertEquals("FAILED", jobs.items(task).get(0).status);
        }
        assertArrayEquals(REPLACEMENT, Files.readAllBytes(new File(item.path).toPath()));
        assertFalse(target(item).exists());
    }

    @Test public void cancelledQueuedTaskRequiresExplicitRestart() throws Exception {
        Models.MediaItem item = media("paused.png");
        try (FileJobs jobs = new FileJobs(context)) {
            String task = jobs.create("MOVE", Collections.singletonList(item.id), target());
            jobs.prepareStart(task);
            jobs.cancel(task);
            jobs.runQueued(task, text -> fail(), false);
            assertEquals("PAUSED", jobs.summary(task).status);
            assertTrue(new File(item.path).isFile());
            jobs.run(task, text -> {});
            assertEquals("COMPLETE", jobs.summary(task).status);
        }
    }

    @Test public void externalDeletionIsVisibleBeforeSavingAndKeepsPendingEdit() throws Exception {
        Models.MediaItem item = media("missing.png");
        File xmp = new File(source, "missing.xmp");
        Files.write(xmp.toPath(), XmpCodec.write(null, Collections.singletonList("初始"), 3, false));
        assertTrue(new SidecarManager(context, db).importSidecar(item, true));
        db.setRating(item.id, 4);
        assertTrue(xmp.delete());
        SidecarManager scanner = new SidecarManager(context, db, true);
        scanner.prepareScanBatch(Collections.singletonList(item));
        assertEquals(SidecarManager.ScanImport.CONFLICT, scanner.importForScan(item, true));
        assertEquals(4, db.getMedia(item.id).rating);
        assertFalse(xmp.exists());
    }

    @Test public void localBatchReusesBothDirectoryIndexes() throws Exception {
        Models.MediaItem[] batch = new Models.MediaItem[30];
        for (int i = 0; i < batch.length; i++) batch[i] = media("batch-" + i + ".png");
        LocalMoves files = new LocalMoves();
        for (Models.MediaItem item : batch) files.transfer(item, target(), item.name, true, false, null);
        assertEquals(2, files.directories.enumerations);
        assertEquals(0, files.mediaReads);
    }

    @Test public void bulkCopySkipsDestinationReReadWhileCrossVolumeMoveStillVerifiesCopy() throws Exception {
        Models.MediaItem copyItem = media("bulk-copy.png");
        db.addTagToMedia(copyItem.id, "复制保留标签", "MANUAL", 1);
        LocalMoves copyFiles = new LocalMoves();
        copyFiles.setBulk(true);
        Models.MediaItem copied = copyFiles.transfer(copyItem, target(), copyItem.name, false, false, null);
        assertEquals("Bulk COPY should read source once and skip full destination SHA-256 re-read",
                1, copyFiles.mediaReads);
        assertArrayEquals(ORIGINAL, Files.readAllBytes(target(copyItem).toPath()));
        assertTrue(new File(copyItem.path).isFile());
        assertEquals("复制保留标签", db.getTagsForMedia(copied.id).get(0).name);
        assertEquals(0, destination.list((dir, name) -> name.endsWith(".part")).length);
        assertEquals(0, FileOperations.recoverableCount(context));

        // Cross-volume MOVE (durableDeleteSource == true) MUST still run full verifyCopy() even when bulk == true
        Models.MediaItem moveItem = media("cross-vol-move.png");
        LocalMoves crossVolMove = new LocalMoves() {
            @Override LocalFileMove.Outcome moveLocalOutcome(File from, File to) throws IOException {
                if (from.getParentFile().equals(source)) return LocalFileMove.Outcome.CROSS_DEVICE;
                return super.moveLocalOutcome(from, to);
            }
        };
        crossVolMove.setBulk(true);
        crossVolMove.transfer(moveItem, target(), moveItem.name, true, false, null);
        assertTrue("Cross-volume MOVE must still verify copied destination via full read (reads=" + crossVolMove.mediaReads + ")",
                crossVolMove.mediaReads >= 2);
        assertArrayEquals(ORIGINAL, Files.readAllBytes(target(moveItem).toPath()));
        assertFalse(new File(moveItem.path).exists());
        assertEquals(0, FileOperations.recoverableCount(context));
    }

    @Test public void trashPrepopulatesEmptyBucketWithoutDirectoryListing() throws Exception {
        Models.MediaItem[] batch = new Models.MediaItem[5];
        for (int i = 0; i < batch.length; i++) batch[i] = media("trash-empty-" + i + ".png");
        LocalMoves files = new LocalMoves();
        for (Models.MediaItem item : batch) {
            files.trash(item, null);
            assertFalse(new File(item.path).exists());
            assertTrue(new File(db.getMedia(item.id).path).isFile());
        }
        assertEquals("Only source directory should be enumerated; freshly created empty trash buckets skip listFiles()",
                1, files.directories.enumerations);
        assertEquals(0, files.mediaReads);
    }

    @Test public void renamePlanExecuteEnablesBulkAndCompletesLargeRename() throws Exception {
        java.util.List<Long> ids = new java.util.ArrayList<>();
        for (int i = 0; i < FileJobs.BULK_THRESHOLD + 4; i++) {
            ids.add(media("orig-" + i + ".png").id);
        }
        com.animeshelf.app.rename.RenameSpec spec = new com.animeshelf.app.rename.RenameSpec();
        spec.pattern = "renamed_{n}";
        spec.start = 1;
        spec.digits = 3;
        com.animeshelf.app.rename.RenamePlan plan = com.animeshelf.app.rename.RenamePlan.preview(context, ids, spec);
        String summary = plan.execute(context, new TaskUi.Progress(null, null));
        assertTrue(summary.contains("已重命名 " + ids.size()));
        assertEquals(0, FileOperations.recoverableCount(context));
        for (int i = 0; i < ids.size(); i++) {
            Models.MediaItem updated = db.getMedia(ids.get(i));
            assertEquals(String.format(java.util.Locale.ROOT, "renamed_%03d.png", i + 1), updated.name);
            assertArrayEquals(ORIGINAL, Files.readAllBytes(new File(updated.path).toPath()));
        }
    }

    private static final class SimulatedDeath extends Error { }
}
