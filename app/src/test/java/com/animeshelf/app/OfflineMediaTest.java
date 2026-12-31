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
 @Test public void offlineActionsStayInsideTheLibrary()throws Exception{
  f.db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{f.first});
  try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class).setup()){
   MainActivity a=h.get();
   LibraryQuery q=new LibraryQuery();q.filter="offline";
   var ids=List.of(f.first);
   var bar=SelectionUi.bar(a,()->ids,()->q,()->{});
   var top=SelectionUi.top(a,()->ids,()->q);
   var selection=new StackSelection();selection.add(f.first);
   SelectionUi.updateScope(top,selection,bar);SelectionUi.enabled(bar,true);
   for(int id:new int[]{R.id.btnFileTools,R.id.btnViewerSave})assertEquals(android.view.View.GONE,bar.findViewById(id).getVisibility());
   for(int id:new int[]{R.id.btnShare,R.id.btnSlideshow})assertEquals(android.view.View.GONE,top.findViewById(id).getVisibility());
   assertEquals("移除离线记录",top.findViewById(R.id.btnDelete).getContentDescription());
   for(boolean smart:new boolean[]{false,true}){
    if(smart){q.filter="all";q.mode="smart";}
    var menu=SelectionUi.menu(a,a.findViewById(R.id.topBadge),ids,q,()->{}).getMenu();
    assertEquals(3,menu.size());assertNotNull(menu.findItem(96));assertNotNull(menu.findItem(7));
    assertNotNull(menu.findItem(R.id.btnRating));assertNull(menu.findItem(5));
   }
  }
 }
 @Test public void smartMixedSelectionHidesFileActionsUntilOnlyOnlineRemains()throws Exception{
  f.db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{f.first});
  try(var h=Robolectric.buildActivity(Activity.class).setup()){
   var a=h.get();var q=new LibraryQuery();q.mode="smart";
   var picked=new StackSelection();picked.add(f.first);picked.add(f.second);
   var bar=SelectionUi.bar(a,()->new ArrayList<>(picked),()->q,()->{});
   var top=SelectionUi.top(a,()->new ArrayList<>(picked),()->q);
   a.setContentView(bar);
   for(int expected:new int[]{android.view.View.GONE,android.view.View.VISIBLE}){
    SelectionUi.updateScope(top,picked,bar);SelectionUi.enabled(bar,true);
    // SelectionUi coalesces changes with postOnAnimation. Drain that frame before the worker.
    assertFalse(bar.findViewById(R.id.btnViewerSave).isEnabled());
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(40,java.util.concurrent.TimeUnit.MILLISECONDS);
    TaskUi.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertEquals(expected,bar.findViewById(R.id.btnViewerSave).getVisibility());
    assertEquals(expected==android.view.View.VISIBLE,bar.findViewById(R.id.btnViewerSave).isEnabled());
    assertEquals(expected,top.findViewById(R.id.btnDelete).getVisibility());
    assertEquals(expected,top.findViewById(R.id.btnShare).getVisibility());
    picked.remove(f.first);
   }
  }
 }
 @Test public void openingOfflinePageOnlyReadsRecordedState()throws Exception{
  f.db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{f.first});
  try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",0)).setup()){
   MainActivity a=h.get();a.navigate(NavigationMenu.OFFLINE);
   PagedGrid pager=(PagedGrid)f.field(a,"photosPager");f.drain(pager);
   assertEquals("offline",pager.query.filter);assertEquals(1,pager.total);
   assertEquals(f.first,pager.adapter.getItem(0).id);assertFalse(f.db.getMedia(f.second).offline);
   a.findViewById(R.id.topBadge).performClick();
   var menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu().getMenu();
   assertEquals("重新检查全部离线媒体",menu.findItem(96).getTitle());
   assertEquals("完整检查媒体",menu.findItem(97).getTitle());
  }
 }
}
