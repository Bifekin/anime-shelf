package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.hidden.HiddenRepository;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class AssistIntegrityTest {
    final LibraryDatabaseTest f=new LibraryDatabaseTest();
    AssistStore store;
    SQLiteDatabase sql;
    long tag;
    @Before public void setup()throws Exception{
        new ActivitySmokeTest().setup();
        f.setup();sql=f.db.getWritableDatabase();
        store=new AssistStore(f.db);
        tag=f.db.createTag("双马尾");
        if(HiddenPrefs.showHiddenInApp())HiddenRepository.toggleInAppVisibility();
    }
    private AssistStore.Confirmation choice(Models.MediaItem... media){
        return new AssistStore.Confirmation(tag,null,"双马尾",List.of(media));
    }
    static void makePending(SQLiteDatabase db,long id){
        db.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,hidden_path,"
                +"hidden_sidecar_path,volume_key,hidden_at,state,image_key) VALUES(?,'u','p','d','n','h','x','v',1,0,'k')",
                new Object[]{id});
    }

    @Test public void sameLengthReimportVerifiesNewContentBeforeReplacingAnInstalledModel()throws Exception{
        var target=new File(f.directory,"model.onnx");
        var input=new File(f.directory,"input.onnx");
        byte[] bad={3,2,1,0},good={0,1,2,3};
        String sha=StorageAccess.hash(good);
        Files.write(target.toPath(),bad);Files.write(input.toPath(),good);
        assertTrue(AutoTagModel.install(f.context,target,4,sha,null,Uri.fromFile(input),false,()->false,n->{}));
        assertArrayEquals(good,Files.readAllBytes(target.toPath()));
        Files.write(input.toPath(),bad);
        assertThrows(IOException.class,()->AutoTagModel.install(f.context,target,4,sha,null,Uri.fromFile(input),false,()->false,n->{}));
        assertArrayEquals(good,Files.readAllBytes(target.toPath()));
        AtomicBoolean stop=new AtomicBoolean();
        assertFalse(AutoTagModel.install(f.context,target,4,StorageAccess.hash(bad),null,Uri.fromFile(input),
                false,stop::get,n->stop.set(true)));
        assertArrayEquals(good,Files.readAllBytes(target.toPath()));
        assertEquals(0,f.directory.listFiles((dir,name)->name.endsWith(".partial")).length);
    }

    @Test public void noOpBatchDoesNotInvalidateRankOrLibraryAndManualReconfirmationIsProtected()throws Exception{
        var a=f.media("confirmed.png");
        assertEquals(1,store.apply(List.of(choice(a)),"manual"));
        long library=LibrarySchema.readLibraryRevision(sql);
        String stamp=AssistRecommendationCache.revision(sql);
        BulkMetadataEdit.tags(f.db,List.of(a.id),List.of(tag),List.of(),null);
        BulkMetadataEdit.tags(f.db,List.of(a.id),List.of(),List.of(tag+500),null);
        assertEquals(stamp,AssistRecommendationCache.revision(sql));
        assertEquals(library,LibrarySchema.readLibraryRevision(sql));
        assertEquals(1,f.scalar("SELECT revision FROM sidecar_jobs WHERE media_id="+a.id));
        f.db.addTagToMedia(a.id,tag,"MANUAL",1);
        assertTrue(store.lastBatch("manual").tags().isEmpty());
        assertTrue(store.tagsFor(a.id,false).contains(tag));
        BulkMetadataEdit.tags(f.db,List.of(a.id),List.of(),List.of(tag),null);
        assertNotEquals(stamp,AssistRecommendationCache.revision(sql));
        assertNotEquals(library,LibrarySchema.readLibraryRevision(sql));
    }

    @Test public void provenanceOnlyEditDoesNotReorderButConfirmingACandidateDoes()throws Exception{
        var item=f.media("case.png");
        f.db.addTagToMedia(item.id,tag,"IMPORT",1);
        String stamp=AssistRecommendationCache.revision(sql);
        BulkMetadataEdit.tags(f.db,List.of(item.id),List.of(tag),List.of(),null);
        assertEquals(stamp,AssistRecommendationCache.revision(sql));
        assertEquals(1,f.scalar("SELECT COUNT(*) FROM media_tags WHERE source='MANUAL'"));
        sql.execSQL("UPDATE media_tags SET confirmed=0");
        String unconfirmed=AssistRecommendationCache.revision(sql);
        BulkMetadataEdit.tags(f.db,List.of(item.id),List.of(tag),List.of(),null);
        assertNotEquals(unconfirmed,AssistRecommendationCache.revision(sql));
    }

    @Test public void previewAndApplicationRejectHiddenPendingAndReplacedMedia()throws Exception{
        int n=0;
        for(String change:List.of("excluded=1","offline=1","hidden=1","deleted=1","hash='new'","width=23","date_modified=99","pending")){
            var item=f.media("candidate"+(++n)+".png");
            var commands=List.of(choice(item));
            var approved=store.preview(commands,Set.of());
            assertEquals(1,approved.total());
            if(change.equals("pending"))makePending(sql,item.id);
            else sql.execSQL("UPDATE media SET "+change+" WHERE id="+item.id);
            assertTrue(store.reviewImages(List.of(item),tag,null,i->{}).eligible().isEmpty());
            assertTrue(store.summarize(commands).isEmpty());
            assertEquals(0,store.apply(commands,"live"));
            assertThrows(IllegalStateException.class,()->store.apply(approved,"live",null));
            assertEquals(0,f.scalar("SELECT COUNT(*) FROM media_tags WHERE media_id="+item.id));
            assertEquals(0,f.scalar("SELECT COUNT(*) FROM sidecar_jobs WHERE media_id="+item.id+" AND status='PENDING'"));
        }
    }

    @Test public void approvedScopeNeverExpandsAndUndoRequiresExactlyPreviewedRelations()throws Exception{
        var a=f.media("a.png");var b=f.media("b.png");var c=f.media("c.png");
        sql.execSQL("UPDATE media SET excluded=1 WHERE id="+b.id);
        var approved=store.preview(List.of(choice(a,b,c)),Set.of());
        assertEquals(2,approved.total());
        sql.execSQL("UPDATE media SET excluded=0 WHERE id="+b.id);
        assertEquals(2,store.apply(approved,"visit",null));
        assertTrue(store.tagsFor(b.id,false).isEmpty());
        sql.execSQL("UPDATE media SET excluded=1 WHERE id="+c.id);
        var preview=store.lastBatch("visit");
        assertEquals(1,preview.images().size());assertEquals(1,preview.tags().get(0).count());
        sql.execSQL("UPDATE media SET excluded=0 WHERE id="+c.id);
        assertThrows(IllegalStateException.class,()->store.undo(preview,"visit"));
        assertEquals(2,f.scalar("SELECT COUNT(*) FROM media_tags"));
        sql.execSQL("UPDATE media SET hash='new-digest' WHERE id="+c.id);
        assertEquals(1,store.undo(store.lastBatch("visit"),"visit"));
        assertTrue(store.tagsFor(c.id,false).contains(tag));
        assertTrue(store.lastBatch("visit").tags().isEmpty());
        try(var fk=sql.rawQuery("PRAGMA foreign_key_check",null)){assertFalse(fk.moveToFirst());}
    }

    @Test public void newestEmptyBatchDoesNotHidePreviousAndBecomesUndoableAfterRestore()throws Exception{
        var a=f.media("first.png");var b=f.media("second.png");var c=f.media("private.png");
        assertEquals(1,store.apply(List.of(choice(a)),"one"));
        assertEquals(1,store.apply(List.of(choice(b)),"one"));
        assertEquals(1,store.apply(List.of(choice(c)),"two"));
        f.db.softDelete(b.id);
        var earlier=store.lastBatch("one");
        assertEquals(1,earlier.ordinal());assertEquals(a.id,earlier.images().get(0).id);
        assertThrows(IllegalStateException.class,()->store.undo(earlier,"two"));
        assertEquals(1,store.undo(earlier,"one"));
        assertEquals(1,f.scalar("SELECT COUNT(*) FROM assist_added WHERE media_id="+b.id));
        sql.execSQL("UPDATE media SET deleted=0 WHERE id="+b.id);
        assertEquals(2,store.lastBatch("one").ordinal());
        assertEquals(1,store.undo(store.lastBatch("one"),"one"));
        assertTrue(store.tagsFor(c.id,false).contains(tag));
    }

    @Test public void cacheBatchChecksEachRevisionAndVisibilityInsideTheWriteTransaction()throws Exception{
        var entries=new ArrayList<AssistStore.CacheEntry>();
        for(int i=0;i<12;i++){
            var item=f.media("batch"+i+".png");
            entries.add(new AssistStore.CacheEntry(item,"hash"+i,new byte[]{1},new byte[]{2}));
        }
        sql.execSQL("UPDATE media SET hidden=1 WHERE id="+entries.get(0).item().id);
        sql.execSQL("UPDATE media SET hash='replacement' WHERE id="+entries.get(1).item().id);
        sql.execSQL("UPDATE media SET date_modified=43 WHERE id="+entries.get(2).item().id);
        makePending(sql,entries.get(3).item().id);
        store.start("scan","selection");
        boolean[] saved=store.cacheBatch(entries,"scan");
        for(int i=0;i<12;i++)assertEquals(i>=4,saved[i]);
        assertEquals(8,f.scalar("SELECT COUNT(*) FROM "+store.engine.table));
        HiddenRepository.toggleInAppVisibility();
        try{
            assertTrue(store.cacheBatch(entries,"scan")[0]);
            assertFalse(store.cacheBatch(entries,"scan")[3]);
        }finally{HiddenRepository.toggleInAppVisibility();}
        var cached=entries.get(5).item();
        assertNotNull(store.score(cached.id));
        sql.execSQL("UPDATE media SET hash='external' WHERE id="+cached.id);
        assertNull(store.score(cached.id));
        assertArrayEquals(new int[]{1,0},store.counts(List.of(cached.id)));
        assertEquals(1,store.missing(List.of(cached.id)).size());
        assertFalse(store.cacheBatch(entries,"scan")[5]);
        store.pause();
        assertArrayEquals(new boolean[12],store.cacheBatch(entries,"scan"));
    }

    private String selection(int n)throws Exception{
        byte[] data=new byte[]{8,4,6,5};
        var warm=f.media("object.jpg");
        store.start("warm","seed");
        assertTrue(store.cache(warm,StorageAccess.hash(data),new byte[]{1},new byte[]{2},"warm"));
        store.finish("warm","DONE","");
        ArrayList<Long> ids=new ArrayList<>();
        sql.beginTransaction();
        try{
            for(int i=0;i<n;i++){
                var m=f.media("item-"+i+".png");Files.write(Path.of(m.path),data);
                sql.execSQL("UPDATE media SET size=? WHERE id=?",new Object[]{data.length,m.id});
                ids.add(m.id);
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        return store.engine.request(AssistScanService.selection(SelectionStore.save(f.context,ids)));
    }

    @Test public void producerFailurePauseAndRetryAccountForEveryImage()throws Exception{
        var host=Robolectric.buildService(AssistScanService.class).create();
        var lock=ScanWakeLock.acquire(f.context,"Integrity");
        try{
            String spec=selection(1000);
            for(String mode:List.of("fault","pause","oneProducer","resume","cache")){
                store.start(mode,spec);
                AtomicInteger errors=new AtomicInteger();
                var coverage=new AssistScanService.Coverage();
                host.get().process(store,spec,mode,()->{
                    if(mode.equals("pause"))return coverage.enqueued.get()>=6;
                    if((mode.equals("fault")||mode.equals("oneProducer"))&&Thread.currentThread().getName().startsWith("AssistScan-Prefetch")){
                        for(var frame:Thread.currentThread().getStackTrace())if(frame.getMethodName().equals("prepareItem")
                                &&(errors.incrementAndGet()==1||mode.equals("fault")))
                            throw new OutOfMemoryError("injected without allocating memory");
                    }
                    return false;
                },coverage,lock);
                assertEquals(1000,coverage.cached+coverage.committed+coverage.failed+coverage.interrupted());
                String state=coverage.state();
                if(mode.equals("fault")||mode.equals("oneProducer")){
                    assertTrue(errors.get()>0);assertEquals("ERROR",state);
                    assertTrue(coverage.failed>0);assertTrue(coverage.interrupted()>0);
                }else if(mode.equals("pause")){
                    assertNotEquals("DONE",state);assertTrue(coverage.interrupted()>0);
                }else{
                    assertEquals(coverage.summary(),"DONE",state);
                    assertEquals(coverage.enqueued.get(),coverage.taken);assertEquals(coverage.taken,coverage.committed);
                    assertEquals(1000,store.attempt(mode).done);assertEquals(1000,coverage.verified);
                    if(mode.equals("cache"))assertEquals(0,coverage.committed);
                }
                store.finish(mode,mode.equals("pause")?"PAUSED":state,coverage.summary());
                System.out.println("MODEL125 "+mode+" "+state+" total="+coverage.total+" cached="+coverage.cached+
                        " enqueued="+coverage.enqueued+" taken="+coverage.taken+" committed="+coverage.committed+
                        " failed="+coverage.failed+" interrupted="+coverage.interrupted());
            }
        }finally{lock.release();host.destroy();}
    }

    @Test public void failedTailWriteCannotReportDone()throws Exception{
        var host=Robolectric.buildService(AssistScanService.class).create();
        var lock=ScanWakeLock.acquire(f.context,"Tail");
        try{
            String spec=selection(5);
            store.start("tail",spec);
            sql.execSQL("CREATE TEMP TRIGGER fail_tail BEFORE INSERT ON "+store.engine.table+
                    " BEGIN SELECT RAISE(ABORT,'tail rejected'); END");
            var result=new AssistScanService.Coverage();
            assertThrows(RuntimeException.class,()->host.get().process(store,spec,"tail",()->false,result,lock));
            assertEquals("ERROR",result.state());assertEquals(0,result.committed);
            assertEquals(5,result.failed+result.interrupted());
            assertEquals(0,store.attempt("tail").done);
        }finally{lock.release();host.destroy();}
    }
}
