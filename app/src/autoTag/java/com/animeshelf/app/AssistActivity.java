package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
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
import android.widget.ListView;
import android.widget.TextView;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/** Thin UI shell for assisted tagging review, delegating to AssistReviewController and AssistBatchPresenter. */
public final class AssistActivity extends BaseGalleryActivity {
    static final int IMPORT = 195, REVIEW_VIEWER = 196, MAPPING = 197;

    interface Callable<T> { T call() throws Exception; }

    AssistStateHolder state;
    private AssistReviewController review;
    private AssistBatchPresenter presenter;

    private String selection, spec;
    private List<Long> ids;
    private List<Models.MediaItem> images = Collections.emptyList();
    private AssistStore store;
    private AssistEngine engine;
    private AssistRank.Result result = new AssistRank.Result();

    // Retained field names accessed by regression tests
    private TextView status;
    private Button scan, retry;
    private ImageButton apply;
    private ListView rows;

    private boolean readFailed;
    private String displayedRecommendationKey;
    private boolean busy, registered;
    private volatile int generation;

    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { refresh(); }
    };
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (registered) {
                if (AssistScanService.running) progress();
                rows.postDelayed(this, 1800);
            }
        }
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
        }
        state.loadPreferences(this);

        selection = getIntent().getStringExtra("selection");
        try {
            ids = SelectionStore.read(this, selection);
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

        LinearLayout root = TagUi.column(this);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(getColor(R.color.ink));
        setContentView(root);
        Ui.blueChrome(this, root);

        LinearLayout toolbar = Ui.toolbar(this, "推荐标签", null, null);
        root.addView(toolbar);
        toolbar.getChildAt(0).setOnClickListener(v -> onBackPressed());
        apply = ToolbarIcons.button(this, "check", "应用已确认标签", () -> presenter.apply());
        apply.setImageDrawable(new ToolbarIcons.Icon("check", Color.WHITE));
        toolbar.addView(apply);
        ImageButton menu = ToolbarIcons.button(this, "moreHorizontal", "辅助标注选项", () -> {});
        toolbar.addView(menu);
        menu.setOnClickListener(v -> presenter.menu(menu));

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 8));
        status = Ui.muted(this, "");
        statusRow.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        retry = Ui.button(this, "重试");
        retry.setVisibility(View.GONE);
        retry.setOnClickListener(v -> refresh());
        LinearLayout.LayoutParams retrySize = new LinearLayout.LayoutParams(-2, Ui.dp(this, 48));
        retrySize.leftMargin = Ui.dp(this, 8);
        statusRow.addView(retry, retrySize);

        LinearLayout introduction = TagUi.column(this);
        introduction.addView(statusRow);
        scan = Ui.button(this, "识别这批图片");
        scan.setVisibility(View.GONE);
        introduction.addView(scan);
        scan.setOnClickListener(v -> scan());

        FrameLayout listBody = new FrameLayout(this);
        rows = new ListView(this);
        rows.setDividerHeight(Ui.dp(this, 1));
        rows.addHeaderView(introduction, "", false);
        listBody.addView(rows, new FrameLayout.LayoutParams(-1, -1));
        TextView pinnedGroup = presenter.createGroupView();
        pinnedGroup.setVisibility(View.INVISIBLE);
        listBody.addView(pinnedGroup, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        root.addView(listBody, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout associationBar = new LinearLayout(this);
        associationBar.setGravity(Gravity.CENTER_VERTICAL);
        associationBar.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 8), 0);
        TextView associationStatus = Ui.muted(this, "");
        associationStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        associationBar.addView(associationStatus, new LinearLayout.LayoutParams(0, -2, 1));
        Button associationReview = Ui.button(this, "核对关联");
        associationBar.addView(associationReview, new LinearLayout.LayoutParams(-2, Ui.dp(this, 48)));
        associationBar.setVisibility(View.GONE);
        root.addView(associationBar);
        review.bindAssociationBar(associationBar, associationStatus, associationReview);

        TextView batchStatus = Ui.muted(this, "");
        batchStatus.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        batchStatus.setVisibility(View.GONE);
        batchStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(batchStatus);

        TextView confirmed = Ui.muted(this, "");
        confirmed.setGravity(Gravity.CENTER);
        confirmed.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        root.addView(confirmed);

        presenter.bindViews(status, scan, apply, confirmed, batchStatus, rows, pinnedGroup);
        presenter.showStatus("正在读取本批图片…");
        render();
    }

    boolean alive() { return !isFinishing() && !isDestroyed(); }
    boolean isBusy() { return busy; }
    AssistStore currentStore() { return store; }
    AssistEngine currentEngine() { return engine; }
    AssistRank.Result currentResult() { return result; }
    List<Models.MediaItem> currentImages() { return images; }
    List<Long> currentIds() { return ids; }
    String currentSpec() { return spec; }
    AssistStateHolder stateHolder() { return state; }

    private void loadEngine(AssistEngine selected) {
        displayedRecommendationKey = null;
        engine = selected;
        store = new AssistStore(AppDatabase.get(this), engine);
        spec = engine.request(AssistScanService.selection(selection));
    }

    void switchEngine(AssistEngine next) {
        try {
            loadEngine(next);
            next.select(this);
            getIntent().removeExtra("taskModel");
            getIntent().removeExtra("autoStarted");
            review.clearAssociations();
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
        rows.postDelayed(tick, 1800);
        refresh();
        presenter.loadTranslations();
    }

    @Override
    protected void onStop() {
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
        super.onDestroy();
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        return state;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        if (state != null) state.saveTo(out);
        super.onSaveInstanceState(out);
    }

    void reportChange() {
        state.libraryChanged = true;
        setResult(RESULT_OK);
    }

    void definitionChanged() {
        reportChange();
        sendBroadcast(new Intent(getPackageName() + ".FILES_CHANGED").setPackage(getPackageName()));
        refresh();
    }

    void changed() {
        MetadataQueue.changed(this);
        sendBroadcast(new Intent(getPackageName() + ".FILES_CHANGED").setPackage(getPackageName()));
    }

    void render() {
        presenter.render(-1);
    }

    void refresh() {
        if (!alive()) return;
        boolean retrying = readFailed;
        if (retrying) {
            presenter.showStatus("正在重新读取推荐…");
            retry.setEnabled(false);
        }
        presenter.updateScanAction(readFailed);
        int request = ++generation, sorting = state.recommendationSort;
        AssistStore currentStore = store;
        String displayed = displayedRecommendationKey;
        TaskUi.recommendationWorker.execute(() -> {
            if (request != generation) return;
            try {
                long started = SystemClock.elapsedRealtime();
                List<AssistRank.Feature> currentFeatures = AssistRank.load(this, currentStore.engine);
                List<Models.MediaItem> current = currentStore.index.reviewMedia(ids);
                if (request != generation) return;
                long loaded = SystemClock.elapsedRealtime();
                AssistRecommendationCache.Snapshot snapshot = AssistRecommendationCache.snapshot(currentStore, current);
                if (!retrying && snapshot != null && snapshot.key().equals(displayed) && snapshot.current(currentStore)) {
                    AutoTagStore.Scan job = currentStore.scan(currentStore.engine.request(AssistScanService.selection(selection)));
                    runOnUiThread(() -> {
                        if (alive() && request == generation) {
                            images = current;
                            presenter.showProgress(job, readFailed);
                        }
                    });
                    return;
                }
                AssistRecommendationCache.Loaded recommendations = AssistRecommendationCache.load(
                        this, currentStore, currentFeatures, current, snapshot, () -> request != generation);
                AssistRank.Result found = recommendations.result();
                long ranked = SystemClock.elapsedRealtime();
                if (request != generation) return;
                AssistRank.order(found, sorting);
                List<AssistStore.Rejection> exclusions = currentStore.rejections(current, currentFeatures);
                List<AssistStore.Ignore> global = currentStore.ignores();
                AutoTagStore.Scan job = currentStore.scan(currentStore.engine.request(AssistScanService.selection(selection)));
                if (current.size() >= 512) {
                    Log.i("AssistRecommendations", "Open " + current.size() + " images"
                            + " (media " + (loaded - started) + " ms, rankings " + (ranked - loaded) + " ms, details "
                            + (SystemClock.elapsedRealtime() - ranked) + " ms)");
                }
                runOnUiThread(() -> {
                    if (alive() && request == generation) {
                        readFailed = false;
                        retry.setVisibility(View.GONE);
                        if (sorting != state.recommendationSort) AssistRank.order(found, state.recommendationSort);
                        images = current;
                        result = found;
                        state.rejected = exclusions;
                        review.syncGlobalIgnores(global, found.links);
                        displayedRecommendationKey = recommendations.key();
                        render();
                        presenter.showProgress(job, readFailed);
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (alive() && request == generation) {
                        readFailed = true;
                        displayedRecommendationKey = null;
                        presenter.showStatus("读取推荐失败 · " + SidecarManager.message(e));
                        retry.setEnabled(true);
                        retry.setVisibility(View.VISIBLE);
                        presenter.updateScanAction(readFailed);
                    }
                });
            }
        });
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
        if (AssistScanService.running) { AssistScanService.requestPause(this); return; }
        if (readFailed || result.indexed >= images.size()) return;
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
            definitionChanged();
        }
    }

    <T> void work(Callable<T> action, Consumer<T> done) {
        if (busy) return;
        busy = true;
        apply.setEnabled(false);
        TaskUi.worker.execute(() -> {
            try {
                T value = action.call();
                runOnUiThread(() -> { if (alive()) { busy = false; render(); done.accept(value); } });
            } catch (Exception error) {
                runOnUiThread(() -> { if (alive()) { busy = false; render(); Ui.toast(this, SidecarManager.message(error)); } });
            }
        });
    }

    @Override
    public void onBackPressed() {
        if (presenter != null && presenter.isApplying()) {
            Ui.toast(this, "正在应用标签，请稍候");
            return;
        }
        if (busy) return;
        if (state == null || state.staged.isEmpty()) { super.onBackPressed(); return; }
        new AlertDialog.Builder(this).setTitle("放弃尚未应用的推荐？")
                .setNegativeButton("继续核对", null)
                .setPositiveButton("放弃", (d, w) -> finish()).show();
    }
}
