package com.animeshelf.app.hidden;

import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.BuildConfig;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.LocalFileMove;
import com.animeshelf.app.Models;
import com.animeshelf.app.ShareProvider;
import com.animeshelf.app.SidecarManager;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowEnvironment;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, shadows={HiddenMediaTest.LocalRename.class, HiddenMediaTest.FileStat.class},
        instrumentedPackages={"com.animeshelf.app"})
public class HiddenMediaTest {
    @Rule public TemporaryFolder temporary=new TemporaryFolder();
    private AppDatabase library;
    private SQLiteDatabase sql;
    private File root;
    private File pictures;

    @Before public void setup() throws Exception {
        Context context=RuntimeEnvironment.getApplication();
        java.lang.reflect.Field singleton=AppDatabase.class.getDeclaredField("INSTANCE");
        singleton.setAccessible(true);
        AppDatabase previous=(AppDatabase)singleton.get(null);
        if(previous!=null)previous.close();
        singleton.set(null,null);
        context.deleteDatabase("anime_shelf.db");
        java.lang.reflect.Field tasks=com.animeshelf.app.FileJobs.class.getDeclaredField("instance");
        tasks.setAccessible(true);
        android.database.sqlite.SQLiteOpenHelper oldTasks=(android.database.sqlite.SQLiteOpenHelper)tasks.get(null);
        if(oldTasks!=null)oldTasks.close();
        tasks.set(null,null);
        context.deleteDatabase("file_tasks.db");
        root=temporary.newFolder().getCanonicalFile();
        ShadowEnvironment.setExternalStorageDirectory(root.toPath());
        pictures=new File(root,"Pictures");
        assertTrue(pictures.mkdir());
        library=AppDatabase.get(context);
        sql=library.getWritableDatabase();
        if(HiddenPrefs.showHiddenInApp())HiddenRepository.toggleInAppVisibility();
    }

    @Test public void roundTripKeepsMetadataVectorsAndRestoresNewXmpBesideNumberedImage() throws Exception {
        Models.MediaItem original=image("sample.jpg",1);
        long id=original.id;
        if(BuildConfig.IMAGE_SEARCH)sql.execSQL("INSERT INTO image_search_features"
                +"(media_id,version,uri,bytes,modified,width,height,summary)"
                +" VALUES(?,?,?,?,?,?,?,?)",
                new Object[]{id,com.animeshelf.app.ImageSearchIndex.VERSION,original.uri,original.size,original.dateModified,0,0,new byte[]{5}});
        HiddenRepository repo=new HiddenRepository(library);
        assertEquals(1,repo.hideMedia(List.of(id),null,()->false).succeeded());
        Models.MediaItem hidden=library.getMedia(id);
        assertTrue(hidden.hidden);
        assertEquals(original.relativePath,hidden.relativePath);
        assertEquals(original.name,hidden.name);
        assertEquals(original.dateModified,hidden.dateModified);
        assertFalse(new File(original.path).exists());
        assertTrue(new File(root,".AnimeShelfHidden/.nomedia").isFile());
        assertEquals(0,new LibraryQuery().count(library));
        LibraryQuery query=new LibraryQuery();
        query.filter="hidden";
        assertEquals(1,query.count(library));
        assertThrows(IllegalArgumentException.class,()->ShareProvider.shareUri(library.appContext(),hidden));
        HiddenRepository.toggleInAppVisibility();
        assertEquals(1,new LibraryQuery().count(library));
        HiddenRepository.toggleInAppVisibility();
        assertEquals(0,new LibraryQuery().count(library));
        if(BuildConfig.IMAGE_SEARCH){
            try(Cursor c=sql.rawQuery("SELECT uri,summary FROM image_search_features WHERE media_id=?",new String[]{""+id})){
                assertTrue(c.moveToFirst());assertEquals(hidden.uri,c.getString(0));assertArrayEquals(new byte[]{5},c.getBlob(1));
            }
        }
        library.setRating(id,4);
        assertTrue(new SidecarManager(library.appContext(),library).exportById(id));
        File xmp=HiddenStorage.hiddenPath(root,id,".asxmp");
        byte[] annotation=Files.readAllBytes(xmp.toPath());
        Files.write(new File(original.path).toPath(),new byte[]{99});
        assertEquals(1,repo.unhideMedia(List.of(id),null,()->false).succeeded());
        Models.MediaItem visible=library.getMedia(id);
        assertFalse(visible.hidden);
        assertEquals("sample (1).jpg",visible.name);
        assertEquals(4,visible.rating);
        assertArrayEquals(new byte[]{99},Files.readAllBytes(new File(original.path).toPath()));
        assertArrayEquals(annotation,Files.readAllBytes(new File(pictures,"sample (1).xmp").toPath()));
        assertFalse(xmp.exists());
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM hidden_records",null));
    }

    @Test public void interruptedHideRollsBackOrFinishesFromVerifiedDiskState() throws Exception {
        Models.MediaItem moved=image("moved.jpg",11);
        Models.MediaItem unmoved=image("unmoved.jpg",12);
        Models.MediaItem ambiguous=image("ambiguous.jpg",13);
        File translated=journal(moved);
        journal(unmoved);
        File duplicate=journal(ambiguous);
        Files.move(new File(moved.path).toPath(),translated.toPath());
        Files.write(duplicate.toPath(),new byte[]{99});
        FileStat.device=2;
        HiddenRecovery.recover(library);
        assertTrue(library.getMedia(moved.id).hidden);
        assertFalse(library.getMedia(unmoved.id).hidden);
        assertFalse(HiddenStore.protects(sql,unmoved.id));
        assertTrue(HiddenStore.protects(sql,ambiguous.id));
        assertTrue(new File(ambiguous.path).isFile());
        assertArrayEquals(new byte[]{99},Files.readAllBytes(duplicate.toPath()));
        assertEquals(1,new LibraryQuery().count(library));
    }

    @Test public void logicalMoveAndTrashNeverPublishTheHiddenFile() throws Exception {
        Models.MediaItem original=image("private.jpg",21);
        long id=original.id;
        HiddenRepository repo=new HiddenRepository(library);
        assertEquals(1,repo.hideMedia(List.of(id),null,()->false).succeeded());
        File protectedImage=new File(library.getMedia(id).path);
        File target=new File(root,"Moved");
        assertTrue(target.mkdir());
        repo.relocateHiddenMedia(library.getMedia(id),target,"renamed.jpg");
        assertEquals(protectedImage.getPath(),library.getMedia(id).path);
        assertEquals("renamed.jpg",library.getMedia(id).name);
        assertFalse(new File(target,"renamed.jpg").exists());
        com.animeshelf.app.FileOperations files=new com.animeshelf.app.FileOperations(library.appContext());
        files.trash(library.getMedia(id),null);
        assertTrue(protectedImage.isFile());
        assertEquals(0,new LibraryQuery().count(library));
        files.restore(library.getMedia(id),null);
        assertTrue(library.getMedia(id).hidden);
        assertEquals(1,repo.unhideMedia(List.of(id),null,()->false).succeeded());
        assertTrue(new File(target,"renamed.jpg").isFile());
    }

    @Test public void bucketDistributionAndSameVolumeGuard() throws Exception {
        assertEquals("00",HiddenStorage.bucket(256));
        assertEquals("ff",HiddenStorage.bucket(511));
        assertEquals(256,java.util.stream.LongStream.range(0,256).mapToObj(HiddenStorage::bucket).distinct().count());
        File outside=temporary.newFolder();
        assertThrows(IOException.class,()->HiddenStorage.inside(root,new File(outside,"image.jpg")));
        File target=HiddenStorage.hiddenPath(root,42,".asimg");
        HiddenStorage.prepareBucket(root,target);
        HiddenStorage.prepareBucket(root,target);
        assertEquals(0,new File(root,".AnimeShelfHidden/.nomedia").length());
    }

    private Models.MediaItem image(String name,int data) throws Exception {
        File file=new File(pictures,name);
        Files.write(file.toPath(),new byte[]{(byte)data});
        Models.MediaItem m=new Models.MediaItem();
        m.name=name;
        m.path=file.getPath();
        m.uri=Uri.fromFile(file).toString();
        m.relativePath="Pictures/";
        m.mime="image/jpeg";
        m.size=file.length();
        m.dateModified=file.lastModified();
        return library.getMedia(library.upsertMedia(m));
    }

    private File journal(Models.MediaItem item) throws Exception {
        File source=new File(item.path);
        File destination=HiddenStorage.hiddenPath(root,item.id,".asimg");
        HiddenStorage.prepareBucket(root,destination);
        sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,hidden_path,"
                +"hidden_sidecar_path,volume_key,hidden_at,image_key) VALUES(?,?,?,?,?,?,?,?,?,?)",
                new Object[]{item.id,item.uri,item.path,pictures.getPath(),item.name,destination.getPath(),
                        HiddenStorage.hiddenPath(root,item.id,".asxmp").getPath(),"primary",0,HiddenStorage.identity(source)});
        return destination;
    }

    @Implements(LocalFileMove.class)
    public static class LocalRename {
        @Implementation protected static boolean move(File from,File to) throws IOException {
            Files.move(from.toPath(),to.toPath());
            return true;
        }
    }

    @Implements(Os.class)
    public static class FileStat {
        static long device=1;
        @Implementation protected static StructStat lstat(String path) throws ErrnoException {
            File file=new File(path);
            if(!file.exists())throw new ErrnoException("lstat",OsConstants.ENOENT);
            try{
                long inode=file.isDirectory()?1:1L+Integer.toUnsignedLong(Arrays.hashCode(Files.readAllBytes(file.toPath())));
                int mode=file.isDirectory()?OsConstants.S_IFDIR:OsConstants.S_IFREG;
                return new StructStat(device,inode,mode,1,0,0,0,file.length(),0,file.lastModified()/1000,0,4096,1);
            }catch(IOException error){throw new ErrnoException("lstat",OsConstants.EIO,error);}
        }
    }
}
