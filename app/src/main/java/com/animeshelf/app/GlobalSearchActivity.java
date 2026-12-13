package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.*;
import android.text.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.grid.MediaRecyclerView;
import com.animeshelf.app.hidden.HiddenPrefs;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public final class GlobalSearchActivity extends BaseGalleryActivity {
    private final ThreadPoolExecutor hints=new ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(2),new ThreadPoolExecutor.DiscardOldestPolicy());
    private final Handler handler=new Handler(Looper.getMainLooper());
    private SearchSpec spec=new SearchSpec();
    private SearchHistory history;
    boolean originsEnabled;
    private SearchHistory.Entry editing;
    private AppDatabase db;
    private EditText input;
    private LinearLayout tabs,chips,suggestions,list;
    private ScrollView scroll;
    private TextView status;
    private Button filters,clear,open;
    private MediaRecyclerView grid;
    private MediaAdapter adapter;
    private PagedGrid pager;
    private CancellationSignal signal,opening,picker;
    private int tab,generation;
    private boolean binding,focus,dispatched,ready,stopped,scrolled,suggested;
    private PagedGrid.Position anchor;
    private long lastViewed;
    private String initialRevision,viewerToken;
    private final Runnable dispatch=this::dispatch;

    private Button button(LinearLayout parent,String title,Runnable action){
        Button b=Ui.button(this,title);b.setOnClickListener(v->action.run());
        b.setMinWidth(Ui.dp(this,48));b.setMinimumWidth(Ui.dp(this,48));b.setMinimumHeight(Ui.dp(this,48));
        parent.addView(b);return b;
    }
    private LinearLayout strip(LinearLayout page){
        HorizontalScrollView hsv=new HorizontalScrollView(this);
        LinearLayout row=new LinearLayout(this);
        hsv.addView(row);page.addView(hsv);return row;
    }
    private void note(LinearLayout parent,String title){
        TextView v=new TextView(this);v.setText(title);v.setTextSize(16);
        int pad=Ui.dp(this,10);v.setPadding(pad,pad,pad,pad);parent.addView(v);
    }
    @Override protected void onCreate(Bundle state){
        Ui.prepare(this);super.onCreate(state);
        db=AppDatabase.get(this);
        if(state!=null){
            spec=SearchSpec.parse(state.getString("spec"));tab=state.getInt("tab");
            if(state.containsKey("ids"))anchor=new PagedGrid.Position(state.getLongArray("ids"),state.getInt("at"),-1,state.getInt("y"));
        }else{
            LibraryQuery pref=new LibraryQuery();
            DisplayOptions.readOrder(getSharedPreferences("display",0),pref);
            spec.sort="custom".equals(pref.sort)?"modified":pref.sort;
            spec.grouping=pref.grouping;spec.ascending=Boolean.TRUE.equals(pref.ascending);
        }
        LinearLayout page=TagUi.column(this);page.setFitsSystemWindows(true);
        LinearLayout bar=new LinearLayout(this);bar.setGravity(Gravity.CENTER_VERTICAL);
        button(bar,"‹",this::onBackPressed).setContentDescription(getString(R.string.live_search_back));
        input=new EditText(this);input.setSingleLine(true);input.setHint(getString(R.string.live_search_hint));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(300)});
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        bar.addView(input,new LinearLayout.LayoutParams(0,Ui.dp(this,52),1));
        clear=button(bar,"×",()->input.setText(""));clear.setContentDescription(getString(R.string.live_search_clear));
        filters=button(bar,getString(R.string.live_search_filter),()->new SearchFilters(this,spec));
        filters.setOnLongClickListener(v->{
            if(!spec.filters.isEmpty()||!spec.fields.equals(new SearchSpec().fields)){
                spec.filters.clear();spec.fields.addAll(new SearchSpec().fields);changed();
            }
            return true;
        });
        page.addView(bar);
        tabs=strip(page);chips=strip(page);suggestions=strip(page);
        LinearLayout actions=new LinearLayout(this);
        status=new TextView(this);status.setPadding(Ui.dp(this,12),0,0,0);
        actions.addView(status,new LinearLayout.LayoutParams(0,-2,1));
        open=button(actions,getString(R.string.live_search_manage),()->manage(0,false));
        button(actions,"⋯",this::menu).setContentDescription(getString(R.string.live_search_more));
        page.addView(actions);
        scroll=new ScrollView(this);list=TagUi.column(this);scroll.addView(list);
        page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        grid=new MediaRecyclerView(this);adapter=new MediaAdapter(this);grid.setMediaAdapter(adapter);
        grid.setMediaColumns(MediaRecyclerView.adaptiveColumns(this,getSharedPreferences("display",0).getInt("columns",3)));
        grid.recyclerAdapter().setShowInlineStackOutline(DisplayOptions.showInlineStackOutline(this));
        page.addView(grid,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(page);SettingsUi.chrome(this,page);
        pager=new PagedGrid(this,grid,adapter,count->{
            if(!pager.ready()||stopped)return;
            ready=true;
            status.setText(count==0?getString(R.string.live_search_empty):getString(R.string.live_search_count,pager.rawSearchCount(),count));
            open.setEnabled(count>0&&opening==null);
            grid.setVisibility(View.VISIBLE);
            if(lastViewed>0){pager.returnToImage(lastViewed);lastViewed=0;}
        });
        pager.onLoadError(error->{ready=false;open.setEnabled(false);status.setText(SidecarManager.message(error));});
        grid.setOnMediaClickListener(this::view);
        grid.setOnMediaLongClickListener(pos->manage(adapter.getItem(pos).id,false));
        grid.addOnScrollListener(new RecyclerView.OnScrollListener(){
            @Override public void onScrollStateChanged(RecyclerView view,int state){
                if(state==RecyclerView.SCROLL_STATE_DRAGGING){scrolled=true;MediaBrowseUi.hideSearchKeyboard(input);}
            }
        });
        focus=state==null;
        input.setText(spec.term);input.setSelection(input.length());
        input.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable text){
                if(!binding){spec.term=text.toString();anchor=null;changed();}
            }
        });
        input.setOnEditorActionListener((v,id,event)->{
            if(composing())return true;
            MediaBrowseUi.hideSearchKeyboard(input);
            handler.removeCallbacks(dispatch);dispatch();record();return true;
        });
        changed();
        loadHistory();
    }
    private void loadHistory(){hints.execute(readHistory);}
    private final Runnable readHistory=()->{
            SearchHistory loaded=new SearchHistory(getApplicationContext());
            boolean origins=OriginStore.config(db.getReadableDatabase()).enabled;
            String rev=BrowseIndexCache.revision(db);
            runOnUiThread(()->{
                if(isDestroyed()||isFinishing())return;
                if(initialRevision==null){initialRevision=rev;setResult(RESULT_OK,new Intent().putExtra("revision",rev));}
                history=loaded;originsEnabled=origins;
                if(!spec.active()&&!stopped)home();
            });
    };
    @Override public void onWindowFocusChanged(boolean hasFocus){
        super.onWindowFocusChanged(hasFocus);
        if(hasFocus&&focus){focus=false;MediaBrowseUi.focusSearch(input);}
    }
    private boolean composing(){return BaseInputConnection.getComposingSpanStart(input.getText())>=0;}
    private boolean valid(int n){return generation==n&&!stopped&&!isFinishing()&&!isDestroyed();}
    private void cancel(){
        ++generation;handler.removeCallbacksAndMessages(null);
        if(signal!=null)signal.cancel();
        if(opening!=null)opening.cancel();
        opening=null;
        if(picker!=null)picker.cancel();
        hints.getQueue().removeIf(r->r!=readHistory);grid.stopScroll();pager.cancelSearch();
    }
    void apply(SearchSpec next){
        spec=next;tab=0;anchor=null;
        binding=true;
        if(!input.getText().toString().equals(next.term)){input.setText(next.term);input.setSelection(input.length());}
        binding=false;changed();dispatch();
    }
    private void changed(){
        cancel();signal=new CancellationSignal();viewerToken=null;
        ready=false;dispatched=false;scrolled=false;suggested=false;
        if(spec.filters.keySet().stream().noneMatch(k->k.startsWith("tag:")))spec.filters.remove("any");
        if(spec.filters.keySet().stream().noneMatch(k->k.startsWith("folder:")))spec.filters.remove("children");
        boolean active=spec.active();
        if(!active){tab=0;editing=null;}
        clear.setVisibility(spec.term.isEmpty()?View.GONE:View.VISIBLE);
        open.setEnabled(false);
        ((View)status.getParent()).setVisibility(active?View.VISIBLE:View.GONE);
        open.setVisibility(tab<=1?View.VISIBLE:View.GONE);
        grid.setVisibility(View.GONE);
        scroll.setVisibility(!active||tab>1?View.VISIBLE:View.GONE);
        suggestions.removeAllViews();list.removeAllViews();
        controls();
        if(!active){home();return;}
        status.setText(getString(R.string.live_search_loading));
        if(!stopped){
            if(!composing())suggest();
            handler.postDelayed(dispatch,180);
        }
    }
    private void controls(){
        int count=spec.filters.size()+(spec.fields.equals(new SearchSpec().fields)?0:1);
        filters.setText(getString(R.string.live_search_filter)+(count==0?"":" "+count));
        tabs.removeAllViews();chips.removeAllViews();
        if(!spec.active())return;
        String[] names=getString(R.string.live_search_tabs).split("[|]");
        for(int i=0;i<names.length;i++){
            int target=i;
            Button b=button(tabs,names[i],()->{
                if(tab==target)return;
                if(tab<=1&&ready)anchor=pager.position();
                tab=target;changed();dispatch();
            });
            b.setAlpha(tab==i?1f:.65f);b.setSelected(tab==i);
        }
        for(var e:spec.filters.entrySet()){
            String key=e.getKey(),label=SearchFilters.label(key,e.getValue());
            button(chips,label,()->{
                if(key.startsWith("tag:")||key.startsWith("exclude:")){
                    String other=(key.startsWith("tag:")?"exclude:":"tag:")+key.split(":")[1];
                    spec.filters.put(other,spec.filters.remove(key));changed();
                }else new SearchFilters(this,spec);
            });
            button(chips,"×",()->{spec.filters.remove(key);changed();}).setContentDescription(getString(R.string.live_search_remove)+label);
        }
        if(!spec.fields.equals(new SearchSpec().fields))
            button(chips,"指定字段 ×",()->{spec.fields.addAll(new SearchSpec().fields);changed();});
    }
    private void dispatch(){
        if(!spec.active()||dispatched||stopped)return;
        if(composing()){handler.removeCallbacks(dispatch);handler.postDelayed(dispatch,90);return;}
        dispatched=true;
        suggest();
        if(tab<=1){pager.load(spec.query(),anchor);anchor=null;}
    }
    private void suggest(){
        if(suggested||tab==1||tab==0&&spec.term.trim().isEmpty())return;
        suggested=true;
        int n=generation,category=tab;
        CancellationSignal token=signal;
        SearchSpec request=SearchSpec.parse(spec.json());
        hints.execute(()->{
            try{
                String revision=BrowseIndexCache.revision(db);
                var hits=new SearchCandidates(db,request,token,category==0?4:80).get(category,request.fields);
                if(!revision.equals(BrowseIndexCache.revision(db)))return;
                runOnUiThread(()->{
                    if(!valid(n)||scrolled)return;
                    if(category>1)status.setText(hits.isEmpty()?getString(R.string.live_search_no_hits):"候选 "+hits.size());
                    for(var hit:hits)showHit(hit);
                    if(category==5)for(var field:List.of(GlobalSearch.Category.METADATA,GlobalSearch.Category.STATUS,GlobalSearch.Category.MODELS))
                        if(request.fields.contains(field))button(list,"按"+field.label+"查看图片",()->{
                            spec.fields.clear();spec.fields.add(field);apply(spec);
                        });
                });
            }catch(Exception ex){runOnUiThread(()->{if(valid(n)&&category>1)status.setText(SidecarManager.message(ex));});}
        });
    }
    private void showHit(SearchCandidates.Hit hit){
        LinearLayout row=tab==0?suggestions:new LinearLayout(this);
        if(tab!=0)list.addView(row);
        Button b=button(row,hit.label(),()->{
            if(hit.gallery()==null){add(hit);return;}
            record();startActivity(new Intent(this,GalleryActivity.class).putExtra("title",hit.label()).putExtra("query",hit.gallery().json()));
        });
        if(tab!=0)b.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        button(row,"＋",()->add(hit)).setContentDescription(getString(R.string.live_search_add)+hit.label());
    }
    private void add(SearchCandidates.Hit hit){
        spec.filters.put(hit.key(),hit.label());spec.term="";apply(spec);MediaBrowseUi.focusSearch(input);
    }
    void choose(SearchSpec draft,String name,Runnable refresh){
        LinearLayout panel=TagUi.column(this),rows=TagUi.column(this);
        EditText text=new EditText(this);text.setSingleLine();text.setHint("查找"+name);panel.addView(text);
        ScrollView container=new ScrollView(this);container.addView(rows);
        panel.addView(container,new LinearLayout.LayoutParams(-1,Ui.dp(this,260)));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("添加"+name).setView(panel).setNegativeButton(getString(R.string.live_search_cancel),null).create();
        int kind=switch(name){case "相册"->3;case "文件夹"->4;case "来源"->5;default->2;};
        Runnable lookup=()->{
            if(picker!=null)picker.cancel();
            CancellationSignal token=picker=new CancellationSignal();
            rows.removeAllViews();
            SearchSpec query=SearchSpec.parse(draft.json());query.term=text.getText().toString();
            // A second choice broadens its own dimension but preserves the other restrictions.
            if(kind==3)query.filters.keySet().removeIf(k->k.startsWith("album:"));
            if(kind==4)query.filters.keySet().removeIf(k->k.startsWith("folder:")||k.equals("children"));
            if(kind==5)query.filters.keySet().removeIf(k->k.startsWith("origin:"));
            if(kind==2&&query.filters.containsKey("any"))query.filters.keySet().removeIf(k->k.startsWith("tag:")||k.equals("any"));
            if(kind==5){query.fields.clear();query.fields.add(GlobalSearch.Category.STATUS);}
            else query.fields.addAll(new SearchSpec().fields);
            hints.execute(()->{
                try{
                    var found=new SearchCandidates(db,query,token,80).get(kind,query.fields);
                    runOnUiThread(()->{
                        if(!dialog.isShowing()||token.isCanceled())return;
                        if(found.isEmpty())note(rows,"没有可用项，请调整范围");
                        for(var hit:found)button(rows,hit.label(),()->{
                            String key=name.equals("排除标签")?hit.key().replace("tag:","exclude:"):hit.key();
                            draft.filters.put(key,hit.label());refresh.run();dialog.dismiss();
                        });
                    });
                }catch(Exception ex){runOnUiThread(()->{if(!token.isCanceled())note(rows,SidecarManager.message(ex));});}
            });
        };
        text.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){}
            public void afterTextChanged(Editable t){
                if(picker!=null)picker.cancel();
                rows.removeAllViews();handler.removeCallbacks(lookup);handler.postDelayed(lookup,180);
            }
        });
        dialog.setOnDismissListener(d->{handler.removeCallbacks(lookup);if(picker!=null)picker.cancel();});
        dialog.show();lookup.run();
    }
    private void record(){if(history!=null)history.record(spec);}
    private void home(){
        list.removeAllViews();
        scroll.scrollTo(0,0);
        if(history==null)return;
        boolean normal=!HiddenPrefs.showHiddenInApp();
        if(normal){
            if(!history.recent.isEmpty()){
                note(list,getString(R.string.live_search_recent));
                for(var entry:history.recent.subList(0,Math.min(6,history.recent.size()))){
                    LinearLayout row=new LinearLayout(this);list.addView(row);
                    SearchSpec recent=SearchSpec.parse(entry.query());
                    StringJoiner title=new StringJoiner(" · ");
                    if(!entry.name().isEmpty())title.add(entry.name());
                    recent.filters.forEach((k,v)->title.add(SearchFilters.label(k,v)));
                    button(row,title.toString(),()->apply(recent)).setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
                    button(row,"×",()->{history.recent.remove(entry);history.persist();home();}).setContentDescription("删除记录");
                }
                button(list,getString(R.string.live_search_clear_recent),()->{history.recent.clear();history.persist();home();});
            }
            CheckBox enabled=new CheckBox(this);enabled.setText(getString(R.string.live_search_history));enabled.setChecked(history.enabled);
            enabled.setOnClickListener(v->{history.enabled=enabled.isChecked();history.persist();});list.addView(enabled);
        }
        note(list,getString(R.string.live_search_shortcuts));
        LinearLayout shortcuts=strip(list);
        for(String key:history.quick)button(shortcuts,key,()->{
            switch(key){
                case "收藏"->spec.filters.put("favorite","1");
                case "无标签"->spec.filters.put("untagged","1");
                case "五星"->spec.filters.put("rating","5");
                case "未评分"->spec.filters.put("rating","0");
                case "已堆叠"->spec.filters.put("stack","stacked");
                case "横图"->spec.filters.put("orientation","landscape");
            }
            apply(spec);
        });
        button(shortcuts,"编辑",()->{
            List<String> next=new ArrayList<>(history.quick);
            boolean[] checked=new boolean[SearchHistory.shortcuts.size()];
            for(int i=0;i<checked.length;i++)checked[i]=next.contains(SearchHistory.shortcuts.get(i));
            new AlertDialog.Builder(this).setTitle("按勾选顺序展示").setMultiChoiceItems(SearchHistory.shortcuts.toArray(new String[0]),checked,
                    (d,i,on)->{String key=SearchHistory.shortcuts.get(i);if(on)next.add(key);else next.remove(key);})
                    .setPositiveButton("应用",(d,i)->{history.quick.clear();history.quick.addAll(next);history.persist();home();})
                    .setNegativeButton(getString(R.string.live_search_cancel),null).show();
        });
        if(!normal||history.saved.isEmpty())return;
        note(list,getString(R.string.live_search_saved));
        for(var entry:history.saved){
            LinearLayout row=new LinearLayout(this);list.addView(row);
            button(row,(entry.pinned()?"★ ":"")+entry.name(),()->apply(SearchSpec.parse(entry.query())))
                    .setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
            button(row,"⋯",()->new AlertDialog.Builder(this).setItems(new String[]{"改名","编辑",entry.pinned()?"取消置顶":"置顶","删除"},(d,i)->{
                if(i==0){name(entry.name(),value->{history.saved.set(history.saved.indexOf(entry),new SearchHistory.Entry(value,entry.query(),entry.pinned()));history.persist();home();});return;}
                if(i==1){editing=entry;apply(SearchSpec.parse(entry.query()));return;}
                if(i==2)history.saved.set(history.saved.indexOf(entry),new SearchHistory.Entry(entry.name(),entry.query(),!entry.pinned()));
                else history.saved.remove(entry);
                history.persist();home();
            }).show()).setContentDescription("管理 "+entry.name());
        }
    }
    private void name(String initial,Consumer<String> save){
        EditText text=new EditText(this);text.setSingleLine();text.setText(initial);text.setHint("名称");
        new AlertDialog.Builder(this).setView(text).setPositiveButton("保存",(d,i)->{
            String name=text.getText().toString().trim();
            if(!name.isEmpty())save.accept(name);else Ui.toast(this,"请填写名称");
        }).setNegativeButton(getString(R.string.live_search_cancel),null).show();
    }
    private void menu(){
        String[] actions={getString(R.string.live_search_display),spec.fold?getString(R.string.live_search_plain):getString(R.string.live_search_fold),getString(R.string.live_search_all),getString(R.string.live_search_why),
                editing==null?getString(R.string.live_search_save):"更新已保存搜索",getString(R.string.live_search_smart)};
        new AlertDialog.Builder(this).setItems(actions,(d,i)->{
            if(i==0){new SearchFilters(this,spec);return;}
            if(i==1){spec.fold=!spec.fold;apply(spec);return;}
            if(i==2){manage(0,true);return;}
            if(i==3){explain();return;}
            if(history==null||HiddenPrefs.showHiddenInApp()){Ui.toast(this,"当前范围暂不能保存");return;}
            name(editing==null?spec.term:editing.name(),value->{
                if(i==4){history.save(editing,value,spec);editing=null;Ui.toast(this,"搜索已保存");}
                else{
                    SearchSpec current=SearchSpec.parse(spec.json());
                    runAction(cancel->{current.saveAlbum(db,value,cancel);return ()->{
                        record();setResult(RESULT_CANCELED);Ui.toast(this,"智能相册已创建");
                    };});
                }
            });
        }).show();
    }
    private void explain(){
        int at=grid.firstMediaPosition();
        if(!ready||at<0||at>=adapter.getCount()){Ui.toast(this,"请先打开图片结果");return;}
        long id=adapter.getItem(at).id;
        String json=spec.json();
        runAction(cancel->{
            SearchSpec one=SearchSpec.parse(json);
            StringJoiner labels=new StringJoiner("、");
            if(!one.term.trim().isEmpty())for(var field:EnumSet.copyOf(one.fields)){
                one.fields.clear();one.fields.add(field);
                SmartRule.Sql part=one.compile(db,cancel);
                try(var c=db.getReadableDatabase().rawQuery("SELECT 1 FROM media m WHERE m.id="+id+" AND "+
                        GlobalSearch.live()+" AND ("+part.where+")",part.args.toArray(new String[0]),cancel)){
                    if(c.moveToFirst())labels.add(field.label);
                }
            }
            one.filters.forEach((k,v)->labels.add(SearchFilters.label(k,v)));
            return ()->new AlertDialog.Builder(this).setTitle("匹配依据").setMessage(labels.toString()).setPositiveButton("关闭",null).show();
        });
    }
    private interface Action { Runnable prepare(CancellationSignal cancel); }
    private void runAction(Action action){
        if(opening!=null)return;
        CancellationSignal token=opening=new CancellationSignal();
        int n=generation;
        open.setEnabled(false);status.setText(getString(R.string.live_search_busy));
        pager.worker.execute(()->{
            try{
                token.throwIfCanceled();
                Runnable done=action.prepare(token);
                runOnUiThread(()->{
                    if(!valid(n)||token!=opening)return;
                    finishAction();done.run();
                });
            }catch(Exception e){runOnUiThread(()->{
                if(valid(n)&&token==opening){token.cancel();finishAction();Ui.toast(this,SidecarManager.message(e));}
            });}
        });
    }
    private void finishAction(){
        opening=null;open.setEnabled(ready&&pager.total>0);
        status.setText(ready?getString(R.string.live_search_count,pager.rawSearchCount(),pager.total):"搜索");
    }
    private void checkRevision(String revision,CancellationSignal cancel){
        cancel.throwIfCanceled();
        if(!Objects.equals(revision,BrowseIndexCache.revision(db)))throw new IllegalStateException("图库已变化，请重新核对");
    }
    private void view(int pos){
        if(!ready||opening!=null)return;
        var item=adapter.getItem(pos);
        long id=pager.representativeId(item.id);
        Intent it=new Intent(this,ViewerActivity.class).putExtra("fromSearch",true).putExtra("searchRevision",pager.searchRevision()).putExtra("query",pager.query.json())
                .putExtra("selectedId",id).putExtra("index",pager.absolutePosition(pos));
        if(id!=item.id)it.putExtra("stackVersion",item.id);
        long[] order=pager.expandedStackOrder(item);
        if(order!=null)it.putExtra("stackOrder",order);
        String revision=pager.searchRevision(),cached=viewerToken;
        List<Long> ids=pager.searchOrder();
        runAction(cancel->{
            checkRevision(revision,cancel);
            String key=cached==null?SelectionStore.save(this,ids):cached;
            if(cached==null)cancel.setOnCancelListener(()->TaskUi.worker.execute(()->SelectionStore.discardPreview(getApplicationContext(),key)));
            checkRevision(revision,cancel);
            return ()->{cancel.setOnCancelListener(null);viewerToken=key;record();startActivityForResult(it.putExtra("selection",key),53);};
        });
    }
    private void manage(long pick,boolean all){
        if(stopped||grid.getVisibility()!=View.VISIBLE||!ready||pager.total==0||opening!=null){Ui.toast(this,"请等待图片结果准备完成");return;}
        long at=pick>0?pick:pager.searchOrder().get(Math.max(0,Math.min(pager.total-1,pager.firstVisibleIndex())));
        SearchSpec request=SearchSpec.parse(spec.json());
        if(pick>0&&!pager.hasSearchId(pick))request.fold=false;
        String revision=pager.searchRevision();
        int count=pager.rawSearchCount();
        runAction(cancel->{
            checkRevision(revision,cancel);
            List<Long> raw=request.raw(db,cancel);
            if(raw.size()!=count||pick>0&&!raw.contains(pick))throw new IllegalStateException("匹配范围已变化，请重新核对");
            checkRevision(revision,cancel);
            LibraryQuery q=GlobalSearch.snapshotIds(db,raw,cancel);
            q.foldStacks=request.fold;q.sort=request.sort;q.grouping=request.grouping;q.ascending=request.ascending;
            try{checkRevision(revision,cancel);}
            catch(RuntimeException e){GlobalSearch.discardSnapshot(db,q.rule);throw e;}
            cancel.setOnCancelListener(()->TaskUi.worker.execute(()->GlobalSearch.discardSnapshot(db,q.rule)));
            return ()->{
                cancel.setOnCancelListener(null);record();
                startActivity(new Intent(this,GalleryActivity.class).putExtra("query",q.json()).putExtra("title","搜索结果 · "+count+" 张")
                        .putExtra("searchManage",true).putExtra("searchRevision",revision).putExtra("searchCount",count)
                        .putExtra("searchPick",pick).putExtra("searchAll",all).putExtra("searchAnchor",at));
            };
        });
    }
    @Override public void onBackPressed(){
        if(opening!=null){opening.cancel();finishAction();return;}
        if(tab!=0){tab=0;changed();return;}
        super.onBackPressed();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==53&&data!=null)lastViewed=data.getLongExtra("lastViewed",0);
    }
    @Override protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);out.putString("spec",spec.json());out.putInt("tab",tab);
        PagedGrid.Position pos=ready?pager.position():anchor;
        if(pos!=null){out.putLongArray("ids",pos.ids());out.putInt("at",pos.index());out.putInt("y",pos.offset());}
    }
    @Override protected void onStop(){
        stopped=true;if(ready)anchor=pager.position();cancel();grid.setVisibility(View.GONE);
        suggestions.removeAllViews();list.removeAllViews();super.onStop();
    }
    @Override protected void onStart(){
        super.onStart();
        if(!stopped)return;
        stopped=false;
        if(!ready){changed();if(history==null)loadHistory();return;}
        if(history==null)loadHistory();
        int n=generation;
        open.setEnabled(false);
        String revision=pager.searchRevision();
        hints.execute(()->{
            boolean same=Objects.equals(revision,BrowseIndexCache.revision(db));
            runOnUiThread(()->{
                if(!valid(n))return;
                if(!same){changed();return;}
                pager.resumeSearch();signal=new CancellationSignal();suggested=false;
                grid.setVisibility(View.VISIBLE);anchor=null;finishAction();suggest();
                if(lastViewed>0){pager.returnToImage(lastViewed);lastViewed=0;}
            });
        });
    }
    @Override protected void onFilesChanged(){
        if(stopped||isFinishing())return;
        if(ready)anchor=pager.position();
        setResult(RESULT_CANCELED);
        changed();
    }
    @Override protected void onDestroy(){
        cancel();hints.shutdownNow();pager.close();super.onDestroy();
    }
}
