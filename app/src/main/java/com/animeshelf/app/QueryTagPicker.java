package com.animeshelf.app;

import android.app.*;
import android.text.*;
import android.widget.*;
import java.util.*;
import java.util.function.*;

/** A single, virtualized tag list. Visible positions are never persisted as selections. */
final class QueryTagPicker {
    private record Catalog(TagCatalogCache.Snapshot tags,TagSearchIndex.Snapshot index,List<Long> recent){}
    static void show(Activity host,AppDatabase db,String initial,String op,BooleanSupplier active,
                     BiConsumer<String,Map<Long,String>> done,Consumer<Dialog> register){
        TaskUi.loadRead(host,"读取标签",()->new Catalog(TagCatalogCache.snapshot(db),
                TagSearchIndex.snapshot(db.getReadableDatabase()),TagGroups.dynamicShortcutIds(db.getReadableDatabase(),0,50,0,Set.of())),
                catalog->{if(active.getAsBoolean())new QueryTagPicker(host,catalog,initial,op,active,done,register);});
    }

    private final Set<Long> selected=new LinkedHashSet<>();
    private final List<Long> visible=new ArrayList<>();
    private final Map<Long,String> names=new LinkedHashMap<>();
    private final String[] ops={"allTags","anyTags","noTags"};
    private final Catalog catalog;
    private final EditText search;
    private final ListView list;
    private final TextView count;
    private final Spinner group;
    private final SearchStyle ui;
    private final ArrayAdapter<String> rows;
    private final List<String> labels=new ArrayList<>();
    private int mode;
    private TagSearchIndex.SearchResult last;
    private QueryTagPicker(Activity host,Catalog data,String initial,String op,BooleanSupplier active,
                           BiConsumer<String,Map<Long,String>> done,Consumer<Dialog> register){
        catalog=data;ui=new SearchStyle(host);
        mode=Math.max(0,Arrays.asList(ops).indexOf(op));
        if(!initial.isEmpty())selected.addAll(SmartTagRules.ids(initial));
        for(var tag:data.tags.allTags)names.put(tag.id,tag.name);
        for(long id:selected)names.putIfAbsent(id,"已删除 #"+id);
        list=new ListView(host);list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        list.setBackgroundColor(ui.bg);list.setDividerHeight(0);list.setPadding(ui.dp(8),0,ui.dp(8),0);
        rows=new ArrayAdapter<>(host,android.R.layout.simple_list_item_multiple_choice,labels);
        list.setAdapter(rows);
        RulePage page=new RulePage(host,"选择标签",list);register.accept(page);
        LinearLayout header=TagUi.column(host);
        header.setPadding(ui.side,ui.dp(12),ui.side,ui.dp(6));header.setBackgroundColor(ui.bg);
        page.root.addView(header,1);
        search=new EditText(host);search.setSingleLine();search.setTextSize(15);search.setHint("搜索标签或别名");
        search.setTextColor(ui.ink);search.setHintTextColor(ui.muted);search.setBackground(ui.shape(ui.tone,14,0));
        search.setPadding(ui.dp(14),0,ui.dp(14),0);search.setMinimumHeight(ui.dp(48));header.addView(search);
        LinearLayout modes=ui.row();header.addView(modes);
        Runnable mark=()->{for(int n=0;n<3;n++)ui.mark((Button)modes.getChildAt(n),n==mode);};
        String[] titles={"全部包含","至少一个","全部排除"};
        for(int n=0;n<3;n++){
            int index=n;
            Button b=ui.action(modes,titles[n],()->{mode=index;mark.run();});
            b.setTextSize(13);b.setLayoutParams(ui.equalAction());
        }
        mark.run();
        LinearLayout filters=ui.row();header.addView(filters);
        List<String> groups=new ArrayList<>(List.of("全部标签","最近使用","仅看已选"));
        for(var g:data.tags.groups)groups.add(g.name);
        group=new Spinner(host);
        group.setAdapter(new ArrayAdapter<>(host,android.R.layout.simple_spinner_dropdown_item,groups));
        filters.addView(group,new LinearLayout.LayoutParams(0,ui.dp(48),1));
        ui.action(filters,"清除",()->{selected.clear();render();}).setTextColor(ui.accent);
        count=ui.text("",13,ui.accent,true);count.setMaxLines(2);count.setEllipsize(TextUtils.TruncateAt.END);
        count.setPadding(ui.dp(6),ui.dp(5),ui.dp(6),ui.dp(7));
        count.setOnClickListener(v->{search.setText("");group.setSelection(2);});header.addView(count);
        list.setOnItemClickListener((p,v,i,id)->{
            long tag=visible.get(i);
            if(list.isItemChecked(i))selected.add(tag);else selected.remove(tag);
            if(selected.size()>200){selected.remove(tag);list.setItemChecked(i,false);Ui.toast(host,"最多选择 200 个标签");}
            if(group.getSelectedItemPosition()==2)render();else summary();
        });
        group.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> p,android.view.View v,int index,long id){render();}
            public void onNothingSelected(AdapterView<?> p){}
        });
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){}
            public void afterTextChanged(Editable text){render();}
        });
        page.confirm.setOnClickListener(v->{
            if(!active.getAsBoolean()){page.dismiss();return;}
            if(selected.isEmpty()){Ui.toast(host,"请至少选择一个标签");return;}
            Map<Long,String> chosen=new LinkedHashMap<>();
            for(long id:selected)chosen.put(id,names.get(id));
            done.accept(ops[mode],chosen);page.dismiss();
        });
        render();page.show();
    }
    private void summary(){
        StringJoiner shown=new StringJoiner(" · ");
        for(long id:selected)shown.add(names.get(id));
        count.setText("已选 "+selected.size()+"  "+shown);
    }
    private void render(){
        int i=group.getSelectedItemPosition();
        Collection<Long> source=i==1?catalog.recent:i==2?selected:i<3?names.keySet():
                catalog.tags.fixedGroupTagIds.getOrDefault(catalog.tags.groups.get(i-3).id,Set.of());
        String term=search.getText().toString().trim();
        Set<Long> matched=new HashSet<>();
        if(!term.isEmpty()){
            last=TagSearchIndex.search(catalog.index,term,last);
            for(long id:last.sortedTagIds)matched.add(id);
        }
        list.clearChoices();visible.clear();labels.clear();
        for(long id:source)if(names.containsKey(id)&&(term.isEmpty()||matched.contains(id))){
            visible.add(id);labels.add(names.get(id));
        }
        rows.notifyDataSetChanged();
        for(int n=0;n<visible.size();n++)if(selected.contains(visible.get(n)))list.setItemChecked(n,true);
        summary();
    }
}