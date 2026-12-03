package com.animeshelf.app;

import android.app.*;
import android.content.Intent;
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
        for (var mapping : store.mappings().entrySet()) {
            Models.Tag tag = store.library.getTag(mapping.getValue());
            if (tag == null) continue;
            grouped.computeIfAbsent(tag.id, k -> new Group(tag, new ArrayList<>())).features().add(mapping.getKey());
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
        freshNav();
        pickFeature(null);
    }

    void chooseToEdit(List<Group> groups) {
        if (groups.isEmpty()) {
            Ui.toast(activity, "当前没有可修改的映射");
            return;
        }
        AssistDialogs.search(activity, freshNav(), "选择要修改的映射",
                "按图库标签或模型特征查找，点击一行进入修改。",
                groups,
                group -> group.tag().name + " · " + String.join("、", group.features()),
                group -> edit(group, false));
    }

    void edit(Group group) {
        edit(group, true);
    }

    private void edit(Group group, boolean resetNav) {
        if (resetNav) freshNav();
        Set<String> selected = new LinkedHashSet<>();
        String[] labels = group.features().stream()
                .map(feature -> feature + " → " + group.tag().name)
                .toArray(String[]::new);
        LinearLayout body = TagUi.column(activity);
        body.setPadding(Ui.dp(activity, 12), 0, Ui.dp(activity, 12), Ui.dp(activity, 4));
        body.addView(Ui.muted(activity, "选择要更改或移除的模型标签，可上下滚动浏览。"));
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
        Button change = AssistDialogs.button(activity, "更改图库标签");
        Button add = AssistDialogs.button(activity, "添加模型标签");
        Button remove = AssistDialogs.button(activity, "移除所选映射");
        for (Button button : List.of(change, add, remove)) {
            footer.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        }
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(group.tag().name + " · 模型标签映射")
                .setView(body)
                .create();
        change.setOnClickListener(v -> {
            if (selected.isEmpty()) {
                Ui.toast(activity, "请先选择模型标签");
                return;
            }
            pickTag("为当前所选的模型标签更改图库标签，选择要映射的图库标签。",
                    tag -> save(new LinkedHashSet<>(selected), tag));
        });
        add.setOnClickListener(v -> pickFeature(group.tag()));
        remove.setOnClickListener(v -> {
            if (selected.isEmpty()) {
                Ui.toast(activity, "请先选择模型标签");
                return;
            }
            AlertDialog confirmation = new AlertDialog.Builder(activity)
                    .setTitle("移除 " + selected.size() + " 项映射")
                    .setMessage("图库标签及已有图片标注会保留。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("确定", (d, w) -> unmapFeatures(new LinkedHashSet<>(selected)))
                    .create();
            navigation.push(confirmation);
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
        AlertDialog confirmation = new AlertDialog.Builder(activity)
                .setTitle("删除 " + targets.size() + " 组映射（共 " + features.size() + " 个模型特征）")
                .setMessage("图库标签及已有图片标注会保留。")
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", (d, w) -> unmapFeatures(features))
                .create();
        freshNav().push(confirmation);
    }

    private void pickFeature(Models.Tag target) {
        TaskUi.load(activity, "读取模型标签", () -> {
            Map<String, AssistRank.Feature> unique = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (AssistEngine engine : AssistEngine.values()) {
                for (AssistRank.Feature feature : AssistRank.load(activity, engine)) {
                    if (AssistRank.linkable(feature)) unique.putIfAbsent(feature.key(), feature);
                }
            }
            return new ArrayList<>(unique.values());
        }, features -> AssistDialogs.search(
                activity,
                navigation,
                "选择模型标签",
                target == null
                        ? "选择需要关联到图库标签的模型标签。"
                        : "为当前图库标签增加模型标签映射，选择需要映射的模型标签。",
                features,
                feature -> feature.label + " · " + feature.key(),
                feature -> {
                    if (target == null) {
                        pickTag("选择该模型标签要映射的图库标签。", tag -> save(Set.of(feature.key()), tag));
                    } else {
                        save(Set.of(feature.key()), target);
                    }
                }));
    }

    private void pickTag(String hint, Consumer<Models.Tag> picked) {
        TaskUi.load(activity, "读取图库标签",
                () -> new ArrayList<>(TagDraft.load(store.library, List.of()).tags.values()),
                tags -> {
                    tags.removeIf(tag -> AssistRank.reservedRating(tag.name));
                    AssistDialogs.search(activity, navigation, "选择图库标签", hint, tags, tag -> tag.name, picked);
                });
    }

    private void save(Set<String> features, Models.Tag target) {
        TaskUi.load(activity, "保存标签映射", () -> {
            var sql = store.db();
            sql.beginTransactionNonExclusive();
            try {
                for (String feature : features) store.link(feature, target.id);
                sql.setTransactionSuccessful();
                return true;
            } finally {
                sql.endTransaction();
            }
        }, done -> {
            navigation.close();
            changed.run();
        });
    }

    private void unmapFeatures(Set<String> features) {
        TaskUi.load(activity, "保存映射", () -> {
            var sql = store.db();
            sql.beginTransactionNonExclusive();
            try {
                for (String feature : features) store.unmapFeature(feature);
                sql.setTransactionSuccessful();
                return true;
            } finally {
                sql.endTransaction();
            }
        }, done -> {
            navigation.close();
            changed.run();
        });
    }
}
