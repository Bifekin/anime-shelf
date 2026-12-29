package com.animeshelf.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.Gravity;
import android.widget.Button;

/** The title and pinned chevron open the picker. The ellipsis previews a long name. */
final class TagGroupTitle extends MarqueeTitleView {
    private final ToolbarIcons.Icon arrow = new ToolbarIcons.Icon("down", Color.WHITE);

    public TagGroupTitle(Context context) {
        super(context);
        setTextColor(Color.WHITE);
        setTextSize(18);
        setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        setAccessibilityHeading(true);
        ActionStyle.icon(this);
        int size = Ui.dp(context, 14);
        arrow.setBounds(0, 0, size, size);
        setCompoundDrawablesRelative(null, null, arrow, null);
        setCompoundDrawablePadding(Ui.dp(context, 4));
    }

    @Override
    public CharSequence getAccessibilityClassName() {
        return Button.class.getName();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        // In the idle state TextView already draws the compound drawable.
        if (!isMarqueeActive()) return;
        int left = getLayoutDirection() == LAYOUT_DIRECTION_RTL
                ? getPaddingLeft() : getWidth() - getPaddingRight() - arrow.getBounds().width();
        int save = canvas.save();
        canvas.translate(left, (getHeight() - arrow.getBounds().height()) / 2);
        arrow.draw(canvas);
        canvas.restoreToCount(save);
    }
}
