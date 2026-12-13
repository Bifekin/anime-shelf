package com.animeshelf.app;

import android.content.Context;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Keeps the original toolbar children and hit boxes. Only the count slot may wrap below them. */
public final class SelectionToolbar extends LinearLayout {
    private TextView title;
    private View slot;
    private int total=-1,calculatedWidth=-1,calculatedHeight;
    private float normal,chosen;
    private boolean separate;
    private CharSequence last;
    private final Paint measure=new Paint();

    public SelectionToolbar(Context c,AttributeSet attrs){super(c,attrs);}

    static void bind(TextView view,int count){
        if(TitleCountLayout.toolbarOf(view) instanceof SelectionToolbar bar){
            if(bar.title!=view||bar.total!=count){
                bar.calculatedWidth=-1;
                bar.slot=TitleCountLayout.slotOf(view);
                if(bar.title!=view)bar.normal=view.getTextSize();
                bar.total=count;
            }
            bar.title=view;
            bar.last=view.getText();
        }
    }
    private void size(float px){
        if(Math.abs(title.getTextSize()-px)>.1f)title.setTextSize(TypedValue.COMPLEX_UNIT_PX,px);
    }
    @Override protected void onMeasure(int w,int h){
        int height=Ui.dp(getContext(),56);
        int full=getPaddingRight()+getPaddingLeft();
        int row=MeasureSpec.makeMeasureSpec(height,MeasureSpec.EXACTLY);
        boolean counting=title!=null&&last==title.getText()&&slot.getVisibility()==VISIBLE;
        if(!counting){
            if(title!=null){size(normal);title=null;calculatedWidth=-1;}
            separate=false;
            super.onMeasure(w,row);
            return;
        }
        super.onMeasure(w,row);
        int available=slot.getMeasuredWidth()-slot.getPaddingLeft()-slot.getPaddingRight();
        if(slot==title)available=slot.getMeasuredWidth();
        available-=title.getCompoundPaddingLeft()+title.getCompoundPaddingRight();
        if(available!=calculatedWidth){
            calculatedWidth=available;
            measure.set(title.getPaint());
            String value=title.getText().toString();
            int split=value.indexOf('/');
            String rest=split<0?value:value.substring(split);
            int digits=Integer.toString(Math.max(0,total)).length();
            separate=true;
            chosen=normal;
            boolean fitsFull=false;
            for(int sp=0;sp<=4;sp++){
                float candidate=sp==0?normal:TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                        Math.max(14,Math.round(normal/getResources().getDisplayMetrics().scaledDensity)-sp),
                        getResources().getDisplayMetrics());
                candidate=Math.min(normal,candidate);
                measure.setTextSize(candidate);
                float max=0;
                for(char c='0';c<='9';c++)max=Math.max(max,measure.measureText(String.valueOf(c)));
                float width=split<0?measure.measureText(value):Math.max(measure.measureText(value),
                        max*digits+measure.measureText(" "+rest));
                if(!fitsFull&&Math.ceil(width)+2<=getMeasuredWidth()-full){
                    chosen=candidate;
                    fitsFull=true;
                }
                if(Math.ceil(width)+2<=available){
                    chosen=candidate;
                    separate=false;
                    break;
                }
            }
        }
        size(chosen);
        if(!separate){
            slot.measure(MeasureSpec.makeMeasureSpec(slot.getMeasuredWidth(),MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height,MeasureSpec.AT_MOST));
            return;
        }
        full=getMeasuredWidth()-full;
        slot.measure(MeasureSpec.makeMeasureSpec(full,MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED));
        calculatedHeight=Math.max(Ui.dp(getContext(),44),slot.getMeasuredHeight());
        slot.measure(MeasureSpec.makeMeasureSpec(full,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(calculatedHeight,MeasureSpec.EXACTLY));
        setMeasuredDimension(getMeasuredWidth(),height+calculatedHeight);
    }
    @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
        if(!separate){super.onLayout(changed,l,t,r,b);return;}
        // Preserve the left and right action clusters when the title occupies a second row.
        int height=getHeight()-calculatedHeight;
        int x=getPaddingLeft();
        for(int i=0;i<getChildCount();i++){
            View child=getChildAt(i);
            if(child==slot||child.getVisibility()==GONE)continue;
            LayoutParams params=(LayoutParams)child.getLayoutParams();
            if(i>indexOfChild(slot)){
                x=getWidth()-getPaddingRight();
                for(int j=getChildCount()-1;j>=i;j--){
                    View trailing=getChildAt(j);
                    if(trailing.getVisibility()!=GONE){
                        LayoutParams lp=(LayoutParams)trailing.getLayoutParams();
                        x-=trailing.getMeasuredWidth()+lp.leftMargin+lp.rightMargin;
                    }
                }
            }
            x+=params.leftMargin;
            int y=(height-child.getMeasuredHeight())/2;
            child.layout(x,y,x+child.getMeasuredWidth(),y+child.getMeasuredHeight());
            x+=child.getMeasuredWidth()+params.rightMargin;
        }
        int y=height+(calculatedHeight-slot.getMeasuredHeight())/2;
        slot.layout(getPaddingLeft(),y,getPaddingLeft()+slot.getMeasuredWidth(),y+slot.getMeasuredHeight());
    }
}
