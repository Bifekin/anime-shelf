package com.animeshelf.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,shadows={Feedback38Test.FolderEnvironment.class,GalleryScanUiTest.MediaState.class})
public class LibraryBackupV3Test {
    Migration58Test fixture;
    Feedback49Test f;

    @Before public void setup() throws Exception {
        fixture=new Migration58Test();
        fixture.setup();
        f=fixture.f;
    }

    @Test public void markedCopiesOfIdenticalImagesKeepTheirOwnLabelsAlbumsAndPortableThumbs() throws Exception {
        Models.MediaItem a=fixture.item,b=similarCopy(a,"Pictures/Second");
        f.db.addTagToMedia(a.id,"first", "MANUAL",1);
        f.db.addTagToMedia(b.id,"second","MANUAL",1);
        long album=f.db.createAlbum("Second copy",null,false,null);
        f.db.addToAlbum(album,List.of(b.id));
        f.db.getWritableDatabase().execSQL("UPDATE albums SET cover_media_id=? WHERE id=?",new Object[]{b.id,album});
        f.db.getWritableDatabase().execSQL("INSERT INTO library_settings VALUES('folderOrder',?)",
                new Object[]{"[\"primary|Pictures/Second\",\"primary|Pictures/Old\"]"});
        f.c.getSharedPreferences("display",0).edit().putInt("ratingView",2).putInt("tagEditorGroupLayout",4).apply();
        f.c.getSharedPreferences("viewer",0).edit().putBoolean("infoVisible",true).apply();
        byte[] thumb={1,2,3};
        File cache=ThumbnailLoader.get(f.c).disk;
        Files.write(new File(cache,cacheName(a)).toPath(),thumb);

        String digest=StorageAccess.hash(Files.readAllBytes(new File(a.path).toPath()));
        ImageSearchIndex.Features features=null;
        if(BuildConfig.IMAGE_SEARCH){
            VisualFingerprint fingerprint=new VisualFingerprint(new VisualFingerprint.Frame(8,8,new int[64]));
            features=new ImageSearchIndex.Features(digest,fingerprint.summary(),fingerprint.local(),
                    new byte[6*ImageSearchIndex.DINO_DIMS],new byte[ImageSearchIndex.SSCD_DIMS]);
            assertTrue(new ImageSearchIndex(f.db).save(a,features));
            assertTrue(new ImageSearchIndex(f.db).save(b,features));
        }
        if(BuildConfig.AUTO_TAG){
            f.db.getWritableDatabase().execSQL("INSERT INTO "+AssistEngine.HARUKA.table+" VALUES(?,?,?,?,?,?,?,?,?)",
                    new Object[]{a.id,AssistEngine.HARUKA.id,a.uri,a.size,a.dateModified,a.width,a.height,digest,
                            AssistStore.pack(new byte[AssistEngine.HARUKA.outputs])});
            long tag=f.db.getTagsForMedia(b.id).get(0).id;
            f.db.getWritableDatabase().execSQL("INSERT INTO assist_mapping VALUES('blue_sky',?)",new Object[]{tag});
        }
        fixture.prepare();
        File zip=archive("full",true,true,true);
        File newA=moveCopy(fixture.source,"Download/A"),newB=moveCopy(new File(b.path).getParentFile(),"Download/B");
        f.c.getSharedPreferences("display",0).edit().putInt("ratingView",0).putString("staleOption","old").apply();
        f.c.getSharedPreferences("viewer",0).edit().putBoolean("infoVisible",false).apply();

        JSONObject stage=LibraryBackup.inspect(f.c,Uri.fromFile(zip));
        try {
            FolderMigration.apply(f.c,stage,fixture.root);
            BackupMedia.resolve(f.c,stage,null);
            LibraryBackup.restore(f.c,stage);
            assertEquals(2,stage.getInt("migrationMatched"));
            assertEquals(new File(newA,a.name).getCanonicalPath(),new File(f.db.getMedia(a.id).path).getCanonicalPath());
            assertEquals(new File(newB,b.name).getCanonicalPath(),new File(f.db.getMedia(b.id).path).getCanonicalPath());
            assertEquals("first",f.db.getTagsForMedia(a.id).get(0).name);
            assertEquals("second",f.db.getTagsForMedia(b.id).get(0).name);
            assertEquals(b.id,f.db.getAlbum(album).coverMediaId);
            assertEquals(b.id,f.db.getMediaByAlbum(album,1).get(0).id);
            assertEquals(2,f.c.getSharedPreferences("display",0).getInt("ratingView",0));
            assertEquals(4,f.c.getSharedPreferences("display",0).getInt("tagEditorGroupLayout",0));
            assertFalse(f.c.getSharedPreferences("display",0).contains("staleOption"));
            assertTrue(f.c.getSharedPreferences("viewer",0).getBoolean("infoVisible",false));
            assertArrayEquals(thumb,Files.readAllBytes(ThumbnailLoader.get(f.c).cacheFile(cacheName(f.db.getMedia(a.id))).toPath()));
            if(BuildConfig.IMAGE_SEARCH){
                assertEquals(2,stage.getInt("imageSearchIndexCount"));
                assertArrayEquals(features.dino(),new ImageSearchIndex(f.db).cached(a.id).dino());
                assertArrayEquals(features.sscd(),new ImageSearchIndex(f.db).cached(b.id).sscd());
            }
            if(BuildConfig.AUTO_TAG){
                assertEquals(1,stage.getInt("modelRecommendationCount"));
                assertNotNull(new AssistStore(f.db).cachedScore(a.id));
                assertEquals(f.db.getTagsForMedia(b.id).get(0).id,
                        f.db.getReadableDatabase().compileStatement("SELECT tag_id FROM assist_mapping WHERE feature='blue_sky'").simpleQueryForLong());
            }
        } finally { LibraryBackup.discardStage(f.c,stage); }
    }

    @Test public void ordinaryRestoreFindsUniqueMovedImagesButLeavesUnmarkedDuplicatesOffline() throws Exception {
        Models.MediaItem a=fixture.item,b=similarCopy(a,"Pictures/Second");
        File unique=new File(fixture.source,"unique.jpg");
        Files.write(unique.toPath(),new byte[]{1,2,3});
        Models.MediaItem u=register(unique,"Pictures/Old");
        File original=archive("ordinary",false,false,false);
        File destA=moveCopy(fixture.source,"Download/A"),destB=moveCopy(new File(b.path).getParentFile(),"Download/B");
        mediaStore(new File(destA,a.name),new File(destB,b.name),new File(destA,u.name));
        JSONObject stage=LibraryBackup.inspect(f.c,Uri.fromFile(original));
        try {
            BackupMedia.resolve(f.c,stage,null);
            LibraryBackup.restore(f.c,stage);
            assertEquals(1,stage.getInt("migrationMatched"));
            assertFalse(f.db.getMedia(u.id).offline);
            assertEquals("Download/A/",f.db.getMedia(u.id).relativePath);
            assertTrue(f.db.getMedia(a.id).offline);
            assertTrue(f.db.getMedia(b.id).offline);
        } finally { LibraryBackup.discardStage(f.c,stage); }
    }

    @Test public void sameFolderIgnoresCopyTimestampButRequiresIdenticalBytes() throws Exception {
        Models.MediaItem a=fixture.item,b=similarCopy(a,"Pictures/Second");
        File zip=archive("same-folder",false,false,false);
        Files.setLastModifiedTime(new File(a.path).toPath(),FileTime.fromMillis(1_750_000_001_000L));
        Files.write(new File(b.path).toPath(),new byte[]{0,2,8,1});
        JSONObject stage=LibraryBackup.inspect(f.c,Uri.fromFile(zip));
        try {
            BackupMedia.resolve(f.c,stage,null);
            LibraryBackup.restore(f.c,stage);
            assertFalse(f.db.getMedia(a.id).offline);
            assertEquals(new File(a.path).lastModified(),f.db.getMedia(a.id).dateModified);
            assertTrue(f.db.getMedia(b.id).offline);
            assertNotEquals(b.id,register(new File(b.path),"Pictures/Second").id);
        } finally { LibraryBackup.discardStage(f.c,stage); }
    }

    @Test public void missingCompletionAndLegacyV2V3ArchivesAreRejected() throws Exception {
        File current=archive("valid",false,false,false);
        File incomplete=new File(f.dir,"incomplete.zip"),legacy=new File(f.dir,"legacy.zip");
        byte[] manifestBytes, dbBytes;
        try(ZipFile zip=new ZipFile(current)){
            manifestBytes=zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes();
            dbBytes=zip.getInputStream(zip.getEntry("library.db")).readAllBytes();
        }
        try(ZipOutputStream out=new ZipOutputStream(Files.newOutputStream(incomplete.toPath()))){
            out.putNextEntry(new ZipEntry("manifest.json"));out.write(manifestBytes);out.closeEntry();
            out.putNextEntry(new ZipEntry("library.db"));out.write(dbBytes);out.closeEntry();
        }
        assertThrows(IOException.class,()->LibraryBackup.inspect(f.c,Uri.fromFile(incomplete)));
        assertNotNull(f.db.getMedia(fixture.item.id));
        writeJson(legacy,"{\"format\":\"AnimeShelf\",\"version\":2,\"schema\":24,\"tables\":{\"media\":[]}}");
        assertThrows(IOException.class,()->LibraryBackup.inspect(f.c,Uri.fromFile(legacy)));
    }

    @Test public void aLaterScanReattachesTheArchivedIndexAfterCheckingFileContents() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.IMAGE_SEARCH);
        Models.MediaItem a=fixture.item;
        ImageSearchIndex index=new ImageSearchIndex(f.db);
        File photo=new File(a.path),elsewhere=new File(f.dir,"not-yet-copied");
        String digest=StorageAccess.hash(Files.readAllBytes(photo.toPath()));
        VisualFingerprint fingerprint=new VisualFingerprint(new VisualFingerprint.Frame(8,8,new int[64]));
        ImageSearchIndex.Features feature=new ImageSearchIndex.Features(digest,fingerprint.summary(),fingerprint.local(),
                new byte[6*ImageSearchIndex.DINO_DIMS],new byte[ImageSearchIndex.SSCD_DIMS]);
        assertTrue(index.save(a,feature));
        File archive=archive("index",false,false,true);
        Files.move(photo.toPath(),elsewhere.toPath());
        JSONObject stage=LibraryBackup.inspect(f.c,Uri.fromFile(archive));
        try {
            BackupMedia.resolve(f.c,stage,null);
            LibraryBackup.restore(f.c,stage);
            assertTrue(f.db.getMedia(a.id).offline);
            assertNull(index.cached(a.id));
            Files.move(elsewhere.toPath(),photo.toPath());
            Files.setLastModifiedTime(photo.toPath(),FileTime.fromMillis(1_850_000_000_000L));
            assertEquals(a.id,register(photo,"Pictures/Old").id);
            assertArrayEquals(feature.sscd(),index.cached(a.id).sscd());
        } finally { LibraryBackup.discardStage(f.c,stage); }
    }

    private void writeJson(File file,String json)throws IOException{
        try(ZipOutputStream out=new ZipOutputStream(Files.newOutputStream(file.toPath()))){
            out.putNextEntry(new ZipEntry("library.json"));
            out.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    private File archive(String name,boolean thumbnails,boolean models,boolean search)throws Exception{
        File file=new File(f.dir,name+".zip");
        LibraryBackup.export(f.c,Uri.fromFile(file),new LibraryBackup.Options(thumbnails,models,search),null);
        return file;
    }

    private static String cacheName(Models.MediaItem image)throws Exception{
        return ThumbnailLoader.cacheName(image.uri,ThumbnailLoader.key(image.uri,320,ThumbnailLoader.mediaVersion(image),false));
    }

    private Models.MediaItem similarCopy(Models.MediaItem from,String folder)throws Exception{
        File directory=new File(fixture.root,folder);
        assertTrue(directory.mkdirs());
        File file=new File(directory,from.name);
        Files.copy(new File(from.path).toPath(),file.toPath());
        return register(file,folder);
    }

    private Models.MediaItem register(File image,String folder){
        Models.MediaItem media=new Models.MediaItem();
        media.uri=Uri.fromFile(image).toString();media.name=image.getName();media.path=image.getAbsolutePath();
        media.volume="primary";media.relativePath=folder+"/";media.size=image.length();media.dateModified=image.lastModified();
        return f.db.getMedia(f.db.upsertMedia(media));
    }

    private File moveCopy(File old,String newFolder)throws IOException{
        File result=new File(fixture.root,newFolder);
        assertTrue(result.mkdirs());
        for(File file:java.util.Objects.requireNonNull(old.listFiles())){
            File target=new File(result,file.getName());
            Files.copy(file.toPath(),target.toPath());
            Files.setLastModifiedTime(target.toPath(),FileTime.fromMillis(1_800_000_000_000L));
            Files.delete(file.toPath());
        }
        Files.delete(old.toPath());
        return result;
    }

    private void mediaStore(File... files){
        ShadowContentResolver.registerProviderInternal("media",new ContentProvider(){
            @Override public boolean onCreate(){return true;}
            @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort){
                MatrixCursor result=new MatrixCursor(projection);
                if(uri.getPath().contains("/images/")){
                    for(int i=0;i<files.length;i++){
                        File file=files[i];
                        result.addRow(new Object[]{i+1,StoragePaths.relativeDirectory("primary",file.getParentFile()),
                                file.getName(),file.length(),file.lastModified()/1000});
                    }
                }
                return result;
            }
            @Override public String getType(Uri uri){return "image/jpeg";}
            @Override public Uri insert(Uri uri,ContentValues values){return null;}
            @Override public int update(Uri uri,ContentValues values,String where,String[] args){return 0;}
            @Override public int delete(Uri uri,String where,String[] args){return 0;}
        });
    }
}
