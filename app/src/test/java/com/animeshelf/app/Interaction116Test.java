package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h740dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class Interaction116Test {
    @Before public void setup() throws Exception {
        MediaBrowseTest data=new MediaBrowseTest();
        data.setup();
        data.c.getSharedPreferences("display",0).edit().clear().commit();
    }

    private static void layout(View root,int width,int height){
        root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
        root.layout(0,0,width,height);
    }

    private static void render(View root,String name) throws Exception {
        root.jumpDrawablesToCurrentState();
        Bitmap bitmap=Bitmap.createBitmap(root.getWidth(),root.getHeight(),Bitmap.Config.ARGB_8888);
        try{
            Canvas c=new Canvas(bitmap);
            c.drawColor(GalleryTone.of(root.getContext()).card);
            if(root instanceof SettingsScroll scroll){
                c.translate(0,-scroll.getScrollY());
                scroll.body.draw(c);
            }else root.draw(c);
            String dir=System.getProperty("controlsScreens");
            if(dir==null)return;
            File folder=new File(dir);
            assertTrue(folder.isDirectory()||folder.mkdirs());
            try(var out=new FileOutputStream(new File(folder,name+".png"))){
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
            }
        }finally{bitmap.recycle();}
    }

    private static void touch(View view,int action,float x,float y){
        long time=SystemClock.uptimeMillis();
        MotionEvent event=MotionEvent.obtain(time,time,action,x,y,0);
        try{assertTrue(view.dispatchTouchEvent(event));}finally{event.recycle();}
    }

    @Test public void buttonEdgePressLightsTheWholeFaceAndLongClicksOnce() throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=host.get();
            Ui.prepare(a);
            SearchWrap bar=new SearchWrap(a);
            bar.setPadding(12,12,12,12);
            a.setContentView(bar);
            int[] hits={0};
            for(String label:new String[]{"重置","忽略","应用","已选"}){
                Button b=Ui.button(a,label);
                switch(label){
                    case "忽略" -> ActionStyle.outline(b,false);
                    case "应用" -> ActionStyle.outline(b,true);
                    case "已选" -> ActionStyle.choice(b,true);
                    default -> ActionStyle.secondary(b);
                }
                b.setOnLongClickListener(v->{hits[0]++;return true;});
                bar.addView(b,new LinearLayout.LayoutParams(-2,-2));
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            layout(bar,320,72);
            render(bar,"15-buttons");
            for(int i=0;i<bar.getChildCount();i++){
                View b=bar.getChildAt(i);
                assertEquals(i==0?48:i==3?30:34,b.getHeight());
                RippleDrawable ripple=(RippleDrawable)b.getBackground();
                Rect area=new Rect(0,0,b.getWidth(),b.getHeight());
                GradientDrawable face=(GradientDrawable)ripple.getDrawable(0);
                assertEquals(area,face.getBounds());
                assertEquals(area,ripple.findDrawableByLayerId(android.R.id.mask).getBounds());
                var colors=face.getColor();
                touch(b,MotionEvent.ACTION_DOWN,b.getWidth()/2f,1);
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(ViewConfiguration.getLongPressTimeout()+50,TimeUnit.MILLISECONDS);
                assertTrue(b.isPressed());
                assertNotEquals(colors.getDefaultColor(),colors.getColorForState(b.getDrawableState(),0));
                assertEquals(i+1,hits[0]);
                if(i==2)render(bar,"16-pressed");
                touch(b,MotionEvent.ACTION_CANCEL,b.getWidth()/2f,1);
            }
        }
    }

    @Test public void automaticStackUsesOneFullWidthToggleAndSavesWithoutGrouping() throws Exception {
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            StackUi.autoGroup(a);
            TaskUi.interactionWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            View root=dialog.getWindow().getDecorView();
            root.measure(View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(600,View.MeasureSpec.AT_MOST));
            root.layout(0,0,320,root.getMeasuredHeight());
            CheckBox box=(CheckBox)ActivitySmokeTest.text(root,"扫描图库时自动配对");
            assertNotNull(box);
            var body=(LinearLayout)box.getParent();
            assertEquals(2,body.getChildCount());
            assertEquals(body.getChildAt(0).getLeft(),box.getLeft());
            assertEquals(body.getChildAt(0).getRight(),box.getRight());
            assertTrue(box.getLeft()>=20);
            assertTrue(box.getHeight()>=48);
            assertEquals(Gravity.CENTER_VERTICAL,box.getGravity()&Gravity.VERTICAL_GRAVITY_MASK);
            assertFalse(box.isChecked());
            render(root,"17-auto");
            touch(box,MotionEvent.ACTION_DOWN,box.getWidth()-2,24);
            touch(box,MotionEvent.ACTION_UP,box.getWidth()-2,24);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(box.isChecked());
            assertTrue(dialog.isShowing());
            render(root,"18-auto-checked");
            Button close=dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
            Button apply=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            assertEquals(36,close.getHeight());
            assertEquals(36,apply.getHeight());
            assertTrue(close.getWidth()<=52);
            assertTrue(apply.getWidth()<=80);
            assertTrue(close.getRight()<apply.getLeft());
            View bar=(View)close.getParent();
            assertTrue(close.getTop()>=bar.getPaddingTop()+6);
            assertTrue(close.getBottom()+6<=bar.getHeight()-bar.getPaddingBottom());
            float x=close.getLeft()+close.getWidth()/2f;
            touch(bar,MotionEvent.ACTION_DOWN,x,close.getTop()-4);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(ViewConfiguration.getTapTimeout()+10,TimeUnit.MILLISECONDS);
            assertTrue(close.isPressed());
            assertFalse(apply.isPressed());
            render(root,"21-close-pressed");
            touch(bar,MotionEvent.ACTION_UP,x,close.getTop()-4);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse(dialog.isShowing());
            assertTrue(a.getSharedPreferences("display",0).getBoolean("autoStackSameName",false));
        }
    }

    @Test @Config(qualifiers="en-rUS-w320dp-h640dp-notnight-mdpi")
    public void automaticStackWrapsLargeTextWithoutClippingTheButtons() throws Exception {
        org.robolectric.RuntimeEnvironment.setFontScale(1.4f);
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            StackUi.autoGroup(a);
            TaskUi.interactionWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            View root=dialog.getWindow().getDecorView();
            root.measure(View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(600,View.MeasureSpec.AT_MOST));
            root.layout(0,0,320,root.getMeasuredHeight());
            CheckBox box=(CheckBox)ActivitySmokeTest.text(root,a.getString(R.string.auto_stack_scan));
            assertNotNull(box);
            assertTrue(box.getHeight()>=48);
            assertTrue(box.getLayout().getHeight()<=box.getHeight());
            for(TextView b:new TextView[]{box,dialog.getButton(-1),dialog.getButton(-2)}){
                assertTrue(b.getLeft()>=0);
                assertTrue(b.getRight()<=((View)b.getParent()).getWidth());
                for(int i=0;i<b.getLineCount();i++)assertEquals(0,b.getLayout().getEllipsisCount(i));
            }
            render(root,"22-auto-large");
            dialog.dismiss();
        }finally{org.robolectric.RuntimeEnvironment.setFontScale(1f);}
    }

    private SettingsScroll scroll(ToolsActivity a,int height){
        SettingsScroll s=(SettingsScroll)a.body.getParent();
        layout(s,360,height);
        return s;
    }

    private static View row(ToolsActivity a,String name){
        return SettingsLayoutTest.action(a,name);
    }

    private void assertAnchor(ToolsActivity a,String key,int offset){
        SettingsScroll s=scroll(a,300);
        assertEquals(offset,row(a,key).getTop()-s.getScrollY());
    }

    @Test public void userScrollOverridesPendingRestoration(){
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            SettingsScroll s=scroll(a,250);
            s.scrollTo(0,s.body.getHeight()-255);
            s=scroll(a,420);
            assertTrue(s.getScrollY()>0);
            s.scrollTo(0,30);
            assertEquals(30,scroll(a,250).getScrollY());
        }
    }

    @Test public void mainAndBackupScrollIndependentlyUntilClosingSettings() throws Exception {
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            String homeKey="性能模式",startup=a.getString(R.string.settings_startup_view);
            SettingsScroll s=scroll(a,300);
            s.scrollTo(0,row(a,homeKey).getTop()+11);
            assertAnchor(a,homeKey,-11);
            // A late value above the viewport may wrap to another line.
            ((SettingsRows.Nav)row(a,"外观与主题")).value("深色 · 石墨橙 / 自定义背景色调 · 更新后的长摘要");
            assertAnchor(a,homeKey,-11);
            SettingsLayoutTest.enter(a,"浏览与操作",ToolsActivity.Page.BROWSE);
            s=scroll(a,300);
            s.scrollTo(0,row(a,startup).getTop()+7);
            assertAnchor(a,startup,-7);
            row(a,startup).performClick();
            AlertDialog choice=ShadowAlertDialog.getLatestAlertDialog();
            int next=(StartupView.choice(a)+1)%StartupView.LABELS.length;
            choice.getListView().performItemClick(null,next,next);
            choice.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(next,StartupView.choice(a));
            assertEquals(ToolsActivity.Page.BROWSE,a.page);
            assertAnchor(a,startup,-7);
            render(scroll(a,300),"19-settings");
            a.onBackPressed();
            assertAnchor(a,homeKey,-11);
            SettingsLayoutTest.enter(a,"备份与还原",ToolsActivity.Page.BACKUP);
            SettingsScroll backup=scroll(a,180);
            assertEquals(0,backup.getScrollY());
            backup.scrollTo(0,64);
            a.onBackPressed();
            assertAnchor(a,homeKey,-11);
            a.backupHome();
            assertEquals(64,scroll(a,180).getScrollY());
            host.recreate();
            a=host.get();
            assertEquals(ToolsActivity.Page.BACKUP,a.page);
            assertEquals(0,scroll(a,800).getScrollY());
            assertEquals(64,scroll(a,180).getScrollY());
            a.onBackPressed();
            assertAnchor(a,homeKey,-11);
            SettingsLayoutTest.enter(a,"浏览与操作",ToolsActivity.Page.BROWSE);
            assertAnchor(a,startup,-7);
            a.onBackPressed();
            host.recreate();
            assertAnchor(host.get(),homeKey,-11);
            render(scroll(host.get(),300),"20-restored");
        }
        try(var fresh=Robolectric.buildActivity(ToolsActivity.class).setup()){
            assertEquals(0,scroll(fresh.get(),300).getScrollY());
        }
    }
}
