package com.animeshelf.app.grid;

import android.content.Context;
import android.database.DataSetObserver;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.SimpleItemAnimator;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.MediaAdapter;
import com.animeshelf.app.ThumbnailLoader;
import com.animeshelf.app.Ui;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.function.BiConsumer;
import java.util.function.IntConsumer;

/**
 * Commercial 120Hz RecyclerView grid engine with GridLayoutManager, DiffUtil incremental updates,
 * direction-aware thumbnail prefetching, pinch-to-zoom (2-6 columns) with anchor preservation,
 * and drag-to-select range selection.
 */
public final class MediaRecyclerView extends RecyclerView {
    private static final int MIN_PINCH_COLUMNS = 2;
    private static final int MAX_PINCH_COLUMNS = 6;

    private final MediaRecyclerAdapter recyclerAdapter;
    private final GridLayoutManager layoutManager;
    private final ThumbnailLoader loader;
    private final int gapPx;
    private final ScaleGestureDetector pinchDetector;

    private MediaAdapter media;
    private long dataVersion = -1;
    private int columns = 3;
    private int namePrefixChars = 1;
    private String grouping = "day";
    private String sort = "date";
    private Map<String, Integer> totals = Collections.emptyMap();
    private IntConsumer onMediaClick;
    private IntConsumer onMediaLongClick;
    private Runnable onSelectionChanged;
    private float pinchAccumulator = 1f;
    private boolean pinching;
    private int lastPrefetchStart = -1;
    private int lastPrefetchEnd = -1;

    private boolean dragSelecting;
    private boolean dragSelectValue = true;
    private int dragStartMedia = -1;
    private int dragLastMedia = -1;
    private final Set<Long> dragSnapshot = new HashSet<>();

    private final DataSetObserver mediaObserver = new DataSetObserver() {
        @Override
        public void onChanged() {
            syncFromMediaAdapter();
        }
    };

    public MediaRecyclerView(Context context) {
        this(context, null);
    }

    public MediaRecyclerView(Context context, AttributeSet attrs) {
        super(context, attrs);
        this.loader = ThumbnailLoader.get(context);
        this.gapPx = Ui.dp(context, 2);
        this.columns = Math.max(1, Math.min(MAX_PINCH_COLUMNS,
                context.getSharedPreferences("display", 0).getInt("columns", 3)));
        this.recyclerAdapter = new MediaRecyclerAdapter(context);
        this.layoutManager = new GridLayoutManager(context, columns);
        this.layoutManager.setSpanSizeLookup(recyclerAdapter.createSpanLookup(columns));

        setLayoutManager(layoutManager);
        setAdapter(recyclerAdapter);
        setHasFixedSize(true);
        setClipToPadding(false);
        setItemViewCacheSize(24);

        RecycledViewPool pool = getRecycledViewPool();
        pool.setMaxRecycledViews(MediaRecyclerAdapter.TYPE_MEDIA, 40);
        pool.setMaxRecycledViews(MediaRecyclerAdapter.TYPE_HEADER, 10);

        ItemAnimator animator = getItemAnimator();
        if (animator instanceof SimpleItemAnimator) {
            ((SimpleItemAnimator) animator).setSupportsChangeAnimations(false);
        }

        addItemDecoration(new GridSpacingDecoration());
        addOnScrollListener(new PrefetchScrollListener());

        recyclerAdapter.setCellSide(computeCellSide());
        recyclerAdapter.setListeners(this::dispatchClick, this::dispatchLongClick);

        pinchDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(@NonNull ScaleGestureDetector detector) {
                pinchAccumulator = 1f;
                pinching = true;
                return true;
            }

            @Override
            public boolean onScale(@NonNull ScaleGestureDetector detector) {
                pinchAccumulator *= detector.getScaleFactor();
                if (pinchAccumulator > 1.24f && columns > MIN_PINCH_COLUMNS) {
                    pinchAccumulator = 1f;
                    stepPinchColumns(columns - 1);
                } else if (pinchAccumulator < 0.80f && columns < MAX_PINCH_COLUMNS) {
                    pinchAccumulator = 1f;
                    stepPinchColumns(columns + 1);
                }
                return true;
            }

            @Override
            public void onScaleEnd(@NonNull ScaleGestureDetector detector) {
                pinching = false;
                pinchAccumulator = 1f;
            }
        });
    }

    public MediaRecyclerAdapter recyclerAdapter() {
        return recyclerAdapter;
    }

    public GridLayoutManager gridLayoutManager() {
        return layoutManager;
    }

    public int mediaColumns() {
        return columns;
    }

    public void setMediaColumns(int value) {
        int clamped = Math.max(1, Math.min(MAX_PINCH_COLUMNS, value));
        if (clamped == columns) return;
        long[] anchor = scrollAnchor();
        columns = clamped;
        layoutManager.setSpanCount(columns);
        layoutManager.setSpanSizeLookup(recyclerAdapter.createSpanLookup(columns));
        recyclerAdapter.setCellSide(computeCellSide());
        rebuild();
        restoreAnchor(anchor);
    }

    public void stepPinchColumns(int next) {
        int clamped = Math.max(MIN_PINCH_COLUMNS, Math.min(MAX_PINCH_COLUMNS, next));
        if (clamped == columns) return;
        getContext().getSharedPreferences("display", 0).edit().putInt("columns", clamped).apply();
        triggerColumnHaptic();
        if (media != null) media.refreshDisplayPrefs();
        setMediaColumns(clamped);
    }

    private void triggerColumnHaptic() {
        try {
            if (!performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)) {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            }
        } catch (RuntimeException ignored) {
        }
    }

    public void setMediaAdapter(MediaAdapter value) {
        if (media != null) media.unregisterDataSetObserver(mediaObserver);
        media = value;
        dataVersion = -1;
        if (media != null) {
            media.registerDataSetObserver(mediaObserver);
            syncFromMediaAdapter();
        } else {
            recyclerAdapter.submitList(Collections.emptyList());
        }
    }

    public MediaAdapter mediaAdapter() {
        return media;
    }

    public void configure(LibraryQuery query) {
        if (query == null) return;
        namePrefixChars = query.namePrefixChars;
        grouping = query.grouping;
        sort = query.sort;
        totals = Collections.emptyMap();
        rebuild();
    }

    public void setSectionCounts(Map<String, Integer> value) {
        totals = value == null ? Collections.emptyMap() : value;
        rebuild();
    }

    public void setOnMediaClickListener(IntConsumer listener) {
        onMediaClick = listener;
    }

    public void setOnMediaLongClickListener(IntConsumer listener) {
        onMediaLongClick = listener;
    }

    public void setOnSelectionChangedListener(Runnable listener) {
        onSelectionChanged = listener;
    }

    public void setOnGroupLongClickListener(BiConsumer<String, View> action) {
        recyclerAdapter.setOnGroupLongClickListener(action);
    }

    public void refreshPresentation() {
        long[] anchor = scrollAnchor();
        int nextCols = getContext().getSharedPreferences("display", 0).getInt("columns", 3);
        if (media != null) {
            media.refreshDisplayPrefs();
            recyclerAdapter.setDisplayOptions(media.isFitCenter(), media.isShowFilenames(), media.isShowShortPaths());
        }
        setMediaColumns(nextCols);
        restoreAnchor(anchor);
    }

    private void syncFromMediaAdapter() {
        if (media == null) return;
        recyclerAdapter.setDisplayOptions(media.isFitCenter(), media.isShowFilenames(), media.isShowShortPaths());
        if (dataVersion != media.dataVersion) {
            dataVersion = media.dataVersion;
            rebuild();
        }
        recyclerAdapter.setSelectionState(media.isSelectionMode(), media.getSelected());
    }

    void rebuild() {
        lastPrefetchStart = -1;
        lastPrefetchEnd = -1;
        if (media == null) return;
        List<MediaRecyclerAdapter.Entry> entries = MediaRecyclerAdapter.buildEntries(
                media.getItems(), columns, grouping, sort, namePrefixChars, totals, TimeZone.getDefault());
        recyclerAdapter.submitList(entries);
    }

    private void dispatchClick(int mediaIndex) {
        if (onMediaClick != null) onMediaClick.accept(mediaIndex);
    }

    private void dispatchLongClick(int mediaIndex) {
        if (media != null && mediaIndex >= 0 && mediaIndex < media.getCount()) {
            beginDragSelect(mediaIndex);
        }
        if (onMediaLongClick != null) onMediaLongClick.accept(mediaIndex);
    }

    private void beginDragSelect(int mediaIndex) {
        if (media == null || mediaIndex < 0 || mediaIndex >= media.getCount()) return;
        long id = media.getItem(mediaIndex).id;
        dragSnapshot.clear();
        dragSnapshot.addAll(media.getSelected());
        dragSelectValue = !media.isSelected(id);
        dragStartMedia = mediaIndex;
        dragLastMedia = mediaIndex;
        dragSelecting = true;
        if (dragSelectValue) media.getSelected().add(id);
        else media.getSelected().remove(id);
        media.setSelectionMode(!media.getSelected().isEmpty());
        if (onSelectionChanged != null) onSelectionChanged.run();
    }

    private void updateDragSelect(int targetMedia) {
        if (!dragSelecting || media == null || targetMedia < 0 || targetMedia == dragLastMedia) return;
        dragLastMedia = targetMedia;
        int low = Math.min(dragStartMedia, targetMedia);
        int high = Math.max(dragStartMedia, targetMedia);
        Set<Long> sel = media.getSelected();
        sel.clear();
        sel.addAll(dragSnapshot);
        int count = media.getCount();
        for (int i = Math.max(0, low); i <= Math.min(count - 1, high); i++) {
            long id = media.getItem(i).id;
            if (dragSelectValue) sel.add(id);
            else sel.remove(id);
        }
        media.setSelectionMode(!sel.isEmpty());
        if (onSelectionChanged != null) onSelectionChanged.run();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != oldw) {
            recyclerAdapter.setCellSide(computeCellSide());
        }
    }

    int computeCellSide() {
        int width = (getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels)
                - getPaddingLeft() - getPaddingRight();
        return Math.max(Ui.dp(getContext(), 40), (width - gapPx * Math.max(0, columns - 1)) / Math.max(1, columns));
    }

    public int firstMediaPosition() {
        int first = layoutManager.findFirstVisibleItemPosition();
        int count = recyclerAdapter.getItemCount();
        if (first < 0 || count == 0) return 0;
        for (int i = first; i < count; i++) {
            MediaRecyclerAdapter.Entry e = recyclerAdapter.getCurrentList().get(i);
            if (!e.header) return e.mediaIndex;
        }
        return 0;
    }

    public int lastMediaPosition() {
        int last = layoutManager.findLastVisibleItemPosition();
        List<MediaRecyclerAdapter.Entry> list = recyclerAdapter.getCurrentList();
        if (last < 0 || list.isEmpty()) return -1;
        for (int i = Math.min(last, list.size() - 1); i >= 0; i--) {
            MediaRecyclerAdapter.Entry e = list.get(i);
            if (!e.header) return e.mediaIndex;
        }
        return -1;
    }

    public int mediaPositionAt(float x, float y) {
        View child = findChildViewUnder(x, y);
        if (child == null) return -1;
        int pos = getChildAdapterPosition(child);
        List<MediaRecyclerAdapter.Entry> list = recyclerAdapter.getCurrentList();
        if (pos < 0 || pos >= list.size()) return -1;
        MediaRecyclerAdapter.Entry entry = list.get(pos);
        return entry.header ? -1 : entry.mediaIndex;
    }

    public long[] scrollAnchor() {
        int first = layoutManager.findFirstVisibleItemPosition();
        List<MediaRecyclerAdapter.Entry> list = recyclerAdapter.getCurrentList();
        if (first < 0 || first >= list.size()) return null;
        for (int i = first; i < list.size(); i++) {
            MediaRecyclerAdapter.Entry e = list.get(i);
            if (!e.header) {
                View child = layoutManager.findViewByPosition(i);
                int topOffset = child != null ? child.getTop() - getPaddingTop() : 0;
                return new long[]{e.media.id, topOffset};
            }
        }
        return null;
    }

    public void restoreAnchor(long[] anchor) {
        if (anchor == null || anchor.length < 2) return;
        List<MediaRecyclerAdapter.Entry> list = recyclerAdapter.getCurrentList();
        for (int i = 0; i < list.size(); i++) {
            MediaRecyclerAdapter.Entry e = list.get(i);
            if (!e.header && e.media.id == anchor[0]) {
                layoutManager.scrollToPositionWithOffset(i, (int) anchor[1]);
                return;
            }
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (dragSelecting) {
            if (action == MotionEvent.ACTION_MOVE) {
                int target = mediaPositionAt(event.getX(), event.getY());
                if (target >= 0) updateDragSelect(target);
                int edge = Ui.dp(getContext(), 48);
                if (event.getY() < edge) scrollBy(0, -Ui.dp(getContext(), 12));
                else if (event.getY() > getHeight() - edge) scrollBy(0, Ui.dp(getContext(), 12));
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                dragSelecting = false;
                dragSnapshot.clear();
                return true;
            }
        }
        if (event.getPointerCount() >= 2) {
            pinchDetector.onTouchEvent(event);
            if (pinching) {
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                return true;
            }
        }
        if (pinching && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
            pinching = false;
            return true;
        }
        return super.dispatchTouchEvent(event);
    }

    private final class PrefetchScrollListener extends OnScrollListener {
        @Override
        public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
            if (dy == 0 || media == null || media.getCount() == 0) return;
            int lookahead = Math.max(1, columns) * 2;
            int start;
            int end;
            if (dy > 0) {
                int last = lastMediaPosition();
                start = last >= 0 ? last + 1 : 0;
                end = Math.min(media.getCount(), start + lookahead);
            } else {
                end = Math.max(0, firstMediaPosition());
                start = Math.max(0, end - lookahead);
            }
            if (start < end && (start != lastPrefetchStart || end != lastPrefetchEnd)) {
                lastPrefetchStart = start;
                lastPrefetchEnd = end;
                loader.prefetchRange(media.getItems(), start, end, MediaAdapter.thumbBucket(computeCellSide()));
            }
        }
    }

    private final class GridSpacingDecoration extends ItemDecoration {
        @Override
        public void getItemOffsets(@NonNull Rect outRect, @NonNull View view,
                                   @NonNull RecyclerView parent, @NonNull State state) {
            int pos = parent.getChildAdapterPosition(view);
            if (pos == NO_POSITION || pos >= recyclerAdapter.getItemCount()) return;
            if (recyclerAdapter.getItemViewType(pos) == MediaRecyclerAdapter.TYPE_HEADER) {
                outRect.set(0, 0, 0, gapPx);
                return;
            }
            ViewGroup.LayoutParams rawLp = view.getLayoutParams();
            int spanIndex = rawLp instanceof GridLayoutManager.LayoutParams
                    ? ((GridLayoutManager.LayoutParams) rawLp).getSpanIndex() : 0;
            int left = spanIndex * gapPx / Math.max(1, columns);
            int right = gapPx - (spanIndex + 1) * gapPx / Math.max(1, columns);
            outRect.set(left, 0, right, gapPx);
        }
    }
}
