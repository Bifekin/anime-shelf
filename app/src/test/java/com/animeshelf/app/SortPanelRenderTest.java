package com.animeshelf.app;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.PopupWindow;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="zh-rCN-w390dp-h844dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SortPanelRenderTest {
    private static final List<String> FIELDS=List.of("收录时间","修改时间","拍摄时间","拍摄优先","文件名","评分","文件大小","完整路径","自定义排序");

    @Test public void lightPhone() throws Exception {
        media("light-390","original","indigo",true);
    }

    @Test @Config(qualifiers="zh-rCN-w360dp-h800dp-night-mdpi")
    public void darkFstop() throws Exception {
        media("fstop-360","fstop","graphite",false);
    }

    @Test @Config(qualifiers="zh-rCN-w412dp-h840dp-night-mdpi")
    public void customBackgroundAndAccent() throws Exception {
        media("custom-412","#341F36","#ED9ABD",false);
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h568dp-night-mdpi",fontScale=1.5f)
    public void largeFontNarrowPhone() throws Exception {
        media("large-320","charcoal","jade",false);
    }

    @Test @Config(qualifiers="zh-rCN-w720dp-h320dp-land-night-mdpi")
    public void shortLandscape() throws Exception {
        media("landscape","fstop","graphite",false);
    }

    @Test @Config(qualifiers="zh-rCN-w1024dp-h768dp-land-notnight-mdpi")
    public void tabletAndAlbumCategories() throws Exception {
        media("tablet","warm","jade",true);
        try (var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            Activity a=host.get();
            Ui.prepare(a);
            var popup=ToolbarChoices.sort(a,anchor(a),"album",new String[]{"name","created","count"},
                    new String[]{"名称","创建时间","媒体数量"},true,()->{});
            try {
                var root=popupFrame(a,popup,"album");
                assertTrue(radio(root,"名称").isChecked());
                assertTrue(text(root,"名称").getWidth()<text(root,"媒体数量").getWidth());
                assertNull(ActivitySmokeTest.text(root,"显示分组"));
            } finally { popup.dismiss(); }
        }
    }

    @Test public void groupSortingFitsTheWidestRow() throws Exception {
        groupMenus("phone");
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h568dp-night-mdpi",fontScale=1.5f)
    public void groupSortingWrapsAtLargeFont() throws Exception {
        groupMenus("large");
    }

    private static void groupMenus(String mode) throws Exception {
        try (var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            Activity a=host.get();
            Ui.prepare(a);
            View button=anchor(a);
            groupMenu(a,button,mode,"rating",new String[]{"rating","count"},
                    new String[]{"星级","媒体数量"});
            groupMenu(a,button,mode,"album",new String[]{"name","created","count"},
                    new String[]{"名称","创建时间","媒体文件数量"});
            groupMenu(a,button,mode,"folder",new String[]{"name","modified","count","custom"},
                    new String[]{"名称","修改时间","媒体文件数量","自定义排序"});
            groupMenu(a,button,mode,"tag",new String[]{"name","count","created","custom"},
                    new String[]{"名称","媒体文件数量","创建时间","自定义排序"});
        }
    }

    private static void groupMenu(Activity a,View anchor,String mode,String category,
                                  String[] keys,String[] labels) throws Exception {
        var popup=ToolbarChoices.sort(a,anchor,category,keys,labels,true,()->{});
        try {
            var root=popupFrame(a,popup,"group-"+mode+"-"+category);
            var body=root.getChildAt(0);
            int end=bounds(radio(root,"降序")).right;
            for(String label:labels)end=Math.max(end,bounds(radio(root,label)).right);
            assertEquals(category,body.getPaddingRight(),bounds(body).right-end);
            assertEquals(body.getPaddingLeft(),bounds(radio(root,labels[0])).left-bounds(body).left);
            Rect ascending=bounds(radio(root,"升序"));
            assertEquals(ascending.top,bounds(radio(root,"降序")).top);
            int captionY=bounds(text(root,a.getString(R.string.sf_direction))).centerY();
            assertTrue(ascending.top<=captionY&&captionY<ascending.bottom);
        } finally { popup.dismiss(); }
    }

    private static View anchor(Activity a) {
        var button=Ui.button(a,"排序");
        a.setContentView(button,new ViewGroup.LayoutParams(48,48));
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        return button;
    }

    private static void media(String name,String tone,String accent,boolean light) throws Exception {
        new ActivitySmokeTest().setup();
        try (var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            Activity a=host.get();
            a.getSharedPreferences("display",0).edit().clear().putString(GalleryTone.PREF,tone)
                    .putString(GalleryPalette.PREF,accent).commit();
            Ui.prepare(a);
            assertEquals(light,Ui.isLight(a));
            assertEquals(tone,GalleryTone.of(a).key);
            assertEquals(accent,GalleryPalette.of(a).key);
            var popup=DisplayOptions.show(a,anchor(a),new LibraryQuery(),()->{});
            try {
                TaskUi.interactionWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
                var root=popupFrame(a,popup,name);
                assertTrue(text(root,"排序方式").isAccessibilityHeading());
                checkFields(root,"修改时间","降序","按日");
                assertTrue(radio(root,"收录时间").performClick());
                popupFrame(a,popup,name+"-collected");
                checkFields(root,"收录时间","降序","按日");
                assertTrue(radio(root,"文件名").performClick());
                assertTrue(popup.isShowing());
                popupFrame(a,popup,name+"-filename");
                checkFields(root,"文件名","升序","前 1 字");
            } finally { popup.dismiss(); }
        }
    }

    private static void checkFields(View root,String active,String direction,String unit) {
        for (String label:FIELDS) assertEquals(label,active.equals(label),radio(root,label).isChecked());
        var selected=radio(root,active);
        var rating=radio(root,"评分");
        assertTrue(rating.getWidth()<text(root,"自定义排序").getWidth());
        assertTrue(rating.getWidth()<root.getWidth()/2);
        var asc=radio(root,"升序");
        var desc=radio(root,"降序");
        assertTrue(asc.getLeft()<desc.getLeft());
        assertEquals("升序".equals(direction),asc.isChecked());
        assertEquals("降序".equals(direction),desc.isChecked());
        var arrow=radio(root,direction);
        assertTrue(selected.getTextSize()>arrow.getTextSize());
        int fill=face(selected);
        assertNotEquals("Current sort needs its own fill",face(rating),fill);
        assertNotEquals("Direction should not compete with the field",face(arrow),fill);
        assertTrue("Selected field contrast",ColorUtils.calculateContrast(selected.getCurrentTextColor(),fill)>=4.5);
        var grouping=(CheckBox)text(root,"显示分组");
        var local=(CheckBox)text(root,"仅在当前界面生效");
        assertNotNull(grouping.getButtonDrawable());
        assertNotNull(local.getButtonDrawable());
        assertTrue(grouping.isChecked());
        assertTrue(text(root,unit).isEnabled());
        assertTrue(bounds(grouping).bottom<=bounds(local).top);
        assertTrue(bounds(text(root,unit)).bottom<=bounds(local).top);
    }

    private static int face(TextView button) {
        // Sample the rendered background without the glyph, border or ripple transition.
        Bitmap bitmap=Bitmap.createBitmap(button.getWidth(),button.getHeight(),Bitmap.Config.ARGB_8888);
        try {
            bitmap.eraseColor(GalleryTone.of(button.getContext()).card);
            button.getBackground().draw(new Canvas(bitmap));
            return bitmap.getPixel(bitmap.getWidth()/2,bitmap.getHeight()/2);
        } finally { bitmap.recycle(); }
    }

    private static ScrollView popupFrame(Activity a,PopupWindow popup,String name) throws Exception {
        var root=(ScrollView)popup.getContentView();
        int width=popup.getWidth();
        int maxHeight=a.getResources().getDisplayMetrics().heightPixels-Ui.dp(a,96);
        if (popup.getHeight()>0) maxHeight=Math.min(maxHeight,popup.getHeight());
        assertTrue(width<=a.getResources().getDisplayMetrics().widthPixels-Ui.dp(a,16));
        root.scrollTo(0,0);
        layout(root,width,maxHeight);
        capture(root,name);
        inspect(root.getChildAt(0),new ArrayList<>());
        if (root.canScrollVertically(1)) {
            root.scrollTo(0,root.getChildAt(0).getHeight());
            assertTrue(root.getScrollY()>0);
            assertFalse(root.canScrollVertically(1));
            capture(root,name+"-bottom");
            var last=ActivitySmokeTest.text(root,"仅在当前界面生效");
            if (last!=null) {
                Rect viewport=bounds(root);
                assertTrue(viewport.contains(bounds(last)));
            }
            root.scrollTo(0,0);
        }
        return root;
    }

    @Test public void searchSortWithEightPrefixes() throws Exception {
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();
            a.showFilters(SearchDraft.DISPLAY);
            View card=a.panel.sheet.findViewById(android.R.id.content).findViewWithTag("filterCard");
            View frame=(View)card.getParent();
            card.findViewWithTag("sort:collected").performClick();
            card.findViewWithTag("group:week").performClick();
            layout(frame,390,780);
            assertTrue(((RadioButton)card.findViewWithTag("sort:collected")).isChecked());
            capture(card,"search-collected");
            card.findViewWithTag("sort:name").performClick();
            card.findViewWithTag("group:bySort").performClick();
            card.findViewWithTag("prefix:8").performClick();
            layout(frame,390,780);
            assertTrue(((RadioButton)card.findViewWithTag("prefix:8")).isChecked());
            capture(card,"search-filename");
            a.panel.dismiss();
        }
    }

    @Test public void managedSearchKeepsPrefixInDraftUntilApply() throws Exception {
        try (var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            Activity a=host.get();
            Ui.prepare(a);
            LibraryQuery original=new LibraryQuery();
            original.sort="modified";
            original.grouping="day";
            LibraryQuery[] applied={null};
            new SessionSort(a,original,q->applied[0]=q,()->fail("unexpected custom order"));
            var dialog=(AlertDialog)ShadowDialog.getLatestDialog();
            try {
                View decor=dialog.getWindow().getDecorView();
                int width=a.getResources().getDisplayMetrics().widthPixels;
                int height=a.getResources().getDisplayMetrics().heightPixels-Ui.dp(a,48);
                layout(decor,width,height);
                capture(decor,"session");
                decor.findViewWithTag("sort:collected").performClick();
                layout(decor,width,height);
                assertTrue(decor.findViewWithTag("sort:collected").isSelected());
                assertEquals("modified",original.sort);
                capture(decor,"session-collected");
                View filename=decor.findViewWithTag("sort:name");
                assertNotNull(filename);
                assertTrue(filename.performClick());
                layout(decor,width,height);
                assertTrue(filename.isSelected());
                View last=decor.findViewWithTag("prefix:8");
                assertTrue(last.isShown());
                assertTrue(last.performClick());
                layout(decor,width,height);
                assertTrue(last.isSelected());
                assertEquals("modified",original.sort);
                assertNull(applied[0]);
                capture(decor,"session-filename");
                assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                assertNotNull(applied[0]);
                assertEquals("name",applied[0].sort);
                assertEquals(8,applied[0].namePrefixChars);
            } finally { dialog.dismiss(); }
        }
    }

    @Test public void threeIndependentTimesInDetailsAndUnknownCapture() throws Exception {
        var fixture=new LibraryDatabaseTest();
        fixture.setup();
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity a=host.get();
            Ui.prepare(a);
            var item=fixture.media("星空.png");
            var pixels=Bitmap.createBitmap(item.width,item.height,Bitmap.Config.ARGB_8888);
            try(var out=new FileOutputStream(item.path)){
                pixels.eraseColor(0xff27345e);
                assertTrue(pixels.compress(Bitmap.CompressFormat.PNG,100,out));
            }finally{pixels.recycle();}
            long collected=1672531200000L,modified=1719792000000L,taken=1627776000000L;
            fixture.db.getWritableDatabase().execSQL(
                    "UPDATE media SET size=?,date_collected=?,date_modified=?,date_taken=? WHERE id=?",
                    new Object[]{new File(item.path).length(),collected,modified,taken,item.id});
            item=fixture.db.getMedia(item.id);
            var details=MediaDetails.read(a,fixture.db,item);
            assertTrue(details.basic.contains("收录时间："+Ui.operationTime(collected)));
            assertTrue(details.basic.contains("修改时间："+Ui.operationTime(modified)));
            assertTrue(details.basic.contains("拍摄时间："+Ui.operationTime(taken)));
            assertFalse(details.advancedRows.stream().anyMatch(row->"date_taken".equals(row.key)));
            details.show(a);
            var dialog=(AlertDialog)ShadowDialog.getLatestDialog();
            try{
                View decor=dialog.getWindow().getDecorView();
                layout(decor,390,780);
                for(String key:List.of("collected","modified","date_taken"))
                    assertTrue(decor.findViewWithTag("detail_row_"+key).isShown());
                capture(decor,"details");
            }finally{dialog.dismiss();}
            item.dateTaken=0;
            var unknown=MediaDetails.read(a,fixture.db,item);
            assertTrue(unknown.basic.contains("拍摄时间："+a.getString(R.string.common_unknown)));
        }finally{fixture.close();}
    }

    private static TextView text(View root,String label) {
        var view=(TextView)ActivitySmokeTest.text(root,label);
        assertNotNull(label,view);
        assertTrue(label,view.isShown());
        return view;
    }

    private static RadioButton radio(View root,String label) {
        var button=(RadioButton)text(root,label);
        assertNull(label,button.getButtonDrawable());
        assertEquals(label,button.isSelected(),button.isChecked());
        return button;
    }

    private static Rect bounds(View v) {
        int[] xy=new int[2];
        v.getLocationInWindow(xy);
        return new Rect(xy[0],xy[1],xy[0]+v.getWidth(),xy[1]+v.getHeight());
    }

    private static void inspect(View v,List<TextView> seen) {
        if (v.getVisibility()!=View.VISIBLE) return;
        if (v instanceof TextView t && t.length()>0) {
            String label=t.getText().toString();
            var layout=t.getLayout();
            assertNotNull(label,layout);
            assertTrue(label,layout.getHeight()<=t.getHeight()-t.getCompoundPaddingTop()-t.getCompoundPaddingBottom());
            for (int line=0;line<layout.getLineCount();line++) {
                assertEquals(label,0,layout.getEllipsisCount(line));
                assertTrue(label,layout.getLineMax(line)<=t.getWidth()-t.getCompoundPaddingLeft()-t.getCompoundPaddingRight()+1);
            }
            Rect box=bounds(t);
            assertTrue(label,bounds((View)t.getParent()).contains(box));
            for (TextView prior:seen)
                assertFalse(label+" overlaps "+prior.getText(),Rect.intersects(box,bounds(prior)));
            seen.add(t);
        }
        if (v instanceof ViewGroup g)
            for (int i=0;i<g.getChildCount();i++) inspect(g.getChildAt(i),seen);
    }

    private static void layout(View root,int width,int maxHeight) {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxHeight,View.MeasureSpec.AT_MOST));
        root.layout(0,0,width,root.getMeasuredHeight());
        root.getViewTreeObserver().dispatchOnPreDraw();
        assertTrue(root.getHeight()>0 && root.getHeight()<=maxHeight);
    }

    private static void capture(View root,String name) throws Exception {
        File directory=new File("build/reports/collected364");
        assertTrue(directory.isDirectory() || directory.mkdirs());
        var bitmap=Bitmap.createBitmap(root.getWidth(),root.getHeight(),Bitmap.Config.ARGB_8888);
        try (var out=new FileOutputStream(new File(directory,name+".png"))) {
            root.jumpDrawablesToCurrentState();
            var canvas=new Canvas(bitmap);
            if (root instanceof ScrollView scroll) {
                canvas.drawColor(GalleryTone.of(root.getContext()).card);
                canvas.translate(0,-scroll.getScrollY());
                scroll.getChildAt(0).draw(canvas);
            } else root.draw(canvas);
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
        } finally { bitmap.recycle(); }
    }
}
