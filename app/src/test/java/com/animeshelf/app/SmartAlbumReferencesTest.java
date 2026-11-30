package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SmartAlbumReferencesTest {
    Context c;AppDatabase db;long alpha,beta,first,second,smart;
    @Before public void setup()throws Exception{
        new ActivitySmokeTest().setup();c=RuntimeEnvironment.getApplication();db=AppDatabase.get(c);alpha=db.createAlbum("甲组",null,false,null);beta=db.createAlbum("乙组",null,false,null);first=db.createAlbum("叶子",alpha,false,null);second=db.createAlbum("叶子",beta,false,null);SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("favorite","eq","1"));smart=db.createAlbum("智能范围",null,true,r.toJson());
    }
    static void quiet(View root){if(root instanceof EditText){((EditText)root).setCursorVisible(false);root.clearFocus();}if(root instanceof ViewGroup)for(int n=0;n<((ViewGroup)root).getChildCount();n++)quiet(((ViewGroup)root).getChildAt(n));}
    void settle()throws Exception{for(int n=0;n<3;n++){TaskUi.worker.submit(()->{}).get(10,TimeUnit.SECONDS);Shadows.shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);Dialog d=org.robolectric.shadows.ShadowDialog.getLatestDialog();if(d!=null)quiet(d.getWindow().getDecorView());}}
    EditText search(View root){if(root instanceof EditText)return (EditText)root;if(root instanceof ViewGroup)for(int n=0;n<((ViewGroup)root).getChildCount();n++){EditText found=search(((ViewGroup)root).getChildAt(n));if(found!=null)return found;}return null;}
    SmartAlbumActivity.ConditionForm open(SmartAlbumActivity a,String field,String value)throws Exception{quiet(a.getWindow().getDecorView());a.openCondition(a.editor,null,new SmartRule.Condition(field,"eq",value));quiet(a.activeDialog.getWindow().getDecorView());settle();return a.activeForm;}
    void field(SmartAlbumActivity.ConditionForm form,String key){for(int n=0;n<form.keys.length;n++)if(key.equals(form.keys[n])){form.field.setSelection(n);Shadows.shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);return;}fail(key);}
    @Test public void catalogShowsParentPathsAndKeepsSameNamedAlbumsDistinct(){
        List<TagUi.Choice> rows=SmartAlbumReferences.choices(db,true,smart);assertEquals(4,rows.size());TagUi.Choice a=rows.stream().filter(x->x.id==first).findFirst().get(),b=rows.stream().filter(x->x.id==second).findFirst().get();assertEquals(a.name,b.name);assertTrue(a.hint.contains("甲组"));assertTrue(b.hint.contains("乙组"));assertTrue(b.search.contains("乙组"));assertFalse(SmartAlbumReferences.choices(db,false,smart).stream().anyMatch(x->x.id==smart));assertTrue(SmartAlbumReferences.choices(db,false,0).stream().anyMatch(x->x.id==smart));
        assertEquals(1,a.depth);
        assertEquals(1,b.depth);
        assertEquals(alpha,rows.get(rows.indexOf(a)-1).id);
        assertEquals(beta,rows.get(rows.indexOf(b)-1).id);
    }
    @Test public void albumNamesAndEditorLabelsNeverEvaluateMediaQueries()throws Exception{
        // A name-only picker remains usable even while its media source cannot query.
        Models.MediaItem item=new Models.MediaItem();item.uri="content://references/fixture";item.name="one.jpg";item.id=db.upsertMedia(item);db.setFavorite(item.id,true);db.getWritableDatabase().execSQL("ALTER TABLE media RENAME TO unavailable_media");
        try{try{db.getAlbums();fail("Fixture must reject result-count queries");}catch(android.database.sqlite.SQLiteException expected){}
            assertEquals(5,SmartAlbumReferences.choices(db,false,0).size());try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class,new Intent(c,SmartAlbumActivity.class).putExtra("albumId",smart)).setup()){
                SmartAlbumActivity a=host.get();assertEquals("智能范围",a.name.getText().toString());a.editor.add(new SmartRule.Condition("albumRef","eq",""+first));assertTrue(a.editor.cs.get(1).summary.getText().toString().contains("叶子"));SmartAlbumActivity.ConditionForm form=open(a,"albumRef",""+second);assertTrue(form.choose.getText().toString().contains("叶子"));a.activeDialog.getButton(-2).performClick();
            }
        }finally{db.getWritableDatabase().execSQL("ALTER TABLE unavailable_media RENAME TO media");}
    }
    @Test public void searchablePickerSelectsTheRightDuplicateLeafWithoutChangingAlbums()throws Exception{
        try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            SmartAlbumActivity a=host.get();quiet(a.getWindow().getDecorView());a.editor.add.performClick();settle();SmartAlbumActivity.ConditionForm form=a.activeForm;
            assertTrue(form.field.isShown());field(form,"albumRef");assertTrue(form.field.isShown());assertEquals("来源相册",form.field.getSelectedItem());assertTrue(form.op.isShown());assertEquals("包括",form.op.getSelectedItem());assertTrue(form.choose.isShown());assertEquals("选择来源相册",form.choose.getText().toString());
            form.choose.performClick();settle();AlertDialog picker=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertTrue(picker.isShowing());EditText input=search(picker.getWindow().getDecorView());assertNotNull(input);input.setText("叶子 普通相册 · 乙组");quiet(picker.getWindow().getDecorView());ListView list=picker.findViewById(android.R.id.list);assertEquals(1,list.getAdapter().getCount());assertEquals(second,list.getAdapter().getItemId(0));list.performItemClick(null,0,second);settle();assertEquals(""+second,form.value().value);assertTrue(form.dialogs.isEmpty());a.activeDialog.getButton(-1).performClick();assertEquals("albumRef",a.collect().conditions.get(0).field);assertEquals(""+second,a.collect().conditions.get(0).value);assertEquals(5,db.getAlbums().size());assertEquals(0,db.getAlbum(second).count);
            a.editor.cs.get(0).summary.performClick();settle();SmartAlbumActivity.ConditionForm existing=a.activeForm;
            assertTrue(existing.field.isShown());assertEquals("包括",existing.op.getSelectedItem());assertTrue(existing.choose.isShown());assertEquals("选择来源相册 · 叶子",existing.choose.getText().toString());assertEquals(""+second,existing.value().value);
            a.activeDialog.getButton(-2).performClick();
        }
    }
    @Test public void lateAlbumLoadIsIgnoredAfterChangingAwayAndBackToSameField()throws Exception{
        try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            SmartAlbumActivity a=host.get();SmartAlbumActivity.ConditionForm form=open(a,"albumRef","");CountDownLatch release=new CountDownLatch(1);TaskUi.worker.execute(()->{try{release.await(10,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}});
            try{form.choose.performClick();field(form,"rating");field(form,"albumRef");}finally{release.countDown();}settle();assertFalse(org.robolectric.shadows.ShadowDialog.getLatestDialog().isShowing());assertTrue(a.activeDialog.isShowing());assertEquals("",form.value().value);a.activeDialog.getButton(-2).performClick();
        }
    }
    @Test public void anOldTagChoiceCannotWriteBackToACancelledOrNewForm()throws Exception{
        db.createTag("角色A");try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            SmartAlbumActivity a=host.get();quiet(a.getWindow().getDecorView());a.openCondition(a.editor,null,new SmartRule.Condition("tag","has","保留原值"));SmartAlbumActivity.ConditionForm old=a.activeForm;quiet(a.activeDialog.getWindow().getDecorView());settle();old.choose.performClick();settle();AlertDialog tags=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();ListView list=findList(tags.getWindow().getDecorView());assertNotNull(list);assertEquals(1,list.getAdapter().getCount());a.activeDialog.getButton(-2).performClick();a.openCondition(a.editor,null,new SmartRule.Condition("rating","gte","4"));quiet(a.activeDialog.getWindow().getDecorView());list.performItemClick(null,0,0);assertEquals("保留原值",old.value().value);assertEquals("4",a.activeForm.value().value);assertTrue(a.draft().conditions.isEmpty());a.activeDialog.getButton(-2).performClick();
        }
    }
    @Test public void queuedPickerCanBeCancelledAndRetriedWithoutChangingItsCondition()throws Exception{
        try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            SmartAlbumActivity a=host.get();SmartAlbumActivity.ConditionForm form=open(a,"albumRef",""+first);CountDownLatch release=new CountDownLatch(1);TaskUi.worker.execute(()->{try{release.await(10,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}});
            try{form.choose.performClick();org.robolectric.shadows.ShadowDialog.getLatestDialog().cancel();}finally{release.countDown();}settle();assertEquals(""+first,form.value().value);assertFalse(org.robolectric.shadows.ShadowDialog.getLatestDialog().isShowing());form.choose.performClick();settle();Dialog picker=org.robolectric.shadows.ShadowDialog.getLatestDialog();assertTrue(picker.isShowing());assertNotNull(picker.findViewById(android.R.id.list));assertEquals(1,form.dialogs.size());a.activeDialog.getButton(-2).performClick();assertFalse(picker.isShowing());assertTrue(form.dialogs.isEmpty());assertTrue(a.draft().conditions.isEmpty());
        }
    }
    ListView findList(View root){if(root instanceof ListView)return (ListView)root;if(root instanceof ViewGroup)for(int n=0;n<((ViewGroup)root).getChildCount();n++){ListView list=findList(((ViewGroup)root).getChildAt(n));if(list!=null)return list;}return null;}
}
