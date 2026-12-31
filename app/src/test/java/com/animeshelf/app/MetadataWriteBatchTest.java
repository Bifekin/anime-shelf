package com.animeshelf.app;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MetadataWriteBatchTest {
    LibraryDatabaseTest f;SQLiteDatabase sql;
    @Before public void setup()throws Exception{f=new LibraryDatabaseTest();f.setup();sql=f.db.getWritableDatabase();MetadataWriteService.running=false;}
    List<Long> images(int count)throws Exception{List<Long> ids=new ArrayList<>();sql.beginTransaction();try{for(int n=0;n<count;n++)ids.add(f.media("write-"+n+".png").id);sql.setTransactionSuccessful();}finally{sql.endTransaction();}return ids;}
    File xmp(long id){return new File(f.directory,SidecarManager.baseName(f.db.getMedia(id).name)+".xmp");}
    @Test public void equalSizeAndTimestampDoNotAuthorizeBulkReplacement()throws Exception{
        List<Long> ids=images(24);
        byte[] before=XmpCodec.write(null,List.of("图甲"),3,false);
        byte[] changed=XmpCodec.write(null,List.of("图乙"),3,false);
        assertEquals(before.length,changed.length);
        for(long id:ids){
            Files.write(xmp(id).toPath(),before);
            new SidecarManager(f.context,f.db).acceptCurrentExternal(id);
        }
        BulkMetadataEdit.value(f.db,ids,5,null,null);
        var batch=new MetadataWriteBatch(f.context);
        long run=batch.create(ids,false).id;
        long[] competing={-1};
        batch.writer=new SidecarManager(f.context,f.db,true);
        batch.writer.afterWrite=()->{
            if(competing[0]!=-1)return;
            try{
                for(long id:ids){
                    Path file=xmp(id).toPath();
                    if(!Arrays.equals(before,Files.readAllBytes(file)))continue;
                    var time=Files.getLastModifiedTime(file);
                    Files.write(file,changed);Files.setLastModifiedTime(file,time);
                    assertEquals(time,Files.getLastModifiedTime(file));
                    competing[0]=id;return;
                }
            }catch(IOException e){throw new AssertionError(e);}
        };
        var result=batch.run(run,null);
        assertEquals(23,result.saved);assertEquals(1,result.failed);
        assertEquals("CONFLICT",f.state(competing[0]));
        assertArrayEquals(changed,Files.readAllBytes(xmp(competing[0]).toPath()));
    }

    @Test public void saveFeedbackDistinguishesCompletePartialAndPaused(){
        MetadataWriteBatch.Run run=new MetadataWriteBatch.Run();
        run.status="COMPLETED";run.saved=run.total=5;
        assertEquals("元数据已保存",MetadataWriteService.outcome(run));
        run.processed=5;run.saved=3;run.failed=1;
        assertEquals("部分保存 3/5 张，失败 1 张，跳过 1 张",MetadataWriteService.outcome(run));
        assertTrue(MetadataWriteService.progressText(run).contains("跳过 1 张 · 失败 1 张"));
        run.failed=2;
        assertEquals("部分保存 3/5 张，失败 2 张",MetadataWriteService.outcome(run));
        run.saved=run.failed=0;
        assertEquals("元数据保存 · 全部跳过 5 张",MetadataWriteService.outcome(run));
        run.status="PAUSED";
        assertEquals("元数据保存已暂停",MetadataWriteService.outcome(run));
    }
    @Test @Config(sdk=34) public void everyPolicyFreezesPreviewBeyondDetailLimitAndRejectsEmptySelections()throws Exception{
        var batch=new MetadataWriteBatch(f.context);
        var ids=images(302);
        sql.execSQL("INSERT OR REPLACE INTO sidecar_jobs(media_id,status) SELECT id,'CONFLICT' FROM media");
        for(int size:new int[]{0,1,299,300,301}){
            var chosen=ids.subList(0,size);
            for(int policy=2;policy<=5;policy++){
                int mode=policy;
                var frozen=ConflictSelection.preview(batch,chosen,mode==MetadataWriteBatch.CONFLICT_MERGE);
                assertEquals(size,frozen.entries.size());
                assertEquals(mode==4?Math.min(size,300):0,frozen.inspected);
                if(size==0){
                    assertThrows(IllegalStateException.class,()->batch.startConflicts(frozen,mode));
                    continue;
                }
                var run=batch.startConflicts(frozen,mode);
                assertEquals(size,run.total);
                assertEquals(size,f.scalar("SELECT COUNT(*) FROM metadata_conflict_guards WHERE proof IS NOT NULL"));
                assertEquals(0,f.scalar("SELECT COUNT(*) FROM metadata_save_items WHERE media_id="+ids.get(size)));
                batch.cancel(run.id);
            }
        }
    }

    @Test public void confirmationCannotShiftToNewConflictsOrChangedFilesOnResume()throws Exception{
        var batch=new MetadataWriteBatch(f.context);
        var ids=images(7);
        byte[] original=XmpCodec.write(null,List.of("first"),4,true);
        byte[] changed=XmpCodec.write(null,List.of("other"),4,true);
        for(int mode=2;mode<=5;mode++){
            for(long id:ids){
                f.db.setRating(id,1);
                Files.write(xmp(id).toPath(),original);
                Files.deleteIfExists(new File(f.directory,f.db.getMedia(id).name+".xmp").toPath());
            }
            sql.execSQL("UPDATE media SET excluded=0");
            sql.execSQL("UPDATE sidecar_jobs SET status=CASE WHEN media_id=? THEN 'SAVED' ELSE 'CONFLICT' END",new Object[]{ids.get(6)});
            var frozen=ConflictSelection.preview(batch,null,mode==4);
            assertEquals(6,frozen.entries.size());
            sql.execSQL("UPDATE sidecar_jobs SET status=CASE WHEN media_id=? THEN 'SAVED' ELSE 'CONFLICT' END",new Object[]{ids.get(0)});
            var run=batch.startConflicts(frozen,mode);
            assertEquals(6,run.total);
            assertEquals(0,f.scalar("SELECT COUNT(*) FROM metadata_save_items WHERE media_id="+ids.get(6)));
            f.db.addTagToMedia(ids.get(1),"new"+mode,"MANUAL",1);
            sql.execSQL("UPDATE sidecar_jobs SET status='CONFLICT' WHERE media_id=?",new Object[]{ids.get(1)});
            Files.write(xmp(ids.get(2)).toPath(),changed);
            Files.write(new File(f.directory,f.db.getMedia(ids.get(3)).name+".xmp").toPath(),original);
            sql.execSQL("UPDATE media SET excluded=1 WHERE id=?",new Object[]{ids.get(4)});
            run=new MetadataWriteBatch(f.context).run(run.id,null);
            assertEquals(6,run.processed);
            assertEquals(1,run.saved);
            assertEquals(0,run.failed);
            assertEquals(5,f.scalar("SELECT COUNT(*) FROM metadata_save_items WHERE status='SKIPPED'"));
            assertTrue(MetadataWriteService.outcome(run).contains("跳过待核对 5"));
            for(int n:new int[]{0,1,2,3,4,6}){
                assertEquals(1,f.db.getMedia(ids.get(n)).rating);
                assertArrayEquals(n==2?changed:original,Files.readAllBytes(xmp(ids.get(n)).toPath()));
            }
        }
    }

    @Test public void externalConflictBatchCoversEveryPageAndLeavesOrdinaryPendingItems()throws Exception{
        List<Long> ids=images(MetadataWriteBatch.PAGE+2);
        long pending=ids.remove(ids.size()-1);
        byte[] external=XmpCodec.write(null,Collections.singletonList("外部"),2,true);
        for(long id:ids){
            f.db.setRating(id,5);
            if(id!=ids.get(0))Files.write(xmp(id).toPath(),external);
            sql.execSQL("UPDATE sidecar_jobs SET status='CONFLICT' WHERE media_id=?",new Object[]{id});
        }
        f.db.setRating(pending,4);
        MetadataWriteBatch batch=new MetadataWriteBatch(f.context);
        // Test reuse across page boundaries within one TTL. RestoreReaderTest covers
        // the 2999/3000 ms boundary independently of host filesystem speed.
        var elapsed=new java.util.concurrent.atomic.AtomicLong();
        batch.writer=new SidecarManager(f.context,f.db,true);
        batch.writer.restoreReader=new RestoreSidecars(batch.writer,()->elapsed.getAndAdd(10));
        MetadataWriteBatch.Run run=batch.createConflicts(true);
        assertTrue(run.external());
        assertEquals(ids.size(),run.total);
        run=batch.run(run.id,null);
        assertEquals(ids.size(),run.saved);
        assertEquals(1,batch.directoryListings);
        assertEquals(0,f.db.getMedia(ids.get(0)).rating);
        assertEquals(2,f.db.getMedia(ids.get(ids.size()-1)).rating);
        assertEquals("PENDING",f.state(pending));
        assertFalse(xmp(pending).exists());
        assertArrayEquals(external,Files.readAllBytes(xmp(ids.get(1)).toPath()));
    }
    @Test public void failedBatchCounterCommitCannotStrandPartialAdoption()throws Exception{
        long id=f.media("partial.png").id;
        f.db.setRating(id,2);
        f.db.addTagToMedia(id,"尚未写入","MANUAL",1);
        byte[] raw=("<rdf:RDF xmlns:rdf='"+XmpCodec.RDF+"'><rdf:Description xmlns:xmp='"
                +XmpCodec.XMP+"' xmp:Rating='4'/></rdf:RDF>").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(xmp(id).toPath(),raw);
        for(int policy:new int[]{MetadataWriteBatch.CONFLICT_EXTERNAL,MetadataWriteBatch.CONFLICT_EXTERNAL_SKIP_DELETED}){
            f.db.setRating(id,2);
            sql.execSQL("UPDATE sidecar_jobs SET status='CONFLICT' WHERE media_id=?",new Object[]{id});
            var batch=new MetadataWriteBatch(f.context);
            long run=batch.createConflicts(List.of(id),policy).id;
            // Simulate failure after the item UPDATE, before the run UPDATE can commit.
            sql.execSQL("CREATE TRIGGER interrupt_counter BEFORE UPDATE OF processed ON metadata_save_runs "
                    +"WHEN NEW.processed>OLD.processed BEGIN SELECT RAISE(ABORT,'interrupted counter'); END");
            try {
                assertThrows(android.database.sqlite.SQLiteException.class,()->batch.run(run,null));
            } finally { sql.execSQL("DROP TRIGGER interrupt_counter"); }
            assertEquals("PAUSED",batch.get(run).status);
            assertEquals(0,batch.get(run).processed);
            assertEquals(1,f.scalar("SELECT COUNT(*) FROM metadata_save_items WHERE status='PENDING'"));
            String interrupted=f.state(id);
            int ratingBeforeRetry=f.db.getMedia(id).rating;
            var retry=new MetadataWriteBatch(f.context).run(run,null);
            assertEquals("COMPLETED",retry.status);
            assertEquals("a committed import must not become a failed conflict on resume",0,retry.failed);
            assertEquals("CONFLICT",interrupted);
            assertEquals(2,ratingBeforeRetry);
            assertEquals(1,retry.saved);
            assertEquals(1,retry.processed);
            assertEquals(4,f.db.getMedia(id).rating);
            assertEquals("PENDING",f.state(id));
            assertEquals(1,f.db.getTagsForMedia(id).size());
            assertArrayEquals(raw,Files.readAllBytes(xmp(id).toPath()));
        }
    }

    @Test public void resumedPartialAdoptionDoesNotReplayAlreadyCountedItems()throws Exception{
        var ids=images(2);
        byte[] raw=("<rdf:RDF xmlns:rdf='"+XmpCodec.RDF+"'><rdf:Description xmlns:xmp='"
                +XmpCodec.XMP+"' xmp:Rating='4'/></rdf:RDF>").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        for(long id:ids) {
            f.db.setFavorite(id,true);
            Files.write(xmp(id).toPath(),raw);
            sql.execSQL("UPDATE sidecar_jobs SET status='CONFLICT' WHERE media_id=?",new Object[]{id});
        }
        var batch=new MetadataWriteBatch(f.context);
        long run=batch.createConflicts(true).id;
        batch.afterItem=()->{throw new AssertionError("power loss after commit");};
        assertThrows(AssertionError.class,()->batch.run(run,null));
        assertEquals(1,batch.get(run).processed);
        assertEquals("PENDING",f.state(ids.get(0)));
        f.db.setRating(ids.get(0),5);
        f.db.close();
        var singleton=AppDatabase.class.getDeclaredField("INSTANCE");
        singleton.setAccessible(true);
        singleton.set(null,null);
        f.db=AppDatabase.get(f.context);
        sql=f.db.getWritableDatabase();
        var resumed=new MetadataWriteBatch(f.context);
        int[] calls={0};
        resumed.afterItem=()->calls[0]++;
        var result=resumed.run(run,null);
        assertEquals(1,calls[0]);
        assertEquals(2,result.processed);
        assertEquals(2,result.saved);
        assertEquals(0,result.failed);
        assertEquals(5,f.db.getMedia(ids.get(0)).rating);
        assertEquals(4,f.db.getMedia(ids.get(1)).rating);
        for(long id:ids) assertEquals("PENDING",f.state(id));
        assertEquals(2,resumed.run(resumed.create(null,false).id,null).saved);
        for(long id:ids) assertTrue(XmpCodec.read(Files.readAllBytes(xmp(id).toPath())).favorite);
    }

    @Test public void libraryConflictBatchLeavesDisagreeingSharedSidecarsForIndividualReview()throws Exception{
        long sharedA=f.media("same.jpg").id,sharedB=f.media("same.png").id;
        long normal=f.media("independent.png").id;
        byte[] external=XmpCodec.write(null,Collections.emptyList(),1,false);
        for(long id:new long[]{sharedA,sharedB,normal}){
            f.db.setRating(id,id==sharedA?3:4);
            Files.write(xmp(id).toPath(),external);
            sql.execSQL("UPDATE sidecar_jobs SET status='CONFLICT' WHERE media_id=?",new Object[]{id});
        }
        MetadataWriteBatch batch=new MetadataWriteBatch(f.context);
        MetadataWriteBatch.Run run=batch.run(batch.createConflicts(false).id,null);
        assertEquals(1,run.saved);
        assertEquals(2,run.failed);
        assertEquals("CONFLICT",f.state(sharedA));
        assertEquals("CONFLICT",f.state(sharedB));
        assertArrayEquals(external,Files.readAllBytes(xmp(sharedA).toPath()));
        assertEquals(Integer.valueOf(4),XmpCodec.read(Files.readAllBytes(xmp(normal).toPath())).rating);
    }
    @Test public void moreThanTwoPagesSaveOnceWithOneDirectoryListingAndWarmScanSkipsContents()throws Exception{
        List<Long> ids=images(260);BulkMetadataEdit.value(f.db,ids,4,null,null);TagDraft draft=TagDraft.load(f.db,ids);draft.add("批量角色");assertEquals(260,draft.commit(f.context,null));
        MetadataWriteBatch batch=new MetadataWriteBatch(f.context);MetadataWriteBatch.Run run=batch.run(batch.create(null,false).id,null);assertEquals("COMPLETED",run.status);assertEquals(260,run.saved);assertEquals(0,run.failed);assertEquals(1,batch.directoryListings);
        for(long id:ids){XmpCodec.Data data=XmpCodec.read(Files.readAllBytes(xmp(id).toPath()));assertTrue(data.tags.contains("批量角色"));assertEquals(Integer.valueOf(4),data.rating);assertEquals(1000,f.db.getMedia(id).dateModified);}
        MediaScanner scan=new MediaScanner(f.context,f.db);scan.scanMetadata(new MediaScanner.Callback(){public void onProgress(int n,int total){}public void onDone(int n){}public void onError(String s){fail(s);}});assertEquals(0,scan.metadataSidecarReads);
    }
    @Test public void pauseAndDatabaseReopenResumeRemainingAndLeaveNewEditsPending()throws Exception{
        List<Long> ids=images(9);BulkMetadataEdit.value(f.db,ids,3,null,null);MetadataWriteBatch batch=new MetadataWriteBatch(f.context);long runId=batch.create(null,false).id;
        int[] done={0};batch.afterItem=()->done[0]++;MetadataWriteBatch.Run paused=batch.run(runId,new MetadataWriteBatch.Progress(){public boolean stopped(){return done[0]==3;}public void update(MetadataWriteBatch.Run r){}});assertEquals("PAUSED",paused.status);assertEquals(3,paused.saved);
        File first=xmp(ids.get(0));byte[] previous=Files.readAllBytes(first.toPath());f.db.setRating(ids.get(0),5);
        f.db.close();java.lang.reflect.Field singleton=AppDatabase.class.getDeclaredField("INSTANCE");singleton.setAccessible(true);singleton.set(null,null);f.db=AppDatabase.get(f.context);
        MetadataWriteBatch resumed=new MetadataWriteBatch(f.context);int[] resumedCount={0};resumed.afterItem=()->resumedCount[0]++;MetadataWriteBatch.Run result=resumed.run(runId,null);
        assertEquals(6,resumedCount[0]);assertEquals(9,result.saved);assertEquals("COMPLETED",result.status);assertArrayEquals(previous,Files.readAllBytes(first.toPath()));assertEquals("PENDING",f.state(ids.get(0)));
        MetadataSave.Result next=MetadataSave.saveAll(f.context,null);assertEquals(1,next.total);assertEquals(1,next.saved);assertEquals(Integer.valueOf(5),XmpCodec.read(Files.readAllBytes(first.toPath())).rating);
    }
    @Test public void committedFileReceiptRecoversWithoutRewritingAndPreservesLaterRevision()throws Exception{
        long id=images(1).get(0);f.db.setRating(id,2);SidecarManager interrupted=new SidecarManager(f.context,f.db);interrupted.afterWrite=()->{throw new RuntimeException("simulated process interruption");};assertFalse(interrupted.exportById(id));assertEquals(1,f.scalar("SELECT COUNT(*) FROM sidecar_receipts"));
        File file=xmp(id);assertTrue(file.setLastModified(1700000000000L));SidecarManager recovery=new SidecarManager(f.context,f.db);int[] rewrites={0};recovery.afterWrite=()->rewrites[0]++;assertTrue(recovery.exportById(id));assertEquals(0,rewrites[0]);assertEquals(1700000000000L,file.lastModified());assertEquals("SAVED",f.state(id));
        f.db.setRating(id,3);assertFalse(interrupted.exportById(id));f.db.setRating(id,5);assertTrue(new SidecarManager(f.context,f.db).exportById(id));assertEquals(Integer.valueOf(5),XmpCodec.read(Files.readAllBytes(file.toPath())).rating);assertEquals(0,f.scalar("SELECT COUNT(*) FROM sidecar_receipts"));
    }
    @Test public void receiptCannotAdoptAnExternalReplacement()throws Exception{
        long id=images(1).get(0);f.db.setRating(id,2);SidecarManager manager=new SidecarManager(f.context,f.db);assertTrue(manager.exportById(id));f.db.setRating(id,3);manager.afterWrite=()->{throw new RuntimeException("interrupted");};assertFalse(manager.exportById(id));byte[] external=XmpCodec.write(null,Collections.singletonList("其他应用"),1,true);Files.write(xmp(id).toPath(),external);
        assertFalse(new SidecarManager(f.context,f.db).exportById(id));assertEquals("CONFLICT",f.state(id));assertArrayEquals(external,Files.readAllBytes(xmp(id).toPath()));assertEquals(3,f.db.getMedia(id).rating);
    }
    @Test public void externalChangeAfterConflictCheckIsRejectedBeforeBackupOrOverwrite()throws Exception{
        long id=images(1).get(0);File file=xmp(id);byte[] old=XmpCodec.write(null,Collections.singletonList("之前"),1,false),external=XmpCodec.write(null,Collections.singletonList("外部新改动"),2,false);Files.write(file.toPath(),external);
        StorageAccess access=new StorageAccess(f.context);try{access.saveChecked(new StorageAccess.Ref(null,f.directory),file.getName(),new StorageAccess.Ref(null,file),XmpCodec.write(null,Collections.emptyList(),5,true),old);fail("Must reject a stale original");}catch(SidecarManager.Conflict expected){}
        assertArrayEquals(external,Files.readAllBytes(file.toPath()));
    }
    @Test public void partialFileJournalRestoresBeforeRetryAndDoesNotScanOtherJournals()throws Exception{
        long id=images(1).get(0);f.db.setRating(id,1);SidecarManager manager=new SidecarManager(f.context,f.db);assertTrue(manager.exportById(id));byte[] old=Files.readAllBytes(xmp(id).toPath());f.db.setRating(id,5);
        StorageAccess access=new StorageAccess(f.context);
        StorageAccess.Ref dir=new StorageAccess.Ref(null,f.directory);
        String key=StorageAccess.hash((dir.token()+"/write-0.xmp").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] intended=XmpCodec.write(old,List.of("新内容"),5,false);
        SidecarWriteJournal.prepare(new File(access.journalDir(),key+".json"),new StorageAccess.Ref(null,xmp(id)),old,intended);
        Files.write(xmp(id).toPath(),Arrays.copyOf(intended,64));
        File unrelated=new File(access.journalDir(),"unrelated.json");
        Files.write(unrelated.toPath(),new byte[]{1,2});
        assertTrue(new SidecarManager(f.context,f.db).exportById(id));assertEquals(Integer.valueOf(5),XmpCodec.read(Files.readAllBytes(xmp(id).toPath())).rating);assertTrue(unrelated.exists());assertFalse(new File(access.journalDir(),key+".json").exists());
    }
    @Test public void failuresDoNotLoopAndNewChangesAreOutsideTheCurrentSnapshot()throws Exception{
        List<Long> ids=images(4);f.db.setRating(ids.get(0),1);f.db.setRating(ids.get(1),1);f.db.setRating(ids.get(2),1);sql.execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{ids.get(1)});sql.execSQL("INSERT INTO file_journal(media_id,status) VALUES(?,'STAGING')",new Object[]{ids.get(2)});
        MetadataWriteBatch batch=new MetadataWriteBatch(f.context);long run=batch.create(null,false).id;batch.afterItem=()->f.db.setRating(ids.get(3),4);MetadataWriteBatch.Run result=batch.run(run,null);assertEquals(3,result.processed);assertEquals(1,result.saved);assertEquals(2,result.failed);assertEquals("FAILED",f.state(ids.get(1)));assertEquals("WAITING_FILE",f.state(ids.get(2)));assertFalse(xmp(ids.get(3)).exists());assertEquals("PENDING",f.state(ids.get(3)));
    }
    @Test public void explicitForcedSelectionWritesEvenWhenJobWasPreviouslySaved()throws Exception{
        long id=images(1).get(0);f.db.setRating(id,5);assertTrue(new SidecarManager(f.context,f.db).exportById(id));Files.write(xmp(id).toPath(),XmpCodec.write(null,Collections.singleton("外部"),1,false));MetadataWriteBatch batch=new MetadataWriteBatch(f.context);MetadataWriteBatch.Run result=batch.run(batch.create(Collections.singletonList(id),true).id,null);assertEquals(1,result.saved);assertEquals(Integer.valueOf(5),XmpCodec.read(Files.readAllBytes(xmp(id).toPath())).rating);
    }
    @Test public void savedJobAfterInterruptedQueueBookkeepingIsAcknowledgedWithoutWrite()throws Exception{
        long id=images(1).get(0);f.db.setRating(id,2);MetadataWriteBatch batch=new MetadataWriteBatch(f.context);long run=batch.create(null,false).id;assertTrue(new SidecarManager(f.context,f.db).exportById(id));File file=xmp(id);assertTrue(file.setLastModified(1700000000000L));MetadataWriteBatch.Run done=batch.run(run,null);assertEquals(1,done.saved);assertEquals(1700000000000L,file.lastModified());
    }
    @Test public void abruptProcessLossBetweenFileAndDatabaseCommitResumesFromDurableReceipt()throws Exception{
        long id=images(1).get(0);f.db.setRating(id,4);MetadataWriteBatch killed=new MetadataWriteBatch(f.context);long run=killed.create(null,false).id;killed.writer=new SidecarManager(f.context,f.db,true);killed.writer.afterWrite=()->{throw new AssertionError("simulated abrupt process loss");};
        try{killed.run(run,null);fail("Must interrupt before database commit");}catch(AssertionError expected){assertEquals("simulated abrupt process loss",expected.getMessage());}
        assertEquals("RUNNING",killed.get(run).status);assertEquals(0,killed.get(run).processed);assertEquals(1,f.scalar("SELECT COUNT(*) FROM sidecar_receipts"));File file=xmp(id);assertTrue(file.setLastModified(1700000000000L));
        f.db.close();java.lang.reflect.Field singleton=AppDatabase.class.getDeclaredField("INSTANCE");singleton.setAccessible(true);singleton.set(null,null);f.db=AppDatabase.get(f.context);MetadataWriteBatch restarted=new MetadataWriteBatch(f.context);MetadataWriteBatch.Run completed=restarted.run(run,null);
        assertEquals("COMPLETED",completed.status);assertEquals(1,completed.saved);assertEquals(1700000000000L,file.lastModified());assertEquals("SAVED",f.state(id));assertEquals(0,f.scalar("SELECT COUNT(*) FROM sidecar_receipts"));
    }
    @Test public void batchCannotCrossLibraryRestoreEpochOrReplaceAnActiveSelection()throws Exception{
        List<Long> ids=images(2);BulkMetadataEdit.value(f.db,ids,2,null,null);MetadataWriteBatch batch=new MetadataWriteBatch(f.context);long run=batch.create(null,false).id;assertEquals(run,batch.create(null,false).id);try{batch.create(ids,true);fail("Active selection must not be silently replaced");}catch(IllegalStateException expected){}
        FileJobs.invalidateLibrary(f.context);assertEquals("INVALIDATED",batch.run(run,null).status);assertFalse(xmp(ids.get(0)).exists());
    }
    @Test public void bulkTagChangesDirtyOnlyChangedImagesOnceAndNoOpDoesNotDirtyAgain()throws Exception{
        List<Long> ids=images(3);long a=f.db.createTag("A"),b=f.db.createTag("B");f.db.addTagToMedia(ids.get(0),a,"MANUAL",1);sql.execSQL("UPDATE sidecar_jobs SET revision=0,status='SAVED'");
        synchronized(SidecarManager.LOCK){BulkMetadataEdit.tags(f.db,ids,Arrays.asList(a,b),Collections.emptyList(),null);}
        assertEquals(3,f.scalar("SELECT COUNT(*) FROM sidecar_jobs WHERE revision=1 AND status='PENDING'"));assertEquals(2,f.scalar("SELECT use_count FROM tag_usage WHERE tag_id="+a));assertEquals(3,f.scalar("SELECT use_count FROM tag_usage WHERE tag_id="+b));
        BulkMetadataEdit.tags(f.db,ids,Arrays.asList(a,b),Collections.emptyList(),null);assertEquals(3,f.scalar("SELECT COUNT(*) FROM sidecar_jobs WHERE revision=1"));assertEquals(0,f.scalar("SELECT COUNT(*) FROM edit_history"));
    }
    @Test public void failingLateDraftRollsBackNewTagsRelationshipsQueueAndImportGuard()throws Exception{
        List<Long> ids=images(140);sql.execSQL("CREATE TRIGGER fail_last_tag BEFORE INSERT ON media_tags WHEN NEW.media_id="+ids.get(139)+" BEGIN SELECT RAISE(ABORT,'injected storage failure'); END");TagDraft draft=TagDraft.load(f.db,ids);draft.add("不能部分保存");try{draft.commit(f.context,null);fail("Draft must be atomic");}catch(android.database.sqlite.SQLiteException expected){}
        assertEquals(0,f.scalar("SELECT COUNT(*) FROM media_tags"));assertEquals(0,f.scalar("SELECT COUNT(*) FROM tags"));assertEquals(0,f.scalar("SELECT COUNT(*) FROM sidecar_jobs"));assertEquals(0,f.scalar("SELECT value FROM library_settings WHERE key='sync_import'"));sql.execSQL("DROP TRIGGER fail_last_tag");assertEquals(140,draft.commit(f.context,null));
    }
    @Test public void metadataStatusThousandItemBatchUpdatesInPlaceAndStopsPollingWhenPaused()throws Exception{
        List<Long> ids=images(1000);
        BulkMetadataEdit.value(f.db,ids,4,null,null);
        // Mark item #20 as CONFLICT for conflict-review scroll stability check
        sql.execSQL("UPDATE sidecar_jobs SET status='CONFLICT',error='外部文件已修改' WHERE media_id=?",new Object[]{ids.get(20)});
        MetadataWriteBatch batch=new MetadataWriteBatch(f.context);
        MetadataWriteBatch.Run run=batch.create(null,false);
        assertEquals(1000,run.total);

        MetadataWriteService.running=true;
        try(org.robolectric.android.controller.ActivityController<MetadataStatusActivity> host=
                    Robolectric.buildActivity(MetadataStatusActivity.class).setup().visible()){
            MetadataStatusActivity activity=host.get();
            ActivitySmokeTest.drain();
            ActivitySmokeTest.drain();

            assertEquals("待保存 1000 张",activity.summary.getText().toString());
            assertEquals(100,activity.rowSlots.size());
            assertEquals(100,activity.rowViewsCreated);
            assertTrue("Active running batch must schedule periodic poll",activity.handler.hasCallbacks(activity.poll));

            // Simulate user scrolling down to inspect conflict item #20
            activity.scroll.setScrollY(480);
            android.view.View conflictViewBefore=activity.rowSlots.get(20).itemView;

            // Simulate progress advancing and ONLY row #5 changing status to FAILED
            sql.execSQL("UPDATE metadata_save_runs SET processed=150,saved=149,failed=1 WHERE id=?",new Object[]{run.id});
            sql.execSQL("UPDATE sidecar_jobs SET status='FAILED',error='写入权限受限' WHERE media_id=?",new Object[]{ids.get(5)});
            int createdBefore=activity.rowViewsCreated;
            int updatedBefore=activity.rowViewsUpdated;

            activity.loadProgress(false);
            ActivitySmokeTest.drain();
            ActivitySmokeTest.drain();

            assertTrue("Progress note must reflect updated processed count",
                    activity.runNote.getText().toString().contains("150 / 1000"));
            assertEquals("Existing row views must be reused without recreating 100 rows",
                    createdBefore,activity.rowViewsCreated);
            assertEquals("Only the single changed row should be rebound in-place",
                    updatedBefore+1,activity.rowViewsUpdated);
            assertSame("Conflict row view instance must stay intact",
                    conflictViewBefore,activity.rowSlots.get(20).itemView);
            assertEquals("Scroll position must not jump while inspecting conflicts",
                    480,activity.scroll.getScrollY());
            assertTrue(activity.rowSlots.get(5).detailView.getText().toString().contains("保存失败"));

            // Now pause the batch: batch is still active (PAUSED), but service is no longer running
            sql.execSQL("UPDATE metadata_save_runs SET status='PAUSED' WHERE id=?",new Object[]{run.id});
            MetadataWriteService.running=false;
            activity.loadProgress(false);
            ActivitySmokeTest.drain();
            ActivitySmokeTest.drain();

            assertFalse("Paused batch must stop periodic polling",activity.handler.hasCallbacks(activity.poll));
            int progressQueriesAtPause=activity.progressQueries;
            int rowQueriesAtPause=activity.rowQueries;
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(5,java.util.concurrent.TimeUnit.SECONDS);
            ActivitySmokeTest.drain();
            assertEquals("Paused screen must not execute periodic progress queries",
                    progressQueriesAtPause,activity.progressQueries);
            assertEquals("Paused screen must not execute periodic row queries",
                    rowQueriesAtPause,activity.rowQueries);
        }finally{
            MetadataWriteService.running=false;
        }
    }
}
