package com.animeshelf.app;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import java.nio.file.Files;
import java.io.*;
import java.util.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class ExternalXmp54Test {
 byte[] sample()throws Exception{try(InputStream in=getClass().getResourceAsStream("/fstop54-sample.xmp")){return StorageAccess.bytes(in,16384);}}
 @Test public void sanitizedFStopSidecarParsesWithoutModification()throws Exception{byte[] raw=sample();XmpCodec.Data data=XmpCodec.read(raw);assertEquals(new LinkedHashSet<>(Arrays.asList("artist-demo","风景示例")),data.tags);assertEquals(Integer.valueOf(5),data.rating);assertEquals(Boolean.TRUE,data.favorite);}
 @Test public void scannerFindsAndImportsExactSidecarBesideAnIndexedMediaFile()throws Exception{LibraryDatabaseTest f=new LibraryDatabaseTest();f.setup();Models.MediaItem m=f.media("sample-photo.jpg");File xmp=new File(f.directory,"sample-photo.xmp");Files.write(xmp.toPath(),sample());byte[] original=Files.readAllBytes(xmp.toPath());MediaScanner scan=new MediaScanner(f.context,f.db);scan.scanMetadata(new MediaScanner.Callback(){public void onProgress(int n,int total){}public void onDone(int n){}public void onError(String message){fail(message);}});assertEquals(Integer.valueOf(1),scan.metadata.get(SidecarManager.ScanImport.IMPORTED));assertEquals(2,f.db.getTagsForMedia(m.id).size());assertEquals(5,f.db.getMedia(m.id).rating);assertTrue(f.db.getMedia(m.id).favorite);assertArrayEquals(original,Files.readAllBytes(xmp.toPath()));}
}
