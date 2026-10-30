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

/** Render the actual Android controls so the twelve forms can be inspected together. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SmartConditionRenderTest {
 @Test public void twelveConditionPagesRenderAtPhoneWidthWithReachableActions()throws Exception{
  MediaBrowseTest f=new MediaBrowseTest();f.setup();List<SmartRule.Condition> seeds=Arrays.asList(
   new SmartRule.Condition("folder","in",SmartValues.folders(Collections.singleton("primary|Pictures/testapp"),true)),
   new SmartRule.Condition("tag","allTags",SmartTagRules.value(Collections.singleton(f.tag))),
   new SmartRule.Condition("tagCount","eq","0"),new SmartRule.Condition("rating","in","[4,5]"),
   new SmartRule.Condition("orientation","in","[\"portrait\",\"landscape\"]"),new SmartRule.Condition("video","eq","0"),
   new SmartRule.Condition("extension","in","[\"jpg\",\"png\"]"),new SmartRule.Condition("name","contains","Screenshot"),
   new SmartRule.Condition("fullPath","contains","/Pictures/testapp/"),new SmartRule.Condition("megapixels","gte","2.5"),
   new SmartRule.Condition("favorite","eq","1"),new SmartRule.Condition("dateModified","lastMonths","3"));
  File output=new File("build/reports/condition-previews");assertTrue(output.isDirectory()||output.mkdirs());
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();a.name.setCursorVisible(false);a.name.clearFocus();for(SmartRule.Condition seed:seeds){a.openCondition(a.editor,null,seed);SmartAlbumActivity.ConditionForm form=a.activeForm;form.value.setCursorVisible(false);form.dateQuantity.setCursorVisible(false);form.value.clearFocus();form.dateQuantity.clearFocus();Shadows.shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);RulePage page=a.activeDialog;page.root.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(800,View.MeasureSpec.EXACTLY));page.root.layout(0,0,360,800);assertTrue(page.confirm.getWidth()>=48);assertTrue(page.confirm.getRight()<=360);assertTrue(page.close.getWidth()>=48);assertTrue(form.field.getWidth()>200);Bitmap bitmap=Bitmap.createBitmap(360,800,Bitmap.Config.ARGB_8888);page.root.draw(new Canvas(bitmap));try(FileOutputStream stream=new FileOutputStream(new File(output,seed.field+".png"))){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,stream));}bitmap.recycle();page.close.performClick();assertTrue(a.draft().conditions.isEmpty());}
   a.openCondition(a.editor,null,new SmartRule.Condition("folder","in",""));SmartAlbumActivity.ConditionForm form=a.activeForm;form.field.setSelection(Arrays.asList(form.keys).indexOf("name"));Shadows.shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);assertEquals("contains",form.value().op);a.activeDialog.close.performClick();
  }
 }
}
