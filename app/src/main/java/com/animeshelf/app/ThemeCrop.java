package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Same normalized overflow offsets as the renderer. Drag only moves the decoded preview. */
@android.annotation.SuppressLint("ViewConstructor") // Created only with an already decoded source.
final class ThemeCrop extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF destination = new RectF();
    private Bitmap source;
    private float x, y, touchX, touchY;

    interface Accept { void position(float x, float y); }

    static AlertDialog show(ThemeStudioActivity host, Bitmap bitmap, boolean header, float x, float y,
                            Accept accept) {
        SearchStyle s = new SearchStyle(host);
        var metrics = host.getResources().getDisplayMetrics();
        var cfg = host.getResources().getConfiguration();
        float ratio = header ? ThemePreview.bannerAspect(host)
                : metrics.widthPixels / (float) Math.max(1, metrics.heightPixels);
        int maxWidth = s.dp(Math.max(120, Math.min(464, cfg.screenWidthDp - 76)));
        int maxHeight = Math.max(s.dp(64), s.dp(cfg.screenHeightDp - (s.large ? 270 : 210)));
        int w = Math.min(maxWidth, Math.round(maxHeight * ratio));
        int h = Math.round(w / ratio);
        ThemeCrop crop = new ThemeCrop(host, bitmap, x, y);
        LinearLayout body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setPadding(s.dp(12), s.dp(12), s.dp(12), 0);
        FrameLayout canvas = new FrameLayout(host);
        canvas.setBackgroundColor(s.tone);
        canvas.addView(crop, new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
        body.addView(canvas, -1, h);
        TextView hint = s.text("拖动图片调整位置，也可使用方向键", 13, s.muted, false);
        hint.setPadding(0, s.dp(8), 0, 0);
        body.addView(hint, -2, -2);
        AlertDialog dialog = new AlertDialog.Builder(host).setTitle(header ? "调整头图" : "调整背景")
                .setView(body).setNegativeButton("取消", null).setNeutralButton("复位", null)
                .setPositiveButton("确定", (d, i) -> {
                    if (ThemeSpec.allowed(host)) accept.position(crop.x, crop.y);
                }).create();
        dialog.setOnDismissListener(d -> {
            crop.source = null;
            crop.invalidate();
        });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> crop.update(.5f, .5f));
        ActionStyle.dialog(dialog, false);
        return dialog;
    }

    ThemeCrop(Context c, Bitmap bitmap, float x, float y) {
        super(c);
        setFocusable(true);
        setContentDescription("拖动调整图片位置");
        source = bitmap;
        update(x, y);
    }

    private void update(float x, float y) {
        this.x = Math.max(0, Math.min(1, x));
        this.y = Math.max(0, Math.min(1, y));
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        if (source == null) return;
        float scale = Math.max(w/(float) source.getWidth(), h/(float) source.getHeight());
        destination.set(0, 0, source.getWidth() * scale, source.getHeight() * scale);
    }

    @Override protected void onDraw(Canvas c) {
        if (source == null) return;
        int w = getWidth(), h = getHeight();
        destination.offsetTo((w - destination.width()) * x, (h - destination.height()) * y);
        c.drawBitmap(source, null, destination, paint);
        paint.setColor(0x80ffffff);
        paint.setStrokeWidth(1f);
        for (int i = 1; i <= 2; i++) {
            c.drawLine(w*i/3f, 0, w*i/3f, h, paint);
            c.drawLine(0, h*i/3f, w, h*i/3f, paint);
        }
        paint.setColor(Color.WHITE);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            float dx = destination.width() - getWidth(), dy = destination.height() - getHeight();
            update(dx > 1 ? x + (touchX-event.getX())/dx : x,
                    dy > 1 ? y + (touchY-event.getY())/dy : y);
        }
        touchX = event.getX();
        touchY = event.getY();
        if (event.getActionMasked() == MotionEvent.ACTION_UP) performClick();
        return true;
    }

    @Override public boolean performClick() { return super.performClick(); }

    @Override public boolean onKeyDown(int key, KeyEvent event) {
        if (destination.width() - getWidth() > 1 && (key == KeyEvent.KEYCODE_DPAD_LEFT
                || key == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            update(x + (key == KeyEvent.KEYCODE_DPAD_LEFT ? -.05f : .05f), y);
        } else if (destination.height() - getHeight() > 1 && (key == KeyEvent.KEYCODE_DPAD_UP
                || key == KeyEvent.KEYCODE_DPAD_DOWN)) {
            update(x, y + (key == KeyEvent.KEYCODE_DPAD_UP ? -.05f : .05f));
        } else return super.onKeyDown(key, event);
        return true;
    }
}
