package com.animeshelf.app;

import static org.junit.Assert.*;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.ScrollView;
import android.widget.TextView;

import com.animeshelf.app.grid.MediaRecyclerView;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="zh-rCN-w360dp-h800dp-night-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class MediaViewPanelRenderTest {
    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi",fontScale=1.4f)
    public void narrowStackMenu()throws Exception{stackPanel(320,580,"stack-narrow",false);}
    @Test @Config(qualifiers="zh-rCN-w700dp-h350dp-land-notnight-mdpi")
    public void splitStackMenu()throws Exception{stackPanel(680,312,"stack-wide",true);}
    @Test public void regularStackMenu()throws Exception{stackPanel(360,740,"stack-normal",false);}

    private void stackPanel(int width,int height,String name,boolean light)throws Exception{
        new ActivitySmokeTest().setup();
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();
            a.getSharedPreferences("display",0).edit().clear().putString("theme",light?"light":"dark").commit();
            Ui.prepare(a);
            var data=new MediaAdapter(a);
            var grid=new MediaRecyclerView(a);grid.setMasonrySupported(true);grid.setMediaAdapter(data);a.setContentView(grid);
            try(var pager=new PagedGrid(a,grid,data,n->{})){
                pager.load(new LibraryQuery());new MediaBrowseTest().drain(pager);
                var dialog=DisplayOptions.views(a,grid,grid::refreshPresentation);
                try{
                    var decor=dialog.getWindow().getDecorView();
                    layout(decor,width,height);
                    var panel=decor.findViewWithTag("media-view-panel");
                    var buttons=options(panel);
                    assertTrue(buttons.get("堆叠").isSelected());
                    assertTrue(buttons.get("原地展开").performClick());
                    new MediaBrowseTest().drain(pager);
                    layout(decor,width,height);
                    assertTrue(options(panel).get("原地展开").isSelected());
                    capture(decor,name);
                }finally{dialog.dismiss();}
            }
        }
    }
    @Test public void phone() throws Exception {
        check("dark-360", false, false);
    }

    @Test @Config(qualifiers="zh-rCN-w412dp-h840dp-notnight-mdpi")
    public void lightPhone() throws Exception {
        check("light-412", true, false);
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h568dp-night-mdpi", fontScale=1.5f)
    public void narrowLargeFont() throws Exception {
        check("large-320", false, false);
    }

    @Test @Config(qualifiers="zh-rCN-w1024dp-h768dp-land-notnight-mdpi")
    public void tablet() throws Exception {
        check("tablet", true, false);
    }

    @Test @Config(qualifiers="zh-rCN-w720dp-h320dp-land-night-mdpi")
    public void landscapeCanReachFinalOption() throws Exception {
        check("landscape", false, true);
    }

    @Test @Config(qualifiers="zh-rCN-w720dp-h320dp-land-night-mdpi", fontScale=1.5f)
    public void largeLandscapeScrollsToLastOption() throws Exception {
        check("landscape-large", false, true);
    }

    @Test public void existingDatesKeepTheirMeaningAndNewChoicesAreIndependent() throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();
            Ui.prepare(a);
            a.getSharedPreferences("display",0).edit().clear().putBoolean("mediaListDate",true)
                    .putInt("mediaCaptionDetails",MediaOverlay.DATE).commit();
            assertEquals(MediaOverlay.DATE,MediaPresentation.listDateField(a));
            var anchor=Ui.button(a,"更改视图");
            a.setContentView(anchor);
            var dialog=DisplayOptions.views(a,anchor,()->{});
            try{
                View decor=dialog.getWindow().getDecorView();
                View panel=decor.findViewWithTag("media-view-panel");
                layout(decor,360,752);
                panel.findViewWithTag("row:captions").performClick();
                layout(decor,360,752);
                var choices=options(panel);
                assertTrue(choices.get("最后修改日期").isSelected());
                choices.get("收录日期").performClick();
                assertFalse(choices.get("最后修改日期").isSelected());
                assertEquals(MediaOverlay.COLLECTED,MediaOverlay.read(a).captions());
                layout(decor,360,752);
                capture(decor,"collected-caption");
                choices.get("信息列表").performClick();
                layout(decor,360,752);
                choices=options(panel);
                assertTrue(choices.get("最后修改日期").isSelected());
                choices.get("拍摄日期").performClick();
                assertEquals(MediaOverlay.TAKEN,MediaPresentation.listDateField(a));
                assertEquals(MediaOverlay.COLLECTED,MediaOverlay.read(a).captions());
                layout(decor,360,752);
                capture(decor,"taken-list");
            }finally{dialog.dismiss();}
            dialog=DisplayOptions.views(a,anchor,()->{});
            try{
                View decor=dialog.getWindow().getDecorView();
                layout(decor,360,752);
                var choices=options(decor.findViewWithTag("media-view-panel"));
                assertTrue(choices.get("拍摄日期").isSelected());
                choices.get("不显示").performClick();
                assertFalse(MediaPresentation.listDate(a));
                assertEquals(MediaOverlay.COLLECTED,MediaOverlay.read(a).captions());
            }finally{dialog.dismiss();}
        }
    }

    @Test public void reopenKeepsLegacyFilenameWhileCleanAndAColumnChangeDoesNotClearIt() {
        try (var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            Activity a=host.get();
            a.getSharedPreferences("display",0).edit().clear().putBoolean("showFilenames",true).commit();
            Ui.prepare(a);
            var anchor=Ui.button(a,"更改视图");
            a.setContentView(anchor);
            host.windowFocusChanged(true);
            int[] reloads={0};
            var dialog=DisplayOptions.views(a,anchor,()->reloads[0]++);
            try {
                View panel=dialog.getWindow().getDecorView().findViewWithTag("media-view-panel");
                layout(dialog.getWindow().getDecorView(),360,752);
                var choices=options(panel);
                assertTrue(choices.get("纯净浏览").performClick());
                assertTrue(choices.get("2").performClick());
                assertEquals(2,reloads[0]);
            } finally {
                dialog.dismiss();
            }
            assertTrue(MediaPresentation.read(a).filenames());
            assertEquals(new MediaOverlay(MediaOverlay.ALL,MediaOverlay.NAME,true),MediaOverlay.read(a));
            dialog=DisplayOptions.views(a,anchor,()->reloads[0]++);
            try {
                View decor=dialog.getWindow().getDecorView();
                View panel=decor.findViewWithTag("media-view-panel");
                layout(decor,360,752);
                var choices=options(panel);
                assertTrue(((CompoundButton)choices.get("2")).isChecked());
                assertTrue(((CompoundButton)choices.get("纯净浏览")).isChecked());
                assertTrue(choices.get("纯净浏览").performClick());
                assertTrue(panel.findViewWithTag("row:captions").performClick());
                layout(decor,360,752);
                choices=options(panel);
                assertTrue(((CompoundButton)choices.get("文件名")).isChecked());
                assertTrue(choices.get("文件大小").performClick());
                assertTrue(choices.get("文件名").performClick());
                assertEquals(MediaOverlay.SIZE,MediaOverlay.read(a).captions());
                assertFalse(MediaPresentation.read(a).filenames());
                assertEquals(5,reloads[0]);
            } finally {
                dialog.dismiss();
            }
        }
    }

    @Test public void galleryModeRemembersImageSizeAndRestoresGridColumnAndFit() {
        try (var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            Activity a=host.get();
            a.getSharedPreferences("display",0).edit().clear().commit();
            var grid=new MediaPresentation("grid",5,false,true,2,true);
            grid.save(a);
            Ui.prepare(a);
            var anchor=Ui.button(a,"更改视图");
            a.setContentView(anchor);
            int[] reloads={0};
            var dialog=DisplayOptions.views(a,anchor,()->reloads[0]++);
            try {
                View decor=dialog.getWindow().getDecorView();
                View panel=decor.findViewWithTag("media-view-panel");
                layout(decor,360,752);
                assertTrue(options(panel).get("等高画廊").performClick());
                layout(decor,360,752);
                var choices=options(panel);
                assertTrue(choices.get("中图").isSelected());
                assertTrue(choices.get("紧凑").isSelected());
                assertTrue(choices.get("小图").performClick());
                assertEquals(100,MediaPresentation.galleryHeightDp(a));
                assertTrue(choices.get("无间距").performClick());
                assertEquals(0,MediaPresentation.read(a).gapDp());
                assertTrue(choices.get("大图").performClick());
                assertTrue(choices.get("标准").performClick());
                assertEquals(new MediaPresentation("justified",5,false,true,4,true), MediaPresentation.read(a));
                assertEquals(208,MediaPresentation.galleryHeightDp(a));
                assertEquals(5,reloads[0]);
            } finally {
                dialog.dismiss();
            }
            dialog=DisplayOptions.views(a,anchor,()->reloads[0]++);
            try {
                View decor=dialog.getWindow().getDecorView();
                View panel=decor.findViewWithTag("media-view-panel");
                layout(decor,360,752);
                var choices=options(panel);
                assertTrue(choices.get("等高画廊").isSelected());
                assertTrue(choices.get("大图").isSelected());
                assertTrue(choices.get("标准").isSelected());
                assertTrue(choices.get("网格").performClick());
                layout(decor,360,752);
                choices=options(panel);
                assertFalse(choices.containsKey("大图"));
                assertTrue(choices.get("5").isSelected());
                assertTrue(choices.get("完整显示").isSelected());
                assertTrue(choices.get("标准").isSelected());
                assertEquals(208,MediaPresentation.galleryHeightDp(a));
                assertTrue(choices.get("恢复默认").performClick());
                assertEquals(MediaPresentation.DEFAULT,MediaPresentation.read(a));
                assertEquals(148,MediaPresentation.galleryHeightDp(a));
                assertEquals(7,reloads[0]);
            } finally {
                dialog.dismiss();
            }
        }
    }

    @Test public void unsupportedHostShowsFallbackWithoutChangingMainGallery() {
        try (var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            Activity a=host.get();
            var prefs=a.getSharedPreferences("display",0);
            prefs.edit().clear().commit();
            new MediaPresentation("waterfall",4,false,true,2,false).save(a);
            new MediaPresentation("masonry",4,false,true,2,false).save(a);
            MediaPresentation.saveMasonryColumns(a,1);
            var before=prefs.getAll();
            Ui.prepare(a);
            var anchor=Ui.button(a,"更改视图");
            a.setContentView(anchor);
            int[] reloads={0};
            var dialog=DisplayOptions.views(a,anchor,()->reloads[0]++);
            try {
                View decor=dialog.getWindow().getDecorView();
                View panel=decor.findViewWithTag("media-view-panel");
                layout(decor,360,752);
                var choices=options(panel);
                assertFalse(choices.containsKey("瀑布流"));
                assertTrue(choices.get("原比例网格").isSelected());
                assertTrue(choices.get("4").isSelected());
                assertEquals(before,prefs.getAll());
                assertTrue(choices.get("无间距").performClick());
                assertTrue(choices.get("网格").performClick());
                assertTrue(choices.get("纯净浏览").performClick());
                assertEquals(3,reloads[0]);
                assertEquals("grid",MediaPresentation.fallbackLayout(a));
                assertEquals("masonry",MediaPresentation.read(a).layout());
                assertEquals(1,MediaPresentation.masonryColumns(a,360));
                assertEquals(0,MediaPresentation.read(a).gapDp());
            } finally { dialog.dismiss(); }
        }
    }

    private static void check(String name, boolean light, boolean shortWindow) throws Exception {
        try (var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            Activity a=host.get();
            var prefs=a.getSharedPreferences("display",0).edit().clear();
            if (light) prefs.putString(GalleryPalette.PREF,"jade");
            if (shortWindow) prefs.putString(GalleryTone.PREF,"fstop")
                    .putString(GalleryPalette.PREF,"graphite");
            prefs.commit();
            Ui.prepare(a);
            assertEquals(light,Ui.isLight(a));
            var anchor=new MediaRecyclerView(a);
            anchor.setMasonrySupported(true);
            a.setContentView(anchor);
            host.windowFocusChanged(true);
            int[] reloads={0};
            var dialog=DisplayOptions.views(a,anchor,()->reloads[0]++);
            try {
                var window=dialog.getWindow();
                assertTrue(dialog.isShowing());
                assertEquals(Gravity.CENTER,window.getAttributes().gravity &
                        (Gravity.HORIZONTAL_GRAVITY_MASK | Gravity.VERTICAL_GRAVITY_MASK));
                View decor=window.getDecorView();
                View panel=decor.findViewWithTag("media-view-panel");
                assertNotNull(panel);
                int width=a.getResources().getDisplayMetrics().widthPixels;
                int limit=a.getResources().getDisplayMetrics().heightPixels-Ui.dp(a,48);
                if (window.getAttributes().width>0) width=window.getAttributes().width;
                assertTrue(width<=a.getResources().getDisplayMetrics().widthPixels);
                layout(decor,width,limit);
                capture(decor,name);
                Map<String,TextView> choices=options(panel);
                for (String label:new String[]{"网格","原比例网格","等高画廊","瀑布流","信息列表","自动","1","2","3","4","5","6",
                        "裁切填充","完整显示","无间距","紧凑","标准","纯净浏览","恢复默认"})
                    assertTrue(label,choices.containsKey(label));
                ScrollView scroll=findScroll(panel);
                assertNotNull(scroll);
                if (shortWindow && a.getResources().getConfiguration().fontScale <= 1.2f) {
                    assertFalse(scroll.canScrollVertically(1));
                    int[] left=new int[2],right=new int[2];
                    choices.get("原比例网格").getLocationInWindow(left);
                    choices.get("自动").getLocationInWindow(right);
                    assertTrue(left[0]+choices.get("原比例网格").getWidth()<=right[0]);
                } else if (shortWindow) assertTrue(scroll.canScrollVertically(1));
                if (scroll.canScrollVertically(1)) {
                    scroll.scrollTo(0,scroll.getChildAt(0).getHeight());
                    assertTrue(scroll.getScrollY()>0);
                    assertFalse(scroll.canScrollVertically(1));
                    capture(decor,name+"-bottom");
                }
                Rect visible=new Rect();
                View captions=panel.findViewWithTag("row:captions");
                View badges=panel.findViewWithTag("row:badges");
                assertTrue(captions.getLocalVisibleRect(visible));
                assertEquals(captions.getHeight(),visible.height());
                assertTrue(captions.performClick());
                layout(decor,width,limit);
                choices=options(panel);
                for (String label:new String[]{"文件名","分辨率","文件大小","收录日期","最后修改日期","拍摄日期","文件名优先"})
                    assertTrue(label,choices.containsKey(label));
                TextView filename=choices.get("文件名");
                assertTrue(filename.getLocalVisibleRect(visible));
                assertEquals(filename.getHeight(),visible.height());
                assertEquals(0,reloads[0]);
                assertTrue(filename.performClick());
                assertTrue(choices.get("无间距").performClick());
                assertTrue(choices.get("原比例网格").performClick());
                assertTrue(dialog.isShowing());
                scroll.scrollTo(0,0);
                layout(decor,width,limit);
                capture(decor,name+"-original");
                choices=options(panel);
                assertFalse(choices.containsKey("裁切填充"));
                assertFalse(choices.containsKey("完整显示"));
                for (String label:new String[]{"原比例网格","无间距","文件名"})
                    assertTrue(label,((CompoundButton)choices.get(label)).isChecked());
                assertEquals(3,reloads[0]);
                assertTrue(choices.get("恢复默认").performClick());
                assertEquals(MediaPresentation.DEFAULT,MediaPresentation.read(a));
                assertEquals(4,reloads[0]);
                assertFalse(choices.get("恢复默认").isEnabled());
                assertEquals(MediaOverlay.DEFAULT,MediaOverlay.read(a));

                // A disclosure itself must never write preferences or trigger a grid bind.
                assertTrue(badges.performClick());
                layout(decor,width,limit);
                choices=options(panel);
                assertFalse(choices.containsKey("文件名"));
                for (String label:new String[]{"收藏","评分","已有标签","模型识别","元数据状态","堆叠数量","视频标记"})
                    assertTrue(label,((CompoundButton)choices.get(label)).isChecked());
                assertEquals(4,reloads[0]);
                assertFalse(choices.get("全部显示").isEnabled());
                assertTrue(choices.get("隐藏可选角标").performClick());
                assertEquals(0,MediaOverlay.read(a).badges());
                assertFalse(choices.get("隐藏可选角标").isEnabled());
                assertTrue(choices.get("全部显示").performClick());
                assertTrue(choices.get("模型识别").performClick());
                assertTrue(choices.get("已有标签").performClick());
                assertEquals(MediaOverlay.ALL ^ MediaOverlay.TAGS ^ MediaOverlay.MODEL,MediaOverlay.read(a).badges());
                layout(decor,width,limit);
                capture(decor,name+"-badges");
                assertEquals(8,reloads[0]);

                assertTrue(captions.performClick());
                layout(decor,width,limit);
                choices=options(panel);
                assertFalse(choices.containsKey("收藏"));
                assertTrue(choices.get("文件名").performClick());
                assertTrue(choices.get("分辨率").performClick());
                assertTrue(choices.get("最后修改日期").performClick());
                layout(decor,width,limit);
                capture(decor,name+"-captions");
                assertTrue(MediaPresentation.read(a).filenames());
                MediaOverlay previous=MediaOverlay.read(a);
                assertEquals(MediaOverlay.NAME | MediaOverlay.RESOLUTION | MediaOverlay.DATE,previous.captions());
                assertEquals(11,reloads[0]);

                assertTrue(choices.get("纯净浏览").performClick());
                layout(decor,width,limit);
                capture(decor,name+"-clean");
                assertEquals(new MediaOverlay(previous.badges(), previous.captions(),true),MediaOverlay.read(a));
                assertFalse(captions.isEnabled());
                assertFalse(badges.isEnabled());
                assertFalse(options(panel).containsKey("文件名"));
                assertTrue(choices.get("纯净浏览").performClick());
                assertEquals(previous,MediaOverlay.read(a));
                assertTrue(captions.isEnabled());
                assertTrue(badges.isEnabled());
                assertEquals(13,reloads[0]);
                assertTrue(choices.get("恢复默认").performClick());
                assertEquals(MediaOverlay.DEFAULT, MediaOverlay.read(a));
                assertFalse(MediaPresentation.read(a).filenames());
                assertEquals(14,reloads[0]);

                scroll.scrollTo(0,0);
                assertTrue(choices.get("等高画廊").performClick());
                layout(decor,width,limit);
                choices=options(panel);
                for (String label:new String[]{"自动","1","6","裁切填充","完整显示"})
                    assertFalse(label,choices.containsKey(label));
                for (String label:new String[]{"图片大小","图片间距"}) {
                    var headings=new ArrayList<View>();
                    panel.findViewsWithText(headings,label,View.FIND_VIEWS_WITH_TEXT);
                    assertEquals(label,1,headings.size());
                    TextView heading=(TextView)headings.get(0);
                    assertTrue(heading.isAccessibilityHeading());
                    assertEquals(label,heading.getText().toString());
                    assertEquals(1,heading.getLineCount());
                    assertEquals(0,heading.getLayout().getEllipsisCount(0));
                }
                for (String label:new String[]{"小图","中图","大图","超大图","无间距","紧凑","标准","纯净浏览"})
                    assertTrue(label,choices.containsKey(label));
                assertTrue(choices.get("中图").isSelected());
                assertTrue(choices.get("紧凑").isSelected());
                assertEquals(2,MediaPresentation.read(a).gapDp());
                assertTrue(choices.get("等高画廊").isSelected());
                assertTrue(choices.get("超大图").performClick());
                layout(decor,width,limit);
                assertTrue(options(panel).get("超大图").isSelected());
                assertEquals(280,MediaPresentation.galleryHeightDp(a));
                assertEquals(16,reloads[0]);
                if (shortWindow && scroll.canScrollVertically(1)) {
                    View first=choices.get("小图");
                    first.getDrawingRect(visible);
                    scroll.offsetDescendantRectToMyCoords(first,visible);
                    scroll.scrollTo(0,visible.top-Ui.dp(a,40));
                }
                for (String label:new String[]{"小图","中图","大图","超大图","无间距","紧凑","标准"}) {
                    View button=choices.get(label);
                    assertTrue(label,button.getLocalVisibleRect(visible));
                    assertEquals(label,button.getWidth(),visible.width());
                    assertEquals(label,button.getHeight(),visible.height());
                }
                capture(decor,name+"-justified");
                scroll.scrollTo(0,0);
                assertTrue(choices.get("恢复默认").performClick());
                assertEquals(148,MediaPresentation.galleryHeightDp(a));
                assertEquals(MediaPresentation.DEFAULT,MediaPresentation.read(a));
                assertEquals(17,reloads[0]);

                layout(decor,width,limit);
                assertTrue(captions.performClick());
                layout(decor,width,limit);
                choices=options(panel);
                assertTrue(choices.get("分辨率").performClick());
                assertTrue(choices.get("文件名优先").performClick());
                layout(decor,width,limit);
                assertFalse(choices.get("分辨率").isEnabled());
                assertTrue(((CompoundButton)choices.get("文件名")).isChecked());
                assertEquals(MediaOverlay.NAME,MediaOverlay.read(a).visibleCaptions());
                assertEquals(MediaOverlay.RESOLUTION,MediaOverlay.read(a).captions());
                capture(decor,name+"-priority");

                assertTrue(choices.get("信息列表").performClick());
                layout(decor,width,limit);
                choices=options(panel);
                for (String label:new String[]{"1","纯净浏览","图片间距","无间距","裁切填充","超大图","文件名优先"})
                    assertFalse(label,choices.containsKey(label));
                assertTrue(choices.get("信息列表").isSelected());
                assertFalse(choices.get("最后修改日期").isSelected());
                assertFalse(choices.get("简短路径").isSelected());
                assertTrue(choices.get("简短路径").performClick());
                assertTrue(choices.get("最后修改日期").performClick());
                assertTrue(MediaPresentation.listPath(a));
                assertTrue(MediaPresentation.listDate(a));
                layout(decor,width,limit);
                capture(decor,name+"-info");
                assertTrue(choices.get("网格").performClick());
                layout(decor,width,limit);
                assertTrue(captions.performClick());
                layout(decor,width,limit);
                choices=options(panel);
                assertTrue(choices.get("文件名优先").isSelected());
                assertTrue(choices.get("文件名优先").performClick());
                assertTrue(choices.get("分辨率").isEnabled());
                assertTrue(choices.get("分辨率").isSelected());
                assertFalse(choices.get("文件名").isSelected());
                assertEquals(24,reloads[0]);
                assertTrue(choices.get("恢复默认").performClick());
                assertFalse(MediaPresentation.listPath(a));
                assertFalse(MediaPresentation.listDate(a));
                assertEquals(MediaOverlay.DEFAULT, MediaOverlay.read(a));
                assertEquals(25,reloads[0]);

                scroll.scrollTo(0,0);
                layout(decor,width,limit);
                choices=options(panel);
                assertTrue(choices.get("4").performClick());
                assertTrue(choices.get("瀑布流").performClick());
                layout(decor,width,limit);
                choices=options(panel);
                assertTrue(choices.get("瀑布流").isSelected());
                assertTrue(choices.get("自动").isSelected());
                assertFalse(choices.containsKey("裁切填充"));
                assertFalse(choices.containsKey("完整显示"));
                assertTrue(choices.get("2").performClick());
                assertTrue(choices.get("无间距").performClick());
                assertTrue(choices.get("纯净浏览").performClick());
                layout(decor,width,limit);
                capture(decor,name+"-masonry");
                assertEquals(2,MediaPresentation.masonrySelection(a));
                assertEquals(4,MediaPresentation.read(a).columns());
                assertTrue(choices.get("网格").performClick());
                assertTrue(choices.get("4").isSelected());
                assertTrue(choices.get("瀑布流").performClick());
                assertTrue(choices.get("2").isSelected());
                assertTrue(choices.get("恢复默认").performClick());
                assertEquals(MediaPresentation.DEFAULT,MediaPresentation.read(a));
                assertEquals(0,MediaPresentation.masonrySelection(a));
                assertFalse(choices.get("恢复默认").isEnabled());
                assertEquals(33,reloads[0]);
            } finally {
                dialog.dismiss();
            }
        }
    }

    private static void layout(View decor,int width,int height) {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        decor.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.AT_MOST));
        decor.layout(0,0,width,decor.getMeasuredHeight());
        decor.getViewTreeObserver().dispatchOnPreDraw();
        assertTrue(decor.getHeight()>0 && decor.getHeight()<=height);
    }

    private static ScrollView findScroll(View view) {
        if (view instanceof ScrollView scroll) return scroll;
        if (view instanceof ViewGroup group)
            for (int i=0;i<group.getChildCount();i++) {
                var child=findScroll(group.getChildAt(i));
                if (child!=null) return child;
            }
        return null;
    }

    private static Map<String,TextView> options(View panel) {
        Map<String,TextView> labels=new LinkedHashMap<>();
        inspect(panel,labels);
        return labels;
    }

    private static void inspect(View view,Map<String,TextView> labels) {
        if (view.getVisibility()!=View.VISIBLE) return;
        if (view instanceof TextView button && button.isClickable() && button.length()>0) {
            String label=button.getText().toString();
            assertNull("Duplicate action "+label,labels.put(label,button));
            assertTrue(label,button.getWidth()>0 && button.getHeight()>0);
            assertNotNull(label,button.getLayout());
            for (int i=0;i<button.getLineCount();i++)
                assertEquals(label,0,button.getLayout().getEllipsisCount(i));
            assertTrue(label,button.getLayout().getHeight()<=button.getHeight()
                    -button.getCompoundPaddingTop()-button.getCompoundPaddingBottom());
        }
        if (!(view instanceof ViewGroup group)) return;
        var occupied=new ArrayList<Rect>();
        for (int i=0;i<group.getChildCount();i++) {
            View child=group.getChildAt(i);
            if (child.getVisibility()!=View.VISIBLE) continue;
            if (group instanceof SearchWrap) {
                Rect box=new Rect(child.getLeft(), child.getTop(), child.getRight(), child.getBottom());
                assertTrue(box.toString(),box.left>=0 && box.right<=group.getWidth()
                        && box.top>=0 && box.bottom<=group.getHeight());
                for (Rect prior:occupied) assertFalse(box.toString(),Rect.intersects(box,prior));
                occupied.add(box);
            }
            inspect(child,labels);
        }
    }

    private static void capture(View decor,String name) throws Exception {
        File folder=new File(System.getProperty("reviewScreens","build/reports/collected364/views"));
        assertTrue(folder.isDirectory() || folder.mkdirs());
        var bitmap=Bitmap.createBitmap(decor.getWidth(),decor.getHeight(),Bitmap.Config.ARGB_8888);
        try (var out=new FileOutputStream(new File(folder,name+".png"))) {
            decor.jumpDrawablesToCurrentState();
            decor.draw(new Canvas(bitmap));
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
        } finally {
            bitmap.recycle();
        }
    }
}
