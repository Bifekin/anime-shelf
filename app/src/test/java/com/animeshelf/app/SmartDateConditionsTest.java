package com.animeshelf.app;
import android.app.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w320dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SmartDateConditionsTest {
 MediaBrowseTest f;
 @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
 void settle(){Shadows.shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);}
 SmartAlbumActivity.ConditionForm open(SmartAlbumActivity a,String op,String value){a.name.setCursorVisible(false);a.name.clearFocus();a.openCondition(a.editor,null,new SmartRule.Condition("dateModified",op,value));a.activeForm.value.setCursorVisible(false);a.activeForm.dateQuantity.setCursorVisible(false);settle();return a.activeForm;}
 Set<Long> ids(SmartRule.Condition c){SmartRule r=new SmartRule();r.conditions.add(c);LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=r.toJson();return new HashSet<>(q.ids(f.db));}
 void time(long id,long timestamp){f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=? WHERE id=?",new Object[]{timestamp,id});}
 @Test public void calendarSelectionIsStagedAndDateQueriesUseTheWholeSelectedDay()throws Exception{
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();SmartAlbumActivity.ConditionForm form=open(a,"eq","");assertEquals("当天",form.op.getSelectedItem());assertEquals("选择日期",form.choose.getText().toString());form.choose.performClick();DatePickerDialog picker=(DatePickerDialog)org.robolectric.shadows.ShadowDialog.getLatestDialog();picker.updateDate(2026,2,8);picker.getButton(-1).performClick();settle();assertEquals("2026-03-08",form.value().value);assertEquals("2026-03-08",form.folderPreview.getText().toString());assertTrue(a.draft().conditions.isEmpty());JSONArray range=new JSONArray(SmartValues.dateRange(LocalDate.of(2026,3,8),LocalDate.of(2026,3,8)));time(f.first,range.getLong(1));time(f.second,range.getLong(1)+1);a.activeDialog.confirm.performClick();assertEquals(Collections.singleton(f.first),ids(a.collect().conditions.get(0)));assertEquals(Collections.singleton(f.second),ids(new SmartRule.Condition("dateModified","gt","2026-03-08")));
  }
 }
 @Test public void recentQuantityAndUnitsAreInlineValidatedAndHaveRealRelativeMeaning(){
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();SmartAlbumActivity.ConditionForm form=open(a,"eq","2026-01-02");form.selectOp("lastDays");settle();assertEquals("lastDays",form.value().op);assertEquals("7",form.value().value);assertEquals(View.VISIBLE,form.relativeDate.getVisibility());assertEquals(View.GONE,form.choose.getVisibility());GalleryInteractionTest.layout(a.activeDialog.root,320,800);assertTrue(form.dateQuantity.getWidth()>=48);assertTrue(form.dateUnit.getRight()<=form.relativeDate.getWidth());form.dateQuantity.setText("0");a.activeDialog.confirm.performClick();assertSame(form,a.activeForm);form.dateQuantity.setText("10000");a.activeDialog.confirm.performClick();assertSame(form,a.activeForm);form.dateQuantity.setText("3");form.dateUnit.setSelection(1);settle();assertEquals("lastMonths",form.value().op);assertEquals("3",form.value().value);long now=System.currentTimeMillis();time(f.first,now-40L*86400000);time(f.second,now-400L*86400000);a.activeDialog.confirm.performClick();assertEquals(Collections.singleton(f.first),ids(a.collect().conditions.get(0)));
  }
 }
 @Test public void switchingInputKindsClearsIncompatibleValuesAndLegacyNumericListsStayEditable(){
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();SmartAlbumActivity.ConditionForm form=open(a,"lastYears","2");assertEquals(0,form.dateUnit.getSelectedItemPosition());form.selectOp("eq");settle();assertEquals("",form.value().value);assertEquals(View.GONE,form.relativeDate.getVisibility());form.value.setText("2026-02-03");form.selectOp("lt");settle();assertEquals("2026-02-03",form.value().value);form.selectOp("between");settle();assertEquals("",form.value().value);a.activeDialog.close.performClick();form=open(a,"in","[123,456]");assertEquals("in",form.value().op);assertEquals(View.VISIBLE,form.value.getVisibility());assertEquals(View.GONE,form.choose.getVisibility());a.activeDialog.confirm.performClick();assertEquals("[123,456]",a.collect().conditions.get(0).value);
  }
 }
 @Test public void datePickerCannotWriteAfterChangingFieldAndParentCancelClosesOwnedPicker(){
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();SmartAlbumActivity.ConditionForm form=open(a,"eq","");form.choose.performClick();DatePickerDialog picker=(DatePickerDialog)org.robolectric.shadows.ShadowDialog.getLatestDialog();form.field.setSelection(Arrays.asList(form.keys).indexOf("name"));settle();picker.updateDate(2026,0,2);picker.getButton(-1).performClick();settle();assertEquals("",form.value().value);a.activeDialog.close.performClick();form=open(a,"eq","");form.choose.performClick();picker=(DatePickerDialog)org.robolectric.shadows.ShadowDialog.getLatestDialog();a.activeDialog.close.performClick();assertFalse(picker.isShowing());picker.getButton(-1).performClick();settle();assertEquals("",form.value().value);assertTrue(a.draft().conditions.isEmpty());
  }
 }
 @Test public void relativeDateDraftKeepsUnitAndQuantityAfterRecreation(){
  Bundle saved=new Bundle();try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){SmartAlbumActivity a=host.get();SmartAlbumActivity.ConditionForm form=open(a,"lastMonths","14");assertEquals("14",form.dateQuantity.getText().toString());host.saveInstanceState(saved);}
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).create(saved).start().resume().visible()){
   SmartAlbumActivity a=host.get();a.name.setCursorVisible(false);a.name.clearFocus();a.activeForm.dateQuantity.setCursorVisible(false);settle();assertEquals("lastMonths",a.activeForm.value().op);assertEquals("14",a.activeForm.dateQuantity.getText().toString());assertEquals(1,a.activeForm.dateUnit.getSelectedItemPosition());assertTrue(a.draft().conditions.isEmpty());assertEquals(1,f.db.getAlbums().size());a.activeDialog.close.performClick();
  }
 }
 @Test public void viewerTimePickerCommitsOnlyAfterSavingAndKeepsSecondPrecision(){
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity activity=host.get();
   ZoneId zone=ZoneId.systemDefault();
   long seed=LocalDateTime.of(2026,3,5,11,22,33).atZone(zone).toInstant().toEpochMilli();
   long[] saved={0};
   DateTimePickerUi.modifiedTime(activity,"media.jpg",seed,value->saved[0]=value);
   AlertDialog dialog=(AlertDialog)org.robolectric.shadows.ShadowDialog.getLatestDialog();
   ActivitySmokeTest.text(dialog.getWindow().getDecorView(),"日期 · 2026-03-05").performClick();
   DatePickerDialog date=(DatePickerDialog)org.robolectric.shadows.ShadowDialog.getLatestDialog();
   date.updateDate(2026,3,10);
   date.getButton(-1).performClick();
   settle();
   ActivitySmokeTest.text(dialog.getWindow().getDecorView(),"时间 · 11:22:33").performClick();
   AlertDialog time=(AlertDialog)org.robolectric.shadows.ShadowDialog.getLatestDialog();
   View root=time.getWindow().getDecorView();
   TimePicker clock=find(root,TimePicker.class);
   assertNotNull(clock);
   clock.setHour(15);
   clock.setMinute(45);
   NumberPicker seconds=find(root,NumberPicker.class);
   assertNotNull(seconds);
   seconds.setValue(7);
   time.getButton(-1).performClick();
   settle();
   assertNotNull(ActivitySmokeTest.text(dialog.getWindow().getDecorView(),"时间 · 15:45:07"));
   assertEquals(0,saved[0]);
   dialog.getButton(-1).performClick();
   assertEquals(LocalDateTime.of(2026,4,10,15,45,7).atZone(zone).toInstant().toEpochMilli(),saved[0]);
  }
 }

 private static <T extends View> T find(View view,Class<T> type){
  if(type.isInstance(view))return type.cast(view);
  if(view instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
   T result=find(group.getChildAt(i),type);
   if(result!=null)return result;
  }
  return null;
 }

 @Test public void rangeChangesStayLocalUntilConfirmedAndInvalidOrderKeepsTheDialogOpen()throws Exception{
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();String original=SmartValues.dateRange(LocalDate.of(2026,1,1),LocalDate.of(2026,1,3));SmartAlbumActivity.ConditionForm form=open(a,"between",original);form.choose.performClick();AlertDialog range=(AlertDialog)org.robolectric.shadows.ShadowDialog.getLatestDialog();Button from=ActivitySmokeTest.text(range.getWindow().getDecorView(),"开始日期 · 2026-01-01") instanceof Button?(Button)ActivitySmokeTest.text(range.getWindow().getDecorView(),"开始日期 · 2026-01-01"):null;assertNotNull(from);from.performClick();DatePickerDialog calendar=(DatePickerDialog)org.robolectric.shadows.ShadowDialog.getLatestDialog();calendar.updateDate(2026,0,5);calendar.getButton(-1).performClick();settle();assertEquals(original,form.value().value);range.getButton(-1).performClick();assertTrue(range.isShowing());Button to=(Button)ActivitySmokeTest.text(range.getWindow().getDecorView(),"结束日期 · 2026-01-03");to.performClick();calendar=(DatePickerDialog)org.robolectric.shadows.ShadowDialog.getLatestDialog();calendar.updateDate(2026,0,6);calendar.getButton(-1).performClick();settle();range.getButton(-1).performClick();assertEquals(SmartValues.dateRange(LocalDate.of(2026,1,5),LocalDate.of(2026,1,6)),form.value().value);assertTrue(a.draft().conditions.isEmpty());a.activeDialog.close.performClick();assertTrue(a.draft().conditions.isEmpty());
  }
 }
}
