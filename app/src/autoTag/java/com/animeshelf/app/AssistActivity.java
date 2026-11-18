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
    private static final int IMPORT=195;
    private String selection,spec;
    private List<Long> ids;
    private List<Models.MediaItem> images=Collections.emptyList();
    private AssistStore store;
    private AssistEngine engine;
    private AssistRank.Result result=new AssistRank.Result();
    private final Map<String,AssistStore.Confirmation> staged=new LinkedHashMap<>();
    private final Set<String> ignored=new HashSet<>();
    private TextView status;
    private Button scan;
    private ImageButton apply;
    private TextView confirmed;
    private String sessionTaskToken;
    private ListView rows;
    private boolean discovery,showCharacters,showArtists,showRatings,busy,registered;
    private volatile int generation;
    private final BroadcastReceiver changes=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){refresh();}
    };
    private final Runnable tick=new Runnable(){
        @Override public void run(){if(registered){if(AssistScanService.running)progress();status.postDelayed(this,1800);}}
    };
    @Override protected void onCreate(Bundle state){
        Ui.prepare(this);super.onCreate(state);
        selection=getIntent().getStringExtra("selection");
        try{ids=SelectionStore.read(this,selection);String requested=getIntent().getStringExtra("taskModel");
            loadEngine(requested==null?AssistEngine.selected(this):AssistEngine.ofRequest(requested));}
        catch(Exception e){Ui.toast(this,SidecarManager.message(e));finish();return;}
        discovery=state!=null&&state.getBoolean("discovery");
        showCharacters=state!=null&&state.getBoolean("characters");
        showArtists=state!=null&&state.getBoolean("artists");
        showRatings=state!=null&&state.getBoolean("ratings");
        if(state!=null)pendingImport=state.getString("import");
        if(state!=null)sessionTaskToken=state.getString("sessionTaskToken");
        Object retained=getLastNonConfigurationInstance();
        if(retained instanceof ReviewState){
            ReviewState previous=(ReviewState)retained;staged.putAll(previous.staged);ignored.addAll(previous.ignored);
        }
        if(state!=null&&state.getBoolean("libraryChanged")){libraryChanged=true;setResult(RESULT_OK);}
        LinearLayout root=TagUi.column(this);root.setFitsSystemWindows(true);root.setBackgroundColor(getColor(R.color.ink));setContentView(root);Ui.blueChrome(this,root);
        LinearLayout toolbar=Ui.toolbar(this,"推荐标签",null,null);root.addView(toolbar);toolbar.getChildAt(0).setOnClickListener(v->onBackPressed());
        apply=ToolbarIcons.button(this,"check","应用已确认标签",this::apply);
        apply.setImageDrawable(new ToolbarIcons.Icon("check",android.graphics.Color.WHITE));toolbar.addView(apply);
        ImageButton menu=ToolbarIcons.button(this,"moreHorizontal","辅助标注选项",()->{});toolbar.addView(menu);menu.setOnClickListener(v->menu(menu));
        status=Ui.muted(this,"正在读取本批图片…");status.setPadding(Ui.dp(this,16),Ui.dp(this,10),Ui.dp(this,16),Ui.dp(this,8));root.addView(status);
        scan=Ui.button(this,"识别这批图片");root.addView(scan);scan.setOnClickListener(v->scan());
        rows=new ListView(this);rows.setDividerHeight(Ui.dp(this,1));root.addView(rows,new LinearLayout.LayoutParams(-1,0,1));
        confirmed=Ui.muted(this,"");confirmed.setGravity(Gravity.CENTER);confirmed.setPadding(0,Ui.dp(this,8),0,Ui.dp(this,8));root.addView(confirmed);
        render();
    }
    private boolean alive(){return !isFinishing()&&!isDestroyed();}
    private void loadEngine(AssistEngine selected){
        engine=selected;store=new AssistStore(AppDatabase.get(this),engine);
        spec=engine.request(AssistScanService.selection(selection));
    }
    @Override protected void onStart(){
        super.onStart();if(status==null)return;
        IntentFilter filter=new IntentFilter(getPackageName()+".AUTO_TAG_CHANGED");
        if(android.os.Build.VERSION.SDK_INT>=33)registerReceiver(changes,filter,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(changes,filter);
        registered=true;status.postDelayed(tick,1800);refresh();
    }
    @Override protected void onStop(){
        if(registered){registered=false;unregisterReceiver(changes);status.removeCallbacks(tick);}super.onStop();
    }
    @Override protected void onDestroy(){generation++;super.onDestroy();}
    private boolean libraryChanged;
    private void reportChange(){libraryChanged=true;setResult(RESULT_OK);}
    private static final class ReviewState {
        final Map<String,AssistStore.Confirmation> staged;final Set<String> ignored;
        ReviewState(Map<String,AssistStore.Confirmation> staged,Set<String> ignored){this.staged=new LinkedHashMap<>(staged);this.ignored=new HashSet<>(ignored);}
    }
    @Override public Object onRetainNonConfigurationInstance(){return new ReviewState(staged,ignored);}
    @Override protected void onSaveInstanceState(Bundle out){out.putBoolean("discovery",discovery);out.putBoolean("characters",showCharacters);out.putBoolean("artists",showArtists);out.putBoolean("ratings",showRatings);out.putBoolean("libraryChanged",libraryChanged);out.putString("import",pendingImport);out.putString("sessionTaskToken",sessionTaskToken);super.onSaveInstanceState(out);}
    private void refresh(){
        if(!alive())return;
        int request=++generation;
        AssistStore currentStore=store;
        TaskUi.worker.execute(()->{
            try{
                List<AssistRank.Feature> currentFeatures=AssistRank.load(this,currentStore.engine);
                List<Models.MediaItem> current=currentStore.index.media(ids);
                AssistRank.Result found=AssistRank.recommend(currentStore,currentFeatures,current,()->request!=generation);
                AutoTagStore.Scan job=currentStore.scan(currentStore.engine.request(AssistScanService.selection(selection)));
                runOnUiThread(()->{if(alive()&&request==generation){
                    images=current;result=found;render();showProgress(job);
                }});
            }catch(Exception e){runOnUiThread(()->{if(alive()&&request==generation)status.setText(SidecarManager.message(e));});}
        });
    }
    private void progress(){
        TaskUi.worker.execute(()->{
            AutoTagStore.Scan job=store.scan(spec);runOnUiThread(()->{if(alive()&&registered)showProgress(job);});
        });
    }
    private void showProgress(AutoTagStore.Scan job){
        boolean mine=job!=null&&spec.equals(job.scope),live=mine&&AssistScanService.running&&job.token.equals(AssistScanService.liveToken);
        if(live&&job.active())sessionTaskToken=job.token;
        String note=AssistScanService.running?
                (AssistScanService.pausing?"正在暂停…":live?(job.preparing>=0?"准备模型 "+job.preparing+"%":"识别中 · 已处理 "+job.done+" / "+job.total+" 张"):"正在识别其他图片"):
                mine?(job.active()?"上次识别已中断，可继续":job.message):"";
        if(live&&job.active()&&!AssistScanService.pausing&&job.preparing<0&&!job.message.isEmpty())note+="\n"+job.message;
        if(result.indexed>0&&!live&&(job==null||!job.token.equals(sessionTaskToken))){
            String previous=AssistScanService.running?note:mine&&!"DONE".equals(job.state)?withoutTiming(note):"";
            note="已读取本地识别缓存，无需重新推理"+(previous.isEmpty()?"":"\n"+previous);
        }
        status.setText(engine.title+"\n本批 "+images.size()+" 张 · 已识别 "+result.indexed+" 张"
                +(images.size()>result.indexed?" · 待扫描 "+(images.size()-result.indexed)+" 张":"")
                +(ids.size()>images.size()?"\n已跳过视频或无法访问的图片":"")+(note.isEmpty()?"":"\n"+note));
        scan.setText(AssistScanService.running?"暂停识别":result.indexed==images.size()?"刷新推荐":
                !AssistModel.installed(this,engine)?"准备本地模型":mine&&(!"DONE".equals(job.state))?"继续识别":"识别这批图片");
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
    static Intent importIntent(){return new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);}
    private void scan(){
        if(AssistScanService.running){AssistScanService.requestPause(this);return;}
        if(result.indexed==images.size()){sessionTaskToken=null;refresh();return;}
        if(!AssistModel.installed(this,engine)){
            modelDialog(this,engine,()->AssistScanService.launch(this,spec,null,false),()->AssistScanService.launch(this,spec,null,true),
                    ()->startActivityForResult(importIntent(),IMPORT));return;
        }
        AssistScanService.launch(this,spec,null,false);
    }
    @Override protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(code==IMPORT){String request=pendingImport==null?spec:pendingImport;pendingImport=null;
            if(result==RESULT_OK&&data!=null&&data.getData()!=null)AssistScanService.launch(this,request,data.getData(),false);}
    }
    private void render(){
        List<String> labels=new ArrayList<>();List<Runnable> actions=new ArrayList<>();
        Map<Integer,AssistRank.Row> knownRows=new HashMap<>();
        for(AssistRank.Row row:result.known)if(!ignored.contains(row.key())){
            knownRows.put(labels.size(),row);append(labels,actions,row,()->chooseKnown(row));
        }
        if(labels.isEmpty()){labels.add("暂无可直接应用的已有标签");actions.add(()->{});}
        int novel=(int)result.novel.stream().filter(r->!ignored.contains(r.key())).count();
        labels.add((discovery?"▾ ":"▸ ")+"发现新特征 ("+novel+")");actions.add(()->{discovery=!discovery;render();});
        if(discovery)for(AssistRank.Row row:result.novel)if(!ignored.contains(row.key()))append(labels,actions,row,()->discover(row));
        int roleCount=(int)result.characters.stream().filter(r->!ignored.contains(r.key())).count();
        labels.add((showCharacters?"▾ ":"▸ ")+"角色候选 ("+roleCount+")");actions.add(()->{showCharacters=!showCharacters;render();});
        if(showCharacters){
            if(roleCount==0){labels.add("没有把握足够的角色候选");actions.add(()->{});}
            for(AssistRank.Row row:result.characters)if(!ignored.contains(row.key()))
                append(labels,actions,row,()->discover(row));
        }
        if(engine.supportsArtists()){
            int count=(int)result.artists.stream().filter(r->!ignored.contains(r.key())).count();
            labels.add((showArtists?"▾ ":"▸ ")+"画师候选 ("+count+")");actions.add(()->{showArtists=!showArtists;render();});
            if(showArtists){
                labels.add(count==0?"没有把握足够的画师候选":"按画风推测，请核对署名或来源");actions.add(()->{});
                for(AssistRank.Row row:result.artists)if(!ignored.contains(row.key()))
                    append(labels,actions,row,()->discover(row));
            }
        }else{labels.add("画师候选 · 使用 Haruka 或 PixAI");actions.add(this::chooseEngine);}
        int ratingCount=(int)result.ratings.stream().filter(r->!ignored.contains(r.key())).count();
        labels.add((showRatings?"▾ ":"▸ ")+"分级候选 ("+ratingCount+")");actions.add(()->{showRatings=!showRatings;render();});
        if(showRatings){
            if(ratingCount==0){labels.add("暂无 R16 / R18 候选");actions.add(()->{});}
            for(AssistRank.Row row:result.ratings)if(!ignored.contains(row.key()))append(labels,actions,row,()->discover(row));
        }
        int pos=rows.getFirstVisiblePosition();View first=rows.getChildAt(0);int top=first==null?0:first.getTop();
        rows.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,labels){
            @Override public View getView(int position,View view,ViewGroup parent){TextView cell=(TextView)super.getView(position,view,parent);cell.setTextColor(getColor(R.color.text));return cell;}
        });
        rows.setSelectionFromTop(Math.min(pos,Math.max(0,labels.size()-1)),top);
        rows.setOnItemClickListener((parent,view,position,id)->{if(!busy)actions.get(position).run();});
        rows.setOnItemLongClickListener((parent,view,position,id)->{
            AssistRank.Row row=knownRows.get(position);if(busy||row==null)return false;discover(row);return true;
        });
        long n=staged.values().stream().filter(c->!c.images.isEmpty()).map(c->c.name).distinct().count();
        confirmed.setText("已确认标签 · "+n+" 项");apply.setEnabled(!busy&&n>0);apply.setAlpha(apply.isEnabled()?1f:.4f);
    }
    private void append(List<String> labels,List<Runnable> actions,AssistRank.Row row,Runnable action){
        AssistStore.Confirmation c=staged.get(row.key());
        labels.add(row.title+" · 推荐 "+row.scores.size()+"/"+images.size()+" 张"+(c==null?"":" · 已核对 "+c.images.size()+" 张"));
        actions.add(action);
    }
    private void chooseKnown(AssistRank.Row row){
        String key=row.feature!=null&&(AssistRank.role(row.feature)||AssistRank.artist(row.feature)||AssistRank.ratingCandidate(row.feature))?row.feature.key():null;
        choose(row,row.tag,key,row.title);
    }
    private void discover(AssistRank.Row row){
        List<String> labels=new ArrayList<>();List<Runnable> actions=new ArrayList<>();
        labels.add("预览 · "+row.scores.size()+" 张");actions.add(()->previewCandidate(row));
        boolean rating=AssistRank.ratingCandidate(row.feature);
        if(row.tag>0||rating){labels.add("核对并加入本批");actions.add(()->chooseKnown(row));}
        else{
            boolean artist=AssistRank.artist(row.feature);
            String create=artist?"新建画师标签":AssistRank.role(row.feature)?"新建角色标签":"新建标签";
            labels.add(create);actions.add(()->TagUi.input(this,create,"标签名称",row.title,value->choose(row,0,row.feature.key(),value.trim())));
            labels.add("关联已有标签");actions.add(()->chooseExisting(artist,tag->choose(row,tag.id,row.feature.key(),tag.name)));
        }
        labels.add("忽略这个标签");actions.add(()->ignoreMenu(row,rating));
        new AlertDialog.Builder(this).setTitle(row.title).setItems(labels.toArray(new String[0]),(d,w)->actions.get(w).run()).setNegativeButton("取消",null).show();
    }
    private void ignoreMenu(AssistRank.Row row,boolean rating){
        new AlertDialog.Builder(this).setTitle("忽略这个标签").setItems(new String[]{"本次忽略","全局忽略"},(d,w)->{
            if(w==0){ignored.add(row.key());staged.remove(row.key());render();}
            else ignoreGlobally(new AssistStore.Ignore(rating?0:row.tag,row.feature==null?null:row.feature.key(),row.title),false);
        }).setNegativeButton("取消",null).show();
    }
    private void previewCandidate(AssistRank.Row row){
        List<Models.MediaItem> matches=new ArrayList<>();
        for(Models.MediaItem m:images)if(row.scores.containsKey(m.id))matches.add(m);
        matches.sort(Comparator.<Models.MediaItem>comparingInt(m->row.scores.get(m.id)).reversed());
        grid(row.title+" · 预览",matches,null,null,null,null,null);
    }
    private void chooseExisting(boolean artist,Consumer<Models.Tag> selected){
        work(()->{
            TagDraft draft=TagDraft.load(store.library,Collections.emptyList());
            Set<Long> unavailable=artist?AssistRank.characterTags(store):AssistRank.manualOnly(store,draft);
            List<Models.Tag> tags=new ArrayList<>(draft.tags.values());
            tags.removeIf(t->unavailable.contains(t.id)||AssistRank.reservedRating(t.name));return tags;
        },items->
                searchable(this,"关联已有标签",items,t->t.name,selected));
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
        if(name.isEmpty()){Ui.toast(this,"请输入标签名称");return;}
        boolean artist=row.feature!=null&&AssistRank.artist(row.feature);
        boolean rating=AssistRank.ratingCandidate(row.feature);
        if(!rating&&AssistRank.reservedRating(name)||!artist&&AssistRank.artistPrefix(name)){Ui.toast(this,"请使用对应的候选类型确认标签");return;}
        AssistStore.Confirmation prior=staged.get(row.key());
        work(()->{
            if(artist&&tag==0&&TagDraft.load(store.library,Collections.emptyList()).names.containsKey(name))
                throw new IllegalArgumentException("已有同名标签，请使用「关联已有标签」");
            List<Models.MediaItem> eligible=new ArrayList<>();
            for(Models.MediaItem m:images)if(((!artist&&!rating)||row.scores.containsKey(m.id))&&(tag==0||!store.tagsFor(m.id,false).contains(tag)&&!store.tagsFor(m.id,true).contains(tag))
                    &&(feature==null||!store.rejected(feature,m.id)))eligible.add(m);
            eligible.sort(Comparator.<Models.MediaItem>comparingInt(m->row.scores.getOrDefault(m.id,0)).reversed());
            return eligible;
        },eligible->{
            Set<Long> checked=new LinkedHashSet<>();
            if(prior!=null&&prior.tag==tag&&prior.name.equals(name))for(Models.MediaItem m:prior.images)checked.add(m.id);
            else checked.addAll(row.scores.keySet());
            grid(name+(artist?" · 核对画师":" · 核对图片"),eligible,checked,"加入本批","不符合",picked->{
                if(picked.isEmpty())staged.remove(row.key());
                else staged.put(row.key(),new AssistStore.Confirmation(tag,feature,name,picked));
                render();
            },rejected->{
                if(rejected.isEmpty())return;
                TagUi.confirm(this,"记为不符合？","这 "+rejected.size()+" 张不会再推荐此标签，可在右上角撤销排除。",()->{
                    long rejectTag=artist||rating?0:row.tag;String rejectKey=row.feature==null?null:row.feature.key();
                    work(()->{store.reject(rejectKey,rejectTag,rejected,false);return true;},done->{staged.remove(row.key());refresh();});
                });
            });
        });
    }
    private AlertDialog grid(String title,List<Models.MediaItem> items,Set<Long> checked,String ok,String other,
                      Consumer<List<Models.MediaItem>> confirm,Consumer<List<Models.MediaItem>> secondary){
        boolean readOnly=checked==null;
        if(!readOnly)checked.retainAll(mediaIds(items));
        LinearLayout body=TagUi.column(this);TextView count=Ui.muted(this,"");body.addView(count);
        GridView grid=new GridView(this);grid.setNumColumns(3);grid.setHorizontalSpacing(Ui.dp(this,3));grid.setVerticalSpacing(Ui.dp(this,3));
        body.addView(grid,new LinearLayout.LayoutParams(-1,Ui.dp(this,Math.min(340,Math.max(120,getResources().getConfiguration().screenHeightDp/2)))));
        Runnable sync=()->count.setText(readOnly?"   本批有 "+items.size()+" 张获推荐 · 点缩略图查看大图":
                "   已勾选 "+checked.size()+" 张 · 点缩略图调整，长按查看大图");
        BaseAdapter adapter=new BaseAdapter(){
            public int getCount(){return items.size();}public Models.MediaItem getItem(int i){return items.get(i);}
            public long getItemId(int i){return getItem(i).id;}
            public View getView(int position,View convert,ViewGroup parent){
                FrameLayout tile=(FrameLayout)convert;
                if(tile==null){
                    tile=new FrameLayout(AssistActivity.this);
                    ImageView image=new ImageView(AssistActivity.this);image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    tile.addView(image,new FrameLayout.LayoutParams(-1,-1));
                    TextView tick=new TextView(AssistActivity.this);tick.setText("✓");tick.setTextSize(18);tick.setGravity(Gravity.CENTER);tick.setTextColor(0xffffffff);tick.setBackgroundColor(getColor(R.color.toolbar));
                    tile.addView(tick,new FrameLayout.LayoutParams(Ui.dp(AssistActivity.this,28),Ui.dp(AssistActivity.this,28),Gravity.TOP|Gravity.END));
                }
                Models.MediaItem image=getItem(position);int edge=Math.max(Ui.dp(AssistActivity.this,64),grid.getColumnWidth());
                tile.setLayoutParams(new AbsListView.LayoutParams(-1,edge));
                boolean selected=!readOnly&&checked.contains(image.id);
                tile.setContentDescription(readOnly?image.name:image.name+(selected?"，已选":"，未选"));
                tile.getChildAt(1).setVisibility(selected?View.VISIBLE:View.GONE);
                ThumbnailLoader.get(AssistActivity.this).load(image,(ImageView)tile.getChildAt(0),Math.min(edge,256));return tile;
            }
        };
        grid.setAdapter(adapter);grid.setOnItemClickListener((p,v,pos,id)->{
            if(readOnly)preview(items,id);
            else{if(!checked.remove(id))checked.add(id);adapter.notifyDataSetChanged();sync.run();}
        });
        if(!readOnly)grid.setOnItemLongClickListener((p,v,pos,id)->{preview(items,id);return true;});
        sync.run();
        AlertDialog.Builder builder=new AlertDialog.Builder(this).setTitle(title).setView(body).setNegativeButton(readOnly?"返回":"跳过",null);
        if(!readOnly)builder.setPositiveButton(ok,(d,w)->confirm.accept(picked(items,checked)));
        if(other!=null)builder.setNeutralButton(other,(d,w)->secondary.accept(picked(items,checked)));
        return builder.show();
    }
    private static List<Models.MediaItem> picked(List<Models.MediaItem> items,Set<Long> checked){
        List<Models.MediaItem> out=new ArrayList<>();for(Models.MediaItem m:items)if(checked.contains(m.id))out.add(m);return out;
    }
    private static List<Long> mediaIds(List<Models.MediaItem> items){
        List<Long> out=new ArrayList<>();for(Models.MediaItem m:items)out.add(m.id);return out;
    }
    private void preview(List<Models.MediaItem> items,long id){
        startActivity(new Intent(this,ViewerActivity.class).putExtra("selectedId",id).putExtra("readOnlyReview",true)
                .putExtra("selection",SelectionStore.save(this,mediaIds(items))));
    }
    private void menu(View anchor){
        PopupMenu m=new PopupMenu(this,anchor);
        m.getMenu().add("模型任务").setOnMenuItemClickListener(i->{startActivity(new Intent(this,ModelTasksActivity.class));return true;});
        m.getMenu().add("切换识别模型").setOnMenuItemClickListener(i->{chooseEngine();return true;});
        if(BuildConfig.MODEL_ACCEL)m.getMenu().add("GPU／NPU 加速设置").setOnMenuItemClickListener(i->{TagInference.settings(this);return true;});
        m.getMenu().add("撤销上一批标注").setOnMenuItemClickListener(i->{undoBatch();return true;});
        m.getMenu().add("管理本批已排除项").setOnMenuItemClickListener(i->{exclusions();return true;});
        m.getMenu().add("全局忽略管理").setOnMenuItemClickListener(i->{manageIgnores();return true;});
        m.getMenu().add("重新显示本次忽略").setEnabled(!ignored.isEmpty()).setOnMenuItemClickListener(i->{ignored.clear();render();return true;});
        m.show();
    }
    private void ignoreGlobally(AssistStore.Ignore rule,boolean returnToManager){
        TagUi.confirm(this,"全局忽略「"+rule.label()+"」？","以后的推荐会隐藏这项。识别缓存和正式标签会保留，可在「全局忽略管理」恢复。",()->
                work(()->{store.ignore(rule,true);return true;},done->{
                    for(List<AssistRank.Row> group:List.of(result.known,result.novel,result.characters,result.artists,result.ratings))group.removeIf(row->{
                        if(!rule.matches(row))return false;staged.remove(row.key());return true;
                    });
                    render();refresh();Ui.toast(this,"已全局忽略「"+rule.label()+"」");if(returnToManager)manageIgnores();
                }));
    }
    private void manageIgnores(){
        work(store::ignores,saved->new AlertDialog.Builder(this).setTitle("全局忽略管理")
                .setItems(new String[]{"已忽略（"+saved.size()+"）","添加已有标签","添加模型特征"},(d,w)->{
                    if(w==0){
                        if(saved.isEmpty()){Ui.toast(this,"没有全局忽略项");return;}
                        searchable(this,"已全局忽略 · 点选恢复",saved,AssistStore.Ignore::title,rule->
                                TagUi.confirm(this,"恢复推荐「"+rule.label()+"」？","符合条件的图片会再次出现在推荐里。",()->
                                        work(()->{store.ignore(rule,false);return true;},done->{refresh();manageIgnores();})));
                    }else if(w==1)work(()->new ArrayList<>(TagDraft.load(store.library,List.of()).tags.values()),tags->{
                        Set<Long> hidden=new HashSet<>();for(AssistStore.Ignore rule:saved)hidden.add(rule.tag());
                        tags.removeIf(tag->hidden.contains(tag.id)||AssistRank.reservedRating(tag.name));
                        if(tags.isEmpty()){Ui.toast(this,"没有可添加的标签");return;}
                        searchable(this,"忽略已有标签",tags,t->t.name,t->ignoreGlobally(new AssistStore.Ignore(t.id,null,t.name),true));
                    });else work(()->{
                        Set<String> hidden=new HashSet<>();for(AssistStore.Ignore rule:saved)if(rule.feature()!=null)hidden.add(rule.feature());
                        List<AssistRank.Feature> available=new ArrayList<>();
                        for(AssistRank.Feature f:AssistRank.load(this,engine))if(AssistRank.linkable(f)&&!hidden.contains(f.key()))available.add(f);
                        for(AssistRank.Feature f:List.of(AssistRank.R16,AssistRank.R18))if(!hidden.contains(f.key()))available.add(f);
                        return available;
                    },available->searchable(this,"忽略模型特征 · "+engine.title,available,f->{
                            String title=new AssistStore.Ignore(0,f.key(),f.label).title();
                            return f.label.equals(f.key)?title:title+" · "+f.key;
                        },f->ignoreGlobally(new AssistStore.Ignore(0,f.key(),f.label),true)));
                }).setNegativeButton("关闭",null).show());
    }
    private String pendingImport;
    private void chooseEngine(){
        if(AssistScanService.running||busy||!staged.isEmpty()){Ui.toast(this,"请先暂停识别或处理已加入本批的标签");return;}
        new AlertDialog.Builder(this).setTitle("识别模型")
                .setSingleChoiceItems(Arrays.stream(AssistEngine.values()).map(model->model.title).toArray(String[]::new),engine.ordinal(),(d,i)->{
                    d.dismiss();AssistEngine next=AssistEngine.values()[i];if(next==engine)return;
                    try{
                        loadEngine(next);next.select(this);getIntent().removeExtra("taskModel");getIntent().removeExtra("autoStarted");
                        result=new AssistRank.Result();ignored.clear();sessionTaskToken=null;render();showProgress(null);refresh();
                    }catch(Exception e){Ui.toast(this,SidecarManager.message(e));}
                }).setNegativeButton("取消",null).show();
    }
    private void exclusions(){
        work(()->{
            List<AssistRank.Feature> features=AssistRank.load(this,engine);
            Map<String,List<Models.MediaItem>> grouped=new LinkedHashMap<>();
            for(Models.MediaItem m:images){
                for(long id:store.tagsFor(m.id,true))grouped.computeIfAbsent("t"+id,k->new ArrayList<>()).add(m);
                for(String f:store.featureRejections(m.id))grouped.computeIfAbsent("f"+f,k->new ArrayList<>()).add(m);
            }
            Map<String,String> labels=new HashMap<>();
            for(String key:grouped.keySet()){
                if(key.startsWith("t")){Models.Tag t=store.library.getTag(Long.parseLong(key.substring(1)));labels.put(key,t==null?key:t.name);}
                else{String f=key.substring(1);AssistRank.Feature level=AssistRank.ratingFeature(f);
                    labels.put(key,level!=null?"分级 · "+level.label:features.stream().filter(x->x.key().equals(f)).findFirst().map(x->x.label).orElse(f));}
            }
            return new AbstractMap.SimpleImmutableEntry<>(grouped,labels);
        },found->{
            if(found.getKey().isEmpty()){Ui.toast(this,"本批没有已排除的推荐");return;}
            searchable(this,"管理已排除项",new ArrayList<>(found.getKey().keySet()),found.getValue()::get,key->{
                long tag=key.startsWith("t")?Long.parseLong(key.substring(1)):0;
                grid(found.getValue().get(key),found.getKey().get(key),new LinkedHashSet<>(),"撤销所选排除",null,chosen->{
                    work(()->{store.reject(key.substring(1),tag,chosen,true);return true;},done->refresh());
                },null);
            });
        });
    }
    private void apply(){
        if(staged.isEmpty()||busy)return;
        List<AssistStore.Confirmation> pending=new ArrayList<>(staged.values());
        work(()->store.summarize(pending),summary->{
        if(summary.isEmpty()){Ui.toast(this,"没有可新增的标注，请刷新推荐");return;}
        TagUi.confirm(this,"应用 "+summary.size()+" 项标签","将已确认标签保存到图库数据库，元数据未写入磁盘\n\n"+batchText(summary),()->work(()->{
            int n=store.apply(pending);if(n>0)changed();return n;
        },n->{staged.clear();if(n>0)reportChange();Ui.toast(this,"已应用 "+n+" 项标注，右上角可撤销");refresh();}));
        });
    }
    private void undoBatch(){
        work(store::lastBatch,summary->{
            if(summary.tags().isEmpty()){Ui.toast(this,"上一批没有可撤销的标注");return;}
            TagUi.confirm(this,"撤销上一批标注","只移除上一次批量应用的标注标签\n\n"+batchText(summary.tags()),()->
                    work(()->{int n=store.undo(summary.id());if(n>0)changed();return n;},n->{
                        if(n>0)reportChange();Ui.toast(this,"已撤销 "+n+" 项标注");refresh();
                    }));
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
        if(busy)return;
        if(staged.isEmpty()){super.onBackPressed();return;}
        new AlertDialog.Builder(this).setTitle("放弃尚未应用的推荐？").setNegativeButton("继续核对",null).setPositiveButton("放弃",(d,w)->finish()).show();
    }
    private interface Callable<T>{T call()throws Exception;}
}
