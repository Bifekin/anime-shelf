package com.animeshelf.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.AbsListView;
import android.widget.FrameLayout;
import java.util.function.BooleanSupplier;

/** A top-edge pull gesture for the gallery's native thumbnail grids. */
public final class PullScanLayout extends FrameLayout {
    private static final long MIN_MANUAL_SPIN_MS=650;
    private long holdUntil;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int touchSlop;
    private final float threshold,rest;
    private final Runnable scanChanged=this::updateScan;
    private AbsListView grid;
    private BooleanSupplier blocked;
    private Runnable request;
    private ValueAnimator settle;
    private boolean candidate,dragging,spinning;
    private float downX,downY,offset;

    public PullScanLayout(Context context){this(context,null);}
    public PullScanLayout(Context context,AttributeSet attrs){
        super(context,attrs);
        touchSlop=ViewConfiguration.get(context).getScaledTouchSlop();
        threshold=Ui.dp(context,64);
        rest=Ui.dp(context,46);
    }

    void bind(BaseGalleryActivity activity,AbsListView target,BooleanSupplier selectionActive){
        grid=target;
        blocked=selectionActive;
        request=activity::requestPullScan;
        updateScan();
    }

    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        ScanService.listen(scanChanged);
        updateScan();
    }

    @Override protected void onDetachedFromWindow(){
        ScanService.unlisten(scanChanged);
        removeCallbacks(scanChanged);
        holdUntil=0;
        if(settle!=null)settle.cancel();
        dragging=false;
        candidate=false;
        offset=0;
        spinning=false;
        super.onDetachedFromWindow();
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event){
        switch(event.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                downX=event.getX();
                downY=event.getY();
                candidate=canPull();
                break;
            case MotionEvent.ACTION_MOVE:
                float dx=Math.abs(event.getX()-downX),dy=event.getY()-downY;
                if(candidate&&dy>touchSlop&&dy>dx&&canPull()){
                    dragging=true;
                    if(settle!=null)settle.cancel();
                    pull(dy);
                    return true;
                }
                if(dx>touchSlop||dy < -touchSlop)candidate=false;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                candidate=false;
                break;
        }
        return super.onInterceptTouchEvent(event);
    }

    @Override public boolean onTouchEvent(MotionEvent event){
        if(!dragging){
            if(!candidate)return super.onTouchEvent(event);
            if(event.getActionMasked()==MotionEvent.ACTION_DOWN)return true;
            if(event.getActionMasked()!=MotionEvent.ACTION_MOVE)return false;
            float dy=event.getY()-downY;
            if(dy<=touchSlop||dy<=Math.abs(event.getX()-downX)||!canPull())return true;
            dragging=true;
            if(settle!=null)settle.cancel();
        }
        switch(event.getActionMasked()){
            case MotionEvent.ACTION_MOVE:
                pull(event.getY()-downY);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_UP:
                boolean refresh=event.getActionMasked()==MotionEvent.ACTION_UP&&offset>=threshold&&canPull();
                dragging=false;
                candidate=false;
                if(refresh){
                    holdUntil=SystemClock.uptimeMillis()+MIN_MANUAL_SPIN_MS;
                    request.run();
                    if(!spinning)holdUntil=0;
                }
                if(!spinning)animateOffset(0);
                break;
        }
        return true;
    }

    private boolean canPull(){
        return request!=null&&!spinning&&!blocked.getAsBoolean()&&(grid.getVisibility()!=VISIBLE||!grid.canScrollVertically(-1));
    }

    private void pull(float distance){
        offset=Math.max(0,Math.min(threshold*1.55f,(distance-touchSlop)*0.62f));
        invalidate();
    }

    private void updateScan(){
        boolean running=request!=null&&ScanService.libraryRunning();
        removeCallbacks(scanChanged);
        long delay=holdUntil-SystemClock.uptimeMillis();
        if(!running&&spinning&&delay>0){postDelayed(scanChanged,delay);return;}
        if(running==spinning)return;
        if(!running)holdUntil=0;
        spinning=running;
        if(running){
            candidate=false;
            dragging=false;
        }
        if(isAttachedToWindow())animateOffset(running?rest:0);
        else offset=running?rest:0;
    }

    private void animateOffset(float target){
        if(settle!=null)settle.cancel();
        settle=ValueAnimator.ofFloat(offset,target);
        settle.setDuration(180);
        settle.addUpdateListener(animation->{offset=(Float)animation.getAnimatedValue();invalidate();});
        settle.start();
    }

    @Override protected void dispatchDraw(Canvas canvas){
        super.dispatchDraw(canvas);
        if(offset<=0)return;
        float x=getWidth()/2f,y=offset-Ui.dp(getContext(),20);
        float radius=Ui.dp(getContext(),11);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(getContext().getColor(R.color.surface));
        canvas.drawCircle(x,y,Ui.dp(getContext(),18),paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(Ui.dp(getContext(),2));
        paint.setColor(getContext().getColor(R.color.accent));
        float fraction=Math.min(1,offset/threshold);
        float start=spinning?(SystemClock.uptimeMillis()%850)*360f/850f:-90+120*fraction;
        canvas.drawArc(x-radius,y-radius,x+radius,y+radius,start,spinning?260:45+245*fraction,false,paint);
        if(spinning&&isShown())postInvalidateOnAnimation();
    }
}
