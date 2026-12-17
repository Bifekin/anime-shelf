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
 void draw(SmartAlbumActivity a,String name)throws Exception{a.name.setCursorVisible(false);a.name.clearFocus();Shadows.shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);View root=((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0);root.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(800,View.MeasureSpec.EXACTLY));root.layout(0,0,360,800);checkGroup(a.editor);Bitmap bitmap=Bitmap.createBitmap(360,800,Bitmap.Config.ARGB_8888);root.draw(new Canvas(bitmap));File folder=new File("build/reports/smart-home-previews");assertTrue(folder.isDirectory()||folder.mkdirs());try(FileOutputStream stream=new FileOutputStream(new File(folder,name+".png"))){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,stream));}bitmap.recycle();}
 private static void checkGroup(SmartAlbumActivity.GroupEditor group){
  var add=group.add;
  assertTrue(add.isClickable()&&add.isEnabled());
  assertTrue(add.getHeight()>=34&&add.getHeight()<=40);
  assertEquals(1,add.getLineCount());
  assertEquals(0,add.getLayout().getEllipsisCount(0));
  int content=add.getCompoundPaddingStart()+add.getCompoundPaddingEnd()
          +(int)Math.ceil(add.getPaint().measureText(add.getText().toString()));
  assertTrue("add label clipped",add.getWidth()>=content-1);
  assertTrue("add button should fit its label",add.getWidth()<=content+12);
  assertTrue(group.more.getWidth()>=48&&group.more.getHeight()>=48);
  assertEquals(group.cs.size(),group.conditions.getChildCount());
  int last=0;
  for(var row:group.cs){
   assertTrue(row.root.getTop()>=last+4);
   assertTrue(row.summary.getWidth()>0&&row.more.getLeft()>=row.summary.getRight());
   assertTrue(row.more.isClickable()&&row.more.getRight()<=row.root.getWidth());
   last=row.root.getBottom();
  }
  for(var child:group.gs)checkGroup(child);
 }
 @Test public void emptySimpleAndNestedHomePagesRenderWithPhoneSizedControls()throws Exception{
  MediaBrowseTest f=new MediaBrowseTest();f.setup();try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();draw(a,"empty");a.name.setText("旅行相册");a.editor.add(new SmartRule.Condition("nestedFolder","in",new SmartValues.FolderScope(Collections.emptyList(),Collections.singleton("primary|Pictures/旅行*"),true).serialize()));a.editor.add(new SmartRule.Condition("tag","allTags",SmartTagRules.value(Collections.singleton(f.tag))));a.editor.add(new SmartRule.Condition("folder","in",SmartValues.folders(Collections.singleton("primary|Pictures/精选"),false)));draw(a,"simple");SmartRule.Group or=new SmartRule.Group();or.match="any";or.conditions.add(new SmartRule.Condition("name","contains","角色 A"));or.conditions.add(new SmartRule.Condition("name","contains","角色 B"));a.editor.addGroup(or);a.editor.conditions.removeView(a.editor.cs.remove(1).root);draw(a,"nested");assertEquals("any",a.collect().groups.get(0).match);assertEquals("全部满足",a.editor.mode.getSelectedItem());assertEquals("任意满足",a.editor.gs.get(0).mode.getSelectedItem());
  }
 }
}
