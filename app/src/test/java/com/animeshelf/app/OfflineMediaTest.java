package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class OfflineMediaTest {
 MediaBrowseTest f;
 @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
 @Test public void unavailableRecordMovesIntoOfflineListWithoutChangingAnnotations()throws Exception{Models.MediaItem before=f.db.getMedia(f.first);assertEquals(1,OfflineMedia.reconcile(f.c,m->m.id!=f.first));LibraryQuery offline=new LibraryQuery();offline.filter="offline";assertEquals(Collections.singletonList(f.first),offline.ids(f.db));assertEquals(Collections.singletonList(f.second),new LibraryQuery().ids(f.db));assertEquals(4,f.db.getMedia(f.first).rating);assertEquals(before.dateModified,f.db.getMedia(f.first).dateModified);assertEquals(1,f.db.getTagsForMedia(f.first).size());assertEquals(2,f.db.getReadableDatabase().compileStatement("SELECT COUNT(*) FROM album_items").simpleQueryForLong());}
 @Test public void cacheAndImageFormatAreNotAvailabilitySignals()throws Exception{File file=new File(f.c.getCacheDir(),"not-an-image.jpg");Files.write(file.toPath(),new byte[]{1,2,3});Models.MediaItem m=f.db.getMedia(f.first);m.uri=Uri.fromFile(file).toString();m.path=file.getAbsolutePath();assertTrue(OfflineMedia.available(f.c,m));assertTrue(file.delete());assertFalse(OfflineMedia.available(f.c,m));}
 @Test public void concurrentMoveAndUnfinishedFileTaskCannotBeMarkedOffline()throws Exception{new FileOperations(f.c).journal(f.first,"MOVE",new StorageAccess.Ref(null,f.c.getCacheDir()),new StorageAccess.Ref(null,f.c.getCacheDir()),new org.json.JSONObject());assertEquals(0,OfflineMedia.reconcile(f.c,m->{if(m.id==f.second)f.db.getWritableDatabase().execSQL("UPDATE media SET uri='content://new/location' WHERE id=?",new Object[]{m.id});return false;}));assertFalse(f.db.getMedia(f.first).offline);assertFalse(f.db.getMedia(f.second).offline);}
 @Test public void existingOfflineAndOwnTrashAreNotReclassified()throws Exception{f.db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{f.first});f.db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{f.second});assertEquals(0,OfflineMedia.reconcile(f.c,m->{fail("These records must not be probed");return true;}));assertTrue(f.db.getMedia(f.first).offline);assertFalse(f.db.getMedia(f.second).offline);}
 @Test public void openingOfflinePageChecksFilesAndRefreshesItsCount()throws Exception{File live=new File(f.c.getCacheDir(),"live-record.jpg");Files.write(live.toPath(),new byte[]{8});f.db.getWritableDatabase().execSQL("UPDATE media SET uri=?,path=? WHERE id=?",new Object[]{Uri.fromFile(live).toString(),live.getAbsolutePath(),f.second});try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",0)).setup()){MainActivity a=h.get();a.navigate(NavigationMenu.OFFLINE);assertNull(org.robolectric.shadows.ShadowProgressDialog.getLatestDialog());OfflineMedia.executor.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);for(int n=0;n<5;n++){TaskUi.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);Shadows.shadowOf(Looper.getMainLooper()).idle();PagedGrid pager=(PagedGrid)f.field(a,"photosPager");f.drain(pager);}PagedGrid pager=(PagedGrid)f.field(a,"photosPager");assertEquals("offline",pager.query.filter);assertEquals(1,pager.total);assertEquals(f.first,pager.adapter.getItem(0).id);assertEquals(1,NavigationMenu.counts(f.db).get(NavigationMenu.OFFLINE).intValue());}}
}
