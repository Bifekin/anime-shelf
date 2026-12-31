package com.animeshelf.app.imagesearch;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import com.animeshelf.app.AssistActivity;
import com.animeshelf.app.AutoTagStore;
import com.animeshelf.app.FileJobs;
import com.animeshelf.app.BaseGalleryActivity;
import com.animeshelf.app.GalleryActivity;
import com.animeshelf.app.ImageSearchIndex;
import com.animeshelf.app.ImageSearchScopePicker;
import com.animeshelf.app.ImageScope;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.MediaAdapter;
import com.animeshelf.app.ModelTasks;
import com.animeshelf.app.ModelTasksActivity;
import com.animeshelf.app.Models;
import com.animeshelf.app.OnlineImageSearch;
import com.animeshelf.app.OnlineSearchPanel;
import com.animeshelf.app.R;
import com.animeshelf.app.SelectionUi;
import com.animeshelf.app.SearchWrap;
import com.animeshelf.app.SettingsUi;
import com.animeshelf.app.SidecarManager;
import com.animeshelf.app.StoragePaths;
import com.animeshelf.app.TagUi;
import com.animeshelf.app.ToolbarIcons;
import com.animeshelf.app.Ui;
import com.animeshelf.app.ViewerActivity;
import com.animeshelf.app.VisualAlignment;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

public final class ImageSearchActivity extends BaseGalleryActivity implements com.animeshelf.app.TaskFeedback.Detail {
    private String displayedIndexToken;

    @Override public boolean showingTask(String token,boolean needsReview) {
        return !needsReview && active && scopeReady && !onlineOnly && !pickingOnline
                && token.equals(displayedIndexToken) && (indexProgress.isShown() || indexStatus.isShown());
    }

    private static final int PICK=311, IMPORT_DINO=312, IMPORT_SSCD=313, PICK_ONLINE=314;
    private Button onlineButton,localButton;
    private LinearLayout previewErrorActions;
    // A network pick owns the query card but never requests a local search, even after rotation.
    private boolean onlineOnly,pickingOnline,resumed;
    private int foregroundCycle;
    private AlertDialog cropDialog;
    private LinearLayout primaryActions;
    private Uri sharedFrom;
    private long queryEpoch;
    private final ExecutorService searchWorker=Executors.newSingleThreadExecutor();
    private final ExecutorService metaWorker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Runnable refreshCoverage=this::updateCoverage;
    private boolean coverageRunning,coveragePending;
    private final ExecutorService comparisonWorker=Executors.newSingleThreadExecutor();
    private ImageSearchEngine engine;
    private long sourceId;
    private long explicitHiddenQuery;
    private long visibility=HiddenPrefs.visibilityRevision();
    private Uri source;
    private Models.MediaItem sourceMedia;
    private LibraryQuery scope=new LibraryQuery();
    private String scopeName;
    private String scopeRequest,scopeProblem;
    private boolean scopeReady,savingScope;
    private AlertDialog scopeDialog;
    private int scopeGeneration;
    private Uri pendingShare;
    private boolean importingModel;
    private RectF crop;
    private Bitmap preview;
    private ImageSearchGrid grid;
    private ImageSearchPreview queryPreview;
    private ImageButton moreButton;
    private Button scopeButton,resetCrop,similarButton,copiesButton,deepButton;
    private boolean deepRunning,quickReady;
    private String quickStatus;
    private ImageSearchEngine.SimilarityLevel similarity;
    private TextView indexStatus,indexProgress;
    private boolean canScan;
    private long comparisonId,restoreComparisonId;
    private TextView resultsStatus;
    private LinearLayout queryActions,tabs,resultSelection;
    private TextView resultSelectionCount;
    private List<ImageSearchEngine.Hit> allMatches=java.util.Collections.emptyList();
    private List<ImageSearchEngine.Hit> results=new ArrayList<>(), visible=new ArrayList<>();
    private boolean onlyCopies,active,wasIndexing,needsModels;
    private int lastReady=-1,lastTotal=-1;
    private long[] restoreAnchor;
    private Future<?> searchWork;
    private AlertDialog comparisonDialog;
    private android.app.Dialog sharedPreviewDialog;
    private String searchStatus;
    private int generation;
    private volatile int previewGeneration;
    private final BroadcastReceiver changes=new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) {
            if(ModelTasks.ASSIST.equals(intent.getStringExtra(ModelTasks.EXTRA_SOURCE)))return;
            if (!main.hasCallbacks(refreshCoverage)) main.postDelayed(refreshCoverage,180);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        Ui.prepare(this);
        super.onCreate(saved);
        engine=new ImageSearchEngine(this);
        String savedLevel=getSharedPreferences("imageSearch",0).getString("similarity","MEDIUM");
        similarity=ImageSearchEngine.SimilarityLevel.MEDIUM;
        for (ImageSearchEngine.SimilarityLevel level:ImageSearchEngine.SimilarityLevel.values())
            if (level.name().equals(savedLevel)) similarity=level;
        Intent intent=getIntent();
        boolean shared=Intent.ACTION_SEND.equals(intent.getAction());
        if (!shared && isShareAlias(intent)) { finish(); return; }
        sourceId=saved==null?(shared?0:intent.getLongExtra("imageSearchSource",0)):saved.getLong("sourceId");
        // A single query explicitly opened from the hidden gallery never widens the candidate set.
        explicitHiddenQuery=saved==null?(HiddenPrefs.showHiddenInApp()?0:sourceId):saved.getLong("hiddenQuery");
        source=saved==null?null:saved.getParcelable("source");
        // An explicit launch or a restored session always wins over the last manual choice.
        scopeRequest=saved!=null?saved.getString("scope"):shared?null:intent.getStringExtra("imageSearchScope");
        if(scopeRequest!=null){
            try { scope=ImageSearchIndex.searchScope(LibraryQuery.parse(scopeRequest)); }
            catch(IllegalArgumentException ignored) { /* The worker rejects the original invalid request. */ }
        }
        pendingShare=saved==null?null:saved.getParcelable("pendingShare");
        sharedFrom=saved==null?null:saved.getParcelable("onlineOrigin");
        onlineOnly=saved!=null && saved.getBoolean("onlineOnly");
        pickingOnline=saved!=null && saved.getBoolean("pickingOnline");
        crop=saved==null?null:saved.getParcelable("crop");
        if (saved!=null) {
            scopeName=saved.getString("scopeName");
            onlyCopies=saved.getBoolean("copies");
            restoreComparisonId=saved.getLong("comparisonId");
            restoreAnchor=saved.getLongArray("scroll");
            importingModel=saved.getBoolean("importingModel")||saved.containsKey("import");
        }
        LinearLayout root=TagUi.column(this);
        root.setFitsSystemWindows(true);
        LinearLayout bar=SettingsUi.toolbar(this,"以图搜图");
        indexStatus=new TextView(this);
        indexStatus.setText(R.string.image_search_index);
        indexStatus.setTextColor(Color.WHITE);
        indexStatus.setTextSize(12);
        indexStatus.setPadding(dp(4),0,dp(4),0);
        indexStatus.setSingleLine(true);
        indexStatus.setMaxWidth(dp(124));
        indexStatus.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(indexStatus,new LinearLayout.LayoutParams(-2,-2));
        moreButton=ToolbarIcons.button(this,"more",getString(R.string.viewer_more_options),this::showMenu);
        moreButton.setImageDrawable(new ToolbarIcons.Icon("more",Color.WHITE));
        bar.addView(moreButton,new LinearLayout.LayoutParams(dp(48),-1));
        root.addView(bar);
        indexProgress=SettingsUi.note(this,"");
        Ui.themeText(indexProgress,Color.TRANSPARENT);
        indexProgress.setPadding(dp(16),dp(6),dp(16),dp(6));
        indexProgress.setMaxLines(4);
        indexProgress.setEllipsize(TextUtils.TruncateAt.END);
        indexProgress.setVisibility(View.GONE);
        root.addView(indexProgress);

        LinearLayout queryRow=new LinearLayout(this);
        queryRow.setGravity(Gravity.CENTER_VERTICAL);
        queryRow.setPadding(dp(10),dp(8),dp(10),dp(8));
        Ui.bg(queryRow,getColor(R.color.surface),12);
        Ui.themePanel(queryRow,getColor(R.color.surface));
        queryPreview=new ImageSearchPreview(this);
        queryPreview.setContentDescription(getString(R.string.image_search_open_original));
        queryPreview.setOnClickListener(v->openQueryPreview());
        queryPreview.setFocusable(true);
        LinearLayout.LayoutParams thumb=new LinearLayout.LayoutParams(dp(82),dp(82));
        thumb.setMarginEnd(dp(10));
        queryRow.addView(queryPreview,thumb);
        LinearLayout actions=TagUi.column(this);
        queryRow.addView(actions,new LinearLayout.LayoutParams(0,-2,1));
        primaryActions=new SearchWrap(this);
        addButton(primaryActions,"选图",this::pick);
        localButton=addButton(primaryActions,"本地查找",this::startLocal);
        scopeButton=addButton(primaryActions,"",this::chooseScope);
        scopeButton.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        updateScopeButton();
        actions.addView(primaryActions,new LinearLayout.LayoutParams(-1,-2));
        queryActions=new SearchWrap(this);
        addButton(queryActions,"框选区域",this::editCrop);
        deepButton=addButton(queryActions,"深入查找",this::toggleDeepSearch);
        deepButton.setTooltipText("在当前范围复查全部已索引向量，继续核对同大小文件");
        resetCrop=addButton(queryActions,"恢复整图",()->{crop=null;showPreview();if (!onlineOnly) search(false);});
        onlineButton=addButton(queryActions,OnlineImageSearch.LABEL,()->online(crop));
        onlineButton.setTooltipText("长按设置默认搜图服务");
        onlineButton.setOnLongClickListener(v->{OnlineSearchPanel.settings(this,null);return true;});
        LinearLayout.LayoutParams regionActions=new LinearLayout.LayoutParams(-1,-2);
        regionActions.topMargin=dp(6);
        actions.addView(queryActions,regionActions);
        LinearLayout.LayoutParams queryCard=new LinearLayout.LayoutParams(-1,-2);
        queryCard.setMargins(dp(12),dp(12),dp(12),dp(10));
        root.addView(queryRow,queryCard);

        tabs=new SearchWrap(this);
        Ui.themeOverlay(tabs,getColor(R.color.surface));
        tabs.setPadding(dp(12),dp(6),dp(12),dp(6));
        similarButton=addTabButton(tabs,"相似图片",()->switchTab(false),()->openResultsInGallery(false));
        copiesButton=addTabButton(tabs,"同图版本",()->switchTab(true),()->openResultsInGallery(true));
        root.addView(tabs);
        resultsStatus=SettingsUi.note(this,"");
        Ui.themeText(resultsStatus,Color.TRANSPARENT);
        resultsStatus.setGravity(Gravity.CENTER);
        resultsStatus.setTextSize(14);
        resultsStatus.setPadding(dp(16),dp(10),dp(16),dp(10));
        resultsStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(resultsStatus);
        grid=new ImageSearchGrid(this);
        grid.setOnItemClickListener((parent,tile,position,id)->{
            if(grid.images.isSelectionMode()){grid.images.toggle(id);updateResultSelection();}
            else compare(position);
        });
        grid.setOnItemLongClickListener((parent,tile,position,id)->{
            if (!active||position<0||position>=visible.size()||visible.get(position).media().id!=id) return false;
            if(grid.images.isSelectionMode()){grid.images.toggle(id);updateResultSelection();}
            else openViewer(resultIds(),position);
            return true;
        });
        FrameLayout resultsFrame=new FrameLayout(this);
        resultsFrame.addView(grid,new FrameLayout.LayoutParams(-1,-1));
        resultSelection=SelectionUi.bar(this,grid.images::getSelectedList,()->scope,()->search(true));
        resultSelection.setId(R.id.selectionBar);
        FrameLayout.LayoutParams selectionLayout=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        selectionLayout.bottomMargin=dp(12);
        resultsFrame.addView(resultSelection,selectionLayout);
        resultSelectionCount=new TextView(this);
        resultSelectionCount.setTextColor(Color.WHITE);
        resultSelectionCount.setTextSize(14);
        resultSelectionCount.setGravity(Gravity.CENTER);
        resultSelectionCount.setMinWidth(dp(64));
        resultSelectionCount.setSingleLine(true);
        resultSelectionCount.setAutoSizeTextTypeUniformWithConfiguration(12,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        resultSelectionCount.setOnClickListener(v->endResultSelection());
        bar.addView(resultSelectionCount,bar.indexOfChild(moreButton),new LinearLayout.LayoutParams(-2,-1));
        root.addView(resultsFrame,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        SettingsUi.chrome(this,root);
        readScope(false);
        showPreview();
        render(null);
        if (pendingShare!=null) importShare(pendingShare);
        else if (source==null && sourceId==0 && shared && saved==null) receiveShare(intent);
        else loadPreview();
    }

    private int dp(int value) { return Ui.dp(this,value); }

    private Button button(String label,Runnable action) {
        Button button=Ui.button(this,label);
        com.animeshelf.app.ActionStyle.choice(button,false);
        button.setSingleLine(true);
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setOnClickListener(view->action.run());
        return button;
    }

    private Button addButton(LinearLayout row,String label,Runnable action) {
        Button button=button(label,action);
        if (row==queryActions) button.setPadding(dp(6),0,dp(6),0);
        row.addView(button,new LinearLayout.LayoutParams(-2,-2));
        return button;
    }

    private Button addTabButton(LinearLayout row,String label,Runnable action,Runnable longPressAction) {
        Button button=button(label,action);
        button.setSingleLine(false);
        row.addView(button,new LinearLayout.LayoutParams(-2,-2));
        button.setTooltipText(getString(R.string.image_search_tab_long_press_hint));
        button.setOnLongClickListener(view->{
            longPressAction.run();
            return true;
        });
        return button;
    }

    public PopupMenu showMenu() {
        PopupMenu menu=new PopupMenu(this,moreButton);
        var items=menu.getMenu();
        items.setGroupDividerEnabled(true);
        items.add(1,3,0,R.string.image_search_complete_index)
                .setEnabled(canScan||ImageSearchService.running())
                .setOnMenuItemClickListener(item->{ scan(); return true; });
        items.add(1,2,1,R.string.image_search_similarity).setOnMenuItemClickListener(item->{
            chooseSimilarity();
            return true;
        });
        items.add(2,6,8,grid.images.isSelectionMode()?"退出选择":"选择结果").setEnabled(!visible.isEmpty())
                .setOnMenuItemClickListener(item->{
                    if(grid.images.isSelectionMode())endResultSelection();
                    else{grid.images.setSelectionMode(true);updateResultSelection();}
                    return true;
                });
        items.add(2,4,9,R.string.image_search_open_results_gallery).setEnabled(!visible.isEmpty())
                .setOnMenuItemClickListener(item->{ openResultsInGallery(onlyCopies); return true; });
        var display=getSharedPreferences("display",0);
        items.add(2,1,10,getString(R.string.image_search_show_filenames))
                .setOnMenuItemClickListener(item->{
                    boolean next=!com.animeshelf.app.MediaPresentation.read(this).filenames();
                    display.edit().putBoolean("showFilenames",next).apply();
                    grid.refreshPresentation();
                    return true;
                });
        menu.show();
        return menu;
    }

    private void openResultsInGallery(boolean copiesOnly) {
        if (copiesOnly && crop!=null) return;
        if (!active||isFinishing()||isDestroyed()||!scopeReady||visibility!=HiddenPrefs.visibilityRevision()) return;
        int request=generation;
        List<Long> ids=new ArrayList<>();
        for (ImageSearchEngine.Hit hit:results) {
            if (copiesOnly&&!hit.same()) continue;
            ids.add(hit.media().id);
        }
        if (ids.isEmpty()) {
            Ui.toast(this,getString(R.string.image_search_open_gallery_empty));
            return;
        }
        long original=sourceId;
        if (original>0&&!ids.contains(original)) ids.add(0,original);
        String title=getString(copiesOnly
                ?R.string.image_search_copies_gallery_title
                :R.string.image_search_similar_gallery_title);
        comparisonWorker.execute(()->{
            try {
                LibraryQuery snapshot=LibraryQuery.forMediaIds(engine.index.library,ids);
                runOnUiThread(()->{
                    if (!active||isFinishing()||isDestroyed()||request!=generation||visibility!=HiddenPrefs.visibilityRevision()) return;
                    startActivity(new Intent(this,GalleryActivity.class)
                            .putExtra("query",snapshot.json())
                            .putExtra(GalleryActivity.EXTRA_ORIGINAL_ID,original)
                            .putExtra("title",title));
                });
            } catch (RuntimeException error) {
                runOnUiThread(()->{
                    if (!isDestroyed()) Ui.toast(this,SidecarManager.message(error));
                });
            }
        });
    }

    @Override protected boolean themeArtRestricted() {
        // An explicit source can be from Hidden even when global visibility is off.
        // Keep the canvas plain until the normal query loader has resolved that ID.
        return super.themeArtRestricted() || explicitHiddenQuery>0 || (sourceMedia!=null && sourceMedia.hidden);
    }

    @Override protected void onStart() {
        super.onStart();
        if (engine==null) return;
        active=true;
        IntentFilter filter=new IntentFilter(getPackageName()+ModelTasks.CHANGED);
        String permission=getPackageName()+".permission.LIBRARY_EVENTS";
        if (Build.VERSION.SDK_INT>=33) registerReceiver(changes,filter,permission,null,Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(changes,filter,permission,null);
        if (!onlineOnly && !pickingOnline) {
            if(scopeProblem!=null)readScope(false);
            else updateCoverage();
        }
        if(!resetVisibility())validateResults();
        restoreComparison();
        grid.refreshPresentation();
    }

    @Override protected void onPause() {
        resumed=false;
        foregroundCycle++;
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed=true;
    }

    @Override protected void onStop() {
        if(deepRunning) cancelDeepSearch();
        if (active) unregisterReceiver(changes);
        active=false;
        coveragePending=false;
        scopeGeneration++;
        if (scopeDialog!=null) {
            scopeDialog.dismiss();
            scopeDialog=null;
        }
        main.removeCallbacks(refreshCoverage);
        super.onStop();
    }

    @Override protected void onDestroy() {
        closeCrop();
        generation++;
        previewGeneration++;
        if (comparisonDialog!=null) comparisonDialog.dismiss();
        if (sharedPreviewDialog!=null) sharedPreviewDialog.dismiss();
        comparisonWorker.shutdownNow();
        main.removeCallbacksAndMessages(null);
        searchWorker.shutdownNow();
        if(savingScope)metaWorker.shutdown();
        else metaWorker.shutdownNow();
        super.onDestroy();
    }

    @Override public void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (engine==null) return;
        out.putLong("sourceId",sourceId);
        out.putLong("hiddenQuery",explicitHiddenQuery);
        out.putParcelable("source",source);
        out.putParcelable("pendingShare",pendingShare);
        out.putParcelable("onlineOrigin",sharedFrom);
        out.putBoolean("onlineOnly",onlineOnly);
        out.putBoolean("pickingOnline",pickingOnline);
        out.putString("scope",scopeRequest);
        out.putString("scopeName",scopeName);
        out.putParcelable("crop",crop);
        out.putBoolean("copies",onlyCopies);
        out.putLong("comparisonId",comparisonDialog!=null&&comparisonDialog.isShowing()?comparisonId:restoreComparisonId);
        out.putLongArray("scroll",grid.scrollAnchor());
        out.putBoolean("importingModel",importingModel);
    }

    @Override protected void onFilesChanged() {
        closeCrop();
        closeOnline();
        if(scopeProblem!=null)readScope(false);
        else updateCoverage();
        if (resetVisibility()||pendingShare!=null) return;
        if (sourceId>0) loadPreview(); else search(true);
    }

    private boolean resetVisibility(){
        long current=HiddenPrefs.visibilityRevision();
        if(visibility==current)return false;
        visibility=current;
        closeCrop();
        closeOnline();
        explicitHiddenQuery=0;
        ++generation;
        interruptSearch();
        if(comparisonDialog!=null)comparisonDialog.dismiss();
        restoreComparisonId=0;
        if(grid.images.isSelectionMode())endResultSelection();
        allMatches=results=List.of();
        render(null);
        if(pendingShare!=null)return true;
        if(sourceId>0){
            preview=null;
            sourceMedia=null;
            source=null;
            showPreview();
            loadPreview();
        }else search(false);
        return true;
    }

    private static boolean isShareAlias(Intent intent) {
        return intent.getComponent()!=null && intent.getComponent().getClassName().endsWith(".ImageSearchShareAlias");
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (engine!=null && Intent.ACTION_SEND.equals(intent.getAction())) receiveShare(intent);
    }

    private void receiveShare(Intent intent) {
        Uri shared=ImageSearchSharedQuery.incoming(intent);
        if (shared==null) {
            Ui.toast(this,getString(R.string.image_search_share_failed));
            return;
        }
        importShare(shared);
    }

    private void importShare(Uri shared) {
        closeOnline();
        closeCrop();
        pendingShare=shared;
        int request=++previewGeneration;
        interruptSearch();
        generation++;
        metaWorker.execute(()->{
            if (request!=previewGeneration) return;
            Uri saved=null;
            try {
                long epoch=FileJobs.epoch(this);
                saved=ImageSearchSharedQuery.persist(this,shared);
                Bitmap decoded=ImageSearchPixels.decode(this,saved,com.animeshelf.app.VisualFingerprint.EDGE,null);
                Uri local=saved;
                runOnUiThread(()->{
                    if (request!=previewGeneration || isDestroyed()) {
                        decoded.recycle();
                        new File(local.getPath()).delete();
                        return;
                    }
                    if (comparisonDialog!=null) comparisonDialog.dismiss();
                    if (sharedPreviewDialog!=null) sharedPreviewDialog.dismiss();
                    pendingShare=null;
                    sourceId=0;
                    explicitHiddenQuery=0;
                    source=local;
                    sharedFrom=shared;
                    boolean resumeCoverage=onlineOnly;
                    onlineOnly=false;
                    if (resumeCoverage) updateCoverage();
                    queryEpoch=epoch;
                    sourceMedia=null;
                    crop=null;
                    preview=decoded;
                    restoreAnchor=null;
                    restoreComparisonId=0;
                    recheckThemeArt();
                    showPreview();
                    search(false);
                });
            } catch (Exception error) {
                if (saved!=null) new File(saved.getPath()).delete();
                runOnUiThread(()->{
                    if (request!=previewGeneration || isDestroyed()) return;
                    pendingShare=null;
                    Ui.toast(this,getString(R.string.image_search_share_failed));
                    search(true);
                });
            }
        });
    }

    private void readScope(boolean save) {
        String request=scopeRequest;
        scopeReady=false;
        savingScope=save;
        scopeProblem=null;
        updateScopeButton();
        metaWorker.execute(()->{
            try {
                var library=engine.index.library;
                LibraryQuery resolved=request==null?ImageScope.loadSearch(library):ImageScope.task(library,request);
                if(!resolved.stackScope.isEmpty()&&(save||!getIntent().getBooleanExtra("fromIndexTask",false)))
                    throw new IllegalArgumentException("请重新选择以图搜图范围");
                if(save)ImageScope.saveSearch(library,resolved);
                runOnUiThread(()->{
                    if(isDestroyed())return;
                    savingScope=false;
                    scope=resolved;
                    scopeRequest=resolved.json();
                    scopeReady=true;
                    updateScopeButton();
                    updateCoverage();
                    if(preview!=null && !onlineOnly)search(false);
                });
            } catch(RuntimeException error) {
                runOnUiThread(()->{
                    if(!isDestroyed())scopeUnavailable(error);
                });
            }
        });
    }

    private void scopeUnavailable(RuntimeException error) {
        ++generation;
        interruptSearch();
        scopeReady=savingScope=canScan=wasIndexing=false;
        displayedIndexToken=null;
        scopeProblem=SidecarManager.message(error);
        lastReady=lastTotal=-1;
        searchStatus=null;
        allMatches=results=List.of();
        if(grid.images.isSelectionMode())endResultSelection();
        indexStatus.setText(R.string.image_search_index);
        updateScopeButton();
        render(null);
    }

    private void updateScopeButton() {
        scopeButton.setEnabled(scopeReady||scopeProblem!=null);
        if(!scopeReady){
            String message=scopeProblem==null?"读取范围…":"重选范围 ▾";
            scopeButton.setText(message);
            scopeButton.setContentDescription(message);
            com.animeshelf.app.ActionStyle.choice(scopeButton,scopeProblem!=null);
            indexProgress.setText(scopeProblem);
            indexProgress.setVisibility(scopeProblem==null || onlineOnly?View.GONE:View.VISIBLE);
            return;
        }
        boolean global="filter".equals(scope.mode)&&scope.stackScope.isEmpty();
        String label=scopeName;
        if (label==null && ("folder".equals(scope.mode)||!scope.stackScope.isEmpty()))
            label=ImageSearchIndex.scopeLabel(engine.index.library,scope);
        if (label==null) label=getString(global?R.string.image_search_scope_full_library:R.string.image_search_scope_title);
        String display=scope.stackScope.isEmpty()?label:com.animeshelf.app.StackScopePanel.label(scope);
        scopeButton.setText(global?getString(R.string.image_search_scope_all):display+" ▾");
        String title=getString(R.string.image_search_scope_title);
        scopeButton.setContentDescription(title.equals(label)?title:title+" · "+label);
        com.animeshelf.app.ActionStyle.choice(scopeButton,!global);
        showScopeStatus("");
    }

    private void showScopeStatus(String progress) {
        String path="filter".equals(scope.mode)&&scope.stackScope.isEmpty()?"":scopeButton.getContentDescription().toString();
        String status=progress.isEmpty()?path:path.isEmpty()?progress:path+"\n"+progress;
        indexProgress.setText(status);
        indexProgress.setVisibility(status.isEmpty() || onlineOnly?View.GONE:View.VISIBLE);
    }

    private static LibraryQuery folderScope(String key,boolean descendants) {
        LibraryQuery next=new LibraryQuery();
        next.mode="folder";
        next.folder=key;
        next.descendants=descendants;
        return next;
    }

    private void trackScopeDialog(AlertDialog dialog) {
        scopeDialog=dialog;
        if (dialog!=null) dialog.setOnDismissListener(closed->{
            if (scopeDialog==closed) scopeDialog=null;
        });
    }

    private void chooseScope() {
        scopeGeneration++;
        List<String> labels=new ArrayList<>();
        List<Runnable> actions=new ArrayList<>();
        labels.add(getString(R.string.image_search_scope_full_library));
        actions.add(()->changeScope(new LibraryQuery(),null));
        Models.MediaItem item=sourceMedia;
        if (item!=null && item.volume!=null) {
            labels.add(getString(R.string.image_search_scope_source_folder));
            actions.add(()->changeScope(folderScope(item.volume+"|"+
                    (TextUtils.isEmpty(item.relativePath)?"":com.animeshelf.app.FolderUtils.normalize(item.relativePath)),false),null));
        }
        labels.add(getString(R.string.image_search_scope_pick_folder));
        actions.add(()->chooseScopeItem(true));
        labels.add(getString(R.string.image_search_scope_pick_album));
        actions.add(()->chooseScopeItem(false));
        trackScopeDialog(new com.animeshelf.app.GalleryDialogBuilder(this).setTitle(scopeButton.getContentDescription())
                .setItems(labels.toArray(new String[0]),(dialog,position)->actions.get(position).run())
                .setNegativeButton(android.R.string.cancel,null).show());
    }

    private void chooseScopeItem(boolean folders) {
        LibraryQuery requested=scope;
        int token=++scopeGeneration;
        metaWorker.execute(()->{
            try {
                ImageSearchScopePicker picker=new ImageSearchScopePicker(engine.index.library,folders);
                runOnUiThread(()->{
                    if (!active || isFinishing() || isDestroyed() || token!=scopeGeneration || requested!=scope) return;
                    trackScopeDialog(picker.show(this,requested,(choice,label)->{
                        if (active && !isFinishing() && !isDestroyed() && token==scopeGeneration && requested==scope)
                            changeScope(choice,label);
                    }));
                });
            } catch (RuntimeException error) {
                runOnUiThread(()->{
                    if (active && !isDestroyed() && token==scopeGeneration && requested==scope)
                        Ui.toast(this,SidecarManager.message(error));
                });
            }
        });
    }

    private void changeScope(LibraryQuery next,String label) {
        // An explicit choice of the current temporary scope is also a preference change.
        if (grid.images.isSelectionMode()) endResultSelection();
        ++generation;
        interruptSearch();
        scope=next;
        scopeRequest=next.json();
        scopeName=label;
        lastReady=lastTotal=-1;
        canScan=wasIndexing=false;
        displayedIndexToken=null;

        indexStatus.setVisibility(View.VISIBLE);
        indexStatus.setText(R.string.image_search_index);
        restoreAnchor=null;
        restoreComparisonId=0;
        allMatches=results=List.of();
        searchStatus=null;
        render(null);
        readScope(true);
    }

    private void startLocal() {
        if (preview==null || !active || pendingShare!=null || resetVisibility()) return;
        boolean resumeCoverage=onlineOnly;
        onlineOnly=false;
        showPreview();
        if (!scopeReady) {
            if (scopeProblem!=null) chooseScope();
            return;
        }
        if (resumeCoverage) updateCoverage();
        search(false);
    }

    private void online(RectF selected) {
        if (pendingShare!=null) { Ui.toast(this,"正在读取分享图片"); return; }
        if (preview==null || source==null) {
            pickingOnline=true;
            startActivityForResult(new Intent(this,ImageSearchPickerActivity.class),PICK_ONLINE);
            return;
        }
        int request=previewGeneration;
        Bitmap picture=preview;
        RectF region=crop;
        OnlineImageSearch.start(this,sourceMedia,queryEpoch,source,sharedFrom,selected,
                ()->active && resumed && pendingShare==null && request==previewGeneration && preview==picture
                        && crop==region && visibility==HiddenPrefs.visibilityRevision());
    }

    private void pick() {
        startActivityForResult(new Intent(this,ImageSearchPickerActivity.class),PICK);
    }

    @Override public void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (request==PICK_ONLINE) pickingOnline=false;
        if (request==IMPORT_DINO || request==IMPORT_SSCD) {
            boolean pending=importingModel;
            importingModel=false;
            if (result==RESULT_OK && pending && data!=null && data.getData()!=null)
                ImageSearchService.resume(this,scopeRequest,
                        request==IMPORT_DINO?ImageSearchModel.Kind.DINO:ImageSearchModel.Kind.SSCD,data.getData());
        } else if ((request==PICK || request==PICK_ONLINE) && result==RESULT_OK && data!=null) {
            long picked=data.getLongExtra(ImageSearchPickerActivity.IMAGE_ID,0);
            if (picked<=0) return;
            pendingShare=null;
            sourceId=picked;
            boolean resumeCoverage=onlineOnly && request==PICK;
            onlineOnly=request==PICK_ONLINE;
            if (resumeCoverage) updateCoverage();
            sharedFrom=null;
            explicitHiddenQuery=0;
            source=null;
            sourceMedia=null;
            crop=null;
            preview=null;
            results=new ArrayList<>();
            searchStatus=null;
            recheckThemeArt();
            showPreview();
            render(null);
            loadPreview(request==PICK_ONLINE);
        }
    }

    private void loadPreview() { loadPreview(false); }

    private void loadPreview(boolean offerOnline) {
        int cycle=foregroundCycle;
        long id=sourceId;
        boolean explicitlyHidden=explicitHiddenQuery==id;
        Uri external=source;
        if (id==0 && external==null) return;
        interruptSearch();
        ++generation;
        allMatches=java.util.Collections.emptyList();
        int request=++previewGeneration;
        metaWorker.execute(()->{
            if (request!=previewGeneration || Thread.currentThread().isInterrupted()) return;
            try {
                long epoch=FileJobs.epoch(this);
                Models.MediaItem item=id>0?engine.index.media(id):null;
                if(item!=null && item.hidden && !explicitlyHidden && !HiddenPrefs.showHiddenInApp())
                    throw new IllegalStateException("查询图已隐藏，请重新选择");
                if (id>0 && item==null) throw new IllegalStateException("查询图已移出普通图库");
                Uri uri=item==null?external:Uri.parse(item.uri);
                Bitmap image=ImageSearchPixels.decode(this,uri,com.animeshelf.app.VisualFingerprint.EDGE,null);
                runOnUiThread(()->{
                    if (request!=previewGeneration || isDestroyed() || visibility!=HiddenPrefs.visibilityRevision()) { image.recycle(); return; }
                    preview=image;
                    source=uri;
                    queryEpoch=epoch;
                    boolean wasRestricted=themeArtRestricted();
                    sourceMedia=item;
                    if(item==null||!item.hidden)explicitHiddenQuery=0;
                    if(wasRestricted!=themeArtRestricted())recheckThemeArt();
                    showPreview();
                    if (onlineOnly) {
                        searchStatus=null;
                        render(null);
                        if (offerOnline && active && resumed && cycle==foregroundCycle) online(null);
                    } else search(true);
                });
            } catch (Exception | OutOfMemoryError error) {
                runOnUiThread(()->{
                    if (request!=previewGeneration || isDestroyed()) return;
                    preview=null;
                    sourceMedia=null;
                    showPreview();
                    results=java.util.Collections.emptyList();
                    searchStatus=!onlineOnly && error instanceof Exception exception?SidecarManager.message(exception)
                            :"无法读取查询图，请检查图片和读取权限。";
                    render(null);
                });
            }
        });
    }

    private void showPreview() {
        queryPreview.show(preview,crop,false);
        boolean hasImage=preview!=null;
        queryPreview.setVisibility(hasImage?View.VISIBLE:View.GONE);
        queryActions.setVisibility(hasImage?View.VISIBLE:View.GONE);
        LinearLayout host=hasImage?queryActions:primaryActions;
        if (onlineButton.getParent()!=host) {
            ((LinearLayout)onlineButton.getParent()).removeView(onlineButton);
            host.addView(onlineButton,new LinearLayout.LayoutParams(-2,-2));
        }

        if (crop!=null) onlyCopies=false;
        if (onlineOnly) indexProgress.setVisibility(View.GONE);
        else if (scopeButton.getVisibility()==View.GONE) updateScopeButton();
        scopeButton.setVisibility(onlineOnly?View.GONE:View.VISIBLE);
        localButton.setVisibility(onlineOnly && hasImage?View.VISIBLE:View.GONE);
        deepButton.setVisibility(!onlineOnly && crop==null?View.VISIBLE:View.GONE);
        resetCrop.setVisibility(crop==null?View.GONE:View.VISIBLE);
        queryPreview.setContentDescription(getString(sourceId>0?R.string.image_search_open_original
                :R.string.image_search_share_preview_title));
    }

    private void closeCrop() {
        if (cropDialog!=null) cropDialog.dismiss();
        cropDialog=null;
    }

    private void editCrop() {
        if (preview==null || pendingShare!=null) return;
        Bitmap original=preview;
        ImageSearchPreview selector=new ImageSearchPreview(this);
        selector.setContentDescription(getString(R.string.image_crop_hint));
        selector.show(original,crop,true);
        LinearLayout heading=new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.setPadding(dp(16),dp(10),dp(12),dp(8));
        heading.addView(Ui.title(this,"框选区域",18),new LinearLayout.LayoutParams(0,-2,1));
        heading.addView(button(getString(R.string.image_crop_redraw),()->selector.show(original,null,true)));
        LinearLayout content=TagUi.column(this);
        LinearLayout.LayoutParams imageParams=new LinearLayout.LayoutParams(-2,-2);
        imageParams.gravity=Gravity.CENTER_HORIZONTAL;
        content.addView(selector,imageParams);
        AlertDialog dialog=new com.animeshelf.app.GalleryDialogBuilder(this).setCustomTitle(heading).setView(content)
                .setNeutralButton(OnlineImageSearch.LABEL,null)
                .setNegativeButton("取消",null).setPositiveButton("本地查找",null).create();
        cropDialog=dialog;
        dialog.setOnDismissListener(ignored->{if(cropDialog==dialog)cropDialog=null;});
        dialog.setOnShowListener(ignored->{
            Button web=dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            View.OnClickListener apply=view->{
                if (original!=preview || pendingShare!=null || resetVisibility()) { dialog.dismiss(); return; }
                RectF selected=selector.region();
                if (selected==null || selected.width()*original.getWidth()<20 || selected.height()*original.getHeight()<20
                        || Math.max(selected.width(),selected.height())<.055f) {
                    Ui.toast(this,"选框太小，请扩大范围");
                    return;
                }
                if (view==web) {
                    // An online crop from local results is temporary. Keep the editor and
                    // previous query intact so Back returns to the same region and results.
                    if (onlineOnly) {
                        crop=selected;
                        showPreview();
                        dialog.dismiss();
                    }
                    online(selected);
                } else {
                    crop=selected;
                    dialog.dismiss();
                    startLocal();
                }
            };
            web.setOnClickListener(apply);
            if (sourceMedia!=null && !OnlineImageSearch.eligible(sourceMedia)) web.setVisibility(View.GONE);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(apply);
        });
        dialog.show();
        if (dialog.getWindow()!=null) {
            int available=dp(getResources().getConfiguration().screenWidthDp)-dp(16);
            int fittedWidth=Math.round(selector.cropHeightLimit()*(preview.getWidth()/(float)preview.getHeight()));
            int width=Math.max(dp(346),Math.min(dp(640),fittedWidth+dp(32)));
            dialog.getWindow().setLayout(Math.min(available,width),LinearLayout.LayoutParams.WRAP_CONTENT);
        }
    }

    private void validateResults() {
        if (!scopeReady||allMatches.isEmpty()) return;
        List<ImageSearchEngine.Hit> displayed=allMatches;
        LibraryQuery requested=scope;
        metaWorker.execute(()->{
            try {
                List<Long> ids=new ArrayList<>();
                for (ImageSearchEngine.Hit hit:displayed) ids.add(hit.media().id);
                java.util.Map<Long,Models.MediaItem> current=new java.util.HashMap<>();
                for (Models.MediaItem media:engine.index.media(requested,ids)) current.put(media.id,media);
                List<ImageSearchEngine.Hit> valid=new ArrayList<>();
                for (ImageSearchEngine.Hit hit:displayed)
                    if (AutoTagStore.same(hit.media(),current.get(hit.media().id))) valid.add(hit);
                runOnUiThread(()->{
                    if (isDestroyed() || displayed!=allMatches || valid.size()==displayed.size()) return;
                    long[] anchor=grid.scrollAnchor();
                    allMatches=valid;
                    results=ImageSearchEngine.forLevel(allMatches,similarity);
                    render(anchor);
                });
            } catch (RuntimeException error) {
                runOnUiThread(()->{if (!isDestroyed() && requested==scope && displayed==allMatches) search(true);});
            }
        });
    }

    private void updateCoverage() {
        if (!active || isDestroyed() || !scopeReady || onlineOnly || pickingOnline) return;
        main.removeCallbacks(refreshCoverage);
        if (coverageRunning) { coveragePending=true; return; }
        coverageRunning=true;
        LibraryQuery requested=scope;
        metaWorker.execute(()->{
            try {
                LibraryQuery valid=ImageScope.validate(engine.index.library,requested);
                if(!java.util.Objects.equals(valid.rule,requested.rule)){
                    runOnUiThread(()->{
                        coverageComplete();
                        if(isDestroyed()||!active||requested!=scope||!scopeReady||onlineOnly||pickingOnline)return;
                        scope=valid;
                        scopeRequest=valid.json();
                        if(grid.images.isSelectionMode())endResultSelection();
                        updateCoverage();
                        search(false);
                    });
                    return;
                }
                String label=ImageSearchIndex.scopeLabel(engine.index.library,requested);
                ImageSearchModel.Kind missing=ImageSearchModel.missing(this);
                AutoTagStore.Scan task=new ModelTasks(engine.index.library).latest(ModelTasks.IMAGE_SEARCH,requested.json());
                ImageSearchService.Progress snapshot=ImageSearchService.progress();
                boolean tracked=task!=null&&snapshot!=null&&task.token.equals(snapshot.token());
                ImageSearchIndex.Coverage count=tracked?snapshot.coverage():engine.index.coverage(requested);
                runOnUiThread(()->{
                    coverageComplete();
                    if (isDestroyed() || !active || requested!=scope || !scopeReady || onlineOnly || pickingOnline) return;
                    if (!label.equals(scopeName)) {
                        scopeName=label;
                        updateScopeButton();
                    }
                    boolean running=task!=null&&task.token.equals(ImageSearchService.liveToken);
                    boolean finished=!running&&(wasIndexing||lastReady>=0&&(lastReady!=count.ready()||needsModels&&missing==null));
                    wasIndexing=running;
                    displayedIndexToken=task==null?null:task.token;
                    needsModels=missing!=null;
                    lastReady=count.ready();
                    lastTotal=count.total();
                    canScan=running||count.total()>count.ready()||needsModels&&count.total()>0;
                    String detail="已索引 "+count.ready()+" / "+count.total()+" 张";
                    if (running) {
                        detail=getString(R.string.image_search_index_progress,count.ready(),count.total(),tracked?snapshot.added():task.done);
                        if (ImageSearchService.pausing) detail+=" · 正在暂停…";
                        else if (task.preparing>=0) detail+=" · 准备模型 "+task.preparing+"%";
                        else detail+=" · 正在扫描";
                        if (tracked&&snapshot.failed()>0) detail+=" · "+snapshot.failed()+" 张未能处理";
                    }
                    else if (count.total()==0) detail+=" · 图库中暂无可搜索图片";
                    else if (task!=null&&"ERROR".equals(task.state)) detail+="\n"+task.message;
                    else if (missing!=null) detail+=" · 请准备 "+missing.label+" 模型";
                    else if (task!=null&&task.failed>0&&count.ready()<count.total()) detail+=" · "+task.failed+" 张未能处理，可重试";
                    else if (count.ready()==0) detail+=" · 图库尚未扫描";
                    indexStatus.setText(getString(R.string.image_search_index_count,count.ready(),count.total()));
                    indexStatus.setContentDescription("filter".equals(requested.mode)&&requested.stackScope.isEmpty()?detail:label+" · "+detail);
                    indexStatus.setVisibility(running||grid.images.isSelectionMode()?View.GONE:View.VISIBLE);
                    showScopeStatus(running?detail:"");
                    updateSearchStatus();
                    if (finished && preview!=null) search(true);
                });
            } catch (Exception error) {
                runOnUiThread(()->{
                    coverageComplete();
                    if (isDestroyed() || !active || requested!=scope || !scopeReady || onlineOnly || pickingOnline) return;
                    if(error instanceof IllegalArgumentException invalid){
                        scopeUnavailable(invalid);
                        return;
                    }
                    canScan=false;
                    showScopeStatus("");
                    indexStatus.setVisibility(grid.images.isSelectionMode()?View.GONE:View.VISIBLE);
                    indexStatus.setText(R.string.image_search_index);
                    indexStatus.setContentDescription(getString(R.string.image_search_index_error,SidecarManager.message(error)));
                });
            }
        });
    }

    private void coverageComplete() {
        coverageRunning=false;
        if (coveragePending) {
            coveragePending=false;
            updateCoverage();
        }
    }

    private void chooseSimilarity() {
        ImageSearchEngine.SimilarityLevel[] levels=ImageSearchEngine.SimilarityLevel.values();
        new com.animeshelf.app.GalleryDialogBuilder(this).setTitle(R.string.image_search_similarity)
                .setSingleChoiceItems(R.array.image_search_similarity_levels,similarity.ordinal(),(dialog,which)->{
                    dialog.dismiss();
                    if (similarity==levels[which]) return;
                    similarity=levels[which];
                    getSharedPreferences("imageSearch",0).edit().putString("similarity",similarity.name()).apply();
                    results=ImageSearchEngine.forLevel(allMatches,similarity);
                    render(null);
                }).setNegativeButton(android.R.string.cancel,null).show();
    }

    private void scan() {
        if (ImageSearchService.running()) {
            startActivity(new Intent(this,ModelTasksActivity.class));
            return;
        }
        prepareModel(this,scope,model->{
            importingModel=true;
            startActivityForResult(AssistActivity.importIntent(),model==ImageSearchModel.Kind.DINO?IMPORT_DINO:IMPORT_SSCD);
        });
    }

    public static void prepareModel(Activity activity,LibraryQuery scope,Consumer<ImageSearchModel.Kind> importModel) {
        prepareModelTask(activity,scope.json(),importModel);
    }

    public static void prepareModelTask(Activity activity,String taskScope,Consumer<ImageSearchModel.Kind> importModel) {
        ImageSearchModel.Kind missing=ImageSearchModel.missing(activity);
        if (missing==null) {
            ImageSearchService.resume(activity,taskScope,null,null);
            return;
        }
        AlertDialog.Builder prompt=new com.animeshelf.app.GalleryDialogBuilder(activity).setTitle("准备图像搜索模型")
                .setNegativeButton("取消",null);
        if (missing==ImageSearchModel.Kind.SSCD) {
            String next=ImageSearchModel.Kind.DINO.installed(activity)?"导入后即可离线扫描和搜索。":
                    "导入后继续准备 DINOv2，即可离线扫描和搜索。";
            prompt.setMessage("请选择单独提供的 sscd-mixup-224.onnx（约 94 MiB）。"+next)
                    .setPositiveButton("导入 SSCD",(dialog,which)->importModel.accept(missing));
        } else {
            prompt.setMessage("SSCD 已就绪。下载或导入 DINOv2（约 23 MiB）后，即可离线扫描和搜索。")
                    .setPositiveButton("下载 DINOv2",(dialog,which)->ImageSearchService.resume(activity,taskScope,missing,null))
                    .setNeutralButton("导入 DINOv2",(dialog,which)->importModel.accept(missing));
        }
        prompt.show();
    }

    private void interruptSearch(){
        if(searchWork!=null)searchWork.cancel(true);
        deepRunning=quickReady=false;
        updateDeepButton();
    }

    private void updateDeepButton(){
        if(deepButton.isSelected()!=deepRunning){
            deepButton.setText(deepRunning?"取消查找":"深入查找");
            com.animeshelf.app.ActionStyle.choice(deepButton,deepRunning);
        }
        deepButton.setEnabled(deepRunning || (scopeReady && quickReady && pendingShare==null
                && crop==null && preview!=null && !grid.images.isSelectionMode()));
    }

    private void cancelDeepSearch(){
        ++generation;
        interruptSearch();
        quickReady=true;
        searchStatus=quickStatus;
        updateDeepButton();
        updateSearchStatus();
    }

    private void toggleDeepSearch(){
        if (deepRunning){cancelDeepSearch();return;}
        if (!active || !quickReady || crop!=null || pendingShare!=null || resetVisibility())return;
        search(true,true);
    }

    private void search(boolean keepAnchor){search(keepAnchor,false);}

    private void search(boolean keepAnchor,boolean deep) {
        if(!scopeReady || onlineOnly || pickingOnline)return;
        interruptSearch();
        int request=++generation;
        long expectedVisibility=visibility;
        if (deep) quickStatus=searchStatus;
        else allMatches=java.util.Collections.emptyList();
        Uri uri=source;
        long id=sourceId;
        LibraryQuery requested=scope;
        RectF selected=crop==null?null:new RectF(crop);
        long[] anchor=restoreAnchor!=null?restoreAnchor:keepAnchor?grid.scrollAnchor():null;
        Bitmap queryBitmap=preview;
        boolean ready=uri!=null&&queryBitmap!=null;
        deepRunning=deep&&ready;
        updateDeepButton();
        searchStatus=deepRunning?"正在深入查找…":ready?"正在查找…":null;
        if (!keepAnchor) {
            results=new ArrayList<>();
            render(null);
        }
        updateSearchStatus();
        if (!ready) return;
        searchWork=searchWorker.submit(()->{
            try {
                long epoch=com.animeshelf.app.FileJobs.epoch(this);
                Thread worker=Thread.currentThread();
                LibraryQuery current=ImageScope.validate(engine.index.library,requested);
                ImageSearchIndex.Coverage count=engine.index.coverage(current);
                List<ImageSearchEngine.Hit> found=engine.searchAll(uri,id,selected,current,count,selected==null?queryBitmap:null,
                        deep?ImageSearchEngine.Depth.DEEP:ImageSearchEngine.Depth.QUICK,
                        ()->worker.isInterrupted() || expectedVisibility!=HiddenPrefs.visibilityRevision());
                if (deep) {
                    // The second pass may outlive a scope edit, hide, move or removal.
                    LibraryQuery checked=ImageScope.validate(engine.index.library,requested);
                    var ids=new ArrayList<Long>(found.size());
                    for(var hit:found)ids.add(hit.media().id);
                    var latest=new java.util.HashMap<Long,Models.MediaItem>();
                    for(var media:engine.index.media(checked,ids))latest.put(media.id,media);
                    found.removeIf(hit->!AutoTagStore.same(hit.media(),latest.get(hit.media().id)));
                }
                runOnUiThread(()->{
                    if (request!=generation||isDestroyed()||resetVisibility()) return;
                    if (epoch!=com.animeshelf.app.FileJobs.epoch(this)){
                        scopeUnavailable(new IllegalStateException("图库已变更，请重新选择图片和范围"));
                        return;
                    }
                    deepRunning=false;quickReady=true;
                    restoreAnchor=null;
                    lastReady=count.ready();
                    lastTotal=count.total();
                    allMatches=found;
                    results=ImageSearchEngine.forLevel(found,similarity);
                    if (count.ready()==0&&count.total()>0&&!found.isEmpty()) {
                        searchStatus=getString(R.string.image_search_partial_exact_hint);
                    } else {
                        searchStatus=null;
                    }
                    render(deep?null:anchor);
                    restoreComparison();
                });
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                runOnUiThread(()->{
                    if (request==generation&&!isDestroyed()&&!resetVisibility()&&deepRunning)cancelDeepSearch();
                });
            } catch (Exception error) {
                runOnUiThread(()->{
                    if (request!=generation||isDestroyed()||resetVisibility()) return;
                    deepRunning=false;quickReady=deep;
                    updateDeepButton();
                    searchStatus=getString(R.string.image_search_query_error,SidecarManager.message(error));
                    updateSearchStatus();
                });
            }
        });
    }

    private void switchTab(boolean copies) {
        if(copies && crop!=null)return;
        if(onlyCopies!=copies&&grid.images.isSelectionMode())endResultSelection();
        onlyCopies=copies;
        render(null);
    }

    private void render(long[] anchor) {
        if(crop!=null)onlyCopies=false;
        visible=new ArrayList<>();
        List<Models.MediaItem> items=new ArrayList<>();
        java.util.Map<Long,String> badges=new java.util.HashMap<>();
        int copies=0;
        for (ImageSearchEngine.Hit result:results) {
            if (result.same()) copies++;
            if (onlyCopies&&!result.same()) continue;
            visible.add(result);
            items.add(result.media());
            badges.put(result.media().id,result.badgeLabel());
        }
        similarButton.setText(getString(R.string.image_search_similar,results.size()));
        copiesButton.setEnabled(crop==null);
        copiesButton.setText(crop==null?getString(R.string.image_search_copies,copies):"框选仅查相似");
        copiesButton.setTooltipText(crop==null?getString(R.string.image_search_tab_long_press_hint):"恢复整图后可查看同图候选");
        similarButton.setSelected(!onlyCopies);
        copiesButton.setSelected(onlyCopies);
        com.animeshelf.app.ActionStyle.choice(similarButton,!onlyCopies);
        com.animeshelf.app.ActionStyle.choice(copiesButton,onlyCopies);
        tabs.setVisibility(preview!=null && !onlineOnly?View.VISIBLE:View.GONE);
        grid.images.setBadgeLabels(badges);
        if(grid.images.isSelectionMode()){
            java.util.Set<Long> current=new java.util.HashSet<>();
            for(Models.MediaItem item:items)current.add(item.id);
            grid.images.getSelected().retainAll(current);
        }
        grid.images.setItems(items);
        updateResultSelection();
        grid.restoreAnchor(anchor);
        updateSearchStatus();
    }

    private void endResultSelection(){
        grid.images.setSelectionMode(false);
        updateResultSelection();
    }

    private void updateResultSelection(){
        boolean selecting=grid.images.isSelectionMode();
        updateDeepButton();
        int visibility=selecting?View.VISIBLE:View.GONE;
        resultSelection.setVisibility(visibility);
        resultSelectionCount.setVisibility(visibility);
        int selected=grid.images.getSelected().size();
        indexStatus.setVisibility(selecting||wasIndexing||onlineOnly?View.GONE:View.VISIBLE);
        resultSelectionCount.setText(selected+" / "+visible.size());
        resultSelectionCount.setContentDescription(getString(R.string.image_selection_total,selected,visible.size()));
        SelectionUi.enabled(resultSelection,selected>0);
        grid.setPadding(grid.getPaddingLeft(),grid.getPaddingTop(),grid.getPaddingRight(),selecting?dp(60):0);
    }

    @Override protected void clearSubmittedSelection(java.util.Set<Long> ids){
        if(grid!=null&&grid.images.removeSubmittedSelection(ids))updateResultSelection();
    }

    @Override public void onBackPressed(){
        if(deepRunning)cancelDeepSearch();
        else if(grid!=null&&grid.images.isSelectionMode())endResultSelection();
        else super.onBackPressed();
    }

    private void updateSearchStatus() {
        String message=searchStatus;
        if (message==null && !onlineOnly) {
            if (lastTotal==0) {
                message=getString(R.string.image_search_empty_library);
            } else if (preview!=null&&visible.isEmpty()) {
                if (results.isEmpty()) {
                    if (lastTotal>0&&lastReady>=0&&lastReady<lastTotal) {
                        message=getString(wasIndexing
                                ?R.string.image_search_empty_indexing
                                :R.string.image_search_empty_index_incomplete);
                    } else if (similarity==ImageSearchEngine.SimilarityLevel.HIGH
                            ||(similarity==ImageSearchEngine.SimilarityLevel.MEDIUM&&!allMatches.isEmpty())) {
                        message=getString(R.string.image_search_empty_lower_similarity);
                    } else {
                        message=getString(R.string.image_search_empty_no_match);
                    }
                } else {
                    message=getString(R.string.image_search_empty_no_copies);
                }
            }
        }
        if(message==null && onlyCopies && !visible.isEmpty())message="相同为文件摘要一致，疑似需核对画面";
        resultsStatus.setText(message);
        resultsStatus.setVisibility(message==null?View.GONE:View.VISIBLE);
        boolean failed=onlineOnly && preview==null && sourceId>0 && searchStatus!=null;
        if (failed && previewErrorActions==null) {
            var root=(LinearLayout)resultsStatus.getParent();
            previewErrorActions=new LinearLayout(this);
            previewErrorActions.setGravity(Gravity.CENTER);
            addButton(previewErrorActions,"重试",()->{
                searchStatus=null;
                updateSearchStatus();
                loadPreview(); // Restore the card only. Retry is not permission to send.
            });
            var close=addButton(previewErrorActions,"关闭",()->{
                ++previewGeneration;
                onlineOnly=false;
                sourceId=0;
                source=null;
                crop=null;
                searchStatus=null;
                showPreview();
                render(null);
                updateCoverage();
            });
            ((LinearLayout.LayoutParams)close.getLayoutParams()).setMarginStart(dp(8));
            root.addView(previewErrorActions,root.indexOfChild(resultsStatus)+1);
        }
        if (previewErrorActions!=null) previewErrorActions.setVisibility(failed?View.VISIBLE:View.GONE);
    }

    private void restoreComparison() {
        if (restoreComparisonId==0||!active||preview==null||searchWork==null||"正在查找…".equals(searchStatus)) return;
        long id=restoreComparisonId;
        restoreComparisonId=0;
        for (int i=0;i<visible.size();i++) {
            if (visible.get(i).media().id==id) { compare(i); return; }
        }
    }

    private void openQueryPreview() {
        if (sourceId>0) { openOriginal(sourceId); return; }
        if (source==null || preview==null || sharedPreviewDialog!=null) return;
        Uri requested=source;
        android.app.Dialog dialog=new android.app.Dialog(this,android.R.style.Theme_Material_NoActionBar_Fullscreen);
        sharedPreviewDialog=dialog;
        android.widget.ImageView image=new android.widget.ImageView(this);
        image.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        image.setBackgroundColor(Color.BLACK);
        image.setContentDescription(getString(R.string.image_search_share_preview_title));
        image.setImageBitmap(preview);
        image.setOnClickListener(v->dialog.dismiss());
        dialog.setContentView(image);
        dialog.show();
        if (dialog.getWindow()!=null) dialog.getWindow().setLayout(-1,-1);
        Future<?> loading=metaWorker.submit(()->{
            try {
                Bitmap larger=ImageSearchPixels.decode(this,requested,1600,null);
                runOnUiThread(()->{
                    if (!isDestroyed() && dialog.isShowing()) image.setImageBitmap(larger);
                    else larger.recycle();
                });
            } catch (Exception ignored) {}
        });
        dialog.setOnDismissListener(ignored->{
            loading.cancel(true);
            if (sharedPreviewDialog==dialog) sharedPreviewDialog=null;
        });
    }

    private void openOriginal(long mediaId) {
        if (mediaId<=0) {
            Ui.toast(this,getString(R.string.image_search_query_not_in_library));
            return;
        }
        openViewer(new long[]{mediaId},0);
    }

    private long[] resultIds() {
        return visible.stream().mapToLong(value->value.media().id).toArray();
    }

    private void openViewer(long[] ids,int position) {
        startActivity(new Intent(this,ViewerActivity.class)
                .putExtra("ids",ids)
                .putExtra("index",position));
    }

    private void compare(int position) {
        if (!active||comparisonDialog!=null||position<0||position>=visible.size()) return;
        ImageSearchEngine.Hit hit=visible.get(position);
        Models.MediaItem media=hit.media();
        Uri uri=source;
        Uri resultUri=Uri.parse(media.uri);
        RectF selected=crop==null?null:new RectF(crop);
        LibraryQuery requested=scope;
        long[] ids=resultIds();
        int queryColor=getColor(R.color.dialog_action);
        int resultColor=getColor(R.color.smart_badge_list);

        LinearLayout content=TagUi.column(this);
        LinearLayout images=new LinearLayout(this);
        images.setBaselineAligned(false);
        images.setPadding(dp(12),dp(10),dp(12),0);
        ComparisonPane query=comparisonImage("查询图",queryColor);
        ComparisonPane result=comparisonImage("图库图",resultColor);
        LinearLayout.LayoutParams leftPane=new LinearLayout.LayoutParams(0,-2,1);
        leftPane.setMarginEnd(dp(8));
        images.addView(query.root,leftPane);
        images.addView(result.root,new LinearLayout.LayoutParams(0,-2,1));
        content.addView(images,new LinearLayout.LayoutParams(-1,-2));

        String queryPath=comparisonPath(sourceMedia,uri);
        String resultPath=comparisonPath(media,resultUri);
        LinearLayout pathCard=TagUi.column(this);
        GradientDrawable cardBg=new GradientDrawable();
        cardBg.setColor(getColor(R.color.surface));
        cardBg.setCornerRadius(dp(12));
        cardBg.setStroke(dp(1),getColor(R.color.line));
        pathCard.setBackground(cardBg);
        pathCard.addView(comparisonPathRow("查询图",queryPath,resultPath,comparisonMeta(sourceMedia,media,queryColor),queryColor),
                new LinearLayout.LayoutParams(-1,-2));
        SettingsUi.divider(pathCard);
        pathCard.addView(comparisonPathRow("图库图",resultPath,queryPath,comparisonMeta(media,sourceMedia,resultColor),resultColor),
                new LinearLayout.LayoutParams(-1,-2));
        LinearLayout.LayoutParams cardParams=new LinearLayout.LayoutParams(-1,-2);
        cardParams.setMargins(dp(12),dp(10),dp(12),dp(12));
        content.addView(pathCard,cardParams);

        ScrollView body=new ScrollView(this);
        body.addView(content);
        AlertDialog dialog=new com.animeshelf.app.GalleryDialogBuilder(this).setTitle(hit.evidence()).setView(body).create();
        dialog.setCanceledOnTouchOutside(true);
        comparisonDialog=dialog;
        comparisonId=media.id;

        query.frame.setOnClickListener(v->openQueryPreview());
        result.frame.setEnabled(false);
        result.frame.setOnClickListener(v->openViewer(ids,position));

        dialog.show();
        boolean usePreview=selected==null&&preview!=null;
        if (usePreview) query.show(preview,hit.queryBox());

        // Result refreshes can continue while this dialog owns its own preview request.
        Future<?> loading=comparisonWorker.submit(()->{
            try {
                List<Models.MediaItem> current=engine.index.media(requested,java.util.Collections.singletonList(media.id));
                if (current.isEmpty()||!AutoTagStore.same(media,current.get(0))) {
                    comparisonUnavailable(dialog,query,result,"图库图已变化，请重新搜索");
                    return;
                }
            } catch (RuntimeException error) {
                comparisonUnavailable(dialog,query,result,"无法读取图库图");
                return;
            }
            runOnUiThread(()->{
                if (comparisonDialog==dialog&&dialog.isShowing()) result.frame.setEnabled(true);
            });
            loadComparison(dialog,result,resultUri,null,hit.matchBox());
            if (!usePreview) loadComparison(dialog,query,uri,selected,hit.queryBox());
        });
        dialog.setOnDismissListener(d->{
            loading.cancel(true);
            if (comparisonDialog==dialog) comparisonDialog=null;
        });
    }

    private void comparisonUnavailable(AlertDialog dialog,ComparisonPane query,ComparisonPane result,String message) {
        runOnUiThread(()->{
            if (comparisonDialog!=dialog||!dialog.isShowing()) return;
            result.frame.setEnabled(false);
            query.status.setVisibility(View.GONE);
            result.status.setText(message);
            validateResults();
        });
    }

    private void loadComparison(AlertDialog dialog,ComparisonPane pane,Uri uri,RectF crop,VisualAlignment.Box area) {
        if (Thread.currentThread().isInterrupted()) return;
        try {
            Bitmap bitmap=ImageSearchPixels.decode(this,uri,448,crop);
            runOnUiThread(()->{
                if (comparisonDialog==dialog&&dialog.isShowing()) pane.show(bitmap,area);
                else bitmap.recycle();
            });
        } catch (java.io.IOException|RuntimeException error) {
            runOnUiThread(()->{
                if (comparisonDialog==dialog&&dialog.isShowing()) pane.status.setText("无法载入预览");
            });
        }
    }

    private record ComparisonPane(View root,FrameLayout frame,ImageSearchPreview image,TextView status) {
        void show(Bitmap bitmap,VisualAlignment.Box area) {
            image.show(bitmap,area==null?null:new RectF(area.left(),area.top(),area.right(),area.bottom()),false);
            status.setVisibility(View.GONE);
        }
    }

    private static String comparisonPath(Models.MediaItem media,Uri uri) {
        if (media==null) {
            String file=uri!=null&&"file".equals(uri.getScheme())?uri.getPath():null;
            return TextUtils.isEmpty(file)?"路径不可用":file;
        }
        String path=media.path;
        if (TextUtils.isEmpty(path)) {
            path=TextUtils.isEmpty(media.volume)?MediaAdapter.shortPath(media)
                    :StoragePaths.media(media.volume,media.relativePath,media.name);
        }
        return TextUtils.isEmpty(path)?"路径不可用":path;
    }

    private CharSequence comparisonMeta(Models.MediaItem media,Models.MediaItem other,int accent) {
        if (media==null) return "";
        SpannableStringBuilder text=new SpannableStringBuilder();
        if (media.width>0&&media.height>0) {
            boolean differs=other!=null&&other.width>0&&other.height>0&&(other.width!=media.width||other.height!=media.height);
            appendComparisonValue(text,media.width+" × "+media.height,differs,accent);
        }
        if (media.size>0) {
            if (text.length()>0) text.append(" · ");
            String size=Ui.size(media.size);
            boolean differs=other!=null&&other.size>0&&media.size!=other.size;
            if (differs&&size.equals(Ui.size(other.size))) {
                size=java.text.NumberFormat.getIntegerInstance().format(media.size)+" B";
            }
            appendComparisonValue(text,size,differs,accent);
        }
        return text;
    }

    private static void appendComparisonValue(SpannableStringBuilder text,String value,boolean differs,int accent) {
        int start=text.length();
        text.append(value);
        if (differs) {
            text.setSpan(new ForegroundColorSpan(accent),start,text.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.setSpan(new StyleSpan(Typeface.BOLD),start,text.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    static CharSequence diffPath(String text,String other,int commonColor,int diffColor,int diffBgColor) {
        if (TextUtils.isEmpty(text)||"路径不可用".equals(text)
                ||TextUtils.isEmpty(other)||"路径不可用".equals(other)
                ||text.equals(other)) {
            return text==null?"":text;
        }
        int maxPrefix=Math.min(text.length(),other.length());
        int prefix=0;
        while (prefix<maxPrefix&&text.charAt(prefix)==other.charAt(prefix)) prefix++;
        int maxSuffix=Math.min(text.length()-prefix,other.length()-prefix);
        int suffix=0;
        while (suffix<maxSuffix&&text.charAt(text.length()-1-suffix)==other.charAt(other.length()-1-suffix)) suffix++;
        int diffEnd=text.length()-suffix;
        SpannableStringBuilder sb=new SpannableStringBuilder(text);
        if (prefix>0) sb.setSpan(new ForegroundColorSpan(commonColor),0,prefix,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (diffEnd<text.length()) sb.setSpan(new ForegroundColorSpan(commonColor),diffEnd,text.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (prefix<diffEnd) {
            sb.setSpan(new ForegroundColorSpan(diffColor),prefix,diffEnd,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new StyleSpan(Typeface.BOLD),prefix,diffEnd,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new BackgroundColorSpan(diffBgColor),prefix,diffEnd,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return sb;
    }

    private LinearLayout comparisonPathRow(String label,String path,String otherPath,CharSequence meta,int accentColor) {
        LinearLayout row=TagUi.column(this);
        row.setPadding(dp(12),dp(10),dp(12),dp(10));
        LinearLayout header=new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView badge=new TextView(this);
        badge.setText(label);
        badge.setTextSize(11);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setTextColor(accentColor);
        badge.setPadding(dp(7),dp(2),dp(7),dp(2));
        badge.setBackground(Ui.roundRect(Ui.alpha(accentColor,32),dp(6)));
        header.addView(badge,new LinearLayout.LayoutParams(-2,-2));
        if (meta.length()>0) {
            TextView metaView=Ui.muted(this,"");
            metaView.setText(meta);
            metaView.setTextSize(11.5f);
            metaView.setTextColor(getColor(R.color.settings_secondary));
            LinearLayout.LayoutParams metaParams=new LinearLayout.LayoutParams(-2,-2);
            metaParams.setMarginStart(dp(8));
            header.addView(metaView,metaParams);
        }
        row.addView(header,new LinearLayout.LayoutParams(-1,-2));
        TextView pathView=new TextView(this);
        pathView.setText(diffPath(path,otherPath,getColor(R.color.settings_secondary),accentColor,Ui.alpha(accentColor,28)));
        pathView.setTextSize(12.5f);
        pathView.setTextColor(getColor(R.color.text));
        pathView.setLineSpacing(dp(2),1f);
        pathView.setPadding(0,dp(5),0,0);
        row.addView(pathView,new LinearLayout.LayoutParams(-1,-2));
        return row;
    }

    private ComparisonPane comparisonImage(String label,int accentColor) {
        LinearLayout column=TagUi.column(this);
        TextView title=Ui.muted(this,label);
        title.setTextSize(12);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(accentColor);
        title.setPadding(dp(2),0,dp(2),dp(6));
        column.addView(title,new LinearLayout.LayoutParams(-1,-2));
        ImageSearchPreview image=new ImageSearchPreview(this);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout frame=new FrameLayout(this);
        frame.setContentDescription(label);
        frame.setClickable(true);
        frame.setFocusable(true);
        GradientDrawable frameBg=new GradientDrawable();
        frameBg.setColor(getColor(R.color.settings_background));
        frameBg.setCornerRadius(dp(10));
        frameBg.setStroke(dp(1),getColor(R.color.line));
        frame.setBackground(frameBg);
        frame.setForeground(new RippleDrawable(
                ColorStateList.valueOf(Ui.alpha(getColor(R.color.text),40)),
                null,
                Ui.roundRect(Color.WHITE,dp(10))));
        frame.setClipToOutline(true);
        frame.addView(image,new FrameLayout.LayoutParams(-1,-1));
        TextView loading=SettingsUi.note(this,"正在加载预览…");
        loading.setGravity(Gravity.CENTER);
        frame.addView(loading,new FrameLayout.LayoutParams(-1,-1));
        column.addView(frame,new LinearLayout.LayoutParams(-1,dp(184)));
        return new ComparisonPane(column,frame,image,loading);
    }
}
