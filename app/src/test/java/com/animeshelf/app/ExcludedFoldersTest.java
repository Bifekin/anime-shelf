package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.widget.CheckBox;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.annotation.Config;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class ExcludedFoldersTest {
    LibraryDatabaseTest f;

    @Before public void setup()throws Exception{
        f=new LibraryDatabaseTest();
        f.setup();
        FolderRules.settings(f.context).edit().clear().commit();
    }

    @Test public void inclusionCannotBeReplacedByEitherExclusionAndOtherVolumesAreUntouched(){
        var sql=f.db.getWritableDatabase();
        add("primary","Art/","one.jpg");
        add("primary","Art/Sub/","two.jpg");
        add("primary","ArtBook/","three.jpg");
        add("card","Art/","four.jpg");
        sql.execSQL("INSERT INTO folder_rules(volume,path,mode) VALUES('primary','Art','include')");
        FolderRules.refresh(f.context,sql,null);
        for(boolean nested:new boolean[]{true,false}){
            assertThrows(IllegalArgumentException.class,()->FolderOps.exclude(f.context,java.util.List.of("PRIMARY|Art"),nested));
            assertEquals(1,f.scalar("SELECT count(*) FROM folder_rules WHERE mode='include'"));
            assertEquals(1,f.scalar("SELECT excluded FROM media WHERE name='three.jpg'"));
            assertEquals(0,f.scalar("SELECT excluded FROM media WHERE name='four.jpg'"));
        }
    }

    @Test public void directAndRecursiveExcludeOnlyWriteTheDelta(){
        var sql=f.db.getWritableDatabase();
        add("primary","Art/","one.jpg");
        add("primary","Art/Sub/","two.jpg");
        add("primary","ArtBook/","three.jpg");
        add("card","Art/","four.jpg");
        sql.execSQL("CREATE TABLE exclusion_writes(id INTEGER)");
        sql.execSQL("CREATE TRIGGER count_writes AFTER UPDATE OF excluded ON media BEGIN INSERT INTO exclusion_writes VALUES(NEW.id); END");
        for(boolean nested:new boolean[]{false,true,true,false}){
            FolderOps.exclude(f.context,java.util.List.of("primary|Art"),nested);
            assertEquals(f.scalar("SELECT COUNT(*) FROM media WHERE excluded=1"),f.scalar("SELECT COUNT(*) FROM exclusion_writes"));
        }
        assertEquals(2,f.scalar("SELECT COUNT(*) FROM exclusion_writes"));
        assertEquals(0,f.scalar("SELECT COUNT(*) FROM media WHERE excluded=1 AND name IN('three.jpg','four.jpg')"));
    }

    @Test public void pickerAddsRuleForOnlyTheChosenTreeAndItsChildren()throws Exception{
        add("primary","Pictures/Private/Sub/","a.jpg");
        add("primary","Pictures/Private_2/","b.jpg");
        add("sdcard","Pictures/Private/Sub/","c.jpg");
        try(ActivityController<ExcludedFoldersActivity> host=Robolectric.buildActivity(ExcludedFoldersActivity.class).setup()){
            ExcludedFoldersActivity a=host.get();
            View root=a.getWindow().getDecorView();
            View add=SettingsLayoutTest.text(root,"添加排除文件夹");
            assertNotNull(add);
            ((View)add.getParent()).performClick();
            assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE,Shadows.shadowOf(a).getNextStartedActivity().getAction());
            Uri picked=android.provider.DocumentsContract.buildTreeDocumentUri(FolderRules.STORAGE_PROVIDER,"primary:Pictures/Private");
            a.onActivityResult(1,Activity.RESULT_OK,new Intent().setData(picked));
            SettingsLayoutTest.settle();
            assertNotNull(SettingsLayoutTest.text(root,"Private"));
            assertEquals(1,f.scalar("SELECT COUNT(*) FROM media WHERE excluded=1 AND name='a.jpg'"));
            assertEquals(0,f.scalar("SELECT COUNT(*) FROM media WHERE excluded=1 AND name IN('b.jpg','c.jpg')"));
        }
    }

    @Test public void singleFileRefreshOnlyWritesWhenExclusionChanges(){
        add("primary","Pictures/","test.jpg");
        long id=f.scalar("SELECT id FROM media WHERE name='test.jpg'");
        var sql=f.db.getWritableDatabase();
        sql.execSQL("CREATE TABLE exclusion_writes(id INTEGER)");
        sql.execSQL("CREATE TRIGGER count_exclusions AFTER UPDATE OF excluded ON media"
                +" BEGIN INSERT INTO exclusion_writes VALUES(NEW.id); END");
        FolderRules.refresh(f.context,sql,id);
        assertEquals(0,f.scalar("SELECT COUNT(*) FROM exclusion_writes"));
        sql.execSQL("UPDATE media SET name='.test.jpg' WHERE id=?",new Object[]{id});
        FolderRules.refresh(f.context,sql,id);
        assertEquals(1,f.scalar("SELECT excluded FROM media WHERE id="+id));
        FolderRules.refresh(f.context,sql,id);
        assertEquals(1,f.scalar("SELECT COUNT(*) FROM exclusion_writes"));
        FolderRules.settings(f.context).edit().putBoolean(FolderRules.DOT_FILES,false).commit();
        FolderRules.refresh(f.context,sql,id);
        assertEquals(0,f.scalar("SELECT excluded FROM media WHERE id="+id));
        assertEquals(2,f.scalar("SELECT COUNT(*) FROM exclusion_writes"));
    }

    @Test public void dotDirectoryAndFileOptionsAreIndependent()throws Exception{
        add("primary","Pictures/.hidden/","inside.jpg");
        add("primary","Pictures/",".hidden.jpg");
        FolderRules.refresh(f.context,f.db.getWritableDatabase(),null);
        assertEquals(2,f.scalar("SELECT COUNT(*) FROM media WHERE excluded=1"));
        FolderRules.settings(f.context).edit().putBoolean(FolderRules.DOT_DIRECTORIES,false).commit();
        FolderRules.refresh(f.context,f.db.getWritableDatabase(),null);
        assertEquals(1,f.scalar("SELECT COUNT(*) FROM media WHERE excluded=1 AND name='.hidden.jpg'"));
        assertFalse(ScanDirectories.hidden(f.context,"Pictures/.hidden"));
        assertTrue(ScanDirectories.hidden(f.context,".animeshelf-trash"));
        try(ActivityController<ExcludedFoldersActivity> host=Robolectric.buildActivity(ExcludedFoldersActivity.class).setup()){
            View root=host.get().getWindow().getDecorView();
            assertFalse(((CheckBox)SettingsLayoutTest.text(root,"排除以「.」开头的文件夹")).isChecked());
            assertTrue(((CheckBox)SettingsLayoutTest.text(root,"排除以「.」开头的文件")).isChecked());
        }
    }

    private void add(String volume,String path,String name){
        Models.MediaItem media=new Models.MediaItem();
        media.uri="content://folder-rules/"+name;
        media.volume=volume;
        media.relativePath=path;
        media.name=name;
        f.db.upsertMedia(media);
    }
}
