package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Shared tag governance actions used by both TagBrowser and TagManagementActivity. */
final class TagBatchActions {
    private TagBatchActions() {}

    static AlertDialog renameSingle(Activity activity, AppDatabase db, long tagId, String currentName,
                                    Consumer<String> onRenamed) {
        LinearLayout body = TagUi.column(activity);
        body.setPadding(Ui.dp(activity, 20), Ui.dp(activity, 4), Ui.dp(activity, 20), Ui.dp(activity, 8));
        EditText text = TagUi.field(activity, "新名称");
        text.setText(currentName == null ? "" : currentName);
        body.addView(text);

        CheckBox keepOldAlias = new CheckBox(activity);
        keepOldAlias.setText("保留旧名为别名");
        keepOldAlias.setTextColor(activity.getColor(R.color.text));
        keepOldAlias.setTextSize(14);
        ActionStyle.toggle(keepOldAlias);
        keepOldAlias.setChecked(true);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(-1, -2);
        cbLp.topMargin = Ui.dp(activity, 6);
        body.addView(keepOldAlias, cbLp);

        AlertDialog dialog = new GalleryDialogBuilder(activity)
                .setTitle("重命名标签")
                .setView(body)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = text.getText().toString().trim();
            if (value.isEmpty()) {
                text.setError("请输入内容");
                return;
            }
            boolean keepAlias = keepOldAlias.isChecked();
            dialog.dismiss();
            TaskUi.notice(activity, "重命名标签", p -> {
                if (!db.renameTag(tagId, value, keepAlias)) {
                    throw new IllegalArgumentException("名称已被标签或别名使用，或记录已变化");
                }
                return onRenamed==null?"已重命名标签":null;
            }, () -> {
                if (onRenamed != null) onRenamed.accept(value);
            });
        });
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        return dialog;
    }

    static AlertDialog manageAliases(Activity activity, AppDatabase db,
                                     long tagId, String tagName, Runnable onMutated) {
        LinearLayout body = TagUi.column(activity);
        body.setPadding(Ui.dp(activity, 16), Ui.dp(activity, 8), Ui.dp(activity, 16), Ui.dp(activity, 8));

        LinearLayout inputRow = new LinearLayout(activity);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText aliasInput = TagUi.field(activity, "输入别名");
        inputRow.addView(aliasInput, new LinearLayout.LayoutParams(0, -2, 1));
        Button addBtn = Ui.button(activity, "添加");
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(-2, Ui.dp(activity, 44));
        addLp.leftMargin = Ui.dp(activity, 8);
        inputRow.addView(addBtn, addLp);
        body.addView(inputRow);

        TextView errorView = Ui.muted(activity, "");
        errorView.setTextColor(activity.getColor(R.color.semantic_danger));
        errorView.setTextSize(12);
        errorView.setSingleLine(true);
        errorView.setEllipsize(TextUtils.TruncateAt.END);
        errorView.setPadding(Ui.dp(activity, 2), Ui.dp(activity, 4), Ui.dp(activity, 2), Ui.dp(activity, 4));
        errorView.setVisibility(View.GONE);
        body.addView(errorView);

        TextView emptyAlias = Ui.muted(activity, "正在读取别名…");
        emptyAlias.setPadding(Ui.dp(activity, 2), Ui.dp(activity, 12), Ui.dp(activity, 2), Ui.dp(activity, 12));
        body.addView(emptyAlias);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout chipRows = TagUi.column(activity);
        scroll.addView(chipRows, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, -2);
        scrollLp.topMargin = Ui.dp(activity, 6);
        scroll.setVisibility(View.GONE);
        body.addView(scroll, scrollLp);

        List<String> aliases = new ArrayList<>();
        boolean[] loading = {true};
        boolean[] busy = {false};

        AlertDialog dialog = new GalleryDialogBuilder(activity)
                .setTitle("管理别名 · " + (tagName == null ? "" : tagName))
                .setView(body)
                .setPositiveButton("完成", null)
                .create();

        Runnable[] renderRef = new Runnable[1];
        renderRef[0] = () -> {
            chipRows.removeAllViews();
            if (loading[0]) {
                emptyAlias.setText("正在读取别名…");
                emptyAlias.setVisibility(View.VISIBLE);
                scroll.setVisibility(View.GONE);
                return;
            }
            if (aliases.isEmpty()) {
                emptyAlias.setText("暂无历史别名");
                emptyAlias.setVisibility(View.VISIBLE);
                scroll.setVisibility(View.GONE);
                return;
            }
            emptyAlias.setVisibility(View.GONE);
            scroll.setVisibility(View.VISIBLE);
            int maxWidth = Math.max(Ui.dp(activity, 220),
                    activity.getResources().getDisplayMetrics().widthPixels - Ui.dp(activity, 88));
            int gap = Ui.dp(activity, 6);
            int chipPadH = Ui.dp(activity, 10);
            int chipPadV = Ui.dp(activity, 5);
            Paint measure = new Paint(Paint.ANTI_ALIAS_FLAG);
            measure.setTextSize(13 * activity.getResources().getDisplayMetrics().scaledDensity);
            LinearLayout currentLine = null;
            int used = 0;
            for (int i = 0; i < aliases.size(); i++) {
                String alias = aliases.get(i);
                int estWidth = (int) Math.ceil(measure.measureText(alias)) + chipPadH * 2 + Ui.dp(activity, 26);
                if (currentLine == null || (used > 0 && used + estWidth > maxWidth)) {
                    currentLine = new LinearLayout(activity);
                    currentLine.setOrientation(LinearLayout.HORIZONTAL);
                    currentLine.setGravity(Gravity.CENTER_VERTICAL);
                    LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(-1, -2);
                    if (chipRows.getChildCount() > 0) lineLp.topMargin = gap;
                    chipRows.addView(currentLine, lineLp);
                    used = 0;
                }
                LinearLayout pill = new LinearLayout(activity);
                pill.setOrientation(LinearLayout.HORIZONTAL);
                pill.setGravity(Gravity.CENTER_VERTICAL);
                pill.setPadding(chipPadH, chipPadV, Ui.dp(activity, 6), chipPadV);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(activity.getColor(R.color.surface));
                bg.setCornerRadius(Ui.dp(activity, 14));
                bg.setStroke(Ui.dp(activity, 1), activity.getColor(R.color.line));
                pill.setBackground(bg);

                TextView label = new TextView(activity);
                label.setText(alias);
                label.setTextSize(13);
                label.setTextColor(activity.getColor(R.color.text));
                label.setSingleLine(true);
                label.setEllipsize(TextUtils.TruncateAt.END);
                pill.addView(label);

                TextView removeBtn = new TextView(activity);
                removeBtn.setText("×");
                ActionStyle.icon(removeBtn);
                removeBtn.setTextSize(15);
                removeBtn.setTextColor(activity.getColor(R.color.muted));
                removeBtn.setGravity(Gravity.CENTER);
                removeBtn.setPadding(Ui.dp(activity, 6), 0, Ui.dp(activity, 4), 0);
                removeBtn.setContentDescription("删除别名：" + alias);
                removeBtn.setClickable(true);
                removeBtn.setFocusable(true);
                removeBtn.setOnClickListener(v -> {
                    if (busy[0]) return;
                    busy[0] = true;
                    addBtn.setEnabled(false);
                    TaskUi.worker.execute(() -> {
                        boolean deleted = db.deleteTagAlias(tagId, alias);
                        List<String> updated = deleted ? db.getTagAliases(tagId) : null;
                        activity.runOnUiThread(() -> {
                            busy[0] = false;
                            addBtn.setEnabled(true);
                            if (activity.isFinishing() || activity.isDestroyed()) return;
                            if (deleted) {
                                aliases.clear();
                                if (updated != null) aliases.addAll(updated);
                                errorView.setVisibility(View.GONE);
                                renderRef[0].run();
                                if (onMutated != null) onMutated.run();
                            }
                        });
                    });
                });
                pill.addView(removeBtn);

                LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(-2, -2);
                if (used > 0) pillLp.leftMargin = gap;
                currentLine.addView(pill, pillLp);
                used += estWidth + gap;
            }
        };

        aliasInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                errorView.setVisibility(View.GONE);
            }
        });

        addBtn.setOnClickListener(v -> {
            if (busy[0]) return;
            String value = aliasInput.getText().toString().trim();
            busy[0] = true;
            addBtn.setEnabled(false);
            TaskUi.worker.execute(() -> {
                AppDatabase.AliasResult result = db.addTagAlias(tagId, value);
                List<String> updated = result.status == AppDatabase.AliasStatus.ADDED
                        ? db.getTagAliases(tagId) : null;
                activity.runOnUiThread(() -> {
                    busy[0] = false;
                    addBtn.setEnabled(true);
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    if (result.status == AppDatabase.AliasStatus.ADDED) {
                        aliasInput.setText("");
                        errorView.setVisibility(View.GONE);
                        aliases.clear();
                        if (updated != null) aliases.addAll(updated);
                        loading[0] = false;
                        renderRef[0].run();
                        if (onMutated != null) onMutated.run();
                        return;
                    }
                    String err;
                    switch (result.status) {
                        case EMPTY:
                            err = "请输入别名";
                            break;
                        case SAME_AS_CURRENT:
                            err = "与当前标签名相同";
                            break;
                        case ALREADY_EXISTS:
                            err = "该别名已存在";
                            break;
                        case CONFLICT_TAG:
                            err = "已被标签「" + result.conflictName + "」使用";
                            break;
                        case CONFLICT_ALIAS:
                            err = "已被标签「" + result.conflictName + "」的别名使用";
                            break;
                        default:
                            err = "无法添加别名";
                            break;
                    }
                    errorView.setText(err);
                    errorView.setVisibility(View.VISIBLE);
                });
            });
        });

        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        TaskUi.interactionWorker.execute(() -> {
            List<String> loaded = db.getTagAliases(tagId);
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed() || !dialog.isShowing()) return;
                aliases.clear();
                aliases.addAll(loaded);
                loading[0] = false;
                renderRef[0].run();
            });
        });
        return dialog;
    }

    static void addToGroup(Activity activity, Collection<Long> ids, Runnable onDone) {
        if (ids == null || ids.isEmpty()) return;
        TagGroupUi.batchMembership(activity, new ArrayList<>(ids), true, onDone);
    }

    static void rename(Activity activity, AppDatabase db, List<TagBatchRenameDialog.Target> targets,
                       Consumer<List<TagBatchRenameDialog.PreviewItem>> onApplied) {
        if (targets == null || targets.isEmpty()) return;
        if (targets.size() == 1) {
            TagBatchRenameDialog.Target t = targets.get(0);
            renameSingle(activity, db, t.id, t.name, newName -> {
                if (onApplied != null) {
                    onApplied.accept(Collections.singletonList(
                            new TagBatchRenameDialog.PreviewItem(t.id, t.name, newName, !newName.equals(t.name), null)));
                }
            });
            return;
        }
        TagBatchRenameDialog.open(activity, db, targets, onApplied);
    }

    static void editColor(Activity activity, AppDatabase db, Collection<Long> ids, int initialColor,
                          IntConsumer onSaved) {
        if (ids == null || ids.isEmpty()) return;
        List<Long> list = new ArrayList<>(ids);
        if (list.size() == 1) {
            TagColors.edit(activity, list.get(0), color -> {
                if (onSaved != null) onSaved.accept(color);
            });
            return;
        }
        TagColors.choose(activity, "已选 " + list.size() + " 个标签", initialColor, value -> {
            int resolved = value == 0 ? TagColors.randomColor() : value;
            TaskUi.notice(activity, "批量修改标签颜色", p -> {
                int count = TagColors.saveBatch(db, list, resolved);
                return count==list.size()&&onSaved!=null?null:"已更新 " + count + " / " + list.size() + " 个标签颜色";
            }, () -> {
                if (onSaved != null) onSaved.accept(resolved);
            });
        });
    }

    static void deleteTags(Activity activity, AppDatabase db, Collection<Long> ids, Runnable onDone) {
        if (ids == null || ids.isEmpty()) return;
        List<Long> list = new ArrayList<>(ids);
        String title = list.size() == 1 ? "删除标签" : "批量删除标签";
        Ui.confirmDanger(activity, title,
                "删除选中的 " + list.size() + " 个标签？会从所有图片和标签组移除，保留图片。相关图片将进入更新元数据，手动保存时才会写入 XMP。",
                () -> TaskUi.notice(activity, title, p -> {
                    int count = new TagGroups(db).deleteTags(list);
                    return "已删除 " + count + " 个标签";
                }, onDone));
    }
}
