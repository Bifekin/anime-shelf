package com.animeshelf.app;

import android.content.Context;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MediaMetadataMergerTest {
    private Context context;
    private AppDatabase db;
    private SQLiteDatabase sql;
    private FileJobs jobs;
    private File root;
    private Models.MediaItem keep, copy;
    private long epoch;

    @Before public void setup() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.IMAGE_SEARCH);
        new ActivitySmokeTest().setup();
        context = RuntimeEnvironment.getApplication();
        db = AppDatabase.get(context);
        sql = db.getWritableDatabase();
        jobs = FileJobs.get(context);
        epoch = FileJobs.epoch(context);
        root = new File(context.getFilesDir(), UUID.randomUUID().toString());
        sql.execSQL("INSERT INTO similar_image_state VALUES(1,'scan',4)");
        keep = image("first", 1, 0);
        copy = image("second", 1, keep.id);
    }

    private Models.MediaItem image(String folder, int contents, long leader) throws Exception {
        return image(folder, "same.jpg", contents, leader);
    }

    private Models.MediaItem image(String folder, String name, int contents, long leader) throws Exception {
        File dir = new File(root, folder);
        assertTrue(dir.isDirectory() || dir.mkdirs());
        File file = new File(dir, name);
        byte[] bytes = {1, 2, 3, (byte) contents};
        Files.write(file.toPath(), bytes);
        Models.MediaItem item = new Models.MediaItem();
        item.uri = Uri.fromFile(file).toString();
        item.path = file.getPath();
        item.name = file.getName();
        item.volume = "primary";
        item.relativePath = folder + "/";
        item.mime = "image/jpeg";
        item.size = bytes.length;
        item.dateModified = file.lastModified();
        long id = db.upsertMedia(item);
        String hash = StorageAccess.hash(bytes);
        sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,digest,summary,sscd)"
                        + " SELECT id,?,uri,size,date_modified,width,height,?,X'00',zeroblob(?) FROM media WHERE id=?",
                new Object[]{ImageSearchIndex.VERSION, hash, ImageSearchIndex.SSCD_DIMS, id});
        sql.execSQL("INSERT INTO similar_image_members VALUES('scan',?,?)", new Object[]{id, leader == 0 ? id : leader});
        // The search index may have the digest before the media table is backfilled.
        if (leader == 0) sql.execSQL("UPDATE media SET hash=? WHERE id=?", new Object[]{hash, id});
        Models.MediaItem loaded = db.getMedia(id);
        loaded.hash = hash;
        return loaded;
    }

    private MediaMetadataMerger.Choice choice(Models.MediaItem primary, Models.MediaItem other) {
        var group = new SimilarReview(context).forLeaders(List.of(primary.id), new LibraryQuery()).get(0);
        return new MediaMetadataMerger.Choice(group, primary.id, List.of(primary, other));
    }

    private String submit(MediaMetadataMerger.Choice... choices) throws Exception {
        return MediaMetadataMerger.mergeUnion(context, List.of(choices), epoch);
    }

    private long scalar(String statement, long id) {
        return DatabaseUtils.longForQuery(sql, statement, new String[]{Long.toString(id)});
    }

    private void noTasks() {
        assertEquals(0, DatabaseUtils.longForQuery(jobs.getReadableDatabase(), "SELECT COUNT(*) FROM tasks", null));
    }

    @Test public void sharedXmpSiblingAndVisibilityChangesRejectWholeMerge() throws Exception {
        MediaMetadataMerger.Choice choice = choice(keep, copy);
        assertThrows(java.io.IOException.class, () -> MediaMetadataMerger.mergeUnion(context,
                List.of(choice), epoch, com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision() - 1));
        noTasks();
        File sibling = new File(new File(keep.path).getParentFile(), "same.png");
        Files.write(sibling.toPath(), new byte[]{4,3,2,1});
        db.addTagToMedia(copy.id,"副本","MANUAL",1);
        var error = assertThrows(java.io.IOException.class, () -> submit(choice));
        assertTrue(error.getMessage(), error.getMessage().contains("共享 XMP"));
        assertTrue(db.getTagsForMedia(keep.id).isEmpty());
        noTasks();
    }

    @Test public void mergesEveryGroupBeforeSubmittingOneRecoverableTrashTask() throws Exception {
        Models.MediaItem a = image("third", 2, 0), b = image("fourth", 2, a.id);
        long tag = db.createTag("共同");
        sql.execSQL("INSERT INTO media_tags VALUES(?,?,'AUTO',0.95,0),(?,?,'MANUAL',0.5,1)",
                new Object[]{keep.id, tag, copy.id, tag});
        db.addTagToMedia(keep.id, "已有", "MANUAL", 1);
        db.addTagToMedia(copy.id, "新增", "MANUAL", 1);
        db.setFavorite(copy.id, true);
        db.setRating(keep.id, 2);
        db.setRating(copy.id, 5);
        db.setRating(b.id, 3);
        long plain = db.createAlbum("普通", null, false, null);
        long smart = db.createAlbum("智能", null, true, new SmartRule().toJson());
        db.addToAlbum(plain, List.of(copy.id, b.id));
        sql.execSQL("INSERT INTO album_items(album_id,media_id) VALUES(?,?)", new Object[]{smart, copy.id});
        SidecarManager sidecar = new SidecarManager(context, db);
        assertTrue(sidecar.exportById(copy.id));
        int revision = sidecar.job(keep.id).revision;
        String task = submit(choice(keep, copy), choice(a, b));
        assertEquals(revision + 1, sidecar.job(keep.id).revision);
        assertEquals("PENDING", sidecar.job(keep.id).status);
        assertTrue(db.getMedia(keep.id).favorite);
        assertEquals(5, db.getMedia(keep.id).rating);
        assertEquals(3, db.getMedia(a.id).rating);
        assertEquals(3, scalar("SELECT tag_count FROM media WHERE id=?", keep.id));
        assertEquals(1, scalar("SELECT COUNT(*) FROM media_tags WHERE media_id=? AND tag_id=" + tag
                + " AND source='MANUAL' AND confirmed=1 AND confidence=0.95", keep.id));
        assertEquals(plain, scalar("SELECT album_id FROM album_items WHERE media_id=?", keep.id));
        assertEquals(1, scalar("SELECT COUNT(*) FROM album_items WHERE media_id=?", keep.id));
        assertEquals(4, scalar("SELECT COUNT(DISTINCT position) FROM album_items WHERE album_id=?", plain));
        assertEquals(1, DatabaseUtils.longForQuery(jobs.getReadableDatabase(), "SELECT COUNT(*) FROM tasks", null));
        assertNotNull(jobs.summary(task));
        assertEquals("TRASH", jobs.summary(task).operation);
        assertEquals(2, jobs.items(task).size());
        assertEquals(0, db.mediaState(copy.id));
        jobs.run(task, ignored -> {});
        assertEquals("COMPLETE", jobs.summary(task).status);
        assertEquals(1, db.mediaState(copy.id));
        assertEquals(1, db.mediaState(b.id));
        assertEquals(0, db.mediaState(keep.id));
        assertEquals(0, db.mediaState(a.id));
        new FileOperations(context).restore(db.getMedia(copy.id), null);
        assertTrue(new File(copy.path).isFile());
        assertTrue(new File(root, "second/same.xmp").isFile());
    }

    @Test public void oneGroupCanKeepANonLeaderAndTrashMultipleMembersWithoutQueueingTwice() throws Exception {
        Models.MediaItem third = image("third", 1, keep.id);
        var group = new SimilarReview(context).forLeaders(List.of(keep.id), new LibraryQuery()).get(0);
        var confirmed = new MediaMetadataMerger.Choice(group, copy.id, List.of(keep, copy, third));
        String task = submit(confirmed);
        assertThrows(IOException.class, () -> submit(confirmed));
        jobs.run(task, ignored -> {});
        assertEquals("COMPLETE", jobs.summary(task).status);
        assertEquals(0, db.mediaState(copy.id));
        assertEquals(1, db.mediaState(keep.id));
        assertEquals(1, db.mediaState(third.id));
    }

    @Test public void conflictingHashesAndUnresolvedFileOperationsDoNotStartTrash() {
        var confirmed = choice(keep, copy);
        sql.execSQL("UPDATE media SET hash=? WHERE id=?", new Object[]{"a".repeat(64), copy.id});
        assertThrows(IOException.class, () -> submit(confirmed));
        sql.execSQL("UPDATE media SET hash=NULL WHERE id=?", new Object[]{copy.id});
        sql.execSQL("INSERT INTO file_journal(media_id,operation,status) VALUES(?,'MOVE','STAGING')",
                new Object[]{copy.id});
        assertThrows(IOException.class, () -> submit(confirmed));
        assertEquals(0, db.mediaState(copy.id));
        noTasks();
    }

    @Test public void lateFailureRollsBackEntireBatchAndCreatesNoTask() throws Exception {
        Models.MediaItem a = image("third", 2, 0), b = image("fourth", 2, a.id);
        db.setRating(copy.id, 4);
        db.addTagToMedia(copy.id, "不可部分合并", "MANUAL", 1);
        sql.execSQL("CREATE TRIGGER stop_merge BEFORE UPDATE OF rating ON media WHEN NEW.id="
                + a.id + " BEGIN SELECT RAISE(ABORT,'merge fault'); END");
        assertThrows(android.database.SQLException.class, () -> submit(choice(keep, copy), choice(a, b)));
        assertEquals(0, db.getMedia(keep.id).rating);
        assertTrue(db.getTagsForMedia(keep.id).isEmpty());
        assertEquals("SAVED", new SidecarManager(context, db).job(keep.id).status);
        noTasks();
    }

    @Test public void rejectsStaleSelectionsHiddenMembersAndChangedBytesEvenWithTheSameTimestamp() throws Exception {
        var confirmed = choice(keep, copy);
        var incomplete = new SimilarReview(context).forSelection(List.of(keep.id), new LibraryQuery()).get(0);
        assertThrows(IOException.class, () -> submit(new MediaMetadataMerger.Choice(incomplete, keep.id, List.of(keep, copy))));
        assertThrows(IOException.class, () -> submit(confirmed, confirmed));
        assertThrows(IOException.class, () -> MediaMetadataMerger.mergeUnion(context, List.of(confirmed), epoch + 1));
        File file = new File(copy.path);
        FileTime before = Files.getLastModifiedTime(file.toPath());
        Files.write(file.toPath(), new byte[]{1, 2, 3, 9});
        Files.setLastModifiedTime(file.toPath(), before);
        assertThrows(IOException.class, () -> submit(confirmed));
        Files.write(file.toPath(), new byte[]{1, 2, 3, 1});
        Files.setLastModifiedTime(file.toPath(), before);
        Models.MediaItem hidden = image("fifth", 1, keep.id);
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=?", new Object[]{hidden.id});
        assertThrows(IOException.class, () -> submit(confirmed));
        noTasks();
    }

    @Test public void rejectsExternalXmpChangesAndStaleTaskMetadata() throws Exception {
        File xmp = new File(root, "second/same.xmp");
        Files.write(xmp.toPath(), new byte[]{1, 2, 3});
        assertThrows(IOException.class, () -> submit(choice(keep, copy)));
        noTasks();
        assertTrue(xmp.delete());
        String task = submit(choice(keep, copy));
        db.addTagToMedia(copy.id, "提交后才标注", "MANUAL", 1);
        jobs.run(task, ignored -> {});
        assertEquals("PARTIAL", jobs.summary(task).status);
        assertEquals(0, db.mediaState(copy.id));
        assertTrue(new File(copy.path).isFile());
    }

    @Test public void taskReusesBothDirectoryListingsWhileMovingOneCopyPerGroup() throws Exception {
        List<MediaMetadataMerger.Choice> batch = new java.util.ArrayList<>();
        batch.add(choice(keep, copy));
        for (int n = 2; n <= 12; n++) {
            String name = n + ".jpg";
            Models.MediaItem a = image("first", name, n, 0);
            Models.MediaItem b = image("second", name, n, a.id);
            batch.add(choice(a, b));
        }
        String task = MediaMetadataMerger.mergeUnion(context, batch, epoch);
        FileOperations files = new FileOperations(context);
        for (FileJobs.Item item : jobs.items(task)) {
            files.expectedSource = item.sourceProof;
            files.taskItem = item.id;
            Models.MediaItem media = db.getMedia(item.media);
            MediaMetadataMerger.verifyTaskItem(files, media, item.sourceProof);
            files.trash(media, null);
            assertEquals(1, db.mediaState(media.id));
        }
        assertEquals("Only the two original directories need listing", 2, files.directories.enumerations);
    }

    @Test public void cachedListingsDoNotHideNewSidecarsOrSameStampReplacements() throws Exception {
        String task = submit(choice(keep, copy));
        String proof = jobs.items(task).get(0).sourceProof;
        FileOperations files = new FileOperations(context);
        MediaMetadataMerger.verifyTaskItem(files, copy, proof);
        File dir = new File(root, "second");
        FileTime directoryStamp = Files.getLastModifiedTime(dir.toPath());
        File xmp = new File(dir, "same.jpg.xmp");
        Files.write(xmp.toPath(), new byte[]{1, 2, 3});
        Files.setLastModifiedTime(dir.toPath(), directoryStamp);
        assertThrows(IOException.class, () -> MediaMetadataMerger.verifyTaskItem(files, copy, proof));
        assertTrue(xmp.delete());
        Files.setLastModifiedTime(dir.toPath(), directoryStamp);

        File keeper = new File(keep.path);
        FileTime stamp = Files.getLastModifiedTime(keeper.toPath());
        Files.write(keeper.toPath(), new byte[]{1, 2, 3, 9});
        Files.setLastModifiedTime(keeper.toPath(), stamp);
        assertThrows(IOException.class, () -> MediaMetadataMerger.verifyTaskItem(files, copy, proof));
        assertEquals(0, db.mediaState(copy.id));
    }

    @Test public void lossOfKeeperAfterCommitLeavesAllCopiesInPlace() throws Exception {
        String task = submit(choice(keep, copy));
        assertTrue(new File(keep.path).delete());
        jobs.run(task, ignored -> {});
        assertEquals("PARTIAL", jobs.summary(task).status);
        assertTrue(new File(copy.path).isFile());
        assertEquals(0, db.mediaState(copy.id));
    }
}
