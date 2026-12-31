package com.animeshelf.app;

import android.content.*;
import android.graphics.Color;
import android.os.Bundle;
import android.text.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import com.animeshelf.app.AssistMappingManager.Page;
import com.animeshelf.app.MappingIndex.*;
import com.animeshelf.app.MappingStore.*;
import static android.view.ViewGroup.LayoutParams.*;
import static com.animeshelf.app.AssistMappingManager.*;

public final class AssistMappingActivity extends BaseGalleryActivity {
    static final String[] TYPES={"全部","普通标签","角色","画师","旧特征"};
    static final String[] SOURCES={"全部关系","手动关联","同名匹配","未关联","未手动关联"};
    AssistMappingManager session;
    MappingBatch batch;
    SearchStyle ui;
    MappingDialogs dialogs;
    MappingRows rows;
    boolean showTranslations;
    SafeFastScrollListView list;
    AbsListViewSelectionDrag<Long> drag;
    final Set<Long> selectedGroups=new HashSet<>();
    private int outside,linkedCount,legacyCount;
    private TextView title,summary,empty,target,filter,subtitle,scope,foldAll;
    private ImageButton add,sort,more,clear;
    private LinearLayout toolbar,tabs,foot,searchBox;
    private SearchWrap categories,buttons;
    private EditText search;
    private boolean switching,querying;
    private volatile int generation;
    private int total;
    private Page displayed;
    static Intent intent(Context c,AssistEngine engine){
        Intent i=new Intent(c,AssistMappingActivity.class);
        if(engine!=null)i.putExtra("assistEngine",engine.name());
        return i;
    }

    @Override protected void onCreate(Bundle saved){
        Ui.prepare(this);
        super.onCreate(saved);
        Object retained=getLastNonConfigurationInstance();
        if(retained instanceof AssistMappingManager m)session=m;
        else{
            session=new AssistMappingManager(new AssistStore(AppDatabase.get(this),AssistEngine.selected(this)));
            for(Page p:List.of(session.library,session.features)){
                String key=sortKey(p);
                var prefs=getSharedPreferences("display",0);
                p.sort=prefs.getString(key+"Sort",p.sort);
                p.ascending=prefs.getBoolean(key+"Ascending",true);
            }
        }
        session.screen=this;
        showTranslations=AssistStateHolder.translationEnabled(this);
        ui=new SearchStyle(this);
        dialogs=new MappingDialogs(this);
        batch=new MappingBatch(this);
        build();
        reportChanges();
        if(session.index==null&&!session.busy)session.load();
        updated();
    }

    @Override protected void onResume(){
        super.onResume();
        syncTranslationDisplay();
        batch.resume();
    }

    @Override protected void onPause(){
        batch.pause();
        super.onPause();
    }
    @Override protected void onFilesChanged(){batch.invalidate();}
    @Override protected void onModelStateChanged(){batch.checkRevision();}
    @Override public void onTrimMemory(int level){
        super.onTrimMemory(level);
        if(batch!=null&&level>=TRIM_MEMORY_RUNNING_LOW)batch.trim();
    }

    private void syncTranslationDisplay(){
        boolean enabled=AssistStateHolder.translationEnabled(this);
        if(showTranslations==enabled)return;
        showTranslations=enabled;
        // Translations are presentation only. Keep the matching keys, selection and scroll anchor.
        rows.translationsChanged(list);
    }

    private String sortKey(Page p){return p.groups?SORT_CATEGORY:"assistFeatures";}
    private int dp(int n){return ui.dp(n);}
    static LinearLayout.LayoutParams weight(){return new LinearLayout.LayoutParams(0,WRAP_CONTENT,1);}
    Page page(){return session.page;}
    boolean selectionMode(){return page().selecting||page().adding!=null;}
    boolean ready(){return !session.busy&&!querying&&session.index!=null&&displayed==page()&&!isFinishing()&&!isDestroyed();}
    private ImageButton icon(String type,String description,Runnable callback){
        ImageButton v=ToolbarIcons.button(this,type,description,callback);
        v.setImageDrawable(new ToolbarIcons.Icon(type,Color.WHITE));toolbar.addView(v);return v;
    }
    TextView textButton(String label,Runnable callback){
        var v=ui.text(label,14,ui.accent,false);
        ActionStyle.secondary(v);ActionStyle.compactSize(v,0,34);
        v.setFocusable(true);
        v.setOnClickListener(b->callback.run());
        return v;
    }
    private void build(){
        var root=TagUi.column(this);
        root.setFitsSystemWindows(true);
        setContentView(root);Ui.blueChrome(this,root);
        toolbar=Ui.toolbar(this,"标签映射",null,null);
        toolbar.getChildAt(0).setOnClickListener(v->back());
        title=(TextView)toolbar.getChildAt(1);
        sort=icon("sort","排序",this::openSort);
        add=icon("add","新增映射",()->{
            if(!ready())return;
            if(page().groups)dialogs.pick(List.of(),this::beginAdd);
            else enterSelection();
        });
        more=icon("more","更多选项",this::openMoreMenu);
        root.addView(toolbar);
        tabs=ui.row();
        tabs.setPadding(ui.side,dp(4),ui.side,dp(4));
        for(Page p:List.of(session.library,session.features)){
            TextView tab=textButton(p.groups?"图库标签":"模型特征",()->{
                if(page()!=p&&!session.busy){
                    remember();session.page=p;bindPage();
                }
            });
            tab.setTextSize(15);
            tabs.addView(tab);
        }
        tabs.addView(new View(this),new LinearLayout.LayoutParams(0,0,1));
        foldAll=textButton("全部折叠",this::toggleAllGroups);
        ActionStyle.similarFilter(foldAll,false);
        Ui.themeText(foldAll,Color.TRANSPARENT);
        foldAll.setEnabled(false);
        foldAll.setVisibility(page()==session.library?View.VISIBLE:View.GONE);
        tabs.addView(foldAll);
        scope=textButton("本批出现",()->{
            if(session.busy)return;
            setBatch(!page().batch);
            styleFilters();
            query(false);
        });
        scope.setVisibility(page().groups?View.GONE:View.VISIBLE);
        tabs.addView(scope);
        root.addView(tabs);
        target=textButton("",()->{
            if(ready()&&page().adding!=null)
                dialogs.pick(selectedWords(),t->{page().adding=t;bindPage();});
        });
        target.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        target.setPadding(ui.side,dp(3),ui.side,dp(3));
        Ui.themeText(target,Color.TRANSPARENT);
        root.addView(target,new LinearLayout.LayoutParams(MATCH_PARENT,WRAP_CONTENT));
        searchBox=ui.row();
        searchBox.setBackground(ui.shape(ui.tone,5,ui.rule));
        var glass=new ImageView(this);
        glass.setImageDrawable(new ToolbarIcons.Icon("search",ui.muted));
        var gi=new LinearLayout.LayoutParams(dp(19),dp(19));gi.setMarginStart(dp(10));
        searchBox.addView(glass,gi);
        search=TagUi.field(this,"搜索图库标签、原文或译名");
        search.setBackground(null);search.setTextColor(ui.ink);search.setHintTextColor(ui.muted);
        search.setTextSize(14);search.setPadding(dp(8),0,0,0);
        search.setSingleLine();search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setOnEditorActionListener((v,i,k)->{hide();return true;});
        search.setOnFocusChangeListener((v,f)->searchBox.setBackground(ui.shape(ui.tone,5,f?ui.accent:ui.rule)));
        search.addTextChangedListener(new TextWatcher(){
            @Override public void beforeTextChanged(CharSequence s,int i,int n,int end){}
            @Override public void afterTextChanged(Editable s){}
            @Override public void onTextChanged(CharSequence s,int i,int n,int end){
                clear.setVisibility(s.length()==0?View.GONE:View.VISIBLE);
                if(!switching){page().text=s.toString();query(false);}
            }
        });
        searchBox.addView(search,weight());
        clear=ToolbarIcons.button(this,"close","清空搜索",()->search.setText(""));
        clear.setPadding(dp(9),dp(9),dp(9),dp(9));
        searchBox.addView(clear,new LinearLayout.LayoutParams(dp(38),dp(38)));
        var field=new LinearLayout.LayoutParams(MATCH_PARENT,WRAP_CONTENT);
        field.setMargins(ui.side,dp(3),ui.side,0);
        searchBox.setMinimumHeight(dp(39));root.addView(searchBox,field);
        categories=new SearchWrap(this);
        categories.setPadding(ui.side,dp(9),ui.side,dp(2));
        for(int i=0;i<4;i++){
            int type=i;
            TextView v=textButton(TYPES[i],()->{
                if(session.busy)return;
                page().type=type;styleFilters();query(false);
            });
            categories.addView(v);
        }
        filter=textButton("筛选",()->{if(!session.busy)dialogs.filter();});
        categories.addView(filter);root.addView(categories);
        summary=Ui.muted(this,"");
        summary.setPadding(ui.side,dp(6),ui.side,dp(7));summary.setTextColor(ui.muted);
        Ui.themeText(summary,Color.TRANSPARENT);
        var mappingStatus=ui.row();
        mappingStatus.setPaddingRelative(0,0,ui.dp(8),0);
        mappingStatus.addView(summary,Ui.lp(0,-2,1));
        mappingStatus.addView(ContextHelp.guide(this,"标签映射",
                "手动关联优先。一个模型词只能手动关联一个图库标签，多个词可以指向同一个标签。\n\n未手动关联时，按原词或把下划线换成空格后匹配名称与别名。仅译名相同不会自动关联。解除手动关联后仍可能同名匹配。\n\n本次忽略只对当前页面有效，全局忽略跨选区保存。可在「忽略与不符合」中恢复。",AppGuideActivity.Topic.ASSIST));
        root.addView(mappingStatus);
        ui.line(root,0);
        var body=new FrameLayout(this);
        list=new SafeFastScrollListView(this);
        list.setFastScrollEnabled(true);
        list.setDivider(new android.graphics.drawable.ColorDrawable(ui.rule));list.setDividerHeight(Math.max(1,dp(1)));
        rows=new MappingRows(this);list.setAdapter(rows);
        list.setOnItemClickListener((parent,view,i,id)->{
            if(!ready())return;
            if(rows.getItem(i) instanceof Group g){
                if(selectionMode())selectGroup(g);
                else if(view instanceof MappingRows.Section section)section.header.performClick();
            }else click((Word)rows.getItem(i));
        });
        drag=new AbsListViewSelectionDrag<>(list,new AbsListViewSelectionDrag.Host<Long>(){
            public int itemCount(){return ready()&&page().groups?rows.getCount():0;}
            public Long itemKeyAt(int p){return rows.getItemId(p);}
            public boolean isSelectionMode(){return selectionMode();}
            public Set<Long> selectedKeys(){return selectedGroups;}
            public void enterSelectionMode(){page().selecting=true;}
            public void onSelectionUpdated(){dragGroups();}
            public void exitSelectionMode(){if(page().selected.isEmpty())exitSelection();}
        });
        body.addView(list);
        empty=ui.text("",14,ui.muted,false);
        Ui.themeText(empty,Color.TRANSPARENT);
        empty.setGravity(Gravity.CENTER);empty.setPadding(ui.side,0,ui.side,0);
        body.addView(empty,new FrameLayout.LayoutParams(-1,-1));
        root.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        foot=TagUi.column(this);Ui.themePanel(foot,ui.tone);foot.setId(R.id.selectionBar);
        foot.setPadding(ui.side,dp(5),ui.side,dp(7));
        subtitle=ui.text("",12,ui.muted,false);
        Ui.themeText(subtitle,ui.tone);
        foot.addView(subtitle);
        buttons=new SearchWrap(this,Gravity.END,4);
        foot.addView(buttons,new LinearLayout.LayoutParams(MATCH_PARENT,WRAP_CONTENT));
        root.addView(foot);
        root.setFocusableInTouchMode(true);root.requestFocus();
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                |WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    private void hide(){
        MediaBrowseUi.hideSearchKeyboard(search);
        search.clearFocus();
    }
    @Override public Object onRetainNonConfigurationInstance(){remember();return session;}
    @Override protected void onDestroy(){
        generation++;
        batch.cancel();
        if(session.screen==this)session.screen=null;
        dialogs.close();
        super.onDestroy();
    }
    @Override public void onBackPressed(){back();}
    void back(){
        if(session.busy&&session.index!=null)return;
        hide();
        if(page().adding!=null&&!page().selected.isEmpty()){dialogs.leave();return;}
        if(page().adding==null&&page().selecting){exitSelection();return;}
        if(!session.trail.isEmpty()){pop();return;}
        if(search.length()>0){search.setText("");return;}
        finish();
    }
    void pop(){
        hide();
        session.page=session.trail.pop();
        bindPage();
    }
    void reportChanges(){
        if(session.changed)setResult(RESULT_OK,new Intent().putExtra(AssistActivity.EXTRA_TAG_CREATED,session.created));
    }
    void showBusy(){
        generation++;
        foldAll.setEnabled(false);
        batch.cancel();
        summary.setText(session.index==null||session.reading?"正在读取标签映射…":"正在保存关联…");
        list.setEnabled(false);
        search.setEnabled(false);
        for(int i=0;i<buttons.getChildCount();i++)buttons.getChildAt(i).setEnabled(false);
    }
    void updated(){
        reportChanges();
        if(session.busy){showBusy();return;}
        search.setEnabled(true);
        if(session.index==null){
            empty.setText("无法读取映射 · 点按重试");
            empty.setOnClickListener(v->{session.load();showBusy();});
            empty.setVisibility(View.VISIBLE);
            summary.setText(session.error);
            return;
        }
        long qualityTag=getIntent().getLongExtra("qualityTag",0);
        if (qualityTag>0 && session.snapshot!=null) {
            getIntent().removeExtra("qualityTag");
            var tag=session.snapshot.tags.get(qualityTag);
            if (tag!=null) session.library.text=tag.name();
        }
        if(session.error!=null){
            Ui.toast(this,session.error);
            session.error=null;
        }
        if(session.notice!=null){
            String msg=session.notice;
            session.notice=null;
            if(session.undo.isEmpty())TaskFeedback.confirmation(this,msg);
            else {
                var receipt=session.undo;
                ActionSnackbar.showUndo(this,msg,()->{
                    if(receipt==session.undo)undo();
                });
            }
        }
        bindPage();
    }

    private boolean panelMode(){return page().adding!=null||page().detail!=null;}
    private void bindPage(){
        Page p=page();
        if(!p.batch)batch.cancel();
        switching=true;
        if(!p.text.contentEquals(search.getText())){
            search.setText(p.text);search.setSelection(p.text.length());
        }
        switching=false;
        clear.setVisibility(p.text.isEmpty()?View.GONE:View.VISIBLE);
        tabs.setVisibility(panelMode()?View.GONE:View.VISIBLE);
        title.setText(p.adding!=null?"添加模型特征":p.detail!=null?"关联特征":"标签映射");
        target.setVisibility(panelMode()?View.VISIBLE:View.GONE);
        if(panelMode()){
            target.setText(p.adding!=null?"关联到  "+p.adding.name()+"   ·   更换目标":p.detail.name());
            target.setEnabled(p.adding!=null);
            target.setTextColor(p.adding!=null?ui.accent:ui.ink);
        }
        add.setVisibility(panelMode()?View.GONE:View.VISIBLE);
        for(int i=0;i<2;i++){
            var t=(TextView)tabs.getChildAt(i);
            ActionStyle.sortChoice(t,(i==0)==p.groups);t.setTextSize(15);
            Ui.themeText(t,Color.TRANSPARENT);
        }
        search.setHint(p.groups?"搜索图库标签、模型原文或译名":"搜索模型原文、译名或目标标签");
        styleFilters();
        query(true);
    }

    private void styleFilters(){
        Page p=page();
        foldAll.setVisibility(p==session.library?View.VISIBLE:View.GONE);
        scope.setVisibility(p.groups?View.GONE:View.VISIBLE);
        scope.setEnabled(p.batch||batch.available());
        scope.setTooltipText(scope.isEnabled()?"仅看本次推荐选区的模型特征":"请从有效的推荐选区进入");
        ActionStyle.similarFilter(scope,p.batch);
        Ui.themeText(scope,Color.TRANSPARENT);
        for(int i=0;i<4;i++){
            TextView t=(TextView)categories.getChildAt(i);
            if(i==p.type){ActionStyle.primary(t);t.setTextSize(13);ActionStyle.compactSize(t,0,30);}
            else ActionStyle.similarFilter(t,false);
            t.setSelected(i==p.type);
            Ui.themeText(t,Color.TRANSPARENT);
        }
        String label=p.source==(p.groups?1:0)?"筛选":SOURCES[p.source];
        if(p.multi)label+=" · 多特征";
        if(p.ignored)label+=" · 已忽略";
        if(p.changedOnly)label+=" · 本次改动";
        if(p.batch&&panelMode())label+=" · 本批出现";
        filter.setText(label);
        ActionStyle.choice(filter,!label.equals("筛选"));
        Ui.themeText(filter,Color.TRANSPARENT);
    }

    private void toggleAllGroups(){
        if(!ready()||page()!=session.library||rows.getCount()==0)return;
        remember();
        boolean collapse=!rows.allFolded();
        rows.setAllFolded(collapse);
        // A tag's chips may be scrolled past the top. Keep its header in view after folding.
        list.setSelectionFromTop(page().position,collapse?0:page().offset);
        updateFoldAction();
    }
    void updateFoldAction(){
        if(page()!=session.library)return;
        foldAll.setText(rows.allFolded()?"全部展开":"全部折叠");
        foldAll.setEnabled(ready()&&rows.getCount()>0);
    }

    void remember(){
        if(displayed!=page()||list.getChildCount()==0)return;
        int i=list.getFirstVisiblePosition();
        if(i<0||i>=rows.getCount())return;
        page().anchor=key(rows.getItem(i));
        page().position=i;
        page().offset=list.getChildAt(0).getTop();
    }
    private static String key(Object o){
        return o instanceof Group g?"#"+g.tag().id():((Word)o).key();
    }

    private record Results(List<Group> groups,List<Word> words,int outside,int size,int first,Target match){}
    private Results collect(MappingIndex index,Query q,MappingHits hits,boolean changed,boolean grouped,Target detail,
                            String anchor,int position,Set<String> outside,BooleanSupplier stop){
        List<Group> groups=grouped||detail!=null?index.groups(q,stop):List.of();
        List<Word> words=grouped||detail!=null?List.of():hits==null&&!changed?
                index.words(q,stop):index.sessionWords(q,hits,changed,stop);
        if(stop.getAsBoolean())return null;
        if(detail!=null){
            Group match=null;
            for(Group g:groups)if(g.tag().equals(detail)){match=g;break;}
            groups=match!=null&&grouped?List.of(match):List.of();
            if(match!=null&&!grouped){
                words=match.words();
                if(!q.asc()){
                    words=new ArrayList<>(words);
                    Collections.reverse(words);
                }
            }
        }
        int first=position,count=words.size();
        for(int i=0;i<groups.size();i++){
            Group g=groups.get(i);
            if(key(g).equals(anchor))first=i;
            count+=g.words().size();
            if(!outside.isEmpty())for(Word w:g.words())outside.remove(w.key());
        }
        if(anchor!=null||!outside.isEmpty())for(int i=0;i<words.size();i++){
            if(stop.getAsBoolean())return null;
            Word w=words.get(i);
            if(w.key().equals(anchor))first=i;
            outside.remove(w.key());
        }
        Target match=null;
        if(grouped&&detail==null&&count==0&&!q.text().trim().isEmpty()){
            for(Target t:index.targets(q.text(),List.of(),stop)){
                if(t.name().equalsIgnoreCase(q.text().trim())&&index.manual(t.id()).isEmpty()){match=t;break;}
            }
        }
        return new Results(groups,words,outside.size(),count,first,match);
    }
    void query(boolean restore){
        int ticket=++generation;
        foldAll.setEnabled(false);
        if(session.index==null||session.busy)return;
        querying=true;
        list.setEnabled(false);
        Page p=page();
        if(!restore){p.anchor=null;p.position=p.offset=0;}
        MappingHits hits=p.batch?batch.cached():null;
        if(p.batch&&hits==null){
            batchMessage("正在统计本批特征…",false);
            batch.load(null);
            return;
        }
        var index=session.index;
        var data=session.snapshot;
        var q=p.query();
        boolean changed=p.changedOnly;
        String[] selected=p.selected.toArray(new String[0]);
        var anchor=p.anchor;
        int position=p.position;
        summary.setText("正在筛选…");
        empty.setVisibility(View.GONE);
        foot.setVisibility(View.GONE);
        if(displayed!=p)list.setVisibility(View.INVISIBLE);
        TaskUi.presentationWorker.execute(()->{
            if(ticket!=generation)return;
            if(hits!=null&&!hits.current()){
                runOnUiThread(()->{if(ticket==generation)batch.invalidate();});
                return;
            }
            int linked=0,legacy=0;
            var hidden=new HashSet<String>();
            for(String key:selected){
                if(ticket!=generation)return;
                hidden.add(key);
                if(data.explicit.containsKey(key))linked++;
                Word word=index.word(key);
                if(word==null||word.type()==4)legacy++;
            }
            Results result=collect(index,q,hits,changed,p.groups,p.detail,anchor,position,hidden,()->ticket!=generation);
            int manual=linked,unknown=legacy;
            if(ticket==generation&&result!=null)runOnUiThread(()->{
                if(ticket!=generation||isFinishing()||isDestroyed())return;
                if(hits!=null&&(batch.cached()!=hits||!hits.sameVisibility())){batch.invalidate();return;}
                querying=false;
                displayed=p;
                outside=result.outside();
                linkedCount=manual;
                legacyCount=unknown;
                total=result.size();
                rows.replace(result.groups(),result.words(),hits);
                updateFoldAction();
                list.setVisibility(View.VISIBLE);
                list.setEnabled(true);
                drag.resetAnchor();
                if(rows.getCount()>0)list.setSelectionFromTop(Math.min(rows.getCount()-1,result.first()),p.offset);
                empty.setVisibility(total==0?View.VISIBLE:View.GONE);
                String message=!index.available()?"词表不可用，仍可检查已有映射":
                        p.groups&&data.explicit.isEmpty()&&p.text.isEmpty()?"还没有手动关联，点右上角加号开始":"没有符合条件的关联";
                if(hits!=null)message=hits.total==0?"本批没有可访问的图片":hits.recognized==0?
                        "本批暂无有效识别结果，可切回全部词典":"本批没有符合条件的模型特征";
                if(result.match()!=null)message="为「"+result.match().name()+"」添加关联";
                empty.setText(message);
                empty.setTextColor(result.match()==null?ui.muted:ui.accent);
                empty.setOnClickListener(result.match()==null?null:v->beginAdd(result.match()));
                selectedGroups.clear();
                if(p.groups&&!p.selected.isEmpty())for(Group g:result.groups())syncGroup(g);
                selectionChanged();
            });
        });
    }
    void clearBatchRows(){
        if(page().batch&&session.index!=null&&!session.busy){
            remember();
            query(true);
        }else if(rows.hits!=null){
            rows.replace(List.of(),List.of(),null);
            list.setVisibility(View.INVISIBLE);
        }
    }
    void batchMessage(String text,boolean retry){
        querying=true;
        summary.setText(retry?"本批出现":text);
        if(rows.getCount()>0||rows.hits!=null)rows.replace(List.of(),List.of(),null);
        list.setVisibility(View.INVISIBLE);
        foot.setVisibility(View.GONE);
        empty.setText(retry?text+" · 点按重试":"");
        empty.setTextColor(ui.muted);
        empty.setOnClickListener(retry?v->{session.load();showBusy();}:null);
        empty.setVisibility(retry?View.VISIBLE:View.GONE);
    }
    void setBatch(boolean enabled){
        Page p=page();
        p.batch=enabled&&!p.groups&&p.detail==null;
        if(p.batch)p.ignored=false;
        else batch.cancel();
    }
    void applyFilters(int type,int source,boolean multi,boolean ignored){
        Page p=page();
        p.type=type;p.source=source;p.multi=multi;p.ignored=ignored;
        styleFilters();query(false);
    }
    void beginAdd(Target tag){
        if(!ready())return;
        hide();remember();
        Page editor=new Page(false);editor.adding=tag;
        session.push(editor);
        bindPage();
    }
    void details(Target tag){
        if(!ready())return;
        hide();remember();
        Page detail=new Page(!page().groups);
        detail.detail=tag;
        if(page().groups){
            // Opening an overflowing row must not silently expand a filtered edit.
            detail.source=page().source;
            detail.type=page().type;
            detail.text=page().text;
            detail.multi=page().multi;
            detail.ignored=page().ignored;
        }else detail.source=0;
        session.push(detail);
        bindPage();
    }
    void click(Word word){
        if(selectionMode())toggle(word);
        else{hide();dialogs.word(word);}
    }
    void enterSelection(){
        if(!ready())return;
        hide();page().selecting=true;selectionChanged();
    }
    void exitSelection(){
        page().clear();outside=linkedCount=legacyCount=0;
        selectedGroups.clear();drag.resetAnchor();
        if(querying)query(true);else selectionChanged();
    }
    void toggle(Word w){
        if(!ready())return;
        if(w.type()==4&&page().adding!=null){Ui.toast(this,"旧特征只能解除原关联");return;}
        var p=page();
        boolean add=!p.selected.contains(w.key());
        if(add&&p.adding!=null&&p.adding.equals(session.snapshot.explicit.get(w.key()))){
            Ui.toast(this,"已关联当前标签");return;
        }
        setSelected(w,add);
        p.selecting=!p.selected.isEmpty();
        if(p.groups)for(int i=list.getFirstVisiblePosition();i<=list.getLastVisiblePosition()&&i>=0&&i<rows.getCount();i++)
            syncGroup((Group)rows.getItem(i));
        selectionChanged();
    }
    private void syncGroup(Group g){
        if(g.words().stream().allMatch(w->page().selected.contains(w.key())))selectedGroups.add(g.tag().id());
        else selectedGroups.remove(g.tag().id());
    }
    void selectGroup(Group g){
        boolean select=!selectedGroups.contains(g.tag().id());
        for(Word w:g.words())setSelected(w,select);
        syncGroup(g);
        drag.tapped(g.tag().id());selectionChanged();
    }
    private void setSelected(Word w,boolean select){
        boolean changed=select?page().selected.add(w.key()):page().selected.remove(w.key());
        if(!changed)return;
        if(session.snapshot.explicit.containsKey(w.key()))linkedCount+=select?1:-1;
        if(w.type()==4)legacyCount+=select?1:-1;
    }
    private final Set<Long> lastGroups=new HashSet<>();
    private void dragGroups(){
        for(int i=0;i<rows.getCount();i++){
            Group g=(Group)rows.getItem(i);
            boolean selected=selectedGroups.contains(g.tag().id());
            if(selected!=lastGroups.contains(g.tag().id()))for(Word w:g.words())setSelected(w,selected);
        }
        selectionChanged();
    }
    void selectVisible(boolean add){
        if(!ready())return;
        for(int i=0;i<rows.getCount();i++){
            Object entry=rows.getItem(i);
            if(entry instanceof Group g){
                for(Word w:g.words())setSelected(w,add);
                syncGroup(g);
            }else{
                Word w=(Word)entry;
                if(add&&page().adding!=null&&(w.type()==4||page().adding.equals(session.snapshot.explicit.get(w.key()))))continue;
                setSelected(w,add);
            }
        }
        page().selecting=!page().selected.isEmpty();selectionChanged();
    }
    List<Word> selectedWords(){
        List<Word> result=new ArrayList<>();
        for(String key:page().selected){
            Word w=session.index.word(key);
            if(w!=null)result.add(w);
        }
        return result;
    }
    void selectionChanged(){
        Page p=page();
        lastGroups.clear();lastGroups.addAll(selectedGroups);
        rows.selectionChanged(list);
        String count=p.groups?rows.getCount()+" 个图库标签 · "+total+" 个特征":total+" 个模型特征";
        MappingHits hits=p.batch?rows.hits:null;
        if(hits!=null)count="已识别 "+hits.recognized+" / "+hits.total+" 张 · "+total+" 个特征"
                +(hits.damaged>0?" · "+hits.damaged+" 项异常":"");
        summary.setText(count+(!session.index.available()?" · 词表不可用":""));
        foot.setVisibility(selectionMode()?View.VISIBLE:View.GONE);
        if(!selectionMode())return;
        buttons.removeAllViews();
        int n=p.selected.size(),linked=linkedCount,unknown=legacyCount;
        String state="已选 "+n+" 项"+(outside==0?"":" · 筛选外 "+outside+" 项");
        if(p.adding==null&&linked>0&&linked<n)state+=" · 可解除 "+linked+" 项";
        subtitle.setText(state);
        if(n==1){
            Word word=session.index.word(p.selected.iterator().next());
            if(word!=null&&batch.allowed(word))command("样图",()->batch.show(word),false);
        }
        if(p.adding!=null){
            command("完成",this::back,false);
            if(n>0)command("查看已选",dialogs::picked,false);
            command("添加 "+n+" 项",()->dialogs.prepare(selectedWords(),p.adding),true).setEnabled(n>0);
        }else{
            command("取消",this::exitSelection,false);
            if(n==0){command("全选当前",()->selectVisible(true),true);return;}
            command("已选 "+n,dialogs::picked,false);
            if(linked>0)ActionStyle.danger(command("解除关联",()->dialogs.prepare(selectedWords(),null),false),true);
            if(unknown<n)command(linked==n?"更改关联":"关联到",()->dialogs.chooseFor(selectedWords()),true);
        }
    }
    private TextView command(String name,Runnable action,boolean primary){
        TextView b=textButton(name,()->{if(ready())action.run();});
        if(primary)ActionStyle.primary(b);
        buttons.addView(b);
        return b;
    }
    void undo(){
        if(!ready()||session.undo.isEmpty())return;
        remember();
        session.commit(session.undo,null,true,"已撤销");
    }
    PopupWindow openSort(){
        if(!ready())return null;
        Page p=page();
        if(p.batch||p.changedOnly){
            SortPanel[] panel=new SortPanel[1];
            String first=p.batch?"hits":"changed";
            var current=p.query();
            panel[0]=new SortPanel(this,sort,"排序方式",
                    new String[]{first,"feature","tag"},new String[]{p.batch?"命中张数":"本次改动顺序","模型特征名称","图库标签名称"},
                    field->{
                        if(p.batch)p.batchSort=field;else p.changedSort=field;
                        panel[0].render(field,current.asc(),false);
                        query(false);
                    },ascending->{
                        if(p.batch)p.batchAscending=ascending;else p.changedAscending=ascending;
                        query(false);
                    });
            panel[0].render(current.sort(),current.asc(),false);
            return panel[0].show(sort);
        }
        String key=sortKey(p);
        return ToolbarChoices.sort(this,sort,key,SORT_KEYS,SORT_LABELS,p.sort,p.ascending,()->{
            var prefs=getSharedPreferences("display",0);
            p.sort=prefs.getString(key+"Sort",p.sort);
            p.ascending=prefs.getBoolean(key+"Ascending",true);
            query(false);
        });
    }
    PopupMenu openMoreMenu(){
        if(!ready())return null;
        PopupMenu popup=new PopupMenu(this,more);
        Menu m=popup.getMenu();
        m.add(Menu.NONE,1,Menu.NONE,"翻译模型标签").setCheckable(true).setChecked(showTranslations)
                .setOnMenuItemClickListener(item->{
                    AssistStateHolder.setTranslationEnabled(this,!item.isChecked());
                    syncTranslationDisplay();
                    item.setChecked(showTranslations);
                    return true;
                });
        if(selectionMode()){
            option(m,"全选当前结果",()->selectVisible(true));
            option(m,"取消当前结果选择",()->selectVisible(false));
            option(m,"清空全部选择",this::exitSelection);
            if(page().groups)option(m,"选择完整组",dialogs::wholeGroups).setEnabled(!page().selected.isEmpty());
        }
        option(m,"撤销上次关联变更",this::undo).setEnabled(!session.undo.isEmpty());
        option(m,"重新读取",()->{remember();session.load();showBusy();});
        popup.show();
        return popup;
    }
    private MenuItem option(Menu menu,String label,Runnable fn){
        return menu.add(label).setOnMenuItemClickListener(item->{if(ready())fn.run();return true;});
    }
}
