package com.animeshelf.app;

import android.content.Context;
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
import java.util.*;
import java.util.function.IntConsumer;

/**
 * Drop-in RecyclerView + GridLayoutManager adapter with DiffUtil, ViewHolder, and selection Payloads.
 * Ready for progressive migration of MediaGridView screens and Phase 3 Material 3 / pinch-to-zoom grids.
 */
public final class MediaRecyclerAdapter extends ListAdapter<MediaRecyclerAdapter.Entry, RecyclerView.ViewHolder> {
    public static final int TYPE_HEADER = 0;
    public static final int TYPE_MEDIA = 1;
    private static final Object PAYLOAD_SELECTION = new Object();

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
            return x.dateModified == y.dateModified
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
    private int cellSide = 320;
    private IntConsumer onMediaClick;
    private IntConsumer onMediaLongClick;

    public MediaRecyclerAdapter(Context context) {
        super(DIFF);
        this.loader = ThumbnailLoader.get(context);
        setHasStableIds(true);
    }

    public void setCellSide(int sidePx) {
        this.cellSide = Math.max(120, sidePx);
    }

    public void setDisplayOptions(boolean fitCenter, boolean showFilenames) {
        this.fitCenter = fitCenter;
        this.showFilenames = showFilenames;
    }

    public void setListeners(IntConsumer onClick, IntConsumer onLongClick) {
        this.onMediaClick = onClick;
        this.onMediaLongClick = onLongClick;
    }

    public void setSelectionState(boolean active, Set<Long> ids) {
        this.selectionMode = active;
        this.selected.clear();
        if (ids != null) this.selected.addAll(ids);
        notifyItemRangeChanged(0, getItemCount(), PAYLOAD_SELECTION);
    }

    public GridLayoutManager.SpanSizeLookup createSpanLookup(int columns) {
        return new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                return getItemViewType(position) == TYPE_HEADER ? Math.max(1, columns) : 1;
            }
        };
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
            return new HeaderHolder(new MediaGroupHeader(parent.getContext()));
        }
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_media, parent, false);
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
                ((MediaHolder) holder).bindSelection(selectionMode && selected.contains(e.media.id));
                return;
            }
        }
        onBindViewHolder(holder, position);
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        Entry e = getItem(position);
        if (holder instanceof HeaderHolder) {
            ((HeaderHolder) holder).header.bind(e.label, e.count, "");
            return;
        }
        MediaHolder mh = (MediaHolder) holder;
        Models.MediaItem item = e.media;
        ViewGroup.LayoutParams lp = mh.itemView.getLayoutParams();
        if (lp == null || lp.height != cellSide) {
            mh.itemView.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, cellSide));
        }
        mh.itemView.setTag(item.id);
        mh.itemView.setContentDescription(item.name);
        ThumbnailPress.reset(mh.image);
        mh.image.setScaleType(fitCenter ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
        if (!item.offline) {
            loader.load(item, mh.image, MediaAdapter.thumbBucket(cellSide));
        } else {
            mh.image.setTag(null);
            mh.image.setImageDrawable(new ColorDrawable(mh.itemView.getContext().getColor(R.color.media_offline)));
        }
        ThumbnailDecorations.bind(mh.itemView, item, cellSide, !showFilenames, true);
        if (showFilenames) {
            mh.filename.setText(item.name);
            mh.filename.setVisibility(View.VISIBLE);
        } else {
            mh.filename.setVisibility(View.GONE);
        }
        mh.bindSelection(selectionMode && selected.contains(item.id));
    }

    static final class HeaderHolder extends RecyclerView.ViewHolder {
        final MediaGroupHeader header;
        HeaderHolder(MediaGroupHeader view) {
            super(view);
            this.header = view;
        }
    }

    static final class MediaHolder extends RecyclerView.ViewHolder {
        final ImageView image;
        final View overlay;
        final TextView filename;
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
