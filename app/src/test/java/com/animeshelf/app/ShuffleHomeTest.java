package com.animeshelf.app;

import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import java.time.Duration;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;

import static com.animeshelf.app.ShuffleGridTest.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-night-mdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ShuffleHomeTest {
    private final ShuffleGridTest f=new ShuffleGridTest();
    @Before public void setup()throws Exception{f.init();}
    @After public void close(){f.cleanup();}

    private ActivityController<MainActivity> home()throws Exception{
        var intent=new Intent(f.f.context,MainActivity.class).putExtra("section",3);
        var host=Robolectric.buildActivity(MainActivity.class,intent).setup();
        assertEquals(NavigationMenu.FOLDERS,StartupView.lastHome(host.get()));
        open(host.get());
        return host;
    }
    private static void open(MainActivity a)throws Exception{
        assertTrue(a.findViewById(R.id.navTabShuffle).performClick());
        assertNull(Shadows.shadowOf(a).getNextStartedActivity());
        assertTrue(a.findViewById(R.id.navTabShuffle).isSelected());
        assertNotNull(a.shuffle);
        steady(a.shuffle);
    }

    @Test public void repeatedSwitchesReuseOrderAndColdStartRestoresTheLastCommittedPosition()throws Exception{
        for(int i=0;i<142;i++)f.make(i,false);
        long[] sequence;
        long anchor;
        int offset;
        try(var host=home()){
            var a=host.get();
            var c=a.shuffle;
            assertEquals(NavigationMenu.FOLDERS,StartupView.lastHome(a));
            var first=c.session.round.order();
            c.pager.seek(83);
            steady(c);
            var original=c.pager.anchor();
            assertTrue(original.position()>30);
            open(a);
            assertSame(c,a.shuffle);
            assertEquals(original,c.pager.anchor());
            for(int i=0;i<20;i++){
                var outgoing=a.shuffle;
                a.findViewById(i%2==0?R.id.navTabFolders:R.id.navTabAll).performClick();
                assertNull(a.shuffle);
                assertNull(outgoing.pager.page);
                assertFalse(outgoing.interactive());
                assertFalse(a.findViewById(R.id.navTabShuffle).isSelected());
                open(a);
                assertSame(first,a.shuffle.session.round.order());
                assertEquals(original,a.shuffle.pager.anchor());
            }
            c=a.shuffle;
            ShufflePanelTest.draw(a.findViewById(android.R.id.content),"home-shuffle",360,800);
            assertFalse(a.isBottomNavAutoHidden());
            c.tap(0,true);
            assertTrue(a.isBottomNavAutoHidden());
            a.onBackPressed();
            assertFalse(c.selecting());
            assertFalse(a.isBottomNavAutoHidden());
            a.findViewById(R.id.btnSearch).performClick();
            steady(c);
            assertNotSame(first,c.session.round.order());
            sequence=c.session.round.order().ids().clone();
            c.pager.seek(72);
            steady(c);
            anchor=c.pager.anchor().member();
            offset=c.pager.anchor().offset();
            host.recreate();
            steady(host.get().shuffle);
            assertArrayEquals(sequence,host.get().shuffle.session.round.order().ids());
            assertEquals(anchor,host.get().shuffle.pager.anchor().member());
        }
        ShuffleMemoryTest.drain();
        ShuffleHistory.invalidate();
        f.make(200,false);
        try(var host=home()){
            var c=host.get().shuffle;
            assertArrayEquals(sequence,c.session.round.order().ids());
            assertEquals(anchor,c.pager.anchor().member());
            assertEquals(offset,c.pager.anchor().offset());
            c.draw(c.session.round.options());
            steady(c);
            assertEquals(143,c.session.round.size());
        }
    }

    @Test public void deletingAnExtraTagWhileAwayRequiresAnExplicitResetOnWarmReturn()throws Exception{
        long one=f.make(1,false);
        f.make(2,false);
        long tag=f.f.db.createTag("晚霞");
        f.f.db.addTagToMedia(one,tag,"MANUAL",1);
        try(var host=home()){
            var a=host.get();
            var c=a.shuffle;
            c.applyRange(new ShuffleSettings(new ShuffleScope("",0,false,tag,0),c.session.round.options()));
            steady(c);
            assertEquals(1,c.session.round.size());
            c.tap(0,true);
            assertTrue(c.selecting());
            host.pause().stop();
            f.f.db.getWritableDatabase().execSQL("DELETE FROM tags WHERE id="+tag);
            host.restart().start().resume().visible();
            await(()->!c.loading()&&c.state.invalidSettings);
            assertNull(c.pager.page);
            assertFalse(c.selecting());
            assertTrue(c.canSeek());
            assertTrue(SettingsLayoutTest.text(a.findViewById(R.id.empty),"调整浏览范围").performClick());
            var panel=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            assertTrue(SettingsLayoutTest.text(panel,"应用并重排").performClick());
            steady(c);
            assertEquals(2,c.session.round.size());
        }
    }

    @Test public void originalRangeAndReverseTogglesKeepViewsFocusAndDraft()throws Exception{
        f.make(1,true);
        try(var standalone=f.grid(false)){
            checkPanel(standalone.get().controller,"原范围","source",360,710);
        }
        try(var h=home()){
            checkPanel(h.get().shuffle,"全部媒体","home",360,710);
        }
    }
    private static void checkPanel(ShuffleGridController c,String original,String key,int width,int height)throws Exception{
        var previous=c.session.round;
        var panel=rangePanel(c);
        var all=(TextView)SettingsLayoutTest.text(panel,original);
        var only=SettingsLayoutTest.text(panel,"只看收藏");
        var row=SettingsLayoutTest.text(panel,"文件夹");
        var apply=SettingsLayoutTest.text(panel,"应用并重排");
        assertTrue(all.isSelected());
        assertFalse(apply.isEnabled());
        int fg=all.getCurrentTextColor();
        var face=all.getTypeface();
        ShufflePanelTest.draw(panel,key+"-initial",width,height);
        only.performClick();
        assertTrue(only.isSelected());
        assertFalse(all.isSelected());
        assertTrue(apply.isEnabled());
        ShufflePanelTest.draw(panel,key+"-favorites",width,height);
        all.setFocusableInTouchMode(true);
        all.requestFocus();
        for(int i=0;i<2;i++){
            assertTrue(all.performClick());
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50));
            assertSame(all,SettingsLayoutTest.text(panel,original));
            assertSame(row,SettingsLayoutTest.text(panel,"文件夹"));
            assertTrue(all.isSelected());
            assertTrue(all.hasFocus());
            assertFalse(only.isSelected());
            assertEquals(fg,all.getCurrentTextColor());
            assertEquals(face,all.getTypeface());
            assertFalse(apply.isEnabled());
            ShufflePanelTest.draw(panel,key+"-reverse"+i,width,height);
        }
        SettingsLayoutTest.text(panel,"取消").performClick();
        assertSame(previous,c.session.round);
    }

    private void selectionAt(int width,int height)throws Exception{
        f.f.context.getSharedPreferences("display",0).edit().putString("theme",width>360?"light":"dark").commit();
        for(int i=0;i<16;i++)f.make(i,true);
        try(var host=home()){
            var a=host.get();
            var root=a.findViewById(android.R.id.content);
            var c=a.shuffle;
            c.tap(0,true);
            c.tap(2,false);
            ShufflePanelTest.draw(root,"selection-"+width,width,height);
            for(int id:new int[]{R.id.btnFileTools,R.id.btnViewerSave,R.id.btnTag,R.id.btnFav,R.id.btnAddAlbum,R.id.btnMoreViewer}){
                var action=a.findViewById(id);
                assertTrue(action.isShown());
                assertTrue(action.getWidth()>0);
            }
            a.findViewById(R.id.btnNavigation).performClick();
            assertFalse(c.selecting());
            checkPanel(c,"全部媒体","panel-"+width,width,height-60);
        }
    }
    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi",fontScale=1.5f)
    public void narrowSelection()throws Exception{selectionAt(320,640);}
    @Test @Config(qualifiers="zh-rCN-w412dp-h850dp-notnight-mdpi",fontScale=1.3f)
    public void lightSelection()throws Exception{selectionAt(412,850);}
    @Test @Config(qualifiers="zh-rCN-w840dp-h540dp-land-notnight-mdpi")
    public void railSelection()throws Exception{selectionAt(840,540);}
}
