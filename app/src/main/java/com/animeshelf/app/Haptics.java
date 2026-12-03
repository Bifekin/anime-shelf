package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;

/** 全局辅助震动开关：关闭后应用内任何操作都不会触发震动反馈。 */
public final class Haptics {
    public static final String PREFS = "display";
    public static final String PREF_ENABLED = "hapticFeedback";
    private static final int TAG_INSTALLED = R.id.haptics_installed;

    private Haptics() {}

    public static boolean enabled(Context context) {
        return context == null || context.getSharedPreferences(PREFS, 0).getBoolean(PREF_ENABLED, true);
    }

    public static void setEnabled(Context context, boolean on) {
        context.getSharedPreferences(PREFS, 0).edit().putBoolean(PREF_ENABLED, on).apply();
    }

    /** 通过全局开关执行震动反馈；关闭时直接返回 false。 */
    public static boolean perform(View view, int feedbackConstant) {
        if (view == null || !enabled(view.getContext())) return false;
        return view.performHapticFeedback(feedbackConstant);
    }

    /** 给窗口的整棵视图树同步系统级触感（长按、点击等）开关，并在后续布局时保持一致。 */
    public static void install(Activity activity) {
        if (activity == null) return;
        Window window = activity.getWindow();
        View decor = window == null ? null : window.peekDecorView();
        if (decor == null) return;
        apply(decor, enabled(activity));
        if (decor.getTag(TAG_INSTALLED) != null) return;
        decor.setTag(TAG_INSTALLED, Boolean.TRUE);
        ViewTreeObserver.OnGlobalLayoutListener listener = () -> {
            if (!enabled(decor.getContext())) apply(decor, false);
        };
        decor.getViewTreeObserver().addOnGlobalLayoutListener(listener);
    }

    public static void apply(View root, boolean on) {
        if (root == null) return;
        if (root.isHapticFeedbackEnabled() != on) root.setHapticFeedbackEnabled(on);
        if (root instanceof ViewGroup group) {
            int count = group.getChildCount();
            for (int index = 0; index < count; index++) apply(group.getChildAt(index), on);
        }
    }
}
