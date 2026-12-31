package com.animeshelf.app;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.RectF;
import android.os.Looper;
import android.view.View;
import android.widget.CheckBox;
import com.animeshelf.app.imagesearch.ImageSearchActivity;
import com.animeshelf.app.imagesearch.ImageSearchPickerActivity;
import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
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
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class OnlineSearchFlowTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private Models.MediaItem picture;
    private static final String REMEMBER="下次直接使用此网站";
    private static final String SITE="SauceNAO ↗";

    @Before public void setup() throws Exception {
        f.setup();
        f.context.getSharedPreferences("onlineImageSearch",0).edit().clear().apply();
        File file=new File(f.directory,"sample.png");
        Bitmap b=Bitmap.createBitmap(360,240,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(b);
        canvas.drawColor(Color.rgb(83,145,198));
        var paint=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.rgb(255,220,118));canvas.drawCircle(118,96,71,paint);
        paint.setColor(Color.rgb(44,88,132));canvas.drawOval(-50,130,510,460,paint);
        try(var stream=new FileOutputStream(file)) {assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,stream));}
        finally {b.recycle();}
        var item=new Models.MediaItem();
        item.path=file.getAbsolutePath();item.uri=file.toURI().toASCIIString();
        item.name=file.getName();item.mime="image/png";item.dateModified=file.lastModified();item.size=file.length();
        item.relativePath="Pictures/";
        picture=f.db.getMedia(f.db.upsertMedia(item));
    }

    @After public void close(){f.close();}

    private void browser() throws Exception {
        var pm=Shadows.shadowOf(f.context.getPackageManager());
        ComponentName component=new ComponentName("example.browser","example.browser.Main");
        var info=pm.addActivityIfNotPresent(component);
        info.exported=true;
        for(String scheme : new String[]{"https","content"}) {
            IntentFilter intent=new IntentFilter(Intent.ACTION_VIEW);
            intent.addCategory(Intent.CATEGORY_DEFAULT);
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            intent.addDataScheme(scheme);
            if ("content".equals(scheme)) intent.addDataType("text/html");
            pm.addIntentFilterForActivity(component,intent);
        }
        assertEquals("example.browser",SearchHandoff.browser(f.context).name());
    }

    private static View text(View root,String label) {
        View v=ActivitySmokeTest.text(root,label);assertNotNull(label,v);return v;
    }

    private static void idle(){ Shadows.shadowOf(Looper.getMainLooper()).idle(); }

    private static void settle(ImageSearchActivity a)throws Exception{
        ExecutorService meta=ReflectionHelpers.getField(a,"metaWorker");
        ExecutorService search=ReflectionHelpers.getField(a,"searchWorker");
        for(int i=0;i<3;i++) {
            meta.submit(()->{}).get(10,TimeUnit.SECONDS);idle();
            search.submit(()->{}).get(10,TimeUnit.SECONDS);idle();
        }
    }

    private static void settleOnline(OnlineImageSearch action)throws Exception{
        for(int i=0;i<2;i++){
            Future<?> job=ReflectionHelpers.getField(action,"work");
            if(!job.isCancelled())job.get(10,TimeUnit.SECONDS);
            idle();
        }
    }

    private static void render(View root,int width,int height,String name)throws Exception{
        GalleryInteractionTest.layout(root,width,height);
        root.getViewTreeObserver().dispatchOnPreDraw();
        String directory=System.getProperty("reviewScreens");
        if(directory==null)return;
        File file=new File(directory,"online-"+name+".png");
        file.getParentFile().mkdirs();
        Bitmap frame=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
        try(var stream=new FileOutputStream(file)){
            root.draw(new Canvas(frame));assertTrue(frame.compress(Bitmap.CompressFormat.PNG,100,stream));
        }finally{frame.recycle();}
    }

    @Test @Config(qualifiers="w390dp-h720dp-notnight")
    public void noModelOrQueryNeedsAnExplicitSelectionThenExplicitSite() throws Exception {
        f.context.getSharedPreferences("display",0).edit().putString("theme","light").apply();
        browser();
        try(var host=Robolectric.buildActivity(ImageSearchActivity.class).setup().visible()){
            var a=host.get();settle(a);
            View root=a.getWindow().getDecorView();
            var online=text(root,OnlineImageSearch.LABEL);
            assertTrue(online.isShown());render(a.findViewById(android.R.id.content),360,640,"empty");
            assertTrue(online.performClick());
            var pick=Shadows.shadowOf(a).getNextStartedActivityForResult();
            assertEquals(ImageSearchPickerActivity.class.getName(),pick.intent.getComponent().getClassName());
            assertEquals(pick.intent.getComponent(),Shadows.shadowOf(a).getNextStartedActivity().getComponent());
            a.onActivityResult(pick.requestCode,Activity.RESULT_CANCELED,null);
            assertNull(ReflectionHelpers.getField(a,"online"));
            online.performClick();pick=Shadows.shadowOf(a).getNextStartedActivityForResult();
            assertEquals(pick.intent.getComponent(),Shadows.shadowOf(a).getNextStartedActivity().getComponent());
            a.onActivityResult(pick.requestCode,Activity.RESULT_OK,
                    new Intent().putExtra(ImageSearchPickerActivity.IMAGE_ID,picture.id));
            settle(a);
            OnlineImageSearch action=ReflectionHelpers.getField(a,"online");assertNotNull(action);
            settleOnline(action);
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog.isShowing());
            View panel=dialog.getWindow().getDecorView();
            assertTrue(text(panel,SITE).isEnabled());
            assertTrue(Ui.isLight(a));
            render(a.findViewById(android.R.id.content),360,720,"query");
            assertEquals(text(root,"框选区域").getTop(),text(root,OnlineImageSearch.LABEL).getTop());
            render(panel,360,360,"chooser");
            text(panel,"取消").performClick();idle();
            assertFalse(dialog.isShowing());
            assertFalse(OnlineImageSearch.direct(a));
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
        }
    }

    @Test public void regionOnlyAndRememberingNeverTriggerAnotherUploadOnResume() throws Exception {
        browser();
        Intent query=new Intent(f.context,ImageSearchActivity.class).putExtra("imageSearchSource",picture.id);
        try(var host=Robolectric.buildActivity(ImageSearchActivity.class,query).setup().visible()){
            var a=host.get();settle(a);
            View root=a.getWindow().getDecorView();
            var online=text(root,OnlineImageSearch.LABEL);
            var region=new RectF(.25f,.25f,.75f,.75f);
            ReflectionHelpers.setField(a,"crop",region);
            ReflectionHelpers.callInstanceMethod(a,"showPreview");
            assertTrue(text(root,"恢复整图").isShown());
            assertFalse(text(root,"深入查找").isShown());
            assertTrue(online.performClick());
            OnlineImageSearch action=ReflectionHelpers.getField(a,"online");
            settleOnline(action);
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            var panel=dialog.getWindow().getDecorView();
            assertTrue(text(panel,"仅框选区域").isShown());
            OnlineSearchImage.Copy copy=ReflectionHelpers.getField(action,"copy");
            assertEquals(180,copy.width());assertEquals(120,copy.height());
            text(panel,REMEMBER).performClick();
            assertFalse(OnlineImageSearch.direct(a));
            var site=text(panel,SITE);
            site.performClick();site.performClick();settleOnline(action);
            var intent=Shadows.shadowOf(a).getNextStartedActivity();
            assertNotNull(intent);assertEquals("example.browser",intent.getPackage());
            assertEquals("content",intent.getData().getScheme());
            assertTrue(OnlineImageSearch.direct(a));
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            host.pause().stop().restart().start().resume().visible();settle(a);
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            assertEquals(region,ReflectionHelpers.getField(a,"crop"));
            online.performClick();
            action=ReflectionHelpers.getField(a,"online");
            settleOnline(action);
            assertEquals(Intent.ACTION_VIEW,Shadows.shadowOf(a).getNextStartedActivity().getAction());
            host.pause().resume();settle(a);
            online.performLongClick();
            settleOnline(ReflectionHelpers.getField(a,"online"));
            var options=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            var remember=(CheckBox)text(options,REMEMBER);
            assertTrue(remember.isChecked());remember.performClick();
            assertFalse(OnlineImageSearch.direct(a));
            text(options,"取消").performClick();
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
        }
    }

    @Test @Config(qualifiers="w320dp-h620dp-night")
    public void narrowDarkAndLargeTextKeepEveryControlReachableAndRecheckBeforeLaunch() throws Exception {
        browser();
        Intent query=new Intent(f.context,ImageSearchActivity.class).putExtra("imageSearchSource",picture.id);
        try(var host=Robolectric.buildActivity(ImageSearchActivity.class,query).setup().visible()){
            var a=host.get();settle(a);
            var root=a.getWindow().getDecorView();
            var button=text(root,OnlineImageSearch.LABEL);
            render(a.findViewById(android.R.id.content),320,620,"narrow");
            assertNotNull(((android.widget.Button)button).getLayout());
            assertEquals(0,((android.widget.Button)button).getLayout().getEllipsisCount(0));
            button.performClick();
            settleOnline(ReflectionHelpers.getField(a,"online"));
            var panel=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            for(String tag:new String[]{REMEMBER,SITE,"取消"}){
                var label=(android.widget.TextView)text(panel,tag);
                label.setTextSize(20);
            }
            render(panel,320,440,"large-dark");
            for(String tag:new String[]{REMEMBER,SITE,"取消"}){
                var label=(android.widget.TextView)text(panel,tag);
                assertTrue(label.isShown());
                assertTrue(label.getHeight()>=label.getLineHeight());
                assertEquals(0,label.getLayout().getEllipsisCount(0));
            }
            f.db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{picture.id});
            text(panel,SITE).performClick();
            settleOnline(ReflectionHelpers.getField(a,"online"));
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
        }
    }

    @Test public void viewerPlacesOneActionBelowLocalSearchAndOffersSettingsWhenRemembered() throws Exception {
        browser();
        Intent launch=new Intent(f.context,ViewerActivity.class).putExtra("ids",new long[]{picture.id});
        try(var host=Robolectric.buildActivity(ViewerActivity.class,launch).setup().visible()){
            ViewerActivity viewer=host.get();
            ViewerRenderingTest.settleFileUpdates(viewer);
            assertTrue(viewer.viewing(picture.id));
            viewer.more();
            var menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu().getMenu();
            assertEquals("以图搜图",menu.getItem(0).getTitle().toString());
            assertEquals(OnlineImageSearch.LABEL,menu.getItem(1).getTitle().toString());
            assertEquals("移动",menu.getItem(2).getTitle().toString());
            assertTrue(menu.performIdentifierAction(menu.getItem(1).getItemId(),0));
            settleOnline(ReflectionHelpers.getField(viewer,"online"));
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog.isShowing());
            assertNull(Shadows.shadowOf(viewer).getNextStartedActivity());
            text(dialog.getWindow().getDecorView(),"取消").performClick();
            f.context.getSharedPreferences("onlineImageSearch",0).edit().putString("defaultSite","SauceNAO").apply();
            viewer.more();
            menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu().getMenu();
            assertEquals("网络搜图设置",menu.getItem(2).getTitle().toString());
            assertTrue(menu.performIdentifierAction(menu.getItem(2).getItemId(),0));
            settleOnline(ReflectionHelpers.getField(viewer,"online"));
            dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog.isShowing());
            text(dialog.getWindow().getDecorView(),REMEMBER).performClick();
            assertFalse(OnlineImageSearch.direct(viewer));
            assertNull(Shadows.shadowOf(viewer).getNextStartedActivity());
        }
    }

    @Test public void aShareAlwaysRequiresExplicitWebsiteEvenIfRemembered() throws Exception {
        browser();
        f.context.getSharedPreferences("onlineImageSearch",0).edit().putString("defaultSite","SauceNAO").apply();
        var dir=new File(f.context.getCacheDir(),"image-search-share");
        assertTrue(dir.isDirectory()||dir.mkdirs());
        File shared=File.createTempFile("query-",".img",dir);
        java.nio.file.Files.copy(new File(picture.path).toPath(),shared.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            var a=host.get();
            var action=OnlineImageSearch.start(a,null,f.db.fileEpoch(),android.net.Uri.parse(shared.toURI().toASCIIString()),
                    android.net.Uri.parse("content://third.party/photos/2"),null,false,()->true);
            try {
                settleOnline(action);
                var panel=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
                assertTrue(text(panel,"分享的图片").isShown());
                assertTrue(text(panel,SITE).isEnabled());
                assertNull(ActivitySmokeTest.text(panel,REMEMBER));
                assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            } finally {action.close();}
        }
    }

    @Test public void missingBrowserDoesNotExposeTheSourceToAShareChooser() throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();
            var action=OnlineImageSearch.start(a,picture,f.db.fileEpoch(),null,null,null,false,()->true);
            try {
                settleOnline(action);
                assertFalse(ShadowAlertDialog.getLatestAlertDialog().isShowing());
                assertNull(Shadows.shadowOf(a).getNextStartedActivity());
                assertFalse(OnlineImageSearch.direct(a));
            } finally {action.close();}
        }
    }

    @Test public void pauseOrInvalidSourceCannotLaunchLater()throws Exception{
        browser();
        try(var host=Robolectric.buildActivity(ImageSearchActivity.class,
                new Intent(f.context,ImageSearchActivity.class).putExtra("imageSearchSource",picture.id)).setup().visible()){
            var a=host.get();settle(a);
            var button=text(a.getWindow().getDecorView(),OnlineImageSearch.LABEL);
            button.performClick();
            host.pause();idle();
            assertFalse(ShadowAlertDialog.getLatestAlertDialog().isShowing());
            host.resume();settle(a);
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            assertFalse(OnlineImageSearch.direct(a));
            picture.hidden=true;
            assertFalse(OnlineImageSearch.eligible(picture));
            picture.hidden=false;picture.video=true;
            assertFalse(OnlineImageSearch.eligible(picture));
            picture.video=false;picture.offline=true;
            assertFalse(OnlineImageSearch.eligible(picture));
            picture.offline=false;picture.trashedAt=12;
            assertFalse(OnlineImageSearch.eligible(picture));
        }
    }
}
