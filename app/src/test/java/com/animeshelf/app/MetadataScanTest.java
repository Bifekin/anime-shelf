package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MetadataScanTest {
 LibraryDatabaseTest f;AppDatabase db;Context c;
 @Before public void setup()throws Exception{f=new LibraryDatabaseTest();f.setup();db=f.db;c=f.context;}
 File sidecar(Models.MediaItem m,boolean full,String tag,int rating,boolean favorite)throws Exception{File file=new File(new File(m.path).getParentFile(),(full?m.name:SidecarManager.baseName(m.name))+".xmp");Files.write(file.toPath(),XmpCodec.write(null,Collections.singletonList(tag),rating,favorite));return file;}
 @Test public void canonicalAndFullFilenameXmpRefreshWithoutWritingImageOrSidecar()throws Exception{for(boolean full:new boolean[]{false,true}){Models.MediaItem m=f.media(full?"全名.png":"同名.jpg");File xmp=sidecar(m,full,"作品与角色",4,true);byte[] image=Files.readAllBytes(new File(m.path).toPath()),raw=Files.readAllBytes(xmp.toPath());long time=new File(m.path).lastModified();assertEquals(SidecarManager.ScanImport.IMPORTED,new SidecarManager(c,db).importForScan(m));assertEquals("作品与角色",db.getTagsForMedia(m.id).get(0).name);assertEquals(4,db.getMedia(m.id).rating);assertTrue(db.getMedia(m.id).favorite);assertEquals("SAVED",f.state(m.id));assertEquals(time,new File(m.path).lastModified());assertEquals(m.dateModified,db.getMedia(m.id).dateModified);assertArrayEquals(image,Files.readAllBytes(new File(m.path).toPath()));assertArrayEquals(raw,Files.readAllBytes(xmp.toPath()));}assertEquals(0,f.scalar("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name IN ('suggestions','templates','import_profiles','label_rules','import_staging')"));}
 @Test public void rescanRechecksContentEvenWhenImageAndSidecarTimesAndSizeStayTheSame()throws Exception{Models.MediaItem m=f.media("unchanged.png");File xmp=sidecar(m,false,"AA",3,false);SidecarManager manager=new SidecarManager(c,db);assertEquals(SidecarManager.ScanImport.IMPORTED,manager.importForScan(m));long time=xmp.lastModified(),size=xmp.length();Files.write(xmp.toPath(),XmpCodec.write(null,Collections.singletonList("BB"),4,false));assertEquals(size,xmp.length());assertTrue(xmp.setLastModified(time));assertEquals(SidecarManager.ScanImport.IMPORTED,manager.importForScan(m));assertEquals("BB",db.getTagsForMedia(m.id).get(0).name);assertEquals(4,db.getMedia(m.id).rating);assertEquals(SidecarManager.ScanImport.UNCHANGED,manager.importForScan(m));}
 @Test public void changedExternalXmpDoesNotOverwriteUnsavedLibraryChanges()throws Exception{Models.MediaItem m=f.media("conflict.png");File xmp=sidecar(m,false,"原标签",2,false);SidecarManager manager=new SidecarManager(c,db);assertEquals(SidecarManager.ScanImport.IMPORTED,manager.importForScan(m));db.addTagToMedia(m.id,"图库未保存","MANUAL",1);db.setRating(m.id,5);Files.write(xmp.toPath(),XmpCodec.write(null,Collections.singletonList("外部新标签"),1,true));byte[] raw=Files.readAllBytes(xmp.toPath());assertEquals(SidecarManager.ScanImport.CONFLICT,manager.importForScan(m));assertEquals(5,db.getMedia(m.id).rating);assertEquals(2,db.getTagsForMedia(m.id).size());assertArrayEquals(raw,Files.readAllBytes(xmp.toPath()));assertEquals("CONFLICT",f.state(m.id));}
 @Test public void missingMalformedAmbiguousAndTrashedFilesHaveDistinctOutcomes()throws Exception{SidecarManager manager=new SidecarManager(c,db);Models.MediaItem absent=f.media("absent.png");assertEquals(SidecarManager.ScanImport.NO_FILE,manager.importForScan(absent));Models.MediaItem broken=f.media("broken.png");Files.write(new File(f.directory,"broken.xmp").toPath(),"<broken>".getBytes());assertEquals(SidecarManager.ScanImport.FAILED,new SidecarManager(c,db).importForScan(broken));Models.MediaItem both=f.media("both.png");sidecar(both,false,"a",1,false);sidecar(both,true,"b",2,false);assertEquals(SidecarManager.ScanImport.CONFLICT,new SidecarManager(c,db).importForScan(both));db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{absent.id});assertEquals(SidecarManager.ScanImport.SKIPPED,manager.importForScan(absent));}
 @Test public void fullFilenameSidecarsDisambiguateImagesWithTheSameBaseName()throws Exception{Models.MediaItem jpg=f.media("shared.jpg"),png=f.media("shared.png");sidecar(jpg,true,"JPEG",1,false);sidecar(png,true,"PNG",5,true);SidecarManager manager=new SidecarManager(c,db);assertEquals(SidecarManager.ScanImport.IMPORTED,manager.importForScan(jpg));assertEquals(SidecarManager.ScanImport.IMPORTED,manager.importForScan(png));assertEquals("JPEG",db.getTagsForMedia(jpg.id).get(0).name);assertEquals("PNG",db.getTagsForMedia(png.id).get(0).name);}
 @Test public void scannerRevisitsAllPagesOfExistingImagesAndIgnoresXmlFiles()throws Exception{for(int n=1;n<=260;n++){Models.MediaItem m=f.media("page-"+n+".png");if(n==1||n==128||n==129||n==260)sidecar(m,false,"第"+n+"张",n%6,false);}Files.write(new File(f.directory,"page-2.xml").toPath(),XmpCodec.write(null,Collections.singletonList("不读取XML"),5,false));db.getWritableDatabase().execSQL("UPDATE media SET metadata_done=1");MediaScanner scanner=new MediaScanner(c,db);int[] processed={0};scanner.scanMetadata(new MediaScanner.Callback(){public void onProgress(int n,int total){processed[0]=n;}public void onDone(int n){}public void onError(String s){fail(s);}});assertEquals(260,processed[0]);assertEquals(4,scanner.metadata.get(SidecarManager.ScanImport.IMPORTED).intValue());assertEquals(256,scanner.metadata.get(SidecarManager.ScanImport.NO_FILE).intValue());assertEquals(4,f.scalar("SELECT COUNT(*) FROM media_tags"));assertTrue(scanner.metadataSummary().contains("XMP 更新 4"));}
 void text(View v,List<String> out){if(v instanceof TextView)out.add(((TextView)v).getText().toString());if(v instanceof ViewGroup)for(int n=0;n<((ViewGroup)v).getChildCount();n++)text(((ViewGroup)v).getChildAt(n),out);}
 @Test public void settingsAndBatchMenusHaveNoRetiredAnnotationFeatures()throws Exception{
     try(ActivityController<ToolsActivity> h=Robolectric.buildActivity(ToolsActivity.class).setup()){
         List<String> labels=new ArrayList<>();
         for(ToolsActivity.Page page:ToolsActivity.Page.values()){
             h.get().open(page);
             text(h.get().body,labels);
         }
         for(String label:labels)for(String retired:new String[]{"附带数据","导入预览","导入配置","标签模板","标注规则","规则预览","待确认标签","撤销最近一次标注"})assertFalse(label,label.contains(retired));
         assertFalse(labels.contains("扫描图库并读取 XMP 元数据"));
         assertFalse(labels.contains("从同名 XMP 文件刷新图库数据"));
         SettingsLayoutTest.settle();
     }
 }
 @Test public void automaticXmpReadUsesLiteralTagNamesRatherThanSearchAliases()throws Exception{Models.MediaItem m=f.media("alias.png");long current=db.createTag("新名称");SearchNameFixture.put(c,current,"旧名称");sidecar(m,false,"旧名称",3,false);db.getWritableDatabase().execSQL("UPDATE media SET metadata_done=1");MediaScanner scanner=new MediaScanner(c,db);scanner.scanMetadata(new MediaScanner.Callback(){public void onProgress(int n,int total){}public void onDone(int n){}public void onError(String s){fail(s);}});assertEquals(1,scanner.metadata.get(SidecarManager.ScanImport.IMPORTED).intValue());assertEquals("旧名称",db.getTagsForMedia(m.id).get(0).name);assertNotEquals(current,db.getTagsForMedia(m.id).get(0).id);}
 @Test public void newDatabaseAndBackupDoNotContainRetiredAuxiliaryTables()throws Exception{assertEquals(AppDatabase.DB_VERSION,db.getReadableDatabase().getVersion());for(String table:new String[]{"suggestions","templates","import_profiles","label_rules","import_staging"}){assertEquals(0,f.scalar("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='"+table+"'"));assertFalse(Arrays.asList(LibraryBackup.TABLES).contains(table));}try{LibraryOps.class.getDeclaredMethod("undo",TaskUi.Progress.class);fail("Removed annotation undo API is still present");}catch(NoSuchMethodException expected){}}

}
