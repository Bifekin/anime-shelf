package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,shadows={Feedback38Test.FolderEnvironment.class,GalleryScanUiTest.MediaState.class})
public class LibraryBackupV4Test {
    private Migration58Test fixture;
    private Feedback49Test f;

    @Before public void setup() throws Exception {
        fixture=new Migration58Test();
        fixture.setup();
        f=fixture.f;
    }

    @Test public void restoreKeepsInterruptedMoveRecoverableUntilRollback() throws Exception {
        File archive = fixture.archive("before-move");
        JSONObject stage = LibraryBackup.inspect(f.c, Uri.fromFile(archive));
        try {
            File source = new File(fixture.item.path);
            byte[] original = Files.readAllBytes(source.toPath());
            File destination = new File(fixture.root, "Pictures/Target");
            assertTrue(destination.mkdir());
            FileOperations move = new FileOperations(f.c) {
                @Override boolean nativeMovesAvailable() { return true; }
                @Override LocalFileMove.Outcome moveLocalOutcome(File from, File to) throws IOException {
                    Files.move(from.toPath(), to.toPath());
                    return LocalFileMove.Outcome.MOVED;
                }
            };
            class PowerLoss extends Error {}
            move.checkpoint = (point, job) -> {
                if ("PAIR_VERIFIED".equals(point)) throw new PowerLoss();
            };
            assertThrows(PowerLoss.class, () -> move.transfer(fixture.item,
                    new StorageAccess.Ref(null, destination), fixture.item.name, true, false, null));
            assertFalse(source.exists());
            assertTrue(new File(destination, fixture.item.name).isFile());
            long epoch = FileJobs.epoch(f.c);
            IOException denied = assertThrows(IOException.class, () -> LibraryBackup.restore(f.c, stage));
            assertEquals("请先在「文件任务」里核对中断的文件操作，再还原图库", denied.getMessage());
            assertEquals(epoch, FileJobs.epoch(f.c));
            assertEquals(1, FileOperations.recoverableCount(f.c));
            assertEquals(1, move.recoverFor(fixture.item.id, null));
            assertArrayEquals(original, Files.readAllBytes(source.toPath()));
            assertEquals(0, FileOperations.recoverableCount(f.c));

            LibraryBackup.restore(f.c, stage);
            assertEquals(epoch + 1, FileJobs.epoch(f.c));
            assertArrayEquals(original, Files.readAllBytes(source.toPath()));
        } finally {
            LibraryBackup.discardStage(f.c, stage);
        }
    }

    @Test public void backupV4_roundTrip_preservesMediaTagsAlbumsModelsAndImageSearch() throws Exception {
        Models.MediaItem live=fixture.item;
        File trashedFile=new File(fixture.source,"trashed.jpg");
        Files.write(trashedFile.toPath(),new byte[]{7,7,7,7});
        Models.MediaItem trashed=register(trashedFile,"Pictures/Old");
        OriginStore store=new OriginStore(f.db);
        String key="custom_"+java.util.UUID.randomUUID().toString().replace("-","");
        store.save(store.config(),new JSONObject().put("custom",new JSONObject().put(key,"Archive")));
        store.manual(store.config(),store.rows(List.of(live.id,trashed.id)),key);
        f.db.addTagToMedia(live.id,"保留标签","MANUAL",1);
        f.db.addTagToMedia(trashed.id,"回收站标签","MANUAL",1);
        long album=f.db.createAlbum("测试相册",null,false,null);
        f.db.addToAlbum(album,List.of(live.id,trashed.id));
        f.db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{trashed.id});

        byte[] thumbBytes={10,20,30,40,50};
        String thumbName=ThumbnailLoader.cacheName(live.uri,live.uri+"@320@"+live.dateModified+":"+live.size);
        Files.write(new File(ThumbnailLoader.get(f.c).disk,thumbName).toPath(),thumbBytes);

        String digest=StorageAccess.hash(Files.readAllBytes(new File(live.path).toPath()));
        ImageSearchIndex.Features features=null;
        {
            VisualFingerprint fp=new VisualFingerprint(new VisualFingerprint.Frame(8,8,new int[64]));
            features=new ImageSearchIndex.Features(digest,fp.summary(),fp.local(),
                    new byte[6*ImageSearchIndex.DINO_DIMS],new byte[ImageSearchIndex.SSCD_DIMS]);
            assertTrue(new ImageSearchIndex(f.db).save(live,features));
        }
        {
            f.db.getWritableDatabase().execSQL("INSERT INTO "+AssistEngine.HARUKA.table+" VALUES(?,?,?,?,?,?,?,?,?)",
                    new Object[]{live.id,AssistEngine.HARUKA.id,live.uri,live.size,live.dateModified,live.width,live.height,digest,
                            AssistStore.pack(new byte[AssistEngine.HARUKA.outputs])});
        }

        f.db.getWritableDatabase().execSQL("INSERT INTO similar_ignored_groups VALUES(?,?)",
                new Object[]{live.id+","+trashed.id,123L});
        LibraryQuery search=new LibraryQuery();
        search.mode="album";
        search.id=album;
        ImageScope.saveSearch(f.db,search);
        ImageScope.saveStack(f.db,ImageScope.stack(true,List.of("primary|DCIM/Camera","primary|Pictures/Old")));
        var signal=new android.os.CancellationSignal();
        FeatureIndex.ensure(new AssistStore(f.db),FeatureLexicon.get(f.c,signal),signal,null);
        assertTrue(FeatureIndex.installed(f.db.getReadableDatabase()));
        SearchSpec spec=new SearchSpec();spec.filters.put("stack","cover");
        spec.fields.add(GlobalSearch.Category.MODELS);
        new SearchHistory(f.c).save(null,"保留主图",spec);
        File archive=new File(f.dir,"v4-full.zip");
        LibraryBackup.export(f.c,Uri.fromFile(archive),new LibraryBackup.Options(true,true,true),null);

        try (ZipFile zip=new ZipFile(archive)) {
            assertNotNull(zip.getEntry("manifest.json"));
            assertNotNull(zip.getEntry("library.db"));
            assertNull(zip.getEntry("library.json"));
            assertNull(zip.getEntry("image-search.bin"));
            ZipEntry thumbEntry=zip.getEntry("thumbnails/"+thumbName);
            assertNotNull(thumbEntry);
            assertEquals(ZipEntry.STORED,thumbEntry.getMethod());
            ZipEntry sentinel=zip.getEntry("backup-complete");
            assertNotNull(sentinel);
            assertEquals(ZipEntry.STORED,sentinel.getMethod());
            assertEquals(0L,sentinel.getSize());
            JSONObject manifest=new JSONObject(new String(zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes(),StandardCharsets.UTF_8));
            assertEquals("AnimeShelf",manifest.getString("format"));
            assertEquals(4,manifest.getInt("version"));
            assertTrue(manifest.getBoolean("hasThumbnails"));
            assertEquals(1,manifest.getJSONObject("counts").getInt("media"));
        }

        JSONObject stage=LibraryBackup.inspect(f.c,Uri.fromFile(archive));
        try {
            assertEquals(4,stage.getInt("archiveVersion"));
            BackupMedia.resolve(f.c,stage,null);
            f.db.getWritableDatabase().delete("similar_ignored_groups",null,null);
            f.db.getWritableDatabase().delete("library_settings",ImageScopeArchive.KEYS,null);
            f.db.getWritableDatabase().execSQL("INSERT INTO similar_inherited VALUES('obsolete',123)");
            f.c.getSharedPreferences("search_history",0).edit().clear().commit();
            LibraryBackup.restore(f.c,stage);
            var history=new SearchHistory(f.c);
            assertTrue(history.recent.isEmpty());
            assertEquals("保留主图",history.saved.get(0).name());
            assertEquals("cover",SearchSpec.parse(history.saved.get(0).query()).filters.get("stack"));
            assertTrue(SearchSpec.parse(history.saved.get(0).query()).fields.contains(GlobalSearch.Category.MODELS));
            assertFalse(FeatureIndex.installed(f.db.getReadableDatabase()));
            // The trashed ID is absent in this snapshot. A future image must never inherit it.
            assertEquals(0,new SimilarReview(f.c).ignoredCount());
            assertEquals(0,f.db.getReadableDatabase().compileStatement(
                    "SELECT count(*) FROM similar_inherited").simpleQueryForLong());
            assertEquals(album,ImageScope.loadSearch(f.db).id);
            var stackScope=ImageScope.loadStack(f.db);
            assertTrue(ImageScope.excluded(stackScope));
            assertEquals(List.of("primary|DCIM/Camera","primary|Pictures/Old"),ImageScope.folders(stackScope));
            Models.MediaItem restoredLive=f.db.getMedia(live.id);
            assertNotNull(restoredLive);
            assertNull(f.db.getMedia(trashed.id));
            assertEquals("保留标签",f.db.getTagsForMedia(live.id).get(0).name);
            OriginStore restoredOrigin=new OriginStore(f.db);
            assertEquals("Archive",restoredOrigin.config().custom.get(key));
            assertEquals(key,restoredOrigin.get(live.id).current().platform());
            assertNull(restoredOrigin.get(trashed.id));
            assertEquals(1,f.db.getMediaByAlbum(album,10).size());
            String restoredThumbName=ThumbnailLoader.cacheName(restoredLive.uri,
                    ThumbnailLoader.key(restoredLive.uri,320,ThumbnailLoader.mediaVersion(restoredLive),false));
            assertArrayEquals(thumbBytes,Files.readAllBytes(ThumbnailLoader.get(f.c).cacheFile(restoredThumbName).toPath()));
            {
                assertEquals(1,stage.getInt("modelRecommendationCount"));
                assertNotNull(new AssistStore(f.db).cachedScore(live.id));
            }
            {
                assertEquals(1,stage.getInt("imageSearchIndexCount"));
                assertArrayEquals(features.sscd(),new ImageSearchIndex(f.db).cached(live.id).sscd());
            }
        } finally {
            LibraryBackup.discardStage(f.c,stage);
        }
    }

    private static final String RETIRED_ID="pixai-v1-71b78283-rgb1008-v1";

    // Produce an RC.2-format archive from a real export without installing or invoking a second engine.
    private Uri scoreArchive(int schema,String mutation)throws Exception{
        File source=File.createTempFile("source-",".zip",f.dir);
        LibraryBackup.export(f.c,Uri.fromFile(source),new LibraryBackup.Options(false,true,false),null);
        File database=File.createTempFile("idx",".db",f.c.getCacheDir());
        JSONObject manifest;
        try(ZipFile zip=new ZipFile(source)){
            Files.write(database.toPath(),zip.getInputStream(zip.getEntry("library.db")).readAllBytes());
            manifest=new JSONObject(new String(zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes(),
                    StandardCharsets.UTF_8));
        }
        assertTrue(manifest.getBoolean(ModelRecommendationArchive.FLAG));
        assertEquals(AssistEngine.HARUKA.id,manifest.getString("recommendationModel"));
        try(SQLiteDatabase sql=SQLiteDatabase.openDatabase(database.getPath(),null,SQLiteDatabase.OPEN_READWRITE)){
            assertEquals(0,sql.compileStatement("SELECT COUNT(*) FROM sqlite_master WHERE name='assist_pixai_scores'")
                    .simpleQueryForLong());
            assertEquals(1,sql.compileStatement("SELECT COUNT(*) FROM assist_haruka_scores").simpleQueryForLong());
            if(schema<35){
                manifest.put("schema",schema).put("recommendationModel",RETIRED_ID)
                        .put("assistPreferences",new JSONObject().put("model",RETIRED_ID).put("showConfidence",false).toString())
                        .put("organization",new JSONObject().put("modelPin:"+RETIRED_ID,"1")
                                .put("modelPin:"+AssistEngine.HARUKA.id,"1").toString());
                sql.setVersion(schema);
                String ddl=sql.compileStatement("SELECT sql FROM sqlite_master WHERE name='assist_haruka_scores'")
                        .simpleQueryForString();
                sql.execSQL(ddl.replace("assist_haruka_scores","assist_pixai_scores"));
                sql.execSQL("INSERT INTO assist_pixai_scores SELECT media_id,?,uri,bytes,modified,width,height,digest,?"
                        +" FROM assist_haruka_scores",new Object[]{RETIRED_ID,AssistStore.pack(new byte[30877])});
            }
            if(mutation!=null)sql.execSQL(mutation);
        }
        File copy=File.createTempFile("fixture-",".zip",f.dir);
        writeV4Zip(copy,manifest.toString().getBytes(StandardCharsets.UTF_8),Files.readAllBytes(database.toPath()),true,null);
        return Uri.fromFile(copy);
    }

    private void cacheHaruka()throws Exception{
        Models.MediaItem media=fixture.item;
        String digest=StorageAccess.hash(Files.readAllBytes(new File(media.path).toPath()));
        f.db.getWritableDatabase().execSQL("INSERT INTO "+AssistEngine.HARUKA.table+" VALUES(?,?,?,?,?,?,?,?,?)",
                new Object[]{media.id,AssistEngine.HARUKA.id,media.uri,media.size,media.dateModified,media.width,
                        media.height,digest,AssistStore.pack(new byte[AssistEngine.HARUKA.outputs])});
    }

    @Test public void personalArchives()throws Exception{
        long implicit=f.db.createTag("JK"),disabled=f.db.createTag("jk"),custom=f.db.createTag("自定义");
        AssistStore store=new AssistStore(f.db);
        PersonalSettings.save(store,List.of(custom),true,2);
        PersonalSettings.save(store,List.of(disabled),false,1);
        store.reject(null,custom,List.of(fixture.item),false);
        Uri current=Uri.fromFile(fixture.archive("personal"));
        File database=File.createTempFile("cfg", ".db", f.c.getCacheDir());
        JSONObject manifest;
        try(ZipFile zip=new ZipFile(new File(current.getPath()))){
            Files.write(database.toPath(),zip.getInputStream(zip.getEntry("library.db")).readAllBytes());
            manifest=new JSONObject(new String(zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes(),
                    StandardCharsets.UTF_8)).put("schema",36);
        }
        try(SQLiteDatabase old=SQLiteDatabase.openDatabase(database.getPath(),null,SQLiteDatabase.OPEN_READWRITE)){
            old.execSQL("ALTER TABLE assist_personal RENAME TO current_personal");
            old.execSQL("CREATE TABLE assist_personal(tag_id INTEGER PRIMARY KEY REFERENCES tags(id) ON DELETE CASCADE,"
                    +" enabled INTEGER NOT NULL)");
            old.execSQL("INSERT INTO assist_personal SELECT tag_id,enabled FROM current_personal");
            old.execSQL("DROP TABLE current_personal");
            old.setVersion(36);
        }
        File previous=File.createTempFile("personal-previous-", ".zip", f.dir);
        writeV4Zip(previous,manifest.toString().getBytes(StandardCharsets.UTF_8),Files.readAllBytes(database.toPath()),true,null);
        Uri legacy=Uri.fromFile(previous);
        for(Uri input:List.of(legacy,legacy,current)){
            store.db().delete("assist_personal",null,null);
            JSONObject stage=LibraryBackup.inspect(f.c,input);
            try{
                assertTrue(PersonalSettings.load(store).isEmpty());
                LibraryBackup.restore(f.c,stage);
                var settings=PersonalSettings.load(store);
                boolean migrated=legacy.equals(input);
                assertEquals(migrated?new PersonalSettings.Config(true,0):null,settings.get(implicit));
                assertEquals(new PersonalSettings.Config(false,migrated?0:1),settings.get(disabled));
                assertEquals(new PersonalSettings.Config(true,migrated?0:2),settings.get(custom));
                assertEquals(1,NavigationMenu.scalar(f.db,"SELECT COUNT(*) FROM autotag_excluded WHERE tag_id="+custom
                        +" AND media_id="+fixture.item.id));
            }finally{LibraryBackup.discardStage(f.c,stage);}
        }
    }

    @Test public void dualArchivePreservesHarukaAndMappings()throws Exception{
        cacheHaruka();
        long tag=f.db.createTag("蓝天");
        AssistStore store=new AssistStore(f.db);
        store.map("blue_sky",tag);
        store.reject(null,tag,List.of(fixture.item),false);
        SQLiteDatabase sql=f.db.getWritableDatabase();
        Uri archive=scoreArchive(34,null);
        store.unmapFeature("blue_sky");
        sql.delete("autotag_excluded",null,null);
        sql.delete(AssistEngine.HARUKA.table,null,null);
        JSONObject stage=LibraryBackup.inspect(f.c,archive);
        try{
            assertEquals(1,stage.getInt("modelRecommendationCount"));
            BackupMedia.resolve(f.c,stage,null);
            LibraryBackup.restore(f.c,stage);
        }finally{LibraryBackup.discardStage(f.c,stage);}
        assertNotNull(store.cachedScore(fixture.item.id));
        assertEquals(1,ModelRecommendationArchive.cacheStats(sql)[1]);
        assertEquals(0,sql.compileStatement("SELECT COUNT(*) FROM sqlite_master WHERE name='assist_pixai_scores'").simpleQueryForLong());
        assertEquals(Long.valueOf(tag),store.mappings().get("blue_sky"));
        assertEquals(1,sql.compileStatement("SELECT COUNT(*) FROM autotag_excluded WHERE tag_id="+tag
                +" AND media_id="+fixture.item.id).simpleQueryForLong());
        assertEquals(AssistEngine.HARUKA,AssistEngine.selected(f.c));
        assertFalse(f.c.getSharedPreferences("assist",0).getBoolean("showConfidence",true));
        assertEquals(1,sql.compileStatement("SELECT COUNT(*) FROM library_settings WHERE key LIKE 'modelPin:%'").simpleQueryForLong());
        assertEquals(1,sql.compileStatement("SELECT COUNT(*) FROM library_settings WHERE key='modelPin:"
                +AssistEngine.HARUKA.id+"'").simpleQueryForLong());
    }

    @Test public void retiredScoresNeverBecomeHaruka()throws Exception{
        cacheHaruka();
        Uri archive=scoreArchive(33,"DELETE FROM assist_haruka_scores");
        JSONObject stage=LibraryBackup.inspect(f.c,archive);
        try{
            assertEquals(0,stage.getInt("modelRecommendationCount"));
            LibraryBackup.restore(f.c,stage);
            assertNotNull(f.db.getMedia(fixture.item.id));
            assertEquals(0,ModelRecommendationArchive.cacheStats(f.db.getReadableDatabase())[1]);
        }finally{LibraryBackup.discardStage(f.c,stage);}
    }

    @Test public void scoreTablesMustMatchAdvertisedSchemaBeforeRestore()throws Exception{
        cacheHaruka();
        for(String mutation:List.of("DROP TABLE assist_haruka_scores","DROP TABLE assist_pixai_scores",
                "ALTER TABLE assist_pixai_scores ADD COLUMN unexpected TEXT","UPDATE assist_pixai_scores SET scores=x'0101'",
                "UPDATE assist_pixai_scores SET model='unknown'","PRAGMA user_version=35")){
            Uri invalid=scoreArchive(34,mutation);
            assertThrows(mutation,IOException.class,()->LibraryBackup.inspect(f.c,invalid));
        }
        for(String mutation:List.of("DROP TABLE assist_haruka_scores","CREATE TABLE assist_pixai_scores(x INTEGER)")){
            Uri invalid=scoreArchive(AppDatabase.DB_VERSION,mutation);
            assertThrows(mutation,IOException.class,()->LibraryBackup.inspect(f.c,invalid,false));
        }
        assertNotNull(new AssistStore(f.db).cachedScore(fixture.item.id));
    }

    @Test public void displayPreferencesRestoreBothTagGroupIdsAsLongs() throws Exception {
        var display=f.c.getSharedPreferences("display",0);
        String quick=ViewerTagSheet.PREF_SELECTED_GROUP;
        long wide=(long)Integer.MAX_VALUE+17;
        display.edit().putLong(quick,7L).putLong("tagEditorGroup",wide).putInt("ratingView",2).apply();
        Uri archive=Uri.fromFile(new File(f.dir,"tag-groups.zip"));
        LibraryBackup.export(f.c,archive);
        JSONObject stage=LibraryBackup.inspect(f.c,archive);
        try{
            display.edit().clear().apply();
            BackupMedia.resolve(f.c,stage,null);
            LibraryBackup.restore(f.c,stage);
            assertEquals(7L,display.getLong(quick,0));
            assertEquals(wide,display.getLong("tagEditorGroup",0));
            assertEquals(2,display.getInt("ratingView",0));
        }finally{LibraryBackup.discardStage(f.c,stage);}
    }

    @Test public void portableThemePreservesColorsButCannotBindLocalPictures() throws Exception {
        var display=f.c.getSharedPreferences("display",0);
        String local=java.util.UUID.randomUUID().toString();
        display.edit().putString("themeBackgroundId",local).putBoolean("themeLocalEnabled",true)
                .putString("themeHeaderId",local).putInt("themeLocalHeaderMode",2)
                .putInt("themeMask",76).putLong("themeLocalRevision",12)
                .putInt("themeOpacity",0).putInt("themeBlur",0).putBoolean("themeEnhance",false)
                .putString("themeWallpaperScope","all")
                .putString(GalleryTone.PREF,"#162144").apply();
        Uri archive=Uri.fromFile(new File(f.dir,"appearance.zip"));
        LibraryBackup.export(f.c,archive);
        JSONObject stage=LibraryBackup.inspect(f.c,archive);
        try{
            String json=stage.getString("display");
            assertFalse(json.contains(local));
            assertFalse(json.contains("themeLocal"));
            assertEquals("all",new JSONObject(json).getString("themeWallpaperScope"));
            display.edit().putString("themeWallpaperScope","browse").apply();
            // A foreign manifest can never name an image on the receiving device.
            stage.put("display",new JSONObject(json).put("themeBackgroundId",local)
                    .put("themeLocalEnabled",true).put("themeHeaderId",local)
                    .put("themeLocalHeaderMode",2).put("themeLocalRevision",12).toString());
            BackupMedia.resolve(f.c,stage,null);
            LibraryBackup.restore(f.c,stage);
            ThemeSpec restored=ThemeSpec.load(f.c);
            assertEquals(76,restored.mask);
            assertEquals(0,restored.opacity);
            assertEquals(0,restored.blur);
            assertFalse(restored.enhance);
            assertTrue(restored.allPages);
            assertEquals("#162144",restored.tone);
            assertFalse(ThemeSpec.hasArt(f.c,true));
            assertEquals("",restored.background);
            assertEquals("",restored.header);
            assertEquals(13,ThemeSpec.revision(f.c));
        }finally{LibraryBackup.discardStage(f.c,stage);}
    }

    @Test public void displayPreferencesIgnoreRetiredLanguageOnExportAndRestore() throws Exception {
        var display=f.c.getSharedPreferences("display",0);
        display.edit().putString("language","en").putString("theme","light").apply();
        File archive=new File(f.dir,"display.zip");
        LibraryBackup.export(f.c,Uri.fromFile(archive));
        JSONObject stage=LibraryBackup.inspect(f.c,Uri.fromFile(archive));
        try{
            JSONObject preferences=new JSONObject(stage.getString("display"));
            assertFalse(preferences.has("language"));
            assertEquals("light",preferences.getString("theme"));
            stage.put("display",preferences.put("language","ja").toString());
            display.edit().putString("theme","dark").apply();
            BackupMedia.resolve(f.c,stage,null);
            LibraryBackup.restore(f.c,stage);
            assertFalse(display.contains("language"));
            assertEquals("light",display.getString("theme",""));
        }finally{LibraryBackup.discardStage(f.c,stage);}
    }

    @Test public void backupFromBeforeSimilarIgnoreTableStillRestores() throws Exception {
        File archive=new File(f.dir,"current.zip");
        LibraryBackup.export(f.c,Uri.fromFile(archive),new LibraryBackup.Options(false,false,false),null);
        File oldDb=new File(f.dir,"without-ignored-groups.db");
        JSONObject manifest;
        try(ZipFile source=new ZipFile(archive)){
            Files.write(oldDb.toPath(),source.getInputStream(source.getEntry("library.db")).readAllBytes());
            manifest=new JSONObject(new String(source.getInputStream(source.getEntry("manifest.json")).readAllBytes(),
                    StandardCharsets.UTF_8));
        }
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(oldDb.getPath(),null,SQLiteDatabase.OPEN_READWRITE)){
            db.execSQL("DROP TABLE similar_ignored_groups");
            db.execSQL("DROP TABLE media_origin");
            db.execSQL("DROP TABLE origin_config");
        }
        manifest.getJSONObject("counts").remove("similar_ignored_groups");
        manifest.getJSONObject("counts").remove("media_origin");
        manifest.getJSONObject("counts").remove("origin_config");
        File legacy=new File(f.dir,"old-v4.zip");
        writeV4Zip(legacy,manifest.toString().getBytes(StandardCharsets.UTF_8),Files.readAllBytes(oldDb.toPath()),true,null);
        JSONObject stage=LibraryBackup.inspect(f.c,Uri.fromFile(legacy));
        try{
            BackupMedia.resolve(f.c,stage,null);
            ImageScope.saveStack(f.db,ImageScope.stack(true,List.of("primary|DCIM/Camera")));
            LibraryQuery oldSearch=new LibraryQuery();
            oldSearch.mode="folder";
            oldSearch.folder="primary|Pictures";
            ImageScope.saveSearch(f.db,oldSearch);
            LibraryBackup.restore(f.c,stage);
            assertEquals("filter",ImageScope.loadSearch(f.db).mode);
            assertTrue(ImageScope.folders(ImageScope.loadStack(f.db)).isEmpty());
            assertNotNull(f.db.getMedia(fixture.item.id));
            assertEquals(0,new SimilarReview(f.c).ignoredCount());
            assertNull(new OriginStore(f.db).get(fixture.item.id).current());
        }finally{LibraryBackup.discardStage(f.c,stage);}
    }

    @Test public void legacyV4RestoresOnlyDecisionsBackedByMediaInThatArchive() throws Exception {
        File image=new File(fixture.source,"second.jpg");
        Files.write(image.toPath(),new byte[]{3,4,5,6});
        long second=register(image,"Pictures/Old").id;
        String pair=fixture.item.id+","+second;
        File source=fixture.archive("before-reused-id");
        File database=new File(f.dir,"legacy-library.db");
        byte[] manifest;
        try(ZipFile zip=new ZipFile(source)){
            manifest=zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes();
            Files.write(database.toPath(),zip.getInputStream(zip.getEntry("library.db")).readAllBytes());
        }
        try(SQLiteDatabase old=SQLiteDatabase.openDatabase(database.getPath(),null,SQLiteDatabase.OPEN_READWRITE)){
            for(String signature:List.of(pair+","+(second+1),pair+","+(second+2),
                    second+","+(second+1),pair+",bad",fixture.item.id+","+pair)){
                old.execSQL("INSERT INTO similar_ignored_groups VALUES(?,123)",new Object[]{signature});
            }
        }
        File legacy=new File(f.dir,"before-reused-id-v4.zip");
        writeV4Zip(legacy,manifest,Files.readAllBytes(database.toPath()),true,null);
        var stage=LibraryBackup.inspect(f.c,Uri.fromFile(legacy));
        try{
            // The target library can already own the number absent from the portable copy.
            File unrelated=new File(fixture.source,"new.jpg");
            Files.write(unrelated.toPath(),new byte[]{1,1,1,1});
            assertEquals(second+1,register(unrelated,"Pictures/Old").id);
            LibraryBackup.restore(f.c,stage);
            assertEquals(1,new SimilarReview(f.c).ignoredCount());
            assertEquals(pair,f.db.getReadableDatabase().compileStatement(
                    "SELECT signature FROM similar_ignored_groups").simpleQueryForString());
        }finally{LibraryBackup.discardStage(f.c,stage);}
    }

    @Test public void backupV4_rejectsCorruptOrTamperedDatabase() throws Exception {
        File valid=new File(f.dir,"v4-base.zip");
        LibraryBackup.export(f.c,Uri.fromFile(valid));
        byte[] manifestBytes, dbBytes;
        try (ZipFile zip=new ZipFile(valid)) {
            manifestBytes=zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes();
            dbBytes=zip.getInputStream(zip.getEntry("library.db")).readAllBytes();
        }

        // 1. Corrupt library.db bytes
        File corruptZip=new File(f.dir,"corrupt-db.zip");
        writeV4Zip(corruptZip,manifestBytes,"not-a-sqlite-database-at-all-padding-012345678901234567890123456789012345678901234567890123456789".getBytes(StandardCharsets.UTF_8),true,null);
        assertThrows(IOException.class,()->LibraryBackup.inspect(f.c,Uri.fromFile(corruptZip)));

        // 2. Tampered DB with unknown table
        File evilTableDb=new File(f.dir,"evil-table.db");
        Files.write(evilTableDb.toPath(),dbBytes);
        try (SQLiteDatabase d=SQLiteDatabase.openDatabase(evilTableDb.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
            d.execSQL("CREATE TABLE evil_payload(x TEXT)");
        }
        File evilTableZip=new File(f.dir,"evil-table.zip");
        writeV4Zip(evilTableZip,manifestBytes,Files.readAllBytes(evilTableDb.toPath()),true,null);
        assertThrows(IOException.class,()->LibraryBackup.inspect(f.c,Uri.fromFile(evilTableZip)));

        // 3. Tampered DB with trigger
        File evilTriggerDb=new File(f.dir,"evil-trigger.db");
        Files.write(evilTriggerDb.toPath(),dbBytes);
        try (SQLiteDatabase d=SQLiteDatabase.openDatabase(evilTriggerDb.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
            d.execSQL("CREATE TRIGGER evil_trig AFTER INSERT ON media BEGIN SELECT 1; END");
        }
        File evilTriggerZip=new File(f.dir,"evil-trigger.zip");
        writeV4Zip(evilTriggerZip,manifestBytes,Files.readAllBytes(evilTriggerDb.toPath()),true,null);
        assertThrows(IOException.class,()->LibraryBackup.inspect(f.c,Uri.fromFile(evilTriggerZip)));

        // 4. Tampered DB with view
        File evilViewDb=new File(f.dir,"evil-view.db");
        Files.write(evilViewDb.toPath(),dbBytes);
        try (SQLiteDatabase d=SQLiteDatabase.openDatabase(evilViewDb.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
            d.execSQL("CREATE VIEW evil_view AS SELECT * FROM media");
        }
        File evilViewZip=new File(f.dir,"evil-view.zip");
        writeV4Zip(evilViewZip,manifestBytes,Files.readAllBytes(evilViewDb.toPath()),true,null);
        assertThrows(IOException.class,()->LibraryBackup.inspect(f.c,Uri.fromFile(evilViewZip)));

        // 5. Missing backup-complete sentinel
        File missingSentinelZip=new File(f.dir,"missing-sentinel.zip");
        writeV4Zip(missingSentinelZip,manifestBytes,dbBytes,false,null);
        assertThrows(IOException.class,()->LibraryBackup.inspect(f.c,Uri.fromFile(missingSentinelZip)));

        // 6. Trailing entry after backup-complete
        File trailingZip=new File(f.dir,"trailing.zip");
        writeV4Zip(trailingZip,manifestBytes,dbBytes,true,"trailing.txt");
        assertThrows(IOException.class,()->LibraryBackup.inspect(f.c,Uri.fromFile(trailingZip)));

        // Live database remained completely intact.
        assertNotNull(f.db.getMedia(fixture.item.id));
    }

    @Test public void beforeUpgrade_skipsEmptyDb_andUsesVacuumIntoWithRetention() throws Exception {
        File backupDir=new File(f.c.getFilesDir(),"migration-backups");
        ThumbnailArchive.discard(backupDir);

        // Empty DB must skip snapshot creation.
        f.db.getWritableDatabase().delete("media",null,null);
        LibraryBackup.beforeUpgrade(f.c,f.db.getWritableDatabase(),AppDatabase.DB_VERSION);
        File[] afterEmpty=backupDir.listFiles();
        assertTrue(afterEmpty==null||afterEmpty.length==0);

        // Non-empty DB creates .db snapshots and retains at most 2 latest files.
        Models.MediaItem live=register(new File(fixture.source,fixture.item.name),"Pictures/Old");
        assertNotNull(live);
        for (int i=0;i<4;i++) {
            LibraryBackup.beforeUpgrade(f.c,f.db.getWritableDatabase(),AppDatabase.DB_VERSION);
            Thread.sleep(15);
        }
        File[] kept=backupDir.listFiles((d,name)->name.startsWith("schema-")&&name.endsWith(".db"));
        assertNotNull(kept);
        assertEquals(2,kept.length);
        for (File snap:kept) {
            try (SQLiteDatabase check=SQLiteDatabase.openDatabase(snap.getPath(),null,SQLiteDatabase.OPEN_READONLY)) {
                assertEquals(1,check.compileStatement("SELECT COUNT(*) FROM media").simpleQueryForLong());
            }
        }
    }

    @Test public void oversizedOptionalCacheCannotInvalidateBackup() throws Exception {
        var loader=ThumbnailLoader.get(f.c);
        String large=ThumbnailLoader.cacheName(fixture.item.uri,"oversize");
        String small=ThumbnailLoader.cacheName(fixture.item.uri,"ordinary");
        Files.write(new File(loader.disk,large).toPath(),new byte[2*1024*1024+1]);
        Files.write(new File(loader.disk,small).toPath(),new byte[]{1,2,3});
        Uri target=Uri.fromFile(new File(f.dir,"bounded.zip"));
        LibraryBackup.export(f.c,target,true);
        JSONObject stage=LibraryBackup.inspect(f.c,target);
        try {
            assertEquals(1,stage.getInt("thumbnailCount"));
            assertEquals(1,stage.getJSONObject("counts").getInt("media"));
            assertTrue(new File(loader.disk,large).exists());
        } finally {
            LibraryBackup.discardStage(f.c,stage);
        }
    }

    @Test public void archiveStreamsWithoutLockAndToleratesEviction() throws Exception {
        ThumbnailLoader loader=ThumbnailLoader.get(f.c);
        String a=ThumbnailLoader.cacheName(fixture.item.uri,"preview-1");
        String b=ThumbnailLoader.cacheName(fixture.item.uri,"preview-2");
        File first=new File(loader.disk,a),second=new File(loader.disk,b);
        Files.write(first.toPath(),new byte[]{1,2,3});
        Files.write(second.toPath(),new byte[]{4,5,6});
        var payload=new java.io.ByteArrayOutputStream();
        try(ZipOutputStream stream=new ZipOutputStream(payload){
            @Override public void putNextEntry(ZipEntry entry)throws IOException{
                assertFalse(Thread.holdsLock(loader.diskLock));
                // Simulate eviction of the other size while writing to a slow destination.
                Files.delete((entry.getName().endsWith(a)?second:first).toPath());
                super.putNextEntry(entry);
            }
        }){
            ThumbnailArchive.write(f.c,stream,Set.of(a.substring(0,64)),null);
        }
        try(var zip=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(payload.toByteArray()))){
            assertEquals(ZipEntry.STORED,zip.getNextEntry().getMethod());
            assertEquals(3,zip.readAllBytes().length);
            assertNull(zip.getNextEntry());
        }
    }

    @Test public void thumbnailArchive_storedEntry_andAtomicMoveInstall() throws Exception {
        Models.MediaItem item=fixture.item;
        byte[] thumb320={1,2,3,4,5,6};
        byte[] thumb640={9,8,7,6,5,4};
        String name320=ThumbnailLoader.cacheName(item.uri,ThumbnailLoader.key(item.uri,320,item.dateModified+":"+item.size,false));
        String name640=ThumbnailLoader.cacheName(item.uri,ThumbnailLoader.key(item.uri,640,ThumbnailLoader.mediaVersion(item),false));
        File cacheDir=ThumbnailLoader.get(f.c).disk;
        Files.write(new File(cacheDir,name320).toPath(),thumb320);
        Files.write(new File(cacheDir,name640).toPath(),thumb640);

        fixture.prepare();
        File archive=new File(f.dir,"thumbs-stored.zip");
        LibraryBackup.export(f.c,Uri.fromFile(archive),new LibraryBackup.Options(true,false,false),null);
        try (ZipFile zip=new ZipFile(archive)) {
            ZipEntry e320=zip.getEntry("thumbnails/"+name320);
            ZipEntry e640=zip.getEntry("thumbnails/"+name640);
            assertNotNull(e320);
            assertNotNull(e640);
            assertEquals(ZipEntry.STORED,e320.getMethod());
            assertEquals(ZipEntry.STORED,e640.getMethod());
        }

        // Move image to trigger path-changed short-circuit size matching and atomic move install.
        File movedDir=new File(fixture.root,"Download/MovedThumbs");
        assertTrue(movedDir.mkdirs());
        File movedFile=new File(movedDir,item.name);
        Files.move(new File(item.path).toPath(),movedFile.toPath());
        Files.move(new File(fixture.source,FolderMigration.MARKER).toPath(),new File(movedDir,FolderMigration.MARKER).toPath());

        JSONObject stage=LibraryBackup.inspect(f.c,Uri.fromFile(archive));
        File stageThumbsDir=new File(stage.getString("stage")+".thumbs");
        assertTrue(stageThumbsDir.isDirectory());
        assertEquals(2,stageThumbsDir.listFiles().length);
        try {
            FolderMigration.apply(f.c,stage,fixture.root);
            BackupMedia.resolve(f.c,stage,null);
            LibraryBackup.restore(f.c,stage);
            assertEquals(2,stage.getInt("restoredThumbnailCount"));
            assertFalse("Staged thumbnail dir must be cleaned up after atomic move",stageThumbsDir.exists());
            Models.MediaItem restored=f.db.getMedia(item.id);
            String new320=ThumbnailLoader.cacheName(restored.uri,ThumbnailLoader.key(restored.uri,320,ThumbnailLoader.mediaVersion(restored),false));
            String new640=ThumbnailLoader.cacheName(restored.uri,ThumbnailLoader.key(restored.uri,640,ThumbnailLoader.mediaVersion(restored),false));
            assertArrayEquals(thumb320,Files.readAllBytes(ThumbnailLoader.get(f.c).cacheFile(new320).toPath()));
            assertArrayEquals(thumb640,Files.readAllBytes(ThumbnailLoader.get(f.c).cacheFile(new640).toPath()));
        } finally {
            LibraryBackup.discardStage(f.c,stage);
        }
    }

    @Test public void backupMedia_sameDeviceFastPath_andCrossDeviceStrictHash() throws Exception {
        File photoA=new File(fixture.source,"fast.jpg");
        File photoB=new File(fixture.source,"mtime-changed.jpg");
        File photoC=new File(fixture.source,"tampered.jpg");
        Files.write(photoA.toPath(),new byte[]{11,22,33,44});
        Files.write(photoB.toPath(),new byte[]{55,66,77,88});
        Files.write(photoC.toPath(),new byte[]{12,23,34,45});
        long historical=1_700_000_000_000L;
        Files.setLastModifiedTime(photoA.toPath(),FileTime.fromMillis(historical));
        Files.setLastModifiedTime(photoB.toPath(),FileTime.fromMillis(historical));
        Files.setLastModifiedTime(photoC.toPath(),FileTime.fromMillis(historical));

        Models.MediaItem a=register(photoA,"Pictures/Old");
        Models.MediaItem b=register(photoB,"Pictures/Old");
        Models.MediaItem c=register(photoC,"Pictures/Old");

        File archive=new File(f.dir,"fast-path.zip");
        LibraryBackup.export(f.c,Uri.fromFile(archive));

        // B has changed mtime (same bytes) -> strict hash fallback matches.
        Files.setLastModifiedTime(photoB.toPath(),FileTime.fromMillis(1_720_000_000_000L));
        // C has changed mtime AND tampered bytes -> strict hash fallback rejects.
        Files.write(photoC.toPath(),new byte[]{99,99,99,99});
        Files.setLastModifiedTime(photoC.toPath(),FileTime.fromMillis(1_720_000_000_000L));

        JSONObject stage=LibraryBackup.inspect(f.c,Uri.fromFile(archive));
        try {
            BackupMedia.resolve(f.c,stage,null);
            assertTrue("Expected same-device fast path hit for unchanged historical file",stage.getInt("fastPathMatched")>=1);
            assertTrue("Expected strict SHA-256 checks for mtime-changed files",stage.getInt("strictHashChecked")>=2);
            LibraryBackup.restore(f.c,stage);
            assertFalse(f.db.getMedia(a.id).offline);
            assertFalse(f.db.getMedia(b.id).offline);
            assertTrue(f.db.getMedia(c.id).offline);
        } finally {
            LibraryBackup.discardStage(f.c,stage);
        }
    }

    @Test public void modelRecommendationReconnect_parallelMatchesExpected() throws Exception {

        Set<Long> expectedKept=new HashSet<>();
        Set<Long> expectedDropped=new HashSet<>();
        for (int i=0;i<10;i++) {
            File file=new File(fixture.source,"model-"+i+".jpg");
            Files.write(file.toPath(),new byte[]{(byte)(i+1),(byte)(i+2),(byte)(i+3),42});
            Models.MediaItem item=register(file,"Pictures/Old");
            String digest=StorageAccess.hash(Files.readAllBytes(file.toPath()));
            boolean tamper=i%3==0;
            String storedDigest=tamper?"0".repeat(64):digest;
            f.db.getWritableDatabase().execSQL("INSERT INTO "+AssistEngine.HARUKA.table+" VALUES(?,?,?,?,?,?,?,?,?)",
                    new Object[]{item.id,AssistEngine.HARUKA.id,ModelRecommendationArchive.PENDING,0,0,0,0,storedDigest,
                            AssistStore.pack(new byte[AssistEngine.HARUKA.outputs])});
            if (tamper) expectedDropped.add(item.id); else expectedKept.add(item.id);
        }

        ModelRecommendationArchive.reconnect(f.c,f.db,()->false);

        AssistStore store=new AssistStore(f.db,AssistEngine.HARUKA);
        for (long id:expectedKept) {
            assertNotNull("Valid score should be reconnected for media "+id,store.cachedScore(id));
        }
        for (long id:expectedDropped) {
            assertNull("Mismatched score should be dropped for media "+id,store.cachedScore(id));
            assertEquals(0,f.db.getReadableDatabase().compileStatement(
                    "SELECT COUNT(*) FROM "+AssistEngine.HARUKA.table+" WHERE media_id="+id).simpleQueryForLong());
        }
    }

    private Models.MediaItem register(File image,String folder){
        Models.MediaItem media=new Models.MediaItem();
        media.uri=Uri.fromFile(image).toString();
        media.name=image.getName();
        media.path=image.getAbsolutePath();
        media.volume="primary";
        media.relativePath=folder+"/";
        media.size=image.length();
        media.dateModified=image.lastModified();
        return f.db.getMedia(f.db.upsertMedia(media));
    }

    private static void writeV4Zip(File target,byte[] manifest,byte[] db,boolean complete,String trailingEntry) throws IOException {
        try (ZipOutputStream out=new ZipOutputStream(Files.newOutputStream(target.toPath()))) {
            out.putNextEntry(new ZipEntry("manifest.json"));
            out.write(manifest);
            out.closeEntry();
            out.putNextEntry(new ZipEntry("library.db"));
            out.write(db);
            out.closeEntry();
            if (complete) {
                ZipEntry sentinel=new ZipEntry("backup-complete");
                sentinel.setMethod(ZipEntry.STORED);
                sentinel.setSize(0);
                sentinel.setCompressedSize(0);
                sentinel.setCrc(0);
                out.putNextEntry(sentinel);
                out.closeEntry();
            }
            if (trailingEntry!=null) {
                CRC32 crc=new CRC32();
                byte[] bytes="extra".getBytes(StandardCharsets.UTF_8);
                crc.update(bytes);
                ZipEntry extra=new ZipEntry(trailingEntry);
                extra.setMethod(ZipEntry.STORED);
                extra.setSize(bytes.length);
                extra.setCompressedSize(bytes.length);
                extra.setCrc(crc.getValue());
                out.putNextEntry(extra);
                out.write(bytes);
                out.closeEntry();
            }
        }
    }
}
