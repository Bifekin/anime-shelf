package com.animeshelf.app;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.function.LongConsumer;

final class ViewerStackStrip {
    private final Activity activity;
    private final LinearLayout shell, tiles;
    private final LibraryQuery query;
    private final LongConsumer switchVersion;
    private int generation;
    private StackRepository.VersionGroup current;

    ViewerStackStrip(Activity activity, LinearLayout bottom, LibraryQuery query, LongConsumer switchVersion) {
        this.activity = activity;
        this.query = query;
        this.switchVersion = switchVersion;
        shell = new LinearLayout(activity);
        shell.setBackgroundColor(0xbf172035);
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        tiles = new LinearLayout(activity);
        scroll.addView(tiles);
        shell.addView(scroll, new LinearLayout.LayoutParams(0, Ui.dp(activity, 64), 1));
        shell.addView(StackUi.action(activity, "设主图", () -> {
            if (current != null && selected > 0) StackUi.cover(activity, current.id(), selected, query, null);
        }), new LinearLayout.LayoutParams(-2, -1));
        var grid=ToolbarIcons.button(activity,"grid","打开版本组网格",()->{
            if(current!=null)StackUi.openStackGrid(activity,current.id(),query);
        });
        shell.addView(grid,new LinearLayout.LayoutParams(Ui.dp(activity,48),-1));
        bottom.addView(shell, Math.max(0, bottom.getChildCount() - 1));
        shell.setVisibility(View.GONE);
    }

    private long selected;
    private boolean controls = true;

    void load(Models.MediaItem image) {
        int token = ++generation;
        if (image == null || image.stackId == 0 || image.offline || image.video) {
            current = null;
            updateVisibility();
            return;
        }
        selected = image.id;
        if (current != null && current.id() == image.stackId) render();
        else { current = null; updateVisibility(); }
        TaskUi.interactionWorker.execute(() -> {
            List<StackRepository.VersionGroup> groups = new StackRepository(AppDatabase.get(activity))
                    .groups(List.of(image.stackId), query);
            activity.runOnUiThread(() -> {
                if (generation != token || activity.isFinishing() || activity.isDestroyed()) return;
                current = groups.isEmpty() ? null : groups.get(0);
                render();
            });
        });
    }

    void controls(boolean visible) { controls = visible; updateVisibility(); }

    private void updateVisibility() { shell.setVisibility(controls && current != null ? View.VISIBLE : View.GONE); }

    private void render() {
        updateVisibility();
        tiles.removeAllViews();
        if (current == null) return;
        for (Models.MediaItem image : current.images()) {
            FrameLayout tile = new FrameLayout(activity);
            int edge = Ui.dp(activity, 56);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(edge, edge);
            params.setMargins(Ui.dp(activity, 4),Ui.dp(activity, 4),0,0);
            tiles.addView(tile, params);
            ImageView thumb = StackUi.thumbnail(activity, image, 192);
            tile.addView(thumb, new FrameLayout.LayoutParams(-1,-1));
            if (image.id == selected) {
                GradientDrawable border = new GradientDrawable();
                border.setColor(0);
                border.setStroke(Ui.dp(activity, 2), 0xffffffff);
                tile.setForeground(border);
            }
            if (image.id == current.cover()) {
                TextView star = Ui.muted(activity, "★");
                star.setTextColor(0xffffe08c);
                tile.addView(star);
            }
            tile.setContentDescription(image.name + (image.id == selected ? "，当前版本" : "")
                    + (image.id == current.cover() ? "，主图" : ""));
            tile.setOnClickListener(v -> switchVersion.accept(image.id));
        }
    }
}
