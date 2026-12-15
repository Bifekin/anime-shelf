package com.animeshelf.app;
import android.app.*;
import android.graphics.*;
import android.view.*;
import java.io.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class BrowseControls44RenderTest {
 void draw(View root,String name,boolean dialog)throws Exception{SettingsLayoutTest.settle();int width=dialog?328:360;root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(dialog?740:800,dialog?View.MeasureSpec.AT_MOST:View.MeasureSpec.EXACTLY));int height=root.getMeasuredHeight();root.layout(0,0,width,height);SettingsLayoutTest.settle();Bitmap bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);root.draw(new Canvas(bitmap));File dir=new File("build/reports/browse44-previews");dir.mkdirs();try(FileOutputStream out=new FileOutputStream(new File(dir,name+".png"))){bitmap.compress(Bitmap.CompressFormat.PNG,100,out);}bitmap.recycle();}
 AlertDialog latest(){return org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();}
 @Test public void renderPendingHeaderSortAndTextOnlyLayoutInBothThemes()throws Exception{
  MediaBrowseTest f=new MediaBrowseTest();f.setup();for(String theme:new String[]{"dark","light"}){f.c.getSharedPreferences("display",0).edit().putString("theme",theme).commit();try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class).setup()){
   MainActivity a=h.get();ActivitySmokeTest.choose(a,R.id.navigationPending);f.drain((PagedGrid)f.field(a,"photosPager"));draw(((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0),theme+"-pending",false);
   a.findViewById(R.id.btnSaveMetadata).performClick();SettingsLayoutTest.settle();draw(latest().getWindow().getDecorView(),theme+"-save-confirm",true);latest().getButton(-2).performClick();SettingsLayoutTest.settle();
   a.findViewById(R.id.btnSort).performClick();
   android.widget.PopupWindow sort=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
   draw(sort.getContentView(),theme+"-sort",true);sort.dismiss();
   android.widget.PopupWindow modes=DisplayOptions.views(a,a.findViewById(R.id.topBadge),()->{});
   draw(modes.getContentView(),theme+"-layout",true);
   ActivitySmokeTest.text(modes.getContentView(),"网格视图").performClick();
   android.widget.PopupWindow columns=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
   draw(columns.getContentView(),theme+"-columns",true);columns.dismiss();
   a.findViewById(R.id.btnSearch).performClick();draw(((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0),theme+"-filter",false);assertEquals(View.GONE,a.findViewById(R.id.title).getVisibility());
  }}
 }
}
