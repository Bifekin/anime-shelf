package com.animeshelf.app;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import java.text.CollationKey;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Shared, recycled management rows for tags and organizational groups. */
public final class TagManagementActivity extends BaseGalleryActivity {
    private static final long SEARCH_DEBOUNCE_MS = 60L;
    private static final String[] SORT_KEYS = {"name", "count", "created"};
    private static final String[] SORT_LABELS = {"名称", "关联数量", "创建时间"};

    boolean groups;
    AppDatabase db;
    ListView list;
    TextView empty;
    TextView backBtn;
    TextView titleView;
    LinearLayout searchContainer;
    EditText searchInput;
    ImageButton clearSearchBtn;
    ImageButton searchBtn;
    ImageButton sortBtn;
    ImageButton moreBtn;

    final List<Row> allRows = new ArrayList<>();
    final List<Row> rows = new ArrayList<>();
    final Set<Long> selected = new LinkedHashSet<>();
    boolean selectionMode;
    boolean searchExpanded;
    boolean emptyOnly;
    String currentQuery = "";
    int generation;
    int filterGeneration;
    int snapshotGeneration;
    int reloadCount;
    private int selfBroadcasts;
    ListSelectionDrag selectionDrag;

    private TagSearchIndex.Snapshot searchSnapshot;
    private TagSearchIndex.SearchResult lastSearch;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable debouncedSearch = this::applyFilterAndSort;

    static final class Row {
        long id;
        String name;
        int count;
        int color;
        long createdAt;
        CollationKey sortKey;
    }

    public static void open(android.app.Activity a, boolean groups) {
        a.startActivity(new Intent(a, TagManagementActivity.class).putExtra("groups", groups));
    }

    @Override
    protected void onCreate(Bundle state) {
        Ui.prepare(this);
        super.onCreate(state);
        groups = getIntent().getBooleanExtra("groups", false);
        db = AppDatabase.get(this);

        LinearLayout root = TagUi.column(this);
        root.setBackgroundColor(getColor(R.color.ink));
        root.setFitsSystemWindows(true);
        setContentView(root);
        Ui.blueChrome(this, root);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(getColor(R.color.toolbar));
        root.addView(top, new LinearLayout.LayoutParams(-1, Ui.dp(this, 56)));

        backBtn = new TextView(this);
        backBtn.setId(R.id.btnBack);
        backBtn.setText("←");
        backBtn.setTextColor(Color.WHITE);
        backBtn.setTextSize(24);
        backBtn.setGravity(Gravity.CENTER);
        backBtn.setContentDescription("返回");
        top.addView(backBtn, new LinearLayout.LayoutParams(Ui.dp(this, 48), -1));
        backBtn.setOnClickListener(v -> onBackPressed());

        titleView = new TextView(this);
        titleView.setId(R.id.title);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(18);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setOnClickListener(v -> {
            if (selectionMode) toggleSelectAll();
        });
        top.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1));

        searchContainer = new LinearLayout(this);
        searchContainer.setOrientation(LinearLayout.HORIZONTAL);
        searchContainer.setGravity(Gravity.CENTER_VERTICAL);
        searchContainer.setVisibility(View.GONE);
        searchInput = MediaBrowseUi.searchInput(this,
                groups ? "标签组" : "标签或别名",
                groups ? "搜索标签组名称" : "搜索标签或别名",
                "");
        searchInput.setId(R.id.tagEditorSearch);
        searchContainer.addView(searchInput, new LinearLayout.LayoutParams(0, Ui.dp(this, 40), 1));
        clearSearchBtn = ToolbarIcons.button(this, "close", "清空搜索", () -> searchInput.setText(""));
        clearSearchBtn.setId(R.id.btnClearTagSearch);
        clearSearchBtn.setImageDrawable(new ToolbarIcons.Icon("close", Color.WHITE));
        clearSearchBtn.setVisibility(View.GONE);
        searchContainer.addView(clearSearchBtn, new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 48)));
        top.addView(searchContainer, new LinearLayout.LayoutParams(0, Ui.dp(this, 48), 1));

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                String q = s == null ? "" : s.toString().trim();
                clearSearchBtn.setVisibility(s != null && s.length() > 0 ? View.VISIBLE : View.GONE);
                uiHandler.removeCallbacks(debouncedSearch);
                if (q.equals(currentQuery)) return;
                currentQuery = q;
                if (q.isEmpty()) {
                    lastSearch = null;
                    applyFilterAndSort();
                } else {
                    uiHandler.postDelayed(debouncedSearch, SEARCH_DEBOUNCE_MS);
                }
            }
        });
        searchInput.setOnEditorActionListener((v, action, event) -> {
            MediaBrowseUi.hideSearchKeyboard(searchInput);
            searchInput.clearFocus();
            return true;
        });

        searchBtn = ToolbarIcons.button(this, "search", groups ? "搜索标签组" : "搜索标签", this::toggleSearch);
        searchBtn.setId(R.id.btnSearch);
        top.addView(searchBtn);

        sortBtn = ToolbarIcons.button(this, "sort", "排序", this::showSortMenu);
        sortBtn.setId(R.id.btnSort);
        sortBtn.setImageDrawable(new ToolbarIcons.Icon("sort", Color.WHITE));
        top.addView(sortBtn);

        moreBtn = ToolbarIcons.button(this, "more", "更多操作", this::showMoreMenu);
        moreBtn.setImageDrawable(new ToolbarIcons.Icon("more", Color.WHITE));
        top.addView(moreBtn);

        FrameLayout area = new FrameLayout(this);
        root.addView(area, new LinearLayout.LayoutParams(-1, 0, 1));
        list = new SafeFastScrollListView(this);
        list.setId(android.R.id.list);
        list.setDivider(new ColorDrawable(getColor(R.color.line)));
        list.setDividerHeight(Ui.dp(this, 1));
        list.setFastScrollEnabled(true);
        list.setAdapter(adapter);
        selectionDrag = new ListSelectionDrag(list, new ListSelectionDrag.Host() {
            @Override public int itemCount() { return rows.size(); }
            @Override public long itemIdAt(int position) { return rows.get(position).id; }
            @Override public boolean isSelectionMode() { return selectionMode; }
            @Override public Set<Long> selectedIds() { return selected; }
            @Override public void enterSelectionMode() { TagManagementActivity.this.enterSelectionMode(); }
            @Override public void onSelectionUpdated() { TagManagementActivity.this.onSelectionUpdated(); }
            @Override public void exitSelectionMode() { TagManagementActivity.this.exitSelectionMode(); }
        });
        area.addView(list);

        empty = Ui.muted(this, "");
        empty.setGravity(Gravity.CENTER);
        area.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        list.setEmptyView(empty);

        updateToolbarUi();
        updateEmptyText();
    }

    String sortCategory() {
        return groups ? "tagGroupManage" : "tagManage";
    }

    private String sortField() {
        SharedPreferences prefs = getSharedPreferences("display", 0);
        return prefs.getString(sortCategory() + "Sort", "name");
    }

    private boolean sortAscending() {
        SharedPreferences prefs = getSharedPreferences("display", 0);
        return prefs.getBoolean(sortCategory() + "Ascending", true);
    }

    void toggleSearch() {
        if (selectionMode) return;
        searchExpanded = !searchExpanded;
        if (!searchExpanded) {
            MediaBrowseUi.hideSearchKeyboard(searchInput);
            searchInput.clearFocus();
            if (searchInput.length() > 0) {
                searchInput.setText("");
            } else if (!currentQuery.isEmpty()) {
                currentQuery = "";
                lastSearch = null;
                applyFilterAndSort();
            }
        }
        updateToolbarUi();
        if (searchExpanded) MediaBrowseUi.focusSearch(searchInput);
    }

    void showSortMenu() {
        if (selectionMode) return;
        ToolbarChoices.sort(this, sortBtn, sortCategory(), SORT_KEYS, SORT_LABELS, true, this::applyFilterAndSort);
    }

    PopupMenu showMoreMenu() {
        PopupMenu menu = new PopupMenu(this, moreBtn);
        if (selectionMode) {
            if (groups) {
                menu.getMenu().add(0, 20, 0, "批量删除")
                        .setOnMenuItemClickListener(item -> { batchDeleteGroups(); return true; });
            } else {
                menu.getMenu().add(0, 10, 0, "批量删除")
                        .setOnMenuItemClickListener(item -> { batchDeleteTags(); return true; });
                menu.getMenu().add(0, 11, 1, "批量加入标签组")
                        .setOnMenuItemClickListener(item -> { batchAddToGroup(); return true; });
                menu.getMenu().add(0, 12, 2, "批量改色")
                        .setOnMenuItemClickListener(item -> { batchEditColor(); return true; });
                menu.getMenu().add(0, 13, 3, "批量重命名")
                        .setOnMenuItemClickListener(item -> { batchRenameTags(); return true; });
            }
        } else {
            menu.getMenu().add(0, 1, 0, groups ? "新建标签组" : "新建标签")
                    .setOnMenuItemClickListener(item -> { createItem(); return true; });
            if (!groups) {
                menu.getMenu().add(0, 2, 1, emptyOnly ? "取消筛选为空标签" : "筛选为空的标签")
                        .setOnMenuItemClickListener(item -> {
                            emptyOnly = !emptyOnly;
                            updateToolbarUi();
                            applyFilterAndSort();
                            return true;
                        });
            }
        }
        menu.show();
        return menu;
    }

    private void createItem() {
        if (groups) {
            TagGroupUi.newGroup(this, id -> changed());
        } else {
            TagUi.input(this, "新建标签", "标签名", "", name -> TaskUi.notice(this, "新建标签", p -> {
                String clean = name == null ? "" : name.trim();
                if (clean.isEmpty()) throw new IllegalArgumentException("标签名称不能为空");
                try (android.database.Cursor existing = db.getReadableDatabase().rawQuery(
                        "SELECT 1 FROM tags WHERE name=? UNION SELECT 1 FROM tag_aliases WHERE alias=? LIMIT 1",
                        new String[]{clean, clean})) {
                    if (existing.moveToFirst()) throw new IllegalArgumentException("名称已被标签或别名使用");
                }
                if (db.createTag(clean) <= 0) throw new IllegalArgumentException("无法创建标签");
                return "已新建标签";
            }, this::changed));
        }
    }

    void enterSelectionMode() {
        if (!selectionMode) {
            selectionMode = true;
            if (searchExpanded) {
                MediaBrowseUi.hideSearchKeyboard(searchInput);
                searchInput.clearFocus();
            }
            updateToolbarUi();
            onSelectionUpdated();
        }
    }

    void enterSelectionMode(long firstId) {
        boolean entering = !selectionMode;
        if (entering) {
            selectionMode = true;
            if (searchExpanded) {
                MediaBrowseUi.hideSearchKeyboard(searchInput);
                searchInput.clearFocus();
            }
        }
        selected.add(firstId);
        if (selectionDrag != null) selectionDrag.tapped(firstId);
        updateToolbarUi();
        adapter.notifyDataSetChanged();
    }

    void onSelectionUpdated() {
        updateToolbarUi();
        int childCount = list.getChildCount();
        if (childCount <= 0) {
            adapter.notifyDataSetChanged();
            return;
        }
        int first = list.getFirstVisiblePosition();
        boolean refreshed = false;
        for (int i = 0; i < childCount; i++) {
            int pos = first + i;
            if (pos < 0 || pos >= rows.size()) continue;
            View child = list.getChildAt(i);
            if (child != null && child.getTag() instanceof Holder h) {
                bindSelectionVisual(h, rows.get(pos));
                refreshed = true;
            }
        }
        if (!refreshed) adapter.notifyDataSetChanged();
    }

    void toggleSelection(long id) {
        if (!selected.remove(id)) {
            selected.add(id);
        }
        if (selected.isEmpty()) {
            exitSelectionMode();
            return;
        }
        if (selectionDrag != null) selectionDrag.tapped(id);
        onSelectionUpdated();
    }

    void toggleSelectAll() {
        if (!selectionMode) return;
        if (rows.isEmpty() || selected.size() >= rows.size()) {
            exitSelectionMode();
            return;
        }
        for (int i = 0, n = rows.size(); i < n; i++) {
            selected.add(rows.get(i).id);
        }
        if (selectionDrag != null) selectionDrag.resetAnchor();
        onSelectionUpdated();
    }

    void exitSelectionMode() {
        if (selectionDrag != null) selectionDrag.resetAnchor();
        if (!selectionMode && selected.isEmpty()) return;
        selectionMode = false;
        selected.clear();
        updateToolbarUi();
        adapter.notifyDataSetChanged();
    }

    private void updateToolbarUi() {
        if (selectionMode) {
            backBtn.setText("✕");
            backBtn.setContentDescription("取消选择");
            titleView.setText(selected.size() + " / " + rows.size() + " ▾");
            titleView.setContentDescription("已选 " + selected.size() + " 项，共 " + rows.size() + " 项；点击全选或取消全选");
            titleView.setVisibility(View.VISIBLE);
            searchContainer.setVisibility(View.GONE);
            searchBtn.setVisibility(View.GONE);
            sortBtn.setVisibility(View.GONE);
        } else {
            backBtn.setText("←");
            backBtn.setContentDescription("返回");
            String label = groups ? "标签组管理" : (emptyOnly ? "标签管理 · 空标签" : "标签管理");
            titleView.setText(label);
            titleView.setContentDescription(null);
            titleView.setVisibility(searchExpanded ? View.GONE : View.VISIBLE);
            searchContainer.setVisibility(searchExpanded ? View.VISIBLE : View.GONE);
            searchBtn.setVisibility(View.VISIBLE);
            ToolbarIcons.searchToggle(searchBtn, searchExpanded, groups ? "标签组" : "标签");
            sortBtn.setVisibility(View.VISIBLE);
        }
    }

    private void updateEmptyText() {
        if (!currentQuery.isEmpty()) {
            empty.setText(groups ? "没有匹配的标签组" : "没有匹配的标签");
        } else if (!groups && emptyOnly) {
            empty.setText("没有为空的标签");
        } else {
            empty.setText(groups ? "还没有标签组，点右上角菜单新建" : "还没有标签，点右上角菜单新建");
        }
    }

    private List<Row> selectedRowsInVisibleOrder() {
        List<Row> out = new ArrayList<>(selected.size());
        for (int i = 0, n = rows.size(); i < n; i++) {
            Row r = rows.get(i);
            if (selected.contains(r.id)) out.add(r);
        }
        return out;
    }

    private void batchDeleteTags() {
        List<Long> ids = new ArrayList<>(selected);
        if (ids.isEmpty()) return;
        TagUi.confirm(this, "批量删除标签",
                "删除选中的 " + ids.size() + " 个标签？会从所有图片和标签组移除，保留图片。相关图片将进入更新元数据，手动保存时才会写入 XMP。",
                () -> TaskUi.notice(this, "批量删除标签", p -> {
                    int count = new TagGroups(db).deleteTags(ids);
                    return "已删除 " + count + " 个标签";
                }, () -> applyDeletionsLocally(ids, true)));
    }

    private void batchDeleteGroups() {
        List<Long> ids = new ArrayList<>(selected);
        if (ids.isEmpty()) return;
        TagUi.confirm(this, "批量删除标签组",
                "删除选中的 " + ids.size() + " 个标签组？仅删除分组关系，保留标签和图片标注。",
                () -> TaskUi.notice(this, "批量删除标签组", p -> {
                    int count = new TagGroups(db).deleteGroups(ids);
                    return "已删除 " + count + " 个标签组";
                }, () -> applyDeletionsLocally(ids, false)));
    }

    private void batchAddToGroup() {
        List<Long> ids = new ArrayList<>(selected);
        if (ids.isEmpty()) return;
        TagGroupUi.batchMembership(this, ids, true, this::onBatchAddedToGroup);
    }

    private void batchEditColor() {
        List<Long> ids = new ArrayList<>(selected);
        if (ids.isEmpty()) return;
        int initial = 0;
        for (Row r : selectedRowsInVisibleOrder()) {
            if (r.color != 0) {
                initial = r.color;
                break;
            }
        }
        TagColors.choose(this, "已选 " + ids.size() + " 个标签", initial, value -> {
            int resolved = value == 0 ? TagColors.randomColor() : value;
            TaskUi.notice(this, "批量修改标签颜色", p -> {
                int count = TagColors.saveBatch(db, ids, resolved);
                return "已更新 " + count + " 个标签颜色";
            }, () -> applyColorsLocally(ids, resolved));
        });
    }

    private void batchRenameTags() {
        List<Row> chosen = selectedRowsInVisibleOrder();
        if (chosen.isEmpty()) return;
        List<TagBatchRenameDialog.Target> targets = new ArrayList<>(chosen.size());
        for (Row r : chosen) targets.add(new TagBatchRenameDialog.Target(r.id, r.name));
        TagBatchRenameDialog.open(this, db, targets, this::applyRenamesLocally);
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    @Override
    protected void onStop() {
        selfBroadcasts = 0;
        super.onStop();
    }

    @Override
    protected void onFilesChanged() {
        if (selfBroadcasts > 0) {
            selfBroadcasts--;
            return;
        }
        reload();
    }

    @Override
    public void onBackPressed() {
        if (selectionMode) {
            exitSelectionMode();
            return;
        }
        if (searchExpanded) {
            toggleSearch();
            return;
        }
        super.onBackPressed();
    }

    void reload() {
        reloadCount++;
        int token = ++generation;
        TaskUi.interactionWorker.execute(() -> {
            List<Row> data = new ArrayList<>();
            Collator collator = Collator.getInstance(Locale.CHINA);
            TagSearchIndex.Snapshot snap = null;
            if (groups) {
                for (TagGroups.Group g : new TagGroups(db).groups()) {
                    Row row = new Row();
                    row.id = g.id;
                    row.name = g.name;
                    row.count = g.count;
                    row.createdAt = g.id;
                    row.sortKey = collator.getCollationKey(g.name == null ? "" : g.name);
                    data.add(row);
                }
            } else {
                snap = TagSearchIndex.snapshot(db.getReadableDatabase());
                for (Models.Tag t : new TagGroups(db).tags(TagGroups.ALL, "", 0)) {
                    Row row = new Row();
                    row.id = t.id;
                    row.name = t.name;
                    row.count = t.count;
                    row.color = t.color;
                    row.createdAt = t.createdAt;
                    row.sortKey = collator.getCollationKey(t.name == null ? "" : t.name);
                    data.add(row);
                }
            }
            final TagSearchIndex.Snapshot loadedSnap = snap;
            runOnUiThread(() -> {
                if (token != generation || isFinishing() || isDestroyed()) return;
                allRows.clear();
                allRows.addAll(data);
                searchSnapshot = loadedSnap;
                lastSearch = null;
                applyFilterAndSort();
            });
        });
    }

    void applyFilterAndSort() {
        uiHandler.removeCallbacks(debouncedSearch);
        final int token = ++filterGeneration;
        final String query = currentQuery;
        final boolean onlyEmpty = !groups && emptyOnly;
        final String sort = sortField();
        final boolean ascending = sortAscending();
        final List<Row> source = new ArrayList<>(allRows);
        final TagSearchIndex.Snapshot snap = searchSnapshot;
        final TagSearchIndex.SearchResult prev = lastSearch;

        if (!groups && !query.isEmpty() && snap != null) {
            TaskUi.interactionWorker.execute(() -> {
                if (token != filterGeneration) return;
                TagSearchIndex.SearchResult res = TagSearchIndex.search(snap, query, prev);
                List<Row> exact = new ArrayList<>();
                List<Row> prefix = new ArrayList<>();
                List<Row> contains = new ArrayList<>();
                for (int i = 0, n = source.size(); i < n; i++) {
                    Row r = source.get(i);
                    if (onlyEmpty && r.count != 0) continue;
                    int rank = res.rankOf(r.id);
                    if (rank < 0) continue;
                    if (rank == TagSearchIndex.RANK_EXACT) exact.add(r);
                    else if (rank == TagSearchIndex.RANK_PREFIX) prefix.add(r);
                    else contains.add(r);
                }
                Comparator<Row> cmp = rowComparator(sort, ascending);
                exact.sort(cmp);
                prefix.sort(cmp);
                contains.sort(cmp);
                List<Row> out = new ArrayList<>(exact.size() + prefix.size() + contains.size());
                out.addAll(exact);
                out.addAll(prefix);
                out.addAll(contains);
                runOnUiThread(() -> {
                    if (token != filterGeneration || isFinishing() || isDestroyed()) return;
                    lastSearch = res;
                    commitVisibleRows(out);
                });
            });
            return;
        }

        List<Row> out = new ArrayList<>(source.size());
        String needle = query.toLowerCase(Locale.ROOT);
        for (int i = 0, n = source.size(); i < n; i++) {
            Row r = source.get(i);
            if (onlyEmpty && r.count != 0) continue;
            if (!needle.isEmpty() && (r.name == null || !r.name.toLowerCase(Locale.ROOT).contains(needle))) continue;
            out.add(r);
        }
        out.sort(rowComparator(sort, ascending));
        commitVisibleRows(out);
    }

    private void commitVisibleRows(List<Row> next) {
        rows.clear();
        rows.addAll(next);
        if (selectionMode) {
            Set<Long> visibleIds = new HashSet<>(rows.size() * 2);
            for (int i = 0, n = rows.size(); i < n; i++) visibleIds.add(rows.get(i).id);
            selected.retainAll(visibleIds);
            if (selected.isEmpty()) {
                selectionMode = false;
                if (selectionDrag != null) selectionDrag.resetAnchor();
            }
        }
        updateToolbarUi();
        updateEmptyText();
        adapter.notifyDataSetChanged();
    }

    static Comparator<Row> rowComparator(String sort, boolean ascending) {
        return (a, b) -> {
            int cmp = 0;
            if ("count".equals(sort)) {
                cmp = Integer.compare(a.count, b.count);
            } else if ("created".equals(sort)) {
                cmp = Long.compare(a.createdAt, b.createdAt);
                if (cmp == 0) cmp = Long.compare(a.id, b.id);
            }
            if (cmp == 0) {
                if (a.sortKey != null && b.sortKey != null) {
                    cmp = a.sortKey.compareTo(b.sortKey);
                } else {
                    String an = a.name == null ? "" : a.name;
                    String bn = b.name == null ? "" : b.name;
                    cmp = an.compareToIgnoreCase(bn);
                }
            }
            if (cmp == 0) cmp = Long.compare(a.id, b.id);
            return ascending ? cmp : -cmp;
        };
    }

    private void notifyFilesChanged(boolean notifyMetadataQueue) {
        selfBroadcasts++;
        sendBroadcast(new Intent(getPackageName() + ".FILES_CHANGED").setPackage(getPackageName()));
        if (notifyMetadataQueue) MetadataQueue.changed(this);
    }

    void changed() {
        notifyFilesChanged(!groups);
        reload();
    }

    void applyColorsLocally(Collection<Long> ids, int color) {
        Set<Long> targetIds = new HashSet<>(ids);
        for (int i = 0, n = allRows.size(); i < n; i++) {
            Row r = allRows.get(i);
            if (targetIds.contains(r.id)) {
                r.color = color;
            }
        }
        if (selectionMode || !selected.isEmpty()) {
            exitSelectionMode();
        } else {
            adapter.notifyDataSetChanged();
        }
        notifyFilesChanged(false);
    }

    void onBatchAddedToGroup() {
        exitSelectionMode();
        notifyFilesChanged(false);
    }

    void applyDeletionsLocally(Collection<Long> ids, boolean deletedTags) {
        Set<Long> removed = new HashSet<>(ids);
        allRows.removeIf(r -> removed.contains(r.id));
        rows.removeIf(r -> removed.contains(r.id));
        selectionMode = false;
        selected.clear();
        if (selectionDrag != null) selectionDrag.resetAnchor();
        lastSearch = null;
        updateToolbarUi();
        updateEmptyText();
        adapter.notifyDataSetChanged();
        notifyFilesChanged(deletedTags);
        if (!groups) {
            refreshSearchSnapshotAsync(!currentQuery.isEmpty());
        }
    }

    void applyRenamesLocally(List<TagBatchRenameDialog.PreviewItem> items) {
        Map<Long, String> updates = new HashMap<>();
        if (items != null) {
            for (TagBatchRenameDialog.PreviewItem item : items) {
                if (item.changed && item.error == null) {
                    updates.put(item.id, item.newName);
                }
            }
        }
        if (!updates.isEmpty()) {
            Collator collator = Collator.getInstance(Locale.CHINA);
            for (int i = 0, n = allRows.size(); i < n; i++) {
                Row r = allRows.get(i);
                String nextName = updates.get(r.id);
                if (nextName != null) {
                    r.name = nextName;
                    r.sortKey = collator.getCollationKey(nextName);
                }
            }
        }
        selectionMode = false;
        selected.clear();
        if (selectionDrag != null) selectionDrag.resetAnchor();
        lastSearch = null;
        notifyFilesChanged(true);
        if (!groups && !currentQuery.isEmpty()) {
            refreshSearchSnapshotAsync(true);
        } else {
            applyFilterAndSort();
            if (!groups) refreshSearchSnapshotAsync(false);
        }
    }

    void applyGroupEditedLocally(long groupId, String newName, int memberCount) {
        boolean found = false;
        Collator collator = Collator.getInstance(Locale.CHINA);
        for (int i = 0, n = allRows.size(); i < n; i++) {
            Row r = allRows.get(i);
            if (r.id == groupId) {
                r.name = newName;
                r.count = memberCount;
                r.sortKey = collator.getCollationKey(newName == null ? "" : newName);
                found = true;
                break;
            }
        }
        notifyFilesChanged(false);
        if (found) {
            applyFilterAndSort();
        } else {
            reload();
        }
    }

    private void refreshSearchSnapshotAsync(boolean refilter) {
        final int token = ++snapshotGeneration;
        TaskUi.interactionWorker.execute(() -> {
            TagSearchIndex.Snapshot snap = TagSearchIndex.snapshot(db.getReadableDatabase());
            runOnUiThread(() -> {
                if (token != snapshotGeneration || isFinishing() || isDestroyed()) return;
                searchSnapshot = snap;
                lastSearch = null;
                if (refilter) applyFilterAndSort();
            });
        });
    }

    void edit(Row row) {
        if (groups) {
            TagGroupEditor.open(this, row.id, this::applyGroupEditedLocally);
            return;
        }
        TagUi.input(this, "重命名标签", "新名称", row.name, name -> TaskUi.notice(this, "重命名标签", p -> {
            if (!db.renameTag(row.id, name)) throw new IllegalArgumentException("名称已被标签或别名使用，或记录已变化");
            return "已重命名标签";
        }, () -> applyRenamesLocally(Collections.singletonList(
                new TagBatchRenameDialog.PreviewItem(row.id, row.name, name.trim(), true, null)))));
    }

    void remove(Row row) {
        TagUi.confirm(this, groups ? "删除标签组" : "删除标签",
                groups ? "删除“" + row.name + "”的分组关系，保留标签和图片标注。"
                        : "从所有图片和标签组移除“" + row.name + "”，保留图片。相关图片将进入更新元数据，手动保存时才会写入 XMP。",
                () -> TaskUi.notice(this, groups ? "删除标签组" : "删除标签", p -> {
                    if (groups) new TagGroups(db).delete(row.id);
                    else db.deleteTag(row.id);
                    return groups ? "已删除标签组" : "已删除标签";
                }, () -> applyDeletionsLocally(Collections.singleton(row.id), !groups)));
    }

    final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return rows.size(); }
        @Override public Row getItem(int n) { return rows.get(n); }
        @Override public long getItemId(int n) { return getItem(n).id; }

        @Override
        public View getView(int n, View recycled, ViewGroup parent) {
            Holder h = recycled != null ? (Holder) recycled.getTag() : null;
            if (h == null) {
                h = new Holder();
                h.row = new LinearLayout(TagManagementActivity.this);
                h.row.setGravity(Gravity.CENTER_VERTICAL);
                h.row.setPadding(Ui.dp(TagManagementActivity.this, 12), 0, Ui.dp(TagManagementActivity.this, 4), 0);
                h.row.setMinimumHeight(Ui.dp(TagManagementActivity.this, 64));
                LinearLayout words = TagUi.column(TagManagementActivity.this);
                h.row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
                h.name = Ui.muted(TagManagementActivity.this, "");
                h.name.setTextSize(16);
                h.name.setMaxLines(2);
                h.name.setEllipsize(TextUtils.TruncateAt.END);
                words.addView(h.name);
                h.count = Ui.muted(TagManagementActivity.this, "");
                h.count.setPadding(0, Ui.dp(TagManagementActivity.this, 3), 0, 0);
                words.addView(h.count);
                h.edit = ToolbarIcons.button(TagManagementActivity.this, "edit", "重命名", () -> {});
                h.edit.setImageDrawable(new ToolbarIcons.Icon("edit", getColor(R.color.text)));
                h.row.addView(h.edit);
                h.delete = ToolbarIcons.button(TagManagementActivity.this, "close", "删除", () -> {});
                h.delete.setImageDrawable(new ToolbarIcons.Icon("close", getColor(R.color.text)));
                h.row.addView(h.delete);
                h.row.setTag(h);
            }
            if (!groups && h.color == null) {
                h.color = ToolbarIcons.button(TagManagementActivity.this, "tag", "标签颜色", () -> {});
                h.row.addView(h.color, 1);
            }
            Row row = getItem(n);

            h.name.setText(row.name);
            h.count.setText(groups ? "组内标签：" + row.count : "带标签：" + row.count);
            h.count.setTextColor(getColor(R.color.accent));
            bindSelectionVisual(h, row);

            h.edit.setContentDescription((groups ? "编辑标签组：" : "重命名：") + row.name);
            h.delete.setContentDescription("删除：" + row.name);
            h.edit.setOnClickListener(v -> edit(row));
            h.delete.setOnClickListener(v -> remove(row));
            if (h.color != null) {
                h.color.setImageDrawable(new ToolbarIcons.Icon("tag", row.color == 0 ? getColor(R.color.text) : row.color));
                h.color.setContentDescription("标签颜色：" + row.name);
                h.color.setOnClickListener(v -> TagColors.edit(TagManagementActivity.this, row.id,
                        value -> applyColorsLocally(Collections.singleton(row.id), value)));
            }

            h.row.setOnLongClickListener(v -> {
                int pos = indexOfRow(row.id);
                if (pos >= 0 && selectionDrag != null) {
                    selectionDrag.begin(pos);
                } else {
                    Haptics.perform(v, HapticFeedbackConstants.LONG_PRESS);
                    if (selectionMode) toggleSelection(row.id);
                    else enterSelectionMode(row.id);
                }
                return true;
            });
            h.row.setOnClickListener(v -> {
                if (selectionMode) {
                    toggleSelection(row.id);
                    return;
                }
                if (groups) {
                    edit(row);
                } else {
                    LibraryQuery query = new LibraryQuery();
                    query.mode = "tag";
                    query.id = row.id;
                    startActivity(new Intent(TagManagementActivity.this, GalleryActivity.class)
                            .putExtra("query", query.json())
                            .putExtra("title", "# " + row.name));
                }
            });
            return h.row;
        }
    };

    private int indexOfRow(long id) {
        for (int i = 0, n = rows.size(); i < n; i++) {
            if (rows.get(i).id == id) return i;
        }
        return -1;
    }

    private void bindSelectionVisual(Holder h, Row row) {
        boolean isSelected = selectionMode && selected.contains(row.id);
        if (isSelected) {
            int accent = getColor(R.color.accent);
            if (!(h.row.getBackground() instanceof SelectedRowDrawable)) {
                h.row.setBackground(new SelectedRowDrawable(accent, Ui.dp(this, 4)));
            }
            h.row.setActivated(true);
            h.name.setTextColor(getColor(R.color.text));
            h.name.setAlpha(1f);
            h.name.setTypeface(null, Typeface.BOLD);
            h.count.setAlpha(1f);
        } else {
            if (h.row.getBackground() != null) h.row.setBackground(null);
            h.row.setActivated(false);
            h.name.setTextColor(row.count > 0 ? getColor(R.color.text) : getColor(R.color.muted));
            h.name.setAlpha(row.count > 0 ? 1f : .55f);
            h.name.setTypeface(null, Typeface.NORMAL);
            h.count.setAlpha(row.count > 0 ? 1f : .4f);
        }
        int trailingVis = selectionMode ? View.GONE : View.VISIBLE;
        h.edit.setVisibility(trailingVis);
        h.delete.setVisibility(trailingVis);
        if (h.color != null) h.color.setVisibility(trailingVis);
    }

    static final class SelectedRowDrawable extends Drawable {
        final int accentColor;
        final int fillColor;
        final int barWidthPx;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        SelectedRowDrawable(int accentColor, int barWidthPx) {
            this.accentColor = accentColor;
            this.fillColor = Color.argb(51, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor));
            this.barWidthPx = barWidthPx;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(fillColor);
            canvas.drawRect(b, paint);
            paint.setColor(accentColor);
            canvas.drawRect(b.left, b.top, b.left + barWidthPx, b.bottom, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    static final class Holder {
        LinearLayout row;
        TextView name, count;
        ImageButton edit, delete, color;
    }

    @Override
    protected void onDestroy() {
        generation++;
        filterGeneration++;
        snapshotGeneration++;
        if (selectionDrag != null) selectionDrag.finishDrag();
        uiHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
