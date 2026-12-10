package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.os.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import com.animeshelf.app.hidden.HiddenStorage;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class DestinationPicker50Test {
 android.content.Context c;AppDatabase db;File root,pictures,a,empty;long photo;
 @Before public void setup()throws Exception{new ActivitySmokeTest().setup();c=RuntimeEnvironment.getApplication();db=AppDatabase.get(c);root=new File(c.getFilesDir(),"storage-"+UUID.randomUUID());pictures=new File(root,"Pictures");a=new File(pictures,"A");empty=new File(pictures,"Empty");assertTrue(a.mkdirs());assertTrue(empty.mkdir());ShadowEnvironment.setExternalStorageDirectory(root.toPath());photo=photo(pictures,"first.jpg");photo(a,"second.jpg");}
 long photo(File dir,String name)throws Exception{File file=new File(dir,name);Files.write(file.toPath(),new byte[]{1,2,3});Models.MediaItem m=new Models.MediaItem();m.path=file.getPath();m.uri=Uri.fromFile(file).toString();m.name=name;m.relativePath=dir.getPath()+"/";m.mime="image/jpeg";m.size=3;return db.upsertMedia(m);}
 ActivityController<DestinationPickerActivity> open(){return Robolectric.buildActivity(DestinationPickerActivity.class,new Intent(c,DestinationPickerActivity.class).putExtra("action","move")).setup();}
 ActivityController<DestinationPickerActivity> open(String action){return Robolectric.buildActivity(DestinationPickerActivity.class,new Intent(c,DestinationPickerActivity.class).putExtra("action",action)).setup();}
 void settle(DestinationPickerActivity p)throws Exception{Shadows.shadowOf(Looper.getMainLooper()).idleFor(DestinationPickerActivity.SEARCH_DEBOUNCE_MS,TimeUnit.MILLISECONDS);for(int n=0;n<5;n++){p.io.submit(()->{}).get(15,TimeUnit.SECONDS);Shadows.shadowOf(Looper.getMainLooper()).idle();}}
 String token(File file){return file.toURI().toASCIIString();}
 @Test public void destinationSearchFocusesTheFieldAndBackClearsTheQuery()throws Exception{
  for(String action:List.of("move","copy")){
   try(ActivityController<DestinationPickerActivity> host=open(action)){
    DestinationPickerActivity picker=host.get();settle(picker);
    picker.search.performClick();
    assertEquals(View.VISIBLE,picker.filter.getVisibility());
    assertTrue(picker.filter.hasFocus());
    picker.filter.setText("no matching folder");settle(picker);
    assertTrue(picker.rows.isEmpty());
    picker.onBackPressed();settle(picker);
    assertEquals(View.GONE,picker.filter.getVisibility());
    assertEquals("",picker.query);
    assertEquals(2,picker.rows.size());
    assertFalse(picker.isFinishing());
   }
  }
 }
 @Test public void nestedPickerRemembersMoveAndCopySeparatelyAndFallsBackForMissingDirectory()throws Exception{
  c.getSharedPreferences("display",0).edit().putBoolean("destinationNested",true).commit();
  try(ActivityController<DestinationPickerActivity> h=open("move")){DestinationPickerActivity p=h.get();settle(p);p.enter(token(a));settle(p);p.confirm();settle(p);assertTrue(p.isFinishing());}
  try(ActivityController<DestinationPickerActivity> h=open("copy")){DestinationPickerActivity p=h.get();settle(p);assertNotEquals(token(a),p.current().token);p.enter(token(empty));settle(p);p.confirm();settle(p);assertTrue(p.isFinishing());}
  try(ActivityController<DestinationPickerActivity> h=open("move")){settle(h.get());assertEquals(token(a),h.get().current().token);}
  try(ActivityController<DestinationPickerActivity> h=open("copy")){settle(h.get());assertEquals(token(empty),h.get().current().token);}
  assertTrue(empty.delete());
  try(ActivityController<DestinationPickerActivity> h=open("copy")){settle(h.get());assertNotEquals(token(empty),h.get().current().token);}
 }
 @Test public void flatPickerUsesTheGalleryOrderAndItsManualCover()throws Exception{
  long custom=photo(a,"manual.jpg");photo(a,"another.jpg");
  Models.MediaItem item=db.getMedia(custom);
  String folder=item.volume+"|"+FolderUtils.normalize(item.relativePath);
  CategoryCovers.folder(db,folder,custom);
  c.getSharedPreferences("display",0).edit().putString("folderSort","count").putBoolean("folderAscending",false).commit();
  List<Models.FolderNode> expected=FolderBrowser.orderedFlat(c,db.getFolderTree(true));
  List<DestinationFolders.Entry> actual=new DestinationFolders(c).flat(Collections.emptyList());
  assertEquals(expected.size(),actual.size());
  for(int i=0;i<expected.size();i++){assertEquals(expected.get(i).path,actual.get(i).libraryPath);assertEquals(expected.get(i).coverUri,actual.get(i).cover);}
  assertEquals(token(a),actual.get(0).token);
  assertEquals(item.uri,actual.get(0).cover);
 }
 @Test public void catalogUsesLibraryFoldersButNestedModeCanShowEmptyDirectories()throws Exception{DestinationFolders f=new DestinationFolders(c);assertEquals(2,f.flat(Collections.emptyList()).size());List<DestinationFolders.Entry> all=f.children(f.entry(new StorageAccess.Ref(null,pictures)),false,Collections.emptyList());assertEquals(2,all.size());assertEquals(1,f.children(f.entry(new StorageAccess.Ref(null,pictures)),true,Collections.emptyList()).size());assertEquals("A",f.children(f.entry(new StorageAccess.Ref(null,pictures)),true,Collections.emptyList()).get(0).name);}
 @Test public void hiddenMediaCannotSupplyPickerPathsCountsOrCovers()throws Exception{
  long mixed=photo(a,"hidden-cover.jpg");
  CategoryCovers.folder(db,db.getMedia(mixed).volume+"|"+FolderUtils.normalize(db.getMedia(mixed).relativePath),mixed);
  File hiddenOnly=new File(pictures,"Hidden only");
  assertTrue(hiddenOnly.mkdir());
  long only=photo(hiddenOnly,"only.jpg");
  File bucket=new File(root,HiddenStorage.DIRECTORY+"/00");
  assertTrue(bucket.mkdirs());
  for(long id:List.of(mixed,only)){
   Models.MediaItem item=db.getMedia(id);
   File blob=new File(bucket,id+".asimg");
   Files.move(new File(item.path).toPath(),blob.toPath());
   db.getWritableDatabase().execSQL("UPDATE media SET hidden=1,path=?,uri=? WHERE id=?",
           new Object[]{blob.getPath(),Uri.fromFile(blob).toString(),id});
  }
  File similarlyNamed=new File(root,HiddenStorage.DIRECTORY+"-backup");
  assertTrue(similarlyNamed.mkdir());

  DestinationFolders f=new DestinationFolders(c);
  List<DestinationFolders.Entry> rows=f.flat(List.of(token(bucket)));
  DestinationFolders.Entry row=rows.stream().filter(item->"A".equals(item.name)).findFirst().orElseThrow();
  assertEquals(token(a),row.token);
  assertEquals(1,row.direct);
  assertEquals(Uri.fromFile(new File(a,"second.jpg")).toString(),row.cover);
  assertTrue(rows.stream().noneMatch(item->"Hidden only".equals(item.name)));
  DestinationFolders.Entry rootRow=f.entry(new StorageAccess.Ref(null,root));
  List<DestinationFolders.Entry> children=f.children(rootRow,false,List.of());
  assertTrue(children.stream().noneMatch(item->HiddenStorage.DIRECTORY.equals(item.name)));
  assertTrue(children.stream().anyMatch(item->similarlyNamed.getName().equals(item.name)));

  DestinationFolders.Entry stale=new DestinationFolders.Entry();
  stale.ref=new StorageAccess.Ref(null,bucket);
  assertThrows(IOException.class,()->f.validate(stale));
  assertThrows(IOException.class,()->f.create(stale,"new"));
  assertThrows(IOException.class,()->f.create(rootRow," .animeshelfhidden "));
  assertFalse(new File(bucket,"new").exists());
 }

 @Test public void blockedMoveAndCopyMemoriesAreClearedAndCannotBeConfirmed()throws Exception{
  File bucket=new File(root,HiddenStorage.DIRECTORY+"/00");
  assertTrue(bucket.mkdirs());
  String oldMove=token(bucket);
  Uri tree=DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents","primary:");
  String oldCopy=DocumentsContract.buildDocumentUriUsingTree(tree,"primary:.AnimeShelfHidden/00").toString();
  SharedPreferences prefs=c.getSharedPreferences("display",0);
  prefs.edit().putBoolean("destinationNested",true)
          .putString("lastMoveDirectory",oldMove).putString("lastCopyDirectory",oldCopy).commit();
  try(ActivityController<DestinationPickerActivity> host=open("move")){
   DestinationPickerActivity picker=host.get();settle(picker);
   assertFalse(prefs.contains("lastMoveDirectory"));
   assertEquals(oldCopy,prefs.getString("lastCopyDirectory",null));
   assertEquals(token(root),picker.current().token);
   picker.enter(oldMove);settle(picker);
   assertEquals(token(root),picker.current().token);
  }
  try(ActivityController<DestinationPickerActivity> host=open("copy")){
   DestinationPickerActivity picker=host.get();settle(picker);
   assertFalse(prefs.contains("lastCopyDirectory"));
   assertEquals(token(root),picker.current().token);
   picker.toggleView();settle(picker);
   picker.selected=oldCopy;
   picker.confirm();
   assertFalse(picker.isFinishing());
   assertFalse(prefs.contains("lastCopyDirectory"));
  }
 }

 @Test public void flatConfirmationRequiresSelectionAndReturnsOnlyTheDestination()throws Exception{try(ActivityController<DestinationPickerActivity> h=open()){DestinationPickerActivity p=h.get();settle(p);p.confirm();assertFalse(p.isFinishing());assertEquals("请选择一个文件夹",ShadowToast.getTextOfLatestToast());p.selected=token(pictures);p.confirm();settle(p);assertTrue(p.isFinishing());assertEquals(Activity.RESULT_OK,Shadows.shadowOf(p).getResultCode());assertEquals(token(pictures),Shadows.shadowOf(p).getResultIntent().getStringExtra("directory"));assertTrue(FileJobs.get(c).list().isEmpty());}}
 @Test public void breadcrumbsRetainDeepestTrailButConfirmUsesHighlightedAncestor()throws Exception{try(ActivityController<DestinationPickerActivity> h=open()){DestinationPickerActivity p=h.get();settle(p);p.selected=token(pictures);p.toggleView();settle(p);assertEquals(token(pictures),p.trail.get(p.current));p.enter(token(a));settle(p);int deepest=p.current;p.jump(deepest-1);settle(p);assertEquals(token(a),p.trail.get(deepest));assertEquals(token(pictures),p.trail.get(p.current));assertEquals(android.graphics.Color.WHITE,((TextView)p.crumbs.getChildAt(p.current+1)).getCurrentTextColor());p.confirm();settle(p);assertEquals(token(pictures),Shadows.shadowOf(p).getResultIntent().getStringExtra("directory"));}}
 @Test public void createdEmptyFolderIsOnlyTemporarilyListedAndNeverBecomesAGalleryFolder()throws Exception{DestinationFolders f=new DestinationFolders(c);DestinationFolders.Entry made=f.create(f.entry(new StorageAccess.Ref(null,pictures)),"New folder");assertEquals(3,f.flat(Collections.singletonList(made.token)).size());assertEquals(2,new DestinationFolders(c).flat(Collections.emptyList()).size());assertEquals(2,FolderBrowser.flat(db.getFolderTree()).size());assertTrue(new File(pictures,"New folder").isDirectory());try{f.create(f.entry(new StorageAccess.Ref(null,pictures)),"New folder");fail();}catch(IOException expected){}try{f.create(f.entry(new StorageAccess.Ref(null,pictures)),"../outside");fail();}catch(IOException expected){}assertFalse(new File(root,"outside").exists());}
 static EditText input(View v){if(v instanceof EditText)return (EditText)v;if(v instanceof ViewGroup)for(int n=0;n<((ViewGroup)v).getChildCount();n++){EditText e=input(((ViewGroup)v).getChildAt(n));if(e!=null)return e;}return null;}
 @Test public void creatingUsesParentSelectionThenNameAndRestoresTheOriginalFlatSelection()throws Exception{try(ActivityController<DestinationPickerActivity> h=open()){DestinationPickerActivity p=h.get();settle(p);p.selected=token(a);p.beginCreate();settle(p);p.trail.clear();p.trail.add(token(pictures));p.current=0;p.confirm();Shadows.shadowOf(Looper.getMainLooper()).idle();AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();input(d.getWindow().getDecorView()).setText("Created");d.getButton(-1).performClick();settle(p);assertFalse(p.creating);assertFalse(p.nested);assertEquals(token(a),p.selected);assertEquals(1,p.temporary.size());assertEquals("Created",p.rows.get(0).name);assertTrue(new File(pictures,"Created").isDirectory());}}
 @Test public void sessionSelectionAndBreadcrumbsSurviveRotationAndFilteringCannotHideAnActiveTarget()throws Exception{try(ActivityController<DestinationPickerActivity> h=open()){DestinationPickerActivity p=h.get();settle(p);p.selected=token(a);h.recreate();p=h.get();settle(p);assertEquals(token(a),p.selected);p.filter.setText("no matching folder");settle(p);assertNull(p.selected);p.filter.setText("");settle(p);p.selected=token(a);p.toggleView();settle(p);int index=p.current;h.recreate();p=h.get();settle(p);assertTrue(p.nested);assertEquals(index,p.current);assertEquals(token(a),p.trail.get(index));}}
 @Test public void resultDeliveredToSourceStartsThePairTransferAndDoesNotOpenTaskPage()throws Exception{Models.MediaItem m=db.getMedia(photo);db.addTagToMedia(m.id,"XMP accompanies image","MANUAL",1);assertTrue(new SidecarManager(c,db).exportById(m.id));byte[] original=Files.readAllBytes(new File(pictures,"first.xmp").toPath());try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){Activity source=h.get();FileActionUi.perform(source,Collections.singletonList(m.id),"move");Intent picker=Shadows.shadowOf(source).getNextStartedActivity();assertEquals(DestinationPickerActivity.class.getName(),picker.getComponent().getClassName());Shadows.shadowOf(source).receiveResult(picker,Activity.RESULT_OK,new Intent().putExtra("directory",token(empty)));SettingsLayoutTest.settle();assertNull(Shadows.shadowOf(source).getNextStartedActivity());String task=FileJobs.get(c).list().get(0).id;FileJobs.get(c).run(task,t->{});assertFalse(new File(m.path).exists());assertArrayEquals(original,Files.readAllBytes(new File(empty,"first.xmp").toPath()));assertTrue(new File(empty,"first.jpg").isFile());assertFalse(source.isFinishing());}}
 @Test public void cancelCreationRestoresSelectionWithoutCreatingOrQueueingAnything()throws Exception{try(ActivityController<DestinationPickerActivity> h=open()){DestinationPickerActivity p=h.get();settle(p);p.selected=token(a);p.beginCreate();settle(p);p.onBackPressed();settle(p);assertFalse(p.creating);assertEquals(token(a),p.selected);assertTrue(p.temporary.isEmpty());assertTrue(FileJobs.get(c).list().isEmpty());p.beginCreate();settle(p);p.trail.clear();p.trail.add(token(pictures));p.current=0;p.confirm();AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();d.getButton(-2).performClick();settle(p);assertFalse(p.creating);assertFalse(p.nested);assertEquals(token(a),p.selected);assertTrue(FileJobs.get(c).list().isEmpty());}}
 @Test public void standaloneCreateCancellationExitsTheParentPicker()throws Exception{try(ActivityController<DestinationPickerActivity> h=Robolectric.buildActivity(DestinationPickerActivity.class,new Intent(c,DestinationPickerActivity.class).putExtra("action","directory")).setup()){DestinationPickerActivity p=h.get();settle(p);assertTrue(p.creating);p.onBackPressed();assertTrue(p.isFinishing());assertTrue(FileJobs.get(c).list().isEmpty());}}
 @Test public void nestedImageFilterRetainsAncestorsAndSessionEmptyFolders()throws Exception{DestinationFolders f=new DestinationFolders(c);assertEquals(1,f.children(f.entry(new StorageAccess.Ref(null,root)),true,Collections.emptyList()).size());assertTrue(f.children(f.entry(new StorageAccess.Ref(null,pictures)),true,Collections.emptyList()).stream().noneMatch(e->e.name.equals("Empty")));assertTrue(f.children(f.entry(new StorageAccess.Ref(null,pictures)),true,Collections.singletonList(token(empty))).stream().anyMatch(e->e.name.equals("Empty")));}

}
