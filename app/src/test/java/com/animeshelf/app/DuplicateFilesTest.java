package com.animeshelf.app;

import android.content.Intent;
import android.net.Uri;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class DuplicateFilesTest {
    @Test public void settingsOpensGroupedResultsAndRecheckIgnoresStaleHashes()throws Exception{
        LibraryDatabaseTest fixture=new LibraryDatabaseTest();
        fixture.setup();
        Models.MediaItem a=media(fixture,"duplicate-a.jpg",new byte[]{1,2});
        Models.MediaItem b=media(fixture,"duplicate-b.jpg",new byte[]{1,2});
        fixture.db.getWritableDatabase().execSQL("UPDATE media SET size=800,hash='migration-proof' WHERE id=?",new Object[]{b.id});
        media(fixture,"same-size.jpg",new byte[]{3,4});
        Models.MediaItem hidden=media(fixture,"excluded.jpg",new byte[]{1,2});
        fixture.db.getWritableDatabase().execSQL("UPDATE media SET excluded=1 WHERE id=?",new Object[]{hidden.id});
        LibraryQuery query;
        Intent launched;
        try(ActivityController<ToolsActivity> host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity activity=host.get();
            ((android.view.View)SettingsLayoutTest.text(activity.body,"查找完全相同的文件").getParent()).performClick();
            launched=Shadows.shadowOf(activity).getNextStartedActivity();
            assertEquals(GalleryActivity.class.getName(),launched.getComponent().getClassName());
            query=LibraryQuery.parse(launched.getStringExtra("query"));
            assertEquals("duplicates",query.mode);
        }
        try(ActivityController<GalleryActivity> host=Robolectric.buildActivity(GalleryActivity.class,launched).setup()){
            GalleryActivity gallery=host.get();
            MediaBrowseTest access=new MediaBrowseTest();
            java.util.concurrent.ExecutorService worker=(java.util.concurrent.ExecutorService)access.field(gallery,"io");
            worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            PagedGrid pager=(PagedGrid)access.field(gallery,"pager");
            access.drain(pager);
            assertEquals(2,pager.total);
            MediaGridView grid=gallery.findViewById(R.id.grid);
            assertEquals(android.view.View.VISIBLE,grid.getVisibility());
            assertEquals(2,grid.getAdapter().getCount());
            assertTrue(((MediaSections.Row)grid.getAdapter().getItem(0)).header);
        }
        assertEquals(Arrays.asList(a.id,b.id),query.ids(fixture.db));
        query.grouping="duplicates";
        query.sort="duplicates";
        List<MediaSections.Row> rows=MediaSections.rows(query.page(fixture.db,0,10),3,query.grouping,
                query.sort,1,MediaSections.counts(fixture.db,query),TimeZone.getDefault());
        assertEquals(2,rows.size());
        assertTrue(rows.get(0).header);
        assertEquals(2,rows.get(0).count);
        assertEquals(2,rows.get(1).end);
        Files.write(new File(b.path).toPath(),new byte[]{5,6});
        assertEquals(0,DuplicateFiles.verify(fixture.context,fixture.db,n->{}));
        assertEquals(Collections.emptyList(),query.ids(fixture.db));
        try(android.database.Cursor row=fixture.db.getReadableDatabase().rawQuery("SELECT hash FROM media WHERE id=?",
                new String[]{Long.toString(b.id)})){
            assertTrue(row.moveToFirst());assertEquals("migration-proof",row.getString(0));
        }
    }

    private Models.MediaItem media(LibraryDatabaseTest fixture,String name,byte[] data)throws Exception{
        File file=new File(fixture.context.getCacheDir(),name);
        Files.write(file.toPath(),data);
        Models.MediaItem media=new Models.MediaItem();
        media.path=file.getAbsolutePath();
        media.uri=Uri.fromFile(file).toString();
        media.name=name;
        media.size=file.length();
        media.dateModified=file.lastModified();
        media.id=fixture.db.upsertMedia(media);
        return media;
    }
}
