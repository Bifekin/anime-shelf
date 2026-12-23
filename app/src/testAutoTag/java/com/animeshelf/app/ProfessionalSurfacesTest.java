package com.animeshelf.app;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Looper;
import android.view.View;
import com.animeshelf.app.imagesearch.SimilarImagesActivity;
import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-night-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ProfessionalSurfacesTest {
    private final AssistReviewTest fixture=new AssistReviewTest();
    private ThemeSpec theme;

    @Before public void setup() throws Exception {
        fixture.setup();
        var image=Bitmap.createBitmap(96,192,Bitmap.Config.ARGB_8888);
        image.eraseColor(Color.WHITE);
        File source=new File(fixture.context.getCacheDir(),"surface-paper.png");
        try(var out=new FileOutputStream(source)){
            assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,out));
        }finally{image.recycle();}
        theme=ThemeSpec.defaults();
        theme.background=ThemeImages.importImage(fixture.context,Uri.fromFile(source));
        theme.enabled=true;
        theme.tone="fstop";
        theme.mask=0;
        theme.opacity=35;
    }

    @After public void close() throws Exception {
        fixture.stop();
        ThemeSpec.defaults().save(fixture.context);
        ThemeImages.trim();
    }

    private static void layout(BaseGalleryActivity a,boolean wallpaper) throws Exception {
        GalleryInteractionTest.layout(a.getWindow().getDecorView(),390,844);
        for(int i=0;i<2;i++){
            ThemeSurface.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
        assertEquals(wallpaper,a.pageArt!=null&&a.pageArt.hasWall());
        assertEquals(GalleryTone.FSTOP_BLUE,GalleryTone.of(a).page);
    }

    @Test public void browsingOnlyLeavesRecommendationsSolidWithoutDecoding() throws Exception {
        theme.save(fixture.context);
        fixture.image("blue","blue_sky=240");
        long before=ThemeImages.decodeCount;
        try(var host=fixture.open()){
            var a=host.get();
            layout(a,false);
            var rows=AssistRecyclerTestUi.recommendationRows(a.findViewById(android.R.id.content));
            assertNull(((View)rows.view.getParent()).getBackground());
            assertEquals(before,ThemeImages.decodeCount);
        }
    }

    @Test public void stackSummarySharesTheGridBackground() throws Exception {
        theme.allPages=true;
        theme.save(fixture.context);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup()){
            var a=host.get();
            layout(a,true);
            View quick=ActivitySmokeTest.text(a.findViewById(android.R.id.content),"快速整理");
            assertNotNull(quick);
            View actions=(View)quick.getParent();
            assertNull(((View)actions.getParent()).getBackground());
        }
    }

    @Test public void switchingMappingTabsDoesNotAddASecondWallpaperTint() throws Exception {
        theme.allPages=true;
        theme.save(fixture.context);
        fixture.store.map("blue_sky",fixture.db.createTag("蓝天"));
        var intent=AssistMappingActivity.intent(fixture.context,fixture.store.engine);
        try(var host=Robolectric.buildActivity(AssistMappingActivity.class,intent).setup()){
            var a=host.get();
            AssistNavigationTest.readyMapping(a);
            layout(a,true);
            assertNull(((View)a.list.getParent()).getBackground());
            long before=ThemeImages.decodeCount;
            assertTrue(ActivitySmokeTest.text(a.findViewById(android.R.id.content),"模型特征").performClick());
            AssistNavigationTest.readyMapping(a);
            layout(a,true);
            assertNull(((View)a.list.getParent()).getBackground());
            assertEquals(before,ThemeImages.decodeCount);
        }
    }
}
