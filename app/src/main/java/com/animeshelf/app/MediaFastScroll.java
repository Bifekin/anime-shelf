package com.animeshelf.app;

import android.graphics.*;
import android.os.SystemClock;
import android.text.*;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import com.animeshelf.app.grid.MediaRecyclerView;

/** Draws the handle and its floating rounded-capsule drag preview above the media rows. */
final class MediaFastScroll implements MediaRecyclerView.TouchOverlay {
    public interface SectionLabelProvider {
        String sectionLabel();
    }

    private static final long BUBBLE_FADE_IN_MS = 110L;
    private static final long BUBBLE_FADE_OUT_MS = 220L;
    private final int handleColorIdle, handleColorDrag;
    private final int bubbleFillAlpha, bubbleBorderAlpha, bubbleShadowAlpha;

    private final MediaRecyclerView grid;
    private final PagedGrid pager;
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
    private final float handleWidthIdle, handleWidthDrag, handleMarginRight, handleRadius;
    private final float bubbleMarginRight, bubblePadH, bubblePadV, bubbleMinHeight, bubbleMaxRadius;
    private final float bubbleEdgeMargin, bubbleMaxWidthSingle, bubbleMaxWidthPath, bubbleSlideOffset;
    private final float shadowExpand, shadowOffsetY;
    private final int bubbleMinWidth, bubbleTextPadH, bubbleTextPadV, lineStepHeight;

    private SectionLabelProvider sectionLabelProvider;
    private int activePointer = -1;
    private float grabOffset, dragFraction;
    private String preview = "";
    private boolean scheduled, moved, armed;
    private MotionEvent pressed;

    private float bubbleAlpha;
    private float fadeStartAlpha;
    private long fadeStartTime;
    private boolean fadingIn, fadingOut;
    private float lastBubbleMiddle = -1f;

    private StaticLayout cachedLayout;
    private String cachedPreview = "";
    private int cachedContentWidth = -1;
    private int cachedMaxLines = -1;

    private final Runnable move = () -> { scheduled = false; seek(false); };
    private final Runnable hold = this::arm;

    MediaFastScroll(MediaRecyclerView grid, PagedGrid pager) {
        this.grid = grid;
        this.pager = pager;
        handleHeight = dp(48);
        trackInset = dp(8);
        hitWidth = dp(64);
        hitPadding = dp(10);
        touchSlop = ViewConfiguration.get(grid.getContext()).getScaledTouchSlop();

        handleWidthIdle = dp(12);
        handleWidthDrag = dp(16);
        handleMarginRight = dp(16);
        handleRadius = dp(8);
        bubbleMarginRight = dp(12);
        bubblePadH = dp(14);
        bubblePadV = dp(9);
        bubbleMinHeight = dp(38);
        bubbleMaxRadius = dp(19);
        bubbleEdgeMargin = dp(8);
        bubbleMaxWidthSingle = dp(240);
        bubbleMaxWidthPath = dp(480);
        bubbleSlideOffset = dp(6);
        shadowExpand = dp(2);
        shadowOffsetY = dp(2);
        bubbleMinWidth = dp(28);
        bubbleTextPadH = dp(28);
        bubbleTextPadV = dp(18);

        android.content.Context context = grid.getContext();
        handleColorIdle = context.getColor(R.color.fastscroll_handle_idle);
        handleColorDrag = context.getColor(R.color.fastscroll_handle_drag);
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
        handleBorderPaint.setColor(Ui.isLight(context) ? 0x66FFFFFF : 0x800B0E17);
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
    }

    public void setSectionLabelProvider(SectionLabelProvider provider) {
        sectionLabelProvider = provider;
    }

    boolean hasSectionLabelProvider() {
        return sectionLabelProvider != null;
    }

    private int dp(int value) { return Ui.dp(grid.getContext(), value); }
    boolean dragging() { return armed; }
    @Override public boolean isDragging() { return dragging(); }
    @Override public boolean onTouch(MotionEvent event) { return touch(event); }
    @Override public void onDraw(Canvas canvas) { draw(canvas); }

    private boolean visible() {
        return pager != null && pager.total > 0 && grid.getHeight() > 2 * trackInset + handleHeight
                && (pager.total > pager.adapter.getCount() || grid.canScrollVertically(-1) || grid.canScrollVertically(1));
    }

    private int range() { return Math.max(1, grid.getHeight() - 2 * trackInset - handleHeight); }

    private float handleTop() {
        float fraction = dragging() ? dragFraction : (pager != null ? pager.scrollFraction() : 0f);
        return trackInset + fraction * range();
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
            float top = handleTop();
            if (!visible() || event.getX() < grid.getWidth() - hitWidth || event.getY() < top - hitPadding || event.getY() > top + handleHeight + hitPadding)
                return false;
            activePointer = event.getPointerId(0);
            moved = false;
            grabOffset = event.getY() - top;
            dragFraction = (top - trackInset) / range();
            pressed = MotionEvent.obtain(event);
            grid.postDelayed(hold, ViewConfiguration.getLongPressTimeout());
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
                    reset();
                    grid.startRegularScroll(down);
                    down.recycle();
                    return false;
                }
                return true;
            }
            update(event.getY(index));
            if (moved && !scheduled) { scheduled = true; grid.postDelayed(move, 48); }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                || action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == activePointer) {
            grid.removeCallbacks(move);
            scheduled = false;
            boolean wasArmed = armed;
            if (wasArmed && action != MotionEvent.ACTION_CANCEL && index >= 0) {
                update(event.getY(index));
                if (moved) seek(true);
            }
            finishDrag(wasArmed);
        }
        return true;
    }

    private void arm() {
        if (activePointer == -1 || !visible()) { reset(); return; }
        armed = true;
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
            Haptics.perform(grid, HapticFeedbackConstants.LONG_PRESS);
        } catch (RuntimeException ignored) {}
        grid.invalidate();
    }

    private int targetIndex() {
        return pager == null || pager.total <= 0 ? 0
                : Math.round(dragFraction * Math.max(0, pager.total - 1));
    }

    private void update(float y) {
        float fraction = Math.max(0, Math.min(1, (y - grabOffset - trackInset) / range()));
        moved |= Math.abs(fraction - dragFraction) * range() >= 1;
        dragFraction = fraction;
        if (dragging() && moved && pager != null) {
            // Live 120Hz sampled-anchor preview without waiting for the 48ms page-load throttle.
            String next = resolvePreview(targetIndex(), true);
            boolean wasEmpty = preview.isEmpty();
            preview = next;
            if (wasEmpty && !preview.isEmpty() && !fadingIn && bubbleAlpha < 1f) {
                fadingIn = true;
                fadeStartAlpha = bubbleAlpha;
                fadeStartTime = SystemClock.uptimeMillis();
            }
        }
        grid.invalidate();
    }

    private void seek(boolean release) {
        if (!dragging()) return;
        int target = targetIndex();
        int landed = pager.seek(target);
        preview = resolvePreview(landed, pager.waitingForSeek());
        if (!release) grid.invalidate();
    }

    void scrolled() {
        if (dragging() && !scheduled && !pager.waitingForSeek()) {
            preview = resolvePreview(pager.firstVisibleIndex(), false);
        }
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
        scheduled = false;
        if (activePointer != -1 && grid.getParent() != null) grid.getParent().requestDisallowInterceptTouchEvent(false);
        if (pressed != null) { pressed.recycle(); pressed = null; }
        activePointer = -1;
        armed = false;
        fadingIn = false;
        fadingOut = false;
        bubbleAlpha = 0f;
        preview = "";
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
        if (!visible()) return;
        float right = grid.getWidth() - handleMarginRight;
        float top = handleTop();
        float width = dragging() ? handleWidthDrag : handleWidthIdle;
        handlePaint.setColor(dragging() ? handleColorDrag : handleColorIdle);
        handleRect.set(right - width, top, right, top + handleHeight);
        canvas.drawRoundRect(handleRect, handleRadius, handleRadius, handlePaint);
        canvas.drawRoundRect(handleRect, handleRadius, handleRadius, handleBorderPaint);

        stepBubbleAlpha();
        if (bubbleAlpha <= 0.01f || preview.isEmpty()) return;

        float middle = dragging() ? (top + handleHeight * 0.5f) : (lastBubbleMiddle >= 0f ? lastBubbleMiddle : top + handleHeight * 0.5f);
        if (dragging()) lastBubbleMiddle = middle;

        float slideX = (1f - bubbleAlpha) * bubbleSlideOffset;
        float bubbleRight = right - handleWidthDrag - bubbleMarginRight + slideX;
        boolean path = pager != null && pager.showsFullPath();
        float maxWidth = Math.min(path ? bubbleMaxWidthPath : bubbleMaxWidthSingle, bubbleRight - bubbleMarginRight);
        if (maxWidth < bubbleMinWidth) return;

        int contentWidth = Math.max(1, (int) Math.min(maxWidth - bubbleTextPadH, Math.ceil(text.measureText(preview))));
        int maxLines = path ? Math.max(1, (grid.getHeight() - bubbleTextPadV) / lineStepHeight) : 1;
        StaticLayout label = obtainLayout(preview, contentWidth, maxLines);

        float bubbleLeft = bubbleRight - contentWidth - bubblePadH * 2f;
        float bubbleHeight = Math.max(bubbleMinHeight, label.getHeight() + bubbleTextPadV);
        float bubbleTop = Math.max(bubbleEdgeMargin, Math.min(grid.getHeight() - bubbleHeight - bubbleEdgeMargin, middle - bubbleHeight * 0.5f));
        float radius = Math.min(bubbleMaxRadius, bubbleHeight * 0.5f);

        bubbleShadowPaint.setAlpha((int) (bubbleShadowAlpha * bubbleAlpha));
        shadowRect.set(bubbleLeft - shadowExpand, bubbleTop + shadowOffsetY, bubbleRight + shadowExpand, bubbleTop + bubbleHeight + shadowOffsetY + shadowExpand);
        canvas.drawRoundRect(shadowRect, radius, radius, bubbleShadowPaint);

        bubblePaint.setAlpha((int) (bubbleFillAlpha * bubbleAlpha));
        bubbleRect.set(bubbleLeft, bubbleTop, bubbleRight, bubbleTop + bubbleHeight);
        canvas.drawRoundRect(bubbleRect, radius, radius, bubblePaint);

        bubbleBorderPaint.setAlpha((int) (bubbleBorderAlpha * bubbleAlpha));
        canvas.drawRoundRect(bubbleRect, radius, radius, bubbleBorderPaint);

        text.setAlpha((int) (255 * bubbleAlpha));
        int save = canvas.save();
        canvas.translate(bubbleLeft + bubblePadH, bubbleTop + (bubbleHeight - label.getHeight()) * 0.5f);
        label.draw(canvas);
        canvas.restoreToCount(save);
    }
}
