package com.animeshelf.app;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/** RecyclerView adapter for albums with DiffUtil and partial-payload updates. */
public class AlbumAdapter extends RecyclerView.Adapter<AlbumAdapter.Holder> {

    static final String PAYLOAD_STATS = "stats";
    static final String PAYLOAD_COVER = "cover";
    static final String PAYLOAD_SELECTION = "selection";

    private static final class Snapshot {
        final long id;
        final String name;
        final boolean smart;
        final int count;
        final String status;
        final int childCount;
        final int depth;
        final String coverUri;
        final boolean selected;

        Snapshot(Models.Album a, boolean selected) {
            this.id = a.id;
            this.name = a.name;
            this.smart = a.smart;
            this.count = a.count;
            this.status = a.statsStale ? "…" : a.statsProblem;
            this.childCount = a.childCount;
            this.depth = a.depth;
            this.coverUri = a.coverUri;
            this.selected = selected;
        }
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final FrameLayout container;
        View card;

        Holder(FrameLayout container) {
            super(container);
            this.container = container;
        }
    }

    private final Context context;
    private final List<Models.Album> items = new ArrayList<>();
    private final List<Snapshot> snapshots = new ArrayList<>();
    private final Map<Long, Integer> idToPosition = new HashMap<>();

    int mode;
    int columns = 3;
    private RecyclerView attachedRecycler;
    AlbumSelection selection;
    Consumer<Models.Album> requestCover;
    Consumer<Models.Album> requestStats;
    Consumer<Models.Album> onClick;
    Consumer<Models.Album> onLongClick;
    java.util.function.IntPredicate onLongClickPosition;

    public AlbumAdapter(Context context, AppDatabase db) {
        this.context = context;
        setHasStableIds(true);
    }

    public void presentation(int value) {
        presentation(value, value == CategoryView.GRID ? columns : 1);
    }

    void presentation(int value, int spanCount) {
        boolean changed = mode != value || columns != spanCount;
        mode = value;
        columns = Math.max(1, spanCount);
        if (changed && !items.isEmpty()) {
            notifyDataSetChanged();
        }
    }

    public void setItems(List<Models.Album> list) {
        List<Models.Album> nextItems = list == null ? new ArrayList<>() : new ArrayList<>(list);
        List<Snapshot> nextSnapshots = new ArrayList<>(nextItems.size());
        for (int i = 0; i < nextItems.size(); i++) {
            Models.Album album = nextItems.get(i);
            nextSnapshots.add(new Snapshot(album, isSelected(album.id)));
        }
        List<Snapshot> oldSnapshots = new ArrayList<>(snapshots);
        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override public int getOldListSize() { return oldSnapshots.size(); }
            @Override public int getNewListSize() { return nextSnapshots.size(); }
            @Override public boolean areItemsTheSame(int oldPos, int newPos) {
                return oldSnapshots.get(oldPos).id == nextSnapshots.get(newPos).id;
            }
            @Override public boolean areContentsTheSame(int oldPos, int newPos) {
                Snapshot o = oldSnapshots.get(oldPos);
                Snapshot n = nextSnapshots.get(newPos);
                return o.smart == n.smart
                        && o.count == n.count && Objects.equals(o.status, n.status)
                        && o.childCount == n.childCount
                        && o.depth == n.depth
                        && o.selected == n.selected
                        && Objects.equals(o.name, n.name)
                        && Objects.equals(o.coverUri, n.coverUri);
            }
            @Override public Object getChangePayload(int oldPos, int newPos) {
                Snapshot o = oldSnapshots.get(oldPos);
                Snapshot n = nextSnapshots.get(newPos);
                if (o.smart != n.smart || o.depth != n.depth || !Objects.equals(o.name, n.name)) return null;
                boolean statsDiff = !Objects.equals(o.status, n.status) || o.count != n.count || o.childCount != n.childCount;
                boolean coverDiff = !Objects.equals(o.coverUri, n.coverUri);
                boolean selDiff = o.selected != n.selected;
                if (selDiff && !statsDiff && !coverDiff) return PAYLOAD_SELECTION;
                if (coverDiff && !statsDiff && !selDiff) return PAYLOAD_COVER;
                if (statsDiff && !coverDiff && !selDiff) return PAYLOAD_STATS;
                return null;
            }
        }, false);

        items.clear();
        items.addAll(nextItems);
        snapshots.clear();
        snapshots.addAll(nextSnapshots);
        rebuildIndex();
        diff.dispatchUpdatesTo(this);
    }

    private void rebuildIndex() {
        idToPosition.clear();
        for (int i = 0; i < items.size(); i++) {
            idToPosition.put(items.get(i).id, i);
        }
    }

    private boolean isSelected(long albumId) {
        return selection != null && selection.selected.contains(albumId);
    }

    void notifyAlbumUpdated(long albumId, boolean statsChanged, boolean coverChanged) {
        Integer pos = idToPosition.get(albumId);
        if (pos == null || pos < 0 || pos >= items.size()) return;
        Models.Album album = items.get(pos);
        snapshots.set(pos, new Snapshot(album, isSelected(album.id)));
        if (statsChanged && coverChanged) {
            notifyItemChanged(pos, PAYLOAD_STATS);
            notifyItemChanged(pos, PAYLOAD_COVER);
        } else if (statsChanged) {
            notifyItemChanged(pos, PAYLOAD_STATS);
        } else if (coverChanged) {
            notifyItemChanged(pos, PAYLOAD_COVER);
        }
    }

    void refreshSelection() {
        for (int i = 0; i < items.size(); i++) {
            Models.Album album = items.get(i);
            boolean sel = isSelected(album.id);
            if (snapshots.get(i).selected != sel) {
                snapshots.set(i, new Snapshot(album, sel));
                notifyItemChanged(i, PAYLOAD_SELECTION);
            }
        }
    }

    public int getCount() {
        return items.size();
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    public Models.Album getItem(int position) {
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        return items.get(position).id;
    }

    @Override
    public int getItemViewType(int position) {
        return mode;
    }

    @Override
    public void onAttachedToRecyclerView(@NonNull RecyclerView recyclerView) {
        super.onAttachedToRecyclerView(recyclerView);
        attachedRecycler = recyclerView;
    }

    @Override
    public void onDetachedFromRecyclerView(@NonNull RecyclerView recyclerView) {
        super.onDetachedFromRecyclerView(recyclerView);
        if (attachedRecycler == recyclerView) {
            attachedRecycler = null;
        }
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        FrameLayout container = new FrameLayout(context);
        container.setLayoutParams(new RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return new Holder(container);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        bindFull(holder, position);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position, @NonNull List<Object> payloads) {
        if (payloads.isEmpty() || holder.card == null) {
            bindFull(holder, position);
            return;
        }
        Models.Album album = items.get(position);
        boolean stats = false, cover = false, sel = false;
        for (int i = 0; i < payloads.size(); i++) {
            Object p = payloads.get(i);
            if (PAYLOAD_STATS.equals(p)) stats = true;
            else if (PAYLOAD_COVER.equals(p)) cover = true;
            else if (PAYLOAD_SELECTION.equals(p)) sel = true;
            else {
                bindFull(holder, position);
                return;
            }
        }
        if (stats) CoverCards.updateAlbumStats(context, holder.card, mode, album);
        if (cover) CoverCards.updateCover(context, holder.card, album.coverUri);
        if (sel) AlbumSelection.mark(holder.card, isSelected(album.id));
    }

    private void bindFull(Holder holder, int position) {
        Models.Album album = items.get(position);
        if (album.statsStale && requestStats != null) requestStats.accept(album);
        if (!album.statsStale && requestCover != null) requestCover.accept(album);
        ViewGroup parent = attachedRecycler != null
                ? attachedRecycler
                : (holder.container.getParent() instanceof ViewGroup ? (ViewGroup) holder.container.getParent() : null);
        int height = CoverCards.cardHeight(context, parent, mode, columns);
        ViewGroup.LayoutParams clp = holder.container.getLayoutParams();
        if (clp == null || clp.height != height) {
            holder.container.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, height));
        }
        View card = CoverCards.album(context, holder.card, parent, mode, album, columns);
        if (card != holder.card) {
            holder.container.removeAllViews();
            holder.container.addView(card, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            holder.card = card;
        } else {
            ViewGroup.LayoutParams lp = card.getLayoutParams();
            if (!(lp instanceof FrameLayout.LayoutParams)
                    || lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                    || lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                card.setLayoutParams(new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
        }
        AlbumSelection.mark(card, isSelected(album.id));
        holder.container.setOnClickListener(v -> {
            if (onClick != null) onClick.accept(album);
        });
        holder.container.setOnLongClickListener(v -> {
            if (onLongClickPosition != null) {
                int pos = holder.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) return onLongClickPosition.test(pos);
            }
            if (onLongClick != null) {
                onLongClick.accept(album);
                return true;
            }
            return false;
        });
    }
}
