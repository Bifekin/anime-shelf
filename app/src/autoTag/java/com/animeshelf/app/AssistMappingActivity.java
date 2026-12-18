package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.PopupWindow;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Standalone management screen for library-tag to model-feature mappings with search, sort, and CRUD actions. */
public final class AssistMappingActivity extends BaseGalleryActivity {
    static final String EXTRA_ENGINE = "assistEngine";

    private AssistStore store;
    private AssistMappingManager manager;

    private View backButton;
    private TextView titleView;
    private EditText searchInput;
    private ImageButton searchButton;
    private ImageButton sortButton;
    private ImageButton addButton;
    private SearchWrap categories;
    private int category;
    private int loadRevision;
    private static final String[] TYPES = {"全部", "普通标签", "角色", "画师"};
    private ImageButton moreButton;
    private TextView summaryView;
    private TextView headerTagView;
    private TextView headerFeatureView;
    private ListView listView;
    private TextView emptyView;
    private MappingTableAdapter adapter;
    AbsListViewSelectionDrag<Long> selectionDrag;

    private List<AssistMappingManager.Group> allGroups = Collections.emptyList();
    private List<AssistMappingManager.Group> visibleGroups = new ArrayList<>();
    private Map<String, String> featureLabels = Collections.emptyMap();
    private final Set<Long> selectedTagIds = new LinkedHashSet<>();

    private boolean selecting;
    private boolean searchExpanded;
    private String searchQuery = "";
    private boolean mutated;

    static Intent intent(Context context, AssistEngine engine) {
        Intent i = new Intent(context, AssistMappingActivity.class);
        if (engine != null) i.putExtra(EXTRA_ENGINE, engine.name());
        return i;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Ui.prepare(this);
        super.onCreate(savedInstanceState);

        AssistEngine engine = AssistEngine.selected(this);
        String requested = getIntent().getStringExtra(EXTRA_ENGINE);
        if (requested != null) {
            try {
                engine = AssistEngine.valueOf(requested);
            } catch (IllegalArgumentException ignored) {}
        }
        store = new AssistStore(AppDatabase.get(this), engine);
        manager = new AssistMappingManager(this, store, this::onMappingMutated);

        if (savedInstanceState != null) {
            category = savedInstanceState.getInt("category", 0);
            searchQuery = savedInstanceState.getString("searchQuery", "");
            searchExpanded = savedInstanceState.getBoolean("searchExpanded", !searchQuery.isEmpty());
            selecting = savedInstanceState.getBoolean("selecting", false);
            mutated = savedInstanceState.getBoolean("mutated", false);
            long[] ids = savedInstanceState.getLongArray("selectedTagIds");
            if (ids != null) for (long id : ids) selectedTagIds.add(id);
            if (mutated) setResult(RESULT_OK);
        }

        LinearLayout root = TagUi.column(this);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(GalleryTone.of(this).page);
        setContentView(root);
        Ui.blueChrome(this, root);

        LinearLayout toolbar = Ui.toolbar(this, "标签映射", null, null);
        backButton = toolbar.getChildAt(0);
        backButton.setOnClickListener(v -> handleBackNavigation());
        titleView = (TextView) toolbar.getChildAt(1);
        titleView.setOnClickListener(v -> {
            if (!selecting) return;
            toggleSelectAllVisible();
        });

        searchInput = MediaBrowseUi.searchInput(this, "映射", "搜索图库标签、模型原文或译名", searchQuery);
        searchInput.setVisibility(View.GONE);
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            hideKeyboard();
            searchInput.clearFocus();
            return true;
        });
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                searchQuery = s.toString();
                applyFilterAndSort();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        toolbar.addView(searchInput, 2, new LinearLayout.LayoutParams(0, Ui.dp(this, 40), 1));

        searchButton = ToolbarIcons.button(this, "search", "搜索映射", this::toggleSearch);
        searchButton.setImageDrawable(new ToolbarIcons.Icon("search", Color.WHITE));
        toolbar.addView(searchButton);

        sortButton = ToolbarIcons.button(this, "sort", "排序", this::openSort);
        sortButton.setImageDrawable(new ToolbarIcons.Icon("sort", Color.WHITE));
        toolbar.addView(sortButton);

        addButton = ToolbarIcons.button(this, "add", "新增映射", manager::addNew);
        toolbar.addView(addButton);
        moreButton = ToolbarIcons.button(this, "more", "更多选项", this::openMoreMenu);
        moreButton.setImageDrawable(new ToolbarIcons.Icon("more", Color.WHITE));
        toolbar.addView(moreButton);

        root.addView(toolbar);
        categories = new SearchWrap(this);
        int margin = Ui.dp(this, 12);
        categories.setPadding(margin, Ui.dp(this, 8), margin, 0);
        for (int i=0; i<TYPES.length; i++) {
            final int type = i;
            TextView button = new TextView(this);
            button.setText(TYPES[i]);
            button.setOnClickListener(v -> {
                if (selecting || category == type) return;
                category = type;
                updateCategories();
                applyFilterAndSort();
                listView.setSelection(0);
            });
            categories.addView(button, new LinearLayout.LayoutParams(-2, -2));
        }
        updateCategories();
        root.addView(categories, new LinearLayout.LayoutParams(-1, -2));
        summaryView = Ui.muted(this, "");
        summaryView.setTextSize(12);
        summaryView.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        summaryView.setBackgroundColor(GalleryTone.of(this).card);
        root.addView(summaryView, new LinearLayout.LayoutParams(-1, -2));

        addHorizontalDivider(root);
        root.addView(buildTableHeader(), new LinearLayout.LayoutParams(-1, -2));
        addHorizontalDivider(root);

        FrameLayout body = new FrameLayout(this);
        listView = new SafeFastScrollListView(this);
        listView.setFastScrollEnabled(true);
        listView.setDividerHeight(Ui.dp(this, 1));
        adapter = new MappingTableAdapter();
        listView.setAdapter(adapter);
        selectionDrag = new AbsListViewSelectionDrag<>(listView, new AbsListViewSelectionDrag.Host<>() {
            @Override public int itemCount() { return visibleGroups.size(); }
            @Override public Long itemKeyAt(int position) { return visibleGroups.get(position).tag().id; }
            @Override public boolean isSelectionMode() { return selecting; }
            @Override public Set<Long> selectedKeys() { return selectedTagIds; }
            @Override public void enterSelectionMode() { AssistMappingActivity.this.enterSelectionMode(null); }
            @Override public void onSelectionUpdated() { renderToolbar(); adapter.notifyDataSetChanged(); }
            @Override public void exitSelectionMode() { AssistMappingActivity.this.exitSelectionMode(); }
        });
        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= visibleGroups.size()) return;
            AssistMappingManager.Group group = visibleGroups.get(position);
            if (selecting) {
                toggleSelection(group.tag().id);
            } else {
                manager.edit(group);
            }
        });
        listView.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= visibleGroups.size()) return false;
            selectionDrag.begin(position);
            return true;
        });
        body.addView(listView, new FrameLayout.LayoutParams(-1, -1));

        emptyView = Ui.muted(this, "");
        emptyView.setTextSize(14);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(Ui.dp(this, 24), Ui.dp(this, 24), Ui.dp(this, 24), Ui.dp(this, 24));
        emptyView.setVisibility(View.GONE);
        body.addView(emptyView, new FrameLayout.LayoutParams(-1, -1));

        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        renderToolbar();
        reload();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("category", category);
        outState.putString("searchQuery", searchQuery);
        outState.putBoolean("searchExpanded", searchExpanded);
        outState.putBoolean("selecting", selecting);
        outState.putBoolean("mutated", mutated);
        long[] ids = new long[selectedTagIds.size()];
        int i = 0;
        for (long id : selectedTagIds) ids[i++] = id;
        outState.putLongArray("selectedTagIds", ids);
    }

    @Override
    protected void onDestroy() {
        if (manager != null) manager.closeDialogs();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        handleBackNavigation();
    }

    private void handleBackNavigation() {
        if (selecting) {
            exitSelectionMode();
        } else if (searchExpanded) {
            toggleSearch();
        } else {
            finish();
        }
    }

    private void addHorizontalDivider(LinearLayout parent) {
        View line = new View(this);
        line.setBackgroundColor(getColor(R.color.line));
        parent.addView(line, new LinearLayout.LayoutParams(-1, Ui.dp(this, 1)));
    }

    private LinearLayout buildTableHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(GalleryTone.of(this).raised);
        int padH = Ui.dp(this, 12), padV = Ui.dp(this, 9);

        headerTagView = new TextView(this);
        headerTagView.setText("图库标签");
        headerTagView.setTextColor(getColor(R.color.text));
        headerTagView.setTextSize(13);
        headerTagView.setTypeface(null, Typeface.BOLD);
        headerTagView.setFocusable(true);
        headerTagView.setOnClickListener(v -> sortBy("tag"));
        headerTagView.setPadding(padH, padV, Ui.dp(this, 8), padV);

        View vDivider = new View(this);
        vDivider.setBackgroundColor(getColor(R.color.line));

        headerFeatureView = new TextView(this);
        headerFeatureView.setText("模型特征（标签）");
        headerFeatureView.setTextColor(getColor(R.color.text));
        headerFeatureView.setTextSize(13);
        headerFeatureView.setTypeface(null, Typeface.BOLD);
        headerFeatureView.setFocusable(true);
        headerFeatureView.setOnClickListener(v -> sortBy("feature"));
        headerFeatureView.setPadding(padH, padV, padH, padV);

        header.addView(headerTagView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(vDivider, new LinearLayout.LayoutParams(Ui.dp(this, 1), ViewGroup.LayoutParams.MATCH_PARENT));
        header.addView(headerFeatureView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.8f));
        return header;
    }

    private void onMappingMutated() {
        mutated = true;
        setResult(RESULT_OK);
        sendBroadcast(new Intent(getPackageName() + ".FILES_CHANGED").setPackage(getPackageName()));
        selectedTagIds.clear();
        selecting = false;
        renderToolbar();
        reload();
    }

    private void updateCategories() {
        for (int i=0; i<categories.getChildCount(); i++) {
            TextView button = (TextView)categories.getChildAt(i);
            ActionStyle.similarFilter(button, category == i);
            button.setSelected(category == i);
        }
    }

    void reload() {
        int request = ++loadRevision;
        TaskUi.load(this, "读取标签映射", () -> {
            List<AssistMappingManager.Group> loaded = AssistMappingManager.groups(store);
            Set<String> wanted = new LinkedHashSet<>();
            for (var group : loaded) wanted.addAll(group.features());
            Map<String, String> labels = new HashMap<>();
            if (!wanted.isEmpty()) {
                try {
                    String[] translations = manager.translations();
                    for (AssistRank.Feature feature : AssistRank.load(this, store.engine)) {
                        if (!wanted.remove(feature.key())) continue;
                        String translated = translations == null ? null : translations[feature.id];
                        labels.put(feature.key(), translated == null ? feature.label : feature.label + " · " + translated);
                        if (wanted.isEmpty()) break;
                    }
                } catch (java.io.IOException e) {
                    android.util.Log.w("TagMappings","Vocabulary unavailable",e);
                }
            }
            return new LoadResult(loaded, labels);
        }, data -> {
            if (request != loadRevision || isFinishing() || isDestroyed()) return;
            allGroups = data.groups;
            featureLabels = data.labels;
            Set<Long> liveIds = new LinkedHashSet<>();
            for (AssistMappingManager.Group g : allGroups) liveIds.add(g.tag().id);
            selectedTagIds.retainAll(liveIds);
            if (selecting && allGroups.isEmpty()) selecting = false;
            renderToolbar();
            applyFilterAndSort();
        });
    }

    private static final class LoadResult {
        final List<AssistMappingManager.Group> groups;
        final Map<String, String> labels;
        LoadResult(List<AssistMappingManager.Group> groups, Map<String, String> labels) {
            this.groups = groups;
            this.labels = labels;
        }
    }

    private void applyFilterAndSort() {
        SharedPreferences prefs = getSharedPreferences("display", 0);
        String sortKey = prefs.getString(AssistMappingManager.SORT_CATEGORY + "Sort", AssistMappingManager.SORT_KEYS[0]);
        boolean ascending = prefs.getBoolean(AssistMappingManager.SORT_CATEGORY + "Ascending", true);

        String query = searchQuery == null ? "" : searchQuery.trim().toLowerCase(Locale.ROOT);
        List<AssistMappingManager.Group> filtered = new ArrayList<>();
        for (AssistMappingManager.Group group : allGroups) {
            if (category == 0) {
                if (matchesQuery(group, query)) filtered.add(group);
                continue;
            }
            List<String> keys = new ArrayList<>();
            for (String feature : group.features()) {
                int type = feature.startsWith("character:") ? 2 : feature.startsWith("artist:") ? 3 : 1;
                if (type == category) keys.add(feature);
            }
            if (!keys.isEmpty()) {
                var subset = new AssistMappingManager.Group(group.tag(), keys);
                if (matchesQuery(subset, query)) filtered.add(subset);
            }
        }
        visibleGroups = AssistMappingManager.sort(filtered, sortKey, ascending);
        adapter.submit(visibleGroups);
        if (selecting) renderToolbar();

        updateHeaderIndicators(sortKey, ascending);
        updateSummary(query);
        if (visibleGroups.isEmpty()) {
            emptyView.setText(allGroups.isEmpty()
                    ? "还没有标签映射，点右上角 ＋ 新增"
                    : "没有匹配的标签映射");
            emptyView.setVisibility(View.VISIBLE);
        } else {
            emptyView.setVisibility(View.GONE);
        }
    }

    private boolean matchesQuery(AssistMappingManager.Group group, String query) {
        if (query.isEmpty()) return true;
        if (group.tag().name.toLowerCase(Locale.ROOT).contains(query)) return true;
        for (String feature : group.features()) {
            if (feature.toLowerCase(Locale.ROOT).contains(query)) return true;
            String label = featureLabels.get(feature);
            if (label != null && label.toLowerCase(Locale.ROOT).contains(query)) return true;
        }
        return false;
    }

    private void sortBy(String key) {
        SharedPreferences prefs = getSharedPreferences("display", 0);
        String category = AssistMappingManager.SORT_CATEGORY;
        String current = prefs.getString(category + "Sort", null);
        boolean ascending = !key.equals(current) || !prefs.getBoolean(category + "Ascending", true);
        prefs.edit().putString(category + "Sort", key).putBoolean(category + "Ascending", ascending).apply();
        applyFilterAndSort();
    }

    private void updateHeaderIndicators(String sortKey, boolean ascending) {
        boolean tagActive = !"feature".equals(sortKey);
        headerTagView.setSelected(tagActive);
        headerFeatureView.setSelected(!tagActive);
        headerTagView.setTextColor(getColor(tagActive ? R.color.dialog_action : R.color.text));
        headerFeatureView.setTextColor(getColor(tagActive ? R.color.text : R.color.dialog_action));
        String arrow = ascending ? " ↑" : " ↓";
        if ("tag".equals(sortKey)) {
            headerTagView.setText("图库标签" + arrow);
            headerFeatureView.setText("模型特征（标签）");
        } else if ("count".equals(sortKey)) {
            headerTagView.setText("图库标签（按数量" + arrow + "）");
            headerFeatureView.setText("模型特征（标签）");
        } else if ("feature".equals(sortKey)) {
            headerTagView.setText("图库标签");
            headerFeatureView.setText("模型特征（标签）" + arrow);
        } else {
            headerTagView.setText("图库标签");
            headerFeatureView.setText("模型特征（标签）");
        }
    }

    private void updateSummary(String query) {
        if (query.isEmpty() && category == 0) {
            int totalFeatures = 0;
            for (var g : visibleGroups) totalFeatures += g.features().size();
            summaryView.setText(allGroups.size() + " 个图库标签 · " + totalFeatures + " 个模型特征");
        } else {
            summaryView.setText("匹配 " + visibleGroups.size() + " / " + allGroups.size() + " 个图库标签");
        }
    }

    void toggleSearch() {
        if (selecting) return;
        searchExpanded = !searchExpanded;
        if (!searchExpanded) {
            hideKeyboard();
            searchInput.setText("");
            searchInput.clearFocus();
        }
        renderToolbar();
        if (searchExpanded) {
            searchInput.requestFocus();
            searchInput.post(() -> {
                if (searchInput.isAttachedToWindow() && searchExpanded && !selecting && !isFinishing()) {
                    InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT);
                }
            });
        }
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && searchInput != null) imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
    }

    PopupWindow openSort() {
        return ToolbarChoices.sort(this, sortButton, AssistMappingManager.SORT_CATEGORY,
                AssistMappingManager.SORT_KEYS, AssistMappingManager.SORT_LABELS, true, this::applyFilterAndSort);
    }

    PopupMenu openMoreMenu() {
        PopupMenu menu = new PopupMenu(this, moreButton);
        Menu items = menu.getMenu();
        items.setGroupDividerEnabled(true);
        if (selecting) {
            List<AssistMappingManager.Group> chosen = selectedGroups();
            items.add(1, 1, 0, "修改所选").setEnabled(chosen.size() == 1).setOnMenuItemClickListener(item -> {
                if (chosen.size() == 1) manager.edit(chosen.get(0));
                return true;
            });
            items.add(1, 2, 1, "删除所选").setEnabled(!chosen.isEmpty()).setOnMenuItemClickListener(item -> {
                manager.confirmDeleteGroups(chosen);
                return true;
            });
        } else {
            items.add(1, 2, 1, "修改映射").setEnabled(!visibleGroups.isEmpty());
            items.add(1, 3, 2, "删除映射").setEnabled(!visibleGroups.isEmpty());
            menu.setOnMenuItemClickListener(item -> {
                switch (item.getItemId()) {
                    case 2:
                        manager.chooseToEdit(visibleGroups);
                        return true;
                    case 3:
                        enterSelectionMode("请选择要删除的映射行，点击右上角更多选项确认删除");
                        return true;
                    default:
                        return false;
                }
            });
        }
        menu.show();
        return menu;
    }

    private void enterSelectionMode(String hint) {
        if (allGroups.isEmpty()) {
            Ui.toast(this, "当前没有映射");
            return;
        }
        if (searchExpanded) {
            hideKeyboard();
            searchInput.clearFocus();
        }
        selecting = true;
        renderToolbar();
        adapter.notifyDataSetChanged();
        if (hint != null) Ui.toast(this, hint);
    }

    private void exitSelectionMode() {
        if (selectionDrag != null) selectionDrag.resetAnchor();
        selecting = false;
        selectedTagIds.clear();
        renderToolbar();
        adapter.notifyDataSetChanged();
    }

    private void toggleSelection(long tagId) {
        if (!selectedTagIds.remove(tagId)) selectedTagIds.add(tagId);
        if (selectedTagIds.isEmpty()) {
            exitSelectionMode();
            return;
        }
        if (selectionDrag != null) selectionDrag.tapped(tagId);
        renderToolbar();
        adapter.notifyDataSetChanged();
    }

    private boolean allVisibleSelected() {
        for (AssistMappingManager.Group g : visibleGroups) {
            if (!selectedTagIds.contains(g.tag().id)) return false;
        }
        return !visibleGroups.isEmpty();
    }

    private void toggleSelectAllVisible() {
        if (allVisibleSelected()) {
            for (AssistMappingManager.Group g : visibleGroups) selectedTagIds.remove(g.tag().id);
        } else {
            for (AssistMappingManager.Group g : visibleGroups) selectedTagIds.add(g.tag().id);
        }
        if (selectionDrag != null) selectionDrag.resetAnchor();
        if (selectedTagIds.isEmpty()) {
            exitSelectionMode();
            return;
        }
        renderToolbar();
        adapter.notifyDataSetChanged();
    }

    private List<AssistMappingManager.Group> selectedGroups() {
        List<AssistMappingManager.Group> chosen = new ArrayList<>();
        for (AssistMappingManager.Group g : visibleGroups) {
            if (selectedTagIds.contains(g.tag().id)) chosen.add(g);
        }
        return chosen;
    }

    private void renderToolbar() {
        boolean showSearch = searchExpanded && !selecting;
        if (backButton instanceof TextView tv) {
            if (selecting) {
                SelectionUi.applyCloseButton(tv, "取消选择", null);
            } else {
                Ui.setVectorIcon(tv, R.drawable.ic_nav_back);
                tv.setContentDescription(getString(R.string.common_back));
                tv.setTooltipText(getString(R.string.common_back));
            }
        }
        if (selecting) {
            int total = Math.max(visibleGroups.size(), selectedTagIds.size());
            SelectionUi.bindCountButton(titleView, selectedTagIds.size(), total, "项", this::toggleSelectAllVisible);
        } else {
            titleView.setText("标签映射");
            MarqueeTitleUi.enable(titleView);
            titleView.setContentDescription(null);
            titleView.setOnClickListener(null);
            titleView.setClickable(false);
        }
        titleView.setVisibility(showSearch ? View.GONE : View.VISIBLE);
        searchInput.setVisibility(showSearch ? View.VISIBLE : View.GONE);
        categories.setVisibility(selecting ? View.GONE : View.VISIBLE);
        addButton.setVisibility(selecting || showSearch ? View.GONE : View.VISIBLE);
        searchButton.setVisibility(selecting ? View.GONE : View.VISIBLE);
        sortButton.setVisibility(selecting ? View.GONE : View.VISIBLE);
        ToolbarIcons.searchToggle(searchButton, searchExpanded, "映射");
    }

    private static final class RowHolder {
        final TextView tagView;
        final TextView countView;
        final TextView featuresView;
        RowHolder(TextView tagView, TextView countView, TextView featuresView) {
            this.tagView = tagView;
            this.countView = countView;
            this.featuresView = featuresView;
        }
    }

    private final class MappingTableAdapter extends BaseAdapter {
        private List<AssistMappingManager.Group> items = Collections.emptyList();

        void submit(List<AssistMappingManager.Group> next) {
            items = next;
            notifyDataSetChanged();
        }

        @Override public int getCount() { return items.size(); }

        @Override public String getItem(int position) {
            AssistMappingManager.Group g = items.get(position);
            return g.tag().name + " " + String.join("、", g.features());
        }

        @Override public long getItemId(int position) { return items.get(position).tag().id; }

        @Override
        public View getView(int position, View recycled, ViewGroup parent) {
            LinearLayout row;
            RowHolder holder;
            if (recycled instanceof LinearLayout && recycled.getTag() instanceof RowHolder) {
                row = (LinearLayout) recycled;
                holder = (RowHolder) recycled.getTag();
            } else {
                row = new LinearLayout(AssistMappingActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                int padH = Ui.dp(AssistMappingActivity.this, 12);
                int padV = Ui.dp(AssistMappingActivity.this, 7);

                LinearLayout leftCol = TagUi.column(AssistMappingActivity.this);
                leftCol.setPadding(padH, padV, Ui.dp(AssistMappingActivity.this, 8), padV);

                TextView tagView = new TextView(AssistMappingActivity.this);
                tagView.setTextColor(getColor(R.color.text));
                tagView.setTextSize(14);
                tagView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                tagView.setMaxLines(2);
                tagView.setEllipsize(TextUtils.TruncateAt.END);
                leftCol.addView(tagView);

                TextView countView = Ui.muted(AssistMappingActivity.this, "");
                countView.setTextSize(11.5f);
                countView.setPadding(0, Ui.dp(AssistMappingActivity.this, 2), 0, 0);
                leftCol.addView(countView);

                View vDivider = new View(AssistMappingActivity.this);
                vDivider.setBackgroundColor(getColor(R.color.line));

                TextView featuresView = new TextView(AssistMappingActivity.this);
                featuresView.setTextColor(getColor(R.color.muted));
                featuresView.setTextSize(13);
                featuresView.setPadding(padH, padV, padH, padV);

                row.addView(leftCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(vDivider, new LinearLayout.LayoutParams(Ui.dp(AssistMappingActivity.this, 1), ViewGroup.LayoutParams.MATCH_PARENT));
                row.addView(featuresView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.8f));
                holder = new RowHolder(tagView, countView, featuresView);
                row.setTag(holder);
            }
            AssistMappingManager.Group group = items.get(position);
            boolean checked = selecting && selectedTagIds.contains(group.tag().id);
            row.setBackgroundColor(checked ? getColor(R.color.nav_pill_active) : Color.TRANSPARENT);
            holder.tagView.setText(checked ? "✓ " + group.tag().name : group.tag().name);
            holder.countView.setText(group.features().size() + " 个特征");
            StringBuilder labels = new StringBuilder();
            for (String key : group.features()) {
                if (labels.length() > 0) labels.append("、");
                String caption = featureLabels.get(key);
                labels.append(key);
                if (caption != null && caption.contains(" · ")) labels.append(" · ").append(caption.substring(caption.lastIndexOf(" · ")+3));
            }
            holder.featuresView.setText(labels);
            return row;
        }
    }
}
