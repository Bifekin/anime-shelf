package com.animeshelf.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Shows a small frame above the scrubber while the main player stays at its current position. */
final class VideoSeekPreview implements AutoCloseable {
    private static final int SAMPLE_MS=400;
    private static final int PREVIEW_EDGE=224, STILL_EDGE=960;
    private final Context context;
    private final VideoStage stage;
    private final View controls;
    private final SeekBar seek;
    final LinearLayout bubble;
    final ImageView image;
    final TextView time;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final LruCache<Integer,Bitmap> frames=new LruCache<>(24);
    private Session active;
    private Still pendingStill;
    private int frameWidth=16,frameHeight=9;
    private boolean decoding;

    private record Still(Uri source,int position,Consumer<Bitmap> ready) {}

    VideoSeekPreview(VideoStage stage,View controls,SeekBar seek){
        this.stage=stage;
        this.controls=controls;
        this.seek=seek;
        context=stage.getContext().getApplicationContext();
        bubble=new LinearLayout(stage.getContext());
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setBackground(Ui.roundRect(0xf2202020,Ui.dp(context,6)));
        bubble.setClipToOutline(true);
        bubble.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        bubble.setVisibility(View.GONE);
        image=new ImageView(stage.getContext());
        image.setBackgroundColor(Color.BLACK);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        bubble.addView(image,new LinearLayout.LayoutParams(-1,Ui.dp(context,86)));
        time=new TextView(stage.getContext());
        time.setGravity(Gravity.CENTER);
        time.setTextSize(12);
        time.setTextColor(Color.WHITE);
        bubble.addView(time,new LinearLayout.LayoutParams(-1,Ui.dp(context,24)));
        stage.addView(bubble,new FrameLayout.LayoutParams(Ui.dp(context,148),-2,Gravity.LEFT|Gravity.BOTTOM));
        stage.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(active!=null)place();
        });
    }

    void start(Uri source,int position,int duration){
        end();
        if(source==null||duration<=0)return;
        active=new Session(source);
        bubble.setVisibility(View.VISIBLE);
        progress(position,duration);
    }

    void progress(int position,int duration){
        Session session=active;
        if(session==null)return;
        VideoPlayer.setTime(time,position);
        place();
        session.wanted=sampleAt(position,duration);
        Bitmap cached=frames.get(session.wanted);
        if(cached!=null){
            if(session.shown!=session.wanted)showFrame(cached);
            session.shown=session.wanted;
        }else schedule();
    }

    private static int sampleAt(int position,int duration){
        int valid=Math.max(0,Math.min(position,duration-1));
        return valid/SAMPLE_MS*SAMPLE_MS;
    }

    private void showFrame(Bitmap bitmap){
        image.setImageBitmap(bitmap);
        setFrameSize(bitmap.getWidth(),bitmap.getHeight());
    }

    void setFrameSize(int width,int height){
        frameWidth=width>0&&height>0?width:16;
        frameHeight=width>0&&height>0?height:9;
        if(active!=null)place();
    }

    void reposition(){if(active!=null)place();}

    private void place(){
        if(stage.getWidth()<=0||seek.getWidth()<=0||controls.getTop()<=0)return;
        FrameLayout.LayoutParams layout=(FrameLayout.LayoutParams)bubble.getLayoutParams();
        int maxWidth=Math.min(Ui.dp(context,148),stage.getWidth());
        int availableHeight=controls.getTop()-stage.topInset()-Ui.dp(context,8)-time.getLayoutParams().height;
        // In very short windows the live time already appears on the seek row.
        boolean fits=availableHeight>=Ui.dp(context,24);
        bubble.setVisibility(fits?View.VISIBLE:View.INVISIBLE);
        if(!fits)return;
        int maxHeight=Math.min(Ui.dp(context,frameHeight>frameWidth?146:86),availableHeight);
        float scale=Math.min((float)maxWidth/frameWidth,(float)maxHeight/frameHeight);
        int width=Math.min(maxWidth,Math.max(Ui.dp(context,52),Math.round(frameWidth*scale)));
        int height=Math.max(1,Math.round(frameHeight*scale));
        if(image.getLayoutParams().height!=height){
            image.getLayoutParams().height=height;
            image.requestLayout();
        }
        int margin=Math.max(0,stage.getHeight()-controls.getTop())+Ui.dp(context,8);
        if(layout.width!=width||layout.bottomMargin!=margin){
            layout.width=width;
            layout.bottomMargin=margin;
            bubble.setLayoutParams(layout);
        }
        Drawable thumb=seek.getThumb();
        int thumbX=thumb==null?seek.getWidth()/2:seek.getPaddingLeft()-seek.getThumbOffset()+thumb.getBounds().centerX();
        int anchor=controls.getLeft()+seek.getLeft()+thumbX;
        bubble.setTranslationX(Math.max(0,Math.min(stage.getWidth()-width,anchor-width/2f)));
    }

    private void schedule(){
        if(decoding)return;
        Session session=active;
        if(session==null){
            if(pendingStill!=null)decodeStill(pendingStill);
            return;
        }
        if(bubble.getVisibility()!=View.VISIBLE)return;
        if(session.wanted==session.dispatched||frames.get(session.wanted)!=null)return;
        int sample=session.dispatched=session.wanted;
        session.used=true;
        decoding=true;
        worker.execute(()->{
            Bitmap frame=session.read(context,sample,PREVIEW_EDGE);
            main.post(()->{
                decoding=false;
                if(active==session&&frame!=null){
                    frames.put(sample,frame);
                    if(session.shown<0||Math.abs(sample-session.wanted)<Math.abs(session.shown-session.wanted)){
                        showFrame(frame);
                        session.shown=sample;
                    }
                }
                schedule();
            });
        });
    }

    void end(){
        Session session=active;
        active=null;
        bubble.setVisibility(View.GONE);
        image.setImageDrawable(null);
        if(session!=null&&session.used)worker.execute(session::close);
    }

    void still(Uri source,int position,int duration,Consumer<Bitmap> ready){
        pendingStill=new Still(source,Math.max(0,Math.min(position,duration-1)),ready);
        schedule();
    }

    private void decodeStill(Still request){
        decoding=true;
        worker.execute(()->{
            Session reader=new Session(request.source());
            Bitmap frame;
            try{frame=reader.read(context,request.position(),STILL_EDGE);}
            finally{reader.close();}
            main.post(()->{
                decoding=false;
                if(pendingStill==request){
                    pendingStill=null;
                    if(frame!=null)request.ready().accept(frame);
                }
                schedule();
            });
        });
    }

    void cancelStill(){pendingStill=null;}

    void reset(int width,int height){
        end();
        cancelStill();
        frames.evictAll();
        setFrameSize(width,height);
    }

    @Override public void close(){
        reset(0,0);
        worker.shutdown();
        main.removeCallbacksAndMessages(null);
    }

    private static final class Session {
        final Uri source;
        int wanted=-1,dispatched=-1,shown=-1;
        boolean used;
        private MediaMetadataRetriever reader;
        private boolean unreadable;

        Session(Uri source){this.source=source;}

        Bitmap read(Context context,int position,int edge){
            if(unreadable)return null;
            try{
                if(reader==null){
                    reader=new MediaMetadataRetriever();
                    try{reader.setDataSource(context,source);}
                    catch(RuntimeException failed){
                        unreadable=true;
                        close();
                        return null;
                    }
                }
                return reader.getScaledFrameAtTime(position*1000L,MediaMetadataRetriever.OPTION_CLOSEST,
                        edge,edge);
            }catch(RuntimeException|OutOfMemoryError unavailable){return null;}
        }

        void close(){
            if(reader==null)return;
            try{reader.close();}catch(IOException|RuntimeException ignored){}
            reader=null;
        }
    }
}
