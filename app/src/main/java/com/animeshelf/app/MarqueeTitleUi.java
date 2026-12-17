package com.animeshelf.app;

import android.widget.TextView;

/** Configures controllable marquee playback on single-line toolbar titles. */
public final class MarqueeTitleUi {
    private MarqueeTitleUi() {}

    public static void enable(TextView tv) {
        if (tv instanceof MarqueeTitleView view) view.setMarqueeEnabled(true);
    }

    public static void disable(TextView tv) {
        if (tv instanceof MarqueeTitleView view) view.setMarqueeEnabled(false);
    }

    public static void reset(TextView tv) {
        if (tv instanceof MarqueeTitleView view) {
            if (view.isMarqueeEnabled()) view.resetMarquee();
            else view.setMarqueeEnabled(true);
        }
    }

    public static boolean isEnabled(TextView tv) {
        return tv instanceof MarqueeTitleView view && view.isMarqueeEnabled();
    }
}
