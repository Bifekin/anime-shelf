package com.animeshelf.app;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import java.io.*;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowEnvironment;
import org.robolectric.android.controller.ActivityController;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class Feedback55Test {
 @Test public void fstopEnvelopeAndNumericFavoritePreserveUnknownFields()throws Exception{
  byte[] raw=XmpCodec.write(null,Arrays.asList("标签<&","日本語"),4,true);String xml=new String(raw,StandardCharsets.UTF_8);
  assertTrue(xml.startsWith("<?xpacket begin="));assertTrue(xml.contains("fstop:favorite=\"1\""));assertTrue(xml.contains("<?xpacket end=\"w\"?>"));assertFalse(xml.contains("<?xml"));
  assertEquals(2,XmpCodec.read(raw).tags.size());raw=XmpCodec.write(raw,Collections.emptyList(),0,false);xml=new String(raw,StandardCharsets.UTF_8);assertTrue(xml.contains("fstop:favorite=\"0\""));assertEquals(xml.indexOf("<?xpacket begin"),xml.lastIndexOf("<?xpacket begin"));
 }
 @Test public void suppliedFstopSamplesRemainReadableAfterWriting()throws Exception{
  for(int n=1;n<=4;n++)try(InputStream in=getClass().getResourceAsStream("/fstop55-"+n+".xmp")){assertNotNull(in);ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[1024];int count;while((count=in.read(b))!=-1)out.write(b,0,count);XmpCodec.Data before=XmpCodec.read(out.toByteArray());byte[] written=XmpCodec.write(out.toByteArray(),before.tags,before.rating==null?0:before.rating,Boolean.TRUE.equals(before.favorite));XmpCodec.Data after=XmpCodec.read(written);assertEquals(before.tags,after.tags);assertEquals(before.favorite,after.favorite);String xml=new String(written,StandardCharsets.UTF_8);assertTrue(xml.contains("<?xpacket end=\"w\"?>"));assertFalse(xml.contains("favorite=\"True\""));}
 }
 @Test public void sameStemSharesDataAndRenameKeepsSiblingXmp()throws Exception{
  Feedback49Test f=new Feedback49Test();f.setup();Models.MediaItem jpg=f.media("shared.jpg"),png=f.media("shared.png");SidecarManager manager=new SidecarManager(f.c,f.db);f.db.setRating(jpg.id,4);assertTrue(manager.exportById(jpg.id));assertEquals(4,f.db.getMedia(png.id).rating);
  f.db.setRating(png.id,2);assertTrue(manager.exportById(png.id));assertEquals(2,f.db.getMedia(jpg.id).rating);
  byte[] original=Files.readAllBytes(f.xmp(jpg).toPath());Models.MediaItem renamed=new FileOperations(f.c).transfer(jpg,new StorageAccess.Ref(null,f.dir),"renamed.jpg",true,false,null);assertArrayEquals(original,Files.readAllBytes(f.xmp(renamed).toPath()));assertArrayEquals(original,Files.readAllBytes(f.xmp(png).toPath()));
 }
 @Test public void sharedDestinationSurvivesInterruptedCopyRecovery()throws Exception{
  Feedback49Test f=new Feedback49Test();f.setup();Models.MediaItem jpg=f.media("same.jpg"),png=f.media("same.png");SidecarManager manager=new SidecarManager(f.c,f.db);assertTrue(manager.exportById(jpg.id));File dest=f.target();new FileOperations(f.c).transfer(jpg,new StorageAccess.Ref(null,dest),jpg.name,false,false,null);byte[] shared=Files.readAllBytes(new File(dest,"same.xmp").toPath());
  FileOperations files=new FileOperations(f.c);files.checkpoint=(point,job)->{if(point.equals("COMMITTED"))throw new AssertionError("interrupted");};try{files.transfer(png,new StorageAccess.Ref(null,dest),png.name,false,false,null);fail();}catch(AssertionError expected){}assertEquals(1,new FileOperations(f.c).recover(null));assertArrayEquals(shared,Files.readAllBytes(new File(dest,"same.xmp").toPath()));assertTrue(f.xmp(png).exists());
 }
 @Test public void preparingDirectoryWritesVersionedHistoryRecord()throws Exception{
  Feedback49Test f=new Feedback49Test();f.setup();f.media("A.jpg");f.media("B.png");String result=FolderMigration.prepare(f.c,new TaskUi.Progress(null,null));assertTrue(result.contains("1"));assertTrue(FolderMigration.read(f.dir).paths.contains(f.dir.getCanonicalPath()));assertNotNull(FolderMigration.read(f.dir).id);
 }
 @Test public void duplicateMarkersRefuseAmbiguousMigration()throws Exception{
  Feedback49Test f=new Feedback49Test();f.setup();File root=f.target();for(String name:new String[]{"A","B"}){File dir=new File(root,name);assertTrue(dir.mkdir());FolderMigration.Record record=new FolderMigration.Record();record.id="00000000-0000-0000-0000-000000000001";record.paths.add("/storage/emulated/0/Pictures/Old");Files.write(new File(dir,FolderMigration.MARKER).toPath(),FolderMigration.encode(record));}try{FolderMigration.discover(root);fail();}catch(IOException expected){assertTrue(expected.getMessage().contains("多个副本"));}
 }
 @Test public void deletionAdvancesAndLastDeletionStaysOnBlackViewer()throws Exception{
  MediaBrowseTest f=new MediaBrowseTest();f.setup();long[] ids={f.first,f.second};
  try(ActivityController<ViewerActivity> h=Robolectric.buildActivity(ViewerActivity.class,new Intent(f.c,ViewerActivity.class).putExtra("ids",ids)).setup()){
   ViewerActivity a=h.get();f.db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{f.first});a.onFilesChanged();ViewerRenderingTest.settleFileUpdates(a);assertFalse(a.isFinishing());assertEquals(f.second,((Models.MediaItem)f.field(a,"media")).id);
   f.db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{f.second});a.onFilesChanged();ViewerRenderingTest.settleFileUpdates(a);assertFalse(a.isFinishing());assertNull(f.field(a,"media"));assertEquals(0,((long[])f.field(a,"ids")).length);h.recreate();assertFalse(h.get().isFinishing());
  }
 }
}
