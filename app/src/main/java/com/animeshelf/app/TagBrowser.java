package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.graphics.Rect;
import android.text.*;
import android.view.*;
import android.view.inputmethod.BaseInputConnection;
import android.widget.*;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.*;
import java.util.function.Consumer;

/** F-Stop inspired cover catalog with persistent stats cache, RecyclerView, and zero-SQL realtime search. */
public final class TagBrowser extends LinearLayout {
    private static final int INLINE_SORT_LIMIT = 512;
    static final long SEARCH_DEBOUNCE_MS = 60L;
    private static final long SEARCH_COMPOSING_DEBOUNCE_MS = 140L;
    private static final int MAX_PENDING_COVERS = 32;

    static final java.util.concurrent.ExecutorService catalogWorker = TaskUi.interactionWorker;
    static final java.util.concurrent.ExecutorService filterWorker = TaskUi.serial("TagFiltering");
    static final java.util.concurrent.ExecutorService coverWorker = TaskUi.albumReadWorker;
    static final java.util.concurrent.ExecutorService staleRefreshWorker = TaskUi.serial("TagStatsRefresh");

    final Activity activity;
    final AppDatabase db;
    final SharedPreferences prefs;
    final RecyclerView grid;
    final TagAdapter adapter;
    final TextView count, empty;
    final Button groupButton;
    final EditText search;

    long catalogGroup = TagGroups.ALL;
    private TagCatalog.SortOrder catalogOrder;
    private String catalogSort, coverSortKey;
    private boolean catalogAscending, filtering, pendingScrollReset, settling, searchDebouncePending;
    private volatile int filterGeneration;
    private int catalogGeneration;
    private final Set<Long> requestedCovers = new HashSet<>();
    private final LinkedHashSet<Long> pendingCoverIds = new LinkedHashSet<>();
    private boolean coverFlushScheduled;
    private Set<Long> catalogIds = Collections.emptySet();
    private Map<Long, Models.Tag> catalogById = Collections.emptyMap();
    private Set<Long> visibleIds = Collections.emptySet();
    private volatile TagSearchIndex.Snapshot searchSnapshot;
    private volatile TagSearchIndex.SearchResult lastSearchResult;
    private boolean hasSavedScroll;
    private int savedScrollPosition;
    private int savedScrollOffset;
    private int lastPrefetchStart = -1;
    private int lastPrefetchEnd = -1;

    String groupLabel;
    List<Models.Tag> catalog = Collections.emptyList();
    private List<TagGroups.Group> filterGroups = Collections.emptyList();
    TagHeader header;
    RecyclerSelectionDrag<Long> selectionDrag;
    boolean searchExpanded;
    final Consumer<Long> groupChanged;
    long group;
    volatile int generation;
    boolean disposed;
    Runnable selectionChanged = () -> {};

    private final Runnable runDebouncedSearch = () -> {
        searchDebouncePending = false;
        if (!disposed) filterRows(true, false);
    };
    private final Runnable flushCoverBatch = this::dispatchPendingCovers;

    public TagBrowser(Activity a, AppDatabase database, long selected, Consumer<Long> changed) {
        this(a, database, selected, "", false, changed);
    }

    public TagBrowser(Activity a, AppDatabase database, long selected, String initialSearch,
                      boolean searchVisible, Consumer<Long> changed) {
        super(a);
        activity = a;
        db = database;
        group = selected;
        groupChanged = changed;
        prefs = a.getSharedPreferences("display", 0);
        setOrientation(VERTICAL);
        setBackgroundColor(a.getColor(R.color.ink));
        groupLabel = initialLabel(group);
        searchExpanded = searchVisible || !initialSearch.isEmpty();

        groupButton = Ui.button(a, "");
        groupButton.setAllCaps(false);
        groupButton.setTextSize(18);
        groupButton.setTypeface(android.graphics.Typeface.DEFAULT);
        groupButton.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        groupButton.setTextColor(android.graphics.Color.WHITE);
        groupButton.setMinWidth(0);
        groupButton.setMinimumWidth(0);
        groupButton.setPadding(0, 0, 0, 0);
        groupButton.setSingleLine(true);
        groupButton.setEllipsize(TextUtils.TruncateAt.END);
        groupButton.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        ToolbarIcons.Icon arrow = new ToolbarIcons.Icon("down", android.graphics.Color.WHITE);
        int arrowSize = Ui.dp(a, 14);
        arrow.setBounds(0, 0, arrowSize, arrowSize);
        groupButton.setCompoundDrawablesRelative(null, null, arrow, null);
        groupButton.setCompoundDrawablePadding(Ui.dp(a, 4));
        groupButton.setOnClickListener(v -> chooseGroup());

        search = MediaBrowseUi.searchInput(a, "标签", "按标签或别名实时搜索", initialSearch);
        search.setOnEditorActionListener((v, action, event) -> {
            ((android.view.inputmethod.InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(search.getWindowToken(), 0);
            search.clearFocus();
            return true;
        });

        count = Ui.muted(a, "");
        count.setPadding(Ui.dp(a, 16), 0, Ui.dp(a, 16), Ui.dp(a, 8));
        addView(count);
        count.setVisibility(GONE);

        PullScanLayout frame = new PullScanLayout(a);
        grid = new RecyclerView(a);
        grid.setClipToPadding(false);
        grid.setHasFixedSize(true);
        grid.setItemViewCacheSize(12);
        if (grid.getItemAnimator() instanceof DefaultItemAnimator) {
            ((DefaultItemAnimator) grid.getItemAnimator()).setSupportsChangeAnimations(false);
        }
        grid.addItemDecoration(new SpacingDecoration(Ui.dp(a, 2)));

        adapter = new TagAdapter(a);
        adapter.requestCover = this::requestCover;
        adapter.onClick = this::onItemClick;
        adapter.onLongClick = this::onItemLongClick;
        adapter.onLongClickPosition = this::onItemLongClickPosition;
        CategoryView.TAGS.configure(grid);
        grid.setAdapter(adapter);
        selectionDrag = new RecyclerSelectionDrag<>(grid, new RecyclerSelectionDrag.Host<>() {
            @Override public int itemCount() { return adapter.getCount(); }
            @Override public Long itemKeyAt(int position) {
                long id = adapter.getItem(position).id;
                return id > 0 ? id : null;
            }
            @Override public boolean isSelectionMode() { return adapter.selecting; }
            @Override public Set<Long> selectedKeys() { return adapter.selected; }
            @Override public void enterSelectionMode() { adapter.selecting = true; }
            @Override public void onSelectionUpdated() {
                if (!adapter.selected.isEmpty()) adapter.selecting = true;
                updateSelection();
            }
            @Override public void exitSelectionMode() { cancelSelection(); }
        });
        EdgeFastScroll.attach(grid, position -> {
            if (position < 0 || position >= adapter.getCount()) return "";
            Models.Tag t = adapter.getItem(position);
            if (t == null) return "";
            return t.id == 0 ? "无标签" : (t.name == null ? "" : t.name);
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
        empty = Ui.muted(a, "没有包含可浏览媒体的标签");
        empty.setGravity(Gravity.CENTER);
        frame.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        if (a instanceof BaseGalleryActivity) {
            frame.bind((BaseGalleryActivity) a, grid, () -> adapter.selecting);
        }
        addView(frame, new LayoutParams(-1, 0, 1));

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable e) {
                removeCallbacks(runDebouncedSearch);
                String text = e == null ? "" : e.toString().trim();
                if (text.isEmpty()) {
                    searchDebouncePending = false;
                    filterRows(false, true);
                    return;
                }
                if (!hasSavedScroll) captureScrollPosition();
                boolean composing = BaseInputConnection.getComposingSpanStart(e) != -1;
                searchDebouncePending = true;
                postDelayed(runDebouncedSearch, composing ? SEARCH_COMPOSING_DEBOUNCE_MS : SEARCH_DEBOUNCE_MS);
            }
        });
        updatePresentation();
    }

    int columnCount() {
        RecyclerView.LayoutManager lm = grid.getLayoutManager();
        return lm instanceof GridLayoutManager ? ((GridLayoutManager) lm).getSpanCount() : 1;
    }

    private void onItemClick(Models.Tag t) {
        if (t == null) return;
        if (adapter.selecting) {
            toggle(t.id);
            if (t.id > 0 && selectionDrag != null) selectionDrag.tapped(t.id);
            return;
        }
        LibraryQuery q = new LibraryQuery();
        if (t.id == 0) q.filter = "untagged";
        else {
            q.mode = "tag";
            q.id = t.id;
        }
        activity.startActivity(new Intent(activity, GalleryActivity.class)
                .putExtra("query", q.json())
                .putExtra("title", t.id == 0 ? "无标签" : "# " + t.name));
    }

    private boolean onItemLongClick(Models.Tag t) {
        if (t == null || t.id == 0) return false;
        adapter.selecting = true;
        toggle(t.id);
        if (selectionDrag != null) selectionDrag.tapped(t.id);
        return true;
    }

    private boolean onItemLongClickPosition(int position) {
        if (selectionDrag == null || position < 0 || position >= adapter.getCount()) return false;
        Models.Tag t = adapter.getItem(position);
        if (t == null || t.id <= 0) return false;
        selectionDrag.begin(position);
        return true;
    }

    void attachHeader(TextView title) {
        header = new TagHeader(activity, this, title);
        reload();
    }

    void detachHeader() {
        if (header != null) header.detach();
    }

    boolean searchVisible() {
        return searchExpanded;
    }

    PopupWindow chooseGroup() {
        return TagGroupUi.chooseFilter(activity, groupButton, group, filterGroups, id -> {
            if (group != id) {
                group = id;
                groupLabel = initialLabel(id);
                groupChanged.accept(id);
            }
            reload();
        });
    }

    boolean isSelecting() {
        return adapter.selecting;
    }

    void toggle(long id) {
        if (id <= 0) return;
        if (!adapter.selected.remove(id)) adapter.selected.add(id);
        updateSelection();
    }

    boolean filtering() {
        return filtering;
    }

    int selectionTotal() {
        int total = visibleIds.size() - (visibleIds.contains(0L) ? 1 : 0);
        for (long id : adapter.selected) if (!visibleIds.contains(id)) total++;
        return total;
    }

    void selectVisible() {
        if (filtering) return;
        adapter.selecting = true;
        for (Models.Tag tag : adapter.items) if (tag.id > 0) adapter.selected.add(tag.id);
        if (selectionDrag != null) selectionDrag.resetAnchor();
        updateSelection();
    }

    void cancelSelection() {
        if (selectionDrag != null) selectionDrag.resetAnchor();
        adapter.selecting = false;
        adapter.selected.clear();
        updateSelection();
    }

    void updateSelection() {
        if (adapter.selected.isEmpty()) adapter.selecting = false;
        adapter.refreshSelection();
        if (header != null) header.render();
        selectionChanged.run();
    }

    void restoreSelection(boolean active, long[] ids) {
        adapter.selecting = active;
        if (ids != null) for (long id : ids) if (id > 0) adapter.selected.add(id);
        updateSelection();
    }

    long[] selectedIds() {
        return adapter.selected.stream().mapToLong(Long::longValue).toArray();
    }

    PopupMenu selectedMenu() {
        List<Long> ids = new ArrayList<>(adapter.selected);
        Set<Long> pins = CategoryOrderEditor.tagPins(db);
        boolean unpin = !ids.isEmpty() && pins.containsAll(ids);
        PopupMenu menu = new PopupMenu(activity, header.selectionMenu);
        menu.getMenu().setGroupDividerEnabled(true);
        menu.getMenu().add(1, 1, 0, unpin ? "取消置顶" : "置顶").setEnabled(!ids.isEmpty());
        menu.getMenu().add(1, 3, 1, "添加到书签").setEnabled(!ids.isEmpty());
        menu.getMenu().add(1, 0, 2, "恢复默认缩略图").setEnabled(!ids.isEmpty());
        menu.getMenu().add(2, 10, 10, "加入标签组").setEnabled(!ids.isEmpty());
        menu.getMenu().add(2, 2, 11, "重命名").setEnabled(!ids.isEmpty());
        menu.getMenu().add(2, 13, 12, "管理别名").setEnabled(ids.size() == 1);
        menu.getMenu().add(2, 11, 13, "修改颜色").setEnabled(!ids.isEmpty());
        menu.getMenu().add(3, 12, 20, "删除标签").setEnabled(!ids.isEmpty());
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 0:
                    TaskUi.notice(activity, "恢复默认缩略图", p -> {
                        TagCatalog.resetCovers(db, ids);
                        return "已恢复默认缩略图";
                    }, this::reload);
                    break;
                case 1:
                    TaskUi.notice(activity, "标签置顶", p -> {
                        CategoryOrderEditor.pinTags(db, ids, !unpin);
                        return unpin ? "已取消置顶" : "已置顶";
                    }, this::reload);
                    break;
                case 3:
                    Bookmarks.add(activity, () -> {
                        List<Bookmarks.Target> targets = new ArrayList<>();
                        for (long id : ids) {
                            Models.Tag tag = db.getTag(id);
                            if (tag == null) continue;
                            LibraryQuery query = new LibraryQuery();
                            query.mode = "tag";
                            query.id = id;
                            targets.add(new Bookmarks.Target(tag.name, query));
                        }
                        return targets;
                    });
                    break;
                case 10:
                    TagBatchActions.addToGroup(activity, ids, () -> {
                        cancelSelection();
                        activity.sendBroadcast(new Intent(activity.getPackageName() + ".FILES_CHANGED")
                                .setPackage(activity.getPackageName()));
                        reload();
                    });
                    break;
                case 2: {
                    List<TagBatchRenameDialog.Target> targets = new ArrayList<>(ids.size());
                    for (long id : ids) {
                        Models.Tag tag = catalogById.get(id);
                        if (tag == null) tag = db.getTag(id);
                        if (tag != null) targets.add(new TagBatchRenameDialog.Target(tag.id, tag.name));
                    }
                    TagBatchActions.rename(activity, db, targets, applied -> {
                        cancelSelection();
                        AlbumUi.changed(activity, this::reload);
                    });
                    break;
                }
                case 13:
                    if (ids.size() == 1) {
                        long tagId = ids.get(0);
                        Models.Tag tag = catalogById.get(tagId);
                        if (tag == null) tag = db.getTag(tagId);
                        if (tag != null) {
                            TagBatchActions.manageAliases(activity, db, tagId, tag.name,
                                    () -> AlbumUi.changed(activity, this::reload));
                        }
                    }
                    break;
                case 11: {
                    int initialColor = 0;
                    for (long id : ids) {
                        Models.Tag tag = catalogById.get(id);
                        if (tag != null && tag.color != 0) {
                            initialColor = tag.color;
                            break;
                        }
                    }
                    TagBatchActions.editColor(activity, db, ids, initialColor, color -> {
                        cancelSelection();
                        activity.sendBroadcast(new Intent(activity.getPackageName() + ".FILES_CHANGED")
                                .setPackage(activity.getPackageName()));
                        reload();
                    });
                    break;
                }
                case 12:
                    TagBatchActions.deleteTags(activity, db, ids, () -> {
                        cancelSelection();
                        AlbumUi.changed(activity, this::reload);
                    });
                    break;
                default:
                    return false;
            }
            return true;
        });
        menu.show();
        return menu;
    }

    private static String initialLabel(long group) {
        if (group == TagGroups.ALL) return "全部标签";
        if (group == TagGroups.UNGROUPED) return "未分组标签";
        return "标签组";
    }

    public void reload() {
        if (disposed) return;
        int token = ++generation;
        resetPrefetchWindow();
        long requested = group;
        boolean untagged = prefs.getBoolean("showUntaggedTag", true);
        long[] selected = selectedIds();
        if (catalogOrder == null || catalogGroup != requested) {
            filterRows(false, false);
            if (header != null) header.render();
        }
        catalogWorker.execute(() -> {
            if (generation != token) return;
            try {
                TagCatalogCache.Snapshot tagSnap = TagCatalogCache.snapshot(db);
                TagSearchIndex.Snapshot idxSnap = TagSearchIndex.snapshot(db.getReadableDatabase());
                List<TagGroups.Group> choices = tagSnap.groups;
                TagGroups.Group requestedGroup = requested > 0 ? tagSnap.groupsById.get(requested) : null;
                long loaded = (requested > 0 && requestedGroup == null) ? TagGroups.ALL : requested;
                String label = loaded <= 0 ? initialLabel(loaded) : requestedGroup.name;

                TagCatalog.CatalogResult result = TagCatalog.readCatalogFast(db, loaded, untagged, tagSnap, true);
                List<Models.Tag> rows = result.rows;
                TagCatalog.SortOrder order = new TagCatalog.SortOrder(db, loaded, rows, tagSnap);
                String sort = prefs.getString("tagSort", "name");
                boolean ascending = prefs.getBoolean("tagAscending", true);
                order.apply(rows, sort, ascending);

                Set<Long> rowIds = new HashSet<>(rows.size() * 2 + 4);
                Map<Long, Models.Tag> byId = new HashMap<>(rows.size() * 2 + 4);
                for (int i = 0; i < rows.size(); i++) {
                    Models.Tag t = rows.get(i);
                    rowIds.add(t.id);
                    byId.put(t.id, t);
                }
                Set<Long> missing = missingTags(selected, rowIds);

                activity.runOnUiThread(() -> {
                    if (disposed || generation != token || activity.isFinishing()) return;
                    if (group != loaded) {
                        group = loaded;
                        groupChanged.accept(group);
                    }
                    groupLabel = label;
                    filterGroups = choices;
                    catalogGroup = loaded;
                    catalog = rows;
                    catalogIds = rowIds;
                    catalogById = byId;
                    catalogOrder = order;
                    catalogSort = sort;
                    catalogAscending = ascending;
                    catalogGeneration = token;
                    coverSortKey = result.sortKey;
                    searchSnapshot = idxSnap;
                    lastSearchResult = null;
                    requestedCovers.clear();
                    pendingCoverIds.clear();
                    adapter.selected.removeAll(missing);
                    filterRows(false, false);
                    updateSelection();
                    if (result.stale) {
                        refreshStaleCatalog(token, loaded, untagged, tagSnap, result.sortKey);
                    }
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    if (disposed || generation != token) return;
                    if (catalogOrder == null || catalogGroup != group) {
                        empty.setText("无法加载标签");
                        empty.setVisibility(VISIBLE);
                    }
                    Ui.toast(activity, SidecarManager.message(error));
                });
            }
        });
    }

    private void refreshStaleCatalog(int token, long loaded, boolean untagged,
                                     TagCatalogCache.Snapshot tagSnap, String sortKey) {
        staleRefreshWorker.execute(() -> {
            if (disposed || generation != token) return;
            try {
                TagCatalog.CatalogResult fresh = TagCatalog.computeCountsAndCache(db, loaded, untagged, tagSnap, sortKey);
                List<Models.Tag> rows = fresh.rows;
                TagCatalog.SortOrder order = new TagCatalog.SortOrder(db, loaded, rows, tagSnap);
                String sort = prefs.getString("tagSort", "name");
                boolean ascending = prefs.getBoolean("tagAscending", true);
                order.apply(rows, sort, ascending);

                Set<Long> rowIds = new HashSet<>(rows.size() * 2 + 4);
                Map<Long, Models.Tag> byId = new HashMap<>(rows.size() * 2 + 4);
                for (int i = 0; i < rows.size(); i++) {
                    Models.Tag t = rows.get(i);
                    rowIds.add(t.id);
                    byId.put(t.id, t);
                }

                activity.runOnUiThread(() -> {
                    if (disposed || generation != token || catalogGroup != loaded || activity.isFinishing()) return;
                    Map<Long, Models.Tag> previousById = catalogById;
                    Set<Long> preservedRequested = new HashSet<>();
                    boolean sameSortKey = Objects.equals(coverSortKey, fresh.sortKey);
                    for (int i = 0; i < rows.size(); i++) {
                        Models.Tag freshTag = rows.get(i);
                        if (freshTag.coverUri == null && freshTag.count > 0) {
                            Models.Tag prev = previousById.get(freshTag.id);
                            if (prev != null && prev.coverUri != null) {
                                freshTag.coverUri = prev.coverUri;
                                if (sameSortKey) {
                                    preservedRequested.add(freshTag.id);
                                }
                            }
                        }
                    }
                    catalog = rows;
                    catalogIds = rowIds;
                    catalogById = byId;
                    catalogOrder = order;
                    catalogSort = sort;
                    catalogAscending = ascending;
                    coverSortKey = fresh.sortKey;
                    requestedCovers.clear();
                    requestedCovers.addAll(preservedRequested);
                    pendingCoverIds.clear();
                    filterRows(false, false);
                });
            } catch (Exception error) {
                android.util.Log.w("TagBrowser", "Cannot refresh stale tag stats", error);
            }
        });
    }

    private Set<Long> missingTags(long[] selected, Set<Long> visible) {
        Set<Long> missing = new HashSet<>();
        List<String> batch = new ArrayList<>();
        for (long id : selected) {
            if (!visible.contains(id)) {
                missing.add(id);
                batch.add(Long.toString(id));
                if (batch.size() == 256) {
                    removeExisting(missing, batch);
                    batch.clear();
                }
            }
        }
        if (!batch.isEmpty()) removeExisting(missing, batch);
        return missing;
    }

    private void removeExisting(Set<Long> missing, List<String> args) {
        try (android.database.Cursor rows = db.getReadableDatabase().rawQuery(
                "SELECT id FROM tags WHERE id IN (" + BulkMetadataEdit.marks(args.size()) + ")",
                args.toArray(new String[0]))) {
            while (rows.moveToNext()) missing.remove(rows.getLong(0));
        }
    }

    private void sortRows(boolean scrollToTop) {
        filterRows(scrollToTop, false);
    }

    private void updatePresentation() {
        int mode = CategoryView.TAGS.configure(grid);
        adapter.presentation(mode, columnCount());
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
        filtering = false;
        resetPrefetchWindow();
        if (catalogOrder == null || catalogGroup != group) {
            visibleIds = Collections.emptySet();
            adapter.setItems(Collections.emptyList());
            grid.setVisibility(GONE);
            empty.setText("正在加载标签…");
            empty.setVisibility(VISIBLE);
            return;
        }

        String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        String sort = prefs.getString("tagSort", "name");
        boolean ascending = prefs.getBoolean("tagAscending", true);
        boolean reorder = !sort.equals(catalogSort) || ascending != catalogAscending;

        if (!reorder && query.isEmpty()) {
            lastSearchResult = null;
            showRows(catalog, catalogIds, "", restoreSavedScroll);
            return;
        }

        List<Models.Tag> snapshot = catalog;
        Set<Long> allIds = catalogIds;
        TagCatalog.SortOrder order = catalogOrder;

        // Pure in-memory sort with no search query can finish synchronously for small lists (0 SQLite)
        if (query.isEmpty() && snapshot.size() <= INLINE_SORT_LIMIT) {
            List<Models.Tag> sorted = new ArrayList<>(snapshot);
            order.apply(sorted, sort, ascending);
            catalog = sorted;
            catalogSort = sort;
            catalogAscending = ascending;
            lastSearchResult = null;
            showRows(sorted, allIds, "", restoreSavedScroll);
            return;
        }

        TagSearchIndex.Snapshot capturedSnap = searchSnapshot;
        TagSearchIndex.SearchResult prevSearch = lastSearchResult;
        filtering = true;
        filterWorker.execute(() -> {
            if (request != filterGeneration) return;
            List<Models.Tag> sorted = snapshot;
            if (reorder) {
                sorted = new ArrayList<>(snapshot);
                order.apply(sorted, sort, ascending);
            }

            List<Models.Tag> visible = sorted;
            Set<Long> ids = allIds;
            TagSearchIndex.Snapshot usedSnap = capturedSnap;
            TagSearchIndex.SearchResult nextSearch = null;

            if (!query.isEmpty()) {
                TagSearchIndex.Snapshot hot = TagSearchIndex.peekIfValid(db.getReadableDatabase());
                if (hot != null) {
                    usedSnap = hot;
                } else if (usedSnap == null) {
                    usedSnap = TagSearchIndex.snapshot(db.getReadableDatabase());
                } else {
                    // Resident cache was invalidated in-process; rebuild snapshot
                    usedSnap = TagSearchIndex.snapshot(db.getReadableDatabase());
                }
                nextSearch = TagSearchIndex.search(usedSnap, query, prevSearch);

                List<Models.Tag> exact = new ArrayList<>();
                List<Models.Tag> prefix = new ArrayList<>();
                List<Models.Tag> contains = new ArrayList<>();
                int untaggedRank = untaggedMatchRank(query);
                ids = new HashSet<>();

                for (int i = 0, n = sorted.size(); i < n; i++) {
                    if (request != filterGeneration) return;
                    Models.Tag tag = sorted.get(i);
                    int rank = tag.id == 0L ? untaggedRank : nextSearch.rankOf(tag.id);
                    if (rank < 0) continue;
                    ids.add(tag.id);
                    if (rank == TagSearchIndex.RANK_EXACT) exact.add(tag);
                    else if (rank == TagSearchIndex.RANK_PREFIX) prefix.add(tag);
                    else contains.add(tag);
                }

                visible = new ArrayList<>(exact.size() + prefix.size() + contains.size());
                visible.addAll(exact);
                visible.addAll(prefix);
                visible.addAll(contains);
            }

            List<Models.Tag> sortedRows = sorted;
            List<Models.Tag> filteredRows = visible;
            Set<Long> filteredIds = ids;
            TagSearchIndex.Snapshot finalSnap = usedSnap;
            TagSearchIndex.SearchResult finalSearch = nextSearch;
            activity.runOnUiThread(() -> {
                if (disposed || request != filterGeneration || activity.isFinishing()) return;
                filtering = false;
                catalog = sortedRows;
                catalogSort = sort;
                catalogAscending = ascending;
                searchSnapshot = finalSnap;
                lastSearchResult = finalSearch;
                showRows(filteredRows, filteredIds, query, restoreSavedScroll);
            });
        });
    }

    private static int untaggedMatchRank(String query) {
        int r1 = termMatchRank("无标签", query);
        int r2 = termMatchRank("未标注", query);
        if (r1 < 0) return r2;
        if (r2 < 0) return r1;
        return Math.min(r1, r2);
    }

    private static int termMatchRank(String term, String query) {
        int idx = term.indexOf(query);
        if (idx < 0) return -1;
        if (idx == 0) return term.length() == query.length() ? TagSearchIndex.RANK_EXACT : TagSearchIndex.RANK_PREFIX;
        return TagSearchIndex.RANK_CONTAINS;
    }

    private void showRows(List<Models.Tag> rows, Set<Long> ids, String query, boolean restoreSavedScroll) {
        resetPrefetchWindow();
        visibleIds = ids;
        adapter.setItems(rows);
        grid.setVisibility(rows.isEmpty() ? GONE : VISIBLE);
        empty.setVisibility(rows.isEmpty() ? VISIBLE : GONE);
        empty.setText(!query.isEmpty() ? "没有匹配的标签" : group == TagGroups.ALL
                ? "没有包含可浏览媒体的标签\n空标签可在标签管理中查看" : "当前标签组没有包含可浏览媒体的标签");
        count.setText((ids.size() - (ids.contains(0L) ? 1 : 0)) + " 个标签");
        if (restoreSavedScroll) {
            restoreScrollPosition();
        } else if (pendingScrollReset && !rows.isEmpty()) {
            grid.scrollToPosition(0);
        }
        pendingScrollReset = false;
        selectionChanged.run();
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
            Models.Tag tag = adapter.getItem(i);
            if (tag != null && tag.coverUri != null) {
                loader.prefetchUri(tag.coverUri, coverSize);
            }
        }
    }

    private void requestCover(Models.Tag tag) {
        int token = catalogGeneration;
        if (disposed || settling || searchDebouncePending || token != generation
                || tag == null || tag.coverUri != null || requestedCovers.contains(tag.id)) {
            return;
        }
        pendingCoverIds.add(tag.id);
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
                    Models.Tag tag = adapter.getItem(i);
                    if (tag.coverUri == null && !requestedCovers.contains(tag.id)) {
                        pendingCoverIds.add(tag.id);
                    }
                }
                int prefetchStart = end + 1;
                int prefetchEnd = Math.min(adapter.getCount() - 1, end + columnCount() * 2);
                if (prefetchStart <= prefetchEnd) {
                    int coverSize = CoverCards.coverSizeBucket(
                            CoverCards.cardHeight(activity, grid, adapter.mode, columnCount()));
                    ThumbnailLoader loader = ThumbnailLoader.get(activity);
                    for (int i = prefetchStart; i <= prefetchEnd; i++) {
                        Models.Tag tag = adapter.getItem(i);
                        if (tag != null && tag.coverUri != null) {
                            loader.prefetchUri(tag.coverUri, coverSize);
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
        if (disposed || settling || searchDebouncePending || token != generation || pendingCoverIds.isEmpty()) {
            pendingCoverIds.clear();
            return;
        }

        // Prioritize currently visible items first
        List<Long> prioritized = new ArrayList<>(Math.min(MAX_PENDING_COVERS, pendingCoverIds.size()));
        RecyclerView.LayoutManager lm = grid.getLayoutManager();
        if (lm instanceof GridLayoutManager) {
            GridLayoutManager glm = (GridLayoutManager) lm;
            int first = glm.findFirstVisibleItemPosition();
            int last = glm.findLastVisibleItemPosition();
            if (first != RecyclerView.NO_POSITION && last >= first) {
                int end = Math.min(adapter.getCount() - 1, last);
                for (int i = Math.max(0, first); i <= end && prioritized.size() < MAX_PENDING_COVERS; i++) {
                    Models.Tag tag = adapter.getItem(i);
                    if (tag.coverUri == null && pendingCoverIds.remove(tag.id) && requestedCovers.add(tag.id)) {
                        prioritized.add(tag.id);
                    }
                }
            }
        }
        for (Iterator<Long> it = pendingCoverIds.iterator(); it.hasNext() && prioritized.size() < MAX_PENDING_COVERS; ) {
            long id = it.next();
            it.remove();
            Models.Tag tag = catalogById.get(id);
            if (tag != null && tag.coverUri == null && requestedCovers.add(id)) {
                prioritized.add(id);
            }
        }
        pendingCoverIds.clear();
        if (prioritized.isEmpty()) return;

        String sortKey = coverSortKey;
        Map<Long, Integer> counts = new HashMap<>(prioritized.size() * 2);
        for (int i = 0; i < prioritized.size(); i++) {
            long id = prioritized.get(i);
            Models.Tag tag = catalogById.get(id);
            if (tag != null) counts.put(id, tag.count);
        }

        for (int start = 0; start < prioritized.size(); start += TagCatalog.COVER_BATCH_SIZE) {
            List<Long> batch = new ArrayList<>(prioritized.subList(
                    start, Math.min(start + TagCatalog.COVER_BATCH_SIZE, prioritized.size())));
            coverWorker.execute(() -> {
                if (disposed || token != generation) return;
                try {
                    Map<Long, String> resolved = TagCatalog.resolveCoversBatch(db, batch, sortKey, counts);
                    if (resolved.isEmpty()) return;
                    activity.runOnUiThread(() -> {
                        if (disposed || token != generation || activity.isFinishing()) return;
                        List<Long> updated = new ArrayList<>(resolved.size());
                        for (Map.Entry<Long, String> entry : resolved.entrySet()) {
                            Models.Tag tag = catalogById.get(entry.getKey());
                            if (tag != null && !Objects.equals(tag.coverUri, entry.getValue())) {
                                tag.coverUri = entry.getValue();
                                updated.add(tag.id);
                            }
                        }
                        if (!updated.isEmpty()) {
                            adapter.notifyCoversLoaded(updated);
                        }
                    });
                } catch (Exception error) {
                    android.util.Log.w("TagBrowser", "Cannot read tag cover batch", error);
                }
            });
        }
    }

    public void toggleSearch() {
        searchExpanded = !searchExpanded;
        if (header != null) header.render();
        if (searchExpanded) {
            MediaBrowseUi.focusSearch(search);
        } else {
            MediaBrowseUi.hideSearchKeyboard(search);
            search.setText("");
            search.clearFocus();
        }
    }

    PopupWindow sort() {
        return ToolbarChoices.sort(activity, activity.findViewById(R.id.btnSort), "tag",
                new String[]{"name", "count", "created", "custom"},
                new String[]{"名称", "媒体文件数量", "创建时间", "自定义排序"},
                true, () -> sortRows(true));
    }

    PopupWindow presentation() {
        return CategoryView.TAGS.show(activity, activity.findViewById(R.id.topBadge), this::updatePresentation);
    }

    PopupMenu more() {
        PopupMenu menu = new PopupMenu(activity, activity.findViewById(R.id.topBadge));
        android.view.Menu items = menu.getMenu();
        items.setGroupDividerEnabled(true);
        items.add(1, 10, 0, "更改视图");
        items.add(1, 11, 1, "设置自定义排序");
        items.add(1, 2, 2, prefs.getBoolean("showUntaggedTag", true) ? "隐藏无标签入口" : "显示无标签入口");
        items.add(2, 0, 10, "标签管理");
        items.add(2, 1, 11, "标签组管理");
        menu.setOnMenuItemClickListener(item -> {
            int n = item.getItemId();
            if (n == 10) presentation();
            if (n == 11) CategoryOrderEditor.open(activity, "tag", group);
            if (n == 0) TagManagementActivity.open(activity, false);
            if (n == 1) TagGroupUi.manage(activity, this::reload);
            if (n == 2) {
                prefs.edit().putBoolean("showUntaggedTag", !prefs.getBoolean("showUntaggedTag", true)).apply();
                reload();
            }
            return true;
        });
        menu.show();
        return menu;
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(runDebouncedSearch);
        removeCallbacks(flushCoverBatch);
        detachHeader();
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
