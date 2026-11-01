package com.animeshelf.app;
import android.database.sqlite.*;
import java.io.*;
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
   for(int n=0;n<20000;n++){String name="performance-"+n+".png";File file=new File(f.directory,name);if(n<50){byte[] data=("image-placeholder-"+n).getBytes(java.nio.charset.StandardCharsets.UTF_8);Files.write(file.toPath(),data);images.add(file);bytes.add(data);times.add(file.lastModified());}insert.bindString(1,file.toURI().toString());insert.bindString(2,file.getAbsolutePath());insert.bindString(3,name);insert.bindString(4,LibrarySchema.key("primary","Test/",name));ids.add(insert.executeInsert());}sql.setTransactionSuccessful();
  }finally{sql.endTransaction();}
  long start=System.nanoTime();TagDraft draft=TagDraft.load(f.db,ids);draft.add("共同标签一");draft.add("共同标签二");assertEquals(20000,draft.commit(f.context,null));long tagMs=(System.nanoTime()-start)/1000000;
  start=System.nanoTime();assertEquals(20000,BulkMetadataEdit.value(f.db,ids,4,null,null));long ratingMs=(System.nanoTime()-start)/1000000;
  assertEquals(40000,f.scalar("SELECT COUNT(*) FROM media_tags"));assertEquals(20000,f.scalar("SELECT COUNT(*) FROM sidecar_jobs WHERE status='PENDING' AND revision=2"));assertEquals(0,f.scalar("SELECT COUNT(*) FROM edit_history"));
  MetadataWriteBatch first=new MetadataWriteBatch(f.context);long id=first.create(ids.subList(0,50),false).id;start=System.nanoTime();MetadataWriteBatch.Run firstDone=first.run(id,null);long firstMs=(System.nanoTime()-start)/1000000;assertEquals(50,firstDone.saved);assertEquals(1,first.directoryListings);
  BulkMetadataEdit.value(f.db,ids.subList(0,50),5,null,null);MetadataWriteBatch second=new MetadataWriteBatch(f.context);id=second.create(ids.subList(0,50),false).id;start=System.nanoTime();MetadataWriteBatch.Run secondDone=second.run(id,null);long secondMs=(System.nanoTime()-start)/1000000;assertEquals(50,secondDone.saved);assertEquals(1,second.directoryListings);
  for(int n=0;n<50;n++){assertArrayEquals(bytes.get(n),Files.readAllBytes(images.get(n).toPath()));assertEquals(times.get(n).longValue(),images.get(n).lastModified());File xmp=new File(f.directory,SidecarManager.baseName(images.get(n).getName())+".xmp");XmpCodec.Data data=XmpCodec.read(Files.readAllBytes(xmp.toPath()));assertEquals(Integer.valueOf(5),data.rating);assertEquals(2,data.tags.size());}
  JSONObject report=new JSONObject().put("indexed_records",20000).put("tags_added_per_record",2).put("tag_draft_load_and_commit_ms",tagMs).put("bulk_rating_ms",ratingMs).put("real_xmp_files_written",50).put("first_write_50_ms",firstMs).put("overwrite_50_ms",secondMs).put("directory_listings_per_write_batch",1).put("image_bytes_and_mtimes_unchanged",true).put("environment","Local Robolectric/API34; 20000 synthetic database records and 50 real placeholder files; fsync, journal, parse and readback enabled; not tablet timing");File out=new File("build/reports/xmp-performance/metadata-write.json");out.getParentFile().mkdirs();Files.write(out.toPath(),report.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
 }
}
