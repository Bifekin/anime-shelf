package com.animeshelf.app;
import android.app.*;
import android.view.*;
import android.widget.*;
import android.graphics.*;
import java.io.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class Feedback52RenderTest {
 void draw(View root,String name,int w,int h)throws Exception{GalleryInteractionTest.layout(root,w,h);SettingsLayoutTest.settle();GalleryInteractionTest.layout(root,w,h);Bitmap image=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);root.draw(new Canvas(image));File dir=new File("build/reports/feedback52-previews");dir.mkdirs();try(FileOutputStream out=new FileOutputStream(new File(dir,name+".png"))){image.compress(Bitmap.CompressFormat.PNG,100,out);}image.recycle();}
 @Test public void drawMultiSelectionAndNavigationWithoutExtraEntries()throws Exception{
  MediaBrowseTest f=new MediaBrowseTest();f.setup();
  try(ActivityController<GalleryActivity> h=Robolectric.buildActivity(GalleryActivity.class).setup()){
   GalleryActivity a=h.get();
   SettingsLayoutTest.settle();
   MediaAdapter adapter=ReflectionHelpers.getField(a,"adapter");
   adapter.setSelectionMode(true);adapter.toggle(f.first);
   ReflectionHelpers.callInstanceMethod(a,"updateSelection");
   draw(((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0),"selection-bar",360,800);
   a.findViewById(R.id.btnMoreViewer).performClick();
   PopupMenu p=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
   SubMenu ratings=p.getMenu().findItem(R.id.btnRating).getSubMenu();
   assertNotNull(ratings);
   assertEquals(6,ratings.size());
   p.dismiss();
   NavigationMenu.show(a,NavigationMenu.ALL,n->{});
   Dialog drawer=org.robolectric.shadows.ShadowDialog.getLatestDialog();
   assertNull(drawer.findViewById(R.id.navigationUntagged));
   assertNull(SettingsLayoutTest.text(drawer.getWindow().getDecorView(),a.getString(R.string.app_name)));
   draw(drawer.getWindow().getDecorView(),"navigation",304,800);
   drawer.dismiss();
  }
 }
 @Test public void navigationGroupsUseEqualColumnsAndKeepStandaloneRows()throws Exception{
  MediaBrowseTest fixture=new MediaBrowseTest();
  fixture.setup();
  try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){
   int[] opened={-1};
   NavigationMenu.show(host.get(),NavigationMenu.TAGS,index->opened[0]=index);
   Dialog drawer=org.robolectric.shadows.ShadowDialog.getLatestDialog();
   View root=drawer.getWindow().getDecorView();
   draw(root,"navigation-groups",316,800);
   View albums=drawer.findViewById(R.id.navigationAlbums),tags=drawer.findViewById(R.id.navigationTags);
   View folders=drawer.findViewById(R.id.navigationFolders),bookmarks=drawer.findViewById(R.id.navigationBookmarks);
   View settings=drawer.findViewById(R.id.navigationSettings),scan=drawer.findViewById(R.id.navigationImport);
   assertSame(albums.getParent(),folders.getParent());
   assertSame(folders.getParent(),tags.getParent());
   assertTrue(Math.abs(albums.getWidth()-tags.getWidth())<=1);
   assertTrue(tags.isSelected());
   assertEquals(bookmarks.getWidth(),settings.getWidth());
   assertTrue(bookmarks.getWidth()>albums.getWidth());
   for(int title:new int[]{R.string.nav_section_collections,R.string.nav_section_browse,
           R.string.nav_section_tools,R.string.nav_section_tasks}){
    View heading=SettingsLayoutTest.text(root,host.get().getString(title));
    assertNotNull(heading);
    assertTrue(heading.isAccessibilityHeading());
   }
   View metadata=drawer.findViewById(R.id.navigationMetadataTasks);
   View files=drawer.findViewById(R.id.navigationFileTasks);
   assertSame(metadata.getParent(),files.getParent());
   assertEquals(albums.getWidth(),metadata.getWidth());
   View taskRow=(View)metadata.getParent();
   assertTrue(taskRow.getTop()>((View)scan.getParent()).getBottom());
   assertTrue(settings.getTop()>taskRow.getBottom());
   View stacks=drawer.findViewById(R.id.navigationImageStacks);
   assertEquals(BuildConfig.IMAGE_SEARCH,stacks!=null);
   if(stacks!=null)assertSame(stacks.getParent(),drawer.findViewById(R.id.navigationImageSearch).getParent());
   assertSame(drawer.findViewById(R.id.navigationSearch).getParent(),stacks!=null?stacks.getParent():scan.getParent());
   scan.performClick();
   assertEquals(NavigationMenu.IMPORT,opened[0]);
   assertFalse(drawer.isShowing());
  }
 }
}
