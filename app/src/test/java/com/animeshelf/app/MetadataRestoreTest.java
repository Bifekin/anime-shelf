package com.animeshelf.app;

import static org.junit.Assert.*;

import android.content.Intent;
import android.database.sqlite.SQLiteDatabase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w411dp-h860dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MetadataRestoreTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private SQLiteDatabase sql;
    private byte[] packet;
    private String baseline;
    private int seq;

    @Before public void setup()throws Exception{
        f.setup();
        sql=f.db.getWritableDatabase();
        packet=XmpCodec.write(null,List.of("角色甲"),3,true);
        baseline=StorageAccess.hash(packet);
    }
    @After public void close(){
        assertFalse(MetadataRestore.running());
        f.db.close();
    }

    private List<Long> prepare(int count)throws Exception{
        List<Long> ids=new ArrayList<>();
        for(int i=0;i<count;i++){
            var media=f.media("v"+(++seq)+".png");
            ids.add(media.id);
            f.db.setRating(media.id,1);
            f.db.addTagToMedia(media.id,"草稿","MANUAL",1);
            sql.execSQL("UPDATE sidecar_jobs SET baseline_hash=? WHERE media_id=?",new Object[]{baseline,media.id});
            Files.write(xmp(media.id),packet);
        }
        return ids;
    }
    private Path xmp(long id){return f.directory.toPath().resolve(SidecarManager.canonicalName(f.db.getMedia(id)));}
    private void expect(MetadataWriteBatch.Run run,int total,int saved,int failed,String status){
        assertTrue(run.restoring());
        assertEquals(run.error,status,run.status);
        assertEquals(total,run.total);
        assertEquals(saved+failed,run.processed);
        assertEquals(saved,run.saved);
        assertEquals(failed,run.failed);
        assertEquals(saved,f.scalar("SELECT COUNT(*) FROM metadata_save_items WHERE status='SAVED'"));
        assertEquals(failed,f.scalar("SELECT COUNT(*) FROM metadata_save_items WHERE status='FAILED'"));
        assertEquals(total-saved-failed,f.scalar("SELECT COUNT(*) FROM metadata_save_items WHERE status='PENDING'"));
        if(!run.active())assertEquals(0,f.scalar("SELECT COUNT(*) FROM metadata_restore_guards"));
        assertEquals(0,f.scalar("SELECT CAST(value AS INT) FROM library_settings WHERE key='sync_import'"));
        try(var c=sql.rawQuery("PRAGMA foreign_key_check",null)){assertFalse(c.moveToFirst());}
    }

    @Test public void shortTransactionsBoundBothEndsAndAcknowledgeOnlyExactMembership()throws Exception{
        for(int n:List.of(1,3,4,7,8,9,12,16,129)){
            List<Long> ids=prepare(n);
            var batch=new MetadataWriteBatch(f.context);
            var request=batch.createRestore(ids);
            AtomicInteger reported=new AtomicInteger();
            batch.afterItem=()->{
                assertFalse(sql.inTransaction());
                reported.incrementAndGet();
            };
            batch.beforeRestoreCommit=()->assertFalse(sql.inTransaction());
            var run=batch.run(request.id,null);
            expect(run,n,n,0,"COMPLETED");
            assertEquals(n,reported.get());
            int remainder=n%8;
            assertEquals(n-(remainder<4?remainder:0),batch.groupedRestores);
            assertEquals(n<4?0:Math.min(n,8),batch.largestRestoreGroup);
            assertEquals(n/8+(remainder<4?remainder:1),batch.restoreCommits);
            for(long id:ids){
                assertEquals(3,f.db.getMedia(id).rating);
                assertTrue(f.db.getMedia(id).favorite);
                assertEquals("角色甲",f.db.getTagsForMedia(id).get(0).name);
                assertArrayEquals(packet,Files.readAllBytes(xmp(id)));
            }
        }
    }

    private void checkFallback(List<Long> ids,MetadataWriteBatch batch,long changed)throws Exception{
        var run=batch.run(batch.createRestore(ids).id,null);
        expect(run,8,7,1,"PARTIAL");
        assertEquals(0,batch.groupedRestores);
        assertEquals(7,batch.restoreCommits);
        for(long id:ids){
            if(id==changed){
                assertEquals("草稿",f.db.getTagsForMedia(id).get(0).name);
                assertEquals("PENDING",f.state(id));
            }else{
                assertEquals(3,f.db.getMedia(id).rating);
                assertEquals("角色甲",f.db.getTagsForMedia(id).get(0).name);
            }
        }
        assertTrue(MetadataWriteService.outcome(run).contains("失败 1 张"));
    }

    @Test public void sameLengthAndTimestampReplacementCannotEnterDuringPreparation()throws Exception{
        var ids=prepare(8);
        long changed=ids.get(3);
        Path file=xmp(changed);
        var stamp=Files.getLastModifiedTime(file);
        byte[] other=XmpCodec.write(null,List.of("角色乙"),5,true);
        assertEquals(packet.length,other.length);
        var batch=new MetadataWriteBatch(f.context);
        batch.beforeRestoreCommit=()->{
            try{Files.write(file,other);Files.setLastModifiedTime(file,stamp);}
            catch(Exception error){throw new AssertionError(error);}
        };
        checkFallback(ids,batch,changed);
        assertEquals(1,f.db.getMedia(changed).rating);
        assertArrayEquals(other,Files.readAllBytes(file));
    }

    @Test public void disappearingSidecarDoesNotAuthorizeClearingAPreparedRow()throws Exception{
        var ids=prepare(8);long changed=ids.get(1);
        var batch=new MetadataWriteBatch(f.context);
        batch.beforeRestoreCommit=()->assertTrue(xmp(changed).toFile().delete());
        checkFallback(ids,batch,changed);
        assertFalse(Files.exists(xmp(changed)));
    }

    @Test public void changedLocalRevisionRetriesUnaffectedRowsOnly()throws Exception{
        var ids=prepare(8);long changed=ids.get(2);
        var batch=new MetadataWriteBatch(f.context);
        batch.beforeRestoreCommit=()->f.db.setRating(changed,5);
        checkFallback(ids,batch,changed);
        assertEquals(5,f.db.getMedia(changed).rating);
    }

    @Test public void triggerFailureRollsBackWholeGroupBeforeIsolatingBadRow()throws Exception{
        var ids=prepare(8);long changed=ids.get(5);
        sql.execSQL("CREATE TRIGGER reject_one BEFORE UPDATE OF rating ON media WHEN NEW.id="+changed
                +" BEGIN SELECT RAISE(ABORT,'blocked row'); END");
        checkFallback(ids,new MetadataWriteBatch(f.context),changed);
        assertEquals(1,f.db.getMedia(changed).rating);
    }

    @Test public void cancelInsideTransactionDoesNotLeakAnyRowsOrMarkThemAsProcessed()throws Exception{
        var ids=prepare(8);
        var batch=new MetadataWriteBatch(f.context);
        long id=batch.createRestore(ids).id;
        var run=batch.run(id,new MetadataWriteBatch.Progress(){
            int inside;
            public boolean stopped(){return sql.inTransaction()&&++inside==4;}
            public void update(MetadataWriteBatch.Run ignored){}
        });
        expect(run,8,0,0,"PAUSED");
        assertEquals(0,f.scalar("SELECT COUNT(*) FROM media WHERE rating=3"));
        assertEquals(0,f.scalar("SELECT COUNT(*) FROM tags WHERE name='角色甲'"));
        assertThrows(IllegalStateException.class,()->batch.create(null,false));
        assertThrows(IllegalStateException.class,()->batch.createRestore(ids));
        assertThrows(IllegalStateException.class,()->batch.createConflicts(true));
        expect(batch.run(id,null),8,8,0,"COMPLETED");
    }

    @Test public void processDeathAfterCommitReopensWithoutReplayingSavedItemsOrOverwritingNewDrafts()throws Exception{
        var ids=prepare(16);
        var batch=new MetadataWriteBatch(f.context);
        long runId=batch.createRestore(ids).id;
        batch.afterItem=()->{throw new SimulatedDeath();};
        assertThrows(SimulatedDeath.class,()->batch.run(runId,null));
        expect(batch.get(runId),16,8,0,"RUNNING");
        f.db.setRating(ids.get(0),4);
        f.db.setRating(ids.get(11),5);
        f.db.close();
        sql=f.db.getWritableDatabase();
        var resumed=new MetadataWriteBatch(f.context);
        expect(resumed.run(runId,null),16,15,1,"PARTIAL");
        assertEquals(4,f.db.getMedia(ids.get(0)).rating);
        assertEquals(5,f.db.getMedia(ids.get(11)).rating);
        assertEquals("PENDING",f.state(ids.get(0)));
        assertEquals("PENDING",f.state(ids.get(11)));
        assertEquals(7,resumed.groupedRestores);
        assertEquals(1,resumed.restoreCommits);
        expect(resumed.run(runId,null),16,15,1,"PARTIAL");
        assertEquals(1,resumed.restoreCommits);
    }

    private static final class SimulatedDeath extends Error {}

    @Test public void interruptedPreparationCanBeEndedWithoutWritingAnyItems()throws Exception{
        var ids=prepare(8);
        var batch=new MetadataWriteBatch(f.context);
        long id=batch.createRestore(ids).id;
        batch.beforeRestoreCommit=()->Thread.currentThread().interrupt();
        MetadataWriteBatch.Run run;
        try{run=batch.run(id,null);}
        finally{Thread.interrupted();}
        expect(run,8,0,0,"PAUSED");
        batch.cancel(id);
        expect(batch.run(id,null),8,0,0,"CANCELLED");
        assertEquals(8,f.scalar("SELECT COUNT(*) FROM media WHERE rating=1"));
        assertTrue(batch.create(null,false).id>id);
    }

    @Test public void unsupportedCasesUseSingleItemPathAndKeepTheirOwnSemantics()throws Exception{
        for(String mode:List.of("legacy","both","conflict","deleted","damaged","databaseSibling",
                "physicalSibling","withoutBaseline","receipt","staleProvider")){
            var ids=prepare(8);
            long id=ids.get(0);
            var media=f.db.getMedia(id);
            Path file=xmp(id);
            Path legacy=file.resolveSibling(media.name+".xmp");
            switch(mode){
                case "legacy" -> Files.move(file,legacy);
                case "both" -> Files.write(legacy,packet);
                case "conflict" -> sql.execSQL("UPDATE sidecar_jobs SET status='CONFLICT' WHERE media_id="+id);
                case "deleted" -> Files.delete(file);
                case "damaged" -> Files.write(file,"<broken>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                case "databaseSibling" -> {
                    var another=f.media("different.png");
                    sql.execSQL("UPDATE media SET sidecar_key=(SELECT sidecar_key FROM media WHERE id=?) WHERE id=?",
                            new Object[]{id,another.id});
                }
                case "physicalSibling" -> Files.write(file.resolveSibling(SidecarManager.baseName(media.name)+".webp"),
                        new byte[]{1,2,3});
                case "withoutBaseline" -> sql.execSQL("UPDATE sidecar_jobs SET baseline_hash=NULL WHERE media_id="+id);
                case "receipt" -> sql.execSQL("INSERT INTO sidecar_receipts VALUES(?,1,'old','test')",new Object[]{id});
                case "staleProvider" -> sql.execSQL("UPDATE media SET document_parent='content://provider/old' WHERE id="+id);
                default -> fail(mode);
            }
            var batch=new MetadataWriteBatch(f.context);
            var result=batch.run(batch.createRestore(ids).id,null);
            assertEquals(mode,"staleProvider".equals(mode)?0:7,batch.groupedRestores);
            if("damaged".equals(mode)){
                expect(result,8,7,1,"PARTIAL");
                assertEquals(1,f.db.getMedia(id).rating);
            }else{
                expect(result,8,8,0,"COMPLETED");
                assertEquals("deleted".equals(mode)?0:3,f.db.getMedia(id).rating);
            }
        }
    }

    @Test public void multiplePhysicalDirectoriesNeverUseThePilotEvenIfTheLogicalFolderMatches()throws Exception{
        var ids=prepare(16);
        var media=f.db.getMedia(ids.get(0));
        Path directory=Files.createTempDirectory(f.directory.toPath(),"alternate");
        Path original=Path.of(media.path);
        Path moved=Files.move(original,directory.resolve(original.getFileName()));
        Files.move(xmp(media.id),directory.resolve(xmp(media.id).getFileName()));
        sql.execSQL("UPDATE media SET path=?,uri=? WHERE id=?",new Object[]{moved.toString(),moved.toUri().toString(),media.id});
        var batch=new MetadataWriteBatch(f.context);
        expect(batch.run(batch.createRestore(ids).id,null),16,16,0,"COMPLETED");
        assertEquals(0,batch.groupedRestores);
        assertEquals(16,batch.restoreCommits);
    }

    @Test public void explicitMissingDeletedAndMovedTargetsAreAccountedFor()throws Exception{
        var ids=prepare(6);
        ids.add(Long.MAX_VALUE);
        ids.add(ids.get(0));
        var batch=new MetadataWriteBatch(f.context);
        long runId=batch.createRestore(ids).id;
        sql.execSQL("UPDATE media SET uri='file:///elsewhere' WHERE id="+ids.get(2));
        sql.execSQL("UPDATE media SET deleted=1 WHERE id="+ids.get(4));
        expect(batch.run(runId,null),7,4,3,"PARTIAL");
        assertEquals(1,f.db.getMedia(ids.get(2)).rating);
    }

    @Test public void resumeIsExplicitAndCannotBeLaunchedBySaveAll()throws Exception{
        var ids=prepare(8);
        var batch=new MetadataWriteBatch(f.context);
        long id=batch.createRestore(ids).id;
        batch.finish(id,"PAUSED",null);
        try(var host=Robolectric.buildActivity(MetadataStatusActivity.class).setup().visible()){
            var a=host.get();SettingsLayoutTest.settle();
            assertTrue(a.run.restoring());
            assertEquals("继续还原",a.menu().getMenu().findItem(1).getTitle().toString());
            MetadataSave.confirm(a,a.run);
            assertNull(Shadows.shadowOf(a).getNextStartedService());
            assertTrue(SettingsLayoutTest.text(a.getWindow().getDecorView(),"继续还原").performClick());
            var confirm=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(Shadows.shadowOf(confirm).getMessage().toString().contains("清空"));
            confirm.getButton(-2).performClick();
            SettingsLayoutTest.settle();
            assertNull(Shadows.shadowOf(a).getNextStartedService());
            expect(batch.latest(),8,0,0,"PAUSED");
            assertTrue(SettingsLayoutTest.text(a.getWindow().getDecorView(),"继续还原").performClick());
            ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();
            SettingsLayoutTest.settle();
            Intent next=Shadows.shadowOf(a).getNextStartedService();
            assertNotNull(next);
            assertTrue(next.getBooleanExtra("restore",false));
            assertEquals(id,next.getLongExtra("run",0));
            var service=Robolectric.buildService(MetadataWriteService.class).create();
            try{
                service.get().onStartCommand(next,0,1);
                var field=MetadataWriteService.class.getDeclaredField("worker");
                field.setAccessible(true);
                ((java.util.concurrent.ExecutorService)field.get(service.get()))
                        .submit(()->{}).get(15,java.util.concurrent.TimeUnit.SECONDS);
                SettingsLayoutTest.settle();
                expect(batch.latest(),8,8,0,"COMPLETED");
                assertFalse(MetadataWriteService.busy());
            }finally{service.destroy();}
        }
    }
}
