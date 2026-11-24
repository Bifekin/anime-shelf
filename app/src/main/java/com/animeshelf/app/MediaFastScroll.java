package com.animeshelf.app;

import android.graphics.*;
import android.text.*;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

/** Draws the handle and its drag preview above the media rows. */
final class MediaFastScroll {
    private final MediaGridView grid;
    private final PagedGrid pager;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text=new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path pointer=new Path();
    private final int handleHeight,trackInset,hitWidth,hitPadding,touchSlop;
    private int activePointer=-1;
    private float grabOffset,dragFraction;
    private String preview="";
    private boolean scheduled,moved,armed;
    private MotionEvent pressed;
    private final Runnable move=()->{scheduled=false;seek(false);};
    private final Runnable hold=this::arm;

    MediaFastScroll(MediaGridView grid,PagedGrid pager){
        this.grid=grid;this.pager=pager;
        handleHeight=dp(44);trackInset=dp(8);hitWidth=dp(48);hitPadding=dp(10);
        touchSlop=ViewConfiguration.get(grid.getContext()).getScaledTouchSlop();
        text.setColor(Color.WHITE);
        text.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,14,
                grid.getResources().getDisplayMetrics()));
        text.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
    }

    private int dp(int value){return Ui.dp(grid.getContext(),value);}
    boolean dragging(){return armed;}
    private boolean visible(){
        return pager.total>0&&grid.getHeight()>2*trackInset+handleHeight
                &&(pager.total>pager.adapter.getCount()||grid.canScrollVertically(-1)||grid.canScrollVertically(1));
    }
    private int range(){return Math.max(1,grid.getHeight()-2*trackInset-handleHeight);}
    private float handleTop(){
        float fraction=dragging()?dragFraction:pager.scrollFraction();
        return trackInset+fraction*range();
    }

    boolean touch(MotionEvent event){
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            float top=handleTop();
            if(!visible()||event.getX()<grid.getWidth()-hitWidth||event.getY()<top-hitPadding||event.getY()>top+handleHeight+hitPadding)
                return false;
            activePointer=event.getPointerId(0);
            moved=false;
            grabOffset=event.getY()-top;
            dragFraction=(top-trackInset)/range();
            pressed=MotionEvent.obtain(event);
            grid.postDelayed(hold,ViewConfiguration.getLongPressTimeout());
            if(grid.getParent()!=null)grid.getParent().requestDisallowInterceptTouchEvent(true);
            grid.invalidate();
            return true;
        }
        if(activePointer==-1)return false;
        int index=event.findPointerIndex(activePointer);
        if(action==MotionEvent.ACTION_MOVE&&index>=0){
            if(!armed){
                if(pressed!=null&&Math.hypot(event.getX(index)-pressed.getX(),event.getY(index)-pressed.getY())>touchSlop){
                    MotionEvent down=pressed;
                    pressed=null;
                    reset();
                    grid.startRegularScroll(down);
                    down.recycle();
                    return false;
                }
                return true;
            }
            update(event.getY(index));
            if(moved&&!scheduled){scheduled=true;grid.postDelayed(move,48);}
        }else if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL
                ||action==MotionEvent.ACTION_POINTER_UP&&event.getPointerId(event.getActionIndex())==activePointer){
            grid.removeCallbacks(move);scheduled=false;
            if(armed&&action!=MotionEvent.ACTION_CANCEL&&index>=0){
                update(event.getY(index));
                if(moved)seek(true);
            }else if(!armed&&pressed!=null&&action==MotionEvent.ACTION_UP){
                grid.performGroupTap(pressed,event);
            }
            reset();
        }
        return true;
    }
    private void arm(){
        if(activePointer==-1||!visible()){reset();return;}
        armed=true;
        preview=pager.label(pager.firstVisibleIndex());
        grid.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        grid.invalidate();
    }

    private void update(float y){
        float fraction=Math.max(0,Math.min(1,(y-grabOffset-trackInset)/range()));
        moved|=Math.abs(fraction-dragFraction)*range()>=1;
        dragFraction=fraction;
        grid.invalidate();
    }

    private void seek(boolean release){
        if(!dragging())return;
        int target=Math.round(dragFraction*Math.max(0,pager.total-1));
        preview=pager.label(pager.seek(target));
        if(!release)grid.invalidate();
    }

    void scrolled(){
        if(dragging()&&!scheduled&&!pager.waitingForSeek())preview=pager.label(pager.firstVisibleIndex());
        grid.invalidate();
    }
    void reset(){
        grid.removeCallbacks(move);grid.removeCallbacks(hold);
        scheduled=false;
        if(activePointer!=-1&&grid.getParent()!=null)grid.getParent().requestDisallowInterceptTouchEvent(false);
        if(pressed!=null){pressed.recycle();pressed=null;}
        activePointer=-1;
        armed=false;
        grid.invalidate();
    }

    void draw(Canvas canvas){
        if(!visible())return;
        float right=grid.getWidth()-dp(3),top=handleTop(),width=dp(dragging()?8:5);
        paint.setColor(dragging()?0xffa6b3ff:0xa09097bd);
        canvas.drawRoundRect(right-width,top,right,top+handleHeight,dp(4),dp(4),paint);
        if(!dragging()||preview.isEmpty())return;
        float middle=top+handleHeight*.5f;
        float bubbleRight=right-width-dp(11);
        boolean path=pager.showsFullPath();
        float maxWidth=Math.min(dp(path?480:240),bubbleRight-dp(12));
        if(maxWidth<dp(28))return;
        int contentWidth=Math.max(1,(int)Math.min(maxWidth-dp(20),Math.ceil(text.measureText(preview))));
        int maxLines=path?Math.max(1,(grid.getHeight()-dp(32))/Math.max(1,(int)Math.ceil(text.getFontSpacing()))):1;
        StaticLayout label=StaticLayout.Builder.obtain(preview,0,preview.length(),text,contentWidth)
                .setIncludePad(false).setMaxLines(maxLines).setEllipsize(TextUtils.TruncateAt.END).build();
        float bubbleLeft=bubbleRight-contentWidth-dp(20);
        float bubbleHeight=Math.max(dp(38),label.getHeight()+dp(18));
        float bubbleTop=Math.max(dp(4),Math.min(grid.getHeight()-bubbleHeight-dp(4),middle-bubbleHeight/2));
        middle=Math.max(bubbleTop+dp(9),Math.min(bubbleTop+bubbleHeight-dp(9),middle));
        paint.setColor(0xff343f77);
        canvas.drawRoundRect(bubbleLeft,bubbleTop,bubbleRight,bubbleTop+bubbleHeight,dp(12),dp(12),paint);
        pointer.reset();
        pointer.moveTo(bubbleRight-dp(2),middle-dp(5));
        pointer.lineTo(bubbleRight+dp(7),middle);
        pointer.lineTo(bubbleRight-dp(2),middle+dp(5));
        pointer.close();
        canvas.drawPath(pointer,paint);
        int save=canvas.save();
        canvas.translate(bubbleLeft+dp(10),bubbleTop+(bubbleHeight-label.getHeight())/2);
        label.draw(canvas);
        canvas.restoreToCount(save);
    }
}
