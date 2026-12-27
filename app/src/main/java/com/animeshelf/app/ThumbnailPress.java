package com.animeshelf.app;

import android.animation.ValueAnimator;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.ImageView;

/** Visual feedback only. The original cell receives the entire gesture without a delay. */
public final class ThumbnailPress implements View.OnTouchListener, View.OnAttachStateChangeListener, Runnable {
    private final View cell;
    private final ImageView image;
    private final int slop;
    private float x, y;
    private boolean pending, animating;

    private ThumbnailPress(View cell, ImageView image) {
        this.cell = cell;
        this.image = image;
        slop = ViewConfiguration.get(cell.getContext()).getScaledTouchSlop();
    }

    public static void attach(View cell, ImageView image) {
        ThumbnailPress press = new ThumbnailPress(cell, image);
        // The loader owns the unkeyed image tag. A rebind must also cancel any waiting press.
        image.setTag(R.id.image, press);
        cell.setOnTouchListener(press);
        cell.addOnAttachStateChangeListener(press);
    }

    public static void reset(ImageView image) {
        if (image.getTag(R.id.image) instanceof ThumbnailPress press) press.cancel();
        else restore(image);
    }

    private static void restore(ImageView image) {
        if (image.getScaleX() != 1f) image.setScaleX(1f);
        if (image.getScaleY() != 1f) image.setScaleY(1f);
    }

    private void cancel() {
        if (pending) {
            cell.removeCallbacks(this);
            pending = false;
        }
        if (animating) {
            image.animate().cancel();
            animating = false;
        }
        restore(image);
    }

    @Override public boolean onTouch(View v, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                cancel();
                x = event.getX();
                y = event.getY();
                pending = ValueAnimator.areAnimatorsEnabled() && cell.postDelayed(this, 50);
            }
            case MotionEvent.ACTION_MOVE -> {
                if ((pending || animating) && (event.getPointerCount() > 1
                        || Math.abs(event.getX() - x) > slop || Math.abs(event.getY() - y) > slop)) cancel();
            }
            case MotionEvent.ACTION_UP -> {
                if (pending) cancel();
                else if (animating) {
                    image.animate().cancel();
                    image.animate().scaleX(1f).scaleY(1f).setDuration(100).start();
                }
            }
            case MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> cancel();
        }
        return false;
    }

    @Override public void run() {
        if (!pending) return;
        pending = false;
        if (!cell.isEnabled() || !cell.isAttachedToWindow() || !image.isShown()) return;
        animating = true;
        image.animate().scaleX(.985f).scaleY(.985f).setDuration(70).start();
    }

    @Override public void onViewAttachedToWindow(View v) {}
    @Override public void onViewDetachedFromWindow(View v) { cancel(); }
}
