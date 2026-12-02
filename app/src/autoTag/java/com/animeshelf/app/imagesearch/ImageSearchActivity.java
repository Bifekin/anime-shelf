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
import com.animeshelf.app.BaseGalleryActivity;
import com.animeshelf.app.BuildConfig;
import com.animeshelf.app.FolderUtils;
import com.animeshelf.app.GalleryActivity;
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
import com.animeshelf.app.ToolbarIcons;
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
    private ImageButton moreButton;
    private Button pickButton,indexButton,resetCrop,scopeButton,scanButton,similarButton,copiesButton,expandScopeButton;
    private ImageSearchEngine.SimilarityLevel similarity;
    private String scopeLabel,scanAction,indexDetail;
    private long comparisonId,restoreComparisonId;
    private TextView resultsStatus;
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
        String savedLevel=getSharedPreferences("imageSearch",0).getString("similarity","MEDIUM");
        similarity=ImageSearchEngine.SimilarityLevel.MEDIUM;
        for (ImageSearchEngine.SimilarityLevel level:ImageSearchEngine.SimilarityLevel.values())
            if (level.name().equals(savedLevel)) similarity=level;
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
            restoreComparisonId=saved.getLong("comparisonId");
            restoreAnchor=saved.getLongArray("scroll");
            if (saved.containsKey("import")) importScope=LibraryQuery.parse(saved.getString("import"));
        }
        LinearLayout root=TagUi.column(this);
        root.setFitsSystemWindows(true);
        LinearLayout bar=SettingsUi.toolbar(this,"以图搜图");
        scopeLabel=getString(R.string.image_search_choose_scope);
        indexDetail="正在读取索引";
        indexButton=Ui.button(this,getString(R.string.image_search_index));
        indexButton.setTextColor(Color.WHITE);
        indexButton.setMaxWidth(dp(140));
        indexButton.setSingleLine(true);
        indexButton.setEllipsize(TextUtils.TruncateAt.END);
        indexButton.setOnClickListener(v->showIndexDetails());
        bar.addView(indexButton,new LinearLayout.LayoutParams(-2,dp(48)));
        moreButton=ToolbarIcons.button(this,"more",getString(R.string.viewer_more_options),this::showMenu);
        moreButton.setImageDrawable(new ToolbarIcons.Icon("more",Color.WHITE));
        bar.addView(moreButton,new LinearLayout.LayoutParams(dp(48),-1));
        root.addView(bar);

        LinearLayout queryRow=new LinearLayout(this);
        queryRow.setGravity(Gravity.CENTER_VERTICAL);
        queryRow.setPadding(dp(10),dp(8),dp(10),dp(8));
        Ui.bg(queryRow,getColor(R.color.surface),12);
        queryPreview=new ImageSearchPreview(this);
        queryPreview.setContentDescription(getString(R.string.image_search_open_original));
        queryPreview.setOnClickListener(v->openOriginal(sourceId,scope));
        queryPreview.setFocusable(true);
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
        scopeButton=addButton(controls,getString(R.string.image_search_choose_scope),this::chooseScope);
        scanButton=addButton(controls,"扫描剩余",this::scan);
        scanButton.setVisibility(View.GONE);
        root.addView(controls);

        tabs=new LinearLayout(this);
        tabs.setPadding(dp(12),dp(6),dp(12),dp(6));
        similarButton=addTabButton(tabs,"相似图片",()->switchTab(false),()->openResultsInGallery(false));
        copiesButton=addTabButton(tabs,"同图版本",()->switchTab(true),()->openResultsInGallery(true));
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
        button.setPadding(dp(4),0,dp(4),0);
        if (row.getChildCount()>0) {
            View previous=row.getChildAt(row.getChildCount()-1);
            LinearLayout.LayoutParams params=(LinearLayout.LayoutParams)previous.getLayoutParams();
            params.setMarginEnd(dp(6));
            previous.setLayoutParams(params);
        }
        row.addView(button,new LinearLayout.LayoutParams(0,-2,1));
        return button;
    }

    private Button addTabButton(LinearLayout row,String label,Runnable action,Runnable longPressAction) {
        Button button=addButton(row,label,action);
        button.setTooltipText(getString(R.string.image_search_tab_long_press_hint));
        button.setOnLongClickListener(view->{
            longPressAction.run();
            return true;
        });
        return button;
    }

    public PopupMenu showMenu() {
        PopupMenu menu=new PopupMenu(this,moreButton);
        menu.getMenu().add(0,2,0,R.string.image_search_similarity).setOnMenuItemClickListener(item->{
            chooseSimilarity();
            return true;
        });
        var display=getSharedPreferences("display",0);
        menu.getMenu().add(0,1,0,getString(R.string.image_search_show_filenames))
                .setCheckable(true)
                .setChecked(display.getBoolean("showFilenames",false))
                .setOnMenuItemClickListener(item->{
                    display.edit().putBoolean("showFilenames",!item.isChecked()).apply();
                    grid.refreshPresentation();
                    return true;
                });
        menu.show();
        return menu;
    }

    private void openResultsInGallery(boolean copiesOnly) {
        if (!active||isFinishing()||isDestroyed()) return;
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
                    if (!active||isFinishing()||isDestroyed()) return;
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

    @Override protected void onStart() {
        super.onStart();
        if (engine==null) return;
        active=true;
        IntentFilter filter=new IntentFilter(getPackageName()+ModelTasks.CHANGED);
        if (Build.VERSION.SDK_INT>=33) registerReceiver(changes,filter,Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(changes,filter);
        updateCoverage();
        validateResults();
        restoreComparison();
        grid.refreshPresentation();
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
        out.putLong("comparisonId",comparisonDialog!=null&&comparisonDialog.isShowing()?comparisonId:restoreComparisonId);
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
        selector.setContentDescription(getString(R.string.image_crop_hint));
        selector.setMinimumHeight(dp(Math.min(420,getResources().getConfiguration().screenHeightDp/2)));
        selector.show(preview,crop,true);
        LinearLayout content=TagUi.column(this);
        content.addView(selector,new LinearLayout.LayoutParams(-1,0,1));
        content.setMinimumHeight(selector.getMinimumHeight());
        content.addView(SettingsUi.note(this,getString(R.string.image_crop_hint)));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("框选区域").setView(content)
                .setNeutralButton(R.string.image_crop_redraw,null)
                .setNegativeButton("取消",null).setPositiveButton("搜索此区域",null).create();
        dialog.setOnShowListener(ignored->{
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->selector.show(preview,null,true));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view->{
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
            });
        });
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
                    scopeLabel=getString(R.string.image_search_scope,label);
                    boolean canScan=running||count.total()>count.ready()||needsModels&&count.total()>0;
                    scanAction=!canScan?null:running?"查看任务":needsModels?"准备模型":
                            task!=null&&ModelTasks.unfinished(task.state)?"继续扫描":"扫描剩余";
                    String detail="已索引 "+count.ready()+" / "+count.total()+" 张";
                    if (running) detail+=task.preparing>=0?" · 准备模型 "+task.preparing+"%":" · 正在扫描";
                    else if (count.total()==0) detail+=" · 范围内暂无可搜索图片";
                    else if (task!=null&&"ERROR".equals(task.state)) detail+="\n"+task.message;
                    else if (missing!=null) detail+=" · 请准备 "+missing.label+" 模型";
                    else if (task!=null&&task.failed>0&&count.ready()<count.total()) detail+=" · "+task.failed+" 张未能处理，可重试";
                    else if (count.ready()==0) detail+=" · 此范围尚未扫描";
                    scopeButton.setTooltipText(scopeLabel);
                    scanButton.setVisibility(canScan?View.VISIBLE:View.GONE);
                    if (canScan) scanButton.setText(scanAction);
                    indexDetail=detail;
                    indexButton.setText(getString(R.string.image_search_index_count,count.ready(),count.total()));
                    indexButton.setContentDescription(scopeLabel+" · "+detail);
                    if (finished && preview!=null) search(true);
                });
            } catch (Exception error) {
                runOnUiThread(()->{
                    if (requested!=scope||isDestroyed()) return;
                    scanAction=null;
                    scanButton.setVisibility(View.GONE);
                    indexDetail=getString(R.string.image_search_index_error,SidecarManager.message(error));
                    indexButton.setText(getString(R.string.image_search_index));
                    indexButton.setContentDescription(indexDetail);
                });
            }
        });
    }

    private void showIndexDetails() {
        AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle(scopeLabel).setMessage(indexDetail)
                .setNegativeButton(android.R.string.cancel,null);
        if (scanAction!=null) dialog.setPositiveButton(scanAction,(d,w)->scan());
        dialog.show();
    }

    private void chooseSimilarity() {
        ImageSearchEngine.SimilarityLevel[] levels=ImageSearchEngine.SimilarityLevel.values();
        new AlertDialog.Builder(this).setTitle(R.string.image_search_similarity)
                .setSingleChoiceItems(R.array.image_search_similarity_levels,similarity.ordinal(),(dialog,which)->{
                    dialog.dismiss();
                    if (similarity==levels[which]) return;
                    similarity=levels[which];
                    getSharedPreferences("imageSearch",0).edit().putString("similarity",similarity.name()).apply();
                    search(false);
                }).setNegativeButton(android.R.string.cancel,null).show();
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
        ImageSearchEngine.SimilarityLevel level=similarity;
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
                List<ImageSearchEngine.Hit> found=engine.search(uri,id,selected,requested,level,Thread.currentThread()::isInterrupted);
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
                    restoreComparison();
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

    private void restoreComparison() {
        if (restoreComparisonId==0||!active||preview==null||searchWork==null||"正在查找…".equals(searchStatus)) return;
        long id=restoreComparisonId;
        restoreComparisonId=0;
        for (int i=0;i<visible.size();i++) {
            if (visible.get(i).media().id==id) { compare(i); return; }
        }
    }

    private void openOriginal(long mediaId,LibraryQuery requested) {
        if (mediaId<=0) {
            Ui.toast(this,getString(R.string.image_search_query_not_in_library));
            return;
        }
        startActivity(new Intent(this,ViewerActivity.class)
                .putExtra("ids",new long[]{mediaId})
                .putExtra("index",0)
                .putExtra("imageSearchScope",requested.json()));
    }

    private void compare(int position) {
        if (!active||comparisonDialog!=null||position<0||position>=visible.size()) return;
        ImageSearchEngine.Hit hit=visible.get(position);
        Models.MediaItem media=hit.media();
        Uri uri=source;
        Uri resultUri=Uri.parse(media.uri);
        long queryMediaId=sourceId;
        RectF selected=crop==null?null:new RectF(crop);
        LibraryQuery requested=scope;
        long[] ids=visible.stream().mapToLong(value->value.media().id).toArray();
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

        TextView tapHint=Ui.muted(this,getString(R.string.image_search_tap_to_open));
        tapHint.setTextSize(12);
        tapHint.setTextColor(getColor(R.color.settings_secondary));
        tapHint.setGravity(Gravity.CENTER);
        tapHint.setPadding(dp(12),dp(8),dp(12),dp(8));
        content.addView(tapHint,new LinearLayout.LayoutParams(-1,-2));

        String queryPath=comparisonPath(sourceMedia,uri);
        String resultPath=comparisonPath(media,resultUri);
        boolean dimsDiffer=sourceMedia!=null&&media!=null
                &&sourceMedia.width>0&&sourceMedia.height>0&&media.width>0&&media.height>0
                &&(sourceMedia.width!=media.width||sourceMedia.height!=media.height);
        LinearLayout pathCard=TagUi.column(this);
        GradientDrawable cardBg=new GradientDrawable();
        cardBg.setColor(getColor(R.color.surface));
        cardBg.setCornerRadius(dp(12));
        cardBg.setStroke(dp(1),getColor(R.color.line));
        pathCard.setBackground(cardBg);
        pathCard.addView(comparisonPathRow("查询图",queryPath,resultPath,comparisonMeta(sourceMedia),queryColor,dimsDiffer),
                new LinearLayout.LayoutParams(-1,-2));
        SettingsUi.divider(pathCard);
        pathCard.addView(comparisonPathRow("图库图",resultPath,queryPath,comparisonMeta(media),resultColor,dimsDiffer),
                new LinearLayout.LayoutParams(-1,-2));
        LinearLayout.LayoutParams cardParams=new LinearLayout.LayoutParams(-1,-2);
        cardParams.setMargins(dp(12),0,dp(12),dp(12));
        content.addView(pathCard,cardParams);

        ScrollView body=new ScrollView(this);
        body.addView(content);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(hit.evidence()).setView(body).create();
        dialog.setCanceledOnTouchOutside(true);
        comparisonDialog=dialog;
        comparisonId=media.id;

        query.frame.setOnClickListener(v->openOriginal(queryMediaId,requested));
        result.frame.setEnabled(false);
        result.frame.setOnClickListener(v->{
            startActivity(new Intent(this,ViewerActivity.class)
                    .putExtra("ids",ids)
                    .putExtra("index",position)
                    .putExtra("imageSearchScope",requested.json()));
        });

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

    private static String comparisonMeta(Models.MediaItem media) {
        if (media==null) return "";
        String dims=media.width>0&&media.height>0?media.width+" × "+media.height:"";
        String bytes=media.size>0?Ui.size(media.size):"";
        if (!dims.isEmpty()&&!bytes.isEmpty()) return dims+" · "+bytes;
        return !dims.isEmpty()?dims:bytes;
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

    private LinearLayout comparisonPathRow(String label,String path,String otherPath,String meta,int accentColor,boolean highlightMeta) {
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
        if (!meta.isEmpty()) {
            TextView metaView=Ui.muted(this,meta);
            metaView.setTextSize(11.5f);
            metaView.setTextColor(highlightMeta?accentColor:getColor(R.color.settings_secondary));
            if (highlightMeta) metaView.setTypeface(Typeface.DEFAULT_BOLD);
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
