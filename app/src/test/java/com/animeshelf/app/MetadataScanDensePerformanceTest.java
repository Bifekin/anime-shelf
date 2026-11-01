package com.animeshelf.app;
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
public class MetadataScanDensePerformanceTest {
 @Test public void repeatedScanOfTwentyThousandPreviouslyImportedXmpFilesReadsNoContents()throws Exception{
  LibraryDatabaseTest f=new LibraryDatabaseTest();f.setup();SQLiteDatabase sql=f.db.getWritableDatabase();int count=20000;long tag=f.db.createTag("样例标签");byte[] data=XmpCodec.write(null,Collections.singletonList("样例标签"),0,false);String hash=StorageAccess.hash(data);
  sql.beginTransaction();try(SQLiteStatement media=sql.compileStatement("INSERT INTO media(uri,path,name,volume,relative_path,folder_key,sidecar_key,metadata_done,date_modified) VALUES(?,?,?,'primary','Dense/','Dense',?,1,1000)");SQLiteStatement saved=sql.compileStatement("INSERT INTO sidecar_jobs(media_id,status,baseline_hash,file_modified,file_size) VALUES(?,'SAVED',?,?,?)");SQLiteStatement tags=sql.compileStatement("INSERT INTO media_tags(media_id,tag_id,source) VALUES(?,?,'IMPORT')")){
   sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
   for(int n=1;n<=count;n++){String name="dense-"+n+".png";File image=new File(f.directory,name);assertTrue(image.createNewFile());File sidecar=new File(f.directory,SidecarManager.baseName(name)+".xmp");Files.write(sidecar.toPath(),data);media.bindString(1,"content://dense/"+n);media.bindString(2,image.getAbsolutePath());media.bindString(3,name);media.bindString(4,LibrarySchema.key("primary","Dense/",name));long id=media.executeInsert();saved.bindLong(1,id);saved.bindString(2,hash);saved.bindLong(3,sidecar.lastModified());saved.bindLong(4,sidecar.length());saved.executeInsert();tags.bindLong(1,id);tags.bindLong(2,tag);tags.executeInsert();}
   sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");sql.setTransactionSuccessful();
  }finally{sql.endTransaction();}
  MediaScanner scanner=new MediaScanner(f.context,f.db);long start=System.nanoTime();scanner.scanMetadata(new MediaScanner.Callback(){public void onProgress(int n,int total){}public void onDone(int n){}public void onError(String message){fail(message);}});long elapsed=(System.nanoTime()-start)/1000000;
  assertEquals(1,scanner.metadataDirectoryListings);assertEquals(0,scanner.metadataSidecarReads);assertEquals(count,scanner.metadata.get(SidecarManager.ScanImport.UNCHANGED).intValue());assertEquals(count,f.scalar("SELECT COUNT(*) FROM media_tags"));
  File reports=new File("build/reports/xmp-performance");reports.mkdirs();org.json.JSONObject report=new org.json.JSONObject().put("indexed_images",count).put("placeholder_image_files",count).put("xmp_files",count).put("precondition","Previously imported metadata baselines and matching tag relationships seeded into the index").put("directory_listings",scanner.metadataDirectoryListings).put("xmp_content_reads",scanner.metadataSidecarReads).put("unchanged_xmp",count).put("warm_metadata_ms",elapsed).put("environment","Local Robolectric/API34, synthetic files and seeded saved baselines; metadata phase only; not tablet timing");Files.write(new File(reports,"20000-images-20000-xmp.json").toPath(),report.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
 }
}
