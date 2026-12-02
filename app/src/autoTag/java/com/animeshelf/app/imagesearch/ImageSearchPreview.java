package com.animeshelf.app.imagesearch;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import com.animeshelf.app.R;
import com.animeshelf.app.Ui;

/** Draws normalized selection and evidence boxes relative to the fitted image. */
public final class ImageSearchPreview extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final RectF fit=new RectF();
    private final RectF area=new RectF();
    private Bitmap image;
    private RectF box;
    private boolean editable,dragging;
    private float originX,originY;

    public ImageSearchPreview(Context context) {
        super(context);
        setBackgroundColor(getResources().getColor(R.color.settings_background,context.getTheme()));
    }

    public void show(Bitmap image,RectF box,boolean editable) {
        this.image=image;
        this.box=box==null?null:new RectF(box);
        this.editable=editable;
        invalidate();
    }

    public RectF region() { return box==null?null:new RectF(box); }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (image==null) { fit.setEmpty(); return; }
        float scale=Math.min(getWidth()/(float)image.getWidth(),getHeight()/(float)image.getHeight());
        float w=scale*image.getWidth(),h=scale*image.getHeight();
        fit.set((getWidth()-w)/2,(getHeight()-h)/2,(getWidth()+w)/2,(getHeight()+h)/2);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        canvas.drawRect(fit,paint);
        canvas.drawBitmap(image,null,fit,paint);
        if (box==null) return;
        area.set(fit.left+box.left*fit.width(),fit.top+box.top*fit.height(),
                fit.left+box.right*fit.width(),fit.top+box.bottom*fit.height());
        if (editable) {
            paint.setColor(0x99000000);
            canvas.drawRect(fit.left,fit.top,fit.right,area.top,paint);
            canvas.drawRect(fit.left,area.bottom,fit.right,fit.bottom,paint);
            canvas.drawRect(fit.left,area.top,area.left,area.bottom,paint);
            canvas.drawRect(area.right,area.top,fit.right,area.bottom,paint);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dp(getContext(),4));
        paint.setColor(0xff171c28);
        canvas.drawRect(area,paint);
        paint.setStrokeWidth(Ui.dp(getContext(),2));
        paint.setColor(0xff7ee7e0);
        canvas.drawRect(area,paint);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!editable || fit.isEmpty()) return super.onTouchEvent(event);
        float x=Math.max(0,Math.min(1,(event.getX()-fit.left)/fit.width()));
        float y=Math.max(0,Math.min(1,(event.getY()-fit.top)/fit.height()));
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!fit.contains(event.getX(),event.getY())) return false;
                originX=x;
                originY=y;
                dragging=true;
                return true;
            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_UP:
                if (!dragging) return false;
                box=new RectF(Math.min(originX,x),Math.min(originY,y),Math.max(originX,x),Math.max(originY,y));
                invalidate();
                if (event.getActionMasked()==MotionEvent.ACTION_UP) { dragging=false; performClick(); }
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging=false;
                return true;
            default: return true;
        }
    }

    @Override public boolean performClick() { super.performClick(); return true; }
}
