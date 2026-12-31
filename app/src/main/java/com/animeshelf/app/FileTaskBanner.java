package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Sticky top banner with 3-tier priority and 700ms quiet delay for short tasks:
 * - P1 (highest): File/Metadata conflict or failure alert bar (no spinner, deep red, one-tap jump + dismiss).
 * - P2: Running background file task progress bar (shown only if active >= 700ms).
 * - P3: Completely hidden when idle and conflict-free.
 */
public final class FileTaskBanner {
    static final String BANNER_TAG = "animeshelf_file_task_banner";
    static final long QUIET_DELAY_MS = 700L;
    private static final int ALERT_BG = 0xFFB91C1C;

    private static volatile String dismissedConflictKey = "";
    private static volatile long runningFirstSeenAt = Long.MIN_VALUE;
    private static final Map<ViewGroup, Runnable> pendingRechecks = new WeakHashMap<>();
    private static final java.util.Set<ViewGroup> queuedReads =
            java.util.Collections.newSetFromMap(new WeakHashMap<>());

    private static final class Alert extends LinearLayout {
        final String key;
        FileJobs.BannerState snapshot;

        Alert(Activity activity, String key, FileJobs.BannerState state) {
            super(activity);
            this.key = key;
            this.snapshot = state;
        }
    }

    static boolean supported(Activity a) {
        return a instanceof MainActivity || a instanceof GalleryActivity
                || a instanceof com.animeshelf.app.imagesearch.SimilarImagesActivity;
    }

    static boolean showingFailure(Activity a, String task) {
        ViewGroup content = a.findViewById(android.R.id.content);
        if (content == null || !(content.getChildAt(0) instanceof ViewGroup root)) return false;
        for (int i=0; i<root.getChildCount(); i++) {
            if (root.getChildAt(i) instanceof Alert alert && alert.isShown()
                    && task.equals(alert.snapshot.firstConflictTaskId)) return true;
        }
        return false;
    }
    static long testClockMs = -1L;

    private FileTaskBanner() {}

    static void resetStateForTest() {
        dismissedConflictKey = "";
        runningFirstSeenAt = Long.MIN_VALUE;
        testClockMs = -1L;
        synchronized (pendingRechecks) {
            pendingRechecks.clear();
        }
    }

    private static long clock() {
        return testClockMs >= 0L ? testClockMs : SystemClock.elapsedRealtime();
    }

    static String conflictKey(FileJobs.BannerState state) {
        if (state == null) return "";
        if (state.fileFailedItemCount > 0) {
            return "FILE:" + state.fileConflictTaskCount + ":" + state.fileFailedItemCount + ":" + state.firstConflictTaskId;
        }
        if (state.metaConflictCount > 0) {
            return "META:" + state.metaConflictCount;
        }
        return "";
    }

    private static void cancelPending(ViewGroup container) {
        Runnable old;
        synchronized (pendingRechecks) {
            old = pendingRechecks.remove(container);
        }
        if (old != null && container != null) container.removeCallbacks(old);
    }

    public static void refresh(Activity activity, ViewGroup container, int insertIndex) {
        if (activity == null || container == null || activity.isFinishing() || activity.isDestroyed()) return;
        // A burst of FILES_CHANGED while the worker is busy only needs one fresh snapshot.
        synchronized (queuedReads) { if (!queuedReads.add(container)) return; }
        TaskUi.worker.execute(() -> {
            synchronized (queuedReads) { queuedReads.remove(container); }
            if (activity.isFinishing() || activity.isDestroyed()) return;
            var stamp=FileTaskMedia.stamp(activity);
            FileJobs.BannerState state;
            try {
                state = FileJobs.get(activity).queryBannerState();
            } catch (Exception ignored) {
                state = new FileJobs.BannerState();
            }
            FileJobs.BannerState snapshot = state;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if(!stamp.current(activity)){refresh(activity,container,insertIndex);return;}
                renderState(activity, container, insertIndex, snapshot,
                        () -> refresh(activity, container, insertIndex));
            });
        });
    }

    /** Legacy helper kept for direct unit tests verifying running vs hidden rendering. */
    static LinearLayout render(Activity activity, ViewGroup container, int insertIndex, int activeCount) {
        FileJobs.BannerState state = new FileJobs.BannerState();
        state.runningTaskCount = Math.max(0, activeCount);
        if (activeCount > 0) {
            runningFirstSeenAt = clock() - QUIET_DELAY_MS;
        }
        return renderState(activity, container, insertIndex, state, null);
    }

    static LinearLayout renderState(Activity activity, ViewGroup container, int insertIndex,
                                    FileJobs.BannerState state, Runnable onDelayedRecheck) {
        cancelPending(container);
        View existing = container.findViewWithTag(BANNER_TAG);
        if (state == null) {
            runningFirstSeenAt = Long.MIN_VALUE;
            if (existing != null) container.removeView(existing);
            return null;
        }

        // P1: Conflicts / failures take highest priority over progress spinner.
        String key = conflictKey(state);
        if (key.isEmpty()) {
            dismissedConflictKey = "";
        } else if (!key.equals(dismissedConflictKey)) {
            if (state.runningTaskCount <= 0) runningFirstSeenAt = Long.MIN_VALUE;
            return showConflictBanner(activity, container, insertIndex, existing, state, key, onDelayedRecheck);
        }

        // P2: Running background file tasks (with 700ms quiet delay to avoid flash on fast tasks).
        if (state.runningTaskCount > 0) {
            long now = clock();
            if (runningFirstSeenAt == Long.MIN_VALUE) runningFirstSeenAt = now;
            long elapsed = now - runningFirstSeenAt;
            if (elapsed < QUIET_DELAY_MS) {
                if (existing != null) container.removeView(existing);
                if (onDelayedRecheck != null) {
                    long delay = Math.max(16L, QUIET_DELAY_MS - elapsed);
                    Runnable delayed = () -> {
                        synchronized (pendingRechecks) {
                            pendingRechecks.remove(container);
                        }
                        if (!activity.isFinishing() && !activity.isDestroyed()) {
                            onDelayedRecheck.run();
                        }
                    };
                    synchronized (pendingRechecks) {
                        pendingRechecks.put(container, delayed);
                    }
                    container.postDelayed(delayed, delay);
                }
                return null;
            }
            return showRunningBanner(activity, container, insertIndex, existing, state);
        }

        // P3: Idle & conflict-free -> completely hidden.
        runningFirstSeenAt = Long.MIN_VALUE;
        if (existing != null) container.removeView(existing);
        return null;
    }

    private static LinearLayout showConflictBanner(Activity activity, ViewGroup container, int insertIndex,
                                                   View existing, FileJobs.BannerState state, String key,
                                                   Runnable onDelayedRecheck) {
        if (existing instanceof Alert visible && key.equals(visible.key)) {
            visible.snapshot = state;
            return visible;
        }
        if (existing != null) container.removeView(existing);
        Alert banner = new Alert(activity, key, state);
        banner.setTag(BANNER_TAG);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackgroundColor(ALERT_BG);
        banner.setPadding(Ui.dp(activity, 14), Ui.dp(activity, 8), Ui.dp(activity, 8), Ui.dp(activity, 8));

        TextView icon = new TextView(activity);
        icon.setTag("icon");
        icon.setText("⚠");
        icon.setTextColor(Color.WHITE);
        icon.setTextSize(14);
        icon.setTypeface(null, Typeface.BOLD);
        banner.addView(icon);

        boolean isFileConflict = state.fileFailedItemCount > 0;
        TextView label = new TextView(activity);
        label.setTag("label");
        label.setTextColor(Color.WHITE);
        label.setTextSize(12);
        label.setPadding(Ui.dp(activity, 8), 0, Ui.dp(activity, 8), 0);
        label.setText(isFileConflict
                ? "文件任务有 " + state.fileFailedItemCount + " 项冲突/失败待处理"
                : "元数据有 " + state.metaConflictCount + " 项冲突待核对");
        banner.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView action = new TextView(activity);
        action.setTag("action");
        action.setText(isFileConflict ? "去处理" : "去核对");
        action.setTextColor(Color.WHITE);
        action.setTextSize(12);
        action.setTypeface(null, Typeface.BOLD);
        action.setPadding(Ui.dp(activity, 6), Ui.dp(activity, 2), Ui.dp(activity, 6), Ui.dp(activity, 2));
        banner.addView(action);

        TextView dismiss = new TextView(activity);
        dismiss.setTag("dismiss");
        dismiss.setText("×");
        dismiss.setContentDescription("关闭提示");
        dismiss.setTextColor(0xFFFECACA);
        dismiss.setTextSize(16);
        dismiss.setTypeface(null, Typeface.BOLD);
        dismiss.setGravity(Gravity.CENTER);
        dismiss.setPadding(Ui.dp(activity, 10), Ui.dp(activity, 2), Ui.dp(activity, 8), Ui.dp(activity, 2));
        dismiss.setOnClickListener(v -> {
            dismissedConflictKey = key;
            renderState(activity, container, insertIndex, banner.snapshot, onDelayedRecheck);
        });
        banner.addView(dismiss);

        banner.setOnClickListener(v -> {
            if (isFileConflict) {
                Intent intent = new Intent(activity, FileJobsActivity.class)
                        .putExtra("onlyUnfinished", true)
                        .putExtra("filter", "failed");
                if (state.firstConflictTaskId != null && !state.firstConflictTaskId.isEmpty()) {
                    intent.putExtra("task", state.firstConflictTaskId);
                }
                activity.startActivity(intent);
            } else {
                activity.startActivity(new Intent(activity, MetadataStatusActivity.class)
                        .putExtra("initialFilter", "CONFLICT"));
            }
        });

        int pos = Math.max(0, Math.min(insertIndex, container.getChildCount()));
        container.addView(banner, pos, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return banner;
    }

    private static LinearLayout showRunningBanner(Activity activity, ViewGroup container, int insertIndex,
                                                  View existing, FileJobs.BannerState state) {
        LinearLayout banner;
        TextView label;
        boolean reuse = existing instanceof LinearLayout
                && existing.findViewWithTag("spinner") != null
                && existing.findViewWithTag("dismiss") == null;
        if (reuse) {
            banner = (LinearLayout) existing;
            label = banner.findViewWithTag("label");
        } else {
            if (existing != null) container.removeView(existing);
            banner = new LinearLayout(activity);
            banner.setTag(BANNER_TAG);
            banner.setOrientation(LinearLayout.HORIZONTAL);
            banner.setGravity(Gravity.CENTER_VERTICAL);
            banner.setBackgroundColor(GalleryPalette.toolbar(activity));
            banner.setAlpha(0.95f);
            banner.setPadding(Ui.dp(activity, 14), Ui.dp(activity, 6), Ui.dp(activity, 14), Ui.dp(activity, 6));

            ProgressBar spinner = new ProgressBar(activity, null, android.R.attr.progressBarStyleSmall);
            spinner.setTag("spinner");
            banner.addView(spinner, new LinearLayout.LayoutParams(Ui.dp(activity, 16), Ui.dp(activity, 16)));

            label = new TextView(activity);
            label.setTag("label");
            label.setTextColor(Color.WHITE);
            label.setTextSize(12);
            label.setPadding(Ui.dp(activity, 8), 0, Ui.dp(activity, 8), 0);
            banner.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView action = new TextView(activity);
            action.setTag("action");
            action.setText(activity.getString(R.string.file_banner_view));
            action.setTextColor(0xFFD9DEF7);
            action.setTextSize(12);
            action.setTypeface(null, Typeface.BOLD);
            banner.addView(action);

            banner.setOnClickListener(v -> activity.startActivity(
                    new Intent(activity, FileJobsActivity.class).putExtra("onlyUnfinished", true)));
            int pos = Math.max(0, Math.min(insertIndex, container.getChildCount()));
            container.addView(banner, pos, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        if (label != null) {
            String text = state.runningTotal>0
                    ? "后台文件任务进行中（" + state.runningDone + " / " + state.runningTotal + "）"
                    : activity.getString(R.string.file_banner_running,Ui.integer(Math.max(0,state.runningTaskCount)));
            if (!text.contentEquals(label.getText())) label.setText(text);
        }
        return banner;
    }
}
