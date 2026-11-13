package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w800dp-h1100dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class DestinationPicker50RenderTest {
 void settle(DestinationPickerActivity p)throws Exception{for(int n=0;n<5;n++){p.io.submit(()->{}).get(15,TimeUnit.SECONDS);Shadows.shadowOf(Looper.getMainLooper()).idle();}}
 void draw(View root,String name,int w,int h)throws Exception{GalleryInteractionTest.layout(root,w,h);SettingsLayoutTest.settle();GalleryInteractionTest.layout(root,w,h);Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);root.draw(new Canvas(b));File dir=new File("build/reports/destination50-previews");dir.mkdirs();try(FileOutputStream out=new FileOutputStream(new File(dir,name+".png"))){b.compress(Bitmap.CompressFormat.PNG,100,out);}b.recycle();}
 View root(Activity a){return ((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0);}
 @Test public void renderFlatNestedCreationAndPhoneWidth()throws Exception{
  DestinationPicker50Test f=new DestinationPicker50Test();f.setup();
  f.c.getSharedPreferences("display",0).edit().putInt("folderColumns",4).commit();
  for(int n=0;n<8;n++){File dir=new File(f.pictures,new String[]{"游戏记录","pixiv","Camera","Screenshots","旅行","Over Field","QQ","testapp"}[n]);assertTrue(dir.mkdir());f.photo(dir,"sample.jpg");}
  try(ActivityController<DestinationPickerActivity> h=f.open()){
   DestinationPickerActivity p=h.get();settle(p);p.selected=f.token(f.a);p.adapter.notifyDataSetChanged();p.render();draw(root(p),"01-flat-selected-tablet",800,1100);
   assertEquals(4,p.grid.getNumColumns());assertTrue(p.grid.getChildCount()>0);boolean mark=false;for(int n=0;n<p.grid.getChildCount();n++)if(p.grid.getChildAt(n).isActivated())mark=true;assertTrue(mark);
   p.toggleView();settle(p);p.jump(p.current-1);settle(p);draw(root(p),"02-nested-current-parent",800,1100);assertTrue(p.rows.stream().anyMatch(e->e.name.equals("Empty")));assertEquals(f.token(f.a),p.trail.get(p.current+1));assertEquals(Color.WHITE,((TextView)p.crumbs.getChildAt(p.current+1)).getCurrentTextColor());
   p.beginCreate();settle(p);draw(root(p),"03-choose-parent",800,1100);p.confirm();draw(ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView(),"04-folder-name-dialog",560,300);ShadowAlertDialog.getLatestAlertDialog().getButton(-2).performClick();settle(p);
   p.toggleView();settle(p);DestinationFolders.Entry made=p.catalog.create(p.catalog.entry(new StorageAccess.Ref(null,f.pictures)),"新建文件夹");p.temporary.add(made.token);p.reload();settle(p);draw(root(p),"05-session-empty-folder",800,1100);assertEquals("新建文件夹",p.rows.get(0).name);

  }
 }
 @Test @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") public void renderPhoneWidthWithAllFourActionsVisible()throws Exception{DestinationPicker50Test f=new DestinationPicker50Test();f.setup();try(ActivityController<DestinationPickerActivity> h=f.open()){DestinationPickerActivity p=h.get();settle(p);draw(root(p),"06-phone-width",360,800);assertEquals(2,p.grid.getNumColumns());assertTrue(p.confirm.getWidth()>=40);assertTrue(p.view.getRight()<=360);}}

}
