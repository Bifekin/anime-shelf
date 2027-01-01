package com.animeshelf.app;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import com.animeshelf.app.rename.RenamePlan;
import com.animeshelf.app.rename.RenameSpec;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.json.JSONObject;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class ReliabilityRegressionTest {
    Context context;AppDatabase db;File dir;
    @Before public void setup()throws Exception{
        context=RuntimeEnvironment.getApplication();java.lang.reflect.Field field=AppDatabase.class.getDeclaredField("INSTANCE");field.setAccessible(true);AppDatabase old=(AppDatabase)field.get(null);if(old!=null)old.close();field.set(null,null);context.deleteDatabase("anime_shelf.db");db=AppDatabase.get(context);db.getWritableDatabase();dir=new File(context.getFilesDir(),"reliability-"+UUID.randomUUID());assertTrue(dir.mkdir());
    }
    Models.MediaItem media(String name)throws Exception{File file=new File(dir,name);Files.write(file.toPath(),("image:"+name).getBytes());Models.MediaItem m=new Models.MediaItem();m.name=name;m.path=file.getAbsolutePath();m.uri=Uri.fromFile(file).toString();m.mime="image/png";m.volume="primary";m.relativePath="Test/";m.width=2000;m.height=1000;m.size=file.length();m.id=db.upsertMedia(m);return db.getMedia(m.id);}
    int scalar(String sql){try(Cursor c=db.getReadableDatabase().rawQuery(sql,null)){assertTrue(c.moveToFirst());return c.getInt(0);}}
    static final class Death extends Error{}

    private class StreamedMove extends FileOperations {
        StreamedMove() { super(ReliabilityRegressionTest.this.context); }
        @Override LocalFileMove.Outcome moveLocalOutcome(File from, File to) {
            return LocalFileMove.Outcome.CROSS_DEVICE;
        }
    }
    @Test public void copyStreamsEachSourceAndReadsBackEachDestinationOnce()throws Exception{
        Models.MediaItem item=media("verify-once.png");
        File sidecar=new File(dir,"verify-once.xmp");
        Files.write(sidecar.toPath(),XmpCodec.write(null,Collections.singletonList("标签"),3,false));
        File target=new File(dir,"verify-destination");
        assertTrue(target.mkdir());
        Map<String,Integer> reads=new HashMap<>();
        FileOperations files=new FileOperations(context){
            @Override InputStream input(StorageAccess.Ref ref)throws Exception{
                reads.merge(ref.token(),1,Integer::sum);
                return super.input(ref);
            }
        };
        files.transfer(item,new StorageAccess.Ref(null,target),item.name,false,false,null);
        assertEquals(4,reads.size());
        for(int count:reads.values())assertEquals(1,count);
        assertArrayEquals(Files.readAllBytes(sidecar.toPath()),Files.readAllBytes(new File(target,sidecar.getName()).toPath()));
    }
    @Test public void streamedMoveHashesThePairOnceAtEachCheckpoint()throws Exception{
        Models.MediaItem item=media("move-once.png");
        File image=new File(item.path),sidecar=new File(dir,"move-once.xmp");
        Files.write(sidecar.toPath(),XmpCodec.write(null,Collections.singletonList("标签"),3,false));
        File target=new File(dir,"move-once-destination");
        assertTrue(target.mkdir());
        Map<File,Integer> reads=new HashMap<>();
        FileOperations files=new StreamedMove(){
            @Override InputStream input(StorageAccess.Ref ref)throws Exception{
                reads.merge(ref.file,1,Integer::sum);
                return super.input(ref);
            }
        };
        files.transfer(item,new StorageAccess.Ref(null,target),item.name,true,false,null);
        assertEquals(Integer.valueOf(2),reads.get(image));
        assertEquals(Integer.valueOf(2),reads.get(sidecar));
        assertEquals(Integer.valueOf(1),reads.get(new File(target,item.name)));
        assertEquals(Integer.valueOf(1),reads.get(new File(target,sidecar.getName())));
        assertFalse(image.exists());assertFalse(sidecar.exists());
    }
    @Test public void numberedRetryKeepsExistingMediaAndSidecarAndRenamesThePair()throws Exception{
        Models.MediaItem item=media("retry.png");
        File original=new File(item.path),sidecar=new File(dir,"retry.xmp");
        byte[] sourceXmp=XmpCodec.write(null,Collections.singletonList("源"),3,false);
        Files.write(sidecar.toPath(),sourceXmp);
        File target=new File(dir,"numbered-destination");
        assertTrue(target.mkdir());
        Files.write(new File(target,"retry.png").toPath(),new byte[]{7});
        Files.write(new File(target,"retry (1).xmp").toPath(),new byte[]{8});
        context.deleteDatabase("file_tasks.db");
        try(FileJobs jobs=new FileJobs(context)){
            String task=jobs.create("MOVE",Collections.singletonList(item.id),new StorageAccess.Ref(null,target));
            jobs.run(task,text->{});
            assertEquals("FAILED",jobs.items(task).get(0).status);
            jobs.run(task,text->{},true);
            assertEquals("DONE",jobs.items(task).get(0).status);
            assertEquals("retry (2).png",db.getMedia(item.id).name);
            assertFalse(original.exists());
            assertFalse(sidecar.exists());
            assertArrayEquals(new byte[]{7},Files.readAllBytes(new File(target,"retry.png").toPath()));
            assertArrayEquals(new byte[]{8},Files.readAllBytes(new File(target,"retry (1).xmp").toPath()));
            assertArrayEquals(sourceXmp,Files.readAllBytes(new File(target,"retry (2).xmp").toPath()));
        }
    }
    @Test public void interruptionAtEveryTransferBoundaryKeepsARecoverablePair()throws Exception{
        for(String point:new String[]{"IMAGE_CREATED","IMAGE_COPIED","XMP_CREATED","PAIR_VERIFIED","COMMITTED","SOURCE_REMOVED"}){
            Models.MediaItem m=media(point+".png");byte[] bytes=Files.readAllBytes(new File(m.path).toPath());File target=new File(dir,"to-"+point);assertTrue(target.mkdir());FileOperations files=new FileOperations(context);files.checkpoint=(p,id)->{if(point.equals(p))throw new Death();};
            try{files.transfer(m,new StorageAccess.Ref(null,target),m.name,true,false,null);fail("Expected simulated process death");}catch(Death expected){}
            assertEquals(1,new FileOperations(context).recoverFor(m.id,null));boolean committed=point.equals("COMMITTED")||point.equals("SOURCE_REMOVED");Models.MediaItem current=db.getMedia(m.id);assertEquals(committed,new File(current.path).getParentFile().equals(target));assertArrayEquals(bytes,Files.readAllBytes(new File(current.path).toPath()));assertEquals(!committed,new File(m.path).exists());
            try(Cursor c=db.getReadableDatabase().rawQuery("PRAGMA foreign_key_check",null)){assertFalse(c.moveToFirst());}
        }
    }
    @Test public void stagingRecoveryPreservesAnExternallyReplacedTarget()throws Exception{
        Models.MediaItem m=media("replace.png");File target=new File(dir,"replacement");assertTrue(target.mkdir());FileOperations files=new StreamedMove();files.checkpoint=(p,id)->{if(p.equals("IMAGE_COPIED"))throw new Death();};try{files.transfer(m,new StorageAccess.Ref(null,target),m.name,true,false,null);fail();}catch(Death expected){}
        File image=new File(target,m.name);byte[] external="external replacement".getBytes();Files.write(image.toPath(),external);
        try{new FileOperations(context).recoverFor(m.id,null);fail("A changed target must survive");}catch(IOException expected){assertTrue(expected.getMessage().contains("已变化"));}
        assertTrue(new File(m.path).isFile());assertArrayEquals(external,Files.readAllBytes(image.toPath()));assertEquals(1,scalar("SELECT COUNT(*) FROM file_journal WHERE status='STAGING'"));
    }
    @Test public void legacyStagingWithoutOwnershipProofNeverDeletesAPath()throws Exception{
        Models.MediaItem m=media("legacy.png");File target=new File(dir,"unowned.png");Files.write(target.toPath(),new byte[]{9});FileOperations files=new FileOperations(context);files.journal(m.id,"MOVE",new StorageAccess.Ref(null,dir),new StorageAccess.Ref(null,dir),new JSONObject().put("destImage",new StorageAccess.Ref(null,target).token()));
        try{files.recoverFor(m.id,null);fail();}catch(IOException expected){assertTrue(expected.getMessage().contains("归属校验"));}assertArrayEquals(new byte[]{9},Files.readAllBytes(target.toPath()));
    }
    @Test public void restoreFinishesCommittedTrashInsteadOfOnlyUnhidingTheRecord()throws Exception{
        Models.MediaItem m=media("trash-partial.png");byte[] original=Files.readAllBytes(new File(m.path).toPath());FileOperations files=new FileOperations(context);files.checkpoint=(p,id)->{if(p.equals("COMMITTED"))throw new IOException("simulated source deletion failure");};try{files.trash(m,null);fail();}catch(IOException expected){}
        Models.MediaItem archived=db.getMedia(m.id);assertTrue(new File(archived.path).isFile());assertTrue(new File(m.path).isFile());assertEquals(1,scalar("SELECT deleted FROM media WHERE id="+m.id));
        new FileOperations(context).restore(archived,null);Models.MediaItem restored=db.getMedia(m.id);assertEquals(m.path,restored.path);assertEquals(0,scalar("SELECT deleted FROM media WHERE id="+m.id));assertArrayEquals(original,Files.readAllBytes(new File(m.path).toPath()));assertFalse(new File(archived.path).exists());
    }
    @Test public void restoreRefusesAChangedOriginalAfterPartialTrash()throws Exception{
        Models.MediaItem m=media("trash-conflict.png");FileOperations files=new FileOperations(context);files.checkpoint=(p,id)->{if(p.equals("COMMITTED"))throw new IOException("stop");};try{files.trash(m,null);fail();}catch(IOException expected){}
        byte[] external={4,5,6};Files.write(new File(m.path).toPath(),external);Models.MediaItem archived=db.getMedia(m.id);try{new FileOperations(context).restore(archived,null);fail();}catch(IOException expected){}
        assertEquals(1,scalar("SELECT deleted FROM media WHERE id="+m.id));assertTrue(new File(archived.path).isFile());assertArrayEquals(external,Files.readAllBytes(new File(m.path).toPath()));
    }
    @Test public void backupCannotReactivatePhysicalFileJournals()throws Exception{
        Models.MediaItem m=media("backup.png");
        File destination=new File(dir,"pending");
        assertTrue(destination.mkdir());
        File other=new File(destination,m.name);
        FileOperations files=new StreamedMove();
        files.checkpoint=(point,id)->{if("IMAGE_COPIED".equals(point))throw new Death();};
        assertThrows(Death.class,()->files.transfer(m,new StorageAccess.Ref(null,destination),m.name,true,false,null));
        long before=FileJobs.epoch(context);
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        LibraryBackup.write(db.getReadableDatabase(),out);
        File archive=new File(dir,"library.zip");
        Files.write(archive.toPath(),out.toByteArray());
        JSONObject stage=LibraryBackup.inspect(context,Uri.fromFile(archive));
        try{
            // Live operations must be recovered first. The same entry in the archive
            // must be inert even when another file later occupies its destination.
            assertThrows(IOException.class,()->LibraryBackup.restore(context,stage));
            assertEquals(before,FileJobs.epoch(context));
            assertEquals(1,new FileOperations(context).recoverFor(m.id,null));
            assertFalse(other.exists());
            Files.write(other.toPath(),new byte[]{8});
            LibraryBackup.restore(context,stage);
            assertEquals(0,new FileOperations(context).recover(null));
            assertEquals(1,scalar("SELECT COUNT(*) FROM file_journal WHERE status='BACKUP_HISTORY'"));
            assertTrue(FileJobs.epoch(context)>before);
            assertArrayEquals(new byte[]{8},Files.readAllBytes(other.toPath()));
        }finally{LibraryBackup.discardStage(context,stage);}
    }
    List<Long> matching(String field,String op,String value){SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition(field,op,value));LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=r.toJson();return q.ids(db);}
    @Test public void computedNumericFiltersUseNumericComparisonForEveryOperator()throws Exception{
        Models.MediaItem a=media("ratio2.png"),b=media("ratioHalf.png");db.getWritableDatabase().execSQL("UPDATE media SET width=1000,height=2000 WHERE id=?",new Object[]{b.id});db.addTagToMedia(a.id,"A","MANUAL",1);db.addTagToMedia(a.id,"B","MANUAL",1);
        assertEquals(Collections.singletonList(a.id),matching("aspectRatio","gte","1"));assertEquals(Collections.singletonList(b.id),matching("aspectRatio","lt","1"));assertEquals(Collections.singletonList(a.id),matching("aspectRatio","eq","2"));assertEquals(Collections.singletonList(b.id),matching("aspectRatio","neq","2"));assertEquals(Collections.singletonList(a.id),matching("aspectRatio","gt","1"));assertEquals(Collections.singletonList(b.id),matching("aspectRatio","lte","0.5"));
        assertEquals(Collections.singletonList(a.id),matching("aspectRatio","between","[1,3]"));assertEquals(Collections.singletonList(a.id),matching("aspectRatio","in","[1,2]"));assertEquals(Collections.singletonList(b.id),matching("aspectRatio","notIn","[1,2]"));assertEquals(2,matching("megapixels","eq","2").size());assertEquals(Collections.singletonList(a.id),matching("tagCount","eq","2"));assertEquals(Collections.singletonList(b.id),matching("tagCount","in","[0]") );
    }
    @Test public void completedDirectoryReconciliationPreservesTagsAndIgnoresConcurrentMoves()throws Exception{
        Models.MediaItem missing=media("missing.png"),moved=media("moved.png"),present=media("present.png");String parent="content://provider/tree/root/document/root";db.getWritableDatabase().execSQL("UPDATE media SET document_parent=?",new Object[]{parent});db.addTagToMedia(missing.id,"保留","MANUAL",1);List<Models.MediaItem> baseline=db.rawMedia("SELECT * FROM media",null);
        assertTrue(new File(missing.path).delete());assertTrue(new File(moved.path).delete());db.getWritableDatabase().execSQL("UPDATE media SET uri='file:///moved-elsewhere' WHERE id=?",new Object[]{moved.id});new MediaScanner(context,db).reconcileDirectory(parent,baseline,Collections.emptySet());assertTrue(db.getMedia(missing.id).offline);assertFalse(db.getMedia(moved.id).offline);assertFalse(db.getMedia(present.id).offline);assertEquals("保留",db.getTagsForMedia(missing.id).get(0).name);
    }
    @Test public void expiredSelectionsAreRemovedAndRecentlyReadOnesAreKept()throws Exception{
        String expired=SelectionStore.save(context,Collections.singletonList(1L)),used=SelectionStore.save(context,Collections.singletonList(2L));File folder=new File(context.getCacheDir(),"selections"),old=new File(folder,expired),recent=new File(folder,used);long now=System.currentTimeMillis();assertTrue(old.setLastModified(now-SelectionStore.MAX_AGE-5000));assertTrue(recent.setLastModified(now-SelectionStore.MAX_AGE-5000));assertEquals(Collections.singletonList(2L),SelectionStore.read(context,used));SelectionStore.lastCleanup=0;SelectionStore.cleanup(context,now);assertFalse(old.exists());assertTrue(recent.exists());
    }
    @Test public void durableBatchRetriesOnlyFailedItemsAndKeepsItsParametersAfterReopen()throws Exception{
        Models.MediaItem a=media("copy-a.png"),b=media("copy-b.png");File destination=new File(dir,"dest");assertTrue(destination.mkdir());File conflict=new File(destination,b.name);Files.write(conflict.toPath(),new byte[]{99});context.deleteDatabase("file_tasks.db");FileJobs jobs=new FileJobs(context);String id=jobs.create("COPY",Arrays.asList(a.id,b.id),new StorageAccess.Ref(null,destination));jobs.run(id,text->{});List<FileJobs.Item> items=jobs.items(id);assertEquals("DONE",items.get(0).status);assertEquals("FAILED",items.get(1).status);jobs.close();assertTrue(conflict.delete());
        jobs=new FileJobs(context);assertEquals("COPY",jobs.list().get(0).operation);jobs.run(id,text->{});assertEquals("COMPLETE",jobs.list().get(0).status);assertEquals(2,jobs.list().get(0).done);assertTrue(new File(destination,a.name).isFile());assertTrue(new File(destination,b.name).isFile());assertTrue(new File(a.path).isFile());jobs.close();
    }
    @Test public void removingAnUnfinishedLogKeepsFilesAndItsRecoveryJournal()throws Exception{
        Models.MediaItem media=media("unfinished.png");
        File target=new File(dir,"unfinished-destination");
        assertTrue(target.mkdir());
        context.deleteDatabase("file_tasks.db");
        try(FileJobs jobs=new FileJobs(context)){
            String task=jobs.create("MOVE",Collections.singletonList(media.id),new StorageAccess.Ref(null,target));
            FileJobs.Item item=jobs.items(task).get(0);
            FileJobs.Summary summary=jobs.summary(task);
            assertEquals(media.path,jobs.sourceLocation(summary,item));
            assertEquals(new File(target,media.name).getPath(),FileJobs.targetLocation(item));

            FileOperations files=new StreamedMove();
            files.taskItem=item.id;
            files.checkpoint=(point,id)->{if("COMMITTED".equals(point))throw new Death();};
            try{files.transfer(media,new StorageAccess.Ref(null,target),media.name,true,false,null);fail();}
            catch(Death expected){}
            jobs.itemState(item.id,"FAILED","任务中断");jobs.state(task,"PARTIAL");
            assertEquals(1,jobs.countLogs(true));
            assertTrue(jobs.deleteTask(task));
            assertEquals(0,jobs.countLogs(true));
            jobs.runQueued(task,text->fail("Deleted tasks cannot resume"),false);
            assertNull(jobs.summary(task));assertTrue(jobs.items(task).isEmpty());
            assertTrue(new File(media.path).isFile());assertTrue(new File(target,media.name).isFile());
            assertEquals(1,scalar("SELECT COUNT(*) FROM file_journal WHERE status='COMMITTED'"));
            assertEquals(1,new FileOperations(context).recoverFor(media.id,null));
        }
    }
    @Test public void durableTaskReconcilesAnAlreadyCommittedAttemptWithoutRepeatingCopy()throws Exception{
        Models.MediaItem m=media("once.png");File target=new File(dir,"once-dest");assertTrue(target.mkdir());context.deleteDatabase("file_tasks.db");try(FileJobs jobs=new FileJobs(context)){
            String id=jobs.create("COPY",Collections.singletonList(m.id),new StorageAccess.Ref(null,target));FileJobs.Item item=jobs.items(id).get(0);jobs.itemState(item.id,"RUNNING","");FileOperations files=new FileOperations(context);files.taskItem=item.id;files.transfer(m,new StorageAccess.Ref(null,target),m.name,false,false,null);jobs.run(id,text->{});assertEquals("DONE",jobs.items(id).get(0).status);assertEquals(2,scalar("SELECT COUNT(*) FROM media"));assertEquals(1,scalar("SELECT COUNT(*) FROM file_journal WHERE operation='COPY'"));
        }
    }
    @Test public void libraryReplacementDisablesOldDurableTasks()throws Exception{
        Models.MediaItem m=media("old-library.png");
        File target=new File(dir,"new-dest");
        assertTrue(target.mkdir());
        context.deleteDatabase("file_tasks.db");
        try(FileJobs jobs=new FileJobs(context)){
            String id=jobs.create("MOVE",Collections.singletonList(m.id),new StorageAccess.Ref(null,target));
            FileJobs.invalidateLibrary(context);
            try{jobs.run(id,text->{});fail();}catch(IOException expected){}
            assertEquals("LIBRARY_CHANGED",jobs.summary(id).status);
            assertTrue(jobs.list().isEmpty());
            assertEquals(0,jobs.countLogs(true));
            assertEquals(0,jobs.countLogs(false));
            assertFalse(jobs.busy(Collections.singletonList(m.id),FileJobs.epoch(context)));
            assertTrue(new File(m.path).exists());
            assertEquals(0,Objects.requireNonNull(target.list()).length);
        }
    }
    @Test public void partialStagingWithoutVerifiedBytesStaysUntouched()throws Exception{
        Models.MediaItem m=media("partial.png");File target=new File(dir,"partial-dest");assertTrue(target.mkdir());FileOperations files=new StreamedMove();files.checkpoint=(p,id)->{if(p.equals("IMAGE_CREATED"))throw new Death();};try{files.transfer(m,new StorageAccess.Ref(null,target),m.name,true,false,null);fail();}catch(Death expected){}
        File image=new File(target,m.name);Files.write(image.toPath(),new byte[]{1,2});try{new FileOperations(context).recoverFor(m.id,null);fail();}catch(IOException expected){}assertArrayEquals(new byte[]{1,2},Files.readAllBytes(image.toPath()));assertTrue(new File(m.path).exists());
    }
    @Test public void metadataCannotRewriteACommittedDestinationBeforeSourceRemoval()throws Exception{
        Models.MediaItem m=media("metadata-wait.png");assertTrue(new SidecarManager(context,db).exportById(m.id));File target=new File(dir,"metadata-dest");assertTrue(target.mkdir());FileOperations files=new FileOperations(context);files.checkpoint=(p,id)->{if(p.equals("COMMITTED"))throw new Death();};try{files.transfer(m,new StorageAccess.Ref(null,target),m.name,true,false,null);fail();}catch(Death expected){}
        File xmp=new File(target,"metadata-wait.xmp");byte[] before=Files.readAllBytes(xmp.toPath());db.addTagToMedia(m.id,"新修改","MANUAL",1);assertFalse(new SidecarManager(context,db).exportById(m.id));assertArrayEquals(before,Files.readAllBytes(xmp.toPath()));assertEquals(1,new FileOperations(context).recoverFor(m.id,null));assertTrue(new SidecarManager(context,db).exportById(m.id));assertTrue(XmpCodec.read(Files.readAllBytes(xmp.toPath())).tags.contains("新修改"));
    }
    @Test public void backupSkipsPrivateTrashAndItsJournal()throws Exception{
        Models.MediaItem m=media("backup-trash.png");
        new FileOperations(context).trash(m,null);
        Models.MediaItem trashed=db.getMedia(m.id);
        String name=ThumbnailLoader.cacheName(trashed.uri,trashed.uri+"@320@"+trashed.dateModified+":"+trashed.size);
        Files.write(new File(ThumbnailLoader.get(context).disk,name).toPath(),new byte[]{1});
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        LibraryBackup.write(db.getReadableDatabase(),out,context,true);
        try(java.util.zip.ZipInputStream zip=new java.util.zip.ZipInputStream(new ByteArrayInputStream(out.toByteArray()))){
            assertEquals("manifest.json",zip.getNextEntry().getName());
            String manifest=new String(zip.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            assertFalse(manifest.contains("backup-trash.png"));
            assertFalse(manifest.contains(".animeshelf-trash"));
            assertEquals("library.db",zip.getNextEntry().getName());
            File extracted=new File(dir,"extracted-trash-check.db");
            Files.write(extracted.toPath(),zip.readAllBytes());
            try(android.database.sqlite.SQLiteDatabase snap=android.database.sqlite.SQLiteDatabase.openDatabase(
                    extracted.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY)){
                assertEquals(0,snap.compileStatement("SELECT COUNT(*) FROM media").simpleQueryForLong());
                assertEquals(0,snap.compileStatement("SELECT COUNT(*) FROM file_journal").simpleQueryForLong());
            }
            assertEquals("backup-complete",zip.getNextEntry().getName());
            assertNull(zip.getNextEntry());
        }
    }
    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void restoredMediaKeepsTagsAndLoadsUncachedThumbnailOnDemand()throws Exception{
        Models.MediaItem m=media("restored-photo.png");
        android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(48,32,android.graphics.Bitmap.Config.ARGB_8888);
        image.eraseColor(android.graphics.Color.BLUE);
        try(OutputStream out=new FileOutputStream(m.path)){
            assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out));
        }finally{image.recycle();}
        db.addTagToMedia(m.id,"归档标签","MANUAL",1);
        db.setRating(m.id,4);
        long album=db.createAlbum("保留相册",null,false,null);
        db.addToAlbum(album,Collections.singletonList(m.id));
        FileOperations files=new FileOperations(context);
        files.trash(db.getMedia(m.id),null);
        files.restore(db.getMedia(m.id),null);
        Models.MediaItem restored=db.getMedia(m.id);
        String name=ThumbnailLoader.cacheName(restored.uri,restored.uri+"@320@"+restored.dateModified+":"+restored.size);
        File cached=ThumbnailLoader.get(context).cacheFile(name);
        assertFalse(cached.exists());

        File backup=new File(dir,"restored-library.zip");
        LibraryBackup.export(context,Uri.fromFile(backup),true);
        JSONObject archive=LibraryBackup.inspect(context,Uri.fromFile(backup));
        assertEquals(0,archive.getInt("thumbnailCount"));
        db.getWritableDatabase().delete("media","id=?",new String[]{Long.toString(m.id)});
        LibraryBackup.restore(context,archive);

        assertEquals(m.path,db.getMedia(m.id).path);
        assertEquals(4,db.getMedia(m.id).rating);
        assertEquals("归档标签",db.getTagsForMedia(m.id).get(0).name);
        assertEquals(1,scalar("SELECT COUNT(*) FROM album_items WHERE album_id="+album+" AND media_id="+m.id));
        Models.MediaItem imported=db.getMedia(m.id);
        String restoredKey=ThumbnailLoader.key(imported.uri,320,ThumbnailLoader.mediaVersion(imported),false);
        File installed=ThumbnailLoader.get(context).cacheFile(ThumbnailLoader.cacheName(imported.uri,restoredKey));
        assertFalse(installed.exists());
        android.graphics.Bitmap thumb=ThumbnailLoader.get(context).decode(imported.uri,320,
                new android.os.CancellationSignal(),false);
        assertNotNull(thumb);
        assertEquals(48,thumb.getWidth());
        thumb.recycle();
    }
    @Test public void recordingTheSameRequestTwiceDoesNotDuplicateItsItems()throws Exception{
        Models.MediaItem m=media("request.png");context.deleteDatabase("file_tasks.db");try(FileJobs jobs=new FileJobs(context)){String request=UUID.randomUUID().toString();assertEquals(request,jobs.create("TRASH",Collections.singletonList(m.id),null,request));assertEquals(request,jobs.create("TRASH",Collections.singletonList(m.id),null,request));assertEquals(1,jobs.list().size());assertEquals(1,jobs.items(request).size());}
    }
    @Test public void cancellationCanResumeWithoutRepeatingCompletedCopies()throws Exception{
        Models.MediaItem a=media("cancel-a.png"),b=media("cancel-b.png");File target=new File(dir,"cancel-dest");assertTrue(target.mkdir());context.deleteDatabase("file_tasks.db");try(FileJobs jobs=new FileJobs(context)){String task=jobs.create("COPY",Arrays.asList(a.id,b.id),new StorageAccess.Ref(null,target));jobs.run(task,text->{if(text.startsWith("2 /"))jobs.cancel(task);});assertEquals("PAUSED",jobs.list().get(0).status);assertEquals("DONE",jobs.items(task).get(0).status);assertFalse(new File(target,b.name).exists());jobs.run(task,text->{});assertEquals("COMPLETE",jobs.list().get(0).status);assertEquals(2,scalar("SELECT COUNT(*) FROM file_journal WHERE operation='COPY'"));assertTrue(new File(target,a.name).exists());assertTrue(new File(target,b.name).exists());}
    }
    @Test public void incompleteTaskDetailsArePagedAcrossTheEntireSelection()throws Exception{
        Models.MediaItem m=media("page.png");List<Long> ids=new ArrayList<>();for(int n=0;n<205;n++){Models.MediaItem item=new Models.MediaItem();item.name="item-"+n+".png";item.uri="content://paging/"+n;ids.add(db.upsertMedia(item));}context.deleteDatabase("file_tasks.db");try(FileJobs jobs=new FileJobs(context)){String id=jobs.create("TRASH",ids,null);List<FileJobs.Item> all=jobs.items(id);for(int n=0;n<202;n++)jobs.itemState(all.get(n).id,"DONE","");assertEquals(201,jobs.items(id,false,0,201).size());assertEquals(5,jobs.items(id,false,200,201).size());assertEquals(3,jobs.items(id,true,0,201).size());assertEquals(all.get(202).id,jobs.items(id,true,0,201).get(0).id);}
    }
    @Test public void thumbnailDiskWritesDoNotHoldTheUiRequestLock()throws Exception{
        if(ThumbnailLoader.INSTANCE!=null){ThumbnailLoader.INSTANCE.workers.shutdownNow();ThumbnailLoader.INSTANCE.main.removeCallbacksAndMessages(null);}ThumbnailLoader.INSTANCE=null;ThumbnailLoader loader=ThumbnailLoader.get(context);java.util.concurrent.ExecutorService worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(32,32,android.graphics.Bitmap.Config.ARGB_8888);ThumbnailLoader.Request request=loader.new Request("proof","content://thumbnail-test/proof",32);File file=new File(loader.disk,"lock-proof.webp");
        try{synchronized(loader.requests){worker.submit(()->{try{loader.writeDisk(request,bitmap,file);}catch(IOException error){throw new RuntimeException(error);}}).get(5,java.util.concurrent.TimeUnit.SECONDS);}assertTrue(file.isFile());
            java.util.concurrent.CountDownLatch locked=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);java.util.concurrent.Future<?> busy=worker.submit(()->{synchronized(loader.diskLock){locked.countDown();try{release.await(3,java.util.concurrent.TimeUnit.SECONDS);}catch(InterruptedException ignored){Thread.currentThread().interrupt();}}});assertTrue(locked.await(2,java.util.concurrent.TimeUnit.SECONDS));long start=System.nanoTime();try{loader.loadUri("content://thumbnail-test/new",false,new android.widget.ImageView(context),32);assertTrue("A UI request must not wait for disk encoding",java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)<1000);}finally{release.countDown();busy.get(5,java.util.concurrent.TimeUnit.SECONDS);}
        }finally{worker.shutdownNow();loader.workers.shutdownNow();loader.main.removeCallbacksAndMessages(null);ThumbnailLoader.INSTANCE=null;bitmap.recycle();}
    }
    @Test public void allImageFileOperationsAndSidecarsPreserveOriginalModificationTime()throws Exception{
        Models.MediaItem m=media("keep-time.png");File original=new File(m.path);long time=1680000123456L;assertTrue(original.setLastModified(time));byte[] bytes=Files.readAllBytes(original.toPath());db.getWritableDatabase().execSQL("UPDATE media SET date_modified=? WHERE id=?",new Object[]{time,m.id});db.setRating(m.id,4);assertTrue(new SidecarManager(context,db).exportById(m.id));assertEquals(time,original.lastModified());assertArrayEquals(bytes,Files.readAllBytes(original.toPath()));assertTrue(new File(dir,"keep-time.xmp").isFile());
        File destination=new File(dir,"timestamps");assertTrue(destination.mkdir());FileOperations files=new FileOperations(context);Models.MediaItem copied=files.transfer(db.getMedia(m.id),new StorageAccess.Ref(null,destination),"copy.png",false,false,null);assertEquals(time,new File(copied.path).lastModified());assertEquals(time,db.getMedia(copied.id).dateModified);
        Models.MediaItem renamed=files.transfer(db.getMedia(m.id),new StorageAccess.Ref(null,dir),"renamed.png",true,false,null);assertEquals(time,new File(renamed.path).lastModified());RenameSpec spec=new RenameSpec();spec.pattern="batch_{name}";RenamePlan plan=RenamePlan.preview(context,Collections.singletonList(m.id),spec);plan.execute(context,new TaskUi.Progress(null,null));Models.MediaItem batch=db.getMedia(m.id);assertEquals(time,new File(batch.path).lastModified());files.trash(batch,null);assertEquals(time,new File(db.getMedia(m.id).path).lastModified());files.restore(db.getMedia(m.id),null);Models.MediaItem restored=db.getMedia(m.id);assertEquals(time,new File(restored.path).lastModified());assertEquals(time,restored.dateModified);assertArrayEquals(bytes,Files.readAllBytes(new File(restored.path).toPath()));
    }
    @Test public void legacyTrashRestoreUsesRetainedOriginalTimestamp()throws Exception{
        Models.MediaItem m=media("legacy-time.png");long time=1670000000000L;assertTrue(new File(m.path).setLastModified(time));FileOperations files=new FileOperations(context);files.trash(m,null);Models.MediaItem archived=db.getMedia(m.id);assertTrue(new File(archived.path).setLastModified(time+100000));files.restore(archived,null);assertEquals(time,new File(db.getMedia(m.id).path).lastModified());
    }
    @Test public void explicitMediaTimeOrdersSurvivePreferenceRead(){
        var prefs=context.getSharedPreferences("display",0);
        for(String sort:new String[]{"modified","collected","taken","takenModified","date","oldest"}){
            prefs.edit().putString("sort",sort).commit();
            LibraryQuery query=new LibraryQuery();DisplayOptions.apply(context,query);
            String expected="date".equals(sort)||"oldest".equals(sort)?"modified":sort;
            assertEquals(expected,query.sort);assertEquals(expected,prefs.getString("sort",""));
            DisplayOptions.applyMedia(context,query);assertEquals(expected,query.sort);
        }
    }
}
