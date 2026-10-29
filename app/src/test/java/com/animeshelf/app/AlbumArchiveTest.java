package com.animeshelf.app;
import android.app.AlertDialog;
import android.content.*;
import android.net.Uri;
import android.view.View;
import java.io.*;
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

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class AlbumArchiveTest {
    MediaBrowseTest f;
    @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
    File file()throws Exception{return File.createTempFile("album-test-",".json",f.c.getCacheDir());}
    File backup()throws Exception{File file=file();AlbumArchive.export(f.c,Uri.fromFile(file));return file;}
    long revision(){return f.db.getReadableDatabase().compileStatement("SELECT COALESCE(SUM(revision),0) FROM sidecar_jobs").simpleQueryForLong();}
    SmartRule condition(String field,String value){SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition(field,"eq",value));return r;}
    LibraryQuery query(long id,boolean smart){LibraryQuery q=new LibraryQuery();q.mode=smart?"smart":"album";q.id=id;return q;}
    Models.Album named(long parent,String name){return f.db.getChildAlbums(parent).stream().filter(a->a.name.equals(name)).findFirst().get();}
    @Test public void appendRestoreKeepsExistingDataAndRemapsNestedLiveReferencesAndCovers()throws Exception{
        SmartRule scoped=condition("tagId",""+f.tag);scoped.parentOnly=true;long child=f.db.createAlbum("标签子集",f.album,true,scoped.toJson());CategoryCovers.album(f.db,child,f.second);SmartRule refer=condition("albumRef",""+f.album);refer.conditions.add(new SmartRule.Condition("rating","gte","4"));f.db.createAlbum("引用",null,true,refer.toJson());long group=new TagGroups(f.db).create("作品");new TagGroups(f.db).add(group,f.tag);LibraryQuery groupQuery=new LibraryQuery();groupQuery.mode="tagGroup";groupQuery.id=group;f.db.createAlbum("来源组",null,true,SmartSource.convert(groupQuery).toJson());long baseline=revision();int albums=f.db.getAlbums().size();File archive=backup();AlbumArchive.Preview p=AlbumArchive.inspect(f.c,Uri.fromFile(archive));assertEquals(albums,f.db.getAlbums().size());assertEquals(4,p.albums);assertEquals(2,p.members);assertEquals(2,p.matched);
        AlbumArchive.Result result=AlbumArchive.restore(f.c,p.path,null);assertEquals(4,result.albums);assertEquals(2,result.members);assertEquals(0,result.disabled);assertEquals(albums+5,f.db.getAlbums().size());Models.Album restored=named(result.container,"Album"),subset=named(restored.id,"标签子集"),reference=named(result.container,"引用");assertNotEquals(f.album,restored.id);assertEquals(2,query(restored.id,false).count(f.db));assertEquals(2,query(subset.id,true).count(f.db));assertEquals(Collections.singletonList(f.first),query(reference.id,true).ids(f.db));assertEquals(f.db.getMedia(f.second).uri,f.db.getAlbumCoverUri(subset.id));assertEquals(""+restored.id,SmartRule.fromJson(reference.ruleJson).conditions.get(0).value);assertEquals(2,f.db.getAlbum(f.album).count);assertEquals(baseline,revision());assertEquals(1,f.db.getTagsForMedia(f.first).size());assertEquals(0,result.missing);
        int count=f.db.getAlbums().size();AlbumArchive.discard(f.c,p.path);AlbumArchive.Result repeated=AlbumArchive.restore(f.c,p.path,null);assertTrue(repeated.already);assertEquals(result.container,repeated.container);assertEquals(count,f.db.getAlbums().size());
    }
    @Test public void restoreMatchesFilesAgainAndSkipsChangedReplacements()throws Exception{
        f.db.getWritableDatabase().execSQL("UPDATE media SET size=100,date_modified=10 WHERE id=?",new Object[]{f.first});AlbumArchive.Preview p=AlbumArchive.inspect(f.c,Uri.fromFile(backup()));assertEquals(2,p.matched);f.db.getWritableDatabase().execSQL("UPDATE media SET size=101 WHERE id=?",new Object[]{f.first});AlbumArchive.Result result=AlbumArchive.restore(f.c,p.path,null);assertEquals(1,result.members);assertEquals(1,result.missing);Models.Album restored=named(result.container,"Album");assertEquals(Collections.singletonList(f.second),query(restored.id,false).ids(f.db));assertEquals(2,f.db.getAlbum(f.album).count);
    }
    @Test public void missingTagIsAVisibleUnavailableConditionEvenInsideNegation()throws Exception{
        SmartRule r=condition("tagId",""+f.tag);r.not=true;f.db.createAlbum("失效排除",null,true,r.toJson());File archive=backup();JSONObject json=new JSONObject(new String(java.nio.file.Files.readAllBytes(archive.toPath()),StandardCharsets.UTF_8));json.put("tags",new JSONArray());java.nio.file.Files.write(archive.toPath(),json.toString().getBytes(StandardCharsets.UTF_8));AlbumArchive.Preview p=AlbumArchive.inspect(f.c,Uri.fromFile(archive));AlbumArchive.Result result=AlbumArchive.restore(f.c,p.path,null);assertEquals(1,result.disabled);Models.Album restored=named(result.container,"失效排除");assertTrue(query(restored.id,true).ids(f.db).isEmpty());SmartRule rule=SmartRule.fromJson(restored.ruleJson);assertNull(rule.error);assertEquals("unavailable",rule.conditions.get(0).field);assertEquals("0=1",rule.toSql().where);
        try(ActivityController<SmartAlbumActivity> h=Robolectric.buildActivity(SmartAlbumActivity.class,new Intent(f.c,SmartAlbumActivity.class).putExtra("albumId",restored.id)).setup()){SmartAlbumActivity a=h.get();assertNull(a.invalidOriginal);assertTrue(a.editor.cs.get(0).summary.getText().toString().contains("缺少标签"));assertEquals(2,a.editor.cs.get(0).root.getChildCount());}
    }
    @Test public void tagAndGroupReferencesUseNamesRatherThanReusingOldDatabaseIds()throws Exception{
        TagGroups catalog=new TagGroups(f.db);long oldGroup=catalog.create("作品");catalog.add(oldGroup,f.tag);f.db.createAlbum("指定标签",null,true,condition("tagId",""+f.tag).toJson());LibraryQuery groupQuery=new LibraryQuery();groupQuery.mode="tagGroup";groupQuery.id=oldGroup;f.db.createAlbum("按组",null,true,SmartSource.convert(groupQuery).toJson());File archive=backup();f.db.deleteTag(f.tag);long replacement=f.db.createTag("abc");assertNotEquals(f.tag,replacement);f.db.addTagToMedia(f.first,replacement,"MANUAL",1);catalog.delete(oldGroup);long unrelated=catalog.create("当前其他组");long baseline=revision();AlbumArchive.Preview p=AlbumArchive.inspect(f.c,Uri.fromFile(archive));AlbumArchive.Result restored=AlbumArchive.restore(f.c,p.path,null);Models.Album tag=named(restored.container,"指定标签"),group=named(restored.container,"按组");assertEquals(""+replacement,SmartRule.fromJson(tag.ruleJson).conditions.get(0).value);assertEquals(Collections.singletonList(f.first),query(tag.id,true).ids(f.db));assertEquals(Collections.singletonList(f.first),query(group.id,true).ids(f.db));assertEquals(0,catalog.get(unrelated).count);assertEquals(2,catalog.groups().size());assertEquals(baseline,revision());assertEquals(0,restored.disabled);
    }
    @Test public void cancelledBackupDoesNotTruncateDestinationAndCancelledInspectionIsReadOnly()throws Exception{
        File destination=file();byte[] old="previous backup".getBytes(StandardCharsets.UTF_8);java.nio.file.Files.write(destination.toPath(),old);AlbumArchive.Progress cancelled=new AlbumArchive.Progress(){public void check()throws Exception{throw new IOException("cancelled");}public void set(String message){}};try{AlbumArchive.export(f.c,Uri.fromFile(destination),cancelled);fail();}catch(IOException expected){}assertArrayEquals(old,java.nio.file.Files.readAllBytes(destination.toPath()));File valid=backup();int before=f.db.getAlbums().size();long baseline=revision();try{AlbumArchive.inspect(f.c,Uri.fromFile(valid),cancelled);fail();}catch(IOException expected){}assertEquals(before,f.db.getAlbums().size());assertEquals(baseline,revision());
    }
    @Test public void cancellationRollsBackWholeCollectionAndLeavesNoCompletionReceipt()throws Exception{
        AlbumArchive.Preview p=AlbumArchive.inspect(f.c,Uri.fromFile(backup()));int before=f.db.getAlbums().size();long baseline=revision();try{AlbumArchive.restore(f.c,p.path,new AlbumArchive.Progress(){int checks;public void check()throws Exception{if(++checks==4)throw new IOException("cancel test");}public void set(String message){}});fail();}catch(IOException expected){}assertEquals(before,f.db.getAlbums().size());assertNull(AlbumArchive.receipt(f.db.getReadableDatabase(),AlbumArchive.stageKey(f.c,p.path)));assertEquals(baseline,revision());AlbumArchive.Result result=AlbumArchive.restore(f.c,p.path,null);assertFalse(result.already);assertEquals(before+2,f.db.getAlbums().size());
    }
    @Test public void missingOrDuplicateHierarchyAndTruncatedFilesCannotModifyLibrary()throws Exception{
        int before=f.db.getAlbums().size();File archive=backup();JSONObject json=new JSONObject(new String(java.nio.file.Files.readAllBytes(archive.toPath()),StandardCharsets.UTF_8));json.getJSONArray("albums").getJSONObject(0).put("parent",99999);java.nio.file.Files.write(archive.toPath(),json.toString().getBytes(StandardCharsets.UTF_8));try{AlbumArchive.inspect(f.c,Uri.fromFile(archive));fail();}catch(Exception expected){}java.nio.file.Files.write(archive.toPath(),"{\"format\":\"AnimeShelfAlbums\"".getBytes(StandardCharsets.UTF_8));try{AlbumArchive.inspect(f.c,Uri.fromFile(archive));fail();}catch(Exception expected){}assertEquals(before,f.db.getAlbums().size());try{AlbumArchive.restore(f.c,archive.getPath(),null);fail();}catch(IOException expected){}assertEquals(before,f.db.getAlbums().size());
    }
    @Test public void archivePagePreviewsBeforeConfirmingAndRetainsItsTaskOnRecreation()throws Exception{
        File file=backup();int before=f.db.getAlbums().size();try(ActivityController<AlbumArchiveActivity> h=Robolectric.buildActivity(AlbumArchiveActivity.class).setup()){
            AlbumArchiveActivity a=h.get();assertEquals(View.GONE,a.restore.getVisibility());a.onActivityResult(2,-1,new Intent().setData(Uri.fromFile(file)));a.task.future.get(10,TimeUnit.SECONDS);ActivitySmokeTest.drain();assertNotNull(a.task.preview);assertEquals(before,f.db.getAlbums().size());a.confirmRestore();AlertDialog confirm=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();confirm.getButton(-2).performClick();assertEquals(before,f.db.getAlbums().size());AlbumArchiveActivity.ArchiveTask job=a.task;h.recreate();a=h.get();assertSame(job,a.task);assertTrue(a.restore.isEnabled());a.confirmRestore();org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();a.task.future.get(10,TimeUnit.SECONDS);ActivitySmokeTest.drain();assertFalse(a.task.busy);assertNotNull(a.task.result);assertEquals(before+2,f.db.getAlbums().size());assertEquals(View.GONE,a.restore.getVisibility());assertTrue(a.status.getText().toString().contains("已恢复"));
        }
    }
}
