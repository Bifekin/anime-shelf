package com.animeshelf.app;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** RecyclerView adapter for folders with DiffUtil, partial payloads, and stable IDs. */
public class FolderAdapter extends RecyclerView.Adapter<FolderAdapter.Holder> {
    static final String PAYLOAD_COVER = "cover";
    static final String PAYLOAD_COUNT = "count";
    static final String PAYLOAD_SELECTION = "selection";

    private static final int DIFF_UTIL_LIMIT = 512;

    private static final class Snapshot {
        final String path;
        final String name;
        final int count;
        final String coverUri;
        final boolean selected;

        Snapshot(Models.FolderNode f, boolean nested, boolean selected) {
            this.path = f.path;
            this.name = f.name;
            this.count = nested ? f.totalCount : f.directCount;
            this.coverUri = f.coverUri;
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
    final List<Models.FolderNode> items = new ArrayList<>();
    private final List<Snapshot> snapshots = new ArrayList<>();
    private final Map<String, Integer> pathToPosition = new HashMap<>();
    private final Map<String, Long> stableIds = new HashMap<>();
    private long nextStableId = 1L;

    FolderSelection selection;
    int mode;
    boolean nested = true;
    int columns = 2;
    private RecyclerView attachedRecycler;
    Consumer<Models.FolderNode> requestCover;
    Consumer<Models.FolderNode> onClick;
    Predicate<Models.FolderNode> onLongClick;
    java.util.function.IntPredicate onLongClickPosition;

    public FolderAdapter(Context context) {
        this.context = context;
        setHasStableIds(true);
    }

    public void presentation(int value, boolean tree) {
        presentation(value, tree, value == CategoryView.GRID ? columns : 1);
    }

    void presentation(int value, boolean tree, int spanCount) {
        int safeSpan = Math.max(1, spanCount);
        boolean changed = mode != value || nested != tree || columns != safeSpan;
        mode = value;
        nested = tree;
        columns = safeSpan;
        if (changed && !items.isEmpty()) {
            notifyDataSetChanged();
        }
    }

    public void setItems(List<Models.FolderNode> list) {
        List<Models.FolderNode> nextItems = list == null ? new ArrayList<>() : new ArrayList<>(list);
        List<Snapshot> nextSnapshots = new ArrayList<>(nextItems.size());
        for (int i = 0; i < nextItems.size(); i++) {
            Models.FolderNode f = nextItems.get(i);
            nextSnapshots.add(new Snapshot(f, nested, isSelected(f.path)));
        }

        if (samePathSequence(snapshots, nextSnapshots)) {
            List<Snapshot> oldSnapshots = new ArrayList<>(snapshots);
            items.clear();
            items.addAll(nextItems);
            snapshots.clear();
            snapshots.addAll(nextSnapshots);
            for (int i = 0; i < nextSnapshots.size(); i++) {
                Snapshot o = oldSnapshots.get(i);
                Snapshot n = nextSnapshots.get(i);
                if (contentsEqual(o, n)) continue;
                Object payload = payloadFor(o, n);
                if (payload != null) notifyItemChanged(i, payload);
                else notifyItemChanged(i);
            }
            return;
        }

        if (snapshots.isEmpty() || nextSnapshots.isEmpty()
                || snapshots.size() > DIFF_UTIL_LIMIT || nextSnapshots.size() > DIFF_UTIL_LIMIT) {
            items.clear();
            items.addAll(nextItems);
            snapshots.clear();
            snapshots.addAll(nextSnapshots);
            rebuildIndex();
            notifyDataSetChanged();
            return;
        }

        List<Snapshot> oldSnapshots = new ArrayList<>(snapshots);
        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override public int getOldListSize() { return oldSnapshots.size(); }
            @Override public int getNewListSize() { return nextSnapshots.size(); }
            @Override public boolean areItemsTheSame(int oldPos, int newPos) {
                return Objects.equals(oldSnapshots.get(oldPos).path, nextSnapshots.get(newPos).path);
            }
            @Override public boolean areContentsTheSame(int oldPos, int newPos) {
                return contentsEqual(oldSnapshots.get(oldPos), nextSnapshots.get(newPos));
            }
            @Override public Object getChangePayload(int oldPos, int newPos) {
                return payloadFor(oldSnapshots.get(oldPos), nextSnapshots.get(newPos));
            }
        }, false);

        items.clear();
        items.addAll(nextItems);
        snapshots.clear();
        snapshots.addAll(nextSnapshots);
        rebuildIndex();
        diff.dispatchUpdatesTo(this);
    }

    private boolean isSelected(String path) {
        return selection != null && selection.selected.contains(path);
    }

    private static boolean samePathSequence(List<Snapshot> a, List<Snapshot> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0, n = a.size(); i < n; i++) {
            if (!Objects.equals(a.get(i).path, b.get(i).path)) return false;
        }
        return true;
    }

    private static boolean contentsEqual(Snapshot o, Snapshot n) {
        return o.count == n.count
                && o.selected == n.selected
                && Objects.equals(o.name, n.name)
                && Objects.equals(o.coverUri, n.coverUri);
    }

    private static Object payloadFor(Snapshot o, Snapshot n) {
        if (!Objects.equals(o.name, n.name)) return null;
        boolean countDiff = o.count != n.count;
        boolean coverDiff = !Objects.equals(o.coverUri, n.coverUri);
        boolean selDiff = o.selected != n.selected;
        if (selDiff && !countDiff && !coverDiff) return PAYLOAD_SELECTION;
        if (coverDiff && !countDiff && !selDiff) return PAYLOAD_COVER;
        if (countDiff && !coverDiff && !selDiff) return PAYLOAD_COUNT;
        return null;
    }

    private void rebuildIndex() {
        pathToPosition.clear();
        for (int i = 0; i < items.size(); i++) {
            pathToPosition.put(items.get(i).path, i);
        }
    }

    void notifyCoversLoaded(Collection<String> paths) {
        if (paths == null || paths.isEmpty()) return;
        for (String path : paths) {
            if (path == null) continue;
            Integer pos = pathToPosition.get(path);
            if (pos == null || pos < 0 || pos >= items.size()) continue;
            Models.FolderNode folder = items.get(pos);
            Snapshot prev = snapshots.get(pos);
            if (Objects.equals(prev.coverUri, folder.coverUri)) continue;
            snapshots.set(pos, new Snapshot(folder, nested, isSelected(folder.path)));
            notifyItemChanged(pos, PAYLOAD_COVER);
        }
    }

    void refreshSelection() {
        for (int i = 0; i < items.size(); i++) {
            Models.FolderNode folder = items.get(i);
            boolean sel = isSelected(folder.path);
            if (snapshots.get(i).selected != sel) {
                snapshots.set(i, new Snapshot(folder, nested, sel));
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

    public Models.FolderNode getItem(int position) {
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        String path = items.get(position).path;
        Long id = stableIds.get(path);
        if (id == null) {
            id = nextStableId++;
            stableIds.put(path, id);
        }
        return id;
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
        Models.FolderNode folder = items.get(position);
        boolean cover = false, count = false, sel = false;
        for (int i = 0; i < payloads.size(); i++) {
            Object p = payloads.get(i);
            if (PAYLOAD_COVER.equals(p)) cover = true;
            else if (PAYLOAD_COUNT.equals(p)) count = true;
            else if (PAYLOAD_SELECTION.equals(p)) sel = true;
            else {
                bindFull(holder, position);
                return;
            }
        }
        if (count) CoverCards.updateFolderCount(holder.card, mode, folder, nested);
        if (cover) CoverCards.updateCover(context, holder.card, folder.coverUri);
        if (sel) AlbumSelection.mark(holder.card, isSelected(folder.path));
    }

    private void bindFull(Holder holder, int position) {
        Models.FolderNode f = items.get(position);
        if (f.coverUri == null && requestCover != null) {
            requestCover.accept(f);
        }
        ViewGroup parent = attachedRecycler != null
                ? attachedRecycler
                : (holder.container.getParent() instanceof ViewGroup ? (ViewGroup) holder.container.getParent() : null);
        int height = CoverCards.cardHeight(context, parent, mode, columns);
        ViewGroup.LayoutParams clp = holder.container.getLayoutParams();
        if (clp == null || clp.height != height) {
            holder.container.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, height));
        }
        int count = nested ? f.totalCount : f.directCount;
        View card = CoverCards.collection(context, holder.card, parent, mode, f.name, count,
                mode == CategoryView.LIST ? f.path : "", f.coverUri, columns);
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

        if (card.getTag() instanceof CoverCards.Holder) {
            CoverCards.Holder info = (CoverCards.Holder) card.getTag();
            info.itemKey = f.path;
            if (mode == CategoryView.LIST) info.detail.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        }
        AlbumSelection.mark(card, isSelected(f.path));

        holder.container.setOnClickListener(v -> {
            if (onClick != null) onClick.accept(f);
        });
        holder.container.setOnLongClickListener(v -> {
            if (onLongClickPosition != null) {
                int pos = holder.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) return onLongClickPosition.test(pos);
            }
            return onLongClick != null && onLongClick.test(f);
        });
    }
}
