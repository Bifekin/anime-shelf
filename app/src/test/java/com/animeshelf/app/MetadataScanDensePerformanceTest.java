package com.animeshelf.app;
import android.database.sqlite.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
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
  File reports=new File("build/reports/xmp-performance");reports.mkdirs();org.json.JSONObject report=new org.json.JSONObject().put("indexed_images",count).put("placeholder_image_files",count).put("xmp_files",count).put("precondition","Previously imported metadata baselines and matching tag relationships seeded into the index").put("directory_listings",scanner.metadataDirectoryListings).put("xmp_content_reads",scanner.metadataSidecarReads).put("unchanged_xmp",count).put("warm_metadata_ms",elapsed).put("environment","Local Robolectric/API34, synthetic files and seeded saved baselines; metadata phase only; not tablet timing");Files.write(new File(reports,"20000-images-20000-xmp.json").toPath(),report.toString(2).getBytes(StandardCharsets.UTF_8));
 }

 @Test public void fiveThousandInitialBulkImportAndZeroWriteSecondFullRefresh()throws Exception{
  LibraryDatabaseTest f=new LibraryDatabaseTest();f.setup();SQLiteDatabase sql=f.db.getWritableDatabase();
  final int count=5000;
  byte[][] payloads=new byte[10][];
  for(int k=0;k<payloads.length;k++){
   payloads[k]=XmpCodec.write(null,Arrays.asList("作品-"+k,"画师-"+(k%5),"通用标签"),k%6,(k&1)==0);
  }
  List<Models.MediaItem> batch=new ArrayList<>(count);
  sql.beginTransaction();
  try(SQLiteStatement media=sql.compileStatement("INSERT INTO media(uri,path,name,volume,relative_path,folder_key,sidecar_key,metadata_done,date_modified,size,scan_token) VALUES(?,?,?,'primary','Import5k/','Import5k',?,1,?,?,100)")){
   for(int n=1;n<=count;n++){
    String name="import5k-"+n+".png";
    File image=new File(f.directory,name);
    Files.write(image.toPath(),new byte[]{1,2,3,4});
    File sidecar=new File(f.directory,SidecarManager.baseName(name)+".xmp");
    Files.write(sidecar.toPath(),payloads[n%payloads.length]);
    long mtime=image.lastModified();
    long size=image.length();
    media.bindString(1,"content://import5k/"+n);
    media.bindString(2,image.getAbsolutePath());
    media.bindString(3,name);
    media.bindString(4,LibrarySchema.key("primary","Import5k/",name));
    media.bindLong(5,mtime);
    media.bindLong(6,size);
    media.executeInsert();
    if(n<=256){
     Models.MediaItem item=new Models.MediaItem();
     item.uri="content://import5k/"+n;item.path=image.getAbsolutePath();item.name=name;
     item.volume="primary";item.relativePath="Import5k/";item.dateModified=mtime;item.size=size;
     batch.add(item);
    }
   }
   sql.setTransactionSuccessful();
  }finally{sql.endTransaction();}

  MediaScanner.Callback cb=new MediaScanner.Callback(){
   public void onProgress(int n,int total){}
   public void onDone(int n){}
   public void onError(String message){fail(message);}
  };

  // 1. Initial bulk import of 5,000 XMP files (parallel pre-read/parse + batched 128-row transactions)
  MediaScanner cold=new MediaScanner(f.context,f.db);
  long t0=System.nanoTime();
  cold.scanMetadata(cb);
  long coldMs=(System.nanoTime()-t0)/1000000;
  assertEquals(1,cold.metadataDirectoryListings);
  assertEquals(count,cold.metadataSidecarReads);
  assertEquals(Integer.valueOf(count),cold.metadata.get(SidecarManager.ScanImport.IMPORTED));
  assertEquals(count*3L,f.scalar("SELECT COUNT(*) FROM media_tags"));
  assertTrue("5000 XMP initial import should commit in <= 45 batched transactions, actual="+cold.metadataWriteTransactions,
          cold.metadataWriteTransactions<=45);

  // 2. Forced full refresh (verifyAllMetadata=true) on 5,000 unchanged XMPs: MUST execute 0 sidecar_jobs writes!
  sql.execSQL("CREATE TRIGGER forbid_sidecar_job_update BEFORE UPDATE ON sidecar_jobs BEGIN SELECT RAISE(ABORT,'unexpected sidecar_jobs update'); END");
  sql.execSQL("CREATE TRIGGER forbid_sidecar_job_insert BEFORE INSERT ON sidecar_jobs BEGIN SELECT RAISE(ABORT,'unexpected sidecar_jobs insert'); END");
  sql.execSQL("CREATE TRIGGER forbid_media_update BEFORE UPDATE ON media BEGIN SELECT RAISE(ABORT,'unexpected media update'); END");
  try{
   MediaScanner forced=new MediaScanner(f.context,f.db);
   forced.verifyAllMetadata=true;
   t0=System.nanoTime();
   forced.scanMetadata(cb);
   long forcedMs=(System.nanoTime()-t0)/1000000;
   assertEquals(1,forced.metadataDirectoryListings);
   assertEquals(count,forced.metadataSidecarReads);
   assertEquals(Integer.valueOf(count),forced.metadata.get(SidecarManager.ScanImport.UNCHANGED));
   assertEquals(0L,forced.metadataWriteTransactions);

   // 3. Unchanged MediaScanner.indexBatch must execute 0 UPDATE media writes
   int indexed=forced.indexBatch(batch,System.currentTimeMillis());
   assertEquals(batch.size(),indexed);

   File reports=new File("build/reports/xmp-performance");reports.mkdirs();
   org.json.JSONObject report=new org.json.JSONObject()
           .put("xmp_files",count)
           .put("initial_bulk_import_ms",coldMs)
           .put("initial_bulk_import_txns",cold.metadataWriteTransactions)
           .put("forced_unchanged_refresh_ms",forcedMs)
           .put("forced_unchanged_refresh_txns",forced.metadataWriteTransactions);
   Files.write(new File(reports,"5000-xmp-bulk-import-v8.json").toPath(),report.toString(2).getBytes(StandardCharsets.UTF_8));
  }finally{
   sql.execSQL("DROP TRIGGER IF EXISTS forbid_sidecar_job_update");
   sql.execSQL("DROP TRIGGER IF EXISTS forbid_sidecar_job_insert");
   sql.execSQL("DROP TRIGGER IF EXISTS forbid_media_update");
  }
 }
}
