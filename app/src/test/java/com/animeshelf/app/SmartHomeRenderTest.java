package com.animeshelf.app;
import android.graphics.*;
import android.os.Looper;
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
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SmartHomeRenderTest {
 void draw(SmartAlbumActivity a,String name)throws Exception{a.name.setCursorVisible(false);a.name.clearFocus();Shadows.shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);View root=((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0);root.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(800,View.MeasureSpec.EXACTLY));root.layout(0,0,360,800);assertTrue(a.editor.add.getWidth()>250);assertEquals(48,a.editor.add.getHeight());assertTrue(a.editor.more.getWidth()>=48);Bitmap bitmap=Bitmap.createBitmap(360,800,Bitmap.Config.ARGB_8888);root.draw(new Canvas(bitmap));File folder=new File("build/reports/smart-home-previews");assertTrue(folder.isDirectory()||folder.mkdirs());try(FileOutputStream stream=new FileOutputStream(new File(folder,name+".png"))){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,stream));}bitmap.recycle();}
 @Test public void emptySimpleAndNestedHomePagesRenderWithPhoneSizedControls()throws Exception{
  MediaBrowseTest f=new MediaBrowseTest();f.setup();try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();draw(a,"empty");a.name.setText("旅行相册");a.editor.add(new SmartRule.Condition("nestedFolder","in",new SmartValues.FolderScope(Collections.emptyList(),Collections.singleton("primary|Pictures/旅行*"),true).serialize()));a.editor.add(new SmartRule.Condition("tag","allTags",SmartTagRules.value(Collections.singleton(f.tag))));a.editor.add(new SmartRule.Condition("folder","in",SmartValues.folders(Collections.singleton("primary|Pictures/精选"),false)));draw(a,"simple");SmartRule.Group or=new SmartRule.Group();or.match="any";or.conditions.add(new SmartRule.Condition("name","contains","角色 A"));or.conditions.add(new SmartRule.Condition("name","contains","角色 B"));a.editor.addGroup(or);a.editor.children.removeView(a.editor.cs.remove(1).root);draw(a,"nested");assertEquals("any",a.collect().groups.get(0).match);assertEquals("全部满足",a.editor.mode.getSelectedItem());assertEquals("任意满足",a.editor.gs.get(0).mode.getSelectedItem());
  }
 }
}
