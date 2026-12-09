package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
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
        keepOldAlias.setChecked(true);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(-1, -2);
        cbLp.topMargin = Ui.dp(activity, 6);
        body.addView(keepOldAlias, cbLp);

        AlertDialog dialog = new AlertDialog.Builder(activity)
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
                return "已重命名标签";
            }, () -> {
                if (onRenamed != null) onRenamed.accept(value);
            });
        });
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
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
                return "已更新 " + count + " 个标签颜色";
            }, () -> {
                if (onSaved != null) onSaved.accept(resolved);
            });
        });
    }

    static void deleteTags(Activity activity, AppDatabase db, Collection<Long> ids, Runnable onDone) {
        if (ids == null || ids.isEmpty()) return;
        List<Long> list = new ArrayList<>(ids);
        String title = list.size() == 1 ? "删除标签" : "批量删除标签";
        TagUi.confirm(activity, title,
                "删除选中的 " + list.size() + " 个标签？会从所有图片和标签组移除，保留图片。相关图片将进入更新元数据，手动保存时才会写入 XMP。",
                () -> TaskUi.notice(activity, title, p -> {
                    int count = new TagGroups(db).deleteTags(list);
                    return "已删除 " + count + " 个标签";
                }, onDone));
    }
}
