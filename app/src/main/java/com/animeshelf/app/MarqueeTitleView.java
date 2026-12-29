package com.animeshelf.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Layout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

/** Static, end-ellipsized title. Tapping the ellipsis requests one pass of the full text. */
public class MarqueeTitleView extends TextView {
    static final float MIN_GAP_DP = 56f;
    static final float GAP_EM = 4f;
    static final float SPEED_DP_PER_SEC = 40f;
    static final float EDGE_FADE_DP = 12f;
    private static final long MAX_DT_MS = 64L;

    enum State { IDLE, SCROLLING }

    private enum Tap { TITLE, ELLIPSIS, CANCELLED }

    private final float minGapPx;
    private final Rect ink = new Rect();
    private float gapPx;
    private final float speedPxPerSec;
    private final boolean initialized;

    private State state = State.IDLE;
    private boolean marqueeEnabled = true;
    private boolean attached;
    private boolean overflowing;
    private Tap tap;
    private final Runnable clearTap = () -> tap = null;
    private boolean scheduledFrame;
    private float textWidth;
    private float offsetPx;
    private long lastTickMs;
    private String lastText = "";

    private final Runnable frameTicker = new Runnable() {
        @Override
        public void run() {
            scheduledFrame = false;
            if (state != State.SCROLLING || !canAnimateNow() || !ValueAnimator.areAnimatorsEnabled()) {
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
        if (marqueeEnabled == enabled) return;
        marqueeEnabled = enabled;
        resetMarquee();
    }

    public boolean isMarqueeEnabled() {
        return marqueeEnabled;
    }

    public void resetMarquee() {
        enterIdle();
        updateMetrics();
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
        return scheduledFrame;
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
        textWidth = TextUtils.isEmpty(text) ? 0f : paint.measureText(text, 0, text.length());
        int avail = availWidth();
        overflowing = avail > 0 && textWidth > avail + 0.5f;
        if (!hasOnClickListeners()) setClickable(marqueeEnabled && overflowing);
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
        return marqueeEnabled && overflowing && isEnabled() && attached
                && isShown() && getWindowVisibility() == VISIBLE;
    }

    private boolean hitsEllipsis(float x) {
        Layout layout = getLayout();
        int left = getCompoundPaddingLeft();
        int right = getWidth() - getCompoundPaddingRight();
        if (x < left || x >= right || layout == null || layout.getLineCount() == 0
                || layout.getEllipsisCount(0) == 0) return false;
        // Use TextView's actual truncation point, leaving the adjacent picker arrow alone.
        float start = left + layout.getPrimaryHorizontal(layout.getEllipsisStart(0)) - getScrollX();
        float center = start + layout.getParagraphDirection(0) * getPaint().measureText("…") / 2f;
        return Math.abs(x - center) <= Math.max(Ui.dp(getContext(), 18), getTextSize());
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            removeCallbacks(clearTap);
            if (marqueeEnabled && overflowing) {
                tap = hitsEllipsis(event.getX()) ? Tap.ELLIPSIS : Tap.TITLE;
            } else {
                tap = null;
            }
        } else if (tap != null && action == MotionEvent.ACTION_POINTER_DOWN) {
            tap = Tap.CANCELLED;
        } else if (action == MotionEvent.ACTION_UP && tap == Tap.ELLIPSIS && !hitsEllipsis(event.getX())) {
            tap = Tap.CANCELLED;
        }
        // Let View decide whether this was a click, long press, or cancelled gesture.
        boolean handled = super.dispatchTouchEvent(event);
        if (!handled || action == MotionEvent.ACTION_CANCEL) tap = null;
        else if (action == MotionEvent.ACTION_UP && tap != null) {
            // View can post performClick. Expire the hint after it, including on a long press.
            post(clearTap);
        }
        return handled;
    }

    @Override
    public boolean performClick() {
        Tap target = tap;
        tap = null;
        if (target == Tap.CANCELLED) return true;
        // Keyboard/accessibility activation keeps the original menu or selection action.
        if (target == Tap.TITLE || (target == null && hasOnClickListeners())) return super.performClick();
        return playOnce() || (target == Tap.ELLIPSIS && super.performClick());
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (!canAnimateNow() || !ValueAnimator.areAnimatorsEnabled()) return;
        // A title that already opens a menu keeps its primary accessibility action.
        int action = hasOnClickListeners() ? R.id.playTitleOnce : AccessibilityNodeInfo.ACTION_CLICK;
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                action, getResources().getString(R.string.title_play_once)));
    }

    @Override
    public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (action == R.id.playTitleOnce) return playOnce();
        return super.performAccessibilityAction(action, arguments);
    }

    private boolean playOnce() {
        if (!canAnimateNow()) return false;
        if (state == State.SCROLLING) return true;
        if (isSystemAnimationsDisabled() || !ValueAnimator.areAnimatorsEnabled()) return false;
        state = State.SCROLLING;
        lastTickMs = SystemClock.uptimeMillis();
        invalidate();
        scheduleNextFrame();
        return true;
    }

    private void enterIdle() {
        // Do not carry an in-flight ellipsis press across a media or mode change.
        if (tap == Tap.ELLIPSIS) tap = Tap.CANCELLED;
        if (scheduledFrame) {
            removeCallbacks(frameTicker);
            scheduledFrame = false;
        }
        if (state == State.IDLE) return;
        state = State.IDLE;
        offsetPx = 0f;
        invalidate();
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
            enterIdle();
            return;
        }
        invalidate();
        scheduleNextFrame();
    }

    private void reconcileState(boolean changed) {
        if (!initialized) return;
        float previousWidth = textWidth;
        updateMetrics();
        if (changed || textWidth != previousWidth || !overflowing) enterIdle();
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
        if (w != oldw) enterIdle();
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
        removeCallbacks(clearTap);
        tap = null;
        enterIdle();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != VISIBLE) enterIdle();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE) enterIdle();
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus) enterIdle();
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
