package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import java.io.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class Feedback38RenderTest {
 MediaBrowseTest f;
 void settle()throws Exception{for(int n=0;n<8;n++){TaskUi.worker.submit(()->{}).get(15,TimeUnit.SECONDS);TaskUi.interactionWorker.submit(()->{}).get(15,TimeUnit.SECONDS);FolderBrowser.filterWorker.submit(()->{}).get(15,TimeUnit.SECONDS);TaskUi.drainAlbumReads();Shadows.shadowOf(Looper.getMainLooper()).idleFor(80,TimeUnit.MILLISECONDS);Thread.sleep(40);}}
 void draw(Activity a,String name)throws Exception{settle();View root=((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0);root.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(800,View.MeasureSpec.EXACTLY));root.layout(0,0,360,800);settle();Bitmap b=Bitmap.createBitmap(360,800,Bitmap.Config.ARGB_8888);root.draw(new Canvas(b));File dir=new File("build/reports/feedback38-previews");dir.mkdirs();try(FileOutputStream out=new FileOutputStream(new File(dir,name+".png"))){b.compress(Bitmap.CompressFormat.PNG,100,out);}b.recycle();}
 @Test public void renderRatingsSelectedFoldersAndReadOnlyTrash()throws Exception{f=new MediaBrowseTest();f.setup();for(int n=0;n<6;n++){Bitmap b=Bitmap.createBitmap(400,400,Bitmap.Config.ARGB_8888);Canvas canvas=new Canvas(b);Paint paint=new Paint();paint.setShader(new LinearGradient(0,0,400,400,new int[]{0xff294d78+n*0x050400,0xffa8bfd7,0xff65759d},null,Shader.TileMode.CLAMP));canvas.drawRect(0,0,400,400,paint);File file=new File(f.c.getCacheDir(),"preview"+n+".png");try(FileOutputStream out=new FileOutputStream(file)){b.compress(Bitmap.CompressFormat.PNG,100,out);}b.recycle();Models.MediaItem m=new Models.MediaItem();m.uri=Uri.fromFile(file).toString();m.path=file.getPath();m.name="示例 "+n+".png";m.relativePath="Pictures/示例 "+n+"/";m.width=m.height=400;m.id=f.db.upsertMedia(m);f.db.setRating(m.id,n);}
 try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",5)).setup()){draw(h.get(),"ratings");}
 try(ActivityController<MainActivity> h=Robolectric.buildActivity(MainActivity.class,new Intent(f.c,MainActivity.class).putExtra("section",3)).setup()){MainActivity a=h.get();settle();FolderBrowser browser=(FolderBrowser)f.field(a,"folderBrowser");browser.selection.toggle(browser.adapter.getItem(0));draw(a,"selected-folders");assertEquals(5,browser.selection.bar.getChildCount());}
 f.db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE name='示例 2.png'");LibraryQuery q=new LibraryQuery();q.filter="trash";long id=q.ids(f.db).get(0);
 try(ActivityController<ViewerActivity> h=Robolectric.buildActivity(ViewerActivity.class,new Intent(f.c,ViewerActivity.class).putExtra("query",q.json()).putExtra("ids",new long[]{id})).setup()){draw(h.get(),"trash-viewer");assertEquals(View.GONE,h.get().findViewById(R.id.btnMoreViewer).getVisibility());}
 }
}
