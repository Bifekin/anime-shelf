package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.*;

import static android.view.ViewGroup.LayoutParams.*;
import static com.animeshelf.app.PersonalCatalog.*;

/** Personal recommendations operate on tag IDs. Nothing here edits a picture's tags. */
public final class PersonalActivity extends BaseGalleryActivity {
    private static final String[] TABS={"已开启","可启用","全部"};
    private static final String[] SORT={"name","cached","excluded"};
    private static final String SORT_KEY="assistPersonal";
    private record Edit(List<Long> ids,Boolean enabled,Integer level,boolean multi,String skip){}
    private static final class Visit {
        final Set<Long> selected=new LinkedHashSet<>();
        final ArrayDeque<Edit> queued=new ArrayDeque<>();
        final Map<Long,Boolean> switches=new HashMap<>();
        int tab=-1,position,top,detailY;
        long tag,undo;
        boolean changed,created,writing,selecting;
        String text="";
        PersonalActivity host;
    }

    private Visit visit;
    private LinearLayout home,footer,undoBar;
    private ImageButton sort;
    private TextView title,summary,empty,selectedCount,undoText;
    private EditText search;
    private SearchWrap tabs;
    private final Rows rows=new Rows();
    SafeFastScrollListView list;
    private AbsListViewSelectionDrag<Long> drag;
    private FrameLayout content;
    private long direct,epoch;
    SearchStyle ui;
    PersonalCatalog data;
    private Map<Long,Counts> stats=Map.of();
    private boolean active,fetching;
    private volatile int generation,searchTicket;
    private PersonalDetail detail;
    private List<Label> shown=List.of();

    static void open(Activity host,long tag,String selection){
        var i=new Intent(host,PersonalActivity.class).putExtra("tag",tag)
                .putExtra("libraryEpoch",AppDatabase.get(host).fileEpoch());
        if(host instanceof AssistActivity){
            i.putExtra("selection",selection);
            host.startActivityForResult(i,AssistActivity.MAPPING);
        }else if(host instanceof AutoTagActivity)host.startActivityForResult(i,AutoTagActivity.PERSONAL);
        else host.startActivity(i);
    }

    @Override protected void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);
        direct=getIntent().getLongExtra("tag",0);
        epoch=getIntent().getLongExtra("libraryEpoch",-1);
        if(getLastNonConfigurationInstance() instanceof Visit prior)visit=prior;
        else{visit=new Visit();visit.tag=direct;}
        visit.host=this;
        reportChanges();
        ui=new SearchStyle(this);
        var root=TagUi.column(this);
        root.setFitsSystemWindows(true);
        setContentView(root);Ui.blueChrome(this,root);
        var bar=Ui.toolbar(this,"个性化推荐",null,null);
        bar.getChildAt(0).setOnClickListener(v->onBackPressed());
        title=(TextView)bar.getChildAt(1);
        root.addView(bar);
        sort=ToolbarIcons.button(this,"sort","排序",this::sort);
        sort.setImageDrawable(new ToolbarIcons.Icon("sort",Color.WHITE));
        bar.addView(sort);
        content=new FrameLayout(this);
        root.addView(content,new LinearLayout.LayoutParams(MATCH_PARENT,0,1));
        home=TagUi.column(this);
        content.addView(home);
        searchBox();
        tabs=new SearchWrap(this);
        tabs.setPadding(ui.side,ui.dp(9),ui.side,0);
        for(int i=0;i<TABS.length;i++){
            int tab=i;
            tabs.addView(button(TABS[i],()->{
                if(visit.tab==tab||data==null)return;
                hideKeyboard();visit.tab=tab;visit.position=visit.top=0;filter(false);
            }));
        }
        home.addView(tabs);
        summary=ui.text("正在读取图库标签…",13,ui.muted,false);
        Ui.themeText(summary,Color.TRANSPARENT);
        summary.setPadding(ui.side,ui.dp(8),ui.side,ui.dp(8));
        var referenceStatus=ui.row();
        referenceStatus.setPaddingRelative(0,0,ui.dp(8),0);
        referenceStatus.addView(summary,Ui.lp(0,-2,1));
        referenceStatus.addView(ContextHelp.guide(this,"个性化推荐",
                "先给至少两张有代表性的图片正式标注同一个普通标签，并完成 Haruka 识别。开启后，可从本批选区中找出与样图相似的图片。\n\n「匹配」表示与参考图的相似程度，百分比表示模型置信度。调整推荐倾向只影响候选，不会改写已有标注。",AppGuideActivity.Topic.ASSIST));
        home.addView(referenceStatus);
        ui.line(home,0);
        var line=new BrowseProgress(this);
        home.addView(line,MATCH_PARENT,BrowseProgress.height(this));
        var frame=new FrameLayout(this);
        home.addView(frame,new LinearLayout.LayoutParams(MATCH_PARENT,0,1));
        list=new SafeFastScrollListView(this);
        list.setFastScrollEnabled(true);
        list.setDivider(new android.graphics.drawable.ColorDrawable(ui.rule));
        list.setDividerHeight(Math.max(1,ui.dp(1)/2));
        list.setAdapter(rows);
        list.setOnScrollListener(new AbsListView.OnScrollListener(){
            public void onScrollStateChanged(AbsListView view,int state){}
            public void onScroll(AbsListView view,int first,int visible,int total){
                if(visible==0||!view.canScrollVertically(-1)&&!view.canScrollVertically(1)){line.setFraction(-1);return;}
                View edge=view.getChildAt(visible-1);
                float clipped=edge==null?0:Math.max(0,edge.getBottom()-view.getHeight())/(float)Math.max(1,edge.getHeight());
                line.setFraction((first+visible-clipped)/Math.max(1,total));
            }
        });
        list.setOnItemClickListener((p,v,i,id)->tap(id));
        list.setOnItemLongClickListener((p,v,i,id)->{if(data!=null)drag.begin(i);return true;});
        drag=new AbsListViewSelectionDrag<>(list,new AbsListViewSelectionDrag.Host<Long>(){
            public int itemCount(){return rows.getCount();}
            public Long itemKeyAt(int position){return rows.getItemId(position);}
            public boolean isSelectionMode(){return visit.selecting;}
            public Set<Long> selectedKeys(){return visit.selected;}
            public void enterSelectionMode(){visit.selecting=true;}
            public void onSelectionUpdated(){selection();}
            public void exitSelectionMode(){endSelection();}
        });
        frame.addView(list);
        empty=ui.text("",14,ui.muted,false);
        Ui.themeText(empty,Color.TRANSPARENT);
        empty.setGravity(Gravity.CENTER);empty.setPadding(ui.side,0,ui.side,0);
        frame.addView(empty);
        actions();
        root.setFocusableInTouchMode(true);root.requestFocus();
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                |WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    private void searchBox(){
        var box=ui.row();
        box.setBackground(ui.shape(ui.tone,5,ui.rule));
        var glass=new ImageView(this);
        glass.setImageDrawable(new ToolbarIcons.Icon("search",ui.muted));
        var g=new LinearLayout.LayoutParams(ui.dp(19),ui.dp(19));g.setMarginStart(ui.dp(10));
        box.addView(glass,g);
        search=TagUi.field(this,"搜索图库标签、别名或译名");
        search.setSingleLine();search.setTextSize(14);search.setTextColor(ui.ink);search.setHintTextColor(ui.muted);
        search.setBackground(null);search.setPadding(ui.dp(8),0,0,0);
        search.setText(visit.text);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setOnEditorActionListener((v,i,k)->{hideKeyboard();return true;});
        search.setOnFocusChangeListener((v,f)->box.setBackground(ui.shape(ui.tone,5,f?ui.accent:ui.rule)));
        box.addView(search,new LinearLayout.LayoutParams(0,WRAP_CONTENT,1));
        var clear=ToolbarIcons.button(this,"close","清空搜索",()->search.setText(""));
        clear.setVisibility(visit.text.isEmpty()?View.GONE:View.VISIBLE);
        clear.setPadding(ui.dp(9),ui.dp(9),ui.dp(9),ui.dp(9));
        box.addView(clear,new LinearLayout.LayoutParams(ui.dp(38),ui.dp(38)));
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int i,int n,int e){}
            public void afterTextChanged(Editable s){}
            public void onTextChanged(CharSequence s,int i,int n,int e){
                if(visit.text.isEmpty())remember();
                clear.setVisibility(s.length()==0?View.GONE:View.VISIBLE);
                visit.text=s.toString();filter(false);
            }
        });
        var lp=new LinearLayout.LayoutParams(MATCH_PARENT,WRAP_CONTENT);
        lp.setMargins(ui.side,ui.dp(8),ui.side,0);box.setMinimumHeight(ui.dp(39));home.addView(box,lp);
    }

    TextView button(String text,Runnable action){
        var b=ui.text(text,13,ui.ink,false);
        choice(b,false);b.setOnClickListener(v->action.run());
        return b;
    }

    void choice(TextView button,boolean selected){
        ActionStyle.similarFilter(button,selected);
        // A recycled button can already be selected when its new ripple is attached.
        // Push the actual enabled state into the content drawable before its first frame.
        if(button.getBackground() instanceof android.graphics.drawable.RippleDrawable ripple){
            ripple.getDrawable(0).setState(button.getDrawableState());
        }
        Ui.themeText(button,Color.TRANSPARENT);
    }

    private void actions(){
        undoBar=ui.row();
        undoBar.setPadding(ui.side,ui.dp(7),ui.side,ui.dp(7));
        Ui.themePanel(undoBar,ui.tone);
        undoText=ui.text("",13,ui.ink,false);
        Ui.themeText(undoText,ui.tone);
        undoBar.addView(undoText,new LinearLayout.LayoutParams(0,WRAP_CONTENT,1));
        undoBar.addView(button("撤销",()->{if(visit.undo>0)save(Set.of(visit.undo),true,null);}));
        ui.icon(undoBar,"close","关闭提示",ui.muted,()->{visit.undo=0;undoBar.setVisibility(View.GONE);});
        undoBar.setVisibility(View.GONE);home.addView(undoBar);
        footer=TagUi.column(this);Ui.themePanel(footer,ui.tone);footer.setId(R.id.selectionBar);
        footer.setPadding(ui.side,ui.dp(6),ui.side,ui.dp(7));
        selectedCount=ui.text("",13,ui.ink,false);
        Ui.themeText(selectedCount,ui.tone);
        selectedCount.setPadding(0,0,0,ui.dp(6));footer.addView(selectedCount);
        var controls=new SearchWrap(this,Gravity.END,5);
        controls.addView(button("取消",this::endSelection));
        controls.addView(button("全选",()->{
            for(var label:shown)visit.selected.add(label.id());selection();
        }));
        controls.addView(button("倾向",()->{
            if(data==null||visit.selected.isEmpty())return;
            new GalleryDialogBuilder(this).setTitle("推荐倾向 · 仅调整已设置项")
                    .setItems(LEVELS,(d,i)->save(visit.selected,null,i)).setNegativeButton("取消",null).show();
        }));
        controls.addView(button("关闭",()->save(visit.selected,false,null)));
        var enable=button("开启",()->save(visit.selected,true,null));
        choice(enable,true);controls.addView(enable);
        footer.addView(controls);footer.setVisibility(View.GONE);home.addView(footer);
    }

    private void hideKeyboard(){MediaBrowseUi.hideSearchKeyboard(search);search.clearFocus();}
    private void sort(){
        if(data!=null)ToolbarChoices.sort(this,sort,SORT_KEY,SORT,new String[]{"图库标签名称","已识别图片数","排除数量"},
                true,()->{visit.position=visit.top=0;filter(false);});
    }

    private void remember(){
        if(visit.tag!=0||!visit.text.isEmpty()||list.getChildCount()==0)return;
        visit.position=list.getFirstVisiblePosition();
        visit.top=list.getChildAt(0).getTop();
    }

    private void filter(boolean preserve){
        if(!active||data==null||visit.tag>0)return;
        var source=data;
        int ticket=++searchTicket,tab=visit.tab;
        int top=preserve&&list.getChildCount()>0?list.getChildAt(0).getTop():0;
        int first=preserve?list.getFirstVisiblePosition():0;
        var prefs=getSharedPreferences("display",0);
        String key=prefs.getString(SORT_KEY+"Sort","name"),query=visit.text;
        boolean asc=prefs.getBoolean(SORT_KEY+"Ascending",true);
        var numbers=stats;
        for(int i=0;i<TABS.length;i++)choice((TextView)tabs.getChildAt(i),tab==i);
        TaskUi.presentationWorker.execute(()->{
            if(ticket!=searchTicket)return;
            Search page=source.search(query,tab,key,asc,numbers);
            runOnUiThread(()->{
                if(ticket!=searchTicket||!active||source!=data)return;
                shown=page.labels();
                rows.notifyDataSetChanged();
                String status="已开启 "+page.enabled()+" 项";
                if(numbers.isEmpty()&&!source.labels.isEmpty())status+=fetching?" · 正在统计…":" · 统计暂不可用";
                else{
                    status+=" · 生效 "+page.ready()+" 项";
                    int waiting=page.enabled()-page.ready()-page.paused();
                    if(waiting>0)status+=" · 待补示例 "+waiting+" 项";
                    if(page.paused()>0)status+=" · 暂停 "+page.paused()+" 项";
                }
                summary.setText(query.isEmpty()?status:"找到 "+shown.size()+" 项 · "+status);
                empty.setText(source.labels.isEmpty()?"暂无图库标签":query.isEmpty()?
                        tab==0?"暂无已开启标签，去「可启用」选择":tab==1?"暂无可启用标签，点「全部」查看":"暂无标签":"没有匹配的图库标签");
                empty.setVisibility(shown.isEmpty()?View.VISIBLE:View.GONE);
                selection();
                if(!shown.isEmpty()){
                    int position=preserve?first:query.isEmpty()?visit.position:0;
                    int offset=preserve?top:query.isEmpty()?visit.top:0;
                    list.setSelectionFromTop(Math.max(0,Math.min(position,shown.size()-1)),offset);
                }
            });
        });
    }

    private void tap(long id){
        if(data==null||!data.labels.containsKey(id))return;
        if(visit.selecting){
            drag.tapped(id);
            if(!visit.selected.remove(id))visit.selected.add(id);
            if(visit.selected.isEmpty())endSelection();else selection();
            return;
        }
        remember();hideKeyboard();visit.tag=id;visit.detailY=0;showDetail();
    }
    private void endSelection(){
        visit.selected.clear();visit.selecting=false;drag.resetAnchor();selection();
    }
    private void selection(){
        footer.setVisibility(visit.selecting?View.VISIBLE:View.GONE);
        if(visit.selecting){
            int outside=visit.selected.size();
            for(var label:shown)if(visit.selected.contains(label.id()))outside--;
            selectedCount.setText(outside==0?getString(R.string.personal_selection,visit.selected.size()):
                    getString(R.string.personal_selection_outside,visit.selected.size(),outside));
        }
        title.setText(visit.selecting?"选择图库标签":"个性化推荐");
        if(data!=null&&visit.undo!=0&&data.labels.containsKey(visit.undo)&&!visit.selecting){
            undoText.setText(getString(R.string.personal_disabled,data.labels.get(visit.undo).name()));
            undoBar.setVisibility(View.VISIBLE);
        }else undoBar.setVisibility(View.GONE);
        rows.notifyDataSetChanged();
    }

    private final class Rows extends BaseAdapter {
        public int getCount(){return shown.size();}
        public Label getItem(int position){return shown.get(position);}
        public long getItemId(int position){
            return position>=0&&position<shown.size()?getItem(position).id():AdapterView.INVALID_ROW_ID;
        }
        public boolean hasStableIds(){return true;}
        public View getView(int position,View recycled,ViewGroup parent){
            Card c=recycled instanceof Card old?old:new Card();
            c.bind(getItem(position),position);return c;
        }
    }

    private final class Card extends LinearLayout {
        private final TextView name=ui.text("",15,ui.ink,false),info=ui.text("",12,ui.muted,false);
        private final TextView toggle=button("",()->{});
        Card(){
            super(PersonalActivity.this);
            Ui.themeText(name,Color.TRANSPARENT);
            Ui.themeText(info,Color.TRANSPARENT);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(ui.side,ui.dp(9),ui.side,ui.dp(9));
            var text=TagUi.column(PersonalActivity.this);
            text.setPadding(0,0,ui.dp(8),0);
            name.setMaxLines(2);name.setEllipsize(TextUtils.TruncateAt.END);
            info.setPadding(0,ui.dp(4),0,0);
            text.addView(name);text.addView(info);
            addView(text,new LinearLayout.LayoutParams(0,WRAP_CONTENT,1));
            addView(toggle);
        }
        void bind(Label label,int position){
            long id=label.id();
            boolean selected=visit.selected.contains(id);
            name.setText(label.name());name.setTooltipText(label.name());
            info.setText(data.state(label,stats.get(id)));
            setBackgroundColor(selected?ui.tint:Color.TRANSPARENT);
            if(visit.selecting){
                toggle.setText(selected?"已选":"选择");
                toggle.setEnabled(true);choice(toggle,selected);toggle.setOnClickListener(v->tap(id));
            }else{
                configure(toggle,label);
                toggle.setFocusable(false);
            }
            toggle.setContentDescription(label.name()+"，"+toggle.getText());
            toggle.setOnLongClickListener(v->{drag.begin(position);return true;});
            toggle.setFocusable(false);
        }
    }

    void configure(TextView b,Label label){
        long id=label.id();
        boolean on=data.enabled(id);
        b.setText(on?"已开启":label.restricted()?"专用":label.ignored()?"已忽略":label.links().isEmpty()?"开启":"仅模型");
        b.setEnabled(on||!label.restricted()&&!label.ignored());
        choice(b,on);
        b.setOnClickListener(v->{
            boolean requested=!visit.switches.getOrDefault(id,on);
            b.setText(requested?"开启中…":"关闭中…");
            choice(b,requested);
            save(Set.of(id),requested,null);
        });
    }

    void save(Collection<Long> selected,Boolean enabled,Integer level){
        if(data==null||!active||selected.isEmpty())return;
        var catalog=data;
        List<Long> ids=new ArrayList<>();
        int skipped=0;
        for(long id:selected){
            Label l=catalog.labels.get(id);
            if(l==null||(!Boolean.FALSE.equals(enabled)&&(l.restricted()||l.ignored()))
                    ||(enabled==null&&!catalog.config.containsKey(id))){skipped++;continue;}
            if(visit.writing||(enabled!=null?catalog.enabled(id)!=enabled||!enabled&&!catalog.config.containsKey(id):
                    level!=catalog.level(id)))ids.add(id);
        }
        String skip=skipped==0?"":" · 跳过 "+skipped+" 项专用、忽略或未设置标签";
        if(ids.isEmpty()){Ui.toast(this,"设置未变化"+skip);return;}
        if(enabled!=null)for(long id:ids)visit.switches.put(id,enabled);
        var latest=visit.queued.peekLast();
        if(latest!=null&&latest.ids().equals(ids)&&(latest.enabled()==null)==(enabled==null))visit.queued.removeLast();
        visit.queued.add(new Edit(ids,enabled,level,visit.selecting,skip));
        summary.setText("正在保存…");
        if(detail!=null)detail.saving();
        if(!visit.writing)persist(visit,catalog);
    }

    // Writes survive rotation. Coalesce repeated requests for the same switch, publish once on drain.
    private static void persist(Visit state,PersonalCatalog catalog){
        Edit edit=state.queued.removeFirst();
        state.writing=true;
        var main=new android.os.Handler(android.os.Looper.getMainLooper());
        TaskUi.interactionWorker.execute(()->{
            try{
                catalog.verify();
                int n=PersonalSettings.saveChecked(catalog.store,edit.ids(),edit.enabled(),edit.level(),catalog.snapshot);
                var next=new PersonalCatalog(catalog);
                main.post(()->{
                    state.changed|=n>0;
                    if(!state.queued.isEmpty()){persist(state,next);return;}
                    state.writing=false;
                    state.undo=!edit.multi()&&Boolean.FALSE.equals(edit.enabled())&&state.tab==0&&state.tag==0?edit.ids().get(0):0;
                    if(state.host!=null)state.host.saved(next,edit,n);
                    state.switches.clear();
                });
            }catch(Exception e){
                main.post(()->{
                    state.writing=false;
                    state.queued.clear();state.switches.clear();
                    if(state.host!=null&&state.host.active){
                        state.host.reportChanges();
                        state.host.notice("设置已变化或保存失败，请重试");state.host.reload();
                    }
                });
            }
        });
    }

    private void saved(PersonalCatalog next,Edit edit,int changed){
        reportChanges();
        if(!active)return;
        if(data==null||data.labels!=next.labels||!next.current()){reload();return;}
        if(edit.multi()){endSelection();notice("已更新 "+changed+" 项"+edit.skip());}
        data=next;
        if(visit.tag!=0)showDetail();
        else filter(true);
        if(direct!=0)return;
        if(stats.isEmpty()||fetching)count(null);
        else if(visit.switches.containsValue(true))count(new ArrayList<>(visit.switches.keySet()));
    }
    void notice(String text){Ui.toast(this,text);}

    private void reportChanges(){
        if(visit.changed)setResult(RESULT_OK,new Intent().putExtra(AssistActivity.EXTRA_TAG_CREATED,visit.created));
    }
    void mapping(){
        if(data==null||visit.writing)return;
        var intent=AssistMappingActivity.intent(this,data.store.engine);
        if(epoch>=0&&epoch==data.store.library.fileEpoch())
            intent.putExtra("selection",getIntent().getStringExtra("selection")).putExtra("libraryEpoch",epoch);
        startActivityForResult(intent,AssistActivity.MAPPING);
    }
    @Override protected void onActivityResult(int request,int result,Intent intent){
        super.onActivityResult(request,result,intent);
        if(request==AssistActivity.MAPPING&&result==RESULT_OK){
            visit.changed=true;
            visit.created|=intent!=null&&intent.getBooleanExtra(AssistActivity.EXTRA_TAG_CREATED,false);
            reportChanges();
        }
    }
    void backfill(long id,boolean exclusions){
        if(visit.writing)return;
        if(direct!=0){
            // Return to the original scoped search, preserving hand-picked examples and skipped IDs.
            setResult(RESULT_OK,new Intent().putExtra("showExclusions",exclusions));
            finish();
        }else startActivity(new Intent(this,AutoTagActivity.class).putExtra("tag",id).putExtra("showExclusions",exclusions));
    }

    private void showDetail(){
        if(detail!=null){visit.detailY=detail.view.getScrollY();detail.close();}
        var label=data.labels.get(visit.tag);
        if(label==null){notice("标签已不存在");finish();return;}
        title.setText("个性化推荐");
        home.setVisibility(View.GONE);
        sort.setVisibility(View.GONE);
        detail=new PersonalDetail(this,label,data,getIntent().getStringExtra("selection"));
        content.addView(detail.view);
        detail.load(visit.detailY);
    }

    private void count(List<Long> ids){
        int ticket=++generation;
        var source=data;
        var existing=stats;
        fetching=true;
        TaskUi.recommendationWorker.execute(()->{
            try{
                if(ticket!=generation)return;
                var counts=ids==null?source.counts(()->ticket!=generation):
                        source.references(existing,ids,()->ticket!=generation);
                runOnUiThread(()->{
                    if(ticket!=generation||source!=data)return;
                    if(!source.current()){reload();return;}
                    fetching=false;stats=counts;filter(true);
                });
            }catch(Exception failure){
                runOnUiThread(()->{if(ticket==generation&&source==data){fetching=false;filter(true);}});
            }
        });
    }

    @Override protected void onResume(){
        super.onResume();
        active=true;
        if(!visit.writing)reload();
    }
    @Override protected void onPause(){active=false;clear();super.onPause();}
    @Override protected void onFilesChanged(){if(active&&!visit.writing)reload();}
    @Override protected void onModelStateChanged(){if(active&&!visit.writing)reload();}
    @Override protected void onDestroy(){
        if(visit.host==this)visit.host=null;
        super.onDestroy();
    }
    @Override public Object onRetainNonConfigurationInstance(){return visit;}

    private void clear(){
        remember();
        generation++;searchTicket++;
        if(detail!=null){visit.detailY=detail.view.getScrollY();detail.close();detail=null;}
        shown=List.of();stats=Map.of();data=null;
        list.setVisibility(View.INVISIBLE);
        rows.notifyDataSetChanged();
        empty.setVisibility(View.GONE);
        summary.setText("正在读取图库标签…");
        footer.setVisibility(View.GONE);
        undoBar.setVisibility(View.GONE);
    }

    void reload(){
        clear();
        if(!active)return;
        int ticket=generation;
        var store=new AssistStore(AppDatabase.get(this),AssistEngine.selected(this));
        TaskUi.interactionWorker.execute(()->{
            try{
                if(ticket!=generation)return;
                var catalog=new PersonalCatalog(store);
                runOnUiThread(()->{
                    if(ticket!=generation)return;
                    if(!catalog.current()||epoch>=0&&epoch!=store.library.fileEpoch()){
                        notice("图库已变化，请重新进入");finish();return;
                    }
                    data=catalog;
                    list.setVisibility(View.VISIBLE);
                    if(visit.tab<0)visit.tab=data.config.values().stream().anyMatch(PersonalSettings.Config::enabled)?0:1;
                    if(visit.tag!=0)showDetail();
                    if(direct==0){count(null);filter(false);}
                });
            }catch(Exception e){
                runOnUiThread(()->{
                    if(ticket==generation){notice("无法读取推荐设置，请重新进入");finish();}
                });
            }
        });
    }

    @Override public void onBackPressed(){
        if(visit.writing)return;
        if(direct!=0){finish();return;}
        if(visit.tag!=0){
            if(detail!=null){detail.close();detail=null;}
            visit.tag=0;sort.setVisibility(View.VISIBLE);home.setVisibility(View.VISIBLE);
            filter(false);return;
        }
        if(visit.selecting){endSelection();return;}
        if(search.length()>0){search.setText("");return;}
        finish();
    }
}
