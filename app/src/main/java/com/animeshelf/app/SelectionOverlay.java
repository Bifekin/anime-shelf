package com.animeshelf.app;
import android.content.Context;
import android.graphics.*;
import android.util.AttributeSet;
import android.view.View;

/** A subtle selection tint and a central white check, independent of the thumbnail. */
public final class SelectionOverlay extends View {
    final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);final Path check=new Path();
    public SelectionOverlay(Context c,AttributeSet attrs){super(c,attrs);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
    @Override protected void onDraw(Canvas canvas){super.onDraw(canvas);paint.setStyle(Paint.Style.FILL);paint.setColor(0x303f51b5);canvas.drawRect(0,0,getWidth(),getHeight(),paint);float side=Math.min(Ui.dp(getContext(),64),Math.min(getWidth(),getHeight())*.42f),cx=getWidth()/2f,cy=getHeight()/2f;paint.setColor(Color.WHITE);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(Math.max(Ui.dp(getContext(),3),side*.085f));paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeJoin(Paint.Join.ROUND);check.reset();check.moveTo(cx-side*.42f,cy);check.lineTo(cx-side*.1f,cy+side*.28f);check.lineTo(cx+side*.45f,cy-side*.32f);canvas.drawPath(check,paint);}
}
