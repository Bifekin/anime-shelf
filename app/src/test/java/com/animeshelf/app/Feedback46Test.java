package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowToast;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class Feedback46Test {
 MediaBrowseTest f;
 @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();ShadowToast.reset();}
 Models.MediaItem media(String name)throws Exception{File dir=new File(f.c.getFilesDir(),UUID.randomUUID().toString());assertTrue(dir.mkdir());File file=new File(dir,name);Files.write(file.toPath(),new byte[]{1,2,3});Models.MediaItem m=new Models.MediaItem();m.name=name;m.path=file.getPath();m.uri=Uri.fromFile(file).toString();m.relativePath="Test/";m.id=f.db.upsertMedia(m);return f.db.getMedia(m.id);}
 void runService(String id)throws Exception{ServiceController<FileJobService> h=Robolectric.buildService(FileJobService.class).create();try{FileJobService s=h.get();s.onStartCommand(new Intent(f.c,FileJobService.class).putExtra("task",id),0,1);s.worker.submit(()->{}).get(15,TimeUnit.SECONDS);Shadows.shadowOf(Looper.getMainLooper()).idle();}finally{h.destroy();}}
 @Test public void successfulTrashAndPermanentDeleteToastAfterWorkAndKeepTaskReceipts()throws Exception{
  try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
   Models.MediaItem m=media("ok.jpg");
   String task=FileJobs.get(f.c).create("TRASH",Collections.singletonList(m.id),null);
   assertNull(ShadowToast.getTextOfLatestToast());
   runService(task);
   assertEquals("删除成功",ShadowToast.getTextOfLatestToast());
   assertEquals(Toast.LENGTH_SHORT,ShadowToast.getLatestToast().getDuration());
   assertFalse(new File(m.path).exists());
   assertEquals("COMPLETE",FileJobs.get(f.c).list().get(0).status);
   Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2));
   String purge=FileJobs.get(f.c).create("PURGE",Collections.singletonList(m.id),null);
   runService(purge);
   assertEquals("删除成功",ShadowToast.getTextOfLatestToast());
   assertEquals(2,ShadowToast.shownToastCount());
   assertNull(f.db.getMedia(m.id));
   assertEquals("DONE",FileJobs.get(f.c).items(purge).get(0).status);
   assertEquals(0,f.c.getSystemService(NotificationManager.class).getActiveNotifications().length);
  }
 }
 @Test public void partialDeletionShowsFailureAndLeavesTheActualErrorInTaskDetails()throws Exception{
  Models.MediaItem good=media("good.jpg"),missing=media("missing.jpg");
  assertTrue(new File(missing.path).delete());
  String id=FileJobs.get(f.c).create("TRASH",Arrays.asList(good.id,missing.id),null);
  Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
  runService(id);
  assertNull(ShadowToast.getTextOfLatestToast());
  var notices=f.c.getSystemService(NotificationManager.class).getActiveNotifications();
  assertEquals(1,notices.length);
  assertEquals(id,notices[0].getTag());
  assertNotNull(notices[0].getNotification().contentIntent);
  assertEquals("删除部分完成（1/2）",notices[0].getNotification().extras.getCharSequence(Notification.EXTRA_TEXT));
  assertEquals("PARTIAL",FileJobs.get(f.c).list().get(0).status);
  List<FileJobs.Item> rows=FileJobs.get(f.c).items(id);
  assertEquals("DONE",rows.get(0).status);
  assertEquals("FAILED",rows.get(1).status);
  assertFalse(rows.get(1).error.isEmpty());
  assertNotNull(f.db.getMedia(missing.id));
 }
 @Test public void singleFileMoveAndCopyKeepSeparateNoticesAndCompletedHistoryCanBeCleared()throws Exception{
  FileJobs jobs=FileJobs.get(f.c);
  Models.MediaItem move=media("move.jpg"),copy=media("copy.jpg");
  File target=new File(f.c.getFilesDir(),"target");assertTrue(target.mkdir());
  StorageAccess.Ref folder=new StorageAccess.Ref(null,target);
  String moved=jobs.create("MOVE",List.of(move.id),folder),copied=jobs.create("COPY",List.of(copy.id),folder);
  String paused=jobs.create("TRASH",List.of(copy.id),null);jobs.cancel(paused);
  Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
  runService(moved);
  runService(copied);
  Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2));
  assertNull(ShadowToast.getTextOfLatestToast());
  Map<String,Notification> notices=new HashMap<>();
  for(var entry:f.c.getSystemService(NotificationManager.class).getActiveNotifications())notices.put(entry.getTag(),entry.getNotification());
  assertEquals("移动成功（1/1）",notices.get(moved).extras.getCharSequence(Notification.EXTRA_TEXT));
  assertEquals("复制成功（1/1）",notices.get(copied).extras.getCharSequence(Notification.EXTRA_TEXT));
  assertNotEquals(notices.get(moved).contentIntent,notices.get(copied).contentIntent);
  try(var host=Robolectric.buildActivity(FileJobsActivity.class).setup()){
   ArrayList<View> buttons=new ArrayList<>();
   host.get().findViewById(android.R.id.content).findViewsWithText(buttons,"更多选项",View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
   assertEquals(1,buttons.size());assertTrue(buttons.get(0).performClick());
   PopupMenu popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
   assertEquals("删除所有完成任务记录",popup.getMenu().getItem(0).getTitle());
   assertTrue(popup.getMenu().performIdentifierAction(popup.getMenu().getItem(0).getItemId(),0));
   AlertDialog confirm=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
   assertEquals("删除所有完成任务记录？",Shadows.shadowOf(confirm).getTitle());
   confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
   SettingsLayoutTest.settle();assertNotNull(jobs.summary(moved));
   assertTrue(buttons.get(0).performClick());
   popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
   assertTrue(popup.getMenu().performIdentifierAction(popup.getMenu().getItem(0).getItemId(),0));
   org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
   SettingsLayoutTest.settle();assertEquals("已删除 2 条任务记录",ShadowToast.getTextOfLatestToast());
  }
  assertNull(jobs.summary(moved));assertNull(jobs.summary(copied));
  assertTrue(jobs.items(copied).isEmpty());assertEquals("PAUSED",jobs.summary(paused).status);
  assertTrue(new File(target,"move.jpg").isFile());assertTrue(new File(target,"copy.jpg").isFile());
 }
 @Test public void failureToStartIsRecordedAndCanBeRetried()throws Exception{
  Models.MediaItem m=media("retry.jpg");
  String id=FileJobs.get(f.c).create("TRASH",Collections.singletonList(m.id),null);
  FileJobs.get(f.c).startFailed(id,"无法启动后台任务");
  assertEquals("FAILED",FileJobs.get(f.c).items(id).get(0).status);
  assertEquals("无法启动后台任务",FileJobs.get(f.c).items(id).get(0).error);
  assertTrue(new File(m.path).exists());
  try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
   runService(id);
   assertEquals("删除成功",ShadowToast.getTextOfLatestToast());
   assertEquals("DONE",FileJobs.get(f.c).items(id).get(0).status);
  }
 }
 @Test public void folderDeletionStaysOnTheFolderPage()throws Exception{try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",3)).setup()){SettingsLayoutTest.settle();MainActivity a=h.get();FolderBrowser b=(FolderBrowser)f.field(a,"folderBrowser");b.selection.toggle(b.adapter.getItem(0));b.selection.delete();org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();SettingsLayoutTest.settle();assertNull(Shadows.shadowOf(a).getNextStartedActivity());assertFalse(b.selection.active());assertFalse(a.isFinishing());assertFalse(FileJobs.get(f.c).list().isEmpty());}}
 @Test public void wrappedFilenameReplacesRatingAndDoesNotMoveTopBadges(){
  try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){Activity a=h.get();GridView grid=new GridView(a);grid.setNumColumns(3);GalleryInteractionTest.layout(grid,360,800);Models.MediaItem m=f.db.getMedia(f.first);m.name="游戏记录_这是一个需要换行显示的很长的文件名_Screenshot_20261031_123456.jpg";m.metadataPending=m.hasTags=m.favorite=true;m.video=true;m.offline=true;m.rating=5;MediaAdapter adapter=new MediaAdapter(a);adapter.setItems(Collections.singletonList(m));f.c.getSharedPreferences("display",0).edit().putBoolean("showFilenames",true).commit();View tile=adapter.getView(0,null,grid);GalleryInteractionTest.layout(tile,118,118);TextView name=tile.findViewById(R.id.mediaFilename);assertTrue(name.getMaxLines()>1);assertEquals(118,name.getBottom());assertTrue("caption top="+name.getTop(),name.getTop()>=40);assertEquals(View.GONE,tile.findViewById(R.id.badgeRating).getVisibility());View badges=tile.findViewById(R.id.badgeStateRow);int top=badges.getTop();assertEquals(View.VISIBLE,tile.findViewById(R.id.badgeTags).getVisibility());assertEquals(View.VISIBLE,tile.findViewById(R.id.badgeFav).getVisibility());
   f.c.getSharedPreferences("display",0).edit().putBoolean("showFilenames",false).commit();assertSame(tile,adapter.getView(0,tile,grid));GalleryInteractionTest.layout(tile,118,118);assertEquals(View.GONE,name.getVisibility());assertEquals(View.VISIBLE,tile.findViewById(R.id.badgeRating).getVisibility());assertEquals("★★★★★",((TextView)tile.findViewById(R.id.badgeRating)).getText().toString());assertEquals(top,badges.getTop());
  }
 }
 @Test public void backupPageUsesTextRowsAndRetainsReadOnlyPreviewAndPlainConfirmation()throws Exception{
  File file=File.createTempFile("preview-",".json",f.c.getCacheDir());AlbumArchive.export(f.c,Uri.fromFile(file));try(ActivityController<AlbumArchiveActivity> h=Robolectric.buildActivity(AlbumArchiveActivity.class).setup()){AlbumArchiveActivity a=h.get();assertTrue(a.export instanceof LinearLayout);assertEquals(0,SettingsLayoutTest.images(a.export));assertEquals(View.GONE,a.statusSection.getVisibility());a.onActivityResult(2,-1,new Intent().setData(Uri.fromFile(file)));a.task.future.get(10,TimeUnit.SECONDS);SettingsLayoutTest.settle();assertNotNull(a.task.preview);assertEquals(View.VISIBLE,a.restore.getVisibility());a.confirmRestore();AlertDialog d=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertEquals("恢复相册",Shadows.shadowOf(d).getTitle());assertTrue(((TextView)d.findViewById(android.R.id.message)).getText().toString().contains("保留现有相册与图片标注"));d.getButton(-2).performClick();assertNull(a.task.result);assertEquals(1,f.db.getAlbums().size());}
 }
}
