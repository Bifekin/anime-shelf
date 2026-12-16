package com.animeshelf.app;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;

/** Flow content-sized controls. Each action row aligns to the end, including after wrapping. */
public final class SearchWrap extends LinearLayout {
    private final int gap;
    private int[] widths=new int[0],heights=new int[0];

    public SearchWrap(Context c){this(c,Gravity.START);}
    SearchWrap(Context c,int gravity){this(c,gravity,gravity==Gravity.END?8:6);}
    SearchWrap(Context c,int gravity,int gapDp){
        super(c);
        setGravity(gravity|Gravity.CENTER_VERTICAL);
        gap=Ui.dp(c,gapDp);
    }

    @Override public void onViewAdded(View child){
        super.onViewAdded(child);
        if(widths.length<getChildCount()){
            int capacity=Math.max(8,getChildCount()*2);
            widths=new int[capacity];
            heights=new int[capacity];
        }
    }

    @Override protected void onMeasure(int width,int height){
        int count=getChildCount();
        int padding=getPaddingLeft()+getPaddingRight();
        int available=MeasureSpec.getMode(width)==MeasureSpec.UNSPECIFIED
                ?Integer.MAX_VALUE:Math.max(0,MeasureSpec.getSize(width)-padding);
        int last=-1,previous=-1;
        for(int i=0;i<count;i++){
            View child=getChildAt(i);
            if(child.getVisibility()==GONE)continue;
            measureChild(child,width,height);
            previous=last;last=i;
        }
        int start=-1,used=0,line=0,items=0,widest=0,total=0;
        for(int i=0;i<count;i++){
            View child=getChildAt(i);
            if(child.getVisibility()==GONE)continue;
            int w=child.getMeasuredWidth();
            // Keep the last two chips together if one would otherwise be left alone.
            int pair=w+gap+getChildAt(last).getMeasuredWidth();
            boolean keepPair=i==previous&&items>=2&&pair<=available&&used+gap+pair>available;
            if(items>0&&(used+gap+w>available||keepPair)){
                total+=line+gap;
                used=line=items=0;
            }
            widths[i]=-1;
            if(items==0)start=i;
            else used+=gap;
            used+=w;
            items++;
            line=Math.max(line,child.getMeasuredHeight());
            widths[start]=used;
            heights[start]=line;
            widest=Math.max(widest,used);
        }
        setMeasuredDimension(resolveSize(widest+padding,width),
                resolveSize(total+line+getPaddingTop()+getPaddingBottom(),height));
    }

    @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
        boolean rtl=getLayoutDirection()==LAYOUT_DIRECTION_RTL;
        boolean alignEnd=(getGravity()&Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)==Gravity.END;
        boolean right=alignEnd!=rtl;
        int x=0,y=getPaddingTop(),line=0;
        for(int i=0;i<getChildCount();i++){
            View child=getChildAt(i);
            if(child.getVisibility()==GONE)continue;
            if(widths[i]>=0){
                if(line>0)y+=line+gap;
                line=heights[i];
                x=right?getWidth()-getPaddingRight()-widths[i]:getPaddingLeft();
                if(rtl)x+=widths[i];
            }
            int w=child.getMeasuredWidth(),h=child.getMeasuredHeight();
            int left=rtl?x-w:x,top=y+(line-h)/2;
            child.layout(left,top,left+w,top+h);
            x+=rtl?-(w+gap):w+gap;
        }
    }
}
