package com.animeshelf.app;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Lightweight zero-dependency bottom Undo Snackbar with a 5-second auto-dismiss window
 * for destructive or batch operations (trash, album removal, batch tagging/favorites).
 * Uses theme color tokens and dynamically avoids navigation bar insets and visible bottom bars.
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
        return show(activity,message,actionLabel,durationMs,onAction,null,null);
    }

    public static View show(Activity activity,String message,String actionLabel,long durationMs,Runnable onAction,
                            String secondLabel,Runnable onSecond){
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
        bg.setColor(activity.getColor(R.color.snackbar_bg));
        bg.setCornerRadius(Ui.dp(activity, 12));
        bg.setStroke(Ui.dp(activity, 1), activity.getColor(R.color.snackbar_border));
        bar.setBackground(bg);

        TextView text = new TextView(activity);
        text.setText(message);
        text.setTextColor(activity.getColor(R.color.snackbar_text));
        text.setTextSize(14);
        text.setMaxLines(2);
        text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        text.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        bar.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Runnable[] dismissTask = new Runnable[1];
        addAction(activity,bar,actionLabel,onAction,content,dismissTask);
        addAction(activity,bar,secondLabel,onSecond,content,dismissTask);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        int margin = Ui.dp(activity, 12);
        lp.setMargins(margin, 0, margin, computeBottomOffset(activity, content));
        content.addView(bar, lp);

        bar.setOnApplyWindowInsetsListener((v, insets) -> {
            FrameLayout.LayoutParams cur = (FrameLayout.LayoutParams) v.getLayoutParams();
            int bottomInset = readBottomInset(insets);
            int targetBottom = computeBottomChromeHeight(activity) + bottomInset + Ui.dp(activity, 12);
            if (cur.bottomMargin != targetBottom) {
                cur.bottomMargin = targetBottom;
                v.setLayoutParams(cur);
            }
            return insets;
        });
        bar.requestApplyInsets();

        dismissTask[0] = () -> removeBar(content, bar);
        if (durationMs > 0) {
            MAIN.postDelayed(dismissTask[0], durationMs);
        }
        bar.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) {
                if (dismissTask[0] != null) MAIN.removeCallbacks(dismissTask[0]);
                // A task may have finished during Undo. Wait until removal/replacement is complete.
                if(activity.getApplication() instanceof GalleryApplication app) MAIN.post(app.taskFeedback::drain);
            }
        });
        return bar;
    }

    private static void addAction(Activity activity,LinearLayout bar,String label,Runnable click,
                                  ViewGroup content,Runnable[] dismissTask){
        if(label==null||click==null)return;
        TextView action=new TextView(activity);
        action.setText(label);
        action.setTextColor(activity.getColor(R.color.snackbar_action));
        action.setTextSize(14);
        action.setTypeface(null,android.graphics.Typeface.BOLD);
        action.setPadding(Ui.dp(activity,14),Ui.dp(activity,6),Ui.dp(activity,10),Ui.dp(activity,6));
        action.setFocusable(true);
        action.setOnClickListener(v->{
            if(dismissTask[0]!=null)MAIN.removeCallbacks(dismissTask[0]);
            removeBar(content,bar);
            click.run();
        });
        bar.addView(action,new LinearLayout.LayoutParams(-2,-2));
    }

    private static int computeBottomOffset(Activity activity, View content) {
        int inset = readBottomInset(content.getRootWindowInsets());
        return computeBottomChromeHeight(activity) + inset + Ui.dp(activity, 12);
    }

    private static int computeBottomChromeHeight(Activity activity) {
        int h = 0;
        View nav = activity.findViewById(R.id.bottomNav);
        if (nav != null && nav.getVisibility() == View.VISIBLE) {
            int raw = nav.getHeight() > 0 ? nav.getHeight() : Ui.dp(activity, 54);
            float trans = nav.getTranslationY();
            if (nav.getParent() instanceof View) {
                trans += ((View) nav.getParent()).getTranslationY();
            }
            int effective = Math.max(0, Math.round(raw - Math.max(0f, trans)));
            h = effective;
        }
        View sel = activity.findViewById(R.id.selectionBar);
        if (sel != null && sel.getVisibility() == View.VISIBLE) {
            int selHeight = sel.getHeight() > 0 ? sel.getHeight() : Ui.dp(activity, 56);
            int extraMargin = 0;
            ViewGroup.LayoutParams lp = sel.getLayoutParams();
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                extraMargin = Math.max(0, ((ViewGroup.MarginLayoutParams) lp).bottomMargin);
            }
            h = Math.max(h, selHeight + extraMargin);
        }
        return h;
    }

    @SuppressWarnings("deprecation")
    private static int readBottomInset(WindowInsets insets) {
        if (insets == null) return 0;
        if (Build.VERSION.SDK_INT >= 30) {
            return insets.getInsets(WindowInsets.Type.navigationBars() | WindowInsets.Type.ime()).bottom;
        }
        return insets.getSystemWindowInsetBottom();
    }

    static boolean active(Activity activity) {
        ViewGroup content=activity.findViewById(android.R.id.content);
        if(content!=null)for(int i=content.getChildCount()-1;i>=0;i--)
            if(BAR_TAG.equals(content.getChildAt(i).getTag()))return true;
        return false;
    }

    public static void dismiss(Activity activity) {
        if (activity == null) return;
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null) return;
        View existing = content.findViewWithTag(BAR_TAG);
        if (existing != null) removeBar(content, existing);
    }

    private static void removeBar(ViewGroup content, View bar) {
        if (bar.getParent() == content) {
            content.removeView(bar);
        }
    }
}
