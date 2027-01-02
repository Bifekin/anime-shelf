package com.animeshelf.app;

import android.Manifest;
import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import com.animeshelf.app.hidden.HiddenPrefs;
import java.io.File;
import java.io.FileOutputStream;
import java.time.Duration;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.util.ReflectionHelpers;
import static com.animeshelf.app.LibraryInsights.Bucket.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h820dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class LibraryInsightsUiTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private Application app;

    @Before public void prepare() throws Exception {
        f.setup();app=(Application)f.context;
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO);
        app.getSharedPreferences("display",0).edit().putString("theme","dark").putString("mediaStackView","FOLDED").commit();
    }

    @After public void close() throws Exception {
        if(HiddenPrefs.showHiddenInApp())LibraryInsightsTest.toggleHidden();
        TaskUi.drainAlbumReads();
        f.close();
    }

    private void seed(){
        int[] sizes={120,49,240,0,105,195,36,128,258,200,136,156};
        var sql=f.db.getWritableDatabase();
        sql.beginTransaction();
        try{
            int start=1;
            YearMonth current=YearMonth.now();
            for(int n=0;n<sizes.length;n++){
                if(sizes[n]==0)continue;
                long date=current.minusMonths(11-n).atDay(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
                sql.execSQL("WITH RECURSIVE seq(i) AS (VALUES("+start+") UNION ALL SELECT i+1 FROM seq WHERE i<"+(start+sizes[n]-1)+")"
                        +" INSERT INTO media(id,uri,name,date_collected,is_video,size,tag_count,rating,favorite,folder_key)"
                        +" SELECT i,'content://media/external_primary/'||CASE WHEN i%17=0 THEN 'video' ELSE 'images' END"
                        +"||'/media/'||i,'sample'||i,CASE WHEN i IN (1,2,3) THEN 0 ELSE "+date+" END,i%17=0,"
                        +" CASE WHEN i%17=0 THEN 33010004 ELSE 7250086 END,i%6,"
                        +" CASE WHEN i%13<6 THEN 0 WHEN i%13<9 THEN 4 ELSE i%5+1 END,i%11=0,'A' FROM seq");
                start+=sizes[n];
            }
            sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) SELECT id/4,id,0,0 FROM media WHERE id%4=0 AND id<=100 AND id%17 NOT BETWEEN 0 AND 3");
            sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id) SELECT id,(id+3)/4 FROM media WHERE (id+3)/4 IN(SELECT id FROM media_stacks)");
            sql.execSQL("INSERT INTO sidecar_jobs(media_id,status) SELECT id,CASE WHEN id<5 THEN 'FAILED' WHEN id<15 THEN 'CONFLICT' ELSE 'PENDING' END FROM media WHERE id<=123");
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    private static View root(Activity a){
        return ((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0);
    }

    private static void await() throws Exception {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150));
        TaskUi.drainAlbumReads();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static LibraryInsights.Snapshot data(LibraryInsightsActivity activity){
        return ReflectionHelpers.getField(activity,"current");
    }

    private static View find(View v,String prefix){
        if(v.getContentDescription()!=null&&v.getContentDescription().toString().startsWith(prefix))return v;
        if(v instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            View found=find(group.getChildAt(i),prefix);
            if(found!=null)return found;
        }
        return null;
    }

    private static void draw(View v,String name,int w,int h)throws Exception{
        GalleryInteractionTest.layout(v,w,h);
        v.getViewTreeObserver().dispatchOnPreDraw();
        GalleryInteractionTest.layout(v,w,h);
        String dir=System.getProperty("reviewScreens");
        if(dir==null)return;
        var bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        var file=new File(dir,"insights-"+name+".png");
        file.getParentFile().mkdirs();
        try(var output=new FileOutputStream(file)){
            v.draw(new Canvas(bitmap));
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,output));
        }finally{bitmap.recycle();}
    }

    private static void checkText(View view){
        if(view.getVisibility()!=View.VISIBLE)return;
        if(view instanceof TextView text && text.length()>0 && text.getLayout()!=null){
            for(int n=0;n<text.getLineCount();n++)
                assertEquals(text.getText().toString(),0,text.getLayout().getEllipsisCount(n));
            assertTrue(text.getText().toString(),text.getHeight()>=text.getLayout().getHeight());
        }
        if(view instanceof ViewGroup group)for(int n=0;n<group.getChildCount();n++)checkText(group.getChildAt(n));
    }

    @Test public void navigationPlacesInsightsBetweenScanAndHiddenAndMovesVaultToSettings() throws Exception {
        try(var home=Robolectric.buildActivity(MainActivity.class).setup().visible()){
            var page=home.get();
            SettingsLayoutTest.settle();
            assertTrue(page.findViewById(R.id.btnNavigation).performClick());
            var dialog=ShadowDialog.getLatestDialog();
            var root=dialog.getWindow().getDecorView();
            SettingsLayoutTest.settle();
            draw(root,"drawer",320,920);
            View tile=dialog.findViewById(R.id.navigationInsights);
            assertEquals("图库统计",tile.getContentDescription());
            assertEquals(23,NavigationMenu.IMAGE_STACKS);
            assertEquals(24,NavigationMenu.INSIGHTS);
            var scan=dialog.findViewById(R.id.navigationImport);
            assertSame(scan.getParent(),tile.getParent());
            assertSame(tile.getParent(),dialog.findViewById(R.id.navigationHidden).getParent());
            assertEquals(scan.getWidth(),tile.getWidth(),1);
            assertEquals(scan.getHeight(),tile.getHeight());
            assertNull(dialog.findViewById(R.id.navigationProtection));
            assertTrue(tile.performClick());
            assertFalse(dialog.isShowing());
            assertEquals(LibraryInsightsActivity.class.getName(),Shadows.shadowOf(page).getNextStartedActivity().getComponent().getClassName());
        }
    }

    @Test public void yearsHaveMatchingDestinationsAndSurviveReturnAndRecreate()throws Exception{
        seed();
        try(var host=Robolectric.buildActivity(LibraryInsightsActivity.class).setup().visible()){
            var a=host.get();await();
            for(var span:LibraryInsights.Span.values()){
                assertTrue(SettingsLayoutTest.text(root(a),span.label).performClick());
                await();
                assertEquals(span.bins,data(a).periods.size());
                assertTrue(SettingsLayoutTest.text(root(a),span.label).isSelected());
                draw(root(a),"range-"+span.bins,390,820);
                checkText(root(a));
                var peak=data(a).periods.stream().max(java.util.Comparator.comparingLong(LibraryInsights.Period::count)).orElseThrow();
                View column=find(root(a),peak.label()+"收录");
                var chart=(View)column.getParent();
                var sample=Bitmap.createBitmap(chart.getWidth(),chart.getHeight(),Bitmap.Config.ARGB_8888);
                try{
                    chart.draw(new Canvas(sample));
                    int center=column.getLeft()+column.getWidth()/2;
                    assertNotEquals("柱形应可见",sample.getPixel(center,3),sample.getPixel(center,40));
                }finally{sample.recycle();}
            }
            var bucket=data(a).periods.get(8);
            assertTrue(bucket.count()>0);
            assertTrue(find(root(a),bucket.label()+"收录").performClick());
            var intent=Shadows.shadowOf(a).getNextStartedActivity();
            assertEquals(bucket.count(),LibraryQuery.parse(intent.getStringExtra("query")).count(f.db));
            host.pause().stop().start().resume();await();
            assertTrue(find(root(a),bucket.label()+"收录").isSelected());
            host.recreate();await();
            assertEquals(10,data(host.get()).periods.size());
            assertTrue(find(root(host.get()),bucket.label()+"收录").isSelected());
        }
    }

    @Test public void darkReportMonthReturnsToSamePositionAndRefreshesEdits() throws Exception {
        seed();
        try(var host=Robolectric.buildActivity(LibraryInsightsActivity.class).setup().visible()){
            var a=host.get();
            await();
            assertNotNull(data(a));
            View view=root(a);
            draw(view,"dark",390,820);
            android.widget.ImageButton refresh=(android.widget.ImageButton)find(view,"刷新统计");
            assertTrue(refresh.isEnabled());
            assertEquals(255,refresh.getImageAlpha());
            assertEquals(1f,refresh.getAlpha(),.001f);
            checkText(view);
            var zero=data(a).periods.get(3);
            assertTrue(find(view,zero.label()+"收录").performClick());
            assertTrue(find(view,zero.label()+"收录").isSelected());
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            var target=data(a).periods.get(8);
            var scroll=(ScrollView)ReflectionHelpers.getField(a,"scroll");
            scroll.scrollTo(0,80);
            int offset=scroll.getScrollY();
            assertTrue(offset>0);
            assertTrue(find(view,target.label()+"收录").performClick());
            Intent intent=Shadows.shadowOf(a).getNextStartedActivity();
            assertEquals(GalleryActivity.class.getName(),intent.getComponent().getClassName());
            var q=LibraryQuery.parse(intent.getStringExtra("query"));
            assertEquals(target.count(),q.count(f.db));
            assertEquals(258,target.count());
            host.pause().stop();
            assertNull(data(a));
            assertNull(find(view,"全部媒体，"));
            f.db.getWritableDatabase().execSQL("UPDATE media SET excluded=1 WHERE date_collected=?",new Object[]{target.start()});
            host.start().resume();
            await();
            draw(view,"returned",390,820);
            assertTrue(find(view,target.label()+"收录").isSelected());
            assertEquals(0,data(a).periods.get(8).count());
            assertEquals(offset,scroll.getScrollY());
            host.recreate();
            await();
            a=host.get();
            draw(root(a),"rotated",390,820);
            assertTrue(find(root(a),target.label()+"收录").isSelected());
            assertEquals(offset,((ScrollView)ReflectionHelpers.getField(a,"scroll")).getScrollY());
        }
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-mdpi",fontScale=1.4f)
    public void narrowLargeFontIncludesEveryCategoryAndMonth()throws Exception{
        seed();
        app.getSharedPreferences("display",0).edit().putString("theme","light").putString(GalleryPalette.PREF,"jade").commit();
        try(var host=Robolectric.buildActivity(LibraryInsightsActivity.class).setup().visible()){
            var a=host.get();await();
            var view=root(a);
            draw(view,"narrow",320,640);
            checkText(view);
            for(var month:data(a).periods)assertTrue(find(view,month.label()+"收录").isFocusable());
            SettingsLayoutTest.text(view,"近10年").performClick();await();
            draw(view,"narrow-years",320,640);
            checkText(view);
            var scroll=(ScrollView)ReflectionHelpers.getField(a,"scroll");
            scroll.scrollTo(0,scroll.getChildAt(0).getHeight());
            draw(view,"narrow-bottom",320,640);
            assertNotNull(find(view,"未评分，"));
            assertTrue(find(view,"刷新统计").performClick());
            await();
            assertNotNull(data(a));
        }
    }

    @Test @Config(qualifiers="zh-rCN-w900dp-h660dp-land-mdpi")
    public void wideToneAndAllPositiveMetricsOpenMatchingFilters()throws Exception{
        seed();
        app.getSharedPreferences("display",0).edit().putString(GalleryTone.PREF,"charcoal").putString(GalleryPalette.PREF,"graphite").commit();
        try(var host=Robolectric.buildActivity(LibraryInsightsActivity.class).setup().visible()){
            var a=host.get();await();
            var view=root(a);
            draw(view,"wide",900,660);
            checkText(view);
            for(var entry:List.of(ALL,IMAGES,VIDEOS,FAVORITES,STACKED,UNTAGGED,UNRATED,FIVE,UNSAVED,PENDING,FAILED,CONFLICT,TIME_UNKNOWN)){
                String prefix=(entry==FAILED||entry==CONFLICT||entry==PENDING?"XMP ":"")+entry.label+"，";
                View link=find(view,prefix);
                assertNotNull(prefix,link);
                assertTrue(prefix,link.performClick());
                var intent=Shadows.shadowOf(a).getNextStartedActivity();
                var q=LibraryQuery.parse(intent.getStringExtra("query"));
                assertEquals(entry.name(),data(a).count(entry),q.count(f.db));
                assertEquals(data(a).query(entry).rule,q.rule);
                assertEquals(data(a).gate.epoch(),intent.getLongExtra("reviewEpoch",Long.MIN_VALUE));
            }
        }
    }

    @Test public void unavailableSelectionShowsRetryAndCannotPublishAPartialCount()throws Exception {
        var provider=LibraryInsightsTest.select(app);
        provider.unavailable=true;
        var m=f.media("available.png");
        f.db.getWritableDatabase().execSQL("UPDATE media SET uri='content://media/external_primary/images/media/2' WHERE id="+m.id);
        try(var host=Robolectric.buildActivity(LibraryInsightsActivity.class).create().start().resume().visible()){
            var a=host.get();await();
            var view=root(a);
            assertNull(data(a));
            assertNull(find(view,"全部媒体，"));
            draw(view,"retry",390,820);
            provider.unavailable=false;
            assertTrue(SettingsLayoutTest.text(view,"重试").performClick());
            await();assertEquals(1,data(a).count(ALL));
            host.pause().stop();
            provider.first=33;
            host.start().resume();await();
            assertEquals(0,data(a).count(ALL));
        }
    }

    @Test public void staleReportCannotOpenAReplacementLibrary()throws Exception{
        f.media("one.png");
        var report=LibraryInsights.read(f.db,java.time.Instant.now(),ZoneId.systemDefault(),new android.os.CancellationSignal());
        var open=new Intent(app,GalleryActivity.class).putExtra("title","全部媒体")
                .putExtra("query",report.query(ALL).json()).putExtra("reviewEpoch",report.gate.epoch()-1);
        try(var host=Robolectric.buildActivity(GalleryActivity.class,open).create()){
            assertTrue(host.get().isFinishing());
            assertNull(ReflectionHelpers.getField(host.get(),"pager"));
        }
    }

    @Test public void realFlatStackPageAllowsSelectionWithoutChangingGlobalOrder()throws Exception{
        var one=f.media("sky.png");var two=f.media("sea.png");f.media("other.png");
        var sql=f.db.getWritableDatabase();
        sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(30,?,0,0)",new Object[]{one.id});
        sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id) VALUES(?,30),(?,30)",new Object[]{one.id,two.id});
        var bitmap=Bitmap.createBitmap(48,48,Bitmap.Config.ARGB_8888);
        for(var m:List.of(one,two)){
            bitmap.eraseColor(m==one?0xff688eb5:0xff93b9b1);
            try(var out=new FileOutputStream(m.path)){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));}
        }
        bitmap.recycle();
        Intent open;
        try(var report=Robolectric.buildActivity(LibraryInsightsActivity.class).setup().visible()){
            await();
            assertTrue(find(root(report.get()),"堆叠成员，").performClick());
            open=Shadows.shadowOf(report.get()).getNextStartedActivity();
        }
        try(var gallery=Robolectric.buildActivity(GalleryActivity.class,open).setup().visible()){
            var a=gallery.get();
            PagedGrid pager=ReflectionHelpers.getField(a,"pager");
            settle(pager);
            assertFalse(pager.query.foldStacks);
            assertEquals(2,pager.displayedTotal());
            assertEquals(Set.of(one.id,two.id),Set.copyOf(pager.searchOrder()));
            draw(root(a),"stack-list",390,820);
            assertTrue(a.findViewById(R.id.btnSelect).performClick());
            var browse=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertNull(browse.getMenu().findItem(2));
            assertNull(browse.getMenu().findItem(8));
            browse.dismiss();
            var multiple=SelectionActions.show(a,a.findViewById(R.id.btnSelect),List.of(one.id,two.id),pager.query,()->{});
            assertNull(multiple.getMenu().findItem(2));
            assertNotNull(multiple.getMenu().findItem(R.id.btnRating));
            multiple.dismiss();
            var order=LibraryQuery.parse(pager.query.json());
            order.sort="name";order.ascending=true;order.grouping="none";
            String before=app.getSharedPreferences("display",0).getString("sort",null);
            a.sortSession(order);settle(pager);
            assertEquals("name",pager.query.sort);
            assertFalse(pager.query.foldStacks);
            assertEquals(before,app.getSharedPreferences("display",0).getString("sort",null));
            MediaAdapter adapter=ReflectionHelpers.getField(a,"adapter");
            adapter.setSelectionMode(true);pager.toggleAll();settle(pager);
            assertEquals(Set.of(one.id,two.id),Set.copyOf(adapter.getSelected()));
            gallery.pause().stop();
            assertNotEquals(View.VISIBLE,a.findViewById(R.id.grid).getVisibility());
            TextView heading=a.findViewById(R.id.title);
            assertEquals("堆叠成员",heading.getText().toString());
            assertNull(heading.getContentDescription());
            assertEquals("",((TextView)a.findViewById(R.id.titleCount)).getText().toString());
            sql.execSQL("UPDATE media SET hidden=1 WHERE id="+two.id);
            gallery.start().resume();settle(pager);
            assertEquals(List.of(one.id),pager.searchOrder());
            assertFalse(adapter.getSelected().contains(two.id));
            assertTrue(a.findViewById(R.id.btnSelect).isEnabled());
            assertTrue(a.findViewById(R.id.btnSort).isEnabled());
            assertEquals(View.VISIBLE,a.findViewById(R.id.grid).getVisibility());
            assertEquals("FOLDED",app.getSharedPreferences("display",0).getString("mediaStackView",""));
        }
    }

    private static void settle(PagedGrid pager)throws Exception{
        for(int i=0;i<3;i++){
            pager.worker.submit(()->{}).get(15,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
        assertTrue(pager.ready());
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-mdpi",fontScale=1.4f)
    public void narrowSixFigureTotalsAndUnknownSizesStayReadable()throws Exception{
        seed();
        try(var host=Robolectric.buildActivity(LibraryInsightsActivity.class).setup().visible()){
            var a=host.get();await();
            var report=data(a);
            var values=new long[LibraryInsights.Bucket.values().length];
            values[ALL.ordinal()]=100000;values[IMAGES.ordinal()]=80000;
            values[VIDEOS.ordinal()]=20000;values[SIZE_UNKNOWN.ordinal()]=121;
            values[TAGGED.ordinal()]=99999;values[UNTAGGED.ordinal()]=1;
            values[UNRATED.ordinal()]=100000;
            var synthetic=new LibraryInsights.Snapshot(report.gate,values,413L<<30,175L<<30,0,report.periods);
            var body=(android.widget.LinearLayout)ReflectionHelpers.getField(a,"body");
            body.removeAllViews();
            new InsightsReport(a,new SearchStyle(a),synthetic).show(body,YearMonth.now());
            draw(root(a),"large-counts",320,640);
            checkText(body);
            for(String number:List.of("100,000","588.00 GB","80,000","413.00 GB")){
                TextView label=(TextView)SettingsLayoutTest.text(body,number);
                assertEquals(number,1,label.getLineCount());
                assertEquals(number,label.length(),label.getLayout().getLineEnd(0));
                assertTrue(number,label.getPaint().measureText(number)<=label.getWidth()+1);
            }
        }
    }

    @Test public void viewerPrunesIneligibleNeighboursAndNeverAddsOutsideTheOpenedList()throws Exception{
        var a=f.media("one.png");var b=f.media("two.png");var other=f.media("outside.png");
        var sql=f.db.getWritableDatabase();
        f.db.setFavorite(a.id,true);f.db.setFavorite(b.id,true);
        var snapshot=LibraryInsights.read(f.db,java.time.Instant.now(),ZoneId.systemDefault(),new android.os.CancellationSignal());
        var intent=new Intent(app,ViewerActivity.class).putExtra("query",snapshot.query(FAVORITES).json())
                .putExtra("selectedId",a.id).putExtra("selection",SelectionStore.save(app,List.of(a.id,b.id)));
        try(var host=Robolectric.buildActivity(ViewerActivity.class,intent).setup().visible()){
            ViewerActivity viewer=host.get();
            settleViewer(viewer);
            assertArrayEquals(new long[]{a.id,b.id},ReflectionHelpers.getField(viewer,"ids"));
            host.pause().stop();
            assertEquals(View.INVISIBLE,viewer.findViewById(android.R.id.content).getVisibility());
            sql.execSQL("UPDATE media SET offline=1 WHERE id="+b.id);
            f.db.setFavorite(other.id,true);
            host.start().resume();settleViewer(viewer);
            assertArrayEquals(new long[]{a.id},ReflectionHelpers.getField(viewer,"ids"));
            assertTrue(viewer.viewing(a.id));
        }
    }

    private static void settleViewer(ViewerActivity viewer)throws Exception{
        for(int i=0;i<3;i++)for(String name:List.of("io","filesWorker")){
            java.util.concurrent.ExecutorService worker=ReflectionHelpers.getField(viewer,name);
            worker.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }

    @Test public void clearOnPausePrivacyChangeAndStaleCallbacksNeverRestoreNumbers()throws Exception{
        var m=f.media("hidden.png");
        f.db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id="+m.id);
        try(var host=Robolectric.buildActivity(LibraryInsightsActivity.class).setup().visible()){
            var a=host.get();
            host.pause().stop();await();
            assertNull(data(a));
            host.start().resume();await();
            assertEquals(0,data(a).count(ALL));
            draw(root(a),"empty",390,820);
            LibraryInsightsTest.toggleHidden();
            await();
            assertEquals(1,data(a).count(ALL));
            LibraryInsightsTest.toggleHidden();
            assertNull(data(a));
            assertNull(find(root(a),"全部媒体，"));
            await();
            assertEquals(0,data(a).count(ALL));
            var added=f.media("new.png");
            a.onFilesChanged();a.onFilesChanged();
            await();assertEquals(1,data(a).count(ALL));
            f.db.setFavorite(added.id,true);
            find(root(a),"刷新统计").performClick();
            await();assertEquals(1,data(a).count(FAVORITES));
        }
    }
}
