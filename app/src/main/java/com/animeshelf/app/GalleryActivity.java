package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.animeshelf.app.grid.MediaRecyclerView;
import com.animeshelf.app.rename.BatchRenameActivity;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

public class GalleryActivity extends BaseGalleryActivity {
    public static final String EXTRA_ORIGINAL_ID="imageSearchOriginalId";
    static final String NESTED_FOLDER="nestedFolder";

    FolderSelection folderSelection;private String[] savedFolderSelection;AlbumSelection albumSelection;private long[] savedAlbumSelection;
    private MediaBrowseUi browseUi;
    FolderBreadcrumb breadcrumb;private String filename="";private boolean filterExpanded;
    private AppDatabase db;
    private MediaAdapter adapter;
    private MediaRecyclerView grid;
    private SelectionDrag drag;
    private LinearLayout empty;
    private LinearLayout selectionBar;
    private TextView selCount;
    private Button selectBtn;
    private String mode = "filter";
    private long id;
    private long originalMediaId;
    private String titleText = "照片";
    private String ruleJson;
    private String folderPath;
    private boolean restoreFolderPosition=true,firstResume=true;
    private PagedGrid.Position masonryAnchor;
    private boolean nestedFolder;
    private String filter = "all";
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private SidecarManager sidecar;
    private PagedGrid pager;private LinearLayout selectionTop;
    private volatile int childrenGeneration;
    private boolean childrenStopped;
    private Long guardedEpoch;
    private boolean insightsResumed,insightsVerified;
    private boolean insights(){return LibraryInsights.MODE.equals(mode);}
    private final AtomicReference<Runnable> nextChildRead=new AtomicReference<>();
    private String childrenFolder;
    private boolean checkingDuplicates,readingDuplicateCache;
    private int unreadableDuplicates;
    private boolean lastShowGroupHeaders=true;
    private boolean showHidden = com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp();

    @Override protected boolean allowsAutoScan(){return !insights()&&super.allowsAutoScan();}

    @Override boolean browsingPage(){
        // A search result opened by long press stays a browser, including filtered results.
        if(managing()||"globalSearch".equals(mode))return true;
        return switch(mode){
            case "modelRecommendations","similarImages","similarClusters","duplicate","duplicates" -> false;
            case "filter" -> !managementFilter(filter);
            default -> true;
        };
    }

    // The dedicated hidden query works even while normal gallery pages hide private media.
    @Override protected boolean themeArtRestricted(){
        return super.themeArtRestricted() || "hidden".equals(filter)
                || (pager!=null && pager.query!=null && "hidden".equals(pager.query.filter))
                || (sessionView!=null && "hidden".equals(sessionView.filter));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Ui.prepare(this);
        super.onCreate(savedInstanceState);
        db = AppDatabase.get(this);
        sidecar = new SidecarManager(this, db);
        setContentView(R.layout.activity_gallery);
        if(savedInstanceState!=null)savedFolderSelection=savedInstanceState.getStringArray("folderSelection");
        if(savedInstanceState!=null)savedAlbumSelection=savedInstanceState.getLongArray("albumSelection");
        Ui.blueChrome(this,((ViewGroup)findViewById(android.R.id.content)).getChildAt(0));
        mode = getIntent().getStringExtra("mode");
        id = getIntent().getLongExtra("id", 0);
        titleText = getIntent().getStringExtra("title");
        ruleJson = getIntent().getStringExtra("rule");
        folderPath = getIntent().getStringExtra("folderPath");
        filter = getIntent().getStringExtra("filter");
        if (filter == null) filter = "all";
        if (mode == null) mode = "filter";

        Button backBtn = findViewById(R.id.btnBack);
        Ui.setVectorIcon(backBtn, R.drawable.ic_nav_back);
        backBtn.setOnClickListener(v -> onBackPressed());
        TextView title = findViewById(R.id.title);
        title.setAccessibilityHeading(true);
        if (titleText != null) title.setText(titleText);
        MarqueeTitleUi.enable(title);

        grid = findViewById(R.id.grid);
        grid.recyclerAdapter().setShowInlineStackOutline(DisplayOptions.showInlineStackOutline(this));
        originalMediaId = getIntent().getLongExtra(EXTRA_ORIGINAL_ID,0);
        grid.recyclerAdapter().setOriginalMediaId(originalMediaId);
        empty = findViewById(R.id.empty);
        for(int i=0;i<empty.getChildCount();i++){
            if(empty.getChildAt(i) instanceof TextView label)Ui.themeText(label,android.graphics.Color.TRANSPARENT);
        }
        selectionBar = findViewById(R.id.selectionBar);
        selCount = findViewById(R.id.selCount);
        selectBtn = findViewById(R.id.btnSelect);
        Ui.setVectorIcon(selectBtn, R.drawable.ic_nav_more);

        adapter = new MediaAdapter(this);
        grid.setMediaAdapter(adapter);
        grid.setOnMediaClickListener(position -> {
            if (adapter.isSelectionMode()) {
                adapter.toggleFromTap(adapter.getItem(position).id);drag.tapped(position);
                updateSelection();
            } else {
                openViewer(position);
            }
        });
        drag=new SelectionDrag(grid,adapter,this::updateSelection);
        drag.bindContextMenu(this::load);
        ((PullScanLayout)grid.getParent()).bind(this,grid,()->adapter.isSelectionMode()
                ||(folderSelection!=null&&folderSelection.active())||(albumSelection!=null&&albumSelection.active()));

        LibraryQuery original=LibraryQuery.parse(getIntent().getStringExtra("query"));
        if(managing()||LibraryInsights.MODE.equals(original.mode)){
            sessionView=LibraryQuery.parse(original.json());
            restoreInline=getIntent().getBooleanExtra("searchInline",false);
        }
        if(savedInstanceState!=null){
            if(savedInstanceState.containsKey("sessionView")){
                sessionView=LibraryQuery.parse(savedInstanceState.getString("sessionView"));
                overrideView=!managing();
            }
            if(managing()){
                restoreInline=savedInstanceState.getBoolean("sessionInline");
                restoredSelection=savedInstanceState.getLongArray("sessionSelection");
                restoredToken=savedInstanceState.getString("sessionToken");
                long[] ids=savedInstanceState.getLongArray("sessionAnchor");
                if(ids!=null)restoredAnchor=new PagedGrid.Position(ids,savedInstanceState.getInt("sessionIndex"),-1,
                        savedInstanceState.getInt("sessionOffset"),savedInstanceState.getLong("sessionStack"),savedInstanceState.getInt("sessionHeight"));
                if(savedInstanceState.getBoolean("entered"))getIntent().removeExtra("searchPick");
            }
        }
        if(getIntent().hasExtra("query")){mode=original.mode;id=original.id;folderPath=original.folder;ruleJson=original.rule;filter=original.filter;}
        if(PictureBookmarks.FILTER.equals(filter)||insights()){
            long now=FileJobs.epoch(this);
            guardedEpoch=savedInstanceState==null
                    ?(insights()?getIntent().getLongExtra("reviewEpoch",now):now)
                    :savedInstanceState.getLong("bookmarkEpoch",now);
            if(insights()&&!guardedLibraryCurrent())return;
        }
        // Browsing search results must keep the session's selection, order and restore token.
        // Dedicated management screens and hidden media retain their regular layout.
        grid.setMasonrySupported(browsingPage() && !"hidden".equals(filter) && !"trash".equals(filter));
        if(!managing() && grid.isMasonry() && savedInstanceState!=null){
            long[] ids=savedInstanceState.getLongArray("masonryIds");
            if(ids!=null)masonryAnchor=new PagedGrid.Position(ids,savedInstanceState.getInt("masonryIndex"),
                    savedInstanceState.getInt("masonryPrefix",-1),savedInstanceState.getInt("masonryOffset"),
                    savedInstanceState.getLong("masonryStack"),savedInstanceState.getInt("masonryHeight"));
        }
        grid.setAdaptiveThumbnails(browsingPage() && !"hidden".equals(filter) && !"trash".equals(filter));
        if("hidden".equals(filter))com.animeshelf.app.hidden.HiddenRecovery.request(db,()->runOnUiThread(()->{
            if(!isFinishing()&&!isDestroyed()&&pager!=null)load();
        }));
        MediaBrowseUi.saveAction(this,"pending".equals(filter));
        filename=savedInstanceState==null?original.filename:savedInstanceState.getString("filename",original.filename);
        filterExpanded=savedInstanceState==null?!filename.isEmpty():savedInstanceState.getBoolean("filterExpanded",false);
        browseUi=new MediaBrowseUi(this,title,findViewById(R.id.btnSearch),filename,filterExpanded,value->{
            if(filename.isEmpty()&&!value.isEmpty())saveFolderPosition();
            if(!filename.isEmpty()&&value.isEmpty())restoreFolderPosition=true;
            filename=value;load();
        });
        selectBtn.setOnClickListener(v->viewMenu());
        android.widget.ImageButton sort=findViewById(R.id.btnSort);sort.setImageDrawable(new ToolbarIcons.Icon("sort",android.graphics.Color.WHITE));ActionStyle.icon(sort);ActionStyle.icon(findViewById(R.id.btnSearch));sort.setOnClickListener(v->{
            if(managing()||insights()){
                if(pager==null||!pager.ready()){Ui.toast(this,"正在准备管理结果");return;}
                new SessionSort(this,pager.activeQuery(),this::sortSession,insights()?null:this::editCustomOrder);
            }else DisplayOptions.show(this,v,browseQuery(),pager!=null&&pager.ready()?pager.activeQuery():null,()->{
                if("smart".equals(mode)){
                    sessionView=browseQuery();DisplayOptions.applyMedia(this,sessionView);
                    sessionView.foldStacks=true;overrideView=true;
                }
                load();
            });
        });getWindow().setStatusBarColor(GalleryPalette.toolbar(this));

        findViewById(R.id.btnAddAlbum).setOnClickListener(v -> StackUi.withScope(this,adapter.getSelectedList(),pager.query,this::addToAlbum));
        findViewById(R.id.btnTag).setOnClickListener(v -> StackUi.withScope(this,adapter.getSelectedList(),pager.query,this::tagMedia));
        findViewById(R.id.btnDelete).setOnClickListener(v -> StackUi.withScope(this,adapter.getSelectedList(),pager.query,this::deleteMedia));
        findViewById(R.id.btnCancel).setOnClickListener(v -> {
            adapter.setSelectionMode(false);
            Ui.setVectorIcon(selectBtn, R.drawable.ic_nav_more);
            updateSelection();
        });

        selectionBar.removeAllViews();selectionBar.setPadding(0,0,0,0);selectionBar.setBackground(null);selectionBar.addView(SelectionUi.bar(this,()->adapter.getSelectedList(),()->pager.query,this::load),new LinearLayout.LayoutParams(-2,-2));
        selectionTop=SelectionUi.top(this,()->adapter.getSelectedList(),()->pager.query,"trash".equals(filter));((ViewGroup)TitleCountLayout.toolbarOf(title)).addView(selectionTop);
        View.OnClickListener toggleAll=v->{if(adapter.isSelectionMode()&&pager!=null&&(!insights()||insightsVerified))pager.toggleAll();};
        title.setOnClickListener(toggleAll);
        View titleContainer=findViewById(R.id.titleContainer);
        if(titleContainer!=null)titleContainer.setOnClickListener(toggleAll);
        nestedFolder="folder".equals(mode)&&getIntent().getBooleanExtra(NESTED_FOLDER,
                getIntent().getBooleanExtra("disableCategoryCover",false));
        if(nestedFolder){breadcrumb=new FolderBreadcrumb(this,this::navigateFolder);if(savedInstanceState!=null){java.util.ArrayList<String> trail=savedInstanceState.getStringArrayList("folderTrail");if(trail!=null)breadcrumb.trail.addAll(trail);}LinearLayout root=(LinearLayout)((ViewGroup)findViewById(android.R.id.content)).getChildAt(0);root.addView(breadcrumb,root.getChildCount());breadcrumb.show(folderPath);}
        lastShowGroupHeaders=DisplayOptions.showGroupHeaders(this);
        showChildren();
        grid.setOnGroupLongClickListener((groupKey,headerView)->{
            if(pager==null||!pager.ready())return;
            Haptics.perform(headerView,android.view.HapticFeedbackConstants.LONG_PRESS);
            pager.selectGroup(groupKey,this::updateSelection);
        });
        if(duplicateResults())openDuplicateResults();
        else load();
        if(pager!=null)pager.restoreFilenameAnchor(savedInstanceState);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if(!guardedLibraryCurrent())return;
        insightsResumed=insights();
        if(grid!=null){
            grid.refreshPresentation();
            grid.recyclerAdapter().setShowInlineStackOutline(DisplayOptions.showInlineStackOutline(this));
        }
        StartupView.gallery(this,browseQuery(),titleText,nestedFolder);
        View rootView=((ViewGroup)findViewById(android.R.id.content)).getChildAt(0);
        if(rootView instanceof ViewGroup)FileTaskBanner.refresh(this,(ViewGroup)rootView,1);
        boolean showHeaders=DisplayOptions.showGroupHeaders(this);
        boolean headerPrefChanged=showHeaders!=lastShowGroupHeaders;
        lastShowGroupHeaders=showHeaders;
        if(!firstResume){
            if(pager!=null)pager.onGalleryResume();
            refreshGallery(headerPrefChanged&&!duplicateResults());
        }
        firstResume=false;
    }
    @Override protected void clearSubmittedSelection(java.util.Set<Long> ids){
        if(adapter!=null&&adapter.removeSubmittedSelection(ids))updateSelection();
    }
    void completeFileSelection(){if(adapter!=null){adapter.setSelectionMode(false);updateSelection();}}
    @Override protected void onFilesChanged(){
        if(insights())concealResults();
        View rootView=((ViewGroup)findViewById(android.R.id.content)).getChildAt(0);
        if(rootView instanceof ViewGroup)FileTaskBanner.refresh(this,(ViewGroup)rootView,1);
        refreshGallery(false);
    }
    @Override protected void onModelStateChanged() {
        if (pager != null && !duplicateResults()) pager.refreshAt(pager.position());
    }

    void originChanged(){
        if("smart".equals(mode)&&pager!=null)
            OriginUi.refreshIfAffected(this,browseQuery(),()->pager.refreshVisible(grid));
    }
    private void refreshGallery(boolean reloadOptions){
        if(adapter==null)return;
        PagedGrid.Position anchor=pager==null?null:pager.position();
        boolean visibility = com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp();
        boolean hideNow = showHidden && !visibility && (PictureBookmarks.FILTER.equals(filter) || "smart".equals(mode) || "album".equals(mode) || nestedFolder);
        showHidden = visibility;
        if(hideNow)grid.setPrefix(null);
        if(reloadOptions&&!hideNow){
            if(nestedFolder||"album".equals(mode)||"smart".equals(mode))showChildren();
            load();
            return;
        }
        showChildren();
        if(pager!=null){
            if(managing())pager.reorder(effectiveQuery());
            else if("smart".equals(mode)){
                LibraryQuery visible=effectiveQuery();
                if(hideNow)pager.load(visible,anchor);
                else pager.reorder(visible);
            }else if(hideNow)pager.load(effectiveQuery(),anchor);
            else pager.refreshAt(anchor);
        }else load();
    }
    @Override String pullScanFolder(){return "folder".equals(mode)?folderPath:null;}

    void navigateFolder(String path){
        if(java.util.Objects.equals(folderPath,path))return;
        saveFolderPosition();
        restoreFolderPosition=true;
        folderPath=path;
        filename="";
        adapter.setSelectionMode(false);
        LibraryQuery query=new LibraryQuery();
        query.mode="folder";
        query.folder=path;
        int separator=path.indexOf('|');
        String volume=separator<0?"primary":path.substring(0,separator);
        titleText=path.substring(Math.max(path.lastIndexOf('/'),separator)+1);
        if(titleText.isEmpty())titleText="primary".equalsIgnoreCase(volume)?"内部存储":"存储卡 "+volume;
        getIntent().putExtra("query",query.json()).putExtra("folderPath",path).putExtra("title",titleText);
        if(breadcrumb!=null)breadcrumb.show(path);
        StartupView.gallery(this,browseQuery(),titleText,nestedFolder);
        showChildren();
        if(browseUi!=null&&browseUi.input.length()>0)browseUi.input.setText("");
        else load();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(result!=RESULT_OK)return;
        if(request==93){
            if(managing()){
                LibraryQuery view=LibraryQuery.parse(pager.activeQuery().json());
                view.sort="custom";view.ascending=true;view.grouping="none";sortSession(view);
            }else{
                if("smart".equals(mode)){
                    sessionView=browseQuery();
                    DisplayOptions.applyMedia(this,sessionView);
                    sessionView.foldStacks=true;
                    overrideView=true;
                }
                adapter.setSelectionMode(false);
                load();
            }
        }else if(request==BatchRenameActivity.REQUEST)completeFileSelection();
    }
    private void editCustomOrder(){
        LibraryQuery scope=LibraryQuery.parse(pager.activeQuery().json());
        if(managing())scope.foldStacks=false;
        CustomOrder.show(this,scope,java.util.Collections.emptyList(),this::load);
    }
    void sortSession(LibraryQuery view){
        if(!managing()&&!insights())return;
        SessionSort.copyView(view,sessionView);
        pager.reorder(effectiveQuery());
    }
    @Override protected void onStart(){
        childrenStopped=false;
        super.onStart();
    }
    private boolean guardedLibraryCurrent(){
        if(guardedEpoch==null||guardedEpoch.equals(db.cachedFileEpoch()))return true;
        grid.setVisibility(View.INVISIBLE);
        finish();
        return false;
    }

    @Override void onThemePrivacyChanged(){
        super.onThemePrivacyChanged();
        if(guardedEpoch!=null&&!childrenStopped&&pager!=null&&guardedLibraryCurrent()){
            if(insights()&&com.animeshelf.app.security.AppLockManager.needsUnlock(this)){
                concealResults();
                return;
            }
            if(showHidden!=com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp()){
                if(insights())concealResults();
                refreshGallery(false);
            }
        }
    }

    private void concealResults(){
        if(insights()){
            insightsVerified=false;
            TextView heading=findViewById(R.id.title);
            heading.setText(titleText);
            heading.setContentDescription(null);
            TextView total=findViewById(R.id.titleCount);
            if(total!=null){total.setText("");total.setVisibility(View.GONE);}
            selectBtn.setEnabled(false);
            findViewById(R.id.btnSort).setEnabled(false);
        }
        if(guardedEpoch!=null)((TextView)findViewById(R.id.subtitle)).setText("");
        grid.setVisibility(View.INVISIBLE);
        if(selectionBar!=null)selectionBar.setVisibility(View.GONE);
        if(selectionTop!=null)selectionTop.setVisibility(View.GONE);
    }

    @Override protected void onStop(){
        if((guardedEpoch!=null||managing()&&sessionView!=null&&FeatureSearch.fixed(sessionView))&&grid!=null)
            concealResults();
        childrenStopped=true;
        childrenGeneration++;
        nextChildRead.set(null);
        super.onStop();
    }

    // Keep only the latest request while the shared interaction worker is busy.
    private void readChildren(int token,Runnable read){
        if(nextChildRead.getAndSet(()->{
            if(token==childrenGeneration&&!isDestroyed()&&!isFinishing())read.run();
        })!=null)return;
        TaskUi.interactionWorker.execute(()->{
            Runnable latest=nextChildRead.getAndSet(null);
            if(latest!=null)latest.run();
        });
    }

    private void showChildren() {
        if(childrenStopped)return;
        int token=++childrenGeneration;findViewById(R.id.childScroll).setVisibility(View.GONE);
        ((LinearLayout)findViewById(R.id.childRow)).removeAllViews();
        if("folder".equals(mode)){
            if(!nestedFolder){grid.setPrefix(null);return;}
            loadChildFolders(token);
            return;
        }
        if((!"album".equals(mode)&&!"smart".equals(mode))||id<=0){grid.setPrefix(null);return;}
        readChildren(token,()->{
            try{
                List<Models.Album> children=db.getChildAlbumDefinitions(id);
                if(token!=childrenGeneration)return;
                CategoryOrder.albums(this,children);
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing()||token!=childrenGeneration)return;
                    applyChildAlbums(children);
                    refreshChildAlbumsAsync(token,children);
                });
            }catch(Exception e){
                runOnUiThread(()->{if(!isDestroyed()&&token==childrenGeneration)Ui.toast(this,SidecarManager.message(e));});
            }
        });
    }

    private void applyChildAlbums(List<Models.Album> children){
        long[] anchor=grid.scrollAnchor();
        if(albumSelection!=null)albumSelection.rows(children);
        grid.setPrefix(children.isEmpty()?null:new AlbumPrefix(this,grid,children,this::showChildren));
        grid.restoreAnchor(anchor);
        int count=pager==null?0:pager.total;
        empty.setVisibility(View.GONE);
        grid.setVisibility(count==0&&!grid.hasPrefix()?View.GONE:View.VISIBLE);
    }

    private void refreshChildAlbumsAsync(int token,List<Models.Album> children){
        if(children.isEmpty())return;
        List<Models.Album> needsWork=new ArrayList<>();
        for(int i=0;i<children.size();i++){
            Models.Album child=children.get(i);
            if((child.smart&&child.statsStale)||(child.coverUri==null&&(child.count>0||child.coverMediaId>0))){
                needsWork.add(child);
            }
        }
        if(needsWork.isEmpty())return;
        TaskUi.albumReadWorker.execute(()->{
            if(isDestroyed()||isFinishing()||token!=childrenGeneration)return;
            try{
                java.util.Map<Long,Models.Album> sharedDefs=null;
                boolean changed=false;
                for(int i=0;i<needsWork.size();i++){
                    if(isDestroyed()||isFinishing()||token!=childrenGeneration)return;
                    Models.Album child=needsWork.get(i);
                    if(child.smart&&child.statsStale){
                        if(sharedDefs==null)sharedDefs=AlbumRepository.buildDefinitionMap(db);
                        AlbumRepository.RefreshResult res=AlbumRepository.refreshSmartAlbum(db,child,sharedDefs);
                        if(child.count!=res.count||child.modified!=res.modified
                                ||(res.coverComputed&&!java.util.Objects.equals(child.coverUri,res.coverUri))){
                            changed=true;
                        }
                        child.count=res.count;
                        child.modified=res.modified;
                        if(res.coverComputed)child.coverUri=res.coverUri;
                        child.statsStale=false;
                    }else if(child.coverUri==null&&(child.count>0||child.coverMediaId>0)){
                        String cover=db.getAlbumCoverUri(child);
                        if(cover!=null&&!cover.equals(child.coverUri)){
                            child.coverUri=cover;
                            changed=true;
                        }
                    }
                }
                if(!changed)return;
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing()||token!=childrenGeneration)return;
                    CategoryOrder.albums(this,children);
                    applyChildAlbums(children);
                });
            }catch(Exception ignored){}
        });
    }

    private void loadChildFolders(int token){
        String path=folderPath==null?"":folderPath;
        boolean changedFolder=!path.equals(childrenFolder);
        if(changedFolder){
            childrenFolder=path;
            if(folderSelection!=null)folderSelection.rows(java.util.Collections.emptyList());
            grid.setPrefix(null);
        }
        readChildren(token,()->{
            try{
                List<Models.FolderNode> folders=db.getChildFolderDefinitions(path);
                if(token!=childrenGeneration)return;
                runOnUiThread(()->applyChildFolders(token,folders,changedFolder));
            }catch(Exception error){
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing()||token!=childrenGeneration)return;
                    Ui.toast(this,SidecarManager.message(error));
                });
            }
        });
    }

    private void applyChildFolders(int token,List<Models.FolderNode> folders,boolean changedFolder){
        if(isDestroyed()||isFinishing()||token!=childrenGeneration)return;
        long[] anchor=changedFolder?null:grid.scrollAnchor();
        if(folders.isEmpty()&&folderSelection!=null)folderSelection.rows(folders);
        FolderPrefix prefix=folders.isEmpty()?null:new FolderPrefix(this,grid,folders);
        grid.setPrefix(prefix);
        if(anchor!=null)grid.restoreAnchor(anchor);
        empty.setVisibility(View.GONE);
        grid.setVisibility((pager==null||pager.total==0)&&!grid.hasPrefix()?View.GONE:View.VISIBLE);
        if(prefix!=null)refreshChildFoldersAsync(token,prefix,folders);
    }

    private void refreshChildFoldersAsync(int token,FolderPrefix prefix,List<Models.FolderNode> folders){
        List<Models.FolderNode> needsCover=new ArrayList<>();
        for(int i=0,n=folders.size();i<n;i++){
            Models.FolderNode child=folders.get(i);
            if(child.coverUri==null&&(child.directCount>0||child.totalCount>0||child.path.endsWith("|"))){
                needsCover.add(child);
            }
        }
        if(needsCover.isEmpty())return;
        String sortKey=CategoryCovers.folderSortKey(this,db);
        // Queue at most two batches per page. Yield to newly visible pages between batches.
        int size=CategoryCovers.COVER_BATCH_SIZE;
        class CoverReader implements Runnable {
            int start;
            CoverReader(int start){this.start=start;}
            @Override public void run(){
                if(token!=childrenGeneration||isDestroyed()||isFinishing())return;
                try{
                    var batch=needsCover.subList(start,Math.min(start+size,needsCover.size()));
                    var resolved=CategoryCovers.resolveFolderCoversBatch(GalleryActivity.this,db,batch,sortKey,true);
                    if(!resolved.isEmpty()&&token==childrenGeneration)runOnUiThread(()->{
                        if(token==childrenGeneration&&!isDestroyed()&&!isFinishing())prefix.updateCovers(resolved);
                    });
                }catch(Exception ignored){}
                start+=2*size;
                if(start<needsCover.size()&&token==childrenGeneration)TaskUi.albumReadWorker.execute(this);
            }
        }
        TaskUi.albumReadWorker.execute(new CoverReader(0));
        if(needsCover.size()>size)TaskUi.albumReadWorker.execute(new CoverReader(size));
    }

    private void viewMenu(){
        if(checkingDuplicates)return;
        if(adapter.isSelectionMode()){SelectionUi.menu(this,selectBtn,adapter.getSelectedList(),pager.query,this::load);return;}
        if(duplicateResults()&&pager==null){
            ToolbarChoices.choose(this,selectBtn,new String[]{"重新查找"},-1,n->checkDuplicates());
            return;
        }
        if(pager==null||pager.query==null)return;
        MediaBrowseUi.menu(this,selectBtn,pager.query,grid::refreshPresentation,this::editCustomOrder,pager,menu->{
            if(insights()){
                // This is a temporary, bounded list. Neither control can widen or persist its scope.
                menu.getMenu().removeItem(2); // Custom order
                menu.getMenu().removeItem(8); // Global hidden-media switch
            }
            if("stack".equals(mode)){
                menu.getMenu().add(3,92,25,"解散此版本组").setOnMenuItemClickListener(item->{
                    Ui.confirm(this,"解散此版本组","将解除整组的版本关联，保留所有图片。",()->
                            StackUi.dissolve(this,List.of(id),this::finish));
                    return true;
                });
            }
            if("hidden".equals(pager.query.filter)){
                menu.getMenu().add(2,38,19,"按规则隐藏").setOnMenuItemClickListener(item->{
                    com.animeshelf.app.hidden.HiddenUi.rules(this);return true;
                });
                menu.getMenu().add(2,39,20,"重试未完成的隐藏操作").setOnMenuItemClickListener(item->{
                    com.animeshelf.app.hidden.HiddenRecovery.request(db,()->runOnUiThread(this::load));return true;
                });
            }
            if(originalMediaId>0){
                menu.getMenu().add(2,36,20,R.string.image_search_locate_query)
                        .setOnMenuItemClickListener(item->{
                            locateOriginalQuery();
                            return true;
                        });
            }
            if(PictureBookmarks.page(pager.query)){
                menu.getMenu().add(6,PictureBookmarks.MENU,80,"清空图片书签").setOnMenuItemClickListener(item->{
                    PictureBookmarks.confirmClear(this,this::load);
                    return true;
                });
            }
            albumItems(menu);
            if(duplicateResults()){
                menu.getMenu().removeItem(2);
                menu.getMenu().add(2,37,20,"重新查找").setOnMenuItemClickListener(item->{checkDuplicates();return true;});
            }
        });
    }

    private void locateOriginalQuery(){
        if(originalMediaId<=0||pager==null)return;
        if(!pager.locateMediaSmoothly(originalMediaId)){
            Ui.toast(this,getString(R.string.image_search_locate_query_missing));
        }
    }

    private boolean duplicateResults(){return "duplicates".equals(mode);}

    private void openDuplicateResults(){
        readingDuplicateCache=true;
        duplicateStatus("正在载入查找结果","");
        io.execute(()->{
            try{
                Integer saved=DuplicateFiles.saved(db);
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing())return;
                    readingDuplicateCache=false;
                    if(saved==null)checkDuplicates();
                    else{
                        unreadableDuplicates=saved;
                        load();
                    }
                });
            }catch(Exception error){runOnUiThread(()->{
                if(isDestroyed()||isFinishing())return;
                readingDuplicateCache=false;
                duplicateStatus("无法读取查找结果",SidecarManager.message(error));
            });}
        });
    }

    private void duplicateStatus(String title,String message){
        ((TextView)empty.getChildAt(0)).setText(title);
        ((TextView)findViewById(R.id.emptyHint)).setText(message);
        empty.setVisibility(View.VISIBLE);
        grid.setVisibility(View.GONE);
    }

    private void checkDuplicates(){
        if(checkingDuplicates||readingDuplicateCache)return;
        checkingDuplicates=true;
        unreadableDuplicates=0;
        duplicateStatus("正在查找完全相同的文件","正在核对文件内容…");
        TextView hint=findViewById(R.id.emptyHint);
        updateSelection();
        io.execute(()->{
            try{
                int unreadable=DuplicateFiles.verify(this,db,count->runOnUiThread(()->{
                    if(!isDestroyed()&&checkingDuplicates)hint.setText("已校验 "+count+" 个文件");
                }));
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing())return;
                    checkingDuplicates=false;
                    unreadableDuplicates=unreadable;
                    if(unreadable>0)Ui.toast(this,"有 "+unreadable+" 个文件无法校验");
                    load();
                });
            }catch(InterruptedException cancelled){Thread.currentThread().interrupt();}
            catch(Exception error){runOnUiThread(()->{
                if(isDestroyed()||isFinishing())return;
                checkingDuplicates=false;
                ((TextView)empty.getChildAt(0)).setText("查找失败");
                hint.setText(SidecarManager.message(error));
                updateSelection();
            });}
        });
    }

    private void albumItems(android.widget.PopupMenu menu){
        if(getIntent().getBooleanExtra("stackPage",false)||(!"album".equals(mode)&&!"smart".equals(mode))||id<=0)return;
        Models.Album album=AlbumRules.definition(db,id);if(album==null)return;
        menu.getMenu().setGroupDividerEnabled(true);
        if(!album.smart)AlbumUi.memberItems(this,menu.getMenu(),id);
        if(album.smart)menu.getMenu().add(3,34,30,"编辑规则").setOnMenuItemClickListener(item->AlbumUi.editRules(this,id));
        menu.getMenu().add(3,56,31,"在此相册内搜索").setOnMenuItemClickListener(item->{
            startActivity(new Intent(this,GlobalSearchActivity.class).putExtra("within",id).putExtra("albumName",album.name));return true;
        });
        if(album.smart&&!com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp()){
            boolean pinned=SearchHistory.pinnedAlbums(this).contains(id);
            menu.getMenu().add(3,57,32,pinned?"从搜索首页取消置顶":"置顶到搜索首页").setOnMenuItemClickListener(item->{
                SearchHistory.pin(this,id,!pinned);Ui.toast(this,pinned?"已取消置顶":"已置顶到搜索首页");return true;
            });
        }
        if(album.smart)menu.getMenu().add(3,55,31,"在搜索中调整规则").setOnMenuItemClickListener(item->{
            startActivity(new Intent(this,GlobalSearchActivity.class).putExtra("owner",id).putExtra("tree",album.ruleJson)
                    .putExtra("albumName",album.name).putExtra("parentId",album.parentId==null?0L:album.parentId));return true;
        });
        AlbumUi.createItems(this,menu.getMenu().addSubMenu(3,35,31,"新建子相册"),id,this::showChildren);
    }

    FolderSelection folderSelection(List<Models.FolderNode> folders){if(folderSelection==null){folderSelection=new FolderSelection(this,findViewById(R.id.title),()->grid.invalidatePrefixViews(),this::showChildren,true);folderSelection.restore(savedFolderSelection);savedFolderSelection=null;}folderSelection.rows(folders);return folderSelection;}
    void selectFolder(Models.FolderNode folder){if(adapter.isSelectionMode()){adapter.setSelectionMode(false);updateSelection();}folderSelection.toggle(folder);}
    void selectAlbum(Models.Album album){if(adapter.isSelectionMode()){adapter.setSelectionMode(false);updateSelection();}albumSelection.toggle(album);}
    AlbumSelection albumSelection(List<Models.Album> albums){if(albumSelection==null){albumSelection=new AlbumSelection(this,findViewById(R.id.title),()->grid.invalidatePrefixViews(),this::showChildren);albumSelection.restore(savedAlbumSelection);savedAlbumSelection=null;}albumSelection.rows(albums);return albumSelection;}
    private void load() {
        if(checkingDuplicates||readingDuplicateCache)return;
        if(pager==null){
            pager=new PagedGrid(this,grid,adapter,count->{
                if(checkingDuplicates||duplicateResults()&&!pager.ready())return;
                if(guardedEpoch!=null&&(childrenStopped||!guardedLibraryCurrent()))return;
                if(insights()){
                    if(!insightsResumed||!pager.ready()||com.animeshelf.app.security.AppLockManager.needsUnlock(this))return;
                    insightsVerified=true;
                    selectBtn.setEnabled(true);
                    findViewById(R.id.btnSort).setEnabled(true);
                }
                if(pager.ready()&&getIntent().hasExtra("searchPick")){
                    long pick=getIntent().getLongExtra("searchPick",0);
                    getIntent().removeExtra("searchPick");
                    if(pick>0){
                        if(pager.hasSearchId(pick)){adapter.setSelectionMode(true);adapter.toggleFromTap(pick);}
                        else Ui.toast(this,"原图片已不可用，可在当前页继续选择");
                    }
                }
                if(managing()&&pager.ready()){restoredSelection=null;restoredToken=null;}
                ((TextView)findViewById(R.id.subtitle)).setText(("smart".equals(mode)||managing())&&pager.ready()
                        ?new SearchStyle(this).count(pager.rawSearchCount(),pager.displayedTotal()):count+" 个媒体");
                if("stack".equals(mode)&&count<2&&pager.ready())checkStackExists();
                if(duplicateResults()){
                    if(count==0){
                        duplicateStatus(filename.isEmpty()?"没有找到完全相同的文件":"没有符合搜索条件的文件",
                                unreadableDuplicates==0?"":"有 "+unreadableDuplicates+" 个文件无法校验");
                    }else{
                        empty.setVisibility(View.GONE);
                        grid.setVisibility(View.VISIBLE);
                    }
                }else if(insights()&&count==0){
                    duplicateStatus("当前没有符合条件的媒体","可返回图库统计刷新范围");
                }else if(managing()&&pager.ready()&&count==0){
                    duplicateStatus("当前范围内没有可显示的图片","可返回搜索刷新结果");
                }else{
                    empty.setVisibility(View.GONE);
                    grid.setVisibility(count==0&&!grid.hasPrefix()?View.GONE:View.VISIBLE);
                }
                updateSelection();
            });
            pager.onGalleryResume();
            if(duplicateResults())pager.onLoadError(error->duplicateStatus("无法读取查找结果",SidecarManager.message(error)));
            if(insights())pager.onLoadError(error->{
                concealResults();
                duplicateStatus("统计列表暂不可用","请返回图库统计刷新后重试");
            });
            pager.scrollSettled=this::saveFolderPosition;
        }
        LibraryQuery q=effectiveQuery();
        if(managing()){
            if(!sessionStarted){
                sessionStarted=true;
                long anchor=getIntent().getLongExtra("searchAnchor",0);
                if(restoredAnchor==null&&anchor>0)restoredAnchor=new PagedGrid.Position(new long[]{anchor},0,-1,0);
                pager.restoreSelection(restoredSelection,restoredToken);
                pager.load(q,restoredAnchor,restoreInline);
            }else pager.reorder(q);
            return;
        }
        if(masonryAnchor!=null){
            restoreFolderPosition=false;
            pager.load(q,masonryAnchor);
            masonryAnchor=null;
        }else if(duplicateResults()){
            if(adapter.getCount()==0||grid.getVisibility()!=View.VISIBLE){
                duplicateStatus("正在载入查找结果","");
                pager.load(q);
            }else pager.filter(q);
        }else if("folder".equals(mode)&&restoreFolderPosition){
            restoreFolderPosition=false;
            pager.load(q,q.filename.isEmpty()?FolderPosition.read(this,q.folder,nestedFolder):null);
        }else pager.filter(q);
    }

    private boolean checkingStack;

    private void checkStackExists(){
        if(checkingStack)return;
        checkingStack=true;
        TaskUi.interactionWorker.execute(()->{
            boolean exists=new StackRepository(db).exists(id);
            runOnUiThread(()->{
                checkingStack=false;
                if(!exists&&!isFinishing()&&!isDestroyed())finish();
            });
        });
    }

    private void saveFolderPosition(){
        if(pager==null||grid.isLayoutRequested()||!"folder".equals(mode)||!filename.isEmpty()||!"folder".equals(pager.query.mode)
                ||!pager.query.filename.isEmpty()||!java.util.Objects.equals(folderPath,pager.query.folder))return;
        FolderPosition.save(this,pager.query.folder,nestedFolder,pager.position());
    }

    @Override protected void onPause(){
        if(insightsResumed){insightsResumed=false;concealResults();}
        saveFolderPosition();
        super.onPause();
    }

    private boolean overrideView,restoreInline,sessionStarted;
    private LibraryQuery sessionView;
    private long[] restoredSelection;
    private String restoredToken;
    private PagedGrid.Position restoredAnchor;

    void refreshSelection(){
        if(managing()&&pager!=null)pager.reorder(effectiveQuery());
    }

    void continueMerging(){
        if(!managing()||isFinishing()||isDestroyed())return;
        adapter.clearSelection();
        adapter.setSelectionMode(true);
        updateSelection();
    }

    private boolean managing(){return getIntent().getBooleanExtra("searchManage",false);}
    private LibraryQuery effectiveQuery(){
        LibraryQuery q=browseQuery();
        if(duplicateResults()){q.sort="duplicates";q.grouping="duplicates";return q;}
        if(managing()||insights()){SessionSort.copyView(sessionView,q);return q;}
        boolean localOrder=q.matchedStack==0&&DisplayOptions.applyMedia(this,q);
        Boolean flat=null;
        if("smart".equals(q.mode)){
            Models.Album album=q.id>0?AlbumRules.definition(db,q.id):null;
            if(album!=null)q.rule=album.ruleJson;
            SmartRule tree=SmartRule.fromJson(q.rule);
            if(tree.view!=null)flat=!tree.view.fold();
            if(overrideView)SessionSort.copyView(sessionView,q);
            else if(tree.view!=null&&!localOrder)tree.view.apply(q);
            pager.onLoadError(error->Ui.toast(this,"条件失效或查询失败 · "+SidecarManager.message(error)));
        }
        pager.albumView(flat);
        return q;
    }
    private LibraryQuery browseQuery(){
        LibraryQuery q=LibraryQuery.parse(getIntent().getStringExtra("query"));
        if(!getIntent().hasExtra("query")){
            q.mode=mode;q.id=id;q.folder=folderPath==null?"":folderPath;q.filter=filter;q.rule=ruleJson==null?"":ruleJson;
        }
        q.filename=filename;
        q.nestedFolderView=nestedFolder;
        return q;
    }

    private void updateSelection() {
        if(insights()&&!insightsVerified)return;
        if(adapter!=null&&adapter.isSelectionMode()&&albumSelection!=null&&albumSelection.active())albumSelection.cancel();
        if(adapter.isSelectionMode()&&folderSelection!=null&&folderSelection.active())folderSelection.cancel();
        boolean mode = adapter.isSelectionMode();if(browseUi!=null)browseUi.selecting(mode);
        if(mode){
            Ui.clearVectorIcon(selectBtn);
            ActionStyle.toolbar(selectBtn);selectBtn.setText("完成");selectBtn.setTextSize(14);
        }else{
            Ui.setVectorIcon(selectBtn,R.drawable.ic_nav_more);
        }
        selectBtn.setContentDescription(mode?"取消选择":"更多操作");
        SlideChrome.vertical(selectionBar,mode&&!"trash".equals(filter),1);
        TextView heading=findViewById(R.id.title);
        TextView titleCount=findViewById(R.id.titleCount);
        if(mode){
            if(titleCount!=null)titleCount.setVisibility(View.GONE);
            MarqueeTitleUi.disable(heading);
            SelectionUi.count(heading,adapter.selected,pager==null?0:pager.displayedTotal());
        }else{
            String name=titleText==null?"照片":titleText;
            boolean changed=!name.contentEquals(heading.getText());
            if(changed)heading.setText(name);
            if(changed||!MarqueeTitleUi.isEnabled(heading))MarqueeTitleUi.reset(heading);
            else MarqueeTitleUi.enable(heading);
            heading.setContentDescription(null);
            if(titleCount!=null){
                titleCount.setText(" ("+(pager==null?0:pager.displayedTotal())+")");
                titleCount.setVisibility(View.VISIBLE);
            }
        }
        LinearLayout actions=(LinearLayout)selectionBar.getChildAt(0);
        boolean active=mode&&!adapter.getSelected().isEmpty()
                &&(!managing()||!FeatureSearch.fixed(sessionView)||pager!=null&&pager.ready());
        SelectionUi.updateScope(selectionTop,adapter.selected,actions);
        selectionTop.setVisibility(mode?View.VISIBLE:View.GONE);
        SelectionUi.buttonsEnabled(selectionTop,active);
        SelectionUi.enabled(actions,active&&!"trash".equals(filter));
        findViewById(R.id.btnSort).setVisibility((mode&&!managing())||duplicateResults()?View.GONE:View.VISIBLE);selectBtn.setVisibility(mode?View.GONE:View.VISIBLE);MediaBrowseUi.saveAction(this,!mode&&"pending".equals(filter));
        Button back=findViewById(R.id.btnBack);Ui.setVectorIcon(back,mode?R.drawable.ic_nav_close:R.drawable.ic_nav_back);
        back.setContentDescription(mode?"取消选择":"返回");back.setTooltipText(back.getContentDescription());selectBtn.setTooltipText(selectBtn.getContentDescription());
    }

    @Override public boolean onKeyShortcut(int key,android.view.KeyEvent event){
        if(event.hasModifiers(android.view.KeyEvent.META_CTRL_ON)&&!(getCurrentFocus() instanceof android.widget.EditText)){
            if(key==android.view.KeyEvent.KEYCODE_F&&findViewById(R.id.btnSearch).isShown())
                return findViewById(R.id.btnSearch).performClick();
            if(key==android.view.KeyEvent.KEYCODE_A&&adapter.isSelectionMode()&&pager!=null&&(!insights()||insightsVerified)){
                pager.toggleAll();return true;
            }
        }
        return super.onKeyShortcut(key,event);
    }

    @Override public void onBackPressed(){
        if(folderSelection!=null&&folderSelection.active())folderSelection.cancel();
        else if(albumSelection!=null&&albumSelection.active())albumSelection.cancel();
        else if(adapter!=null&&adapter.isSelectionMode()){adapter.setSelectionMode(false);updateSelection();}
        else if(browseUi!=null&&browseUi.expanded())browseUi.toggle();
        else super.onBackPressed();
    }

    private void openViewer(int position) {
        if(folderSelection!=null&&folderSelection.active()||albumSelection!=null&&albumSelection.active())return;
        if(!guardedLibraryCurrent())return;
        long itemId=adapter.getItem(position).id;
        Intent it=new Intent(this,ViewerActivity.class);it.putExtra("query",pager.query.json());it.putExtra("selection",pager.selectionToken);it.putExtra("selectedId",pager.representativeId(itemId));it.putExtra("index",pager.absolutePosition(position));
        if(guardedEpoch!=null)it.putExtra("reviewEpoch",guardedEpoch.longValue());
        if(managing()&&getIntent().hasExtra(SearchEvidence.EXTRA))
            it.putExtra(SearchEvidence.EXTRA,getIntent().getStringExtra(SearchEvidence.EXTRA));
        if(pager.representativeId(itemId)!=itemId)it.putExtra("stackVersion",itemId);
        long[] order=pager.expandedStackOrder(adapter.getItem(position));
        if(order!=null)it.putExtra("stackOrder",order);
        View thumb=grid!=null?grid.findViewWithTag(itemId):null;
        pager.rememberMasonryViewer(itemId,thumb);
        android.os.Bundle transition=Ui.viewerTransitionBundle(this,thumb);
        if(transition!=null)startActivity(it,transition);else startActivity(it);
    }

    private void addToAlbum(List<Long> ids) {AsyncBatch.album(this,ids,this::load);}

    private void tagMedia(List<Long> ids) {AsyncBatch.tag(this,ids,this::load);}

    private void newTagAndApply(List<Long> ids) {AsyncBatch.tag(this,ids,this::load);}

    private void favoriteMedia(List<Long> ids) {SelectionUi.favorite(this,ids,this::load);}

    private void deleteMedia(List<Long> ids) {TrashUi.confirm(this,ids);}

    private void export(List<Long> ids) {MetadataQueue.changed(this);}

    @Override protected void onSaveInstanceState(Bundle out){
        if(pager!=null)pager.saveFilenameAnchor(out);
        if(guardedEpoch!=null)out.putLong("bookmarkEpoch",guardedEpoch);
        if(!managing() && grid!=null && grid.isMasonry() && pager!=null){
            PagedGrid.Position pos=pager.position();
            if(pos!=null){
                out.putLongArray("masonryIds",pos.ids());
                out.putInt("masonryIndex",pos.index());
                out.putInt("masonryPrefix",pos.prefix());
                out.putInt("masonryOffset",pos.offset());
                out.putLong("masonryStack",pos.stack());out.putInt("masonryHeight",pos.height());
            }
        }
        if(sessionView!=null){
            LibraryQuery view=LibraryQuery.parse(sessionView.json());
            if(managing()&&pager!=null){
                view.foldStacks=pager.activeQuery().foldStacks;
                out.putBoolean("sessionInline",pager.isInlineExpandAll());
                out.putBoolean("entered",!getIntent().hasExtra("searchPick"));
                PagedGrid.Position pos=pager.ready()?pager.position():restoredAnchor;
                if(pos!=null){
                    out.putLongArray("sessionAnchor",pos.ids());out.putInt("sessionIndex",pos.index());
                    out.putInt("sessionOffset",pos.offset());out.putLong("sessionStack",pos.stack());out.putInt("sessionHeight",pos.height());
                }
                if(restoredToken!=null)out.putString("sessionToken",restoredToken);
                else if(restoredSelection!=null)out.putLongArray("sessionSelection",restoredSelection);
                else if(adapter.isSelectionMode()){
                    var selected=adapter.getSelected();
                    if(selected.size()>1024){
                        try{out.putString("sessionToken",SelectionStore.save(this,new ArrayList<>(selected)));}
                        catch(IllegalStateException error){Ui.toast(this,"无法暂存选择，重建页面后请重新选择");}
                    }
                    else out.putLongArray("sessionSelection",selected.stream().mapToLong(Long::longValue).toArray());
                }
            }
            out.putString("sessionView",view.json());
        }
        if(folderSelection!=null)out.putStringArray("folderSelection",folderSelection.selected.toArray(new String[0]));if(albumSelection!=null)out.putLongArray("albumSelection",albumSelection.ids());if(breadcrumb!=null)out.putStringArrayList("folderTrail",breadcrumb.trail);out.putString("filename",filename);out.putBoolean("filterExpanded",browseUi!=null&&browseUi.expanded());super.onSaveInstanceState(out);}

    @Override protected void onDestroy(){
        if(isFinishing()&&managing()&&sessionView!=null){
            String key=CustomOrder.scope(sessionView);
            String token=sessionView.rule;
            TaskUi.worker.execute(()->{
                db.getWritableDatabase().delete("custom_media_order","scope=?",new String[]{key});
                if("globalSearch".equals(mode)&&!token.startsWith("live:"))GlobalSearch.discardSnapshot(db,token);
            });
        }
        childrenGeneration++;if(pager!=null)pager.close();io.shutdownNow();super.onDestroy();
    }
}
