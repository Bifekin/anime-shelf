package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.InputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ViewerActivity extends BaseGalleryActivity {
    ShuffleViewer shuffle;
    private ShuffleBar shuffleBar;
    private android.widget.PopupMenu shuffleMenu;
    private LibraryQuery versionScope;
    private ViewerStackStrip stackStrip;
    private boolean compareGroup;
    boolean comparingGroup(){return compareGroup;}
    private long stackVersion;
    private long[] inlineOrder;
    private boolean stackGrid;
    static final String REVIEW_SELECTION="viewerReviewSelection", REVIEW_LABEL="viewerReviewLabel";

    private AppDatabase db;
    private SidecarManager sidecar;
    private long[] ids;
    private int index;
    private int lastIndex=-1;
    private int lastDirection=1;
    private Models.MediaItem media;
    private ZoomImageView image;
    private ViewerChrome chrome;
    private ViewerTagSheet tagSheet;
    private PhotoPager pager;private ViewerPreviews previews;private Models.MediaItem before,after,before2,after2;
    private String displayedVersion="";private boolean fullLoaded,previewUpgraded;
    private VideoPlayer videoPlayer;
    private int barColor;
    private int restoredVideoPosition;
    private long restoredVideoId;
    private ProgressBar progress;
    private TextView title;
    private TextView counter;
    private android.widget.CheckBox reviewCheck;
    private android.widget.ImageButton reviewBookmark;
    private volatile int bookmarkGeneration;
    private long viewerEpoch;
    private OnlineImageSearch online;
    private boolean writingRating;
    private int foregroundCycle;
    private String reviewSelection;
    private ShuffleGrant playlist;
    private FileTaskMedia.Stamp history;
    private boolean historyExpired(){
        if(history==null||history.current(this))return false;
        if(image!=null){showEmptyViewer();findViewById(android.R.id.content).setVisibility(View.INVISIBLE);}
        finish();
        return true;
    }
    static final String SEARCH_PREVIEW="searchSinglePreview";
    private boolean searchPreview;
    private boolean bookmarkView;
    private android.os.CancellationSignal previewCheck;
    private java.util.Set<Long> reviewPicks;
    private boolean reviewDirty;
    private Button fav;
    private Button rating;
    private final java.util.concurrent.ThreadPoolExecutor io = new java.util.concurrent.ThreadPoolExecutor(1,1,0,java.util.concurrent.TimeUnit.MILLISECONDS,new java.util.concurrent.LinkedBlockingQueue<>());
    private final java.util.concurrent.ThreadPoolExecutor filesWorker = new java.util.concurrent.ThreadPoolExecutor(
            1,1,0,java.util.concurrent.TimeUnit.MILLISECONDS,new java.util.concurrent.LinkedBlockingQueue<>());
    private int filesGeneration;
    private java.util.concurrent.Future<?> fileRefresh;
    private int loadGeneration;private java.util.concurrent.Future<?> imageTask;
    private Runnable decodeRequest;private android.graphics.drawable.Drawable pendingFull;
    private final Runnable upgrade=new Runnable(){public void run(){
        if(pendingFull==null)return;
        if(isFinishing()||isDestroyed()){clearPendingFull();return;}
        if(stopped)return;
        if(pager.interacting()){slideHandler.postDelayed(this,40);return;}
        android.graphics.drawable.Drawable result=pendingFull;pendingFull=null;
        // A late decode of the displayed image does not own the pending comparison's spinner.
        if(awaiting==null)progress.setVisibility(View.GONE);
        fullLoaded=true;previewUpgraded=true;replaceImage(result,true);
        if(shuffle!=null)shuffledFrame();
        if(result instanceof android.graphics.drawable.Animatable)((android.graphics.drawable.Animatable)result).start();
    }};
    private final android.os.Handler slideHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean slideshow,stopped,autoSlideshowStarted;
    private boolean controlsVisible=true;boolean informationVisible=true;
    private final Runnable advance=this::advanceSlide;
    private void replaceImage(android.graphics.drawable.Drawable replacement,boolean preserveViewport){
        android.graphics.drawable.Drawable old=image.getDrawable();if(preserveViewport)image.replaceDrawablePreservingViewport(replacement);else image.setImageDrawable(replacement);
        if(old!=replacement){if(old instanceof TiledDrawable)((TiledDrawable)old).close();if(old instanceof android.graphics.drawable.Animatable)((android.graphics.drawable.Animatable)old).stop();}
    }
    private void releaseImage(){replaceImage(null,false);}
    private void clearPendingFull(){
        if(decodeRequest!=null){slideHandler.removeCallbacks(decodeRequest);decodeRequest=null;}slideHandler.removeCallbacks(upgrade);
        if(pendingFull instanceof TiledDrawable)((TiledDrawable)pendingFull).close();if(pendingFull instanceof android.graphics.drawable.Animatable)((android.graphics.drawable.Animatable)pendingFull).stop();pendingFull=null;
    }


    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Ui.prepareViewer(this);
        super.onCreate(savedInstanceState);
        db = AppDatabase.get(this);
        viewerEpoch=savedInstanceState==null?getIntent().getLongExtra("reviewEpoch",FileJobs.epoch(this))
                :savedInstanceState.getLong("viewerEpoch",FileJobs.epoch(this));
        if(viewerEpoch!=FileJobs.epoch(this)){finish();return;}
        if(getIntent().hasExtra(FileTaskMedia.EPOCH)){
            history=new FileTaskMedia.Stamp(getIntent().getLongExtra(FileTaskMedia.EPOCH,-1),
                    getIntent().getLongExtra(FileTaskMedia.VISIBILITY,-1),getIntent().getLongExtra("fileHistoryHidden",-1));
            if(!history.current(this)){finish();return;}
        }
        try { playlist=ShuffleGrant.claim(this); }
        catch(IllegalStateException revoked){Ui.toast(this,revoked.getMessage());finish();return;}
        sidecar = new SidecarManager(this, db);
        if (!getIntent().getBooleanExtra("readOnlyReview", false)) {
            TaskUi.interactionWorker.execute(() -> TagCatalogCache.warmUp(db));
        }
        setContentView(R.layout.activity_viewer);
        barColor=GalleryTone.viewerBar(this);
        if(getIntent().hasExtra(ShuffleViewer.TICKET)){
            shuffle=ShuffleViewer.take(this);
            if(shuffle==null){
                Ui.toast(this,"随机浏览已结束，请重新选择范围");
                finish();
                return;
            }
        }
        searchPreview=getIntent().getBooleanExtra(SEARCH_PREVIEW,false);
        ids = searchPreview?null:getIntent().getLongArrayExtra("ids");
        LibraryQuery stackScope = LibraryQuery.parse(getIntent().getStringExtra("query"));
        bookmarkView=PictureBookmarks.page(stackScope)&&playlist==null&&!searchPreview;
        compareGroup="similarImages".equals(stackScope.mode);
        stackGrid="stack".equals(stackScope.mode);
        if(savedInstanceState==null)inlineOrder=getIntent().getLongArrayExtra("stackOrder");
        if (!searchPreview && (stackScope.canFoldStacks() || stackGrid || compareGroup) && getIntent().hasExtra("query")
                && getIntent().getStringExtra(REVIEW_SELECTION)==null && !getIntent().getBooleanExtra("readOnlyReview",false)) {
            versionScope = stackScope;
        }
        index = savedInstanceState==null?getIntent().getIntExtra("index", 0):savedInstanceState.getInt("index",0);
        long requestedVersion=savedInstanceState==null?getIntent().getLongExtra("stackVersion",0):savedInstanceState.getLong("stackVersion",0);
        pager=findViewById(R.id.photoPager);
        image=pager.image;
        previews=new ViewerPreviews(this,this::updatePreviews);
        handlePreviewFailure();
        if(compareGroup)setupComparison();
        pager.setOnPageSelected(delta->{
            if(shuffle!=null){
                shuffle.go(index+delta);
                pager.waitingForPage=shuffle.busy();
            }
            else if(compareGroup||stackGrid)compareAt((awaiting==null?index:awaiting.index)+delta);
            else{index+=delta;load();}
        });
        android.content.SharedPreferences viewer=getSharedPreferences("viewer",0);
        boolean savedControls=viewer.getBoolean("controlsVisible",true),savedInformation=viewer.getBoolean("informationVisible",true);
        controlsVisible=savedInstanceState==null?savedControls:savedInstanceState.getBoolean("controlsVisible",savedControls);
        informationVisible=savedInstanceState==null?savedInformation:savedInstanceState.getBoolean("informationVisible",savedInformation);
        image.setOnClickListener(v->{showControls(!controlsVisible);rememberChrome();});
        image.setOnLongClickListener(v->{toggleAllInformation();return true;});
        image.setOnSwipeUpListener(()->{if(media!=null&&!readOnly())openQuickTagSheet();});
        showControls(controlsVisible);
        videoPlayer=new VideoPlayer(this,this::commitVideoPage,this::toggleVideoControls,this::toggleVideoInformation,()->!controlsVisible);
        if(savedInstanceState!=null){
            videoPlayer.setSpeed(savedInstanceState.getFloat("videoSpeed",1f));
            restoredVideoId=savedInstanceState.getLong("videoId",0);
            restoredVideoPosition=savedInstanceState.getInt("videoPosition",0);
        }
        progress = findViewById(R.id.progress);
        title = findViewById(R.id.title);
        if(shuffle==null)MarqueeTitleUi.enable(title);
        counter = findViewById(R.id.counter);
        reviewSelection=savedInstanceState==null?getIntent().getStringExtra(REVIEW_SELECTION)
                :savedInstanceState.getString(REVIEW_SELECTION,getIntent().getStringExtra(REVIEW_SELECTION));
        if(reviewSelection!=null){
            if(savedInstanceState==null)controlsVisible=true;
            attachReviewCheck();
        }
        fav = findViewById(R.id.btnFav);
        rating = findViewById(R.id.btnRating);
        actionsEnabled(false);
        chrome=new ViewerChrome(this,barColor);showControls(controlsVisible);
        Ui.setFullscreen(getWindow(),true);

        findViewById(R.id.btnBack).setOnClickListener(v -> onBackPressed());
        findViewById(R.id.btnPrev).setOnClickListener(v -> move(-1));
        findViewById(R.id.btnNext).setOnClickListener(v -> move(1));
        findViewById(R.id.btnDelete).setOnClickListener(v->delete());
        findViewById(R.id.btnInfo).setOnClickListener(v->info());
        findViewById(R.id.btnFav).setOnClickListener(v -> toggleFavorite());
        findViewById(R.id.btnRating).setOnClickListener(v -> setRating());
        findViewById(R.id.btnTag).setOnClickListener(v -> tag());

        findViewById(R.id.btnMoreViewer).setOnClickListener(v->more());
        if(shuffle==null)title.setOnLongClickListener(v->{more();return true;});
        if(shuffle!=null){
            if(savedInstanceState==null)showControls(true);
            shuffleBar=new ShuffleBar(this);
            shuffleBar.loading(true);
            progress.setVisibility(View.VISIBLE);
        }else if(searchPreview){
            // onStart verifies the id against the live scope, including after recreation.
            counter.setText("正在核对图片…");
        }else if(savedInstanceState!=null&&savedInstanceState.getBoolean("emptyViewer")){ids=new long[0];advanceAfterDelete();}
        else if(ids==null&&(getIntent().hasExtra("query")||getIntent().hasExtra("selection"))){
            counter.setText("正在加载…");
            io.execute(()->{
                try{long[] selected;
                    try{
                        if(playlist!=null){
                            playlist.verify(this);
                            selected=playlist.stream().mapToLong(Long::longValue).toArray();
                        }else if(getIntent().getBooleanExtra("fromSearch",false)&&
                                (savedInstanceState!=null||!java.util.Objects.equals(getIntent().getStringExtra("searchRevision"),BrowseIndexCache.revision(db)))){
                            selected=stackScope.ids(db).stream().mapToLong(Long::longValue).toArray();
                        }else if(stackGrid&&savedInstanceState!=null){
                            selected=stackScope.ids(db).stream().mapToLong(Long::longValue).toArray();
                        }else selected=SelectionStore.readArray(this,getIntent().getStringExtra("selection"));
                    }
                    catch(Exception missing){
                        if(playlist!=null||reviewSelection!=null)throw missing;
                        java.util.List<Long> found=LibraryQuery.parse(getIntent().getStringExtra("query")).ids(db);
                        selected=new long[found.size()];
                        for(int i=0;i<selected.length;i++)selected[i]=found.get(i);
                    }
                    long focusId=savedInstanceState==null?getIntent().getLongExtra("selectedId",0)
                            :savedInstanceState.getLong("currentId",restoredVideoId);
                    int matched=-1;
                    if(focusId>0){
                        for(int i=0;i<selected.length;i++){
                            if(selected[i]==focusId){matched=i;break;}
                        }
                    }
                    boolean missing=compareGroup&&focusId>0&&matched<0;
                    if(missing){
                        long[] neighbors=savedInstanceState==null?getIntent().getLongArrayExtra("neighbors")
                                :savedInstanceState.getLongArray("neighbors");
                        if(neighbors!=null)outer:for(long id:neighbors)for(int i=0;i<selected.length;i++)
                            if(selected[i]==id){matched=i;break outer;}
                    }
                    int chosen=matched;
                    long allowedVersion=requestedVersion>0&&new StackRepository(db).selected(List.of(requestedVersion),stackScope).size()==1
                            ?requestedVersion:0;
                    final java.util.Set<Long> marks;
                    if(reviewSelection==null){
                        marks=null;
                    }else{
                        long[] reviewIds=SelectionStore.readArray(this,reviewSelection);
                        marks=new java.util.HashSet<>(Math.max(16,(int)(reviewIds.length/0.75f)+1));
                        for(long reviewId:reviewIds)marks.add(reviewId);
                    }
                    final long[] loadedIds=selected;
                    runOnUiThread(()->{
                        if(isFinishing()||isDestroyed())return;
                        reviewPicks=marks;
                        ids=loadedIds;
                        if(missing)Ui.toast(this,getString(R.string.compare_unavailable));
                        if(chosen>=0)index=chosen;
                        if(ids.length==0){finish();return;}
                        index=Math.max(0,Math.min(index,ids.length-1));
                        if(allowedVersion>0&&allowedVersion!=ids[index]){lastIndex=index;stackVersion=allowedVersion;}
                        if(bookmarkView)onFilesChanged();else load();});
                }catch(Exception e){runOnUiThread(()->{Ui.toast(this,e.getMessage());finish();});}
            });
        }else if(ids!=null&&ids.length>0){
            index=Math.max(0,Math.min(index,ids.length-1));
            if(!bookmarkView)load();
        }else finish();
    }

    private void attachReviewCheck(){
        reviewCheck=new android.widget.CheckBox(this);
        reviewCheck.setSaveEnabled(false);
        reviewCheck.setButtonTintList(android.content.res.ColorStateList.valueOf(GalleryTone.barInk(barColor)));
        reviewCheck.setPaddingRelative(Ui.dp(this,12),0,0,0);
        reviewCheck.setVisibility(View.GONE);
        String label=getIntent().getStringExtra(REVIEW_LABEL);
        reviewCheck.setContentDescription(label==null?"符合当前推荐标签":"符合推荐标签「"+label+"」");
        reviewCheck.setOnClickListener(view->{
            if(media==null||reviewPicks==null)return;
            if(reviewCheck.isChecked())reviewPicks.add(media.id);
            else reviewPicks.remove(media.id);
            reviewDirty=true;
        });
        android.widget.LinearLayout toolbar=findViewById(R.id.viewerToolbar);
        reviewBookmark=ToolbarIcons.button(this,"bookmarkOutline","添加到图片书签",()->{
            if(media==null||reviewPicks==null||pager.animator!=null||!reviewBookmark.isEnabled()
                    ||viewerEpoch!=FileJobs.epoch(this))return;
            var current=media;
            PictureBookmarks.submit(this,PictureBookmarks.reviewScope(this),List.of(current.id),
                    PictureBookmarks.proofs(List.of(current)),!reviewBookmark.isSelected(),null);
            // The status query runs behind the write, including after a failed write.
            bindReviewBookmark(current);
        });
        reviewBookmark.setVisibility(View.GONE);
        toolbar.addView(reviewBookmark);
        toolbar.addView(reviewCheck,new android.widget.LinearLayout.LayoutParams(Ui.dp(this,48),Ui.dp(this,48)));
    }

    private String saveReviewPicks(){
        if(reviewDirty){
            reviewSelection=SelectionStore.save(this,new java.util.ArrayList<>(reviewPicks));
            reviewDirty=false;
        }
        return reviewSelection;
    }

    @Override public void finish(){
        if(reviewPicks!=null)try{
            setResult(RESULT_OK,new Intent().putExtra(REVIEW_SELECTION,saveReviewPicks()));
        }catch(IllegalStateException error){
            Ui.toast(this,"无法保存核对选择，请重试");
            return;
        }
        if((compareGroup||getIntent().getBooleanExtra("fromSearch",false))&&media!=null)setResult(RESULT_OK,new Intent().putExtra("lastViewed",media.id));
        super.finish();
    }

    @Override
    protected void onDestroy() {
        closeOnline();
        bookmarkGeneration++;
        if(shuffle!=null)shuffle.close();
        super.onDestroy();
        if (stackStrip != null) stackStrip.load(null, -1);
        if (tagSheet != null) tagSheet.release();
        if (videoPlayer != null) videoPlayer.close();
        loadGeneration++;slideshow=false;clearPendingFull();slideHandler.removeCallbacksAndMessages(null);
        if(image!=null)releaseImage();if(previews!=null)previews.close();io.shutdownNow();
        if(previewCheck!=null)previewCheck.cancel();
        filesGeneration++;filesWorker.shutdownNow();
    }

    @Override public void onBackPressed(){
        if(tagSheet!=null&&tagSheet.isShowing()){
            tagSheet.dismiss(true);
        }else if(slideshow){
            slideshow=false;
            slideHandler.removeCallbacks(advance);
            showControls(true);
        }else if(reviewSelection!=null)finish();
        else super.onBackPressed();
    }
    private void bindReviewBookmark(Models.MediaItem item){
        int request=++bookmarkGeneration;
        var scope=PictureBookmarks.reviewScope(this);
        reviewBookmark.setVisibility(View.INVISIBLE);
        reviewBookmark.setEnabled(false);
        TaskUi.quickWriteWorker.execute(()->{
            if(request!=bookmarkGeneration)return;
            boolean marked;
            try{
                scope.verify(this);
                if(PictureBookmarks.eligible(db,scope,List.of(item.id),PictureBookmarks.proofs(List.of(item))).isEmpty())return;
                marked=PictureBookmarks.contains(db,item.id);
            }catch(Exception unavailable){return;}
            runOnUiThread(()->{
                if(request!=bookmarkGeneration||isDestroyed()||isFinishing()||media!=item
                        ||viewerEpoch!=scope.stamp().epoch()||!scope.stamp().current(this))return;
                String action=marked?"移除图片书签":"添加到图片书签";
                reviewBookmark.setImageDrawable(new ToolbarIcons.Icon(marked?"bookmark":"bookmarkOutline",
                        GalleryTone.barInk(barColor)));
                reviewBookmark.setContentDescription(action);
                reviewBookmark.setTooltipText(action);
                reviewBookmark.setSelected(marked);
                reviewBookmark.setEnabled(true);
                reviewBookmark.setVisibility(View.VISIBLE);
            });
        });
    }

    Models.MediaItem viewerItem(long id){
        Models.MediaItem item=shuffle==null?db.getMedia(id):shuffle.checked(id);
        if(history!=null)return item!=null&&history.current(this)&&FileTaskMedia.visible(db,id)?item:null;
        if(reviewSelection!=null)return item!=null&&viewerEpoch==FileJobs.epoch(this)
                &&FileTaskMedia.visible(db,id)&&!item.video?item:null;
        if(playlist==null)return item;
        return playlist.allows(item)&&playlist.current(this)&&db.mediaState(id)==0?item:null;
    }
    java.util.List<String> viewerTags(long id){
        java.util.List<String> names=new java.util.ArrayList<>();
        var tags=db.getTagsForMedia(id);
        if(shuffle!=null)shuffle.shownTags(id,tags);
        for(Models.Tag tag:tags)names.add(tag.name);
        return names;
    }
    boolean viewing(long id){return media!=null&&media.id==id;}
    boolean readOnly(){return searchPreview||shuffle!=null&&!shuffle.ready()
            ||media!=null&&(getIntent().getBooleanExtra("readOnlyReview",false)||db.mediaState(media.id)!=0);}
    private record PendingPage(Models.MediaItem item,int index,int version){}
    private PendingPage awaiting;
    private boolean comparisonSwitch,requireSharpPreview;

    private void setupComparison(){
        android.widget.LinearLayout bottom=findViewById(R.id.viewerBottom);
        ViewerFilmstrip film=findViewById(R.id.viewerFilmstrip);
        int at=bottom.indexOfChild(film);
        android.widget.LinearLayout row=new android.widget.LinearLayout(this);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        View prev=findViewById(R.id.btnPrev),next=findViewById(R.id.btnNext);
        for(View v:List.of(prev,film,next))((android.view.ViewGroup)v.getParent()).removeView(v);
        row.addView(prev,new android.widget.LinearLayout.LayoutParams(Ui.dp(this,48),-1));
        row.addView(film,new android.widget.LinearLayout.LayoutParams(0,-1,1));
        row.addView(next,new android.widget.LinearLayout.LayoutParams(Ui.dp(this,48),-1));
        bottom.addView(row,at,new android.widget.LinearLayout.LayoutParams(-1,Ui.dp(this,76)));
        film.setVisibility(View.VISIBLE);
        pager.comparison=true;
    }
    private void handlePreviewFailure(){
        previews.failure=key->{
            if(awaiting==null||!ViewerPreviews.key(awaiting.item).equals(key))return;
            PendingPage retry=awaiting;
            cancelComparison();
            chrome.update(media,ids,index);
            if(compareGroup)((ViewerFilmstrip)findViewById(R.id.viewerFilmstrip)).recenter();
            if(stackStrip!=null)stackStrip.recenter();
            counter.setText(R.string.compare_retry);
            counter.setOnClickListener(v->{if(awaiting==null)stage(retry);});
        };
    }

    private void cancelComparison(){
        awaiting=null;
        if(progress!=null)progress.setVisibility(View.GONE);
        if(counter!=null&&shuffle==null)counter.setOnClickListener(null);
    }
    private void compareAt(int target){
        if(ids==null||target<0||target>=ids.length)return;
        if(target==index){
            cancelComparison();
            counter.setText((index+1)+" / "+ids.length);
            chrome.update(media,ids,index);
            ((ViewerFilmstrip)findViewById(R.id.viewerFilmstrip)).recenter();
            return;
        }
        Models.MediaItem item=viewerItem(ids[target]);
        if(item==null||item.offline||db.mediaState(item.id)!=0||item.hidden&&!com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp()){
            refreshFiles(true);
            return;
        }
        stage(new PendingPage(item,target,-1));
    }

    private void stage(PendingPage page){
        if(isDestroyed()||isFinishing()||media==null)return;
        cancelComparison();
        if(image.getDrawable()!=null&&previews.get(page.item)==null){
            // The previous bitmap, its ID, counter and actions stay together until the preview arrives.
            awaiting=page;
            boolean stackSwitch=page.version>=0||stackGrid
                    ||(media.stackId>0&&page.item.stackId==media.stackId);
            if(compareGroup&&!stackSwitch){
                slideHandler.postDelayed(()->{
                    if(awaiting!=page||stopped||isFinishing()||isDestroyed())return;
                    progress.setContentDescription(getString(R.string.compare_loading,page.index+1));
                    progress.setVisibility(View.VISIBLE);
                },350);
            }
            if(compareGroup){
                findViewById(R.id.btnPrev).setEnabled(page.index>0);
                findViewById(R.id.btnNext).setEnabled(page.index+1<ids.length);
            }
            // Promote a cold target without discarding already decoded gallery neighbors.
            var window=buildPreviewWindow(media,before,after,before2,after2,stackStrip,lastDirection);
            window.removeIf(item->item.id==page.item.id);
            window.add(0,page.item);
            previews.retain(window);
            return;
        }
        comparisonSwitch=true;
        try{
            if(page.version>=0){stackVersion=page.item.id;load(page.version);}
            else{index=page.index;load();}
        }finally{comparisonSwitch=false;}
    }

    private static boolean aligned(Models.MediaItem a,Models.MediaItem b){
        if(a==null||b==null||a.width<=0||a.height<=0||b.width<=0||b.height<=0)return false;
        double ratio=(double)a.width*b.height/((double)a.height*b.width);
        return Math.abs(ratio-1)<.015&&(a.width>a.height)==(b.width>b.height);
    }

    private void move(int delta) {
        if(ids==null||ids.length==0||delta==0)return;
        if(shuffle!=null){
            if(!shuffle.ready()||pager.animator!=null||pager.dragging)return;
            pauseShuffleTimer();
            if(index+delta>=ids.length){shuffleEnd();return;}
            if(index+delta<0){resetShuffleTimer();return;}
            if(Math.abs(delta)==1&&image.canPage()&&image.getDrawable()!=null)pager.go(delta);
            else shuffle.go(index+delta);
            return;
        }
        if(compareGroup){
            if(pager.animator!=null)pager.animator.end();
            int target=(awaiting==null?index:awaiting.index)+delta;
            if(awaiting==null&&Math.abs(delta)==1&&image.canPage()&&previewOf(delta<0?before:after)!=null)
                pager.go(delta);
            else compareAt(target);
            return;
        }
        int next=index+delta;
        if(next<0||next>=ids.length)return;
        if(media!=null&&media.video&&Math.abs(delta)==1)videoPlayer.stage.go(delta);
        else if(Math.abs(delta)==1)pager.go(delta);
        else{index=next;load();}
    }

    private void commitVideoPage(int delta){
        if(media==null||!media.video||ids==null)return;
        int next=index+delta;
        if(next<0||next>=ids.length)return;
        index=next;
        load();
    }

    private void toggleVideoControls(){
        boolean show=!controlsVisible||media!=null&&!media.offline&&!videoPlayer.controlsVisible();
        showControls(show);
        videoPlayer.setControls(show);
        rememberChrome();
    }
    private void toggleVideoInformation(){
        informationVisible=!informationVisible;
        refreshChrome();
        rememberChrome();
    }

    boolean hasCurrentMedia(){return media!=null;}
    int barColor(){return barColor;}
    void refreshChrome(){showControls(controlsVisible);}
    void toggleAllInformation(){boolean show=!(controlsVisible||informationVisible);informationVisible=show;showControls(show);rememberChrome();}
    private void rememberChrome(){
        getSharedPreferences("viewer",0).edit().putBoolean("controlsVisible",controlsVisible).putBoolean("informationVisible",informationVisible).apply();
    }
    void showControls(boolean visible){
        controlsVisible=visible;
        if(shuffleBar!=null)shuffleBar.visible(visible,shuffle.ready()&&media!=null&&image.getDrawable()!=null&&index+1==ids.length);
        if(stackStrip!=null)stackStrip.controls(visible,chrome.stackStripEnabled());
        if(chrome!=null)chrome.controls(visible);
        else{
            findViewById(R.id.viewerToolbar).setVisibility(visible?View.VISIBLE:View.GONE);
            findViewById(R.id.viewerBottom).setVisibility(visible?View.VISIBLE:View.GONE);
        }
        int background=visible?barColor:android.graphics.Color.BLACK;
        // Also paint the root padding behind transparent system bars on edge-to-edge windows.
        ((View)pager.getParent()).setBackgroundColor(background);
        getWindow().setNavigationBarColor(background);
        getWindow().setStatusBarColor(background);
        boolean light=GalleryTone.barInk(background)!=android.graphics.Color.WHITE;
        Ui.applySystemBarContrast(getWindow(),light,light);
        if(videoPlayer!=null)videoPlayer.insets();
        if(ids!=null&&ids.length==0){
            SlideChrome.vertical(findViewById(R.id.viewerBottom),false,1);
            findViewById(R.id.btnPrev).setVisibility(View.GONE);
            findViewById(R.id.btnNext).setVisibility(View.GONE);
        }
    }

    static List<Models.MediaItem> buildPreviewWindow(Models.MediaItem current,Models.MediaItem prev1,
            Models.MediaItem next1,Models.MediaItem prev2,Models.MediaItem next2,ViewerStackStrip strip,int direction){
        var window=new java.util.LinkedHashMap<Long,Models.MediaItem>();
        window.put(current.id,current);
        for(int distance=1;distance<=2;distance++){
            var previous=distance==1?prev1:prev2;
            var next=distance==1?next1:next2;
            var first=direction<0?previous:next;
            var second=direction<0?next:previous;
            if(first!=null)window.putIfAbsent(first.id,first);
            if(second!=null)window.putIfAbsent(second.id,second);
            if(strip!=null)for(var item:strip.neighborVersions(distance))window.putIfAbsent(item.id,item);
        }
        return new java.util.ArrayList<>(window.values());
    }

    private void retainPreviews(){
        retainPreviews(false);
    }
    private void retainPreviews(boolean decoded){
        if(media==null||awaiting!=null||previews==null)return;
        var window=buildPreviewWindow(media,before,after,before2,after2,stackStrip,lastDirection);
        // The replacement frame is already full quality. Keep any existing preview,
        // but do not start a second decode for the same image.
        if(decoded&&previews.get(media)==null)window.remove(0);
        previews.retain(window);
    }

    private void load(){ if(shuffle!=null)shuffle.changed();else load(-1); }

    private void load(int versionPosition){load(versionPosition,null);}
    private void load(int versionPosition,Models.MediaItem checked){
        load(versionPosition,checked,null);
    }
    private void load(int versionPosition,Models.MediaItem checked,android.graphics.drawable.Drawable prepared){
        PerformanceBudget.interaction();
        // A swipe supersedes a slower strip request, even if its preview arrives later.
        if(lastIndex!=index&&!comparisonSwitch)cancelComparison();
        int clickedVersion=lastIndex==index?versionPosition:-1;
        Models.MediaItem previous=media;
        if(lastIndex!=index){
            if(lastIndex>=0)lastDirection=index>lastIndex?1:-1;
            stackVersion=0;
        }
        lastIndex=index;
        Models.MediaItem representative=checked!=null?checked:viewerItem(ids[index]);
        Models.MediaItem alternate=stackVersion==0||stackVersion==ids[index]?null:viewerItem(stackVersion);
        media=alternate!=null&&representative!=null&&alternate.stackId>0&&alternate.stackId==representative.stackId
                ?alternate:representative;
        if(stackStrip==null&&(versionScope!=null||shuffle!=null)&&media!=null&&media.stackId>0&&!media.offline&&!media.video){
            stackStrip = new ViewerStackStrip(this,findViewById(R.id.viewerBottom),versionScope,(id,position) -> {
                if(media==null)return;
                if(media.id==id){cancelComparison();stackStrip.recenter();retainPreviews();return;}
                if(shuffle!=null){shuffle.version(id);return;}
                if(stackGrid||compareGroup){
                    pager.interruptPage();
                    if(position<ids.length&&ids[position]==id){compareAt(position);return;}
                    for(int i=0;i<ids.length;i++)if(ids[i]==id){compareAt(i);return;}
                    refreshFiles(true);
                    return;
                }
                Models.MediaItem target=viewerItem(id);
                if(target!=null&&target.stackId==media.stackId)stage(new PendingPage(target,index,position));
                else refreshFiles(true);
            });
            stackStrip.onCoverChanged(this::onFilesChanged);
            if(shuffle==null)stackStrip.onGroupReady(this::retainPreviews);
            stackStrip.controls(controlsVisible,chrome.stackStripEnabled());
        }
        if(stackStrip!=null)stackStrip.load(media,stackGrid?index:clickedVersion,stackGrid?ids:inlineOrder);
        inlineOrder=null;
        actionsEnabled(media!=null);
        if (media == null) {
            finish();
            return;
        }
        if(shuffle==null){
            title.setText(media.name);
            MarqueeTitleUi.reset(title);
        }else shuffleBar.position(index,ids.length);
        findViewById(R.id.btnDelete).setContentDescription(media.video?"删除视频":"删除图片");
        findViewById(R.id.btnInfo).setContentDescription(media.video?"视频详情":"图片详情");
        findViewById(R.id.btnPrev).setContentDescription(media.video?"上一个媒体":getString(R.string.compare_previous));
        findViewById(R.id.btnNext).setContentDescription(media.video?"下一个媒体":getString(R.string.compare_next));
        if(shuffle==null)counter.setText(searchPreview?"单图预览":(index + 1) + " / " + ids.length);
        if(reviewCheck!=null&&reviewPicks!=null){
            bindReviewBookmark(media);
            reviewCheck.setChecked(reviewPicks.contains(media.id));
            reviewCheck.setVisibility(View.VISIBLE);
        }
        if(getIntent().getBooleanExtra("slideshow",false)&&!autoSlideshowStarted){autoSlideshowStarted=true;toggleSlideshow();}
        fav.setText(media.favorite ? "♥" : "♡");
        if(chrome!=null){chrome.update(media,ids,index);chrome.controls(controlsVisible);}
        if(tagSheet!=null&&tagSheet.isShowing())tagSheet.bindMedia(media,index,ids.length);
        rating.setText(media.rating == 0 ? "☆" : "★" + media.rating);
        // A tap in the version strip changes only the current photo, not its gallery neighbours.
        if(clickedVersion<0||shuffle!=null){
            before=index>0?viewerItem(ids[index-1]):null;
            after=index+1<ids.length?viewerItem(ids[index+1]):null;
            before2=!compareGroup&&index>1?viewerItem(ids[index-2]):null;
            after2=!compareGroup&&index+2<ids.length?viewerItem(ids[index+2]):null;
        }
        retainPreviews(prepared!=null);
        String version=ViewerPreviews.key(media);
        if(prepared==null&&version.equals(displayedVersion)&&fullLoaded&&!media.offline){updatePreviews();return;}
        requireSharpPreview=comparisonSwitch;
        displayedVersion=version;
        progress.setVisibility(View.GONE);

        final int token=++loadGeneration;
        final String uri=media.uri;
        clearPendingFull();
        if(imageTask!=null){imageTask.cancel(true);io.getQueue().clear();io.purge();}
        // A new shuffle round was decoded off the UI thread while the old one stayed visible.
        if(prepared!=null){
            image.setMemoryKey(version);
            fullLoaded=true;
            previewUpgraded=true;
            replaceImage(prepared,false);
            if(prepared instanceof android.graphics.drawable.Animatable animation)animation.start();
            updatePreviews();
            return;
        }
        android.graphics.drawable.Drawable arriving=previous!=null&&previous.video
                ?videoPlayer.stage.arrivingPreview():pager.arrivingPreview();
        Bitmap sharp=previews.get(media);
        android.graphics.drawable.Drawable initial=sharp!=null
                ?new android.graphics.drawable.BitmapDrawable(getResources(),sharp)
                :comparisonSwitch?null:arriving;
        if(initial==null&&!comparisonSwitch)initial=previewOf(media);
        fullLoaded=false;
        previewUpgraded=sharp!=null;
        if(media.video){
            int position=restoredVideoId==media.id?restoredVideoPosition:0;
            restoredVideoId=0;
            restoredVideoPosition=0;
            boolean sameVideo=previous!=null&&previous.video&&previous.id==media.id;
            if(sameVideo)position=videoPlayer.position();
            boolean continuePlayback=sameVideo&&videoPlayer.wantsPlayback();
            releaseImage();
            pager.setVisibility(View.GONE);
            pager.neighbors(false,false,null,null);
            videoPlayer.bind(media,position,continuePlayback,initial);
            updatePreviews();
            fullLoaded=!media.offline;
            if(media.offline)Ui.toast(this,"文件暂不可访问，请重新授权并扫描");
        }else{
            videoPlayer.hide();
            pager.setVisibility(View.VISIBLE);
            if(media.offline){
                releaseImage();
                updatePreviews();
                Ui.toast(this,"文件暂不可访问，请重新授权并扫描");
                return;
            }
            image.setMemoryKey(compareGroup?null:version);
            if(initial!=null||previous==null||previous.id!=media.id)
                replaceImage(initial,initial!=null&&comparisonSwitch&&aligned(previous,media));
            updatePreviews();
            if(!stackGrid&&!comparisonSwitch&&!compareGroup){
                image.postDelayed(()->{
                    if(token==loadGeneration&&awaiting==null&&!isFinishing()&&image.getDrawable()==null)
                        progress.setVisibility(View.VISIBLE);
                },150);
            }
            decodeRequest=new Runnable(){public void run(){
                if(token!=loadGeneration||isFinishing()||isDestroyed())return;
                if(stopped)return;
                if(pager.interacting()){slideHandler.postDelayed(this,40);return;}
                decodeRequest=null;imageTask=io.submit(()->{
                android.graphics.drawable.Drawable drawable=null;
                try{drawable=TiledDrawable.open(getApplicationContext(),Uri.parse(uri));}catch(Exception|OutOfMemoryError ignored){}
                final android.graphics.drawable.Drawable result=drawable;
                runOnUiThread(()->{
                    if(token!=loadGeneration||isFinishing()||isDestroyed()){if(result instanceof TiledDrawable)((TiledDrawable)result).close();if(result instanceof android.graphics.drawable.Animatable)((android.graphics.drawable.Animatable)result).stop();return;}
                    if(result==null){
                        if(awaiting==null){
                            progress.setVisibility(View.GONE);
                            if(shuffle!=null)shuffleFailure();
                            else Ui.toast(ViewerActivity.this,"无法读取图片，请检查格式和目录权限");
                        }
                        return;
                    }
                    pendingFull=result;upgrade.run();
                });
            });
            }};slideHandler.postDelayed(decodeRequest,clickedVersion>=0||comparisonSwitch?0:160);
        }
    }
    private void actionsEnabled(boolean enabled){
        for(int id:new int[]{R.id.btnDelete,R.id.btnInfo,R.id.btnFav,R.id.btnRating,R.id.btnTag,R.id.btnMoreViewer,R.id.btnPrev,R.id.btnNext,R.id.btnViewerPanel})findViewById(id).setEnabled(enabled);
    }
    private android.graphics.drawable.Drawable previewOf(Models.MediaItem item){
        if(item==null||item.offline)return null;
        Bitmap bitmap=previews.get(item);
        if(bitmap==null&&!stackGrid&&!compareGroup&&!(requireSharpPreview&&item==media))bitmap=ThumbnailLoader.get(this).peek(item,320);
        return bitmap==null?null:new android.graphics.drawable.BitmapDrawable(getResources(),bitmap);
    }

    private String positionKey(Models.MediaItem item){
        return item==null||compareGroup||item.video||item.offline?null:ViewerPreviews.key(item);
    }

    private VideoStage.Page videoPage(Models.MediaItem item,android.graphics.drawable.Drawable artwork){
        return item==null?null:new VideoStage.Page(artwork,item.video&&!item.offline,positionKey(item));
    }

    void updatePreviews(){
        if(media==null||pager==null||previews==null||historyExpired())return;
        if(shuffle!=null&&!shuffle.ready())return;
        if(awaiting!=null){
            PendingPage page=awaiting;
            if(previews.get(page.item)!=null&&!stopped)stage(page);
            return;
        }
        android.graphics.drawable.Drawable left=previewOf(before),right=previewOf(after);
        if(media.video){
            videoPlayer.stage.neighbors(videoPage(before,left),videoPage(after,right));
            videoPlayer.stage.fillPoster(previewOf(media));
        }else{
            pager.neighbors(index>0,index+1<ids.length,left,right,positionKey(before),positionKey(after));
            if(image.getDrawable()==null){
                android.graphics.drawable.Drawable current=previewOf(media);
                if(current!=null){
                    image.setImageDrawable(current);
                    previewUpgraded=previews.get(media)!=null;
                    if(shuffle!=null)shuffledFrame();
                }
            }else upgradePreview();
        }
    }

    private final Runnable retryPreview=this::upgradePreview;
    private void upgradePreview(){
        slideHandler.removeCallbacks(retryPreview);
        if(stopped||media==null||media.video||fullLoaded||previewUpgraded||awaiting!=null)return;
        Bitmap sharper=previews.get(media);
        if(sharper==null)return;
        if(pager.interacting()){
            slideHandler.postDelayed(retryPreview,32);
            return;
        }
        previewUpgraded=true;
        replaceImage(new android.graphics.drawable.BitmapDrawable(getResources(),sharper),true);
    }

    private Bitmap decode(String uri) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = getContentResolver().openInputStream(Uri.parse(uri))) {
                BitmapFactory.decodeStream(in, null, bounds);
            }
            int max = 2048;
            int sample = 1;
            while (bounds.outWidth / sample > max || bounds.outHeight / sample > max) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            try (InputStream in = getContentResolver().openInputStream(Uri.parse(uri))) {
                return BitmapFactory.decodeStream(in, null, opts);
            }
        } catch (Exception e) {
            return null;
        }
    }

    boolean blockedViewerAction() {
        return readOnly() || shuffle!=null && (image.getDrawable()==null || pager.animator!=null
                || pager.dragging || pager.waitingForPage);
    }

    private void toggleFavorite() {
        if(blockedViewerAction())return;
        if(media==null)return;
        media.favorite = !media.favorite;
        db.setFavorite(media.id, media.favorite);
        if(shuffle!=null)shuffle.editedFavorite(media.id,!media.favorite);
        fav.setText(media.favorite ? "♥" : "♡");
        if(chrome!=null){chrome.update(media,ids,index);chrome.controls(controlsVisible);}
        export();
    }

    private void setRating() {
        if(!ratingReady()||blockedViewerAction())return;
        if(media==null)return;
        final long ratingId=media.id;
        android.widget.PopupMenu popup=new android.widget.PopupMenu(this,findViewById(R.id.btnRating));
        String[] labels={"清除评级","1","2","3","4","5"};for(int n=0;n<labels.length;n++)popup.getMenu().add(0,n,n,labels[n]);
        popup.setOnMenuItemClickListener(item->{if(media!=null&&media.id==ratingId&&!readOnly())quickRating(item.getItemId());return true;});popup.show();
    }

    void openQuickTagSheet() {
        if(blockedViewerAction()||media==null||ids==null||ids.length==0)return;
        pauseShuffleTimer();
        View rootView=((android.view.ViewGroup)findViewById(android.R.id.content)).getChildAt(0);
        if(!(rootView instanceof android.view.ViewGroup))return;
        if(tagSheet==null){
            tagSheet=new ViewerTagSheet(this,db,this::move,this::tag,(mediaId,tagNames)->{
                if(media!=null&&media.id==mediaId&&chrome!=null){
                    if(shuffle!=null)shuffle.editedTags();
                    chrome.updateTags(mediaId,tagNames);
                }
            },this::resetShuffleTimer);
        }
        tagSheet.show((android.view.ViewGroup)rootView,media,index,ids.length);
    }

    ViewerTagSheet tagSheetForTest() {
        return tagSheet;
    }

    private void tag() {
        if(blockedViewerAction())return;
        if(media==null)return;
        TagEditorActivity.open(this,java.util.Collections.singletonList(media.id),index>0?ids[index-1]:0,false);
    }

    boolean showingSearchItem(long id){return media!=null&&media.id==id&&!searchPreview&&!stopped&&!isFinishing()&&!isDestroyed();}
    private void info(){
        if(media!=null&&!searchPreview)MediaDetails.show(this,media.id);
    }

    private void share() {
        if(blockedViewerAction())return;
        if(media==null||media.hidden)return;
        try {
            Intent it = new Intent(Intent.ACTION_SEND);
            String mime=media.mime;
            it.setType(media.video?(mime!=null&&mime.startsWith("video/")?mime:"video/*")
                    :mime==null||mime.isEmpty()?"image/*":mime);
            Uri uri=ShareProvider.shareUri(this,media);
            it.putExtra(Intent.EXTRA_STREAM, uri);
            it.setClipData(android.content.ClipData.newRawUri(media.video?"视频":"图片",uri));
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(it, "分享"));
        } catch (Exception e) {
            Ui.toast(this, "没有可分享的应用");
        }
    }

    private void delete(){
        if(blockedViewerAction())return;
        if(media==null)return;
        TrashUi.confirm(this,java.util.Collections.singletonList(media.id));
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==TagEditorActivity.REQUEST&&result==RESULT_OK){
            if(shuffle!=null)shuffle.editedTags();
            load();
            if(tagSheet!=null&&tagSheet.isShowing())tagSheet.reloadCatalog();
        }
    }

    private void export(){MetadataQueue.changed(this);}

    boolean ratingReady(){
        return media!=null&&!stopped&&!isFinishing()&&!isDestroyed()&&!writingRating&&awaiting==null
                &&!searchPreview&&!getIntent().getBooleanExtra("readOnlyReview",false)
                &&!pager.interacting()&&!pager.waitingForPage
                &&(!media.video||videoPlayer.stage.animation==null)
                &&(shuffle==null||shuffle.ready()&&image.getDrawable()!=null);
    }

    void quickRating(int value){
        if(!ratingReady())return;
        var target=media;
        int stars=Math.max(0,Math.min(5,value)),before=target.rating;
        int generation=loadGeneration,cycle=foregroundCycle;
        var scope=FileTaskMedia.stamp(this);
        boolean advancePage=!target.video&&getSharedPreferences("display",0).getBoolean("advanceRating",false);
        boolean random=shuffle!=null;
        writingRating=true;
        TaskUi.quickWriteWorker.execute(()->{
            boolean saved=false;
            try{
                if(scope.epoch()==viewerEpoch)
                    saved=db.rateDisplayed(target,before,stars,scope,random);
            }catch(RuntimeException unavailable){
                android.util.Log.w("Viewer","Rating not committed: "+unavailable.getClass().getSimpleName());
            }
            boolean ok=saved;
            runOnUiThread(()->{
                writingRating=false;
                if(isDestroyed()||isFinishing())return;
                if(!ok){
                    if(media==target&&chrome!=null)chrome.updateRating(target);
                    if(!stopped)Ui.toast(this,"评分未保存，请确认图片仍可用后重试");
                    return;
                }
                if(!scope.current(this))return;
                if(random&&before!=stars)shuffle.editedRating(target.id,before,stars);
                if(generation!=loadGeneration||media!=target)return;
                target.rating=stars;
                rating.setText(stars==0?"☆":"★"+stars);
                if(chrome!=null)chrome.updateRating(target);
                if(advancePage&&cycle==foregroundCycle&&ratingReady())move(1);
            });
        });
    }
    void jumpTo(int position){
        if(ids==null||position<0||position>=ids.length)return;
        if(compareGroup){pager.interruptPage();compareAt(position);}
        else if(position!=index)move(position-index);
    }
    @Override public boolean onKeyDown(int key,android.view.KeyEvent event){
        if((compareGroup||shuffle!=null)&&(key==android.view.KeyEvent.KEYCODE_DPAD_LEFT||key==android.view.KeyEvent.KEYCODE_DPAD_RIGHT)){
            move(key==android.view.KeyEvent.KEYCODE_DPAD_LEFT?-1:1);
            return true;
        }
        return super.onKeyDown(key,event);
    }
    void toggleSlideshow(){
        if(media==null)return;
        slideshow=!slideshow;
        slideHandler.removeCallbacks(advance);
        if(slideshow){
            if(shuffle!=null){resetShuffleTimer();if(!slideshow)return;}
            else slideHandler.postDelayed(advance,getSharedPreferences("display",0).getInt("slideSeconds",5)*1000L);
        }
        Ui.toast(this,slideshow?"幻灯片已开始":"幻灯片已停止");
    }
    void fileAction(String action){if(media==null||readOnly())return;java.util.List<Long> ids=java.util.Collections.singletonList(media.id);if(action==null)FileActionUi.show(this,ids);else FileActionUi.perform(this,ids,action);}
    private void editModifiedTime(){
        Models.MediaItem item=media;
        long epoch=FileJobs.epoch(this);
        DateTimePickerUi.modifiedTime(this,item.name,item.dateModified,result->{
            android.content.Context context=getApplicationContext();
            TaskUi.notice(this,"修改时间",progress->{
                new FileOperations(context).changeModifiedTime(item,result,epoch);
                context.sendBroadcast(new Intent(context.getPackageName()+".FILES_CHANGED").setPackage(context.getPackageName()));
                return "最近修改时间已更新";
            },null);
        });
    }
    private void saveVideoCover(Models.MediaItem target,boolean reset){
        if(media!=target||!target.video||target.offline||readOnly())return;
        int millis=reset?0:Math.max(0,videoPlayer.position());
        long id=target.id;
        TaskUi.worker.execute(()->{
            try{
                db.setVideoCoverFrame(id,millis);
            }catch(RuntimeException error){
                runOnUiThread(()->{
                    if(!isFinishing()&&!isDestroyed())Ui.toast(this,"视频封面保存失败，请重试");
                });
                return;
            }
            runOnUiThread(()->{
                com.animeshelf.app.grid.MediaRecyclerAdapter.videoCoverChanged(id,millis);
                if(isFinishing()||isDestroyed())return;
                for(var row:new Models.MediaItem[]{media,before,after,before2,after2})
                    if(row!=null&&row.id==id)row.coverFrameMs=millis;
                if(media==null||media.id!=id)return;
                ViewerFilmstrip film=findViewById(R.id.viewerFilmstrip);
                if(film.getVisibility()==View.VISIBLE)film.showImage(this,media,ids,index);
                retainPreviews();
                String time=VideoPlayer.format(millis);
                if(millis<600000)time="0"+time;
                Ui.toast(this,millis==0?"已恢复默认首帧封面":"已将 "+time+" 设为视频封面");
            });
        });
    }

    void more(){
        if(blockedViewerAction())return;
        if(media==null||shuffleMenu!=null||shuffle!=null&&shuffle.editing())return;
        android.widget.PopupMenu menu=new android.widget.PopupMenu(this,findViewById(R.id.btnMoreViewer));
        android.view.Menu items=menu.getMenu();
        items.setGroupDividerEnabled(true);
        if(shuffle!=null){
            if(!shuffle.state.session.child)items.add(0,21,0,"范围筛选");
            shuffleMenu=menu;
            pauseShuffleTimer();
            menu.setOnDismissListener(closed->{
                if(shuffleMenu!=closed)return;
                shuffleMenu=null;
                resetShuffleTimer();
            });
        }
        LibraryQuery source=LibraryQuery.parse(getIntent().getStringExtra("query"));
        if(!media.video&&!media.offline)items.add(1,14,1,"以图搜图");
        if (OnlineImageSearch.eligible(media) && !"trash".equals(source.filter)) {
            items.add(1,22,2,OnlineImageSearch.LABEL);
            if (OnlineImageSearch.direct(this)) items.add(1,23,3,"网络搜图设置");
        }
        items.add(6,1,4,"移动");
        items.add(6,0,5,"复制");
        items.add(6,2,6,"重命名");
        items.add(2,5,10,"保存元数据");
        items.add(2,6,11,"还原磁盘上的元数据");
        items.add(2,4,12,"添加到普通相册");
        String coverAction=CategoryCovers.currentAction(source);
        if(coverAction!=null)items.add(2,7,13,coverAction);
        Models.MediaItem menuTarget=media;
        var bookmarkScope=PictureBookmarks.scope(this);
        boolean addBookmark=!media.video&&!media.offline&&(!media.hidden||bookmarkScope.allowHidden())
                &&!PictureBookmarks.contains(db,media.id);
        if(!media.video&&!media.offline&&(!media.hidden||bookmarkScope.allowHidden()))
            items.add(2,PictureBookmarks.MENU,13,addBookmark?"添加到图片书签":"移除图片书签");
        if(media.video&&!media.offline){
            items.add(2,19,14,"将当前帧设为视频封面");
            if(media.coverFrameMs>0)items.add(2,20,15,"恢复默认首帧封面");
        }
        if(!media.video&&!media.offline){
            items.add(3,18,19,"旋转与翻转");
            items.add(3,3,20,"裁剪");
        }
        if(!media.offline)items.add(3,15,21,"修改时间");
        items.add(3,9,22,"在文件夹中显示");
        items.add(4,12,30,"幻灯片放映");
        if(!media.hidden)items.add(4,10,31,"分享");
        if(!media.offline){
            if(!media.video&&!media.hidden)items.add(4,13,32,"移入加密保险箱");
            String hideLabel=media.hidden?"取消隐藏（恢复外部可见）":media.video?"隐藏此视频":"隐藏此图片";
            items.add(4,media.hidden?17:16,33,hideLabel);
        }
        menu.setOnMenuItemClickListener(item->{if(media==null||shuffle!=null&&(shuffleMenu!=menu||media!=menuTarget||readOnly()))return false;java.util.List<Long> current=java.util.Collections.singletonList(media.id);switch(item.getItemId()){
            case PictureBookmarks.MENU:
                if(media==menuTarget&&viewerEpoch==bookmarkScope.stamp().epoch()&&!readOnly()){
                    PictureBookmarks.submit(this,bookmarkScope,current,PictureBookmarks.proofs(List.of(menuTarget)),
                            addBookmark,result->{if(!addBookmark&&PictureBookmarks.page(source))refreshFiles(true);});
                }
                break;
            case 22:case 23:
                if (media==menuTarget && !readOnly()) {
                    slideshow=false;
                    slideHandler.removeCallbacks(advance);
                    closeOnline();
                    online=OnlineImageSearch.start(this,menuTarget,viewerEpoch,null,null,null,
                            item.getItemId()==23,()->!stopped && media==menuTarget && !readOnly());
                }
                break;
            case 21:shuffle.settings();break;
            case 19:saveVideoCover(menuTarget,false);break;
            case 20:saveVideoCover(menuTarget,true);break;
            case 15:editModifiedTime();break;
            case 18:
                long rotatedId=media.id;
                RotateSheet.show(this,media,image,()->{
                    if(media!=null&&media.id==rotatedId)refreshFiles(false);
                });
                break;
            case 16:changeHidden(true);break;
            case 17:changeHidden(false);break;
            case 14:startActivity(new Intent(this,com.animeshelf.app.imagesearch.ImageSearchActivity.class)
                    .putExtra("imageSearchSource",media.id));break;
            case 0:fileAction("copy");break;case 1:fileAction("move");break;case 2:fileAction("rename");break;case 3:startActivity(new Intent(this,EditorActivity.class).putExtra("id",media.id));break;
            case 4:AsyncBatch.album(this,current,this::load);break;case 5:SelectionActions.metadata(this,current,false,this::load);break;case 6:SelectionActions.metadata(this,current,true,this::load);break;
            case 13:VaultActivity.fromGallery(this,current);break;case 10:share();break;case 11:delete();break;case 12:toggleSlideshow();break;case 7:CategoryCovers.current(this,source,media.id,()->{});break;case 8:info();break;
            case 9:LibraryQuery q=new LibraryQuery();q.mode="folder";q.folder=media.volume+"|"+FolderUtils.normalize(media.relativePath);startActivity(new Intent(this,GalleryActivity.class).putExtra("mode","folder").putExtra("folderPath",q.folder).putExtra("query",q.json()).putExtra("title",media.relativePath));break;
        }return true;});menu.show();
    }
    private void changeHidden(boolean hide) {
        long id=media.id;
        boolean video=media.video;
        com.animeshelf.app.hidden.HiddenUi.viewer(this,id,hide,video,
                ()->{if(video&&videoPlayer!=null&&media!=null&&media.id==id)videoPlayer.stopAndReleaseCurrent();},
                ()->{
                    if(!hide){refreshFiles(true);return;}
                    if(com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp())load();
                    else if(ids==null||ids.length==0)finish();
                    else {finishIfHiddenEmptiesViewer=true;refreshFiles(true);}
                },
                ()->{if(video&&media!=null&&media.id==id)load();});
    }

    @Override protected void onSaveInstanceState(Bundle out){
        out.putBoolean("emptyViewer",ids!=null&&ids.length==0);
        out.putBoolean("controlsVisible",controlsVisible);
        out.putBoolean("informationVisible",informationVisible);
        out.putInt("index",index);
        if(ids!=null&&index>=0&&index<ids.length){
            out.putLong("currentId",ids[index]);
            if(compareGroup){
                long[] around=new long[Math.min(16,ids.length-1)];
                int n=0;
                for(int step:new int[]{1,-1})for(int i=index+step;i>=0&&i<ids.length&&n<around.length;i+=step)around[n++]=ids[i];
                out.putLongArray("neighbors",around);
            }
        }else out.putLong("currentId",getIntent().getLongExtra("selectedId",0));
        out.putLong("stackVersion",stackVersion);
        out.putLong("viewerEpoch",viewerEpoch);
        if(reviewSelection!=null)try{out.putString(REVIEW_SELECTION,saveReviewPicks());}
        catch(IllegalStateException error){out.putString(REVIEW_SELECTION,reviewSelection);}
        if(videoPlayer!=null)out.putFloat("videoSpeed",videoPlayer.speed());
        if(videoPlayer!=null&&media!=null&&media.video){
            out.putLong("videoId",media.id);
            out.putInt("videoPosition",videoPlayer.position());
        }
        super.onSaveInstanceState(out);
    }
    private boolean finishIfHiddenEmptiesViewer;

    void advanceAfterDelete(){
        if(ids==null||ids.length==0){showEmptyViewer();return;}
        refreshFiles(true);
    }

    static boolean canPreviewSearch(AppDatabase db,String query,long id,String revision,android.os.CancellationSignal cancel){
        cancel.throwIfCanceled();
        if(id<=0||revision==null||!revision.equals(BrowseIndexCache.revision(db)))return false;
        LibraryQuery source=LibraryQuery.parse(query);
        if(!"globalSearch".equals(source.mode)||!source.rule.startsWith("live:"))return false;
        source.searchSignal=cancel;
        // Check the selected member, not the folded order or all ids. Reuse the live hidden/pending predicates.
        SmartRule.Sql scope=source.whereForIds(db);
        try(var cursor=db.getReadableDatabase().rawQuery("SELECT 1 FROM media m NOT INDEXED WHERE m.id="+id+
                " AND m.deleted=0 AND ("+scope.where+")",scope.args.toArray(new String[0]),cancel)){
            return cursor.moveToFirst()&&revision.equals(BrowseIndexCache.revision(db));
        }
    }

    private void refreshSearchPreview(){
        if(stopped||isFinishing())return;
        if(previewCheck!=null)previewCheck.cancel();
        android.os.CancellationSignal cancel=previewCheck=new android.os.CancellationSignal();
        long id=getIntent().getLongExtra("selectedId",0);
        String revision=getIntent().getStringExtra("searchRevision"),query=getIntent().getStringExtra("query");
        filesWorker.getQueue().clear();
        filesWorker.execute(()->{
            Models.MediaItem item=null;
            try{
                if(canPreviewSearch(db,query,id,revision,cancel)){
                    item=db.getMedia(id);
                    if(!revision.equals(BrowseIndexCache.revision(db)))item=null;
                }
            }catch(Exception invalid){/* Fail closed. Never substitute another result. */}
            Models.MediaItem checked=item;
            runOnUiThread(()->{
                if(stopped||isFinishing()||isDestroyed()||cancel.isCanceled()||cancel!=previewCheck)return;
                if(checked==null||checked.hidden&&!com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp()){
                    Ui.toast(this,"图片已不可用，请重新选择");finish();return;
                }
                findViewById(android.R.id.content).setVisibility(View.VISIBLE);
                if(media==null){ids=new long[]{id};index=0;load(-1,checked);}
            });
        });
    }

    @Override protected void onFilesChanged(){
        if(historyExpired())return;
        if(shuffle!=null)shuffle.changed();
        else if(searchPreview)refreshSearchPreview();
        else if(bookmarkView){
            // A selection token records order, not permission. Recheck neighbours
            // as well as the current image before showing a resumed bookmark view.
            if(!stopped&&bookmarkLibraryCurrent())refreshFiles(true);
        }else if(media!=null)refreshFiles(false);
    }

    private void refreshFiles(boolean forcePrune){
        if(shuffle!=null){shuffle.changed();return;}
        if(awaiting!=null)cancelComparison();
        inlineOrder=null;
        if(stackStrip!=null)stackStrip.load(null,-1);
        long[] snapshot=ids;
        if(snapshot==null||snapshot.length==0)return;
        long requestedId=stackVersion>0?stackVersion:snapshot[index];
        if(!compareGroup&&stackStrip!=null&&media!=null&&media.stackId>0&&!getIntent().getBooleanExtra("slideshow",false)){
            refreshStackFiles(snapshot,media.id);
            return;
        }
        int token=++filesGeneration;
        if(fileRefresh!=null)fileRefresh.cancel(true);
        filesWorker.getQueue().clear();
        String query=getIntent().getStringExtra("query");
        fileRefresh=filesWorker.submit(()->{
            try{
                if(playlist!=null){
                    // A selected slideshow is bounded to the exact verified identities. Never fall
                    // through to the unfiltered gallery query after a file change or app switch.
                    playlist.batch().require(this,List.of(requestedId));
                    runOnUiThread(()->{
                        if(stopped||!currentFileRefresh(token,snapshot))return;
                        if(media==null||media.id!=requestedId){onFilesChanged();return;}
                        findViewById(android.R.id.content).setVisibility(View.VISIBLE);
                        load();
                    });
                    return;
                }
                LibraryQuery source=LibraryQuery.parse(query);
                boolean scoped=tracksLibraryScope(source);
                if(compareGroup){applyLiveSelection(token,snapshot,source);return;}
                Models.MediaItem current=forcePrune?null:viewerItem(requestedId);
                if(current!=null&&(scoped?source.contains(db,requestedId):db.mediaState(requestedId)==0
                        &&(!current.hidden||com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp()))){
                    runOnUiThread(()->{
                        if(!currentFileRefresh(token,snapshot))return;
                        if(media==null||media.id!=requestedId){onFilesChanged();return;}
                        if(!ViewerPreviews.key(current).equals(displayedVersion)||!current.name.equals(media.name)
                                ||current.rating!=media.rating||current.favorite!=media.favorite||current.offline!=media.offline)load();
                    });
                    return;
                }
                applyLiveSelection(token,snapshot,scoped?source:null);
            }catch(Exception error){
                if(!Thread.currentThread().isInterrupted())runOnUiThread(()->{
                    if(currentFileRefresh(token,snapshot)){
                        Ui.toast(this,SidecarManager.message(error));
                        if(playlist!=null||bookmarkView)finish();
                    }
                });
            }
        });
    }

    private void refreshStackFiles(long[] snapshot,long displayed){
        int token=++filesGeneration;
        if(fileRefresh!=null)fileRefresh.cancel(true);
        filesWorker.getQueue().clear();
        LibraryQuery source=LibraryQuery.parse(getIntent().getStringExtra("query"));
        int previous=index;
        fileRefresh=filesWorker.submit(()->{
            Models.MediaItem item=viewerItem(displayed);
            List<Long> visible=source.ids(db);
            if(Thread.currentThread().isInterrupted())return;
            int found=visible.indexOf(displayed);
            long alternative=0;
            if(found<0&&item!=null&&item.stackId>0){
                List<StackRepository.VersionGroup> groups=new StackRepository(db).groups(List.of(item.stackId),source);
                if(!groups.isEmpty()){
                    StackRepository.VersionGroup group=groups.get(0);
                    found=visible.indexOf(group.cover());
                    if(found<0){
                        // Preserve version order even when several members survive a filter change.
                        java.util.Map<Long,Integer> positions=new java.util.HashMap<>();
                        for(Models.MediaItem member:group.images())positions.put(member.id,-1);
                        for(int i=0;i<visible.size();i++){
                            Long id=visible.get(i);
                            if(positions.containsKey(id))positions.put(id,i);
                        }
                        for(Models.MediaItem member:group.images()){
                            Integer position=positions.get(member.id);
                            if(position!=null&&position>=0){found=position;break;}
                        }
                    }
                    if(found>=0&&group.images().stream().anyMatch(m->m.id==displayed))alternative=displayed;
                }
            }
            int next=found>=0?found:Math.min(previous,visible.size()-1);
            long choice=alternative;
            long[] refreshed=visible.stream().mapToLong(Long::longValue).toArray();
            runOnUiThread(()->{
                if(!currentFileRefresh(token,snapshot))return;
                if(media==null)return;
                // The gallery array is unchanged by swipes and in-stack taps. Re-resolve the new
                // selection against the live query instead of navigating back to the old photo.
                if(index!=previous||media.id!=displayed){
                    refreshStackFiles(snapshot,media.id);
                    return;
                }
                if(!installRefreshedIds(refreshed))return;
                index=next;
                lastIndex=next;
                stackVersion=choice;
                load();
            });
        });
    }

    private boolean bookmarkLibraryCurrent(){
        if(java.util.Objects.equals(viewerEpoch,db.cachedFileEpoch()))return true;
        findViewById(android.R.id.content).setVisibility(View.INVISIBLE);
        finish();
        return false;
    }

    private boolean currentFileRefresh(int token,long[] snapshot){
        return token==filesGeneration&&ids==snapshot&&!isFinishing()&&!isDestroyed()
                &&(!bookmarkView||!stopped&&bookmarkLibraryCurrent());
    }

    private void applyLiveSelection(int token,long[] snapshot,LibraryQuery scope){
        SmartRule.Sql filter=scope==null?new SmartRule.Sql("m.deleted=0"+com.animeshelf.app.hidden.HiddenSql.visibilityClause("m","all")
                +com.animeshelf.app.hidden.HiddenSql.notPending("m"),java.util.Collections.emptyList()):scope.where(db);
        String from=scope==null?"media m":bookmarkView?"media m NOT INDEXED":scope.from();
        java.util.Set<Long> live=new java.util.HashSet<>();
        try(android.database.Cursor rows=db.getReadableDatabase().rawQuery("SELECT m.id FROM "+from+" WHERE "+filter.where,
                filter.args.toArray(new String[0]))){
            while(rows.moveToNext()){
                if(Thread.currentThread().isInterrupted())return;
                live.add(rows.getLong(0));
            }
        }

        long[] kept=new long[snapshot.length];
        int[] positions=new int[snapshot.length];
        int count=0;
        for(int n=0;n<snapshot.length;n++){
            positions[n]=count;
            if(live.contains(snapshot[n]))kept[count++]=snapshot[n];
        }
        long[] visible=java.util.Arrays.copyOf(kept,count);
        runOnUiThread(()->{
            if(!currentFileRefresh(token,snapshot))return;
            if(compareGroup&&!live.contains(snapshot[index]))Ui.toast(this,getString(R.string.compare_unavailable));
            index=Math.min(positions[index],visible.length-1);
            if(bookmarkView && stackVersion!=0){
                if(live.contains(stackVersion))lastIndex=index;
                else stackVersion=0;
            }
            if(installRefreshedIds(visible))load();
        });
    }

    private boolean installRefreshedIds(long[] visible){
        if(bookmarkView)findViewById(android.R.id.content).setVisibility(View.VISIBLE);
        ids=visible;
        boolean finishEmpty=finishIfHiddenEmptiesViewer;
        finishIfHiddenEmptiesViewer=false;
        if(visible.length>0)return true;
        if(finishEmpty)finish();else showEmptyViewer();
        if(compareGroup){finish();return false;}
        return false;
    }

    private void showEmptyViewer(){
        ++loadGeneration;clearPendingFull();if(imageTask!=null){imageTask.cancel(true);io.getQueue().clear();io.purge();}videoPlayer.hide();releaseImage();pager.neighbors(false,false,null,null);previews.retain(java.util.Collections.emptyList());media=null;before=null;after=null;lastIndex=-1;displayedVersion="";fullLoaded=false;previewUpgraded=false;slideshow=false;slideHandler.removeCallbacksAndMessages(null);actionsEnabled(false);
        before2=null;after2=null;
        if(stackStrip!=null)stackStrip.load(null,-1);
        if(reviewCheck!=null){reviewCheck.setVisibility(View.GONE);reviewBookmark.setVisibility(View.GONE);bookmarkGeneration++;}
        title.setText("");counter.setText("0 / 0");SlideChrome.vertical(findViewById(R.id.viewerBottom),false,1);findViewById(R.id.btnPrev).setVisibility(View.GONE);findViewById(R.id.btnNext).setVisibility(View.GONE);progress.setVisibility(View.GONE);
    }
    private boolean tracksLibraryScope(LibraryQuery query){return PictureBookmarks.page(query)||compareGroup||"smart".equals(query.mode)||"trash".equals(query.filter)||"offline".equals(query.filter)||"hidden".equals(query.filter);}

    @Override public Object onRetainNonConfigurationInstance(){
        return shuffle==null?super.onRetainNonConfigurationInstance():shuffle.retained();
    }

    @Override void onThemePrivacyChanged(){
        super.onThemePrivacyChanged();
        if(historyExpired())return;
        if(shuffle!=null&&!shuffle.current())shuffle.expire();
    }

    void pauseShuffleTimer(){
        if(shuffle!=null)slideHandler.removeCallbacks(advance);
    }

    void dismissShuffleMenu(){
        var menu=shuffleMenu;
        shuffleMenu=null;
        if(menu!=null)menu.dismiss();
    }

    void resetShuffleTimer(){
        if(shuffle==null||!slideshow)return;
        pauseShuffleTimer();
        if(shuffleMenu!=null||shuffle.editing()||!shuffle.ready())return;
        if(index+1>=ids.length){shuffleEnd();return;}
        if(image.getDrawable()!=null&&!stopped&&!isFinishing())
            slideHandler.postDelayed(advance,Math.max(1,getSharedPreferences("display",0).getInt("slideSeconds",5))*1000L);
    }

    void shuffleEnd(){
        slideshow=false;
        pauseShuffleTimer();
        if(shuffle!=null&&shuffle.ready()&&media!=null&&image.getDrawable()!=null)showControls(true);
    }

    void shuffleLoading(boolean fresh){
        pauseShuffleTimer();
        pager.interruptPage();
        if(fresh)pager.waitingForPage=true;
        if(tagSheet!=null)tagSheet.cancelPendingAdvance();
        shuffleBar.loading(fresh);
        actionsEnabled(false);
        if(fresh||media==null)progress.setVisibility(View.VISIBLE);
    }

    void concealShuffle(){
        if(shuffleBar==null)return;
        if(tagSheet!=null)tagSheet.dismiss(false);
        pager.interruptPage();
        pager.waitingForPage=false;
        pager.position(0);
        cancelComparison();
        showEmptyViewer();
        ((ViewerFilmstrip)findViewById(R.id.viewerFilmstrip)).clearRound();
        chrome.media=null;
        chrome.ids=null;
        shuffleBar.visible(false,false);
        findViewById(R.id.viewerBottom).setVisibility(View.INVISIBLE);
        findViewById(R.id.viewerToolbar).setVisibility(View.VISIBLE);
        findViewById(android.R.id.content).setVisibility(View.INVISIBLE);
    }

    void displayShuffle(long[] order,int at,Models.MediaItem item,boolean version,
                        android.graphics.drawable.Drawable prepared){
        ids=order;
        index=at;
        stackVersion=0;
        pager.waitingForPage=false;
        pager.position(0);
        findViewById(android.R.id.content).setVisibility(View.VISIBLE);
        progress.setVisibility(View.GONE);
        comparisonSwitch=version&&previews.get(item)!=null;
        try{load(version?shuffle.selected():-1,item,prepared);}
        finally{comparisonSwitch=false;}
        showControls(controlsVisible);
        if(prepared==null)shuffledFrame();
        else frameVisible.run();
    }

    private final Runnable frameVisible=()->{
        if(shuffle==null||!shuffle.ready()||media==null||stopped||image.getDrawable()==null)return;
        if(pager.interacting()){slideHandler.postDelayed(this::shuffledFrame,48);return;}
        shuffle.displayed(media.id);
        shuffleBar.visible(controlsVisible,index+1==ids.length);
        if(!slideHandler.hasCallbacks(advance))resetShuffleTimer();
    };
    private void shuffledFrame(){
        if(shuffle!=null&&media!=null&&image.getDrawable()!=null){
            slideHandler.removeCallbacks(frameVisible);
            slideHandler.post(frameVisible);
        }
    }
    private void shuffleFailure(){
        if(image.getDrawable()==null)shuffle.decodeFailed();
    }

    private void advanceSlide(){
        if(!slideshow||ids==null)return;
        if(writingRating){
            slideHandler.removeCallbacks(advance);
            slideHandler.postDelayed(advance,Math.max(1,getSharedPreferences("display",0).getInt("slideSeconds",5))*1000L);
            return;
        }
        if(shuffle==null){
            move(index+1>=ids.length?-index:1);
            slideHandler.postDelayed(advance,getSharedPreferences("display",0).getInt("slideSeconds",5)*1000L);
        }else if(shuffleMenu!=null||shuffle.editing())return;
        else if(index+1>=ids.length)shuffleEnd();
        else if(!shuffle.ready()||pager.interacting()||!hasWindowFocus()||tagSheet!=null&&tagSheet.isShowing())
            resetShuffleTimer();
        else move(1);
    }
    @Override protected void onStart(){
        super.onStart();stopped=false;onFilesChanged();
        if(isFinishing()||bookmarkView)return;
        if(pendingFull!=null)upgrade.run();
        else if(decodeRequest!=null){slideHandler.removeCallbacks(decodeRequest);slideHandler.postDelayed(decodeRequest,160);}
    }
    private void closeOnline(){
        if (online!=null){online.close();online=null;}
    }

    @Override protected void onResume(){
        super.onResume();
        closeOnline();
        if(reviewBookmark!=null&&media!=null&&!isFinishing())bindReviewBookmark(media);
        if(shuffle!=null&&!isFinishing())shuffle.resume();
        if(videoPlayer!=null&&!isFinishing())videoPlayer.onResume();
    }
    @Override protected void onPause(){
        foregroundCycle++;
        if (online!=null) online.cancel();
        if(shuffle!=null)shuffle.pause();
        if(videoPlayer!=null)videoPlayer.onPause();
        super.onPause();
    }
    @Override protected void onStop(){
        if(shuffle!=null&&!isChangingConfigurations())ShuffleHistory.background();
        if(bookmarkView){
            filesGeneration++;
            if(fileRefresh!=null)fileRefresh.cancel(true);
        }
        if(searchPreview||(playlist!=null&&media!=null)||(bookmarkView&&ids!=null&&ids.length>0)){
            if(previewCheck!=null)previewCheck.cancel();
            findViewById(android.R.id.content).setVisibility(View.INVISIBLE);
        }
        stopped=true;slideshow=false;slideHandler.removeCallbacks(advance);slideHandler.removeCallbacks(upgrade);if(decodeRequest!=null)slideHandler.removeCallbacks(decodeRequest);if(videoPlayer!=null)videoPlayer.onStop();super.onStop();}
}
