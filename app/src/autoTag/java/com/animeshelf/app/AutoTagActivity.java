package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public final class AutoTagActivity extends BaseGalleryActivity {
    private static final int IMPORT=151, IMPORT_WD=152, PICK_PAGE=96;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Set<Long> checked=new LinkedHashSet<>();
    private final List<Long> examples=new ArrayList<>();
    private final List<Models.MediaItem> images=new ArrayList<>();
    private final Set<Long> skipped=new HashSet<>();
    private AppDatabase db;
    private AutoTagStore store;
    private long tag;
    private long lastBatch;
    private volatile int generation;
    private int page,totalCandidates,exampleCount;
    private long exclusionAfter;
    private boolean registered,busy,morePage,resultsVisible,refreshing,artistResults;
    private record Found(AutoTagRank.Result result,boolean artist) {}
    private String mode="results",scopeName="全库";
    private String pickerFilename="";
    private LibraryQuery scope=new LibraryQuery(),pickerScope;
    private LinearLayout controls,actions;
    private TextView status,selection;
    private GridView grid;
    private Button apply,reject,skip,more,scan,search,undo,filter;
    private final BroadcastReceiver changes=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent i){refresh();}
    };

    @Override protected void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);db=AppDatabase.get(this);store=new AutoTagStore(db);tag=getIntent().getLongExtra("tag",0);
        Models.Tag label=db.getTag(tag);
        if(label==null){Ui.toast(this,"标签已不存在");finish();return;}
        String request=saved==null?getIntent().getStringExtra("request"):saved.getString("request");
        if(request!=null)try{
            AutoTagScanService.Request r=AutoTagScanService.Request.parse(request);
            scope=r.query;examples.addAll(r.examples);scopeName=saved==null?scopeLabel():saved.getString("scopeName",scopeLabel());
        }catch(Exception ignored){}
        if(saved!=null){long[] restored=saved.getLongArray("checked");if(restored!=null)for(long id:restored)checked.add(id);}
        LinearLayout root=TagUi.column(this);root.setFitsSystemWindows(true);root.setBackgroundColor(getColor(R.color.ink));
        setContentView(root);Ui.blueChrome(this,root);
        LinearLayout toolbar=Ui.toolbar(this,"自动补标 · "+label.name,null,null);root.addView(toolbar);
        toolbar.getChildAt(0).setOnClickListener(v->onBackPressed());
        ImageButton menu=ToolbarIcons.button(this,"moreHorizontal","补标选项",()->{});toolbar.addView(menu);
        menu.setOnClickListener(v->menu(menu));
        controls=new LinearLayout(this);root.addView(controls);
        rowButton(controls,"搜索范围",()->chooseScope(false));
        rowButton(controls,"挑选示例",this::pickExamples);
        scan=rowButton(controls,"示例索引",this::scan);
        status=Ui.muted(this,"");status.setPadding(Ui.dp(this,12),Ui.dp(this,6),Ui.dp(this,12),Ui.dp(this,6));root.addView(status);
        LinearLayout row=new LinearLayout(this);root.addView(row);
        search=rowButton(row,"查找候选",this::find);
        undo=rowButton(row,"撤销上批",this::undo);
        filter=rowButton(row,"按文件名找示例",this::filterExamples);
        selection=Ui.muted(this,"");selection.setPadding(Ui.dp(this,12),0,Ui.dp(this,12),Ui.dp(this,4));root.addView(selection);
        grid=new GridView(this);grid.setNumColumns(Math.max(2,getSharedPreferences("display",0).getInt("columns",3)));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);grid.setVerticalSpacing(Ui.dp(this,3));grid.setHorizontalSpacing(Ui.dp(this,3));
        grid.setAdapter(adapter);grid.setOnItemClickListener((parent,v,position,id)->toggle(id));
        grid.setOnItemLongClickListener((parent,v,position,id)->{preview(id);return true;});
        root.addView(grid,new LinearLayout.LayoutParams(-1,0,1));
        more=Ui.button(this,"下一批");more.setOnClickListener(v->next());root.addView(more);
        actions=new LinearLayout(this);root.addView(actions);
        apply=rowButton(actions,"批量应用",this::apply);
        reject=rowButton(actions,"不符合",this::reject);
        skip=rowButton(actions,"跳过",this::skip);
        render();refresh();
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
        m.getMenu().add("恢复使用已标注示例").setOnMenuItemClickListener(item->{examples.clear();backToResults();refresh();return true;});
        m.getMenu().add("关联动漫识别特征").setOnMenuItemClickListener(item->{mapFeature();return true;});
        m.getMenu().add("管理模型关联与示例推荐").setOnMenuItemClickListener(item->{manageAssist();return true;});
        m.getMenu().add("扫描动漫识别索引").setOnMenuItemClickListener(item->{scanWd();return true;});
        m.getMenu().add("从文件导入模型").setOnMenuItemClickListener(item->{
            if(!AutoTagScanService.running)startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),IMPORT);
            else Ui.toast(this,"请先暂停当前扫描");
            return true;
        });
        m.getMenu().add("重试下载（镜像）").setOnMenuItemClickListener(item->{
            if(AutoTagScanService.running)Ui.toast(this,"请先暂停当前扫描");
            else if(AutoTagModel.installed(this))Ui.toast(this,"本地模型已可用");
            else TagUi.confirm(this,"从镜像下载视觉模型？","约 89 MB，下载后会核对官方文件校验码。",()->launch(null,request(),true));
            return true;
        });
        m.getMenu().add("使用说明").setOnMenuItemClickListener(item->{
            new GalleryDialogBuilder(this).setTitle("自动补标 · 试验").setMessage("用已有标签图片或手选示例寻找相似图片。点击缩略图勾选，长按查看原图。批量应用只更新试验图库，之后可自行保存元数据。不符合会为当前标签排除，跳过仅暂时隐藏。")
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
    private String request(){return new AutoTagScanService.Request(scope,tag,new ArrayList<>(examples)).json();}
    private AssistEngine engine(){String requested=getIntent().getStringExtra("taskModel");return requested==null?AssistEngine.selected(this):AssistEngine.ofRequest(requested);}
    private String wdRequest(){return engine().request(AssistScanService.scope(scope.json(),tag));}
    private void manageAssist(){
        AssistStore assist=new AssistStore(db,engine());
        work(()->{
            TagDraft draft=TagDraft.load(db,Collections.emptyList());
            if(AssistRank.reservedRating(draft.label(tag)))throw new IllegalArgumentException("分级请单独维护");
            return AssistRank.artistTags(assist,draft).contains(tag)?null:assist.personal().getOrDefault(tag,"JK".equalsIgnoreCase(draft.label(tag)));
        },enabled->{
            AlertDialog.Builder dialog=new GalleryDialogBuilder(this).setTitle("模型关联与示例推荐")
                    .setNeutralButton("解除模型关联",(d,w)->work(()->{assist.unmap(tag);return true;},ok->{Ui.toast(this,"已解除手动关联");find();}))
                    .setNegativeButton("取消",null);
            if(enabled==null)dialog.setMessage("画师候选使用当前模型的画师词表，需要 Haruka 或 PixAI。解除手动关联不会修改已经确认的画师标签。");
            else dialog.setMessage("示例推荐会参考已确认的示例和排除记录。解除关联只移除手动设置。")
                    .setPositiveButton(enabled?"关闭示例推荐":"开启示例推荐",(d,w)->work(()->{assist.personal(tag,!enabled);return true;},ok->Ui.toast(this,"设置已保存")));
            dialog.show();
        });
    }
    private void mapFeature(){
        work(()->{
            TagDraft draft=TagDraft.load(db,Collections.emptyList());
            AssistStore assist=new AssistStore(db,engine());
            if(AssistRank.reservedRating(draft.label(tag)))throw new IllegalArgumentException("分级请单独维护");
            boolean artist=AssistRank.artistTags(assist,draft).contains(tag),role=AssistRank.characterTags(assist).contains(tag);
            if(artist&&!assist.engine.supportsArtists())throw new IllegalArgumentException("画师关联需要 Haruka 或 PixAI，请在推荐标签页切换模型");
            List<AssistRank.Feature> out=new ArrayList<>();
            for(AssistRank.Feature f:AssistRank.load(this,assist.engine))if(AssistRank.linkable(f)&&(!artist||AssistRank.artist(f))&&(!role||AssistRank.role(f)))out.add(f);
            out.sort(Comparator.comparing(f->f.label));
            return out;
        },features->AssistActivity.searchable(this,"关联动漫识别特征",features,
                f->(AssistRank.role(f)?"角色 · ":AssistRank.artist(f)?"画师 · ":"")+(f.label.equals(f.key)?f.label:f.label+" · "+f.key),
                f->TagUi.confirm(this,"关联“"+f.label+"”？","下次可用该特征查询旧图。关联本身不会添加标签。",()->work(()->{
                    new AssistStore(db).map(f.key(),tag);return true;
                },done->{Ui.toast(this,"已关联，可查找已识别图片");find();}))));
    }
    private void scanWd(){
        if(AssistScanService.running){AssistScanService.requestPause(this);return;}
        if(AutoTagScanService.running){Ui.toast(this,"请先暂停视觉索引扫描");return;}
        if(!AssistModel.installed(this,engine())){
            AssistActivity.modelDialog(this,engine(),()->AssistScanService.launch(this,wdRequest(),null,false),
                    ()->AssistScanService.launch(this,wdRequest(),null,true),()->startActivityForResult(AssistActivity.importIntent(),IMPORT_WD));
        }else AssistScanService.launch(this,wdRequest(),null,false);
    }
    private void scan(){
        if(AssistScanService.running){AssistScanService.requestPause(this);return;}
        if(AutoTagScanService.running){
            AutoTagScanService.requestPause(this);status.setText("正在暂停，已完成的索引会保留…");
            worker.execute(store::requestPause);return;
        }
        if(!AutoTagModel.installed(this)){
            new GalleryDialogBuilder(this).setTitle("准备本地视觉模型").setMessage("首次扫描需下载约 89 MB 的 CLIP 模型，也可从本地文件导入。图片和索引保存在设备上。")
                    .setPositiveButton("下载并扫描",(d,w)->launch(null,request()))
                    .setNeutralButton("导入文件",(d,w)->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),IMPORT))
                    .setNegativeButton("取消",null).show();
        }else{
            work(store::scan,saved->{
                if(saved!=null&&("PAUSED".equals(saved.state)||"ERROR".equals(saved.state)||saved.active())&&!saved.scope.equals(request())){
                    new GalleryDialogBuilder(this).setTitle("继续扫描").setMessage("有一项暂停或未完成的扫描。已建立的索引会保留。")
                            .setPositiveButton("继续原任务",(d,w)->launch(null,saved.scope))
                            .setNeutralButton("扫描当前范围",(d,w)->launch(null,request())).setNegativeButton("取消",null).show();
                }else launch(null,request());
            });
        }
    }
    private void launch(android.net.Uri uri,String request){
        launch(uri,request,false);
    }
    private void launch(android.net.Uri uri,String request,boolean mirror){
        if(AssistScanService.running){Ui.toast(this,"请先暂停动漫识别");return;}
        try{AutoTagScanService.start(this,request,uri,mirror);status.setText("正在准备视觉索引…");}
        catch(RuntimeException e){Ui.toast(this,SidecarManager.message(e));}
    }
    @Override protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(code==IMPORT&&result==RESULT_OK&&data!=null&&data.getData()!=null)launch(data.getData(),request());
        if(code==IMPORT_WD&&result==RESULT_OK&&data!=null&&data.getData()!=null)AssistScanService.launch(this,wdRequest(),data.getData(),false);
    }
    private void refresh(){
        if(!alive()||refreshing)return;
        refreshing=true;
        LibraryQuery current=scope;
        worker.execute(()->{
            try{
                AutoTagStore.Scan saved=store.scan();int[] counts=store.counts(current);long batch=store.lastBatch(tag);
                AssistEngine engine=engine();AssistStore assist=new AssistStore(db,engine);int[] wd=assist.counts(current);AutoTagStore.Scan recognition=assist.scan();
                runOnUiThread(()->{
                    refreshing=false;
                    if(!alive())return;
                    if(current!=scope){refresh();return;}
                    lastBatch=batch;
                    String note="";
                    if(saved!=null){
                        if(AutoTagScanService.running&&saved.active())note=AutoTagScanService.pause?"\n正在暂停…":"\n正在扫描 · 本次已索引 "+saved.done+" 张";
                        else if(saved.active())note="\n上次扫描已中断，可继续";
                        else note="\n"+saved.message;
                    }
                    String wdNote=AssistScanService.running?" · "+(AssistScanService.pausing?"正在暂停":"正在识别"):
                            recognition!=null&&wdRequest().equals(recognition.scope)&&!recognition.message.isEmpty()?" · "+recognition.message:"";
                    status.setText(scopeName+" · 示例索引 "+counts[1]+" / "+counts[0]+" 张"+note
                            +"\n"+engine.title+" "+wd[1]+" / "+wd[0]+" 张 · 待扫描 "+(wd[0]-wd[1])+" 张"+wdNote);
                    scan.setText(AutoTagScanService.running||AssistScanService.running?"暂停扫描":saved!=null&&(saved.active()||"PAUSED".equals(saved.state))?"继续扫描":"示例索引");
                    render();
                });
            }catch(Exception e){runOnUiThread(()->{refreshing=false;if(alive())status.setText(SidecarManager.message(e));});}
        });
    }
    private void find(){
        mode="results";
        LibraryQuery current=scope;List<Long> sample=new ArrayList<>(examples);Set<Long> hidden=new HashSet<>(skipped);int token=generation+1;
        work(()->{
            java.util.function.BooleanSupplier stopped=()->generation!=token||Thread.currentThread().isInterrupted();
            AssistEngine engine=engine();AssistStore assist=new AssistStore(db,engine);
            TagDraft draft=TagDraft.load(db,Collections.emptyList());
            if(AssistRank.reservedRating(draft.label(tag)))throw new IllegalArgumentException("分级请手动维护");
            List<AssistRank.Feature> vocabulary=AssistRank.load(this,engine);
            List<AssistRank.Feature> linked=AssistRank.featuresFor(assist,vocabulary,tag);
            boolean artist=AssistRank.artistTags(assist,draft).contains(tag)||linked.stream().anyMatch(AssistRank::artist);
            if(artist&&!engine.supportsArtists())throw new IllegalArgumentException("画师候选需要 Haruka 或 PixAI，请在推荐标签页切换模型");
            if(artist&&linked.stream().noneMatch(AssistRank::artist))throw new IllegalArgumentException("请先在右上角关联当前模型的画师名称");
            AssistRank.Backfill recognition=AssistRank.backfill(assist,vocabulary,current,tag,sample,hidden,stopped);
            Map<Long,Integer> wd=recognition.scores();
            AutoTagRank.Result visual=artist?new AutoTagRank.Result(Collections.emptyList(),0,0):AutoTagRank.rank(store,current,tag,sample,hidden,stopped);
            Map<Long,Models.MediaItem> media=new HashMap<>();for(Models.MediaItem m:store.media(new ArrayList<>(wd.keySet())))media.put(m.id,m);
            Map<Long,Models.MediaItem> combined=new LinkedHashMap<>();
            for(long id:wd.keySet())if(media.containsKey(id))combined.put(id,media.get(id));
            for(Models.MediaItem m:visual.images())combined.putIfAbsent(m.id,m);
            List<Models.MediaItem> rows=new ArrayList<>(combined.values());if(rows.size()>AutoTagRank.LIMIT)rows=rows.subList(0,AutoTagRank.LIMIT);
            return new Found(new AutoTagRank.Result(rows,Math.max(visual.examples(),recognition.examples()),Math.max(visual.matched(),combined.size())),artist);
        },found->{
            AutoTagRank.Result result=found.result();artistResults=found.artist();
            images.clear();images.addAll(result.images());exampleCount=result.examples();totalCandidates=result.matched();resultsVisible=true;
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
            examples.clear();examples.addAll(checked);backToResults();refresh();return;
        }
        List<Models.MediaItem> batch=picked();if(batch.isEmpty())return;
        if("excluded".equals(mode)){work(()->store.exclude(tag,batch,true),count->reviewed(batch,"已撤销 "+count+" 张的排除"));return;}
        boolean artist=artistResults;
        TagUi.confirm(this,"应用标签到 "+batch.size()+" 张？",(artist?"画师是按画风推测，请先核对署名或来源。\n":"")+"将正式标签保存到试验图库；写入图片元数据仍由你决定。",()->
                work(()->{int count=store.apply(tag,batch,artist);metadataChanged();return count;},count->reviewed(batch,count>0?"元数据已保存":"没有可新增的标注")));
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
                "已选 "+checked.size()+" 张 · "+(examples.isEmpty()?"使用已标注图片":("手选 "+examples.size()+" 张示例"));
        if(results&&resultsVisible&&artistResults){
            text="已选 "+checked.size()+" 张 · "+(images.isEmpty()?"没有把握足够的画师候选":"按画风推测，请核对署名或来源 · "+images.size()+" 个候选");
        }else if(results&&resultsVisible){
            text+="\n"+(exampleCount==0&&images.isEmpty()?"没有匹配的动漫识别结果，也没有已索引的示例":
                    (exampleCount==0?"动漫识别":("动漫识别或 "+exampleCount+" 张示例"))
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
        IntentFilter filter=new IntentFilter(getPackageName()+".AUTO_TAG_CHANGED");
        if(android.os.Build.VERSION.SDK_INT>=33)registerReceiver(changes,filter,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(changes,filter);
        registered=true;refresh();status.postDelayed(tick,1400);
    }
    private final Runnable tick=new Runnable(){
        @Override public void run(){if(registered){if(AutoTagScanService.running||AssistScanService.running)refresh();status.postDelayed(this,1400);}}
    };
    @Override protected void onStop(){
        if(registered){registered=false;unregisterReceiver(changes);status.removeCallbacks(tick);}
        super.onStop();
    }
    @Override public void onBackPressed(){if(busy)return;if(!"results".equals(mode)){backToResults();refresh();}else super.onBackPressed();}
    @Override protected void onSaveInstanceState(Bundle out){
        out.putString("request",request());out.putString("scopeName",scopeName);out.putLongArray("checked",checked.stream().mapToLong(Long::longValue).toArray());
        super.onSaveInstanceState(out);
    }
    @Override protected void onDestroy(){generation++;worker.shutdownNow();super.onDestroy();}
}
