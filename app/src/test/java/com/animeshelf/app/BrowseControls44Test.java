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
 @Test public void sortChoicesApplyImmediatelyAndLayoutOpensColumnMenu()throws Exception{
  try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){
   Activity a=h.get();Ui.prepare(a);a.setContentView(new LinearLayout(a));int[] reloads={0};f.c.getSharedPreferences("display",0).edit().putString("sort","date").commit();
   PopupWindow sort=DisplayOptions.show(a,a.findViewById(android.R.id.content),()->reloads[0]++);
   View panel=sort.getContentView();
   assertTrue(sort.isShowing());
   assertNotNull(ActivitySmokeTest.text(panel,"媒体排序"));
   assertNull(ActivitySmokeTest.text(panel,"应用"));
   assertNull(ActivitySmokeTest.text(panel,"取消"));
   ActivitySmokeTest.text(panel,"文件名").performClick();
   assertEquals("name",f.c.getSharedPreferences("display",0).getString("sort",""));
   assertEquals(1,reloads[0]);
   ActivitySmokeTest.text(panel,"显示分组").performClick();
   assertEquals("none",f.c.getSharedPreferences("display",0).getString("dateGrouping",""));
   ActivitySmokeTest.text(panel,"升序").performClick();
   assertFalse(sort.isShowing());
   assertTrue(f.c.getSharedPreferences("display",0).getBoolean("sortAscending",false));
   PopupWindow modes=DisplayOptions.views(a,a.findViewById(android.R.id.content),()->{});
   ActivitySmokeTest.text(modes.getContentView(),"网格视图").performClick();
   PopupWindow columns=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
   assertFalse(modes.isShowing());assertNotNull(ActivitySmokeTest.text(columns.getContentView(),"6 列"));
   ActivitySmokeTest.text(columns.getContentView(),"5 列").performClick();
   assertEquals(5,f.c.getSharedPreferences("display",0).getInt("columns",3));
  }
 }
}
