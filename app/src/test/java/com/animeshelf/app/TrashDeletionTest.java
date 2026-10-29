package com.animeshelf.app;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.json.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class TrashDeletionTest {
    Context context;AppDatabase db;File directory;
    @Before public void setup()throws Exception{
        context=RuntimeEnvironment.getApplication();
        java.lang.reflect.Field field=AppDatabase.class.getDeclaredField("INSTANCE");field.setAccessible(true);
        AppDatabase previous=(AppDatabase)field.get(null);if(previous!=null)previous.close();field.set(null,null);
        context.deleteDatabase("anime_shelf.db");db=AppDatabase.get(context);db.getWritableDatabase();
        directory=new File(context.getFilesDir(),"delete-"+UUID.randomUUID());assertTrue(directory.mkdirs());
        if(ThumbnailLoader.INSTANCE!=null)ThumbnailLoader.INSTANCE.workers.shutdownNow();ThumbnailLoader.INSTANCE=null;
    }
    Models.MediaItem media(String name)throws Exception{
        File file=new File(directory,name);Files.write(file.toPath(),("bytes:"+name).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Models.MediaItem m=new Models.MediaItem();m.name=name;m.path=file.getAbsolutePath();m.uri=Uri.fromFile(file).toString();m.relativePath="Test/";m.volume="primary";m.mime="image/png";m.size=file.length();m.id=db.upsertMedia(m);return db.getMedia(m.id);
    }
    int count(String table){try(Cursor q=db.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM "+table,null)){q.moveToFirst();return q.getInt(0);}}
    @Test public void cascadeMustNotRecreateSidecarJobForDeletedParent()throws Exception{
        Models.MediaItem item=media("tagged.png");db.addTagToMedia(item.id,"保留标签词典","MANUAL",1);db.setRating(item.id,4);
        db.getWritableDatabase().delete("media","id=?",new String[]{""+item.id});
        assertNull(db.getMedia(item.id));assertEquals(0,count("media_tags"));assertEquals(0,count("sidecar_jobs"));assertEquals(1,count("tags"));
        try(Cursor q=db.getReadableDatabase().rawQuery("PRAGMA foreign_key_check",null)){assertFalse(q.moveToFirst());}
    }
    @Test public void purgeRemovesFilesAndDependentReferencesButKeepsOtherPicturesAndVocabulary()throws Exception{
        Models.MediaItem item=media("dependencies.png"),other=media("keep.png");long tag=db.createTag("共享标签"),album=db.createAlbum("保留相册",null,false,null);
        db.addTagToMedia(item.id,tag,"MANUAL",1);db.addTagToMedia(other.id,tag,"MANUAL",1);
        LibraryOps ops=new LibraryOps(context);ops.edit(Collections.singletonList(item.id),"评分",id->db.setRating(id,5),null);ops.addAlbum(album,Arrays.asList(item.id,other.id),null);
        db.getWritableDatabase().execSQL("UPDATE tags SET cover_media_id=? WHERE id=?",new Object[]{item.id,tag});
        db.getWritableDatabase().execSQL("INSERT INTO suggestions(media_id,tag_name,confidence,status) VALUES(?,'旧建议',1,'ACCEPTED')",new Object[]{item.id});
        db.getWritableDatabase().execSQL("INSERT INTO import_staging(job,media_id,data) VALUES('job',?,'{}')",new Object[]{item.id});
        new FileOperations(context).trash(item,null);File bucket=new File(db.getMedia(item.id).path).getParentFile();
        new TrashPurger(context).purge(item.id,null);
        assertFalse(bucket.exists());assertNull(db.getMedia(item.id));assertNotNull(db.getMedia(other.id));assertTrue(new File(other.path).isFile());
        assertEquals(1,count("media_tags"));assertEquals(1,count("album_items"));assertEquals(0,count("suggestions"));assertEquals(0,count("import_staging"));assertEquals(1,count("sidecar_jobs"));assertEquals(0,count("file_journal"));
        assertNotNull(db.getTag(tag));assertNotNull(db.getAlbum(album));assertEquals(0,db.getAlbum(album).coverMediaId);
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT cover_media_id FROM tags WHERE id=?",new String[]{""+tag})){assertTrue(q.moveToFirst());assertEquals(0,q.getLong(0));}
        assertEquals(1,count("edit_history"));try(Cursor q=db.getReadableDatabase().rawQuery("SELECT payload FROM edit_history",null)){assertTrue(q.moveToFirst());JSONArray added=new JSONObject(q.getString(0)).getJSONArray("added");assertEquals(1,added.length());assertEquals(other.id,added.getLong(0));}
        assertFalse(new SidecarManager(context,db).exportById(item.id,true));assertFalse(new SidecarManager(context,db).importSidecar(item,true));
        XmpCodec.Data stale=new XmpCodec.Data();stale.tags.add("过期扫描");stale.tagsPresent=true;EmbeddedMetadata.apply(context,item,stale);assertEquals(1,count("tags"));
        new LibraryOps(context).undo(new TaskUi.Progress(null,null));assertEquals(0,count("album_items"));
        try(Cursor q=db.getReadableDatabase().rawQuery("PRAGMA foreign_key_check",null)){assertFalse(q.moveToFirst());}
    }
    @Test public void purgeDeletesCanonicalAndLegacySidecarsWithoutParsingTheirContents()throws Exception{
        Models.MediaItem item=media("legacy.png");File legacy=new File(directory,"legacy.png.xmp");Files.write(legacy.toPath(),"<broken>".getBytes());
        new FileOperations(context).trash(item,null);Models.MediaItem archived=db.getMedia(item.id);File bucket=new File(archived.path).getParentFile();
        Files.write(new File(bucket,"legacy.xmp").toPath(),"other broken data".getBytes());new TrashPurger(context).purge(item.id,null);
        assertFalse(bucket.exists());assertFalse(legacy.exists());assertNull(db.getMedia(item.id));
    }
    @Test public void unexpectedBucketContentsStopBeforeAnyFileIsRemoved()throws Exception{
        Models.MediaItem item=media("extra.png");new FileOperations(context).trash(item,null);File archived=new File(db.getMedia(item.id).path),extra=new File(archived.getParentFile(),"unrelated.txt");Files.write(extra.toPath(),new byte[]{1,2});
        try{new TrashPurger(context).purge(item.id,null);fail("Unknown files must stop purge");}catch(IOException expected){assertTrue(expected.getMessage().contains("其他文件"));}
        assertTrue(archived.exists());assertTrue(extra.exists());assertNotNull(db.getMedia(item.id));
    }
    JSONObject start(Models.MediaItem item)throws Exception{
        TrashPurger purger=new TrashPurger(context);StorageAccess.Ref dir=purger.checkedDirectory(item);JSONObject manifest=purger.prepare(item,dir);FileOperations files=new FileOperations(context);long journal=files.journal(item.id,"PURGE",dir,dir,manifest);files.state(journal,"PURGING");return manifest;
    }
    @Test public void retryCompletesAfterOneMemberWasDeletedAndRestorationIsBlocked()throws Exception{
        Models.MediaItem item=media("interrupted.png");FileOperations files=new FileOperations(context);files.trash(item,null);Models.MediaItem archived=db.getMedia(item.id);File bucket=new File(archived.path).getParentFile();start(archived);assertTrue(new File(archived.path).delete());
        try{files.restore(archived,null);fail("A partially deleted image must not be restored");}catch(IOException expected){assertTrue(expected.getMessage().contains("永久清理"));}
        assertEquals(1,files.recover(new TaskUi.Progress(null,null)));assertNull(db.getMedia(item.id));assertFalse(bucket.exists());
    }
    @Test public void changedMemberAfterInterruptionIsRetainedForReview()throws Exception{
        Models.MediaItem item=media("changed.png");new FileOperations(context).trash(item,null);Models.MediaItem archived=db.getMedia(item.id);File bucket=new File(archived.path).getParentFile(),xmp=new File(bucket,"changed.xmp");start(archived);assertTrue(new File(archived.path).delete());byte[] changed="external edit".getBytes();Files.write(xmp.toPath(),changed);
        try{new TrashPurger(context).purge(item.id,null);fail("Changed members must survive retry");}catch(IOException expected){assertTrue(expected.getMessage().contains("已变化"));}
        assertArrayEquals(changed,Files.readAllBytes(xmp.toPath()));assertNotNull(db.getMedia(item.id));
    }
    @Test public void activeAndLegacyRecordsCannotDeleteOriginals()throws Exception{
        Models.MediaItem item=media("active.png");TrashPurger purger=new TrashPurger(context);
        try{purger.purge(item.id,null);fail("Active image must survive");}catch(IOException expected){}assertTrue(new File(item.path).isFile());
        db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{item.id});
        try{purger.purge(item.id,null);fail("Legacy record must not delete original");}catch(IOException expected){assertTrue(expected.getMessage().contains("没有可核实"));}assertTrue(new File(item.path).isFile());
    }
    @Test public void unresolvedMoveAndCancellationKeepTheRecordAndFiles()throws Exception{
        Models.MediaItem item=media("pending.png");new FileOperations(context).trash(item,null);Models.MediaItem archived=db.getMedia(item.id);File target=new File(archived.path);
        db.getWritableDatabase().execSQL("UPDATE file_journal SET status='COMMITTED' WHERE media_id=?",new Object[]{item.id});
        try{new TrashPurger(context).purge(item.id,null);fail("Incomplete transfer must finish first");}catch(IOException expected){assertTrue(expected.getMessage().contains("未完成"));}assertTrue(target.exists());
        db.getWritableDatabase().execSQL("UPDATE file_journal SET status='COMPLETE' WHERE media_id=?",new Object[]{item.id});TaskUi.Progress p=new TaskUi.Progress(null,null);p.cancelled=true;
        try{new TrashPurger(context).purge(item.id,p);fail("Cancellation must preserve files");}catch(Exception expected){}assertTrue(target.exists());assertNotNull(db.getMedia(item.id));
    }
    @Test public void excludedTrashIsIncludedAndStaleScannerCannotRecreateDeletedImage()throws Exception{
        Models.MediaItem item=media("scan.png");new FileOperations(context).trash(item,null);db.getWritableDatabase().execSQL("UPDATE media SET excluded=1 WHERE id=?",new Object[]{item.id});
        LibraryQuery query=new LibraryQuery();query.filter="trash";assertEquals(Collections.singletonList(item.id),query.ids(db));
        new TrashPurger(context).purge(item.id,null);assertEquals(0,new MediaScanner(context,db).indexBatch(Collections.singletonList(item),123));assertEquals(0,count("media"));
        assertTrue(TrashPurger.trashPath("Pictures/.animeshelf-trash/123/"));assertFalse(TrashPurger.trashPath("Pictures/my.animeshelf-trash/"));
    }
    @Test public void purgeInvalidatesOnlyMatchingNewCachesAndRemovesOpaqueLegacyCache()throws Exception{
        Models.MediaItem item=media("cache.png"),other=media("other.png");new FileOperations(context).trash(item,null);ThumbnailLoader loader=ThumbnailLoader.get(context);
        String targetHash=StorageAccess.hash(item.uri.getBytes(java.nio.charset.StandardCharsets.UTF_8)),otherHash=StorageAccess.hash(other.uri.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        File target=new File(loader.disk,targetHash+"-test.webp"),keep=new File(loader.disk,otherHash+"-test.webp"),legacy=new File(loader.disk,targetHash+".webp");for(File f:Arrays.asList(target,keep,legacy))Files.write(f.toPath(),new byte[]{3});
        loader.memory.put(item.uri+"@128@0:0",android.graphics.Bitmap.createBitmap(2,2,android.graphics.Bitmap.Config.ARGB_8888));loader.memory.put(other.uri+"@128@0:0",android.graphics.Bitmap.createBitmap(2,2,android.graphics.Bitmap.Config.ARGB_8888));
        context.getSharedPreferences("viewPositions",0).edit().putFloat(item.uri+"@1z",2).putFloat(other.uri+"@1z",2).commit();
        new TrashPurger(context).purge(item.id,null);assertFalse(target.exists());assertFalse(legacy.exists());assertTrue(keep.exists());assertNull(loader.memory.get(item.uri+"@128@0:0"));assertNotNull(loader.memory.get(other.uri+"@128@0:0"));assertFalse(context.getSharedPreferences("viewPositions",0).contains(item.uri+"@1z"));assertTrue(context.getSharedPreferences("viewPositions",0).contains(other.uri+"@1z"));
    }
    @Test public void migrationFromInstalledSchemaSevenReplacesBrokenTrigger()throws Exception{
        Models.MediaItem item=media("upgrade.png");db.addTagToMedia(item.id,"迁移保留","MANUAL",1);
        db.getWritableDatabase().execSQL("DROP TRIGGER dirty_tag_DELETE");db.getWritableDatabase().execSQL("CREATE TRIGGER dirty_tag_DELETE AFTER DELETE ON media_tags BEGIN INSERT OR REPLACE INTO sidecar_jobs(media_id) VALUES(OLD.media_id); END");db.getWritableDatabase().setVersion(7);db.close();
        java.lang.reflect.Field field=AppDatabase.class.getDeclaredField("INSTANCE");field.setAccessible(true);field.set(null,null);db=AppDatabase.get(context);assertEquals(AppDatabase.DB_VERSION,db.getWritableDatabase().getVersion());
        db.getWritableDatabase().delete("media","id=?",new String[]{""+item.id});assertNull(db.getMedia(item.id));assertEquals(1,count("tags"));assertEquals(0,count("sidecar_jobs"));
    }
    @Implements(android.os.Environment.class) public static class PermissionEnvironment extends org.robolectric.shadows.ShadowEnvironment {
        static boolean allowed;
        @Implementation(minSdk=30) protected static boolean isExternalStorageManager(){return allowed;}
    }
    @Test @Config(sdk=34,shadows=PermissionEnvironment.class) public void unifiedPermissionUsesLocalDirectoryAndPackageSettings()throws Exception{
        Models.MediaItem item=media("permission.png");item.documentParent="content://com.android.externalstorage.documents/tree/primary%3APictures/document/primary%3APictures";
        PermissionEnvironment.allowed=true;
        assertTrue(StorageAccess.allFilesAccess());assertEquals(directory,new StorageAccess(context).writableDirectory(item).file);
        try(org.robolectric.android.controller.ActivityController<android.app.Activity> controller=Robolectric.buildActivity(android.app.Activity.class).setup()){
            Intent intent=FilePermissionUi.settings(controller.get());assertEquals(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,intent.getAction());assertEquals("package:"+controller.get().getPackageName(),intent.getData().toString());
        }finally{PermissionEnvironment.allowed=false;}
    }
    @Test @Config(sdk=34,shadows=PermissionEnvironment.class) public void deniedUnifiedPermissionDoesNotDeleteOrAutomaticallyReopenSettings()throws Exception{
        PermissionEnvironment.allowed=false;Models.MediaItem item=media("denied.png");String token=SelectionStore.save(context,Collections.singletonList(item.id));
        Intent intent=new Intent(context,TrashActivity.class).putExtra("selection",token);android.os.Bundle saved=new android.os.Bundle();saved.putBoolean("waiting",true);
        try(org.robolectric.android.controller.ActivityController<TrashActivity> controller=Robolectric.buildActivity(TrashActivity.class,intent).create(saved).start().resume().visible()){
            TrashActivity activity=controller.get();activity.requestFolder(item);android.app.AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertEquals("一次授权本机文件",dialog.getButton(-1).getText().toString());
            dialog.getButton(-1).performClick();Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            org.robolectric.shadows.ShadowActivity.IntentForResult started=Shadows.shadowOf(activity).getNextStartedActivityForResult();assertNotNull(started);assertEquals(FilePermissionUi.REQUEST,started.requestCode);assertEquals("package:"+activity.getPackageName(),started.intent.getData().toString());
            activity.onActivityResult(FilePermissionUi.REQUEST,android.app.Activity.RESULT_CANCELED,null);Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertFalse(activity.waiting);assertTrue(activity.status.getText().toString().contains("没有改动"));assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());assertTrue(new File(item.path).exists());assertNotNull(db.getMedia(item.id));
        }
    }
    @Test public void deleteFromTrashOffersPermanentConfirmationAndUsesThePermissionFlow()throws Exception{
        Models.MediaItem item=media("confirmation.png");new FileOperations(context).trash(item,null);
        try(org.robolectric.android.controller.ActivityController<android.app.Activity> controller=Robolectric.buildActivity(android.app.Activity.class).setup()){
            android.app.Activity activity=controller.get();TrashUi.confirm(activity,Collections.singletonList(item.id));android.app.AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(org.robolectric.Shadows.shadowOf(dialog).getTitle().toString().contains("永久删除"));assertTrue(new File(db.getMedia(item.id).path).exists());
            dialog.getButton(-1).performClick();Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();Intent launched=Shadows.shadowOf(activity).getNextStartedActivity();assertNotNull(launched);assertEquals(TrashActivity.class.getName(),launched.getComponent().getClassName());assertTrue(launched.getBooleanExtra("purge",false));assertEquals(Collections.singletonList(item.id),SelectionStore.read(context,launched.getStringExtra("selection")));assertNotNull(db.getMedia(item.id));
        }
    }
    @Test public void sidecarRecoveryIntentsAreRemovedSoTheQueueCannotRecreateDeletedXmp()throws Exception{
        Models.MediaItem item=media("recovery.png");FileOperations files=new FileOperations(context);StorageAccess.Ref originalDir=files.storage.directory(item);files.trash(item,null);Models.MediaItem archived=db.getMedia(item.id);StorageAccess.Ref dir=files.storage.directory(archived);
        for(StorageAccess.Ref target:Arrays.asList(originalDir,dir)){
            String hash=StorageAccess.hash((target.token()+"/recovery.xmp").getBytes(java.nio.charset.StandardCharsets.UTF_8));File backup=new File(files.storage.journalDir(),hash+".bak"),journal=new File(files.storage.journalDir(),hash+".json");Files.write(backup.toPath(),"old private metadata".getBytes());Files.write(journal.toPath(),"unresolved intent".getBytes());
        }
        assertEquals(4,Objects.requireNonNull(files.storage.journalDir().list()).length);new TrashPurger(context).purge(item.id,null);assertEquals(0,Objects.requireNonNull(files.storage.journalDir().list()).length);assertEquals(0,files.storage.recover());assertFalse(new File(directory,"recovery.xmp").exists());assertNull(db.getMedia(item.id));
    }
    @Test public void mediaStoreRescanAfterDirectFileRestorePreservesTagsAndIdentity()throws Exception{
        Models.MediaItem item=media("rescan.png");db.addTagToMedia(item.id,"不能丢失","MANUAL",1);db.setRating(item.id,4);FileOperations files=new FileOperations(context);files.trash(item,null);files.restore(db.getMedia(item.id),null);
        Models.MediaItem restored=db.getMedia(item.id);restored.uri="content://media/external_primary/images/media/12345";
        assertEquals(item.id,db.upsertMedia(restored));assertEquals(1,count("media"));assertEquals("不能丢失",db.getTagsForMedia(item.id).get(0).name);assertEquals(4,db.getMedia(item.id).rating);
    }
    @Test @Config(sdk=34,shadows=PermissionEnvironment.class) public void unifiedPermissionCanFinishOldDocumentUrisWithinTheSameVolume()throws Exception{
        PermissionEnvironment.allowed=true;org.robolectric.shadows.ShadowEnvironment.setExternalStorageDirectory(directory.toPath());File folder=new File(directory,"Pictures");assertTrue(folder.mkdir());File image=new File(folder,"old.png");byte[] original={4,5,6};Files.write(image.toPath(),original);
        Uri tree=Uri.parse("content://com.android.externalstorage.documents/tree/primary%3APictures");StorageAccess access=new StorageAccess(context);StorageAccess.Ref ref=new StorageAccess.Ref(android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Pictures/old.png"),null);
        try{
            assertArrayEquals(original,access.read(ref,100));assertEquals(StorageAccess.hash(original),new FileOperations(context).digest(ref));access.delete(ref);assertFalse(image.exists());
            StorageAccess.Ref outside=new StorageAccess.Ref(android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,"primary:../outside.png"),null);
            try{access.resolved(outside);fail("An old document ID must not escape its volume");}catch(IOException expected){assertTrue(expected.getMessage().contains("越过"));}
        }finally{PermissionEnvironment.allowed=false;}
    }
    @Test @Config(sdk=34,shadows=PermissionEnvironment.class) public void writableSharedDirectoryStillNeedsAnActualScopedStorageGrant()throws Exception{
        File shared=new File(context.getFilesDir().getParentFile(),"shared-storage");assertTrue(shared.mkdir());org.robolectric.shadows.ShadowEnvironment.setExternalStorageDirectory(shared.toPath());PermissionEnvironment.allowed=false;StorageAccess access=new StorageAccess(context);
        assertTrue("This reproduces the misleading filesystem write flag",shared.canWrite());assertTrue(access.requiresDirectoryGrant(shared));assertFalse(access.requiresDirectoryGrant(context.getFilesDir()));
        Models.MediaItem item=new Models.MediaItem();item.path=new File(shared,"photo.jpg").getAbsolutePath();item.volume="primary";item.relativePath="";
        try{access.writableDirectory(item);fail("A directory mode flag must not bypass the actual grant");}catch(StorageAccess.DirectoryAccessRequired expected){}
        try{PermissionEnvironment.allowed=true;assertFalse(access.requiresDirectoryGrant(shared));assertEquals(shared,access.writableDirectory(item).file);}finally{PermissionEnvironment.allowed=false;}
    }
}
