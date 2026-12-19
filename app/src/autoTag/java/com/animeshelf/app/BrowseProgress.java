package com.animeshelf.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** A passive position indicator. A negative fraction means the section fits or is not laid out. */
final class BrowseProgress extends View {
    private final Paint paint=new Paint();
    private final int thickness;
    private float fraction=-1;
    private int end;

    BrowseProgress(Context context){
        super(context);
        thickness=height(context);
        paint.setColor(GalleryPalette.accent(context));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setFocusable(false);
        setClickable(false);
        setVisibility(INVISIBLE);
    }

    static int height(Context context){
        return Math.max(1,Math.round(2.5f*context.getResources().getDisplayMetrics().density));
    }

    void setFraction(float value){
        fraction=value>=0?Math.min(1f,value):-1;
        if(fraction<0){
            if(getVisibility()!=INVISIBLE)setVisibility(INVISIBLE);
            return;
        }
        int pixel=Math.round(getWidth()*fraction);
        if(getVisibility()!=VISIBLE)setVisibility(VISIBLE);
        if(pixel!=end){
            end=pixel;
            invalidate();
        }
    }

    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
        end=Math.round(w*Math.max(0,fraction));
    }

    @Override protected void onDraw(Canvas canvas){
        int width=getWidth(),bottom=getHeight(),top=Math.max(0,bottom-thickness);
        boolean rtl=getLayoutDirection()==LAYOUT_DIRECTION_RTL;
        int split=rtl?width-end:end;
        paint.setAlpha(31);
        canvas.drawRect(rtl?0:split,top,rtl?split:width,bottom,paint);
        paint.setAlpha(255);
        canvas.drawRect(rtl?split:0,top,rtl?width:split,bottom,paint);
    }
}
