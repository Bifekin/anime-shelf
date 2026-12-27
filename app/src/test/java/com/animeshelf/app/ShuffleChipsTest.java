package com.animeshelf.app;

import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w320dp-h640dp-night-mdpi",fontScale=1.5f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ShuffleChipsTest {
    private static SearchWrap layout(ShuffleChips panel,int width){
        panel.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        panel.layout(0,0,width,panel.getMeasuredHeight());
        var flow=(SearchWrap)panel.getChildAt(0);
        for(int i=0;i<flow.getChildCount();i++){
            var chip=(LinearLayout)flow.getChildAt(i);
            var close=chip.getChildAt(2);
            assertTrue(chip.getLeft()>=0&&chip.getRight()<=flow.getWidth());
            assertEquals(Ui.dp(panel.getContext(),32),close.getWidth());
            assertTrue(close.getRight()<=chip.getWidth());
            assertTrue(close.getLeft()>=chip.getChildAt(0).getRight());
        }
        return flow;
    }

    private static Button title(SearchWrap flow,int i){
        return (Button)((LinearLayout)flow.getChildAt(i)).getChildAt(0);
    }

    // Draw the actual attached subtree, with its width constrained like the panel.
    private static void draw(SearchStyle ui,ShuffleChips panel,String file,int width)throws Exception{
        var parent=new FrameLayout(ui.a);
        ui.a.setContentView(parent);
        parent.addView(panel,new FrameLayout.LayoutParams(width,-2));
        ShufflePanelTest.draw(parent,file,width,800);
        var flow=(SearchWrap)panel.getChildAt(0);
        for(int i=0;i<flow.getChildCount();i++){
            var item=title(flow,i);
            assertTrue(item.getText().toString(),item.getLayout().getLineWidth(0)>0);
        }
    }

    @Test public void longLabelsKeepTheirRemovalTargetAndRecomputeOverflowAtEachWidth()throws Exception{
        try(var host=Robolectric.buildActivity(ShufflePanelTest.Host.class).setup()){
            var ui=new SearchStyle(host.get());
            var names=new LinkedHashMap<String,String>();
            for(int i=1;i<=3;i++)names.put(""+i,"春日花园里，猫与长发少女的故事 · 第"+i+"话");
            var removed=new ArrayList<String>();
            var panel=new ShuffleChips(ui,"标签",names,false,removed::add);
            panel.setBackgroundColor(ui.bg);
            panel.setPadding(45,8,45,8);
            var flow=layout(panel,320);
            assertEquals(3,flow.getChildCount());
            assertTrue(flow.getChildAt(2).getTop()>=flow.getChildAt(1).getBottom());
            assertEquals(View.GONE,panel.getChildAt(1).getVisibility());

            names.put("4","春日花园里，猫与长发少女的故事 · 第四话");
            panel.update(names);
            layout(panel,320);
            assertEquals(3,flow.getChildCount());
            assertEquals("展开全部（4 项）",((Button)panel.getChildAt(1)).getText().toString());
            assertEquals(View.VISIBLE,panel.getChildAt(1).getVisibility());
            assertEquals("4",flow.getChildAt(0).getTag());
            var text=title(flow,0);
            assertTrue(text.getLayout().getEllipsisCount(0)>0);
            assertTrue(text.performClick());
            layout(panel,320);
            assertTrue(text.getLineCount()>1);
            assertEquals(names.get("4"),text.getText().toString());
            assertEquals(text.length(),text.getLayout().getLineEnd(text.getLineCount()-1));
            assertTrue(text.getLayout().getHeight()<=text.getHeight());
            draw(ui,panel,"chips-long-320",320);
            assertTrue(text.performLongClick());
            layout(panel,320);
            assertEquals(1,text.getLineCount());
            assertTrue(removed.isEmpty());

            layout(panel,1200);
            assertEquals(4,flow.getChildCount());
            assertEquals(View.GONE,panel.getChildAt(1).getVisibility());
            layout(panel,320);
            assertEquals(3,flow.getChildCount());
            assertEquals(View.VISIBLE,panel.getChildAt(1).getVisibility());
            var close=((LinearLayout)flow.getChildAt(0)).getChildAt(2);
            assertTrue(close.performClick());
            assertEquals(java.util.List.of("4"),removed);
            panel.dispose();
            close.performClick();
            assertEquals(1,removed.size());
        }
    }

    @Test public void openingTheLastFolderOnLineThreeDoesNotHideItsOwnPath()throws Exception{
        try(var host=Robolectric.buildActivity(ShufflePanelTest.Host.class).setup()){
            var ui=new SearchStyle(host.get());
            var names=new LinkedHashMap<String,String>();
            String parent="primary|收藏/原稿/场景设计与参考素材/";
            for(String leaf:new String[]{"初夏","春日","午后","清晨","朝阳","夜空","飘雪"})
                names.put(parent+leaf,parent+leaf);
            var panel=new ShuffleChips(ui,"文件夹",names,false,key->fail(key));
            panel.setBackgroundColor(ui.bg);
            var flow=layout(panel,320);
            int width=2*flow.getChildAt(0).getWidth()+ui.dp(6);
            layout(panel,width);
            assertEquals(6,flow.getChildCount());
            var text=title(flow,5);
            assertEquals("夜空",text.getText().toString());
            assertTrue(text.performClick());
            layout(panel,width);
            assertEquals(6,flow.getChildCount());
            assertSame(text,title(flow,5));
            assertEquals("primary/收藏/原稿/场景设计与参考素材/夜空",text.getText().toString());
            assertTrue(text.getLineCount()>1);
            assertTrue(flow.getChildAt(5).getTop()>=flow.getChildAt(4).getBottom());
            draw(ui,panel,"chips-last-path",width);
            assertTrue(text.performClick());
            layout(panel,width);
            assertEquals(flow.getChildAt(4).getTop(),flow.getChildAt(5).getTop());
            assertEquals("夜空",text.getText().toString());
            panel.dispose();
        }
    }

    @Test public void identicalLeavesUseOnlyTheNecessaryParentAndVolumeAndKeepStableKeys(){
        try(var host=Robolectric.buildActivity(ShufflePanelTest.Host.class).setup()){
            var ui=new SearchStyle(host.get());
            var folders=new LinkedHashMap<String,String>();
            for(String path:new String[]{"primary|春/插画","USB|春/插画","primary|秋/插画"})folders.put(path,path);
            var removed=new ArrayList<String>();
            var panel=new ShuffleChips(ui,"文件夹",folders,false,removed::add);
            var flow=layout(panel,258);
            assertEquals("primary / 春 / 插画",title(flow,0).getText().toString());
            assertEquals("USB / 春 / 插画",title(flow,1).getText().toString());
            assertEquals("秋 / 插画",title(flow,2).getText().toString());
            var chip=(LinearLayout)flow.getChildAt(1);
            assertTrue(chip.getChildAt(2).performClick());
            assertEquals("USB|春/插画",removed.get(0));
            folders.remove(removed.get(0));
            panel.update(folders);
            layout(panel,258);
            assertEquals("春 / 插画",title(flow,0).getText().toString());
            assertEquals("秋 / 插画",title(flow,1).getText().toString());
            panel.dispose();

            var albums=new LinkedHashMap<String,String>();
            albums.put("11","作品 / 晴天 / 立绘");
            albums.put("12","作品 / 雨天 / 立绘");
            panel=new ShuffleChips(ui,"相册",albums,false,removed::add);
            flow=layout(panel,258);
            assertEquals("晴天 / 立绘",title(flow,0).getText().toString());
            assertEquals("雨天 / 立绘",title(flow,1).getText().toString());
            assertTrue(title(flow,0).performLongClick());
            layout(panel,258);
            assertEquals(albums.get("11"),title(flow,0).getText().toString());
            assertTrue(((LinearLayout)flow.getChildAt(0)).getChildAt(2).performClick());
            assertEquals("11",removed.get(1));
            panel.dispose();
        }
    }
}
