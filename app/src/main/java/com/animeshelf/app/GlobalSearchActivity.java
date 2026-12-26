package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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
    @Override boolean browsingPage(){return true;}
    private final ThreadPoolExecutor hints=new ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(2),new ThreadPoolExecutor.DiscardOldestPolicy());
    private final Handler handler=new Handler(Looper.getMainLooper());
    private SearchSpec spec=new SearchSpec();
    private AlbumForm albumForm;
    private boolean inlineStacks;
    private long owner;
    private String ownerName="",originalRule,baseline;
    private boolean returnDraft;
    // An OCR term can itself be a private account or document number. Keep it local
    // until the input is cleared, even if the user removes the field before pressing Enter.
    private boolean privateTerm,ocrNew,ocrRegistered,pausedOcr;
    private record PrivateVisit(String json, Bundle filters, int page, int scroll,
                                Bundle groups, boolean inline, PagedGrid.Position position) {}
    boolean allowOcrField(){return OcrEntry.available()&&!returnDraft&&owner==0;}
    private boolean privateSearch(){return privateTerm||spec.hasOcr();}
    private boolean privateState(){
        return privateSearch()||panel!=null&&panel.sheet.isShowing()&&panel.draft.spec.hasOcr();
    }
    private final BroadcastReceiver ocrChanges=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            if(stopped||isFinishing()||!spec.ocrSearch())return;
            if(intent.getBooleanExtra("destructive",false)){
                if(ready)anchor=pager.position();
                changed();
            }else if(!ocrNew){
                ocrNew=true;
                if(ready&&(tab==0||tab==MATCH))status.setText(resultStatus());
            }
        }
    };
    private LinearLayout shortcutsBar;
    private Map<Long,String> pinned=Map.of();
    private SearchHistory history;
    boolean originsEnabled;
    private SearchHistory.Entry editing;
    private AppDatabase db;
    private EditText input;
    private LinearLayout tabs,chips,suggestions,list;
    private ScrollView scroll;
    private TextView status;
    private Button open;
    private ImageButton clear,more;
    private LinearLayout filters;
    TextView badge;
    SearchFilters panel;
    private SearchStyle ui;
    private MediaRecyclerView grid;
    private MediaAdapter adapter;
    private PagedGrid pager;
    private CancellationSignal signal,opening;
    private int tab,generation,matchY,reportGeneration=-1;
    private Bundle restoredGroups;
    private final Set<GlobalSearch.Category> loadingGroups=new HashSet<>();
    private Bundle groupState(){
        var state=new Bundle();
        for(var f:expanded)state.putInt(f==null?"distribution":f.name(),full.contains(f)?offsets.getOrDefault(f,0):-1);
        return state;
    }
    private static final int MATCH=5;
    private static final int[] PAGE_CODES={0,2,3,4,MATCH};
    private static final String[] PAGE_KEYS={"all","tags","albums","folders","matches"};
    private final ExecutorService reportWorker=Executors.newSingleThreadExecutor();
    private SearchEvidence evidence;
    private SearchEvidence.Summary summary;
    private final Set<GlobalSearch.Category> expanded=new HashSet<>(),full=new HashSet<>();
    private final Map<GlobalSearch.Category,List<SearchEvidence.Row>> pages=new HashMap<>();
    private final Map<GlobalSearch.Category,Integer> offsets=new HashMap<>();
    private static int restoredPage(Bundle state){
        if(state.containsKey("page")){
            for(int i=0;i<PAGE_KEYS.length;i++)if(PAGE_KEYS[i].equals(state.getString("page")))return PAGE_CODES[i];
            return 0;
        }
        int old=state.getInt("tab");return old>=2&&old<=MATCH?old:0;
    }
    private boolean binding,focus,dispatched,ready,stopped,scrolled,suggested;
    private PagedGrid.Position anchor;
    private long lastViewed;
    private String initialRevision,viewerToken;
    private final Runnable dispatch=this::dispatch;
    private final Runnable resumeIndex=this::resumeIndex;
    private Runnable deferredIndex;
    private long pendingPick;
    private String pendingRevision;

    private Button button(LinearLayout parent,String title,Runnable action){
        return ui.action(parent,title,action);
    }
    // Only labels on this window's panels need wallpaper contrast. Search fields,
    // pills and the floating filter card retain their own opaque surfaces.
    private TextView panelText(String label,float size,int color,boolean bold){
        TextView text=ui.text(label,size,color,bold);
        Ui.themeText(text,ui.bg);
        return text;
    }
    private LinearLayout strip(LinearLayout page){
        return ui.strip(page);
    }
    void showFilters(String target){
        if(panel==null||!panel.sheet.isShowing()){
            MediaBrowseUi.hideSearchKeyboard(input);
            panel=new SearchFilters(this,spec,target,null);
        }
    }
    private void showStrip(LinearLayout row,boolean visible){
        ((View)row.getParent()).setVisibility(visible?View.VISIBLE:View.GONE);
    }
    private void note(LinearLayout parent,String title){
        TextView v=new TextView(this);v.setText(title);v.setTextSize(16);
        int pad=Ui.dp(this,10);v.setPadding(pad,pad,pad,pad);parent.addView(v);
    }
    @Override protected void onCreate(Bundle state){
        Ui.prepare(this);super.onCreate(state);
        db=AppDatabase.get(this);
        owner=getIntent().getLongExtra("owner",0);
        ownerName=Objects.toString(getIntent().getStringExtra("albumName"),"");
        originalRule=getIntent().getStringExtra("tree");
        returnDraft=getIntent().getBooleanExtra("returnDraft",false);
        boolean wasPrivate=state!=null&&state.getBoolean("privateVisit");
        PrivateVisit retained=wasPrivate&&getLastNonConfigurationInstance() instanceof PrivateVisit visit?visit:null;
        if(wasPrivate&&retained==null){
            state=null;
            Ui.toast(this,"图片文字查询已结束，请重新输入");
        }
        if(retained!=null){
            spec=SearchSpec.parse(retained.json());
            privateTerm=!spec.term.isEmpty();
            tab=retained.page();matchY=retained.scroll();restoredGroups=retained.groups();anchor=retained.position();
        }else if(state!=null){
            spec=SearchSpec.parse(state.getString("spec"));tab=restoredPage(state);matchY=state.getInt("matchY");restoredGroups=state.getBundle("matchGroups");
            if(state.containsKey("ids"))anchor=new PagedGrid.Position(state.getLongArray("ids"),state.getInt("at"),-1,state.getInt("y"));
        }else{
            // Search inherits display defaults but must not migrate the gallery preferences.
            var prefs=getSharedPreferences("display",0);
            String order=prefs.getString("sort","modified");
            spec.sort=switch(order){
                case "taken","takenModified","name","rating","size","path" -> order;
                default -> "modified";
            };
            spec.grouping=DisplayOptions.showGroupHeaders(prefs)?prefs.getString("dateGrouping","day"):"none";
            spec.ascending=prefs.getBoolean("sortAscending",false);
        }
        if(state==null){
            spec.parent=getIntent().getLongExtra("parentId",0);
            if(originalRule!=null&&!originalRule.isEmpty()){
                SmartRule tree=SmartRule.fromJson(originalRule);
                if(tree.error!=null){Ui.toast(this,tree.error);finish();return;}
                spec.replaceTree(tree);
            }
            long within=getIntent().getLongExtra("within",0);
            if(within>0){
                // Keep the source separate from the union of optional album filters.
                SmartRule scope=new SmartRule();
                scope.conditions.add(new SmartRule.Condition("albumRef","eq",Long.toString(within)));
                spec.advanced=scope.toJson();
            }
        }
        baseline=retained!=null?null:state==null?spec.json():state.getString("baseline");
        LinearLayout page=TagUi.column(this);page.setFitsSystemWindows(true);
        ui=new SearchStyle(this);
        LinearLayout bar=ui.row();bar.setBackgroundColor(ui.head);bar.setPadding(ui.dp(2),ui.dp(6),ui.dp(5),ui.dp(6));
        ui.icon(bar,"back",getString(R.string.live_search_back),android.graphics.Color.WHITE,this::onBackPressed);
        LinearLayout field=ui.row();field.setBackground(ui.shape(ui.field,5,ui.rule));
        field.setPadding(ui.dp(ui.narrow?3:6),0,0,0);
        if(!ui.narrow)field.addView(ui.glyph("search",ui.muted,17,31));
        input=new EditText(this);input.setSingleLine(true);input.setHint(getString(R.string.live_search_hint));
        input.setTextColor(ui.ink);input.setHintTextColor(ui.muted);input.setBackground(null);
        input.setPadding(ui.narrow?ui.dp(8):0,0,0,0);input.setTextSize(16);input.setMinHeight(ui.dp(44));
        SpannableString hint=new SpannableString(input.getHint());
        hint.setSpan(new android.text.style.RelativeSizeSpan(.875f),0,hint.length(),0);input.setHint(hint);
        input.setContentDescription(getString(R.string.live_search_hint));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(300)});
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        if(allowOcrField()){
            input.setSaveEnabled(false);
            input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            input.setImeOptions(input.getImeOptions()|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            if(Build.VERSION.SDK_INT>=30)input.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO);
        }
        field.addView(input,new LinearLayout.LayoutParams(0,-2,1));
        clear=ui.icon(field,"clear",getString(R.string.live_search_clear),ui.muted,17,42,()->input.setText(""));
        var fieldParams=new LinearLayout.LayoutParams(0,-2,1);fieldParams.setMargins(ui.dp(2),0,ui.dp(2),0);bar.addView(field,fieldParams);
        filters=ui.row();filters.setMinimumHeight(ui.dp(44));filters.setMinimumWidth(ui.dp(44));
        filters.setPadding(ui.dp(5),0,ui.dp(7),0);filters.setGravity(Gravity.CENTER);filters.setTag("filters");
        ImageView filterIcon=ui.glyph("filter",android.graphics.Color.WHITE,19,23);
        filters.addView(filterIcon);
        ThemeLayers.icon(filterIcon,ui.head);
        var config=getResources().getConfiguration();
        if(config.screenWidthDp>=360&&config.fontScale<=1.2f){
            TextView label=ui.text(getString(R.string.live_search_filter),14,android.graphics.Color.WHITE,false);
            filters.addView(label);
            Ui.themeText(label,ui.head);
        }
        badge=ui.text("",11,ui.accent,true);badge.setGravity(Gravity.CENTER);badge.setMinWidth(ui.dp(17));badge.setMinHeight(ui.dp(16));
        badge.setBackground(ui.shape(ui.bg,4,0));badge.setPadding(ui.dp(3),0,ui.dp(3),0);
        var countParams=new LinearLayout.LayoutParams(-2,-2);countParams.leftMargin=ui.dp(4);
        filters.addView(badge,countParams);bar.addView(filters);
        ActionStyle.icon(filters);
        filters.setOnClickListener(v->showFilters(null));
        filters.setTooltipText(getString(R.string.live_search_filter));
        filters.setOnLongClickListener(v->{
            if(!spec.filters.isEmpty()||!spec.fields.equals(new SearchSpec().fields)){
                spec.filters.clear();spec.fields.clear();spec.fields.addAll(new SearchSpec().fields);changed();
            }
            return true;
        });
        page.addView(bar);
        tabs=strip(page);chips=strip(page);
        shortcutsBar=new SearchWrap(this);
        shortcutsBar.setPadding(ui.dp(13),ui.dp(6),ui.dp(13),ui.dp(6));
        Ui.themeOverlay(shortcutsBar,ui.bg);
        page.addView(shortcutsBar,new LinearLayout.LayoutParams(-1,-2));
        suggestions=strip(page);
        ((HorizontalScrollView)tabs.getParent()).setFillViewport(true);
        Ui.themeOverlay((View)tabs.getParent(),ui.bg);
        tabs.setPadding(ui.dp(5),0,ui.dp(5),ui.dp(1));
        var divider=new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
                new android.graphics.drawable.ColorDrawable(ui.rule)});
        divider.setLayerHeight(0,1);divider.setLayerGravity(0,Gravity.BOTTOM|Gravity.FILL_HORIZONTAL);
        tabs.setBackground(divider);
        for(LinearLayout rail:List.of(chips,suggestions)){
            rail.setPadding(ui.dp(13),rail==chips?ui.dp(6):0,ui.dp(6),0);
            rail.setMinimumHeight(ui.dp(32));
        }
        LinearLayout actions=ui.row();actions.setMinimumHeight(ui.dp(45));
        Ui.themeOverlay(actions,ui.bg);
        status=panelText("",ui.narrow?12:13,ui.muted,false);status.setPadding(ui.dp(14),0,0,0);
        actions.addView(status,new LinearLayout.LayoutParams(0,-2,1));
        if(returnDraft){
            Button save=button(actions,"应用",this::saveQuery);
            ui.tool(save,null,true);save.setTag("saveQuery");
        }
        open=button(actions,getString(R.string.live_search_manage),()->manage(0));
        open.setTextColor(ui.accent);
        var mark=ui.drawable("select",ui.accent);mark.setBounds(0,0,ui.dp(17),ui.dp(17));
        open.setCompoundDrawables(mark,null,null,null);open.setCompoundDrawablePadding(ui.dp(5));
        Ui.themeText(open,ui.bg);
        more=ui.icon(actions,"more",getString(R.string.live_search_more),ui.ink,this::menu);
        ThemeLayers.icon(more,ui.bg);
        page.addView(actions);
        scroll=new ScrollView(this);list=TagUi.column(this);scroll.addView(list);
        Ui.themeOverlay(list,ui.bg);
        page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        grid=new MediaRecyclerView(this);adapter=new MediaAdapter(this);grid.setMediaAdapter(adapter);
        grid.setMediaColumns(MediaRecyclerView.adaptiveColumns(this,getSharedPreferences("display",0).getInt("columns",3)));
        grid.recyclerAdapter().setShowInlineStackOutline(DisplayOptions.showInlineStackOutline(this));
        page.addView(grid,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(page);
        // Redispatching IME insets changes the foreground, not the wallpaper drawable.
        Ui.pageChrome(this,getWindow(),page,ui.bg);
        pager=new PagedGrid(this,grid,adapter,count->{
            if(!pager.ready()||stopped)return;
            ready=true;
            inlineStacks=pager.isInlineExpandAll();
            spec.fold=pager.query.foldStacks;
            if(tab==MATCH){matches();return;}
            if(tab!=0)return;
            status.setText(resultStatus());
            open.setEnabled(count>0&&opening==null&&canManage());
            grid.setVisibility(View.VISIBLE);
            showSourceHints();
            if(lastViewed>0){pager.returnToImage(lastViewed);lastViewed=0;}
            if(pendingPick>0){
                long id=pendingPick;
                String revision=pendingRevision;
                clearPick();
                if(Objects.equals(revision,pager.searchRevision())&&pager.hasSearchId(id))manage(id);
                else Ui.toast(this,"匹配范围已变化，请重新选择");
            }
        });
        pager.searchProgress=text->{if(tab==0||tab==MATCH)status.setText(text);};
        pager.deferSearchIndex=resume->{
            if(stopped)return;
            if(ready||pendingPick>0){resume.run();return;}
            deferredIndex=resume;
            handler.postDelayed(resumeIndex,96);
        };
        pager.firstSearchPage=pageItems->{
            if(stopped||ready||tab>1||spec.ocrSearch())return;
            adapter.setItems(pageItems);grid.setVisibility(View.VISIBLE);
            if(pendingPick==0)status.setText("前 "+pageItems.size()+" 项 · 可点按预览");
        };
        pager.onLoadError(error->{clearPick();grid.setVisibility(View.GONE);ready=false;open.setEnabled(false);
            if(error instanceof FeatureIndex.Updating){
                status.setText(error.getMessage());scheduleFeatureRefresh();return;
            }
            status.setText((spec.specialSearch()?"":error instanceof IllegalArgumentException?"条件失效 · ":"查询失败 · ")+SidecarManager.message(error));});
        status.setOnClickListener(v->{
            if(ocrNew&&spec.ocrSearch()&&ready){anchor=pager.position();changed();dispatch();}
            else if(tab==MATCH&&ready&&summary==null){changed();dispatch();}
            else if(!ready&&pager.firstSearchRevision!=null)resumeIndex();
            else if(!ready){changed();dispatch();}
        });
        grid.setOnMediaClickListener(pos->openResult(pos,false));
        grid.setSelectOnLongPress(false);
        grid.setOnMediaLongClickListener(pos->openResult(pos,true));
        grid.addOnScrollListener(new RecyclerView.OnScrollListener(){
            @Override public void onScrollStateChanged(RecyclerView view,int state){
                if(state==RecyclerView.SCROLL_STATE_DRAGGING){scrolled=true;resumeIndex();MediaBrowseUi.hideSearchKeyboard(input);}
            }
        });
        focus=state==null&&!spec.active();
        input.setText(spec.term);input.setSelection(input.length());
        input.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable text){
                if(!binding){spec.term=text.toString();anchor=null;changed(true);}
            }
        });
        input.setOnEditorActionListener((v,id,event)->{
            if(composing())return true;
            MediaBrowseUi.hideSearchKeyboard(input);
            handler.removeCallbacks(dispatch);dispatch();record();return true;
        });
        inlineStacks=(retained!=null?retained.inline():state!=null&&state.getBoolean("inline"))&&spec.fold;
        changed();
        loadHistory();
        if(state!=null&&state.containsKey("albumForm"))saveAs(state.getBundle("albumForm"));
        if(retained!=null&&retained.filters()!=null)
            panel=new SearchFilters(this,spec,null,retained.filters());
        else if(state!=null&&state.containsKey("sheet"))
            panel=new SearchFilters(this,spec,null,state.getBundle("sheet"));
    }
    private void loadHistory(){hints.execute(readHistory);}
    private final Runnable readHistory=()->{
            SearchHistory loaded=new SearchHistory(getApplicationContext());
            Map<Long,String> names=new LinkedHashMap<>();
            if(!HiddenPrefs.showHiddenInApp())for(long id:SearchHistory.pinnedAlbums(this)){
                Models.Album album=AlbumRules.definition(db,id);
                names.put(id,album!=null&&album.smart?album.name:null);
            }
            boolean origins=OriginStore.config(db.getReadableDatabase()).enabled;
            String rev=BrowseIndexCache.revision(db);
            runOnUiThread(()->{
                if(isDestroyed()||isFinishing())return;
                if(initialRevision==null&&!returnDraft){initialRevision=rev;setResult(RESULT_OK,new Intent().putExtra("revision",rev));}
                history=loaded;pinned=names;updateOrigins(origins);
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
        deferredIndex=null;clearPick();
        if(signal!=null)signal.cancel();
        if(opening!=null)opening.cancel();
        opening=null;
        if(panel!=null)panel.stopLookup();
        hints.getQueue().removeIf(r->r!=readHistory);grid.stopScroll();pager.cancelSearch();
    }
    void apply(SearchSpec next){
        if(!next.fold||next!=spec)inlineStacks=false;
        spec=next;tab=0;anchor=null;
        binding=true;
        if(!input.getText().toString().equals(next.term)){input.setText(next.term);input.setSelection(input.length());}
        binding=false;changed();dispatch();
    }
    private void changed(){changed(false);}
    private void changed(boolean textOnly){
        PerformanceBudget.interaction();
        boolean protectedBefore=privateTerm;
        privateTerm=!spec.term.isEmpty()&&(privateTerm||spec.hasOcr());
        if(privateSearch())getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else if(protectedBefore||allowOcrField()&&!textOnly)refreshScreenProtection();
        ocrNew=false;
        if(evidence!=null)evidence.release();
        evidence=null;summary=null;pages.clear();offsets.clear();expanded.clear();full.clear();
        loadingGroups.clear();
        if(textOnly){matchY=0;restoredGroups=null;}
        cancel();signal=new CancellationSignal();viewerToken=null;
        ready=false;dispatched=false;scrolled=false;suggested=false;
        SearchDraft.normalize(spec);
        boolean active=spec.active();
        if(!active){tab=0;editing=null;spec.legacy=false;}
        if(returnDraft)status.setContentDescription("只修改智能相册草稿");
        clear.setVisibility(spec.term.isEmpty()?View.GONE:View.VISIBLE);
        open.setEnabled(false);
        ((View)status.getParent()).setVisibility(active?View.VISIBLE:View.GONE);
        open.setVisibility(tab<=1?View.VISIBLE:View.GONE);
        grid.setVisibility(View.GONE);
        scroll.setVisibility(!active||tab>1?View.VISIBLE:View.GONE);
        suggestions.removeAllViews();list.removeAllViews();
        // Editing only the keyword must not rebuild or move the horizontal filter controls.
        showStrip(suggestions,false);
        if(!textOnly||active!=(tabs.getChildCount()>0)||!spec.advanced.isEmpty()&&chips.getChildCount()==0)controls();
        if(!active){home();return;}
        status.setText(getString(R.string.live_search_loading));
        if(!stopped)handler.postDelayed(dispatch,180);
    }
    private void controls(){
        Set<String> items=SearchDraft.items(spec);
        int count=items.size()+(spec.advanced.isEmpty()?0:1);
        badge.setText(ui.number(count));badge.setVisibility(count==0?View.GONE:View.VISIBLE);
        shortcutsBar.removeAllViews();
        if(spec.legacy)ui.tool(button(shortcutsBar,"旧范围 · 切换新版",this::switchVersion),null,true);
        else ui.tool(button(shortcutsBar,getString(R.string.sf_tag),this::tags),"tag",false);
        ui.tool(button(shortcutsBar,getString(R.string.studio_scope),()->showFilters(SearchDraft.SCOPE)),null,false);
        ui.tool(button(shortcutsBar,getString(R.string.sf_score),()->showFilters(SearchDraft.COMMON)),null,items.contains("rating"));
        ui.tool(button(shortcutsBar,getString(R.string.sf_stack),()->showFilters(SearchDraft.COMMON)),null,items.contains("stack"));
        ui.tool(button(shortcutsBar,getString(R.string.studio_rules),this::advanced),"fields",!spec.advanced.isEmpty());
        for(int i=0;i<shortcutsBar.getChildCount();i++){
            View shortcut=shortcutsBar.getChildAt(i);
            if(shortcut instanceof Button b&&!b.isSelected())Ui.themeText(b,ui.bg);
        }
        filters.setContentDescription(getString(R.string.live_search_filter)+" "+count+" · "+getString(R.string.sf_reset_hint));
        tabs.removeAllViews();chips.removeAllViews();
        showStrip(tabs,spec.active());showStrip(chips,count>0);
        if(!spec.advanced.isEmpty()){
            LinearLayout pair=ui.pill(chips,true,false);
            SmartRule tree=SmartRule.fromJson(spec.advanced);
            String caption=tree.conditions.size()+tree.groups.size()+" 项 · 组合条件";
            if(tree.conditions.size()==1&&tree.groups.isEmpty()&&!tree.not)
                caption=SmartRule.fieldLabel(tree.conditions.get(0).field)+" · "+SmartRule.opLabel(tree.conditions.get(0).op);
            if(tree.conditions.size()==1&&tree.groups.isEmpty()&&!tree.not&&"albumRef".equals(tree.conditions.get(0).field)
                    &&tree.conditions.get(0).value.equals(Long.toString(getIntent().getLongExtra("within",0))))caption="相册内 · "+ownerName;
            boolean tagOnly=tree.conditions.size()==1&&tree.groups.isEmpty()&&!tree.not&&SmartTagRules.matches(tree.conditions.get(0));
            Button chip=ui.split(pair,caption,null,true,false,tagOnly?this::tags:this::advanced);
            chip.setTextColor(ui.accent);
            if(tagOnly){
                int token=generation;
                var c=tree.conditions.get(0);
                TaskUi.interactionWorker.execute(()->{
                    String label=SmartTagRules.label(db,c.value);
                    runOnUiThread(()->{
                        if(valid(token)&&chip.getParent()!=null){
                            chip.setSingleLine();chip.setMaxWidth(ui.dp(252));chip.setEllipsize(TextUtils.TruncateAt.END);
                            chip.setText(SmartRule.opLabel(c.op)+" · "+label);
                        }
                    });
                });
            }
            ui.pillIcon(pair,"close","移除组合条件",ui.accent,()->TagUi.confirm(this,"移除组合条件？","将从当前草稿移除整个组合。",()->{spec.advanced="";changed();}));
        }
        if(!items.isEmpty()){
            SearchDraft draft=new SearchDraft(spec);
            for(String key:items){
                String label=ui.label(draft,key);
                LinearLayout pair=ui.pill(chips,true,false);
                ui.split(pair,label,null,true,false,()->{
                    if(key.startsWith("tag:")||key.startsWith("exclude:")){
                        String other=(key.startsWith("tag:")?"exclude:":"tag:")+key.split(":")[1];
                        spec.filters.put(other,spec.filters.remove(key));changed();
                    }else showFilters(SearchDraft.group(key));
                }).setTextColor(ui.accent);
                ui.pillIcon(pair,"close",getString(R.string.live_search_remove)+label,ui.accent,()->{
                    SearchDraft.remove(spec,key);changed();
                }).setTag("remove:"+key);
            }
        }
        if(!spec.active())return;
        String[] names=getString(R.string.live_search_tabs).split("[|]");
        for(int i=0;i<names.length;i++){
            int target=PAGE_CODES[i];
            Button b=button(tabs,names[i],()->switchPage(target));b.setTag("page:"+PAGE_KEYS[i]);
            ActionStyle.icon(b);
            b.setPadding(ui.dp(2),0,ui.dp(2),0);b.setTextSize(ui.narrow?13:14);
            b.setMinHeight(ui.dp(45));b.setMinimumHeight(ui.dp(45));b.setMinWidth(ui.dp(48));
            b.setSingleLine();
            // At larger text scales keep each label intact and let the tab strip scroll.
            b.setLayoutParams(new LinearLayout.LayoutParams(ui.large?-2:0,-2,1));
            b.setSelected(tab==target);b.setTextColor(tab==target?ui.accent:ui.muted);
            b.setTypeface(tab==target?android.graphics.Typeface.DEFAULT_BOLD:android.graphics.Typeface.DEFAULT);
            if(tab==target){
                var underline=new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
                        ui.shape(ui.accent,2,0)});
                underline.setLayerSize(0,ui.dp(25),ui.dp(3));underline.setLayerGravity(0,Gravity.CENTER_HORIZONTAL|Gravity.BOTTOM);
                b.setBackground(underline);
            }
            Ui.themeText(b,ui.bg);
        }
    }
    private void dispatch(){
        if(!spec.active()||dispatched||stopped)return;
        if(composing()){handler.removeCallbacks(dispatch);handler.postDelayed(dispatch,90);return;}
        dispatched=true;
        suggest();
        if(tab==0||tab==MATCH){pager.load(spec.query(),anchor,inlineStacks&&spec.fold);anchor=null;}
    }
    private void suggest(){
        if(suggested||tab==MATCH||tab==0&&(scrolled||spec.term.trim().isEmpty()))return;
        suggested=true;
        int n=generation,category=tab;
        CancellationSignal token=signal;
        SearchSpec request=SearchSpec.parse(spec.json());
        hints.execute(()->{
            try{
                String revision=BrowseIndexCache.revision(db);
                var lookup=new SearchCandidates(db,request,token,category==0?4:80);
                var hits=category==0?lookup.initialHints(request.fields):lookup.get(category,request.fields);
                if(!revision.equals(BrowseIndexCache.revision(db)))return;
                runOnUiThread(()->{
                    if(!valid(n)||category==0&&scrolled)return;
                    if(category>1)status.setText(hits.isEmpty()?(category==5?"没有匹配的标签组或来源":
                            getString(R.string.live_search_no_hits)):"候选 "+hits.size());
                    for(var hit:hits)showHit(hit);
                    if(lookup.hasSmartHints())deferSmartHints(lookup,n,revision);
                });
            }catch(Exception ex){runOnUiThread(()->{if(valid(n)&&category>1)status.setText(SidecarManager.message(ex));});}
        });
    }
    private void deferSmartHints(SearchCandidates lookup,int request,String revision){
        handler.postDelayed(()->{
            if(!valid(request)||tab!=0||scrolled||pendingPick>0||opening!=null)return;
            hints.execute(()->{
                try{
                    if(!revision.equals(BrowseIndexCache.revision(db)))return;
                    var hits=lookup.checkedSmartHints();
                    if(!revision.equals(BrowseIndexCache.revision(db)))return;
                    runOnUiThread(()->{
                        if(valid(request)&&tab==0&&!scrolled)for(var hit:hits)showHit(hit);
                    });
                }catch(Exception ignored){/* Optional hints never block the image results. */}
            });
        },180);
    }
    private void showHit(SearchCandidates.Hit hit){
        LinearLayout row=tab==0?ui.pill(suggestions):ui.row();
        if(tab!=0)list.addView(row);else showStrip(suggestions,true);
        Runnable visit=()->{
            if(hit.gallery()==null){add(hit);return;}
            record();startActivity(new Intent(this,GalleryActivity.class).putExtra("title",hit.label()).putExtra("query",hit.gallery().json()));
        };
        String glyph=hit.key().startsWith("album:")?"collection":hit.key().startsWith("folder:")?"folder":"tag";
        if(tab==0)ui.split(row,hit.label(),glyph,false,false,visit);
        else{
            row.addView(ui.glyph(glyph,ui.accent));
            Button label=button(row,hit.label(),visit);
            label.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
            Ui.themeText(label,ui.bg);
        }
        if(tab==0)ui.pillIcon(row,"add",getString(R.string.live_search_add)+hit.label(),ui.accent,()->add(hit));
        else ThemeLayers.icon(ui.icon(row,"add",getString(R.string.live_search_add)+hit.label(),ui.accent,()->add(hit)),ui.bg);
    }
    private void showSourceHints(){
        if(tab!=0||!ready||scrolled||stopped||!spec.specialSearch())return;
        FeatureSearch f=pager.query.feature;
        if(f==null)return;
        if(spec.modelSearch()&&f.modelCount()>0)
            sourceHint("hint:model","模型 · "+spec.term.trim()+" "+ui.number(f.modelCount()),this::openModelMatches);
        if(!spec.ocrSearch())return;
        if(f.ocrMissing())sourceHint("hint:ocr","去识别图片文字",()->OcrEntry.tasks(this));
        else if(f.ocrCount()>0)
            sourceHint("hint:ocr","图片内文字 · 已核实命中 "+ui.number(f.ocrCount()),()->{
                matchY=0;switchPage(MATCH);
            });
    }
    private void sourceHint(String tag,String label,Runnable action){
        if(suggestions.findViewWithTag(tag)!=null)return;
        LinearLayout row=ui.pill(suggestions,true,false);
        row.setTag(tag);
        if(suggestions.getChildCount()>1){
            suggestions.removeView(row);
            suggestions.addView(row,0);
        }
        Button b=ui.action(row,label,action);
        b.setContentDescription(label);
        b.setTextSize(13);b.setMinWidth(0);b.setMinimumWidth(0);
        b.setSingleLine();b.setEllipsize(TextUtils.TruncateAt.END);
        b.setMaxWidth(ui.dp("hint:ocr".equals(tag)?254:190));b.setTextColor(ui.accent);
        b.setPadding(ui.dp(10),0,ui.dp(10),0);
        ActionStyle.compactSize(b,0,32);
        showStrip(suggestions,true);
    }
    private void openModelMatches(){
        matchY=0;
        expanded.add(GlobalSearch.Category.MODEL_FEATURES);
        switchPage(MATCH);
    }
    private void add(SearchCandidates.Hit hit){
        spec.filters.put(hit.key(),hit.label());spec.term="";apply(spec);MediaBrowseUi.focusSearch(input);
    }
    void choose(SearchSpec draft,String keyword,int kind,CancellationSignal token,
                Consumer<List<SearchCandidates.Hit>> done,Consumer<String> failed){
        SearchSpec query=SearchSpec.parse(draft.json());query.term=keyword;
        // A second choice broadens its own dimension but preserves the other restrictions.
        if(kind==3)query.filters.keySet().removeIf(k->k.startsWith("album:"));
        if(kind==4)query.filters.keySet().removeIf(k->k.startsWith("folder:")||k.equals("children"));
        if(kind==5)query.filters.keySet().removeIf(k->k.startsWith("origin:"));
        if(kind==2&&query.filters.containsKey("any"))query.filters.keySet().removeIf(k->k.startsWith("tag:")||k.equals("any"));
        if(kind==5){query.fields.clear();query.fields.add(GlobalSearch.Category.STATUS);}
        else query.fields.addAll(new SearchSpec().fields);
        hints.execute(()->{
            try{
                token.throwIfCanceled();
                String revision=BrowseIndexCache.revision(db);
                var found=new SearchCandidates(db,query,token,80).get(kind,query.fields);
                if(!revision.equals(BrowseIndexCache.revision(db)))return;
                runOnUiThread(()->{if(!token.isCanceled()&&!stopped&&!isDestroyed())done.accept(found);});
            }catch(Exception error){
                runOnUiThread(()->{if(!token.isCanceled()&&!stopped&&!isDestroyed())failed.accept(SidecarManager.message(error));});
            }
        });
    }
    private void record(){if(history!=null&&!privateSearch())history.record(spec);}
    private LinearLayout section(int label){
        LinearLayout row=ui.row();row.setMinimumHeight(ui.dp(40));list.addView(row);
        TextView heading=panelText(getString(label),15,ui.ink,true);
        heading.setAccessibilityHeading(true);
        row.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        return row;
    }
    private void historyMenu(View anchor){
        PopupMenu menu=new PopupMenu(this,anchor);
        menu.getMenu().add(getString(R.string.live_search_history)).setCheckable(true).setChecked(history.enabled)
                .setOnMenuItemClickListener(item->{history.enabled=!history.enabled;history.persist();home();return true;});
        if(!history.recent.isEmpty())menu.getMenu().add(getString(R.string.live_search_clear_recent))
                .setOnMenuItemClickListener(item->{history.recent.clear();history.persist();home();return true;});
        menu.show();
    }
    private String shortcutLabel(String key){
        return switch(key){
            case "收藏"->ui.title("favorite");case "无标签"->ui.title("untagged");
            case "五星"->getString(R.string.sf_shortcut_five);case "未评分"->ui.rating("0");
            case "已堆叠"->ui.title("stacked");default->ui.title("landscape");
        };
    }
    private void home(){
        list.removeAllViews();
        scroll.scrollTo(0,0);
        if(history==null)return;
        boolean normal=!HiddenPrefs.showHiddenInApp();
        list.setPadding(ui.side,ui.dp(7),ui.side,ui.dp(20));
        if(normal){
            LinearLayout recentTitle=section(R.string.live_search_recent);
            if(history.recent.isEmpty()){
                TextView state=panelText(getString(history.enabled?R.string.studio_empty:R.string.studio_paused),12,ui.muted,false);
                state.setMaxLines(2);
                recentTitle.addView(state);
            }
            ThemeLayers.icon(ui.icon(recentTitle,"moreHorizontal",getString(R.string.live_search_history),ui.ink,19,48,()->historyMenu(recentTitle)),ui.bg);
            if(!history.recent.isEmpty()){
                LinearLayout recentRow=new SearchWrap(this);
                list.addView(recentRow);
                for(var entry:history.recent.subList(0,Math.min(6,history.recent.size()))){
                    LinearLayout row=ui.pill(recentRow,false,true);
                    SearchSpec recent=SearchSpec.parse(entry.query());
                    String title=ui.summary(recent);
                    ui.split(row,title,null,false,true,()->apply(recent));
                    ui.pillIcon(row,"close",getString(R.string.live_search_remove)+title,ui.muted,()->{
                        history.recent.remove(entry);history.persist();home();
                    });
                }
            }
            if(!history.recent.isEmpty())list.addView(new View(this),new LinearLayout.LayoutParams(-1,ui.dp(10)));
        }
        LinearLayout header=section(R.string.live_search_shortcuts);
        SearchWrap shortcuts=new SearchWrap(this);
        shortcuts.setTag("shortcuts");list.addView(shortcuts);
        for(String key:history.quick){
            String glyph=switch(key){
                case "收藏"->"heart";case "无标签"->"tag";case "五星"->"starOutline";
                case "未评分"->"unrated";case "已堆叠"->"stack";default->"wide";
            };
            LinearLayout item=ui.row();item.setMinimumHeight(ui.dp(30));
            ui.surface(item,ui.bg,2,ui.outline);
            item.setPadding(ui.dp(8),ui.dp(3),ui.dp(9),ui.dp(3));
            item.addView(ui.glyph(glyph,ui.accent,16,16));
            String label=shortcutLabel(key);
            TextView text=ui.text(label,13,ui.ink,false);text.setPadding(ui.dp(5),0,0,0);
            item.addView(text);item.setContentDescription(label);
            shortcuts.addView(item,new LinearLayout.LayoutParams(-2,-2));
            item.setOnClickListener(v->{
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
        }
        Button edit=button(header,getString(R.string.sf_edit),()->{
            List<String> next=new ArrayList<>(history.quick);
            boolean[] checked=new boolean[SearchHistory.shortcuts.size()];
            for(int i=0;i<checked.length;i++)checked[i]=next.contains(SearchHistory.shortcuts.get(i));
            new GalleryDialogBuilder(this).setTitle(R.string.sf_order).setMultiChoiceItems(SearchHistory.shortcuts.stream().map(this::shortcutLabel).toArray(String[]::new),checked,
                    (d,i,on)->{String key=SearchHistory.shortcuts.get(i);if(on)next.add(key);else next.remove(key);})
                    .setPositiveButton(R.string.live_search_apply,(d,i)->{history.quick.clear();history.quick.addAll(next);history.persist();home();})
                    .setNegativeButton(getString(R.string.live_search_cancel),null).show();
        });
        edit.setTextColor(ui.accent);
        Ui.themeText(edit,ui.bg);
        if(normal&&!pinned.isEmpty()&&!returnDraft){
            TextView title=panelText("置顶智能相册",16,ui.ink,true);
            title.setPadding(0,ui.dp(16),0,ui.dp(6));list.addView(title);
            for(var entry:pinned.entrySet()){
                long id=entry.getKey();String name=entry.getValue();
                LinearLayout row=ui.row();list.addView(row);
                row.addView(ui.glyph("pin",ui.accent));
                TextView label=panelText(name==null?"相册已删除":name,14,ui.ink,false);
                label.setPadding(ui.dp(6),ui.dp(12),0,ui.dp(12));row.addView(label,new LinearLayout.LayoutParams(0,-2,1));
                label.setOnClickListener(v->{
                    if(name!=null)startActivity(new Intent(this,GalleryActivity.class).putExtra("mode","smart")
                            .putExtra("id",id).putExtra("title",name));
                });
                ThemeLayers.icon(ui.icon(row,"close","取消置顶",ui.muted,()->{SearchHistory.pin(this,id,false);loadHistory();}),ui.bg);
            }
        }
        if(!normal||history.saved.isEmpty())return;
        list.addView(new View(this),new LinearLayout.LayoutParams(-1,ui.dp(18)));
        section(R.string.live_search_saved);
        boolean first=true;
        for(var entry:history.saved){
            if(!first)ui.line(list,0);first=false;
            LinearLayout row=ui.row();list.addView(row);
            ImageView glyph=ui.glyph(entry.pinned()?"pin":"bookmark",ui.accent,19,36);
            glyph.setBackground(ui.shape(ui.tint,11,0));row.addView(glyph);
            LinearLayout info=TagUi.column(this);info.setPadding(ui.dp(12),ui.dp(5),0,ui.dp(5));
            info.addView(panelText(entry.name(),14,ui.ink,false));
            String summary;
            try{SearchSpec saved=SearchSpec.parse(entry.query());summary=(saved.legacy?"兼容搜索 · ":"")+ui.summary(saved);}
            catch(RuntimeException invalid){summary="条件已损坏 · 点按修复";}
            TextView subtitle=panelText(summary,12,ui.muted,false);
            subtitle.setPadding(0,ui.dp(3),0,0);info.addView(subtitle);
            info.setMinimumHeight(ui.dp(55));info.setGravity(Gravity.CENTER_VERTICAL);
            info.setOnClickListener(v->openSaved(entry));
            glyph.setOnClickListener(v->info.performClick());
            row.addView(info,new LinearLayout.LayoutParams(0,-2,1));
            ImageButton menu=ui.icon(row,"moreHorizontal",getString(R.string.live_search_manage)+" "+entry.name(),ui.ink,19,40,
                    ()->new GalleryDialogBuilder(this).setItems(new String[]{"改名","编辑",entry.pinned()?"取消置顶":"置顶","删除"},(d,i)->{
                if(i==0){name(entry.name(),value->{history.saved.set(history.saved.indexOf(entry),entry.update(value,entry.query(),entry.pinned()));history.persist();home();});return;}
                if(i==1){editing=entry;openSaved(entry);return;}
                if(i==2)history.saved.set(history.saved.indexOf(entry),entry.update(entry.name(),entry.query(),!entry.pinned()));
                else history.saved.remove(entry);
                history.persist();home();
            }).show());
            ThemeLayers.icon(menu,ui.bg);
        }
    }
    private void name(String initial,Consumer<String> save){
        EditText text=new EditText(this);text.setSingleLine();text.setText(initial);text.setHint("名称");
        new GalleryDialogBuilder(this).setView(text).setPositiveButton("保存",(d,i)->{
            String name=text.getText().toString().trim();
            if(!name.isEmpty())save.accept(name);else Ui.toast(this,"请填写名称");
        }).setNegativeButton(getString(R.string.live_search_cancel),null).show();
    }
    private void openSaved(SearchHistory.Entry entry){
        try{apply(SearchSpec.parse(entry.query()));}
        catch(RuntimeException invalid){
            EditText raw=new EditText(this);raw.setText(entry.query());raw.setMaxLines(8);
            AlertDialog dialog=new GalleryDialogBuilder(this).setTitle("修复旧搜索").setView(raw)
                    .setNegativeButton("取消",null).setPositiveButton("验证并打开",null).show();
            dialog.getButton(-1).setOnClickListener(v->{
                try{SearchSpec repaired=SearchSpec.parse(raw.getText().toString());editing=entry;apply(repaired);dialog.dismiss();}
                catch(RuntimeException failure){raw.setError(failure.getMessage());}
            });
        }
    }
    private void tags(){
        int token=generation;
        SmartRule current=spec.advanced.isEmpty()?new SmartRule():SmartRule.fromJson(spec.advanced);
        SmartRule.Condition selected=current.groups.isEmpty()&&current.conditions.size()==1&&!current.not
                &&SmartTagRules.matches(current.conditions.get(0))?current.conditions.get(0):null;
        QueryTagPicker.show(this,db,selected==null?"":selected.value,selected==null?"allTags":selected.op,()->valid(token),(op,names)->{
            if(spec.legacy){switchVersion();return;}
            SmartRule tree=spec.advanced.isEmpty()?new SmartRule():SmartRule.fromJson(spec.advanced);
            if(tree.error!=null){Ui.toast(this,tree.error);return;}
            if(selected!=null){tree.conditions.clear();tree.match="all";}
            if(tree.not||!"all".equals(tree.match)){
                SmartRule wrapped=new SmartRule();wrapped.parentOnly=tree.parentOnly;
                wrapped.groups.add(AlbumRules.group(tree));tree=wrapped;
            }
            tree.conditions.add(new SmartRule.Condition("tag",op,SmartTagRules.value(names.keySet())));
            spec.advanced=tree.toJson();apply(spec);
        },dialog->{});
    }
    private void switchVersion(){
        TagUi.confirm(this,"切换到新版查询？","仅搜索在线图库。相册名与标签组名只显示候选，点选后才限制范围。固定日期不变，原记录保留。",()->{
            spec.legacy=false;editing=null;apply(spec);
        });
    }
    private boolean canConvert(){
        if(privateSearch()){
            String message=spec.hasOcr()?"图片内文字只用于实时搜索，不能保存或编辑组合条件":"请先清空图片文字关键词，再编辑或保存";
            if(spec.active())status.setText(message);else Ui.toast(this,message);
            return false;
        }
        if(!spec.modelSearch())return true;
        status.setText(SearchSpec.LIVE_ONLY);
        return false;
    }
    private void advanced(){
        if(!canConvert())return;
        if(spec.legacy){switchVersion();return;}
        if(!spec.active()){editTree("");return;}
        SearchSpec snapshot=SearchSpec.parse(spec.json());
        runAction(cancel->{
            String json=snapshot.rule(db,true).toJson();
            return ()->editTree(json);
        });
    }
    private void editTree(String json){
        startActivityForResult(new Intent(this,SmartAlbumActivity.class).putExtra("editTree",json)
                .putExtra("parentId",spec.parent).putExtra("owner",owner),55);
    }
    private void saveQuery(){
        if(!canConvert())return;
        if(spec.legacy){switchVersion();return;}
        if(!spec.active()||HiddenPrefs.showHiddenInApp()){Ui.toast(this,"请先选择可保存的条件");return;}
        if(returnDraft){writeQuery("",spec.parent);return;}
        if(owner==0){saveAs();return;}
        new GalleryDialogBuilder(this).setTitle(ownerName).setItems(new String[]{"更新当前智能相册","另存为智能相册","放弃更改"},
                (d,i)->{if(i==0)writeQuery(ownerName,spec.parent);else if(i==1)saveAs();else finish();}).show();
    }
    private void saveAs(){saveAs(null);}
    private void saveAs(Bundle restored){
        String initial=spec.term.trim().isEmpty()?ownerName:spec.term.trim();
        albumForm=new AlbumForm(this,db,spec,initial,restored,(id,name)->{
            record();setResult(RESULT_CANCELED);
            sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));
            new GalleryDialogBuilder(this).setTitle("已创建「"+name+"」").setNegativeButton("继续搜索",null)
                    .setPositiveButton("打开相册",(dialog,index)->startActivity(new Intent(this,GalleryActivity.class)
                            .putExtra("mode","smart").putExtra("id",id).putExtra("title",name))).show();
        });
    }
    private void writeQuery(String name,long parent){
        SearchSpec snapshot=SearchSpec.parse(spec.json());
        runAction(TaskUi.interactionWorker,cancel->{
            SmartRule tree=snapshot.rule(db,true);
            if(returnDraft)return ()->{setResult(RESULT_OK,new Intent().putExtra("tree",tree.toJson()));finish();};
            QueryDefinition.save(db,tree,name,parent>0?Long.valueOf(parent):null,owner,originalRule,cancel);
            return ()->{
                record();setResult(RESULT_CANCELED);
                sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));
                Ui.toast(this,"已更新 "+name);finish();
            };
        });
    }
    private void menu(){
        PopupMenu popup=new PopupMenu(this,more);
        Menu items=popup.getMenu();
        items.setGroupDividerEnabled(true);
        items.add(1,1,1,R.string.sf_display).setOnMenuItemClickListener(item->{
            showFilters(SearchDraft.DISPLAY);return true;
        });
        if(ready&&tab<=1&&pager.stackActionsReady()){
            int request=generation;
            MediaBrowseUi.stackMenu(items,pager,action->{
                if(!valid(request)||!ready||tab>1||!pager.stackActionsReady())return;
                viewerToken=null;
                action.run();
            });
        }else{
            items.add(4,94,5,ready?"无可展开的堆叠":"等待图片结果").setEnabled(false);
        }
        items.add(2,3,11,"组合条件").setOnMenuItemClickListener(item->{advanced();return true;});
        items.add(3,4,20,returnDraft?"应用到相册草稿":"保存为智能相册")
                .setOnMenuItemClickListener(item->{saveQuery();return true;});
        if(editing!=null&&!privateSearch())items.add(3,5,21,"更新旧搜索").setOnMenuItemClickListener(item->{
            name(editing.name(),value->{
                history.save(editing,value,spec);editing=null;Ui.toast(this,"已更新旧搜索");
            });
            return true;
        });
        popup.show();
    }
    private void switchPage(int target){
        if(tab==target||opening!=null)return;
        if(tab==MATCH)matchY=scroll.getScrollY();
        boolean reuse=dispatched&&(tab==0||tab==MATCH)&&(target==0||target==MATCH);
        tab=target;
        clearPick();loadingGroups.clear();
        if(!reuse&&(!ready||!dispatched)){changed();dispatch();return;}
        ++generation;
        if(signal!=null)signal.cancel();
        signal=new CancellationSignal();suggested=false;
        suggestions.removeAllViews();showStrip(suggestions,false);list.removeAllViews();
        controls();
        scroll.setVisibility(tab==0?View.GONE:View.VISIBLE);
        grid.setVisibility(tab==0&&ready?View.VISIBLE:View.GONE);
        open.setVisibility(tab==0?View.VISIBLE:View.GONE);
        status.setText(tab==0&&ready?resultStatus():"正在查找…");
        open.setEnabled(ready&&pager.total>0&&canManage());
        if(!ready)resumeIndex();
        if(tab==0&&ready&&lastViewed>0){pager.returnToImage(lastViewed);lastViewed=0;}
        if(tab==MATCH)matches();
        else{scroll.scrollTo(0,0);showSourceHints();suggest();}
    }

    private SearchEvidence evidence(){
        if(evidence==null)evidence=new SearchEvidence(db,spec,pager.searchRevision(),pager.query.feature,pager.rawSearchCount());
        return evidence;
    }

    private void matches(){
        if(!ready||tab!=MATCH||stopped)return;
        if(summary!=null){renderMatches();return;}
        if(reportGeneration==generation)return;
        reportGeneration=generation;
        var request=evidence();
        int n=generation;
        var stop=signal;
        status.setText(getString(R.string.live_search_counting,resultStatus()));
        list.removeAllViews();
        reportWorker.execute(()->{
            try{
                var data=request.summary(stop,row->runOnUiThread(()->{
                    if(!valid(n)||tab!=MATCH)return;
                    if(list.getChildCount()==0)section("命中依据");
                    resultRow(row,false,false);
                }));
                runOnUiThread(()->{
                    if(!valid(n)||tab!=MATCH)return;
                    summary=data;
                    for(var row:data.rows()){
                        var f=row.field();
                        if(restoredGroups==null?(f==GlobalSearch.Category.TAGS||f==GlobalSearch.Category.MODEL_FEATURES):
                                restoredGroups.containsKey(f.name()))expanded.add(f);
                    }
                    if(restoredGroups!=null&&restoredGroups.containsKey("distribution")&&pager.rawSearchCount()>0)expanded.add(null);
                    for(var f:expanded){
                        int saved=restoredGroups==null?-1:restoredGroups.getInt(f==null?"distribution":f.name(),-1);
                        if(saved>=0){full.add(f);offsets.put(f,saved);}
                    }
                    restoredGroups=null;
                    renderMatches();
                });
            }catch(Exception ex){reportError(n,ex);}
        });
    }

    private void reportError(int n,Exception ex){
        runOnUiThread(()->{
            if(!valid(n)||tab!=MATCH)return;
            list.removeAllViews();summary=null;
            status.setText(getString(R.string.live_search_retry,SidecarManager.message(ex)));
            stopReport();
        });
    }
    private void stopReport(){
        if(opening!=null){opening.cancel();opening=null;}
        if(signal!=null)signal.cancel();
        ++generation;
        loadingGroups.clear();
    }
    private void section(String title){
        var t=panelText(title,13,ui.muted,true);
        t.setPadding(ui.side,ui.dp(13),ui.side,ui.dp(5));list.addView(t);
    }
    private void renderMatches(){
        list.removeAllViews();
        status.setText(resultStatus());
        if(spec.term.trim().isEmpty())section("按筛选条件得到结果");
        else if(!summary.rows().isEmpty())section(summary.overlap()?"命中依据 · 同一媒体可命中多项":"命中依据");
        for(var row:summary.rows()){
            var f=row.field();
            boolean expand=f==GlobalSearch.Category.TAGS||f==GlobalSearch.Category.MODEL_FEATURES||f==GlobalSearch.Category.PATHS;
            var children=pages.get(f);
            // Each child is a proven subset of its parent, so one exhaustive child is identical.
            if(children!=null&&children.size()==1&&children.get(0).size()==row.size()&&offsets.getOrDefault(f,0)==0){
                resultRow(new SearchEvidence.Row(f,null,row.title()+"　"+children.get(0).title(),row.size()),false,false);
            }else{
                resultRow(row,false,expand);
                if(expanded.contains(f))children(f);
            }
        }
        if(pager.rawSearchCount()>0){
            section("结果分布");
            link("媒体类型与扩展名",expanded.contains(null)?"⌃":"⌄",()->toggleDetails(null));
            if(expanded.contains(null))children(null);
        }
        if(spec.ocrSearch()&&pager.query.feature!=null&&pager.query.feature.ocrMissing())
            link("去识别图片文字","›",()->OcrEntry.tasks(this));
        if(!summary.candidates().isEmpty()){
            section("可追加条件");
            for(var hit:summary.candidates())showHit(hit);
        }else if(!spec.ocrSearch()&&summary.rows().isEmpty()&&pager.rawSearchCount()==0)section("没有匹配的标签组或来源");
        int y=matchY;
        scroll.post(()->{if(tab==MATCH&&!stopped)scroll.scrollTo(0,y);});
    }
    private void link(String title,String end,Runnable action){
        var row=ui.row();list.addView(row);row.setMinimumHeight(ui.dp(44));
        row.setPadding(ui.side,0,ui.side,0);
        row.addView(panelText(title,14,ui.ink,false),new LinearLayout.LayoutParams(0,-2,1));
        row.addView(panelText(end,16,ui.accent,false));
        row.setOnClickListener(v->action.run());ActionStyle.icon(row);
    }
    private void resultRow(SearchEvidence.Row item,boolean child,boolean expandable){
        var row=ui.row();list.addView(row);
        row.setPadding(child?ui.dp(30):ui.side,0,0,0);
        var action=ui.row();action.setMinimumHeight(ui.dp(46));
        var name=panelText(item.title(),child?14:15,ui.ink,!child);
        if(item.field()==GlobalSearch.Category.MODEL_FEATURES){
            String title=item.title();
            int translation=title.lastIndexOf('（');
            if(translation>0&&title.endsWith("）")){
                var styled=new SpannableString(title);
                styled.setSpan(new android.text.style.ForegroundColorSpan(ui.muted),translation,title.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                styled.setSpan(new android.text.style.RelativeSizeSpan(.88f),translation,title.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                name.setText(styled);
            }
        }
        name.setMaxLines(2);name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(0,ui.dp(6),ui.dp(6),ui.dp(6));
        action.addView(name,new LinearLayout.LayoutParams(0,-2,1));
        var number=panelText(ui.number(item.size())+"  ›",14,ui.accent,false);
        number.setTypeface(android.graphics.Typeface.MONOSPACE);
        number.setPadding(0,0,ui.side,0);action.addView(number);
        row.addView(action,new LinearLayout.LayoutParams(0,-2,1));
        action.setOnClickListener(v->openMatch(item));
        action.setOnLongClickListener(v->{Ui.toast(this,item.title());return true;});
        ActionStyle.icon(action);
        if(expandable){
            var b=button(row,expanded.contains(item.field())?"⌃":"⌄",()->toggleDetails(item.field()));
            ActionStyle.icon(b);b.setContentDescription(item.title()+(expanded.contains(item.field())?" 收起":" 展开"));
        }
        ui.line(list,ui.side);
    }
    private void toggleDetails(GlobalSearch.Category f){
        matchY=scroll.getScrollY();
        if(!expanded.remove(f)){
            expanded.add(f);
            if(!pages.containsKey(f))loadDetails(f,offsets.getOrDefault(f,0));
        }
        renderMatches();
    }
    private void children(GlobalSearch.Category f){
        var rows=pages.get(f);
        if(rows==null){section("正在统计明细…");loadDetails(f,offsets.getOrDefault(f,0));return;}
        int offset=offsets.getOrDefault(f,0);
        if(offset>0)link("上一页","‹",()->loadDetails(f,Math.max(0,offset-40)));
        int limit=full.contains(f)?40:3;
        for(int i=0;i<Math.min(rows.size(),limit);i++)resultRow(rows.get(i),true,false);
        if(rows.size()>limit)link(limit==3?"查看全部":"下一页","›",()->{
            matchY=scroll.getScrollY();
            if(full.add(f))renderMatches();else loadDetails(f,offset+40);
        });
    }
    private void loadDetails(GlobalSearch.Category f,int offset){
        if(!loadingGroups.add(f))return;
        int n=generation;
        var request=evidence();var stop=signal;
        reportWorker.execute(()->{
            try{
                var rows=request.details(f,offset,stop);
                runOnUiThread(()->{
                    if(!valid(n)||tab!=MATCH)return;
                    loadingGroups.remove(f);
                    if(offset>0&&rows.isEmpty()){loadDetails(f,0);return;}
                    if(pages.containsKey(f))matchY=0;
                    else matchY=Math.max(matchY,scroll.getScrollY());
                    pages.put(f,rows);offsets.put(f,offset);renderMatches();
                });
            }catch(Exception ex){reportError(n,ex);}
        });
    }
    private void openMatch(SearchEvidence.Row row){
        if(opening!=null||!ready)return;
        if(!canManage()){incompleteMessage();return;}
        var request=evidence();
        matchY=scroll.getScrollY();
        runAction(reportWorker,stop->{
            var q=request.open(row,stop);
            stop.setOnCancelListener(()->TaskUi.worker.execute(()->GlobalSearch.discardSnapshot(db,q.rule)));
            return ()->{
                stop.setOnCancelListener(null);
                var it=new Intent(this,GalleryActivity.class).putExtra("query",q.json())
                        .putExtra("title",privateSearch()?"匹配结果":row.title()).putExtra("searchManage",true)
                        .putExtra("searchInline",inlineStacks&&q.foldStacks);
                request.attach(it);startActivityForResult(it,54);
            };
        });
    }
    private interface Action { Runnable prepare(CancellationSignal cancel); }
    private void runAction(Action action){runAction(pager.worker,action);}
    private void runAction(Executor executor,Action action){
        if(opening!=null)return;
        CancellationSignal token=opening=new CancellationSignal();
        int n=generation;
        open.setEnabled(false);status.setText(getString(R.string.live_search_busy));
        executor.execute(()->{
            try{
                token.throwIfCanceled();
                Runnable done=action.prepare(token);
                runOnUiThread(()->{
                    if(!valid(n)||token!=opening)return;
                    finishAction();done.run();
                });
            }catch(Exception e){runOnUiThread(()->{
                if(valid(n)&&token==opening){
                    token.cancel();finishAction();
                    if(e instanceof FeatureIndex.Updating)refreshFeatures.run();
                    Ui.toast(this,SidecarManager.message(e));
                }
            });}
        });
    }
    private void finishAction(){
        opening=null;open.setEnabled(ready&&pager.total>0&&canManage());
        status.setText(ready?resultStatus():"搜索");
    }
    private boolean canManage(){
        return !spec.ocrSearch()||pager.query.feature!=null&&!pager.query.feature.incomplete();
    }
    private void incompleteMessage(){Ui.toast(this,"部分匹配来源不可用，请重试或取消该字段后再管理");}
    private String resultStatus(){
        String count=pager.total==0?getString(R.string.live_search_empty):ui.count(pager.rawSearchCount(),pager.displayedTotal());
        if(tab==MATCH&&pager.total>0)count=ui.number(pager.rawSearchCount())+" 个媒体"+
                (pager.rawSearchCount()==pager.displayedTotal()?"":" · 折叠后 "+ui.number(pager.displayedTotal())+" 项");
        FeatureSearch features=pager.query.feature;
        if(features==null)return count;
        if(ocrNew&&spec.ocrSearch())return "有新识别结果，点此刷新";
        if(!features.notice.isEmpty())count=pager.total==0&&(features.notice.startsWith("暂无")||features.notice.endsWith("不可读"))
                ?features.notice:count+" · "+features.notice;
        if(!spec.ocrSearch())return count;
        String note=features.ocrNotice();
        if(note.isEmpty())note=features.ocrMissing()?"尚未识别图片文字"
                :features.ocrCount()==0?"已识别范围内没有匹配文字":"仅搜索已识别图片";
        return pager.total==0&&features.notice.isEmpty()?note:count+" · "+note;
    }
    private void checkRevision(String revision,CancellationSignal cancel){
        cancel.throwIfCanceled();
        if(!Objects.equals(revision,BrowseIndexCache.revision(db)))throw new IllegalStateException("图库已变化，请重新核对");
    }
    private void resumeIndex(){
        Runnable resume=deferredIndex;
        if(resume==null)return;
        deferredIndex=null;
        handler.removeCallbacks(resumeIndex);
        resume.run();
    }
    private void clearPick(){pendingPick=0;pendingRevision=null;}
    private void openResult(int pos,boolean select){
        if(stopped||opening!=null||pendingPick>0||grid.getVisibility()!=View.VISIBLE
                ||pos<0||pos>=adapter.getCount())return;
        long id=adapter.getItem(pos).id;
        if(ready){
            if(select)manage(id);else view(pos);
            return;
        }
        if(spec.ocrSearch())return;
        String revision=pager.firstSearchRevision;
        if(revision==null)return;
        if(select){
            pendingPick=id;pendingRevision=revision;
            status.setText("正在核对全部结果…");
            resumeIndex();
            return;
        }

        // A prefix grants only a single, read-only preview. It never becomes a selection.
        String query=privateSearch()?OcrEntry.privateQuery(pager.query):pager.query.json();
        runAction(TaskUi.interactionWorker,cancel->{
            if(!ViewerActivity.canPreviewSearch(db,query,id,revision,cancel))
                throw new IllegalStateException("匹配范围已变化，请重新选择");
            return ()->{
                record();
                startActivityForResult(new Intent(this,ViewerActivity.class).putExtra("fromSearch",true)
                        .putExtra(ViewerActivity.SEARCH_PREVIEW,true).putExtra("readOnlyReview",true)
                        .putExtra("query",query).putExtra("selectedId",id).putExtra("searchRevision",revision),53);
            };
        });
    }
    private void view(int pos){
        if(!ready||opening!=null)return;
        var item=adapter.getItem(pos);
        long id=pager.representativeId(item.id);
        Intent it=new Intent(this,ViewerActivity.class).putExtra("fromSearch",true).putExtra("searchRevision",pager.searchRevision())
                .putExtra("query",privateSearch()?OcrEntry.privateQuery(pager.query):pager.query.json())
                .putExtra("selectedId",id).putExtra("index",pager.absolutePosition(pos));
        if(id!=item.id)it.putExtra("stackVersion",item.id);
        long[] order=pager.expandedStackOrder(item);
        if(order!=null)it.putExtra("stackOrder",order);
        FeatureSearch features=pager.query.feature;
        String revision=pager.searchRevision(),cached=viewerToken;
        List<Long> ids=pager.searchOrder();
        runAction(cancel->{
            checkRevision(revision,cancel);
            if(features!=null)features.check();
            String key=cached==null?SelectionStore.save(this,ids):cached;
            if(cached==null)cancel.setOnCancelListener(()->TaskUi.worker.execute(()->SelectionStore.discardPreview(getApplicationContext(),key)));
            checkRevision(revision,cancel);
            if(features!=null)features.check();
            return ()->{cancel.setOnCancelListener(null);viewerToken=key;record();evidence().attach(it);startActivityForResult(it.putExtra("selection",key),53);};
        });
    }
    private void manage(long pick){
        if(stopped||grid.getVisibility()!=View.VISIBLE||!ready||pager.total==0||opening!=null){Ui.toast(this,"请等待图片结果准备完成");return;}
        if(!canManage()){incompleteMessage();return;}
        long at=pick>0?pick:pager.searchOrder().get(Math.max(0,Math.min(pager.total-1,pager.firstVisibleIndex())));
        SearchSpec request=SearchSpec.parse(spec.json());
        if(pick>0&&!pager.hasSearchId(pick))request.fold=false;
        String revision=pager.searchRevision();
        int count=pager.rawSearchCount();
        FeatureSearch features=pager.query.feature;
        runAction(cancel->{
            checkRevision(revision,cancel);
            if(features!=null)features.check();
            FeatureSearch current=features==null?null:features.recheck(request,cancel);
            List<Long> raw=current==null?request.raw(db,cancel):current.raw(cancel);
            if(raw.size()!=count||pick>0&&!raw.contains(pick))throw new IllegalStateException("匹配范围已变化，请重新核对");
            checkRevision(revision,cancel);
            LibraryQuery q=GlobalSearch.snapshotSubset(db,raw,cancel,current==null?Collections.emptySet():current.exclusive(cancel),current);
            q.foldStacks=request.fold;q.sort=request.sort;q.grouping=request.grouping;q.ascending=request.ascending;
            try{checkRevision(revision,cancel);if(features!=null)features.check();}
            catch(RuntimeException e){GlobalSearch.discardSnapshot(db,q.rule);throw e;}
            cancel.setOnCancelListener(()->TaskUi.worker.execute(()->GlobalSearch.discardSnapshot(db,q.rule)));
            return ()->{
                cancel.setOnCancelListener(null);record();
                var intent=new Intent(this,GalleryActivity.class).putExtra("query",q.json()).putExtra("title","搜索结果")
                        .putExtra("searchManage",true).putExtra("searchPick",pick)
                        .putExtra("searchInline",inlineStacks&&q.foldStacks).putExtra("searchAnchor",at);
                evidence().attach(intent);startActivityForResult(intent,54);
            };
        });
    }
    @Override public void onBackPressed(){
        if(pendingPick>0){clearPick();status.setText("正在统计…");return;}
        if(opening!=null){opening.cancel();finishAction();return;}
        if(tab!=0){switchPage(0);return;}
        if((owner>0||returnDraft)&&baseline!=null&&!baseline.equals(spec.json())){
            TagUi.confirm(this,"放弃搜索调整？","尚未保存的更改将被丢弃。",this::finish);return;
        }
        super.onBackPressed();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==54){
            // Always re-evaluate the live query after closing the independent result set.
            if(stopped)ready=false;
            else{changed();loadHistory();}
            return;
        }
        if(request==55&&result==RESULT_OK&&data!=null){
            SmartRule tree=SmartRule.fromJson(data.getStringExtra("tree"));
            if(tree.error==null){spec.replaceTree(tree);apply(spec);}else Ui.toast(this,tree.error);
        }
        if(request==53&&data!=null)lastViewed=data.getLongExtra("lastViewed",0);
    }
    @Override public Object onRetainNonConfigurationInstance(){
        if(!privateState())return super.onRetainNonConfigurationInstance();
        Bundle sheet=null;
        if(panel!=null&&panel.sheet.isShowing()){
            sheet=new Bundle();
            panel.save(sheet);
        }
        return new PrivateVisit(spec.json(),sheet,tab,tab==MATCH?scroll.getScrollY():matchY,
                groupState(),inlineStacks,ready?pager.position():anchor);
    }
    @Override protected void onSaveInstanceState(Bundle out){
        if(privateState()){
            // No OCR text, match details or IDs in the saved task. Rotation has a
            // process-local instance above. After process death simply ask again.
            super.onSaveInstanceState(out);
            out.putBoolean("privateVisit",true);
            return;
        }
        if(albumForm!=null)albumForm.saveState(out);
        out.putBoolean("inline",inlineStacks);
        super.onSaveInstanceState(out);out.putString("baseline",baseline);out.putString("spec",spec.json());
        for(int i=0;i<PAGE_CODES.length;i++)if(tab==PAGE_CODES[i])out.putString("page",PAGE_KEYS[i]);
        out.putBundle("matchGroups",groupState());
        out.putInt("matchY",tab==MATCH?scroll.getScrollY():matchY);
        if(panel!=null&&panel.sheet.isShowing()){
            Bundle state=new Bundle();panel.save(state);out.putBundle("sheet",state);
        }
        PagedGrid.Position pos=ready?pager.position():anchor;
        if(pos!=null){out.putLongArray("ids",pos.ids());out.putInt("at",pos.index());out.putInt("y",pos.offset());}
    }
    @Override protected void onStop(){
        if(ocrRegistered){unregisterReceiver(ocrChanges);ocrRegistered=false;}
        if(tab==MATCH){matchY=scroll.getScrollY();restoredGroups=groupState();}
        stopped=true;if(ready)anchor=pager.position();cancel();grid.setVisibility(View.GONE);
        suggestions.removeAllViews();list.removeAllViews();super.onStop();
    }
    private void updateOrigins(boolean enabled){
        originsEnabled=enabled;
        if(panel!=null)panel.originsChanged();
    }
    @Override protected void onStart(){
        super.onStart();
        if(allowOcrField()&&!ocrRegistered){
            IntentFilter events=new IntentFilter(getPackageName()+".OCR_CHANGED");
            String permission=getPackageName()+".permission.LIBRARY_EVENTS";
            if(Build.VERSION.SDK_INT>=33)
                registerReceiver(ocrChanges,events,permission,null,Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(ocrChanges,events,permission,null);
            ocrRegistered=true;
        }
        if(!stopped)return;
        stopped=false;
        if(!ready||spec.specialSearch()||tab!=0){changed();loadHistory();return;}
        if(history==null)loadHistory();
        int n=generation;
        open.setEnabled(false);
        String revision=pager.searchRevision();
        hints.execute(()->{
            boolean available=OriginStore.config(db.getReadableDatabase()).enabled;
            boolean same=Objects.equals(revision,BrowseIndexCache.revision(db))&&available==originsEnabled;
            runOnUiThread(()->{
                if(!valid(n))return;
                updateOrigins(available);
                if(!same||!spec.advanced.isEmpty()){changed();return;}
                pager.resumeSearch();signal=new CancellationSignal();suggested=false;
                grid.setVisibility(View.VISIBLE);anchor=null;finishAction();suggest();
                if(lastViewed>0){pager.returnToImage(lastViewed);lastViewed=0;}
            });
        });
    }
    @Override protected void onPause(){
        if(privateSearch()){
            // A transient permission change need not stop the Activity or alter the grant flags.
            pausedOcr=true;
            findViewById(android.R.id.content).setVisibility(View.INVISIBLE);
            cancel();
        }
        super.onPause();
    }
    @Override protected void onResume(){
        super.onResume();
        if(privateSearch())getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if(pausedOcr){
            pausedOcr=false;
            if(ready)anchor=pager.position();
            if(ready||dispatched||signal==null||signal.isCanceled())changed();
            findViewById(android.R.id.content).setVisibility(View.VISIBLE);
        }
    }
    private final Runnable refreshFeatures=()->{
        if(stopped||!spec.modelSearch()||tab!=0&&tab!=MATCH||isFinishing())return;
        if(ready)anchor=pager.position();
        changed();
    };
    private void scheduleFeatureRefresh(){
        handler.removeCallbacks(refreshFeatures);
        handler.postDelayed(refreshFeatures,650);
    }
    @Override protected void onModelStateChanged(){
        if(!stopped&&spec.modelSearch()&&(tab==0||tab==MATCH)&&ready)scheduleFeatureRefresh();
    }
    @Override protected void onFilesChanged(){
        if(stopped||isFinishing())return;
        if(ready)anchor=pager.position();
        setResult(RESULT_CANCELED);
        changed();loadHistory();
    }
    @Override protected void onDestroy(){
        if(evidence!=null)evidence.release();reportWorker.shutdownNow();
        if(panel!=null)panel.dismiss();
        if(albumForm!=null)albumForm.dismiss();
        cancel();hints.shutdownNow();pager.close();super.onDestroy();
    }
}
