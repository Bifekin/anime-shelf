package com.animeshelf.app;

import android.app.*;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.LongConsumer;

/** Editing fixed members never applies image tags or materializes dynamic suggestions. */
final class TagGroupEditor {
    private static final long SEARCH_DEBOUNCE_MS = 60L;

    @FunctionalInterface
    interface SavedListener {
        void onSaved(long id, String name, int memberCount);
    }

    final Activity activity;
    final TagGroups store;
    final long id;
    final SavedListener saved;
    final Set<Long> selected = new LinkedHashSet<>();
    final List<Models.Tag> tags;
    final TagSearchIndex.Snapshot searchSnapshot;
    final AlertDialog dialog;
    final EditText name;
    final EditText search;
    final SeekBar recent, frequent;
    final TextView count;
    final ListView list;
    final TagChipAdapter adapter;
    boolean saving;

    private List<TagChipAdapter.Row> cachedRows = Collections.emptyList();
    private final Map<Long, int[]> tagPosition = new HashMap<>();
    private String currentQuery = "";
    private TagSearchIndex.SearchResult lastSearch;
    private int lastMeasuredWidth = -1;
    private final Handler searchHandler = new Handler(Looper.getMainLooper());
    private final Runnable applyDebouncedSearch = this::applySearch;

    private void applySearch() {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        if (!q.equals(currentQuery)) {
            currentQuery = q;
            render();
        }
    }

    static void open(Activity a, long group, LongConsumer saved) {
        open(a, group, (id, name, memberCount) -> saved.accept(id));
    }

    static void open(Activity a, long group, SavedListener saved) {
        TaskUi.loadRead(a, "读取标签组", () -> new Data(AppDatabase.get(a), group),
                data -> new TagGroupEditor(a, group, data, saved).show());
    }

    static final class Data {
        final TagGroups.Group group;
        final List<Models.Tag> tags;
        final Set<Long> selected = new LinkedHashSet<>();
        final TagSearchIndex.Snapshot searchSnapshot;

        Data(AppDatabase db, long id) {
            TagCatalogCache.Snapshot snap = TagCatalogCache.snapshot(db);
            searchSnapshot = TagSearchIndex.snapshot(db.getReadableDatabase());
            if (id > 0) {
                TagGroups.Group found = snap.groupsById.get(id);
                if (found == null) found = new TagGroups(db).get(id);
                if (found == null) throw new IllegalArgumentException("标签组已不存在");
                group = found;
                try (Cursor q = db.getReadableDatabase().rawQuery(
                        "SELECT tag_id FROM tag_group_items WHERE group_id=?",
                        new String[]{Long.toString(id)})) {
                    while (q.moveToNext()) selected.add(q.getLong(0));
                }
            } else {
                group = null;
            }
            tags = snap.allTags;
        }
    }

    TagGroupEditor(Activity a, long id, Data data, LongConsumer saved) {
        this(a, id, data, (groupId, groupName, memberCount) -> saved.accept(groupId));
    }

    TagGroupEditor(Activity a, long id, Data data, SavedListener saved) {
        activity = a;
        store = new TagGroups(AppDatabase.get(a));
        this.id = id;
        this.saved = saved;
        tags = data.tags;
        searchSnapshot = data.searchSnapshot;
        selected.addAll(data.selected);

        LinearLayout body = TagUi.column(a);
        body.setPadding(Ui.dp(a, 12), Ui.dp(a, 4), Ui.dp(a, 12), Ui.dp(a, 4));
        name = TagUi.field(a, "组名称");
        name.setText(data.group == null ? "" : data.group.name);
        body.addView(name);
        recent = slider(body, "最近标签数量", data.group == null ? 0 : data.group.recentCount);
        frequent = slider(body, "最常使用标签数量", data.group == null ? 0 : data.group.frequentCount);

        search = TagUi.field(a, "搜索标签或别名");
        search.setSingleLine(true);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                searchHandler.removeCallbacks(applyDebouncedSearch);
                String q = s == null ? "" : s.toString().trim().toLowerCase(Locale.ROOT);
                if (q.isEmpty()) {
                    if (!currentQuery.isEmpty()) {
                        currentQuery = "";
                        lastSearch = null;
                        render();
                    }
                    return;
                }
                searchHandler.postDelayed(applyDebouncedSearch, SEARCH_DEBOUNCE_MS);
            }
        });
        body.addView(search);

        count = Ui.muted(a, "");
        count.setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 4));
        body.addView(count);

        list = new SafeFastScrollListView(a) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                int heightDp = getResources().getConfiguration().screenHeightDp;
                int limit = Ui.dp(a, Math.max(88, Math.min(420, heightDp - 390)));
                if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
                    limit = Math.min(limit, MeasureSpec.getSize(heightSpec));
                }
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
            }
        };
        list.setDivider(null);
        list.setPadding(0, 0, 0, 0);
        list.setClipToPadding(false);
        list.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        list.setFastScrollEnabled(true);
        adapter = new TagChipAdapter(a, this::toggleChip);
        adapter.onLongClick = this::openTagGallery;
        list.setAdapter(adapter);
        adapter.compactFlow = true;
        body.addView(list, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        list.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int newWidth = r - l;
            if (newWidth != or - ol && newWidth != lastMeasuredWidth) {
                render();
            }
        });

        dialog = new AlertDialog.Builder(a)
                .setTitle(id == 0 ? "创建新组" : "编辑此组")
                .setView(body)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .create();
        dialog.setOnDismissListener(d -> searchHandler.removeCallbacks(applyDebouncedSearch));
        render();
    }

    SeekBar slider(LinearLayout body, String title, int value) {
        TextView label = Ui.muted(activity, "");
        label.setPadding(0, Ui.dp(activity, 8), 0, 0);
        body.addView(label);
        SeekBar bar = new SeekBar(activity);
        bar.setMax(50);
        bar.setProgress(value);
        bar.setContentDescription(title);
        body.addView(bar, new LinearLayout.LayoutParams(-1, Ui.dp(activity, 36)));
        label.setText(title + "：" + value);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar b) {}
            public void onStopTrackingTouch(SeekBar b) {}
            public void onProgressChanged(SeekBar b, int n, boolean user) {
                label.setText(title + "：" + n);
            }
        });
        return bar;
    }

    /** O(1) toggle: updates only the clicked chip in cached rows and visible view without re-measuring. */
    void toggleChip(long key) {
        if (saving) return;
        boolean nowSelected;
        if (!selected.remove(key)) {
            selected.add(key);
            nowSelected = true;
        } else {
            nowSelected = false;
        }
        count.setText("固定标签：" + selected.size());
        int[] pos = tagPosition.get(key);
        if (pos == null) return;
        int rowIndex = pos[0];
        int colIndex = pos[1];
        if (rowIndex < 0 || rowIndex >= cachedRows.size()) return;
        TagChipAdapter.Row row = cachedRows.get(rowIndex);
        if (colIndex < 0 || colIndex >= row.chips.size()) return;
        TagChipAdapter.Chip prev = row.chips.get(colIndex);
        TagChipAdapter.Chip updated = new TagChipAdapter.Chip(key, prev.label, nowSelected);
        row.chips.set(colIndex, updated);

        int first = list.getFirstVisiblePosition();
        int childIdx = rowIndex - first;
        if (childIdx >= 0 && childIdx < list.getChildCount()) {
            View rowView = list.getChildAt(childIdx);
            if (rowView != null && rowView.getTag() instanceof TagChipAdapter.Holder holder) {
                if (colIndex < holder.chips.size()) {
                    TextView chipView = holder.chips.get(colIndex);
                    chipView.setSelected(nowSelected);
                    chipView.setContentDescription(updated.description);
                    TagChipStyle.apply(chipView, updated.state, false);
                }
            }
        }
    }

    private List<Models.Tag> filteredTags() {
        if (currentQuery.isEmpty()) {
            lastSearch = null;
            return tags;
        }
        TagSearchIndex.SearchResult res = TagSearchIndex.search(searchSnapshot, currentQuery, lastSearch);
        lastSearch = res;
        if (res.isEmpty()) return Collections.emptyList();
        List<Models.Tag> exact = new ArrayList<>();
        List<Models.Tag> prefix = new ArrayList<>();
        List<Models.Tag> contains = new ArrayList<>();
        for (int i = 0, n = tags.size(); i < n; i++) {
            Models.Tag t = tags.get(i);
            int rank = res.rankOf(t.id);
            if (rank < 0) continue;
            if (rank == TagSearchIndex.RANK_EXACT) exact.add(t);
            else if (rank == TagSearchIndex.RANK_PREFIX) prefix.add(t);
            else contains.add(t);
        }
        List<Models.Tag> out = new ArrayList<>(exact.size() + prefix.size() + contains.size());
        out.addAll(exact);
        out.addAll(prefix);
        out.addAll(contains);
        return out;
    }

    void render() {
        List<Models.Tag> visible = filteredTags();
        List<TagChipAdapter.Chip> chips = new ArrayList<>(visible.size());
        for (int i = 0, n = visible.size(); i < n; i++) {
            Models.Tag tag = visible.get(i);
            chips.add(new TagChipAdapter.Chip(tag.id, tag.name, selected.contains(tag.id)));
        }
        List<TagChipAdapter.Row> rows = new ArrayList<>();
        Paint p = new Paint(3);
        p.setTypeface(TagChipStyle.TYPEFACE);
        p.setTextSize(TagChipAdapter.COMPACT_TEXT_SIZE * activity.getResources().getDisplayMetrics().scaledDensity);
        lastMeasuredWidth = list.getWidth();
        int width = Math.max(Ui.dp(activity, 100),
                lastMeasuredWidth > 0
                        ? lastMeasuredWidth - Ui.dp(activity, 16)
                        : Math.min(activity.getResources().getDisplayMetrics().widthPixels - Ui.dp(activity, 88),
                                Ui.dp(activity, 456)));
        String headerTitle = currentQuery.isEmpty() ? "全部标签" : "匹配标签（" + visible.size() + "）";
        TagChipAdapter.section(rows, headerTitle, chips, width, p, Ui.dp(activity, 14), Ui.dp(activity, 4));

        cachedRows = rows;
        tagPosition.clear();
        for (int r = 0, rn = rows.size(); r < rn; r++) {
            TagChipAdapter.Row row = rows.get(r);
            if (row.header != null) continue;
            for (int c = 0, cn = row.chips.size(); c < cn; c++) {
                tagPosition.put(row.chips.get(c).id, new int[]{r, c});
            }
        }
        adapter.items(rows);
        count.setText("固定标签：" + selected.size());
    }

    private Models.Tag findTag(long tagId) {
        for (int i = 0, n = tags.size(); i < n; i++) {
            Models.Tag t = tags.get(i);
            if (t.id == tagId) return t;
        }
        return null;
    }

    void openTagGallery(long tagId) {
        if (saving || activity.isFinishing() || activity.isDestroyed()) return;
        Models.Tag found = findTag(tagId);
        if (found == null) return;
        LibraryQuery query = new LibraryQuery();
        query.mode = "tag";
        query.id = found.id;
        activity.startActivity(new Intent(activity, GalleryActivity.class)
                .putExtra("query", query.json())
                .putExtra("title", "# " + found.name));
    }

    void show() {
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        dialog.getButton(-1).setOnClickListener(v -> commit());
    }

    void commit() {
        if (saving) return;
        String value = name.getText().toString().trim();
        if (value.isEmpty()) {
            name.setError("请输入组名称");
            return;
        }
        Set<Long> fixed = new LinkedHashSet<>(selected);
        int r = recent.getProgress(), f = frequent.getProgress();
        saving = true;
        enable(false);
        TaskUi.worker.execute(() -> {
            try {
                long result = store.saveDefinition(id, value, fixed, r, f);
                int memberCount = fixed.size();
                activity.runOnUiThread(() -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        dialog.dismiss();
                        saved.onSaved(result, value, memberCount);
                    }
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        saving = false;
                        enable(true);
                        name.setError(SidecarManager.message(error));
                    }
                });
            }
        });
    }

    void enable(boolean enabled) {
        name.setEnabled(enabled);
        search.setEnabled(enabled);
        recent.setEnabled(enabled);
        frequent.setEnabled(enabled);
        dialog.getButton(-1).setEnabled(enabled);
        dialog.getButton(-2).setEnabled(enabled);
        dialog.setCancelable(enabled);
    }
}
