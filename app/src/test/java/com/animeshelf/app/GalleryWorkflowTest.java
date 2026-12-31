package com.animeshelf.app;

import android.Manifest;
import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

/** Real gallery screens, isolated files and the same paged query as a tap from Library Insights. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h820dp-mdpi")
public class GalleryWorkflowTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private Application app;

    @Before public void prepare()throws Exception{
        f.setup();app=(Application)f.context;
        ActivitySmokeTest.resetFileJobs(app);
        grant();
        app.getSharedPreferences("display",0).edit().putString("mediaStackView","FOLDED").commit();
    }

    private void grant(){
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO);
    }

    private void deny(){
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
    }

    @After public void close()throws Exception{
        TaskUi.drainAlbumReads();f.close();
    }

    private Intent home(){return new Intent(app,MainActivity.class).putExtra("section",0);}
    private LibraryQuery stats(LibraryInsights.Bucket key){
        return LibraryInsights.read(f.db,Instant.now(),ZoneId.systemDefault(),new CancellationSignal()).query(key);
    }

    private static PagedGrid settle(Activity a)throws Exception{
        PagedGrid pager=ReflectionHelpers.getField(a,a instanceof MainActivity?"photosPager":"pager");
        new MediaBrowseTest().drain(pager);
        GalleryInteractionTest.layout(pager.grid,390,760);
        assertTrue(pager.ready());
        return pager;
    }

    private void seed(){
        var db=f.db.getWritableDatabase();
        db.execSQL("WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM seq WHERE i<405)"
                +" INSERT INTO media(id,name,uri,date_modified,width,height,favorite)"
                +" SELECT i,'flow-'||i||'.png','content://media/external_primary/images/media/'||i,"
                +" 1798732800000+i,400,500,1 FROM seq");
    }

    private static long[] scroll(Activity a)throws Exception{
        var p=settle(a);
        p.seek(181);settle(a);
        p.grid.scrollBy(0,37);
        GalleryInteractionTest.layout(p.grid,390,760);
        var pos=p.grid.scrollAnchor();
        assertNotNull(pos);
        assertTrue(p.firstVisibleIndex()>120);
        return pos;
    }

    private static MediaBrowseUi search(Activity a){return ReflectionHelpers.getField(a,"browseUi");}

    private static void roundTrip(Activity a)throws Exception{
        var before=scroll(a);
        assertTrue(a.findViewById(R.id.btnSearch).performClick());
        search(a).input.setText("flow-");
        search(a).input.setText("flow-401.png");
        assertEquals(List.of(401L),settle(a).searchOrder());
        search(a).input.setText("missing");
        assertEquals(0,settle(a).total);
        a.findViewById(R.id.btnSearch).performClick();
        var restored=settle(a);
        assertEquals(405,restored.total);
        assertArrayEquals(before,restored.grid.scrollAnchor());
    }

    @Test public void allMediaReturnsToTheRowBeforeFilenameSearch()throws Exception{
        seed();
        try(var home=Robolectric.buildActivity(MainActivity.class,home()).setup().visible()){
            roundTrip(home.get());
        }
    }

    @Test public void insightFavoritesReturnToTheSameRowAfterClosingSearch()throws Exception{
        seed();
        var intent=new Intent(app,GalleryActivity.class).putExtra("title","收藏夹")
                .putExtra("query",stats(LibraryInsights.Bucket.FAVORITES).json());
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup().visible()){
            roundTrip(host.get());
        }
    }

    @Test @Config(qualifiers="zh-rCN-w844dp-h390dp-land-mdpi")
    public void filenameKeyboardLeavesResultsVisibleAndKeepsDone()throws Exception{
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup().visible()){
            var a=host.get();settle(a);
            var input=search(a).input;
            assertEquals(EditorInfo.IME_ACTION_DONE,input.getImeOptions()&EditorInfo.IME_MASK_ACTION);
            assertNotEquals(0,input.getImeOptions()&EditorInfo.IME_FLAG_NO_FULLSCREEN);
        }
    }

    // The old UI left only 3 dp above the nav in a 62 dp viewport. Check the actual hit
    // surface of the overlay, since the grid nodes still exist behind it when occluded.
    private static void keyboard(MainActivity a,int bottom,int available){
        int ime=android.view.WindowInsets.Type.ime();
        int bars=android.view.WindowInsets.Type.navigationBars();
        var insets=new android.view.WindowInsets.Builder()
                .setVisible(ime,bottom>0).setInsets(ime,android.graphics.Insets.of(0,0,0,bottom))
                .setInsets(bars,android.graphics.Insets.of(0,0,0,24)).build();
        // Flush pending Activity layouts before setting the IME-resized viewport.
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        a.findViewById(android.R.id.content).dispatchApplyWindowInsets(insets);
        View body=a.findViewById(R.id.mainBody);
        body.measure(View.MeasureSpec.makeMeasureSpec(844,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(available,View.MeasureSpec.EXACTLY));
        body.layout(0,0,844,available);
        assertEquals(available,a.findViewById(R.id.content).getHeight());
    }

    @Test @Config(qualifiers="zh-rCN-w844dp-h390dp-land-mdpi")
    public void homeKeyboardYieldsShortBodyOnlyAndKeepsAutoHideAndSelection()throws Exception{
        var photo=f.media("flow21.png");
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup().visible()){
            var a=host.get();var page=settle(a);
            var bar=a.findViewById(R.id.bottomNavContainer);
            var tab=a.findViewById(R.id.navTabFolders);
            var input=search(a).input;
            a.findViewById(R.id.btnSearch).performClick();
            input.setText("flow21");
            assertEquals(List.of(photo.id),settle(a).searchOrder());
            keyboard(a,0,62);
            assertTrue("No keyboard",tab.isShown());
            keyboard(a,16,62);
            assertTrue("IME within the system inset",tab.isShown());
            keyboard(a,248,310);
            assertTrue("Enough room for the results",tab.isShown());
            keyboard(a,248,62);
            assertFalse("Short result area must not have a touchable bottom bar",tab.isShown());
            assertEquals(View.INVISIBLE,bar.getVisibility());
            assertFalse(a.isBottomNavAutoHidden());
            keyboard(a,0,310);
            assertTrue(tab.isShown());
            assertEquals("flow21",input.getText().toString());
            a.setBottomNavAutoHidden(true,false);
            keyboard(a,248,62);
            assertFalse(tab.isShown());
            input.onEditorAction(EditorInfo.IME_ACTION_DONE);
            keyboard(a,0,310);
            assertTrue(a.isBottomNavAutoHidden());
            assertTrue(bar.getTranslationY()>=bar.getHeight());
            assertEquals("flow21",input.getText().toString());
            a.setBottomNavAutoHidden(false,false);
            input.requestFocus();
            keyboard(a,248,62);
            page.adapter.setSelectionMode(true);
            page.adapter.toggle(photo.id);
            ReflectionHelpers.callInstanceMethod(a,"updateSelectionBar");
            keyboard(a,0,310);
            assertEquals(Set.of(photo.id),Set.copyOf(page.adapter.getSelected()));
            assertTrue(a.isBottomNavAutoHidden());
            assertEquals(View.VISIBLE,a.findViewById(R.id.selectionBar).getVisibility());
        }
    }

    @Test @Config(qualifiers="zh-rCN-w844dp-h390dp-land-mdpi")
    public void closingSearchOrLeavingHomeRestoresShortcutsWithoutWaitingForKeyboard()throws Exception{
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup().visible()){
            var a=host.get();settle(a);
            var tab=a.findViewById(R.id.navTabFolders);
            var toggle=a.findViewById(R.id.btnSearch);
            assertFalse(search(a).expanded());
            toggle.performClick();
            keyboard(a,248,62);
            assertFalse(tab.isShown());
            toggle.performClick();
            assertTrue(tab.isShown());
            toggle.performClick();
            keyboard(a,248,62);
            assertFalse(tab.isShown());
            a.showSection(3);
            assertTrue(tab.isShown());
            a.getSharedPreferences("display",0).edit().putBoolean("hideHomeShortcuts",true).commit();
            host.pause().resume();
            a.showSection(0);
            if(!search(a).expanded())toggle.performClick();
            keyboard(a,248,62);
            keyboard(a,0,310);
            assertFalse(tab.isShown());
        }finally{
            app.getSharedPreferences("display",0).edit().remove("hideHomeShortcuts").commit();
        }
    }

    @Test @Config(qualifiers="zh-rCN-w960dp-h640dp-land-mdpi")
    public void sideRailIsNotABottomOverlay()throws Exception{
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup().visible()){
            var a=host.get();settle(a);
            a.findViewById(R.id.btnSearch).performClick();
            keyboard(a,480,100);
            assertTrue(a.findViewById(R.id.navTabAll).isShown());
            assertTrue(a.findViewById(R.id.content).getLeft()>0);
        }
    }

    @Test public void revokingAccessExcludesPublicFilesButKeepsPrivateAndGrantedTree()throws Exception{
        var internal=f.media("private.png");
        var db=f.db.getWritableDatabase();
        Uri root=DocumentsContract.buildTreeDocumentUri("photos","primary:Art");
        Uri granted=DocumentsContract.buildDocumentUriUsingTree(root,"primary:Art/pic.png");
        app.getContentResolver().takePersistableUriPermission(root,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        db.execSQL("INSERT INTO media(id,name,is_video,uri) VALUES"
                +" (41,'test.png',0,'content://media/external_primary/images/media/41'),"
                +" (42,'movie.mp4',1,'content://media/external/video/media/42'),"
                +" (43,'external.png',0,'file:///storage/emulated/0/Pictures/synthetic.png'),"
                +" (44,'granted.png',0,?)",new Object[]{granted.toString()});
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup().visible()){
            var a=host.get();
            var initial=settle(a);
            assertTrue(initial.searchOrder().contains(41L));
            host.pause().stop();
            deny();
            host.start().resume();
            var restricted=settle(a);
            assertEquals(Set.of(internal.id,44L),Set.copyOf(restricted.searchOrder()));
            assertEquals(2,restricted.displayedTotal());
            assertEquals(5,f.scalar("SELECT COUNT(*) FROM media WHERE offline=0 AND deleted=0"));
            host.pause().stop();
            grant();
            host.start().resume();
            assertTrue(settle(a).searchOrder().contains(41L));
        }
    }

    @Test public void recreationKeepsTheSearchAnchorButNeverTheOldResultList()throws Exception{
        seed();
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup().visible()){
            var before=scroll(host.get());
            host.get().findViewById(R.id.btnSearch).performClick();
            search(host.get()).input.setText("flow-401.png");
            assertEquals(List.of(401L),settle(host.get()).searchOrder());
            host.recreate();
            assertEquals(List.of(401L),settle(host.get()).searchOrder());
            f.db.getWritableDatabase().execSQL("DELETE FROM media WHERE id=1");
            search(host.get()).input.setText("");
            var page=settle(host.get());
            assertArrayEquals(before,page.grid.scrollAnchor());
            assertEquals(404,page.total);
            assertFalse(page.hasSearchId(1));
            assertTrue(page.adapter.getSelected().isEmpty());
        }
    }

    @Test public void partialPhotoGrantIsRecheckedEvenWhenFlagsAndLibraryRevisionStayTheSame()throws Exception{
        seed();
        var media=LibraryInsightsTest.select(app);
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup().visible()){
            var page=settle(host.get());
            assertEquals(Set.of(2L,260L),Set.copyOf(page.searchOrder()));
            var copy=LibraryQuery.parse(page.query.json());
            assertEquals(Set.of(2L,260L),Set.copyOf(copy.ids(f.db)));
            host.pause().stop();
            media.first=3;
            host.start().resume();
            page=settle(host.get());
            assertEquals(Set.of(3L,260L),Set.copyOf(page.searchOrder()));
            assertFalse(page.hasSearchId(2));
            assertEquals(405,f.scalar("SELECT COUNT(*) FROM media"));
        }
    }

    @Test public void inaccessibleSelectionHidesOldCardsAndRecoversOnReturn()throws Exception{
        seed();
        var media=LibraryInsightsTest.select(app);
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup().visible()){
            var page=settle(host.get());
            page.adapter.setSelectionMode(true);
            page.adapter.toggle(2L);
            host.pause().stop();
            media.unavailable=true;
            host.start().resume();
            new MediaBrowseTest().drain(page);
            assertTrue(page.searchOrder().isEmpty());
            assertEquals(0,page.adapter.getCount());
            assertTrue(page.adapter.getSelected().isEmpty());
            host.pause().stop();
            media.unavailable=false;media.first=3;
            host.start().resume();
            assertEquals(Set.of(3L,260L),Set.copyOf(settle(host.get()).searchOrder()));
            assertTrue(page.adapter.getSelected().isEmpty());
        }
    }

    @Test public void grantingOnlyPhotosExcludesVideosAndStackExpansionRechecksTheGrant()throws Exception{
        seed();
        var db=f.db.getWritableDatabase();
        db.execSQL("UPDATE media SET uri='content://media/1234-abcd/images/media/404' WHERE id=404");
        db.execSQL("UPDATE media SET is_video=1,uri='content://media/external/video/media/405' WHERE id=405");
        var repo=new StackRepository(f.db);
        long group=repo.group(List.of(2L,3L),null);
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_MEDIA_VIDEO);
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup().visible()){
            var page=settle(host.get());
            assertFalse(page.hasSearchId(405));
            assertTrue(page.hasSearchId(404));
            assertEquals(403,page.total);
            LibraryInsightsTest.select(app);
            host.pause().stop().start().resume();
            page=settle(host.get());
            assertEquals(Set.of(2L,260L),Set.copyOf(page.searchOrder()));
            var checked=LibraryQuery.parse(page.query.json());
            // No expandable stack if only one member is accessible.
            assertTrue(repo.expandedGroups(List.of(group),checked).isEmpty());
            assertEquals(List.of(2L),repo.selected(List.of(2L,3L),checked).stream().map(m->m.id).toList());
        }
    }

    @Test public void completeStackStillConfirmsAndCommitRejectsAChangedRemainder()throws Exception{
        var a=f.media("keep.png");var b=f.media("other.png");
        var repo=new StackRepository(f.db);
        long group=repo.group(List.of(a.id,b.id),null);
        f.db.setFavorite(a.id,true);f.db.setFavorite(b.id,true);
        var scope=stats(LibraryInsights.Bucket.FAVORITES);
        var intent=new Intent(app,GalleryActivity.class).putExtra("query",scope.json()).putExtra("title","收藏夹");
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup().visible()){
            var page=host.get();
            assertEquals(2,settle(page).total);
            var target=new StackRepository.MemberTarget(group,0,null,2,FileJobs.epoch(app),
                    com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision());
            StackUi.removeMembers(page,List.of(a.id),scope,target,()->fail("must not remove"));
            TaskUi.interactionWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            var dialog=ShadowDialog.getLatestDialog();
            var button=((android.app.AlertDialog)dialog).getButton(android.app.AlertDialog.BUTTON_POSITIVE);
            android.widget.TextView message=dialog.findViewById(android.R.id.message);
            assertEquals(message==null?"no dialog message":message.getText().toString(),page.getString(R.string.common_ok),button.getText().toString());
            f.db.setFavorite(b.id,false);
            assertThrows(java.io.IOException.class,()->repo.removeMembers(List.of(a.id),scope,target));
            assertEquals(2,StackRepository.memberCount(f.db.getReadableDatabase(),group));
            dialog.dismiss();
        }
    }

    @Test public void partialGrantDoesNotReleaseAnUnapprovedLastStackMember()throws Exception{
        seed();
        var repo=new StackRepository(f.db);
        long group=repo.group(List.of(2L,3L),null);
        LibraryInsightsTest.select(app);
        try(var host=Robolectric.buildActivity(MainActivity.class,home()).setup().visible()){
            var scope=LibraryQuery.parse(settle(host.get()).query.json());
            var target=new StackRepository.MemberTarget(group,0,null,2,FileJobs.epoch(app),
                    com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision());
            assertThrows(java.io.IOException.class,()->repo.removeMembers(List.of(2L),scope,target));
            assertEquals(2,StackRepository.memberCount(f.db.getReadableDatabase(),group));
            grant();
            repo.removeMembers(List.of(2L),scope,target);
            assertEquals(0,StackRepository.memberCount(f.db.getReadableDatabase(),group));
            assertEquals(405,f.scalar("SELECT COUNT(*) FROM media"));
        }
    }

    @Test public void partialStackGivesReasonBeforeAnImpossibleConfirmation()throws Exception{
        var a=f.media("keep.png");var b=f.media("outside.png");
        var repo=new StackRepository(f.db);
        long group=repo.group(List.of(a.id,b.id),null);
        f.db.setFavorite(a.id,true);
        var scope=stats(LibraryInsights.Bucket.FAVORITES);
        var intent=new Intent(app,GalleryActivity.class).putExtra("query",scope.json()).putExtra("title","收藏夹");
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup().visible()){
            var page=host.get();
            assertEquals(List.of(a.id),settle(page).searchOrder());
            var target=new StackRepository.MemberTarget(group,0,null,2,FileJobs.epoch(app),
                    com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision());
            StackUi.removeMembers(page,List.of(a.id),scope,target,()->fail("must not remove"));
            TaskUi.interactionWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            var dialog=ShadowDialog.getLatestDialog();
            assertNotNull(dialog);
            View content=dialog.getWindow().getDecorView();
            assertNull(SettingsLayoutTest.text(content,"确定"));
            assertNotNull(SettingsLayoutTest.text(content,"剩余成员不在当前统计范围，请回到原堆叠处理"));
            assertEquals(2,StackRepository.memberCount(f.db.getReadableDatabase(),group));
            dialog.dismiss();
        }
    }
}
