package com.animeshelf.app.imagesearch;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageButton;
import android.graphics.Color;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import com.animeshelf.app.AssistActivity;
import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.BatchWorkbench;
import com.animeshelf.app.BaseGalleryActivity;
import com.animeshelf.app.BuildConfig;
import com.animeshelf.app.DisplayOptions;
import com.animeshelf.app.ToolbarIcons;
import com.animeshelf.app.FileTaskBanner;
import com.animeshelf.app.Haptics;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.MarqueeTitleUi;
import com.animeshelf.app.MediaAdapter;
import com.animeshelf.app.MediaBrowseUi;
import com.animeshelf.app.ModelTasks;
import com.animeshelf.app.ModelTasksActivity;
import com.animeshelf.app.Models;
import com.animeshelf.app.PagedGrid;
import com.animeshelf.app.PullScanLayout;
import com.animeshelf.app.R;
import com.animeshelf.app.SelectionDrag;
import com.animeshelf.app.SelectionUi;
import com.animeshelf.app.SidecarManager;
import com.animeshelf.app.SlideChrome;
import com.animeshelf.app.TitleCountLayout;
import com.animeshelf.app.Ui;
import com.animeshelf.app.ViewerActivity;
import com.animeshelf.app.grid.MediaRecyclerView;
import com.animeshelf.app.rename.BatchRenameActivity;

import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/** Shows the published similar-image groups with unified media browsing and multi-selection. */
public final class SimilarImagesActivity extends BaseGalleryActivity {
    private static final int IMPORT_DINO = 701, IMPORT_SSCD = 702;
    private static final String CHANGED = ".SIMILAR_IMAGES_CHANGED", PATHS = "showSimilarPaths";
    private static final String TITLE = "查找相似图像";
    private static final ExecutorService searchWorker = Executors.newSingleThreadExecutor();
    private static volatile boolean running, stopping;
    private static volatile String message;
    private static volatile SimilarImageClusters.Progress progress;

    // Only a change already applied by this activity's review callback may skip the grid reload.
    private static final AtomicLong NEXT_STACK_SOURCE = new AtomicLong();
    private final long stackChangeSource = NEXT_STACK_SOURCE.incrementAndGet();

    long stackChangeSource() { return stackChangeSource; }

    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private final LibraryQuery scope = new LibraryQuery();
    private SimilarImageClusters clusters;
    private SimilarImageClusters.Status saved;
    private MediaRecyclerView grid;
    private MediaAdapter adapter;
    private PagedGrid pager;
    private SelectionDrag drag;
    private MediaBrowseUi browseUi;
    private Button selectBtn;
    private LinearLayout empty, selectionBar, selectionTop;
    private TextView status, emptyTitle, emptyHint;
    private String filename = "";
    private boolean filterExpanded,similarReviewMode,prevOnlyPending;
    private static final String ONLY_PENDING="onlyPendingSimilar";
    private SimilarReviewUi review;
    private static final int VIEW_GROUP=704;
    private long returnId;
    private Button crossFilter;
    private int groupFilters;
    private volatile int filterToken;
    private android.app.AlertDialog filterDialog;
    private LinearLayout reviewActions;
    private Button stackSelected,mergeSelected,ignoreSelected;
    private int reviewState=1;
    private BatchWorkbench batches;
    private static final String[] STATES={"全部","待处理","已堆叠","已忽略"};
    private String resultError;
    private volatile int request;
    private boolean active, resultsLoaded, indexReloadScheduled;

    private final Runnable reloadAfterIndexChange = () -> {
        indexReloadScheduled = false;
        reload(false);
    };
    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if ((getPackageName() + CHANGED).equals(intent.getAction())) {
                renderStatus();
                if (!running) reload(true);
            } else if (!running && !indexReloadScheduled) {
                indexReloadScheduled = true;
                status.postDelayed(reloadAfterIndexChange, 1000);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedState) {
        Ui.prepare(this);
        super.onCreate(savedState);
        if (!BuildConfig.IMAGE_SEARCH) {
            finish();
            return;
        }
        clusters = new SimilarImageClusters(this);
        review = new SimilarReviewUi(this);
        batches=new BatchWorkbench(this,()->refreshReview(true));
        if(savedState!=null){
            reviewState=savedState.getInt("reviewState",1);
            String id=savedState.getString("reviewBatch");
            if(id!=null)getWindow().getDecorView().post(()->batches.open(id));
        }
        if(savedState!=null){
            similarReviewMode=savedState.getBoolean("similarReviewMode");
            groupFilters=savedState.getInt("groupFilters",savedState.getBoolean("onlyCrossDirectory")?LibraryQuery.CROSS:0);
            prevOnlyPending=savedState.getBoolean("prevOnlyPending",pendingPreference());
        }
        setContentView(R.layout.activity_gallery);
        LinearLayout root = (LinearLayout) ((ViewGroup) findViewById(android.R.id.content)).getChildAt(0);
        Ui.blueChrome(this, root);
        getWindow().setStatusBarColor(getColor(R.color.toolbar));

        Button backBtn = findViewById(R.id.btnBack);
        Ui.setVectorIcon(backBtn, R.drawable.ic_nav_back);
        backBtn.setOnClickListener(v -> onBackPressed());

        TextView title = findViewById(R.id.title);
        title.setText(TITLE);
        MarqueeTitleUi.enable(title);

        status = Ui.muted(this, "正在载入分组…");
        status.setTextSize(12);
        status.setPadding(dp(10), dp(4), dp(10), dp(4));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout summary=new LinearLayout(this);
        summary.setGravity(android.view.Gravity.CENTER_VERTICAL);
        summary.addView(status,new LinearLayout.LayoutParams(0,-2,1));
        crossFilter=Ui.button(this,getString(R.string.group_filter));
        crossFilter.setMinHeight(dp(48));
        crossFilter.setOnClickListener(v->showFilters());
        crossFilter.setOnLongClickListener(v->{
            if(groupFilters!=0){
                Haptics.perform(v,HapticFeedbackConstants.LONG_PRESS);
                applyFilters(0);
            }
            return true;
        });
        androidx.core.view.ViewCompat.addAccessibilityAction(crossFilter,getString(R.string.group_clear),(view,args)->{
            applyFilters(0);
            return true;
        });
        Button batch=Ui.button(this,"批次整理");
        batch.setMinWidth(0);batch.setMinimumWidth(0);batch.setTextSize(13);batch.setMinHeight(dp(48));
        batch.setPadding(dp(6),0,dp(6),0);
        batch.setTextColor(com.animeshelf.app.GalleryPalette.accent(this));
        batch.setOnClickListener(v->batch(null));
        summary.addView(batch,new LinearLayout.LayoutParams(-2,-2));
        summary.addView(crossFilter,new LinearLayout.LayoutParams(-2,-2));
        root.addView(summary,1,new LinearLayout.LayoutParams(-1,-2));

        grid = findViewById(R.id.grid);
        empty = findViewById(R.id.empty);
        emptyTitle = (TextView) empty.getChildAt(0);
        emptyHint = findViewById(R.id.emptyHint);
        selectionBar = findViewById(R.id.selectionBar);
        selectBtn = findViewById(R.id.btnSelect);
        Ui.setVectorIcon(selectBtn, R.drawable.ic_nav_more);
        selectBtn.setOnClickListener(v -> showMenu());
        ImageButton sort = findViewById(R.id.btnSort);
        sort.setImageDrawable(new ToolbarIcons.Icon("sort",Color.WHITE));
        sort.setOnClickListener(v->DisplayOptions.show(this,sort,currentQuery(),()->{
            grid.refreshPresentation();
            reload(true);
        }));
        adapter = new MediaAdapter(this);
        grid.setMediaAdapter(adapter);
        grid.recyclerAdapter().setHighlightMemberStacks(true);
        grid.setMediaColumns(MediaRecyclerView.adaptiveColumns(
                this, getSharedPreferences("display", 0).getInt("columns", 3)));
        presentation();
        grid.setOnMediaClickListener(position -> {
            if (adapter.isSelectionMode()) {
                adapter.toggleFromTap(adapter.getItem(position).id);
                drag.tapped(position);
                updateSelection();
            } else {
                openImage(adapter.getItem(position));
            }
        });
        grid.setOnGroupLongClickListener((groupKey, headerView) -> {
            if (pager == null || !pager.ready()) return;
            Haptics.perform(headerView, HapticFeedbackConstants.LONG_PRESS);
            if(similarReviewMode)selectGroup(groupKey);
            else review.headerMenu(groupKey,headerView);
        });
        drag = new SelectionDrag(grid, adapter, this::updateSelection);
        ((PullScanLayout) grid.getParent()).bind(this, grid, adapter::isSelectionMode);

        if (savedState != null) {
            filename = savedState.getString("filename", "");
            filterExpanded = savedState.getBoolean("filterExpanded", !filename.isEmpty());
        }
        browseUi = new MediaBrowseUi(this, title, findViewById(R.id.btnSearch), filename, filterExpanded, value -> {
            filename = value;
            if (pager != null) pager.filter(currentQuery());
        });

        selectionBar.removeAllViews();
        selectionBar.setPadding(0, 0, 0, 0);
        selectionBar.setBackground(null);
        selectionBar.addView(
                SelectionUi.bar(this, adapter::getSelectedList, this::currentQuery, () -> reload(true)),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        reviewActions=new LinearLayout(this);
        reviewActions.setGravity(android.view.Gravity.CENTER);
        Ui.bg(reviewActions,getColor(R.color.toolbar),26);
        stackSelected=reviewButton("堆叠",()->review.selectionAction(pager.selectedSimilarGroups(),adapter.getSelectedList(),true));
        ignoreSelected=reviewButton("忽略",()->review.selectionAction(pager.selectedSimilarGroups(),adapter.getSelectedList(),false));
        mergeSelected=reviewButton(getString(R.string.stack_dedup_action),()->review.mergeSelected(pager.selectedSimilarGroups(),adapter.getSelectedList()));
        reviewActions.setPadding(dp(5),dp(4),dp(5),dp(4));
        for(Button action:java.util.List.of(stackSelected,mergeSelected,ignoreSelected)){
            var layout=new LinearLayout.LayoutParams(-2,-2);
            if(action!=stackSelected)layout.setMarginStart(dp(7));
            reviewActions.addView(action,layout);
        }
        selectionBar.addView(reviewActions);
        selectionTop = SelectionUi.top(this, adapter::getSelectedList, this::currentQuery);
        ((ViewGroup) TitleCountLayout.toolbarOf(title)).addView(selectionTop);

        View.OnClickListener toggleAll = v -> {
            if (adapter.isSelectionMode() && pager != null) {
                pager.toggleAll();
                if (drag != null) drag.resetAnchor();
            }
        };
        title.setOnClickListener(toggleAll);
        View titleContainer = findViewById(R.id.titleContainer);
        if (titleContainer != null) titleContainer.setOnClickListener(toggleAll);

        pager = new PagedGrid(this, grid, adapter, count -> {
            if (!pager.ready()) return;
            resultsLoaded = true;
            resultError = null;
            renderStatus();
            updateSelection();
            if(returnId>0){
                long id=returnId;
                returnId=0;
                pager.returnToImage(id);
            }
        });
        if(savedState!=null)pager.restoreSimilarAnchor(savedState);
        pager.onLoadError(error -> {
            resultsLoaded = true;
            resultError = "无法读取分组 · " + SidecarManager.message(error);
            renderStatus();
            updateSelection();
        });
        updateSelection();
    }

    private int dp(int value) {
        return Ui.dp(this, value);
    }

    LibraryQuery currentQuery() {
        LibraryQuery q = SimilarImageClusters.gridQuery();
        DisplayOptions.applyMedia(this,q);
        q.grouping="similarGroups";
        q.onlyPendingSimilar=similarReviewMode?reviewState==1:pendingPreference();
        if(similarReviewMode)q.similarState=reviewState;
        q.groupFilters(groupFilters);
        q.filename = filename;
        return q;
    }

    private boolean pendingPreference(){
        return getSharedPreferences("display",0).getBoolean(ONLY_PENDING,false);
    }

    boolean reviewing(){return similarReviewMode;}

    private void setReviewMode(boolean enabled){
        if(similarReviewMode==enabled)return;
        if(enabled)prevOnlyPending=pendingPreference();
        else {
            review.close();
            getSharedPreferences("display",0).edit().putBoolean(ONLY_PENDING,prevOnlyPending).apply();
        }
        similarReviewMode=enabled;
        refreshReview(true);
    }

    void batch(Long leader){batch(leader,false);}
    void batch(Long leader,boolean stackOnly){
        if(pager==null||!pager.ready()){Ui.toast(this,"请等待列表载入");return;}
        batches.start(LibraryQuery.parse(pager.query.json()),pager.similarRun(),leader,
                leader==null?adapter.getSelectedList():java.util.List.of(),stackOnly);
    }

    void selectGroup(String key){
        if(pager!=null&&pager.ready())pager.selectGroup(key,this::updateSelection);
    }

    void refreshReview(boolean clearSelection){
        if(clearSelection&&adapter.isSelectionMode())adapter.setSelectionMode(false);
        updateSelection();
        reload(true);
    }

    boolean sameSelection(Set<Long> selected,LibraryQuery scope){
        return reviewing()&&pager.ready()&&selected.equals(adapter.getSelected())&&scope.json().equals(currentQuery().json());
    }

    private Button reviewButton(String label,Runnable action){
        Button button=Ui.button(this,label);
        button.setMinWidth(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(8),0,dp(8),0);
        button.setTextSize(13);
        button.setTextColor(Color.WHITE);
        Ui.bg(button,0x33ffffff,18);
        button.setOnClickListener(v->action.run());
        return button;
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (clusters == null) return;
        active = true;
        review.resume();
        IntentFilter filter = new IntentFilter(getPackageName() + CHANGED);
        filter.addAction(getPackageName() + ModelTasks.CHANGED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(changes, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(changes, filter);
        renderStatus();
        reload(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshFileBanner();
    }

    private void refreshFileBanner() {
        View rootView = ((ViewGroup) findViewById(android.R.id.content)).getChildAt(0);
        if (rootView instanceof ViewGroup) FileTaskBanner.refresh(this, (ViewGroup) rootView, 1);
    }

    @Override
    protected void onStop() {
        if (active) {
            active = false;
            request++;
            filterToken++;
            if(filterDialog!=null)filterDialog.dismiss();
            status.removeCallbacks(reloadAfterIndexChange);
            indexReloadScheduled = false;
            unregisterReceiver(changes);
        }
        super.onStop();
    }

    @Override
    public Object onRetainNonConfigurationInstance(){
        return review==null?null:review.retain();
    }

    @Override
    protected void onDestroy() {
        if(review!=null)review.close();
        if (pager != null) pager.close();
        reader.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void clearSubmittedSelection(Set<Long> ids) {
        if (adapter != null && adapter.removeSubmittedSelection(ids)) updateSelection();
    }

    @Override
    protected void onFilesChanged(long stackSource) {
        refreshFileBanner();
        if (stackSource != stackChangeSource) reload(true);
    }

    private void reload(boolean results) {
        if (!active || isDestroyed()) return;
        if (results) {
            LibraryQuery q = currentQuery();
            if (pager.hasLoadedOrPending() && pager.activeQuery().json().equals(q.json())) {
                pager.refreshVisible(grid);
            } else {
                pager.changeSimilarQuery(q);
            }
        }
        int generation = ++request;
        reader.execute(() -> {
            if (generation != request) return;
            try {
                SimilarImageClusters.Status model = clusters.status();
                runOnUiThread(() -> {
                    if (!active || isDestroyed() || generation != request) return;
                    saved = model;
                    renderStatus();
                });
            } catch (RuntimeException error) {
                runOnUiThread(() -> {
                    if (active && generation == request) {
                        status.setText("无法读取索引 · " + SidecarManager.message(error));
                    }
                });
            }
        });
    }

    private void renderStatus() {
        var current = progress;
        ImageSearchService.Progress indexing = ImageSearchService.progress();
        String detail;
        if (indexing != null && indexing.scope().equals(scope.json())) detail = indexing.summary(this);
        else detail = saved == null ? "正在读取索引…" : "已索引 " + saved.coverage().ready() + " / " + saved.coverage().total() + " 张";
        if (resultsLoaded && resultError == null) detail += similarReviewMode?" · 整理模式 · "+STATES[reviewState]+" "+grid.sectionCount()+" 组"
                :" · "+grid.sectionCount()+" 组相似图像";
        if (running) {
            if (stopping) detail += "\n正在停止查找…";
            else if (current == null) detail += "\n正在准备查找…";
            else if (current.saving()) detail += "\n正在保存分组…";
            else detail += "\n正在比对 " + current.compared() + " / " + current.total() + " 张";
        } else if (message != null) detail += "\n" + message;
        status.setText(detail);
        boolean hasImages = adapter.getCount() > 0;
        grid.setVisibility(hasImages ? View.VISIBLE : View.GONE);
        empty.setVisibility(hasImages ? View.GONE : View.VISIBLE);
        String emptyMsg;
        if (resultError != null) emptyMsg = resultError;
        else if (!resultsLoaded) emptyMsg = "正在载入分组…";
        else if (running) emptyMsg = "查找完成后将在这里显示分组";
        else if (saved == null) emptyMsg = "正在读取索引…";
        else if (saved.coverage().total() == 0) emptyMsg = "图库暂无可比对的图片";
        else if (saved.coverage().ready() == 0) emptyMsg = "从右上角菜单补建索引后即可查找";
        else if (saved.compared() == 0) emptyMsg = "从右上角菜单开始查找";
        else if (!filename.isEmpty()) emptyMsg = "没有符合搜索条件的相似图像";
        else if(groupFilters!=0)emptyMsg=getString(R.string.group_none);
        else emptyMsg = similarReviewMode?"没有待整理的相似组":"没有找到符合条件的相似图像";
        emptyTitle.setText(emptyMsg);
        emptyHint.setText(R.string.group_clear);
        emptyHint.setMinHeight(dp(48));
        emptyHint.setOnClickListener(v->applyFilters(0));
        emptyHint.setVisibility(groupFilters==0?View.GONE:View.VISIBLE);
    }

    private int boundFilters=-1;
    private void bindFilters(){
        if(boundFilters==groupFilters)return;
        boundFilters=groupFilters;
        int count=Integer.bitCount(groupFilters);
        String badge=count==0?"":count==1?" ①":count==2?" ②":" ③";
        String text=getString(R.string.group_filter)+badge;
        if(!text.contentEquals(crossFilter.getText()))crossFilter.setText(text);
        crossFilter.setSelected(count>0);
        crossFilter.setTextColor(getColor(count>0?R.color.dialog_action:R.color.muted));
        StringBuilder label=new StringBuilder(text);
        if((groupFilters&LibraryQuery.CROSS)!=0)label.append(" · ").append(getString(R.string.group_cross));
        if((groupFilters&LibraryQuery.SAME)!=0)label.append(" · ").append(getString(R.string.group_same));
        if((groupFilters&LibraryQuery.NAMED)!=0)label.append(" · ").append(getString(R.string.group_named));
        if((groupFilters&LibraryQuery.EXACT)!=0)label.append(" · ").append(getString(R.string.group_exact));
        crossFilter.setContentDescription(label);
    }

    private void applyFilters(int draft){
        int token=++filterToken;
        if(draft==groupFilters||!active)return;
        LibraryQuery next=currentQuery();
        next.groupFilters(draft);
        int oldDir=groupFilters&3,newDir=draft&3;
        boolean narrower=(newDir!=0&&newDir!=oldDir)||(draft&~groupFilters&12)!=0;
        if(!narrower||adapter.getSelected().isEmpty()){
            commitFilters(draft);
            return;
        }
        Set<Long> snapshot=Set.copyOf(adapter.getSelected());
        String current=currentQuery().json();
        reader.execute(()->{
            if(token!=filterToken)return;
            int lost;
            try{lost=next.outsideSelection(AppDatabase.get(this),snapshot);}
            catch(RuntimeException failed){
                runOnUiThread(()->{if(token==filterToken&&active)Ui.toast(this,getString(R.string.group_changed));});
                return;
            }
            runOnUiThread(()->{
                if(token!=filterToken||!active||isFinishing()||isDestroyed())return;
                Runnable accept=()->{
                    if(token!=filterToken||!active)return;
                    if(!snapshot.equals(adapter.getSelected())||!current.equals(currentQuery().json())){
                        Ui.toast(this,getString(R.string.group_changed));
                        return;
                    }
                    commitFilters(draft);
                };
                if(lost==0)accept.run();
                else new android.app.AlertDialog.Builder(this).setMessage(getString(R.string.group_remove,lost))
                        .setNegativeButton(android.R.string.cancel,null)
                        .setPositiveButton(R.string.group_apply,(d,w)->accept.run()).show();
            });
        });
    }

    private void commitFilters(int mask){
        groupFilters=mask;
        bindFilters();
        reload(true);
    }

    private void showFilters(){
        ++filterToken;
        android.widget.ScrollView sheet=new android.widget.ScrollView(this){
            float start;
            boolean top;
            @Override public boolean dispatchTouchEvent(android.view.MotionEvent e){
                int action=e.getActionMasked();
                if(action==android.view.MotionEvent.ACTION_DOWN){
                    start=e.getRawY();
                    top=!canScrollVertically(-1);
                }else if(action==android.view.MotionEvent.ACTION_UP&&top&&e.getRawY()-start>dp(80)){
                    if(filterDialog!=null)filterDialog.dismiss();
                    return true;
                }
                return super.dispatchTouchEvent(e);
            }
        };
        LinearLayout list=new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(20),dp(6),dp(20),dp(8));
        sheet.addView(list);
        list.addView(Ui.title(this,getString(R.string.group_dirs),15));
        android.widget.RadioGroup dirs=new android.widget.RadioGroup(this);
        int[] ids={View.generateViewId(),View.generateViewId(),View.generateViewId()};
        int[] labels={R.string.group_any,R.string.group_cross,R.string.group_same};
        for(int i=0;i<3;i++){
            android.widget.RadioButton option=new android.widget.RadioButton(this);
            option.setId(ids[i]);
            option.setMinHeight(dp(48));
            option.setText(labels[i]);
            dirs.addView(option);
        }
        dirs.check(ids[groupFilters&3]);
        list.addView(dirs);
        list.addView(Ui.title(this,getString(R.string.group_extra),15));
        var named=new android.widget.CheckBox(this);
        named.setText(R.string.group_named);
        named.setChecked((groupFilters&LibraryQuery.NAMED)!=0);
        var exact=new android.widget.CheckBox(this);
        exact.setText(R.string.group_exact);
        exact.setChecked((groupFilters&LibraryQuery.EXACT)!=0);
        for(var box:java.util.List.of(named,exact)){
            box.setMinHeight(dp(48));
            list.addView(box);
        }
        list.addView(Ui.muted(this,getString(R.string.group_hash)));
        filterDialog=new android.app.AlertDialog.Builder(this).setTitle(R.string.group_filter_title)
                .setView(sheet).setNeutralButton(R.string.group_reset,null)
                .setPositiveButton(R.string.group_apply,(d,w)->{
                    int dir=dirs.indexOfChild(dirs.findViewById(dirs.getCheckedRadioButtonId()));
                    applyFilters(Math.max(0,dir)|(named.isChecked()?LibraryQuery.NAMED:0)
                            |(exact.isChecked()?LibraryQuery.EXACT:0));
                }).create();
        filterDialog.setOnDismissListener(d->{if(d==filterDialog)filterDialog=null;});
        filterDialog.show();
        filterDialog.getButton(-3).setOnClickListener(v->{dirs.check(ids[0]);named.setChecked(false);exact.setChecked(false);});
        android.view.Window window=filterDialog.getWindow();
        if(window!=null){
            window.setGravity(android.view.Gravity.BOTTOM);
            window.setLayout(Math.min(dp(560),getResources().getDisplayMetrics().widthPixels),-2);
        }
    }

    private void updateSelection() {
        boolean mode = adapter.isSelectionMode();
        if (browseUi != null) browseUi.selecting(mode);
        SlideChrome.vertical(selectionBar, mode, 1);
        TextView heading = findViewById(R.id.title);
        TextView titleCount = findViewById(R.id.titleCount);
        if (mode) {
            if (titleCount != null) titleCount.setVisibility(View.GONE);
            MarqueeTitleUi.disable(heading);
            SelectionUi.count(heading, adapter.getSelected().size(), pager == null ? 0 : pager.total);
        } else {
            boolean changed = !TITLE.contentEquals(heading.getText());
            if (changed) heading.setText(TITLE);
            if (changed || !MarqueeTitleUi.isEnabled(heading)) MarqueeTitleUi.reset(heading);
            else MarqueeTitleUi.enable(heading);
            heading.setContentDescription(null);
            if (titleCount != null) {
                titleCount.setText(" (" + (pager == null ? 0 : pager.total) + ")");
                titleCount.setVisibility(View.VISIBLE);
            }
        }
        selectionTop.setVisibility(mode&&!similarReviewMode?View.VISIBLE:View.GONE);
        boolean hasSelected = !adapter.getSelected().isEmpty();
        SelectionUi.enabled(selectionTop, hasSelected);
        LinearLayout ordinary=(LinearLayout)selectionBar.getChildAt(0);
        ordinary.setVisibility(similarReviewMode?View.GONE:View.VISIBLE);
        if(!similarReviewMode)SelectionUi.enabled(ordinary,hasSelected);
        reviewActions.setVisibility(similarReviewMode?View.VISIBLE:View.GONE);
        var counts=similarReviewMode&&pager!=null?pager.selectedSimilarGroups():java.util.Map.<Long,Integer>of();
        int stackable=0;
        for(int count:counts.values())if(count>=2)stackable++;
        stackSelected.setText(counts.size()>1?"按组堆叠":"堆叠");
        stackSelected.setContentDescription(stackSelected.getText()+"，"+stackable+" 组");
        mergeSelected.setEnabled(!counts.isEmpty());
        stackSelected.setEnabled(stackable>0);
        ignoreSelected.setContentDescription("忽略所选 "+counts.size()+" 组");
        ignoreSelected.setEnabled(!counts.isEmpty());
        grid.recyclerAdapter().setGroupReview(similarReviewMode?review:null,mode,counts);
        bindFilters();
        findViewById(R.id.btnSort).setVisibility(mode?View.GONE:View.VISIBLE);
        selectBtn.setVisibility(mode&&!similarReviewMode ? View.GONE : View.VISIBLE);
        Button back = findViewById(R.id.btnBack);
        Ui.setVectorIcon(back, mode ? R.drawable.ic_nav_close : R.drawable.ic_nav_back);
        back.setContentDescription(mode ? "取消选择" : "返回");
    }

    @Override
    public void onBackPressed() {
        if (adapter != null && adapter.isSelectionMode()) {
            adapter.setSelectionMode(false);
            updateSelection();
        } else if(similarReviewMode){
            setReviewMode(false);
        } else if (browseUi != null && browseUi.expanded()) {
            browseUi.toggle();
        } else {
            super.onBackPressed();
        }
    }

    public PopupMenu showMenu() {
        var display = getSharedPreferences("display", 0);
        return MediaBrowseUi.menu(this, selectBtn, currentQuery(), this::presentation, () -> {}, menu -> {
            var items = menu.getMenu();
            items.removeItem(2);
            items.add(3,40,22,similarReviewMode?"退出整理":"快速整理堆叠")
                    .setOnMenuItemClickListener(item->{setReviewMode(!similarReviewMode);return true;});
            items.add(3,41,23,"仅显示待处理相似组").setCheckable(true)
                    .setChecked(similarReviewMode?reviewState==1:pendingPreference()).setEnabled(!similarReviewMode)
                    .setOnMenuItemClickListener(item->{display.edit().putBoolean(ONLY_PENDING,!pendingPreference()).apply();reload(true);return true;});
            if(similarReviewMode)items.add(3,53,25,"处理状态 · "+STATES[reviewState]).setOnMenuItemClickListener(item->{
                new android.app.AlertDialog.Builder(this).setTitle("处理状态").setSingleChoiceItems(STATES,reviewState,(dialog,n)->{
                    dialog.dismiss();reviewState=n;refreshReview(true);
                }).show();return true;
            });
            items.add(3,54,26,"批次记录与继续处理").setOnMenuItemClickListener(item->{batches.history(0);return true;});
            int remaining=review.pendingCount();
            if(similarReviewMode&&remaining>0)items.add(3,43,24,"继续跨目录处理（"+remaining+" 组）")
                    .setOnMenuItemClickListener(item->{review.openPending();return true;});
            int ignored=review.ignoredCount();
            items.add(3,42,24,"重置已忽略的相似组（"+ignored+"）").setEnabled(ignored>0)
                    .setOnMenuItemClickListener(item->{review.resetIgnored(ignored);return true;});
            items.add(1, 12, 3, "切换文件短路径可见").setOnMenuItemClickListener(item -> {
                display.edit().putBoolean(PATHS, !display.getBoolean(PATHS, false)).apply();
                presentation();
                return true;
            });
            items.add(2, 3, 20, running ? (stopping ? "正在停止…" : "停止查找")
                    : saved != null && saved.compared() > 0 ? "刷新分组" : "开始查找")
                    .setEnabled(running ? !stopping : saved != null && saved.coverage().ready() > 0)
                    .setOnMenuItemClickListener(item -> {
                        refresh();
                        return true;
                    });
            items.add(2, 4, 21, ImageSearchService.running() ? "查看索引任务" : "补建索引")
                    .setEnabled(ImageSearchService.running() || saved != null && saved.coverage().total() > saved.coverage().ready())
                    .setOnMenuItemClickListener(item -> {
                        prepareIndex();
                        return true;
                    });
        });
    }

    private void presentation() {
        adapter.showShortPaths(getSharedPreferences("display", 0).getBoolean(PATHS, false));
        grid.refreshPresentation();
    }

    private void prepareIndex() {
        if (ImageSearchService.running()) {
            startActivity(new Intent(this, ModelTasksActivity.class));
            return;
        }
        ImageSearchActivity.prepareModel(this, scope, model -> startActivityForResult(AssistActivity.importIntent(),
                model == ImageSearchModel.Kind.DINO ? IMPORT_DINO : IMPORT_SSCD));
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK) return;
        if(request==VIEW_GROUP){
            returnId=data==null?0:data.getLongExtra("lastViewed",0);
            if(active&&pager.ready()){pager.returnToImage(returnId);returnId=0;}
            return;
        }
        if (request == BatchRenameActivity.REQUEST) {
            if (adapter != null) {
                adapter.setSelectionMode(false);
                updateSelection();
            }
            reload(true);
            return;
        }
        if ((request == IMPORT_DINO || request == IMPORT_SSCD) && data != null && data.getData() != null) {
            ImageSearchService.launch(this, scope,
                    request == IMPORT_DINO ? ImageSearchModel.Kind.DINO : ImageSearchModel.Kind.SSCD, data.getData());
        }
    }

    private void refresh() {
        if (running) {
            stopping = true;
            renderStatus();
            return;
        }
        Context app = getApplicationContext();
        running = true;
        stopping = false;
        message = null;
        progress = null;
        renderStatus();
        searchWorker.execute(() -> {
            long[] notified = {0};
            SimilarImageClusters store = new SimilarImageClusters(app);
            boolean complete = false;
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                store.refresh(() -> stopping, update -> {
                    boolean first = progress == null;
                    progress = update;
                    long now = SystemClock.elapsedRealtime();
                    if (first || update.saving() || now - notified[0] >= 450) {
                        notifyChanged(app);
                        notified[0] = now;
                    }
                });
                complete = true;
            } catch (InterruptedException cancelled) {
                message = "查找已停止，仍可浏览上次完成的分组";
            } catch (Exception error) {
                message = "查找失败 · " + SidecarManager.message(error);
            } finally {
                stopping = false;
                running = false;
                progress = null;
                notifyChanged(app);
            }
            if (complete) store.removeLegacyPairs();
        });
    }

    private static void notifyChanged(Context context) {
        context.sendBroadcast(new Intent(context.getPackageName() + CHANGED).setPackage(context.getPackageName()));
    }

    private void openImage(Models.MediaItem media) {
        // An item still bound while a filter is loading belongs to the displayed query.
        LibraryQuery group=pager.query.mode.equals("similarClusters")?LibraryQuery.parse(pager.query.json()):currentQuery();
        group.mode="similarImages";
        group.id=media.similarLeader;
        group.rule=pager.similarRun();
        startActivityForResult(new Intent(this, ViewerActivity.class)
                .putExtra("query",group.json())
                .putExtra("neighbors",pager.groupNeighbors(media.id,media.similarLeader))
                .putExtra("selectedId",media.id),VIEW_GROUP);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        if(pager!=null)pager.saveSimilarAnchor(out);
        out.putBoolean("similarReviewMode",similarReviewMode);
        out.putInt("reviewState",reviewState);
        if(batches!=null)out.putString("reviewBatch",batches.openId());
        out.putInt("groupFilters",groupFilters);
        out.putBoolean("prevOnlyPending",prevOnlyPending);
        out.putString("filename", filename);
        out.putBoolean("filterExpanded", browseUi != null && browseUi.expanded());
        super.onSaveInstanceState(out);
    }
}
