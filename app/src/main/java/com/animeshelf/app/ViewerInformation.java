package com.animeshelf.app;
import android.content.Context;
import android.util.AttributeSet;
import android.widget.ScrollView;
/** Wrap normal metadata; bound extreme tag lists so the photograph remains visible. */
public final class ViewerInformation extends ScrollView {
    private int reserved, playSize;

    public ViewerInformation(Context c,AttributeSet a){super(c,a);}

    void videoInsets(int reserved,int playSize){
        if(this.reserved==reserved&&this.playSize==playSize)return;
        this.reserved=reserved;
        this.playSize=playSize;
        requestLayout();
    }

    @Override protected void onMeasure(int width,int height){
        int screen=Ui.dp(getContext(),getResources().getConfiguration().screenHeightDp);
        int min=Ui.dp(getContext(),72);
        int limit=Math.max(min,(int)(screen*.48f));
        int available=MeasureSpec.getSize(height);
        if(available>0)limit=Math.min(limit,Math.max(min,(int)(available*.48f)));
        if(reserved>0&&available>0){
            // Measure the remaining space before layout. An in-layout request can
            // be coalesced by the parent, leaving the first frame over the timeline.
            int free=Math.max(0,available-reserved);
            int space=free>=playSize+Ui.dp(getContext(),48)?free-playSize:free;
            limit=Math.min(limit,space);
        }
        super.onMeasure(width,MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST));
    }
}
