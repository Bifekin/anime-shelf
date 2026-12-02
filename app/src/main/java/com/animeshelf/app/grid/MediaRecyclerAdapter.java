package com.animeshelf.app.grid;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.ColorDrawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.MediaAdapter;
import com.animeshelf.app.MediaGroupHeader;
import com.animeshelf.app.MediaSections;
import com.animeshelf.app.Models;
import com.animeshelf.app.R;
import com.animeshelf.app.ThumbnailDecorations;
import com.animeshelf.app.ThumbnailLoader;
import com.animeshelf.app.ThumbnailPress;
import com.animeshelf.app.Ui;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.IntConsumer;

/**
 * Commercial 120Hz RecyclerView + GridLayoutManager adapter with DiffUtil, ViewHolder recycling,
 * zero-flicker async fade-in, and targeted PAYLOAD_SELECTION / PAYLOAD_DISPLAY partial updates.
 */
public final class MediaRecyclerAdapter extends ListAdapter<MediaRecyclerAdapter.Entry, RecyclerView.ViewHolder> {
    public static final int TYPE_HEADER = 0;
    public static final int TYPE_MEDIA = 1;
    public static final Object PAYLOAD_SELECTION = new Object();
    public static final Object PAYLOAD_DISPLAY = new Object();

    public static final class Entry {
        public final boolean header;
        public final String key;
        public final String label;
        public final int count;
        public final Models.MediaItem media;
        public final int mediaIndex;

        public static Entry header(String key, String label, int count) {
            return new Entry(true, key, label, count, null, -1);
        }

        public static Entry media(Models.MediaItem item, int mediaIndex) {
            return new Entry(false, null, null, 0, item, mediaIndex);
        }

        private Entry(boolean header, String key, String label, int count, Models.MediaItem media, int mediaIndex) {
            this.header = header;
            this.key = key;
            this.label = label;
            this.count = count;
            this.media = media;
            this.mediaIndex = mediaIndex;
        }
    }

    private static final DiffUtil.ItemCallback<Entry> DIFF = new DiffUtil.ItemCallback<Entry>() {
        @Override
        public boolean areItemsTheSame(@NonNull Entry a, @NonNull Entry b) {
            if (a.header != b.header) return false;
            if (a.header) return Objects.equals(a.key, b.key);
            return a.media.id == b.media.id;
        }

        @Override
        public boolean areContentsTheSame(@NonNull Entry a, @NonNull Entry b) {
            if (a.header) return a.count == b.count && Objects.equals(a.label, b.label);
            Models.MediaItem x = a.media, y = b.media;
            return a.mediaIndex == b.mediaIndex
                    && x.dateModified == y.dateModified
                    && x.size == y.size
                    && x.rating == y.rating
                    && x.favorite == y.favorite
                    && x.hasTags == y.hasTags
                    && x.metadataPending == y.metadataPending
                    && x.offline == y.offline
                    && Objects.equals(x.name, y.name)
                    && Objects.equals(x.uri, y.uri);
        }
    };

    private final ThumbnailLoader loader;
    private final Set<Long> selected = new LinkedHashSet<>();
    private boolean selectionMode;
    private boolean fitCenter;
    private boolean showFilenames;
    private boolean showShortPaths;
    private int cellSide = 320;
    private IntConsumer onMediaClick;
    private IntConsumer onMediaLongClick;
    private BiConsumer<String, View> onGroupLongClick;

    public MediaRecyclerAdapter(Context context) {
        super(DIFF);
        this.loader = ThumbnailLoader.get(context);
        setHasStableIds(true);
    }

    public static List<Entry> buildEntries(
            List<Models.MediaItem> items,
            int columns,
            String grouping,
            String sort,
            int namePrefixChars,
            Map<String, Integer> totals,
            TimeZone tz) {
        if (items == null || items.isEmpty()) return Collections.emptyList();
        Map<String, Integer> counts = totals == null ? Collections.emptyMap() : totals;
        Map<String, Integer> groupNumbers = new HashMap<>();
        if (MediaSections.SIMILAR_GROUPS.equals(sort)) {
            int ordinal = 0;
            for (String key : counts.keySet()) groupNumbers.put(key, ++ordinal);
        }
        List<MediaSections.Row> rows = MediaSections.rows(items, Math.max(1, columns), grouping, sort, namePrefixChars, counts, tz == null ? TimeZone.getDefault() : tz);
        List<Entry> entries = new ArrayList<>(items.size() + Math.max(4, rows.size() / 3));
        for (MediaSections.Row row : rows) {
            if (row.header) {
                String heading = MediaSections.SIMILAR_GROUPS.equals(sort)
                        ? String.format(Locale.getDefault(), "%d", groupNumbers.getOrDefault(row.key, 1))
                        : row.label;
                entries.add(Entry.header(row.key, heading, row.count));
            } else {
                for (int i = row.start; i < row.end; i++) {
                    entries.add(Entry.media(items.get(i), i));
                }
            }
        }
        return entries;
    }

    public void setCellSide(int sidePx) {
        int clamped = Math.max(120, sidePx);
        if (this.cellSide != clamped) {
            this.cellSide = clamped;
            notifyItemRangeChanged(0, getItemCount(), PAYLOAD_DISPLAY);
        }
    }

    public int cellSide() {
        return cellSide;
    }

    public void setDisplayOptions(boolean fitCenter, boolean showFilenames) {
        setDisplayOptions(fitCenter, showFilenames, showShortPaths);
    }

    public void setDisplayOptions(boolean fitCenter, boolean showFilenames, boolean showShortPaths) {
        boolean changed = this.fitCenter != fitCenter
                || this.showFilenames != showFilenames
                || this.showShortPaths != showShortPaths;
        this.fitCenter = fitCenter;
        this.showFilenames = showFilenames;
        this.showShortPaths = showShortPaths;
        if (changed && getItemCount() > 0) {
            notifyItemRangeChanged(0, getItemCount(), PAYLOAD_DISPLAY);
        }
    }

    public void setListeners(IntConsumer onClick, IntConsumer onLongClick) {
        this.onMediaClick = onClick;
        this.onMediaLongClick = onLongClick;
    }

    public void setOnGroupLongClickListener(BiConsumer<String, View> listener) {
        this.onGroupLongClick = listener;
        int count = getItemCount();
        for (int i = 0; i < count; i++) {
            if (getItem(i).header) notifyItemChanged(i);
        }
    }

    public void setSelectionState(boolean active, Set<Long> ids) {
        boolean modeChanged = this.selectionMode != active;
        Set<Long> next = ids == null ? Collections.emptySet() : ids;
        if (!modeChanged) {
            Set<Long> diff = new HashSet<>();
            for (Long id : selected) if (!next.contains(id)) diff.add(id);
            for (Long id : next) if (!selected.contains(id)) diff.add(id);
            if (diff.isEmpty()) return;
            selected.clear();
            selected.addAll(next);
            if (diff.size() <= 32) {
                int count = getItemCount();
                int remaining = diff.size();
                for (int i = 0; i < count && remaining > 0; i++) {
                    Entry e = getItem(i);
                    if (!e.header && diff.contains(e.media.id)) {
                        notifyItemChanged(i, PAYLOAD_SELECTION);
                        remaining--;
                    }
                }
                return;
            }
        } else {
            this.selectionMode = active;
            selected.clear();
            selected.addAll(next);
        }
        int count = getItemCount();
        if (count > 0) notifyItemRangeChanged(0, count, PAYLOAD_SELECTION);
    }

    public GridLayoutManager.SpanSizeLookup createSpanLookup(int columns) {
        final int span = Math.max(1, columns);
        GridLayoutManager.SpanSizeLookup lookup = new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                return position >= 0 && position < getItemCount() && getItem(position).header ? span : 1;
            }
        };
        lookup.setSpanIndexCacheEnabled(true);
        return lookup;
    }

    @Override
    public int getItemViewType(int position) {
        return getItem(position).header ? TYPE_HEADER : TYPE_MEDIA;
    }

    @Override
    public long getItemId(int position) {
        Entry e = getItem(position);
        return e.header ? (Long.MIN_VALUE ^ (e.key == null ? position : e.key.hashCode())) : e.media.id;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        if (viewType == TYPE_HEADER) {
            MediaGroupHeader header = new MediaGroupHeader(parent.getContext());
            header.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(parent.getContext(), 36)));
            return new HeaderHolder(header);
        }
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_media, parent, false);
        MediaAdapter.upgradeFadeImage(v);
        ThumbnailDecorations.initialize(v);
        MediaHolder holder = new MediaHolder(v);
        ThumbnailPress.attach(v, holder.image);
        v.setOnClickListener(view -> {
            int pos = holder.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION && onMediaClick != null) {
                Entry e = getItem(pos);
                if (!e.header) onMediaClick.accept(e.mediaIndex);
            }
        });
        v.setOnLongClickListener(view -> {
            int pos = holder.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION && onMediaLongClick != null) {
                Entry e = getItem(pos);
                if (!e.header) {
                    onMediaLongClick.accept(e.mediaIndex);
                    return true;
                }
            }
            return false;
        });
        return holder;
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position, @NonNull List<Object> payloads) {
        if (!payloads.isEmpty() && holder instanceof MediaHolder) {
            Entry e = getItem(position);
            if (!e.header) {
                MediaHolder mh = (MediaHolder) holder;
                boolean selectionOnly = true;
                boolean displayChanged = false;
                for (Object payload : payloads) {
                    if (payload == PAYLOAD_DISPLAY) {
                        displayChanged = true;
                        selectionOnly = false;
                    } else if (payload != PAYLOAD_SELECTION) {
                        selectionOnly = false;
                    }
                }
                if (selectionOnly) {
                    mh.bindSelection(selectionMode && selected.contains(e.media.id));
                    return;
                }
                if (displayChanged) {
                    bindDisplayChrome(mh, e.media);
                    mh.bindSelection(selectionMode && selected.contains(e.media.id));
                    return;
                }
            }
        }
        onBindViewHolder(holder, position);
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        Entry e = getItem(position);
        if (holder instanceof HeaderHolder) {
            HeaderHolder hh = (HeaderHolder) holder;
            boolean canHold = onGroupLongClick != null;
            hh.header.bind(e.label, e.count, canHold ? "，长按打开组操作" : "");
            hh.header.setLongClickable(canHold);
            hh.header.setOnLongClickListener(canHold ? v -> {
                onGroupLongClick.accept(e.key, v);
                return true;
            } : null);
            return;
        }
        MediaHolder mh = (MediaHolder) holder;
        Models.MediaItem item = e.media;
        mh.itemView.setTag(item.id);
        mh.itemView.setTag(R.id.mediaFilename, e.mediaIndex);
        mh.itemView.setContentDescription(item.name);
        ThumbnailPress.reset(mh.image);
        mh.image.animate().cancel();
        mh.image.setAlpha(1f);
        bindDisplayChrome(mh, item);
        if (item.offline) {
            if (mh.image instanceof MediaAdapter.FadeImageView) {
                ((MediaAdapter.FadeImageView) mh.image).prepareForBind(false);
            }
            mh.image.setTag(null);
            mh.image.setImageDrawable(new ColorDrawable(mh.itemView.getContext().getColor(R.color.media_offline)));
        } else {
            int bucket = MediaAdapter.thumbBucket(cellSide);
            Bitmap cached = item.uri != null ? loader.peek(item, bucket) : null;
            boolean memoryHit = cached != null && !cached.isRecycled();
            if (mh.image instanceof MediaAdapter.FadeImageView) {
                ((MediaAdapter.FadeImageView) mh.image).prepareForBind(item.uri != null && !memoryHit);
            }
            loader.load(item, mh.image, bucket);
        }
        mh.bindSelection(selectionMode && selected.contains(item.id));
    }

    private void bindDisplayChrome(MediaHolder mh, Models.MediaItem item) {
        ViewGroup.LayoutParams lp = mh.itemView.getLayoutParams();
        if (lp == null || lp.height != cellSide) {
            mh.itemView.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, cellSide));
        }
        ImageView.ScaleType targetScale = fitCenter ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP;
        if (mh.image.getScaleType() != targetScale) mh.image.setScaleType(targetScale);
        ThumbnailDecorations.bind(mh.itemView, item, cellSide, !showFilenames && !showShortPaths, true);
        if (showFilenames || showShortPaths) {
            String caption = item.name;
            if (showShortPaths) {
                caption = MediaAdapter.shortPath(item);
                int slash = caption.lastIndexOf('/');
                if (showFilenames && slash >= 0) caption = caption.substring(0, slash + 1) + "\n" + item.name;
            }
            mh.filename.setText(caption);
            mh.filename.setVisibility(View.VISIBLE);
        } else {
            mh.filename.setText(item.name);
            if (mh.filename.getVisibility() != View.GONE) mh.filename.setVisibility(View.GONE);
        }
    }

    public static final class HeaderHolder extends RecyclerView.ViewHolder {
        public final MediaGroupHeader header;
        HeaderHolder(MediaGroupHeader view) {
            super(view);
            this.header = view;
        }
    }

    public static final class MediaHolder extends RecyclerView.ViewHolder {
        public final ImageView image;
        public final View overlay;
        public final TextView filename;
        MediaHolder(View v) {
            super(v);
            image = v.findViewById(R.id.image);
            overlay = v.findViewById(R.id.selectionOverlay);
            filename = v.findViewById(R.id.mediaFilename);
        }
        void bindSelection(boolean selected) {
            overlay.setVisibility(selected ? View.VISIBLE : View.GONE);
            itemView.setSelected(selected);
            itemView.setActivated(selected);
        }
    }
}
