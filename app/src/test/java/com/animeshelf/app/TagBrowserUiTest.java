package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.view.*;
import android.widget.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class TagBrowserUiTest {
    Context c;AppDatabase db;
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();c=RuntimeEnvironment.getApplication();db=AppDatabase.get(c);}
    Object field(Object owner,String name)throws Exception{java.lang.reflect.Field f=owner.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(owner);}
    void drain(){for(int i=0;i<4;i++)ActivitySmokeTest.drain();}
    @Test public void groupDropdownHasFullNamesAndNoSearchWhileInlineFilterKeepsGroupVisible()throws Exception{
        String full="这是一个非常长的标签组名称";long group=new TagGroups(db).create(full);
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",2)).setup()){
            MainActivity a=host.get();TagBrowser browser=(TagBrowser)field(a,"tagBrowser");drain();assertSame(a.findViewById(R.id.title).getParent(),browser.groupButton.getParent());assertTrue(browser.groupButton.getText().toString().contains("全部标签"));browser.groupButton.performClick();PopupMenu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();assertEquals(full,menu.getMenu().getItem(2).getTitle());menu.getMenu().performIdentifierAction(2,0);drain();assertEquals(group,browser.group);assertTrue(browser.groupButton.getText().toString().contains("这是一个非常长的"));assertFalse(browser.groupButton.getText().toString().contains("标签组名称"));assertEquals(((TextView)a.findViewById(R.id.title)).getTextSize(),browser.groupButton.getTextSize(),.01f);assertFalse(browser.groupButton.getText().toString().contains("▾"));
            a.findViewById(R.id.btnSearch).performClick();assertSame(browser.groupButton.getParent(),browser.search.getParent());assertEquals(View.VISIBLE,browser.groupButton.getVisibility());assertEquals(View.VISIBLE,browser.search.getVisibility());browser.search.setText("没有匹配");drain();assertEquals(0,browser.adapter.getCount());assertFalse(a.isFinishing());assertEquals(group,browser.group);a.onBackPressed();assertFalse(browser.searchVisible());assertEquals("",browser.search.getText().toString());a.showSection(0);assertNull(browser.groupButton.getParent());assertEquals(View.VISIBLE,a.findViewById(R.id.title).getVisibility());
        }
    }
    @Test public void rootMenuMovesBothCreationActionsIntoManagement()throws Exception{
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",2)).setup()){
            MainActivity a=host.get();TagBrowser browser=(TagBrowser)field(a,"tagBrowser");PopupMenu menu=browser.more();String[] labels={"标签管理","标签组管理","待确认标签","隐藏无标签入口","多选标签"};assertEquals(5,menu.getMenu().size());for(int i=0;i<5;i++)assertEquals(labels[i],menu.getMenu().getItem(i).getTitle());menu.getMenu().performIdentifierAction(0,0);Intent launched=Shadows.shadowOf(a).getNextStartedActivity();assertEquals(TagManagementActivity.class.getName(),launched.getComponent().getClassName());assertFalse(launched.getBooleanExtra("groups",true));menu.dismiss();
        }
    }
    @Test public void managementRowsDimUnusedNamesButKeepTheirEditButtonsEnabled()throws Exception{
        long used=db.createTag("使用中");db.createTag("空标签");Models.MediaItem m=new Models.MediaItem();m.name="image.jpg";m.uri="content://manage/1";db.addTagToMedia(db.upsertMedia(m),used,"MANUAL",1);
        try(ActivityController<TagManagementActivity> host=Robolectric.buildActivity(TagManagementActivity.class).setup()){
            TagManagementActivity a=host.get();drain();assertEquals(2,a.adapter.getCount());View recycled=null;for(int i=0;i<2;i++){recycled=a.adapter.getView(i,recycled,a.list);TagManagementActivity.Holder row=(TagManagementActivity.Holder)recycled.getTag();assertEquals(a.rows.get(i).name,row.name.getText().toString());assertEquals(a.rows.get(i).count>0?1f:.55f,row.name.getAlpha(),.001f);assertTrue(row.edit.isEnabled());assertTrue(row.delete.isEnabled());}
        }
    }
    <T extends View>T findType(View view,Class<T> type){if(type.isInstance(view))return type.cast(view);if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){T found=findType(((ViewGroup)view).getChildAt(i),type);if(found!=null)return found;}return null;}
    void clickGroupChip(AlertDialog dialog,long id){ListView list=findType(dialog.getWindow().getDecorView(),ListView.class);assertNotNull(list);TagChipAdapter adapter=(TagChipAdapter)list.getAdapter();for(int row=0;row<adapter.getCount();row++)for(int col=0;col<adapter.getItem(row).chips.size();col++)if(adapter.getItem(row).chips.get(col).id==id){View view=adapter.getView(row,null,list);((TagChipAdapter.Holder)view.getTag()).chips.get(col).performClick();return;}fail("Missing member chip");}
    AlertDialog groupDialog(){drain();AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertTrue(dialog.isShowing());assertEquals("编辑此组",Shadows.shadowOf(dialog).getTitle());assertNotNull(findType(dialog.getWindow().getDecorView(),SeekBar.class));return dialog;}
    @Test public void groupPencilDirectlyEditsDefinitionAndOnlyCrossDeletesGroup()throws Exception{
        TagGroups groups=new TagGroups(db);long shared=db.createTag("共享"),kept=db.createTag("保留"),added=db.createTag("新增"),group=groups.saveDefinition(0,"作品",java.util.Arrays.asList(shared,kept),2,3),other=groups.create("其他");groups.add(other,shared);Models.MediaItem image=new Models.MediaItem();image.name="image.jpg";image.uri="content://manage-group/1";long media=db.upsertMedia(image);db.addTagToMedia(media,shared,"MANUAL",1);db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='SAVED' WHERE media_id=?",new Object[]{media});
        try(ActivityController<TagManagementActivity> host=Robolectric.buildActivity(TagManagementActivity.class,new Intent(c,TagManagementActivity.class).putExtra("groups",true)).setup()){
            TagManagementActivity a=host.get();drain();int index=0;while(a.rows.get(index).id!=group)index++;View row=a.adapter.getView(index,null,a.list);TagManagementActivity.Holder holder=(TagManagementActivity.Holder)row.getTag();assertEquals("编辑标签组：作品",holder.edit.getContentDescription());holder.edit.performClick();AlertDialog dialog=groupDialog();assertNull(org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu());EditText name=findType(dialog.getWindow().getDecorView(),EditText.class);assertEquals("作品",name.getText().toString());name.setText("取消的名称");clickGroupChip(dialog,shared);clickGroupChip(dialog,added);dialog.getButton(-2).performClick();assertEquals("作品",groups.get(group).name);assertEquals(2,groups.get(group).count);assertFalse(groups.forTag(added).contains(group));
            holder.edit.performClick();dialog=groupDialog();findType(dialog.getWindow().getDecorView(),EditText.class).setText("新作品");clickGroupChip(dialog,shared);clickGroupChip(dialog,added);dialog.getButton(-1).performClick();drain();assertFalse(dialog.isShowing());assertEquals("新作品",groups.get(group).name);assertEquals(2,groups.get(group).count);assertEquals(2,groups.get(group).recentCount);assertEquals(3,groups.get(group).frequentCount);assertEquals(java.util.Collections.singleton(other),groups.forTag(shared));assertEquals(java.util.Collections.singleton(group),groups.forTag(kept));assertEquals(java.util.Collections.singleton(group),groups.forTag(added));assertEquals(shared,db.getTagsForMedia(media).get(0).id);assertEquals("SAVED",db.getReadableDatabase().compileStatement("SELECT status FROM sidecar_jobs WHERE media_id="+media).simpleQueryForString());
            index=0;while(a.rows.get(index).id!=group)index++;row=a.adapter.getView(index,row,a.list);holder=(TagManagementActivity.Holder)row.getTag();assertEquals("新作品",holder.name.getText().toString());row.performClick();groupDialog().getButton(-2).performClick();holder.delete.performClick();dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertNotNull(ActivitySmokeTest.text(dialog.getWindow().getDecorView(),"删除标签组"));dialog.getButton(-2).performClick();assertNotNull(groups.get(group));holder.delete.performClick();org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();drain();assertNull(groups.get(group));assertNotNull(groups.get(other));assertNotNull(db.getTag(kept));assertEquals(shared,db.getTagsForMedia(media).get(0).id);
        }
    }
    @Test public void selectingTagsUsesOnlyItsOwnMenuAndDeleteStillRequiresConfirmation()throws Exception{
        long a=db.createTag("甲"),b=db.createTag("乙");
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",2)).setup()){
            MainActivity main=host.get();TagBrowser browser=(TagBrowser)field(main,"tagBrowser");drain();browser.adapter.selecting=true;browser.toggle(a);
            for(int id:new int[]{R.id.btnSearch,R.id.btnSort,R.id.btnView,R.id.topBadge})assertEquals(View.GONE,main.findViewById(id).getVisibility());assertEquals(View.VISIBLE,main.findViewById(R.id.btnTagSelectionMenu).getVisibility());assertEquals(View.GONE,browser.groupButton.getVisibility());
            main.findViewById(R.id.btnTagSelectionMenu).performClick();PopupMenu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();String[] names={"全选标签","加入组","移出组","删除标签","更多","缩略图"};assertEquals(6,menu.getMenu().size());for(int i=0;i<6;i++)assertEquals(names[i],menu.getMenu().getItem(i).getTitle());menu.getMenu().performIdentifierAction(0,0);assertEquals(2,browser.adapter.selected.size());
            menu=browser.selectedMenu();assertFalse(menu.getMenu().getItem(5).isEnabled());menu.getMenu().performIdentifierAction(3,0);AlertDialog confirm=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertNotNull(ActivitySmokeTest.text(confirm.getWindow().getDecorView(),"删除 2 个标签"));assertNotNull(db.getTag(a));assertNotNull(db.getTag(b));confirm.getButton(-2).performClick();assertNotNull(db.getTag(a));main.onBackPressed();
            for(int id:new int[]{R.id.btnSearch,R.id.btnSort,R.id.btnView,R.id.topBadge})assertEquals(View.VISIBLE,main.findViewById(id).getVisibility());assertEquals(View.GONE,main.findViewById(R.id.btnTagSelectionMenu).getVisibility());
        }
    }
    @Test public void narrowHeaderNeverPlacesSearchOverSelectedGroup()throws Exception{
        RuntimeEnvironment.setQualifiers("w320dp-h800dp-mdpi");
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",2)).setup()){
            MainActivity a=host.get();TagBrowser browser=(TagBrowser)field(a,"tagBrowser");a.findViewById(R.id.btnSearch).performClick();ViewGroup toolbar=(ViewGroup)browser.groupButton.getParent();toolbar.measure(View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(56,View.MeasureSpec.EXACTLY));toolbar.layout(0,0,320,56);assertTrue(browser.search.getWidth()>=40);assertTrue(browser.groupButton.getRight()<=browser.search.getLeft());assertTrue(browser.search.getRight()<=a.findViewById(R.id.btnSearch).getLeft());
        }
    }
}
