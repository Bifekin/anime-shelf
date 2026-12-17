package com.animeshelf.app;

import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import androidx.core.graphics.ColorUtils;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34},qualifiers="zh-rCN-w390dp-h844dp-mdpi")
public class StudioDesignTest {
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();}

    @Test public void compactNavigationAndSearchHoldKeepOrdinaryTap(){
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=host.get();
            a.showSection(3);
            LinearLayout navigation=a.findViewById(R.id.bottomNav);
            assertEquals(LinearLayout.HORIZONTAL,navigation.getOrientation());
            assertEquals(5,navigation.getChildCount());
            View search=a.findViewById(R.id.btnSearch);
            assertTrue(search.performLongClick());
            assertEquals(GlobalSearchActivity.class.getName(),Shadows.shadowOf(a).getNextStartedActivity().getComponent().getClassName());
            assertTrue(search.performClick());
            GalleryInteractionTest.layout(a.findViewById(android.R.id.content),390,844);
            FolderBrowser folders=ReflectionHelpers.getField(a,"folderBrowser");
            assertTrue(folders.header.expanded());
            assertTrue(folders.header.input.isShown());
            assertTrue(search.performClick());
            assertFalse(folders.header.expanded());
        }
    }

    @Test @Config(qualifiers="zh-rCN-w960dp-h640dp-land-mdpi")
    public void railReservesSpaceAndRespectsExplicitColumnChoice(){
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=host.get();
            a.showSection(3);
            GalleryInteractionTest.layout(a.findViewById(android.R.id.content),960,640);
            LinearLayout tabs=a.findViewById(R.id.bottomNav);
            View content=a.findViewById(R.id.content);
            assertEquals(LinearLayout.VERTICAL,tabs.getOrientation());
            assertEquals(6,tabs.getChildCount());
            assertTrue(content.getLeft()>=tabs.getWidth()&&content.getWidth()>720);
            assertTrue(tabs.getChildAt(5).getBottom()<=tabs.getHeight());
            assertEquals(4,CategoryView.FOLDERS.columnCount(a));
            a.getSharedPreferences("display",0).edit().putInt("folderColumns",2).apply();
            assertEquals(2,CategoryView.FOLDERS.columnCount(a));
            assertTrue(tabs.getChildAt(0).performClick());
            assertEquals(GlobalSearchActivity.class.getName(),Shadows.shadowOf(a).getNextStartedActivity().getComponent().getClassName());
            StudioNavigation nav=ReflectionHelpers.getField(a,"shortcuts");
            nav.present(false);
            GalleryInteractionTest.layout(a.findViewById(android.R.id.content),960,640);
            assertEquals(0,content.getLeft());
            assertEquals(View.GONE,a.findViewById(R.id.bottomNavContainer).getVisibility());
        }
    }

    @Test public void keyboardOpensGlobalSearchFromBrowse(){
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=host.get();
            a.showSection(3);
            var key=new KeyEvent(5,5,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_K,0,KeyEvent.META_CTRL_ON);
            assertTrue(a.onKeyShortcut(key.getKeyCode(),key));
            assertEquals(GlobalSearchActivity.class.getName(),Shadows.shadowOf(a).getNextStartedActivity().getComponent().getClassName());
        }
    }

    @Test public void semanticActionsDoNotResizeAcrossPointerStates(){
        try(var host=Robolectric.buildActivity(GalleryActivity.class).setup()){
            var a=host.get();
            Button primary=Ui.button(a,"保存");
            ActionStyle.primary(primary);
            var surface=(GradientDrawable)((RippleDrawable)primary.getBackground()).getDrawable(0);
            var colors=surface.getColor();
            assertTrue(ColorUtils.calculateContrast(primary.getCurrentTextColor(),colors.getDefaultColor())>=4.5);
            primary.measure(0,0);
            int height=primary.getMeasuredHeight(),width=primary.getMeasuredWidth();
            java.util.Set<Integer> values=new java.util.HashSet<>();
            for(int flag:new int[]{0,android.R.attr.state_hovered,android.R.attr.state_focused,android.R.attr.state_pressed}){
                values.add(colors.getColorForState(new int[]{android.R.attr.state_enabled,flag},Color.TRANSPARENT));
            }
            assertEquals(4,values.size());
            primary.setEnabled(false);
            primary.measure(0,0);
            assertEquals(width,primary.getMeasuredWidth());
            assertEquals(height,primary.getMeasuredHeight());
            assertTrue(Color.alpha(primary.getCurrentTextColor())<255);
        }
    }

    @Test public void stoppingIsAnnouncedOnceAndFurtherProgressCannotOverwriteIt(){
        try(var host=Robolectric.buildActivity(GalleryActivity.class).setup()){
            var a=host.get();
            TaskUi.Progress p=ReflectionHelpers.callStaticMethod(TaskUi.class,"stoppable",
                    ReflectionHelpers.ClassParameter.from(android.app.Activity.class,a),
                    ReflectionHelpers.ClassParameter.from(String.class,"更新"),
                    ReflectionHelpers.ClassParameter.from(String.class,"取消"),
                    ReflectionHelpers.ClassParameter.from(String.class,"正在停止…"));
            try{
                Button stop=p.dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
                assertTrue(stop.performClick());
                assertFalse(stop.isEnabled());
                assertTrue(p.cancelled);
                p.set("处理中");
                var matches=new java.util.ArrayList<View>();
                p.dialog.getWindow().getDecorView().findViewsWithText(matches,"正在停止…",View.FIND_VIEWS_WITH_TEXT);
                assertEquals(1,matches.size());
                android.widget.TextView message=(android.widget.TextView)matches.get(0);
                assertTrue(message.isShown());
                assertEquals("正在停止…",message.getText().toString());
                assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE,message.getAccessibilityLiveRegion());
            }finally{p.dialog.dismiss();}
        }
    }
}
