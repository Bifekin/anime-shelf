package com.animeshelf.app;
import android.app.AlertDialog;
import android.content.*;
import android.os.Bundle;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SmartEditorDraftTest {
    Context c;AppDatabase db;
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();c=RuntimeEnvironment.getApplication();db=AppDatabase.get(c);}
    void drain(){ActivitySmokeTest.drain();}
    @Test public void summaryConditionEditingIsAtomicAndCancelRetainsOriginal(){
        try(ActivityController<SmartAlbumActivity> h=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            SmartAlbumActivity a=h.get();a.editor.add(new SmartRule.Condition("rating","gte","4"));assertTrue(a.editor.cs.get(0).summary.getText().toString().contains("4"));a.editor.cs.get(0).summary.performClick();a.activeForm.value.setText("5");a.activeDialog.getButton(-2).performClick();assertEquals("4",a.collect().conditions.get(0).value);
            a.editor.cs.get(0).summary.performClick();a.activeForm.value.setText("bad");a.activeDialog.getButton(-1).performClick();assertNotNull(a.activeForm.value.getError());assertEquals("4",a.collect().conditions.get(0).value);a.activeForm.value.setText("5");a.activeDialog.getButton(-1).performClick();assertNull(a.activeForm);assertEquals("5",a.collect().conditions.get(0).value);assertTrue(db.getAlbums().isEmpty());
        }
    }
    @Test public void nestedDraftAndUnappliedConditionFormRestoreAfterRecreation(){
        Bundle saved=new Bundle();try(ActivityController<SmartAlbumActivity> h=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            SmartAlbumActivity a=h.get();a.name.setText("草稿");SmartRule.Group group=new SmartRule.Group();group.match="any";group.not=true;group.conditions.add(new SmartRule.Condition("rating","gte","4"));a.editor.addGroup(group);a.editor.gs.get(0).cs.get(0).summary.performClick();a.activeForm.value.setText("未完成");h.saveInstanceState(saved);
        }
        try(ActivityController<SmartAlbumActivity> h=Robolectric.buildActivity(SmartAlbumActivity.class).create(saved).start().resume().visible()){
            SmartAlbumActivity a=h.get();assertEquals("草稿",a.name.getText().toString());assertTrue(a.collect().groups.get(0).not);assertEquals("any",a.collect().groups.get(0).match);assertEquals("4",a.collect().groups.get(0).conditions.get(0).value);assertNotNull(a.activeForm);assertEquals("未完成",a.activeForm.value.getText().toString());a.activeDialog.getButton(-2).performClick();a.onBackPressed();AlertDialog confirm=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertNotNull(ActivitySmokeTest.text(confirm.getWindow().getDecorView(),"放弃智能相册草稿？"));confirm.getButton(-2).performClick();assertFalse(a.isFinishing());assertTrue(db.getAlbums().isEmpty());
        }
    }
    @Test public void oldPreviewCannotOpenAfterFurtherEdits()throws Exception{
        try(ActivityController<SmartAlbumActivity> h=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            SmartAlbumActivity a=h.get();a.editor.add(new SmartRule.Condition("favorite","eq","1"));java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);a.worker.execute(()->{try{release.await(10,java.util.concurrent.TimeUnit.SECONDS);}catch(Exception ignored){}});a.preview();a.name.setText("已更改");release.countDown();a.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);drain();assertNull(Shadows.shadowOf(a).getNextStartedActivity());assertTrue(db.getAlbums().isEmpty());
        }
    }
    @Test public void blankDraftNeverDefaultsToFavoritesOrSavesAnEmptyRule(){
        try(ActivityController<SmartAlbumActivity> h=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            SmartAlbumActivity a=h.get();assertTrue(a.draft().conditions.isEmpty());a.name.setText("空规则");a.save();assertTrue(db.getAlbums().isEmpty());assertFalse(a.isFinishing());assertFalse(a.saving);
        }
    }
    @Test public void damagedRulesCanBeRebuiltWithoutEditingTextAndDeepActionsFitPhoneWidth(){
        long id=db.createAlbum("损坏规则",null,true,"{broken");try(ActivityController<SmartAlbumActivity> h=Robolectric.buildActivity(SmartAlbumActivity.class,new Intent(c,SmartAlbumActivity.class).putExtra("albumId",id)).setup()){
            SmartAlbumActivity a=h.get();assertNotNull(a.invalidOriginal);assertEquals(android.view.View.VISIBLE,a.repair.getVisibility());a.repair.performClick();org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();assertNull(a.invalidOriginal);assertEquals(android.view.View.GONE,a.repair.getVisibility());SmartAlbumActivity.GroupEditor group=a.editor;for(int i=0;i<8;i++){group.addGroup(new SmartRule.Group());group=group.gs.get(0);}group.add(new SmartRule.Condition("favorite","eq","1"));a.collect().validate();GalleryInteractionTest.layout(a.findViewById(android.R.id.content),360,1200);android.widget.LinearLayout actions=(android.widget.LinearLayout)group.root.findViewWithTag("smartGroupActions");assertTrue(actions.getWidth()>0);assertEquals(1,actions.getChildCount());for(int n=0;n<1;n++){android.view.View button=actions.getChildAt(n);assertTrue(button.getWidth()>=48);assertTrue(button.getRight()<=actions.getWidth());}assertEquals("{broken",db.getAlbum(id).ruleJson);
        }
    }
}
