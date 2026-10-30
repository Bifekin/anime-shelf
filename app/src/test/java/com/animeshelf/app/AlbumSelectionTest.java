package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w320dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class AlbumSelectionTest {
 MediaBrowseTest f;long smart;
 @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();SmartRule rule=new SmartRule();rule.conditions.add(new SmartRule.Condition("rating","gte","4"));smart=f.db.createAlbum("智能",null,true,rule.toJson());}
 AlbumBrowser browser(MainActivity a)throws Exception{return new AlbumBrowserUiTest().browser(a);}
 void settle(MainActivity a)throws Exception{new AlbumBrowserUiTest().settle(a);}
 EditText input(View v){if(v instanceof EditText)return (EditText)v;if(v instanceof ViewGroup)for(int n=0;n<((ViewGroup)v).getChildCount();n++){EditText found=input(((ViewGroup)v).getChildAt(n));if(found!=null)return found;}return null;}
 @Test public void longPressUsesContextToolbarAndCompactMenuAndBackRestoresBrowsing()throws Exception{
  try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",1)).setup()){
   MainActivity a=h.get();settle(a);AlbumBrowser b=browser(a);View card=b.adapter.getView(0,null,b.grid);b.grid.getOnItemLongClickListener().onItemLongClick(b.grid,card,0,b.adapter.getItemId(0));AlbumSelection s=b.selection;assertTrue(s.active());assertEquals("1/2",s.count.getText().toString());assertEquals(View.GONE,s.original.getVisibility());View selected=b.adapter.getView(0,card,b.grid);assertTrue(selected.isActivated());assertNotNull(selected.getForeground());assertEquals(6,s.bar.getChildCount());PopupMenu menu=s.menu();assertEquals(3,menu.getMenu().size());assertEquals("添加到书签",menu.getMenu().getItem(0).getTitle());assertEquals("还原缩略图",menu.getMenu().getItem(1).getTitle());assertEquals("置顶",menu.getMenu().getItem(2).getTitle());menu.dismiss();s.toggle(b.adapter.getItem(1));assertFalse(s.edit.isEnabled());s.count.performClick();assertTrue(s.active());assertEquals("0/2",s.count.getText().toString());assertFalse(s.delete.isEnabled());s.count.performClick();assertEquals(2,s.selected.size());a.onBackPressed();assertFalse(s.active());assertEquals(View.VISIBLE,s.original.getVisibility());assertNull(b.adapter.getView(0,selected,b.grid).getForeground());
  }
 }
 @Test public void editingOrdinaryOnlyRenamesWhileSmartOpensItsRulePage()throws Exception{
  try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",1)).setup()){
   MainActivity a=h.get();settle(a);AlbumSelection s=browser(a).selection;s.toggle(f.db.getAlbum(f.album));s.edit.performClick();AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();EditText name=input(dialog.getWindow().getDecorView());assertNotNull(name);name.setCursorVisible(false);name.setText("重新命名");dialog.getButton(-1).performClick();settle(a);assertEquals("重新命名",f.db.getAlbum(f.album).name);assertEquals(2,f.db.getAlbum(f.album).count);s.cancel();s.toggle(f.db.getAlbum(smart));s.edit.performClick();Intent target=Shadows.shadowOf(a).getNextStartedActivity();assertEquals(SmartAlbumActivity.class.getName(),target.getComponent().getClassName());assertEquals(smart,target.getLongExtra("albumId",0));
  }
 }
 @Test public void selectionSurvivesRecreationAndManualLastDeselectExits()throws Exception{
  Bundle state=new Bundle();try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",1)).setup()){MainActivity a=h.get();settle(a);browser(a).selection.toggle(f.db.getAlbum(smart));h.saveInstanceState(state);}
  try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class).create(state).start().resume().visible()){MainActivity a=h.get();settle(a);AlbumSelection s=browser(a).selection;assertTrue(s.active());assertTrue(s.selected.contains(smart));s.toggle(f.db.getAlbum(smart));assertFalse(s.active());assertFalse(a.isFinishing());}
 }
 @Test public void nestedAlbumsUseTheSameSelectionToolbarAndKeepPhotoIndices()throws Exception{
  long child=f.db.createAlbum("子相册",f.album,false,null);try(ActivityController<GalleryActivity> h=Robolectric.buildActivity(GalleryActivity.class,new Intent(f.c,GalleryActivity.class).putExtra("mode","album").putExtra("id",f.album).putExtra("title","相册")).setup()){
   GalleryActivity a=h.get();ActivitySmokeTest.drain();PagedGrid pager=(PagedGrid)f.field(a,"pager");f.drain(pager);LinearLayout row=(LinearLayout)pager.grid.getAdapter().getView(1,null,pager.grid);pager.selectAll();f.drain(pager);assertTrue(pager.adapter.isSelectionMode());row.getChildAt(0).performLongClick();assertTrue(a.albumSelection.active());assertTrue(a.albumSelection.selected.contains(child));assertEquals(2,pager.total);assertFalse(pager.adapter.isSelectionMode());a.onBackPressed();assertFalse(a.albumSelection.active());
  }
 }
 @Test public void ruleEditorHasSeparatedRowsAndOnlyTwelveNewRuleCategories(){
  try(ActivityController<SmartAlbumActivity> h=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=h.get();a.name.setCursorVisible(false);a.editor.add(new SmartRule.Condition("rating","gte","4"));assertTrue(a.editor.cs.get(0).root.getBackground() instanceof SmartAlbumActivity.RuleDivider);assertTrue(a.editor.root.indexOfChild(a.editor.children)>a.editor.root.indexOfChild(a.editor.root.findViewWithTag("smartGroupActions")));SmartAlbumActivity.ConditionForm form=a.new ConditionForm(new SmartRule.Condition("folder","in",""));assertEquals(12,form.field.getCount());assertEquals("文件夹",form.field.getItemAtPosition(0));assertEquals("最后修改日期",form.field.getItemAtPosition(11));assertEquals("包括",form.op.getItemAtPosition(0));assertEquals("选择文件夹",form.choose.getText().toString());SmartAlbumActivity.ConditionForm legacy=a.new ConditionForm(new SmartRule.Condition("cameraModel","eq","旧型号"));assertEquals("cameraModel",legacy.value().field);assertEquals("旧型号",legacy.value().value);
  }
 }
 @Test public void selectionActionsChangeOnlyAlbumDataAndDeleteRequiresConfirmation()throws Exception{
  try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",1)).setup()){
   MainActivity a=h.get();settle(a);AlbumSelection s=browser(a).selection;Models.MediaItem before=f.db.getMedia(f.first);long revision=f.db.getReadableDatabase().compileStatement("SELECT SUM(revision) FROM sidecar_jobs").simpleQueryForLong();s.toggle(f.db.getAlbum(f.album));s.menu().getMenu().performIdentifierAction(1,0);settle(a);try(android.database.Cursor row=f.db.getReadableDatabase().rawQuery("SELECT spec FROM bookmarks",null)){assertTrue(row.moveToFirst());LibraryQuery q=LibraryQuery.parse(row.getString(0));assertEquals(f.album,q.id);assertEquals("album",q.mode);}s.menu().getMenu().performIdentifierAction(2,0);settle(a);assertEquals(0,f.db.getAlbum(f.album).coverMediaId);s.menu().getMenu().performIdentifierAction(3,0);settle(a);assertTrue(f.db.getAlbum(f.album).sortOrder<0);PopupMenu menu=s.menu();assertEquals("取消置顶",menu.getMenu().getItem(2).getTitle());menu.dismiss();s.delete.performClick();AlertDialog confirm=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertNotNull(f.db.getAlbum(f.album));confirm.getButton(-2).performClick();assertNotNull(f.db.getAlbum(f.album));s.delete.performClick();org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();settle(a);assertNull(f.db.getAlbum(f.album));assertNotNull(f.db.getMedia(f.first));assertEquals(before.dateModified,f.db.getMedia(f.first).dateModified);assertEquals(revision,f.db.getReadableDatabase().compileStatement("SELECT SUM(revision) FROM sidecar_jobs").simpleQueryForLong());assertEquals(1,f.db.getTagsForMedia(f.first).size());assertFalse(s.active());
  }
 }
}
