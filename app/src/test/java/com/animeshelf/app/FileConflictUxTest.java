package com.animeshelf.app;

import android.content.Context;
import android.net.Uri;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class FileConflictUxTest {
    private static final byte[] BYTES_A = {1, 2, 3, 4, 5, 6};
    private static final byte[] BYTES_B = {9, 8, 7, 6, 5, 4, 3};

    private Context context;
    private AppDatabase db;
    private FileJobs jobs;
    private File sourceDir;
    private File targetDir;

    @Before
    public void setUp() throws Exception {
        context = RuntimeEnvironment.getApplication();
        resetSingleton(AppDatabase.class, "INSTANCE");
        resetSingleton(FileJobs.class, "instance");
        context.deleteDatabase("anime_shelf.db");
        context.deleteDatabase("file_tasks.db");
        db = AppDatabase.get(context);
        jobs = FileJobs.get(context);

        File root = new File(context.getFilesDir(), "conflict-ux-" + UUID.randomUUID());
        sourceDir = new File(root, "src");
        targetDir = new File(root, "dst");
        assertTrue(sourceDir.mkdirs());
        assertTrue(targetDir.mkdirs());
    }

    private static void resetSingleton(Class<?> cls, String fieldName) throws Exception {
        Field f = cls.getDeclaredField(fieldName);
        f.setAccessible(true);
        f.set(null, null);
    }

    private Models.MediaItem insertMedia(File dir, String rel, String name, byte[] bytes) throws Exception {
        File file = new File(dir, name);
        Files.write(file.toPath(), bytes);
        assertTrue(file.setLastModified(1700000000000L));
        Models.MediaItem m = new Models.MediaItem();
        m.name = name;
        m.path = file.getAbsolutePath();
        m.uri = Uri.fromFile(file).toString();
        m.mime = name.endsWith(".jpg") ? "image/jpeg" : "image/png";
        m.volume = LibrarySchema.volumeForPath(m.path);
        m.relativePath = StoragePaths.relativeDirectory(m.volume, dir);
        m.size = file.length();
        m.dateModified = file.lastModified();
        return db.getMedia(db.upsertMedia(m));
    }

    @Test
    public void sameDirectoryMoveAndIdenticalCopyAreMarkedSkippedAndNotRetried() throws Exception {
        Models.MediaItem item = insertMedia(sourceDir, "src/", "same.jpg", BYTES_A);
        StorageAccess.Ref srcRef = new StorageAccess.Ref(null, sourceDir);

        String moveTask = jobs.create("MOVE", Collections.singletonList(item.id), srcRef);
        jobs.run(moveTask, s -> {});
        FileJobs.Summary moveSum = jobs.summary(moveTask);
        assertNotNull(moveSum);
        assertEquals("COMPLETE", moveSum.status);
        assertEquals(1, moveSum.skipped);
        assertEquals(0, moveSum.failed);
        assertEquals("已在目标目录，无需移动 · 全部跳过 1 项", FileJobService.resultMessage(jobs, moveSum, null));

        // Re-running must keep SKIPPED terminal state untouched.
        jobs.run(moveTask, s -> {});
        FileJobs.Summary afterRetry = jobs.summary(moveTask);
        assertNotNull(afterRetry);
        assertEquals(1, afterRetry.skipped);
        assertEquals(0, afterRetry.done);

        // Identical-content copy to targetDir -> SKIPPED
        insertMedia(targetDir, "dst/", "same.jpg", BYTES_A);
        StorageAccess.Ref dstRef = new StorageAccess.Ref(null, targetDir);
        String copyTask = jobs.create("COPY", Collections.singletonList(item.id), dstRef);
        jobs.run(copyTask, s -> {});
        FileJobs.Summary copySum = jobs.summary(copyTask);
        assertNotNull(copySum);
        assertEquals("COMPLETE", copySum.status);
        assertEquals(1, copySum.skipped);
        assertEquals(0, copySum.failed);
        assertEquals("目标已有相同文件，无需复制 · 全部跳过 1 项", FileJobService.resultMessage(jobs, copySum, null));
        List<FileJobs.Item> skippedItems = jobs.itemsByFilter(copyTask, "skipped", 0, 10);
        assertEquals(1, skippedItems.size());
        assertEquals("SKIPPED", skippedItems.get(0).status);
    }

    private void failedTask(String id, int count) {
        var sql = jobs.getWritableDatabase();
        sql.execSQL("INSERT INTO tasks(id,operation,status,epoch,created,updated) VALUES(?,'MOVE','PARTIAL',?,1,1)",
                new Object[]{id, FileJobs.epoch(context)});
        sql.execSQL("WITH RECURSIVE s(i) AS(SELECT 1 UNION ALL SELECT i+1 FROM s WHERE i<?) "
                + "INSERT INTO items(id,task_id,position,media_id,status,error) "
                + "SELECT ?||i,?,i-1,i,'FAILED','目标已有同名文件' FROM s", new Object[]{count,id,id});
    }

    @Test public void upgradingVersionFivePreservesAndClassifiesExistingTaskItems() {
        try(var legacy=android.database.sqlite.SQLiteDatabase.create(null)){
            legacy.execSQL("CREATE TABLE items(id TEXT PRIMARY KEY,task_id TEXT,position INTEGER,"
                    +"status TEXT,error TEXT NOT NULL DEFAULT '')");
            legacy.execSQL("INSERT INTO items VALUES ('a','x',0,'FAILED','目标已有同名文件'),"
                    +"('b','x',1,'FAILED','没有读取权限'),('c','x',2,'PENDING',''),('d','x',3,'DONE','')");
            legacy.beginTransaction();
            try{
                jobs.onUpgrade(legacy,5,6);
                legacy.setTransactionSuccessful();
            }finally{legacy.endTransaction();}
            try(var rows=legacy.rawQuery("SELECT id,status,error,other_failure FROM items ORDER BY position",null)){
                assertEquals(4,rows.getCount());
                assertTrue(rows.moveToFirst());assertEquals("a",rows.getString(0));assertEquals(0,rows.getInt(3));
                assertTrue(rows.moveToNext());assertEquals("b",rows.getString(0));assertEquals(1,rows.getInt(3));
                assertEquals("没有读取权限",rows.getString(2));
                assertTrue(rows.moveToNext());assertEquals("PENDING",rows.getString(1));assertEquals(0,rows.getInt(3));
                assertTrue(rows.moveToNext());assertEquals("DONE",rows.getString(1));
            }
            String other="SELECT count(*) FROM items INDEXED BY other_failures"
                    +" WHERE task_id='x' AND status='FAILED' AND other_failure=1";
            assertEquals(1,android.database.DatabaseUtils.longForQuery(legacy,other,null));
            legacy.execSQL("UPDATE items SET error='目标位置已有其他图片' WHERE id='b'");
            assertEquals(0,android.database.DatabaseUtils.longForQuery(legacy,other,null));
            legacy.execSQL("UPDATE items SET status='FAILED',error='磁盘空间不足' WHERE id='c'");
            assertEquals(1,android.database.DatabaseUtils.longForQuery(legacy,other,null));
        }
    }

    @Test public void resultNotificationsDistinguishSkippedFailedMixedAndCompleted() {
        org.robolectric.Shadows.shadowOf(RuntimeEnvironment.getApplication())
                .grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        failedTask("notice",2);
        assertNotice("移动失败（0/2）");
        jobs.itemState("notice1","DONE","");
        assertNotice("移动部分完成（1/2）");
        jobs.itemState("notice2","DONE","");
        jobs.state("notice","COMPLETE");
        assertNotice("移动成功（2/2）");
        jobs.itemState("notice1","SKIPPED","已在目标目录");
        assertNotice("移动 · 完成 1 / 2 · 已跳过 1");
        jobs.itemState("notice2","SKIPPED","已在目标目录");
        assertNotice("已在目标目录，无需移动 · 全部跳过 2 项");
        jobs.itemState("notice2","SKIPPED","用户选择跳过");
        assertNotice("移动 · 全部跳过 2 项");
    }

    private void assertNotice(String expected) {
        FileJobService.resultNotice(context,"notice","notice",null);
        var manager=context.getSystemService(android.app.NotificationManager.class);
        var entries=Arrays.stream(manager.getActiveNotifications())
                .filter(entry->"notice".equals(entry.getTag())).collect(java.util.stream.Collectors.toList());
        assertEquals(1,entries.size());
        var note=entries.get(0).getNotification();
        assertEquals(expected,note.extras.getCharSequence(android.app.Notification.EXTRA_TEXT));
        assertNotNull(note.contentIntent);
    }

    @Test public void pausedItemsAreNotFailuresAndOnlyNamingConflictsCanBeSkipped()throws Exception{
        failedTask("pause",100);
        var sql=jobs.getWritableDatabase();
        sql.execSQL("UPDATE items SET status=CASE WHEN position<35 THEN 'DONE' ELSE 'PENDING' END,error=''");
        jobs.state("pause","PAUSED");
        assertEquals(0,jobs.itemsByFilter("pause","failed",0,200).size());
        assertEquals(65,jobs.itemsByFilter("pause","pending",0,200).size());
        failedTask("mixed",7);
        jobs.itemState("mixed1","FAILED","没有读取权限");
        jobs.itemState("mixed7","FAILED","空间不足");
        assertEquals(5,TransferConflictResolver.skipConflicts(context,"mixed",null).skipped);
        assertEquals(2,jobs.summary("mixed").failed);
        assertEquals("PARTIAL",jobs.summary("mixed").status);
    }

    @Test public void hiddenHistoryHasNoPreviewPathNameOrDetailsAndCopyMustReconfirm()throws Exception{
        var m=insertMedia(sourceDir,"src/","private.jpg",BYTES_A);
        var dir=new StorageAccess.Ref(null,targetDir);
        String key=jobs.create("COPY",List.of(m.id),dir);
        var before=jobs.itemsByFilter(key,"all",0,1).get(0);
        assertNotNull(before.preview);
        db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{m.id});
        var page=jobs.itemsByFilter(key,"all",0,1).get(0);
        assertTrue(page.redacted);
        assertNull(page.preview);
        assertNull(page.uri);
        assertNull(page.sourcePath);
        assertNull(page.sourceProof);
        assertEquals("",page.error);
        assertFalse(page.name.contains("private"));
        assertFalse(FileTaskMedia.visible(db,m.id));
        assertEquals(java.util.Set.of(m.id),FileTaskMedia.hidden(db,List.of(m.id)));
        assertThrows(java.io.IOException.class,()->jobs.createCopy(List.of(m.id),dir,java.util.Set.of()));
        assertEquals(1,jobs.countLogs(false));
    }
    @Test public void retryUsesOnlyTheSelectedAttempts(){
        failedTask("two",500);
        List<String> log=new java.util.ArrayList<>();
        try{jobs.runQueued("two",log::add,false,java.util.Set.of("two498","two500"));}
        catch(Exception e){throw new AssertionError(e);}
        assertEquals(List.of("1 / 2","2 / 2"),log);
        assertEquals(500,jobs.summary("two").failed);
    }
    @Test public void numberedRetryOfMixedFailuresLeavesUnrelatedFailuresAndPendingUntouched()throws Exception{
        failedTask("mixed",4);
        jobs.itemState("mixed2","FAILED","没有读取权限");
        jobs.itemState("mixed3","PENDING","");
        List<String> log=new java.util.ArrayList<>();
        jobs.run("mixed",log::add,true);
        assertEquals(List.of("1 / 2","2 / 2"),log);
        assertEquals("没有读取权限",jobs.itemById("mixed","mixed2").error);
        assertEquals("PENDING",jobs.itemById("mixed","mixed3").status);
    }
    @Test public void oldTaskHistoryCannotAttachToReusedIds(){
        failedTask("old",1);
        assertEquals(1,jobs.countLogs(false));
        FileJobs.invalidateLibrary(context);
        assertTrue(jobs.list().isEmpty());
        assertEquals(0,jobs.countLogs(false));
        assertEquals(0,jobs.queryBannerState().fileConflictTaskCount);
        assertTrue(jobs.itemsByFilter("old","all",0,200).isEmpty());
        assertTrue(jobs.deleteTask("old"));
    }

    @Test public void associationFailureRemainsUnfinishedWithoutRetryingMoves(){
        failedTask("post",1);
        jobs.itemState("post1","DONE","");
        jobs.getWritableDatabase().execSQL("UPDATE tasks SET post_action='invalid',status='COMPLETE' WHERE id='post'");
        jobs.finishConverge("post");
        assertEquals(1,jobs.countLogs(true));
        assertTrue(jobs.summary("post").postPending);
        assertEquals("PARTIAL",jobs.summary("post").status);
        assertEquals("DONE",jobs.items("post").get(0).status);
    }

    @Test public void indexedPagesKeepPriorityAndOnlySubmittedFailuresCanBeSkipped() throws Exception {
        failedTask("x", 1001);
        failedTask("y", 1);
        assertTrue(jobs.onlyConflicts(jobs.summary("x")));
        jobs.itemState("x1001", "FAILED", "没有读取权限");
        assertFalse(jobs.onlyConflicts(jobs.summary("x")));
        jobs.itemState("x1001", "FAILED", "目标位置已有其他图片");
        assertTrue(jobs.onlyConflicts(jobs.summary("x")));
        jobs.itemState("x1", "PENDING", "");
        jobs.itemState("x2", "RUNNING", "");
        jobs.itemState("x3", "SKIPPED", "用户选择跳过");
        jobs.itemState("x4", "DONE", "");
        assertFalse(jobs.onlyConflicts(jobs.summary("x")));
        assertEquals(List.of("x1001","x2","x1","x3","x4"), jobs.itemsByFilter("x","all",996,10)
                .stream().map(row -> row.id).collect(java.util.stream.Collectors.toList()));
        assertEquals(1, jobs.itemsByFilter("x","failed",996,10).size());
        assertEquals(2, jobs.itemsByFilter("x","pending",0,10).size());
        List<String> ids = new java.util.ArrayList<>(List.of("x2","x3","x4","x5","y1","unknown"));
        for (int i=5;i<=905;i++) ids.add("x"+i);
        List<String> failed = new java.util.ArrayList<>();
        jobs.eachFailed("x", ids, item -> failed.add(item.id));
        assertEquals(901, failed.size());
        assertEquals(901, new java.util.HashSet<>(failed).size());
        assertFalse(failed.contains("y1"));
        assertFalse(failed.contains("x4"));
        jobs.eachFailed("x", List.of(), item -> fail("empty preview"));
        assertEquals(901, TransferConflictResolver.skipConflicts(context, "x", ids).skipped);
        var remaining = jobs.summary("x");
        assertEquals(96, remaining.failed);
        assertEquals(902, remaining.skipped);
        assertEquals(1, remaining.done);
        assertEquals("PARTIAL", remaining.status);
        assertEquals("移动 · 完成 1 / 1001 · 已跳过 902 · 失败 96", FileJobService.resultMessage(jobs, remaining, null));
        assertEquals(1,jobs.summary("y").failed);
        assertEquals(0,TransferConflictResolver.skipConflicts(context,"x",ids).skipped);
        jobs.itemState("x1","FAILED","重名");
        jobs.itemState("x2","FAILED","目标共享");
        assertTrue(jobs.onlyConflicts(jobs.summary("x")));
        assertEquals(98,TransferConflictResolver.skipConflicts(context,"x",null).skipped);
        var completed = jobs.summary("x");
        assertEquals("COMPLETE",completed.status);
        assertEquals("移动 · 完成 1 / 1001 · 已跳过 1000", FileJobService.resultMessage(jobs, completed, null));
        assertEquals(1000,jobs.itemsByFilter("x","skipped",0,1100).size());
    }

    @Test public void wholePreviewReadsFailuresInBoundedPagesAndAnEmptyListApprovesNothing() {
        failedTask("a", 1001);
        java.util.Set<String> seen = new java.util.HashSet<>();
        jobs.eachFailed("a", null, item -> assertTrue(seen.add(item.id)));
        assertEquals(1001, seen.size());
        var empty = TransferConflictResolver.previewSafeOverwrite(context, "a", List.of());
        assertEquals(0,empty.overwriteable);
        assertEquals(0,empty.protectedCount);
        var selected = TransferConflictResolver.previewSafeOverwrite(context, "a", List.of("a890"));
        assertEquals(0,selected.overwriteable);
        assertEquals(1,selected.protectedCount);
        assertEquals(1001,jobs.summary("a").failed);
    }

    @Test
    public void sameStemDifferentExtensionMoveSilentlyMergesSharedXmpAndSyncsBothMedia() throws Exception {
        Models.MediaItem incomingPng = insertMedia(sourceDir, "src/", "hero.png", BYTES_A);
        db.addTagToMedia(incomingPng.id, "图A", "MANUAL", 1);
        db.addTagToMedia(incomingPng.id, "共有", "MANUAL", 1);
        db.setRating(incomingPng.id, 5);
        db.setFavorite(incomingPng.id, false);
        assertTrue(new SidecarManager(context, db).exportById(incomingPng.id));

        Models.MediaItem existingJpg = insertMedia(targetDir, "dst/", "hero.jpg", BYTES_B);
        String existingXmpText = "<?xpacket begin=\"\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n"
                + "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">\n"
                + "  <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n"
                + "    <rdf:Description rdf:about=\"\"\n"
                + "        xmlns:dc=\"http://purl.org/dc/elements/1.1/\"\n"
                + "        xmlns:xmp=\"http://ns.adobe.com/xap/1.0/\"\n"
                + "        xmlns:fstop=\"http://www.fstopapp.com/xmp/\"\n"
                + "        xmlns:crs=\"http://ns.adobe.com/camera-raw-settings/1.0/\"\n"
                + "        xmp:Rating=\"3\" fstop:favorite=\"1\" crs:Exposure2012=\"+0.30\">\n"
                + "      <dc:subject><rdf:Bag><rdf:li>图B</rdf:li><rdf:li>共有</rdf:li></rdf:Bag></dc:subject>\n"
                + "    </rdf:Description>\n"
                + "  </rdf:RDF>\n"
                + "</x:xmpmeta>\n"
                + "<?xpacket end=\"w\"?>";
        File dstXmp = new File(targetDir, "hero.xmp");
        Files.write(dstXmp.toPath(), existingXmpText.getBytes(StandardCharsets.UTF_8));
        db.addTagToMedia(existingJpg.id, "图B", "MANUAL", 1);
        db.addTagToMedia(existingJpg.id, "共有", "MANUAL", 1);
        db.setRating(existingJpg.id, 3);
        db.setFavorite(existingJpg.id, true);
        db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='SAVED' WHERE media_id=?", new Object[]{existingJpg.id});

        String taskId = jobs.create("MOVE", Collections.singletonList(incomingPng.id),
                new StorageAccess.Ref(null, targetDir));
        jobs.run(taskId, s -> {});

        FileJobs.Summary sum = jobs.summary(taskId);
        assertNotNull(sum);
        assertEquals("Must succeed silently without conflict", "COMPLETE", sum.status);
        assertEquals(1, sum.done);
        assertEquals(0, sum.failed);

        // Verify merged disk XMP has union tags, favorite=true, rating=5, and third-party crs field.
        byte[] mergedBytes = Files.readAllBytes(dstXmp.toPath());
        assertTrue(new String(mergedBytes, StandardCharsets.UTF_8).contains("+0.30"));
        XmpCodec.Data diskData = XmpCodec.read(mergedBytes);
        assertEquals(3, diskData.tags.size());
        assertTrue(diskData.tags.containsAll(Arrays.asList("图A", "图B", "共有")));
        assertEquals(Integer.valueOf(5), diskData.rating);
        assertEquals(Boolean.TRUE, diskData.favorite);

        // Verify both incomingPng and existingJpg in DB were synced to merged metadata & SAVED!
        Models.MediaItem movedPng = db.getMedia(incomingPng.id);
        Models.MediaItem syncedJpg = db.getMedia(existingJpg.id);
        assertEquals(5, movedPng.rating);
        assertTrue(movedPng.favorite);
        assertEquals(3, db.getTagsForMedia(movedPng.id).size());
        assertEquals(5, syncedJpg.rating);
        assertTrue(syncedJpg.favorite);
        assertEquals(3, db.getTagsForMedia(syncedJpg.id).size());

        // Source XMP should have been cleaned up since no other same-stem media remained in sourceDir.
        assertFalse(new File(sourceDir, "hero.xmp").exists());
    }

    @Test
    public void restoreConflictSupportsNumberingRetry() throws Exception {
        Models.MediaItem original = insertMedia(sourceDir, "src/", "dup.jpg", BYTES_A);
        new FileOperations(context).trash(original, new TaskUi.Progress(null, null));

        // Put a different file at the original path to force restore conflict.
        insertMedia(sourceDir, "src/", "dup.jpg", BYTES_B);

        String restoreTask = jobs.create("RESTORE", Collections.singletonList(original.id), null);
        jobs.run(restoreTask, s -> {});
        FileJobs.Summary first = jobs.summary(restoreTask);
        assertNotNull(first);
        assertEquals("PARTIAL", first.status);
        assertEquals(1, first.failed);

        // Re-run with numberConflicts=true!
        jobs.run(restoreTask, s -> {}, true);
        FileJobs.Summary second = jobs.summary(restoreTask);
        assertNotNull(second);
        assertEquals("COMPLETE", second.status);
        assertEquals(1, second.done);
        assertEquals(0, second.failed);

        Models.MediaItem restored = db.getMedia(original.id);
        assertNotNull(restored);
        assertEquals(0, deletedFlag(original.id));
        assertEquals("dup (1).jpg", restored.name);
        assertTrue(new File(sourceDir, "dup (1).jpg").exists());
        assertArrayEquals(BYTES_A, Files.readAllBytes(new File(sourceDir, "dup (1).jpg").toPath()));
    }

    @Test public void approvalNeverExpandsWhenAnotherConflictIsIndexed() throws Exception {
        var one=insertMedia(sourceDir,"src/","first.jpg",BYTES_A);
        var two=insertMedia(sourceDir,"src/","second.jpg",BYTES_A);
        var prior=insertMedia(targetDir,"dst/","first.jpg",BYTES_B);
        File other=new File(targetDir,"second.jpg");
        Files.write(other.toPath(),BYTES_B);
        String task=jobs.create("MOVE",List.of(one.id,two.id),new StorageAccess.Ref(null,targetDir));
        jobs.run(task,s->{});
        var approved=TransferConflictResolver.previewSafeOverwrite(context,task,null);
        assertEquals(1,approved.overwriteable);assertEquals(1,approved.protectedCount);
        var late=insertMedia(targetDir,"dst/","second.jpg",BYTES_B);
        var out=TransferConflictResolver.safeOverwrite(context,task,approved,null);
        assertEquals(1,out.resolved);assertEquals(1,deletedFlag(prior.id));assertEquals(0,deletedFlag(late.id));
        assertArrayEquals(BYTES_B,Files.readAllBytes(other.toPath()));assertTrue(new File(two.path).isFile());
    }

    @Test public void changedFileOrSidecarRequiresAnotherConfirmation() throws Exception {
        for(boolean sidecar:new boolean[]{false,true}){
            String name="conditional-"+sidecar+".jpg";
            var incoming=insertMedia(sourceDir,"src/",name,BYTES_A);
            var target=insertMedia(targetDir,"dst/",name,BYTES_B);
            String task=jobs.create("MOVE",List.of(incoming.id),new StorageAccess.Ref(null,targetDir));
            jobs.run(task,s->{});
            var approved=TransferConflictResolver.previewSafeOverwrite(context,task,null);
            assertEquals(1,approved.overwriteable);
            File file=new File(target.path);
            byte[] replacement=BYTES_B.clone();replacement[0]++;
            if(sidecar)Files.write(new File(targetDir,SidecarManager.canonicalName(target)).toPath(),
                    XmpCodec.write(null,List.of("后来新增"),3,false));
            else{
                var time=Files.getLastModifiedTime(file.toPath());
                Files.write(file.toPath(),replacement);Files.setLastModifiedTime(file.toPath(),time);
            }
            var out=TransferConflictResolver.safeOverwrite(context,task,approved,null);
            assertEquals(0,out.resolved);assertEquals(1,out.failed);
            assertEquals(0,deletedFlag(target.id));assertTrue(new File(incoming.path).isFile());
            assertArrayEquals(sidecar?BYTES_B:replacement,Files.readAllBytes(file.toPath()));
            assertEquals(0,TransferConflictResolver.previewSafeOverwrite(context,task,List.of()).overwriteable);
        }
    }

    @Test
    public void safeOverwriteTrashesCatalogedTargetAndProtectsUncatalogedFiles() throws Exception {
        // Case 1: Cataloged target -> moved to trash, incoming item committed.
        Models.MediaItem incoming = insertMedia(sourceDir, "src/", "cover.jpg", BYTES_A);
        Models.MediaItem existing = insertMedia(targetDir, "dst/", "cover.jpg", BYTES_B);
        StorageAccess.Ref dstRef = new StorageAccess.Ref(null, targetDir);

        String taskId = jobs.create("MOVE", Collections.singletonList(incoming.id), dstRef);
        jobs.run(taskId, s -> {});
        assertEquals("PARTIAL", jobs.summary(taskId).status);

        TransferConflictResolver.Outcome outcome = TransferConflictResolver.safeOverwrite(
                context, taskId, TransferConflictResolver.previewSafeOverwrite(context, taskId, null), new TaskUi.Progress(null, null));
        assertEquals(1, outcome.resolved);
        assertEquals(0, outcome.failed);
        assertEquals("COMPLETE", jobs.summary(taskId).status);

        // Old target is safely in trash (deleted=1), new file is at targetDir/cover.jpg!
        assertEquals("Replaced target must be in recycle bin", 1, deletedFlag(existing.id));
        assertArrayEquals(BYTES_A, Files.readAllBytes(new File(targetDir, "cover.jpg").toPath()));

        // Case 2: Uncataloged external file -> protected, not deleted; then skipConflicts finishes task.
        Models.MediaItem incoming2 = insertMedia(sourceDir, "src/", "external.jpg", BYTES_A);
        File uncataloged = new File(targetDir, "external.jpg");
        Files.write(uncataloged.toPath(), BYTES_B);

        String task2 = jobs.create("MOVE", Collections.singletonList(incoming2.id), dstRef);
        jobs.run(task2, s -> {});
        assertEquals("PARTIAL", jobs.summary(task2).status);

        TransferConflictResolver.Outcome protectedOutcome = TransferConflictResolver.safeOverwrite(
                context, task2, TransferConflictResolver.previewSafeOverwrite(context, task2, null), new TaskUi.Progress(null, null));
        assertEquals(0, protectedOutcome.resolved);
        assertEquals(1, protectedOutcome.failed);
        assertArrayEquals("Uncataloged external file must not be deleted", BYTES_B, Files.readAllBytes(uncataloged.toPath()));
        List<FileJobs.Item> protectedFailed = jobs.items(task2, true, 0, 10);
        assertEquals(1, protectedFailed.size());
        assertTrue("Protected conflict error must retain conflict marker keyword",
                TransferConflictResolver.isConflictItem(protectedFailed.get(0)));

        TransferConflictResolver.OverwritePreview previewProtected =
                TransferConflictResolver.previewSafeOverwrite(context, task2, null);
        assertEquals(0, previewProtected.overwriteable);
        assertEquals(1, previewProtected.protectedCount);

        TransferConflictResolver.Outcome skipOutcome = TransferConflictResolver.skipConflicts(context, task2, null);
        assertEquals(1, skipOutcome.skipped);
        assertEquals("COMPLETE", jobs.summary(task2).status);
    }

    @Test
    public void batchSafeOverwrite_multipleFiles_allSucceed() throws Exception {
        Models.MediaItem src1 = insertMedia(sourceDir, "src/", "dup1.jpg", BYTES_A);
        Models.MediaItem src2 = insertMedia(sourceDir, "src/", "dup2.jpg", BYTES_A);
        Models.MediaItem src3 = insertMedia(sourceDir, "src/", "dup3.jpg", BYTES_A);
        Models.MediaItem dst1 = insertMedia(targetDir, "dst/", "dup1.jpg", BYTES_B);
        Models.MediaItem dst2 = insertMedia(targetDir, "dst/", "dup2.jpg", BYTES_B);
        Models.MediaItem dst3 = insertMedia(targetDir, "dst/", "dup3.jpg", BYTES_B);
        StorageAccess.Ref dstRef = new StorageAccess.Ref(null, targetDir);

        String taskId = jobs.create("MOVE", Arrays.asList(src1.id, src2.id, src3.id), dstRef);
        jobs.run(taskId, s -> {});
        assertEquals("PARTIAL", jobs.summary(taskId).status);
        assertEquals(3, jobs.summary(taskId).failed);

        TransferConflictResolver.OverwritePreview preview =
                TransferConflictResolver.previewSafeOverwrite(context, taskId, null);
        assertEquals(3, preview.overwriteable);
        assertEquals(0, preview.protectedCount);

        TransferConflictResolver.Outcome outcome = TransferConflictResolver.safeOverwrite(
                context, taskId, preview, new TaskUi.Progress(null, null));
        assertEquals(3, outcome.resolved);
        assertEquals(0, outcome.failed);
        assertEquals("COMPLETE", jobs.summary(taskId).status);

        assertEquals(1, deletedFlag(dst1.id));
        assertEquals(1, deletedFlag(dst2.id));
        assertEquals(1, deletedFlag(dst3.id));
        assertArrayEquals(BYTES_A, Files.readAllBytes(new File(targetDir, "dup1.jpg").toPath()));
        assertArrayEquals(BYTES_A, Files.readAllBytes(new File(targetDir, "dup2.jpg").toPath()));
        assertArrayEquals(BYTES_A, Files.readAllBytes(new File(targetDir, "dup3.jpg").toPath()));
    }

    @Test
    public void doubleFailureDirectsUserToTrashAndCannotBeSkippedAsNamingConflict()throws Exception{
        var src=insertMedia(sourceDir,"src/","rollback.jpg",BYTES_A);
        var dst=insertMedia(targetDir,"dst/","rollback.jpg",BYTES_B);
        String key=jobs.create("MOVE",List.of(src.id),new StorageAccess.Ref(null,targetDir));
        jobs.run(key,s->{});
        FileOperations files=new FileOperations(context){
            @Override public void restore(Models.MediaItem ignored,TaskUi.Progress p)throws Exception{
                throw new java.io.IOException("restore failed");
            }
        };
        files.checkpoint=(point,job)->{
            if(!files.taskItem.isEmpty()&&"PAIR_VERIFIED".equals(point))throw new java.io.IOException("commit failed");
        };
        var result=TransferConflictResolver.safeOverwrite(context,key,
                TransferConflictResolver.previewSafeOverwrite(context,key,null),new TaskUi.Progress(null,null),files);
        assertTrue(result.recoveryRequired());
        assertEquals(1,deletedFlag(dst.id));
        assertEquals(1,result.failed);
        assertFalse(jobs.onlyConflicts(jobs.summary(key)));
        assertTrue(jobs.items(key).get(0).error.contains("回收站"));
        assertArrayEquals(BYTES_A,Files.readAllBytes(new File(src.path).toPath()));
    }
    @Test
    public void safeOverwrite_commitFailure_restoresTrashedTarget() throws Exception {
        Models.MediaItem incoming = insertMedia(sourceDir, "src/", "rollback.jpg", BYTES_A);
        Models.MediaItem existing = insertMedia(targetDir, "dst/", "rollback.jpg", BYTES_B);
        StorageAccess.Ref dstRef = new StorageAccess.Ref(null, targetDir);

        String taskId = jobs.create("MOVE", Collections.singletonList(incoming.id), dstRef);
        jobs.run(taskId, s -> {});
        assertEquals("PARTIAL", jobs.summary(taskId).status);

        FileOperations failingFiles = new FileOperations(context);
        failingFiles.checkpoint = (point, jobId) -> {
            if (!failingFiles.taskItem.isEmpty() && "PAIR_VERIFIED".equals(point)) {
                throw new java.io.IOException("simulated step-2 commit failure");
            }
        };

        TransferConflictResolver.Outcome outcome = TransferConflictResolver.safeOverwrite(
                context, taskId, TransferConflictResolver.previewSafeOverwrite(context, taskId, null), new TaskUi.Progress(null, null), failingFiles);
        assertEquals(0, outcome.resolved);
        assertEquals(1, outcome.failed);

        // Old target must have been restored back to its original live location!
        assertEquals("Restored old target must be live (deleted=0)", 0, deletedFlag(existing.id));
        File restoredFile = new File(targetDir, "rollback.jpg");
        assertTrue(restoredFile.isFile());
        assertArrayEquals(BYTES_B, Files.readAllBytes(restoredFile.toPath()));
        assertTrue("Source file must remain intact on failed move", new File(sourceDir, "rollback.jpg").isFile());
    }

    @Test
    public void copyToSameDirectory_doesNotSilentlySkip() throws Exception {
        Models.MediaItem item = insertMedia(sourceDir, "src/", "selfcopy.jpg", BYTES_A);
        db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='SAVED' WHERE media_id=?", new Object[]{item.id});
        StorageAccess.Ref srcRef = new StorageAccess.Ref(null, sourceDir);

        String taskId = jobs.create("COPY", Collections.singletonList(item.id), srcRef);
        jobs.run(taskId, s -> {});
        FileJobs.Summary first = jobs.summary(taskId);
        assertNotNull(first);
        assertEquals("Same-directory copy must trigger conflict instead of silent skip", "PARTIAL", first.status);
        assertEquals(1, first.failed);
        assertEquals(0, first.skipped);

        jobs.run(taskId, s -> {}, true);
        FileJobs.Summary second = jobs.summary(taskId);
        assertNotNull(second);
        assertEquals("COMPLETE", second.status);
        assertEquals(1, second.done);
        assertEquals(0, second.failed);
        assertTrue(new File(sourceDir, "selfcopy (1).jpg").isFile());
        assertArrayEquals(BYTES_A, Files.readAllBytes(new File(sourceDir, "selfcopy (1).jpg").toPath()));
    }

    @Test
    public void safeOverwrite_caseInsensitiveMatch_findsCatalogedTarget() throws Exception {
        Models.MediaItem incoming = insertMedia(sourceDir, "src/", "CASEFILE.JPG", BYTES_A);
        Models.MediaItem existing = insertMedia(targetDir, "dst/", "casefile.jpg", BYTES_B);
        StorageAccess.Ref dstRef = new StorageAccess.Ref(null, targetDir);

        String taskId = jobs.create("MOVE", Collections.singletonList(incoming.id), dstRef);
        jobs.run(taskId, s -> {});
        assertEquals("PARTIAL", jobs.summary(taskId).status);

        TransferConflictResolver.OverwritePreview preview =
                TransferConflictResolver.previewSafeOverwrite(context, taskId, null);
        assertEquals(1, preview.overwriteable);
        assertEquals(0, preview.protectedCount);

        TransferConflictResolver.Outcome outcome = TransferConflictResolver.safeOverwrite(
                context, taskId, preview, new TaskUi.Progress(null, null));
        assertEquals(1, outcome.resolved);
        assertEquals(0, outcome.failed);
        assertEquals("COMPLETE", jobs.summary(taskId).status);
        assertEquals("Case-insensitively matched cataloged target must be trashed", 1, deletedFlag(existing.id));
    }

    @Test
    public void numberedRetryFailure_doesNotCorruptTargetName() throws Exception {
        Models.MediaItem incoming = insertMedia(sourceDir, "src/", "keepname.jpg", BYTES_A);
        insertMedia(targetDir, "dst/", "keepname.jpg", BYTES_B);
        StorageAccess.Ref dstRef = new StorageAccess.Ref(null, targetDir);

        String taskId = jobs.create("COPY", Collections.singletonList(incoming.id), dstRef);
        jobs.run(taskId, s -> {});
        assertEquals("PARTIAL", jobs.summary(taskId).status);
        FileJobs.Item failedItem = jobs.items(taskId, true, 0, 10).get(0);
        assertEquals("keepname.jpg", failedItem.target);

        FileOperations files = new FileOperations(context);
        files.checkpoint = (point, jobId) -> {
            if ("PAIR_VERIFIED".equals(point)) {
                throw new java.io.IOException("simulated numbered write failure");
            }
        };
        java.lang.reflect.Method transferItem = FileJobs.class.getDeclaredMethod(
                "transferItem", FileOperations.class, Models.MediaItem.class, FileJobs.Item.class,
                String.class, boolean.class, TaskUi.Progress.class);
        transferItem.setAccessible(true);
        try {
            transferItem.invoke(jobs, files, db.getMedia(incoming.id), failedItem, "COPY", true, new TaskUi.Progress(null, null));
            fail("Expected simulated failure during numbered retry");
        } catch (java.lang.reflect.InvocationTargetException expected) {
            assertTrue(expected.getCause() instanceof java.io.IOException);
        }

        FileJobs.Item afterFailure = jobs.items(taskId, true, 0, 10).get(0);
        assertEquals("Failed numbered retry must NOT overwrite items.target_name", "keepname.jpg", afterFailure.target);

        // If the file commit succeeded but the receipt was lost, use the journal's
        // actual destination instead of attempting a second copy.
        jobs.run(taskId, ignored -> {}, true);
        assertEquals("COMPLETE", jobs.summary(taskId).status);
        FileJobs.Item copied = jobs.items(taskId).get(0);
        assertEquals("keepname (1).jpg", copied.target);
        jobs.getWritableDatabase().execSQL("UPDATE items SET target_name=?,status='RUNNING' WHERE id=?",
                new Object[]{"keepname.jpg", copied.id});
        jobs.state(taskId, "PARTIAL");
        jobs.run(taskId, ignored -> {}, true);
        assertEquals("keepname (1).jpg", jobs.items(taskId).get(0).target);
        assertFalse(new File(targetDir, "keepname (2).jpg").exists());
    }

    private static final class PowerLoss extends Error {}

    @Test public void sharedTargetGuardsDraftsWithAndWithoutSourceSidecar() throws Exception {
        for (boolean move : new boolean[]{true,false}) for (boolean hasXmp : new boolean[]{false,true}) {
            String stem="draft"+move+hasXmp;
            var source=insertMedia(sourceDir,"src/",stem+".png",BYTES_A);
            var peer=insertMedia(targetDir,"dst/",stem+".jpg",BYTES_B);
            var sidecars=new SidecarManager(context,db);
            db.addTagToMedia(source.id,"incoming","MANUAL",1);
            if(hasXmp)assertTrue(sidecars.exportById(source.id));
            db.setRating(peer.id,3);
            assertTrue(sidecars.exportById(peer.id));
            var target=new File(targetDir,stem+".xmp").toPath();
            byte[] before=Files.readAllBytes(target);
            db.setRating(peer.id,5);
            db.setFavorite(peer.id,true);
            db.addTagToMedia(peer.id,"角色A","MANUAL",1);
            int revision=sidecars.job(peer.id).revision;
            assertThrows(FileOperations.TargetConflict.class,()->new FileOperations(context).transfer(
                    db.getMedia(source.id),new StorageAccess.Ref(null,targetDir),source.name,move,false,null));
            assertArrayEquals(before,Files.readAllBytes(target));
            assertEquals("PENDING",sidecars.job(peer.id).status);
            assertEquals(revision,sidecars.job(peer.id).revision);
            assertEquals(5,db.getMedia(peer.id).rating);
            assertTrue(db.getMedia(peer.id).favorite);
            assertEquals("角色A",db.getTagsForMedia(peer.id).get(0).name);
            assertTrue(new File(source.path).isFile());
            assertFalse(new File(targetDir,source.name).exists());
        }
    }

    @Test public void firstSharedSidecarCannotOverrideAnUnpublishedSibling()throws Exception{
        var source=insertMedia(sourceDir,"src/","new.png",BYTES_A);
        var peer=insertMedia(targetDir,"dst/","new.jpg",BYTES_B);
        db.setRating(source.id,2);
        assertTrue(new SidecarManager(context,db).exportById(source.id));
        var files=new FileOperations(context);
        files.checkpoint=(point,job)->{if("PAIR_VERIFIED".equals(point))db.setFavorite(peer.id,true);};
        for(int attempt=0;attempt<2;attempt++){
            assertThrows(FileOperations.TargetConflict.class,()->files.transfer(
                    db.getMedia(source.id),new StorageAccess.Ref(null,targetDir),source.name,true,false,null));
            assertFalse(new File(targetDir,"new.xmp").exists());
            assertTrue(new File(sourceDir,"new.xmp").isFile());
            assertTrue(db.getMedia(peer.id).favorite);
        }
    }
    @Test public void sharedTargetChangedAtCommitRetainsTheNewDraft() throws Exception {
        var source=insertMedia(sourceDir,"src/","changed.png",BYTES_A);
        var peer=insertMedia(targetDir,"dst/","changed.jpg",BYTES_B);
        db.setRating(source.id,2);
        db.setRating(peer.id,1);
        assertTrue(new SidecarManager(context,db).exportById(peer.id));
        var target=new File(targetDir,"changed.xmp").toPath();
        byte[] before=Files.readAllBytes(target);
        var files=new FileOperations(context);
        files.checkpoint=(point,job)->{if("PAIR_VERIFIED".equals(point))db.setRating(peer.id,5);};
        assertThrows(FileOperations.TargetConflict.class,()->files.transfer(
                db.getMedia(source.id),new StorageAccess.Ref(null,targetDir),source.name,true,false,null));
        assertArrayEquals(before,Files.readAllBytes(target));
        assertEquals(5,db.getMedia(peer.id).rating);
        assertEquals("PENDING",new SidecarManager(context,db).job(peer.id).status);
        assertTrue(new File(source.path).exists());
    }

    @Test public void malformedOrphanCannotBeTreatedAsEmptyAndNumberingStillWorks() throws Exception {
        for(boolean move:new boolean[]{true,false})for(boolean annotated:new boolean[]{true,false})
        for(boolean sibling:new boolean[]{true,false}){
            String stem="orphan"+move+annotated+sibling;
            var source=insertMedia(sourceDir,"src/",stem+".png",BYTES_A);
            if(sibling)insertMedia(targetDir,"dst/",stem+".jpg",BYTES_B);
            if(annotated)db.setRating(source.id,4);
            var target=new File(targetDir,stem+".xmp").toPath();
            Files.write(target,BYTES_B);
            var files=new FileOperations(context);
            var dir=new StorageAccess.Ref(null,targetDir);
            assertThrows(FileOperations.TargetConflict.class,()->files.transfer(db.getMedia(source.id),dir,source.name,move,false,null));
            assertArrayEquals(BYTES_B,Files.readAllBytes(target));
            assertTrue(new File(source.path).exists());
            var retried=files.transfer(db.getMedia(source.id),dir,stem+" (1).png",move,false,null);
            assertEquals(annotated?4:0,db.getMedia(retried.id).rating);
            assertArrayEquals(BYTES_B,Files.readAllBytes(target));
        }
    }

    @Test public void sharedTransferRetainsJournalAcrossDeathUntilGalleryCommit() throws Exception {
        for(String boundary:List.of("BEFORE_SHARED_WRITE","XMP_CREATED","COMMITTED"))
        for(boolean move:new boolean[]{true,false}){
            String stem=boundary+move;
            var source=insertMedia(sourceDir,"src/",stem+".png",BYTES_A);
            var peer=insertMedia(targetDir,"dst/",stem+".jpg",BYTES_B);
            db.setRating(source.id,4);
            db.setRating(peer.id,2);
            assertTrue(new SidecarManager(context,db).exportById(peer.id));
            var target=new File(targetDir,stem+".xmp").toPath();
            byte[] before=Files.readAllBytes(target);
            var files=new FileOperations(context);
            files.checkpoint=(point,job)->{if(boundary.equals(point))throw new PowerLoss();};
            var dir=new StorageAccess.Ref(null,targetDir);
            assertThrows(PowerLoss.class,()->files.transfer(db.getMedia(source.id),dir,source.name,move,false,null));
            assertTrue(new StorageAccess(context).hasPendingWrite(dir,stem+".xmp"));
            new StorageAccess(context).recover();
            for(int round=0;round<2;round++){
                new FileOperations(context).recover(null);
                boolean commit="COMMITTED".equals(boundary);
                if(!commit)assertArrayEquals(before,Files.readAllBytes(target));
                assertEquals(commit?4:2,XmpCodec.read(Files.readAllBytes(target)).rating.intValue());
                assertEquals(commit?4:2,db.getMedia(peer.id).rating);
                assertEquals(commit,new File(targetDir,source.name).exists());
                assertEquals(!commit||!move,new File(source.path).exists());
                assertFalse(new StorageAccess(context).hasPendingWrite(dir,stem+".xmp"));
            }
        }
    }

    @Test public void interruptedSharedTransferKeepsUnfamiliarExternalFileAndEvidence() throws Exception {
        var source=insertMedia(sourceDir,"src/","keep.png",BYTES_A);
        var peer=insertMedia(targetDir,"dst/","keep.jpg",BYTES_B);
        db.setRating(source.id,4);
        db.setRating(peer.id,2);
        assertTrue(new SidecarManager(context,db).exportById(peer.id));
        var dir=new StorageAccess.Ref(null,targetDir);
        var files=new FileOperations(context);
        files.checkpoint=(point,job)->{if("PAIR_VERIFIED".equals(point))throw new PowerLoss();};
        assertThrows(PowerLoss.class,()->files.transfer(db.getMedia(source.id),dir,source.name,true,false,null));
        var target=new File(targetDir,"keep.xmp").toPath();
        byte[] external=XmpCodec.write(null,List.of("third party"),1,true);
        Files.write(target,external);
        for(int i=0;i<2;i++){
            assertThrows(java.io.IOException.class,()->new FileOperations(context).recover(null));
            assertArrayEquals(external,Files.readAllBytes(target));
            assertTrue(new StorageAccess(context).hasPendingWrite(dir,"keep.xmp"));
            assertEquals(2,db.getMedia(peer.id).rating);
        }
    }

    @Test
    public void sharedXmpMerge_rollbackRestoresOriginalXmp() throws Exception {
        Models.MediaItem incomingPng = insertMedia(sourceDir, "src/", "shared.png", BYTES_A);
        db.addTagToMedia(incomingPng.id, "新标签", "MANUAL", 1);
        db.setRating(incomingPng.id, 5);
        assertTrue(new SidecarManager(context, db).exportById(incomingPng.id));

        Models.MediaItem existingJpg = insertMedia(targetDir, "dst/", "shared.jpg", BYTES_B);
        db.addTagToMedia(existingJpg.id, "旧标签", "MANUAL", 1);
        db.setRating(existingJpg.id, 2);
        assertTrue(new SidecarManager(context, db).exportById(existingJpg.id));

        File dstXmp = new File(targetDir, "shared.xmp");
        byte[] originalXmpBytes = Files.readAllBytes(dstXmp.toPath());

        FileOperations files = new FileOperations(context);
        files.checkpoint = (point, jobId) -> {
            if ("PAIR_VERIFIED".equals(point)) {
                throw new java.io.IOException("simulated failure after shared XMP merge");
            }
        };

        StorageAccess.Ref dstRef = new StorageAccess.Ref(null, targetDir);
        try {
            files.transfer(db.getMedia(incomingPng.id), dstRef, "shared.png", true, false, new TaskUi.Progress(null, null));
            fail("Expected simulated checkpoint failure");
        } catch (java.io.IOException expected) {
            assertEquals("simulated failure after shared XMP merge", expected.getMessage());
        }

        byte[] afterRollbackBytes = Files.readAllBytes(dstXmp.toPath());
        assertArrayEquals("Rollback must restore target shared XMP bytes to pre-merge content",
                originalXmpBytes, afterRollbackBytes);
        assertFalse("Rolled-back destination image must be removed", new File(targetDir, "shared.png").exists());
    }

    @Test
    public void fileJobsUiHidesOverflowMenuInDetailAndUsesCompactConflictPills() throws Exception {
        Models.MediaItem incoming = insertMedia(sourceDir, "src/", "ui_conflict.jpg", BYTES_A);
        insertMedia(targetDir, "dst/", "ui_conflict.jpg", BYTES_B);
        StorageAccess.Ref dstRef = new StorageAccess.Ref(null, targetDir);

        String taskId = jobs.create("MOVE", Collections.singletonList(incoming.id), dstRef);
        jobs.run(taskId, s -> {});

        try (var host = org.robolectric.Robolectric.buildActivity(FileJobsActivity.class).setup()) {
            FileJobsActivity a = host.get();
            SettingsLayoutTest.settle();
            assertEquals(android.view.View.VISIBLE, a.moreMenu.getVisibility());
            assertNotNull("Home must include bottom-pin spacer", a.body.findViewWithTag("bottom_pin_spacer"));
            assertNotNull("Home must use scope capsule chips", a.body.findViewWithTag("file_scope_all"));

            // Verify home overflow menu has both clear and help items.
            assertTrue(a.moreMenu.performClick());
            android.widget.PopupMenu menu = org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertEquals("删除所有完成任务记录", menu.getMenu().getItem(0).getTitle());
            assertEquals("说明", menu.getMenu().getItem(1).getTitle());
            menu.dismiss();

            // Open detail: overflow menu hidden, conflict pills present, blind "继续未完成项目" hidden!
            a.selected = taskId;
            a.render();
            SettingsLayoutTest.settle();
            assertEquals("Detail view must hide home overflow menu", android.view.View.GONE, a.moreMenu.getVisibility());
            assertNotNull(a.body.findViewWithTag("btn_batch_number_retry"));
            assertNotNull(a.body.findViewWithTag("btn_batch_skip_conflicts"));
            assertNotNull(a.body.findViewWithTag("btn_batch_safe_overwrite"));
            assertNull("Must hide blind retry row when all remaining items are conflicts",
                    SettingsLayoutTest.text(a.body, "继续未完成项目"));
            assertNull("Must not repeat verbose advice line on every row",
                    SettingsLayoutTest.text(a.body, "查看文件位置和处理建议"));
        }
    }

    @Test
    public void metadataStatusRemovesDuplicateControlsAndIncludesHelpMenu() throws Exception {
        try (var host = org.robolectric.Robolectric.buildActivity(MetadataStatusActivity.class).setup()) {
            MetadataStatusActivity a = host.get();
            SettingsLayoutTest.settle();
            android.view.View decor = a.getWindow().getDecorView();
            assertNull("Duplicate cleanEmptyBtn must be removed from body/heading", decor.findViewWithTag("btn_clean_empty_xmp"));
            assertNull("Duplicate 任务操作 button must be removed", SettingsLayoutTest.text(decor, "任务操作"));
            assertNotNull("Must include bottom-pin spacer", a.body.findViewWithTag("bottom_pin_spacer"));

            android.widget.PopupMenu menu = a.menu();
            assertNull("Duplicate 保存全部未保存改动 must be removed from overflow menu", menu.getMenu().findItem(0));
            assertEquals("清理空 XMP", menu.getMenu().findItem(20).getTitle());
            assertEquals("说明", menu.getMenu().findItem(30).getTitle());
            menu.dismiss();
        }
    }

    private int deletedFlag(long mediaId) {
        try (android.database.Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT deleted FROM media WHERE id=?", new String[]{String.valueOf(mediaId)})) {
            return c.moveToFirst() ? c.getInt(0) : -1;
        }
    }
}
