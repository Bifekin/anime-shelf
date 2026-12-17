package com.animeshelf.app;
import android.content.Intent;
import android.os.Looper;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w320dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SmartConditionWorkflowTest {
 @Test public void numericAndFilenameListsAcceptMultipleValuesInTheForm()throws Exception{
  MediaBrowseTest fixture=new MediaBrowseTest();
  fixture.setup();
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity activity=host.get();
   activity.name.setCursorVisible(false);
   activity.openCondition(activity.editor,null,new SmartRule.Condition("tagCount","in",""));
   SmartAlbumActivity.ConditionForm count=activity.activeForm;
   count.value.setCursorVisible(false);
   assertFalse(Arrays.asList(count.ops).contains("isEmpty"));
   assertTrue(count.inputHint.getText().toString().contains("逗号"));
   count.value.setText("0, 2，5");
   activity.activeDialog.confirm.performClick();
   assertEquals("[0,2,5]",activity.editor.cs.get(0).condition.value);
   activity.openCondition(activity.editor,null,new SmartRule.Condition("name","notIn",""));
   SmartAlbumActivity.ConditionForm name=activity.activeForm;
   name.value.setCursorVisible(false);
   assertFalse(Arrays.asList(name.ops).contains("isNotEmpty"));
   assertTrue(name.inputHint.getText().toString().contains("每行"));
   name.value.setText("[封面].jpg\n海报,缩略图.png");
   activity.activeDialog.confirm.performClick();
   org.json.JSONArray names=new org.json.JSONArray(activity.editor.cs.get(1).condition.value);
   assertEquals("[封面].jpg",names.getString(0));
   assertEquals("海报,缩略图.png",names.getString(1));
  }
 }

 @Test public void allTwelveConditionFormsSaveAndReopenAsTheSameQueryWithoutChangingMedia()throws Exception{
  MediaBrowseTest f=new MediaBrowseTest();f.setup();long modified=System.currentTimeMillis()-10000;f.db.getWritableDatabase().execSQL("UPDATE media SET width=1600,height=1200,extension='jpg',date_modified=? WHERE id=?",new Object[]{modified,f.first});long revision=f.db.getReadableDatabase().compileStatement("SELECT COALESCE(SUM(revision),0) FROM sidecar_jobs").simpleQueryForLong();
  List<SmartRule.Condition> seeds=Arrays.asList(new SmartRule.Condition("folder","in",SmartValues.folders(Collections.singleton("primary|Pictures/Test"),false)),new SmartRule.Condition("tag","allTags",SmartTagRules.value(Collections.singleton(f.tag))),new SmartRule.Condition("tagCount","eq","1"),new SmartRule.Condition("rating","in","[4,5]"),new SmartRule.Condition("orientation","in","[\"landscape\"]"),new SmartRule.Condition("video","eq","0"),new SmartRule.Condition("extension","in","[\"jpg\"]"),new SmartRule.Condition("name","contains","abc_100%"),new SmartRule.Condition("fullPath","contains","/Pictures/Test/"),new SmartRule.Condition("megapixels","gte","1.5"),new SmartRule.Condition("favorite","eq","1"),new SmartRule.Condition("dateModified","lastDays","7"));
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();a.name.setCursorVisible(false);a.name.clearFocus();for(SmartRule.Condition seed:seeds){a.openCondition(a.editor,null,seed);a.activeForm.value.setCursorVisible(false);a.activeForm.dateQuantity.setCursorVisible(false);Shadows.shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);assertEquals(23,a.activeForm.field.getCount());assertEquals(a.getString(R.string.origin_label),a.activeForm.field.getItemAtPosition(15));a.activeDialog.confirm.performClick();assertNull(a.activeForm);}assertEquals(12,a.collect().conditions.size());LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=a.collect().toJson();assertEquals(Collections.singletonList(f.first),q.ids(f.db));a.name.setText("十二类组合");a.save();a.worker.submit(()->{}).get(10,TimeUnit.SECONDS);Shadows.shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);assertTrue(a.isFinishing());
  }
  Models.Album saved=f.db.getAlbums().stream().filter(a->a.name.equals("十二类组合")).findFirst().get();String original=saved.ruleJson;assertEquals(12,SmartRule.fromJson(original).conditions.size());
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class,new Intent(f.c,SmartAlbumActivity.class).putExtra("albumId",saved.id)).setup()){
   SmartAlbumActivity a=host.get();a.name.setCursorVisible(false);a.name.clearFocus();assertEquals("十二类组合",a.name.getText().toString());assertEquals(12,a.editor.cs.size());for(int n=0;n<seeds.size();n++){a.editor.cs.get(n).summary.performClick();a.activeForm.value.setCursorVisible(false);a.activeForm.dateQuantity.setCursorVisible(false);Shadows.shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);SmartRule.Condition result=a.activeForm.value();assertEquals(seeds.get(n).field,result.field);assertEquals(seeds.get(n).op,result.op);assertEquals(seeds.get(n).value,result.value);assertEquals(23,a.activeForm.field.getCount());assertEquals(a.getString(R.string.origin_label),a.activeForm.field.getItemAtPosition(15));a.activeDialog.close.performClick();}assertEquals(original,f.db.getAlbum(saved.id).ruleJson);LibraryQuery q=new LibraryQuery();q.mode="smart";q.id=saved.id;assertEquals(Collections.singletonList(f.first),q.ids(f.db));
  }
  assertEquals(modified,f.db.getMedia(f.first).dateModified);assertEquals(4,f.db.getMedia(f.first).rating);assertTrue(f.db.getMedia(f.first).favorite);assertEquals(1,f.db.getTagsForMedia(f.first).size());assertEquals(revision,f.db.getReadableDatabase().compileStatement("SELECT COALESCE(SUM(revision),0) FROM sidecar_jobs").simpleQueryForLong());
 }
}
