package com.animeshelf.app;

import android.app.Activity;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/** One independently scrollable choice list and its search state. */
final class AssistMappingChoices<T> {
    final EditText query;
    private final TextView status;
    final ListView list;
    private final Activity activity;
    private final List<T> values;
    private final Function<T, String> label;
    private final Consumer<T> picked;
    private final String hint;
    private List<T> visible;
    private T selected;
    private volatile int generation;
    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return visible.size(); }
        @Override public String getItem(int position) { return label.apply(visible.get(position)); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            TextView row;
            if (recycled instanceof TextView text) row = text;
            else {
                row = new TextView(activity);
                row.setMinHeight(Ui.dp(activity, 48));
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(Ui.dp(activity, 6), Ui.dp(activity, 6), Ui.dp(activity, 6), Ui.dp(activity, 6));
                row.setTextSize(14);
            }
            boolean checked = Objects.equals(selected, visible.get(position));
            String title = getItem(position);
            row.setText(checked ? "✓ " + title : title);
            row.setTextColor(activity.getColor(checked ? R.color.dialog_action : R.color.text));
            row.setBackgroundColor(checked ? activity.getColor(R.color.nav_pill_active) : 0);
            row.setSelected(checked);
            return row;
        }
    };

    AssistMappingChoices(Activity activity, List<T> values, Function<T, String> label, String fieldHint,
                         String hint, Consumer<T> picked) {
        this.activity = activity;
        this.values = values;
        this.visible = values;
        this.label = label;
        this.picked = picked;
        this.hint = hint;
        query = TagUi.field(activity, fieldHint);
        query.setSingleLine(true);
        query.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        query.setOnEditorActionListener((v, action, event) -> {
            MediaBrowseUi.hideSearchKeyboard(query);
            query.clearFocus();
            return true;
        });
        status = Ui.muted(activity, "");
        status.setTextSize(12);
        status.setPadding(0, Ui.dp(activity, 2), 0, Ui.dp(activity, 6));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        showStatus(hint.isEmpty() && values.isEmpty() ? "没有可选项" : hint);
        list = new ListView(activity);
        list.setFastScrollEnabled(true);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> pick(position, false));
        query.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                filter(text.toString().trim().toLowerCase(Locale.ROOT));
            }
            @Override public void afterTextChanged(Editable text) {}
        });
    }

    void addResults(LinearLayout parent) {
        parent.addView(status, new LinearLayout.LayoutParams(-1, -2));
        parent.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    void pick(int position, boolean mark) {
        if (!list.isEnabled() || position < 0 || position >= visible.size()) return;
        T value = visible.get(position);
        if (mark) {
            selected = value;
            adapter.notifyDataSetChanged();
        }
        picked.accept(value);
    }

    private void filter(String text) {
        int request = ++generation;
        if (text.isEmpty()) {
            publish(values, hint.isEmpty() && values.isEmpty() ? "没有可选项" : hint);
            return;
        }
        Runnable match = () -> {
            List<T> found = new ArrayList<>();
            for (T value : values) {
                if (request != generation) return;
                if (label.apply(value).toLowerCase(Locale.ROOT).contains(text)) found.add(value);
            }
            activity.runOnUiThread(() -> {
                if (request == generation && !activity.isFinishing() && !activity.isDestroyed()) {
                    publish(found, "匹配 " + found.size() + "/" + values.size() + " 项");
                }
            });
        };
        if (values.size() <= 300) match.run();
        else {
            showStatus("正在筛选…");
            list.setEnabled(false);
            TaskUi.presentationWorker.execute(match);
        }
    }

    private void publish(List<T> results, String message) {
        visible = results;
        adapter.notifyDataSetChanged();
        list.setSelection(0);
        list.setEnabled(true);
        showStatus(message);
    }

    private void showStatus(String message) {
        status.setText(message);
        status.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
    }
}
