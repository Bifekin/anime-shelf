package com.animeshelf.app;
import com.animeshelf.app.grid.MediaRecyclerView;
import android.app.*;
import android.content.*;
import android.view.*;
import android.widget.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class BrowseControls44Test {
 MediaBrowseTest f;
 @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();MetadataWriteService.running=false;}
 @After public void close(){if(f!=null&&f.db!=null)f.db.close();}
 static AlertDialog latest(){return org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();}
 void order(Activity a,int last){View search=a.findViewById(R.id.btnSearch),save=a.findViewById(R.id.btnSaveMetadata),sort=a.findViewById(R.id.btnSort);assertNotNull(save);assertEquals(View.VISIBLE,save.getVisibility());ViewGroup bar=(ViewGroup)sort.getParent();assertTrue(bar.indexOfChild(search)<bar.indexOfChild(save));assertTrue(bar.indexOfChild(save)<bar.indexOfChild(sort));assertTrue(bar.indexOfChild(sort)<bar.indexOfChild(a.findViewById(last)));}
 @Test public void pendingToolbarSaveIsSecondAndConfirmationStillSavesTheEntireLibrary()throws Exception{
  try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class).setup()){
   MainActivity a=h.get();ActivitySmokeTest.choose(a,R.id.navigationPending);f.drain((PagedGrid)f.field(a,"photosPager"));order(a,R.id.topBadge);
   a.findViewById(R.id.btnSearch).performClick();((EditText)a.findViewById(R.id.mediaFilenameFilter)).setText("no-match");f.drain((PagedGrid)f.field(a,"photosPager"));assertEquals(View.GONE,a.findViewById(R.id.title).getVisibility());
   a.findViewById(R.id.btnSaveMetadata).performClick();SettingsLayoutTest.settle();assertTrue(Shadows.shadowOf(latest()).getTitle().toString().contains("保存全部"));latest().getButton(-2).performClick();SettingsLayoutTest.settle();assertNull(new MetadataWriteBatch(f.c).latest());
   a.findViewById(R.id.btnSaveMetadata).performClick();SettingsLayoutTest.settle();latest().getButton(-1).performClick();SettingsLayoutTest.settle();assertEquals(2,new MetadataWriteBatch(f.c).latest().total);
   ActivitySmokeTest.choose(a,R.id.navigationAlbums);assertEquals(View.GONE,a.findViewById(R.id.btnSaveMetadata).getVisibility());assertEquals(View.VISIBLE,a.findViewById(R.id.title).getVisibility());
  }
 }
 @Test public void nestedPendingToolbarHidesSaveWhileSelectingAndMenuHasNoDuplicateSave()throws Exception{
  LibraryQuery q=new LibraryQuery();q.filter="pending";try(ActivityController<GalleryActivity> h=Robolectric.buildActivity(GalleryActivity.class,new Intent(f.c,GalleryActivity.class).putExtra("query",q.json())).setup()){
   GalleryActivity a=h.get();f.drain((PagedGrid)f.field(a,"pager"));order(a,R.id.btnSelect);a.findViewById(R.id.btnSelect).performClick();PopupMenu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();assertNull(menu.getMenu().findItem(4));assertNotNull(menu.getMenu().findItem(5));menu.dismiss();
   MediaAdapter adapter=((MediaRecyclerView)a.findViewById(R.id.grid)).mediaAdapter();adapter.setSelectionMode(true);java.lang.reflect.Method update=GalleryActivity.class.getDeclaredMethod("updateSelection");update.setAccessible(true);update.invoke(a);assertEquals(View.GONE,a.findViewById(R.id.btnSaveMetadata).getVisibility());a.onBackPressed();assertEquals(View.VISIBLE,a.findViewById(R.id.btnSaveMetadata).getVisibility());
  }
 }
 @Test public void sortAndInlineViewChoicesApplyImmediately()throws Exception{
  try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){
   Activity a=h.get();Ui.prepare(a);a.setContentView(new LinearLayout(a));int[] reloads={0};f.c.getSharedPreferences("display",0).edit().putString("sort","date").commit();
   PopupWindow sort=DisplayOptions.show(a,a.findViewById(android.R.id.content),()->reloads[0]++);
   View panel=sort.getContentView();
   assertTrue(sort.isShowing());
   assertNotNull(ActivitySmokeTest.text(panel,"排序方式"));
   assertNull(ActivitySmokeTest.text(panel,"显示选项"));
   assertNull(ActivitySmokeTest.text(panel,"应用"));
   assertNull(ActivitySmokeTest.text(panel,"取消"));
   ActivitySmokeTest.text(panel,"修改时间").performClick();
   assertEquals(0,reloads[0]);
   ActivitySmokeTest.text(panel,"文件名").performClick();
   assertEquals("name",f.c.getSharedPreferences("display",0).getString("sort",""));
   ActivitySmokeTest.text(panel,"文件名").performClick();
   assertEquals(1,reloads[0]);
   assertTrue(sort.isShowing());
   ActivitySmokeTest.text(panel,"显示分组").performClick();
   assertEquals("none",f.c.getSharedPreferences("display",0).getString("dateGrouping",""));
   assertEquals(2,reloads[0]);
   assertTrue(((RadioButton)ActivitySmokeTest.text(panel,"升序")).isChecked());
   ActivitySmokeTest.text(panel,"升序").performClick();
   assertEquals(3,reloads[0]);
   assertFalse(sort.isShowing());
   assertTrue(f.c.getSharedPreferences("display",0).getBoolean("sortAscending",false));
   int[] presentation={0};
   AlertDialog modes=DisplayOptions.views(a,a.findViewById(android.R.id.content),()->presentation[0]++);
   View content=modes.getWindow().getDecorView();
   assertNotNull(ActivitySmokeTest.text(content,"网格"));
   assertNotNull(ActivitySmokeTest.text(content,"6"));
   ActivitySmokeTest.text(content,"5").performClick();
   assertTrue(modes.isShowing());
   assertEquals(1,presentation[0]);
   assertEquals(5,f.c.getSharedPreferences("display",0).getInt("columns",3));
   modes.dismiss();
  }
 }

 @Test public void compactGroupingKeepsFullSubmenuLabelsAndIndependentUnits(){
  try(var h=Robolectric.buildActivity(Activity.class).setup()){
   Activity a=h.get();Ui.prepare(a);
   Button anchor=Ui.button(a,"排序");a.setContentView(anchor);
   var prefs=a.getSharedPreferences("display",0);
   prefs.edit().clear().commit();
   int[] reloads={0};
   PopupWindow popup=DisplayOptions.show(a,anchor,()->reloads[0]++);
   View panel=popup.getContentView();
   ActivitySmokeTest.text(panel,"按日").performClick();
   PopupWindow dates=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
   for(String label:new String[]{"按日分组","按周分组","按月分组","按年分组"})
    assertNotNull(label,ActivitySmokeTest.text(dates.getContentView(),label));
   ActivitySmokeTest.text(dates.getContentView(),"按月分组").performClick();
   assertFalse(dates.isShowing());
   assertEquals("month",prefs.getString("dateGrouping",""));
   assertNotNull(ActivitySmokeTest.text(panel,"按月"));
   ActivitySmokeTest.text(panel,"文件名").performClick();
   ActivitySmokeTest.text(panel,"前 1 字").performClick();
   PopupWindow names=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
   assertNotNull(ActivitySmokeTest.text(names.getContentView(),"首字符"));
   for(int n=2;n<=8;n++){
    String label="前 "+n+" 个字符";
    assertNotNull(label,ActivitySmokeTest.text(names.getContentView(),label));
   }
   ActivitySmokeTest.text(names.getContentView(),"前 8 个字符").performClick();
   assertFalse(names.isShowing());
   assertEquals(8,prefs.getInt("namePrefixChars",0));
   assertTrue(ActivitySmokeTest.text(panel,"前 8 字").isEnabled());
   LibraryQuery global=new LibraryQuery();
   DisplayOptions.apply(a,global);
   assertEquals(8,global.namePrefixChars);
   assertEquals("month",global.grouping);
   ActivitySmokeTest.text(panel,"修改时间").performClick();
   assertNotNull(ActivitySmokeTest.text(panel,"按月"));
   assertEquals(4,reloads[0]);
   ActivitySmokeTest.text(panel,"文件名").performClick();
   assertTrue(ActivitySmokeTest.text(panel,"前 8 字").isEnabled());
   assertTrue(popup.isShowing());
   popup.dismiss();
  }
 }

 @Test public void enablingGroupingForOneAlbumDoesNotTurnItOnForTheGallery(){
  try(var h=Robolectric.buildActivity(Activity.class).setup()){
   var a=h.get();Ui.prepare(a);
   Button anchor=Ui.button(a,"排序");a.setContentView(anchor);
   var prefs=a.getSharedPreferences("display",0);
   prefs.edit().clear().putString("sort","name").putBoolean("showMediaGroupHeaders",false).commit();
   LibraryQuery album=new LibraryQuery();
   album.mode="album";album.id=f.album;
   var popup=DisplayOptions.show(a,anchor,album,()->{});
   View panel=popup.getContentView();
   ActivitySmokeTest.text(panel,"仅在当前界面生效").performClick();
   ActivitySmokeTest.text(panel,"显示分组").performClick();
   DisplayOptions.applyMedia(a,album);
   assertEquals("day",album.grouping);
   assertFalse(DisplayOptions.showGroupHeaders(prefs));
   LibraryQuery other=new LibraryQuery();
   DisplayOptions.applyMedia(a,other);assertEquals("none",other.grouping);
   ActivitySmokeTest.text(panel,"仅在当前界面生效").performClick();
   DisplayOptions.applyMedia(a,album);assertEquals("none",album.grouping);
   popup.dismiss();
  }
 }
 @Test public void eightCharacterPrefixSurvivesGroupingAndLocalSortToggle(){
  try(var h=Robolectric.buildActivity(Activity.class).setup()){
   Activity a=h.get();Ui.prepare(a);
   Button anchor=Ui.button(a,"排序");a.setContentView(anchor);
   var prefs=a.getSharedPreferences("display",0);
   prefs.edit().clear().putString("sort","name").putInt("namePrefixChars",2).commit();
   LibraryQuery album=new LibraryQuery();
   album.mode="album";album.id=f.album;
   PopupWindow popup=DisplayOptions.show(a,anchor,album,()->{});
   View panel=popup.getContentView();
   ActivitySmokeTest.text(panel,"仅在当前界面生效").performClick();
   ActivitySmokeTest.text(panel,"前 2 字").performClick();
   var names=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
   ActivitySmokeTest.text(names.getContentView(),"前 8 个字符").performClick();
   ActivitySmokeTest.text(panel,"显示分组").performClick();
   assertFalse(ActivitySmokeTest.text(panel,"前 8 字").isEnabled());
   popup.dismiss();
   DisplayOptions.applyMedia(a,album);
   assertEquals("none",album.grouping);
   assertEquals(8,album.namePrefixChars);
   assertEquals(2,prefs.getInt("namePrefixChars",0));

   popup=DisplayOptions.show(a,anchor,album,()->{});
   panel=popup.getContentView();
   assertTrue(((CheckBox)ActivitySmokeTest.text(panel,"仅在当前界面生效")).isChecked());
   ActivitySmokeTest.text(panel,"显示分组").performClick();
   assertTrue(ActivitySmokeTest.text(panel,"前 8 字").isEnabled());
   DisplayOptions.applyMedia(a,album);
   assertEquals("day",album.grouping);
   assertEquals(8,album.namePrefixChars);
   ActivitySmokeTest.text(panel,"仅在当前界面生效").performClick();
   DisplayOptions.applyMedia(a,album);
   assertEquals(2,album.namePrefixChars);
   assertTrue(ActivitySmokeTest.text(panel,"前 2 字").isEnabled());
   popup.dismiss();
  }
 }

 @Test public void manualAlbumOrderRemainsLocalAndDoesNotReloadWhenReselected(){
  try(var h=Robolectric.buildActivity(Activity.class).setup()){
   Activity a=h.get();Ui.prepare(a);
   Button anchor=Ui.button(a,"排序");a.setContentView(anchor);
   var prefs=a.getSharedPreferences("display",0);
   prefs.edit().clear().commit();
   LibraryQuery album=new LibraryQuery();
   album.mode="album";album.id=f.album;
   int[] reloads={0};
   PopupWindow popup=DisplayOptions.show(a,anchor,album,()->reloads[0]++);
   View panel=popup.getContentView();
   ActivitySmokeTest.text(panel,"仅在当前界面生效").performClick();
   RadioButton manual=(RadioButton)ActivitySmokeTest.text(panel,"相册手动顺序");
   manual.performClick();
   manual.performClick();
   assertEquals(2,reloads[0]);
   assertTrue(manual.isChecked());
   assertTrue(manual.isSelected());
   assertTrue(popup.isShowing());
   ActivitySmokeTest.text(panel,"降序").performClick();
   assertFalse(popup.isShowing());
   assertEquals(3,reloads[0]);
   new MediaSort(a,album).read(album);
   assertEquals("manual",album.sort);
   assertFalse(album.isAscending());
   assertEquals("modified",new MediaSort(a,new LibraryQuery()).sort());
  }
 }
}
