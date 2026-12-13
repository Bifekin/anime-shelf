package com.animeshelf.app;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;

/** Wrap content-sized controls using their measured widths, including scaled text. */
final class SearchWrap extends LinearLayout {
    private final int gap,extraLimit;
    private boolean[] starts=new boolean[0];
    SearchWrap(Context c){this(c,false);}
    SearchWrap(Context c,boolean balance){
        super(c);gap=Ui.dp(c,7);extraLimit=balance?Ui.dp(c,32):0;
    }
    private void balance(int first,int end,int space,int count,int line){
        if(extraLimit==0||count==0)return;
        int extra=Math.min(extraLimit,space/count);
        for(int i=first;i<end;i++){
            View child=getChildAt(i);
            if(child.getVisibility()==GONE)continue;
            child.measure(MeasureSpec.makeMeasureSpec(child.getMeasuredWidth()+extra,MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(line,MeasureSpec.EXACTLY));
        }
    }
    @Override public void onViewAdded(View child){
        super.onViewAdded(child);
        if(starts.length<getChildCount())starts=new boolean[Math.max(8,getChildCount()*2)];
    }
    @Override protected void onMeasure(int width,int height){
        int available=MeasureSpec.getSize(width),x=0,y=0,line=0,first=0,count=0;
        int last=-1,previous=-1,visible=0;
        for(int i=0;i<getChildCount();i++){
            View child=getChildAt(i);
            if(child.getVisibility()==GONE)continue;
            measureChild(child,width,height);
            previous=last;last=i;visible++;
        }
        if(extraLimit>0&&visible==2){
            int half=Math.min(Ui.dp(getContext(),178),(available-gap)/2);
            int size=Math.max(getChildAt(previous).getMeasuredHeight(),getChildAt(last).getMeasuredHeight());
            if(getChildAt(previous).getMeasuredWidth()<=half&&getChildAt(last).getMeasuredWidth()<=half){
                for(int i=previous;i<=last;i++)if(getChildAt(i).getVisibility()!=GONE){
                    getChildAt(i).measure(MeasureSpec.makeMeasureSpec(half,MeasureSpec.EXACTLY),
                            MeasureSpec.makeMeasureSpec(size,MeasureSpec.EXACTLY));
                    starts[i]=false;
                }
                setMeasuredDimension(available,resolveSize(size,height));return;
            }
        }
        for(int i=0;i<getChildCount();i++){
            View child=getChildAt(i);if(child.getVisibility()==GONE)continue;
            // Move a penultimate item down if the last chip would otherwise sit alone.
            int pair=child.getMeasuredWidth()+gap+getChildAt(last).getMeasuredWidth();
            boolean keepPair=extraLimit>0&&i==previous&&count>=2&&pair<=available&&x+pair>available;
            starts[i]=x>0&&(x+child.getMeasuredWidth()>available||keepPair);
            if(starts[i]){
                balance(first,i,available-x+gap,count,line);
                y+=line;x=line=count=0;first=i;
            }
            count++;
            x+=child.getMeasuredWidth()+gap;line=Math.max(line,child.getMeasuredHeight());
        }
        balance(first,getChildCount(),available-x+gap,count,line);
        setMeasuredDimension(available,resolveSize(y+line,height));
    }
    @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
        int x=0,y=0,line=0;
        for(int i=0;i<getChildCount();i++){
            View child=getChildAt(i);if(child.getVisibility()==GONE)continue;int w=child.getMeasuredWidth(),h=child.getMeasuredHeight();
            if(starts[i]){y+=line;x=line=0;}
            child.layout(x,y,x+w,y+h);x+=w+gap;line=Math.max(line,h);
        }
    }
}