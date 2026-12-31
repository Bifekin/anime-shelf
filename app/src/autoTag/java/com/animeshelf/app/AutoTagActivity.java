package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public final class AutoTagActivity extends BaseGalleryActivity implements TaskFeedback.Detail {
    @Override public boolean showingTask(String token,boolean needsReview){
        return !needsReview&&registered&&scanJob!=null&&token.equals(scanJob.token)&&status.isShown();
    }

    private static final int IMPORT_MODEL=152, PICK_PAGE=96;
    static final int PERSONAL=153;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Set<Long> checked=new LinkedHashSet<>();
    private final List<Long> examples=new ArrayList<>();
    private final List<Models.MediaItem> images=new ArrayList<>();
    private final Set<Long> skipped=new HashSet<>();
    private AppDatabase db;
    private AutoTagStore store;
    private AssistEngine engine;
    private long tag;
    private long lastBatch;
    private AutoTagStore.Scan scanJob;
    private int[] lastCoverage;
    private LibraryQuery counted;
    private boolean recount;
    private volatile int generation;
    private int page,totalCandidates,exampleCount;
    private long exclusionAfter;
    private boolean registered,busy,morePage,resultsVisible,refreshing,refreshQueued,artistResults;
    private boolean useConfirmed;
    private record Found(List<Models.MediaItem> images,int examples,boolean artist) {}
    private String mode="results",scopeName="全库";
    private String pickerFilename="";
    private LibraryQuery scope=new LibraryQuery(),pickerScope;
    private LinearLayout controls,actions;
    private TextView status,selection;
    private GridView grid;
    private Button apply,reject,skip,more,scan,search,undo,filter;
    private final BroadcastReceiver changes=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent intent){
            if(ModelTasks.IMAGE_SEARCH.equals(intent.getStringExtra(ModelTasks.EXTRA_SOURCE)))return;
            scheduleTick();
            refresh(!AssistScanService.running);
        }
    };

    @Override protected void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);db=AppDatabase.get(this);store=new AutoTagStore(db);tag=getIntent().getLongExtra("tag",0);
        Models.Tag label=db.getTag(tag);
        if(label==null){Ui.toast(this,"标签已不存在");finish();return;}
        String model=getIntent().getStringExtra("taskModel");
        if(model!=null&&!AssistEngine.supportsRequest(model)){Ui.toast(this,"识别模型不可用");finish();return;}
        engine=model==null?AssistEngine.selected(this):AssistEngine.ofRequest(model);
        String request=saved==null?getIntent().getStringExtra("request"):saved.getString("request");
        if(request!=null)try{
            org.json.JSONObject payload=new org.json.JSONObject(request);
            if(payload.getLong("tag")!=tag)throw new IllegalArgumentException();
            scope=ImageScope.task(db,payload.getString("query"));
            scopeName=saved==null?scopeLabel():saved.getString("scopeName",scopeLabel());
        }catch(Exception invalid){Ui.toast(this,"原来的识别范围不可用");finish();return;}
        if(saved!=null){
            useConfirmed=saved.getBoolean("confirmedExamples");
            long[] selected=saved.getLongArray("examples");
            if(selected!=null)for(long id:selected)examples.add(id);
        }
        if(saved!=null){long[] restored=saved.getLongArray("checked");if(restored!=null)for(long id:restored)checked.add(id);}
        LinearLayout root=TagUi.column(this);root.setFitsSystemWindows(true);root.setBackgroundColor(getColor(R.color.ink));
        setContentView(root);Ui.blueChrome(this,root);
        LinearLayout toolbar=Ui.toolbar(this,"自动补标 · "+label.name,null,null);root.addView(toolbar);
        toolbar.getChildAt(0).setOnClickListener(v->onBackPressed());
        ImageButton menu=ToolbarIcons.button(this,"moreHorizontal","补标选项",()->{});toolbar.addView(menu);
        menu.setOnClickListener(v->menu(menu));
        controls=new LinearLayout(this);root.addView(controls);
        Ui.themeOverlay(controls,GalleryTone.of(this).card);
        rowButton(controls,"搜索范围",()->chooseScope(false));
        rowButton(controls,"挑选示例",this::pickExamples);
        scan=rowButton(controls,"识别图片",this::scan);
        status=Ui.muted(this,"");status.setPadding(Ui.dp(this,12),Ui.dp(this,6),Ui.dp(this,12),Ui.dp(this,6));root.addView(status);
        Ui.themeText(status,android.graphics.Color.TRANSPARENT);
        LinearLayout row=new LinearLayout(this);root.addView(row);
        search=rowButton(row,"查找候选",this::find);
        undo=rowButton(row,"撤销上批",this::undo);
        filter=rowButton(row,"按文件名找示例",this::filterExamples);
        selection=Ui.muted(this,"");selection.setPadding(Ui.dp(this,12),0,Ui.dp(this,12),Ui.dp(this,4));root.addView(selection);
        Ui.themeText(selection,android.graphics.Color.TRANSPARENT);
        grid=new GridView(this);grid.setNumColumns(MediaPresentation.compactColumns(this));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);grid.setVerticalSpacing(Ui.dp(this,3));grid.setHorizontalSpacing(Ui.dp(this,3));
        grid.setAdapter(adapter);grid.setOnItemClickListener((parent,v,position,id)->toggle(id));
        grid.setOnItemLongClickListener((parent,v,position,id)->{preview(id);return true;});
        root.addView(grid,new LinearLayout.LayoutParams(-1,0,1));
        more=Ui.button(this,"下一批");more.setOnClickListener(v->next());root.addView(more);
        actions=new LinearLayout(this);root.addView(actions);
        Ui.themeOverlay(actions,GalleryTone.of(this).card);
        apply=rowButton(actions,"批量应用",this::apply);
        reject=rowButton(actions,"不符合",this::reject);
        skip=rowButton(actions,"跳过",this::skip);
        render();
        if(getIntent().getBooleanExtra("showExclusions",false)){
            mode="excluded";checked.clear();loadPage();
        }
    }
    private Button rowButton(LinearLayout row,String title,Runnable action){
        Button button=Ui.button(this,title);button.setAllCaps(false);button.setMinWidth(0);button.setMinimumWidth(0);
        button.setPadding(0,0,0,0);row.addView(button,new LinearLayout.LayoutParams(0,Ui.dp(this,48),1));
        button.setOnClickListener(v->action.run());return button;
    }
    private String scopeLabel(){
        if("folder".equals(scope.mode))return SmartValues.folderLabel(scope.folder)+(scope.descendants?"（含子目录）":"");
        if("album".equals(scope.mode)||"smart".equals(scope.mode)){Models.Album a=AlbumRules.definition(db,scope.id);return a==null?"已删除的相册":a.name;}
        return "全库";
    }
    private void menu(View anchor){
        if(busy)return;
        PopupMenu m=new PopupMenu(this,anchor);
        m.getMenu().add("模型任务").setOnMenuItemClickListener(item->{startActivity(new Intent(this,ModelTasksActivity.class));return true;});
        m.getMenu().add("查看已排除图片").setOnMenuItemClickListener(item->{mode="excluded";checked.clear();page=0;exclusionAfter=0;loadPage();return true;});
        if(!skipped.isEmpty())m.getMenu().add("重新显示本次跳过").setOnMenuItemClickListener(item->{skipped.clear();find();return true;});
        m.getMenu().add("使用已标注示例").setOnMenuItemClickListener(item->{
            examples.clear();useConfirmed=true;backToResults();find();return true;
        });
        if(useConfirmed)m.getMenu().add("恢复默认查找").setOnMenuItemClickListener(item->{
            examples.clear();useConfirmed=false;backToResults();refresh();return true;
        });
        m.getMenu().add("关联动漫识别特征").setOnMenuItemClickListener(item->{mapFeature();return true;});
        m.getMenu().add("解除模型关联").setOnMenuItemClickListener(item->{
            TagUi.confirm(this,"解除手动关联？","保留已有标注和同名匹配。",()->
                    work(()->{new AssistStore(db,engine).unmap(tag);return true;},ok->{Ui.toast(this,"已解除手动关联");find();}));
            return true;
        });
        m.getMenu().add("管理模型关联与示例推荐").setOnMenuItemClickListener(item->{
            PersonalActivity.open(this,tag,null);return true;
        });
        m.getMenu().add("使用说明").setOnMenuItemClickListener(item->{
            new GalleryDialogBuilder(this).setTitle("查找待补标图片")
                    .setMessage("候选来自已识别图片。选择范围后点「识别图片」可补齐缺失结果。用已关联的模型特征查找，或参考已标注和手选的示例。长按预览，点按勾选。「不符合」会为当前标签排除图片，「跳过」只对本次生效。")
                    .setPositiveButton("知道了",null).show();return true;
        });
        m.show();
    }
    private void chooseScope(boolean picker){
        if(busy)return;
        new GalleryDialogBuilder(this).setTitle(picker?"从哪里挑示例":"搜索范围")
                .setItems(new String[]{"全库","文件夹","相册"},(dialog,n)->{
                    if(n==0)selectScope(new LibraryQuery(),picker);
                    else if(n==1)SmartValues.chooseFolders(this,"",false,this::alive,text->{
                        Set<String> folders=SmartValues.paths(text);if(folders.size()!=1){Ui.toast(this,"请选择一个文件夹");return;}
                        LibraryQuery q=new LibraryQuery();q.mode="folder";q.folder=folders.iterator().next();
                        new GalleryDialogBuilder(this).setTitle("文件夹范围").setItems(new String[]{"仅当前文件夹","包括子目录"},(d,which)->{
                            q.descendants=which==1;selectScope(q,picker);
                        }).setNegativeButton("取消",null).show();
                    },dialogToTrack->{});
                    else SmartAlbumReferences.choose(this,db,false,0,"",this::alive,id->{
                        LibraryQuery q=new LibraryQuery();q.id=Long.parseLong(id);Models.Album a=AlbumRules.definition(db,q.id);
                        if(a!=null){q.mode=a.smart?"smart":"album";selectScope(q,picker);}
                    },dialogToTrack->{});
                }).setNegativeButton("取消",null).show();
    }
    private void selectScope(LibraryQuery q,boolean picker){
        if(picker){mode="examples";pickerScope=q;pickerFilename="";page=0;checked.clear();checked.addAll(examples);loadPage();}
        else{scope=q;scopeName=scopeLabel();backToResults();refresh();}
    }
    private void pickExamples(){chooseScope(true);}
    private void filterExamples(){
        EditText input=TagUi.field(this,"输入文件名的一部分");input.setText(pickerFilename);
        AlertDialog dialog=new GalleryDialogBuilder(this).setTitle("筛选示例图片").setView(input)
                .setPositiveButton("筛选",(d,w)->setExampleFilter(input.getText().toString().trim()))
                .setNeutralButton("清除",(d,w)->setExampleFilter("")).setNegativeButton("取消",null).create();
        input.requestFocus();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                |android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
    }
    private void setExampleFilter(String filename){
        pickerFilename=filename;pickerScope.filename=filename;page=0;loadPage();
    }
    private void loadPage(){
        int offset=page*PICK_PAGE;String current=mode;long after=exclusionAfter;
        LibraryQuery query=pickerScope;work(()->{
            if("excluded".equals(current))return store.excluded(tag,after);
            SmartRule.Sql condition=store.scope(query);
            return db.rawMedia("SELECT m.* FROM media m WHERE "+condition.where+" ORDER BY m.date_modified DESC,m.id DESC LIMIT ? OFFSET ?",
                    AutoTagStore.args(condition,PICK_PAGE,offset));
        },rows->{images.clear();images.addAll(rows);
            if("excluded".equals(current)&&!rows.isEmpty())exclusionAfter=rows.get(rows.size()-1).id;
            morePage=rows.size()==("excluded".equals(current)?120:PICK_PAGE);render();});
    }
    private void next(){if(busy)return;page++;loadPage();}
    private String request(){return AssistScanService.scope(scope.json(),tag);}
    private String modelRequest(){return engine.request(request());}
    private void mapFeature(){
        work(()->{
            TagDraft draft=TagDraft.load(db,Collections.emptyList());
            AssistStore assist=new AssistStore(db,engine);
            if(AssistRank.reservedRating(draft.label(tag)))throw new IllegalArgumentException("分级请单独维护");
            boolean artist=AssistRank.artistTags(assist,draft).contains(tag),role=AssistRank.characterTags(assist).contains(tag);
            if(artist&&!assist.engine.supportsArtists())throw new IllegalArgumentException("当前模型不支持画师关联");
            List<AssistRank.Feature> out=new ArrayList<>();
            for(AssistRank.Feature f:AssistRank.load(this,assist.engine))if(AssistRank.linkable(f)&&(!artist||AssistRank.artist(f))&&(!role||AssistRank.role(f)))out.add(f);
            out.sort(Comparator.comparing(f->f.label));
            return out;
        },features->AssistActivity.searchable(this,"关联动漫识别特征",features,
                f->(AssistRank.role(f)?"角色 · ":AssistRank.artist(f)?"画师 · ":"")+(f.label.equals(f.key)?f.label:f.label+" · "+f.key),
                f->TagUi.confirm(this,"关联“"+f.label+"”？","下次可用该特征查询旧图。关联本身不会添加标签。",()->work(()->{
                    new AssistStore(db,engine).map(f.key(),tag);return true;
                },done->{Ui.toast(this,"已关联，可查找已识别图片");find();}))));
    }
    private void scan(){
        if(AssistScanService.running){AssistScanService.taskAction(this,modelRequest(),scanJob);return;}
        String spec=modelRequest();
        if(!AssistModel.installed(this,engine)){
            AssistActivity.modelDialog(this,engine,()->AssistScanService.launch(this,spec,null,false),
                    ()->AssistScanService.launch(this,spec,null,true),
                    ()->startActivityForResult(AssistActivity.importIntent(),IMPORT_MODEL));
        }else AssistScanService.launch(this,spec,null,false);
    }
    @Override protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(code==PERSONAL&&result==RESULT_OK){
            if(data!=null&&data.getBooleanExtra("showExclusions",false)){
                mode="excluded";checked.clear();page=0;exclusionAfter=0;loadPage();
            }else if(resultsVisible&&"results".equals(mode))find();
        }
        if(code==IMPORT_MODEL&&result==RESULT_OK&&data!=null&&data.getData()!=null)
            AssistScanService.launch(this,modelRequest(),data.getData(),false);
    }
    private boolean finishRefresh(LibraryQuery requested){
        refreshing=false;
        if(!registered||!alive())return false;
        if(refreshQueued||requested!=scope){
            refreshQueued=false;
            refresh(false);
            return false;
        }
        return true;
    }
    private void refresh(){refresh(true);}
    private void refresh(boolean exact){
        recount|=exact;
        if(!registered||!alive())return;
        if(refreshing){refreshQueued=true;return;}
        refreshing=true;
        LibraryQuery current=scope;
        int[] previous=counted==current&&!recount?lastCoverage:null;
        recount=false;
        long previousBatch=lastBatch;
        worker.execute(()->{
            try{
                long batch=previous==null?store.lastBatch(tag):previousBatch;
                AssistStore assist=new AssistStore(db,engine);
                int[] counts=previous==null?assist.counts(current):previous;
                AutoTagStore.Scan recognition=assist.scan(engine.request(AssistScanService.scope(current.json(),tag)));
                runOnUiThread(()->{
                    if(!finishRefresh(current))return;
                    lastBatch=batch;
                    counted=current;
                    lastCoverage=counts;
                    scanJob=recognition;
                    boolean running=AssistScanService.running;
                    boolean mine=AssistScanService.current(modelRequest(),recognition);
                    String note=running?!mine?" · 正在识别其他图片":AssistScanService.pausing?" · 正在暂停":
                            " · 本次已处理 "+recognition.done+" / "+recognition.total+" 张":
                            recognition!=null&&!recognition.message.isEmpty()?" · "+recognition.message:"";
                    status.setText(scopeName+" · "+engine.shortTitle()+(running?" 上次核对已识别 ":" 已识别 ")
                            +counts[1]+" / "+counts[0]+" 张"+note);
                    scan.setText(running?mine?"暂停识别":"查看运行任务":
                            recognition!=null&&ModelTasks.unfinished(recognition.state)?"继续识别":"识别图片");
                    render();
                });
            }catch(Exception e){runOnUiThread(()->{if(finishRefresh(current))status.setText(SidecarManager.message(e));});}
        });
    }
    private void find(){
        mode="results";
        LibraryQuery current=scope;List<Long> sample=new ArrayList<>(examples);Set<Long> hidden=new HashSet<>(skipped);int token=generation+1;
        work(()->{
            java.util.function.BooleanSupplier stopped=()->generation!=token||Thread.currentThread().isInterrupted();
            AssistStore assist=new AssistStore(db,engine);
            TagDraft draft=TagDraft.load(db,Collections.emptyList());
            if(AssistRank.reservedRating(draft.label(tag)))throw new IllegalArgumentException("分级请手动维护");
            List<AssistRank.Feature> vocabulary=AssistRank.load(this,engine);
            List<AssistRank.Feature> linked=AssistRank.featuresFor(assist,vocabulary,tag);
            boolean artist=AssistRank.artistTags(assist,draft).contains(tag)||linked.stream().anyMatch(AssistRank::artist);
            if(artist&&!engine.supportsArtists())throw new IllegalArgumentException("当前模型不支持画师候选");
            if(artist&&linked.stream().noneMatch(AssistRank::artist))throw new IllegalArgumentException("请先在右上角关联当前模型的画师名称");
            AssistRank.Backfill recognition=AssistRank.backfill(assist,vocabulary,current,tag,sample,hidden,stopped,useConfirmed);
            List<Long> ids=new ArrayList<>(recognition.scores().keySet());
            Map<Long,Models.MediaItem> media=new HashMap<>();
            for(Models.MediaItem item:store.media(ids))media.put(item.id,item);
            List<Models.MediaItem> rows=new ArrayList<>(ids.size());
            for(long id:ids)if(media.containsKey(id))rows.add(media.get(id));
            return new Found(rows,recognition.examples(),artist);
        },found->{
            artistResults=found.artist();
            images.clear();images.addAll(found.images());exampleCount=found.examples();
            totalCandidates=images.size();resultsVisible=true;
            checked.retainAll(ids(images));render();
        });
    }
    private static List<Long> ids(List<Models.MediaItem> rows){List<Long> ids=new ArrayList<>();for(Models.MediaItem row:rows)ids.add(row.id);return ids;}
    private void toggle(long id){
        if(busy)return;
        if(!checked.remove(id)){
            if("examples".equals(mode)&&checked.size()>=16){Ui.toast(this,"最多挑选 16 张示例");return;}
            checked.add(id);
        }
        render();
    }
    private void preview(long id){
        Intent preview=new Intent(this,ViewerActivity.class).putExtra("selectedId",id).putExtra("readOnlyReview",true);
        try{preview.putExtra("selection",SelectionStore.save(this,ids(images)));startActivity(preview);}
        catch(Exception e){Ui.toast(this,SidecarManager.message(e));}
    }
    private List<Models.MediaItem> picked(){
        List<Models.MediaItem> picked=new ArrayList<>();for(Models.MediaItem image:images)if(checked.contains(image.id))picked.add(image);
        return picked;
    }
    private void apply(){
        if("examples".equals(mode)){
            examples.clear();examples.addAll(checked);useConfirmed=false;backToResults();refresh();return;
        }
        List<Models.MediaItem> batch=picked();if(batch.isEmpty())return;
        if("excluded".equals(mode)){work(()->store.exclude(tag,batch,true),count->reviewed(batch,"已撤销 "+count+" 张的排除"));return;}
        boolean artist=artistResults;
        TagUi.confirm(this,"应用标签到 "+batch.size()+" 张？",(artist?"画师是按画风推测，请先核对署名或来源。\n":"")+"标签将加入图库。保存元数据时再写入 XMP。",()->
                work(()->{int count=store.apply(tag,batch,artist);metadataChanged();return count;},count->reviewed(batch,count>0?"已为 "+count+" 张图片补标":"没有可新增的标注")));
    }
    private void reject(){
        List<Models.MediaItem> batch=picked();if(batch.isEmpty())return;
        work(()->store.exclude(tag,batch,false),count->reviewed(batch,"已排除 "+count+" 张，可在右上角撤销"));
    }
    private void reviewed(List<Models.MediaItem> batch,String note){
        images.removeAll(batch);totalCandidates=Math.max(0,totalCandidates-batch.size());checked.clear();Ui.toast(this,note);render();refresh();
        if(images.isEmpty()&&totalCandidates>0&&"results".equals(mode))find();
    }
    private void skip(){
        List<Models.MediaItem> batch=picked();skipped.addAll(ids(batch));images.removeAll(batch);
        totalCandidates=Math.max(0,totalCandidates-batch.size());checked.clear();render();
        if(images.isEmpty()&&totalCandidates>0)find();
    }
    private void undo(){
        long batch=lastBatch;if(batch==0)return;
        TagUi.confirm(this,"撤销上批补标？","仅移除此批新增且仍保留的标签关系。",()->
                work(()->{int count=store.undo(tag,batch);metadataChanged();return count;},count->{
                    Ui.toast(this,"已撤销 "+count+" 张的补标");refresh();if("results".equals(mode))find();
                }));
    }
    private void metadataChanged(){
        MetadataQueue.changed(this);sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));
    }
    private <T> void work(Callable<T> task,Consumer<T> done){
        if(!alive()||busy)return;busy=true;int token=++generation;render();
        worker.execute(()->{
            try{T result=task.call();runOnUiThread(()->{if(alive()&&token==generation){busy=false;done.accept(result);render();}});}
            catch(Exception e){runOnUiThread(()->{if(alive()&&token==generation){busy=false;Ui.toast(this,SidecarManager.message(e));render();}});}
        });
    }
    private boolean alive(){return !isDestroyed()&&!isFinishing();}
    private void backToResults(){mode="results";checked.clear();images.clear();skipped.clear();resultsVisible=false;render();}
    private void render(){
        boolean results="results".equals(mode),picking="examples".equals(mode);
        controls.setVisibility(results?View.VISIBLE:View.GONE);search.setVisibility(results?View.VISIBLE:View.GONE);undo.setVisibility(results?View.VISIBLE:View.GONE);
        filter.setVisibility(picking?View.VISIBLE:View.GONE);filter.setEnabled(!busy);
        filter.setText(pickerFilename.isEmpty()?"按文件名找示例":"筛选："+pickerFilename);
        undo.setEnabled(!busy&&lastBatch>0);search.setEnabled(!busy);scan.setEnabled(!busy);
        more.setVisibility(!results&&morePage?View.VISIBLE:View.GONE);more.setEnabled(!busy);
        apply.setText(picking?"使用所选示例":results?"批量应用":"撤销排除");
        apply.setEnabled(!busy&&(picking||!picked().isEmpty()));
        reject.setVisibility(results?View.VISIBLE:View.GONE);skip.setVisibility(results?View.VISIBLE:View.GONE);
        reject.setEnabled(!busy&&!checked.isEmpty());skip.setEnabled(!busy&&!checked.isEmpty());grid.setEnabled(!busy);
        String text=picking?"勾选典型图片："+checked.size()+" / 16"+(images.isEmpty()?" · 当前没有匹配图片":""):!results?
                "已排除 · 已选 "+checked.size()+(images.isEmpty()?" · 本页没有排除记录":""):
                "已选 "+checked.size()+" 张 · "+(examples.isEmpty()?(useConfirmed?"使用已标注示例":"默认查找"):("手选 "+examples.size()+" 张示例"));
        if(results&&resultsVisible&&artistResults){
            text="已选 "+checked.size()+" 张 · "+(images.isEmpty()?"没有把握足够的画师候选":"按画风推测，请核对署名或来源 · "+images.size()+" 个候选");
        }else if(results&&resultsVisible){
            text+="\n"+(exampleCount==0&&images.isEmpty()?"没有匹配结果，请确认当前范围和示例图片已识别":
                    (exampleCount==0?"模型特征":exampleCount==1?"仅 1 张示例":("参考 "+exampleCount+" 张示例"))
                    +" · 显示 "+images.size()+" / "+totalCandidates+" 个候选 · 已跳过 "+skipped.size());
        }
        selection.setText(busy?"正在处理…":text);adapter.notifyDataSetChanged();
    }
    private final BaseAdapter adapter=new BaseAdapter(){
        @Override public int getCount(){return images.size();}
        @Override public Models.MediaItem getItem(int position){return images.get(position);}
        @Override public long getItemId(int position){return getItem(position).id;}
        @Override public boolean hasStableIds(){return true;}
        @Override public View getView(int position,View recycled,ViewGroup parent){
            FrameLayout tile=recycled instanceof FrameLayout?(FrameLayout)recycled:new FrameLayout(AutoTagActivity.this);
            if(tile.getChildCount()==0){
                ImageView photo=new ImageView(AutoTagActivity.this);photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
                tile.addView(photo,new FrameLayout.LayoutParams(-1,-1));
                TextView mark=new TextView(AutoTagActivity.this);mark.setText("✓");mark.setTextColor(0xffffffff);mark.setBackgroundColor(getColor(R.color.toolbar));
                mark.setGravity(Gravity.CENTER);tile.addView(mark,new FrameLayout.LayoutParams(Ui.dp(AutoTagActivity.this,30),Ui.dp(AutoTagActivity.this,30),Gravity.TOP|Gravity.END));
            }
            int edge=grid.getColumnWidth();if(edge<=0)edge=Ui.dp(AutoTagActivity.this,110);
            tile.setLayoutParams(new AbsListView.LayoutParams(-1,edge));
            Models.MediaItem image=getItem(position);boolean chosen=checked.contains(image.id);
            tile.getChildAt(1).setVisibility(chosen?View.VISIBLE:View.GONE);
            tile.setContentDescription(image.name+(chosen?"，已选":"，未选"));
            ThumbnailLoader.get(AutoTagActivity.this).load(image,(ImageView)tile.getChildAt(0),Math.min(edge,256));return tile;
        }
    };
    @Override protected void onStart(){
        super.onStart();if(status==null)return;
        IntentFilter filter=new IntentFilter(getPackageName()+ModelTasks.CHANGED);
        if(android.os.Build.VERSION.SDK_INT>=33)registerReceiver(changes,filter,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(changes,filter);
        registered=true;refresh();scheduleTick();
    }
    private void scheduleTick(){
        status.removeCallbacks(tick);
        if(registered&&AssistScanService.running)status.postDelayed(tick,1400);
    }
    private final Runnable tick=()->{
        if(!registered||!AssistScanService.running)return;
        if(!refreshing)refresh(false);
        scheduleTick();
    };
    @Override protected void onStop(){
        refreshQueued=false;
        if(registered){registered=false;unregisterReceiver(changes);status.removeCallbacks(tick);}
        super.onStop();
    }
    @Override public void onBackPressed(){if(busy)return;if(!"results".equals(mode)){backToResults();refresh();}else super.onBackPressed();}
    @Override protected void onSaveInstanceState(Bundle out){
        out.putBoolean("confirmedExamples",useConfirmed);
        out.putLongArray("examples",examples.stream().mapToLong(Long::longValue).toArray());
        out.putString("request",request());out.putString("scopeName",scopeName);out.putLongArray("checked",checked.stream().mapToLong(Long::longValue).toArray());
        super.onSaveInstanceState(out);
    }
    @Override protected void onDestroy(){generation++;worker.shutdownNow();super.onDestroy();}
}
