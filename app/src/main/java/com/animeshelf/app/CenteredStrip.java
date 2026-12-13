package com.animeshelf.app;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.function.IntConsumer;

/** Tile spacing includes margins. Only a drag begun by the user can commit a new position. */
final class CenteredStrip extends RecyclerView.OnScrollListener {
    private final RecyclerView strip;
    private final LinearLayoutManager layout;
    private final IntConsumer change;
    private final int stride;
    private int selected=-1,candidate=-1;
    private boolean dragging;
    boolean comparison=true;
    private final Runnable settle=this::settleUserScroll;

    CenteredStrip(RecyclerView strip,int stride,IntConsumer change){
        this.strip=strip;
        this.stride=stride;
        this.change=change;
        layout=(LinearLayoutManager)strip.getLayoutManager();
        strip.setClipToPadding(false);
        strip.addOnScrollListener(this);

        strip.addItemDecoration(new RecyclerView.ItemDecoration(){
            final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override public void onDrawOver(@NonNull Canvas c,@NonNull RecyclerView parent,@NonNull RecyclerView.State state){
                if(selected<0||!comparison)return;
                int edge=Ui.dp(parent.getContext(),3);
                int x=(parent.getWidth()-stride)/2;
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(edge);
                paint.setColor(0xffb6ccff);
                c.drawRoundRect(x+edge,edge,x+stride-edge,parent.getHeight()-edge,edge*2,edge*2,paint);
                if(candidate>=0){
                    paint.setStyle(Paint.Style.FILL);
                    paint.setTextSize(Ui.dp(parent.getContext(),14));
                    paint.setTextAlign(Paint.Align.CENTER);
                    float cy=parent.getHeight()/2f;
                    paint.setColor(0xd5152138);
                    c.drawRoundRect(x+edge,cy-edge*4,x+stride-edge,cy+edge*4,edge,edge,paint);
                    paint.setColor(Color.WHITE);
                    c.drawText(Integer.toString(candidate+1),parent.getWidth()/2f,
                            cy-(paint.descent()+paint.ascent())/2f,paint);
                }
            }
        });
    }

    void center(int position){
        selected=position;
        strip.removeCallbacks(settle);
        dragging=false;
        candidate=-1;
        strip.stopScroll();
        if(position<0)return;
        int inset=Math.max(0,(strip.getWidth()-stride)/2);
        int pad=comparison?inset:0;
        if(strip.getPaddingLeft()!=pad)strip.setPadding(pad,0,pad,0);
        layout.scrollToPositionWithOffset(position,comparison?0:inset);
        strip.invalidate();
    }
    private View nearest(){
        View result=null;
        int best=Integer.MAX_VALUE;
        for(int i=0;i<strip.getChildCount();i++){
            View child=strip.getChildAt(i);
            int distance=Math.abs(child.getLeft()+child.getRight()-strip.getWidth());
            if(distance<best&&strip.getChildAdapterPosition(child)>=0){best=distance;result=child;}
        }
        return result;
    }
    @Override public void onScrolled(@NonNull RecyclerView view,int dx,int dy){
        if(!dragging)return;
        View center=nearest();
        if(center!=null)candidate=strip.getChildAdapterPosition(center);
    }
    @Override public void onScrollStateChanged(@NonNull RecyclerView view,int state){
        view.removeCallbacks(settle);
        if(comparison&&state==RecyclerView.SCROLL_STATE_DRAGGING)dragging=true;
        if(dragging&&state==RecyclerView.SCROLL_STATE_IDLE)view.post(settle);
    }
    private void settleUserScroll(){
        if(!dragging||strip.getScrollState()!=RecyclerView.SCROLL_STATE_IDLE||!strip.isAttachedToWindow())return;
        View center=nearest();
        int next=center==null?-1:strip.getChildAdapterPosition(center);
        dragging=false;
        candidate=-1;
        if(next<0||next==selected){center(selected);return;}
        strip.scrollBy((center.getLeft()+center.getRight()-strip.getWidth())/2,0);
        strip.invalidate();
        change.accept(next);
    }
}
