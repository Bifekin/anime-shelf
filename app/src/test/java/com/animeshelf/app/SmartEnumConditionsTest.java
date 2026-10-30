package com.animeshelf.app;

import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w320dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SmartEnumConditionsTest {
 MediaBrowseTest f;
 @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
 void settle(){Shadows.shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);}
 SmartAlbumActivity.ConditionForm open(SmartAlbumActivity a,String field,String op,String value){a.name.setCursorVisible(false);a.name.clearFocus();a.openCondition(a.editor,null,new SmartRule.Condition(field,op,value));a.activeForm.value.setCursorVisible(false);settle();return a.activeForm;}
 void field(SmartAlbumActivity.ConditionForm form,String key){form.field.setSelection(Arrays.asList(form.keys).indexOf(key));settle();}
 Set<Long> ids(String field,String op,String value){SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition(field,op,value));LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=SmartRule.fromJson(r.toJson()).toJson();return new HashSet<>(q.ids(f.db));}
 <T extends View>T find(View root,Class<T> type){if(type.isInstance(root))return type.cast(root);if(root instanceof ViewGroup)for(int n=0;n<((ViewGroup)root).getChildCount();n++){T child=find(((ViewGroup)root).getChildAt(n),type);if(child!=null)return child;}return null;}
 @Test public void directionsSelectARealUnionAndInvalidListsFailClosed(){
  f.db.getWritableDatabase().execSQL("UPDATE media SET width=100,height=200 WHERE id=?",new Object[]{f.first});f.db.getWritableDatabase().execSQL("UPDATE media SET width=200,height=100 WHERE id=?",new Object[]{f.second});Models.MediaItem square=new Models.MediaItem();square.uri="content://enum/square";square.name="square.jpg";square.width=100;square.height=100;long third=f.db.upsertMedia(square);Models.MediaItem unknown=new Models.MediaItem();unknown.uri="content://enum/unknown";unknown.name="unknown.jpg";long fourth=f.db.upsertMedia(unknown);
  assertEquals(new HashSet<>(Arrays.asList(f.first,f.second)),ids("orientation","in","[\"portrait\",\"landscape\"]"));assertEquals(Collections.singleton(third),ids("orientation","in","[\"square\"]"));assertEquals(new HashSet<>(Arrays.asList(third,fourth)),ids("orientation","notIn","[\"portrait\",\"landscape\"]"));assertEquals(Collections.singleton(f.first),ids("orientation","eq","竖图"));
  for(String bad:new String[]{"[]","[\"upsideDown\"]","[1]","[\"square\",null]","[\"portrait\",\"landscape\",\"square\",\"square\"]"})assertTrue(bad,ids("orientation","in",bad).isEmpty());
 }
 @Test public void inlineDirectionCheckboxesAreStagedAndCannotSaveEmptySelection(){
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();SmartAlbumActivity.ConditionForm form=open(a,"folder","in","");field(form,"orientation");assertEquals(View.GONE,form.op.getVisibility());assertEquals(View.GONE,form.value.getVisibility());assertEquals(View.GONE,form.choose.getVisibility());assertEquals(3,form.inlineChoices.getChildCount());form.inlineChoices.getChildAt(0).performClick();form.inlineChoices.getChildAt(1).performClick();assertEquals("[\"portrait\",\"landscape\"]",form.value().value);assertTrue(a.draft().conditions.isEmpty());form.inlineChoices.getChildAt(0).performClick();form.inlineChoices.getChildAt(1).performClick();a.activeDialog.confirm.performClick();assertSame(form,a.activeForm);form.inlineChoices.getChildAt(2).performClick();a.activeDialog.confirm.performClick();assertEquals("[\"square\"]",a.collect().conditions.get(0).value);assertTrue(SmartValues.display(a.collect().conditions.get(0)).contains("方形"));
  }
 }
 @Test public void mediaAndFavoriteUseInlineRadioAndKeepLegacyNegation(){
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();SmartAlbumActivity.ConditionForm form=open(a,"folder","in","");field(form,"video");assertEquals("0",form.value().value);assertEquals(View.GONE,form.op.getVisibility());RadioGroup radios=find(form.inlineChoices,RadioGroup.class);radios.getChildAt(1).performClick();assertEquals("1",form.value().value);assertTrue(a.draft().conditions.isEmpty());a.activeDialog.close.performClick();form=open(a,"favorite","neq","true");assertEquals(View.VISIBLE,form.op.getVisibility());radios=find(form.inlineChoices,RadioGroup.class);assertTrue(((RadioButton)radios.getChildAt(0)).isChecked());a.activeDialog.confirm.performClick();assertEquals("neq",a.collect().conditions.get(0).op);assertEquals(Collections.singleton(f.second),ids("favorite","neq","true"));
  }
 }
 @Test public void ratingChoiceIsFullPageRequiresSelectionAndOnlyAppliesOnConfirmation(){
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();SmartAlbumActivity.ConditionForm form=open(a,"folder","in","");field(form,"rating");assertEquals("in",form.value().op);assertEquals(View.GONE,form.op.getVisibility());assertEquals("选择评级",form.choose.getText().toString());form.choose.performClick();RulePage child=(RulePage)org.robolectric.shadows.ShadowDialog.getLatestDialog();GalleryInteractionTest.layout(child.root,320,800);assertEquals(-1,child.getWindow().getAttributes().width);assertTrue(child.confirm.isShown());ListView list=find(child.root,ListView.class);assertEquals(6,list.getCount());child.confirm.performClick();assertTrue(child.isShowing());list.performItemClick(null,0,0);list.performItemClick(null,4,4);assertEquals("",form.value().value);child.confirm.performClick();assertEquals("[0,4]",form.value().value);assertTrue(a.draft().conditions.isEmpty());form.choose.performClick();child=(RulePage)org.robolectric.shadows.ShadowDialog.getLatestDialog();list=find(child.root,ListView.class);assertTrue(list.isItemChecked(0));assertTrue(list.isItemChecked(4));list.performItemClick(null,5,5);child.close.performClick();assertEquals("[0,4]",form.value().value);a.activeDialog.confirm.performClick();assertEquals(new HashSet<>(Arrays.asList(f.first,f.second)),ids("rating","in",a.collect().conditions.get(0).value));
  }
 }
 @Test public void oldRatingComparisonsKeepTheirMeaningAndNumericEditor(){
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();SmartAlbumActivity.ConditionForm form=open(a,"rating","gte","4");assertEquals(View.VISIBLE,form.op.getVisibility());assertEquals(View.VISIBLE,form.value.getVisibility());assertEquals(View.GONE,form.choose.getVisibility());a.activeDialog.confirm.performClick();assertEquals("gte",a.collect().conditions.get(0).op);assertEquals(Collections.singleton(f.first),ids("rating","gte","4"));form=open(a,"orientation","neq","横图");assertEquals(View.VISIBLE,form.op.getVisibility());a.activeDialog.confirm.performClick();assertEquals("neq",a.collect().conditions.get(1).op);assertEquals("横图",a.collect().conditions.get(1).value);
  }
 }
 @Test public void abandonedRatingPickerCannotWriteIntoNewFieldAndParentCloseDismissesIt(){
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();SmartAlbumActivity.ConditionForm form=open(a,"rating","in","[4]");form.choose.performClick();RulePage child=(RulePage)org.robolectric.shadows.ShadowDialog.getLatestDialog();field(form,"name");child.confirm.performClick();assertEquals("",form.value().value);assertFalse(child.isShowing());field(form,"rating");form.choose.performClick();child=(RulePage)org.robolectric.shadows.ShadowDialog.getLatestDialog();a.activeDialog.close.performClick();assertFalse(child.isShowing());assertTrue(a.draft().conditions.isEmpty());
  }
 }
 @Test public void directionDraftSurvivesRecreationWithoutCommittingAlbum(){
  Bundle saved=new Bundle();try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();SmartAlbumActivity.ConditionForm form=open(a,"orientation","in","[\"portrait\"]");form.inlineChoices.getChildAt(1).performClick();host.saveInstanceState(saved);
  }
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).create(saved).start().resume().visible()){
   SmartAlbumActivity a=host.get();a.name.setCursorVisible(false);a.name.clearFocus();assertNotNull(a.activeForm);assertEquals("[\"portrait\",\"landscape\"]",a.activeForm.value().value);assertTrue(((CheckBox)a.activeForm.inlineChoices.getChildAt(0)).isChecked());assertTrue(((CheckBox)a.activeForm.inlineChoices.getChildAt(1)).isChecked());assertTrue(a.draft().conditions.isEmpty());assertEquals(1,f.db.getAlbums().size());a.activeDialog.close.performClick();
  }
 }
 @Test public void extensionChoicesAreFullPageAndKeepAnOldUnknownFormat()throws Exception{
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();SmartAlbumActivity.ConditionForm form=open(a,"extension","notIn","[\".CUSTOM\",\"JPG\"]");assertEquals(2,form.op.getCount());assertEquals(View.GONE,form.value.getVisibility());assertEquals("选择扩展名",form.choose.getText().toString());form.choose.performClick();TaskUi.worker.submit(()->{}).get(10,TimeUnit.SECONDS);settle();RulePage child=(RulePage)org.robolectric.shadows.ShadowDialog.getLatestDialog();ListView list=find(child.root,ListView.class);int custom=-1,jpg=-1;for(int n=0;n<list.getCount();n++){if("CUSTOM".equals(list.getItemAtPosition(n)))custom=n;if("JPG".equals(list.getItemAtPosition(n)))jpg=n;}assertTrue(custom>=0);assertTrue(jpg>=0);assertTrue(list.isItemChecked(custom));assertTrue(list.isItemChecked(jpg));list.performItemClick(null,jpg,jpg);child.confirm.performClick();assertEquals("notIn",form.value().op);assertEquals("[\"custom\"]",form.value().value);assertTrue(a.draft().conditions.isEmpty());a.activeDialog.confirm.performClick();assertEquals(new HashSet<>(Arrays.asList(f.first,f.second)),ids("extension","notIn","[\"custom\"]"));
  }
 }
 @Test public void extensionLegacyOperatorRemainsEditableAndStalePickerCannotChangeAnotherField()throws Exception{
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();SmartAlbumActivity.ConditionForm form=open(a,"extension","endsWith","pg");assertEquals(3,form.op.getCount());assertEquals("endsWith",form.value().op);assertEquals(View.VISIBLE,form.value.getVisibility());a.activeDialog.confirm.performClick();assertEquals("endsWith",a.collect().conditions.get(0).op);form=open(a,"extension","in","[\"jpg\"]");form.choose.performClick();TaskUi.worker.submit(()->{}).get(10,TimeUnit.SECONDS);settle();RulePage child=(RulePage)org.robolectric.shadows.ShadowDialog.getLatestDialog();field(form,"tagCount");child.confirm.performClick();assertEquals("",form.value().value);assertFalse(child.isShowing());a.activeDialog.close.performClick();
  }
 }
 @Test public void countsPixelsAndTextCanBeEnteredDirectlyWithoutASecondButton(){
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();SmartAlbumActivity.ConditionForm form=open(a,"tagCount","gte","1");assertEquals(View.VISIBLE,form.value.getVisibility());assertEquals(View.GONE,form.choose.getVisibility());assertEquals(android.text.InputType.TYPE_CLASS_NUMBER,form.value.getInputType()&android.text.InputType.TYPE_MASK_CLASS);assertEquals(0,form.value.getInputType()&android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);a.activeDialog.confirm.performClick();assertEquals(new HashSet<>(Arrays.asList(f.first,f.second)),ids("tagCount","gte","1"));form=open(a,"megapixels","gt","1.5");assertTrue((form.value.getInputType()&android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL)!=0);assertEquals(View.GONE,form.choose.getVisibility());field(form,"name");assertEquals(android.text.InputType.TYPE_CLASS_TEXT,form.value.getInputType()&android.text.InputType.TYPE_MASK_CLASS);assertEquals(View.GONE,form.choose.getVisibility());field(form,"rating");assertEquals(View.VISIBLE,form.choose.getVisibility());a.activeDialog.close.performClick();
  }
 }
}
