package com.animeshelf.app;

import android.animation.*;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;
import java.util.function.IntConsumer;

/** Only the current photo zooms; neighboring previews follow the finger without decoding on UI. */
public final class PhotoPager extends FrameLayout {
    final ZoomImageView image;final ImageView previous,next;final int slop;float downX,downY,offset;boolean dragging,multiTouch,canPrevious,canNext;
    ValueAnimator animator;int settling;boolean fingerDown;VelocityTracker velocity;long eventTime=-1;IntConsumer selected;private Drawable arriving;
    boolean comparison;
    void interruptPage(){
        if(animator!=null){animator.cancel();position(0);}
    }
    public PhotoPager(Context c){this(c,null);}public PhotoPager(Context c,AttributeSet attrs){
        super(c,attrs);setClipChildren(true);slop=ViewConfiguration.get(c).getScaledTouchSlop();
        previous=new ImageView(c);next=new ImageView(c);previous.setScaleType(ImageView.ScaleType.FIT_CENTER);next.setScaleType(ImageView.ScaleType.FIT_CENTER);image=new ZoomImageView(c);image.setId(R.id.image);image.setContentDescription("图片，轻点切换上下工具栏，长按切换全部信息");
        addView(previous,new LayoutParams(-1,-1));addView(next,new LayoutParams(-1,-1));addView(image,new LayoutParams(-1,-1));
    }
    public void setOnPageSelected(IntConsumer listener){selected=listener;}
    boolean interacting(){return fingerDown||dragging||animator!=null;}
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        if(event.getActionMasked()==MotionEvent.ACTION_DOWN)fingerDown=true;
        else if(event.getActionMasked()==MotionEvent.ACTION_UP||event.getActionMasked()==MotionEvent.ACTION_CANCEL)fingerDown=false;
        return super.dispatchTouchEvent(event);
    }
    Drawable arrivingPreview(){return arriving;}
    public void neighbors(boolean hasPrevious,boolean hasNext,Drawable before,Drawable after){canPrevious=hasPrevious;canNext=hasNext;previous.setImageDrawable(before);next.setImageDrawable(after);position(offset);}
    void position(float value){offset=value;image.setTranslationX(value);previous.setTranslationX(value-getWidth());next.setTranslationX(value+getWidth());previous.setVisibility(canPrevious?VISIBLE:INVISIBLE);next.setVisibility(canNext?VISIBLE:INVISIBLE);}
    void track(MotionEvent e){if(velocity==null)velocity=VelocityTracker.obtain();if(e.getEventTime()!=eventTime){velocity.addMovement(e);eventTime=e.getEventTime();}}
    @Override public boolean onInterceptTouchEvent(MotionEvent e){
        if(e.getActionMasked()==MotionEvent.ACTION_DOWN){
            multiTouch=false;boolean caught=animator!=null;float retained=offset;
            if(caught){
                int destination=settling;
                if(destination!=0){
                    // A released fling already chose its destination. Commit it
                    // before accepting the next gesture instead of swallowing it.
                    animator.end();retained+=destination*getWidth();
                }else{animator.cancel();animator=null;}
                position(retained);
            }
            downX=e.getX()-(caught?retained:0);downY=e.getY();dragging=caught;if(velocity!=null)velocity.clear();eventTime=-1;track(e);return caught;
        }
        if(animator!=null)return true;
        if(e.getPointerCount()>1||e.getActionMasked()==MotionEvent.ACTION_POINTER_DOWN)multiTouch=true;
        if(multiTouch)return false;
        if(e.getActionMasked()==MotionEvent.ACTION_MOVE){
            track(e);float dx=e.getX()-downX,dy=e.getY()-downY;
            if(image.canPage()&&Math.abs(dx)>slop&&Math.abs(dx)>Math.abs(dy)*1.2f){
                dragging=true;getParent().requestDisallowInterceptTouchEvent(true);return true;
            }
        }
        return dragging;
    }
    @Override public boolean onTouchEvent(MotionEvent e){
        if(animator!=null)return true;track(e);
        if(e.getPointerCount()>1||e.getActionMasked()==MotionEvent.ACTION_POINTER_DOWN){
            multiTouch=true;
            if(dragging){dragging=false;settle(0);}
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
            return true;
        }
        if(multiTouch||!dragging)return true;
        if(e.getActionMasked()==MotionEvent.ACTION_MOVE&&e.getPointerCount()==1){float dx=e.getX()-downX;if((dx>0&&!canPrevious)||(dx<0&&!canNext))dx*=.25f;position(Math.max(-getWidth(),Math.min(getWidth(),dx)));return true;}
        if(e.getActionMasked()==MotionEvent.ACTION_UP||e.getActionMasked()==MotionEvent.ACTION_CANCEL){velocity.computeCurrentVelocity(1000);int delta=e.getActionMasked()==MotionEvent.ACTION_CANCEL?0:PageSwipe.destination(offset,velocity.getXVelocity(),getWidth(),canPrevious,canNext,Ui.dp(getContext(),450));settle(delta);dragging=false;getParent().requestDisallowInterceptTouchEvent(false);return true;}return true;
    }
    public void go(int delta){if(animator!=null||dragging||delta==0||delta<0&&!canPrevious||delta>0&&!canNext)return;settle(delta<0?-1:1);}
    void settle(int delta){
        settling=delta;float target=-delta*getWidth();ValueAnimator animation=ValueAnimator.ofFloat(offset,target);animator=animation;animation.setDuration(!ValueAnimator.areAnimatorsEnabled()?0:Math.max(130,Math.round((comparison?160:220)*Math.abs(target-offset)/Math.max(1,getWidth()))));animation.setInterpolator(new PathInterpolator(.2f,0,0,1));animation.addUpdateListener(v->position((float)v.getAnimatedValue()));
        animation.addListener(new AnimatorListenerAdapter(){boolean cancelled;@Override public void onAnimationCancel(Animator a){cancelled=true;}@Override public void onAnimationEnd(Animator a){animator=null;settling=0;
            if(!cancelled&&delta!=0&&selected!=null){arriving=(delta<0?previous:next).getDrawable();try{selected.accept(delta);}finally{arriving=null;position(0);}}else position(0);
        }});animation.start();
    }
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){super.onSizeChanged(w,h,oldw,oldh);if(animator!=null){animator.cancel();animator=null;}position(0);}
    @Override protected void onDetachedFromWindow(){fingerDown=false;dragging=false;if(animator!=null){animator.cancel();animator=null;}if(velocity!=null){velocity.recycle();velocity=null;}super.onDetachedFromWindow();}
}
