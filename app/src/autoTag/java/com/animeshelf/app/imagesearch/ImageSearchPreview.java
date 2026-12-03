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
    private static final int DRAW=0, MOVE=1, LEFT=2, RIGHT=4, TOP=8, BOTTOM=16;
    private int gesture;
    private RectF beforeDrag;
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
        if (editable) requestLayout();
        invalidate();
    }

    public RectF region() { return box==null?null:new RectF(box); }

    int cropHeightLimit() {
        return Ui.dp(getContext(),Math.max(1,getResources().getConfiguration().screenHeightDp*60/100));
    }

    @Override protected void onMeasure(int widthSpec,int heightSpec) {
        if (!editable||image==null) {
            super.onMeasure(widthSpec,heightSpec);
            return;
        }
        int maxWidth=MeasureSpec.getMode(widthSpec)==MeasureSpec.UNSPECIFIED?image.getWidth():MeasureSpec.getSize(widthSpec);
        int maxHeight=cropHeightLimit();
        if (MeasureSpec.getMode(heightSpec)!=MeasureSpec.UNSPECIFIED) maxHeight=Math.min(maxHeight,MeasureSpec.getSize(heightSpec));
        float scale=Math.min(maxWidth/(float)image.getWidth(),maxHeight/(float)image.getHeight());
        setMeasuredDimension(resolveSize(Math.round(image.getWidth()*scale),widthSpec),
                resolveSize(Math.round(image.getHeight()*scale),heightSpec));
    }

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
        if (editable) {
            paint.setStyle(Paint.Style.FILL);
            float radius=Ui.dp(getContext(),4);
            canvas.drawCircle(area.left,area.top,radius,paint);
            canvas.drawCircle(area.right,area.top,radius,paint);
            canvas.drawCircle(area.left,area.bottom,radius,paint);
            canvas.drawCircle(area.right,area.bottom,radius,paint);
        }
    }

    private int gestureAt(float x,float y) {
        if (box==null) return DRAW;
        float hit=Ui.dp(getContext(),16);
        float dx=Math.min(hit/fit.width(),box.width()/3);
        float dy=Math.min(hit/fit.height(),box.height()/3);
        if (x<box.left-dx||x>box.right+dx||y<box.top-dy||y>box.bottom+dy) return DRAW;
        int edges=0;
        if (Math.abs(x-box.left)<=dx) edges|=LEFT;
        else if (Math.abs(x-box.right)<=dx) edges|=RIGHT;
        if (Math.abs(y-box.top)<=dy) edges|=TOP;
        else if (Math.abs(y-box.bottom)<=dy) edges|=BOTTOM;
        return edges==0?MOVE:edges;
    }

    private void updateBox(float x,float y) {
        if (gesture==DRAW) {
            box.set(Math.min(originX,x),Math.min(originY,y),Math.max(originX,x),Math.max(originY,y));
        } else if (gesture==MOVE) {
            box.set(beforeDrag);
            box.offset(Math.max(-box.left,Math.min(1-box.right,x-originX)),
                    Math.max(-box.top,Math.min(1-box.bottom,y-originY)));
        } else {
            float dx=x-originX,dy=y-originY;
            float minW=Math.min(beforeDrag.width(),20f/image.getWidth());
            float minH=Math.min(beforeDrag.height(),20f/image.getHeight());
            if ((gesture&LEFT)!=0) box.left=Math.max(0,Math.min(box.right-minW,beforeDrag.left+dx));
            if ((gesture&RIGHT)!=0) box.right=Math.min(1,Math.max(box.left+minW,beforeDrag.right+dx));
            if ((gesture&TOP)!=0) box.top=Math.max(0,Math.min(box.bottom-minH,beforeDrag.top+dy));
            if ((gesture&BOTTOM)!=0) box.bottom=Math.min(1,Math.max(box.top+minH,beforeDrag.bottom+dy));
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!editable || fit.isEmpty()) return super.onTouchEvent(event);
        float x=Math.max(0,Math.min(1,(event.getX()-fit.left)/fit.width()));
        float y=Math.max(0,Math.min(1,(event.getY()-fit.top)/fit.height()));
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!fit.contains(event.getX(),event.getY())) return false;
                beforeDrag=region();
                gesture=gestureAt(x,y);
                if (box==null) box=new RectF(x,y,x,y);
                originX=x;
                originY=y;
                dragging=true;
                return true;
            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_UP:
                if (!dragging) return false;
                updateBox(x,y);
                invalidate();
                if (event.getActionMasked()==MotionEvent.ACTION_UP) { dragging=false; performClick(); }
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (dragging) box=beforeDrag;
                invalidate();
                dragging=false;
                return true;
            default: return true;
        }
    }

    @Override public boolean performClick() { super.performClick(); return true; }
}
