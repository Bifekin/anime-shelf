package com.animeshelf.app;
import android.content.Context;
import android.util.AttributeSet;
import android.graphics.Canvas;
import android.widget.TextView;
/** Keep textual accessibility while drawing identical, font-independent stars. */
public final class ThumbnailRating extends TextView {
 final MediaSymbols star=new MediaSymbols("star",true,true);
 public ThumbnailRating(Context c,AttributeSet attrs){super(c,attrs);}
 @Override protected void onDraw(Canvas canvas){int count=Math.min(5,getText().length());if(count==0)return;int side=Math.min(getHeight()-Ui.dp(getContext(),2),Ui.dp(getContext(),19));side=Math.min(side,getWidth()/count);int x=(getWidth()-side*count)/2,y=(getHeight()-side)/2;for(int n=0;n<count;n++){star.setBounds(x+n*side,y,x+(n+1)*side,y+side);star.draw(canvas);}}
}
