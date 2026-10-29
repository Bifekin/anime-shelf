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
    @Test public void groupPencilOpensMemberOperationsAndCreationIsInsideManagement()throws Exception{
        long group=new TagGroups(db).create("作品");
        try(ActivityController<TagManagementActivity> host=Robolectric.buildActivity(TagManagementActivity.class,new Intent(c,TagManagementActivity.class).putExtra("groups",true)).setup()){
            TagManagementActivity a=host.get();drain();assertEquals(1,a.rows.size());View row=a.adapter.getView(0,null,a.list);TagManagementActivity.Holder holder=(TagManagementActivity.Holder)row.getTag();assertEquals("编辑标签组：作品",holder.edit.getContentDescription());holder.edit.performClick();PopupMenu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();assertEquals(8,menu.getMenu().size());assertEquals("添加标签到组",menu.getMenu().getItem(0).getTitle());assertEquals("从组中移除标签",menu.getMenu().getItem(1).getTitle());assertEquals("移动标签到其他组",menu.getMenu().getItem(2).getTitle());menu.dismiss();assertEquals(group,a.rows.get(0).id);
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
