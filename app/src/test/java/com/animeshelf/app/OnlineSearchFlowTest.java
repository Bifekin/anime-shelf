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
    private static final String REMEMBER="下次直接使用所选服务";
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
        assertEquals("example.browser",SearchHandoff.resolve(f.context,OnlineSearchSite.SAUCE).name());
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
            assertNull("Picking for the web must not enqueue a local search",
                    ReflectionHelpers.getField(a,"searchWork"));
            assertFalse(text(root,"深入查找").isShown());
            assertTrue(text(root,"本地查找").isShown());
            render(a.findViewById(android.R.id.content),360,720,"query");
            assertEquals(text(root,"框选区域").getTop(),text(root,OnlineImageSearch.LABEL).getTop());
            render(panel,360,354,"chooser");
            text(panel,"取消").performClick();idle();
            assertFalse(dialog.isShowing());
            assertNull(OnlineSearchSite.saved(a));
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
        }
    }

    @Test public void rememberedSiteAppliesAfterNetworkPickAndRotationNeverSubmitsAgain() throws Exception {
        browser();
        f.context.getSharedPreferences("onlineImageSearch",0).edit().putString("defaultSite","SauceNAO").apply();
        try(var host=Robolectric.buildActivity(ImageSearchActivity.class).setup().visible()){
            var a=host.get();settle(a);
            text(a.getWindow().getDecorView(),OnlineImageSearch.LABEL).performClick();
            var pick=Shadows.shadowOf(a).getNextStartedActivityForResult();
            assertNotNull(Shadows.shadowOf(a).getNextStartedActivity());
            a.onActivityResult(pick.requestCode,Activity.RESULT_OK,
                    new Intent().putExtra(ImageSearchPickerActivity.IMAGE_ID,picture.id));
            settle(a);
            settleOnline(ReflectionHelpers.getField(a,"online"));
            Intent transfer=Shadows.shadowOf(a).getNextStartedActivity();
            assertNotNull("Remembered destination should work on the picker path",transfer);
            assertEquals("example.browser",transfer.getPackage());
            assertNull(ReflectionHelpers.getField(a,"searchWork"));
            host.pause().stop().restart().start().resume().visible();
            settle(a);
            assertNull(ReflectionHelpers.getField(a,"searchWork"));
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            host.recreate();a=host.get();settle(a);
            assertNull(ReflectionHelpers.getField(a,"searchWork"));
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            text(a.getWindow().getDecorView(),"本地查找").performClick();
            settle(a);
            assertNotNull(ReflectionHelpers.getField(a,"searchWork"));
            assertTrue(text(a.getWindow().getDecorView(),"深入查找").isShown());
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
        }
    }

    @Test public void unreadableNetworkPickRetriesTheCardWithoutSendingOrSearching() throws Exception {
        browser();
        OnlineSearchSite.remember(f.context,OnlineSearchSite.IQDB);
        try(var host=Robolectric.buildActivity(ImageSearchActivity.class).setup().visible()){
            var a=host.get();settle(a);
            View root=a.getWindow().getDecorView();
            text(root,OnlineImageSearch.LABEL).performClick();
            var pick=Shadows.shadowOf(a).getNextStartedActivityForResult();
            assertNotNull(Shadows.shadowOf(a).getNextStartedActivity());
            File image=new File(picture.path);
            File unavailable=new File(f.directory,"offline.tmp");
            assertTrue(image.renameTo(unavailable));
            a.onActivityResult(pick.requestCode,Activity.RESULT_OK,
                    new Intent().putExtra(ImageSearchPickerActivity.IMAGE_ID,picture.id));
            settle(a);
            assertTrue(text(root,"无法读取查询图，请检查图片和读取权限。").isShown());
            assertTrue(text(root,"关闭").isShown());
            assertNull(ReflectionHelpers.getField(a,"online"));
            assertTrue(unavailable.renameTo(image));
            text(root,"重试").performClick();
            settle(a);
            assertFalse(text(root,"重试").isShown());
            assertTrue(text(root,"本地查找").isShown());
            assertNull(ReflectionHelpers.getField(a,"searchWork"));
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            text(root,"选图").performClick();
            var local=Shadows.shadowOf(a).getNextStartedActivityForResult();
            assertNotNull(Shadows.shadowOf(a).getNextStartedActivity());
            a.onActivityResult(local.requestCode,Activity.RESULT_OK,
                    new Intent().putExtra(ImageSearchPickerActivity.IMAGE_ID,picture.id));
            settle(a);
            assertTrue(text(root,"深入查找").isShown());
            assertNotNull(ReflectionHelpers.getField(a,"searchWork"));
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
            assertNull(OnlineSearchSite.saved(a));
            var site=text(panel,SITE);
            site.performClick();site.performClick();settleOnline(action);
            var intent=Shadows.shadowOf(a).getNextStartedActivity();
            assertNotNull(intent);assertEquals("example.browser",intent.getPackage());
            assertEquals("content",intent.getData().getScheme());
            assertEquals(OnlineSearchSite.SAUCE,OnlineSearchSite.saved(a));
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
            assertNull(ReflectionHelpers.getField(a,"online"));
            var options=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            assertTrue(text(options,"SauceNAO").isSelected());
            text(options,"每次询问").performClick();idle();
            assertNull(OnlineSearchSite.saved(a));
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
            render(panel,320,420,"large-dark");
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

    @Test public void thumbnailShortcutChecksCurrentChoiceBeforeOpeningAndPreservesSelection()throws Exception{
        browser();
        try(var host=Robolectric.buildActivity(ImageSearchActivity.class).setup().visible()){
            var a=host.get();settle(a);
            var selection=new java.util.ArrayList<>(java.util.List.of(picture.id));
            var bar=SelectionUi.bar(a,()->selection,LibraryQuery::new,()->fail("changed"));
            a.addContentView(bar,new android.view.ViewGroup.LayoutParams(-2,-2));
            SelectionUi.enabled(bar,true,true);SettingsLayoutTest.settle();
            var button=bar.findViewById(R.id.btnOnlineSearch);
            assertTrue(button.isShown());
            assertTrue(button.performClick());
            selection.add(7654321L);
            SettingsLayoutTest.settle();
            assertNull(ReflectionHelpers.getField(a,"online"));
            selection.remove(1);
            assertTrue(button.performClick());
            SettingsLayoutTest.settle();
            OnlineImageSearch action=ReflectionHelpers.getField(a,"online");
            assertNotNull(action);settleOnline(action);
            assertTrue(text(ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView(),"当前图片").isShown());
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            assertEquals(java.util.List.of(picture.id),selection);
            a.closeOnline();
        }
    }

    @Test public void thumbnailSendsOneRepresentativeAndRevokesOnReturnWithoutLocalQuery() throws Exception {
        browser();
        try(var host=Robolectric.buildActivity(ImageSearchActivity.class).setup().visible()){
            var a=host.get();settle(a);
            var choice=new StackSelection.Targets(java.util.List.of(picture.id),
                    java.util.Map.of(picture.id,new StackSelection.Card(42,3)),3);
            var anchor=a.getWindow().getDecorView();
            var popup=SelectionUi.menu(a,anchor,choice,new LibraryQuery(),()->fail("search changed selection"));
            var menu=popup.getMenu();
            assertEquals("以图搜图",menu.getItem(0).getTitle().toString());
            assertEquals(OnlineImageSearch.LABEL,menu.getItem(1).getTitle().toString());
            assertEquals("详情",menu.getItem(2).getTitle().toString());
            assertTrue(menu.performIdentifierAction(15,0));
            popup.dismiss();
            OnlineImageSearch action=ReflectionHelpers.getField(a,"online");
            assertNotNull(action);settleOnline(action);
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            var body=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            assertTrue(text(body,"当前图片").isShown());
            text(body,"IQDB ↗").performClick();
            settleOnline(action);
            var launch=Shadows.shadowOf(a).getNextStartedActivity();
            assertEquals("example.browser",launch.getPackage());
            int uid=SearchHandoff.resolve(a,OnlineSearchSite.IQDB).uid();
            assertNotNull(SearchHandoff.describe(launch.getData(),uid,null));
            host.pause().stop().restart().start().resume().visible();settle(a);
            assertNull(SearchHandoff.describe(launch.getData(),uid,null));
            assertNull(ReflectionHelpers.getField(a,"searchWork"));
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            assertEquals(java.util.List.of(picture.id),choice);
        }
    }

    @Test public void thumbnailMenuOmitsSingleImageActionsForMultipleOrRestrictedItems() throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();var anchor=a.getWindow().getDecorView();
            var other=f.media("second.jpg");
            var selected=java.util.List.of(picture.id,other.id);
            for(String mode:new String[]{"folder","tag","album","smart","filter","stack","duplicates","similarClusters"}){
                var q=new LibraryQuery();q.mode=mode;q.folder="primary|Pictures";q.id=1;
                var popup=SelectionUi.menu(a,anchor,selected,q,()->{});
                var menu=popup.getMenu();
                for(int id:new int[]{6,8,9,11,15})assertNull(mode+" single-only "+id,menu.findItem(id));
                assertTrue(menu.findItem(14).isEnabled());
                assertTrue(menu.findItem(7).isEnabled());
                assertNotNull(menu.findItem(R.id.btnRating));
                popup.dismiss();
            }
            for(String change:new String[]{"hidden=1","hidden=0,offline=1","offline=0,deleted=1","deleted=0,is_video=1"}){
                f.db.getWritableDatabase().execSQL("UPDATE media SET "+change+" WHERE id=?",new Object[]{picture.id});
                var popup=SelectionUi.menu(a,anchor,java.util.List.of(picture.id),new LibraryQuery(),()->{});
                assertNull(change,popup.getMenu().findItem(15));
                popup.dismiss();
            }
            f.db.getWritableDatabase().execSQL("UPDATE media SET is_video=1");
            var video=SelectionUi.menu(a,anchor,selected,new LibraryQuery(),()->{});
            assertNull(video.getMenu().findItem(14));
            assertNull(video.getMenu().findItem(11));
            assertNull(video.getMenu().findItem(15));
            video.dismiss();
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
        }
    }

    @Test public void viewerKeepsOneActionBelowLocalSearchEvenWhenRemembered() throws Exception {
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
            assertEquals("移动",menu.getItem(2).getTitle().toString());
            for(int i=0;i<menu.size();i++) assertNotEquals("网络搜图设置",menu.getItem(i).getTitle().toString());
            assertTrue(menu.performIdentifierAction(menu.getItem(1).getItemId(),0));
            settleOnline(ReflectionHelpers.getField(viewer,"online"));
            assertEquals("example.browser",Shadows.shadowOf(viewer).getNextStartedActivity().getPackage());
            assertNull(Shadows.shadowOf(viewer).getNextStartedActivity());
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
                    android.net.Uri.parse("content://third.party/photos/2"),null,()->true);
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

    @Test public void longPressOpensPreferencesEvenWithoutAPictureOrBrowser() throws Exception {
        f.context.getSharedPreferences("onlineImageSearch",0).edit().putString("defaultSite","SauceNAO").apply();
        try(var host=Robolectric.buildActivity(ImageSearchActivity.class).setup().visible()){
            var a=host.get();settle(a);
            text(a.getWindow().getDecorView(),OnlineImageSearch.LABEL).performLongClick();idle();
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            assertNull(ReflectionHelpers.getField(a,"online"));
            var panel=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            assertTrue(text(panel,"SauceNAO").isSelected());
            text(panel,"每次询问").performClick();idle();
            assertNull(OnlineSearchSite.saved(a));
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
        }
    }

    @Test public void missingBrowserDoesNotExposeTheSourceToAShareChooser() throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();
            var action=OnlineImageSearch.start(a,picture,f.db.fileEpoch(),null,null,null,()->true);
            try {
                settleOnline(action);
                var dialog=ShadowAlertDialog.getLatestAlertDialog();
                assertTrue(dialog.isShowing());
                var root=dialog.getWindow().getDecorView();
                assertTrue(text(root,SearchHandoff.NO_BROWSER).isShown());
                assertTrue(text(root,"未发送图片。").isShown());
                assertNull(Shadows.shadowOf(a).getNextStartedActivity());
                assertNull(OnlineSearchSite.saved(a));
                browser();
                text(root,"重试").performClick();
                settleOnline(action);
                assertTrue(text(root,SITE).isShown());
                assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            } finally {action.close();}
        }
    }

    @Test public void editingDefaultsFromSettingsNeverRunsAnImageSearch() throws Exception {
        // No browser and no Google app are installed in this test.
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup().visible()){
            var a=host.get();
            var setting=SettingsLayoutTest.action(a,"以图搜图");
            assertTrue(setting.performClick());idle();
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            var body=dialog.getWindow().getDecorView();
            assertTrue(text(body,"每次询问").isSelected());
            assertNull(ActivitySmokeTest.text(body,"Google Lens"));
            render(body,360,260,"settings");
            text(body,"IQDB").performClick();idle();
            assertFalse(dialog.isShowing());
            assertEquals(OnlineSearchSite.IQDB,OnlineSearchSite.saved(a));
            assertTrue(setting.getContentDescription().toString().contains("IQDB"));
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            host.recreate();
            assertTrue(SettingsLayoutTest.action(host.get(),"以图搜图").getContentDescription().toString().contains("IQDB"));
        }
    }

    @Test @Config(qualifiers="w320dp-h720dp-mdpi")
    public void lensPreferenceFollowsReceiverAcrossResumeWithoutSendingOrForgetting() throws Exception {
        var receiver=installLens();
        OnlineSearchSite.remember(f.context,OnlineSearchSite.LENS);
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup().visible()){
            var a=host.get();
            var setting=SettingsLayoutTest.action(a,"以图搜图");
            assertEquals("网络搜图 · Google Lens",OnlineSearchSite.summary(a));
            host.pause();
            var pm=a.getPackageManager();
            pm.setComponentEnabledSetting(receiver,android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,0);
            host.resume();idle();
            assertNull(SearchHandoff.lens(a));
            assertTrue(setting.getContentDescription().toString().contains("Google Lens 暂不可用 · 每次询问"));
            render(a.findViewById(android.R.id.content),320,720,"settings-home-lens-off");
            var summary=(android.widget.TextView)text(setting,OnlineSearchSite.summary(a));
            assertEquals(1,summary.getLineCount());
            assertEquals(0,summary.getLayout().getEllipsisCount(0));
            setting.performClick();idle();
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            var body=dialog.getWindow().getDecorView();
            assertTrue(text(body,"每次询问").isSelected());
            assertNull(ActivitySmokeTest.text(body,"Google Lens"));
            render(body,320,320,"settings-lens-off");
            dialog.dismiss();idle();
            assertEquals(OnlineSearchSite.LENS,OnlineSearchSite.saved(a));
            host.pause();
            pm.setComponentEnabledSetting(receiver,android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,0);
            host.resume();idle();
            assertEquals("网络搜图 · Google Lens",OnlineSearchSite.summary(a));
            assertFalse(setting.getContentDescription().toString().contains("暂不可用"));
            setting.performClick();idle();
            var restored=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(text(restored.getWindow().getDecorView(),"Google Lens").isSelected());
            restored.dismiss();idle();
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            var request=OnlineImageSearch.start(a,picture,f.db.fileEpoch(),null,null,null,()->true);
            try {
                settleOnline(request);
                assertEquals(receiver,Shadows.shadowOf(a).getNextStartedActivity().getComponent());
                assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            } finally {request.close();}
        }
    }

    @Test public void settingsStillOpenRechecksOnReturnAndExplicitAskClearsTheSavedSite() throws Exception {
        OnlineSearchSite.remember(f.context,OnlineSearchSite.LENS);
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();
            OnlineSearchPanel.settings(a,null);idle();
            var panel=ShadowAlertDialog.getLatestAlertDialog();
            var root=panel.getWindow().getDecorView();
            assertTrue(text(root,"每次询问").isSelected());
            var events=root.getViewTreeObserver();
            java.util.function.Consumer<Boolean> focus=value->ReflectionHelpers.callInstanceMethod(events,
                    "dispatchOnWindowFocusChange",ReflectionHelpers.ClassParameter.from(boolean.class,value));
            focus.accept(false);
            var receiver=installLens();
            focus.accept(true);
            assertTrue(text(root,"Google Lens").isSelected());
            assertFalse(text(root,"每次询问").isSelected());
            focus.accept(false);
            a.getPackageManager().setComponentEnabledSetting(receiver,
                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,0);
            focus.accept(true);
            assertNull(ActivitySmokeTest.text(root,"Google Lens"));
            assertTrue(text(root,"每次询问").isSelected());
            assertEquals(OnlineSearchSite.LENS,OnlineSearchSite.saved(a));
            assertTrue(text(root,"每次询问").performClick());
            idle();
            assertNull(OnlineSearchSite.saved(a));
            assertFalse(panel.isShowing());
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
        }
    }

    @Test public void missingLensAndBrowserKeepPreferenceAndDoNotSend() throws Exception {
        OnlineSearchSite.remember(f.context,OnlineSearchSite.LENS);
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();
            var request=OnlineImageSearch.start(a,picture,f.db.fileEpoch(),null,null,null,()->true);
            try {
                settleOnline(request);
                var root=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
                assertTrue(text(root,"未发送图片。").isShown());
                assertTrue(text(root,SearchHandoff.NO_LENS).isShown());
                assertNull(Shadows.shadowOf(a).getNextStartedActivity());
                assertEquals(OnlineSearchSite.LENS,OnlineSearchSite.saved(a));
            } finally {request.close();}
        }
    }

    @Test public void unavailableLensNeverSwitchesToAnotherProviderByItself() throws Exception {
        browser();
        OnlineSearchSite.remember(f.context,OnlineSearchSite.LENS);
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();
            OnlineSearchPanel.settings(a,null);
            var settings=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(text(settings.getWindow().getDecorView(),"每次询问").isSelected());
            settings.dismiss();idle();
            assertEquals(OnlineSearchSite.LENS,OnlineSearchSite.saved(a));
            var request=OnlineImageSearch.start(a,picture,f.db.fileEpoch(),null,null,null,()->true);
            try{
                settleOnline(request);
                var body=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
                assertTrue(text(body,"IQDB ↗").isShown());
                assertNull(ActivitySmokeTest.text(body,"Google Lens ↗"));
                assertNull(Shadows.shadowOf(a).getNextStartedActivity());
                text(body,REMEMBER).performClick();
                text(body,"IQDB ↗").performClick();
                settleOnline(request);
                var intent=Shadows.shadowOf(a).getNextStartedActivity();
                assertEquals("example.browser",intent.getPackage());
                assertEquals(OnlineSearchSite.IQDB,OnlineSearchSite.saved(a));
                try(var stream=new java.io.ByteArrayOutputStream()) {
                    int uid=SearchHandoff.resolve(a,OnlineSearchSite.IQDB).uid();
                    SearchHandoff.take(a,intent.getData(),uid).writeTo(stream);
                    String page=stream.toString("UTF-8");
                    assertTrue(page.contains("https://iqdb.org/"));
                    assertFalse(page.contains("saucenao.com"));
                }
                assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            }finally{request.close();}
        }
    }

    private ComponentName installLens() throws Exception {
        var pm=Shadows.shadowOf(f.context.getPackageManager());
        var send=new IntentFilter(Intent.ACTION_SEND);
        send.addCategory(Intent.CATEGORY_DEFAULT);
        send.addDataType("image/jpeg");
        var unrelated=new ComponentName("example.lens","example.lens.LensShareEntryPointActivity");
        pm.addActivityIfNotPresent(unrelated).exported=true;
        pm.addIntentFilterForActivity(unrelated,send);
        assertNull(SearchHandoff.lens(f.context));
        var receiver=new ComponentName("com.google.android.googlequicksearchbox",
                "com.google.android.apps.search.lens.LensShareEntryPointActivity");
        var info=pm.addActivityIfNotPresent(receiver);
        info.exported=true;info.enabled=true;
        pm.addIntentFilterForActivity(receiver,send);
        assertNotNull(SearchHandoff.lens(f.context));
        return receiver;
    }

    @Test @Config(qualifiers="w760dp-h320dp-land")
    public void shortWindowKeepsNoticeAndCancelInViewWhileScrollingServices() throws Exception {
        browser();
        installLens();
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();
            var request=OnlineImageSearch.start(a,picture,f.db.fileEpoch(),null,null,null,()->true);
            try {
                settleOnline(request);
                View root=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
                var notice=text(root,a.getString(R.string.online_search_notice,""));
                var cancel=text(root,"取消");
                View parent=text(root,"Google Lens ↗");
                while(!(parent instanceof android.widget.ScrollView)) parent=(View)parent.getParent();
                render(root,420,290,"landscape");
                android.graphics.Rect visible=new android.graphics.Rect();
                for (String label:new String[]{SITE,"IQDB ↗","Google Lens ↗"}) {
                    var option=text(root,label);
                    assertTrue(option.getGlobalVisibleRect(visible));
                    assertEquals(option.getHeight(),visible.height());
                }
                render(root,420,205,"short");
                int[] before=new int[2],after=new int[2];
                notice.getLocationInWindow(before);
                for (int step=0;step<2;step++) {
                    for (View v:new View[]{notice,cancel}) {
                        assertTrue(v.getGlobalVisibleRect(visible));
                        assertEquals(v.getHeight(),visible.height());
                    }
                    if (step==0) parent.scrollTo(0,1000);
                }
                assertTrue(parent.getScrollY()>0);
                notice.getLocationInWindow(after);
                assertArrayEquals(before,after);
                cancel.performClick();idle();
                assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            } finally {request.close();}
        }
    }

    @Test public void fixedGoogleLensReceiverDoesNotNeedAWebBrowser() throws Exception {
        var receiver=installLens();
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();
            var request=OnlineImageSearch.start(a,picture,f.db.fileEpoch(),null,null,null,()->true);
            try{
                settleOnline(request);
                var body=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
                assertNull(ActivitySmokeTest.text(body,"IQDB ↗"));
                text(body,"Google Lens ↗").performClick();
                settleOnline(request);
                var intent=Shadows.shadowOf(a).getNextStartedActivity();
                assertEquals(Intent.ACTION_SEND,intent.getAction());
                assertEquals(receiver,intent.getComponent());
                assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            }finally{request.close();}
        }
    }

    @Test public void unknownDocumentNeedsPreviewEvenWithDefaultAndCannotBeReplaced() throws Exception {
        browser();
        OnlineSearchSite.remember(f.context,OnlineSearchSite.IQDB);
        var doc=android.net.Uri.parse("content://lab384.unknown/document/primary%3APictures%2Fsample.png");
        var provider=new OnlineDocumentFixture(f.context,doc,new File(picture.path));
        f.db.getWritableDatabase().execSQL("UPDATE media SET uri=? WHERE id=?",new Object[]{doc.toString(),picture.id});
        provider.partial=true;
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();
            var request=OnlineImageSearch.start(a,f.db.getMedia(picture.id),f.db.fileEpoch(),null,null,null,()->true);
            try{
                settleOnline(request);
                var dialog=ShadowAlertDialog.getLatestAlertDialog();
                var body=dialog.getWindow().getDecorView();
                assertTrue(dialog.isShowing());
                assertTrue(text(body,SITE).isShown());
                assertFalse(text(body,REMEMBER).isShown());
                assertNull(Shadows.shadowOf(a).getNextStartedActivity());
                provider.partial=false;provider.modified++;
                text(body,SITE).performClick();settleOnline(request);
                assertSame(dialog,ShadowAlertDialog.getLatestAlertDialog());
                assertTrue(text(body,"重试").isShown());
                assertTrue(text(body,OnlineSearchImage.UNAVAILABLE).isShown());
                assertTrue(text(body,"关闭").isShown());
                assertNull(Shadows.shadowOf(a).getNextStartedActivity());
                assertNull(ReflectionHelpers.getField(request,"copy"));
                assertEquals(OnlineSearchSite.IQDB,OnlineSearchSite.saved(a));
            }finally{request.close();}
        }
    }

    @Test public void temporaryOnlineCropKeepsLocalMatchesTabAndSearchTask() throws Exception {
        browser();
        Intent query=new Intent(f.context,ImageSearchActivity.class).putExtra("imageSearchSource",picture.id);
        try(var host=Robolectric.buildActivity(ImageSearchActivity.class,query).setup().visible()){
            var a=host.get();settle(a);
            var root=a.getWindow().getDecorView();
            Object work=ReflectionHelpers.getField(a,"searchWork");
            Object matches=ReflectionHelpers.getField(a,"allMatches");
            assertNotNull(work);
            ((View)ReflectionHelpers.getField(a,"copiesButton")).performClick();
            text(root,"框选区域").performClick();idle();
            var frame=ShadowAlertDialog.getLatestAlertDialog();
            var editor=frame.getWindow().getDecorView();
            var selector=(com.animeshelf.app.imagesearch.ImageSearchPreview)ImageSearchFlowTest.findByContentDescription(
                    editor,a.getString(R.string.image_crop_hint));
            selector.show(ReflectionHelpers.getField(a,"preview"),new RectF(.15f,.15f,.65f,.65f),true);
            frame.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick();idle();
            var request=(OnlineImageSearch)ReflectionHelpers.getField(a,"online");
            assertNotNull(request);
            settleOnline(request);
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            OnlineSearchImage.Copy image=ReflectionHelpers.getField(request,"copy");
            assertEquals(180,image.width());assertEquals(120,image.height());
            text(dialog.getWindow().getDecorView(),"取消").performClick();idle();
            assertTrue(frame.isShowing());
            frame.dismiss();idle();
            assertSame(work,ReflectionHelpers.getField(a,"searchWork"));
            assertSame(matches,ReflectionHelpers.getField(a,"allMatches"));
            assertTrue((boolean)ReflectionHelpers.getField(a,"onlyCopies"));
            assertNull(ReflectionHelpers.getField(a,"crop"));
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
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
            assertNull(OnlineSearchSite.saved(a));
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
