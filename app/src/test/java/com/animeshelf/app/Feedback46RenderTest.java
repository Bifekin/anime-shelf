package com.animeshelf.app;
import com.animeshelf.app.grid.MediaRecyclerView;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class Feedback46RenderTest {
 void draw(View root,String name,int w,int h)throws Exception{SettingsLayoutTest.settle();GalleryInteractionTest.layout(root,w,h);SettingsLayoutTest.settle();GalleryInteractionTest.layout(root,w,h);Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);root.draw(new Canvas(b));File dir=new File("build/reports/feedback46-previews");dir.mkdirs();try(FileOutputStream out=new FileOutputStream(new File(dir,name+".png"))){b.compress(Bitmap.CompressFormat.PNG,100,out);}b.recycle();}
 View root(Activity a){return ((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0);}
 @Test public void renderBackupHomePreviewAndConfirmationInBothThemes()throws Exception{
  MediaBrowseTest f=new MediaBrowseTest();f.setup();File archive=File.createTempFile("albums-",".json",f.c.getCacheDir());AlbumArchive.export(f.c,Uri.fromFile(archive));for(String theme:new String[]{"dark","light"}){f.c.getSharedPreferences("display",0).edit().putString("theme",theme).commit();try(ActivityController<AlbumArchiveActivity> h=Robolectric.buildActivity(AlbumArchiveActivity.class).setup()){AlbumArchiveActivity a=h.get();draw(root(a),theme+"-album-backup",360,800);a.onActivityResult(2,-1,new Intent().setData(Uri.fromFile(archive)));a.task.future.get(15,TimeUnit.SECONDS);draw(root(a),theme+"-album-preview",360,1000);a.confirmRestore();AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();draw(dialog.getWindow().getDecorView(),theme+"-restore-confirm",328,380);dialog.dismiss();}}
 }
 @Test public void filenamesAtImageBottomKeepRatingsAndBadges()throws Exception{
  MediaBrowseTest f=new MediaBrowseTest();f.setup();try(ActivityController<Activity> h=Robolectric.buildActivity(Activity.class).setup()){Activity a=h.get();Ui.prepare(a);MediaRecyclerView grid=new MediaRecyclerView(a);grid.setMediaColumns(3);MediaAdapter adapter=new MediaAdapter(a);List<Models.MediaItem> rows=new ArrayList<>();for(int n=0;n<9;n++){Models.MediaItem m=f.db.getMedia(f.first);m.id+=n;m.name=n==0?"游戏记录_长文件名_Screenshot_20261031_123456.jpg":n==1?"海边旅行_第一天_最喜欢的一张照片.jpg":"Screenshot_20261031_"+(120000+n)+".jpg";m.rating=5-n%6;m.hasTags=m.metadataPending=m.favorite=true;m.offline=true;rows.add(m);}adapter.setItems(rows);grid.setMediaAdapter(adapter);a.setContentView(grid);LibraryQuery q=new LibraryQuery();q.grouping="none";grid.configure(q);
   f.c.getSharedPreferences("display",0).edit().putBoolean("showFilenames",true).commit();draw(grid,"filenames-three-columns",360,800);View tile=grid.getChildAt(0);TextView text=tile.findViewById(R.id.mediaFilename);assertTrue(text.getLineCount()>1);assertTrue(text.getHeight()*2<=tile.getHeight());
   assertEquals(tile.findViewById(R.id.image).getBottom(),text.getBottom());
   assertEquals(tile.getHeight(),text.getBottom());
   assertEquals(View.VISIBLE,tile.findViewById(R.id.badgeRating).getVisibility());
   assertTrue(tile.findViewById(R.id.badgeRating).getBottom()<=text.getTop());
   assertTrue(text.getText().toString().endsWith(".jpg"));
   grid.setMediaColumns(5);draw(grid,"filenames-five-columns",360,800);grid.setMediaColumns(2);draw(grid,"filenames-two-columns",360,800);
   grid.setMediaColumns(3);f.c.getSharedPreferences("display",0).edit().putBoolean("showFilenames",false).commit();adapter.notifyDataSetChanged();draw(grid,"ratings-without-filenames",360,800);tile=grid.getChildAt(0);assertEquals(View.GONE,tile.findViewById(R.id.mediaFilename).getVisibility());assertEquals(View.VISIBLE,tile.findViewById(R.id.badgeRating).getVisibility());
  }
 }
}
