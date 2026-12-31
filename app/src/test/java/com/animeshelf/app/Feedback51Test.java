package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.os.*;
import com.animeshelf.app.rename.BatchRenameActivity;
import com.animeshelf.app.rename.RenameDialog;
import com.animeshelf.app.rename.RenameSpec;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class Feedback51Test {
 MediaAdapter adapter(GalleryActivity a){return org.robolectric.util.ReflectionHelpers.getField(a,"adapter");}
 @Test public void folderPreferencesSurviveASeparatePickerSession()throws Exception{DestinationPicker50Test f=new DestinationPicker50Test();f.setup();try(ActivityController<DestinationPickerActivity> h=f.open()){DestinationPickerActivity p=h.get();f.settle(p);assertFalse(p.nested);p.toggleView();f.settle(p);p.scope.performClick();f.settle(p);assertTrue(p.imagesOnly);}try(ActivityController<DestinationPickerActivity> h=f.open()){DestinationPickerActivity p=h.get();f.settle(p);assertTrue(p.nested);assertTrue(p.imagesOnly);assertNull(p.selected);p.toggleView();f.settle(p);}try(ActivityController<DestinationPickerActivity> h=f.open()){DestinationPickerActivity p=h.get();f.settle(p);assertFalse(p.nested);assertTrue(p.imagesOnly);}}
 @Test public void shortSlowSwipesAdvanceButTinyDragsAndEdgesDoNot(){assertEquals(1,PageSwipe.destination(-110,0,1000,true,true,450));assertEquals(-1,PageSwipe.destination(110,0,1000,true,true,450));assertEquals(0,PageSwipe.destination(-30,0,1000,true,true,450));assertEquals(0,PageSwipe.destination(-150,0,1000,true,false,450));}
 @Test public void singleRenameTreatsBracesLiterallyAndRejectsPaths(){Models.MediaItem m=new Models.MediaItem();m.name="before.jpg";RenameSpec s=new RenameSpec();s.literalStem="copy_{name}";assertEquals("copy_{name}.jpg",s.name(m,0));s.literalStem="photo";assertEquals("photo.jpg",s.name(m,0));s.literalStem="../other";try{s.name(m,0);fail();}catch(IllegalArgumentException expected){}}
 @Test public void batchAndSingleRenameUseDifferentEntrypoints()throws Exception{DestinationPicker50Test f=new DestinationPicker50Test();f.setup();try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){RenameDialog.show(h.get(),Collections.singletonList(f.photo));SettingsLayoutTest.settle();assertNull(Shadows.shadowOf(h.get()).getNextStartedActivity());assertEquals("重命名",Shadows.shadowOf(ShadowAlertDialog.getLatestAlertDialog()).getTitle());RenameDialog.show(h.get(),Arrays.asList(f.photo,f.photo+1));assertEquals(BatchRenameActivity.class.getName(),Shadows.shadowOf(h.get()).getNextStartedActivity().getComponent().getClassName());}}
 @Test public void copyClosesSelectionWithoutAnnouncingSuccessOrProgressBeforeItRuns()throws Exception{
  DestinationPicker50Test f=new DestinationPicker50Test();f.setup();
  try(ActivityController<GalleryActivity> h=Robolectric.buildActivity(GalleryActivity.class,new Intent(f.c,GalleryActivity.class)).setup()){
   GalleryActivity a=h.get();SettingsLayoutTest.settle();adapter(a).setSelectionMode(true);adapter(a).toggle(f.photo);
   FileActionUi.submit(a,Collections.singletonList(f.photo),"copy",new StorageAccess.Ref(null,f.empty));
   SettingsLayoutTest.settle();
   assertEquals("PENDING",FileJobs.get(f.c).list().get(0).status);
   assertFalse(adapter(a).isSelectionMode());
   assertNull(ShadowToast.getTextOfLatestToast());
   assertNotNull(Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService());
  }
 }
 @Test public void failedSubmissionKeepsTheSelectionAndReportsTheProblem()throws Exception{
  DestinationPicker50Test f=new DestinationPicker50Test();f.setup();
  try(ActivityController<GalleryActivity> h=Robolectric.buildActivity(GalleryActivity.class).setup()){
   GalleryActivity a=h.get();SettingsLayoutTest.settle();adapter(a).setSelectionMode(true);adapter(a).toggle(f.photo);
   FileActionUi.submit(a,Arrays.asList(f.photo,Long.MAX_VALUE),"move",new StorageAccess.Ref(null,f.empty));
   SettingsLayoutTest.settle();
   assertTrue(FileJobs.get(f.c).list().isEmpty());
   assertEquals(Collections.singleton(f.photo),adapter(a).getSelected());
   assertTrue(ShadowToast.getTextOfLatestToast().contains("移动任务创建失败"));
  }
 }
 @Test public void partialMoveCompletionLeavesANewSelectionAlone()throws Exception{
  DestinationPicker50Test f=new DestinationPicker50Test();f.setup();
  long second=f.photo(f.pictures,"blocked.jpg");
  java.nio.file.Files.write(new java.io.File(f.empty,"blocked.jpg").toPath(),new byte[]{9});
  try(ActivityController<GalleryActivity> h=Robolectric.buildActivity(GalleryActivity.class).setup()){
   GalleryActivity a=h.get();SettingsLayoutTest.settle();
   adapter(a).setSelectionMode(true);adapter(a).toggle(f.photo);adapter(a).toggle(second);
   FileJobs jobs=FileJobs.get(f.c);
   FileActionUi.submit(a,Arrays.asList(f.photo,second),"move",new StorageAccess.Ref(null,f.empty));
   SettingsLayoutTest.settle();
   String task=jobs.list().get(0).id;
   assertFalse(adapter(a).isSelectionMode());
   adapter(a).setSelectionMode(true);adapter(a).toggle(second);
   jobs.run(task,p->{});
   assertEquals("PARTIAL",jobs.summary(task).status);
   a.sendBroadcast(new Intent(a.getPackageName()+".FILES_CHANGED").setPackage(a.getPackageName()).putExtra("finishedFileTask",task));
   SettingsLayoutTest.settle();
   assertTrue(adapter(a).isSelectionMode());
   assertEquals(Collections.singleton(second),adapter(a).getSelected());
  }
 }
}
