package com.animeshelf.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;

public class ZoomImageView extends ImageView {

    public interface OnSwipeListener {
        void onSwipeLeft();
        void onSwipeRight();
    }

    private static final float DOUBLE_TAP_ZOOM = 2.5f;
    private static final long DOUBLE_TAP_ANIM_MS = 220L;

    private final Matrix matrix = new Matrix();
    private final float[] values = new float[9];
    private float baseScale = 1f;
    private float minScale = 1f;
    private float maxScale = 5f;
    private boolean ready;
    private ValueAnimator zoomAnimator;
    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;
    private OnSwipeListener swipeListener;
    private Runnable swipeUpListener;
    private static final long QUICK_TAG_COOLDOWN_MS = 300L;
    private boolean quickTagCandidate;
    private boolean multiOrScaling;
    private long quickTagAfter;
    private String memoryKey;
    public void setMemoryKey(String key){memoryKey=key;}
    private void remember(){
        if(!ready||memoryKey==null||getDrawable()==null)return;
        Matrix inverse=new Matrix();if(!matrix.invert(inverse))return;
        float[] point={getWidth()/2f,getHeight()/2f};inverse.mapPoints(point);
        getContext().getSharedPreferences("viewPositions",0).edit().putFloat(memoryKey+"z",getScale()/baseScale)
            .putFloat(memoryKey+"x",point[0]/getDrawable().getIntrinsicWidth()).putFloat(memoryKey+"y",point[1]/getDrawable().getIntrinsicHeight()).apply();
    }


    public ZoomImageView(Context context) {
        super(context);
        init(context);
    }

    public ZoomImageView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public ZoomImageView(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        init(context);
    }

    private void cancelZoomAnimation() {
        if (zoomAnimator != null) {
            zoomAnimator.cancel();
            zoomAnimator = null;
        }
    }

    private void animateZoomTo(float targetScale, float focusX, float focusY) {
        cancelZoomAnimation();
        float startScale = getScale();
        if (startScale <= 0f || !Float.isFinite(startScale) || !Float.isFinite(targetScale)) return;
        float clampedTarget = Math.min(maxScale, Math.max(minScale, targetScale));
        if (Math.abs(clampedTarget - startScale) < 0.005f) return;
        Matrix startMatrix = new Matrix(matrix);
        ValueAnimator animator = ValueAnimator.ofFloat(startScale, clampedTarget);
        animator.setDuration(DOUBLE_TAP_ANIM_MS);
        animator.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
        animator.addUpdateListener(anim -> {
            if (!ready || getDrawable() == null) {
                anim.cancel();
                return;
            }
            float currentScale = (float) anim.getAnimatedValue();
            float ratio = currentScale / startScale;
            matrix.set(startMatrix);
            matrix.postScale(ratio, ratio, focusX, focusY);
            setImageMatrix(matrix);
            constrain();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }
            @Override
            public void onAnimationEnd(Animator animation) {
                if (zoomAnimator == animation) zoomAnimator = null;
                if (!cancelled) remember();
            }
        });
        zoomAnimator = animator;
        animator.start();
    }

    private void init(Context context) {
        setScaleType(ScaleType.MATRIX);
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(ScaleGestureDetector detector) {
                multiOrScaling = true;
                quickTagCandidate = false;
                cancelZoomAnimation();
                return true;
            }

            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                float factor = detector.getScaleFactor();
                matrix.getValues(values);
                float current = values[Matrix.MSCALE_X];
                float target = current * factor;
                if (target < minScale) factor = minScale / current;
                if (target > maxScale) factor = maxScale / current;
                matrix.postScale(factor, factor, detector.getFocusX(), detector.getFocusY());
                setImageMatrix(matrix);
                constrain();
                return true;
            }
        });
        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onSingleTapConfirmed(MotionEvent e){return performClick();}
            @Override public void onLongPress(MotionEvent e){performLongClick();}
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                if (e2.getPointerCount() > 1 || scaleDetector.isInProgress()) return false;
                cancelZoomAnimation();
                matrix.postTranslate(-dx, -dy);
                setImageMatrix(matrix);
                constrain();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                quickTagCandidate = false;
                Drawable d = getDrawable();
                if (!ready || d == null || d.getIntrinsicWidth() <= 0 || d.getIntrinsicHeight() <= 0) return false;
                matrix.getValues(values);
                float current = values[Matrix.MSCALE_X];
                float target = current > baseScale * 1.3f
                        ? baseScale
                        : Math.min(maxScale, Math.max(baseScale * DOUBLE_TAP_ZOOM, (float) getWidth() / d.getIntrinsicWidth()));
                animateZoomTo(target, e.getX(), e.getY());
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (e1 == null || e2 == null) return false;
                if (getScale() > baseScale * 1.15f) return false;
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                if (swipeListener != null && Math.abs(dx) > 90 && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                    if (dx < 0) swipeListener.onSwipeLeft();
                    else swipeListener.onSwipeRight();
                    return true;
                }
                if (swipeUpListener != null && quickTagCandidate && !multiOrScaling
                        && e2.getPointerCount() == 1 && zoomAnimator == null && atFitScale()
                        && vy < 0 && dy < -110 && Math.abs(dy) > Math.abs(dx) * 1.4f) {
                    swipeUpListener.run();
                    return true;
                }
                return false;
            }
        });
    }

    public void setOnSwipeListener(OnSwipeListener l) {
        swipeListener = l;
    }
    public void setOnSwipeUpListener(Runnable l) {
        swipeUpListener = l;
    }
    public boolean canPage(){return ready&&getScale()<=baseScale*1.05f;}

    @Override
    public void setImageBitmap(android.graphics.Bitmap bm) {
        super.setImageBitmap(bm);
        ready = false;
        if(matrix!=null)resetMatrix();
    }

    @Override
    public void setImageDrawable(Drawable drawable) {
        super.setImageDrawable(drawable);
        ready = false;
        // Drawable and matrix must change in the same UI turn, before the next frame.
        if(matrix!=null)resetMatrix();
    }

    /** Upgrade a preview without resetting a zoom or pan made while decoding. */
    public void replaceDrawablePreservingViewport(Drawable drawable){
        cancelZoomAnimation();
        float zoom=1,x=.5f,y=.5f;boolean preserve=ready&&getDrawable()!=null;
        if(preserve){
            Matrix inverse=new Matrix();preserve=matrix.invert(inverse);
            if(preserve){float[] center={getWidth()/2f,getHeight()/2f};inverse.mapPoints(center);zoom=getScale()/baseScale;x=center[0]/getDrawable().getIntrinsicWidth();y=center[1]/getDrawable().getIntrinsicHeight();}
        }
        setImageDrawable(drawable);
        if(preserve&&ready){
            float scale=Math.min(maxScale,Math.max(baseScale,baseScale*zoom));matrix.setScale(scale,scale);
            matrix.postTranslate(getWidth()/2f-x*drawable.getIntrinsicWidth()*scale,getHeight()/2f-y*drawable.getIntrinsicHeight()*scale);setImageMatrix(matrix);constrain();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        resetMatrix();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelZoomAnimation();
        super.onDetachedFromWindow();
    }

    public void resetMatrix() {
        cancelZoomAnimation();
        float fit = initialViewport(this, matrix, memoryKey);
        ready = fit > 0;
        if (!ready) return;
        minScale = baseScale = fit;
        maxScale = maxZoomScale(fit);
    }

    private static float maxZoomScale(float fit) {
        return Math.max(fit * 6f, 3f);
    }

    // Incoming pages and the zoomable image must agree before the first displayed frame.
    static float initialViewport(ImageView view, Matrix matrix, String memoryKey) {
        Drawable d = view.getDrawable();
        int w = view.getWidth(), h = view.getHeight();
        if (d == null || w <= 0 || h <= 0) return 0;
        float iw = d.getIntrinsicWidth(), ih = d.getIntrinsicHeight();
        if (iw <= 0 || ih <= 0) return 0;
        float fit = Math.min(w / iw, h / ih);
        float scale = fit, x = .5f, y = .5f;
        if (memoryKey != null) {
            var prefs = view.getContext().getSharedPreferences("viewPositions", 0);
            float zoom = prefs.getFloat(memoryKey + "z", 1);
            if (zoom > 1 && Float.isFinite(zoom)) {
                scale = Math.min(fit * zoom, maxZoomScale(fit));
                x = prefs.getFloat(memoryKey + "x", .5f);
                y = prefs.getFloat(memoryKey + "y", .5f);
            }
        }
        matrix.setScale(scale, scale);
        matrix.postTranslate(clampOffset(w, iw * scale, w / 2f - x * iw * scale),
                clampOffset(h, ih * scale, h / 2f - y * ih * scale));
        view.setImageMatrix(matrix);
        return fit;
    }

    private static float clampOffset(int frame, float length, float position) {
        if (length <= frame || !Float.isFinite(position)) return (frame - length) / 2f;
        return Math.min(0, Math.max(frame - length, position));
    }

    private float getScale() {
        matrix.getValues(values);
        return values[Matrix.MSCALE_X];
    }

    private void constrain() {
        Drawable d = getDrawable();
        if (d == null) return;
        float iw = d.getIntrinsicWidth();
        float ih = d.getIntrinsicHeight();
        if (iw <= 0 || ih <= 0) return;
        matrix.getValues(values);
        float scale = values[Matrix.MSCALE_X];
        float dw = iw * scale;
        float dh = ih * scale;
        float tx = values[Matrix.MTRANS_X];
        float ty = values[Matrix.MTRANS_Y];
        matrix.postTranslate(clampOffset(getWidth(), dw, tx) - tx, clampOffset(getHeight(), dh, ty) - ty);
        setImageMatrix(matrix);
    }

    private boolean atFitScale() {
        return ready && getScale() <= baseScale * 1.001f;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!ready) return super.onTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            gestureDetector.setIsLongpressEnabled(true);
            multiOrScaling = false;
            // Decide once at DOWN so a continued pinch cannot become an upward fling at lift-off.
            quickTagCandidate = event.getEventTime() >= quickTagAfter
                    && zoomAnimator == null && atFitScale();
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN || event.getPointerCount() > 1) {
            // Even a pinch clamped at the minimum scale owns this whole gesture.
            gestureDetector.setIsLongpressEnabled(false);
            multiOrScaling = true;
            quickTagCandidate = false;
        }
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (multiOrScaling) quickTagAfter = event.getEventTime() + QUICK_TAG_COOLDOWN_MS;
            quickTagCandidate = false;
            multiOrScaling = false;
            if (action == MotionEvent.ACTION_UP && zoomAnimator == null) remember();
        }
        return true;
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
