package com.animeshelf.app;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/** Thin UI shell for assisted tagging review, delegating to AssistReviewController and AssistBatchPresenter. */
public final class AssistActivity extends BaseGalleryActivity implements TaskFeedback.Detail {
    @Override public boolean showingTask(String tag, boolean needsReview) {
        return !needsReview && registered && status.isShown() && tag.equals(state.sessionTaskToken);
    }

    static final int IMPORT = 195, REVIEW_VIEWER = 196, MAPPING = 197;
    static final String EXTRA_TAG_CREATED = "mappingTagCreated";

    interface Callable<T> { T call() throws Exception; }

    AssistStateHolder state;
    private AssistReviewController review;
    private AssistBatchPresenter presenter;

    private String selection, spec;
    private List<Long> ids;
    private List<Models.MediaItem> images = Collections.emptyList();
    private boolean recommendationsLoaded;
    private AssistStore store;
    private AssistEngine engine;
    private AssistRank.Result result = new AssistRank.Result();
    private final AssistRank.ScoreMemo scoreMemo = new AssistRank.ScoreMemo();

    // Retained field names accessed by regression tests
    private TextView status;
    private Button scan, retry;
    private Button apply;
    private AssistWorkflow workflow;
    private AssistSelectionIndex selectionIndex;
    private final Runnable draftStatus = () -> presenter.updateBatchActions();

    AssistWorkflow workflow() { return workflow; }
    AssistSelectionIndex index() { return selectionIndex; }
    List<AssistRank.Row> filteredRows() { return presenter.filteredRows(); }
    void applyPending() { presenter.apply(); }
    void updatePending() { presenter.updateBatchActions(); }
    private RecyclerView rows;
    private MediaBrowseUi search;

    private boolean readFailed;
    private volatile AssistRecommendationCache.Foreground foreground;
    private boolean busy, registered, refreshing, refreshQueued;
    private TextView refreshStatus;
    private ProgressBar refreshProgress;
    private LinearLayout refreshBar;
    private boolean restoreReviewDraft;
    private boolean startRefresh;
    private volatile int generation;

    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String source = intent == null ? null : intent.getStringExtra(ModelTasks.EXTRA_SOURCE);
            if (ModelTasks.IMAGE_SEARCH.equals(source)) {
                if (alive() && presenter != null) presenter.updateScanAction(readFailed);
                return;
            }
            scheduleProgress();
            if (AssistScanService.running && !AssistScanService.pausing) progress();
            else refresh();
        }
    };
    private void scheduleProgress() {
        rows.removeCallbacks(tick);
        if (registered && AssistScanService.running) rows.postDelayed(tick, 1800);
    }
    private final Runnable tick = () -> {
        if (!registered || !AssistScanService.running) return;
        progress();
        scheduleProgress();
    };

    static void modelDialog(Activity a, AssistEngine engine, Runnable official, Runnable mirror, Runnable local) {
        AssistBatchPresenter.modelDialog(a, engine, official, mirror, local);
    }

    public static Intent importIntent() {
        return new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
    }

    static <T> void searchable(Activity a, String title, List<T> values, Function<T, String> name, Consumer<T> selected) {
        AssistReviewController.searchable(a, title, values, name, selected);
    }

    @Override
    protected void onCreate(Bundle savedState) {
        Ui.prepare(this);
        super.onCreate(savedState);

        Object retained = getLastNonConfigurationInstance();
        if (retained instanceof AssistStateHolder holder) {
            state = holder;
        } else {
            state = new AssistStateHolder();
            state.restoreFrom(savedState);
            restoreReviewDraft = savedState != null;
        }
        state.loadPreferences(this);

        selection = getIntent().getStringExtra("selection");
        try {
            ids = List.copyOf(SelectionStore.read(this, selection));
            String requested = getIntent().getStringExtra("taskModel");
            loadEngine(requested == null ? AssistEngine.selected(this) : AssistEngine.ofRequest(requested));
        } catch (Exception e) {
            Ui.toast(this, SidecarManager.message(e));
            finish();
            return;
        }
        if (state.libraryChanged) setResult(RESULT_OK);

        review = new AssistReviewController(this, state);
        presenter = new AssistBatchPresenter(this, state, review);

        workflow = new AssistWorkflow(this, state, review);
        LinearLayout root = TagUi.column(this);
        root.setFitsSystemWindows(true);
        setContentView(root);
        Ui.blueChrome(this, root);

        LinearLayout toolbar = Ui.toolbar(this, "推荐标签", null, null);
        root.addView(toolbar);
        refreshBar = TagUi.column(this);
        refreshStatus = SettingsUi.note(this, "");
        Ui.themeText(refreshStatus, Color.TRANSPARENT);
        refreshStatus.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 4));
        refreshStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        refreshBar.addView(refreshStatus);
        refreshProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        refreshProgress.setMax(100);
        refreshBar.addView(refreshProgress, new LinearLayout.LayoutParams(-1, Ui.dp(this, 2)));
        refreshBar.setVisibility(View.GONE);
        root.addView(refreshBar, new LinearLayout.LayoutParams(-1, -2));
        toolbar.getChildAt(0).setOnClickListener(v -> onBackPressed());
        ImageButton searchButton = ToolbarIcons.button(this, "search", "搜索推荐标签", () -> {});
        searchButton.setId(R.id.btnSearch);
        toolbar.addView(searchButton);
        ImageButton sort = ToolbarIcons.button(this, "sort", "推荐标签排序方式", () -> {});
        sort.setId(R.id.btnSort);
        sort.setImageDrawable(new ToolbarIcons.Icon("sort", android.graphics.Color.WHITE));
        sort.setOnClickListener(presenter::sortMenu);
        toolbar.addView(sort);
        apply = Ui.button(this, "应用标注");
        apply.setContentDescription("应用已确认标签");
        apply.setOnClickListener(v -> presenter.apply());
        ActionStyle.primary(apply);
        ImageButton menu = ToolbarIcons.button(this, "moreHorizontal", "辅助标注选项", () -> {});
        menu.setImageDrawable(new ToolbarIcons.Icon("moreHorizontal", android.graphics.Color.WHITE));
        toolbar.addView(menu);
        menu.setOnClickListener(v -> presenter.menu(menu));

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 8));
        status = Ui.muted(this, "");
        Ui.themeText(status, Color.TRANSPARENT);
        statusRow.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        statusRow.addView(ContextHelp.guide(this,"推荐标签",
                "置信度是模型给出的匹配分。调高门槛会减少候选，低分也可能是正确标签。\n\n点标签逐张核对，快速核对中点「确认并继续」加入本批。仅切换到下一项不会记为忽略。\n\n点「应用标注」确认后才写入图库，保存到 XMP 还要另行保存元数据。",AppGuideActivity.Topic.ASSIST));
        retry = Ui.button(this, "重试");
        retry.setVisibility(View.GONE);
        retry.setOnClickListener(v -> refresh());
        LinearLayout.LayoutParams retrySize = new LinearLayout.LayoutParams(-2, Ui.dp(this, 48));
        retrySize.leftMargin = Ui.dp(this, 8);
        statusRow.addView(retry, retrySize);

        LinearLayout introduction = TagUi.column(this);
        introduction.addView(statusRow);
        scan = Ui.button(this, "识别这批图片");
        ActionStyle.primary(scan);
        scan.setVisibility(View.GONE);
        LinearLayout.LayoutParams scanSize = new LinearLayout.LayoutParams(-2, -2);
        scanSize.gravity = android.view.Gravity.CENTER_HORIZONTAL;
        scanSize.setMargins(Ui.dp(this, 16), 0, Ui.dp(this, 16), Ui.dp(this, 8));
        introduction.addView(scan, scanSize);
        scan.setOnClickListener(v -> scan());

        FrameLayout listBody = new FrameLayout(this);
        rows = new RecyclerView(this);
        rows.setLayoutManager(new LinearLayoutManager(this));
        rows.setItemAnimator(null);
        androidx.recyclerview.widget.DividerItemDecoration divider =
                new androidx.recyclerview.widget.DividerItemDecoration(this, RecyclerView.VERTICAL);
        divider.setDrawable(new android.graphics.drawable.ColorDrawable(getColor(R.color.line)) {
            @Override public int getIntrinsicHeight() { return Ui.dp(AssistActivity.this, 1); }
        });
        rows.addItemDecoration(divider);
        listBody.addView(rows, new FrameLayout.LayoutParams(-1, -1));
        TextView pinnedGroup = AssistRecommendationAdapter.createGroupView(this);
        pinnedGroup.setVisibility(View.INVISIBLE);
        listBody.addView(pinnedGroup, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        root.addView(presenter.filters(), new LinearLayout.LayoutParams(-1, -2));
        root.addView(listBody, new LinearLayout.LayoutParams(-1, 0, 1));

        TextView batchStatus = Ui.muted(this, "");
        Ui.themeText(batchStatus, Color.TRANSPARENT);
        batchStatus.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        batchStatus.setVisibility(View.GONE);
        batchStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(batchStatus);

        TextView confirmed = Ui.muted(this, "");
        confirmed.setGravity(Gravity.CENTER);
        confirmed.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        LinearLayout footer = new LinearLayout(this);
        Ui.themePanel(footer, GalleryTone.of(this).card);
        Ui.themeText(confirmed, GalleryTone.of(this).card);
        footer.setId(R.id.selectionBar);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(Ui.dp(this, 14), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 4));
        confirmed.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        confirmed.setMinimumHeight(Ui.dp(this, 40));
        confirmed.setFocusable(true);
        footer.addView(confirmed, new LinearLayout.LayoutParams(0,-2,1));
        footer.addView(apply, new LinearLayout.LayoutParams(-2,-2));
        root.addView(footer);

        presenter.bindViews(status, scan, apply, confirmed, batchStatus, rows, introduction, pinnedGroup);
        state.draftQueue.listen(draftStatus);
        TextView title = (TextView) toolbar.getChildAt(1);
        String query = savedState == null ? "" : savedState.getString("recommendationQuery", "");
        boolean searching = savedState != null && savedState.getBoolean("recommendationSearch");
        presenter.restoreSearch(query);
        search = new MediaBrowseUi(this, title, searchButton, query, searching, "推荐标签",
                "按标签名称实时搜索", presenter::search);
        presenter.showStatus("正在读取本批图片…");
        render();
    }

    boolean alive() { return !isFinishing() && !isDestroyed(); }
    boolean isBusy() { return refreshing || mutationRunning(); }
    boolean recommendationsReady() { return !isBusy() && !readFailed && !presenter.isPublishing(); }

    boolean requireRecommendations() {
        if (recommendationsReady()) return true;
        Ui.toast(this, readFailed ? "请先重试读取推荐" : "正在更新推荐或处理标签，请稍候");
        return false;
    }

    private boolean mutationRunning() {
        return busy || presenter.isApplying();
    }

    void resumeQueuedRefresh() {
        if (refreshQueued) refresh();
    }
    AssistStore currentStore() { return store; }
    AssistEngine currentEngine() { return engine; }
    AssistRank.Result currentResult() { return result; }
    List<Models.MediaItem> currentImages() { return images; }
    List<Long> currentIds() { return ids; }
    String currentSpec() { return spec; }
    AssistStateHolder stateHolder() { return state; }

    boolean recommendationsLoaded() { return recommendationsLoaded; }

    private void loadEngine(AssistEngine selected) {
        recommendationsLoaded = false;
        state.browsing.bind(selection + "|" + selected.id);
        foreground = null;
        if (workflow != null) workflow.resetScope();
        engine = selected;
        store = new AssistStore(AppDatabase.get(this), engine);
        spec = engine.request(AssistScanService.selection(selection));
    }

    void switchEngine(AssistEngine next) {
        if (!requireRecommendations()) return;
        try {
            loadEngine(next);
            next.select(this);
            getIntent().removeExtra("taskModel");
            getIntent().removeExtra("autoStarted");
            result = new AssistRank.Result();
            state.ignored.clear();
            state.sessionTaskToken = null;
            render();
            presenter.showProgress(null, readFailed);
            refresh();
            presenter.loadTranslations();
        } catch (Exception e) {
            Ui.toast(this, SidecarManager.message(e));
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (status == null) return;
        IntentFilter filter = new IntentFilter(getPackageName() + ".AUTO_TAG_CHANGED");
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(changes, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(changes, filter);
        registered = true;
        foreground = null;
        startRefresh = true;
        // A mapping visit can change display preferences without writing any links.
        state.translateModelTags = AssistStateHolder.translationEnabled(this);
        scheduleProgress();
        refresh();
        presenter.loadTranslations();
    }

    @Override
    protected void onPause() {
        if (workflow != null) workflow.pauseInput();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        startRefresh = false;
        // In multi-window, the visit may only have paused this activity.
        if (presenter != null) presenter.syncTranslationPreference();
        if (workflow != null) workflow.resumeInput();
    }

    @Override
    protected void onStop() {
        if (review != null) review.cancelPreview();
        if (workflow != null) workflow.pause();
        ++generation;
        foreground = null;
        refreshing = false;
        refreshQueued = false;
        if (registered) {
            registered = false;
            unregisterReceiver(changes);
            rows.removeCallbacks(tick);
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        generation++;
        foreground = null;
        if (state != null) state.draftQueue.unlisten(draftStatus);
        if (workflow != null) workflow.destroy();
        if (presenter != null) presenter.close();
        super.onDestroy();
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        if (presenter != null) presenter.savePage();
        return state;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        if (presenter != null) presenter.savePage();
        if (workflow != null) workflow.remember();
        if (state != null) state.saveTo(out);
        if (search != null) {
            out.putBoolean("recommendationSearch", search.expanded());
            out.putString("recommendationQuery", search.input.getText().toString());
        }
        super.onSaveInstanceState(out);
    }

    void reportChange() {
        foreground = null;
        state.libraryChanged = true;
        setResult(RESULT_OK);
    }

    void definitionChanged() {
        reportChange();
        sendBroadcast(new Intent(getPackageName() + ".FILES_CHANGED").setPackage(getPackageName()));
        refresh();
    }

    void changed() {
        foreground = null;
        MetadataQueue.changed(this);
        sendBroadcast(new Intent(getPackageName() + ".FILES_CHANGED").setPackage(getPackageName()));
    }

    void render() {
        presenter.render();
    }

    void refresh() {
        if (!alive() || !registered) return;
        if (refreshing || mutationRunning()) {
            refreshQueued = true;
            return;
        }
        refreshQueued = false;
        if(workflow.reviewing())workflow.invalidated();
        refreshing = true;
        boolean retrying = readFailed;
        if (retrying) retry.setEnabled(false);
        refreshStatus.setText(retrying ? "正在重试读取推荐…" : "正在读取推荐…");
        refreshProgress.setIndeterminate(true);
        refreshBar.setVisibility(View.VISIBLE);
        presenter.updateBatchActions();
        presenter.updateScanAction(readFailed);
        int request = ++generation;
        AssistStore currentStore = store;
        var prior = foreground;
        boolean restoreDraft = restoreReviewDraft;
        // Capture only immutable decisions. A hot progress tick must not walk all staged photos.
        Map<String, AssistStore.Confirmation> staged = prior == null ? Map.copyOf(state.staged) : Map.of();
        TaskUi.recommendationWorker.execute(() -> {
            if (request != generation) return;
            try {
                long started = SystemClock.elapsedRealtime();
                if (!retrying && !restoreDraft && prior != null &&
                        prior.current(currentStore, ids, () -> request == generation && prior == foreground)) {
                    AutoTagStore.Scan job = currentStore.scan(currentStore.engine.request(AssistScanService.selection(selection)));
                    runOnUiThread(() -> {
                        if (alive() && request == generation) {
                            if (prior != foreground || !prior.revision().sameVisibility(currentStore)) refreshQueued = true;
                            else presenter.showProgress(job, readFailed);
                            finishRefresh();
                        }
                    });
                    return;
                }
                if (request != generation) return;
                var before = AssistRecommendationCache.reviewRevision(currentStore);
                List<AssistRank.Feature> currentFeatures = AssistRank.load(this, currentStore.engine);
                AssistSelectionIndex ordered = new AssistSelectionIndex(ids, currentStore.index.reviewMedia(ids));
                List<Models.MediaItem> current = ordered.ordered();
                if (request != generation) return;
                long loaded = SystemClock.elapsedRealtime();
                var snapshot = AssistRecommendationCache.sessionSnapshot(currentStore, current);
                AssistRecommendationCache.Loaded recommendations = AssistRecommendationCache.load(
                        this, currentStore, currentFeatures, current, snapshot, () -> request != generation,
                        scoreMemo, done -> showRankProgress(request, done, current.size()));
                if (recommendations.key() == null && !AssistScanService.running) {
                    runOnUiThread(() -> {
                        if (alive() && request == generation) {
                            refreshQueued = true;
                            finishRefresh();
                        }
                    });
                    return;
                }
                AssistRank.Result found = recommendations.result();
                long ranked = SystemClock.elapsedRealtime();
                if (request != generation) return;
                // Keep one stable base for default ranking. Manual orders only sort the filtered copies.
                AssistRank.order(found, AssistRank.SORT_CONFIDENCE);
                List<AssistStore.Rejection> exclusions = currentStore.rejections(current, currentFeatures);
                List<AssistStore.Ignore> global = currentStore.ignores();
                Map<String, AssistStore.Confirmation> draft = restoreDraft ? readReviewDraft(currentStore, current) : Map.of();
                var changes = AssistWorkflow.mappingChanges(restoreDraft ? draft : staged, found.links,
                        () -> request != generation);
                AutoTagStore.Scan job = currentStore.scan(currentStore.engine.request(AssistScanService.selection(selection)));
                if (current.size() >= 512) {
                    Log.i("AssistRecommendations", "Open " + current.size() + " images"
                            + " (media " + (loaded - started) + " ms, rankings " + (ranked - loaded) + " ms, details "
                            + (SystemClock.elapsedRealtime() - ranked) + " ms)");
                }
                var displayed = AssistRecommendationCache.Foreground.capture(
                        currentStore, ids, before, snapshot, recommendations.key());
                runOnUiThread(() -> {
                    if (alive() && request == generation) {
                        if (!before.sameVisibility(currentStore)) {
                            refreshQueued = true;
                            finishRefresh();
                            return;
                        }
                        readFailed = false;
                        retry.setVisibility(View.GONE);
                        selectionIndex = ordered;
                        images = current;
                        recommendationsLoaded = true;
                        result = found;
                        state.rejected = exclusions;
                        if (restoreDraft) {
                            restoreReviewDraft = false;
                            state.staged.putAll(draft);
                            if(draft.values().stream().anyMatch(item->!item.tracked))
                                Ui.toast(this,"已恢复旧草稿，请在待应用清单复核原有选择");
                        }
                        if (recommendations.key() != null) workflow.reconcileMappings(found.links, changes);
                        review.syncGlobalIgnores(global, found.links);
                        foreground = displayed;
                        if (!workflow.active()) render();
                        presenter.showProgress(job, readFailed);
                        finishRefresh();
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (alive() && request == generation) {
                        readFailed = true;
                        workflow.readFailed();
                        foreground = null;
                        presenter.showStatus("读取推荐失败 · " + SidecarManager.message(e));
                        retry.setEnabled(true);
                        retry.setVisibility(View.VISIBLE);
                        presenter.updateScanAction(readFailed);
                        refreshQueued = false;
                        finishRefresh();
                    }
                });
            }
        });
    }

    void persistReviewDraft() {
        persistReviewDraft(state.staged);
    }

    private void persistReviewDraft(Map<String, AssistStore.Confirmation> snapshot) {
        state.draftQueue.submit(getApplicationContext(),state.reviewSession,selection,engine,snapshot);
    }

    private Map<String, AssistStore.Confirmation> readReviewDraft(AssistStore current, List<Models.MediaItem> media) {
        try {
            return AssistReviewDraft.read(this, state.reviewSession, selection, current, media);
        } catch (java.io.IOException error) {
            Log.w("AssistRecommendations", "Could not restore the review draft", error);
            runOnUiThread(() -> { if (alive()) Ui.toast(this, "核对草稿损坏或无法读取，未恢复"); });
            return Map.of();
        }
    }

    private void showRankProgress(int request, int done, int total) {
        if (total == 0) return;
        int percent = (int)(100L * done / total);
        runOnUiThread(() -> {
            if (!alive() || !refreshing || request != generation) return;
            refreshProgress.setIndeterminate(false);
            refreshProgress.setProgress(percent);
            refreshStatus.setText("正在整理候选 · " + percent + "%");
        });
    }

    private void finishRefresh() {
        refreshing = false;
        refreshBar.setVisibility(View.GONE);
        if (!refreshQueued && !readFailed) workflow.loaded();
        presenter.updateBatchActions();
        resumeQueuedRefresh();
    }

    void progress() {
        int request = generation;
        AssistStore currentStore = store;
        String scope = spec;
        TaskUi.worker.execute(() -> {
            try {
                AutoTagStore.Scan job = currentStore.scan(scope);
                runOnUiThread(() -> {
                    if (alive() && registered && request == generation) presenter.showProgress(job, readFailed);
                });
            } catch (Exception error) {
                Log.w("AnimeShelf", "Recognition progress unavailable", error);
            }
        });
    }

    void undoBatch() {
        presenter.undoBatch();
    }

    private void scan() {
        if (AssistScanService.running) { presenter.taskAction(); return; }
        if (!requireRecommendations() || result.indexed >= images.size()) return;
        if (!AssistModel.installed(this, engine)) {
            modelDialog(this, engine,
                    () -> AssistScanService.launch(this, spec, null, false),
                    () -> AssistScanService.launch(this, spec, null, true),
                    () -> startActivityForResult(importIntent(), IMPORT));
            return;
        }
        AssistScanService.launch(this, spec, null, false);
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == REVIEW_VIEWER) {
            review.applyViewerSelection(result, data);
        } else if (code == IMPORT) {
            String request = state.pendingImport == null ? spec : state.pendingImport;
            state.pendingImport = null;
            if (result == RESULT_OK && data != null && data.getData() != null) {
                AssistScanService.launch(this, request, data.getData(), false);
            }
        } else if (code == MAPPING && result == RESULT_OK) {
            // The mapping page already notified the gallery if it created a formal tag.
            // A plain link change only affects recommendations, not the parent tag editor.
            if (data != null && data.getBooleanExtra(EXTRA_TAG_CREATED, false)) {
                state.libraryChanged = true;
                setResult(RESULT_OK);
            }
            // A stopped activity reloads in onStart, before the result is delivered. In
            // multi-window the activity may have only paused and still needs that read.
            if (!startRefresh) {
                foreground = null;
                refresh();
            }
        }
    }

    <T> void work(Callable<T> action, Consumer<T> done) {
        if (requireRecommendations()) {
            foreground = null;
            submitWork(TaskUi.worker, action, done);
        }
    }

    <T> void read(Callable<T> action, Consumer<T> done) {
        if (mutationRunning()) return;
        submitWork(TaskUi.interactionWorker, action, done);
    }

    private <T> void submitWork(java.util.concurrent.ExecutorService executor, Callable<T> action, Consumer<T> done) {
        busy = true;
        apply.setEnabled(false);
        executor.execute(() -> {
            try {
                T value = action.call();
                runOnUiThread(() -> {
                    if (!alive()) return;
                    busy = false;
                    presenter.updateBatchActions();
                    done.accept(value);
                    resumeQueuedRefresh();
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!alive()) return;
                    busy = false;
                    presenter.updateBatchActions();
                    Ui.toast(this, SidecarManager.message(error));
                    resumeQueuedRefresh();
                });
            }
        });
    }

    @Override
    public void onBackPressed() {
        if (workflow != null && workflow.adding()) {
            Ui.toast(this, "正在加入推荐，请稍候");
            return;
        }
        if (workflow != null && workflow.back()) return;
        if (search != null && search.expanded()) {
            search.toggle();
            return;
        }
        if (presenter != null && presenter.isApplying()) {
            Ui.toast(this, "正在应用标签，请稍候");
            return;
        }
        if (busy) return;
        if (state == null || state.staged.isEmpty()) { super.onBackPressed(); return; }
        new GalleryDialogBuilder(this).setTitle("放弃尚未应用的推荐？")
                .setNegativeButton("继续核对", null)
                .setPositiveButton("放弃", (d, w) -> {
                    persistReviewDraft(Map.of());
                    finish();
                }).show();
    }
}
