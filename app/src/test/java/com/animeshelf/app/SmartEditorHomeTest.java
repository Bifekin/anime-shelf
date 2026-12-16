package com.animeshelf.app;
import android.app.*;
import android.content.Intent;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w320dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SmartEditorHomeTest {
 MediaBrowseTest f;
 @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
 void settle(){Shadows.shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);}
 SmartAlbumActivity quiet(SmartAlbumActivity a){a.name.setCursorVisible(false);a.name.clearFocus();settle();return a;}
 <T extends View>T find(View view,Class<T> kind){if(kind.isInstance(view))return kind.cast(view);if(view instanceof ViewGroup)for(int n=0;n<((ViewGroup)view).getChildCount();n++){T result=find(((ViewGroup)view).getChildAt(n),kind);if(result!=null)return result;}return null;}
 View description(View view,String text){if(text.equals(String.valueOf(view.getContentDescription())))return view;if(view instanceof ViewGroup)for(int n=0;n<((ViewGroup)view).getChildCount();n++){View result=description(((ViewGroup)view).getChildAt(n),text);if(result!=null)return result;}return null;}
 @Test public void primaryAddIsTheOnlyActionBelowTheNameAndExtrasHaveOneAnchoredMenu(){
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=quiet(host.get());View root=a.findViewById(android.R.id.content);assertNull(ActivitySmokeTest.text(root,"多标签"));assertNotNull(ActivitySmokeTest.text(root,"预览结果"));assertNotNull(ActivitySmokeTest.text(root,"搜索与筛选"));assertNull(ActivitySmokeTest.text(root,"查看／编辑规则文本"));assertEquals(View.GONE,a.preview.getVisibility());assertNotNull(description(root,"智能相册更多操作"));PopupMenu page=a.pageMenu(description(root,"智能相册更多操作"));assertEquals(2,page.getMenu().size());assertEquals("预览结果",page.getMenu().getItem(0).getTitle());assertEquals("规则文本",page.getMenu().getItem(1).getTitle());page.dismiss();a.editor.add.performClick();assertNotNull(a.activeForm);assertEquals("folder",a.activeForm.value().field);a.activeForm.value.setCursorVisible(false);a.activeDialog.close.performClick();assertTrue(a.draft().conditions.isEmpty());
  }
 }
 @Test public void rowTapAndAnchoredMenuEditOrRemoveOnlyTheDraft(){
  SmartRule original=new SmartRule();original.conditions.add(new SmartRule.Condition("rating","gte","4"));long id=f.db.createAlbum("智能",null,true,original.toJson());
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class,new Intent(f.c,SmartAlbumActivity.class).putExtra("albumId",id)).setup()){
   SmartAlbumActivity a=quiet(host.get());SmartAlbumActivity.ConditionEditor row=a.editor.cs.get(0);assertEquals(2,row.root.getChildCount());assertEquals("评级 · 大于等于 4",row.summary.getText().toString());row.root.performClick();assertNotNull(a.activeForm);a.activeForm.value.setCursorVisible(false);a.activeForm.value.setText("5");a.activeDialog.close.performClick();assertEquals("4",row.condition.value);assertSame(a.editor.conditions,row.root.getParent());
   row.menu().getMenu().performIdentifierAction(3,0);
   assertEquals(2,a.editor.conditions.getChildCount());
   assertSame(a.editor.cs.get(1).root,a.editor.conditions.getChildAt(1));
   a.editor.cs.get(1).menu().getMenu().performIdentifierAction(2,0);
   assertEquals(1,a.editor.conditions.getChildCount());
   PopupMenu menu=row.menu();assertEquals("编辑条件",menu.getMenu().getItem(0).getTitle());menu.getMenu().performIdentifierAction(1,0);assertNotNull(a.activeForm);a.activeForm.value.setCursorVisible(false);a.activeDialog.close.performClick();menu=row.menu();menu.getMenu().performIdentifierAction(2,0);assertTrue(a.draft().conditions.isEmpty());menu.getMenu().performIdentifierAction(1,0);assertNull(a.activeForm);assertEquals(original.toJson(),f.db.getAlbum(id).ruleJson);
  }
 }
 @Test public void groupMenuKeepsBooleanMeaningAndConfirmsRemovalOfNonemptyGroups(){
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=quiet(host.get());a.editor.add(new SmartRule.Condition("rating","gte","0"));a.editor.menu().getMenu().performIdentifierAction(12,0);assertEquals(1,a.editor.gs.size());SmartAlbumActivity.GroupEditor group=a.editor.gs.get(0);assertEquals("any",group.value().match);group.add(new SmartRule.Condition("favorite","eq","1"));group.menu().getMenu().performIdentifierAction(2,0);settle();assertTrue(group.value().not);assertTrue(group.mode.getSelectedItem().toString().startsWith("排除"));assertTrue(group.menu().getMenu().findItem(2).isChecked());LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=a.collect().toJson();assertEquals(Collections.singletonList(f.second),q.ids(f.db));group.menu().getMenu().performIdentifierAction(3,0);AlertDialog confirm=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();confirm.getButton(-2).performClick();settle();assertEquals(1,a.editor.gs.size());group.menu().getMenu().performIdentifierAction(3,0);org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();settle();assertTrue(a.editor.gs.isEmpty());SmartAlbumActivity.GroupEditor deepest=a.editor;for(int n=0;n<8;n++){deepest.addGroup(new SmartRule.Group());deepest=deepest.gs.get(0);}assertFalse(deepest.menu().getMenu().findItem(1).isEnabled());
  }
 }
 @Test public void compactLogicRestoresAcrossRecreationWithoutLosingNestedRules(){
  Bundle saved=new Bundle();try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=quiet(host.get());a.name.setText("组合草稿");a.editor.mode.setSelection(1);a.editor.menu().getMenu().performIdentifierAction(2,0);a.editor.menu().getMenu().performIdentifierAction(11,0);a.editor.gs.get(0).add(new SmartRule.Condition("rating","gte","4"));settle();host.saveInstanceState(saved);
  }
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).create(saved).start().resume().visible()){
   SmartAlbumActivity a=quiet(host.get());assertEquals("组合草稿",a.name.getText().toString());assertEquals("any",a.collect().match);assertTrue(a.collect().not);assertEquals("all",a.collect().groups.get(0).match);assertEquals("4",a.collect().groups.get(0).conditions.get(0).value);assertTrue(a.editor.mode.getSelectedItem().toString().contains("任意满足"));assertTrue(a.editor.mode.getSelectedItem().toString().startsWith("排除"));assertEquals(1,f.db.getAlbums().size());
  }
 }
 @Test public void previewAndRuleTextWorkFromTheMenuAndEditingHidesOldFeedback()throws Exception{
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=quiet(host.get());a.editor.add(new SmartRule.Condition("favorite","eq","1"));View anchor=description(a.findViewById(android.R.id.content),"智能相册更多操作");a.pageMenu(anchor).getMenu().performIdentifierAction(1,0);a.worker.submit(()->{}).get(10,TimeUnit.SECONDS);settle();Intent viewer=Shadows.shadowOf(a).getNextStartedActivity();assertNotNull(viewer);assertEquals(GalleryActivity.class.getName(),viewer.getComponent().getClassName());assertTrue(a.preview.getText().toString().contains("1"));assertEquals(View.VISIBLE,a.preview.getVisibility());a.name.setText("新名称");assertEquals(View.GONE,a.preview.getVisibility());a.pageMenu(anchor).getMenu().performIdentifierAction(2,0);settle();AlertDialog raw=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();EditText input=find(raw.getWindow().getDecorView(),EditText.class);input.setCursorVisible(false);input.clearFocus();input.setText("{broken");raw.getButton(-1).performClick();assertTrue(raw.isShowing());assertEquals("favorite",a.collect().conditions.get(0).field);SmartRule replacement=new SmartRule();replacement.conditions.add(new SmartRule.Condition("rating","gte","4"));input.setText(replacement.toJson());raw.getButton(-1).performClick();assertEquals("rating",a.collect().conditions.get(0).field);assertEquals("4",a.collect().conditions.get(0).value);assertEquals(1,f.db.getAlbums().size());
  }
 }
}
