package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import org.robolectric.shadows.ShadowAlertDialog;
import android.app.AlertDialog;
import java.io.*;
import java.time.Duration;
import java.util.*;
import java.util.function.BooleanSupplier;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.util.ReflectionHelpers;
import static com.animeshelf.app.ShufflePanelTest.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-night-mdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ShuffleGridTest {
    final LibraryDatabaseTest f=new LibraryDatabaseTest();

    @Before public void init() throws Exception {
        f.setup();
        ShuffleHistory.invalidate();
        f.context.getSharedPreferences("browseState",0).edit().clear().commit();
        ShuffleMemoryTest.clear(f.db);
        f.context.getSharedPreferences("viewer",0).edit().clear().putBoolean("filmstrip",true).commit();
        f.context.getSharedPreferences("display",0).edit().putBoolean("advanceRating",false).commit();
    }
    @After public void cleanup() { ShuffleHistory.invalidate(); ShuffleMemoryTest.drain(); f.close(); }
    ActivityController<ShuffleGridActivity> openScope(LibraryQuery source){
        try(var entry=Robolectric.buildActivity(Activity.class).setup()){
            assertNotNull(source);
            ShuffleGridActivity.open(entry.get(),source,"原相册");
            Intent launch=Shadows.shadowOf(entry.get()).getNextStartedActivity();
            assertEquals(source==null,(launch.getFlags()&Intent.FLAG_ACTIVITY_NO_ANIMATION)!=0);
            return Robolectric.buildActivity(ShuffleGridActivity.class,launch).setup();
        }
    }
    private ActivityController<MainActivity> home(){
        var host=Robolectric.buildActivity(MainActivity.class,new Intent(f.context,MainActivity.class).putExtra("section",3)).setup();
        assertTrue(host.get().findViewById(R.id.navTabShuffle).performClick());
        assertNull(Shadows.shadowOf(host.get()).getNextStartedActivity());
        return host;
    }
    static void steady(ShuffleGridController c)throws Exception{
        await(()->!c.loading()&&c.interactive());
        GalleryInteractionTest.layout(c.activity.findViewById(android.R.id.content),360,800);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50));
        await(()->!c.loading()&&c.interactive());
    }
    static void plainTitle(Activity activity){
        TextView title=activity.findViewById(R.id.title);
        assertEquals("随机浏览",title.getText().toString());
        assertFalse(MarqueeTitleUi.isEnabled(title));
        assertFalse(title.isClickable());
        assertFalse(title.isLongClickable());
        var counter=activity.findViewById(R.id.titleCount);
        assertTrue(counter==null||counter.getVisibility()==View.GONE);
        var filter=activity.findViewById(R.id.btnSort);
        if(filter!=null){
            assertEquals(View.GONE,filter.getVisibility());
            assertFalse(filter.hasOnClickListeners());
            assertFalse(filter.isFocusable());
        }
    }
    static View rangePanel(ShuffleGridController c){
        plainTitle(c.activity);
        assertTrue(c.activity.findViewById(c.state.home?R.id.topBadge:R.id.btnSelect).performClick());
        var popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
        var menu=popup.getMenu();
        var item=menu.getItem(0);
        assertEquals("范围筛选",item.getTitle());
        for(int i=1;i<menu.size();i++)
            assertFalse(Set.of("浏览范围","筛选","范围筛选").contains(menu.getItem(i).getTitle().toString()));
        assertTrue(menu.performIdentifierAction(item.getItemId(),0));
        popup.dismiss();
        assertTrue(dialog().isShowing());
        var root=dialog().getWindow().getDecorView();
        assertNotNull(SettingsLayoutTest.text(root,"范围筛选"));
        assertTrue((dialog().getWindow().getAttributes().flags&android.view.WindowManager.LayoutParams.FLAG_SECURE)!=0);
        return root;
    }

    static RulePage picker(View panel,String field)throws Exception{
        var previous=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        String add="＋ 选择"+field;
        if(bodyText(panel,add)==null)toggleRow(panel,field);
        assertOpen(panel,field);
        assertTrue(option(panel,add).performClick());
        await(()->{
            var dialog=org.robolectric.shadows.ShadowDialog.getLatestDialog();
            return dialog instanceof RulePage&&dialog!=previous&&dialog.isShowing();
        });
        var page=(RulePage)org.robolectric.shadows.ShadowDialog.getLatestDialog();
        android.widget.ListView list=page.findViewById(android.R.id.list);
        assertNotNull(field,list);
        await(()->list.isEnabled()&&list.getCount()>0);
        assertTrue((page.getWindow().getAttributes().flags&android.view.WindowManager.LayoutParams.FLAG_SECURE)!=0);
        return page;
    }

    static void toggleChoice(RulePage page,Object id)throws Exception{
        android.widget.ListView list=page.findViewById(android.R.id.list);
        await(()->list.isEnabled()&&list.getCount()>0);
        for(int i=0;i<list.getCount();i++){
            long rowId=list.getItemIdAtPosition(i);
            String key=list.getItemAtPosition(i) instanceof ScopeCatalog.Row row
                    ?row.item().id():Long.toString(rowId);
            if(!key.equals(id.toString()))continue;
            assertTrue(list.performItemClick(list.getAdapter().getView(i,null,list),i,rowId));
            assertTrue(page.isShowing());
            return;
        }
        fail("Missing choice "+id);
    }

    static void choose(View panel,String field,Object... ids)throws Exception{
        var page=picker(panel,field);
        for(var id:ids)toggleChoice(page,id);
        assertTrue(page.confirm.performClick());
        assertFalse(page.isShowing());
        assertTrue(panel.isAttachedToWindow());
        assertOpen(panel,field);
    }

    @Test public void bottomRangeIsRememberedAcrossReentryWithoutChangingOrdinaryAllMedia()throws Exception{
        var one=make(1,true);
        make(2,true);
        make(3,false);
        long tag=f.db.createTag("星空");
        f.db.addTagToMedia(one,tag,"MANUAL",1);
        f.db.setRating(one,5);
        try(var host=home()){
            var a=host.get().shuffle;
            steady(a);
            assertEquals(3,a.session.round.size());
            var previous=a.session.round;
            long round=a.session.number;
            var root=rangePanel(a);
            assertFalse(SettingsLayoutTest.text(root,"应用并重排").isEnabled());
            assertOpen(root,null);
            selectOption(root,"收藏","只看收藏");
            selectOption(root,"评级","5 星");
            selectOption(root,"堆叠","每张独立");
            var picker=picker(root,"标签");
            android.widget.ListView rows=picker.findViewById(android.R.id.list);
            assertEquals(1,rows.getCount());
            assertEquals(tag,rows.getItemIdAtPosition(0));
            toggleChoice(picker,tag);
            assertNull(SettingsLayoutTest.text(root,"星空"));
            assertTrue(picker.confirm.performClick());
            assertOpen(root,"标签");
            summary(root,"标签","已选 1 项");
            ShufflePanelTest.draw(root,"scope-selected",360,710);
            assertNotNull(bodyText(root,"星空"));
            assertSame(previous,a.session.round);
            assertEquals(round,a.session.number);
            var apply=SettingsLayoutTest.text(root,"应用并重排");
            assertTrue(apply.performClick());
            apply.performClick(); // A queued second tap must not start another draw.
            steady(a);
            assertEquals(round+1,a.session.number);
            assertEquals(1,a.session.round.size());
            assertEquals(one,a.session.round.order().gridId(0));
            assertEquals(new ShuffleSession.Options(true,1<<5,true),a.session.round.options());
            var old=a.session.round;
            var noHits=new ShuffleScope("primary|Elsewhere",0,false,0,0);
            a.applyRange(new ShuffleSettings(noHits,old.options()));
            steady(a);
            assertSame(old,a.session.round);
            root=rangePanel(a);
            assertOpen(root,null);
            toggleRow(root,"评级");
            assertTrue(option(root,"5 星").isSelected());
            toggleRow(root,"堆叠");
            assertTrue(option(root,"每张独立").isSelected());
            assertTrue(SettingsLayoutTest.text(root,"重置").performClick());
            assertOpen(root,null);
            toggleRow(root,"收藏");
            assertTrue(option(root,"不限").isSelected());
            toggleRow(root,"堆叠");
            assertTrue(option(root,"每叠一张").isSelected());
            toggleRow(root,"评级");
            assertFalse(option(root,"5 星").isSelected());
            assertTrue(SettingsLayoutTest.text(root,"取消").performClick());
            assertSame(old,a.session.round);
            assertEquals(round+1,a.session.number);
        }
        try(var other=grid(false)){
            assertEquals(3,other.get().controller.session.round.size());
        }
        f.db.getWritableDatabase().execSQL("UPDATE tags SET name='星空改名' WHERE id="+tag);
        try(var host=home()){
            var a=host.get().shuffle;
            steady(a);
            assertEquals(new ShuffleSession.Options(true,1<<5,true),a.session.round.options());
            assertEquals(Set.of(tag),a.session.round.source().limits.tags());
            assertEquals("星空改名",a.session.round.source().names().tag());
            assertEquals(1,a.pager.totalItems());
            assertEquals(one,a.session.round.order().gridId(0));
        }
    }

    @Test public void savedConditionsAreIsolatedByAlbumAndDeletedTagRequiresExplicitReset()throws Exception{
        long first=make(1,true),second=make(2,true),outside=make(3,true);
        long tag=f.db.createTag("日落");
        long album=f.db.createAlbum("原相册",null,false,null);
        long other=f.db.createAlbum("另一个相册",null,false,null);
        f.db.addToAlbum(album,List.of(first,second));
        f.db.addToAlbum(other,List.of(outside,second));
        for(long id:List.of(first,outside))f.db.addTagToMedia(id,tag,"MANUAL",1);
        var q=new LibraryQuery();
        q.mode="album";
        q.id=album;
        var prefs=new ShuffleSettings(new ShuffleScope("primary|Test",0,false,tag,0),
                new ShuffleSession.Options(false,0,false));
        try(var host=openScope(q)){
            var a=host.get();
            steady(a);
            assertEquals(2,a.controller.pager.totalItems());
            a.controller.applyRange(prefs);
            steady(a);
            assertEquals(1,a.controller.pager.totalItems());
            assertEquals(first,a.controller.session.round.order().gridId(0));
        }
        q.id=other;
        try(var host=openScope(q)){
            steady(host.get());
            assertEquals(2,host.get().controller.pager.totalItems());
        }
        q.id=album;
        q.sort="name";
        try(var host=openScope(q)){
            steady(host.get());
            assertEquals(prefs,ShuffleSettings.of(host.get().controller.session.round));
            assertEquals(1,host.get().controller.pager.totalItems());
            assertEquals(first,host.get().controller.session.round.order().gridId(0));
        }
        f.db.getWritableDatabase().execSQL("DELETE FROM tags WHERE id="+tag);
        try(var host=openScope(q)){
            var a=host.get();
            await(()->!a.controller.loading()&&a.controller.canSeek());
            assertNull(a.controller.pager.page);
            assertNotNull(SettingsLayoutTest.text(a.findViewById(R.id.empty),"上次的浏览范围已失效"));
            assertNull(SettingsLayoutTest.text(a.findViewById(R.id.empty),"调整浏览范围"));
            assertEquals(Set.of("primary|Test"),a.controller.session.round.source().limits.folders());
            assertTrue(a.controller.session.round.source().limits.tags().isEmpty());
            var root=rangePanel(a.controller);
            assertNotNull(SettingsLayoutTest.text(root,"清除失效项"));
            assertFalse(SettingsLayoutTest.text(root,"应用并重排").isEnabled());
            assertTrue(SettingsLayoutTest.text(root,"重置").performClick());
            assertTrue(SettingsLayoutTest.text(root,"应用并重排").performClick());
            steady(a);
            assertEquals(2,a.controller.pager.totalItems());
            assertEquals(-1,a.controller.session.round.order().position(outside));
            assertFalse(a.controller.session.settings.hasSaved());
        }
    }

    long make(int n,boolean favorite) throws Exception {
        var m=f.media("sample-"+n+".png");
        Bitmap image=Bitmap.createBitmap(120,148,Bitmap.Config.ARGB_8888);
        int[] colors={0xff527883,0xff656488,0xffb77762,0xff356071,0xff5f748d,0xff7c576c,0xff838159};
        var canvas=new android.graphics.Canvas(image);
        canvas.drawColor(colors[n%colors.length]);
        var p=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setColor(0x75ffd194);
        canvas.drawCircle(28+n*17%68,46+n*13%47,20+n%22,p);
        p.setColor(0x80213b5a);
        canvas.drawCircle(105,165,64+n*23%54,p);
        p.setTextSize(17);
        p.setColor(0xc0ffffff);
        canvas.drawText(String.format(Locale.ROOT,"%03d",n),10,126,p);
        try (var os=new FileOutputStream(m.path)) {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,os));
        }
        if (favorite) f.db.setFavorite(m.id,true);
        return m.id;
    }

    private Intent intent(boolean favorites) {
        var q=new LibraryQuery();
        q.filter=favorites?"favorites":"all";
        q.foldStacks=true;
        try (var parent=Robolectric.buildActivity(Activity.class).setup()) {
            var a=parent.get();
            ShuffleGridActivity.open(a,q,favorites?"收藏夹":"全部图片");
            return Shadows.shadowOf(a).getNextStartedActivity();
        }
    }
    static void await(BooleanSupplier test) throws Exception {
        var main=Shadows.shadowOf(Looper.getMainLooper());
        for (int i=0;i<500;i++) {
            main.idleFor(Duration.ofMillis(10));
            if (test.getAsBoolean()) return;
            Thread.sleep(8);
        }
        fail("Timed out waiting for viewer");
    }
    private static void ready(ViewerActivity a) throws Exception {
        await(()->a.isFinishing()||a.shuffle!=null && a.shuffle.ready());
        assertFalse(a.isFinishing());
        var root=a.findViewById(android.R.id.content);
        GalleryInteractionTest.layout(root,360,800);
        await(()->((PhotoPager)a.findViewById(R.id.photoPager)).image.getDrawable()!=null);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40));
    }
    static void steady(ShuffleGridActivity a) throws Exception {
        await(()->a.isFinishing()||!a.controller.loading()&&a.controller.interactive());
        assertFalse(a.isFinishing());
        GalleryInteractionTest.layout(a.findViewById(android.R.id.content),360,800);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40));
        await(()->!a.controller.loading()&&a.controller.interactive());
        GalleryInteractionTest.layout(a.findViewById(android.R.id.content),360,800);
    }
    ActivityController<ShuffleGridActivity> grid(boolean favorites) throws Exception {
        var host=Robolectric.buildActivity(ShuffleGridActivity.class,intent(favorites)).setup();
        steady(host.get());
        return host;
    }
    private static Intent enter(ActivityController<ShuffleGridActivity> host,int index){
        var a=host.get();
        a.controller.tap(a.controller.pager.page.local(index),false);
        var launch=Shadows.shadowOf(a).getNextStartedActivity();
        assertNotNull(launch);
        assertEquals(ViewerActivity.class.getName(),launch.getComponent().getClassName());
        host.pause().stop();
        assertNull(a.controller.pager.page);
        return launch;
    }
    private static ActivityController<ViewerActivity> view(ActivityController<ShuffleGridActivity> host,int position)
            throws Exception {
        var controller=Robolectric.buildActivity(ViewerActivity.class,enter(host,position)).setup();
        ready(controller.get());
        return controller;
    }
    private static void resume(ActivityController<ShuffleGridActivity> host)throws Exception{
        host.restart().start().resume().visible();
        steady(host.get());
    }
    private static AlertDialog dialog(){
        return ShadowAlertDialog.getLatestAlertDialog();
    }
    private static void capture(ShuffleGridActivity a,String name)throws Exception{
        for(int i=0;i<12;i++){
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30));
            Thread.sleep(12);
        }
        ShufflePanelTest.draw(a.findViewById(android.R.id.content),name,360,800);
    }

    @Test public void justifiedDensityAndSeekingReuseTheDraw()throws Exception{
        for(int i=1;i<=180;i++)make(i,false);
        f.db.getWritableDatabase().execSQL("UPDATE media SET width=CASE id%3 WHEN 0 THEN 320 WHEN 1 THEN 128 ELSE 256 END,height=240");
        new MediaPresentation(com.animeshelf.app.grid.MediaRecyclerView.LAYOUT_JUSTIFIED,6,false,false,2,false).save(f.context);
        try(var host=grid(false)){
            var a=host.get();
            var pager=a.controller.pager;
            var order=a.controller.session.round.order();
            assertEquals(1,pager.windowAlignment());
            assertTrue(pager.grid.isJustified());
            assertTrue(pager.loadedItems()<pager.totalItems());
            for(int at:new int[]{179,0,135,15,95}){
                pager.seek(at);
                steady(a);
                assertSame(order,a.controller.session.round.order());
                assertTrue(pager.loadedItems()<=ShuffleGridWindow.LIMIT);
                assertTrue("target="+at+", first="+pager.firstVisibleIndex()+", last="+pager.lastVisible(),
                        pager.firstVisibleIndex()<=at&&at<=pager.lastVisible());
                assertEquals(order.gridId(at),pager.adapter.getItem(pager.page.local(at)).id);
            }
            for(int height:new int[]{100,280,148}){
                MediaPresentation.saveGalleryHeight(a,height);
                pager.refresh(false);
                steady(a);
                assertSame(order,a.controller.session.round.order());
                assertEquals(6,MediaPresentation.read(a).columns());
                assertEquals(1,pager.windowAlignment());
                assertTrue(pager.screen()>=8&&pager.screen()<=128);
            }
            new MediaPresentation("info",6,false,false,2,false).save(a);
            pager.refresh(false);
            steady(a);
            assertTrue(pager.grid.isInfoList());
            assertEquals(1,pager.windowAlignment());
            for(int target : new int[]{179,0,119}) {
                pager.seek(target);
                steady(a);
                assertSame(order,a.controller.session.round.order());
                assertTrue(pager.loadedItems()<=ShuffleGridWindow.LIMIT);
                assertTrue(pager.firstVisibleIndex()<=target&&target<=pager.lastVisible());
                assertEquals(order.gridId(target),pager.adapter.getItem(pager.page.local(target)).id);
            }
            new MediaPresentation("grid",6,false,false,2,false).save(a);
            pager.refresh(false);
            steady(a);
            assertEquals(6,pager.windowAlignment());
            assertSame(order,a.controller.session.round.order());
        }
    }

    @Test public void restoreFirstRowThenFollowTheDisplayedImageAcrossPageBoundaries()throws Exception{
        for(int i=1;i<=360;i++)make(i,false);
        try(var host=grid(false)){
            var a=host.get();
            var p=a.controller.pager;
            var o=a.controller.session.round.order();
            assertEquals(360,p.totalItems());
            assertTrue(p.loadedItems()<300);
            assertEquals(0,ShuffleHistory.snapshot().ids().length);
            for(int target:new int[]{359,0,324,40,253,236}){
                p.seek(target);
                steady(a);
                assertTrue("target="+target+" window="+p.page.start+".."+p.page.end
                        +" focus="+p.page.focus+" first="+p.firstVisibleIndex()+" last="+p.lastVisible(),
                        target>=p.firstVisibleIndex()&&target<=p.lastVisible());
                assertEquals(o.gridId(target),p.adapter.getItem(p.page.local(target)).id);
                assertSame(o,a.controller.session.round.order());
            }
            var old=p.anchor();
            assertEquals(0,ShuffleHistory.snapshot().ids().length);
            try(var viewer=view(host,236)){
                assertTrue(viewer.get().viewing(o.gridId(236)));
                viewer.get().finish();
            }
            resume(host);
            assertEquals(old,p.anchor());
            try(var viewer=view(host,236)){
                var v=viewer.get();
                for(int j=237;j<=244;j++){
                    final int at=j;
                    v.jumpTo(at);
                    await(()->v.shuffle.state.index==at&&v.shuffle.ready());
                    ready(v);
                    assertTrue(v.viewing(o.gridId(at)));
                }
                v.finish();
            }
            resume(host);
            assertSame(o,a.controller.session.round.order());
            assertTrue(p.firstVisibleIndex()<=244&&p.lastVisible()>=244);
            assertEquals(o.gridId(244),ShuffleHistory.snapshot().ids()[0]);
            try(var viewer=view(host,244)){
                assertTrue(viewer.get().viewing(o.gridId(244)));
                viewer.get().finish();
            }
            resume(host);
            host.recreate();
            steady(host.get());
            assertSame(o,host.get().controller.session.round.order());
            assertTrue(host.get().controller.pager.lastVisible()>=244);
        }
    }

    @Test public void versionHandoffPreservesOnlyEligibleCardsAndFlatPositions()throws Exception{
        long cover=make(1,false),b=make(2,true),c=make(3,true);
        var stack=new StackRepository(f.db).group(List.of(cover,b,c),null);
        f.db.getWritableDatabase().execSQL("UPDATE media_stacks SET cover_media_id="+cover+" WHERE id="+stack);
        for(int i=4;i<=26;i++)make(i,true);
        try(var host=grid(true)){
            var a=host.get();
            var p=a.controller.pager;
            var order=a.controller.session.round.order();
            int at=order.position(b);
            p.seek(at);
            steady(a);
            assertEquals(24,p.totalItems());
            assertEquals(-1,order.position(cover));
            var row=p.adapter.getItem(p.page.local(at));
            assertEquals(2,row.stackVisibleCount);
            var next=row.id==b?c:b;
            p.seek(0);
            steady(a);
            capture(a,"grid");
            var panel=rangePanel(a.controller);
            toggleRow(panel,"收藏");
            assertNotNull(bodyText(panel,"收藏夹限定"));
            assertFalse(option(panel,"只看收藏").isClickable());
            ShufflePanelTest.draw(panel,"grid-filters",360,720);
            dialog().dismiss();
            p.seek(at);
            steady(a);
            a.controller.toggleStack(row);
            steady(a);
            assertEquals(24,p.totalItems());
            assertEquals(25,p.page.layout.size);
            assertEquals(-1,p.page.layout.locate(cover));
            capture(a,"grid-versions");
            try(var viewer=view(host,p.page.layout.locate(next))){
                var v=viewer.get();
                assertTrue(v.viewing(next));
                assertEquals(at,v.shuffle.state.index);
                assertEquals(2,v.shuffle.members());
                v.finish();
            }
            resume(host);
            assertEquals(next,a.controller.session.round.order().gridId(at));
            assertEquals(at,p.page.layout.expanded);
            a.onBackPressed();
            steady(a);
            assertEquals(next,p.adapter.getItem(p.page.local(at)).id);
            a.controller.draw(new ShuffleSession.Options(true,0,true));
            steady(a);
            assertEquals(25,p.totalItems());
            var flat=a.controller.session.round.order();
            try(var viewer=view(host,flat.position(b))){
                var v=viewer.get();
                assertTrue(v.viewing(b));
                v.shuffle.version(c);
                ready(v);
                assertTrue(v.viewing(c));
                v.finish();
            }
            resume(host);
            assertEquals(b,p.page.layout.id(flat.position(b)));
            assertEquals(c,p.page.layout.id(flat.position(c)));
            assertEquals(25,p.page.rows.stream().map(m->m.id).distinct().count());
            assertTrue(p.page.rows.stream().allMatch(m->m.stackVisibleCount<=1));
            assertEquals(cover,f.scalar("SELECT cover_media_id FROM media_stacks WHERE id="+stack));
        }
    }

    @Test public void noUnselectedSiblingWritesAndNoRetryWideningAfterHiddenSelection() throws Exception{
        long b=make(1,false),c=make(2,false);
        new StackRepository(f.db).group(List.of(b,c),null);
        for(int i=3;i<=180;i++)make(i,false);
        try(var host=grid(false)){
            var a=host.get();
            var p=a.controller.pager;
            var order=a.controller.session.round.order();
            int pos=order.position(b);
            int far=pos<90?178:0;
            long selected=order.gridId(pos),sibling=selected==b?c:b;
            p.seek(pos);
            steady(a);
            a.controller.tap(p.page.local(pos),true);
            assertEquals(View.GONE,a.findViewById(R.id.btnSort).getVisibility());
            assertEquals(View.VISIBLE,a.findViewById(R.id.selectionBar).getVisibility());
            p.seek(far);
            steady(a);
            int adjacent=far==0?1:177;
            a.controller.tap(p.page.local(far),false);
            a.controller.tap(p.page.local(adjacent),false);
            assertEquals("3 / 179 ▾",((TextView)a.findViewById(R.id.title)).getText().toString());
            capture(a,"grid-selection");
            f.db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id="+selected);
            a.findViewById(R.id.btnFav).performClick();
            await(()->dialog()!=null&&dialog().isShowing());
            assertEquals(0,f.scalar("SELECT count(*) FROM media WHERE favorite=1"));
            dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            await(()->f.scalar("SELECT count(*) FROM media WHERE favorite=1")==2);
            steady(a);
            assertTrue(f.db.getMedia(order.gridId(far)).favorite);
            assertTrue(f.db.getMedia(order.gridId(adjacent)).favorite);
            assertFalse(f.db.getMedia(sibling).favorite);
            assertEquals(View.GONE,a.findViewById(R.id.selectionBar).getVisibility());
        }
    }

    @Test public void tagEditorRequiresLiveTicketAndReconfirmsAfterLossOfOneSelectedItem() throws Exception{
        long a=make(1,false),b=make(2,false),c=make(3,false);
        new StackRepository(f.db).group(List.of(a,b),null);
        long tag=f.db.createTag("核对样本");
        try(var host=grid(false)){
            var grid=host.get();
            grid.controller.tap(0,true);
            grid.controller.tap(1,false);
            grid.findViewById(R.id.btnTag).performClick();
            var owner=Shadows.shadowOf(grid);
            await(()->owner.peekNextStartedActivity()!=null);
            var intent=owner.getNextStartedActivity();
            assertFalse(intent.hasExtra("selection"));
            assertTrue(intent.hasExtra(ShuffleSelection.EXTRA));
            host.pause().stop();
            try(var next=Robolectric.buildActivity(TagEditorActivity.class,intent).setup()){
                await(()->next.get().draft!=null);
                next.recreate();
                var editor=next.get();
                await(()->editor.draft!=null);
                assertEquals(2,editor.ids.size());
                assertTrue(editor.ids.contains(c));
                assertNotEquals(editor.ids.contains(a),editor.ids.contains(b));
                editor.draft.toggle(tag,false);
                f.db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id="+c);
                editor.commit();
                await(()->dialog()!=null&&dialog().isShowing()&&dialog().getButton(-1)!=null
                        &&"继续".contentEquals(dialog().getButton(-1).getText()));
                assertEquals(0,f.scalar("SELECT count(*) FROM media_tags"));
                dialog().getButton(-1).performClick();
                await(editor::isFinishing);
                assertEquals(1,f.scalar("SELECT count(*) FROM media_tags WHERE tag_id="+tag));
                assertEquals(0,f.scalar("SELECT count(*) FROM media_tags WHERE media_id="+c));
            }
            try(var expired=Robolectric.buildActivity(TagEditorActivity.class,intent).create()){
                assertTrue(expired.get().isFinishing());
            }
            resume(host);
        }
    }

    @Test public void changeInPlaceReplacesOnlyTheFavoriteRepresentative()throws Exception{
        long a=make(1,true),b=make(2,true);
        new StackRepository(f.db).group(List.of(a,b),null);
        try(var host=grid(true)){
            var grid=host.get();
            long shown=grid.controller.pager.adapter.getItem(0).id;
            long other=shown==a?b:a;
            grid.controller.tap(0,true);
            grid.findViewById(R.id.btnFav).performClick();
            await(()->grid.controller.interactive()&&grid.controller.pager.adapter.getItem(0).id==other);
            assertTrue(f.db.getMedia(other).favorite);
            assertFalse(f.db.getMedia(shown).favorite);
            assertEquals(1,grid.controller.pager.totalItems());
            assertEquals(1,grid.controller.pager.adapter.getItem(0).stackVisibleCount);
            assertEquals(-1,grid.controller.session.round.order().position(shown));
            assertEquals(1,grid.controller.session.number);
        }
    }

    @Test public void wholeStackPreferenceStillBookmarksOnlyTheRandomCardOnScreen()throws Exception{
        long a=make(1,false),b=make(2,false);
        new StackRepository(f.db).group(List.of(a,b),null);
        try(var host=grid(false)){
            var activity=host.get();
            StackUi.setWholeGroupEnabled(activity,true);
            long shown=activity.controller.pager.adapter.getItem(0).id;
            activity.controller.tap(0,true);
            var before=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertTrue(activity.findViewById(R.id.btnMoreViewer).performClick());
            await(()->org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu()!=before);
            var menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertTrue(menu.getMenu().performIdentifierAction(PictureBookmarks.MENU,0));
            await(()->PictureBookmarks.contains(f.db,shown));
            assertEquals(List.of(shown),PictureBookmarks.query().ids(f.db));
            assertEquals(0,f.scalar("SELECT count(*) FROM media WHERE favorite=1"));
            assertEquals(View.VISIBLE,activity.findViewById(R.id.selectionBar).getVisibility());
        }
    }
    @Test public void ratingAndOrdinaryAlbumUseOnlyTheExplicitRepresentative()throws Exception{
        long one=make(1,false),two=make(2,false);
        new StackRepository(f.db).group(List.of(one,two),null);
        long album=f.db.createAlbum("收藏集",null,false,null);
        try(var host=grid(false)){
            var a=host.get();
            long shown=a.controller.pager.adapter.getItem(0).id;
            a.controller.tap(0,true);
            assertNotNull(a.findViewById(R.id.btnMoreViewer));
            assertNull(a.findViewById(R.id.btnRating));
            a.controller.selection.rating(5);
            await(()->a.controller.interactive()&&a.controller.pager.adapter.getItem(0).rating==5);
            assertEquals(5,f.db.getMedia(shown).rating);
            assertEquals(0,f.db.getMedia(shown==one?two:one).rating);
            a.controller.tap(0,true);
            var previous=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            a.findViewById(R.id.btnMoreViewer).performClick();
            await(()->org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu()!=previous);
            var popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertTrue(popup.getMenu().performIdentifierAction(R.id.btnAddAlbum,0));
            popup.dismiss();
            await(()->dialog()!=null&&dialog().isShowing()&&dialog().getListView()!=null
                    && dialog().getListView().getCount()==2);
            var albums=dialog().getListView();
            albums.performItemClick(null,0,0);
            await(()->a.controller.interactive()&&a.findViewById(R.id.selectionBar).getVisibility()==View.GONE);
            assertEquals(1,f.scalar("SELECT count(*) FROM album_items WHERE album_id="+album));
            assertEquals(shown,f.scalar("SELECT media_id FROM album_items WHERE album_id="+album));
            assertEquals(1,f.scalar("SELECT count(*) FROM sidecar_jobs WHERE status='PENDING'"));
        }
    }

    @Test public void emptyOldRoundWithNewMatchesOffersRedrawInsteadOfChangingFilters()throws Exception{
        for(int i=0;i<3;i++)make(i,true);
        try(var h=grid(true)){
            var a=h.get();var c=a.controller;
            assertEquals(3,c.session.round.size());
            f.db.getWritableDatabase().execSQL("UPDATE media SET favorite=0");
            for(int i=3;i<8;i++)make(i,true);
            c.reloadAll();steady(a);
            assertEquals(0,c.session.round.size());
            TextView hint=a.findViewById(R.id.emptyHint);
            assertTrue(hint.getText().toString(),hint.getText().toString().contains("重新随机"));
            f.db.getWritableDatabase().execSQL("UPDATE media SET favorite=0");
            c.reloadAll();steady(a);
            assertTrue(hint.getText().toString().contains("范围"));
        }
    }
    @Test public void viewerRedrawPublishesOnlyItsSuccessfulNewRound()throws Exception{
        for(int i=0;i<12;i++)make(i,i<3);
        try(var host=grid(false)){
            var a=host.get();
            long before=a.controller.session.number;
            try(var viewer=view(host,1)){
                var v=viewer.get();
                v.shuffle.restart(new ShuffleSettings(v.shuffle.state.source.limits,
                        new ShuffleSession.Options(true,0,true)));
                await(()->v.shuffle.ready()&&a.controller.session.number==before+1);
                assertEquals(3,a.controller.session.round.size());
                assertTrue(a.controller.session.round.options().favorites());
                v.finish();
            }
            resume(host);
            assertEquals(3,a.controller.pager.totalItems());
            assertEquals(0,a.controller.pager.firstVisibleIndex());
            assertTrue(a.controller.pager.adapter.getItems().stream().allMatch(m->m.favorite));
        }
        try(var again=grid(false)){
            assertEquals(3,again.get().controller.pager.totalItems());
            assertEquals(new ShuffleSession.Options(true,0,true),again.get().controller.session.round.options());
        }
    }

    @Test public void retrySurvivesRotationAndNoOtherImagesAreDrawn() throws Exception{
        var db=f.db.getWritableDatabase();
        int made=0;
        for(int n:new int[]{1,4,6,10,20}){
            while(made<n)make(++made,false);
            db.execSQL("UPDATE media SET uri=uri||'.missing'");
            ShuffleMemoryTest.clear(f.db);
            try(var host=Robolectric.buildActivity(ShuffleGridActivity.class,intent(false)).setup()){
                await(()->dialog()!=null&&dialog().isShowing());
                var order=host.get().controller.session.round.order();
                assertEquals(n,order.size());
                assertNull(host.get().controller.pager.page);
                db.execSQL("UPDATE media SET uri=substr(uri,1,length(uri)-8)");
                long extra=make(++made,false);
                host.recreate();
                assertNull(host.get().controller.pager.page);
                assertTrue(dialog().isShowing());
                dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                steady(host.get());
                assertSame(order,host.get().controller.session.round.order());
                assertEquals(n,host.get().controller.pager.page.rows.size());
                assertEquals(-1,order.position(extra));
            }
        }
    }

    @Test public void emptyFiltersAndInterruptedRedrawKeepPreviousRoundAndExpiredTicketsClose()throws Exception{
        try(var empty=grid(false)){
            assertEquals(0,empty.get().controller.pager.totalItems());
            var area=empty.get().findViewById(R.id.empty);
            assertEquals(View.VISIBLE,area.getVisibility());
            assertNull(SettingsLayoutTest.text(area,"调整浏览范围"));
            assertTrue(SettingsLayoutTest.actions(area).stream().noneMatch(v->v.isShown()));
            plainTitle(empty.get());
        }
        for(int i=0;i<12;i++)make(i,false);
        var entry=intent(false);
        try(var host=Robolectric.buildActivity(ShuffleGridActivity.class,entry).setup()){
            var a=host.get();
            steady(a);
            var old=a.controller.session.round;
            var noHits=rangePanel(a.controller);
            selectOption(noHits,"收藏","只看收藏");
            selectOption(noHits,"评级","5 星");
            selectOption(noHits,"堆叠","每张独立");
            assertTrue(SettingsLayoutTest.text(noHits,"应用并重排").performClick());
            steady(a);
            assertSame(old,a.controller.session.round);
            a.controller.draw(old.options());
            a.onBackPressed();
            steady(a);
            assertSame(old,a.controller.session.round);
            for(int i=0;i<20;i++){
                long prior=a.controller.session.number;
                long first=a.controller.pager.adapter.getItem(0).id;
                a.findViewById(R.id.btnSearch).performClick();
                a.findViewById(R.id.btnSearch).performClick();
                steady(a);
                assertEquals(prior+1,a.controller.session.number);
                assertNotEquals(first,a.controller.pager.adapter.getItem(0).id);
                assertEquals(0,a.controller.pager.firstVisibleIndex());
            }
            assertEquals(0,ShuffleHistory.snapshot().ids().length);
            host.pause().stop();
            ShuffleHistory.invalidate();
            host.restart().start().resume();
            assertTrue(a.isFinishing());
            assertNull(a.controller.pager.page);
        }
        try(var stale=Robolectric.buildActivity(ShuffleGridActivity.class,entry).create()){
            assertTrue(stale.get().isFinishing());
        }
    }
}
