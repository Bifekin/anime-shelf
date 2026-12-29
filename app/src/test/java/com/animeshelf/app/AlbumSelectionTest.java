package com.animeshelf.app;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.grid.MediaRecyclerAdapter;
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
 void chooseDelete(AlbumSelection selection,String action)throws Exception{
    selection.delete.performClick();
    PopupWindow popup=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
    assertNotNull(ActivitySmokeTest.text(popup.getContentView(),"非递归删除"));
    assertNotNull(ActivitySmokeTest.text(popup.getContentView(),"递归删除"));
    ActivitySmokeTest.text(popup.getContentView(),action).performClick();
    TagDraftTest.drain();
 }
 EditText input(View v){if(v instanceof EditText)return (EditText)v;if(v instanceof ViewGroup)for(int n=0;n<((ViewGroup)v).getChildCount();n++){EditText found=input(((ViewGroup)v).getChildAt(n));if(found!=null)return found;}return null;}
 @Test public void longPressUsesContextToolbarAndCompactMenuAndBackRestoresBrowsing()throws Exception{
  try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",1)).setup()){
   MainActivity a=h.get();settle(a);AlbumBrowser b=browser(a);AlbumAdapter.Holder vh=b.adapter.onCreateViewHolder(b.grid,b.adapter.getItemViewType(0));b.adapter.onBindViewHolder(vh,0);vh.itemView.performLongClick();AlbumSelection s=b.selection;assertTrue(s.active());assertEquals("1 / 2 ▾",s.count.getText().toString());assertEquals(View.GONE,s.original.getVisibility());b.adapter.onBindViewHolder(vh,0,Collections.singletonList(AlbumAdapter.PAYLOAD_SELECTION));assertTrue(vh.card.isActivated());assertNotNull(vh.card.getForeground());assertEquals(5,s.bar.getChildCount());
   PopupMenu menu=s.menu();
   assertEquals("置顶",menu.getMenu().getItem(0).getTitle());
   assertEquals("添加到书签",menu.getMenu().getItem(1).getTitle());
   assertEquals("恢复默认缩略图",menu.getMenu().getItem(2).getTitle());
   assertEquals("重命名相册",menu.getMenu().getItem(3).getTitle());
   assertEquals("移动相册",menu.getMenu().getItem(4).getTitle());
   assertEquals(menu.getMenu().findItem(1).getGroupId(),menu.getMenu().findItem(3).getGroupId());
   assertNotEquals(menu.getMenu().findItem(1).getGroupId(),menu.getMenu().findItem(10).getGroupId());
   menu.dismiss();s.toggle(b.adapter.getItem(1));
   menu=s.menu();assertEquals(5,menu.getMenu().size());assertNull(menu.getMenu().findItem(14));assertNull(menu.getMenu().findItem(12));assertNull(menu.getMenu().findItem(13));assertFalse(menu.getMenu().findItem(10).isEnabled());assertFalse(menu.getMenu().findItem(11).isEnabled());menu.dismiss();s.count.performClick();assertTrue(s.selected.isEmpty());assertFalse(s.active());assertEquals(View.VISIBLE,s.original.getVisibility());b.adapter.onBindViewHolder(vh,0,Collections.singletonList(AlbumAdapter.PAYLOAD_SELECTION));assertNull(vh.card.getForeground());
  }
 }
 @Test public void managementRenamesBothAlbumTypesAndMoveUsesTheAlbumPicker()throws Exception{
  try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",1)).setup()){
   MainActivity a=h.get();settle(a);AlbumSelection s=browser(a).selection;
   for(long id:new long[]{f.album,smart}){
    s.toggle(f.db.getAlbum(id));
    PopupMenu popup=s.menu();Menu menu=popup.getMenu();
    int base=3;
    int offset=base+(id==smart?1:0);
    if(id==smart){
     assertEquals("编辑规则",menu.getItem(base).getTitle());
     assertTrue(menu.performIdentifierAction(14,0));
     Intent editor=Shadows.shadowOf(a).getNextStartedActivity();
     assertEquals(SmartAlbumActivity.class.getName(),editor.getComponent().getClassName());
     assertEquals(smart,editor.getLongExtra("albumId",0));
    }else assertNull(menu.findItem(14));
    assertEquals("重命名相册",menu.getItem(offset).getTitle());
    assertEquals("移动相册",menu.getItem(offset+1).getTitle());
    assertEquals(id==smart?"固定为普通相册":"合并到其他普通相册",menu.getItem(offset+2).getTitle());
    assertFalse(menu.getItem(offset).hasSubMenu());
    assertTrue(menu.performIdentifierAction(10,0));
    AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
    EditText name=input(dialog.getWindow().getDecorView());assertNotNull(name);name.setCursorVisible(false);
    name.setText("重新命名 "+id);dialog.getButton(-1).performClick();settle(a);
    assertEquals("重新命名 "+id,f.db.getAlbum(id).name);
    assertEquals("相册已重命名",org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
    popup.dismiss();
    if(id==smart){
     popup=s.menu();assertEquals("固定为普通相册",popup.getMenu().findItem(12).getTitle());
     assertTrue(popup.getMenu().performIdentifierAction(11,0));
     Intent target=Shadows.shadowOf(a).getNextStartedActivity();
     assertEquals(AlbumDestinationActivity.class.getName(),target.getComponent().getClassName());
     assertEquals(smart,target.getLongExtra("source",0));
     popup.dismiss();
    }
    s.cancel();
   }
   assertEquals(2,f.db.getAlbum(f.album).count);
  }
 }
 @Test public void nestedSmartAlbumCanBeFrozenWithOnlyOneDialog()throws Exception{
  SmartRule restricted=new SmartRule();restricted.parentOnly=true;
  restricted.conditions.add(new SmartRule.Condition("favorite","eq","1"));
  long child=f.db.createAlbum("智能子相册",f.album,true,restricted.toJson());
  Intent parent=new Intent(f.c,GalleryActivity.class).putExtra("mode","album").putExtra("id",f.album).putExtra("title","Album");
  try(ActivityController<GalleryActivity> h=Robolectric.buildActivity(GalleryActivity.class,parent).setup()){
   GalleryActivity a=h.get();ActivitySmokeTest.drain();f.drain((PagedGrid)f.field(a,"pager"));
   a.selectAlbum(f.db.getAlbum(child));
   PopupMenu popup=a.albumSelection.menu();
   assertTrue(popup.getMenu().performIdentifierAction(12,0));popup.dismiss();
   AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
   assertNotNull(ActivitySmokeTest.text(dialog.getWindow().getDecorView(),"将当前结果创建为同一级的普通相册，原智能相册保留。"));
   EditText name=input(dialog.getWindow().getDecorView());name.setCursorVisible(false);name.setText("固定收录");
   dialog.getButton(-1).performClick();SettingsLayoutTest.settle();
   assertFalse(dialog.isShowing());
   assertSame(dialog,org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog());
   assertEquals("成功固定为普通相册",org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
   Models.Album fixed=f.db.getChildAlbums(f.album).stream().filter(row->row.name.equals("固定收录")).findFirst().get();
   assertFalse(fixed.smart);assertTrue(f.db.getAlbum(child).smart);
   assertEquals(AlbumSelection.query(f.db.getAlbum(child)).ids(f.db),AlbumSelection.query(fixed).ids(f.db));
  }
 }
 @Test public void selectionSurvivesRecreationAndManualLastDeselectExits()throws Exception{
  Bundle state=new Bundle();try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",1)).setup()){MainActivity a=h.get();settle(a);browser(a).selection.toggle(f.db.getAlbum(smart));h.saveInstanceState(state);}
  try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class).create(state).start().resume().visible()){MainActivity a=h.get();settle(a);AlbumSelection s=browser(a).selection;assertTrue(s.active());assertTrue(s.selected.contains(smart));s.toggle(f.db.getAlbum(smart));assertFalse(s.active());assertFalse(a.isFinishing());}
 }
 @Test public void nestedAlbumsUseTheSameSelectionToolbarAndKeepPhotoIndices()throws Exception{
  long child=f.db.createAlbum("子相册",f.album,false,null);try(ActivityController<GalleryActivity> h=Robolectric.buildActivity(GalleryActivity.class,new Intent(f.c,GalleryActivity.class).putExtra("mode","album").putExtra("id",f.album).putExtra("title","相册")).setup()){
   GalleryActivity a=h.get();ActivitySmokeTest.drain();PagedGrid pager=(PagedGrid)f.field(a,"pager");f.drain(pager);MediaRecyclerAdapter ra=pager.grid.recyclerAdapter();RecyclerView.ViewHolder vh=ra.onCreateViewHolder(pager.grid,MediaRecyclerAdapter.TYPE_PREFIX);ra.onBindViewHolder(vh,1);LinearLayout row=(LinearLayout)((ViewGroup)vh.itemView).getChildAt(0);pager.selectAll();f.drain(pager);assertTrue(pager.adapter.isSelectionMode());row.getChildAt(0).performLongClick();assertTrue(a.albumSelection.active());assertTrue(a.albumSelection.selected.contains(child));assertEquals(2,pager.total);assertFalse(pager.adapter.isSelectionMode());a.onBackPressed();assertFalse(a.albumSelection.active());
  }
 }
 @Test public void ruleEditorHasSeparatedRowsAndOnlyTwelveNewRuleCategories(){
  try(ActivityController<SmartAlbumActivity> h=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=h.get();
   View title=ActivitySmokeTest.text(a.getWindow().getDecorView(),"智能相册");
   assertNotNull(title);
   LinearLayout toolbar=(LinearLayout)title.getParent();
   assertEquals("保存智能相册",toolbar.getChildAt(toolbar.getChildCount()-2).getContentDescription());
   assertEquals("智能相册更多操作",toolbar.getChildAt(toolbar.getChildCount()-1).getContentDescription());
   a.name.setCursorVisible(false);a.editor.add(new SmartRule.Condition("rating","gte","4"));var condition=a.editor.cs.get(0).root;
   assertTrue(condition.isClickable());
   assertTrue(condition.getBackground() instanceof android.graphics.drawable.RippleDrawable);
   assertTrue(((android.graphics.drawable.RippleDrawable)condition.getBackground()).getDrawable(0) instanceof android.graphics.drawable.GradientDrawable);
   assertTrue(a.editor.root.indexOfChild(a.editor.children)>a.editor.root.indexOfChild(a.editor.root.findViewWithTag("smartGroupActions")));SmartAlbumActivity.ConditionForm form=a.new ConditionForm(new SmartRule.Condition("folder","in",""));assertEquals(25,form.field.getCount());assertEquals(a.getString(R.string.origin_label),form.field.getItemAtPosition(17));assertEquals("文件夹",form.field.getItemAtPosition(0));assertEquals("嵌套文件夹",form.field.getItemAtPosition(1));assertEquals("来源相册",form.field.getItemAtPosition(2));assertEquals("图库范围",form.field.getItemAtPosition(3));assertEquals("包括",form.op.getItemAtPosition(0));assertEquals("选择文件夹",form.choose.getText().toString());SmartAlbumActivity.ConditionForm legacy=a.new ConditionForm(new SmartRule.Condition("cameraModel","eq","旧型号"));assertEquals("cameraModel",legacy.value().field);assertEquals("旧型号",legacy.value().value);
  }
 }
 @Test public void selectionActionsChangeOnlyAlbumDataAndDeleteRequiresConfirmation()throws Exception{
  try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",1)).setup()){
   MainActivity a=h.get();settle(a);AlbumSelection s=browser(a).selection;Models.MediaItem before=f.db.getMedia(f.first);long revision=f.db.getReadableDatabase().compileStatement("SELECT SUM(revision) FROM sidecar_jobs").simpleQueryForLong();s.toggle(f.db.getAlbum(f.album));s.menu().getMenu().performIdentifierAction(1,0);settle(a);try(android.database.Cursor row=f.db.getReadableDatabase().rawQuery("SELECT spec FROM bookmarks",null)){assertTrue(row.moveToFirst());LibraryQuery q=LibraryQuery.parse(row.getString(0));assertEquals(f.album,q.id);assertEquals("album",q.mode);}s.menu().getMenu().performIdentifierAction(2,0);settle(a);assertEquals(0,f.db.getAlbum(f.album).coverMediaId);s.menu().getMenu().performIdentifierAction(3,0);settle(a);assertTrue(f.db.getAlbum(f.album).sortOrder<0);PopupMenu menu=s.menu();assertEquals("取消置顶",menu.getMenu().findItem(3).getTitle());menu.dismiss();chooseDelete(s,"非递归删除");AlertDialog confirm=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertNotNull(f.db.getAlbum(f.album));confirm.getButton(-2).performClick();assertNotNull(f.db.getAlbum(f.album));chooseDelete(s,"非递归删除");org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();settle(a);assertNull(f.db.getAlbum(f.album));assertNotNull(f.db.getMedia(f.first));assertEquals(before.dateModified,f.db.getMedia(f.first).dateModified);assertEquals(revision,f.db.getReadableDatabase().compileStatement("SELECT SUM(revision) FROM sidecar_jobs").simpleQueryForLong());assertEquals(1,f.db.getTagsForMedia(f.first).size());assertFalse(s.active());
  }
 }
}
