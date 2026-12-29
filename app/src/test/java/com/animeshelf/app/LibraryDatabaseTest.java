package com.animeshelf.app;

import com.animeshelf.app.grid.MediaRecyclerView;
import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import android.net.Uri;
import com.animeshelf.app.rename.RenamePlan;
import com.animeshelf.app.rename.RenameSpec;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.json.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class LibraryDatabaseTest {
    Context context;AppDatabase db;File directory;
    @Before public void setup()throws Exception{
        context=RuntimeEnvironment.getApplication();
        java.lang.reflect.Field instance=AppDatabase.class.getDeclaredField("INSTANCE");instance.setAccessible(true);
        AppDatabase previous=(AppDatabase)instance.get(null);if(previous!=null)previous.close();instance.set(null,null);
        context.deleteDatabase("anime_shelf.db");db=AppDatabase.get(context);db.getWritableDatabase();
        directory=new File(context.getFilesDir(),"pictures-"+UUID.randomUUID());assertTrue(directory.mkdirs());
    }
    Models.MediaItem media(String name)throws Exception{
        File file=new File(directory,name);Files.write(file.toPath(),("bytes:"+name).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Models.MediaItem m=new Models.MediaItem();m.name=name;m.path=file.getAbsolutePath();m.uri=file.toURI().toASCIIString();m.relativePath="Test/";m.volume="primary";m.mime="image/png";m.size=file.length();m.width=100;m.height=200;m.dateAdded=1000;m.dateModified=1000;m.id=db.upsertMedia(m);return db.getMedia(m.id);
    }
    int scalar(String sql){try(Cursor q=db.getReadableDatabase().rawQuery(sql,null)){q.moveToFirst();return q.getInt(0);}}
    String state(long id){try(Cursor q=db.getReadableDatabase().rawQuery("SELECT status FROM sidecar_jobs WHERE media_id=?",new String[]{""+id})){return q.moveToFirst()?q.getString(0):"";}}
    @Test public void catalogAggregatesPreserveEmptyGroupsAndVisibilityRules()throws Exception{
        Models.MediaItem live=media("live.png"),offline=media("offline.png"),deleted=media("deleted.png");
        long tag=db.createTag("计数标签"),emptyTag=db.createTag("空标签");
        long parent=db.createAlbum("父相册",null,false,null),child=db.createAlbum("空子相册",parent,false,null);
        db.addToAlbum(parent,List.of(live.id,offline.id,deleted.id));
        for(long id:List.of(live.id,offline.id,deleted.id))db.addTagToMedia(id,tag,"MANUAL",1);
        db.getWritableDatabase().execSQL("UPDATE media SET offline=1,date_modified=2000 WHERE id=?",new Object[]{offline.id});
        db.softDelete(deleted.id);

        List<Models.Tag> tags=db.getTags();
        assertEquals(2,tags.stream().filter(t->t.id==tag).findFirst().orElseThrow().count);
        assertEquals(0,tags.stream().filter(t->t.id==emptyTag).findFirst().orElseThrow().count);
        List<Models.Album> albums=db.getAlbums();
        Models.Album listed=albums.stream().filter(a->a.id==parent).findFirst().orElseThrow();
        assertEquals(1,listed.childCount);
        assertEquals(1,listed.count);
        assertEquals(live.dateModified,listed.modified);
        assertEquals(0,albums.stream().filter(a->a.id==child).findFirst().orElseThrow().count);
    }

    @Test public void folderLookupRepairsLateMissingKeysUsingThePartialIndex()throws Exception{
        Models.MediaItem image=media("late-key.png");
        assertEquals(image.id,db.getMediaByFolder("Test",5).get(0).id);
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE media SET folder_key='',relative_path='Pictures/Legacy/' WHERE id=?",new Object[]{image.id});
        assertEquals(image.id,db.getMediaByFolder("Pictures/Legacy",5).get(0).id);
        sql.execSQL("UPDATE media SET folder_key=NULL,relative_path='Pictures/Imported/' WHERE id=?",new Object[]{image.id});
        assertEquals(image.id,db.getMediaByFolder("Pictures/Imported",5).get(0).id);
        int indexedBranches=0;
        try(Cursor rows=sql.rawQuery("EXPLAIN QUERY PLAN "+AppDatabase.missingFolderKeys("1",1),null)){
            while(rows.moveToNext())if(rows.getString(3).contains("media_missing_folder_key"))indexedBranches++;
        }
        assertEquals(2,indexedBranches);
    }

    @Test public void restoringIncompleteFolderKeysKeepsOfflineMediaInTheirOriginalDirectory()throws Exception{
        var image=media("legacy-folder.png");
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE media SET folder_key=NULL WHERE id=?",new Object[]{image.id});
        var zip=File.createTempFile("incomplete-folders-",".zip",directory);
        LibraryBackup.export(context,Uri.fromFile(zip));
        var stage=LibraryBackup.inspect(context,Uri.fromFile(zip));
        try{LibraryBackup.restore(context,stage);}
        finally{LibraryBackup.discardStage(context,stage);}
        assertEquals(1,scalar("SELECT COUNT(*) FROM media WHERE folder_key='Test' AND relative_path='Test/' AND offline=1"));
        assertEquals(0,FolderSelection.query("primary|Test",false).count(db));
        sql.execSQL("UPDATE media SET offline=0 WHERE id=?",new Object[]{image.id});
        assertEquals(List.of(image.id),FolderSelection.query("primary|Test",false).ids(db));
        assertTrue(FolderSelection.query("primary|未分类",false).ids(db).isEmpty());
    }

    @Test public void sidecarQueueAndExternalRemovals()throws Exception{
        Models.MediaItem m=media("one.png");db.addTagToMedia(m.id,"角色 A","MANUAL",1);db.setRating(m.id,5);db.setFavorite(m.id,true);
        assertEquals("PENDING",state(m.id));SidecarManager manager=new SidecarManager(context,db);assertTrue(manager.exportById(m.id));assertEquals("SAVED",state(m.id));
        File xmp=new File(directory,"one.xmp");byte[] raw=Files.readAllBytes(xmp.toPath());
        Files.write(xmp.toPath(),XmpCodec.write(raw,Collections.emptyList(),0,false));manager.importSidecar(m);
        assertEquals(0,db.getMedia(m.id).rating);assertFalse(db.getMedia(m.id).favorite);assertTrue(db.getTagsForMedia(m.id).isEmpty());
    }
    @Test public void conflictDoesNotOverwriteEitherSide()throws Exception{
        Models.MediaItem m=media("two.png");db.addTagToMedia(m.id,"旧标签","MANUAL",1);SidecarManager manager=new SidecarManager(context,db);assertTrue(manager.exportById(m.id));
        db.addTagToMedia(m.id,"本地新标签","MANUAL",1);File file=new File(directory,"two.xmp");byte[] external=XmpCodec.write(Files.readAllBytes(file.toPath()),Collections.singleton("外部标签"),3,true);Files.write(file.toPath(),external);
        assertFalse(manager.exportById(m.id));assertEquals("CONFLICT",state(m.id));assertArrayEquals(external,Files.readAllBytes(file.toPath()));assertEquals(2,db.getTagsForMedia(m.id).size());
    }
    @Test public void acceptingDeletedSidecarClearsPendingAndDoesNotRecreateFile()throws Exception{
        Models.MediaItem m=media("removed.jpg");
        SidecarManager manager=new SidecarManager(context,db);
        db.addTagToMedia(m.id,"旧标注","MANUAL",1);
        db.setRating(m.id,5);
        db.setFavorite(m.id,true);
        assertTrue(manager.exportById(m.id));
        File sidecar=new File(directory,"removed.xmp");
        assertEquals(sidecar.getAbsolutePath(),MediaDetails.sidecarPath(context,db,m));
        assertTrue(sidecar.delete());
        db.setRating(m.id,3);
        manager=new SidecarManager(context,db);
        assertFalse(manager.exportById(m.id));
        assertEquals("CONFLICT",state(m.id));
        assertFalse(MetadataSave.rows(context,0,10).isEmpty());

        assertFalse(manager.acceptExternal(m.id,null));
        assertEquals("SAVED",state(m.id));
        assertTrue(MetadataSave.rows(context,0,10).isEmpty());
        assertEquals("无",MediaDetails.sidecarPath(context,db,m));
        assertEquals(SidecarManager.ScanImport.NO_FILE,manager.importForScan(m));
        XmpCodec.Data embedded=new XmpCodec.Data();
        embedded.tagsPresent=true;
        embedded.tags.add("嵌入标签");
        embedded.rating=5;
        EmbeddedMetadata.apply(context,m,embedded);
        assertTrue(db.getTagsForMedia(m.id).isEmpty());
        assertEquals(0,db.getMedia(m.id).rating);
        assertFalse(db.getMedia(m.id).favorite);
        assertEquals(1000,db.getMedia(m.id).dateModified);
        assertFalse(sidecar.exists());

        db.setRating(m.id,2);
        assertEquals("PENDING",state(m.id));
        assertTrue(manager.exportById(m.id));
        assertEquals(Integer.valueOf(2),XmpCodec.read(Files.readAllBytes(sidecar.toPath())).rating);
    }
    @Test public void conflictChoiceRechecksSidecarAndUsesLegacyPath()throws Exception{
        Models.MediaItem m=media("returned.jpg");
        SidecarManager manager=new SidecarManager(context,db);
        db.setRating(m.id,5);
        assertNull(manager.findSidecar(m));
        File legacy=new File(directory,"returned.jpg.xmp");
        byte[] raw=XmpCodec.write(null,Collections.singleton("外部标签"),2,true);
        Files.write(legacy.toPath(),raw);
        assertThrows(SidecarManager.Conflict.class,()->manager.acceptExternal(m.id,null));
        assertEquals(5,db.getMedia(m.id).rating);
        assertEquals("PENDING",state(m.id));
        assertEquals(legacy.getAbsolutePath(),MediaDetails.sidecarPath(context,db,m));
        assertTrue(manager.acceptExternal(m.id,StorageAccess.hash(raw)));
        assertEquals("SAVED",state(m.id));
        assertEquals(2,db.getMedia(m.id).rating);
        assertArrayEquals(raw,Files.readAllBytes(legacy.toPath()));
    }
    @Test public void damagedXmpIsPreservedAndSameStemSharesMetadata()throws Exception{
        Models.MediaItem m=media("same.png");media("same.jpg");db.addTagToMedia(m.id,"标签","MANUAL",1);
        assertTrue(new SidecarManager(context,db).exportById(m.id));assertEquals("SAVED",state(m.id));assertTrue(new File(directory,"same.xmp").exists());
        Models.MediaItem other=media("broken.png");File sidecar=new File(directory,"broken.xmp");Files.write(sidecar.toPath(),"<broken>".getBytes());db.setRating(other.id,4);
        assertFalse(new SidecarManager(context,db).exportById(other.id,true));assertEquals("<broken>",new String(Files.readAllBytes(sidecar.toPath())));
    }
    @Test public void legacySidecarCanBeReadThenExplicitlyConverted()throws Exception{
        Models.MediaItem m=media("legacy.png");Files.write(new File(directory,"legacy.png.xmp").toPath(),XmpCodec.write(null,Collections.singleton("来源"),4,true));
        SidecarManager manager=new SidecarManager(context,db);assertTrue(manager.importSidecar(m,false));assertEquals(4,db.getMedia(m.id).rating);
        manager.convertLegacy(m);assertTrue(new File(directory,"legacy.xmp").isFile());assertFalse(new File(directory,"legacy.png.xmp").exists());
    }
    @Test public void legacyConversionPreservesUnsavedManualChanges()throws Exception{
        Models.MediaItem m=media("legacyEdited.png");Files.write(new File(directory,"legacyEdited.png.xmp").toPath(),XmpCodec.write(null,Collections.singleton("旧标签"),1,false));
        SidecarManager manager=new SidecarManager(context,db);manager.importSidecar(m,false);db.addTagToMedia(m.id,"新增人工标签","MANUAL",1);db.setRating(m.id,5);
        manager.convertLegacy(db.getMedia(m.id));assertEquals(5,db.getMedia(m.id).rating);assertEquals(2,db.getTagsForMedia(m.id).size());
        boolean exported=manager.exportById(m.id);String details="";try(Cursor q=db.getReadableDatabase().rawQuery("SELECT status,error,baseline_hash FROM sidecar_jobs WHERE media_id=?",new String[]{""+m.id})){if(q.moveToFirst())details=q.getString(0)+":"+q.getString(1)+":"+q.getString(2);}
        assertTrue(details,exported);assertEquals(Integer.valueOf(5),XmpCodec.read(Files.readAllBytes(new File(directory,"legacyEdited.xmp").toPath())).rating);
    }
    @Test public void ambiguousStemCanBeResolvedByRenameWithoutTouchingSharedXmp()throws Exception{
        Models.MediaItem png=media("shared.png");media("shared.jpg");db.addTagToMedia(png.id,"PNG独有","MANUAL",1);db.setRating(png.id,4);
        byte[] shared=XmpCodec.write(null,Collections.singleton("归属未定"),1,false);File sidecar=new File(directory,"shared.xmp");Files.write(sidecar.toPath(),shared);
        new FileOperations(context).transfer(png,new StorageAccess.Ref(null,directory),"resolved.png",true,false,null);
        assertArrayEquals(shared,Files.readAllBytes(sidecar.toPath()));assertTrue(new File(directory,"shared.jpg").exists());assertFalse(new File(directory,"shared.png").exists());
        assertArrayEquals(shared,Files.readAllBytes(new File(directory,"resolved.xmp").toPath()));assertFalse(new SidecarManager(context,db).exportById(png.id));assertTrue(new SidecarManager(context,db).exportById(png.id,true));assertArrayEquals(shared,Files.readAllBytes(sidecar.toPath()));
        XmpCodec.Data resolved=XmpCodec.read(Files.readAllBytes(new File(directory,"resolved.xmp").toPath()));assertTrue(resolved.tags.contains("PNG独有"));assertFalse(resolved.tags.contains("归属未定"));assertEquals(Integer.valueOf(4),resolved.rating);
    }
    @Test public void recoveryRetainsSourceChangedAfterCopy()throws Exception{
        File source=new File(directory,"source.png"),target=new File(directory,"target.png"),xmp=new File(directory,"target.xmp");
        Files.write(source.toPath(),new byte[]{1});Files.write(target.toPath(),new byte[]{1});Files.write(xmp.toPath(),XmpCodec.write(null,Collections.emptyList(),0,false));
        JSONObject data=new JSONObject().put("sourceImage",new StorageAccess.Ref(null,source).token()).put("sourceXmp",JSONObject.NULL)
            .put("destImage",new StorageAccess.Ref(null,target).token()).put("destXmp",new StorageAccess.Ref(null,xmp).token())
            .put("imageHash",StorageAccess.hash(Files.readAllBytes(target.toPath()))).put("xmpHash",StorageAccess.hash(Files.readAllBytes(xmp.toPath())));
        FileOperations ops=new FileOperations(context);long job=ops.journal(0,"MOVE",new StorageAccess.Ref(null,directory),new StorageAccess.Ref(null,directory),data);ops.state(job,"COMMITTED");Files.write(source.toPath(),new byte[]{2});
        try{ops.recover(new TaskUi.Progress(null,null));fail("must retain changed source");}catch(IOException expected){assertTrue(expected.getMessage().contains("发生变化"));}
        assertArrayEquals(new byte[]{2},Files.readAllBytes(source.toPath()));assertArrayEquals(new byte[]{1},Files.readAllBytes(target.toPath()));
    }
    @Test public void fileSharingOnlyExposesIndexedReadOnlyMedia()throws Exception{
        Models.MediaItem m=media("share.png");ShareProvider provider=new ShareProvider();android.content.pm.ProviderInfo info=new android.content.pm.ProviderInfo();info.authority=BuildConfig.APPLICATION_ID+".share";info.grantUriPermissions=true;provider.attachInfo(context,info);
        Uri uri=ShareProvider.shareUri(context,m);assertEquals("content",uri.getScheme());
        try(android.os.ParcelFileDescriptor fd=provider.openFile(uri,"r")){assertTrue(fd.getFileDescriptor().valid());}
        try{provider.openFile(uri,"rw");fail("write must be rejected");}catch(FileNotFoundException expected){}
        try{provider.openFile(Uri.parse("content://com.animeshelf.app.share/../../private"),"r");fail("paths must be rejected");}catch(FileNotFoundException expected){}
        try(Cursor cursor=provider.query(uri,null,null,null,null)){assertTrue(cursor.moveToFirst());assertEquals(m.name,cursor.getString(0));}
        FileJobs.invalidateLibrary(context);
        assertNull(provider.query(uri,null,null,null,null));
        assertNull(provider.getType(uri));
        try{provider.openFile(uri,"r");fail("stale library share must expire");}catch(FileNotFoundException expected){}
        Uri refreshed=ShareProvider.shareUri(context,m);
        assertNotEquals(uri,refreshed);
        try(android.os.ParcelFileDescriptor fd=provider.openFile(refreshed,"r")){assertTrue(fd.getFileDescriptor().valid());}
    }
    @Test public void nestedOrAndNotMatchesExpectedMedia()throws Exception{
        Models.MediaItem a=media("a.png"),b=media("b.png"),c=media("c.png");db.setRating(a.id,5);db.setFavorite(b.id,true);db.setRating(c.id,5);
        db.addTagToMedia(a.id,"A","MANUAL",1);db.addTagToMedia(b.id,"B","MANUAL",1);db.addTagToMedia(c.id,"C","MANUAL",1);
        SmartRule rule=new SmartRule();SmartRule.Group characters=new SmartRule.Group();characters.match="any";characters.conditions.add(new SmartRule.Condition("tag","has","A"));characters.conditions.add(new SmartRule.Condition("tag","has","B"));rule.groups.add(characters);
        SmartRule.Group quality=new SmartRule.Group();quality.match="any";quality.conditions.add(new SmartRule.Condition("rating","gte","4"));quality.conditions.add(new SmartRule.Condition("favorite","eq","1"));rule.groups.add(quality);
        SmartRule.Group draft=new SmartRule.Group();draft.not=true;draft.conditions.add(new SmartRule.Condition("tag","has","草稿"));rule.groups.add(draft);
        LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=rule.toJson();assertEquals(new HashSet<>(Arrays.asList(a.id,b.id)),new HashSet<>(q.ids(db)));
        db.addTagToMedia(a.id,"草稿","MANUAL",1);assertEquals(Collections.singletonList(b.id),q.ids(db));
    }
    @Test public void invalidRulesFailClosedAndLegacyRulesMigrate()throws Exception{
        Models.MediaItem m=media("rule.png");db.setFavorite(m.id,true);
        for(String json:new String[]{"{bad","{\"match\":\"all\",\"groups\":[{\"match\":\"any\"}]}","{\"conditions\":[{\"field\":\"rating\",\"op\":\"contains\",\"value\":\"5\"}]}"}){
            SmartRule r=SmartRule.fromJson(json);assertNotNull(r.error);assertEquals(0,db.countSmartPublic(r));
        }
        SmartRule legacy=SmartRule.fromJson("{\"favorite\":true}");legacy.validate();assertEquals(1,db.countSmartPublic(legacy));assertEquals(2,new JSONObject(legacy.toJson()).getInt("version"));
        SmartRule injection=new SmartRule();injection.conditions.add(new SmartRule.Condition("tag","has","' OR 1=1 --"));assertEquals(0,db.countSmartPublic(injection));
    }
    @Test public void pagesAreCompleteBeyondFiveThousandAndSearchEscapesWildcards()throws Exception{
        SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
        try{for(int i=0;i<5105;i++){Models.MediaItem m=new Models.MediaItem();m.uri="content://test/"+i;m.name="图"+i+".png";m.relativePath="Bulk/";m.dateAdded=1000;db.upsertMedia(m);}sql.setTransactionSuccessful();}finally{sql.endTransaction();}
        LibraryQuery q=new LibraryQuery();assertEquals(5105,q.count(db));Set<Long> ids=new HashSet<>();for(int offset=0;offset<5105;offset+=240)for(Models.MediaItem m:q.page(db,offset,240))assertTrue(ids.add(m.id));assertEquals(5105,ids.size());
        media("100%_literal.png");q.text="%_";assertEquals(1,q.count(db));
    }
    @Test public void backupRestorePreservesOrganization()throws Exception{
        Models.MediaItem m=media("backup.png");db.addTagToMedia(m.id,"备份标签","MANUAL",1);long album=db.createAlbum("父相册",null,false,null);db.addToAlbum(album,Collections.singletonList(m.id));
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();LibraryBackup.write(db.getReadableDatabase(),bytes);File backup=new File(directory,"backup.zip");Files.write(backup.toPath(),bytes.toByteArray());
        JSONObject inspected=LibraryBackup.inspect(context,Uri.fromFile(backup));db.renameAlbum(album,"已改名");db.getWritableDatabase().execSQL("INSERT INTO library_settings(key,value) VALUES('album_restore/test','old receipt')");LibraryBackup.restore(context,inspected);assertEquals(0,db.getReadableDatabase().compileStatement("SELECT COUNT(*) FROM library_settings WHERE key LIKE 'album_restore/%'").simpleQueryForLong());
        assertEquals("父相册",db.getAlbum(album).name);assertEquals("备份标签",db.getTagsForMedia(m.id).get(0).name);assertTrue(db.getMedia(m.id).offline);
    }
    @Test public void recoverableWriteRestoresAnInterruptedReplacement()throws Exception{
        StorageAccess access=new StorageAccess(context);File target=new File(directory,"interrupted.xmp");byte[] old=XmpCodec.write(null,Collections.singleton("旧数据"),3,false);Files.write(target.toPath(),old);
        byte[] planned=XmpCodec.write(null,Collections.singleton("已修改"),4,true);
        SidecarWriteJournal.prepare(new File(access.journalDir(),"test.json"),new StorageAccess.Ref(null,target),old,planned);
        Files.write(target.toPath(),Arrays.copyOf(planned,72));
        int unresolved=access.recover();assertEquals(access.recoveryError,0,unresolved);assertArrayEquals(old,Files.readAllBytes(target.toPath()));
    }
    @Test public void rootFoldersRemainDistinctAndVolumesAreScoped()throws Exception{
        Models.MediaItem a=media("scope1.png");a.relativePath="Pictures/Anime/";db.upsertMedia(a);
        Models.MediaItem b=media("scope2.png");b.relativePath="DCIM/Anime/";db.upsertMedia(b);
        assertNotEquals(LibrarySchema.key("primary",a.relativePath,"same.png"),LibrarySchema.key("primary",b.relativePath,"same.png"));
        LibraryQuery q=new LibraryQuery();q.mode="folder";q.folder="primary|Pictures/Anime";assertEquals(Collections.singletonList(a.id),q.ids(db));
        assertEquals(1,db.getFolderTree().size());assertEquals(2,db.getFolderTree().get(0).children.size());
    }
    // Uri.fromFile on Windows hosts treats the drive letter as a URI authority
    // on API 29. Represent the fixture with the same absolute path as on Android.
    private void localFixtureUri(long id,File file){
        if(File.separatorChar=='\\')db.getWritableDatabase().execSQL("UPDATE media SET uri=? WHERE id=?",
                new Object[]{file.toURI().toASCIIString(),id});
    }
    @Test public void pairCopyRenameTrashAndRestorePreserveBytes()throws Exception{
        Models.MediaItem source=media("pair.png");db.addTagToMedia(source.id,"成对数据","MANUAL",1);db.setRating(source.id,4);assertTrue(new SidecarManager(context,db).exportById(source.id));
        File target=new File(directory,"dest");assertTrue(target.mkdir());FileOperations ops=new FileOperations(context);
        assertEquals(1,PictureBookmarks.apply(db,PictureBookmarks.scope(context),List.of(source.id),null,true).changed());
        Models.MediaItem copy=ops.transfer(source,new StorageAccess.Ref(null,target),"copy.png",false,false,null);
        assertEquals(List.of(source.id),PictureBookmarks.query().ids(db));
        localFixtureUri(copy.id,new File(target,"copy.png"));
        assertEquals(1,PictureBookmarks.apply(db,PictureBookmarks.scope(context),List.of(copy.id),null,true).changed());
        assertArrayEquals(Files.readAllBytes(new File(directory,"pair.png").toPath()),Files.readAllBytes(new File(target,"copy.png").toPath()));
        assertTrue(new File(target,"copy.xmp").isFile());assertEquals(4,db.getMedia(copy.id).rating);
        assertEquals("成对数据",db.getTagsForMedia(copy.id).get(0).name);
        Models.MediaItem renamed=ops.transfer(db.getMedia(copy.id),new StorageAccess.Ref(null,target),"renamed.png",true,false,null);
        assertFalse(new File(target,"copy.png").exists());assertFalse(new File(target,"copy.xmp").exists());
        byte[] expected=Files.readAllBytes(new File(target,"renamed.png").toPath());
        localFixtureUri(renamed.id,new File(target,"renamed.png"));
        assertTrue(PictureBookmarks.contains(db,renamed.id));
        ops.trash(db.getMedia(renamed.id),null);assertFalse(new File(target,"renamed.png").exists());
        assertFalse(PictureBookmarks.contains(db,renamed.id));
        ops.restore(db.getMedia(renamed.id),null);assertArrayEquals(expected,Files.readAllBytes(new File(target,"renamed.png").toPath()));
        assertTrue(new File(target,"renamed.xmp").isFile());
        localFixtureUri(renamed.id,new File(target,"renamed.png"));
        assertEquals(List.of(renamed.id,source.id),PictureBookmarks.query().ids(db));
    }
    @Test public void renamingTagKeepsSmartRulesAndPreviousSearchNameWorking()throws Exception{
        Models.MediaItem m=media("merge.png");long from=db.createTag("旧角色"),to=db.createTag("新角色");db.addTagToMedia(m.id,from,"MANUAL",1);
        SmartRule rule=new SmartRule();rule.conditions.add(new SmartRule.Condition("tagId","eq",""+from));long album=db.createAlbum("按角色",null,true,rule.toJson());
        assertTrue(db.renameTag(from,"角色新名称"));assertEquals(1,db.getAlbum(album).count);assertEquals(from,new LibraryOps(context).resolveTag("旧角色"));
        LibraryQuery q=new LibraryQuery();q.text="旧角色";assertEquals(1,q.count(db));
    }
    @Test public void albumBatchAddKeepsExistingMembership()throws Exception{
        Models.MediaItem a=media("albumA.png"),b=media("albumB.png");long album=db.createAlbum("相册",null,false,null);
        db.addToAlbum(album,Collections.singletonList(a.id));LibraryOps ops=new LibraryOps(context);ops.addAlbum(album,Arrays.asList(a.id,b.id),null);
        assertEquals(2,db.getAlbum(album).count);db.removeFromAlbum(album,Collections.singletonList(b.id));assertEquals(1,db.getAlbum(album).count);
        assertEquals(a.id,db.getMediaByAlbum(album,10).get(0).id);
    }
    @Test public void embeddedXmpImportsAndNeverOverridesSidecarOrUnsavedEdits()throws Exception{
        Models.MediaItem m=media("embedded.jpg");m.mime="image/jpeg";
        try(InputStream in=getClass().getResourceAsStream("/embedded.jpg")){Files.copy(in,new File(m.path).toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);}
        m.size=new File(m.path).length();db.upsertMedia(m);new MediaScanner(context,db).readExif(m);
        String diagnostic="";try(Cursor error=db.getReadableDatabase().rawQuery("SELECT metadata_error FROM media WHERE id=?",new String[]{""+m.id})){if(error.moveToFirst())diagnostic=error.getString(0);}
        assertEquals(diagnostic,4,db.getMedia(m.id).rating);assertTrue(db.getMedia(m.id).favorite);assertEquals("内嵌角色",db.getTagsForMedia(m.id).get(0).name);
        db.addTagToMedia(m.id,"人工保留","MANUAL",1);db.getWritableDatabase().execSQL("UPDATE media SET metadata_done=0 WHERE id=?",new Object[]{m.id});
        new MediaScanner(context,db).readExif(m);assertEquals(2,db.getTagsForMedia(m.id).size());
        byte[] sidecar=XmpCodec.write(null,Collections.singleton("外部优先"),1,false);Files.write(new File(directory,"embedded.xmp").toPath(),sidecar);
        new SidecarManager(context,db).importSidecar(m,true);db.getWritableDatabase().execSQL("UPDATE media SET metadata_done=0 WHERE id=?",new Object[]{m.id});
        new MediaScanner(context,db).readExif(m);assertEquals(1,db.getMedia(m.id).rating);assertEquals("外部优先",db.getTagsForMedia(m.id).get(0).name);
    }
    @Test public void versionFourMigrationPreservesTagsAlbumsAndFullFolderPaths()throws Exception{
        Models.MediaItem m=media("migration.png");m.relativePath="Pictures/Anime/";db.upsertMedia(m);db.addTagToMedia(m.id,"原标签","MANUAL",1);db.setRating(m.id,4);
        long album=db.createAlbum("原相册",null,false,null);db.addToAlbum(album,Collections.singletonList(m.id));
        File database=context.getDatabasePath("anime_shelf.db");db.close();SQLiteDatabase old=SQLiteDatabase.openDatabase(database.getAbsolutePath(),null,SQLiteDatabase.OPEN_READWRITE);old.setForeignKeyConstraintsEnabled(false);
        List<String> triggers=new ArrayList<>();try(Cursor q=old.rawQuery("SELECT name FROM sqlite_master WHERE type='trigger'",null)){while(q.moveToNext())triggers.add(q.getString(0));}
        for(String name:triggers)old.execSQL("DROP TRIGGER "+name);
        String columns="id,uri,path,folder_key,name,relative_path,mime,size,date_added,date_modified,width,height,is_video,favorite,rating,deleted,analyzed,created_at";
        old.execSQL("CREATE TABLE baseline_media AS SELECT "+columns+" FROM media");old.execSQL("DROP TABLE media");
        old.execSQL("CREATE TABLE media(id INTEGER PRIMARY KEY AUTOINCREMENT,uri TEXT NOT NULL UNIQUE,path TEXT,folder_key TEXT,name TEXT NOT NULL,relative_path TEXT,mime TEXT,size INTEGER DEFAULT 0,date_added INTEGER DEFAULT 0,date_modified INTEGER DEFAULT 0,width INTEGER DEFAULT 0,height INTEGER DEFAULT 0,is_video INTEGER DEFAULT 0,favorite INTEGER DEFAULT 0,rating INTEGER DEFAULT 0,deleted INTEGER DEFAULT 0,analyzed INTEGER DEFAULT 0,created_at INTEGER DEFAULT 0)");
        old.execSQL("INSERT INTO media SELECT * FROM baseline_media");old.execSQL("DROP TABLE baseline_media");old.execSQL("UPDATE media SET folder_key='Anime'");
        for(String table:new String[]{"library_settings","sidecar_jobs","tag_aliases","tag_groups","tag_group_items","templates","import_profiles","label_rules","folder_rules","bookmarks","edit_history","file_journal","scan_state","import_staging"})old.execSQL("DROP TABLE IF EXISTS "+table);
        old.setVersion(4);old.close();java.lang.reflect.Field singleton=AppDatabase.class.getDeclaredField("INSTANCE");singleton.setAccessible(true);singleton.set(null,null);
        db=AppDatabase.get(context);assertEquals(AppDatabase.DB_VERSION,db.getReadableDatabase().getVersion());assertEquals("原标签",db.getTagsForMedia(m.id).get(0).name);assertEquals(4,db.getMedia(m.id).rating);assertEquals(1,db.getAlbum(album).count);
        LibraryQuery q=new LibraryQuery();q.mode="folder";q.folder="primary|Pictures/Anime";assertEquals(Collections.singletonList(m.id),q.ids(db));
        File[] backups=new File(context.getFilesDir(),"migration-backups").listFiles((dir,name)->name.startsWith("schema-4-"));assertNotNull(backups);assertTrue(backups.length>0);
    }
    @Test public void catalogCoversCountsAndSortDirectionsMatchVisibleMedia()throws Exception{
        Models.MediaItem a=media("coverA.png"),b=media("coverB.png"),c=media("unlabelled.png");long many=db.createTag("多图"),one=db.createTag("单图");db.addTagToMedia(a.id,many,"MANUAL",1);db.addTagToMedia(b.id,many,"MANUAL",1);db.addTagToMedia(a.id,one,"MANUAL",1);
        TagCatalog.cover(db,many,b.id);List<Models.Tag> catalog=TagCatalog.load(db,TagGroups.ALL,"","count",false,true);assertEquals(many,catalog.get(0).id);assertEquals(2,catalog.get(0).count);assertEquals(b.uri,catalog.get(0).coverUri);assertEquals(0,catalog.get(2).id);assertEquals(1,catalog.get(2).count);
        try{TagCatalog.cover(db,one,c.id);fail("not a tagged image");}catch(IllegalArgumentException expected){}
        assertEquals(one,TagCatalog.load(db,TagGroups.ALL,"","count",true,false).get(0).id);
    }
    @Test public void mediaSortDirectionAndDateFallbackSurviveQueryRoundtrip()throws Exception{
        Models.MediaItem a=media("image2.png"),b=media("image10.png");a.dateTaken=0;a.dateModified=2000;b.dateTaken=1000;b.dateModified=3000;db.upsertMedia(a);db.upsertMedia(b);
        LibraryQuery q=new LibraryQuery();q.sort="name";q.ascending=false;assertEquals(Arrays.asList(b.id,a.id),q.ids(db));q.ascending=true;assertEquals(Arrays.asList(a.id,b.id),LibraryQuery.parse(q.json()).ids(db));
        q.sort="takenModified";q.ascending=false;assertEquals(Arrays.asList(a.id,b.id),q.ids(db));q.ascending=true;assertEquals(Arrays.asList(b.id,a.id),q.ids(db));
    }
    @Test public void renamePreviewChecksTheWholeBatchBeforeTouchingAnySource()throws Exception{
        Models.MediaItem a=media("renameA.png"),b=media("renameB.png");File collision=new File(directory,"rename_0002.png");Files.write(collision.toPath(),new byte[]{7});
        RenameSpec spec=new RenameSpec();spec.pattern="rename_{n}";try{RenamePlan.preview(context,Arrays.asList(a.id,b.id),spec);fail("collision");}catch(IOException expected){}
        assertTrue(new File(directory,"renameA.png").isFile());assertFalse(new File(directory,"rename_0001.png").exists());assertEquals("renameA.png",db.getMedia(a.id).name);
        Files.delete(collision.toPath());RenamePlan plan=RenamePlan.preview(context,Arrays.asList(a.id,b.id),spec);assertEquals("rename_0001.png",plan.entries.get(0).after);assertEquals("rename_0002.png",plan.entries.get(1).after);
    }
    @Test public void batchTagSummaryShowsMixedMembershipAndStagingDoesNotCreateNewTags()throws Exception{
        Models.MediaItem a=media("mixedA.png"),b=media("mixedB.png");long mixed=db.createTag("初音"),common=db.createTag("作品");db.addTagToMedia(a.id,mixed,"MANUAL",1);db.addTagToMedia(a.id,common,"MANUAL",1);db.addTagToMedia(b.id,common,"MANUAL",1);SearchNameFixture.put(context,mixed,"Miku");
        Map<Long,Integer> counts=BatchTagEditor.counts(db,Arrays.asList(a.id,b.id));assertEquals(Integer.valueOf(1),counts.get(mixed));assertEquals(Integer.valueOf(2),counts.get(common));
        Set<String> staged=BatchTagEditor.parse(db,"Miku\n初音\n新作品");assertEquals(new LinkedHashSet<>(Arrays.asList("初音","新作品")),staged);assertEquals(2,db.getTags().size());assertEquals(2,db.getTagsForMedia(a.id).size());
    }
    @Test public void batchRenameSequenceFollowsVisibleOrderInsteadOfTapOrder()throws Exception{
        Models.MediaItem a=media("orderA.png"),b=media("orderB.png"),c=media("orderC.png");MediaAdapter adapter=new MediaAdapter(context);adapter.setItems(Arrays.asList(b,a,c));adapter.setSelectionMode(true);adapter.toggle(c.id);adapter.toggle(b.id);
        assertEquals(Arrays.asList(b.id,c.id),adapter.getSelectedList());
    }
    @Test public void sidebarCountsAndFlatFoldersMatchDestinationQueries()throws Exception{
        Models.MediaItem parent=media("parent.png"),child=media("child.png"),video=media("movie.mp4"),excluded=media("excluded.png"),trash=media("trash.png");
        child.relativePath="Test/Child/";db.upsertMedia(child);video.relativePath="Other/";video.video=true;db.upsertMedia(video);
        db.getWritableDatabase().execSQL("UPDATE media SET excluded=1 WHERE id=?",new Object[]{excluded.id});db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{trash.id});
        db.addTagToMedia(parent.id,"人工标签","MANUAL",1);db.setFavorite(parent.id,true);db.setRating(child.id,4);
        Map<Integer,Integer> counts=NavigationMenu.counts(db);assertEquals(Integer.valueOf(3),counts.get(NavigationMenu.ALL));assertEquals(Integer.valueOf(1),counts.get(NavigationMenu.VIDEOS));assertEquals(Integer.valueOf(1),counts.get(NavigationMenu.FAVORITES));assertEquals(Integer.valueOf(2),counts.get(NavigationMenu.UNTAGGED));assertEquals(Integer.valueOf(1),counts.get(NavigationMenu.RATINGS));assertEquals(Integer.valueOf(1),counts.get(NavigationMenu.TRASH));
        List<Models.FolderNode> roots=db.getFolderTree(),flat=FolderBrowser.flat(roots);assertEquals(Integer.valueOf(flat.size()),counts.get(NavigationMenu.FOLDERS));assertEquals(3,flat.size());
        for(Models.FolderNode folder:flat){LibraryQuery q=new LibraryQuery();q.mode="folder";q.folder=folder.path;assertEquals(folder.directCount,q.count(db));}
        assertEquals(3,roots.get(0).totalCount);assertEquals(0,roots.get(0).directCount);
    }
    @Test public void newCollectionViewsSurviveBackupRestore()throws Exception{
        media("layout-backup.png");context.getSharedPreferences("display",0).edit().putInt("folderView",1).putInt("albumView",2).commit();
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();LibraryBackup.write(db.getReadableDatabase(),bytes,context);File archive=new File(directory,"layout-backup.zip");Files.write(archive.toPath(),bytes.toByteArray());JSONObject inspected=LibraryBackup.inspect(context,Uri.fromFile(archive));context.getSharedPreferences("display",0).edit().putInt("folderView",0).putInt("albumView",0).commit();LibraryBackup.restore(context,inspected);
        assertEquals(1,context.getSharedPreferences("display",0).getInt("folderView",0));assertEquals(2,context.getSharedPreferences("display",0).getInt("albumView",0));
    }
    @Test public void sectionTotalsIncludeUnloadedMediaAndRespectTheCurrentFilter()throws Exception{
        Models.MediaItem a=media("IMG_02.png"),b=media("img_10.png"),c=media("mmexport.png"),excluded=media("IMG_hidden.png");db.getWritableDatabase().execSQL("UPDATE media SET excluded=1 WHERE id=?",new Object[]{excluded.id});db.setRating(a.id,4);db.setRating(b.id,4);db.setRating(c.id,0);
        LibraryQuery q=new LibraryQuery();q.sort="name";assertEquals(Integer.valueOf(2),MediaSections.counts(db,q).get("i"));q.namePrefixChars=4;assertEquals(Integer.valueOf(2),MediaSections.counts(db,q).get("img_"));q.sort="rating";assertEquals(Integer.valueOf(2),MediaSections.counts(db,q).get("4"));assertEquals(Integer.valueOf(1),MediaSections.counts(db,q).get("0"));
        q.sort="modified";q.grouping="month";int sum=0;for(int count:MediaSections.counts(db,q).values())sum+=count;assertEquals(3,sum);q.grouping="none";assertTrue(MediaSections.counts(db,q).isEmpty());q.grouping="month";q.namePrefixChars=3;LibraryQuery restored=LibraryQuery.parse(q.json());assertEquals("month",restored.grouping);assertEquals(3,restored.namePrefixChars);
    }
    @Test public void eightCodePointGroupsCountAndSelectAcrossPagesAndFoldedStacks()throws Exception{
        // The eighth code point distinguishes the groups. A UTF-16 unit split would conflate them.
        String stem="图集🌙1234";
        List<Long> ids=new ArrayList<>();
        SQLiteDatabase sql=db.getWritableDatabase();
        sql.beginTransaction();
        try{
            for(int i=0;i<250;i++){
                var item=new Models.MediaItem();
                item.uri="content://test/prefix/"+i;
                item.name=stem+(i<247?(i%2==0?"A":"a"):"B")+"_"+i+".png";
                item.volume="primary";
                item.relativePath="Test/";
                item.mime="image/png";
                item.dateModified=i+1;
                ids.add(db.upsertMedia(item));
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        new StackRepository(db).group(ids.subList(0,2),null);
        LibraryQuery q=new LibraryQuery();
        q.sort="name";
        q.namePrefixChars=8;
        q=LibraryQuery.parse(q.json());
        assertEquals(8,q.namePrefixChars);
        assertEquals(Map.of(stem+"a",247,stem+"b",3),MediaSections.counts(db,q));
        q.foldStacks=true;
        var counts=MediaSections.counts(db,q);
        assertEquals(Map.of(stem+"a",246,stem+"b",3),counts);
        var ordered=q.ids(db);
        var tail=q.page(db,240,240);
        var rows=MediaSections.rows(tail,3,q.grouping,q.sort,q.namePrefixChars,counts,TimeZone.getDefault());
        assertEquals(9,tail.size());
        var headers=rows.stream().filter(row->row.header).toArray(MediaSections.Row[]::new);
        assertEquals(2,headers.length);
        assertEquals(stem+"A",headers[0].label);
        assertEquals(246,headers[0].count);
        assertEquals(stem+"B",headers[1].label);
        assertEquals(3,headers[1].count);
        assertEquals(ids.subList(247,250),MediaSections.groupIds(db,q,headers[1].key));
        try(var host=Robolectric.buildActivity(android.app.Activity.class).setup()){
            var grid=new MediaRecyclerView(host.get());
            var data=new MediaAdapter(host.get());
            grid.setMediaAdapter(data);
            try(var pager=new PagedGrid(host.get(),grid,data,ignored->{})){
                for(int length:new int[]{7,8}){
                    q.namePrefixChars=length;
                    pager.load(q);
                    drain(pager);
                    assertEquals(240,data.getCount());
                    var header=grid.recyclerAdapter().getItem(0);
                    assertTrue(header.header);
                    assertEquals(length==7?stem:stem+"A",header.label);
                    assertEquals(length==7?249:246,header.count);
                    assertEquals(249,pager.totalItems());
                }
                pager.selectGroup(grid.recyclerAdapter().getItem(0).key,null);
                drain(pager);
                assertEquals(ordered.subList(0,246),data.getSelectedList());
                assertEquals(247,data.selected.expandedSize());
            }
        }
    }
    @Test public void pagedGroupsCountAllResultsAndSelectAllNeverIncludesAHeading()throws Exception{
        SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();try{for(int i=0;i<500;i++){Models.MediaItem item=new Models.MediaItem();item.uri="content://test/paged/"+i;item.name="image"+i+".png";item.relativePath="Test/";item.dateAdded=1700000000000L;db.upsertMedia(item);}sql.setTransactionSuccessful();}finally{sql.endTransaction();}
        try(org.robolectric.android.controller.ActivityController<android.app.Activity> activity=Robolectric.buildActivity(android.app.Activity.class).setup()){
            MediaRecyclerView grid=new MediaRecyclerView(activity.get());MediaAdapter adapter=new MediaAdapter(activity.get());grid.setMediaAdapter(adapter);final int[] count={0};PagedGrid pager=new PagedGrid(activity.get(),grid,adapter,n->count[0]=n);LibraryQuery query=new LibraryQuery();
            try{pager.load(query);pager.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();assertEquals(240,adapter.getCount());assertEquals(500,count[0]);assertEquals(500,grid.recyclerAdapter().getItem(0).count);assertEquals(241,grid.recyclerAdapter().getItemCount());pager.selectAll();pager.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();assertEquals(500,adapter.getSelected().size());assertEquals(query.ids(db),adapter.getSelectedList());}finally{pager.close();}
        }
    }
    static void drain(PagedGrid pager)throws Exception{pager.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();}
    @Test public void unsavedConflictCanBeTrashedWithoutOverwritingEitherVersion()throws Exception{
        Models.MediaItem item=media("conflicted-trash.png");db.addTagToMedia(item.id,"本地标签","MANUAL",1);db.setRating(item.id,4);SidecarManager sidecar=new SidecarManager(context,db);assertTrue(sidecar.exportById(item.id));File xmp=new File(directory,"conflicted-trash.xmp");byte[] external=XmpCodec.write(Files.readAllBytes(xmp.toPath()),Collections.singleton("外部标签"),2,false);Files.write(xmp.toPath(),external);assertFalse(sidecar.exportById(item.id));assertEquals("CONFLICT",state(item.id));byte[] original=Files.readAllBytes(new File(item.path).toPath());
        FileOperations ops=new FileOperations(context);ops.trash(item,null);Models.MediaItem trashed=db.getMedia(item.id);assertFalse(new File(item.path).exists());assertArrayEquals(original,Files.readAllBytes(new File(trashed.path).toPath()));assertArrayEquals(external,Files.readAllBytes(new File(trashed.path).getParentFile().toPath().resolve("conflicted-trash.xmp")));LibraryQuery pending=new LibraryQuery();pending.filter="pending";assertEquals(0,pending.count(db));
        ops.restore(trashed,null);assertArrayEquals(original,Files.readAllBytes(new File(item.path).toPath()));assertArrayEquals(external,Files.readAllBytes(xmp.toPath()));assertEquals("本地标签",db.getTagsForMedia(item.id).get(0).name);assertFalse(sidecar.exportById(item.id));assertEquals("CONFLICT",state(item.id));
    }
    @Test public void batchTagGroupsKeepOtherMembershipsAndRollBackInvalidSelections()throws Exception{
        long a=db.createTag("角色甲"),b=db.createTag("角色乙");TagGroups groups=new TagGroups(db);long role=groups.create("角色"),work=groups.create("作品"),other=groups.create("保留组");groups.add(other,a);
        assertEquals(4,groups.changeMemberships(Arrays.asList(a,b,a),Arrays.asList(role,work,role),true));assertEquals(0,groups.changeMemberships(Arrays.asList(a,b),Arrays.asList(role,work),true));assertEquals(new LinkedHashSet<>(Arrays.asList(other,role,work)),groups.forTag(a));
        assertEquals(2,groups.changeMemberships(Arrays.asList(a,b),Collections.singleton(role),false));assertTrue(groups.forTag(a).contains(other));assertTrue(groups.forTag(a).contains(work));assertFalse(groups.forTag(b).contains(role));
        try{groups.changeMemberships(Arrays.asList(a,b),Arrays.asList(role,999999L),true);fail("Missing groups must reject the whole operation");}catch(IllegalArgumentException expected){}assertFalse(groups.forTag(a).contains(role));
        try{groups.changeMemberships(Arrays.asList(a,999999L),Collections.singleton(work),false);fail("Missing tags must reject the whole operation");}catch(IllegalArgumentException expected){}assertTrue(groups.forTag(a).contains(work));
    }
    @Test public void batchDeletingTagsKeepsImagesAndQueuesTheirMetadata()throws Exception{
        Models.MediaItem m=media("tag-deletion.png");long a=db.createTag("删除甲"),b=db.createTag("删除乙"),keep=db.createTag("保留");for(long id:Arrays.asList(a,b,keep))db.addTagToMedia(m.id,id,"MANUAL",1);TagGroups groups=new TagGroups(db);long group=groups.create("组");groups.changeMemberships(Arrays.asList(a,b,keep),Collections.singleton(group),true);assertTrue(new SidecarManager(context,db).exportById(m.id));
        try{groups.deleteTags(Arrays.asList(a,999999L));fail("Invalid selection must not partially delete");}catch(IllegalArgumentException expected){}assertNotNull(db.getTag(a));assertEquals("SAVED",state(m.id));
        assertEquals(2,groups.deleteTags(Arrays.asList(a,b,a)));assertEquals(1,db.getTagsForMedia(m.id).size());assertEquals(keep,db.getTagsForMedia(m.id).get(0).id);assertEquals("PENDING",state(m.id));assertTrue(new File(m.path).isFile());assertEquals(1,groups.tags(group,"",0).size());
    }
    @Test public void trashGuardsDuplicateRequestsAndRecoverPreservesUnparseableSidecar()throws Exception{
        Models.MediaItem m=media("guard-trash.png");File xmp=new File(directory,"guard-trash.xmp");byte[] raw="<unparseable>".getBytes(java.nio.charset.StandardCharsets.UTF_8);Files.write(xmp.toPath(),raw);FileOperations ops=new FileOperations(context);ops.trash(m,null);Models.MediaItem trashed=db.getMedia(m.id);
        try{ops.trash(m,null);fail("Duplicate trash must not nest the archive");}catch(IOException expected){}assertEquals(trashed.path,db.getMedia(m.id).path);
        assertFalse("A stale queue batch cannot overwrite the archived XMP",new SidecarManager(context,db).exportById(m.id,true));assertArrayEquals(raw,Files.readAllBytes(new File(trashed.path).getParentFile().toPath().resolve("guard-trash.xmp")));
        db.getWritableDatabase().execSQL("UPDATE file_journal SET status='COMMITTED' WHERE media_id=?",new Object[]{m.id});assertEquals(1,ops.recover(new TaskUi.Progress(null,null)));ops.restore(db.getMedia(m.id),null);assertArrayEquals(raw,Files.readAllBytes(xmp.toPath()));
    }
    @Test public void folderGrantsRespectVolumeAndDirectoryBoundaries(){
        assertTrue(StorageAccess.containsDocument("primary:","primary:DCIM/tieba"));assertTrue(StorageAccess.containsDocument("primary:DCIM","primary:DCIM/tieba"));assertFalse(StorageAccess.containsDocument("primary:DCIM","primary:DCIM-old"));assertFalse(StorageAccess.containsDocument("primary:DCIM","1234:DCIM"));assertFalse(StorageAccess.containsDocument("primary:DCIM","primary:dcim"));
    }
    @Test public void damagedAndLegacySidecarsArePreservedDuringTrashAndRestore()throws Exception{
        FileOperations ops=new FileOperations(context);Models.MediaItem damaged=media("damaged-trash.png");db.setRating(damaged.id,4);byte[] broken="<broken-xmp>".getBytes(java.nio.charset.StandardCharsets.UTF_8);File bad=new File(directory,"damaged-trash.xmp");Files.write(bad.toPath(),broken);ops.trash(damaged,null);ops.restore(db.getMedia(damaged.id),null);assertArrayEquals(broken,Files.readAllBytes(bad.toPath()));assertEquals(4,db.getMedia(damaged.id).rating);
        Models.MediaItem legacy=media("legacy-trash.png");File legacyXmp=new File(directory,"legacy-trash.png.xmp");byte[] raw=XmpCodec.write(null,Collections.singleton("旧格式"),3,false);Files.write(legacyXmp.toPath(),raw);ops.trash(legacy,null);assertFalse(legacyXmp.exists());assertTrue(new File(db.getMedia(legacy.id).path).getParentFile().toPath().resolve(legacyXmp.getName()).toFile().exists());ops.restore(db.getMedia(legacy.id),null);assertArrayEquals(raw,Files.readAllBytes(legacyXmp.toPath()));assertFalse(new File(directory,"legacy-trash.xmp").exists());
    }
    @Test public void numericFilenamesStayInOnePrefixGroupWithNaturalOrderInsideIt()throws Exception{
        Models.MediaItem one=media("1.png"),two=media("2.png"),ten=media("10.png"),eleven=media("11.png"),a2=media("A2.png"),a10=media("a10.png");LibraryQuery q=new LibraryQuery();q.sort="name";q.ascending=true;
        assertEquals(Arrays.asList(one.id,ten.id,eleven.id,two.id,a2.id,a10.id),q.ids(db));List<Models.MediaItem> page=q.page(db,0,240);List<MediaSections.Row> rows=MediaSections.rows(page,3,q.grouping,q.sort,q.namePrefixChars,MediaSections.counts(db,q),TimeZone.getDefault());List<String> labels=new ArrayList<>();for(MediaSections.Row row:rows)if(row.header)labels.add(row.label);assertEquals(Arrays.asList("1","2","A"),labels);assertEquals(3,rows.get(0).count);
        q.ascending=false;assertEquals(Arrays.asList(a10.id,a2.id,two.id,eleven.id,ten.id,one.id),q.ids(db));q.grouping="none";q.ascending=true;assertEquals(Arrays.asList(one.id,two.id,ten.id,eleven.id,a2.id,a10.id),q.ids(db));
    }
    @Test public void returningFromARatingEditReordersTheGroupsAndKeepsValidSelections()throws Exception{
        Models.MediaItem a=media("a.png"),b=media("b.png"),c=media("c.png");db.setRating(a.id,5);db.setRating(b.id,4);
        try(org.robolectric.android.controller.ActivityController<android.app.Activity> activity=Robolectric.buildActivity(android.app.Activity.class).setup()){
            MediaRecyclerView grid=new MediaRecyclerView(activity.get());MediaAdapter adapter=new MediaAdapter(activity.get());grid.setMediaAdapter(adapter);PagedGrid pager=new PagedGrid(activity.get(),grid,adapter,n->{});LibraryQuery q=new LibraryQuery();q.sort="rating";
            try{pager.load(q);drain(pager);adapter.setSelectionMode(true);adapter.toggle(a.id);db.setRating(c.id,5);db.setRating(a.id,0);pager.refreshVisible(grid);drain(pager);
                assertEquals(Arrays.asList(c.id,b.id,a.id),q.ids(db));assertEquals(c.id,adapter.getItem(0).id);assertEquals(0,adapter.getItem(2).rating);assertTrue(adapter.isSelected(a.id));assertEquals("5 星",grid.recyclerAdapter().getItem(0).label);assertEquals(1,grid.recyclerAdapter().getItem(0).count);
                assertEquals(q.ids(db),SelectionStore.read(activity.get(),pager.selectionToken));
            }finally{pager.close();}
        }
    }
    @Test public void returningAfterAnEditIncludesNewFilterMatchesAndDropsOldOnes()throws Exception{
        Models.MediaItem a=media("old.png"),b=media("new.png");db.setRating(a.id,4);
        try(org.robolectric.android.controller.ActivityController<android.app.Activity> activity=Robolectric.buildActivity(android.app.Activity.class).setup()){
            MediaRecyclerView grid=new MediaRecyclerView(activity.get());MediaAdapter adapter=new MediaAdapter(activity.get());grid.setMediaAdapter(adapter);PagedGrid pager=new PagedGrid(activity.get(),grid,adapter,n->{});LibraryQuery q=new LibraryQuery();q.filter="rated";q.sort="rating";
            try{pager.load(q);drain(pager);assertEquals(1,pager.total);adapter.setSelectionMode(true);adapter.toggle(a.id);db.setRating(a.id,0);db.setRating(b.id,5);pager.refreshVisible(grid);drain(pager);assertEquals(1,pager.total);assertEquals(1,adapter.getCount());assertEquals(b.id,adapter.getItem(0).id);assertTrue(adapter.getSelected().isEmpty());pager.selectAll();drain(pager);assertEquals(Collections.singletonList(b.id),adapter.getSelectedList());db.setRating(b.id,0);pager.refreshVisible(grid);drain(pager);assertEquals(0,pager.total);assertEquals(0,adapter.getCount());db.setRating(a.id,3);pager.refreshVisible(grid);drain(pager);assertEquals(1,pager.total);assertEquals(a.id,adapter.getItem(0).id);}
            finally{pager.close();}
        }
    }
    @Test public void savingDuringANewEditDoesNotConflictWithOurOwnWrittenXmp()throws Exception{
        Models.MediaItem item=media("revision-save.png");db.setRating(item.id,1);SidecarManager manager=new SidecarManager(context,db);manager.afterWrite=()->db.setRating(item.id,5);assertFalse(manager.exportById(item.id));assertEquals("PENDING",state(item.id));File file=new File(directory,"revision-save.xmp");assertEquals(Integer.valueOf(1),XmpCodec.read(Files.readAllBytes(file.toPath())).rating);manager.afterWrite=()->{};assertTrue(manager.exportById(item.id));assertEquals("SAVED",state(item.id));assertEquals(Integer.valueOf(5),XmpCodec.read(Files.readAllBytes(file.toPath())).rating);
    }
    @Test public void unrelatedBrokenRecoveryIntentCannotBlockOtherMetadataSaves()throws Exception{
        Models.MediaItem item=media("independent.png");StorageAccess access=new StorageAccess(context);Files.write(new File(access.journalDir(),"unrelated.json").toPath(),"broken".getBytes());assertEquals(1,access.recover());db.setRating(item.id,4);assertTrue(new SidecarManager(context,db).exportById(item.id));assertEquals("SAVED",state(item.id));assertEquals(1,access.recover());
    }
    @Test public void saveAllCoversUnloadedRowsShowsFailuresAndPreservesConflictingFiles()throws Exception{
        Models.MediaItem good=media("bulk-good.png"),conflict=media("bulk-conflict.png"),deleted=media("bulk-deleted.png");db.setRating(good.id,4);db.setRating(conflict.id,5);db.setRating(deleted.id,2);db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{deleted.id});File sidecar=new File(directory,"bulk-conflict.xmp");byte[] external=XmpCodec.write(null,Collections.singleton("外部标签"),1,false);Files.write(sidecar.toPath(),external);
        for(int i=0;i<203;i++){Models.MediaItem m=new Models.MediaItem();m.uri="offline:bulk-"+i;m.name="offline-"+i+".png";m.offline=true;long id=db.upsertMedia(m);db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{id});db.setRating(id,1);}
        MetadataSave.Result result=MetadataSave.saveAll(context,null);assertEquals(205,result.total);assertEquals(1,result.saved);assertEquals(204,result.unfinished);assertTrue(result.message().contains("外部"));assertArrayEquals(external,Files.readAllBytes(sidecar.toPath()));assertEquals("CONFLICT",state(conflict.id));assertEquals("SAVED",state(good.id));assertEquals(4,MetadataSave.rows(context,200,100).size());assertTrue(MetadataSave.rows(context,200,100).get(0).error.contains("暂不可访问"));
    }
    @Test public void tagsRatingsAndFavoritesStayPendingUntilExplicitSaveAll()throws Exception{
        Models.MediaItem item=media("manual-save.png");File image=new File(item.path),xmp=new File(directory,"manual-save.xmp");byte[] original=Files.readAllBytes(image.toPath());long modified=image.lastModified();TagDraft draft=TagDraft.load(db,Collections.singletonList(item.id));draft.add("手动保存标签");assertEquals(1,draft.commit(context,null));db.setRating(item.id,5);db.setFavorite(item.id,true);
        for(int n=0;n<4;n++)MetadataQueue.changed(context);assertFalse(xmp.exists());assertEquals("PENDING",state(item.id));LibraryQuery pending=new LibraryQuery();pending.filter="pending";assertEquals(Collections.singletonList(item.id),pending.ids(db));assertEquals(1,MetadataSave.rows(context,0,100).size());
        MetadataSave.Result saved=MetadataSave.saveAll(context,null);assertEquals(1,saved.saved);assertEquals(0,saved.unfinished);assertEquals(0,pending.count(db));XmpCodec.Data data=XmpCodec.read(Files.readAllBytes(xmp.toPath()));assertTrue(data.tags.contains("手动保存标签"));assertEquals(Integer.valueOf(5),data.rating);assertEquals(Boolean.TRUE,data.favorite);assertEquals(modified,image.lastModified());assertArrayEquals(original,Files.readAllBytes(image.toPath()));
    }
    @Test public void existingSidecarRemainsUnchangedWhileLocalEditsWaitForManualSave()throws Exception{
        Models.MediaItem item=media("manual-existing.png");db.addTagToMedia(item.id,"旧标签","MANUAL",1);assertTrue(new SidecarManager(context,db).exportById(item.id));File xmp=new File(directory,"manual-existing.xmp");byte[] old=Files.readAllBytes(xmp.toPath());db.addTagToMedia(item.id,"新标签","MANUAL",1);MetadataQueue.changed(context);assertTrue(new SidecarManager(context,db).importSidecar(db.getMedia(item.id),false));assertEquals("PENDING",state(item.id));assertArrayEquals(old,Files.readAllBytes(xmp.toPath()));assertEquals(1,MetadataSave.saveAll(context,null).saved);assertTrue(XmpCodec.read(Files.readAllBytes(xmp.toPath())).tags.contains("新标签"));
    }
    @Test public void galleryTextSearchUsesFts5WhenAvailableAndMatchesAliases()throws Exception{
        Models.MediaItem byName=media("miku_concert.png"),byTag=media("plain_tag.png"),byAlias=media("plain_alias.png"),other=media("other.png");
        long tag=db.createTag("miku_tag"),aliasTag=db.createTag("miku_old");
        db.addTagToMedia(byTag.id,tag,"MANUAL",1);db.addTagToMedia(byAlias.id,aliasTag,"MANUAL",1);
        assertTrue(db.renameTag(aliasTag,"renamed_tag"));
        LibraryQuery q=new LibraryQuery();q.text="miku";
        List<Long> matched=q.ids(db);
        assertEquals(new LinkedHashSet<>(Arrays.asList(byName.id,byTag.id,byAlias.id)),new LinkedHashSet<>(matched));
        assertFalse(matched.contains(other.id));
        if(GlobalSearch.hasFts5(db.getReadableDatabase())){
            SmartRule.Sql where=q.where(db);
            assertTrue(where.where.contains("media_fts"));
            StringBuilder plan=new StringBuilder();
            try(android.database.Cursor c=db.getReadableDatabase().rawQuery("EXPLAIN QUERY PLAN SELECT m.id FROM media m WHERE "+where.where,where.args.toArray(new String[0]))){
                while(c.moveToNext())plan.append(c.getString(c.getColumnCount()-1)).append('\n');
            }
            assertTrue("Expected media_fts in EXPLAIN QUERY PLAN: "+plan,plan.toString().toLowerCase(Locale.ROOT).contains("media_fts"));
        }
    }
    @After public void close(){if(db!=null)db.close();}
}
