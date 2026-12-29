package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Rect;
import android.view.*;
import android.widget.*;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.*;
import java.util.function.*;

/** Album collection browsing with 2-phase stale-while-revalidate and RecyclerView partial updates. */
final class AlbumBrowser extends LinearLayout {
    private static final int INITIAL_STALE_BATCH = 16;

    final Activity activity;
    final RecyclerView grid;
    final AlbumAdapter adapter;
    final TextView empty;
    final Runnable create, smart;
    String text;
    MediaBrowseUi header;
    volatile int generation;
    private volatile boolean showHidden = com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp();
    boolean disposed;
    AlbumSelection selection;
    RecyclerSelectionDrag<Long> selectionDrag;

    static final java.util.concurrent.ExecutorService coverWorker = TaskUi.albumReadWorker;

    private List<Models.Album> catalog = Collections.emptyList();
    private Map<Long, Models.Album> definitionMap = Collections.emptyMap();
    private AlbumRepository.Aggregates aggregates = new AlbumRepository.Aggregates();
    private int catalogGeneration;
    private final Set<Long> requestedCovers = new HashSet<>();
    private final Set<Long> requestedStats = new HashSet<>();
    private boolean settling;
    private boolean resortScheduled;
    private int inFlight;
    private boolean countOrder;
    private final ArrayDeque<Models.Album> pendingCounts = new ArrayDeque<>();
    private int lastPrefetchStart = -1;
    private int lastPrefetchEnd = -1;
    private final Runnable resortVisible = this::performDeferredResort;

    AlbumBrowser(Activity a, String text, Consumer<Models.Album> open, Runnable create, Runnable smart) {
        super(a);
        activity = a;
        this.text = text;
        this.create = create;
        this.smart = smart;

        PullScanLayout area = new PullScanLayout(a);
        grid = new RecyclerView(a);
        grid.setClipToPadding(false);
        grid.setHasFixedSize(true);
        grid.setItemViewCacheSize(12);
        if (grid.getItemAnimator() instanceof DefaultItemAnimator) {
            ((DefaultItemAnimator) grid.getItemAnimator()).setSupportsChangeAnimations(false);
        }
        int spacing = Ui.dp(a, 2);
        grid.addItemDecoration(new SpacingDecoration(spacing));

        adapter = new AlbumAdapter(a, AppDatabase.get(a));
        adapter.requestCover = this::requestCover;
        adapter.requestStats = this::requestStats;
        adapter.onClick = album -> {
            if (selection != null && selection.active()) {
                selection.toggle(album);
                if (selectionDrag != null) selectionDrag.tapped(album.id);
            } else {
                open.accept(album);
            }
        };
        adapter.onLongClick = album -> {
            if (selection != null) {
                selection.toggle(album);
                if (selectionDrag != null) selectionDrag.tapped(album.id);
            }
        };
        adapter.onLongClickPosition = position -> {
            if (selection == null || selectionDrag == null || position < 0 || position >= adapter.getCount()) return false;
            selectionDrag.begin(position);
            return true;
        };
        CategoryView.ALBUMS.configure(grid);
        grid.setAdapter(adapter);
        selectionDrag = new RecyclerSelectionDrag<>(grid, new RecyclerSelectionDrag.Host<>() {
            @Override public int itemCount() { return adapter.getCount(); }
            @Override public Long itemKeyAt(int position) { return adapter.getItem(position).id; }
            @Override public boolean isSelectionMode() { return selection != null && selection.active(); }
            @Override public Set<Long> selectedKeys() { return selection != null ? selection.selected : Collections.emptySet(); }
            @Override public void enterSelectionMode() { if (selection != null) selection.enterSelectionMode(); }
            @Override public void onSelectionUpdated() { if (selection != null) selection.onSelectionUpdated(); }
            @Override public void exitSelectionMode() { if (selection != null) selection.cancel(); }
        });
        EdgeFastScroll.attach(grid, position -> {
            if (position < 0 || position >= adapter.getCount()) return "";
            Models.Album item = adapter.getItem(position);
            return item == null || item.name == null ? "" : item.name;
        }, this::dispatchVisiblePending);
        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                settling = newState != RecyclerView.SCROLL_STATE_IDLE;
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    dispatchVisiblePending();
                    if (countOrder) drainCountBatch(catalogGeneration);
                }
            }

            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (dy == 0 || disposed || catalogGeneration != generation) return;
                prefetchAhead(dy > 0);
            }
        });

        area.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        empty = Ui.muted(a, "");
        empty.setGravity(Gravity.CENTER);
        Ui.themeText(empty, android.graphics.Color.TRANSPARENT);
        area.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        if (a instanceof BaseGalleryActivity) {
            area.bind((BaseGalleryActivity) a, grid, () -> selection != null && selection.active());
        }
        addView(area, new LayoutParams(-1, -1));
        reload();
    }

    int columnCount() {
        RecyclerView.LayoutManager lm = grid.getLayoutManager();
        return lm instanceof GridLayoutManager ? ((GridLayoutManager) lm).getSpanCount() : 1;
    }

    void attachHeader(TextView title, boolean expanded) {
        header = new MediaBrowseUi(activity, title, activity.findViewById(R.id.btnSearch), text, expanded,
                R.string.studio_albums_hint, R.string.studio_albums_desc, value -> {
            text = value;
            filterRows();
            if (adapter.getCount() > 0) grid.scrollToPosition(0);
        });
        selection = new AlbumSelection(activity, title, adapter::refreshSelection, this::reload);
        if (selectionDrag != null) {
            selection.setOnExitSelection(selectionDrag::resetAnchor);
            selection.setOnResetAnchor(selectionDrag::resetAnchor);
        }
        adapter.selection = selection;
    }

    void search() {
        header.toggle();
    }

    void reload() {
        boolean visibility = com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp();
        int token = ++generation;
        if (showHidden && !visibility) {
            catalog = Collections.emptyList();
            filterRows();
        }
        showHidden = visibility;
        resetPrefetchWindow();
        removeCallbacks(resortVisible);
        resortScheduled = false;
        requestedCovers.clear();
        requestedStats.clear();
        pendingCounts.clear();
        inFlight = 0;
        countOrder = isCountSorted();
        aggregates = new AlbumRepository.Aggregates();
        int mode = CategoryView.ALBUMS.configure(grid);
        adapter.presentation(mode, columnCount());

        // Phase 1: fast definitions + persistent cache hit on interactionWorker (never blocked by scans/XMP)
        TaskUi.interactionWorker.execute(() -> {
            if (!current(token)) return;
            try {
                AppDatabase db = AppDatabase.get(activity);
                List<Models.Album> defs = db.getAlbumDefinitions(true);
                if (!current(token)) return;
                Map<Long, Models.Album> defMap;
                if (defs.stream().anyMatch(item -> item.statsStale)) {
                    defMap = new HashMap<>(defs.size() * 2);
                    for (Models.Album item : defs) defMap.put(item.id, item);
                } else {
                    defMap = Collections.emptyMap();
                }
                List<Models.Album> rows = Models.flattenAlbums(defs);
                CategoryOrder.albums(activity, rows);
                activity.runOnUiThread(() -> {
                    if (!current(token)) return;
                    catalog = rows;
                    definitionMap = defMap;
                    catalogGeneration = token;
                    filterRows();
                    dispatchInitialStaleStats(token);
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    if (current(token)) Ui.toast(activity, SidecarManager.message(error));
                });
            }
        });
    }

    private void dispatchInitialStaleStats(int token) {
        if (countOrder) {
            for (Models.Album item : catalog) if (item.smart && item.statsStale) pendingCounts.add(item);
            drainCountBatch(token);
            return;
        }
        int dispatched = 0;
        int total = adapter.getCount();
        for (int i = 0; i < total && dispatched < INITIAL_STALE_BATCH; i++) {
            Models.Album album = adapter.getItem(i);
            if (album.smart && album.statsStale) {
                requestStatsInternal(album, token);
                dispatched++;
            }
        }
    }

    // Count sorting is the only mode that needs off-screen results. Yield between
    // batches so a gesture or a newer catalog can stop the background work.
    private void drainCountBatch(int token) {
        if (settling || !current(token) || !countOrder || inFlight > 0) return;
        while (!pendingCounts.isEmpty() && inFlight < INITIAL_STALE_BATCH)
            requestStatsInternal(pendingCounts.removeFirst(), token);
        if (inFlight == 0 && resortScheduled) {
            removeCallbacks(resortVisible);
            postDelayed(resortVisible, 120);
        }
    }

    private void dispatchVisiblePending() {
        if (disposed || catalogGeneration != generation) return;
        RecyclerView.LayoutManager lm = grid.getLayoutManager();
        if (!(lm instanceof GridLayoutManager)) return;
        GridLayoutManager glm = (GridLayoutManager) lm;
        int firstRaw = glm.findFirstVisibleItemPosition();
        int lastRaw = glm.findLastVisibleItemPosition();
        if (firstRaw == RecyclerView.NO_POSITION || lastRaw < firstRaw) return;
        int first = Math.max(0, firstRaw);
        int last = Math.min(adapter.getCount() - 1, lastRaw);
        for (int i = first; i <= last; i++) {
            Models.Album album = adapter.getItem(i);
            if (album.smart && album.statsStale) {
                requestStatsInternal(album, catalogGeneration);
            } else if (!album.statsStale && album.coverUri == null) {
                requestCover(album);
            }
        }
        if (!settling) {
            int prefetchStart = last + 1;
            int prefetchEnd = Math.min(adapter.getCount() - 1, last + columnCount() * 2);
            if (prefetchStart <= prefetchEnd) {
                int coverSize = CoverCards.coverSizeBucket(
                        CoverCards.cardHeight(activity, grid, adapter.mode, columnCount()));
                ThumbnailLoader loader = ThumbnailLoader.get(activity);
                for (int i = prefetchStart; i <= prefetchEnd; i++) {
                    Models.Album album = adapter.getItem(i);
                    if (album != null && album.coverUri != null) {
                        loader.prefetchUri(album.coverUri, coverSize);
                    }
                }
            }
        }
    }

    private void requestStats(Models.Album album) {
        if (settling) return;
        requestStatsInternal(album, catalogGeneration);
    }

    private void requestStatsInternal(Models.Album album, int token) {
        if (disposed || album == null || !album.smart || !album.statsStale
                || generation != token || !requestedStats.add(album.id)) {
            return;
        }
        Map<Long, Models.Album> sharedDefs = definitionMap;
        AlbumRepository.Aggregates sharedAggregates = aggregates;
        inFlight++;
        TaskUi.albumReadWorker.execute(() -> {
            if (!current(token)) return;
            AlbumRepository.RefreshResult result;
            try {
                result = AlbumRepository.refreshSmartAlbum(AppDatabase.get(activity), album, sharedDefs, sharedAggregates);
            } catch (Exception error) {
                android.util.Log.w("AlbumBrowser", "Cannot refresh smart album stats", error);
                result = new AlbumRepository.RefreshResult(0, 0, null, true, "加载失败");
            }
            AlbumRepository.RefreshResult res = result;
            activity.runOnUiThread(() -> {
                if (!current(token)) return;
                inFlight--;
                boolean coverChanged = res.coverComputed && !Objects.equals(album.coverUri, res.coverUri);
                album.count = res.count;
                album.modified = res.modified;
                if (res.coverComputed) album.coverUri = res.coverUri;
                album.statsStale = false;
                album.statsProblem = res.problem;
                adapter.notifyAlbumUpdated(album.id, true, coverChanged);
                if (countOrder) {
                    resortScheduled = true;
                    drainCountBatch(token);
                }
            });
        });
    }

    private boolean isCountSorted() {
        return "count".equals(activity.getSharedPreferences("display", 0).getString("albumSort", "name"));
    }

    private void performDeferredResort() {
        if (!current(catalogGeneration) || settling || inFlight != 0 || !pendingCounts.isEmpty()) return;
        resortScheduled = false;
        GridLayoutManager layout = (GridLayoutManager) grid.getLayoutManager();
        int first = layout == null ? -1 : layout.findFirstVisibleItemPosition();
        View anchor = first >= 0 && first < adapter.getCount() ? layout.findViewByPosition(first) : null;
        int top = anchor == null ? 0 : layout.getDecoratedTop(anchor) - grid.getPaddingTop();
        long keep = anchor != null && (first > 0 || top < 0) ? adapter.getItemId(first) : -1;
        CategoryOrder.albums(activity, catalog);
        filterRows();
        if (layout == null || first < 0) return;
        if (keep < 0) layout.scrollToPositionWithOffset(0, 0);
        else for (int i = 0; i < adapter.getCount(); i++) {
            if (adapter.getItemId(i) == keep) { layout.scrollToPositionWithOffset(i, top); break; }
        }
    }

    private void requestCover(Models.Album album) {
        int token = catalogGeneration;
        if (settling || disposed || generation != token || album == null || album.statsStale || album.coverUri != null
                || (album.count == 0 && (album.smart || album.coverMediaId == 0)) || !requestedCovers.add(album.id)) {
            return;
        }
        coverWorker.execute(() -> {
            if (!current(token)) return;
            try {
                AppDatabase db = AppDatabase.get(activity);
                String cover = db.getAlbumCoverUri(album);
                if (cover == null) return;
                activity.runOnUiThread(() -> {
                    if (!current(token)) return;
                    if (!Objects.equals(album.coverUri, cover)) {
                        album.coverUri = cover;
                        adapter.notifyAlbumUpdated(album.id, false, true);
                    }
                });
            } catch (Exception error) {
                android.util.Log.w("AlbumBrowser", "Cannot read album cover", error);
            }
        });
    }

    private boolean current(int token) {
        return !disposed && token == generation && !activity.isFinishing()
                && showHidden == com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp();
    }

    private void filterRows() {
        resetPrefetchWindow();
        String query = text.trim().toLowerCase(Locale.ROOT);
        List<Models.Album> rows = new ArrayList<>();
        for (Models.Album album : catalog) {
            if (query.isEmpty() ? album.parentId == null : album.name.toLowerCase(Locale.ROOT).contains(query)) {
                rows.add(album);
            }
        }
        adapter.setItems(rows);
        if (selection != null) selection.rows(rows);
        empty.setText("没有找到匹配的相册");
        empty.setVisibility(rows.isEmpty() && !query.isEmpty() ? VISIBLE : GONE);
        grid.setVisibility(rows.isEmpty() ? GONE : VISIBLE);
        if (!rows.isEmpty()) {
            post(this::dispatchVisiblePending);
        }
    }

    private void resetPrefetchWindow() {
        lastPrefetchStart = -1;
        lastPrefetchEnd = -1;
    }

    void prefetchAhead(boolean downward) {
        int total = adapter.getCount();
        if (total <= 0) return;
        RecyclerView.LayoutManager lm = grid.getLayoutManager();
        if (!(lm instanceof GridLayoutManager)) return;
        GridLayoutManager glm = (GridLayoutManager) lm;
        int first = glm.findFirstVisibleItemPosition();
        int last = glm.findLastVisibleItemPosition();
        if (first == RecyclerView.NO_POSITION || last < first) return;
        int cols = Math.max(1, columnCount());
        int ahead = cols * 3;
        int start = downward ? (last + 1) : Math.max(0, first - ahead);
        int end = downward ? Math.min(total, last + 1 + ahead) : first;
        if (start >= end) return;
        if (start == lastPrefetchStart && end == lastPrefetchEnd) return;
        lastPrefetchStart = start;
        lastPrefetchEnd = end;
        int coverSize = CoverCards.coverSizeBucket(
                CoverCards.cardHeight(activity, grid, adapter.mode, cols));
        ThumbnailLoader loader = ThumbnailLoader.get(activity);
        for (int i = start; i < end; i++) {
            Models.Album album = adapter.getItem(i);
            if (album != null && album.coverUri != null) {
                loader.prefetchUri(album.coverUri, coverSize);
            }
        }
    }

    PopupWindow sort() {
        return ToolbarChoices.sort(activity, activity.findViewById(R.id.btnSort), "album",
                new String[]{"name", "created", "count"},
                new String[]{"名称", "创建时间", "媒体文件数量"}, true, this::reload);
    }

    PopupWindow presentation() {
        return CategoryView.ALBUMS.show(activity, activity.findViewById(R.id.topBadge), this::reload);
    }

    PopupMenu createMenu() {
        PopupMenu menu = new PopupMenu(activity, activity.findViewById(R.id.btnAlbumAdd));
        menu.getMenu().add(0, 0, 0, "新建普通相册");
        menu.getMenu().add(0, 1, 1, "新建智能相册");
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 0) create.run();
            else smart.run();
            return true;
        });
        menu.show();
        return menu;
    }

    PopupMenu more() {
        PopupMenu popup = new PopupMenu(activity, activity.findViewById(R.id.topBadge));
        Menu menu = popup.getMenu();
        menu.setGroupDividerEnabled(true);
        menu.add(1, 10, 0, "更改视图").setOnMenuItemClickListener(item -> { presentation(); return true; });
        menu.add(2, 2, 10, "备份相册").setOnMenuItemClickListener(item -> { archive("export"); return true; });
        menu.add(2, 4, 11, "还原相册").setOnMenuItemClickListener(item -> { archive("restore"); return true; });
        popup.show();
        return popup;
    }

    private void archive(String action) {
        activity.startActivity(new Intent(activity, AlbumArchiveActivity.class).putExtra("action", action));
    }

    @Override
    protected void onDetachedFromWindow() {
        disposed = true;
        generation++;
        removeCallbacks(resortVisible);
        super.onDetachedFromWindow();
    }

    private static final class SpacingDecoration extends RecyclerView.ItemDecoration {
        private final int space;

        SpacingDecoration(int space) {
            this.space = space;
        }

        @Override
        public void getItemOffsets(@NonNull Rect outRect, @NonNull View view,
                                   @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
            int pos = parent.getChildAdapterPosition(view);
            if (pos == RecyclerView.NO_POSITION) return;
            int spanCount = 1;
            RecyclerView.LayoutManager lm = parent.getLayoutManager();
            if (lm instanceof GridLayoutManager) spanCount = ((GridLayoutManager) lm).getSpanCount();
            if (spanCount <= 1) {
                outRect.set(0, pos == 0 ? 0 : space, 0, 0);
                return;
            }
            int col = pos % spanCount;
            outRect.left = col * space / spanCount;
            outRect.right = space - (col + 1) * space / spanCount;
            outRect.top = pos >= spanCount ? space : 0;
            outRect.bottom = 0;
        }
    }
}
