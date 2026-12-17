package com.animeshelf.app;
import android.database.sqlite.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MetadataWritePerformanceTest {
 @Test public void editTwentyThousandRecordsAndWriteFiftyRealSidecars()throws Exception{
  LibraryDatabaseTest f=new LibraryDatabaseTest();f.setup();SQLiteDatabase sql=f.db.getWritableDatabase();List<Long> ids=new ArrayList<>();List<File> images=new ArrayList<>();List<byte[]> bytes=new ArrayList<>();List<Long> times=new ArrayList<>();
  sql.beginTransaction();try(SQLiteStatement insert=sql.compileStatement("INSERT INTO media(uri,path,name,volume,relative_path,folder_key,sidecar_key,metadata_done) VALUES(?,?,?,'primary','Test/','Test',?,1)")){
   for(int n=0;n<20000;n++){String name="performance-"+n+".png";File file=new File(f.directory,name);if(n<50){byte[] data=("image-placeholder-"+n).getBytes(StandardCharsets.UTF_8);Files.write(file.toPath(),data);images.add(file);bytes.add(data);times.add(file.lastModified());}insert.bindString(1,file.toURI().toString());insert.bindString(2,file.getAbsolutePath());insert.bindString(3,name);insert.bindString(4,LibrarySchema.key("primary","Test/",name));ids.add(insert.executeInsert());}sql.setTransactionSuccessful();
  }finally{sql.endTransaction();}
  long start=System.nanoTime();TagDraft draft=TagDraft.load(f.db,ids);draft.add("共同标签一");draft.add("共同标签二");assertEquals(20000,draft.commit(f.context,null));long tagMs=(System.nanoTime()-start)/1000000;
  start=System.nanoTime();assertEquals(20000,BulkMetadataEdit.value(f.db,ids,4,null,null).changed().size());long ratingMs=(System.nanoTime()-start)/1000000;
  assertEquals(40000,f.scalar("SELECT COUNT(*) FROM media_tags"));assertEquals(20000,f.scalar("SELECT COUNT(*) FROM sidecar_jobs WHERE status='PENDING' AND revision=2"));assertEquals(0,f.scalar("SELECT COUNT(*) FROM edit_history"));
  MetadataWriteBatch first=new MetadataWriteBatch(f.context);long id=first.create(ids.subList(0,50),false).id;start=System.nanoTime();MetadataWriteBatch.Run firstDone=first.run(id,null);long firstMs=(System.nanoTime()-start)/1000000;assertEquals(50,firstDone.saved);assertEquals(1,first.directoryListings);
  BulkMetadataEdit.value(f.db,ids.subList(0,50),5,null,null);MetadataWriteBatch second=new MetadataWriteBatch(f.context);id=second.create(ids.subList(0,50),false).id;start=System.nanoTime();MetadataWriteBatch.Run secondDone=second.run(id,null);long secondMs=(System.nanoTime()-start)/1000000;assertEquals(50,secondDone.saved);assertEquals(1,second.directoryListings);
  for(int n=0;n<50;n++){assertArrayEquals(bytes.get(n),Files.readAllBytes(images.get(n).toPath()));assertEquals(times.get(n).longValue(),images.get(n).lastModified());File xmp=new File(f.directory,SidecarManager.baseName(images.get(n).getName())+".xmp");XmpCodec.Data data=XmpCodec.read(Files.readAllBytes(xmp.toPath()));assertEquals(Integer.valueOf(5),data.rating);assertEquals(2,data.tags.size());}
  JSONObject report=new JSONObject().put("indexed_records",20000).put("tags_added_per_record",2).put("tag_draft_load_and_commit_ms",tagMs).put("bulk_rating_ms",ratingMs).put("real_xmp_files_written",50).put("first_write_50_ms",firstMs).put("overwrite_50_ms",secondMs).put("directory_listings_per_write_batch",1).put("image_bytes_and_mtimes_unchanged",true).put("environment","Local Robolectric/API34; 20000 synthetic database records and 50 real placeholder files; fsync, journal, parse and readback enabled; not tablet timing");File out=new File("build/reports/xmp-performance/metadata-write.json");out.getParentFile().mkdirs();Files.write(out.toPath(),report.toString(2).getBytes(StandardCharsets.UTF_8));
 }

 @Test public void smallBatchAndLargeBulkNewAndOverwriteThroughput()throws Exception{
  LibraryDatabaseTest f=new LibraryDatabaseTest();f.setup();SQLiteDatabase sql=f.db.getWritableDatabase();
  final int smallCount=5, bulkNewCount=2000, overwriteCount=500;
  final int total=smallCount+bulkNewCount;
  List<Long> ids=new ArrayList<>(total);
  sql.beginTransaction();
  try(SQLiteStatement insert=sql.compileStatement("INSERT INTO media(uri,path,name,volume,relative_path,folder_key,sidecar_key,metadata_done) VALUES(?,?,?,'primary','Bulk/','Bulk',?,1)")){
   for(int n=0;n<total;n++){
    String name="bulk-"+n+".png";
    File file=new File(f.directory,name);
    insert.bindString(1,file.toURI().toString());
    insert.bindString(2,file.getAbsolutePath());
    insert.bindString(3,name);
    insert.bindString(4,LibrarySchema.key("primary","Bulk/",name));
    ids.add(insert.executeInsert());
   }
   sql.setTransactionSuccessful();
  }finally{sql.endTransaction();}

  // Drop a stale .part file to verify listing ignores & cleans it cleanly
  File stalePart=new File(f.directory,StorageAccess.PART_PREFIX+"stale-crash"+StorageAccess.PART_SUFFIX);
  Files.write(stalePart.toPath(),"partial".getBytes(StandardCharsets.UTF_8));
  assertTrue(stalePart.exists());

  StorageAccess.AtomicMover jvmNoReplace=new StorageAccess.AtomicMover(){
   @Override public boolean available(){return true;}
   @Override public boolean move(File source,File target)throws IOException{
    try{Files.move(source.toPath(),target.toPath());return true;}
    catch(FileAlreadyExistsException exists){throw new FileOperations.TargetConflict(target.getName());}
   }
  };

  // 1. Small batch (< 16): 5 images direct path
  List<Long> smallIds=ids.subList(0,smallCount);
  BulkMetadataEdit.value(f.db,smallIds,3,null,null);
  BulkMetadataEdit.value(f.db,smallIds,null,true,null);
  TagDraft smallDraft=TagDraft.load(f.db,smallIds);smallDraft.add("小批量标签");assertEquals(smallCount,smallDraft.commit(f.context,null));
  MetadataWriteBatch smallBatch=new MetadataWriteBatch(f.context);
  smallBatch.writer=new SidecarManager(f.context,f.db,true);
  smallBatch.writer.access.atomicMover=jvmNoReplace;
  long smallRunId=smallBatch.create(smallIds,false).id;
  long t0=System.nanoTime();
  MetadataWriteBatch.Run smallDone=smallBatch.run(smallRunId,null);
  long smallMs=(System.nanoTime()-t0)/1000000;
  assertNotNull(smallDone);
  assertEquals("COMPLETED",smallDone.status);
  assertEquals(smallCount,smallDone.saved);
  assertEquals(0,smallDone.failed);
  assertEquals(1,smallBatch.directoryListings);
  assertFalse("Stale .xmp.part file should be cleaned on directory listing",stalePart.exists());

  // 2. Large batch (>= 16): 2,000 new XMP files via .part atomic publish + chunked commits
  List<Long> bulkIds=ids.subList(smallCount,total);
  BulkMetadataEdit.value(f.db,bulkIds,4,null,null);
  TagDraft bulkDraft=TagDraft.load(f.db,bulkIds);bulkDraft.add("批量角色");bulkDraft.add("风景");assertEquals(bulkNewCount,bulkDraft.commit(f.context,null));
  MetadataWriteBatch newBatch=new MetadataWriteBatch(f.context);
  newBatch.writer=new SidecarManager(f.context,f.db,true);
  newBatch.writer.access.atomicMover=jvmNoReplace;
  long newRunId=newBatch.create(bulkIds,false).id;
  t0=System.nanoTime();
  MetadataWriteBatch.Run newDone=newBatch.run(newRunId,null);
  long new2000Ms=(System.nanoTime()-t0)/1000000;
  assertNotNull(newDone);
  assertEquals("COMPLETED",newDone.status);
  assertEquals(bulkNewCount,newDone.saved);
  assertEquals(0,newDone.failed);
  assertEquals(1,newBatch.directoryListings);
  assertTrue("2000 new XMP writes should commit in chunked transactions, actual="+newBatch.writer.sidecarJobWriteTransactions,
          newBatch.writer.sidecarJobWriteTransactions<=100);

  // 3. Large overwrite batch: 500 existing XMP files
  List<Long> overwriteIds=bulkIds.subList(0,overwriteCount);
  BulkMetadataEdit.value(f.db,overwriteIds,5,null,null);
  BulkMetadataEdit.value(f.db,overwriteIds,null,true,null);
  MetadataWriteBatch overwriteBatch=new MetadataWriteBatch(f.context);
  overwriteBatch.writer=new SidecarManager(f.context,f.db,true);
  overwriteBatch.writer.access.atomicMover=jvmNoReplace;
  long overwriteRunId=overwriteBatch.create(overwriteIds,false).id;
  t0=System.nanoTime();
  MetadataWriteBatch.Run overwriteDone=overwriteBatch.run(overwriteRunId,null);
  long overwrite500Ms=(System.nanoTime()-t0)/1000000;
  assertNotNull(overwriteDone);
  assertEquals("COMPLETED",overwriteDone.status);
  assertEquals(overwriteCount,overwriteDone.saved);
  assertEquals(0,overwriteDone.failed);
  assertEquals(1,overwriteBatch.directoryListings);
  assertTrue("500 overwrite writes should commit in chunked transactions, actual="+overwriteBatch.writer.sidecarJobWriteTransactions,
          overwriteBatch.writer.sidecarJobWriteTransactions<=30);

  // Verify no leftover .part files and valid F-Stop XMP content
  File[] partLeftovers=f.directory.listFiles((d,n)->StorageAccess.isPartFileName(n));
  assertTrue(partLeftovers==null||partLeftovers.length==0);
  File sampleOverwrite=new File(f.directory,"bulk-"+smallCount+".xmp");
  String xml=new String(Files.readAllBytes(sampleOverwrite.toPath()),StandardCharsets.UTF_8);
  assertTrue(xml.startsWith("<?xpacket begin=\"\ufeff\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n"));
  assertTrue(xml.endsWith("\n<?xpacket end=\"w\"?>"));
  assertTrue(xml.contains("xmlns:x=\"adobe:ns:meta/\""));
  assertFalse(xml.contains("ns0:"));
  XmpCodec.Data parsed=XmpCodec.read(xml.getBytes(StandardCharsets.UTF_8));
  assertEquals(Integer.valueOf(5),parsed.rating);
  assertEquals(Boolean.TRUE,parsed.favorite);
  assertEquals(new LinkedHashSet<>(Arrays.asList("批量角色","风景")),parsed.tags);

  JSONObject report=new JSONObject()
          .put("small_batch_5_ms",smallMs)
          .put("bulk_new_2000_ms",new2000Ms)
          .put("bulk_new_2000_txns",newBatch.writer.sidecarJobWriteTransactions)
          .put("bulk_overwrite_500_ms",overwrite500Ms)
          .put("bulk_overwrite_500_txns",overwriteBatch.writer.sidecarJobWriteTransactions);
  File out=new File("build/reports/xmp-performance/metadata-write-v8.json");
  out.getParentFile().mkdirs();
  Files.write(out.toPath(),report.toString(2).getBytes(StandardCharsets.UTF_8));
 }
}
