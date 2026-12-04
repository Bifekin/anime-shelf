package com.animeshelf.app;
import android.app.*;
import android.database.Cursor;
import android.os.Handler;
import android.view.View;
import android.widget.*;
import android.text.*;
import java.util.*;
import java.util.function.Consumer;

public final class TagPicker {
    public static void choose(Activity a,Consumer<String> selected){
        LinearLayout layout=TagUi.column(a);layout.setPadding(Ui.dp(a,12),0,Ui.dp(a,12),Ui.dp(a,6));
        final long[] group={TagGroups.ALL};Button groupButton=Ui.button(a,"全部标签 ▾");layout.addView(groupButton);
        groupButton.setEnabled(false);
        List<TagGroups.Group> choices=new ArrayList<>();
        EditText search=TagUi.field(a,"搜索标签或别名");layout.addView(search,new LinearLayout.LayoutParams(-1,Ui.dp(a,46)));
        TextView status=Ui.muted(a,"正在读取…");status.setPadding(Ui.dp(a,8),Ui.dp(a,8),0,Ui.dp(a,8));layout.addView(status);
        ListView list=new ListView(a);list.setDivider(null);layout.addView(list,new LinearLayout.LayoutParams(-1,Ui.dp(a,Math.max(80,Math.min(300,a.getResources().getConfiguration().screenHeightDp-330)))));
        List<String> names=new ArrayList<>();BaseAdapter adapter=new BaseAdapter(){public int getCount(){return names.size();}public String getItem(int n){return names.get(n);}public long getItemId(int n){return n;}public View getView(int n,View old,android.view.ViewGroup parent){return TagUi.choiceRow(a,new TagUi.Choice(n,names.get(n),""),false,false,old);}};list.setAdapter(adapter);
        AlertDialog d=TagUi.dialog(a,"选择标签","按名称、别名或标签组查找").setView(layout).setNegativeButton("取消",null).create();
        final int[] generation={0};final boolean[] closed={false};Handler h=new Handler(a.getMainLooper());
        Runnable load=()->{
            if(closed[0])return;int token=++generation[0];String text=search.getText().toString();long selectedGroup=group[0];
            boolean loadGroups=!groupButton.isEnabled();
            TaskUi.interactionWorker.execute(()->{
                TagGroups tags=new TagGroups(AppDatabase.get(a));
                List<TagGroups.Group> groups=loadGroups?tags.filterGroups():null;
                List<String> found=new ArrayList<>();
                for(Models.Tag tag:tags.tags(selectedGroup,text,200))found.add(tag.name);
                a.runOnUiThread(()->{
                    if(closed[0]||token!=generation[0]||a.isFinishing()||a.isDestroyed())return;
                    if(groups!=null){
                        choices.clear();choices.addAll(groups);groupButton.setEnabled(true);
                    }
                    names.clear();names.addAll(found);adapter.notifyDataSetChanged();
                    status.setText(found.isEmpty()?"没有匹配的标签":"点击选择；可继续搜索缩小范围");
                });
            });
        };
        groupButton.setOnClickListener(v->TagGroupUi.chooseFilter(a,groupButton,group[0],choices,id->{
            group[0]=id;
            String label=id==TagGroups.UNGROUPED?"未分组标签":"全部标签";
            for(TagGroups.Group choice:choices)if(choice.id==id){label=choice.name;break;}
            groupButton.setText(label+" ▾");
            load.run();
        }));
        search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){generation[0]++;h.removeCallbacks(load);h.postDelayed(load,120);}
            public void afterTextChanged(Editable e){}});
        list.setOnItemClickListener((v,view,i,id)->{selected.accept(names.get(i));d.dismiss();});d.setOnDismissListener(v->{closed[0]=true;generation[0]++;h.removeCallbacks(load);});
        d.show();load.run();
    }
}
