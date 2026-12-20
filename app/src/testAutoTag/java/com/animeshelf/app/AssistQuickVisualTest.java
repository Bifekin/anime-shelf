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
        if("filters".equals(name)){
            assertEquals(android.view.Gravity.CENTER,dialog.getWindow().getAttributes().gravity);
            assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT,requestedHeight);
            assertTrue(requestedWidth<=Ui.dp(dialog.getContext(),560));
        }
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

    static void filterBy(View trigger,String... labels){
        assertTrue(trigger.performClick());
        settle();
        var panel=dialog();
        assertEquals(android.view.Gravity.CENTER,panel.getWindow().getAttributes().gravity);
        for(String label:labels)action(label);
        assertTrue(panel.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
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

            assertTrue(ActivitySmokeTest.text(root,"筛选").performClick());
            settle();
            var filters=dialog();
            action("低于 80%");
            assertEquals(33,reviewGrid(root).count());
            capture("filters",filters);
            filters.getButton(-1).performClick();
            settle();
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

            flow.start("推荐标签",List.of(sky),true);
            settle();
            var recheck=dialog();
            var confirmed=capture("quick-confirmed",recheck);
            assertNotNull(containing(confirmed,"已确认"));
            recheck.dismiss();
            settle();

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
            filterBy(description(detailed,"筛选"),"重置");
            assertEquals(33,reviewGrid(detailed).count());
            assertTrue(ActivitySmokeTest.text(detailed,"清空").performClick());
            filterBy(ActivitySmokeTest.text(detailed,"筛选"),"仅已选");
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

    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi")
    public void longTranslatedTitleIsReadableWithoutMovingTheGrid()throws Exception{
        prefix="compact";width=320;height=640;
        try(var host=fixture.open()){
            var owner=host.get();
            var result=owner.currentResult();
            var sample=result.novel.stream().filter(r->r.feature.key.equals("kimono")).findFirst().orElseThrow();
            String original="kimono with an exceptionally long embroidered floral pattern and matching accessories";
            var row=new AssistRank.Row(0,sample.feature,original);
            row.add(fixture.images.get(0).id,246);
            result.novel.add(row);
            owner.stateHolder().translateModelTags=true;
            String[] dictionary=new String[row.feature.id+1];
            dictionary[row.feature.id]="花卉刺绣和服与配饰";
            owner.stateHolder().translations=dictionary;
            owner.workflow().start("发现新特征",List.of(row),false);
            settle();
            var page=dialog();
            View root=capture("long-title",page);
            var title=(android.widget.TextView)containing(root,original);
            String display=original+"  "+dictionary[row.feature.id];
            assertEquals(display,title.getText().toString());
            assertTrue(title.getLayout().getEllipsisCount(1)>0);
            var grid=reviewGrid(root).view;
            int top=grid.getTop();
            assertTrue(title.performLongClick());
            capture("full-title",page);
            var overlay=(ViewGroup)page.findViewById(android.R.id.content);
            var hint=(android.widget.TextView)overlay.getChildAt(overlay.getChildCount()-1);
            assertEquals(display,hint.getText().toString());
            assertTrue(hint.getLineCount()>2);
            assertEquals(top,grid.getTop());
            assertTrue(hint.performClick());
            assertNull(hint.getParent());
            page.dismiss();
        }
    }

    @Test public void phone()throws Exception{exercise("phone","light",390,844);}
    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi")
    public void edgeInsetsAndLargeTextKeepEveryQuickActionReadable()throws Exception{
        prefix="edges";width=320;height=640;
        org.robolectric.RuntimeEnvironment.setFontScale(1.35f);
        try(var host=fixture.open()){
            var owner=host.get();
            var sky=owner.currentResult().known.stream().filter(row->row.title.equals("蓝天")).findFirst().orElseThrow();
            owner.workflow().start("推荐标签",List.of(sky),false);settle();
            var quick=dialog();
            var root=capture("initial",quick);
            View body=reviewGrid(root).view.getParent() instanceof View parent?parent:null;
            assertNotNull(body);
            var bars=new android.view.WindowInsets.Builder()
                    .setInsets(android.view.WindowInsets.Type.statusBars(),android.graphics.Insets.of(0,32,0,0))
                    .setInsets(android.view.WindowInsets.Type.navigationBars(),android.graphics.Insets.of(0,0,0,48)).build();
            body.dispatchApplyWindowInsets(bars);
            body.dispatchApplyWindowInsets(bars);
            assertEquals(44,body.getPaddingTop());
            assertEquals(60,body.getPaddingBottom());
            root=capture("quick",quick);
            for(String name:List.of("全选","清空","高置信","筛选","查看其余图片","上一项","下一项","确认并继续")){
                var text=(android.widget.TextView)ActivitySmokeTest.text(root,name);
                assertNotNull(name,text);
                var bounds=new android.graphics.Rect();
                assertTrue(name,text.getGlobalVisibleRect(bounds));
                assertTrue(name+" "+bounds,bounds.top>=32&&bounds.bottom<=height-48);
                assertEquals(name,text.getHeight(),bounds.height());
                assertEquals(name,text.getWidth(),bounds.width());
                var layout=text.getLayout();
                assertTrue(name,layout!=null&&layout.getHeight()<=text.getHeight()-text.getCompoundPaddingTop()-text.getCompoundPaddingBottom());
                for(int i=0;i<layout.getLineCount();i++){
                    assertEquals(name,0,layout.getEllipsisCount(i));
                    assertTrue(name,layout.getLineWidth(i)<=text.getWidth()-text.getCompoundPaddingLeft()-text.getCompoundPaddingRight()+1);
                }
            }
            body.dispatchApplyWindowInsets(new android.view.WindowInsets.Builder().build());
            assertEquals(12,body.getPaddingBottom());
        }finally{org.robolectric.RuntimeEnvironment.setFontScale(1f);}
    }
    @Test @Config(qualifiers="zh-rCN-w760dp-h360dp-land-notnight-mdpi")
    public void shortLandscapeFilter()throws Exception{
        prefix="land";width=760;height=360;
        try(var host=fixture.open()){
            var owner=host.get();
            var sky=owner.currentResult().known.stream().filter(row->row.title.equals("蓝天")).findFirst().orElseThrow();
            owner.workflow().start("推荐标签",List.of(sky),false);settle();
            var pane=dialog();
            View root=capture("quick",pane);
            assertTrue(description(root,"筛选").performClick());settle();
            var filters=dialog();
            action("抽查");action("换一批");
            var panel=capture("filters",filters);
            assertNotNull(containing(panel,"第 2 批"));
            filters.getButton(-1).performClick();settle();
            assertEquals(21,reviewGrid(root).count());
            assertNotNull(containing(root,"已选 33"));
        }
    }
    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi")
    public void compactDark()throws Exception{exercise("compact","dark",320,640);}
}
