package com.animeshelf.app;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, shadows={Feedback38Test.FolderEnvironment.class, GalleryScanUiTest.MediaState.class})
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class BackupMediaWindowTest {
    @Test public void resolveAcrossWindowsPreservesEveryOriginalIdentity() throws Exception {
        Migration58Test fixture=new Migration58Test();
        fixture.setup();
        var f=fixture.f;
        int count=2305;
        long base=3_000_000_000L, modified=1_700_000_000_000L;
        byte[] data={2,3,5,7};
        String digest=StorageAccess.hash(data);
        SQLiteDatabase db=f.db.getWritableDatabase();
        db.beginTransaction();
        try(var insert=db.compileStatement("INSERT INTO media(id,uri,volume,folder_key,name,size,date_modified,path,hash,relative_path,scan_token)"
                +" VALUES(?,?,'primary','Pictures/Old',?,4,?,?,?,?,0)")){
            // Force multiple CursorWindows even after reducing the relative path to a flag.
            // Only rows already requiring strict digest verification use long historical paths.
            String padding="abc/".repeat(768);
            for(int i=0;i<count;i++){
                File file=new File(fixture.source,"file"+i+".jpg");
                Files.write(file.toPath(),data);
                Files.setLastModifiedTime(file.toPath(),FileTime.fromMillis(modified));
                insert.bindLong(1,base+2L*i);
                insert.bindString(2,Uri.fromFile(file).toString());
                insert.bindString(3,file.getName());
                insert.bindLong(4,i%3==0?modified-5000:modified);
                insert.bindString(5,i%3==0?padding+file.getName():file.getAbsolutePath());
                insert.bindString(6,digest);
                insert.bindString(7,"Pictures/Old/");
                insert.executeInsert();
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}

        File archive=fixture.archive("multi-window");
        JSONObject backup=LibraryBackup.restoreFromArchive(f.c,Uri.fromFile(archive),false,new TaskUi.Progress(null,null));
        assertEquals(0,backup.getInt("migrationMissing"));
        assertEquals(count+1,backup.getInt("migrationVerified"));
        assertTrue(backup.getInt("strictHashChecked")>=count/3);
        assertTrue(backup.getInt("fastPathMatched")>=count/2);
        assertRestored(db,base,count,"Pictures/Old/",digest);

        // Reuse the same archive after a directory move. This must traverse all hash
        // batches and resolve by name, size and digest without a migration marker.
        File moved=new File(fixture.root,"Pictures/Moved");
        assertTrue(fixture.source.renameTo(moved));
        LibraryBackupV3Test.mediaStore(java.util.Objects.requireNonNull(moved.listFiles()));
        JSONObject remapped=LibraryBackup.restoreFromArchive(f.c,Uri.fromFile(archive),false,new TaskUi.Progress(null,null));
        assertEquals(0,remapped.getInt("migrationMissing"));
        assertEquals(count+1,remapped.getInt("migrationVerified"));
        assertRestored(db,base,count,"Pictures/Moved/",digest);
    }

    @Test public void folderMovesDoNotSkipRowsWhenTargetsAlreadyExist() throws Exception {
        Migration58Test fixture=new Migration58Test();
        fixture.setup();
        var db=fixture.f.db.getWritableDatabase();
        db.beginTransaction();
        try {
            for(String dir:new String[]{"Old","New"}){
                for(int i=0;i<301;i++){
                    String path="Pictures/"+dir+"/"+i;
                    db.execSQL("INSERT INTO folder_rules(volume,path,mode) VALUES('primary',?,?)",
                            new Object[]{path,dir.equals("Old")?"INCLUDE":"EXCLUDE"});
                    db.execSQL("INSERT INTO folder_covers(folder,media_id) VALUES(?,?)",
                            new Object[]{"primary|"+path,fixture.item.id});
                }
            }
            FolderMigration.rewriteScopes(db,new JSONObject(),
                    java.util.Collections.singletonMap("primary|Pictures/Old","primary|Pictures/New"));
            assertEquals(301,DatabaseUtils.queryNumEntries(db,"folder_rules","path LIKE 'Pictures/New/%' AND mode='INCLUDE'"));
            assertEquals(301,DatabaseUtils.queryNumEntries(db,"folder_covers","folder LIKE 'primary|Pictures/New/%'"));
            assertEquals(0,DatabaseUtils.queryNumEntries(db,"folder_rules","path LIKE 'Pictures/Old/%'"));
            assertEquals(0,DatabaseUtils.queryNumEntries(db,"folder_covers","folder LIKE 'primary|Pictures/Old/%'"));
        }finally{db.endTransaction();}
    }

    private static void assertRestored(SQLiteDatabase db,long base,int count,String folder,String digest) {
        assertEquals(count,DatabaseUtils.longForQuery(db,"SELECT COUNT(*) FROM media WHERE id>=? AND offline=0"
                +" AND relative_path=? AND name='file'||((id-?)/2)||'.jpg' AND hash=?",
                new String[]{""+base,folder,""+base,digest}));
    }
}
