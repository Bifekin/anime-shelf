package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.Gravity;
import android.view.View;
import android.widget.RadioButton;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.SQLiteMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-mdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ShufflePanelTest {
    private final List<String> submissions=new ArrayList<>();
    private void pick(boolean fav,int stars,boolean independent){
        submissions.add(fav+"/"+stars+"/"+independent);
    }

    private static TextView choice(AlertDialog dialog,String title){
        var view=SettingsLayoutTest.text(dialog.getWindow().getDecorView(),title);
        assertNotNull(title,view);
        return (TextView)view;
    }

    static void draw(View view,String name,int width,int limit) throws Exception {
        int w=View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY);
        int h=View.MeasureSpec.makeMeasureSpec(limit,view.getId()==android.R.id.content
                ?View.MeasureSpec.EXACTLY:View.MeasureSpec.AT_MOST);
        view.measure(w,h);
        view.layout(0,0,width,view.getMeasuredHeight());
        SettingsLayoutTest.settle();
        view.measure(w,h);
        view.layout(0,0,width,view.getMeasuredHeight());
        var image=Bitmap.createBitmap(width,view.getMeasuredHeight(),Bitmap.Config.ARGB_8888);
        var dir=new File("build/reports/shuffle");
        assertTrue(dir.isDirectory()||dir.mkdirs());
        try(var file=new FileOutputStream(new File(dir,name+".png"))){
            view.draw(new Canvas(image));
            assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,file));
        }finally{image.recycle();}
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi",fontScale=1.5f)
    public void narrowHomeKeepsTheFiveShortcutsAndPendingStart()throws Exception{
        checkHome(320,640,false);
    }
    @Test @Config(qualifiers="zh-rCN-w1024dp-h600dp-land-mdpi",fontScale=1.3f)
    public void tabletKeepsTheSearchRailAndAllFiveShortcuts()throws Exception{
        checkHome(1024,600,true);
    }
    private void checkHome(int width,int height,boolean rail)throws Exception{
        var fixture=new ThemeSurfaceTest();
        fixture.setup();
        var app=org.robolectric.RuntimeEnvironment.getApplication();
        var prefs=app.getSharedPreferences("display",0);
        prefs.edit().putString("theme",rail?"light":"dark").putInt("startupView",9).commit();
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()){
            var a=host.get();
            SettingsLayoutTest.settle();
            assertEquals(NavigationMenu.PENDING,StartupView.destination(a));
            assertEquals("pending",org.robolectric.util.ReflectionHelpers.getField(a,"filter"));
            var root=a.findViewById(android.R.id.content);
            draw(root,rail?"tablet-rail":"narrow-home",width,height);
            android.widget.LinearLayout shortcuts=a.findViewById(R.id.bottomNav);
            assertEquals(rail?6:5,shortcuts.getChildCount());
            TextView action=a.findViewById(R.id.navTabShuffle);
            assertSame(action,shortcuts.getChildAt(shortcuts.getChildCount()-1));
            assertEquals("随机浏览",action.getText().toString());
            for(int i=0;i<shortcuts.getChildCount();i++){
                TextView tab=(TextView)shortcuts.getChildAt(i);
                assertEquals(1,tab.getLineCount());
                int room=tab.getHeight()-tab.getCompoundPaddingTop()-tab.getCompoundPaddingBottom();
                assertTrue(tab.getText().toString(),tab.getLayout().getHeight()<=room);
                assertTrue(tab.getLayout().getLineWidth(0)<=tab.getWidth()+1);
            }
            assertTrue(action.getRight()<=shortcuts.getWidth());
            assertTrue(action.getBottom()<=shortcuts.getHeight());
            assertNotNull(action.getCompoundDrawablesRelative()[1]);
            assertTrue(action.performClick());
            assertNull(org.robolectric.Shadows.shadowOf(a).getNextStartedActivity());
            assertTrue(action.isSelected());
            assertNotNull(a.shuffle);
            assertEquals(NavigationMenu.PENDING,StartupView.destination(a));
            draw(root,rail?"tablet-shuffle":"narrow-shuffle",width,height);
        }finally{fixture.cleanup();}
    }

    @Test public void wallpaperDrawerUsesIdenticalSectionHeadingsWithoutShuffleAction() throws Exception {
        var fixture=new ThemeSurfaceTest();
        fixture.setup();
        var app=org.robolectric.RuntimeEnvironment.getApplication();
        var launch=new android.content.Intent(app,MainActivity.class).putExtra("section",0);
        try(var host=Robolectric.buildActivity(MainActivity.class,launch).setup()){
            var activity=host.get();
            SettingsLayoutTest.settle();
            GalleryInteractionTest.layout(activity.getWindow().getDecorView(),360,800);
            NavigationMenu.show(activity,NavigationMenu.ALL,n->{});
            var dialog=org.robolectric.shadows.ShadowDialog.getLatestDialog();
            var menu=dialog.getWindow().getDecorView();
            GalleryInteractionTest.layout(menu,316,800);
            for(int i=0;i<2;i++){
                ThemeSurface.worker.submit(()->{}).get(20,java.util.concurrent.TimeUnit.SECONDS);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            }
            draw(menu,"drawer-wallpaper",316,800);
            assertTrue(activity.drawerArt.hasWall());
            assertNull(menu.findViewById(R.id.navigationShuffle));
            assertNull(SettingsLayoutTest.text(menu,activity.getString(R.string.shuffle_browse)));
            View browse=SettingsLayoutTest.text(menu,activity.getString(R.string.nav_section_browse));
            assertNotNull(browse);
            assertTrue(browse.isAccessibilityHeading());
            assertTrue(browse.getHeight()>0);
            for(int id:new int[]{R.string.nav_section_collections,R.string.nav_section_tools,R.string.nav_section_tasks}){
                View other=SettingsLayoutTest.text(menu,activity.getString(id));
                assertNotNull(other);
                assertSame(other.getParent(),browse.getParent());
                assertEquals(other.getHeight(),browse.getHeight());
                assertEquals(other.getPaddingTop(),browse.getPaddingTop());
                assertEquals(other.getPaddingBottom(),browse.getPaddingBottom());
                assertEquals(other.getPaddingStart(),browse.getPaddingStart());
            }
            dialog.dismiss();
        }finally{fixture.cleanup();}
    }

    @Test public void draftAndCancelNeverRestartAndConfirmDispatchesOnce() throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var a=host.get();
            var dialog=ShufflePanel.show(a,"全部图片",false,false,false,0,false,386,this::pick);
            assertEquals(Gravity.CENTER,dialog.getWindow().getAttributes().gravity);
            draw(dialog.getWindow().getDecorView(),"options",360,750);
            assertTrue(choice(dialog,"每叠一张").isSelected());
            choice(dialog,"只看收藏").performClick();
            choice(dialog,"4 星及以上").performClick();
            choice(dialog,"每张独立").performClick();
            assertTrue(submissions.isEmpty());
            assertFalse(choice(dialog,"每叠一张").isSelected());
            assertTrue(((RadioButton)choice(dialog,"每张独立")).isChecked());
            assertNotNull(choice(dialog,"应用并重排"));
            choice(dialog,"取消").performClick();
            assertFalse(dialog.isShowing());
            assertTrue(submissions.isEmpty());

            dialog=ShufflePanel.show(a,"全部图片",false,false,false,0,false,386,this::pick);
            assertNotNull(choice(dialog,"再来一轮"));
            choice(dialog,"只看收藏").performClick();
            choice(dialog,"4 星及以上").performClick();
            choice(dialog,"每张独立").performClick();
            var apply=choice(dialog,"应用并重排");
            apply.performClick();
            apply.performClick();
            assertEquals(List.of("true/4/true"),submissions);
        }
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi",fontScale=1.35f)
    public void lockedFavoritesCannotExpandAndLargeLabelsWrap() throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var dialog=ShufflePanel.show(host.get(),"收藏夹 · 文件名含「夏日花火大会的最后一天」",
                    true,false,false,5,false,12,this::pick);
            draw(dialog.getWindow().getDecorView(),"favorites-narrow",320,580);
            assertFalse(choice(dialog,"当前范围").isEnabled());
            assertTrue(choice(dialog,"只看收藏").isSelected());
            var mid=choice(dialog,"4 星及以上");
            var high=choice(dialog,"5 星");
            assertTrue(mid.getRight()<=high.getLeft()||mid.getBottom()<=high.getTop());
            assertTrue(choice(dialog,"再来一轮").performClick());
            assertEquals(List.of("true/5/false"),submissions);
        }
    }

    @Test @Config(qualifiers="zh-rCN-w1024dp-h600dp-land-night-mdpi")
    public void stackOnlyForcesIndependentPositionsAndPreservesCancel() throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var dialog=ShufflePanel.show(host.get(),"版本组 · 海辺の二人",false,true,false,4,false,610,this::pick);
            draw(dialog.getWindow().getDecorView(),"stack-wide",560,560);
            assertFalse(choice(dialog,"每叠一张").isEnabled());
            assertTrue(choice(dialog,"每张独立").isSelected());
            choice(dialog,"5 星").performClick();
            choice(dialog,"4 星及以上").performClick();
            assertNotNull(choice(dialog,"再来一轮"));
            dialog.cancel();
            assertTrue(submissions.isEmpty());
        }
    }
}
