package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.view.Menu;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.PopupMenu;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowPopupMenu;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-mdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ShuffleEntryTest {
    private final MediaBrowseTest f=new MediaBrowseTest();
    @Before public void setup() throws Exception { f.setup(); }

    private static PopupMenu more(View button) {
        assertTrue(button.performClick());
        return ShadowPopupMenu.getLatestPopupMenu();
    }
    private static void sole(Menu menu,String title) {
        int matches=0;
        for(int i=0;i<menu.size();i++){
            var entry=menu.getItem(i);
            if(entry.getItemId()==R.id.navigationShuffle) {
                matches++;
                assertEquals(title,entry.getTitle().toString());
            }
        }
        assertEquals(1,matches);
    }
    private static Intent viewer(Activity owner){
        var launch=Shadows.shadowOf(owner).getNextStartedActivity();
        assertNotNull(launch);
        assertEquals(ShuffleGridActivity.class.getName(),launch.getComponent().getClassName());
        assertNotNull(launch.getStringExtra(ShuffleGridActivity.TICKET));
        assertFalse(launch.hasExtra("selection"));
        assertFalse(launch.hasExtra("query"));
        assertNull(Shadows.shadowOf(owner).getNextStartedActivity());
        return launch;
    }
    @Test public void bottomShortcutPreservesFilenameAndOriginalGridToken() throws Exception {
        var intent=new Intent(f.c,MainActivity.class).putExtra("section",0);
        try(var host=Robolectric.buildActivity(MainActivity.class,intent).setup()){
            var a=host.get();
            var pager=(PagedGrid)f.field(a,"photosPager");
            f.drain(pager);
            var popup=more(a.findViewById(R.id.topBadge));
            sole(popup.getMenu(),"随机浏览");
            popup.dismiss();
            a.findViewById(R.id.btnSearch).performClick();
            EditText field=a.findViewById(R.id.mediaFilenameFilter);
            field.setText("abc");
            f.drain(pager);
            assertEquals(1,pager.total);
            var token=pager.selectionToken;
            String oldQuery=pager.query.json();
            a.findViewById(R.id.btnNavigation).performClick();
            var drawer=ShadowDialog.getLatestDialog();
            ShufflePanelTest.draw(drawer.getWindow().getDecorView(),"drawer",316,800);
            assertNull(drawer.findViewById(R.id.navigationShuffle));
            assertNotNull(drawer.findViewById(R.id.navigationPending));
            drawer.dismiss();
            assertTrue(a.findViewById(R.id.navTabShuffle).performClick());
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            assertTrue(a.findViewById(R.id.navTabShuffle).isSelected());
            ShuffleGridTest.plainTitle(a);
            assertFalse(a.findViewById(R.id.btnSort).performClick());
            assertEquals(oldQuery,pager.query.json());
            assertEquals(token,pager.selectionToken);
            assertEquals("abc",f.field(a,"query"));
            a.findViewById(R.id.navTabAll).performClick();
            var restored=(PagedGrid)f.field(a,"photosPager");
            f.drain(restored);
            field=a.findViewById(R.id.mediaFilenameFilter);
            assertEquals("abc",field.getText().toString());
            assertEquals(View.VISIBLE,field.getVisibility());
            assertEquals(1,restored.total);
            assertEquals(oldQuery,restored.query.json());
            var sort=a.findViewById(R.id.btnSort);
            assertTrue(sort.isShown());
            assertTrue(sort.isFocusable());
            assertEquals(a.getString(R.string.action_sort),sort.getContentDescription());
            assertTrue(sort.performClick());
            var sorting=Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication()).getLatestPopupWindow();
            assertNotNull(sorting);
            assertTrue(sorting.isShowing());
            sorting.dismiss();
        }
    }

    @Test public void favoritesHaveOnlyRevisitAndStaleMenusCannotUseEarlierScope() throws Exception {
        var q=new LibraryQuery(); q.filter="favorites";
        var intent=new Intent(f.c,GalleryActivity.class).putExtra("query",q.json());
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
            var a=host.get();
            var pager=(PagedGrid)f.field(a,"pager");
            f.drain(pager);
            View button=a.findViewById(R.id.btnSelect);
            var menu=more(button).getMenu();
            sole(menu,"收藏重温");
            ((EditText)a.findViewById(R.id.mediaFilenameFilter)).setText("abc");
            assertFalse(pager.canShuffle(pager.query));
            menu.performIdentifierAction(R.id.navigationShuffle,0);
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            f.drain(pager);
            var fresh=more(button).getMenu();
            sole(fresh,"收藏重温");
            String token=pager.selectionToken;
            fresh.performIdentifierAction(R.id.navigationShuffle,0);
            viewer(a);
            assertEquals(token,pager.selectionToken);
            assertEquals("abc",pager.query.filename);
        }
    }

    @Test public void categoryRetainsMembershipAndWorkbenchFiltersHaveNoEntry() throws Exception {
        var q=new LibraryQuery();q.mode="tag";q.id=f.tag;
        var intent=new Intent(f.c,GalleryActivity.class).putExtra("query",q.json()).putExtra("title","abc");
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
            var a=host.get();
            var pager=(PagedGrid)f.field(a,"pager");
            f.drain(pager);
            var button=a.findViewById(R.id.btnSelect);
            var menu=more(button).getMenu();
            sole(menu,"在此范围随机浏览");
            menu.performIdentifierAction(R.id.navigationShuffle,0);
            viewer(a);
            assertEquals(f.tag,pager.query.id);
            for(String filter:new String[]{"hidden","pending","trash","offline","videos","excluded"}){
                var blocked=new LibraryQuery();
                blocked.filter=filter;
                pager.load(blocked);
                f.drain(pager);
                var popup=more(button);
                assertNull(filter,popup.getMenu().findItem(R.id.navigationShuffle));
                popup.dismiss();
            }
        }
    }

    @Test public void integrityReviewCannotTurnAnInspectedAlbumIntoAShuffleEntry() throws Exception {
        var q=new LibraryQuery();
        q.mode="album";
        q.id=f.album;
        var intent=new Intent(f.c,GalleryActivity.class).putExtra("query",q.json())
                .putExtra(IntegrityReviewUi.FROM_REVIEW,true);
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
            var a=host.get();
            var pager=(PagedGrid)f.field(a,"pager");
            f.drain(pager);
            assertTrue(pager.ready());
            assertFalse(pager.canShuffle(pager.query));
            var menu=more(a.findViewById(R.id.btnSelect));
            assertNull(menu.getMenu().findItem(R.id.navigationShuffle));
            menu.dismiss();
        }
    }

    @Test public void advancedSearchRefreshPreservesExpandedStackOnlyForSameDraft() throws Exception {
        var rows=new StackRepositoryTest();
        rows.context=f.c;
        rows.db=f.db;
        var first=rows.image("forest_a.png","City/",100,80,90,700);
        var second=rows.image("forest_b.png","City/",110,80,90,700);
        new StackRepository(f.db).group(java.util.List.of(first.id,second.id),null);
        f.db.setRating(first.id,5);
        f.db.setRating(second.id,5);
        var rule=new SmartRule();
        rule.conditions.add(new SmartRule.Condition("rating","gte","5"));
        var spec=new SearchSpec();
        spec.term="forest";
        spec.advanced=rule.toJson();
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();
            var main=Shadows.shadowOf(android.os.Looper.getMainLooper());
            PagedGrid pager=ReflectionHelpers.getField(a,"pager");
            View button=ReflectionHelpers.getField(a,"more");
            a.apply(spec);
            f.drain(pager);
            assertEquals(1,pager.total);
            pager.toggleStackExpand(pager.adapter.getItem(0));
            TaskUi.interactionWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
            main.idle();
            assertEquals(2,pager.displayedTotal());
            for(boolean change:new boolean[]{false,true}){
                var menu=more(button);
                menu.getMenu().performIdentifierAction(R.id.navigationShuffle,0);
                f.drain(pager);
                viewer(a);
                host.pause().stop();
                host.restart().start().resume();
                if(change){
                    var different=SearchSpec.parse(spec.json());
                    different.term="forest_";
                    a.apply(different);
                }else{
                    java.util.concurrent.ExecutorService hints=ReflectionHelpers.getField(a,"hints");
                    hints.submit(()->{}).get(10,TimeUnit.SECONDS);
                    main.idle();
                    main.idleFor(220,TimeUnit.MILLISECONDS);
                }
                f.drain(pager);
                assertTrue(pager.ready());
                assertEquals(2,pager.rawSearchCount());
                assertEquals(change?1:2,pager.displayedTotal());
                assertEquals(!change,pager.hasExpandedStacks());
            }
        }
    }

    @Test public void liveSearchChecksGenerationAndNeverPersistsAnotherSelection() throws Exception {
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();
            EditText input=ReflectionHelpers.getField(a,"input");
            View button=ReflectionHelpers.getField(a,"more");
            PagedGrid pager=ReflectionHelpers.getField(a,"pager");
            input.setText("abc");
            input.onEditorAction(EditorInfo.IME_ACTION_SEARCH);
            f.drain(pager);
            var popup=more(button);
            sole(popup.getMenu(),"在此范围随机浏览");
            var release=new CountDownLatch(1);
            pager.worker.execute(()->{
                try{release.await(10,TimeUnit.SECONDS);}
                catch(InterruptedException e){Thread.currentThread().interrupt();}
            });
            try{
                popup.getMenu().performIdentifierAction(R.id.navigationShuffle,0);
                assertNotNull(ReflectionHelpers.getField(a,"opening"));
                input.setText("other");
                assertNull(ReflectionHelpers.getField(a,"opening"));
            }finally{release.countDown();}
            input.onEditorAction(EditorInfo.IME_ACTION_SEARCH);
            f.drain(pager);
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            var current=more(button);
            sole(current.getMenu(),"在此范围随机浏览");
            current.getMenu().performIdentifierAction(R.id.navigationShuffle,0);
            f.drain(pager);
            viewer(a);
            assertEquals(0,f.db.getReadableDatabase().compileStatement("SELECT COUNT(*) FROM global_search_media").simpleQueryForLong());
        }
    }
}
