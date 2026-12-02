package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.*;

/** Review each proposed relationship before applying any tags. */
public final class AssistActivity extends BaseGalleryActivity {
    private static final int IMPORT=195, REVIEW_VIEWER=196;
    private final Bundle reviewDrafts=new Bundle();
    private String reviewingKey;
    private AssistImageSheet reviewingSheet;
    private String selection,spec;
    private List<Long> ids;
    private List<Models.MediaItem> images=Collections.emptyList();
    private AssistStore store;
    private AssistEngine engine;
    private AssistRank.Result result=new AssistRank.Result();
    private final Map<String,AssistStore.Confirmation> staged=new LinkedHashMap<>();
    private final Map<String,AssistRank.Row> ignored=new LinkedHashMap<>();
    private List<AssistStore.Ignore> globalIgnores=Collections.emptyList();
    private final Set<String> hiddenKeys=new HashSet<>(),hiddenFeatures=new HashSet<>();
    private final Set<Long> hiddenTags=new HashSet<>();
    private TextView status;
    private Button scan,retry;
    private AutoTagStore.Scan scanJob;
    private boolean readFailed;
    private ImageButton apply;
    private TextView confirmed,batchStatus;
    private boolean applying;
    private String displayedRecommendationKey;
    private String sessionTaskToken;
    private String reviewSession=UUID.randomUUID().toString();
    private final Set<Long> createdTags=new HashSet<>();
    private List<AssistStore.Rejection> rejected=Collections.emptyList();
    private boolean showRejected,showLocalIgnored,showGlobalIgnored;
    private ListView rows;
    private RecommendationAdapter recommendationRows;
    private TextView pinnedGroup;
    private int pinnedPosition=-1;
    private NavigableMap<Integer,String> groups=new TreeMap<>();
    private boolean showRecommendations=true;
    private int recommendationSort;
    private final Map<Integer,Integer> libraryTitles=new HashMap<>();
    private final Map<Integer,String> referenceTitles=new HashMap<>();
    private final Map<Integer,String> confidenceScores=new HashMap<>();
    private boolean translateModelTags,showConfidence,loadingTranslations;
    private String[] translations;
    private record LinkedReview(AssistRank.Row row,Models.Tag tag,AssistStore.ReviewImages images) {}
    private final Map<String,LinkedReview> readyAssociations=new LinkedHashMap<>();
    private boolean associationRunning;
    private LinearLayout associationBar;
    private TextView associationStatus;
    private Button associationReview;
    private boolean discovery,showCharacters,showArtists,showRatings,busy,registered;
    private volatile int generation;
    private final BroadcastReceiver changes=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){refresh();}
    };
    private final Runnable tick=new Runnable(){
        @Override public void run(){if(registered){if(AssistScanService.running)progress();rows.postDelayed(this,1800);}}
    };
    @Override protected void onCreate(Bundle state){
        Ui.prepare(this);super.onCreate(state);
        recommendationSort=getSharedPreferences("assist",0).getInt("recommendationSort",AssistRank.SORT_CONFIDENCE);
        translateModelTags=getSharedPreferences("assist",0).getBoolean("translateModelTags",false);
        showConfidence=getSharedPreferences("assist",0).getBoolean("showConfidence",true);
        selection=getIntent().getStringExtra("selection");
        try{ids=SelectionStore.read(this,selection);String requested=getIntent().getStringExtra("taskModel");
            loadEngine(requested==null?AssistEngine.selected(this):AssistEngine.ofRequest(requested));}
        catch(Exception e){Ui.toast(this,SidecarManager.message(e));finish();return;}
        showRecommendations=state==null||state.getBoolean("recommendations",true);
        discovery=state!=null&&state.getBoolean("discovery");
        showCharacters=state!=null&&state.getBoolean("characters");
        showArtists=state!=null&&state.getBoolean("artists");
        showRatings=state!=null&&state.getBoolean("ratings");
        if(state!=null)pendingImport=state.getString("import");
        if(state!=null){
            sessionTaskToken=state.getString("sessionTaskToken");
            reviewingKey=state.getString("reviewingKey");
            Bundle drafts=state.getBundle("reviewDrafts");
            if(drafts!=null)reviewDrafts.putAll(drafts);
        }
        if(state!=null){reviewSession=state.getString("reviewSession",reviewSession);showRejected=state.getBoolean("rejected");showLocalIgnored=state.getBoolean("localIgnored");showGlobalIgnored=state.getBoolean("globalIgnored");long[] created=state.getLongArray("createdTags");if(created!=null)for(long id:created)createdTags.add(id);}
        Object retained=getLastNonConfigurationInstance();
        if(retained instanceof ReviewState){
            ReviewState previous=(ReviewState)retained;staged.putAll(previous.staged);ignored.putAll(previous.ignored);
        }
        if(state!=null&&state.getBoolean("libraryChanged")){libraryChanged=true;setResult(RESULT_OK);}
        LinearLayout root=TagUi.column(this);root.setFitsSystemWindows(true);root.setBackgroundColor(getColor(R.color.ink));setContentView(root);Ui.blueChrome(this,root);
        LinearLayout toolbar=Ui.toolbar(this,"推荐标签",null,null);root.addView(toolbar);toolbar.getChildAt(0).setOnClickListener(v->onBackPressed());
        apply=ToolbarIcons.button(this,"check","应用已确认标签",this::apply);
        apply.setImageDrawable(new ToolbarIcons.Icon("check",android.graphics.Color.WHITE));toolbar.addView(apply);
        ImageButton menu=ToolbarIcons.button(this,"moreHorizontal","辅助标注选项",()->{});toolbar.addView(menu);menu.setOnClickListener(v->menu(menu));
        LinearLayout statusRow=new LinearLayout(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(Ui.dp(this,16),Ui.dp(this,10),Ui.dp(this,16),Ui.dp(this,8));
        status=Ui.muted(this,"");
        showStatus("正在读取本批图片…");
        statusRow.addView(status,new LinearLayout.LayoutParams(0,-2,1));
        retry=Ui.button(this,"重试");
        retry.setVisibility(View.GONE);
        retry.setOnClickListener(v->refresh());
        LinearLayout.LayoutParams retrySize=new LinearLayout.LayoutParams(-2,Ui.dp(this,48));
        retrySize.leftMargin=Ui.dp(this,8);
        statusRow.addView(retry,retrySize);
        LinearLayout introduction=TagUi.column(this);
        introduction.addView(statusRow);
        scan=Ui.button(this,"识别这批图片");scan.setVisibility(View.GONE);introduction.addView(scan);scan.setOnClickListener(v->scan());
        FrameLayout listBody=new FrameLayout(this);
        rows=new ListView(this);rows.setDividerHeight(Ui.dp(this,1));
        rows.addHeaderView(introduction,"",false);
        recommendationRows=new RecommendationAdapter();rows.setAdapter(recommendationRows);
        listBody.addView(rows,new FrameLayout.LayoutParams(-1,-1));
        pinnedGroup=groupView();pinnedGroup.setVisibility(View.INVISIBLE);
        pinnedGroup.setOnClickListener(v->{
            if(pinnedPosition>=0)rows.performItemClick(null,pinnedPosition,rows.getItemIdAtPosition(pinnedPosition));
        });
        listBody.addView(pinnedGroup,new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));
        rows.setOnScrollListener(new AbsListView.OnScrollListener(){
            public void onScrollStateChanged(AbsListView view,int state){}
            public void onScroll(AbsListView view,int first,int visible,int count){updatePinnedGroup();}
        });
        root.addView(listBody,new LinearLayout.LayoutParams(-1,0,1));
        associationBar=new LinearLayout(this);
        associationBar.setGravity(Gravity.CENTER_VERTICAL);
        associationBar.setPadding(Ui.dp(this,16),0,Ui.dp(this,8),0);
        associationStatus=Ui.muted(this,"");
        associationStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        associationBar.addView(associationStatus,new LinearLayout.LayoutParams(0,-2,1));
        associationReview=Ui.button(this,"核对关联");
        associationReview.setOnClickListener(this::openAssociation);
        associationBar.addView(associationReview,new LinearLayout.LayoutParams(-2,Ui.dp(this,48)));
        associationBar.setVisibility(View.GONE);
        root.addView(associationBar);
        batchStatus=Ui.muted(this,"");
        batchStatus.setPadding(Ui.dp(this,16),Ui.dp(this,8),Ui.dp(this,16),Ui.dp(this,8));
        batchStatus.setVisibility(View.GONE);
        batchStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(batchStatus);
        confirmed=Ui.muted(this,"");confirmed.setGravity(Gravity.CENTER);confirmed.setPadding(0,Ui.dp(this,8),0,Ui.dp(this,8));root.addView(confirmed);
        render();
    }
    private boolean alive(){return !isFinishing()&&!isDestroyed();}
    private void loadEngine(AssistEngine selected){
        displayedRecommendationKey=null;
        engine=selected;store=new AssistStore(AppDatabase.get(this),engine);
        spec=engine.request(AssistScanService.selection(selection));
    }
    @Override protected void onStart(){
        super.onStart();if(status==null)return;
        IntentFilter filter=new IntentFilter(getPackageName()+".AUTO_TAG_CHANGED");
        if(android.os.Build.VERSION.SDK_INT>=33)registerReceiver(changes,filter,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(changes,filter);
        registered=true;rows.postDelayed(tick,1800);refresh();loadTranslations();
    }
    @Override protected void onStop(){
        if(registered){registered=false;unregisterReceiver(changes);rows.removeCallbacks(tick);}super.onStop();
    }
    @Override protected void onDestroy(){generation++;super.onDestroy();}
    private boolean libraryChanged;
    private void reportChange(){libraryChanged=true;setResult(RESULT_OK);}
    private static final class ReviewState {
        final Map<String,AssistStore.Confirmation> staged;final Map<String,AssistRank.Row> ignored;
        ReviewState(Map<String,AssistStore.Confirmation> staged,Map<String,AssistRank.Row> ignored){this.staged=new LinkedHashMap<>(staged);this.ignored=new LinkedHashMap<>(ignored);}
    }
    @Override public Object onRetainNonConfigurationInstance(){return new ReviewState(staged,ignored);}
    @Override protected void onSaveInstanceState(Bundle out){out.putBoolean("recommendations",showRecommendations);out.putBoolean("discovery",discovery);out.putBoolean("characters",showCharacters);out.putBoolean("artists",showArtists);out.putBoolean("ratings",showRatings);out.putBoolean("libraryChanged",libraryChanged);out.putString("import",pendingImport);out.putString("sessionTaskToken",sessionTaskToken);out.putString("reviewSession",reviewSession);out.putString("reviewingKey",reviewingKey);out.putBundle("reviewDrafts",reviewDrafts);out.putBoolean("rejected",showRejected);out.putBoolean("localIgnored",showLocalIgnored);out.putBoolean("globalIgnored",showGlobalIgnored);out.putLongArray("createdTags",createdTags.stream().mapToLong(Long::longValue).toArray());super.onSaveInstanceState(out);}
    private void refresh(){
        if(!alive())return;
        boolean retrying=readFailed;
        if(retrying){
            showStatus("正在重新读取推荐…");
            retry.setEnabled(false);
        }
        updateScanAction();
        int request=++generation, sorting=recommendationSort;
        AssistStore currentStore=store;
        String displayed=displayedRecommendationKey;
        TaskUi.recommendationWorker.execute(()->{
            if(request!=generation)return;
            try{
                long started=android.os.SystemClock.elapsedRealtime();
                List<AssistRank.Feature> currentFeatures=AssistRank.load(this,currentStore.engine);
                List<Models.MediaItem> current=currentStore.index.reviewMedia(ids);
                if(request!=generation)return;
                long loaded=android.os.SystemClock.elapsedRealtime();
                AssistRecommendationCache.Snapshot snapshot=AssistRecommendationCache.snapshot(currentStore,current);
                if(!retrying&&snapshot!=null&&snapshot.key().equals(displayed)&&snapshot.current(currentStore)){
                    AutoTagStore.Scan job=currentStore.scan(currentStore.engine.request(AssistScanService.selection(selection)));
                    runOnUiThread(()->{if(alive()&&request==generation){images=current;showProgress(job);}});
                    return;
                }
                AssistRecommendationCache.Loaded recommendations=AssistRecommendationCache.load(this,currentStore,currentFeatures,
                        current,snapshot,()->request!=generation);
                AssistRank.Result found=recommendations.result();
                long ranked=android.os.SystemClock.elapsedRealtime();
                if(request!=generation)return;
                AssistRank.order(found,sorting);
                List<AssistStore.Rejection> exclusions=currentStore.rejections(current,currentFeatures);
                List<AssistStore.Ignore> global=currentStore.ignores();
                AutoTagStore.Scan job=currentStore.scan(currentStore.engine.request(AssistScanService.selection(selection)));
                if(current.size()>=512)android.util.Log.i("AssistRecommendations","Open "+current.size()+" images"
                        +" (media "+(loaded-started)+" ms, rankings "+(ranked-loaded)+" ms, details "
                        +(android.os.SystemClock.elapsedRealtime()-ranked)+" ms)");
                runOnUiThread(()->{if(alive()&&request==generation){
                    readFailed=false;
                    retry.setVisibility(View.GONE);
                    if(sorting!=recommendationSort)AssistRank.order(found,recommendationSort);
                    syncGlobalIgnores(global,found.links);images=current;result=found;rejected=exclusions;
                    displayedRecommendationKey=recommendations.key();
                    render();showProgress(job);
                }});
            }catch(Exception e){runOnUiThread(()->{if(alive()&&request==generation){
                readFailed=true;
                displayedRecommendationKey=null;
                showStatus("读取推荐失败 · "+SidecarManager.message(e));
                retry.setEnabled(true);
                retry.setVisibility(View.VISIBLE);
                updateScanAction();
            }});}
        });
    }
    private void progress(){
        int request=generation;
        AssistStore currentStore=store;
        String scope=spec;
        TaskUi.worker.execute(()->{
            try{
                AutoTagStore.Scan job=currentStore.scan(scope);
                runOnUiThread(()->{if(alive()&&registered&&request==generation)showProgress(job);});
            }catch(Exception error){
                android.util.Log.w("AnimeShelf","Recognition progress unavailable",error);
            }
        });
    }
    private void updateScanAction(){
        boolean running=AssistScanService.running;
        boolean pending=!readFailed&&result.indexed<images.size();
        scan.setVisibility(running||pending?View.VISIBLE:View.GONE);
        if(running)scan.setText("暂停识别");
        else if(pending)scan.setText(scanJob!=null&&spec.equals(scanJob.scope)&&!"DONE".equals(scanJob.state)
                ?"继续识别":"识别这批图片");
    }
    private void showProgress(AutoTagStore.Scan job){
        scanJob=job;
        updateScanAction();
        boolean mine=job!=null&&spec.equals(job.scope),live=mine&&AssistScanService.running&&job.token.equals(AssistScanService.liveToken);
        if(live&&job.active())sessionTaskToken=job.token;
        if(readFailed)return;
        String note=AssistScanService.running?
                (AssistScanService.pausing?"正在暂停…":live?(job.preparing>=0?"准备模型 "+job.preparing+"%":"识别中 · 已处理 "+job.done+" / "+job.total+" 张"):"正在识别其他图片"):
                mine?(job.active()?"上次识别已中断，可继续":job.message):"";
        if(live&&job.active()&&!AssistScanService.pausing&&job.preparing<0&&!job.message.isEmpty())note+="\n"+job.message;
        if(result.indexed>0&&!live&&(job==null||!job.token.equals(sessionTaskToken))){
            String previous=AssistScanService.running?note:mine&&!"DONE".equals(job.state)?withoutTiming(note):"";
            note="已读取本地识别缓存，无需重新推理"+(previous.isEmpty()?"":"\n"+previous);
        }
        showStatus(engine.title+"\n本批已识别 "+result.indexed+" 张"
                +(images.size()>result.indexed?" · 待扫描 "+(images.size()-result.indexed)+" 张":"")
                +(ids.size()>images.size()?"\n已跳过视频或无法访问的图片":"")+(note.isEmpty()?"":"\n"+note));
    }
    private void showStatus(String message){
        status.setText(message);
    }
    private static String withoutTiming(String message){
        List<String> kept=new ArrayList<>();
        for(String line:message.split("\n"))if(!line.contains("同图热身后对照")&&!line.startsWith("CPU 平均 ")
                &&!line.startsWith("NPU＋CPU 平均 ")&&!line.startsWith("GPU＋CPU 平均 ")&&!line.startsWith("本次使用 "))kept.add(line);
        return String.join("\n",kept);
    }
    static void modelDialog(Activity a,AssistEngine engine,Runnable official,Runnable mirror,Runnable local){
        new AlertDialog.Builder(a).setTitle("准备 "+engine.title)
                .setMessage("首次使用需要下载约 "+Math.round(AssistModel.size(engine)/1000000f)+" MB 的模型。"
                        +(engine==AssistEngine.PIXAI?"此模型识别较慢，建议先试一小批。":"")
                        +" 图片只在本机处理，也可以导入同一版本的模型文件。")
                .setPositiveButton("下载模型", (d,w)->official.run()).setNeutralButton("使用镜像",(d,w)->mirror.run())
                .setNegativeButton("导入文件",(d,w)->local.run()).show();
    }
    public static Intent importIntent(){return new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);}
    private void scan(){
        if(AssistScanService.running){AssistScanService.requestPause(this);return;}
        if(readFailed||result.indexed>=images.size())return;
        if(!AssistModel.installed(this,engine)){
            modelDialog(this,engine,()->AssistScanService.launch(this,spec,null,false),()->AssistScanService.launch(this,spec,null,true),
                    ()->startActivityForResult(importIntent(),IMPORT));return;
        }
        AssistScanService.launch(this,spec,null,false);
    }
    @Override protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(code==REVIEW_VIEWER){
            applyViewerSelection(result,data);
        }else if(code==IMPORT){String request=pendingImport==null?spec:pendingImport;pendingImport=null;
            if(result==RESULT_OK&&data!=null&&data.getData()!=null)AssistScanService.launch(this,request,data.getData(),false);}
    }
    private void render(){render(-1);}
    private void render(int groupOffset){
        libraryTitles.clear();
        referenceTitles.clear();
        confidenceScores.clear();
        hiddenKeys.clear();hiddenFeatures.clear();hiddenTags.clear();hiddenKeys.addAll(ignored.keySet());
        for(var row:ignored.values()){
            if(row.tag>0)hiddenTags.add(row.tag);
            if(row.feature!=null){hiddenFeatures.add(row.feature.key());long target=result.links.getOrDefault(row.feature.key(),0L);if(target>0)hiddenTags.add(target);}
        }
        for(var rule:globalIgnores)if(rule.tag()>0)hiddenTags.add(rule.tag());else hiddenFeatures.add(rule.feature());
        List<String> labels=new ArrayList<>();List<Runnable> actions=new ArrayList<>();
        NavigableMap<Integer,String> headers=new TreeMap<>();
        Map<Integer,AssistRank.Row> knownRows=new HashMap<>();
        int known=(int)result.known.stream().filter(this::visible).count();
        addGroup(headers,labels,actions,"推荐标签 ("+known+")",showRecommendations,()->showRecommendations=!showRecommendations);
        if(showRecommendations){
            for(AssistRank.Row row:result.known)if(visible(row)){
                knownRows.put(labels.size(),row);append(labels,actions,row,()->chooseKnown(row));
            }
            if(known==0){labels.add("暂无可直接应用的已有标签");actions.add(()->{});}
        }
        int novel=(int)result.novel.stream().filter(this::visible).count();
        addGroup(headers,labels,actions,"发现新特征 ("+novel+")",discovery,()->discovery=!discovery);
        if(discovery)for(AssistRank.Row row:result.novel)if(visible(row))append(labels,actions,row,()->discover(row));
        int roleCount=(int)result.characters.stream().filter(this::visible).count();
        addGroup(headers,labels,actions,"角色候选 ("+roleCount+")",showCharacters,()->showCharacters=!showCharacters);
        if(showCharacters){
            if(roleCount==0){labels.add("没有把握足够的角色候选");actions.add(()->{});}
            for(AssistRank.Row row:result.characters)if(visible(row))
                append(labels,actions,row,()->discover(row));
        }
        int artistCount=(int)result.artists.stream().filter(this::visible).count();
        addGroup(headers,labels,actions,"画师候选 ("+artistCount+")",showArtists,()->showArtists=!showArtists);
        if(showArtists){
            if(!engine.supportsArtists()){
                labels.add("切换到 Haruka 或 PixAI");actions.add(this::chooseEngine);
            }else{
                labels.add(artistCount==0?"没有把握足够的画师候选":"按画风推测，请核对署名或来源");actions.add(()->{});
                for(AssistRank.Row row:result.artists)if(visible(row))
                    append(labels,actions,row,()->discover(row));
            }
        }
        int ratingCount=(int)result.ratings.stream().filter(this::visible).count();
        addGroup(headers,labels,actions,"分级候选 ("+ratingCount+")",showRatings,()->showRatings=!showRatings);
        if(showRatings){
            if(ratingCount==0){labels.add("暂无 R16 / R18 候选");actions.add(()->{});}
            for(AssistRank.Row row:result.ratings)if(visible(row))append(labels,actions,row,()->discover(row));
        }
        addGroup(headers,labels,actions,"不符合标签 ("+rejected.size()+")",showRejected,()->showRejected=!showRejected);
        if(showRejected)for(AssistStore.Rejection rejection:rejected){labels.add(rejection.title()+" · 不符合 "+rejection.images().size()+" 张");actions.add(()->restoreRejected(rejection));}
        addGroup(headers,labels,actions,"本次忽略标签 ("+ignored.size()+")",showLocalIgnored,()->showLocalIgnored=!showLocalIgnored);
        if(showLocalIgnored)for(AssistRank.Row row:ignored.values()){labels.add(row.title+" · 本次忽略");actions.add(()->restoreLocalIgnore(row));}
        addGroup(headers,labels,actions,"全局忽略标签 ("+globalIgnores.size()+")",showGlobalIgnored,()->showGlobalIgnored=!showGlobalIgnored);
        if(showGlobalIgnored)for(AssistStore.Ignore rule:globalIgnores){labels.add(rule.title()+" · 全局忽略");actions.add(()->restoreGlobalIgnore(rule));}
        int headerCount=rows.getHeaderViewsCount();
        int first=rows.getFirstVisiblePosition();
        int anchor=first;
        View anchorView=rows.getChildAt(anchor-first);
        int top=anchorView==null?0:anchorView.getTop()-rows.getPaddingTop();
        groups=headers;
        recommendationRows.update(labels,libraryTitles,referenceTitles,confidenceScores);
        if(groupOffset>=0)rows.setSelectionFromTop(groupOffset+headerCount,0);
        else if(first==0&&top>=0)rows.setSelectionFromTop(0,0);
        else if(anchorView!=null)rows.setSelectionFromTop(Math.min(anchor,headerCount+labels.size()-1),top);
        rows.setOnItemClickListener((parent,view,position,id)->{
            int item=position-headerCount;
            if(!busy&&item>=0&&item<actions.size())actions.get(item).run();
        });
        rows.setOnItemLongClickListener((parent,view,position,id)->{
            AssistRank.Row row=knownRows.get(position-headerCount);if(busy||row==null)return false;discover(row);return true;
        });
        updateBatchActions();
    }
    private void updateBatchActions(){
        long n=staged.values().stream().filter(c->!c.images.isEmpty()).map(c->c.name).distinct().count();
        confirmed.setText("已确认标签 · "+n+" 项");
        apply.setEnabled(!busy&&!applying&&n>0);
        apply.setAlpha(apply.isEnabled()?1f:.4f);
    }
    private void addGroup(Map<Integer,String> headers,List<String> labels,List<Runnable> actions,
                          String title,boolean expanded,Runnable toggle){
        int position=labels.size();
        String text=(expanded?"▾ ":"▸ ")+title;
        headers.put(position,text);
        labels.add(text);
        actions.add(()->{
            int header=position+rows.getHeaderViewsCount();
            int first=rows.getFirstVisiblePosition();
            View heading=rows.getChildAt(header-first);
            boolean aboveTop=header<first||heading!=null&&heading.getTop()<rows.getPaddingTop();
            toggle.run();
            render(expanded&&aboveTop?position:-1);
        });
    }
    private TextView groupView(){
        TextView view=Ui.title(this,"",15);
        view.setMinHeight(Ui.dp(this,44));view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(Ui.dp(this,16),Ui.dp(this,6),Ui.dp(this,16),Ui.dp(this,6));
        view.setBackgroundColor(getColor(R.color.surface2));
        return view;
    }
    private void updatePinnedGroup(){
        if(pinnedGroup==null)return;
        int headerCount=rows.getHeaderViewsCount();
        int first=rows.getFirstVisiblePosition();
        var group=groups.floorEntry(first-headerCount);
        int listTop=rows.getPaddingTop();
        View firstRow=rows.getChildAt(0);
        if(group==null||firstRow==null||first==group.getKey()+headerCount&&firstRow.getTop()>=listTop){
            pinnedPosition=-1;
            pinnedGroup.setVisibility(View.INVISIBLE);
            return;
        }
        pinnedPosition=group.getKey()+headerCount;
        if(!group.getValue().contentEquals(pinnedGroup.getText()))pinnedGroup.setText(group.getValue());
        pinnedGroup.setVisibility(View.VISIBLE);
        Integer next=groups.higherKey(group.getKey());
        int childIndex=next==null?-1:next+headerCount-first;
        View nextHeader=childIndex<0?null:rows.getChildAt(childIndex);
        int headerHeight=Math.max(Ui.dp(this,44),pinnedGroup.getHeight());
        int pushed=nextHeader==null?0:Math.min(0,nextHeader.getTop()-listTop-headerHeight);
        pinnedGroup.setTranslationY(listTop+pushed);
    }
    private final class RecommendationAdapter extends ArrayAdapter<String>{
        private Map<Integer,Integer> existingNames=Collections.emptyMap();
        private Map<Integer,String> references=Collections.emptyMap();
        private Map<Integer,String> scores=Collections.emptyMap();

        RecommendationAdapter(){super(AssistActivity.this,android.R.layout.simple_list_item_1);}

        void update(List<String> labels,Map<Integer,Integer> existing,Map<Integer,String> translated,Map<Integer,String> confidence){
            existingNames=new HashMap<>(existing);
            references=new HashMap<>(translated);
            scores=new HashMap<>(confidence);
            setNotifyOnChange(false);
            clear();
            addAll(labels);
            notifyDataSetChanged();
        }

        @Override public int getViewTypeCount(){return 3;}
        @Override public int getItemViewType(int position){return groups.containsKey(position)?2:
                references.containsKey(position)||scores.containsKey(position)?1:0;}
        @Override public View getView(int position,View view,ViewGroup parent){
            String header=groups.get(position);
            if(header!=null){
                TextView heading=view instanceof TextView?(TextView)view:groupView();
                heading.setText(header);
                return heading;
            }
            CharSequence label=getItem(position);
            Integer end=existingNames.get(position);
            if(end!=null){
                android.text.SpannableString text=new android.text.SpannableString(label);
                text.setSpan(new android.text.style.ForegroundColorSpan(getColor(R.color.dialog_action)),0,end,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                label=text;
            }
            String reference=references.get(position),confidence=scores.get(position);
            if(reference!=null||confidence!=null){
                AnnotatedRow cell=view instanceof AnnotatedRow?(AnnotatedRow)view:new AnnotatedRow(AssistActivity.this);
                cell.bind(label,reference,confidence);
                return cell;
            }
            TextView cell=(TextView)super.getView(position,view instanceof TextView?view:null,parent);
            if(cell!=view){
                cell.setTextColor(getColor(R.color.text));
                cell.setSingleLine(false);
                cell.setEllipsize(null);
            }
            cell.setText(label);
            cell.requestLayout();
            return cell;
        }
    }
    private static final class AnnotatedRow extends LinearLayout{
        final TextView title,reference,confidence;
        private final int inset,gap,vertical;
        AnnotatedRow(Context context){
            super(context);
            setGravity(Gravity.CENTER_VERTICAL);
            setBaselineAligned(false);
            setLayoutParams(new AbsListView.LayoutParams(-1,-2));
            inset=Ui.dp(context,16);
            gap=Ui.dp(context,4);
            vertical=Ui.dp(context,8);
            title=(TextView)LayoutInflater.from(context).inflate(android.R.layout.simple_list_item_1,this,false);
            title.setTextColor(context.getColor(R.color.text));
            title.setSingleLine(false);
            title.setEllipsize(null);
            title.setPaddingRelative(inset,vertical,gap,vertical);
            addView(title,new LinearLayout.LayoutParams(0,-2,2));
            reference=Ui.muted(context,"");
            reference.setGravity(Gravity.END);
            addView(reference,new LinearLayout.LayoutParams(0,-2,1));
            confidence=Ui.muted(context,"");
            confidence.setTextSize(11);
            confidence.setSingleLine(true);
            confidence.setTextColor(context.getColor(R.color.recommendation_confidence));
            confidence.setPaddingRelative(gap,vertical,inset,vertical);
            addView(confidence,new LinearLayout.LayoutParams(-2,-2));
        }
        void bind(CharSequence label,String translated,String score){
            title.setText(label);
            reference.setText(translated);
            reference.setPaddingRelative(gap,vertical,score==null?inset:gap,vertical);
            reference.setVisibility(translated==null?View.GONE:View.VISIBLE);
            confidence.setText(score);
            confidence.setContentDescription(score==null?null:"平均置信度 "+score);
            confidence.setVisibility(score==null?View.GONE:View.VISIBLE);
            // Measure wrapped text at the new column widths when ListView reuses the row.
            title.forceLayout();
            reference.forceLayout();
            confidence.forceLayout();
            requestLayout();
        }
    }
    private void loadTranslations(){
        if(!translateModelTags||engine!=AssistEngine.HARUKA||translations!=null||loadingTranslations)return;
        loadingTranslations=true;
        Context context=getApplicationContext();
        TaskUi.worker.execute(()->{
            try{
                String[] loaded=HarukaTranslations.load(context);
                runOnUiThread(()->{
                    if(!alive())return;
                    loadingTranslations=false;
                    translations=loaded;
                    if(translateModelTags&&engine==AssistEngine.HARUKA)render();
                });
            }catch(Exception error){runOnUiThread(()->{
                if(!alive())return;
                loadingTranslations=false;
                if(translateModelTags&&engine==AssistEngine.HARUKA)
                    Ui.toast(this,"无法读取 Haruka 中文参考词表");
            });}
        });
    }
    private boolean visible(AssistRank.Row row){
        return !hiddenKeys.contains(row.key())&&!hiddenTags.contains(row.tag)&&(row.feature==null||!hiddenFeatures.contains(row.feature.key()));
    }
    private void syncGlobalIgnores(List<AssistStore.Ignore> rules,Map<String,Long> links){
        globalIgnores=rules;ignored.values().removeIf(row->rules.stream().anyMatch(rule->rule.matches(row)
                ||rule.tag()>0&&row.feature!=null&&links.getOrDefault(row.feature.key(),0L)==rule.tag()));
        for(var group:List.of(result.known,result.novel,result.characters,result.artists,result.ratings))for(var row:group)if(rules.stream().anyMatch(rule->rule.matches(row)))staged.remove(row.key());
    }
    private void append(List<String> labels,List<Runnable> actions,AssistRank.Row row,Runnable action){
        if(row.tag>0)libraryTitles.put(labels.size(),row.title.length());
        else if(translateModelTags&&engine==AssistEngine.HARUKA&&translations!=null&&row.feature!=null
                &&(AssistRank.selectable(row.feature)||AssistRank.role(row.feature))){
            String reference=translations[row.feature.id];
            if(reference!=null&&!reference.equals(row.title))referenceTitles.put(labels.size(),reference);
        }
        if(showConfidence&&scoredCandidate(row))confidenceScores.put(labels.size(),AssistRank.percent(
                row.scores.values().stream().mapToInt(Integer::intValue).average().orElse(0)));
        AssistStore.Confirmation confirmation=staged.get(row.key());
        String reviewed=confirmation!=null&&confirmation.tag==row.tag&&!confirmation.images.isEmpty()
                ?" · 已核对 "+confirmation.images.size()+" 张":"";
        labels.add(row.title+" · "+row.scores.size()+"/"+images.size()+reviewed);
        actions.add(action);
    }
    private void chooseKnown(AssistRank.Row row){
        String key=row.feature!=null&&(AssistRank.role(row.feature)||AssistRank.artist(row.feature)||AssistRank.ratingCandidate(row.feature))?row.feature.key():null;
        choose(row,row.tag,key,row.title);
    }
    private void discover(AssistRank.Row row){
        if(row.tag>0||AssistRank.ratingCandidate(row.feature)){chooseKnown(row);return;}
        List<Models.MediaItem> matches=new ArrayList<>();for(Models.MediaItem image:images)if(row.scores.containsKey(image.id))matches.add(image);
        matches.sort(Comparator.<Models.MediaItem>comparingInt(image->row.scores.get(image.id)).reversed());
        AssistImageSheet sheet=candidateSheet(row,row.title+" · 推荐图片",matches,null);
        boolean artist=AssistRank.artist(row.feature);
        String create=artist?"新建画师标签":AssistRank.role(row.feature)?"新建角色标签":"新建标签";
        sheet.open("新建标签",()->AssistDialogs.input(this,sheet.navigation,create,row.title,(form,value)->{
            String name=value.trim();if(name.isEmpty()){Ui.toast(this,"请输入标签名称");return;}
            work(()->store.createLinkedTag(row.feature.key(),name),created->{
                Models.Tag tag=created.tag();if(created.created())createdTags.add(tag.id);definitionChanged();
                if(form.isShowing()){form.dismiss();choose(row,tag.id,row.feature.key(),tag.name,sheet.navigation);}
            });
        }));
        sheet.open("关联标签",()->chooseExisting(artist,sheet.navigation,(form,tag)->associate(row,tag,sheet.navigation)))
                .popup("忽略标签",anchor->ignoreMenu(row,false,anchor,sheet.dialog::dismiss))
                .open("不符合",()->rejectCandidate(row,matches,sheet.navigation));
        sheet.show();
    }
    private void definitionChanged(){reportChange();sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));refresh();}
    private void ignoreMenu(AssistRank.Row row,boolean rating,View anchor,Runnable close){
        PopupMenu popup=new PopupMenu(this,anchor);ignoreChoices(popup.getMenu(),row,rating,close);popup.show();
    }
    private void ignoreChoices(Menu menu,AssistRank.Row row,boolean rating,Runnable close){
        menu.add(0,101,0,"本次忽略").setOnMenuItemClickListener(item->{close.run();ignored.put(row.key(),row);staged.remove(row.key());render();return true;});
        menu.add(0,102,0,"全局忽略").setOnMenuItemClickListener(item->{ignoreGlobally(new AssistStore.Ignore(rating?0:row.tag,row.feature==null?null:row.feature.key(),row.title),close);return true;});
    }
    private List<Models.MediaItem> matches(AssistRank.Row row){
        List<Models.MediaItem> selected=new ArrayList<>();for(var image:images)if(row.scores.containsKey(image.id))selected.add(image);return selected;
    }
    private void restoreLocalIgnore(AssistRank.Row row){
        sheet(row.title+" · 本次忽略",matches(row),null).action("重新加入候选",()->{ignored.remove(row.key());render();Ui.toast(this,"已取消本次忽略");}).show();
    }
    private void restoreGlobalIgnore(AssistStore.Ignore rule){
        work(()->{
            List<AssistRank.Feature> features=AssistRank.load(this,engine);Set<Long> matched=new HashSet<>();
            if(rule.feature()==null){
                var all=AssistRank.recommend(store,features,images,()->!alive(),false);
                for(var group:List.of(all.known,all.novel,all.characters,all.artists,all.ratings))for(var row:group)if(rule.matches(row))matched.addAll(row.scores.keySet());
            }else{
                AssistRank.Feature feature=AssistRank.ratingFeature(rule.feature());if(feature==null)for(var candidate:features)if(candidate.key().equals(rule.feature())){feature=candidate;break;}
                if(feature!=null){
                    byte[] raw=new byte[features.size()];
                    java.util.zip.Inflater inflater=new java.util.zip.Inflater();
                    try{
                        for(int offset=0;offset<images.size();offset+=BulkMetadataEdit.PAGE){
                            if(!alive())break;
                            List<Models.MediaItem> page=images.subList(offset,Math.min(offset+BulkMetadataEdit.PAGE,images.size()));
                            AssistStore.RecommendationBatch batch=store.recommendationBatch(page);
                            for(var image:page){
                                if(!AssistStore.unpackInto(batch.scores().get(image.id),raw,inflater))continue;
                                if(AssistRank.ratingCandidate(feature)||AssistRank.artist(feature)){
                                    for(var prediction:AssistRank.predictions(engine,features,raw))if(prediction.feature().key().equals(feature.key())){matched.add(image.id);break;}
                                }else if(AssistRank.value(raw,feature.id)>=(AssistRank.role(feature)?engine.role:engine.general))matched.add(image.id);
                            }
                        }
                    }finally{inflater.end();}
                }
            }
            List<Models.MediaItem> selected=new ArrayList<>();for(var image:images)if(matched.contains(image.id))selected.add(image);return selected;
        },selected->sheet(rule.label()+" · 全局忽略",selected,null).details("缩略图为本批识别缓存中的匹配图片。取消全局忽略会恢复整个图库的推荐资格，仍按识别门槛和不符合记录筛选。")
                .action("取消全局忽略",()->work(()->{store.ignore(rule,false);return true;},done->{refresh();Ui.toast(this,"已取消全局忽略");})).show());
    }
    private AssistImageSheet sheet(String title,List<Models.MediaItem> items,Set<Long> checked){return new AssistImageSheet(this,title,items,checked,id->preview(items,id));}
    private static boolean scoredCandidate(AssistRank.Row row){
        return row.feature!=null&&(AssistRank.artist(row.feature)||AssistRank.role(row.feature));
    }
    private AssistImageSheet candidateSheet(AssistRank.Row row,String title,List<Models.MediaItem> items,Set<Long> checked){
        AssistImageSheet page=sheet(title,items,checked);
        if(showConfidence&&scoredCandidate(row))page.scores(row.scores);
        return page;
    }
    private void rejectCandidate(AssistRank.Row row,List<Models.MediaItem> matches,AssistDialogs.Navigator parent){
        AssistImageSheet review=candidateSheet(row,row.title+" · 标记不符合",matches,new LinkedHashSet<>(mediaIds(matches)));
        review.open("记为不符合",()->reject(row,review.picked(),review)).show(parent);
    }
    private void reject(AssistRank.Row row,List<Models.MediaItem> rejected,AssistImageSheet parent){
        if(rejected.isEmpty())return;
        boolean byFeature=row.feature!=null&&(AssistRank.artist(row.feature)||AssistRank.ratingCandidate(row.feature)||row.tag==0);
        long tag=byFeature?0:row.tag;String feature=row.feature==null?null:row.feature.key();
        AlertDialog confirm=new AlertDialog.Builder(this).setTitle("记为不符合？").setMessage("这 "+rejected.size()+" 张不会再推荐此标签，可在底部“不符合标签”中查看和恢复。")
                .setNegativeButton("取消",null).setPositiveButton("确定",(d,w)->work(()->{store.reject(feature,tag,rejected,false);return true;},done->{parent.dialog.dismiss();staged.remove(row.key());refresh();})).create();
        parent.navigation.push(confirm);
    }
    private void restoreRejected(AssistStore.Rejection rejection){
        AssistImageSheet review=sheet(rejection.title()+" · 不符合标签",rejection.images(),new LinkedHashSet<>(mediaIds(rejection.images())));
        review.action("重新加入候选",()->{List<Models.MediaItem> chosen=review.picked();if(chosen.isEmpty())return;
            work(()->{store.reject(rejection.feature(),rejection.tag(),chosen,true);return chosen.size();},count->{refresh();Ui.toast(this,"已恢复 "+count+" 张的候选资格");});
        }).show();
    }
    private void chooseExisting(boolean artist,AssistDialogs.Navigator nav,BiConsumer<AlertDialog,Models.Tag> selected){
        work(()->{
            TagDraft draft=TagDraft.load(store.library,Collections.emptyList());
            Set<Long> unavailable=artist?AssistRank.characterTags(store):AssistRank.manualOnly(store,draft);
            List<Models.Tag> tags=new ArrayList<>(draft.tags.values());
            tags.removeIf(t->unavailable.contains(t.id)||AssistRank.reservedRating(t.name));return tags;
        },items->{AlertDialog[] form={null};form[0]=AssistDialogs.search(this,nav,"关联已有标签","选择当前模型标签要关联的图库标签。",items,t->t.name,tag->selected.accept(form[0],tag));});
    }
    static <T> void searchable(Activity a,String title,List<T> values,Function<T,String> name,Consumer<T> selected){
        LinearLayout body=TagUi.column(a);
        EditText query=TagUi.field(a,"搜索");query.setSingleLine(true);body.addView(query);
        ListView list=new ListView(a);body.addView(list,new LinearLayout.LayoutParams(-1,Ui.dp(a,350)));
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle(title).setView(body).setNegativeButton("取消",null).create();
        List<T> visible=new ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger generation=new java.util.concurrent.atomic.AtomicInteger();
        Runnable filter=()->{
            String q=query.getText().toString().trim().toLowerCase(Locale.ROOT);int request=generation.incrementAndGet();
            Runnable collect=()->{
                if(generation.get()!=request)return;
                List<T> matched=new ArrayList<>();List<String> labels=new ArrayList<>();
                for(T t:values){
                    if(generation.get()!=request)return;
                    String label=name.apply(t);if(label.toLowerCase(Locale.ROOT).contains(q)){matched.add(t);labels.add(label);if(matched.size()>=160)break;}
                }
                a.runOnUiThread(()->{if(dialog.isShowing()&&generation.get()==request){
                    visible.clear();visible.addAll(matched);list.setAdapter(new ArrayAdapter<>(a,android.R.layout.simple_list_item_1,labels));
                }});
            };
            if(!q.isEmpty()&&values.size()>1500){list.setAdapter(null);visible.clear();TaskUi.worker.execute(collect);}else collect.run();
        };
        query.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){filter.run();}
            public void afterTextChanged(android.text.Editable editable){}
        });
        list.setOnItemClickListener((p,v,pos,id)->{T item=visible.get(pos);dialog.dismiss();selected.accept(item);});
        dialog.setOnDismissListener(d->generation.incrementAndGet());dialog.show();filter.run();
    }
    private void choose(AssistRank.Row row,long tag,String feature,String name){
        choose(row,tag,feature,name,new AssistDialogs.Navigator());
    }
    private void choose(AssistRank.Row row,long tag,String feature,String name,AssistDialogs.Navigator navigation){
        if(name.isEmpty()){Ui.toast(this,"请输入标签名称");return;}
        AssistStore current=store;
        List<Models.MediaItem> scope=images;
        work(()->prepareReview(current,scope,row,tag,feature,ignored->{}),
                found->showReview(row,tag,feature,name,found,navigation));
    }

    private static AssistStore.ReviewImages prepareReview(AssistStore current,List<Models.MediaItem> scope,
            AssistRank.Row row,long tag,String feature,java.util.function.IntConsumer progress){
        boolean matchesOnly=AssistRank.ratingCandidate(row.feature)||row.feature!=null&&AssistRank.artist(row.feature);
        List<Models.MediaItem> candidates=matchesOnly?scope.stream().filter(image->row.scores.containsKey(image.id)).toList():scope;
        AssistStore.ReviewImages found=current.reviewImages(candidates,tag,row.tag>0?null:feature,progress);
        found.eligible().sort(Comparator.<Models.MediaItem>comparingInt(image->row.scores.getOrDefault(image.id,0)).reversed());
        return found;
    }

    private void showReview(AssistRank.Row row,long tag,String feature,String name,AssistStore.ReviewImages found,AssistDialogs.Navigator navigation){
        boolean artist=row.feature!=null&&AssistRank.artist(row.feature),rating=AssistRank.ratingCandidate(row.feature);
        if(!rating&&AssistRank.reservedRating(name)||!artist&&AssistRank.artistPrefix(name)){Ui.toast(this,"请使用对应的候选类型确认标签");return;}
        String stageKey=row.feature!=null&&(artist||rating)?row.feature.key():(row.feature!=null&&AssistRank.role(row.feature)?"c":"")+(tag>0?"t"+tag:"f"+row.feature.key);
        AssistStore.Confirmation prior=staged.get(stageKey);
        String draftKey=engine.id+"|"+stageKey+"|"+name;
        Set<Long> checked=new LinkedHashSet<>();
        boolean sameTarget=prior!=null&&prior.tag==tag&&prior.name.equals(name);
        if(sameTarget)for(Models.MediaItem image:prior.images)checked.add(image.id);
        if(!sameTarget||row.tag!=tag)checked.addAll(row.scores.keySet());
        String draft=reviewDrafts.getString(draftKey);
        if(draft!=null)try{
            List<Long> restored=SelectionStore.read(this,draft);
            checked.clear();
            checked.addAll(restored);
        }catch(java.io.IOException unavailable){
            Ui.toast(this,"暂存的核对选择已失效");
        }finally{reviewDrafts.remove(draftKey);}
        AssistImageSheet review=candidateSheet(row,name+" · 核对标签",found.eligible(),checked);
        review.existing=found.tagged();
        review.editInViewer(id->openReviewViewer(review,draftKey,name,id));
        review.action("加入本批",()->{
            List<Models.MediaItem> additions=review.pickedNew();
            if(additions.isEmpty()){
                staged.remove(stageKey);
                Ui.toast(this,"所选图片已有此标签，没有新增标注");
            }else staged.put(stageKey,new AssistStore.Confirmation(tag,artist||rating?feature:null,name,additions,false));
            render();
        }).open("不符合",()->reject(row,review.picked(),review))
                .popup("忽略标签",anchor->ignoreMenu(row,rating,anchor,review.dialog::dismiss)).show(navigation);
    }

    private void associate(AssistRank.Row row,Models.Tag tag,AssistDialogs.Navigator navigation){
        if(associationRunning){Ui.toast(this,"另一个标签正在关联");return;}
        AssistStore current=store;
        List<Models.MediaItem> scope=images;
        boolean matchesOnly=AssistRank.artist(row.feature);
        int total=matchesOnly?row.scores.size():scope.size();
        navigation.close();
        associationRunning=true;
        updateAssociation("正在关联「"+tag.name+"」…");
        TaskUi.associationWorker.execute(()->{
            boolean saved=false;
            try{
                current.link(row.feature.key(),tag.id);
                saved=true;
                sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));
                runOnUiThread(()->{if(alive())updateAssociation("正在准备「"+tag.name+"」 · 0 / "+total+" 张");});
                long[] lastUpdate={0};
                AssistStore.ReviewImages found=prepareReview(current,scope,row,tag.id,row.feature.key(),done->{
                    long now=android.os.SystemClock.elapsedRealtime();
                    if(done!=total&&now-lastUpdate[0]<150)return;
                    lastUpdate[0]=now;
                    runOnUiThread(()->{if(alive())updateAssociation("正在准备「"+tag.name+"」 · "+done+" / "+total+" 张");});
                });
                runOnUiThread(()->finishAssociation(true,new LinkedReview(row,tag,found),null));
            }catch(Exception error){
                boolean linked=saved;
                runOnUiThread(()->finishAssociation(linked,null,SidecarManager.message(error)));
            }
        });
    }

    private void finishAssociation(boolean saved,LinkedReview ready,String error){
        if(!alive())return;
        associationRunning=false;
        if(saved){reportChange();refresh();}
        if(ready!=null)readyAssociations.put(ready.row().feature.key(),ready);
        updateAssociation(error==null?null:(saved?"标签已关联，读取核对图片失败 · ":"关联失败 · ")+error);
    }

    private void updateAssociation(String status){
        boolean ready=!readyAssociations.isEmpty();
        associationStatus.setText(status!=null?status:readyAssociations.size()+" 项关联待核对");
        associationBar.setVisibility(status!=null||ready?View.VISIBLE:View.GONE);
        associationReview.setVisibility(ready?View.VISIBLE:View.GONE);
    }

    private void openAssociation(View anchor){
        if(readyAssociations.isEmpty())return;
        if(readyAssociations.size()==1){openAssociation(readyAssociations.keySet().iterator().next());return;}
        PopupMenu menu=new PopupMenu(this,anchor);
        readyAssociations.forEach((key,value)->menu.getMenu().add(value.tag().name+" · "+value.row().title)
                .setOnMenuItemClickListener(item->{openAssociation(key);return true;}));
        menu.show();
    }

    private void openAssociation(String key){
        LinkedReview ready=readyAssociations.remove(key);
        if(ready==null)return;
        if(!associationRunning)updateAssociation(null);
        showReview(ready.row(),ready.tag().id,key,ready.tag().name,ready.images(),new AssistDialogs.Navigator());
    }

    private static List<Long> mediaIds(List<Models.MediaItem> items){
        List<Long> out=new ArrayList<>();for(Models.MediaItem m:items)out.add(m.id);return out;
    }
    private void openReviewViewer(AssistImageSheet sheet,String key,String label,long id){
        try{
            String selectionToken=SelectionStore.save(this,mediaIds(sheet.images));
            String picks=SelectionStore.save(this,new ArrayList<>(sheet.checked));
            reviewingSheet=sheet;
            reviewingKey=key;
            startActivityForResult(new Intent(this,ViewerActivity.class).putExtra("selectedId",id)
                    .putExtra("readOnlyReview",true).putExtra("selection",selectionToken)
                    .putExtra(ViewerActivity.REVIEW_SELECTION,picks).putExtra(ViewerActivity.REVIEW_LABEL,label),REVIEW_VIEWER);
        }catch(IllegalStateException error){Ui.toast(this,SidecarManager.message(error));}
    }

    private void applyViewerSelection(int result,Intent data){
        String key=reviewingKey;
        AssistImageSheet sheet=reviewingSheet;
        reviewingKey=null;
        reviewingSheet=null;
        if(result!=RESULT_OK||data==null||key==null)return;
        String picks=data.getStringExtra(ViewerActivity.REVIEW_SELECTION);
        if(picks==null)return;
        if(sheet==null||!sheet.dialog.isShowing()){
            reviewDrafts.putString(key,picks);
            return;
        }
        try{sheet.select(SelectionStore.read(this,picks));}
        catch(java.io.IOException unavailable){Ui.toast(this,"无法恢复大图核对选择");}
    }

    private void preview(List<Models.MediaItem> items,long id){
        startActivity(new Intent(this,ViewerActivity.class).putExtra("selectedId",id).putExtra("readOnlyReview",true)
                .putExtra("selection",SelectionStore.save(this,mediaIds(items))));
    }
    private void menu(View anchor){
        PopupMenu m=new PopupMenu(this,anchor);
        m.getMenu().setGroupDividerEnabled(true);menuHeading(m.getMenu(),1,"模型配置");
        m.getMenu().add(1,m.getMenu().size()+1,0,"模型任务管理").setOnMenuItemClickListener(i->{startActivity(new Intent(this,ModelTasksActivity.class));return true;});
        m.getMenu().add(1,m.getMenu().size()+1,0,"切换识别模型").setOnMenuItemClickListener(i->{chooseEngine();return true;});
        if(BuildConfig.MODEL_ACCEL)m.getMenu().add(1,m.getMenu().size()+1,0,"模型加速配置").setOnMenuItemClickListener(i->{TagInference.settings(this);return true;});
        menuHeading(m.getMenu(),2,"全局");
        m.getMenu().add(2,m.getMenu().size()+1,0,"模型-图库标签映射").setOnMenuItemClickListener(i->{AssistMappingManager.open(this,store,this::definitionChanged);return true;});
        m.getMenu().add(2,m.getMenu().size()+1,0,"全局忽略标签管理").setOnMenuItemClickListener(i->{manageIgnores();return true;});
        if(engine==AssistEngine.HARUKA)m.getMenu().add(2,m.getMenu().size()+1,0,"翻译模型标签")
                .setCheckable(true).setChecked(translateModelTags).setOnMenuItemClickListener(item->{
                    translateModelTags=!translateModelTags;
                    getSharedPreferences("assist",0).edit().putBoolean("translateModelTags",translateModelTags).apply();
                    render();
                    loadTranslations();
                    return true;
                });
        m.getMenu().add(2,m.getMenu().size()+1,0,"显示置信度")
                .setCheckable(true).setChecked(showConfidence).setOnMenuItemClickListener(item->{
                    showConfidence=!showConfidence;
                    getSharedPreferences("assist",0).edit().putBoolean("showConfidence",showConfidence).apply();
                    render();
                    return true;
                });
        menuHeading(m.getMenu(),3,"对当前所选图片操作");
        m.getMenu().add(3,m.getMenu().size()+1,0,"撤销上一批标签标注").setOnMenuItemClickListener(i->{undoBatch();return true;});
        SubMenu sorting=m.getMenu().addSubMenu(3,m.getMenu().size()+1,0,"推荐标签排序方式");
        String[] sortLabels={"置信度（降序）","名称（升序）","推荐图片数量（降序）"};
        for(int n=0;n<sortLabels.length;n++){final int value=n;sorting.add(4,300+n,n,sortLabels[n]).setCheckable(true).setChecked(recommendationSort==n).setOnMenuItemClickListener(item->{
            recommendationSort=value;getSharedPreferences("assist",0).edit().putInt("recommendationSort",value).apply();AssistRank.order(result,value);render();return true;
        });}sorting.setGroupCheckable(4,true,true);
        m.show();
    }
    private void menuHeading(Menu menu,int group,String text){
        android.text.SpannableString title=new android.text.SpannableString(text);
        title.setSpan(new android.text.style.RelativeSizeSpan(.8f),0,title.length(),0);
        title.setSpan(new android.text.style.ForegroundColorSpan(getColor(R.color.muted)),0,title.length(),0);
        menu.add(group,menu.size()+1,0,title).setEnabled(false);
    }
    private void ignoreGlobally(AssistStore.Ignore rule,Runnable close){
        work(()->{store.ignore(rule,true);return store.ignores();},saved->{
            close.run();syncGlobalIgnores(saved,result.links);render();refresh();Ui.toast(this,"已全局忽略「"+rule.label()+"」");
        });
    }
    private void manageIgnores(){AssistIgnoreManager.open(this,store,this::refresh);}
    private String pendingImport;
    private void chooseEngine(){
        if(AssistScanService.running||associationRunning||busy||applying||!staged.isEmpty()){Ui.toast(this,"请先暂停识别或处理已加入本批的标签");return;}
        new AlertDialog.Builder(this).setTitle("识别模型")
                .setSingleChoiceItems(Arrays.stream(AssistEngine.values()).map(model->model.title).toArray(String[]::new),engine.ordinal(),(d,i)->{
                    d.dismiss();AssistEngine next=AssistEngine.values()[i];if(next==engine)return;
                    try{
                        loadEngine(next);next.select(this);getIntent().removeExtra("taskModel");getIntent().removeExtra("autoStarted");
                        readyAssociations.clear();updateAssociation(null);
                        result=new AssistRank.Result();ignored.clear();sessionTaskToken=null;render();showProgress(null);refresh();loadTranslations();
                    }catch(Exception e){Ui.toast(this,SidecarManager.message(e));}
                }).setNegativeButton("取消",null).show();
    }
    private void apply(){
        if(staged.isEmpty()||busy||applying)return;
        Map<String,AssistStore.Confirmation> selected=new LinkedHashMap<>(staged);
        List<AssistStore.Confirmation> pending=new ArrayList<>(selected.values());
        Set<Long> created=new HashSet<>(createdTags);
        AssistStore current=store;
        batchWork("正在核对本批标签…",()->current.summarize(pending,created),summary->{
            if(summary.isEmpty()){Ui.toast(this,"没有可新增的标注");refresh();return;}
            TagUi.confirm(this,"应用 "+summary.size()+" 项标签","将已确认标签保存到图库数据库，元数据未写入磁盘\n\n"+batchText(summary),
                    ()->batchWork("正在应用标签…",()->{
                        long[] last={-150};
                        TaskUi.Progress progress=new TaskUi.Progress(message->{
                            long now=android.os.SystemClock.elapsedRealtime();
                            if(now-last[0]<150)return;
                            last[0]=now;
                            runOnUiThread(()->{if(alive()&&applying)batchStatus.setText(message);});
                        });
                        int n=current.apply(pending,reviewSession,progress);
                        if(n>0)changed();
                        return n;
                    },n->{
                        selected.forEach(staged::remove);
                        if(n>0){
                            for(AssistStore.Confirmation choice:pending)createdTags.remove(choice.tag);
                            reportChange();
                        }
                        render();
                        Ui.toast(this,n>0?"元数据已保存":"没有可新增的标注");
                        refresh();
                    }));
        });
    }

    private <T> void batchWork(String status,Callable<T> action,Consumer<T> done){
        if(applying)return;
        setApplying(status);
        TaskUi.annotationWorker.execute(()->{
            try{
                T value=action.call();
                runOnUiThread(()->{if(alive()){setApplying(null);done.accept(value);}});
            }catch(Exception error){
                runOnUiThread(()->{if(alive()){setApplying(null);Ui.toast(this,SidecarManager.message(error));}});
            }
        });
    }

    private void setApplying(String message){
        applying=message!=null;
        batchStatus.setText(message);
        batchStatus.setVisibility(applying?View.VISIBLE:View.GONE);
        updateBatchActions();
    }
    private void undoBatch(){
        if(applying){Ui.toast(this,"正在应用标签，请稍候");return;}
        work(()->store.lastBatch(reviewSession),summary->{
            if(summary.tags().isEmpty()){Ui.toast(this,"本次进入推荐页后没有可撤销的标注");return;}
            AssistImageSheet review=sheet("撤销上一批标签标注",summary.images(),null);
            review.details("本次进入推荐页的第 "+summary.ordinal()+" 批 · "+summary.images().size()+" 张图片\n只移除本批新增标注，保留原有标签\n"+batchText(summary.tags()));
            review.action("撤销本批标注",()->work(()->{int n=store.undo(summary.id(),reviewSession);if(n>0)changed();return n;},n->{
                if(n>0)reportChange();Ui.toast(this,"已撤销 "+n+" 项标注");refresh();
            })).show();
        });
    }
    private static String batchText(List<AssistStore.BatchTag> tags){
        StringBuilder text=new StringBuilder();
        for(AssistStore.BatchTag tag:tags){if(text.length()>0)text.append('\n');text.append(tag.added()?"新增 · ":"").append(tag.name()).append(" · ").append(tag.count()).append(" 张");}
        return text.toString();
    }
    private void changed(){
        MetadataQueue.changed(this);sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));
    }
    private <T> void work(Callable<T> action,Consumer<T> done){
        if(busy)return;busy=true;apply.setEnabled(false);
        TaskUi.worker.execute(()->{
            try{T value=action.call();runOnUiThread(()->{if(alive()){busy=false;render();done.accept(value);}});}
            catch(Exception error){runOnUiThread(()->{if(alive()){busy=false;render();Ui.toast(this,SidecarManager.message(error));}});}
        });
    }
    @Override public void onBackPressed(){
        if(applying){
            Ui.toast(this,"正在应用标签，请稍候");
            return;
        }
        if(busy)return;
        if(staged.isEmpty()){super.onBackPressed();return;}
        new AlertDialog.Builder(this).setTitle("放弃尚未应用的推荐？").setNegativeButton("继续核对",null).setPositiveButton("放弃",(d,w)->finish()).show();
    }
    private interface Callable<T>{T call()throws Exception;}
}
