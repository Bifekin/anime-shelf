package com.animeshelf.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/** Renders and edits a normalized selection in the transformed preview's coordinates. */
final class CropOverlayView extends View {
    private static final int LEFT = 1, TOP = 2, RIGHT = 4, BOTTOM = 8, MOVE = 16, PAN = 32;
    private final RectF selected = new RectF(0, 0, 1, 1);
    private final RectF before = new RectF();
    private final RectF image = new RectF();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final ScaleGestureDetector pinch;
    private final float hitSize;
    private Bitmap preview;
    private ImageOrientation orientation = ImageOrientation.NORMAL;
    private Runnable changed = () -> {};
    private float ratio, zoom = 1, panX, panY, downX, downY, startPanX, startPanY, gridAlpha;
    private int drag;
    private boolean pinching;
    private ValueAnimator grid;

    CropOverlayView(Context context) {
        super(context);
        hitSize = Ui.dp(context, 24);
        setContentDescription("裁剪画布");
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                drag = 0;
                pinching = true;
                showGrid(true);
                return true;
            }

            @Override public boolean onScale(ScaleGestureDetector detector) {
                float previous = zoom;
                zoom = clamp(zoom * detector.getScaleFactor(), 1, 4);
                float factor = zoom / previous;
                float x = detector.getFocusX() - getWidth() / 2f;
                float y = detector.getFocusY() - getHeight() / 2f;
                panX = x - (x - panX) * factor;
                panY = y - (y - panY) * factor;
                invalidate();
                return true;
            }

            @Override public void onScaleEnd(ScaleGestureDetector detector) {
                updateBounds();
                showGrid(false);
            }
        });
        pinch.setQuickScaleEnabled(false);
    }

    void setPreview(Bitmap bitmap, Runnable listener) {
        preview = bitmap;
        changed = listener;
        update();
    }

    ImageOrientation orientation() { return orientation; }

    RectF sourceSelection() { return orientation.inverse().mapUnit(selected); }

    void transform(ImageOrientation action) {
        orientation = orientation.then(action);
        selected.set(action.mapUnit(selected));
        if (ratio > 0 && action.swapsAxes()) ratio = 1 / ratio;
        zoom = 1;
        panX = panY = 0;
        update();
    }

    void reset() {
        orientation = ImageOrientation.NORMAL;
        ratio = 0;
        zoom = 1;
        panX = panY = 0;
        selected.set(0, 0, 1, 1);
        update();
    }

    void setRatio(float value) {
        ratio = value;
        if (ratio > 0 && preview != null) {
            float normalized = normalizedRatio();
            float width = Math.min(1, normalized), height = Math.min(1, 1 / normalized);
            float cx = clamp(selected.centerX(), width / 2, 1 - width / 2);
            float cy = clamp(selected.centerY(), height / 2, 1 - height / 2);
            selected.set(cx - width / 2, cy - height / 2, cx + width / 2, cy + height / 2);
        }
        update();
    }

    private float normalizedRatio() {
        return ratio * (orientation.swapsAxes() ? (float)preview.getWidth() / preview.getHeight()
                : (float)preview.getHeight() / preview.getWidth());
    }

    private void update() {
        invalidate();
        changed.run();
    }

    private void updateBounds() {
        if (preview == null) return;
        int w = orientation.swapsAxes() ? preview.getHeight() : preview.getWidth();
        int h = orientation.swapsAxes() ? preview.getWidth() : preview.getHeight();
        float scale = Math.min((float)getWidth() / w, (float)getHeight() / h) * zoom;
        float halfW = scale * w / 2, halfH = scale * h / 2;
        float maxX = Math.max(0, halfW - getWidth() / 2f);
        float maxY = Math.max(0, halfH - getHeight() / 2f);
        panX = clamp(panX, -maxX, maxX);
        panY = clamp(panY, -maxY, maxY);
        float cx = getWidth() / 2f + panX, cy = getHeight() / 2f + panY;
        image.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH);
    }

    private RectF frame() {
        return new RectF(image.left + selected.left * image.width(), image.top + selected.top * image.height(),
                image.left + selected.right * image.width(), image.top + selected.bottom * image.height());
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.drawColor(0xff0b0f17);
        if (preview == null) return;
        updateBounds();
        if (image.isEmpty()) return;
        Matrix matrix = orientation.matrix(preview.getWidth(), preview.getHeight());
        float scale = image.width() / (orientation.swapsAxes() ? preview.getHeight() : preview.getWidth());
        matrix.postScale(scale, scale);
        matrix.postTranslate(image.left, image.top);
        paint.setColor(Color.WHITE);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawBitmap(preview, matrix, paint);

        RectF box = frame();
        int clip = canvas.save();
        canvas.clipRect(image);
        paint.setColor(0x99000000);
        canvas.drawRect(image.left, image.top, image.right, box.top, paint);
        canvas.drawRect(image.left, box.bottom, image.right, image.bottom, paint);
        canvas.drawRect(image.left, box.top, box.left, box.bottom, paint);
        canvas.drawRect(box.right, box.top, image.right, box.bottom, paint);
        canvas.restoreToCount(clip);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dp(getContext(), 1.5f));
        paint.setColor(Color.WHITE);
        canvas.drawRect(box, paint);
        paint.setStrokeWidth(Ui.dp(getContext(), 1));
        paint.setColor(Color.argb(Math.round(gridAlpha * 150), 255, 255, 255));
        for (int i = 1; i < 3; i++) {
            float x = box.left + box.width() * i / 3, y = box.top + box.height() * i / 3;
            canvas.drawLine(x, box.top, x, box.bottom, paint);
            canvas.drawLine(box.left, y, box.right, y, paint);
        }
        paint.setColor(Color.WHITE);
        paint.setStrokeWidth(Ui.dp(getContext(), 3.5f));
        float arm = Math.min(Ui.dp(getContext(), 20), Math.min(box.width(), box.height()) / 3);
        corner(canvas, box.left, box.top, arm, arm);
        corner(canvas, box.right, box.top, -arm, arm);
        corner(canvas, box.left, box.bottom, arm, -arm);
        corner(canvas, box.right, box.bottom, -arm, -arm);
        float handle = arm / 2;
        for (float x : new float[]{box.left, box.right})
            canvas.drawLine(x, box.centerY() - handle, x, box.centerY() + handle, paint);
        for (float y : new float[]{box.top, box.bottom})
            canvas.drawLine(box.centerX() - handle, y, box.centerX() + handle, y, paint);
    }

    private void corner(Canvas canvas, float x, float y, float dx, float dy) {
        canvas.drawLine(x, y, x + dx, y, paint);
        canvas.drawLine(x, y, x, y + dy, paint);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (preview == null || image.isEmpty()) return false;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) pinching = false;
        pinch.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                getParent().requestDisallowInterceptTouchEvent(true);
                before.set(selected);
                downX = event.getX();
                downY = event.getY();
                startPanX = panX;
                startPanY = panY;
                drag = hit(frame(), downX, downY);
            }
            case MotionEvent.ACTION_POINTER_DOWN -> {
                drag = 0;
                pinching = true;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (!pinching && drag != 0) {
                    showGrid(true);
                    dragTo(event.getX() - downX, event.getY() - downY);
                    update();
                }
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                drag = 0;
                pinching = false;
                showGrid(false);
                getParent().requestDisallowInterceptTouchEvent(false);
            }
        }
        return true;
    }

    private int hit(RectF box, float x, float y) {
        if (x < box.left - hitSize || x > box.right + hitSize
                || y < box.top - hitSize || y > box.bottom + hitSize) return PAN;
        int horizontal = Math.min(Math.abs(x - box.left), Math.abs(x - box.right)) <= hitSize
                ? (x < box.centerX() ? LEFT : RIGHT) : 0;
        int vertical = Math.min(Math.abs(y - box.top), Math.abs(y - box.bottom)) <= hitSize
                ? (y < box.centerY() ? TOP : BOTTOM) : 0;
        int edges = horizontal | vertical;
        return edges != 0 ? edges : box.contains(x, y) ? MOVE : PAN;
    }

    private void dragTo(float dx, float dy) {
        if (drag == PAN) {
            panX = startPanX + dx;
            panY = startPanY + dy;
            updateBounds();
            return;
        }
        float x = dx / image.width(), y = dy / image.height();
        selected.set(before);
        if (drag == MOVE) {
            selected.offset(clamp(x, -before.left, 1 - before.right), clamp(y, -before.top, 1 - before.bottom));
            return;
        }
        float minX = Math.min(before.width(), Math.min(.12f, hitSize / image.width()));
        float minY = Math.min(before.height(), Math.min(.12f, hitSize / image.height()));
        int sx = (drag & LEFT) != 0 ? -1 : (drag & RIGHT) != 0 ? 1 : 0;
        int sy = (drag & TOP) != 0 ? -1 : (drag & BOTTOM) != 0 ? 1 : 0;
        if (ratio == 0) {
            if (sx < 0) selected.left = clamp(before.left + x, 0, before.right - minX);
            if (sx > 0) selected.right = clamp(before.right + x, before.left + minX, 1);
            if (sy < 0) selected.top = clamp(before.top + y, 0, before.bottom - minY);
            if (sy > 0) selected.bottom = clamp(before.bottom + y, before.top + minY, 1);
            return;
        }
        float aspect = normalizedRatio();
        float ax = sx < 0 ? before.right : sx > 0 ? before.left : before.centerX();
        float ay = sy < 0 ? before.bottom : sy > 0 ? before.top : before.centerY();
        float maxW = sx < 0 ? ax : sx > 0 ? 1 - ax : 2 * Math.min(ax, 1 - ax);
        float maxH = sy < 0 ? ay : sy > 0 ? 1 - ay : 2 * Math.min(ay, 1 - ay);
        float deltaX = sx * x, deltaY = sy * y * aspect;
        float delta = sx == 0 ? deltaY : sy == 0 ? deltaX
                : Math.abs(deltaX) >= Math.abs(deltaY) ? deltaX : deltaY;
        float w = clamp(before.width() + delta, Math.max(minX, minY * aspect), Math.min(maxW, maxH * aspect));
        float h = w / aspect;
        float left = sx < 0 ? ax - w : sx > 0 ? ax : ax - w / 2;
        float top = sy < 0 ? ay - h : sy > 0 ? ay : ay - h / 2;
        selected.set(left, top, left + w, top + h);
    }

    private boolean gridVisible;
    private void showGrid(boolean visible) {
        if (gridVisible == visible) return;
        gridVisible = visible;
        if (grid != null) grid.cancel();
        grid = ValueAnimator.ofFloat(gridAlpha, visible ? 1 : 0);
        grid.setDuration(130);
        grid.addUpdateListener(animation -> {
            gridAlpha = (float)animation.getAnimatedValue();
            invalidate();
        });
        grid.start();
    }

    @Override protected void onDetachedFromWindow() {
        if (grid != null) grid.cancel();
        super.onDetachedFromWindow();
    }

    private static float clamp(float value, float min, float max) {
        return Math.min(max, Math.max(min, value));
    }
}
