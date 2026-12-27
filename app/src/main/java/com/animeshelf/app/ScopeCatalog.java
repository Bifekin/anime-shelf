package com.animeshelf.app;

import android.app.*;
import android.os.*;
import android.view.*;
import android.view.inputmethod.BaseInputConnection;
import android.widget.*;
import java.util.*;
import java.util.function.*;

/** Selection-only tree. A row is a definition, never an album count, cover or media query. */
final class ScopeCatalog {
    record Item(String id,String name,String path,String kind,List<Item> children){}
    record Row(Item item,int depth){}
    static final String HOME="相册首页";
    static String albumPath(AppDatabase db,Long id){
        if(id==null)return HOME;
        LinkedList<String> parts=new LinkedList<>();
        Set<Long> seen=new HashSet<>();
        while(id!=null){
            if(!seen.add(id)||seen.size()>64)throw new IllegalArgumentException("相册层级无效");
            var a=AlbumOps.require(db,id);
            parts.addFirst(a.name);id=a.parentId;
        }
        return String.join(" / ",parts);
    }
    static List<Item> albums(AppDatabase db,boolean root){
        return albums(db,root,null);
    }
    // Preserve the album type by ID without parsing translated UI labels or loading media.
    static List<Item> albums(AppDatabase db,boolean root,Map<Long,Boolean> kinds){
        List<Item> list=new ArrayList<>();
        if(root)list.add(new Item("0",HOME,HOME,"根目录",List.of()));
        Map<Long,List<Models.Album>> children=new LinkedHashMap<>();
        for(var album:AlbumRules.definitions(db)){
            if(kinds!=null)kinds.put(album.id,album.smart);
            children.computeIfAbsent(album.parentId,k->new ArrayList<>()).add(album);
        }
        append(list,children,null,"",0);
        return list;
    }
    private static void append(List<Item> list,Map<Long,List<Models.Album>> children,Long parent,String prefix,int depth){
        if(depth>64)throw new IllegalArgumentException("相册层级过深");
        for(var album:children.getOrDefault(parent,List.of())){
            String path=prefix+album.name;
            List<Item> nested=new ArrayList<>();
            list.add(new Item(""+album.id,album.name,path,album.smart?"智能相册":"普通相册",nested));
            append(nested,children,album.id,path+" / ",depth+1);
        }
    }
    private static Item folder(Models.FolderNode node){
        List<Item> children=new ArrayList<>();
        for(var child:node.children)children.add(folder(child));
        return new Item(node.path,node.name,SmartValues.folderLabel(node.path),"目录",children);
    }
    static List<Item> load(AppDatabase db,String type){
        if(type.equals("album"))return albums(db,false);
        List<Item> list=new ArrayList<>();
        if(type.equals("folder")){
            for(var root:db.getFolderTree(false))list.add(folder(root));
        }else if(type.equals("origin")){
            var config=OriginStore.config(db.getReadableDatabase());
            if(config.enabled)for(String key:config.keys(false))if(!config.disabled.contains(key)){
                String label=config.label(db.context(),key);
                list.add(new Item(key,label,label,key,List.of()));
            }
        }
        return list;
    }

    private final List<Row> rows=new ArrayList<>();
    private final boolean shuffle;
    private boolean onlySelected;
    private final Set<String> collapsed=new HashSet<>();
    private final Map<String,String> selection;
    private final List<Item> roots;
    private final EditText search;
    private final TextView summary;
    private final ListView list;
    private final BaseAdapter adapter;
    private final Handler main=new Handler(Looper.getMainLooper());
    private volatile int generation;
    private final BooleanSupplier active;
    private final Runnable update=this::filter;

    ScopeCatalog(Activity host,String title,List<Item> roots,Map<String,String> initial,boolean single,
                 BooleanSupplier active,Consumer<Map<String,String>> done,Consumer<Dialog> register){
        this(host,title,roots,initial,single,active,done,register,false);
    }
    static void shuffle(Activity host,String title,List<Item> roots,Map<String,String> initial,
                        BooleanSupplier active,Consumer<Map<String,String>> done,Consumer<Dialog> register){
        new ScopeCatalog(host,title,roots,initial,false,active,done,register,true);
    }
    private ScopeCatalog(Activity host,String title,List<Item> roots,Map<String,String> initial,boolean single,
                         BooleanSupplier active,Consumer<Map<String,String>> done,Consumer<Dialog> register,
                         boolean shuffle){
        this.shuffle=shuffle;
        this.active=active;this.roots=roots;selection=new LinkedHashMap<>(initial);
        var style=new SearchStyle(host);
        var box=TagUi.column(host);box.setPadding(style.side,style.dp(10),style.side,0);
        search=new EditText(host);search.setHint("搜索名称或路径");style.searchField(search);
        if(shuffle){search.setId(android.R.id.edit);search.setSaveEnabled(false);}
        box.addView(search,new LinearLayout.LayoutParams(-1,-2));
        var actions=style.row();box.addView(actions);
        summary=style.text("",13,style.accent,true);summary.setMaxLines(2);summary.setEllipsize(android.text.TextUtils.TruncateAt.END);
        actions.addView(summary,new LinearLayout.LayoutParams(0,-2,1));
        if(shuffle){
            var selected=Ui.button(host,"仅看已选");
            actions.addView(selected,Ui.lp(-2,-2));
            selected.setOnClickListener(v->{
                onlySelected=!onlySelected;
                ActionStyle.similarFilter(selected,onlySelected);
                filter();
            });
            ActionStyle.similarFilter(selected,false);
        }
        if(!single)style.action(actions,"清除",()->{
            selection.clear();
            if(onlySelected)filter();else refresh();
        }).setTextColor(style.accent);
        list=new ListView(host);list.setDividerHeight(0);
        box.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        if(shuffle){list.setId(android.R.id.list);list.setSaveEnabled(false);}
        var page=new RulePage(host,title,box);register.accept(page);
        adapter=new BaseAdapter(){
            public int getCount(){return rows.size();}
            public Row getItem(int i){return rows.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View recycled,ViewGroup parent){
                Row row=getItem(i);Item item=row.item;
                String hint=item.kind+(item.path.equals(item.name)?"":" · "+item.path);
                View choice=TagUi.choiceRow(host,new TagUi.Choice(0,item.name,hint),selection.containsKey(item.id),!single,recycled);
                FolderRulePicker.bindBranch(host,choice,item.name,row.depth,!item.children.isEmpty()&&search.length()==0&&!onlySelected,
                        collapsed.contains(item.id),()->{
                            if(!collapsed.remove(item.id))collapsed.add(item.id);
                            filter();
                        });
                boolean selected=selection.containsKey(item.id);
                LinearLayout group=(LinearLayout)choice;
                if(group.getChildAt(group.getChildCount()-1) instanceof CompoundButton indicator)
                    indicator.setVisibility(View.GONE);
                if(shuffle){
                    var hintView=((TagUi.ChoiceViews)choice.getTag()).hint;
                    hintView.setMaxLines(1);
                    hintView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                    if("标签组".equals(item.kind))group.getChildAt(0).setVisibility(View.GONE);
                }
                choice.setSelected(selected);
                style.surface(choice,selected?style.tint:style.bg,3,selected?style.accent:0);
                choice.setPaddingRelative(style.dp(Math.min(row.depth,6)*12),style.dp(4),style.dp(8),style.dp(4));
                return choice;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemLongClickListener((p,v,i,id)->{
            if(shuffle&&(!list.isEnabled()||i<0||i>=rows.size()||!active.getAsBoolean()))return true;
            var item=rows.get(i).item;
            if(shuffle){
                if(v!=null&&v.getTag() instanceof TagUi.ChoiceViews labels)
                    labels.hint.setMaxLines(labels.hint.getMaxLines()==1?Integer.MAX_VALUE:1);
            }else new GalleryDialogBuilder(host).setTitle(item.name).setMessage(item.path).setPositiveButton("知道了",null).show();
            return true;
        });
        list.setOnItemClickListener((p,v,i,id)->{
            if(shuffle&&(!list.isEnabled()||i<0||i>=rows.size()||!active.getAsBoolean()))return;
            Item item=rows.get(i).item;
            if(single)selection.clear();
            if(selection.remove(item.id)==null){
                if(selection.size()>=200){Ui.toast(host,"最多选择 200 项");return;}
                selection.put(item.id,item.path);
            }
            if(onlySelected)filter();else refresh();
        });
        search.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){}
            public void afterTextChanged(android.text.Editable e){
                generation++;list.setEnabled(false);main.removeCallbacks(update);main.postDelayed(update,140);
            }
        });
        page.confirm.setOnClickListener(v->{
            if((shuffle&&!page.isShowing())||!active.getAsBoolean()){page.dismiss();return;}
            if(single&&selection.isEmpty()){Ui.toast(host,"请选择保存位置");return;}
            done.accept(selection);page.dismiss();
        });
        page.setOnDismissListener(d->{generation++;main.removeCallbacks(update);});
        page.show();filter();
    }
    private void refresh(){
        if(shuffle){
            summary.setText((rows.isEmpty()?"无匹配项 · ":"")+"已选 "+selection.size()+" 项");
            adapter.notifyDataSetChanged();
            return;
        }
        StringJoiner names=new StringJoiner("、");
        for(String name:selection.values())names.add(name);
        summary.setText((rows.isEmpty()?"无可用项 · ":"")+"已选 "+selection.size()+"  "+names);
        adapter.notifyDataSetChanged();
    }
    private void filter(){
        if(!active.getAsBoolean())return;
        if(BaseInputConnection.getComposingSpanStart(search.getText())>=0){main.postDelayed(update,120);return;}
        list.setEnabled(false);
        int token=++generation;
        String term=search.getText().toString().trim().toLowerCase(Locale.ROOT);
        Set<String> folded=onlySelected?Set.of():Set.copyOf(collapsed);
        Set<String> keep=onlySelected?Set.copyOf(selection.keySet()):null;
        TaskUi.interactionWorker.execute(()->{
            List<Row> found=new ArrayList<>();
            flatten(roots,0,term,folded,found,token);
            if(keep!=null)found.removeIf(row->!keep.contains(row.item.id));
            main.post(()->{
                if(token!=generation||!active.getAsBoolean())return;
                rows.clear();rows.addAll(found);list.setEnabled(true);refresh();
            });
        });
    }
    private void flatten(List<Item> items,int depth,String term,Set<String> folded,List<Row> found,int token){
        for(var item:items){
            if(generation!=token)return;
            if(term.isEmpty()||(item.path+" "+item.name+" "+item.kind).toLowerCase(Locale.ROOT).contains(term))
                found.add(new Row(item,term.isEmpty()?depth:0));
            if(!term.isEmpty()||!folded.contains(item.id))flatten(item.children,depth+1,term,folded,found,token);
        }
    }
}
