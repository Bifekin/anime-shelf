package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class Feedback53RenderTest {
 void draw(View root,String name,int w,int h)throws Exception{GalleryInteractionTest.layout(root,w,h);SettingsLayoutTest.settle();GalleryInteractionTest.layout(root,w,h);Bitmap image=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);root.draw(new Canvas(image));File dir=new File("build/reports/feedback53-previews");dir.mkdirs();try(FileOutputStream out=new FileOutputStream(new File(dir,name+".png"))){image.compress(Bitmap.CompressFormat.PNG,100,out);}image.recycle();}
 View root(Activity a){return ((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0);}
 @Test public void drawOrderSelectionBreadcrumbAndPlainSortDialogs()throws Exception{MediaBrowseTest f=new MediaBrowseTest();f.setup();for(int n=0;n<10;n++){Models.MediaItem m=new Models.MediaItem();m.uri="content://sort53/"+n;ThumbnailInputs.register(f.c,m.uri);m.name="Screenshot_20261101_"+n+".jpg";m.dateModified=n+1;f.db.upsertMedia(m);}try(ActivityController<CustomOrderActivity> h=Robolectric.buildActivity(CustomOrderActivity.class,new Intent(f.c,CustomOrderActivity.class).putExtra("query",new LibraryQuery().json())).setup()){CustomOrderActivity a=h.get();SettingsLayoutTest.settle();draw(root(a),"01-custom-order",360,800);a.draft.toggle(a.draft.order.get(0));a.draft.toggle(a.draft.order.get(4));a.adapter.notifyDataSetChanged();a.status();draw(root(a),"02-multiple-selected",360,800);a.draft.begin(a.draft.order.get(4));a.adapter.notifyDataSetChanged();draw(root(a),"03-moving-block",360,800);a.draft.end(false);}
 try(ActivityController<GalleryActivity> h=Robolectric.buildActivity(GalleryActivity.class,new Intent(f.c,GalleryActivity.class).putExtra("mode","folder").putExtra("folderPath","primary|Pictures/Anime/Sub").putExtra("disableCategoryCover",true)).setup()){GalleryActivity a=h.get();a.navigateFolder("primary|Pictures");draw(root(a),"04-nested-path",360,800);PopupWindow sort=DisplayOptions.show(a,()->{});draw(sort.getContentView(),"05-sort-popup",sort.getWidth(),520);ActivitySmokeTest.text(sort.getContentView(),"按日分组").performClick();PopupWindow grouping=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();draw(grouping.getContentView(),"06-grouping-popup",192,192);grouping.dismiss();sort.dismiss();}}
}
