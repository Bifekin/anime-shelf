package com.animeshelf.app;

import android.app.*;
import android.os.Looper;
import android.view.View;
import android.widget.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowAlertDialog;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34},qualifiers="zh-rCN-w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class OriginUiTest {
    final StackRepositoryTest f=new StackRepositoryTest();
    OriginStore store;
    long one,two;
    @Before public void prepare() throws Exception {
        f.prepare();
        store=new OriginStore(f.db);
        one=f.image("page.jpg","Art/",1,2,2,10).id;
        two=f.image("drawing.jpg","Art/",2,2,2,10).id;
    }
    static void settle() throws Exception {
        for(int n=0;n<3;n++){
            ActivitySmokeTest.drain();
            OriginUi.io.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }
    static AlertDialog dialog(){
        AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(d.isShowing());
        return d;
    }
    static void choose(String label){
        ListView list=dialog().getListView();
        for(int i=0;i<list.getCount();i++){
            if(label.equals(list.getItemAtPosition(i))){
                assertTrue(list.performItemClick(null,i,i));
                return;
            }
        }
        fail(label);
    }
    private static void press(View v){
        assertNotNull(v);
        assertTrue(v.isEnabled());
        assertTrue(v.performClick());
    }
    @Test public void readOnlyAndManualUnknownAndAutomaticReset() throws Exception {
        store.recognize(List.of(one),Map.of(one,Set.of("pixiv")));
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity a=host.get();
            MediaDetails.show(a,one);
            settle();
            AlertDialog detail=dialog();
            View line=detail.getWindow().getDecorView().findViewWithTag("originDetail");
            assertNotNull(line);
            assertEquals(a.getString(R.string.origin_line,a.getString(R.string.origin_label),a.getString(R.string.origin_auto,"Pixiv")),
                    ((TextView)line).getText().toString());
            press(line);
            choose(a.getString(R.string.origin_unknown));
            settle();
            assertTrue(store.get(one).locked());
            assertFalse(store.get(one).known());
            press(line);
            choose(a.getString(R.string.origin_reset));
            settle();
            assertEquals("pixiv",store.get(one).current().platform());
            detail.dismiss();
            a.getIntent().putExtra("readOnlyReview",true);
            MediaDetails.show(a,one);
            settle();
            assertFalse(dialog().getWindow().getDecorView().findViewWithTag("originDetail").isClickable());
        }
    }
    @Test public void wholeStackAndCoverRespectConfirmationAndSkipVideo() throws Exception {
        long stack=f.stacks.group(List.of(one,two),null);
        long video=f.image("clip.mp4","Art/",3,2,2,10).id;
        store.sql.execSQL("UPDATE media SET is_video=1 WHERE id="+video);
        store.manual(store.config(),List.of(store.get(one)),"x");
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            Activity a=host.get();
            Button anchor=new Button(a);
            a.setContentView(anchor);
            for(int pass=0;pass<3;pass++){
                StackUi.setWholeGroupEnabled(a,pass!=1);
                List<Long> selection=new StackSelection.Targets(List.of(one,video),
                        List.of(new StackSelection.Card(stack,2)),3);
                LibraryQuery scope=new LibraryQuery();
                scope.foldStacks=true;
                var menu=SelectionActions.show(a,anchor,selection,scope,()->{});
                settle();
                assertTrue(menu.getMenu().performIdentifierAction(48,0));
                menu.dismiss();
                settle();
                choose("Pixiv");
                settle();
                AlertDialog confirm=dialog();
                TextView message=confirm.findViewById(android.R.id.message);
                assertEquals(a.getString(R.string.origin_change,pass==1?1:2,"Pixiv",pass==2?0:1,1,0),message.getText().toString());
                press(confirm.getButton(pass==0?-2:-1));
                settle();
                assertEquals(pass==0?"x":"pixiv",store.get(one).current().platform());
                assertEquals(pass==2,store.get(two).known());
                assertNull(store.get(video).current());
            }
        }
    }
    @Test public void smartEditorUsesStableUnionKeys() throws Exception {
        try(var host=Robolectric.buildActivity(SmartAlbumActivity.class).setup().visible()){
            SmartAlbumActivity a=host.get();
            settle();
            a.openCondition(a.editor,null,new SmartRule.Condition("origin","in",""));
            settle();
            var form=a.activeForm;
            assertEquals(View.GONE,form.value.getVisibility());
            press(form.choose);
            settle();
            choose("Pixiv");
            choose("未知来源");
            press(dialog().getButton(-1));
            settle();
            assertEquals(List.of("pixiv","unknown"),OriginStore.keys(form.value().value));
            press(a.activeDialog.confirm);
            settle();
            assertEquals("origin",a.collect().conditions.get(0).field);
            assertEquals(2,new JSONArray(a.collect().conditions.get(0).value).length());
        }
    }
    @Test public void settingsAreCollapsedAndNoUpgradeBackfill() throws Exception {
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup().visible()){
            ToolsActivity a=host.get();
            SettingsLayoutTest.enter(a,"文件整理",ToolsActivity.Page.ORGANIZE);
            press(SettingsLayoutTest.action(a,a.getString(R.string.origin_title)));
            settle();
            View body=dialog().getWindow().getDecorView();
            assertNull(ActivitySmokeTest.text(body,a.getString(R.string.origin_new)));
            assertNotNull(ActivitySmokeTest.text(body,a.getString(R.string.origin_history)));
            Switch toggle=(Switch)ActivitySmokeTest.text(body,a.getString(R.string.origin_switch));
            assertTrue(toggle.isChecked());
            toggle.performClick();
            assertFalse(toggle.isChecked());
            settle();
            assertFalse(store.config().enabled);
            assertNull(store.get(one).current());
            assertNull(OriginHistory.resume(store,store.config()));
        }
    }
}
