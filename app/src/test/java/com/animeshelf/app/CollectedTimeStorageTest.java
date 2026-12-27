package com.animeshelf.app;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import com.animeshelf.app.hidden.HiddenRepository;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.zip.ZipFile;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

/** Isolated disk and database. No user media or system-wide media collection is consulted. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,shadows={Feedback38Test.FolderEnvironment.class,GalleryScanUiTest.MediaState.class})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class CollectedTimeStorageTest {
    private static final long FIRST=1577876400123L, LATER=1704153600456L;
    private Migration58Test fixture;
    private AppDatabase db;
    private Models.MediaItem image;
    private File photo;

    @Before public void setup()throws Exception{
        fixture=new Migration58Test();
        fixture.setup();
        db=fixture.f.db;
        image=fixture.item;
        photo=new File(image.path);
    }

    @After public void close(){if(db!=null)db.close();}

    private void scan(long modified)throws Exception{
        assertTrue(photo.setLastModified(modified));
        assertEquals(1,new MediaScanner(fixture.f.c,db).indexBatch(List.of(image),123));
        image=db.getMedia(image.id);
        assertEquals(modified,image.dateModified);
    }

    @Test public void upgradeAllStatesIsAtomicAndIdempotent(){
        try(var sql=SQLiteDatabase.create(null)){
            sql.execSQL("CREATE TABLE media(id INTEGER PRIMARY KEY,date_modified INTEGER,date_taken INTEGER,"
                    +"effective_time INTEGER,date_added INTEGER,offline INTEGER,hidden INTEGER,deleted INTEGER,excluded INTEGER)");
            sql.execSQL("INSERT INTO media VALUES (1,111,NULL,0,1000,0,0,0,0),"
                    +"(2,222,999,0,1000,1,0,0,0),(3,333,0,0,1000,0,1,0,0),(4,444,9223372036854775807,0,1000,0,0,1,0),"
                    +"(5,555,0,0,1000,0,0,0,1),(6,NULL,0,777,1000,0,0,0,0),(7,-1,0,777,1000,0,0,0,0),"
                    +"(8,9223372036854775807,0,0,1000,0,0,0,0)");
            sql.beginTransaction();
            try{LibrarySchema.installMediaTimes(sql);}finally{sql.endTransaction();}
            try(var c=sql.rawQuery("SELECT * FROM media LIMIT 0",null)){assertEquals(-1,c.getColumnIndex("date_collected"));}
            LibrarySchema.installMediaTimes(sql);
            LibrarySchema.installCollectedIndex(sql);
            sql.execSQL("UPDATE media SET date_modified=700 WHERE id=1");
            LibrarySchema.installMediaTimes(sql);
            assertEquals("111,222,333,444,555,0,0,0",DatabaseUtils.stringForQuery(sql,
                    "SELECT group_concat(date_collected) FROM (SELECT date_collected FROM media ORDER BY id)",null));
            assertEquals(999,DatabaseUtils.longForQuery(sql,"SELECT effective_time FROM media WHERE id=2",null));
            assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT date_taken FROM media WHERE id=4",null));
            assertEquals(444,DatabaseUtils.longForQuery(sql,"SELECT effective_time FROM media WHERE id=4",null));
            assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT effective_time FROM media WHERE id=6",null));
            sql.execSQL("UPDATE media SET date_taken=NULL,date_modified=NULL WHERE id=2");
            assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT effective_time FROM media WHERE id=2",null));
        }
    }

    @Test public void firstReliableFileTimeWinsOverImportDateAndSubsequentRescans()throws Exception{
        assertEquals(0,db.getMedia(image.id).dateCollected);
        image.dateAdded=LATER;
        scan(FIRST);
        assertEquals(FIRST,image.dateCollected);
        scan(LATER);
        db.setRating(image.id,4);
        db.setFavorite(image.id,true);
        db.addTagToMedia(image.id,"小满","MANUAL",1);
        assertEquals(FIRST,db.getMedia(image.id).dateCollected);
        var page=new LibraryQuery().page(db,0,10);
        assertEquals(FIRST,page.stream().filter(m->m.id==image.id).findFirst().orElseThrow().dateCollected);
    }

    @Test public void providerIdentityChangesDoNotOverwriteFirstTime()throws Exception{
        image.uri="content://example/document/primary%3APictures%2FOld%2Fsample.jpg";
        image.documentParent="content://example/tree/primary%3APictures";
        image.name="provider.jpg";
        image.dateAdded=LATER;
        image.dateModified=FIRST;
        image.dateTaken=Long.MAX_VALUE;
        long id=db.upsertMedia(image);
        assertEquals(FIRST,db.getMedia(id).dateCollected);
        assertEquals(0,db.getMedia(id).dateTaken);
        image.uri="content://media/external_primary/images/media/734";
        image.dateModified=LATER;
        image.dateTaken=FIRST-100;
        assertEquals(id,db.upsertMedia(image));
        assertEquals(FIRST,image.dateCollected);
        assertEquals(FIRST,db.getMedia(id).dateCollected);
        assertEquals(FIRST-100,db.getMedia(id).dateTaken);
        image.dateTaken=0;
        assertEquals(id,db.upsertMedia(image));
        assertEquals(FIRST-100,db.getMedia(id).dateTaken);
        image.name="different.jpg";
        image.dateTaken=0;
        assertEquals(id,db.upsertMedia(image));
        assertEquals(0,db.getMedia(id).dateTaken);
    }

    @Test public void replacementIsQueuedForFreshExifWithoutInheritingTheOldCapture()throws Exception{
        image.dateTaken=FIRST-500;
        scan(FIRST);
        assertEquals(FIRST-500,image.dateTaken);
        db.getWritableDatabase().execSQL("UPDATE media SET metadata_done=1 WHERE id=?",new Object[]{image.id});
        Files.write(photo.toPath(),new byte[]{1,2,3,4,5,6});
        assertTrue(photo.setLastModified(LATER));
        var scanner=new MediaScanner(fixture.f.c,db);
        var folders=java.util.Set.of(new ScanFolder("primary","Pictures/Old"));
        assertEquals(1,new ScanDirectories(scanner).quick(folders,null));
        var replaced=db.getMedia(image.id);
        assertEquals(FIRST,replaced.dateCollected);
        assertEquals(LATER,replaced.dateModified);
        assertEquals(0,replaced.dateTaken);
        assertFalse(replaced.metadataRead);
        assertEquals(FIRST-500,MediaScanner.priorCaptureForScan(image,LATER,6,true,0));
        assertEquals(FIRST-500,MediaScanner.priorCaptureForScan(image,LATER,6,false,1));
    }

    @Test public void copyStartsNewHistoryButMoveTrashAndRestoreKeepIt()throws Exception{
        image.dateTaken=FIRST-500;
        scan(FIRST);
        db.setRating(image.id,4);
        assertTrue(new SidecarManager(fixture.f.c,db,true).exportById(image.id));
        assertEquals(FIRST-500,db.getMedia(image.id).dateTaken);
        var ops=new FileOperations(fixture.f.c);
        ops.changeModifiedTime(image,LATER,FileJobs.epoch(fixture.f.c));
        image=db.getMedia(image.id);
        assertEquals(FIRST,image.dateCollected);
        File folder=new File(fixture.root,"Pictures/Target");
        assertTrue(folder.mkdir());
        var dest=new StorageAccess.Ref(null,folder);
        var copy=ops.transfer(image,dest,"copy.jpg",false,false,null);
        assertNotEquals(image.id,copy.id);
        assertEquals(LATER,copy.dateCollected);
        var moved=ops.transfer(image,dest,"moved.jpg",true,false,null);
        assertEquals(image.id,moved.id);
        assertEquals(FIRST,moved.dateCollected);
        assertEquals(FIRST-500,moved.dateTaken);
        ops.trash(moved,null);
        assertEquals(FIRST,db.getMedia(moved.id).dateCollected);
        ops.restore(db.getMedia(moved.id),null);
        assertEquals(FIRST,db.getMedia(moved.id).dateCollected);
        assertEquals(LATER,db.getMedia(copy.id).dateCollected);
        assertEquals(FIRST-500,db.getMedia(moved.id).dateTaken);
    }

    @Test @Config(shadows={com.animeshelf.app.hidden.HiddenMediaTest.LocalRename.class,
            com.animeshelf.app.hidden.HiddenMediaTest.FileStat.class},instrumentedPackages={"com.animeshelf.app"})
    public void hiddenRoundTripKeepsCollectedTime()throws Exception{
        org.robolectric.shadows.ShadowEnvironment.setExternalStorageDirectory(fixture.root.getCanonicalFile().toPath());
        image.path=photo.getCanonicalPath();
        scan(FIRST);
        scan(LATER);
        var hidden=new HiddenRepository(db);
        var result=hidden.hideMedia(List.of(image.id),null,()->false);
        assertEquals(result.reason(),1,result.succeeded());
        assertEquals(FIRST,db.getMedia(image.id).dateCollected);
        var restored=hidden.unhideMedia(List.of(image.id),null,()->false);
        assertEquals(restored.reason(),1,restored.succeeded());
        assertEquals(FIRST,db.getMedia(image.id).dateCollected);
    }

    @Test public void v4ArchiveKeepsTimeAcrossRemapRepeatedRestoreAndRescan()throws Exception{
        scan(FIRST);
        scan(LATER);
        fixture.prepare();
        File archive=fixture.archive("collected");
        fixture.move("Download/NewFolder");
        for(int i=0;i<2;i++){
            JSONObject stage=LibraryBackup.inspect(fixture.f.c,Uri.fromFile(archive));
            try{
                FolderMigration.applyAuto(fixture.f.c,stage,null);
                assertEquals(1,stage.getInt("migrationVerified"));
                LibraryBackup.restore(fixture.f.c,stage);
                image=db.getMedia(image.id);
                assertFalse(image.offline);
                photo=new File(image.path);
                assertEquals(fixture.source.getCanonicalPath(),photo.getParentFile().getCanonicalPath());
                assertEquals(FIRST,image.dateCollected);
                scan(LATER+1000+i);
                assertEquals(FIRST,image.dateCollected);
            }finally{LibraryBackup.discardStage(fixture.f.c,stage);}
        }
    }

    @Test public void oldV4ArchiveUsesArchivedModificationBeforeFilesAreRebound()throws Exception{
        scan(FIRST);
        File current=fixture.archive("current");
        File oldDb=new File(fixture.f.dir,"previous.db");
        JSONObject manifest;
        try(ZipFile zip=new ZipFile(current)){
            Files.write(oldDb.toPath(),zip.getInputStream(zip.getEntry("library.db")).readAllBytes());
            manifest=new JSONObject(new String(zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes(),
                    StandardCharsets.UTF_8)).put("schema",37);
        }
        try(SQLiteDatabase old=SQLiteDatabase.openDatabase(oldDb.getPath(),null,SQLiteDatabase.OPEN_READWRITE)){
            // The test SQLite runtime predates DROP COLUMN. Rebuild only the isolated archive table.
            String ddl=DatabaseUtils.stringForQuery(old,"SELECT sql FROM sqlite_master WHERE name='media'",null);
            String previous=ddl.substring(ddl.indexOf('(')).replaceAll(",\\s*date_collected INTEGER NOT NULL DEFAULT 0","");
            assertFalse(previous.contains("date_collected"));
            old.execSQL("CREATE TABLE media37 "+previous);
            try(var columns=old.rawQuery("SELECT * FROM media37 LIMIT 0",null)){
                old.execSQL("INSERT INTO media37 SELECT "+String.join(",",columns.getColumnNames())+" FROM media");
            }
            old.execSQL("DROP TABLE media");
            old.execSQL("ALTER TABLE media37 RENAME TO media");
            old.setVersion(37);
        }
        File archive=new File(fixture.f.dir,"previous.zip");
        LibraryBackupV4Test.writeV4Zip(archive,manifest.toString().getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(oldDb.toPath()),true,null);
        assertTrue(photo.setLastModified(LATER));
        JSONObject stage=LibraryBackup.inspect(fixture.f.c,Uri.fromFile(archive));
        try{
            BackupMedia.resolve(fixture.f.c,stage,null);
            LibraryBackup.restore(fixture.f.c,stage);
            var restored=db.getMedia(image.id);
            assertEquals(FIRST,restored.dateCollected);
            assertEquals(LATER,restored.dateModified);
        }finally{LibraryBackup.discardStage(fixture.f.c,stage);}
    }
}
