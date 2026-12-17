package com.animeshelf.app;

import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class NavigationSurfaceTest {
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();}

    private static void checkFeedback(View action){
        assertTrue(action.isFocusable());
        assertTrue(action.isClickable());
        RippleDrawable background=(RippleDrawable)action.getBackground();
        var colors=((GradientDrawable)background.getDrawable(0)).getColor();
        for(int state:new int[]{android.R.attr.state_focused,android.R.attr.state_hovered,android.R.attr.state_pressed}){
            assertNotEquals(colors.getDefaultColor(),colors.getColorForState(
                    new int[]{android.R.attr.state_enabled,state},colors.getDefaultColor()));
        }
    }

    @Test public void drawerKeepsLogicalOrderAndFullCounts()throws Exception{
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()){
            var a=host.get();
            int[] selected={-1};
            NavigationMenu.show(a,NavigationMenu.FOLDERS,index->selected[0]=index);
            Dialog drawer=ShadowDialog.getLatestDialog();
            SettingsLayoutTest.settle();
            GalleryInteractionTest.layout(drawer.getWindow().getDecorView(),316,844);
            View albums=drawer.findViewById(R.id.navigationAlbums);
            View folders=drawer.findViewById(R.id.navigationFolders);
            View tags=drawer.findViewById(R.id.navigationTags);
            assertTrue(folders.isSelected());
            assertFalse(albums.isSelected());
            assertSame(folders.getParent(),tags.getParent());
            assertEquals(8,folders.getLeft()-albums.getRight());
            assertEquals(8,tags.getLeft()-folders.getRight());
            assertEquals(56,folders.getHeight());
            assertNotNull(folders.getTooltipText());
            assertEquals(folders.getContentDescription(),folders.getTooltipText());
            checkFeedback(albums);
            checkFeedback(folders);
            assertTrue(tags.performClick());
            assertEquals(NavigationMenu.TAGS,selected[0]);
            assertFalse(drawer.isShowing());
        }
    }

    @Test public void largeTextUsesTwoColumnsAndSettingsDescriptionsWrap()throws Exception{
        RuntimeEnvironment.setFontScale(1.4f);
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()){
            var a=host.get();
            NavigationMenu.show(a,NavigationMenu.ALL,index->{});
            Dialog drawer=ShadowDialog.getLatestDialog();
            SettingsLayoutTest.settle();
            GalleryInteractionTest.layout(drawer.getWindow().getDecorView(),284,700);
            ViewGroup first=(ViewGroup)drawer.findViewById(R.id.navigationAlbums).getParent();
            assertEquals(2,first.getChildCount());
            assertTrue(first.getChildAt(1).getRight()<=first.getWidth());
            drawer.dismiss();

            int[] calls={0};
            var row=SettingsUi.row(a,"显示与排序","放大字体后，完整的设置提示应当换行并且允许用户点击整行。",()->calls[0]++);
            row.measure(View.MeasureSpec.makeMeasureSpec(260,View.MeasureSpec.EXACTLY),0);
            row.layout(0,0,260,row.getMeasuredHeight());
            TextView hint=(TextView)row.getChildAt(1);
            assertTrue(hint.getLineCount()>1);
            assertTrue(hint.getBottom()<=row.getHeight()-row.getPaddingBottom());
            assertTrue(SettingsUi.section(a,"显示").isAccessibilityHeading());
            checkFeedback(row);
            assertTrue(row.performClick());
            assertEquals(1,calls[0]);
            var status=SettingsUi.compactRow(a,"读取中","",0,false,null);
            assertFalse(status.isFocusable());
            assertFalse(status.isClickable());
        }finally{RuntimeEnvironment.setFontScale(1f);}
    }
}
