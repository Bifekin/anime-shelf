package com.animeshelf.app;

import android.app.*;
import android.text.*;
import android.widget.*;
import java.util.*;
import java.util.function.*;

/** A single, virtualized tag list. Visible positions are never persisted as selections. */
final class QueryTagPicker {
    record Catalog(TagCatalogCache.Snapshot tags,TagSearchIndex.Snapshot index,List<Long> recent,Map<Long,String> names){
        Catalog(AppDatabase db){
            this(TagCatalogCache.snapshot(db),TagSearchIndex.snapshot(db.getReadableDatabase()),
                    TagGroups.dynamicShortcutIds(db.getReadableDatabase(),0,50,0,Set.of()),new LinkedHashMap<>());
            for(var tag:tags.allTags)names.put(tag.id,tag.name);
        }
    }
    static void show(Activity host,AppDatabase db,String initial,String op,BooleanSupplier active,
                     BiConsumer<String,Map<Long,String>> done,Consumer<Dialog> register){
        show(host,db,initial,op,active,done,register,false);
    }
    static void show(Activity host,AppDatabase db,String initial,String op,BooleanSupplier active,
                     BiConsumer<String,Map<Long,String>> done,Consumer<Dialog> register,boolean allowEmpty){
        TaskUi.loadRead(host,"读取标签",()->new Catalog(db),
                catalog->{if(active.getAsBoolean())new QueryTagPicker(host,catalog,initial,op,active,done,register,allowEmpty,null);});
    }

    static void shuffle(Activity host,Catalog catalog,Set<Long> current,BooleanSupplier active,
                        Consumer<Map<Long,String>> done,Consumer<Dialog> register){
        new QueryTagPicker(host,catalog,"","anyTags",active,(op,names)->done.accept(names),register,true,current);
    }
    private final Set<Long> selected=new LinkedHashSet<>();
    private final List<Long> visible=new ArrayList<>();
    private final Map<Long,String> names;
    private final String[] ops={"allTags","anyTags","noTags"};
    private final Catalog catalog;
    private final EditText search;
    private final ListView list;
    private final TextView count;
    private final RuleChoice group;
    private final SearchStyle ui;
    private final ArrayAdapter<String> rows;
    private final List<String> labels=new ArrayList<>();
    private int mode;
    private volatile TagSearchIndex.SearchResult last;
    private final BooleanSupplier active;
    private QueryTagPicker(Activity host,Catalog data,String initial,String op,BooleanSupplier active,
                           BiConsumer<String,Map<Long,String>> done,Consumer<Dialog> register,boolean allowEmpty,
                           Set<Long> shuffleTags){
        this.active=active;catalog=data;ui=new SearchStyle(host);
        boolean shuffle=shuffleTags!=null;
        if(shuffle)selected.addAll(shuffleTags);
        mode=Math.max(0,Arrays.asList(ops).indexOf(op));
        if(!initial.isEmpty())selected.addAll(SmartTagRules.ids(initial));
        names=data.names;
        for(long id:selected)names.putIfAbsent(id,"已删除 #"+id);
        list=new ListView(host);list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        list.setBackgroundColor(ui.bg);list.setDividerHeight(0);list.setPadding(ui.dp(8),0,ui.dp(8),0);
        if(shuffle){list.setId(android.R.id.list);list.setSaveEnabled(false);}
        rows=new ArrayAdapter<String>(host,android.R.layout.simple_list_item_multiple_choice,labels){
            @Override public long getItemId(int i){return shuffle&&i>=0&&i<visible.size()?visible.get(i):super.getItemId(i);}
            @Override public android.view.View getView(int i,android.view.View reuse,android.view.ViewGroup parent){
                CheckedTextView row=(CheckedTextView)super.getView(i,reuse,parent);
                if(reuse==null){
                    row.setTextSize(15);row.setTextColor(ui.ink);
                    if(shuffle){
                        row.setCheckMarkDrawable(null);
                        var face=new android.graphics.drawable.StateListDrawable();
                        face.addState(new int[]{android.R.attr.state_checked},ui.shape(ui.tint,3,ui.accent));
                        face.addState(new int[0],ui.shape(ui.bg,3,0));
                        row.setBackground(face);
                    }else row.setCheckMarkTintList(new android.content.res.ColorStateList(
                            new int[][]{{android.R.attr.state_checked},{}},new int[]{ui.accent,ui.muted}));
                    row.setPaddingRelative(ui.dp(12),ui.dp(8),ui.dp(12),ui.dp(8));
                    row.setMinimumHeight(ui.dp(48));
                }
                return row;
            }
        };
        list.setAdapter(rows);
        RulePage page=new RulePage(host,"选择标签",list);register.accept(page);
        LinearLayout header=TagUi.column(host);
        header.setPadding(ui.side,ui.dp(12),ui.side,ui.dp(6));header.setBackgroundColor(ui.bg);
        page.root.addView(header,1);
        search=new EditText(host);search.setHint("搜索标签或别名");ui.searchField(search);header.addView(search);
        if(shuffle){
            search.setId(android.R.id.edit);
            search.setSaveEnabled(false);
            ((LinearLayout.LayoutParams)search.getLayoutParams()).bottomMargin=ui.dp(8);
        }else addModes(host,header);
        LinearLayout filters=ui.row();header.addView(filters);
        List<String> groups=new ArrayList<>(List.of("全部标签","最近使用","仅看已选"));
        for(var g:data.tags.groups)groups.add(g.name);
        group=RuleChoice.catalog(ui,"标签分组",groups.toArray(new String[0]));
        if(shuffle)group.protectCatalog();
        filters.addView(group,new LinearLayout.LayoutParams(0,-2,1));
        ui.action(filters,"清除",()->{selected.clear();render();}).setTextColor(ui.accent);
        count=ui.text("",13,ui.accent,true);count.setMaxLines(2);count.setEllipsize(TextUtils.TruncateAt.END);
        count.setPadding(ui.dp(6),ui.dp(5),ui.dp(6),ui.dp(7));
        count.setOnClickListener(v->{search.setText("");group.setSelection(2);});header.addView(count);
        list.setOnItemClickListener((p,v,i,id)->{
            if(shuffle&&(!list.isEnabled()||!active.getAsBoolean()||i<0||i>=visible.size()))return;
            long tag=visible.get(i);
            if(list.isItemChecked(i))selected.add(tag);else selected.remove(tag);
            if(selected.size()>200){selected.remove(tag);list.setItemChecked(i,false);Ui.toast(host,"最多选择 200 个标签");}
            if(group.getSelectedItemPosition()==2)render();else summary();
        });
        group.onChange(index->render());
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){}
            public void afterTextChanged(Editable text){queue(150);}
        });
        page.confirm.setOnClickListener(v->{
            if((shuffle&&!page.isShowing())||!active.getAsBoolean()){page.dismiss();return;}
            if(!allowEmpty&&selected.isEmpty()){Ui.toast(host,"请至少选择一个标签");return;}
            Map<Long,String> chosen=new LinkedHashMap<>();
            for(long id:selected)chosen.put(id,names.get(id));
            done.accept(ops[mode],chosen);page.dismiss();
        });
        // The editor owns Dialog.onDismiss and removes its child reference there.
        page.root.addOnAttachStateChangeListener(new android.view.View.OnAttachStateChangeListener(){
            public void onViewAttachedToWindow(android.view.View v){}
            public void onViewDetachedFromWindow(android.view.View v){generation++;main.removeCallbacks(run);}
        });
        page.show();render();
    }
    private void addModes(Activity host,LinearLayout header){
        SearchWrap modes=new SearchWrap(host);modes.setPadding(0,ui.dp(8),0,ui.dp(8));header.addView(modes);
        Boolean[] last=new Boolean[3];
        Runnable mark=()->{
            for(int n=0;n<3;n++){
                boolean activeMode=n==mode;
                RadioButton rb=(RadioButton)modes.getChildAt(n);
                if(last[n]==null||last[n]!=activeMode||rb.isChecked()!=activeMode){
                    last[n]=activeMode;
                    ui.radio(rb,activeMode);
                }
            }
        };
        String[] titles={"全部包含","至少一个","全部排除"};
        for(int n=0;n<3;n++){
            int index=n;
            RadioButton b=new RadioButton(host);b.setText(titles[n]);modes.addView(b);
            b.setOnClickListener(v->{mode=index;mark.run();});
            b.setTextSize(13);b.setSingleLine(false);b.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
        }
        SearchStyle.radioGroup(modes,"标签匹配方式");
        mark.run();
    }
    private void summary(){
        StringJoiner shown=new StringJoiner(" · ");
        for(long id:selected)shown.add(names.get(id));
        count.setText("已选 "+selected.size()+"  "+shown);
    }
    private final android.os.Handler main=new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile int generation;
    private final Runnable run=this::filter;
    private void render(){queue(0);}
    private void queue(int delay){
        generation++;main.removeCallbacks(run);
        list.setEnabled(false);
        if(delay==0)filter();else main.postDelayed(run,delay);
    }
    private void filter(){
        if(android.view.inputmethod.BaseInputConnection.getComposingSpanStart(search.getText())>=0){
            main.postDelayed(run,100);return;
        }
        int token=generation;
        int i=group.getSelectedItemPosition();
        Collection<Long> source=i==1?catalog.recent:i==2?new ArrayList<>(selected):i<3?names.keySet():
                catalog.tags.fixedGroupTagIds.getOrDefault(catalog.tags.groups.get(i-3).id,Set.of());
        String term=search.getText().toString().trim();
        TaskUi.interactionWorker.execute(()->{
            if(token!=generation)return;
            var matches=term.isEmpty()?null:TagSearchIndex.search(catalog.index,term,last);
            if(token!=generation)return;
            List<Long> found=new ArrayList<>();List<String> titles=new ArrayList<>();
            for(long id:source){
                if(token!=generation)return;
                if(names.containsKey(id)&&(matches==null||matches.contains(id))){found.add(id);titles.add(names.get(id));}
            }
            main.post(()->{
                if(token!=generation||!active.getAsBoolean())return;
                last=matches;
                list.clearChoices();visible.clear();labels.clear();
                visible.addAll(found);labels.addAll(titles);
                rows.notifyDataSetChanged();
                for(int n=0;n<visible.size();n++)if(selected.contains(visible.get(n)))list.setItemChecked(n,true);
                list.setEnabled(true);summary();
            });
        });

    }
}
