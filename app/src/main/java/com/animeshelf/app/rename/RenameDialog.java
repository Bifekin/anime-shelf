package com.animeshelf.app.rename;

import android.app.*;
import android.content.Intent;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.*;
import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.DisplayOptions;
import com.animeshelf.app.FileJobs;
import com.animeshelf.app.FileWorkUi;
import com.animeshelf.app.R;
import com.animeshelf.app.SelectionStore;
import com.animeshelf.app.SidecarManager;
import com.animeshelf.app.TaskUi;
import com.animeshelf.app.Ui;
import java.util.*;

public final class RenameDialog {
    public static EditText field(Activity a, LinearLayout body, String label, String value, boolean numeric) {
        body.addView(Ui.muted(a, label));
        EditText input = new EditText(a);
        input.setTextColor(a.getColor(R.color.text));
        input.setSingleLine(true);
        input.setMinimumHeight(Ui.dp(a, 52));
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setIncludeFontPadding(true);
        input.setText(value);
        if (numeric) input.setInputType(InputType.TYPE_CLASS_NUMBER);
        body.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return input;
    }

    public static void show(Activity a, List<Long> selected) {
        List<Long> ids = selected instanceof com.animeshelf.app.ShuffleGrant ? selected : new ArrayList<>(new LinkedHashSet<>(selected));
        if (ids.size() != 1) {
            Intent intent = new Intent(a, BatchRenameActivity.class);
            if (ids instanceof com.animeshelf.app.ShuffleGrant) com.animeshelf.app.ShuffleGrant.attach(intent, ids);
            else intent.putExtra("selection", SelectionStore.save(a, ids));
            a.startActivityForResult(intent, BatchRenameActivity.REQUEST);
            return;
        }
        TaskUi.load(a, "读取文件名", () -> AppDatabase.get(a).getMedia(ids.get(0)), m -> {
            if (m == null) {
                Ui.toast(a, "图片记录已变化");
                return;
            }
            LinearLayout body = new LinearLayout(a);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0);
            EditText name = field(a, body, "新文件名（保留原扩展名）", SidecarManager.baseName(m.name), false);
            name.selectAll();
            AlertDialog d = DisplayOptions.plain(new com.animeshelf.app.GalleryDialogBuilder(a)
                    .setTitle("重命名")
                    .setView(body)
                    .setPositiveButton("确定", null)
                    .setNegativeButton("取消", null)
                    .show());
            d.getButton(-1).setOnClickListener(v -> {
                RenameSpec spec = new RenameSpec();
                spec.literalStem = name.getText().toString();
                d.getButton(-1).setEnabled(false);
                TaskUi.worker.execute(() -> {
                    try {
                        RenamePlan plan = RenamePlan.preview(a, ids, spec);
                        a.runOnUiThread(() -> {
                            if (a.isDestroyed()) return;
                            d.dismiss();
                            FileWorkUi.submit(a, "重命名", () -> {
                                com.animeshelf.app.ShuffleGrant.require(a, ids);
                                return FileJobs.get(a).createRename(plan);
                            }, null);
                        });
                    } catch (Exception e) {
                        a.runOnUiThread(() -> {
                            if (!a.isDestroyed()) {
                                d.getButton(-1).setEnabled(true);
                                name.setError(SidecarManager.message(e));
                            }
                        });
                    }
                });
            });
        });
    }
}
