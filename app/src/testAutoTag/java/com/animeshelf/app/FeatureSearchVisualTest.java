package com.animeshelf.app;

import android.graphics.*;
import android.net.Uri;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.util.ReflectionHelpers;
import static com.animeshelf.app.GlobalSearch.Category.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class FeatureSearchVisualTest {
    final FeatureSearchTest f=new FeatureSearchTest();
    @Before public void start()throws Exception{
        f.start();f.media(9);
        for(int i=1;i<=9;i++){
            var image=Bitmap.createBitmap(180,220,Bitmap.Config.ARGB_8888);
            var canvas=new Canvas(image);
            canvas.drawColor(Color.HSVToColor(new float[]{170+i*12,.35f,.80f}));
            var paint=new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(0x60ffffff);canvas.drawCircle(20*i,98,62,paint);
            var file=new File(f.fixture.context.getCacheDir(),"swatch"+i+".png");
            try(var out=new FileOutputStream(file)){image.compress(Bitmap.CompressFormat.PNG,100,out);}
            image.recycle();
            f.sql.execSQL("UPDATE media SET uri=?,width=180,height=220 WHERE id="+i,new Object[]{Uri.fromFile(file).toString()});
        }
        f.recognize(1,5,61);
        long tag=f.fixture.db.createTag("蓝发");
        for(long id:new long[]{1,6,7})f.fixture.db.addTagToMedia(id,tag,"MANUAL",1);
    }
    @After public void close()throws IOException{ThemeSpec.defaults().save(f.fixture.context);ThemeImages.trim();f.close();}
    void capture(String key,View root,int w,int h)throws Exception{
        for(int i=0;i<2;i++){
            AssistReviewTest.settle();
            GalleryInteractionTest.layout(root,w,h);
            root.getViewTreeObserver().dispatchOnPreDraw();
        }
        draw(key,root,w,h);
    }
    private void draw(String key,View root,int w,int h)throws IOException{
        // Do not drain the looper here. That would replace the in-progress state with the final grid.
        root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
        root.layout(0,0,w,h);
        var bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(bitmap));
        var file=new File("build/feature-search/"+key+".png");
        file.getParentFile().mkdirs();
        try(var out=new FileOutputStream(file)){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));}
        finally{bitmap.recycle();}
    }
    @Test public void entityOnlyMatchTabExposesJustTheRequestedGroupAndAddReturnsToMedia()throws Exception{
        long tag=f.fixture.db.createTag("核对成员");
        f.fixture.db.addTagToMedia(7L,tag,"MANUAL",1);
        var groups=new TagGroups(f.fixture.db);
        long group=groups.create("只查标签组");groups.add(group,tag);
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();
            PagedGrid pager=ReflectionHelpers.getField(a,"pager");
            LinearLayout tabs=ReflectionHelpers.getField(a,"tabs");
            LinearLayout list=ReflectionHelpers.getField(a,"list");
            java.util.concurrent.ExecutorService reports=ReflectionHelpers.getField(a,"reportWorker");
            a.apply(f.request("只查标签组",GROUPS));
            pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
            AssistReviewTest.settle();
            assertEquals(0,pager.rawSearchCount());
            tabs.findViewWithTag("page:matches").performClick();
            reports.submit(()->{}).get(15,TimeUnit.SECONDS);
            AssistReviewTest.settle();
            SearchEvidence.Summary shown=ReflectionHelpers.getField(a,"summary");
            assertNotNull(shown);assertEquals(1,shown.candidates().size());
            assertEquals("tagGroup:"+group,shown.candidates().get(0).key());
            assertEquals(2,list.getChildCount());
            var row=(ViewGroup)list.getChildAt(1);
            row.getChildAt(row.getChildCount()-1).performClick();
            pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
            AssistReviewTest.settle();
            assertEquals(Integer.valueOf(0),ReflectionHelpers.getField(a,"tab"));
            assertEquals(1,pager.rawSearchCount());
            assertTrue(pager.hasSearchId(7L));
        }
    }
    @Test public void darkNarrow()throws Exception{exercise("dark",360,800);}
    @Test @Config(qualifiers="zh-rCN-w740dp-h360dp-land-mdpi")
    public void lightLandscape()throws Exception{exercise("light",740,360);}
    void exercise(String theme,int width,int height)throws Exception{
        boolean light=theme.equals("light");
        var context=f.fixture.context;
        context.getSharedPreferences("display",0).edit().putString("theme",theme).commit();
        if(!light){
            var style=ThemeSpec.defaults();style.enabled=true;style.opacity=65;
            style.background=ThemeImages.importImage(context,Uri.fromFile(new File(context.getCacheDir(),"swatch1.png")));
            style.save(context);
        }
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();
            View root=a.findViewById(android.R.id.content);
            var metrics=root.getResources().getDisplayMetrics();
            float old=metrics.scaledDensity;
            if(light)metrics.scaledDensity=1.3f*metrics.density;
            try{
                PagedGrid pager=ReflectionHelpers.getField(a,"pager");
                var q=f.request("蓝发",MODEL_FEATURES);
                var update=pager.searchProgress;
                pager.searchProgress=value->{
                    update.accept(value);
                    if(value.startsWith("正在准备模型特征索引")){
                        try{draw(theme+"-building",root,width,height);}
                        catch(IOException e){throw new AssertionError(e);}
                    }
                };
                a.apply(q);
                TextView status=ReflectionHelpers.getField(a,"status");
                pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                capture(theme+"-model",root,width,height);
                assertEquals(status.getText().toString(),5,pager.rawSearchCount());
                a.showFilters(SearchDraft.FIELDS);
                capture(theme+"-fields",a.panel.sheet.findViewById(android.R.id.content),width,height);
                a.panel.dismiss();
                q.fields.add(TAGS);
                q.ascending=true;
                a.apply(q);pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
                capture(theme+"-mixed",root,width,height);
                assertEquals(status.getText().toString(),7,pager.rawSearchCount());
                LinearLayout suggestions=ReflectionHelpers.getField(a,"suggestions");
                View modelHint=suggestions.findViewWithTag("hint:model");
                assertNotNull(modelHint);
                assertEquals(1,((ViewGroup)modelHint).getChildCount());
                assertEquals("模型 · 精确 5",((TextView)((ViewGroup)modelHint).getChildAt(0)).getText().toString());
                SearchEvidence evidence=ReflectionHelpers.callInstanceMethod(a,"evidence");
                String why=evidence.explain(1,f.stop);
                assertTrue(why,why.contains("blue_hair")&&why.contains("标签和别名"));
                LinearLayout tabs=ReflectionHelpers.getField(a,"tabs");
                assertEquals(5,tabs.getChildCount());
                ((ViewGroup)modelHint).getChildAt(0).performClick();
                java.util.concurrent.ExecutorService reports=ReflectionHelpers.getField(a,"reportWorker");
                reports.submit(()->{}).get(15,TimeUnit.SECONDS);AssistReviewTest.settle();
                reports.submit(()->{}).get(15,TimeUnit.SECONDS);AssistReviewTest.settle();
                capture(theme+"-matches",root,width,height);
                assertNotNull(ReflectionHelpers.getField(a,"summary"));
                tabs.findViewWithTag("page:all").performClick();
                assertNotNull(suggestions.findViewWithTag("hint:model"));
                var cached=ReflectionHelpers.getField(a,"summary");
                for(int turn=0;turn<20;turn++){
                    tabs.findViewWithTag("page:matches").performClick();
                    assertSame(cached,ReflectionHelpers.getField(a,"summary"));
                    tabs.findViewWithTag("page:all").performClick();
                }
                assertSame(evidence,ReflectionHelpers.callInstanceMethod(a,"evidence"));
                a.showFilters(SearchDraft.COMMON);
                View choices=a.panel.sheet.findViewById(android.R.id.content);
                CheckBox selected=choices.findViewWithTag("rating:3");
                var bg=selected.getBackground();int color=selected.getCurrentTextColor();
                for(int i=0;i<20;i++)choices.findViewWithTag(i%2==0?"stack:none":"stack:cover").performClick();
                assertSame(bg,selected.getBackground());assertEquals(color,selected.getCurrentTextColor());assertTrue(selected.isChecked());
                capture(theme+"-radio",choices,width,height);
                a.panel.dismiss();
                var none=f.request("没有这个特征的词",MODEL_FEATURES);a.apply(none);
                pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
                assertNull(suggestions.findViewWithTag("hint:model"));
                capture(theme+"-empty",root,width,height);
                tabs.findViewWithTag("page:matches").performClick();
                reports.submit(()->{}).get(15,TimeUnit.SECONDS);
                capture(theme+"-more",root,width,height);
                assertNull(ActivitySmokeTest.text(root,"按媒体属性查看图片"));

                // Fallback notice visual check ("白" has exact role shiro, absent locally; add a white-contains feature on media 8)
                int whiteContains=findFirstContains("白");
                f.recognize(8,8,whiteContains);
                LibrarySchema.bumpLibraryRevision(f.sql);
                tabs.findViewWithTag("page:all").performClick();
                var fbQuery=f.request("白",MODEL_FEATURES);
                a.apply(fbQuery);
                pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                assertEquals(1,pager.rawSearchCount());
                assertTrue(status.getText().toString(),status.getText().toString().contains(FeatureSearch.FALLBACK_NOTICE));
                capture(theme+"-fallback",root,width,height);

                // Broad multi-page visual check ("蓝" across 45 local features -> Match page shows >40 features + "显示更多")
                var blueIds=findContainsIds("蓝",45);
                for(int i=10;i<55;i++){
                    // Use a readable local fixture for the visible thumbnails as well as model scores.
                    File swatch=new File(context.getCacheDir(),"swatch"+i+".png");
                    java.nio.file.Files.copy(new File(context.getCacheDir(),"swatch"+(i%9+1)+".png").toPath(),
                            swatch.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    f.sql.execSQL("INSERT INTO media(id,uri,name,size,date_modified,width,height) VALUES(?,?,?,?,?,180,220)",
                            new Object[]{i,Uri.fromFile(swatch).toString(),swatch.getName(),swatch.length(),i});
                    f.recognize(i,i,blueIds.get(i-10));
                }
                LibrarySchema.bumpLibraryRevision(f.sql);
                var broad=f.request("蓝",MODEL_FEATURES);
                a.apply(broad);
                pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                assertTrue(pager.rawSearchCount()>=45);
                capture(theme+"-broad",root,width,height);
                tabs.findViewWithTag("page:matches").performClick();
                reports.submit(()->{}).get(15,TimeUnit.SECONDS);AssistReviewTest.settle();
                reports.submit(()->{}).get(15,TimeUnit.SECONDS);AssistReviewTest.settle();
                capture(theme+"-broad-matches",root,width,height);
            }finally{metrics.scaledDensity=old;}
        }
    }

    private int findFirstContains(String term){
        return f.lex.findContains(term,f.stop)[0];
    }
    private java.util.List<Integer> findContainsIds(String term,int count){
        int[] ids=f.lex.find(term,f.stop).ids();
        var out=new java.util.ArrayList<Integer>(count);
        for(int i=0;i<Math.min(count,ids.length);i++)out.add(ids[i]);
        return out;
    }

    @Test public void rapidTypingAndClearNeverBackfillsStaleResults()throws Exception{
        var blueIds=findContainsIds("蓝",20);
        for(int i=1;i<=9;i++)f.recognize(i,i,blueIds.get(i));
        f.recognize(1,2,61); // exact 蓝发
        LibrarySchema.bumpLibraryRevision(f.sql);
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();
            PagedGrid pager=ReflectionHelpers.getField(a,"pager");
            TextView status=ReflectionHelpers.getField(a,"status");
            var q1=f.request("蓝",MODEL_FEATURES);
            var q2=f.request("蓝发",MODEL_FEATURES);
            var q3=f.request("",MODEL_FEATURES);
            a.apply(q1);
            a.apply(q2);
            a.apply(q3);
            pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals("",((SearchSpec)ReflectionHelpers.getField(a,"spec")).term);
            // Final state after clearing term must not show stale results from "蓝" or "蓝发"
            assertFalse(status.getText().toString().contains("2 张"));
            // Now rapid switch: 蓝 -> 蓝发 (final valid query is 蓝发 -> exactly 2 images!)
            a.apply(q1);
            a.apply(q2);
            pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(2,pager.rawSearchCount());
        }
    }

    @Test public void scrollingAllResultsDoesNotStallCategoryTabs()throws Exception{
        long albumId=f.fixture.db.createAlbum("蓝发精选",null,false,null);
        f.fixture.db.addToAlbum(albumId,java.util.List.of(1L));
        f.sql.execSQL("UPDATE media SET volume='primary',relative_path='Pictures/蓝发',folder_key='Pictures/蓝发',path='/storage/emulated/0/Pictures/蓝发/1.jpg' WHERE id=1");
        LibrarySchema.bumpLibraryRevision(f.sql);
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();
            PagedGrid pager=ReflectionHelpers.getField(a,"pager");
            java.util.concurrent.ExecutorService hints=ReflectionHelpers.getField(a,"hints");
            TextView status=ReflectionHelpers.getField(a,"status");
            LinearLayout tabs=ReflectionHelpers.getField(a,"tabs");
            LinearLayout list=ReflectionHelpers.getField(a,"list");
            LinearLayout suggestions=ReflectionHelpers.getField(a,"suggestions");
            androidx.recyclerview.widget.RecyclerView grid=ReflectionHelpers.getField(a,"grid");

            var q=f.request("蓝发",TAGS,MODEL_FEATURES);
            a.apply(q);
            pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
            hints.submit(()->{}).get(15,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            tabs.findViewWithTag("page:tags").performClick();
            hints.submit(()->{}).get(15,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals("候选 1",status.getText().toString());
            assertEquals(1,list.getChildCount());

            tabs.findViewWithTag("page:all").performClick();
            hints.submit(()->{}).get(15,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            ReflectionHelpers.callInstanceMethod(grid,"dispatchOnScrollStateChanged",
                    ReflectionHelpers.ClassParameter.from(int.class,androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_DRAGGING));
            assertEquals(Boolean.TRUE,ReflectionHelpers.getField(a,"scrolled"));

            tabs.findViewWithTag("page:tags").performClick();
            hints.submit(()->{}).get(15,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals("候选 1",status.getText().toString());
            assertEquals(1,list.getChildCount());

            var allFields=f.request("蓝发",GlobalSearch.Category.regular().toArray(new GlobalSearch.Category[0]));
            allFields.fields.add(MODEL_FEATURES);
            a.apply(allFields);
            pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
            hints.submit(()->{}).get(15,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            ReflectionHelpers.callInstanceMethod(grid,"dispatchOnScrollStateChanged",
                    ReflectionHelpers.ClassParameter.from(int.class,androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_DRAGGING));
            assertEquals(Boolean.TRUE,ReflectionHelpers.getField(a,"scrolled"));

            tabs.findViewWithTag("page:albums").performClick();
            hints.submit(()->{}).get(15,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals("候选 1",status.getText().toString());
            assertEquals(1,list.getChildCount());

            tabs.findViewWithTag("page:folders").performClick();
            hints.submit(()->{}).get(15,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals("候选 1",status.getText().toString());
            assertEquals(1,list.getChildCount());

            tabs.findViewWithTag("page:all").performClick();
            hints.submit(()->{}).get(15,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(0,suggestions.getChildCount());
        }
    }

    @Test public void degradedMixedSearchShowsNoticeAndOrdinaryResultsWithoutModelChip()throws Exception{
        f.sql.execSQL("UPDATE "+f.store.engine.table+" SET scores=x'ff' WHERE media_id=1");
        LibrarySchema.bumpLibraryRevision(f.sql);
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();
            PagedGrid pager=ReflectionHelpers.getField(a,"pager");
            java.util.concurrent.ExecutorService hints=ReflectionHelpers.getField(a,"hints");
            TextView status=ReflectionHelpers.getField(a,"status");
            LinearLayout suggestions=ReflectionHelpers.getField(a,"suggestions");

            // Images 1, 6, 7 have formal tag 蓝发; images 2..5 have valid model score (must NOT leak!)
            var mixed=f.request("蓝发",TAGS,MODEL_FEATURES);
            a.apply(mixed);
            pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
            hints.submit(()->{}).get(15,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            assertEquals(3,pager.rawSearchCount());
            assertTrue(status.getText().toString(),status.getText().toString().contains(FeatureSearch.DEGRADED_NOTICE));
            assertNull("Degraded mode must not show model hint chip",suggestions.findViewWithTag("hint:model"));
            capture("dark-degraded",a.findViewById(android.R.id.content),360,800);
        }
    }
}
