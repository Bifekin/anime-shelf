package com.animeshelf.app.imagesearch;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.animeshelf.app.AssistActivity;
import com.animeshelf.app.AutoTagStore;
import com.animeshelf.app.BaseGalleryActivity;
import com.animeshelf.app.BuildConfig;
import com.animeshelf.app.FolderUtils;
import com.animeshelf.app.ImageSearchIndex;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.MediaAdapter;
import com.animeshelf.app.ModelTasks;
import com.animeshelf.app.ModelTasksActivity;
import com.animeshelf.app.Models;
import com.animeshelf.app.R;
import com.animeshelf.app.SettingsUi;
import com.animeshelf.app.SidecarManager;
import com.animeshelf.app.StoragePaths;
import com.animeshelf.app.TagUi;
import com.animeshelf.app.Ui;
import com.animeshelf.app.ViewerActivity;
import com.animeshelf.app.VisualAlignment;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

public final class ImageSearchActivity extends BaseGalleryActivity {
    private static final int PICK=311, IMPORT_DINO=312, IMPORT_SSCD=313;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final ExecutorService comparisonWorker=Executors.newSingleThreadExecutor();
    private ImageSearchEngine engine;
    private long sourceId;
    private Uri source;
    private Models.MediaItem sourceMedia;
    private LibraryQuery initialScope,scope,importScope;
    private RectF crop;
    private Bitmap preview;
    private ImageSearchGrid grid;
    private ImageSearchPreview queryPreview;
    private Button pickButton,scopeButton,resetCrop,scanButton,similarButton,copiesButton,expandScopeButton;
    private TextView status,resultsStatus;
    private LinearLayout queryActions,tabs;
    private List<ImageSearchEngine.Hit> results=new ArrayList<>(), visible=new ArrayList<>();
    private boolean onlyCopies,active,wasIndexing,needsModels;
    private int lastReady=-1;
    private long[] restoreAnchor;
    private Future<?> searchWork;
    private AlertDialog comparisonDialog;
    private String searchStatus;
    private int generation,previewGeneration;
    private final BroadcastReceiver changes=new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) { updateCoverage(); }
    };

    @Override protected void onCreate(Bundle saved) {
        Ui.prepare(this);
        super.onCreate(saved);
        if (!BuildConfig.IMAGE_SEARCH) { finish(); return; }
        engine=new ImageSearchEngine(this);
        sourceId=saved==null?getIntent().getLongExtra("imageSearchSource",0):saved.getLong("sourceId");
        source=saved==null?null:saved.getParcelable("source");
        crop=saved==null?null:saved.getParcelable("crop");
        initialScope=ImageSearchIndex.searchScope(LibraryQuery.parse(getIntent().getStringExtra("imageSearchScope")));
        // When launched from a specific image (viewer/selection), default to full-library search
        // so identical or similar images in other folders are never silently hidden; keep initialScope selectable.
        scope=saved!=null?LibraryQuery.parse(saved.getString("scope"))
                :(sourceId>0?new LibraryQuery():initialScope);
        if (saved!=null) {
            onlyCopies=saved.getBoolean("copies");
            restoreAnchor=saved.getLongArray("scroll");
            if (saved.containsKey("import")) importScope=LibraryQuery.parse(saved.getString("import"));
        }
        LinearLayout root=TagUi.column(this);
        root.setFitsSystemWindows(true);
        root.addView(SettingsUi.toolbar(this,"以图搜图"));

        LinearLayout queryRow=new LinearLayout(this);
        queryRow.setGravity(Gravity.CENTER_VERTICAL);
        queryRow.setPadding(dp(10),dp(8),dp(10),dp(8));
        Ui.bg(queryRow,getColor(R.color.surface),12);
        queryPreview=new ImageSearchPreview(this);
        queryPreview.setContentDescription("查询图");
        LinearLayout.LayoutParams thumb=new LinearLayout.LayoutParams(dp(82),dp(82));
        thumb.setMarginEnd(dp(10));
        queryRow.addView(queryPreview,thumb);
        LinearLayout actions=TagUi.column(this);
        queryRow.addView(actions,new LinearLayout.LayoutParams(0,-2,1));
        pickButton=button("从文件夹选图",this::pick);
        styleButton(pickButton,R.color.accent,R.color.ink);
        actions.addView(pickButton,new LinearLayout.LayoutParams(-1,-2));
        queryActions=new LinearLayout(this);
        addButton(queryActions,"框选区域",this::editCrop);
        resetCrop=addButton(queryActions,"恢复整图",()->{crop=null;showPreview();search(false);});
        LinearLayout.LayoutParams regionActions=new LinearLayout.LayoutParams(-1,-2);
        regionActions.topMargin=dp(6);
        actions.addView(queryActions,regionActions);
        LinearLayout.LayoutParams queryCard=new LinearLayout.LayoutParams(-1,-2);
        queryCard.setMargins(dp(12),dp(12),dp(12),dp(10));
        root.addView(queryRow,queryCard);

        LinearLayout controls=new LinearLayout(this);
        controls.setPadding(dp(12),0,dp(12),0);
        scopeButton=addButton(controls,"搜索范围",this::chooseScope);
        scanButton=addButton(controls,"扫描剩余",this::scan);
        scanButton.setEnabled(false);
        root.addView(controls);
        status=SettingsUi.note(this,"正在读取索引");
        status.setPadding(dp(16),dp(6),dp(16),dp(10));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status);

        tabs=new LinearLayout(this);
        tabs.setPadding(dp(12),0,dp(12),dp(6));
        similarButton=addButton(tabs,"相似图片",()->switchTab(false));
        copiesButton=addButton(tabs,"同图版本",()->switchTab(true));
        root.addView(tabs);
        resultsStatus=SettingsUi.note(this,"");
        resultsStatus.setGravity(Gravity.CENTER);
        resultsStatus.setTextSize(14);
        resultsStatus.setPadding(dp(16),dp(10),dp(16),dp(10));
        resultsStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(resultsStatus);
        expandScopeButton=button("在全库中搜索",()->{
            setScope(new LibraryQuery());
            search(false);
        });
        styleButton(expandScopeButton,R.color.accent,R.color.ink);
        expandScopeButton.setVisibility(View.GONE);
        LinearLayout.LayoutParams expandParams=new LinearLayout.LayoutParams(-2,-2);
        expandParams.gravity=Gravity.CENTER_HORIZONTAL;
        expandParams.bottomMargin=dp(8);
        root.addView(expandScopeButton,expandParams);
        grid=new ImageSearchGrid(this);
        grid.setOnItemClickListener((parent,tile,position,id)->compare(position));
        root.addView(grid,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        SettingsUi.chrome(this,root);
        showPreview();
        render(null);
        loadPreview();
    }

    private int dp(int value) { return Ui.dp(this,value); }

    private Button button(String label,Runnable action) {
        Button button=Ui.button(this,label);
        button.setMinHeight(dp(48));
        button.setTextSize(14);
        button.setSingleLine(true);
        button.setEllipsize(TextUtils.TruncateAt.END);
        styleButton(button,R.color.surface2,R.color.text);
        button.setOnClickListener(view->action.run());
        return button;
    }

    private void styleButton(Button button,int background,int foreground) {
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(getColor(foreground),38)),
                Ui.roundRect(getColor(background),dp(10)),null));
        button.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},
                new int[]{getColor(R.color.muted),getColor(foreground)}));
    }

    private Button addButton(LinearLayout row,String label,Runnable action) {
        Button button=button(label,action);
        if (row.getChildCount()>0) {
            View previous=row.getChildAt(row.getChildCount()-1);
            LinearLayout.LayoutParams params=(LinearLayout.LayoutParams)previous.getLayoutParams();
            params.setMarginEnd(dp(6));
            previous.setLayoutParams(params);
        }
        row.addView(button,new LinearLayout.LayoutParams(0,-2,1));
        return button;
    }

    @Override protected void onStart() {
        super.onStart();
        if (engine==null) return;
        active=true;
        IntentFilter filter=new IntentFilter(getPackageName()+ModelTasks.CHANGED);
        if (Build.VERSION.SDK_INT>=33) registerReceiver(changes,filter,Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(changes,filter);
        updateCoverage();
        validateResults();
    }

    @Override protected void onStop() {
        if (active) unregisterReceiver(changes);
        active=false;
        super.onStop();
    }

    @Override protected void onDestroy() {
        generation++;
        previewGeneration++;
        if (comparisonDialog!=null) comparisonDialog.dismiss();
        comparisonWorker.shutdownNow();
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override public void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (engine==null) return;
        out.putLong("sourceId",sourceId);
        out.putParcelable("source",source);
        out.putParcelable("crop",crop);
        out.putString("scope",scope.json());
        out.putBoolean("copies",onlyCopies);
        out.putLongArray("scroll",grid.scrollAnchor());
        if (importScope!=null) out.putString("import",importScope.json());
    }

    @Override protected void onFilesChanged() {
        updateCoverage();
        if (sourceId>0) loadPreview(); else search(true);
    }

    private void pick() {
        startActivityForResult(new Intent(this,ImageSearchPickerActivity.class),PICK);
    }

    @Override public void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (request==IMPORT_DINO || request==IMPORT_SSCD) {
            LibraryQuery requested=importScope;
            importScope=null;
            if (result==RESULT_OK && requested!=null && data!=null && data.getData()!=null)
                ImageSearchService.launch(this,requested,
                        request==IMPORT_DINO?ImageSearchModel.Kind.DINO:ImageSearchModel.Kind.SSCD,data.getData());
        } else if (request==PICK && result==RESULT_OK && data!=null) {
            long picked=data.getLongExtra(ImageSearchPickerActivity.IMAGE_ID,0);
            if (picked<=0) return;
            sourceId=picked;
            source=null;
            sourceMedia=null;
            crop=null;
            preview=null;
            results=new ArrayList<>();
            searchStatus=null;
            showPreview();
            render(null);
            loadPreview();
        }
    }

    private void loadPreview() {
        long id=sourceId;
        Uri external=source;
        if (id==0 && external==null) return;
        if (searchWork!=null) searchWork.cancel(true);
        ++generation;
        int request=++previewGeneration;
        worker.execute(()->{
            try {
                Models.MediaItem item=id>0?engine.index.media(id):null;
                if (id>0 && item==null) throw new IllegalStateException("查询图已移出普通图库");
                Uri uri=item==null?external:Uri.parse(item.uri);
                Bitmap image=ImageSearchPixels.decode(this,uri,640,null);
                runOnUiThread(()->{
                    if (request!=previewGeneration || isDestroyed()) { image.recycle(); return; }
                    preview=image;
                    source=uri;
                    sourceMedia=item;
                    showPreview();
                    search(true);
                });
            } catch (Exception error) {
                runOnUiThread(()->{
                    if (request!=previewGeneration || isDestroyed()) return;
                    preview=null;
                    sourceMedia=null;
                    showPreview();
                    results.clear();
                    searchStatus=SidecarManager.message(error);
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
        resetCrop.setVisibility(crop==null?View.GONE:View.VISIBLE);
        pickButton.setText(hasImage?"更换查询图":"从文件夹选图");
    }

    private void editCrop() {
        if (preview==null) return;
        ImageSearchPreview selector=new ImageSearchPreview(this);
        selector.setContentDescription("拖动框选查询区域");
        selector.setMinimumHeight(dp(Math.min(420,getResources().getConfiguration().screenHeightDp/2)));
        selector.show(preview,crop,true);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("框选区域").setView(selector)
                .setNegativeButton("取消",null).setPositiveButton("搜索此区域",null).create();
        dialog.setOnShowListener(ignored->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view->{
            RectF selected=selector.region();
            if (selected==null || selected.width()*preview.getWidth()<20 || selected.height()*preview.getHeight()<20
                    || Math.max(selected.width(),selected.height())<.055f) {
                Ui.toast(this,"选框太小，请扩大范围");
                return;
            }
            crop=selected;
            showPreview();
            dialog.dismiss();
            search(false);
        }));
        dialog.show();
    }

    private void chooseScope() {
        List<LibraryQuery> choices=new ArrayList<>();
        choices.add(new LibraryQuery());
        if (!"filter".equals(initialScope.mode)) {
            choices.add(initialScope);
        }
        long id=sourceId;
        worker.execute(()->{
            Models.MediaItem item=id==0?null:engine.index.media(id);
            if (item!=null) {
                LibraryQuery folder=new LibraryQuery();
                folder.mode="folder";
                folder.folder=item.volume+"|"+(item.relativePath.isEmpty()?"":FolderUtils.normalize(item.relativePath));
                if (choices.stream().noneMatch(choice->choice.json().equals(folder.json()))) choices.add(folder);
            }
            String[] names=new String[choices.size()];
            int selected=0;
            for (int i=0;i<names.length;i++) {
                names[i]=ImageSearchIndex.scopeLabel(engine.index.library,choices.get(i));
                if (scope.json().equals(choices.get(i).json())) selected=i;
            }
            int index=selected;
            runOnUiThread(()->{
                if (!active || isFinishing()) return;
                new AlertDialog.Builder(this).setTitle("搜索范围").setSingleChoiceItems(names,index,(dialog,which)->{
                    setScope(choices.get(which));
                    dialog.dismiss();
                    search(false);
                }).setNegativeButton("取消",null).show();
            });
        });
    }

    private void setScope(LibraryQuery query) {
        scope=query;
        lastReady=-1;
        wasIndexing=false;
        updateCoverage();
    }

    private void validateResults() {
        if (results.isEmpty()) return;
        List<ImageSearchEngine.Hit> displayed=results;
        LibraryQuery requested=scope;
        worker.execute(()->{
            try {
                List<Long> ids=new ArrayList<>();
                for (ImageSearchEngine.Hit hit:displayed) ids.add(hit.media().id);
                java.util.Map<Long,Models.MediaItem> current=new java.util.HashMap<>();
                for (Models.MediaItem media:engine.index.media(requested,ids)) current.put(media.id,media);
                List<ImageSearchEngine.Hit> valid=new ArrayList<>();
                for (ImageSearchEngine.Hit hit:displayed)
                    if (AutoTagStore.same(hit.media(),current.get(hit.media().id))) valid.add(hit);
                runOnUiThread(()->{
                    if (isDestroyed() || scope!=requested || displayed!=results || valid.size()==displayed.size()) return;
                    long[] anchor=grid.scrollAnchor();
                    results=valid;
                    render(anchor);
                });
            } catch (RuntimeException error) {
                runOnUiThread(()->{if (!isDestroyed() && scope==requested) search(true);});
            }
        });
    }

    private void updateCoverage() {
        LibraryQuery requested=scope;
        worker.execute(()->{
            try {
                ImageSearchIndex.Coverage count=engine.index.coverage(requested);
                ImageSearchModel.Kind missing=ImageSearchModel.missing(this);
                AutoTagStore.Scan task=new ModelTasks(engine.index.library).latest(ModelTasks.IMAGE_SEARCH,requested.json());
                String label=ImageSearchIndex.scopeLabel(engine.index.library,requested);
                runOnUiThread(()->{
                    if (requested!=scope || isDestroyed()) return;
                    boolean running=task!=null&&task.token.equals(ImageSearchService.liveToken);
                    boolean finished=!running&&(wasIndexing||lastReady>=0&&(lastReady!=count.ready()||needsModels&&missing==null));
                    wasIndexing=running;
                    needsModels=missing!=null;
                    lastReady=count.ready();
                    String scopeLabel=getString(R.string.image_search_scope,label);
                    scopeButton.setText(scopeLabel);
                    scopeButton.setTooltipText(scopeLabel);
                    scanButton.setText(running?"查看任务":needsModels?"准备模型":
                            task!=null&&ModelTasks.unfinished(task.state)?"继续扫描":"扫描剩余");
                    boolean canScan=running||count.total()>count.ready()||needsModels&&count.total()>0;
                    scanButton.setVisibility(canScan?View.VISIBLE:View.GONE);
                    scanButton.setEnabled(canScan);
                    String detail="已索引 "+count.ready()+" / "+count.total()+" 张";
                    if (running) detail+=task.preparing>=0?" · 准备模型 "+task.preparing+"%":" · 正在扫描";
                    else if (count.total()==0) detail+=" · 范围内暂无可搜索图片";
                    else if (task!=null&&"ERROR".equals(task.state)) detail+="\n"+task.message;
                    else if (missing!=null) detail+=" · 请准备 "+missing.label+" 模型";
                    else if (task!=null&&task.failed>0&&count.ready()<count.total()) detail+=" · "+task.failed+" 张未能处理，可重试";
                    else if (count.ready()==0) detail+=" · 此范围尚未扫描";
                    status.setText(detail);
                    if (finished && preview!=null) search(true);
                });
            } catch (Exception error) {
                runOnUiThread(()->{if (requested==scope&&!isDestroyed()) status.setText(
                        getString(R.string.image_search_index_error,SidecarManager.message(error)));});
            }
        });
    }

    private void scan() {
        if (ImageSearchService.running()) {
            startActivity(new Intent(this,ModelTasksActivity.class));
            return;
        }
        LibraryQuery requested=scope;
        prepareModel(this,requested,model->{
            importScope=requested;
            startActivityForResult(AssistActivity.importIntent(),model==ImageSearchModel.Kind.DINO?IMPORT_DINO:IMPORT_SSCD);
        });
    }

    public static void prepareModel(Activity activity,LibraryQuery scope,Consumer<ImageSearchModel.Kind> importModel) {
        ImageSearchModel.Kind missing=ImageSearchModel.missing(activity);
        if (missing==null) {
            ImageSearchService.launch(activity,scope,null,null);
            return;
        }
        AlertDialog.Builder prompt=new AlertDialog.Builder(activity).setTitle("准备图像搜索模型")
                .setNegativeButton("取消",null);
        if (missing==ImageSearchModel.Kind.SSCD) {
            String next=ImageSearchModel.Kind.DINO.installed(activity)?"导入后即可离线扫描和搜索。":
                    "导入后继续准备 DINOv2，即可离线扫描和搜索。";
            prompt.setMessage("请选择单独提供的 sscd-mixup-224.onnx（约 94 MiB）。"+next)
                    .setPositiveButton("导入 SSCD",(dialog,which)->importModel.accept(missing));
        } else {
            prompt.setMessage("SSCD 已就绪。下载或导入 DINOv2（约 23 MiB）后，即可离线扫描和搜索。")
                    .setPositiveButton("下载 DINOv2",(dialog,which)->ImageSearchService.launch(activity,scope,missing,null))
                    .setNeutralButton("导入 DINOv2",(dialog,which)->importModel.accept(missing));
        }
        prompt.show();
    }

    private void search(boolean keepAnchor) {
        if (searchWork!=null) searchWork.cancel(true);
        int request=++generation;
        Uri uri=source;
        long id=sourceId;
        LibraryQuery requested=scope;
        RectF selected=crop==null?null:new RectF(crop);
        long[] anchor=restoreAnchor!=null?restoreAnchor:keepAnchor?grid.scrollAnchor():null;
        boolean ready=uri!=null&&preview!=null;
        searchStatus=ready?"正在查找…":null;
        if (!keepAnchor) {
            results=new ArrayList<>();
            render(null);
        }
        updateSearchStatus();
        if (!ready) return;
        searchWork=worker.submit(()->{
            try {
                ImageSearchIndex.Coverage count=engine.index.coverage(requested);
                List<ImageSearchEngine.Hit> found=engine.search(uri,id,selected,requested,Thread.currentThread()::isInterrupted);
                runOnUiThread(()->{
                    if (request!=generation||isDestroyed()) return;
                    restoreAnchor=null;
                    results=found;
                    if (count.ready()==0&&count.total()>0) {
                        searchStatus=found.isEmpty()
                                ?(needsModels?"准备模型并扫描后即可搜索":"扫描后即可搜索此范围")
                                :"已匹配完全一致的图片 · 扫描后可搜更多相似图";
                    } else {
                        searchStatus=null;
                    }
                    render(anchor);
                });
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch (Exception error) {
                runOnUiThread(()->{
                    if (request!=generation||isDestroyed()) return;
                    searchStatus=getString(R.string.image_search_query_error,SidecarManager.message(error));
                    updateSearchStatus();
                });
            }
        });
    }

    private void switchTab(boolean copies) {
        onlyCopies=copies;
        render(null);
    }

    private void render(long[] anchor) {
        visible=new ArrayList<>();
        List<Models.MediaItem> items=new ArrayList<>();
        int copies=0;
        for (ImageSearchEngine.Hit result:results) {
            if (result.same()) copies++;
            if (onlyCopies&&!result.same()) continue;
            visible.add(result);
            items.add(result.media());
        }
        similarButton.setText(getString(R.string.image_search_similar,results.size()));
        copiesButton.setText(getString(R.string.image_search_copies,copies));
        similarButton.setSelected(!onlyCopies);
        copiesButton.setSelected(onlyCopies);
        styleButton(similarButton,onlyCopies?R.color.surface2:R.color.accent,onlyCopies?R.color.text:R.color.ink);
        styleButton(copiesButton,onlyCopies?R.color.accent:R.color.surface2,onlyCopies?R.color.ink:R.color.text);
        tabs.setVisibility(preview!=null?View.VISIBLE:View.GONE);
        grid.images.setItems(items);
        grid.restoreAnchor(anchor);
        updateSearchStatus();
    }

    private void updateSearchStatus() {
        String message=searchStatus;
        boolean narrowed=!ImageSearchVectorCache.isFullLibraryScope(scope);
        if (message==null&&preview!=null&&visible.isEmpty()) {
            if (results.isEmpty()) {
                message=narrowed?"当前范围内没有相似图片，可切换全库搜索":"没有相似图片";
            } else {
                message="未找到可确认的同图版本";
            }
        }
        resultsStatus.setText(message);
        resultsStatus.setVisibility(message==null?View.GONE:View.VISIBLE);
        boolean offerFullLibrary=narrowed&&preview!=null&&results.isEmpty()&&!"正在查找…".equals(searchStatus);
        expandScopeButton.setVisibility(offerFullLibrary?View.VISIBLE:View.GONE);
    }

    private void compare(int position) {
        if (!active||comparisonDialog!=null||position<0||position>=visible.size()) return;
        ImageSearchEngine.Hit hit=visible.get(position);
        Models.MediaItem media=hit.media();
        Uri uri=source;
        Uri resultUri=Uri.parse(media.uri);
        RectF selected=crop==null?null:new RectF(crop);
        LibraryQuery requested=scope;
        long[] ids=visible.stream().mapToLong(value->value.media().id).toArray();
        LinearLayout images=new LinearLayout(this);
        images.setBaselineAligned(false);
        ComparisonPane query=comparisonImage("查询图",comparisonDetails(sourceMedia,uri));
        ComparisonPane result=comparisonImage("图库图",comparisonDetails(media,resultUri));
        images.addView(query.root,new LinearLayout.LayoutParams(0,-2,1));
        images.addView(result.root,new LinearLayout.LayoutParams(0,-2,1));
        ScrollView body=new ScrollView(this);
        body.addView(images);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(hit.evidence()).setView(body)
                .setPositiveButton("打开大图",(d,w)->startActivity(
                        new Intent(this,ViewerActivity.class).putExtra("ids",ids).putExtra("index",position)
                                .putExtra("imageSearchScope",requested.json()))).create();
        dialog.setCanceledOnTouchOutside(true);
        comparisonDialog=dialog;
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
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
                if (comparisonDialog==dialog&&dialog.isShowing()) dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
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

    private record ComparisonPane(View root,ImageSearchPreview image,TextView status) {
        void show(Bitmap bitmap,VisualAlignment.Box area) {
            image.show(bitmap,area==null?null:new RectF(area.left(),area.top(),area.right(),area.bottom()),false);
            status.setVisibility(View.GONE);
        }
    }

    private static String comparisonDetails(Models.MediaItem media,Uri uri) {
        if (media==null) {
            String file=uri!=null&&"file".equals(uri.getScheme())?uri.getPath():null;
            return TextUtils.isEmpty(file)?"路径不可用":file;
        }
        String path=media.path;
        if (TextUtils.isEmpty(path)) {
            path=TextUtils.isEmpty(media.volume)?MediaAdapter.shortPath(media)
                    :StoragePaths.media(media.volume,media.relativePath,media.name);
        }
        return media.width>0&&media.height>0?path+"\n"+media.width+" × "+media.height:path;
    }

    private ComparisonPane comparisonImage(String label,String details) {
        LinearLayout column=TagUi.column(this);
        column.addView(SettingsUi.section(this,label));
        ImageSearchPreview image=new ImageSearchPreview(this);
        image.setContentDescription(label);
        FrameLayout frame=new FrameLayout(this);
        frame.addView(image,new FrameLayout.LayoutParams(-1,-1));
        TextView loading=SettingsUi.note(this,"正在加载预览…");
        loading.setGravity(android.view.Gravity.CENTER);
        frame.addView(loading,new FrameLayout.LayoutParams(-1,-1));
        column.addView(frame,new LinearLayout.LayoutParams(-1,dp(184)));
        TextView caption=SettingsUi.note(this,details);
        caption.setPadding(dp(10),dp(8),dp(10),dp(8));
        column.addView(caption,new LinearLayout.LayoutParams(-1,-2));
        return new ComparisonPane(column,image,loading);
    }
}
