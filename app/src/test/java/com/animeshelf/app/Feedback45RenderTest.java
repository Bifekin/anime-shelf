package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.media.MediaPlayer;
import android.view.*;
import android.widget.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.util.ReflectionHelpers;
import java.io.*;
import java.util.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class Feedback45RenderTest {
 View firstCard(View root){if(root.getTag() instanceof CoverCards.Holder)return root;if(root instanceof ViewGroup)for(int n=0;n<((ViewGroup)root).getChildCount();n++){View found=firstCard(((ViewGroup)root).getChildAt(n));if(found!=null)return found;}return null;}
 void draw(Activity a,String name)throws Exception{draw(a,name,360,800);}
 void draw(Activity a,String name,int width,int height)throws Exception{
  SettingsLayoutTest.settle();ViewGroup root=(ViewGroup)((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0);GalleryInteractionTest.layout(root,width,height);SettingsLayoutTest.settle();GalleryInteractionTest.layout(root,width,height);Bitmap b=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);root.draw(new Canvas(b));
  View card=firstCard(root);if(card!=null){TextView caption=((CoverCards.Holder)card.getTag()).name;Rect rect=new Rect(0,0,caption.getWidth(),caption.getHeight());root.offsetDescendantRectToMyCoords(caption,rect);int white=0;for(int y=Math.max(0,rect.top);y<Math.min(height,rect.bottom);y++)for(int x=Math.max(0,rect.left);x<Math.min(width,rect.right);x++){int pixel=b.getPixel(x,y);if(Color.red(pixel)>200&&Color.green(pixel)>150)white++;}assertTrue("First caption must actually paint, not just contain text: "+name,white>10);}
  File dir=new File("build/reports/feedback45-previews");dir.mkdirs();try(FileOutputStream out=new FileOutputStream(new File(dir,name+".png"))){b.compress(Bitmap.CompressFormat.PNG,100,out);}b.recycle();
 }
 @Test public void renderCollectionsAndFileTasks()throws Exception{
  MediaBrowseTest f=new MediaBrowseTest();f.setup();f.db.getWritableDatabase().execSQL("UPDATE albums SET name='游戏记录' WHERE id=?",new Object[]{f.album});
  String copy=FileJobs.get(f.c).create("COPY",Arrays.asList(f.first,f.second),null);List<FileJobs.Item> items=FileJobs.get(f.c).items(copy);FileJobs.get(f.c).itemState(items.get(0).id,"DONE","");FileJobs.get(f.c).itemState(items.get(1).id,"FAILED","目标目录暂不可写，请检查统一文件授权");FileJobs.get(f.c).state(copy,"PARTIAL");String move=FileJobs.get(f.c).create("MOVE",Collections.singletonList(f.first),null);FileJobs.get(f.c).state(move,"PAUSED");
  for(String theme:new String[]{"dark","light"}){
   f.c.getSharedPreferences("display",0).edit().putString("theme",theme).commit();
   try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",1)).setup()){draw(h.get(),theme+"-albums");}
   try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",5)).setup()){draw(h.get(),theme+"-ratings");}
   try(ActivityController<FileJobsActivity> h=Robolectric.buildActivity(FileJobsActivity.class).setup()){FileJobsActivity a=h.get();draw(a,theme+"-file-tasks");a.selected=copy;a.render();draw(a,theme+"-task-details");a.incomplete=true;a.render();draw(a,theme+"-task-incomplete");}
  }
 }
 @Test public void renderVideoBeforePlaybackAndSmallControlsInBothOrientations()throws Exception{
  MediaBrowseTest f=new MediaBrowseTest();f.setup();Models.MediaItem item=f.db.getMedia(f.first);item.uri="content://test/video-preview";item.video=true;item.mime="video/mp4";item.name="横屏视频示例.mp4";item.width=1920;item.height=1080;long id=f.db.upsertMedia(item);
  try(ActivityController<ViewerActivity> h=Robolectric.buildActivity(ViewerActivity.class,new Intent(f.c,ViewerActivity.class).putExtra("ids",new long[]{id})).setup()){
   ViewerActivity a=h.get();VideoPlayer p=(VideoPlayer)f.field(a,"videoPlayer");ReflectionHelpers.setField(p.video,"mVideoWidth",1920);ReflectionHelpers.setField(p.video,"mVideoHeight",1080);p.video.requestLayout();draw(a,"video-ready");
   org.robolectric.shadows.ShadowVideoView shadow=Shadows.shadowOf(p.video);shadow.setDuration(125000);MediaPlayer mp=new MediaPlayer();shadow.getOnPreparedListener().onPrepared(mp);p.center.performClick();p.video.seekTo(24000);p.setControls(true);draw(a,"video-playing");p.toggle.performClick();draw(a,"video-paused");draw(a,"video-landscape",800,360);mp.release();
  }
 }
}
