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
        return image(folder,name,new byte[]{1,2,3,(byte)contents},leader);
    }

    private Models.MediaItem image(String folder,String name,byte[] bytes,long leader)throws Exception {
        File dir = new File(root, folder);
        assertTrue(dir.isDirectory() || dir.mkdirs());
        File file = new File(dir, name);
        Files.write(file.toPath(), bytes);
        Models.MediaItem item = new Models.MediaItem();
        item.uri = Uri.fromFile(file).toString();
        item.path = file.getPath();
        item.name = file.getName();
        item.volume = "primary";
        item.relativePath = folder + "/";
        item.mime = name.endsWith(".png")?"image/png":"image/jpeg";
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


    private QuickStack quickAll()throws Exception{
        return new QuickStack(new BatchStore(context),SimilarImageClusters.gridQuery(),"scan",null,null,v->{});
    }

    @Test public void staleLocalGroupIsSkippedWithoutStoppingTheFollowingGroup()throws Exception{
        var b=image("first","B.jpg",2,keep.id);
        var c=image("first","C.jpg",3,keep.id);
        var x=image("first","X.jpg",4,0);
        var y=image("first","Y.jpg",5,x.id);
        var action=new QuickStack(new BatchStore(context),SimilarImageClusters.gridQuery(),"scan",null,
                List.of(keep.id,b.id,c.id,x.id,y.id),v->{});
        action.chooseBatchMode(false);
        sql.execSQL("UPDATE media SET size=size+1,date_modified=date_modified+1 WHERE id="+c.id);
        assertNull(action.advance(null));action.finish(0);
        assertEquals(1,action.skipped);assertNotNull(action.error);
        assertEquals(1,action.stacked);assertEquals(0,action.trashed);
        for(var i:List.of(keep,b,c))assertEquals(0,db.getMedia(i.id).stackId);
        assertTrue(db.getMedia(x.id).stackId>0);
        assertEquals(db.getMedia(x.id).stackId,db.getMedia(y.id).stackId);
    }

    @Test public void reindexedOrMissingSummaryDoesNotRestoreAnOldApproval()throws Exception{
        var b=image("first","B.jpg",2,keep.id);
        for(String change:List.of("modified","summary","digest","offline")){
            var action=new QuickStack(new BatchStore(context),SimilarImageClusters.gridQuery(),"scan",keep.id,
                    List.of(keep.id,b.id),v->{});
            action.chooseBatchMode(false);
            if(change.equals("modified"))time(b,1500000000000L);
            else if(change.equals("summary"))sql.execSQL("UPDATE image_search_features SET summary=NULL WHERE media_id="+b.id);
            else if(change.equals("digest"))sql.execSQL("UPDATE image_search_features SET digest=? WHERE media_id="+b.id,new Object[]{keep.hash});
            else sql.execSQL("UPDATE media SET offline=1 WHERE id="+b.id);
            assertNull(action.advance(null));action.finish(0);
            assertEquals(change,1,action.skipped);assertEquals(0,action.stacked);
            assertEquals(0,db.getMedia(keep.id).stackId);
            sql.execSQL("UPDATE image_search_features SET summary=X'00' WHERE media_id="+b.id);
        }
    }

    @Test public void crossDirectoryQuestionCannotCommitWithExpiredFeatures()throws Exception{
        var action=quickAll();
        action.chooseBatchMode(false);
        assertEquals(QuickStack.Kind.MOVE,action.advance(null).kind());
        sql.execSQL("UPDATE image_search_features SET version=version-1 WHERE media_id="+copy.id);
        assertNull(action.advance(new QuickStack.Answer(true,false)));action.finish(0);
        assertEquals(1,action.skipped);assertNotNull(action.error);
        assertEquals(0,action.moved+action.stacked+action.trashed);
        assertTrue(new File(copy.path).exists());assertTrue(new File(keep.path).exists());
    }

    @Test public void localAppendKeepsStackIdentityCoverAndCustomOrder()throws Exception{
        var old=image("first","old.jpg",3,keep.id);
        var incoming=image("first","next.jpg",4,keep.id);
        time(incoming,1500000000000L);
        var repo=new StackRepository(db);
        long id=repo.group(List.of(keep.id,old.id),null);
        repo.covers(Map.of(id,old.id),null);
        LibraryQuery order=new LibraryQuery();
        order.mode="stack";
        order.id=id;
        CustomOrder.save(db,order,List.of(old.id,keep.id));
        sql.execSQL("UPDATE media_stack_items SET role='lossless',sort_order=17 WHERE media_id=?",new Object[]{old.id});
        var q=new QuickStack(new BatchStore(context),SimilarImageClusters.gridQuery(),"scan",null,
                List.of(keep.id,old.id,incoming.id),v->{});
        q.chooseBatchMode(false);
        assertNull(q.advance(null));
        q.finish(0);
        assertNull(q.error,q.error);
        assertEquals(1,q.stacked);
        assertNull(q.undo);
        assertEquals(0,q.moved);
        assertEquals(0,db.getMedia(copy.id).stackId);
        assertEquals(id,db.getMedia(incoming.id).stackId);
        assertEquals(old.id,repo.groups(List.of(id),null).get(0).cover());
        assertEquals(17,DatabaseUtils.longForQuery(sql,"SELECT sort_order FROM media_stack_items "
                +"WHERE role='lossless' AND media_id="+old.id,null));
        assertEquals(18,DatabaseUtils.longForQuery(sql,"SELECT sort_order FROM media_stack_items "
                +"WHERE media_id="+incoming.id,null));
        order.sort="custom";
        assertEquals(List.of(old.id,keep.id,incoming.id),order.ids(db));
    }

    @Test public void appendMovesOnlyIncomingEvenIfOlderAndRechecksCover()throws Exception{
        var old=image("first","cover.jpg",3,keep.id);
        var repo=new StackRepository(db);
        long id=repo.group(List.of(keep.id,old.id),null);
        repo.covers(Map.of(id,old.id),null);
        time(copy,1500000000000L);
        var q=quickAll();
        q.chooseBatchMode(false);
        var prompt=q.advance(null);
        assertEquals(QuickStack.Kind.MOVE,prompt.kind());
        assertTrue(prompt.append());
        assertEquals(1,prompt.count());
        assertTrue(prompt.directory().endsWith("first"));
        repo.covers(Map.of(id,keep.id),null);
        assertNull(q.advance(new QuickStack.Answer(true,false)));
        q.finish(0);
        assertEquals(1,q.skipped);
        assertTrue(new File(copy.path).isFile());
        assertEquals(0,db.getMedia(copy.id).stackId);

        q=quickAll();
        q.chooseBatchMode(false);
        assertEquals(1,q.advance(null).count());
        assertNull(q.advance(new QuickStack.Answer(true,false)));
        q.finish(0);
        assertNull(q.error,q.error);
        assertEquals(1,q.moved);
        assertEquals(1,q.stacked);
        assertEquals(keep.id,repo.groups(List.of(id),null).get(0).cover());
        assertEquals(id,db.getMedia(copy.id).stackId);
        assertEquals(new File(root,"first/same (1).jpg"),new File(db.getMedia(copy.id).path));
        assertEquals(keep.path,db.getMedia(keep.id).path);
        assertEquals(old.path,db.getMedia(old.id).path);
    }

    @Test public void confirmedAppendRetainsTheOriginalStackWhenFileReceiptIsReplayed()throws Exception{
        var old=image("first","cover.jpg",3,keep.id);
        var repo=new StackRepository(db);
        long id=repo.group(List.of(keep.id,old.id),null);
        repo.covers(Map.of(id,old.id),null);
        time(copy,1500000000000L);
        var runner=confirmed(null,false);
        finish(runner);
        var group=runner.s.group(runner.batch,keep.id);
        var payload=new JSONObject(runner.payload(BatchRunner.request(group,-1)));
        assertEquals(List.of(copy.id),BatchStore.ids(payload.getJSONArray("moving")));
        JSONObject post=payload.getJSONObject("post");
        assertEquals(id,post.getLong("appendStack"));
        assertEquals(old.id,post.getLong("primaryId"));
        assertEquals(3,StackConvergeCoordinator.finish(context,post.toString()));
        assertEquals(3,StackRepository.memberCount(sql,id));
        assertEquals(id,db.getMedia(copy.id).stackId);
        assertEquals(old.id,repo.groups(List.of(id),null).get(0).cover());
    }

    @Test public void explicitlyRecheckingAnExistingStackStillAsksAndHonorsCopyConsent()throws Exception{
        var duplicate=image("first","duplicate.jpg",1,keep.id);
        time(keep,1500000000000L);
        List<Long> pair=List.of(keep.id,duplicate.id);
        new StackRepository(db).group(pair,null);
        var q=new QuickStack(new BatchStore(context),SimilarImageClusters.gridQuery(),"scan",null,pair,v->{});
        var prompt=q.advance(null);
        assertEquals(QuickStack.Kind.COPIES,prompt.kind());
        assertFalse(prompt.append());
        assertEquals(0,db.mediaState(duplicate.id));
        assertNull(q.advance(new QuickStack.Answer(true,false)));
        q.finish(0);
        assertNull(q.error,q.error);
        assertEquals(1,q.trashed);
        assertEquals(1,db.mediaState(duplicate.id));
        assertEquals(0,db.mediaState(keep.id));
        assertEquals(0,db.mediaState(copy.id));
    }

    @Test public void appendOnlyRecyclesNewByteCopiesAndRetainsOtherNewVersions()throws Exception{
        var old=image("first","cover.jpg",1,keep.id);
        var next=image("first","diff.jpg",2,keep.id);
        var repo=new StackRepository(db);
        long id=repo.group(List.of(keep.id,old.id),null);
        repo.covers(Map.of(id,old.id),null);
        time(copy,1500000000000L);
        db.addTagToMedia(copy.id,"补图来源","MANUAL",1);
        var q=quickAll();
        var prompt=q.advance(null);
        assertEquals(QuickStack.Kind.COPIES,prompt.kind());
        assertTrue(prompt.append());
        assertEquals(1,prompt.count());
        assertNull(q.advance(new QuickStack.Answer(true,false)));
        q.finish(0);
        assertNull(q.error,q.error);
        assertEquals(1,q.trashed);
        assertEquals(0,q.moved);
        assertEquals(1,db.mediaState(copy.id));
        assertEquals(0,db.mediaState(keep.id));
        assertEquals(0,db.mediaState(old.id));
        assertEquals(1,db.getTagsForMedia(keep.id).size()+db.getTagsForMedia(old.id).size());
        assertEquals(old.id,repo.groups(List.of(id),null).get(0).cover());
        assertEquals(id,db.getMedia(next.id).stackId);
        assertEquals(3,StackRepository.memberCount(sql,id));
    }

    @Test public void appendRejectsIncompleteOrCompetingStacksAndAllowsExplicitGalleryMerge()throws Exception{
        var old=image("first","cover.jpg",2,keep.id);
        var extra=image("first","other.jpg",3,keep.id);
        var extra2=image("first","other2.jpg",4,keep.id);
        var repo=new StackRepository(db);
        long id=repo.group(List.of(keep.id,old.id),null);
        var q=new QuickStack(new BatchStore(context),SimilarImageClusters.gridQuery(),"scan",null,
                List.of(keep.id,extra.id),v->{});
        assertNull(q.advance(null));
        q.finish(0);
        assertEquals(1,q.skipped);
        assertEquals(0,db.getMedia(extra.id).stackId);
        long other=repo.group(List.of(extra.id,extra2.id),null);
        q=quickAll();
        assertNull(q.advance(null));
        q.finish(0);
        assertEquals(1,q.skipped);
        assertTrue(new File(copy.path).isFile());
        assertEquals(2,StackRepository.memberCount(sql,id));
        assertEquals(2,StackRepository.memberCount(sql,other));
        long merged=repo.group(List.of(keep.id,extra.id),null);
        assertEquals(4,StackRepository.memberCount(sql,merged));
    }
    private void time(Models.MediaItem m,long value)throws Exception{
        assertTrue(new File(m.path).setLastModified(value));
        sql.execSQL("UPDATE media SET date_modified=? WHERE id=?",new Object[]{value,m.id});
        sql.execSQL("UPDATE image_search_features SET modified=? WHERE media_id=?",new Object[]{value,m.id});
    }

    @Test public void quickRememberIsIndependentAndDirectoryIsPerGroup()throws Exception{
        var diff=image("third","same.jpg",2,keep.id);
        var first=image("fourth","new.jpg",3,0);
        var older=image("fifth","new.jpg",3,first.id);
        var second=image("sixth","new.jpg",4,first.id);
        time(keep,1600000000000L);time(older,1600000000000L);
        db.addTagToMedia(first.id,"另一个组","MANUAL",1);
        var q=quickAll();
        var question=q.advance(null);
        assertNotNull(q.summary(),question);
        assertEquals(QuickStack.Kind.COPIES,question.kind());
        var move=q.advance(new QuickStack.Answer(true,true));
        assertEquals(QuickStack.Kind.MOVE,move.kind());
        assertTrue(move.directory().endsWith("first"));
        assertTrue(move.remember());
        assertEquals(0,db.mediaState(copy.id));
        assertNull(q.advance(new QuickStack.Answer(true,true)));q.finish(0);
        assertNull(q.error,q.error);
        assertEquals(2,q.trashed);assertEquals(2,q.moved);assertEquals(2,q.stacked);
        assertEquals(1,db.mediaState(copy.id));assertEquals(1,db.mediaState(first.id));
        assertEquals(1,db.getTagsForMedia(older.id).size());
        assertEquals(new File(root,"first/same (1).jpg"),new File(db.getMedia(diff.id).path));
        assertEquals(new File(root,"fifth/new (1).jpg"),new File(db.getMedia(second.id).path));
        assertEquals(db.getMedia(older.id).stackId,db.getMedia(second.id).stackId);
    }

    @Test public void crossDirectoryKeepAllNumbersConflictsAndPreservesCover()throws Exception{
        var local=image("first","cover.jpg",4,keep.id);
        time(keep,1600000000000L);
        var repo=new StackRepository(db);
        long stack=repo.group(List.of(keep.id,local.id),null);
        repo.covers(java.util.Map.of(stack,local.id),null);
        var occupied=new File(root,"first/same (1).jpg");
        Files.write(occupied.toPath(),new byte[]{9});
        var q=quickAll();
        var question=q.advance(null);
        assertNotNull(q.summary(),question);
        assertEquals(QuickStack.Kind.COPIES,question.kind());
        var p=q.advance(new QuickStack.Answer(false,false));
        assertEquals(QuickStack.Kind.MOVE,p.kind());
        assertFalse(p.remember());
        assertNull(q.advance(new QuickStack.Answer(true,false)));q.finish(0);
        assertNull(q.error,q.error);
        assertEquals(0,q.trashed);assertEquals(1,q.stacked);
        assertEquals("same (2).jpg",db.getMedia(copy.id).name);
        assertArrayEquals(new byte[]{9},Files.readAllBytes(occupied.toPath()));
        long current=db.getMedia(keep.id).stackId;
        assertEquals(local.id,repo.groups(List.of(current),null).get(0).cover());
    }

    @Test public void rememberingOnlyMovesDoesNotAuthorizeRecycling()throws Exception{
        time(keep,1600000000000L);
        var a=image("extra","a.jpg",7,0);
        var b=image("remote","b.jpg",7,a.id);
        var q=quickAll();
        assertEquals(QuickStack.Kind.COPIES,q.advance(null).kind());
        assertEquals(QuickStack.Kind.MOVE,q.advance(new QuickStack.Answer(false,false)).kind());
        assertEquals(QuickStack.Kind.COPIES,q.advance(new QuickStack.Answer(true,true)).kind());
        assertEquals(0,db.mediaState(b.id));
        assertNull(q.advance(new QuickStack.Answer(false,false)));
        q.finish(0);
        assertNull(q.error,q.error);
        assertEquals(2,q.stacked);assertEquals(2,q.moved);assertEquals(0,q.trashed);
        assertEquals(0,db.mediaState(copy.id));assertEquals(0,db.mediaState(b.id));
    }

    @Test public void quickOldestTiesIgnoreInvalidTimesAndRespectId()throws Exception{
        var doc=new JSONObject().put("quick",true).put("stack",true).put("merge",true);
        String digest=StorageAccess.hash(new byte[]{1,2,3,4});
        var images=new org.json.JSONArray();
        for(long id:new long[]{6,4,1,9}){
            var item=new JSONObject().put("id",id).put("dir","dir"+id)
                    .put("modified",id==1?0:12);
            if(id!=9)item.put("sha",digest);
            images.put(item);
        }
        var p=new BatchPlan(doc.put("images",images));
        assertEquals(4,p.units.get(0).getLong("keep"));assertEquals(4,p.target);
        assertEquals(1,p.moves);
        for(int i=0;i<images.length();i++)images.getJSONObject(i).put("modified",0);
        p=new BatchPlan(doc);
        assertEquals(1,p.units.get(0).getLong("keep"));assertEquals(1,p.target);
    }

    @Test public void allCopiesInDifferentFoldersNeedNoMoveWhenMerged()throws Exception{
        time(copy,1600000000000L);
        var q=quickAll();
        var question=q.advance(null);
        assertNotNull(q.summary(),question);
        assertEquals(QuickStack.Kind.COPIES,question.kind());
        assertNull(q.advance(new QuickStack.Answer(true,false)));q.finish(0);
        assertNull(q.error,q.error);
        assertEquals(1,q.trashed);assertEquals(0,q.moved);assertEquals(0,q.stacked);
        assertEquals(0,db.mediaState(copy.id));assertEquals(1,db.mediaState(keep.id));
    }

    private BatchRunner confirmed(List<Long> ids,boolean merge)throws Exception{
        return ConfirmedBatchFixture.create(new BatchStore(context),"scan",ids,merge);
    }
    private void finish(BatchRunner r)throws Exception{
        r.execute(r.s.get(r.batch));
        var g=r.s.group(r.batch,keep.id);
        assertEquals(g.reason(),"DONE",g.state());
    }
    @Test public void confirmedExactCopiesAndSkippedGroupsSurviveRecovery()throws Exception{
        var skipped=image("other",2,0);
        var untouched=image("other-copy",2,skipped.id);
        time(copy,1000000000000L);time(keep,1500000000000L);
        var r=confirmed(null,true);
        sql.execSQL("UPDATE review_group SET state='SKIP' WHERE batch=? AND leader=?",new Object[]{r.batch,skipped.id});
        sql.execSQL("UPDATE review_batch SET state='PAUSED' WHERE id=?",new Object[]{r.batch});
        finish(r);
        assertEquals(0,db.mediaState(copy.id));assertEquals(1,db.mediaState(keep.id));
        assertEquals("SKIP",r.s.group(r.batch,skipped.id).state());
        assertEquals(0,db.mediaState(untouched.id));assertEquals(0,db.mediaState(skipped.id));
    }
    @Test public void unconfirmedStatesCanNeverAuthorizeRecovery()throws Exception{
        var r=confirmed(null,true);
        for(String state:List.of("SCAN","DRAFT","DONE")){
            sql.execSQL("UPDATE review_batch SET state=? WHERE id=?",new Object[]{state,r.batch});
            assertThrows(IOException.class,()->r.execute(r.s.get(r.batch)));
        }
        assertEquals(0,db.mediaState(copy.id));
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT count(*) FROM review_action",null));
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT count(*) FROM review_claim",null));
    }
    @Test public void externalSidecarChangeBlocksWithoutReplacingKeeper()throws Exception{
        var r=confirmed(null,true);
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
        assertEquals(Set.of(keep.id,b.id),new HashSet<>(query.ids(db)));
        var x=image("new","x.jpg",4,0);var y=image("new","y.jpg",5,x.id);
        new StackRepository(db).groupSimilar(List.of(x.id,y.id),x.id);
        review.ignore(review.forLeaders(List.of(x.id),SimilarImageClusters.gridQuery()));
        assertEquals(Set.of(keep.id,b.id,x.id,y.id),new HashSet<>(query.ids(db)));
        query.similarState=3;assertEquals(Set.of(x.id,y.id),new HashSet<>(query.ids(db)));
        query.similarState=1;assertEquals(Set.of(keep.id,b.id,copy.id),new HashSet<>(query.ids(db)));
    }
    @Test public void busyPageIncludesBothOpenItemsAndPostActionMembers()throws Exception{
        var files=jobs.getWritableDatabase();
        var page=new java.util.ArrayList<Long>();
        for(long i=10000;i<10399;i++)page.add(i);
        page.add(copy.id);
        assertFalse(jobs.busy(page,epoch));
        String task=jobs.create("TRASH",List.of(copy.id),null);
        assertTrue(jobs.busy(page,epoch));
        assertFalse(jobs.busy(page,epoch+1));
        files.execSQL("UPDATE items SET status='DONE' WHERE task_id=?",new Object[]{task});
        assertFalse(jobs.busy(page,epoch));
        page.set(page.size()-1,keep.id);
        files.execSQL("INSERT OR IGNORE INTO task_members(task,media) VALUES(?,?)",new Object[]{task,keep.id});
        files.execSQL("UPDATE tasks SET post_action='{}' WHERE id=?",new Object[]{task});
        assertTrue(jobs.busy(page,epoch));
        assertFalse(jobs.busy(List.of(copy.id+1000),epoch));
        files.execSQL("UPDATE tasks SET post_action=NULL WHERE id=?",new Object[]{task});
        assertFalse(jobs.busy(page,epoch));
    }

    @Test public void resumeAfterPhysicalCommitReusesTheOriginalRequest()throws Exception{
        var r=confirmed(null,true);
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
        r.s.claim(g,p);
        String id=BatchRunner.request(g,0);
        BatchMerge.prepare(r.s,g,p,0,id);
        return id;
    }
    @Test public void disabledOrMissingReceiptNeverDeliversAndPreparationRollsBack()throws Exception{
        db.addTagToMedia(copy.id,"测试","MANUAL",1);
        BatchRunner r=confirmed(null,true);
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
        BatchRunner r=confirmed(null,true);String request=prepared(r);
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
        BatchRunner r=confirmed(null,true);finish(r);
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
        BatchRunner r=confirmed(null,true),other=confirmed(null,true);
        var g=r.s.group(r.batch,keep.id);
        var plan=new BatchPlan(g.plan());var old=r.s.get(r.batch);
        plan.doc.put("keepAll",true);
        assertThrows(IOException.class,()->r.s.save(g,plan));
        assertEquals(1,new BatchPlan(r.s.group(r.batch,keep.id).plan()).trash);
        sql.execSQL("UPDATE review_batch SET revision=revision+1 WHERE id=?",new Object[]{r.batch});
        assertThrows(IOException.class,()->r.execute(old));
        String id=prepared(other);
        assertThrows(IOException.class,()->plan.preflight(r.s,r.s.group(r.batch,keep.id)));
        other.execute(other.s.get(other.batch),()->true);
        assertEquals("PAUSED",other.s.get(other.batch).state());
        assertNull(jobs.summary(id));
        assertEquals(0,db.mediaState(copy.id));
        finish(new BatchRunner(other.s,other.batch,x->{}));
    }

    @Test public void missingOrSubstitutedResourceRollsBackTheEntireClaim()throws Exception{
        var runner=confirmed(null,true);
        var g=runner.s.group(runner.batch,keep.id);
        var plan=new BatchPlan(g.plan());
        sql.execSQL("UPDATE review_resource SET resource='media:invalid' WHERE batch=? AND resource=?",
                new Object[]{runner.batch,"media:"+copy.id});
        assertThrows(IOException.class,()->runner.s.claim(g,plan));
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM review_claim",null));
        assertEquals("READY",runner.s.group(runner.batch,keep.id).state());
        assertEquals(0,db.mediaState(copy.id));
    }

    @Test public void resourcePagesVerifyAllKeysAndRetainInterruptionLocks()throws Exception{
        for(int i=0;i<50;i++)image("first","other"+i+".jpg",i+2,keep.id);
        var runner=confirmed(null,false);
        var g=runner.s.group(runner.batch,keep.id);
        var plan=new BatchPlan(g.plan());
        assertTrue(plan.resources().size()>128);
        runner.s.claim(g,plan);
        runner.s.claim(g,plan);
        assertEquals(plan.resources().size(),DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM review_claim",null));
        sql.execSQL("CREATE TEMP TRIGGER fail_release BEFORE DELETE ON review_claim BEGIN SELECT RAISE(ABORT,'fault'); END");
        assertThrows(android.database.SQLException.class,()->runner.s.complete(g,"完成"));
        assertEquals("CLAIMED",runner.s.group(runner.batch,keep.id).state());
        assertEquals(plan.resources().size(),DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM review_claim",null));
        sql.execSQL("DROP TRIGGER fail_release");
        runner.s.complete(g,"完成");
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM review_claim",null));
    }

    @Test public void exactSubsetAndArchiveSurviveCrashAndTaskCleanup()throws Exception{
        var other=image("third",3,keep.id);
        long tag=db.createTag("低清");
        db.addTagToMedia(copy.id,tag,"MANUAL",1);
        db.addTagToMedia(copy.id,"风景","MANUAL",1);
        db.setFavorite(copy.id,true);db.setRating(copy.id,5);
        long album=db.createAlbum("甲",null,false,null);db.addToAlbum(album,List.of(copy.id));
        assertTrue(new SidecarManager(context,db).exportById(copy.id));
        BatchRunner r=confirmed(List.of(keep.id,copy.id),true);
        BatchStore s=r.s;
        var g=s.group(r.batch,keep.id);
        assertEquals(g.reason(),"READY",g.state());
        assertEquals(3,g.visible());assertEquals(2,g.count());
        var p=new BatchPlan(g.plan());
        assertEquals(1,p.units.size());
        s.claim(g,p);
        String request=BatchRunner.request(g,0);
        BatchMerge.prepare(s,g,p,0,request);
        String payload=r.payload(request);
        assertEquals(0,db.mediaState(copy.id));
        assertEquals(2,db.getTagsForMedia(keep.id).size());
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
        assertEquals(2,receipt.getJSONObject("annotations").getJSONArray("tags").length());
        assertTrue(receipt.getString("xmp").length()>0);
        new FileOperations(context).restore(db.getMedia(copy.id),null);
        assertEquals(2,db.getTagsForMedia(keep.id).size());
    }
    @Test public void mixedGroupKeepsDistinctUnitsAndStacksOnlySurvivors()throws Exception{
        var b=image("first","b.jpg",2,keep.id);
        var b2=image("first","b2.jpg",2,keep.id);
        var c=image("first","c.jpg",3,keep.id);
        db.addTagToMedia(copy.id,"甲","MANUAL",1);
        db.addTagToMedia(b2.id,"乙","MANUAL",1);
        var r=confirmed(null,true);
        var g=r.s.group(r.batch,keep.id);
        assertEquals(g.reason(),"READY",g.state());
        var plan=new BatchPlan(g.plan());
        assertEquals(2,plan.units.size());assertEquals(2,plan.trash);assertEquals(3,plan.survivors.size());
        finish(r);
        assertEquals(1,db.getTagsForMedia(keep.id).size());
        assertEquals(1,db.getTagsForMedia(b.id).size());
        assertEquals(0,db.getTagsForMedia(c.id).size());
        assertTrue(db.getMedia(c.id).stackId>0);
        assertEquals(db.getMedia(c.id).stackId,db.getMedia(b.id).stackId);
    }
    @Test public void retiredAuthorizationsCannotBeReplayedOrRedelivered()throws Exception{
        var r=confirmed(null,true);
        var g=r.s.group(r.batch,keep.id);
        var ticket=r.s.get(r.batch);
        String request=prepared(r);
        String payload=r.payload(request);
        JSONObject old=new JSONObject(payload);
        JSONObject proofs=old.getJSONObject("proofs");
        JSONObject proof=new JSONObject(proofs.getString(""+copy.id));
        proof.put("dedupMode","USER_CONFIRMED_SAME_FRAME");
        proofs.put(""+copy.id,proof.toString());
        sql.execSQL("UPDATE review_action SET payload=? WHERE request=?",new Object[]{old.toString(),request});
        assertThrows(IOException.class,()->r.dispatch(g,request));
        sql.execSQL("UPDATE review_action SET payload=? WHERE request=?",new Object[]{payload,request});
        sql.execSQL("UPDATE review_batch SET rule='{}' WHERE id=?",new Object[]{r.batch});
        assertThrows(IOException.class,()->r.execute(ticket));
        assertThrows(IOException.class,()->r.dispatch(g,request));
        assertNull(jobs.summary(request));
        assertEquals(0,db.mediaState(copy.id));
        assertTrue(new File(copy.path).isFile());
        assertTrue(new File(keep.path).isFile());
    }
    @Test public void upgradeWithAnOutstandingQuickRequestKeepsItsRecoveryProof()throws Exception{
        var r=confirmed(null,true);
        String request=prepared(r);
        jobs.deliver(request,r.payload(request));
        BatchStore.compactIdleSchema(sql);
        assertFalse(jobs.deleteTask(request));
        finish(new BatchRunner(new BatchStore(context),r.batch,t->{}));
        assertEquals(1,db.mediaState(copy.id));
        assertEquals(0,db.mediaState(keep.id));
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM review_claim",null));
    }
    @Test public void changedHashWithSameSizeAndTimeCannotPass()throws Exception{
        var r=confirmed(null,true);
        File file=new File(keep.path);
        FileTime mtime=Files.getLastModifiedTime(file.toPath());
        Files.write(file.toPath(),new byte[]{9,8,7,6});Files.setLastModifiedTime(file.toPath(),mtime);
        r.execute(r.s.get(r.batch));
        assertEquals("FAILED",r.s.group(r.batch,keep.id).state());
        assertEquals(0,db.mediaState(copy.id));
    }
    @Test public void stackOnlyRetainsBothMetadataSetsAndNumbersMoves()throws Exception{
        db.addTagToMedia(copy.id,"副本独有","MANUAL",1);
        BatchRunner r=confirmed(null,false);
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
    private static byte[] expression(int[] pixels){
        var image=android.graphics.Bitmap.createBitmap(pixels,96,96,android.graphics.Bitmap.Config.ARGB_8888);
        try{
            var out=new java.io.ByteArrayOutputStream();
            assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out));
            return out.toByteArray();
        }finally{image.recycle();}
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    public void twelveExpressionDifferencesCannotAuthorizeEvenOneRecycle()throws Exception{
        Map<Long,byte[]> originals=new LinkedHashMap<>();
        int similar=0;
        for(int n=0;n<12;n++){
            int[] pixels=new int[96*96];
            for(int y=0;y<96;y++)for(int x=0;x<96;x++){
                int off=x-48;
                boolean face=off*off+(y-48)*(y-48)<1300;
                int color=face?0xffffe0ba:0xff6384ba+(n<<16)+y/8;
                if(y>=35&&y<=43&&Math.abs(Math.abs(off)-14)<3)color=0xff302c40;
                if(y==61&&Math.abs(off)<9)color=0xffb0434c;
                pixels[y*96+x]=color;
            }
            byte[] first=expression(pixels);
            var fp=new VisualFingerprint(new VisualFingerprint.Frame(96,96,pixels));
            for(int x=43;x<=53;x++)pixels[(62+n%3)*96+x]=0xffb0434c;
            byte[] second=expression(pixels);
            var other=new VisualFingerprint(new VisualFingerprint.Frame(96,96,pixels));
            // Deliberately strong simulated SSCD score with real, differing pixels.
            if(VisualAlignment.copyEvidence(fp.new Lookup().compare(other.summary()),null,.99f))similar++;
            assertFalse(Arrays.equals(first,second));
            var a=image("faces"+n,"a.png",first,0);
            var b=image("faces"+n,"b.png",second,a.id);
            originals.put(a.id,first);originals.put(b.id,second);
        }
        assertEquals(12,similar);
        var q=new QuickStack(new BatchStore(context),SimilarImageClusters.gridQuery(),"scan",null,
                new ArrayList<>(originals.keySet()),v->{});
        assertNull(q.advance(null));
        q.finish(0);
        assertEquals(q.summary(),12,q.stacked);assertEquals(0,q.trashed);assertEquals(0,q.moved);
        for(var entry:originals.entrySet()){
            var m=db.getMedia(entry.getKey());
            assertTrue(m.stackId>0);assertEquals(0,db.mediaState(m.id));
            assertArrayEquals(entry.getValue(),Files.readAllBytes(new File(m.path).toPath()));
        }
    }

    @Test public void selectedGroupsAreFilteredBeforeRestrictingToPickedFiles()throws Exception{
        var diff=image("first","expression.jpg",7,keep.id);
        var other=image("unselected","same.jpg",1,0);
        image("unselected2","same.jpg",1,other.id);
        BatchStore s=new BatchStore(context);
        var query=SimilarImageClusters.gridQuery();
        query.groupFilters(LibraryQuery.EXACT);
        // A and its copy are identical, but their complete group also contains a variation.
        assertThrows(IOException.class,()->s.freeze(query,List.of(keep.id,copy.id),null,"scan"));
        query.groupFilters(LibraryQuery.CROSS|LibraryQuery.NAMED);
        // The two picks have different names and are local. The complete group qualifies.
        var q=new QuickStack(s,query,"scan",null,List.of(keep.id,diff.id),v->{});
        assertNull(q.advance(null));
        q.finish(0);
        assertEquals(q.summary(),1,q.stacked);
        assertEquals(db.getMedia(keep.id).stackId,db.getMedia(diff.id).stackId);
        assertEquals(0,db.getMedia(copy.id).stackId);
        assertEquals(0,db.getMedia(other.id).stackId);
        assertEquals(0,db.mediaState(copy.id));
    }

    @Test public void filenameAndSelectionDoNotExpandToParentOrOldStack()throws Exception{
        var third=image("first","extra.jpg",1,keep.id);
        BatchStore store=new BatchStore(context);
        var q=SimilarImageClusters.gridQuery();
        q.filename="extra";
        assertThrows(IOException.class,()->store.freeze(q,List.of(),null,"scan"));
        var id=store.freeze(q,null,keep.id,"scan");
        assertEquals(List.of(third.id),store.members(store.group(id,keep.id)));
        var unselected=image("first","outside.jpg",1,keep.id);
        new StackRepository(db).group(List.of(third.id,unselected.id),null);
        BatchRunner r=confirmed(List.of(keep.id,third.id),false);
        r.execute(r.s.get(r.batch));
        assertEquals("FAILED",r.s.group(r.batch,keep.id).state());
        assertEquals(0,db.getMedia(keep.id).stackId);
        assertEquals(db.getMedia(third.id).stackId,db.getMedia(unselected.id).stackId);
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT count(*) FROM review_action",null));
        assertEquals(List.of(third.id),store.members(store.group(id,keep.id)));
    }
}
