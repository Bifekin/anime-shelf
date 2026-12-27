package com.animeshelf.app;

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
    private final List<ShuffleSettings> submissions=new ArrayList<>();

    static View header(View panel,String field){
        View row=panel.findViewWithTag("shuffle-header-"+field);
        assertNotNull(field,row);
        assertNotNull(field,SettingsLayoutTest.text(row,field));
        return row;
    }
    private static final List<String> FIELDS=List.of("文件夹","相册","标签","标签组","收藏","评级","堆叠");

    static void assertOpen(View panel,String field){
        for(String title:FIELDS){
            var row=header(panel,title);
            assertTrue(title,row.isClickable()&&row.isFocusable());
            String description=String.valueOf(row.getContentDescription());
            assertTrue(description,description.contains(title));
            assertEquals(description,title.equals(field),description.contains("已展开"));
        }
    }

    static void toggleRow(View panel,String field){
        var previous=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertTrue(field,header(panel,field).performClick());
        assertSame(field,previous,org.robolectric.shadows.ShadowDialog.getLatestDialog());
    }

    private static void toggleRow(AlertDialog dialog,String field){
        toggleRow(dialog.getWindow().getDecorView(),field);
    }

    // A collapsed summary may have the same text as an option in the expanded editor.
    static TextView bodyText(View root,String title){
        if(root.getVisibility()!=View.VISIBLE||String.valueOf(root.getTag()).startsWith("shuffle-header-"))return null;
        if(root instanceof TextView label&&title.contentEquals(label.getText()))return label;
        if(root instanceof android.view.ViewGroup group){
            for(int i=0;i<group.getChildCount();i++){
                var found=bodyText(group.getChildAt(i),title);
                if(found!=null)return found;
            }
        }
        return null;
    }

    static TextView option(View panel,String title){
        var view=bodyText(panel,title);
        assertNotNull(title,view);
        return view;
    }

    static void selectOption(View panel,String field,String title){
        toggleRow(panel,field);
        assertTrue(title,option(panel,title).performClick());
    }

    static void summary(View panel,String field,String expected){
        assertNotNull(field+" · "+expected,SettingsLayoutTest.text(header(panel,field),expected));
    }

    private static TextView choice(AlertDialog dialog,String title){
        return option(dialog.getWindow().getDecorView(),title);
    }

    static void draw(View view,String name,int width,int limit) throws Exception {
        int w=View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY);
        int h=View.MeasureSpec.makeMeasureSpec(limit,view.getId()==android.R.id.content
                ?View.MeasureSpec.EXACTLY:View.MeasureSpec.AT_MOST);
        view.measure(w,h);
        view.layout(0,0,width,view.getMeasuredHeight());
        view.getViewTreeObserver().dispatchOnPreDraw();
        SettingsLayoutTest.settle();
        view.measure(w,h);
        view.layout(0,0,width,view.getMeasuredHeight());
        view.getViewTreeObserver().dispatchOnPreDraw();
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

    public static class Host extends BaseGalleryActivity {}

    private int dismissed;
    private ShuffleSession sample(BaseGalleryActivity host,LibraryQuery query,String name,int rating){
        var session=new ShuffleSession(host,query,name);
        var source=session.round.source();
        var opts=new ShuffleSession.Options(source.favoritesOnly(),rating,source.stackOnly());
        var order=new ShuffleOrder(new long[]{1,2,3},new long[]{7,7,source.stackOnly()?7:0},
                opts.independent(),new java.util.Random(42),new long[0],new long[0],()->{});
        session.round=new ShuffleSession.Round(source,order,opts);
        return session;
    }

    private AlertDialog open(BaseGalleryActivity host,ShuffleSession session,String error){
        var panel=new ShuffleScopePanel(host,session,error,()->true,submissions::add,()->dismissed++);
        panel.show();
        var dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog.isShowing());
        assertNotNull(choice(dialog,"范围筛选"));
        assertEquals(Gravity.CENTER,dialog.getWindow().getAttributes().gravity);
        assertTrue((dialog.getWindow().getAttributes().flags&android.view.WindowManager.LayoutParams.FLAG_SECURE)!=0);
        return dialog;
    }

    @Test public void headersStartInOrderAndSwitchOneEditorAtATimeWithoutPublishing()throws Exception{
        try(var host=Robolectric.buildActivity(Host.class).setup()){
            var s=sample(host.get(),new LibraryQuery(),"全部媒体",0);
            var original=s.round;
            var dialog=open(host.get(),s,"");
            var root=dialog.getWindow().getDecorView();
            draw(root,"seven-collapsed",360,750);
            assertOpen(root,null);
            int last=-1;
            for(String title:FIELDS){
                var view=header(root,title);
                int[] at=new int[2];
                view.getLocationInWindow(at);
                assertTrue(title,at[1]>=last);
                last=at[1]+view.getHeight();
                summary(root,title,"堆叠".equals(title)?"每叠一张":"不限");
                assertNull(bodyText(root,"＋ 选择"+title));
            }
            for(String label:List.of("未评级","每叠一张","只看收藏","包含子目录"))assertNull(bodyText(root,label));
            for(String title:FIELDS){
                toggleRow(root,title);
                assertOpen(root,title);
                if(FIELDS.indexOf(title)<4)assertNotNull(bodyText(root,"＋ 选择"+title));
                assertFalse(choice(dialog,"应用并重排").isEnabled());
            }
            toggleRow(root,"堆叠");
            assertOpen(root,null);
            SettingsLayoutTest.settle();
            assertSame(dialog,org.robolectric.shadows.ShadowDialog.getLatestDialog());
            choice(dialog,"取消").performClick();
            assertSame(original,s.round);
            assertTrue(submissions.isEmpty());
        }
    }

    @Test public void ratingSummaryDistinguishesUnratedAnyAndSparseStars(){
        try(var host=Robolectric.buildActivity(Host.class).setup()){
            var s=sample(host.get(),new LibraryQuery(),"全部媒体",0);
            var dialog=open(host.get(),s,"");
            var root=dialog.getWindow().getDecorView();
            selectOption(root,"评级","未评级");
            toggleRow(root,"评级");
            summary(root,"评级","未评级");
            selectOption(root,"评级","未评级");
            toggleRow(root,"评级");
            summary(root,"评级","不限");
            selectOption(root,"评级","5 星");
            option(root,"3 星").performClick();
            option(root,"1 星").performClick();
            toggleRow(root,"评级");
            summary(root,"评级","1、3、5 星");
            toggleRow(root,"评级");
            for(int n=1;n<=5;n++)assertEquals(n%2==1,option(root,n+" 星").isSelected());
            option(root,"未评级").performClick();
            option(root,"2 星").performClick();
            option(root,"4 星").performClick();
            toggleRow(root,"评级");
            summary(root,"评级","不限");
            assertFalse(option(root,"应用并重排").isEnabled());
            option(root,"取消").performClick();
            assertTrue(submissions.isEmpty());
        }
    }

    @Test public void eachRatingIsIndependentAndClearingTheLastRestoresUnrestricted(){
        try(var host=Robolectric.buildActivity(Host.class).setup()){
            var session=sample(host.get(),new LibraryQuery(),"全部媒体",0);
            var dialog=open(host.get(),session,"");
            toggleRow(dialog,"评级");
            var accept=choice(dialog,"应用并重排");
            var ratings=List.of("未评级","1 星","2 星","3 星","4 星","5 星");
            for(String name:ratings){
                var chip=(android.widget.CheckBox)choice(dialog,name);
                assertFalse(chip.isChecked());
                chip.performClick();
                assertTrue(chip.isChecked());
                assertTrue(chip.isSelected());
                assertTrue(accept.isEnabled());
                chip.performClick();
                assertFalse(chip.isChecked());
                assertFalse(chip.isSelected());
                assertFalse(accept.isEnabled());
            }
            for(String name:ratings)choice(dialog,name).performClick();
            assertFalse(accept.isEnabled());
            for(String name:ratings)assertFalse(choice(dialog,name).isSelected());
            choice(dialog,"未评级").performClick();
            choice(dialog,"5 星").performClick();
            assertTrue(choice(dialog,"未评级").isSelected());
            assertFalse(choice(dialog,"4 星").isSelected());
            accept.performClick();
            assertEquals(List.of(new ShuffleSettings(ShuffleScope.NONE,
                    new ShuffleSession.Options(false,1|(1<<5),false))),submissions);
        }
    }

    @Test public void draftAndCancelNeverRestartAndConfirmDispatchesOnce() throws Exception {
        try(var host=Robolectric.buildActivity(Host.class).setup()){
            var a=host.get();
            var s=sample(a,new LibraryQuery(),"全部媒体",0);
            var before=s.round;
            var dialog=open(a,s,"");
            draw(dialog.getWindow().getDecorView(),"options",360,750);
            assertNotNull(choice(dialog,"3 张图片  ·  2 项"));
            toggleRow(dialog,"堆叠");
            assertTrue(choice(dialog,"每叠一张").isSelected());
            var apply=choice(dialog,"应用并重排");
            assertFalse(apply.isEnabled());
            apply.performClick();
            assertTrue(dialog.isShowing());
            toggleRow(dialog,"收藏");
            choice(dialog,"只看收藏").performClick();
            toggleRow(dialog,"评级");
            choice(dialog,"4 星").performClick();
            choice(dialog,"5 星").performClick();
            toggleRow(dialog,"堆叠");
            choice(dialog,"每张独立").performClick();
            assertTrue(submissions.isEmpty());
            assertFalse(choice(dialog,"每叠一张").isSelected());
            assertTrue(((RadioButton)choice(dialog,"每张独立")).isChecked());
            assertTrue(apply.isEnabled());
            assertNotNull(choice(dialog,"3 张图片  ·  2 项"));
            choice(dialog,"取消").performClick();
            assertFalse(dialog.isShowing());
            assertEquals(1,dismissed);
            assertTrue(submissions.isEmpty());
            assertSame(before,s.round);

            dialog=open(a,s,"");
            toggleRow(dialog,"收藏");
            choice(dialog,"只看收藏").performClick();
            toggleRow(dialog,"评级");
            choice(dialog,"4 星").performClick();
            choice(dialog,"5 星").performClick();
            toggleRow(dialog,"堆叠");
            choice(dialog,"每张独立").performClick();
            apply=choice(dialog,"应用并重排");
            apply.performClick();
            apply.performClick();
            SettingsLayoutTest.settle();
            assertEquals(List.of(new ShuffleSettings(ShuffleScope.NONE,new ShuffleSession.Options(true,(1<<4)|(1<<5),true))),submissions);
            assertEquals(1,dismissed);
        }
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi",fontScale=1.35f)
    public void lockedFavoritesCannotBeRelaxedAndLargeLabelsWrap() throws Exception {
        try(var host=Robolectric.buildActivity(Host.class).setup()){
            var q=new LibraryQuery();
            q.filter="favorites";
            var s=sample(host.get(),q,"收藏夹 · 文件名含「夏日花火大会的最后一天」",1<<5);
            var dialog=open(host.get(),s,"");
            toggleRow(dialog,"收藏");
            draw(dialog.getWindow().getDecorView(),"favorites-narrow",320,580);
            assertFalse(choice(dialog,"只看收藏").isEnabled());
            assertTrue(choice(dialog,"只看收藏").isSelected());
            assertNotNull(choice(dialog,"收藏夹限定"));
            toggleRow(dialog,"评级");
            draw(dialog.getWindow().getDecorView(),"ratings-narrow",320,580);
            var mid=choice(dialog,"4 星");
            var high=choice(dialog,"5 星");
            assertTrue(mid.getRight()<=high.getLeft()||mid.getBottom()<=high.getTop());
            var source=choice(dialog,s.label);
            assertEquals(1,source.getMaxLines());
            assertTrue(source.performLongClick());
            assertTrue(source.getMaxLines()>1);
            choice(dialog,"重置").performClick();
            toggleRow(dialog,"收藏");
            assertTrue(choice(dialog,"只看收藏").isSelected());
            toggleRow(dialog,"评级");
            assertFalse(choice(dialog,"5 星").isSelected());
            choice(dialog,"应用并重排").performClick();
            assertEquals(List.of(ShuffleSettings.defaults(s.round.source())),submissions);
        }
    }

    @Test @Config(qualifiers="zh-rCN-w1024dp-h600dp-land-night-mdpi")
    public void stackOnlyForcesIndependentPositionsAndPreservesCancel() throws Exception {
        try(var host=Robolectric.buildActivity(Host.class).setup()){
            var q=new LibraryQuery();
            q.mode="stack";q.id=7;
            var s=sample(host.get(),q,"版本组 · 海辺の二人",(1<<4)|(1<<5));
            var dialog=open(host.get(),s,"");
            toggleRow(dialog,"堆叠");
            draw(dialog.getWindow().getDecorView(),"stack-wide",560,560);
            assertFalse(choice(dialog,"每张独立").isEnabled());
            assertTrue(choice(dialog,"每张独立").isSelected());
            assertNotNull(choice(dialog,"单叠限定"));
            toggleRow(dialog,"评级");
            choice(dialog,"5 星").performClick();
            assertTrue(choice(dialog,"4 星").isSelected());
            assertFalse(choice(dialog,"5 星").isSelected());
            assertTrue(choice(dialog,"应用并重排").isEnabled());
            choice(dialog,"5 星").performClick();
            assertFalse(choice(dialog,"应用并重排").isEnabled());
            choice(dialog,"重置").performClick();
            toggleRow(dialog,"堆叠");
            assertTrue(choice(dialog,"每张独立").isSelected());
            dialog.cancel();
            SettingsLayoutTest.settle();
            assertTrue(submissions.isEmpty());
            assertEquals(1,dismissed);
        }
    }

    @Test public void missingScopeRequiresExplicitRemovalAndLateApplyCannotReplaceAnotherRound(){
        try(var host=Robolectric.buildActivity(Host.class).setup()){
            var s=sample(host.get(),new LibraryQuery(),"全部媒体",1<<5);
            var dialog=open(host.get(),s,"标签已失效，其他条件已保留");
            var apply=choice(dialog,"应用并重排");
            assertFalse(apply.isEnabled());
            toggleRow(dialog,"收藏");
            choice(dialog,"只看收藏").performClick();
            assertFalse(apply.isEnabled());
            choice(dialog,"清除失效项").performClick();
            assertTrue(apply.isEnabled());
            apply.performClick();
            assertEquals(List.of(new ShuffleSettings(ShuffleScope.NONE,new ShuffleSession.Options(true,1<<5,false))),submissions);
            dialog=open(host.get(),s,ShuffleScopePanel.UNREADABLE);
            apply=choice(dialog,"应用并重排");
            assertFalse(apply.isEnabled());
            assertNull(SettingsLayoutTest.text(dialog.getWindow().getDecorView(),"清除失效项"));
            choice(dialog,"重置").performClick();
            assertTrue(apply.isEnabled());
            s.number++;
            apply.performClick();
            assertFalse(dialog.isShowing());
            assertEquals(1,submissions.size());
            assertEquals(1,dismissed);
        }
    }
}
