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
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,shadows={Feedback38Test.FolderEnvironment.class,GalleryScanUiTest.MediaState.class})
public class ImageScopeArchiveTest {
    private final Migration58Test files=new Migration58Test();
    private AppDatabase library;
    private SQLiteDatabase db;
    private static final String OLD="primary|Pictures/Old";

    @Before public void setup() throws Exception {
        files.setup();
        library=files.f.db;
        db=library.getWritableDatabase();
    }

    private static LibraryQuery folder(String path){
        LibraryQuery result=new LibraryQuery();
        result.mode="folder";
        result.folder=path;
        result.descendants=true;
        return result;
    }

    @Test public void renameTouchesOnlyOwnedRoutesAndRetiresOldRecognitionToken()throws Exception{
        var original=new JSONObject().put("oldVolume","primary").put("oldRelative","Pictures/Old/Sub/")
                .put("oldName","[123] 春天.jpg").put("oldPath",new File(files.root,"Pictures/Old/Sub/[123] 春天.jpg").getAbsolutePath())
                .put("other","[123] 春天.jpg").put("comment","Pictures/Old");
        var remote=new JSONObject(original.toString()).put("oldVolume","card").put("oldPath","/storage/card/Pictures/Old/Sub/[123] 春天.jpg");
        for(var row:List.of(original,remote))db.execSQL("INSERT INTO file_journal(operation,status,payload) VALUES('TRASH','COMPLETE',?)",new Object[]{row.toString()});
        var key=OLD+"/Sub";
        var request=AssistEngine.HARUKA.request(AssistScanService.scope(folder(key).json(),17));
        var tasks=new ModelTasks(library);
        tasks.start(ModelTasks.RECOGNITION,"before-rename",request);
        long id=tasks.latest(ModelTasks.RECOGNITION).id;
        FolderOps.rename(files.f.c,OLD,"New %_");
        try(var rows=db.rawQuery("SELECT payload FROM file_journal WHERE operation='TRASH' ORDER BY id",null)){
            assertTrue(rows.moveToFirst());
            JSONObject migrated=new JSONObject(rows.getString(0));
            assertEquals("[123] 春天.jpg",migrated.getString("oldName"));
            assertEquals("[123] 春天.jpg",migrated.getString("other"));
            assertEquals("Pictures/Old",migrated.getString("comment"));
            assertEquals("Pictures/New %_/Sub/",migrated.getString("oldRelative"));
            assertTrue(rows.moveToNext());
            assertEquals(remote.toString(),rows.getString(0));
        }
        var renewed=tasks.latest(ModelTasks.RECOGNITION);
        assertEquals(id,renewed.id);
        assertNotEquals("before-rename",renewed.token);
        assertNull(tasks.attempt(ModelTasks.RECOGNITION,"before-rename"));
        var selection=new JSONObject(AssistEngine.payload(renewed.scope));
        assertEquals(17,selection.getLong("tag"));
        assertEquals("primary|Pictures/New %_/Sub",LibraryQuery.parse(selection.getString("query")).folder);
        assertTrue(LibraryQuery.parse(selection.getString("query")).descendants);
        db.execSQL("INSERT INTO media(uri,name,volume,folder_key,relative_path,mime) VALUES"
                +"('file:///old/again.jpg','again.jpg','primary','Pictures/Old/Sub','Pictures/Old/Sub/','image/jpeg'),"
                +"('file:///new/keep.jpg','keep.jpg','primary','Pictures/New %_/Sub','Pictures/New %_/Sub/','image/jpeg')");
        var current=ImageScope.task(library,selection.getString("query"));
        var data=current.where(library);
        try(var hits=db.rawQuery("SELECT m.name FROM media m WHERE m.name IN('again.jpg','keep.jpg') AND ("
                +data.where+")",data.args.toArray(new String[0]))){
            assertEquals(1,hits.getCount());
            assertTrue(hits.moveToFirst());
            assertEquals("keep.jpg",hits.getString(0));
        }
    }

    @Test public void renameRewritesOnlyWholePathSegmentsOnSameVolume() throws Exception {
        ImageScope.saveSearch(library,folder(OLD+"/子目录"));
        ImageScope.saveStack(library,ImageScope.stack(true,List.of(OLD,OLD+"2","sd|Pictures/Old")));
        FolderOps.rename(files.f.c,OLD,"New %_");
        var stack=ImageScope.loadStack(library);
        assertTrue(ImageScope.excluded(stack));
        assertEquals(List.of("primary|Pictures/New %_",OLD+"2","sd|Pictures/Old"),ImageScope.folders(stack));
        assertEquals("primary|Pictures/New %_/子目录",ImageScope.loadSearch(library).folder);
    }

    @Test public void directoryMigrationWithoutFeaturesIsStagedAndAtomic() throws Exception {
        files.prepare();
        ImageScope.saveSearch(library,folder(OLD));
        ImageScope.saveStack(library,ImageScope.stack(true,List.of(OLD+"/差分","primary|DCIM")));
        long member=files.item.id;
        PictureBookmarks.apply(library,PictureBookmarks.scope(files.f.c),List.of(member),null,true);
        File archive=files.archive("before-move");
        PictureBookmarks.apply(library,PictureBookmarks.scope(files.f.c),List.of(member),null,false);
        files.move("Download/Moved");
        ImageScope.saveSearch(library,new LibraryQuery());
        ImageScope.saveStack(library,new LibraryQuery());
        JSONObject stage=LibraryBackup.inspect(files.f.c,Uri.fromFile(archive));
        try{
            assertFalse(stage.getBoolean("imageSearchIndexIncluded"));
            FolderMigration.apply(files.f.c,stage,files.root);
            BackupMedia.resolve(files.f.c,stage,null);
            assertTrue(ImageScope.folders(ImageScope.loadStack(library)).isEmpty());
            assertEquals("filter",ImageScope.loadSearch(library).mode);
            db.execSQL("CREATE TRIGGER reject_restore BEFORE INSERT ON library_settings WHEN NEW.key='"
                    +ImageScope.STACK_KEY+"' BEGIN SELECT RAISE(ABORT,'restore test'); END");
            try{
                assertThrows(android.database.sqlite.SQLiteException.class,()->LibraryBackup.restore(files.f.c,stage));
                assertTrue(ImageScope.folders(ImageScope.loadStack(library)).isEmpty());
                assertEquals("filter",ImageScope.loadSearch(library).mode);
            }finally{db.execSQL("DROP TRIGGER reject_restore");}
            LibraryBackup.restore(files.f.c,stage);
            assertEquals(List.of(member),PictureBookmarks.query().ids(library));
            assertTrue(library.getMedia(member).path.contains("Moved"));
            assertEquals("primary|Download/Moved",ImageScope.loadSearch(library).folder);
            var stack=ImageScope.loadStack(library);
            assertTrue(ImageScope.excluded(stack));
            assertEquals(List.of("primary|DCIM","primary|Download/Moved/差分"),ImageScope.folders(stack));
        }finally{LibraryBackup.discardStage(files.f.c,stage);}
    }

    @Test public void partialMoveCannotSilentlyWidenAnExclusion() throws Exception {
        File item=new File(files.source,"second.jpg");
        Files.write(item.toPath(),new byte[]{1,3,5,7});
        var second=new Models.MediaItem();
        second.name=item.getName();
        second.volume="primary";
        second.uri=Uri.fromFile(item).toString();
        second.path=item.getPath();
        second.relativePath="Pictures/Old/";
        second.size=item.length();
        second.dateModified=item.lastModified();
        library.upsertMedia(second);
        ImageScope.saveStack(library,ImageScope.stack(true,List.of(OLD)));
        ImageScope.saveSearch(library,folder("primary|DCIM"));
        File archive=files.archive("split");
        File moved=new File(files.root,"Download/second.jpg");
        assertTrue(moved.getParentFile().mkdirs());
        Files.move(item.toPath(),moved.toPath());
        LibraryBackupV3Test.mediaStore(new File(files.item.path),moved);
        JSONObject stage=LibraryBackup.inspect(files.f.c,Uri.fromFile(archive));
        try{
            BackupMedia.resolve(files.f.c,stage,null);
            assertEquals(2,stage.getInt("migrationMatched"));
            LibraryBackup.restore(files.f.c,stage);
            assertThrows(IllegalArgumentException.class,()->ImageScope.loadStack(library));
            assertEquals("primary|DCIM",ImageScope.loadSearch(library).folder);
        }finally{LibraryBackup.discardStage(files.f.c,stage);}
    }

    @Test public void parentWithoutDirectMediaNeedsConsistentEvidenceAndAlbumsMustExist() throws Exception {
        LibraryQuery album=new LibraryQuery();
        album.mode="album";
        album.id=library.createAlbum("图集",null,false,null);
        db.execSQL("UPDATE albums SET name='新名称' WHERE id=?",new Object[]{album.id});
        JSONObject settings=new JSONObject()
                .put(ImageScope.STACK_KEY,ImageScope.stack(true,List.of(OLD)).json())
                .put(ImageScope.SEARCH_KEY,album.json());
        JSONObject summary=new JSONObject().put("organization",settings.toString());
        ImageScopeArchive.rewrite(db,summary,Map.of(OLD+"/A","sd|New/A",OLD+"/B","sd|New/B"));
        JSONObject mapped=new JSONObject(summary.getString("organization"));
        assertEquals(List.of("sd|New"),ImageScope.folders(ImageScope.decode(mapped.getString(ImageScope.STACK_KEY),true)));
        assertEquals(album.id,ImageScope.decode(mapped.getString(ImageScope.SEARCH_KEY),false).id);
        db.delete("albums","id=?",new String[]{""+album.id});
        summary.put("organization",settings.toString());
        ImageScopeArchive.rewrite(db,summary,Map.of(OLD+"/A","sd|New/A",OLD+"/B","sd|Other/B"));
        JSONObject invalid=new JSONObject(summary.getString("organization"));
        assertThrows(IllegalArgumentException.class,()->ImageScope.decode(invalid.getString(ImageScope.STACK_KEY),true));
        assertThrows(IllegalArgumentException.class,()->ImageScope.decode(invalid.getString(ImageScope.SEARCH_KEY),false));
    }
}
