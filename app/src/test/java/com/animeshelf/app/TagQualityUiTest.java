package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ListView;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadows.ShadowAlertDialog;

import java.io.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-mdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class TagQualityUiTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private long blue,alternative;

    @Before public void open() throws Exception {
        f.setup();
        blue=f.db.createTag("blue_hair");
        alternative=f.db.createTag("Blue Hair");
        f.db.createTag("cloud  shadow");
        f.db.createTag("saber_(fate)");
        f.db.createTag("saber_(other)");
        var group=new TagGroups(f.db);
        group.add(group.create("发色"),blue);
        f.db.addTagAlias(blue,"蓝发");
        f.db.addTagAlias(alternative,"蓝 发");
    }

    @After public void close() { f.close(); }

    private static void await(BooleanSupplier test) throws Exception {
        for (int i=0;i<400;i++) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            if (test.getAsBoolean()) return;
            Thread.sleep(12);
        }
        fail("Timed out waiting for the visible quality screen");
    }

    private static View root(TagQualityActivity a) {
        return ((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0);
    }
    private static AlertDialog dialog() { return ShadowAlertDialog.getLatestAlertDialog(); }
    private static View panel() { return dialog().getWindow().getDecorView(); }

    private static void click(View v,String text) {
        var button=SettingsLayoutTest.text(v,text);
        assertNotNull(text,button);
        assertTrue(text,button.isEnabled() && button.performClick());
    }

    private static <T> T find(View view,Class<T> type) {
        if (type.isInstance(view)) return type.cast(view);
        if (view instanceof ViewGroup group) for (int i=0;i<group.getChildCount();i++) {
            T result=find(group.getChildAt(i),type);
            if (result!=null) return result;
        }
        return null;
    }

    private static void draw(View view,String name,int width,int height) throws Exception {
        int mode=view.getRootView()==view?View.MeasureSpec.AT_MOST:View.MeasureSpec.EXACTLY;
        view.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,mode));
        height=view.getMeasuredHeight();
        view.layout(0,0,width,height);
        var bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
        var dir=new File("build/reports/tag-quality");
        assertTrue(dir.isDirectory()||dir.mkdirs());
        try(var stream=new FileOutputStream(new File(dir,name+".png"))) {
            view.draw(new Canvas(bitmap));
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,stream));
        } finally { bitmap.recycle(); }
    }

    private static void start(TagQualityActivity a) throws Exception {
        await(()->SettingsLayoutTest.text(root(a),"开始检查")!=null);
        assertNull(a.session().report);
        click(root(a),"开始检查");
        await(()->!a.session().scanning);
        assertNotNull(a.session().notice,a.session().report);
    }

    private static void select(ListView list,int n) {
        assertTrue(list.performItemClick(list.getChildAt(n),n,list.getAdapter().getItemId(n)));
    }

    @Test public void inspectCompareAndSkipWithoutAnyBusinessMutation() throws Exception {
        f.context.getSharedPreferences("display",0).edit().putString("theme","light").commit();
        try (var host=Robolectric.buildActivity(TagQualityActivity.class).setup()) {
            var a=host.get();
            var s=a.session();
            var root=root(a);
            await(()->!s.checking);
            draw(root,"home",360,800);
            int before=f.scalar("SELECT total_changes()");
            start(a);
            draw(root,"findings",360,800);
            click(root,"筛选");
            draw(panel(),"filter",350,560);
            click(panel(),"名称近似");
            await(()->s.filter==TagQualityScan.Type.NEAR);
            assertEquals(1,s.items.size());
            ListView list=a.findViewById(android.R.id.list);
            select(list,1);
            assertTrue(s.selected.isEmpty());
            select(list,1);
            select(list,2);
            await(()->SettingsLayoutTest.text(root,"共同可见媒体 0 项")!=null
                    || contains(root,"共同可见媒体 0 项"));
            draw(root,"compare",360,800);
            assertNull(SettingsLayoutTest.text(root,"改名"));
            click(root,"本次跳过");
            await(()->s.focus==null && s.items.isEmpty());
            click(root,"恢复跳过 1");
            await(()->!s.items.isEmpty());
            assertEquals(before,f.scalar("SELECT total_changes()"));
        }
    }

    private static boolean contains(View view,String text) {
        if (view instanceof android.widget.TextView label && label.getText().toString().contains(text)) return true;
        if (view instanceof ViewGroup g) for (int i=0;i<g.getChildCount();i++)
            if (contains(g.getChildAt(i),text)) return true;
        return false;
    }

    @Test public void renameRequiresFreshApprovalAndRechecksWithoutWritingToDisk() throws Exception {
        try (var host=Robolectric.buildActivity(TagQualityActivity.class).setup()) {
            var a=host.get();
            var s=a.session();
            start(a);
            ListView list=a.findViewById(android.R.id.list);
            select(list,1);
            select(list,1);
            assertTrue(s.selected.contains(blue));
            click(root(a),"改名");
            find(panel(),EditText.class).setText("蒼髪");
            click(panel(),"预览影响");
            await(()->dialog().isShowing() && SettingsLayoutTest.text(panel(),"确认修改")!=null);
            draw(panel(),"rename",350,620);
            assertEquals("blue_hair",f.db.getTag(blue).name);
            var old=SettingsLayoutTest.text(panel(),"确认修改");
            host.pause().stop();
            assertFalse(dialog().isShowing());
            old.performClick();
            host.restart().start().resume();
            await(()->!s.checking);
            assertEquals("blue_hair",f.db.getTag(blue).name);
            click(root(a),"改名");
            find(panel(),EditText.class).setText("蒼髪");
            click(panel(),"预览影响");
            await(()->dialog().isShowing() && SettingsLayoutTest.text(panel(),"确认修改")!=null);
            var confirm=SettingsLayoutTest.text(panel(),"确认修改");
            confirm.performClick();
            confirm.performClick();
            await(()->!s.saving);
            assertEquals(s.notice,"蒼髪",f.db.getTag(blue).name);
            assertNotNull(s.notice,s.report);
            assertTrue(s.report.items(TagQualityScan.Type.NEAR).isEmpty());
            assertFalse(s.report.items(TagQualityScan.Type.ALIAS).isEmpty());
            assertTrue(f.db.getTagAliases(blue).contains("blue_hair"));
            assertEquals(0,f.scalar("SELECT COUNT(*) FROM sidecar_jobs"));
        }
    }

    @Test public void selectedScopeDoesNotExpandAndBatchJoinRetainsFirstGroup() throws Exception {
        Intent launch;
        try (var parent=Robolectric.buildActivity(TagManagementActivity.class).setup()) {
            var a=parent.get();
            await(()->a.rows.size()==5);
            a.enterSelectionMode(blue);
            a.toggleSelection(alternative);
            assertTrue(a.showMoreMenu().getMenu().performIdentifierAction(15,0));
            launch=Shadows.shadowOf(a).getNextStartedActivity();
        }
        try (var host=Robolectric.buildActivity(TagQualityActivity.class,launch).setup()) {
            var a=host.get();
            start(a);
            var s=a.session();
            assertEquals(2,s.report.scan.checked());
            assertNull(SettingsLayoutTest.text(root(a),"更改范围"));
            select(a.findViewById(android.R.id.list),1);
            click(root(a),"全选本组");
            click(root(a),"加入组");
            await(()->dialog()!=null && dialog().isShowing());
            var list=find(panel(),ListView.class);
            select(list,0);
            await(()->dialog().isShowing() && SettingsLayoutTest.text(panel(),"确认修改")!=null);
            click(panel(),"确认修改");
            await(()->!s.saving);
            assertNotNull(s.notice,s.report);
            assertEquals(List.of("发色"),s.report.scan.label(alternative).groups());
            assertEquals(0,f.scalar("SELECT COUNT(*) FROM sidecar_jobs"));
        }
    }

    @Test public void frozenSelectionCanGroupUnrelatedTagsEvenWithoutAnIssue() throws Exception {
        Intent launch;
        long first=f.db.createTag("evening"),second=f.db.createTag("dusk");
        try (var parent=Robolectric.buildActivity(TagManagementActivity.class).setup()) {
            TagQualityActivity.open(parent.get(),TagGroups.UNGROUPED,List.of(first,second));
            launch=Shadows.shadowOf(parent.get()).getNextStartedActivity();
        }
        try (var host=Robolectric.buildActivity(TagQualityActivity.class,launch).setup()) {
            var a=host.get();
            start(a);
            var s=a.session();
            assertEquals(TagGroups.ALL,s.scope.groupId());
            assertTrue(s.items.isEmpty());
            click(root(a),"已选标签入组");
            await(()->dialog()!=null && dialog().isShowing());
            select(find(panel(),ListView.class),0);
            await(()->dialog().isShowing() && SettingsLayoutTest.text(panel(),"确认修改")!=null);
            click(panel(),"确认修改");
            await(()->!s.saving);
            assertNotNull(s.notice,s.report);
            assertEquals(2,s.report.scan.checked());
            for (long id:List.of(first,second)) assertEquals(List.of("发色"),s.report.scan.label(id).groups());
            assertEquals(3,f.scalar("SELECT COUNT(*) FROM tag_group_items"));
        }
    }

    @Test public void movingOutOfUngroupedRecountsAndKeepsOtherResults() throws Exception {
        try (var host=Robolectric.buildActivity(TagQualityActivity.class).setup()) {
            var a=host.get();
            a.changeScope(TagGroups.UNGROUPED);
            start(a);
            var s=a.session();
            assertEquals(4,s.count);
            a.filter(TagQualityScan.Type.OPTIONAL);
            await(()->s.filter==TagQualityScan.Type.OPTIONAL);
            select(a.findViewById(android.R.id.list),1);
            click(root(a),"加入组");
            await(()->dialog()!=null && dialog().isShowing());
            select(find(panel(),ListView.class),0);
            await(()->dialog().isShowing() && SettingsLayoutTest.text(panel(),"确认修改")!=null);
            click(panel(),"确认修改");
            await(()->!s.saving);
            assertNotNull(s.notice,s.report);
            assertEquals(3,s.count);
            assertEquals(3,s.report.scan.checked());
            assertEquals(3,s.items.size());
        }
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi",fontScale=1.35f)
    public void narrowScreenAndRotationKeepTheChosenFilter() throws Exception {
        f.context.getSharedPreferences("display",0).edit().putString("theme","dark").commit();
        f.db.createTag("作品系列・夏日花火大会＿角色名＿浴衣差分・とても長い名前");
        f.db.createTag("作品系列・夏日花火大会 角色名 浴衣差分・とても長い名前");
        try (var host=Robolectric.buildActivity(TagQualityActivity.class).setup()) {
            var a=host.get();
            start(a);
            draw(root(a),"narrow",320,640);
            click(root(a),"筛选");
            click(panel(),"名称近似");
            await(()->a.session().filter==TagQualityScan.Type.NEAR);
            host.recreate();
            var next=host.get();
            await(()->!next.session().checking);
            assertEquals(TagQualityScan.Type.NEAR,next.session().filter);
            draw(root(next),"rotated",320,640);
        }
    }

    @Test @Config(qualifiers="zh-rCN-w1024dp-h700dp-land-mdpi")
    public void wideScreenDoesNotStartUntilRequestedAndSupportsCancellation() throws Exception {
        try (var host=Robolectric.buildActivity(TagQualityActivity.class).setup()) {
            var a=host.get();
            await(()->!a.session().checking);
            click(root(a),"开始检查");
            click(root(a),"暂停");
            click(root(a),"继续");
            click(root(a),"取消检查");
            assertNull(a.session().report);
            start(a);
            draw(root(a),"wide",1024,700);
        }
    }
}
