package com.animeshelf.app;
import android.content.Context;
import android.util.AttributeSet;
import android.widget.TextView;

/** Wrap within the tile, reserving the original top badge area in every column count. */
public final class ThumbnailFilename extends TextView {
    public ThumbnailFilename(Context c,AttributeSet attrs){super(c,attrs);setHorizontallyScrolling(false);setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);}
    @Override protected void onMeasure(int width,int height){
        if(MeasureSpec.getMode(height)!=MeasureSpec.UNSPECIFIED){int available=MeasureSpec.getSize(height);int limit=Math.max(Ui.dp(getContext(),14),Math.min(available*2/3,available-Ui.dp(getContext(),40)));int lines=Math.max(1,(limit-getCompoundPaddingTop()-getCompoundPaddingBottom())/Math.max(1,getLineHeight()));if(getMaxLines()!=lines)setMaxLines(lines);height=MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST);}
        super.onMeasure(width,height);
    }
}
