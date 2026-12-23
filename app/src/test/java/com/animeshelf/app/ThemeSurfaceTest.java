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

    @Test public void staticBarsClipOnlyCoveredPixelsWithoutRescalingTheWallpaper(){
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
        frame.bottom=0;
        frame.draw(canvas);
        assertEquals(new android.graphics.Rect(0,3,10,30),clips.get(1));
        assertEquals(Color.BLUE,target.getPixel(5,8));
        assertEquals(Color.BLUE,target.getPixel(5,29));
        frame.bottom=4;
        frame.draw(canvas);
        assertEquals(clips.get(0),clips.get(2));
        assertEquals(Color.BLUE,target.getPixel(5,9));
        assertEquals(frame.getBounds(),canvas.getClipBounds());
    }

    @Test public void ordinaryTabsRetainPixelsButHiddenModeClearsBothLayersImmediately() throws Exception {
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup()){
            MainActivity a=host.get();
            SettingsLayoutTest.settle();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,800);
            drain();
            View nav=a.findViewById(R.id.bottomNav);
            assertEquals(Math.round(255*.7f),alpha(nav));
            assertEquals(1f,nav.getAlpha(),0f);
            assertNull(a.findViewById(R.id.bottomNavContainer).getBackground());
            assertTrue(a.pageArt.hasWall());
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
            ThemeSurface original=a.pageArt;
            host.pause();
            assertTrue(a.pageArt.hasWall());
            host.resume();
            long decodes=ThemeImages.decodeCount;
            for(int tab:new int[]{3,1,2,0,3}){
                a.showSection(tab);
                assertSame(original,a.pageArt);
                assertTrue(original.hasWall());
                assertEquals(Math.round(255*.7f),alpha(nav));
            }
            drain();
            assertEquals(decodes,ThemeImages.decodeCount);
            host.pause().stop();
            assertFalse(original.hasWall());
        }
    }

    @Test public void sameWindowSeparatesManagementFromBrowsingAndKeepsTheDrawer() throws Exception {
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup()){
            MainActivity a=host.get();
            SettingsLayoutTest.settle();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,800);
            drain();
            ThemeSurface original=a.pageArt;
            View nav=a.findViewById(R.id.bottomNav);
            long decodes=ThemeImages.decodeCount;
            for(int action:new int[]{NavigationMenu.TRASH,NavigationMenu.PENDING,
                    NavigationMenu.MODEL_RECOMMENDATIONS}){
                a.navigate(action);
                assertFalse(original.hasWall());
                assertEquals(255,alpha(nav));
                assertTrue(a.allowsWallpaper(true));
                assertFalse(a.allowsWallpaper(false));
                a.showSection(3);
                assertSame(original,a.pageArt);
                assertTrue(original.hasWall());
                assertEquals(Math.round(255*.7f),alpha(nav));
            }
            a.navigate(NavigationMenu.MODEL_RECOMMENDATIONS);
            drain();
            assertEquals(decodes,ThemeImages.decodeCount);
            NavigationMenu.show(a,NavigationMenu.MODEL_RECOMMENDATIONS,x->{});
            Dialog menu=ShadowDialog.getLatestDialog();
            View drawer=menu.getWindow().getDecorView();
            GalleryInteractionTest.layout(drawer,316,800);
            drain();
            View header=SettingsLayoutTest.text(drawer,"次元相册");
            assertNotNull(header.getBackground());
            assertFalse(original.hasWall());
            HiddenRepository.toggleInAppVisibility();
            assertNull(header.getBackground());
            assertFalse(a.allowsWallpaper(true));
            HiddenRepository.toggleInAppVisibility();
            drain();
            assertNotNull(header.getBackground());
            assertFalse(original.hasWall());
            menu.dismiss();
            drain();
            host.pause();
            spec.allPages=true;
            spec.save(app);
            host.resume();
            drain();
            assertSame(a,host.get());
            assertTrue(original.hasWall());
            a.navigate(NavigationMenu.PENDING);
            assertTrue(original.hasWall());
            a.themePrivacyPrompt(true);
            assertFalse(original.hasWall());
            assertFalse(a.allowsWallpaper(true));
        }
    }

    @Test public void lateWallpaperCannotPaintAProfessionalSectionAtTheSameRevision() throws Exception {
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup()){
            MainActivity a=host.get();
            SettingsLayoutTest.settle();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,800);
            drain();
            a.showSection(6);
            long revision=ThemeSpec.revision(app);
            ThemeImages.trim();
            a.showSection(1);
            // Finish the worker decode but leave its callback on the main queue.
            ThemeSurface.worker.submit(()->{}).get(20,TimeUnit.SECONDS);
            a.showSection(6);
            drain();
            assertEquals(revision,ThemeSpec.revision(app));
            assertFalse(a.pageArt.hasWall());
            assertEquals(255,alpha(a.findViewById(R.id.bottomNav)));
            a.showSection(2);
            assertTrue(a.pageArt.hasWall());
        }
    }

    // Keep the actual window short as well, including traversals after wallpaper callbacks.
    @Config(qualifiers="zh-rCN-w360dp-h390dp-mdpi")
    @Test public void settingsAndBackupSwitchPurposeWithoutLosingTheViewport() throws Exception {
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            SettingsLayoutTest.settle();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,390);
            drain();
            SettingsScroll first=(SettingsScroll)a.body.getParent();
            first.scrollTo(0,140);
            assertEquals(140,first.getScrollY());
            assertTrue(a.pageArt.hasWall());
            long decodes=ThemeImages.decodeCount;
            SettingsLayoutTest.enter(a,"备份与还原",ToolsActivity.Page.BACKUP);
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,390);
            drain();
            assertNull(a.pageArt);
            a.onBackPressed();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,390);
            drain();
            assertTrue(a.pageArt.hasWall());
            assertEquals(140,((SettingsScroll)a.body.getParent()).getScrollY());
            assertEquals(decodes,ThemeImages.decodeCount);
        }
    }

    @Test public void scopeAllowsSettingsButNeverRepaintsPrivacyAfterPinCancel() throws Exception {
        spec.allPages=true;
        spec.save(app);
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,800);
            drain();
            assertTrue(a.pageArt.hasWall());
            SettingsLayoutTest.enter(a,"文件整理",ToolsActivity.Page.ORGANIZE);
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,800);
            drain();
            assertTrue(a.pageArt.hasWall());
            a.onBackPressed();
            SettingsLayoutTest.enter(a,"安全与隐私",ToolsActivity.Page.PRIVACY);
            assertTrue(a.themeArtRestricted());
            assertFalse(a.allowsWallpaper(false));
            assertFalse(a.allowsWallpaper(true));
            SettingsLayoutTest.action(a,a.getString(R.string.settings_app_lock)).performClick();
            Dialog pin=ShadowDialog.getLatestDialog();
            assertTrue(pin.isShowing());
            pin.cancel();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,800);
            drain();
            assertEquals(ToolsActivity.Page.PRIVACY,a.page);
            assertTrue(a.themeArtRestricted());
            assertFalse(a.allowsWallpaper(false));
            assertTrue(a.pageArt==null||!a.pageArt.hasWall());
            assertFalse(AppLockManager.isEnabled(a));
            a.onBackPressed();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,800);
            drain();
            assertTrue(a.pageArt.hasWall());
        }
    }

    @Test public void dismissedFullScreenReviewIsNotReboundWhenWallpaperReturns() throws Exception {
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup()){
            MainActivity a=host.get();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,800);
            drain();
            Dialog dialog=new Dialog(a);
            View body=new android.widget.FrameLayout(a);
            dialog.setContentView(body);
            dialog.show();
            // Dialog.show posts the first traversal. Exercise the already-attached
            // promotion used by the review sheet, not a still-detached window.
            drain();
            assertTrue(body.isAttachedToWindow());
            assertTrue(a.pageArt.hasWall());
            Ui.themeSheet(body,Color.DKGRAY);
            assertFalse(body.getBackground() instanceof ColorDrawable);
            dialog.dismiss();
            drain();
            assertFalse(body.isAttachedToWindow());
            assertEquals(Color.DKGRAY,((ColorDrawable)body.getBackground()).getColor());
            a.themePrivacyPrompt(true);
            a.themePrivacyPrompt(false);
            drain();
            assertTrue(a.pageArt.hasWall());
            assertEquals(Color.DKGRAY,((ColorDrawable)body.getBackground()).getColor());
        }
    }

    @Test public void fullyMaskedPageNeedsNoPixelsAndPromptNeverShowsWallpaper() throws Exception {
        spec.mask=100;
        spec.opacity=0;
        spec.save(app);
        ThemeImages.trim();
        long before=ThemeImages.decodeCount;
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup()){
            MainActivity a=host.get();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,800);
            drain();
            View nav=a.findViewById(R.id.bottomNav);
            assertTrue(a.pageArt.hasWall());
            assertEquals(0,alpha(nav));
            assertEquals(1f,nav.getAlpha(),0f);
            a.themePrivacyPrompt(true);
            assertFalse(a.pageArt.hasWall());
            assertEquals(255,alpha(nav));
            a.themePrivacyPrompt(false);
            drain();
            assertTrue(a.pageArt.hasWall());
            assertEquals(before,ThemeImages.decodeCount);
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

    @Test public void settingsContrastFloorDoesNotRewriteTransparentWallpaperPreferences() throws Exception {
        spec.opacity=0;
        spec.mask=0;
        spec.enhance=true;
        spec.save(app);
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,800);
            drain();
            assertTrue(a.pageArt.hasWall());
            View list=(View)a.body.getParent();
            assertTrue(alpha(list)>0);
            int panel=((ColorDrawable)list.getBackground()).getColor();
            int extreme=Ui.isLight(a)?Color.BLACK:Color.WHITE;
            int bound=ColorUtils.compositeColors(panel,extreme);
            for(String title:new String[]{"外观与主题","图库与存储","帮助与诊断"}){
                TextView label=(TextView)SettingsLayoutTest.text(a.body,title);
                assertTrue(title,ColorUtils.calculateContrast(label.getCurrentTextColor(),bound)>=4.5);
            }
            assertEquals(0,a.appearance().opacity);
            assertEquals(0,ThemeSpec.load(a).opacity);
        }
    }

    // Keep the actual window short as well, including traversals after wallpaper callbacks.
    @Config(qualifiers="zh-rCN-w360dp-h390dp-mdpi")
    @Test public void settingsKeepsViewportWhenOnlyOpacityChanges() throws Exception {
        spec.enhance=false;
        spec.save(app);
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity a=host.get();
            SettingsLayoutTest.settle();
            GalleryInteractionTest.layout(a.getWindow().getDecorView(),360,390);
            drain();
            SettingsScroll scroll=(SettingsScroll)a.body.getParent();
            scroll.scrollTo(0,40);
            assertEquals(40,scroll.getScrollY());
            assertEquals(Math.round(255*.7f),alpha(scroll));
            View row=SettingsLayoutTest.action(a,"外观与主题");
            assertTrue(row.performClick());
            assertEquals(ThemeStudioActivity.class.getName(),
                    Shadows.shadowOf(a).getNextStartedActivity().getComponent().getClassName());
            host.pause();
            assertTrue(a.pageArt.hasWall());
            assertEquals(Math.round(255*.7f),alpha(scroll));
            spec.opacity=92;
            spec.save(app);
            host.resume();
            drain();
            assertSame(a,host.get());
            assertEquals(Math.round(255*.92f),alpha(scroll));
            assertEquals(40,scroll.getScrollY());
        }
    }
}
