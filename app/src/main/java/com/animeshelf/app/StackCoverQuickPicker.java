package com.animeshelf.app;

import android.app.Activity;
import android.app.Dialog;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class StackCoverQuickPicker {
    private final Activity owner;
    private final LibraryQuery query;
    private final List<StackRepository.VersionGroup> groups;
    private final Map<Long, Long> pending = new LinkedHashMap<>();
    private final Dialog dialog;
    private final TextView heading;
    private final GridLayout images;
    private int position;
    private boolean advancing;

    static void show(Activity activity, List<Long> stacks, LibraryQuery query) {
        TaskUi.loadRead(activity, "读取版本组", () -> new StackRepository(AppDatabase.get(activity)).groups(stacks, query),
                groups -> {
                    if (groups.isEmpty()) Ui.toast(activity, "没有可快选的版本组");
                    else new StackCoverQuickPicker(activity, query, groups).show();
                });
    }

    private StackCoverQuickPicker(Activity owner, LibraryQuery query, List<StackRepository.VersionGroup> groups) {
        this.owner = owner;
        this.query = query;
        this.groups = groups;
        dialog = new Dialog(owner);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout body = StackUi.column(owner);
        body.setPadding(Ui.dp(owner, 12), Ui.dp(owner, 12), Ui.dp(owner, 12), Ui.dp(owner, 12));
        body.setBackgroundColor(owner.getColor(R.color.surface2));
        heading = Ui.muted(owner, "");
        body.addView(heading);
        ScrollView scroll = new ScrollView(owner);
        body.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        images = new GridLayout(owner);
        images.setColumnCount(owner.getResources().getConfiguration().screenWidthDp >= 600 ? 3 : 2);
        scroll.addView(images);
        LinearLayout actions = new LinearLayout(owner);
        body.addView(actions);
        actions.addView(StackUi.action(owner, "上一组", () -> { if (!advancing && position > 0) { position--; render(); } }));
        actions.addView(StackUi.action(owner, "跳过", () -> {
            if (advancing) return;
            pending.remove(groups.get(position).id());
            next();
        }));
        actions.addView(StackUi.action(owner, "完成并保存", this::save));
        dialog.setContentView(body);
    }

    private void show() {
        dialog.show();
        dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        render();
    }

    private void render() {
        StackRepository.VersionGroup group = groups.get(position);
        heading.setText("第 " + (position + 1) + " / " + groups.size() + " 组 · " + group.images().get(0).relativePath);
        images.removeAllViews();
        int width = (owner.getResources().getDisplayMetrics().widthPixels - Ui.dp(owner, 38)) / images.getColumnCount();
        long current = pending.getOrDefault(group.id(), group.cover());
        for (Models.MediaItem image : group.images()) {
            LinearLayout tile = StackUi.column(owner);
            tile.addView(StackUi.thumbnail(owner, image, 480), new LinearLayout.LayoutParams(-1, width));
            TextView label = Ui.muted(owner, (image.id == current ? "★ " : "") + StackUi.description(image));
            label.setMaxLines(3);
            tile.addView(label);
            images.addView(tile, new ViewGroup.LayoutParams(width, -2));
            tile.setOnClickListener(v -> {
                if (advancing) return;
                pending.put(group.id(), image.id);
                advancing = true;
                tile.setAlpha(.65f);
                tile.postDelayed(() -> {
                    advancing = false;
                    if (dialog.isShowing()) next();
                }, 100);
            });
        }
        if (images.getParent() instanceof ScrollView scroll) scroll.scrollTo(0, 0);
        ThumbnailLoader thumbnails = ThumbnailLoader.get(owner);
        for (int i = position + 1; i < Math.min(groups.size(), position + 3); i++)
            for (Models.MediaItem image : groups.get(i).images()) thumbnails.prefetch(image, 480);
    }

    private void next() {
        if (position + 1 == groups.size()) save();
        else { position++; render(); }
    }

    private void save() {
        if (!dialog.isShowing()) return;
        dialog.dismiss();
        if (pending.isEmpty()) return;
        TaskUi.load(owner, "保存主图", () -> {
            new StackRepository(AppDatabase.get(owner)).covers(pending, query);
            StackRepository.changed(owner);
            return pending.size();
        }, count -> Ui.toast(owner, "已更新 " + count + " 组主图"));
    }
}
