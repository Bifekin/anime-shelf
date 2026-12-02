package com.animeshelf.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import java.util.function.IntConsumer;

/** Slides ordinary view layers while keeping the hardware video surface stationary. */
public final class VideoStage extends FrameLayout {
    private static final int FRAME_EDGE=720, FRAME_WAIT_MS=48;
    private final int slop,minVelocity,maxVelocity;
    private final Rect bounds=new Rect();
    private final Handler main=new Handler(Looper.getMainLooper());
    record Page(Drawable artwork,boolean playable) {}

    private final ImageView previous,current,next;
    private SurfaceView surface;
    private VideoSurfaceView videoSurface;
    private View controls,center,loading;
    private ViewerButton previousPlay,nextPlay;
    private IntConsumer page;
    private VelocityTracker velocity;
    private Drawable poster,arriving;
    private Page leftPage,rightPage;
    private float startX,startY,offset;
    private boolean claimed,horizontal,posterVisible=true,moving,overlayReady;
    private int frameRequest;
    ValueAnimator animation;

    public VideoStage(Context context,AttributeSet attributes){
        super(context,attributes);
        ViewConfiguration config=ViewConfiguration.get(context);
        slop=config.getScaledTouchSlop();
        minVelocity=Math.max(config.getScaledMinimumFlingVelocity(),Ui.dp(context,400));
        maxVelocity=config.getScaledMaximumFlingVelocity();
        previous=previewView(context);
        current=previewView(context);
        next=previewView(context);
    }

    private static ImageView previewView(Context context){
        ImageView view=new ImageView(context);
        view.setBackgroundColor(Color.BLACK);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.setVisibility(View.INVISIBLE);
        return view;
    }

    void mountPreviews(SurfaceView surface){
        this.surface=surface;
        this.videoSurface=null;
        for(ImageView view:new ImageView[]{previous,current,next})addView(view,new LayoutParams(-1,-1));
    }

    void mountPreviews(VideoSurfaceView videoSurface){
        this.videoSurface=videoSurface;
        this.surface=videoSurface==null?null:videoSurface.activeSurfaceView();
        for(ImageView view:new ImageView[]{previous,current,next})addView(view,new LayoutParams(-1,-1));
    }

    static ViewerButton playButton(Context context){
        ViewerButton button=new ViewerButton(context);
        button.glyph("videoPlay",false);
        button.setBackground(Ui.roundRect(0xaa000000,Ui.dp(context,36)));
        button.setLayoutParams(new LayoutParams(Ui.dp(context,72),Ui.dp(context,72),android.view.Gravity.CENTER));
        return button;
    }

    void moveCenterControls(View center,View loading){
        this.center=center;
        this.loading=loading;
        previousPlay=addPreviewPlayButton();
        nextPlay=addPreviewPlayButton();
    }

    private ViewerButton addPreviewPlayButton(){
        ViewerButton button=playButton(getContext());
        button.setVisibility(View.INVISIBLE);
        button.setClickable(false);
        button.setFocusable(false);
        button.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(button);
        return button;
    }

    void pageWith(IntConsumer page,View controls){
        this.page=page;
        this.controls=controls;
    }

    void bindPoster(Drawable drawable){
        cancelPaging();
        showPoster(drawable);
    }

    void showPoster(Drawable drawable){
        poster=drawable;
        coverVideo();
    }

    void fillPoster(Drawable drawable){
        if(poster!=null||drawable==null)return;
        poster=drawable;
        if(!moving&&posterVisible)current.setImageDrawable(poster);
    }

    void coverVideo(){
        posterVisible=true;
        if(!moving)showRestingPage();
    }

    void revealVideo(){
        posterVisible=false;
        if(!moving)showRestingPage();
    }

    void neighbors(Page left,Page right){
        leftPage=left;
        rightPage=right;
    }

    Drawable arrivingPreview(){return arriving;}

    void go(int direction){
        if(moving||!available(direction))return;
        if(getWidth()==0){page.accept(direction);return;}
        beginMotion();
        settle(direction);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event){
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            if(animation!=null)animation.end();
            if(getVisibility()!=View.VISIBLE)return false;
            resetGesture();
            startX=event.getX();
            startY=event.getY();
            if(page!=null&&!startedOnControls()){
                velocity=VelocityTracker.obtain();
                velocity.addMovement(event);
            }
        }else if(action==MotionEvent.ACTION_POINTER_DOWN&&velocity!=null){
            if(!claimed)claim(event);
            if(horizontal&&moving)settle(0);
            stopTracking();
        }else if(velocity!=null){
            velocity.addMovement(event);
            if(action==MotionEvent.ACTION_MOVE){
                float dx=event.getX()-startX,dy=event.getY()-startY;
                if(!claimed&&Math.max(Math.abs(dx),Math.abs(dy))>slop){
                    horizontal=Math.abs(dx)>Math.abs(dy)*1.2f;
                    claim(event);
                    if(horizontal)beginMotion();
                }
                if(horizontal&&moving){
                    if(!available(dx<0?1:-1))dx*=.25f;
                    position(Math.max(-getWidth(),Math.min(getWidth(),dx)));
                }
            }
        }
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
            if(horizontal&&moving){
                int direction=0;
                if(action==MotionEvent.ACTION_UP&&velocity!=null){
                    velocity.computeCurrentVelocity(1000,maxVelocity);
                    direction=PageSwipe.destination(offset,velocity.getXVelocity(),getWidth(),leftPage!=null,rightPage!=null,minVelocity);
                }
                settle(direction);
            }
            boolean handled=claimed||super.dispatchTouchEvent(event);
            resetGesture();
            return handled;
        }
        return claimed||super.dispatchTouchEvent(event);
    }

    private void claim(MotionEvent event){
        claimed=true;
        MotionEvent cancel=MotionEvent.obtain(event);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        try{super.dispatchTouchEvent(cancel);}finally{cancel.recycle();}
    }

    private boolean available(int direction){return direction<0?leftPage!=null:direction>0&&rightPage!=null;}

    private boolean startedOnControls(){
        if(controls==null||controls.getVisibility()!=VISIBLE)return false;
        controls.getHitRect(bounds);
        return bounds.contains((int)startX,(int)startY);
    }

    private void beginMotion(){
        moving=true;
        previous.setImageDrawable(leftPage==null?null:leftPage.artwork());
        next.setImageDrawable(rightPage==null?null:rightPage.artwork());
        TextureView texture=videoSurface==null?null:videoSurface.activeTextureView();
        if(!posterVisible&&texture!=null&&texture.isAvailable()&&texture.getWidth()>0&&texture.getHeight()>0){
            float scale=Math.min(1f,(float)FRAME_EDGE/Math.max(texture.getWidth(),texture.getHeight()));
            try{
                Bitmap frame=texture.getBitmap(Math.max(1,Math.round(texture.getWidth()*scale)),
                        Math.max(1,Math.round(texture.getHeight()*scale)));
                showOverlay(frame!=null?new BitmapDrawable(getResources(),frame):poster);
                return;
            }catch(IllegalArgumentException|OutOfMemoryError unavailable){
                showOverlay(poster);
                return;
            }
        }
        SurfaceView targetSurface=videoSurface!=null?videoSurface.activeSurfaceView():surface;
        if(posterVisible||targetSurface==null||!targetSurface.getHolder().getSurface().isValid()
                ||targetSurface.getWidth()<=0||targetSurface.getHeight()<=0){
            showOverlay(poster);
            return;
        }

        // A single scaled copy keeps the outgoing frame stable for the whole gesture.
        int request=++frameRequest;
        float scale=Math.min(1f,(float)FRAME_EDGE/Math.max(targetSurface.getWidth(),targetSurface.getHeight()));
        try{
            Bitmap frame=Bitmap.createBitmap(Math.max(1,Math.round(targetSurface.getWidth()*scale)),
                    Math.max(1,Math.round(targetSurface.getHeight()*scale)),Bitmap.Config.ARGB_8888);
            PixelCopy.request(targetSurface,frame,result->{
                if(request==frameRequest){
                    showOverlay(result==PixelCopy.SUCCESS?new BitmapDrawable(getResources(),frame):poster);
                    frameRequest++;
                }
            },main);
            postDelayed(()->{
                if(request==frameRequest){
                    showOverlay(poster);
                    frameRequest++;
                }
            },FRAME_WAIT_MS);
        }catch(IllegalArgumentException|OutOfMemoryError unavailable){
            showOverlay(poster);
        }
    }

    private void showOverlay(Drawable frame){
        overlayReady=true;
        current.setImageDrawable(frame);
        current.setVisibility(View.VISIBLE);
        previous.setVisibility(leftPage!=null?View.VISIBLE:View.INVISIBLE);
        next.setVisibility(rightPage!=null?View.VISIBLE:View.INVISIBLE);
        if(previousPlay!=null){
            previousPlay.setVisibility(leftPage!=null&&leftPage.playable()?View.VISIBLE:View.INVISIBLE);
            nextPlay.setVisibility(rightPage!=null&&rightPage.playable()?View.VISIBLE:View.INVISIBLE);
        }
        position(offset);
    }

    private void position(float value){
        offset=value;
        if(!overlayReady)return;
        current.setTranslationX(value);
        previous.setTranslationX(value-getWidth());
        next.setTranslationX(value+getWidth());
        if(center!=null){
            center.setTranslationX(value);
            loading.setTranslationX(value);
            previousPlay.setTranslationX(previous.getTranslationX());
            nextPlay.setTranslationX(next.getTranslationX());
        }
    }

    private void settle(int direction){
        if(animation!=null)return;
        float target=-direction*getWidth();
        animation=ValueAnimator.ofFloat(offset,target);
        animation.setInterpolator(new PathInterpolator(.2f,0,0,1));
        animation.setDuration(Math.max(130,Math.round(220*Math.abs(target-offset)/Math.max(1,getWidth()))));
        animation.addUpdateListener(value->position((float)value.getAnimatedValue()));
        animation.addListener(new AnimatorListenerAdapter(){
            private boolean cancelled;
            @Override public void onAnimationCancel(Animator animation){cancelled=true;}
            @Override public void onAnimationEnd(Animator completed){
                animation=null;
                if(!cancelled&&direction!=0&&available(direction)&&page!=null){
                    Drawable shown=(direction<0?previous:next).getDrawable();
                    arriving=shown!=null?shown:(direction<0?leftPage:rightPage).artwork();
                    try{page.accept(direction);}finally{arriving=null;showRestingPage();}
                }else showRestingPage();
            }
        });
        animation.start();
    }

    private void showRestingPage(){
        frameRequest++;
        moving=overlayReady=false;
        offset=0;
        current.setTranslationX(0);
        if(center!=null){
            center.setTranslationX(0);
            loading.setTranslationX(0);
            previousPlay.setVisibility(View.INVISIBLE);
            nextPlay.setVisibility(View.INVISIBLE);
        }
        current.setImageDrawable(poster);
        current.setVisibility(posterVisible?View.VISIBLE:View.INVISIBLE);
        previous.setVisibility(View.INVISIBLE);
        next.setVisibility(View.INVISIBLE);
        previous.setImageDrawable(null);
        next.setImageDrawable(null);
    }

    void cancelPaging(){
        if(animation!=null)animation.cancel();
        resetGesture();
        showRestingPage();
    }

    private void stopTracking(){
        if(velocity!=null){velocity.recycle();velocity=null;}
        horizontal=false;
    }

    private void resetGesture(){
        stopTracking();
        claimed=false;
    }

    @Override protected void onSizeChanged(int width,int height,int oldWidth,int oldHeight){
        super.onSizeChanged(width,height,oldWidth,oldHeight);
        if(width!=oldWidth&&moving)cancelPaging();
    }

    @Override protected void onDetachedFromWindow(){
        cancelPaging();
        super.onDetachedFromWindow();
    }
}
