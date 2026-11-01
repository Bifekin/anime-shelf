package com.animeshelf.app;
import android.content.*;
import android.database.sqlite.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MetadataScanPerformanceTest {
 @Test public void twentyThousandIndexedImagesReuseDirectoryAndSkipUnchangedXmp()throws Exception{
  LibraryDatabaseTest f=new LibraryDatabaseTest();f.setup();SQLiteDatabase sql=f.db.getWritableDatabase();final int count=20000,sidecars=32;File directory=f.directory;
  sql.beginTransaction();try(SQLiteStatement insert=sql.compileStatement("INSERT INTO media(uri,path,name,volume,relative_path,folder_key,sidecar_key,metadata_done,date_modified) VALUES(?,?,?,'primary','Perf/','Perf',?,1,1000)")){
   for(int n=1;n<=count;n++){String name="image-"+n+".png";File image=new File(directory,name);assertTrue(image.createNewFile());insert.bindString(1,"content://performance/"+n);insert.bindString(2,image.getAbsolutePath());insert.bindString(3,name);insert.bindString(4,LibrarySchema.key("primary","Perf/",name));insert.executeInsert();if(n<=sidecars)Files.write(new File(directory,SidecarManager.baseName(name)+".xmp").toPath(),XmpCodec.write(null,Collections.singletonList("标签 "+n),n%6,false));}
   sql.setTransactionSuccessful();
  }finally{sql.endTransaction();}
  MediaScanner.Callback cb=new MediaScanner.Callback(){public void onProgress(int n,int total){}public void onDone(int n){}public void onError(String message){fail(message);}};
  MediaScanner cold=new MediaScanner(f.context,f.db);long start=System.nanoTime();cold.scanMetadata(cb);long coldMs=(System.nanoTime()-start)/1000000;
  assertEquals(1,cold.metadataDirectoryListings);assertEquals(sidecars,cold.metadataSidecarReads);assertEquals(sidecars,cold.metadata.get(SidecarManager.ScanImport.IMPORTED).intValue());
  MediaScanner warm=new MediaScanner(f.context,f.db);start=System.nanoTime();warm.scanMetadata(cb);long warmMs=(System.nanoTime()-start)/1000000;
  assertEquals(1,warm.metadataDirectoryListings);assertEquals(0,warm.metadataSidecarReads);assertEquals(sidecars,warm.metadata.get(SidecarManager.ScanImport.UNCHANGED).intValue());assertEquals(count-sidecars,warm.metadata.get(SidecarManager.ScanImport.NO_FILE).intValue());
  MediaScanner forced=new MediaScanner(f.context,f.db);forced.verifyAllMetadata=true;start=System.nanoTime();forced.scanMetadata(cb);long forcedMs=(System.nanoTime()-start)/1000000;assertEquals(sidecars,forced.metadataSidecarReads);assertEquals(1,forced.metadataDirectoryListings);
  File reports=new File("build/reports/xmp-performance");reports.mkdirs();org.json.JSONObject report=new org.json.JSONObject().put("indexed_images",count).put("placeholder_image_files",count).put("xmp_files",sidecars).put("directory_listings_per_pass",1).put("cold_xmp_reads",cold.metadataSidecarReads).put("warm_xmp_reads",warm.metadataSidecarReads).put("forced_xmp_reads",forced.metadataSidecarReads).put("cold_metadata_ms",coldMs).put("warm_metadata_ms",warmMs).put("forced_metadata_ms",forcedMs).put("environment","Local Robolectric/API34; metadata phase only, synthetic placeholder images; not tablet timing");Files.write(new File(reports,"20000-images.json").toPath(),report.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
 }
}
