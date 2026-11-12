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
