package com.animeshelf.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.View;
import android.widget.TextView;

/**
 * Controllable marquee title view with readable pacing:
 * 1.8s initial hold -> 40dp/s scroll -> four em of blank space (at least 56dp) -> 1.2s pause.
 * Short titles and disabled/reduced-motion states remain completely IDLE with zero frame callbacks.
 */
public class MarqueeTitleView extends TextView {
    static final long INITIAL_HOLD_MS = 1800L;
    static final long LOOP_PAUSE_MS = 1200L;
    static final float MIN_GAP_DP = 56f;
    static final float GAP_EM = 4f;
    static final float SPEED_DP_PER_SEC = 40f;
    static final float EDGE_FADE_DP = 12f;
    private static final long MAX_DT_MS = 64L;

    enum State {
        IDLE,
        HOLD_INITIAL,
        SCROLLING,
        HOLD_LOOP
    }

    private final float minGapPx;
    private final Rect ink = new Rect();
    private float gapPx;
    private final float speedPxPerSec;
    private final boolean initialized;

    private State state = State.IDLE;
    private boolean marqueeEnabled = true;
    private boolean attached;
    private boolean overflowing;
    private boolean scheduledDelay;
    private boolean scheduledFrame;
    private float textWidth;
    private float offsetPx;
    private long lastTickMs;
    private String lastText = "";

    private final Runnable beginScrollRunnable = new Runnable() {
        @Override
        public void run() {
            scheduledDelay = false;
            if (!canAnimateNow() || (state != State.HOLD_INITIAL && state != State.HOLD_LOOP)) {
                enterIdle();
                return;
            }
            state = State.SCROLLING;
            lastTickMs = SystemClock.uptimeMillis();
            invalidate();
            scheduleNextFrame();
        }
    };

    private final Runnable frameTicker = new Runnable() {
        @Override
        public void run() {
            scheduledFrame = false;
            if (!canAnimateNow() || state != State.SCROLLING) {
                enterIdle();
                return;
            }
            long now = SystemClock.uptimeMillis();
            long dt = Math.max(0L, Math.min(now - lastTickMs, MAX_DT_MS));
            lastTickMs = now;
            advanceScroll(dt);
        }
    };

    public MarqueeTitleView(Context context) {
        this(context, null);
    }

    public MarqueeTitleView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public MarqueeTitleView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        float density = context.getResources().getDisplayMetrics().density;
        minGapPx = MIN_GAP_DP * density;
        speedPxPerSec = SPEED_DP_PER_SEC * density;
        initialized = true;
        super.setSingleLine(true);
        super.setMaxLines(1);
        super.setEllipsize(TextUtils.TruncateAt.END);
        setHorizontalFadingEdgeEnabled(true);
        setFadingEdgeLength(Math.round(EDGE_FADE_DP * density));
        CharSequence current = getText();
        lastText = current == null ? "" : current.toString();
        updateMetrics();
    }

    @Override
    public void setEllipsize(TextUtils.TruncateAt where) {
        if (where == TextUtils.TruncateAt.MARQUEE) {
            super.setEllipsize(TextUtils.TruncateAt.END);
            if (initialized) setMarqueeEnabled(true);
            return;
        }
        super.setEllipsize(where);
    }

    public void setMarqueeEnabled(boolean enabled) {
        if (marqueeEnabled == enabled) {
            if (enabled && state == State.IDLE && canAnimateNow()) {
                startInitialHold();
            }
            return;
        }
        marqueeEnabled = enabled;
        if (!enabled) {
            enterIdle();
        } else {
            resetMarquee();
        }
    }

    public boolean isMarqueeEnabled() {
        return marqueeEnabled;
    }

    public void resetMarquee() {
        stopCallbacks();
        offsetPx = 0f;
        updateMetrics();
        if (canAnimateNow()) {
            startInitialHold();
        } else {
            state = State.IDLE;
            invalidate();
        }
    }

    State state() {
        return state;
    }

    float offsetPx() {
        return offsetPx;
    }

    float textWidth() {
        return textWidth;
    }

    float gapPx() {
        return gapPx;
    }

    boolean isOverflowing() {
        return overflowing;
    }

    boolean hasPendingCallbacks() {
        return scheduledDelay || scheduledFrame;
    }

    boolean isMarqueeActive() {
        return state != State.IDLE && marqueeEnabled && overflowing;
    }

    private int availWidth() {
        return Math.max(0, getWidth() - getCompoundPaddingLeft() - getCompoundPaddingRight());
    }

    private void updateMetrics() {
        CharSequence text = getText();
        TextPaint paint = getPaint();
        if (text == null || text.length() == 0 || paint == null) {
            textWidth = 0f;
            overflowing = false;
            return;
        }
        textWidth = paint.measureText(text, 0, text.length());
        int avail = availWidth();
        overflowing = avail > 0 && textWidth > avail + 0.5f;
        gapPx = Math.max(minGapPx, GAP_EM * paint.getTextSize());
        if (overflowing) {
            // Keep the blank space between visible glyphs even when the ink extends
            // past the advance (italic text, punctuation or a fallback font).
            paint.getTextBounds(text, 0, text.length(), ink);
            gapPx += Math.max(0, -ink.left) + Math.max(0f, ink.right - textWidth);
        }
    }

    private boolean isSystemAnimationsDisabled() {
        try {
            float scale = Settings.Global.getFloat(
                    getContext().getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f);
            return scale <= 0f;
        } catch (Exception ignored) {
            return false;
        }
    }

    private boolean canAnimateNow() {
        return initialized
                && marqueeEnabled
                && overflowing
                && attached
                && isShown()
                && getWindowVisibility() == VISIBLE
                && !isSystemAnimationsDisabled();
    }

    private void stopCallbacks() {
        if (scheduledDelay) {
            removeCallbacks(beginScrollRunnable);
            scheduledDelay = false;
        }
        if (scheduledFrame) {
            removeCallbacks(frameTicker);
            scheduledFrame = false;
        }
    }

    private void enterIdle() {
        stopCallbacks();
        boolean changed = state != State.IDLE || offsetPx != 0f;
        state = State.IDLE;
        offsetPx = 0f;
        if (changed) invalidate();
    }

    private void startInitialHold() {
        stopCallbacks();
        offsetPx = 0f;
        state = State.HOLD_INITIAL;
        invalidate();
        scheduleDelayedScroll(INITIAL_HOLD_MS);
    }

    private void scheduleDelayedScroll(long delayMs) {
        stopCallbacks();
        scheduledDelay = true;
        postDelayed(beginScrollRunnable, delayMs);
    }

    private void scheduleNextFrame() {
        if (scheduledFrame) return;
        scheduledFrame = true;
        postOnAnimation(frameTicker);
    }

    private float cycleWidth() {
        return textWidth + gapPx;
    }

    void advanceScroll(long dtMs) {
        if (state != State.SCROLLING) return;
        float cycle = cycleWidth();
        if (cycle <= 0f) {
            enterIdle();
            return;
        }
        offsetPx += speedPxPerSec * (dtMs / 1000f);
        if (offsetPx >= cycle) {
            offsetPx = 0f;
            state = State.HOLD_LOOP;
            invalidate();
            scheduleDelayedScroll(LOOP_PAUSE_MS);
            return;
        }
        invalidate();
        scheduleNextFrame();
    }

    private void reconcileState(boolean textChanged) {
        if (!initialized) return;
        updateMetrics();
        if (!canAnimateNow()) {
            enterIdle();
            return;
        }
        if (textChanged || state == State.IDLE) {
            startInitialHold();
        }
    }

    @Override
    protected void onTextChanged(CharSequence text, int start, int lengthBefore, int lengthAfter) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter);
        if (!initialized) return;
        String current = text == null ? "" : text.toString();
        boolean changed = !current.equals(lastText);
        lastText = current;
        reconcileState(changed);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        reconcileState(false);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        reconcileState(false);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        reconcileState(false);
    }

    @Override
    protected void onDetachedFromWindow() {
        attached = false;
        enterIdle();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        reconcileState(false);
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        reconcileState(false);
    }

    @Override
    protected float getLeftFadingEdgeStrength() {
        return isMarqueeActive() && offsetPx > 0.5f ? 1f : 0f;
    }

    @Override
    protected float getRightFadingEdgeStrength() {
        return isMarqueeActive() ? 1f : 0f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!isMarqueeActive()) {
            super.onDraw(canvas);
            return;
        }
        CharSequence text = getText();
        if (text == null || text.length() == 0) return;

        TextPaint paint = getPaint();
        paint.setColor(getCurrentTextColor());
        paint.drawableState = getDrawableState();

        int padLeft = getCompoundPaddingLeft();
        int padRight = getCompoundPaddingRight();
        int clipRight = getWidth() - padRight;
        if (clipRight <= padLeft) return;

        float baseline = getBaseline();
        if (baseline < 0f) {
            Paint.FontMetrics fm = paint.getFontMetrics();
            baseline = (getHeight() - fm.bottom - fm.top) * 0.5f;
        }

        int save = canvas.save();
        canvas.clipRect(padLeft, 0, clipRight, getHeight());
        float x1 = padLeft - offsetPx;
        canvas.drawText(text, 0, text.length(), x1, baseline, paint);
        float x2 = x1 + cycleWidth();
        if (x2 < clipRight) {
            canvas.drawText(text, 0, text.length(), x2, baseline, paint);
        }
        canvas.restoreToCount(save);
    }
}
