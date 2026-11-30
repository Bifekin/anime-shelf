package com.animeshelf.app;

import android.content.Context;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import java.util.function.IntConsumer;

/** Pages from the playback surface while leaving the playback controls to their own gestures. */
public final class VideoStage extends FrameLayout {
    private final int slop,minVelocity,maxVelocity;
    private final Rect bounds=new Rect();
    private View controls;
    private IntConsumer page;
    private VelocityTracker velocity;
    private float startX,startY;
    private boolean claimed,horizontal;

    public VideoStage(Context context,AttributeSet attributes){
        super(context,attributes);
        ViewConfiguration config=ViewConfiguration.get(context);
        slop=config.getScaledTouchSlop();
        minVelocity=Math.max(config.getScaledMinimumFlingVelocity(),Ui.dp(context,400));
        maxVelocity=config.getScaledMaximumFlingVelocity();
    }

    void pageWith(IntConsumer page,View controls){
        this.page=page;
        this.controls=controls;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event){
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            resetGesture();
            startX=event.getX();
            startY=event.getY();
            if(page!=null&&!startedOnControls()){
                velocity=VelocityTracker.obtain();
                velocity.addMovement(event);
            }
        }else if(action==MotionEvent.ACTION_POINTER_DOWN&&velocity!=null){
            if(!claimed)claim(event);
            stopTracking();
        }else if(velocity!=null){
            velocity.addMovement(event);
            if(action==MotionEvent.ACTION_MOVE&&!claimed){
                float dx=Math.abs(event.getX()-startX),dy=Math.abs(event.getY()-startY);
                if(Math.max(dx,dy)>slop){
                    horizontal=dx>dy*1.2f;
                    claim(event);
                }
            }
        }
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
            int direction=0;
            if(action==MotionEvent.ACTION_UP&&horizontal&&velocity!=null){
                velocity.computeCurrentVelocity(1000,maxVelocity);
                direction=PageSwipe.destination(event.getX()-startX,velocity.getXVelocity(),getWidth(),true,true,minVelocity);
            }
            boolean handled=claimed||super.dispatchTouchEvent(event);
            resetGesture();
            if(direction!=0)page.accept(direction);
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

    private boolean startedOnControls(){
        if(controls==null||controls.getVisibility()!=VISIBLE)return false;
        controls.getHitRect(bounds);
        return bounds.contains((int)startX,(int)startY);
    }

    private void stopTracking(){
        if(velocity!=null){velocity.recycle();velocity=null;}
        horizontal=false;
    }

    private void resetGesture(){
        stopTracking();
        claimed=false;
    }

    @Override protected void onDetachedFromWindow(){
        resetGesture();
        super.onDetachedFromWindow();
    }
}
