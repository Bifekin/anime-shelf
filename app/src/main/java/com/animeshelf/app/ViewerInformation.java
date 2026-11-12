package com.animeshelf.app;
import android.content.Context;
import android.util.AttributeSet;
import android.widget.ScrollView;
/** Wrap normal metadata; bound extreme tag lists so the photograph remains visible. */
public final class ViewerInformation extends ScrollView {
 public ViewerInformation(Context c,AttributeSet a){super(c,a);}
 @Override protected void onMeasure(int width,int height){int screen=Ui.dp(getContext(),getResources().getConfiguration().screenHeightDp);int limit=Math.max(Ui.dp(getContext(),72),(int)(screen*.48f));int available=MeasureSpec.getSize(height);if(available>0)limit=Math.min(limit,Math.max(Ui.dp(getContext(),72),(int)(available*.48f)));super.onMeasure(width,MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST));}
}
