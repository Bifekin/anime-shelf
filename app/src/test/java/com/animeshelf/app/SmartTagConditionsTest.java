package com.animeshelf.app;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w320dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SmartTagConditionsTest {
 MediaBrowseTest f;
 @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
 void settle()throws Exception{TaskUi.worker.submit(()->{}).get(10,TimeUnit.SECONDS);Shadows.shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);}
 SmartAlbumActivity.ConditionForm open(SmartAlbumActivity a,String op,String value)throws Exception{a.name.setCursorVisible(false);a.name.clearFocus();a.openCondition(a.editor,null,new SmartRule.Condition("tag",op,value));a.activeForm.value.setCursorVisible(false);settle();return a.activeForm;}
 SmartRule rule(String op,String value){SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("tag",op,value));return r;}
 Set<Long> ids(SmartRule r){LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=SmartRule.fromJson(r.toJson()).toJson();return new HashSet<>(q.ids(f.db));}
 long media(String name){Models.MediaItem m=new Models.MediaItem();m.uri="content://multi-tags/"+name;m.name=name;return f.db.upsertMedia(m);}
 ListView list(RulePage page){return (ListView)page.root.getChildAt(2);}
 RulePage chooseTags(SmartAlbumActivity.ConditionForm form)throws Exception{
  assertTrue(form.choose.performClick());
  // SmartTagRules.choose uses TaskUi.loadRead, which posts the picker from interactionWorker.
  TaskUi.interactionWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
  Shadows.shadowOf(Looper.getMainLooper()).idle();
  assertEquals(1,form.dialogs.size());
  assertTrue(form.dialogs.get(0) instanceof RulePage);
  RulePage page=(RulePage)form.dialogs.get(0);
  assertTrue(page.isShowing());
  QueryDefinitionTest.awaitRows(list(page));
  assertSame(page,org.robolectric.shadows.ShadowDialog.getLatestDialog());
  return page;
 }
 @Test public void threeRelationsAndNestedBooleanGroupsKeepTheirDistinctMeanings(){
  long b=f.db.createTag("第二标签"),onlyB=media("onlyB.jpg"),none=media("none.jpg");f.db.addTagToMedia(f.first,b,"MANUAL",1);f.db.addTagToMedia(onlyB,b,"MANUAL",1);String selection=SmartTagRules.value(Arrays.asList(f.tag,b,f.tag));assertEquals(2,SmartTagRules.ids(selection).size());
  assertEquals(Collections.singleton(f.first),ids(rule("allTags",selection)));assertEquals(new HashSet<>(Arrays.asList(f.first,f.second,onlyB)),ids(rule("anyTags",selection)));assertEquals(Collections.singleton(none),ids(rule("noTags",selection)));SmartRule nested=new SmartRule();nested.conditions.add(new SmartRule.Condition("rating","gte","4"));SmartRule.Group choices=new SmartRule.Group();choices.conditions.add(new SmartRule.Condition("tag","anyTags",selection));nested.groups.add(choices);assertEquals(Collections.singleton(f.first),ids(nested));nested.not=true;assertEquals(new HashSet<>(Arrays.asList(f.second,onlyB,none)),ids(nested));
 }
 @Test public void referencesSurviveRenameAndInvalidIdsOrExcessBindingsFailClosed(){
  String selected=SmartTagRules.value(Collections.singleton(f.tag));assertTrue(f.db.renameTag(f.tag,"改名后的标签"));assertEquals(new HashSet<>(Arrays.asList(f.first,f.second)),ids(rule("allTags",selected)));assertEquals("改名后的标签",SmartTagRules.label(f.db,selected));for(String bad:new String[]{"[]","[0]","[-1]","[1.5]","[true]","[null]","[\"abc\"]","[\"1 OR 1=1\"]","[9223372036854775808]"})assertEquals(bad,"0=1",rule("noTags",bad).toSql().where);
  List<Long> many=new ArrayList<>();for(long n=1;n<=200;n++)many.add(n);String value=SmartTagRules.value(many);SmartRule tooMany=new SmartRule();for(int n=0;n<5;n++)tooMany.conditions.add(new SmartRule.Condition("tag","allTags",value));assertEquals("0=1",tooMany.toSql().where);assertTrue(tooMany.toSql().args.isEmpty());
 }
 @Test public void fullPageSelectionIsStagedKeepsChecksAndSummarizesNames()throws Exception{
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();
   SmartAlbumActivity.ConditionForm form=open(a,"allTags","");
   assertEquals(View.GONE,form.value.getVisibility());
   assertEquals("全部包括",form.op.getSelectedItem());
   RulePage child=chooseTags(form);
   assertEquals(-1,child.getWindow().getAttributes().width);
   assertEquals(1,list(child).getCount());
   child.confirm.performClick();
   assertTrue(child.isShowing());
   list(child).performItemClick(null,0,0);
   assertEquals("",form.value().value);
   child.confirm.performClick();
   assertEquals(Collections.singleton(f.tag),SmartTagRules.ids(form.value().value));
   assertEquals("abc",form.folderPreview.getText().toString());
   assertTrue(a.draft().conditions.isEmpty());
   child=chooseTags(form);
   assertTrue(list(child).isItemChecked(0));
   list(child).performItemClick(null,0,0);
   child.close.performClick();
   a.activeDialog.confirm.performClick();
   assertTrue(a.editor.cs.get(0).summary.getText().toString().contains("abc"));
   assertEquals(23,form.field.getCount());assertEquals(a.getString(R.string.origin_label),form.field.getItemAtPosition(15));
   assertEquals(1,f.db.getAlbums().size());
  }
 }
 @Test public void changingToTextComparisonClearsIdsAndOldSelectionsCannotWriteBack()throws Exception{
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
   SmartAlbumActivity a=host.get();
   SmartAlbumActivity.ConditionForm form=open(a,"allTags",SmartTagRules.value(Collections.singleton(f.tag)));
   RulePage child=chooseTags(form);
   form.selectOp("contains");
   settle();
   assertEquals("",form.value().value);
   assertEquals(View.VISIBLE,form.value.getVisibility());
   child.confirm.performClick();
   assertEquals("",form.value().value);
   form.value.setText("a_%");
   form.selectOp("allTags");
   settle();
   assertEquals("",form.value().value);
   child=chooseTags(form);
   a.activeDialog.close.performClick();
   assertFalse(child.isShowing());
   assertTrue(a.draft().conditions.isEmpty());
  }
 }
 @Test public void unconfirmedTagSetRestoresOnRotationAndLegacySingleTagStaysEditable()throws Exception{
  Bundle saved=new Bundle();try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){SmartAlbumActivity a=host.get();open(a,"noTags",SmartTagRules.value(Collections.singleton(f.tag)));host.saveInstanceState(saved);}
  try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).create(saved).start().resume().visible()){
   SmartAlbumActivity a=host.get();a.name.setCursorVisible(false);a.name.clearFocus();assertEquals("noTags",a.activeForm.value().op);assertEquals(Collections.singleton(f.tag),SmartTagRules.ids(a.activeForm.value().value));assertEquals("abc",a.activeForm.folderPreview.getText().toString());assertTrue(a.draft().conditions.isEmpty());a.activeDialog.close.performClick();SmartAlbumActivity.ConditionForm old=open(a,"has","abc");assertEquals("has",old.value().op);assertEquals(View.VISIBLE,old.value.getVisibility());a.activeDialog.confirm.performClick();assertEquals("has",a.collect().conditions.get(0).op);
  }
 }
 File backup()throws Exception{File file=File.createTempFile("multi-tag-archive-",".json",f.c.getCacheDir());AlbumArchive.export(f.c,Uri.fromFile(file));return file;}
 Models.Album named(long parent,String name){return f.db.getChildAlbums(parent).stream().filter(a->a.name.equals(name)).findFirst().get();}
 @Test public void archiveRestoreRemapsEveryTagInsteadOfReusingOldIds()throws Exception{
  long b=f.db.createTag("另一个标签");f.db.addTagToMedia(f.first,b,"MANUAL",1);f.db.createAlbum("多标签规则",null,true,rule("allTags",SmartTagRules.value(Arrays.asList(f.tag,b))).toJson());File archive=backup();f.db.deleteTag(f.tag);long current=f.db.createTag("abc");assertNotEquals(f.tag,current);f.db.addTagToMedia(f.first,current,"MANUAL",1);AlbumArchive.Preview preview=AlbumArchive.inspect(f.c,Uri.fromFile(archive));AlbumArchive.Result restored=AlbumArchive.restore(f.c,preview.path,null);SmartRule r=SmartRule.fromJson(named(restored.container,"多标签规则").ruleJson);assertEquals(new HashSet<>(Arrays.asList(current,b)),SmartTagRules.ids(r.conditions.get(0).value));assertEquals(Collections.singleton(f.first),ids(r));assertEquals(0,restored.disabled);
 }
 @Test public void missingArchiveReferenceDisablesTheWholeConditionEvenUnderExclusion()throws Exception{
  f.db.createAlbum("排除标签",null,true,rule("noTags",SmartTagRules.value(Collections.singleton(f.tag))).toJson());File archive=backup();JSONObject json=new JSONObject(new String(java.nio.file.Files.readAllBytes(archive.toPath()),StandardCharsets.UTF_8));json.put("tags",new JSONArray());java.nio.file.Files.write(archive.toPath(),json.toString().getBytes(StandardCharsets.UTF_8));AlbumArchive.Preview preview=AlbumArchive.inspect(f.c,Uri.fromFile(archive));AlbumArchive.Result restored=AlbumArchive.restore(f.c,preview.path,null);SmartRule r=SmartRule.fromJson(named(restored.container,"排除标签").ruleJson);assertEquals("unavailable",r.conditions.get(0).field);assertEquals("0=1",r.toSql().where);assertEquals(1,restored.disabled);
 }
}
