package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.media.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class Feedback52Test {
 @Test public void ratingCoversPersistAndFallBackAfterAnImageChangesRating()throws Exception{
  MediaBrowseTest f=new MediaBrowseTest();f.setup();
  for(long id:new long[]{f.first,f.second}){
   Models.MediaItem media=f.db.getMedia(id);
   File image=new File(f.c.getCacheDir(),media.name);
   Files.write(image.toPath(),new byte[]{(byte)id,2,3,4});
   f.db.getWritableDatabase().execSQL("UPDATE media SET uri=?,path=?,size=?,date_modified=? WHERE id=?",
           new Object[]{android.net.Uri.fromFile(image).toString(),image.getAbsolutePath(),image.length(),image.lastModified(),id});
  }
  f.db.setRating(f.first,3);
  LibraryQuery q=LibraryQuery.parse(RatingBrowser.query(3).json());
  assertEquals(3,q.ratingBucket);
  assertNotNull(CategoryCovers.currentAction(q));
  assertEquals("设置为评级的缩略图",SelectionActions.coverLabel(q));
  CategoryCovers.rating(f.db,3,f.first);
  try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",5)).setup()){
   SettingsLayoutTest.settle();
   RatingBrowser browser=(RatingBrowser)f.field(h.get(),"ratingBrowser");
   assertEquals(f.db.getMedia(f.first).uri,browser.rows.stream().filter(row->row.id==3).findFirst().get().coverUri);
   f.db.setRating(f.first,4);
   browser.reload();
   SettingsLayoutTest.settle();
   assertNull(browser.rows.stream().filter(row->row.id==3).findFirst().get().coverUri);
  }
  assertThrows(IllegalArgumentException.class,()->CategoryCovers.rating(f.db,3,f.first));
  File zip=File.createTempFile("rating52",".zip",f.c.getCacheDir());
  android.net.Uri archive=android.net.Uri.fromFile(zip);
  LibraryBackup.export(f.c,archive,false);
  f.db.getWritableDatabase().delete("library_settings","key LIKE 'ratingCover:%'",null);
  LibraryBackup.restore(f.c,LibraryBackup.inspect(f.c,archive));
  try(android.database.Cursor c=f.db.getReadableDatabase().rawQuery("SELECT value FROM library_settings WHERE key='ratingCover:3'",null)){
   assertTrue(c.moveToFirst());
   assertEquals(f.first,c.getLong(0));
  }
 }
 @Test public void selectionMenuHasEditThirdSaveOnBarAndRatingPopupAnchored()throws Exception{MediaBrowseTest f=new MediaBrowseTest();f.setup();try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){Activity a=h.get();LinearLayout bar=SelectionUi.bar(a,()->Collections.singletonList(f.first),()->RatingBrowser.query(0),()->{});a.setContentView(bar);assertEquals(7,bar.getChildCount());assertNotNull(bar.findViewById(R.id.btnAddAlbum));assertNotNull(bar.findViewById(R.id.btnViewerSave));PopupMenu m=SelectionActions.show(a,bar,Collections.singletonList(f.first),RatingBrowser.query(0),()->{});assertEquals("裁剪",m.getMenu().findItem(9).getTitle());assertEquals("旋转",m.getMenu().findItem(14).getTitle());assertNull(m.getMenu().findItem(4));assertTrue(m.getMenu().findItem(6).isEnabled());bar.findViewById(R.id.btnRating).performClick();PopupMenu ratings=ShadowPopupMenu.getLatestPopupMenu();assertEquals(bar.findViewById(R.id.btnRating),org.robolectric.util.ReflectionHelpers.getField(ratings,"mAnchor"));assertEquals("清除评级",ratings.getMenu().getItem(0).getTitle());}}
 @Test public void videoKeepsLowSystemMediaVolumeAndPausesWhenOutputDisconnects()throws Exception{MediaBrowseTest f=new MediaBrowseTest();f.setup();Models.MediaItem item=f.db.getMedia(f.first);item.uri="content://test/video52";item.video=true;item.mime="video/mp4";long id=f.db.upsertMedia(item);AudioManager audio=f.c.getSystemService(AudioManager.class);audio.setStreamVolume(AudioManager.STREAM_MUSIC,1,0);List<FakeMedia3Player> fakes=new ArrayList<>();try(AutoCloseable ignored=FakeMedia3Player.install(fakes);ActivityController<ViewerActivity> h=Robolectric.buildActivity(ViewerActivity.class,new Intent(f.c,ViewerActivity.class).putExtra("ids",new long[]{id})).setup()){ViewerActivity a=h.get();VideoPlayer p=org.robolectric.util.ReflectionHelpers.getField(a,"videoPlayer");assertEquals(AudioManager.STREAM_MUSIC,a.getVolumeControlStream());FakeMedia3Player.last(fakes).prepareReady(60000);p.center.performClick();assertTrue(p.isPlaying());assertEquals(1,audio.getStreamVolume(AudioManager.STREAM_MUSIC));p.noisy.onReceive(a,new Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY));assertFalse(p.isPlaying());assertFalse(p.focusHeld);p.toggle.performClick();assertTrue(p.isPlaying());p.focusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);assertFalse(p.isPlaying());assertEquals(1,audio.getStreamVolume(AudioManager.STREAM_MUSIC));}}
 @Test public void originalImageTimestampAndBytesSurviveSaveImportCopyMoveAndRename()throws Exception{Feedback49Test f=new Feedback49Test();f.setup();Models.MediaItem m=f.media("timestamp.jpg");File image=new File(m.path);long time=1600000000000L;assertTrue(image.setLastModified(time));byte[] bytes=Files.readAllBytes(image.toPath());f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=? WHERE id=?",new Object[]{time,m.id});f.db.setRating(m.id,4);SidecarManager writer=new SidecarManager(f.c,f.db);assertTrue(writer.exportById(m.id));assertTrue(writer.importSidecar(f.db.getMedia(m.id),true));assertEquals(time,image.lastModified());assertArrayEquals(bytes,Files.readAllBytes(image.toPath()));Models.MediaItem copy=new FileOperations(f.c).transfer(f.db.getMedia(m.id),new StorageAccess.Ref(null,f.target()),m.name,false,false,null);assertEquals(time,new File(copy.path).lastModified());assertEquals(time,copy.dateModified);Models.MediaItem moved=new FileOperations(f.c).transfer(f.db.getMedia(m.id),new StorageAccess.Ref(null,f.target()),"renamed.jpg",true,false,null);assertEquals(time,new File(moved.path).lastModified());assertEquals(time,moved.dateModified);assertArrayEquals(bytes,Files.readAllBytes(new File(moved.path).toPath()));f.db.setRating(m.id,2);assertTrue(writer.exportById(m.id));assertEquals(time,new File(moved.path).lastModified());assertEquals(time,f.db.getMedia(m.id).dateModified);}
}
