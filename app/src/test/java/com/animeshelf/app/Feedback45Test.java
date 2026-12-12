package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class Feedback45Test {
 MediaBrowseTest f;
 @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
 @Test public void ratingCardsShowTheRatingAndMediaCountOnOneLine()throws Exception{
  assertEquals("未评级",RatingBrowser.label(0));
  assertEquals("1 星",RatingBrowser.label(1));
  assertEquals("5 星",RatingBrowser.label(5));
  f.db.setRating(f.first,5);
  try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",5)).setup()){
   SettingsLayoutTest.settle();
   RatingBrowser browser=(RatingBrowser)f.field(h.get(),"ratingBrowser");
   assertEquals(6,browser.rows.size());
   for(int n=0;n<browser.rows.size();n++){
    Models.Album row=browser.rows.get(n);
    View card=browser.adapter.getView(n,null,browser);
    CoverCards.Holder holder=(CoverCards.Holder)card.getTag();
    assertEquals(RatingBrowser.label((int)row.id)+" "+row.count,holder.name.getText().toString());
    if(row.id==5)assertEquals("5 星 1",holder.name.getText().toString());
   }
  }
 }
 @Test public void folderExclusionIsRecursiveVolumeScopedAndPersistsForNewFiles()throws Exception{
  Models.MediaItem child=new Models.MediaItem();child.uri="content://folder/sub";child.volume="primary";child.relativePath="Pictures/Test/sub/";child.name="a.jpg";long nested=f.db.upsertMedia(child);child.uri="content://folder/prefix";child.relativePath="Pictures/Test2/";long prefix=f.db.upsertMedia(child);child.uri="content://folder/card";child.volume="CARD";child.relativePath="Pictures/Test/";long other=f.db.upsertMedia(child);
  FolderOps.exclude(f.c,Arrays.asList("primary|Pictures/Test"),true);LibraryQuery q=new LibraryQuery();assertFalse(q.ids(f.db).contains(f.first));assertFalse(q.ids(f.db).contains(nested));assertTrue(q.ids(f.db).contains(prefix));assertTrue(q.ids(f.db).contains(other));assertTrue(q.ids(f.db).contains(f.second));
  Models.MediaItem added=f.db.getMedia(nested);added.uri="content://folder/new";added.name="new.jpg";added.id=f.db.upsertMedia(added);new MediaScanner(f.c,f.db).applyFolderRules(added);assertFalse(q.ids(f.db).contains(added.id));
  FolderOps.exclude(f.c,Collections.singletonList("CARD|"),true);new MediaScanner(f.c,f.db).applyFolderRules(f.db.getMedia(other));assertFalse(q.ids(f.db).contains(other));
 }
 @Test public void selectedFoldersMenuOffersConfirmableExclusion()throws Exception{try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",3)).setup()){SettingsLayoutTest.settle();FolderBrowser b=(FolderBrowser)f.field(h.get(),"folderBrowser");b.selection.toggle(b.adapter.getItem(0));PopupMenu menu=b.selection.menu();assertEquals("排除文件夹",menu.getMenu().findItem(5).getTitle());menu.getMenu().performIdentifierAction(5,0);AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertEquals("排除文件夹",Shadows.shadowOf(dialog).getTitle());dialog.getButton(-2).performClick();assertEquals(2,new LibraryQuery().count(f.db));}}
 @Test public void fileTasksUseRowsAndBackReturnsToListWithoutFinishing()throws Exception{
  String id=FileJobs.get(f.c).create("COPY",Arrays.asList(f.first,f.second),null);List<FileJobs.Item> items=FileJobs.get(f.c).items(id);FileJobs.get(f.c).itemState(items.get(0).id,"DONE","");FileJobs.get(f.c).itemState(items.get(1).id,"FAILED","没有写入权限");FileJobs.get(f.c).state(id,"PARTIAL");
  try(ActivityController<FileJobsActivity> h=Robolectric.buildActivity(FileJobsActivity.class).setup()){FileJobsActivity a=h.get();SettingsLayoutTest.settle();View task=SettingsLayoutTest.text(a.body,"复制文件");assertNotNull(task);assertFalse(task instanceof Button);((View)task.getParent()).performClick();SettingsLayoutTest.settle();assertEquals(id,a.selected);assertNotNull(SettingsLayoutTest.text(a.body,"other.jpg"));assertNotNull(SettingsLayoutTest.text(a.body,"● 未完成：没有写入权限"));View filter=SettingsLayoutTest.text(a.body,"冲突与失败 (1)");assertNotNull(filter);filter.performClick();SettingsLayoutTest.settle();assertNull(SettingsLayoutTest.text(a.body,"abc_100%.jpg"));assertNotNull(SettingsLayoutTest.text(a.body,"other.jpg"));a.onBackPressed();SettingsLayoutTest.settle();assertFalse(a.isFinishing());assertNull(a.selected);assertNotNull(SettingsLayoutTest.text(a.body,"复制文件"));}
 }
 private static void assertPendingFileTasks(Activity activity,Dialog drawer,int count){
  View files=drawer.findViewById(R.id.navigationFileTasks);
  String label=activity.getString(R.string.nav_dest_file_tasks);
  String badge=LocaleFormat.integer(activity,count);
  assertNotNull(SettingsLayoutTest.text(files,label));
  assertNotNull(SettingsLayoutTest.text(files,badge));
  assertEquals(activity.getString(R.string.nav_desc_pending_tasks,label,badge),files.getContentDescription());
 }
 @Test public void reopeningShowsInterruptedWorkAndDrawerCountsUnfinishedTasks()throws Exception{
  FileJobs jobs=FileJobs.get(f.c);
  String interrupted=jobs.create("MOVE",Collections.singletonList(f.first),null);
  jobs.state(interrupted,"RUNNING");
  String paused=jobs.create("COPY",Collections.singletonList(f.second),null);
  jobs.state(paused,"PAUSED");
  String completed=jobs.create("COPY",Collections.singletonList(f.second),null);
  jobs.state(completed,"COMPLETE");
  assertEquals(1,jobs.interruptedCount());
  try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class).setup()){
   SettingsLayoutTest.settle();
   AlertDialog reminder=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
   assertEquals("有未完成的文件任务",Shadows.shadowOf(reminder).getTitle());
   reminder.getButton(-1).performClick();
   Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
   Intent open=Shadows.shadowOf(host.get()).getNextStartedActivity();
   assertTrue(open.getBooleanExtra("onlyUnfinished",false));
   NavigationMenu.show(host.get(),NavigationMenu.FOLDERS,index->{});
   Dialog drawer=org.robolectric.shadows.ShadowDialog.getLatestDialog();
   SettingsLayoutTest.settle();
   assertPendingFileTasks(host.get(),drawer,2);
   drawer.dismiss();
  }
 }
 @Test public void deletingFailedTaskRemovesItFromTheListAndDrawerCount()throws Exception{
  FileJobs jobs=FileJobs.get(f.c);
  String failed=jobs.create("MOVE",Collections.singletonList(f.first),null);
  jobs.itemState(jobs.items(failed).get(0).id,"FAILED","目标已有同名文件");
  jobs.state(failed,"PARTIAL");
  String paused=jobs.create("COPY",Collections.singletonList(f.second),null);
  jobs.state(paused,"PAUSED");
  assertEquals(2,jobs.countLogs(true));
  Intent details=new Intent(f.c,FileJobsActivity.class).putExtra("task",failed).putExtra("onlyUnfinished",true);
  try(ActivityController<FileJobsActivity> host=Robolectric.buildActivity(FileJobsActivity.class,details).setup()){
   FileJobsActivity activity=host.get();
   SettingsLayoutTest.settle();
   View delete=SettingsLayoutTest.text(activity.body,"删除任务");
   assertNotNull(delete);
   ((View)delete.getParent()).performClick();
   AlertDialog confirm=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
   assertEquals("删除任务",confirm.getButton(-1).getText());
   confirm.getButton(-1).performClick();
   SettingsLayoutTest.settle();
   assertNull(activity.selected);
   assertNull(jobs.summary(failed));
   assertNotNull(SettingsLayoutTest.text(activity.body,"复制文件"));
   assertNull(SettingsLayoutTest.text(activity.body,"移动文件"));
   NavigationMenu.show(activity,NavigationMenu.FILE_TASKS,index->{});
   Dialog drawer=org.robolectric.shadows.ShadowDialog.getLatestDialog();
   SettingsLayoutTest.settle();
   assertPendingFileTasks(activity,drawer,1);
   drawer.dismiss();
  }
 }
 @Test public void videoStartsOnlyAfterClickPausesInPlaceAndCentersInBothOrientations()throws Exception{
  Models.MediaItem item=f.db.getMedia(f.first);item.uri="content://test/video";item.video=true;item.mime="video/mp4";item.name="movie.mp4";item.width=1920;item.height=1080;long id=f.db.upsertMedia(item);
  List<FakeMedia3Player> fakes=new ArrayList<>();
  try(AutoCloseable ignored=FakeMedia3Player.install(fakes);ActivityController<ViewerActivity> h=Robolectric.buildActivity(ViewerActivity.class,new Intent(f.c,ViewerActivity.class).putExtra("ids",new long[]{id})).setup()){
   ViewerActivity a=h.get();VideoPlayer p=(VideoPlayer)f.field(a,"videoPlayer");assertFalse(p.isPlaying());assertEquals(View.VISIBLE,p.center.getVisibility());assertEquals(View.VISIBLE,p.controls.getVisibility());
   FakeMedia3Player fake=FakeMedia3Player.last(fakes);fake.prepareReady(120000);assertFalse(p.isPlaying());p.center.performClick();assertTrue(p.isPlaying());assertEquals(View.GONE,p.center.getVisibility());assertEquals(View.VISIBLE,p.controls.getVisibility());assertEquals("暂停视频",p.toggle.getContentDescription());
   p.toggle.performClick();assertFalse(p.isPlaying());assertEquals("继续播放视频",p.toggle.getContentDescription());p.toggle.performClick();assertTrue(p.isPlaying());p.seekTo(37000);h.pause().stop();assertFalse(p.isPlaying());assertEquals("继续播放视频",p.toggle.getContentDescription());h.start().resume();assertFalse(p.isPlaying());
   GalleryInteractionTest.layout(a.findViewById(android.R.id.content),360,800);p.insets();GalleryInteractionTest.layout(a.findViewById(android.R.id.content),360,800);FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)p.video.getLayoutParams();assertEquals(Gravity.CENTER,lp.gravity);assertEquals(p.stage.getHeight()/2,p.video.getTop()+p.video.getHeight()/2,1);GalleryInteractionTest.layout(a.findViewById(android.R.id.content),800,360);assertEquals(p.stage.getHeight()/2,p.video.getTop()+p.video.getHeight()/2,1);
  }
 }
}
