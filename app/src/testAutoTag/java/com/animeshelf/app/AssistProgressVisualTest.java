package com.animeshelf.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static com.animeshelf.app.AssistRecyclerTestUi.*;
import static com.animeshelf.app.AssistReviewTest.*;
import static org.junit.Assert.*;

/** Same adapter, picker and dialog paths as a user session. Fixtures do not need a model or gallery. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class AssistProgressVisualTest {
    private final AssistReviewTest f=new AssistReviewTest();

    @Before public void prepare() throws Exception {
        f.setup();
        long sky=f.db.createTag("蓝天");
        f.store.link("blue_sky",sky);
        var vocabulary=AssistRank.load(f.context);
        int known=vocabulary.stream().filter(it->it.key.equals("blue_sky")).findFirst().orElseThrow().id;
        int novel=vocabulary.stream().filter(it->it.key.equals("kimono")).findFirst().orElseThrow().id;
        int[] details=vocabulary.stream().filter(AssistRank::selectable)
                .filter(it->it.id!=known&&it.id!=novel).mapToInt(it->it.id).limit(48).toArray();
        for(int n=0;n<48;n++){
            File file=new File(f.context.getFilesDir(),"scene-"+n+".png");
            Bitmap tile=Bitmap.createBitmap(112,112,Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(tile);
            canvas.drawColor(new int[]{0xff7699c2,0xff6897a0,0xff8e98bb,0xffb696a4}[n%4]);
            Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
            ink.setColor(0xffffe7ba);
            canvas.drawCircle(22+n*7%70,24+n*3%32,14,ink);
            ink.setColor(0xff465e7e);
            canvas.drawCircle(9,139,51+n%7*4,ink);
            ink.setColor(0xff2b425f);
            canvas.drawCircle(112,138,74-n%5*4,ink);
            try(var out=new FileOutputStream(file)){assertTrue(tile.compress(Bitmap.CompressFormat.PNG,100,out));}
            tile.recycle();
            var image=new Models.MediaItem();
            image.name=file.getName();
            image.path=file.getPath();
            image.uri=Uri.fromFile(file).toString();
            image.width=image.height=112;
            image.mime="image/png";
            image.size=file.length();
            image.dateModified=file.lastModified()/1000;
            image=f.db.getMedia(f.db.upsertMedia(image));
            byte[] raw=new byte[AssistEngine.HARUKA.outputs];
            if(n<33)raw[known]=(byte)(250-n*2);
            raw[novel]=(byte)244;
            raw[details[n]]=(byte)(238-n*2);
            assertTrue(f.store.cache(image,image.name,AssistStore.pack(raw),"fixtures"));
            f.images.add(image);
        }
    }

    @After public void close(){f.stop();}

    private static void draw(String name,View root,int w,int h,boolean dialog)throws Exception{
        for(int pass=0;pass<3;pass++){
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h,dialog?View.MeasureSpec.AT_MOST:View.MeasureSpec.EXACTLY));
            root.layout(0,0,w,root.getMeasuredHeight());
            root.getViewTreeObserver().dispatchOnPreDraw();
        }
        String path=System.getProperty("assistScreens");
        if(path==null)return;
        File output=new File(path,name+".png");
        output.getParentFile().mkdirs();
        Bitmap screen=Bitmap.createBitmap(w,root.getMeasuredHeight(),Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(screen));
        try(var out=new FileOutputStream(output)){assertTrue(screen.compress(Bitmap.CompressFormat.PNG,100,out));}
        screen.recycle();
    }

    private void capture(String key,String theme,int w,int h,boolean data,int sort,boolean confidence)throws Exception{
        f.context.getSharedPreferences("display",0).edit().putString("theme",theme).commit();
        f.context.getSharedPreferences("assist",0).edit().putBoolean("translateModelTags",true)
                .putInt("recommendationSort",sort).putBoolean("showConfidence",confidence)
                .putBoolean("showDataLine",data).putBoolean("recommendationShortcuts",true).commit();
        f.store.ignore(new AssistStore.Ignore(0,"night","夜晚"),true);
        f.store.ignore(new AssistStore.Ignore(0,"city","城市"),true);
        try(var host=f.open()){
            var owner=host.get();
            View root=owner.findViewById(android.R.id.content);
            Rows rows=recommendationRows(root);
            row(rows,"发现新特征");
            settle();
            rows.jump(0,0);
            draw(key+"-start",root,w,h,false);
            View search=root.findViewById(R.id.btnSearch);
            View sortIcon=root.findViewById(R.id.btnSort);
            View menu=description(root,"辅助标注选项");
            assertSame(description(root,"搜索推荐标签"),search);
            assertTrue(search.getRight()<=sortIcon.getLeft());
            assertTrue(sortIcon.getRight()<=menu.getLeft());
            assertTrue(rows.count()>35);
            TextView join=(TextView)description(root,"加入本批，蓝天");
            assertNotNull(join);
            assertEquals("＋",join.getText().toString());
            assertEquals(((View)join.getParent()).getHeight(),join.getHeight());
            root.findViewById(R.id.btnSort).performClick();
            var sortWindow=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
            draw(key+"-sort",sortWindow.getContentView().getRootView(),sortWindow.getWidth(),h,true);
            sortWindow.dismiss();
            var records=AssistNavigationTest.records(owner,"全局忽略",2);
            draw(key+"-records",records.getWindow().getDecorView(),Math.min(w,640),h,true);
            records.dismiss();
            settle();
            rows.jump(16,-8);
            draw(key+"-pinned",root,w,h,false);
            TextView pinned=(TextView)((android.view.ViewGroup)rows.view.getParent()).getChildAt(1);
            assertEquals(View.VISIBLE,pinned.getVisibility());
            assertTrue(pinned.getText().toString().contains("发现新特征"));
            var frame=(android.view.ViewGroup)rows.view.getParent();
            View line=frame.getChildAt(2);
            TextView quick=(TextView)frame.getChildAt(3);
            assertEquals(View.VISIBLE,quick.getVisibility());
            assertEquals("快速核对",quick.getText().toString());
            assertTrue("Quick action must not cover the title",quick.getLeft()>=pinned.getWidth()-pinned.getPaddingEnd());
            assertTrue("Quick action must not cover the progress",quick.getY()+quick.getHeight()<=line.getY());
            assertEquals(View.VISIBLE,line.getVisibility());
            assertTrue(ActivitySmokeTest.text(root,"待核对").isSelected());
            assertTrue(ActivitySmokeTest.text(root,"应用标注").getBottom()>0);
            View first=rows.visible(rows.first()+1);
            assertNotNull(first);
            System.out.println("ASSIST_VIEW "+key+" pinned_px="+pinned.getHeight()+" row_px="+first.getHeight());
            if(!data)return;

            int dialogWidth=Math.min(w,640);
            row(rows,"kimono · ");
            settle();
            View images=dialog().getWindow().getDecorView();
            assertEquals(48,reviewGrid(images).count());
            draw(key+"-preview",images,dialogWidth,h,true);
            var check=(TextView)ActivitySmokeTest.text(images,"核对");
            assertNotNull(check);
            var footer=(SearchWrap)check.getParent();
            assertEquals(3,footer.getChildCount());
            assertSame(footer.getChildAt(2),check);
            assertEquals(footer.getWidth()-footer.getPaddingRight(),check.getRight());
            assertTrue(check.getTop()>=Ui.dp(owner,6));
            assertTrue(check.getTop()>=footer.getChildAt(1).getTop());
            assertEquals(GalleryPalette.of(owner).onFill,check.getCurrentTextColor());
            assertNotNull(ActivitySmokeTest.text(images,"忽略标签"));
            assertNull(ActivitySmokeTest.text(images,"关联标签"));
            assertNull(ActivitySmokeTest.text(images,"新建标签"));
            dialog().dismiss();
            settle();
            row(rows,"蓝天 · ");
            settle();
            View review=dialog().getWindow().getDecorView();
            assertEquals(33,reviewGrid(review).count());
            draw(key+"-review",review,dialogWidth,h,true);
            if(sort==AssistRank.SORT_COUNT){
                var grid=reviewGrid(review).view;
                grid.scrollBy(0,grid.getHeight()/2);
                draw(key+"-middle",review,dialogWidth,h,true);
            }
            action("查看其余图片");
            assertEquals(48,reviewGrid(review).count());
            draw(key+"-appended",review,dialogWidth,h,true);
            dialog().dismiss();
        }
    }

    @Test public void phone()throws Exception{capture("phone","light",390,844,true,AssistRank.SORT_CONFIDENCE,true);}
    @Test public void disabled()throws Exception{capture("off","light",390,844,false,AssistRank.SORT_CONFIDENCE,true);}
    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi")
    public void compactDark()throws Exception{capture("compact","dark",320,640,true,AssistRank.SORT_CONFIDENCE,true);}

    @Test @Config(qualifiers="zh-rCN-w800dp-h1000dp-night-mdpi")
    public void tabletCountWithCustomTheme()throws Exception{
        f.context.getSharedPreferences("display",0).edit().putString(GalleryPalette.PREF,"jade")
                .putString(GalleryTone.PREF,"pine").commit();
        capture("tablet","dark",800,1000,true,AssistRank.SORT_COUNT,false);
    }

    @Test @Config(qualifiers="zh-rCN-w740dp-h390dp-land-notnight-mdpi")
    public void landscapeName()throws Exception{
        capture("land","light",740,390,true,AssistRank.SORT_NAME,true);
    }

    @Test @Config(qualifiers="zh-rCN-w360dp-h760dp-notnight-mdpi")
    public void largeFont()throws Exception{
        RuntimeEnvironment.setFontScale(1.35f);
        try{capture("large","light",360,760,true,AssistRank.SORT_CONFIDENCE,true);}
        finally{RuntimeEnvironment.setFontScale(1f);}
    }
}
