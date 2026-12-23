package com.animeshelf.app;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.hidden.HiddenRepository;
import com.animeshelf.app.security.AppLockManager;

import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ThemeSurfaceTest {
    private Context app;
    private ThemeSpec spec;
    @Before public void setup() throws Exception {
        new ActivitySmokeTest().setup();
        app=RuntimeEnvironment.getApplication();
        app.getSharedPreferences("display",0).edit().clear().commit();
        if(HiddenPrefs.showHiddenInApp())HiddenRepository.toggleInAppVisibility();
        File source=new File(app.getCacheDir(),"white-banner.png");
        Bitmap white=Bitmap.createBitmap(256,128,Bitmap.Config.ARGB_8888);
        white.eraseColor(Color.WHITE);
        try(FileOutputStream out=new FileOutputStream(source)){
            assertTrue(white.compress(Bitmap.CompressFormat.PNG,100,out));
        }
        spec=ThemeSpec.defaults();
        spec.background=ThemeImages.importImage(app,Uri.fromFile(source));
        spec.enabled=true;
        spec.headerMode=1;
        spec.opacity=70;
        spec.mask=45;
        spec.blur=0;
        spec.save(app);
    }

    @After public void cleanup() throws Exception {
        if(HiddenPrefs.showHiddenInApp())HiddenRepository.toggleInAppVisibility();
        drain();
        ThemeSpec.defaults().save(app);
        ThemeImages.trim();
    }

    private static void drain() throws Exception {
        for(int i=0;i<2;i++){
            ThemeSurface.worker.submit(()->{}).get(20,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }
    private static int alpha(View target){
        return Color.alpha(((ColorDrawable)target.getBackground()).getColor());
    }
    private Intent home(){return new Intent(app,MainActivity.class).putExtra("section",0);}

    @Test public void motionClipsOnlyCoveredPixelsWithoutRescalingTheWallpaper(){
        Bitmap target=Bitmap.createBitmap(10,30,Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas=new android.graphics.Canvas(target);
        var clips=new java.util.ArrayList<android.graphics.Rect>();
        Ui.SystemBarBackground frame=new Ui.SystemBarBackground(Color.BLACK,Color.RED,3);
        frame.setBounds(0,0,10,30);
        frame.bottom=4;
        frame.setArt(new ColorDrawable(Color.BLUE){
            @Override public void draw(android.graphics.Canvas c){
                assertEquals(frame.getBounds(),getBounds());
                clips.add(c.getClipBounds());
                super.draw(c);
            }
        });
        frame.draw(canvas);
        assertEquals(new android.graphics.Rect(0,3,10,26),clips.get(0));
        assertEquals(Color.RED,target.getPixel(5,2));
        assertEquals(Color.BLUE,target.getPixel(5,25));
        assertEquals(Color.BLACK,target.getPixel(5,26));
        frame.setArtBottom(9);
        frame.draw(canvas);
        assertEquals(new android.graphics.Rect(0,3,10,9),clips.get(1));
        assertEquals(Color.BLUE,target.getPixel(5,8));
        assertEquals(Color.BLACK,target.getPixel(5,9));
        frame.setArtBottom(0);
        frame.draw(canvas);
        assertEquals(clips.get(0),clips.get(2));
        assertEquals(Color.BLUE,target.getPixel(5,9));
        assertEquals(frame.getBounds(),canvas.getClipBounds());
    }

    @Test public void switchingPageAndHiddenModeCloseBothLayersBeforeTheNextFrame() throws Exception {
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup()){
            MainActivity a=host.get();
            SettingsLayoutTest.settle();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,800);
            drain();
            View nav=a.findViewById(R.id.bottomNav);
            assertEquals(Math.round(255*.7f),alpha(nav));
            assertEquals(1f,nav.getAlpha(),0f);
            assertNotNull(a.findViewById(R.id.bottomNavContainer).getBackground());
            int bound=ThemeSurface.limit(a.palette.tone.page,45,a.palette.tone.card,70,false);
            TextView folders=a.findViewById(R.id.navTabFolders);
            assertTrue(ColorUtils.calculateContrast(folders.getCurrentTextColor(),bound)>=4.5);
            NavigationMenu.show(a,NavigationMenu.ALL,x->{});
            Dialog menu=ShadowDialog.getLatestDialog();
            View drawer=menu.getWindow().getDecorView();
            GalleryInteractionTest.layout(drawer,316,800);
            drain();
            View header=SettingsLayoutTest.text(drawer,"次元相册");
            assertNotNull(header);
            assertNotNull(header.getBackground());
            assertEquals(104,header.getHeight());
            HiddenRepository.toggleInAppVisibility();
            assertEquals(255,alpha(nav));
            assertNull(a.findViewById(R.id.bottomNavContainer).getBackground());
            assertNull(header.getBackground());
            assertEquals(View.GONE,header.getVisibility());
            HiddenRepository.toggleInAppVisibility();
            drain();
            assertNotNull(header.getBackground());
            menu.dismiss();
            drain();
            assertNull(a.drawerArt);
            host.pause();
            assertEquals(255,alpha(nav));
            host.resume();
            // An already queued result must never decorate a different tab.
            a.showSection(3);
            drain();
            assertEquals(255,alpha(nav));
            assertNull(a.pageArt);
        }
    }

    @Test public void lockingAfterDecodeRejectsAnAlreadyQueuedResult() throws Exception {
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup()){
            MainActivity a=host.get();
            SettingsLayoutTest.settle();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,800);
            drain();
            View nav=a.findViewById(R.id.bottomNav);
            assertTrue(alpha(nav)<255);
            AppLockManager.enablePin(app,"153962");
            host.pause();
            ThemeImages.trim();
            CountDownLatch start=new CountDownLatch(1);
            ThemeSurface.worker.submit(()->start.await(10,TimeUnit.SECONDS));
            host.resume();
            start.countDown();
            // The result is waiting in the UI queue. Do not pump the main looper until locked.
            ThemeSurface.worker.submit(()->{}).get(20,TimeUnit.SECONDS);
            AppLockManager.lockNow();
            drain();
            assertEquals(255,alpha(nav));
            host.pause();
            AppLockManager.markUnlocked();
            host.resume();
            drain();
            assertTrue(alpha(nav)<255);
        }finally{AppLockManager.disable(app);}
    }

    @Test public void independentBannerKeepsGallerySolidAndFollowsTheScrollingBody() throws Exception {
        spec.enabled=false;
        spec.header=spec.background;
        spec.headerMode=2;
        spec.save(app);
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup()){
            MainActivity a=host.get();
            SettingsLayoutTest.settle();
            NavigationMenu.show(a,NavigationMenu.ALL,x->{});
            Dialog menu=ShadowDialog.getLatestDialog();
            View drawer=menu.getWindow().getDecorView();
            GalleryInteractionTest.layout(drawer,316,600);
            drain();
            View header=SettingsLayoutTest.text(drawer,"次元相册");
            assertNotNull(header.getBackground());
            assertSame(menu.findViewById(R.id.navigationBookmarks).getParent(),header.getParent());
            assertEquals(255,alpha(a.findViewById(R.id.bottomNav)));
            menu.dismiss();
            drain();
        }
    }

    @Test public void settingsKeepsViewportWhenOnlyOpacityChanges() throws Exception {
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            SettingsLayoutTest.settle();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,800);
            drain();
            SettingsScroll scroll=(SettingsScroll)a.body.getParent();
            scroll.scrollTo(0,480);
            assertEquals(480,scroll.getScrollY());
            assertEquals(Math.round(255*.7f),alpha(scroll));
            ViewGroup row=(ViewGroup)SettingsLayoutTest.text(a.body,"外观与主题").getParent();
            assertTrue(row.performClick());
            assertEquals(ThemeStudioActivity.class.getName(),
                    Shadows.shadowOf(a).getNextStartedActivity().getComponent().getClassName());
            host.pause();
            assertNull(scroll.getBackground());
            spec.opacity=92;
            spec.save(app);
            host.resume();
            drain();
            assertSame(a,host.get());
            assertEquals(Math.round(255*.92f),alpha(scroll));
            assertEquals(480,scroll.getScrollY());
        }
    }
}
