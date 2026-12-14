package com.animeshelf.app;

import android.graphics.*;
import android.net.Uri;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import java.io.*;
import java.util.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class FrameReviewTest {
    FileOperations files;
    File dir;
    @Before public void start()throws Exception{
        new ActivitySmokeTest().setup();
        var app=RuntimeEnvironment.getApplication();
        files=new FileOperations(app);
        dir=new File(app.getFilesDir(),UUID.randomUUID().toString());
        assertTrue(dir.mkdir());
    }
    private FrameReview.Sample encode(Bitmap source,int width,int quality,long id)throws Exception{
        Bitmap b=Bitmap.createScaledBitmap(source,width,width,true);
        File f=new File(dir,id+(quality<0?".png":".jpg"));
        try(FileOutputStream out=new FileOutputStream(f)){
            assertTrue(b.compress(quality<0?Bitmap.CompressFormat.PNG:Bitmap.CompressFormat.JPEG,Math.max(0,quality),out));
        }
        if(b!=source)b.recycle();
        var m=new Models.MediaItem();
        m.id=id;m.path=f.getPath();m.name=f.getName();m.uri=Uri.fromFile(f).toString();
        m.width=m.height=width;m.size=f.length();
        files.directories.clear();
        return FrameReview.sample(files,m);
    }
    static Bitmap scene(int seed){
        Bitmap bitmap=Bitmap.createBitmap(768,768,Bitmap.Config.ARGB_8888);
        bitmap.setHasAlpha(false);
        Canvas c=new Canvas(bitmap);Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        c.drawColor(0xfff6f1ec);
        for(int k=0;k<22;k++){
            p.setColor(Color.rgb(48+seed*12,78+k*6,119+k*4));
            c.drawCircle(390,368,340-k*14,p);
        }
        p.setColor(Color.BLACK);
        c.drawOval(255,298,325,332,p);c.drawOval(450,298,520,332,p);
        c.drawRoundRect(325,448,444,466,8,8,p);
        return bitmap;
    }
    @Test public void resizedAndRecompressedAreOnlyProposalsAndLocalChangesAreRejected()throws Exception{
        int proposed=0,falseOffers=0;
        for(int i=0;i<3;i++){
            Bitmap scene=scene(i);
            var original=encode(scene,768,97,i*10L+1);
            var small=encode(scene,384,90,i*10L+2);
            var compressed=encode(scene,768,65,i*10L+3);
            assertNotNull(original);assertNotNull(small);assertNotNull(compressed);
            for(var other:List.of(small,compressed)){
                var pair=FrameReview.compare(original,other);
                if(pair!=null){assertEquals(original.id(),pair.keep());proposed++;}
            }
            for(int edit=0;edit<4;edit++){
                Bitmap variant=scene.copy(Bitmap.Config.ARGB_8888,true);
                Canvas canvas=new Canvas(variant);Paint p=new Paint();
                p.setColor(Color.WHITE);
                if(edit==0)canvas.drawCircle(280,312,10,p);
                if(edit==1)canvas.drawRect(356,448,381,468,p);
                if(edit==2)canvas.drawRect(250,272,314,281,p);
                if(edit==3){p.setTextSize(38);canvas.drawText("X",72,140,p);}
                var negative=encode(variant,384,90,i*10L+4+edit);
                if(FrameReview.compare(original,negative)!=null){
                    falseOffers++;
                    System.out.println("PLAN57 candidateCounterexample seed="+i+" edit="+edit);
                }
                variant.recycle();
            }
            var duplicate=new FrameReview.Sample(100+i,original.width(),original.height(),original.pixels(),original.quantization(),original.detail());
            assertTrue(FrameReview.suggestions(List.of(original,duplicate,small)).isEmpty());
            scene.recycle();
        }
        System.out.println("PLAN57 visual positive="+proposed+"/6 falseSuggestions="+falseOffers+"/12");
        assertTrue(proposed>=4);assertEquals(0,falseOffers);
    }
    @Test public void interpolatedNoiseCropAndFormatAreNotQualityVotes()throws Exception{
        Bitmap base=scene(2);
        Bitmap reduced=Bitmap.createScaledBitmap(base,384,384,true);
        var small=encode(reduced,384,94,1);
        var large=encode(reduced,768,94,2);
        assertNotNull(large);assertNotNull(small);
        assertNull(FrameReview.compare(small,large));
        var original=encode(base,768,94,3);
        var asPng=encode(base,768,-1,4);
        if(asPng!=null)assertNull(FrameReview.compare(original,asPng));
        Bitmap crop=Bitmap.createBitmap(base,0,0,656,656);
        assertNull(FrameReview.compare(original,encode(crop,384,80,5)));
        Bitmap noise=reduced.copy(Bitmap.Config.ARGB_8888,true);
        int[] pixels=new int[384*384];noise.getPixels(pixels,0,384,0,0,384,384);
        java.util.Random r=new java.util.Random(12);
        for(int i=0;i<pixels.length;i+=6)pixels[i]=r.nextBoolean()?Color.BLACK:Color.WHITE;
        noise.setPixels(pixels,0,384,0,0,384,384);
        assertNull(FrameReview.compare(original,encode(noise,384,97,6)));
        base.recycle();reduced.recycle();crop.recycle();noise.recycle();
    }
    @Test public void alphaUnknownHighNoiseAndBudgetAreConservative()throws Exception{
        Bitmap transparent=Bitmap.createBitmap(768,768,Bitmap.Config.ARGB_8888);
        transparent.eraseColor(0x44ff5410);
        assertNull(encode(transparent,768,-1,3));
        transparent.recycle();
        var a=new FrameReview.Sample(1,90000,90000,new int[192*192],0,0);
        assertEquals(8100000000L,a.area());
        assertTrue(FrameReview.suggestions(Collections.nCopies(100000,a)).isEmpty());
        assertNull(FrameReview.compare(a,a));
    }
}
