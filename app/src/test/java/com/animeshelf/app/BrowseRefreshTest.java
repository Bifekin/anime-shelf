package com.animeshelf.app;

import android.content.Intent;
import android.os.Looper;
import com.animeshelf.app.hidden.HiddenPrefs;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class BrowseRefreshTest {
    private final MediaBrowseTest f=new MediaBrowseTest();

    @Before public void prepare()throws Exception{f.setup();}

    private int generation(PagedGrid pager)throws Exception{return (int)f.field(pager,"generation");}

    private void settle(GalleryActivity screen)throws Exception{
        TaskUi.interactionWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        TaskUi.drainAlbumReads();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        f.drain((PagedGrid)f.field(screen,"pager"));
    }

    @Test public void filenameEditsSkipLibraryRefreshAndHeaderChangesOnlyReloadOnce()throws Exception{
        Intent home=new Intent(f.c,MainActivity.class).putExtra("section",0);
        try(var host=Robolectric.buildActivity(MainActivity.class,home).setup()){
            MainActivity screen=host.get();
            PagedGrid pager=(PagedGrid)f.field(screen,"photosPager");
            f.drain(pager);
            // The home bar now hosts Shuffle. File events advance the library generation.
            int libraryBeforeEdit=(int)f.field(screen,"libraryGeneration");
            MediaBrowseUi ui=(MediaBrowseUi)f.field(screen,"browseUi");
            ui.input.setText("oth");
            ui.input.setText("other");
            f.drain(pager);
            assertEquals(1,pager.total);
            assertEquals(f.second,pager.adapter.getItem(0).id);
            assertEquals(libraryBeforeEdit,(int)f.field(screen,"libraryGeneration"));
            host.pause().stop();
            screen.getSharedPreferences("display",0).edit().putBoolean("showMediaGroupHeaders",false).commit();
            int before=generation(pager);
            host.restart().start().resume();
            assertEquals(before+1,generation(pager));
            f.drain(pager);
            assertEquals("none",pager.query.grouping);
            int previous=(int)f.field(screen,"libraryGeneration");
            f.db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id="+f.second);
            screen.onFilesChanged();
            f.drain(pager);
            assertTrue((int)f.field(screen,"libraryGeneration")>previous);
            assertEquals(0,pager.total);
        }
    }

    @Test public void newerFileEventSupersedesQueuedSearchReturnWithoutSkippingTheChange()throws Exception{
        Intent home=new Intent(f.c,MainActivity.class).putExtra("section",0);
        try(var host=Robolectric.buildActivity(MainActivity.class,home).setup()){
            MainActivity screen=host.get();
            PagedGrid pager=(PagedGrid)f.field(screen,"photosPager");
            f.drain(pager);
            String revision=BrowseIndexCache.revision(f.db);
            host.pause().stop();
            f.db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id="+f.first);
            int before=generation(pager);
            CountDownLatch release=new CountDownLatch(1);
            TaskUi.worker.submit(()->release.await(10,TimeUnit.SECONDS));
            try{
                screen.onActivityResult(5301,android.app.Activity.RESULT_OK,new Intent().putExtra("revision",revision));
                host.restart().start().resume();
                screen.onFilesChanged();
            }finally{release.countDown();}
            TaskUi.worker.submit(()->{}).get(10,TimeUnit.SECONDS);
            f.drain(pager);
            assertEquals(before+1,generation(pager));
            assertEquals(1,pager.total);
            assertEquals(f.second,pager.adapter.getItem(0).id);
        }
    }

    @Test public void stoppedChildAlbumReadsAreDiscardedAndResumeLoadsCurrentChildren()throws Exception{
        f.db.createAlbum("child",f.album,false,null);
        Intent intent=new Intent(f.c,GalleryActivity.class).putExtra("mode","album").putExtra("id",f.album);
        CountDownLatch release=new CountDownLatch(1);
        TaskUi.interactionWorker.submit(()->release.await(10,TimeUnit.SECONDS));
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
            GalleryActivity screen=host.get();
            PagedGrid pager=(PagedGrid)f.field(screen,"pager");
            for(int i=0;i<8;i++)screen.onFilesChanged();
            host.pause().stop();
            release.countDown();
            settle(screen);
            assertFalse(pager.grid.hasPrefix());
            f.db.createAlbum("next",f.album,false,null);
            screen.getSharedPreferences("display",0).edit().putBoolean("showMediaGroupHeaders",false).commit();
            host.restart().start().resume();
            settle(screen);
            assertTrue(pager.grid.hasPrefix());
            assertEquals(2,pager.total);
        }finally{release.countDown();}
    }

    @Test public void hidingMediaClearsOldPrefixEvenWithSimultaneousHeaderChange()throws Exception{
        f.db.createAlbum("visible child",f.album,false,null);
        Intent intent=new Intent(f.c,GalleryActivity.class).putExtra("mode","album").putExtra("id",f.album);
        boolean original=HiddenPrefs.showHiddenInApp();
        if(!original)ReflectionHelpers.callStaticMethod(HiddenPrefs.class,"toggle");
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
            GalleryActivity screen=host.get();
            PagedGrid pager=(PagedGrid)f.field(screen,"pager");
            settle(screen);
            assertTrue(pager.grid.hasPrefix());
            host.pause().stop();
            ReflectionHelpers.callStaticMethod(HiddenPrefs.class,"toggle");
            screen.getSharedPreferences("display",0).edit().putBoolean("showMediaGroupHeaders",false).commit();
            f.db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id="+f.first);
            host.restart().start().resume();
            assertFalse(pager.grid.hasPrefix());
            settle(screen);
            assertEquals(1,pager.total);
            assertEquals(f.second,pager.adapter.getItem(0).id);
        }finally{
            if(HiddenPrefs.showHiddenInApp()!=original)ReflectionHelpers.callStaticMethod(HiddenPrefs.class,"toggle");
        }
    }

    @Test public void largeFolderOnlyQueuesTwoBatchesAndStillReachesTheLastCover()throws Exception{
        int count=CategoryCovers.COVER_BATCH_SIZE*5+1;
        for(int i=0;i<count;i++){
            Models.MediaItem row=new Models.MediaItem();
            row.name=i+".png";
            row.uri="content://refresh/"+i;
            row.relativePath="Many/Child"+i+"/";
            f.db.upsertMedia(row);
        }
        Intent intent=new Intent(f.c,GalleryActivity.class).putExtra("mode","folder")
                .putExtra("folderPath","primary|Many").putExtra(GalleryActivity.NESTED_FOLDER,true);
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
            GalleryActivity screen=host.get();
            settle(screen);
            PagedGrid pager=(PagedGrid)f.field(screen,"pager");
            FolderPrefix prefix=(FolderPrefix)f.field(pager.grid,"prefix");
            assertEquals(count,prefix.folders.size());
            for(var row:prefix.folders)row.coverUri=null;
            var pool=TaskUi.albumReadWorker;
            CountDownLatch ready=new CountDownLatch(pool.getCorePoolSize()),release=new CountDownLatch(1);
            try{
                for(int i=0;i<pool.getCorePoolSize();i++)pool.submit(()->{
                    ready.countDown();
                    return release.await(10,TimeUnit.SECONDS);
                });
                assertTrue(ready.await(10,TimeUnit.SECONDS));
                int before=pool.getQueue().size();
                ReflectionHelpers.callInstanceMethod(screen,"refreshChildFoldersAsync",
                        from(int.class,(int)f.field(screen,"childrenGeneration")),
                        from(FolderPrefix.class,prefix),from(List.class,prefix.folders));
                assertEquals(before+2,pool.getQueue().size());
            }finally{release.countDown();}
            settle(screen);
            for(var row:prefix.folders)assertNotNull(row.path,row.coverUri);
        }
    }
}
