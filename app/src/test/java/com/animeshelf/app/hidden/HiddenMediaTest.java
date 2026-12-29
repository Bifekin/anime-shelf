package com.animeshelf.app.hidden;

import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.FileOperations;
import com.animeshelf.app.LibraryBackup;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.LocalFileMove;
import com.animeshelf.app.Models;
import com.animeshelf.app.ShareProvider;
import com.animeshelf.app.SidecarManager;
import com.animeshelf.app.StorageAccess;
import com.animeshelf.app.XmpCodec;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowEnvironment;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, shadows={HiddenMediaTest.LocalRename.class, HiddenMediaTest.FileStat.class},
        instrumentedPackages={"com.animeshelf.app"})
public class HiddenMediaTest {
    @Rule public TemporaryFolder temporary=new TemporaryFolder();
    private AppDatabase library;
    private SQLiteDatabase sql;
    private File root;
    private File pictures;

    @Before public void setup() throws Exception {
        Context context=RuntimeEnvironment.getApplication();
        java.lang.reflect.Field singleton=AppDatabase.class.getDeclaredField("INSTANCE");
        singleton.setAccessible(true);
        AppDatabase previous=(AppDatabase)singleton.get(null);
        if(previous!=null)previous.close();
        singleton.set(null,null);
        context.deleteDatabase("anime_shelf.db");
        java.lang.reflect.Field tasks=com.animeshelf.app.FileJobs.class.getDeclaredField("instance");
        tasks.setAccessible(true);
        android.database.sqlite.SQLiteOpenHelper oldTasks=(android.database.sqlite.SQLiteOpenHelper)tasks.get(null);
        if(oldTasks!=null)oldTasks.close();
        tasks.set(null,null);
        context.deleteDatabase("file_tasks.db");
        root=temporary.newFolder().getCanonicalFile();
        ShadowEnvironment.setExternalStorageDirectory(root.toPath());
        FileStat.device=1;
        FileStat.otherVolume=null;
        FileStat.virtualInodes=false;
        FileStat.renameCalls=0;
        FileStat.renameError=0;
        FileStat.directoryStats.clear();
        LocalRename.conflictingTarget=null;
        LocalRename.forcedOutcome=null;
        pictures=new File(root,"Pictures");
        assertTrue(pictures.mkdir());
        library=AppDatabase.get(context);
        sql=library.getWritableDatabase();
        if(HiddenPrefs.showHiddenInApp())HiddenRepository.toggleInAppVisibility();
    }

    @Test public void roundTripKeepsMetadataVectorsAndRestoresNewXmpBesideNumberedImage() throws Exception {
        Models.MediaItem original=image("sample.jpg",1);
        long id=original.id;
        sql.execSQL("INSERT INTO image_search_features"
                +"(media_id,version,uri,bytes,modified,width,height,summary)"
                +" VALUES(?,?,?,?,?,?,?,?)",
                new Object[]{id,com.animeshelf.app.ImageSearchIndex.VERSION,original.uri,original.size,original.dateModified,0,0,new byte[]{5}});
        sql.execSQL("INSERT INTO duplicate_checks(media_id,uri,indexed_size,modified,hash) VALUES(?,?,?,?,?)",
                new Object[]{id,original.uri,original.size,original.dateModified,"known"});
        var engine=com.animeshelf.app.AssistEngine.HARUKA;
        sql.execSQL("INSERT INTO "+engine.table+"(media_id,model,uri,bytes,modified,width,height,scores)"
                +" VALUES(?,?,?,?,?,?,?,?)",
                new Object[]{id,engine.id,original.uri,original.size,original.dateModified,original.width,original.height,new byte[]{8}});
        HiddenRepository repo=new HiddenRepository(library);
        assertEquals(1,repo.hideMedia(List.of(id),null,()->false).succeeded());
        Models.MediaItem hidden=library.getMedia(id);
        assertTrue(hidden.hidden);
        assertIndexUris(id,hidden.uri);
        assertEquals(original.relativePath,hidden.relativePath);
        assertEquals(original.name,hidden.name);
        assertEquals(original.dateModified,hidden.dateModified);
        assertFalse(new File(original.path).exists());
        assertTrue(new File(root,".AnimeShelfHidden/.nomedia").isFile());
        assertEquals(0,new LibraryQuery().count(library));
        LibraryQuery query=new LibraryQuery();
        query.filter="hidden";
        assertEquals(1,query.count(library));
        assertThrows(IllegalArgumentException.class,()->ShareProvider.shareUri(library.appContext(),hidden));
        HiddenRepository.toggleInAppVisibility();
        assertEquals(1,new LibraryQuery().count(library));
        HiddenRepository.toggleInAppVisibility();
        assertEquals(0,new LibraryQuery().count(library));
        {
            try(Cursor c=sql.rawQuery("SELECT uri,summary FROM image_search_features WHERE media_id=?",new String[]{""+id})){
                assertTrue(c.moveToFirst());assertEquals(hidden.uri,c.getString(0));assertArrayEquals(new byte[]{5},c.getBlob(1));
            }
        }
        library.setRating(id,4);
        assertTrue(new SidecarManager(library.appContext(),library).exportById(id));
        File xmp=HiddenStorage.hiddenPath(root,id,".asxmp");
        byte[] annotation=Files.readAllBytes(xmp.toPath());
        Files.write(new File(original.path).toPath(),new byte[]{99});
        assertEquals(1,repo.unhideMedia(List.of(id),null,()->false).succeeded());
        Models.MediaItem visible=library.getMedia(id);
        assertFalse(visible.hidden);
        assertIndexUris(id,visible.uri);
        assertEquals("sample (1).jpg",visible.name);
        assertEquals(4,visible.rating);
        assertArrayEquals(new byte[]{99},Files.readAllBytes(new File(original.path).toPath()));
        assertArrayEquals(annotation,Files.readAllBytes(new File(pictures,"sample (1).xmp").toPath()));
        assertFalse(xmp.exists());
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM hidden_records",null));
    }

    @Test public void ordinaryBackupPreservesHiddenLocationAndUnhideAfterReopen() throws Exception {
        Models.MediaItem original=image("private.jpg",42);
        HiddenRepository repository=new HiddenRepository(library);
        assertEquals(1,repository.hideMedia(List.of(original.id),null,()->false).succeeded());
        String hiddenPath=library.getMedia(original.id).path;
        library.setRating(original.id,4);
        Context context=library.appContext();
        Uri archive=Uri.fromFile(temporary.newFile("library.zip"));
        LibraryBackup.export(context,archive);
        library.setRating(original.id,1);
        library.close();
        LibraryBackup.restore(context,LibraryBackup.inspect(context,archive));

        Models.MediaItem restored=library.getMedia(original.id);
        assertTrue(restored.hidden);
        assertEquals(4,restored.rating);
        assertEquals(hiddenPath,restored.path);
        assertEquals(0,new LibraryQuery().count(library));
        assertFalse(new File(original.path).exists());
        assertEquals(1,new HiddenRepository(library).unhideMedia(List.of(original.id),null,()->false).succeeded());
        assertArrayEquals(new byte[]{42},Files.readAllBytes(new File(original.path).toPath()));
        assertEquals(1,new LibraryQuery().count(library));
    }

    @Test public void customRulesAreUniqueAndOnlyCustomRulesCanBeDeleted() {
        long tag = library.createTag("新标签");
        long builtIn = HiddenRules.rules(library).get(0).id();
        long added = HiddenRules.addTagRule(library,tag,"旧名称");
        assertEquals(added,HiddenRules.addTagRule(library,tag,"新名称"));
        assertEquals(List.of(new HiddenRules.Rule(builtIn,HiddenRules.rules(library).get(0).name(),"rating"),
                new HiddenRules.Rule(added,"新名称","tag")),HiddenRules.rules(library));
        assertFalse(HiddenRules.deleteTagRule(library,builtIn));
        assertTrue(HiddenRules.deleteTagRule(library,added));
        assertFalse(HiddenRules.deleteTagRule(library,added));
        assertEquals(1,HiddenRules.rules(library).size());
    }

    @Test public void mixedRuleHidesVideosAndTheirSidecarsAndRestoresNewLogicalDestination() throws Exception {
        Models.MediaItem image = image("rating.jpg", 31);
        Models.MediaItem mp4 = media("recording.mp4", 32, "video/mp4");
        Models.MediaItem mkv = media("recording2.mkv", 33, "video/x-matroska");
        byte[] annotation = XmpCodec.write(null, List.of("R18"), 3, false);
        for (Models.MediaItem item : List.of(image, mp4, mkv)) {
            library.addTagToMedia(item.id, "R18", "MANUAL", 1);
            String stem = item.name.substring(0, item.name.lastIndexOf('.'));
            Files.write(new File(pictures, stem + ".xmp").toPath(), annotation);
        }
        long rule = HiddenRules.rules(library).get(0).id();
        HiddenRules.Match match = HiddenRules.matchingMedia(library, rule);
        assertEquals(1, match.images());
        assertEquals(2, match.videos());

        File restored = new File(root, "Restored");
        assertTrue(restored.mkdir());
        LocalRename.forcedOutcome = LocalFileMove.Outcome.UNSUPPORTED_NO_REPLACE;
        FileStat.virtualInodes = true;
        HiddenRepository repository = new HiddenRepository(library);
        assertEquals(3, repository.hideByRule(rule, match.ids(), null, () -> false).succeeded());
        assertTrue(library.getMedia(image.id).path.endsWith(".asimg"));
        for (Models.MediaItem video : List.of(mp4, mkv)) {
            Models.MediaItem hidden = library.getMedia(video.id);
            File backing = new File(hidden.path);
            File xmp = new File(backing.getParentFile(), video.id + ".asxmp");
            assertEquals(HiddenStorage.hiddenPath(root, video.id, ".asvid"), backing);
            assertTrue(hidden.video);
            assertTrue(xmp.isFile());
            assertFalse(new File(video.path).exists());
            byte[] mediaBytes = Files.readAllBytes(backing.toPath());
            byte[] xmpBytes = Files.readAllBytes(xmp.toPath());

            String newName = "new-" + video.name;
            repository.relocateHiddenMedia(hidden, restored, newName);
            assertEquals(backing.getPath(), library.getMedia(video.id).path);
            assertFalse(new File(restored, newName).exists());
            assertEquals(1, repository.unhideMedia(List.of(video.id), null, () -> false).succeeded());
            Models.MediaItem visible = library.getMedia(video.id);
            assertFalse(visible.hidden);
            assertTrue(visible.video);
            assertEquals(new File(restored, newName).getPath(), visible.path);
            assertEquals(video.dateModified, visible.dateModified);
            assertArrayEquals(mediaBytes, Files.readAllBytes(new File(visible.path).toPath()));
            File restoredXmp = new File(restored, newName.substring(0, newName.lastIndexOf('.')) + ".xmp");
            assertArrayEquals(xmpBytes, Files.readAllBytes(restoredXmp.toPath()));
            assertFalse(backing.exists());
        }
        assertEquals(10, FileStat.renameCalls);
    }

    @Test public void stopFinishesCurrentPairAndReleasesUntouchedIntents() throws Exception{
        List<Long> ids=new ArrayList<>();
        for(int i=0;i<4;i++){
            ids.add(image("stop"+i+".jpg",i).id);
            Files.write(new File(pictures,"stop"+i+".xmp").toPath(),new byte[]{(byte)i});
        }
        var repo=new HiddenRepository(library);
        File first=new File(pictures,"stop0.jpg");
        var result=repo.hideMedia(ids,null,()->!first.exists());
        assertEquals(1,result.succeeded());
        assertEquals(0,result.skipped());
        assertEquals(3,result.unstarted());
        assertFalse(new File(pictures,"stop0.xmp").exists());
        assertEquals(1,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM hidden_records",null));
        assertEquals(3,repo.hideMedia(ids.subList(1,4),null,()->false).succeeded());
        var restore=repo.unhideMedia(ids,null,first::exists);
        assertEquals(1,restore.succeeded());
        assertEquals(3,restore.unstarted());
        assertTrue(new File(pictures,"stop0.xmp").exists());
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM hidden_records WHERE state<>1",null));
    }
    @Test public void remountAfterInterruptedMoveRequiresPriorDigestForImageAndVideo()throws Exception{
        for(boolean video:new boolean[]{true,false}){
            Models.MediaItem item=video?media("remount.mp4",49,"video/mp4"):image("remount.jpg",49);
            var hidden=journal(item);
            Files.move(new File(item.path).toPath(),hidden.toPath());
            FileStat.virtualInodes=true;
            HiddenRecovery.recover(library);
            assertFalse(library.getMedia(item.id).hidden);
            assertTrue(HiddenStore.protects(sql,item.id));
            sql.execSQL("INSERT INTO duplicate_checks(media_id,uri,indexed_size,modified,hash) VALUES(?,?,?,?,?)",
                    new Object[]{item.id,item.uri,item.size,item.dateModified,StorageAccess.hash(new byte[]{49})});
            HiddenRecovery.recover(library);
            HiddenRecovery.recover(library);
            assertTrue(library.getMedia(item.id).hidden);
            assertEquals(HiddenStorage.identity(hidden),HiddenEngine.load(sql,item.id).imageKey());
            FileStat.virtualInodes=false;
            assertEquals(1,new HiddenRepository(library).unhideMedia(List.of(item.id),null,()->false).succeeded());
            assertArrayEquals(new byte[]{49},Files.readAllBytes(new File(item.path).toPath()));
        }
    }
    @Test public void aReusedHiddenInodeCannotAuthorizeRestoreOrTrash()throws Exception{
        var item=image("wrong.jpg",21);
        var repo=new HiddenRepository(library);
        assertEquals(1,repo.hideMedia(List.of(item.id),null,()->false).succeeded());
        var hidden=library.getMedia(item.id);
        var file=new File(hidden.path);
        Files.write(file.toPath(),new byte[]{8,9});
        String actual=HiddenStorage.identity(file);
        sql.execSQL("UPDATE hidden_records SET image_key=? WHERE media_id=?",new Object[]{
                actual.substring(0,actual.indexOf(':'))+":1:"+file.lastModified()/1000,item.id});
        assertThrows(IOException.class,()->repo.verifiedHiddenFile(hidden));
        assertEquals(0,repo.unhideMedia(List.of(item.id),null,()->false).succeeded());
        assertTrue(library.getMedia(item.id).hidden);
        assertArrayEquals(new byte[]{8,9},Files.readAllBytes(file.toPath()));
    }
    @Test public void changedSizeOrTimeIsNotProvenByTheSameInode(){
        assertFalse(HiddenEngine.sameFile("123:400:567","123:800:567"));
        assertFalse(HiddenEngine.sameFile("123:400:567","123:400:890"));
        assertTrue(HiddenEngine.sameFile("123:400:567","123:400:567"));
    }

    @Test public void recoveryRecognizesAnInterruptedAsvidMove() throws Exception {
        Models.MediaItem original = media("interrupted.mp4", 34, "video/mp4");
        File hidden = journal(original);
        Files.move(new File(original.path).toPath(), hidden.toPath());
        HiddenRecovery.recover(library);
        Models.MediaItem recovered = library.getMedia(original.id);
        assertTrue(recovered.hidden);
        assertTrue(recovered.video);
        assertTrue(recovered.path.endsWith(".asvid"));
        assertArrayEquals(new byte[]{34}, Files.readAllBytes(hidden.toPath()));
    }

    @Test public void interruptedHideRollsBackOrFinishesFromVerifiedDiskState() throws Exception {
        Models.MediaItem moved=image("moved.jpg",11);
        Models.MediaItem unmoved=image("unmoved.jpg",12);
        Models.MediaItem ambiguous=image("ambiguous.jpg",13);
        File translated=journal(moved);
        journal(unmoved);
        File duplicate=journal(ambiguous);
        Files.move(new File(moved.path).toPath(),translated.toPath());
        Files.write(duplicate.toPath(),new byte[]{99});
        FileStat.device=2;
        HiddenRecovery.recover(library);
        assertTrue(library.getMedia(moved.id).hidden);
        assertFalse(library.getMedia(unmoved.id).hidden);
        assertFalse(HiddenStore.protects(sql,unmoved.id));
        assertTrue(HiddenStore.protects(sql,ambiguous.id));
        assertTrue(new File(ambiguous.path).isFile());
        assertArrayEquals(new byte[]{99},Files.readAllBytes(duplicate.toPath()));
        assertEquals(1,new LibraryQuery().count(library));
    }

    @Test public void logicalMoveAndTrashNeverPublishTheHiddenFile() throws Exception {
        Models.MediaItem original=image("private.jpg",21);
        long id=original.id;
        HiddenRepository repo=new HiddenRepository(library);
        assertEquals(1,repo.hideMedia(List.of(id),null,()->false).succeeded());
        File protectedImage=new File(library.getMedia(id).path);
        File target=new File(root,"Moved");
        assertTrue(target.mkdir());
        repo.relocateHiddenMedia(library.getMedia(id),target,"renamed.jpg");
        assertEquals(protectedImage.getPath(),library.getMedia(id).path);
        assertEquals("renamed.jpg",library.getMedia(id).name);
        assertFalse(new File(target,"renamed.jpg").exists());
        com.animeshelf.app.FileOperations files=new com.animeshelf.app.FileOperations(library.appContext());
        files.trash(library.getMedia(id),null);
        assertTrue(protectedImage.isFile());
        assertEquals(0,new LibraryQuery().count(library));
        files.restore(library.getMedia(id),null);
        assertTrue(library.getMedia(id).hidden);
        assertEquals(1,repo.unhideMedia(List.of(id),null,()->false).succeeded());
        assertTrue(new File(target,"renamed.jpg").isFile());
    }

    @Test public void rejectedHiddenMoveThenUnhideAndOrdinaryMoveKeepsThePairVisible() throws Exception {
        root=Files.createTempDirectory(library.appContext().getFilesDir().toPath(),"hidden-move-").toFile().getCanonicalFile();
        ShadowEnvironment.setExternalStorageDirectory(root.toPath());
        pictures=new File(root,"Pictures");
        File movedTo=new File(root,"Moved");
        assertTrue(pictures.mkdir());
        assertTrue(movedTo.mkdir());
        Models.MediaItem original=image("pic.jpg",41);
        long id=original.id;
        library.addTagToMedia(id,"需保留的标签","MANUAL",1);
        assertTrue(new SidecarManager(library.appContext(),library).exportById(id));
        byte[] originalXmp=Files.readAllBytes(new File(pictures,"pic.xmp").toPath());

        HiddenRepository hidden=new HiddenRepository(library);
        FileOperations files=new FileOperations(library.appContext());
        assertEquals(1,hidden.hideMedia(List.of(id),null,()->false).succeeded());
        Models.MediaItem protectedItem=library.getMedia(id);
        File bucket=java.util.Objects.requireNonNull(new File(protectedItem.path).getParentFile());
        StorageAccess.Ref polluted=files.storage.fromToken(bucket.toURI().toASCIIString());
        assertThrows(IOException.class,()->files.transfer(protectedItem,polluted,"pic.jpg",true,false,null));
        assertTrue(library.getMedia(id).hidden);

        assertEquals(1,hidden.unhideMedia(List.of(id),null,()->false).succeeded());
        Models.MediaItem visible=library.getMedia(id);
        assertFalse(visible.hidden);
        assertThrows(IOException.class,()->files.transfer(visible,polluted,"pic.jpg",true,false,null));
        assertThrows(IOException.class,()->files.transfer(visible,polluted,"pic.jpg",false,false,null));
        StorageAccess.Ref normal=files.storage.fromToken(movedTo.toURI().toASCIIString());
        Models.MediaItem moved=files.transfer(visible,normal,"pic.jpg",true,false,null);
        assertFalse(moved.hidden);
        assertEquals(new File(movedTo,"pic.jpg").getPath(),moved.path);
        assertArrayEquals(new byte[]{41},Files.readAllBytes(new File(moved.path).toPath()));
        assertArrayEquals(originalXmp,Files.readAllBytes(new File(movedTo,"pic.xmp").toPath()));
        assertFalse(new File(bucket,"pic.jpg").exists());
        assertFalse(new File(bucket,"pic.xmp").exists());
        LibraryQuery query=new LibraryQuery();
        query.mode="folder";
        query.folder=moved.volume+"|"+com.animeshelf.app.FolderUtils.normalize(moved.relativePath);
        assertEquals(1,query.count(library));
    }

    @Test public void bucketDistributionAndSameVolumeGuard() throws Exception {
        assertEquals("00",HiddenStorage.bucket(256));
        assertEquals("ff",HiddenStorage.bucket(511));
        assertEquals(256,java.util.stream.LongStream.range(0,256).mapToObj(HiddenStorage::bucket).distinct().count());
        File outside=temporary.newFolder();
        assertThrows(IOException.class,()->HiddenStorage.inside(root,new File(outside,"image.jpg")));
        File target=HiddenStorage.hiddenPath(root,42,".asimg");
        HiddenEngine.RunContext run=new HiddenEngine.RunContext();
        assertEquals(root,run.root("primary"));
        assertSame(run.root("primary"),run.root("primary"));
        File bucket=java.util.Objects.requireNonNull(target.getParentFile());
        run.prepareBucket(root,bucket);
        run.prepareBucket(root,HiddenStorage.hiddenPath(root,298,".asimg").getParentFile());
        assertEquals(Integer.valueOf(1),FileStat.directoryStats.get(bucket.getPath()));
        File marker=new File(root,".AnimeShelfHidden/.nomedia");
        assertTrue(marker.isFile());
        assertEquals(0,marker.length());
        assertTrue(marker.delete());
        assertTrue(marker.mkdir());
        run.beginBatch();
        assertThrows(IOException.class,()->run.prepareBucket(root,bucket));
        assertTrue(marker.isDirectory());
    }

    @Test public void videoRoundTripPreservesExistingNonemptyNomedia() throws Exception {
        File directory = new File(root, HiddenStorage.DIRECTORY);
        assertTrue(directory.mkdir());
        File marker = new File(directory, ".nomedia");
        byte[] contents = "media scan state".getBytes(StandardCharsets.UTF_8);
        Files.write(marker.toPath(), contents);
        Models.MediaItem video = media("clip.mp4", 42, "video/mp4");
        HiddenRepository repository = new HiddenRepository(library);
        HiddenRepository.Result result = repository.hideMedia(List.of(video.id), null, () -> false);
        assertEquals(result.reason(), 1, result.succeeded());
        assertFalse(new File(video.path).exists());
        assertTrue(repository.verifiedHiddenFile(library.getMedia(video.id)).getName().endsWith(".asvid"));
        assertArrayEquals(contents, Files.readAllBytes(marker.toPath()));
        assertEquals(1, repository.unhideMedia(List.of(video.id), null, () -> false).succeeded());
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(new File(video.path).toPath()));
        assertArrayEquals(contents, Files.readAllBytes(marker.toPath()));
    }

    @Test public void nomediaDirectoryBlocksVideoWithoutMovingOriginal() throws Exception {
        File marker = new File(root, HiddenStorage.DIRECTORY + "/.nomedia");
        assertTrue(marker.mkdirs());
        Models.MediaItem video = media("original.mp4", 43, "video/mp4");
        HiddenRepository.Result result = new HiddenRepository(library).hideMedia(List.of(video.id), null, () -> false);
        assertEquals(0, result.succeeded());
        assertEquals(1, result.skipped());
        assertTrue(result.reason().contains(".nomedia"));
        assertTrue(marker.isDirectory());
        assertEquals(video.path, library.getMedia(video.id).path);
        assertArrayEquals(new byte[]{43}, Files.readAllBytes(new File(video.path).toPath()));
    }

    @Test public void batchesSkipUnavailableMediaAndRecheckWriteJournalsBetweenBatches() throws Exception {
        List<Long> ids=new ArrayList<>();
        for(int i=0;i<HiddenEngine.BATCH_SIZE+4;i++)ids.add(image("batch-"+i+".jpg",i).id);
        long excluded=ids.get(0), pendingFile=ids.get(1), pendingXmp=ids.get(HiddenEngine.BATCH_SIZE);
        sql.execSQL("UPDATE media SET excluded=1 WHERE id=?",new Object[]{excluded});
        sql.execSQL("INSERT INTO file_journal(media_id,status) VALUES(?,?)",new Object[]{pendingFile,"STAGING"});
        File journalDirectory=new StorageAccess(library.appContext()).journalDir();
        Files.write(new File(journalDirectory,"unrelated.json").toPath(),new byte[]{7});
        File pending=new File(journalDirectory,StorageAccess.hash((pictures.toURI().toASCIIString()
                +"/batch-"+HiddenEngine.BATCH_SIZE+".jpg.xmp").getBytes(StandardCharsets.UTF_8))+".json");
        List<Integer> progress=new ArrayList<>();
        HiddenRepository.Result result=new HiddenRepository(library).hideMedia(ids,count->{
            progress.add(count);
            if(count==HiddenEngine.BATCH_SIZE) {
                try { Files.write(pending.toPath(),new byte[]{4}); }
                catch(IOException error) { throw new AssertionError(error); }
            }
        },()->false);
        assertEquals(List.of(256,260),progress);
        assertEquals(257,result.succeeded());
        assertEquals(3,result.skipped());
        for(long id:List.of(excluded,pendingFile,pendingXmp))assertFalse(library.getMedia(id).hidden);
        assertTrue(new File(library.getMedia(pendingXmp).path).isFile());
    }

    @Test public void rejectsDifferentDeviceAndRollsBackAnXmpTargetConflictWithoutReplacingFiles() throws Exception {
        Models.MediaItem crossing=image("crossing.jpg",3);
        LocalRename.forcedOutcome=LocalFileMove.Outcome.CROSS_DEVICE;
        HiddenRepository repo=new HiddenRepository(library);
        assertEquals(0,repo.hideMedia(List.of(crossing.id),null,()->false).succeeded());
        assertTrue(new File(crossing.path).isFile());
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM hidden_records",null));
        assertEquals(0,FileStat.renameCalls);
        LocalRename.forcedOutcome=null;

        Models.MediaItem pair=image("pair.jpg",4);
        File sidecar=new File(pictures,"pair.xmp");
        Files.write(sidecar.toPath(),new byte[]{12});
        File target=HiddenStorage.hiddenPath(root,pair.id,".asxmp");
        LocalRename.conflictingTarget=target;
        assertEquals(0,repo.hideMedia(List.of(pair.id),null,()->false).succeeded());
        assertFalse(library.getMedia(pair.id).hidden);
        assertTrue(new File(pair.path).isFile());
        assertArrayEquals(new byte[]{12},Files.readAllBytes(sidecar.toPath()));
        assertArrayEquals(new byte[]{99},Files.readAllBytes(target.toPath()));
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM hidden_records",null));
    }

    @Test public void fallbackRoundTripAcceptsVirtualDeviceAndInodeChanges() throws Exception {
        Models.MediaItem item=image("virtual.jpg",52);
        File original=new File(item.path);
        File sidecar=new File(pictures,"virtual.xmp");
        Files.write(sidecar.toPath(),new byte[]{31});
        String originalKey=HiddenStorage.identity(original);
        FileStat.otherVolume=HiddenStorage.hiddenPath(root,item.id,".asimg").getParentFile();
        FileStat.virtualInodes=true;
        LocalRename.forcedOutcome=LocalFileMove.Outcome.UNSUPPORTED_NO_REPLACE;

        HiddenRepository repository=new HiddenRepository(library);
        assertEquals(1,repository.hideMedia(List.of(item.id),null,()->false).succeeded());
        assertFalse(original.exists());
        assertFalse(sidecar.exists());
        HiddenEngine.Entry record=java.util.Objects.requireNonNull(HiddenEngine.load(sql,item.id));
        assertEquals(HiddenStorage.identity(record.hidden()),record.imageKey());
        assertNotEquals(originalKey,record.imageKey());
        assertEquals(HiddenStorage.identity(record.hiddenSidecar()),record.sidecarKey());
        assertEquals(record.hidden(),repository.verifiedHiddenFile(library.getMedia(item.id)));

        LocalRename.conflictingTarget=sidecar;
        assertEquals(0,repository.unhideMedia(List.of(item.id),null,()->false).succeeded());
        assertEquals(record.hidden(),repository.verifiedHiddenFile(library.getMedia(item.id)));
        assertFalse(original.exists());
        assertArrayEquals(new byte[]{99},Files.readAllBytes(sidecar.toPath()));
        assertArrayEquals(new byte[]{31},Files.readAllBytes(record.hiddenSidecar().toPath()));

        Files.delete(sidecar.toPath());
        LocalRename.conflictingTarget=null;
        assertEquals(1,repository.unhideMedia(List.of(item.id),null,()->false).succeeded());
        assertArrayEquals(new byte[]{52},Files.readAllBytes(original.toPath()));
        assertArrayEquals(new byte[]{31},Files.readAllBytes(sidecar.toPath()));
        assertEquals(6,FileStat.renameCalls);
        assertFalse(library.getMedia(item.id).hidden);
    }

    @Test public void fallbackChecksConflictsIdentityAndKernelCrossDeviceError() throws Exception {
        File from=new File(image("original.jpg",1).path);
        String proof=HiddenStorage.identity(from);
        File to=new File(pictures,"existing.jpg");
        Files.write(to.toPath(),new byte[]{3});
        LocalRename.forcedOutcome=LocalFileMove.Outcome.UNSUPPORTED_NO_REPLACE;
        assertThrows(FileOperations.TargetConflict.class,()->HiddenStorage.moveVerified(root,from,to,proof));
        assertArrayEquals(new byte[]{3},Files.readAllBytes(to.toPath()));

        File vacant=new File(pictures,"vacant.jpg");
        Files.write(from.toPath(),new byte[]{8,9});
        assertThrows(IOException.class,()->HiddenStorage.moveVerified(root,from,vacant,proof));
        assertEquals(0,FileStat.renameCalls);

        String updated=HiddenStorage.identity(from);
        FileStat.renameError=OsConstants.EXDEV;
        assertThrows(IOException.class,()->HiddenStorage.moveVerified(root,from,vacant,updated));
        assertFalse(vacant.exists());
        assertArrayEquals(new byte[]{8,9},Files.readAllBytes(from.toPath()));
        assertEquals(1,FileStat.renameCalls);
    }

    @Test public void mediaStoreCallbacksBatchDeletesAndKeepFailedOrSupersededRows() throws Exception {
        Map<String,List<HiddenRecovery.Sync>> scans=new HashMap<>();
        List<HiddenRecovery.Sync> rows=new ArrayList<>();
        for(int index=0;index<320;index++){
            Models.MediaItem item=image("sync-"+index+".jpg",index);
            android.content.ContentValues values=new android.content.ContentValues();
            values.put("media_id",item.id);
            values.put("old_uri",item.uri);
            values.put("path",item.path);
            values.put("hide",index==2?1:0);
            long rowId=sql.insertOrThrow("hidden_store_sync",null,values);
            HiddenRecovery.Sync row=new HiddenRecovery.Sync(rowId,item.id,item.uri,item.path,index==2);
            rows.add(row);
            scans.put(item.path,List.of(row));
        }
        List<Runnable> cleanup=Collections.synchronizedList(new ArrayList<>());
        HiddenRecovery.ScanCompletion completion=new HiddenRecovery.ScanCompletion(sql,scans,cleanup::add);
        ExecutorService callbacks=Executors.newFixedThreadPool(8);
        try {
            List<Future<?>> submitted=new ArrayList<>();
            for(HiddenRecovery.Sync row:rows){
                submitted.add(callbacks.submit(()->completion.accept(row.path(),
                        row.hide() || row==rows.get(0)?null:Uri.parse("content://media/external/images/1"))));
            }
            for(Future<?> result:submitted)result.get();
        }finally{callbacks.shutdownNow();}
        HiddenRecovery.Sync replaced=rows.get(1);
        sql.execSQL("INSERT OR REPLACE INTO hidden_store_sync(media_id,old_uri,path,hide) VALUES(?,?,?,0)",
                new Object[]{replaced.id(),replaced.oldUri(),replaced.path()});
        completion.accept(rows.get(3).path(),null);
        assertEquals(3,cleanup.size());
        for(Runnable batch:cleanup)batch.run();
        assertEquals(2,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM hidden_store_sync",null));
        assertEquals(1,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM hidden_store_sync WHERE media_id=?",
                HiddenStore.args(rows.get(0).id())));
        assertEquals(1,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM hidden_store_sync WHERE media_id=?",
                HiddenStore.args(replaced.id())));
    }

    private void assertIndexUris(long id,String expected){
        assertEquals(expected,DatabaseUtils.stringForQuery(sql,"SELECT uri FROM duplicate_checks WHERE media_id=?",HiddenStore.args(id)));
        assertEquals(expected,DatabaseUtils.stringForQuery(sql,"SELECT uri FROM "+com.animeshelf.app.AssistEngine.HARUKA.table+" WHERE media_id=?",HiddenStore.args(id)));
    }

    private Models.MediaItem image(String name,int data) throws Exception {
        return media(name, data, "image/jpeg");
    }

    private Models.MediaItem media(String name,int data,String mime) throws Exception {
        File file=new File(pictures,name);
        Files.write(file.toPath(),new byte[]{(byte)data});
        Models.MediaItem m=new Models.MediaItem();
        m.name=name;
        m.path=file.getPath();
        m.uri=Uri.fromFile(file).toString();
        m.relativePath="Pictures/";
        m.mime=mime;
        m.video=mime.startsWith("video/");
        m.size=file.length();
        m.dateModified=file.lastModified();
        return library.getMedia(library.upsertMedia(m));
    }

    private File journal(Models.MediaItem item) throws Exception {
        File source=new File(item.path);
        File destination=HiddenStorage.hiddenPath(root,item.id,item.video ? ".asvid" : ".asimg");
        HiddenStorage.prepareHiddenDirectory(root);
        HiddenStorage.prepareBucket(root,destination.getParentFile());
        sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,hidden_path,"
                +"hidden_sidecar_path,volume_key,hidden_at,image_key) VALUES(?,?,?,?,?,?,?,?,?,?)",
                new Object[]{item.id,item.uri,item.path,pictures.getPath(),item.name,destination.getPath(),
                        HiddenStorage.hiddenPath(root,item.id,".asxmp").getPath(),"primary",0,HiddenStorage.identity(source)});
        return destination;
    }

    @Implements(LocalFileMove.class)
    public static class LocalRename {
        static File conflictingTarget;
        static LocalFileMove.Outcome forcedOutcome;
        @Implementation protected static LocalFileMove.Outcome moveOutcome(File from,File to) throws IOException {
            if (to.equals(conflictingTarget)) Files.write(to.toPath(),new byte[]{99});
            if (forcedOutcome != null) return forcedOutcome;
            Files.move(from.toPath(),to.toPath());
            return LocalFileMove.Outcome.MOVED;
        }
    }

    @Implements(Os.class)
    public static class FileStat {
        static long device=1;
        static File otherVolume;
        static boolean virtualInodes;
        static int renameCalls;
        static int renameError;
        static final Map<String,Integer> directoryStats=new ConcurrentHashMap<>();

        @Implementation protected static void rename(String from,String to) throws ErrnoException {
            renameCalls++;
            if(renameError!=0)throw new ErrnoException("rename",renameError);
            try {
                Files.move(new File(from).toPath(),new File(to).toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch(IOException failure) {
                throw new ErrnoException("rename",OsConstants.EIO,failure);
            }
        }
        @Implementation protected static StructStat lstat(String path) throws ErrnoException {
            File file=new File(path);
            if(!file.exists())throw new ErrnoException("lstat",OsConstants.ENOENT);
            try{
                long inode=file.isDirectory()?1:1L+Integer.toUnsignedLong(Arrays.hashCode(Files.readAllBytes(file.toPath())));
                if(virtualInodes&&!file.isDirectory()&&path.contains(HiddenStorage.DIRECTORY))inode+=1L<<33;
                int mode=file.isDirectory()?OsConstants.S_IFDIR:OsConstants.S_IFREG;
                if(file.isDirectory())directoryStats.merge(path,1,Integer::sum);
                long pathDevice=otherVolume!=null&&file.toPath().startsWith(otherVolume.toPath())?device+1:device;
                return new StructStat(pathDevice,inode,mode,1,0,0,0,file.length(),0,file.lastModified()/1000,0,4096,1);
            }catch(IOException error){throw new ErrnoException("lstat",OsConstants.EIO,error);}
        }
    }
}
