package com.animeshelf.app;

import android.text.TextUtils;
import android.widget.TextView;

/** Configures infinite smooth horizontal marquee on single-line toolbar titles. */
final class MarqueeTitleUi {
    private MarqueeTitleUi() {}

    static void enable(TextView tv) {
        if (tv == null) return;
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        tv.setMarqueeRepeatLimit(-1);
        tv.setHorizontalFadingEdgeEnabled(true);
        tv.setFadingEdgeLength(Ui.dp(tv.getContext(), 12));
        tv.setSelected(true);
    }

    static void disable(TextView tv) {
        if (tv == null) return;
        tv.setSelected(false);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setHorizontalFadingEdgeEnabled(false);
    }

    static void reset(TextView tv) {
        if (tv == null) return;
        enable(tv);
        tv.setSelected(false);
        tv.setSelected(true);
    }
}
