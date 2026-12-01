package com.animeshelf.app;
import android.app.*;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w320dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class RulePageTest {
 MediaBrowseTest f;
 @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
 void settle()throws Exception{TaskUi.worker.submit(()->{}).get(10,TimeUnit.SECONDS);Shadows.shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);}
 <T extends View>T find(View root,Class<T> type){if(type.isInstance(root))return type.cast(root);if(root instanceof ViewGroup)for(int n=0;n<((ViewGroup)root).getChildCount();n++){T result=find(((ViewGroup)root).getChildAt(n),type);if(result!=null)return result;}return null;}
 @Test public void conditionIsAFullPageWithVisibleToolbarActionsAndStagedCancellation(){
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();a.name.setCursorVisible(false);a.name.clearFocus();a.editor.add(new SmartRule.Condition("rating","gte","4"));a.editor.cs.get(0).summary.performClick();RulePage page=a.activeDialog;assertEquals(-1,page.getWindow().getAttributes().width);assertEquals(-1,page.getWindow().getAttributes().height);GalleryInteractionTest.layout(page.root,320,800);assertTrue(page.confirm.isShown());assertTrue(page.close.isShown());assertTrue(page.confirm.getWidth()>=48);assertTrue(page.close.getRight()<=320);assertEquals(a.getColor(R.color.toolbar),page.getWindow().getStatusBarColor());a.activeForm.value.setCursorVisible(false);a.activeForm.value.setText("5");page.close.performClick();assertEquals("4",a.collect().conditions.get(0).value);assertNull(a.activeForm);a.editor.cs.get(0).summary.performClick();a.activeForm.value.setCursorVisible(false);a.activeForm.value.setText("5");a.activeDialog.confirm.performClick();assertEquals("5",a.collect().conditions.get(0).value);
  }
 }
 @Test public void folderPageUsesFullPathsAndManualAddDoesNotCommitUntilBothConfirmations()throws Exception{
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();a.name.setCursorVisible(false);a.name.clearFocus();
   a.openCondition(a.editor,null,new SmartRule.Condition("folder","in",""));
   SmartAlbumActivity.ConditionForm form=a.activeForm;settle();form.choose.performClick();settle();
   RulePage folders=(RulePage)org.robolectric.shadows.ShadowDialog.getLatestDialog();
   assertNotSame(a.activeDialog,folders);assertEquals(-1,folders.getWindow().getAttributes().width);
   EditText path=find(folders.root,EditText.class);path.setCursorVisible(false);path.clearFocus();
   path.setText("/sdcard/Pictures/旅行*");folders.confirm.performClick();
   assertTrue(folders.isShowing());assertTrue(path.getError().toString().contains("嵌套文件夹"));
   path.setText("/sdcard/Pictures/New_%");folders.confirm.performClick();settle();
   assertEquals(java.util.Collections.singleton("primary|Pictures/New_%"),SmartValues.paths(form.value().value));
   assertFalse(SmartValues.folderScope(form.value()).descendants);
   assertTrue(a.draft().conditions.isEmpty());a.activeDialog.confirm.performClick();

   a.editor.add.performClick();form=a.activeForm;
   for(int i=0;i<form.keys.length;i++)if("nestedFolder".equals(form.keys[i]))form.field.setSelection(i);
   settle();assertEquals("选择嵌套文件夹",form.choose.getText().toString());
   form.choose.performClick();settle();
   folders=(RulePage)org.robolectric.shadows.ShadowDialog.getLatestDialog();
   ListView tree=folders.root.findViewById(android.R.id.list);
   int expanded=tree.getAdapter().getCount();assertTrue(expanded>1);
   LinearLayout storage=(LinearLayout)tree.getAdapter().getView(0,null,tree);
   assertNotNull(find(storage,CheckBox.class));
   ImageButton arrow=(ImageButton)storage.getChildAt(0);
   assertEquals(View.VISIBLE,arrow.getVisibility());
   arrow.performClick();assertTrue(tree.getAdapter().getCount()<expanded);
   arrow.performClick();assertEquals(expanded,tree.getAdapter().getCount());
   path=find(folders.root,EditText.class);path.setCursorVisible(false);path.setText("/sdcard/Pictures/旅行*");
   folders.confirm.performClick();settle();
   SmartValues.FolderScope scope=SmartValues.folderScope(form.value());
   assertTrue(scope.descendants);assertEquals(java.util.Collections.singleton("primary|Pictures/旅行*"),scope.patterns);
   assertTrue(form.folderPreview.getText().toString().contains("通配"));
   assertEquals(1,a.draft().conditions.size());a.activeDialog.confirm.performClick();
   assertEquals("folder",a.collect().conditions.get(0).field);
   assertEquals("nestedFolder",a.collect().conditions.get(1).field);
   assertEquals(1,f.db.getAlbums().size());
  }
 }
 @Test public void manualPathsRemainLiteralAndRejectTraversalOrUnsupportedVolumes(){
  assertEquals("primary|Pictures/A_%",SmartValues.folderKey("/sdcard/Pictures/A_%/"));assertEquals("ABCD|Comic",SmartValues.folderKey("/storage/ABCD/Comic"));assertEquals("primary|A/*",SmartValues.folderKey("/sdcard/A/*"));String primary=StoragePaths.root("primary").getAbsolutePath();assertEquals("primary|",SmartValues.folderKey(primary));assertEquals(primary+"/Pictures/A_%",SmartValues.folderLabel("primary|Pictures/A_%"));for(String bad:new String[]{"relative","/storage/../Pictures","/storage/emulated/0/../Other","/storage/ABC?/Photos","/storage/emulated/10/Photos"})try{SmartValues.folderKey(bad);fail(bad);}catch(IllegalArgumentException expected){}
 }
 @Test public void storageRootMeansAllDescendantsOrOnlyActualRootFiles(){
  Models.MediaItem root=new Models.MediaItem();root.name="root.jpg";root.uri="content://rule/root";root.id=f.db.upsertMedia(root);Models.MediaItem named=new Models.MediaItem();named.name="named.jpg";named.uri="content://rule/named";named.relativePath="未分类/";named.id=f.db.upsertMedia(named);SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("folder","in",SmartValues.folders(java.util.Collections.singleton(SmartValues.folderKey("/sdcard")),false)));LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=r.toJson();assertEquals(java.util.Collections.singletonList(root.id),q.ids(f.db));r.conditions.get(0).value=SmartValues.folders(java.util.Collections.singleton("primary|"),true);q.rule=r.toJson();assertEquals(4,q.ids(f.db).size());
 }
}
