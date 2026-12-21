package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import java.io.File;
import java.io.FileOutputStream;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;

import static com.animeshelf.app.AssistRecyclerTestUi.*;
import static com.animeshelf.app.AssistReviewTest.*;
import static org.junit.Assert.*;

/** Synthetic local files and precomputed scores, never a device gallery or a model invocation. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class PersonalSourceVisualTest {
    private final AssistProgressVisualTest scene=new AssistProgressVisualTest();
    private AssistReviewTest f;
    private long sky,style;
    private int width,height;
    private String prefix;

    @Before public void prepare()throws Exception{
        scene.prepare();
        f=ReflectionHelpers.getField(scene,"f");
        sky=f.db.createTag("蓝天");
        style=f.db.createTag("和风穿搭");
        f.store.link("kimono",f.db.createTag("和服"));
        // The two examples are outside the selection. Both share a strong kimono feature
        // but differ in the other features, so they are distinct after near-duplicate filtering.
        for(int i=0;i<2;i++){
            long media=f.images.remove(f.images.size()-1).id;
            f.db.addTagToMedia(media,sky,"MANUAL",1);
            f.db.addTagToMedia(media,style,"MANUAL",1);
        }
        assertEquals(2,PersonalSettings.save(f.store,List.of(sky,style),true,0));
    }

    @After public void close(){scene.close();}

    private View capture(String name,View root,boolean panel)throws Exception{
        settle();
        int w=width,h=height,mode=View.MeasureSpec.EXACTLY;
        if(panel){
            assertTrue(dialog().isShowing());
            var params=dialog().getWindow().getAttributes();
            if(params.width>0)w=Math.min(w,params.width);
            if(params.height>0)h=Math.min(h,params.height);
            if(params.height==ViewGroup.LayoutParams.WRAP_CONTENT)mode=View.MeasureSpec.AT_MOST;
        }
        for(int pass=0;pass<3;pass++){
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,mode));
            root.layout(0,0,w,root.getMeasuredHeight());
            root.getViewTreeObserver().dispatchOnPreDraw();
        }
        assertTrue(name,root.getHeight()>0&&root.getHeight()<=height);
        File output=new File(System.getProperty("assistScreens","build/personal-323"),
                "source-"+prefix+"-"+name+".png");
        output.getParentFile().mkdirs();
        Bitmap bitmap=Bitmap.createBitmap(w,root.getHeight(),Bitmap.Config.ARGB_8888);
        try(var stream=new FileOutputStream(output)){
            root.draw(new Canvas(bitmap));
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,stream));
        }finally{bitmap.recycle();}
        return root;
    }

    private static AssistRecommendationAdapter.Line line(Rows rows,String label){
        for(var entry:rows.adapter.lines())if(entry.text().startsWith(label+" · "))return entry;
        return null;
    }

    private void exercise(String key,int w,int h,String theme)throws Exception{
        prefix=key;width=w;height=h;
        f.context.getSharedPreferences("display",0).edit().putString("theme",theme).commit();
        f.context.getSharedPreferences("assist",0).edit().putBoolean("showConfidence",true)
                .putInt("recommendationSort",AssistRank.SORT_CONFIDENCE).putBoolean("showDataLine",true)
                .putBoolean("recommendationShortcuts",true).commit();
        try(var host=f.open()){
            var owner=host.get();
            View root=owner.findViewById(android.R.id.content);
            Rows rows=recommendationRows(root);
            var mixed=owner.currentResult().known.stream().filter(row->row.tag==sky).findFirst().orElseThrow();
            var model=mixed.filtered(AssistHomeState.MODEL);
            var personal=mixed.filtered(AssistHomeState.PERSONAL);
            assertNotNull(model);
            assertNotNull(personal);
            assertEquals(33,model.scores.size());
            assertTrue(personal.scores.size()+model.scores.size()>mixed.scores.size());
            assertTrue(mixed.scores.size()>model.scores.size());
            assertTrue(mixed.scores.size()>personal.scores.size());
            capture("all",root,false);
            assertTrue(line(rows,"蓝天").text().contains("混合"));
            assertNull(line(rows,"和风穿搭").score());
            assertNotNull(line(rows,"和风穿搭").extra());
            assertNotNull(line(rows,"和服").score());

            row(rows,"蓝天");
            settle();
            var full=dialog();
            assertTrue(containing(full.getWindow().getDecorView(),"查看推荐依据").performClick());
            settle();
            var evidence=dialog();
            var basis=capture("basis",evidence.getWindow().getDecorView(),true);
            int overlap=model.scores.size()+personal.scores.size()-mixed.scores.size();
            assertNotNull(containing(basis,"重合 "+overlap));
            assertNotNull(containing(basis,"（33 张）"));
            evidence.dismiss();
            full.dismiss();
            settle();

            AssistQuickVisualTest.popupAction(description(root,"推荐来源，全部来源"),"模型推荐");
            capture("model",root,false);
            assertEquals(AssistHomeState.MODEL,owner.stateHolder().home.source);
            assertTrue(line(rows,"蓝天").text().contains("33/46"));
            assertNull(line(rows,"和风穿搭"));
            assertNotNull(line(rows,"和服"));

            AssistQuickVisualTest.popupAction(description(root,"推荐来源，模型推荐"),"个性化");
            capture("personal",root,false);
            assertEquals(AssistHomeState.PERSONAL,owner.stateHolder().home.source);
            assertTrue(line(rows,"蓝天").text().contains(personal.scores.size()+"/46"));
            assertNull(line(rows,"和服"));
            assertNotNull(line(rows,"和风穿搭"));

            View quick=description(root,"推荐标签，快速核对，2 项");
            assertNotNull(quick);
            assertTrue(quick.performClick());
            settle();
            var panel=capture("quick",dialog().getWindow().getDecorView(),true);
            assertNotNull(containing(panel,"快速核对"));
            assertEquals(personal.scores.size(),reviewGrid(panel).count());
            dialog().dismiss();
            settle();

            row(rows,"和风穿搭");
            settle();
            panel=capture("detail",dialog().getWindow().getDecorView(),true);
            assertNotNull(containing(panel,"和风穿搭"));
            assertEquals(personal.scores.size(),reviewGrid(panel).count());
            assertTrue(reviewGrid(panel).tap(0));
            action("加入本批");
            var selected=owner.stateHolder().staged.get("t"+style);
            assertNotNull(selected);
            assertEquals(personal.scores.size()-1,selected.images.size());
            assertTrue(selected.sources.isEmpty());
            for(int i=0;i<selected.images.size();i++)
                assertEquals(AssistStore.Confirmation.PERSONAL,selected.decision(i));

            host.pause().stop();
            assertEquals(1,PersonalSettings.save(f.store,List.of(sky),false,null));
            host.restart();
            owner.onActivityResult(AssistActivity.MAPPING,Activity.RESULT_OK,null);
            host.resume().visible();
            capture("return",root,false);
            assertEquals(AssistHomeState.PERSONAL,owner.stateHolder().home.source);
            assertNull(line(rows,"蓝天"));
            assertEquals(selected.images.size(),owner.stateHolder().staged.get("t"+style).images.size());
            assertFalse(owner.stateHolder().libraryChanged);
            assertTrue(f.store.tagsFor(f.images.get(0).id,false).isEmpty());
        }
    }

    @Test public void phone()throws Exception{exercise("phone",390,844,"light");}

    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi")
    public void compactLarge()throws Exception{
        RuntimeEnvironment.setFontScale(1.3f);
        exercise("compact",320,640,"dark");
    }

    @Test @Config(qualifiers="zh-rCN-w740dp-h390dp-land-night-mdpi")
    public void landscape()throws Exception{exercise("landscape",740,390,"dark");}

    @Test @Config(qualifiers="zh-rCN-w800dp-h1000dp-notnight-mdpi")
    public void tablet()throws Exception{exercise("tablet",800,1000,"light");}
}
