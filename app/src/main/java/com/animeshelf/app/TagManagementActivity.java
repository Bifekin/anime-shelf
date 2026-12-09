package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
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
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.PopupWindow;
import android.widget.ScrollView;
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
    Button groupBtn;
    LinearLayout searchContainer;
    EditText searchInput;
    ImageButton clearSearchBtn;
    ImageButton searchBtn;
    ImageButton sortBtn;
    ImageButton moreBtn;

    final List<Row> allRows = new ArrayList<>();
    final List<Row> rows = new ArrayList<>();
    final Set<Long> selected = new LinkedHashSet<>();
    final List<TagGroups.Group> filterGroups = new ArrayList<>();
    long selectedGroupId = TagGroups.ALL;
    String selectedGroupLabel = "全部标签";
    Set<Long> groupMemberIds;
    boolean selectionMode;
    boolean searchExpanded;
    boolean emptyOnly;
    String currentQuery = "";
    int generation;
    int filterGeneration;
    int snapshotGeneration;
    int groupLoadGeneration;
    int reloadCount;
    private int selfBroadcasts;
    AbsListViewSelectionDrag<Long> selectionDrag;

    private TagSearchIndex.Snapshot searchSnapshot;
    private TagSearchIndex.SearchResult lastSearch;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable debouncedSearch = this::applyFilterAndSort;

    static final class Row {
        long id;
        String name;
        int count;
        int color;
        int aliasCount;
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
        Ui.setVectorIcon(backBtn, R.drawable.ic_nav_back);
        backBtn.setContentDescription("返回");
        top.addView(backBtn, new LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)));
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

        groupBtn = new Button(this, null, 0);
        groupBtn.setTextColor(Color.WHITE);
        groupBtn.setTextSize(18);
        groupBtn.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        groupBtn.setMinimumWidth(0);
        groupBtn.setMinWidth(0);
        groupBtn.setPadding(0, 0, 0, 0);
        groupBtn.setSingleLine(true);
        groupBtn.setEllipsize(TextUtils.TruncateAt.END);
        groupBtn.setBackgroundColor(Color.TRANSPARENT);
        ToolbarIcons.Icon downArrow = new ToolbarIcons.Icon("down", Color.WHITE);
        int arrowSize = Ui.dp(this, 14);
        downArrow.setBounds(0, 0, arrowSize, arrowSize);
        groupBtn.setCompoundDrawablesRelative(null, null, downArrow, null);
        groupBtn.setCompoundDrawablePadding(Ui.dp(this, 4));
        groupBtn.setOnClickListener(v -> chooseGroup());
        top.addView(groupBtn, new LinearLayout.LayoutParams(0, Ui.dp(this, 48), 1));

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
        selectionDrag = new AbsListViewSelectionDrag<>(list, new AbsListViewSelectionDrag.Host<>() {
            @Override public int itemCount() { return rows.size(); }
            @Override public Long itemKeyAt(int position) { return rows.get(position).id; }
            @Override public boolean isSelectionMode() { return selectionMode; }
            @Override public Set<Long> selectedKeys() { return selected; }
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

    PopupWindow chooseGroup() {
        if (groups || selectionMode) return null;
        List<Long> ids = new ArrayList<>(filterGroups.size() + 2);
        List<String> names = new ArrayList<>(filterGroups.size() + 2);
        ids.add(TagGroups.ALL);
        names.add("全部标签");
        ids.add(TagGroups.UNGROUPED);
        names.add("未分组");
        for (int i = 0, n = filterGroups.size(); i < n; i++) {
            TagGroups.Group g = filterGroups.get(i);
            ids.add(g.id);
            names.add(g.name + " (" + g.count + ")");
        }
        return ToolbarChoices.choose(this, groupBtn, names.toArray(new String[0]),
                ids.indexOf(selectedGroupId), index -> selectGroup(ids.get(index)));
    }

    void selectGroup(long groupId) {
        if (groups || selectedGroupId == groupId) return;
        selectedGroupId = groupId;
        selectedGroupLabel = resolveGroupLabel(groupId, filterGroups);
        if (selectionDrag != null) selectionDrag.resetAnchor();
        updateToolbarUi();
        if (groupId == TagGroups.ALL) {
            groupLoadGeneration++;
            groupMemberIds = null;
            applyFilterAndSort();
            return;
        }
        int token = ++groupLoadGeneration;
        TaskUi.interactionWorker.execute(() -> {
            Set<Long> members = loadGroupMemberIds(groupId);
            runOnUiThread(() -> {
                if (token != groupLoadGeneration || isFinishing() || isDestroyed()) return;
                groupMemberIds = members;
                applyFilterAndSort();
            });
        });
    }

    private String resolveGroupLabel(long groupId, List<TagGroups.Group> list) {
        if (groupId == TagGroups.ALL) return "全部标签";
        if (groupId == TagGroups.UNGROUPED) return "未分组";
        for (int i = 0, n = list.size(); i < n; i++) {
            TagGroups.Group g = list.get(i);
            if (g.id == groupId) return g.name;
        }
        return "全部标签";
    }

    private Set<Long> loadGroupMemberIds(long groupId) {
        if (groupId == TagGroups.ALL) return null;
        Set<Long> members = new HashSet<>();
        if (groupId == TagGroups.UNGROUPED) {
            try (Cursor c = db.getReadableDatabase().rawQuery(
                    "SELECT t.id FROM tags t WHERE NOT EXISTS (SELECT 1 FROM tag_group_items gi WHERE gi.tag_id=t.id)",
                    null)) {
                while (c.moveToNext()) members.add(c.getLong(0));
            }
        } else {
            try (Cursor c = db.getReadableDatabase().rawQuery(
                    "SELECT tag_id FROM tag_group_items WHERE group_id=?",
                    new String[]{Long.toString(groupId)})) {
                while (c.moveToNext()) members.add(c.getLong(0));
            }
        }
        return members;
    }

    PopupMenu showMoreMenu() {
        PopupMenu menu = new PopupMenu(this, moreBtn);
        if (selectionMode) {
            if (groups) {
                menu.getMenu().add(0, 20, 0, "批量删除")
                        .setOnMenuItemClickListener(item -> { batchDeleteGroups(); return true; });
            } else {
                menu.getMenu().add(0, 11, 0, "加入标签组")
                        .setOnMenuItemClickListener(item -> { batchAddToGroup(); return true; });
                menu.getMenu().add(0, 13, 1, "重命名")
                        .setOnMenuItemClickListener(item -> { batchRenameTags(); return true; });
                menu.getMenu().add(0, 12, 2, "修改颜色")
                        .setOnMenuItemClickListener(item -> { batchEditColor(); return true; });
                menu.getMenu().add(0, 10, 3, "删除标签")
                        .setOnMenuItemClickListener(item -> { batchDeleteTags(); return true; });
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
            SelectionUi.applyCloseButton(backBtn, "取消选择", null);
            SelectionUi.bindCountButton(titleView, selected.size(), rows.size(), "项", this::toggleSelectAll);
            titleView.setVisibility(View.VISIBLE);
            groupBtn.setVisibility(View.GONE);
            searchContainer.setVisibility(View.GONE);
            searchBtn.setVisibility(View.GONE);
            sortBtn.setVisibility(View.GONE);
        } else {
            Ui.setVectorIcon(backBtn, R.drawable.ic_nav_back);
            backBtn.setContentDescription("返回");
            backBtn.setTooltipText("返回");
            if (groups) {
                titleView.setText("标签组管理");
                titleView.setContentDescription(null);
                titleView.setOnClickListener(null);
                titleView.setClickable(false);
                titleView.setVisibility(searchExpanded ? View.GONE : View.VISIBLE);
                groupBtn.setVisibility(View.GONE);
            } else {
                String label = emptyOnly ? selectedGroupLabel + " · 空标签" : selectedGroupLabel;
                groupBtn.setText(label);
                groupBtn.setContentDescription("选择标签组：" + selectedGroupLabel);
                groupBtn.setVisibility(searchExpanded ? View.GONE : View.VISIBLE);
                titleView.setVisibility(View.GONE);
            }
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
        } else if (!groups && selectedGroupId != TagGroups.ALL) {
            empty.setText("当前分组暂无标签");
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
        TagBatchActions.deleteTags(this, db, ids, () -> applyDeletionsLocally(ids, true));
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
        TagBatchActions.addToGroup(this, ids, this::onBatchAddedToGroup);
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
        TagBatchActions.editColor(this, db, ids, initial, resolved -> applyColorsLocally(ids, resolved));
    }

    private void batchRenameTags() {
        List<Row> chosen = selectedRowsInVisibleOrder();
        if (chosen.isEmpty()) return;
        List<TagBatchRenameDialog.Target> targets = new ArrayList<>(chosen.size());
        for (Row r : chosen) targets.add(new TagBatchRenameDialog.Target(r.id, r.name));
        TagBatchActions.rename(this, db, targets, this::applyRenamesLocally);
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
        final long requestedGroupId = selectedGroupId;
        TaskUi.interactionWorker.execute(() -> {
            List<Row> data = new ArrayList<>();
            Collator collator = Collator.getInstance(Locale.CHINA);
            TagSearchIndex.Snapshot snap = null;
            List<TagGroups.Group> loadedGroups = Collections.emptyList();
            long resolvedGroupId = requestedGroupId;
            Set<Long> loadedMembers = null;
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
                Map<Long, Integer> aliasCounts = db.getTagAliasCounts();
                TagGroups groupStore = new TagGroups(db);
                loadedGroups = groupStore.groups();
                if (resolvedGroupId > 0) {
                    boolean found = false;
                    for (TagGroups.Group g : loadedGroups) {
                        if (g.id == resolvedGroupId) {
                            found = true;
                            break;
                        }
                    }
                    if (!found) resolvedGroupId = TagGroups.ALL;
                }
                loadedMembers = loadGroupMemberIds(resolvedGroupId);
                for (Models.Tag t : groupStore.tags(TagGroups.ALL, "", 0)) {
                    Row row = new Row();
                    row.id = t.id;
                    row.name = t.name;
                    row.count = t.count;
                    row.color = t.color;
                    row.aliasCount = aliasCounts.getOrDefault(t.id, 0);
                    row.createdAt = t.createdAt;
                    row.sortKey = collator.getCollationKey(t.name == null ? "" : t.name);
                    data.add(row);
                }
            }
            final TagSearchIndex.Snapshot loadedSnap = snap;
            final List<TagGroups.Group> finalGroups = loadedGroups;
            final long finalGroupId = resolvedGroupId;
            final Set<Long> finalMembers = loadedMembers;
            runOnUiThread(() -> {
                if (token != generation || isFinishing() || isDestroyed()) return;
                allRows.clear();
                allRows.addAll(data);
                searchSnapshot = loadedSnap;
                if (!groups) {
                    filterGroups.clear();
                    filterGroups.addAll(finalGroups);
                    selectedGroupId = finalGroupId;
                    selectedGroupLabel = resolveGroupLabel(finalGroupId, filterGroups);
                    groupMemberIds = finalMembers;
                }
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
        final Set<Long> allowedGroupIds = (!groups && selectedGroupId != TagGroups.ALL) ? groupMemberIds : null;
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
                    if (allowedGroupIds != null && !allowedGroupIds.contains(r.id)) continue;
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
            if (allowedGroupIds != null && !allowedGroupIds.contains(r.id)) continue;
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
        if (!groups) {
            final long currentGroup = selectedGroupId;
            final int token = ++groupLoadGeneration;
            TaskUi.interactionWorker.execute(() -> {
                List<TagGroups.Group> updatedGroups = new TagGroups(db).groups();
                Set<Long> members = loadGroupMemberIds(currentGroup);
                runOnUiThread(() -> {
                    if (token != groupLoadGeneration || isFinishing() || isDestroyed()) return;
                    filterGroups.clear();
                    filterGroups.addAll(updatedGroups);
                    selectedGroupLabel = resolveGroupLabel(selectedGroupId, filterGroups);
                    groupMemberIds = members;
                    if (selectedGroupId != TagGroups.ALL) applyFilterAndSort();
                    else updateToolbarUi();
                });
            });
        }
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
            Map<Long, Integer> aliasCounts = groups ? Collections.emptyMap() : db.getTagAliasCounts();
            for (int i = 0, n = allRows.size(); i < n; i++) {
                Row r = allRows.get(i);
                String nextName = updates.get(r.id);
                if (nextName != null) {
                    r.name = nextName;
                    r.sortKey = collator.getCollationKey(nextName);
                    if (!groups) r.aliasCount = aliasCounts.getOrDefault(r.id, 0);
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
        TagBatchActions.renameSingle(this, db, row.id, row.name, newName -> applyRenamesLocally(
                Collections.singletonList(new TagBatchRenameDialog.PreviewItem(
                        row.id, row.name, newName, !newName.equals(row.name), null))));
    }

    PopupMenu showRowMenu(View anchor, Row row) {
        PopupMenu menu = new PopupMenu(this, anchor);
        String aliasLabel = row.aliasCount > 0 ? "管理别名 (" + row.aliasCount + ")" : "管理别名";
        menu.getMenu().add(0, 1, 0, aliasLabel);
        menu.getMenu().add(0, 2, 1, "重命名");
        menu.getMenu().add(0, 3, 2, "所属标签组");
        menu.getMenu().add(0, 4, 3, "修改颜色");
        menu.getMenu().add(0, 5, 4, "删除标签");
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    openAliasManager(row);
                    return true;
                case 2:
                    edit(row);
                    return true;
                case 3:
                    TagGroupUi.membership(this, row.id, this::reload);
                    return true;
                case 4:
                    TagColors.edit(this, row.id, value -> applyColorsLocally(Collections.singleton(row.id), value));
                    return true;
                case 5:
                    remove(row);
                    return true;
                default:
                    return false;
            }
        });
        menu.show();
        return menu;
    }

    AlertDialog openAliasManager(Row row) {
        LinearLayout body = TagUi.column(this);
        body.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));

        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText aliasInput = TagUi.field(this, "输入别名");
        inputRow.addView(aliasInput, new LinearLayout.LayoutParams(0, -2, 1));
        Button addBtn = Ui.button(this, "添加");
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(-2, Ui.dp(this, 44));
        addLp.leftMargin = Ui.dp(this, 8);
        inputRow.addView(addBtn, addLp);
        body.addView(inputRow);

        TextView errorView = Ui.muted(this, "");
        errorView.setTextColor(getColor(R.color.semantic_danger));
        errorView.setTextSize(12);
        errorView.setSingleLine(true);
        errorView.setEllipsize(TextUtils.TruncateAt.END);
        errorView.setPadding(Ui.dp(this, 2), Ui.dp(this, 4), Ui.dp(this, 2), Ui.dp(this, 4));
        errorView.setVisibility(View.GONE);
        body.addView(errorView);

        TextView emptyAlias = Ui.muted(this, "暂无历史别名");
        emptyAlias.setPadding(Ui.dp(this, 2), Ui.dp(this, 12), Ui.dp(this, 2), Ui.dp(this, 12));
        body.addView(emptyAlias);

        ScrollView scroll = new ScrollView(this);
        LinearLayout chipRows = TagUi.column(this);
        scroll.addView(chipRows, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, -2);
        scrollLp.topMargin = Ui.dp(this, 6);
        body.addView(scroll, scrollLp);

        List<String> aliases = new ArrayList<>(db.getTagAliases(row.id));
        boolean[] mutated = {false};

        Runnable[] renderRef = new Runnable[1];
        renderRef[0] = () -> {
            chipRows.removeAllViews();
            row.aliasCount = aliases.size();
            if (aliases.isEmpty()) {
                emptyAlias.setVisibility(View.VISIBLE);
                scroll.setVisibility(View.GONE);
                return;
            }
            emptyAlias.setVisibility(View.GONE);
            scroll.setVisibility(View.VISIBLE);
            int maxWidth = Math.max(Ui.dp(this, 220),
                    getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 88));
            int gap = Ui.dp(this, 6);
            int chipPadH = Ui.dp(this, 10);
            int chipPadV = Ui.dp(this, 5);
            Paint measure = new Paint(Paint.ANTI_ALIAS_FLAG);
            measure.setTextSize(13 * getResources().getDisplayMetrics().scaledDensity);
            LinearLayout currentLine = null;
            int used = 0;
            for (int i = 0; i < aliases.size(); i++) {
                String alias = aliases.get(i);
                int estWidth = (int) Math.ceil(measure.measureText(alias)) + chipPadH * 2 + Ui.dp(this, 26);
                if (currentLine == null || (used > 0 && used + estWidth > maxWidth)) {
                    currentLine = new LinearLayout(this);
                    currentLine.setOrientation(LinearLayout.HORIZONTAL);
                    currentLine.setGravity(Gravity.CENTER_VERTICAL);
                    LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(-1, -2);
                    if (chipRows.getChildCount() > 0) lineLp.topMargin = gap;
                    chipRows.addView(currentLine, lineLp);
                    used = 0;
                }
                LinearLayout pill = new LinearLayout(this);
                pill.setOrientation(LinearLayout.HORIZONTAL);
                pill.setGravity(Gravity.CENTER_VERTICAL);
                pill.setPadding(chipPadH, chipPadV, Ui.dp(this, 6), chipPadV);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(getColor(R.color.surface));
                bg.setCornerRadius(Ui.dp(this, 14));
                bg.setStroke(Ui.dp(this, 1), getColor(R.color.line));
                pill.setBackground(bg);

                TextView label = new TextView(this);
                label.setText(alias);
                label.setTextSize(13);
                label.setTextColor(getColor(R.color.text));
                label.setSingleLine(true);
                label.setEllipsize(TextUtils.TruncateAt.END);
                pill.addView(label);

                TextView removeBtn = new TextView(this);
                removeBtn.setText("×");
                removeBtn.setTextSize(15);
                removeBtn.setTextColor(getColor(R.color.muted));
                removeBtn.setGravity(Gravity.CENTER);
                removeBtn.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 4), 0);
                removeBtn.setContentDescription("删除别名：" + alias);
                removeBtn.setClickable(true);
                removeBtn.setFocusable(true);
                removeBtn.setOnClickListener(v -> {
                    if (db.deleteTagAlias(row.id, alias)) {
                        aliases.remove(alias);
                        mutated[0] = true;
                        errorView.setVisibility(View.GONE);
                        renderRef[0].run();
                    }
                });
                pill.addView(removeBtn);

                LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(-2, -2);
                if (used > 0) pillLp.leftMargin = gap;
                currentLine.addView(pill, pillLp);
                used += estWidth + gap;
            }
        };

        aliasInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                errorView.setVisibility(View.GONE);
            }
        });

        addBtn.setOnClickListener(v -> {
            String value = aliasInput.getText().toString().trim();
            AppDatabase.AliasResult result = db.addTagAlias(row.id, value);
            if (result.status == AppDatabase.AliasStatus.ADDED) {
                aliasInput.setText("");
                errorView.setVisibility(View.GONE);
                aliases.clear();
                aliases.addAll(db.getTagAliases(row.id));
                mutated[0] = true;
                renderRef[0].run();
                return;
            }
            String err;
            switch (result.status) {
                case EMPTY:
                    err = "请输入别名";
                    break;
                case SAME_AS_CURRENT:
                    err = "与当前标签名相同";
                    break;
                case ALREADY_EXISTS:
                    err = "该别名已存在";
                    break;
                case CONFLICT_TAG:
                    err = "已被标签「" + result.conflictName + "」使用";
                    break;
                case CONFLICT_ALIAS:
                    err = "已被标签「" + result.conflictName + "」的别名使用";
                    break;
                default:
                    err = "无法添加别名";
                    break;
            }
            errorView.setText(err);
            errorView.setVisibility(View.VISIBLE);
        });

        renderRef[0].run();
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("管理别名 · " + row.name)
                .setView(body)
                .setPositiveButton("完成", null)
                .create();
        dialog.setOnDismissListener(d -> {
            if (mutated[0]) {
                adapter.notifyDataSetChanged();
                notifyFilesChanged(false);
                refreshSearchSnapshotAsync(!currentQuery.isEmpty());
            }
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        return dialog;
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
            if (!groups && h.more == null) {
                h.more = ToolbarIcons.button(TagManagementActivity.this, "more", "更多操作", () -> {});
                h.more.setImageDrawable(new ToolbarIcons.Icon("more", getColor(R.color.text)));
                h.row.addView(h.more);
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
            if (h.more != null) {
                h.more.setContentDescription("更多操作：" + row.name);
                h.more.setOnClickListener(v -> showRowMenu(v, row));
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
        if (h.more != null) h.more.setVisibility(trailingVis);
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
        ImageButton edit, delete, color, more;
    }

    @Override
    protected void onDestroy() {
        generation++;
        filterGeneration++;
        snapshotGeneration++;
        groupLoadGeneration++;
        if (selectionDrag != null) selectionDrag.finishDrag();
        uiHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
