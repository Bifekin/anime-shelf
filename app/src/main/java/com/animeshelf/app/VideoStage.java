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
    private final ImageView previous,current,next;
    private SurfaceView surface;
    private View controls;
    private IntConsumer page;
    private VelocityTracker velocity;
    private Drawable poster,leftPreview,rightPreview,arriving;
    private float startX,startY,offset;
    private boolean claimed,horizontal,hasPrevious,hasNext,posterVisible=true,moving,overlayReady;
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
        for(ImageView view:new ImageView[]{previous,current,next})addView(view,new LayoutParams(-1,-1));
    }

    void pageWith(IntConsumer page,View controls){
        this.page=page;
        this.controls=controls;
    }

    void bindPoster(Drawable drawable){
        cancelPaging();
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

    void neighbors(boolean hasPrevious,Drawable left,boolean hasNext,Drawable right){
        this.hasPrevious=hasPrevious;
        this.hasNext=hasNext;
        leftPreview=left;
        rightPreview=right;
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
                    direction=PageSwipe.destination(offset,velocity.getXVelocity(),getWidth(),hasPrevious,hasNext,minVelocity);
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

    private boolean available(int direction){return direction<0?hasPrevious:direction>0&&hasNext;}

    private boolean startedOnControls(){
        if(controls==null||controls.getVisibility()!=VISIBLE)return false;
        controls.getHitRect(bounds);
        return bounds.contains((int)startX,(int)startY);
    }

    private void beginMotion(){
        moving=true;
        previous.setImageDrawable(leftPreview);
        next.setImageDrawable(rightPreview);
        if(posterVisible||surface==null||!surface.getHolder().getSurface().isValid()
                ||surface.getWidth()<=0||surface.getHeight()<=0){
            showOverlay(poster);
            return;
        }

        // A single scaled copy keeps the outgoing frame stable for the whole gesture.
        int request=++frameRequest;
        float scale=Math.min(1f,(float)FRAME_EDGE/Math.max(surface.getWidth(),surface.getHeight()));
        try{
            Bitmap frame=Bitmap.createBitmap(Math.max(1,Math.round(surface.getWidth()*scale)),
                    Math.max(1,Math.round(surface.getHeight()*scale)),Bitmap.Config.ARGB_8888);
            PixelCopy.request(surface,frame,result->{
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
        previous.setVisibility(hasPrevious?View.VISIBLE:View.INVISIBLE);
        next.setVisibility(hasNext?View.VISIBLE:View.INVISIBLE);
        position(offset);
    }

    private void position(float value){
        offset=value;
        if(!overlayReady)return;
        current.setTranslationX(value);
        previous.setTranslationX(value-getWidth());
        next.setTranslationX(value+getWidth());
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
                    arriving=shown!=null?shown:direction<0?leftPreview:rightPreview;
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
