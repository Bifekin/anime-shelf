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
import com.animeshelf.app.ActionStyle;
import com.animeshelf.app.AssistActivity;
import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.BatchWorkbench;
import com.animeshelf.app.BaseGalleryActivity;
import com.animeshelf.app.DisplayOptions;
import com.animeshelf.app.ToolbarIcons;
import com.animeshelf.app.FileTaskBanner;
import com.animeshelf.app.Haptics;
import com.animeshelf.app.ImageScope;
import com.animeshelf.app.ImageSearchIndex;
import com.animeshelf.app.SearchWrap;
import com.animeshelf.app.StackScopePanel;
import com.animeshelf.app.hidden.HiddenPrefs;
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
import com.animeshelf.app.SimilarFilterSheet;
import com.animeshelf.app.SimilarReview;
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
public final class SimilarImagesActivity extends BaseGalleryActivity implements com.animeshelf.app.TaskFeedback.Detail {
    private String displayedIndexToken,displayedIndexScope;

    @Override public boolean showingTask(String token,boolean needsReview) {
        return !needsReview && active && scopeLoaded && token.equals(displayedIndexToken)
                && displayedIndexScope.equals(scope.json()) && status.isShown();
    }

    private static final int IMPORT_DINO = 701, IMPORT_SSCD = 702;
    private static final String CHANGED = SimilarReview.CHANGED, PATHS = "showSimilarPaths";
    private static final ExecutorService searchWorker = Executors.newSingleThreadExecutor();
    private static volatile boolean running, stopping;
    private static volatile String message;
    private static volatile SimilarImageClusters.Progress progress;

    // Only a change already applied by this activity's review callback may skip the grid reload.
    private static final AtomicLong NEXT_STACK_SOURCE = new AtomicLong();
    private long stackChangeSource = NEXT_STACK_SOURCE.incrementAndGet();

    long stackChangeSource() { return stackChangeSource; }

    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private LibraryQuery scope = new LibraryQuery();
    private StackScopePanel panel;
    private Button range,quick;
    private boolean scopeLoaded,needsRefresh,invalidScope;
    private long visibility=HiddenPrefs.visibilityRevision();
    private String importScope;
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
    private boolean filterExpanded,similarReviewMode;
    private SimilarReviewUi review;
    private static final int VIEW_GROUP=704;
    private long returnId;
    private Button crossFilter;
    private int groupFilters;
    private volatile int filterToken;
    private android.app.AlertDialog filterDialog;
    private LinearLayout reviewActions;
    private Button stackSelected,ignoreSelected,batch;
    private int reviewState=1;
    private BatchWorkbench batches;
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
            } else if (!running) {
                String source=intent.getStringExtra(ModelTasks.EXTRA_SOURCE);
                if(ModelTasks.ASSIST.equals(source))return;
                var progress=ImageSearchService.progress();
                if(ModelTasks.IMAGE_SEARCH.equals(source)&&saved!=null&&progress!=null&&scope.json().equals(progress.scope())){
                    saved=new SimilarImageClusters.Status(saved.compared(),progress.coverage());
                    renderStatus();
                }else if(!indexReloadScheduled){
                    indexReloadScheduled=true;
                    status.postDelayed(reloadAfterIndexChange,1000);
                }
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedState) {
        Ui.prepare(this);
        super.onCreate(savedState);
        clusters = new SimilarImageClusters(this);
        review = new SimilarReviewUi(this);
        if(getLastNonConfigurationInstance() instanceof BatchWorkbench retained){
            batches=retained;
            stackChangeSource=batches.source();
        }else batches=new BatchWorkbench(this,stackChangeSource,this::batchFinished);
        if(savedState!=null)reviewState=savedState.getInt("reviewState",1);
        if(savedState!=null){
            similarReviewMode=savedState.getBoolean("similarReviewMode");
            groupFilters=savedState.getInt("groupFilters",savedState.getBoolean("onlyCrossDirectory")?LibraryQuery.CROSS:0);
        }
        setContentView(R.layout.activity_gallery);
        LinearLayout root = (LinearLayout) ((ViewGroup) findViewById(android.R.id.content)).getChildAt(0);
        Ui.blueChrome(this, root);
        getWindow().setStatusBarColor(getColor(R.color.toolbar));

        Button backBtn = findViewById(R.id.btnBack);
        Ui.setVectorIcon(backBtn, R.drawable.ic_nav_back);
        backBtn.setOnClickListener(v -> onBackPressed());

        TextView title = findViewById(R.id.title);
        title.setText(R.string.nav_dest_image_stacks);
        MarqueeTitleUi.enable(title);

        status = Ui.muted(this, "正在载入分组…");
        status.setTextSize(12);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout summary=new LinearLayout(this);
        // Summary and grid share the window background, including the empty state.
        Ui.themeText(status,Color.TRANSPARENT);
        summary.setOrientation(LinearLayout.VERTICAL);
        summary.setBaselineAligned(false);
        summary.setPaddingRelative(dp(10),dp(2),dp(10),dp(6));
        status.setPadding(0,dp(3),0,dp(5));
        LinearLayout info=new LinearLayout(this);
        info.setGravity(android.view.Gravity.CENTER_VERTICAL);
        info.addView(status,new LinearLayout.LayoutParams(0,-2,1));
        info.addView(com.animeshelf.app.ContextHelp.guide(this,"图片堆叠",
                "图片范围可指定或排除文件夹，包含其子目录。刷新分组会复用已有索引。\n\n筛选中的「补充已有堆叠」会把新增散图和已有成员比较，不限于封面。补入后保留原封面和顺序。\n\n相似分组只供核对。表情或构图相近也可能是不同作品，堆叠不会自动删除这些差分图。",
                com.animeshelf.app.AppGuideActivity.Topic.IMAGE_SEARCH));
        summary.addView(info,new LinearLayout.LayoutParams(-1,-2));
        SearchWrap actions=new SearchWrap(this);
        summary.addView(actions,new LinearLayout.LayoutParams(-1,-2));
        panel=new StackScopePanel(this,new ImageSearchIndex(AppDatabase.get(this)),this::changeScope);
        range=Ui.button(this,"图片范围 ▾");
        styleFilter(range,false);
        range.setSingleLine(true);
        range.setEllipsize(android.text.TextUtils.TruncateAt.END);
        range.setMaxWidth(dp(148));
        range.setEnabled(false);
        range.setOnClickListener(v->{
            if(!running&&!batches.busy()&&!review.busy())panel.show(scope);
            else Ui.toast(this,"请等待当前任务结束再切换范围");
        });
        quick=Ui.button(this,"快速整理");
        styleFilter(quick,similarReviewMode);
        quick.setOnClickListener(v->setReviewMode(!similarReviewMode));
        crossFilter=Ui.button(this,getString(R.string.group_filter));
        crossFilter.setOnClickListener(v->showFilters());
        crossFilter.setOnLongClickListener(v->{
            if(groupFilters!=0||reviewState!=0){
                Haptics.perform(v,HapticFeedbackConstants.LONG_PRESS);
                applyFilters(0,0);
            }
            return true;
        });
        androidx.core.view.ViewCompat.addAccessibilityAction(crossFilter,getString(R.string.group_clear),(view,args)->{
            applyFilters(0,0);
            return true;
        });
        batch=Ui.button(this,"批量堆叠");
        batch.setMinWidth(0);batch.setMinimumWidth(0);batch.setTextSize(13);
        batch.setMinHeight(dp(30));batch.setMinimumHeight(dp(30));
        batch.setPadding(dp(6),0,dp(6),0);
        batch.setOnClickListener(v->{
            if(adapter.isSelectionMode()){
                if(adapter.getSelected().isEmpty()){Ui.toast(this,"请先选择图片");return;}
                batch(null,java.util.List.copyOf(adapter.getSelectedList()));
            }else batch(null,null);
        });
        actions.addView(range,new LinearLayout.LayoutParams(-2,-2));
        actions.addView(crossFilter,new LinearLayout.LayoutParams(-2,-2));
        actions.addView(quick,new LinearLayout.LayoutParams(-2,-2));
        actions.addView(batch,new LinearLayout.LayoutParams(-2,-2));
        styleFilter(batch,false);
        root.addView(summary,1,new LinearLayout.LayoutParams(-1,-2));

        grid = findViewById(R.id.grid);
        grid.setMasonrySupported(true);
        empty = findViewById(R.id.empty);
        emptyTitle = (TextView) empty.getChildAt(0);
        emptyHint = findViewById(R.id.emptyHint);
        Ui.themeText(emptyTitle,Color.TRANSPARENT);
        Ui.themeText(emptyHint,Color.TRANSPARENT);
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
            selectGroup(groupKey);
        });
        drag = new SelectionDrag(grid, adapter, this::updateSelection);
        drag.bindContextMenu(() -> reload(true));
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
        reviewActions.setBaselineAligned(false);
        Ui.bg(reviewActions,com.animeshelf.app.GalleryPalette.toolbar(this),7);
        stackSelected=reviewButton("堆叠",()->review.selectionAction(pager.selectedSimilarGroups(),adapter.getSelectedList(),true));
        ignoreSelected=reviewButton("忽略",()->review.selectionAction(pager.selectedSimilarGroups(),adapter.getSelectedList(),false));
        reviewActions.setPadding(dp(5),dp(4),dp(5),dp(4));
        for(Button action:java.util.List.of(stackSelected,ignoreSelected)){
            var layout=new LinearLayout.LayoutParams(-2,-2);
            if(action!=stackSelected)layout.setMarginStart(dp(8));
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
        if(savedState!=null){
            importScope=savedState.getString("importScope");
            String previous=savedState.getString("displayScope");
            if(previous!=null){
                scope=ImageScope.decode(previous,true);
                scopeLoaded=savedState.getLong("scopeVisibility",-1)==visibility;
                needsRefresh=savedState.getBoolean("needsRefresh");
            }
            panel.restore(savedState);
        }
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
        q.stackScope=scope.stackScope;
        DisplayOptions.applyMedia(this,q);
        q.grouping="similarGroups";
        q.similarState=reviewState;
        q.onlyPendingSimilar=reviewState==1;
        q.groupFilters(groupFilters);
        q.filename = filename;
        return q;
    }


    String similarRun(){return pager.similarRun();}

    private void setReviewMode(boolean enabled){
        if(similarReviewMode==enabled)return;
        if(!enabled)review.close();
        similarReviewMode=enabled;
        refreshReview(true);
    }

    void batch(Long leader,java.util.List<Long> selected){
        if(!canReview()||review.busy())return;
        if(leader==null&&(selected==null?pager.total:selected.size())<2){
            Ui.toast(this,"请至少选择同一相似组的两张图片");
            return;
        }
        batches.start(LibraryQuery.parse(pager.query.json()),pager.similarRun(),leader,selected);
    }

    void selectGroup(String key){
        if(canReview())pager.selectGroup(key,this::updateSelection,()->!running&&!batches.busy());
    }

    boolean canReview(){
        if(!scopeLoaded||needsRefresh||invalidScope){Ui.toast(this,"请先确认范围并刷新分组");return false;}
        if(running){Ui.toast(this,"正在刷新分组，请稍候");return false;}
        if(pager==null||!pager.ready()){Ui.toast(this,"请等待列表载入");return false;}
        return !batches.busy();
    }

    private boolean canRefresh(){
        return !adapter.isSelectionMode()&&!batches.busy()&&!review.busy();
    }

    void refreshReview(boolean clearSelection){
        if(clearSelection&&adapter.isSelectionMode())adapter.setSelectionMode(false);
        updateSelection();
        reload(true);
    }


    private Button reviewButton(String label,Runnable action){
        Button button=Ui.button(this,label);
        ActionStyle.similarAction(button,"堆叠".equals(label));
        button.setOnClickListener(v->action.run());
        return button;
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (clusters == null) return;
        active = true;
        invalidateHiddenSelection();
        batches.attach(this,this::batchFinished);
        batches.checkRecovery();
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
        if(grid!=null)grid.refreshPresentation();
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
            batches.detach(isChangingConfigurations());
            request++;
            filterToken++;
            if(filterDialog!=null)filterDialog.dismiss();
            status.removeCallbacks(reloadAfterIndexChange);
            indexReloadScheduled = false;
            unregisterReceiver(changes);
        }
        super.onStop();
    }


    @Override public Object onRetainNonConfigurationInstance(){return batches;}

    private void batchFinished(){
        refreshFileBanner();
        refreshReview(true);
    }

    @Override
    protected void onDestroy() {
        if(panel!=null)panel.close();
        if(batches!=null&&!isChangingConfigurations())batches.close();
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
        if(invalidateHiddenSelection()){reload(true);return;}
        refreshFileBanner();
        if (stackSource != stackChangeSource && !batches.busy()) reload(true);
    }

    private boolean invalidateHiddenSelection(){
        long now=HiddenPrefs.visibilityRevision();
        if(now==visibility||adapter==null)return false;
        visibility=now;
        ++request;
        ++filterToken;
        returnId=0;
        saved=null;
        scopeLoaded=resultsLoaded=false;
        if(adapter.isSelectionMode())adapter.setSelectionMode(false);
        panel.close();
        updateSelection();
        renderStatus();
        return true;
    }

    private void changeScope(LibraryQuery next){
        if(!active||running||batches.busy()||review.busy())return;
        if(!invalidScope&&scope.stackScope.equals(next.stackScope))return;
        scopeLoaded=false;
        range.setEnabled(false);
        filterToken++;
        resultsLoaded=false;
        returnId=0;
        if(adapter.isSelectionMode())adapter.setSelectionMode(false);
        updateSelection();
        message=null;
        saved=null;
        renderStatus();
        ++request;
        AppDatabase db=AppDatabase.get(this);
        reader.execute(()->{
            try{ImageScope.saveStack(db,next);}
            catch(RuntimeException ex){
                runOnUiThread(()->{if(active)Ui.toast(this,"保存范围失败 · "+SidecarManager.message(ex));});
            }
            runOnUiThread(()->reload(true));
        });
    }

    private void reload(boolean results) {
        if (!active || isDestroyed()) return;
        invalidateHiddenSelection();
        if(indexReloadScheduled){
            status.removeCallbacks(reloadAfterIndexChange);
            indexReloadScheduled=false;
        }
        // Retain the scroll anchor immediately, before an unrelated file notification or
        // asynchronous coverage read can change the visible rows. The SQL checks the run.
        boolean started=results&&scopeLoaded&&!invalidScope;
        if(started){
            LibraryQuery current=currentQuery();
            if(pager.hasLoadedOrPending()&&pager.activeQuery().json().equals(current.json()))pager.refreshVisible(grid);
            else pager.changeSimilarQuery(current);
        }
        int generation = ++request;
        reader.execute(() -> {
            if (generation != request) return;
            try {
                AppDatabase db=AppDatabase.get(this);
                LibraryQuery target=ImageScope.loadStack(db);
                ImageScope.checkVolumes(db,target);
                boolean stale=!ImageScope.current(db.getReadableDatabase());
                SimilarImageClusters.Status model = clusters.status(target);
                runOnUiThread(() -> {
                    if (!active || isDestroyed() || generation != request) return;
                    if(invalidateHiddenSelection()){reload(true);return;}
                    boolean changed=!scopeLoaded||invalidScope||needsRefresh!=stale||!scope.stackScope.equals(target.stackScope);
                    scopeLoaded=true;
                    invalidScope=false;
                    scope=target;
                    needsRefresh=stale;
                    range.setEnabled(!running);
                    range.setText(StackScopePanel.label(target)+" ▾");
                    styleFilter(range,!target.stackScope.isEmpty());
                    if(changed){
                        if(adapter.isSelectionMode())adapter.setSelectionMode(false);
                        resultsLoaded=false;
                        resultError=null;
                        updateSelection();
                    }
                    saved = model;
                    if((results&&!started)||changed||!pager.hasLoadedOrPending()||!pager.activeQuery().json().equals(currentQuery().json())){
                        LibraryQuery q=currentQuery();
                        if(!changed&&pager.hasLoadedOrPending()&&pager.activeQuery().json().equals(q.json()))pager.refreshVisible(grid);
                        else pager.changeSimilarQuery(q);
                    }
                    renderStatus();
                });
            } catch (RuntimeException error) {
                runOnUiThread(() -> {
                    if (active && generation == request) {
                        invalidScope=true;
                        scopeLoaded=false;
                        saved=null;
                        if(adapter.isSelectionMode())adapter.setSelectionMode(false);
                        updateSelection();
                        range.setText("重选范围 ▾");
                        range.setEnabled(true);
                        renderStatus();
                        status.setText("无法读取范围 · " + SidecarManager.message(error));
                    }
                });
            }
        });
    }

    private void renderStatus() {
        grid.setSelectOnLongPress(!running);
        batch.setEnabled(!running&&scopeLoaded&&!needsRefresh&&reviewState!=3);
        range.setEnabled(!running&&(scopeLoaded||invalidScope));
        var current = progress;
        ImageSearchService.Progress indexing = ImageSearchService.progress();
        String detail;
        if (indexing != null && indexing.scope().equals(scope.json())) {
            displayedIndexToken=indexing.token();
            displayedIndexScope=indexing.scope();
            detail=indexing.summary(this);
        }
        else detail = saved == null ? "正在读取索引…" : "已索引 " + saved.coverage().ready() + " / " + saved.coverage().total() + " 张";
        if(needsRefresh)detail+=" · 待刷新";
        else if(resultsLoaded&&scopeLoaded&&resultError==null)detail+=" · "+(similarReviewMode?"整理 · ":"")
                +SimilarFilterSheet.state(this,reviewState)+" "+grid.sectionCount()+" 组";
        if (running) {
            if (stopping) detail += "\n正在停止查找…";
            else if (current == null) detail += "\n正在准备查找…";
            else if (current.saving()) detail += "\n正在保存分组…";
            else detail += "\n正在比对 " + current.compared() + " / " + current.total() + " 张";
        } else if (message != null) detail += "\n" + message;
        status.setText(detail);
        boolean hasImages = scopeLoaded&&!needsRefresh&&resultsLoaded&&adapter.getCount()>0;
        grid.setVisibility(hasImages ? View.VISIBLE : View.GONE);
        empty.setVisibility(hasImages ? View.GONE : View.VISIBLE);
        String emptyMsg;
        if(invalidScope)emptyMsg="请重新选择图片范围";
        else if(needsRefresh&&!running)emptyMsg="当前范围需要重新生成分组";
        else if (resultError != null) emptyMsg = resultError;
        else if (!resultsLoaded) emptyMsg = "正在载入分组…";
        else if (running) emptyMsg = "查找完成后将在这里显示分组";
        else if (saved == null) emptyMsg = "正在读取索引…";
        else if (saved.coverage().total() == 0) emptyMsg = "图库暂无可比对的图片";
        else if (saved.coverage().ready() == 0) emptyMsg = "从右上角菜单补建索引后即可查找";
        else if (saved.compared() == 0) emptyMsg = "从右上角菜单开始查找";
        else if (!filename.isEmpty()) emptyMsg = "没有符合搜索条件的相似图像";
        else if(groupFilters!=0)emptyMsg=getString(R.string.group_none);
        else if(reviewState!=0)emptyMsg=getString(R.string.group_state_empty,SimilarFilterSheet.state(this,reviewState));
        else emptyMsg="没有找到符合条件的相似图像";
        emptyTitle.setText(emptyMsg);
        boolean refresh=!running&&scopeLoaded&&saved!=null&&(needsRefresh||saved.compared()==0)&&saved.coverage().ready()>0;
        boolean build=!running&&scopeLoaded&&saved!=null&&saved.coverage().total()>0&&saved.coverage().ready()==0;
        emptyHint.setText(refresh?"刷新分组":build?"补建索引":getString(R.string.group_clear));
        emptyHint.setMinHeight(dp(48));
        emptyHint.setOnClickListener(v->{if(refresh)refresh();else if(build)prepareIndex();else applyFilters(0,0);});
        emptyHint.setVisibility(!scopeLoaded||running||(!refresh&&!build&&(needsRefresh||groupFilters==0&&reviewState==0))?View.GONE:View.VISIBLE);
    }

    private static void styleFilter(TextView button,boolean selected){
        ActionStyle.similarFilter(button,selected);
        Ui.themeText(button,Color.TRANSPARENT);
    }

    private int boundFilters=-1;
    private void bindFilters(){
        int key=groupFilters|(reviewState<<6);
        if(boundFilters==key)return;
        boundFilters=key;
        int count=Integer.bitCount(groupFilters)+(reviewState==0?0:1);
        String badge=new String[]{""," ①"," ②"," ③"," ④"," ⑤"}[count];
        String text=getString(R.string.group_filter)+badge;
        if(!text.contentEquals(crossFilter.getText()))crossFilter.setText(text);
        styleFilter(crossFilter,count>0);
        StringBuilder label=new StringBuilder(text).append(" · ").append(SimilarFilterSheet.state(this,reviewState));
        if((groupFilters&LibraryQuery.NEW_STACK)!=0)label.append(" · ").append(getString(R.string.group_new_stack));
        if((groupFilters&LibraryQuery.APPEND_STACK)!=0)label.append(" · ").append(getString(R.string.group_append_stack));
        if((groupFilters&LibraryQuery.CROSS)!=0)label.append(" · ").append(getString(R.string.group_cross));
        if((groupFilters&LibraryQuery.SAME)!=0)label.append(" · ").append(getString(R.string.group_same));
        if((groupFilters&LibraryQuery.NAMED)!=0)label.append(" · ").append(getString(R.string.group_named));
        if((groupFilters&LibraryQuery.EXACT)!=0)label.append(" · ").append(getString(R.string.group_exact));
        crossFilter.setContentDescription(label);
    }

    private void applyFilters(int draft,int state){
        int token=++filterToken;
        if(draft==groupFilters&&state==reviewState||!active)return;
        LibraryQuery next=currentQuery();
        next.groupFilters(draft);
        next.similarState=state;
        next.onlyPendingSimilar=state==1;
        boolean narrower=(state!=reviewState&&state!=0)||(draft&~groupFilters)!=0;
        if(!narrower||adapter.getSelected().isEmpty()){
            commitFilters(draft,state);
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
                    commitFilters(draft,state);
                };
                if(lost==0)accept.run();
                else new com.animeshelf.app.GalleryDialogBuilder(this).setMessage(getString(R.string.group_remove,lost))
                        .setNegativeButton(android.R.string.cancel,null)
                        .setPositiveButton(R.string.group_apply,(d,w)->accept.run()).show();
            });
        });
    }

    private void commitFilters(int mask,int state){
        reviewState=state;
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
        filterDialog=SimilarFilterSheet.show(this,sheet,reviewState,groupFilters,this::applyFilters);
        filterDialog.setOnDismissListener(d->{if(d==filterDialog)filterDialog=null;});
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
            String title=getString(R.string.nav_dest_image_stacks);
            boolean changed = !title.contentEquals(heading.getText());
            if (changed) heading.setText(title);
            if (changed || !MarqueeTitleUi.isEnabled(heading)) MarqueeTitleUi.reset(heading);
            else MarqueeTitleUi.enable(heading);
            heading.setContentDescription(null);
            if (titleCount != null) {
                titleCount.setText(" (" + (pager == null ? 0 : pager.total) + ")");
                titleCount.setVisibility(scopeLoaded&&!needsRefresh&&resultsLoaded?View.VISIBLE:View.GONE);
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
        batch.setText(mode?"堆叠所选":"批量堆叠");
        quick.setText(similarReviewMode?"退出整理":"快速整理");
        if(quick.isSelected()!=similarReviewMode)styleFilter(quick,similarReviewMode);
        quick.setVisibility(mode?View.GONE:View.VISIBLE);
        batch.setVisibility(mode&&similarReviewMode?View.GONE:View.VISIBLE);
        stackSelected.setText(counts.size()>1?"按组堆叠":"堆叠");
        stackSelected.setContentDescription(stackSelected.getText()+"，"+stackable+" 组");
        stackSelected.setEnabled(stackable>0&&reviewState!=3);
        boolean restore=reviewState==3;
        ignoreSelected.setText(restore?"取消忽略":"忽略");
        ignoreSelected.setContentDescription(ignoreSelected.getText()+"所选 "+counts.size()+" 组");
        ignoreSelected.setEnabled(!counts.isEmpty());
        grid.recyclerAdapter().setGroupReview(similarReviewMode?review:null,mode,counts,restore);
        bindFilters();
        findViewById(R.id.btnSort).setVisibility(mode?View.GONE:View.VISIBLE);
        selectBtn.setVisibility(mode&&!similarReviewMode ? View.GONE : View.VISIBLE);
        Button back = findViewById(R.id.btnBack);
        Ui.setVectorIcon(back, mode ? R.drawable.ic_nav_close : R.drawable.ic_nav_back);
        back.setContentDescription(mode ? "取消选择" : "返回");
    }

    @Override
    public void onBackPressed() {
        if(batches!=null&&batches.stopForeground())return;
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
            if(batches.canRecover())items.add(3,54,26,"继续未完成的文件任务").setEnabled(!running)
                    .setOnMenuItemClickListener(item->{if(!running)batches.recover();return true;});
            int ignored=review.ignoredCount();
            items.add(3,42,24,"重置已忽略的相似组（"+ignored+"）").setEnabled(ignored>0&&!running)
                    .setOnMenuItemClickListener(item->{review.resetIgnored(ignored);return true;});
            items.add(1, 12, 3, "切换文件短路径可见").setOnMenuItemClickListener(item -> {
                display.edit().putBoolean(PATHS, !display.getBoolean(PATHS, false)).apply();
                presentation();
                return true;
            });
            items.add(2, 3, 20, running ? (stopping ? "正在停止…" : "停止查找")
                    : needsRefresh||saved != null && saved.compared() > 0 ? "刷新分组" : "开始查找")
                    .setEnabled(running ? !stopping : canRefresh() && saved != null && saved.coverage().ready() > 0)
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
        if(!scopeLoaded)return;
        importScope=scope.json();
        ImageSearchActivity.prepareModelTask(this, importScope, model -> startActivityForResult(AssistActivity.importIntent(),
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
            if(importScope==null){Ui.toast(this,"请重新选择索引范围");return;}
            ImageSearchService.resume(this, importScope,
                    request == IMPORT_DINO ? ImageSearchModel.Kind.DINO : ImageSearchModel.Kind.SSCD, data.getData());
        }
    }

    private void refresh() {
        if (running) {
            stopping = true;
            renderStatus();
            return;
        }
        if(!canRefresh()){
            Ui.toast(this,adapter.isSelectionMode()?"请先退出多选":"请等待整理完成");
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
        context.sendBroadcast(new Intent(context.getPackageName() + CHANGED)
                .putExtra("running",running).setPackage(context.getPackageName()));
    }

    private void openImage(Models.MediaItem media) {
        if(!scopeLoaded||needsRefresh)return;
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
        if(panel!=null)panel.save(out);
        out.putString("importScope",importScope);
        if(scopeLoaded){
            out.putString("displayScope",scope.json());
            out.putLong("scopeVisibility",visibility);
            out.putBoolean("needsRefresh",needsRefresh);
        }
        if(pager!=null)pager.saveSimilarAnchor(out);
        out.putBoolean("similarReviewMode",similarReviewMode);
        out.putInt("reviewState",reviewState);
        out.putInt("groupFilters",groupFilters);
        out.putString("filename", filename);
        out.putBoolean("filterExpanded", browseUi != null && browseUi.expanded());
        super.onSaveInstanceState(out);
    }
}
