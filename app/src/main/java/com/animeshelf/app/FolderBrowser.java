package com.animeshelf.app;

import android.app.*;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Folder browsing view with RecyclerView, persistent stats cache, scoped batch covers, and debounced search. */
public final class FolderBrowser extends LinearLayout {
    static final long SEARCH_DEBOUNCE_MS = 60L;
    private static final int MAX_PENDING_COVERS = 32;

    static final ExecutorService catalogWorker = TaskUi.interactionWorker;
    static final ExecutorService filterWorker = TaskUi.serial("FolderFiltering");
    static final ExecutorService coverWorker = TaskUi.albumReadWorker;

    final Activity activity;
    final boolean nested;
    final RecyclerView grid;
    final FolderAdapter adapter;
    final TextView empty;
    volatile int generation;
    private volatile int filterGeneration;
    private int catalogGeneration;
    boolean disposed;
    String text = "";
    private String coverSortKey = "";
    private boolean settling, searchDebouncePending, pendingScrollReset, coverFlushScheduled;
    private boolean hasSavedScroll;
    private int savedScrollPosition;
    private int savedScrollOffset;
    private int lastPrefetchStart = -1;
    private int lastPrefetchEnd = -1;

    private final Consumer<Models.FolderNode> folderPicked;
    private List<Models.FolderNode> catalog = Collections.emptyList();
    private Map<String, Models.FolderNode> catalogByPath = Collections.emptyMap();
    private final Set<String> requestedCovers = new HashSet<>();
    private final LinkedHashSet<String> pendingCoverPaths = new LinkedHashSet<>();
    private final Handler debounceHandler = new Handler(Looper.getMainLooper());
    private final Runnable runDebouncedSearch = () -> {
        searchDebouncePending = false;
        if (!disposed) filterRows(true, false);
    };
    private final Runnable flushCoverBatch = this::dispatchPendingCovers;

    MediaBrowseUi header;
    FolderSelection selection;
    RecyclerSelectionDrag<String> selectionDrag;

    public FolderBrowser(Activity a, boolean tree) {
        this(a, tree, "");
    }

    public FolderBrowser(Activity a, boolean tree, String initialSearch) {
        this(a, tree, initialSearch, null);
    }

    public FolderBrowser(Activity a, boolean tree, String initialSearch, Consumer<Models.FolderNode> folderPicked) {
        super(a);
        this.folderPicked = folderPicked;
        text = initialSearch == null ? "" : initialSearch;
        activity = a;
        nested = tree;
        setOrientation(VERTICAL);

        PullScanLayout frame = new PullScanLayout(a);
        grid = new RecyclerView(a);
        grid.setClipToPadding(false);
        grid.setHasFixedSize(true);
        grid.setItemViewCacheSize(12);
        if (grid.getItemAnimator() instanceof DefaultItemAnimator) {
            ((DefaultItemAnimator) grid.getItemAnimator()).setSupportsChangeAnimations(false);
        }
        grid.addItemDecoration(new SpacingDecoration(Ui.dp(a, 2)));

        adapter = new FolderAdapter(a);
        adapter.requestCover = this::requestCover;
        adapter.onClick = this::onItemClick;
        adapter.onLongClick = folderPicked != null ? null : this::onItemLongClick;
        adapter.onLongClickPosition = folderPicked != null ? null : this::onItemLongClickPosition;
        CategoryView.FOLDERS.configure(grid);
        grid.setAdapter(adapter);
        if (folderPicked == null) {
            selectionDrag = new RecyclerSelectionDrag<>(grid, new RecyclerSelectionDrag.Host<>() {
                @Override public int itemCount() { return adapter.getCount(); }
                @Override public String itemKeyAt(int position) { return adapter.getItem(position).path; }
                @Override public boolean isSelectionMode() { return selection != null && selection.active(); }
                @Override public Set<String> selectedKeys() { return selection != null ? selection.selected : Collections.emptySet(); }
                @Override public void enterSelectionMode() { if (selection != null) selection.enterSelectionMode(); }
                @Override public void onSelectionUpdated() { if (selection != null) selection.onSelectionUpdated(); }
                @Override public void exitSelectionMode() { if (selection != null) selection.cancel(); }
            });
        }
        EdgeFastScroll.attach(grid, position -> {
            if (position < 0 || position >= adapter.getCount()) return "";
            Models.FolderNode f = adapter.getItem(position);
            return f == null || f.name == null ? "" : f.name;
        }, this::dispatchVisibleCovers);
        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                settling = newState == RecyclerView.SCROLL_STATE_SETTLING;
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    dispatchVisibleCovers();
                }
            }

            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (dy == 0 || disposed || catalogGeneration != generation) return;
                prefetchAhead(dy > 0);
            }
        });

        frame.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        empty = Ui.muted(a, "还没有文件夹\n从左上角菜单扫描手机图库");
        empty.setGravity(Gravity.CENTER);
        Ui.themeText(empty, android.graphics.Color.TRANSPARENT);
        frame.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        if (a instanceof BaseGalleryActivity) {
            frame.bind((BaseGalleryActivity) a, grid, () -> selection != null && selection.active());
        }
        addView(frame, new LayoutParams(-1, 0, 1));
        if (nested) {
            TextView location = SettingsUi.note(a, "存储");
            location.setTextColor(android.graphics.Color.WHITE);
            int surface = GalleryPalette.toolbar(a);
            Ui.themePanel(location, surface);
            Ui.themeText(location, surface);
            location.setOnClickListener(v -> reload());
            addView(location);
        }
        reload();
    }

    int columnCount() {
        RecyclerView.LayoutManager lm = grid.getLayoutManager();
        return lm instanceof GridLayoutManager ? ((GridLayoutManager) lm).getSpanCount() : 1;
    }

    private void onItemClick(Models.FolderNode folder) {
        if (folder == null) return;
        if (folderPicked != null) {
            folderPicked.accept(folder);
            return;
        }
        if (selection != null && selection.active()) {
            selection.toggle(folder);
            if (selectionDrag != null) selectionDrag.tapped(folder.path);
            return;
        }
        activity.startActivity(new Intent(activity, GalleryActivity.class)
                .putExtra("mode", "folder")
                .putExtra("folderPath", folder.path)
                .putExtra(GalleryActivity.NESTED_FOLDER, nested)
                .putExtra("title", folder.name));
    }

    private boolean onItemLongClick(Models.FolderNode folder) {
        if (selection == null || folder == null) return false;
        selection.toggle(folder);
        if (selectionDrag != null) selectionDrag.tapped(folder.path);
        return true;
    }

    private boolean onItemLongClickPosition(int position) {
        if (selection == null || selectionDrag == null || position < 0 || position >= adapter.getCount()) return false;
        selectionDrag.begin(position);
        return true;
    }

    public static List<Models.FolderNode> flat(List<Models.FolderNode> roots) {
        List<Models.FolderNode> out = new ArrayList<>();
        collectFlat(roots, out);
        return out;
    }

    private static void collectFlat(List<Models.FolderNode> nodes, List<Models.FolderNode> out) {
        for (int i = 0, n = nodes.size(); i < n; i++) {
            Models.FolderNode node = nodes.get(i);
            if (node.directCount > 0) out.add(node);
            if (!node.children.isEmpty()) collectFlat(node.children, out);
        }
    }

    static List<Models.FolderNode> orderedFlat(android.content.Context context, List<Models.FolderNode> tree) {
        List<Models.FolderNode> rows = flat(tree);
        CategoryOrder.flatFolders(context, rows);
        return rows;
    }

    public void reload() {
        if (disposed) return;
        int token = ++generation;
        resetPrefetchWindow();
        updatePresentation();
        adapter.onLongClick = folderPicked != null ? null : this::onItemLongClick;

        catalogWorker.execute(() -> {
            if (generation != token) return;
            try {
                AppDatabase db = AppDatabase.get(activity);
                List<Models.FolderNode> tree = db.getFolderTreeDefinitions(folderPicked != null);
                List<Models.FolderNode> rows = nested ? tree : orderedFlat(activity, tree);
                if (nested) CategoryOrder.storageRoots(activity, db, rows);
                String sortKey = CategoryCovers.folderSortKey(activity, db);
                Map<String, Models.FolderNode> byPath = new HashMap<>(rows.size() * 2 + 4);
                for (int i = 0, n = rows.size(); i < n; i++) {
                    Models.FolderNode row = rows.get(i);
                    byPath.put(row.path, row);
                }
                activity.runOnUiThread(() -> {
                    if (!current(token)) return;
                    catalog = rows;
                    catalogByPath = byPath;
                    catalogGeneration = token;
                    coverSortKey = sortKey;
                    requestedCovers.clear();
                    pendingCoverPaths.clear();
                    filterRows(false, false);
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    if (current(token)) Ui.toast(activity, SidecarManager.message(error));
                });
            }
        });
    }

    private void updatePresentation() {
        int mode = CategoryView.FOLDERS.configure(grid);
        adapter.presentation(mode, nested, columnCount());
    }

    private boolean current(int token) {
        return !disposed && token == generation && !activity.isFinishing();
    }

    private void captureScrollPosition() {
        RecyclerView.LayoutManager lm = grid.getLayoutManager();
        if (lm instanceof GridLayoutManager) {
            GridLayoutManager glm = (GridLayoutManager) lm;
            int first = glm.findFirstVisibleItemPosition();
            if (first != RecyclerView.NO_POSITION) {
                View firstView = glm.findViewByPosition(first);
                savedScrollPosition = first;
                savedScrollOffset = firstView != null ? firstView.getTop() - grid.getPaddingTop() : 0;
                hasSavedScroll = true;
            }
        }
    }

    private void restoreScrollPosition() {
        if (!hasSavedScroll) return;
        hasSavedScroll = false;
        RecyclerView.LayoutManager lm = grid.getLayoutManager();
        if (lm instanceof GridLayoutManager && adapter.getCount() > 0) {
            int clamped = Math.max(0, Math.min(savedScrollPosition, adapter.getCount() - 1));
            ((GridLayoutManager) lm).scrollToPositionWithOffset(clamped, savedScrollOffset);
        }
    }

    private void filterRows(boolean resetScroll, boolean restoreSavedScroll) {
        int request = ++filterGeneration;
        pendingScrollReset |= resetScroll;
        resetPrefetchWindow();
        String query = text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
        List<Models.FolderNode> snapshot = catalog;
        if (query.isEmpty()) {
            showRows(snapshot, "", restoreSavedScroll);
            return;
        }
        filterWorker.execute(() -> {
            if (request != filterGeneration) return;
            List<Models.FolderNode> filtered = searchFolders(snapshot, query, nested);
            activity.runOnUiThread(() -> {
                if (disposed || request != filterGeneration || activity.isFinishing()) return;
                showRows(filtered, query, restoreSavedScroll);
            });
        });
    }

    private void showRows(List<Models.FolderNode> rows, String query, boolean restoreSavedScroll) {
        resetPrefetchWindow();
        adapter.setItems(rows);
        if (selection != null) selection.rows(rows);
        empty.setText(query.isEmpty() && folderPicked != null
                ? "图库里还没有可选图片"
                : "没有找到匹配的文件夹\n点搜索图标更改条件");
        grid.setVisibility(rows.isEmpty() ? GONE : VISIBLE);
        empty.setVisibility(rows.isEmpty() && (!query.isEmpty() || folderPicked != null) ? VISIBLE : GONE);
        if (restoreSavedScroll) {
            restoreScrollPosition();
        } else if (pendingScrollReset && !rows.isEmpty()) {
            grid.scrollToPosition(0);
        }
        pendingScrollReset = false;
        if (!searchDebouncePending && !rows.isEmpty()) {
            post(this::dispatchVisibleCovers);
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
            Models.FolderNode f = adapter.getItem(i);
            if (f != null && f.coverUri != null) {
                loader.prefetchUri(f.coverUri, coverSize);
            }
        }
    }

    static List<Models.FolderNode> searchFolders(List<Models.FolderNode> catalog, String query, boolean nested) {
        if (catalog == null || catalog.isEmpty()) return Collections.emptyList();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return new ArrayList<>(catalog);
        List<Models.FolderNode> exactOrPrefix = new ArrayList<>();
        List<Models.FolderNode> nameContains = new ArrayList<>();
        List<Models.FolderNode> pathOrChild = new ArrayList<>();
        for (int i = 0, n = catalog.size(); i < n; i++) {
            Models.FolderNode folder = catalog.get(i);
            int rank = matchRank(folder, q, nested);
            if (rank == 0) exactOrPrefix.add(folder);
            else if (rank == 1) nameContains.add(folder);
            else if (rank == 2) pathOrChild.add(folder);
        }
        List<Models.FolderNode> result = new ArrayList<>(
                exactOrPrefix.size() + nameContains.size() + pathOrChild.size());
        result.addAll(exactOrPrefix);
        result.addAll(nameContains);
        result.addAll(pathOrChild);
        return result;
    }

    private static int matchRank(Models.FolderNode f, String queryLower, boolean nested) {
        String nameLower = f.nameLower();
        int nameIdx = nameLower.indexOf(queryLower);
        if (nameIdx == 0) return 0;
        if (nameIdx > 0) return 1;
        if (f.pathLower().contains(queryLower)) return 2;
        if (nested) {
            List<Models.FolderNode> children = f.children;
            for (int i = 0, n = children.size(); i < n; i++) {
                if (matchesLower(children.get(i), queryLower, true)) return 2;
            }
        }
        return -1;
    }

    static boolean matches(Models.FolderNode f, String search, boolean nested) {
        if (search == null || search.isEmpty()) return true;
        return matchesLower(f, search.toLowerCase(Locale.ROOT), nested);
    }

    private static boolean matchesLower(Models.FolderNode f, String queryLower, boolean nested) {
        if (f.nameLower().contains(queryLower) || f.pathLower().contains(queryLower)) return true;
        if (nested) {
            List<Models.FolderNode> children = f.children;
            for (int i = 0, n = children.size(); i < n; i++) {
                if (matchesLower(children.get(i), queryLower, true)) return true;
            }
        }
        return false;
    }

    private void requestCover(Models.FolderNode folder) {
        int token = catalogGeneration;
        if (disposed || settling || searchDebouncePending || token != generation
                || folder == null || folder.coverUri != null || requestedCovers.contains(folder.path)) {
            return;
        }
        if (folder.directCount <= 0 && !(nested && folder.totalCount > 0) && !folder.path.endsWith("|")) {
            return;
        }
        pendingCoverPaths.add(folder.path);
        if (!coverFlushScheduled) {
            coverFlushScheduled = true;
            post(flushCoverBatch);
        }
    }

    void dispatchVisibleCovers() {
        if (disposed || settling || searchDebouncePending || catalogGeneration != generation) return;
        RecyclerView.LayoutManager lm = grid.getLayoutManager();
        if (lm instanceof GridLayoutManager) {
            GridLayoutManager glm = (GridLayoutManager) lm;
            int first = glm.findFirstVisibleItemPosition();
            int last = glm.findLastVisibleItemPosition();
            if (first != RecyclerView.NO_POSITION && last >= first) {
                int end = Math.min(adapter.getCount() - 1, last);
                for (int i = Math.max(0, first); i <= end; i++) {
                    Models.FolderNode f = adapter.getItem(i);
                    if (f.coverUri == null && !requestedCovers.contains(f.path)) {
                        pendingCoverPaths.add(f.path);
                    }
                }
                int prefetchStart = end + 1;
                int prefetchEnd = Math.min(adapter.getCount() - 1, end + columnCount() * 2);
                if (prefetchStart <= prefetchEnd) {
                    int coverSize = CoverCards.coverSizeBucket(
                            CoverCards.cardHeight(activity, grid, adapter.mode, columnCount()));
                    ThumbnailLoader loader = ThumbnailLoader.get(activity);
                    for (int i = prefetchStart; i <= prefetchEnd; i++) {
                        Models.FolderNode f = adapter.getItem(i);
                        if (f != null && f.coverUri != null) {
                            loader.prefetchUri(f.coverUri, coverSize);
                        }
                    }
                }
            }
        }
        dispatchPendingCovers();
    }

    private void dispatchPendingCovers() {
        coverFlushScheduled = false;
        int token = catalogGeneration;
        if (disposed || settling || searchDebouncePending || token != generation || pendingCoverPaths.isEmpty()) {
            pendingCoverPaths.clear();
            return;
        }

        List<Models.FolderNode> prioritized = new ArrayList<>(Math.min(MAX_PENDING_COVERS, pendingCoverPaths.size()));
        RecyclerView.LayoutManager lm = grid.getLayoutManager();
        if (lm instanceof GridLayoutManager) {
            GridLayoutManager glm = (GridLayoutManager) lm;
            int first = glm.findFirstVisibleItemPosition();
            int last = glm.findLastVisibleItemPosition();
            if (first != RecyclerView.NO_POSITION && last >= first) {
                int end = Math.min(adapter.getCount() - 1, last);
                for (int i = Math.max(0, first); i <= end && prioritized.size() < MAX_PENDING_COVERS; i++) {
                    Models.FolderNode f = adapter.getItem(i);
                    if (f.coverUri == null && pendingCoverPaths.remove(f.path) && requestedCovers.add(f.path)) {
                        prioritized.add(f);
                    }
                }
            }
        }
        for (Iterator<String> it = pendingCoverPaths.iterator(); it.hasNext() && prioritized.size() < MAX_PENDING_COVERS; ) {
            String path = it.next();
            it.remove();
            Models.FolderNode f = catalogByPath.get(path);
            if (f != null && f.coverUri == null && requestedCovers.add(path)) {
                prioritized.add(f);
            }
        }
        pendingCoverPaths.clear();
        if (prioritized.isEmpty()) return;

        String sortKey = coverSortKey;
        for (int start = 0; start < prioritized.size(); start += CategoryCovers.COVER_BATCH_SIZE) {
            List<Models.FolderNode> batch = new ArrayList<>(prioritized.subList(
                    start, Math.min(start + CategoryCovers.COVER_BATCH_SIZE, prioritized.size())));
            coverWorker.execute(() -> {
                if (disposed || token != generation) return;
                try {
                    AppDatabase db = AppDatabase.get(activity);
                    Map<String, String> resolved = CategoryCovers.resolveFolderCoversBatch(
                            activity, db, batch, sortKey, nested);
                    if (resolved.isEmpty()) return;
                    activity.runOnUiThread(() -> {
                        if (!current(token)) return;
                        List<String> updated = new ArrayList<>(resolved.size());
                        for (Map.Entry<String, String> entry : resolved.entrySet()) {
                            Models.FolderNode node = catalogByPath.get(entry.getKey());
                            if (node != null) {
                                node.coverUri = entry.getValue();
                                updated.add(node.path);
                            }
                        }
                        if (!updated.isEmpty()) {
                            adapter.notifyCoversLoaded(updated);
                        }
                    });
                } catch (Exception error) {
                    android.util.Log.w("FolderBrowser", "Cannot resolve folder cover batch", error);
                }
            });
        }
    }

    public void setSearch(String value) {
        text = value == null ? "" : value;
        debounceHandler.removeCallbacks(runDebouncedSearch);
        if (text.trim().isEmpty()) {
            searchDebouncePending = false;
            filterRows(false, true);
            return;
        }
        if (!hasSavedScroll) captureScrollPosition();
        searchDebouncePending = true;
        debounceHandler.postDelayed(runDebouncedSearch, SEARCH_DEBOUNCE_MS);
    }

    void attachHeader(TextView title, boolean expanded) {
        header = new MediaBrowseUi(activity, title, activity.findViewById(R.id.btnSearch), text, expanded,
                R.string.studio_folders_hint, R.string.studio_folders_desc, this::setSearch);
        selection = new FolderSelection(activity, title, adapter::refreshSelection, this::reload, nested);
        if (selectionDrag != null) {
            selection.setOnExitSelection(selectionDrag::resetAnchor);
            selection.setOnResetAnchor(selectionDrag::resetAnchor);
        }
        adapter.selection = selection;
    }

    public void search() {
        if (header != null) header.toggle();
    }

    public void sort() {
        if (nested) {
            DisplayOptions.show(activity, this::reload);
        } else {
            ToolbarChoices.sort(activity, activity.findViewById(R.id.btnSort), "folder",
                    new String[]{"name", "modified", "count", "custom"},
                    new String[]{"名称", "修改时间", "媒体文件数量", "自定义排序"},
                    true, this::reload);
        }
    }

    public PopupWindow presentation() {
        return CategoryView.FOLDERS.show(activity, activity.findViewById(nested ? R.id.btnView : R.id.topBadge),
                this::updatePresentation);
    }

    PopupWindow more() {
        return ToolbarChoices.choose(activity, activity.findViewById(R.id.topBadge),
                new String[]{"更改视图", "设置自定义排序"},
                -1, Gravity.END, null, index -> {
                    if (index == 0) presentation();
                    else CategoryOrderEditor.open(activity, "folder", 0);
                });
    }

    @Override
    protected void onDetachedFromWindow() {
        debounceHandler.removeCallbacks(runDebouncedSearch);
        removeCallbacks(flushCoverBatch);
        disposed = true;
        generation++;
        filterGeneration++;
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
            RecyclerView.LayoutManager lm = parent.getLayoutManager();
            int span = lm instanceof GridLayoutManager ? ((GridLayoutManager) lm).getSpanCount() : 1;
            if (span <= 1) {
                outRect.set(0, 0, 0, space);
                return;
            }
            int column = pos % span;
            outRect.left = space - column * space / span;
            outRect.right = (column + 1) * space / span;
            outRect.top = pos < span ? 0 : space;
            outRect.bottom = 0;
        }
    }
}
