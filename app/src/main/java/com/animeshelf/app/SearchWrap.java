package com.animeshelf.app;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;

/** Wrap content-sized controls using their measured widths, including scaled text. */
final class SearchWrap extends LinearLayout {
    private final int gap;
    SearchWrap(Context c){super(c);gap=Ui.dp(c,7);}
    @Override protected void onMeasure(int width,int height){
        int available=MeasureSpec.getSize(width),x=0,y=0,line=0;
        for(int i=0;i<getChildCount();i++){
            View child=getChildAt(i);if(child.getVisibility()==GONE)continue;measureChild(child,width,height);
            if(x>0&&x+child.getMeasuredWidth()>available){y+=line;x=line=0;}
            x+=child.getMeasuredWidth()+gap;line=Math.max(line,child.getMeasuredHeight());
        }
        setMeasuredDimension(available,resolveSize(y+line,height));
    }
    @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
        int x=0,y=0,line=0;
        for(int i=0;i<getChildCount();i++){
            View child=getChildAt(i);if(child.getVisibility()==GONE)continue;int w=child.getMeasuredWidth(),h=child.getMeasuredHeight();
            if(x>0&&x+w>r-l){y+=line;x=line=0;}
            child.layout(x,y,x+w,y+h);x+=w+gap;line=Math.max(line,h);
        }
    }
}