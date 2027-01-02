package com.animeshelf.app;

import android.view.KeyEvent;
import android.view.View;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
import static com.animeshelf.app.ShuffleGridTest.await;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-night-mdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ShuffleSelectionTest {
    private final ShuffleGridTest fixture=new ShuffleGridTest();
    @Before public void setup()throws Exception{fixture.init();}
    @After public void close(){fixture.cleanup();}

    private static android.widget.PopupMenu more(ShuffleGridActivity a) throws Exception {
        var previous=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
        assertTrue(a.findViewById(R.id.btnMoreViewer).performClick());
        await(()->org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu()!=previous);
        return org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
    }

    @Test public void onlineSearchFollowsOneVerifiedShufflePickAndIgnoresStaleMenu() throws Exception {
        for(int n=1;n<=3;n++){
            long id=fixture.make(n,false);
            var file=new java.io.File(fixture.f.db.getMedia(id).path);
            fixture.f.db.getWritableDatabase().execSQL("UPDATE media SET size=?,date_modified=? WHERE id=?",
                    new Object[]{file.length(),file.lastModified(),id});
        }
        try(var owner=fixture.grid(false)){
            var a=owner.get();var controller=a.controller;
            controller.tap(0,true);
            var first=more(a);
            assertNull(first.getMenu().findItem(15));
            assertNotNull(first.getMenu().findItem(R.id.btnAddAlbum));
            first.dismiss();
            var shortcut=a.findViewById(R.id.btnOnlineSearch);
            await(shortcut::isShown);
            assertTrue(shortcut.performClick());
            await(()->org.robolectric.util.ReflectionHelpers.getField(a,"online")!=null);
            a.closeOnline();
            assertTrue(controller.selecting());
            var stale=more(a);
            controller.selection.toggleAll();
            assertEquals(3,controller.selection.size());
            assertTrue(stale.getMenu().performIdentifierAction(R.id.btnAddAlbum,0));
            assertFalse(shortcut.isEnabled());
            assertFalse(shortcut.isClickable());
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO,shortcut.getImportantForAccessibility());
            shortcut.performClick();
            await(()->!shortcut.isShown());
            stale.dismiss();
            var all=more(a);
            for(int id:new int[]{6,8,9,11,15})assertNull(all.getMenu().findItem(id));
            assertNotNull(all.getMenu().findItem(14));
            assertNull(org.robolectric.util.ReflectionHelpers.getField(a,"online"));
            all.dismiss();
        }
    }

    @Test public void compactAllAndRangeSelectionSpanWindowsAndSurviveRecreation()throws Exception{
        for(int i=1;i<=205;i++)fixture.make(i,false);
        try(var owner=fixture.grid(false)){
            var activity=owner.get();
            var controller=activity.controller;
            var page=controller.pager;
            controller.tap(0,true);
            for(int id:new int[]{R.id.btnShare,R.id.btnSlideshow,R.id.btnDelete,R.id.btnTag,
                    R.id.btnFileTools,R.id.btnViewerSave,R.id.btnFav,R.id.btnOnlineSearch,R.id.btnMoreViewer})
                assertNotNull(activity.findViewById(id));
            assertNull(activity.findViewById(R.id.btnRating));
            assertTrue(activity.findViewById(R.id.title).performClick());
            assertEquals(205,controller.selection.size());
            assertEquals(205,new HashSet<>(controller.selection.ids()).size());
            assertTrue(page.adapter.getCount()<controller.selection.size());
            assertTrue(controller.shortcut(KeyEvent.KEYCODE_A,new KeyEvent(0,0,KeyEvent.ACTION_DOWN,
                    KeyEvent.KEYCODE_A,0,KeyEvent.META_CTRL_ON)));
            assertFalse(controller.selecting());
            controller.tap(0,true);
            page.seek(204);
            await(()->controller.interactive()&&!controller.loading()&&page.page.end==205);
            SelectionDrag gesture=(SelectionDrag)page.grid.dragSelectHandler();
            gesture.begin(page.page.local(204));
            assertEquals(205,controller.selection.size());
            gesture.move(page.page.local(201));
            assertEquals(202,controller.selection.size());
            var expected=List.copyOf(controller.selection.ids());
            owner.recreate();
            await(()->owner.get().controller.interactive()&&!owner.get().controller.loading());
            var restored=owner.get().controller;
            assertEquals(expected,restored.selection.ids());
            assertEquals(View.VISIBLE,owner.get().findViewById(R.id.selectionBar).getVisibility());
            AtomicReference<ShuffleSelection.Batch> ticket=new AtomicReference<>();
            restored.selection.checked(ticket::set);
            await(()->ticket.get()!=null);
            assertEquals(expected,ticket.get().ids);
        }
    }

    @Test public void expandingAFavoriteCardNeverIncludesItsUnmatchedVersions()throws Exception{
        var members=new ArrayList<Long>();
        for(int i=1;i<=6;i++)members.add(fixture.make(i,i<3));
        long alone=fixture.make(7,true);
        new StackRepository(fixture.f.db).group(members,null);
        try(var owner=fixture.grid(true)){
            var host=owner.get().controller;
            var selection=host.selection;
            host.tap(0,true);
            selection.toggleAll();
            assertTrue(selection.hasFolded());
            assertEquals(2,selection.size());
            assertFalse(selection.whole());
            assertTrue(selection.ids().contains(alone));
            var original=selection.ids();
            selection.whole(true);
            assertEquals(2,original.size());
            assertEquals(3,selection.size());
            assertEquals(Set.of(alone,members.get(0),members.get(1)),new HashSet<>(selection.ids()));
            selection.rating(4);
            await(()->host.interactive()&&!host.selecting());
            assertEquals(3,fixture.f.scalar("SELECT count(*) FROM media WHERE rating=4"));
            assertEquals(0,fixture.f.scalar("SELECT count(*) FROM media WHERE rating=4 AND favorite=0"));
            host.tap(0,true);
            assertFalse(selection.whole());
        }
    }

    @Test public void independentVersionPageCanSelectOnlyMatchingMembersAndReturnsToTheSameDraw()throws Exception{
        long a=fixture.make(1,true),b=fixture.make(2,true),outside=fixture.make(3,false);
        long other=fixture.make(4,true);
        new StackRepository(fixture.f.db).group(List.of(a,b,outside),null);
        try(var owner=fixture.grid(true)){
            var host=owner.get().controller;
            host.draw(new ShuffleSession.Options(true,0,true));
            ShuffleGridTest.steady(owner.get());
            var original=host.session.round.order();
            long[] sequence=original.ids().clone();
            assertTrue(original.independent());
            assertEquals(3,sequence.length);
            host.tap(host.pager.page.local(original.position(b)),true);
            assertEquals(List.of(b),host.selection.ids());
            host.selection.viewStack(b);
            ShuffleGridTest.steady(owner.get());
            assertTrue(host.child());
            assertFalse(host.selecting());
            var layout=host.pager.page.layout;
            assertEquals(2,layout.size);
            assertEquals(-1,layout.locate(outside));
            assertEquals(-1,layout.locate(other));
            for(long id:List.of(a,b))assertEquals(id,layout.id(layout.locate(id)));
            host.tap(0,true);
            host.selection.toggleAll();
            assertFalse(host.selection.hasFolded());
            assertEquals(Set.of(a,b),new HashSet<>(host.selection.ids()));
            AtomicReference<ShuffleSelection.Batch> ticket=new AtomicReference<>();
            host.selection.checked(ticket::set);
            await(()->ticket.get()!=null);
            assertEquals(Set.of(a,b),ticket.get().items.keySet());
            var narrowed=ticket.get().narrow(List.of(a));
            assertEquals(Set.of(a),narrowed.items.keySet());
            assertThrows(IllegalStateException.class,()->narrowed.narrow(List.of(b)));
            assertTrue(host.back());
            assertTrue(host.child());
            assertFalse(host.selecting());
            assertTrue(host.back());
            ShuffleGridTest.steady(owner.get());
            assertFalse(host.child());
            assertEquals(3,host.pager.totalItems());
            assertArrayEquals(sequence,host.session.round.order().ids());
        }
    }

    @Test public void replacingFileAfterSelectionDoesNotAuthorizeItsNewIdentity()throws Exception{
        long id=fixture.make(1,false);
        try(var owner=fixture.grid(false)){
            var controller=owner.get().controller;
            controller.tap(0,true);
            var sql=fixture.f.db.getWritableDatabase();
            sql.execSQL("UPDATE media SET uri=uri||'.new' WHERE id="+id);
            controller.selection.favorite();
            await(()->!controller.selection.busy()&&!controller.selecting());
            assertFalse(fixture.f.db.getMedia(id).favorite);
        }
    }
}
