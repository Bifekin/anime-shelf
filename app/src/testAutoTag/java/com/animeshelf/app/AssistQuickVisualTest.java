package com.animeshelf.app;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupMenu;
import java.io.File;
import java.io.FileOutputStream;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowPopupMenu;
import org.robolectric.util.ReflectionHelpers;

import static com.animeshelf.app.AssistRecyclerTestUi.reviewGrid;
import static com.animeshelf.app.AssistReviewTest.*;
import static org.junit.Assert.*;

/** The same synthetic media and scores as the rc.1 comparison. No personal images or writes to XMP. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class AssistQuickVisualTest {
    private final AssistProgressVisualTest scene=new AssistProgressVisualTest();
    private AssistReviewTest fixture;
    private int width,height;
    private String prefix;

    @Before public void prepare()throws Exception{
        scene.prepare();
        fixture=ReflectionHelpers.getField(scene,"f");
        // Four hits and one other member in the authorized selection.
        var images=fixture.images;
        new StackRepository(fixture.db).group(List.of(images.get(0).id,images.get(1).id,
                images.get(2).id,images.get(3).id,images.get(40).id),null);
    }
    @After public void stop(){scene.close();}

    private View capture(String name,AlertDialog dialog)throws Exception{
        settle();
        assertTrue(name,dialog.isShowing());
        View root=dialog.getWindow().getDecorView();
        int requestedWidth=dialog.getWindow().getAttributes().width;
        int requestedHeight=dialog.getWindow().getAttributes().height;
        int w=requestedWidth>0?Math.min(width,requestedWidth):width;
        int h=requestedHeight>0?Math.min(height,requestedHeight):height;
        int mode=requestedHeight==ViewGroup.LayoutParams.WRAP_CONTENT?View.MeasureSpec.AT_MOST:View.MeasureSpec.EXACTLY;
        for(int pass=0;pass<3;pass++){
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,mode));
            root.layout(0,0,w,root.getMeasuredHeight());
            root.getViewTreeObserver().dispatchOnPreDraw();
        }
        assertTrue(name,root.getHeight()>0&&root.getHeight()<=height);
        String path=System.getProperty("assistScreens");
        if(path!=null){
            File file=new File(path,prefix+"-"+name+".png");
            file.getParentFile().mkdirs();
            Bitmap screen=Bitmap.createBitmap(w,root.getHeight(),Bitmap.Config.ARGB_8888);
            try{
                root.draw(new Canvas(screen));
                try(var output=new FileOutputStream(file)){
                    assertTrue(screen.compress(Bitmap.CompressFormat.PNG,100,output));
                }
            }finally{screen.recycle();}
        }
        return root;
    }

    static void popupAction(View trigger,String label){
        assertNotNull(label,trigger);
        assertTrue(trigger.performClick());
        PopupMenu popup=ShadowPopupMenu.getLatestPopupMenu();
        var menu=popup.getMenu();
        MenuItem entry=null;
        for(int n=0;n<menu.size();n++)if(label.contentEquals(menu.getItem(n).getTitle()))entry=menu.getItem(n);
        assertNotNull(label,entry);
        // Entries created with Menu.add(text) share the default ID. Invoke the actual selected entry.
        boolean handled=ReflectionHelpers.callInstanceMethod(entry,"invoke");
        assertTrue(label,handled);
        popup.dismiss();
        settle();
    }

    private void exercise(String key,String theme,int w,int h)throws Exception{
        prefix=key;width=w;height=h;
        fixture.context.getSharedPreferences("display",0).edit().putString("theme",theme).commit();
        fixture.context.getSharedPreferences("assist",0).edit().putBoolean("translateModelTags",true)
                .putBoolean("showConfidence",true).putBoolean("showDataLine",true).commit();
        try(var host=fixture.open()){
            var owner=host.get();
            var flow=owner.workflow();
            var sky=owner.currentResult().known.stream().filter(row->row.title.equals("蓝天")).findFirst().orElseThrow();
            var novel=owner.currentResult().novel.stream().filter(row->row.feature.key.equals("kimono")).findFirst().orElseThrow();
            assertEquals(33,sky.scores.size());

            flow.batch("推荐标签",List.of(sky));
            settle();
            var options=dialog();
            assertNotNull(ActivitySmokeTest.text(capture("batch-options",options),"95%"));
            options.getButton(-1).performClick();
            settle();
            var preview=dialog();
            assertNotNull(containing(capture("batch-preview",preview),"预计新增 4 条关联"));
            preview.cancel();
            settle();
            assertTrue(owner.stateHolder().staged.isEmpty());

            flow.start("推荐标签",List.of(sky),false);
            settle();
            var quick=dialog();
            View root=capture("quick",quick);
            assertEquals(33,reviewGrid(root).count());
            assertNotNull(containing(root,"快速核对"));
            popupAction(description(root,"核对选项"),"同叠补图 · 仅本次选区");
            var stack=dialog();
            assertNotNull(containing(capture("stack",stack),"另有 1 张"));
            stack.cancel();
            settle();

            popupAction(ActivitySmokeTest.text(root,"筛选"),"低于 80%");
            assertEquals(9,reviewGrid(root).count());
            assertTrue(reviewGrid(root).tap(0));
            capture("quick-low",quick);
            assertNotNull(containing(root,"已选 32 / 33 张"));
            assertNotNull(containing(root,"当前显示 9 张"));
            popupAction(description(root,"核对选项"),"标记不符合");
            var correction=dialog();
            capture("correction",correction);
            correction.cancel();
            settle();
            assertTrue(containing(root,"并继续").performClick());
            settle();
            assertFalse(flow.active());
            assertEquals(32,owner.stateHolder().staged.get(sky.key()).images.size());

            flow.pending();
            settle();
            var pending=dialog();
            assertNotNull(containing(capture("pending",pending),"预计新增 32 条关联"));
            pending.cancel();
            settle();
            flow.edit(sky.key());
            settle();
            var detail=dialog();
            View detailed=capture("detail",detail);
            assertNotNull(ActivitySmokeTest.text(detailed,"加入本批"));
            popupAction(description(detailed,"筛选"),"清除筛选");
            assertEquals(33,reviewGrid(detailed).count());
            assertTrue(ActivitySmokeTest.text(detailed,"清空").performClick());
            popupAction(ActivitySmokeTest.text(detailed,"筛选"),"仅已选");
            capture("empty",detail);
            assertEquals(0,reviewGrid(detailed).count());
            assertEquals(32,owner.stateHolder().staged.get(sky.key()).images.size());
            detail.dismiss();
            settle();

            flow.start("发现新特征",List.of(novel),false);
            settle();
            var newFeature=dialog();
            var unlinked=capture("new-feature",newFeature);
            assertEquals(48,reviewGrid(unlinked).count());
            assertNotNull(ActivitySmokeTest.text(unlinked,"关联已有"));
            assertTrue(ActivitySmokeTest.text(unlinked,"新建标签").performClick());
            settle();
            var form=dialog();
            capture("new-tag",form);
            form.cancel();
            settle();
            assertTrue(newFeature.isShowing());
            newFeature.dismiss();
            settle();
            assertEquals(1,owner.stateHolder().staged.size());
            assertTrue(fixture.store.tagsFor(fixture.images.get(0).id,false).isEmpty());
        }
    }

    @Test public void phone()throws Exception{exercise("phone","light",390,844);}
    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi")
    public void compactDark()throws Exception{exercise("compact","dark",320,640);}
}
