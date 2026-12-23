package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34},qualifiers="zh-rCN-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SettingsRowsTest {
    private static void measure(View v,int width){
        v.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        v.layout(0,0,width,v.getMeasuredHeight());
    }

    @Test public void longValueStacksWithoutMovingTheArrowAndCanShrinkAgain(){
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var a=host.get();
            AtomicInteger clicks=new AtomicInteger();
            var row=SettingsRows.nav(a,"appearance","外观与主题","深色","next",clicks::incrementAndGet);
            measure(row,360);
            TextView title=(TextView)SettingsLayoutTest.text(row,"外观与主题");
            LinearLayout labels=(LinearLayout)title.getParent();
            assertEquals(LinearLayout.HORIZONTAL,labels.getOrientation());
            assertTrue(row.getHeight()>=52);
            assertEquals(1,SettingsLayoutTest.actions(row).size());
            assertEquals(2,SettingsLayoutTest.images(row));
            String longValue="跟随系统 · 自定义背景色调与主题色 · F-Stop 经典";
            row.value(longValue);
            row.notice(true);
            measure(row,274);
            assertEquals(LinearLayout.VERTICAL,labels.getOrientation());
            TextView summary=(TextView)SettingsLayoutTest.text(row,longValue);
            assertTrue(summary.getTop()>=title.getBottom());
            assertTrue(summary.getLineCount()>1);
            assertEquals("外观与主题，"+longValue,row.getContentDescription());
            assertEquals(274-16,row.getChildAt(2).getRight());
            row.notice(false);
            row.value(null);
            measure(row,274);
            assertEquals(LinearLayout.HORIZONTAL,labels.getOrientation());
            assertEquals(View.GONE,summary.getVisibility());
            assertEquals(274-16,row.getChildAt(2).getRight());
            row.performClick();
            row.setEnabled(false);
            row.performClick();
            assertEquals(1,clicks.get());
        }
    }

    private static Rect paint(Switch control){
        Bitmap pixels=Bitmap.createBitmap(control.getWidth(),control.getHeight(),Bitmap.Config.ARGB_8888);
        control.jumpDrawablesToCurrentState();
        control.draw(new Canvas(pixels));
        Rect track=control.getTrackDrawable().getBounds();
        Rect thumb=control.getThumbDrawable().getBounds();
        assertEquals(40,track.width());
        assertEquals(22,track.height());
        assertEquals(16,thumb.width());
        assertEquals(3,control.isChecked()?track.right-thumb.right:thumb.left-track.left);
        assertNotEquals(pixels.getPixel(thumb.centerX(),thumb.centerY()),
                pixels.getPixel(track.centerX(),track.centerY()));
        pixels.recycle();
        return new Rect(track);
    }

    @Test public void nativeSwitchThumbSitsInsideTrackInEitherStateAndUsesOneNode(){
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var a=host.get();
            AtomicInteger writes=new AtomicInteger();
            SettingsRows.Toggle toggle=SettingsRows.toggle(a,"显示首页底部快捷栏",null,true,on->writes.incrementAndGet());
            toggle.hintWhenOff("关闭后仍可从左上角导航进入");
            measure(toggle,360);
            assertEquals(0,writes.get());
            assertEquals(48,toggle.getHeight());
            Rect track=paint(toggle);
            assertEquals(toggle.getHeight()/2,track.centerY());
            assertTrue(toggle.performClick());
            measure(toggle,360);
            assertEquals(1,writes.get());
            assertTrue(toggle.getHeight()>=60);
            Rect off=paint(toggle);
            assertEquals(toggle.getHeight()/2,off.centerY());
            assertEquals(track.left,off.left);
            assertTrue(toggle.getText().toString().contains("关闭后"));
            var info=toggle.createAccessibilityNodeInfo();
            assertTrue(info.isCheckable());
            assertFalse(info.isChecked());
            assertEquals(0,info.getChildCount());
            toggle.setEnabled(false);
            assertFalse(toggle.performClick());
            assertFalse(toggle.isChecked());
            assertEquals(1,writes.get());
        }
    }

    private static void event(View v,long start,long time,int action,float x,float y){
        MotionEvent e=MotionEvent.obtain(start,start+time,action,x,y,0);
        try{v.dispatchTouchEvent(e);}finally{e.recycle();}
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void labelHintWhitespaceAndThumbEachSubmitOnceAndCancellationDoesNot(){
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var a=host.get();
            AtomicInteger writes=new AtomicInteger();
            var toggle=SettingsRows.toggle(a,"记住浏览位置","返回文件夹时回到上次浏览的位置",
                    false,on->writes.incrementAndGet());
            a.setContentView(toggle);
            measure(toggle,360);
            int count=0;
            for(int[] xy:new int[][]{{35,18},{46,40},{277,28},{332,31}}){
                long start=SystemClock.uptimeMillis();
                event(toggle,start,0,MotionEvent.ACTION_DOWN,xy[0],xy[1]);
                event(toggle,start,55,MotionEvent.ACTION_UP,xy[0],xy[1]);
                assertEquals(++count,writes.get());
            }
            long start=SystemClock.uptimeMillis();
            event(toggle,start,0,MotionEvent.ACTION_DOWN,315,31);
            event(toggle,start,40,MotionEvent.ACTION_MOVE,343,31);
            event(toggle,start,60,MotionEvent.ACTION_CANCEL,343,31);
            assertEquals(count,writes.get());
            assertFalse(toggle.isChecked());
            toggle.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_ENTER));
            toggle.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_ENTER));
            assertEquals(count+1,writes.get());
        }
    }
}
