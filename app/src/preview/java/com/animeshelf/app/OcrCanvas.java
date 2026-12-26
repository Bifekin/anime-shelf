package com.animeshelf.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.View;

/** The bitmap belongs to the session. Only the destination rectangle changes during zoom. */
final class OcrCanvas extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF image = new RectF(), box = new RectF(), previous = new RectF();
    private final RectF screen = new RectF(), lens = new RectF();
    private final float dp;
    private final int outline;
    private Bitmap bitmap;
    private int width, height;
    private boolean selecting, drawing, multi, panning, tap;
    private float anchorX, anchorY, lastX, lastY, span, zoom = 1;
    private Runnable changed;

    OcrCanvas(Context context) {
        super(context);
        dp = getResources().getDisplayMetrics().density;
        outline = GalleryPalette.opaqueBlend(GalleryPalette.accent(context), Color.WHITE, .55f);
        setBackgroundColor(context.getColor(R.color.settings_background));
        setFocusable(true);
        setClickable(true);
        setSaveEnabled(false);
    }

    void show(Bitmap bitmap, int width, int height, boolean selecting) {
        this.bitmap = bitmap;
        this.width = width;
        this.height = height;
        this.selecting = selecting;
        setContentDescription(selecting ? "原图框选，拖动画框，双指缩放或平移。按确定键建立选框，方向键移动，按住 Shift 调整大小"
                : "原图对照，点按缩放，拖动查看");
        setPointerIcon(PointerIcon.getSystemIcon(getContext(),
                selecting ? PointerIcon.TYPE_CROSSHAIR : PointerIcon.TYPE_GRAB));
        reset();
    }

    void clear() {
        bitmap = null;
        selecting = false;
        reset();
    }

    void onChange(Runnable changed) { this.changed = changed; }

    RectF selection() {
        return selecting && !drawing && !box.isEmpty() && OcrDecoder.valid(box, width, height)
                ? new RectF(box) : null;
    }

    void reset() {
        drawing = multi = panning = tap = false;
        box.setEmpty();
        previous.setEmpty();
        fit();
        update();
    }

    void highlight(RectF line) {
        if (selecting || bitmap == null) return;
        box.setEmpty();
        if (line != null && !line.isEmpty()) box.setIntersect(line, new RectF(0, 0, 1, 1));
        fit();
        invalidate();
    }

    private void update() {
        invalidate();
        if (changed != null) changed.run();
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        fit();
    }

    private void fit() {
        zoom = 1;
        image.setEmpty();
        if (bitmap == null || width <= 0 || height <= 0 || getWidth() == 0 || getHeight() == 0) return;
        float scale = Math.min(getWidth() / (float) width, getHeight() / (float) height);
        image.set(0, 0, width * scale, height * scale);
        image.offset((getWidth() - image.width()) / 2, (getHeight() - image.height()) / 2);
        if (!selecting && !box.isEmpty()) {
            float factor = Math.min(.85f * getWidth() / (box.width() * image.width()),
                    .55f * getHeight() / (box.height() * image.height()));
            transform(box.centerX(), box.centerY(), getWidth() / 2f, getHeight() / 2f, factor);
        }
    }

    private static float clamp(float n, float low, float high) {
        return Math.max(low, Math.min(n, high));
    }

    private float unitX(float x) { return clamp((x - image.left) / image.width(), 0, 1); }
    private float unitY(float y) { return clamp((y - image.top) / image.height(), 0, 1); }

    private void transform(float u, float v, float x, float y, float factor) {
        float next = clamp(zoom * factor, 1, 64);
        float w = image.width() * next / zoom, h = image.height() * next / zoom;
        zoom = next;
        float dx = getWidth() - w, dy = getHeight() - h;
        float left = dx >= 0 ? dx / 2 : clamp(x - w * u, dx, 0);
        float top = dy >= 0 ? dy / 2 : clamp(y - h * v, dy, 0);
        image.set(left, top, left + w, top + h);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (bitmap == null || bitmap.isRecycled() || image.isEmpty()) return;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        canvas.drawRect(image, paint);
        canvas.drawBitmap(bitmap, null, image, paint);
        if (!box.isEmpty()) {
            screen.set(image.left + box.left * image.width(), image.top + box.top * image.height(),
                    image.left + box.right * image.width(), image.top + box.bottom * image.height());
            if (selecting) {
                paint.setColor(0x80000000);
                canvas.drawRect(image.left, image.top, image.right, screen.top, paint);
                canvas.drawRect(image.left, screen.bottom, image.right, image.bottom, paint);
                canvas.drawRect(image.left, screen.top, screen.left, screen.bottom, paint);
                canvas.drawRect(screen.right, screen.top, image.right, screen.bottom, paint);
            } else screen.inset(-2 * dp, -2 * dp);
            frame(canvas, screen, selecting);
        }
        if (drawing) loupe(canvas);
    }

    private void frame(Canvas canvas, RectF rect, boolean handles) {
        for (int i = 0; i < 2; i++) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(i == 0 ? 0xe0000000 : outline);
            paint.setStrokeWidth((i == 0 ? 3 : 1.5f) * dp);
            canvas.drawRect(rect, paint);
            if (!handles) continue;
            paint.setStyle(Paint.Style.FILL);
            float radius = (i == 0 ? 4 : 3) * dp;
            canvas.drawCircle(rect.left, rect.top, radius, paint);
            canvas.drawCircle(rect.left, rect.bottom, radius, paint);
            canvas.drawCircle(rect.right, rect.top, radius, paint);
            canvas.drawCircle(rect.right, rect.bottom, radius, paint);
        }
    }

    /** Reuse the preview and clip the draw, without allocating a bitmap for each move. */
    private void loupe(Canvas canvas) {
        float w = Math.min(120 * dp, getWidth() * .4f), h = Math.min(72 * dp, getHeight() * .4f);
        float left = lastX > getWidth() / 2f ? 8 * dp : getWidth() - w - 8 * dp;
        lens.set(left, 8 * dp, left + w, 8 * dp + h);
        int save = canvas.save();
        canvas.clipRect(lens);
        canvas.drawColor(Color.WHITE);
        canvas.translate(lens.centerX(), lens.centerY());
        canvas.scale(2.5f, 2.5f);
        canvas.translate(-lastX, -lastY);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        canvas.drawBitmap(bitmap, null, image, paint);
        canvas.restoreToCount(save);
        frame(canvas, lens, false);
        paint.setStrokeWidth(2 * dp);
        paint.setColor(Color.BLACK);
        canvas.drawCircle(lens.centerX(), lens.centerY(), 5 * dp, paint);
        paint.setColor(Color.WHITE);
        paint.setStrokeWidth(dp);
        canvas.drawCircle(lens.centerX(), lens.centerY(), 5 * dp, paint);
    }

    private void startBox(float x, float y) {
        drawing = true;
        previous.set(box);
        anchorX = unitX(x);
        anchorY = unitY(y);
        // Pick the nearest corner, even when the hit targets overlap on a small signature.
        if (!box.isEmpty()) {
            float cx = anchorX < box.centerX() ? box.left : box.right;
            float cy = anchorY < box.centerY() ? box.top : box.bottom;
            if (Math.abs(cx - anchorX) * image.width() <= 14 * dp
                    && Math.abs(cy - anchorY) * image.height() <= 14 * dp) {
                anchorX = cx == box.left ? box.right : box.left;
                anchorY = cy == box.top ? box.bottom : box.top;
            } else box.setEmpty();
        }
        update();
    }

    private void endBox(boolean cancel) {
        if (!drawing) return;
        drawing = false;
        if (cancel) box.set(previous);
        else if (!OcrDecoder.valid(box, width, height)) box.setEmpty();
        update();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (image.isEmpty()) return false;
        int action = event.getActionMasked();
        float x = event.getX(), y = event.getY();
        if (action == MotionEvent.ACTION_DOWN) {
            multi = false;
            lastX = x;
            lastY = y;
            tap = !selecting && image.contains(x, y);
            anchorX = x;
            anchorY = y;
            panning = !selecting || event.isButtonPressed(MotionEvent.BUTTON_TERTIARY);
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            if (!panning && image.contains(x, y)) startBox(x, y);
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            endBox(true);
            return true;
        }
        if (event.getPointerCount() > 1) {
            // A pinch cancels the provisional stroke. Its trailing finger cannot start another.
            multi = true;
            endBox(true);
            if (event.getPointerCount() != 2) { span = 0; return true; }
            float midX = (x + event.getX(1)) / 2, midY = (y + event.getY(1)) / 2;
            float distance = (float) Math.hypot(x - event.getX(1), y - event.getY(1));
            if (action == MotionEvent.ACTION_MOVE && span > 0)
                transform(unitX(lastX), unitY(lastY), midX, midY, distance / span);
            span = distance;
            lastX = midX;
            lastY = midY;
            return true;
        }
        if (multi) return true;
        if (drawing) {
            box.set(anchorX, anchorY, unitX(x), unitY(y));
            box.sort();
            lastX = clamp(x, image.left, image.right);
            lastY = clamp(y, image.top, image.bottom);
            invalidate();
            if (action == MotionEvent.ACTION_UP) endBox(false);
        } else if (panning) {
            if (tap && Math.hypot(anchorX - x, anchorY - y) <= 6 * dp) {
                if (action == MotionEvent.ACTION_UP) performClick();
                return true;
            }
            tap = false;
            transform(unitX(lastX), unitY(lastY), x, y, 1);
            lastX = x;
            lastY = y;
        }
        return true;
    }

    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_SCROLL && !image.isEmpty() && !drawing) {
            float x = event.getX(), y = event.getY();
            transform(unitX(x), unitY(y), x, y, (float) Math.pow(1.25, event.getAxisValue(MotionEvent.AXIS_VSCROLL)));
            return true;
        }
        return super.onGenericMotionEvent(event);
    }

    @Override public boolean performClick() {
        super.performClick();
        if (image.isEmpty()) return false;
        if (selecting) {
            float x = unitX(getWidth() / 2f), y = unitY(getHeight() / 2f);
            float w = Math.min(x, 1 - x) / 2, h = Math.min(y, 1 - y) / 3;
            box.set(x - w, y - h, x + w, y + h);
            update();
        } else {
            transform(tap ? unitX(anchorX) : .5f, tap ? unitY(anchorY) : .5f,
                    getWidth() / 2f, getHeight() / 2f, zoom > 1 ? 1 / zoom : 2);
            tap = false;
        }
        return true;
    }

    @Override public boolean onKeyDown(int key, KeyEvent event) {
        if (selecting && !box.isEmpty() && !drawing) {
            float step = event.isCtrlPressed() ? 1 : 8;
            float dx = key == KeyEvent.KEYCODE_DPAD_LEFT ? -step / width : key == KeyEvent.KEYCODE_DPAD_RIGHT ? step / width : 0;
            float dy = key == KeyEvent.KEYCODE_DPAD_UP ? -step / height : key == KeyEvent.KEYCODE_DPAD_DOWN ? step / height : 0;
            if (dx != 0 || dy != 0) {
                if (event.isShiftPressed()) {
                    RectF next = new RectF(box.left, box.top, Math.min(1, box.right + dx), Math.min(1, box.bottom + dy));
                    if (OcrDecoder.valid(next, width, height)) box.set(next);
                } else box.offset(clamp(dx, -box.left, 1 - box.right), clamp(dy, -box.top, 1 - box.bottom));
                update();
                return true;
            }
        }
        return super.onKeyDown(key, event);
    }
}
