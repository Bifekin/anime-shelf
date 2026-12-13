package com.animeshelf.app;

import android.graphics.*;
import android.view.*;
import android.widget.*;

/** One visible range. Each thumb is a native focusable and adjustable accessibility node. */
final class SearchRange extends FrameLayout {
    private final SearchStyle ui;
    private final SeekBar[] thumbs=new SeekBar[2];
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private int active=-1;
    private float downX;
    SearchRange(SearchStyle ui){
        super(ui.a);this.ui=ui;setWillNotDraw(false);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        for(int i=0;i<2;i++){
            SeekBar thumb=thumbs[i]=new SeekBar(ui.a);
            thumb.setThumb(null);thumb.setProgressDrawable(null);thumb.setBackground(null);
            thumb.setFocusable(true);thumb.setOnFocusChangeListener((v,f)->invalidate());
            addView(thumb,new FrameLayout.LayoutParams(ui.dp(44),ui.dp(44)));
        }
    }
    SeekBar thumb(int which){return thumbs[which];}
    private float edge(){return ui.dp(15);}
    private float span(){return Math.max(1,getWidth()-2*edge());}
    private float center(int i){
        return edge()+span()*thumbs[i].getProgress()/Math.max(1,thumbs[i].getMax());
    }
    void update(){requestLayout();invalidate();}
    @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
        for(int i=0;i<2;i++){
            int width=thumbs[i].getMeasuredWidth();
            int left=Math.min(getWidth()-width,Math.max(0,Math.round(center(i))-width/2));
            thumbs[i].layout(left,0,left+width,getHeight());
        }
    }
    @Override protected void onDraw(Canvas canvas){
        float y=getHeight()/2f;
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeWidth(ui.dp(4));
        paint.setColor(Ui.alpha(ui.muted,60));canvas.drawLine(edge(),y,getWidth()-edge(),y,paint);
        paint.setColor(ui.accent);canvas.drawLine(center(0),y,center(1),y,paint);
        for(int i=0;i<2;i++){
            float x=center(i);
            paint.setStyle(Paint.Style.FILL);
            if(active==i||thumbs[i].isFocused()){
                paint.setColor(Ui.alpha(ui.accent,42));canvas.drawCircle(x,y,ui.dp(15),paint);
            }
            paint.setColor(ui.accent);canvas.drawCircle(x,y,ui.dp(11),paint);
            paint.setColor(ui.bg);canvas.drawCircle(x,y,ui.dp(8),paint);
        }
    }
    @Override public boolean onInterceptTouchEvent(android.view.MotionEvent e){return true;}
    @Override public boolean onTouchEvent(MotionEvent event){
        float x=event.getX();
        switch(event.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                downX=x;
                active=Math.abs(x-center(0))<=Math.abs(x-center(1))?0:1;
                if(center(0)==center(1))active=-1;
                getParent().requestDisallowInterceptTouchEvent(true);
                invalidate();return true;
            case MotionEvent.ACTION_MOVE:case MotionEvent.ACTION_UP:
                if(active<0)active=x<=downX?0:1;
                int value=Math.round((x-edge())/span()*thumbs[active].getMax());
                thumbs[active].setProgress(active==0?Math.min(value,thumbs[1].getProgress()):Math.max(value,thumbs[0].getProgress()));
                if(event.getActionMasked()==MotionEvent.ACTION_MOVE)return true;
                performClick();break;
            case MotionEvent.ACTION_CANCEL:break;
            default:return true;
        }
        getParent().requestDisallowInterceptTouchEvent(false);active=-1;invalidate();return true;
    }
    @Override public boolean performClick(){super.performClick();return true;}
}
