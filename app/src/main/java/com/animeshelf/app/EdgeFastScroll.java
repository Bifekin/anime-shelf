package com.animeshelf.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.Collections;

/**
 * Reusable Style A 3-state minimal thin-capsule fast scroller for standard RecyclerViews
 * (TagBrowser, FolderBrowser, AlbumBrowser) with 110ms short-pause activation and Android 10+
 * dynamic right-edge system gesture exclusion.
 */
final class EdgeFastScroll extends RecyclerView.ItemDecoration
        implements RecyclerView.OnItemTouchListener, View.OnAttachStateChangeListener {

    interface LabelProvider {
        String labelAt(int position);
    }

    static final int STATE_RESTING = MediaFastScroll.STATE_RESTING;
    static final int STATE_AWOKEN = MediaFastScroll.STATE_AWOKEN;
    static final int STATE_DRAGGING = MediaFastScroll.STATE_DRAGGING;

    static final long FAST_SCROLL_ARM_MS = MediaFastScroll.FAST_SCROLL_ARM_MS;
    static final long IDLE_COLLAPSE_MS = MediaFastScroll.IDLE_COLLAPSE_MS;
    private static final long STATE_EXPAND_MS = 120L;
    private static final long STATE_COLLAPSE_MS = 220L;
    private static final long BUBBLE_FADE_IN_MS = 110L;
    private static final long BUBBLE_FADE_OUT_MS = 220L;
    private static final float RESTING_ALPHA = 0.35f;

    private final RecyclerView rv;
    private final LabelProvider labelProvider;
    private final Runnable onDragEnd;

    private final int handleColorIdle, handleColorDrag;
    private final int handleBorderBaseAlpha;
    private final int bubbleFillAlpha, bubbleBorderAlpha, bubbleShadowAlpha;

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
    private final float bubbleMarginRight, bubblePadH, bubbleMinHeight, bubbleMaxRadius;
    private final float bubbleEdgeMargin, bubbleMaxWidth, bubbleSlideOffset;
    private final float shadowExpand, shadowOffsetY;
    private final int bubbleMinWidth, bubbleTextPadH, bubbleTextPadV;

    private int state = STATE_RESTING;
    private float curWidth, curHeight, curMarginRight, curAlpha, curBorderAlpha;
    private float fromWidth, fromHeight, fromMarginRight, fromAlpha, fromBorderAlpha;
    private long stateAnimStart;
    private long stateAnimDuration;
    private boolean stateAnimating;

    private int lastExclusionState = -1;
    private int lastExclusionBucket = Integer.MIN_VALUE;

    private int pendingPointer = -1;
    private int activePointer = -1;
    private float downX, downY;
    private float grabOffset, dragFraction;
    private boolean armed;
    private int lastScrolledTarget = -1;
    private String preview = "";

    private float bubbleAlpha;
    private float fadeStartAlpha;
    private long fadeStartTime;
    private boolean fadingIn, fadingOut;
    private float lastBubbleMiddle = -1f;

    private StaticLayout cachedLayout;
    private String cachedPreview = "";
    private int cachedContentWidth = -1;

    private final Runnable hold = this::arm;
    private final Runnable idleCollapse = () -> {
        if (!armed && pendingPointer == -1 && activePointer == -1 && state == STATE_AWOKEN) {
            setState(STATE_RESTING);
        }
    };

    private final RecyclerView.OnScrollListener scrollListener = new RecyclerView.OnScrollListener() {
        @Override
        public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
            if (armed) {
                updateGestureExclusion();
                rv.invalidate();
                return;
            }
            if (dy != 0 && visible()) {
                setState(STATE_AWOKEN);
                scheduleIdleCollapse();
            } else {
                updateGestureExclusion();
            }
            rv.invalidate();
        }
    };

    static EdgeFastScroll attach(RecyclerView rv, LabelProvider labelProvider) {
        return attach(rv, labelProvider, null);
    }

    static EdgeFastScroll attach(RecyclerView rv, LabelProvider labelProvider, Runnable onDragEnd) {
        EdgeFastScroll scroller = new EdgeFastScroll(rv, labelProvider, onDragEnd);
        rv.addItemDecoration(scroller);
        rv.addOnItemTouchListener(scroller);
        rv.addOnScrollListener(scroller.scrollListener);
        rv.addOnAttachStateChangeListener(scroller);
        rv.setVerticalScrollBarEnabled(false);
        return scroller;
    }

    private EdgeFastScroll(RecyclerView rv, LabelProvider labelProvider, Runnable onDragEnd) {
        this.rv = rv;
        this.labelProvider = labelProvider;
        this.onDragEnd = onDragEnd;

        Context context = rv.getContext();
        handleHeight = dp(48);
        trackInset = dp(8);
        hitWidth = dp(44);
        hitPadding = dp(14);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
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
        bubbleMinHeight = dp(38);
        bubbleMaxRadius = dp(19);
        bubbleEdgeMargin = dp(8);
        bubbleMaxWidth = dp(240);
        bubbleSlideOffset = dp(6);
        shadowExpand = dp(2);
        shadowOffsetY = dp(2);
        bubbleMinWidth = dp(28);
        bubbleTextPadH = dp(28);
        bubbleTextPadV = dp(18);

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
        text.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14,
                rv.getResources().getDisplayMetrics()));
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    }

    private int dp(int value) {
        return Ui.dp(rv.getContext(), value);
    }

    int state() { return state; }
    boolean dragging() { return armed; }

    void wake() {
        if (!visible()) return;
        setState(STATE_AWOKEN);
        scheduleIdleCollapse();
        rv.invalidate();
    }

    private boolean visible() {
        RecyclerView.Adapter<?> adapter = rv.getAdapter();
        if (adapter == null || adapter.getItemCount() <= 0) return false;
        if (rv.getHeight() <= 2 * trackInset + handleHeight) return false;
        return rv.canScrollVertically(-1) || rv.canScrollVertically(1);
    }

    private int range() {
        return Math.max(1, rv.getHeight() - 2 * trackInset - handleHeight);
    }

    private float scrollFraction() {
        int extent = rv.computeVerticalScrollExtent();
        int range = rv.computeVerticalScrollRange();
        int offset = rv.computeVerticalScrollOffset();
        int max = range - extent;
        if (max > 0) {
            return Math.max(0f, Math.min(1f, offset / (float) max));
        }
        RecyclerView.Adapter<?> adapter = rv.getAdapter();
        int count = adapter == null ? 0 : adapter.getItemCount();
        if (count <= 1) return 0f;
        RecyclerView.LayoutManager lm = rv.getLayoutManager();
        if (lm instanceof LinearLayoutManager llm) {
            int first = llm.findFirstVisibleItemPosition();
            int last = llm.findLastVisibleItemPosition();
            if (first < 0) return 0f;
            int span = Math.max(1, count - Math.max(1, last - first + 1));
            return Math.max(0f, Math.min(1f, first / (float) span));
        }
        return 0f;
    }

    private float handleTop() {
        float fraction = armed ? dragFraction : scrollFraction();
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
        rv.postInvalidateOnAnimation();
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
            rv.postInvalidateOnAnimation();
        }
    }

    private void scheduleIdleCollapse() {
        rv.removeCallbacks(idleCollapse);
        if (state == STATE_AWOKEN && !armed && pendingPointer == -1 && activePointer == -1) {
            rv.postDelayed(idleCollapse, IDLE_COLLAPSE_MS);
        }
    }

    private void updateGestureExclusion() {
        boolean active = (state == STATE_AWOKEN || state == STATE_DRAGGING) && visible();
        if (!active) {
            if (lastExclusionState != STATE_RESTING) {
                clearGestureExclusion();
            }
            return;
        }
        int w = rv.getWidth();
        int h = rv.getHeight();
        if (w <= 0 || h <= 0) return;
        int topPx = Math.round(handleTop());
        int bucket = topPx / exclusionThrottleStep;
        if (lastExclusionState == state && lastExclusionBucket == bucket) {
            return;
        }
        lastExclusionState = state;
        lastExclusionBucket = bucket;
        int left = Math.max(0, w - hitWidth);
        int top = Math.max(0, topPx - exclusionPadV);
        int bottom = Math.min(h, topPx + handleHeight + exclusionPadV);
        rv.setSystemGestureExclusionRects(Collections.singletonList(new Rect(left, top, w, bottom)));
    }

    private void clearGestureExclusion() {
        lastExclusionState = STATE_RESTING;
        lastExclusionBucket = Integer.MIN_VALUE;
        rv.setSystemGestureExclusionRects(Collections.emptyList());
    }

    private int targetPosition() {
        RecyclerView.Adapter<?> adapter = rv.getAdapter();
        int count = adapter == null ? 0 : adapter.getItemCount();
        if (count <= 0) return 0;
        return Math.max(0, Math.min(count - 1, Math.round(dragFraction * (count - 1))));
    }

    private String resolveLabel(int position) {
        if (labelProvider == null) return "";
        RecyclerView.Adapter<?> adapter = rv.getAdapter();
        int count = adapter == null ? 0 : adapter.getItemCount();
        if (count <= 0) return "";
        int clamped = Math.max(0, Math.min(count - 1, position));
        String label = labelProvider.labelAt(clamped);
        return label == null ? "" : label;
    }

    private void arm() {
        if (pendingPointer == -1 || !visible()) {
            cancelPendingHold();
            return;
        }
        armed = true;
        activePointer = pendingPointer;
        pendingPointer = -1;
        lastScrolledTarget = -1;
        rv.stopScroll();
        rv.removeCallbacks(idleCollapse);
        if (rv.getParent() != null) {
            rv.getParent().requestDisallowInterceptTouchEvent(true);
        }
        View under = rv.findChildViewUnder(downX, downY);
        if (under != null) {
            under.cancelLongPress();
            under.setPressed(false);
        }
        setState(STATE_DRAGGING);
        int pos = targetPosition();
        RecyclerView.LayoutManager lm = rv.getLayoutManager();
        if (lm instanceof LinearLayoutManager llm) {
            int first = llm.findFirstVisibleItemPosition();
            if (first >= 0) pos = first;
        }
        preview = resolveLabel(pos);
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
            if (!Haptics.perform(rv, HapticFeedbackConstants.CLOCK_TICK)) {
                Haptics.perform(rv, HapticFeedbackConstants.LONG_PRESS);
            }
        } catch (RuntimeException ignored) {}
        rv.invalidate();
    }

    private void cancelPendingHold() {
        rv.removeCallbacks(hold);
        pendingPointer = -1;
        if (state == STATE_AWOKEN && !armed) {
            scheduleIdleCollapse();
        }
    }

    private void update(float y) {
        dragFraction = Math.max(0f, Math.min(1f, (y - grabOffset - trackInset) / range()));
        int target = targetPosition();
        if (target != lastScrolledTarget) {
            lastScrolledTarget = target;
            RecyclerView.LayoutManager lm = rv.getLayoutManager();
            if (lm instanceof LinearLayoutManager llm) {
                llm.scrollToPositionWithOffset(target, 0);
            } else {
                rv.scrollToPosition(target);
            }
        }
        String next = resolveLabel(target);
        boolean wasEmpty = preview.isEmpty();
        preview = next;
        if (wasEmpty && !preview.isEmpty() && !fadingIn && bubbleAlpha < 1f) {
            fadingIn = true;
            fadeStartAlpha = bubbleAlpha;
            fadeStartTime = SystemClock.uptimeMillis();
        }
        updateGestureExclusion();
        rv.invalidate();
    }

    private void finishDrag(boolean triggerCallback) {
        rv.removeCallbacks(hold);
        boolean wasArmed = armed;
        if (rv.getParent() != null) {
            rv.getParent().requestDisallowInterceptTouchEvent(false);
        }
        armed = false;
        activePointer = -1;
        pendingPointer = -1;
        lastScrolledTarget = -1;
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
            rv.postInvalidateOnAnimation();
        } else {
            fadingIn = false;
            fadingOut = false;
            bubbleAlpha = 0f;
            preview = "";
            rv.invalidate();
        }
        if (wasArmed && triggerCallback && onDragEnd != null) {
            onDragEnd.run();
        }
    }

    @Override
    public boolean onInterceptTouchEvent(@NonNull RecyclerView recyclerView, @NonNull MotionEvent event) {
        int action = event.getActionMasked();
        if (armed) {
            if (action == MotionEvent.ACTION_MOVE) {
                int idx = event.findPointerIndex(activePointer);
                if (idx >= 0) update(event.getY(idx));
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                    || (action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == activePointer)) {
                finishDrag(action != MotionEvent.ACTION_CANCEL);
                return true;
            }
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            if (state == STATE_RESTING || !visible()) return false;
            float top = handleTop();
            if (event.getX() < rv.getWidth() - hitWidth
                    || event.getY() < top - hitPadding
                    || event.getY() > top + handleHeight + hitPadding) {
                return false;
            }
            pendingPointer = event.getPointerId(0);
            downX = event.getX();
            downY = event.getY();
            grabOffset = downY - top;
            dragFraction = (top - trackInset) / range();
            rv.removeCallbacks(idleCollapse);
            rv.postDelayed(hold, FAST_SCROLL_ARM_MS);
            return false;
        }
        if (pendingPointer != -1) {
            int idx = event.findPointerIndex(pendingPointer);
            if (action == MotionEvent.ACTION_MOVE && idx >= 0) {
                if (Math.hypot(event.getX(idx) - downX, event.getY(idx) - downY) > touchSlop) {
                    cancelPendingHold();
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                    || (action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == pendingPointer)) {
                cancelPendingHold();
            }
        }
        return false;
    }

    @Override
    public void onTouchEvent(@NonNull RecyclerView recyclerView, @NonNull MotionEvent event) {
        if (!armed) return;
        int action = event.getActionMasked();
        int idx = event.findPointerIndex(activePointer);
        if (action == MotionEvent.ACTION_MOVE && idx >= 0) {
            update(event.getY(idx));
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                || (action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == activePointer)) {
            if (action != MotionEvent.ACTION_CANCEL && idx >= 0) {
                update(event.getY(idx));
            }
            finishDrag(action != MotionEvent.ACTION_CANCEL);
        }
    }

    @Override
    public void onRequestDisallowInterceptTouchEvent(boolean disallowIntercept) {
        if (disallowIntercept && !armed && pendingPointer != -1) {
            cancelPendingHold();
        }
    }

    @Override
    public void onViewAttachedToWindow(@NonNull View v) {}

    @Override
    public void onViewDetachedFromWindow(@NonNull View v) {
        rv.removeCallbacks(idleCollapse);
        rv.removeCallbacks(hold);
        if (armed) {
            finishDrag(false);
        } else {
            pendingPointer = -1;
        }
        clearGestureExclusion();
    }

    private void stepBubbleAlpha() {
        long now = SystemClock.uptimeMillis();
        if (armed) {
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
                    rv.postInvalidateOnAnimation();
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
                rv.postInvalidateOnAnimation();
            }
        } else {
            bubbleAlpha = 0f;
        }
    }

    private StaticLayout obtainLayout(String labelText, int contentWidth) {
        if (cachedLayout != null && contentWidth == cachedContentWidth && labelText.equals(cachedPreview)) {
            return cachedLayout;
        }
        cachedPreview = labelText;
        cachedContentWidth = contentWidth;
        cachedLayout = StaticLayout.Builder.obtain(labelText, 0, labelText.length(), text, contentWidth)
                .setIncludePad(false)
                .setMaxLines(1)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build();
        return cachedLayout;
    }

    @Override
    public void onDrawOver(@NonNull Canvas canvas, @NonNull RecyclerView parent, @NonNull RecyclerView.State rvState) {
        if (!visible()) {
            updateGestureExclusion();
            return;
        }
        stepVisualState();
        updateGestureExclusion();

        float right = rv.getWidth() - curMarginRight;
        float anchorCenter = handleTop() + handleHeight * 0.5f;
        float drawTop = Math.max(trackInset, Math.min(rv.getHeight() - trackInset - curHeight, anchorCenter - curHeight * 0.5f));
        float radius = curWidth * 0.5f;

        int baseColor = armed ? handleColorDrag : handleColorIdle;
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

        float middle = armed ? (drawTop + curHeight * 0.5f) : (lastBubbleMiddle >= 0f ? lastBubbleMiddle : drawTop + curHeight * 0.5f);
        if (armed) lastBubbleMiddle = middle;

        float slideX = (1f - bubbleAlpha) * bubbleSlideOffset;
        float bubbleRight = right - handleWidthDrag - bubbleMarginRight + slideX;
        float maxWidth = Math.min(bubbleMaxWidth, bubbleRight - bubbleMarginRight);
        if (maxWidth < bubbleMinWidth) return;

        int contentWidth = Math.max(1, (int) Math.min(maxWidth - bubbleTextPadH, Math.ceil(text.measureText(preview))));
        StaticLayout label = obtainLayout(preview, contentWidth);

        float bubbleLeft = bubbleRight - contentWidth - bubblePadH * 2f;
        float bubbleHeight = Math.max(bubbleMinHeight, label.getHeight() + bubbleTextPadV);
        float bubbleTop = Math.max(bubbleEdgeMargin, Math.min(rv.getHeight() - bubbleHeight - bubbleEdgeMargin, middle - bubbleHeight * 0.5f));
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
