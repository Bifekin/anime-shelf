package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * Lightweight sticky top progress banner displayed when background file operations
 * (move/copy/trash/restore/rename) have pending items, allowing one-tap jump to FileJobsActivity.
 */
public final class FileTaskBanner {
    private static final String BANNER_TAG = "animeshelf_file_task_banner";

    private FileTaskBanner() {}

    public static void refresh(Activity activity, ViewGroup container, int insertIndex) {
        if (activity == null || container == null || activity.isFinishing() || activity.isDestroyed()) return;
        TaskUi.worker.execute(() -> {
            int active;
            try {
                active = FileJobs.get(activity).countLogs(true);
            } catch (Exception ignored) {
                active = 0;
            }
            int count = active;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                render(activity, container, insertIndex, count);
            });
        });
    }

    static LinearLayout render(Activity activity, ViewGroup container, int insertIndex, int activeCount) {
        View existing = container.findViewWithTag(BANNER_TAG);
        if (activeCount <= 0) {
            if (existing != null) container.removeView(existing);
            return null;
        }
        LinearLayout banner;
        TextView label;
        if (existing instanceof LinearLayout existingBanner) {
            banner = existingBanner;
            label = banner.findViewWithTag("label");
        } else {
            banner = new LinearLayout(activity);
            banner.setTag(BANNER_TAG);
            banner.setOrientation(LinearLayout.HORIZONTAL);
            banner.setGravity(Gravity.CENTER_VERTICAL);
            banner.setBackgroundColor(activity.getColor(R.color.toolbar));
            banner.setAlpha(0.95f);
            banner.setPadding(Ui.dp(activity, 14), Ui.dp(activity, 6), Ui.dp(activity, 14), Ui.dp(activity, 6));

            ProgressBar spinner = new ProgressBar(activity, null, android.R.attr.progressBarStyleSmall);
            banner.addView(spinner, new LinearLayout.LayoutParams(Ui.dp(activity, 16), Ui.dp(activity, 16)));

            label = new TextView(activity);
            label.setTag("label");
            label.setTextColor(Color.WHITE);
            label.setTextSize(12);
            label.setPadding(Ui.dp(activity, 8), 0, Ui.dp(activity, 8), 0);
            banner.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView action = new TextView(activity);
            action.setText(activity.getString(R.string.file_banner_view));
            action.setTextColor(0xFFD9DEF7);
            action.setTextSize(12);
            action.setTypeface(null, android.graphics.Typeface.BOLD);
            banner.addView(action);

            banner.setOnClickListener(v -> activity.startActivity(
                    new Intent(activity, FileJobsActivity.class).putExtra("onlyUnfinished", true)));
            int pos = Math.max(0, Math.min(insertIndex, container.getChildCount()));
            container.addView(banner, pos, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        if (label != null) {
            label.setText(activity.getString(R.string.file_banner_running,
                    LocaleFormat.pendingTasks(activity, activeCount)));
        }
        return banner;
    }
}
