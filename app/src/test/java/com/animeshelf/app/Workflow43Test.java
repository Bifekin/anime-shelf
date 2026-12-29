package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.widget.*;
import android.view.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class Workflow43Test {
 LibraryDatabaseTest f;
 @Before public void setup()throws Exception{f=new LibraryDatabaseTest();f.setup();MetadataWriteService.running=false;}
 @Test public void libraryBackupIncludesAllDisplayOptionsOrganizationAndOptionalCache()throws Exception{
  Models.MediaItem m=f.media("backup.jpg");f.db.addTagToMedia(m.id,"角色","MANUAL",1);long group=new TagGroups(f.db).create("作品");new TagGroups(f.db).add(group,f.db.getTagsForMedia(m.id).get(0).id);
  f.context.getSharedPreferences("display",0).edit().putBoolean("destinationNested",true).putBoolean("destinationImagesOnly",true).putString("ratingSort","count").putBoolean("ratingAscending",true).putInt("ratingView",2).putBoolean("showFilenames",true).putLong("tagEditorGroup",group).commit();f.db.getWritableDatabase().execSQL("INSERT INTO library_settings VALUES('folderPin:primary|Test','1')");
  ThumbnailLoader loader=ThumbnailLoader.get(f.context);String name=ThumbnailLoader.cacheName(m.uri,m.uri+"@320@"+m.dateModified+":"+m.size);byte[] cache={4,5,6};Files.write(new File(loader.disk,name).toPath(),cache);
  File with=File.createTempFile("with-cache-",".zip",f.context.getCacheDir()),without=File.createTempFile("no-cache-",".zip",f.context.getCacheDir());LibraryBackup.export(f.context,Uri.fromFile(with),true);LibraryBackup.export(f.context,Uri.fromFile(without),false);
  try(ZipFile zip=new ZipFile(with)){assertNotNull(zip.getEntry("thumbnails/"+name));}try(ZipFile zip=new ZipFile(without)){assertNull(zip.getEntry("thumbnails/"+name));}
  org.json.JSONObject preview=LibraryBackup.inspect(f.context,Uri.fromFile(with));assertTrue(preview.getInt("thumbnailCount")>=1);f.context.getSharedPreferences("display",0).edit().putBoolean("destinationNested",false).putBoolean("destinationImagesOnly",false).putInt("ratingView",0).putBoolean("showFilenames",false).commit();LibraryBackup.restore(f.context,preview);
  assertTrue(f.context.getSharedPreferences("display",0).getBoolean("destinationNested",false));assertTrue(f.context.getSharedPreferences("display",0).getBoolean("destinationImagesOnly",false));assertEquals(2,f.context.getSharedPreferences("display",0).getInt("ratingView",0));assertTrue(f.context.getSharedPreferences("display",0).getBoolean("showFilenames",false));assertEquals(group,f.context.getSharedPreferences("display",0).getLong("tagEditorGroup",0));assertEquals(1,new TagGroups(f.db).groups().size());assertEquals(1,f.scalar("SELECT COUNT(*) FROM library_settings WHERE key LIKE 'folderPin:%'"));Models.MediaItem restored=f.db.getMedia(m.id);String key=ThumbnailLoader.key(restored.uri,320,ThumbnailLoader.mediaVersion(restored),false);File restoredThumb=loader.cacheFile(ThumbnailLoader.cacheName(restored.uri,key));assertArrayEquals(cache,Files.readAllBytes(restoredThumb.toPath()));LibraryBackup.restore(f.context,LibraryBackup.inspect(f.context,Uri.fromFile(without)));assertFalse(restoredThumb.exists());
 }
 @Test public void albumBackupRestoresNamesRulesOrderingOptionsAndSkipsMissingMedia()throws Exception{
  Models.MediaItem a=f.media("one.jpg"),b=f.media("two.jpg");long album=f.db.createAlbum("普通",null,false,null);f.db.addToAlbum(album,Arrays.asList(a.id,b.id));SmartRule rule=new SmartRule();rule.conditions.add(new SmartRule.Condition("rating","gte","4"));long smart=f.db.createAlbum("智能",null,true,rule.toJson());LibraryQuery q=new LibraryQuery();q.mode="album";q.id=album;CustomOrder.save(f.db,q,Arrays.asList(b.id,a.id));
  f.context.getSharedPreferences("display",0).edit().putString("albumSort","modified").putBoolean("albumAscending",false).putString("sort","custom").commit();File file=File.createTempFile("album43-",".json",f.context.getCacheDir());LibraryQuery stale=new LibraryQuery();stale.mode="album";stale.id=99999;f.db.getWritableDatabase().execSQL("INSERT INTO custom_media_order(scope,media_id,position) VALUES(?,?,0)",new Object[]{CustomOrder.scope(stale),b.id});AlbumArchive.export(f.context,Uri.fromFile(file));f.db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{a.id});f.context.getSharedPreferences("display",0).edit().putString("albumSort","name").commit();AlbumArchive.Preview preview=AlbumArchive.inspect(f.context,Uri.fromFile(file));AlbumArchive.Result restored=AlbumArchive.restore(f.context,preview.path,null);
  assertEquals(1,restored.missing);Models.Album normal=f.db.getChildAlbums(restored.container).stream().filter(x->x.name.equals("普通")).findFirst().get(),dynamic=f.db.getChildAlbums(restored.container).stream().filter(x->x.name.equals("智能")).findFirst().get();assertEquals(rule.toJson(),dynamic.ruleJson);assertEquals(1,normal.count);LibraryQuery newScope=new LibraryQuery();newScope.mode="album";newScope.id=normal.id;assertTrue(CustomOrder.exists(f.db,newScope));assertEquals("modified",f.context.getSharedPreferences("display",0).getString("albumSort",""));
 }
 @Test public void directSaveRequiresConfirmationAndCancellationDoesNotCreateBatch()throws Exception{
  long id=f.media("pending.jpg").id;f.db.setRating(id,3);try(ActivityController<MetadataStatusActivity> h=Robolectric.buildActivity(MetadataStatusActivity.class).setup()){SettingsLayoutTest.settle();h.get().more.performClick();AlertDialog confirm=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertTrue(Shadows.shadowOf(confirm).getTitle().toString().contains("保存全部"));confirm.getButton(-2).performClick();SettingsLayoutTest.settle();assertNull(new MetadataWriteBatch(f.context).latest());h.get().more.performClick();confirm=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();confirm.getButton(-1).performClick();SettingsLayoutTest.settle();assertEquals(1,new MetadataWriteBatch(f.context).latest().total);}
 }
 @Test public void conflictAdoptionKeepsStatusPageAndUpdatesRemainingList()throws Exception{
  long id=f.media("conflict43.jpg").id;f.db.setRating(id,4);try(ActivityController<MetadataStatusActivity> h=Robolectric.buildActivity(MetadataStatusActivity.class).setup()){MetadataStatusActivity a=h.get();SettingsLayoutTest.settle();MetadataConflict.show(a,id,"conflict43.jpg",a::reload);SettingsLayoutTest.settle();AlertDialog compare=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertNotNull(compare);View useLibrary=compare.getWindow().getDecorView().findViewWithTag("btn_library");assertNotNull(useLibrary);useLibrary.performClick();SettingsLayoutTest.settle();assertNull(Shadows.shadowOf(a).getNextStartedActivity());assertFalse(a.isFinishing());assertEquals("SAVED",f.state(id));assertEquals(0,a.pending);}
 }
 @Test public void savingRulesPreservesAlbumNameChangedWhileEditorWasOpen()throws Exception{
  SmartRule rule=new SmartRule();rule.conditions.add(new SmartRule.Condition("rating","gte","3"));
  long id=f.db.createAlbum("智能",null,true,rule.toJson());
  Intent intent=new Intent(f.context,SmartAlbumActivity.class).putExtra("albumId",id);
  try(ActivityController<SmartAlbumActivity> h=Robolectric.buildActivity(SmartAlbumActivity.class,intent).setup()){
   SmartAlbumActivity a=h.get();assertTrue(a.name.isFocusable());
   f.db.renameAlbum(id,"新的名称");
   a.editor.add(new SmartRule.Condition("favorite","eq","1"));a.save();
   a.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);ActivitySmokeTest.drain();
   assertFalse(a.isFinishing());
   Models.Album album=f.db.getAlbum(id);assertEquals("新的名称",album.name);
   assertEquals(1,SmartRule.fromJson(album.ruleJson).conditions.size());
   assertEquals(2,a.collect().conditions.size());
   assertEquals("智能",a.name.getText().toString());
   assertTrue(a.name.isEnabled());
   assertTrue(String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()).contains("重新打开"));
  }
 }
 @Test public void explicitNameAndRuleEditsSaveTogetherWhenTheAlbumIsUnchanged()throws Exception{
  SmartRule rule=new SmartRule();rule.conditions.add(new SmartRule.Condition("rating","gte","3"));
  long id=f.db.createAlbum("原名称",null,true,rule.toJson());
  Intent intent=new Intent(f.context,SmartAlbumActivity.class).putExtra("albumId",id);
  try(var h=Robolectric.buildActivity(SmartAlbumActivity.class,intent).setup()){
   var a=h.get();a.name.setText("星级收藏");
   a.editor.add(new SmartRule.Condition("favorite","eq","1"));a.save();
   a.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);ActivitySmokeTest.drain();
   assertTrue(a.isFinishing());
   Models.Album album=f.db.getAlbum(id);assertEquals("星级收藏",album.name);
   assertEquals(2,SmartRule.fromJson(album.ruleJson).conditions.size());
  }
 }
 @Test public void restoredProviderNumberCannotTransferOldTagsToADifferentImage()throws Exception{
  Models.MediaItem original=f.media("original.jpg");
  original.uri="content://media/external/images/media/55";
  f.db.getWritableDatabase().execSQL("UPDATE media SET uri=? WHERE id=?",new Object[]{original.uri,original.id});
  f.db.addTagToMedia(original.id,"原标签","MANUAL",1);
  File zip=File.createTempFile("identity-",".zip",f.context.getCacheDir());
  LibraryBackup.export(f.context,Uri.fromFile(zip));
  LibraryBackup.restore(f.context,LibraryBackup.inspect(f.context,Uri.fromFile(zip)));

  Models.MediaItem other=new Models.MediaItem();
  other.uri=original.uri;other.name="another.jpg";other.relativePath="Elsewhere/";other.size=7;
  long otherId=f.db.upsertMedia(other);
  assertNotEquals(original.id,otherId);
  assertTrue(f.db.getTagsForMedia(otherId).isEmpty());

  // A different provider ID is insufficient. The new stream must match the backed-up digest.
  original.uri="content://media/external/images/media/56";
  File image=new File(original.path);
  original.dateModified=image.lastModified();
  byte[] bytes=Files.readAllBytes(image.toPath());
  var resolver=Shadows.shadowOf(f.context.getContentResolver());
  resolver.registerInputStreamSupplier(Uri.parse(original.uri),()->new ByteArrayInputStream(bytes,0,1));
  assertThrows(OfflineIdentity.Retry.class,()->f.db.upsertMedia(original));
  assertTrue(f.db.getMedia(original.id).offline);
  assertEquals("原标签",f.db.getTagsForMedia(original.id).get(0).name);

  resolver.registerInputStreamSupplier(Uri.parse(original.uri),()->new ByteArrayInputStream(bytes));
  assertEquals(original.id,f.db.upsertMedia(original));
  assertFalse(f.db.getMedia(original.id).offline);
  assertEquals("原标签",f.db.getTagsForMedia(original.id).get(0).name);
  assertTrue(f.db.getTagsForMedia(otherId).isEmpty());
  assertEquals(2,f.scalar("SELECT COUNT(*) FROM media"));
 }
}
