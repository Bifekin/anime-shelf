package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;

import com.animeshelf.app.grid.MediaRecyclerView;

import java.util.function.IntConsumer;

/** Presentation changes apply to the existing window. Sort and query state stay with the host. */
final class MediaViewPanel {
    private final Activity host;
    private final Runnable refresh;
    private final SearchStyle ui;
    private final AlertDialog dialog;
    private final LinearLayout adaptation;
    private final boolean split;
    private final SearchWrap layouts, counts, scaling, spacing;
    private final CheckBox names;
    private final Button reset;
    private final TextView columnHint;
    private final int width;
    private MediaPresentation value;

    static AlertDialog open(Activity host, View anchor, Runnable refresh) {
        View grid = anchor instanceof MediaRecyclerView ? anchor : host.findViewById(R.id.grid);
        return new MediaViewPanel(host, grid == null ? 0 : grid.getWidth(), refresh).dialog;
    }

    private MediaViewPanel(Activity host, int width, Runnable refresh) {
        this.host = host;
        this.width = width;
        this.refresh = refresh;
        value = MediaPresentation.read(host);
        ui = new SearchStyle(host);
        dialog = new AlertDialog.Builder(host).create();
        LinearLayout root = TagUi.column(host);
        root.setTag("media-view-panel");
        var header = ui.row();
        header.setPaddingRelative(ui.side, 0, 0, 0);
        TextView title = ui.text("更改视图", 17, ui.ink, true);
        title.setAccessibilityHeading(true);
        header.addView(title, Ui.lp(0, -2, 1));
        reset = ui.action(header, "恢复默认", () -> apply(MediaPresentation.DEFAULT));
        ActionStyle.secondary(reset);
        reset.setTextSize(13);
        ActionStyle.compactSize(reset, 0, 34);
        ui.icon(header, "close", "关闭", ui.muted, dialog::dismiss);
        root.addView(header);
        ui.line(root, 0);
        var scroll = new ScrollView(host);
        var config = host.getResources().getConfiguration();
        split = config.screenWidthDp >= 600 && config.screenHeightDp < 480 && config.fontScale <= 1.2f;
        var fields = TagUi.column(host);
        var density = fields;
        if (split) {
            var pane = new LinearLayout(host);
            pane.setPaddingRelative(ui.side, 0, ui.side, ui.dp(8));
            density = TagUi.column(host);
            pane.addView(fields, Ui.lp(0, -2, 0.42f));
            pane.addView(density, Ui.lp(0, -2, 0.58f));
            scroll.addView(pane);
        } else {
            fields.setPaddingRelative(ui.side, 0, ui.side, ui.dp(16));
            scroll.addView(fields);
        }
        root.addView(scroll, Ui.lp(-1, -2, 1));

        layouts = choices(fields, "布局", new String[]{"网格", "原比例网格"}, i ->
                apply(new MediaPresentation(i == 0 ? MediaRecyclerView.LAYOUT_GRID : MediaRecyclerView.LAYOUT_WATERFALL,
                        value.columns(), value.automatic(), value.fit(), value.gapDp(), value.filenames())));
        layoutIcon(0, "grid");
        layoutIcon(1, "aspectGrid");
        int max = MediaPresentation.maxColumns(host, width);
        String[] labels = new String[max + 1];
        labels[0] = "自动";
        for (int i = 1; i <= max; i++) labels[i] = Integer.toString(i);
        columnHint = ui.text("", 12, ui.muted, false);
        counts = choices(density, "每行数量", labels, i ->
                apply(new MediaPresentation(value.layout(), i == 0 ? 3 : i, i == 0, value.fit(),
                        value.gapDp(), value.filenames())), columnHint);
        adaptation = TagUi.column(host);
        fields.addView(adaptation);
        scaling = choices(adaptation, "图片适配", new String[]{"裁切填充", "完整显示"}, i ->
                apply(new MediaPresentation(value.layout(), value.columns(), value.automatic(), i == 1,
                        value.gapDp(), value.filenames())));
        spacing = choices(density, "图片间距", new String[]{"无间距", "紧凑", "标准"}, i ->
                apply(new MediaPresentation(value.layout(), value.columns(), value.automatic(), value.fit(),
                        i * 2, value.filenames())));
        heading(fields, "缩略图信息", null);
        names = new CheckBox(host);
        names.setText("文件名");
        ui.compactOption(names, 9);
        names.setOnClickListener(v -> apply(new MediaPresentation(value.layout(), value.columns(),
                value.automatic(), value.fit(), value.gapDp(), names.isChecked())));
        fields.addView(names, Ui.lp(-2, -2));
        render();
        dialog.setView(root);
        dialog.show();
        ui.centeredPanel(dialog);
        if (split) dialog.getWindow().setLayout(
                Math.min(ui.dp(680), host.getResources().getDisplayMetrics().widthPixels), -2);
    }

    private void layoutIcon(int index, String type) {
        var icon = new StateListDrawable();
        icon.addState(new int[]{android.R.attr.state_checked}, new ToolbarIcons.Icon(type, ui.onFill));
        icon.addState(new int[]{}, new ToolbarIcons.Icon(type, ui.ink));
        icon.setBounds(0, 0, ui.dp(16), ui.dp(16));
        var button = (RadioButton) layouts.getChildAt(index);
        button.setCompoundDrawablesRelative(icon, null, null, null);
        button.setCompoundDrawablePadding(ui.dp(5));
    }

    private void heading(LinearLayout parent, String label, TextView hint) {
        var row = ui.row();
        row.setPadding(0, ui.dp(split ? 8 : 12), 0, ui.dp(split ? 4 : 6));
        var title = ui.text(label, 14, ui.ink, true);
        title.setAccessibilityHeading(true);
        row.addView(title, Ui.lp(-2, -2));
        if (hint != null) {
            hint.setGravity(Gravity.END);
            row.addView(hint, Ui.lp(0, -2, 1));
        }
        parent.addView(row);
    }

    private SearchWrap choices(LinearLayout parent, String label, String[] options, IntConsumer choose) {
        return choices(parent, label, options, choose, null);
    }

    private SearchWrap choices(LinearLayout parent, String label, String[] options, IntConsumer choose, TextView hint) {
        heading(parent, label, hint);
        SearchWrap row = new SearchWrap(host, Gravity.START, ui.narrow || split ? 4 : 6);
        for (int i = 0; i < options.length; i++) {
            int index = i;
            RadioButton button = new RadioButton(host);
            button.setText(options[i]);
            ui.compactOption(button, hint != null && i != 0 ? 6 : 9);
            if (hint != null && i != 0) {
                ActionStyle.compactSize(button, ui.narrow || split ? 30 : 34, 30);
                button.setContentDescription(i + " 列");
            }
            button.setOnClickListener(v -> {
                if (!button.isSelected()) choose.accept(index);
            });
            row.addView(button, Ui.lp(-2, -2));
        }
        SearchStyle.radioGroup(row, label);
        parent.addView(row, Ui.lp(-1, -2));
        return row;
    }

    private void apply(MediaPresentation next) {
        if (value.equals(next) || !dialog.isShowing() || host.isFinishing() || host.isDestroyed()) return;
        value = next;
        value.save(host);
        render();
        refresh.run();
    }

    private void mark(SearchWrap row, int selected) {
        for (int i = 0; i < row.getChildCount(); i++) {
            RadioButton button = (RadioButton) row.getChildAt(i);
            button.setChecked(i == selected);
            button.setSelected(i == selected);
        }
    }

    private void render() {
        boolean natural = MediaRecyclerView.LAYOUT_WATERFALL.equals(value.layout());
        mark(layouts, natural ? 1 : 0);
        mark(counts, value.automatic() ? 0 : value.columns());
        int actual = value.resolvedColumns(host, width);
        columnHint.setText(!value.automatic() && actual != value.columns()
                ? "已设 " + value.columns() + " 列，当前 " + actual + " 列" : "当前 " + actual + " 列");
        adaptation.setVisibility(natural ? View.GONE : View.VISIBLE);
        mark(scaling, value.fit() ? 1 : 0);
        mark(spacing, value.gapDp() / 2);
        names.setChecked(value.filenames());
        names.setSelected(value.filenames());
        reset.setEnabled(!value.equals(MediaPresentation.DEFAULT));
    }
}
