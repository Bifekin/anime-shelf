package com.animeshelf.app;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.TextView;

/**
 * Title container that pins a trailing media count view right next to a marquee title.
 * Short titles sit flush beside the count; long titles marquee inside the remaining width
 * without ever clipping or scrolling the count.
 */
public class TitleCountLayout extends ViewGroup {
    public TitleCountLayout(Context context) {
        super(context);
    }

    public TitleCountLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public TitleCountLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    static View slotOf(View title) {
        if (title == null) return null;
        ViewParent parent = title.getParent();
        return parent instanceof TitleCountLayout ? (View) parent : title;
    }

    public static View toolbarOf(View title) {
        View slot = slotOf(title);
        return slot == null ? null : (View) slot.getParent();
    }

    TextView titleView() {
        View v = findViewById(R.id.title);
        if (v instanceof TextView) return (TextView) v;
        return getChildCount() > 0 && getChildAt(0) instanceof TextView ? (TextView) getChildAt(0) : null;
    }

    TextView countView() {
        View v = findViewById(R.id.titleCount);
        if (v instanceof TextView) return (TextView) v;
        return getChildCount() > 1 && getChildAt(1) instanceof TextView ? (TextView) getChildAt(1) : null;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int padH = getPaddingLeft() + getPaddingRight();
        int padV = getPaddingTop() + getPaddingBottom();
        int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        int widthSize = MeasureSpec.getSize(widthMeasureSpec);
        int availW = widthMode == MeasureSpec.UNSPECIFIED ? Integer.MAX_VALUE : Math.max(0, widthSize - padH);

        int childHeightSpec = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED
                ? MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                : MeasureSpec.makeMeasureSpec(Math.max(0, MeasureSpec.getSize(heightMeasureSpec) - padV),
                        MeasureSpec.AT_MOST);

        TextView title = titleView();
        TextView count = countView();

        int countW = 0;
        int countH = 0;
        if (count != null && count.getVisibility() != GONE) {
            int countWidthSpec = widthMode == MeasureSpec.UNSPECIFIED
                    ? MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                    : MeasureSpec.makeMeasureSpec(availW, MeasureSpec.AT_MOST);
            count.measure(countWidthSpec, childHeightSpec);
            countW = count.getMeasuredWidth();
            countH = count.getMeasuredHeight();
        }

        int titleW = 0;
        int titleH = 0;
        if (title != null && title.getVisibility() != GONE) {
            int titleAvail = widthMode == MeasureSpec.UNSPECIFIED ? 0 : Math.max(0, availW - countW);
            int titleWidthSpec = widthMode == MeasureSpec.UNSPECIFIED
                    ? MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                    : MeasureSpec.makeMeasureSpec(titleAvail, MeasureSpec.AT_MOST);
            title.measure(titleWidthSpec, childHeightSpec);
            titleW = title.getMeasuredWidth();
            titleH = title.getMeasuredHeight();
        }

        int contentW = titleW + countW + padH;
        int contentH = Math.max(titleH, countH) + padV;
        int finalW;
        if (widthMode == MeasureSpec.EXACTLY) {
            finalW = widthSize;
        } else if (widthMode == MeasureSpec.AT_MOST) {
            finalW = Math.min(widthSize, contentW);
        } else {
            finalW = contentW;
        }
        setMeasuredDimension(finalW, resolveSize(contentH, heightMeasureSpec));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int left = getPaddingLeft();
        int top = getPaddingTop();
        int availH = Math.max(0, (b - t) - top - getPaddingBottom());
        TextView title = titleView();
        TextView count = countView();
        int x = left;
        if (title != null && title.getVisibility() != GONE) {
            int tw = title.getMeasuredWidth();
            int th = title.getMeasuredHeight();
            int ty = top + (availH - th) / 2;
            title.layout(x, ty, x + tw, ty + th);
            x += tw;
        }
        if (count != null && count.getVisibility() != GONE) {
            int cw = count.getMeasuredWidth();
            int ch = count.getMeasuredHeight();
            int cy = top + (availH - ch) / 2;
            count.layout(x, cy, x + cw, cy + ch);
        }
    }
}
