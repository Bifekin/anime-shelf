package com.animeshelf.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.widget.ListView;

/**
 * ListView that narrows native FastScroller touch interception to the outermost 8dp gutter,
 * preventing Android's 48dp FastScroller minimum touch target from stealing taps on trailing
 * row buttons or tag chips while keeping native fast-scroll rendering flicker-free.
 */
public class SafeFastScrollListView extends ListView {
    public static final int FAST_SCROLL_GUTTER_DP = 8;
    static final int NATIVE_FAST_SCROLL_ZONE_DP = 64;

    public interface DragTouchHandler {
        boolean onTouch(MotionEvent ev);
    }

    private final int gutterPx;
    private final int nativeZonePx;
    private boolean fastScrollRequested;
    private boolean allowFastScrollGesture;
    private int touchDepth;
    private DragTouchHandler dragTouchHandler;
    private boolean dragCancelDispatched;

    public SafeFastScrollListView(Context context) {
        super(context);
        this.gutterPx = Ui.dp(context, FAST_SCROLL_GUTTER_DP);
        this.nativeZonePx = Ui.dp(context, NATIVE_FAST_SCROLL_ZONE_DP);
    }

    public SafeFastScrollListView(Context context, AttributeSet attrs) {
        super(context, attrs);
        this.gutterPx = Ui.dp(context, FAST_SCROLL_GUTTER_DP);
        this.nativeZonePx = Ui.dp(context, NATIVE_FAST_SCROLL_ZONE_DP);
    }

    @Override
    public void setFastScrollEnabled(boolean enabled) {
        fastScrollRequested = enabled;
        super.setFastScrollEnabled(enabled);
    }

    public void setDragTouchHandler(DragTouchHandler handler) {
        dragTouchHandler = handler;
        dragCancelDispatched = false;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            dragCancelDispatched = false;
        }
        if (dragTouchHandler != null && dragTouchHandler.onTouch(ev)) {
            if (!dragCancelDispatched) {
                dragCancelDispatched = true;
                MotionEvent cancel = MotionEvent.obtain(ev);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                dragCancelDispatched = false;
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            dragCancelDispatched = false;
        }
        return super.dispatchTouchEvent(ev);
    }

    boolean isFastScrollActive() {
        return fastScrollRequested || isFastScrollEnabled();
    }

    public int fastScrollGutterPx() {
        return gutterPx;
    }

    boolean isFastScrollOnLeft() {
        int pos = getVerticalScrollbarPosition();
        return pos == SCROLLBAR_POSITION_LEFT
                || (pos == SCROLLBAR_POSITION_DEFAULT && getLayoutDirection() == LAYOUT_DIRECTION_RTL);
    }

    public boolean isInFastScrollGutter(float x) {
        int width = getWidth();
        if (width <= 0) return false;
        return isFastScrollOnLeft() ? x <= gutterPx : x >= width - gutterPx;
    }

    boolean isAllowingFastScrollGesture() {
        return allowFastScrollGesture;
    }

    boolean shouldMaskFastScroller(MotionEvent ev) {
        if (!isFastScrollActive() || allowFastScrollGesture) return false;
        int width = getWidth();
        if (width <= 0) return false;
        float x = ev.getX();
        return isFastScrollOnLeft() ? x <= nativeZonePx : x >= width - nativeZonePx;
    }

    private MotionEvent obtainMaskedEvent(MotionEvent ev) {
        int width = getWidth();
        float minX = getPaddingLeft();
        float maxX = Math.max(minX, width - getPaddingRight() - 1f);
        float candidate = isFastScrollOnLeft()
                ? Math.max(ev.getX(), nativeZonePx + 1f)
                : Math.min(ev.getX(), width - nativeZonePx - 1f);
        float safeX = Math.max(minX, Math.min(maxX, candidate));
        MotionEvent copy = MotionEvent.obtain(ev);
        copy.offsetLocation(safeX - ev.getX(), 0f);
        return copy;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        touchDepth++;
        try {
            if (touchDepth == 1 && action == MotionEvent.ACTION_DOWN) {
                allowFastScrollGesture = isFastScrollActive() && isInFastScrollGutter(ev.getX());
            }
            boolean intercepted;
            if (touchDepth == 1 && shouldMaskFastScroller(ev)) {
                MotionEvent masked = obtainMaskedEvent(ev);
                try {
                    intercepted = super.onInterceptTouchEvent(masked);
                } finally {
                    masked.recycle();
                }
            } else {
                intercepted = super.onInterceptTouchEvent(ev);
            }
            if (touchDepth == 1 && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
                allowFastScrollGesture = false;
            }
            return intercepted;
        } finally {
            touchDepth--;
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        touchDepth++;
        try {
            if (touchDepth == 1 && action == MotionEvent.ACTION_DOWN) {
                allowFastScrollGesture = isFastScrollActive() && isInFastScrollGutter(ev.getX());
            }
            boolean handled;
            if (touchDepth == 1 && shouldMaskFastScroller(ev)) {
                MotionEvent masked = obtainMaskedEvent(ev);
                try {
                    handled = super.onTouchEvent(masked);
                } finally {
                    masked.recycle();
                }
            } else {
                handled = super.onTouchEvent(ev);
            }
            if (touchDepth == 1 && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
                allowFastScrollGesture = false;
            }
            return handled;
        } finally {
            touchDepth--;
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
