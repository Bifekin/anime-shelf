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
import java.util.*;
import org.json.*;
import com.animeshelf.app.imagesearch.SimilarImageClusters;
import java.util.UUID;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class BatchFlowTest {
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
        FileOperations files=new FileOperations(context);
        var registered=files.location(item,new StorageAccess.Ref(null,dir),new StorageAccess.Ref(null,file),name);
        long id=db.upsertMedia(registered);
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


    private BatchRunner draft(List<Long> ids,boolean merge)throws Exception{
        BatchStore s=new BatchStore(context);
        String id=s.freeze(SimilarImageClusters.gridQuery(),ids,null,"scan",merge);
        BatchRunner r=new BatchRunner(s,id,t->{});
        r.scan(false);

        return r;
    }
    private void finish(BatchRunner r)throws Exception{
        r.execute(r.s.get(r.batch));
        var g=r.s.group(r.batch,keep.id);
        assertEquals(g.reason(),"DONE",g.state());
    }
    @Test public void manualKeeperSurvivesRulesAndSkipRestoration()throws Exception{
        BatchRunner runner=draft(null,true);
        var s=runner.s;
        var g=s.group(runner.batch,keep.id);
        var p=new BatchPlan(g.plan());
        p.manual(List.of(keep.id,copy.id),copy.id);
        s.save(g,p,"SKIP","");
        runner.rules(s.get(runner.batch),new JSONObject().put("newest",true).put("fewest",true));
        var skipped=s.group(runner.batch,keep.id);
        assertEquals("SKIP",skipped.state());
        p=new BatchPlan(skipped.plan());s.save(skipped,p,"READY","");
        runner.rules(s.get(runner.batch),new JSONObject().put("stack",false));
        finish(runner);
        assertEquals(0,db.mediaState(copy.id));assertEquals(1,db.mediaState(keep.id));
    }
    @Test public void externalSidecarChangeBlocksWithoutReplacingKeeper()throws Exception{
        var r=draft(null,true);
        File companion=new File(new File(copy.path).getParentFile(),SidecarManager.canonicalName(copy));
        Files.write(companion.toPath(),new byte[]{1,2,3});
        r.execute(r.s.get(r.batch));
        assertEquals("FAILED",r.s.group(r.batch,keep.id).state());
        assertEquals(0,db.mediaState(copy.id));
        assertTrue(new File(keep.path).exists());
    }
    @Test public void ignoreAndStackOverlapWithoutChangingSelectionScope()throws Exception{
        var b=image("first","third.jpg",2,keep.id);
        var query=SimilarImageClusters.gridQuery();
        var review=new SimilarReview(context);
        var selected=review.forSelection(List.of(keep.id,b.id),query).get(0);
        assertFalse(review.stack(selected,query).crossDirectory());
        assertEquals(0,db.getMedia(copy.id).stackId);
        query.similarState=2;
        assertTrue(query.ids(db).isEmpty());
        var x=image("new","x.jpg",4,0);var y=image("new","y.jpg",5,x.id);
        new StackRepository(db).groupSimilar(List.of(x.id,y.id),x.id);
        review.ignore(review.forLeaders(List.of(x.id),SimilarImageClusters.gridQuery()));
        assertEquals(Set.of(x.id,y.id),new HashSet<>(query.ids(db)));
        query.similarState=3;assertEquals(Set.of(x.id,y.id),new HashSet<>(query.ids(db)));
        query.similarState=1;assertEquals(Set.of(keep.id,b.id,copy.id),new HashSet<>(query.ids(db)));
    }
    @Test public void resumeAfterPhysicalCommitReusesTheOriginalRequest()throws Exception{
        var r=draft(null,true);
        String request=prepared(r);
        jobs.deliver(request,r.payload(request));
        jobs.run(request,text->{});
        assertEquals(1,db.mediaState(copy.id));
        assertFalse(jobs.deleteTask(request));
        int revision=new SidecarManager(context,db).job(keep.id).revision;
        finish(new BatchRunner(new BatchStore(context),r.batch,x->{}));
        assertEquals(1,DatabaseUtils.longForQuery(jobs.getReadableDatabase(),"SELECT count(*) FROM tasks",null));
        assertEquals(revision,new SidecarManager(context,db).job(keep.id).revision);
    }
    @Test public void migrateExistingQueueAndLibraryWithoutDroppingRows()throws Exception{
        db.addTagToMedia(keep.id,"升级前","MANUAL",1);
        String task=jobs.create("TRASH",List.of(copy.id),null);
        var q=jobs.getWritableDatabase();
        q.execSQL("DROP TABLE task_bindings");q.execSQL("DROP TABLE task_members");
        jobs.onUpgrade(q,4,5);
        assertEquals(1,jobs.items(task).size());
        sql.execSQL("DROP TABLE review_resource");sql.execSQL("DROP TABLE review_claim");
        sql.execSQL("DROP TABLE review_action");sql.execSQL("DROP TABLE review_scope");
        sql.execSQL("DROP TABLE review_group");sql.execSQL("DROP TABLE review_batch");
        sql.execSQL("DROP TABLE merge_receipt");sql.execSQL("DROP TABLE merge_payload");
        db.onUpgrade(sql,32,33);
        assertEquals(1,db.getTagsForMedia(keep.id).size());
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT count(*) FROM review_batch",null));
        jobs.run(task,x->{});assertEquals(1,db.mediaState(copy.id));
    }
    private String prepared(BatchRunner r)throws Exception{
        var g=r.s.group(r.batch,keep.id);
        var p=new BatchPlan(g.plan());
        r.s.confirm(r.s.get(r.batch));
        r.s.claim(g,p);
        String id=BatchRunner.request(g,0);
        BatchMerge.prepare(r.s,g,p,0,id);
        return id;
    }
    @Test public void disabledOrMissingReceiptNeverDeliversAndPreparationRollsBack()throws Exception{
        db.addTagToMedia(copy.id,"测试","MANUAL",1);
        BatchRunner r=draft(null,true);
        sql.execSQL("CREATE TEMP TRIGGER inject BEFORE INSERT ON review_action BEGIN SELECT RAISE(ABORT,'fault'); END");
        assertThrows(Exception.class,()->prepared(r));
        assertTrue(db.getTagsForMedia(keep.id).isEmpty());
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT count(*) FROM merge_receipt",null));
        sql.execSQL("DROP TRIGGER inject");
        var g=r.s.group(r.batch,keep.id);
        String id=BatchRunner.request(g,0);
        BatchMerge.prepare(r.s,g,new BatchPlan(g.plan()),0,id);
        sql.delete("merge_payload",null,null);
        assertThrows(IOException.class,()->r.dispatch(g,id));
        assertNull(jobs.summary(id));
        assertEquals(0,db.mediaState(copy.id));
    }
    @Test public void deletingInheritedTagOrAddingDonorInfoStopsQueuedWork()throws Exception{
        db.addTagToMedia(copy.id,"继承","MANUAL",1);
        BatchRunner r=draft(null,true);String request=prepared(r);
        jobs.deliver(request,r.payload(request));
        String proof=jobs.items(request).get(0).sourceProof;
        var files=new FileOperations(context);
        assertThrows(Exception.class,()->MediaMetadataMerger.verifyTaskItem(files,copy,
                new JSONObject(proof).put("dedupMode","UNKNOWN").toString()));
        sql.delete("media_tags","media_id=?",new String[]{""+keep.id});
        assertThrows(IOException.class,()->MediaMetadataMerger.verifyTaskItem(files,copy,proof));
        db.addTagToMedia(keep.id,"继承","MANUAL",1);
        db.addTagToMedia(copy.id,"稍后添加","MANUAL",1);
        jobs.run(request,x->{});
        assertEquals(0,db.mediaState(copy.id));
        assertEquals("PARTIAL",jobs.summary(request).status);
        assertEquals(1,db.getTagsForMedia(keep.id).size());
    }
    @Test public void restoredReceiptsHaveAttachmentsButNoExecutableQueue()throws Exception{
        db.addTagToMedia(copy.id,"来源测试","MANUAL",1);
        assertTrue(new SidecarManager(context,db).exportById(copy.id));
        sql.execSQL("INSERT INTO media_origin VALUES(?, 'pixiv',1,'manual',1,42)",new Object[]{copy.id});
        BatchRunner r=draft(null,true);finish(r);
        String request=BatchRunner.request(r.s.group(r.batch,keep.id),0);
        // Use portable volume-relative paths when simulating an Android restore on a Windows host.
        org.robolectric.shadows.ShadowEnvironment.setExternalStorageDirectory(root.toPath());
        sql.execSQL("UPDATE media SET relative_path='first/',folder_key='first',volume='primary' WHERE id=?",new Object[]{keep.id});
        File archive=new File(root,"metadata.zip");
        LibraryBackup.export(context,Uri.fromFile(archive),new LibraryBackup.Options(false,false,false),null);
        JSONObject stage=LibraryBackup.inspect(context,Uri.fromFile(archive));
        try{
            BackupMedia.resolve(context,stage,null);
            LibraryBackup.restore(context,stage);
            SQLiteDatabase restored=AppDatabase.get(context).getReadableDatabase();
            assertEquals(0,DatabaseUtils.longForQuery(restored,"SELECT COUNT(*) FROM review_batch",null));
            assertEquals(0,DatabaseUtils.longForQuery(restored,"SELECT COUNT(*) FROM review_action",null));
            var receipt=MergeArchive.verified(restored,request,keep.id,copy.id);
            assertTrue(receipt.getJSONObject("annotations").getJSONArray("origin").toString().contains("pixiv"));
            assertNotEquals("",receipt.getString("xmp"));
            assertThrows(IOException.class,()->r.s.get(r.batch));
        }finally{LibraryBackup.discardStage(context,stage);}
    }
    @Test public void pausedOverlappingBatchesCannotClaimTwiceOrRewriteDecision()throws Exception{
        BatchRunner r=draft(null,true),other=draft(null,true);
        var g=r.s.group(r.batch,keep.id);
        var plan=new BatchPlan(g.plan());var old=r.s.get(r.batch);
        plan.doc.put("keepAll",true);plan.calculate();r.s.save(g,plan,"READY","");
        assertThrows(IOException.class,()->r.s.confirm(old));
        assertEquals(0,new BatchPlan(r.s.group(r.batch,keep.id).plan()).trash);
        String id=prepared(other);
        assertThrows(IOException.class,()->plan.preflight(r.s,r.s.group(r.batch,keep.id)));
        other.pause();other.dispatch(other.s.group(other.batch,keep.id),id);
        assertNull(jobs.summary(id));
        assertEquals(0,db.mediaState(copy.id));
        finish(new BatchRunner(other.s,other.batch,x->{}));
    }

    @Test public void exactSubsetAndArchiveSurviveCrashAndTaskCleanup()throws Exception{
        var other=image("third",3,keep.id);
        long tag=db.createTag("低清");
        db.addTagToMedia(copy.id,tag,"MANUAL",1);
        db.addTagToMedia(copy.id,"风景","MANUAL",1);
        db.setFavorite(copy.id,true);db.setRating(copy.id,5);
        long album=db.createAlbum("甲",null,false,null);db.addToAlbum(album,List.of(copy.id));
        assertTrue(new SidecarManager(context,db).exportById(copy.id));
        BatchRunner r=draft(List.of(keep.id,copy.id),true);
        BatchStore s=r.s;
        var g=s.group(r.batch,keep.id);
        assertEquals(g.reason(),"READY",g.state());
        assertEquals(3,g.visible());assertEquals(2,g.count());
        var p=new BatchPlan(g.plan());
        p.doc.put("excluded",new JSONArray(List.of(tag)));
        s.save(g,p,"READY","");
        g=s.group(r.batch,keep.id);
        var b=s.get(r.batch);
        s.confirm(b);
        assertThrows(IOException.class,()->s.confirm(b));
        s.claim(g,p);
        String request=BatchRunner.request(g,0);
        BatchMerge.prepare(s,g,p,0,request);
        String payload=r.payload(request);
        assertEquals(0,db.mediaState(copy.id));
        assertEquals(1,db.getTagsForMedia(keep.id).size());
        assertEquals(0,db.getTagsForMedia(other.id).size());
        assertTrue(db.getMedia(keep.id).favorite);
        assertEquals(5,db.getMedia(keep.id).rating);
        assertEquals(1,DatabaseUtils.longForQuery(sql,"SELECT count(*) FROM album_items WHERE media_id="+keep.id,null));
        assertEquals(request,jobs.deliver(request,payload));
        assertEquals(request,jobs.deliver(request,payload));
        assertThrows(IOException.class,()->jobs.deliver(request,payload+" "));
        assertFalse(jobs.deleteTask(request));
        finish(new BatchRunner(new BatchStore(context),r.batch,x->{}));
        assertEquals(1,db.mediaState(copy.id));
        assertEquals(0,db.mediaState(other.id));
        jobs.deleteCompleted();
        JSONObject receipt=MergeArchive.verified(sql,request,keep.id,copy.id);
        assertEquals(copy.name,receipt.getString("name"));
        assertEquals(tag,receipt.getJSONArray("archiveOnlyTags").getLong(0));
        assertTrue(receipt.getString("xmp").length()>0);
        new FileOperations(context).restore(db.getMedia(copy.id),null);
        assertEquals(1,db.getTagsForMedia(keep.id).size());
    }
    @Test public void mixedGroupKeepsDistinctUnitsAndStacksOnlySurvivors()throws Exception{
        var b=image("first","b.jpg",2,keep.id);
        var b2=image("first","b2.jpg",2,keep.id);
        var c=image("first","c.jpg",3,keep.id);
        db.addTagToMedia(copy.id,"甲","MANUAL",1);
        db.addTagToMedia(b2.id,"乙","MANUAL",1);
        var r=draft(null,true);
        var g=r.s.group(r.batch,keep.id);
        assertEquals(g.reason(),"READY",g.state());
        var plan=new BatchPlan(g.plan());
        assertEquals(2,plan.exact);assertEquals(2,plan.trash);assertEquals(3,plan.survivors.size());
        finish(r);
        assertEquals(1,db.getTagsForMedia(keep.id).size());
        assertEquals(1,db.getTagsForMedia(b.id).size());
        assertEquals(0,db.getTagsForMedia(c.id).size());
        assertTrue(db.getMedia(c.id).stackId>0);
        assertEquals(db.getMedia(c.id).stackId,db.getMedia(b.id).stackId);
    }
    @Test public void visualDefaultIsKeepAndExplicitPairUsesDifferentHashes()throws Exception{
        var small=image("first","small.jpg",2,keep.id);
        db.addTagToMedia(small.id,"继承","MANUAL",1);
        var r=draft(List.of(keep.id,small.id),true);
        var g=r.s.group(r.batch,keep.id);
        assertEquals(g.reason(),"READY",g.state());
        var p=new BatchPlan(g.plan());
        assertEquals(0,p.trash);
        p.manual(List.of(keep.id,small.id),keep.id);
        assertEquals(1,p.chosen);
        r.s.save(g,p,"READY","");
        finish(r);
        assertEquals(1,db.mediaState(small.id));
        assertEquals(1,db.getTagsForMedia(keep.id).size());
        assertEquals(keep.hash,StorageAccess.hash(Files.readAllBytes(new File(keep.path).toPath())));
    }
    @Test public void changedHashWithSameSizeAndTimeCannotPass()throws Exception{
        var r=draft(null,true);
        File file=new File(keep.path);
        FileTime mtime=Files.getLastModifiedTime(file.toPath());
        Files.write(file.toPath(),new byte[]{9,8,7,6});Files.setLastModifiedTime(file.toPath(),mtime);
        r.execute(r.s.get(r.batch));
        assertEquals("FAILED",r.s.group(r.batch,keep.id).state());
        assertEquals(0,db.mediaState(copy.id));
    }
    @Test public void stackOnlyRetainsBothMetadataSetsAndNumbersMoves()throws Exception{
        db.addTagToMedia(copy.id,"副本独有","MANUAL",1);
        BatchRunner r=draft(null,false);
        var g=r.s.group(r.batch,keep.id);
        assertEquals("READY",g.state());
        var plan=new BatchPlan(g.plan());
        assertEquals(0,plan.trash);assertEquals(1,plan.moves);
        assertFalse(plan.members.get(keep.id).has("sha"));
        finish(r);
        assertEquals(0,db.getTagsForMedia(keep.id).size());
        assertEquals(1,db.getTagsForMedia(copy.id).size());
        assertEquals(0,db.mediaState(copy.id));
        assertTrue(db.getMedia(keep.id).stackId>0);
    }
    @Test public void filenameAndSelectionDoNotExpandToParentOrOldStack()throws Exception{
        var third=image("first","extra.jpg",1,keep.id);
        BatchStore store=new BatchStore(context);
        var q=SimilarImageClusters.gridQuery();
        q.filename="extra";
        assertThrows(IOException.class,()->store.freeze(q,List.of(),null,"scan",true));
        var id=store.freeze(q,null,keep.id,"scan",true);
        assertEquals(List.of(third.id),store.members(store.group(id,keep.id)));
        var unselected=image("first","outside.jpg",1,keep.id);
        new StackRepository(db).group(List.of(third.id,unselected.id),null);
        BatchRunner r=draft(List.of(keep.id,third.id),false);
        assertEquals("BLOCKED",r.s.group(r.batch,keep.id).state());
        assertEquals(List.of(third.id),store.members(store.group(id,keep.id)));
    }
}