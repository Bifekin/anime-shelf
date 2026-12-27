package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

public final class TagPicker {
    public static void choose(Activity a,Consumer<String> selected){
        chooseId(a,0,(id,name)->selected.accept(name));
    }

    static AlertDialog chooseId(Activity a,long initialId,BiConsumer<Long,String> selected){
        var ui=new SearchStyle(a);
        LinearLayout layout=TagUi.column(a);
        layout.setPadding(ui.dp(12),0,ui.dp(12),ui.dp(6));
        Button groups=Ui.button(a,"全部标签 ▾");
        groups.setEnabled(false);
        layout.addView(groups);
        EditText search=TagUi.field(a,"搜索标签或别名");
        search.setId(android.R.id.edit);
        search.setSaveEnabled(false);
        ui.searchField(search);
        layout.addView(search,Ui.lp(-1,ui.dp(48)));
        TextView status=Ui.muted(a,"正在读取…");
        status.setPadding(ui.dp(8),ui.dp(8),0,ui.dp(8));
        layout.addView(status);
        ListView list=new ListView(a);
        list.setId(android.R.id.list);
        list.setDivider(null);
        int height=Math.max(80,Math.min(300,a.getResources().getConfiguration().screenHeightDp-330));
        layout.addView(list,Ui.lp(-1,ui.dp(height)));
        var dialog=TagUi.dialog(a,"选择标签","按名称、别名或标签组查找")
                .setView(layout).setNegativeButton("取消",null).create();
        var main=new Handler(a.getMainLooper());

        class Results extends BaseAdapter implements Runnable {
            long group=TagGroups.ALL;
            List<TagGroups.Group> choices;
            List<TagGroups.TagMatch> rows=List.of();
            volatile int generation;

            @Override public int getCount(){return rows.size();}
            @Override public String getItem(int position){return rows.get(position).name();}
            @Override public long getItemId(int position){return rows.get(position).id();}
            @Override public boolean hasStableIds(){return true;}
            @Override public View getView(int position,View old,ViewGroup parent){
                var tag=rows.get(position);
                return TagUi.choiceRow(a,new TagUi.Choice(tag.id(),tag.name(),""),tag.id()==initialId,false,old);
            }

            void refresh(int delay){
                // Invalidate old clicks immediately, including the debounce interval.
                generation++;
                main.removeCallbacks(this);
                rows=List.of();
                notifyDataSetChanged();
                status.setText("正在读取…");
                if(delay==0)run();else main.postDelayed(this,delay);
            }

            boolean active(){
                return dialog.isShowing()&&!a.isFinishing()&&!a.isDestroyed();
            }

            @Override public void run(){
                if(!active())return;
                int token=generation;
                String text=search.getText().toString();
                long requested=group;
                boolean loadGroups=choices==null;
                TaskUi.interactionWorker.execute(()->{
                    if(token!=generation)return;
                    try{
                        var tags=new TagGroups(AppDatabase.get(a));
                        var options=loadGroups?tags.filterGroups():null;
                        var matches=tags.matchingTags(requested,text,200);
                        main.post(()->{
                            if(token!=generation||!active())return;
                            if(options!=null){
                                choices=options;
                                groups.setEnabled(true);
                            }
                            rows=matches;
                            notifyDataSetChanged();
                            status.setText(rows.isEmpty()?"没有匹配的标签":"点击选择，可继续搜索缩小范围");
                            int index=0;
                            if(initialId>0)for(int i=0;i<rows.size();i++){
                                if(getItemId(i)==initialId){index=i;break;}
                            }
                            list.setSelection(index);
                        });
                    }catch(RuntimeException error){
                        main.post(()->{
                            if(token==generation&&active())status.setText("标签读取失败，请重新搜索");
                        });
                    }
                });
            }
        }

        var results=new Results();
        list.setAdapter(results);
        groups.setOnClickListener(v->TagGroupUi.chooseFilter(a,groups,results.group,results.choices,id->{
            if(!results.active())return;
            results.group=id;
            String label=id==TagGroups.UNGROUPED?"未分组标签":"全部标签";
            for(var choice:results.choices)if(choice.id==id){label=choice.name;break;}
            groups.setText(label+" ▾");
            results.refresh(0);
        }));
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){results.refresh(120);}
            public void afterTextChanged(Editable e){}
        });
        list.setOnItemClickListener((v,view,i,id)->{
            if(!results.active()||i<0||i>=results.getCount()||results.getItemId(i)!=id)return;
            String name=results.getItem(i);
            dialog.dismiss();
            selected.accept(id,name);
        });
        dialog.setOnDismissListener(v->{results.generation++;main.removeCallbacks(results);});
        dialog.show();
        ui.centeredPanel(dialog);
        results.refresh(0);
        return dialog;
    }
}
