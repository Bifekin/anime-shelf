package com.animeshelf.app;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34})
public class RestoreReaderTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private SidecarManager manager;
    private final AtomicLong now=new AtomicLong();
    private byte[] packet;

    @Before public void open()throws Exception{
        f.setup();
        manager=new SidecarManager(f.context,f.db);
        manager.restoreReader=new RestoreSidecars(manager,now::get);
        packet=XmpCodec.write(null,List.of("插画"),3,true);
    }

    private Models.MediaItem add(String name,Path directory,boolean xmp)throws Exception{
        var image=f.media(name+".png");
        Path original=Path.of(image.path);
        if(!directory.equals(original.getParent())){
            Path moved=Files.move(original,directory.resolve(original.getFileName()));
            f.db.getWritableDatabase().execSQL("UPDATE media SET path=?,uri=?,relative_path=? WHERE id=?",
                    new Object[]{moved.toString(),moved.toUri().toString(),directory.getFileName()+"/",image.id});
        }
        if(xmp)Files.write(directory.resolve(name+".xmp"),packet);
        f.db.addTagToMedia(image.id,"暂存","MANUAL",1);
        f.db.setRating(image.id,1);
        return f.db.getMedia(image.id);
    }

    @Test public void sameDirectoryTimestampCannotAuthorizeErasureEvenInConflictBatch()throws Exception{
        for(boolean scanSnapshot:List.of(false,true)){
            var restore=new SidecarManager(f.context,f.db,scanSnapshot);
            String p=scanSnapshot?"batch":"normal";
            Path dir=f.directory.toPath();
            var first=add(p+"-warm",dir,true);
            var next=add(p+"-now",dir,false);
            var other=add(p+"-legacy",dir,false);
            var gone=add(p+"-gone",dir,false);
            var absent=add(p+"-absent",dir,false);
            FileTime clock=Files.getLastModifiedTime(dir);
            restore.acceptCurrentExternal(first.id);
            Files.write(dir.resolve(p+"-now.XmP"),packet);
            Files.setLastModifiedTime(dir,clock);
            restore.acceptCurrentExternal(next.id);
            assertEquals(3,f.db.getMedia(next.id).rating);assertEquals("插画",f.db.getTagsForMedia(next.id).get(0).name);
            Files.write(dir.resolve(other.name+".xmp"),packet);
            Files.setLastModifiedTime(dir,clock);
            assertTrue(restore.acceptCurrentExternal(other.id,true));
            assertEquals(3,f.db.getMedia(other.id).rating);
            Files.delete(Path.of(gone.path));
            Files.setLastModifiedTime(dir,clock);
            assertThrows(IOException.class,()->restore.acceptCurrentExternal(gone.id));
            assertEquals(1,f.db.getMedia(gone.id).rating);assertEquals("暂存",f.db.getTagsForMedia(gone.id).get(0).name);
            assertFalse(restore.acceptCurrentExternal(absent.id,true));
            assertEquals(1,f.db.getMedia(absent.id).rating);
            restore.acceptCurrentExternal(absent.id);
            assertEquals(0,f.db.getMedia(absent.id).rating);assertTrue(f.db.getTagsForMedia(absent.id).isEmpty());
        }
    }

    @Test public void knownOriginalIdentityMustSurviveAnAbsentSidecarRestore()throws Exception{
        Path dir=f.directory.toPath();
        var row=add("original",dir,false);
        Path source=Path.of(row.path);
        byte[] bytes=Files.readAllBytes(source);
        FileTime time=Files.getLastModifiedTime(source);
        f.db.getWritableDatabase().execSQL("UPDATE media SET hash=? WHERE id=?",
                new Object[]{StorageAccess.hash(bytes),row.id});
        byte[] replacement=bytes.clone();replacement[0]^=1;
        Files.write(source,replacement);Files.setLastModifiedTime(source,time);
        assertThrows(IOException.class,()->manager.acceptCurrentExternal(row.id));
        assertEquals(1,f.db.getMedia(row.id).rating);assertEquals("暂存",f.db.getTagsForMedia(row.id).get(0).name);
        Files.write(source,bytes);
        manager.acceptCurrentExternal(row.id);
        assertEquals(0,f.db.getMedia(row.id).rating);
    }

    @Test public void boundedDirectoryReuseStillExpiresAndDetectsChanges()throws Exception{
        List<Models.MediaItem> items=new ArrayList<>();
        for(int i=0;i<9;i++){
            Path dir=Files.createDirectory(f.directory.toPath().resolve("album"+i));
            items.add(add("p"+i,dir,true));
        }
        for(int pass=0;pass<3;pass++)for(int i=0;i<8;i++)manager.acceptCurrentExternal(items.get(i).id);
        assertEquals(8,manager.directoryListings);
        manager.acceptCurrentExternal(items.get(8).id);
        manager.acceptCurrentExternal(items.get(0).id);
        assertEquals(10,manager.directoryListings);
        now.set(2999);manager.acceptCurrentExternal(items.get(0).id);
        assertEquals(10,manager.directoryListings);
        now.set(3000);manager.acceptCurrentExternal(items.get(0).id);
        assertEquals(11,manager.directoryListings);
        Path file=Path.of(items.get(0).path).getParent().resolve("p0.xmp");
        FileTime stamp=Files.getLastModifiedTime(file);
        Files.write(file,XmpCodec.write(null,List.of("新值"),5,false));
        Files.setLastModifiedTime(file,stamp);
        manager.acceptCurrentExternal(items.get(0).id);
        assertEquals(5,f.db.getMedia(items.get(0).id).rating);
        Files.setLastModifiedTime(file.getParent(),FileTime.fromMillis(stamp.toMillis()+90000));
        manager.acceptCurrentExternal(items.get(0).id);
        assertEquals(12,manager.directoryListings);
        manager.acceptExternal(items.get(0).id,StorageAccess.hash(Files.readAllBytes(file)));
        assertEquals(13,manager.directoryListings);
    }

    @Test public void changedDuringReadInvalidatesEvenPositiveEntry()throws Exception{
        var row=add("swap",f.directory.toPath(),true);
        var reader=manager.restoreReader();
        manager.refreshLocations();
        var match=reader.find(manager.access.directory(row),row,true);
        Files.write(match.ref().file.toPath(),new byte[]{1});
        assertThrows(SidecarManager.Conflict.class,()->reader.verify(match,row,packet.length));
        assertThrows(Exception.class,()->manager.acceptCurrentExternal(row.id));
        assertEquals(2,manager.directoryListings);
        assertEquals(1,f.db.getMedia(row.id).rating);
    }

    @Test public void newSecondSpellingWithFrozenClockIsStillAConflict()throws Exception{
        var row=add("dual",f.directory.toPath(),true);
        Path dir=f.directory.toPath();
        FileTime clock=Files.getLastModifiedTime(dir);
        manager.acceptCurrentExternal(row.id);f.db.setRating(row.id,4);
        Files.write(dir.resolve("dual.png.xmp"),XmpCodec.write(null,List.of("其他"),1,false));
        Files.setLastModifiedTime(dir,clock);
        assertThrows(SidecarManager.Conflict.class,()->manager.acceptCurrentExternal(row.id));
        assertEquals(4,f.db.getMedia(row.id).rating);
    }
}
