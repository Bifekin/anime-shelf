package com.animeshelf.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

final class StackBottomSheet {
    static void show(Activity a, Models.MediaItem original, LibraryQuery query) {
        TaskUi.loadRead(a, "读取版本组",
                () -> new StackRepository(AppDatabase.get(a)).groups(List.of(original.stackId), query),
                groups -> {
                    if (groups.isEmpty()) { Ui.toast(a, "当前仅有一个可见版本"); return; }
                    open(a, groups.get(0), query);
                });
    }

    private static void open(Activity a, StackRepository.VersionGroup group, LibraryQuery query) {
        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout body = StackUi.column(a);
        int margin = Ui.dp(a, 12);
        body.setPadding(margin, margin, margin, margin);
        body.setBackgroundColor(a.getColor(R.color.surface2));
        TextView title = Ui.muted(a, "版本组 · " + group.images().size() + " 张");
        body.addView(title);
        HorizontalScrollView scroll = new HorizontalScrollView(a);
        LinearLayout row = new LinearLayout(a);
        scroll.addView(row);
        body.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        for (Models.MediaItem image : group.images()) {
            LinearLayout card = StackUi.column(a);
            card.setPadding(margin / 2, margin / 2, margin / 2, 0);
            row.addView(card, new LinearLayout.LayoutParams(Ui.dp(a, 210), -1));
            var thumbnail = StackUi.thumbnail(a, image, 480);
            card.addView(thumbnail, new LinearLayout.LayoutParams(-1, 0, 1));
            thumbnail.setOnClickListener(v -> {
                dialog.dismiss();
                a.startActivity(new Intent(a, ViewerActivity.class).putExtra("ids", new long[]{image.id})
                        .putExtra("query", query.json()).putExtra("standaloneStackVersion", true).putExtra("selectedId", image.id));
            });
            TextView label = Ui.muted(a, (image.id == group.cover() ? "★ 主图 · " : "") + StackUi.description(image));
            label.setMaxLines(3);
            card.addView(label);
            LinearLayout actions = new LinearLayout(a);
            card.addView(actions);
            actions.addView(StackUi.action(a, "设主图", () -> StackUi.cover(a, group.id(), image.id, query, dialog::dismiss)),
                    new LinearLayout.LayoutParams(0, -2, 1));
            actions.addView(StackUi.action(a, "移出", () -> StackUi.remove(a, List.of(image.id), query, dialog::dismiss)),
                    new LinearLayout.LayoutParams(0, -2, 1));
            actions.addView(StackUi.action(a, "删除", () -> {
                dialog.dismiss();
                TrashUi.confirm(a, List.of(image.id));
            }), new LinearLayout.LayoutParams(0, -2, 1));
        }
        body.addView(StackUi.action(a, "取消堆叠", () -> StackUi.remove(a,
                group.images().stream().map(m -> m.id).collect(java.util.stream.Collectors.toList()), query, dialog::dismiss)));
        dialog.setContentView(body);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, a.getResources().getDisplayMetrics().heightPixels / 2);
        }
    }
}
