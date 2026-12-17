package com.animeshelf.app;

import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class CompactRenderTest {
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();}
    private void shot(View root,String name,int w,int h)throws Exception{
        GalleryInteractionTest.layout(root,w,h);
        String dir=System.getProperty("controlsScreens");
        if(dir==null)return;
        File file=new File(dir,name+".png");
        file.getParentFile().mkdirs();
        Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(b));
        try(var out=new FileOutputStream(file)){assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,out));}
        finally{b.recycle();}
    }
    private static void checkFlow(SearchWrap flow){
        assertTrue(flow.getChildCount()>0);
        for(int i=0;i<flow.getChildCount();i++){
            View v=flow.getChildAt(i);
            assertTrue(v.getLeft()>=0&&v.getRight()<=flow.getWidth());
            assertTrue(v.getHeight()>=30&&v.getBottom()<=flow.getHeight());
            for(int j=0;j<i;j++){
                View previous=flow.getChildAt(j);
                assertTrue(v.getLeft()>=previous.getRight()+6||v.getTop()>=previous.getBottom()+6);
            }
        }
    }
    @Test public void phone()throws Exception{render("light",390,844);}
    @Test @Config(qualifiers="zh-rCN-w320dp-h700dp-night-mdpi")
    public void narrow()throws Exception{RuntimeEnvironment.setFontScale(1.4f);render("large",320,700);}
    @Test @Config(qualifiers="zh-rCN-w960dp-h620dp-land-night-mdpi")
    public void tablet()throws Exception{render("dark",960,620);}
    private void render(String kind,int w,int h)throws Exception{
        RuntimeEnvironment.getApplication().getSharedPreferences("display",0).edit()
                .putString("theme",kind.equals("light")?"light":"dark").apply();
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();View root=a.getWindow().getDecorView();
            SearchHistory history=new SearchHistory(a);
            for(String term:List.of("星空","夏日海边","收藏夹","风景")){
                var query=new SearchSpec();query.term=term;history.record(query);
            }
            ReflectionHelpers.setField(a,"history",history);
            ReflectionHelpers.callInstanceMethod(a,"home");
            shot(root,kind+"-home",w,h);
            assertEquals(kind.equals("light"),Ui.isLight(a));
            SearchWrap quick=root.findViewWithTag("shortcuts");
            checkFlow(quick);
            var spec=new SearchSpec();spec.filters.put("favorite","1");spec.filters.put("rating","5");
            a.apply(spec);
            shot(root,kind+"-rows",w,h);
            SearchWrap bar=ReflectionHelpers.getField(a,"shortcutsBar");
            LinearLayout chips=ReflectionHelpers.getField(a,"chips");
            checkFlow(bar);
            int[] top=new int[2],bottom=new int[2];
            chips.getChildAt(0).getLocationInWindow(top);
            bar.getChildAt(0).getLocationInWindow(bottom);
            assertEquals(6,bottom[1]-top[1]-chips.getChildAt(0).getHeight());
            assertEquals(32,chips.getChildAt(0).getHeight());
            if(kind.equals("large"))assertTrue(bar.getChildAt(4).getTop()>bar.getChildAt(0).getBottom());
            else assertEquals(30,bar.getChildAt(0).getHeight());
            a.showFilters(SearchDraft.COMMON);
            shot(a.panel.sheet.getWindow().getDecorView(),kind+"-filters",w,h);
            a.panel.sheet.dismiss();
        }
        try(var host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            var a=host.get();
            a.editor.add(new SmartRule.Condition("name","contains","猫"));
            a.editor.add(new SmartRule.Condition("name","startsWith","海"));
            a.editor.add(new SmartRule.Condition("name","contains","长条件的完整内容在重新打开时可以继续编辑，检查文字是否正确换行"));
            shot(a.getWindow().getDecorView(),kind+"-smart",w,h);
            var first=a.editor.cs.get(0);var last=a.editor.cs.get(2);
            int bottom=-6;
            for(var condition:a.editor.cs){
                assertTrue(condition.root.getTop()>=bottom+6);
                assertEquals(0,condition.root.getLeft());
                assertTrue(condition.root.getRight()<=a.editor.conditions.getWidth());
                bottom=condition.root.getBottom();
            }
            if(w>=390)assertTrue(first.root.getWidth()<w/2);
            assertTrue(last.more.getRight()<=last.root.getWidth());
            assertTrue(last.summary.getContentDescription().toString().contains("检查文字是否正确换行"));
            assertTrue(last.summary.getLineCount()<=3);
            if(w==320)assertTrue(last.summary.getLineCount()>1);
            a.editor.add.performClick();
            shot(a.activeDialog.root,kind+"-conditions",w,h);
            assertTrue(a.activeForm.field.expanded());
            var picker=a.activeForm.choose;
            int caption=(int)Math.ceil(android.text.Layout.getDesiredWidth(picker.getText(),picker.getPaint()));
            assertTrue(picker.getWidth()>=caption+picker.getCompoundPaddingLeft()+picker.getCompoundPaddingRight());
            assertTrue(picker.getRight()<=a.activeForm.root.getWidth());
            a.activeDialog.close.performClick();
            List<Models.MediaItem> images=new ArrayList<>();
            File fixture=new File(a.getCacheDir(),"review.png");
            Bitmap pixel=Bitmap.createBitmap(80,80,Bitmap.Config.ARGB_8888);
            pixel.eraseColor(0xff77889a);
            try(var out=new FileOutputStream(fixture)){assertTrue(pixel.compress(Bitmap.CompressFormat.PNG,100,out));}
            finally{pixel.recycle();}
            for(long id=1;id<=4;id++){
                var item=new Models.MediaItem();item.id=id;item.uri=android.net.Uri.fromFile(fixture).toString();item.path=fixture.getAbsolutePath();item.name=id+".png";images.add(item);
            }
            var review=new AssistImageSheet(a,"核对标签",images,new LinkedHashSet<>(List.of(1L)),id->{});
            review.existing=Set.of(1L);
            review.action("加入本批",()->{}).open("不符合",()->{}).popup("忽略标签",v->{}).show();
            shot(review.dialog.getWindow().getDecorView(),kind+"-review",w,review.dialog.getWindow().getAttributes().height);
            SearchWrap buttons=ReflectionHelpers.getField(review,"quickActions");
            checkFlow(buttons);
            assertTrue(buttons.getChildCount()>=4);
            review.dialog.dismiss();
        }
    }
}
