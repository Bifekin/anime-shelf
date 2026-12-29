package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import com.animeshelf.app.security.AppLockManager;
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
public class ShuffleViewerTest {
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
        Bitmap image=Bitmap.createBitmap(280,320,Bitmap.Config.ARGB_8888);
        image.eraseColor(0xff395979 + n*0x132009);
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
            ShuffleViewer.open(a,new ShuffleSession(a,q,favorites?"收藏夹":"全部图片"),0,0);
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
    private ActivityController<ViewerActivity> open(boolean favorites) throws Exception {
        long start=System.nanoTime();
        var host=Robolectric.buildActivity(ViewerActivity.class,intent(favorites)).setup();
        var a=host.get();
        GalleryInteractionTest.layout(a.findViewById(android.R.id.content),360,800);
        long click=System.nanoTime();
        ready(a);
        System.out.println("SHUFFLE viewer fixture startupMs="+(click-start)/1000000+" visibleAfterSetupMs="+(System.nanoTime()-click)/1000000);
        return host;
    }
    private static void move(ViewerActivity a,int pos) throws Exception {
        a.jumpTo(pos);
        await(()->a.shuffle.state.index==pos&&!a.shuffle.busy());
        ready(a);
    }

    private static android.app.AlertDialog latest(){
        return org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
    }
    private static View ranges(ViewerActivity a){
        a.more();
        var popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
        var menu=popup.getMenu();
        var entry=menu.getItem(0);
        assertEquals("范围筛选",entry.getTitle());
        assertTrue(menu.performIdentifierAction(entry.getItemId(),0));
        popup.dismiss();
        assertTrue(a.shuffle.editing());
        return latest().getWindow().getDecorView();
    }
    private static boolean timed(ViewerActivity a){
        android.os.Handler timer=ReflectionHelpers.getField(a,"slideHandler");
        return timer.hasCallbacks(ReflectionHelpers.getField(a,"advance"));
    }

    @Test public void viewerMergesAlbumAndRatingOnceWithoutStartingAnInactiveSlideshow()throws Exception{
        long first=make(1,true),second=make(2,true),other=make(3,true);
        long album=f.db.createAlbum("雨后",null,false,null);
        f.db.addToAlbum(album,List.of(first,second));
        f.db.setRating(first,5);
        f.db.setRating(other,5);
        ShuffleMemoryTest.clear(f.db);
        try(var host=open(false)){
            var a=host.get();
            TextView title=a.findViewById(R.id.title);
            TextView counter=a.findViewById(R.id.counter);
            assertEquals("随机浏览",title.getText().toString());
            assertFalse(MarqueeTitleUi.isEnabled(title));
            assertFalse(title.isClickable()||title.isLongClickable()||counter.isClickable()||counter.isLongClickable());
            var session=a.shuffle.state.session;
            var before=session.round;
            session.settings=new ShuffleSettings.Store(f.db,before.source(),false);
            long number=session.number;
            var root=ranges(a);
            assertOpen(root,null);
            selectOption(root,"评级","5 星");
            selectOption(root,"堆叠","每张独立");
            ShuffleGridTest.choose(root,"相册",album);
            assertNotNull(SettingsLayoutTest.text(root,"已选 1 项"));
            assertSame(before,session.round);
            assertEquals(number,session.number);
            ShufflePanelTest.draw(root,"viewer-filter-album",360,710);
            var confirm=SettingsLayoutTest.text(root,"应用并重排");
            assertTrue(confirm.performClick());
            confirm.performClick();
            await(()->session.number>number);
            ready(a);
            assertEquals(number+1,session.number);
            assertEquals(Map.of(album,false),session.round.source().limits.albums());
            assertEquals(new ShuffleSession.Options(false,1<<5,true),session.round.options());
            assertArrayEquals(new long[]{first},session.round.order().ids());
            assertTrue(a.viewing(first));
            assertFalse(timed(a));
            ShuffleMemoryTest.drain();
            var cold=new ShuffleSession(a,before.source().entryQuery(),session.label);
            var store=new ShuffleSettings.Store(f.db,cold.round.source(),false);
            var restored=store.restore(cold.round,new android.os.CancellationSignal());
            assertEquals(ShuffleSettings.of(session.round),ShuffleSettings.of(restored.round()));
            assertArrayEquals(new long[]{first},restored.round().order().ids());
            assertEquals(first,restored.anchor().member());
            root=ranges(a);
            assertOpen(root,null);
            summary(root,"相册","雨后");
            toggleRow(root,"评级");
            assertTrue(option(root,"5 星").isSelected());
            toggleRow(root,"堆叠");
            assertTrue(option(root,"每张独立").isSelected());
            SettingsLayoutTest.text(root,"取消").performClick();
            assertFalse(timed(a));
            host.recreate();
            ready(host.get());
            assertTrue(host.get().viewing(first));
            assertEquals(number+1,session.number);
        }finally{ShuffleMemoryTest.drain();}
    }

    @Test public void scopePausesSlideshowAndEmptyDraftRetainsRoundAndTimer()throws Exception{
        for(int i=0;i<5;i++)make(i,false);
        try(var host=open(false)){
            var a=host.get();
            var session=a.shuffle.state.session;
            var order=session.round.order();
            long number=session.number;
            a.toggleSlideshow();
            assertTrue(timed(a));
            var form=ranges(a);
            assertFalse(timed(a));
            var picker=ShuffleGridTest.picker(form,"文件夹");
            assertFalse(timed(a));
            assertTrue(picker.close.performClick());
            assertOpen(form,"文件夹");
            assertFalse(timed(a));
            toggleRow(form,"文件夹");
            assertOpen(form,null);
            assertFalse(timed(a));
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(12));
            assertEquals(0,a.shuffle.state.index);
            assertFalse(timed(a));
            SettingsLayoutTest.text(form,"取消").performClick();
            assertTrue(timed(a));
            form=ranges(a);
            selectOption(form,"评级","5 星");
            SettingsLayoutTest.text(form,"应用并重排").performClick();
            ready(a);
            assertTrue(timed(a));
            assertSame(order,session.round.order());
            assertEquals(number,session.number);
            assertTrue(a.viewing(order.gridId(0)));
            a.toggleSlideshow();
            move(a,order.size()-1);
            assertTrue(SettingsLayoutTest.text(a.findViewById(R.id.viewerBottom),"再来一轮").performClick());
            ready(a);
            assertEquals(number+1,session.number);
            assertFalse(timed(a));
        }
    }

    @Test public void recreatingViewerRestoresUnappliedDraftAndOpenRowWithoutStartingSlideshow()throws Exception{
        for(int i=1;i<=4;i++)make(i,true);
        try(var host=open(false)){
            var a=host.get();
            move(a,1);
            var session=a.shuffle.state.session;
            var order=session.round.order();
            long before=session.number;
            var old=ranges(a);
            selectOption(old,"收藏","只看收藏");
            selectOption(old,"评级","未评级");
            option(old,"5 星").performClick();
            assertTrue(option(old,"应用并重排").isEnabled());
            var oldDialog=latest();
            host.recreate();
            var resumed=host.get();
            ready(resumed);
            await(()->resumed.shuffle.editing()&&latest()!=oldDialog&&latest().isShowing());
            assertFalse(oldDialog.isShowing());
            var form=latest().getWindow().getDecorView();
            assertOpen(form,"评级");
            assertTrue(option(form,"未评级").isSelected());
            assertTrue(option(form,"5 星").isSelected());
            summary(form,"收藏","只看收藏");
            assertTrue(option(form,"应用并重排").isEnabled());
            assertFalse(timed(resumed));
            assertEquals(before,resumed.shuffle.state.session.number);
            assertSame(order,resumed.shuffle.state.order);
            assertTrue(resumed.viewing(order.gridId(1)));
            option(form,"取消").performClick();
            assertFalse(timed(resumed));
            assertFalse(resumed.shuffle.editing());
            assertEquals(before,resumed.shuffle.state.session.number);
            assertEquals(new ShuffleSession.Options(false,0,false),resumed.shuffle.state.session.round.options());
        }
    }

    @Test public void badNewImageCannotReplaceTheRoundAndRetryUsesOnlyTheNewAlbum()throws Exception{
        make(1,true);
        make(2,true);
        long added=make(3,false);
        long album=f.db.createAlbum("朝霞",null,false,null);
        f.db.addToAlbum(album,List.of(added));
        try(var host=open(false)){
            var a=host.get();
            var session=a.shuffle.state.session;
            if(a.viewing(added))move(a,1);
            var old=session.round;
            long number=session.number;
            var path=new File(f.db.getMedia(added).path).toPath();
            var original=java.nio.file.Files.readAllBytes(path);
            java.nio.file.Files.write(path,new byte[]{1,2,3});
            var next=new ShuffleSettings(new ShuffleScope("",album,false,0,0),old.options());
            a.shuffle.restart(next);
            await(()->!a.shuffle.busy());
            assertNotNull(latest());
            assertTrue(latest().isShowing());
            assertSame(old,session.round);
            assertEquals(number,session.number);
            java.nio.file.Files.write(path,original);
            retry(latest());
            ready(a);
            assertTrue(a.viewing(added));
            assertEquals(number+1,session.number);
            assertEquals(next,ShuffleSettings.of(session.round));
            assertArrayEquals(new long[]{added},session.round.order().ids());
        }
    }

    @Test public void leavingBeforePublicationRejectsLateScopeAndChildMenusCannotRedraw()throws Exception{
        make(1,true);
        make(2,false);
        try(var host=open(false)){
            var a=host.get();
            var session=a.shuffle.state.session;
            var old=session.round;
            long number=session.number;
            session.child=true;
            a.more();
            var popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertNotEquals("范围筛选",popup.getMenu().getItem(0).getTitle());
            popup.dismiss();
            a.shuffle.another();
            assertFalse(a.shuffle.busy());
            session.child=false;
            a.shuffle.restart(new ShuffleSettings(ShuffleScope.NONE,new ShuffleSession.Options(true,0,false)));
            a.finish();
            host.pause().stop();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
            assertSame(old,session.round);
            assertEquals(number,session.number);
        }
    }

    @Test public void swipeCancelAndRoundTripCountOnlyDisplayedImagesAndKeepFrozenOrder() throws Exception {
        for(int i=0;i<6;i++)make(i,false);
        int before=f.scalar("SELECT total_changes()");
        try(var host=open(false)) {
            var a=host.get();
            var pager=(PhotoPager)a.findViewById(R.id.photoPager);
            long[] ids=a.shuffle.state.order.ids().clone();
            assertTrue(a.viewing(ids[0]));
            assertArrayEquals(new long[]{ids[0]},ShuffleHistory.snapshot().ids());
            pager.settle(0);
            if(pager.animator!=null)pager.animator.end();
            assertEquals(0,a.shuffle.state.index);
            assertEquals(1,ShuffleHistory.snapshot().ids().length);
            move(a,1);
            move(a,2);
            move(a,1);
            assertTrue(a.viewing(ids[1]));
            move(a,2);
            assertTrue(a.viewing(ids[2]));
            assertArrayEquals(ids,a.shuffle.state.order.ids());
            assertEquals(3,ShuffleHistory.snapshot().ids().length);
            host.recreate();
            a=host.get();
            ready(a);
            assertTrue(a.viewing(ids[2]));
            assertArrayEquals(ids,a.shuffle.state.order.ids());
            assertEquals(3,ShuffleHistory.snapshot().ids().length);
            assertEquals(before,f.scalar("SELECT total_changes()"));
        }
    }

    @Test public void favoriteVersionsAreScopedAndEditsFollowActualImage() throws Exception {
        long cover=make(1,false),b=make(2,true),c=make(3,true);
        long stack=new StackRepository(f.db).group(List.of(cover,b,c),null);
        f.db.getWritableDatabase().execSQL("UPDATE media_stacks SET cover_media_id="+cover+" WHERE id="+stack);
        try(var host=open(true)){
            var a=host.get();
            var session=a.shuffle;
            assertEquals(1,session.state.order.size());
            assertEquals(2,session.members());
            assertNull(session.checked(cover));
            long chosen=a.viewing(b)?c:b;
            session.version(chosen);
            ready(a);
            assertTrue(a.viewing(chosen));
            assertEquals(0,session.state.index);
            assertNull(session.checked(cover));
            a.quickRating(5);ViewerRenderingTest.ratingWritten();
            assertEquals(5,f.db.getMedia(chosen).rating);
            assertEquals(0,f.db.getMedia(cover).rating);
            assertEquals(0,f.db.getMedia(chosen==c?b:c).rating);
            assertEquals("随机浏览",((TextView)a.findViewById(R.id.title)).getText().toString());
            assertEquals("1 / 1",((TextView)a.findViewById(R.id.counter)).getText().toString());
            ShufflePanelTest.draw(a.findViewById(android.R.id.content),"favorite-viewer",360,800);
            a.toggleSlideshow();
            assertFalse((Boolean)ReflectionHelpers.getField(a,"slideshow"));
            session.restart(new ShuffleSettings(ShuffleScope.NONE,new ShuffleSession.Options(false,0,true)));
            ready(a);
            assertEquals(2,session.state.order.size());
            assertNull(session.checked(cover));
        }
    }

    @Test public void unstarCanBeUndoneButLeavingShrinksTheRoundAndRejectsNewcomers() throws Exception {
        make(1,true); make(2,true); make(3,true);
        long fourth=make(4,false);
        try (var host=open(true)) {
            var a=host.get();
            long[] old=a.shuffle.state.order.ids().clone();
            a.findViewById(R.id.btnFav).performClick();
            assertFalse(f.db.getMedia(old[0]).favorite);
            assertTrue(a.viewing(old[0]));
            a.findViewById(R.id.btnFav).performClick();
            assertTrue(f.db.getMedia(old[0]).favorite);
            a.findViewById(R.id.btnFav).performClick();
            f.db.setFavorite(fourth,true);
            a.shuffle.go(1);
            ready(a);
            assertArrayEquals(new long[]{old[1],old[2]},a.shuffle.state.order.ids());
            assertTrue(a.viewing(old[1]));
            a.shuffle.restart(new ShuffleSettings(ShuffleScope.NONE,new ShuffleSession.Options(true,1<<5,false)));
            ready(a);
            assertTrue(a.viewing(old[1]));
            assertEquals(2,a.shuffle.state.order.size());
        }
    }

    @Test public void graceSurvivesLossOfANeighborButNotTheCurrentImage() throws Exception {
        make(1,true); make(2,true); make(3,true);
        try (var host=open(true)) {
            var a=host.get();
            long[] ids=a.shuffle.state.order.ids().clone();
            a.findViewById(R.id.btnFav).performClick();
            var db=f.db.getWritableDatabase();
            db.execSQL("UPDATE media SET hidden=1 WHERE id="+ids[1]);
            a.onFilesChanged();
            ready(a);
            assertTrue(a.viewing(ids[0]));
            assertArrayEquals(new long[]{ids[0],ids[2]},a.shuffle.state.order.ids());
            db.execSQL("UPDATE media SET hidden=1 WHERE id="+ids[0]);
            a.onFilesChanged();
            ready(a);
            assertTrue(a.viewing(ids[2]));
        }
    }

    @Test public void lostTicketEmptyFavoritesOrLockDoNotSelectAnUnrelatedPicture() throws Exception {
        make(1,false);
        Intent intent=intent(true);
        try (var host=Robolectric.buildActivity(ViewerActivity.class,intent).setup()) {
            await(()->host.get().isFinishing());
            assertFalse(host.get().hasCurrentMedia());
        }
        try(var host=Robolectric.buildActivity(ViewerActivity.class,intent.putExtra("ids",new long[]{1})).setup()) {
            assertTrue(host.get().isFinishing());
            assertFalse(host.get().hasCurrentMedia());
        }
        try (var host=open(false)) {
            AppLockManager.lockNow();
            host.get().onThemePrivacyChanged();
            assertTrue(host.get().isFinishing());
            assertFalse(host.get().hasCurrentMedia());
            assertEquals(0,ShuffleHistory.snapshot().ids().length);
        }
    }

    @Test public void hideCurrentImmediatelyClearsBothStripsAndChoosesSibling() throws Exception {
        long b=make(1,false),c=make(2,false);
        new StackRepository(f.db).group(List.of(b,c),null);
        try(var host=open(false)) {
            var a=host.get();
            long hidden=a.viewing(b)?b:c;
            f.db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id="+hidden);
            a.onFilesChanged();
            assertFalse(a.hasCurrentMedia());
            assertNull(((PhotoPager)a.findViewById(R.id.photoPager)).image.getDrawable());
            assertEquals(0,((ViewerFilmstrip)a.findViewById(R.id.viewerFilmstrip)).getAdapter().getItemCount());
            ready(a);
            assertTrue(a.viewing(hidden==b?c:b));
            assertEquals(1,a.shuffle.members());
            assertNull(a.viewerItem(hidden));
        }
    }

    private static android.app.AlertDialog pausedForRetry(ViewerActivity a) throws Exception {
        await(()->!a.shuffle.busy());
        var dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());
        assertFalse(a.hasCurrentMedia());
        return dialog;
    }

    private static void retry(android.app.AlertDialog dialog) {
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void unreadableNeighborsRemainInPlaceAndCanBeRetriedInTheSameRound()throws Exception{
        for(int i=0;i<12;i++)make(i,false);
        var sql=f.db.getWritableDatabase();
        try(var host=open(false)){
            var a=host.get();
            long[] old=a.shuffle.state.order.ids().clone();
            String near=" WHERE id IN ("+old[2]+","+old[3]+")";
            sql.execSQL("UPDATE media SET uri=uri||'.missing'"+near);
            a.onFilesChanged();ready(a);
            assertArrayEquals(old,a.shuffle.state.order.ids());assertNull(a.shuffle.checked(old[2]));
            a.shuffle.go(2);
            var pause=pausedForRetry(a);
            sql.execSQL("UPDATE media SET uri=substr(uri,1,length(uri)-8)"+near);
            retry(pause);ready(a);
            assertArrayEquals(old,a.shuffle.state.order.ids());
            assertTrue(a.viewing(old[2]));assertNotNull(a.shuffle.checked(old[3]));
        }
    }

    @Test public void retryAfterTemporaryOutageRecoversEveryCandidate() throws Exception {
        int created=0;
        var db=f.db.getWritableDatabase();
        for(int count:new int[]{1,4,6,10,20}) {
            while(created<count) make(++created,false);
            db.execSQL("UPDATE media SET uri=uri||'.missing'");
            try(var host=Robolectric.buildActivity(ViewerActivity.class,intent(false)).setup()) {
                var a=host.get();
                var dialog=pausedForRetry(a);
                db.execSQL("UPDATE media SET uri=substr(uri,1,length(uri)-8)");
                make(++created,false);
                retry(dialog);
                ready(a);
                assertEquals(count,a.shuffle.state.order.size());
            }
        }
    }

    @Test public void retryPreservesFrozenOrderAndPositionWithoutAddingNewFiles() throws Exception {
        for(int i=0;i<12;i++) make(i,false);
        var db=f.db.getWritableDatabase();
        try(var host=open(false)) {
            var a=host.get();
            move(a,3);
            long[] ids=a.shuffle.state.order.ids().clone();
            db.execSQL("UPDATE media SET uri=uri||'.missing'");
            a.onFilesChanged();
            var dialog=pausedForRetry(a);
            db.execSQL("UPDATE media SET uri=substr(uri,1,length(uri)-8)");
            make(12,false);
            retry(dialog);
            ready(a);
            assertArrayEquals(ids,a.shuffle.state.order.ids());
            assertTrue(a.viewing(ids[3]));
        }
    }

    @Test public void waitingForRetrySurvivesRotationAndNeverSubstitutesHiddenOrNewFiles() throws Exception {
        make(1,false);
        var db=f.db.getWritableDatabase();
        db.execSQL("UPDATE media SET uri=uri||'.missing'");
        try(var host=Robolectric.buildActivity(ViewerActivity.class,intent(false)).setup()) {
            var first=pausedForRetry(host.get());
            db.execSQL("UPDATE media SET uri=substr(uri,1,length(uri)-8),hidden=1");
            make(2,false);
            host.recreate();
            var a=host.get();
            var dialog=pausedForRetry(a);
            assertNotSame(first,dialog);
            retry(dialog);
            await(()->!a.shuffle.busy());
            assertTrue(a.isFinishing());
            assertFalse(a.hasCurrentMedia());
            assertEquals(0,ShuffleHistory.snapshot().ids().length);
        }
    }

    @Test public void repeatedPhysicalFailuresPauseRatherThanWalkingTheEntireLibrary() throws Exception {
        for (int i=0;i<10;i++) f.media("lost-"+i+".png");
        f.db.getWritableDatabase().execSQL("UPDATE media SET uri=uri||'.missing'");
        try(var host=Robolectric.buildActivity(ViewerActivity.class,intent(false)).setup()){
            var a=host.get();
            var first=pausedForRetry(a);
            retry(first);
            var dialog=pausedForRetry(a);
            assertNotSame(first,dialog);
            assertEquals(0,ShuffleHistory.snapshot().ids().length);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30));
            assertFalse(a.shuffle.busy());
            assertTrue(dialog.isShowing());
            dialog.cancel();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(a.isFinishing());
        }
    }

    @Test public void autoRatingAndSimultaneousTimerAdvanceOnceThenPauseOnBackground() throws Exception {
        for(int i=0;i<4;i++)make(i,false);
        f.context.getSharedPreferences("display",0).edit().putBoolean("advanceRating",true).commit();
        try(var host=open(false)) {
            var a=host.get();
            long[] sequence=a.shuffle.state.order.ids().clone();
            a.toggleSlideshow();
            a.quickRating(4);
            ((Runnable)ReflectionHelpers.getField(a,"advance")).run();
            await(()->a.shuffle.state.index==1&&!a.shuffle.busy());
            assertTrue(a.viewing(sequence[1]));
            assertEquals(4,f.db.getMedia(sequence[0]).rating);
            assertEquals(0,f.db.getMedia(sequence[1]).rating);
            host.pause().stop();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20));
            host.start().resume();
            ready(a);
            assertTrue(a.viewing(sequence[1]));
            assertFalse((Boolean)ReflectionHelpers.getField(a,"slideshow"));
        }
    }
}
