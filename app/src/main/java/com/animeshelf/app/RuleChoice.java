package com.animeshelf.app;

import android.app.AlertDialog;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/** Single selection with stable indices, independent of the visual grouping. */
final class RuleChoice extends LinearLayout {
    private final SearchStyle ui;
    private final String title;
    private final String[] keys;
    private final List<Button> chips = new ArrayList<>();
    private String[] labels;
    private int selected;
    private IntConsumer listener;
    private TextView current;
    private ImageView arrow;
    private LinearLayout groups;
    private AlertDialog picker;

    RuleChoice(SearchStyle ui, String... labels) {
        this(ui, null, null, labels);
    }

    static RuleChoice fields(SearchStyle ui, String[] keys, String[] labels) {
        return new RuleChoice(ui, "条件类型", keys, labels);
    }

    static RuleChoice catalog(SearchStyle ui, String title, String[] labels) {
        return new RuleChoice(ui, title, null, labels);
    }

    private RuleChoice(SearchStyle ui, String title, String[] keys, String[] labels) {
        super(ui.a);
        this.ui = ui;
        this.title = title;
        this.keys = keys;
        setOrientation(VERTICAL);
        replace(labels, 0);
    }

    // Rebinding operators or asynchronously discovered volumes must not edit the draft.
    void replace(String[] items, int index) {
        if (picker != null) picker.dismiss();
        removeAllViews();
        chips.clear();
        labels = items;
        selected = index;
        if (title == null) {
            SearchWrap row = new SearchWrap(ui.a);
            addView(row, new LayoutParams(-1, -2));
            for (int i = 0; i < items.length; i++) chip(row, i);
            return;
        }
        LinearLayout header = ui.row();
        header.setMinimumHeight(ui.dp(36));
        header.setPaddingRelative(ui.dp(4), ui.dp(3), ui.dp(4), ui.dp(3));
        ui.surface(header, ui.tone, 4, ui.outline);
        header.addView(ui.glyph(keys == null ? "fields" : "filter", ui.accent, 18, 30));
        if (keys != null) header.addView(ui.text(title, 13, ui.muted, false));
        current = ui.text(items[index], 15, ui.ink, true);
        current.setGravity(keys == null ? Gravity.START : Gravity.END);
        current.setPaddingRelative(ui.dp(6), 0, ui.dp(6), 0);
        current.setMaxLines(2);
        current.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(current, new LayoutParams(0, -2, 1));
        arrow = ui.glyph("chevron", ui.muted, 18, 28);
        header.addView(arrow);
        addView(header, new LayoutParams(-1, -2));
        header.setOnClickListener(v -> {
            if (protectedCatalog && !isAttachedToWindow()) return;
            if (keys != null) expand(!expanded());
            else if (picker == null || !picker.isShowing()) {
                picker = showCatalog(ui, title, labels, selected, this::setSelection, protectedCatalog);
            }
        });
        describe(false);
    }

    private void describe(boolean open) {
        arrow.setRotation(open ? 180 : 0);
        getChildAt(0).setContentDescription(title + "，" + labels[selected] + (open ? "，收起" : "，展开"));
    }

    boolean expanded() { return groups != null && groups.getVisibility() == VISIBLE; }

    void expand(boolean open) {
        if (open) {
            var keyboard = getContext().getSystemService(android.view.inputmethod.InputMethodManager.class);
            if (keyboard != null) keyboard.hideSoftInputFromWindow(getWindowToken(), 0);
        }
        if (groups == null && open) {
            groups = TagUi.column(ui.a);
            addView(groups, new LayoutParams(-1, -2));
            boolean twoColumns = getResources().getConfiguration().screenWidthDp >= 680;
            LinearLayout band = null;
            String[] headings = {"范围", "标注", "媒体属性", "文件", "其他"};
            for (int group = 0; group < headings.length; group++) {
                SearchWrap row = null;
                for (int i = 0; i < keys.length; i++) {
                    int section = switch (keys[i]) {
                        case "folder", "nestedFolder", "albumRef", "queryScope" -> 0;
                        case "tag", "tagCount", "rating", "favorite", "origin", "tagGroup", "pending" -> 1;
                        case "orientation", "video", "megapixels", "width", "height", "duration", "stack" -> 2;
                        case "name", "fullPath", "dateCollected", "dateModified", "dateTaken", "extension", "size", "mediaText" -> 3;
                        default -> 4;
                    };
                    if (section != group) continue;
                    if (row == null) {
                        LinearLayout sectionBox = TagUi.column(ui.a);
                        if (twoColumns && group < 4) {
                            if (group % 2 == 0) {
                                band = new LinearLayout(ui.a);
                                band.setBaselineAligned(false);
                                groups.addView(band, new LayoutParams(-1, -2));
                            }
                            LayoutParams half = new LayoutParams(0, -2, 1);
                            if (group % 2 == 1) half.setMarginStart(ui.dp(20));
                            band.addView(sectionBox, half);
                        } else {
                            groups.addView(sectionBox, new LayoutParams(-1, -2));
                        }
                        TextView heading = ui.text(headings[group], 13, ui.muted, true);
                        heading.setPadding(0, ui.dp(8), 0, 0);
                        heading.setAccessibilityHeading(true);
                        sectionBox.addView(heading);
                        row = new SearchWrap(ui.a);
                        sectionBox.addView(row, new LayoutParams(-1, -2));
                    }
                    chip(row, i);
                }
            }
            groups.setPadding(0,0,0,ui.dp(4));
        }
        if (groups != null) groups.setVisibility(open ? VISIBLE : GONE);
        describe(open);
    }

    private void chip(SearchWrap row, int index) {
        Button button = ui.action(row, labels[index], () -> {
            if (keys != null) expand(false);
            setSelection(index);
        });
        button.setSingleLine(false);
        button.setLayoutParams(new LayoutParams(-2, -2));
        button.setTag(index);
        ui.choice(button, index == selected);
        chips.add(button);
    }

    // The outer smart-album editor sits directly on the page panel. Nested groups and
    // dialog choices keep their solid backgrounds and do not need contrast bindings.
    void protectPanelChoices() {
        for (Button chip : chips) if (!chip.isSelected()) Ui.themeText(chip, ui.bg);
    }

    void onChange(IntConsumer action) { listener = action; }
    int getSelectedItemPosition() { return selected; }
    int getCount() { return labels.length; }
    String getItemAtPosition(int i) { return labels[i]; }
    String getSelectedItem() { return labels[selected]; }

    void setSelection(int index) {
        if (selected == index) return;
        selected = index;
        for (Button button : chips) {
            boolean active = (int) button.getTag() == index;
            if (active != button.isSelected()) ui.choice(button, active);
        }
        if (current != null) {
            current.setText(labels[index]);
            describe(expanded());
        }
        if (listener != null) listener.accept(index);
    }

    private boolean protectedCatalog;
    void protectCatalog(){protectedCatalog=true;}

    static AlertDialog showCatalog(SearchStyle ui, String title, String[] labels, int selected, IntConsumer apply) {
        return showCatalog(ui,title,labels,selected,apply,false);
    }

    private static AlertDialog showCatalog(SearchStyle ui, String title, String[] labels, int selected, IntConsumer apply,
                                           boolean secure) {
        List<TagUi.Choice> rows = new ArrayList<>(labels.length);
        for (int i = 0; i < labels.length; i++) rows.add(new TagUi.Choice(i, labels[i], ""));
        var chooser = new TagUi.Chooser(ui.a, title, null, rows, List.of((long) selected), false, null,
                ids -> apply.accept(ids.iterator().next().intValue()), null, null);
        if(secure)chooser.dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        chooser.showCompact(ui);
        return chooser.dialog;
    }

    @Override protected void onDetachedFromWindow() {
        if (picker != null) picker.dismiss();
        super.onDetachedFromWindow();
    }
}
