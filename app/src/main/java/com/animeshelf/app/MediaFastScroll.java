package com.animeshelf.app;

import android.graphics.*;
import android.text.*;
import android.view.MotionEvent;

/** Draws the handle and its drag preview above the media rows. */
final class MediaFastScroll {
    private final MediaGridView grid;
    private final PagedGrid pager;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text=new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path pointer=new Path();
    private final int handleHeight,trackInset,hitWidth;
    private int activePointer=-1;
    private float grabOffset,dragFraction;
    private String preview="";
    private boolean scheduled,moved;
    private final Runnable move=()->{scheduled=false;seek(false);};

    MediaFastScroll(MediaGridView grid,PagedGrid pager){
        this.grid=grid;this.pager=pager;
        handleHeight=dp(42);trackInset=dp(8);hitWidth=dp(23);
        text.setColor(Color.WHITE);
        text.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,14,
                grid.getResources().getDisplayMetrics()));
        text.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
    }

    private int dp(int value){return Ui.dp(grid.getContext(),value);}
    boolean dragging(){return activePointer!=-1;}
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
            if(!visible()||event.getX()<grid.getWidth()-hitWidth||event.getY()<top||event.getY()>top+handleHeight)
                return false;
            activePointer=event.getPointerId(0);
            moved=false;
            grabOffset=event.getY()-top;
            dragFraction=(top-trackInset)/range();
            preview=pager.label(pager.firstVisibleIndex());
            if(grid.getParent()!=null)grid.getParent().requestDisallowInterceptTouchEvent(true);
            grid.invalidate();
            return true;
        }
        if(!dragging())return false;
        int index=event.findPointerIndex(activePointer);
        if(action==MotionEvent.ACTION_MOVE&&index>=0){
            update(event.getY(index));
            if(moved&&!scheduled){scheduled=true;grid.postDelayed(move,48);}
        }else if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL
                ||action==MotionEvent.ACTION_POINTER_UP&&event.getPointerId(event.getActionIndex())==activePointer){
            grid.removeCallbacks(move);scheduled=false;
            if(action!=MotionEvent.ACTION_CANCEL&&index>=0){
                update(event.getY(index));
                if(moved)seek(true);
            }
            activePointer=-1;
            if(grid.getParent()!=null)grid.getParent().requestDisallowInterceptTouchEvent(false);
            grid.invalidate();
        }
        return true;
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
        grid.removeCallbacks(move);
        scheduled=false;
        if(dragging()&&grid.getParent()!=null)grid.getParent().requestDisallowInterceptTouchEvent(false);
        activePointer=-1;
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
        float maxWidth=Math.min(dp(240),bubbleRight-dp(12));
        if(maxWidth<dp(28))return;
        String value=TextUtils.ellipsize(preview,text,maxWidth-dp(20),TextUtils.TruncateAt.END).toString();
        float bubbleLeft=bubbleRight-text.measureText(value)-dp(20);
        paint.setColor(0xff343f77);
        canvas.drawRoundRect(bubbleLeft,middle-dp(19),bubbleRight,middle+dp(19),dp(12),dp(12),paint);
        pointer.reset();
        pointer.moveTo(bubbleRight-dp(2),middle-dp(5));
        pointer.lineTo(bubbleRight+dp(7),middle);
        pointer.lineTo(bubbleRight-dp(2),middle+dp(5));
        pointer.close();
        canvas.drawPath(pointer,paint);
        canvas.drawText(value,bubbleLeft+dp(10),middle-(text.ascent()+text.descent())*.5f,text);
    }
}
