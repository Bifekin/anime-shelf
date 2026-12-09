package com.animeshelf.app;

import android.text.TextUtils;
import android.widget.TextView;

/** Configures controllable marquee playback on single-line toolbar titles. */
public final class MarqueeTitleUi {
    private MarqueeTitleUi() {}

    public static void enable(TextView tv) {
        if (tv == null) return;
        if (tv instanceof MarqueeTitleView) {
            ((MarqueeTitleView) tv).setMarqueeEnabled(true);
            return;
        }
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        tv.setMarqueeRepeatLimit(-1);
        tv.setHorizontalFadingEdgeEnabled(true);
        tv.setFadingEdgeLength(Ui.dp(tv.getContext(), 12));
        tv.setSelected(true);
    }

    public static void disable(TextView tv) {
        if (tv == null) return;
        if (tv instanceof MarqueeTitleView) {
            ((MarqueeTitleView) tv).setMarqueeEnabled(false);
            return;
        }
        tv.setSelected(false);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setHorizontalFadingEdgeEnabled(false);
    }

    public static void reset(TextView tv) {
        if (tv == null) return;
        if (tv instanceof MarqueeTitleView) {
            MarqueeTitleView view = (MarqueeTitleView) tv;
            view.setMarqueeEnabled(true);
            view.resetMarquee();
            return;
        }
        enable(tv);
        tv.setSelected(false);
        tv.setSelected(true);
    }

    public static boolean isEnabled(TextView tv) {
        if (tv instanceof MarqueeTitleView) {
            return ((MarqueeTitleView) tv).isMarqueeEnabled();
        }
        return tv != null && tv.getEllipsize() == TextUtils.TruncateAt.MARQUEE && tv.isSelected();
    }
}
