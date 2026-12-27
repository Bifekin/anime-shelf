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
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-night-mdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ShuffleGridTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();

    @Before public void init() throws Exception {
        f.setup();
        ShuffleHistory.invalidate();
        f.context.getSharedPreferences("viewer",0).edit().clear().putBoolean("filmstrip",true).commit();
        f.context.getSharedPreferences("display",0).edit().putBoolean("advanceRating",false).commit();
    }
    @After public void cleanup() { ShuffleHistory.invalidate(); f.close(); }

    private long make(int n,boolean favorite) throws Exception {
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
    private static void await(BooleanSupplier test) throws Exception {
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
    private static void steady(ShuffleGridActivity a) throws Exception {
        await(()->a.isFinishing()||!a.loading()&&a.interactive());
        assertFalse(a.isFinishing());
        GalleryInteractionTest.layout(a.findViewById(android.R.id.content),360,800);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40));
        await(()->!a.loading()&&a.interactive());
        GalleryInteractionTest.layout(a.findViewById(android.R.id.content),360,800);
    }
    private ActivityController<ShuffleGridActivity> grid(boolean favorites) throws Exception {
        var host=Robolectric.buildActivity(ShuffleGridActivity.class,intent(favorites)).setup();
        steady(host.get());
        return host;
    }
    private static Intent enter(ActivityController<ShuffleGridActivity> host,int index){
        var a=host.get();
        a.tap(a.pager.page.local(index),false);
        var launch=Shadows.shadowOf(a).getNextStartedActivity();
        assertNotNull(launch);
        assertEquals(ViewerActivity.class.getName(),launch.getComponent().getClassName());
        host.pause().stop();
        assertNull(a.pager.page);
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

    @Test public void restoreFirstRowThenFollowTheDisplayedImageAcrossPageBoundaries()throws Exception{
        for(int i=1;i<=360;i++)make(i,false);
        try(var host=grid(false)){
            var a=host.get();
            var p=a.pager;
            var o=a.session.round.order();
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
                assertSame(o,a.session.round.order());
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
            assertSame(o,a.session.round.order());
            assertTrue(p.firstVisibleIndex()<=244&&p.lastVisible()>=244);
            assertEquals(o.gridId(244),ShuffleHistory.snapshot().ids()[0]);
            try(var viewer=view(host,244)){
                assertTrue(viewer.get().viewing(o.gridId(244)));
                viewer.get().finish();
            }
            resume(host);
            host.recreate();
            steady(host.get());
            assertSame(o,host.get().session.round.order());
            assertTrue(host.get().pager.lastVisible()>=244);
        }
    }

    @Test public void versionHandoffPreservesOnlyEligibleCardsAndFlatPositions()throws Exception{
        long cover=make(1,false),b=make(2,true),c=make(3,true);
        var stack=new StackRepository(f.db).group(List.of(cover,b,c),null);
        f.db.getWritableDatabase().execSQL("UPDATE media_stacks SET cover_media_id="+cover+" WHERE id="+stack);
        for(int i=4;i<=26;i++)make(i,true);
        try(var host=grid(true)){
            var a=host.get();
            var p=a.pager;
            var order=a.session.round.order();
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
            a.findViewById(R.id.btnSort).performClick();
            var panel=dialog();
            assertTrue(panel.isShowing());
            ShufflePanelTest.draw(panel.getWindow().getDecorView(),"grid-filters",360,720);
            panel.dismiss();
            p.seek(at);
            steady(a);
            a.toggleStack(row);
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
            assertEquals(next,a.session.round.order().gridId(at));
            assertEquals(at,p.page.layout.expanded);
            a.onBackPressed();
            steady(a);
            assertEquals(next,p.adapter.getItem(p.page.local(at)).id);
            a.draw(new ShuffleSession.Options(true,0,true));
            steady(a);
            assertEquals(25,p.totalItems());
            var flat=a.session.round.order();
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
            var p=a.pager;
            var order=a.session.round.order();
            int pos=order.position(b);
            int far=pos<90?178:0;
            long selected=order.gridId(pos),sibling=selected==b?c:b;
            p.seek(pos);
            steady(a);
            a.tap(p.page.local(pos),true);
            assertEquals(View.GONE,a.findViewById(R.id.btnSort).getVisibility());
            assertEquals(View.VISIBLE,a.findViewById(R.id.selectionBar).getVisibility());
            p.seek(far);
            steady(a);
            int adjacent=far==0?1:177;
            a.tap(p.page.local(far),false);
            a.tap(p.page.local(adjacent),false);
            assertEquals("已选 3 张",((TextView)a.findViewById(R.id.title)).getText().toString());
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
            grid.tap(0,true);
            grid.tap(1,false);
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
            long shown=grid.pager.adapter.getItem(0).id;
            long other=shown==a?b:a;
            grid.tap(0,true);
            grid.findViewById(R.id.btnFav).performClick();
            await(()->grid.interactive()&&grid.pager.adapter.getItem(0).id==other);
            assertTrue(f.db.getMedia(other).favorite);
            assertFalse(f.db.getMedia(shown).favorite);
            assertEquals(1,grid.pager.totalItems());
            assertEquals(1,grid.pager.adapter.getItem(0).stackVisibleCount);
            assertEquals(-1,grid.session.round.order().position(shown));
            assertEquals(1,grid.session.number);
        }
    }

    @Test public void ratingAndOrdinaryAlbumUseOnlyTheExplicitRepresentative()throws Exception{
        long one=make(1,false),two=make(2,false);
        new StackRepository(f.db).group(List.of(one,two),null);
        long album=f.db.createAlbum("收藏集",null,false,null);
        try(var host=grid(false)){
            var a=host.get();
            long shown=a.pager.adapter.getItem(0).id;
            a.tap(0,true);
            a.findViewById(R.id.btnRating).performClick();
            var ratings=dialog().getListView();
            ratings.performItemClick(null,5,5);
            await(()->a.interactive()&&a.pager.adapter.getItem(0).rating==5);
            assertEquals(5,f.db.getMedia(shown).rating);
            assertEquals(0,f.db.getMedia(shown==one?two:one).rating);
            a.tap(0,true);
            a.findViewById(R.id.btnAddAlbum).performClick();
            await(()->dialog()!=null&&dialog().isShowing()&&dialog().getListView()!=null
                    && dialog().getListView().getCount()==2);
            var albums=dialog().getListView();
            albums.performItemClick(null,0,0);
            await(()->a.interactive()&&a.findViewById(R.id.selectionBar).getVisibility()==View.GONE);
            assertEquals(1,f.scalar("SELECT count(*) FROM album_items WHERE album_id="+album));
            assertEquals(shown,f.scalar("SELECT media_id FROM album_items WHERE album_id="+album));
            assertEquals(1,f.scalar("SELECT count(*) FROM sidecar_jobs WHERE status='PENDING'"));
        }
    }

    @Test public void viewerRedrawPublishesOnlyItsSuccessfulNewRound()throws Exception{
        for(int i=0;i<12;i++)make(i,i<3);
        try(var host=grid(false)){
            var a=host.get();
            long before=a.session.number;
            try(var viewer=view(host,1)){
                var v=viewer.get();
                v.shuffle.restart(true,0,true);
                await(()->v.shuffle.ready()&&a.session.number==before+1);
                assertEquals(3,a.session.round.size());
                assertTrue(a.session.round.options().favorites());
                v.finish();
            }
            resume(host);
            assertEquals(3,a.pager.totalItems());
            assertEquals(0,a.pager.firstVisibleIndex());
            assertTrue(a.pager.adapter.getItems().stream().allMatch(m->m.favorite));
        }
    }

    @Test public void retrySurvivesRotationAndNoOtherImagesAreDrawn() throws Exception{
        var db=f.db.getWritableDatabase();
        int made=0;
        for(int n:new int[]{1,4,6,10,20}){
            while(made<n)make(++made,false);
            db.execSQL("UPDATE media SET uri=uri||'.missing'");
            try(var host=Robolectric.buildActivity(ShuffleGridActivity.class,intent(false)).setup()){
                await(()->dialog()!=null&&dialog().isShowing());
                var order=host.get().session.round.order();
                assertEquals(n,order.size());
                assertNull(host.get().pager.page);
                db.execSQL("UPDATE media SET uri=substr(uri,1,length(uri)-8)");
                long extra=make(++made,false);
                host.recreate();
                assertNull(host.get().pager.page);
                assertTrue(dialog().isShowing());
                dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                steady(host.get());
                assertSame(order,host.get().session.round.order());
                assertEquals(n,host.get().pager.page.rows.size());
                assertEquals(-1,order.position(extra));
            }
        }
    }

    @Test public void emptyFiltersAndInterruptedRedrawKeepPreviousRoundAndExpiredTicketsClose()throws Exception{
        try(var empty=grid(false)){
            assertEquals(0,empty.get().pager.totalItems());
            assertEquals(View.VISIBLE,empty.get().findViewById(R.id.empty).getVisibility());
        }
        for(int i=0;i<12;i++)make(i,false);
        var entry=intent(false);
        try(var host=Robolectric.buildActivity(ShuffleGridActivity.class,entry).setup()){
            var a=host.get();
            steady(a);
            var old=a.session.round;
            a.draw(new ShuffleSession.Options(true,5,true));
            steady(a);
            assertSame(old,a.session.round);
            a.draw(old.options());
            a.onBackPressed();
            steady(a);
            assertSame(old,a.session.round);
            for(int i=0;i<20;i++){
                long prior=a.session.number;
                long first=a.pager.adapter.getItem(0).id;
                a.findViewById(R.id.btnSearch).performClick();
                a.findViewById(R.id.btnSearch).performClick();
                steady(a);
                assertEquals(prior+1,a.session.number);
                assertNotEquals(first,a.pager.adapter.getItem(0).id);
                assertEquals(0,a.pager.firstVisibleIndex());
            }
            assertEquals(0,ShuffleHistory.snapshot().ids().length);
            host.pause().stop();
            ShuffleHistory.invalidate();
            host.restart().start().resume();
            assertTrue(a.isFinishing());
            assertNull(a.pager.page);
        }
        try(var stale=Robolectric.buildActivity(ShuffleGridActivity.class,entry).create()){
            assertTrue(stale.get().isFinishing());
        }
    }
}
