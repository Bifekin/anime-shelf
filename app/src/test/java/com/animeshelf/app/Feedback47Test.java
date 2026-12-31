package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class Feedback47Test {
 MediaBrowseTest f;
 @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();ShadowToast.reset();}
 Models.MediaItem media(String name)throws Exception{File dir=new File(f.c.getFilesDir(),"files-"+UUID.randomUUID());assertTrue(dir.mkdir());File file=new File(dir,name);Files.write(file.toPath(),new byte[]{1,2,3,4});Models.MediaItem m=new Models.MediaItem();m.name=name;m.path=file.getPath();m.uri=Uri.fromFile(file).toString();m.relativePath="Test/";m.mime="image/jpeg";m.volume="primary";m.size=file.length();m.id=f.db.upsertMedia(m);f.db.addTagToMedia(m.id,"文件操作测试","MANUAL",1);f.db.setRating(m.id,4);assertTrue(new SidecarManager(f.c,f.db).exportById(m.id));return f.db.getMedia(m.id);}
 void settle()throws Exception{SettingsLayoutTest.settle();}
 void run(String id)throws Exception{
  Intent request=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
  assertNotNull(request);assertEquals(id,request.getStringExtra("task"));
  ServiceController<FileJobService> host=Robolectric.buildService(FileJobService.class).create();
  try{
   FileJobService service=host.get();service.onStartCommand(request,0,1);
   service.worker.submit(()->{}).get(15,TimeUnit.SECONDS);Shadows.shadowOf(Looper.getMainLooper()).idle();
  }finally{host.destroy();}
 }
 void finishToast(){Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2));}
 void stay(Activity a){assertNull("No operation may start an application page",Shadows.shadowOf(a).getNextStartedActivity());assertFalse(a.isFinishing());}
 void xmp(File file)throws Exception{XmpCodec.Data data=XmpCodec.read(Files.readAllBytes(file.toPath()));assertTrue(data.tags.contains("文件操作测试"));assertEquals(Integer.valueOf(4),data.rating);}
 String latest(){try(android.database.Cursor c=FileJobs.get(f.c).getReadableDatabase().rawQuery("SELECT id FROM tasks ORDER BY rowid DESC LIMIT 1",null)){assertTrue(c.moveToFirst());return c.getString(0);}}
 @Test public void trashRestoreAndPurgeNeverStartAHandlerOrTaskActivity()throws Exception{
  Models.MediaItem m=media("remove.jpg");try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){Activity a=h.get();List<Long> ids=Collections.singletonList(m.id);
   TrashUi.confirm(a,ids);ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();settle();stay(a);assertTrue(new File(m.path).exists());assertNull(ShadowToast.getTextOfLatestToast());run(latest());stay(a);assertEquals("删除成功",ShadowToast.getTextOfLatestToast());assertFalse(new File(m.path).exists());
   finishToast();TrashUi.restore(a,ids);ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();settle();stay(a);run(latest());stay(a);assertEquals("恢复成功",ShadowToast.getTextOfLatestToast());assertTrue(new File(m.path).exists());
   finishToast();TrashUi.confirm(a,ids);ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();settle();run(latest());finishToast();TrashUi.purge(a,ids);ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();settle();stay(a);run(latest());stay(a);assertNull(f.db.getMedia(m.id));assertEquals("删除成功",ShadowToast.getTextOfLatestToast());
  }
 }
 @Test public void largeTrashBatchAnnouncesSubmission()throws Exception{
  List<Long> ids=new ArrayList<>();
  for(int n=0;n<FileJobs.BULK_THRESHOLD;n++)ids.add(media("delete-batch-"+n+".jpg").id);
  try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){
   TrashUi.confirm(h.get(),ids);ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();
   settle();assertEquals("正在删除",ShadowToast.getTextOfLatestToast());
   FileJobs.Summary task=FileJobs.get(f.c).summary(latest());
   assertNotNull(task);assertEquals(FileJobs.BULK_THRESHOLD,task.total);
  }
 }
 @Test public void copyingAndMovingRetainThePageAndPreserveTheXmpPair()throws Exception{
  Models.MediaItem m=media("transfer.jpg");File target=new File(f.c.getFilesDir(),"copy-"+UUID.randomUUID());assertTrue(target.mkdir());try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){Activity a=h.get();List<Long> ids=Collections.singletonList(m.id);
   FileActionUi.submit(a,ids,"copy",new StorageAccess.Ref(null,target));settle();stay(a);run(latest());stay(a);assertEquals("复制成功",ShadowToast.getTextOfLatestToast());assertTrue(new File(m.path).exists());assertArrayEquals(Files.readAllBytes(new File(m.path).toPath()),Files.readAllBytes(new File(target,m.name).toPath()));xmp(new File(target,"transfer.xmp"));
   finishToast();File move=new File(f.c.getFilesDir(),"move-"+UUID.randomUUID());assertTrue(move.mkdir());FileActionUi.submit(a,ids,"move",new StorageAccess.Ref(null,move));settle();stay(a);run(latest());stay(a);assertEquals("移动成功",ShadowToast.getTextOfLatestToast());assertFalse(new File(m.path).exists());assertTrue(new File(move,m.name).isFile());xmp(new File(move,"transfer.xmp"));assertEquals(m.id,f.db.getMedia(m.id).id);
  }
 }
 static EditText input(View root){if(root instanceof EditText)return (EditText)root;if(root instanceof ViewGroup)for(int n=0;n<((ViewGroup)root).getChildCount();n++){EditText e=input(((ViewGroup)root).getChildAt(n));if(e!=null)return e;}return null;}
 @Test public void renameUsesDialogsOnTheSamePageThenReportsItsActualResult()throws Exception{
  Models.MediaItem m=media("before.jpg");try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){Activity a=h.get();FileActionUi.perform(a,Collections.singletonList(m.id),"rename");settle();stay(a);AlertDialog edit=ShadowAlertDialog.getLatestAlertDialog();input(edit.getWindow().getDecorView()).setText("renamed_before");edit.getButton(-1).performClick();settle();stay(a);assertTrue(new File(m.path).exists());run(latest());stay(a);assertEquals("重命名成功",ShadowToast.getTextOfLatestToast());assertEquals("renamed_before.jpg",f.db.getMedia(m.id).name);assertFalse(new File(m.path).exists());xmp(new File(new File(m.path).getParentFile(),"renamed_before.xmp"));}
 }
 @Test public void pickerResultIsDeliveredToTheOriginalPageAndCancellationCreatesNoTask()throws Exception{
  try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){Activity a=h.get();List<Long> selected=new ArrayList<>(Collections.singletonList(f.first));FileActionUi.perform(a,selected,"copy");Intent picker=Shadows.shadowOf(a).getNextStartedActivity();assertEquals(DestinationPickerActivity.class.getName(),picker.getComponent().getClassName());selected.clear();assertEquals(Collections.singletonList(f.first),FileActionUi.get(a).ids);Shadows.shadowOf(a).receiveResult(picker,Activity.RESULT_CANCELED,null);assertFalse(FileActionUi.get(a).pending);assertTrue(FileActionUi.get(a).ids.isEmpty());assertTrue(FileJobs.get(f.c).list().isEmpty());stay(a);
   FileActionUi.perform(a,Collections.singletonList(f.first),"move");picker=Shadows.shadowOf(a).getNextStartedActivity();Intent result=new Intent().putExtra("directory",f.c.getFilesDir().toURI().toASCIIString());Shadows.shadowOf(a).receiveResult(picker,Activity.RESULT_OK,result);settle();stay(a);assertFalse(FileActionUi.get(a).pending);assertEquals("MOVE",FileJobs.get(f.c).list().get(0).operation);assertEquals(f.first,FileJobs.get(f.c).items(latest()).get(0).media);
  }
 }
 @Test public void pickerSnapshotSurvivesProcessStateRestoration()throws Exception{Bundle saved=new Bundle();try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){FileActionUi.perform(h.get(),Arrays.asList(f.first,f.second),"move");assertEquals(DestinationPickerActivity.class.getName(),Shadows.shadowOf(h.get()).getNextStartedActivity().getComponent().getClassName());h.saveInstanceState(saved);}try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).create(saved).start().resume().visible()){FileActionUi picker=FileActionUi.get(h.get());assertTrue(picker.pending);assertEquals("move",picker.action);assertEquals(Arrays.asList(f.first,f.second),picker.ids);picker.onActivityResult(FileActionUi.DIRECTORY,Activity.RESULT_CANCELED,null);stay(h.get());assertTrue(FileJobs.get(f.c).list().isEmpty());}}
 @Test public void queuedFileWorkIsStillSubmittedAfterItsOriginalActivityIsRecreated()throws Exception{
  Models.MediaItem m=media("rotate.jpg");CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);TaskUi.worker.execute(()->{entered.countDown();try{release.await(10,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}});assertTrue(entered.await(10,TimeUnit.SECONDS));int[] callbacks={0};try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){Activity original=h.get();FileWorkUi.submit(original,"删除",()->FileJobs.get(f.c).create("TRASH",Collections.singletonList(m.id),null),()->callbacks[0]++);h.recreate();release.countDown();settle();stay(h.get());assertEquals(1,FileJobs.get(f.c).list().size());assertEquals(0,callbacks[0]);run(latest());assertFalse(new File(m.path).exists());assertEquals("删除成功",ShadowToast.getTextOfLatestToast());}finally{release.countDown();}
 }
 @Test public void fileConflictReportsFailureWithoutNavigationOrOverwritingTheDestination()throws Exception{
  Models.MediaItem m=media("conflict.jpg");
  File target=new File(f.c.getFilesDir(),"conflict-"+UUID.randomUUID());
  assertTrue(target.mkdir());
  File destination=new File(target,m.name);Files.write(destination.toPath(),new byte[]{9});
  try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup().visible()){
   Activity a=h.get();
   FileActionUi.submit(a,Collections.singletonList(m.id),"copy",new StorageAccess.Ref(null,target));
   settle();stay(a);
   String task=latest();run(task);stay(a);
   View root=a.findViewById(android.R.id.content);
   assertNull(ShadowToast.getTextOfLatestToast());
   assertNotNull(ActivitySmokeTest.text(root,"复制失败"));
   assertArrayEquals(new byte[]{9},Files.readAllBytes(destination.toPath()));
   assertTrue(new File(m.path).isFile());
   assertEquals("FAILED",FileJobs.get(f.c).items(task).get(0).status);
   assertTrue(ActivitySmokeTest.text(root,"查看").performClick());
   Intent opened=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedActivity();
   assertEquals(FileJobsActivity.class.getName(),opened.getComponent().getClassName());
   assertEquals(task,opened.getStringExtra("task"));
  }
 }
}
