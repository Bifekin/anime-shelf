package com.animeshelf.app;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

final class ViewerStackStrip {
    interface SwitchVersion { void open(long id, int position); }

    private final Activity activity;
    private final LinearLayout shell;
    private final RecyclerView tiles;
    private final Versions versions = new Versions();
    private final LibraryQuery query;
    private final SwitchVersion switchVersion;
    private final AtomicInteger generation = new AtomicInteger();
    private StackRepository.VersionGroup current;
    private Models.MediaItem pending;
    private int selected = RecyclerView.NO_POSITION;
    private boolean controls = true;

    ViewerStackStrip(Activity activity, LinearLayout bottom, LibraryQuery query, SwitchVersion switchVersion) {
        this.activity = activity;
        this.query = query;
        this.switchVersion = switchVersion;
        shell = new LinearLayout(activity);
        shell.setBackgroundColor(0xbf172035);
        tiles = new RecyclerView(activity);
        tiles.setLayoutManager(new LinearLayoutManager(activity, RecyclerView.HORIZONTAL, false));
        tiles.setHasFixedSize(true);
        tiles.setItemAnimator(null);
        tiles.setAdapter(versions);
        shell.addView(tiles, new LinearLayout.LayoutParams(0, Ui.dp(activity, 64), 1));
        shell.addView(StackUi.action(activity, "设主图", () -> {
            if (current != null && selected >= 0)
                StackUi.cover(activity, current.id(), current.images().get(selected).id, query, null);
        }), new LinearLayout.LayoutParams(-2, -1));
        var grid=ToolbarIcons.button(activity,"grid","打开版本组网格",()->{
            if(current!=null)StackUi.openStackGrid(activity,current.id(),query);
        });
        shell.addView(grid,new LinearLayout.LayoutParams(Ui.dp(activity,48),-1));
        bottom.addView(shell, Math.max(0, bottom.getChildCount() - 1));
        shell.setVisibility(View.GONE);
    }

    void load(Models.MediaItem image, int clickedPosition) {
        int token = generation.incrementAndGet();
        pending = null;
        if (image == null || image.stackId == 0 || image.offline || image.video) {
            show(null, RecyclerView.NO_POSITION);
            return;
        }
        // A direct tap already identifies the exact member. External changes still reload the group.
        if (clickedPosition >= 0 && current != null && current.id() == image.stackId
                && clickedPosition < current.images().size() && current.images().get(clickedPosition).id == image.id) {
            show(current, clickedPosition);
            return;
        }
        if (current != null && (current.id() != image.stackId || current.images().get(selected).id != image.id))
            show(null, RecyclerView.NO_POSITION);
        if (!controls) {
            pending = image;
            return;
        }
        TaskUi.interactionWorker.execute(() -> {
            if (generation.get() != token) return;
            List<StackRepository.VersionGroup> groups = new StackRepository(AppDatabase.get(activity))
                    .groups(List.of(image.stackId), query);
            StackRepository.VersionGroup group = groups.isEmpty() ? null : groups.get(0);
            int position = indexOf(group, image.id);
            activity.runOnUiThread(() -> {
                if (generation.get() != token || activity.isFinishing() || activity.isDestroyed()) return;
                show(position < 0 ? null : group, position);
            });
        });
    }

    private static int indexOf(StackRepository.VersionGroup group, long id) {
        if (group != null) {
            for (int i = 0; i < group.images().size(); i++) {
                if (group.images().get(i).id == id) return i;
            }
        }
        return RecyclerView.NO_POSITION;
    }

    void controls(boolean visible) {
        controls = visible;
        if (visible && pending != null) load(pending, RecyclerView.NO_POSITION);
        updateVisibility();
    }

    private void updateVisibility() { shell.setVisibility(controls && current != null ? View.VISIBLE : View.GONE); }

    void show(StackRepository.VersionGroup group, int position) {
        int previous = selected;
        selected = position;
        if (current != group) {
            int oldCount = versions.getItemCount();
            current = group;
            if (oldCount > 0) versions.notifyItemRangeRemoved(0, oldCount);
            if (current != null) versions.notifyItemRangeInserted(0, versions.getItemCount());
            if (position >= 0) tiles.scrollToPosition(position);
        } else if (position != previous) {
            versions.notifyItemChanged(previous, Boolean.TRUE);
            versions.notifyItemChanged(position, Boolean.TRUE);
        }
        updateVisibility();
    }

    private final class Versions extends RecyclerView.Adapter<Tile> {
        @Override public int getItemCount() { return current == null ? 0 : current.images().size(); }

        @NonNull @Override public Tile onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Tile tile = new Tile(new FrameLayout(activity));
            tile.itemView.setOnClickListener(v -> {
                int position = tile.getBindingAdapterPosition();
                if (position >= 0 && current != null) switchVersion.open(current.images().get(position).id, position);
            });
            return tile;
        }

        @Override public void onBindViewHolder(@NonNull Tile tile, int position, @NonNull List<Object> payloads) {
            if (payloads.isEmpty()) onBindViewHolder(tile, position);
            else bindState(tile, position);
        }

        @Override public void onBindViewHolder(@NonNull Tile tile, int position) {
            Models.MediaItem image = current.images().get(position);
            ThumbnailLoader.get(activity).load(image, tile.thumb, 192);
            bindState(tile, position);
        }

        private void bindState(Tile tile, int position) {
            Models.MediaItem image = current.images().get(position);
            boolean active = position == selected;
            boolean cover = image.id == current.cover();
            tile.itemView.setForeground(active ? tile.border : null);
            tile.itemView.setSelected(active);
            tile.star.setVisibility(cover ? View.VISIBLE : View.GONE);
            tile.itemView.setContentDescription(image.name + (active ? "，当前版本" : "") + (cover ? "，主图" : ""));
        }

        @Override public void onViewRecycled(@NonNull Tile tile) {
            ThumbnailLoader.get(activity).cancel(tile.thumb);
        }
    }

    private final class Tile extends RecyclerView.ViewHolder {
        final ImageView thumb = new ImageView(activity);
        final TextView star = Ui.muted(activity, "★");
        final GradientDrawable border = new GradientDrawable();

        Tile(FrameLayout tile) {
            super(tile);
            int edge = Ui.dp(activity, 56);
            int margin = Ui.dp(activity, 4);
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(edge, edge);
            params.setMargins(margin, margin, 0, 0);
            tile.setLayoutParams(params);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            tile.addView(thumb, new FrameLayout.LayoutParams(-1, -1));
            star.setTextColor(0xffffe08c);
            tile.addView(star);
            border.setColor(0);
            border.setStroke(Ui.dp(activity, 2), 0xffffffff);
        }
    }
}
