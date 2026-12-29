package com.animeshelf.app.grid;

import android.content.Context;
import android.content.res.Configuration;
import android.database.DataSetObserver;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearSmoothScroller;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.SimpleItemAnimator;
import com.animeshelf.app.GalleryPalette;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.MediaAdapter;
import com.animeshelf.app.MediaPresentation;
import com.animeshelf.app.MediaSections;
import com.animeshelf.app.Models;
import com.animeshelf.app.R;
import com.animeshelf.app.ThumbnailLoader;
import com.animeshelf.app.PerformanceBudget;
import com.animeshelf.app.Ui;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.function.BiConsumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * Commercial 120Hz RecyclerView grid engine with GridLayoutManager, shared RecycledViewPool,
 * synchronous DiffUtil updates, full-width prefix & group header rows, direction-aware thumbnail
 * prefetching, pinch-to-zoom with anchor preservation, fast-scroll overlay host,
 * and drag-to-select range selection.
 */
public final class MediaRecyclerView extends RecyclerView {
    public static final String LAYOUT_MASONRY = "masonry";
    public static final String LAYOUT_INFO = "info";
    public static final String LAYOUT_GRID = "grid";
    public static final String LAYOUT_JUSTIFIED = "justified";
    public static final String LAYOUT_BORDERLESS = "borderless";
    public static final String LAYOUT_WATERFALL = "waterfall";
    private static final int LEGACY_MAX_COLUMNS = 6;

    /** Scales grid columns gracefully for foldables and tablets while keeping compact phones exact. */
    public static int adaptiveColumns(Context context, int preferredColumns) {
        int clamped = Math.max(1, Math.min(LEGACY_MAX_COLUMNS, preferredColumns));
        if (context == null || clamped == 1) return clamped;
        int widthDp = context.getResources().getConfiguration().screenWidthDp;
        if (widthDp >= 840) return Math.min(LEGACY_MAX_COLUMNS, Math.max(clamped + 2, 5));
        if (widthDp >= 600) return Math.min(LEGACY_MAX_COLUMNS, Math.max(clamped, 4));
        return clamped;
    }

    public static String normalizeLayoutMode(String mode) {
        if (LAYOUT_MASONRY.equals(mode)) return LAYOUT_MASONRY;
        if (LAYOUT_INFO.equals(mode)) return LAYOUT_INFO;
        if (LAYOUT_JUSTIFIED.equals(mode)) return LAYOUT_JUSTIFIED;
        if (LAYOUT_BORDERLESS.equals(mode)) return LAYOUT_BORDERLESS;
        if (LAYOUT_WATERFALL.equals(mode)) return LAYOUT_WATERFALL;
        return LAYOUT_GRID;
    }

    public interface Prefix {
        int count();
        View view(int position, View recycled, ViewGroup parent);
    }

    public interface TouchOverlay {
        boolean onTouch(MotionEvent event);
        void onDraw(Canvas canvas);
        boolean isDragging();
        default boolean isSeeking() { return false; }
    }

    public interface DragSelectHandler {
        boolean isActive();
        boolean onTouch(MotionEvent event);
        void begin(int mediaPosition);
    }

    private static RecycledViewPool sharedPool;
    private static int sharedPoolKey;

    public static RecycledViewPool sharedPool(Context context) {
        Configuration cfg = context.getResources().getConfiguration();
        int key = ((cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK) << 16)
                ^ (cfg.densityDpi << 4)
                ^ Float.floatToIntBits(cfg.fontScale) ^ Ui.themeRes(context);
        if (sharedPool == null || sharedPoolKey != key) {
            sharedPool = new RecycledViewPool();
            sharedPool.setMaxRecycledViews(MediaRecyclerAdapter.TYPE_MEDIA, 48);
            sharedPool.setMaxRecycledViews(MediaRecyclerAdapter.TYPE_HEADER, 12);
            sharedPool.setMaxRecycledViews(MediaRecyclerAdapter.TYPE_INFO, 10);
            sharedPool.setMaxRecycledViews(MediaRecyclerAdapter.TYPE_PREFIX, 0);
            sharedPoolKey = key;
        }
        return sharedPool;
    }

    public static void clearSharedPool() {
        if (sharedPool != null) sharedPool.clear();
    }

    private final MediaRecyclerAdapter recyclerAdapter;
    private final GridLayoutManager layoutManager;
    private MasonryLayout masonry;
    private boolean masonrySupported;
    private final ThumbnailLoader loader;
    private final int markerWidth;
    private final boolean insetWithGap;
    private int gapPx;
    private MediaPresentation presentation;
    private boolean presentationEnabled = true;
    private boolean localColumns;
    private boolean pendingPosition;
    private final ScaleGestureDetector pinchDetector;

    private MediaAdapter media;
    private long dataVersion = -1;
    private int columns = 3;
    private JustifiedRows gallery;
    private int galleryDp;
    private String layoutMode = LAYOUT_GRID;
    private int namePrefixChars = 1;
    private String grouping = "day";
    private String sort = "date";
    private Map<String, Integer> totals = Collections.emptyMap();
    private Prefix prefix;
    private boolean prefixVisible = true;
    private boolean firstWindow = true;

    private IntConsumer onMediaClick;
    private IntConsumer onMediaLongClick;
    private BiConsumer<View, Integer> onContextRequest;
    private boolean secondaryDown;
    private int contextKey;
    private long contextId;
    private final Rect visibleBounds = new Rect();
    private final Paint marker = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int markerColor, markerEdge;
    private View hoveredTile;
    private Runnable onSelectionChanged;
    private BiConsumer<String, View> groupAction;
    private GestureDetector groupGestures;
    private boolean groupTouch;
    private String pressedGroup;

    private TouchOverlay touchOverlay;
    private DragSelectHandler dragSelectHandler;
    private Object pagedHost;
    private Supplier<String> sectionFallback;

    private float pinchAccumulator = 1f;
    private boolean pinching;
    private boolean pinchCaptured;
    private boolean fingerRelease;
    private long pinchId;
    private float pinchFraction, pinchFocusY;
    private int lastPrefetchStart = -1;
    private int lastPrefetchEnd = -1;

    // Only full media browsers opt in. Dedicated pickers, review grids and vault covers
    // keep their existing load path. Do not change layout, paging or the selected IDs.
    private static final int SETTLE_MS = 150;
    private boolean adaptiveThumbnails, detailPosted, detailActive;
    private final Rect detailBounds = new Rect();
    private final Runnable refineVisible = this::refineVisible;

    public void setAdaptiveThumbnails(boolean enabled) {
        if (adaptiveThumbnails == enabled) return;
        if (!enabled) pauseDetails(true);
        adaptiveThumbnails = enabled;
        if (enabled) scheduleDetails();
    }

    private boolean readyForDetails() {
        return adaptiveThumbnails && !isInfoList() && isAttachedToWindow() && isShown() && hasWindowFocus()
                && getWindowVisibility() == VISIBLE && !pinching && !pinchCaptured && !dragSelecting
                && (dragSelectHandler == null || !dragSelectHandler.isActive())
                && (touchOverlay == null || (!touchOverlay.isDragging() && !touchOverlay.isSeeking()))
                && getScrollState() == SCROLL_STATE_IDLE;
    }

    private void scheduleDetails() {
        if (!readyForDetails() || detailPosted) return;
        detailPosted = postDelayed(refineVisible, SETTLE_MS);
    }

    private void pauseDetails(boolean release) {
        if (detailPosted) {
            removeCallbacks(refineVisible);
            detailPosted = false;
        }
        if (!detailActive || (!release && loader.details.idle())) return;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getId() != R.id.mediaTile) continue;
            android.widget.ImageView image = child.findViewById(R.id.image);
            if (release) loader.details.release(image);
            else loader.details.cancelPending(image);
        }
        if (release) detailActive = false;
    }

    private void refineVisible() {
        detailPosted = false;
        if (!readyForDetails()) return;
        // A pending layout will schedule another pass itself.
        if (isLayoutRequested() || hasPendingAdapterUpdates()) return;
        if (PerformanceBudget.prefetchRows() == 0 || (estimatedColumns() >= 5 && thumbnailSide() <= 320)) {
            pauseDetails(true);
            return;
        }
        int count = getChildCount();
        if (count == 0 || !getLocalVisibleRect(detailBounds)) return;
        int budget = loader.details.pixelLimit(count);
        boolean waiting = false;
        detailActive = true;
        for (int i = 0; i < count; i++) {
            View child = getChildAt(i);
            if (child.getId() != R.id.mediaTile
                    || !(getChildViewHolder(child) instanceof MediaRecyclerAdapter.MediaHolder holder)) continue;
            int pos = holder.getBindingAdapterPosition();
            var image = holder.image;
            if (pos < 0 || pos >= recyclerAdapter.getItemCount() || holder.owner != recyclerAdapter
                    || !detailBounds.intersects(child.getLeft(), child.getTop(), child.getRight(), child.getBottom())
                    || image.getWidth() == 0 || image.getHeight() == 0) {
                loader.details.release(image);
                continue;
            }
            var entry = recyclerAdapter.getItem(pos);
            if (entry.media == null || !(child.getTag() instanceof Long id) || id != entry.media.id) continue;
            waiting |= loader.details.request(entry.media, image, budget);
        }
        if (waiting) scheduleDetails();
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        pendingPosition = false;
        super.onLayout(changed, l, t, r, b);
        if (adaptiveThumbnails) scheduleDetails();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) scheduleDetails();
        else pauseDetails(false);
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (visible) scheduleDetails();
        else pauseDetails(true);
    }

    @Override protected void onDetachedFromWindow() {
        pauseDetails(true);
        super.onDetachedFromWindow();
    }

    private boolean dragSelecting;
    private boolean selectOnLongPress = true;

    /** Navigation-only previews delegate selection to the destination gallery. */
    public void setSelectOnLongPress(boolean enabled) {
        selectOnLongPress = enabled;
    }
    private boolean dragCancelDispatched;
    private boolean dragSelectValue = true;
    private int dragStartMedia = -1;
    private int dragLastMedia = -1;
    private final Set<Long> dragSnapshot = new HashSet<>();
    private boolean locatingSmoothScroll;
    private Runnable deferredLocate;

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
        this.markerWidth = Ui.dp(context, 2);
        // gallery_grid.xml has an outer gutter. Embedded grids own their own insets.
        this.insetWithGap = attrs != null && getPaddingLeft() == markerWidth && getPaddingRight() == markerWidth;
        this.presentation = MediaPresentation.forHost(context, false);
        this.layoutMode = presentation.layout();
        this.gapPx = Ui.dp(context, presentation.gapDp());
        int edge = effectiveGapPx();
        if (insetWithGap) setPadding(edge, edge, edge, edge);
        marker.setStyle(Paint.Style.STROKE);
        markerColor = GalleryPalette.accent(context);
        markerEdge = Color.luminance(markerColor) < .25f ? 0xe6ffffff : 0x99000000;
        this.columns = presentation.resolvedColumns(context, 0);
        this.recyclerAdapter = new MediaRecyclerAdapter(context);
        this.recyclerAdapter.setListWidth(availableWidth());
        this.recyclerAdapter.setLayoutMode(this.layoutMode);
        this.layoutManager = new GridLayoutManager(context, columns) {
            @Override public boolean supportsPredictiveItemAnimations() {
                // Gallery spans refer to the published window, never to the previous item positions.
                return gallery == null && super.supportsPredictiveItemAnimations();
            }

            @Override public int getColumnCountForAccessibility(Recycler recycler, State state) {
                return gallery != null ? gallery.widestRow() : super.getColumnCountForAccessibility(recycler,state);
            }

            @Override public void onInitializeAccessibilityNodeInfoForItem(Recycler recycler, State state,
                    View child, AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfoForItem(recycler, state, child, info);
                int pos = getPosition(child);
                if (gallery == null || pos < 0 || pos >= recyclerAdapter.getItemCount()) return;
                // The layout uses pixels as spans. Describe the real row and column to TalkBack.
                boolean mediaTile = recyclerAdapter.getItem(pos).isMedia();
                info.setCollectionItemInfo(AccessibilityNodeInfoCompat.CollectionItemInfoCompat.obtain(
                        gallery.getSpanGroupIndex(pos, gallery.width), 1, pos - gallery.start(pos),
                        mediaTile ? 1 : gallery.widestRow(), !mediaTile, child.isSelected()));
            }
        };
        configureSpans();
        this.layoutManager.setRecycleChildrenOnDetach(true);

        setLayoutManager(layoutManager);
        setAdapter(recyclerAdapter);
        setRecycledViewPool(sharedPool(context));
        setHasFixedSize(!LAYOUT_WATERFALL.equals(this.layoutMode));
        setClipToPadding(false);
        setItemViewCacheSize(24);
        setVerticalScrollBarEnabled(false);

        ItemAnimator animator = getItemAnimator();
        if (animator instanceof SimpleItemAnimator) {
            ((SimpleItemAnimator) animator).setSupportsChangeAnimations(false);
        }

        addItemDecoration(new GridSpacingDecoration());
        addOnScrollListener(new PrefetchScrollListener());
        addOnScrollListener(new OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (newState == SCROLL_STATE_IDLE && !getLayoutManager().isSmoothScrolling()) {
                    locatingSmoothScroll = false;
                }
                if (!adaptiveThumbnails) return;
                if (newState == SCROLL_STATE_IDLE) scheduleDetails();
                else pauseDetails(false);
            }

            @Override public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (adaptiveThumbnails && getScrollState() == SCROLL_STATE_IDLE) scheduleDetails();
            }
        });

        recyclerAdapter.setCellSide(computeCellSide());
        recyclerAdapter.setListeners(this::dispatchClick, this::dispatchLongClick);

        pinchDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(@NonNull ScaleGestureDetector detector) {
                if (isInfoList()) return false;
                pinchAccumulator = 1f;
                pinching = true;
                capturePinch(detector.getFocusX(), detector.getFocusY());
                pauseDetails(false);
                return true;
            }

            @Override
            public boolean onScale(@NonNull ScaleGestureDetector detector) {
                pinchAccumulator *= detector.getScaleFactor();
                pinchFocusY = detector.getFocusY();
                if (gallery != null) {
                    if (pinchAccumulator > 1.24f || pinchAccumulator < .80f) {
                        stepGalleryDensity(pinchAccumulator > 1f ? 1 : -1);
                        pinchAccumulator = 1f;
                    }
                    return true;
                }
                float enlarge = columns == 2 ? 1.48f : 1.24f;
                if (pinchAccumulator > enlarge && columns > (presentationEnabled ? 1 : 2)) {
                    pinchAccumulator = 1f;
                    stepPinchColumns(columns - 1);
                } else if (pinchAccumulator < 0.80f && columns < maxColumns()) {
                    pinchAccumulator = 1f;
                    stepPinchColumns(columns + 1);
                }
                return true;
            }

            @Override
            public void onScaleEnd(@NonNull ScaleGestureDetector detector) {
                pinching = false;
                pinchAccumulator = 1f;
                scheduleDetails();
            }
        });
    }

    public MediaRecyclerAdapter recyclerAdapter() {
        return recyclerAdapter;
    }

    public GridLayoutManager gridLayoutManager() {
        return layoutManager;
    }

    public void setTouchOverlay(TouchOverlay overlay) {
        this.touchOverlay = overlay;
        invalidate();
    }

    public TouchOverlay touchOverlay() {
        return touchOverlay;
    }

    public void setDragSelectHandler(DragSelectHandler handler) {
        this.dragSelectHandler = handler;
    }

    public DragSelectHandler dragSelectHandler() {
        return dragSelectHandler;
    }

    public void setPagedHost(Object host) {
        this.pagedHost = host;
    }

    public Object pagedHost() {
        return pagedHost;
    }

    public void setSectionFallbackProvider(Supplier<String> provider) {
        this.sectionFallback = provider;
    }

    public void setPrefix(Prefix value) {
        this.prefix = value;
        recyclerAdapter.setPrefix(value);
        rebuild();
    }

    public int prefixCount() {
        return firstWindow && prefixVisible && prefix != null ? prefix.count() : 0;
    }

    public boolean hasPrefix() {
        return prefixCount() > 0;
    }

    public void setFirstWindow(boolean value) {
        if (firstWindow == value) return;
        firstWindow = value;
        rebuild();
    }

    public void invalidatePrefixViews() {
        recyclerAdapter.invalidatePrefixViews(prefixCount());
    }

    /** Fixed grid preferences also drive category prefix rows, even in gallery mode. */
    public int collectionColumns() {
        return isMasonry() ? presentation.resolvedColumns(getContext(), getWidth()) : columns;
    }

    public boolean supportsMasonry() { return presentationEnabled && masonrySupported; }

    public void setMasonrySupported(boolean supported) {
        if (masonrySupported == supported) return;
        masonrySupported = supported;
        if (isMasonry() || LAYOUT_MASONRY.equals(MediaPresentation.read(getContext()).layout()))
            refreshPresentation();
    }

    public boolean isMasonry() { return masonry != null; }

    private int resolvedColumns(int width, String layout) {
        return LAYOUT_MASONRY.equals(layout) ? MediaPresentation.masonryColumns(getContext(), width)
                : presentation.resolvedColumns(getContext(), width);
    }

    private void positionWithOffset(int position, int offset) {
        if (masonry != null) masonry.scrollToPositionWithOffset(position, offset);
        else layoutManager.scrollToPositionWithOffset(position, offset);
    }

    private int tileHeight(int position, int side) {
        if (position < 0 || position >= recyclerAdapter.getItemCount()) return side;
        if (gallery != null) return gallery.itemHeight(position);
        return masonry != null || LAYOUT_WATERFALL.equals(layoutMode) ? MediaRecyclerAdapter.cellHeightFor(
                recyclerAdapter.getItem(position).media, side, layoutMode) : side;
    }

    public boolean isMediaVisible(long id) {
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getId() == R.id.mediaTile && child.getTag() instanceof Long mediaId && mediaId == id
                    && child.getBottom() > getPaddingTop() && child.getTop() < getHeight() - getPaddingBottom()
                    && child.getRight() > getPaddingLeft() && child.getLeft() < getWidth() - getPaddingRight()
                    && getChildAdapterPosition(child) != NO_POSITION) return true;
        }
        return false;
    }

    public int nearestMediaPosition(float x, float y) {
        if (masonry == null) return mediaPositionAt(x, y);
        int pos = masonry.nearest(x, y);
        if (pos < 0 || pos >= recyclerAdapter.getItemCount()) return -1;
        var entry = recyclerAdapter.getItem(pos);
        return entry.isMedia() ? entry.mediaIndex : -1;
    }

    public void prefetchMediaRange(int start, int end) {
        if (media == null) return;
        var items = media.getItems();
        if (gallery != null) {
            recyclerAdapter.prefetchGallery(start,end);
            return;
        }
        if (masonry == null) {
            loader.prefetchRange(items, start, end, MediaAdapter.thumbBucket(thumbnailSide()));
            return;
        }
        int side = computeCellSide();
        int limit = Math.min(items.size(), Math.min(end, start + 18));
        for (int i = Math.max(0, start); i < limit; i++) {
            var item = items.get(i);
            loader.prefetch(item, MediaRecyclerAdapter.masonryBucket(item, side));
        }
    }


    public int mediaColumns() { return isInfoList() ? 1 : columns; }

    public boolean isInfoList() { return LAYOUT_INFO.equals(layoutMode); }

    public boolean isJustified() { return gallery != null; }

    public int estimatedColumns() {
        if (gallery == null) return mediaColumns();
        return Math.max(1, Math.min(32, Math.round((float) (gallery.width + gallery.gap)
                / (gallery.target + gallery.gap))));
    }

    public int thumbnailSide() {
        if (isInfoList()) return recyclerAdapter.infoSide();
        return gallery == null ? computeCellSide() : gallery.target;
    }

    public int estimatedScreenItems() {
        int height = getHeight() > 0 ? getHeight() : getResources().getDisplayMetrics().heightPixels;
        int viewport = Math.max(1, height - getPaddingTop() - getPaddingBottom());
        if (masonry != null) {
            int visible = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (child.getId() == R.id.mediaTile && masonry.intersects(child)) visible++;
            }
            if (visible > 0) return visible;
        }
        if (gallery != null) {
            int count = gallery.estimate(viewport);
            if (count > 0) return count;
        }
        int stride = Math.max(1, computeCellSide() + effectiveGapPx());
        return estimatedColumns() * Math.max(1, (viewport + stride - 1) / stride);
    }

    private int availableWidth() {
        int width = getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
        return Math.max(1, width - getPaddingLeft() - getPaddingRight());
    }

    private void configureSpans() {
        boolean justified = LAYOUT_JUSTIFIED.equals(layoutMode);
        galleryDp = justified ? MediaPresentation.galleryHeightDp(getContext()) : 0;
        gallery = justified ? new JustifiedRows(availableWidth(), effectiveGapPx(),
                Ui.dp(getContext(), galleryDp), Ui.dp(getContext(), 44)) : null;
        recyclerAdapter.setGallery(gallery);
        if (LAYOUT_MASONRY.equals(layoutMode)) {
            // Geometry changes invalidate all old column offsets. Start from the focused
            // tile rather than asking the previous spans to place the focus in a new column.
            MasonryLayout next = new MasonryLayout(recyclerAdapter, columns, effectiveGapPx());
            next.inheritTarget(masonry);
            masonry = next;
            setLayoutManager(next);
            return;
        }
        if (masonry != null) {
            masonry = null;
            setLayoutManager(layoutManager);
        }
        layoutManager.setSpanCount(justified ? gallery.width : mediaColumns());
        layoutManager.setSpanSizeLookup(justified ? gallery : recyclerAdapter.createSpanLookup(mediaColumns()));
    }

    private void stepGalleryDensity(int direction) {
        int next = MediaPresentation.stepGalleryHeight(galleryDp, direction);
        if (next == galleryDp) return;
        MediaPresentation.saveGalleryHeight(getContext(), next);
        triggerColumnHaptic();
        applyGeometry(columns, layoutMode, gapPx, false);
    }

    public String layoutMode() {
        return layoutMode;
    }

    public int effectiveGapPx() {
        if (isInfoList()) return 0;
        return LAYOUT_BORDERLESS.equals(layoutMode) ? 0 : gapPx;
    }

    /** A picker may change its own density but must not publish gallery preferences. */
    public void setPresentationEnabled(boolean enabled) {
        if (presentationEnabled == enabled) return;
        presentationEnabled = enabled;
        if (enabled) refreshPresentation();
        else {
            syncOptions();
            applyGeometry(Math.max(2, Math.min(LEGACY_MAX_COLUMNS, columns)), LAYOUT_GRID, markerWidth, false);
        }
    }

    private int maxColumns() {
        return presentationEnabled ? MediaPresentation.maxColumns(getContext(), getWidth()) : LEGACY_MAX_COLUMNS;
    }

    public void setLayoutMode(String mode) {
        String next = normalizeLayoutMode(mode);
        if (LAYOUT_MASONRY.equals(next) && !supportsMasonry()) return;
        int count = isMasonry() || LAYOUT_MASONRY.equals(next) ? resolvedColumns(getWidth(), next) : columns;
        applyGeometry(count, next, gapPx, false);
    }

    /** Programmatic overrides are local to this grid until a user picks a new presentation. */
    public void setMediaColumns(int value) {
        localColumns = true;
        applyGeometry(Math.max(1, Math.min(maxColumns(), value)), layoutMode, gapPx, false);
    }

    private void capturePinch(float x, float y) {
        pinchId = 0;
        float nearest = Float.MAX_VALUE;
        // The focus often lands in a gap, particularly at the centre of a two-column row.
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getId() != R.id.mediaTile || !(child.getTag() instanceof Long id)
                    || child.getHeight() <= 0) continue;
            float dx = Math.max(0, Math.max(child.getLeft() - x, x - child.getRight()));
            float dy = Math.max(0, Math.max(child.getTop() - y, y - child.getBottom()));
            float distance = dx * dx + dy * dy;
            if (distance >= nearest) continue;
            nearest = distance;
            pinchId = id;
            pinchFraction = Math.max(0f, Math.min(1f, (y - child.getTop()) / child.getHeight()));
        }
    }

    // A change of span never changes the sequence of headers, stack members or media.
    // Reuse the adapter window rather than rebuilding the entries and diffing the whole page.
    private void applyGeometry(int count, String layout, int gap, boolean resized) {
        boolean masonryChange = isMasonry() != LAYOUT_MASONRY.equals(layout);
        boolean listChange = isInfoList() != LAYOUT_INFO.equals(layout);
        if (LAYOUT_INFO.equals(layout) && recyclerAdapter.setListWidth(availableWidth())) resized = true;
        boolean galleryChange = LAYOUT_JUSTIFIED.equals(layout) && (gallery == null
                || galleryDp != MediaPresentation.galleryHeightDp(getContext())
                || availableWidth() != gallery.width || gap != gallery.gap);
        if (!resized && !galleryChange && columns == count && layoutMode.equals(layout) && gapPx == gap) return;
        pauseDetails(listChange || masonryChange);
        // A page seek can be issued between measurements. Do not replace its pending target
        // with the old visible row while fitting a new width.
        long[] anchor = resized && pendingPosition ? null : scrollAnchor();
        int oldHeight = recyclerAdapter.cellSide();
        int anchorPos = firstVisibleAdapterPosition();
        oldHeight = Math.max(1, tileHeight(anchorPos, oldHeight));
        int oldGap = effectiveGapPx();
        gapPx = gap;
        if (!layoutMode.equals(layout)) {
            layoutMode = layout;
            setHasFixedSize(!LAYOUT_WATERFALL.equals(layoutMode) && !LAYOUT_MASONRY.equals(layoutMode));
            recyclerAdapter.setLayoutMode(layoutMode);
        }
        if (insetWithGap && oldGap != effectiveGapPx()) {
            int edge = effectiveGapPx();
            setPadding(edge, getPaddingTop() == oldGap ? edge : getPaddingTop(),
                    edge, getPaddingBottom() == oldGap ? edge : getPaddingBottom());
        }
        // A width-only resize just changes cell geometry. Keep attached views and the pending seek.
        if (columns != count || masonryChange || (isMasonry() && oldGap != effectiveGapPx()) || listChange || galleryChange
                || (gallery != null && !LAYOUT_JUSTIFIED.equals(layout))) {
            columns = count;
            configureSpans();
        }
        int side = computeCellSide();
        recyclerAdapter.setCellSide(side);
        lastPrefetchStart = lastPrefetchEnd = -1;
        invalidateItemDecorations();
        requestLayout();
        if (pinching && pinchId > 0) {
            List<MediaRecyclerAdapter.Entry> items = recyclerAdapter.getCurrentList();
            for (int i = 0; i < items.size(); i++) {
                var entry = items.get(i);
                if (!entry.isMedia() || entry.media.id != pinchId) continue;
                int height = gallery == null ? MediaRecyclerAdapter.cellHeightFor(entry.media, side, layoutMode)
                        : gallery.itemHeight(i);
                setSelectionFromTop(i, Math.round(pinchFocusY - getPaddingTop() - pinchFraction * height));
                return;
            }
        }
        if (anchor != null && anchor[0] != Long.MIN_VALUE && anchor[1] < 0) {
            int height = tileHeight(anchorPos, side);
            if (height > 0 && height != oldHeight) {
                anchor[1] = Math.max(1 - height, Math.round(anchor[1] * (float) height / oldHeight));
            }
        }
        restoreAnchor(anchor);
    }

    public void stepPinchColumns(int next) {
        if (isInfoList()) return;
        if (gallery != null) {
            stepGalleryDensity(Integer.compare(columns, next));
            return;
        }
        int clamped = Math.max(presentationEnabled ? 1 : 2, Math.min(maxColumns(), next));
        if (clamped == columns) return;
        if (presentationEnabled) {
            if (masonry != null) MediaPresentation.saveMasonryColumns(getContext(), clamped);
            else MediaPresentation.saveColumns(getContext(), clamped);
            presentation = MediaPresentation.forHost(getContext(), supportsMasonry());
            localColumns = false;
        }
        triggerColumnHaptic();
        applyGeometry(clamped, layoutMode, gapPx, false);
    }

    private void triggerColumnHaptic() {
        try {
            if (!com.animeshelf.app.Haptics.perform(this, HapticFeedbackConstants.CLOCK_TICK)) {
                com.animeshelf.app.Haptics.perform(this, HapticFeedbackConstants.KEYBOARD_TAP);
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
            rebuild();
        }
    }

    public MediaAdapter mediaAdapter() {
        return media;
    }

    public void configure(LibraryQuery query) {
        if (query == null) return;
        prepareWindow(query, Collections.emptyMap(), firstWindow);
        rebuild();
    }

    /** Stage the prefix and headers together. The following replaceWindow publishes the rows once. */
    public void prepareWindow(LibraryQuery query, Map<String, Integer> counts, boolean first) {
        firstWindow = first;
        prefixVisible = query.filename == null || query.filename.isEmpty();
        namePrefixChars = query.namePrefixChars;
        grouping = query.grouping;
        recyclerAdapter.groupTitleSelects = MediaSections.SIMILAR_GROUPS.equals(grouping);
        sort = query.sort;
        totals = counts == null ? Collections.emptyMap() : counts;
    }

    public void setSectionCounts(Map<String, Integer> value) {
        totals = value == null ? Collections.emptyMap() : value;
        rebuild();
    }

    public int sectionCount() {
        return totals.size();
    }

    public String currentSectionLabel() {
        List<MediaRecyclerAdapter.Entry> list = recyclerAdapter.getCurrentList();
        if (!list.isEmpty()) {
            int first = Math.max(0, firstVisibleAdapterPosition());
            int start = Math.min(first, list.size() - 1);
            for (int i = start; i >= 0; i--) {
                MediaRecyclerAdapter.Entry e = list.get(i);
                if (e.header) return e.label != null ? e.label : "";
            }
        }
        return sectionFallback != null ? sectionFallback.get() : "";
    }

    public void setOnMediaClickListener(IntConsumer listener) {
        onMediaClick = listener;
    }

    public void setOnMediaLongClickListener(IntConsumer listener) {
        onMediaLongClick = listener;
    }

    public void setOnMediaContextRequest(BiConsumer<View, Integer> listener) {
        onContextRequest = listener;
    }

    public void setOnSelectionChangedListener(Runnable listener) {
        onSelectionChanged = listener;
    }

    public void setOnGroupLongClickListener(BiConsumer<String, View> action) {
        groupAction = action;
        groupGestures = action == null ? null : new GestureDetector(getContext(), new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(@NonNull MotionEvent event) {
                return true;
            }

            @Override
            public void onLongPress(@NonNull MotionEvent event) {
                MediaRecyclerAdapter.HeaderHolder holder = pressedHeader(event);
                if (holder != null) holder.header.performLongClick();
            }
        });
        if (groupGestures != null) groupGestures.setOnDoubleTapListener(null);
        recyclerAdapter.setOnGroupLongClickListener(action);
    }

    public void refreshPresentation() {
        if (media != null) {
            media.refreshDisplayPrefs();
            syncOptions();
        }
        if (!presentationEnabled) return;
        presentation = MediaPresentation.forHost(getContext(), supportsMasonry());
        localColumns = false;
        boolean infoChanged = isInfoList() && LAYOUT_INFO.equals(presentation.layout())
                && recyclerAdapter.refreshListOptions();
        applyGeometry(resolvedColumns(getWidth(), presentation.layout()),
                presentation.layout(), Ui.dp(getContext(), presentation.gapDp()), infoChanged);
    }

    private void syncOptions() {
        if (media == null) return;
        if (presentationEnabled) {
            recyclerAdapter.setDisplayOptions(media.isFitCenter(), media.mediaOverlay(), media.isShowShortPaths());
        } else {
            recyclerAdapter.setDisplayOptions(media.isFitCenter(), media.isShowFilenames(), media.isShowShortPaths());
        }
    }

    private void syncFromMediaAdapter() {
        if (media == null) return;
        syncOptions();
        if (dataVersion != media.dataVersion) {
            dataVersion = media.dataVersion;
            rebuild();
        }
        Set<Long> selected = media.getSelected();
        if (selected.size() > recyclerAdapter.getItemCount()) {
            // All-library selections can be much larger than the sliding page. Only mirror this window.
            Set<Long> inWindow = new HashSet<>();
            for (MediaRecyclerAdapter.Entry entry : recyclerAdapter.getCurrentList()) {
                if (entry.isMedia() && selected.contains(entry.media.id)) inWindow.add(entry.media.id);
            }
            selected = inWindow;
        }
        recyclerAdapter.setSelectionState(media.isSelectionMode(), selected);
    }

    private List<Models.MediaItem> inlineBase;
    private Map<Long,List<Models.MediaItem>> inlineMembers=Collections.emptyMap();

    public void setInlineStacks(List<Models.MediaItem> base,Map<Long,List<Models.MediaItem>> members){
        inlineBase=base;
        inlineMembers=members;
    }

    public void setInlineWindow(List<Models.MediaItem> base,Map<Long,List<Models.MediaItem>> members,boolean first){
        firstWindow=first;
        setInlineStacks(base,members);
    }

    void rebuild() {
        lastPrefetchStart = -1;
        lastPrefetchEnd = -1;
        List<Models.MediaItem> items = media == null ? Collections.emptyList() : media.getItems();
        int prefixes = prefixCount();
        List<MediaRecyclerAdapter.Entry> entries = MediaRecyclerAdapter.buildEntries(
                prefixes,prefix,inlineBase==null?items:inlineBase,columns,grouping,sort,namePrefixChars,totals,
                TimeZone.getDefault(),inlineMembers);
        recyclerAdapter.submitList(entries);
    }

    private void dispatchClick(int mediaIndex) {
        if (onMediaClick != null) onMediaClick.accept(mediaIndex);
    }

    private void dispatchLongClick(int mediaIndex) {
        if (!selectOnLongPress) {
            if (onMediaLongClick != null) onMediaLongClick.accept(mediaIndex);
            return;
        }
        if (dragSelectHandler != null) {
            dragSelectHandler.begin(mediaIndex);
        } else if (media != null && mediaIndex >= 0 && mediaIndex < media.getCount()) {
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
    protected void onMeasure(int widthSpec, int heightSpec) {
        syncOptions();
        if (getWidth() > 0 && ((gallery != null && gallery.width != availableWidth())
                || (masonry != null && recyclerAdapter.cellSide() != computeCellSide()))) {
            // A parent may change horizontal insets without changing the window width.
            applyGeometry(columns, layoutMode, gapPx, true);
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != oldw) {
            int count = presentationEnabled && !localColumns
                    ? resolvedColumns(w, layoutMode) : columns;
            applyGeometry(count, layoutMode, gapPx, true);
            invalidatePrefixViews();
        }
    }

    public int mediaSide() {
        return computeCellSide();
    }

    int computeCellSide() {
        if (isInfoList()) return recyclerAdapter.infoHeight();
        int width = (getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels)
                - getPaddingLeft() - getPaddingRight();
        int gap = effectiveGapPx();
        return Math.max(Ui.dp(getContext(), 40), (width - gap * Math.max(0, columns - 1)) / Math.max(1, columns));
    }

    public int firstVisibleAdapterPosition() {
        return masonry == null ? layoutManager.findFirstVisibleItemPosition() : masonry.edge(true, false);
    }

    public int lastVisibleAdapterPosition() {
        return masonry == null ? layoutManager.findLastVisibleItemPosition() : masonry.edge(false, false);
    }

    public int firstMediaRowStartAtOrAfter(int minimum) {
        if (masonry != null) return minimum;
        List<MediaRecyclerAdapter.Entry> list = recyclerAdapter.getCurrentList();
        int col = 0;
        for (int i = 0; i < list.size(); i++) {
            MediaRecyclerAdapter.Entry e = list.get(i);
            if (!e.isMedia()) {
                col=0;
                continue;
            }
            if ((gallery != null ? gallery.startsRow(i) : col == 0) && e.mediaIndex >= minimum) return e.mediaIndex;
            col = (col + 1) % mediaColumns();
        }
        return minimum;
    }

    public int firstMediaPosition() {
        int first = masonry == null ? firstVisibleAdapterPosition() : masonry.edge(true, true);
        if (first < 0 && masonry != null) first = firstVisibleAdapterPosition();
        List<MediaRecyclerAdapter.Entry> list = recyclerAdapter.getCurrentList();
        if (first < 0 || list.isEmpty()) return 0;
        for (int i = first; i < list.size(); i++) {
            MediaRecyclerAdapter.Entry e = list.get(i);
            if (e.isMedia()) return e.mediaIndex;
        }
        return 0;
    }

    public int lastMediaPosition() {
        int last = masonry == null ? lastVisibleAdapterPosition() : masonry.edge(false, true);
        if (last < 0 && masonry != null) last = lastVisibleAdapterPosition();
        List<MediaRecyclerAdapter.Entry> list = recyclerAdapter.getCurrentList();
        if (last < 0 || list.isEmpty()) return -1;
        for (int i = Math.min(last, list.size() - 1); i >= 0; i--) {
            MediaRecyclerAdapter.Entry e = list.get(i);
            if (e.isMedia()) return e.mediaIndex;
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
        return entry.isMedia() ? entry.mediaIndex : -1;
    }

    public long[] scrollAnchor() {
        int first = firstVisibleAdapterPosition();
        List<MediaRecyclerAdapter.Entry> list = recyclerAdapter.getCurrentList();
        if (first < 0 || first >= list.size()) return null;
        MediaRecyclerAdapter.Entry head = list.get(first);
        if (head.isPrefix()) {
            View child = getLayoutManager().findViewByPosition(first);
            int topOffset = child != null ? child.getTop() - getPaddingTop() : 0;
            return new long[]{Long.MIN_VALUE, head.prefixIndex, topOffset};
        }
        for (int i = first; i < list.size(); i++) {
            MediaRecyclerAdapter.Entry e = list.get(i);
            if (e.isMedia()) {
                View child = getLayoutManager().findViewByPosition(i);
                int topOffset = child != null ? child.getTop() - getPaddingTop() : 0;
                return new long[]{e.media.id, topOffset, child == null ? 0 : child.getHeight()};
            }
        }
        return null;
    }

    public void restoreAnchor(long[] anchor) {
        restoreAnchor(anchor,true);
    }

    public void restoreWindowAnchor(long[] anchor){
        restoreAnchor(anchor,false);
    }

    public void restoreMediaAnchor(long id, int offset, int oldHeight) {
        restoreAnchor(new long[]{id,offset},true,oldHeight);
    }

    private void restoreAnchor(long[] anchor,boolean stop){
        restoreAnchor(anchor,stop,0);
    }

    private void restoreAnchor(long[] anchor,boolean stop,int oldHeight){
        if (anchor == null || anchor.length < 2) return;
        if (anchor[0] == Long.MIN_VALUE) {
            if (hasPrefix() && anchor.length >= 3) {
                int target = Math.max(0, Math.min((int) anchor[1], prefixCount() - 1));
                if(stop)setSelectionFromTop(target,(int)anchor[2]);
                else positionWithOffset(target,(int)anchor[2]);
            }
            return;
        }
        List<MediaRecyclerAdapter.Entry> list = recyclerAdapter.getCurrentList();
        for (int i = 0; i < list.size(); i++) {
            MediaRecyclerAdapter.Entry e = list.get(i);
            if (e.isMedia() && e.media.id == anchor[0]) {
                int offset = (int) anchor[1];
                if (stop && oldHeight > 0 && offset < 0) {
                    int height = tileHeight(i, computeCellSide());
                    if (height > 0) offset = Math.max(1-height, Math.round(offset*(float)height/oldHeight));
                }
                if (masonry != null && stop) {
                    int height = tileHeight(i, computeCellSide());
                    int viewport = getHeight() - getPaddingTop() - getPaddingBottom();
                    if (offset <= -height || viewport > 0 && offset >= viewport) offset = 0;
                }
                if(stop)setSelectionFromTop(i, offset);
                else positionWithOffset(i, offset);
                return;
            }
        }
    }

    /** True until the requested position has participated in layout. A stale edge read must yield. */
    public boolean hasPendingPosition() { return pendingPosition; }

    public void setSelectionFromTop(int position, int offset) {
        if (position < 0 || position >= recyclerAdapter.getItemCount()) return;
        stopScroll();
        pendingPosition = true;
        positionWithOffset(position, offset);
    }

    public int scrollToMedia(int position, boolean beginning, boolean end) {
        List<MediaRecyclerAdapter.Entry> list = recyclerAdapter.getCurrentList();
        if (list.isEmpty()) return 0;
        if (masonry != null && (beginning || end)) {
            // The final item may be short, above the actual bottom of a taller column.
            stopScroll();
            pendingPosition = true;
            masonry.scrollToEdge(!beginning);
            return beginning ? 0 : position;
        }
        if (beginning) {
            setSelectionFromTop(0, 0);
            return 0;
        }
        int targetAdapterPos = -1;
        int rowStartMedia = position;
        int col = 0;
        int currentRowStart = 0;
        for (int i = 0; i < list.size(); i++) {
            MediaRecyclerAdapter.Entry e = list.get(i);
            if (!e.isMedia()) {
                col=0;
                continue;
            }
            if (masonry != null || (gallery != null ? gallery.startsRow(i) : col == 0)) currentRowStart = e.mediaIndex;
            if (e.mediaIndex <= position) {
                targetAdapterPos = i;
                rowStartMedia = currentRowStart;
            }
            if (e.mediaIndex == position) break;
            col = (col + 1) % mediaColumns();
        }
        if (targetAdapterPos < 0) return 0;
        int offset = 0;
        if (end) {
            int viewport = (getHeight() > 0 ? getHeight() : getResources().getDisplayMetrics().heightPixels)
                    - getPaddingTop() - getPaddingBottom();
            int height = tileHeight(targetAdapterPos, computeCellSide());
            offset = Math.max(0, viewport - height - effectiveGapPx());
        }
        setSelectionFromTop(targetAdapterPos, offset);
        return rowStartMedia;
    }

    public void beginFastScroll() {
        stopScroll();
        if (adaptiveThumbnails) pauseDetails(false);
    }

    public void endFastScroll() {
        scheduleDetails();
    }

    @Override
    public void stopScroll() {
        if (deferredLocate != null) {
            removeCallbacks(deferredLocate);
            deferredLocate = null;
        }
        locatingSmoothScroll = false;
        super.stopScroll();
    }

    public boolean isSmoothScrolling() {
        return locatingSmoothScroll || getLayoutManager().isSmoothScrolling();
    }

    public boolean smoothScrollToMediaIdTop(long mediaId) {
        List<MediaRecyclerAdapter.Entry> list = recyclerAdapter.getCurrentList();
        if (list.isEmpty()) return false;
        int col = 0;
        int currentRowStartAdapter = 0;
        for (int i = 0; i < list.size(); i++) {
            MediaRecyclerAdapter.Entry e = list.get(i);
            if (!e.isMedia()) {
                col=0;
                continue;
            }
            if (masonry != null || (gallery != null ? gallery.startsRow(i) : col == 0)) currentRowStartAdapter = i;
            if (e.media.id == mediaId) {
                smoothScrollToAdapterRowTop(currentRowStartAdapter);
                return true;
            }
            col = (col + 1) % mediaColumns();
        }
        return false;
    }

    public boolean smoothScrollToMediaTop(int mediaIndex) {
        List<MediaRecyclerAdapter.Entry> list = recyclerAdapter.getCurrentList();
        if (list.isEmpty()) return false;
        int col = 0;
        int currentRowStartAdapter = 0;
        int targetRowAdapter = -1;
        for (int i = 0; i < list.size(); i++) {
            MediaRecyclerAdapter.Entry e = list.get(i);
            if (!e.isMedia()) {
                col=0;
                continue;
            }
            if (masonry != null || (gallery != null ? gallery.startsRow(i) : col == 0)) currentRowStartAdapter = i;
            if (e.mediaIndex <= mediaIndex) {
                targetRowAdapter = currentRowStartAdapter;
            }
            if (e.mediaIndex == mediaIndex) break;
            col = (col + 1) % mediaColumns();
        }
        if (targetRowAdapter < 0) return false;
        smoothScrollToAdapterRowTop(targetRowAdapter);
        return true;
    }

    private void smoothScrollToAdapterRowTop(int targetRowAdapterPos) {
        int count = recyclerAdapter.getItemCount();
        if (targetRowAdapterPos < 0 || targetRowAdapterPos >= count) return;
        stopScroll();
        locatingSmoothScroll = true;
        int firstVisible = firstVisibleAdapterPosition();
        int runwayItems = Math.max(estimatedColumns() * 5, 12);
        if (firstVisible >= 0 && Math.abs(targetRowAdapterPos - firstVisible) > runwayItems) {
            int runwayPos = targetRowAdapterPos > firstVisible
                    ? Math.max(0, targetRowAdapterPos - runwayItems)
                    : Math.min(count - 1, targetRowAdapterPos + runwayItems);
            positionWithOffset(runwayPos, 0);
            deferredLocate = () -> {
                deferredLocate = null;
                if (locatingSmoothScroll) startTopSmoothScroll(targetRowAdapterPos);
            };
            post(deferredLocate);
        } else {
            startTopSmoothScroll(targetRowAdapterPos);
        }
    }

    private void startTopSmoothScroll(int targetRowAdapterPos) {
        if (targetRowAdapterPos < 0 || targetRowAdapterPos >= recyclerAdapter.getItemCount()) {
            locatingSmoothScroll = false;
            return;
        }
        FastTopSmoothScroller scroller = new FastTopSmoothScroller(getContext());
        scroller.setTargetPosition(targetRowAdapterPos);
        getLayoutManager().startSmoothScroll(scroller);
        if (!getLayoutManager().isSmoothScrolling() && getScrollState() == SCROLL_STATE_IDLE) {
            locatingSmoothScroll = false;
        }
    }

    private static final class FastTopSmoothScroller extends LinearSmoothScroller {
        FastTopSmoothScroller(Context context) {
            super(context);
        }

        @Override
        protected int getVerticalSnapPreference() {
            return SNAP_TO_START;
        }

        @Override
        protected float calculateSpeedPerPixel(DisplayMetrics displayMetrics) {
            return 18f / Math.max(1, displayMetrics.densityDpi);
        }

        @Override
        protected int calculateTimeForScrolling(int dx) {
            return Math.max(90, Math.min(260, super.calculateTimeForScrolling(dx)));
        }

        @Override
        protected int calculateTimeForDeceleration(int dx) {
            if (dx <= 0) return 0;
            return Math.max(160, Math.min(320, super.calculateTimeForDeceleration(dx)));
        }
    }

    public void startRegularScroll(MotionEvent down) {
        super.dispatchTouchEvent(down);
    }

    @Override
    protected void dispatchDraw(@NonNull Canvas canvas) {
        super.dispatchDraw(canvas);
        View focused = isInTouchMode() ? null : getFocusedChild();
        if (hoveredTile != null && hoveredTile != focused) drawMarker(canvas, hoveredTile, false);
        if (focused != null && focused.getId() == R.id.mediaTile) drawMarker(canvas, focused, true);
        if (touchOverlay != null) {
            touchOverlay.onDraw(canvas);
        }
    }

    // Draw only the two active frames. A tile's own foreground belongs to its stack.
    private void drawMarker(Canvas canvas, View tile, boolean focused) {
        float stroke = focused ? markerWidth : Math.max(1, markerWidth / 2f);
        float inset = markerWidth + stroke;
        float left = tile.getX() + inset, top = tile.getY() + inset;
        float right = tile.getX() + tile.getWidth() - inset;
        float bottom = tile.getY() + tile.getHeight() - inset;
        marker.setStrokeWidth(stroke + markerWidth);
        marker.setColor(focused ? markerEdge : 0x99000000);
        canvas.drawRect(left, top, right, bottom, marker);
        marker.setStrokeWidth(stroke);
        marker.setColor(focused ? markerColor : 0xe6ffffff);
        canvas.drawRect(left, top, right, bottom, marker);
    }

    @Override protected boolean dispatchHoverEvent(MotionEvent event) {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            View hit = event.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT ? null
                    : findChildViewUnder(event.getX(), event.getY());
            if (hit != null && hit.getId() != R.id.mediaTile) hit = null;
            if (hit != hoveredTile) {
                hoveredTile = hit;
                invalidate();
            }
        }
        return super.dispatchHoverEvent(event);
    }

    @Override public void onChildDetachedFromWindow(@NonNull View child) {
        if (child == hoveredTile) hoveredTile = null;
        if (detailActive && child.getId() == R.id.mediaTile)
            loader.details.release(child.findViewById(R.id.image));
        super.onChildDetachedFromWindow(child);
    }

    // A page can change between a pointer press and a recycled holder's next layout.
    private int contextPosition(View tile) {
        if (onContextRequest == null || !selectOnLongPress || media == null || tile == null
                || tile.getParent() != this || !tile.isEnabled() || !tile.isShown()
                || tile.getId() != R.id.mediaTile || !tile.getLocalVisibleRect(visibleBounds)
                || pinching || dragSelecting || (dragSelectHandler != null && dragSelectHandler.isActive())
                || (touchOverlay != null && touchOverlay.isDragging())) return -1;
        int row = getChildAdapterPosition(tile);
        if (row < 0 || row >= recyclerAdapter.getItemCount()) return -1;
        var entry = recyclerAdapter.getItem(row);
        int index = entry.mediaIndex;
        return entry.isMedia() && index >= 0 && index < media.getCount()
                && tile.getTag() instanceof Long id && id == entry.media.id && id == media.getItem(index).id
                ? index : -1;
    }

    private boolean openAt(MotionEvent event) {
        View tile = findChildViewUnder(event.getX(), event.getY());
        if (tile == null || tile.getId() != R.id.mediaTile) return false;
        int index = contextPosition(tile);
        if (index < 0) return true; // Never turn a secondary click into a thumbnail tap.
        stopScroll();
        onContextRequest.accept(tile, index);
        return true;
    }

    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_BUTTON_PRESS
                && event.isFromSource(InputDevice.SOURCE_MOUSE)
                && event.getActionButton() == MotionEvent.BUTTON_SECONDARY
                && !event.isButtonPressed(MotionEvent.BUTTON_PRIMARY)
                && (secondaryDown || openAt(event))) return true;
        return super.onGenericMotionEvent(event);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event == null) return false;
        int key = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN
                && (key == KeyEvent.KEYCODE_MENU || key == KeyEvent.KEYCODE_F10 && event.isShiftPressed())) {
            if (event.getRepeatCount() > 0) return key == contextKey;
            int index = contextPosition(getFocusedChild());
            if (index >= 0) {
                contextKey = key;
                contextId = media.getItem(index).id;
                return true;
            }
        } else if (contextKey != 0 && event.getAction() == KeyEvent.ACTION_UP && key == contextKey) {
            contextKey = 0;
            View tile = getFocusedChild();
            int index = contextPosition(tile);
            if (!event.isCanceled() && index >= 0 && contextId == media.getItem(index).id)
                onContextRequest.accept(tile, index);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private MediaRecyclerAdapter.HeaderHolder groupHeaderAt(MotionEvent event) {
        View child = findChildViewUnder(event.getX(), event.getY());
        if (child == null) return null;
        ViewHolder vh = getChildViewHolder(child);
        return vh instanceof MediaRecyclerAdapter.HeaderHolder ? (MediaRecyclerAdapter.HeaderHolder) vh : null;
    }

    private MediaRecyclerAdapter.HeaderHolder pressedHeader(MotionEvent event) {
        if (pressedGroup == null || !isAttachedToWindow()) return null;
        MediaRecyclerAdapter.HeaderHolder holder = groupHeaderAt(event);
        return holder != null && pressedGroup.equals(holder.groupKey) ? holder : null;
    }

    // Keep the platform's drag threshold, velocity tracker, scroller and nested-fling handling.
    // Ramp the small gain in and out so crossing a speed boundary never shortens a faster fling.
    static int releaseSpeed(int velocity, float density, int min, int max) {
        float speed = Math.abs((float) velocity);
        if (speed <= min || speed >= max || density <= 0) return velocity;
        float dp = speed / density;
        if (dp <= 300 || dp >= 3000) return velocity;
        float weight = Math.min(1f, Math.min((dp - 300) / 400, (3000 - dp) / 1200));
        int delta = Math.min(max - (int)speed, Math.round(speed * (.03f * weight)));
        return velocity < 0 ? velocity - delta : velocity + delta;
    }

    @Override public boolean fling(int velocityX, int velocityY) {
        if (fingerRelease) {
            velocityY = releaseSpeed(velocityY, getResources().getDisplayMetrics().density,
                    getMinFlingVelocity(), getMaxFlingVelocity());
        }
        return super.fling(velocityX, velocityY);
    }

    private boolean dispatchScroll(MotionEvent event, boolean header) {
        // Only the synchronous fling from an ordinary touch release gets a boost. Pickers,
        // mouse/pen input, accessibility actions and explicit navigation keep native speeds.
        boolean release = event.getActionMasked() == MotionEvent.ACTION_UP
                && presentationEnabled && getScrollState() == SCROLL_STATE_DRAGGING
                && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                && event.getToolType(0) != MotionEvent.TOOL_TYPE_STYLUS
                && event.getToolType(0) != MotionEvent.TOOL_TYPE_ERASER;
        fingerRelease = release;
        try {
            return header ? super.onTouchEvent(event) : super.dispatchTouchEvent(event);
        } finally {
            fingerRelease = false;
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            pinchCaptured = false;
            if (deferredLocate != null) stopScroll();
            secondaryDown = event.isFromSource(InputDevice.SOURCE_MOUSE)
                    && event.isButtonPressed(MotionEvent.BUTTON_SECONDARY) && openAt(event);
        }
        if (secondaryDown) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) secondaryDown = false;
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            // The handle is drawn above headings too. Give it the same hit area on every row.
            if (touchOverlay != null && touchOverlay.onTouch(event)) {
                groupTouch = false;
                pressedGroup = null;
                return true;
            }
            MediaRecyclerAdapter.HeaderHolder header = groupAction == null ? null : groupHeaderAt(event);
            if (header != null && recyclerAdapter.isGroupReviewActive()
                    && header.header.quickActionAt(event.getX() - header.header.getX())) {
                header = null;
            }
            groupTouch = header != null && header.groupKey != null;
            pressedGroup = groupTouch ? header.groupKey : null;
        }
        if (groupTouch) {
            dispatchScroll(event, true);
            if (groupGestures != null) groupGestures.onTouchEvent(event);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                groupTouch = false;
                pressedGroup = null;
            }
            return true;
        }
        boolean dragActive = dragSelecting || (dragSelectHandler != null && dragSelectHandler.isActive());
        boolean overlayDragging = touchOverlay != null && touchOverlay.isDragging();
        if (pinchCaptured || (event.getPointerCount() >= 2 && !dragActive && !overlayDragging)) {
            pinchDetector.onTouchEvent(event);
            if (pinching && !pinchCaptured) {
                // Cancel the child once. Never feed the remaining finger back to the velocity tracker.
                pinchCaptured = true;
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
            }
            if (pinchCaptured) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    pinchCaptured = false;
                    pinching = false;
                    scheduleDetails();
                }
                return true;
            }
        }
        if (action != MotionEvent.ACTION_DOWN && touchOverlay != null && touchOverlay.onTouch(event)) {
            if (adaptiveThumbnails) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) scheduleDetails();
                else if (!overlayDragging && touchOverlay.isDragging()) pauseDetails(false);
            }
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            dragCancelDispatched = false;
        }
        if (dragSelectHandler != null && dragSelectHandler.onTouch(event)) {
            if (!dragCancelDispatched) {
                dragCancelDispatched = true;
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                scheduleDetails();
                dragCancelDispatched = false;
            }
            return true;
        }
        dragCancelDispatched = false;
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
                scheduleDetails();
                return true;
            }
        }
        return dispatchScroll(event, false);
    }

    private final class PrefetchScrollListener extends OnScrollListener {
        @Override
        public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
            if (dy != 0) PerformanceBudget.interaction();
            // PagedGrid owns directional lookahead while attached.
            if (pagedHost != null || dy == 0 || media == null || media.getCount() == 0) return;
            if (touchOverlay != null && touchOverlay.isDragging()) return;
            int lookahead = estimatedColumns() * PerformanceBudget.prefetchRows();
            if (gallery != null || masonry != null) lookahead = Math.min(18, lookahead);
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
                prefetchMediaRange(start, end);
            }
        }
    }

    private final class GridSpacingDecoration extends ItemDecoration {
        @Override
        public void getItemOffsets(@NonNull Rect outRect, @NonNull View view,
                                   @NonNull RecyclerView parent, @NonNull State state) {
            if (masonry != null) {
                // The independent columns include spacing in their measured bounds.
                outRect.setEmpty();
                return;
            }
            int pos = parent.getChildAdapterPosition(view);
            if (pos == NO_POSITION || pos >= recyclerAdapter.getItemCount()) return;
            int gap = effectiveGapPx();
            int type = recyclerAdapter.getItemViewType(pos);
            if (type == MediaRecyclerAdapter.TYPE_HEADER || type == MediaRecyclerAdapter.TYPE_PREFIX) {
                outRect.set(0, 0, 0, gap);
                return;
            }
            if (gallery != null) {
                int end = gallery.endInset(pos);
                if (getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) outRect.set(end, 0, 0, gap);
                else outRect.set(0, 0, end, gap);
                return;
            }
            if (gap == 0) {
                outRect.set(0, 0, 0, 0);
                return;
            }
            ViewGroup.LayoutParams rawLp = view.getLayoutParams();
            int spanIndex = rawLp instanceof GridLayoutManager.LayoutParams
                    ? ((GridLayoutManager.LayoutParams) rawLp).getSpanIndex() : 0;
            int left = spanIndex * gap / Math.max(1, columns);
            int right = gap - (spanIndex + 1) * gap / Math.max(1, columns);
            outRect.set(left, 0, right, gap);
        }
    }
}
