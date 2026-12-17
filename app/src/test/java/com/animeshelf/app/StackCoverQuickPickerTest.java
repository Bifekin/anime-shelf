package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.TextView;
import java.util.List;
import java.util.concurrent.TimeUnit;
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
@Config(sdk=34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class StackCoverQuickPickerTest {
    @Test @Config(qualifiers="w360dp-h640dp-mdpi")
    public void phoneLaysOutTwoEqualColumnsAndSavesTheSelectedCover()throws Exception{
        checkPicker(2);
    }

    @Test @Config(qualifiers="w800dp-h1000dp-mdpi")
    public void tabletKeepsItsThirdColumnWithOnlyTwoVersions()throws Exception{
        checkPicker(3);
    }

    private void checkPicker(int columns)throws Exception{
        StackRepositoryTest fixture=new StackRepositoryTest();
        fixture.prepare();
        var first=fixture.image("第一版.jpg","Pictures/一/",10,20,30,2048);
        var second=fixture.image("这是需要在中间省略但保留扩展名的非常长的第二版测试文件名.png",
                "Pictures/一/",20,40,30,4096);
        var third=fixture.image("第三版.jpg","Pictures/二/",30,20,35,2048);
        var fourth=fixture.image("第四版.png","Pictures/二/",40,30,40,4096);
        long firstStack=fixture.stacks.group(List.of(first.id,second.id),null);
        long secondStack=fixture.stacks.group(List.of(third.id,fourth.id),null);
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity activity=host.get();
            StackCoverQuickPicker.show(activity,List.of(firstStack,secondStack),new LibraryQuery());
            TaskUi.interactionWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog.isShowing());
            layoutDialog(dialog);
            var window=dialog.getWindow();
            var configuration=activity.getResources().getConfiguration();
            assertEquals(Ui.dp(activity,Math.min(configuration.screenWidthDp-24,640)),window.getAttributes().width);
            assertTrue(window.getAttributes().height<=Ui.dp(activity,configuration.screenHeightDp*.9f));

            View decor=window.getDecorView();
            assertNotNull(ActivitySmokeTest.text(decor,"逐组快选主图"));
            GridLayout grid=findGrid(decor);
            assertEquals(columns,grid.getColumnCount());
            assertEquals(columns,grid.getChildCount());
            ViewGroup left=(ViewGroup)grid.getChildAt(0);
            ViewGroup right=(ViewGroup)grid.getChildAt(1);
            assertTrue(left.getWidth()>0);
            assertEquals((float)left.getWidth(),right.getWidth(),1f);
            if(columns==3)assertEquals((float)left.getWidth(),grid.getChildAt(2).getWidth(),1f);
            assertEquals(Ui.dp(activity,8),right.getLeft()-left.getRight());
            assertTrue(right.getRight()<=grid.getWidth());
            ViewGroup preview=(ViewGroup)left.getChildAt(0);
            assertEquals((float)preview.getWidth(),preview.getHeight(),1f);
            assertTrue(preview.getClipToOutline());
            TextView star=(TextView)preview.getChildAt(1);
            assertEquals("★",star.getText().toString());
            assertEquals(0xffffe08c,star.getCurrentTextColor());
            TextView filename=(TextView)right.getChildAt(1);
            assertEquals(second.name,filename.getText().toString());
            assertEquals(TextUtils.TruncateAt.MIDDLE,filename.getEllipsize());

            Button previous=(Button)ActivitySmokeTest.text(decor,"上一组");
            Button skip=(Button)ActivitySmokeTest.text(decor,"跳过");
            Button save=(Button)ActivitySmokeTest.text(decor,"完成并保存");
            assertFalse(previous.isEnabled());
            assertEquals(.4f,previous.getAlpha(),.001f);
            for(Button button:List.of(previous,skip,save)){
                assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT,button.getLayoutParams().width);
                assertTrue(button.getWidth()>=Ui.dp(activity,48));
                assertEquals(Math.max(Ui.dp(activity,36),button.getLineHeight()+Ui.dp(activity,6)),button.getHeight());
                if(button.isEnabled())assertEquals(button==save?GalleryPalette.of(activity).onFill:GalleryPalette.action(activity),button.getCurrentTextColor());
                assertTrue(button.getBackground() instanceof android.graphics.drawable.RippleDrawable);
            }
            View actions=(View)save.getParent();
            assertEquals(actions.getWidth()-actions.getPaddingRight(),save.getRight());
            assertTrue("save="+save.getWidth()+", skip="+skip.getWidth(),save.getWidth()>skip.getWidth());
            assertTrue(save.getLeft()-skip.getRight()>=Ui.dp(activity,8));

            assertTrue(right.performClick());
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(120,TimeUnit.MILLISECONDS);
            assertTrue(previous.isEnabled());
            assertEquals("完成并保存 (1)",save.getText().toString());
            assertTrue(save.performClick());
            TaskUi.worker.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(second.id,fixture.stacks.groups(List.of(firstStack),null).get(0).cover());
            assertEquals(third.id,fixture.stacks.groups(List.of(secondStack),null).get(0).cover());
        }
    }

    private static void layoutDialog(AlertDialog dialog){
        for(int i=0;i<2;i++){
            var window=dialog.getWindow();
            GalleryInteractionTest.layout(window.getDecorView(),window.getAttributes().width,window.getAttributes().height);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }

    private static GridLayout findGrid(View view){
        if(view instanceof GridLayout grid)return grid;
        if(view instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            GridLayout found=findGrid(group.getChildAt(i));
            if(found!=null)return found;
        }
        return null;
    }
}
