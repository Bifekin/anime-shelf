package com.animeshelf.app;

import android.graphics.*;
import android.os.SystemClock;
import android.text.*;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import androidx.annotation.NonNull;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.Collections;

/**
 * Style A 3-state minimal thin-capsule fast scroller with floating drag preview
 * and dynamic Android 10+ right-edge system gesture exclusion.
 */
final class MediaFastScroll implements MediaRecyclerView.TouchOverlay {
    public interface SectionLabelProvider {
        String sectionLabel();
    }

    static final int STATE_RESTING = 0;
    static final int STATE_AWOKEN = 1;
    static final int STATE_DRAGGING = 2;

    static final long FAST_SCROLL_ARM_MS = 110L;
    static final long IDLE_COLLAPSE_MS = 1600L;
    private static final long STATE_EXPAND_MS = 120L;
    private static final long STATE_COLLAPSE_MS = 220L;
    private static final long BUBBLE_FADE_IN_MS = 110L;
    private static final long BUBBLE_FADE_OUT_MS = 220L;
    private static final float RESTING_ALPHA = 0.35f;

    private final int handleColorIdle, handleColorDrag;
    private final int handleBorderBaseAlpha;
    private final int bubbleFillAlpha, bubbleBorderAlpha, bubbleShadowAlpha;

    private final MediaRecyclerView grid;
    interface Target {
        int totalItems();
        int loadedItems();
        int firstVisibleIndex();
        float scrollFraction();
        int seek(int position);
        boolean waitingForSeek();
        void cancelPendingSeek();
        String label(int position);
        default boolean showsFullPath() { return false; }
    }
    private final Target pager;
    private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bubblePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bubbleBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bubbleShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF handleRect = new RectF();
    private final RectF bubbleRect = new RectF();
    private final RectF shadowRect = new RectF();

    private final int handleHeight, trackInset, hitWidth, hitPadding, touchSlop;
    private final int exclusionThrottleStep, exclusionPadV;
    private final float handleWidthResting, handleWidthAwoken, handleWidthDrag;
    private final float handleHeightResting, handleHeightAwoken, handleHeightDrag;
    private final float handleMarginRightResting, handleMarginRightAwoken, handleMarginRightDrag;
    private final float bubbleMarginRight, bubblePadH, bubblePadV, bubbleMinHeight, bubbleMaxRadius;
    private final float bubbleEdgeMargin, bubbleMaxWidthSingle, bubbleMaxWidthPath;
    private final float shadowExpand, shadowOffsetY;
    private final int bubbleMinWidth, bubbleTextPadH, bubbleTextPadV, lineStepHeight;

    private SectionLabelProvider sectionLabelProvider;
    private int state = STATE_RESTING;
    private float curWidth, curHeight, curMarginRight, curAlpha, curBorderAlpha;
    private float fromWidth, fromHeight, fromMarginRight, fromAlpha, fromBorderAlpha;
    private long stateAnimStart;
    private long stateAnimDuration;
    private boolean stateAnimating;

    private int lastExclusionState = -1;
    private int lastExclusionBucket = Integer.MIN_VALUE;

    private int activePointer = -1;
    private float grabOffset, dragFraction;
    private String preview = "";
    private boolean scheduled, moved, armed, settling;
    private int lastRequested = -1;
    private MotionEvent pressed;

    private float bubbleAlpha;
    private float fadeStartAlpha;
    private long fadeStartTime;
    private boolean fadingIn, fadingOut;

    private StaticLayout cachedLayout;
    private String cachedPreview = "";
    private int cachedContentWidth = -1;
    private int cachedMaxLines = -1;

    private final Runnable move = () -> { scheduled = false; seek(false); };
    private final Runnable hold = this::arm;
    private long collapseDeadline;
    private final Runnable idleCollapse = this::collapseWhenIdle;

    MediaFastScroll(MediaRecyclerView grid, Target pager) {
        this.grid = grid;
        this.pager = pager;
        handleHeight = dp(48);
        trackInset = dp(8);
        hitWidth = dp(44);
        hitPadding = dp(14);
        touchSlop = ViewConfiguration.get(grid.getContext()).getScaledTouchSlop();
        exclusionThrottleStep = Math.max(1, dp(8));
        exclusionPadV = dp(16);

        handleWidthResting = dp(3);
        handleWidthAwoken = dp(7);
        handleWidthDrag = dp(11);
        handleHeightResting = dp(40);
        handleHeightAwoken = dp(48);
        handleHeightDrag = dp(52);
        handleMarginRightResting = dp(4);
        handleMarginRightAwoken = dp(5);
        handleMarginRightDrag = dp(8);

        curWidth = handleWidthResting;
        curHeight = handleHeightResting;
        curMarginRight = handleMarginRightResting;
        curAlpha = RESTING_ALPHA;
        curBorderAlpha = 0f;

        bubbleMarginRight = dp(12);
        bubblePadH = dp(14);
        bubblePadV = dp(9);
        bubbleMinHeight = dp(38);
        bubbleMaxRadius = dp(19);
        bubbleEdgeMargin = dp(8);
        bubbleMaxWidthSingle = dp(240);
        bubbleMaxWidthPath = dp(480);
        shadowExpand = dp(2);
        shadowOffsetY = dp(2);
        bubbleMinWidth = dp(28);
        bubbleTextPadH = dp(28);
        bubbleTextPadV = dp(18);

        android.content.Context context = grid.getContext();
        handleColorIdle = context.getColor(R.color.fastscroll_handle_idle);
        handleColorDrag = context.getColor(R.color.fastscroll_handle_drag);
        int handleBorderColor = Ui.isLight(context) ? 0x66FFFFFF : 0x800B0E17;
        handleBorderBaseAlpha = Color.alpha(handleBorderColor);
        int bubbleFillColor = context.getColor(R.color.fastscroll_bubble_fill);
        int bubbleBorderColor = context.getColor(R.color.fastscroll_bubble_border);
        int bubbleShadowColor = context.getColor(R.color.fastscroll_bubble_shadow);
        int bubbleTextColor = context.getColor(R.color.fastscroll_bubble_text);
        bubbleFillAlpha = Color.alpha(bubbleFillColor);
        bubbleBorderAlpha = Color.alpha(bubbleBorderColor);
        bubbleShadowAlpha = Color.alpha(bubbleShadowColor);

        handlePaint.setStyle(Paint.Style.FILL);
        handleBorderPaint.setStyle(Paint.Style.STROKE);
        handleBorderPaint.setStrokeWidth(Math.max(1f, dp(1)));
        handleBorderPaint.setColor(handleBorderColor);
        bubblePaint.setStyle(Paint.Style.FILL);
        bubblePaint.setColor(bubbleFillColor);
        bubbleBorderPaint.setStyle(Paint.Style.STROKE);
        bubbleBorderPaint.setStrokeWidth(Math.max(1f, dp(1)));
        bubbleBorderPaint.setColor(bubbleBorderColor);
        bubbleShadowPaint.setStyle(Paint.Style.FILL);
        bubbleShadowPaint.setColor(bubbleShadowColor);

        text.setColor(bubbleTextColor);
        text.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 14,
                grid.getResources().getDisplayMetrics()));
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        lineStepHeight = Math.max(1, (int) Math.ceil(text.getFontSpacing()));

        grid.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(@NonNull View v) {}

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {
                if (armed || settling) pager.cancelPendingSeek();
                reset();
            }
        });
    }

    public void setSectionLabelProvider(SectionLabelProvider provider) {
        sectionLabelProvider = provider;
    }

    boolean hasSectionLabelProvider() {
        return sectionLabelProvider != null;
    }

    private int dp(int value) { return Ui.dp(grid.getContext(), value); }
    int state() { return state; }
    boolean dragging() { return armed; }
    @Override public boolean isDragging() { return dragging(); }
    @Override public boolean isSeeking() { return pager != null && pager.waitingForSeek(); }
    @Override public boolean onTouch(MotionEvent event) { return touch(event); }
    @Override public void onDraw(Canvas canvas) { draw(canvas); }

    private boolean visible() {
        return pager != null && pager.totalItems() > 0 && grid.getHeight() > 2 * trackInset + handleHeight
                && (pager.totalItems() > pager.loadedItems() || grid.canScrollVertically(-1) || grid.canScrollVertically(1));
    }

    private int range() { return Math.max(1, grid.getHeight() - 2 * trackInset - handleHeight); }

    private float handleTop() {
        // A jump finishes on the next layout, sometimes after a new page is read.
        // Never show the previous viewport in between the release and that layout.
        if (settling && !pager.waitingForSeek() && !grid.isLayoutRequested()
                && !grid.hasPendingAdapterUpdates()) settling = false;
        float fraction = dragging() || settling ? dragFraction : (pager != null ? pager.scrollFraction() : 0f);
        return trackInset + fraction * range();
    }

    private float targetWidth(int s) {
        return s == STATE_DRAGGING ? handleWidthDrag : (s == STATE_AWOKEN ? handleWidthAwoken : handleWidthResting);
    }

    private float targetHeight(int s) {
        return s == STATE_DRAGGING ? handleHeightDrag : (s == STATE_AWOKEN ? handleHeightAwoken : handleHeightResting);
    }

    private float targetMarginRight(int s) {
        return s == STATE_DRAGGING ? handleMarginRightDrag : (s == STATE_AWOKEN ? handleMarginRightAwoken : handleMarginRightResting);
    }

    private float targetAlpha(int s) {
        return s == STATE_RESTING ? RESTING_ALPHA : 1f;
    }

    private float targetBorderAlpha(int s) {
        return s == STATE_RESTING ? 0f : 1f;
    }

    private void setState(int nextState) {
        if (state == nextState) {
            updateGestureExclusion();
            return;
        }
        stepVisualState();
        fromWidth = curWidth;
        fromHeight = curHeight;
        fromMarginRight = curMarginRight;
        fromAlpha = curAlpha;
        fromBorderAlpha = curBorderAlpha;
        state = nextState;
        stateAnimStart = SystemClock.uptimeMillis();
        stateAnimDuration = (nextState == STATE_RESTING || nextState == STATE_AWOKEN && fromWidth > handleWidthAwoken)
                ? STATE_COLLAPSE_MS : STATE_EXPAND_MS;
        stateAnimating = true;
        updateGestureExclusion();
        grid.postInvalidateOnAnimation();
    }

    private void snapToResting() {
        state = STATE_RESTING;
        stateAnimating = false;
        curWidth = handleWidthResting;
        curHeight = handleHeightResting;
        curMarginRight = handleMarginRightResting;
        curAlpha = RESTING_ALPHA;
        curBorderAlpha = 0f;
    }

    private void stepVisualState() {
        float tw = targetWidth(state);
        float th = targetHeight(state);
        float tm = targetMarginRight(state);
        float ta = targetAlpha(state);
        float tb = targetBorderAlpha(state);
        if (!stateAnimating) {
            curWidth = tw;
            curHeight = th;
            curMarginRight = tm;
            curAlpha = ta;
            curBorderAlpha = tb;
            return;
        }
        long elapsed = SystemClock.uptimeMillis() - stateAnimStart;
        float t = stateAnimDuration <= 0 ? 1f : Math.max(0f, Math.min(1f, elapsed / (float) stateAnimDuration));
        float ease = 1f - (1f - t) * (1f - t);
        curWidth = fromWidth + (tw - fromWidth) * ease;
        curHeight = fromHeight + (th - fromHeight) * ease;
        curMarginRight = fromMarginRight + (tm - fromMarginRight) * ease;
        curAlpha = fromAlpha + (ta - fromAlpha) * ease;
        curBorderAlpha = fromBorderAlpha + (tb - fromBorderAlpha) * ease;
        if (t >= 1f) {
            curWidth = tw;
            curHeight = th;
            curMarginRight = tm;
            curAlpha = ta;
            curBorderAlpha = tb;
            stateAnimating = false;
        } else {
            grid.postInvalidateOnAnimation();
        }
    }

    private void scheduleIdleCollapse() {
        if (state != STATE_AWOKEN || armed || activePointer != -1) return;
        // Keep one timer throughout a fling. Refresh its deadline without walking and
        // modifying the main MessageQueue on every scroll event.
        boolean pending = collapseDeadline != 0;
        collapseDeadline = SystemClock.uptimeMillis() + IDLE_COLLAPSE_MS;
        if (!pending) grid.postDelayed(idleCollapse, IDLE_COLLAPSE_MS);
    }

    private void collapseWhenIdle() {
        long remaining = collapseDeadline - SystemClock.uptimeMillis();
        if (remaining > 0) {
            grid.postDelayed(idleCollapse, remaining);
            return;
        }
        collapseDeadline = 0;
        if (!armed && activePointer == -1 && state == STATE_AWOKEN) setState(STATE_RESTING);
    }

    private void cancelIdleCollapse() {
        if (collapseDeadline == 0) return;
        collapseDeadline = 0;
        grid.removeCallbacks(idleCollapse);
    }

    private void updateGestureExclusion() {
        boolean active = (state == STATE_AWOKEN || state == STATE_DRAGGING) && visible();
        if (!active) {
            if (lastExclusionState != STATE_RESTING) {
                clearGestureExclusion();
            }
            return;
        }
        updateGestureExclusion(handleTop());
    }

    private void updateGestureExclusion(float topPosition) {
        int w = grid.getWidth();
        int h = grid.getHeight();
        if (w <= 0 || h <= 0) return;
        int topPx = Math.round(topPosition);
        int bucket = topPx / exclusionThrottleStep;
        if (lastExclusionState == state && lastExclusionBucket == bucket) {
            return;
        }
        lastExclusionState = state;
        lastExclusionBucket = bucket;
        int left = Math.max(0, w - hitWidth);
        int top = Math.max(0, topPx - exclusionPadV);
        int bottom = Math.min(h, topPx + handleHeight + exclusionPadV);
        grid.setSystemGestureExclusionRects(Collections.singletonList(new Rect(left, top, w, bottom)));
    }

    private void clearGestureExclusion() {
        lastExclusionState = STATE_RESTING;
        lastExclusionBucket = Integer.MIN_VALUE;
        grid.setSystemGestureExclusionRects(Collections.emptyList());
    }

    private String resolvePreview(int targetIndex, boolean seeking) {
        if (sectionLabelProvider == null) {
            if (pager == null) return "";
            String fallback = pager.label(targetIndex);
            return fallback == null ? "" : fallback;
        }
        if (seeking && pager != null) {
            String targetLabel = pager.label(targetIndex);
            return targetLabel == null ? "" : targetLabel;
        }
        String label = sectionLabelProvider.sectionLabel();
        return label == null ? "" : label;
    }

    boolean touch(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            boolean canGrab = state != STATE_RESTING && visible();
            float top = canGrab ? handleTop() : 0f;
            if (settling) {
                if (pager.waitingForSeek()) pager.cancelPendingSeek();
                settling = false;
            }
            if (!canGrab || event.getX() < grid.getWidth() - hitWidth
                    || event.getY() < top - hitPadding
                    || event.getY() > top + handleHeight + hitPadding) {
                return false;
            }
            activePointer = event.getPointerId(0);
            moved = false;
            lastRequested = -1;
            grabOffset = event.getY() - top;
            dragFraction = (top - trackInset) / range();
            pager.cancelPendingSeek();
            grid.stopScroll();
            pressed = MotionEvent.obtain(event);
            cancelIdleCollapse();
            grid.postDelayed(hold, FAST_SCROLL_ARM_MS);
            if (grid.getParent() != null) grid.getParent().requestDisallowInterceptTouchEvent(true);
            grid.invalidate();
            return true;
        }
        if (activePointer == -1) return false;
        int index = event.findPointerIndex(activePointer);
        if (action == MotionEvent.ACTION_MOVE && index >= 0) {
            if (!armed) {
                if (pressed != null && Math.hypot(event.getX(index) - pressed.getX(), event.getY(index) - pressed.getY()) > touchSlop) {
                    MotionEvent down = pressed;
                    pressed = null;
                    cancelPendingHold();
                    grid.startRegularScroll(down);
                    down.recycle();
                    return false;
                }
                return true;
            }
            update(event.getY(index));
            if (moved && !scheduled && targetIndex() != lastRequested) {
                scheduled = true;
                grid.postDelayed(move, 48);
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                || action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == activePointer) {
            grid.removeCallbacks(move);
            scheduled = false;
            boolean wasArmed = armed;
            if (wasArmed && action != MotionEvent.ACTION_CANCEL && index >= 0) {
                update(event.getY(index));
                if (moved) seek(true);
                settling = moved;
            } else if (wasArmed) {
                pager.cancelPendingSeek();
            }
            finishDrag(wasArmed);
        }
        return true;
    }

    private void cancelPendingHold() {
        grid.removeCallbacks(hold);
        grid.removeCallbacks(move);
        scheduled = false;
        if (activePointer != -1 && grid.getParent() != null) {
            grid.getParent().requestDisallowInterceptTouchEvent(false);
        }
        activePointer = -1;
        armed = false;
        if (state == STATE_AWOKEN) {
            scheduleIdleCollapse();
        }
        grid.invalidate();
    }

    private void arm() {
        if (activePointer == -1 || !visible()) { reset(); return; }
        armed = true;
        grid.beginFastScroll();
        cancelIdleCollapse();
        setState(STATE_DRAGGING);
        preview = resolvePreview(pager.firstVisibleIndex(), false);
        fadingOut = false;
        if (!preview.isEmpty()) {
            fadingIn = true;
            fadeStartAlpha = bubbleAlpha;
            fadeStartTime = SystemClock.uptimeMillis();
        } else {
            fadingIn = false;
            bubbleAlpha = 0f;
        }
        try {
            if (!Haptics.perform(grid, HapticFeedbackConstants.CLOCK_TICK)) {
                Haptics.perform(grid, HapticFeedbackConstants.LONG_PRESS);
            }
        } catch (RuntimeException ignored) {}
        grid.invalidate();
    }

    private int targetIndex() {
        return pager == null || pager.totalItems() <= 0 ? 0
                : Math.round(dragFraction * Math.max(0, pager.totalItems() - 1));
    }

    private void update(float y) {
        float fraction = Math.max(0, Math.min(1, (y - grabOffset - trackInset) / range()));
        if (fraction == dragFraction || (fraction > 0 && fraction < 1
                && Math.abs(fraction - dragFraction) * range() < dp(1))) return;
        moved = true;
        dragFraction = fraction;
        if (dragging() && pager != null) {
            int target = targetIndex();
            // Invalidate the previous load now, not at the next throttled request.
            if (target != lastRequested && pager.waitingForSeek()) {
                pager.cancelPendingSeek();
                lastRequested = -1;
            }
            // Live 120Hz sampled-anchor preview without waiting for the 48ms page-load throttle.
            String next = resolvePreview(target, true);
            boolean wasEmpty = preview.isEmpty();
            preview = next;
            if (wasEmpty && !preview.isEmpty() && !fadingIn && bubbleAlpha < 1f) {
                fadingIn = true;
                fadeStartAlpha = bubbleAlpha;
                fadeStartTime = SystemClock.uptimeMillis();
            }
        }
        updateGestureExclusion();
        grid.invalidate();
    }

    private void seek(boolean release) {
        if (!dragging()) return;
        int target = targetIndex();
        if (target == lastRequested) return;
        lastRequested = target;
        int landed = pager.seek(target);
        // A local scrollToPositionWithOffset is deferred until layout too.
        // The currently visible section is still the previous one on this frame.
        preview = resolvePreview(landed, true);
        if (!release) grid.invalidate();
    }

    void scrolled() {
        if (!dragging() && (state == STATE_AWOKEN || visible())) {
            if (state != STATE_AWOKEN) setState(STATE_AWOKEN);
            scheduleIdleCollapse();
        }
        syncPosition();
    }

    void syncPosition() {
        // In masonry a tall tile in another column may still be first-visible after a
        // seek. Keep the requested section under the finger until the gesture ends.
        if (dragging() && !scheduled && !pager.waitingForSeek() && !(moved && grid.isMasonry())) {
            preview = resolvePreview(pager.firstVisibleIndex(), false);
        }
        // draw() samples the final viewport once, even if multiple scroll/layout
        // callbacks run in this frame. Direct pointer input still updates immediately.
        grid.invalidate();
    }

    private void finishDrag(boolean wasArmed) {
        grid.removeCallbacks(move);
        grid.removeCallbacks(hold);
        scheduled = false;
        if (activePointer != -1 && grid.getParent() != null) grid.getParent().requestDisallowInterceptTouchEvent(false);
        if (pressed != null) { pressed.recycle(); pressed = null; }
        activePointer = -1;
        armed = false;
        if (wasArmed) grid.endFastScroll();
        if (visible()) {
            setState(STATE_AWOKEN);
            scheduleIdleCollapse();
        } else {
            setState(STATE_RESTING);
        }
        if (wasArmed && !preview.isEmpty() && bubbleAlpha > 0.01f) {
            fadingIn = false;
            fadingOut = true;
            fadeStartAlpha = bubbleAlpha;
            fadeStartTime = SystemClock.uptimeMillis();
            grid.postInvalidateOnAnimation();
        } else {
            fadingIn = false;
            fadingOut = false;
            bubbleAlpha = 0f;
            preview = "";
            grid.invalidate();
        }
    }

    void reset() {
        grid.removeCallbacks(move);
        grid.removeCallbacks(hold);
        cancelIdleCollapse();
        scheduled = false;
        settling = false;
        if (activePointer != -1 && grid.getParent() != null) grid.getParent().requestDisallowInterceptTouchEvent(false);
        if (pressed != null) { pressed.recycle(); pressed = null; }
        activePointer = -1;
        armed = false;
        fadingIn = false;
        fadingOut = false;
        bubbleAlpha = 0f;
        preview = "";
        snapToResting();
        clearGestureExclusion();
        grid.invalidate();
    }

    private void stepBubbleAlpha() {
        long now = SystemClock.uptimeMillis();
        if (dragging()) {
            if (preview.isEmpty()) {
                bubbleAlpha = 0f;
                fadingIn = false;
                return;
            }
            if (fadingIn) {
                float t = Math.max(0f, Math.min(1f, (now - fadeStartTime) / (float) BUBBLE_FADE_IN_MS));
                float ease = 1f - (1f - t) * (1f - t);
                bubbleAlpha = fadeStartAlpha + (1f - fadeStartAlpha) * ease;
                if (t >= 1f) {
                    bubbleAlpha = 1f;
                    fadingIn = false;
                } else {
                    grid.postInvalidateOnAnimation();
                }
            } else {
                bubbleAlpha = 1f;
            }
        } else if (fadingOut) {
            float t = Math.max(0f, Math.min(1f, (now - fadeStartTime) / (float) BUBBLE_FADE_OUT_MS));
            float ease = (1f - t) * (1f - t);
            bubbleAlpha = fadeStartAlpha * ease;
            if (t >= 1f || bubbleAlpha <= 0.01f) {
                bubbleAlpha = 0f;
                fadingOut = false;
                preview = "";
            } else {
                grid.postInvalidateOnAnimation();
            }
        } else {
            bubbleAlpha = 0f;
        }
    }

    private StaticLayout obtainLayout(String labelText, int contentWidth, int maxLines) {
        if (cachedLayout != null && contentWidth == cachedContentWidth && maxLines == cachedMaxLines && labelText.equals(cachedPreview)) {
            return cachedLayout;
        }
        cachedPreview = labelText;
        cachedContentWidth = contentWidth;
        cachedMaxLines = maxLines;
        cachedLayout = StaticLayout.Builder.obtain(labelText, 0, labelText.length(), text, contentWidth)
                .setIncludePad(false)
                .setMaxLines(maxLines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build();
        return cachedLayout;
    }

    void draw(Canvas canvas) {
        if (!visible()) {
            updateGestureExclusion();
            return;
        }
        stepVisualState();
        float topPosition = handleTop();
        if (state != STATE_RESTING) updateGestureExclusion(topPosition);

        float right = grid.getWidth() - curMarginRight;
        float anchorCenter = topPosition + handleHeight * 0.5f;
        float drawTop = Math.max(trackInset, Math.min(grid.getHeight() - trackInset - curHeight, anchorCenter - curHeight * 0.5f));
        float radius = curWidth * 0.5f;

        int baseColor = dragging() ? handleColorDrag : handleColorIdle;
        handlePaint.setColor(baseColor);
        handlePaint.setAlpha(Math.round(Color.alpha(baseColor) * curAlpha));
        handleRect.set(right - curWidth, drawTop, right, drawTop + curHeight);
        canvas.drawRoundRect(handleRect, radius, radius, handlePaint);
        if (curBorderAlpha > 0.01f) {
            handleBorderPaint.setAlpha(Math.round(handleBorderBaseAlpha * curBorderAlpha));
            canvas.drawRoundRect(handleRect, radius, radius, handleBorderPaint);
        }

        stepBubbleAlpha();
        if (bubbleAlpha <= 0.01f || preview.isEmpty()) return;

        // Fade in place. Neither the page's arrival nor the handle's shrink should move the label.
        float middle = trackInset + dragFraction * range() + handleHeight * 0.5f;
        float bubbleRight = grid.getWidth() - handleMarginRightDrag - handleWidthDrag - bubbleMarginRight;
        boolean path = pager != null && pager.showsFullPath();
        float maxWidth = Math.min(path ? bubbleMaxWidthPath : bubbleMaxWidthSingle, bubbleRight - bubbleMarginRight);
        if (maxWidth < bubbleMinWidth) return;

        int contentWidth = Math.max(1, (int) Math.min(maxWidth - bubbleTextPadH, Math.ceil(text.measureText(preview))));
        int maxLines = path ? Math.max(1, (grid.getHeight() - bubbleTextPadV) / lineStepHeight) : 1;
        StaticLayout label = obtainLayout(preview, contentWidth, maxLines);

        float bubbleLeft = bubbleRight - contentWidth - bubblePadH * 2f;
        float bubbleHeight = Math.max(bubbleMinHeight, label.getHeight() + bubbleTextPadV);
        float bubbleTop = Math.max(bubbleEdgeMargin, Math.min(grid.getHeight() - bubbleHeight - bubbleEdgeMargin, middle - bubbleHeight * 0.5f));
        float bubbleRadius = Math.min(bubbleMaxRadius, bubbleHeight * 0.5f);

        bubbleShadowPaint.setAlpha((int) (bubbleShadowAlpha * bubbleAlpha));
        shadowRect.set(bubbleLeft - shadowExpand, bubbleTop + shadowOffsetY, bubbleRight + shadowExpand, bubbleTop + bubbleHeight + shadowOffsetY + shadowExpand);
        canvas.drawRoundRect(shadowRect, bubbleRadius, bubbleRadius, bubbleShadowPaint);

        bubblePaint.setAlpha((int) (bubbleFillAlpha * bubbleAlpha));
        bubbleRect.set(bubbleLeft, bubbleTop, bubbleRight, bubbleTop + bubbleHeight);
        canvas.drawRoundRect(bubbleRect, bubbleRadius, bubbleRadius, bubblePaint);

        bubbleBorderPaint.setAlpha((int) (bubbleBorderAlpha * bubbleAlpha));
        canvas.drawRoundRect(bubbleRect, bubbleRadius, bubbleRadius, bubbleBorderPaint);

        text.setAlpha((int) (255 * bubbleAlpha));
        int save = canvas.save();
        canvas.translate(bubbleLeft + bubblePadH, bubbleTop + (bubbleHeight - label.getHeight()) * 0.5f);
        label.draw(canvas);
        canvas.restoreToCount(save);
    }
}
