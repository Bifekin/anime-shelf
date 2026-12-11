package com.animeshelf.app.rename;

import android.app.*;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.*;
import android.widget.*;
import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.BaseGalleryActivity;
import com.animeshelf.app.DisplayOptions;
import com.animeshelf.app.FileJobs;
import com.animeshelf.app.FileWorkUi;
import com.animeshelf.app.Models;
import com.animeshelf.app.R;
import com.animeshelf.app.SelectionStore;
import com.animeshelf.app.SettingsUi;
import com.animeshelf.app.SidecarManager;
import com.animeshelf.app.TaskUi;
import com.animeshelf.app.ToolbarIcons;
import com.animeshelf.app.Ui;
import java.util.*;

public final class BatchRenameActivity extends BaseGalleryActivity {
    public static final int REQUEST = 7294;
    public List<Long> ids;
    public EditText pattern, start, step, digits, find, replace;
    public CheckBox useRegex, ignoreCase;
    private CheckBox stackScope;
    public Spinner caseSpinner;
    public TextView livePreview;
    public ImageButton insertVariableButton;
    public Button previewButton;
    LinearLayout body;
    Models.MediaItem sampleItem;
    List<String> sampleTags = Collections.emptyList();
    boolean busy;

    public static final String[] LABELS = {
            "原文件名", "元数据标签", "计数器", "当前日期", "当前时间",
            "拍摄日期（缺失用修改日期）", "图片宽度", "图片高度", "所属文件夹", "评分", "扩展名"
    };
    public static final String[] KEYS = {
            "{name}", "{tags}", "{n}", "{date}", "{time}",
            "{takenDate}", "{width}", "{height}", "{folder}", "{rating}", "{ext}"
    };
    public static final String[] CASE_LABELS = {"保持原大小写", "全小写", "全大写", "词首大写"};
    public static final String[] CASE_VALUES = {RenameSpec.CASE_NONE, RenameSpec.CASE_LOWER, RenameSpec.CASE_UPPER, RenameSpec.CASE_TITLE};

    @Override
    public void onCreate(Bundle state) {
        Ui.prepare(this);
        super.onCreate(state);
        try {
            ids = SelectionStore.read(this, getIntent().getStringExtra("selection"));
            if (ids.isEmpty()) throw new Exception("请先选择图片");
        } catch (Exception e) {
            Ui.toast(this, SidecarManager.message(e));
            finish();
            return;
        }
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFitsSystemWindows(true);
        LinearLayout bar = SettingsUi.toolbar(this, "批量重命名 · " + ids.size());
        ImageButton preview = ToolbarIcons.button(this, "check", getString(R.string.rename_preview_action), this::preview);
        preview.setImageDrawable(new ToolbarIcons.Icon("check", Color.WHITE));
        bar.addView(preview);
        page.addView(bar);

        ScrollView scroll = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 24));
        scroll.addView(body);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        // 1. Live preview card
        LinearLayout previewCard = card(true);
        TextView previewTitle = Ui.title(this, "实时示例预览", 13);
        previewTitle.setTextColor(getColor(R.color.accent));
        previewCard.addView(previewTitle);
        livePreview = new TextView(this);
        livePreview.setTextSize(13);
        livePreview.setTextColor(getColor(R.color.text));
        livePreview.setLineSpacing(Ui.dp(this, 3), 1f);
        livePreview.setPadding(0, Ui.dp(this, 6), 0, 0);
        livePreview.setText("示例预览：加载中…");
        previewCard.addView(livePreview);
        body.addView(previewCard, cardLp());

        LinearLayout patternCard = card(false);
        LinearLayout heading = new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.addView(cardHeading("名称模板（保留原扩展名）"), new LinearLayout.LayoutParams(0, -2, 1));
        insertVariableButton = ToolbarIcons.button(this, "add", getString(R.string.rename_insert_variable), this::variables);
        insertVariableButton.setImageDrawable(new ToolbarIcons.Icon("add", getColor(R.color.accent)));
        int inset = Ui.dp(this, 14);
        insertVariableButton.setPadding(inset, inset, inset, inset);
        android.util.TypedValue ripple = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true);
        insertVariableButton.setBackgroundResource(ripple.resourceId);
        heading.addView(insertVariableButton);
        patternCard.addView(heading);
        pattern = createInput(state == null ? "{name}" : state.getString("pattern"), false);
        pattern.setHint("例如：{name}_{tags}_{n}");
        pattern.setHintTextColor(getColor(R.color.muted));
        patternCard.addView(pattern, new LinearLayout.LayoutParams(-1, Ui.dp(this, 44)));
        body.addView(patternCard, cardLp());

        // 3. Counter settings card (3-column compact layout)
        LinearLayout counterCard = card(false);
        counterCard.addView(cardHeading("计数器设置"));
        LinearLayout counterRow = new LinearLayout(this);
        counterRow.setOrientation(LinearLayout.HORIZONTAL);
        counterRow.setBaselineAligned(false);
        counterRow.setGravity(Gravity.BOTTOM);
        start = compactField(counterRow, "起点", state == null ? "1" : state.getString("start"), true, 0);
        step = compactField(counterRow, "步长", state == null ? "1" : state.getString("step"), true, 8);
        digits = compactField(counterRow, "补零(0–12)", state == null ? "4" : state.getString("digits"), true, 8);
        counterCard.addView(counterRow, topMarginLp(6));
        body.addView(counterCard, cardLp());

        // 4. Find / replace and case conversion card
        LinearLayout transformCard = card(false);
        transformCard.addView(cardHeading("查找替换与大小写"));
        transformCard.addView(fieldLabel("查找内容（可选）"), topMarginLp(6));
        find = createInput(state == null ? "" : state.getString("find", ""), false);
        transformCard.addView(find, new LinearLayout.LayoutParams(-1, Ui.dp(this, 44)));

        transformCard.addView(fieldLabel("替换为（正则支持 $1 分组）"), topMarginLp(8));
        replace = createInput(state == null ? "" : state.getString("replace", ""), false);
        transformCard.addView(replace, new LinearLayout.LayoutParams(-1, Ui.dp(this, 44)));

        LinearLayout flagsRow = new LinearLayout(this);
        flagsRow.setOrientation(LinearLayout.HORIZONTAL);
        flagsRow.setGravity(Gravity.CENTER_VERTICAL);
        useRegex = new CheckBox(this);
        useRegex.setText("使用正则表达式");
        useRegex.setTextColor(getColor(R.color.text));
        useRegex.setChecked(state != null && state.getBoolean("useRegex", false));
        ignoreCase = new CheckBox(this);
        ignoreCase.setText("忽略大小写");
        ignoreCase.setTextColor(getColor(R.color.text));
        ignoreCase.setChecked(state != null && state.getBoolean("ignoreCase", false));
        flagsRow.addView(useRegex, new LinearLayout.LayoutParams(0, -2, 1));
        flagsRow.addView(ignoreCase, new LinearLayout.LayoutParams(0, -2, 1));
        transformCard.addView(flagsRow, topMarginLp(6));

        transformCard.addView(fieldLabel("大小写转换"), topMarginLp(8));
        caseSpinner = DisplayOptions.choices(this, CASE_LABELS);
        int savedCase = state == null ? 0 : Math.max(0, Math.min(CASE_VALUES.length - 1, state.getInt("caseIndex", 0)));
        caseSpinner.setSelection(savedCase);
        transformCard.addView(caseSpinner, new LinearLayout.LayoutParams(-1, Ui.dp(this, 44)));
        body.addView(transformCard, cardLp());

        // Primary bottom action button
        previewButton = Ui.button(this, getString(R.string.rename_preview_action));
        previewButton.setTextColor(Color.WHITE);
        previewButton.setTextSize(15);
        previewButton.setTypeface(previewButton.getTypeface(), Typeface.BOLD);
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(getColor(R.color.toolbar));
        btnBg.setCornerRadius(Ui.dp(this, 10));
        previewButton.setBackground(btnBg);
        previewButton.setOnClickListener(v -> preview());
        LinearLayout.LayoutParams ctaLp = new LinearLayout.LayoutParams(-1, Ui.dp(this, 46));
        ctaLp.topMargin = Ui.dp(this, 4);
        body.addView(previewButton, ctaLp);

        stackScope=com.animeshelf.app.StackUi.intentRange(this,false);
        if(stackScope!=null)body.addView(stackScope);
        body.addView(SettingsUi.note(this, "例如：作品_{n}_{tags} 或 {name}_{tags}。点击预览将先检查全部目标名称与冲突，确认后图片及关联 XMP 一起重命名。"));
        setContentView(page);
        Ui.blueChrome(this, page);

        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { updateLivePreview(); }
        };
        pattern.addTextChangedListener(watcher);
        start.addTextChangedListener(watcher);
        step.addTextChangedListener(watcher);
        digits.addTextChangedListener(watcher);
        find.addTextChangedListener(watcher);
        replace.addTextChangedListener(watcher);
        useRegex.setOnCheckedChangeListener((b, v) -> updateLivePreview());
        ignoreCase.setOnCheckedChangeListener((b, v) -> updateLivePreview());
        caseSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { updateLivePreview(); }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });

        long firstId = ids.get(0);
        TaskUi.worker.execute(() -> {
            AppDatabase db = AppDatabase.get(this);
            Models.MediaItem item = db.getMedia(firstId);
            List<String> tagNames = new ArrayList<>();
            if (item != null) {
                for (Models.Tag t : db.getTagsForMedia(firstId)) {
                    if (t != null && t.name != null && !t.name.trim().isEmpty()) {
                        tagNames.add(t.name.trim());
                    }
                }
            }
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                sampleItem = item;
                sampleTags = tagNames;
                updateLivePreview();
            });
        });
    }

    private LinearLayout card(boolean accentBorder) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(getColor(R.color.surface));
        bg.setCornerRadius(Ui.dp(this, 12));
        bg.setStroke(Ui.dp(this, 1), getColor(accentBorder ? R.color.accent : R.color.line));
        box.setBackground(bg);
        return box;
    }

    private LinearLayout.LayoutParams cardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = Ui.dp(this, 12);
        return lp;
    }

    private LinearLayout.LayoutParams topMarginLp(int dp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(this, dp);
        return lp;
    }

    private TextView cardHeading(String text) {
        TextView tv = Ui.title(this, text, 14);
        tv.setTextColor(getColor(R.color.text));
        return tv;
    }

    private TextView fieldLabel(String text) {
        TextView tv = Ui.muted(this, text);
        tv.setTextSize(12);
        return tv;
    }

    private EditText createInput(String value, boolean numeric) {
        EditText input = new EditText(this);
        input.setTextColor(getColor(R.color.text));
        input.setTextSize(14);
        input.setSingleLine(true);
        input.setText(value == null ? "" : value);
        if (numeric) input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        return input;
    }

    private EditText compactField(LinearLayout row, String label, String value, boolean numeric, int leftMarginDp) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(fieldLabel(label));
        EditText input = createInput(value, numeric);
        col.addView(input, new LinearLayout.LayoutParams(-1, Ui.dp(this, 44)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMarginStart(Ui.dp(this, leftMarginDp));
        row.addView(col, lp);
        return input;
    }

    public RenameSpec buildSpec() {
        RenameSpec spec = new RenameSpec();
        spec.pattern = pattern.getText().toString();
        try {
            spec.start = Long.parseLong(start.getText().toString().trim());
            spec.step = Long.parseLong(step.getText().toString().trim());
            spec.digits = Integer.parseInt(digits.getText().toString().trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("请检查起点、步长和补零位数");
        }
        if (spec.start < 0 || spec.step < 1 || spec.digits < 0 || spec.digits > 12) {
            throw new IllegalArgumentException("起点不能为负，步长至少 1，补零位数为 0–12");
        }
        spec.find = find.getText().toString();
        spec.replace = replace.getText().toString();
        spec.useRegex = useRegex.isChecked();
        spec.ignoreCase = ignoreCase.isChecked();
        int idx = Math.max(0, Math.min(CASE_VALUES.length - 1, caseSpinner.getSelectedItemPosition()));
        spec.caseMode = CASE_VALUES[idx];
        return spec;
    }

    public void updateLivePreview() {
        if (livePreview == null) return;
        if (sampleItem == null) {
            livePreview.setText("示例预览：等待载入首项…");
            return;
        }
        try {
            String next = buildSpec().name(sampleItem, 0, sampleTags);
            livePreview.setTextColor(getColor(R.color.text));
            StringBuilder sb = new StringBuilder();
            sb.append("原：").append(sampleItem.name).append('\n');
            sb.append("新：").append(next);
            if (next.equals(sampleItem.name)) sb.append("（不变）");
            if (!sampleTags.isEmpty()) {
                sb.append("\n首项标签（").append(sampleTags.size()).append("）：")
                        .append(String.join("、", sampleTags.subList(0, Math.min(4, sampleTags.size()))));
                if (sampleTags.size() > 4) sb.append("…");
            }
            livePreview.setText(sb.toString());
        } catch (IllegalArgumentException e) {
            livePreview.setTextColor(getColor(R.color.accent));
            livePreview.setText("规则提示：" + e.getMessage());
        }
    }

    void variables() {
        ListPopupWindow menu = new ListPopupWindow(this);
        menu.setAnchorView(pattern);
        menu.setWidth(pattern.getWidth());
        menu.setModal(true);
        menu.setBackgroundDrawable(new ColorDrawable(getColor(R.color.surface2)));
        menu.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, LABELS) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                LinearLayout row = (LinearLayout) recycled;
                if (row == null) {
                    row = new LinearLayout(BatchRenameActivity.this);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setBaselineAligned(false);
                    int padding = Ui.dp(getContext(), 10);
                    row.setPadding(padding, padding, padding, padding);
                    row.setMinimumHeight(Ui.dp(getContext(), 48));
                    TextView label = Ui.title(getContext(), "", 14);
                    TextView token = Ui.muted(getContext(), "");
                    token.setTypeface(Typeface.MONOSPACE);
                    token.setGravity(Gravity.END);
                    row.addView(label, new LinearLayout.LayoutParams(0, -2, 3));
                    row.addView(token, new LinearLayout.LayoutParams(0, -2, 2));
                }
                ((TextView) row.getChildAt(0)).setText(LABELS[position]);
                ((TextView) row.getChildAt(1)).setText(KEYS[position]);
                return row;
            }
        });
        menu.setOnItemClickListener((parent, view, position, id) -> {
            int cursor = Math.max(0, pattern.getSelectionStart());
            pattern.getText().insert(cursor, KEYS[position]);
            menu.dismiss();
        });
        menu.show();
    }

    public void preview() {
        if (busy) return;
        RenameSpec spec;
        try {
            spec = buildSpec();
        } catch (IllegalArgumentException e) {
            Ui.toast(this, e.getMessage());
            return;
        }
        busy = true;
        boolean entire=stackScope!=null&&stackScope.isChecked();
        TaskUi.worker.execute(() -> {
            try {
                RenamePlan plan = RenamePlan.preview(this,com.animeshelf.app.StackUi.intentSelection(this,ids,entire),spec);
                runOnUiThread(() -> {
                    busy = false;
                    if (isDestroyed()) return;
                    showPreviewDialog(plan);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    busy = false;
                    if (!isDestroyed()) Ui.toast(this, SidecarManager.message(e));
                });
            }
        });
    }

    public static final int PREVIEW_FILTER_CHANGED = 0;
    public static final int PREVIEW_FILTER_UNCHANGED = 1;
    public static final int PREVIEW_FILTER_ALL = 2;

    public AlertDialog showPreviewDialog(RenamePlan plan) {
        List<IndexedEntry> allEntries = new ArrayList<>(plan.entries.size());
        List<IndexedEntry> changedEntries = new ArrayList<>();
        List<IndexedEntry> unchangedEntries = new ArrayList<>();
        for (int i = 0; i < plan.entries.size(); i++) {
            IndexedEntry wrapped = new IndexedEntry(i + 1, plan.entries.get(i));
            allEntries.add(wrapped);
            if (wrapped.entry.changed) changedEntries.add(wrapped);
            else unchangedEntries.add(wrapped);
        }
        int changedCount = changedEntries.size();
        int unchangedCount = unchangedEntries.size();

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);

        LinearLayout filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        filterRow.setBackgroundColor(getColor(R.color.surface));
        filterRow.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));

        TextView chipChanged = previewFilterChip(getString(R.string.rename_preview_filter_changed, changedCount));
        TextView chipUnchanged = previewFilterChip(getString(R.string.rename_preview_filter_unchanged, unchangedCount));
        TextView chipAll = previewFilterChip(getString(R.string.rename_preview_filter_all, allEntries.size()));
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        filterRow.addView(chipChanged, chipLp);
        LinearLayout.LayoutParams chipMidLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        chipMidLp.leftMargin = Ui.dp(this, 6);
        filterRow.addView(chipUnchanged, chipMidLp);
        LinearLayout.LayoutParams chipEndLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        chipEndLp.leftMargin = Ui.dp(this, 6);
        filterRow.addView(chipAll, chipEndLp);
        container.addView(filterRow, new LinearLayout.LayoutParams(-1, -2));

        View topLine = new View(this);
        topLine.setBackgroundColor(getColor(R.color.line));
        container.addView(topLine, new LinearLayout.LayoutParams(-1, Ui.dp(this, 1)));

        TextView emptyView = new TextView(this);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setTextSize(13);
        emptyView.setTextColor(getColor(R.color.muted));
        emptyView.setPadding(Ui.dp(this, 20), Ui.dp(this, 28), Ui.dp(this, 20), Ui.dp(this, 28));
        emptyView.setVisibility(View.GONE);
        container.addView(emptyView, new LinearLayout.LayoutParams(-1, -2));

        PreviewAdapter adapter = new PreviewAdapter();
        ListView list = new ListView(this);
        list.setDivider(new ColorDrawable(getColor(R.color.line)));
        list.setDividerHeight(Ui.dp(this, 1));
        list.setSelector(android.R.color.transparent);
        list.setAdapter(adapter);
        int maxListHeight = Math.min(Ui.dp(this, 400),
                Math.max(Ui.dp(this, 220), getResources().getDisplayMetrics().heightPixels * 52 / 100));
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(-1, maxListHeight);
        container.addView(list, listLp);

        java.util.function.IntConsumer selectFilter = mode -> {
            List<IndexedEntry> shown = mode == PREVIEW_FILTER_CHANGED ? changedEntries
                    : mode == PREVIEW_FILTER_UNCHANGED ? unchangedEntries : allEntries;
            adapter.setItems(shown);
            stylePreviewChip(chipChanged, mode == PREVIEW_FILTER_CHANGED);
            stylePreviewChip(chipUnchanged, mode == PREVIEW_FILTER_UNCHANGED);
            stylePreviewChip(chipAll, mode == PREVIEW_FILTER_ALL);
            if (shown.isEmpty()) {
                emptyView.setText(mode == PREVIEW_FILTER_UNCHANGED
                        ? getString(R.string.rename_preview_empty_unchanged)
                        : getString(R.string.rename_preview_empty_changed));
                emptyView.setVisibility(View.VISIBLE);
                list.setVisibility(View.GONE);
            } else {
                emptyView.setVisibility(View.GONE);
                list.setVisibility(View.VISIBLE);
                listLp.height = shown.size() <= 4 ? ViewGroup.LayoutParams.WRAP_CONTENT : maxListHeight;
                list.setLayoutParams(listLp);
                list.setSelection(0);
            }
        };
        chipChanged.setOnClickListener(v -> selectFilter.accept(PREVIEW_FILTER_CHANGED));
        chipUnchanged.setOnClickListener(v -> selectFilter.accept(PREVIEW_FILTER_UNCHANGED));
        chipAll.setOnClickListener(v -> selectFilter.accept(PREVIEW_FILTER_ALL));
        // Default to showing items that will actually change.
        selectFilter.accept(PREVIEW_FILTER_CHANGED);

        AlertDialog dialog = DisplayOptions.plain(new AlertDialog.Builder(this)
                .setTitle("重命名预览 · " + plan.entries.size() + " 张")
                .setView(container)
                .setPositiveButton("确认重命名", (d, n) -> FileWorkUi.submit(this, "重命名",
                        () -> FileJobs.get(this).createRename(plan), () -> {
                            setResult(RESULT_OK);
                            finish();
                        }))
                .setNegativeButton("取消", null)
                .show());
        Button confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (confirm != null) {
            confirm.setEnabled(changedCount > 0);
            if (changedCount == 0) {
                confirm.setTextColor(getColor(R.color.muted));
            }
        }
        return dialog;
    }

    private TextView previewFilterChip(String text) {
        TextView chip = new TextView(this);
        chip.setText(text);
        chip.setTextSize(12);
        chip.setGravity(Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
        chip.setMinHeight(Ui.dp(this, 34));
        chip.setPadding(Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6));
        chip.setClickable(true);
        chip.setFocusable(true);
        return chip;
    }

    private void stylePreviewChip(TextView chip, boolean selected) {
        chip.setSelected(selected);
        chip.setTypeface(Typeface.DEFAULT, selected ? Typeface.BOLD : Typeface.NORMAL);
        if (selected) {
            chip.setTextColor(getColor(R.color.ink));
            Ui.bg(chip, getColor(R.color.accent), 8);
        } else {
            chip.setTextColor(getColor(R.color.text));
            Ui.bg(chip, getColor(R.color.surface2), 8);
        }
    }

    public static CharSequence highlightFilenameDiff(
            String prefix,
            String before,
            String after,
            boolean showAfter,
            int accentColor,
            int highlightBg) {
        String target = showAfter ? after : before;
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(prefix);
        int base = sb.length();
        sb.append(target);
        if (before == null || after == null || before.equals(after)) return sb;
        int minLen = Math.min(before.length(), after.length());
        int commonPrefix = 0;
        while (commonPrefix < minLen && before.charAt(commonPrefix) == after.charAt(commonPrefix)) {
            commonPrefix++;
        }
        int commonSuffix = 0;
        while (commonSuffix < (minLen - commonPrefix)
                && before.charAt(before.length() - 1 - commonSuffix) == after.charAt(after.length() - 1 - commonSuffix)) {
            commonSuffix++;
        }
        int diffStart = commonPrefix;
        int diffEnd = target.length() - commonSuffix;
        if (diffEnd > diffStart) {
            sb.setSpan(new android.text.style.ForegroundColorSpan(accentColor),
                    base + diffStart, base + diffEnd, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new android.text.style.StyleSpan(Typeface.BOLD),
                    base + diffStart, base + diffEnd, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new android.text.style.BackgroundColorSpan(highlightBg),
                    base + diffStart, base + diffEnd, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return sb;
    }

    private static final class IndexedEntry {
        final int originalIndex;
        final RenamePlan.Entry entry;
        IndexedEntry(int originalIndex, RenamePlan.Entry entry) {
            this.originalIndex = originalIndex;
            this.entry = entry;
        }
    }

    private final class PreviewAdapter extends BaseAdapter {
        private List<IndexedEntry> items = Collections.emptyList();

        void setItems(List<IndexedEntry> next) {
            this.items = next == null ? Collections.emptyList() : next;
            notifyDataSetChanged();
        }

        @Override public int getCount() { return items.size(); }
        @Override public RenamePlan.Entry getItem(int position) { return items.get(position).entry; }
        @Override public long getItemId(int position) { return items.get(position).entry.id; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            PreviewHolder holder;
            if (convertView == null) {
                LinearLayout row = new LinearLayout(BatchRenameActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(Ui.dp(BatchRenameActivity.this, 20), Ui.dp(BatchRenameActivity.this, 10),
                        Ui.dp(BatchRenameActivity.this, 20), Ui.dp(BatchRenameActivity.this, 10));

                LinearLayout header = new LinearLayout(BatchRenameActivity.this);
                header.setOrientation(LinearLayout.HORIZONTAL);
                header.setGravity(Gravity.CENTER_VERTICAL);

                TextView indexBadge = new TextView(BatchRenameActivity.this);
                indexBadge.setTextSize(11);
                indexBadge.setTypeface(indexBadge.getTypeface(), Typeface.BOLD);
                indexBadge.setTextColor(getColor(R.color.muted));
                header.addView(indexBadge);

                TextView statusBadge = new TextView(BatchRenameActivity.this);
                statusBadge.setTextSize(11);
                statusBadge.setPadding(Ui.dp(BatchRenameActivity.this, 6), Ui.dp(BatchRenameActivity.this, 1),
                        Ui.dp(BatchRenameActivity.this, 6), Ui.dp(BatchRenameActivity.this, 1));
                LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(-2, -2);
                statusLp.leftMargin = Ui.dp(BatchRenameActivity.this, 8);
                header.addView(statusBadge, statusLp);
                row.addView(header);

                TextView beforeText = new TextView(BatchRenameActivity.this);
                beforeText.setTextSize(12);
                beforeText.setTextColor(getColor(R.color.muted));
                beforeText.setPadding(0, Ui.dp(BatchRenameActivity.this, 4), 0, 0);
                row.addView(beforeText);

                TextView afterText = new TextView(BatchRenameActivity.this);
                afterText.setTextSize(13.5f);
                afterText.setPadding(0, Ui.dp(BatchRenameActivity.this, 2), 0, 0);
                row.addView(afterText);

                holder = new PreviewHolder(indexBadge, statusBadge, beforeText, afterText);
                row.setTag(holder);
                convertView = row;
            } else {
                holder = (PreviewHolder) convertView.getTag();
            }

            IndexedEntry wrapped = items.get(position);
            RenamePlan.Entry entry = wrapped.entry;
            int accent = getColor(R.color.accent);
            int highlightBg = Ui.alpha(accent, 34);
            holder.indexBadge.setText("#" + wrapped.originalIndex);
            if (entry.changed) {
                holder.statusBadge.setText("修改");
                holder.statusBadge.setTextColor(accent);
                Ui.bg(holder.statusBadge, Ui.alpha(accent, 32), 6);
                holder.beforeText.setText(highlightFilenameDiff("原：", entry.before, entry.after, false, accent, highlightBg));
                holder.afterText.setText(highlightFilenameDiff("新：", entry.before, entry.after, true, accent, highlightBg));
                holder.afterText.setTextColor(getColor(R.color.text));
                holder.afterText.setTypeface(Typeface.DEFAULT);
            } else {
                holder.statusBadge.setText("不变");
                holder.statusBadge.setTextColor(getColor(R.color.muted));
                Ui.bg(holder.statusBadge, getColor(R.color.surface2), 6);
                holder.beforeText.setText("原：" + entry.before);
                holder.afterText.setText("新：" + entry.after);
                holder.afterText.setTextColor(getColor(R.color.muted));
                holder.afterText.setTypeface(Typeface.DEFAULT);
            }
            return convertView;
        }
    }

    private static final class PreviewHolder {
        final TextView indexBadge, statusBadge, beforeText, afterText;
        PreviewHolder(TextView indexBadge, TextView statusBadge, TextView beforeText, TextView afterText) {
            this.indexBadge = indexBadge;
            this.statusBadge = statusBadge;
            this.beforeText = beforeText;
            this.afterText = afterText;
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        if (pattern != null) {
            out.putString("pattern", pattern.getText().toString());
            out.putString("start", start.getText().toString());
            out.putString("step", step.getText().toString());
            out.putString("digits", digits.getText().toString());
            out.putString("find", find.getText().toString());
            out.putString("replace", replace.getText().toString());
            out.putBoolean("useRegex", useRegex.isChecked());
            out.putBoolean("ignoreCase", ignoreCase.isChecked());
            out.putInt("caseIndex", caseSpinner.getSelectedItemPosition());
        }
        super.onSaveInstanceState(out);
    }
}
