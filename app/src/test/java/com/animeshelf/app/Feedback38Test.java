package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class Feedback38Test {
 MediaBrowseTest f;
 @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
 void settle()throws Exception{for(int n=0;n<6;n++){TaskUi.worker.submit(()->{}).get(15,java.util.concurrent.TimeUnit.SECONDS);TaskUi.interactionWorker.submit(()->{}).get(15,java.util.concurrent.TimeUnit.SECONDS);FolderBrowser.filterWorker.submit(()->{}).get(15,java.util.concurrent.TimeUnit.SECONDS);TaskUi.drainAlbumReads();Shadows.shadowOf(Looper.getMainLooper()).idle();}}
 @Test public void offlineIsHiddenFromEveryRegularScopeAndFolderCounts(){f.db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{f.first});for(LibraryQuery q:Arrays.asList(new LibraryQuery(),AlbumSelection.query(f.db.getAlbum(f.album)),CategoryCovers.folderQuery("primary|Pictures/Test"))){assertFalse(q.ids(f.db).contains(f.first));}assertEquals(1,f.db.getAlbum(f.album).count);LibraryQuery offline=new LibraryQuery();offline.filter="offline";
 assertEquals(Collections.singletonList(f.first),offline.ids(f.db));
 assertEquals(1,FolderBrowser.flat(f.db.getFolderTree()).size());}
 @Test public void restoredProviderIdReusesAnnotationsAndAlbumMembership(){
  // With no trusted digest, reattachment requires a known size and modification time.
  f.db.getWritableDatabase().execSQL("UPDATE media SET offline=1,size=300,date_modified=1700000000000 WHERE id=?",new Object[]{f.first});
  Models.MediaItem old=f.db.getMedia(f.first);
  old.uri="content://media/external/images/media/800";
  assertEquals(f.first,f.db.upsertMedia(old));
  assertEquals(4,f.db.getMedia(f.first).rating);
  assertEquals(1,f.db.getTagsForMedia(f.first).size());
  assertEquals(2,f.db.getAlbum(f.album).count);
  assertEquals(2,new LibraryQuery().count(f.db));
 }
 @Test public void missingSizeOrTimeCannotClaimThePreviousProviderIdentity(){
  f.db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{f.first});
  var incoming=f.db.getMedia(f.first);
  incoming.uri="content://media/external/images/media/800";
  long fresh=f.db.upsertMedia(incoming);
  assertNotEquals(f.first,fresh);
  assertTrue(f.db.getMedia(f.first).offline);
  assertEquals(4,f.db.getMedia(f.first).rating);
  assertEquals(0,f.db.getMedia(fresh).rating);
  assertTrue(f.db.getTagsForMedia(fresh).isEmpty());
  assertEquals(1,f.db.getAlbum(f.album).count);
 }
 @Test public void ambiguousOrChangedOfflineIdentityDoesNotStealAnnotations(){Models.MediaItem old=f.db.getMedia(f.first);f.db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{old.id});old.uri="content://restored/different";old.size++;
 assertNotEquals(old.id,f.db.upsertMedia(old));
 assertTrue(f.db.getMedia(f.first).offline);
 assertEquals(4,f.db.getMedia(f.first).rating);}
 @Test public void trashSelectionContainsOnlyRestoreAndDelete()throws Exception{f.db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{f.first});try(ActivityController<GalleryActivity> h=Robolectric.buildActivity(GalleryActivity.class,new Intent(f.c,GalleryActivity.class).putExtra("filter","trash")).setup()){GalleryActivity a=h.get();PagedGrid pager=(PagedGrid)f.field(a,"pager");f.drain(pager);((SelectionDrag)f.field(a,"drag")).begin(0);
 assertEquals(View.GONE,a.findViewById(R.id.selectionBar).getVisibility());LinearLayout top=(LinearLayout)f.field(a,"selectionTop");
 assertEquals(2,top.getChildCount());
 assertEquals("恢复所选图片",top.getChildAt(0).getContentDescription());
 assertEquals("永久删除所选图片",top.getChildAt(1).getContentDescription());}}
 @Test public void trashViewerKeepsInfoAndBlocksEditing()throws Exception{f.db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{f.first});LibraryQuery q=new LibraryQuery();q.filter="trash";try(ActivityController<ViewerActivity> h=Robolectric.buildActivity(ViewerActivity.class,new Intent(f.c,ViewerActivity.class).putExtra("ids",new long[]{f.first}).putExtra("query",q.json())).setup()){ViewerActivity a=h.get();settle();
 assertFalse(a.isFinishing());
 assertTrue(a.readOnly());
 assertEquals(View.GONE,a.findViewById(R.id.btnViewerPanel).getVisibility());
 assertEquals(View.GONE,a.findViewById(R.id.btnMoreViewer).getVisibility());
 assertEquals(View.GONE,a.findViewById(R.id.viewerActionBar).getVisibility());
 assertEquals(View.GONE,a.findViewById(R.id.viewerQuickRating).getVisibility());
 assertEquals(View.VISIBLE,a.findViewById(R.id.viewerFilename).getVisibility());a.quickRating(1);a.fileAction("rename");a.more();
 assertEquals(4,f.db.getMedia(f.first).rating);
 assertNull(Shadows.shadowOf(a).getNextStartedActivity());}}
 @Test public void selectionOnlySlideshowStartsAndBackKeepsCurrentImage()throws Exception{String token=SelectionStore.save(f.c,Arrays.asList(f.second,f.first));try(ActivityController<ViewerActivity> h=Robolectric.buildActivity(ViewerActivity.class,new Intent(f.c,ViewerActivity.class).putExtra("selection",token).putExtra("slideshow",true)).setup()){ViewerActivity a=h.get();for(int n=0;n<30&&!(Boolean)f.field(a,"slideshow");n++){Thread.sleep(20);Shadows.shadowOf(Looper.getMainLooper()).idle();}assertFalse(a.isFinishing());
 assertTrue((Boolean)f.field(a,"slideshow"));
 assertEquals(f.second,((Models.MediaItem)f.field(a,"media")).id);a.onBackPressed();
 assertFalse((Boolean)f.field(a,"slideshow"));
 assertFalse(a.isFinishing());
 assertEquals(f.second,((Models.MediaItem)f.field(a,"media")).id);a.onBackPressed();
 assertTrue(a.isFinishing());}}
 @Test public void folderSelectionMarksCardsOffersSixActionsAndPinWinsSort()throws Exception{try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",3)).setup()){MainActivity a=h.get();settle();FolderBrowser b=(FolderBrowser)f.field(a,"folderBrowser");Models.FolderNode folder=b.adapter.getItem(0);FolderAdapter.Holder vh=b.adapter.onCreateViewHolder(b.grid,0);b.adapter.onBindViewHolder(vh,0);vh.container.performLongClick();
 assertTrue(b.selection.active());
 b.adapter.onBindViewHolder(vh,0);assertTrue(vh.card.isActivated());PopupMenu menu=b.selection.menu();
 assertEquals(6,menu.getMenu().size());menu.getMenu().performIdentifierAction(2,0);settle();
 assertTrue(FolderOps.pinned(a,folder.path));a.getSharedPreferences("display",0).edit().putBoolean("folderAscending",false).apply();b.reload();settle();
 assertEquals(folder.path,b.adapter.getItem(0).path);a.onBackPressed();
 assertFalse(b.selection.active());}}
 @Test public void nestedFolderCoverUsesOnlyDirectMedia(){Models.MediaItem child=f.db.getMedia(f.first);
 LibraryQuery folder=CategoryCovers.folderQuery("primary|Pictures/Test");
 assertNotNull(CategoryCovers.currentAction(folder));CategoryCovers.folder(f.db,folder.folder,child.id);try{CategoryCovers.folder(f.db,"primary|Pictures",child.id);fail();}catch(IllegalArgumentException expected){}Models.FolderNode root=f.db.getChildFolders("primary|Pictures").stream().filter(node->folder.folder.equals(node.path)).findFirst().get();
 assertEquals(child.uri,root.coverUri);assertNull(f.db.getChildFolders("primary|").get(0).coverUri);}
 @Test public void ratingHomeHasSixCoversAndOnlySortAndView()throws Exception{try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",5)).setup()){MainActivity a=h.get();settle();RatingBrowser ratings=(RatingBrowser)f.field(a,"ratingBrowser");
 assertEquals(6,ratings.rows.size());
 assertEquals(5,ratings.rows.get(0).id);
 assertEquals(0,ratings.rows.get(5).id);
 assertEquals(View.VISIBLE,a.findViewById(R.id.btnSort).getVisibility());
 assertEquals(View.VISIBLE,a.findViewById(R.id.btnView).getVisibility());
 assertEquals(View.GONE,a.findViewById(R.id.topBadge).getVisibility());Models.Album four=ratings.rows.get(1);
 assertEquals(4,four.id);
 assertEquals(1,four.count);
 assertEquals(f.db.getMedia(f.first).uri,four.coverUri);}}
 @Implements(Environment.class) public static class FolderEnvironment extends org.robolectric.shadows.ShadowEnvironment {@Implementation(minSdk=30) protected static boolean isExternalStorageManager(){return true;}}
 @Test @Config(shadows=FolderEnvironment.class) public void directoryRenameKeepsBytesMtimeAndReferences()throws Exception{File root=Environment.getExternalStorageDirectory();root.mkdirs();String name="Rename38_"+System.nanoTime();File dir=new File(root,name),sub=new File(dir,"子目录");
 assertTrue(sub.mkdirs());File image=new File(sub,"照片.jpg"),xmp=new File(sub,"照片.xmp");Files.write(image.toPath(),new byte[]{1,2,3});Files.write(xmp.toPath(),new byte[]{4,5});
 assertTrue(image.setLastModified(123456000));Models.MediaItem m=new Models.MediaItem();m.name=image.getName();m.uri=Uri.fromFile(image).toString();m.path=image.getAbsolutePath();m.relativePath=name+"/子目录/";m.size=3;m.dateModified=image.lastModified();m.id=f.db.upsertMedia(m);long tag=f.db.createTag("keep");f.db.addTagToMedia(m.id,tag,"MANUAL",1);String key="primary|"+name;FolderOps.pin(f.c,key,true);CategoryCovers.folder(f.db,key+"/子目录",m.id);SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("folder","in",SmartValues.folders(Collections.singletonList(key),true)));long album=f.db.createAlbum("路径",null,true,r.toJson());ContentValues bookmark=new ContentValues();bookmark.put("name",name);bookmark.put("spec",FolderSelection.query(key,true).json());f.db.getWritableDatabase().insertOrThrow("bookmarks",null,bookmark);FolderOps.rename(f.c,key,name+"_new");Models.MediaItem changed=f.db.getMedia(m.id);File actual=new File(changed.path);
 assertTrue(actual.isFile());
 assertEquals(123456000,actual.lastModified());
 assertEquals(m.dateModified,changed.dateModified);
 assertArrayEquals(new byte[]{1,2,3},Files.readAllBytes(actual.toPath()));
 assertTrue(new File(actual.getParentFile(),"照片.xmp").isFile());
 assertFalse(dir.exists());
 assertTrue(FolderOps.pinned(f.c,key+"_new"));
 assertEquals(1,f.db.getTagsForMedia(m.id).size());
 assertEquals(1,AlbumSelection.query(f.db.getAlbum(album)).count(f.db));FolderOps.recover(f.c);
 assertEquals(changed.path,f.db.getMedia(m.id).path);}
 @Test public void deletingOfflineRecordLeavesRestoredFileUntouched()throws Exception{
  File file=new File(f.c.getCacheDir(),"restored-safe.jpg");
  Files.write(file.toPath(),new byte[]{7,8,9});
  f.db.getWritableDatabase().execSQL("UPDATE media SET offline=1,path=? WHERE id=?",new Object[]{file.getAbsolutePath(),f.first});
  try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){
   TrashUi.confirm(h.get(),Collections.singletonList(f.first));
   settle();
   AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
   assertTrue(dialog.isShowing());
   assertEquals("移除 1 条离线记录",Shadows.shadowOf(dialog).getTitle().toString());
   assertNotNull(f.db.getMedia(f.first));
   assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
   settle();
   assertNull(f.db.getMedia(f.first));
   assertNotNull(f.db.getMedia(f.second));
   assertArrayEquals(new byte[]{7,8,9},Files.readAllBytes(file.toPath()));
  }
 }
 @Test public void slideshowImageQueryKeepsCustomOrderAndSkipsVideo(){LibraryQuery q=AlbumSelection.query(f.db.getAlbum(f.album));CustomOrder.save(f.db,q,Arrays.asList(f.first,f.second));q.sort="custom";assertEquals(Arrays.asList(f.first,f.second),q.imageIds(f.db));f.db.getWritableDatabase().execSQL("UPDATE media SET is_video=1 WHERE id=?",new Object[]{f.first});assertEquals(Collections.singletonList(f.second),q.imageIds(f.db));}

}
