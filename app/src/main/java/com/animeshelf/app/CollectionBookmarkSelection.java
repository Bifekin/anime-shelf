package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import java.util.*;

final class CollectionBookmarkSelection {
    interface Callbacks {
        boolean isPinned(String key);
        void setPinned(List<String> keys, boolean pin);
        void resetCovers(List<String> keys);
    }

    private final Activity activity;
    private final View original;
    private final Runnable repaint;
    private final Callbacks callbacks;
    private final LinkedHashMap<String, Bookmarks.Target> visible = new LinkedHashMap<>();
    private final LinkedHashMap<String, Bookmarks.Target> knownTargets = new LinkedHashMap<>();
    final Set<String> selected = new LinkedHashSet<>();
    private LinearLayout bar;
    private TextView count;
    private ImageButton more;
    private Runnable onExitSelection;
    private Runnable onResetAnchor;

    CollectionBookmarkSelection(Activity activity, Runnable repaint) {
        this(activity, repaint, null);
    }

    CollectionBookmarkSelection(Activity activity, Runnable repaint, Callbacks callbacks) {
        this.activity = activity;
        original = TitleCountLayout.toolbarOf(activity.findViewById(R.id.title));
        this.repaint = repaint;
        this.callbacks = callbacks;
    }

    void setOnExitSelection(Runnable onExitSelection) {
        this.onExitSelection = onExitSelection;
    }

    void setOnResetAnchor(Runnable onResetAnchor) {
        this.onResetAnchor = onResetAnchor;
    }

    boolean active() {
        return bar != null || !selected.isEmpty();
    }

    boolean contains(LibraryQuery q) {
        return selected.contains(Bookmarks.key(q));
    }

    void rows(List<Bookmarks.Target> targets) {
        visible.clear();
        if (targets != null) {
            for (Bookmarks.Target t : targets) {
                String key = Bookmarks.key(t.query());
                visible.put(key, t);
                knownTargets.put(key, t);
            }
        }
        selected.retainAll(visible.keySet());
        if (bar != null) {
            if (selected.isEmpty()) cancel();
            else render();
        }
    }

    void enterSelectionMode() {
        if (bar == null) show();
        render();
        repaint.run();
    }

    void onSelectionUpdated() {
        if (selected.isEmpty()) {
            render();
            repaint.run();
            return;
        }
        if (bar == null) show();
        render();
        repaint.run();
    }

    void toggle(Bookmarks.Target target) {
        String key = Bookmarks.key(target.query());
        knownTargets.put(key, target);
        if (!selected.remove(key)) selected.add(key);
        if (selected.isEmpty()) {
            cancel();
            return;
        }
        if (bar == null) show();
        render();
        repaint.run();
    }

    void toggleAll() {
        if (visible.isEmpty() || selected.size() >= visible.size()) {
            cancel();
            return;
        }
        selected.addAll(visible.keySet());
        if (onResetAnchor != null) onResetAnchor.run();
        if (bar == null) show();
        render();
        repaint.run();
    }

    void cancel() {
        selected.clear();
        if (onExitSelection != null) onExitSelection.run();
        if (bar != null) {
            ViewParent parent = bar.getParent();
            if (parent instanceof ViewGroup vg) vg.removeView(bar);
            bar = null;
            original.setVisibility(View.VISIBLE);
        }
        repaint.run();
    }

    private void render() {
        if (count == null) return;
        int total = Math.max(visible.size(), selected.size());
        SelectionUi.bindCountButton(count, selected.size(), total, "项", this::toggleAll);
        if (more != null) {
            boolean enabled = !selected.isEmpty();
            more.setEnabled(enabled);
            more.setAlpha(enabled ? 1f : 0.35f);
        }
    }

    private void show() {
        bar = new LinearLayout(activity);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(activity.getColor(R.color.toolbar));
        bar.addView(SelectionUi.closeButton(activity, "取消选择", this::cancel));
        count = Ui.title(activity, "", 18);
        count.setTextColor(Color.WHITE);
        bar.addView(count, new LinearLayout.LayoutParams(0, -2, 1));
        more = button("more", "所选集合更多操作", this::menu);
        bar.addView(more);
        ViewGroup parent = (ViewGroup) original.getParent();
        parent.addView(bar, parent.indexOfChild(original), new ViewGroup.LayoutParams(-1, Ui.dp(activity, 56)));
        original.setVisibility(View.GONE);
    }

    PopupMenu menu() {
        PopupMenu popup = new PopupMenu(activity, more);
        Menu m = popup.getMenu();
        m.setGroupDividerEnabled(true);
        List<String> keys = new ArrayList<>(selected);
        boolean enabled = !keys.isEmpty();
        if (callbacks != null) {
            boolean unpin = enabled && keys.stream().allMatch(callbacks::isPinned);
            m.add(1, 1, 0, unpin ? "取消置顶" : "置顶").setEnabled(enabled).setOnMenuItemClickListener(item -> {
                callbacks.setPinned(keys, !unpin);
                return true;
            });
        }
        m.add(1, 2, 1, "添加到书签").setEnabled(enabled).setOnMenuItemClickListener(item -> {
            List<Bookmarks.Target> targets = new ArrayList<>(keys.size());
            for (String key : keys) {
                Bookmarks.Target t = visible.get(key);
                if (t == null) t = knownTargets.get(key);
                if (t != null) targets.add(t);
            }
            Bookmarks.add(activity, targets);
            return true;
        });
        if (callbacks != null) {
            m.add(1, 3, 2, "恢复默认缩略图").setEnabled(enabled).setOnMenuItemClickListener(item -> {
                callbacks.resetCovers(keys);
                return true;
            });
        }
        popup.show();
        return popup;
    }

    private ImageButton button(String name, String label, Runnable action) {
        ImageButton control = ToolbarIcons.button(activity, name, label, action);
        control.setImageDrawable(new ToolbarIcons.Icon(name, Color.WHITE));
        return control;
    }
}
