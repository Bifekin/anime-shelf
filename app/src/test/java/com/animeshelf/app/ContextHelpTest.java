package com.animeshelf.app;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import java.io.File;
import java.io.FileOutputStream;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ContextHelpTest {
    private static void layout(View root,int w,int h){
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
        root.layout(0,0,w,h);
    }

    private static ContextHelp help(View parent,String label){
        if(parent instanceof ContextHelp v && (label+"使用说明").contentEquals(v.getContentDescription()))return v;
        if(parent instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            var found=help(group.getChildAt(i),label);
            if(found!=null)return found;
        }
        return null;
    }

    @Test public void openingHelpDoesNotToggleOrDismissParent(){
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity a=host.get();Ui.prepare(a);
            var anchor=new com.animeshelf.app.grid.MediaRecyclerView(a);
            a.setContentView(anchor);
            int[] changes={0};
            var dialog=DisplayOptions.views(a,anchor,()->changes[0]++);
            try{
                View root=dialog.getWindow().getDecorView();
                layout(root,360,750);
                var clean=(CheckBox)ActivitySmokeTest.text(root,"纯净浏览");
                boolean initial=clean.isChecked();
                ContextHelp first=help(root,"纯净浏览"),second=help(root,"角标显示");
                assertTrue(first.isFocusable());
                assertEquals(Ui.dp(a,32),first.getWidth());
                assertEquals(Ui.dp(a,32),first.getHeight());
                assertEquals(Ui.dp(a,10),first.getDrawable().getBounds().width());
                assertEquals(Ui.dp(a,10),first.getDrawable().getBounds().height());
                first.performClick();
                assertTrue(first.isSelected());
                second.performClick();
                assertFalse(first.isSelected());
                assertTrue(second.isSelected());
                second.performClick();
                assertFalse(second.isSelected());
                assertEquals(initial,clean.isChecked());
                assertEquals(0,changes[0]);
                assertTrue(dialog.isShowing());
                first.performClick();
                dialog.dismiss();
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                assertFalse(first.isSelected());
            }finally{dialog.dismiss();}
        }
    }

    @Test public void sortExplanationKeepsOrderAndWindow() throws Exception {
        new ActivitySmokeTest().setup();
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity a=host.get();Ui.prepare(a);
            View anchor=Ui.button(a,"排序");
            a.setContentView(anchor,new ViewGroup.LayoutParams(48,48));
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            int[] reloads={0};
            var panel=DisplayOptions.show(a,anchor,new LibraryQuery(),()->reloads[0]++);
            try{
                TaskUi.interactionWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                var root=panel.getContentView();
                var group=help(root,"显示分组");
                var time=help(root,"时间排序");
                time.performClick();
                assertTrue(time.isSelected());
                group.performClick();
                assertFalse(time.isSelected());
                assertTrue(group.isSelected());
                assertTrue(panel.isShowing());
                assertEquals(0,reloads[0]);
            }finally{panel.dismiss();}
        }
    }

    @Test public void readingFieldHelpKeepsFilterAndDraft(){
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup().visible()){
            var a=host.get();
            a.showFilters(SearchDraft.FIELDS);
            var panel=a.panel;
            var root=panel.sheet.getWindow().getDecorView();
            layout(root,360,800);
            var row=root.findViewWithTag("row:fields");
            var original=new java.util.HashSet<>(panel.draft.spec.fields);
            var state=row.getContentDescription().toString();
            var mark=help(row,new SearchStyle(a).title(SearchDraft.FIELDS));
            assertNotNull(mark);
            mark.performClick();
            assertTrue(mark.isSelected());
            assertEquals(state,row.getContentDescription().toString());
            assertTrue(panel.sheet.isShowing());
            assertEquals(original,panel.draft.spec.fields);
            panel.sheet.dismiss();
        }
    }

    @Test public void keyboardAndGuideRoute(){
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity a=host.get();Ui.prepare(a);
            LinearLayout column=TagUi.column(a);
            var shortHelp=ContextHelp.tip(a,"分组","按字段分组");
            var longHelp=ContextHelp.guide(a,"标签映射","手动关联优先",AppGuideActivity.Topic.ASSIST);
            column.addView(shortHelp);column.addView(longHelp);a.setContentView(column);
            layout(column,360,800);
            assertTrue(shortHelp.requestFocusFromTouch());
            shortHelp.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_ENTER));
            shortHelp.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_ENTER));
            assertTrue(shortHelp.isSelected());
            longHelp.performClick();
            assertFalse(shortHelp.isSelected());
            AlertDialog dialog=(AlertDialog)ShadowDialog.getLatestDialog();
            assertTrue(dialog.isShowing());
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            var intent=Shadows.shadowOf(a).getNextStartedActivity();
            assertEquals("ASSIST",intent.getStringExtra("guideTopic"));
            try(var guide=Robolectric.buildActivity(AppGuideActivity.class,intent).setup()){
                assertNotNull(ActivitySmokeTest.text(guide.get().getWindow().getDecorView(),"自动映射与手动关联"));
            }
        }
    }

    @Test public void scopeHeadingsAlign()throws Exception{scope(360,800);}

    @Test @Config(qualifiers="zh-rCN-w320dp-h650dp-night-mdpi",fontScale=1.4f)
    public void narrowScopeHeadingsAlign()throws Exception{scope(320,650);}

    private static void scope(int width,int height)throws Exception{
        new ActivitySmokeTest().setup();
        try(var host=Robolectric.buildActivity(SmartAlbumActivity.class).setup().visible()){
            var a=host.get();
            a.openCondition(a.editor,null,new SmartRule.Condition("queryScope","eq",new LibraryQuery().json()));
            SettingsLayoutTest.settle();
            View root=a.activeDialog.root;
            layout(root,width,height);
            var body=a.activeForm.scopeFields.root;
            for(int i:new int[]{0,2}){
                var label=(android.widget.TextView)body.getChildAt(i);
                var choices=(RuleChoice)body.getChildAt(i+1);
                View first=((ViewGroup)choices.getChildAt(0)).getChildAt(0);
                int[] p=new int[2],q=new int[2];
                label.getLocationInWindow(p);first.getLocationInWindow(q);
                assertTrue(first.getWidth()>0);
                assertEquals(label.getText().toString(),q[0],p[0]+label.getCompoundPaddingLeft());
            }
            File dir=new File("build/reports/help370");
            assertTrue(dir.isDirectory()||dir.mkdirs());
            Bitmap image=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
            try(var stream=new FileOutputStream(new File(dir,"scope-"+width+".png"))){
                root.draw(new Canvas(image));
                assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,stream));
            }finally{image.recycle();}
        }
    }
}
