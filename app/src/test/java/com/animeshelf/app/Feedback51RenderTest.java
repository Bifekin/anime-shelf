package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.view.*;
import com.animeshelf.app.rename.BatchRenameActivity;
import com.animeshelf.app.rename.RenameDialog;
import java.io.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class Feedback51RenderTest {
 void draw(View root,String name,int w,int h)throws Exception{GalleryInteractionTest.layout(root,w,h);SettingsLayoutTest.settle();GalleryInteractionTest.layout(root,w,h);Bitmap image=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);root.draw(new Canvas(image));File dir=new File("build/reports/feedback51-previews");dir.mkdirs();try(FileOutputStream out=new FileOutputStream(new File(dir,name+".png"))){image.compress(Bitmap.CompressFormat.PNG,100,out);}image.recycle();}
 View root(Activity a){return ((android.view.ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0);}
 @Test public void renderGuideAndBothRenameModes()throws Exception{DestinationPicker50Test f=new DestinationPicker50Test();f.setup();try(ActivityController<AppGuideActivity> h=Robolectric.buildActivity(AppGuideActivity.class).setup()){draw(root(h.get()),"01-app-guide",360,800);}
 try(ActivityController<BatchRenameActivity> h=Robolectric.buildActivity(BatchRenameActivity.class,new Intent(f.c,BatchRenameActivity.class).putExtra("selection",SelectionStore.save(f.c,Arrays.asList(f.photo,f.photo+1)))).setup()){draw(root(h.get()),"02-batch-rename",360,800);h.get().pattern.setText("作品_{n}_{name}");h.get().preview();SettingsLayoutTest.settle();AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();assertTrue(d.isShowing());draw(d.getWindow().getDecorView(),"03-batch-preview",328,360);d.dismiss();}
 try(ActivityController<GalleryActivity> h=Robolectric.buildActivity(GalleryActivity.class).setup()){RenameDialog.show(h.get(),Collections.singletonList(f.photo));SettingsLayoutTest.settle();AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();draw(d.getWindow().getDecorView(),"04-single-rename",328,240);d.dismiss();}}
}
