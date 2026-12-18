package com.animeshelf.app;

import android.app.*;
import android.content.Intent;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;

/** Shared grouping, sorting, and edit dialog flows for model-to-library tag mappings. */
final class AssistMappingManager {
    static final String SORT_CATEGORY = "assistMapping";
    static final String[] SORT_KEYS = {"tag", "count", "feature"};
    static final String[] SORT_LABELS = {"图库标签名称", "模型特征数量", "模型特征名称"};

    record Group(Models.Tag tag, List<String> features) {}

    private final Activity activity;
    private final AssistStore store;
    private final Runnable changed;
    private AssistDialogs.Navigator navigation = new AssistDialogs.Navigator();
    private boolean saving;

    AssistMappingManager(Activity activity, AssistStore store, Runnable changed) {
        this.activity = activity;
        this.store = store;
        this.changed = changed;
    }

    static void open(Activity activity, AssistStore store, Runnable changed) {
        Intent intent = AssistMappingActivity.intent(activity, store == null ? AssistEngine.selected(activity) : store.engine);
        if (activity instanceof AssistActivity) {
            activity.startActivityForResult(intent, AssistActivity.MAPPING);
        } else {
            activity.startActivity(intent);
        }
    }

    static List<Group> groups(AssistStore store) {
        Map<Long, Group> grouped = new LinkedHashMap<>();
        // Read the entire mapping in one statement, including tags with multiple associations.
        try (var rows = store.library.getReadableDatabase().rawQuery(
                "SELECT t.id,t.name,m.feature FROM assist_mapping m JOIN tags t ON t.id=m.tag_id",null)) {
            while (rows.moveToNext()) {
                long id = rows.getLong(0);
                Group group = grouped.get(id);
                if (group == null) {
                    Models.Tag tag = new Models.Tag();
                    tag.id=id;
                    tag.name=rows.getString(1);
                    group = new Group(tag,new ArrayList<>());
                    grouped.put(id,group);
                }
                group.features().add(rows.getString(2));
            }
        }
        List<Group> result = new ArrayList<>(grouped.values());
        for (Group group : result) group.features().sort(String.CASE_INSENSITIVE_ORDER);
        result.sort(Comparator.comparing(group -> group.tag().name, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    static List<Group> sort(List<Group> source, String sortKey, boolean ascending) {
        List<Group> sorted = new ArrayList<>(source);
        Comparator<Group> byTag = Comparator.comparing(g -> g.tag().name, String.CASE_INSENSITIVE_ORDER);
        Comparator<Group> comparator;
        if ("count".equals(sortKey)) {
            comparator = Comparator.<Group>comparingInt(g -> g.features().size()).thenComparing(byTag);
        } else if ("feature".equals(sortKey)) {
            comparator = Comparator.<Group, String>comparing(
                    g -> g.features().isEmpty() ? "" : g.features().get(0),
                    String.CASE_INSENSITIVE_ORDER).thenComparing(byTag);
        } else {
            comparator = byTag;
        }
        if (!ascending) comparator = comparator.reversed();
        sorted.sort(comparator);
        return sorted;
    }

    void closeDialogs() {
        navigation.close();
    }

    private AssistDialogs.Navigator freshNav() {
        navigation.close();
        navigation = new AssistDialogs.Navigator();
        return navigation;
    }

    void addNew() {
        AssistDialogs.Navigator nav = freshNav();
        TaskUi.loadRead(activity, "读取映射选项", () -> new MappingOptions(libraryTags(), modelFeatures()),
                options -> showNewMapping(nav, options));
    }

    private record MappingOptions(List<Models.Tag> tags, List<AssistRank.Feature> features) {}

    private void showNewMapping(AssistDialogs.Navigator nav, MappingOptions options) {
        if (!nav.active()) return;
        LinearLayout body = dialogBody();
        LinearLayout header = titleRow(body);
        TextView title = Ui.title(activity, "新增标签映射", 17);
        title.setMaxLines(2);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1.1f));

        LinearLayout preview = new LinearLayout(activity);
        preview.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        TextView tagName = previewName(R.color.dialog_action);
        TextView arrow = Ui.muted(activity, " ← ");
        TextView featureName = previewName(R.color.semantic_success);
        preview.addView(tagName, new LinearLayout.LayoutParams(0, -2, 1));
        preview.addView(arrow);
        preview.addView(featureName, new LinearLayout.LayoutParams(0, -2, 1));
        preview.setVisibility(View.GONE);
        header.addView(preview, new LinearLayout.LayoutParams(0, -2, 1));

        LinearLayout columns = new LinearLayout(activity);
        body.addView(columns, new LinearLayout.LayoutParams(-1, 0, 1));
        Models.Tag[] tag = {null};
        AssistRank.Feature[] feature = {null};
        AlertDialog dialog = new GalleryDialogBuilder(activity).setView(body)
                .setNegativeButton("取消", null).setPositiveButton("确认", null).create();
        Runnable update = () -> {
            tagName.setText(tag[0] == null ? "" : tag[0].name);
            featureName.setText(feature[0] == null ? "" : feature[0].label);
            preview.setVisibility(tag[0] == null && feature[0] == null ? View.GONE : View.VISIBLE);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(tag[0] != null && feature[0] != null);
        };
        AssistMappingChoices<Models.Tag> tags = new AssistMappingChoices<>(activity, options.tags(), t -> t.name,
                "搜索图库标签", "", t -> { tag[0] = t; update.run(); });
        AssistMappingChoices<AssistRank.Feature> features = new AssistMappingChoices<>(activity, options.features(),
                this::featureLabel, "搜索模型特征", "", f -> { feature[0] = f; update.run(); });
        addColumn(columns, "图库标签", tags);
        View divider = new View(activity);
        divider.setBackgroundColor(activity.getColor(R.color.line));
        columns.addView(divider, new LinearLayout.LayoutParams(Ui.dp(activity, 1), -1));
        addColumn(columns, "模型特征（标签）", features);

        nav.push(dialog);
        body.requestFocus();
        update.run();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v ->
                save("新增", Set.of(feature[0].key()), tag[0]));
        fitChoices(dialog, columns);
    }

    private TextView previewName(int color) {
        TextView view = Ui.title(activity, "", 12);
        view.setTextColor(activity.getColor(color));
        view.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        view.setMaxLines(2);
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    private void addColumn(LinearLayout columns, String name, AssistMappingChoices<?> choices) {
        LinearLayout column = TagUi.column(activity);
        column.setPadding(Ui.dp(activity, 5), 0, Ui.dp(activity, 5), 0);
        column.addView(Ui.title(activity, name, 14));
        column.addView(choices.query, new LinearLayout.LayoutParams(-1, -2));
        choices.addResults(column);
        choices.list.setOnItemClickListener((parent, view, position, id) -> choices.pick(position, true));
        columns.addView(column, new LinearLayout.LayoutParams(0, -1, 1));
    }

    void chooseToEdit(List<Group> groups) {
        if (groups.isEmpty()) {
            Ui.toast(activity, "当前没有可修改的映射");
            return;
        }
        AssistDialogs.search(activity, freshNav(), "选择要修改的映射",
                "按图库标签或模型特征查找，点击一行进入修改。",
                groups,
                group -> group.tag().name + " ← " + String.join("、", group.features()),
                group -> edit(group, false));
    }

    void edit(Group group) {
        edit(group, true);
    }

    private void edit(Group group, boolean resetNav) {
        if (resetNav) freshNav();
        AssistDialogs.Navigator nav = navigation;
        Set<String> selected = new LinkedHashSet<>();
        String[] labels = group.features().stream()
                .map(feature -> group.tag().name + " ← " + feature)
                .toArray(String[]::new);
        LinearLayout body = dialogBody();
        LinearLayout header = titleRow(body);
        TextView title = Ui.title(activity, "当前图库标签：" + group.tag().name, 18);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(ToolbarIcons.button(activity, "add", "添加映射", () -> addFeature(nav, group.tag())));
        ListView list = new ListView(activity);
        list.setFastScrollEnabled(true);
        list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        list.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_list_item_multiple_choice, labels));
        body.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        list.setOnItemClickListener((p, v, pos, id) -> {
            if (!selected.remove(group.features().get(pos))) selected.add(group.features().get(pos));
        });
        LinearLayout footer = new LinearLayout(activity);
        body.addView(footer);
        Button change = AssistDialogs.button(activity, "更改映射对象");
        Button remove = AssistDialogs.button(activity, "删除映射");
        footer.addView(change, new LinearLayout.LayoutParams(0, -2, 1));
        footer.addView(remove, new LinearLayout.LayoutParams(0, -2, 1));
        AlertDialog dialog = new GalleryDialogBuilder(activity).setView(body).create();
        change.setOnClickListener(v -> {
            if (selected.isEmpty()) {
                Ui.toast(activity, "请先勾选要修改的映射");
                return;
            }
            Set<String> features = new LinkedHashSet<>(selected);
            String hint = features.size() == group.features().size()
                    ? "为当前所有映射中的模型特征（标签）选择要映射的图库标签"
                    : "为已选映射中的模型特征（标签）选择要映射的图库标签";
            TaskUi.loadRead(activity, "读取图库标签", this::libraryTags,
                    tags -> choose(nav, "修改映射", hint, "图库标签", tags, t -> t.name,
                            tag -> save("修改", features, tag)));
        });
        remove.setOnClickListener(v -> {
            if (selected.isEmpty()) {
                Ui.toast(activity, "请先选择要删除的映射");
                return;
            }
            Set<String> features = new LinkedHashSet<>(selected);
            AlertDialog confirmation = new GalleryDialogBuilder(activity)
                    .setTitle("删除 " + features.size() + " 项映射")
                    .setMessage("图库标签及已有图片标注会保留。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("确定", (d, w) -> unmapFeatures(features))
                    .create();
            nav.push(confirmation);
        });
        navigation.push(dialog);
        AssistDialogs.fitList(activity, dialog, list, .82f);
    }

    void confirmDeleteGroups(List<Group> targets) {
        if (targets.isEmpty()) {
            Ui.toast(activity, "请先选择要删除的映射");
            return;
        }
        Set<String> features = new LinkedHashSet<>();
        for (Group group : targets) features.addAll(group.features());
        AlertDialog confirmation = new GalleryDialogBuilder(activity)
                .setTitle("删除 " + targets.size() + " 组映射（共 " + features.size() + " 个模型特征）")
                .setMessage("图库标签及已有图片标注会保留。")
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", (d, w) -> unmapFeatures(features))
                .create();
        freshNav().push(confirmation);
    }

    private void addFeature(AssistDialogs.Navigator nav, Models.Tag tag) {
        TaskUi.loadRead(activity, "读取模型标签", this::modelFeatures, features ->
                choose(nav, "添加映射", "选择需要映射到当前图库标签的模型特征（标签）",
                        "模型特征", features, this::featureLabel,
                        feature -> save("新增", Set.of(feature.key()), tag)));
    }

    private List<AssistRank.Feature> selectable;
    private volatile String[] translated;

    String[] translations() {
        if (store.engine != AssistEngine.HARUKA) return null;
        if (translated == null) {
            try { translated = HarukaTranslations.load(activity); }
            catch (java.io.IOException ignored) { return null; }
        }
        return translated;
    }

    private synchronized List<AssistRank.Feature> modelFeatures() throws Exception {
        if (selectable != null) return selectable;
        translations();
        List<AssistRank.Feature> features = new ArrayList<>();
        for (var feature : AssistRank.load(activity,store.engine)) {
            if (AssistRank.linkable(feature)) features.add(feature);
        }
        features.sort(Comparator.comparing(AssistRank.Feature::key,String.CASE_INSENSITIVE_ORDER));
        selectable = Collections.unmodifiableList(features);
        return selectable;
    }

    private List<Models.Tag> libraryTags() {
        List<Models.Tag> tags = new ArrayList<>(TagDraft.load(store.library, List.of()).tags.values());
        tags.removeIf(tag -> AssistRank.reservedRating(tag.name));
        return tags;
    }

    private String featureLabel(AssistRank.Feature feature) {
        String[] dictionary = translated;
        String reference = dictionary == null ? null : dictionary[feature.id];
        String label = feature.label.equals(feature.key()) ? feature.label : feature.label + " · " + feature.key();
        return reference == null ? label : label + " · " + reference;
    }

    private LinearLayout dialogBody() {
        LinearLayout body = TagUi.column(activity);
        body.setPadding(Ui.dp(activity, 12), Ui.dp(activity, 6), Ui.dp(activity, 12), Ui.dp(activity, 4));
        body.setFocusableInTouchMode(true);
        return body;
    }

    private LinearLayout titleRow(LinearLayout body) {
        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(Ui.dp(activity, 48));
        body.addView(header, new LinearLayout.LayoutParams(-1, -2));
        return header;
    }

    private <T> void choose(AssistDialogs.Navigator nav, String title, String hint, String subject,
                            List<T> values, java.util.function.Function<T, String> label, Consumer<T> picked) {
        if (!nav.active()) return;
        LinearLayout body = dialogBody(), header = titleRow(body);
        TextView heading = Ui.title(activity, title, 18);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        AssistMappingChoices<T> choices = new AssistMappingChoices<>(activity, values, label, "搜索" + subject,
                hint, picked);
        choices.query.setVisibility(View.GONE);
        header.addView(choices.query, new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton search = ToolbarIcons.button(activity, "search", "搜索" + subject, () -> {});
        header.addView(search);
        search.setOnClickListener(v -> {
            boolean expand = choices.query.getVisibility() == View.GONE;
            heading.setVisibility(expand ? View.GONE : View.VISIBLE);
            choices.query.setVisibility(expand ? View.VISIBLE : View.GONE);
            search.setImageDrawable(new ToolbarIcons.Icon(expand ? "close" : "search", activity.getColor(R.color.text)));
            search.setContentDescription(expand ? "关闭搜索" : "搜索" + subject);
            if (expand) MediaBrowseUi.focusSearch(choices.query);
            else {
                MediaBrowseUi.hideSearchKeyboard(choices.query);
                choices.query.clearFocus();
                choices.query.setText("");
            }
        });
        choices.addResults(body);
        AlertDialog dialog = new GalleryDialogBuilder(activity).setView(body).setNegativeButton("取消", null).create();
        nav.push(dialog);
        body.requestFocus();
        fitChoices(dialog, choices.list);
    }

    private void fitChoices(AlertDialog dialog, View area) {
        AssistDialogs.fit(activity, dialog, area, Ui.dp(activity, 416), .85f);
        LinearLayout.LayoutParams bounds = (LinearLayout.LayoutParams) area.getLayoutParams();
        bounds.height = 0;
        bounds.weight = 1;
        area.setLayoutParams(bounds);
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
    }

    private void save(String action, Set<String> features, Models.Tag target) {
        mutate(action, () -> {
            for (String feature : features) store.link(feature, target.id);
        });
    }

    private void unmapFeatures(Set<String> features) {
        mutate("删除", () -> {
            for (String feature : features) store.unmapFeature(feature);
        });
    }

    private void mutate(String action, Runnable write) {
        if (saving) return;
        saving = true;
        AssistDialogs.Navigator nav = navigation;
        TaskUi.worker.execute(() -> {
            String error = null;
            try {
                var sql = store.db();
                sql.beginTransactionNonExclusive();
                try {
                    write.run();
                    sql.setTransactionSuccessful();
                } finally {
                    sql.endTransaction();
                }
            } catch (Exception failure) {
                error = SidecarManager.message(failure);
            }
            String message = error;
            activity.runOnUiThread(() -> {
                saving = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (message == null) {
                    nav.close();
                    changed.run();
                    Ui.toast(activity, action + "映射成功");
                } else Ui.toast(activity, action + "映射失败：" + message);
            });
        });
    }

}
