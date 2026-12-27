package com.animeshelf.app;

import static org.junit.Assert.*;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.io.File;
import java.io.FileOutputStream;
import java.time.Duration;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-night-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class GalleryQualityRenderTest {
    private final ThumbnailLoaderScaleTest fixture = new ThumbnailLoaderScaleTest();

    // Draw at source resolution. Only the real loader and tile may scale this chart.
    private static Models.MediaItem sample(Activity host,int id,int color) throws Exception {
        var m = new Models.MediaItem();
        m.id=id;
        m.width=id==1?2160:320;
        m.height=id==1?3840:320;
        m.mime="image/png";
        File file=File.createTempFile("chart"+id,".png",host.getCacheDir());
        Bitmap image=Bitmap.createBitmap(m.width,m.height,Bitmap.Config.ARGB_8888);
        try(var out=new FileOutputStream(file)){
            Canvas canvas=new Canvas(image);
            canvas.drawColor(color);
            if(id==1){
                Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
                paint.setColor(0xffd3e7fa);
                canvas.drawCircle(1080,1920,935,paint);
                paint.setColor(0xff123552);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTextSize(110);
                canvas.drawText("INK    /    01",1080,1440,paint);
                int[] lines={2,4,6,10,18};
                for(int j=0;j<lines.length;j++){
                    int start=470+250*j;
                    int w=lines[j];
                    for(int x=start;x<start+200;x+=2*w)
                        canvas.drawRect(x,1630,x+w,2050,paint);
                    paint.setTextSize(54);
                    canvas.drawText(w+" px",start+100,2170,paint);
                }
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(4);
                for(int i=0;i<18;i++)canvas.drawCircle(1080,1920,810+6*i,paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xffe76b4d);
                canvas.drawCircle(1080,2390,80,paint);
            }
            assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,out));
        } finally { image.recycle(); }
        m.uri=Uri.fromFile(file).toString();
        m.name=file.getName();
        m.size=file.length();
        m.dateModified=file.lastModified();
        return m;
    }

    private static int capture(MediaRecyclerView grid,String step,ImageView.ScaleType expectedScale) throws Exception {
        var loader=ThumbnailLoader.get(grid.getContext());
        var main=Shadows.shadowOf(Looper.getMainLooper());
        int quiet=0;
        for(int i=0;i<600&&quiet<10;i++){
            main.idleFor(Duration.ofMillis(64));
            boolean detailsIdle=loader.details.idle();
            synchronized(loader.requests){
                quiet=detailsIdle&&loader.requests.isEmpty()&&loader.pendingDeliveries.isEmpty()
                        &&loader.workers.getActiveCount()==0&&loader.diskWorkers.getActiveCount()==0
                        &&!grid.isLayoutRequested()?quiet+1:0;
            }
            Thread.sleep(10);
        }
        assertEquals(step,10,quiet);
        assertTrue(grid.isAttachedToWindow() && grid.hasWindowFocus() && grid.isShown());
        View tile=grid.findViewWithTag(1L);
        assertNotNull(step,tile);
        ImageView view=tile.findViewById(R.id.image);
        assertEquals(step,expectedScale,view.getScaleType());
        if(grid.mediaColumns()==6){
            assertEquals(step,175,view.getWidth());
            assertEquals(step,175,view.getHeight());
        }
        assertTrue(step,view.getDrawable() instanceof BitmapDrawable);
        Bitmap bitmap=((BitmapDrawable)view.getDrawable()).getBitmap();
        System.out.println("GALLERY "+step+" image="+view.getWidth()+"x"+view.getHeight()
                +" mode="+view.getScaleType()+" decoded="+bitmap.getWidth()+"x"+bitmap.getHeight());
        assertTrue("Expected the portrait chart, not a square neighbour",bitmap.getHeight()>bitmap.getWidth());
        var dir=new File("build/reports/gallery352/new");
        assertTrue(dir.isDirectory()||dir.mkdirs());
        var rendered=Bitmap.createBitmap(grid.getWidth(),grid.getHeight(),Bitmap.Config.ARGB_8888);
        try(var out=new FileOutputStream(new File(dir,step+".png"))){
            rendered.eraseColor(Color.BLACK);
            grid.draw(new Canvas(rendered));
            assertTrue(rendered.compress(Bitmap.CompressFormat.PNG,100,out));
        } finally { rendered.recycle(); }
        return bitmap.getHeight();
    }

    @Test public void rapidColumnChangesOnlyRefineTheSettledSize() throws Exception {
        fixture.setUp();
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();
            a.getSharedPreferences("display",0).edit().clear().putInt("columns",6).apply();
            MediaRecyclerView grid=new MediaRecyclerView(a);
            grid.setAdaptiveThumbnails(true);
            var data=new MediaAdapter(a);
            var item=sample(a,1,0xff306da0);
            data.setItems(List.of(item));
            grid.setMediaAdapter(data);
            a.setContentView(grid);
            host.windowFocusChanged(true);
            int initial=capture(grid,"before-repeat",ImageView.ScaleType.CENTER_CROP);
            var main=Shadows.shadowOf(Looper.getMainLooper());
            ThumbnailLoader loader=ThumbnailLoader.get(a);
            for(int i=0;i<30;i++){
                grid.setMediaColumns(1+i%5);
                main.idleFor(Duration.ofMillis(32));
                assertTrue("intermediate size decoded",loader.details.idle());
                ImageView tile=grid.findViewWithTag(1L).findViewById(R.id.image);
                assertTrue(tile.getDrawable() instanceof BitmapDrawable);
                assertEquals(1f,tile.getAlpha(),0f);
            }
            grid.setMediaColumns(1);
            assertTrue(capture(grid,"after-repeat",ImageView.ScaleType.CENTER_CROP)>initial);
            grid.setVisibility(View.GONE);
            main.idleFor(Duration.ofMillis(300));
            assertTrue(loader.details.idle());
            grid.setVisibility(View.VISIBLE);
            assertTrue(capture(grid,"resumed",ImageView.ScaleType.CENTER_CROP)>initial);
        }finally{fixture.tearDown();}
    }

    @Test public void visibleChartAfterChangingColumnsAndFit() throws Exception {
        fixture.setUp();
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();
            a.getSharedPreferences("display",0).edit().clear().putInt("columns",6).apply();
            MediaRecyclerView grid=new MediaRecyclerView(a);
            grid.setAdaptiveThumbnails(true);
            LibraryQuery query=new LibraryQuery();
            query.grouping="none";
            grid.configure(query);
            MediaAdapter data=new MediaAdapter(a);
            data.setItems(List.of(sample(a,1,0xff306da0),sample(a,2,0xfff4a261),sample(a,3,0xff318681),
                    sample(a,4,0xffbd6282),sample(a,5,0xff5e659a),sample(a,6,0xfff3d978)));
            grid.setMediaAdapter(data);
            a.setContentView(grid);
            host.windowFocusChanged(true);
            int small=capture(grid,"six",ImageView.ScaleType.CENTER_CROP);
            grid.setMediaColumns(1);
            int crop=capture(grid,"one-crop",ImageView.ScaleType.CENTER_CROP);
            a.getSharedPreferences("display",0).edit().putBoolean("fit",true).putInt("columns",1).apply();
            data.refreshDisplayPrefs();
            grid.refreshPresentation();
            int fit=capture(grid,"one-fit",ImageView.ScaleType.FIT_CENTER);
            grid.setMediaColumns(6);
            int back=capture(grid,"six-fit",ImageView.ScaleType.FIT_CENTER);
            assertTrue("Cropped portrait should gain detail",crop>small&&crop>=1080);
            assertTrue("Fit should not return to the small preview",fit>=960);
            assertTrue("Dense tiles must release excess detail",back<=512);
        } finally { fixture.tearDown(); }
    }
}
