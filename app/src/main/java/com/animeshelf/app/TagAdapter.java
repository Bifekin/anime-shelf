package com.animeshelf.app;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** RecyclerView adapter for tags with DiffUtil, partial payloads, and zero-alloc placeholder cache. */
public final class TagAdapter extends RecyclerView.Adapter<TagAdapter.Holder> {
    static final String PAYLOAD_COVER = "cover";
    static final String PAYLOAD_COUNT = "count";
    static final String PAYLOAD_SELECTION = "selection";

    private static final int[] EMPTY_COVERS = {0xFF344B64, 0xFF47446B, 0xFF38595B, 0xFF5F4D47};
    private static final int DIFF_UTIL_LIMIT = 512;

    private static final class Snapshot {
        final long id;
        final String name;
        final int count;
        final String coverUri;
        final String groupNames;
        final boolean selected;

        Snapshot(Models.Tag t, boolean selected) {
            this.id = t.id;
            this.name = t.name;
            this.count = t.count;
            this.coverUri = t.coverUri;
            this.groupNames = t.groupNames;
            this.selected = selected;
        }
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final FrameLayout container;
        final GradientDrawable[] placeholders = new GradientDrawable[EMPTY_COVERS.length];
        View card;

        Holder(FrameLayout container) {
            super(container);
            this.container = container;
        }

        GradientDrawable placeholderFor(int variant) {
            GradientDrawable cached = placeholders[variant];
            if (cached == null) {
                cached = new GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        new int[]{EMPTY_COVERS[variant], 0xFF20242B});
                placeholders[variant] = cached;
            }
            return cached;
        }
    }

    final Context context;
    final List<Models.Tag> items = new ArrayList<>();
    private final List<Snapshot> snapshots = new ArrayList<>();
    private final Map<Long, Integer> idToPosition = new HashMap<>();
    final Set<Long> selected = new LinkedHashSet<>();

    int mode;
    int columns = 2;
    private RecyclerView attachedRecycler;
    Consumer<Models.Tag> requestCover;
    Consumer<Models.Tag> onClick;
    Predicate<Models.Tag> onLongClick;
    java.util.function.IntPredicate onLongClickPosition;
    boolean selecting;

    public TagAdapter(Context context) {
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

    public void setItems(List<Models.Tag> rows) {
        List<Models.Tag> nextItems = rows == null ? new ArrayList<>() : new ArrayList<>(rows);
        List<Snapshot> nextSnapshots = new ArrayList<>(nextItems.size());
        for (int i = 0; i < nextItems.size(); i++) {
            Models.Tag tag = nextItems.get(i);
            nextSnapshots.add(new Snapshot(tag, selected.contains(tag.id)));
        }

        if (sameIdSequence(snapshots, nextSnapshots)) {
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
                return oldSnapshots.get(oldPos).id == nextSnapshots.get(newPos).id;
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

    private static boolean sameIdSequence(List<Snapshot> a, List<Snapshot> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0, n = a.size(); i < n; i++) {
            if (a.get(i).id != b.get(i).id) return false;
        }
        return true;
    }

    private static boolean contentsEqual(Snapshot o, Snapshot n) {
        return o.count == n.count
                && o.selected == n.selected
                && Objects.equals(o.name, n.name)
                && Objects.equals(o.coverUri, n.coverUri)
                && Objects.equals(o.groupNames, n.groupNames);
    }

    private static Object payloadFor(Snapshot o, Snapshot n) {
        if (!Objects.equals(o.name, n.name) || !Objects.equals(o.groupNames, n.groupNames)) return null;
        boolean countDiff = o.count != n.count;
        boolean coverDiff = !Objects.equals(o.coverUri, n.coverUri);
        boolean selDiff = o.selected != n.selected;
        if (selDiff && !countDiff && !coverDiff) return PAYLOAD_SELECTION;
        if (coverDiff && !countDiff && !selDiff) return PAYLOAD_COVER;
        if (countDiff && !coverDiff && !selDiff) return PAYLOAD_COUNT;
        return null;
    }

    private void rebuildIndex() {
        idToPosition.clear();
        for (int i = 0; i < items.size(); i++) {
            idToPosition.put(items.get(i).id, i);
        }
    }

    void notifyCoversLoaded(Collection<Long> tagIds) {
        if (tagIds == null || tagIds.isEmpty()) return;
        for (Long id : tagIds) {
            if (id == null) continue;
            Integer pos = idToPosition.get(id);
            if (pos == null || pos < 0 || pos >= items.size()) continue;
            Models.Tag tag = items.get(pos);
            snapshots.set(pos, new Snapshot(tag, selected.contains(tag.id)));
            notifyItemChanged(pos, PAYLOAD_COVER);
        }
    }

    void refreshSelection() {
        for (int i = 0; i < items.size(); i++) {
            Models.Tag tag = items.get(i);
            boolean sel = selected.contains(tag.id);
            if (snapshots.get(i).selected != sel) {
                snapshots.set(i, new Snapshot(tag, sel));
                notifyItemChanged(i, PAYLOAD_SELECTION);
            }
        }
    }

    void selection(View card) {
        CoverCards.Holder holder = (CoverCards.Holder) card.getTag();
        AlbumSelection.mark(card, selected.contains(holder.itemId));
    }

    public int getCount() {
        return items.size();
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    public Models.Tag getItem(int position) {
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
        Models.Tag tag = items.get(position);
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
        if (count) CoverCards.updateTagCount(context, holder.card, mode, tag);
        if (cover) CoverCards.showCover(context, holder.card, tag.coverUri);
        if (sel) AlbumSelection.mark(holder.card, selected.contains(tag.id));
    }

    private void bindFull(Holder holder, int position) {
        Models.Tag tag = items.get(position);
        if (tag.coverUri == null && requestCover != null) {
            requestCover.accept(tag);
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
        View card = CoverCards.collection(context, holder.card, parent, mode, tag.name, tag.count, "", tag.coverUri, columns);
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

        CoverCards.Holder cardHolder = (CoverCards.Holder) card.getTag();
        cardHolder.itemId = tag.id;
        if (mode == CategoryView.LIST) {
            String groups = tag.groupNames == null || tag.groupNames.isEmpty() ? "未分组" : tag.groupNames;
            cardHolder.extra.setText(groups);
            cardHolder.extra.setVisibility(View.VISIBLE);
            card.setContentDescription(tag.name + "，" + tag.count + "，" + groups);
        }
        int variant = Math.floorMod(tag.name.hashCode(), EMPTY_COVERS.length);
        cardHolder.image.setBackground(holder.placeholderFor(variant));
        AlbumSelection.mark(card, selected.contains(tag.id));

        holder.container.setOnClickListener(v -> {
            if (onClick != null) onClick.accept(tag);
        });
        holder.container.setOnLongClickListener(v -> {
            if (onLongClickPosition != null) {
                int pos = holder.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) return onLongClickPosition.test(pos);
            }
            return onLongClick != null && onLongClick.test(tag);
        });
    }
}
