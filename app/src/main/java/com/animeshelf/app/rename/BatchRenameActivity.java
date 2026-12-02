package com.animeshelf.app.rename;

import android.app.*;
import android.graphics.Color;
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
    public Spinner caseSpinner;
    public TextView livePreview;
    LinearLayout body;
    Models.MediaItem sampleItem;
    boolean busy;

    public static final String[] LABELS = {"原文件名", "计数器", "当前日期", "当前时间", "拍摄日期（缺失用修改日期）", "图片宽度", "图片高度", "所属文件夹", "评分", "扩展名"};
    public static final String[] KEYS = {"{name}", "{n}", "{date}", "{time}", "{takenDate}", "{width}", "{height}", "{folder}", "{rating}", "{ext}"};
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
        ImageButton preview = ToolbarIcons.button(this, "check", "预览重命名", this::preview);
        ImageButton variables = ToolbarIcons.button(this, "moreHorizontal", "插入变量", this::variables);
        preview.setImageDrawable(new ToolbarIcons.Icon("check", Color.WHITE));
        variables.setImageDrawable(new ToolbarIcons.Icon("moreHorizontal", Color.WHITE));
        bar.addView(preview);
        bar.addView(variables);
        page.addView(bar);

        ScrollView scroll = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(Ui.dp(this, 20), Ui.dp(this, 16), Ui.dp(this, 20), Ui.dp(this, 24));
        scroll.addView(body);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        livePreview = new TextView(this);
        livePreview.setTextSize(13);
        livePreview.setTextColor(getColor(R.color.text));
        livePreview.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(getColor(R.color.surface));
        cardBg.setCornerRadius(Ui.dp(this, 8));
        cardBg.setStroke(Ui.dp(this, 1), getColor(R.color.line));
        livePreview.setBackground(cardBg);
        livePreview.setText("示例预览：加载中…");
        LinearLayout.LayoutParams previewLp = new LinearLayout.LayoutParams(-1, -2);
        previewLp.bottomMargin = Ui.dp(this, 12);
        body.addView(livePreview, previewLp);

        pattern = RenameDialog.field(this, body, "名称模板（保留原扩展名）", state == null ? "{name}" : state.getString("pattern"), false);
        SettingsUi.divider(body);
        start = RenameDialog.field(this, body, "计数起点", state == null ? "1" : state.getString("start"), true);
        step = RenameDialog.field(this, body, "计数步长", state == null ? "1" : state.getString("step"), true);
        digits = RenameDialog.field(this, body, "补零位数（0–12）", state == null ? "4" : state.getString("digits"), true);

        SettingsUi.divider(body);
        find = RenameDialog.field(this, body, "查找替换 · 查找内容（可选）", state == null ? "" : state.getString("find", ""), false);
        replace = RenameDialog.field(this, body, "替换为（正则支持 $1 分组）", state == null ? "" : state.getString("replace", ""), false);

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
        body.addView(flagsRow, new LinearLayout.LayoutParams(-1, -2));

        TextView caseLabel = Ui.muted(this, "大小写转换");
        caseLabel.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 4));
        body.addView(caseLabel);
        caseSpinner = DisplayOptions.choices(this, CASE_LABELS);
        int savedCase = state == null ? 0 : Math.max(0, Math.min(CASE_VALUES.length - 1, state.getInt("caseIndex", 0)));
        caseSpinner.setSelection(savedCase);
        body.addView(caseSpinner, new LinearLayout.LayoutParams(-1, Ui.dp(this, 44)));

        body.addView(SettingsUi.note(this, "例如：作品_{n}_{name}，并可链式配合正则查找替换与大小写转换。右上角可插入变量；点击确认先检查全部目标名称与冲突，预览后才执行，图片及关联 XMP 一起重命名。"));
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
            Models.MediaItem item = AppDatabase.get(this).getMedia(firstId);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                sampleItem = item;
                updateLivePreview();
            });
        });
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
            String next = buildSpec().name(sampleItem, 0);
            livePreview.setTextColor(getColor(R.color.text));
            livePreview.setText("示例预览：\n" + sampleItem.name + "\n→ " + next + (next.equals(sampleItem.name) ? "（不变）" : ""));
        } catch (IllegalArgumentException e) {
            livePreview.setTextColor(getColor(R.color.accent));
            livePreview.setText("规则提示：" + e.getMessage());
        }
    }

    void variables() {
        PopupMenu menu = new PopupMenu(this, pattern);
        for (int n = 0; n < LABELS.length; n++) menu.getMenu().add(0, n, n, LABELS[n]);
        menu.setOnMenuItemClickListener(item -> {
            pattern.getText().insert(Math.max(0, pattern.getSelectionStart()), KEYS[item.getItemId()]);
            return true;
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
        TaskUi.worker.execute(() -> {
            try {
                RenamePlan plan = RenamePlan.preview(this, ids, spec);
                runOnUiThread(() -> {
                    busy = false;
                    if (isDestroyed()) return;
                    String[] rows = new String[Math.min(100, plan.entries.size())];
                    for (int n = 0; n < rows.length; n++) {
                        RenamePlan.Entry e = plan.entries.get(n);
                        rows[n] = e.before + "\n→ " + e.after + (e.changed ? "" : "（不变）");
                    }
                    DisplayOptions.plain(new AlertDialog.Builder(this)
                            .setTitle("重命名预览 · " + plan.entries.size() + " 张" + (plan.entries.size() > 100 ? "（显示前100项）" : ""))
                            .setItems(rows, null)
                            .setPositiveButton("确认重命名", (d, n) -> FileWorkUi.submit(this, "重命名",
                                    () -> FileJobs.get(this).createRename(plan), () -> {
                                        setResult(RESULT_OK);
                                        finish();
                                    }))
                            .setNegativeButton("取消", null)
                            .show());
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    busy = false;
                    if (!isDestroyed()) Ui.toast(this, SidecarManager.message(e));
                });
            }
        });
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
