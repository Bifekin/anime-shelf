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
 @Test public void drawMultiSelectionAndNavigationWithoutExtraEntries()throws Exception{MediaBrowseTest f=new MediaBrowseTest();f.setup();try(ActivityController<GalleryActivity> h=Robolectric.buildActivity(GalleryActivity.class).setup()){GalleryActivity a=h.get();SettingsLayoutTest.settle();MediaAdapter adapter=ReflectionHelpers.getField(a,"adapter");adapter.setSelectionMode(true);adapter.toggle(f.first);ReflectionHelpers.callInstanceMethod(a,"updateSelection");draw(((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0),"selection-bar",360,800);a.findViewById(R.id.btnRating).performClick();PopupMenu p=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();assertEquals(6,p.getMenu().size());p.dismiss();NavigationMenu.show(a,NavigationMenu.ALL,n->{});Dialog drawer=org.robolectric.shadows.ShadowDialog.getLatestDialog();assertNull(drawer.findViewById(R.id.navigationUntagged));assertNull(SettingsLayoutTest.text(drawer.getWindow().getDecorView(),"次元相册"));draw(drawer.getWindow().getDecorView(),"navigation",304,800);drawer.dismiss();}}
}
