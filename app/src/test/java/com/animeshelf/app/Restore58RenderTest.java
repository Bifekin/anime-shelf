package com.animeshelf.app;
import android.app.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.android.controller.ActivityController;
@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class Restore58RenderTest {
 void draw(View v,String name,int w,int h)throws Exception{v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.AT_MOST));v.layout(0,0,w,v.getMeasuredHeight());SettingsLayoutTest.settle();v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.AT_MOST));v.layout(0,0,w,v.getMeasuredHeight());Bitmap b=Bitmap.createBitmap(w,v.getMeasuredHeight(),Bitmap.Config.ARGB_8888);v.draw(new Canvas(b));File dir=new File("build/reports/restore58-previews");dir.mkdirs();try(OutputStream out=new FileOutputStream(new File(dir,name+".png"))){b.compress(Bitmap.CompressFormat.PNG,100,out);}b.recycle();}
 @Test public void drawRestoreBeforeAndAfterChoosingTheArchive()throws Exception{new ActivitySmokeTest().setup();try(ActivityController<ToolsActivity> h=Robolectric.buildActivity(ToolsActivity.class).setup()){ToolsActivity a=h.get();a.backupHome();a.showRestore();draw(a.restoreDialog.getWindow().getDecorView(),"01-restore-empty",328,300);a.restoreUri="content://backup/library.zip";a.restoreName="/storage/emulated/999/Download/次元相册-图库备份-2026-11-04.zip";a.restoreFileButton.setText(a.restoreName);((CheckBox)((LinearLayout)a.restoreFileButton.getParent()).getChildAt(1)).setChecked(true);((CheckBox)((LinearLayout)a.restoreFileButton.getParent()).getChildAt(1)).jumpDrawablesToCurrentState();draw(a.restoreDialog.getWindow().getDecorView(),"02-restore-selected",328,320);}}
 @Test public void drawDiscardTagChangesAndSharedChooser()throws Exception{
  TagDraftTest fixture=new TagDraftTest();
  fixture.setup();
  try(ActivityController<TagEditorActivity> host=Robolectric.buildActivity(TagEditorActivity.class,fixture.intent()).setup()){
   TagDraftTest.drain();
   TagEditorActivity editor=host.get();
   editor.stage("测试草稿");
   TagDraftTest.drain();
   org.junit.Assert.assertTrue(editor.draft.dirty());
   editor.onBackPressed();
   AlertDialog confirm=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
   SettingsLayoutTest.settle();
   org.junit.Assert.assertEquals("放弃",confirm.getButton(-1).getText().toString());
   org.junit.Assert.assertEquals(GalleryPalette.foreground(SettingsUi.dangerColor(editor)),confirm.getButton(-1).getCurrentTextColor());
   draw(confirm.getWindow().getDecorView(),"03-tag-discard",316,420);
   confirm.dismiss();
   TagUi.Chooser chooser=new TagUi.Chooser(editor,"所属标签组","按名称查找，可选择多个标签组",
     java.util.Arrays.asList(new TagUi.Choice(1,"角色",""),new TagUi.Choice(2,"作品","")),
     java.util.Collections.singleton(1L),true,"保存",ids->{},null,null);
   chooser.show();
   draw(chooser.dialog.getWindow().getDecorView(),"04-tag-group-chooser",316,540);
   chooser.dialog.dismiss();
  }
 }
}
