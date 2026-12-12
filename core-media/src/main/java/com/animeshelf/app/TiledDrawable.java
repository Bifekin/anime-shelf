package com.animeshelf.app;
import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.*;
import androidx.exifinterface.media.ExifInterface;
import android.net.Uri;
import android.os.*;
import java.io.*;
import java.util.concurrent.*;

/** Full-resolution coordinates, sampled overview and at most one visible high-resolution region. */
public final class TiledDrawable extends Drawable implements AutoCloseable {
    static final ThreadPoolExecutor workers=new ThreadPoolExecutor(2,2,10,TimeUnit.SECONDS,new LinkedBlockingQueue<>());
    final Handler main=new Handler(Looper.getMainLooper());final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
    final BitmapRegionDecoder decoder;final ParcelFileDescriptor descriptor;final Bitmap overview;
    final Matrix orientation=new Matrix();final int width,height,rawWidth,rawHeight;
    private final int overviewSample;
    private final Rect drawBounds=new Rect();
    private final Rect visibleBounds=new Rect();
    private final float[] matrixValues=new float[9];
    volatile boolean closed;Bitmap tile;Rect tileRect;String requested="";Future<?> future;

    private static File localFile(Uri uri){
        return "file".equals(uri.getScheme())&&uri.getPath()!=null?new File(uri.getPath()):null;
    }

    static ImageDecoder.Source source(Context context,Uri uri){
        File local=localFile(uri);
        return local==null?ImageDecoder.createSource(context.getContentResolver(),uri):ImageDecoder.createSource(local);
    }

    /** Fast 30-byte RIFF/VP8X header probe so static WebP images bypass redundant ImageDecoder decoding. */
    static boolean isAnimatedWebp(Context c,Uri uri,File local){
        byte[] header=new byte[30];
        try(InputStream in=local==null?c.getContentResolver().openInputStream(uri):new FileInputStream(local)){
            if(in==null)return false;
            int total=0;
            while(total<header.length){
                int n=in.read(header,total,header.length-total);
                if(n<=0)break;
                total+=n;
            }
            if(total<21)return false;
            if(header[0]!='R'||header[1]!='I'||header[2]!='F'||header[3]!='F')return false;
            if(header[8]!='W'||header[9]!='E'||header[10]!='B'||header[11]!='P')return false;
            // VP8X extended header: bit 1 of flags byte (offset 20) indicates animation.
            if(header[12]=='V'&&header[13]=='P'&&header[14]=='8'&&header[15]=='X'){
                return (header[20]&0x02)!=0;
            }
            return false;
        }catch(Exception ignored){
            return false;
        }
    }

    public static Drawable open(Context c,Uri uri)throws Exception{
        File local=localFile(uri);
        String mime=local==null?c.getContentResolver().getType(uri):
                android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(NaturalNames.extension(local.getName()));
        if("image/gif".equals(mime)||("image/webp".equals(mime)&&isAnimatedWebp(c,uri,local))){
            Drawable d=ImageDecoder.decodeDrawable(source(c,uri),(decoder,info,source)->{
                int w=info.getSize().getWidth(),h=info.getSize().getHeight();
                double ratio=Math.min(1,2048.0/Math.max(w,h));
                decoder.setTargetSize(Math.max(1,(int)(w*ratio)),Math.max(1,(int)(h*ratio)));
            });
            if(d instanceof AnimatedImageDrawable)return d;
        }
        ParcelFileDescriptor fd=local==null?c.getContentResolver().openFileDescriptor(uri,"r"):
                ParcelFileDescriptor.open(local,ParcelFileDescriptor.MODE_READ_ONLY);
        if(fd==null)throw new IOException("图片无法读取");
        BitmapRegionDecoder region=null;
        try{
            region=BitmapRegionDecoder.newInstance(fd.getFileDescriptor(),false);
            int o=1;
            try(InputStream in=local==null?c.getContentResolver().openInputStream(uri):new FileInputStream(local)){
                o=new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION,1);
            }catch(Exception ignored){}
            return new TiledDrawable(region,fd,o);
        }catch(Exception e){
            if(region!=null)region.recycle();fd.close();
            return ImageDecoder.decodeDrawable(source(c,uri),(decoder,info,source)->{
                int w=info.getSize().getWidth(),h=info.getSize().getHeight();double ratio=Math.min(1,2048.0/Math.max(w,h));
                decoder.setTargetSize(Math.max(1,(int)(w*ratio)),Math.max(1,(int)(h*ratio)));
            });
        }
    }

    TiledDrawable(BitmapRegionDecoder d,ParcelFileDescriptor fd,int exif)throws Exception{
        decoder=d;descriptor=fd;rawWidth=d.getWidth();rawHeight=d.getHeight();
        drawBounds.set(0,0,rawWidth,rawHeight);
        width=exif>=5&&exif<=8?rawHeight:rawWidth;height=exif>=5&&exif<=8?rawWidth:rawHeight;
        float[] values;
        switch(exif){
            case 2:values=new float[]{-1,0,rawWidth,0,1,0,0,0,1};break;
            case 3:values=new float[]{-1,0,rawWidth,0,-1,rawHeight,0,0,1};break;
            case 4:values=new float[]{1,0,0,0,-1,rawHeight,0,0,1};break;
            case 5:values=new float[]{0,1,0,1,0,0,0,0,1};break;
            case 6:values=new float[]{0,-1,rawHeight,1,0,0,0,0,1};break;
            case 7:values=new float[]{0,-1,rawHeight,-1,0,rawWidth,0,0,1};break;
            case 8:values=new float[]{0,1,0,-1,0,rawWidth,0,0,1};break;
            default:values=new float[]{1,0,0,0,1,0,0,0,1};
        }
        orientation.setValues(values);
        overviewSample=overviewSample(rawWidth,rawHeight);
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inSampleSize=overviewSample;
        overview=d.decodeRegion(new Rect(0,0,rawWidth,rawHeight),opts);
        if(overview==null)throw new IOException("无法读取图片预览");
    }

    static int overviewSample(int width,int height){
        int sample=1;
        while(Math.max(width,height)/sample>2048)sample*=2;
        return sample;
    }

    // Compare with the power-of-two sample actually used for the overview.
    static int regionSample(double scale,int width,int height,int overviewSample){
        int sample=1;
        while(scale>0&&sample<overviewSample&&sample*2*scale<1)sample*=2;
        while(sample<overviewSample&&(long)Math.max(1,width/sample)*Math.max(1,height/sample)>3_000_000)
            sample*=2;
        return sample<overviewSample?sample:0;
    }

    @Override public void draw(Canvas canvas){
        if(closed)return;
        int save=canvas.save();canvas.concat(orientation);
        if(overview!=null&&!overview.isRecycled())canvas.drawBitmap(overview,null,drawBounds,paint);
        if(tile!=null&&!tile.isRecycled())canvas.drawBitmap(tile,null,tileRect,paint);
        if(!canvas.getClipBounds(visibleBounds)||!visibleBounds.intersect(0,0,rawWidth,rawHeight)){
            canvas.restoreToCount(save);
            return;
        }
        if(!visibleBounds.isEmpty()){
            canvas.getMatrix().getValues(matrixValues);
            double scale=Math.hypot(matrixValues[0],matrixValues[3]);
            int sample=regionSample(scale,visibleBounds.width(),visibleBounds.height(),overviewSample);
            if(sample>0)request(new Rect(visibleBounds),sample);
        }
        canvas.restoreToCount(save);
    }

    void request(Rect rect,int sample){
        String key=rect.toShortString()+":"+sample;if(key.equals(requested))return;requested=key;
        main.removeCallbacksAndMessages(this);
        Runnable run=()->{
            if(closed)return;
            if(future!=null){future.cancel(false);workers.remove((Runnable)future);}
            future=workers.submit(()->{
                Bitmap bitmap=null;
                try{synchronized(decoder){if(!closed){BitmapFactory.Options o=new BitmapFactory.Options();o.inSampleSize=sample;bitmap=decoder.decodeRegion(rect,o);}}}
                catch(Exception|OutOfMemoryError ignored){}
                Bitmap result=bitmap;
                main.post(()->{
                    if(!closed&&key.equals(requested)&&result!=null){
                        Bitmap previous=tile;
                        tile=result;
                        tileRect=rect;
                        if(previous!=null&&previous!=result&&!previous.isRecycled())previous.recycle();
                        invalidateSelf();
                    }else if(result!=null){
                        result.recycle();
                    }
                });
            });
        };
        main.postAtTime(run,this,SystemClock.uptimeMillis()+70);
    }

    @Override public int getIntrinsicWidth(){return width;}
    @Override public int getIntrinsicHeight(){return height;}
    @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    @Override public void setAlpha(int a){paint.setAlpha(a);}
    @Override public void setColorFilter(ColorFilter f){paint.setColorFilter(f);}

    @Override public void close(){
        closed=true;main.removeCallbacksAndMessages(this);if(future!=null){future.cancel(false);workers.remove((Runnable)future);}
        Runnable recycleTile=()->{
            Bitmap oldTile=tile;tile=null;tileRect=null;
            if(oldTile!=null&&!oldTile.isRecycled())oldTile.recycle();
        };
        if(Looper.myLooper()==Looper.getMainLooper())recycleTile.run();
        else main.post(recycleTile);
        workers.execute(()->{synchronized(decoder){if(!decoder.isRecycled())decoder.recycle();try{descriptor.close();}catch(Exception ignored){}}});
    }
}
