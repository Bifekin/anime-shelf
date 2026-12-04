package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.Menu;
import android.view.SubMenu;
import android.view.View;
import android.widget.AbsListView;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

/** Owns recommendation list presentation, sticky group headers, scan progress, menu, and batch apply/undo. */
final class AssistBatchPresenter {
    private final AssistActivity activity;
    private final AssistStateHolder state;
    private final AssistReviewController review;

    private TextView status;
    private Button scan;
    private ImageButton apply;
    private TextView confirmed;
    private TextView batchStatus;
    private ListView rows;
    private AssistRecommendationAdapter recommendationRows;
    private TextView pinnedGroup;
    private int pinnedPosition = -1;
    private NavigableMap<Integer, String> groups = new TreeMap<>();
    private List<String> renderedRowKeys = java.util.Collections.emptyList();

    private final Set<String> hiddenKeys = new HashSet<>();
    private final Set<String> hiddenFeatures = new HashSet<>();
    private final Set<Long> hiddenTags = new HashSet<>();
    private final Map<Integer, Integer> libraryTitles = new HashMap<>();
    private final Map<Integer, String> referenceTitles = new HashMap<>();
    private final Map<Integer, String> confidenceScores = new HashMap<>();

    private AutoTagStore.Scan scanJob;
    private boolean applying;
    private boolean loadingTranslations;

    AssistBatchPresenter(AssistActivity activity, AssistStateHolder state, AssistReviewController review) {
        this.activity = activity;
        this.state = state;
        this.review = review;
    }

    void bindViews(TextView status, Button scan, ImageButton apply, TextView confirmed,
                   TextView batchStatus, ListView rows, TextView pinnedGroup) {
        this.status = status;
        this.scan = scan;
        this.apply = apply;
        this.confirmed = confirmed;
        this.batchStatus = batchStatus;
        this.rows = rows;
        this.pinnedGroup = pinnedGroup;
        this.recommendationRows = new AssistRecommendationAdapter(activity);
        rows.setAdapter(recommendationRows);
        pinnedGroup.setOnClickListener(v -> {
            if (pinnedPosition >= 0) rows.performItemClick(null, pinnedPosition, rows.getItemIdAtPosition(pinnedPosition));
        });
        rows.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int scrollState) {}
            @Override public void onScroll(AbsListView view, int first, int visible, int count) { updatePinnedGroup(); }
        });
    }

    boolean isApplying() { return applying; }

    TextView createGroupView() {
        return recommendationRows != null
                ? recommendationRows.createGroupView()
                : new AssistRecommendationAdapter(activity).createGroupView();
    }

    void showStatus(String message) {
        if (status != null) status.setText(message);
    }

    void updateScanAction(boolean readFailed) {
        if (scan == null) return;
        boolean running = AssistScanService.running;
        boolean pending = !readFailed && activity.currentResult().indexed < activity.currentImages().size();
        scan.setVisibility(running || pending ? View.VISIBLE : View.GONE);
        if (running) scan.setText("暂停识别");
        else if (pending) {
            scan.setText(scanJob != null && activity.currentSpec().equals(scanJob.scope) && !"DONE".equals(scanJob.state)
                    ? "继续识别" : "识别这批图片");
        }
    }

    void showProgress(AutoTagStore.Scan job, boolean readFailed) {
        scanJob = job;
        updateScanAction(readFailed);
        String spec = activity.currentSpec();
        boolean mine = job != null && spec.equals(job.scope);
        boolean live = mine && AssistScanService.running && job.token.equals(AssistScanService.liveToken);
        if (live && job.active()) state.sessionTaskToken = job.token;
        if (readFailed) return;
        String note = AssistScanService.running
                ? (AssistScanService.pausing ? "正在暂停…"
                : live ? (job.preparing >= 0 ? "准备模型 " + job.preparing + "%" : "识别中 · 已处理 " + job.done + " / " + job.total + " 张")
                : "正在识别其他图片")
                : mine ? (job.active() ? "上次识别已中断，可继续" : job.message) : "";
        if (live && job.active() && !AssistScanService.pausing && job.preparing < 0 && !job.message.isEmpty()) {
            note += "\n" + job.message;
        }
        AssistRank.Result res = activity.currentResult();
        if (res.indexed > 0 && !live && (job == null || !job.token.equals(state.sessionTaskToken))) {
            String previous = AssistScanService.running ? note : mine && !"DONE".equals(job.state) ? withoutTiming(note) : "";
            note = "已读取本地识别缓存，无需重新推理" + (previous.isEmpty() ? "" : "\n" + previous);
        }
        List<Models.MediaItem> images = activity.currentImages();
        showStatus(activity.currentEngine().title + "\n本批已识别 " + res.indexed + " 张"
                + (images.size() > res.indexed ? " · 待扫描 " + (images.size() - res.indexed) + " 张" : "")
                + (activity.currentIds().size() > images.size() ? "\n已跳过视频或无法访问的图片" : "")
                + (note.isEmpty() ? "" : "\n" + note));
    }

    private static String withoutTiming(String message) {
        List<String> kept = new ArrayList<>();
        for (String line : message.split("\n")) {
            if (!line.contains("同图热身后对照") && !line.startsWith("CPU 平均 ")
                    && !line.startsWith("NPU＋CPU 平均 ") && !line.startsWith("GPU＋CPU 平均 ")
                    && !line.startsWith("本次使用 ")) {
                kept.add(line);
            }
        }
        return String.join("\n", kept);
    }

    static void modelDialog(Activity a, AssistEngine engine, Runnable official, Runnable mirror, Runnable local) {
        new AlertDialog.Builder(a).setTitle("准备 " + engine.title)
                .setMessage("首次使用需要下载约 " + Math.round(AssistModel.size(engine) / 1000000f) + " MB 的模型。"
                        + (engine == AssistEngine.PIXAI ? "此模型识别较慢，建议先试一小批。" : "")
                        + " 图片只在本机处理，也可以导入同一版本的模型文件。")
                .setPositiveButton("下载模型", (d, w) -> official.run())
                .setNeutralButton("使用镜像", (d, w) -> mirror.run())
                .setNegativeButton("导入文件", (d, w) -> local.run()).show();
    }

    void render(int groupOffset) {
        AssistRank.Result result = activity.currentResult();
        libraryTitles.clear();
        referenceTitles.clear();
        confidenceScores.clear();
        hiddenKeys.clear();
        hiddenFeatures.clear();
        hiddenTags.clear();
        hiddenKeys.addAll(state.ignored.keySet());
        for (var row : state.ignored.values()) {
            if (row.tag > 0) hiddenTags.add(row.tag);
            if (row.feature != null) {
                hiddenFeatures.add(row.feature.key());
                long target = result.links.getOrDefault(row.feature.key(), 0L);
                if (target > 0) hiddenTags.add(target);
            }
        }
        for (var rule : state.globalIgnores) {
            if (rule.tag() > 0) hiddenTags.add(rule.tag());
            else hiddenFeatures.add(rule.feature());
        }

        List<String> labels = new ArrayList<>();
        List<String> rowKeys = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        NavigableMap<Integer, String> headers = new TreeMap<>();
        Map<Integer, AssistRank.Row> knownRows = new HashMap<>();
        Set<Integer> previews = new HashSet<>();

        int known = (int) result.known.stream().filter(this::visible).count();
        addGroup(headers, labels, rowKeys, actions, "known", "推荐标签 (" + known + ")", state.showRecommendations, () -> state.showRecommendations = !state.showRecommendations);
        if (state.showRecommendations) {
            for (AssistRank.Row row : result.known) if (visible(row)) {
                knownRows.put(labels.size(), row);
                append(labels, rowKeys, actions, "known", row, () -> review.chooseKnown(row));
            }
            if (known == 0) { labels.add("暂无可直接应用的已有标签"); rowKeys.add("p:known:empty"); actions.add(() -> {}); }
        }
        int novel = (int) result.novel.stream().filter(this::visible).count();
        addGroup(headers, labels, rowKeys, actions, "novel", "发现新特征 (" + novel + ")", state.discovery, () -> state.discovery = !state.discovery);
        if (state.discovery) for (AssistRank.Row row : result.novel) if (visible(row)) {
            previews.add(labels.size());
            append(labels, rowKeys, actions, "novel", row, () -> review.discover(row));
        }

        int roleCount = (int) result.characters.stream().filter(this::visible).count();
        addGroup(headers, labels, rowKeys, actions, "char", "角色候选 (" + roleCount + ")", state.showCharacters, () -> state.showCharacters = !state.showCharacters);
        if (state.showCharacters) {
            if (roleCount == 0) { labels.add("没有把握足够的角色候选"); rowKeys.add("p:char:empty"); actions.add(() -> {}); }
            for (AssistRank.Row row : result.characters) if (visible(row)) append(labels, rowKeys, actions, "char", row, () -> review.discover(row));
        }

        int artistCount = (int) result.artists.stream().filter(this::visible).count();
        addGroup(headers, labels, rowKeys, actions, "artist", "画师候选 (" + artistCount + ")", state.showArtists, () -> state.showArtists = !state.showArtists);
        if (state.showArtists) {
            if (!activity.currentEngine().supportsArtists()) {
                labels.add("切换到 Haruka 或 PixAI");
                rowKeys.add("p:artist:switch");
                actions.add(this::chooseEngine);
            } else {
                labels.add(artistCount == 0 ? "没有把握足够的画师候选" : "按画风推测，请核对署名或来源");
                rowKeys.add("p:artist:note");
                actions.add(() -> {});
                for (AssistRank.Row row : result.artists) if (visible(row)) append(labels, rowKeys, actions, "artist", row, () -> review.discover(row));
            }
        }

        int ratingCount = (int) result.ratings.stream().filter(this::visible).count();
        addGroup(headers, labels, rowKeys, actions, "rating", "分级候选 (" + ratingCount + ")", state.showRatings, () -> state.showRatings = !state.showRatings);
        if (state.showRatings) {
            if (ratingCount == 0) { labels.add("暂无 R16 / R18 候选"); rowKeys.add("p:rating:empty"); actions.add(() -> {}); }
            for (AssistRank.Row row : result.ratings) if (visible(row)) append(labels, rowKeys, actions, "rating", row, () -> review.discover(row));
        }

        addGroup(headers, labels, rowKeys, actions, "rejected", "不符合标签 (" + state.rejected.size() + ")", state.showRejected, () -> state.showRejected = !state.showRejected);
        if (state.showRejected) for (AssistStore.Rejection rejection : state.rejected) {
            labels.add(rejection.title() + " · 不符合 " + rejection.images().size() + " 张");
            rowKeys.add("x:rejected:" + rejection.feature() + ":" + rejection.tag());
            actions.add(() -> review.restoreRejected(rejection));
        }
        addGroup(headers, labels, rowKeys, actions, "localIgnored", "本次忽略标签 (" + state.ignored.size() + ")", state.showLocalIgnored, () -> state.showLocalIgnored = !state.showLocalIgnored);
        if (state.showLocalIgnored) for (AssistRank.Row row : state.ignored.values()) {
            labels.add(row.title + " · 本次忽略");
            rowKeys.add("x:localIgnored:" + row.key());
            actions.add(() -> review.restoreLocalIgnore(row));
        }
        addGroup(headers, labels, rowKeys, actions, "globalIgnored", "全局忽略标签 (" + state.globalIgnores.size() + ")", state.showGlobalIgnored, () -> state.showGlobalIgnored = !state.showGlobalIgnored);
        if (state.showGlobalIgnored) for (AssistStore.Ignore rule : state.globalIgnores) {
            labels.add(rule.title() + " · 全局忽略");
            rowKeys.add("x:globalIgnored:" + rule.tag() + ":" + rule.feature());
            actions.add(() -> review.restoreGlobalIgnore(rule));
        }

        int headerCount = rows.getHeaderViewsCount();
        int first = rows.getFirstVisiblePosition();
        View anchorView = rows.getChildAt(0);
        int top = anchorView == null ? 0 : anchorView.getTop() - rows.getPaddingTop();
        int anchoredIndex = groupOffset < 0 ? resolveAnchorPosition(first, headerCount, renderedRowKeys, rowKeys) : -1;
        groups = headers;
        renderedRowKeys = rowKeys;
        recommendationRows.update(headers, labels, libraryTitles, referenceTitles, confidenceScores);
        int maxIndex = Math.max(0, headerCount + labels.size() - 1);
        if (groupOffset >= 0) {
            rows.setSelectionFromTop(Math.min(groupOffset + headerCount, maxIndex), 0);
        } else if (first == 0 && top >= 0) {
            rows.setSelectionFromTop(0, 0);
        } else if (anchoredIndex >= 0) {
            rows.setSelectionFromTop(Math.min(anchoredIndex, maxIndex), top);
        } else if (first > 0 || anchorView != null) {
            rows.setSelectionFromTop(Math.min(first, maxIndex), top);
        }
        rows.setOnItemClickListener((parent, view, position, id) -> {
            int item = position - headerCount;
            if (item >= 0 && item < actions.size()
                    && (headers.containsKey(item) || previews.contains(item) || activity.requireRecommendations())) actions.get(item).run();
        });
        rows.setOnItemLongClickListener((parent, view, position, id) -> {
            AssistRank.Row row = knownRows.get(position - headerCount);
            if (activity.isBusy() || row == null) return false;
            review.discover(row);
            return true;
        });
        updateBatchActions();
    }

    private static int resolveAnchorPosition(int first, int headerCount, List<String> oldKeys, List<String> newKeys) {
        int oldIdx = first - headerCount;
        if (oldIdx < 0 || oldIdx >= oldKeys.size() || newKeys.isEmpty()) return -1;
        Map<String, Integer> lookup = new HashMap<>(newKeys.size() * 2);
        for (int i = 0; i < newKeys.size(); i++) lookup.putIfAbsent(newKeys.get(i), i);
        Integer exact = lookup.get(oldKeys.get(oldIdx));
        if (exact != null) return exact + headerCount;
        for (int d = 1; d <= 6; d++) {
            if (oldIdx + d < oldKeys.size()) {
                Integer next = lookup.get(oldKeys.get(oldIdx + d));
                if (next != null) return next + headerCount;
            }
            if (oldIdx - d >= 0) {
                Integer prev = lookup.get(oldKeys.get(oldIdx - d));
                if (prev != null) return prev + headerCount;
            }
        }
        return -1;
    }

    private boolean visible(AssistRank.Row row) {
        return !hiddenKeys.contains(row.key()) && !hiddenTags.contains(row.tag)
                && (row.feature == null || !hiddenFeatures.contains(row.feature.key()));
    }

    private void append(List<String> labels, List<String> rowKeys, List<Runnable> actions, String section, AssistRank.Row row, Runnable action) {
        if (row.tag > 0) libraryTitles.put(labels.size(), row.title.length());
        else if (state.translateModelTags && activity.currentEngine() == AssistEngine.HARUKA
                && state.translations != null && row.feature != null
                && (AssistRank.selectable(row.feature) || AssistRank.role(row.feature))) {
            String reference = state.translations[row.feature.id];
            if (reference != null && !reference.equals(row.title)) referenceTitles.put(labels.size(), reference);
        }
        if (state.showConfidence && AssistReviewController.scoredCandidate(row)) {
            confidenceScores.put(labels.size(), AssistRank.percent(
                    row.scores.values().stream().mapToInt(Integer::intValue).average().orElse(0)));
        }
        AssistStore.Confirmation confirmation = state.staged.get(row.key());
        String reviewed = confirmation != null && confirmation.tag == row.tag && !confirmation.images.isEmpty()
                ? " · 已核对 " + confirmation.images.size() + " 张" : "";
        labels.add(row.title + " · " + row.scores.size() + "/" + activity.currentImages().size() + reviewed);
        rowKeys.add("r:" + section + ":" + row.key());
        actions.add(action);
    }

    private void addGroup(Map<Integer, String> headers, List<String> labels, List<String> rowKeys, List<Runnable> actions,
                          String section, String title, boolean expanded, Runnable toggle) {
        int position = labels.size();
        String text = (expanded ? "▾ " : "▸ ") + title;
        headers.put(position, text);
        labels.add(text);
        rowKeys.add("g:" + section);
        actions.add(() -> {
            int header = position + rows.getHeaderViewsCount();
            int first = rows.getFirstVisiblePosition();
            View heading = rows.getChildAt(header - first);
            boolean aboveTop = header < first || (heading != null && heading.getTop() < rows.getPaddingTop());
            toggle.run();
            render(expanded && aboveTop ? position : -1);
        });
    }

    private void updatePinnedGroup() {
        if (pinnedGroup == null) return;
        int headerCount = rows.getHeaderViewsCount();
        int first = rows.getFirstVisiblePosition();
        var group = groups.floorEntry(first - headerCount);
        int listTop = rows.getPaddingTop();
        View firstRow = rows.getChildAt(0);
        if (group == null || firstRow == null || (first == group.getKey() + headerCount && firstRow.getTop() >= listTop)) {
            pinnedPosition = -1;
            pinnedGroup.setVisibility(View.INVISIBLE);
            return;
        }
        pinnedPosition = group.getKey() + headerCount;
        if (!group.getValue().contentEquals(pinnedGroup.getText())) pinnedGroup.setText(group.getValue());
        pinnedGroup.setVisibility(View.VISIBLE);
        Integer next = groups.higherKey(group.getKey());
        int childIndex = next == null ? -1 : next + headerCount - first;
        View nextHeader = childIndex < 0 ? null : rows.getChildAt(childIndex);
        int headerHeight = Math.max(Ui.dp(activity, 44), pinnedGroup.getHeight());
        int pushed = nextHeader == null ? 0 : Math.min(0, nextHeader.getTop() - listTop - headerHeight);
        pinnedGroup.setTranslationY(listTop + pushed);
    }

    void updateBatchActions() {
        long n = state.staged.values().stream().filter(c -> !c.images.isEmpty()).map(c -> c.name).distinct().count();
        confirmed.setText("已确认标签 · " + n + " 项");
        apply.setEnabled(activity.recommendationsReady() && n > 0);
        apply.setAlpha(apply.isEnabled() ? 1f : .4f);
    }

    void loadTranslations() {
        if (!state.translateModelTags || activity.currentEngine() != AssistEngine.HARUKA
                || state.translations != null || loadingTranslations) return;
        loadingTranslations = true;
        Context context = activity.getApplicationContext();
        TaskUi.worker.execute(() -> {
            try {
                String[] loaded = HarukaTranslations.load(context);
                activity.runOnUiThread(() -> {
                    if (!activity.alive()) return;
                    loadingTranslations = false;
                    state.translations = loaded;
                    if (state.translateModelTags && activity.currentEngine() == AssistEngine.HARUKA) render(-1);
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    if (!activity.alive()) return;
                    loadingTranslations = false;
                    if (state.translateModelTags && activity.currentEngine() == AssistEngine.HARUKA) {
                        Ui.toast(activity, "无法读取 Haruka 中文参考词表");
                    }
                });
            }
        });
    }

    void menu(View anchor) {
        PopupMenu m = new PopupMenu(activity, anchor);
        m.getMenu().setGroupDividerEnabled(true);
        menuHeading(m.getMenu(), 1, "模型配置");
        m.getMenu().add(1, m.getMenu().size() + 1, 0, "模型任务管理")
                .setOnMenuItemClickListener(i -> { activity.startActivity(new Intent(activity, ModelTasksActivity.class)); return true; });
        m.getMenu().add(1, m.getMenu().size() + 1, 0, "切换识别模型")
                .setOnMenuItemClickListener(i -> { chooseEngine(); return true; });
        if (BuildConfig.MODEL_ACCEL) {
            m.getMenu().add(1, m.getMenu().size() + 1, 0, "模型加速配置")
                    .setOnMenuItemClickListener(i -> { TagInference.settings(activity); return true; });
        }
        menuHeading(m.getMenu(), 2, "全局");
        m.getMenu().add(2, m.getMenu().size() + 1, 0, "模型-图库标签映射")
                .setOnMenuItemClickListener(i -> {
                    if (activity.requireRecommendations()) AssistMappingManager.open(activity, activity.currentStore(), activity::definitionChanged);
                    return true;
                });
        m.getMenu().add(2, m.getMenu().size() + 1, 0, "全局忽略标签管理")
                .setOnMenuItemClickListener(i -> { review.manageIgnores(); return true; });
        if (activity.currentEngine() == AssistEngine.HARUKA) {
            m.getMenu().add(2, m.getMenu().size() + 1, 0, "翻译模型标签")
                    .setCheckable(true).setChecked(state.translateModelTags).setOnMenuItemClickListener(item -> {
                        state.translateModelTags = !state.translateModelTags;
                        activity.getSharedPreferences("assist", 0).edit().putBoolean("translateModelTags", state.translateModelTags).apply();
                        render(-1);
                        loadTranslations();
                        return true;
                    });
        }
        m.getMenu().add(2, m.getMenu().size() + 1, 0, "显示置信度")
                .setCheckable(true).setChecked(state.showConfidence).setOnMenuItemClickListener(item -> {
                    state.showConfidence = !state.showConfidence;
                    activity.getSharedPreferences("assist", 0).edit().putBoolean("showConfidence", state.showConfidence).apply();
                    render(-1);
                    return true;
                });
        menuHeading(m.getMenu(), 3, "对当前所选图片操作");
        m.getMenu().add(3, m.getMenu().size() + 1, 0, "撤销上一批标签标注")
                .setOnMenuItemClickListener(i -> { undoBatch(); return true; });
        SubMenu sorting = m.getMenu().addSubMenu(3, m.getMenu().size() + 1, 0, "推荐标签排序方式");
        String[] sortLabels = {"置信度（降序）", "名称（升序）", "推荐图片数量（降序）"};
        for (int n = 0; n < sortLabels.length; n++) {
            final int value = n;
            sorting.add(4, 300 + n, n, sortLabels[n]).setCheckable(true).setChecked(state.recommendationSort == n)
                    .setOnMenuItemClickListener(item -> {
                        state.recommendationSort = value;
                        activity.getSharedPreferences("assist", 0).edit().putInt("recommendationSort", value).apply();
                        AssistRank.order(activity.currentResult(), value);
                        render(-1);
                        return true;
                    });
        }
        sorting.setGroupCheckable(4, true, true);
        m.show();
    }

    private void menuHeading(Menu menu, int group, String text) {
        SpannableString title = new SpannableString(text);
        title.setSpan(new RelativeSizeSpan(.8f), 0, title.length(), 0);
        title.setSpan(new ForegroundColorSpan(activity.getColor(R.color.muted)), 0, title.length(), 0);
        menu.add(group, menu.size() + 1, 0, title).setEnabled(false);
    }

    void chooseEngine() {
        if (AssistScanService.running || review.isAssociationRunning() || activity.isBusy() || applying || !state.staged.isEmpty()) {
            Ui.toast(activity, "请先暂停识别或处理已加入本批的标签");
            return;
        }
        AssistEngine currentEngine = activity.currentEngine();
        new AlertDialog.Builder(activity).setTitle("识别模型")
                .setSingleChoiceItems(Arrays.stream(AssistEngine.values()).map(model -> model.title).toArray(String[]::new),
                        currentEngine.ordinal(), (d, i) -> {
                            d.dismiss();
                            AssistEngine next = AssistEngine.values()[i];
                            if (next == currentEngine) return;
                            activity.switchEngine(next);
                        }).setNegativeButton("取消", null).show();
    }

    void apply() {
        if (state.staged.isEmpty() || !activity.requireRecommendations()) return;
        Map<String, AssistStore.Confirmation> selected = new LinkedHashMap<>(state.staged);
        List<AssistStore.Confirmation> pending = new ArrayList<>(selected.values());
        Set<Long> created = new HashSet<>(state.createdTags);
        AssistStore current = activity.currentStore();
        batchWork("正在核对本批标签…", () -> current.summarize(pending, created), summary -> {
            if (summary.isEmpty()) { Ui.toast(activity, "没有可新增的标注"); activity.refresh(); return; }
            TagUi.confirm(activity, "应用 " + summary.size() + " 项标签",
                    "将已确认标签保存到图库数据库，元数据未写入磁盘\n\n" + batchText(summary),
                    () -> batchWork("正在应用标签…", () -> {
                        long[] last = {-150};
                        TaskUi.Progress progress = new TaskUi.Progress(message -> {
                            long now = SystemClock.elapsedRealtime();
                            if (now - last[0] < 150) return;
                            last[0] = now;
                            activity.runOnUiThread(() -> { if (activity.alive() && applying) batchStatus.setText(message); });
                        });
                        int n = current.apply(pending, state.reviewSession, progress);
                        if (n > 0) activity.changed();
                        return n;
                    }, n -> {
                        selected.forEach(state.staged::remove);
                        if (n > 0) {
                            for (AssistStore.Confirmation choice : pending) state.createdTags.remove(choice.tag);
                            activity.reportChange();
                        }
                        render(-1);
                        Ui.toast(activity, n > 0 ? "元数据已保存" : "没有可新增的标注");
                        activity.refresh();
                    }));
        });
    }

    void undoBatch() {
        if (applying) { Ui.toast(activity, "正在应用标签，请稍候"); return; }
        AssistStore currentStore = activity.currentStore();
        activity.read(() -> currentStore.lastBatch(state.reviewSession), summary -> {
            if (summary.tags().isEmpty()) { Ui.toast(activity, "本次进入推荐页后没有可撤销的标注"); return; }
            AssistImageSheet sheet = review.sheet("撤销上一批标签标注", summary.images(), null);
            sheet.details("本次进入推荐页的第 " + summary.ordinal() + " 批 · " + summary.images().size()
                    + " 张图片\n只移除本批新增标注，保留原有标签\n" + batchText(summary.tags()));
            sheet.action("撤销本批标注", () -> activity.work(() -> {
                int n = currentStore.undo(summary.id(), state.reviewSession);
                if (n > 0) activity.changed();
                return n;
            }, n -> {
                if (n > 0) activity.reportChange();
                Ui.toast(activity, "已撤销 " + n + " 项标注");
                activity.refresh();
            })).show();
        });
    }

    private <T> void batchWork(String statusText, AssistActivity.Callable<T> action, Consumer<T> done) {
        if (!activity.requireRecommendations()) return;
        setApplying(statusText);
        TaskUi.annotationWorker.execute(() -> {
            try {
                T value = action.call();
                activity.runOnUiThread(() -> {
                    if (!activity.alive()) return;
                    setApplying(null);
                    done.accept(value);
                    activity.resumeQueuedRefresh();
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    if (activity.alive()) {
                        setApplying(null);
                        Ui.toast(activity, SidecarManager.message(error));
                        activity.resumeQueuedRefresh();
                    }
                });
            }
        });
    }

    private void setApplying(String message) {
        applying = message != null;
        batchStatus.setText(message);
        batchStatus.setVisibility(applying ? View.VISIBLE : View.GONE);
        updateBatchActions();
    }

    private static String batchText(List<AssistStore.BatchTag> tags) {
        StringBuilder text = new StringBuilder();
        for (AssistStore.BatchTag tag : tags) {
            if (text.length() > 0) text.append('\n');
            text.append(tag.added() ? "新增 · " : "").append(tag.name()).append(" · ").append(tag.count()).append(" 张");
        }
        return text.toString();
    }
}
