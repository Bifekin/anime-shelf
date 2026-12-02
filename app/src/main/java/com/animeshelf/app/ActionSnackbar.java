package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Lightweight zero-dependency bottom Undo Snackbar with a 5-second auto-dismiss window
 * for destructive or batch operations (trash, album removal, batch tagging/favorites).
 */
public final class ActionSnackbar {
    public static final long DEFAULT_DURATION_MS = 5_000L;
    private static final String BAR_TAG = "animeshelf_action_snackbar";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private ActionSnackbar() {}

    public static View showUndo(Activity activity, String message, Runnable onUndo) {
        return show(activity, message, activity.getString(R.string.action_undo), DEFAULT_DURATION_MS, onUndo);
    }

    public static View show(Activity activity, String message, String actionLabel,
                            long durationMs, Runnable onAction) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return null;
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null) return null;

        dismiss(activity);

        LinearLayout bar = new LinearLayout(activity);
        bar.setTag(BAR_TAG);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setElevation(Ui.dp(activity, 8));
        int hPad = Ui.dp(activity, 16);
        int vPad = Ui.dp(activity, 12);
        bar.setPadding(hPad, vPad, Ui.dp(activity, 10), vPad);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Ui.isLight(activity) ? 0xFF1F2433 : 0xFF232B45);
        bg.setCornerRadius(Ui.dp(activity, 10));
        bg.setStroke(Ui.dp(activity, 1), 0x33FFFFFF);
        bar.setBackground(bg);

        TextView text = new TextView(activity);
        text.setText(message);
        text.setTextColor(Color.WHITE);
        text.setTextSize(14);
        text.setMaxLines(2);
        bar.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Runnable[] dismissTask = new Runnable[1];
        if (actionLabel != null && onAction != null) {
            TextView action = new TextView(activity);
            action.setText(actionLabel);
            action.setTextColor(0xFFA5B9FF);
            action.setTextSize(14);
            action.setTypeface(null, android.graphics.Typeface.BOLD);
            action.setPadding(Ui.dp(activity, 14), Ui.dp(activity, 6), Ui.dp(activity, 10), Ui.dp(activity, 6));
            action.setClickable(true);
            action.setFocusable(true);
            action.setContentDescription(actionLabel);
            action.setOnClickListener(v -> {
                if (dismissTask[0] != null) MAIN.removeCallbacks(dismissTask[0]);
                removeBar(content, bar);
                onAction.run();
            });
            bar.addView(action, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        int margin = Ui.dp(activity, 12);
        lp.setMargins(margin, 0, margin, Ui.dp(activity, 66));
        content.addView(bar, lp);

        dismissTask[0] = () -> removeBar(content, bar);
        if (durationMs > 0) {
            MAIN.postDelayed(dismissTask[0], durationMs);
        }
        bar.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) {
                if (dismissTask[0] != null) MAIN.removeCallbacks(dismissTask[0]);
            }
        });
        return bar;
    }

    public static void dismiss(Activity activity) {
        if (activity == null) return;
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null) return;
        View existing = content.findViewWithTag(BAR_TAG);
        if (existing != null) removeBar(content, existing);
    }

    private static void removeBar(ViewGroup parent, View bar) {
        if (bar.getParent() == parent) {
            parent.removeView(bar);
        }
    }
}
