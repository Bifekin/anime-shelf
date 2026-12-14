package com.animeshelf.app;

import android.app.Activity;
import android.app.Dialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class FolderRulePicker {
    static void show(Activity activity,String original,boolean nested,BooleanSupplier active,
                     Consumer<String> selected,Consumer<Dialog> register){
        TaskUi.load(activity,"读取文件夹",()->AppDatabase.get(activity).getFolderTree(false),roots->{
            if(!active.getAsBoolean())return;
            new FolderRulePicker(activity,roots,original,nested,active,selected,register);
        });
    }

    private record Row(String key,int depth,boolean pattern,boolean custom,List<Row> children){
        String title(){
            if(pattern)return "通配 · "+SmartValues.folderLabel(key);
            if(custom)return "自定义 · "+SmartValues.folderLabel(key);
            return depth==0?SmartValues.folderLabel(key):"./"+FolderUtils.name(key.substring(key.indexOf('|')+1));
        }
    }

    private final Activity activity;
    private final boolean nested;
    private final List<Row> tree=new ArrayList<>(),extra=new ArrayList<>(),visible=new ArrayList<>();
    private final Set<String> known=new HashSet<>(),collapsed=new HashSet<>();
    private final Set<String> checked=new LinkedHashSet<>(),patterns=new LinkedHashSet<>();
    private final EditText path;
    private final ListView list;
    private final BaseAdapter adapter;

    private FolderRulePicker(Activity activity,List<Models.FolderNode> roots,String original,boolean nested,
                             BooleanSupplier active,Consumer<String> selected,Consumer<Dialog> register){
        this.activity=activity;
        this.nested=nested;
        for(Models.FolderNode root:roots)tree.add(branch(root,0));
        if(!original.isEmpty())try{
            SmartValues.FolderScope scope=SmartValues.FolderScope.read(original);
            checked.addAll(scope.paths);
            if(nested)patterns.addAll(scope.patterns);
        }catch(IllegalArgumentException ignored){}
        for(String key:checked)if(known.add(key))extra.add(new Row(key,0,false,true,List.of()));
        for(String key:patterns)extra.add(new Row(key,0,true,true,List.of()));

        LinearLayout body=TagUi.column(activity);
        SearchStyle ui=new SearchStyle(activity);
        body.setPadding(ui.side,ui.dp(10),ui.side,0);
        body.setBackgroundColor(ui.bg);
        LinearLayout entry=new LinearLayout(activity);
        path=TagUi.field(activity,nested?"完整目录路径或通配路径":"完整目录路径");
        ui.searchField(path);
        path.setPadding(ui.dp(10),0,ui.dp(10),0);entry.setGravity(android.view.Gravity.CENTER_VERTICAL);
        entry.addView(path,new LinearLayout.LayoutParams(0,Ui.dp(activity,48),1));
        entry.addView(ToolbarIcons.button(activity,"add","添加文件夹路径",this::addPath));
        body.addView(entry);
        String scope=nested?"包含子目录。* 和 ? 在单级目录名内匹配。":"匹配所选目录直属的媒体。";
        TextView hint=Ui.muted(activity,scope+" 长按任一目录可将完整路径填入上方。");
        hint.setPadding(Ui.dp(activity,8),Ui.dp(activity,4),Ui.dp(activity,8),Ui.dp(activity,8));
        body.addView(hint);

        list=new ListView(activity);
        list.setId(android.R.id.list);
        list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        adapter=new BaseAdapter(){
            @Override public int getCount(){return visible.size();}
            @Override public Row getItem(int position){return visible.get(position);}
            @Override public long getItemId(int position){return position;}
            @Override public View getView(int position,View recycled,ViewGroup parent){
                return bind(getItem(position),recycled);
            }
        };
        list.setAdapter(adapter);
        body.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        list.setOnItemClickListener((parent,view,position,id)->{
            Row row=visible.get(position);
            Set<String> selection=selection(row);
            if(selection.remove(row.key))list.setItemChecked(position,false);
            else if(checked.size()+patterns.size()<200){
                selection.add(row.key);
                list.setItemChecked(position,true);
            }else{
                list.setItemChecked(position,false);
                Ui.toast(activity,"最多选择 200 个文件夹或通配路径");
            }
            adapter.notifyDataSetChanged();
        });
        list.setOnItemLongClickListener((parent,view,position,id)->{
            path.setError(null);
            path.setText(SmartValues.folderLabel(visible.get(position).key));
            path.setSelection(path.length());
            return true;
        });
        render();
        RulePage page=new RulePage(activity,nested?"选择嵌套文件夹":"选择文件夹",body);
        register.accept(page);
        page.confirm.setOnClickListener(v->{
            if(!active.getAsBoolean()){page.cancel();return;}
            if(!path.getText().toString().trim().isEmpty()&&!addPath())return;
            try{
                selected.accept(new SmartValues.FolderScope(checked,patterns,nested).serialize());
                page.dismiss();
            }catch(IllegalArgumentException error){Ui.toast(activity,error.getMessage());}
        });
        page.show();
    }

    private Row branch(Models.FolderNode node,int depth){
        known.add(node.path);
        List<Row> children=new ArrayList<>();
        for(Models.FolderNode child:node.children)children.add(branch(child,depth+1));
        return new Row(node.path,depth,false,false,children);
    }

    private Set<String> selection(Row row){return row.pattern?patterns:checked;}

    private boolean addPath(){
        try{
            String key=SmartValues.folderKey(path.getText().toString());
            boolean pattern=SmartValues.hasWildcard(key);
            if(pattern&&!nested)throw new IllegalArgumentException("请在嵌套文件夹条件中使用通配符");
            Set<String> target=pattern?patterns:checked;
            if(!target.contains(key)&&checked.size()+patterns.size()>=200)
                throw new IllegalArgumentException("最多选择 200 个文件夹或通配路径");
            if(pattern)new SmartValues.FolderScope(Collections.emptyList(),Collections.singleton(key),true);
            if(pattern?extra.stream().noneMatch(row->row.pattern&&row.key.equals(key)):known.add(key))
                extra.add(new Row(key,0,pattern,true,List.of()));
            target.add(key);
            path.setText("");
            render();
            return true;
        }catch(IllegalArgumentException error){
            path.setError(error.getMessage());
            return false;
        }
    }

    private void showBranches(List<Row> rows){
        for(Row row:rows){
            visible.add(row);
            if(!collapsed.contains(row.key))showBranches(row.children);
        }
    }

    private void render(){
        visible.clear();
        showBranches(tree);
        visible.addAll(extra);
        list.clearChoices();
        adapter.notifyDataSetChanged();
        for(int position=0;position<visible.size();position++){
            Row row=visible.get(position);
            if(selection(row).contains(row.key))list.setItemChecked(position,true);
        }
    }

    private View bind(Row row,View recycled){
        View choice=TagUi.choiceRow(activity,new TagUi.Choice(0,row.title(),""),
                selection(row).contains(row.key),true,recycled);
        bindBranch(activity,choice,row.title(),row.depth,!row.children.isEmpty(),collapsed.contains(row.key),()->{
            if(!collapsed.remove(row.key))collapsed.add(row.key);
            render();
        });
        choice.setContentDescription(SmartValues.folderLabel(row.key)+(selection(row).contains(row.key)?"，已选":"，未选"));
        return choice;
    }

    /** Shared disclosure control for rule editing and the single-selection image search tree. */
    static void bindBranch(Activity activity,View choice,String title,int depth,boolean branch,
                           boolean folded,Runnable toggle){
        LinearLayout view=(LinearLayout)choice;
        ImageButton arrow;
        if(view.getChildAt(0) instanceof ImageButton existing)arrow=existing;
        else{
            arrow=ToolbarIcons.button(activity,"down","",()->{});
            arrow.setFocusable(false);
            view.addView(arrow,0,new LinearLayout.LayoutParams(Ui.dp(activity,48),Ui.dp(activity,48)));
        }
        view.setGravity(android.view.Gravity.CENTER_VERTICAL);
        view.setMinimumHeight(Ui.dp(activity,52));
        view.setPaddingRelative(Ui.dp(activity,Math.min(depth,6)*12),Ui.dp(activity,6),Ui.dp(activity,6),Ui.dp(activity,6));
        arrow.setVisibility(branch?View.VISIBLE:View.INVISIBLE);
        arrow.setRotation(folded?-90:0);
        String action=activity.getString(folded?R.string.scope_tree_expand:R.string.scope_tree_collapse,title);
        arrow.setContentDescription(action);
        arrow.setTooltipText(action);
        arrow.setOnClickListener(v->toggle.run());
    }
}
